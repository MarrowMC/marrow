package com.marrow.hostcore;

/**
 * Pure {@code java.base} constants and wire-layout helpers for client particles, per-mod particle
 * filters, biome climate, heightmaps, block tints, entity visual metadata, item attribute modifier
 * queries, and bounded client damage/block event rings.
 *
 * <p>Owns the canonical {@code CFG_HOST_SYNC_CALL} reserved range {@code 400..499}
 * (verified across Java and Blood by {@code SyncOpRegistryTest}).
 */
public final class ClientVfxCodec {
    private ClientVfxCodec() {}

    /** Inclusive start of the {@link ClientVfxCodec} {@code CFG_HOST_SYNC_CALL} range. */
    public static final int CLIENT_VFX_SYNC_OP_BASE = 400;
    /** Inclusive end of the {@link ClientVfxCodec} {@code CFG_HOST_SYNC_CALL} range. */
    public static final int CLIENT_VFX_SYNC_OP_END = 499;

    // ---- Client-only sync ops (400..409) ----

    /** Spawn one client-only particle via {@code ClientLevel.addParticle} with filter re-entry bypass. */
    public static final int SYNC_OP_SPAWN_CLIENT_PARTICLE = 400;
    /** Set or clear a mod slot's client particle suppress/intercept filter. */
    public static final int SYNC_OP_SET_PARTICLE_FILTER = 401;
    /** Drain intercepted particles queued for one mod slot. */
    public static final int SYNC_OP_POLL_INTERCEPTED_PARTICLES = 402;
    /** Thread-safely clear one mod slot's particle filter and queued intercepts on unload/quarantine. */
    public static final int SYNC_OP_PARTICLE_FILTER_CLEAR_SLOT = 403;
    /** Query {@code BlockColors.getTintSource(state, idx).colorInWorld(state, level, pos)}. */
    public static final int SYNC_OP_BLOCK_TINT_AT = 404;
    /** Read bounded client-side entity damage events with {@code seq > afterSeq}. */
    public static final int SYNC_OP_CLIENT_DAMAGE_EVENTS = 405;
    /** Read bounded client-side block attack/destroy/leaf-decay events with {@code seq > afterSeq}. */
    public static final int SYNC_OP_CLIENT_BLOCK_EVENTS = 406;
    /** Set or clear one mod slot's vanilla weather suppression bitmask. */
    public static final int SYNC_OP_SET_WEATHER_SUPPRESS = 407;
    /** Set or clear one mod slot's client {@code SingleQuadParticle} tint rule. */
    public static final int SYNC_OP_SET_PARTICLE_TINT_RULE = 408;
    /** Set one mod slot's per-tick client particle wind acceleration and optional clear flags. */
    public static final int SYNC_OP_SET_CLIENT_PARTICLE_WIND = 409;

    // ---- Common (client + server) sync ops (410..413) ----

    /** Query a loaded chunk's {@code Heightmap.Types} Y coordinate. */
    public static final int SYNC_OP_HEIGHTMAP_Y = 410;
    /** Query biome precipitation, temperature, sea level, and (on client) blended {@code BiomeColors}. */
    public static final int SYNC_OP_BIOME_CLIMATE_AT = 411;
    /** Query an entity's variant registry-key hash, cube-mob size, and extra {@code ENTITY_FLAG_*} bits. */
    public static final int SYNC_OP_ENTITY_VISUAL_META = 412;
    /** Query an item's effective {@code DataComponents.ATTRIBUTE_MODIFIERS} value for an attribute and slot. */
    public static final int SYNC_OP_ITEM_ATTRIBUTE_MODIFIER = 413;

    // ---- Client-only block-scene & world-block sync ops (414..418) ----

