package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.InputDpiNormalizer;
import com.marrow.hostcore.KeybindCodec;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.OptionsAccess;
import com.marrow.hostcore.Xxh64;
import com.mojang.blaze3d.platform.InputConstants;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.ToggleKeyMapping;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/**
 * Client-only bridge for Marrow {@code TBL_KEYBIND} registration into {@link Options#keyMappings},
 * {@code MKB1} catalog mirroring (including {@code InputConstants.Key.NAME_MAP}), {@code MKS1} live
 * keybind state publishing, and {@code MKA1} mutation draining.
 *
 * <p>Uses {@code Mc264Hooks} and {@link OptionsAccess} with zero reflection. Listed in
 * {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}. Note: static initializers deliberately
 * avoid referencing {@link KeyMapping}, {@link KeyMapping.Category}, or {@link InputConstants} so
 * {@code <clinit>} hooks cannot trigger circular class initialization.
 */
public final class Mc264Keybinds {
    private static final int MAX_ACTIONS_PER_DRAIN = 256;
    private static final String MOD_MASK_FILE_NAME = "marrow-keybind-mods.txt";

    private static final Object LOCK = new Object();
    private static final WeakHashMap<KeyMapping, Integer> KEY_ORDER = new WeakHashMap<>();
    private static final HashMap<Identifier, KeyMapping.Category> CATEGORY_CACHE = new HashMap<>();
    private static final HashMap<String, ModBinding> MOD_BY_NAME = new HashMap<>();
    private static final HashMap<Long, ModBinding> MOD_BY_DEF_HASH = new HashMap<>();
    private static final HashMap<String, Integer> SAVED_MOD_MASKS = new HashMap<>();

    private static volatile List<KeyMapping.Category> capturedSortOrder;
    private static volatile Map<String, InputConstants.Key> capturedNameMap;
    private static boolean categoriesSeeded;
    private static boolean savedModMasksLoaded;
    private static File lastOptionsFile;

    private static volatile boolean catalogDirty = true;
    private static HostCoreRuntime lastRegisteredRuntime;
    private static long lastRegisteredDefRev = -1L;
    /** Tracked separately from {@link #lastOptionsArray} so disabled catalog mirroring still caches registration. */
    private static KeyMapping[] lastRegisteredOptionsArray;
    private static long revision;
    private static Language lastLanguage;
    private static KeyMapping[] lastOptionsArray;
    private static boolean lastPublished;
    private static int lastTruncatedTotal;

    private static KeyMapping[] snapMappings = new KeyMapping[0];
    private static ModBinding[] snapModBindings = new ModBinding[0];
    private static InputConstants.Key[] snapKeys = new InputConstants.Key[0];
    private static final HashMap<Long, KeyMapping> SNAP_BY_HASH = new HashMap<>();
    private static byte[] lastDownBits = new byte[0];
    private static byte[] curDownBits = new byte[0];
    private static byte[] curPressedBits = new byte[0];
    private static byte[] mks1Scratch = new byte[0];
    private static boolean hasSentStateForRev;
    // Set by KeyMapping.{setDown,click,release} tail hooks (and catalog/reset/activation paths) so
    // idle client ticks skip scanning snapMappings when neither KeyMapping state nor context changed.
    private static volatile boolean liveStateDirty = true;
    private static boolean snapHasGuiModBindings;
    private static boolean snapHasUniversalModBindings;
    private static boolean snapHasModMaskBindings;
    private static boolean snapHasCustomKeyMapping;
    private static boolean lastSyncedScreenOpen;
    private static boolean lastSyncedInGame;
    private static int lastSyncedMods;
    private static final byte[] MKA1_SCRATCH = new byte[KeybindCodec.MKA1_RECORD_BYTES];
    private static boolean applyingMutation;

    private static final class ModBinding {
        final McntDefs.KeybindDef def;
        final String mappingName;
        final long defIdHash;
        final int defaultModMask;
        final int context;
        final KeyMapping mapping;
        int modMask;

        ModBinding(McntDefs.KeybindDef def, String mappingName, KeyMapping mapping) {
            this.def = def;
            this.mappingName = mappingName;
            this.defIdHash = def.idHash();
            this.defaultModMask = def.modMask() & McntDefs.KEYMOD_MASK;
            this.context = def.context();
            this.mapping = mapping;
            this.modMask = this.defaultModMask;
        }
    }

    /** {@link KeyMapping} subclass for Marrow {@code TBL_KEYBIND} entries with context-aware {@link #same}. */
    private static final class MarrowKeyMapping extends KeyMapping {
        final int context;
        ModBinding owner;

        MarrowKeyMapping(String name, InputConstants.Type type, int keyCode, Category category, int context) {
            super(name, type, keyCode, category);
            this.context = context;
        }

        @Override
        public boolean same(KeyMapping other) {
            if (!super.same(other)) {
                return false;
            }
            int myMods = owner != null ? owner.modMask : 0;
            if (other instanceof MarrowKeyMapping mk) {
                int otherMods = mk.owner != null ? mk.owner.modMask : 0;
                return myMods == otherMods && KeybindCodec.contextsOverlap(this.context, mk.context);
            }
            return myMods == 0;
        }
    }

    private Mc264Keybinds() {}

    /** Tail hook on {@code KeyMapping.<init>(String, Type, int, Category, int)}. */
    public static void onKeyMappingCreated(KeyMapping km, int order) {
        if (km == null) {
            return;
        }
        synchronized (LOCK) {
            KEY_ORDER.put(km, Integer.valueOf(order));
            catalogDirty = true;
            liveStateDirty = true;
        }
    }

