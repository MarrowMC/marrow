package com.marrow.mc264;

import com.marrow.hostcore.HostAssetsCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.LanguageManager;
import net.minecraft.client.resources.metadata.animation.AnimationMetadataSection;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import net.minecraft.locale.DeprecatedTranslationsInfo;
import net.minecraft.locale.Language;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

/**
 * Client-only publisher for active Minecraft {@code 26.4.1} translations ({@code MLC2} v2) and
 * GUI/fluid sprite PNGs ({@code MSPR} v1) sourced directly from {@link ResourceManager} with zero
 * reflection.
 *
 * <p>Never reference this class from dedicated-server execution paths.
 */
final class Mc264HostAssets {
    private static final int MAX_MOD_SLOTS = 1024;
    private static final Object LOCK = new Object();
    private static Language lastLanguage;
    private static Language lastReloadLanguage;
    private static String lastLocaleCode;
    private static boolean localeDirty = true;
    private static int localeGen;
    private static volatile boolean spritesDirty = true;
    private static volatile boolean spritesPublished;
    private static int spriteEpoch;
    private static int requiredGen;
    private static final java.util.LinkedHashMap<String, RequiredOwners> REQUIRED_SPRITES =
        new java.util.LinkedHashMap<>();
    private static final java.util.HashSet<String> PUBLISHED_REQUIRED = new java.util.HashSet<>();

    private static final class RequiredOwners {
        final java.util.BitSet localSlots = new java.util.BitSet();
        final java.util.BitSet remoteSlots = new java.util.BitSet();

        boolean isEmpty() {
            return localSlots.isEmpty() && remoteSlots.isEmpty();
        }
    }

    /** Outcome of {@link #requireSprite(ResourceManager, String, int, boolean)}. */
    record RequiredSpriteResult(
        boolean alreadyPublished,
        byte[] png,
        int flags,
        int frameDims,
        long[] aliases
    ) {}

    private static final RequiredSpriteResult ALREADY_PUBLISHED =
        new RequiredSpriteResult(true, null, 0, 0, new long[3]);

    private Mc264HostAssets() {
    }

    /** Clears cached publish markers and all {@code Ui.sprite_require} entries across reset/shutdown. */
    static void reset() {
        synchronized (LOCK) {
            lastLanguage = null;
            lastReloadLanguage = null;
            lastLocaleCode = null;
            localeDirty = true;
            localeGen++;
            spritesDirty = true;
            spritesPublished = false;
            REQUIRED_SPRITES.clear();
            PUBLISHED_REQUIRED.clear();
            cachedSpriteBundle = null;
            requiredGen++;
        }
        Mc264HudPhases.markSpriteIndexDirty();
    }

    /** Returns a deterministic snapshot of canonical {@code Ui.sprite_require} identifiers. */
    static List<String> requiredSpriteIds() {
        synchronized (LOCK) {
            if (REQUIRED_SPRITES.isEmpty()) {
                return List.of();
            }
            return List.copyOf(REQUIRED_SPRITES.keySet());
        }
    }