    /** Queue immediate in-world textured {@code BlockState} (and optional fluid) draws for this frame. */
    public static final int SYNC_OP_WORLD_BLOCK_DRAW = 414;
    /** Chunked upsert (create/replace/append) of a mod-slot-scoped retained {@code BlockState} scene. */
    public static final int SYNC_OP_BLOCK_SCENE_UPSERT = 415;
    /** Queue one retained {@code BlockState} scene draw in world space for this frame. */
    public static final int SYNC_OP_BLOCK_SCENE_DRAW = 416;
    /** Free one retained {@code BlockState} scene (or all owned by a mod slot when {@code scene_id == 0}). */
    public static final int SYNC_OP_BLOCK_SCENE_FREE = 417;
    /** Queue one in-GUI 3D {@code Ui.block_scene} picture-in-picture preview for this frame. */
    public static final int SYNC_OP_UI_BLOCK_SCENE = 418;
    /** Set or clear one mod slot's 2D client particle wind field. */
    public static final int SYNC_OP_SET_CLIENT_PARTICLE_WIND_FIELD = 419;
    /** Set or clear one mod slot's vanilla rain/snow column lean ({@code Gpu.set_weather_lean}). */
    public static final int SYNC_OP_SET_WEATHER_LEAN = 420;
    /** Set or clear batched client-side per-position {@code 0xRRGGBBAA} block-tint overrides. */
    public static final int SYNC_OP_SET_BLOCK_TINT_BATCH = 421;
    /** Queue batched in-world 3D miniature entity renders for the current frame ({@code Gpu.world_entity_draw}). */
    public static final int SYNC_OP_WORLD_ENTITY_DRAW = 422;
    /** Replace or clear one mod slot's client-side glowing entity override set ({@code Gpu.set_entity_glow_overrides}). */
    public static final int SYNC_OP_SET_ENTITY_GLOW_OVERRIDES = 423;
    /** Read bounded client-side {@code ClientboundEntityEventPacket} events with {@code seq > afterSeq}. */
    public static final int SYNC_OP_CLIENT_ENTITY_EVENTS = 424;
    /** Read bounded server-sent client sound events with {@code seq > afterSeq}. */
    public static final int SYNC_OP_CLIENT_SOUND_EVENTS = 425;
    /** Query {@code ItemEntity.getAge()} in ticks on client or server ({@code WorldRead.entity_age_ticks}). */
    public static final int SYNC_OP_ENTITY_AGE_TICKS = 426;
    /** Replace or clear one mod slot's client-side hidden entity override set ({@code Gpu.set_entity_hidden_overrides}). */
    public static final int SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES = 427;
    /** Set or clear one mod slot's render-only time-of-day and weather override ({@code Gpu.set_sky_override}). */
    public static final int SYNC_OP_SET_SKY_OVERRIDE = 428;
    /** Replace or clear one mod slot's client-side force-invisible or force-visible entity override set ({@code Gpu.set_entity_invisible_overrides}). */
    public static final int SYNC_OP_SET_ENTITY_INVISIBLE_OVERRIDES = 429;
    /** Set or clear one mod slot's client-side hurt-camera tilt override ({@code Gpu.set_hurt_tilt}). */
    public static final int SYNC_OP_SET_HURT_TILT = 430;
    /** Fixed byte size of a {@link #SYNC_OP_SET_HURT_TILT} request ({@code slot: u32, scale: f32, directional: u8, pad: u8[3]}). */
    public static final int SET_HURT_TILT_SYNC_BYTES = 12;
    /** Maximum valid mod slot count (exclusive) for {@link #SYNC_OP_SET_HURT_TILT}. */
    public static final int HURT_TILT_MAX_MOD_SLOTS = 1024;
    /** Minimum allowed {@code Gpu.set_hurt_tilt} roll multiplier. */
    public static final float HURT_TILT_MIN_SCALE = 0.0f;
    /** Maximum allowed {@code Gpu.set_hurt_tilt} roll multiplier. */
    public static final float HURT_TILT_MAX_SCALE = 10.0f;
    /** Neutral default {@code Gpu.set_hurt_tilt} roll multiplier. */
    public static final float HURT_TILT_DEFAULT_SCALE = 1.0f;
    /** Query F3+B entity-hitbox state and set or clear one mod slot's replacement flag ({@code Gpu.entity_hitboxes}). */
    public static final int SYNC_OP_ENTITY_HITBOXES = 431;
    /** Fixed byte size of a {@link #SYNC_OP_ENTITY_HITBOXES} request ({@code slot: u32, replace: u8, pad: u8[3]}). */
    public static final int ENTITY_HITBOXES_SYNC_BYTES = 8;
    /** Maximum valid mod slot count (exclusive) for {@link #SYNC_OP_ENTITY_HITBOXES}. */
    public static final int ENTITY_HITBOXES_MAX_MOD_SLOTS = 1024;
    /** Set or clear one mod slot's post-placement vanilla tooltip offset ({@code Ui.tooltip_set_offset}). */
    public static final int SYNC_OP_TOOLTIP_SET_OFFSET = 432;
    /** Populate a remote living entity's empty client-side {@code useItem} from its synced used hand ({@code Gpu.entity_use_item_show}). */
    public static final int SYNC_OP_ENTITY_USE_ITEM_SHOW = 433;
    /** Hide or unhide one entity's name tag and below-name score line for one mod slot on this client ({@code Gpu.entity_name_tag_set_hidden}). */
    public static final int SYNC_OP_ENTITY_NAME_TAG_SET_HIDDEN = 434;
    /** Queue posed terrain-layer draws of retained {@code BlockState} scenes ({@code Gpu.block_scene_draw_posed}). */
    public static final int SYNC_OP_BLOCK_SCENE_DRAW_POSED = 435;
    /** Set a retained {@code BlockState} scene's world-space baking home ({@code Gpu.block_scene_home}). */
    public static final int SYNC_OP_BLOCK_SCENE_HOME = 436;
    /** Hide or show placed blocks on this client without changing the world ({@code Gpu.set_blocks_hidden}). */
    public static final int SYNC_OP_SET_BLOCKS_HIDDEN = 437;
    /** Fixed header byte size of a {@link #SYNC_OP_SET_BLOCKS_HIDDEN} request ({@code slot: u32, dim: i32, count: u32, hidden: u8, reserved: u8[3]}). */
    public static final int BLOCKS_HIDDEN_SYNC_HEADER_BYTES = 16;
    /** Maximum {@code (x, y, z)} triples per {@link #SYNC_OP_SET_BLOCKS_HIDDEN} call. */
    public static final int BLOCKS_HIDDEN_MAX_PER_CALL = 16_384;
    /** Maximum distinct hidden {@code (dim, pos)} entries across all mod slots. */
    public static final int BLOCKS_HIDDEN_MAX_GLOBAL = 262_144;
    /** Maximum valid mod slot count (exclusive) for {@link #SYNC_OP_SET_BLOCKS_HIDDEN}. */
    public static final int BLOCKS_HIDDEN_MAX_MOD_SLOTS = 1024;
    /** Read bounded server-sent client explosion events after {@code after_seq} ({@code Gpu.client_explosions}, read-only). */
    public static final int SYNC_OP_CLIENT_EXPLOSIONS = 438;
    /** Set or clear one mod slot's client-side base texture override on a living entity ({@code Gpu.entity_texture_set}). */
    public static final int SYNC_OP_ENTITY_TEXTURE_SET = 439;
    /** Set or clear one mod slot's client-side extra model layers on a living entity ({@code Gpu.entity_layers_set}). */
    public static final int SYNC_OP_ENTITY_LAYERS_SET = 440;
    /** Set or reset one block entity's NBT inside a retained block scene ({@code Gpu.block_scene_block_entity}). */
    public static final int SYNC_OP_BLOCK_SCENE_BLOCK_ENTITY = 441;
    /** Set or clear one mod slot's vanilla tooltip max line width ({@code Ui.tooltip_set_max_width}). */
    public static final int SYNC_OP_TOOLTIP_SET_MAX_WIDTH = 442;
    /** Read the retained {@code DamageSource.getSourcePosition()} for a {@code ClientDamageEvent} sequence number ({@code WorldRead.client_damage_source_pos}, client-only, read-only). */
    public static final int SYNC_OP_CLIENT_DAMAGE_SOURCE_POS = 443;
    /** Client-only mutating: replace or clear one mod slot's watched animated block IDs/tags ({@code Gpu.watch_animated_blocks}). */
    public static final int SYNC_OP_WATCH_ANIMATED_BLOCKS = 444;
    /** Client-only read-only: read one mod slot's buffered animated blocks from the latest {@code animateTick} ({@code Gpu.animated_blocks}). */
    public static final int SYNC_OP_ANIMATED_BLOCKS = 445;
    /** Set or clear one mod slot's short client-side suffix appended behind an entity's visible name tag ({@code Gpu.entity_name_tag_set_suffix}). */
    public static final int SYNC_OP_ENTITY_NAME_TAG_SET_SUFFIX = 446;
    /** Set or clear one mod slot's first-person fire-overlay override ({@code Gpu.set_fire_overlay}). */
    public static final int SYNC_OP_SET_FIRE_OVERLAY = 447;
    /** {@code Ui.map(map_id, r) -> bool} (client-only; 36 B request with clip rect, 1 B bool response). */
    public static final int SYNC_OP_UI_MAP = 448;
    /** Set or clear one mod slot's void-darkness suppression flag ({@code Gpu.set_void_darkness_suppress}). */
    public static final int SYNC_OP_SET_VOID_DARKNESS_SUPPRESS = 449;
    /** Set or clear one mod slot's fixed/centered vanilla tooltip position ({@code Ui.tooltip_set_position}). */
    public static final int SYNC_OP_TOOLTIP_SET_POSITION = 450;
    /** Set or clear one mod slot's open-screen backdrop alpha and blur multipliers ({@code Ui.set_screen_backdrop}). */
    public static final int SYNC_OP_SET_SCREEN_BACKDROP = 451;
    /** Set or clear one mod slot's hotbar selection frame horizontal offset ({@code Ui.set_hotbar_selection_offset}). */
    public static final int SYNC_OP_SET_HOTBAR_SELECTION_OFFSET = 452;
    /** Set or clear one mod slot's per-tooltip border and background colors ({@code Ui.tooltip_set_colors}). */
    public static final int SYNC_OP_TOOLTIP_SET_COLORS = 453;
    /** Set or clear one mod slot's view/hand/hurt bobbing multipliers ({@code Gpu.set_view_bobbing}). */
    public static final int SYNC_OP_SET_VIEW_BOBBING = 454;
    /** Set or clear one mod slot's third-person own-name-tag flag ({@code Gpu.set_own_name_tag}). */
    public static final int SYNC_OP_SET_OWN_NAME_TAG = 455;
    /** Set or clear one mod slot's name-tag style override ({@code Gpu.set_name_tag_style}). */
    public static final int SYNC_OP_SET_NAME_TAG_STYLE = 456;
    /** Set or clear one mod slot's lightmap night-vision override ({@code Gpu.set_lightmap_night_vision}). */
    public static final int SYNC_OP_SET_LIGHTMAP_NIGHT_VISION = 457;
    /** Intern a slot-scoped, unspawned client preview entity from bounded SNBT ({@code Gpu.entity_preview_intern}). */
    public static final int SYNC_OP_ENTITY_PREVIEW_INTERN = 458;
    /** Queue batched in-world 3D entity draws with per-instance preview handles ({@code Gpu.world_entity_draw_ex}). */
    public static final int SYNC_OP_WORLD_ENTITY_DRAW_EX = 459;
    /** Batch-query up to {@link #HEIGHTMAP_Y_BATCH_MAX} loaded-chunk heightmap Y values ({@code WorldRead.heightmap_y_batch}, common). */
    public static final int SYNC_OP_HEIGHTMAP_Y_BATCH = 460;
    /** Client-only: retarget an existing mining-crack overlay to a mod-owned controller ({@code 40 B} -> {@code 1 B} bool). */
    public static final int SYNC_OP_RETARGET_BREAKING_OVERLAY = 461;
    /** Replace or clear client-side per-position chunk-baked textured block quads ({@code Gpu.set_block_quads}). */
    public static final int SYNC_OP_SET_BLOCK_QUADS = 462;
    /** Query {@code Entity.getPickRadius()} in blocks on client or server ({@code WorldRead.entity_pick_radius}). */
    public static final int SYNC_OP_ENTITY_PICK_RADIUS = 463;
    /** Override client-side 6-DOF render pose of a registered posed space ({@code Gpu.posed_space_render_pose}). */
    public static final int SYNC_OP_POSED_SPACE_RENDER_POSE = 464;
    /** Trigger a client-side {@code BlockEntity.triggerEvent(b0, b1)} inside a retained block scene ({@code Gpu.block_scene_block_event}). */
    public static final int SYNC_OP_BLOCK_SCENE_BLOCK_EVENT = 465;
    /** Fixed request byte size for {@link #SYNC_OP_POSED_SPACE_RENDER_POSE} ({@code owner_slot:u32, space_id:u32, 48 B pose}). */
    public static final int POSED_SPACE_RENDER_POSE_REQ_BYTES = 56;
    /** Exact byte size of the reusable off-heap posed WRI pass context mailbox ({@code CFG_POSED_WRI_REGION}). */
    public static final int POSED_WRI_MAILBOX_BYTES = 48;
    /** Fixed sync-call header byte size for {@link #SYNC_OP_SET_BLOCK_QUADS} ({@code slot, dim, x, y, z, flags, count}). */
    public static final int BLOCK_QUADS_SYNC_HDR_BYTES = 28;
    /** Fixed wire byte size of one {@code BlockQuad} record ({@code 104} bytes). */
    public static final int BLOCK_QUAD_WIRE_BYTES = 104;
    public static final int BLOCK_QUADS_MAX_PER_POS = 256;
    public static final int BLOCK_QUADS_MAX_POS_PER_SLOT = 16_384;
    public static final int BLOCK_QUADS_MAX_POS_GLOBAL = 32_768;
    public static final int BLOCK_QUADS_MAX_QUADS_PER_SLOT = 131_072;
    public static final int BLOCK_QUADS_MAX_QUADS_GLOBAL = 262_144;
    public static final float BLOCK_QUAD_MIN_COORD = -0.5f;
    public static final float BLOCK_QUAD_MAX_COORD = 1.5f;
    public static final int BLOCK_QUAD_CULL_NONE = 255;
    public static final int BLOCK_QUAD_LAYER_AUTO = 0;
    public static final int BLOCK_QUAD_LAYER_SOLID = 1;
    public static final int BLOCK_QUAD_LAYER_CUTOUT = 2;
    public static final int BLOCK_QUAD_LAYER_TRANSLUCENT = 3;
    public static final int BLOCK_QUAD_FLAG_NO_AO = 1;
    public static final int BLOCK_QUAD_FLAG_NO_BIOME_TINT = 2;
    public static final int BLOCK_QUAD_FLAG_VALID_MASK = BLOCK_QUAD_FLAG_NO_AO | BLOCK_QUAD_FLAG_NO_BIOME_TINT;
    public static final int BLOCK_QUADS_FLAG_KEEP_BASE = 1;
    public static final int BLOCK_QUADS_FLAG_CLEAR_SLOT = 2;
    public static final int BLOCK_QUADS_FLAG_VALID_MASK = BLOCK_QUADS_FLAG_KEEP_BASE | BLOCK_QUADS_FLAG_CLEAR_SLOT;
    public static final int BLOCK_QUADS_OK = 0;
    public static final int BLOCK_QUADS_ERR_INVALID = 1;
    public static final int BLOCK_QUADS_ERR_QUOTA = 2;
    public static final int BLOCK_QUADS_ERR_UNLOADED = 3;
    public static final int BLOCK_QUADS_ERR_MATERIAL = 4;
    public static final int BLOCK_QUADS_ERR_OWNED = 5;
    public static final int BLOCK_QUADS_ERR_DENIED = 6;
    /** Fixed request byte size for {@link #SYNC_OP_RETARGET_BREAKING_OVERLAY}. */
    public static final int RETARGET_BREAKING_OVERLAY_SYNC_BYTES = 40;
    /** Maximum active {@link #SYNC_OP_RETARGET_BREAKING_OVERLAY} redirects owned by one mod slot. */
    public static final int RETARGET_BREAKING_OVERLAY_MAX_PER_SLOT = 64;
    /** Maximum active {@link #SYNC_OP_RETARGET_BREAKING_OVERLAY} redirects across all mod slots. */
    public static final int RETARGET_BREAKING_OVERLAY_MAX_TOTAL = 256;
    /** Fixed byte size of a {@link #SYNC_OP_SET_LIGHTMAP_NIGHT_VISION} request ({@code slot: u32, intensity: f32, rgb: u32}). */
    public static final int SET_LIGHTMAP_NIGHT_VISION_SYNC_BYTES = 12;
    /** Sentinel {@code intensity} clearing a slot's lightmap night-vision override (any finite {@code < 0} clears). */
    public static final float LIGHTMAP_NIGHT_VISION_INHERIT = -1.0f;
    /** Maximum allowed {@code Gpu.set_lightmap_night_vision} intensity. */
    public static final float LIGHTMAP_NIGHT_VISION_MAX = 1.0f;
    /** Bitmask of valid {@code 0x00RRGGBB} color bits ({@code 0} keeps vanilla's night-vision color). */
    public static final int LIGHTMAP_NIGHT_VISION_RGB_MASK = 0x00FF_FFFF;

    /** Returns {@code true} when {@code intensity} is finite and {@code <= 1.0f} and {@code rgb} fits in {@code 0x00RRGGBB}. */
    public static boolean isValidLightmapNightVision(float intensity, int rgb) {
        return Float.isFinite(intensity)
            && intensity <= LIGHTMAP_NIGHT_VISION_MAX
            && (rgb & ~LIGHTMAP_NIGHT_VISION_RGB_MASK) == 0;
    }
    /** Fixed byte size of a {@link #SYNC_OP_SET_NAME_TAG_STYLE} request ({@code slot: u32, background_alpha: f32, flags: u32}). */
    public static final int SET_NAME_TAG_STYLE_SYNC_BYTES = 12;
    /** Sentinel {@code background_alpha} keeping the player's own Text Background setting. */
    public static final float NAME_TAG_BG_INHERIT = -1.0f;
    /** {@code Gpu.set_name_tag_style} flag: draw the normal (non-see-through) copy with a drop shadow. */
    public static final int NAME_TAG_SHADOW = 1;
    /** Bitmask of all valid {@code Gpu.set_name_tag_style} flags. */
    public static final int NAME_TAG_STYLE_FLAGS_MASK = NAME_TAG_SHADOW;