    /** Tail hook on {@code KeyMapping.setKey(InputConstants.Key)}. */
    public static void onKeyMappingSetKey(KeyMapping km) {
        if (km == null) {
            return;
        }
        synchronized (LOCK) {
            if (!applyingMutation) {
                catalogDirty = true;
                liveStateDirty = true;
            }
        }
    }

    /**
     * Tail hook on {@code KeyMapping.setDown(boolean)}, {@code KeyMapping.click(InputConstants.Key)},
     * and {@code KeyMapping.release()}. Marks the {@code MKS1} live-state mirror dirty without
     * acquiring {@link #LOCK} or issuing redundant volatile stores while already dirty.
     */
    public static void onKeyMappingStateChanged() {
        if (!liveStateDirty) {
            liveStateDirty = true;
        }
    }

    /** Tail hook on {@code KeyMapping$Category.<clinit>()}; captures the live {@code SORT_ORDER} list. */
    @SuppressWarnings("unchecked")
    public static void onCategoryClinit(List<?> sortOrder) {
        if (sortOrder != null) {
            capturedSortOrder = (List<KeyMapping.Category>) sortOrder;
        }
    }

    /** Tail hook on {@code InputConstants$Key.<clinit>()}; captures the live {@code NAME_MAP}. */
    @SuppressWarnings("unchecked")
    public static void onInputKeyClinit(Map<?, ?> nameMap) {
        if (nameMap != null) {
            capturedNameMap = (Map<String, InputConstants.Key>) nameMap;
        }
    }

    /** Head hook on {@code Options.load()}; appends loaded {@code TBL_KEYBIND}s before {@code options.txt} is parsed. */
    public static void onOptionsLoadHead(Options options) {
        if (options == null) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        HostCoreRuntime rt = ad != null ? ad.hostRuntime() : null;
        synchronized (LOCK) {
            File optFile = options instanceof OptionsAccess oa ? oa.marrow$optionsFile() : null;
            if (optFile != null) {
                lastOptionsFile = optFile;
                loadSavedModMasksLocked(optFile);
            }
            if (rt != null && !rt.isDedicatedServer()) {
                long defRev = rt.keybindDefsRevision();
                registerIntoOptionsLocked(options, rt, defRev, rt.keybindDefs(), false);
            }
        }
    }

    /** Tail hook on {@code Options.load()}; marks the mirrored catalog dirty. */
    public static void onOptionsLoadTail(Options options) {
        synchronized (LOCK) {
            catalogDirty = true;
            liveStateDirty = true;
        }
    }

    /** Marks the mirrored catalog dirty (for example after a resource/language reload). */
    static void markDirty() {
        catalogDirty = true;
        liveStateDirty = true;
    }

    /** Resets per-runtime publish markers across adapter reset or shutdown (keeps JVM-lifetime class captures). */
    static void reset() {
        synchronized (LOCK) {
            catalogDirty = true;
            liveStateDirty = true;
            lastRegisteredRuntime = null;
            lastRegisteredDefRev = -1L;
            lastRegisteredOptionsArray = null;
            lastLanguage = null;
            lastOptionsArray = null;
            lastPublished = false;
            lastTruncatedTotal = 0;
            hasSentStateForRev = false;
            snapHasGuiModBindings = false;
            snapHasUniversalModBindings = false;
            snapHasModMaskBindings = false;
            snapHasCustomKeyMapping = false;
            lastSyncedScreenOpen = false;
            lastSyncedInGame = false;
            lastSyncedMods = 0;
            snapMappings = new KeyMapping[0];
            snapModBindings = new ModBinding[0];
            snapKeys = new InputConstants.Key[0];
            SNAP_BY_HASH.clear();
            lastDownBits = new byte[0];
            curDownBits = new byte[0];
            curPressedBits = new byte[0];
        }
    }

    /** Ensures all loaded {@code TBL_KEYBIND} entries are appended to {@code mc.options.keyMappings}. */
    static void ensureRegistered(Minecraft mc, HostCoreRuntime rt) {
        if (mc == null || mc.options == null || rt == null || rt.isDedicatedServer()) {
            return;
        }
        long defRev = rt.keybindDefsRevision();
        KeyMapping[] curMappings = mc.options.keyMappings;
        synchronized (LOCK) {
            if (rt == lastRegisteredRuntime && defRev == lastRegisteredDefRev
                && curMappings == lastRegisteredOptionsArray) {
                return;
            }
            // Read revision before cloning so a concurrent replacement is never masked by a stale snapshot.
            defRev = rt.keybindDefsRevision();
            McntDefs.KeybindDef[] defs = rt.keybindDefs();
            File optFile = mc.options instanceof OptionsAccess oa ? oa.marrow$optionsFile() : lastOptionsFile;
            if (optFile != null && !savedModMasksLoaded) {
                lastOptionsFile = optFile;
                loadSavedModMasksLocked(optFile);
            }
            if (registerIntoOptionsLocked(mc.options, rt, defRev, defs, true)) {
                KeyMapping.resetMapping();
                catalogDirty = true;
            }
        }
    }

