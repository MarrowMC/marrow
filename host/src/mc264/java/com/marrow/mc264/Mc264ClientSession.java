package com.marrow.mc264;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.marrow.hostcore.ClientMediaCodec;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ScreenMetaCodec;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.SafetyScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.chat.report.Report;
import net.minecraft.client.multiplayer.chat.report.ReportingContext;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPreset;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.LevelStorageSource;

/**
 * Executes {@code Ui.client_session} requests through vanilla Minecraft's own connect,
 * disconnect, and stop paths on the client thread after native dispatch returns.
 */
final class Mc264ClientSession {
    private static final long REQUIRED_CAPS = HostAbi.CAP_HUD | HostAbi.CAP_INPUT_WRITE;
    /** Marker file inside a mod-created world folder holding the exact canonical owning mod ID. */
    static final String OWNER_FILE = ".marrow-owner";
    static final long OWN_WORLD_COOLDOWN_NANOS = 2_000_000_000L;
    private static final int MAX_OWNER_BYTES = 256;
    private static final int MAX_MOD_ID_BYTES = 128;
    private static final int MAX_OWN_WORLD_TRIES = 99;

    private static long nextGen;
    private static PendingRequest pending;
    private static boolean hasLastOwnWorldOpen;
    private static long lastOwnWorldOpenNanos;

    private Mc264ClientSession() {}

    record PendingRequest(
        long gen,
        int ownerSlot,
        int action,
        String address,
        WeakReference<Object> sessionRef,
        boolean hadSession,
        Mc264Adapter adapter,
        HostCoreRuntime runtime
    ) {}

    /** Clears any queued session request so stale scheduled tasks become no-ops. */
    static synchronized void reset() {
        nextGen++;
        pending = null;
    }

    /** Cancels a queued session request owned by {@code ownerSlot} on unload or quarantine. */
    static synchronized void cancelSlot(int ownerSlot) {
        if (pending != null && pending.ownerSlot() == ownerSlot) {
            nextGen++;
            pending = null;
        }
    }

    static synchronized boolean hasPending() {
        return pending != null;
    }

    static synchronized PendingRequest reserve(
        int ownerSlot,
        int action,
        String address,
        Object requestedIn,
        Mc264Adapter adapter,
        HostCoreRuntime runtime
    ) {
        if (pending != null) {
            return null;
        }
        PendingRequest req = new PendingRequest(
            ++nextGen,
            ownerSlot,
            action,
            address,
            requestedIn != null ? new WeakReference<>(requestedIn) : null,
            requestedIn != null,
            adapter,
            runtime
        );
        pending = req;
        return req;
    }

    static synchronized boolean claim(PendingRequest req) {
        if (req == null || pending != req || req.gen() != nextGen) {
            return false;
        }
        pending = null;
        return true;
    }

    /**
     * Validates and schedules at most one deferred session request onto the client thread.
     * {@link Minecraft#schedule} always appends to the event loop queue rather than running inline,
     * so teardown never runs mid-dispatch, mid-render, or while native locks are held.
     */
    static void handle(Minecraft mc, Mc264Adapter ad, HostCoreRuntime rt, int ownerSlot, int action, String address) {
        if (mc == null || ad == null || rt == null || !mc.isSameThread()
            || rt.isDedicatedServer() || !rt.isInitialized() || rt.isShutdown()
            || Mc264Adapter.active() != ad || mc.gui == null || mc.getWindow() == null) {
            return;
        }
        if (ownerSlot < 0 || ownerSlot >= ClientMediaCodec.MAX_MOD_SLOTS
            || !ScreenMetaCodec.isValidClientSession(action, address)) {
            refuse(rt, "Invalid session request");
            return;
        }
        if ((rt.activeCapsMask() & REQUIRED_CAPS) != REQUIRED_CAPS) {
            refuse(rt, "Required capabilities are not active");
            return;
        }
        if (isProtectedScreen(mc.gui.screen(), ad.isBuiltinMarrowScreenOpen())) {
            refuse(rt, "A protected screen is open");
            return;
        }
        Object requestedIn = session(mc);
        if (action == ScreenMetaCodec.SESSION_DISCONNECT && requestedIn == null) {
            refuse(rt, "No active session to disconnect");
            return;
        }
        PendingRequest req = reserve(ownerSlot, action, address, requestedIn, ad, rt);
        if (req == null) {
            refuse(rt, "Another session request is still queued");
            return;
        }
        mc.schedule(() -> runPending(mc, req));
    }