    /** Returns {@code true} when {@code backgroundAlpha} is {@code -1.0f} or finite in {@code [0, 1]} and {@code flags} has no unknown bits. */
    public static boolean isValidNameTagStyle(float backgroundAlpha, int flags) {
        return Float.isFinite(backgroundAlpha)
            && (backgroundAlpha == NAME_TAG_BG_INHERIT || (backgroundAlpha >= 0.0f && backgroundAlpha <= 1.0f))
            && (flags & ~NAME_TAG_STYLE_FLAGS_MASK) == 0;
    }

    /** Returns {@code true} when {@code (backgroundAlpha, flags)} is the neutral {@code (-1.0f, 0)} clear sentinel. */
    public static boolean isNameTagStyleClear(float backgroundAlpha, int flags) {
        return backgroundAlpha == NAME_TAG_BG_INHERIT && flags == 0;
    }
    /** Fixed byte size of a {@link #SYNC_OP_SET_OWN_NAME_TAG} request ({@code slot: u32, shown: u8, pad: u8[3]}). */
    public static final int SET_OWN_NAME_TAG_SYNC_BYTES = 8;
    /** Fixed byte size of a {@link #SYNC_OP_SET_VIEW_BOBBING} request ({@code slot: u32, camera: f32, hand: f32, hurt: f32}). */
    public static final int SET_VIEW_BOBBING_SYNC_BYTES = 16;
    /** Minimum allowed {@code Gpu.set_view_bobbing} multiplier. */
    public static final float VIEW_BOBBING_MIN_SCALE = 0.0f;
    /** Maximum allowed {@code Gpu.set_view_bobbing} multiplier. */
    public static final float VIEW_BOBBING_MAX_SCALE = 2.0f;
    /** Default (neutral) {@code Gpu.set_view_bobbing} multiplier. */
    public static final float VIEW_BOBBING_DEFAULT_SCALE = 1.0f;

    /** Returns {@code true} when {@code camera}, {@code hand}, and {@code hurt} are each finite in {@code [0, 2]}. */
    public static boolean isValidViewBobbing(float camera, float hand, float hurt) {
        return Float.isFinite(camera) && Float.isFinite(hand) && Float.isFinite(hurt)
            && camera >= VIEW_BOBBING_MIN_SCALE && camera <= VIEW_BOBBING_MAX_SCALE
            && hand >= VIEW_BOBBING_MIN_SCALE && hand <= VIEW_BOBBING_MAX_SCALE
            && hurt >= VIEW_BOBBING_MIN_SCALE && hurt <= VIEW_BOBBING_MAX_SCALE;
    }

    /** Returns {@code true} when {@code (camera, hand, hurt)} is the neutral {@code (1, 1, 1)} clear sentinel. */
    public static boolean isViewBobbingClear(float camera, float hand, float hurt) {
        return camera == VIEW_BOBBING_DEFAULT_SCALE
            && hand == VIEW_BOBBING_DEFAULT_SCALE
            && hurt == VIEW_BOBBING_DEFAULT_SCALE;
    }
    /** Fixed byte size of a {@link #SYNC_OP_SET_VOID_DARKNESS_SUPPRESS} request ({@code slot: u32, suppress: u8, pad: u8[3]}). */
    public static final int SET_VOID_DARKNESS_SUPPRESS_SYNC_BYTES = 8;
    /** SDK vtable request byte size for {@code OP_UI_MAP} ({@code map_id:i32, r:f32[4]}). */
    public static final int UI_MAP_SDK_REQ_BYTES = 20;
    /** Host-sync request byte size for {@link #SYNC_OP_UI_MAP} (20 B + 16 B clip rect). */
    public static final int UI_MAP_SYNC_BYTES = 36;
    /** Maximum {@code Ui.map} draws queued per HUD phase or {@code HOOK_HUD_2D} frame. */
    public static final int UI_MAP_MAX_PER_FRAME = 64;
    /** Fixed byte size of a {@link #SYNC_OP_SET_FIRE_OVERLAY} request ({@code slot: u32, offset_y: f32, alpha: f32}). */
    public static final int SET_FIRE_OVERLAY_SYNC_BYTES = 12;
    /** Minimum allowed {@code Gpu.set_fire_overlay} vertical offset (raises flames). */
    public static final float FIRE_OVERLAY_MIN_OFFSET_Y = -2.0f;
    /** Maximum allowed {@code Gpu.set_fire_overlay} vertical offset (lowers flames). */
    public static final float FIRE_OVERLAY_MAX_OFFSET_Y = 2.0f;

    /** Returns {@code true} when {@code offsetY} is finite in {@code [-2, 2]} and {@code alpha} is finite in {@code [0, 1]}. */
    public static boolean isValidFireOverlay(float offsetY, float alpha) {
        return Float.isFinite(offsetY) && Float.isFinite(alpha)
            && offsetY >= FIRE_OVERLAY_MIN_OFFSET_Y && offsetY <= FIRE_OVERLAY_MAX_OFFSET_Y
            && alpha >= 0.0f && alpha <= 1.0f;
    }
    /** Header byte size of {@link #SYNC_OP_ENTITY_NAME_TAG_SET_SUFFIX} ({@code entity: u64, slot: u32, rgba: u32, text_len: u8, reserved: u8[3]}). */
    public static final int ENTITY_NAME_TAG_SET_SUFFIX_SYNC_HDR_BYTES = 20;
    /** Maximum UTF-8 byte length of a name-tag suffix. */
    public static final int ENTITY_NAME_TAG_SUFFIX_MAX_BYTES = 32;
    /** Maximum name-tag suffix entries per mod slot. */
    public static final int ENTITY_NAME_TAG_SUFFIX_MAX_PER_SLOT = 256;
    /** Maximum total {@code (slot, entity)} name-tag suffix entries across all mod slots. */
    public static final int ENTITY_NAME_TAG_SUFFIX_MAX_GLOBAL = 1024;
    /** Maximum {@code AnimatedBlockWatch} entries one mod slot may register. */
    public static final int ANIMATED_BLOCK_WATCH_MAX_PER_SLOT = 64;
    /** Maximum {@code AnimatedBlockWatch} entries across all mod slots. */
    public static final int ANIMATED_BLOCK_WATCH_MAX_GLOBAL = 512;
    /** Maximum {@code AnimatedBlock} samples buffered per mod slot per {@code ClientLevel.animateTick}. */
    public static final int ANIMATED_BLOCK_MAX_PER_TICK = 256;
    /** Fixed header byte size of a {@link #SYNC_OP_WATCH_ANIMATED_BLOCKS} request ({@code slot: u32, count: u32, flags: u32, reserved: u32}). */
    public static final int ANIMATED_BLOCK_WATCH_HDR_BYTES = 16;
    /** Wire byte size of one {@code AnimatedBlockWatch} entry ({@code target_hash: u64, flags: u32, reserved: u32}). */
    public static final int ANIMATED_BLOCK_WATCH_ENTRY_BYTES = 16;
    /** Wire byte size of one {@code AnimatedBlock} entry ({@code x: i32, y: i32, z: i32, state_id: u32}). */
    public static final int ANIMATED_BLOCK_BYTES = 16;
    /** Fixed byte size of a {@link #SYNC_OP_ANIMATED_BLOCKS} request ({@code slot: u32, max_count: u32}). */
    public static final int ANIMATED_BLOCK_READ_REQ_BYTES = 8;
    /** Entry flag: {@code target_hash} is {@code xxh64("ns:path", 0)} of a block tag instead of a block ID. */
    public static final int ANIMATED_BLOCK_WATCH_FLAG_TAG = 1;
    /** Bitmask of all valid {@code AnimatedBlockWatch} entry flags. */
    public static final int ANIMATED_BLOCK_WATCH_FLAGS_MASK = ANIMATED_BLOCK_WATCH_FLAG_TAG;
    /** Request header flag: calling mod slot is a remote server-pushed mod (cleared on disconnect). */
    public static final int ANIMATED_BLOCK_WATCH_REQ_FLAG_REMOTE = 1;
    /** Bitmask of all valid {@link #SYNC_OP_WATCH_ANIMATED_BLOCKS} request header flags. */
    public static final int ANIMATED_BLOCK_WATCH_REQ_FLAGS_MASK = ANIMATED_BLOCK_WATCH_REQ_FLAG_REMOTE;
    /** Exact request byte size of {@link #SYNC_OP_CLIENT_DAMAGE_SOURCE_POS} ({@code seq: u64} LE). */
    public static final int CLIENT_DMG_SOURCE_POS_REQ_BYTES = 8;
    /** Exact present response byte size of {@link #SYNC_OP_CLIENT_DAMAGE_SOURCE_POS} ({@code present: u8, x/y/z: f64} LE). */
    public static final int CLIENT_DMG_SOURCE_POS_RESP_BYTES = 25;
    /** Fixed byte size of a {@link #SYNC_OP_TOOLTIP_SET_MAX_WIDTH} request ({@code slot: u32, width: u32}). */
    public static final int TOOLTIP_SET_MAX_WIDTH_SYNC_BYTES = 8;
    /** Fixed byte size of a {@link #SYNC_OP_TOOLTIP_SET_POSITION} request ({@code slot: u32, x: i32, y: i32, flags: u32}). */
    public static final int TOOLTIP_SET_POSITION_SYNC_BYTES = 16;
    /** Fixed byte size of a {@link #SYNC_OP_TOOLTIP_SET_COLORS} request ({@code slot: u32, border_top: u32, border_bottom: u32, bg_top: u32, bg_bottom: u32, in_hook: u8, pad: u8[3]}). */
    public static final int TOOLTIP_SET_COLORS_SYNC_BYTES = 24;
    /** Fixed byte size of a {@link #SYNC_OP_SET_SCREEN_BACKDROP} request ({@code slot: u32, alpha: f32, blur: f32}). */
    public static final int SCREEN_BACKDROP_SYNC_BYTES = 12;
    /** Minimum {@code alpha}/{@code blur} multiplier for {@link #SYNC_OP_SET_SCREEN_BACKDROP}. */
    public static final float SCREEN_BACKDROP_MIN = 0.0f;
    /** Maximum {@code alpha}/{@code blur} multiplier for {@link #SYNC_OP_SET_SCREEN_BACKDROP}. */
    public static final float SCREEN_BACKDROP_MAX = 2.0f;
    /** Fixed byte size of a {@link #SYNC_OP_SET_HOTBAR_SELECTION_OFFSET} request ({@code slot: u32, dx: f32}). */
    public static final int HOTBAR_SELECTION_OFFSET_SYNC_BYTES = 8;
    /** Maximum absolute {@code dx} for {@link #SYNC_OP_SET_HOTBAR_SELECTION_OFFSET} in scaled GUI pixels. */
    public static final float HOTBAR_SELECTION_OFFSET_MAX_PX = 2048.0f;

    /** Validates {@code Ui.set_screen_backdrop} multipliers (both finite in {@code 0.0..=2.0}). */
    public static boolean isValidScreenBackdrop(float alpha, float blur) {
        return Float.isFinite(alpha) && Float.isFinite(blur)
            && alpha >= SCREEN_BACKDROP_MIN && alpha <= SCREEN_BACKDROP_MAX
            && blur >= SCREEN_BACKDROP_MIN && blur <= SCREEN_BACKDROP_MAX;
    }