    /**
     * Synchronizes {@code TBL_KEYBIND} registration, the {@code MKB1} catalog snapshot (only when
     * dirty or language changed), and {@code MKS1} live down/pressed bitsets (only on delta/click).
     * Works both in-world and on {@code TitleScreen} ({@code mc.level == null}).
     */
    static void sync(Minecraft mc, HostCoreRuntime rt, boolean marrowScreenOpen, int heldGlfwMouseButtons) {
        if (mc == null || mc.options == null || rt == null || rt.isDedicatedServer() || !rt.isInitialized()) {
            return;
        }
        ensureRegistered(mc, rt);
        boolean mirrorActive = rt.isKeybindMirrorActive();
        if (!rt.isKeybindCatalogActive()) {
            synchronized (LOCK) {
                if (lastPublished || rt.hasKeybindsRegion()) {
                    rt.clearKeybindsRegion();
                    lastPublished = false;
                    hasSentStateForRev = false;
                    liveStateDirty = true;
                }
            }
            return;
        }
        if (rt.isKeybindWriteActive()) {
            rt.keybindActionRing();
        }
        Language lang = Language.getInstance();
        synchronized (LOCK) {
            boolean regionLost = lastPublished && !rt.hasKeybindsRegion();
            if (catalogDirty || regionLost || lang != lastLanguage || mc.options.keyMappings != lastOptionsArray) {
                publishCatalogLocked(mc.options, rt, lang);
            }
            if (mirrorActive && lastPublished && revision != 0L) {
                syncLiveStateLocked(mc, rt, marrowScreenOpen, heldGlfwMouseButtons);
            } else if (!mirrorActive) {
                // Ensure an initial MKS1 snapshot is sent if CAP_INPUT/CAP_INPUT_WRITE activates later.
                hasSentStateForRev = false;
                liveStateDirty = true;
            }
        }
    }

    /**
     * Drains queued {@code MKA1} mutation records in FIFO order on the client thread, coalescing
     * duplicate {@code SAVE} calls into one {@link Options#save()} and immediately republishing
     * {@code MKB1} when any binding changed. Works when {@code mc.level == null}.
     */
    static int drainActions(Minecraft mc, HostCoreRuntime rt, boolean marrowScreenOpen, int heldGlfwMouseButtons) {
        if (mc == null || mc.options == null || rt == null || rt.isDedicatedServer() || !rt.isInitialized()) {
            return 0;
        }
        if (rt.keybindActionRingAddress() == 0L) {
            return 0;
        }
        if (!rt.isKeybindWriteActive()) {
            rt.clearKeybindActionRing();
            return 0;
        }
        int processed = 0;
        boolean mutated = false;
        boolean modMaskMutated = false;
        boolean wantSave = false;
        synchronized (LOCK) {
            applyingMutation = true;
            try {
                while (processed < MAX_ACTIONS_PER_DRAIN) {
                    int len = rt.pollKeybindAction(MKA1_SCRATCH);
                    if (len < 0) {
                        break;
                    }
                    processed++;
                    KeybindCodec.Action act = KeybindCodec.decodeMka1(MKA1_SCRATCH, len);
                    if (act == null) {
                        rt.diagnostics().warn("KEYBIND_ACTION_BAD", "Dropped malformed MKA1 record len=" + len);
                        continue;
                    }
                    switch (act.op()) {
                        case KeybindCodec.MKA1_OP_SET -> {
                            KeyMapping km = findMappingLocked(mc.options, act.idHash());
                            if (km == null) {
                                continue;
                            }
                            ModBinding mb = MOD_BY_NAME.get(km.getName());
                            if (act.modMask() != 0 && mb == null) {
                                continue;
                            }
                            InputConstants.Key target = resolveInputKey(act.keyType(), act.keyCode());
                            if (target == null) {
                                continue;
                            }
                            km.setKey(target);
                            if (mb != null && mb.modMask != act.modMask()) {
                                mb.modMask = act.modMask();
                                modMaskMutated = true;
                            }
                            mutated = true;
                        }
                        case KeybindCodec.MKA1_OP_RESET -> {
                            KeyMapping km = findMappingLocked(mc.options, act.idHash());
                            if (km == null) {
                                continue;
                            }
                            km.setKey(km.getDefaultKey());
                            ModBinding mb = MOD_BY_NAME.get(km.getName());
                            if (mb != null && mb.modMask != mb.defaultModMask) {
                                mb.modMask = mb.defaultModMask;
                                modMaskMutated = true;
                            }
                            mutated = true;
                        }
                        case KeybindCodec.MKA1_OP_RESET_ALL -> {
                            KeyMapping[] all = mc.options.keyMappings;
                            if (all != null) {
                                for (KeyMapping km : all) {
                                    if (km == null) {
                                        continue;
                                    }
                                    km.setKey(km.getDefaultKey());
                                    ModBinding mb = MOD_BY_NAME.get(km.getName());
                                    if (mb != null && mb.modMask != mb.defaultModMask) {
                                        mb.modMask = mb.defaultModMask;
                                        modMaskMutated = true;
                                    }
                                }
                                mutated = true;
                            }
                        }
                        case KeybindCodec.MKA1_OP_SAVE -> wantSave = true;
                        default -> {}
                    }
                }
            } finally {
                applyingMutation = false;
            }
            if (mutated) {
                KeyMapping.resetMapping();
                catalogDirty = true;
            }
            if (wantSave) {
                mc.options.save();
                if (modMaskMutated || !MOD_BY_NAME.isEmpty()) {
                    File optFile = mc.options instanceof OptionsAccess oa ? oa.marrow$optionsFile() : lastOptionsFile;
                    saveModMasksLocked(optFile, rt);
                }
            }
            if (mutated && rt.isKeybindCatalogActive()) {
                publishCatalogLocked(mc.options, rt, Language.getInstance());
                if (lastPublished && revision != 0L) {
                    syncLiveStateLocked(mc, rt, marrowScreenOpen, heldGlfwMouseButtons);
                }
            }
        }
        return processed;
    }

    private static InputConstants.Key resolveInputKey(int keyType, int keyCode) {
        if (!KeybindCodec.isValidTarget(keyType, keyCode, 0)) {
            return null;
        }
        if (keyType == KeybindCodec.KEY_TYPE_KEYBOARD) {
            return keyCode == 0 ? InputConstants.UNKNOWN : InputConstants.Type.KEYBOARD.getOrCreate(keyCode);
        }
        return InputConstants.Type.MOUSE.getOrCreate(keyCode);
    }

