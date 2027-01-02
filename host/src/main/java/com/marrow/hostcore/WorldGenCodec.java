package com.marrow.hostcore;

/**
 * Shared binary codec constants and {@link HostCoreRuntime#CFG_HOST_SYNC_CALL} opcodes
 * for staged chunk decoration, batched {@code LevelChunkSection} writes, unloaded-chunk
 * column sampling, structure reference queries, least-privilege spawner entity writes,
 * and world-spawn overrides.
 */
public final class WorldGenCodec {
    private WorldGenCodec() {}

    /** Inclusive start of {@link WorldGenCodec}'s reserved {@code CFG_HOST_SYNC_CALL} range (see {@link HostCallCodec}). */
    public static final int WORLDGEN_SYNC_OP_BASE = 700;
    /** Inclusive end of {@link WorldGenCodec}'s reserved {@code CFG_HOST_SYNC_CALL} range (see {@link HostCallCodec}). */
    public static final int WORLDGEN_SYNC_OP_END = 799;

    /** Batched {@code LevelChunkSection} write during {@code HOOK_CHUNK_GEN} / {@code HOOK_CHUNK_DECORATE}. */
    public static final int SYNC_OP_WRITE_CHUNK_SECTION = 700;
    /** Batched unloaded-chunk terrain height and noise-biome sampling (read-only). */
    public static final int SYNC_OP_SAMPLE_GEN_COLUMNS = 701;
    /** {@code ChunkAccess.getAllReferences} structure ID hash query (read-only). */
    public static final int SYNC_OP_CHUNK_STRUCTURE_REFS = 702;
    /** Set global world spawn or override the active {@code .WorldSpawn} dispatch. */
    public static final int SYNC_OP_SET_WORLD_SPAWN = 703;
    /** Read a block box from the active {@code HOOK_CHUNK_DECORATE} {@code WorldGenRegion} (read-only). */
    public static final int SYNC_OP_READ_STAGED_BLOCKS = 704;
    /** Assign a {@code RandomizableContainer} loot table during {@code HOOK_CHUNK_DECORATE}. */
    public static final int SYNC_OP_STAGED_SET_LOOT_TABLE = 705;
    /** Assign a {@code SpawnerBlockEntity} entity type during {@code HOOK_CHUNK_DECORATE}. */
    public static final int SYNC_OP_SET_SPAWNER_ENTITY = 706;
    /** Set the per-block biome at {@code (dim, x, y, z)} on a loaded or promoting chunk (mutating, server-only). */
    public static final int SYNC_OP_SET_BIOME = 707;
    /** Set one plain-text line on a placed {@code SignBlockEntity} (mutating, server-only). */
    public static final int SYNC_OP_SET_SIGN_TEXT = 708;
    /** Non-blocking query for loaded structure starts whose box (or piece) contains {@code (dim, x, y, z)} (read-only, server-only). */
    public static final int SYNC_OP_STRUCTURES_AT = 709;
    /** Read the server's effective world spawn ({@code MinecraftServer.getRespawnData()}) without loading chunks (read-only, server-only). */
    public static final int SYNC_OP_WORLD_SPAWN = 710;
    /** Set or remove one mod slot's {@code WorldWrite.set_structure_spacing} rule (mutating, server-only / {@code on_init}-safe). */
    public static final int SYNC_OP_SET_STRUCTURE_SPACING = 711;
    /** Set or clear one mod slot's {@code WorldWrite.set_structure_enabled} rule (mutating, server-only / {@code on_init}-safe). */
    public static final int SYNC_OP_SET_STRUCTURE_ENABLED = 712;
    /** Set or remove one mod slot's {@code WorldWrite.set_structure_salt} rule (mutating, server-only / {@code on_init}-safe). */
    public static final int SYNC_OP_SET_STRUCTURE_SALT = 713;
    /** Batched {@code 4x4x4} quart-biome write during {@code HOOK_CHUNK_NOISE}/{@code SURFACE}/{@code CARVE}/{@code DECORATE}/{@code GEN} (mutating, server-only). */
    public static final int SYNC_OP_WRITE_CHUNK_BIOMES = 714;
    /** Read-only dimension worldgen summary ({@code seed}, {@code min_y}, {@code height}, {@code sea_level}, {@code default_fluid_state}, flags, settings key hash; server-only). */
    public static final int SYNC_OP_DIM_WORLDGEN_INFO = 715;
    /** Read-only bounded/chunked UTF-8 JSON export of a dimension's {@code NoiseGeneratorSettings}, {@code BiomeSource}, or {@code MaterialRule} (server-only). */
    public static final int SYNC_OP_DIM_WORLDGEN_JSON = 716;
    /** Read-only block-state box read from the active {@code .FeaturePlace} level (28 B -> 4 B per cell, max {@link #FEATURE_GET_BLOCKS_MAX_CELLS}). */
    public static final int SYNC_OP_FEATURE_GET_BLOCKS = 717;
    /** Set or clear one mod slot's {@code WorldWrite.set_structure_entry_enabled} disable rule (mutating, server-only / {@code on_init}-safe). */
    public static final int SYNC_OP_SET_STRUCTURE_ENTRY_ENABLED = 718;
    /** Both-side, side-local, read-only block outline-shape boxes ({@code WorldRead.block_outline_boxes}). */
    public static final int SYNC_OP_BLOCK_OUTLINE_BOXES = 719;
    /** Server-only, read-only, budgeted async nearest-structure search start ({@code WorldRead.structure_find}). */
    public static final int SYNC_OP_STRUCTURE_FIND = 720;
    /** Server-only, read-only, mod-scoped poll for {@link #SYNC_OP_STRUCTURE_FIND} ({@code WorldRead.structure_find_poll}). */
    public static final int SYNC_OP_STRUCTURE_FIND_POLL = 721;
    /** Replace or clear one mod slot's per-dimension half-open XZ structure-start exclusion list (mutating, server-only / {@code on_init}-safe). */
    public static final int SYNC_OP_SET_STRUCTURE_EXCLUSIONS = 722;
    /** Maximum exclusion rectangles one mod slot may register for one dimension. */
    public static final int STRUCTURE_EXCLUSIONS_MAX_PER_SLOT_DIM = 256;
    /** Maximum total active exclusion rectangles across all mod slots and dimensions. */
    public static final int STRUCTURE_EXCLUSIONS_MAX_TOTAL = 4096;
    /** Maximum absolute XZ block coordinate accepted in a structure exclusion ({@code Level.MAX_LEVEL_SIZE}). */
    public static final int STRUCTURE_EXCLUSION_COORD_LIMIT = 30_000_000;
    /** Encoded byte length of one structure exclusion ({@code x0, z0, x1, z1: i32, structure_hash: u64}). */
    public static final int STRUCTURE_EXCLUSION_ENTRY_BYTES = 24;
    /** SDK vtable request header byte size for {@code OP_WW_SET_STRUCTURE_EXCLUSIONS} ({@code dim:i32, count:u32}). */
    public static final int STRUCTURE_EXCLUSIONS_SDK_HDR_BYTES = 8;
    /** Host-call request header byte size for {@link #SYNC_OP_SET_STRUCTURE_EXCLUSIONS} ({@code slot:u32, dim:i32, count:u32, flags:u32}). */
    public static final int STRUCTURE_EXCLUSIONS_HC_HDR_BYTES = 16;
    /** Maximum host-call request byte size for {@link #SYNC_OP_SET_STRUCTURE_EXCLUSIONS}. */
    public static final int STRUCTURE_EXCLUSIONS_MAX_HC_REQ_BYTES =
        STRUCTURE_EXCLUSIONS_HC_HDR_BYTES + STRUCTURE_EXCLUSIONS_MAX_PER_SLOT_DIM * STRUCTURE_EXCLUSION_ENTRY_BYTES;
    /** Internal teardown flag (pack swap) permitting {@code count == 0} clear after {@code createStructures} began. */
    public static final int STRUCTURE_EXCLUSIONS_FLAG_FORCE_CLEAR = 1;
    /** Response byte size for {@link #SYNC_OP_SET_STRUCTURE_EXCLUSIONS} ({@code ok:u8}). */
    public static final int STRUCTURE_EXCLUSIONS_RESP_BYTES = 1;
    /** Reserve a 64-word YZX cell mask in the active pre-decoration center chunk section (mutating, server-only). */
    public static final int SYNC_OP_RESERVE_GENERATION_CELLS = 723;
    /** Read the union 64-word YZX reserved-cell mask for an allowed generation chunk section (read-only, server-only). */
    public static final int SYNC_OP_RESERVED_GENERATION_CELLS = 724;
    /** Atomically write up to 256 uniform/paletted 16x16x16 block sections of one chunk (mutating, server-only). */
    public static final int SYNC_OP_WRITE_CHUNK_SECTIONS_BATCH = 725;
    /** Atomically write 1..=256 uniform/paletted 4x4x4 quart-biome sections of one chunk (mutating, server-only). */
    public static final int SYNC_OP_WRITE_CHUNK_BIOMES_BATCH = 726;
    /** Best-effort time-budgeted unloaded-chunk column sampling (read-only, server-only). */
    public static final int SYNC_OP_SAMPLE_GEN_COLUMNS_BUDGETED = 727;
    /** Number of {@code u64} words per 16x16x16 section reservation mask ({@code 4,096} bits, YZX order). */
    public static final int GEN_CELL_MASK_WORDS = 64;
    /** Byte length of one 64-word reservation mask. */
    public static final int GEN_CELL_MASK_BYTES = GEN_CELL_MASK_WORDS * 8;
    /** SDK vtable request byte size for {@code OP_WW_RESERVE_GENERATION_CELLS} ({@code dim,cx,cz,sec_y:i32} + 512 B). */
    public static final int GEN_CELL_RESERVE_SDK_REQ_BYTES = 16 + GEN_CELL_MASK_BYTES;
    /** Host-call request byte size for {@link #SYNC_OP_RESERVE_GENERATION_CELLS} ({@code slot:u32} + 528 B). */
    public static final int GEN_CELL_RESERVE_HC_REQ_BYTES = 20 + GEN_CELL_MASK_BYTES;
    /** Request byte size for {@link #SYNC_OP_RESERVED_GENERATION_CELLS} ({@code dim,cx,cz,sec_y:i32}). */
    public static final int GEN_CELL_READ_REQ_BYTES = 16;
    /** Response byte size for {@link #SYNC_OP_RESERVED_GENERATION_CELLS} ({@code ok:u8} + 512 B). */
    public static final int GEN_CELL_READ_RESP_BYTES = 1 + GEN_CELL_MASK_BYTES;
    /** Safety cap on concurrently tracked chunks holding generation-cell reservations. */
    public static final int GEN_CELL_MAX_TRACKED_CHUNKS = 4096;
    /** Safety cap on concurrently tracked sections holding generation-cell reservations. */
    public static final int GEN_CELL_MAX_TRACKED_SECTIONS = 16384;
    /** Maximum {@code radius_chunks} accepted by {@link #SYNC_OP_STRUCTURE_FIND} (matches vanilla {@code /locate structure}). */
    public static final int STRUCTURE_FIND_MAX_RADIUS_CHUNKS = 100;
    /** SDK vtable request byte size for {@code OP_WR_STRUCTURE_FIND}. */
    public static final int STRUCTURE_FIND_SDK_REQ_BYTES = 28;
    /** Host-call request byte size for {@link #SYNC_OP_STRUCTURE_FIND} ({@code slot:u32} + 28 B SDK payload). */
    public static final int STRUCTURE_FIND_HC_REQ_BYTES = 32;
    /** Response byte size for {@link #SYNC_OP_STRUCTURE_FIND} ({@code req_id:u32}). */
    public static final int STRUCTURE_FIND_RESP_BYTES = 4;
    /** SDK vtable request byte size for {@code OP_WR_STRUCTURE_FIND_POLL}. */
    public static final int STRUCTURE_FIND_POLL_SDK_REQ_BYTES = 4;
    /** Host-call request byte size for {@link #SYNC_OP_STRUCTURE_FIND_POLL} ({@code slot:u32, req_id:u32}). */
    public static final int STRUCTURE_FIND_POLL_HC_REQ_BYTES = 8;
    /** Response byte size for {@link #SYNC_OP_STRUCTURE_FIND_POLL} ({@code status:u8, pad:u8[3], x,y,z:i32, structure_hash:u64}). */
    public static final int STRUCTURE_FIND_POLL_RESP_BYTES = 24;
    /** {@link #SYNC_OP_STRUCTURE_FIND_POLL} status: unknown, consumed, or owned by another mod. */
    public static final int STRUCTURE_FIND_NONE = 0;
    /** {@link #SYNC_OP_STRUCTURE_FIND_POLL} status: search still in progress. */
    public static final int STRUCTURE_FIND_PENDING = 1;
    /** {@link #SYNC_OP_STRUCTURE_FIND_POLL} status: nearest matching structure found. */
    public static final int STRUCTURE_FIND_FOUND = 2;
    /** {@link #SYNC_OP_STRUCTURE_FIND_POLL} status: search completed with no match. */
    public static final int STRUCTURE_FIND_NOT_FOUND = 3;
    /** Host-call request byte size for {@link #SYNC_OP_BLOCK_OUTLINE_BOXES} ({@code dim, x, y, z: i32, max_boxes: u32, side: u8, pad: u8[3]}). */
    public static final int BLOCK_OUTLINE_BOXES_HC_REQ_BYTES = 24;
    /** Maximum outline boxes written by one {@link #SYNC_OP_BLOCK_OUTLINE_BOXES} call ({@code 256 * 24 = 6 KiB}). */
    public static final int BLOCK_OUTLINE_MAX_BOXES = 256;
    /** Exact request byte length for {@link #SYNC_OP_FEATURE_GET_BLOCKS} ({@code dim, x, y, z, size_x, size_y, size_z}). */
    public static final int FEATURE_GET_BLOCKS_REQ_BYTES = 28;
    /** Maximum cells accepted by one {@link #SYNC_OP_FEATURE_GET_BLOCKS} host call ({@code 16 KiB} reply). */
    public static final int FEATURE_GET_BLOCKS_MAX_CELLS = 4096;
    /** SDK vtable request byte size for {@code OP_WW_SET_STRUCTURE_ENABLED} ({@code set_hash:u64, enabled:u8}). */
    public static final int STRUCTURE_ENABLED_SDK_REQ_BYTES = 9;
    /** Host-call request byte size for {@link #SYNC_OP_SET_STRUCTURE_ENABLED} ({@code slot:u32, set_hash:u64, enabled:u8}). */
    public static final int STRUCTURE_ENABLED_HC_REQ_BYTES = 13;
    /** SDK vtable request byte size for {@code OP_WW_SET_STRUCTURE_SALT} ({@code set_hash:u64, salt:i32}). */
    public static final int STRUCTURE_SALT_SDK_REQ_BYTES = 12;
    /** Host-call request byte size for {@link #SYNC_OP_SET_STRUCTURE_SALT} ({@code slot:u32, set_hash:u64, salt:i32}). */
    public static final int STRUCTURE_SALT_HC_REQ_BYTES = 16;