    /** Validates {@code Ui.set_hotbar_selection_offset} delta (finite in {@code -2048.0..=2048.0}). */
    public static boolean isValidHotbarSelectionOffset(float dx) {
        return Float.isFinite(dx)
            && dx >= -HOTBAR_SELECTION_OFFSET_MAX_PX && dx <= HOTBAR_SELECTION_OFFSET_MAX_PX;
    }
    /** Minimum {@code x}/{@code y} for {@link #SYNC_OP_TOOLTIP_SET_POSITION} in scaled GUI pixels. */
    public static final int TOOLTIP_POS_MIN = -8192;
    /** Maximum {@code x}/{@code y} for {@link #SYNC_OP_TOOLTIP_SET_POSITION} in scaled GUI pixels. */
    public static final int TOOLTIP_POS_MAX = 8192;
    public static final int TOOLTIP_POS_CENTER_X = 1 << 0;
    public static final int TOOLTIP_POS_CENTER_Y = 1 << 1;
    public static final int TOOLTIP_POS_CLEAR = 1 << 2;
    public static final int TOOLTIP_POS_KEEP_X = 1 << 3;
    public static final int TOOLTIP_POS_KEEP_Y = 1 << 4;
    public static final int TOOLTIP_POS_FLAGS_MASK = 0x1F;

    /** Validates {@code Ui.tooltip_set_position} coordinates and flag combinations. */
    public static boolean isValidTooltipPosition(int x, int y, int flags) {
        if (x < TOOLTIP_POS_MIN || x > TOOLTIP_POS_MAX || y < TOOLTIP_POS_MIN || y > TOOLTIP_POS_MAX) return false;
        if ((flags & ~TOOLTIP_POS_FLAGS_MASK) != 0) return false;
        if ((flags & TOOLTIP_POS_CLEAR) != 0) return flags == TOOLTIP_POS_CLEAR;
        if ((flags & TOOLTIP_POS_CENTER_X) != 0 && (flags & TOOLTIP_POS_KEEP_X) != 0) return false;
        if ((flags & TOOLTIP_POS_CENTER_Y) != 0 && (flags & TOOLTIP_POS_KEEP_Y) != 0) return false;
        return true;
    }
    /** Minimum non-zero {@code Ui.tooltip_set_max_width} limit in scaled GUI pixels. */
    public static final int TOOLTIP_MAX_WIDTH_MIN = 16;
    /** Maximum {@code Ui.tooltip_set_max_width} limit in scaled GUI pixels. */
    public static final int TOOLTIP_MAX_WIDTH_MAX = 8192;

    /** Returns {@code true} when {@code width} is {@code 0} (clear) or in {@code 16..=8192}. */
    public static boolean isValidTooltipMaxWidth(int width) {
        return width == 0 || (width >= TOOLTIP_MAX_WIDTH_MIN && width <= TOOLTIP_MAX_WIDTH_MAX);
    }
    /** Fixed header byte size of a {@link #SYNC_OP_BLOCK_SCENE_BLOCK_ENTITY} request ({@code slot: u32, scene_id: u32, x/y/z: i32}). */
    public static final int BLOCK_SCENE_BE_SYNC_HEADER_BYTES = 20;
    /** Maximum uncompressed binary NBT payload size for {@link #SYNC_OP_BLOCK_SCENE_BLOCK_ENTITY}. */
    public static final int BLOCK_SCENE_BE_NBT_MAX_BYTES = 65_536;
    /** Maximum NBT nesting depth for {@link #SYNC_OP_BLOCK_SCENE_BLOCK_ENTITY}. */
    public static final int BLOCK_SCENE_BE_NBT_MAX_DEPTH = 64;
    /** Maximum posed-scene block entities submitted per rendered frame across all scenes. */
    public static final int BLOCK_SCENE_BE_MAX_PER_FRAME = 4096;
    /** Fixed request byte size of {@link #SYNC_OP_BLOCK_SCENE_BLOCK_EVENT} ({@code slot: u32, scene_id: u32, x/y/z: i32, b0: i32, b1: i32}). */
    public static final int BLOCK_SCENE_BE_EVENT_SYNC_BYTES = 28;
    /** Maximum scene block entity client ticks executed per client tick across all active scenes. */
    public static final int BLOCK_SCENE_BE_MAX_TICKS_PER_TICK = 4096;
    /** Header byte size of {@link #SYNC_OP_ENTITY_TEXTURE_SET} ({@code entity: u64, slot: u32, tex_len: u16, reserved: u16}). */
    public static final int ENTITY_TEXTURE_SET_SYNC_HDR_BYTES = 16;
    /** Header byte size of {@link #SYNC_OP_ENTITY_LAYERS_SET} ({@code entity: u64, slot: u32, count: u8, reserved: u8[3]}). */
    public static final int ENTITY_LAYERS_SET_SYNC_HDR_BYTES = 16;
    /** Per-layer header byte size in {@link #SYNC_OP_ENTITY_LAYERS_SET} ({@code tint_rgba: u32, glow: u8, reserved: u8, tex_len: u16}). */
    public static final int ENTITY_LAYER_ENTRY_HDR_BYTES = 8;
    /** Maximum ASCII byte length of a strict {@code ns:path} entity texture ID. */
    public static final int ENTITY_TEXTURE_MAX_BYTES = 256;
    /** Maximum extra layers per {@code (slot, entity)} in {@link #SYNC_OP_ENTITY_LAYERS_SET}. */
    public static final int ENTITY_LAYERS_MAX = 4;
    /** Maximum base texture overrides per mod slot. */
    public static final int ENTITY_TEXTURE_MAX_PER_SLOT = 512;
    /** Maximum total {@code (slot, entity)} base texture overrides across all mod slots. */
    public static final int ENTITY_TEXTURE_MAX_GLOBAL = 2048;
    /** Maximum extra-layer entries per mod slot. */
    public static final int ENTITY_LAYERS_MAX_PER_SLOT = 512;
    /** Maximum total {@code (slot, entity)} extra-layer entries across all mod slots. */
    public static final int ENTITY_LAYERS_MAX_GLOBAL = 2048;

    // ---- Gpu.client_explosions ----
    /** Capacity of the bounded client explosion ring. */
    public static final int CLIENT_EXPLOSION_RING_CAP = 64;
    /** Maximum {@code ClientExplosion} entries returned in one {@code Gpu.client_explosions} call. */
    public static final int CLIENT_EXPLOSION_POLL_MAX = 64;
    /** Fixed little-endian wire size of one {@code ClientExplosion} record (48 bytes). */
    public static final int CLIENT_EXPLOSION_BYTES = 48;
    /** Fixed byte size of a {@link #SYNC_OP_ENTITY_NAME_TAG_SET_HIDDEN} request ({@code entity: u64, slot: u32, hidden: u8, reserved: u8[3]}). */
    public static final int ENTITY_NAME_TAG_SET_HIDDEN_SYNC_BYTES = 16;
    /** Maximum hidden name-tag entries per mod slot in {@link #SYNC_OP_ENTITY_NAME_TAG_SET_HIDDEN}. */
    public static final int ENTITY_NAME_TAG_HIDDEN_MAX_PER_SLOT = 256;
    /** Maximum total {@code (slot, entity)} hidden name-tag entries across all mod slots. */
    public static final int ENTITY_NAME_TAG_HIDDEN_MAX_GLOBAL = 1024;
    /** Fixed byte size of a {@link #SYNC_OP_ENTITY_USE_ITEM_SHOW} request ({@code entity: u64, hand: u8, reserved: u8[7]}). */
    public static final int ENTITY_USE_ITEM_SHOW_REQ_BYTES = 16;
    /** Fixed byte size of a {@link #SYNC_OP_TOOLTIP_SET_OFFSET} request ({@code slot: u32, dx: i32, dy: i32, flags: u8, pad: u8[3]}). */
    public static final int TOOLTIP_SET_OFFSET_SYNC_BYTES = 16;
    /** Maximum valid mod slot count (exclusive) for {@link #SYNC_OP_TOOLTIP_SET_OFFSET}. */
    public static final int TOOLTIP_OFFSET_MAX_MOD_SLOTS = 1024;
    /** Minimum clamped per-slot and summed {@code Ui.tooltip_set_offset} delta in scaled GUI pixels. */
    public static final int TOOLTIP_OFFSET_MIN = -8192;
    /** Maximum clamped per-slot and summed {@code Ui.tooltip_set_offset} delta in scaled GUI pixels. */
    public static final int TOOLTIP_OFFSET_MAX = 8192;

    /** Clamps a single {@code Ui.tooltip_set_offset} delta to {@code [-8192, 8192]}. */
    public static int clampTooltipOffset(int v) {
        return Math.clamp(v, TOOLTIP_OFFSET_MIN, TOOLTIP_OFFSET_MAX);
    }
    /** Maximum entity IDs per mod slot in {@link #SYNC_OP_SET_ENTITY_GLOW_OVERRIDES}. */
    public static final int ENTITY_GLOW_MAX_PER_SLOT = 256;
    /** Maximum entity IDs per mod slot in {@link #SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES}. */
    public static final int ENTITY_HIDDEN_MAX_PER_SLOT = 4096;
    /** Maximum entity IDs per mod slot per {@code invisible} set in {@link #SYNC_OP_SET_ENTITY_INVISIBLE_OVERRIDES}. */
    public static final int ENTITY_INVISIBLE_MAX_PER_SLOT = 256;
    /** Fixed header byte size of a {@link #SYNC_OP_SET_ENTITY_INVISIBLE_OVERRIDES} request ({@code slot: u32, count: u32, invisible: u8, reserved: u8[7]}). */
    public static final int ENTITY_INVISIBLE_SYNC_HEADER_BYTES = 16;

    /** Maximum {@code (x, y, z)} triples per {@link #SYNC_OP_SET_BLOCK_TINT_BATCH} call. */
    public static final int BLOCK_TINT_BATCH_MAX = 4096;
    /** Maximum active client-side per-position block-tint overrides across all slots. */
    public static final int BLOCK_TINT_MAX_ENTRIES = 65_536;
    /** Highest valid per-layer {@code tint_index} accepted by {@link #SYNC_OP_SET_BLOCK_TINT_BATCH}. */
    public static final int BLOCK_TINT_LAYER_MAX = 7;
    /** Sentinel {@code tint_index} meaning multiply all quads (legacy {@code Gpu.set_block_tint_batch}). */
    public static final int BLOCK_TINT_LAYER_ALL = 0xFF;