    private static KeyMapping findMappingLocked(Options options, long idHash) {
        if (idHash == 0L) {
            return null;
        }
        KeyMapping hit = SNAP_BY_HASH.get(Long.valueOf(idHash));
        if (hit != null) {
            return hit;
        }
        ModBinding mb = MOD_BY_DEF_HASH.get(Long.valueOf(idHash));
        if (mb != null) {
            return mb.mapping;
        }
        KeyMapping[] all = options.keyMappings;
        if (all != null) {
            for (KeyMapping km : all) {
                if (km != null && hashUtf8(km.getName()) == idHash) {
                    return km;
                }
            }
        }
        return null;
    }

    private static boolean registerIntoOptionsLocked(
        Options options, HostCoreRuntime rt, long defRev, McntDefs.KeybindDef[] defs, boolean reloadFromFile
    ) {
        if (defs == null || defs.length == 0) {
            lastRegisteredRuntime = rt;
            lastRegisteredDefRev = defRev;
            lastRegisteredOptionsArray = options.keyMappings;
            return false;
        }
        if (!(options instanceof OptionsAccess access)) {
            return false;
        }
        KeyMapping[] existing = options.keyMappings;
        if (existing == null) {
            return false;
        }
        Set<String> present = new HashSet<>(existing.length * 2 + defs.length);
        for (KeyMapping km : existing) {
            if (km != null) {
                present.add(km.getName());
            }
        }
        List<KeyMapping> added = new ArrayList<>();
        for (McntDefs.KeybindDef def : defs) {
            if (def == null || def.id().isEmpty() || def.category().isEmpty()) {
                continue;
            }
            String mappingName = McntDefs.keyMappingName(def.id());
            if (mappingName.isEmpty()) {
                continue;
            }
            ModBinding mb = MOD_BY_NAME.get(mappingName);
            if (mb == null) {
                KeyMapping existingKm = KeyMapping.get(mappingName);
                KeyMapping km;
                if (existingKm != null) {
                    km = existingKm;
                } else {
                    String ns = McntDefs.namespaceOf(def.id());
                    KeyMapping.Category cat = resolveCategoryLocked(def.category(), ns.isEmpty() ? "marrow" : ns);
                    if (cat == null) {
                        continue;
                    }
                    if (def.keyType() == McntDefs.KEYTYPE_MOUSE) {
                        km = new MarrowKeyMapping(mappingName, InputConstants.Type.MOUSE, def.defaultKey(), cat, def.context());
                    } else {
                        int sdlCode = glfwDefaultToSdl(def.defaultKey());
                        km = new MarrowKeyMapping(mappingName, InputConstants.Type.KEYBOARD, sdlCode, cat, def.context());
                    }
                }
                mb = new ModBinding(def, mappingName, km);
                if (km instanceof MarrowKeyMapping mk) {
                    mk.owner = mb;
                }
                Integer savedMod = SAVED_MOD_MASKS.get(mappingName);
                if (savedMod != null) {
                    mb.modMask = savedMod.intValue() & McntDefs.KEYMOD_MASK;
                }
                MOD_BY_NAME.put(mappingName, mb);
                if (def.idHash() != 0L) {
                    MOD_BY_DEF_HASH.putIfAbsent(Long.valueOf(def.idHash()), mb);
                }
            }
            if (present.add(mappingName)) {
                added.add(mb.mapping);
            }
        }
        lastRegisteredRuntime = rt;
        lastRegisteredDefRev = defRev;
        if (added.isEmpty()) {
            lastRegisteredOptionsArray = existing;
            return false;
        }
        KeyMapping[] merged = Arrays.copyOf(existing, existing.length + added.size());
        for (int i = 0; i < added.size(); i++) {
            merged[existing.length + i] = added.get(i);
        }
        access.marrow$setKeyMappings(merged);
        lastRegisteredOptionsArray = merged;
        if (reloadFromFile) {
            applySavedBindingsForAddedLocked(access.marrow$optionsFile(), added);
        }
        catalogDirty = true;
        return true;
    }

    /** Converts a {@code TBL_KEYBIND} GLFW default keycode to an SDL3 USB scancode ({@code 0} = unbound). */
    static int glfwDefaultToSdl(int glfwKey) {
        if (glfwKey <= 0) {
            return InputConstants.UNKNOWN.getValue();
        }
        int sdl = InputDpiNormalizer.glfwToSdlScancode(glfwKey);
        return sdl > 0 ? sdl : InputConstants.UNKNOWN.getValue();
    }

    private static void seedCategoriesLocked() {
        if (categoriesSeeded) {
            return;
        }
        categoriesSeeded = true;
        KeyMapping.Category[] builtins = {
            KeyMapping.Category.MOVEMENT,
            KeyMapping.Category.MISC,
            KeyMapping.Category.MULTIPLAYER,
            KeyMapping.Category.GAMEPLAY,
            KeyMapping.Category.INVENTORY,
            KeyMapping.Category.CREATIVE,
            KeyMapping.Category.SPECTATOR,
            KeyMapping.Category.DEBUG,
        };
        for (KeyMapping.Category c : builtins) {
            if (c != null) {
                CATEGORY_CACHE.put(c.id(), c);
            }
        }
        List<KeyMapping.Category> order = capturedSortOrder;
        if (order != null) {
            for (KeyMapping.Category c : order) {
                if (c != null) {
                    CATEGORY_CACHE.putIfAbsent(c.id(), c);
                }
            }
        }
    }