    /** SDK vtable request byte size for {@code OP_WW_SET_STRUCTURE_SPACING} ({@code set_hash:u64, factor:f32}). */
    public static final int STRUCTURE_SPACING_SDK_REQ_BYTES = 12;
    /** Host-call request byte size for {@link #SYNC_OP_SET_STRUCTURE_SPACING} ({@code slot:u32, set_hash:u64, factor:f32}). */
    public static final int STRUCTURE_SPACING_HC_REQ_BYTES = 16;
    /** Response byte size for {@link #SYNC_OP_SET_STRUCTURE_SPACING} ({@code ok:u8}). */
    public static final int STRUCTURE_SPACING_RESP_BYTES = 1;
    /** Maximum allowed positive scale factor for {@code WorldWrite.set_structure_spacing}. */
    public static final float STRUCTURE_SPACING_MAX_FACTOR = 4096.0f;
    /** Maximum active structure-spacing rules owned by one mod slot. */
    public static final int STRUCTURE_SPACING_MAX_PER_SLOT = 256;
    /** Maximum total active structure-spacing rules across all mod slots. */
    public static final int STRUCTURE_SPACING_MAX_TOTAL = 1024;

    /** Returns {@code true} when {@code factor} is finite and {@code <= STRUCTURE_SPACING_MAX_FACTOR}. */
    public static boolean isValidStructureSpacingFactor(float factor) {
        return Float.isFinite(factor) && factor <= STRUCTURE_SPACING_MAX_FACTOR;
    }