    /** Fixed wire byte size of one {@code WorldEntityInstance} record. */
    public static final int WORLD_ENTITY_INSTANCE_BYTES = 48;
    /** Maximum queued {@code Gpu.world_entity_draw} instances per rendered frame across all slots. */
    public static final int WORLD_ENTITY_MAX_PER_FRAME = 256;
    /** {@code WorldEntityInstance.flags} bit 0: normalize to a spawner cage via {@code SpawnerRenderer.submitEntityInSpawner}. */
    public static final int WORLD_ENTITY_FLAG_SPAWNER_FIT = 1 << 0;
    /** {@code WorldEntityInstance.flags} bit 1: render with full-bright packed light instead of world light. */
    public static final int WORLD_ENTITY_FLAG_FULLBRIGHT = 1 << 1;
    /** {@code WorldEntityInstance.flags} bit 2: multiply the rendered entity by the 6-bit-per-channel RGBA tint in bits 8..31. */
    public static final int WORLD_ENTITY_FLAG_TINT = 1 << 2;
    /** Lowest bit of the packed 6-bit-per-channel RGBA tint in {@code WorldEntityInstance.flags} (R 8..13, G 14..19, B 20..25, A 26..31). */
    public static final int WORLD_ENTITY_TINT_SHIFT = 8;
    /** Bitmask of the packed 6-bit-per-channel RGBA tint in {@code WorldEntityInstance.flags} (must be 0 unless {@link #WORLD_ENTITY_FLAG_TINT} is set). */
    public static final int WORLD_ENTITY_TINT_MASK = 0xFFFF_FF00;
    /** Bitmask of all defined {@code WorldEntityInstance.flags} bits; validate with {@link #isValidWorldEntityFlags(int)}. */
    public static final int WORLD_ENTITY_FLAGS_MASK =
        WORLD_ENTITY_FLAG_SPAWNER_FIT | WORLD_ENTITY_FLAG_FULLBRIGHT
            | WORLD_ENTITY_FLAG_TINT | WORLD_ENTITY_TINT_MASK;

    /**
     * Returns {@code true} when {@code flags} sets only defined {@code WorldEntityInstance.flags}
     * bits and sets no {@link #WORLD_ENTITY_TINT_MASK} bits without {@link #WORLD_ENTITY_FLAG_TINT}.
     */
    public static boolean isValidWorldEntityFlags(int flags) {
        return (flags & ~WORLD_ENTITY_FLAGS_MASK) == 0
            && ((flags & WORLD_ENTITY_FLAG_TINT) != 0 || (flags & WORLD_ENTITY_TINT_MASK) == 0);
    }

    /** Packs a canonical {@code 0xRRGGBBAA} color into {@code WorldEntityInstance.flags} tint bits (mirrors Blood {@code world_entity_tint}). */
    public static int packWorldEntityTint(int rgba) {
        int r = (rgba >>> 26) & 0x3F;
        int g = (rgba >>> 18) & 0x3F;
        int b = (rgba >>> 10) & 0x3F;
        int a = (rgba >>> 2) & 0x3F;
        return WORLD_ENTITY_FLAG_TINT | (r << WORLD_ENTITY_TINT_SHIFT) | (g << 14) | (b << 20) | (a << 26);
    }

    /**
     * Unpacks the 6-bit-per-channel RGBA tint from {@code WorldEntityInstance.flags} into
     * {@code 0xAARRGGBB} via bit replication ({@code 0 -> 0}, {@code 63 -> 255}), or returns
     * {@code 0xFFFFFFFF} when {@link #WORLD_ENTITY_FLAG_TINT} is unset.
     */
    public static int unpackWorldEntityTintArgb(int flags) {
        if ((flags & WORLD_ENTITY_FLAG_TINT) == 0) {
            return 0xFFFF_FFFF;
        }
        int r6 = (flags >>> WORLD_ENTITY_TINT_SHIFT) & 0x3F;
        int g6 = (flags >>> 14) & 0x3F;
        int b6 = (flags >>> 20) & 0x3F;
        int a6 = (flags >>> 26) & 0x3F;
        int r = (r6 << 2) | (r6 >>> 4);
        int g = (g6 << 2) | (g6 >>> 4);
        int b = (b6 << 2) | (b6 >>> 4);
        int a = (a6 << 2) | (a6 >>> 4);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }
    /** Maximum finite {@code WorldEntityInstance.scale}. */
    public static final float WORLD_ENTITY_MAX_SCALE = 64.0f;
    /** Fixed wire byte size of one {@code Gpu.world_entity_draw_ex} record ({@code 48} B instance + {@code 4} B preview handle). */
    public static final int WORLD_ENTITY_EX_INSTANCE_BYTES = WORLD_ENTITY_INSTANCE_BYTES + 4;
    /** Fixed header byte size of {@link #SYNC_OP_ENTITY_PREVIEW_INTERN} ({@code slot: u32, type_hash: u64, snbt_len: u32}). */
    public static final int ENTITY_PREVIEW_INTERN_HDR_BYTES = 16;
    /** Maximum UTF-8 byte length of {@code snbt} accepted by {@link #SYNC_OP_ENTITY_PREVIEW_INTERN}. */
    public static final int ENTITY_PREVIEW_SNBT_MAX_BYTES = PlayerOpsCodec.SNBT_MAX_BYTES;
    /** Maximum interned preview entity handles retained per mod slot. */
    public static final int ENTITY_PREVIEW_MAX_PER_SLOT = 256;
    /** Maximum interned preview entity handles retained globally across all mod slots. */
    public static final int ENTITY_PREVIEW_MAX_GLOBAL = 1_024;

    /** Returns {@code true} when {@code op} is a client-only {@link ClientVfxCodec} sync op. */
    public static boolean isClientSyncOp(int op) {
        return (op >= SYNC_OP_SPAWN_CLIENT_PARTICLE && op <= SYNC_OP_SET_CLIENT_PARTICLE_WIND)
            || (op >= SYNC_OP_WORLD_BLOCK_DRAW && op <= SYNC_OP_CLIENT_SOUND_EVENTS)
            || (op >= SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES && op <= SYNC_OP_WORLD_ENTITY_DRAW_EX)
            || op == SYNC_OP_RETARGET_BREAKING_OVERLAY
            || op == SYNC_OP_SET_BLOCK_QUADS
            || op == SYNC_OP_POSED_SPACE_RENDER_POSE
            || op == SYNC_OP_BLOCK_SCENE_BLOCK_EVENT;
    }

    /** Returns {@code true} when {@code op} is a common (client or server) {@link ClientVfxCodec} sync op. */
    public static boolean isCommonSyncOp(int op) {
        return (op >= SYNC_OP_HEIGHTMAP_Y && op <= SYNC_OP_ITEM_ATTRIBUTE_MODIFIER)
            || op == SYNC_OP_ENTITY_AGE_TICKS
            || op == SYNC_OP_HEIGHTMAP_Y_BATCH
            || op == SYNC_OP_ENTITY_PICK_RADIUS;
    }

    // ---- Gpu.spawn_client_particle flags (bits 0..2 match ServerEventCodec.PARTICLE_FLAG_*) ----

    public static final int PARTICLE_FLAG_ITEM = ServerEventCodec.PARTICLE_FLAG_ITEM;
    public static final int PARTICLE_FLAG_OVERRIDE_LIMITER = ServerEventCodec.PARTICLE_FLAG_FORCE;
    public static final int PARTICLE_FLAG_BLOCK = ServerEventCodec.PARTICLE_FLAG_BLOCK;
    public static final int PARTICLE_FLAG_TINT = 1 << 3;
    public static final int PARTICLE_FLAG_ALWAYS_SHOW = 1 << 4;
    public static final int PARTICLE_FLAG_WIND_COUPLED = 1 << 5;
    public static final int CLIENT_PARTICLE_FLAG_MASK =
        PARTICLE_FLAG_ITEM | PARTICLE_FLAG_OVERRIDE_LIMITER | PARTICLE_FLAG_BLOCK
            | PARTICLE_FLAG_TINT | PARTICLE_FLAG_ALWAYS_SHOW | PARTICLE_FLAG_WIND_COUPLED;
    public static final int CLIENT_PARTICLE_MAX_PER_TICK = 1024;
    public static final int SPAWN_CLIENT_PARTICLE_REQ_BYTES = 72;

    // ---- Gpu.set_weather_suppress (407) ----

    public static final int WEATHER_SUPPRESS_RAIN_RENDER = 1 << 0;
    public static final int WEATHER_SUPPRESS_SNOW_RENDER = 1 << 1;
    public static final int WEATHER_SUPPRESS_SPLASH_PARTICLES = 1 << 2;
    public static final int WEATHER_SUPPRESS_RAIN_SOUND = 1 << 3;
    public static final int WEATHER_SUPPRESS_VALID_MASK =
        WEATHER_SUPPRESS_RAIN_RENDER | WEATHER_SUPPRESS_SNOW_RENDER
            | WEATHER_SUPPRESS_SPLASH_PARTICLES | WEATHER_SUPPRESS_RAIN_SOUND;
    public static final int SET_WEATHER_SUPPRESS_SYNC_BYTES = 8;

    // ---- Gpu.set_weather_lean (420) ----

    public static final float WEATHER_LEAN_MAX = 0.75f;
    public static final int WEATHER_LEAN_TTL_TICKS = 10;
    public static final int SET_WEATHER_LEAN_SYNC_BYTES = 20;

    // ---- Gpu.set_sky_override (428) ----

    /** Sentinel {@code day_time} value meaning leave time of day un-overridden. */
    public static final long SKY_OVERRIDE_TIME_INHERIT = -1L;
    /** Sentinel {@code rain}/{@code thunder} value meaning leave that component un-overridden. */
    public static final float SKY_OVERRIDE_WEATHER_INHERIT = -1.0f;
    /** Wrap period for non-negative {@code day_time} ticks ({@code 8 * 24_000}, one full 8-phase lunar cycle). */
    public static final long SKY_OVERRIDE_DAY_TIME_PERIOD = 192_000L;
    /** Fixed sync-call payload length: {@code slot: u32, day_time: i64, rain: f32, thunder: f32}. */
    public static final int SET_SKY_OVERRIDE_SYNC_BYTES = 20;

    // ---- Gpu.set_particle_tint_rule (408) ----

    public static final int PARTICLE_TINT_CLEAR = 0;
    public static final int PARTICLE_TINT_FIXED_RGB = 1;
    public static final int PARTICLE_TINT_BIOME_WATER_LERP = 2;
    public static final int PARTICLE_TINT_MAX_RULES_PER_SLOT = 64;
    public static final int SET_PARTICLE_TINT_RULE_SYNC_BYTES = 24;

    // ---- Gpu.set_client_particle_wind (409) ----

    public static final int PARTICLE_WIND_FLAG_CLEAR_TRACKED = 1 << 0;
    public static final int PARTICLE_WIND_FLAG_CLEAR_ALL = 1 << 1;
    public static final int PARTICLE_WIND_FLAG_MASK =
        PARTICLE_WIND_FLAG_CLEAR_TRACKED | PARTICLE_WIND_FLAG_CLEAR_ALL;
    public static final int PARTICLE_WIND_MAX_TRACKED_PER_SLOT = 1024;
    public static final int PARTICLE_WIND_MAX_AGE_TICKS = 6000;
    public static final float PARTICLE_WIND_MAX_ACCEL = 16.0f;
    public static final float PARTICLE_WIND_MAX_SCALE = 16.0f;
    public static final int SET_CLIENT_PARTICLE_WIND_SYNC_BYTES = 20;

    // ---- Gpu.set_client_particle_wind_field (419) ----