    /**
     * Resolves or registers a {@link KeyMapping.Category} for {@code raw}, caching every instance
     * so {@link KeyMapping.Category#register(Identifier)} never throws on duplicates.
     */
    static KeyMapping.Category resolveCategory(String raw, String fallbackNs) {
        synchronized (LOCK) {
            return resolveCategoryLocked(raw, fallbackNs);
        }
    }

    private static KeyMapping.Category resolveCategoryLocked(String raw, String fallbackNs) {
        seedCategoriesLocked();
        String[] parts = McntDefs.parseKeybindCategory(raw, fallbackNs);
        if (parts == null) {
            return null;
        }
        Identifier id = Identifier.tryBuild(parts[0], parts[1]);
        if (id == null) {
            return null;
        }
        KeyMapping.Category cached = CATEGORY_CACHE.get(id);
        if (cached != null) {
            return cached;
        }
        List<KeyMapping.Category> order = capturedSortOrder;
        if (order != null) {
            for (KeyMapping.Category c : order) {
                if (c != null && id.equals(c.id())) {
                    CATEGORY_CACHE.put(id, c);
                    return c;
                }
            }
        }
        KeyMapping.Category created = KeyMapping.Category.register(id);
        CATEGORY_CACHE.put(id, created);
        return created;
    }

    private static void applySavedBindingsForAddedLocked(File optionsFile, List<KeyMapping> added) {
        if (optionsFile == null || !optionsFile.isFile() || added.isEmpty()) {
            return;
        }
        HashMap<String, KeyMapping> wanted = new HashMap<>(added.size() * 2);
        for (KeyMapping km : added) {
            wanted.put("key_" + km.getName(), km);
        }
        try (BufferedReader br = Files.newBufferedReader(optionsFile.toPath(), StandardCharsets.UTF_8)) {
            String line;
            while ((line = br.readLine()) != null) {
                int colon = line.indexOf(':');
                if (colon <= 4) {
                    continue;
                }
                String k = line.substring(0, colon);
                KeyMapping km = wanted.get(k);
                if (km == null) {
                    continue;
                }
                String val = line.substring(colon + 1).trim();
                if (!val.isEmpty()) {
                    try {
                        km.setKey(InputConstants.getKey(val));
                    } catch (IllegalArgumentException ignored) {
                        // Ignore malformed saved key names just like vanilla Options.processOptions.
                    }
                }
            }
        } catch (IOException ignored) {
            // Leave defaults in place when options.txt cannot be read.
        }
    }

    private static Path modMaskFile(File optionsFile) {
        if (optionsFile == null) {
            return null;
        }
        File parent = optionsFile.getParentFile();
        if (parent == null) {
            return null;
        }
        return parent.toPath().resolve("config").resolve(MOD_MASK_FILE_NAME);
    }

    private static void loadSavedModMasksLocked(File optionsFile) {
        savedModMasksLoaded = true;
        SAVED_MOD_MASKS.clear();
        Path p = modMaskFile(optionsFile);
        if (p == null || !Files.isRegularFile(p)) {
            return;
        }
        try (BufferedReader br = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
            String line;
            while ((line = br.readLine()) != null) {
                int eq = line.indexOf('=');
                if (eq <= 0 || eq >= line.length() - 1) {
                    continue;
                }
                String name = line.substring(0, eq).trim();
                String val = line.substring(eq + 1).trim();
                try {
                    int mask = Integer.parseInt(val) & McntDefs.KEYMOD_MASK;
                    SAVED_MOD_MASKS.put(name, Integer.valueOf(mask));
                    ModBinding mb = MOD_BY_NAME.get(name);
                    if (mb != null) {
                        mb.modMask = mask;
                    }
                } catch (NumberFormatException ignored) {
                    // Skip malformed line.
                }
            }
        } catch (IOException ignored) {
            // Keep default modifier masks if unreadable.
        }
    }