    /** Returns {@code true} when {@code op} belongs to {@link WorldGenCodec}. */
    public static boolean isWorldGenSyncOp(int op) {
        return op >= WORLDGEN_SYNC_OP_BASE && op <= WORLDGEN_SYNC_OP_END;
    }

    // --- Chunk-generation stage ordinals (EventContext.flags & 0xFF) ---
    public static final int CHUNK_STAGE_FULL = 0;
    public static final int CHUNK_STAGE_RAW_GEN = 1;
    public static final int CHUNK_STAGE_TOP_LAYER = 2;
    public static final int CHUNK_STAGE_NOISE = 3;
    public static final int CHUNK_STAGE_SURFACE = 4;
    public static final int CHUNK_STAGE_CARVE = 5;
    public static final int CHUNK_STAGE_NOISE_BIOMES = 6;

    // --- write_chunk_biomes ---
    public static final int CHUNK_BIOME_QUART_VOL = 64;
    public static final int CHUNK_BIOME_UNCHANGED = 0xFF;
    public static final int CHUNK_BIOME_MAX_PALETTE = 64;
    public static final int WRITE_CHUNK_BIOMES_HDR_BYTES = 20;
    public static final int WRITE_CHUNK_BIOMES_MAX_REQ_BYTES =
        WRITE_CHUNK_BIOMES_HDR_BYTES + CHUNK_BIOME_MAX_PALETTE * 8 + CHUNK_BIOME_QUART_VOL;