    private static void runPending(Minecraft mc, PendingRequest req) {
        if (mc == null || !mc.isSameThread() || !claim(req)) {
            return;
        }
        Mc264Adapter ad = req.adapter();
        HostCoreRuntime rt = req.runtime();
        if (ad == null || rt == null || Mc264Adapter.active() != ad
            || rt.isDedicatedServer() || !rt.isInitialized() || rt.isShutdown()) {
            return;
        }
        if (rt.isInNativeDispatch()) {
            refuse(rt, "Cannot run session request during native dispatch");
            return;
        }
        if (mc.gui == null || mc.getWindow() == null || !mc.isRunning()) {
            return;
        }
        if ((rt.activeCapsMask() & REQUIRED_CAPS) != REQUIRED_CAPS) {
            refuse(rt, "Required capabilities are no longer active");
            return;
        }
        String modId = activeModIdInModListJson(rt.queryBytes(HostAbi.QUERY_MOD_LIST_JSON, 0L), req.ownerSlot());
        if (modId == null) {
            refuse(rt, "Calling mod slot is disabled, quarantined, or unavailable");
            return;
        }
        if (!ScreenMetaCodec.isValidClientSession(req.action(), req.address())) {
            refuse(rt, "Invalid session request");
            return;
        }
        if (isProtectedScreen(mc.gui.screen(), ad.isBuiltinMarrowScreenOpen())) {
            refuse(rt, "A protected screen is open");
            return;
        }
        switch (req.action()) {
            case ScreenMetaCodec.SESSION_CONNECT -> connect(mc, rt, req.address());
            case ScreenMetaCodec.SESSION_DISCONNECT -> {
                Object expected = req.hadSession() && req.sessionRef() != null ? req.sessionRef().get() : null;
                Object current = session(mc);
                // Never leave a session or connection attempt that started after the request was queued.
                if (expected != null && current == expected) {
                    disconnect(mc);
                }
            }
            case ScreenMetaCodec.SESSION_QUIT -> quit(mc, rt);
            case ScreenMetaCodec.SESSION_OPEN_OWN_WORLD -> openOwnWorld(
                mc, ad, rt, modId, req.address(), new WorldOptions(0L, false, false), WorldPresets.FLAT);
            case ScreenMetaCodec.SESSION_OPEN_OWN_TERRAIN, ScreenMetaCodec.SESSION_OPEN_OWN_LAND -> {
                int at = req.address().indexOf('@');
                String name = at < 0 ? req.address() : req.address().substring(0, at);
                long seed = at < 0 ? WorldOptions.randomSeed() : Long.parseLong(req.address(), at + 1, req.address().length(), 10);
                boolean structures = req.action() == ScreenMetaCodec.SESSION_OPEN_OWN_TERRAIN;
                openOwnWorld(mc, ad, rt, modId, name, new WorldOptions(seed, structures, false), WorldPresets.NORMAL);
            }
            default -> { }
        }
    }

    /**
     * Returns {@code true} when {@code screen} is a protected consent, confirmation, warning,
     * error, reporting, Realms, or built-in Marrow screen. Mod-owned {@link MarrowScreen}s are allowed.
     */
    static boolean isProtectedScreen(Screen screen, boolean builtinMarrowOpen) {
        return screen != null && isProtectedScreen(screen.getClass(), builtinMarrowOpen);
    }