    public static final int PARTICLE_WIND_FIELD_MAX_DIM = 32;
    public static final int PARTICLE_WIND_FIELD_MAX_CELL = 64;
    public static final int PARTICLE_WIND_FIELD_MAX_FLOATS =
        PARTICLE_WIND_FIELD_MAX_DIM * PARTICLE_WIND_FIELD_MAX_DIM * 2;
    public static final float PARTICLE_WIND_FIELD_MAX_FLOW = 4.0f;
    public static final int PARTICLE_WIND_FIELD_TTL_TICKS = 10;
    public static final int SET_CLIENT_PARTICLE_WIND_FIELD_SYNC_HDR_BYTES = 24;
    public static final int SET_CLIENT_PARTICLE_WIND_FIELD_SYNC_MAX_BYTES =
        SET_CLIENT_PARTICLE_WIND_FIELD_SYNC_HDR_BYTES + PARTICLE_WIND_FIELD_MAX_FLOATS * 4;

    // ---- Gpu.set_particle_filter / poll_intercepted_particles ----

    public static final int FILTER_MODE_OFF = 0;
    public static final int FILTER_MODE_SUPPRESS = 1;
    public static final int FILTER_MODE_INTERCEPT = 2;

    public static final int FILTER_SCOPE_ALL = 0;
    public static final int FILTER_SCOPE_ANIMATE_TICK = 1 << 0;
    public static final int FILTER_SCOPE_ENTITY_TICK = 1 << 1;
    public static final int FILTER_SCOPE_EXPLOSION = 1 << 2;
    public static final int FILTER_SCOPE_MASK =
        FILTER_SCOPE_ANIMATE_TICK | FILTER_SCOPE_ENTITY_TICK | FILTER_SCOPE_EXPLOSION;

    public static final int PARTICLE_SRC_OTHER = 0;
    public static final int PARTICLE_SRC_ANIMATE_TICK = 1;
    public static final int PARTICLE_SRC_ENTITY_TICK = 2;

    public static final int FILTER_MAX_HASHES = 128;
    public static final int INTERCEPT_RING_CAP = 256;
    public static final int INTERCEPT_POLL_MAX = 64;
    public static final int INTERCEPTED_PARTICLE_BYTES = 96;
    /** Bitmask of {@code PARTICLE_FLAG_*} bits stored in {@code InterceptedParticle} byte 45. */
    public static final int INTERCEPTED_PARTICLE_FLAG_MASK =
        PARTICLE_FLAG_OVERRIDE_LIMITER | PARTICLE_FLAG_ALWAYS_SHOW;

    // ---- WorldRead.heightmap_y ----

    public static final int HEIGHTMAP_WORLD_SURFACE = 0;
    public static final int HEIGHTMAP_OCEAN_FLOOR = 1;
    public static final int HEIGHTMAP_MOTION_BLOCKING = 2;
    public static final int HEIGHTMAP_MOTION_BLOCKING_NO_LEAVES = 3;
    /** Maximum {@code (x, z)} columns per {@link #SYNC_OP_HEIGHTMAP_Y_BATCH} call. */
    public static final int HEIGHTMAP_Y_BATCH_MAX = 256;
    /** Request header byte length for {@link #SYNC_OP_HEIGHTMAP_Y_BATCH} ({@code dim: i32, kind: u8, pad: u8[3], count: u32}). */
    public static final int HEIGHTMAP_Y_BATCH_HDR_BYTES = 12;
    /** Per-column response byte length for {@link #SYNC_OP_HEIGHTMAP_Y_BATCH} ({@code present: u8, y: i32}). */
    public static final int HEIGHTMAP_Y_BATCH_RESP_ENTRY_BYTES = 5;

    // ---- WorldRead.biome_climate_at ----

    public static final int PRECIP_NONE = 0;
    public static final int PRECIP_RAIN = 1;
    public static final int PRECIP_SNOW = 2;

    public static final int CLIMATE_FLAG_WARM_ENOUGH_TO_RAIN = 1 << 0;
    public static final int CLIMATE_FLAG_HAS_PRECIPITATION = 1 << 1;
    public static final int CLIMATE_FLAG_IS_RAINING_AT = 1 << 2;
    public static final int CLIMATE_FLAG_CAN_HAVE_WEATHER = 1 << 3;
    public static final int CLIMATE_FLAG_BLENDED_TINTS = 1 << 4;
    public static final int BIOME_CLIMATE_BYTES = 40;

    // ---- WorldRead.entity_visual_meta ----

    public static final int ENTITY_VISUAL_META_BYTES = 16;

    // ---- WorldRead.item_attribute_modifier ----

    /** Slot wildcard matching any {@code EquipmentSlotGroup} entry. */
    public static final int ITEM_ATTR_SLOT_ANY = 255;

    // ---- WorldRead.client_damage_events ----

    public static final int CLIENT_DMG_KIND_HURT_CLIENT = 1;
    public static final int CLIENT_DMG_KIND_DAMAGE_EVENT = 2;

    public static final int CLIENT_DMG_FLAG_TARGET_LIVING = 1 << 0;
    public static final int CLIENT_DMG_FLAG_TARGET_ALIVE = 1 << 1;
    public static final int CLIENT_DMG_FLAG_ATTACKER_LIVING = 1 << 2;
    public static final int CLIENT_DMG_FLAG_DIRECT = 1 << 3;
    public static final int CLIENT_DMG_FLAG_PROJECTILE = 1 << 4;
    public static final int CLIENT_DMG_FLAG_HAS_WEAPON_DMG = 1 << 5;
    /** {@code ClientDamageEvent.flags} bit 6: finite {@code DamageSource.getSourcePosition()} retained for {@link #SYNC_OP_CLIENT_DAMAGE_SOURCE_POS}. */
    public static final int CLIENT_DMG_FLAG_SOURCE_POS = 1 << 6;

    public static final int CLIENT_DMG_RING_CAP = 128;
    public static final int CLIENT_DMG_POLL_MAX = 64;
    public static final int CLIENT_DMG_EVENT_BYTES = 104;

    // ---- WorldRead.client_block_events ----

    public static final int CLIENT_BLK_EV_ATTACK_START = 1;
    public static final int CLIENT_BLK_EV_LEAF_DECAY = 2;
    public static final int CLIENT_BLK_EV_DESTROY_LOCAL = 3;
    public static final int CLIENT_BLK_EV_PLACE_LOCAL = 4;

    public static final int CLIENT_BLK_FLAG_CREATIVE = 1 << 0;
    public static final int CLIENT_BLK_FLAG_SNEAKING = 1 << 1;

    public static final int CLIENT_BLK_RING_CAP = 256;
    public static final int CLIENT_BLK_POLL_MAX = 128;
    public static final int CLIENT_BLK_EVENT_BYTES = 32;

    // ---- WorldRead.client_entity_events ----

    /** Vanilla {@code EntityEvent.PROTECTED_FROM_DEATH} (totem of undying activation). */
    public static final int ENTITY_EVENT_TOTEM_USED = 35;

    public static final int CLIENT_ENT_RING_CAP = 256;
    public static final int CLIENT_ENT_POLL_MAX = 128;
    public static final int CLIENT_ENT_EVENT_BYTES = 24;
    /** Client ticks a demand-activated client event ring stays armed after its most recent read. */
    public static final int CLIENT_EVENT_RING_ARM_TICKS = 200;

    // ---- WorldRead.client_sound_events ----

    public static final int CLIENT_SND_RING_CAP = 256;
    public static final int CLIENT_SND_POLL_MAX = 64;
    public static final int CLIENT_SND_EVENT_BYTES = 56;

    /** Returns {@code true} when {@code flags} contains only valid, non-conflicting client-particle bits. */
    public static boolean isValidClientParticleFlags(int flags) {
        if ((flags & ~CLIENT_PARTICLE_FLAG_MASK) != 0) {
            return false;
        }
        int kindBits = flags & (PARTICLE_FLAG_ITEM | PARTICLE_FLAG_BLOCK | PARTICLE_FLAG_TINT);
        return (kindBits & (kindBits - 1)) == 0;
    }

    /** Returns {@code true} when {@code (particleHash, mode, mix)} is a valid particle tint rule. */
    public static boolean isValidParticleTintRule(long particleHash, int mode, float mix) {
        if (mode == PARTICLE_TINT_CLEAR) {
            return true;
        }
        if (particleHash == 0L || mode < PARTICLE_TINT_CLEAR || mode > PARTICLE_TINT_BIOME_WATER_LERP) {
            return false;
        }
        return Float.isFinite(mix) && mix >= 0.0f && mix <= 1.0f;
    }

    /** Returns {@code true} when all four {@code Gpu.set_weather_lean} components are finite. */
    public static boolean isValidWeatherLean(float rainX, float rainZ, float snowX, float snowZ) {
        return Float.isFinite(rainX) && Float.isFinite(rainZ)
            && Float.isFinite(snowX) && Float.isFinite(snowZ);
    }

    /** Clamps one finite weather-lean component to {@code [-WEATHER_LEAN_MAX, WEATHER_LEAN_MAX]} and normalizes {@code -0.0f}. */
    public static float clampWeatherLean(float v) {
        float c = Math.clamp(v, -WEATHER_LEAN_MAX, WEATHER_LEAN_MAX);
        return c == 0.0f ? 0.0f : c;
    }

    /** Returns {@code true} when {@code scale} is finite and in {@code [0.0, 10.0]}. */
    public static boolean isValidHurtTiltScale(float scale) {
        return Float.isFinite(scale) && scale >= HURT_TILT_MIN_SCALE && scale <= HURT_TILT_MAX_SCALE;
    }

    /** Returns {@code true} when {@code (scale, directional)} clears the calling slot's hurt-tilt override. */
    public static boolean isHurtTiltClear(float scale, boolean directional) {
        return scale == HURT_TILT_DEFAULT_SCALE && directional;
    }

    /** Returns {@code true} when both {@code Gpu.set_sky_override} weather components are finite. */
    public static boolean isValidSkyOverride(float rain, float thunder) {
        return Float.isFinite(rain) && Float.isFinite(thunder);
    }

    /**
     * Normalizes a {@code Gpu.set_sky_override} {@code day_time}: negative values become
     * {@link #SKY_OVERRIDE_TIME_INHERIT} ({@code -1L}), and non-negative values wrap modulo
     * {@link #SKY_OVERRIDE_DAY_TIME_PERIOD} ({@code 192_000L}) to preserve time of day and moon phase.
     */
    public static long normalizeSkyDayTime(long dayTime) {
        return dayTime < 0L ? SKY_OVERRIDE_TIME_INHERIT : (dayTime % SKY_OVERRIDE_DAY_TIME_PERIOD);
    }

    /**
     * Normalizes one finite {@code Gpu.set_sky_override} weather component: negative values become
     * {@link #SKY_OVERRIDE_WEATHER_INHERIT} ({@code -1.0f}), values above {@code 1.0f} clamp to
     * {@code 1.0f}, and {@code -0.0f} normalizes to {@code +0.0f}.
     */
    public static float normalizeSkyWeather(float v) {
        if (v < 0.0f) {
            return SKY_OVERRIDE_WEATHER_INHERIT;
        }
        if (v > 1.0f) {
            return 1.0f;
        }
        return v == 0.0f ? 0.0f : v;
    }