    // --- write_chunk_biomes_batch ---
    /** Per-record wire flag marking a compact 16-byte uniform biome section ({@code palette_len == 1}, no index bytes). */
    public static final int BIOME_REC_FLAG_UNIFORM = 1;
    /** Prefix byte length ({@code dim, cx, cz: i32}). */
    public static final int WRITE_CHUNK_BIOMES_BATCH_PREFIX_BYTES = 12;
    /** Payload header byte length ({@code section_count: u16, reserved: u16}). */
    public static final int CHUNK_BIOME_BATCH_PAYLOAD_HDR_BYTES = 4;
    /** Full wire request header byte length ({@code 12} B prefix + {@code 4} B payload header). */
    public static final int WRITE_CHUNK_BIOMES_BATCH_REQ_HDR_BYTES = 16;
    /** Per-section record header byte length ({@code sec_y: i32, palette_len: u8, flags: u8, reserved: u16}). */
    public static final int CHUNK_BIOME_BATCH_REC_HDR_BYTES = 8;
    /** Total byte length of one uniform per-section biome record ({@code 8} B header + {@code 8} B {@code biome_hash}). */
    public static final int CHUNK_BIOME_BATCH_UNIFORM_REC_BYTES = 16;
    /** Maximum sections accepted in one {@link #SYNC_OP_WRITE_CHUNK_BIOMES_BATCH} call (covers 254-section worlds). */
    public static final int CHUNK_BIOME_BATCH_MAX_SECTIONS = 256;
    /** Maximum full wire request byte length ({@code 16 + 256 * (8 + 64 * 8 + 64) = 149,520} B). */
    public static final int CHUNK_BIOME_BATCH_MAX_REQ_BYTES =
        WRITE_CHUNK_BIOMES_BATCH_REQ_HDR_BYTES
            + CHUNK_BIOME_BATCH_MAX_SECTIONS
                * (CHUNK_BIOME_BATCH_REC_HDR_BYTES + CHUNK_BIOME_MAX_PALETTE * 8 + CHUNK_BIOME_QUART_VOL);
    /** Maximum {@code payload} byte length ({@code CHUNK_BIOME_BATCH_MAX_REQ_BYTES - 12} B prefix). */
    public static final int CHUNK_BIOME_BATCH_MAX_PAYLOAD_BYTES =
        CHUNK_BIOME_BATCH_MAX_REQ_BYTES - WRITE_CHUNK_BIOMES_BATCH_PREFIX_BYTES;

    /**
     * Validates a full {@link #SYNC_OP_WRITE_CHUNK_BIOMES_BATCH} wire request (header, reserved
     * fields, exact byte length with zero trailing garbage, unique {@code sec_y}, non-zero biome
     * ID hashes, and all quart palette indices). Matches Blood {@code validate_chunk_biome_batch_payload}.
     *
     * @return decoded {@code section_count} ({@code 1..=256}) when valid, or {@code -1} when malformed.
     */
    public static int validateChunkBiomesBatchRequest(byte[] in, int inLen) {
        if (in == null || inLen < WRITE_CHUNK_BIOMES_BATCH_REQ_HDR_BYTES
            || inLen > CHUNK_BIOME_BATCH_MAX_REQ_BYTES || in.length < inLen) {
            return -1;
        }
        int count = (in[12] & 0xFF) | ((in[13] & 0xFF) << 8);
        int reserved = (in[14] & 0xFF) | ((in[15] & 0xFF) << 8);
        if (reserved != 0 || count < 1 || count > CHUNK_BIOME_BATCH_MAX_SECTIONS) {
            return -1;
        }
        int[] seenY = count > 1 ? new int[count] : null;
        int off = WRITE_CHUNK_BIOMES_BATCH_REQ_HDR_BYTES;
        for (int s = 0; s < count; s++) {
            if (inLen - off < CHUNK_BIOME_BATCH_REC_HDR_BYTES) return -1;
            int secY = PlayerOpsCodec.le32(in, off);
            if (seenY != null) {
                for (int j = 0; j < s; j++) {
                    if (seenY[j] == secY) return -1;
                }
                seenY[s] = secY;
            }
            int palLen = in[off + 4] & 0xFF;
            int flags = in[off + 5] & 0xFF;
            if (palLen < 1 || palLen > CHUNK_BIOME_MAX_PALETTE
                || flags > BIOME_REC_FLAG_UNIFORM
                || (flags == BIOME_REC_FLAG_UNIFORM && palLen != 1)
                || in[off + 6] != 0 || in[off + 7] != 0) {
                return -1;
            }
            boolean uniform = flags == BIOME_REC_FLAG_UNIFORM;
            int palOff = off + CHUNK_BIOME_BATCH_REC_HDR_BYTES;
            int palBytes = palLen * 8;
            int idxBytes = uniform ? 0 : CHUNK_BIOME_QUART_VOL;
            if (inLen - palOff < palBytes + idxBytes) return -1;
            for (int p = 0; p < palLen; p++) {
                if (PlayerOpsCodec.le64(in, palOff + p * 8) == 0L) return -1;
            }
            int idxOff = palOff + palBytes;
            if (!uniform) {
                for (int q = 0; q < CHUNK_BIOME_QUART_VOL; q++) {
                    int idx = in[idxOff + q] & 0xFF;
                    if (idx != CHUNK_BIOME_UNCHANGED && idx >= palLen) return -1;
                }
            }
            off = idxOff + idxBytes;
        }
        return off == inLen ? count : -1;
    }