    private static void saveModMasksLocked(File optionsFile, HostCoreRuntime rt) {
        Path p = modMaskFile(optionsFile);
        if (p == null) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (ModBinding mb : MOD_BY_NAME.values()) {
            if (mb.modMask != mb.defaultModMask) {
                sb.append(mb.mappingName).append('=').append(mb.modMask & McntDefs.KEYMOD_MASK).append('\n');
            }
        }
        try {
            if (sb.length() == 0) {
                Files.deleteIfExists(p);
                return;
            }
            Path dir = p.getParent();
            if (dir != null) {
                Files.createDirectories(dir);
            }
            Files.writeString(p, sb.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            if (rt != null) {
                rt.diagnostics().warn("KEYBIND_MODS_SAVE_FAIL", "Failed saving keybind modifiers: " + e.getMessage());
            }
        }
    }

    private static void publishCatalogLocked(Options options, HostCoreRuntime rt, Language lang) {
        KeyMapping[] raw = options.keyMappings;
        if (raw == null) {
            return;
        }
        // Ensure InputConstants.Type.<clinit> has populated InputConstants.Key.NAME_MAP.
        InputConstants.Type.values();
        seedCategoriesLocked();

        List<KeyMapping> valid = new ArrayList<>(raw.length);
        for (KeyMapping km : raw) {
            if (km != null) {
                valid.add(km);
            }
        }
        KeyMapping[] sorted = valid.toArray(new KeyMapping[0]);
        Arrays.sort(sorted);
        int n = Math.min(sorted.length, KeybindCodec.MKB1_MAX_KEYBINDS);
        if (sorted.length > n) {
            if (lastTruncatedTotal != sorted.length) {
                lastTruncatedTotal = sorted.length;
                rt.diagnostics().warn(
                    "KEYBIND_MKB1_TRUNCATED",
                    "Combined keybind catalog has " + sorted.length + " entries, exceeding capacity "
                        + KeybindCodec.MKB1_MAX_KEYBINDS + " (omitted " + (sorted.length - n) + ")"
                );
            }
        } else {
            lastTruncatedTotal = 0;
        }

        List<KeyMapping.Category> sortOrder = capturedSortOrder;
        int[] keyTypes = new int[n];
        int[] keyCodes = new int[n];
        int[] modMasks = new int[n];
        int[] contexts = new int[n];
        boolean[] unbound = new boolean[n];
        InputConstants.Key[] keys = new InputConstants.Key[n];
        ModBinding[] mbs = new ModBinding[n];
        for (int i = 0; i < n; i++) {
            KeyMapping km = sorted[i];
            InputConstants.Key curKey = safeCurrentKey(km);
            keys[i] = curKey;
            keyTypes[i] = curKey.getType() == InputConstants.Type.MOUSE
                ? KeybindCodec.KEY_TYPE_MOUSE
                : KeybindCodec.KEY_TYPE_KEYBOARD;
            keyCodes[i] = curKey.getValue();
            unbound[i] = km.isUnbound() || curKey.equals(InputConstants.UNKNOWN);
            ModBinding mb = MOD_BY_NAME.get(km.getName());
            mbs[i] = mb;
            modMasks[i] = mb != null ? (mb.modMask & McntDefs.KEYMOD_MASK) : 0;
            contexts[i] = mb != null ? mb.context : McntDefs.KEYCTX_UNIVERSAL;
        }
        boolean[] conflict = KeybindCodec.computeConflicts(n, keyTypes, keyCodes, modMasks, contexts, unbound);

        List<KeybindCodec.KeybindEntry> entries = new ArrayList<>(n);
        SNAP_BY_HASH.clear();
        for (int i = 0; i < n; i++) {
            KeyMapping km = sorted[i];
            ModBinding mb = mbs[i];
            InputConstants.Key curKey = keys[i];
            InputConstants.Key defKey = km.getDefaultKey() != null ? km.getDefaultKey() : InputConstants.UNKNOWN;
            int defType = defKey.getType() == InputConstants.Type.MOUSE
                ? KeybindCodec.KEY_TYPE_MOUSE
                : KeybindCodec.KEY_TYPE_KEYBOARD;
            int defCode = defKey.getValue();
            int defMods = mb != null ? mb.defaultModMask : 0;
            boolean isDefault = km.isDefault() && modMasks[i] == defMods;
            int flags = 0;
            if (isDefault) flags |= KeybindCodec.FLAG_DEFAULT;
            if (unbound[i]) flags |= KeybindCodec.FLAG_UNBOUND;
            if (mb != null) flags |= KeybindCodec.FLAG_MOD | KeybindCodec.FLAG_SUPPORTS_MODS;
            if (km instanceof ToggleKeyMapping) flags |= KeybindCodec.FLAG_TOGGLE;
            if (conflict[i]) flags |= KeybindCodec.FLAG_CONFLICT;

            KeyMapping.Category cat = km.getCategory();
            String catKey = cat != null && cat.id() != null
                ? cat.id().toLanguageKey("key.category")
                : "key.category.minecraft.misc";
            String catLabel = cat != null ? safeString(cat.label()) : catKey;
            int catOrd = 0;
            if (sortOrder != null && cat != null) {
                int idx = sortOrder.indexOf(cat);
                catOrd = idx >= 0 ? idx : sortOrder.size();
            }
            Integer ordObj = KEY_ORDER.get(km);
            int ord = ordObj != null ? ordObj.intValue() : 0;
            String nameKey = km.getName() != null ? km.getName() : "";
            long idHash = hashUtf8(nameKey);
            long defIdHash = mb != null ? mb.defIdHash : 0L;
            long catHash = hashUtf8(catKey);
            if (idHash != 0L) {
                SNAP_BY_HASH.putIfAbsent(Long.valueOf(idHash), km);
            }
            if (defIdHash != 0L) {
                SNAP_BY_HASH.putIfAbsent(Long.valueOf(defIdHash), km);
            }
            entries.add(new KeybindCodec.KeybindEntry(
                idHash,
                defIdHash,
                catHash,
                flags,
                catOrd,
                ord,
                keyCodes[i],
                defCode,
                modMasks[i],
                defMods,
                keyTypes[i],
                defType,
                contexts[i],
                nameKey,
                safeString(Component.translatable(nameKey)),
                catKey,
                catLabel,
                curKey.getName(),
                safeString(km.getTranslatedKeyMessage()),
                defKey.getName(),
                safeString(defKey.getDisplayName())
            ));
        }

        List<KeybindCodec.KnownKeyEntry> known = buildKnownKeys();
        long nextRev = revision == 0L ? 1L : revision + 1L;
        if (nextRev == 0L) {
            nextRev = 1L;
        }
        byte[] mkb1 = KeybindCodec.encodeMkb1(nextRev, entries, known);
        if (mkb1 == null) {
            rt.diagnostics().warn("KEYBIND_MKB1_OVERFLOW", "MKB1 keybind snapshot exceeded max size");
            return;
        }
        if (!rt.publishKeybindsRegion(mkb1)) {
            return;
        }
        revision = nextRev;
        lastLanguage = lang;
        lastOptionsArray = raw;
        catalogDirty = false;
        lastPublished = true;
        snapMappings = n == sorted.length ? sorted : Arrays.copyOf(sorted, n);
        snapModBindings = mbs;
        snapKeys = keys;
        recomputeSnapshotFlagsLocked();
        int bitBytes = (n + 7) / 8;
        lastDownBits = new byte[bitBytes];
        curDownBits = new byte[bitBytes];
        curPressedBits = new byte[bitBytes];
        int mksLen = KeybindCodec.MKS1_HEADER_BYTES + bitBytes * 2;
        if (mks1Scratch.length < mksLen) {
            mks1Scratch = new byte[mksLen];
        }
        hasSentStateForRev = false;
        liveStateDirty = true;
    }

    private static void recomputeSnapshotFlagsLocked() {
        boolean hasGui = false;
        boolean hasUniversal = false;
        boolean hasModMask = false;
        boolean hasCustom = false;
        int n = snapMappings.length;
        for (int i = 0; i < n; i++) {
            KeyMapping km = snapMappings[i];
            if (km != null) {
                Class<?> cls = km.getClass();
                if (cls != KeyMapping.class && cls != ToggleKeyMapping.class && cls != MarrowKeyMapping.class) {
                    hasCustom = true;
                }
            }
            ModBinding mb = snapModBindings[i];
            if (mb == null) {
                continue;
            }
            if (mb.modMask != 0) {
                hasModMask = true;
            }
            InputConstants.Key key = snapKeys[i];
            if (key != null && !key.equals(InputConstants.UNKNOWN)) {
                if (mb.context == McntDefs.KEYCTX_GUI) {
                    hasGui = true;
                } else if (mb.context != McntDefs.KEYCTX_INGAME) {
                    hasUniversal = true;
                }
            }
        }
        snapHasGuiModBindings = hasGui;
        snapHasUniversalModBindings = hasUniversal;
        snapHasModMaskBindings = hasModMask;
        snapHasCustomKeyMapping = hasCustom;
    }

    private static List<KeybindCodec.KnownKeyEntry> buildKnownKeys() {
        Map<String, InputConstants.Key> map = capturedNameMap;
        if (map == null || map.isEmpty()) {
            return List.of();
        }
        List<InputConstants.Key> keys = new ArrayList<>(map.values());
        keys.sort(Comparator.comparing(k -> k != null && k.getName() != null ? k.getName() : ""));
        int n = Math.min(keys.size(), KeybindCodec.MKB1_MAX_KNOWN_KEYS);
        List<KeybindCodec.KnownKeyEntry> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            InputConstants.Key k = keys.get(i);
            if (k == null || k.getName() == null) {
                continue;
            }
            int kt = k.getType() == InputConstants.Type.MOUSE
                ? KeybindCodec.KEY_TYPE_MOUSE
                : KeybindCodec.KEY_TYPE_KEYBOARD;
            int fl = k.equals(InputConstants.UNKNOWN) ? KeybindCodec.KNOWN_KEY_FLAG_UNKNOWN : 0;
            out.add(new KeybindCodec.KnownKeyEntry(
                hashUtf8(k.getName()),
                k.getValue(),
                kt,
                fl,
                k.getName(),
                safeString(k.getDisplayName())
            ));
        }
        return out;
    }