    /** Returns {@code true} when {@code (ax, ay, az, flags)} is a valid particle wind request. */
    public static boolean isValidParticleWind(float ax, float ay, float az, int flags) {
        return (flags & ~PARTICLE_WIND_FLAG_MASK) == 0
            && Float.isFinite(ax) && Math.abs(ax) <= PARTICLE_WIND_MAX_ACCEL
            && Float.isFinite(ay) && Math.abs(ay) <= PARTICLE_WIND_MAX_ACCEL
            && Float.isFinite(az) && Math.abs(az) <= PARTICLE_WIND_MAX_ACCEL;
    }

    /** Returns {@code true} when {@code (cell, nx, nz)} are valid non-empty wind-field dimensions. */
    public static boolean isValidParticleWindFieldDims(int cell, int nx, int nz) {
        return cell >= 1 && cell <= PARTICLE_WIND_FIELD_MAX_CELL
            && nx >= 1 && nx <= PARTICLE_WIND_FIELD_MAX_DIM
            && nz >= 1 && nz <= PARTICLE_WIND_FIELD_MAX_DIM;
    }

    /** Returns {@code true} when one wind-field flow component is finite and within {@code +-4.0}. */
    public static boolean isValidParticleWindFieldComponent(float v) {
        return Float.isFinite(v) && Math.abs(v) <= PARTICLE_WIND_FIELD_MAX_FLOW;
    }

    /**
     * Returns {@code true} when {@code (cell, nx, nz, flow)} is a valid
     * {@code Gpu.set_client_particle_wind_field} request. A {@code null} or empty {@code flow}
     * is valid and clears the calling mod's field.
     */
    public static boolean isValidParticleWindField(int cell, int nx, int nz, float[] flow) {
        if (flow == null || flow.length == 0) {
            return true;
        }
        if (!isValidParticleWindFieldDims(cell, nx, nz) || flow.length != nx * nz * 2) {
            return false;
        }
        for (int i = 0; i < flow.length; i++) {
            if (!isValidParticleWindFieldComponent(flow[i])) {
                return false;
            }
        }
        return true;
    }

    /**
     * Decodes the optional {@code f32} wind scale packed into {@code extra} for
     * {@link #PARTICLE_FLAG_WIND_COUPLED} ({@code 0} bits = {@code 1.0f}; fixed {@code 1.0f} when
     * {@link #PARTICLE_FLAG_ITEM} is set; high 32 bits when {@link #PARTICLE_FLAG_BLOCK} or
     * {@link #PARTICLE_FLAG_TINT} is set; low 32 bits otherwise).
     */
    public static float decodeWindScale(long extra, int flags) {
        if ((flags & PARTICLE_FLAG_ITEM) != 0) {
            return 1.0f;
        }
        int bits = (flags & (PARTICLE_FLAG_BLOCK | PARTICLE_FLAG_TINT)) != 0
            ? (int) (extra >>> 32)
            : (int) extra;
        if (bits == 0) {
            return 1.0f;
        }
        float s = Float.intBitsToFloat(bits);
        if (!Float.isFinite(s)) {
            return 1.0f;
        }
        return Math.clamp(s, -PARTICLE_WIND_MAX_SCALE, PARTICLE_WIND_MAX_SCALE);
    }

    // ---- Gpu.world_block_draw / block_scene_* / Ui.block_scene (414..418) ----

    public static final int WORLD_BLOCK_MAX_PER_FRAME = 4096;
    public static final int WORLD_BLOCK_INSTANCE_BYTES = 60;
    public static final int WORLD_BLOCK_CULL_MASK_ALL = 0x3F;
    public static final float BLOCK_SCENE_MAX_SCALE = 256.0f;

    public static final int WORLD_BLOCK_FULLBRIGHT = 1 << 0;
    public static final int WORLD_BLOCK_AUTO_LIGHT = 1 << 1;
    public static final int WORLD_BLOCK_BIOME_TINT = 1 << 2;
    public static final int WORLD_BLOCK_DEPTH_BIAS = 1 << 3;
    public static final int WORLD_BLOCK_NO_DEPTH = 1 << 4;
    public static final int WORLD_BLOCK_CLIP_UV_ADJUST = 1 << 5;
    public static final int WORLD_BLOCK_CLIP_UV_BOTTOM_UP = 1 << 6;
    public static final int WORLD_BLOCK_INCLUDE_FLUID = 1 << 7;
    public static final int WORLD_BLOCK_GRAYSCALE = 1 << 8;
    public static final int WORLD_BLOCK_FLAGS_MASK =
        WORLD_BLOCK_FULLBRIGHT | WORLD_BLOCK_AUTO_LIGHT | WORLD_BLOCK_BIOME_TINT
            | WORLD_BLOCK_DEPTH_BIAS | WORLD_BLOCK_NO_DEPTH
            | WORLD_BLOCK_CLIP_UV_ADJUST | WORLD_BLOCK_CLIP_UV_BOTTOM_UP
            | WORLD_BLOCK_INCLUDE_FLUID | WORLD_BLOCK_GRAYSCALE;

    public static final int BLOCK_SCENE_MAX_BLOCKS = 1_000_000;
    public static final int BLOCK_SCENE_MAX_PER_SLOT = 1024;
    public static final int BLOCK_SCENE_MAX_TOTAL_SCENES = 4096;
    public static final int BLOCK_SCENE_MAX_TOTAL_BLOCKS = 16_000_000;
    /** Internal memory guard on total section-storage bytes across all retained block scenes (256 MiB). */
    public static final long BLOCK_SCENE_MAX_TOTAL_SECTION_BYTES = 256L * 1024L * 1024L;
    /** Internal cap on retained {@code 16x16x16} sections per single block scene. */
    public static final int BLOCK_SCENE_MAX_SECTIONS_PER_SCENE = 8_192;
    /** Internal cap on retained {@code 16x16x16} sections across all block scenes. */
    public static final int BLOCK_SCENE_MAX_TOTAL_SECTIONS = 65_536;
    /** Internal cap on concurrent in-flight chunked {@code block_scene_upsert} staging entries. */
    public static final int BLOCK_SCENE_MAX_STAGING_ENTRIES = 64;
    /** Internal cap on total staged upload buffer bytes across concurrent {@code block_scene_upsert} streams (64 MiB). */
    public static final long BLOCK_SCENE_MAX_STAGING_BYTES = 64L * 1024L * 1024L;
    /** Internal TTL for abandoned partial {@code block_scene_upsert} staging uploads (15 seconds). */
    public static final long BLOCK_SCENE_STAGING_TTL_NANOS = 15_000_000_000L;
    public static final int BLOCK_SCENE_MAX_DRAWS_PER_FRAME = 256;
    public static final int BLOCK_SCENE_MAX_POSED_PER_FRAME = 4096;
    public static final int BLOCK_SCENE_POSE_BYTES = 80;
    public static final int BLOCK_SCENE_HOME_SYNC_BYTES = 20;
    public static final double BLOCK_SCENE_POSE_QUAT_EPS = 0.01;

    public static final int SCENE_POSE_PREPARE = 1 << 0;
    public static final int SCENE_POSE_ANCHORED = 1 << 1;
    public static final int SCENE_POSE_ANCHOR_TURN = 1 << 2;
    public static final int SCENE_POSE_NO_SHADOW = 1 << 3;
    /** Skip drawing block entities for this {@code BlockScenePose} (bit 4). */
    public static final int SCENE_POSE_NO_BLOCK_ENTITIES = 1 << 4;
    /** {@code InputWrite.block_scene_collide} flag: jump to the new pose without carrying or pushing entities (bit 5). */
    public static final int SCENE_POSE_TELEPORT = 1 << 5;
    /** {@code InputWrite.block_scene_collide} flag: keep the collider registered while letting entities pass through (bit 6). */
    public static final int SCENE_POSE_INTANGIBLE = 1 << 6;
    /** Valid flags for {@code Gpu.block_scene_draw_posed}; collide-only bits 5..6 and 7..31 are rejected fail-closed. */
    public static final int SCENE_POSE_FLAGS_MASK =
        SCENE_POSE_PREPARE | SCENE_POSE_ANCHORED | SCENE_POSE_ANCHOR_TURN | SCENE_POSE_NO_SHADOW
            | SCENE_POSE_NO_BLOCK_ENTITIES;
    /** Valid flags for {@code InputWrite.block_scene_collide} (same bit positions as {@code COLLIDER_POSE_*}). */
    public static final int SCENE_POSE_COLLIDE_FLAGS_MASK =
        SCENE_POSE_ANCHORED | SCENE_POSE_ANCHOR_TURN | SCENE_POSE_TELEPORT | SCENE_POSE_INTANGIBLE;
    public static final int UI_BLOCK_SCENE_MAX_PER_FRAME = 16;
    public static final int UI_BLOCK_SCENE_MAX_DIM = 512;
    public static final float UI_BLOCK_SCENE_MIN_ZOOM = 0.05f;
    public static final float UI_BLOCK_SCENE_MAX_ZOOM = 64.0f;
    public static final int SCENE_BLOCK_BYTES = 16;
    public static final int BLOCK_SCENE_UPSERT_SYNC_HDR_BYTES = 24;
    public static final int BLOCK_SCENE_DRAW_SYNC_BYTES = 56;
    public static final int BLOCK_SCENE_FREE_SYNC_BYTES = 8;
    public static final int UI_BLOCK_SCENE_SYNC_BYTES = 64;
    /** Explicit scene-local perspective camera payload size for {@link #SYNC_OP_UI_BLOCK_SCENE} ({@code Ui.block_scene_camera}). */
    public static final int UI_BLOCK_SCENE_CAM_SYNC_BYTES = 68;
    public static final float UI_BLOCK_SCENE_MIN_FOV = 10.0f;
    public static final float UI_BLOCK_SCENE_MAX_FOV = 140.0f;
    public static final float UI_BLOCK_SCENE_MAX_EYE = 65536.0f;

    public static final int SCENE_CULL_NEIGHBORS = 1 << 0;
    public static final int SCENE_BIOME_TINT = 1 << 1;
    public static final int SCENE_APPEND = 1 << 2;
    public static final int SCENE_NO_FLUID = 1 << 3;
    public static final int SCENE_AMBIENT_OCCLUSION = 1 << 4;
    public static final int SCENE_PATCH = 1 << 5;
    public static final int SCENE_UPSERT_FLAGS_MASK =
        SCENE_CULL_NEIGHBORS | SCENE_BIOME_TINT | SCENE_APPEND | SCENE_NO_FLUID | SCENE_AMBIENT_OCCLUSION
            | SCENE_PATCH;

    public static final int SCENE_DRAW_DEPTH_BIAS = 1 << 0;
    public static final int SCENE_DRAW_NO_DEPTH = 1 << 1;
    public static final int SCENE_DRAW_GRAYSCALE = 1 << 2;
    public static final int SCENE_DRAW_NO_DEPTH_WRITE = 1 << 3;
    public static final int SCENE_DRAW_ROTATE_CENTER = 1 << 4;
    public static final int SCENE_DRAW_FLAGS_MASK =
        SCENE_DRAW_DEPTH_BIAS | SCENE_DRAW_NO_DEPTH | SCENE_DRAW_GRAYSCALE
            | SCENE_DRAW_NO_DEPTH_WRITE | SCENE_DRAW_ROTATE_CENTER;