    // --- dimension_worldgen_info / dimension_worldgen_json ---
    public static final int DIM_WG_INFO_REQ_BYTES = 4;
    public static final int DIM_WG_INFO_RESP_BYTES = 37;
    public static final int DIM_WG_FLAG_NOISE_BASED = 1 << 0;
    public static final int DIM_WG_FLAG_AQUIFERS = 1 << 1;
    public static final int DIM_WG_FLAG_LEGACY_RANDOM = 1 << 2;
    public static final int DIM_WG_FLAG_DISABLE_MOB_GEN = 1 << 3;
    public static final int DIM_WG_FLAGS_MASK =
        DIM_WG_FLAG_NOISE_BASED | DIM_WG_FLAG_AQUIFERS | DIM_WG_FLAG_LEGACY_RANDOM | DIM_WG_FLAG_DISABLE_MOB_GEN;
    public static final int DIM_WG_JSON_NOISE_SETTINGS = 0;
    public static final int DIM_WG_JSON_BIOME_SOURCE = 1;
    public static final int DIM_WG_JSON_MATERIAL_RULE = 2;
    public static final int DIM_WG_JSON_BIOME_REGIONS = 3;
    public static final int DIM_WG_JSON_KIND_MAX = 3;
    public static final int DIM_WG_JSON_REQ_BYTES = 16;
    public static final int DIM_WG_JSON_RESP_HDR_BYTES = 8;
    public static final int DIM_WG_JSON_MAX_CHUNK_BYTES = 4088;
    public static final int DIM_WG_JSON_MAX_TOTAL_BYTES = 4 * 1024 * 1024;

    // --- write_chunk_sections ---
    public static final int CHUNK_SECTION_VOL = 4096;
    public static final int CHUNK_SECTION_UNCHANGED = 0xFFFF;
    public static final int CHUNK_SECTION_MAX_PALETTE = 4096;
    public static final int WRITE_CHUNK_SECTION_HDR_BYTES = 24;
    public static final int WRITE_CHUNK_SECTION_UNIFORM_BYTES = 28;
    public static final int WRITE_CHUNK_SECTION_INDICES_BYTES = CHUNK_SECTION_VOL * 2;
    public static final int SEC_FLAG_SYNC_POI = 1 << 0;
    public static final int SEC_FLAG_PRIME_HEIGHTMAPS_NOW = 1 << 1;
    public static final int SEC_FLAGS_MASK = SEC_FLAG_SYNC_POI | SEC_FLAG_PRIME_HEIGHTMAPS_NOW;