    /**
     * Pure gate deciding whether {@link #syncLiveStateLocked} must visit {@code snapMappings} on
     * this tick. Returns {@code false} only when an initial snapshot for the current catalog
     * revision was already published, no {@code KeyMapping} mutation hook fired, no bound mod
     * binding requires direct physical-key polling in the current context, no unknown
     * {@code KeyMapping} subclass is present, and context/modifier inputs are unchanged.
     */
    static boolean shouldScanLiveState(
        boolean sentForRev,
        boolean dirty,
        boolean hasGuiModBindings,
        boolean hasUniversalModBindings,
        boolean hasModMaskBindings,
        boolean hasCustomKeyMapping,
        boolean screenOpen,
        boolean prevScreenOpen,
        boolean inGame,
        boolean prevInGame,
        int curMods,
        int prevMods
    ) {
        if (!sentForRev || dirty || hasCustomKeyMapping) {
            return true;
        }
        if (screenOpen != prevScreenOpen || inGame != prevInGame) {
            return true;
        }
        if ((screenOpen && hasGuiModBindings) || (!inGame && hasUniversalModBindings)) {
            return true;
        }
        return hasModMaskBindings && curMods != prevMods;
    }

    private static void syncLiveStateLocked(Minecraft mc, HostCoreRuntime rt, boolean marrowScreenOpen, int heldGlfwMouseButtons) {
        if (snapMappings.length == 0) {
            return;
        }
        boolean screenOpen = marrowScreenOpen || (mc.gui != null && mc.gui.screen() != null);
        boolean inGame = mc.level != null && !screenOpen;
        int curMods = snapHasModMaskBindings
            ? (rt.inputNormalizer().getKeyModsMask() & McntDefs.KEYMOD_MASK)
            : 0;
        syncLiveStateLocked(rt, screenOpen, inGame, curMods, heldGlfwMouseButtons);
    }