    static boolean isProtectedScreen(Class<?> screen, boolean builtinMarrowOpen) {
        return screen != null && !Mc264HudPhases.canSuppressOverlay(screen, builtinMarrowOpen);
    }

    /**
     * Parses a {@link HostAbi#QUERY_MOD_LIST_JSON} snapshot and returns {@code true} only when
     * {@code ownerSlot} is registered with a non-empty ID, {@code enabled == true}, and
     * {@code quarantined == false}. Fails closed on missing, malformed, or duplicate-inactive entries.
     */
    static boolean isSlotActiveInModListJson(byte[] raw, int ownerSlot) {
        return activeModIdInModListJson(raw, ownerSlot) != null;
    }

    /**
     * Parses a {@link HostAbi#QUERY_MOD_LIST_JSON} snapshot and returns the trusted mod ID for
     * {@code ownerSlot} only when registered with a non-empty ID, {@code enabled == true}, and
     * {@code quarantined == false}. Fails closed on missing, malformed, duplicate-inactive, or
     * duplicate-conflicting-ID entries.
     */
    static String activeModIdInModListJson(byte[] raw, int ownerSlot) {
        if (ownerSlot < 0 || ownerSlot >= ClientMediaCodec.MAX_MOD_SLOTS || raw == null || raw.length == 0) {
            return null;
        }
        try {
            JsonElement root = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8));
            if (!root.isJsonArray()) {
                return null;
            }
            String found = null;
            for (JsonElement item : root.getAsJsonArray()) {
                if (!item.isJsonObject()) {
                    continue;
                }
                JsonObject obj = item.getAsJsonObject();
                JsonElement slotEl = obj.get("slot");
                if (slotEl == null || !slotEl.isJsonPrimitive() || !slotEl.getAsJsonPrimitive().isNumber()) {
                    continue;
                }
                if (slotEl.getAsInt() != ownerSlot) {
                    continue;
                }
                JsonElement idEl = obj.get("id");
                JsonElement enEl = obj.get("enabled");
                JsonElement qEl = obj.get("quarantined");
                if (idEl == null || !idEl.isJsonPrimitive() || !idEl.getAsJsonPrimitive().isString()
                    || idEl.getAsString().isEmpty()
                    || enEl == null || !enEl.isJsonPrimitive() || !enEl.getAsJsonPrimitive().isBoolean()
                    || qEl == null || !qEl.isJsonPrimitive() || !qEl.getAsJsonPrimitive().isBoolean()) {
                    return null;
                }
                if (!enEl.getAsBoolean() || qEl.getAsBoolean()) {
                    return null;
                }
                String id = idEl.getAsString();
                if (found != null && !found.equals(id)) {
                    return null;
                }
                found = id;
            }
            return found;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** Pure precondition gate for {@link ScreenMetaCodec#SESSION_CONNECT}. */
    static boolean canConnectState(
        boolean isDemo,
        boolean allowsMultiplayer,
        boolean isNameBanned,
        boolean hasOptions,
        boolean onboardAccessibility,
        boolean hasLevel,
        boolean hasConnection,
        boolean hasSingleplayerServer,
        boolean isLocalServer,
        boolean hasCurrentServer,
        boolean hasOverlay,
        boolean isConnectingScreen
    ) {
        return !isDemo
            && allowsMultiplayer
            && !isNameBanned
            && hasOptions
            && !onboardAccessibility
            && !hasLevel
            && !hasConnection
            && !hasSingleplayerServer
            && !isLocalServer
            && !hasCurrentServer
            && !hasOverlay
            && !isConnectingScreen;
    }

    /**
     * Strictly validates {@code address} as a plain ASCII {@code host} or {@code host:port}
     * (no userinfo, scheme, path, fragment, or 26.4.1 {@code QueryProperties}) and parses it via
     * vanilla's {@link ServerAddress}.
     */
    static ServerAddress parseValidAddress(String address) {
        if (!ScreenMetaCodec.isValidSessionAddress(address) || !ServerAddress.isValidAddress(address)) {
            return null;
        }
        ServerAddress parsed = ServerAddress.parseString(address);
        if (parsed == null || parsed.getHost().isEmpty() || !parsed.getProperties().isEmpty()) {
            return null;
        }
        int port = parsed.getPort();
        if (port < 1 || port > 65_535) {
            return null;
        }
        return parsed;
    }

    /**
     * Builds a fresh, non-persisted {@link ServerData} with {@link ServerData.Type#OTHER} and
     * {@link ServerData.ServerPackStatus#PROMPT}. Never reads or mutates {@code servers.dat}, so a
     * mod-initiated connect can never inherit {@code ENABLED} resource packs or saved consent.
     */
    static ServerData freshServerData(String address) {
        ServerData data = new ServerData(address, address, ServerData.Type.OTHER);
        data.setResourcePackStatus(ServerData.ServerPackStatus.PROMPT);
        return data;
    }

    /** Identifies the active session: its network connection, client level, or active {@link ConnectScreen}. */
    private static Object session(Minecraft mc) {
        if (mc.getConnection() != null) {
            return mc.getConnection().getConnection();
        }
        if (mc.level != null) {
            return mc.level;
        }
        return mc.gui.screen() instanceof ConnectScreen connecting ? connecting : null;
    }

    private static void connect(Minecraft mc, HostCoreRuntime rt, String address) {
        Screen current = mc.gui.screen();
        boolean hasOverlay = mc.gui.overlay() != null;
        // Minecraft.allowsMultiplayer() in 26.4.1 also checks SERVERS_ALLOWED, multiplayerBan() == null,
        // and !isNameBanned(). isDemo() and onboardAccessibility are checked separately like TitleScreen.
        boolean stateOk = canConnectState(
            mc.isDemo(),
            mc.allowsMultiplayer(),
            mc.isNameBanned(),
            mc.options != null,
            mc.options != null && mc.options.onboardAccessibility,
            mc.level != null,
            mc.getConnection() != null,
            mc.hasSingleplayerServer(),
            mc.isLocalServer(),
            mc.getCurrentServer() != null,
            hasOverlay,
            Mc264PackSyncClient.isActiveConnectingScreen(current, hasOverlay)
        );
        if (!stateOk) {
            refuse(rt, "Cannot connect: multiplayer is unavailable or a session is already active");
            return;
        }
        ServerAddress parsed = parseValidAddress(address);
        if (parsed == null) {
            refuse(rt, "Cannot connect: invalid server address");
            return;
        }
        if (Mc264ScreenHooks.isHeadless(rt)) {
            rt.diagnostics().info("HOST_ACTION_HEADLESS", "client_session=connect address=" + address);
            return;
        }
        if (!mc.options.skipMultiplayerWarning) {
            mc.gui.setScreen(new SafetyScreen(new TitleScreen()));
            refuse(rt, "Cannot connect: multiplayer safety warning has not been accepted");
            return;
        }
        // Always use a fresh TitleScreen parent, non-persisted PROMPT ServerData, and null TransferState.
        ConnectScreen.startConnecting(new TitleScreen(), mc, parsed, freshServerData(address), false, null);
    }

    /** Pure precondition gate for {@code SESSION_OPEN_OWN_*} actions. */
    static boolean canOpenOwnWorldState(
        boolean isDemo,
        boolean hasOptions,
        boolean onboardAccessibility,
        boolean hasLevel,
        boolean hasConnection,
        boolean hasSingleplayerServer,
        boolean isLocalServer,
        boolean hasCurrentServer,
        boolean hasOverlay,
        boolean isConnectingScreen,
        boolean isRemotePackActive
    ) {
        return !isDemo
            && hasOptions
            && !onboardAccessibility
            && !hasLevel
            && !hasConnection
            && !hasSingleplayerServer
            && !isLocalServer
            && !hasCurrentServer
            && !hasOverlay
            && !isConnectingScreen
            && !isRemotePackActive;
    }

    /**
     * Returns {@code true} and records {@code nowNanos} when the monotonic cooldown since the last
     * own-world open attempt has elapsed. Intentionally not cleared by {@link #reset()} so a mod
     * cannot bypass throttling via an open/disconnect loop.
     */
    static synchronized boolean tryAcquireOwnWorldCooldown(long nowNanos) {
        if (hasLastOwnWorldOpen && nowNanos - lastOwnWorldOpenNanos < OWN_WORLD_COOLDOWN_NANOS) {
            return false;
        }
        hasLastOwnWorldOpen = true;
        lastOwnWorldOpenNanos = nowNanos;
        return true;
    }

    static synchronized void resetCooldownForTest() {
        hasLastOwnWorldOpen = false;
        lastOwnWorldOpenNanos = 0L;
    }

    /** Validates a canonical mod ID before writing or comparing {@link #OWNER_FILE}. */
    static boolean isValidCanonicalModId(String modId) {
        if (modId == null || modId.isEmpty() || modId.length() > MAX_MOD_ID_BYTES) {
            return false;
        }
        for (int i = 0, n = modId.length(); i < n; i++) {
            char c = modId.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '_' || c == '-' || c == '.';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /** Candidate world folder resolved for a mod-owned world request. */
    record OwnWorld(String levelId, boolean exists) {}

    /**
     * Returns {@code true} only when {@code folder} is a direct, real (non-symlink, non-junction,
     * non-reparse-point) directory child of {@code savesDir}.
     */
    static boolean isSafeRealDirectory(Path savesDir, Path folder) {
        if (savesDir == null || folder == null) {
            return false;
        }
        try {
            Path savesNorm = savesDir.toAbsolutePath().normalize();
            Path folderNorm = folder.toAbsolutePath().normalize();
            if (!folderNorm.startsWith(savesNorm) || folderNorm.equals(savesNorm)
                || !savesNorm.equals(folderNorm.getParent())) {
                return false;
            }
            if (Files.isSymbolicLink(folderNorm)) {
                return false;
            }
            BasicFileAttributes attrs = Files.readAttributes(
                folderNorm, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isDirectory() || attrs.isSymbolicLink() || attrs.isOther()) {
                return false;
            }
            Path realSaves = savesNorm.toRealPath();
            Path realFolder = folderNorm.toRealPath();
            Path fileName = folderNorm.getFileName();
            return fileName != null && realFolder.equals(realSaves.resolve(fileName));
        } catch (IOException ex) {
            return false;
        }
    }

    /**
     * Returns {@code true} only when {@code folder} is a safe real directory child of
     * {@code savesDir} containing a regular, non-symlink {@link #OWNER_FILE} whose exact UTF-8
     * content (ignoring a single optional trailing LF or CRLF) equals {@code modId}.
     */
    static boolean isOwnedBy(Path savesDir, Path folder, String modId) {
        if (!isValidCanonicalModId(modId) || !isSafeRealDirectory(savesDir, folder)) {
            return false;
        }
        try {
            Path folderNorm = folder.toAbsolutePath().normalize();
            Path marker = folderNorm.resolve(OWNER_FILE).normalize();
            if (!folderNorm.equals(marker.getParent()) || Files.isSymbolicLink(marker)) {
                return false;
            }
            BasicFileAttributes ma = Files.readAttributes(
                marker, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!ma.isRegularFile() || ma.isSymbolicLink() || ma.isOther()
                || ma.size() <= 0L || ma.size() > MAX_OWNER_BYTES) {
                return false;
            }
            Path realFolder = folderNorm.toRealPath();
            Path realMarker = marker.toRealPath();
            if (!realMarker.equals(realFolder.resolve(OWNER_FILE))) {
                return false;
            }
            byte[] bytes = Files.readAllBytes(marker);
            if (bytes.length == 0 || bytes.length > MAX_OWNER_BYTES) {
                return false;
            }
            String text = new String(bytes, StandardCharsets.UTF_8);
            if (text.endsWith("\r\n")) {
                text = text.substring(0, text.length() - 2);
            } else if (text.endsWith("\n")) {
                text = text.substring(0, text.length() - 1);
            }
            return text.equals(modId);
        } catch (IOException ex) {
            return false;
        }
    }

    /**
     * Finds the first folder among {@code name}, {@code name 2}, ..., {@code name 99} under
     * {@code savesDir} that either does not exist yet or is owned by {@code modId}. Any existing
     * file, symlink, junction, player world, or other mod's world is skipped without modification.
     * Returns {@code null} (fail closed) on invalid inputs or when all 99 candidates are taken.
     */
    static OwnWorld findOwnWorld(Path savesDir, String modId, String name) {
        if (savesDir == null || !isValidCanonicalModId(modId) || !ScreenMetaCodec.isValidOwnWorldName(name)) {
            return null;
        }
        Path savesNorm = savesDir.toAbsolutePath().normalize();
        if (Files.exists(savesNorm, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(savesNorm)) {
            return null;
        }
        for (int i = 1; i <= MAX_OWN_WORLD_TRIES; i++) {
            String levelId = i == 1 ? name : name + " " + i;
            Path folder = savesNorm.resolve(levelId).normalize();
            if (!folder.startsWith(savesNorm) || !savesNorm.equals(folder.getParent())) {
                return null;
            }
            if (!Files.exists(folder, LinkOption.NOFOLLOW_LINKS)) {
                return new OwnWorld(levelId, false);
            }
            if (isOwnedBy(savesNorm, folder, modId)) {
                return new OwnWorld(levelId, true);
            }
        }
        return null;
    }

    /**
     * Atomically creates a brand-new world directory {@code savesDir/levelId} and writes its
     * {@link #OWNER_FILE} using {@link StandardOpenOption#CREATE_NEW} so an existing folder or
     * symlink is never clobbered. Returns the created folder path, or {@code null} on failure.
     */
    static Path claimNewOwnWorldFolder(Path savesDir, String levelId, String modId) {
        if (savesDir == null || levelId == null || levelId.isEmpty() || !isValidCanonicalModId(modId)) {
            return null;
        }
        Path savesNorm = savesDir.toAbsolutePath().normalize();
        Path folder = savesNorm.resolve(levelId).normalize();
        if (!folder.startsWith(savesNorm) || folder.equals(savesNorm) || !savesNorm.equals(folder.getParent())) {
            return null;
        }
        try {
            Files.createDirectories(savesNorm);
            Files.createDirectory(folder);
        } catch (IOException ex) {
            return null;
        }
        if (!isSafeRealDirectory(savesNorm, folder)) {
            return null;
        }
        Path marker = folder.resolve(OWNER_FILE);
        try {
            Files.writeString(
                marker,
                modId + "\n",
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE
            );
            return folder;
        } catch (IOException ex) {
            try {
                Files.deleteIfExists(folder);
            } catch (IOException ignored) {
                // Leave non-empty folder untouched.
            }
            return null;
        }
    }

    private static void openOwnWorld(
        Minecraft mc,
        Mc264Adapter ad,
        HostCoreRuntime rt,
        String modId,
        String name,
        WorldOptions options,
        ResourceKey<WorldPreset> preset
    ) {
        if (!isValidCanonicalModId(modId) || !ScreenMetaCodec.isValidOwnWorldName(name)) {
            refuse(rt, "Cannot open a world: invalid mod ID or world name");
            return;
        }
        Screen current = mc.gui.screen();
        boolean hasOverlay = mc.gui.overlay() != null;
        boolean remotePackActive = ad.packSyncClient() != null && ad.packSyncClient().isRemotePackActive();
        boolean stateOk = canOpenOwnWorldState(
            mc.isDemo(),
            mc.options != null,
            mc.options != null && mc.options.onboardAccessibility,
            mc.level != null,
            mc.getConnection() != null,
            mc.hasSingleplayerServer(),
            mc.isLocalServer(),
            mc.getCurrentServer() != null,
            hasOverlay,
            Mc264PackSyncClient.isActiveConnectingScreen(current, hasOverlay),
            remotePackActive
        );
        if (!stateOk) {
            refuse(rt, "Cannot open a world: a session or remote pack is active, or the game is not ready");
            return;
        }
        if (!tryAcquireOwnWorldCooldown(System.nanoTime())) {
            refuse(rt, "Cannot open a world: rate limited");
            return;
        }
        LevelStorageSource storage = mc.getLevelSource();
        if (storage == null) {
            refuse(rt, "Cannot open a world: level storage is unavailable");
            return;
        }
        Path savesDir = storage.getBaseDir();
        OwnWorld world = findOwnWorld(savesDir, modId, name);
        if (world == null) {
            refuse(rt, "Cannot open a world: all candidate folders are unavailable");
            return;
        }
        if (world.exists()) {
            Path existing = savesDir.toAbsolutePath().normalize().resolve(world.levelId());
            if (!isOwnedBy(savesDir, existing, modId)) {
                refuse(rt, "Cannot open a world: ownership check failed");
                return;
            }
            mc.createWorldOpenFlows().openWorld(world.levelId(), () -> mc.gui.setScreen(new TitleScreen()));
            return;
        }
        Path claimed = claimNewOwnWorldFolder(savesDir, world.levelId(), modId);
        if (claimed == null) {
            refuse(rt, "Cannot create a world: could not claim a fresh folder");
            return;
        }
        LevelSettings settings = new LevelSettings(
            world.levelId(),
            GameType.CREATIVE,
            new LevelSettings.DifficultySettings(Difficulty.NORMAL, false, false),
            true,
            WorldDataConfiguration.DEFAULT
        );
        mc.createWorldOpenFlows().createFreshLevel(
            world.levelId(),
            settings,
            options,
            registries -> registries.lookupOrThrow(Registries.WORLD_PRESET)
                .getOrThrow(preset).value().createWorldDimensions(),
            new TitleScreen()
        );
        if (!mc.hasSingleplayerServer()) {
            // If creation failed before writing level.dat, drop our marker so the empty folder is not reopened.
            if (!Files.exists(claimed.resolve("level.dat"), LinkOption.NOFOLLOW_LINKS)
                && isOwnedBy(savesDir, claimed, modId)) {
                try {
                    Files.deleteIfExists(claimed.resolve(OWNER_FILE));
                    Files.deleteIfExists(claimed);
                } catch (IOException ignored) {
                    // Leave non-empty folder untouched.
                }
            }
            refuse(rt, "Minecraft did not create the world");
        }
    }

    private static void disconnect(Minecraft mc) {
        Screen current = mc.gui.screen();
        if (current instanceof ConnectScreen) {
            for (GuiEventListener child : current.children()) {
                if (child instanceof Button button
                    && button.active
                    && CommonComponents.GUI_CANCEL.equals(button.getMessage())) {
                    button.onPress(new KeyEvent(0, 0, 0, false));
                    return;
                }
            }
            return;
        }
        if (mc.level != null || mc.getConnection() != null) {
            ReportingContext reporting = mc.getReportingContext();
            Runnable leave = () -> mc.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
            if (reporting != null) {
                reporting.draftReportHandled(mc, current, leave, true, Report::isUnreportableLater);
            } else {
                leave.run();
            }
        }
    }

    private static void quit(Minecraft mc, HostCoreRuntime rt) {
        if (Mc264ScreenHooks.isHeadless(rt)) {
            rt.diagnostics().info("HOST_ACTION_HEADLESS", "client_session=quit");
            return;
        }
        // Minecraft.stop() ends Minecraft.run(); Main then calls exitWorldAndClose(), which disconnects
        // and waits for any active IntegratedServer to halt and save before closing.
        mc.stop();
    }

    private static void refuse(HostCoreRuntime rt, String reason) {
        rt.diagnostics().warn("CLIENT_SESSION_REFUSED", reason);
    }
}