    // --- write_chunk_sections_batch ---
    /** Sentinel {@code u8} palette index meaning "leave unchanged" in {@link #SEC_BATCH_FLAG_INDICES_U8} records. */
    public static final int CHUNK_SECTION_UNCHANGED_U8 = 0xFF;
    /** Maximum {@code palette_len} accepted by {@link #SEC_BATCH_FLAG_INDICES_U8}. */
    public static final int CHUNK_SECTION_U8_MAX_PALETTE = 255;
    /** Byte length of the dense {@code u8} index array in {@link #SEC_BATCH_FLAG_INDICES_U8} records. */
    public static final int WRITE_CHUNK_SECTION_U8_INDICES_BYTES = CHUNK_SECTION_VOL;
    /** Per-record wire flag marking a compact 12-byte uniform section ({@code palette_len == 1}, no index bytes). */
    public static final int SEC_BATCH_FLAG_UNIFORM = 1 << 2;
    /** Per-record wire flag marking dense {@code u8} indices ({@code palette_len <= 255}, {@code 0xFF} unchanged). */
    public static final int SEC_BATCH_FLAG_INDICES_U8 = 1 << 3;
    /** Per-record wire flag marking sparse sorted {@code (local_idx: u16, pal_idx: u16)} pairs after {@code edit_count: u16}. */
    public static final int SEC_BATCH_FLAG_SPARSE = 1 << 4;
    /** Bitmask of mutually exclusive per-record encoding bits ({@code 0} selects dense {@code u16}). */
    public static final int SEC_BATCH_ENCODING_MASK =
        SEC_BATCH_FLAG_UNIFORM | SEC_BATCH_FLAG_INDICES_U8 | SEC_BATCH_FLAG_SPARSE;
    /** Bitmask of all valid per-record {@code sec_flags} bits in {@link #SYNC_OP_WRITE_CHUNK_SECTIONS_BATCH}. */
    public static final int SEC_BATCH_REC_FLAGS_MASK = SEC_FLAGS_MASK | SEC_BATCH_ENCODING_MASK;
    /** Prefix byte length ({@code dim, cx, cz: i32, chunk_flags: u32}). */
    public static final int WRITE_CHUNK_SECTIONS_BATCH_PREFIX_BYTES = 16;
    /** Payload header byte length ({@code section_count: u16, reserved: u16}). */
    public static final int CHUNK_SECTION_BATCH_PAYLOAD_HDR_BYTES = 4;
    /** Full wire request header byte length ({@code 16} B prefix + {@code 4} B payload header). */
    public static final int WRITE_CHUNK_SECTIONS_BATCH_REQ_HDR_BYTES = 20;
    /** Per-section record header byte length ({@code sec_y: i32, sec_flags: u16, palette_len: u16}). */
    public static final int CHUNK_SECTION_BATCH_REC_HDR_BYTES = 8;
    /** Total byte length of one uniform per-section record ({@code 8} B header + {@code 4} B {@code state_id}). */
    public static final int CHUNK_SECTION_BATCH_UNIFORM_REC_BYTES = 12;
    /** Maximum sections accepted in one batch (covers 254-section {@code -2032..2032} worlds). */
    public static final int CHUNK_SECTION_BATCH_MAX_SECTIONS = 256;
    /** Maximum full wire request byte length ({@code 1 MiB}, matching {@code FfmNativeBackend.SYNC_MAX_BYTES}). */
    public static final int CHUNK_SECTION_BATCH_MAX_REQ_BYTES = 1024 * 1024;
    /** Maximum {@code payload} byte length ({@code 1 MiB - 16 B} prefix). */
    public static final int CHUNK_SECTION_BATCH_MAX_PAYLOAD_BYTES =
        CHUNK_SECTION_BATCH_MAX_REQ_BYTES - WRITE_CHUNK_SECTIONS_BATCH_PREFIX_BYTES;

    /**
     * Validates a full {@link #SYNC_OP_WRITE_CHUNK_SECTIONS_BATCH} wire request (header, flags,
     * exact byte length with zero trailing garbage, unique {@code sec_y}, and all palette indices).
     *
     * @return decoded {@code section_count} ({@code 0..=256}) when valid, or {@code -1} when malformed.
     */
    public static int validateChunkSectionsBatchRequest(byte[] in, int inLen) {
        if (in == null || inLen < WRITE_CHUNK_SECTIONS_BATCH_REQ_HDR_BYTES
            || inLen > CHUNK_SECTION_BATCH_MAX_REQ_BYTES || in.length < inLen) {
            return -1;
        }
        int chunkFlags = PlayerOpsCodec.le32(in, 12);
        if ((chunkFlags & ~SEC_FLAGS_MASK) != 0) return -1;
        int count = (in[16] & 0xFF) | ((in[17] & 0xFF) << 8);
        int reserved = (in[18] & 0xFF) | ((in[19] & 0xFF) << 8);
        if (reserved != 0 || count > CHUNK_SECTION_BATCH_MAX_SECTIONS) return -1;
        int[] seenY = count > 1 ? new int[count] : null;
        int off = WRITE_CHUNK_SECTIONS_BATCH_REQ_HDR_BYTES;
        for (int s = 0; s < count; s++) {
            if (inLen - off < CHUNK_SECTION_BATCH_REC_HDR_BYTES) return -1;
            int secY = PlayerOpsCodec.le32(in, off);
            int rawFlags = (in[off + 4] & 0xFF) | ((in[off + 5] & 0xFF) << 8);
            int palLen = (in[off + 6] & 0xFF) | ((in[off + 7] & 0xFF) << 8);
            if ((rawFlags & ~SEC_BATCH_REC_FLAGS_MASK) != 0 || palLen > CHUNK_SECTION_MAX_PALETTE) {
                return -1;
            }
            int enc = rawFlags & SEC_BATCH_ENCODING_MASK;
            if (seenY != null) {
                for (int j = 0; j < s; j++) {
                    if (seenY[j] == secY) return -1;
                }
                seenY[s] = secY;
            }
            int palOff = off + CHUNK_SECTION_BATCH_REC_HDR_BYTES;
            int palBytes = palLen * 4;
            if (inLen - palOff < palBytes) return -1;
            int idxOff = palOff + palBytes;
            int idxBytes = validateChunkSectionBatchIndices(in, inLen, idxOff, enc, palLen);
            if (idxBytes < 0) return -1;
            off = idxOff + idxBytes;
        }
        return off == inLen ? count : -1;
    }