    static int syncLiveStateLocked(
        HostCoreRuntime rt,
        boolean screenOpen,
        boolean inGame,
        int curMods,
        int heldGlfwMouseButtons
    ) {
        int n = snapMappings.length;
        if (n == 0) {
            return 0;
        }
        if (!shouldScanLiveState(
                hasSentStateForRev,
                liveStateDirty,
                snapHasGuiModBindings,
                snapHasUniversalModBindings,
                snapHasModMaskBindings,
                snapHasCustomKeyMapping,
                screenOpen,
                lastSyncedScreenOpen,
                inGame,
                lastSyncedInGame,
                curMods,
                lastSyncedMods)) {
            return 0;
        }
        // Clear before scanning so any concurrent KeyMapping mutation triggers a re-scan next tick.
        liveStateDirty = false;
        Arrays.fill(curDownBits, (byte) 0);
        Arrays.fill(curPressedBits, (byte) 0);
        boolean anyPressed = false;
        for (int i = 0; i < n; i++) {
            KeyMapping km = snapMappings[i];
            ModBinding mb = snapModBindings[i];
            InputConstants.Key key = snapKeys[i];
            boolean down = false;
            boolean pressed = false;
            if (mb == null) {
                // Never call consumeClick() on vanilla KeyMappings (would steal vanilla clicks).
                down = km.isDown();
            } else {
                boolean clicked = false;
                while (km.consumeClick()) {
                    clicked = true;
                }
                boolean modsOk = mb.modMask == 0 || (curMods & mb.modMask) == mb.modMask;
                int ctx = mb.context;
                if (ctx == McntDefs.KEYCTX_INGAME) {
                    if (inGame && modsOk) {
                        down = km.isDown();
                        pressed = clicked;
                    }
                } else if (ctx == McntDefs.KEYCTX_GUI) {
                    if (screenOpen && modsOk) {
                        down = isPhysicalKeyDown(key, heldGlfwMouseButtons);
                    }
                } else {
                    if (inGame) {
                        if (modsOk) {
                            down = km.isDown();
                            pressed = clicked;
                        }
                    } else if (modsOk) {
                        down = isPhysicalKeyDown(key, heldGlfwMouseButtons);
                    }
                }
            }
            if (down) {
                curDownBits[i >>> 3] |= (byte) (1 << (i & 7));
            }
            if (pressed) {
                curPressedBits[i >>> 3] |= (byte) (1 << (i & 7));
                anyPressed = true;
            }
        }
        if (hasSentStateForRev && !anyPressed && Arrays.equals(curDownBits, lastDownBits)) {
            lastSyncedScreenOpen = screenOpen;
            lastSyncedInGame = inGame;
            lastSyncedMods = curMods;
            return n;
        }
        int len = KeybindCodec.encodeMks1(revision, n, curDownBits, curPressedBits, mks1Scratch);
        if (len > 0 && rt.publishKeybindState(mks1Scratch, 0, len)) {
            System.arraycopy(curDownBits, 0, lastDownBits, 0, curDownBits.length);
            hasSentStateForRev = true;
            lastSyncedScreenOpen = screenOpen;
            lastSyncedInGame = inGame;
            lastSyncedMods = curMods;
        } else {
            // Retry on the next tick if the MKS1 ring could not accept this snapshot.
            liveStateDirty = true;
        }
        return n;
    }

    static boolean isLiveStateDirtyForTest() {
        return liveStateDirty;
    }

    static int syncLiveStateForTest(
        HostCoreRuntime rt,
        boolean screenOpen,
        boolean inGame,
        int curMods,
        int heldGlfwMouseButtons
    ) {
        synchronized (LOCK) {
            return syncLiveStateLocked(rt, screenOpen, inGame, curMods, heldGlfwMouseButtons);
        }
    }

    static void installSnapshotForTest(
        long rev,
        KeyMapping[] mappings,
        InputConstants.Key[] keys,
        int[] modContexts,
        int[] modMasks
    ) {
        synchronized (LOCK) {
            int n = mappings.length;
            ModBinding[] mbs = new ModBinding[n];
            for (int i = 0; i < n; i++) {
                if (modContexts != null && modContexts[i] >= 0) {
                    int mask = modMasks != null ? modMasks[i] : 0;
                    McntDefs.KeybindDef def = new McntDefs.KeybindDef(
                        i, "test:k" + i, i + 1L, "key.category.test", 65,
                        mask, modContexts[i], KeybindCodec.KEY_TYPE_KEYBOARD);
                    mbs[i] = new ModBinding(def, mappings[i].getName(), mappings[i]);
                }
            }
            revision = rev;
            lastPublished = true;
            catalogDirty = false;
            snapMappings = mappings;
            snapModBindings = mbs;
            snapKeys = keys;
            recomputeSnapshotFlagsLocked();
            int bitBytes = (n + 7) / 8;
            lastDownBits = new byte[bitBytes];
            curDownBits = new byte[bitBytes];
            curPressedBits = new byte[bitBytes];
            mks1Scratch = new byte[KeybindCodec.MKS1_HEADER_BYTES + bitBytes * 2];
            hasSentStateForRev = false;
            liveStateDirty = true;
        }
    }

    private static boolean isPhysicalKeyDown(InputConstants.Key key, int heldGlfwMouseButtons) {
        if (key == null || key.equals(InputConstants.UNKNOWN)) {
            return false;
        }
        if (key.getType() == InputConstants.Type.MOUSE) {
            int glfwBtn = InputDpiNormalizer.sdlButton(key.getValue());
            return glfwBtn >= 0 && glfwBtn < 32 && (heldGlfwMouseButtons & (1 << glfwBtn)) != 0;
        }
        int code = key.getValue();
        return code > 0 && InputConstants.isKeyDown(code);
    }

    private static InputConstants.Key safeCurrentKey(KeyMapping km) {
        String save = km.saveString();
        if (save == null || save.isEmpty()) {
            return InputConstants.UNKNOWN;
        }
        try {
            return InputConstants.getKey(save);
        } catch (IllegalArgumentException e) {
            return InputConstants.UNKNOWN;
        }
    }

    private static String safeString(Component c) {
        if (c == null) {
            return "";
        }
        try {
            String s = c.getString();
            return s != null ? s : "";
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static long hashUtf8(String s) {
        if (s == null || s.isEmpty()) {
            return 0L;
        }
        return Xxh64.hash(s);
    }
}