    /** Removes {@code slot}'s ownership of required sprites; drops entries with no remaining owners. */
    static void clearRequiredSpritesForSlot(int slot) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS) {
            return;
        }
        boolean removed = false;
        synchronized (LOCK) {
            var it = REQUIRED_SPRITES.entrySet().iterator();
            while (it.hasNext()) {
                var e = it.next();
                RequiredOwners owners = e.getValue();
                owners.localSlots.clear(slot);
                owners.remoteSlots.clear(slot);
                if (owners.isEmpty()) {
                    PUBLISHED_REQUIRED.remove(e.getKey());
                    it.remove();
                    removed = true;
                }
            }
            if (removed) {
                requiredGen++;
                spritesDirty = true;
            }
        }
        if (removed) {
            Mc264HudPhases.markSpriteIndexDirty();
        }
    }

    /** Clears required-sprite entries owned solely by remote server-pushed mods (called on disconnect/restore). */
    static void clearRemoteRequiredSprites() {
        boolean removed = false;
        synchronized (LOCK) {
            var it = REQUIRED_SPRITES.entrySet().iterator();
            while (it.hasNext()) {
                var e = it.next();
                RequiredOwners owners = e.getValue();
                owners.remoteSlots.clear();
                if (owners.isEmpty()) {
                    PUBLISHED_REQUIRED.remove(e.getKey());
                    it.remove();
                    removed = true;
                }
            }
            if (removed) {
                requiredGen++;
                spritesDirty = true;
            }
        }
        if (removed) {
            Mc264HudPhases.markSpriteIndexDirty();
        }
    }

    /**
     * Validates, resolves strictly via {@link ResourceManager#getResource(Identifier)}, checks PNG
     * {@code IHDR} ({@code 1..=4096}) and raw byte size ({@code <= 4 MiB}), and records
     * {@code canonicalPath} in the bounded ({@value HostAssetsCodec#SPRITE_REQUIRE_MAX}) required set.
     * Returns {@code null} when rejected, missing, unreadable, non-PNG, oversized, or at capacity.
     */
    static RequiredSpriteResult requireSprite(
        ResourceManager rm,
        String canonicalPath,
        int ownerSlot,
        boolean remote
    ) {
        if (rm == null || ownerSlot < 0 || ownerSlot >= MAX_MOD_SLOTS
            || !HostAssetsCodec.isValidRequiredSpritePath(canonicalPath)) {
            return null;
        }
        synchronized (LOCK) {
            RequiredOwners existing = REQUIRED_SPRITES.get(canonicalPath);
            if (existing == null && REQUIRED_SPRITES.size() >= HostAssetsCodec.SPRITE_REQUIRE_MAX) {
                return null;
            }
            if (existing != null && spritesPublished && !spritesDirty
                && PUBLISHED_REQUIRED.contains(canonicalPath)) {
                if (remote) {
                    existing.remoteSlots.set(ownerSlot);
                } else {
                    existing.localSlots.set(ownerSlot);
                }
                return ALREADY_PUBLISHED;
            }
        }
        Identifier id = Identifier.tryParse(canonicalPath);
        if (id == null || !canonicalPath.equals(id.toString())) {
            return null;
        }
        Optional<Resource> opt;
        try {
            opt = rm.getResource(id);
        } catch (RuntimeException ex) {
            return null;
        }
        if (opt == null || opt.isEmpty()) {
            return null;
        }
        Resource res = opt.get();
        byte[] bytes = readValidatedRequiredPng(res);
        if (bytes == null) {
            return null;
        }
        int flags = 0;
        int frameDims = 0;
        if (HostAssetsCodec.isAnimatedFluidPath(id.getPath())) {
            flags |= HostAssetsCodec.MSPR_FLAG_FIRST_FRAME;
        }
        int animDims = readAnimatedFrameDims(res, bytes);
        if (animDims != 0) {
            flags |= HostAssetsCodec.MSPR_FLAG_FIRST_FRAME;
            frameDims = animDims;
        }
        if (isPackOverride(res)) {
            flags |= HostAssetsCodec.MSPR_FLAG_PACK_OVERRIDE;
        }
        List<String> aliasStrs = HostAssetsCodec.aliasesForResource(id.getNamespace(), id.getPath());
        long[] aliases = new long[3];
        int ai = 0;
        for (int i = 0; i < aliasStrs.size() && ai < aliases.length; i++) {
            long h = com.marrow.hostcore.Xxh64.hash(aliasStrs.get(i));
            if (h != 0L) {
                aliases[ai++] = h;
            }
        }
        if (aliases[0] == 0L) {
            return null;
        }
        boolean added = false;
        synchronized (LOCK) {
            RequiredOwners owners = REQUIRED_SPRITES.get(canonicalPath);
            if (owners == null) {
                if (REQUIRED_SPRITES.size() >= HostAssetsCodec.SPRITE_REQUIRE_MAX) {
                    return null;
                }
                owners = new RequiredOwners();
                REQUIRED_SPRITES.put(canonicalPath, owners);
                requiredGen++;
                spritesDirty = true;
                added = true;
            }
            if (remote) {
                owners.remoteSlots.set(ownerSlot);
            } else {
                owners.localSlots.set(ownerSlot);
            }
        }
        if (added) {
            Mc264HudPhases.markSpriteIndexDirty();
        }
        return new RequiredSpriteResult(false, bytes, flags, frameDims, aliases);
    }

    /** Handles {@link com.marrow.hostcore.ClientMediaCodec#SYNC_OP_SPRITE_REQUIRE} on the client main thread. */
    static int handleSyncSpriteRequire(
        Mc264Adapter ad,
        Minecraft mc,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        final int hdr = com.marrow.hostcore.ClientMediaCodec.SPRITE_REQUIRE_REQ_HDR_BYTES;
        final int respLen = com.marrow.hostcore.ClientMediaCodec.SPRITE_REQUIRE_RESP_BYTES;
        if (ad == null || ad.hostRuntime() == null || ad.hostRuntime().isDedicatedServer()) {
            return -1;
        }
        if (in == null || out == null || inLen <= hdr
            || inLen > hdr + HostAssetsCodec.SPRITE_REQUIRE_MAX_PATH_BYTES
            || in.length < inLen || outCap < respLen || out.length < respLen) {
            return -1;
        }
        int ownerSlot = com.marrow.hostcore.PlayerOpsCodec.le32(in, 0);
        int reqFlags = in[4] & 0xFF;
        int pad = in[5] & 0xFF;
        int pathLen = (in[6] & 0xFF) | ((in[7] & 0xFF) << 8);
        if (ownerSlot < 0 || ownerSlot >= MAX_MOD_SLOTS
            || (reqFlags & ~com.marrow.hostcore.ClientMediaCodec.SPRITE_REQUIRE_FLAG_REMOTE) != 0
            || pad != 0 || pathLen != inLen - hdr
            || !HostAssetsCodec.isValidRequiredSpritePathBytes(in, hdr, pathLen)) {
            return -1;
        }
        java.util.Arrays.fill(out, 0, respLen, (byte) 0);
        if (mc == null || !mc.isSameThread()) {
            return respLen;
        }
        ResourceManager rm = mc.getResourceManager();
        if (rm == null) {
            return respLen;
        }
        String path = new String(in, hdr, pathLen, java.nio.charset.StandardCharsets.US_ASCII);
        boolean remote = (reqFlags & com.marrow.hostcore.ClientMediaCodec.SPRITE_REQUIRE_FLAG_REMOTE) != 0;
        RequiredSpriteResult res = requireSprite(rm, path, ownerSlot, remote);
        if (res == null) {
            return respLen;
        }
        if (res.alreadyPublished()) {
            out[0] = 1;
            return respLen;
        }
        long addr = ad.hostRuntime().stageSpriteRequirePng(res.png());
        if (addr == 0L) {
            out[0] = 1;
            return respLen;
        }
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(out, 0, respLen)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN);
        bb.put(0, (byte) 2);
        bb.put(1, (byte) (res.flags() & HostAssetsCodec.MSPR_FLAG_MASK));
        bb.putInt(4, res.frameDims());
        bb.putLong(8, addr);
        bb.putInt(16, res.png().length);
        bb.putLong(24, res.aliases()[0]);
        bb.putLong(32, res.aliases()[1]);
        bb.putLong(40, res.aliases()[2]);
        return respLen;
    }

    private static boolean isPackOverride(Resource res) {
        return res.source() != null
            && !(res.source() instanceof MarrowPackResources)
            && !"vanilla".equals(res.sourcePackId());
    }

    /** Reads a required sprite PNG, rejecting non-PNGs, {@code IHDR} axes outside {@code 1..=4096}, and {@code > 4 MiB}. */
    static byte[] readValidatedRequiredPng(Resource res) {
        return readValidatedRequiredPng(res, new ReadScratch());
    }

    static byte[] readValidatedRequiredPng(Resource res, ReadScratch scratch) {
        if (res == null) {
            return null;
        }
        scratch.reset();
        try (InputStream in = res.open()) {
            if (in == null) {
                return null;
            }
            byte[] hdr = scratch.hdr;
            int got = 0;
            while (got < hdr.length) {
                int n = in.read(hdr, got, hdr.length - got);
                if (n < 0) {
                    return null;
                }
                got += n;
            }
            if (!hasValidRequiredPngDims(hdr)) {
                return null;
            }
            scratch.append(hdr, 0, hdr.length, HostAssetsCodec.MSPR_MAX_PNG_BYTES);
            byte[] buf = scratch.buf;
            int total = hdr.length;
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > HostAssetsCodec.MSPR_MAX_PNG_BYTES - total) {
                    return null;
                }
                if (n > 0) {
                    scratch.append(buf, 0, n, HostAssetsCodec.MSPR_MAX_PNG_BYTES);
                    total += n;
                }
            }
            return scratch.toByteArray();
        } catch (IOException | RuntimeException ex) {
            return null;
        } finally {
            scratch.reset();
        }
    }

    private static boolean hasValidRequiredPngDims(byte[] png) {
        long dims = HostAssetsCodec.peekPngDimensions(png);
        int w = (int) (dims >>> 32);
        int h = (int) dims;
        return dims != 0L && w <= HostAssetsCodec.SPRITE_REQUIRE_MAX_DIM
            && h <= HostAssetsCodec.SPRITE_REQUIRE_MAX_DIM;
    }

    /**
     * Returns {@code true} when a reload-completion callback should mark the locale snapshot dirty.
     * Coalesces the case where a client tick already observed and published a brand-new
     * {@link Language} instance (distinct from {@code prevReloadLang}) for the same locale code
     * right before {@code onResourceLoadFinished} ran.
     */
    static boolean shouldMarkLocaleDirtyOnReload(
        Object curLang,
        String curSelected,
        boolean alreadyDirty,
        Object prevLang,
        String prevSelected,
        Object prevReloadLang
    ) {
        if (alreadyDirty || curLang == null || curLang != prevLang || curLang == prevReloadLang) {
            return true;
        }
        return !java.util.Objects.equals(curSelected, prevSelected);
    }

    /**
     * Returns {@code true} when {@link #sync} should build and publish the client locale snapshot.
     * Non-reload callers (client ticks and HUD sprite syncs) defer while a resource-reload
     * {@code LoadingOverlay} is active so the pending reload publishes once on completion.
     */
    static boolean shouldPublishLocale(
        boolean fromReload,
        boolean reloadPending,
        boolean dirty,
        Object lang,
        Object prevLang,
        String selected,
        String prevSelected
    ) {
        if (!fromReload && reloadPending) {
            return false;
        }
        return dirty || lang != prevLang || !java.util.Objects.equals(selected, prevSelected);
    }

    /** Marks both locale and sprite bundles dirty after a client resource reload completes. */
    static void onResourceLoadFinished(Mc264Adapter ad, Minecraft mc) {
        Language curLang = mc != null ? Language.getInstance() : null;
        LanguageManager lm = mc != null ? mc.getLanguageManager() : null;
        String curSelected = lm != null && lm.getSelected() != null ? lm.getSelected() : Language.DEFAULT;
        synchronized (LOCK) {
            if (shouldMarkLocaleDirtyOnReload(
                curLang, curSelected, localeDirty, lastLanguage, lastLocaleCode, lastReloadLanguage
            )) {
                localeDirty = true;
                localeGen++;
            } else {
                lastReloadLanguage = curLang;
            }
            spritesDirty = true;
            PUBLISHED_REQUIRED.clear();
            requiredGen++;
        }
        Mc264HudPhases.markSpriteIndexDirty();
        if (ad != null && ad.styledText() != null) {
            ad.styledText().onResourcesReloaded();
        }
        sync(ad, mc, true);
    }

    /** Lightweight per-client-tick check for initial publish and language-instance changes. */
    static void onClientTick(Mc264Adapter ad, Minecraft mc) {
        sync(ad, mc, false);
    }

    /** Lock-free fast path invoked before HUD draws so newly required sprites publish promptly. */
    static void syncSpritesIfDirty(Mc264Adapter ad, Minecraft mc) {
        if (!spritesDirty && spritesPublished) {
            return;
        }
        sync(ad, mc, false);
    }

    private static void sync(Mc264Adapter ad, Minecraft mc, boolean fromReload) {
        if (ad == null || mc == null) {
            return;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || rt.isDedicatedServer() || !rt.isInitialized()) {
            return;
        }
        if (!fromReload && !mc.isGameLoadFinished()) {
            return;
        }
        boolean reloadPending = !fromReload && Mc264ClientRegistrySwap.hasActiveLoadingOverlay(mc);
        Language lang = Language.getInstance();
        LanguageManager lm = mc.getLanguageManager();
        String selected = lm != null && lm.getSelected() != null ? lm.getSelected() : Language.DEFAULT;
        boolean needLocale;
        boolean needSprites;
        int localeGenBefore = 0;
        int nextEpoch = 0;
        int genBefore = 0;
        synchronized (LOCK) {
            needLocale = shouldPublishLocale(
                fromReload, reloadPending, localeDirty, lang, lastLanguage, selected, lastLocaleCode
            );
            localeGenBefore = localeGen;
            needSprites = spritesDirty || !spritesPublished;
            genBefore = requiredGen;
            if (needSprites) {
                spriteEpoch++;
                if (spriteEpoch == 0) {
                    spriteEpoch = 1;
                }
                nextEpoch = spriteEpoch;
            }
        }
        if (needLocale) {
            if (publishClientLocale(rt, mc, lang, selected)) {
                synchronized (LOCK) {
                    if (localeGen == localeGenBefore) {
                        lastLanguage = lang;
                        lastLocaleCode = selected;
                        localeDirty = false;
                        if (fromReload) {
                            lastReloadLanguage = lang;
                        }
                    }
                }
            }
        }
        if (needSprites) {
            java.util.HashSet<String> publishedReq = new java.util.HashSet<>();
            if (publishClientSprites(rt, mc, nextEpoch, publishedReq)) {
                synchronized (LOCK) {
                    PUBLISHED_REQUIRED.clear();
                    PUBLISHED_REQUIRED.addAll(publishedReq);
                    spritesPublished = true;
                    if (requiredGen == genBefore) {
                        spritesDirty = false;
                    }
                }
            }
        }
    }

    private static boolean publishClientLocale(
        HostCoreRuntime rt,
        Minecraft mc,
        Language lang,
        String selected
    ) {
        ResourceManager rm = mc.getResourceManager();
        if (rm == null || lang == null) {
            return false;
        }
        String tag = HostAssetsCodec.normalizeLocaleTag(selected);
        if (tag == null) {
            rt.diagnostics().warn(
                "HOST_LOCALE_BAD_TAG",
                "Unsupported locale code '" + selected + "'; publishing under en_us tag"
            );
            tag = HostAssetsCodec.DEFAULT_LOCALE;
        }
        List<String> codes = Language.DEFAULT.equals(selected)
            ? List.of(Language.DEFAULT)
            : List.of(Language.DEFAULT, selected);
        HashMap<String, String> raw = new HashMap<>(8192);
        for (String code : codes) {
            String rel = String.format(Locale.ROOT, "lang/%s.json", code);
            for (String ns : rm.getNamespaces()) {
                Identifier id = Identifier.tryBuild(ns, rel);
                if (id == null) {
                    continue;
                }
                List<Resource> stack = rm.getResourceStack(id);
                for (Resource res : stack) {
                    try (InputStream in = res.open()) {
                        Language.loadFromJson(in, raw::put);
                    } catch (IOException | RuntimeException ex) {
                        rt.diagnostics().warn(
                            "HOST_LOCALE_READ",
                            "Skipped unreadable language file " + id + " from " + res.sourcePackId() + ": " + ex
                        );
                    }
                }
            }
        }
        if (raw.isEmpty()) {
            try (InputStream in = Language.class.getResourceAsStream("/assets/minecraft/lang/en_us.json")) {
                if (in != null) {
                    Language.loadFromJson(in, raw::put);
                }
            } catch (IOException | RuntimeException ex) {
                rt.diagnostics().warn("HOST_LOCALE_READ", "Failed reading default en_us.json: " + ex);
            }
        }
        DeprecatedTranslationsInfo.loadFromDefaultResource().applyToMap(raw);
        // Resolve every collected key through the live Language instance so non-replaceable
        // prefixes and pack precedence match ClientLanguage/I18n without reflection.
        HashMap<String, String> resolved = new HashMap<>(raw.size() + 16);
        for (Map.Entry<String, String> e : raw.entrySet()) {
            String key = e.getKey();
            if (lang.has(key)) {
                resolved.put(key, lang.getOrDefault(key));
            }
        }
        byte[] mlc2 = HostAssetsCodec.encodeMlc2SingleLocale(tag, resolved);
        if (mlc2 == null) {
            rt.diagnostics().warn(
                "HOST_LOCALE_TOO_LARGE",
                "Skipped publishing host locale '" + tag + "' (" + resolved.size() + " keys exceed 16 MiB)"
            );
            return true;
        }
        return rt.publishHostLocaleRegion(mlc2);
    }

    private static boolean publishClientSprites(
        HostCoreRuntime rt,
        Minecraft mc,
        int epoch,
        java.util.Set<String> publishedReqOut
    ) {
        ResourceManager rm = mc.getResourceManager();
        if (rm == null) {
            return false;
        }
        byte[] mspr = buildOrReuseClientSpritesBundle(rt, rm, rt.fluidDefs(), epoch, publishedReqOut);
        Mc264HudPhases.markSpriteIndexDirty();
        return rt.publishHostSpritesRegion(mspr);
    }

    /** Hard upper bound on the soft-referenced cached {@code MSPR} bundle ({@code 4 MiB}). */
    static final int SPRITE_CACHE_MAX_BYTES = 4 * 1024 * 1024;
    private static final int MSPR_EPOCH_OFFSET = 20;
    private static java.lang.ref.SoftReference<CachedSpriteBundle> cachedSpriteBundle;

    /** Identity/revision stamp for one immutable or revision-tracked {@link PackResources}. */
    static final class PackStamp {
        final String kind;
        final String packId;
        final long revision;
        final java.lang.ref.WeakReference<net.minecraft.server.packs.PackResources> instance;

        PackStamp(
            String kind,
            String packId,
            long revision,
            net.minecraft.server.packs.PackResources instance
        ) {
            this.kind = kind;
            this.packId = packId;
            this.revision = revision;
            this.instance = instance != null ? new java.lang.ref.WeakReference<>(instance) : null;
        }

        boolean matches(PackStamp other) {
            if (other == null || revision != other.revision
                || !kind.equals(other.kind) || !java.util.Objects.equals(packId, other.packId)) {
                return false;
            }
            if (instance == null) {
                return other.instance == null;
            }
            if (other.instance == null) {
                return false;
            }
            net.minecraft.server.packs.PackResources a = instance.get();
            return a != null && a == other.instance.get();
        }
    }

    /** Cache key capturing ordered pack stamps, required sprite IDs, and MFLX fluid texture IDs. */
    static final class SpriteCacheKey {
        final List<PackStamp> packs;
        final List<String> requiredIds;
        final List<String> fluidTexIds;

        SpriteCacheKey(List<PackStamp> packs, List<String> requiredIds, List<String> fluidTexIds) {
            this.packs = packs;
            this.requiredIds = requiredIds;
            this.fluidTexIds = fluidTexIds;
        }

        boolean matches(SpriteCacheKey other) {
            if (other == null || packs.size() != other.packs.size()
                || !requiredIds.equals(other.requiredIds)
                || !fluidTexIds.equals(other.fluidTexIds)) {
                return false;
            }
            for (int i = 0, n = packs.size(); i < n; i++) {
                if (!packs.get(i).matches(other.packs.get(i))) {
                    return false;
                }
            }
            return true;
        }
    }

    private record CachedSpriteBundle(SpriteCacheKey key, byte[] mspr, List<String> publishedRequired) {}

    /** Computes the maximum cached {@code MSPR} byte size for a given JVM max heap. */
    static int spriteCacheBudgetBytes(long maxHeapBytes) {
        if (maxHeapBytes <= 0L) {
            return 0;
        }
        return (int) Math.min(SPRITE_CACHE_MAX_BYTES, maxHeapBytes / 32L);
    }

    /** Returns the currently retained cached {@code MSPR} byte count ({@code 0} when empty). */
    static int cachedSpriteBundleBytes() {
        synchronized (LOCK) {
            CachedSpriteBundle c = cachedSpriteBundle != null ? cachedSpriteBundle.get() : null;
            return c != null ? c.mspr.length : 0;
        }
    }

    /**
     * Returns a {@link PackStamp} when {@code pack} is known to be immutable or revision-tracked,
     * or {@code null} for mutable/unknown packs (such as folder, zip, server, or overlay packs)
     * that must be rebuilt on every reload.
     */
    static PackStamp stampPackIfCacheable(net.minecraft.server.packs.PackResources pack) {
        if (pack == null) {
            return null;
        }
        if (pack instanceof MarrowPackResources mpr) {
            return new PackStamp("marrow", mpr.packId(), mpr.assetRevision(), null);
        }
        if (pack instanceof MarrowPackResources.BuiltinPackResources bpr) {
            return new PackStamp("marrow-builtin:" + bpr.builtinPackId(), bpr.packId(), bpr.assetRevision(), null);
        }
        if (pack instanceof net.minecraft.server.packs.FixedPathPackResources) {
            net.minecraft.server.packs.PackLocationInfo loc = pack.location();
            if (loc != null && loc.source() == net.minecraft.server.packs.repository.PackSource.BUILT_IN) {
                Optional<net.minecraft.server.packs.repository.KnownPack> kpOpt = pack.knownPackInfo();
                if (kpOpt.isPresent() && kpOpt.get().isVanilla()) {
                    net.minecraft.server.packs.repository.KnownPack kp = kpOpt.get();
                    String kind = "vanilla:" + kp.namespace() + ":" + kp.id() + ":" + kp.version();
                    return new PackStamp(kind, pack.packId(), 0L, pack);
                }
            }
        }
        return null;
    }

    /** Builds a {@link SpriteCacheKey} if every active pack in {@code rm} is cacheable, else {@code null}. */
    static SpriteCacheKey buildSpriteCacheKey(
        ResourceManager rm,
        List<String> requiredIds,
        List<String> fluidTexIds
    ) {
        if (rm == null) {
            return null;
        }
        List<net.minecraft.server.packs.PackResources> packs;
        try (java.util.stream.Stream<net.minecraft.server.packs.PackResources> s = rm.listPacks()) {
            packs = s.toList();
        }
        if (packs.isEmpty()) {
            return null;
        }
        ArrayList<PackStamp> stamps = new ArrayList<>(packs.size());
        for (int i = 0, n = packs.size(); i < n; i++) {
            PackStamp st = stampPackIfCacheable(packs.get(i));
            if (st == null) {
                return null;
            }
            stamps.add(st);
        }
        return new SpriteCacheKey(stamps, requiredIds, fluidTexIds);
    }

    /** Patches the little-endian {@code u32} epoch field at offset 20 of an {@code MSPR} v1 header. */
    static void writeMsprEpoch(byte[] mspr, int epoch) {
        mspr[MSPR_EPOCH_OFFSET] = (byte) epoch;
        mspr[MSPR_EPOCH_OFFSET + 1] = (byte) (epoch >>> 8);
        mspr[MSPR_EPOCH_OFFSET + 2] = (byte) (epoch >>> 16);
        mspr[MSPR_EPOCH_OFFSET + 3] = (byte) (epoch >>> 24);
    }

    /**
     * Reuses the cached {@code MSPR} v1 bundle (patching only the 4-byte {@code epoch} header field)
     * when every active pack is immutable or revision-unchanged and required/fluid IDs match;
     * otherwise rebuilds via {@link #buildClientSpritesBundle}.
     *
     * <p>The returned array is owned by the cache on cacheable hits/stores and is intended for
     * immediate synchronous copy (such as {@link HostCoreRuntime#publishHostSpritesRegion}) on the
     * client thread; callers must not mutate it or retain it across subsequent calls.
     */
    static byte[] buildOrReuseClientSpritesBundle(
        HostCoreRuntime rt,
        ResourceManager rm,
        McntDefs.FluidDef[] fluidDefs,
        int epoch,
        java.util.Set<String> publishedReqOut
    ) {
        return buildOrReuseClientSpritesBundle(
            rt, rm, fluidDefs, epoch, publishedReqOut,
            spriteCacheBudgetBytes(Runtime.getRuntime().maxMemory())
        );
    }

    static byte[] buildOrReuseClientSpritesBundle(
        HostCoreRuntime rt,
        ResourceManager rm,
        McntDefs.FluidDef[] fluidDefs,
        int epoch,
        java.util.Set<String> publishedReqOut,
        int cacheBudgetBytes
    ) {
        List<String> reqIds = requiredSpriteIds();
        List<String> fluidIds = mflxFluidTextureIds(fluidDefs);
        SpriteCacheKey key = cacheBudgetBytes > 0 ? buildSpriteCacheKey(rm, reqIds, fluidIds) : null;
        if (key != null) {
            synchronized (LOCK) {
                CachedSpriteBundle cached = cachedSpriteBundle != null ? cachedSpriteBundle.get() : null;
                if (cached != null && cached.mspr.length <= cacheBudgetBytes && cached.key.matches(key)) {
                    writeMsprEpoch(cached.mspr, epoch);
                    if (publishedReqOut != null) {
                        publishedReqOut.addAll(cached.publishedRequired);
                    }
                    return cached.mspr;
                }
            }
        }
        java.util.HashSet<String> builtReq = new java.util.HashSet<>();
        int[] skippedOut = new int[1];
        byte[] mspr = buildClientSpritesBundle(rt, rm, fluidDefs, epoch, builtReq, skippedOut);
        if (publishedReqOut != null) {
            publishedReqOut.addAll(builtReq);
        }
        boolean canStore = key != null && skippedOut[0] == 0 && mspr.length <= cacheBudgetBytes;
        if (canStore) {
            SpriteCacheKey afterKey = buildSpriteCacheKey(rm, requiredSpriteIds(), mflxFluidTextureIds(fluidDefs));
            canStore = afterKey != null && afterKey.matches(key);
        }
        synchronized (LOCK) {
            cachedSpriteBundle = canStore
                ? new java.lang.ref.SoftReference<>(new CachedSpriteBundle(key, mspr, List.copyOf(builtReq)))
                : null;
        }
        return mspr;
    }

    /** Builds an {@code MSPR} v1 bundle from {@code rm}, including all active {@code Ui.sprite_require} entries. */
    static byte[] buildClientSpritesBundle(
        HostCoreRuntime rt,
        ResourceManager rm,
        McntDefs.FluidDef[] fluidDefs,
        int epoch,
        java.util.Set<String> publishedReqOut
    ) {
        return buildClientSpritesBundle(rt, rm, fluidDefs, epoch, publishedReqOut, null);
    }

    private static byte[] buildClientSpritesBundle(
        HostCoreRuntime rt,
        ResourceManager rm,
        McntDefs.FluidDef[] fluidDefs,
        int epoch,
        java.util.Set<String> publishedReqOut,
        int[] totalSkippedOut
    ) {
        HostAssetsCodec.SpriteBundleBuilder builder =
            new HostAssetsCodec.SpriteBundleBuilder(epoch, HostAssetsCodec.MSPR_MAX_BYTES);
        int[] skippedOversize = new int[1];
        ReadScratch scratch = new ReadScratch();
        List<String> required = requiredSpriteIds();
        java.util.Set<Identifier> pendingRequired = null;
        java.util.Set<Identifier> acceptedRequired = null;
        if (!required.isEmpty()) {
            pendingRequired = new java.util.HashSet<>(required.size() * 2);
            for (String raw : required) {
                if (HostAssetsCodec.isValidRequiredSpritePath(raw)) {
                    Identifier rid = Identifier.tryParse(raw);
                    if (rid != null) {
                        pendingRequired.add(rid);
                    }
                }
            }
            if (pendingRequired.isEmpty()) {
                pendingRequired = null;
            } else {
                acceptedRequired = new java.util.HashSet<>(pendingRequired.size() * 2);
            }
        }

        // Priority 1: GUI atlas sprites across all namespaces (HUD hearts, food, armor, widgets).
        appendResources(rt, builder, skippedOversize, scratch,
            rm.listResources("textures/gui/sprites", id -> id.getPath().endsWith(".png")),
            0, pendingRequired, acceptedRequired);
        // Priority 2: fluid still/flow block textures across all namespaces (first frame).
        appendResources(rt, builder, skippedOversize, scratch,
            rm.listResources("textures/block", id -> HostAssetsCodec.isAnimatedFluidPath(id.getPath())),
            0, pendingRequired, acceptedRequired);
        // Priority 2b: explicit MFLX still_tex/flow_tex sprites with custom names (first frame).
        appendResources(rt, builder, skippedOversize, scratch,
            collectMflxFluidSprites(fluidDefs, rm), HostAssetsCodec.MSPR_FLAG_FIRST_FRAME,
            pendingRequired, acceptedRequired);
        // Priority 3: dedicated fluid textures across all namespaces.
        appendResources(rt, builder, skippedOversize, scratch,
            rm.listResources("textures/fluid", id -> id.getPath().endsWith(".png")),
            0, pendingRequired, acceptedRequired);
        // Priority 3b: mob effect icons across all namespaces (aliased as <ns>:mob_effect/<name>).
        appendResources(rt, builder, skippedOversize, scratch,
            rm.listResources("textures/mob_effect", id -> id.getPath().endsWith(".png")),
            0, pendingRequired, acceptedRequired);
        // Priority 3c: textures explicitly requested via Ui.sprite_require (before large GUI sheets).
        appendRequiredSprites(builder, skippedOversize, scratch, rm, required, acceptedRequired, publishedReqOut);
        // Priority 4: remaining vanilla GUI sheets (excluding large title panorama backdrops).
        appendResources(rt, builder, skippedOversize, scratch,
            rm.listResources("textures/gui", id ->
                "minecraft".equals(id.getNamespace())
                    && id.getPath().endsWith(".png")
                    && !id.getPath().startsWith("textures/gui/sprites/")
                    && !id.getPath().startsWith("textures/gui/title/background/")));

        int totalSkipped = builder.skippedOverBudget() + skippedOversize[0];
        if (totalSkippedOut != null) {
            totalSkippedOut[0] = totalSkipped;
        }
        if (totalSkipped > 0 && rt != null) {
            rt.diagnostics().warn(
                "HOST_SPRITES_BUDGET",
                "Skipped " + totalSkipped + " oversized host sprite PNG(s) while building MSPR epoch=" + epoch
            );
        }
        return builder.build();
    }

    private static void appendRequiredSprites(
        HostAssetsCodec.SpriteBundleBuilder builder,
        int[] skippedOversize,
        ReadScratch scratch,
        ResourceManager rm,
        List<String> required,
        java.util.Set<Identifier> acceptedRequired,
        java.util.Set<String> publishedReqOut
    ) {
        if (required == null || required.isEmpty() || rm == null) {
            return;
        }
        ArrayList<String> ordered = new ArrayList<>(required);
        ordered.sort(String::compareTo);
        for (String raw : ordered) {
            if (!HostAssetsCodec.isValidRequiredSpritePath(raw)) {
                continue;
            }
            Identifier id = Identifier.tryParse(raw);
            if (id == null) {
                continue;
            }
            if (acceptedRequired != null && acceptedRequired.contains(id)) {
                if (publishedReqOut != null) {
                    publishedReqOut.add(raw);
                }
                continue;
            }
            Optional<Resource> opt;
            try {
                opt = rm.getResource(id);
            } catch (RuntimeException ex) {
                continue;
            }
            if (opt == null || opt.isEmpty()) {
                continue;
            }
            Resource res = opt.get();
            byte[] bytes = readValidatedRequiredPng(res, scratch);
            if (bytes == null) {
                skippedOversize[0]++;
                continue;
            }
            int flags = 0;
            int frameW = 0;
            int frameH = 0;
            if (HostAssetsCodec.isAnimatedFluidPath(id.getPath())) {
                flags |= HostAssetsCodec.MSPR_FLAG_FIRST_FRAME;
            }
            int animDims = readAnimatedFrameDims(res, bytes);
            if (animDims != 0) {
                flags |= HostAssetsCodec.MSPR_FLAG_FIRST_FRAME;
                frameW = animDims & 0xFFFF;
                frameH = (animDims >>> 16) & 0xFFFF;
            }
            if (isPackOverride(res)) {
                flags |= HostAssetsCodec.MSPR_FLAG_PACK_OVERRIDE;
            }
            int beforeSkip = builder.skippedOverBudget();
            boolean added = builder.addOwned(id.getNamespace(), id.getPath(), bytes, flags, frameW, frameH);
            if (publishedReqOut != null && (added || builder.skippedOverBudget() == beforeSkip)) {
                // Already present from a higher-priority folder also counts as published.
                publishedReqOut.add(raw);
            }
        }
    }

    /** Collects non-empty {@code MFLX} {@code still_tex}/{@code flow_tex} sprite IDs as {@code ns:textures/...png}. */
    static List<String> mflxFluidTextureIds(McntDefs.FluidDef[] defs) {
        if (defs == null || defs.length == 0) {
            return List.of();
        }
        ArrayList<String> out = new ArrayList<>();
        for (McntDefs.FluidDef fd : defs) {
            if (fd == null || fd.extras() == null) {
                continue;
            }
            addMflxTextureId(out, fd.extras().stillTex());
            addMflxTextureId(out, fd.extras().flowTex());
        }
        return out;
    }

    private static void addMflxTextureId(List<String> out, String spriteId) {
        if (spriteId == null || spriteId.isEmpty()) {
            return;
        }
        int colon = spriteId.indexOf(':');
        if (colon <= 0 || colon + 1 >= spriteId.length()) {
            return;
        }
        String ns = spriteId.substring(0, colon);
        String texPath = HostAssetsCodec.spritePathToTexturePath(spriteId.substring(colon + 1));
        if (texPath != null) {
            out.add(ns + ":" + texPath);
        }
    }

    private static Map<Identifier, Resource> collectMflxFluidSprites(
        McntDefs.FluidDef[] defs,
        ResourceManager rm
    ) {
        List<String> ids = mflxFluidTextureIds(defs);
        if (ids.isEmpty() || rm == null) {
            return Map.of();
        }
        HashMap<Identifier, Resource> found = new HashMap<>();
        for (String raw : ids) {
            Identifier id = Identifier.tryParse(raw);
            if (id == null || found.containsKey(id)) {
                continue;
            }
            Optional<Resource> res = rm.getResource(id);
            if (res.isPresent()) {
                found.put(id, res.get());
            }
        }
        return found;
    }

    private static void appendResources(
        HostCoreRuntime rt,
        HostAssetsCodec.SpriteBundleBuilder builder,
        int[] skippedOversize,
        ReadScratch scratch,
        Map<Identifier, Resource> found
    ) {
        appendResources(rt, builder, skippedOversize, scratch, found, 0, null, null);
    }

    private static void appendResources(
        HostCoreRuntime rt,
        HostAssetsCodec.SpriteBundleBuilder builder,
        int[] skippedOversize,
        ReadScratch scratch,
        Map<Identifier, Resource> found,
        int extraFlags,
        java.util.Set<Identifier> pendingRequired,
        java.util.Set<Identifier> acceptedRequired
    ) {
        if (found == null || found.isEmpty()) {
            return;
        }
        ArrayList<Map.Entry<Identifier, Resource>> ordered = new ArrayList<>(found.entrySet());
        ordered.sort(Comparator.comparing(e -> e.getKey().toString()));
        for (Map.Entry<Identifier, Resource> entry : ordered) {
            Identifier id = entry.getKey();
            Resource res = entry.getValue();
            if (id == null || res == null) {
                continue;
            }
            byte[] bytes;
            try (InputStream in = res.open()) {
                bytes = readBounded(in, HostAssetsCodec.MSPR_MAX_PNG_BYTES, scratch);
            } catch (IOException | RuntimeException ex) {
                if (rt != null) rt.diagnostics().warn(
                    "HOST_SPRITE_READ",
                    "Skipped unreadable sprite " + id + " from " + res.sourcePackId() + ": " + ex
                );
                continue;
            }
            if (bytes == null) {
                skippedOversize[0]++;
                continue;
            }
            if (bytes.length == 0) {
                continue;
            }
            int flags = extraFlags;
            int frameW = 0;
            int frameH = 0;
            String path = id.getPath();
            if (HostAssetsCodec.isAnimatedFluidPath(path)) {
                flags |= HostAssetsCodec.MSPR_FLAG_FIRST_FRAME;
            }
            int animDims = readAnimatedFrameDims(res, bytes);
            if (animDims != 0) {
                flags |= HostAssetsCodec.MSPR_FLAG_FIRST_FRAME;
                frameW = animDims & 0xFFFF;
                frameH = (animDims >>> 16) & 0xFFFF;
            }
            if (isPackOverride(res)) {
                flags |= HostAssetsCodec.MSPR_FLAG_PACK_OVERRIDE;
            }
            boolean added = builder.addOwned(id.getNamespace(), path, bytes, flags, frameW, frameH);
            if (added && pendingRequired != null && pendingRequired.contains(id) && hasValidRequiredPngDims(bytes)) {
                acceptedRequired.add(id);
            }
        }
    }

    private static int readAnimatedFrameDims(Resource res, byte[] pngBytes) {
        try {
            Optional<AnimationMetadataSection> anim = res.metadata().getSection(AnimationMetadataSection.TYPE);
            return anim.isPresent() ? computeAnimatedFrameDims(anim.get(), pngBytes) : 0;
        } catch (IOException | RuntimeException ex) {
            return 0;
        }
    }

    /**
     * Resolves packed {@code MSPR} frame-0 dimensions ({@link HostAssetsCodec#packFrameDims}) for
     * a PNG with {@link AnimationMetadataSection} metadata. Returns {@code 0} when {@code anim} is
     * null, the PNG header is unreadable, the resolved frame size does not evenly divide the image,
     * or the sprite is already a single frame ({@code fw == imgW && fh == imgH}).
     */
    static int computeAnimatedFrameDims(AnimationMetadataSection anim, byte[] pngBytes) {
        if (anim == null) {
            return 0;
        }
        long dims = HostAssetsCodec.peekPngDimensions(pngBytes);
        if (dims == 0L) {
            return 0;
        }
        int imgW = (int) (dims >>> 32);
        int imgH = (int) dims;
        FrameSize fs = anim.calculateFrameSize(imgW, imgH);
        int fw = fs.width();
        int fh = fs.height();
        if (fw <= 0 || fh <= 0 || fw > imgW || fh > imgH || (imgW % fw) != 0 || (imgH % fh) != 0) {
            return 0;
        }
        if (fw == imgW && fh == imgH) {
            return 0;
        }
        return HostAssetsCodec.packFrameDims(fw, fh);
    }

    static final int READ_SCRATCH_BUF_BYTES = 8192;
    static final int READ_SCRATCH_INIT_ACC_BYTES = 1024;
    static final int READ_SCRATCH_MAX_RETAIN_BYTES = 64 * 1024;

    /**
     * Per-bundle-build transfer buffer and bounded accumulator for reading sprite PNG streams.
     * Resets between resources and shrinks the accumulator back to
     * {@link #READ_SCRATCH_INIT_ACC_BYTES} after any resource larger than
     * {@link #READ_SCRATCH_MAX_RETAIN_BYTES}. Returned {@code byte[]} arrays are freshly sized and
     * owned by the caller.
     */
    static final class ReadScratch {
        final byte[] hdr = new byte[24];
        final byte[] buf = new byte[READ_SCRATCH_BUF_BYTES];
        private byte[] acc = new byte[READ_SCRATCH_INIT_ACC_BYTES];
        private int len;

        void reset() {
            len = 0;
            if (acc.length > READ_SCRATCH_MAX_RETAIN_BYTES) {
                acc = new byte[READ_SCRATCH_INIT_ACC_BYTES];
            }
        }

        int retainedCapacity() {
            return acc.length;
        }

        void append(byte[] src, int off, int count, int maxBytes) {
            int need = len + count;
            if (need > acc.length) {
                int grown = acc.length << 1;
                if (grown < need || grown < 0) {
                    grown = need;
                }
                if (grown > maxBytes) {
                    grown = maxBytes;
                }
                acc = java.util.Arrays.copyOf(acc, grown);
            }
            System.arraycopy(src, off, acc, len, count);
            len = need;
        }

        byte[] toByteArray() {
            return java.util.Arrays.copyOf(acc, len);
        }
    }

    static byte[] readBounded(InputStream in, int maxBytes, ReadScratch scratch) throws IOException {
        scratch.reset();
        try {
            byte[] buf = scratch.buf;
            int total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                if (n > maxBytes - total) {
                    return null;
                }
                if (n > 0) {
                    scratch.append(buf, 0, n, maxBytes);
                    total += n;
                }
            }
            return scratch.toByteArray();
        } finally {
            scratch.reset();
        }
    }
}