    public static final int UI_SCENE_ORTHO = 1 << 0;
    public static final int UI_SCENE_GRAYSCALE = 1 << 1;
    /** Save the isolated rendered GUI block scene color target via vanilla {@code Screenshot.grab}. */
    public static final int UI_SCENE_SAVE_SCREENSHOT = 1 << 2;
    /** Render retained scene-local block entities into the UI preview's color and depth target. */
    public static final int UI_SCENE_BLOCK_ENTITIES = 1 << 3;
    public static final int UI_SCENE_FLAGS_MASK =
        UI_SCENE_ORTHO | UI_SCENE_GRAYSCALE | UI_SCENE_SAVE_SCREENSHOT | UI_SCENE_BLOCK_ENTITIES;
    public static final int UI_SCENE_CAMERA_FLAGS_MASK =
        UI_SCENE_GRAYSCALE | UI_SCENE_SAVE_SCREENSHOT | UI_SCENE_BLOCK_ENTITIES;
    /** Maximum framebuffer width or height (in pixels) accepted for {@link #UI_SCENE_SAVE_SCREENSHOT}. */
    public static final int UI_BLOCK_SCENE_SCREENSHOT_MAX_PX = 2048;
    /** Minimum cooldown (1 second) between accepted {@link #UI_SCENE_SAVE_SCREENSHOT} requests. */
    public static final long UI_BLOCK_SCENE_SCREENSHOT_COOLDOWN_NS = 1_000_000_000L;
    /** Maximum age (1 second) of a user mouse/key press authorizing {@link #UI_SCENE_SAVE_SCREENSHOT}. */
    public static final long UI_BLOCK_SCENE_SCREENSHOT_GESTURE_WINDOW_NS = 1_000_000_000L;
    /** Maximum retained block entities submitted for a single UI block-scene preview. */
    public static final int UI_BLOCK_SCENE_BE_MAX_PER_PREVIEW = 512;
    /** Maximum retained block entities submitted across all UI block-scene previews in one frame. */
    public static final int UI_BLOCK_SCENE_BE_MAX_PER_FRAME = 1024;

    /** Returns {@code true} when {@code flags} is a valid {@code WORLD_BLOCK_*} combination. */
    public static boolean isValidWorldBlockFlags(int flags) {
        if ((flags & ~WORLD_BLOCK_FLAGS_MASK) != 0) return false;
        int both = WORLD_BLOCK_CLIP_UV_ADJUST | WORLD_BLOCK_CLIP_UV_BOTTOM_UP;
        return (flags & both) != both;
    }

    /** Returns {@code true} when {@code flags} is a valid {@code SCENE_*} upsert combination. */
    public static boolean isValidSceneUpsertFlags(int flags) {
        if ((flags & ~SCENE_UPSERT_FLAGS_MASK) != 0) return false;
        int both = SCENE_APPEND | SCENE_PATCH;
        return (flags & both) != both;
    }

    /** Returns {@code true} when {@code flags} and {@code anchorBits} form a valid {@code SCENE_POSE_*} combination. */
    public static boolean isValidScenePoseFlags(int flags, long anchorBits) {
        if ((flags & ~SCENE_POSE_FLAGS_MASK) != 0) return false;
        boolean anchored = (flags & SCENE_POSE_ANCHORED) != 0;
        if ((flags & SCENE_POSE_ANCHOR_TURN) != 0 && !anchored) return false;
        return !anchored || anchorBits != 0L;
    }

    /** Returns {@code true} when {@code (qx, qy, qz, qw)} is finite and {@code |lenSq - 1| <= 0.01}. */
    public static boolean isValidUnitQuaternion(float qx, float qy, float qz, float qw) {
        if (!Float.isFinite(qx) || !Float.isFinite(qy) || !Float.isFinite(qz) || !Float.isFinite(qw)) {
            return false;
        }
        double dx = qx;
        double dy = qy;
        double dz = qz;
        double dw = qw;
        double lenSq = dx * dx + dy * dy + dz * dz + dw * dw;
        return Double.isFinite(lenSq) && Math.abs(lenSq - 1.0) <= BLOCK_SCENE_POSE_QUAT_EPS;
    }

    /** Returns {@code true} when {@code (sx, sy, sz)} are finite and in {@code [0, BLOCK_SCENE_MAX_SCALE]}. */
    public static boolean isValidBlockSceneScale(float sx, float sy, float sz) {
        return Float.isFinite(sx) && sx >= 0.0f && sx <= BLOCK_SCENE_MAX_SCALE
            && Float.isFinite(sy) && sy >= 0.0f && sy <= BLOCK_SCENE_MAX_SCALE
            && Float.isFinite(sz) && sz >= 0.0f && sz <= BLOCK_SCENE_MAX_SCALE;
    }

    /** Converts {@code 0xRRGGBBAA} to {@code 0xAARRGGBB}. */
    public static int rgbaToArgb(int rgba) {
        return ((rgba & 0xFF) << 24) | ((rgba >>> 8) & 0x00FF_FFFF);
    }

    /** Converts {@code 0xAARRGGBB} to {@code 0xRRGGBBAA}. */
    public static int argbToRgba(int argb) {
        return ((argb & 0x00FF_FFFF) << 8) | ((argb >>> 24) & 0xFF);
    }

    /** Encodes a 40-byte {@code BiomeClimate} record into {@code dst[off..off+40]}. */
    public static void encodeBiomeClimate(
        byte[] dst,
        int off,
        int precip,
        int flags,
        float baseTemp,
        int seaLevel,
        int waterRgb,
        int foliageRgb,
        int grassRgb,
        int dryFoliageRgb,
        long biomeHash
    ) {
        dst[off] = (byte) precip;
        dst[off + 1] = (byte) flags;
        dst[off + 2] = 0;
        dst[off + 3] = 0;
        float safeTemp = Float.isFinite(baseTemp) ? baseTemp : 0.0f;
        PlayerOpsCodec.putLe32(dst, off + 4, Float.floatToRawIntBits(safeTemp));
        PlayerOpsCodec.putLe32(dst, off + 8, seaLevel);
        PlayerOpsCodec.putLe32(dst, off + 12, waterRgb & 0x00FF_FFFF);
        PlayerOpsCodec.putLe32(dst, off + 16, foliageRgb & 0x00FF_FFFF);
        PlayerOpsCodec.putLe32(dst, off + 20, grassRgb & 0x00FF_FFFF);
        PlayerOpsCodec.putLe32(dst, off + 24, dryFoliageRgb & 0x00FF_FFFF);
        PlayerOpsCodec.putLe32(dst, off + 28, 0);
        PlayerOpsCodec.putLe64(dst, off + 32, biomeHash);
    }

    /** Encodes a 32-byte {@code ClientBlockEvent} record into {@code dst[off..off+32]}. */
    public static void encodeClientBlockEvent(
        byte[] dst,
        int off,
        long seq,
        int dim,
        int x,
        int y,
        int z,
        int stateId,
        int kind,
        int face,
        int flags
    ) {
        PlayerOpsCodec.putLe64(dst, off, seq);
        PlayerOpsCodec.putLe32(dst, off + 8, dim);
        PlayerOpsCodec.putLe32(dst, off + 12, x);
        PlayerOpsCodec.putLe32(dst, off + 16, y);
        PlayerOpsCodec.putLe32(dst, off + 20, z);
        PlayerOpsCodec.putLe32(dst, off + 24, stateId);
        dst[off + 28] = (byte) kind;
        dst[off + 29] = (byte) face;
        dst[off + 30] = (byte) (flags & 0xFF);
        dst[off + 31] = (byte) ((flags >>> 8) & 0xFF);
    }

    /** Encodes a 24-byte {@code ClientEntityEvent} record into {@code dst[off..off+24]}. */
    public static void encodeClientEntityEvent(byte[] dst, int off, long seq, long entityId, int eventId) {
        PlayerOpsCodec.putLe64(dst, off, seq);
        PlayerOpsCodec.putLe64(dst, off + 8, entityId);
        dst[off + 16] = (byte) (eventId & 0xFF);
        dst[off + 17] = 0;
        dst[off + 18] = 0;
        dst[off + 19] = 0;
        PlayerOpsCodec.putLe32(dst, off + 20, 0);
    }

    /**
     * Encodes a 56-byte {@code ClientSoundEvent} record into {@code dst[off..off+56]},
     * sanitizing any non-finite coordinate, volume, or pitch to {@code 0.0}.
     */
    public static void encodeClientSoundEvent(
        byte[] dst,
        int off,
        long seq,
        long soundHash,
        int category,
        double x,
        double y,
        double z,
        float volume,
        float pitch
    ) {
        PlayerOpsCodec.putLe64(dst, off, seq);
        PlayerOpsCodec.putLe64(dst, off + 8, soundHash);
        PlayerOpsCodec.putLe64(dst, off + 16, Double.doubleToRawLongBits(Double.isFinite(x) ? x : 0.0));
        PlayerOpsCodec.putLe64(dst, off + 24, Double.doubleToRawLongBits(Double.isFinite(y) ? y : 0.0));
        PlayerOpsCodec.putLe64(dst, off + 32, Double.doubleToRawLongBits(Double.isFinite(z) ? z : 0.0));
        PlayerOpsCodec.putLe32(dst, off + 40, Float.floatToRawIntBits(Float.isFinite(volume) ? volume : 0.0f));
        PlayerOpsCodec.putLe32(dst, off + 44, Float.floatToRawIntBits(Float.isFinite(pitch) ? pitch : 0.0f));
        dst[off + 48] = (byte) (category & 0xFF);
        dst[off + 49] = 0;
        dst[off + 50] = 0;
        dst[off + 51] = 0;
        PlayerOpsCodec.putLe32(dst, off + 52, 0);
    }

    /**
     * Encodes a 48-byte {@code ClientExplosion} record into {@code dst[off..off+48]},
     * sanitizing non-finite coordinates or radius to {@code 0.0} and clamping negative
     * {@code radius}/{@code blockCount} to {@code 0}.
     */
    public static void encodeClientExplosion(
        byte[] dst,
        int off,
        long seq,
        double x,
        double y,
        double z,
        float radius,
        int blockCount,
        long particleHash
    ) {
        PlayerOpsCodec.putLe64(dst, off, seq);
        PlayerOpsCodec.putLe64(dst, off + 8, Double.doubleToRawLongBits(Double.isFinite(x) ? x : 0.0));
        PlayerOpsCodec.putLe64(dst, off + 16, Double.doubleToRawLongBits(Double.isFinite(y) ? y : 0.0));
        PlayerOpsCodec.putLe64(dst, off + 24, Double.doubleToRawLongBits(Double.isFinite(z) ? z : 0.0));
        float safeR = (Float.isFinite(radius) && radius > 0.0f) ? radius : 0.0f;
        PlayerOpsCodec.putLe32(dst, off + 32, Float.floatToRawIntBits(safeR));
        PlayerOpsCodec.putLe32(dst, off + 36, Math.max(0, blockCount));
        PlayerOpsCodec.putLe64(dst, off + 40, particleHash);
    }
}