    /**
     * Validates the encoding flag, palette bound, byte length, and index entries of one
     * {@link #SYNC_OP_WRITE_CHUNK_SECTIONS_BATCH} record starting at {@code idxOff}.
     *
     * @return index payload byte length ({@code >= 0}) when valid, or {@code -1} when malformed.
     */
    public static int validateChunkSectionBatchIndices(byte[] in, int inLen, int idxOff, int enc, int palLen) {
        if (enc == SEC_BATCH_FLAG_UNIFORM) {
            return palLen == 1 ? 0 : -1;
        }
        if (enc == SEC_BATCH_FLAG_INDICES_U8) {
            if (palLen > CHUNK_SECTION_U8_MAX_PALETTE || inLen - idxOff < WRITE_CHUNK_SECTION_U8_INDICES_BYTES) {
                return -1;
            }
            for (int i = 0; i < CHUNK_SECTION_VOL; i++) {
                int idx = in[idxOff + i] & 0xFF;
                if (idx != CHUNK_SECTION_UNCHANGED_U8 && idx >= palLen) return -1;
            }
            return WRITE_CHUNK_SECTION_U8_INDICES_BYTES;
        }
        if (enc == SEC_BATCH_FLAG_SPARSE) {
            if (inLen - idxOff < 2) return -1;
            int editCount = (in[idxOff] & 0xFF) | ((in[idxOff + 1] & 0xFF) << 8);
            if (editCount > CHUNK_SECTION_VOL) return -1;
            int idxBytes = 2 + (editCount << 2);
            if (inLen - idxOff < idxBytes) return -1;
            int prev = -1;
            for (int i = 0; i < editCount; i++) {
                int at = idxOff + 2 + (i << 2);
                int localIdx = (in[at] & 0xFF) | ((in[at + 1] & 0xFF) << 8);
                int palIdx = (in[at + 2] & 0xFF) | ((in[at + 3] & 0xFF) << 8);
                if (localIdx <= prev || localIdx >= CHUNK_SECTION_VOL || palIdx >= palLen) return -1;
                prev = localIdx;
            }
            return idxBytes;
        }
        if (enc == 0) {
            if (inLen - idxOff < WRITE_CHUNK_SECTION_INDICES_BYTES) return -1;
            for (int i = 0; i < CHUNK_SECTION_VOL; i++) {
                int at = idxOff + (i << 1);
                int idx = (in[at] & 0xFF) | ((in[at + 1] & 0xFF) << 8);
                if (idx != CHUNK_SECTION_UNCHANGED && idx >= palLen) return -1;
            }
            return WRITE_CHUNK_SECTION_INDICES_BYTES;
        }
        return -1;
    }

    // --- sample_gen_columns ---
    public static final int HEIGHTMAP_WORLD_SURFACE = 0;
    public static final int HEIGHTMAP_OCEAN_FLOOR = 1;
    public static final int HEIGHTMAP_MOTION_BLOCKING = 2;
    public static final int HEIGHTMAP_MOTION_BLOCKING_NO_LEAVES = 3;
    public static final int HEIGHTMAP_WORLD_SURFACE_WG = 4;
    public static final int HEIGHTMAP_OCEAN_FLOOR_WG = 5;
    public static final int GEN_HEIGHTMAP_MAX = HEIGHTMAP_OCEAN_FLOOR_WG;

    public static final int GEN_SAMPLE_FLAG_SKIP_HEIGHT = 1 << 0;
    public static final int GEN_SAMPLE_FLAG_SKIP_BIOME = 1 << 1;
    public static final int GEN_SAMPLE_FLAG_OCCUPIED = 1 << 2;
    public static final int GEN_SAMPLE_FLAGS_MASK =
        GEN_SAMPLE_FLAG_SKIP_HEIGHT | GEN_SAMPLE_FLAG_SKIP_BIOME | GEN_SAMPLE_FLAG_OCCUPIED;
    public static final int GEN_SAMPLE_MAX_COLUMNS = 256;
    public static final int GEN_SAMPLE_REQ_HDR_BYTES = 8;
    public static final int GEN_SAMPLE_BUDGETED_REQ_HDR_BYTES = 16;
    public static final int GEN_SAMPLE_BUDGETED_RESP_HDR_BYTES = 16;
    public static final int GEN_SAMPLE_STATUS_COMPLETE = 0;
    public static final int GEN_SAMPLE_STATUS_BUDGET_EXHAUSTED = 1;
    public static final int GEN_SAMPLE_STATUS_ERROR = 2;
    public static final int GEN_COLUMN_SAMPLE_BYTES = 16;

    /** Encodes the 16-byte {@link #SYNC_OP_SAMPLE_GEN_COLUMNS_BUDGETED} response header at offset 0. */
    public static void writeGenSampleBudgetedHeader(byte[] out, int written, int status, long elapsedNs) {
        PlayerOpsCodec.putLe32(out, 0, written);
        out[4] = (byte) status;
        out[5] = 0;
        out[6] = 0;
        out[7] = 0;
        PlayerOpsCodec.putLe64(out, 8, elapsedNs);
    }

    // --- chunk_structure_refs ---
    public static final int CHUNK_STRUCTURE_REFS_MAX = 256;
    public static final int CHUNK_STRUCTURE_REFS_REQ_BYTES = 16;

    // --- structures_at ---
    /** Maximum {@code StructureAt} entries returned by one {@link #SYNC_OP_STRUCTURES_AT} call ({@code 4 + 64 * 32 = 2052 B <= 4096 B} scratch). */
    public static final int STRUCTURES_AT_MAX = 64;
    /** Fixed request length for {@link #SYNC_OP_STRUCTURES_AT} ({@code dim:i32, x:i32, y:i32, z:i32, flags:u32, max_out:u32}). */
    public static final int STRUCTURES_AT_REQ_BYTES = 24;
    /** Byte stride of one encoded {@code StructureAt} entry ({@code id_hash:u64, min_x..max_z:i32[6]}). */
    public static final int STRUCTURE_AT_BYTES = 32;
    /** {@link #SYNC_OP_STRUCTURES_AT} flag bit 0: require at least one {@code StructurePiece} box to contain {@code (x, y, z)}. */
    public static final int STRUCTURES_AT_FLAG_PIECES = 1 << 0;
    /** Bitmask of all valid {@link #SYNC_OP_STRUCTURES_AT} request flags. */
    public static final int STRUCTURES_AT_FLAGS_MASK = STRUCTURES_AT_FLAG_PIECES;

    // --- set_spawner_entity (CMD_PLAYER_OP sub-op 31 and SYNC_OP_SET_SPAWNER_ENTITY) ---
    public static final int SPAWNER_ENTITY_ID_MAX_BYTES = 256;
    public static final int SET_SPAWNER_ENTITY_CMD_HDR_BYTES = 36;

