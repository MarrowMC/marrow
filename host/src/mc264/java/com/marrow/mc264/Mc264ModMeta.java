package com.marrow.mc264;

import com.google.common.collect.ImmutableList;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ScreenMetaCodec;
import com.marrow.hostcore.VersionPolicy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.RandomAccess;
import net.minecraft.SharedConstants;
import net.minecraft.WorldVersion;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackRepository;

/**
 * Publishes read-only runtime info keys ({@code marrow.version}, {@code mc.version},
 * {@code mc.stable}, {@code java.*}) and client resource-pack overlay flags
 * ({@code ui.high_contrast}, {@code ui.programmer_art}), and loads the optional offline
 * {@code .marrow/update-cache.json} index into {@code marrow.mod_updates_region} ({@code MUP1}).
 *
 * <p>Never opens network sockets or exposes raw filesystem paths to mods.
 */
final class Mc264ModMeta {
    static final int OVERLAY_HIGH_CONTRAST = 1;
    static final int OVERLAY_PROGRAMMER_ART = 2;
    private static final int OVERLAY_ALL = OVERLAY_HIGH_CONTRAST | OVERLAY_PROGRAMMER_ART;

    private static int lastHighContrast = -1;
    private static int lastProgrammerArt = -1;
    private static Collection<Pack> lastSelectedPacks;
    private static int lastSelectedBits;
    private static boolean hostInfoPublished;
    private static long lastUpdateCacheMtime = Long.MIN_VALUE;

    private Mc264ModMeta() {}

    static void reset() {
        lastHighContrast = -1;
        lastProgrammerArt = -1;
        lastSelectedPacks = null;
        lastSelectedBits = 0;
        hostInfoPublished = false;
        lastUpdateCacheMtime = Long.MIN_VALUE;
    }

    /** Publishes read-only Marrow, Minecraft, and JVM info keys (safe on client and server). */
    static void publishHostInfo(HostCoreRuntime runtime) {
        if (runtime == null || !runtime.isInitialized() || !runtime.backend().isBound()) {
            return;
        }
        if (hostInfoPublished) {
            return;
        }
        runtime.setConfig("marrow.version", VersionPolicy.MARROW_VERSION);
        try {
            WorldVersion wv = SharedConstants.getCurrentVersion();
            if (wv != null) {
                runtime.setConfig("mc.version", safeProp(wv.name()));
                runtime.setConfig("mc.stable", wv.stable() ? "1" : "0");
            }
        } catch (Throwable ignored) {
            runtime.setConfig("mc.version", "26.4.1");
            runtime.setConfig("mc.stable", "1");
        }
        runtime.setConfig("java.version", safeProp(System.getProperty("java.version")));
        runtime.setConfig("java.vendor", safeProp(System.getProperty("java.vendor")));
        runtime.setConfig("java.vendor.url", safeProp(System.getProperty("java.vendor.url")));
        runtime.setConfig("java.vm.name", safeProp(System.getProperty("java.vm.name")));
        hostInfoPublished = true;
    }

    /** Syncs {@code ui.high_contrast} and {@code ui.programmer_art} from selected resource packs. */
    static void syncPackOverlays(Minecraft mc, HostCoreRuntime runtime) {
        if (mc == null || runtime == null || !runtime.isInitialized() || !runtime.backend().isBound()) {
            return;
        }
        PackRepository repo = mc.getResourcePackRepository();
        if (repo == null) {
            lastSelectedPacks = null;
            lastSelectedBits = 0;
            return;
        }
        int bits = readPackOverlayBits(repo);
        int hcBit = (bits & OVERLAY_HIGH_CONTRAST) != 0 ? 1 : 0;
        int paBit = (bits & OVERLAY_PROGRAMMER_ART) != 0 ? 1 : 0;
        if (hcBit != lastHighContrast && runtime.setConfig("ui.high_contrast", hcBit != 0 ? "1" : "0") == 0) {
            lastHighContrast = hcBit;
        }
        if (paBit != lastProgrammerArt && runtime.setConfig("ui.programmer_art", paBit != 0 ? "1" : "0") == 0) {
            lastProgrammerArt = paBit;
        }
    }

