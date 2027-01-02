package com.marrow.hostcore;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fails closed if any two internal {@link HostCoreRuntime#CFG_HOST_SYNC_CALL} opcodes collide,
 * escape their reserved range, overlap across dispatch predicates, or drift between Java and Blood.
 * Also guards uniqueness of {@link HostQueryCodec}{@code .OP_*} and {@link PlayerOpsCodec}{@code .SUB_*}.
 */
public final class SyncOpRegistryTest {
    private static final Pattern JAVA_SYNC_CONST = Pattern.compile(
        "\\bstatic\\s+final\\s+int\\s+(SYNC_OP_[A-Z0-9_]+|HC_[A-Z0-9_]+)\\s*=\\s*(-?\\d+)\\s*;"
    );
    private static final Pattern BLOOD_SYNC_CONST = Pattern.compile(
        "\\b(?:pub|priv)\\s+const\\s+(SYNC_OP_[A-Z0-9_]+|HC_[A-Z0-9_]+)\\s*:\\s*u32\\s*=\\s*(\\d+)u32\\b"
    );
    private static final Pattern BLOOD_DIRECT_MSYS_SYNC_CALL = Pattern.compile(
        "\\bmsys_host_sync_call\\s*\\("
    );
    private static final Pattern BLOOD_RAW_SYNC_CALL = Pattern.compile(
        "\\b(?:msys_host_sync_call|rt_host_sync_call_(?:read|mut)(?:_ctx)?)\\s*\\(\\s*[^,]+,\\s*(\\d+(?:u32)?)\\s*,"
    );
    private static final Pattern BLOOD_TYPED_SYNC_CALL = Pattern.compile(
        "\\brt_host_sync_call_(read|mut)(?:_ctx)?\\s*\\(\\s*[^,]+,\\s*(SYNC_OP_[A-Z0-9_]+|HC_[A-Z0-9_]+)\\s*,"
    );
    private static final Pattern BLOOD_OP_EQ_CONST = Pattern.compile(
        "\\bop\\s*==\\s*(SYNC_OP_[A-Z0-9_]+|HC_[A-Z0-9_]+)\\b"
    );
    private static final Pattern BLOOD_LINE_COMMENT = Pattern.compile("//[^\\r\\n]*");

    private record TypedSyncCall(String file, String kind, String opName) {}

    private static int checks;

    private SyncOpRegistryTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[SyncOpRegistryTest] " + msg);
        }
    }

    private static boolean isSyncOpcodeName(String name) {
        if (name.startsWith("HC_ERR_") || name.endsWith("_BASE") || name.endsWith("_END")) {
            return false;
        }
        return name.startsWith("SYNC_OP_") || name.startsWith("HC_");
    }

    private static String canonicalBloodName(String javaOwnerSimple, String javaField) {
        if ("PublishedSlotTable".equals(javaOwnerSimple) && javaField.startsWith("SYNC_OP_")) {
            return "SYNC_OP_CONTAINER_" + javaField.substring("SYNC_OP_".length());
        }
        return javaField;
    }

    private static void checkReflectedClass(
        Class<?> cls,
        int minInclusive,
        int maxInclusive,
        Map<Integer, String> seen
    ) throws IllegalAccessException {
        int found = 0;
        for (Field f : cls.getDeclaredFields()) {
            int mods = f.getModifiers();
            if (!Modifier.isStatic(mods) || !Modifier.isFinal(mods) || f.getType() != int.class) {
                continue;
            }
            String name = f.getName();
            if (!isSyncOpcodeName(name)) {
                continue;
            }
            int val = f.getInt(null);
            String label = cls.getSimpleName() + "." + name;
            check(val >= minInclusive && val <= maxInclusive,
                label + "=" + val + " outside reserved range " + minInclusive + ".." + maxInclusive);
            String prev = seen.put(val, label);
            check(prev == null, "CFG_HOST_SYNC_CALL collision on op " + val + ": " + prev + " vs " + label);
            found++;
        }
        check(found > 0, "expected at least one sync opcode constant on " + cls.getSimpleName());
    }

    private static void checkUniqueIntPrefix(Class<?> cls, String prefix) throws IllegalAccessException {
        Map<Integer, String> seen = new TreeMap<>();
        int found = 0;
        for (Field f : cls.getDeclaredFields()) {
            int mods = f.getModifiers();
            if (!Modifier.isStatic(mods) || !Modifier.isFinal(mods) || f.getType() != int.class) {
                continue;
            }
            String name = f.getName();
            if (!name.startsWith(prefix)) {
                continue;
            }
            int val = f.getInt(null);
            String label = cls.getSimpleName() + "." + name;
            check(val > 0, label + "=" + val + " must be positive");
            String prev = seen.put(val, label);
            check(prev == null, cls.getSimpleName() + " collision on " + val + ": " + prev + " vs " + label);
            found++;
        }
        check(found > 0, "expected at least one " + prefix + "* constant on " + cls.getSimpleName());
    }

    private static Path findRepoRoot() {
        Path cur = Paths.get("").toAbsolutePath().normalize();
        for (int i = 0; i < 8 && cur != null; i++) {
            if (Files.isDirectory(cur.resolve("packages").resolve("runtime"))
                && Files.isDirectory(cur.resolve("host").resolve("src").resolve("main").resolve("java"))) {
                return cur;
            }
            cur = cur.getParent();
        }
        return null;
    }

    private static void scanJavaDir(
        Path dir,
        Map<Integer, String> byVal,
        Map<String, Integer> byCanonicalName
    ) throws IOException {
        if (!Files.isDirectory(dir)) {
            return;
        }
        Files.walkFileTree(dir, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                String fn = file.getFileName().toString();
                if (!fn.endsWith(".java")) {
                    return FileVisitResult.CONTINUE;
                }
                String owner = fn.substring(0, fn.length() - ".java".length());
                String text = Files.readString(file, StandardCharsets.UTF_8);
                Matcher m = JAVA_SYNC_CONST.matcher(text);
                while (m.find()) {
                    String name = m.group(1);
                    if (!isSyncOpcodeName(name)) {
                        continue;
                    }
                    int val = Integer.parseInt(m.group(2));
                    String label = owner + "." + name;
                    check(val > 0, "Java sync opcode must be positive: " + label + "=" + val);
                    String prev = byVal.put(val, label);
                    check(prev == null,
                        "Java CFG_HOST_SYNC_CALL collision on op " + val + ": " + prev + " vs " + label);
                    String canon = canonicalBloodName(owner, name);
                    Integer prevVal = byCanonicalName.put(canon, val);
                    check(prevVal == null, "Duplicate Java canonical sync opcode name: " + canon);
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static Set<String> parseSyncOpPredicate(String text, String fnName) {
        String marker = "fn " + fnName + "(op: u32) -> bool {";
        int start = text.indexOf(marker);
        check(start >= 0, "missing " + fnName + " in packages/runtime/sim_sink.blood");
        if (start < 0) {
            return Set.of();
        }
        int bodyStart = start + marker.length();
        int depth = 1;
        int idx = bodyStart;
        while (idx < text.length() && depth > 0) {
            char c = text.charAt(idx++);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
            }
        }
        check(depth == 0, "unterminated body for " + fnName + " in sim_sink.blood");
        String body = BLOOD_LINE_COMMENT.matcher(text.substring(bodyStart, idx - 1)).replaceAll("");
        Set<String> ops = new LinkedHashSet<>();
        Matcher m = BLOOD_OP_EQ_CONST.matcher(body);
        while (m.find()) {
            String name = m.group(1);
            check(ops.add(name), "duplicate sync opcode " + name + " in " + fnName);
        }
        check(!ops.isEmpty(), "expected at least one sync opcode in " + fnName);
        return ops;
    }

    private static void scanBloodDir(
        Path dir,
        Map<Integer, String> byVal,
        Map<String, Integer> byName,
        List<TypedSyncCall> typedCalls,
        int[] simSinkDirectCalls
    ) throws IOException {
        Files.walkFileTree(dir, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                String fn = file.getFileName().toString();
                if (!fn.endsWith(".blood")) {
                    return FileVisitResult.CONTINUE;
                }
                String rel = dir.relativize(file).toString().replace('\\', '/');
                String text = Files.readString(file, StandardCharsets.UTF_8);
                Matcher m = BLOOD_SYNC_CONST.matcher(text);
                while (m.find()) {
                    String name = m.group(1);
                    if (!isSyncOpcodeName(name)) {
                        continue;
                    }
                    int val = Integer.parseInt(m.group(2));
                    String label = fn + ":" + name;
                    check(val > 0, "Blood sync opcode must be positive: " + label + "=" + val);
                    String prev = byVal.put(val, label);
                    check(prev == null,
                        "Blood CFG_HOST_SYNC_CALL collision on op " + val + ": " + prev + " vs " + label);
                    Integer prevVal = byName.put(name, val);
                    check(prevVal == null, "Duplicate Blood sync opcode name: " + name);
                }
                if (!fn.endsWith("_tests.blood") && !fn.endsWith("_test.blood")) {
                    String code = BLOOD_LINE_COMMENT.matcher(text).replaceAll("");
                    Matcher raw = BLOOD_RAW_SYNC_CALL.matcher(code);
                    while (raw.find()) {
                        check(false, rel + " passes raw numeric literal " + raw.group(1)
                            + " to host sync call; use a named SYNC_OP_* or HC_* constant");
                    }
                    boolean allowDirect = "runtime/sim_sink.blood".equals(rel)
                        || "engine/sys/lib.blood".equals(rel);
                    Matcher direct = BLOOD_DIRECT_MSYS_SYNC_CALL.matcher(code);
                    while (direct.find()) {
                        if ("runtime/sim_sink.blood".equals(rel)) {
                            simSinkDirectCalls[0]++;
                        }
                        check(allowDirect, rel + " calls msys_host_sync_call directly; route through "
                            + "rt_host_sync_call_read / rt_host_sync_call_mut in sim_sink.blood");
                    }
                    Matcher typed = BLOOD_TYPED_SYNC_CALL.matcher(code);
                    while (typed.find()) {
                        typedCalls.add(new TypedSyncCall(rel, typed.group(1), typed.group(2)));
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    public static void main(String[] args) throws Exception {
        // 1. Reflected constants stay inside their canonical reserved ranges with zero overlap.
        Map<Integer, String> reflected = new TreeMap<>();
        checkReflectedClass(PlayerOpsCodec.class,
            PlayerOpsCodec.PLAYER_SYNC_OP_BASE, PlayerOpsCodec.PLAYER_SYNC_OP_END, reflected);
        checkReflectedClass(PublishedSlotTable.class,
            PublishedSlotTable.CONTAINER_SYNC_OP_BASE, PublishedSlotTable.CONTAINER_SYNC_OP_END, reflected);
        checkReflectedClass(DetachedContainerCodec.class,
            DetachedContainerCodec.DETACHED_SYNC_OP_BASE, DetachedContainerCodec.DETACHED_SYNC_OP_END, reflected);
        checkReflectedClass(HostCallCodec.class,
            HostCallCodec.HC_BLOCK_OPS_BASE, HostCallCodec.HC_BLOCK_OPS_END, reflected);
        checkReflectedClass(DebugScreenCodec.class,
            DebugScreenCodec.DEBUG_SYNC_OP_BASE, DebugScreenCodec.DEBUG_SYNC_OP_END, reflected);
        checkReflectedClass(WearablesCodec.class,
            WearablesCodec.WEARABLES_SYNC_OP_BASE, WearablesCodec.WEARABLES_SYNC_OP_END, reflected);
        checkReflectedClass(ClientVfxCodec.class,
            ClientVfxCodec.CLIENT_VFX_SYNC_OP_BASE, ClientVfxCodec.CLIENT_VFX_SYNC_OP_END, reflected);
        checkReflectedClass(CombatEntityCodec.class,
            CombatEntityCodec.COMBAT_ENTITY_SYNC_OP_BASE, CombatEntityCodec.COMBAT_ENTITY_SYNC_OP_END, reflected);
        checkReflectedClass(ClientMediaCodec.class,
            ClientMediaCodec.CLIENT_MEDIA_SYNC_OP_BASE, ClientMediaCodec.CLIENT_MEDIA_SYNC_OP_END, reflected);
        checkReflectedClass(WorldGenCodec.class,
            WorldGenCodec.WORLDGEN_SYNC_OP_BASE, WorldGenCodec.WORLDGEN_SYNC_OP_END, reflected);
        checkReflectedClass(CommandResults.class,
            CommandResults.COMMAND_SYNC_OP_BASE, CommandResults.COMMAND_SYNC_OP_END, reflected);
        checkReflectedClass(CommandSuggestions.class,
            CommandSuggestions.SUGGEST_SYNC_OP_BASE, CommandSuggestions.SUGGEST_SYNC_OP_END, reflected);
        checkReflectedClass(ServerPolicyCodec.class,
            ServerPolicyCodec.SERVER_POLICY_SYNC_OP_BASE, ServerPolicyCodec.SERVER_POLICY_SYNC_OP_END, reflected);

        // 2. Dispatch predicates used by Mc264Adapter are pairwise disjoint across 0..1100.
        for (int op = 0; op <= 1100; op++) {
            int hits = 0;
            if (PlayerOpsCodec.isPlayerSyncOp(op)) hits++;
            if (PublishedSlotTable.isContainerSyncOp(op)) hits++;
            if (DetachedContainerCodec.isDetachedContainerSyncOp(op)) hits++;
            if (HostCallCodec.isHostCallOp(op)) hits++;
            if (DebugScreenCodec.isDebugSyncOp(op)) hits++;
            if (WearablesCodec.isClientSyncOp(op)) hits++;
            if (WearablesCodec.isAttrSyncOp(op)) hits++;
            if (ClientVfxCodec.isClientSyncOp(op)) hits++;
            if (ClientVfxCodec.isCommonSyncOp(op)) hits++;
            if (CombatEntityCodec.isCombatEntitySyncOp(op)) hits++;
            if (ClientMediaCodec.isClientSyncOp(op)) hits++;
            if (ClientMediaCodec.isCommonSyncOp(op)) hits++;
            if (WorldGenCodec.isWorldGenSyncOp(op)) hits++;
            if (CommandResults.isCommandSyncOp(op)) hits++;
            if (CommandSuggestions.isSuggestSyncOp(op)) hits++;
            if (ServerPolicyCodec.isServerPolicySyncOp(op)) hits++;
            check(hits <= 1, "multiple CFG_HOST_SYNC_CALL dispatch predicates claimed op " + op);
        }
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_DETAILS), "entity_details routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_SPAWN_ENTITY_NBT), "spawn_entity_nbt routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_PLAYER_SET_GAME_MODE), "player_set_game_mode routed to playerOps");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_LOCAL_PLAYER_DROP_HELD), "local_player_drop_held routed to clientMedia");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_LOCAL_PLAYER_MOVEMENT_SET_HELD), "local_player_movement_set_held routed to clientMedia");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_SPRITE_REQUIRE), "sprite_require routed to clientMedia");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_LOCAL_PLAYER_USE_BLOCK), "local_player_use_block routed to clientMedia");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_SET_ITEM_MARKS), "set_item_marks routed to clientMedia");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_SHOW_TOAST), "show_toast routed to clientMedia");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_SOUND_WATCH), "sound_watch routed to clientMedia");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_SET_MUSIC_DELAY), "set_music_delay routed to clientMedia");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_MUSIC_STATE), "music_state routed to clientMedia");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_BLOCK_SCENE_COLLIDE), "block_scene_collide routed to clientMedia");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_MUSIC_HOLD), "music_hold routed to clientMedia");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_MUSIC_DISC_PLAYING), "music_disc_playing routed to clientMedia");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_SET_DEATH_SCREEN), "set_death_screen routed to clientMedia");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_CLIENT_VOICE_STATE), "client_voice_state routed to clientMedia");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_CANVAS_TEX_DESTROYED), "canvas_tex_destroyed routed to clientMedia");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_LOCAL_PLAYER_DIG_BLOCK), "local_player_dig_block routed to clientMedia");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_KEEP_BREAK_PROGRESS), "keep_break_progress routed to clientMedia");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_EYE_HEIGHT), "entity_eye_height routed to playerOps");
        check(WorldGenCodec.isWorldGenSyncOp(WorldGenCodec.SYNC_OP_STRUCTURES_AT), "structures_at routed to worldGen");
        check(WorldGenCodec.isWorldGenSyncOp(WorldGenCodec.SYNC_OP_STRUCTURE_FIND), "structure_find routed to worldGen");
        check(WorldGenCodec.isWorldGenSyncOp(WorldGenCodec.SYNC_OP_STRUCTURE_FIND_POLL), "structure_find_poll routed to worldGen");
        check(WorldGenCodec.isWorldGenSyncOp(WorldGenCodec.SYNC_OP_SET_STRUCTURE_EXCLUSIONS), "set_structure_exclusions routed to worldGen");
        check(WorldGenCodec.isWorldGenSyncOp(WorldGenCodec.SYNC_OP_RESERVE_GENERATION_CELLS), "reserve_generation_cells routed to worldGen");
        check(WorldGenCodec.isWorldGenSyncOp(WorldGenCodec.SYNC_OP_WRITE_CHUNK_SECTIONS_BATCH), "write_chunk_sections_batch routed to worldGen");
        check(WorldGenCodec.isWorldGenSyncOp(WorldGenCodec.SYNC_OP_WRITE_CHUNK_BIOMES_BATCH), "write_chunk_biomes_batch routed to worldGen");
        check(WorldGenCodec.isWorldGenSyncOp(WorldGenCodec.SYNC_OP_RESERVED_GENERATION_CELLS), "reserved_generation_cells routed to worldGen");
        check(WorldGenCodec.isWorldGenSyncOp(WorldGenCodec.SYNC_OP_SAMPLE_GEN_COLUMNS_BUDGETED), "sample_gen_columns_budgeted routed to worldGen");
        check(WorldGenCodec.isWorldGenSyncOp(WorldGenCodec.SYNC_OP_WORLD_SPAWN), "world_spawn routed to worldGen");
        check(WorldGenCodec.isWorldGenSyncOp(WorldGenCodec.SYNC_OP_SET_STRUCTURE_SPACING), "set_structure_spacing routed to worldGen");
        check(WorldGenCodec.isWorldGenSyncOp(WorldGenCodec.SYNC_OP_SET_STRUCTURE_ENABLED), "set_structure_enabled routed to worldGen");
        check(WorldGenCodec.isWorldGenSyncOp(WorldGenCodec.SYNC_OP_SET_STRUCTURE_ENTRY_ENABLED), "set_structure_entry_enabled routed to worldGen");
        check(WorldGenCodec.isWorldGenSyncOp(WorldGenCodec.SYNC_OP_SET_STRUCTURE_SALT), "set_structure_salt routed to worldGen");
        check(WorldGenCodec.isWorldGenSyncOp(WorldGenCodec.SYNC_OP_WRITE_CHUNK_BIOMES), "write_chunk_biomes routed to worldGen");
        check(WorldGenCodec.isWorldGenSyncOp(WorldGenCodec.SYNC_OP_DIM_WORLDGEN_INFO), "dim_worldgen_info routed to worldGen");
        check(WorldGenCodec.isWorldGenSyncOp(WorldGenCodec.SYNC_OP_DIM_WORLDGEN_JSON), "dim_worldgen_json routed to worldGen");
        check(WorldGenCodec.isWorldGenSyncOp(WorldGenCodec.SYNC_OP_FEATURE_GET_BLOCKS), "feature_get_blocks routed to worldGen");
        check(WorldGenCodec.isWorldGenSyncOp(WorldGenCodec.SYNC_OP_BLOCK_OUTLINE_BOXES), "block_outline_boxes routed to worldGen");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_PLAYER_USE_BLOCK), "player_use_block routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_PLAYER_RESPAWN), "player_respawn routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_VILLAGER_INFO), "villager_info routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_VILLAGER_RESTOCK), "villager_restock routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_EFFECTS_EX), "entity_effects_ex routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_DROP_TIMER), "entity_drop_timer routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_BLOCK_STATE), "entity_block_state routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERTING), "zombie_villager_converting routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS), "zombie_villager_conversion_ticks routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_POSE_INFO), "entity_pose_info routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_WEATHER_STATE), "copper_golem_weather_state routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_IS_WAXED), "copper_golem_is_waxed routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_MANNEQUIN_DESCRIPTION), "mannequin_description routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_PLAYER_SAVE), "player_save routed to playerOps");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_PLAYER_PLACE_FROM_SLOT), "player_place_from_slot routed to playerOps");
        check(!PublishedSlotTable.isContainerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_DETAILS), "entity_details not shadowed");
        check(!PublishedSlotTable.isContainerSyncOp(PlayerOpsCodec.SYNC_OP_BLOCK_SOUNDS), "block_sounds not shadowed");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_CONTAINER_NAME), "container_name routed to hostCall");
        check(!HostCallCodec.isHostCallOp(DebugScreenCodec.SYNC_OP_DEBUG_OVERLAY_STATE), "debug op not in hostCall range");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_BLOCK_LID_SET), "block_lid_set routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_CAMPFIRE_INFO), "campfire_info routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_BLOCK_DESTROY_INFO), "block_destroy_info routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_SIGN_IS_WAXED), "sign_is_waxed routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_TRIAL_SPAWNER_COOLDOWN_TICKS), "trial_spawner_cooldown_ticks routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_CLIENT_CLIP), "client_clip routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_COMPARATOR_OUTPUT_SIGNAL), "comparator_output_signal routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_BLOCK_PROPERTIES), "block_properties routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_CLIENT_PICK_INFO), "client_pick_info routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_CLIENT_BLOCK_RENDER_STACK), "client_block_render_stack routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_PLAYER_DEBUG_PERMISSIONS), "player_debug_permissions routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_BLOCK_LOOT_TABLE), "block_loot_table routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_ENTITY_LOOT_TABLE), "entity_loot_table routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_COMMAND_BLOCK_PREVIEW), "command_block_preview routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_ENTITY_HAS_PENDING_LOOT), "entity_has_pending_loot routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER), "player_inventory_transfer routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_PLAYER_GIVE), "player_give routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_ENCHANTMENT_ALLOW_ITEMS), "enchantment_allow_items routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_ENCHANTMENT_ALLOW_PAIR), "enchantment_allow_pair routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_FURNACE_AWARD_EXPERIENCE), "furnace_award_experience routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_ANGER_PIGLINS), "anger_piglins routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_BLOCK_PLACEMENT_STATE_EX), "block_placement_state_ex routed to hostCall");
        check(HostCallCodec.isHostCallOp(HostCallCodec.HC_PLAYER_MENU_DATA), "player_menu_data routed to hostCall");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_NAVIGATION), "entity_navigation routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_TRADE_PRICE_OFFERS), "trade_price_offers routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_PLAYER_SCORE), "player_score routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_TRADE_SET_PRICE_DIFF), "trade_set_price_diff routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_VILLAGER_ROLL_OFFERS), "villager_roll_offers routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_VILLAGER_SET_OFFERS), "villager_set_offers routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_VILLAGER_RELEASE_POIS), "villager_release_pois routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_PROJECTILE_WATCH), "projectile_watch routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_SET_CUSTOM_NAME), "entity_set_custom_name routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_MERGE_NBT), "entity_merge_nbt routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_OWNER), "entity_owner routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_OWNER_UUID), "entity_owner_uuid routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_ALLIED), "entity_allied routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_CAN_TAKE_EFFECT), "entity_can_take_effect routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_PLACEMENT), "entity_placement routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ARROW_COLOR), "arrow_color routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_MAX_HEALTH), "entity_max_health routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_RIDING_POSITION), "entity_riding_position routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_PARTS), "entity_parts routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_LEASH_HOLDER), "entity_leash_holder routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_LOCAL_PLAYER_ENTITY), "local_player_entity routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_FUSE), "entity_fuse routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_FROZEN_TICKS), "entity_frozen_ticks routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_FIRE_TICKS), "entity_fire_ticks routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_SET_FROZEN_TICKS), "entity_set_frozen_ticks routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_EXPLOSION_TARGET_REMOVED), "explosion_target_removed routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_SET_SOUNDS), "entity_set_sounds routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ANVIL_ADJUST), "anvil_adjust routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_GRINDSTONE_SET_RESULT), "grindstone_set_result routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_FIREWORK_BURST), "firework_burst routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_PLAYER_ADD_XP_EX), "player_add_xp_ex routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_OPEN_PLAYER_INVENTORY), "open_player_inventory routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_SET_MELEE), "entity_set_melee routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_SET_MINECART_MAX_SPEED), "set_minecart_max_speed routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_MOB_TARGET_RULE), "mob_target_rule routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_ENTITY_ANIMATE), "entity_animate routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_CRIT_SET), "crit_set routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_CHAT_MESSAGE_TEXT), "chat_message_text routed to combatEntity");
        check(CombatEntityCodec.isCombatEntitySyncOp(CombatEntityCodec.SYNC_OP_CHAT_MESSAGE_SET), "chat_message_set routed to combatEntity");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAYER_SET_MOVEMENT_CHECK),
            "player_set_movement_check routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAYER_MENU_SLOT_GET),
            "player_menu_slot_get routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAYER_BREAK_BLOCK_LATER),
            "player_break_block_later routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAYER_USE_STATE),
            "player_use_state routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAYER_SET_RESPAWN),
            "player_set_respawn routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_OPEN_VANILLA_MENU_AT),
            "open_vanilla_menu_at routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_BOSS_BAR_SET), "boss_bar_set routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_BOSS_BAR_SET_PLAYER), "boss_bar_set_player routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_BOSS_BAR_REMOVE), "boss_bar_remove routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_GAME_EVENT_LISTEN), "game_event_listen routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_GAME_EVENTS), "game_events routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAYER_SET_EXHAUSTION_SCALE), "player_set_exhaustion_scale routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAYER_SET_WEAR_SCALE), "player_set_wear_scale routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_SET_BOAT_FRICTION), "set_boat_friction routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAYER_SET_SPRINT_BLOCKED), "player_set_sprint_blocked routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAY_SOUND_TO_PLAYER), "play_sound_to_player routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_SET_WORLD_WEATHER), "set_weather routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_DEATH_EVENT_SET_TEXT), "death_event_set_text routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_SET_PLAYER_DISPLAY_NAME), "set_player_display_name routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_SET_RAID_WAVES), "set_raid_waves routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_BLOCK_SET_PICK_ITEM), "block_set_pick_item routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_BLOCK_PICK_ITEM), "block_pick_item routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_REGION_CLONE), "region_clone routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_REGION_FILL), "region_fill routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_REGION_DIFF), "region_diff routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_REGION_FIRST_BLOCK), "region_first_block routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_TICK_HOLD), "tick_hold routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_WORLD_SAVE), "world_save routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_WORLD_SAVE_STATE), "world_save_state routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_REGION_LOADED), "region_loaded routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_ANVIL_ADJUST_WEAR), "anvil_adjust_wear routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_ANVIL_SET_CONSUME), "anvil_set_consume routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAYER_CONSUME_STACK), "player_consume_stack routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_WAYPOINT_SET), "waypoint_set routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_WAYPOINT_REMOVE), "waypoint_remove routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_CONTAINER_UNPACK_LOOT), "container_unpack_loot routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_ENCHANTMENT_DENY_PAIR), "enchantment_deny_pair routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_ENCHANTMENT_DENY), "enchantment_deny routed");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_SET_MAP_SCAN),
            "set_map_scan routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_SET_MAP_SCAN_FOR), "set_map_scan_for routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_DIMENSION_FLAGS), "dimension_flags routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_DIMENSION_IS_DAY), "dimension_is_day routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_DROP_CONTAINER_STACK), "drop_container_stack routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_COMMAND_SEND_SUCCESS), "command_send_success routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_SYNTH_ACT_LATER), "synth_act_later routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_SYNTH_ACT_TAKE), "synth_act_take routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_SCHEDULE_BLOCK_TICK), "schedule_block_tick routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_MAP_INFO), "map_info routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAYER_RECIPE_CRAFTED), "player_recipe_crafted routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_POI_FIND), "poi_find routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_OPEN_MERCHANT_MENU), "open_merchant_menu routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_FISHING_SET_BITE), "fishing_set_bite routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_DISPENSE_ITEM), "dispense_item routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAYER_SLEEP_AT), "player_sleep_at routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_WEAPON_AMMO_RULE), "weapon_ammo_rule routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_WORLD_BACKUP_START), "world_backup_start routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_WORLD_BACKUP_STATUS), "world_backup_status routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_SHOULD_TICK_BLOCKS_AT), "should_tick_blocks_at routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_DAMAGE_STACK), "damage_stack routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAYER_TOSS), "player_toss routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_SCREEN_RETURN_CARRIED), "screen_return_carried routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_POSED_SPACE_UPSERT), "posed_space_upsert routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_POSED_SPACE_UPDATE_POSE), "posed_space_update_pose routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_POSED_SPACE_FREE), "posed_space_free routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAYER_ACT_BLOCK_PROXIED), "player_act_block_proxied routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAYER_ACT_BLOCK_PROXIED_TAKE), "player_act_block_proxied_take routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_RELOCATE_BLOCKS_LATER), "relocate_blocks_later routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_SET_BLOCK_DATA), "set_block_data routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_BLOCK_DATA_GET), "block_data_get routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_BLOCK_DATA_REV), "block_data_rev routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_DIMENSION_SUN_ANGLE), "dimension_sun_angle routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAYER_HAS_ADVANCEMENT), "player_has_advancement routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_DRAGON_KILLED_BEFORE), "dragon_killed_before routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_WEATHER_TIMERS), "weather_timers routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAYER_STAT), "player_stat routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_SERVER_TICK_STATE), "server_tick_state routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_BLOCK_CHANGE_STATUS), "block_change_status routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_BLOCK_STATE_PROP_VALUES), "block_state_prop_values routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_SWEEP_PLAYER), "sweep_player routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAYER_KNOWN_MOVEMENT), "player_known_movement routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAYER_TRACKS_CHUNK), "player_tracks_chunk routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_RAYCAST_BLOCK_COLLIDERS), "raycast_block_colliders routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_BLOCK_COLLIDER_COMPRESSIONS), "block_collider_compressions routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAYER_MOVEMENT_SAMPLE), "player_movement_sample routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_COMMAND_ARG_ENTITIES), "command_arg_entities routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_MAP_CREATE_IMAGE),
            "map_create_image routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_SET_MAP_OFF_MAP_MARKER),
            "set_map_off_map_marker routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_SET_BLOCK_TYPE_INSIDE_EFFECT),
            "set_block_type_inside_effect routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_CHUNK_TICKET_TICKING),
            "chunk_ticket_ticking routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAYER_SET_FOOD_MAX),
            "player_set_food_max routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_PLAYER_SET_HUNGER_RULES_OFF),
            "player_set_hunger_rules_off routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_RECIPE_FILTER),
            "recipe_filter routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_SET_GAME_RULE),
            "set_game_rule routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_SET_GAME_RULE_DEFAULT),
            "set_game_rule_default routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_SET_ITEM_MERGE_RULE),
            "set_item_merge_rule routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_BLOCK_COLLIDER_UPSERT),
            "block_collider_upsert routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_BLOCK_COLLIDER_POSE),
            "block_collider_pose routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_BLOCK_COLLIDER_FREE),
            "block_collider_free routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_SET_RANDOM_TICK_RATE),
            "set_random_tick_rate routed to serverPolicy");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_RANDOM_TICK_WATCH),
            "random_tick_watch routed to serverPolicy");
        check(!ServerPolicyCodec.isServerPolicySyncOp(899) && !ServerPolicyCodec.isServerPolicySyncOp(1100),
            "serverPolicy range is strictly 900..1099");
        check(!HostCallCodec.isHostCallOp(300), "op 300 not swallowed by hostCall range");

        // 3. Sibling internal opcode namespaces stay collision-free.
        checkUniqueIntPrefix(HostQueryCodec.class, "OP_");
        check(HostQueryCodec.OP_CLIENT_TEXT == 44, "HostQueryCodec.OP_CLIENT_TEXT == 44");
        check(HostQueryCodec.OP_HIDE_CLIENT_MESSAGE == 45, "HostQueryCodec.OP_HIDE_CLIENT_MESSAGE == 45");
        check(HostQueryCodec.OP_SCOREBOARD == 46, "HostQueryCodec.OP_SCOREBOARD == 46");
        check(HostQueryCodec.OP_CLIENT_OPTION == 47, "HostQueryCodec.OP_CLIENT_OPTION == 47");
        check(HostQueryCodec.OP_PLAYER_SKIN == 48, "HostQueryCodec.OP_PLAYER_SKIN == 48");
        check(HostQueryCodec.OP_HIDE_SIDEBAR_CHARS == 49, "HostQueryCodec.OP_HIDE_SIDEBAR_CHARS == 49");
        check(HostQueryCodec.OP_DELTA_TRACKER == 50, "HostQueryCodec.OP_DELTA_TRACKER == 50");
        check(HostQueryCodec.OP_MENU_SELECTED_OFFER == 51, "HostQueryCodec.OP_MENU_SELECTED_OFFER == 51");
        check(HostQueryCodec.OP_ENTITY_TYPE_IS_LIVING == 52, "HostQueryCodec.OP_ENTITY_TYPE_IS_LIVING == 52");
        check(HostQueryCodec.OP_TOOLTIP_HIDE_COMPONENT == 53, "HostQueryCodec.OP_TOOLTIP_HIDE_COMPONENT == 53");
        check(HostQueryCodec.OP_TITLE_STATE == 54, "HostQueryCodec.OP_TITLE_STATE == 54");
        check(HostQueryCodec.OP_CLIENT_MESSAGE_KEY == 55, "HostQueryCodec.OP_CLIENT_MESSAGE_KEY == 55");
        check(HostQueryCodec.OP_SET_TAB_PING_TEXT == 56, "HostQueryCodec.OP_SET_TAB_PING_TEXT == 56");
        check(HostQueryCodec.OP_ENTITY_ATTR_DEFAULT == 57, "HostQueryCodec.OP_ENTITY_ATTR_DEFAULT == 57");
        check(HostQueryCodec.OP_EFFECT_INFO == 58, "HostQueryCodec.OP_EFFECT_INFO == 58");
        check(HostQueryCodec.OP_SCOREBOARD_PAGE == 59, "HostQueryCodec.OP_SCOREBOARD_PAGE == 59");
        check(HostQueryCodec.OP_ENSURE_SIDEBAND_RING == 60, "HostQueryCodec.OP_ENSURE_SIDEBAND_RING == 60");
        check(HostQueryCodec.OP_UNIHEX_GLYPH == 61, "HostQueryCodec.OP_UNIHEX_GLYPH == 61");
        checkUniqueIntPrefix(PlayerOpsCodec.class, "SUB_");
        checkUniqueIntPrefix(DebugScreenCodec.class, "OPT_");

        // 4. Full-tree Java <-> Blood scan catches newly added codec classes and cross-language drift.
        Path repo = findRepoRoot();
        check(repo != null, "could not locate repository root from " + Paths.get("").toAbsolutePath());
        Map<Integer, String> javaByVal = new TreeMap<>();
        Map<String, Integer> javaByCanon = new LinkedHashMap<>();
        scanJavaDir(repo.resolve("host/src/main/java"), javaByVal, javaByCanon);
        scanJavaDir(repo.resolve("host/src/mc264/java"), javaByVal, javaByCanon);

        Map<Integer, String> bloodByVal = new TreeMap<>();
        Map<String, Integer> bloodByName = new LinkedHashMap<>();
        List<TypedSyncCall> typedCalls = new ArrayList<>();
        int[] simSinkDirectCalls = new int[1];
        scanBloodDir(repo.resolve("packages"), bloodByVal, bloodByName, typedCalls, simSinkDirectCalls);

        check(javaByVal.size() >= reflected.size(),
            "source scan found fewer Java sync ops (" + javaByVal.size() + ") than reflection (" + reflected.size() + ")");
        for (Map.Entry<String, Integer> e : javaByCanon.entrySet()) {
            Integer bv = bloodByName.get(e.getKey());
            check(bv != null, "Java sync opcode " + e.getKey() + "=" + e.getValue() + " missing in Blood");
            check(bv != null && bv.intValue() == e.getValue().intValue(),
                "Java/Blood sync opcode mismatch for " + e.getKey() + ": Java=" + e.getValue() + " Blood=" + bv);
        }
        for (Map.Entry<String, Integer> e : bloodByName.entrySet()) {
            Integer jv = javaByCanon.get(e.getKey());
            check(jv != null, "Blood sync opcode " + e.getKey() + "=" + e.getValue() + " missing in Java");
        }

        // 5. Every sync opcode must be classified as read-only or mutating in sim_sink.blood,
        // and all non-test Blood call sites must funnel through rt_host_sync_call_{read,mut}.
        check(simSinkDirectCalls[0] == 2,
            "expected exactly 2 direct msys_host_sync_call sites in sim_sink.blood, found "
                + simSinkDirectCalls[0]);
        String simSinkText = Files.readString(
            repo.resolve("packages/runtime/sim_sink.blood"), StandardCharsets.UTF_8);
        Set<String> readOnlyOps = parseSyncOpPredicate(simSinkText, "rt_host_sync_op_is_read_only");
        Set<String> mutatingOps = parseSyncOpPredicate(simSinkText, "rt_host_sync_op_is_mutating");
        for (String name : readOnlyOps) {
            check(bloodByName.containsKey(name),
                "unknown sync opcode in rt_host_sync_op_is_read_only: " + name);
            check(!mutatingOps.contains(name),
                "sync opcode listed as both read-only and mutating: " + name);
        }
        for (String name : mutatingOps) {
            check(bloodByName.containsKey(name),
                "unknown sync opcode in rt_host_sync_op_is_mutating: " + name);
        }
        for (Map.Entry<String, Integer> e : bloodByName.entrySet()) {
            String name = e.getKey();
            check(readOnlyOps.contains(name) || mutatingOps.contains(name),
                "unclassified sync opcode " + name + "=" + e.getValue()
                    + ": add to rt_host_sync_op_is_read_only or rt_host_sync_op_is_mutating in sim_sink.blood");
        }
        check(mutatingOps.contains("SYNC_OP_POLL_INTERCEPTED_PARTICLES"),
            "SYNC_OP_POLL_INTERCEPTED_PARTICLES drains host queue and must be mutating");
        check(mutatingOps.contains("SYNC_OP_CONTAINER_DRAIN_DELTAS"),
            "SYNC_OP_CONTAINER_DRAIN_DELTAS drains host deltas and must be mutating");
        check(DetachedContainerCodec.isDetachedContainerSyncOp(DetachedContainerCodec.SYNC_OP_DETACHED_CONTAINER_OPEN),
            "detached_container_open routed to detachedContainer");
        check(DetachedContainerCodec.isDetachedContainerSyncOp(DetachedContainerCodec.SYNC_OP_DETACHED_CONTAINER_POLL),
            "detached_container_poll routed to detachedContainer");
        check(DetachedContainerCodec.isDetachedContainerSyncOp(DetachedContainerCodec.SYNC_OP_DETACHED_CONTAINER_CLOSE),
            "detached_container_close routed to detachedContainer");
        check(DetachedContainerCodec.isDetachedContainerSyncOp(DetachedContainerCodec.SYNC_OP_CONTAINER_SIGNAL_OF),
            "container_signal_of routed to detachedContainer");
        check(!DetachedContainerCodec.isDetachedContainerSyncOp(54) && !DetachedContainerCodec.isDetachedContainerSyncOp(59),
            "detachedContainer sub-range is strictly 55..58");
        check(mutatingOps.contains("SYNC_OP_DETACHED_CONTAINER_OPEN"), "detached_container_open must be mutating");
        check(mutatingOps.contains("SYNC_OP_DETACHED_CONTAINER_POLL"), "detached_container_poll must be mutating");
        check(mutatingOps.contains("SYNC_OP_DETACHED_CONTAINER_CLOSE"), "detached_container_close must be mutating");
        check(readOnlyOps.contains("SYNC_OP_CONTAINER_SIGNAL_OF"), "container_signal_of must stay read-only");
        check(mutatingOps.contains("SYNC_OP_DAMAGE_PLAYER_ITEM"), "damage_player_item must be mutating");
        check(mutatingOps.contains("HC_PLACE_BLOCK_AS"), "place_block_as must be mutating");
        check(mutatingOps.contains("HC_SET_BLOCK_FLAGS"), "set_block_flags must be mutating");
        check(mutatingOps.contains("HC_LEVEL_EVENT"), "level_event must be mutating");
        check(mutatingOps.contains("HC_SET_BLOCK_IMITATE"), "set_block_imitate must be mutating");
        check(mutatingOps.contains("SYNC_OP_CLIENT_OPTION_INT_SET"), "client_option_int_set must be mutating");
        check(mutatingOps.contains("SYNC_OP_CHAT_INPUT_SET"), "chat_input_set must be mutating");
        check(mutatingOps.contains("SYNC_OP_DEBUG_HIDE_LINES"), "debug_hide_lines must be mutating");
        check(mutatingOps.contains("SYNC_OP_OPEN_CHAT"), "open_chat must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_SCREEN_OFFSET"), "set_screen_offset must be mutating");
        check(mutatingOps.contains("SYNC_OP_CHAT_HISTORY_ADD"), "chat_history_add must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_CHAT_HISTORY_LIMIT"), "set_chat_history_limit must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_CHAT_KEEP"), "set_chat_keep must be mutating");
        check(mutatingOps.contains("SYNC_OP_EDITOR_INSERT"), "editor_insert must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_HEART_BLINK"), "set_heart_blink must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_CHAT_LINE_STYLE"), "set_chat_line_style must be mutating");
        check(mutatingOps.contains("SYNC_OP_CHAT_LINE_DECORATE"), "chat_line_decorate must be mutating");
        check(mutatingOps.contains("SYNC_OP_CHAT_LINE_HIDE"), "chat_line_hide must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_TOAST_SUPPRESS"), "set_toast_suppress must be mutating");
        check(mutatingOps.contains("SYNC_OP_SCREEN_BUTTON_HIDE"), "screen_button_hide must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_CREATE_WORLD_SEED"), "set_create_world_seed must be mutating");
        check(readOnlyOps.contains("SYNC_OP_CHAT_HISTORY_GET"), "chat_history_get must be read-only");
        check(readOnlyOps.contains("SYNC_OP_CONTEXTUAL_BAR"), "contextual_bar must be read-only");
        check(readOnlyOps.contains("SYNC_OP_GAMEPAD_STATE_GET"), "gamepad_state_get must be read-only");
        check(mutatingOps.contains("SYNC_OP_CLIPBOARD_SET_SCREENSHOT"), "clipboard_set_screenshot must be mutating");
        check(readOnlyOps.contains("SYNC_OP_CHAT_INPUT_GET"), "chat_input_get must stay read-only");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CHAT_INPUT_GET), "chat_input_get routed to debugSync");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CHAT_INPUT_SET), "chat_input_set routed to debugSync");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_DEBUG_HIDE_LINES), "debug_hide_lines routed to debugSync");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_OPEN_CHAT), "open_chat routed to debugSync");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_SET_SCREEN_OFFSET), "set_screen_offset routed to debugSync");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CHAT_HISTORY_GET), "chat_history_get routed to debugSync");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CHAT_HISTORY_ADD), "chat_history_add routed to debugSync");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_EDITOR_INSERT), "editor_insert routed to debugSync");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_SET_CHAT_HISTORY_LIMIT), "set_chat_history_limit routed to debugSync");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_SET_CHAT_KEEP), "set_chat_keep routed to debugSync");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_SET_HEART_BLINK), "set_heart_blink routed to debugSync");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CONTEXTUAL_BAR), "contextual_bar routed to debugSync");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CHAT_LINE_DECORATE), "chat_line_decorate routed to debugSync");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CHAT_LINE_HIDE), "chat_line_hide routed to debugSync");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_SET_TOAST_SUPPRESS), "set_toast_suppress routed to debugSync");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_SCREEN_BUTTON_HIDE), "screen_button_hide routed to debugSync");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_SET_CREATE_WORLD_SEED), "set_create_world_seed routed to debugSync");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_GAMEPAD_STATE_GET), "gamepad_state_get routed to debugSync");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_SET_CHAT_LINE_STYLE), "set_chat_line_style routed to debugSync");
        check(DebugScreenCodec.isDebugSyncOp(DebugScreenCodec.SYNC_OP_CLIPBOARD_SET_SCREENSHOT), "clipboard_set_screenshot routed to debugSync");
        check(mutatingOps.contains("SYNC_OP_EXPLODE"), "explode must be mutating");
        check(mutatingOps.contains("SYNC_OP_SPAWN_ENTITY_NBT"), "spawn_entity_nbt must be mutating");
        check(mutatingOps.contains("SYNC_OP_PLAYER_SET_GAME_MODE"), "player_set_game_mode must be mutating");
        check(mutatingOps.contains("SYNC_OP_LOCAL_PLAYER_DROP_HELD"), "local_player_drop_held must be mutating");
        check(mutatingOps.contains("SYNC_OP_LOCAL_PLAYER_MOVEMENT_SET_HELD"), "local_player_movement_set_held must be mutating");
        check(mutatingOps.contains("SYNC_OP_SPRITE_REQUIRE"), "sprite_require must be mutating");
        check(mutatingOps.contains("SYNC_OP_LOCAL_PLAYER_USE_BLOCK"), "local_player_use_block must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_ITEM_MARKS"), "set_item_marks must be mutating");
        check(mutatingOps.contains("SYNC_OP_SHOW_TOAST"), "show_toast must be mutating");
        check(mutatingOps.contains("SYNC_OP_SOUND_WATCH"), "sound_watch must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_MUSIC_DELAY"), "set_music_delay must be mutating");
        check(mutatingOps.contains("SYNC_OP_KEEP_BREAK_PROGRESS"), "keep_break_progress must be mutating");
        check(readOnlyOps.contains("SYNC_OP_MUSIC_STATE"), "music_state must stay read-only");
        check(mutatingOps.contains("SYNC_OP_BLOCK_SCENE_COLLIDE"), "block_scene_collide must be mutating");
        check(mutatingOps.contains("SYNC_OP_MUSIC_HOLD"), "music_hold must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_DEATH_SCREEN"), "set_death_screen must be mutating");
        check(readOnlyOps.contains("SYNC_OP_MUSIC_DISC_PLAYING"), "music_disc_playing must be read-only");
        check(readOnlyOps.contains("SYNC_OP_CLIENT_VOICE_STATE"), "client_voice_state must be read-only");
        check(mutatingOps.contains("SYNC_OP_CANVAS_TEX_DESTROYED"), "canvas_tex_destroyed must be mutating");
        check(mutatingOps.contains("SYNC_OP_LOCAL_PLAYER_DIG_BLOCK"), "local_player_dig_block must be mutating");
        check(mutatingOps.contains("SYNC_OP_PLAYER_USE_BLOCK"), "player_use_block must be mutating");
        check(mutatingOps.contains("SYNC_OP_PLAYER_BREAK_BLOCK_LATER"), "player_break_block_later must be mutating");
        check(mutatingOps.contains("SYNC_OP_PLAYER_SAVE"), "player_save must be mutating");
        check(mutatingOps.contains("SYNC_OP_PLAYER_SET_RESPAWN"), "player_set_respawn must be mutating");
        check(mutatingOps.contains("SYNC_OP_OPEN_VANILLA_MENU_AT"), "open_vanilla_menu_at must be mutating");
        check(mutatingOps.contains("SYNC_OP_BOSS_BAR_SET"), "boss_bar_set must be mutating");
        check(mutatingOps.contains("SYNC_OP_BOSS_BAR_SET_PLAYER"), "boss_bar_set_player must be mutating");
        check(mutatingOps.contains("SYNC_OP_BOSS_BAR_REMOVE"), "boss_bar_remove must be mutating");
        check(mutatingOps.contains("SYNC_OP_GAME_EVENT_LISTEN"), "game_event_listen must be mutating");
        check(mutatingOps.contains("SYNC_OP_PLAYER_SET_EXHAUSTION_SCALE"), "player_set_exhaustion_scale must be mutating");
        check(mutatingOps.contains("SYNC_OP_PLAYER_SET_WEAR_SCALE"), "player_set_wear_scale must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_BOAT_FRICTION"), "set_boat_friction must be mutating");
        check(mutatingOps.contains("SYNC_OP_PLAYER_SET_SPRINT_BLOCKED"), "player_set_sprint_blocked must be mutating");
        check(mutatingOps.contains("SYNC_OP_PLAY_SOUND_TO_PLAYER"), "play_sound_to_player must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_WORLD_WEATHER"), "set_weather must be mutating");
        check(mutatingOps.contains("SYNC_OP_DEATH_EVENT_SET_TEXT"), "death_event_set_text must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_PLAYER_DISPLAY_NAME"), "set_player_display_name must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_RAID_WAVES"), "set_raid_waves must be mutating");
        check(mutatingOps.contains("SYNC_OP_BLOCK_SET_PICK_ITEM"), "block_set_pick_item must be mutating");
        check(mutatingOps.contains("SYNC_OP_ANVIL_ADJUST_WEAR"), "anvil_adjust_wear must be mutating");
        check(mutatingOps.contains("SYNC_OP_ANVIL_SET_CONSUME"), "anvil_set_consume must be mutating");
        check(mutatingOps.contains("SYNC_OP_PLAYER_CONSUME_STACK"), "player_consume_stack must be mutating");
        check(mutatingOps.contains("SYNC_OP_WAYPOINT_SET"), "waypoint_set must be mutating");
        check(mutatingOps.contains("SYNC_OP_WAYPOINT_REMOVE"), "waypoint_remove must be mutating");
        check(mutatingOps.contains("SYNC_OP_CONTAINER_UNPACK_LOOT"), "container_unpack_loot must be mutating");
        check(mutatingOps.contains("SYNC_OP_ENCHANTMENT_DENY_PAIR"), "enchantment_deny_pair must be mutating");
        check(mutatingOps.contains("SYNC_OP_ENCHANTMENT_DENY"), "enchantment_deny must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_MINECART_MAX_SPEED"), "set_minecart_max_speed must be mutating");
        check(mutatingOps.contains("SYNC_OP_MOB_TARGET_RULE"), "mob_target_rule must be mutating");
        check(mutatingOps.contains("SYNC_OP_ENTITY_ANIMATE"), "entity_animate must be mutating");
        check(mutatingOps.contains("SYNC_OP_CRIT_SET"), "crit_set must be mutating");
        check(readOnlyOps.contains("SYNC_OP_GAME_EVENTS"), "game_events must be read-only");
        check(mutatingOps.contains("SYNC_OP_PLAYER_PLACE_FROM_SLOT"), "player_place_from_slot must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_BIOME"), "set_biome must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_SIGN_TEXT"), "set_sign_text must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_STRUCTURE_SPACING"), "set_structure_spacing must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_STRUCTURE_ENABLED"), "set_structure_enabled must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_STRUCTURE_ENTRY_ENABLED"), "set_structure_entry_enabled must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_STRUCTURE_EXCLUSIONS"), "set_structure_exclusions must be mutating");
        check(mutatingOps.contains("SYNC_OP_RESERVE_GENERATION_CELLS"), "reserve_generation_cells must be mutating");
        check(mutatingOps.contains("SYNC_OP_WRITE_CHUNK_SECTIONS_BATCH"), "write_chunk_sections_batch must be mutating");
        check(mutatingOps.contains("SYNC_OP_WRITE_CHUNK_BIOMES_BATCH"), "write_chunk_biomes_batch must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_STRUCTURE_SALT"), "set_structure_salt must be mutating");
        check(mutatingOps.contains("SYNC_OP_WRITE_CHUNK_BIOMES"), "write_chunk_biomes must be mutating");
        check(mutatingOps.contains("HC_CHUNK_TICKET"), "chunk_ticket must be mutating");
        check(mutatingOps.contains("HC_ENTITY_PLAY_AMBIENT_SOUND"), "entity_play_ambient_sound must be mutating");
        check(mutatingOps.contains("HC_BLOCK_LID_SET"), "block_lid_set must be mutating");
        check(mutatingOps.contains("HC_PLAYER_INVENTORY_TRANSFER"), "player_inventory_transfer must be mutating");
        check(mutatingOps.contains("HC_PLAYER_GIVE"), "player_give must be mutating");
        check(mutatingOps.contains("HC_ENCHANTMENT_ALLOW_ITEMS"), "enchantment_allow_items must be mutating");
        check(mutatingOps.contains("HC_ENCHANTMENT_ALLOW_PAIR"), "enchantment_allow_pair must be mutating");
        check(mutatingOps.contains("HC_FURNACE_AWARD_EXPERIENCE"), "furnace_award_experience must be mutating");
        check(mutatingOps.contains("HC_ANGER_PIGLINS"), "anger_piglins must be mutating");
        check(mutatingOps.contains("SYNC_OP_ENTITY_SET_CUSTOM_NAME"), "entity_set_custom_name must be mutating");
        check(mutatingOps.contains("SYNC_OP_ENTITY_MERGE_NBT"), "entity_merge_nbt must be mutating");
        check(mutatingOps.contains("SYNC_OP_FIREWORK_BURST"), "firework_burst must be mutating");
        check(mutatingOps.contains("SYNC_OP_PLAYER_ADD_XP_EX"), "player_add_xp_ex must be mutating");
        check(mutatingOps.contains("SYNC_OP_OPEN_PLAYER_INVENTORY"), "open_player_inventory must be mutating");
        check(mutatingOps.contains("SYNC_OP_ANVIL_ADJUST"), "anvil_adjust must be mutating");
        check(mutatingOps.contains("SYNC_OP_GRINDSTONE_SET_RESULT"), "grindstone_set_result must be mutating");
        check(mutatingOps.contains("SYNC_OP_ENTITY_SET_MELEE"), "entity_set_melee must be mutating");
        check(mutatingOps.contains("SYNC_OP_CHAT_MESSAGE_SET"), "chat_message_set must be mutating");
        check(mutatingOps.contains("SYNC_OP_EXEC_CMD_RESERVE"), "exec_cmd_reserve must be mutating");
        check(mutatingOps.contains("SYNC_OP_EXEC_CMD_RELEASE"), "exec_cmd_release must be mutating");
        check(mutatingOps.contains("SYNC_OP_EXEC_CMD_TAKE"), "exec_cmd_take must be mutating");
        check(mutatingOps.contains("SYNC_OP_EXEC_CMD_CLEAR_SLOT"), "exec_cmd_clear_slot must be mutating");
        check(mutatingOps.contains("SYNC_OP_EXEC_CMD_CLEAR_ALL"), "exec_cmd_clear_all must be mutating");
        check(mutatingOps.contains("SYNC_OP_CMD_SUGGEST_SET"), "cmd_suggest_set must be mutating");
        check(mutatingOps.contains("SYNC_OP_CMD_SUGGEST_CLEAR_SLOT"), "cmd_suggest_clear_slot must be mutating");
        check(mutatingOps.contains("SYNC_OP_CMD_SUGGEST_CLEAR_ALL"), "cmd_suggest_clear_all must be mutating");
        check(mutatingOps.contains("SYNC_OP_CMD_SUGGEST_CLEAR_SERVER"), "cmd_suggest_clear_server must be mutating");
        check(mutatingOps.contains("SYNC_OP_CMD_SUGGEST_REPLY"), "cmd_suggest_reply must be mutating");
        check(mutatingOps.contains("SYNC_OP_PLAYER_SET_MOVEMENT_CHECK"), "player_set_movement_check must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_MAP_SCAN"), "set_map_scan must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_MAP_SCAN_FOR"), "set_map_scan_for must be mutating");
        check(mutatingOps.contains("SYNC_OP_DROP_CONTAINER_STACK"), "drop_container_stack must be mutating");
        check(mutatingOps.contains("SYNC_OP_COMMAND_SEND_SUCCESS"), "command_send_success must be mutating");
        check(mutatingOps.contains("SYNC_OP_SYNTH_ACT_LATER"), "synth_act_later must be mutating");
        check(mutatingOps.contains("SYNC_OP_SYNTH_ACT_TAKE"), "synth_act_take must be mutating");
        check(mutatingOps.contains("SYNC_OP_SCHEDULE_BLOCK_TICK"), "schedule_block_tick must be mutating");
        check(mutatingOps.contains("SYNC_OP_PLAYER_RECIPE_CRAFTED"), "player_recipe_crafted must be mutating");
        check(mutatingOps.contains("SYNC_OP_OPEN_MERCHANT_MENU"), "open_merchant_menu must be mutating");
        check(mutatingOps.contains("SYNC_OP_FISHING_SET_BITE"), "fishing_set_bite must be mutating");
        check(mutatingOps.contains("SYNC_OP_DISPENSE_ITEM"), "dispense_item must be mutating");
        check(mutatingOps.contains("SYNC_OP_DAMAGE_STACK"), "damage_stack must be mutating");
        check(mutatingOps.contains("SYNC_OP_PLAYER_TOSS"), "player_toss must be mutating");
        check(mutatingOps.contains("SYNC_OP_SCREEN_RETURN_CARRIED"), "screen_return_carried must be mutating");
        check(mutatingOps.contains("SYNC_OP_PLAYER_SLEEP_AT"), "player_sleep_at must be mutating");
        check(mutatingOps.contains("SYNC_OP_WEAPON_AMMO_RULE"), "weapon_ammo_rule must be mutating");
        check(mutatingOps.contains("SYNC_OP_WORLD_BACKUP_START"), "world_backup_start must be mutating");
        check(readOnlyOps.contains("SYNC_OP_WORLD_BACKUP_STATUS"), "world_backup_status must be read-only");
        check(readOnlyOps.contains("SYNC_OP_SHOULD_TICK_BLOCKS_AT"), "should_tick_blocks_at must be read-only");
        check(readOnlyOps.contains("SYNC_OP_DIMENSION_SUN_ANGLE"), "dimension_sun_angle must be read-only");
        check(readOnlyOps.contains("SYNC_OP_DIMENSION_FLAGS"), "dimension_flags must be read-only");
        check(readOnlyOps.contains("SYNC_OP_BLOCK_PICK_ITEM"), "block_pick_item must be read-only");
        check(mutatingOps.contains("SYNC_OP_REGION_CLONE"), "region_clone must be mutating");
        check(mutatingOps.contains("SYNC_OP_REGION_FILL"), "region_fill must be mutating");
        check(readOnlyOps.contains("SYNC_OP_REGION_DIFF"), "region_diff must be read-only");
        check(readOnlyOps.contains("SYNC_OP_REGION_FIRST_BLOCK"), "region_first_block must be read-only");
        check(mutatingOps.contains("SYNC_OP_TICK_HOLD"), "tick_hold must be mutating");
        check(mutatingOps.contains("SYNC_OP_WORLD_SAVE"), "world_save must be mutating");
        check(readOnlyOps.contains("SYNC_OP_WORLD_SAVE_STATE"), "world_save_state must be read-only");
        check(readOnlyOps.contains("SYNC_OP_REGION_LOADED"), "region_loaded must be read-only");
        check(readOnlyOps.contains("SYNC_OP_DIMENSION_IS_DAY"), "dimension_is_day must be read-only");
        check(readOnlyOps.contains("SYNC_OP_MAP_INFO"), "map_info must be read-only");
        check(readOnlyOps.contains("SYNC_OP_POI_FIND"), "poi_find must be read-only");
        check(readOnlyOps.contains("SYNC_OP_PLAYER_HAS_ADVANCEMENT"), "player_has_advancement must be read-only");
        check(readOnlyOps.contains("SYNC_OP_DRAGON_KILLED_BEFORE"), "dragon_killed_before must be read-only");
        check(readOnlyOps.contains("SYNC_OP_WEATHER_TIMERS"), "weather_timers must be read-only");
        check(readOnlyOps.contains("SYNC_OP_PLAYER_STAT"), "player_stat must be read-only");
        check(readOnlyOps.contains("SYNC_OP_SERVER_TICK_STATE"), "server_tick_state must be read-only");
        check(readOnlyOps.contains("SYNC_OP_BLOCK_CHANGE_STATUS"), "block_change_status must be read-only");
        check(readOnlyOps.contains("SYNC_OP_BLOCK_STATE_PROP_VALUES"), "block_state_prop_values must be read-only");
        check(readOnlyOps.contains("SYNC_OP_SWEEP_PLAYER"), "sweep_player must be read-only");
        check(readOnlyOps.contains("SYNC_OP_PLAYER_KNOWN_MOVEMENT"), "player_known_movement must be read-only");
        check(readOnlyOps.contains("SYNC_OP_PLAYER_TRACKS_CHUNK"), "player_tracks_chunk must be read-only");
        check(readOnlyOps.contains("SYNC_OP_RAYCAST_BLOCK_COLLIDERS"), "raycast_block_colliders must be read-only");
        check(readOnlyOps.contains("SYNC_OP_BLOCK_COLLIDER_COMPRESSIONS"), "block_collider_compressions must be read-only");
        check(readOnlyOps.contains("SYNC_OP_PLAYER_MOVEMENT_SAMPLE"), "player_movement_sample must be read-only");
        check(readOnlyOps.contains("SYNC_OP_COMMAND_ARG_ENTITIES"), "command_arg_entities must be read-only");
        check(mutatingOps.contains("SYNC_OP_RELOCATE_BLOCKS_LATER"), "relocate_blocks_later must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_BLOCK_DATA"), "set_block_data must be mutating");
        check(readOnlyOps.contains("SYNC_OP_BLOCK_DATA_GET"), "block_data_get must be read-only");
        check(readOnlyOps.contains("SYNC_OP_BLOCK_DATA_REV"), "block_data_rev must be read-only");
        check(mutatingOps.contains("SYNC_OP_MAP_CREATE_IMAGE"), "map_create_image must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_MAP_OFF_MAP_MARKER"), "set_map_off_map_marker must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_BLOCK_TYPE_INSIDE_EFFECT"), "set_block_type_inside_effect must be mutating");
        check(mutatingOps.contains("SYNC_OP_CHUNK_TICKET_TICKING"), "chunk_ticket_ticking must be mutating");
        check(mutatingOps.contains("SYNC_OP_PLAYER_SET_FOOD_MAX"), "player_set_food_max must be mutating");
        check(mutatingOps.contains("SYNC_OP_PLAYER_SET_HUNGER_RULES_OFF"), "player_set_hunger_rules_off must be mutating");
        check(mutatingOps.contains("SYNC_OP_RECIPE_FILTER"), "recipe_filter must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_GAME_RULE"), "set_game_rule must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_GAME_RULE_DEFAULT"), "set_game_rule_default must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_ITEM_MERGE_RULE"), "set_item_merge_rule must be mutating");
        check(mutatingOps.contains("SYNC_OP_BLOCK_COLLIDER_UPSERT"), "block_collider_upsert must be mutating");
        check(mutatingOps.contains("SYNC_OP_BLOCK_COLLIDER_POSE"), "block_collider_pose must be mutating");
        check(mutatingOps.contains("SYNC_OP_BLOCK_COLLIDER_FREE"), "block_collider_free must be mutating");
        check(mutatingOps.contains("SYNC_OP_SET_RANDOM_TICK_RATE"), "set_random_tick_rate must be mutating");
        check(mutatingOps.contains("SYNC_OP_RANDOM_TICK_WATCH"), "random_tick_watch must be mutating");
        check(ServerPolicyCodec.isServerPolicySyncOp(ServerPolicyCodec.SYNC_OP_MOB_GRIEF_WATCH), "mob_grief_watch routed to serverPolicy");
        check(mutatingOps.contains("SYNC_OP_MOB_GRIEF_WATCH"), "mob_grief_watch must be mutating");
        check(readOnlyOps.contains("HC_MATCH_CRAFTING"), "match_crafting must stay read-only");
        check(readOnlyOps.contains("HC_CONTAINER_NAME"), "container_name must stay read-only");
        check(readOnlyOps.contains("HC_CAMPFIRE_INFO"), "campfire_info must stay read-only");
        check(readOnlyOps.contains("HC_BLOCK_DESTROY_INFO"), "block_destroy_info must stay read-only");
        check(readOnlyOps.contains("HC_SIGN_IS_WAXED"), "sign_is_waxed must stay read-only");
        check(readOnlyOps.contains("HC_TRIAL_SPAWNER_COOLDOWN_TICKS"), "trial_spawner_cooldown_ticks must stay read-only");
        check(readOnlyOps.contains("HC_CLIENT_CLIP"), "client_clip must stay read-only");
        check(readOnlyOps.contains("HC_COMPARATOR_OUTPUT_SIGNAL"), "comparator_output_signal must stay read-only");
        check(readOnlyOps.contains("HC_BLOCK_PROPERTIES"), "block_properties must stay read-only");
        check(readOnlyOps.contains("HC_CLIENT_PICK_INFO"), "client_pick_info must stay read-only");
        check(readOnlyOps.contains("HC_CLIENT_BLOCK_RENDER_STACK"), "client_block_render_stack must stay read-only");
        check(readOnlyOps.contains("HC_PLAYER_DEBUG_PERMISSIONS"), "player_debug_permissions must stay read-only");
        check(readOnlyOps.contains("HC_BLOCK_LOOT_TABLE"), "block_loot_table must stay read-only");
        check(readOnlyOps.contains("HC_ENTITY_LOOT_TABLE"), "entity_loot_table must stay read-only");
        check(readOnlyOps.contains("HC_COMMAND_BLOCK_PREVIEW"), "command_block_preview must stay read-only");
        check(readOnlyOps.contains("HC_ENTITY_HAS_PENDING_LOOT"), "entity_has_pending_loot must stay read-only");
        check(readOnlyOps.contains("HC_BLOCK_PLACEMENT_STATE_EX"), "block_placement_state_ex must stay read-only");
        check(readOnlyOps.contains("HC_PLAYER_MENU_DATA"), "player_menu_data must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_PLAYER_USE_STATE"), "player_use_state must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_PLAYER_MENU_SLOT_GET"), "player_menu_slot_get must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_NAVIGATION"), "entity_navigation must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_TRADE_PRICE_OFFERS"), "trade_price_offers must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_PLAYER_SCORE"), "player_score must stay read-only");
        check(mutatingOps.contains("SYNC_OP_TRADE_SET_PRICE_DIFF"), "trade_set_price_diff must be mutating");
        check(mutatingOps.contains("SYNC_OP_VILLAGER_ROLL_OFFERS"), "villager_roll_offers must be mutating");
        check(mutatingOps.contains("SYNC_OP_VILLAGER_SET_OFFERS"), "villager_set_offers must be mutating");
        check(mutatingOps.contains("SYNC_OP_VILLAGER_RELEASE_POIS"), "villager_release_pois must be mutating");
        check(mutatingOps.contains("SYNC_OP_ENTITY_SET_SOUNDS"), "entity_set_sounds must be mutating");
        check(mutatingOps.contains("SYNC_OP_PROJECTILE_WATCH"), "projectile_watch must be mutating");
        check(readOnlyOps.contains("SYNC_OP_CLIENT_DAMAGE_EVENTS"), "client_damage_events is a read-only ring read");
        check(readOnlyOps.contains("SYNC_OP_CLIENT_DAMAGE_SOURCE_POS"), "client_damage_source_pos is a read-only ring read");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_CLIENT_DAMAGE_SOURCE_POS), "client_damage_source_pos routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_CLIENT_DAMAGE_SOURCE_POS), "client_damage_source_pos not common");
        check(readOnlyOps.contains("SYNC_OP_CLIENT_BLOCK_EVENTS"), "client_block_events is a read-only ring read");
        check(readOnlyOps.contains("SYNC_OP_CLIENT_ENTITY_EVENTS"), "client_entity_events is a read-only ring read");
        check(readOnlyOps.contains("SYNC_OP_CLIENT_SOUND_EVENTS"), "client_sound_events is a read-only ring read");
        check(readOnlyOps.contains("SYNC_OP_CLIENT_EXPLOSIONS"), "client_explosions is a read-only ring read");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_CLIENT_EXPLOSIONS), "client_explosions routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_CLIENT_EXPLOSIONS), "client_explosions not common");
        check(readOnlyOps.contains("SYNC_OP_ANIMATED_BLOCKS"), "animated_blocks is a read-only buffer read");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_ANIMATED_BLOCKS), "animated_blocks routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_ANIMATED_BLOCKS), "animated_blocks not common");
        check(mutatingOps.contains("SYNC_OP_UI_MAP"), "ui_map must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_UI_MAP), "ui_map routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_UI_MAP), "ui_map not common");
        check(readOnlyOps.contains("SYNC_OP_PLAYER_OPEN_MENU"), "player_open_menu must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_EYE_HEIGHT"), "entity_eye_height must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_OWNER"), "entity_owner must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_OWNER_UUID"), "entity_owner_uuid must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_ALLIED"), "entity_allied must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_CAN_TAKE_EFFECT"), "entity_can_take_effect must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_PLACEMENT"), "entity_placement must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ARROW_COLOR"), "arrow_color must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_MAX_HEALTH"), "entity_max_health must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_RIDING_POSITION"), "entity_riding_position must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_PARTS"), "entity_parts must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_LEASH_HOLDER"), "entity_leash_holder must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_LOCAL_PLAYER_ENTITY"), "local_player_entity must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_FUSE"), "entity_fuse must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_FROZEN_TICKS"), "entity_frozen_ticks must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_FIRE_TICKS"), "entity_fire_ticks must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_EXPLOSION_TARGET_REMOVED"), "explosion_target_removed must stay read-only");
        check(mutatingOps.contains("SYNC_OP_ENTITY_SET_FROZEN_TICKS"), "entity_set_frozen_ticks must be mutating");
        check(readOnlyOps.contains("SYNC_OP_CHAT_MESSAGE_TEXT"), "chat_message_text must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_STRUCTURES_AT"), "structures_at must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_STRUCTURE_FIND"), "structure_find must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_STRUCTURE_FIND_POLL"), "structure_find_poll must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_RESERVED_GENERATION_CELLS"), "reserved_generation_cells must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_SAMPLE_GEN_COLUMNS_BUDGETED"), "sample_gen_columns_budgeted must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_WORLD_SPAWN"), "world_spawn must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_DIM_WORLDGEN_INFO"), "dim_worldgen_info must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_DIM_WORLDGEN_JSON"), "dim_worldgen_json must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_FEATURE_GET_BLOCKS"), "feature_get_blocks must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_BLOCK_OUTLINE_BOXES"), "block_outline_boxes must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_PLAYER_RESPAWN"), "player_respawn must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_VILLAGER_INFO"), "villager_info must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_VILLAGER_RESTOCK"), "villager_restock must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_EFFECTS_EX"), "entity_effects_ex must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_DROP_TIMER"), "entity_drop_timer must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_BLOCK_STATE"), "entity_block_state must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ZOMBIE_VILLAGER_CONVERTING"), "zombie_villager_converting must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS"), "zombie_villager_conversion_ticks must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_POSE_INFO"), "entity_pose_info must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_COPPER_GOLEM_WEATHER_STATE"), "copper_golem_weather_state must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_COPPER_GOLEM_IS_WAXED"), "copper_golem_is_waxed must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_MANNEQUIN_DESCRIPTION"), "mannequin_description must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_AGE_TICKS"), "entity_age_ticks must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ENTITY_PICK_RADIUS"), "entity_pick_radius must stay read-only");
        check(readOnlyOps.contains("SYNC_OP_ATTR_BASE_VALUE"), "attr_base_value must stay read-only");
        check(WearablesCodec.isAttrSyncOp(WearablesCodec.SYNC_OP_ATTR_BASE_VALUE), "attr_base_value routed to attr sync ops");
        check(!WearablesCodec.isClientSyncOp(WearablesCodec.SYNC_OP_ATTR_BASE_VALUE), "attr_base_value not client-only");
        check(mutatingOps.contains("SYNC_OP_SLOT_TINT_SET"), "slot_tint_set must be mutating");
        check(WearablesCodec.isClientSyncOp(WearablesCodec.SYNC_OP_SLOT_TINT_SET), "slot_tint_set routed to client wearables sync ops");
        check(!WearablesCodec.isAttrSyncOp(WearablesCodec.SYNC_OP_SLOT_TINT_SET), "slot_tint_set not attr sync op");
        check(mutatingOps.contains("SYNC_OP_HELD_ITEM_TEXTURE_SET"), "held_item_texture_set must be mutating");
        check(WearablesCodec.isClientSyncOp(WearablesCodec.SYNC_OP_HELD_ITEM_TEXTURE_SET), "held_item_texture_set routed to client wearables sync ops");
        check(!WearablesCodec.isAttrSyncOp(WearablesCodec.SYNC_OP_HELD_ITEM_TEXTURE_SET), "held_item_texture_set not attr sync op");
        check(mutatingOps.contains("SYNC_OP_FIRST_PERSON_ITEM_OFFSET"), "first_person_item_offset must be mutating");
        check(WearablesCodec.isClientSyncOp(WearablesCodec.SYNC_OP_FIRST_PERSON_ITEM_OFFSET), "first_person_item_offset routed to client wearables sync ops");
        check(!WearablesCodec.isAttrSyncOp(WearablesCodec.SYNC_OP_FIRST_PERSON_ITEM_OFFSET), "first_person_item_offset not attr sync op");
        check(mutatingOps.contains("SYNC_OP_FIRST_PERSON_ARM_OFFSET"), "first_person_arm_offset must be mutating");
        check(WearablesCodec.isClientSyncOp(WearablesCodec.SYNC_OP_FIRST_PERSON_ARM_OFFSET), "first_person_arm_offset routed to client wearables sync ops");
        check(!WearablesCodec.isAttrSyncOp(WearablesCodec.SYNC_OP_FIRST_PERSON_ARM_OFFSET), "first_person_arm_offset not attr sync op");
        check(mutatingOps.contains("SYNC_OP_ATTACHMENTS_UPDATE_TRANSFORMS"), "attachments_update_transforms must be mutating");
        check(WearablesCodec.isClientSyncOp(WearablesCodec.SYNC_OP_ATTACHMENTS_UPDATE_TRANSFORMS), "attachments_update_transforms routed to client wearables sync ops");
        check(!WearablesCodec.isAttrSyncOp(WearablesCodec.SYNC_OP_ATTACHMENTS_UPDATE_TRANSFORMS), "attachments_update_transforms not attr sync op");
        check(mutatingOps.contains("SYNC_OP_WEARABLE_MESH_SYNC"), "wearable_mesh_sync must be mutating");
        check(WearablesCodec.isClientSyncOp(WearablesCodec.SYNC_OP_WEARABLE_MESH_SYNC), "wearable_mesh_sync routed to client wearables sync ops");
        check(!WearablesCodec.isAttrSyncOp(WearablesCodec.SYNC_OP_WEARABLE_MESH_SYNC), "wearable_mesh_sync not attr sync op");
        check(mutatingOps.contains("SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES"), "set_entity_hidden_overrides must be mutating");
        check(ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_ENTITY_AGE_TICKS), "entity_age_ticks routed to common ClientVfx");
        check(!ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_ENTITY_AGE_TICKS), "entity_age_ticks not client-only");
        check(ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_ENTITY_PICK_RADIUS), "entity_pick_radius routed to common ClientVfx");
        check(!ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_ENTITY_PICK_RADIUS), "entity_pick_radius not client-only");
        check(readOnlyOps.contains("SYNC_OP_HEIGHTMAP_Y_BATCH"), "heightmap_y_batch must stay read-only");
        check(ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_HEIGHTMAP_Y_BATCH), "heightmap_y_batch routed to common ClientVfx");
        check(!ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_HEIGHTMAP_Y_BATCH), "heightmap_y_batch not client-only");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES), "set_entity_hidden_overrides routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES), "set_entity_hidden_overrides not common");
        check(mutatingOps.contains("SYNC_OP_SET_BLOCKS_HIDDEN"), "set_blocks_hidden must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_SET_BLOCKS_HIDDEN), "set_blocks_hidden routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_SET_BLOCKS_HIDDEN), "set_blocks_hidden not common");
        check(mutatingOps.contains("SYNC_OP_RETARGET_BREAKING_OVERLAY"), "retarget_breaking_overlay must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_RETARGET_BREAKING_OVERLAY), "retarget_breaking_overlay routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_RETARGET_BREAKING_OVERLAY), "retarget_breaking_overlay not common");
        check(mutatingOps.contains("SYNC_OP_SET_BLOCK_QUADS"), "set_block_quads must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_SET_BLOCK_QUADS), "set_block_quads routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_SET_BLOCK_QUADS), "set_block_quads not common");
        check(mutatingOps.contains("SYNC_OP_SET_ENTITY_INVISIBLE_OVERRIDES"), "set_entity_invisible_overrides must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_SET_ENTITY_INVISIBLE_OVERRIDES), "set_entity_invisible_overrides routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_SET_ENTITY_INVISIBLE_OVERRIDES), "set_entity_invisible_overrides not common");
        check(mutatingOps.contains("SYNC_OP_ENTITY_USE_ITEM_SHOW"), "entity_use_item_show must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_ENTITY_USE_ITEM_SHOW), "entity_use_item_show routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_ENTITY_USE_ITEM_SHOW), "entity_use_item_show not common");
        check(mutatingOps.contains("SYNC_OP_ENTITY_NAME_TAG_SET_HIDDEN"), "entity_name_tag_set_hidden must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_ENTITY_NAME_TAG_SET_HIDDEN), "entity_name_tag_set_hidden routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_ENTITY_NAME_TAG_SET_HIDDEN), "entity_name_tag_set_hidden not common");
        check(mutatingOps.contains("SYNC_OP_ENTITY_NAME_TAG_SET_SUFFIX"), "entity_name_tag_set_suffix must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_ENTITY_NAME_TAG_SET_SUFFIX), "entity_name_tag_set_suffix routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_ENTITY_NAME_TAG_SET_SUFFIX), "entity_name_tag_set_suffix not common");
        check(mutatingOps.contains("SYNC_OP_ENTITY_TEXTURE_SET"), "entity_texture_set must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_ENTITY_TEXTURE_SET), "entity_texture_set routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_ENTITY_TEXTURE_SET), "entity_texture_set not common");
        check(mutatingOps.contains("SYNC_OP_ENTITY_LAYERS_SET"), "entity_layers_set must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_ENTITY_LAYERS_SET), "entity_layers_set routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_ENTITY_LAYERS_SET), "entity_layers_set not common");
        check(mutatingOps.contains("SYNC_OP_SET_HURT_TILT"), "set_hurt_tilt must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_SET_HURT_TILT), "set_hurt_tilt routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_SET_HURT_TILT), "set_hurt_tilt not common");
        check(mutatingOps.contains("SYNC_OP_SET_FIRE_OVERLAY"), "set_fire_overlay must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_SET_FIRE_OVERLAY), "set_fire_overlay routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_SET_FIRE_OVERLAY), "set_fire_overlay not common");
        check(mutatingOps.contains("SYNC_OP_SET_VOID_DARKNESS_SUPPRESS"), "set_void_darkness_suppress must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_SET_VOID_DARKNESS_SUPPRESS), "set_void_darkness_suppress routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_SET_VOID_DARKNESS_SUPPRESS), "set_void_darkness_suppress not common");
        check(mutatingOps.contains("SYNC_OP_SET_VIEW_BOBBING"), "set_view_bobbing must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_SET_VIEW_BOBBING), "set_view_bobbing routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_SET_VIEW_BOBBING), "set_view_bobbing not common");
        check(mutatingOps.contains("SYNC_OP_SET_OWN_NAME_TAG"), "set_own_name_tag must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_SET_OWN_NAME_TAG), "set_own_name_tag routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_SET_OWN_NAME_TAG), "set_own_name_tag not common");
        check(mutatingOps.contains("SYNC_OP_SET_NAME_TAG_STYLE"), "set_name_tag_style must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_SET_NAME_TAG_STYLE), "set_name_tag_style routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_SET_NAME_TAG_STYLE), "set_name_tag_style not common");
        check(mutatingOps.contains("SYNC_OP_SET_LIGHTMAP_NIGHT_VISION"), "set_lightmap_night_vision must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_SET_LIGHTMAP_NIGHT_VISION), "set_lightmap_night_vision routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_SET_LIGHTMAP_NIGHT_VISION), "set_lightmap_night_vision not common");
        check(mutatingOps.contains("SYNC_OP_ENTITY_PREVIEW_INTERN"), "entity_preview_intern must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_ENTITY_PREVIEW_INTERN), "entity_preview_intern routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_ENTITY_PREVIEW_INTERN), "entity_preview_intern not common");
        check(mutatingOps.contains("SYNC_OP_WORLD_ENTITY_DRAW_EX"), "world_entity_draw_ex must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_WORLD_ENTITY_DRAW_EX), "world_entity_draw_ex routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_WORLD_ENTITY_DRAW_EX), "world_entity_draw_ex not common");
        check(mutatingOps.contains("SYNC_OP_ENTITY_HITBOXES"), "entity_hitboxes must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_ENTITY_HITBOXES), "entity_hitboxes routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_ENTITY_HITBOXES), "entity_hitboxes not common");
        check(mutatingOps.contains("SYNC_OP_TOOLTIP_SET_OFFSET"), "tooltip_set_offset must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_TOOLTIP_SET_OFFSET), "tooltip_set_offset routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_TOOLTIP_SET_OFFSET), "tooltip_set_offset not common");
        check(mutatingOps.contains("SYNC_OP_TOOLTIP_SET_MAX_WIDTH"), "tooltip_set_max_width must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_TOOLTIP_SET_MAX_WIDTH), "tooltip_set_max_width routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_TOOLTIP_SET_MAX_WIDTH), "tooltip_set_max_width not common");
        check(mutatingOps.contains("SYNC_OP_TOOLTIP_SET_POSITION"), "tooltip_set_position must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_TOOLTIP_SET_POSITION), "tooltip_set_position routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_TOOLTIP_SET_POSITION), "tooltip_set_position not common");
        check(mutatingOps.contains("SYNC_OP_TOOLTIP_SET_COLORS"), "tooltip_set_colors must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_TOOLTIP_SET_COLORS), "tooltip_set_colors routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_TOOLTIP_SET_COLORS), "tooltip_set_colors not common");
        check(mutatingOps.contains("SYNC_OP_SET_SCREEN_BACKDROP"), "set_screen_backdrop must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_SET_SCREEN_BACKDROP), "set_screen_backdrop routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_SET_SCREEN_BACKDROP), "set_screen_backdrop not common");
        check(mutatingOps.contains("SYNC_OP_SET_HOTBAR_SELECTION_OFFSET"), "set_hotbar_selection_offset must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_SET_HOTBAR_SELECTION_OFFSET), "set_hotbar_selection_offset routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_SET_HOTBAR_SELECTION_OFFSET), "set_hotbar_selection_offset not common");
        check(mutatingOps.contains("SYNC_OP_WATCH_ANIMATED_BLOCKS"), "watch_animated_blocks must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_WATCH_ANIMATED_BLOCKS), "watch_animated_blocks routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_WATCH_ANIMATED_BLOCKS), "watch_animated_blocks not common");
        check(mutatingOps.contains("SYNC_OP_BLOCK_SCENE_DRAW_POSED"), "block_scene_draw_posed must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_BLOCK_SCENE_DRAW_POSED), "block_scene_draw_posed routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_BLOCK_SCENE_DRAW_POSED), "block_scene_draw_posed not common");
        check(mutatingOps.contains("SYNC_OP_BLOCK_SCENE_HOME"), "block_scene_home must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_BLOCK_SCENE_HOME), "block_scene_home routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_BLOCK_SCENE_HOME), "block_scene_home not common");
        check(mutatingOps.contains("SYNC_OP_BLOCK_SCENE_BLOCK_ENTITY"), "block_scene_block_entity must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_BLOCK_SCENE_BLOCK_ENTITY), "block_scene_block_entity routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_BLOCK_SCENE_BLOCK_ENTITY), "block_scene_block_entity not common");
        check(mutatingOps.contains("SYNC_OP_POSED_SPACE_RENDER_POSE"), "posed_space_render_pose must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_POSED_SPACE_RENDER_POSE), "posed_space_render_pose routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_POSED_SPACE_RENDER_POSE), "posed_space_render_pose not common");
        check(mutatingOps.contains("SYNC_OP_BLOCK_SCENE_BLOCK_EVENT"), "block_scene_block_event must be mutating");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_BLOCK_SCENE_BLOCK_EVENT), "block_scene_block_event routed to client ClientVfx");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_BLOCK_SCENE_BLOCK_EVENT), "block_scene_block_event not common");
        check(!typedCalls.isEmpty(), "expected typed rt_host_sync_call_{read,mut} call sites");
        for (TypedSyncCall tc : typedCalls) {
            if ("read".equals(tc.kind())) {
                check(readOnlyOps.contains(tc.opName()),
                    tc.file() + " passes non-read-only opcode " + tc.opName() + " to rt_host_sync_call_read");
            } else {
                check(mutatingOps.contains(tc.opName()),
                    tc.file() + " passes non-mutating opcode " + tc.opName() + " to rt_host_sync_call_mut");
            }
        }

        System.out.println("[SyncOpRegistryTest] PASS (" + checks + " checks, "
            + javaByVal.size() + " sync ops matched Java<->Blood, "
            + readOnlyOps.size() + " read-only / " + mutatingOps.size() + " mutating)");
    }
}