    // --- set_world_spawn, world_spawn & .WorldSpawn (MWS1) ---
    public static final int SET_WORLD_SPAWN_REQ_BYTES = 24;
    /** Exact request byte size of {@link #SYNC_OP_WORLD_SPAWN} (empty request). */
    public static final int WORLD_SPAWN_REQ_BYTES = 0;
    /** Exact response byte size of {@link #SYNC_OP_WORLD_SPAWN} when present ({@code dim:i32, x:i32, y:i32, z:i32, yaw:f32, pitch:f32}). */
    public static final int WORLD_SPAWN_RESP_BYTES = 24;
    public static final int WORLD_SPAWN_INITIAL = 1;
    public static final int WORLD_SPAWN_FIND = 2;
    public static final int WORLD_SPAWN_FLAG_BONUS_CHEST = 1 << 0;
    public static final int WORLD_SPAWN_FLAG_DEBUG_WORLD = 1 << 1;
    public static final int WORLD_SPAWN_FLAGS_MASK =
        WORLD_SPAWN_FLAG_BONUS_CHEST | WORLD_SPAWN_FLAG_DEBUG_WORLD;

    // --- read_staged_blocks ---
    public static final int READ_STAGED_BLOCKS_REQ_BYTES = 28;
    public static final int STAGED_READ_MAX_CELLS = 65536;
    public static final int BLOCK_UNLOADED = 0xFFFF_FFFF;

    // --- set_biome ---
    /** Fixed request length for {@link #SYNC_OP_SET_BIOME} ({@code dim:i32, x:i32, y:i32, z:i32, biome_hash:u64}). */
    public static final int SET_BIOME_REQ_BYTES = 24;
    /** Fixed response length for {@link #SYNC_OP_SET_BIOME} ({@code ok:u8, raw_biome_id:u32}). */
    public static final int SET_BIOME_RESP_BYTES = 5;

    // --- set_sign_text (SYNC_OP_SET_SIGN_TEXT and CMD_PLAYER_OP sub-op 32) ---
    /** Fixed header length ({@code PlayerOps hdr:8, dim, x, y, z, front:u8, pad:u8[3], line:u32, slen:u32}). */
    public static final int SET_SIGN_TEXT_CMD_HDR_BYTES = 36;
    /** {@link #SYNC_OP_SET_SIGN_TEXT} reply: rejected (invalid input, no sign, unloaded, off-thread, or stopping). */
    public static final byte SET_SIGN_TEXT_REJECTED = 0;
    /** {@link #SYNC_OP_SET_SIGN_TEXT} reply: applied synchronously to the {@code SignBlockEntity}. */
    public static final byte SET_SIGN_TEXT_APPLIED = 1;
    /** {@link #SYNC_OP_SET_SIGN_TEXT} reply: pending sign {@code set_block} exists; enqueue {@link PlayerOpsCodec#SUB_SET_SIGN_TEXT}. */
    public static final byte SET_SIGN_TEXT_QUEUE = 2;

    /**
     * Encodes one 24-byte {@link #SYNC_OP_WORLD_SPAWN} response into {@code dst[off..off+cap)}.
     * Layout (little-endian): {@code dim:i32 @ 0, x:i32 @ 4, y:i32 @ 8, z:i32 @ 12, yaw:f32 @ 16,
     * pitch:f32 @ 20}. Folds {@code -0.0f} to {@code +0.0f}. Returns {@link #WORLD_SPAWN_RESP_BYTES},
     * or {@code -1} if {@code dst}/{@code off}/{@code cap} is invalid or {@code yaw}/{@code pitch}
     * is non-finite.
     */
    public static int encodeWorldSpawn(
        byte[] dst,
        int off,
        int cap,
        int dim,
        int x,
        int y,
        int z,
        float yaw,
        float pitch
    ) {
        if (dst == null || off < 0 || cap < WORLD_SPAWN_RESP_BYTES || off > dst.length - cap
            || !Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            return -1;
        }
        float normYaw = yaw == 0.0f ? 0.0f : yaw;
        float normPitch = pitch == 0.0f ? 0.0f : pitch;
        PlayerOpsCodec.putLe32(dst, off, dim);
        PlayerOpsCodec.putLe32(dst, off + 4, x);
        PlayerOpsCodec.putLe32(dst, off + 8, y);
        PlayerOpsCodec.putLe32(dst, off + 12, z);
        PlayerOpsCodec.putLe32(dst, off + 16, Float.floatToRawIntBits(normYaw));
        PlayerOpsCodec.putLe32(dst, off + 20, Float.floatToRawIntBits(normPitch));
        return WORLD_SPAWN_RESP_BYTES;
    }

    /**
     * Strictly decodes and validates one plain-text sign line for {@code WorldWrite.set_sign_text}
     * (at most {@link WorldMetaCodec#SIGN_LINE_MAX_BYTES} UTF-8 bytes, valid UTF-8, only
     * {@link HudBridgeCodec#isAllowedChatChar} code points, no line breaks or section signs).
     * Returns {@code null} when invalid.
     */
    public static String decodeValidSignTextLine(byte[] buf, int off, int len) {
        if (buf == null || off < 0 || len < 0 || len > WorldMetaCodec.SIGN_LINE_MAX_BYTES
            || off > buf.length - len) {
            return null;
        }
        String text = HudBridgeCodec.decodeStrictUtf8(buf, off, len);
        if (!HudBridgeCodec.isAllowedScreenText(text, WorldMetaCodec.SIGN_LINE_MAX_BYTES, false, 1)) {
            return null;
        }
        return text;
    }
}