    /**
     * Reads {@link #OVERLAY_HIGH_CONTRAST} and {@link #OVERLAY_PROGRAMMER_ART} directly from
     * {@link PackRepository#getSelectedPacks()} without building a fresh ID set via
     * {@link PackRepository#getSelectedIds()}. Reuses the last computed bitmask when the
     * repository returns the exact same {@link ImmutableList} instance.
     */
    static int readPackOverlayBits(PackRepository repo) {
        if (repo == null) {
            return 0;
        }
        Collection<Pack> selected = repo.getSelectedPacks();
        if (selected == null || selected.isEmpty()) {
            return 0;
        }
        if (selected == lastSelectedPacks && selected instanceof ImmutableList<?>) {
            return lastSelectedBits;
        }
        int bits = scanPackOverlayBits(selected);
        if (selected instanceof ImmutableList<?>) {
            lastSelectedPacks = selected;
            lastSelectedBits = bits;
        } else {
            lastSelectedPacks = null;
            lastSelectedBits = 0;
        }
        return bits;
    }

    /** Scans {@code selected} without allocating an iterator for {@link RandomAccess} lists, stopping once both flags match. */
    static int scanPackOverlayBits(Collection<Pack> selected) {
        if (selected == null || selected.isEmpty()) {
            return 0;
        }
        int bits = 0;
        if (selected instanceof List<Pack> list && selected instanceof RandomAccess) {
            for (int i = 0, n = list.size(); i < n; i++) {
                bits |= overlayBitFor(list.get(i));
                if (bits == OVERLAY_ALL) {
                    return bits;
                }
            }
            return bits;
        }
        for (Pack pack : selected) {
            bits |= overlayBitFor(pack);
            if (bits == OVERLAY_ALL) {
                return bits;
            }
        }
        return bits;
    }

    private static int overlayBitFor(Pack pack) {
        if (pack == null) {
            return 0;
        }
        String id = pack.getId();
        if ("high_contrast".equals(id)) {
            return OVERLAY_HIGH_CONTRAST;
        }
        if ("programmer_art".equals(id)) {
            return OVERLAY_PROGRAMMER_ART;
        }
        return 0;
    }

    /**
     * Loads the optional offline {@code <gameDir>/.marrow/update-cache.json} (or
     * {@code -Dmarrow.updateCache=<path>}) when present and changed, publishing {@code MUP1} v1.
     */
    static void syncUpdateCache(Minecraft mc, HostCoreRuntime runtime) {
        if (runtime == null || !runtime.isInitialized() || !runtime.backend().isBound()) {
            return;
        }
        Path path = resolveUpdateCachePath(mc);
        if (path == null || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            if (lastUpdateCacheMtime != Long.MIN_VALUE) {
                lastUpdateCacheMtime = Long.MIN_VALUE;
                runtime.clearModUpdates();
            }
            return;
        }
        try {
            long size = Files.size(path);
            if (size <= 0 || size > ScreenMetaCodec.MUP1_MAX_BYTES) {
                return;
            }
            long mtime = Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis();
            if (mtime == lastUpdateCacheMtime) {
                return;
            }
            String json = Files.readString(path, StandardCharsets.UTF_8);
            List<ScreenMetaCodec.UpdateEntry> entries = ScreenMetaCodec.parseUpdateCacheJson(json);
            byte[] mup1 = ScreenMetaCodec.encodeMup1(entries);
            if (runtime.publishModUpdates(mup1)) {
                lastUpdateCacheMtime = mtime;
            }
        } catch (IOException e) {
            runtime.diagnostics().warn("MOD_UPDATE_CACHE_READ", "Could not read update cache: " + e.getMessage());
        }
    }

    private static Path resolveUpdateCachePath(Minecraft mc) {
        String override = System.getProperty("marrow.updateCache");
        if (override != null && !override.isBlank()) {
            return Path.of(override.trim());
        }
        if (mc == null || mc.gameDirectory == null) {
            return null;
        }
        return mc.gameDirectory.toPath().resolve(".marrow").resolve("update-cache.json");
    }

    private static String safeProp(String v) {
        if (v == null) return "";
        StringBuilder sb = new StringBuilder(Math.min(v.length(), 256));
        for (int i = 0; i < v.length() && sb.length() < 256; i++) {
            char c = v.charAt(i);
            if (c >= 0x20 && c != 0x7F) {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}