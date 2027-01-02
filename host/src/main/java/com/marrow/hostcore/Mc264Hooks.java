package com.marrow.hostcore;

import com.marrow.hostcore.ClassFileHooker.Arg;
import com.marrow.hostcore.ClassFileHooker.Hook;
import com.marrow.hostcore.ClassFileHooker.InvokeMatch;
import java.lang.classfile.ClassHierarchyResolver;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Declarative JDK 25 {@link ClassFileHooker} hook table for unobfuscated Minecraft {@code 26.4.1}.
 *
 * <p>Every hook targets a verified {@code 26.4.1} signature directly with zero {@code MVMAP},
 * zero reflection, and zero manual {@code StackMapTable} rewriting. All hooks forward into the
 * typed static entrypoints on {@code com.marrow.mc264.Mc264Adapter}, client-only helpers
 * such as {@code com.marrow.mc264.CreativeTabPages}, or bootstrap-visible
 * {@code com.marrow.bridge.MarrowBridge} helpers ({@code wrapPackSources},
 * {@code clampTooltipScreenWidth}, {@code clampToastRightX}).
 */
public final class Mc264Hooks {

    public static final String ADAPTER = "com/marrow/mc264/Mc264Adapter";
    public static final String CREATIVE_TAB_PAGES = "com/marrow/mc264/CreativeTabPages";
    public static final String SCREEN_TEXT = "com/marrow/mc264/Mc264ScreenText";
    public static final String CONTAINER_SCREEN = "com/marrow/mc264/Mc264ContainerScreen";
    public static final String HUD_PHASES = "com/marrow/mc264/Mc264HudPhases";
    public static final String DETACHED_CAM = "com/marrow/mc264/Mc264DetachedCamera";
    public static final String CAMERA_OPS = "com/marrow/mc264/Mc264CameraOps";
    public static final String ITEM_TOOLTIPS = "com/marrow/mc264/Mc264ItemTooltips";
    public static final String DEBUG_SCREEN = "com/marrow/mc264/Mc264DebugScreen";
    public static final String SCREENSHOT_CLIPBOARD = "com/marrow/mc264/Mc264ScreenshotClipboard";
    public static final String CONTAINER_SCREEN_ACCESS = "com/marrow/hostcore/ContainerScreenAccess";
    public static final String CREATIVE_SCREEN_ACCESS = "com/marrow/hostcore/CreativeScreenAccess";
    public static final String SLOT_WRAPPER_ACCESS = "com/marrow/hostcore/SlotWrapperAccess";
    public static final String PLAYER_TAB_ACCESS = "com/marrow/hostcore/PlayerTabAccess";
    public static final String LOCAL_SKIN_ACCESS = "com/marrow/hostcore/LocalSkinAccess";
    public static final String ENTITY_RENDER_STATE_ACCESS = "com/marrow/hostcore/EntityRenderStateAccess";
    public static final String ENTITY_POSE = "com/marrow/mc264/Mc264EntityPose";
    public static final String ENTITY_GLOW = "com/marrow/mc264/Mc264EntityGlow";
    public static final String ENTITY_TEXTURES = "com/marrow/mc264/Mc264EntityTextures";
    public static final String BANNER_CLOTH = "com/marrow/mc264/Mc264BannerCloth";
    public static final String BLOCK_ENTITY_POSE = "com/marrow/mc264/Mc264BlockEntityPose";
    public static final String WEARABLES = "com/marrow/mc264/Mc264Wearables";
    public static final String HELD_ITEM_TINT = "com/marrow/mc264/Mc264HeldItemTint";
    public static final String SLOT_TINT = "com/marrow/mc264/Mc264SlotTint";
    public static final String ITEM_MARKS = "com/marrow/mc264/Mc264ItemMarks";
    public static final String ATTRIBUTES = "com/marrow/mc264/Mc264Attributes";
    public static final String BLOCK_EXTRAS = "com/marrow/mc264/Mc264BlockExtras";
    public static final String FLOWER_POTS = "com/marrow/mc264/Mc264FlowerPots";
    public static final String COLLISION_POLICY = "com/marrow/mc264/Mc264CollisionPolicy";
    public static final String VIRTUAL_REDSTONE = "com/marrow/mc264/Mc264VirtualRedstone";
    public static final String BLOCK_LIFECYCLE = "com/marrow/mc264/Mc264BlockLifecycle";
    public static final String ENTITY_CARRIER = "com/marrow/mc264/Mc264EntityCarrier";
    public static final String BLOCK_COLLIDER = "com/marrow/mc264/Mc264BlockCollider";
    public static final String POSED_SPACE_REGISTRY = "com/marrow/mc264/Mc264PosedSpaceRegistry";
    public static final String ENTITY_CARRIER_CLIENT = "com/marrow/mc264/Mc264EntityCarrierClient";
    public static final String CREAKING_HEART = "com/marrow/mc264/Mc264CreakingHeart";
    public static final String CONCENTRIC_RINGS_SOURCE = "com/marrow/mc264/MarrowConcentricRingsSource";
    public static final String BLOCK_TINTS_CLIENT = "com/marrow/mc264/Mc264BlockTintsClient";
    public static final String TRIM_MATERIAL_ICONS_CLIENT = "com/marrow/mc264/Mc264TrimMaterialIconsClient";
    public static final String PLANT_SUPPORT = "com/marrow/mc264/Mc264PlantSupport";
    public static final String REDSTONE_WIRE = "com/marrow/mc264/Mc264RedstoneWire";
    public static final String BLOCK_ENTITY_NBT = "com/marrow/mc264/Mc264BlockEntityNbt";
    public static final String FLUIDS_CLIENT = "com/marrow/mc264/Mc264FluidsClient";
    public static final String MOUNT_SCREEN_ACCESS = "com/marrow/hostcore/MountScreenAccess";
    public static final String KEYBINDS = "com/marrow/mc264/Mc264Keybinds";
    public static final String OPTIONS_ACCESS = "com/marrow/hostcore/OptionsAccess";
    public static final String SCREEN_HOOKS = "com/marrow/mc264/Mc264ScreenHooks";
    public static final String SCREEN_OFFSET = "com/marrow/mc264/Mc264ScreenOffset";
    public static final String CHAT_POLICY = "com/marrow/mc264/Mc264ChatPolicy";
    public static final String EMI_MENU = "com/marrow/mc264/Mc264EmiMenu";
    public static final String SCREEN_ACCESS = "com/marrow/hostcore/ScreenAccess";
    public static final String OPTIONS_SUB_SCREEN_ACCESS = "com/marrow/hostcore/OptionsSubScreenAccess";
    public static final String WORLD_IDENTITY_CLIENT = "com/marrow/mc264/Mc264WorldIdentityClient";
    public static final String BLOCK_APPEARANCE = "com/marrow/mc264/Mc264BlockAppearance";
    public static final String MIMIC_MODELS = "com/marrow/mc264/Mc264MimicModels";
    public static final String HIDDEN_BLOCKS = "com/marrow/mc264/Mc264HiddenBlocks";
    public static final String SEAM_MASK = "com/marrow/mc264/Mc264SeamMask";
    public static final String ENTITY_ITEM_RENDERER = "com/marrow/mc264/Mc264EntityItemRenderer";
    public static final String PATTERNED_RENDERER = "com/marrow/mc264/Mc264PatternedRenderer";
    public static final String COMPONENT_NBT_PROPERTY = "com/marrow/mc264/Mc264ComponentNbtProperty";
    public static final String ARMOR_LAYERS = "com/marrow/mc264/Mc264ArmorLayers";
    public static final String TERRAIN_MATERIAL = "com/marrow/mc264/TerrainMaterialClassifier";
    public static final String TERRAIN_SUBDIV = "com/marrow/mc264/TerrainStrandSubdivider";
    public static final String BRIDGE = "com/marrow/bridge/MarrowBridge";
    public static final String AGENT_BOOT = "com/marrow/hostcore/HostCoreAgent$Boot";
    public static final String ENTITY_MOVES = "com/marrow/mc264/EntityMoves";
    public static final String BULK_NET = "com/marrow/mc264/Mc264BulkNet";
    public static final String WORLD_QUERY = "com/marrow/mc264/Mc264WorldQuery";
    public static final String WORLDGEN_ADDITIONS = "com/marrow/mc264/Mc264WorldgenAdditions";
    public static final String BIOME_REGIONS = "com/marrow/mc264/Mc264BiomeRegions";
    public static final String MATERIAL_RULES = "com/marrow/mc264/Mc264MaterialRules";
    public static final String BIOME_MODIFIERS = "com/marrow/mc264/Mc264BiomeModifiers";
    public static final String BLOCK_POLISH = "com/marrow/mc264/Mc264BlockPolish";
    public static final String BEACON_EFFECTS = "com/marrow/mc264/Mc264BeaconEffects";
    public static final String BEACON_EFFECTS_CLIENT = "com/marrow/mc264/Mc264BeaconEffectsClient";
    public static final String TOOL_CHANGES = "com/marrow/mc264/Mc264ToolChanges";
    public static final String STAGED_CHUNK_GEN = "com/marrow/mc264/Mc264StagedChunkGen";
    public static final String STRUCTURE_EXCLUSIONS = "com/marrow/mc264/Mc264StructureExclusions";
    public static final String WORLD_SPAWN = "com/marrow/mc264/Mc264WorldSpawn";
    public static final String WORLDGEN_REMOVALS = "com/marrow/mc264/Mc264WorldgenRemovals";
    public static final String PARTICLES = "com/marrow/mc264/Mc264Particles";
    public static final String REGISTRY_SWAP = "com/marrow/mc264/Mc264RegistrySwap";
    public static final String CLIENT_REGISTRY_SWAP = "com/marrow/mc264/Mc264ClientRegistrySwap";
    public static final String PACK_SYNC_CLIENT = "com/marrow/mc264/Mc264PackSyncClient";
    public static final String CLIENT_COMMANDS = "com/marrow/mc264/Mc264ClientCommands";
    public static final String BRIGADIER = "com/marrow/mc264/Mc264Brigadier";
    public static final String IFACE_REGISTRY_RESET = "com/marrow/bridge/MarrowRegistryReset";
    public static final String IFACE_ID_MAPPER_RESET = "com/marrow/bridge/MarrowIdMapperReset";
    public static final String IFACE_LIST_RESET = "com/marrow/bridge/MarrowListReset";
    public static final String IFACE_COMPONENT_BIND_TRACKED = "com/marrow/bridge/MarrowComponentBindTracked";
    public static final String IFACE_STAT_TYPE_RESET = "com/marrow/bridge/MarrowStatTypeReset";
    public static final String CREATIVE_RESET = "com/marrow/bridge/MarrowCreativeReset";
    public static final String PLAYER_OPS = "com/marrow/mc264/Mc264PlayerOps";
    public static final String STACK_CLICKS = "com/marrow/mc264/Mc264StackClicks";
    public static final String IFACE_FOOD_DATA_ACCESS = "com/marrow/bridge/MarrowFoodDataAccess";
    public static final String IFACE_TADPOLE_ACCESS = "com/marrow/bridge/MarrowTadpoleAccess";
    public static final String IFACE_ARMADILLO_ACCESS = "com/marrow/bridge/MarrowArmadilloAccess";
    public static final String IFACE_CAMPFIRE_ACCESS = "com/marrow/bridge/MarrowCampfireAccess";
    public static final String IFACE_TRIAL_SPAWNER_STATE_DATA_ACCESS =
        "com/marrow/bridge/MarrowTrialSpawnerStateDataAccess";
    public static final String IFACE_VILLAGER_ACCESS = "com/marrow/bridge/MarrowVillagerAccess";
    public static final String IFACE_ZOMBIE_VILLAGER_ACCESS = "com/marrow/bridge/MarrowZombieVillagerAccess";
    public static final String IFACE_MOB_EFFECT_INSTANCE_ACCESS = "com/marrow/bridge/MarrowMobEffectInstanceAccess";
    public static final String ITEM_COMPONENTS = "com/marrow/mc264/Mc264ItemComponents";
    public static final String WEAPON_AMMO_RULES = "com/marrow/mc264/Mc264WeaponAmmoRules";
    public static final String XP_ORB_BRIDGE = "com/marrow/mc264/Mc264XpOrbBridge";
    public static final String IFACE_XP_ORB_ACCESS = "com/marrow/bridge/MarrowXpOrbAccess";
    public static final String IFACE_FISHING_HOOK_ACCESS = "com/marrow/bridge/MarrowFishingHookAccess";
    public static final String IFACE_PLAYER_SLEEP_ACCESS = "com/marrow/bridge/MarrowPlayerSleepAccess";
    public static final String ITEM_ENTITY_ACCESS = "com/marrow/mc264/ItemEntityAccess";
    public static final String BASE_SPAWNER_ACCESS = "com/marrow/mc264/BaseSpawnerAccess";
    public static final String IFACE_PALETTED_CONTAINER_ACCESS = "com/marrow/bridge/MarrowPalettedContainerAccess";
    public static final String IFACE_BLOCK_STATE_LIGHT_ACCESS = "com/marrow/bridge/MarrowBlockStateLightAccess";
    public static final String ITEM_DISPLAY = "com/marrow/mc264/Mc264ItemDisplay";
    public static final String CREATIVE_VARIANTS = "com/marrow/mc264/Mc264CreativeVariants";
    public static final String WORKER_PRIORITY = "com/marrow/hostcore/WorkerPriority";
    public static final String CREATIVE_PREWARM = "com/marrow/mc264/Mc264CreativePrewarm";
    public static final String CREATIVE_TAB_ACCESS = "com/marrow/mc264/CreativeModeTabAccess";
    public static final String SPAWN_HOOKS = "com/marrow/mc264/Mc264SpawnHooks";
    public static final String ENTITY_TRAITS = "com/marrow/mc264/Mc264EntityTraits";
    public static final String ENTITY_TRAITS_CLIENT = "com/marrow/mc264/Mc264EntityTraitsClient";
    public static final String ENTITY_CONTROL = "com/marrow/mc264/Mc264EntityControl";
    public static final String ENTITY_BASES = "com/marrow/mc264/Mc264EntityBases";
    public static final String INDUSTRY_OPS = "com/marrow/mc264/Mc264IndustryOps";
    public static final String PROXIED_BLOCK_ACTS = "com/marrow/mc264/Mc264ProxiedBlockActs";
    public static final String PROJECTILES = "com/marrow/mc264/Mc264Projectiles";
    public static final String CUSTOM_BREWING = "com/marrow/mc264/MarrowCustomBrewingRecipe";
    public static final String RECIPE_CONDITIONS = "com/marrow/mc264/MarrowRecipeConditions";
    public static final String RECIPE_FILTER = "com/marrow/mc264/Mc264RecipeFilter";
    public static final String EXACT_SHAPED_RECIPE = "com/marrow/mc264/MarrowExactShapedRecipe";
    public static final String IFACE_CRAFTING_INPUT_ACCESS = "com/marrow/bridge/MarrowCraftingInputAccess";
    public static final String GAME_RULES = "com/marrow/mc264/Mc264GameRules";
    public static final String PICKUP_ANVIL = "com/marrow/mc264/Mc264PickupAnvil";
    public static final String SERVER_POLICY = "com/marrow/mc264/Mc264ServerPolicy";
    public static final String SKULLS_CLIENT = "com/marrow/mc264/Mc264SkullsClient";
    public static final String CHESTS_CLIENT = "com/marrow/mc264/Mc264ChestsClient";
    public static final String LARGE_CONTAINER_SCREEN = "com/marrow/mc264/MarrowLargeContainerScreen";
    public static final String BLOCK_ENTITY_RENDER_STATE_ACCESS = "com/marrow/mc264/BlockEntityRenderStateAccess";
    public static final String BLOCK_OPS = "com/marrow/mc264/Mc264BlockOps";
    public static final String BLOCK_OPS_CLIENT = "com/marrow/mc264/Mc264BlockOpsClient";
    public static final String TOOLTIP_BRIDGE = "com/marrow/mc264/Mc264TooltipBridge";
    public static final String GUI_GRAPHICS_TOOLTIP_ACCESS = "com/marrow/hostcore/GuiGraphicsTooltipAccess";
    public static final String CLIENT_TEXT_TOOLTIP_ACCESS = "com/marrow/mc264/ClientTextTooltipAccess";
    public static final String CLS_CLIENT_TEXT_TOOLTIP = "net/minecraft/client/gui/screens/inventory/tooltip/ClientTextTooltip";
    public static final String GUI_GRAPHICS_BLIT_ACCESS = "com/marrow/mc264/GuiGraphicsBlitAccess";
    public static final String LECTERN = "com/marrow/mc264/Mc264Lectern";
    public static final String LECTERN_ACCESS = "com/marrow/mc264/LecternAccess";
    public static final String LIVING_ENTITY_SOUND_ACCESS = "com/marrow/mc264/LivingEntitySoundAccess";
    public static final String LIVING_ENTITY_USE_ITEM_ACCESS = "com/marrow/mc264/LivingEntityUseItemAccess";
    public static final String HORSE_INVENTORY_ACCESS = "com/marrow/mc264/HorseInventoryAccess";
    public static final String ABSTRACT_VILLAGER_OFFERS_ACCESS = "com/marrow/mc264/AbstractVillagerOffersAccess";
    public static final String ITEM_DISPLAY_ACCESS = "com/marrow/mc264/ItemDisplayAccess";
    public static final String BLOCK_DISPLAY_ACCESS = "com/marrow/mc264/BlockDisplayAccess";
    public static final String TEXT_DISPLAY_ACCESS = "com/marrow/mc264/TextDisplayAccess";
    public static final String TRAPDOOR_ACCESS = "com/marrow/mc264/TrapDoorAccess";
    public static final String FIRE_BLOCK_ACCESS = "com/marrow/mc264/FireBlockAccess";
    public static final String SERVER_GAME_NET_ACCESS = "com/marrow/mc264/ServerGameNetAccess";
    public static final String PLAYER_LIST_ACCESS = "com/marrow/mc264/PlayerListAccess";
    public static final String PLAYER_ADVANCEMENTS_ACCESS = "com/marrow/mc264/PlayerAdvancementsAccess";
    public static final String HELD_CANVAS = "com/marrow/mc264/Mc264HeldCanvas";
    public static final String CLIENT_VOICES = "com/marrow/mc264/Mc264ClientVoices";
    private static final String CLIENT_PROTOCOL = "com/marrow/mc264/Mc264ClientProtocol";
    private static final String CLIENT_DIG = "com/marrow/mc264/Mc264ClientDig";
    private static final String CLIENT_DIG_ACCESS = "com/marrow/mc264/ClientDigAccess";
    public static final String ANVIL_SCREEN_ACCESS = "com/marrow/mc264/AnvilScreenAccess";
    public static final String MERCHANT_SCREEN_ACCESS = "com/marrow/mc264/MerchantScreenAccess";
    public static final String CHAT_SCREEN_ACCESS = "com/marrow/mc264/ChatScreenAccess";
    public static final String EDIT_BOX_ACCESS = "com/marrow/mc264/EditBoxAccess";
    public static final String MULTI_LINE_EDIT_BOX_ACCESS = "com/marrow/mc264/MultiLineEditBoxAccess";
    public static final String MUSIC_MANAGER_ACCESS = "com/marrow/mc264/MusicManagerAccess";
    public static final String SOUND_MANAGER_ACCESS = "com/marrow/mc264/SoundManagerAccess";
    public static final String SOUND_ENGINE_ACCESS = "com/marrow/mc264/SoundEngineAccess";
    public static final String HUD_TITLE_ACCESS = "com/marrow/mc264/HudTitleAccess";
    public static final String DEATH_SCREEN = "com/marrow/mc264/Mc264DeathScreen";
    public static final String DEATH_SCREEN_ACCESS = "com/marrow/mc264/DeathScreenAccess";
    public static final String CHAT_COMPONENT_ACCESS = "com/marrow/mc264/ChatComponentAccess";
    public static final String ENTITY_INSPECT = "com/marrow/mc264/Mc264EntityInspect";
    public static final String CRAFT_BLOCK_OPS = "com/marrow/mc264/Mc264CraftBlockOps";

    public static final String CLS_BOOTSTRAP = "net/minecraft/server/Bootstrap";
    public static final String CLS_REGISTRY_BUILDER = "net/minecraft/core/registries/BuiltinRegistryBuilder";
    public static final String CLS_MAPPED_REGISTRY = "net/minecraft/core/MappedRegistry";
    public static final String CLS_HOLDER_REFERENCE = "net/minecraft/core/Holder$Reference";
    public static final String CLS_ID_MAPPER = "net/minecraft/core/IdMapper";
    public static final String CLS_DATA_COMPONENT_INITIALIZERS =
        "net/minecraft/core/component/DataComponentInitializers";
    public static final String CLS_STAT_TYPE = "net/minecraft/stats/StatType";
    public static final String CLS_PACK_REPOSITORY = "net/minecraft/server/packs/repository/PackRepository";
    public static final String CLS_WORLD_DIMENSIONS = "net/minecraft/world/level/levelgen/WorldDimensions";
    public static final String CLS_MINECRAFT = "net/minecraft/client/Minecraft";
    public static final String CLS_OPTIONS = "net/minecraft/client/Options";
    public static final String CLS_WINDOW = "com/mojang/blaze3d/platform/Window";
    public static final String CLS_INPUT_CONSTANTS = "com/mojang/blaze3d/platform/InputConstants";
    public static final String CLS_TEXT_INPUT_MANAGER = "com/mojang/blaze3d/platform/TextInputManager";
    public static final String CLS_CAMERA = "net/minecraft/client/Camera";
    public static final String CLS_FRUSTUM = "net/minecraft/client/renderer/culling/Frustum";
    public static final String CLS_FOG_RENDERER = "net/minecraft/client/renderer/fog/FogRenderer";
    public static final String CLS_GAME_RENDERER = "net/minecraft/client/renderer/GameRenderer";
    public static final String CLS_SHADER_MANAGER = "net/minecraft/client/renderer/ShaderManager";
    public static final String CLS_FIRST_PERSON_HANDS = "net/minecraft/client/renderer/FirstPersonHandsAndItemsRenderer";
    public static final String CLS_FIRST_PERSON_HANDS_STATE = "net/minecraft/client/player/FirstPersonHandsAndItems";
    public static final String CLS_ITEM_IN_HAND_LAYER =
        "net/minecraft/client/renderer/entity/layers/ItemInHandLayer";
    public static final String CLS_PLAYER_ITEM_IN_HAND_LAYER =
        "net/minecraft/client/renderer/entity/layers/PlayerItemInHandLayer";
    public static final String CLS_LEVEL_RENDERER = "net/minecraft/client/renderer/LevelRenderer";
    public static final String CLS_LEVEL_EXTRACTOR = "net/minecraft/client/renderer/extract/LevelExtractor";
    public static final String CLS_LIVING_ENTITY_RENDER_STATE =
        "net/minecraft/client/renderer/entity/state/LivingEntityRenderState";
    public static final String CLS_ENTITY_RENDERER =
        "net/minecraft/client/renderer/entity/EntityRenderer";
    public static final String CLS_LIVING_ENTITY_RENDERER =
        "net/minecraft/client/renderer/entity/LivingEntityRenderer";
    public static final String CLS_AVATAR_RENDERER =
        "net/minecraft/client/renderer/entity/player/AvatarRenderer";
    public static final String CLS_FLUID_STATE_MODEL_SET =
        "net/minecraft/client/renderer/block/FluidStateModelSet";
    public static final String CLS_ABSTRACT_MOUNT_INVENTORY_SCREEN =
        "net/minecraft/client/gui/screens/inventory/AbstractMountInventoryScreen";
    public static final String CLS_MODEL_FEATURE_RENDERER =
        "net/minecraft/client/renderer/feature/ModelFeatureRenderer";
    public static final String CLS_BANNER_RENDERER =
        "net/minecraft/client/renderer/blockentity/BannerRenderer";
    public static final String CLS_BLOCK_ENTITY_RENDER_DISPATCHER =
        "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher";
    public static final String CLS_RENDER_SYSTEM = "com/mojang/blaze3d/systems/RenderSystem";
    public static final String CLS_TEXTURE_ATLAS = "net/minecraft/client/renderer/texture/TextureAtlas";
    public static final String CLS_SPRITE_CONTENTS = "net/minecraft/client/renderer/texture/SpriteContents";
    public static final String CLS_MODEL_MANAGER = "net/minecraft/client/resources/model/ModelManager";
    public static final String CLS_CLIENT_ITEM_INFO_LOADER = "net/minecraft/client/resources/model/ClientItemInfoLoader";
    public static final String CLS_SECTION_COMPILER = "net/minecraft/client/renderer/chunk/SectionCompiler";
    public static final String CLS_SECTION_COPY = "net/minecraft/client/renderer/chunk/SectionCopy";
    public static final String CLS_RENDER_SECTION = "net/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection";
    public static final String CLS_COMPILED_SECTION_MESH = "net/minecraft/client/renderer/chunk/CompiledSectionMesh";
    public static final String CLS_MODEL_BLOCK_RENDERER = "net/minecraft/client/renderer/block/ModelBlockRenderer";
    public static final String CLS_SECTION_BUFFER_BUILDER = "com/mojang/blaze3d/vertex/SectionBufferBuilder";
    public static final String CLS_ITEM_MODELS = "net/minecraft/client/renderer/item/ItemModels";
    public static final String CLS_SPECIAL_MODEL_RENDERERS =
        "net/minecraft/client/renderer/special/SpecialModelRenderers";
    public static final String CLS_SPECIAL_MODEL_WRAPPER_UNBAKED =
        "net/minecraft/client/renderer/item/SpecialModelWrapper$Unbaked";
    public static final String CLS_CONDITIONAL_ITEM_MODEL_PROPERTIES =
        "net/minecraft/client/renderer/item/properties/conditional/ConditionalItemModelProperties";
    public static final String CLS_SPRITE_SOURCES = "net/minecraft/client/renderer/texture/atlas/SpriteSources";
    public static final String CLS_EQUIPMENT_LAYER_RENDERER =
        "net/minecraft/client/renderer/entity/layers/EquipmentLayerRenderer";
    public static final String CLS_BLOCK_COLORS = "net/minecraft/client/color/block/BlockColors";
    public static final String CLS_BLOCK_COLLISIONS = "net/minecraft/world/level/BlockCollisions";
    public static final String CLS_BLOCK_GETTER = "net/minecraft/world/level/BlockGetter";
    public static final String CLS_BLOCK_LIGHT_ENGINE = "net/minecraft/world/level/lighting/BlockLightEngine";
    public static final String CLS_ABSTRACT_BOAT = "net/minecraft/world/entity/vehicle/boat/AbstractBoat";
    public static final String BLOCK_BASES = "com/marrow/mc264/MarrowBlockBases";
    public static final String CLS_ABSTRACT_MINECART = "net/minecraft/world/entity/vehicle/minecart/AbstractMinecart";
    public static final String CLS_OLD_MINECART_BEHAVIOR = "net/minecraft/world/entity/vehicle/minecart/OldMinecartBehavior";
    public static final String CLS_NEW_MINECART_BEHAVIOR = "net/minecraft/world/entity/vehicle/minecart/NewMinecartBehavior";
    public static final String CLS_MINECART_FURNACE = "net/minecraft/world/entity/vehicle/minecart/MinecartFurnace";
    public static final String CLS_LEASHABLE = "net/minecraft/world/entity/Leashable";
    public static final String CLS_EXPLOSION_DAMAGE_CALC = "net/minecraft/world/level/ExplosionDamageCalculator";
    public static final String CLS_WITHER_SKULL = "net/minecraft/world/entity/projectile/hurtingprojectile/WitherSkull";
    public static final String CLS_WITHER_BOSS = "net/minecraft/world/entity/boss/wither/WitherBoss";
    public static final String CLS_ENDER_DRAGON = "net/minecraft/world/entity/boss/enderdragon/EnderDragon";
    public static final String CLS_NOTE_BLOCK = "net/minecraft/world/level/block/NoteBlock";
    public static final String CLS_DOOR_BLOCK = "net/minecraft/world/level/block/DoorBlock";
    public static final String CLS_WALK_NODE_EVALUATOR = "net/minecraft/world/level/pathfinder/WalkNodeEvaluator";
    public static final String CLS_DOOR_INTERACT_GOAL = "net/minecraft/world/entity/ai/goal/DoorInteractGoal";
    public static final String CLS_INTERACT_WITH_DOOR = "net/minecraft/world/entity/ai/behavior/InteractWithDoor";
    public static final String CLS_RAID = "net/minecraft/world/entity/raid/Raid";
    public static final String CLS_VILLAGER_HOSTILES_SENSOR = "net/minecraft/world/entity/ai/sensing/VillagerHostilesSensor";
    public static final String CLS_RELOADABLE_SERVER_RESOURCES = "net/minecraft/server/ReloadableServerResources";
    public static final String CLS_TRAP_DOOR_BLOCK = "net/minecraft/world/level/block/TrapDoorBlock";
    public static final String CLS_FENCE_GATE_BLOCK = "net/minecraft/world/level/block/FenceGateBlock";
    public static final String CLS_BLOCK_STATE_BASE = "net/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase";
    public static final String CLS_VEGETATION_BLOCK = "net/minecraft/world/level/block/VegetationBlock";
    public static final String CLS_CREAKING = "net/minecraft/world/entity/monster/creaking/Creaking";
    public static final String CLS_SIMPLE_BLOCK_FEATURE = "net/minecraft/world/level/levelgen/feature/SimpleBlockFeature";
    public static final String CLS_FEATURE_PLACER = "net/minecraft/world/level/levelgen/placement/FeaturePlacer";
    public static final String CLS_GUI = "net/minecraft/client/gui/Gui";
    public static final String CLS_HUD = "net/minecraft/client/gui/Hud";
    public static final String CLS_CONTEXTUAL_BAR = "net/minecraft/client/gui/contextualbar/ContextualBar";
    public static final String CLS_OPTION_INSTANCE = "net/minecraft/client/OptionInstance";
    public static final String CLS_CHAT_COMPONENT = "net/minecraft/client/gui/components/ChatComponent";
    public static final String CLS_CHAT_COMPONENT_LINE_CONSUMER = "net/minecraft/client/gui/components/ChatComponent$1";
    public static final String CLS_CHAT_LISTENER = "net/minecraft/client/multiplayer/chat/ChatListener";
    public static final String CLS_BOSS_HEALTH_OVERLAY = "net/minecraft/client/gui/components/BossHealthOverlay";
    public static final String CLS_PLAYER_TAB_OVERLAY = "net/minecraft/client/gui/components/PlayerTabOverlay";
    public static final String CLS_SUBTITLE_OVERLAY = "net/minecraft/client/gui/components/SubtitleOverlay";
    public static final String CLS_LOADING_OVERLAY = "net/minecraft/client/gui/screens/LoadingOverlay";
    public static final String CLS_EFFECTS_IN_INVENTORY =
        "net/minecraft/client/gui/screens/inventory/EffectsInInventory";
    public static final String CLS_RECIPE_BOOK_COMPONENT =
        "net/minecraft/client/gui/screens/recipebook/RecipeBookComponent";
    public static final String CLS_DEBUG_SCREEN_ENTRY_LIST =
        "net/minecraft/client/gui/components/debug/DebugScreenEntryList";
    public static final String CLS_ENTITY_HITBOX_DEBUG_RENDERER =
        "net/minecraft/client/renderer/debug/EntityHitboxDebugRenderer";
    public static final String CLS_SCREEN_EFFECT_RENDERER =
        "net/minecraft/client/renderer/ScreenEffectRenderer";
    public static final String CLS_SUBMIT_NODE_COLLECTION =
        "net/minecraft/client/renderer/SubmitNodeCollection";
    public static final String CLS_DEBUG_SCREEN_OVERLAY =
        "net/minecraft/client/gui/components/DebugScreenOverlay";
    public static final String CLS_DEBUG_COLUMN =
        "net/minecraft/client/gui/components/debug/DebugColumn";
    public static final String CLS_DEBUG_SCREEN_ENTRIES =
        "net/minecraft/client/gui/components/debug/DebugScreenEntries";
    public static final String CLS_KEYBOARD = "net/minecraft/client/KeyboardHandler";
    public static final String CLS_MOUSE = "net/minecraft/client/MouseHandler";
    public static final String WORLD_OPS = "com/marrow/mc264/Mc264WorldOps";
    public static final String ITEM_PROPS = "com/marrow/mc264/Mc264ItemProps";
    public static final String RANGED_ITEMS = "com/marrow/mc264/MarrowRangedItems";
    public static final String EXPLOSION_ANIMAL_OPS = "com/marrow/mc264/Mc264ExplosionAnimalOps";
    public static final String VILLAGER_POI = "com/marrow/mc264/Mc264VillagerPoi";
    public static final String BIOME_CLIMATE = "com/marrow/mc264/Mc264BiomeClimate";
    public static final String CLIENT_PARTICLES = "com/marrow/mc264/Mc264ClientParticles";
    public static final String WEATHER_CTRL = "com/marrow/mc264/Mc264WeatherControl";
    public static final String CLS_WEATHER_EFFECT_RENDERER =
        "net/minecraft/client/renderer/WeatherEffectRenderer";
    public static final String CLS_SKY_RENDERER =
        "net/minecraft/client/renderer/SkyRenderer";
    public static final String CLS_ATMOSPHERIC_FOG_ENV =
        "net/minecraft/client/renderer/fog/environment/AtmosphericFogEnvironment";
    public static final String CLS_TIME_ITEM_PROPERTY =
        "net/minecraft/client/renderer/item/properties/numeric/Time";
    public static final String CLS_PARTICLE_ENGINE =
        "net/minecraft/client/particle/ParticleEngine";
    public static final String CLS_LEAVES_BLOCK = "net/minecraft/world/level/block/LeavesBlock";
    public static final String CLS_SERVER = "net/minecraft/server/MinecraftServer";
    public static final String CLS_SERVER_MAIN = "net/minecraft/server/Main";
    public static final String CLS_CLIENT_MAIN = "net/minecraft/client/main/Main";
    public static final String CLS_DEDICATED_SERVER = "net/minecraft/server/dedicated/DedicatedServer";
    public static final String CLS_END_PLATFORM_FEATURE = "net/minecraft/world/level/levelgen/feature/EndPlatformFeature";
    public static final String CLS_SERVER_PLACE_RECIPE = "net/minecraft/recipebook/ServerPlaceRecipe";
    public static final String CLS_TAG_LOADER = "net/minecraft/tags/TagLoader";
    public static final String CLS_REGISTRY_PENDING_REGISTRATION =
        "net/minecraft/resources/RegistryLoadTask$PendingRegistration";
    public static final String CLS_RESOURCE_MANAGER_REGISTRY_LOAD_TASK =
        "net/minecraft/resources/ResourceManagerRegistryLoadTask";
    public static final String CLS_RECIPE_MANAGER =
        "net/minecraft/world/item/crafting/RecipeManager";
    public static final String CLS_LEVEL_CHUNK = "net/minecraft/world/level/chunk/LevelChunk";
    public static final String CLS_BLOCK_ENTITY = "net/minecraft/world/level/block/entity/BlockEntity";
    public static final String CLS_BASE_CONTAINER_BLOCK_ENTITY =
        "net/minecraft/world/level/block/entity/BaseContainerBlockEntity";
    public static final String CLS_ABSTRACT_FURNACE_BLOCK_ENTITY =
        "net/minecraft/world/level/block/entity/AbstractFurnaceBlockEntity";
    public static final String CLS_HOPPER_BLOCK_ENTITY =
        "net/minecraft/world/level/block/entity/HopperBlockEntity";
    public static final String CLS_DISPENSER_BLOCK_ENTITY =
        "net/minecraft/world/level/block/entity/DispenserBlockEntity";
    public static final String CLS_DISPENSER_BLOCK = "net/minecraft/world/level/block/DispenserBlock";
    public static final String CLS_BLOCK_ENTITY_TYPE = "net/minecraft/world/level/block/entity/BlockEntityType";
    public static final String CLS_FIRE_BLOCK = "net/minecraft/world/level/block/FireBlock";
    public static final String CLS_CAMPFIRE_BLOCK = "net/minecraft/world/level/block/CampfireBlock";
    public static final String CLS_REDSTONE_WIRE_BLOCK = "net/minecraft/world/level/block/RedstoneWireBlock";
    public static final String CLS_EXPERIMENTAL_REDSTONE_UTILS =
        "net/minecraft/world/level/redstone/ExperimentalRedstoneUtils";
    public static final String CLS_ENCHANTMENT = "net/minecraft/world/item/enchantment/Enchantment";
    public static final String CLS_ENCHANTMENT_MENU = "net/minecraft/world/inventory/EnchantmentMenu";
    public static final String CLS_CHISELED_BOOKSHELF_BLOCK_ENTITY =
        "net/minecraft/world/level/block/entity/ChiseledBookShelfBlockEntity";
    public static final String CLS_LIST_BACKED_CONTAINER =
        "net/minecraft/world/level/block/entity/ListBackedContainer";
    public static final String CLS_DECORATED_POT_BLOCK_ENTITY =
        "net/minecraft/world/level/block/entity/DecoratedPotBlockEntity";
    public static final String CLS_JUKEBOX_BLOCK_ENTITY =
        "net/minecraft/world/level/block/entity/JukeboxBlockEntity";
    public static final String CLS_SERVER_CHUNK_CACHE = "net/minecraft/server/level/ServerChunkCache";
    public static final String CLS_CHUNK_MAP = "net/minecraft/server/level/ChunkMap";
    public static final String CLS_CLIENT_LEVEL = "net/minecraft/client/multiplayer/ClientLevel";
    public static final String CLS_CLIENT_CHUNK_CACHE = "net/minecraft/client/multiplayer/ClientChunkCache";
    public static final String CLS_PLAYER_LIST = "net/minecraft/server/players/PlayerList";
    public static final String CLS_PLAYER_ADVANCEMENTS = "net/minecraft/server/PlayerAdvancements";
    public static final String CLS_SERVER_PLAYER = "net/minecraft/server/level/ServerPlayer";
    public static final String CLS_SERVER_PLAYER_GAME_MODE = "net/minecraft/server/level/ServerPlayerGameMode";
    public static final String CLS_MULTI_PLAYER_GAME_MODE = "net/minecraft/client/multiplayer/MultiPlayerGameMode";
    public static final String CLS_LOOT_TABLE = "net/minecraft/world/level/storage/loot/LootTable";
    public static final String CLS_SERVER_ENTITY = "net/minecraft/server/level/ServerEntity";
    public static final String CLS_COMMANDS = "net/minecraft/commands/Commands";
    public static final String CLS_SUGGESTION_BOX = "net/minecraft/commands/SuggestionBox";
    public static final String CLS_ENTITY = "net/minecraft/world/entity/Entity";
    public static final String CLS_SERVER_ENTITY_CALLBACKS =
        "net/minecraft/server/level/ServerLevel$EntityCallbacks";
    public static final String CLS_ORE_FEATURE = "net/minecraft/world/level/levelgen/feature/OreFeature";
    public static final String CLS_STRUCTURE_TEMPLATE_POOL =
        "net/minecraft/world/level/levelgen/structure/pools/StructureTemplatePool";
    public static final String CLS_STRUCTURE_PROCESSOR_LIST =
        "net/minecraft/world/level/levelgen/structure/templatesystem/StructureProcessorList";
    public static final String CLS_JIGSAW_PLACER =
        "net/minecraft/world/level/levelgen/structure/pools/JigsawPlacement$Placer";
    public static final String CLS_MULTI_NOISE_BIOME_SOURCE =
        "net/minecraft/world/level/biome/MultiNoiseBiomeSource";
    public static final String CLS_BIOME_SOURCE =
        "net/minecraft/world/level/biome/BiomeSource";
    public static final String CLS_CHUNK_GENERATOR =
        "net/minecraft/world/level/chunk/ChunkGenerator";
    public static final String CLS_STRUCTURE_SET =
        "net/minecraft/world/level/levelgen/structure/StructureSet";
    public static final String CLS_CHUNK_STATUS_TASKS =
        "net/minecraft/world/level/chunk/status/ChunkStatusTasks";
    public static final String CLS_PLAYER_SPAWN_FINDER =
        "net/minecraft/server/level/PlayerSpawnFinder";
    public static final String CLS_SEQUENCE_RULE =
        "net/minecraft/world/level/levelgen/material/rule/SequenceRule";
    public static final String CLS_MATERIAL_RULE_HOLDER =
        "net/minecraft/world/level/levelgen/material/rule/MaterialRule$HolderHolder";
    public static final String CLS_NOISE_GENERATOR_SETTINGS =
        "net/minecraft/world/level/levelgen/NoiseGeneratorSettings";
    public static final String CLS_BIOME_GENERATION_SETTINGS =
        "net/minecraft/world/level/biome/BiomeGenerationSettings";
    public static final String CLS_TEMPLATE_STRUCTURE_PIECE =
        "net/minecraft/world/level/levelgen/structure/TemplateStructurePiece";
    public static final String CLS_BEACON_BLOCK_ENTITY =
        "net/minecraft/world/level/block/entity/BeaconBlockEntity";
    public static final String CLS_TRANSFORM_BLOCK_DISPENSE =
        "net/minecraft/core/dispenser/TransformBlockDispenseBehavior";
    public static final String CLS_EAT_BLOCK_GOAL =
        "net/minecraft/world/entity/ai/goal/EatBlockGoal";
    public static final String CLS_NETHERRACK_BLOCK =
        "net/minecraft/world/level/block/NetherrackBlock";
    public static final String CLS_SERVER_LEVEL =
        "net/minecraft/server/level/ServerLevel";
    public static final String CLS_NETHER_FUNGUS_BLOCK =
        "net/minecraft/world/level/block/NetherFungusBlock";
    public static final String CLS_HUGE_FUNGUS_FEATURE =
        "net/minecraft/world/level/levelgen/feature/HugeFungusFeature";
    public static final String CLS_BIOME =
        "net/minecraft/world/level/biome/Biome";
    public static final String CLS_CREATE_BUFFET_BIOME_LIST =
        "net/minecraft/client/gui/screens/CreateBuffetWorldScreen$BiomeList";
    public static final String DESC_TEMPLATE_PIECE_POST_PROCESS =
        "(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/StructureManager;"
            + "Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;"
            + "Lnet/minecraft/world/level/levelgen/structure/BoundingBox;"
            + "Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/core/BlockPos;)V";
    public static final String DESC_JIGSAW_TRY_PLACING =
        "(Lnet/minecraft/world/level/levelgen/structure/PoolElementStructurePiece;"
            + "Lorg/apache/commons/lang3/mutable/MutableObject;IZ"
            + "Lnet/minecraft/world/level/LevelHeightAccessor;"
            + "Lnet/minecraft/world/level/levelgen/RandomState;"
            + "Lnet/minecraft/world/level/levelgen/structure/pools/alias/PoolAliasLookup;"
            + "Lnet/minecraft/world/level/levelgen/structure/templatesystem/LiquidSettings;)V";
    public static final String CLS_ENTITY_TYPE = "net/minecraft/world/entity/EntityType";
    public static final String CLS_ENTITY_STORAGE = "net/minecraft/world/level/chunk/storage/EntityStorage";
    public static final String CLS_LIVING_ENTITY = "net/minecraft/world/entity/LivingEntity";
    public static final String CLS_MOB = "net/minecraft/world/entity/Mob";
    public static final String CLS_PIGLIN_AI = "net/minecraft/world/entity/monster/piglin/PiglinAi";
    public static final String CLS_POWDER_SNOW_BLOCK = "net/minecraft/world/level/block/PowderSnowBlock";
    public static final String CLS_FARMLAND_BLOCK = "net/minecraft/world/level/block/FarmlandBlock";
    public static final String CLS_ENDERMAN_TAKE_BLOCK_GOAL =
        "net/minecraft/world/entity/monster/Enderman$EndermanTakeBlockGoal";
    public static final String CLS_ENDERMAN_LEAVE_BLOCK_GOAL =
        "net/minecraft/world/entity/monster/Enderman$EndermanLeaveBlockGoal";
    public static final String CLS_BREAK_DOOR_GOAL = "net/minecraft/world/entity/ai/goal/BreakDoorGoal";
    public static final String CLS_REMOVE_BLOCK_GOAL = "net/minecraft/world/entity/ai/goal/RemoveBlockGoal";
    public static final String CLS_FLOWER_POT_BLOCK = "net/minecraft/world/level/block/FlowerPotBlock";
    public static final String CLS_PISTON_STRUCTURE_RESOLVER =
        "net/minecraft/world/level/block/piston/PistonStructureResolver";
    public static final String CLS_ITEM_ENTITY = "net/minecraft/world/entity/item/ItemEntity";
    public static final String CLS_ABSTRACT_ARROW = "net/minecraft/world/entity/projectile/arrow/AbstractArrow";
    public static final String CLS_INVENTORY = "net/minecraft/world/entity/player/Inventory";
    public static final String CLS_ENDERMAN = "net/minecraft/world/entity/monster/Enderman";
    public static final String CLS_SHULKER = "net/minecraft/world/entity/monster/Shulker";
    public static final String CLS_THROWN_ENDERPEARL =
        "net/minecraft/world/entity/projectile/throwableitemprojectile/ThrownEnderpearl";
    public static final String CLS_TELEPORT_RANDOMLY_EFFECT =
        "net/minecraft/world/item/consume_effects/TeleportRandomlyConsumeEffect";
    public static final String CLS_SKULL_BLOCK_RENDERER =
        "net/minecraft/client/renderer/blockentity/SkullBlockRenderer";
    public static final String CLS_BLOCK_ENTITY_RENDER_STATE =
        "net/minecraft/client/renderer/blockentity/state/BlockEntityRenderState";
    public static final String CLS_CHEST_RENDERER =
        "net/minecraft/client/renderer/blockentity/ChestRenderer";
    public static final String CLS_SHULKER_BOX_RENDERER =
        "net/minecraft/client/renderer/blockentity/ShulkerBoxRenderer";
    public static final String CLS_NODE_EVALUATOR = "net/minecraft/world/level/pathfinder/NodeEvaluator";
    public static final String CLS_ABSTRACT_THROWN_POTION =
        "net/minecraft/world/entity/projectile/throwableitemprojectile/AbstractThrownPotion";
    public static final String CLS_APPLY_BONUS_COUNT =
        "net/minecraft/world/level/storage/loot/functions/ApplyBonusCount";
    public static final String CLS_ENCHANTED_COUNT_INCREASE =
        "net/minecraft/world/level/storage/loot/functions/EnchantedCountIncreaseFunction";
    public static final String CLS_PLAYER = "net/minecraft/world/entity/player/Player";
    public static final String CLS_FOOD_DATA = "net/minecraft/world/food/FoodData";
    public static final String CLS_ABSTRACT_HORSE = "net/minecraft/world/entity/animal/equine/AbstractHorse";
    public static final String CLS_TADPOLE = "net/minecraft/world/entity/animal/frog/Tadpole";
    public static final String CLS_ARMADILLO = "net/minecraft/world/entity/animal/armadillo/Armadillo";
    public static final String CLS_ZOMBIE_VILLAGER = "net/minecraft/world/entity/monster/zombie/ZombieVillager";
    public static final String CLS_CAMPFIRE_BLOCK_ENTITY = "net/minecraft/world/level/block/entity/CampfireBlockEntity";
    public static final String CLS_TRIAL_SPAWNER_STATE_DATA =
        "net/minecraft/world/level/block/entity/trialspawner/TrialSpawnerStateData";
    public static final String CLS_PALETTED_CONTAINER = "net/minecraft/world/level/chunk/PalettedContainer";
    public static final String CLS_EXPERIENCE_ORB = "net/minecraft/world/entity/ExperienceOrb";
    public static final String CLS_SIMPLE_CONTAINER = "net/minecraft/world/SimpleContainer";
    public static final String CLS_ANVIL_MENU = "net/minecraft/world/inventory/AnvilMenu";
    public static final String CLS_GRINDSTONE_MENU = "net/minecraft/world/inventory/GrindstoneMenu";
    public static final String CLS_GRINDSTONE_RESULT_SLOT = "net/minecraft/world/inventory/GrindstoneMenu$4";
    public static final String CLS_LECTERN_BLOCK = "net/minecraft/world/level/block/LecternBlock";
    public static final String CLS_LECTERN_BLOCK_ENTITY = "net/minecraft/world/level/block/entity/LecternBlockEntity";
    public static final String CLS_POTION_CONTENTS = "net/minecraft/world/item/alchemy/PotionContents";
    public static final String CLS_NATURAL_SPAWNER = "net/minecraft/world/level/NaturalSpawner";
    public static final String CLS_BASE_SPAWNER = "net/minecraft/world/level/BaseSpawner";
    public static final String CLS_SPAWNER_BLOCK_ENTITY = "net/minecraft/world/level/block/entity/SpawnerBlockEntity";
    public static final String CLS_SPAWN_UTIL = "net/minecraft/util/SpawnUtil";
    public static final String CLS_ZOMBIE = "net/minecraft/world/entity/monster/zombie/Zombie";
    public static final String CLS_TRIAL_SPAWNER = "net/minecraft/world/level/block/entity/trialspawner/TrialSpawner";
    public static final String CLS_PHANTOM_SPAWNER = "net/minecraft/world/level/levelgen/PhantomSpawner";
    public static final String CLS_PATROL_SPAWNER = "net/minecraft/world/level/levelgen/PatrolSpawner";
    public static final String CLS_VILLAGE_SIEGE = "net/minecraft/world/entity/ai/village/VillageSiege";
    public static final String CLS_SUMMON_COMMAND = "net/minecraft/server/commands/SummonCommand";
    public static final String CLS_ENCHANTMENT_HELPER = "net/minecraft/world/item/enchantment/EnchantmentHelper";
    public static final String CLS_LOOT_RANDOM_CHANCE_ENCHANTED =
        "net/minecraft/world/level/storage/loot/predicates/LootItemRandomChanceWithEnchantedBonusCondition";
    public static final String CLS_ABSTRACT_VILLAGER = "net/minecraft/world/entity/npc/villager/AbstractVillager";
    public static final String CLS_VILLAGER = "net/minecraft/world/entity/npc/villager/Villager";
    public static final String CLS_MERCHANT_MENU = "net/minecraft/world/inventory/MerchantMenu";
    public static final String CLS_MOB_EFFECT_INSTANCE = "net/minecraft/world/effect/MobEffectInstance";
    public static final String CLS_ITEM_DISPLAY = "net/minecraft/world/entity/Display$ItemDisplay";
    public static final String CLS_BLOCK_DISPLAY = "net/minecraft/world/entity/Display$BlockDisplay";
    public static final String CLS_TEXT_DISPLAY = "net/minecraft/world/entity/Display$TextDisplay";
    public static final String CLS_CREEPER = "net/minecraft/world/entity/monster/Creeper";
    public static final String CLS_NEAREST_ATTACKABLE_TARGET_GOAL =
        "net/minecraft/world/entity/ai/goal/target/NearestAttackableTargetGoal";
    public static final String CLS_HURT_BY_TARGET_GOAL =
        "net/minecraft/world/entity/ai/goal/target/HurtByTargetGoal";
    public static final String CLS_PHANTOM_SWEEP_GOAL =
        "net/minecraft/world/entity/monster/Phantom$PhantomSweepAttackGoal";
    public static final String CLS_SPEAR_ANIMATIONS =
        "net/minecraft/client/model/effects/SpearAnimations";
    public static final String CLS_ABSTRACT_SKELETON =
        "net/minecraft/world/entity/monster/skeleton/AbstractSkeleton";
    public static final String CLS_RANGED_BOW_ATTACK_GOAL =
        "net/minecraft/world/entity/ai/goal/RangedBowAttackGoal";
    public static final String CLS_BREWING_POTION_SLOT =
        "net/minecraft/world/inventory/BrewingStandMenu$PotionSlot";
    public static final String CLS_BREWING_STAND_BLOCK_ENTITY =
        "net/minecraft/world/level/block/entity/BrewingStandBlockEntity";
    public static final String DESC_MOB_FINALIZE_SPAWN =
        "(Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/world/DifficultyInstance;Lnet/minecraft/world/entity/EntitySpawnReason;Lnet/minecraft/world/entity/SpawnGroupData;)Lnet/minecraft/world/entity/SpawnGroupData;";
    public static final String DESC_ON_MOB_FINALIZE_SPAWN =
        "(Lnet/minecraft/world/entity/Mob;Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/world/DifficultyInstance;Lnet/minecraft/world/entity/EntitySpawnReason;Lnet/minecraft/world/entity/SpawnGroupData;)Lnet/minecraft/world/entity/SpawnGroupData;";
    public static final String DESC_TRY_ADD_FRESH_ENTITY_WITH_PASSENGERS =
        "(Lnet/minecraft/world/entity/Entity;)Z";
    public static final String DESC_ON_BASE_SPAWNER_TRY_ADD_ENTITY =
        "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/level/BaseSpawner;Lnet/minecraft/core/BlockPos;)Z";
    public static final String DESC_ON_TRIAL_SPAWNER_TRY_ADD_ENTITY =
        "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/BlockPos;)Z";
    public static final String CLS_DEFAULT_ATTRIBUTES = "net/minecraft/world/entity/ai/attributes/DefaultAttributes";
    public static final String CLS_ENTITY_RENDERERS = "net/minecraft/client/renderer/entity/EntityRenderers";
    public static final String CLS_BLOCK_ENTITY_RENDERERS =
        "net/minecraft/client/renderer/blockentity/BlockEntityRenderers";
    public static final String CLS_MENU_SCREENS = "net/minecraft/client/gui/screens/MenuScreens";
    public static final String CLS_PARTICLE_RESOURCES = "net/minecraft/client/particle/ParticleResources";
    public static final String CLS_ITEM = "net/minecraft/world/item/Item";
    public static final String CLS_CRAFTING_RECIPE = "net/minecraft/world/item/crafting/CraftingRecipe";
    public static final String CLS_CRAFTING_INPUT = "net/minecraft/world/item/crafting/CraftingInput";
    public static final String CLS_CRAFTER_BLOCK = "net/minecraft/world/level/block/CrafterBlock";
    public static final String CLS_BLOCK_ITEM = "net/minecraft/world/item/BlockItem";
    public static final String CLS_ITEM_USED_ON_LOCATION_TRIGGER =
        "net/minecraft/advancements/triggers/ItemUsedOnLocationTrigger";
    public static final String CLS_ANY_BLOCK_INTERACTION_TRIGGER =
        "net/minecraft/advancements/triggers/AnyBlockInteractionTrigger";
    public static final String CLS_DEFAULT_BLOCK_INTERACTION_TRIGGER =
        "net/minecraft/advancements/triggers/DefaultBlockInteractionTrigger";
    public static final String CLS_ITEM_STACK = "net/minecraft/world/item/ItemStack";
    public static final String CLS_CRAFTING_MENU = "net/minecraft/world/inventory/CraftingMenu";
    public static final String CLS_RESULT_SLOT = "net/minecraft/world/inventory/ResultSlot";
    public static final String CLS_CROSSBOW_ITEM = "net/minecraft/world/item/CrossbowItem";
    public static final String CLS_MAP_ITEM = "net/minecraft/world/item/MapItem";
    public static final String CLS_MAP_ITEM_SAVED_DATA = "net/minecraft/world/level/saveddata/maps/MapItemSavedData";
    public static final String CLS_FISHING_HOOK = "net/minecraft/world/entity/projectile/FishingHook";
    public static final String CLS_SHEEP = "net/minecraft/world/entity/animal/sheep/Sheep";
    public static final String CLS_MUSHROOM_COW = "net/minecraft/world/entity/animal/cow/MushroomCow";
    public static final String CLS_SNOW_GOLEM = "net/minecraft/world/entity/animal/golem/SnowGolem";
    public static final String CLS_BOGGED = "net/minecraft/world/entity/monster/skeleton/Bogged";
    public static final String CLS_BLOCK = "net/minecraft/world/level/block/Block";
    public static final String CLS_PUMPKIN_BLOCK = "net/minecraft/world/level/block/PumpkinBlock";
    public static final String CLS_BEEHIVE_BLOCK = "net/minecraft/world/level/block/BeehiveBlock";
    public static final String CLS_TRIP_WIRE_BLOCK = "net/minecraft/world/level/block/TripWireBlock";
    public static final String CLS_MATCH_TOOL = "net/minecraft/world/level/storage/loot/predicates/MatchTool";
    public static final String CLS_SERVER_EXPLOSION = "net/minecraft/world/level/ServerExplosion";
    public static final String CLS_ANIMAL = "net/minecraft/world/entity/animal/Animal";
    public static final String CLS_TAMABLE_ANIMAL = "net/minecraft/world/entity/TamableAnimal";
    public static final String CLS_SIT_WHEN_ORDERED_TO_GOAL = "net/minecraft/world/entity/ai/goal/SitWhenOrderedToGoal";
    public static final String CLS_TARGETING_CONDITIONS = "net/minecraft/world/entity/ai/targeting/TargetingConditions";
    public static final String CLS_IRON_GOLEM = "net/minecraft/world/entity/animal/golem/IronGolem";
    public static final String CLS_DOLPHIN = "net/minecraft/world/entity/animal/dolphin/Dolphin";
    public static final String CLS_BREEZE = "net/minecraft/world/entity/monster/breeze/Breeze";
    public static final String CLS_ABSTRACT_ILLAGER = "net/minecraft/world/entity/monster/illager/AbstractIllager";
    public static final String CLS_WARDEN = "net/minecraft/world/entity/monster/warden/Warden";
    public static final String CLS_PROJECTILE = "net/minecraft/world/entity/projectile/Projectile";
    public static final String CLS_PROJECTILE_UTIL = "net/minecraft/world/entity/projectile/ProjectileUtil";
    public static final String CLS_POI_TYPES = "net/minecraft/world/entity/ai/village/poi/PoiTypes";
    public static final String CLS_GIVE_GIFT_TO_HERO = "net/minecraft/world/entity/ai/behavior/GiveGiftToHero";
    public static final String CLS_TOOLTIP_FLAG = "net/minecraft/world/item/TooltipFlag";
    public static final String DESC_ADD_DETAILS_TO_TOOLTIP =
        "(Lnet/minecraft/world/item/Item$TooltipContext;Lnet/minecraft/world/item/component/TooltipDisplay;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/TooltipFlag;Ljava/util/function/Consumer;)V";
    public static final String DESC_APPEND_HOVER_TEXT =
        "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/Item$TooltipContext;Lnet/minecraft/world/item/component/TooltipDisplay;Ljava/util/function/Consumer;Lnet/minecraft/world/item/TooltipFlag;)V";
    public static final String DESC_ITEM_TOOLTIP_HOOK =
        "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/component/TooltipDisplay;Lnet/minecraft/world/item/TooltipFlag;Ljava/util/function/Consumer;)V";
    /** Vanilla's {@code Worker-Main} thread class, declared in {@code Util.makeExecutor}. */
    public static final String CLS_UTIL_WORKER = "net/minecraft/util/Util$2";
    public static final String CLS_CREATIVE_MODE_TAB = "net/minecraft/world/item/CreativeModeTab";
    public static final String CLS_CREATIVE_MODE_TABS = "net/minecraft/world/item/CreativeModeTabs";
    public static final String CLS_SCREEN = "net/minecraft/client/gui/screens/Screen";
    public static final String CLS_TITLE_SCREEN = "net/minecraft/client/gui/screens/TitleScreen";
    public static final String CLS_PAUSE_SCREEN = "net/minecraft/client/gui/screens/PauseScreen";
    public static final String CLS_DEATH_SCREEN = "net/minecraft/client/gui/screens/DeathScreen";
    public static final String CLS_CREATE_WORLD_WORLD_TAB =
        "net/minecraft/client/gui/screens/worldselection/CreateWorldScreen$WorldTab";
    public static final String CLS_CREATE_WORLD_MORE_TAB =
        "net/minecraft/client/gui/screens/worldselection/CreateWorldScreen$MoreTab";
    public static final String CLS_WORLD_CREATION_UI_STATE =
        "net/minecraft/client/gui/screens/worldselection/WorldCreationUiState";
    public static final String CLS_OPTIONS_SUB_SCREEN = "net/minecraft/client/gui/screens/options/OptionsSubScreen";
    public static final String CLS_CLIENT_BRAND_RETRIEVER = "net/minecraft/client/ClientBrandRetriever";
    public static final String CLS_SCREENSHOT = "net/minecraft/client/Screenshot";
    public static final String CLS_KEY_MAPPING = "net/minecraft/client/KeyMapping";
    public static final String CLS_TOGGLE_KEY_MAPPING = "net/minecraft/client/ToggleKeyMapping";
    public static final String CLS_LOCAL_PLAYER = "net/minecraft/client/player/LocalPlayer";
    public static final String CLS_KEYBOARD_INPUT = "net/minecraft/client/player/KeyboardInput";
    public static final String CLS_SOUND_ENGINE = "net/minecraft/client/sounds/SoundEngine";
    public static final String CLS_SOUND_MANAGER = "net/minecraft/client/sounds/SoundManager";
    public static final String CLS_MUSIC_MANAGER = "net/minecraft/client/sounds/MusicManager";
    public static final String CLS_LEVEL_EVENT_HANDLER = "net/minecraft/client/renderer/LevelEventHandler";
    public static final String CLS_LIGHTMAP = "net/minecraft/client/renderer/Lightmap";
    public static final String CLS_ENTITY_RENDER_DISPATCHER =
        "net/minecraft/client/renderer/entity/EntityRenderDispatcher";
    public static final String CLS_KEY_MAPPING_CATEGORY = "net/minecraft/client/KeyMapping$Category";
    public static final String CLS_INPUT_CONSTANTS_KEY = "com/mojang/blaze3d/platform/InputConstants$Key";
    public static final String CLS_ABSTRACT_CONTAINER_SCREEN =
        "net/minecraft/client/gui/screens/inventory/AbstractContainerScreen";
    public static final String CLS_CREATIVE_SCREEN =
        "net/minecraft/client/gui/screens/inventory/CreativeModeInventoryScreen";
    public static final String CLS_CREATIVE_SLOT_WRAPPER =
        "net/minecraft/client/gui/screens/inventory/CreativeModeInventoryScreen$SlotWrapper";
    public static final String CLS_ABSTRACT_SIGN_EDIT_SCREEN =
        "net/minecraft/client/gui/screens/inventory/AbstractSignEditScreen";
    public static final String CLS_BOOK_EDIT_SCREEN =
        "net/minecraft/client/gui/screens/inventory/BookEditScreen";
    public static final String CLS_TAB_NAV_BAR = "net/minecraft/client/gui/components/tabs/TabNavigationBar";
    public static final String CLS_DYNAMIC_ATLAS_ALLOCATOR =
        "net/minecraft/client/gui/render/DynamicAtlasAllocator";
    public static final String CLS_DEFAULT_TOOLTIP_POSITIONER =
        "net/minecraft/client/gui/screens/inventory/tooltip/DefaultTooltipPositioner";
    public static final String CLS_MENU_TOOLTIP_POSITIONER =
        "net/minecraft/client/gui/screens/inventory/tooltip/MenuTooltipPositioner";
    public static final String CLS_TOAST_MANAGER =
        "net/minecraft/client/gui/components/toasts/ToastManager";
    public static final String CLS_GUI_GRAPHICS_EXTRACTOR =
        "net/minecraft/client/gui/GuiGraphicsExtractor";
    public static final String CLS_ITEM_FRAME_RENDERER =
        "net/minecraft/client/renderer/entity/ItemFrameRenderer";
    public static final String CLS_ANVIL_SCREEN =
        "net/minecraft/client/gui/screens/inventory/AnvilScreen";
    public static final String CLS_BEACON_SCREEN =
        "net/minecraft/client/gui/screens/inventory/BeaconScreen";
    public static final String CLS_MERCHANT_SCREEN =
        "net/minecraft/client/gui/screens/inventory/MerchantScreen";
    public static final String CLS_CHAT_SCREEN =
        "net/minecraft/client/gui/screens/ChatScreen";
    public static final String CLS_EDIT_BOX =
        "net/minecraft/client/gui/components/EditBox";
    public static final String CLS_MULTI_LINE_EDIT_BOX =
        "net/minecraft/client/gui/components/MultiLineEditBox";
    public static final String CLS_GUI_RENDER_STATE =
        "net/minecraft/client/renderer/state/gui/GuiRenderState";
    public static final String CLS_GUI_RENDERER =
        "net/minecraft/client/gui/render/GuiRenderer";
    public static final String CLS_PICTURE_IN_PICTURE_RENDERER =
        "net/minecraft/client/gui/render/pip/PictureInPictureRenderer";
    public static final String CLS_SLOT_WIDGET =
        "net/minecraft/client/gui/components/inventory/SlotWidget";
    public static final String CLS_TOOLTIP_RENDER_UTIL =
        "net/minecraft/client/gui/screens/inventory/tooltip/TooltipRenderUtil";
    public static final String CLS_SHULKER_BOX_SLOT = "net/minecraft/world/inventory/ShulkerBoxSlot";
    public static final String CLS_BUNDLE_CONTENTS = "net/minecraft/world/item/component/BundleContents";
    public static final String CLS_SHULKER_BOX_BLOCK_ENTITY =
        "net/minecraft/world/level/block/entity/ShulkerBoxBlockEntity";
    public static final String CLS_CONTAINER = "net/minecraft/world/Container";
    public static final String CLS_CONTAINER_OPENERS_COUNTER =
        "net/minecraft/world/level/block/entity/ContainerOpenersCounter";
    public static final String CLS_ABSTRACT_CONTAINER_MENU = "net/minecraft/world/inventory/AbstractContainerMenu";
    public static final String CLS_ITEM_COMBINER_MENU = "net/minecraft/world/inventory/ItemCombinerMenu";
    public static final String CLS_SIGN_BLOCK_ENTITY = "net/minecraft/world/level/block/entity/SignBlockEntity";
    public static final String CLS_CONNECTION = "net/minecraft/network/Connection";
    public static final String CLS_SERVER_COMMON_NET = "net/minecraft/server/network/ServerCommonPacketListenerImpl";
    public static final String CLS_SERVER_CONFIG_NET = "net/minecraft/server/network/ServerConfigurationPacketListenerImpl";
    public static final String CLS_SERVER_GAME_NET = "net/minecraft/server/network/ServerGamePacketListenerImpl";
    public static final String CLS_CLIENT_COMMON_NET = "net/minecraft/client/multiplayer/ClientCommonPacketListenerImpl";
    public static final String CLS_CLIENT_CONFIG_NET = "net/minecraft/client/multiplayer/ClientConfigurationPacketListenerImpl";
    public static final String CLS_CLIENT_PACKET_LISTENER = "net/minecraft/client/multiplayer/ClientPacketListener";
    public static final String CLS_CLIENT_RECIPE_BOOK = "net/minecraft/client/ClientRecipeBook";
    public static final String CLS_CLIENTBOUND_CUSTOM_PAYLOAD =
        "net/minecraft/network/protocol/common/ClientboundCustomPayloadPacket";
    public static final String CLS_SERVERBOUND_CUSTOM_PAYLOAD =
        "net/minecraft/network/protocol/common/ServerboundCustomPayloadPacket";
    public static final String CLS_CUSTOM_PACKET_PAYLOAD =
        "net/minecraft/network/protocol/common/custom/CustomPacketPayload";

    public static final String DESC_PAYLOAD_CODEC =
        "(Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload$FallbackProvider;Ljava/util/List;)Lnet/minecraft/network/codec/StreamCodec;";

    public static final String DESC_PACK_REPO_INIT =
        "([Lnet/minecraft/server/packs/repository/RepositorySource;)V";

    public static final String DESC_WORLD_DIMENSIONS_BAKE =
        "(Lnet/minecraft/core/Registry;)Lnet/minecraft/world/level/levelgen/WorldDimensions$Complete;";

    public static final String DESC_FILTER_BAKED_DIMENSIONS =
        "(Lnet/minecraft/world/level/levelgen/WorldDimensions$Complete;Lnet/minecraft/core/Registry;)"
            + "Lnet/minecraft/world/level/levelgen/WorldDimensions$Complete;";

    public static final String DESC_POSITION_TOOLTIP = "(IIIIII)Lorg/joml/Vector2ic;";

    public static final String DESC_TOAST_EXTRACT = "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V";

    public static final String DESC_BS_MAIN_PASS =
        "(Lnet/minecraft/client/renderer/LevelRenderer;"
        + "Lnet/minecraft/client/renderer/state/level/LevelRenderState;"
        + "Lnet/minecraft/client/renderer/LevelTargetBundle;"
        + "Lcom/mojang/blaze3d/pipeline/RenderTarget;"
        + "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;"
        + "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;"
        + "Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Z)Z";

    public static final String DESC_BS_REDIRECT_PIPELINE =
        "(Lcom/mojang/blaze3d/pipeline/RenderPipeline;"
        + "Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout$Subpass;)"
        + "Lcom/mojang/renderpearl/api/pipeline/CompiledRenderPipeline;";

    public static final String DESC_LOD_PREPARE =
        "(Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V";

    public static final String DESC_LOD_RENDER_PASS =
        "(Lcom/mojang/renderpearl/api/commands/RenderPass;"
        + "Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V";

    public static final String DESC_LOD_RENDER_OIT =
        "(Lcom/mojang/blaze3d/pipeline/RenderTarget;"
        + "Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V";

    public static final String DESC_OPAQUE_DEPTH_CLASSIC =
        "(Lcom/mojang/renderpearl/api/commands/RenderPass;"
        + "Lcom/mojang/blaze3d/pipeline/RenderTarget;"
        + "Lnet/minecraft/client/renderer/LevelTargetBundle;"
        + "Lcom/mojang/renderpearl/api/textures/GpuSampler;)"
        + "Lcom/mojang/renderpearl/api/commands/RenderPass;";

    public static final String DESC_OPAQUE_DEPTH_OIT =
        "(Lcom/mojang/blaze3d/pipeline/RenderTarget;)V";

    public static final String DESC_FOG_UPDATE_BUFFER =
        "(Lnet/minecraft/client/renderer/fog/FogData;)V";

    private static final String DESC_LR_MAIN_LAMBDA =
        "(Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"
        + "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;"
        + "ZLnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;ZZ)V";

    public static final String DESC_CONTAINER_CHANGED = "(Lnet/minecraft/world/Container;)V";

    public static final String DESC_TRUNCATE_REGISTRY_BACKING =
        "(ILjava/lang/Object;Ljava/lang/Object;Ljava/util/Map;Ljava/util/Map;"
        + "Ljava/util/Map;Ljava/util/Map;Ljava/util/Map;Ljava/util/Set;)V";
    public static final String DESC_TRUNCATE_ID_MAPPER_BACKING = "(ILjava/util/List;Ljava/lang/Object;)V";
    public static final String DESC_TRUNCATE_LIST = "(Ljava/util/List;I)V";
    public static final String DESC_COPY_IDENTITY_KEY_SET = "(Ljava/util/Map;)Ljava/util/Set;";
    public static final String DESC_PRUNE_STAT_TYPE_MAP = "(Lnet/minecraft/core/Registry;Ljava/util/Map;)I";

    private static final Hook GAME_SHUTDOWN_HOOK = Hook.redirectInvoke(
        "main", "([Ljava/lang/String;)V",
        InvokeMatch.first("java/lang/Runtime", "addShutdownHook", "(Ljava/lang/Thread;)V"),
        AGENT_BOOT, "addGameShutdownHook", "(Ljava/lang/Runtime;Ljava/lang/Thread;)V");

    private static Hook containerDirtyTail(String methodName, String methodDesc) {
        return Hook.tail(methodName, methodDesc, ADAPTER, "onContainerBlockEntityChanged",
            DESC_CONTAINER_CHANGED, Arg.THIS);
    }

    private static final Map<String, List<Hook>> COMMON_HOOKS = Map.ofEntries(
        Map.entry(CLS_BOOTSTRAP, List.of(
            Hook.tail("wrapStreams", "()V",
                ADAPTER, "onBootstrapStreamsWrapped", "()V")
        )),
        Map.entry(CLS_WORLD_DIMENSIONS, List.of(
            Hook.tailFilterReturn(
                "bake",
                DESC_WORLD_DIMENSIONS_BAKE,
                ADAPTER, "filterBakedDimensions",
                DESC_FILTER_BAKED_DIMENSIONS,
                Arg.aload(1))
        )),
        Map.entry(CLS_REGISTRY_BUILDER, List.of(
            Hook.beforeInvoke(
                "bootStrap", "()V",
                InvokeMatch.first(CLS_REGISTRY_BUILDER, "freeze", "()V"),
                ADAPTER, "onBeforeRegistryFreeze", "()V")
        )),
        Map.entry(CLS_SERVER, List.of(
            // Apply WorldWrite.set_game_rule_default only when GameRuleMap.TYPE has no saved file
            // yet and initialGameRules (arg 5) is empty (fresh dedicated-server world).
            Hook.redirectInvoke(
                "<init>",
                "(Ljava/lang/Thread;Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;Lnet/minecraft/server/packs/repository/PackRepository;Lnet/minecraft/server/WorldStem;Ljava/util/Optional;Ljava/net/Proxy;Lcom/mojang/datafixers/DataFixer;Lnet/minecraft/server/Services;Lnet/minecraft/server/level/progress/LevelLoadListener;ZLnet/minecraft/server/notifications/NotificationManager;J)V",
                InvokeMatch.all(
                    "net/minecraft/world/level/storage/SavedDataStorage",
                    "computeIfAbsent",
                    "(Lnet/minecraft/world/level/saveddata/SavedDataType;)Lnet/minecraft/world/level/saveddata/SavedData;"),
                GAME_RULES, "computeSavedDataWithDefaults",
                "(Lnet/minecraft/world/level/storage/SavedDataStorage;Lnet/minecraft/world/level/saveddata/SavedDataType;Ljava/util/Optional;)Lnet/minecraft/world/level/saveddata/SavedData;",
                Arg.aload(5)),
            Hook.head("loadLevel", "()V",
                ADAPTER, "onBeforeServerLoadLevel", "(Lnet/minecraft/server/MinecraftServer;)V", Arg.THIS),
            Hook.headVeto("setInitialSpawn",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/storage/ServerLevelData;ZZLnet/minecraft/server/level/progress/LevelLoadListener;)V",
                WORLD_SPAWN, "onSetInitialSpawn",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/storage/ServerLevelData;ZZ)Z",
                Arg.aload(0), Arg.aload(1), Arg.iload(2), Arg.iload(3)),
            Hook.head("prepareLevels", "()V",
                STAGED_CHUNK_GEN, "onBeforePrepareLevels", "(Lnet/minecraft/server/MinecraftServer;)V", Arg.THIS),
            Hook.tail("loadLevel", "()V",
                ADAPTER, "onServerLoadLevel", "(Lnet/minecraft/server/MinecraftServer;)V", Arg.THIS),
            Hook.tail("tickServer", "(Ljava/util/function/BooleanSupplier;)V",
                ADAPTER, "onServerTick", "(Lnet/minecraft/server/MinecraftServer;)V", Arg.THIS),
            Hook.tail("saveAllChunks", "(ZZZ)Z",
                ADAPTER, "onServerSave", "(Lnet/minecraft/server/MinecraftServer;)V", Arg.THIS),
            // saveAllChunks says true even when a chunk could not be written. Runs on an IO thread.
            Hook.head("reportChunkSaveFailure",
                "(Ljava/lang/Throwable;Lnet/minecraft/world/level/chunk/storage/RegionStorageInfo;Lnet/minecraft/world/level/ChunkPos;)V",
                ADAPTER, "onChunkSaveFailure", "()V"),
            // Mark shutdown start and flush deferred chunk-gen before removeAllForShutdown/saveAllChunks,
            // and tear down world_dir on exit (normal return or thrown exception).
            Hook.head("stopServer", "()V",
                ADAPTER, "onBeforeServerStop", "(Lnet/minecraft/server/MinecraftServer;)V", Arg.THIS),
            Hook.exit("stopServer", "()V",
                ADAPTER, "onServerStop", "(Lnet/minecraft/server/MinecraftServer;)V", Arg.THIS)
        )),
        Map.entry(CLS_LEVEL_CHUNK, List.of(
            // Only called when promoting a newly generated ProtoChunk; saved FULL chunks reload
            // through the 9-arg constructor wrapped in ImposterProtoChunk.
            Hook.tail(
                "<init>",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ProtoChunk;Lnet/minecraft/world/level/chunk/LevelChunk$PostLoadProcessor;)V",
                ADAPTER, "onLevelChunkPromoted",
                "(Lnet/minecraft/world/level/chunk/LevelChunk;)V",
                Arg.THIS),
            Hook.tail(
                "setUnsavedListener",
                "(Lnet/minecraft/world/level/chunk/LevelChunk$UnsavedListener;)V",
                ADAPTER, "onLevelChunkUnsavedListenerSet",
                "(Lnet/minecraft/world/level/chunk/LevelChunk;)V",
                Arg.THIS),
            Hook.tail("setLoaded", "(Z)V",
                ADAPTER, "onLevelChunkSetLoaded", "(Lnet/minecraft/world/level/chunk/LevelChunk;Z)V",
                Arg.THIS, Arg.iload(1)),
            // Snapshot the pre-change state while a server BlockItem.place is capturing for
            // potential HOOK_BLOCK_PLACE rollback (single volatile-int fast path otherwise).
            Hook.beforeInvoke(
                "setBlockState",
                "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Lnet/minecraft/world/level/block/state/BlockState;",
                InvokeMatch.first(
                    "net/minecraft/world/level/chunk/LevelChunkSection",
                    "setBlockState",
                    "(IIILnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/world/level/block/state/BlockState;"),
                ADAPTER, "onBeforeLevelChunkSetBlock",
                "(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)V",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.iload(3)),
            // Right after the section itself changed, before neighbours and entities can react to it.
            Hook.afterInvoke(
                "setBlockState",
                "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Lnet/minecraft/world/level/block/state/BlockState;",
                InvokeMatch.first(
                    "net/minecraft/world/level/chunk/LevelChunkSection",
                    "setBlockState",
                    "(IIILnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/world/level/block/state/BlockState;"),
                ENTITY_MOVES, "onBlockSet",
                "(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)V",
                Arg.THIS, Arg.aload(1), Arg.aload(2)),
            // Fire after markUnsaved so no-op setBlockState calls (air->air or identical state) are skipped.
            Hook.afterInvoke(
                "setBlockState",
                "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Lnet/minecraft/world/level/block/state/BlockState;",
                InvokeMatch.first(CLS_LEVEL_CHUNK, "markUnsaved", "()V"),
                ADAPTER, "onLevelChunkBlockChanged",
                "(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/core/BlockPos;)V",
                Arg.THIS, Arg.aload(1)),
            // Fire after blockEntities.put so rejected early returns are skipped; covers addAndRegisterBlockEntity too.
            Hook.afterInvoke(
                "setBlockEntity",
                "(Lnet/minecraft/world/level/block/entity/BlockEntity;)V",
                InvokeMatch.first("java/util/Map", "put", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"),
                ADAPTER, "onLevelChunkSetBlockEntity",
                "(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/world/level/block/entity/BlockEntity;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.head(
                "removeBlockEntity",
                "(Lnet/minecraft/core/BlockPos;)V",
                BLOCK_OPS, "onBeforeRemoveBlockEntity",
                "(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/core/BlockPos;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.tail(
                "removeBlockEntity",
                "(Lnet/minecraft/core/BlockPos;)V",
                ADAPTER, "onLevelChunkRemoveBlockEntity",
                "(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/core/BlockPos;)V",
                Arg.THIS, Arg.aload(1)),
            // Covers LevelChunk.replaceWithPacketData clearing old block entities without removeBlockEntity.
            Hook.tail(
                "clearAllBlockEntities",
                "()V",
                ADAPTER, "onLevelChunkClearBlockEntities",
                "(Lnet/minecraft/world/level/chunk/LevelChunk;)V",
                Arg.THIS)
        )),
        Map.entry(CLS_BLOCK_ENTITY, List.of(
            // Both instance BlockEntity.setChanged() and static server-tick callers (furnace, hopper, brewing stand)
            // funnel through this protected static overload.
            Hook.tail(
                "setChanged",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)V",
                ADAPTER, "onBlockEntityChanged",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)V",
                Arg.aload(0), Arg.aload(1), Arg.aload(2)),
            // ClientPacketListener.handleBlockEntityData and LevelChunk.replaceWithPacketData update
            // existing block entities via loadWithComponents without calling setChanged().
            Hook.tail(
                "loadWithComponents",
                "(Lnet/minecraft/world/level/storage/ValueInput;)V",
                ADAPTER, "onBlockEntityLoaded",
                "(Lnet/minecraft/world/level/block/entity/BlockEntity;)V",
                Arg.THIS)
        )),
        // Vanilla Container block-entity slot mutators that can skip BlockEntity.setChanged() in 26.4.1
        // (for example via /item replace, /item modify, and /loot replace, which call Container.setItem
        // without setChanged()). Notify Marrow's mirror directly without calling vanilla setChanged().
        Map.entry(CLS_BASE_CONTAINER_BLOCK_ENTITY, List.of(
            containerDirtyTail("removeItemNoUpdate", "(I)Lnet/minecraft/world/item/ItemStack;"),
            containerDirtyTail("clearContent", "()V")
        )),
        Map.entry(CLS_ABSTRACT_FURNACE_BLOCK_ENTITY, List.of(
            // Vanilla only calls setChanged() on slot 0 when the item/components change; fuel (1),
            // output (2), and same-item slot-0 count changes skip it (furnace, blast furnace, smoker).
            containerDirtyTail("setItem", "(ILnet/minecraft/world/item/ItemStack;)V"),
            Hook.headVeto(
                "consumeFuel",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/NonNullList;Lnet/minecraft/world/item/ItemStack;)V",
                ENTITY_CONTROL, "onFurnaceConsumeFuel",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/NonNullList;Lnet/minecraft/world/item/ItemStack;)Z",
                Arg.aload(0), Arg.aload(1), Arg.aload(2), Arg.aload(3))
        )),
        Map.entry(CLS_HOPPER_BLOCK_ENTITY, List.of(
            // Both overrides bypass BaseContainerBlockEntity and never call setChanged().
            containerDirtyTail("setItem", "(ILnet/minecraft/world/item/ItemStack;)V"),
            containerDirtyTail("removeItem", "(II)Lnet/minecraft/world/item/ItemStack;")
        )),
        Map.entry(CLS_DISPENSER_BLOCK_ENTITY, List.of(
            // Merging into an existing stack calls ItemStack.grow without setChanged() (dispenser, dropper).
            containerDirtyTail("insertItem", "(Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/world/item/ItemStack;")
        )),
        Map.entry(CLS_CHISELED_BOOKSHELF_BLOCK_ENTITY, List.of(
            // updateState calls level.setBlockAndUpdate and gameEvent without calling setChanged().
            containerDirtyTail("setItem", "(ILnet/minecraft/world/item/ItemStack;)V"),
            containerDirtyTail("removeItem", "(II)Lnet/minecraft/world/item/ItemStack;")
        )),
        Map.entry(CLS_LIST_BACKED_CONTAINER, List.of(
            // Default mutators shared by ShelfBlockEntity and ChiseledBookShelfBlockEntity.
            containerDirtyTail("setItemNoUpdate", "(ILnet/minecraft/world/item/ItemStack;)V"),
            containerDirtyTail("removeItemNoUpdate", "(I)Lnet/minecraft/world/item/ItemStack;"),
            containerDirtyTail("clearContent", "()V")
        )),
        Map.entry(CLS_DECORATED_POT_BLOCK_ENTITY, List.of(
            // ContainerSingleItem.setItem/removeItem/removeItemNoUpdate/clearContent route here without setChanged().
            containerDirtyTail("setTheItem", "(Lnet/minecraft/world/item/ItemStack;)V"),
            containerDirtyTail("splitTheItem", "(I)Lnet/minecraft/world/item/ItemStack;")
        )),
        Map.entry(CLS_JUKEBOX_BLOCK_ENTITY, List.of(
            // JukeboxSongPlayer.stop skips onSongChanged/setChanged() when song is already null
            // (non-disc /item replace or clearing a finished disc). splitTheItem delegates here too.
            containerDirtyTail("setTheItem", "(Lnet/minecraft/world/item/ItemStack;)V")
        )),
        Map.entry(CLS_SERVER_CHUNK_CACHE, List.of(
            Hook.tail(
                "onLightUpdate",
                "(Lnet/minecraft/world/level/LightLayer;Lnet/minecraft/core/SectionPos;)V",
                ADAPTER, "onServerLightUpdate",
                "(Lnet/minecraft/server/level/ServerChunkCache;Lnet/minecraft/core/SectionPos;)V",
                Arg.THIS, Arg.aload(2)),
            // #3332: defer drainServerCommands() while DistanceManager.forEachEntityTickingChunk
            // iterates SimulationChunkTracker.chunks so commands drained from randomTick hooks
            // (e.g. CMD_TELEPORT, CMD_EXEC /forceload) cannot mutate the map mid-iteration.
            Hook.redirectInvoke(
                "tickChunks",
                "(Lnet/minecraft/util/profiling/ProfilerFiller;)V",
                InvokeMatch.first(
                    CLS_CHUNK_MAP,
                    "forEachBlockTickingChunk",
                    "(Ljava/util/function/Consumer;)V"),
                ADAPTER, "onTickBlockTickingChunks",
                "(Lnet/minecraft/server/level/ChunkMap;Ljava/util/function/Consumer;)V")
        )),
        Map.entry(CLS_CHUNK_MAP, List.of(
            Hook.tail(
                "<init>",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;Lcom/mojang/datafixers/DataFixer;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplateManager;Ljava/util/concurrent/Executor;Lnet/minecraft/util/thread/BlockableEventLoop;Lnet/minecraft/world/level/chunk/LightChunkGetter;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/world/level/entity/ChunkStatusUpdateListener;Lnet/minecraft/world/level/TicketStorage;IZ)V",
                WORLD_QUERY, "onChunkMapInit",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;)V",
                Arg.aload(1), Arg.aload(2)),
            Hook.tail(
                "resendBiomesForChunks",
                "(Ljava/util/List;)V",
                ADAPTER, "onServerBiomesChanged",
                "(Ljava/util/List;)V",
                Arg.aload(1)),
            Hook.tail(
                "onFullChunkStatusChange",
                "(Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/server/level/FullChunkStatus;)V",
                ADAPTER, "onServerFullChunkStatusChange",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/server/level/FullChunkStatus;)V",
                Arg.field(CLS_CHUNK_MAP, "level", "Lnet/minecraft/server/level/ServerLevel;"),
                Arg.aload(1),
                Arg.aload(2)),
            Hook.tail(
                "markChunkPendingToSend",
                "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/chunk/LevelChunk;)V",
                ADAPTER, "onServerChunkWatch",
                "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/chunk/LevelChunk;)V",
                Arg.aload(0), Arg.aload(1))
        )),
        Map.entry(CLS_COMMANDS, List.of(
            Hook.headVeto(
                "performCommand",
                "(Lnet/minecraft/commands/CommandSourceStack;Lnet/minecraft/commands/ParseBox$Result;Ljava/lang/String;)V",
                ADAPTER, "onCommand",
                "(Lnet/minecraft/commands/CommandSourceStack;Ljava/lang/String;)Z",
                Arg.aload(0), Arg.aload(2)),
            Hook.tail(
                "registerVanillaCommands",
                "(Lcom/mojang/brigadier/CommandDispatcher;Lnet/minecraft/commands/Commands$CommandSelection;Lnet/minecraft/commands/CommandBuildContext;)V",
                BRIGADIER, "onRegisterServerCommands",
                "(Lcom/mojang/brigadier/CommandDispatcher;)V",
                Arg.aload(0))
        )),
        Map.entry(CLS_LIVING_ENTITY, List.of(
            // #4029: keep non-bed sleepers started by WorldWrite.player_sleep_at asleep (server-only in LivingEntity.tick).
            Hook.tailFilterReturn(
                "checkBedExists", "()Z",
                SERVER_POLICY, "filterCheckBedExists",
                "(ZLnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.THIS),
            Hook.headVeto(
                "setSprinting", "(Z)V",
                SERVER_POLICY, "shouldBlockSetSprinting",
                "(Lnet/minecraft/world/entity/LivingEntity;Z)Z",
                Arg.THIS, Arg.iload(1)),
            Hook.redirectInvoke(
                "<init>",
                "(Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/world/level/Level;)V",
                InvokeMatch.first(
                    CLS_DEFAULT_ATTRIBUTES,
                    "getSupplier",
                    "(Lnet/minecraft/world/entity/EntityType;)Lnet/minecraft/world/entity/ai/attributes/AttributeSupplier;"),
                ADAPTER, "resolveEntityAttributes",
                "(Lnet/minecraft/world/entity/EntityType;)Lnet/minecraft/world/entity/ai/attributes/AttributeSupplier;"),
            Hook.headFilterFloatOrVeto(
                "hurtServer",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Z",
                ADAPTER, "onLivingHurt",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)F",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.fload(3)),
            // Dispatch opt-in, non-cancellable .HitBlocked when LivingEntity.applyItemBlocking absorbs > 0 damage.
            Hook.redirectInvoke(
                "hurtServer",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Z",
                InvokeMatch.first(
                    CLS_LIVING_ENTITY,
                    "applyItemBlocking",
                    "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Ljava/util/Optional;"),
                ENTITY_TRAITS, "onApplyItemBlocking",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Ljava/util/Optional;"),
            Hook.redirectInvoke(
                "completeUsingItem",
                "()V",
                InvokeMatch.first(
                    "net/minecraft/world/item/ItemStack",
                    "finishUsingItem",
                    "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/LivingEntity;)Lnet/minecraft/world/item/ItemStack;"),
                ITEM_COMPONENTS, "onFinishUsingItem",
                "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/LivingEntity;)Lnet/minecraft/world/item/ItemStack;"),
            Hook.headVeto(
                "checkTotemDeathProtection",
                "(Lnet/minecraft/world/damagesource/DamageSource;)Z",
                ENTITY_INSPECT, "onCheckTotemDeathProtection",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/damagesource/DamageSource;)Z",
                false, true,
                Arg.THIS, Arg.aload(1)),
            Hook.head(
                "die",
                "(Lnet/minecraft/world/damagesource/DamageSource;)V",
                ENTITY_INSPECT, "onLivingDie",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/damagesource/DamageSource;)V",
                Arg.THIS, Arg.aload(1)),
            // Record server-confirmed client-side damage events (no-op on server levels and dedicated servers).
            Hook.head(
                "handleDamageEvent",
                "(Lnet/minecraft/world/damagesource/DamageSource;)V",
                BIOME_CLIMATE, "onLivingHandleDamageEvent",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/damagesource/DamageSource;)V",
                Arg.THIS, Arg.aload(1)),
            // Skip vanilla item/XP drops for OUT_SUPPRESS_VANILLA_DROPS or DMG_EX_SUPPRESS_DROPS.
            Hook.headVeto(
                "dropAllDeathLoot",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;)V",
                ADAPTER, "shouldSuppressDeathLoot",
                "(Lnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.THIS),
            Hook.tailFilterReturn(
                "canFreeze",
                "()Z",
                ATTRIBUTES, "filterCanFreeze",
                "(ZLnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.THIS),
            Hook.tailFilterReturn(
                "canGlide",
                "()Z",
                ATTRIBUTES, "filterCanGlide",
                "(ZLnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.THIS),
            Hook.tailFilterReturn(
                "isLookingAtMe",
                "(Lnet/minecraft/world/entity/LivingEntity;DZZ[D)Z",
                ATTRIBUTES, "filterIsLookingAtMe",
                "(ZLnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.aload(1)),
            Hook.tailFilterReturn(
                "canStandOnFluid",
                "(Lnet/minecraft/world/level/material/FluidState;)Z",
                ENTITY_TRAITS, "filterCanStandOnFluid",
                "(ZLnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/level/material/FluidState;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.tailFilterReturn(
                "getLiquidCollisionShape",
                "()Lnet/minecraft/world/phys/shapes/VoxelShape;",
                ENTITY_TRAITS, "filterLiquidCollisionShape",
                "(Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/entity/LivingEntity;)Lnet/minecraft/world/phys/shapes/VoxelShape;",
                Arg.THIS),
            Hook.tailFilterReturn(
                "shouldTravelInFluid",
                "(Lnet/minecraft/world/level/material/FluidState;)Z",
                ENTITY_TRAITS, "filterShouldTravelInFluid",
                "(ZLnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/level/material/FluidState;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.headVeto(
                "travel",
                "(Lnet/minecraft/world/phys/Vec3;)V",
                ENTITY_TRAITS, "onLivingTravelAirSwim",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/phys/Vec3;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.redirectInvoke(
                "travelInAir",
                "(Lnet/minecraft/world/phys/Vec3;)V",
                InvokeMatch.first("net/minecraft/world/level/block/Block", "getFriction", "()F"),
                ENTITY_TRAITS, "getBlockFriction",
                "(Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/core/BlockPos;)F",
                Arg.THIS, Arg.aload(2)),
            Hook.redirectInvoke(
                "travelInWater",
                "(Lnet/minecraft/world/phys/Vec3;DZD)V",
                InvokeMatch.first(CLS_LIVING_ENTITY, "moveRelative", "(FLnet/minecraft/world/phys/Vec3;)V"),
                ENTITY_TRAITS, "onWaterMoveRelative",
                "(Lnet/minecraft/world/entity/LivingEntity;FLnet/minecraft/world/phys/Vec3;)V"),
            Hook.redirectInvoke(
                "jumpInLiquid",
                "(Ljava/util/List;)V",
                InvokeMatch.first(CLS_LIVING_ENTITY, "addDeltaMovement", "(DDD)V"),
                ENTITY_TRAITS, "onJumpInLiquid",
                "(Lnet/minecraft/world/entity/LivingEntity;DDD)V"),
            Hook.redirectInvoke(
                "dropExperience",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;)V",
                InvokeMatch.first("net/minecraft/world/entity/ExperienceOrb", "award",
                    "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/phys/Vec3;I)V"),
                ENTITY_TRAITS, "onDropExperienceAward",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/phys/Vec3;ILnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/entity/Entity;)V",
                Arg.THIS, Arg.aload(2)),
            Hook.redirectInvoke(
                "tickEffects",
                "()V",
                InvokeMatch.all("net/minecraft/world/level/Level", "addParticle",
                    "(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V"),
                ENTITY_TRAITS, "onEffectAddParticle",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/particles/ParticleOptions;DDDDDDLnet/minecraft/world/entity/LivingEntity;)V",
                Arg.THIS),
            Hook.tailFilterReturn(
                "hurtServer",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Z",
                ENTITY_TRAITS, "onAfterHurtServer",
                "(ZLnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.THIS),
            Hook.tail(
                "handleDamageEvent",
                "(Lnet/minecraft/world/damagesource/DamageSource;)V",
                ENTITY_TRAITS, "onAfterHandleDamageEvent",
                "(Lnet/minecraft/world/entity/LivingEntity;)V",
                Arg.THIS),
            Hook.beforeInvoke(
                "actuallyHurt",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)V",
                InvokeMatch.first(CLS_LIVING_ENTITY, "setHealth", "(F)V"),
                ENTITY_TRAITS, "onLivingActuallyHurt",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)V",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.fload(3)),
            Hook.redirectInvoke(
                "getDamageAfterArmorAbsorb",
                "(Lnet/minecraft/world/damagesource/DamageSource;F)F",
                InvokeMatch.first("net/minecraft/world/damagesource/CombatRules", "getDamageAfterAbsorb",
                    "(Lnet/minecraft/world/entity/LivingEntity;FLnet/minecraft/world/damagesource/DamageSource;FF)F"),
                PROJECTILES, "applyArmorPierceAbsorb",
                "(Lnet/minecraft/world/entity/LivingEntity;FLnet/minecraft/world/damagesource/DamageSource;FF)F"),
            Hook.tailFilterReturn(
                "onClimbable", "()Z",
                BLOCK_LIFECYCLE, "filterOnClimbable",
                "(ZLnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.THIS),
            Hook.redirectInvoke(
                "handleOnClimbable",
                "(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;",
                InvokeMatch.all("java/lang/Math", "clamp", "(DDD)D"),
                ENTITY_TRAITS, "clampClimbHorizontal",
                "(DDDLnet/minecraft/world/entity/LivingEntity;)D",
                Arg.THIS),
            Hook.redirectInvoke(
                "handleOnClimbable",
                "(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;",
                InvokeMatch.first("java/lang/Math", "max", "(DD)D"),
                ENTITY_TRAITS, "clampClimbDescent",
                "(DDLnet/minecraft/world/entity/LivingEntity;)D",
                Arg.THIS),
            Hook.redirectInvoke(
                "getDamageAfterMagicAbsorb",
                "(Lnet/minecraft/world/damagesource/DamageSource;F)F",
                InvokeMatch.first("net/minecraft/world/damagesource/CombatRules", "getDamageAfterMagicAbsorb",
                    "(FF)F"),
                ENTITY_TRAITS, "applyMagicAbsorb",
                "(FFLnet/minecraft/world/entity/LivingEntity;)F",
                Arg.THIS),
            Hook.tailFilterReturn(
                "getEntityBounciness",
                "()D",
                ENTITY_TRAITS, "filterEntityBounciness",
                "(DLnet/minecraft/world/entity/LivingEntity;)D",
                Arg.THIS),
            Hook.headVeto(
                "causeFallDamage",
                "(DFLnet/minecraft/world/damagesource/DamageSource;)Z",
                ENTITY_TRAITS, "shouldCancelBouncyFallDamage",
                "(Lnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.THIS)
        )),
        Map.entry(CLS_PISTON_STRUCTURE_RESOLVER, List.of(
            Hook.tailFilterReturn(
                "isSticky",
                "(Lnet/minecraft/world/level/block/state/BlockState;)Z",
                BLOCK_EXTRAS, "filterPistonIsSticky",
                "(ZLnet/minecraft/world/level/block/state/BlockState;)Z",
                Arg.aload(0)),
            Hook.tailFilterReturn(
                "canStickToEachOther",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;)Z",
                BLOCK_EXTRAS, "filterPistonCanStick",
                "(ZLnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;)Z",
                Arg.aload(0), Arg.aload(1))
        )),
        Map.entry(CLS_FLOWER_POT_BLOCK, List.of(
            Hook.tail(
                "<clinit>", "()V",
                FLOWER_POTS, "onFlowerPotClinit",
                "(Ljava/util/Map;)V",
                Arg.staticField(CLS_FLOWER_POT_BLOCK, "POTTED_BY_CONTENT", "Ljava/util/Map;"))
        )),
        Map.entry(CLS_PIGLIN_AI, List.of(
            Hook.tailFilterReturn(
                "isWearingSafeArmor",
                "(Lnet/minecraft/world/entity/LivingEntity;)Z",
                ATTRIBUTES, "filterPiglinSafe",
                "(ZLnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.aload(0))
        )),
        Map.entry(CLS_ITEM_ENTITY, List.of(
            Hook.headFilterFloatOrVeto(
                "hurtServer",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Z",
                BLOCK_EXTRAS, "onItemEntityHurt",
                "(Lnet/minecraft/world/entity/item/ItemEntity;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)F",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.fload(3)),
            Hook.redirectInvoke(
                "playerTouch",
                "(Lnet/minecraft/world/entity/player/Player;)V",
                InvokeMatch.first(
                    "net/minecraft/world/entity/player/Inventory",
                    "add",
                    "(Lnet/minecraft/world/item/ItemStack;)Z"),
                PICKUP_ANVIL, "onItemEntityInventoryAdd",
                "(Lnet/minecraft/world/entity/player/Inventory;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/item/ItemEntity;Lnet/minecraft/world/entity/player/Player;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.redirectInvoke(
                "tick", "()V",
                InvokeMatch.first("net/minecraft/world/level/block/Block", "getFriction", "()F"),
                BLOCK_EXTRAS, "getBlockFrictionBelow",
                "(Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/entity/Entity;)F",
                Arg.THIS),
            Hook.headVeto(
                "isMergable", "()Z",
                SERVER_POLICY, "shouldBlockItemMerge",
                "(Lnet/minecraft/world/entity/item/ItemEntity;)Z",
                Arg.THIS),
            Hook.redirectInvoke(
                "mergeWithNeighbours", "()V",
                InvokeMatch.first("net/minecraft/world/phys/AABB", "inflate", "(DDD)Lnet/minecraft/world/phys/AABB;"),
                SERVER_POLICY, "inflateItemMergeBox",
                "(Lnet/minecraft/world/phys/AABB;DDDLnet/minecraft/world/entity/item/ItemEntity;)Lnet/minecraft/world/phys/AABB;",
                Arg.THIS),
            // Opt-in .ItemLost (ITEM_LOST_DAMAGE): capture stack before ItemStack.onDestroyed can
            // mutate/clear it, then dispatch once after discard() completes.
            Hook.redirectInvoke(
                "hurtServer",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Z",
                InvokeMatch.first(
                    "net/minecraft/world/item/ItemStack",
                    "onDestroyed",
                    "(Lnet/minecraft/world/entity/item/ItemEntity;)V"),
                PICKUP_ANVIL, "onItemEntityBeforeDamageDestroy",
                "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/item/ItemEntity;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;)V",
                Arg.aload(1), Arg.aload(2)),
            Hook.redirectInvoke(
                "hurtServer",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Z",
                InvokeMatch.first(CLS_ITEM_ENTITY, "discard", "()V"),
                PICKUP_ANVIL, "onItemEntityDamageDiscard",
                "(Lnet/minecraft/world/entity/item/ItemEntity;)V"),
            // Opt-in .ItemLost (ITEM_LOST_AGE): ordinal 1 is the `age >= 6000` discard at the end
            // of ItemEntity.tick; ordinal 0 is the `getItem().isEmpty()` discard and stays untouched.
            Hook.redirectInvoke(
                "tick", "()V",
                new InvokeMatch(CLS_ITEM_ENTITY, "discard", "()V", 1),
                PICKUP_ANVIL, "onItemEntityAgeDiscard",
                "(Lnet/minecraft/world/entity/item/ItemEntity;)V"),
            Hook.tail(
                "tick", "()V",
                ENTITY_CONTROL, "onItemEntityTick",
                "(Lnet/minecraft/world/entity/item/ItemEntity;)V",
                Arg.THIS)
        )),
        Map.entry(CLS_MOB, List.of(
            Hook.tailFilterReturn(
                "canAttack", "(Lnet/minecraft/world/entity/LivingEntity;)Z",
                SERVER_POLICY, "filterMobCanAttack",
                "(ZLnet/minecraft/world/entity/Mob;Lnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.headVeto(
                "setTarget",
                "(Lnet/minecraft/world/entity/LivingEntity;)V",
                ENTITY_CONTROL, "shouldVetoMobSetTarget",
                "(Lnet/minecraft/world/entity/Mob;Lnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.THIS, Arg.aload(1)),
            // #1520: gate Mob.convertTo with SPAWN_KIND_ADDED before ConversionType.convert/discard so
            // cancelling keeps the old mob alive and intact; suppress duplicate check on its addFreshEntity.
            Hook.headVeto(
                "convertTo",
                "(Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/world/entity/ConversionParams;Lnet/minecraft/world/entity/EntitySpawnReason;Lnet/minecraft/world/entity/ConversionParams$AfterConversion;)Lnet/minecraft/world/entity/Mob;",
                SPAWN_HOOKS, "shouldVetoMobConvert",
                "(Lnet/minecraft/world/entity/Mob;Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/world/entity/EntitySpawnReason;)Z",
                Arg.THIS, Arg.aload(1), Arg.aload(3)),
            Hook.redirectInvoke(
                "convertTo",
                "(Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/world/entity/ConversionParams;Lnet/minecraft/world/entity/EntitySpawnReason;Lnet/minecraft/world/entity/ConversionParams$AfterConversion;)Lnet/minecraft/world/entity/Mob;",
                InvokeMatch.first(CLS_SERVER_LEVEL, "addFreshEntity", "(Lnet/minecraft/world/entity/Entity;)Z"),
                SPAWN_HOOKS, "onCheckedAddFreshEntity",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;)Z")
        )),
        // #1643: opt-in .ProjectileEvent (HIT_BLOCK / HIT_ENTITY) for watched vanilla projectiles.
        Map.entry(CLS_PROJECTILE, List.of(
            Hook.headVeto(
                "onHit",
                "(Lnet/minecraft/world/phys/HitResult;)V",
                PROJECTILES, "onProjectileHit",
                "(Lnet/minecraft/world/entity/projectile/Projectile;Lnet/minecraft/world/phys/HitResult;)Z",
                Arg.THIS, Arg.aload(1))
        )),
        // #2196: opt-in server-side swept projectile collision against moving block volumes.
        Map.entry(CLS_PROJECTILE_UTIL, List.of(
            Hook.redirectInvoke(
                "getHitResult",
                "(Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/entity/Entity;Ljava/util/function/Predicate;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/level/Level;FLnet/minecraft/world/level/ClipContext$Block;)Lnet/minecraft/world/phys/HitResult;",
                InvokeMatch.first(
                    "net/minecraft/world/level/Level",
                    "clipIncludingBorder",
                    "(Lnet/minecraft/world/level/ClipContext;)Lnet/minecraft/world/phys/BlockHitResult;"),
                BLOCK_COLLIDER, "clipProjectileIncludingBorder",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/ClipContext;Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/world/phys/BlockHitResult;",
                Arg.aload(1))
        )),
        Map.entry(CLS_ABSTRACT_ARROW, List.of(
            Hook.redirectInvoke(
                "tick",
                "()V",
                InvokeMatch.first(
                    "net/minecraft/world/level/Level",
                    "clipIncludingBorder",
                    "(Lnet/minecraft/world/level/ClipContext;)Lnet/minecraft/world/phys/BlockHitResult;"),
                BLOCK_COLLIDER, "clipProjectileIncludingBorder",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/ClipContext;Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/world/phys/BlockHitResult;",
                Arg.THIS),
            Hook.redirectInvoke(
                "onHitBlock",
                "(Lnet/minecraft/world/phys/BlockHitResult;)V",
                InvokeMatch.first(
                    "net/minecraft/world/level/Level",
                    "getBlockState",
                    "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"),
                BLOCK_COLLIDER, "resolveArrowHitBlockState",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/level/block/state/BlockState;",
                Arg.aload(1)),
            Hook.tailFilterReturn(
                "shouldFall",
                "()Z",
                BLOCK_COLLIDER, "filterArrowShouldFall",
                "(ZLnet/minecraft/world/entity/Entity;)Z",
                Arg.THIS),
            Hook.head(
                "playerTouch",
                "(Lnet/minecraft/world/entity/player/Player;)V",
                PICKUP_ANVIL, "enterArrowPlayerTouch", "()V"),
            Hook.exit(
                "playerTouch",
                "(Lnet/minecraft/world/entity/player/Player;)V",
                PICKUP_ANVIL, "exitArrowPlayerTouch", "()V"),
            Hook.redirectInvoke(
                "tryPickup",
                "(Lnet/minecraft/world/entity/player/Player;)Z",
                InvokeMatch.first(
                    "net/minecraft/world/entity/player/Inventory",
                    "add",
                    "(Lnet/minecraft/world/item/ItemStack;)Z"),
                PICKUP_ANVIL, "onArrowPickup",
                "(Lnet/minecraft/world/entity/player/Inventory;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/projectile/arrow/AbstractArrow;Lnet/minecraft/world/entity/player/Player;)Z",
                Arg.THIS, Arg.aload(1))
        )),
        Map.entry(CLS_INVENTORY, List.of(
            Hook.headVeto(
                "add",
                "(ILnet/minecraft/world/item/ItemStack;)Z",
                PICKUP_ANVIL, "onInventoryAdd",
                "(Lnet/minecraft/world/entity/player/Inventory;Lnet/minecraft/world/item/ItemStack;)Z",
                false, true,
                Arg.THIS, Arg.aload(2))
        )),
        Map.entry(CLS_ENDERMAN, List.of(
            Hook.headVeto(
                "teleport", "(DDD)Z",
                PLAYER_OPS, "shouldPreventEndermanTeleport",
                "(Lnet/minecraft/world/entity/LivingEntity;DDD)Z",
                Arg.THIS, Arg.dload(1), Arg.dload(3), Arg.dload(5))
        )),
        Map.entry(CLS_SHULKER, List.of(
            Hook.headVeto(
                "teleportSomewhere", "()Z",
                PLAYER_OPS, "shouldPreventTeleport",
                "(Lnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.THIS),
            Hook.redirectInvoke(
                "teleportSomewhere", "()Z",
                InvokeMatch.first("net/minecraft/world/level/block/state/BlockState", "is",
                    "(Lnet/minecraft/tags/TagKey;)Z"),
                PLAYER_OPS, "onShulkerTargetBlocked",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/tags/TagKey;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/core/BlockPos;)Z",
                Arg.THIS, Arg.aload(4))
        )),
        Map.entry(CLS_THROWN_ENDERPEARL, List.of(
            Hook.headVeto(
                "onHit", "(Lnet/minecraft/world/phys/HitResult;)V",
                PLAYER_OPS, "shouldPreventEnderPearlHit",
                "(Lnet/minecraft/world/entity/projectile/throwableitemprojectile/ThrownEnderpearl;)Z",
                Arg.THIS)
        )),
        Map.entry(CLS_TELEPORT_RANDOMLY_EFFECT, List.of(
            Hook.headVeto(
                "apply",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/LivingEntity;)Z",
                PLAYER_OPS, "shouldPreventTeleport",
                "(Lnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.aload(3)),
            Hook.redirectInvoke(
                "apply",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/LivingEntity;)Z",
                InvokeMatch.first(CLS_LIVING_ENTITY, "randomTeleport",
                    "(DDDZLnet/minecraft/tags/TagKey;)Z"),
                PLAYER_OPS, "onChorusRandomTeleport",
                "(Lnet/minecraft/world/entity/LivingEntity;DDDZLnet/minecraft/tags/TagKey;)Z")
        )),
        Map.entry(CLS_NODE_EVALUATOR, List.of(
            Hook.tailFilterReturn(
                "isBurningBlock",
                "(Lnet/minecraft/world/level/block/state/BlockState;)Z",
                BLOCK_EXTRAS, "filterIsBurningBlock",
                "(ZLnet/minecraft/world/level/block/state/BlockState;)Z",
                Arg.aload(0))
        )),
        Map.entry(CLS_ABSTRACT_THROWN_POTION, List.of(
            Hook.tail(
                "douseFire",
                "(Lnet/minecraft/core/BlockPos;)V",
                BLOCK_EXTRAS, "onPotionDouseFire",
                "(Lnet/minecraft/world/entity/projectile/throwableitemprojectile/AbstractThrownPotion;Lnet/minecraft/core/BlockPos;)V",
                Arg.THIS, Arg.aload(1))
        )),
        Map.entry(CLS_POWDER_SNOW_BLOCK, List.of(
            Hook.tailFilterReturn(
                "canEntityWalkOnPowderSnow",
                "(Lnet/minecraft/world/entity/Entity;)Z",
                ATTRIBUTES, "filterWalkOnPowderSnow",
                "(ZLnet/minecraft/world/entity/Entity;)Z",
                Arg.aload(0))
        )),
        Map.entry(CLS_ENDERMAN_TAKE_BLOCK_GOAL, List.of(
            Hook.redirectInvoke(
                "tick",
                "()V",
                InvokeMatch.first(
                    "net/minecraft/world/level/block/state/BlockState",
                    "is",
                    "(Lnet/minecraft/tags/TagKey;)Z"),
                SERVER_POLICY, "onEndermanCanTakeBlock",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/tags/TagKey;ZLnet/minecraft/world/entity/monster/Enderman;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)Z",
                Arg.iload(11),
                Arg.field(CLS_ENDERMAN_TAKE_BLOCK_GOAL, "enderman", "Lnet/minecraft/world/entity/monster/Enderman;"),
                Arg.aload(2),
                Arg.aload(6))
        )),
        Map.entry(CLS_ENDERMAN_LEAVE_BLOCK_GOAL, List.of(
            Hook.tailFilterReturn(
                "canPlaceBlock",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;)Z",
                SERVER_POLICY, "onEndermanCanPlaceBlock",
                "(ZLnet/minecraft/world/entity/monster/Enderman;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)Z",
                Arg.field(CLS_ENDERMAN_LEAVE_BLOCK_GOAL, "enderman", "Lnet/minecraft/world/entity/monster/Enderman;"),
                Arg.aload(1),
                Arg.aload(2),
                Arg.aload(3))
        )),
        Map.entry(CLS_BREAK_DOOR_GOAL, List.of(
            Hook.redirectInvoke(
                "tick",
                "()V",
                InvokeMatch.first(
                    CLS_BREAK_DOOR_GOAL,
                    "isValidDifficulty",
                    "(Lnet/minecraft/world/Difficulty;)Z"),
                SERVER_POLICY, "onBreakDoorCanBreak",
                "(Lnet/minecraft/world/entity/ai/goal/BreakDoorGoal;Lnet/minecraft/world/Difficulty;Ljava/util/function/Predicate;Lnet/minecraft/world/entity/Mob;Lnet/minecraft/core/BlockPos;)Z",
                Arg.field(CLS_BREAK_DOOR_GOAL, "validDifficulties", "Ljava/util/function/Predicate;"),
                Arg.field(CLS_BREAK_DOOR_GOAL, "mob", "Lnet/minecraft/world/entity/Mob;"),
                Arg.field(CLS_BREAK_DOOR_GOAL, "doorPos", "Lnet/minecraft/core/BlockPos;"))
        )),
        Map.entry(CLS_REMOVE_BLOCK_GOAL, List.of(
            Hook.redirectInvoke(
                "tick",
                "()V",
                InvokeMatch.first(
                    "net/minecraft/world/level/Level",
                    "removeBlock",
                    "(Lnet/minecraft/core/BlockPos;Z)Z"),
                SERVER_POLICY, "onRemoveBlockGoalRemove",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;ZLnet/minecraft/world/entity/Mob;)Z",
                Arg.field(CLS_REMOVE_BLOCK_GOAL, "removerMob", "Lnet/minecraft/world/entity/Mob;")),
            Hook.redirectInvoke(
                "tick",
                "()V",
                InvokeMatch.first(
                    "net/minecraft/world/level/Level",
                    "isClientSide",
                    "()Z"),
                SERVER_POLICY, "onRemoveBlockGoalSkipEffects",
                "(Lnet/minecraft/world/level/Level;)Z")
        )),
        Map.entry(CLS_FARMLAND_BLOCK, List.of(
            Hook.redirectInvoke(
                "fallOn",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;D)V",
                InvokeMatch.first(
                    CLS_FARMLAND_BLOCK,
                    "turnToBaseBlock",
                    "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)V"),
                BLOCK_LIFECYCLE, "onFarmlandTrample",
                "(Lnet/minecraft/world/level/block/FarmlandBlock;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;D)V",
                Arg.dload(5))
        )),
        Map.entry(CLS_APPLY_BONUS_COUNT, List.of(
            Hook.redirectInvoke(
                "run",
                "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/storage/loot/LootContext;)Lnet/minecraft/world/item/ItemStack;",
                InvokeMatch.first(
                    "net/minecraft/world/item/enchantment/EnchantmentHelper",
                    "getItemEnchantmentLevel",
                    "(Lnet/minecraft/core/Holder;Lnet/minecraft/world/item/ItemInstance;)I"),
                ATTRIBUTES, "getBonusEnchantmentLevel",
                "(Lnet/minecraft/core/Holder;Lnet/minecraft/world/item/ItemInstance;Lnet/minecraft/world/level/storage/loot/LootContext;)I",
                Arg.aload(2))
        )),
        Map.entry(CLS_ENCHANTED_COUNT_INCREASE, List.of(
            Hook.redirectInvoke(
                "run",
                "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/storage/loot/LootContext;)Lnet/minecraft/world/item/ItemStack;",
                InvokeMatch.first(
                    "net/minecraft/world/item/enchantment/EnchantmentHelper",
                    "getEnchantmentLevel",
                    "(Lnet/minecraft/core/Holder;Lnet/minecraft/world/entity/LivingEntity;)I"),
                ATTRIBUTES, "getLootingEnchantmentLevel",
                "(Lnet/minecraft/core/Holder;Lnet/minecraft/world/entity/LivingEntity;)I")
        )),
        Map.entry(CLS_LOOT_RANDOM_CHANCE_ENCHANTED, List.of(
            Hook.redirectInvoke(
                "test",
                "(Lnet/minecraft/world/level/storage/loot/LootContext;)Z",
                InvokeMatch.first(
                    CLS_ENCHANTMENT_HELPER,
                    "getEnchantmentLevel",
                    "(Lnet/minecraft/core/Holder;Lnet/minecraft/world/entity/LivingEntity;)I"),
                ATTRIBUTES, "getLootingEnchantmentLevel",
                "(Lnet/minecraft/core/Holder;Lnet/minecraft/world/entity/LivingEntity;)I")
        )),
        Map.entry(CLS_ENCHANTMENT_HELPER, List.of(
            // #4031: WorldWrite.weapon_ammo_rule Infinity ammo-saving (marks shot intangible in useAmmo).
            Hook.tailFilterReturn(
                "processAmmoUse",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;I)I",
                WEAPON_AMMO_RULES, "filterProcessAmmoUse",
                "(ILnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)I",
                Arg.aload(1), Arg.aload(2)),
            Hook.tailFilterReturn(
                "getFishingLuckBonus",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/Entity;)I",
                ENTITY_TRAITS, "filterFishingLuck",
                "(ILnet/minecraft/world/entity/Entity;)I",
                Arg.aload(2)),
            Hook.tailFilterReturn(
                "getFishingTimeReduction",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/Entity;)F",
                ENTITY_TRAITS, "filterFishingTimeReduction",
                "(FLnet/minecraft/world/entity/Entity;)F",
                Arg.aload(2))
        )),
        // #4027: lift only the distance check in MerchantMenu.stillValid for menus opened via WorldWrite.open_merchant_menu.
        Map.entry(CLS_MERCHANT_MENU, List.of(
            Hook.redirectInvoke(
                "stillValid",
                "(Lnet/minecraft/world/entity/player/Player;)Z",
                InvokeMatch.first(
                    "net/minecraft/world/item/trading/Merchant",
                    "stillValid",
                    "(Lnet/minecraft/world/entity/player/Player;)Z"),
                SERVER_POLICY, "isMerchantMenuStillValid",
                "(Lnet/minecraft/world/item/trading/Merchant;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/inventory/MerchantMenu;)Z",
                Arg.THIS)
        )),
        Map.entry(CLS_VILLAGER, List.of(
            Hook.redirectInvoke(
                "updateSpecialPrices",
                "(Lnet/minecraft/world/entity/player/Player;)V",
                InvokeMatch.first(CLS_VILLAGER, "getPlayerReputation", "(Lnet/minecraft/world/entity/player/Player;)I"),
                ENTITY_TRAITS, "getVillagerReputation",
                "(Lnet/minecraft/world/entity/npc/villager/Villager;Lnet/minecraft/world/entity/player/Player;)I"),
            // Fire opt-in, non-cancellable .TradePrices after the vanilla pricing loop in
            // Villager.updateSpecialPrices and before getTradingPlayer() / updateSellItem() /
            // sendMerchantOffers() so both screen-open and mid-trade refreshes send modified prices.
            Hook.beforeInvoke(
                "updateSpecialPrices",
                "(Lnet/minecraft/world/entity/player/Player;)V",
                InvokeMatch.first(CLS_VILLAGER, "getTradingPlayer", "()Lnet/minecraft/world/entity/player/Player;"),
                VILLAGER_POI, "onUpdateSpecialPrices",
                "(Lnet/minecraft/world/entity/npc/villager/Villager;Lnet/minecraft/world/entity/player/Player;)V",
                Arg.THIS, Arg.aload(1))
        )),
        Map.entry(CLS_CREEPER, List.of(
            Hook.tail(
                "registerGoals", "()V",
                ENTITY_TRAITS, "onCreeperRegisterGoals",
                "(Lnet/minecraft/world/entity/monster/Creeper;)V",
                Arg.THIS)
        )),
        Map.entry(CLS_IRON_GOLEM, List.of(
            Hook.tailFilterReturn(
                "canAttack", "(Lnet/minecraft/world/entity/LivingEntity;)Z",
                SERVER_POLICY, "filterMobCanAttack",
                "(ZLnet/minecraft/world/entity/Mob;Lnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.THIS, Arg.aload(1))
        )),
        Map.entry(CLS_DOLPHIN, List.of(
            Hook.tailFilterReturn(
                "canAttack", "(Lnet/minecraft/world/entity/LivingEntity;)Z",
                SERVER_POLICY, "filterMobCanAttack",
                "(ZLnet/minecraft/world/entity/Mob;Lnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.THIS, Arg.aload(1))
        )),
        Map.entry(CLS_BREEZE, List.of(
            Hook.tailFilterReturn(
                "canAttack", "(Lnet/minecraft/world/entity/LivingEntity;)Z",
                SERVER_POLICY, "filterMobCanAttack",
                "(ZLnet/minecraft/world/entity/Mob;Lnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.THIS, Arg.aload(1))
        )),
        Map.entry(CLS_ABSTRACT_ILLAGER, List.of(
            Hook.tailFilterReturn(
                "canAttack", "(Lnet/minecraft/world/entity/LivingEntity;)Z",
                SERVER_POLICY, "filterMobCanAttack",
                "(ZLnet/minecraft/world/entity/Mob;Lnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.THIS, Arg.aload(1))
        )),
        Map.entry(CLS_WARDEN, List.of(
            Hook.tailFilterReturn(
                "canAttack", "(Lnet/minecraft/world/entity/LivingEntity;)Z",
                SERVER_POLICY, "filterMobCanAttack",
                "(ZLnet/minecraft/world/entity/Mob;Lnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.THIS, Arg.aload(1))
        )),
        Map.entry(CLS_TAMABLE_ANIMAL, List.of(
            Hook.tailFilterReturn(
                "canAttack", "(Lnet/minecraft/world/entity/LivingEntity;)Z",
                SERVER_POLICY, "filterMobCanAttack",
                "(ZLnet/minecraft/world/entity/Mob;Lnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.tailFilterReturn(
                "unableToMoveToOwner", "()Z",
                ENTITY_TRAITS, "filterUnableToMoveToOwner",
                "(ZLnet/minecraft/world/entity/TamableAnimal;)Z",
                Arg.THIS)
        )),
        Map.entry(CLS_SIT_WHEN_ORDERED_TO_GOAL, List.of(
            Hook.tailFilterReturn(
                "canUse", "()Z",
                ENTITY_TRAITS, "filterSitWhenOrderedCanUse",
                "(ZLnet/minecraft/world/entity/TamableAnimal;)Z",
                Arg.field(CLS_SIT_WHEN_ORDERED_TO_GOAL, "mob", "Lnet/minecraft/world/entity/TamableAnimal;"))
        )),
        Map.entry(CLS_TARGETING_CONDITIONS, List.of(
            // #1966: let WorldWrite.mob_target_rule ALLOW/DENY apply to combat TargetingConditions selectors.
            Hook.redirectInvoke(
                "test",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/entity/LivingEntity;)Z",
                InvokeMatch.first(
                    CLS_TARGETING_CONDITIONS + "$Selector",
                    "test",
                    "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/server/level/ServerLevel;)Z"),
                SERVER_POLICY, "onTargetingSelectorTest",
                "(Lnet/minecraft/world/entity/ai/targeting/TargetingConditions$Selector;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/server/level/ServerLevel;ZLnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.field(CLS_TARGETING_CONDITIONS, "isCombat", "Z"),
                Arg.aload(2))
        )),
        Map.entry(CLS_NEAREST_ATTACKABLE_TARGET_GOAL, List.of(
            Hook.tailFilterReturn(
                "canUse", "()Z",
                ENTITY_TRAITS, "filterCreeperNearestTarget",
                "(ZLnet/minecraft/world/entity/Mob;Lnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.field(CLS_NEAREST_ATTACKABLE_TARGET_GOAL, "mob", "Lnet/minecraft/world/entity/Mob;"),
                Arg.field(CLS_NEAREST_ATTACKABLE_TARGET_GOAL, "target", "Lnet/minecraft/world/entity/LivingEntity;"))
        )),
        Map.entry(CLS_HURT_BY_TARGET_GOAL, List.of(
            Hook.tailFilterReturn(
                "canUse", "()Z",
                ENTITY_TRAITS, "filterCreeperHurtByTarget",
                "(ZLnet/minecraft/world/entity/Mob;)Z",
                Arg.field(CLS_HURT_BY_TARGET_GOAL, "mob", "Lnet/minecraft/world/entity/Mob;"))
        )),
        Map.entry(CLS_PHANTOM_SWEEP_GOAL, List.of(
            Hook.tailFilterReturn(
                "canContinueToUse", "()Z",
                ENTITY_TRAITS, "filterPhantomSweep",
                "(ZLnet/minecraft/world/entity/monster/Phantom;)Z",
                Arg.field(CLS_PHANTOM_SWEEP_GOAL, "this$0", "Lnet/minecraft/world/entity/monster/Phantom;"))
        )),
        Map.entry(CLS_ITEM_STACK, List.of(
            Hook.tailFilterReturn(
                "getUseDuration",
                "(Lnet/minecraft/world/entity/LivingEntity;)I",
                ENTITY_TRAITS, "filterUseDuration",
                "(ILnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/LivingEntity;)I",
                Arg.THIS, Arg.aload(1)),
            Hook.tailFilterReturn(
                "processDurabilityChange",
                "(ILnet/minecraft/server/level/ServerLevel;Lnet/minecraft/server/level/ServerPlayer;)I",
                ENTITY_TRAITS, "filterDurabilityChange",
                "(ILnet/minecraft/world/item/ItemStack;Lnet/minecraft/server/level/ServerPlayer;)I",
                Arg.THIS, Arg.aload(3)),
            // #1722: preserve EquipmentSlot across hurtAndBreak -> applyDamage for EV_FLAG_ITEM_BROKEN.
            Hook.redirectInvoke(
                "hurtAndBreak",
                "(ILnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/entity/EquipmentSlot;)V",
                InvokeMatch.first(
                    CLS_ITEM_STACK,
                    "hurtAndBreak",
                    "(ILnet/minecraft/server/level/ServerLevel;Lnet/minecraft/server/level/ServerPlayer;Ljava/util/function/Consumer;)V"),
                WORLD_OPS, "onHurtAndBreakWithSlot",
                "(Lnet/minecraft/world/item/ItemStack;ILnet/minecraft/server/level/ServerLevel;Lnet/minecraft/server/level/ServerPlayer;Ljava/util/function/Consumer;Lnet/minecraft/world/entity/EquipmentSlot;)V",
                Arg.aload(3)),
            Hook.afterInvoke(
                "applyDamage",
                "(ILnet/minecraft/server/level/ServerPlayer;Ljava/util/function/Consumer;)V",
                InvokeMatch.first("java/util/function/Consumer", "accept", "(Ljava/lang/Object;)V"),
                WORLD_OPS, "onItemBroken",
                "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/server/level/ServerPlayer;)V",
                Arg.aload(4), Arg.aload(2)),
            // Report both vanilla and Marrow crafted outputs through EV_FLAG_ITEM_CRAFTED with the
            // exact ItemStack.onCraftedBy amount, without double-firing MarrowItem overrides.
            Hook.redirectInvoke(
                "onCraftedBy",
                "(Lnet/minecraft/world/entity/player/Player;I)V",
                InvokeMatch.first(
                    CLS_ITEM,
                    "onCraftedBy",
                    "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/player/Player;)V"),
                WORLD_OPS, "onItemStackCraftedBy",
                "(Lnet/minecraft/world/item/Item;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/player/Player;I)V",
                Arg.iload(2)),
            // #1484: declarative marrow.blood stack_clicks (MEXT/MSCK) for vanilla/external items.
            // Single volatile boolean fast path when inactive; skips self-dispatching Marrow items.
            Hook.redirectInvoke(
                "overrideStackedOnOther",
                "(Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/inventory/ClickAction;Lnet/minecraft/world/entity/player/Player;)Z",
                InvokeMatch.first(
                    CLS_ITEM,
                    "overrideStackedOnOther",
                    "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/inventory/ClickAction;Lnet/minecraft/world/entity/player/Player;)Z"),
                STACK_CLICKS, "onOverrideStackedOnOther",
                "(Lnet/minecraft/world/item/Item;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/inventory/ClickAction;Lnet/minecraft/world/entity/player/Player;)Z"),
            Hook.redirectInvoke(
                "overrideOtherStackedOnMe",
                "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/inventory/ClickAction;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/SlotAccess;)Z",
                InvokeMatch.first(
                    CLS_ITEM,
                    "overrideOtherStackedOnMe",
                    "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/inventory/ClickAction;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/SlotAccess;)Z"),
                STACK_CLICKS, "onOverrideOtherStackedOnMe",
                "(Lnet/minecraft/world/item/Item;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/inventory/ClickAction;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/SlotAccess;)Z")
        )),
        Map.entry(CLS_CRAFTING_MENU, List.of(
            // CraftingMenu.quickMoveStack calls Item.onCraftedBy before moveItemStackTo (so Marrow
            // items already fired EV_FLAG_ITEM_CRAFTED and item_crafted_set_meta on the live stack)
            // and then calls Slot.onQuickCraft -> ItemStack.onCraftedBy on the pre-move copy.
            // Suppress only the duplicate Marrow-item dispatch while keeping Stats.ITEM_CRAFTED and
            // vanilla-item dispatch intact.
            Hook.redirectInvoke(
                "quickMoveStack",
                "(Lnet/minecraft/world/entity/player/Player;I)Lnet/minecraft/world/item/ItemStack;",
                InvokeMatch.first(
                    "net/minecraft/world/inventory/Slot",
                    "onQuickCraft",
                    "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)V"),
                WORLD_OPS, "onCraftingMenuQuickCraft",
                "(Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)V")
        )),
        // Enforce ITEM_NO_CONTAINER_NEST (including hopper insertion) and ITEM_NO_CONTAINER_WHEN_META.
        Map.entry(CLS_SHULKER_BOX_SLOT, List.of(
            Hook.headVeto("mayPlace", "(Lnet/minecraft/world/item/ItemStack;)Z",
                ITEM_COMPONENTS, "isBlockedFromContainer", "(Lnet/minecraft/world/item/ItemStack;)Z",
                Arg.aload(1))
        )),
        Map.entry(CLS_BUNDLE_CONTENTS, List.of(
            Hook.headVeto("canItemBeInBundle", "(Lnet/minecraft/world/item/ItemStack;)Z",
                ITEM_COMPONENTS, "isBlockedFromContainer", "(Lnet/minecraft/world/item/ItemStack;)Z",
                Arg.aload(0))
        )),
        Map.entry(CLS_SHULKER_BOX_BLOCK_ENTITY, List.of(
            Hook.headVeto("canPlaceItemThroughFace",
                "(ILnet/minecraft/world/item/ItemStack;Lnet/minecraft/core/Direction;)Z",
                ITEM_COMPONENTS, "isBlockedFromContainer", "(Lnet/minecraft/world/item/ItemStack;)Z",
                Arg.aload(2)),
            // #1927: opt-in, non-cancellable .ContainerOpen for shulker boxes (skipping spectators).
            Hook.tail("startOpen",
                "(Lnet/minecraft/world/entity/ContainerUser;)V",
                SERVER_POLICY, "onShulkerBoxStartOpen",
                "(Lnet/minecraft/world/level/block/entity/ShulkerBoxBlockEntity;Lnet/minecraft/world/entity/ContainerUser;I)V",
                Arg.THIS, Arg.aload(1), Arg.field(CLS_SHULKER_BOX_BLOCK_ENTITY, "openCount", "I")),
            Hook.tail("stopOpen",
                "(Lnet/minecraft/world/entity/ContainerUser;)V",
                SERVER_POLICY, "onShulkerBoxStopOpen",
                "(Lnet/minecraft/world/level/block/entity/ShulkerBoxBlockEntity;Lnet/minecraft/world/entity/ContainerUser;I)V",
                Arg.THIS, Arg.aload(1), Arg.field(CLS_SHULKER_BOX_BLOCK_ENTITY, "openCount", "I"))
        )),
        // #1927: opt-in, non-cancellable .ContainerOpen for chests, trapped/copper/ender chests, and barrels.
        Map.entry(CLS_CONTAINER_OPENERS_COUNTER, List.of(
            Hook.tail("incrementOpeners",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;D)V",
                SERVER_POLICY, "onContainerIncrementOpeners",
                "(Lnet/minecraft/world/level/block/entity/ContainerOpenersCounter;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)V",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.aload(3), Arg.aload(4)),
            Hook.tail("decrementOpeners",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)V",
                SERVER_POLICY, "onContainerDecrementOpeners",
                "(Lnet/minecraft/world/level/block/entity/ContainerOpenersCounter;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)V",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.aload(3), Arg.aload(4)),
            Hook.afterInvoke("recheckOpeners",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)V",
                InvokeMatch.first(
                    CLS_CONTAINER_OPENERS_COUNTER,
                    "openerCountChanged",
                    "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)V"),
                SERVER_POLICY, "onContainerRecheckOpeners",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)V",
                Arg.aload(1), Arg.aload(2), Arg.aload(3), Arg.iload(6), Arg.iload(5))
        )),
        // Zero-tax HOOK_ENTITY_SPAWN interception across natural, chunk-gen, spawner, utility,
        // reinforcement, trial spawner, phantom, and patrol spawn sites (EntityType.spawn is below).
        Map.entry(CLS_NATURAL_SPAWNER, List.of(
            Hook.redirectInvoke(
                "isValidPositionForMob",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Mob;D)Z",
                InvokeMatch.first(
                    "net/minecraft/world/entity/Mob",
                    "checkSpawnRules",
                    "(Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/world/entity/EntitySpawnReason;)Z"),
                SPAWN_HOOKS, "onMobCheckSpawnRules",
                "(Lnet/minecraft/world/entity/Mob;Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/world/entity/EntitySpawnReason;)Z"),
            Hook.redirectInvoke(
                "spawnMobsForChunkGeneration",
                "(Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/util/RandomSource;)V",
                InvokeMatch.first(
                    "net/minecraft/world/entity/Mob",
                    "checkSpawnRules",
                    "(Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/world/entity/EntitySpawnReason;)Z"),
                SPAWN_HOOKS, "onChunkGenCheckSpawnRules",
                "(Lnet/minecraft/world/entity/Mob;Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/world/entity/EntitySpawnReason;)Z"),
            Hook.redirectInvoke(
                "spawnCategoryForPosition",
                "(Lnet/minecraft/world/entity/MobCategory;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/NaturalSpawner$SpawnPredicate;Lnet/minecraft/world/level/NaturalSpawner$AfterSpawnCallback;)V",
                InvokeMatch.first("net/minecraft/world/entity/Mob", "finalizeSpawn", DESC_MOB_FINALIZE_SPAWN),
                SPAWN_HOOKS, "onMobFinalizeSpawn", DESC_ON_MOB_FINALIZE_SPAWN),
            Hook.redirectInvoke(
                "spawnMobsForChunkGeneration",
                "(Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/util/RandomSource;)V",
                InvokeMatch.first("net/minecraft/world/entity/Mob", "finalizeSpawn", DESC_MOB_FINALIZE_SPAWN),
                SPAWN_HOOKS, "onMobFinalizeSpawn", DESC_ON_MOB_FINALIZE_SPAWN),
            Hook.redirectInvoke(
                "spawnCategoryForPosition",
                "(Lnet/minecraft/world/entity/MobCategory;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/NaturalSpawner$SpawnPredicate;Lnet/minecraft/world/level/NaturalSpawner$AfterSpawnCallback;)V",
                InvokeMatch.first(CLS_SERVER_LEVEL, "addFreshEntityWithPassengers", "(Lnet/minecraft/world/entity/Entity;)V"),
                SPAWN_HOOKS, "onCheckedAddFreshEntityWithPassengers",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;)V"),
            Hook.redirectInvoke(
                "spawnMobsForChunkGeneration",
                "(Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/util/RandomSource;)V",
                InvokeMatch.first("net/minecraft/world/level/ServerLevelAccessor", "addFreshEntityWithPassengers", "(Lnet/minecraft/world/entity/Entity;)V"),
                SPAWN_HOOKS, "onCheckedAccessorAddFreshEntityWithPassengers",
                "(Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/world/entity/Entity;)V")
        )),
        Map.entry(CLS_SPAWNER_BLOCK_ENTITY, List.of(
            Hook.redirectInvoke(
                "serverTick",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/entity/SpawnerBlockEntity;)V",
                InvokeMatch.first(
                    CLS_BASE_SPAWNER,
                    "serverTick",
                    "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)V"),
                SPAWN_HOOKS, "onSpawnerBlockEntityServerTick",
                "(Lnet/minecraft/world/level/BaseSpawner;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)V")
        )),
        Map.entry(CLS_BASE_SPAWNER, List.of(
            Hook.head(
                "serverTick",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)V",
                SPAWN_HOOKS, "onBaseSpawnerServerTickHead",
                "(Lnet/minecraft/world/level/BaseSpawner;)V",
                Arg.THIS),
            Hook.beforeInvoke(
                "serverTick",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)V",
                InvokeMatch.first(
                    CLS_BASE_SPAWNER,
                    "getOrCreateNextSpawnData",
                    "(Lnet/minecraft/world/level/Level;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/SpawnData;"),
                SPAWN_HOOKS, "onBaseSpawnerServerTickBeginLoop",
                "(Lnet/minecraft/world/level/BaseSpawner;)V",
                Arg.THIS),
            Hook.redirectInvoke(
                "serverTick",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)V",
                InvokeMatch.first(
                    "net/minecraft/world/entity/Mob",
                    "checkSpawnObstruction",
                    "(Lnet/minecraft/world/level/LevelReader;)Z"),
                SPAWN_HOOKS, "onBaseSpawnerCheckObstruction",
                "(Lnet/minecraft/world/entity/Mob;Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/world/level/BaseSpawner;Lnet/minecraft/core/BlockPos;)Z",
                Arg.THIS, Arg.aload(2)),
            Hook.redirectInvoke(
                "serverTick",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)V",
                InvokeMatch.first(CLS_SERVER_LEVEL, "tryAddFreshEntityWithPassengers", DESC_TRY_ADD_FRESH_ENTITY_WITH_PASSENGERS),
                SPAWN_HOOKS, "onBaseSpawnerTryAddEntity", DESC_ON_BASE_SPAWNER_TRY_ADD_ENTITY,
                Arg.THIS, Arg.aload(2)),
            Hook.tail(
                "serverTick",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)V",
                SPAWN_HOOKS, "onBaseSpawnerServerTickReturn",
                "(Lnet/minecraft/world/level/BaseSpawner;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)V",
                Arg.THIS, Arg.aload(1), Arg.aload(2)),
            Hook.exit(
                "serverTick",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)V",
                SPAWN_HOOKS, "onBaseSpawnerServerTickExit",
                "(Lnet/minecraft/world/level/BaseSpawner;)V",
                Arg.THIS),
            Hook.head(
                "delay",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)V",
                SPAWN_HOOKS, "onBaseSpawnerDelay",
                "(Lnet/minecraft/world/level/BaseSpawner;)V",
                Arg.THIS)
        )),
        Map.entry(CLS_SPAWN_UTIL, List.of(
            Hook.redirectInvoke(
                "trySpawnMob",
                "(Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/world/entity/EntitySpawnReason;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;IIILnet/minecraft/util/SpawnUtil$Strategy;Z)Ljava/util/Optional;",
                InvokeMatch.first(
                    "net/minecraft/world/entity/Mob",
                    "checkSpawnRules",
                    "(Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/world/entity/EntitySpawnReason;)Z"),
                SPAWN_HOOKS, "onMobCheckSpawnRules",
                "(Lnet/minecraft/world/entity/Mob;Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/world/entity/EntitySpawnReason;)Z"),
            Hook.redirectInvoke(
                "trySpawnMob",
                "(Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/world/entity/EntitySpawnReason;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;IIILnet/minecraft/util/SpawnUtil$Strategy;Z)Ljava/util/Optional;",
                InvokeMatch.first(CLS_SERVER_LEVEL, "addFreshEntityWithPassengers", "(Lnet/minecraft/world/entity/Entity;)V"),
                SPAWN_HOOKS, "onCheckedAddFreshEntityWithPassengers",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;)V")
        )),
        Map.entry(CLS_ZOMBIE, List.of(
            Hook.redirectInvoke(
                "hurtServer",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Z",
                InvokeMatch.first(
                    "net/minecraft/world/entity/SpawnPlacements",
                    "checkSpawnRules",
                    "(Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/world/entity/EntitySpawnReason;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)Z"),
                SPAWN_HOOKS, "onSpawnPlacementsCheck",
                "(Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/world/entity/EntitySpawnReason;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)Z"),
            Hook.redirectInvoke(
                "hurtServer",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Z",
                InvokeMatch.first(CLS_ZOMBIE, "finalizeSpawn", DESC_MOB_FINALIZE_SPAWN),
                SPAWN_HOOKS, "onMobFinalizeSpawn", DESC_ON_MOB_FINALIZE_SPAWN),
            Hook.redirectInvoke(
                "hurtServer",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Z",
                InvokeMatch.first(CLS_SERVER_LEVEL, "addFreshEntityWithPassengers", "(Lnet/minecraft/world/entity/Entity;)V"),
                SPAWN_HOOKS, "onCheckedAddFreshEntityWithPassengers",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;)V")
        )),
        Map.entry(CLS_TRIAL_SPAWNER, List.of(
            Hook.redirectInvoke(
                "spawnMob",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)Ljava/util/Optional;",
                InvokeMatch.first(
                    "net/minecraft/world/entity/SpawnPlacements",
                    "checkSpawnRules",
                    "(Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/world/entity/EntitySpawnReason;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)Z"),
                SPAWN_HOOKS, "onTrialSpawnerCheckRules",
                "(Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/world/entity/EntitySpawnReason;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z",
                Arg.aload(2)),
            Hook.redirectInvoke(
                "spawnMob",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)Ljava/util/Optional;",
                InvokeMatch.first(CLS_SERVER_LEVEL, "tryAddFreshEntityWithPassengers", DESC_TRY_ADD_FRESH_ENTITY_WITH_PASSENGERS),
                SPAWN_HOOKS, "onTrialSpawnerTryAddEntity", DESC_ON_TRIAL_SPAWNER_TRY_ADD_ENTITY,
                Arg.aload(2))
        )),
        Map.entry(CLS_SUMMON_COMMAND, List.of(
            Hook.redirectInvoke(
                "createEntity",
                "(Lnet/minecraft/commands/CommandSourceStack;Lnet/minecraft/core/Holder$Reference;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/nbt/CompoundTag;Z)Lnet/minecraft/world/entity/Entity;",
                InvokeMatch.first("net/minecraft/world/entity/Mob", "finalizeSpawn", DESC_MOB_FINALIZE_SPAWN),
                SPAWN_HOOKS, "onMobFinalizeSpawn", DESC_ON_MOB_FINALIZE_SPAWN),
            Hook.redirectInvoke(
                "createEntity",
                "(Lnet/minecraft/commands/CommandSourceStack;Lnet/minecraft/core/Holder$Reference;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/nbt/CompoundTag;Z)Lnet/minecraft/world/entity/Entity;",
                InvokeMatch.first(CLS_SERVER_LEVEL, "tryAddFreshEntityWithPassengers", DESC_TRY_ADD_FRESH_ENTITY_WITH_PASSENGERS),
                SPAWN_HOOKS, "onSummonCommandTryAddEntity",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;)Z")
        )),
        Map.entry(CLS_PHANTOM_SPAWNER, List.of(
            Hook.redirectInvoke(
                "tick",
                "(Lnet/minecraft/server/level/ServerLevel;Z)V",
                InvokeMatch.first(
                    "net/minecraft/world/level/NaturalSpawner",
                    "isValidEmptySpawnBlock",
                    "(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;Lnet/minecraft/world/entity/EntityType;)Z"),
                SPAWN_HOOKS, "onPhantomCheckBlock",
                "(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/server/level/ServerPlayer;)Z",
                Arg.aload(5)),
            Hook.redirectInvoke(
                "tick",
                "(Lnet/minecraft/server/level/ServerLevel;Z)V",
                InvokeMatch.first(CLS_SERVER_LEVEL, "addFreshEntityWithPassengers", "(Lnet/minecraft/world/entity/Entity;)V"),
                SPAWN_HOOKS, "onCheckedAddFreshEntityWithPassengers",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;)V")
        )),
        Map.entry(CLS_PATROL_SPAWNER, List.of(
            Hook.redirectInvoke(
                "spawnPatrolMember",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;Z)Z",
                InvokeMatch.first(
                    "net/minecraft/world/entity/monster/PatrollingMonster",
                    "checkPatrollingMonsterSpawnRules",
                    "(Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/world/entity/EntitySpawnReason;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)Z"),
                SPAWN_HOOKS, "onPatrolCheckRules",
                "(Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/world/entity/EntitySpawnReason;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;Z)Z",
                Arg.iload(4)),
            Hook.redirectInvoke(
                "spawnPatrolMember",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;Z)Z",
                InvokeMatch.first(CLS_SERVER_LEVEL, "addFreshEntityWithPassengers", "(Lnet/minecraft/world/entity/Entity;)V"),
                SPAWN_HOOKS, "onCheckedAddFreshEntityWithPassengers",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;)V")
        )),
        // Ore features write straight into the sections; "/place feature" runs one in a live level.
        Map.entry(CLS_ORE_FEATURE, List.of(
            Hook.head("place",
                "(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z",
                ENTITY_MOVES, "onOrePlace",
                "(Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/core/BlockPos;)V",
                Arg.aload(1), Arg.aload(4))
        )),
        // Additive marrow_worldgen jigsaw pool & processor list views and per-structure piece caps.
        Map.entry(CLS_STRUCTURE_TEMPLATE_POOL, List.of(
            Hook.tailFilterReturn(
                "getTemplates",
                "()Ljava/util/List;",
                WORLDGEN_ADDITIONS, "filterRawTemplates",
                "(Ljava/util/List;Lnet/minecraft/world/level/levelgen/structure/pools/StructureTemplatePool;)Ljava/util/List;",
                Arg.THIS)
        )),
        Map.entry(CLS_STRUCTURE_PROCESSOR_LIST, List.of(
            Hook.tailFilterReturn(
                "list",
                "()Ljava/util/List;",
                WORLDGEN_ADDITIONS, "filterProcessorList",
                "(Ljava/util/List;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureProcessorList;)Ljava/util/List;",
                Arg.THIS)
        )),
        Map.entry(CLS_JIGSAW_PLACER, List.of(
            Hook.redirectInvoke(
                "tryPlacingChildren",
                DESC_JIGSAW_TRY_PLACING,
                InvokeMatch.all(
                    CLS_STRUCTURE_TEMPLATE_POOL,
                    "getShuffledTemplates",
                    "(Lnet/minecraft/util/RandomSource;)Ljava/util/List;"),
                WORLDGEN_ADDITIONS, "getShuffledTemplates",
                "(Lnet/minecraft/world/level/levelgen/structure/pools/StructureTemplatePool;"
                    + "Lnet/minecraft/util/RandomSource;Ljava/util/List;)Ljava/util/List;",
                Arg.field(CLS_JIGSAW_PLACER, "pieces", "Ljava/util/List;"))
        )),
        // Composable marrow_worldgen biome regions (MultiNoiseBiomeSource) and MaterialRule additions.
        Map.entry(CLS_MULTI_NOISE_BIOME_SOURCE, List.of(
            Hook.tailFilterReturn(
                "parameters",
                "()Lnet/minecraft/world/level/biome/Climate$ParameterList;",
                BIOME_REGIONS, "filterParameters",
                "(Lnet/minecraft/world/level/biome/Climate$ParameterList;"
                    + "Lnet/minecraft/world/level/biome/MultiNoiseBiomeSource;)"
                    + "Lnet/minecraft/world/level/biome/Climate$ParameterList;",
                Arg.THIS),
            Hook.tailFilterReturn(
                "createResolver",
                "(Lnet/minecraft/world/level/biome/Climate$Sampler;)Lnet/minecraft/world/level/biome/NoiseBiomeResolver;",
                BIOME_REGIONS, "wrapResolver",
                "(Lnet/minecraft/world/level/biome/NoiseBiomeResolver;"
                    + "Lnet/minecraft/world/level/biome/MultiNoiseBiomeSource;"
                    + "Lnet/minecraft/world/level/biome/Climate$Sampler;)"
                    + "Lnet/minecraft/world/level/biome/NoiseBiomeResolver;",
                Arg.THIS, Arg.aload(1)),
            Hook.headOverrideRef(
                "createResolverForChunk",
                "(Lnet/minecraft/world/level/biome/Climate$Sampler;IIIIII)Lnet/minecraft/world/level/biome/NoiseBiomeResolver;",
                BIOME_REGIONS, "overrideResolverForChunk",
                "(Lnet/minecraft/world/level/biome/MultiNoiseBiomeSource;"
                    + "Lnet/minecraft/world/level/biome/Climate$Sampler;IIIIII)"
                    + "Lnet/minecraft/world/level/biome/NoiseBiomeResolver;",
                Arg.THIS, Arg.aload(1),
                Arg.iload(2), Arg.iload(3), Arg.iload(4), Arg.iload(5), Arg.iload(6), Arg.iload(7))
        )),
        Map.entry(CLS_BIOME_SOURCE, List.of(
            Hook.tailFilterReturn(
                "possibleBiomes",
                "()Ljava/util/Set;",
                BIOME_REGIONS, "filterPossibleBiomes",
                "(Ljava/util/Set;Lnet/minecraft/world/level/biome/BiomeSource;)Ljava/util/Set;",
                Arg.THIS)
        )),
        Map.entry(CLS_CHUNK_GENERATOR, List.of(
            Hook.redirectInvoke(
                "<init>",
                "(Lnet/minecraft/world/level/biome/BiomeSource;Ljava/util/function/Function;)V",
                InvokeMatch.first(
                    "com/google/common/base/Suppliers",
                    "memoize",
                    "(Lcom/google/common/base/Supplier;)Lcom/google/common/base/Supplier;"),
                BIOME_REGIONS, "wrapFeaturesPerStep",
                "(Lcom/google/common/base/Supplier;)Lcom/google/common/base/Supplier;"),
            Hook.head(
                "createStructures",
                "(Lnet/minecraft/core/HolderGetter$Provider;Lnet/minecraft/world/level/chunk/ChunkGeneratorStructureState;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplateManager;Lnet/minecraft/resources/ResourceKey;)Ljava/util/concurrent/CompletableFuture;",
                STRUCTURE_EXCLUSIONS, "onCreateStructures",
                "(Lnet/minecraft/resources/ResourceKey;)V",
                Arg.aload(6))
        )),
        Map.entry(CLS_STRUCTURE_SET, List.of(
            Hook.tailFilterReturn(
                "tryGenerateStructure",
                "(Lnet/minecraft/core/Holder;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/core/HolderGetter$Provider;Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplateManager;JLnet/minecraft/world/level/ChunkPos;Lnet/minecraft/world/level/LevelHeightAccessor;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/world/level/biome/Climate$Sampler;)Lnet/minecraft/world/level/levelgen/structure/StructureStart;",
                STRUCTURE_EXCLUSIONS, "filterGeneratedStart",
                "(Lnet/minecraft/world/level/levelgen/structure/StructureStart;Lnet/minecraft/core/Holder;Lnet/minecraft/resources/ResourceKey;)Lnet/minecraft/world/level/levelgen/structure/StructureStart;",
                Arg.aload(0), Arg.aload(9))
        )),
        Map.entry(CLS_CHUNK_STATUS_TASKS, List.of(
            Hook.redirectInvoke(
                "generateNoiseBiomes",
                "(Lnet/minecraft/world/level/chunk/status/WorldGenContext;Lnet/minecraft/world/level/chunk/status/ChunkStep;Lnet/minecraft/util/StaticCache2D;Lnet/minecraft/world/level/chunk/ChunkAccess;)Ljava/util/concurrent/CompletableFuture;",
                InvokeMatch.first(
                    CLS_CHUNK_GENERATOR,
                    "createNoiseBiomes",
                    "(Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/levelgen/blending/Blender;Lnet/minecraft/world/level/chunk/ProtoChunk;Lnet/minecraft/world/level/chunk/PalettedContainerFactory;)Ljava/util/concurrent/CompletableFuture;"),
                STAGED_CHUNK_GEN, "onCreateNoiseBiomes",
                "(Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/levelgen/blending/Blender;Lnet/minecraft/world/level/chunk/ProtoChunk;Lnet/minecraft/world/level/chunk/PalettedContainerFactory;Lnet/minecraft/world/level/chunk/status/WorldGenContext;)Ljava/util/concurrent/CompletableFuture;",
                Arg.aload(0)),
            Hook.redirectInvoke(
                "buildTerrain",
                "(Lnet/minecraft/world/level/chunk/status/WorldGenContext;Lnet/minecraft/world/level/chunk/status/ChunkStep;Lnet/minecraft/util/StaticCache2D;Lnet/minecraft/world/level/chunk/ChunkAccess;)Ljava/util/concurrent/CompletableFuture;",
                InvokeMatch.first(
                    CLS_CHUNK_GENERATOR,
                    "buildTerrain",
                    "(Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/levelgen/blending/Blender;Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/server/level/WorldGenRegion;Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;"),
                STAGED_CHUNK_GEN, "onBuildTerrain",
                "(Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/levelgen/blending/Blender;Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/server/level/WorldGenRegion;Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;"),
            Hook.redirectInvoke(
                "generateFeatures",
                "(Lnet/minecraft/world/level/chunk/status/WorldGenContext;Lnet/minecraft/world/level/chunk/status/ChunkStep;Lnet/minecraft/util/StaticCache2D;Lnet/minecraft/world/level/chunk/ChunkAccess;)Ljava/util/concurrent/CompletableFuture;",
                InvokeMatch.first(
                    CLS_CHUNK_GENERATOR,
                    "applyBiomeDecoration",
                    "(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/StructureManager;)V"),
                STAGED_CHUNK_GEN, "onGenerateFeaturesApplyBiomeDecoration",
                "(Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/StructureManager;)V")
        )),
        Map.entry(CLS_PLAYER_SPAWN_FINDER, List.of(
            Hook.headOverrideRef(
                "findSpawn",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)Ljava/util/concurrent/CompletableFuture;",
                WORLD_SPAWN, "onFindSpawn",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)Ljava/util/concurrent/CompletableFuture;",
                Arg.aload(0), Arg.aload(1))
        )),
        Map.entry(CLS_FEATURE_PLACER, List.of(
            Hook.headVeto(
                "placeWithBiomeCheck",
                "(Lnet/minecraft/world/level/levelgen/placement/PlacedFeature;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z",
                WORLDGEN_REMOVALS, "beginPlaceWithBiomeCheck",
                "(Lnet/minecraft/world/level/levelgen/placement/PlacedFeature;"
                    + "Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/WorldGenLevel;)Z",
                Arg.aload(1), Arg.aload(3),
                Arg.field(CLS_FEATURE_PLACER, "level", "Lnet/minecraft/world/level/WorldGenLevel;")),
            Hook.tail(
                "placeWithBiomeCheck",
                "(Lnet/minecraft/world/level/levelgen/placement/PlacedFeature;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z",
                WORLDGEN_REMOVALS, "endPlaceWithBiomeCheck",
                "()V")
        )),
        Map.entry(CLS_SIMPLE_BLOCK_FEATURE, List.of(
            Hook.redirectInvoke(
                "place",
                "(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z",
                InvokeMatch.first(
                    "net/minecraft/world/level/levelgen/feature/stateproviders/BlockStateProvider",
                    "getOptionalState",
                    "(Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"),
                WORLDGEN_REMOVALS, "onSimpleBlockState",
                "(Lnet/minecraft/world/level/levelgen/feature/stateproviders/BlockStateProvider;"
                    + "Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/util/RandomSource;"
                    + "Lnet/minecraft/core/BlockPos;"
                    + "Lnet/minecraft/world/level/levelgen/feature/SimpleBlockFeature;)"
                    + "Lnet/minecraft/world/level/block/state/BlockState;",
                Arg.aload(0))
        )),
        Map.entry(CLS_SEQUENCE_RULE, List.of(
            Hook.headOverrideRef(
                "compile",
                "(Lnet/minecraft/world/level/levelgen/material/MaterialRuleContext;)"
                    + "Lnet/minecraft/world/level/levelgen/material/rule/RuleEvaluator;",
                MATERIAL_RULES, "overrideSequenceCompile",
                "(Lnet/minecraft/world/level/levelgen/material/rule/SequenceRule;"
                    + "Lnet/minecraft/world/level/levelgen/material/MaterialRuleContext;)"
                    + "Lnet/minecraft/world/level/levelgen/material/rule/RuleEvaluator;",
                Arg.THIS, Arg.aload(1)),
            Hook.tailFilterReturn(
                "sequence",
                "()Ljava/util/List;",
                MATERIAL_RULES, "filterSequence",
                "(Ljava/util/List;Lnet/minecraft/world/level/levelgen/material/rule/SequenceRule;)Ljava/util/List;",
                Arg.THIS)
        )),
        Map.entry(CLS_MATERIAL_RULE_HOLDER, List.of(
            Hook.headOverrideRef(
                "compile",
                "(Lnet/minecraft/world/level/levelgen/material/MaterialRuleContext;)"
                    + "Lnet/minecraft/world/level/levelgen/material/rule/RuleEvaluator;",
                MATERIAL_RULES, "overrideHolderCompile",
                "(Lnet/minecraft/world/level/levelgen/material/rule/MaterialRule$HolderHolder;"
                    + "Lnet/minecraft/world/level/levelgen/material/MaterialRuleContext;)"
                    + "Lnet/minecraft/world/level/levelgen/material/rule/RuleEvaluator;",
                Arg.THIS, Arg.aload(1))
        )),
        Map.entry(CLS_NOISE_GENERATOR_SETTINGS, List.of(
            Hook.tailFilterReturn(
                "materialRule",
                "()Lnet/minecraft/core/Holder;",
                MATERIAL_RULES, "filterSettingsRule",
                "(Lnet/minecraft/core/Holder;)Lnet/minecraft/core/Holder;"),
            Hook.tailFilterReturn(
                "aquifers",
                "()Ljava/util/Optional;",
                BIOME_MODIFIERS, "filterAquifers",
                "(Ljava/util/Optional;Lnet/minecraft/world/level/levelgen/NoiseGeneratorSettings;)Ljava/util/Optional;",
                Arg.THIS)
        )),
        Map.entry(CLS_BIOME_GENERATION_SETTINGS, List.of(
            Hook.tailFilterReturn(
                "features",
                "()Ljava/util/List;",
                BIOME_MODIFIERS, "filterFeatures",
                "(Ljava/util/List;Lnet/minecraft/world/level/biome/BiomeGenerationSettings;)Ljava/util/List;",
                Arg.THIS),
            Hook.tailFilterReturn(
                "hasFeature",
                "(Lnet/minecraft/world/level/levelgen/placement/PlacedFeature;)Z",
                BIOME_MODIFIERS, "filterHasFeature",
                "(ZLnet/minecraft/world/level/biome/BiomeGenerationSettings;"
                    + "Lnet/minecraft/world/level/levelgen/placement/PlacedFeature;)Z",
                Arg.THIS, Arg.aload(1))
        )),
        Map.entry(CLS_TEMPLATE_STRUCTURE_PIECE, List.of(
            Hook.redirectInvoke(
                "postProcess",
                DESC_TEMPLATE_PIECE_POST_PROCESS,
                InvokeMatch.first(
                    "net/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplate",
                    "placeInWorld",
                    "(Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/core/BlockPos;"
                        + "Lnet/minecraft/core/BlockPos;"
                        + "Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructurePlaceSettings;"
                        + "Lnet/minecraft/util/RandomSource;I)Z"),
                BIOME_MODIFIERS, "placeTemplateWithRepalettes",
                "(Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplate;"
                    + "Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/core/BlockPos;"
                    + "Lnet/minecraft/core/BlockPos;"
                    + "Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructurePlaceSettings;"
                    + "Lnet/minecraft/util/RandomSource;ILjava/lang/String;)Z",
                Arg.field(CLS_TEMPLATE_STRUCTURE_PIECE, "templateName", "Ljava/lang/String;"))
        )),
        // MBX2 block polish: rainbow BeaconBeamBlock, sheep EatBlockGoal grazing, modded nylium bonemeal, 3-band SWAMP grass.
        // MEXT/MBTC v1: declarative axe/shovel/hoe block transformations via 26.4.1 BlockTransformer.
        Map.entry(CLS_TRANSFORM_BLOCK_DISPENSE, List.of(
            Hook.redirectInvoke(
                "execute",
                "(Lnet/minecraft/core/dispenser/BlockSource;Lnet/minecraft/world/item/ItemStack;)"
                    + "Lnet/minecraft/core/dispenser/DispenseBehavior$DispenseResult;",
                InvokeMatch.first(
                    "net/minecraft/core/component/BlockTransformer",
                    "transformBlock",
                    "(Lnet/minecraft/world/item/context/UseOnContext;)Lnet/minecraft/world/InteractionResult;"),
                TOOL_CHANGES, "transformBlock",
                "(Lnet/minecraft/core/component/BlockTransformer;"
                    + "Lnet/minecraft/world/item/context/UseOnContext;"
                    + "Lnet/minecraft/core/Holder;)Lnet/minecraft/world/InteractionResult;",
                Arg.field(CLS_TRANSFORM_BLOCK_DISPENSE, "transformer", "Lnet/minecraft/core/Holder;"))
        )),
        Map.entry(CLS_BEACON_BLOCK_ENTITY, List.of(
            Hook.redirectInvoke(
                "tick",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;"
                    + "Lnet/minecraft/world/level/block/state/BlockState;"
                    + "Lnet/minecraft/world/level/block/entity/BeaconBlockEntity;)V",
                InvokeMatch.first(
                    "net/minecraft/world/level/block/BeaconBeamBlock",
                    "getColor",
                    "()I"),
                BLOCK_POLISH, "resolveBeaconBeamColor",
                "(Lnet/minecraft/world/level/block/BeaconBeamBlock;"
                    + "Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)I",
                Arg.aload(0), Arg.aload(1)),
            // MEXT/MBEF v1: accept declared extra beacon effects without reflection on VALID_EFFECTS.
            Hook.redirectInvoke(
                "filterEffect",
                "(Lnet/minecraft/core/Holder;)Lnet/minecraft/core/Holder;",
                InvokeMatch.first("java/util/Set", "contains", "(Ljava/lang/Object;)Z"),
                BEACON_EFFECTS, "isValidEffect",
                "(Ljava/util/Set;Ljava/lang/Object;)Z"),
            Hook.redirectInvoke(
                "loadEffect",
                "(Lnet/minecraft/world/level/storage/ValueInput;Ljava/lang/String;)Lnet/minecraft/core/Holder;",
                InvokeMatch.first("java/util/Optional", "filter", "(Ljava/util/function/Predicate;)Ljava/util/Optional;"),
                BEACON_EFFECTS, "filterLoadedEffect",
                "(Ljava/util/Optional;Ljava/util/function/Predicate;)Ljava/util/Optional;"),
            Hook.tailFilterReturn(
                "getRequiredLevelsFor",
                "(Lnet/minecraft/core/Holder;)I",
                BEACON_EFFECTS, "filterRequiredLevels",
                "(ILnet/minecraft/core/Holder;)I",
                Arg.aload(0))
        )),
        Map.entry(CLS_EAT_BLOCK_GOAL, List.of(
            Hook.redirectInvoke(
                "canUse",
                "()Z",
                InvokeMatch.first(
                    "net/minecraft/world/level/block/state/BlockState",
                    "is",
                    "(Ljava/lang/Object;)Z"),
                BLOCK_POLISH, "isSheepEdibleGrass",
                "(Lnet/minecraft/world/level/block/state/BlockState;Ljava/lang/Object;)Z"),
            Hook.redirectInvoke(
                "tick",
                "()V",
                InvokeMatch.first(
                    "net/minecraft/world/level/block/state/BlockState",
                    "is",
                    "(Ljava/lang/Object;)Z"),
                BLOCK_POLISH, "isSheepEdibleGrass",
                "(Lnet/minecraft/world/level/block/state/BlockState;Ljava/lang/Object;)Z"),
            Hook.redirectInvoke(
                "tick",
                "()V",
                InvokeMatch.first(
                    "net/minecraft/world/level/Level",
                    "setBlock",
                    "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z"),
                BLOCK_POLISH, "setGrazedBlock",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;"
                    + "Lnet/minecraft/world/level/block/state/BlockState;I)Z")
        )),
        Map.entry(CLS_SERVER_LEVEL, List.of(
            // #4119: opt-in, non-cancellable .ServerLevelPreTick at head of ServerLevel.tick.
            Hook.head(
                "tick",
                "(Ljava/util/function/BooleanSupplier;)V",
                SERVER_POLICY, "onServerLevelPreTick",
                "(Lnet/minecraft/server/level/ServerLevel;)V",
                Arg.THIS),
            Hook.head(
                "gameEvent",
                "(Lnet/minecraft/core/Holder;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/level/gameevent/GameEvent$Context;)V",
                SERVER_POLICY, "onServerGameEvent",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/Holder;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/level/gameevent/GameEvent$Context;)V",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.aload(3)),
            Hook.headVeto(
                "addFreshEntity",
                "(Lnet/minecraft/world/entity/Entity;)Z",
                INDUSTRY_OPS, "onServerLevelAddFreshEntity",
                "(Lnet/minecraft/world/entity/Entity;)Z",
                Arg.aload(1)),
            // #1520: catch-all cancellable SPAWN_KIND_ADDED for Mob instances not already checked by another SPAWN_KIND_*.
            Hook.headVeto(
                "addFreshEntity",
                "(Lnet/minecraft/world/entity/Entity;)Z",
                SPAWN_HOOKS, "shouldVetoAddFreshEntity",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;)Z",
                Arg.THIS, Arg.aload(1)),
            // Return 0 (matching Level.getNextEntityId) for throwaway entities constructed inside
            // DETAIL_FEATURES preview decoration so ENTITY_COUNTER and ChunkMap.entityMap stay untouched.
            Hook.headVeto(
                "getNextEntityId",
                "()I",
                WORLD_QUERY, "isInPreviewDecoration",
                "()Z"),
            // #1448: per-block random-tick rate multipliers and opt-in .BlockRandomTick hook.
            // Redirects BlockState.randomTick in ServerLevel.tickChunk only (leaving FluidState.randomTick,
            // bonemeal, and WorldWrite.random_tick_block untouched).
            Hook.redirectInvoke(
                "tickChunk",
                "(Lnet/minecraft/world/level/chunk/LevelChunk;I)V",
                InvokeMatch.first(
                    "net/minecraft/world/level/block/state/BlockState",
                    "randomTick",
                    "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V"),
                SERVER_POLICY, "onBlockRandomTick",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V"),
            // #1852: capture exact clock delta across sleep skip and scope wakeUpAllPlayers for .PlayerWake.
            Hook.redirectInvoke(
                "tick",
                "(Ljava/util/function/BooleanSupplier;)V",
                InvokeMatch.first(
                    "net/minecraft/world/clock/ServerClockManager",
                    "moveToTimeMarker",
                    "(Lnet/minecraft/core/Holder;Lnet/minecraft/resources/ResourceKey;)Lnet/minecraft/world/clock/ServerClockManager$MoveResult;"),
                BLOCK_LIFECYCLE, "onSleepMoveToTimeMarker",
                "(Lnet/minecraft/world/clock/ServerClockManager;Lnet/minecraft/core/Holder;Lnet/minecraft/resources/ResourceKey;)Lnet/minecraft/world/clock/ServerClockManager$MoveResult;"),
            Hook.head(
                "wakeUpAllPlayers",
                "()V",
                BLOCK_LIFECYCLE, "onBeginWakeUpAllPlayers",
                "()V"),
            Hook.exit(
                "wakeUpAllPlayers",
                "()V",
                BLOCK_LIFECYCLE, "onEndWakeUpAllPlayers",
                "()V"),
            // #1873: opt-in, cancellable .PrecipitationPlace for weather ice/snow in ServerLevel.tickPrecipitation.
            // Defer Block.pushEntitiesUp while subscribed so cancelling snow stacking does not push entities.
            Hook.redirectInvoke(
                "tickPrecipitation",
                "(Lnet/minecraft/core/BlockPos;)V",
                InvokeMatch.first(
                    "net/minecraft/world/level/block/Block",
                    "pushEntitiesUp",
                    "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"),
                SERVER_POLICY, "onPrecipPushEntitiesUp",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"),
            Hook.redirectInvoke(
                "tickPrecipitation",
                "(Lnet/minecraft/core/BlockPos;)V",
                InvokeMatch.all(
                    CLS_SERVER_LEVEL,
                    "setBlockAndUpdate",
                    "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)Z"),
                SERVER_POLICY, "onPrecipSetBlockAndUpdate",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)Z"),
            // Relay successful block events inside registered posed spaces to linked posed-scene clients.
            Hook.redirectInvoke(
                "runBlockEvents",
                "()V",
                InvokeMatch.first(
                    "net/minecraft/server/players/PlayerList",
                    "broadcast",
                    "(Lnet/minecraft/world/entity/player/Player;DDDDLnet/minecraft/resources/ResourceKey;Lnet/minecraft/network/protocol/Packet;)V"),
                SERVER_POLICY, "onServerBlockEventBroadcast",
                "(Lnet/minecraft/server/players/PlayerList;Lnet/minecraft/world/entity/player/Player;DDDDLnet/minecraft/resources/ResourceKey;Lnet/minecraft/network/protocol/Packet;)V")
        )),
        Map.entry(CLS_NETHER_FUNGUS_BLOCK, List.of(
            Hook.redirectInvoke(
                "isValidBonemealTarget",
                "(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/BonemealSource;)Z",
                InvokeMatch.first("net/minecraft/world/level/block/state/BlockState", "is", "(Ljava/lang/Object;)Z"),
                INDUSTRY_OPS, "isValidFungusBase",
                "(Lnet/minecraft/world/level/block/state/BlockState;Ljava/lang/Object;)Z")
        )),
        Map.entry(CLS_HUGE_FUNGUS_FEATURE, List.of(
            Hook.redirectInvoke(
                "place",
                "(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z",
                InvokeMatch.first("net/minecraft/world/level/block/state/BlockState", "is", "(Ljava/lang/Object;)Z"),
                INDUSTRY_OPS, "isValidFungusBase",
                "(Lnet/minecraft/world/level/block/state/BlockState;Ljava/lang/Object;)Z")
        )),
        Map.entry(CLS_NETHERRACK_BLOCK, List.of(
            Hook.headVeto(
                "performBonemeal",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/util/RandomSource;"
                    + "Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;"
                    + "Lnet/minecraft/world/level/block/BonemealSource;)V",
                BLOCK_POLISH, "onNetherrackBonemeal",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/util/RandomSource;"
                    + "Lnet/minecraft/core/BlockPos;)Z",
                Arg.aload(1), Arg.aload(2), Arg.aload(3))
        )),
        Map.entry(CLS_BIOME, List.of(
            Hook.tailFilterReturn(
                "getGrassColor",
                "(DD)I",
                BLOCK_POLISH, "filterGrassColor",
                "(ILnet/minecraft/world/level/biome/Biome;DD)I",
                Arg.THIS, Arg.dload(1), Arg.dload(3)),
            Hook.tailFilterReturn(
                "getAttributes",
                "()Lnet/minecraft/world/attribute/EnvironmentAttributeMap;",
                BIOME_MODIFIERS, "filterBiomeAttributes",
                "(Lnet/minecraft/world/attribute/EnvironmentAttributeMap;"
                    + "Lnet/minecraft/world/level/biome/Biome;)"
                    + "Lnet/minecraft/world/attribute/EnvironmentAttributeMap;",
                Arg.THIS)
        )),
        Map.entry(CLS_ENTITY_TYPE, List.of(
            // Tag MarrowEntity instances created with EntitySpawnReason.LOAD so ENTITY_EVENT_LOADED
            // fires once after server tracking starts (never for /summon, /data merge, or portals).
            Hook.tailFilterReturn(
                "create",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/EntitySpawnRequest;)Lnet/minecraft/world/entity/Entity;",
                ADAPTER, "onEntityTypeCreate",
                "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/EntitySpawnRequest;)Lnet/minecraft/world/entity/Entity;",
                Arg.aload(2)),
            Hook.tailFilterReturn(
                "create",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/EntitySpawnRequest;)Lnet/minecraft/world/entity/Entity;",
                SPAWN_HOOKS, "onEntityTypeCreateReason",
                "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/EntitySpawnRequest;)Lnet/minecraft/world/entity/Entity;",
                Arg.aload(2)),
            Hook.headVeto(
                "spawn",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/PostSpawnProcessor;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/EntitySpawnReason;ZZ)Lnet/minecraft/world/entity/Entity;",
                SPAWN_HOOKS, "shouldVetoEntityTypeSpawn",
                "(Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/EntitySpawnReason;)Z",
                Arg.THIS, Arg.aload(1), Arg.aload(3), Arg.aload(4)),
            Hook.redirectInvoke(
                "spawn",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/PostSpawnProcessor;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/EntitySpawnReason;ZZ)Lnet/minecraft/world/entity/Entity;",
                InvokeMatch.first(CLS_SERVER_LEVEL, "addFreshEntityWithPassengers", "(Lnet/minecraft/world/entity/Entity;)V"),
                SPAWN_HOOKS, "onCheckedAddFreshEntityWithPassengers",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;)V"),
            Hook.redirectInvoke(
                "create",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/PostSpawnProcessor;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/EntitySpawnReason;ZZ)Lnet/minecraft/world/entity/Entity;",
                InvokeMatch.first("net/minecraft/world/entity/Mob", "finalizeSpawn", DESC_MOB_FINALIZE_SPAWN),
                SPAWN_HOOKS, "onMobFinalizeSpawn", DESC_ON_MOB_FINALIZE_SPAWN)
        )),
        Map.entry(CLS_SERVER_ENTITY_CALLBACKS, List.of(
            Hook.head("onTrackingStart", "(Lnet/minecraft/world/entity/Entity;)V",
                ENTITY_MOVES, "onTrackingStart", "(Lnet/minecraft/world/entity/Entity;)V", Arg.aload(1)),
            Hook.head("onTrackingStart", "(Lnet/minecraft/world/entity/Entity;)V",
                XP_ORB_BRIDGE, "onTrackingStart", "(Lnet/minecraft/world/entity/Entity;)V", Arg.aload(1)),
            Hook.tail("onTrackingStart", "(Lnet/minecraft/world/entity/Entity;)V",
                ADAPTER, "onServerEntityTrackingStart", "(Lnet/minecraft/world/entity/Entity;)V", Arg.aload(1)),
            Hook.head("onTrackingEnd", "(Lnet/minecraft/world/entity/Entity;)V",
                ENTITY_MOVES, "onTrackingEnd", "(Lnet/minecraft/world/entity/Entity;)V", Arg.aload(1)),
            Hook.head("onTrackingEnd", "(Lnet/minecraft/world/entity/Entity;)V",
                XP_ORB_BRIDGE, "onTrackingEnd", "(Lnet/minecraft/world/entity/Entity;)V", Arg.aload(1)),
            Hook.head("onTrackingEnd", "(Lnet/minecraft/world/entity/Entity;)V",
                ATTRIBUTES, "onServerEntityTrackingEnd", "(Lnet/minecraft/world/entity/Entity;)V", Arg.aload(1))
        )),
        Map.entry(CLS_LECTERN_BLOCK, List.of(
            Hook.redirectInvoke(
                "useItemOn",
                "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;",
                InvokeMatch.first(
                    "net/minecraft/world/item/ItemStack",
                    "is",
                    "(Lnet/minecraft/tags/TagKey;)Z"),
                LECTERN, "isLecternBookOrTag",
                "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/tags/TagKey;)Z"),
            Hook.headVeto(
                "openScreen",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/player/Player;)V",
                LECTERN, "shouldSkipVanillaOpenScreen",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/player/Player;)Z",
                Arg.aload(1), Arg.aload(2), Arg.aload(3))
        )),
        Map.entry(CLS_LECTERN_BLOCK_ENTITY, List.of(
            Hook.tailFilterReturn(
                "hasBook", "()Z",
                LECTERN, "filterHasBook",
                "(ZLnet/minecraft/world/level/block/entity/LecternBlockEntity;)Z",
                Arg.THIS),
            Hook.tailFilterReturn(
                "getPageCount", "(Lnet/minecraft/world/item/ItemStack;)I",
                LECTERN, "filterGetPageCount",
                "(ILnet/minecraft/world/item/ItemStack;)I",
                Arg.aload(0))
        )),
        Map.entry(CLS_EXPERIENCE_ORB, List.of(
            Hook.headVeto(
                "tryMergeToExisting",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/phys/Vec3;I)Z",
                XP_ORB_BRIDGE, "onTryMergeToExisting",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/phys/Vec3;I)Z",
                false, true,
                Arg.aload(0), Arg.aload(1), Arg.iload(2)),
            Hook.headVeto(
                "canMerge",
                "(Lnet/minecraft/world/entity/ExperienceOrb;)Z",
                XP_ORB_BRIDGE, "onCanMerge",
                "(Lnet/minecraft/world/entity/ExperienceOrb;Lnet/minecraft/world/entity/ExperienceOrb;)Z",
                false, true,
                Arg.THIS, Arg.aload(1)),
            Hook.headVeto(
                "merge",
                "(Lnet/minecraft/world/entity/ExperienceOrb;)V",
                XP_ORB_BRIDGE, "onMerge",
                "(Lnet/minecraft/world/entity/ExperienceOrb;Lnet/minecraft/world/entity/ExperienceOrb;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.headVeto(
                "playerTouch",
                "(Lnet/minecraft/world/entity/player/Player;)V",
                XP_ORB_BRIDGE, "onPlayerTouch",
                "(Lnet/minecraft/world/entity/ExperienceOrb;Lnet/minecraft/world/entity/player/Player;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.redirectInvoke(
                "tick", "()V",
                InvokeMatch.first("net/minecraft/world/level/block/Block", "getFriction", "()F"),
                BLOCK_EXTRAS, "getBlockFrictionBelow",
                "(Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/entity/Entity;)F",
                Arg.THIS)
        )),
        Map.entry(CLS_ENTITY, List.of(
            // Record client-predicted hurtClient events (no-op on server levels and dedicated servers).
            Hook.head(
                "hurtClient",
                "(Lnet/minecraft/world/damagesource/DamageSource;)Z",
                BIOME_CLIMATE, "onEntityHurtClient",
                "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/damagesource/DamageSource;)V",
                Arg.THIS, Arg.aload(1)),
            // A null answer means "not mine": the game's own code runs as if the hook were not there.
            Hook.headOverrideRef(
                "collide",
                "(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;",
                ENTITY_MOVES, "collide",
                "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;",
                Arg.THIS, Arg.aload(1)),
            // #1440: shorten displacement against moving/rotating block collider volumes (single volatile read when empty).
            Hook.tailFilterReturn(
                "collide",
                "(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;",
                BLOCK_COLLIDER, "filterCollide",
                "(Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;",
                Arg.THIS, Arg.aload(1)),
            // #1440: preserve tangential velocity along rotated volume walls and refresh onGround/fallDistance.
            Hook.tail(
                "move",
                "(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V",
                BLOCK_COLLIDER, "onAfterMove",
                "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/MoverType;)V",
                Arg.THIS, Arg.aload(1)),
            // Allow seated non-ENT_SAVEABLE MarrowEntity vehicles to accept riders on the server
            // while keeping EntityType.canSerialize() == false (builder.noSave()).
            Hook.redirectInvoke(
                "startRiding",
                "(Lnet/minecraft/world/entity/Entity;ZZ)Z",
                InvokeMatch.first(CLS_ENTITY_TYPE, "canSerialize", "()Z"),
                ADAPTER, "canEntityAcceptServerRider",
                "(Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/world/entity/Entity;)Z",
                Arg.aload(1)),
            Hook.tailFilterReturn(
                "isInRain", "()Z",
                ENTITY_TRAITS, "filterIsInRain",
                "(ZLnet/minecraft/world/entity/Entity;)Z",
                Arg.THIS),
            Hook.headVeto(
                "isInWall", "()Z",
                ENTITY_TRAITS, "shouldSkipInWall",
                "(Lnet/minecraft/world/entity/Entity;)Z",
                Arg.THIS),
            // Skip suffocation only for blocks whose active collision policy lets this entity pass.
            Hook.redirectInvoke(
                "lambda$isInWall$0",
                "(Lnet/minecraft/world/phys/AABB;Lnet/minecraft/core/BlockPos;)Z",
                InvokeMatch.first(
                    "net/minecraft/world/level/block/state/BlockState",
                    "isSuffocating",
                    "(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)Z"),
                COLLISION_POLICY, "isSuffocatingForEntity",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;)Z",
                Arg.THIS),
            // #1915: opt-in, cancellable .PortalTravel before PortalProcessor.getPortalDestination
            // so cancelling never loads destination chunks or creates a portal/End obsidian platform.
            Hook.redirectInvoke(
                "handlePortal",
                "()V",
                InvokeMatch.first(
                    "net/minecraft/world/entity/PortalProcessor",
                    "getPortalDestination",
                    "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/world/level/portal/TeleportTransition;"),
                SERVER_POLICY, "onPortalGetDestination",
                "(Lnet/minecraft/world/entity/PortalProcessor;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/world/level/portal/TeleportTransition;"),
            Hook.redirectInvoke(
                "checkFallDamage",
                "(ZLnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;)V",
                InvokeMatch.first(CLS_ENTITY, "resetFallDistance", "()V"),
                BLOCK_LIFECYCLE, "onCheckFallReset",
                "(Lnet/minecraft/world/entity/Entity;)V"),
            // Opt-in .ItemLost (ITEM_LOST_VOID): ItemEntity inherits Entity.onBelowWorld().
            Hook.redirectInvoke(
                "onBelowWorld", "()V",
                InvokeMatch.first(CLS_ENTITY, "discard", "()V"),
                PICKUP_ANVIL, "onEntityBelowWorldDiscard",
                "(Lnet/minecraft/world/entity/Entity;)V"),
            // Zero gravity for active moving-platform carriers without mutating DATA_NO_GRAVITY or NBT.
            Hook.headVeto(
                "getGravity", "()D",
                ENTITY_CARRIER, "isCarried",
                "(Lnet/minecraft/world/entity/Entity;)Z",
                Arg.THIS),
            // Position-aware speed and jump factors for MarrowBlock IMITATE_FRICTION.
            Hook.redirectInvoke(
                "getBlockSpeedFactor", "()F",
                new InvokeMatch("net/minecraft/world/level/block/Block", "getSpeedFactor", "()F", 0),
                BLOCK_EXTRAS, "getBlockSpeedFactor",
                "(Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/entity/Entity;Z)F",
                Arg.THIS, Arg.iconst(0)),
            Hook.redirectInvoke(
                "getBlockSpeedFactor", "()F",
                new InvokeMatch("net/minecraft/world/level/block/Block", "getSpeedFactor", "()F", 1),
                BLOCK_EXTRAS, "getBlockSpeedFactor",
                "(Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/entity/Entity;Z)F",
                Arg.THIS, Arg.iconst(1)),
            Hook.redirectInvoke(
                "getBlockJumpFactor", "()F",
                new InvokeMatch("net/minecraft/world/level/block/Block", "getJumpFactor", "()F", 0),
                BLOCK_EXTRAS, "getBlockJumpFactor",
                "(Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/entity/Entity;Z)F",
                Arg.THIS, Arg.iconst(0)),
            Hook.redirectInvoke(
                "getBlockJumpFactor", "()F",
                new InvokeMatch("net/minecraft/world/level/block/Block", "getJumpFactor", "()F", 1),
                BLOCK_EXTRAS, "getBlockJumpFactor",
                "(Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/entity/Entity;Z)F",
                Arg.THIS, Arg.iconst(1))
        )),
        Map.entry(CLS_SERVER_ENTITY, List.of(
            Hook.tail(
                "addPairing",
                "(Lnet/minecraft/server/level/ServerPlayer;)V",
                ADAPTER, "onEntityTrackStart",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/server/level/ServerPlayer;)V",
                Arg.field(CLS_SERVER_ENTITY, "level", "Lnet/minecraft/server/level/ServerLevel;"),
                Arg.field(CLS_SERVER_ENTITY, "entity", "Lnet/minecraft/world/entity/Entity;"),
                Arg.aload(1)),
            Hook.tail(
                "removePairing",
                "(Lnet/minecraft/server/level/ServerPlayer;)V",
                ADAPTER, "onEntityTrackStop",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/server/level/ServerPlayer;)V",
                Arg.field(CLS_SERVER_ENTITY, "level", "Lnet/minecraft/server/level/ServerLevel;"),
                Arg.field(CLS_SERVER_ENTITY, "entity", "Lnet/minecraft/world/entity/Entity;"),
                Arg.aload(1))
        )),
        Map.entry(CLS_SERVER_PLAYER, List.of(
            // Skip writing RootVehicle when any ancestor vehicle is a non-saveable MarrowEntity
            // (including nested stacks under a saveable root vehicle).
            Hook.headVeto(
                "saveParentVehicle",
                "(Lnet/minecraft/world/level/storage/ValueOutput;)V",
                ADAPTER, "shouldSkipSaveParentVehicle",
                "(Lnet/minecraft/server/level/ServerPlayer;)Z",
                Arg.THIS),
            // Return or drop any carried inventoryMenu stack before dropAllDeathLoot so items held
            // on the cursor inside a MarrowScreen are never stranded or voided on death.
            Hook.head(
                "die",
                "(Lnet/minecraft/world/damagesource/DamageSource;)V",
                ADAPTER, "onServerPlayerDie",
                "(Lnet/minecraft/server/level/ServerPlayer;)V",
                Arg.THIS),
            // Fire .PlayerDeath after returning any carried cursor stack and before dropAllDeathLoot
            // so gravestone and death-tracking mods observe the complete pre-drop inventory.
            Hook.head(
                "die",
                "(Lnet/minecraft/world/damagesource/DamageSource;)V",
                ADAPTER, "onPlayerDeath",
                "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/damagesource/DamageSource;)V",
                Arg.THIS, Arg.aload(1)),
            // #1809: WorldWrite.death_event_set_text hides the broadcast (still sending
            // ClientboundPlayerCombatKillPacket with CommonComponents.EMPTY) by returning FALSE
            // for the first GameRules.get (SHOW_DEATH_MESSAGES), or replaces the Component
            // returned by CombatTracker.getDeathMessage() for both death screen and broadcast.
            Hook.redirectInvoke(
                "die",
                "(Lnet/minecraft/world/damagesource/DamageSource;)V",
                InvokeMatch.first(
                    "net/minecraft/world/level/gamerules/GameRules",
                    "get",
                    "(Lnet/minecraft/world/level/gamerules/GameRule;)Ljava/lang/Object;"),
                WORLD_OPS, "getShowDeathMessagesRule",
                "(Lnet/minecraft/world/level/gamerules/GameRules;Lnet/minecraft/world/level/gamerules/GameRule;)Ljava/lang/Object;"),
            Hook.redirectInvoke(
                "die",
                "(Lnet/minecraft/world/damagesource/DamageSource;)V",
                InvokeMatch.first(
                    "net/minecraft/world/damagesource/CombatTracker",
                    "getDeathMessage",
                    "()Lnet/minecraft/network/chat/Component;"),
                WORLD_OPS, "resolvePlayerDeathMessage",
                "(Lnet/minecraft/world/damagesource/CombatTracker;)Lnet/minecraft/network/chat/Component;"),
            // Always clear any latched OUT_SUPPRESS_VANILLA_DROPS / death-text entry when ServerPlayer.die exits.
            Hook.exit(
                "die",
                "(Lnet/minecraft/world/damagesource/DamageSource;)V",
                ADAPTER, "onAfterPlayerDeath",
                "(Lnet/minecraft/server/level/ServerPlayer;)V",
                Arg.THIS),
            // Track per-player open vanilla container menus (openMenu, openHorseInventory,
            // openNautilusInventory) and closes for WorldRead.player_open_menu.
            Hook.tail(
                "initMenu",
                "(Lnet/minecraft/world/inventory/AbstractContainerMenu;)V",
                ADAPTER, "onServerPlayerInitMenu",
                "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/inventory/AbstractContainerMenu;)V",
                Arg.THIS, Arg.aload(1)),
            // #1821: WorldWrite.set_player_display_name for the player tab list.
            Hook.tailFilterReturn(
                "getTabListDisplayName", "()Lnet/minecraft/network/chat/Component;",
                SERVER_POLICY, "filterTabListDisplayName",
                "(Lnet/minecraft/network/chat/Component;Lnet/minecraft/server/level/ServerPlayer;)Lnet/minecraft/network/chat/Component;",
                Arg.THIS),
            Hook.head(
                "doCloseContainer",
                "()V",
                PICKUP_ANVIL, "onServerPlayerBeforeCloseContainer",
                "(Lnet/minecraft/server/level/ServerPlayer;)V",
                Arg.THIS),
            Hook.tail(
                "doCloseContainer",
                "()V",
                ADAPTER, "onServerPlayerCloseContainer",
                "(Lnet/minecraft/server/level/ServerPlayer;)V",
                Arg.THIS),
            // Route native SignBlockEntity text-edit sessions inside registered posed spaces.
            Hook.headVeto(
                "openTextEdit",
                "(Lnet/minecraft/world/level/block/entity/SignBlockEntity;Lnet/minecraft/world/level/block/entity/SignTextSlot;)V",
                POSED_SPACE_REGISTRY, "onServerPlayerOpenTextEdit",
                "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/block/entity/SignBlockEntity;Lnet/minecraft/world/level/block/entity/SignTextSlot;)Z",
                Arg.THIS, Arg.aload(1), Arg.aload(2)),
            // Fire cancellable .BlockEvent (BEV_START_SLEEP) after alive/sleeping/range checks and
            // before setRespawnPosition or BedRule daytime rejection.
            Hook.headOverrideRef(
                "startSleepInBed",
                "(Lnet/minecraft/world/level/block/AbstractBedBlock;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/attribute/BedRule;Lnet/minecraft/core/BlockPos;)Lcom/mojang/datafixers/util/Either;",
                BLOCK_LIFECYCLE, "onStartSleepInBed",
                "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/block/AbstractBedBlock;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/attribute/BedRule;Lnet/minecraft/core/BlockPos;)Lcom/mojang/datafixers/util/Either;",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.aload(3), Arg.aload(4)),
            // Fire opt-in, non-cancellable .PlayerSleep on every vanilla return of
            // ServerPlayer.startSleepInBed, returning the Either untouched.
            Hook.tailFilterReturn(
                "startSleepInBed",
                "(Lnet/minecraft/world/level/block/AbstractBedBlock;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/attribute/BedRule;Lnet/minecraft/core/BlockPos;)Lcom/mojang/datafixers/util/Either;",
                BLOCK_LIFECYCLE, "onAfterStartSleepInBed",
                "(Lcom/mojang/datafixers/util/Either;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/attribute/BedRule;Lnet/minecraft/core/BlockPos;)Lcom/mojang/datafixers/util/Either;",
                Arg.THIS, Arg.aload(3), Arg.aload(4)),
            // Redirect Monster.isPreventingPlayerRest inside ServerPlayer.startSleepInBed's predicate
            // lambda for opt-in, chained .MonsterPreventsRest (#1447).
            Hook.redirectInvoke(
                "lambda$startSleepInBed$0",
                "(Lnet/minecraft/world/entity/monster/Monster;)Z",
                InvokeMatch.first(
                    "net/minecraft/world/entity/monster/Monster",
                    "isPreventingPlayerRest",
                    "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/player/Player;)Z"),
                BLOCK_LIFECYCLE, "onMonsterPreventsRest",
                "(Lnet/minecraft/world/entity/monster/Monster;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/player/Player;)Z"),
            // #1852: opt-in, non-cancellable .PlayerWake when a sleeping ServerPlayer finishes stopSleepInBed.
            Hook.head(
                "stopSleepInBed",
                "(ZZ)V",
                BLOCK_LIFECYCLE, "onBeforeStopSleepInBed",
                "(Lnet/minecraft/server/level/ServerPlayer;)V",
                Arg.THIS),
            Hook.exit(
                "stopSleepInBed",
                "(ZZ)V",
                BLOCK_LIFECYCLE, "onAfterStopSleepInBed",
                "(Lnet/minecraft/server/level/ServerPlayer;)V",
                Arg.THIS),
            // #1862: skip Peaceful healing and food/saturation refill when HUNGER_RULE_PEACEFUL is set.
            Hook.headVeto(
                "tickRegeneration",
                "()V",
                SERVER_POLICY, "isHungerPeacefulOff",
                "(Lnet/minecraft/server/level/ServerPlayer;)Z",
                Arg.THIS)
        )),
        Map.entry(CLS_BLOCK, List.of(
            // Vanilla blocks drop their loot and ore XP here, so OUT_SUPPRESS_VANILLA_DROPS holds for them
            // while playerDestroy overrides (ice to water, one turtle egg less) still run.
            Hook.headVeto(
                "dropResources",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/entity/BlockEntity;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/item/ItemStack;)V",
                ADAPTER, "onBeforeDropResources",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/item/ItemStack;)Z",
                Arg.aload(0), Arg.aload(1), Arg.aload(2), Arg.aload(4), Arg.aload(5))
        )),
        Map.entry(CLS_SERVER_PLAYER_GAME_MODE, List.of(
            // Fire EV_BLOCK_BREAK before playerWillDestroy/removeBlock so OUT_CANCEL_EVENT vetoes
            // the break (and resends the block state) and OUT_SUPPRESS_VANILLA_DROPS is scoped
            // strictly across every return path of destroyBlock.
            Hook.headVeto(
                "destroyBlock",
                "(Lnet/minecraft/core/BlockPos;)Z",
                ADAPTER, "onBeforeDestroyBlock",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/GameType;)Z",
                Arg.field(CLS_SERVER_PLAYER_GAME_MODE, "level", "Lnet/minecraft/server/level/ServerLevel;"),
                Arg.field(CLS_SERVER_PLAYER_GAME_MODE, "player", "Lnet/minecraft/server/level/ServerPlayer;"),
                Arg.aload(1),
                Arg.field(CLS_SERVER_PLAYER_GAME_MODE, "gameModeForPlayer", "Lnet/minecraft/world/level/GameType;")),
            Hook.redirectInvoke(
                "destroyBlock",
                "(Lnet/minecraft/core/BlockPos;)Z",
                InvokeMatch.first(CLS_SERVER_LEVEL, "removeBlock", "(Lnet/minecraft/core/BlockPos;Z)Z"),
                ADAPTER, "onDestroyBlockRemove",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Z)Z"),
            Hook.exit(
                "destroyBlock",
                "(Lnet/minecraft/core/BlockPos;)Z",
                ADAPTER, "onAfterDestroyBlock",
                "()V"),
            // Dispatch HOOK_BLOCK_INTERACT for vanilla blocks and suppress same-tick offhand
            // fallthrough after a server-handled main-hand interaction.
            Hook.headOverrideRef(
                "useItemOn",
                "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;",
                ADAPTER, "onBeforeUseItemOn",
                "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;Lnet/minecraft/world/level/GameType;)Lnet/minecraft/world/InteractionResult;",
                Arg.aload(1), Arg.aload(2), Arg.aload(3), Arg.aload(4), Arg.aload(5),
                Arg.field(CLS_SERVER_PLAYER_GAME_MODE, "gameModeForPlayer", "Lnet/minecraft/world/level/GameType;")),
            // Dispatch opt-in .BlockInteractCommitted after BlockState.useItemOn or
            // BlockState.useWithoutItem accepts a click that no .BlockInteract pre-hook cancelled.
            Hook.redirectInvoke(
                "useItemOn",
                "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;",
                InvokeMatch.first(
                    "net/minecraft/world/level/block/state/BlockState",
                    "useItemOn",
                    "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;"),
                ADAPTER, "onBlockStateUseItemOn",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;"),
            Hook.redirectInvoke(
                "useItemOn",
                "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;",
                InvokeMatch.first(
                    "net/minecraft/world/level/block/state/BlockState",
                    "useWithoutItem",
                    "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;"),
                ADAPTER, "onBlockStateUseWithoutItem",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/phys/BlockHitResult;Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/world/InteractionResult;",
                Arg.aload(3)),
            Hook.exit(
                "useItemOn",
                "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;",
                ADAPTER, "onAfterUseItemOn",
                "()V"),
            // Suppress back-to-back client-predicted useItem packets after a handled useItemOn.
            Hook.headOverrideRef(
                "useItem",
                "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;",
                ADAPTER, "onBeforeUseItem",
                "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;",
                Arg.aload(1), Arg.aload(2), Arg.aload(3), Arg.aload(4)),
            // Dispatch cancellable HOOK_BLOCK_ATTACK on START_DESTROY_BLOCK with exact sub-block hit UV.
            Hook.headVeto(
                "handleBlockBreakAction",
                "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/network/protocol/game/ServerboundPlayerActionPacket$Action;Lnet/minecraft/core/Direction;II)V",
                BLOCK_OPS, "onBeforeBlockBreakAction",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/GameType;Lnet/minecraft/core/BlockPos;Lnet/minecraft/network/protocol/game/ServerboundPlayerActionPacket$Action;Lnet/minecraft/core/Direction;II)Z",
                Arg.field(CLS_SERVER_PLAYER_GAME_MODE, "level", "Lnet/minecraft/server/level/ServerLevel;"),
                Arg.field(CLS_SERVER_PLAYER_GAME_MODE, "player", "Lnet/minecraft/server/level/ServerPlayer;"),
                Arg.field(CLS_SERVER_PLAYER_GAME_MODE, "gameModeForPlayer", "Lnet/minecraft/world/level/GameType;"),
                Arg.aload(1), Arg.aload(2), Arg.aload(3), Arg.iload(4), Arg.iload(5))
        )),
        Map.entry(CLS_ITEM_USED_ON_LOCATION_TRIGGER, List.of(
            // Skip advancement location checks on player.level() during cross-dimension proxied
            // block actions so ItemUsedOnLocationTrigger.trigger never probes/loads worldLevel at srcPos.
            Hook.headVeto(
                "trigger",
                "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/item/ItemInstance;)V",
                PROXIED_BLOCK_ACTS, "shouldSuppressCrossDimLocationTrigger",
                "(Lnet/minecraft/server/level/ServerPlayer;)Z",
                Arg.aload(1))
        )),
        Map.entry(CLS_ANY_BLOCK_INTERACTION_TRIGGER, List.of(
            Hook.headVeto(
                "trigger",
                "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/item/ItemInstance;)V",
                PROXIED_BLOCK_ACTS, "shouldSuppressCrossDimLocationTrigger",
                "(Lnet/minecraft/server/level/ServerPlayer;)Z",
                Arg.aload(1))
        )),
        Map.entry(CLS_DEFAULT_BLOCK_INTERACTION_TRIGGER, List.of(
            Hook.headVeto(
                "trigger",
                "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/core/BlockPos;)V",
                PROXIED_BLOCK_ACTS, "shouldSuppressCrossDimLocationTrigger",
                "(Lnet/minecraft/server/level/ServerPlayer;)Z",
                Arg.aload(1))
        )),
        Map.entry(CLS_BLOCK_ITEM, List.of(
            // Bracket BlockItem.place 1:1 so pre-place snapshots stay balanced across early
            // returns, nested placements, cancellations, and escaping exceptions.
            Hook.head(
                "place",
                "(Lnet/minecraft/world/item/context/BlockPlaceContext;)Lnet/minecraft/world/InteractionResult;",
                ADAPTER, "onEnterBlockItemPlace",
                "()V"),
            // Capture pre-placement states using the updated BlockPlaceContext (local 2, e.g.
            // ScaffoldingBlockItem) and resolved placementState (local 3) right before placeBlock.
            Hook.beforeInvoke(
                "place",
                "(Lnet/minecraft/world/item/context/BlockPlaceContext;)Lnet/minecraft/world/InteractionResult;",
                InvokeMatch.first(
                    CLS_BLOCK_ITEM,
                    "placeBlock",
                    "(Lnet/minecraft/world/item/context/BlockPlaceContext;Lnet/minecraft/world/level/block/state/BlockState;)Z"),
                ADAPTER, "onBeforeBlockItemPlaceBlock",
                "(Lnet/minecraft/world/item/BlockItem;Lnet/minecraft/world/item/context/BlockPlaceContext;Lnet/minecraft/world/level/block/state/BlockState;)V",
                Arg.THIS, Arg.aload(2), Arg.aload(3)),
            // Dispatch zero-tax HOOK_BLOCK_PLACE for vanilla block placements right after
            // Block.setPlacedBy (after block-state/block-entity tag application, before consume),
            // and roll back captured block changes when a vanilla or MarrowBlock placement is
            // cancelled (paired with patchBlockItemPlaceCancel returning InteractionResult.FAIL).
            Hook.redirectInvoke(
                "place",
                "(Lnet/minecraft/world/item/context/BlockPlaceContext;)Lnet/minecraft/world/InteractionResult;",
                InvokeMatch.first(
                    "net/minecraft/world/level/block/Block",
                    "setPlacedBy",
                    "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/ItemStack;)V"),
                ADAPTER, "onBlockItemSetPlacedBy",
                "(Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/context/BlockPlaceContext;)V",
                Arg.aload(1)),
            Hook.exit(
                "place",
                "(Lnet/minecraft/world/item/context/BlockPlaceContext;)Lnet/minecraft/world/InteractionResult;",
                ADAPTER, "onExitBlockItemPlace",
                "()V")
        )),
        Map.entry(CLS_SERVER_MAIN, List.of(GAME_SHUTDOWN_HOOK)),
        Map.entry(CLS_DEDICATED_SERVER, List.of(
            // Allow MarrowBlock definitions carrying BLK_BYPASS_SPAWN_PROTECTION to bypass spawn protection.
            Hook.headVeto(
                "isUnderSpawnProtection",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/player/Player;)Z",
                WORLD_OPS, "shouldBypassSpawnProtection",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)Z",
                Arg.aload(1), Arg.aload(2))
        )),
        Map.entry(CLS_END_PLATFORM_FEATURE, List.of(
            // Prevent End-platform regeneration from overwriting MarrowBlock with BLK_PROTECT_FROM_END_PLATFORM.
            Hook.redirectInvoke(
                "createEndPlatform",
                "(Lnet/minecraft/world/level/ServerLevelAccessor;Lnet/minecraft/core/BlockPos;Z)V",
                InvokeMatch.first(
                    "net/minecraft/world/level/block/state/BlockState",
                    "is",
                    "(Ljava/lang/Object;)Z"),
                WORLD_OPS, "shouldSkipEndPlatformReplace",
                "(Lnet/minecraft/world/level/block/state/BlockState;Ljava/lang/Object;)Z")
        )),
        Map.entry(CLS_SERVER_PLACE_RECIPE, List.of(
            // Preserve shaped width/height when auto-filling MarrowCustomRecipe entries from the recipe book.
            Hook.redirectInvoke(
                "placeRecipe",
                "(Lnet/minecraft/world/item/crafting/RecipeHolder;Lnet/minecraft/world/entity/player/StackedItemContents;)V",
                InvokeMatch.first(
                    "net/minecraft/recipebook/PlaceRecipeHelper",
                    "placeRecipe",
                    "(IILnet/minecraft/world/item/crafting/Recipe;Ljava/lang/Iterable;Lnet/minecraft/recipebook/PlaceRecipeHelper$Output;)V"),
                WORLD_OPS, "placeRecipeInGrid",
                "(IILnet/minecraft/world/item/crafting/Recipe;Ljava/lang/Iterable;Lnet/minecraft/recipebook/PlaceRecipeHelper$Output;)V")
        )),
        Map.entry(CLS_TAG_LOADER, List.of(
            // Evaluate standalone marrow:conditions (marrow:config) on each contributing tag JSON
            // before TagFile.CODEC runs; skipped/malformed files yield an empty non-replacing TagFile
            // so other mods' entries in the same tag stay intact.
            Hook.redirectInvoke(
                "load",
                "(Lnet/minecraft/server/packs/resources/ResourceManager;)Ljava/util/Map;",
                InvokeMatch.first(
                    "com/mojang/serialization/Codec",
                    "parse",
                    "(Lcom/mojang/serialization/Dynamic;)Lcom/mojang/serialization/DataResult;"),
                RECIPE_CONDITIONS, "parseTagFile",
                "(Lcom/mojang/serialization/Codec;Lcom/mojang/serialization/Dynamic;Lnet/minecraft/resources/Identifier;Ljava/lang/Object;)Lcom/mojang/serialization/DataResult;",
                Arg.aload(6), Arg.THIS),
            // Record resolved non-empty item tags keyed by PendingTags.lookup() so marrow:tag_not_empty
            // evaluates before PendingTags.apply() without touching unbound HolderSet.Named contents.
            Hook.redirectInvoke(
                "loadPendingTags",
                "(Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/core/Registry;)Ljava/util/Optional;",
                InvokeMatch.first(
                    "net/minecraft/core/Registry",
                    "prepareTagReload",
                    "(Lnet/minecraft/tags/TagLoader$LoadResult;)Lnet/minecraft/core/Registry$PendingTags;"),
                RECIPE_CONDITIONS, "prepareTagReloadAndRecord",
                "(Lnet/minecraft/core/Registry;Lnet/minecraft/tags/TagLoader$LoadResult;)Lnet/minecraft/core/Registry$PendingTags;")
        )),
        Map.entry(CLS_REGISTRY_PENDING_REGISTRATION, List.of(
            // Evaluate standalone marrow:conditions on RECIPE, LOOT_TABLE, and ADVANCEMENT JSONs
            // before the element codec runs when PendingRegistration.loadFromResource is called directly.
            Hook.redirectInvoke(
                "loadFromResource",
                "(Lcom/mojang/serialization/Decoder;Lnet/minecraft/resources/RegistryOps;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/server/packs/resources/Resource;)Lcom/mojang/datafixers/util/Either;",
                InvokeMatch.first(
                    "com/mojang/serialization/Decoder",
                    "parse",
                    "(Lcom/mojang/serialization/DynamicOps;Ljava/lang/Object;)Lcom/mojang/serialization/DataResult;"),
                RECIPE_CONDITIONS, "parseRegistryElement",
                "(Lcom/mojang/serialization/Decoder;Lcom/mojang/serialization/DynamicOps;Ljava/lang/Object;Lnet/minecraft/resources/ResourceKey;)Lcom/mojang/serialization/DataResult;",
                Arg.aload(2))
        )),
        Map.entry(CLS_RESOURCE_MANAGER_REGISTRY_LOAD_TASK, List.of(
            // Evaluate standalone marrow:conditions on RECIPE, LOOT_TABLE, and ADVANCEMENT resources
            // during ReloadableServerRegistries.reload, falling back to lower-priority packs (such as
            // vanilla overrides) when skipped and failing closed with a warning without crashing /reload.
            Hook.redirectInvoke(
                "lambda$load$2",
                "(Lnet/minecraft/resources/FileToIdConverter;Lnet/minecraft/resources/RegistryOps;Lnet/minecraft/resources/Identifier;Lnet/minecraft/server/packs/resources/Resource;)Lnet/minecraft/resources/RegistryLoadTask$PendingRegistration;",
                InvokeMatch.first(
                    "net/minecraft/resources/RegistryLoadTask$PendingRegistration",
                    "loadFromResource",
                    "(Lcom/mojang/serialization/Decoder;Lnet/minecraft/resources/RegistryOps;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/server/packs/resources/Resource;)Lcom/mojang/datafixers/util/Either;"),
                RECIPE_CONDITIONS, "loadRegistryResource",
                "(Lcom/mojang/serialization/Decoder;Lnet/minecraft/resources/RegistryOps;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/server/packs/resources/Resource;Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/resources/Identifier;)Lcom/mojang/datafixers/util/Either;",
                Arg.field(CLS_RESOURCE_MANAGER_REGISTRY_LOAD_TASK, "resourceManager",
                    "Lnet/minecraft/server/packs/resources/ResourceManager;"),
                Arg.aload(3)),
            // Drop non-placeholder registry entries skipped by marrow:conditions (returning null so
            // ParallelMapTransform$Container.copyOut omits them before registerElements runs).
            Hook.redirectInvoke(
                "lambda$load$1",
                "(Lnet/minecraft/core/HolderGetter$Provider;Lnet/minecraft/resources/FileToIdConverter;Ljava/util/concurrent/Executor;Ljava/util/Map;)Ljava/util/concurrent/CompletionStage;",
                InvokeMatch.first(
                    "net/minecraft/util/thread/ParallelMapTransform",
                    "schedule",
                    "(Ljava/util/Map;Ljava/util/function/BiFunction;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;"),
                RECIPE_CONDITIONS, "scheduleRegistryLoad",
                "(Ljava/util/Map;Ljava/util/function/BiFunction;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;")
        )),
        Map.entry(CLS_RECIPE_MANAGER, List.of(
            // Exclude recipes matched by WorldWrite.recipe_filter when RecipeManager builds its
            // RecipeMap on server start and /reload (keeping Registries.RECIPE bound for
            // recipe_unlocked advancements; single volatile boolean fast path when idle).
            Hook.redirectInvoke(
                "<init>",
                "(Lnet/minecraft/core/HolderLookup$Provider;)V",
                InvokeMatch.first(
                    "net/minecraft/world/item/crafting/RecipeMap",
                    "create",
                    "(Lnet/minecraft/core/HolderLookup;)Lnet/minecraft/world/item/crafting/RecipeMap;"),
                RECIPE_FILTER, "createFilteredRecipeMap",
                "(Lnet/minecraft/core/HolderLookup;)Lnet/minecraft/world/item/crafting/RecipeMap;")
        )),
        Map.entry(CLS_LOOT_TABLE, List.of(
            // Zero-tax global loot modifier hook (HOOK_LOOT_MODIFY) wrapping outermost getRandomItemsRaw.
            Hook.headVeto(
                "getRandomItemsRaw",
                "(Lnet/minecraft/world/level/storage/loot/LootContext;Ljava/util/function/Consumer;)V",
                BLOCK_OPS, "onLootTableGetRandomItemsRaw",
                "(Lnet/minecraft/world/level/storage/loot/LootTable;Lnet/minecraft/world/level/storage/loot/LootContext;Ljava/util/function/Consumer;)Z",
                Arg.THIS, Arg.aload(1), Arg.aload(2))
        )),
        Map.entry(CLS_ENTITY_STORAGE, List.of(
            // Persist saveable non-player passengers riding a non-saveable MarrowEntity as
            // standalone chunk entities without persisting the non-saveable vehicle itself.
            Hook.redirectInvoke(
                "storeEntities",
                "(Lnet/minecraft/world/level/entity/ChunkEntities;)V",
                InvokeMatch.first(
                    "net/minecraft/nbt/CompoundTag",
                    "put",
                    "(Ljava/lang/String;Lnet/minecraft/nbt/Tag;)Lnet/minecraft/nbt/Tag;"),
                ADAPTER, "onStoreChunkEntities",
                "(Lnet/minecraft/nbt/CompoundTag;Ljava/lang/String;Lnet/minecraft/nbt/Tag;Lnet/minecraft/world/level/entity/ChunkEntities;)Lnet/minecraft/nbt/Tag;",
                Arg.aload(1))
        )),
        Map.entry(CLS_FOOD_DATA, List.of(
            Hook.redirectInvoke(
                "add", "(IF)V",
                InvokeMatch.first("java/lang/Math", "clamp", "(JII)I"),
                SERVER_POLICY, "clampFoodAdd",
                "(JIILnet/minecraft/world/food/FoodData;)I",
                Arg.THIS),
            Hook.tailFilterReturn(
                "needsFood", "()Z",
                SERVER_POLICY, "filterNeedsFood",
                "(ZLnet/minecraft/world/food/FoodData;)Z",
                Arg.THIS),
            Hook.head(
                "tick", "(Lnet/minecraft/server/level/ServerPlayer;)V",
                SERVER_POLICY, "onFoodDataTick",
                "(Lnet/minecraft/world/food/FoodData;Lnet/minecraft/server/level/ServerPlayer;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.redirectInvoke(
                "tick", "(Lnet/minecraft/server/level/ServerPlayer;)V",
                InvokeMatch.first("java/lang/Boolean", "booleanValue", "()Z"),
                SERVER_POLICY, "allowNaturalHungerHeal",
                "(Ljava/lang/Boolean;Lnet/minecraft/server/level/ServerPlayer;)Z",
                Arg.aload(1))
        )),
        Map.entry(CLS_PLAYER, List.of(
            // #4031: WorldWrite.weapon_ammo_rule preference and Infinity-without-ammo (client and server).
            Hook.headOverrideRef(
                "getProjectile",
                "(Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/world/item/ItemStack;",
                WEAPON_AMMO_RULES, "overrideGetProjectile",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/world/item/ItemStack;",
                Arg.THIS, Arg.aload(1)),
            // #1821: WorldWrite.set_player_display_name (server-side ServerPlayer only).
            Hook.tailFilterReturn(
                "getDisplayName", "()Lnet/minecraft/network/chat/Component;",
                SERVER_POLICY, "filterPlayerDisplayName",
                "(Lnet/minecraft/network/chat/Component;Lnet/minecraft/world/entity/player/Player;)Lnet/minecraft/network/chat/Component;",
                Arg.THIS),
            Hook.redirectInvoke(
                "canEat", "(Z)Z",
                InvokeMatch.first(CLS_FOOD_DATA, "needsFood", "()Z"),
                SERVER_POLICY, "playerNeedsFood",
                "(Lnet/minecraft/world/food/FoodData;Lnet/minecraft/world/entity/player/Player;)Z",
                Arg.THIS),
            Hook.redirectInvoke(
                "causeFoodExhaustion", "(F)V",
                InvokeMatch.first(CLS_FOOD_DATA, "addExhaustion", "(F)V"),
                SERVER_POLICY, "addScaledExhaustion",
                "(Lnet/minecraft/world/food/FoodData;FLnet/minecraft/world/entity/player/Player;)V",
                Arg.THIS),
            Hook.headVeto(
                "wantsToStopRiding", "()Z",
                ADAPTER, "shouldPreventSneakDismount",
                "(Lnet/minecraft/world/entity/player/Player;)Z",
                Arg.THIS),
            // Capture attack strength before Player.attack calls onAttack() (which zeroes the ticker
            // prior to target.hurtOrSimulate / LivingEntity.hurtServer).
            Hook.head(
                "attack", "(Lnet/minecraft/world/entity/Entity;)V",
                ADAPTER, "onPlayerAttackBegin",
                "(Lnet/minecraft/world/entity/player/Player;)V",
                Arg.THIS),
            Hook.exit(
                "attack", "(Lnet/minecraft/world/entity/Entity;)V",
                ADAPTER, "onPlayerAttackEnd", "()V"),
            Hook.headVeto(
                "canEat", "(Z)Z",
                PLAYER_OPS, "shouldAllowAlwaysEat",
                "(Lnet/minecraft/world/entity/player/Player;)Z",
                false, true,
                Arg.THIS),
            Hook.headOverrideRef(
                "interactOn",
                "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/InteractionResult;",
                ENTITY_INSPECT, "onPlayerInteractOn",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/InteractionResult;",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.aload(3)),
            Hook.tail(
                "updateSwimming", "()V",
                ENTITY_TRAITS, "onPlayerUpdateSwimming",
                "(Lnet/minecraft/world/entity/player/Player;)V",
                Arg.THIS),
            Hook.redirectInvoke(
                "getDestroySpeed",
                "(Lnet/minecraft/world/level/block/state/BlockState;)F",
                InvokeMatch.first(CLS_PLAYER, "isEyeInFluid", "(Lnet/minecraft/tags/TagKey;)Z"),
                ENTITY_TRAITS, "filterDestroySpeedEyeInFluid",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/tags/TagKey;)Z"),
            Hook.redirectInvoke(
                "getDestroySpeed",
                "(Lnet/minecraft/world/level/block/state/BlockState;)F",
                InvokeMatch.first(CLS_PLAYER, "onGround", "()Z"),
                ENTITY_TRAITS, "filterDestroySpeedOnGround",
                "(Lnet/minecraft/world/entity/player/Player;)Z"),
            Hook.tailFilterReturn(
                "getDestroySpeed",
                "(Lnet/minecraft/world/level/block/state/BlockState;)F",
                ENTITY_TRAITS, "filterDestroySpeed",
                "(FLnet/minecraft/world/entity/player/Player;)F",
                Arg.THIS),
            Hook.tailFilterReturn(
                "hasCorrectToolForDrops",
                "(Lnet/minecraft/world/level/block/state/BlockState;)Z",
                ENTITY_TRAITS, "filterHasCorrectToolForDrops",
                "(ZLnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/level/block/state/BlockState;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.beforeInvoke(
                "actuallyHurt",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)V",
                InvokeMatch.first(CLS_PLAYER, "setHealth", "(F)V"),
                ENTITY_TRAITS, "onLivingActuallyHurt",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)V",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.fload(3)),
            Hook.redirectInvoke(
                "isSweepAttack",
                "(ZZZ)Z",
                InvokeMatch.first(CLS_ITEM_STACK, "is", "(Lnet/minecraft/tags/TagKey;)Z"),
                PROJECTILES, "canItemSweep",
                "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/tags/TagKey;)Z"),
            // #1440: keep sneaking players from stepping off the edge of moving/rotating block volumes.
            Hook.tailFilterReturn(
                "canFallAtLeast",
                "(DDD)Z",
                BLOCK_COLLIDER, "filterCanFallAtLeast",
                "(ZLnet/minecraft/world/entity/player/Player;DDD)Z",
                Arg.THIS, Arg.dload(1), Arg.dload(3), Arg.dload(5))
        )),
        Map.entry(CLS_SIMPLE_CONTAINER, List.of(
            Hook.tail(
                "setChanged", "()V",
                PLAYER_OPS, "onSimpleContainerChanged",
                "(Lnet/minecraft/world/SimpleContainer;)V",
                Arg.THIS),
            Hook.tail(
                "removeItemNoUpdate", "(I)Lnet/minecraft/world/item/ItemStack;",
                PLAYER_OPS, "onSimpleContainerChanged",
                "(Lnet/minecraft/world/SimpleContainer;)V",
                Arg.THIS)
        )),
        Map.entry(CLS_DEFAULT_ATTRIBUTES, List.of(
            Hook.headVeto(
                "hasSupplier",
                "(Lnet/minecraft/world/entity/EntityType;)Z",
                ADAPTER, "hasMarrowEntityAttributes",
                "(Lnet/minecraft/world/entity/EntityType;)Z",
                false, true,
                Arg.aload(0))
        )),
        Map.entry(CLS_CLIENTBOUND_CUSTOM_PAYLOAD, List.of(
            Hook.redirectInvoke(
                "<clinit>", "()V",
                InvokeMatch.all(CLS_CUSTOM_PACKET_PAYLOAD, "codec", DESC_PAYLOAD_CODEC),
                ADAPTER, "wrapPayloadCodec", DESC_PAYLOAD_CODEC)
        )),
        Map.entry(CLS_SERVERBOUND_CUSTOM_PAYLOAD, List.of(
            Hook.redirectInvoke(
                "<clinit>", "()V",
                InvokeMatch.all(CLS_CUSTOM_PACKET_PAYLOAD, "codec", DESC_PAYLOAD_CODEC),
                ADAPTER, "wrapPayloadCodec", DESC_PAYLOAD_CODEC)
        )),
        Map.entry(CLS_SERVER_COMMON_NET, List.of(
            Hook.tail(
                "<init>",
                "(Lnet/minecraft/server/MinecraftServer;Lnet/minecraft/network/Connection;Lnet/minecraft/server/network/CommonListenerCookie;)V",
                ADAPTER, "onServerListenerInit",
                "(Lnet/minecraft/server/network/ServerCommonPacketListenerImpl;Lnet/minecraft/network/Connection;)V",
                Arg.THIS,
                Arg.field(CLS_SERVER_COMMON_NET, "connection", "Lnet/minecraft/network/Connection;")),
            Hook.headVeto(
                "handleCustomPayload",
                "(Lnet/minecraft/network/protocol/common/ServerboundCustomPayloadPacket;)V",
                ADAPTER, "onServerCustomPayload",
                "(Lnet/minecraft/server/network/ServerCommonPacketListenerImpl;Lnet/minecraft/network/protocol/common/ServerboundCustomPayloadPacket;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.head(
                "handlePong",
                "(Lnet/minecraft/network/protocol/common/ServerboundPongPacket;)V",
                ADAPTER, "onServerPong",
                "(Lnet/minecraft/server/network/ServerCommonPacketListenerImpl;Lnet/minecraft/network/protocol/common/ServerboundPongPacket;)V",
                Arg.THIS, Arg.aload(1))
        )),
        Map.entry(CLS_SERVER_CONFIG_NET, List.of(
            Hook.head(
                "startConfiguration",
                "()V",
                ADAPTER, "onServerStartConfiguration",
                "(Lnet/minecraft/server/network/ServerConfigurationPacketListenerImpl;Lnet/minecraft/server/MinecraftServer;Lnet/minecraft/network/Connection;Ljava/util/Queue;)V",
                Arg.THIS,
                Arg.field(CLS_SERVER_COMMON_NET, "server", "Lnet/minecraft/server/MinecraftServer;"),
                Arg.field(CLS_SERVER_COMMON_NET, "connection", "Lnet/minecraft/network/Connection;"),
                Arg.field(CLS_SERVER_CONFIG_NET, "configurationTasks", "Ljava/util/Queue;")),
            Hook.head(
                "onDisconnect",
                "(Lnet/minecraft/network/DisconnectionDetails;)V",
                ADAPTER, "onServerConfigDisconnect",
                "(Lnet/minecraft/server/network/ServerConfigurationPacketListenerImpl;)V",
                Arg.THIS)
        )),
        Map.entry(CLS_SERVER_GAME_NET, List.of(
            // Intercept PLAY-phase Marrow payloads on the Netty thread before
            // ServerGamePacketListenerImpl queues them into PacketProcessor until the next tick.
            Hook.headVeto(
                "handleCustomPayload",
                "(Lnet/minecraft/network/protocol/common/ServerboundCustomPayloadPacket;)V",
                ADAPTER, "onServerCustomPayload",
                "(Lnet/minecraft/server/network/ServerCommonPacketListenerImpl;Lnet/minecraft/network/protocol/common/ServerboundCustomPayloadPacket;)Z",
                Arg.THIS, Arg.aload(1)),
            // Suppress vanilla 26.4.1's spurious build.tooHigh overlay in the awaitingPositionFromClient
            // branch (for example, back-to-back OFF_HAND packet after MAIN_HAND mounts a seat at y < maxY).
            Hook.redirectInvoke(
                "handleUseItemOn",
                "(Lnet/minecraft/network/protocol/game/ServerboundUseItemOnPacket;)V",
                InvokeMatch.all("net/minecraft/server/level/ServerPlayer", "sendBuildLimitMessage", "(ZI)V"),
                BLOCK_EXTRAS, "onSendBuildLimitMessage",
                "(Lnet/minecraft/server/level/ServerPlayer;ZILnet/minecraft/network/protocol/game/ServerboundUseItemOnPacket;)V",
                Arg.aload(1)),
            Hook.tail(
                "handleMovePlayer",
                "(Lnet/minecraft/network/protocol/game/ServerboundMovePlayerPacket;)V",
                ENTITY_TRAITS, "onAfterHandleMovePlayer",
                "(Lnet/minecraft/server/network/ServerGamePacketListenerImpl;)V",
                Arg.THIS),
            // Keep locked entity_set_carrier riders server-authoritative (rotation only) and prevent
            // spurious moved-wrongly, moved-too-quickly, and anti-fly kicks while carried.
            Hook.headVeto(
                "handlePlayerPositionChange",
                "(DDDFFZZ)V",
                ENTITY_CARRIER, "onPlayerPositionChange",
                "(Lnet/minecraft/server/network/ServerGamePacketListenerImpl;DDDFF)Z",
                Arg.THIS, Arg.dload(1), Arg.dload(3), Arg.dload(5), Arg.fload(7), Arg.fload(8)),
            Hook.headVeto(
                "noBlocksAround",
                "(Lnet/minecraft/world/entity/Entity;)Z",
                ENTITY_CARRIER, "isCarriedServer",
                "(Lnet/minecraft/world/entity/Entity;)Z",
                Arg.aload(1)),
            // #1440: prevent spurious anti-fly kicks while standing on a server-side moving block volume.
            Hook.tailFilterReturn(
                "noBlocksAround",
                "(Lnet/minecraft/world/entity/Entity;)Z",
                BLOCK_COLLIDER, "filterNoBlocksAround",
                "(ZLnet/minecraft/world/entity/Entity;)Z",
                Arg.aload(1)),
            // #2376: advance per-player monotonic movement discontinuity counter on every server
            // teleport, respawn, dimension change, rubber-band correction, bed wake-up, or dismount.
            Hook.head(
                "teleport",
                "(Lnet/minecraft/world/entity/PositionMoveRotation;Ljava/util/Set;)V",
                SERVER_POLICY, "onPlayerTeleport",
                "(Lnet/minecraft/server/network/ServerGamePacketListenerImpl;)V",
                Arg.THIS),
            // Skip player "moved too quickly" when a mod disables movement checks for this player.
            Hook.headVeto(
                "shouldCheckPlayerMovement",
                "(Z)Z",
                SERVER_POLICY, "shouldSkipMovementCheck",
                "(Lnet/minecraft/server/network/ServerGamePacketListenerImpl;)Z",
                Arg.THIS),
            // Opt-in .ChatMessage: runs on the server thread (via chatMessageChain = FutureChain(server))
            // before PlayerList.broadcastChatMessage; leaves /say and /me out and preserves detectChatRateSpam().
            Hook.redirectInvoke(
                "broadcastChatMessage",
                "(Lnet/minecraft/network/chat/PlayerChatMessage;)V",
                InvokeMatch.first(
                    "net/minecraft/server/players/PlayerList",
                    "broadcastChatMessage",
                    "(Lnet/minecraft/network/chat/PlayerChatMessage;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/network/chat/ChatType$Bound;)V"),
                PLAYER_OPS, "onBroadcastChatMessage",
                "(Lnet/minecraft/server/players/PlayerList;Lnet/minecraft/network/chat/PlayerChatMessage;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/network/chat/ChatType$Bound;)V"),
            // Apply validated ServerboundSignUpdatePacket directly to posed-space srcDim signs.
            Hook.headVeto(
                "updateSignText",
                "(Lnet/minecraft/network/protocol/game/ServerboundSignUpdatePacket;Ljava/util/List;)V",
                POSED_SPACE_REGISTRY, "onServerUpdateSignText",
                "(Lnet/minecraft/server/network/ServerGamePacketListenerImpl;Lnet/minecraft/network/protocol/game/ServerboundSignUpdatePacket;Ljava/util/List;)Z",
                Arg.THIS, Arg.aload(1), Arg.aload(2))
        )),
        Map.entry(CLS_CONNECTION, List.of(
            // Track Connection -> Netty Channel weakly without reflection (Connection.channel is private).
            Hook.tail(
                "channelActive",
                "(Lio/netty/channel/ChannelHandlerContext;)V",
                BULK_NET, "onChannelActive",
                "(Lnet/minecraft/network/Connection;Lio/netty/channel/ChannelHandlerContext;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.tail(
                "channelInactive",
                "(Lio/netty/channel/ChannelHandlerContext;)V",
                BULK_NET, "onChannelInactive",
                "(Lnet/minecraft/network/Connection;Lio/netty/channel/ChannelHandlerContext;)V",
                Arg.THIS, Arg.aload(1))
        )),
        // .Advancement (#1788): fires once inside PlayerAdvancements.award's
        // `if (grantProgress && !wasDone && progress.isDone())` block, immediately after
        // AdvancementRewards.grant(this.player) and before Advancement.display().
        Map.entry(CLS_PLAYER_ADVANCEMENTS, List.of(
            Hook.beforeInvoke(
                "award",
                "(Lnet/minecraft/advancements/AdvancementHolder;Ljava/lang/String;)Z",
                InvokeMatch.first(
                    "net/minecraft/advancements/Advancement",
                    "display",
                    "()Ljava/util/Optional;"),
                SERVER_POLICY, "onAdvancementCompleted",
                "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/advancements/AdvancementHolder;)V",
                Arg.field(CLS_PLAYER_ADVANCEMENTS, "player", "Lnet/minecraft/server/level/ServerPlayer;"),
                Arg.aload(1))
        )),
        Map.entry(CLS_PLAYER_LIST, List.of(
            Hook.tail(
                "placeNewPlayer",
                "(Lnet/minecraft/network/Connection;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/server/network/CommonListenerCookie;)V",
                BULK_NET, "onPlaceNewPlayer",
                "(Lnet/minecraft/network/Connection;Lnet/minecraft/server/level/ServerPlayer;)V",
                Arg.aload(1), Arg.aload(2)),
            Hook.tail(
                "placeNewPlayer",
                "(Lnet/minecraft/network/Connection;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/server/network/CommonListenerCookie;)V",
                ADAPTER, "onPlayerJoin",
                "(Lnet/minecraft/server/level/ServerPlayer;)V",
                Arg.aload(2)),
            Hook.head(
                "remove",
                "(Lnet/minecraft/server/level/ServerPlayer;)V",
                ADAPTER, "onPlayerLeave",
                "(Lnet/minecraft/server/level/ServerPlayer;)V",
                Arg.aload(1)),
            // Fire .PlayerRespawn right before returning the newly spawned ServerPlayer (covers both
            // death respawn with keepEverything=false and End portal return with keepEverything=true).
            Hook.tailFilterReturn(
                "respawn",
                "(Lnet/minecraft/server/level/ServerPlayer;ZLnet/minecraft/world/entity/Entity$RemovalReason;)Lnet/minecraft/server/level/ServerPlayer;",
                ADAPTER, "onPlayerRespawn",
                "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/server/level/ServerPlayer;Z)Lnet/minecraft/server/level/ServerPlayer;",
                Arg.aload(1), Arg.iload(2))
        )),
        Map.entry(CLS_DISPENSER_BLOCK, List.of(
            Hook.redirectInvoke(
                "dispenseFrom",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;)V",
                InvokeMatch.first(
                    "net/minecraft/core/dispenser/DispenseBehavior",
                    "dispense",
                    "(Ljava/lang/Iterable;Lnet/minecraft/core/dispenser/BlockSource;Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/world/item/ItemStack;"),
                CRAFT_BLOCK_OPS, "onDispenseBehavior",
                "(Ljava/lang/Iterable;Lnet/minecraft/core/dispenser/BlockSource;Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/world/item/ItemStack;")
        )),
        Map.entry(CLS_BLOCK_ENTITY_TYPE, List.of(
            Hook.tailFilterReturn(
                "isValid",
                "(Lnet/minecraft/world/level/block/state/BlockState;)Z",
                CRAFT_BLOCK_OPS, "filterBlockEntityValid",
                "(ZLnet/minecraft/world/level/block/entity/BlockEntityType;Lnet/minecraft/world/level/block/state/BlockState;)Z",
                Arg.THIS, Arg.aload(1))
        )),
        Map.entry(CLS_FIRE_BLOCK, List.of(
            Hook.tailFilterReturn(
                "getIgniteOdds",
                "(Lnet/minecraft/world/level/block/state/BlockState;)I",
                CRAFT_BLOCK_OPS, "filterFireIgniteOdds",
                "(ILnet/minecraft/world/level/block/state/BlockState;)I",
                Arg.aload(1)),
            Hook.tailFilterReturn(
                "getBurnOdds",
                "(Lnet/minecraft/world/level/block/state/BlockState;)I",
                CRAFT_BLOCK_OPS, "filterFireBurnOdds",
                "(ILnet/minecraft/world/level/block/state/BlockState;)I",
                Arg.aload(1))
        )),
        Map.entry(CLS_CAMPFIRE_BLOCK, List.of(
            Hook.tailFilterReturn(
                "isSmokeSource",
                "(Lnet/minecraft/world/level/block/state/BlockState;)Z",
                CRAFT_BLOCK_OPS, "filterCampfireSmokeSource",
                "(ZLnet/minecraft/world/level/block/state/BlockState;)Z",
                Arg.aload(1))
        )),
        Map.entry(CLS_REDSTONE_WIRE_BLOCK, List.of(
            Hook.beforeInvoke(
                "onPlace",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Z)V",
                InvokeMatch.first(
                    CLS_REDSTONE_WIRE_BLOCK,
                    "updatePowerStrength",
                    "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/redstone/Orientation;Z)V"),
                REDSTONE_WIRE, "onWireAdded",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)V",
                Arg.aload(2), Arg.aload(3), Arg.aload(1)),
            Hook.beforeInvoke(
                "affectNeighborsAfterRemoval",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Z)V",
                InvokeMatch.first(
                    CLS_REDSTONE_WIRE_BLOCK,
                    "updatePowerStrength",
                    "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/redstone/Orientation;Z)V"),
                REDSTONE_WIRE, "onWireRemoved",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)V",
                Arg.aload(2), Arg.aload(3), Arg.aload(1)),
            Hook.headVeto(
                "updatePowerStrength",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/redstone/Orientation;Z)V",
                REDSTONE_WIRE, "consumeSkipUpdatePowerStrength",
                "(Lnet/minecraft/world/level/Level;)Z",
                Arg.aload(1)),
            Hook.headVeto(
                "neighborChanged",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/level/redstone/Orientation;Z)V",
                REDSTONE_WIRE, "onWireUpdated",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/redstone/Orientation;)Z",
                Arg.aload(2), Arg.aload(3), Arg.aload(1), Arg.aload(5))
        )),
        Map.entry(CLS_EXPERIMENTAL_REDSTONE_UTILS, List.of(
            Hook.tailFilterReturn(
                "initialOrientation",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/Direction;Lnet/minecraft/core/Direction;)Lnet/minecraft/world/level/redstone/Orientation;",
                REDSTONE_WIRE, "filterInitialOrientation",
                "(Lnet/minecraft/world/level/redstone/Orientation;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/Direction;)Lnet/minecraft/world/level/redstone/Orientation;",
                Arg.aload(0), Arg.aload(1))
        )),
        Map.entry(CLS_ENCHANTMENT_MENU, List.of(
            Hook.redirectInvoke(
                "getEnchantmentList",
                "(Lnet/minecraft/core/HolderGetter$Provider;Lnet/minecraft/world/item/ItemStack;II)Ljava/util/List;",
                InvokeMatch.first(
                    CLS_ENCHANTMENT_HELPER,
                    "selectEnchantment",
                    "(Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/item/ItemStack;ILjava/util/stream/Stream;)Ljava/util/List;"),
                BLOCK_ENTITY_NBT, "selectTableEnchantments",
                "(Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/item/ItemStack;ILjava/util/stream/Stream;)Ljava/util/List;")
        )),
        Map.entry(CLS_ENCHANTMENT, List.of(
            Hook.headVeto(
                "isPrimaryItem",
                "(Lnet/minecraft/world/item/ItemStack;)Z",
                BLOCK_ENTITY_NBT, "shouldDenyPrimaryEnchant",
                "(Lnet/minecraft/world/item/enchantment/Enchantment;Lnet/minecraft/world/item/ItemStack;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.headVeto(
                "isSupportedItem",
                "(Lnet/minecraft/world/item/ItemStack;)Z",
                BLOCK_ENTITY_NBT, "shouldDenySupportedEnchant",
                "(Lnet/minecraft/world/item/enchantment/Enchantment;Lnet/minecraft/world/item/ItemStack;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.headVeto(
                "canEnchant",
                "(Lnet/minecraft/world/item/ItemStack;)Z",
                BLOCK_ENTITY_NBT, "shouldDenySupportedEnchant",
                "(Lnet/minecraft/world/item/enchantment/Enchantment;Lnet/minecraft/world/item/ItemStack;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.tailFilterReturn(
                "isPrimaryItem",
                "(Lnet/minecraft/world/item/ItemStack;)Z",
                BLOCK_ENTITY_NBT, "filterAllowPrimaryEnchant",
                "(ZLnet/minecraft/world/item/enchantment/Enchantment;Lnet/minecraft/world/item/ItemStack;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.tailFilterReturn(
                "isSupportedItem",
                "(Lnet/minecraft/world/item/ItemStack;)Z",
                BLOCK_ENTITY_NBT, "filterAllowSupportedEnchant",
                "(ZLnet/minecraft/world/item/enchantment/Enchantment;Lnet/minecraft/world/item/ItemStack;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.tailFilterReturn(
                "canEnchant",
                "(Lnet/minecraft/world/item/ItemStack;)Z",
                BLOCK_ENTITY_NBT, "filterAllowSupportedEnchant",
                "(ZLnet/minecraft/world/item/enchantment/Enchantment;Lnet/minecraft/world/item/ItemStack;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.tailFilterReturn(
                "areCompatible",
                "(Lnet/minecraft/core/Holder;Lnet/minecraft/core/Holder;)Z",
                BLOCK_ENTITY_NBT, "filterAreCompatible",
                "(ZLnet/minecraft/core/Holder;Lnet/minecraft/core/Holder;)Z",
                Arg.aload(0), Arg.aload(1))
        )),
        Map.entry(CLS_ABSTRACT_SKELETON, List.of(
            Hook.redirectInvoke(
                "reassessWeaponGoal", "()V",
                InvokeMatch.first("net/minecraft/world/entity/projectile/ProjectileUtil", "getWeaponHoldingHand",
                    "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/Item;)Lnet/minecraft/world/InteractionHand;"),
                PROJECTILES, "getBowHoldingHand",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/Item;)Lnet/minecraft/world/InteractionHand;"),
            Hook.redirectInvoke(
                "reassessWeaponGoal", "()V",
                InvokeMatch.first(CLS_ITEM_STACK, "is", "(Ljava/lang/Object;)Z"),
                PROJECTILES, "isBowStack",
                "(Lnet/minecraft/world/item/ItemStack;Ljava/lang/Object;)Z"),
            Hook.redirectInvoke(
                "performRangedAttack", "(Lnet/minecraft/world/entity/LivingEntity;F)V",
                InvokeMatch.first("net/minecraft/world/entity/projectile/ProjectileUtil", "getWeaponHoldingHand",
                    "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/Item;)Lnet/minecraft/world/InteractionHand;"),
                PROJECTILES, "getBowHoldingHand",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/Item;)Lnet/minecraft/world/InteractionHand;"),
            Hook.tailFilterReturn(
                "canUseNonMeleeWeapon", "(Lnet/minecraft/world/item/ItemStack;)Z",
                PROJECTILES, "filterCanUseNonMeleeWeapon",
                "(ZLnet/minecraft/world/item/ItemStack;)Z",
                Arg.aload(1))
        )),
        Map.entry(CLS_RANGED_BOW_ATTACK_GOAL, List.of(
            Hook.tailFilterReturn(
                "isHoldingBow", "()Z",
                PROJECTILES, "filterIsHoldingBow",
                "(ZLnet/minecraft/world/entity/monster/Monster;)Z",
                Arg.field(CLS_RANGED_BOW_ATTACK_GOAL, "mob", "Lnet/minecraft/world/entity/monster/Monster;")),
            Hook.redirectInvoke(
                "tick", "()V",
                InvokeMatch.first("net/minecraft/world/entity/projectile/ProjectileUtil", "getWeaponHoldingHand",
                    "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/Item;)Lnet/minecraft/world/InteractionHand;"),
                PROJECTILES, "getBowHoldingHand",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/Item;)Lnet/minecraft/world/InteractionHand;")
        )),
        Map.entry(CLS_BREWING_POTION_SLOT, List.of(
            Hook.tail(
                "onTake",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;)V",
                CUSTOM_BREWING, "onPotionSlotTake",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;)V",
                Arg.aload(1), Arg.aload(2))
        )),
        Map.entry(CLS_BREWING_STAND_BLOCK_ENTITY, List.of(
            Hook.headVeto(
                "doBrew",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/entity/BrewingStandBlockEntity;)V",
                CUSTOM_BREWING, "onDoBrew",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/entity/BrewingStandBlockEntity;)Z",
                Arg.aload(0), Arg.aload(1), Arg.aload(2))
        )),
        Map.entry(CLS_CREATIVE_MODE_TAB, List.of(
            Hook.headOverrideRef(
                "getIconItem",
                "()Lnet/minecraft/world/item/ItemStack;",
                CREATIVE_VARIANTS, "overrideIconItem",
                "(Lnet/minecraft/world/item/CreativeModeTab;)Lnet/minecraft/world/item/ItemStack;",
                Arg.THIS),
            Hook.headVeto(
                "buildContents",
                "(Lnet/minecraft/world/item/CreativeModeTab$ItemDisplayParameters;)V",
                CREATIVE_PREWARM, "install",
                "(Lnet/minecraft/world/item/CreativeModeTab;Lnet/minecraft/world/item/CreativeModeTab$ItemDisplayParameters;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.tail(
                "buildContents",
                "(Lnet/minecraft/world/item/CreativeModeTab$ItemDisplayParameters;)V",
                ADAPTER, "onBuildCreativeTabContents",
                "(Lnet/minecraft/world/item/CreativeModeTab;Lnet/minecraft/world/item/CreativeModeTab$ItemDisplayParameters;)V",
                Arg.THIS, Arg.aload(1))
        )),
        // Include MarrowBlock positions imitating >1.0-tall (or out-of-unit-cube) collision shapes
        // in BlockCollisions' 1-block outer cursor shell without disabling static shape caches.
        Map.entry(CLS_BLOCK_COLLISIONS, List.of(
            Hook.redirectInvoke(
                "computeNext",
                "()Ljava/lang/Object;",
                InvokeMatch.first(
                    "net/minecraft/world/level/block/state/BlockState",
                    "hasLargeCollisionShape",
                    "()Z"),
                BLOCK_EXTRAS, "hasLargeCollisionShape",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/CollisionGetter;Lnet/minecraft/core/BlockPos;)Z",
                Arg.field(CLS_BLOCK_COLLISIONS, "collisionGetter", "Lnet/minecraft/world/level/CollisionGetter;"),
                Arg.field(CLS_BLOCK_COLLISIONS, "pos", "Lnet/minecraft/core/BlockPos$MutableBlockPos;")),
            Hook.redirectInvoke(
                "computeNext",
                "()Ljava/lang/Object;",
                InvokeMatch.first(
                    "net/minecraft/world/phys/shapes/CollisionContext",
                    "getCollisionShape",
                    "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/CollisionGetter;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/phys/shapes/VoxelShape;"),
                ENTITY_TRAITS, "filterPhaseCollisionShape",
                "(Lnet/minecraft/world/phys/shapes/CollisionContext;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/CollisionGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/AABB;Z)Lnet/minecraft/world/phys/shapes/VoxelShape;",
                Arg.field(CLS_BLOCK_COLLISIONS, "box", "Lnet/minecraft/world/phys/AABB;"),
                Arg.field(CLS_BLOCK_COLLISIONS, "onlySuffocatingBlocks", "Z"))
        )),
        // Position-aware block light emission for MarrowBlock IMITATE_LIGHT (lock-free on ServerLighting).
        Map.entry(CLS_BLOCK_LIGHT_ENGINE, List.of(
            Hook.redirectInvoke(
                "getEmission",
                "(JLnet/minecraft/world/level/block/state/BlockState;)I",
                InvokeMatch.first("net/minecraft/world/level/block/state/BlockState", "getLightEmission", "()I"),
                BLOCK_EXTRAS, "getBlockLightEmission",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/chunk/LightChunkGetter;J)I",
                Arg.field(CLS_BLOCK_LIGHT_ENGINE, "chunkSource", "Lnet/minecraft/world/level/chunk/LightChunkGetter;"),
                Arg.lload(1)),
            Hook.redirectInvoke(
                "propagateLightSources",
                "(Lnet/minecraft/world/level/ChunkPos;)V",
                InvokeMatch.first("net/minecraft/world/level/chunk/LightChunk", "findBlockLightSources", "(Ljava/util/function/BiConsumer;)V"),
                BLOCK_EXTRAS, "findBlockLightSources",
                "(Lnet/minecraft/world/level/chunk/LightChunk;Ljava/util/function/BiConsumer;Lnet/minecraft/world/level/chunk/LightChunkGetter;Lnet/minecraft/world/level/ChunkPos;)V",
                Arg.field(CLS_BLOCK_LIGHT_ENGINE, "chunkSource", "Lnet/minecraft/world/level/chunk/LightChunkGetter;"),
                Arg.aload(1)),
            Hook.redirectInvoke(
                "lambda$propagateLightSources$0",
                "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)V",
                InvokeMatch.first("net/minecraft/world/level/block/state/BlockState", "getLightEmission", "()I"),
                BLOCK_EXTRAS, "getBlockLightEmissionAt",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/chunk/LightChunkGetter;Lnet/minecraft/core/BlockPos;)I",
                Arg.field(CLS_BLOCK_LIGHT_ENGINE, "chunkSource", "Lnet/minecraft/world/level/chunk/LightChunkGetter;"),
                Arg.aload(1))
        )),
        Map.entry(CLS_BLOCK_GETTER, List.of(
            Hook.redirectInvoke(
                "getLightEmission",
                "(Lnet/minecraft/core/BlockPos;)I",
                InvokeMatch.first("net/minecraft/world/level/block/state/BlockState", "getLightEmission", "()I"),
                BLOCK_EXTRAS, "getLightEmission",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)I",
                Arg.THIS, Arg.aload(1))
        )),
        // Position-aware block friction for MarrowBlock IMITATE_FRICTION on boats and leashed entities.
        Map.entry(CLS_ABSTRACT_MINECART, List.of(
            Hook.redirectInvoke(
                "getRedstoneDirection", "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/phys/Vec3;",
                InvokeMatch.all("net/minecraft/world/level/block/state/BlockState", "is", "(Ljava/lang/Object;)Z"),
                BLOCK_BASES, "isRailBlock",
                "(Lnet/minecraft/world/level/block/state/BlockState;Ljava/lang/Object;)Z")
        )),
        Map.entry(CLS_OLD_MINECART_BEHAVIOR, List.of(
            Hook.tailFilterReturn(
                "getMaxSpeed", "(Lnet/minecraft/server/level/ServerLevel;)D",
                SERVER_POLICY, "filterMinecartMaxSpeed",
                "(DLnet/minecraft/world/entity/vehicle/minecart/MinecartBehavior;)D",
                Arg.THIS),
            Hook.redirectInvoke(
                "moveAlongTrack", "(Lnet/minecraft/server/level/ServerLevel;)V",
                InvokeMatch.first("java/lang/Math", "min", "(DD)D"),
                SERVER_POLICY, "clampOldMinecartHorizontalSpeed",
                "(DDLnet/minecraft/world/entity/vehicle/minecart/MinecartBehavior;)D",
                Arg.THIS),
            Hook.redirectInvoke(
                "tick", "()V",
                InvokeMatch.all("net/minecraft/world/level/block/state/BlockState", "is", "(Ljava/lang/Object;)Z"),
                BLOCK_BASES, "isRailBlock",
                "(Lnet/minecraft/world/level/block/state/BlockState;Ljava/lang/Object;)Z"),
            Hook.redirectInvoke(
                "moveAlongTrack", "(Lnet/minecraft/server/level/ServerLevel;)V",
                InvokeMatch.all("net/minecraft/world/level/block/state/BlockState", "is", "(Ljava/lang/Object;)Z"),
                BLOCK_BASES, "isRailBlock",
                "(Lnet/minecraft/world/level/block/state/BlockState;Ljava/lang/Object;)Z")
        )),
        Map.entry(CLS_NEW_MINECART_BEHAVIOR, List.of(
            Hook.tailFilterReturn(
                "getMaxSpeed", "(Lnet/minecraft/server/level/ServerLevel;)D",
                SERVER_POLICY, "filterMinecartMaxSpeed",
                "(DLnet/minecraft/world/entity/vehicle/minecart/MinecartBehavior;)D",
                Arg.THIS),
            Hook.redirectInvoke(
                "moveAlongTrack", "(Lnet/minecraft/server/level/ServerLevel;)V",
                InvokeMatch.all("net/minecraft/world/level/block/state/BlockState", "is", "(Ljava/lang/Object;)Z"),
                BLOCK_BASES, "isRailBlock",
                "(Lnet/minecraft/world/level/block/state/BlockState;Ljava/lang/Object;)Z"),
            Hook.redirectInvoke(
                "calculateHaltTrackSpeed",
                "(Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/world/phys/Vec3;",
                InvokeMatch.all("net/minecraft/world/level/block/state/BlockState", "is", "(Ljava/lang/Object;)Z"),
                BLOCK_BASES, "isRailBlock",
                "(Lnet/minecraft/world/level/block/state/BlockState;Ljava/lang/Object;)Z"),
            Hook.redirectInvoke(
                "calculateBoostTrackSpeed",
                "(Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/world/phys/Vec3;",
                InvokeMatch.all("net/minecraft/world/level/block/state/BlockState", "is", "(Ljava/lang/Object;)Z"),
                BLOCK_BASES, "isRailBlock",
                "(Lnet/minecraft/world/level/block/state/BlockState;Ljava/lang/Object;)Z")
        )),
        Map.entry(CLS_MINECART_FURNACE, List.of(
            Hook.tailFilterReturn(
                "getMaxSpeed", "(Lnet/minecraft/server/level/ServerLevel;)D",
                SERVER_POLICY, "filterMinecartEntityMaxSpeed",
                "(DLnet/minecraft/world/entity/vehicle/minecart/AbstractMinecart;)D",
                Arg.THIS)
        )),
        Map.entry(CLS_ABSTRACT_BOAT, List.of(
            Hook.redirectInvoke(
                "getGroundFriction", "()F",
                InvokeMatch.first("net/minecraft/world/level/block/Block", "getFriction", "()F"),
                BLOCK_EXTRAS, "getBlockFrictionAt",
                "(Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/BlockPos;)F",
                Arg.THIS, Arg.aload(12))
        )),
        Map.entry(CLS_LEASHABLE, List.of(
            Hook.redirectInvoke(
                "angularFriction",
                "(Lnet/minecraft/world/entity/Entity;)F",
                InvokeMatch.first("net/minecraft/world/level/block/Block", "getFriction", "()F"),
                BLOCK_EXTRAS, "getBlockFrictionBelow",
                "(Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/entity/Entity;)F",
                Arg.aload(0))
        )),
        Map.entry(CLS_EXPLOSION_DAMAGE_CALC, List.of(
            Hook.tailFilterReturn(
                "getBlockExplosionResistance",
                "(Lnet/minecraft/world/level/Explosion;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;)Ljava/util/Optional;",
                COLLISION_POLICY, "filterExplosionResistance",
                "(Ljava/util/Optional;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;)Ljava/util/Optional;",
                Arg.aload(2), Arg.aload(3), Arg.aload(4), Arg.aload(5)),
            Hook.tailFilterReturn(
                "shouldBlockExplode",
                "(Lnet/minecraft/world/level/Explosion;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;F)Z",
                COLLISION_POLICY, "filterShouldBlockExplode",
                "(ZLnet/minecraft/world/level/block/state/BlockState;)Z",
                Arg.aload(4))
        )),
        Map.entry(CLS_WITHER_SKULL, List.of(
            Hook.tailFilterReturn(
                "getBlockExplosionResistance",
                "(Lnet/minecraft/world/level/Explosion;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;F)F",
                COLLISION_POLICY, "filterWitherSkullResistance",
                "(FLnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;F)F",
                Arg.aload(2), Arg.aload(3), Arg.fload(6))
        )),
        Map.entry(CLS_WITHER_BOSS, List.of(
            Hook.redirectInvoke(
                "customServerAiStep",
                "(Lnet/minecraft/server/level/ServerLevel;)V",
                InvokeMatch.first(
                    "net/minecraft/server/level/ServerLevel",
                    "destroyBlock",
                    "(Lnet/minecraft/core/BlockPos;ZLnet/minecraft/world/entity/Entity;)Z"),
                COLLISION_POLICY, "onWitherDestroyBlock",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;ZLnet/minecraft/world/entity/Entity;)Z"),
            Hook.tail(
                "<init>",
                "(Lnet/minecraft/world/entity/EntityType;Lnet/minecraft/world/level/Level;)V",
                ENTITY_CONTROL, "onWitherBossInit",
                "(Lnet/minecraft/world/entity/boss/wither/WitherBoss;Lnet/minecraft/server/level/ServerBossEvent;)V",
                Arg.THIS,
                Arg.field(CLS_WITHER_BOSS, "bossEvent", "Lnet/minecraft/server/level/ServerBossEvent;"))
        )),
        Map.entry(CLS_ENDER_DRAGON, List.of(
            Hook.tailFilterReturn(
                "canAttack", "(Lnet/minecraft/world/entity/LivingEntity;)Z",
                SERVER_POLICY, "filterMobCanAttack",
                "(ZLnet/minecraft/world/entity/Mob;Lnet/minecraft/world/entity/LivingEntity;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.redirectInvoke(
                "checkWalls",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/phys/AABB;)Z",
                InvokeMatch.first(
                    "net/minecraft/server/level/ServerLevel",
                    "removeBlock",
                    "(Lnet/minecraft/core/BlockPos;Z)Z"),
                COLLISION_POLICY, "onDragonRemoveBlock",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Z)Z")
        )),
        Map.entry(CLS_NOTE_BLOCK, List.of(
            Hook.afterInvoke(
                "playNote",
                "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)V",
                InvokeMatch.first(
                    "net/minecraft/world/level/Level",
                    "blockEvent",
                    "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;II)V"),
                BLOCK_LIFECYCLE, "onNoteBlockPlay",
                "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)V",
                Arg.aload(1), Arg.aload(2), Arg.aload(3), Arg.aload(4))
        )),
        // #1720: refresh ORIGINAL_ITEM_COMPONENTS and re-apply item_set_default_components* after /reload.
        Map.entry(CLS_RELOADABLE_SERVER_RESOURCES, List.of(
            Hook.tail(
                "updateComponentsAndStaticRegistryTags",
                "()V",
                WORLD_OPS, "onAfterServerComponentsReload",
                "()V")
        )),
        // #1647: MEXT/MVTH custom villager-threat flee distances (zero reflection, zero boxing).
        Map.entry(CLS_VILLAGER_HOSTILES_SENSOR, List.of(
            Hook.headVeto(
                "isHostile",
                "(Lnet/minecraft/world/entity/LivingEntity;)Z",
                ENTITY_BASES, "isVillagerThreat",
                "(Lnet/minecraft/world/entity/LivingEntity;)Z",
                false, true,
                Arg.aload(1)),
            Hook.headVeto(
                "isClose",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/entity/LivingEntity;)Z",
                ENTITY_BASES, "isVillagerThreatClose",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/entity/LivingEntity;)Z",
                false, true,
                Arg.aload(1), Arg.aload(2)),
            Hook.headVeto(
                "isClose",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/entity/LivingEntity;)Z",
                ENTITY_BASES, "isVillagerThreatFar",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/entity/LivingEntity;)Z",
                false, false,
                Arg.aload(1), Arg.aload(2))
        )),
        // #1586: MEXT/MRAD custom raid-wave participants (zero reflection, no RaiderType enum mutation).
        Map.entry(CLS_RAID, List.of(
            Hook.beforeInvoke(
                "spawnGroup",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)V",
                InvokeMatch.first(CLS_RAID, "updateBossbar", "()V"),
                ENTITY_BASES, "onRaidSpawnGroup",
                "(Lnet/minecraft/world/entity/raid/Raid;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;IZIZ)V",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.iload(4), Arg.iload(6),
                Arg.field(CLS_RAID, "numGroups", "I"), Arg.iload(3)),
            // #1833: WorldWrite.set_raid_waves overrides for vanilla Raid$RaiderType counts and bonus spawns.
            Hook.tailFilterReturn(
                "getDefaultNumSpawns",
                "(Lnet/minecraft/world/entity/raid/Raid$RaiderType;IZ)I",
                ENTITY_BASES, "filterRaidDefaultSpawns",
                "(ILjava/lang/Enum;IZI)I",
                Arg.aload(1), Arg.iload(2), Arg.iload(3), Arg.field(CLS_RAID, "numGroups", "I")),
            Hook.tailFilterReturn(
                "getPotentialBonusSpawns",
                "(Lnet/minecraft/world/entity/raid/Raid$RaiderType;Lnet/minecraft/util/RandomSource;ILnet/minecraft/world/DifficultyInstance;Z)I",
                ENTITY_BASES, "filterRaidBonusSpawns",
                "(ILjava/lang/Enum;IZI)I",
                Arg.aload(1), Arg.iload(3), Arg.iload(5), Arg.field(CLS_RAID, "numGroups", "I"))
        )),
        // #1587: MBLX path_door (WalkNodeEvaluator, DoorInteractGoal, InteractWithDoor, BEV_MOB_DOOR).
        Map.entry(CLS_WALK_NODE_EVALUATOR, List.of(
            Hook.headOverrideRef(
                "getPathTypeFromState",
                "(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/pathfinder/PathType;",
                BLOCK_LIFECYCLE, "overridePathDoorType",
                "(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/pathfinder/PathType;",
                Arg.aload(0), Arg.aload(1))
        )),
        Map.entry(CLS_DOOR_INTERACT_GOAL, List.of(
            Hook.redirectInvoke(
                "canUse",
                "()Z",
                InvokeMatch.all(CLS_DOOR_BLOCK, "isWoodenDoor", "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)Z"),
                BLOCK_LIFECYCLE, "isWoodenOrPathDoor",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)Z"),
            Hook.headVeto(
                "isOpen",
                "()Z",
                BLOCK_LIFECYCLE, "isPathDoorGoalOpen",
                "(Lnet/minecraft/world/entity/Mob;Lnet/minecraft/core/BlockPos;Z)Z",
                false, true,
                Arg.field(CLS_DOOR_INTERACT_GOAL, "mob", "Lnet/minecraft/world/entity/Mob;"),
                Arg.field(CLS_DOOR_INTERACT_GOAL, "doorPos", "Lnet/minecraft/core/BlockPos;"),
                Arg.field(CLS_DOOR_INTERACT_GOAL, "hasDoor", "Z")),
            Hook.headVeto(
                "isOpen",
                "()Z",
                BLOCK_LIFECYCLE, "isPathDoorGoalClosed",
                "(Lnet/minecraft/world/entity/Mob;Lnet/minecraft/core/BlockPos;Z)Z",
                false, false,
                Arg.field(CLS_DOOR_INTERACT_GOAL, "mob", "Lnet/minecraft/world/entity/Mob;"),
                Arg.field(CLS_DOOR_INTERACT_GOAL, "doorPos", "Lnet/minecraft/core/BlockPos;"),
                Arg.field(CLS_DOOR_INTERACT_GOAL, "hasDoor", "Z")),
            Hook.headVeto(
                "setOpen",
                "(Z)V",
                BLOCK_LIFECYCLE, "onDoorGoalSetOpen",
                "(Lnet/minecraft/world/entity/Mob;Lnet/minecraft/core/BlockPos;ZZ)Z",
                Arg.field(CLS_DOOR_INTERACT_GOAL, "mob", "Lnet/minecraft/world/entity/Mob;"),
                Arg.field(CLS_DOOR_INTERACT_GOAL, "doorPos", "Lnet/minecraft/core/BlockPos;"),
                Arg.field(CLS_DOOR_INTERACT_GOAL, "hasDoor", "Z"),
                Arg.iload(1))
        )),
        Map.entry(CLS_INTERACT_WITH_DOOR, List.of(
            Hook.beforeInvoke(
                "lambda$create$2",
                "(Lnet/minecraft/world/entity/ai/behavior/declarative/BehaviorBuilder$Instance;"
                    + "Lnet/minecraft/world/entity/ai/behavior/declarative/MemoryAccessor;"
                    + "Lnet/minecraft/world/entity/ai/behavior/declarative/MemoryAccessor;"
                    + "Lorg/apache/commons/lang3/mutable/MutableObject;"
                    + "Lorg/apache/commons/lang3/mutable/MutableInt;"
                    + "Lnet/minecraft/world/entity/ai/behavior/declarative/MemoryAccessor;"
                    + "Lnet/minecraft/server/level/ServerLevel;"
                    + "Lnet/minecraft/world/entity/LivingEntity;J)Z",
                InvokeMatch.first("java/util/Optional", "ifPresent", "(Ljava/util/function/Consumer;)V"),
                BLOCK_LIFECYCLE, "onInteractWithDoorOpen",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;"
                    + "Lnet/minecraft/world/level/pathfinder/Node;Lnet/minecraft/world/level/pathfinder/Node;)V",
                Arg.aload(6), Arg.aload(7), Arg.aload(12), Arg.aload(13)),
            Hook.head(
                "closeDoorsThatIHaveOpenedOrPassedThrough",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;"
                    + "Lnet/minecraft/world/level/pathfinder/Node;Lnet/minecraft/world/level/pathfinder/Node;"
                    + "Ljava/util/Set;Ljava/util/Optional;)V",
                BLOCK_LIFECYCLE, "onInteractWithDoorClose",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;"
                    + "Lnet/minecraft/world/level/pathfinder/Node;Lnet/minecraft/world/level/pathfinder/Node;"
                    + "Ljava/util/Set;Ljava/util/Optional;)V",
                Arg.aload(0), Arg.aload(1), Arg.aload(2), Arg.aload(3), Arg.aload(4), Arg.aload(5))
        )),
        // BEV_OPEN_CHANGED (#1089): non-click OPEN transitions on doors, trapdoors, and fence gates
        // (including WeatheringCopper* and MarrowBlockBases subclasses).
        Map.entry(CLS_DOOR_BLOCK, List.of(
            Hook.afterInvoke(
                "setOpen",
                "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Z)V",
                InvokeMatch.first(
                    "net/minecraft/world/level/Level",
                    "gameEvent",
                    "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/Holder;Lnet/minecraft/core/BlockPos;)V"),
                BLOCK_LIFECYCLE, "onDoorSetOpen",
                "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;)V",
                Arg.aload(1), Arg.aload(2), Arg.aload(3), Arg.aload(4)),
            Hook.redirectInvoke(
                "onExplosionHit",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/Explosion;Ljava/util/function/BiConsumer;)V",
                InvokeMatch.first(
                    CLS_DOOR_BLOCK,
                    "setOpen",
                    "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Z)V"),
                BLOCK_LIFECYCLE, "onDoorExplosionSetOpen",
                "(Lnet/minecraft/world/level/block/DoorBlock;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;ZLnet/minecraft/world/level/Explosion;)V",
                Arg.aload(4)),
            Hook.redirectInvoke(
                "neighborChanged",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/level/redstone/Orientation;Z)V",
                InvokeMatch.first(
                    "net/minecraft/world/level/Level",
                    "setBlock",
                    "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z"),
                BLOCK_LIFECYCLE, "onRedstoneOpenSetBlock",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z")
        )),
        Map.entry(CLS_TRAP_DOOR_BLOCK, List.of(
            Hook.redirectInvoke(
                "neighborChanged",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/level/redstone/Orientation;Z)V",
                InvokeMatch.first(
                    "net/minecraft/world/level/Level",
                    "setBlock",
                    "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z"),
                BLOCK_LIFECYCLE, "onRedstoneOpenSetBlock",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z"),
            Hook.afterInvoke(
                "onExplosionHit",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/Explosion;Ljava/util/function/BiConsumer;)V",
                InvokeMatch.first(
                    CLS_TRAP_DOOR_BLOCK,
                    "toggle",
                    "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/player/Player;)V"),
                BLOCK_LIFECYCLE, "onExplosionOpenChanged",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/Explosion;)V",
                Arg.aload(1), Arg.aload(2), Arg.aload(3), Arg.aload(4))
        )),
        Map.entry(CLS_FENCE_GATE_BLOCK, List.of(
            Hook.redirectInvoke(
                "neighborChanged",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/level/redstone/Orientation;Z)V",
                InvokeMatch.first(
                    "net/minecraft/world/level/Level",
                    "setBlock",
                    "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z"),
                BLOCK_LIFECYCLE, "onRedstoneOpenSetBlock",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z"),
            Hook.afterInvoke(
                "onExplosionHit",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/Explosion;Ljava/util/function/BiConsumer;)V",
                InvokeMatch.first(
                    "net/minecraft/server/level/ServerLevel",
                    "gameEvent",
                    "(Lnet/minecraft/core/Holder;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/gameevent/GameEvent$Context;)V"),
                BLOCK_LIFECYCLE, "onExplosionOpenChanged",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/Explosion;)V",
                Arg.aload(1), Arg.aload(2), Arg.aload(3), Arg.aload(4))
        )),
        Map.entry(CLS_CREAKING, List.of(
            Hook.redirectInvoke(
                "tick",
                "()V",
                InvokeMatch.first(CLS_CREAKING, "setHealth", "(F)V"),
                CREAKING_HEART, "onTickSetHealth",
                "(Lnet/minecraft/world/entity/monster/creaking/Creaking;F)V"),
            Hook.afterInvoke(
                "hurtServer",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Z",
                InvokeMatch.first(CLS_CREAKING, "gameEvent", "(Lnet/minecraft/core/Holder;)V"),
                CREAKING_HEART, "onHurtServer",
                "(Lnet/minecraft/world/entity/monster/creaking/Creaking;"
                    + "Lnet/minecraft/server/level/ServerLevel;"
                    + "Lnet/minecraft/world/damagesource/DamageSource;"
                    + "Lnet/minecraft/core/BlockPos;"
                    + "Lnet/minecraft/world/entity/player/Player;)V",
                Arg.aload(0), Arg.aload(1), Arg.aload(2), Arg.aload(4), Arg.aload(5))
        )),
        Map.entry(CLS_BLOCK_STATE_BASE, List.of(
            Hook.tailFilterReturn(
                "getSignal",
                "(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)I",
                VIRTUAL_REDSTONE, "filterGetSignal",
                "(ILnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)I",
                Arg.aload(1), Arg.aload(2), Arg.aload(3)),
            Hook.tailFilterReturn(
                "getDirectSignal",
                "(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)I",
                VIRTUAL_REDSTONE, "filterGetDirectSignal",
                "(ILnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)I",
                Arg.aload(1), Arg.aload(2), Arg.aload(3)),
            Hook.tailFilterReturn(
                "getDestroyProgress",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)F",
                ENTITY_CONTROL, "filterDestroyProgress",
                "(FLnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)F",
                Arg.aload(1), Arg.aload(2), Arg.aload(3)),
            Hook.headOverrideRef(
                "getCloneItemStack",
                "(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;Z)Lnet/minecraft/world/item/ItemStack;",
                CRAFT_BLOCK_OPS, "overrideBaseCloneItemStack",
                "(Lnet/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase;Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/item/ItemStack;",
                Arg.THIS, Arg.aload(1), Arg.aload(2)),
            // Per-entity selective collision policies bound to non-air vanilla block types.
            Hook.headOverrideRef(
                "getCollisionShape",
                "(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/shapes/CollisionContext;)Lnet/minecraft/world/phys/shapes/VoxelShape;",
                COLLISION_POLICY, "overrideVanillaCollisionShape",
                "(Lnet/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/shapes/CollisionContext;)Lnet/minecraft/world/phys/shapes/VoxelShape;",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.aload(3)),
            // Mirror PASS verdicts on ClipContext.Block.VISUAL (e.g. Camera.getMaxZoom for riders).
            Hook.headOverrideRef(
                "getVisualShape",
                "(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/shapes/CollisionContext;)Lnet/minecraft/world/phys/shapes/VoxelShape;",
                COLLISION_POLICY, "overrideVanillaVisualShape",
                "(Lnet/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/shapes/CollisionContext;)Lnet/minecraft/world/phys/shapes/VoxelShape;",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.aload(3)),
            // Per-block-type inside-block slowdown and fall-distance scaling (single volatile boolean fast path).
            Hook.tail(
                "entityInside",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/InsideBlockEffectApplier;Z)V",
                COLLISION_POLICY, "onEntityInside",
                "(Lnet/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;)V",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.aload(3))
        )),
        Map.entry(CLS_VEGETATION_BLOCK, List.of(
            Hook.tailFilterReturn(
                "mayPlaceOn",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)Z",
                BLOCK_LIFECYCLE, "filterVegetationMayPlaceOn",
                "(ZLnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)Z",
                Arg.aload(1), Arg.aload(2), Arg.aload(3)),
            // #2018: additive MEXT/MPLS plant-support rules in real Levels (skipped in WorldGenRegion).
            Hook.tailFilterReturn(
                "canSurvive",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;)Z",
                PLANT_SUPPORT, "filterVegetationCanSurvive",
                "(ZLnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;)Z",
                Arg.aload(1), Arg.aload(2), Arg.aload(3))
        )),
        // Self- and forward-referencing MITX craft_remainder (zero reflection).
        Map.entry(CLS_ITEM, List.of(
            // MEXT/MBTC v1: declarative axe/shovel/hoe block transformations via 26.4.1 BlockTransformer.
            Hook.redirectInvoke(
                "useOn",
                "(Lnet/minecraft/world/item/context/UseOnContext;)Lnet/minecraft/world/InteractionResult;",
                InvokeMatch.first(
                    "net/minecraft/core/component/BlockTransformer",
                    "transformBlock",
                    "(Lnet/minecraft/world/item/context/UseOnContext;)Lnet/minecraft/world/InteractionResult;"),
                TOOL_CHANGES, "transformBlock",
                "(Lnet/minecraft/core/component/BlockTransformer;"
                    + "Lnet/minecraft/world/item/context/UseOnContext;"
                    + "Lnet/minecraft/core/Holder;)Lnet/minecraft/world/InteractionResult;",
                Arg.aload(3)),
            Hook.tailFilterReturn(
                "getCraftingRemainder",
                "()Lnet/minecraft/world/item/ItemStackTemplate;",
                ITEM_PROPS, "filterCraftingRemainder",
                "(Lnet/minecraft/world/item/ItemStackTemplate;Lnet/minecraft/world/item/Item;)Lnet/minecraft/world/item/ItemStackTemplate;",
                Arg.THIS)
        )),
        // Component-preserving, wearing, and dynamic crafting remainders (MITX / MIT2).
        Map.entry(CLS_CRAFTING_RECIPE, List.of(
            Hook.tailFilterReturn(
                "defaultCraftingReminder",
                "(Lnet/minecraft/world/item/crafting/CraftingInput;)Lnet/minecraft/core/NonNullList;",
                ITEM_PROPS, "filterDefaultCraftingRemainder",
                "(Lnet/minecraft/core/NonNullList;Lnet/minecraft/world/item/crafting/CraftingInput;)Lnet/minecraft/core/NonNullList;",
                Arg.aload(0))
        )),
        // Position-aware CrafterBlock recipe lookup when marrow:crafting_shaped_exact recipes are loaded.
        Map.entry(CLS_CRAFTER_BLOCK, List.of(
            Hook.redirectInvoke(
                "getPotentialResults",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/item/crafting/CraftingInput;)Ljava/util/Optional;",
                InvokeMatch.first(
                    "net/minecraft/world/item/crafting/RecipeCache",
                    "get",
                    "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/item/crafting/CraftingInput;)Ljava/util/Optional;"),
                EXACT_SHAPED_RECIPE, "getCrafterRecipe",
                "(Lnet/minecraft/world/item/crafting/RecipeCache;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/item/crafting/CraftingInput;)Ljava/util/Optional;")
        )),
        // Track the crafting ServerPlayer across ResultSlot.onTake for CRAFT_KIND_REMAINDER.
        Map.entry(CLS_RESULT_SLOT, List.of(
            Hook.head(
                "onTake",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;)V",
                ITEM_PROPS, "onEnterResultSlotTake",
                "(Lnet/minecraft/world/entity/player/Player;)V",
                Arg.aload(1)),
            Hook.exit(
                "onTake",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;)V",
                ITEM_PROPS, "onExitResultSlotTake",
                "()V")
        )),
        // WorldWrite.set_map_off_map_marker: keep the directional PLAYER marker on the map edge.
        Map.entry(CLS_MAP_ITEM_SAVED_DATA, List.of(
            Hook.redirectInvoke(
                "playerDecorationTypeAndRotation",
                "(Lnet/minecraft/core/Holder;Lnet/minecraft/world/level/LevelAccessor;DFF)Lcom/mojang/datafixers/util/Pair;",
                InvokeMatch.first(CLS_MAP_ITEM_SAVED_DATA, "isInsideMap", "(FF)Z"),
                SERVER_POLICY, "mapPlayerIsInside",
                "(FFLnet/minecraft/world/level/LevelAccessor;)Z",
                Arg.aload(2))
        )),
        // WorldWrite.set_map_scan: let maps render terrain in ceiling dimensions from a chosen Y.
        Map.entry(CLS_MAP_ITEM, List.of(
            Hook.redirectInvoke(
                "inventoryTick",
                "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/EquipmentSlot;)V",
                InvokeMatch.first(CLS_MAP_ITEM, "update",
                    "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/level/saveddata/maps/MapItemSavedData;)V"),
                SERVER_POLICY, "mapInventoryTickUpdate",
                "(Lnet/minecraft/world/item/MapItem;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/level/saveddata/maps/MapItemSavedData;Lnet/minecraft/world/item/ItemStack;)V",
                Arg.aload(1)),
            Hook.redirectInvoke(
                "update",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/level/saveddata/maps/MapItemSavedData;)V",
                InvokeMatch.all("net/minecraft/world/level/dimension/DimensionType", "hasCeiling", "()Z"),
                SERVER_POLICY, "mapHasCeiling",
                "(Lnet/minecraft/world/level/dimension/DimensionType;Lnet/minecraft/world/level/Level;)Z",
                Arg.aload(1)),
            Hook.redirectInvoke(
                "update",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/level/saveddata/maps/MapItemSavedData;)V",
                InvokeMatch.first(
                    "net/minecraft/world/level/chunk/LevelChunk",
                    "getHeight",
                    "(Lnet/minecraft/world/level/levelgen/Heightmap$Types;II)I"),
                SERVER_POLICY, "mapScanHeight",
                "(Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/world/level/levelgen/Heightmap$Types;IILnet/minecraft/world/level/Level;)I",
                Arg.aload(1))
        )),
        // MIT2 v2 crossbow draw_speed_mult / draw_ticks scaling.
        Map.entry(CLS_CROSSBOW_ITEM, List.of(
            Hook.tailFilterReturn(
                "getChargeDuration",
                "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/LivingEntity;)I",
                RANGED_ITEMS, "filterCrossbowChargeDuration",
                "(ILnet/minecraft/world/item/ItemStack;)I",
                Arg.aload(0))
        )),
        // ITEM_BASE_FISHING_ROD and ITEM_BASE_SHEARS vanilla identity-check redirects.
        Map.entry(CLS_FISHING_HOOK, List.of(
            Hook.redirectInvoke(
                "shouldStopFishing",
                "(Lnet/minecraft/world/entity/player/Player;)Z",
                InvokeMatch.all(CLS_ITEM_STACK, "is", "(Ljava/lang/Object;)Z"),
                RANGED_ITEMS, "isFishingRodOrItem",
                "(Lnet/minecraft/world/item/ItemStack;Ljava/lang/Object;)Z")
        )),
        Map.entry(CLS_SHEEP, List.of(
            Hook.redirectInvoke(
                "mobInteract",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;",
                InvokeMatch.all(CLS_ITEM_STACK, "is", "(Ljava/lang/Object;)Z"),
                RANGED_ITEMS, "isShearsOrItem",
                "(Lnet/minecraft/world/item/ItemStack;Ljava/lang/Object;)Z")
        )),
        Map.entry(CLS_MUSHROOM_COW, List.of(
            Hook.redirectInvoke(
                "mobInteract",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;",
                InvokeMatch.all(CLS_ITEM_STACK, "is", "(Ljava/lang/Object;)Z"),
                RANGED_ITEMS, "isShearsOrItem",
                "(Lnet/minecraft/world/item/ItemStack;Ljava/lang/Object;)Z")
        )),
        Map.entry(CLS_SNOW_GOLEM, List.of(
            Hook.redirectInvoke(
                "mobInteract",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;",
                InvokeMatch.all(CLS_ITEM_STACK, "is", "(Ljava/lang/Object;)Z"),
                RANGED_ITEMS, "isShearsOrItem",
                "(Lnet/minecraft/world/item/ItemStack;Ljava/lang/Object;)Z"),
            Hook.redirectInvoke(
                "aiStep",
                "()V",
                InvokeMatch.first(
                    "net/minecraft/world/level/block/state/BlockState",
                    "canSurvive",
                    "(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;)Z"),
                SERVER_POLICY, "onSnowGolemCanPlaceSnow",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/animal/golem/SnowGolem;)Z",
                Arg.THIS)
        )),
        Map.entry(CLS_BOGGED, List.of(
            Hook.redirectInvoke(
                "mobInteract",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;",
                InvokeMatch.all(CLS_ITEM_STACK, "is", "(Ljava/lang/Object;)Z"),
                RANGED_ITEMS, "isShearsOrItem",
                "(Lnet/minecraft/world/item/ItemStack;Ljava/lang/Object;)Z")
        )),
        Map.entry(CLS_PUMPKIN_BLOCK, List.of(
            Hook.redirectInvoke(
                "useItemOn",
                "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;",
                InvokeMatch.all(CLS_ITEM_STACK, "is", "(Ljava/lang/Object;)Z"),
                RANGED_ITEMS, "isShearsOrItem",
                "(Lnet/minecraft/world/item/ItemStack;Ljava/lang/Object;)Z")
        )),
        Map.entry(CLS_BEEHIVE_BLOCK, List.of(
            Hook.redirectInvoke(
                "useItemOn",
                "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;",
                InvokeMatch.all(CLS_ITEM_STACK, "is", "(Ljava/lang/Object;)Z"),
                RANGED_ITEMS, "isShearsOrItem",
                "(Lnet/minecraft/world/item/ItemStack;Ljava/lang/Object;)Z")
        )),
        Map.entry(CLS_TRIP_WIRE_BLOCK, List.of(
            Hook.redirectInvoke(
                "playerWillDestroy",
                "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/entity/player/Player;)Lnet/minecraft/world/level/block/state/BlockState;",
                InvokeMatch.all(CLS_ITEM_STACK, "is", "(Ljava/lang/Object;)Z"),
                RANGED_ITEMS, "isShearsOrItem",
                "(Lnet/minecraft/world/item/ItemStack;Ljava/lang/Object;)Z")
        )),
        Map.entry(CLS_MATCH_TOOL, List.of(
            Hook.redirectInvoke(
                "test",
                "(Lnet/minecraft/world/level/storage/loot/LootContext;)Z",
                InvokeMatch.first(
                    "net/minecraft/advancements/predicates/ItemPredicate",
                    "test",
                    "(Lnet/minecraft/world/item/ItemInstance;)Z"),
                RANGED_ITEMS, "testMatchToolPredicate",
                "(Lnet/minecraft/advancements/predicates/ItemPredicate;Lnet/minecraft/world/item/ItemInstance;)Z")
        )),
        // .ExplosionDetonate: filter affected blocks and entities before hurtEntities / interactWithBlocks.
        Map.entry(CLS_SERVER_EXPLOSION, List.of(
            Hook.beforeInvoke(
                "explode", "()I",
                InvokeMatch.first(CLS_SERVER_EXPLOSION, "hurtEntities", "()V"),
                EXPLOSION_ANIMAL_OPS, "onBeforeHurtEntities",
                "(Lnet/minecraft/world/level/ServerExplosion;Ljava/util/List;Z)V",
                Arg.THIS, Arg.aload(1), Arg.field(CLS_SERVER_EXPLOSION, "fire", "Z")),
            Hook.redirectInvoke(
                "hurtEntities", "()V",
                InvokeMatch.first(
                    "net/minecraft/server/level/ServerLevel",
                    "getEntities",
                    "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;)Ljava/util/List;"),
                EXPLOSION_ANIMAL_OPS, "filterHurtEntities",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;)Ljava/util/List;"),
            Hook.exit(
                "explode", "()I",
                EXPLOSION_ANIMAL_OPS, "onExplodeExit",
                "(Lnet/minecraft/world/level/ServerExplosion;)V",
                Arg.THIS)
        )),
        // .AnimalBreed: inspect/edit/cancel a newly bred AgeableMob before finalizeSpawnChildFromBreeding & addFreshEntityWithPassengers.
        Map.entry(CLS_ANIMAL, List.of(
            Hook.redirectInvoke(
                "spawnChildFromBreeding",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/animal/Animal;)V",
                InvokeMatch.first(
                    CLS_ANIMAL,
                    "finalizeSpawnChildFromBreeding",
                    "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/animal/Animal;Lnet/minecraft/world/entity/AgeableMob;)V"),
                EXPLOSION_ANIMAL_OPS, "onFinalizeSpawnChildFromBreeding",
                "(Lnet/minecraft/world/entity/animal/Animal;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/animal/Animal;Lnet/minecraft/world/entity/AgeableMob;)V"),
            Hook.redirectInvoke(
                "spawnChildFromBreeding",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/animal/Animal;)V",
                InvokeMatch.first(
                    "net/minecraft/server/level/ServerLevel",
                    "addFreshEntityWithPassengers",
                    "(Lnet/minecraft/world/entity/Entity;)V"),
                EXPLOSION_ANIMAL_OPS, "onAddBredChild",
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;)V")
        )),
        // MEXT/MPOI zero-reflection PoiTypes.TYPE_BY_STATE lookup.
        Map.entry(CLS_POI_TYPES, List.of(
            Hook.tailFilterReturn(
                "forState",
                "(Lnet/minecraft/world/level/block/state/BlockState;)Ljava/util/Optional;",
                VILLAGER_POI, "filterPoiForState",
                "(Ljava/util/Optional;Lnet/minecraft/world/level/block/state/BlockState;)Ljava/util/Optional;",
                Arg.aload(0)),
            Hook.tailFilterReturn(
                "hasPoi",
                "(Lnet/minecraft/world/level/block/state/BlockState;)Z",
                VILLAGER_POI, "filterHasPoi",
                "(ZLnet/minecraft/world/level/block/state/BlockState;)Z",
                Arg.aload(0))
        )),
        // MEXT/MVPR v2 zero-reflection Hero of the Village gift loot table lookup.
        Map.entry(CLS_GIVE_GIFT_TO_HERO, List.of(
            Hook.tailFilterReturn(
                "getLootTableToThrow",
                "(Lnet/minecraft/world/entity/npc/villager/Villager;)Lnet/minecraft/resources/ResourceKey;",
                VILLAGER_POI, "filterHeroGiftLootTable",
                "(Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/world/entity/npc/villager/Villager;)Lnet/minecraft/resources/ResourceKey;",
                Arg.aload(0))
        )),
        // Zero-reflection DataSlot tracking + posed-space workstation menu reach checks.
        Map.entry(CLS_ABSTRACT_CONTAINER_MENU, List.of(
            Hook.tail(
                "addDataSlot",
                "(Lnet/minecraft/world/inventory/DataSlot;)Lnet/minecraft/world/inventory/DataSlot;",
                ADAPTER, "onMenuAddDataSlot",
                "(Lnet/minecraft/world/inventory/AbstractContainerMenu;Lnet/minecraft/world/inventory/DataSlot;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.redirectInvoke(
                "lambda$stillValid$0",
                "(Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)Ljava/lang/Boolean;",
                InvokeMatch.first(
                    "net/minecraft/world/entity/player/Player",
                    "isWithinBlockInteractionRange",
                    "(Lnet/minecraft/core/BlockPos;D)Z"),
                POSED_SPACE_REGISTRY, "isWithinBlockInteractionRangeForLevel",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/core/BlockPos;DLnet/minecraft/world/level/Level;)Z",
                Arg.aload(2))
        )),
        // Posed-space BlockEntity container menu reach checks (furnaces, brewing stands, chests, crafters, lecterns).
        Map.entry(CLS_CONTAINER, List.of(
            Hook.redirectInvoke(
                "stillValidBlockEntity",
                "(Lnet/minecraft/world/level/block/entity/BlockEntity;Lnet/minecraft/world/entity/player/Player;F)Z",
                InvokeMatch.first(
                    "net/minecraft/world/entity/player/Player",
                    "isWithinBlockInteractionRange",
                    "(Lnet/minecraft/core/BlockPos;D)Z"),
                POSED_SPACE_REGISTRY, "isWithinBlockInteractionRangeForLevel",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/core/BlockPos;DLnet/minecraft/world/level/Level;)Z",
                Arg.aload(3))
        )),
        // Posed-space reach checks for AnvilMenu and SmithingMenu (ItemCombinerMenu).
        Map.entry(CLS_ITEM_COMBINER_MENU, List.of(
            Hook.redirectInvoke(
                "lambda$stillValid$0",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)Ljava/lang/Boolean;",
                InvokeMatch.first(
                    "net/minecraft/world/entity/player/Player",
                    "isWithinBlockInteractionRange",
                    "(Lnet/minecraft/core/BlockPos;D)Z"),
                POSED_SPACE_REGISTRY, "isWithinBlockInteractionRangeForLevel",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/core/BlockPos;DLnet/minecraft/world/level/Level;)Z",
                Arg.aload(2))
        )),
        // Posed-space reach checks for SignBlockEntity (server tick + client SignEditScreen.isValid).
        Map.entry(CLS_SIGN_BLOCK_ENTITY, List.of(
            Hook.tailFilterReturn(
                "playerIsTooFarAwayToEdit",
                "(Ljava/util/UUID;)Z",
                POSED_SPACE_REGISTRY, "filterSignPlayerTooFarAway",
                "(ZLnet/minecraft/world/level/block/entity/SignBlockEntity;Ljava/util/UUID;)Z",
                Arg.THIS, Arg.aload(1))
        ))
    );

    private static final Map<String, List<Hook>> CLIENT_HOOKS = Map.ofEntries(
        Map.entry(CLS_UTIL_WORKER, List.of(
            Hook.head("onStart", "()V", WORKER_PRIORITY, "lowerCurrentThread", "()V")
        )),
        Map.entry(CLS_CLIENT_MAIN, List.of(GAME_SHUTDOWN_HOOK)),
        Map.entry(CLS_OPTIONS, List.of(
            Hook.head("load", "()V",
                KEYBINDS, "onOptionsLoadHead", "(Lnet/minecraft/client/Options;)V",
                Arg.THIS),
            Hook.tail("load", "()V",
                KEYBINDS, "onOptionsLoadTail", "(Lnet/minecraft/client/Options;)V",
                Arg.THIS),
            // Seed newly seen default_enabled and missing always_enabled built-in mod resource packs
            // above marrow:virtual (and below user packs) before Options.loadSelectedResourcePacks runs.
            Hook.head("loadSelectedResourcePacks",
                "(Lnet/minecraft/server/packs/repository/PackRepository;)V",
                ADAPTER, "onBeforeLoadSelectedResourcePacks",
                "(Lnet/minecraft/client/Options;Lnet/minecraft/server/packs/repository/PackRepository;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.headVeto("setCameraType", "(Lnet/minecraft/client/CameraType;)V",
                DETACHED_CAM, "shouldVetoSetCameraType", "()Z")
        )),
        Map.entry(CLS_MULTI_PLAYER_GAME_MODE, List.of(
            Hook.headOverrideRef("useItem",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;",
                DETACHED_CAM, "overrideUseItemOn",
                "()Lnet/minecraft/world/InteractionResult;"),
            Hook.headOverrideRef("useItemOn",
                "(Lnet/minecraft/client/player/LocalPlayer;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;",
                DETACHED_CAM, "overrideUseItemOn",
                "()Lnet/minecraft/world/InteractionResult;"),
            Hook.headOverrideRef("interact",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/EntityHitResult;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;",
                DETACHED_CAM, "overrideInteractEntity",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/world/InteractionResult;",
                Arg.aload(1), Arg.aload(2)),
            // #1886: dispatch .ClientEntityInteract before ensureHasSentCarriedItem and ServerboundInteractPacket.
            Hook.headOverrideRef("interact",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/EntityHitResult;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;",
                ENTITY_INSPECT, "onClientGameModeInteract",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/EntityHitResult;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/level/GameType;)Lnet/minecraft/world/InteractionResult;",
                Arg.aload(1), Arg.aload(2), Arg.aload(3), Arg.aload(4),
                Arg.field(CLS_MULTI_PLAYER_GAME_MODE, "localPlayerMode", "Lnet/minecraft/world/level/GameType;")),
            Hook.headVeto("attack",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/Entity;)V",
                DETACHED_CAM, "shouldVetoAttackEntity",
                "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/Entity;)Z",
                Arg.aload(1), Arg.aload(2)),
            // Defer local Creative instant-break prediction for HOOK_BLOCK_ATTACK targets while still
            // sending START_DESTROY_BLOCK to the server (prevents flicker-break and break particles).
            Hook.headVeto(
                "destroyBlock",
                "(Lnet/minecraft/core/BlockPos;)Z",
                BLOCK_OPS_CLIENT, "shouldDeferClientDestroyBlock",
                "(Lnet/minecraft/client/Minecraft;Lnet/minecraft/core/BlockPos;)Z",
                Arg.field(CLS_MULTI_PLAYER_GAME_MODE, "minecraft", "Lnet/minecraft/client/Minecraft;"),
                Arg.aload(1)),
            // Mirror active client mining progress (WorldRead.break_progress) without reflection.
            Hook.tail(
                "tick", "()V",
                BLOCK_OPS_CLIENT, "onClientDestroyProgress",
                "(ZLnet/minecraft/core/BlockPos;F)V",
                Arg.field(CLS_MULTI_PLAYER_GAME_MODE, "isDestroying", "Z"),
                Arg.field(CLS_MULTI_PLAYER_GAME_MODE, "destroyBlockPos", "Lnet/minecraft/core/BlockPos;"),
                Arg.field(CLS_MULTI_PLAYER_GAME_MODE, "destroyProgress", "F")),
            // Capture pre-break BlockState at startDestroyBlock HEAD for WorldRead.client_block_events.
            Hook.head(
                "startDestroyBlock", "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)Z",
                CLIENT_PARTICLES, "onStartDestroyBlock",
                "(Lnet/minecraft/client/Minecraft;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)V",
                Arg.field(CLS_MULTI_PLAYER_GAME_MODE, "minecraft", "Lnet/minecraft/client/Minecraft;"),
                Arg.aload(1), Arg.aload(2)),
            Hook.tail(
                "startDestroyBlock", "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)Z",
                BLOCK_OPS_CLIENT, "onClientDestroyProgress",
                "(ZLnet/minecraft/core/BlockPos;F)V",
                Arg.field(CLS_MULTI_PLAYER_GAME_MODE, "isDestroying", "Z"),
                Arg.field(CLS_MULTI_PLAYER_GAME_MODE, "destroyBlockPos", "Lnet/minecraft/core/BlockPos;"),
                Arg.field(CLS_MULTI_PLAYER_GAME_MODE, "destroyProgress", "F")),
            Hook.tail(
                "continueDestroyBlock", "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)Z",
                BLOCK_OPS_CLIENT, "onClientDestroyProgress",
                "(ZLnet/minecraft/core/BlockPos;F)V",
                Arg.field(CLS_MULTI_PLAYER_GAME_MODE, "isDestroying", "Z"),
                Arg.field(CLS_MULTI_PLAYER_GAME_MODE, "destroyBlockPos", "Lnet/minecraft/core/BlockPos;"),
                Arg.field(CLS_MULTI_PLAYER_GAME_MODE, "destroyProgress", "F")),
            Hook.tail(
                "stopDestroyBlock", "()V",
                BLOCK_OPS_CLIENT, "onClientDestroyProgress",
                "(ZLnet/minecraft/core/BlockPos;F)V",
                Arg.field(CLS_MULTI_PLAYER_GAME_MODE, "isDestroying", "Z"),
                Arg.field(CLS_MULTI_PLAYER_GAME_MODE, "destroyBlockPos", "Lnet/minecraft/core/BlockPos;"),
                Arg.field(CLS_MULTI_PLAYER_GAME_MODE, "destroyProgress", "F")),
            // Keep mining progress when components update on the same MITX_FLAG_NO_BREAK_RESET item.
            Hook.redirectInvoke(
                "sameDestroyTarget",
                "(Lnet/minecraft/core/BlockPos;)Z",
                InvokeMatch.first(
                    CLS_ITEM_STACK,
                    "isSameItemSameComponents",
                    "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)Z"),
                WORLD_OPS, "isSameItemForDestroy",
                "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)Z")
        )),
        Map.entry(CLS_MINECRAFT, List.of(
            Hook.tail("<init>", "(Lnet/minecraft/client/main/GameConfig;)V",
                ADAPTER, "onClientInit", "(Lnet/minecraft/client/Minecraft;)V", Arg.THIS),
            Hook.tail("tick", "()V",
                ADAPTER, "onClientTick", "(Lnet/minecraft/client/Minecraft;)V", Arg.THIS),
            Hook.tail("updateLevelInEngines", "(Lnet/minecraft/client/multiplayer/ClientLevel;Z)V",
                ADAPTER, "onClientLevelChanged",
                "(Lnet/minecraft/client/Minecraft;Lnet/minecraft/client/multiplayer/ClientLevel;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.tail("disconnect", "(Lnet/minecraft/client/gui/screens/Screen;ZZ)V",
                ADAPTER, "onClientDisconnect", "(Lnet/minecraft/client/Minecraft;)V", Arg.THIS),
            Hook.tail("onResourceLoadFinished", "(Lnet/minecraft/client/GameLoadCookie;)V",
                BLOCK_APPEARANCE, "onResourceLoadFinished", "(Lnet/minecraft/client/Minecraft;)V", Arg.THIS),
            // #2271: run on_frame_begin before GameRenderer.update (Camera.update) and extract so
            // Gpu.set_detached_camera takes effect on the same frame as posed block scenes and
            // camera_matrices, while skipping grabPanoramixScreenshot (which calls update without render).
            Hook.beforeInvoke("renderFrame", "(Z)V",
                InvokeMatch.first(CLS_GAME_RENDERER, "update", "(Lnet/minecraft/client/DeltaTracker;)V"),
                ADAPTER, "onFrameBegin", "()V"),
            Hook.head("tick", "()V",
                DETACHED_CAM, "onClientTickHead", "(Lnet/minecraft/client/Minecraft;)V", Arg.THIS),
            Hook.headVeto("shouldEntityAppearGlowing", "(Lnet/minecraft/world/entity/Entity;)Z",
                DETACHED_CAM, "shouldForceEntityGlowing",
                "(Lnet/minecraft/client/Minecraft;Lnet/minecraft/world/entity/Entity;)Z",
                false, true, Arg.THIS, Arg.aload(1)),
            Hook.headVeto("startAttack", "()Z",
                DETACHED_CAM, "shouldBlockAttack", "()Z"),
            Hook.headVeto("continueAttack", "(Z)V",
                DETACHED_CAM, "shouldBlockAttack", "()Z"),
            // Delay the automatic release of an owned block until this tick's client callbacks have run.
            Hook.redirectInvoke("continueAttack", "(Z)V",
                InvokeMatch.first(CLS_MULTI_PLAYER_GAME_MODE, "stopDestroyBlock", "()V"),
                CLIENT_DIG, "onAttackRelease", "(Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;)V"),
            Hook.headVeto("pickBlockOrEntity", "()V",
                DETACHED_CAM, "shouldBlockInteract", "()Z"),
            Hook.redirectInvoke("pick", "(F)V",
                InvokeMatch.first(CLS_LOCAL_PLAYER, "raycastHitResult",
                    "(FLnet/minecraft/world/entity/Entity;)Lnet/minecraft/world/phys/HitResult;"),
                DETACHED_CAM, "onPickRaycast",
                "(Lnet/minecraft/client/player/LocalPlayer;FLnet/minecraft/world/entity/Entity;)Lnet/minecraft/world/phys/HitResult;"),
            Hook.head("close", "()V",
                ADAPTER, "onClientClose", "(Lnet/minecraft/client/Minecraft;)V", Arg.THIS)
        )),
        Map.entry(CLS_LEAVES_BLOCK, List.of(
            // Record integrated-server leaf decay (with pre-removal BlockState) for WorldRead.client_block_events.
            Hook.beforeInvoke(
                "randomTick",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V",
                InvokeMatch.first(
                    "net/minecraft/server/level/ServerLevel",
                    "removeBlock",
                    "(Lnet/minecraft/core/BlockPos;Z)Z"),
                CLIENT_PARTICLES, "onLeafDecay",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)V",
                Arg.aload(1), Arg.aload(2), Arg.aload(3))
        )),
        Map.entry(CLS_WEATHER_EFFECT_RENDERER, List.of(
            // Per-mod-slot vanilla rain/snow column suppression (Gpu.set_weather_suppress).
            Hook.headVeto(
                "extractRenderState",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;FLnet/minecraft/world/phys/Vec3;Lnet/minecraft/client/renderer/state/level/WeatherRenderState;)V",
                WEATHER_CTRL, "onWeatherExtractHead",
                "(Lnet/minecraft/client/renderer/state/level/WeatherRenderState;)Z",
                Arg.aload(4)),
            Hook.tail(
                "extractRenderState",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;FLnet/minecraft/world/phys/Vec3;Lnet/minecraft/client/renderer/state/level/WeatherRenderState;)V",
                WEATHER_CTRL, "onWeatherExtractTail",
                "(Lnet/minecraft/client/renderer/state/level/WeatherRenderState;)V",
                Arg.aload(4)),
            // Per-mod-slot additive vanilla rain/snow column lean (Gpu.set_weather_lean).
            Hook.head(
                "prepare",
                "(Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/client/renderer/state/level/WeatherRenderState;)V",
                WEATHER_CTRL, "onWeatherPrepareHead",
                "(Lnet/minecraft/client/renderer/state/level/WeatherRenderState;)V",
                Arg.aload(2)),
            Hook.head(
                "uploadVertexBuffer",
                "(Ljava/nio/ByteBuffer;)V",
                WEATHER_CTRL, "onWeatherUploadHead",
                "(Ljava/nio/ByteBuffer;)V",
                Arg.aload(1)),
            // Per-mod-slot render-only rain/snow level override (Gpu.set_sky_override).
            Hook.redirectInvoke(
                "extractRenderState",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;FLnet/minecraft/world/phys/Vec3;Lnet/minecraft/client/renderer/state/level/WeatherRenderState;)V",
                InvokeMatch.all(CLS_CLIENT_LEVEL, "getRainLevel", "(F)F"),
                WEATHER_CTRL, "onRenderRainLevel",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;F)F")
        )),
        Map.entry(CLS_SKY_RENDERER, List.of(
            // Per-mod-slot render-only rain brightness override (Gpu.set_sky_override).
            Hook.redirectInvoke(
                "extractRenderState",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;FLnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/state/level/SkyRenderState;)V",
                InvokeMatch.all(CLS_CLIENT_LEVEL, "getRainLevel", "(F)F"),
                WEATHER_CTRL, "onRenderRainLevel",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;F)F"),
            // Per-mod-slot void-darkness suppression (Gpu.set_void_darkness_suppress).
            Hook.redirectInvoke(
                "isBelowMinY",
                "(FLnet/minecraft/client/multiplayer/ClientLevel;)Z",
                InvokeMatch.first(CLS_CLIENT_LEVEL, "getMinY", "()I"),
                WEATHER_CTRL, "filterSkyMinY",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;)I")
        )),
        Map.entry(CLS_ATMOSPHERIC_FOG_ENV, List.of(
            // Per-mod-slot render-only weather fog darkening & rain fog distance (Gpu.set_sky_override).
            Hook.redirectInvoke(
                "getBaseColor",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/client/Camera;IF)Lorg/joml/Vector3fc;",
                InvokeMatch.all(CLS_CLIENT_LEVEL, "getRainLevel", "(F)F"),
                WEATHER_CTRL, "onRenderRainLevel",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;F)F"),
            Hook.redirectInvoke(
                "getBaseColor",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/client/Camera;IF)Lorg/joml/Vector3fc;",
                InvokeMatch.all(CLS_CLIENT_LEVEL, "getThunderLevel", "(F)F"),
                WEATHER_CTRL, "onRenderThunderLevel",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;F)F"),
            Hook.redirectInvoke(
                "updateRainFogState",
                "(Lnet/minecraft/client/Camera;Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/client/DeltaTracker;)V",
                InvokeMatch.all(CLS_CLIENT_LEVEL, "getRainLevel", "(F)F"),
                WEATHER_CTRL, "onRenderRainLevel",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;F)F")
        )),
        Map.entry(CLS_TIME_ITEM_PROPERTY, List.of(
            // Per-mod-slot render-only daytime override for minecraft:time (Gpu.set_sky_override).
            Hook.redirectInvoke(
                "calculate",
                "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/client/multiplayer/ClientLevel;ILnet/minecraft/world/entity/ItemOwner;)F",
                InvokeMatch.all(
                    "net/minecraft/client/renderer/item/properties/numeric/Time$TimeSource",
                    "get",
                    "(Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/ItemOwner;Lnet/minecraft/util/RandomSource;)F"),
                WEATHER_CTRL, "onTimePropertySourceGet",
                "(Lnet/minecraft/client/renderer/item/properties/numeric/Time$TimeSource;Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/ItemOwner;Lnet/minecraft/util/RandomSource;)F")
        )),
        Map.entry(CLS_PARTICLE_ENGINE, List.of(
            // Per-mod-slot SingleQuadParticle tint rules & wind-coupled spawn tracking.
            Hook.tailFilterReturn(
                "createParticle",
                "(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)Lnet/minecraft/client/particle/Particle;",
                WEATHER_CTRL, "onParticleCreated",
                "(Lnet/minecraft/client/particle/Particle;Lnet/minecraft/core/particles/ParticleOptions;DDD)Lnet/minecraft/client/particle/Particle;",
                Arg.aload(1), Arg.dload(2), Arg.dload(4), Arg.dload(6))
        )),
        Map.entry(CLS_CLIENT_LEVEL, List.of(
            // Per-mod-slot vanilla weather splash/smoke particle and rain-sound suppression.
            Hook.headVeto("tickWeatherEffects", "()V", WEATHER_CTRL, "onTickWeatherEffectsHead", "()Z"),
            Hook.redirectInvoke(
                "tickWeatherEffects", "()V",
                InvokeMatch.all(CLS_CLIENT_LEVEL, "getRainLevel", "(F)F"),
                WEATHER_CTRL, "onRenderRainLevel",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;F)F"),
            Hook.redirectInvoke(
                "tickWeatherEffects", "()V",
                InvokeMatch.all(CLS_CLIENT_LEVEL, "addParticle",
                    "(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V"),
                WEATHER_CTRL, "onWeatherAddParticle",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V"),
            Hook.redirectInvoke(
                "tickWeatherEffects", "()V",
                InvokeMatch.all(CLS_CLIENT_LEVEL, "playLocalSound",
                    "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/sounds/SoundEvent;Lnet/minecraft/sounds/SoundSource;FFZ)V"),
                WEATHER_CTRL, "onWeatherPlayLocalSound",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/sounds/SoundEvent;Lnet/minecraft/sounds/SoundSource;FFZ)V"),
            // Zero-tax client-local breaking-overlay retargeting (single volatile boolean when unused).
            Hook.headVeto(
                "destroyBlockProgress",
                "(ILnet/minecraft/core/BlockPos;I)V",
                CLIENT_PARTICLES, "onDestroyBlockProgress",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;ILnet/minecraft/core/BlockPos;I)Z",
                Arg.THIS, Arg.iload(1), Arg.aload(2), Arg.iload(3)),
            // Zero-tax per-mod client particle filter & animateTick/entityTick source tracking.
            Hook.headVeto(
                "doAddParticle",
                "(Lnet/minecraft/core/particles/ParticleOptions;ZZDDDDDD)V",
                CLIENT_PARTICLES, "onDoAddParticle",
                "(Lnet/minecraft/core/particles/ParticleOptions;ZZDDDDDD)Z",
                Arg.aload(1), Arg.iload(2), Arg.iload(3),
                Arg.dload(4), Arg.dload(6), Arg.dload(8),
                Arg.dload(10), Arg.dload(12), Arg.dload(14)),
            Hook.head("animateTick", "(III)V", CLIENT_PARTICLES, "onEnterAnimateTick", "()V"),
            Hook.exit("animateTick", "(III)V", CLIENT_PARTICLES, "onExitAnimateTick", "()V"),
            // Zero-tax per-mod watched animated-block sampling (single volatile boolean when unused).
            Hook.redirectInvoke(
                "doAnimateTick",
                "(IIIILnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/block/Block;"
                    + "Lnet/minecraft/core/BlockPos$MutableBlockPos;)V",
                InvokeMatch.first(
                    "net/minecraft/world/level/block/Block",
                    "animateTick",
                    "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;"
                        + "Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V"),
                CLIENT_PARTICLES, "onBlockAnimateTick",
                "(Lnet/minecraft/world/level/block/Block;Lnet/minecraft/world/level/block/state/BlockState;"
                    + "Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V"),
            Hook.head(
                "tickNonPassenger", "(Lnet/minecraft/world/entity/Entity;)V",
                CLIENT_PARTICLES, "onEnterEntityTick", "(Lnet/minecraft/world/entity/Entity;)V",
                Arg.aload(1)),
            Hook.exit(
                "tickNonPassenger", "(Lnet/minecraft/world/entity/Entity;)V",
                CLIENT_PARTICLES, "onExitEntityTick", "()V"),
            // Wrap delayed/tracked block-break explosion particles in PARTICLE_FILTER_SCOPE_EXPLOSION.
            Hook.redirectInvoke(
                "tick", "(Ljava/util/function/BooleanSupplier;)V",
                InvokeMatch.first(
                    "net/minecraft/client/multiplayer/ClientExplosionTracker",
                    "tick",
                    "(Lnet/minecraft/client/multiplayer/ClientLevel;)V"),
                CLIENT_PARTICLES, "tickExplosionTracker",
                "(Lnet/minecraft/client/multiplayer/ClientExplosionTracker;Lnet/minecraft/client/multiplayer/ClientLevel;)V"),
            Hook.headVeto(
                "addDestroyBlockEffect",
                "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)V",
                MIMIC_MODELS, "onDestroyBlockEffect",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)Z",
                Arg.THIS, Arg.aload(1), Arg.aload(2)),
            Hook.redirectInvoke(
                "addBreakingBlockEffects",
                "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;Z)V",
                InvokeMatch.first(CLS_CLIENT_LEVEL, "getBlockState",
                    "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"),
                MIMIC_MODELS, "resolveParticleState",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"),
            Hook.tail("onChunkLoaded", "(Lnet/minecraft/world/level/ChunkPos;)V",
                ADAPTER, "onClientChunkLoaded",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/world/level/ChunkPos;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.tail("unload", "(Lnet/minecraft/world/level/chunk/LevelChunk;)V",
                ADAPTER, "onClientChunkUnloaded",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/world/level/chunk/LevelChunk;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.head("setSkyFlashTime", "(I)V",
                ADAPTER, "onClientSkyFlash", "(I)V",
                Arg.iload(1)),
            Hook.head("getBlockStatePredictionHandler",
                "()Lnet/minecraft/client/multiplayer/prediction/BlockStatePredictionHandler;",
                ADAPTER, "onClientPredictionHandler",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/client/multiplayer/prediction/BlockStatePredictionHandler;)V",
                Arg.THIS,
                Arg.field(CLS_CLIENT_LEVEL, "blockStatePredictionHandler",
                    "Lnet/minecraft/client/multiplayer/prediction/BlockStatePredictionHandler;")),
            Hook.tail("handleBlockChangedAck", "(I)V",
                ADAPTER, "onClientBlockChangedAck",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;ILnet/minecraft/client/multiplayer/prediction/BlockStatePredictionHandler;)V",
                Arg.THIS,
                Arg.iload(1),
                Arg.field(CLS_CLIENT_LEVEL, "blockStatePredictionHandler",
                    "Lnet/minecraft/client/multiplayer/prediction/BlockStatePredictionHandler;")),
            Hook.tail("removeEntity", "(ILnet/minecraft/world/entity/Entity$RemovalReason;)V",
                HELD_ITEM_TINT, "onEntityRemoved", "(I)V", Arg.iload(1))
        )),
        Map.entry(CLS_CLIENT_CHUNK_CACHE, List.of(
            Hook.tail("onLightUpdate",
                "(Lnet/minecraft/world/level/LightLayer;Lnet/minecraft/core/SectionPos;)V",
                ADAPTER, "onClientLightUpdate",
                "(Lnet/minecraft/client/multiplayer/ClientChunkCache;Lnet/minecraft/core/SectionPos;)V",
                Arg.THIS, Arg.aload(2)),
            Hook.tail("replaceBiomes",
                "(IILnet/minecraft/network/FriendlyByteBuf;)V",
                ADAPTER, "onClientBiomesReplaced",
                "(Lnet/minecraft/client/multiplayer/ClientChunkCache;II)V",
                Arg.THIS, Arg.iload(1), Arg.iload(2)),
            Hook.tail("updateViewRadius", "(I)V",
                ADAPTER, "onClientViewChanged",
                "(Lnet/minecraft/client/multiplayer/ClientChunkCache;)V",
                Arg.THIS),
            Hook.tail("updateViewCenter", "(II)V",
                ADAPTER, "onClientViewChanged",
                "(Lnet/minecraft/client/multiplayer/ClientChunkCache;)V",
                Arg.THIS)
        )),
        Map.entry(CLS_CAMERA, List.of(
            Hook.headVeto("alignWithEntity", "(F)V",
                DETACHED_CAM, "onCameraAlignWithEntity",
                "(Lnet/minecraft/client/Camera;F)Z",
                Arg.THIS, Arg.fload(1)),
            // Per-mod-slot F5 third-person follow-distance scale before Camera.getMaxZoom (#2179).
            Hook.redirectInvoke(
                "alignWithEntity", "(F)V",
                InvokeMatch.first("java/lang/Math", "max", "(FF)F"),
                DETACHED_CAM, "filterThirdPersonDistance", "(FF)F"),
            Hook.headOverrideRef("calculateFogType", "()Lnet/minecraft/world/level/material/FogType;",
                DETACHED_CAM, "overrideFogType", "()Lnet/minecraft/world/level/material/FogType;"),
            Hook.headOverrideRef("getFogType", "()Lnet/minecraft/world/level/material/FogType;",
                DETACHED_CAM, "overrideFogType", "()Lnet/minecraft/world/level/material/FogType;"),
            Hook.redirectInvoke(
                "update", "(Lnet/minecraft/client/DeltaTracker;)V",
                InvokeMatch.first("java/lang/Math", "max", "(FF)F"),
                ADAPTER, "onCameraDepthFar", "(FF)F"),
            Hook.redirectInvoke(
                "createCullFrustum", "()Lnet/minecraft/client/renderer/culling/Frustum;",
                InvokeMatch.first("java/lang/Math", "max", "(FF)F"),
                ADAPTER, "onCameraCullFov", "(FF)F"),
            // #2277: parallel (orthographic) projection for detached camera (same [-1024, 1024] volume
            // for render projection, getViewRotationProjectionMatrix, and cull frustum).
            Hook.redirectInvoke(
                "createCullFrustum", "()Lnet/minecraft/client/renderer/culling/Frustum;",
                InvokeMatch.first("org/joml/Matrix4f", "perspective", "(FFFFZ)Lorg/joml/Matrix4f;"),
                DETACHED_CAM, "onCullFrustumProjection",
                "(Lorg/joml/Matrix4f;FFFFZ)Lorg/joml/Matrix4f;"),
            Hook.redirectInvoke(
                "extractRenderState",
                "(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/client/DeltaTracker;)V",
                InvokeMatch.first("net/minecraft/client/renderer/Projection", "getMatrix",
                    "(Lorg/joml/Matrix4f;)Lorg/joml/Matrix4f;"),
                DETACHED_CAM, "onCameraProjectionMatrix",
                "(Lnet/minecraft/client/renderer/Projection;Lorg/joml/Matrix4f;)Lorg/joml/Matrix4f;"),
            Hook.headOverrideRef(
                "getViewRotationProjectionMatrix",
                "(Lorg/joml/Matrix4f;)Lorg/joml/Matrix4f;",
                DETACHED_CAM, "overrideViewRotationProjectionMatrix",
                "(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/Projection;Lorg/joml/Matrix4f;)Lorg/joml/Matrix4f;",
                Arg.THIS,
                Arg.field(CLS_CAMERA, "projection", "Lnet/minecraft/client/renderer/Projection;"),
                Arg.aload(1)),
            Hook.tail(
                "extractRenderState",
                "(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/client/DeltaTracker;)V",
                ADAPTER, "onCameraExtract",
                "(Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
                Arg.aload(1)),
            // Per-mod-slot render-only sky/time/weather environment probe (Gpu.set_sky_override).
            Hook.tailFilterReturn(
                "attributeProbe",
                "()Lnet/minecraft/world/attribute/EnvironmentAttributeProbe;",
                WEATHER_CTRL, "onCameraAttributeProbe",
                "(Lnet/minecraft/world/attribute/EnvironmentAttributeProbe;Lnet/minecraft/client/Camera;)Lnet/minecraft/world/attribute/EnvironmentAttributeProbe;",
                Arg.THIS)
        )),
        Map.entry(CLS_FRUSTUM, List.of(
            // #2277: skip camera-cube step-back loop while parallel projection is active (never terminates).
            Hook.headOverrideRef(
                "offsetToFullyIncludeCameraCube",
                "(I)Lnet/minecraft/client/renderer/culling/Frustum;",
                DETACHED_CAM, "overrideOffsetToFullyIncludeCameraCube",
                "(Lnet/minecraft/client/renderer/culling/Frustum;)Lnet/minecraft/client/renderer/culling/Frustum;",
                Arg.THIS)
        )),
        Map.entry(CLS_FOG_RENDERER, List.of(
            Hook.head(
                "updateBuffer", DESC_FOG_UPDATE_BUFFER,
                ADAPTER, "onFogUpdateBuffer", DESC_FOG_UPDATE_BUFFER,
                Arg.aload(1)),
            // Per-mod-slot void-darkness suppression (Gpu.set_void_darkness_suppress).
            Hook.redirectInvoke(
                "computeFogColor",
                "(Lnet/minecraft/client/Camera;FLnet/minecraft/client/multiplayer/ClientLevel;IFLorg/joml/Vector4f;)V",
                InvokeMatch.first("java/lang/Math", "clamp", "(FFF)F"),
                WEATHER_CTRL, "filterVoidDarkness",
                "(FFF)F")
        )),
        Map.entry(CLS_GAME_RENDERER, List.of(
            Hook.head("extract", "(Lnet/minecraft/client/DeltaTracker;Z)V",
                ENTITY_CARRIER_CLIENT, "onBeforeExtract",
                "(Lnet/minecraft/client/DeltaTracker;Z)V",
                Arg.aload(1), Arg.iload(2)),
            // Ui.entity_ex ENTITY_UI_HUD_LAYER (#1818): flush HUD-layer 3D entity previews right
            // before vanilla GuiRenderer.render() so they stay below chat, F3, toasts, and screens.
            Hook.beforeInvoke("render", "()V",
                InvokeMatch.first(CLS_GUI_RENDERER, "render", "()V"),
                ADAPTER, "onBeforeGuiRender", "()V"),
            // Ui.set_screen_backdrop (#1682): scale menu blur radius uniform and skip blur pass at 0.0.
            Hook.redirectInvoke("render", "()V",
                InvokeMatch.first(
                    "net/minecraft/client/renderer/GlobalSettingsUniform",
                    "update",
                    "(IIDJFILnet/minecraft/world/phys/Vec3;Z)V"),
                SCREEN_OFFSET, "onGlobalSettingsUpdate",
                "(Lnet/minecraft/client/renderer/GlobalSettingsUniform;IIDJFILnet/minecraft/world/phys/Vec3;Z)V"),
            Hook.headVeto("processBlurEffect", "()V",
                SCREEN_OFFSET, "shouldSkipBlurEffect", "()Z"),
            Hook.headVeto("useImprovedTransparency", "()Z", ADAPTER, "shouldSkipVanillaOit", "()Z"),
            Hook.redirectInvoke(
                "bobHurt",
                "(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;)V",
                InvokeMatch.all(
                    "com/mojang/blaze3d/vertex/PoseStack",
                    "rotateDegrees",
                    "(Lcom/mojang/math/Axis;F)V"),
                CAMERA_OPS, "rotateBobHurt",
                "(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/math/Axis;F)V"),
            // Gpu.set_view_bobbing (#1712): scale camera (renderLevel) and hand (renderItemInHand) bobView independently.
            Hook.redirectInvoke(
                "renderLevel", "()V",
                InvokeMatch.first(
                    CLS_GAME_RENDERER,
                    "bobView",
                    "(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;)V"),
                CAMERA_OPS, "onBobViewCamera",
                "(Lnet/minecraft/client/renderer/GameRenderer;Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;)V"),
            Hook.redirectInvoke(
                "renderItemInHand",
                "(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lcom/mojang/renderpearl/api/textures/GpuTextureView;)V",
                InvokeMatch.first(
                    CLS_GAME_RENDERER,
                    "bobView",
                    "(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;)V"),
                CAMERA_OPS, "onBobViewHand",
                "(Lnet/minecraft/client/renderer/GameRenderer;Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;)V"),
            Hook.headVeto(
                "renderItemInHand",
                "(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lcom/mojang/renderpearl/api/textures/GpuTextureView;)V",
                ADAPTER, "shouldHideFirstPersonHand", "()Z"),
            // Fire right after renderItemInHand in render3dHud, while the unscaled hudFov projection is
            // bound and the 3D HUD depth buffer is cleared, even when shouldHideFirstPersonHand vetoes
            // vanilla hands. Local 1 is camera, local 2 is player, local 7 is the 3D HUD depth view.
            Hook.afterInvoke(
                "render3dHud",
                "(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/OptionsRenderState;Z)V",
                InvokeMatch.first(
                    CLS_GAME_RENDERER,
                    "renderItemInHand",
                    "(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lcom/mojang/renderpearl/api/textures/GpuTextureView;)V"),
                ADAPTER, "onAfterRenderItemInHand",
                "(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lcom/mojang/renderpearl/api/textures/GpuTextureView;)V",
                Arg.aload(1), Arg.aload(2), Arg.aload(7)),
            Hook.redirectInvoke(
                "renderLevel", "()V",
                InvokeMatch.first(
                    "net/minecraft/client/renderer/ProjectionMatrixBuffer",
                    "getBuffer",
                    "(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"),
                ADAPTER, "onBloodstreamProjectionMatrix",
                "(Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"),
            // Fire right after LevelRenderer.render and BEFORE render3dHud clears the world depth buffer for the hand.
            // Local 5 is the camera and local 6 the projection that the world was drawn with, bobbing included.
            Hook.afterInvoke(
                "renderLevel", "()V",
                InvokeMatch.first(
                    "net/minecraft/client/renderer/LevelRenderer",
                    "render",
                    "(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Z)V"),
                ADAPTER, "onWorldPost",
                "(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lorg/joml/Matrix4f;)V",
                Arg.aload(5), Arg.aload(6)),
            Hook.tail("render", "()V", ADAPTER, "onFrameEnd", "()V"),
            Hook.tailFilterReturn(
                "nightVisionScale",
                "(Lnet/minecraft/world/entity/LivingEntity;F)F",
                ENTITY_TRAITS_CLIENT, "filterNightVisionScale",
                "(FLnet/minecraft/world/entity/LivingEntity;F)F",
                Arg.aload(0), Arg.fload(1))
        )),
        Map.entry(CLS_SPEAR_ANIMATIONS, List.of(
            Hook.headVeto(
                "thirdPersonHandUse",
                "(Lnet/minecraft/client/model/geom/ModelPart;Lnet/minecraft/client/model/geom/ModelPart;Lnet/minecraft/world/entity/HumanoidArm;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/client/renderer/entity/state/HumanoidRenderState;)V",
                ENTITY_TRAITS_CLIENT, "onSpearThirdPersonHandUse",
                "(Lnet/minecraft/client/model/geom/ModelPart;Lnet/minecraft/client/model/geom/ModelPart;Lnet/minecraft/world/entity/HumanoidArm;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/client/renderer/entity/state/HumanoidRenderState;)Z",
                Arg.aload(0), Arg.aload(1), Arg.aload(2), Arg.aload(3), Arg.aload(4))
        )),
        Map.entry(CLS_FIRST_PERSON_HANDS, List.of(
            Hook.head("submitHandsWithItems",
                "(FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/level/FirstPersonHandsAndItemsRenderState;)V",
                DETACHED_CAM, "onSubmitHandsHead",
                "(Lnet/minecraft/client/renderer/state/level/PlayerRenderState;)V",
                Arg.aload(4)),
            Hook.exit("submitHandsWithItems",
                "(FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/level/FirstPersonHandsAndItemsRenderState;)V",
                DETACHED_CAM, "onSubmitHandsExit",
                "(Lnet/minecraft/client/renderer/state/level/PlayerRenderState;)V",
                Arg.aload(4)),
            Hook.redirectInvoke(
                "submitArmWithItem",
                "(Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/level/FirstPersonHandsAndItemsRenderState;FFLnet/minecraft/world/InteractionHand;FLnet/minecraft/world/item/ItemStack;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V",
                InvokeMatch.all(
                    "net/minecraft/client/renderer/item/ItemStackRenderState",
                    "submit",
                    "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;III)V"),
                HELD_ITEM_TINT, "submitFirstPersonItem",
                "(Lnet/minecraft/client/renderer/item/ItemStackRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;IIILnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/world/InteractionHand;)V",
                Arg.aload(1), Arg.aload(5)),
            Hook.afterInvoke(
                "submitArmWithItem",
                "(Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/level/FirstPersonHandsAndItemsRenderState;FFLnet/minecraft/world/InteractionHand;FLnet/minecraft/world/item/ItemStack;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V",
                InvokeMatch.all(
                    "net/minecraft/client/renderer/item/ItemStackRenderState",
                    "submit",
                    "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;III)V"),
                ADAPTER, "onFirstPersonItemSubmit",
                "(Lnet/minecraft/world/InteractionHand;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V",
                Arg.aload(5), Arg.aload(9), Arg.aload(10), Arg.iload(11)),
            Hook.redirectInvoke(
                "submitArmWithItem",
                "(Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/level/FirstPersonHandsAndItemsRenderState;FFLnet/minecraft/world/InteractionHand;FLnet/minecraft/world/item/ItemStack;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V",
                InvokeMatch.first(
                    "net/minecraft/world/item/ItemStack",
                    "has",
                    "(Lnet/minecraft/core/component/DataComponentType;)Z"),
                HELD_CANVAS, "shouldTreatAsMap",
                "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/core/component/DataComponentType;Lnet/minecraft/world/InteractionHand;)Z",
                Arg.aload(5)),
            // Gpu.first_person_arm_offset (#1817): empty hand, one-handed map arm, and two-handed map arms.
            Hook.redirectInvoke(
                "submitPlayerHand",
                "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/world/entity/HumanoidArm;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;)V",
                InvokeMatch.first(
                    "net/minecraft/client/renderer/entity/player/AvatarRenderer",
                    "submitRightHand",
                    "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;Z)V"),
                HELD_ITEM_TINT, "submitFirstPersonRightHand",
                "(Lnet/minecraft/client/renderer/entity/player/AvatarRenderer;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;ZLnet/minecraft/client/renderer/state/level/PlayerRenderState;)V",
                Arg.aload(5)),
            Hook.redirectInvoke(
                "submitPlayerHand",
                "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/world/entity/HumanoidArm;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;)V",
                InvokeMatch.first(
                    "net/minecraft/client/renderer/entity/player/AvatarRenderer",
                    "submitLeftHand",
                    "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;Z)V"),
                HELD_ITEM_TINT, "submitFirstPersonLeftHand",
                "(Lnet/minecraft/client/renderer/entity/player/AvatarRenderer;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;ZLnet/minecraft/client/renderer/state/level/PlayerRenderState;)V",
                Arg.aload(5)),
            Hook.redirectInvoke(
                "submitArmWithItem",
                "(Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/level/FirstPersonHandsAndItemsRenderState;FFLnet/minecraft/world/InteractionHand;FLnet/minecraft/world/item/ItemStack;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V",
                new InvokeMatch(
                    "net/minecraft/world/item/ItemStack",
                    "isEmpty",
                    "()Z",
                    1),
                HELD_CANVAS, "shouldUseTwoHandedMap",
                "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;)Z",
                Arg.aload(5)),
            Hook.headVeto(
                "submitMap",
                "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;IZLnet/minecraft/client/renderer/state/level/FirstPersonHandsAndItemsRenderState;)V",
                HELD_CANVAS, "onSubmitMap",
                "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;IZ)Z",
                Arg.aload(1), Arg.aload(2), Arg.iload(3), Arg.iload(4))
        )),
        Map.entry(CLS_ITEM_IN_HAND_LAYER, List.of(
            Hook.redirectInvoke(
                "submitArmWithItem",
                "(Lnet/minecraft/client/renderer/entity/state/ArmedEntityRenderState;Lnet/minecraft/client/renderer/item/ItemStackRenderState;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/HumanoidArm;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V",
                InvokeMatch.first(
                    "net/minecraft/client/renderer/item/ItemStackRenderState",
                    "submit",
                    "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;III)V"),
                HELD_ITEM_TINT, "submitThirdPersonItem",
                "(Lnet/minecraft/client/renderer/item/ItemStackRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;IIILnet/minecraft/client/renderer/entity/state/ArmedEntityRenderState;Lnet/minecraft/world/entity/HumanoidArm;)V",
                Arg.aload(1), Arg.aload(4))
        )),
        Map.entry(CLS_PLAYER_ITEM_IN_HAND_LAYER, List.of(
            Hook.redirectInvoke(
                "renderItemHeldToEye",
                "(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;Lnet/minecraft/world/entity/HumanoidArm;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;I)V",
                InvokeMatch.first(
                    "net/minecraft/client/renderer/item/ItemStackRenderState",
                    "submit",
                    "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;III)V"),
                HELD_ITEM_TINT, "submitThirdPersonItem",
                "(Lnet/minecraft/client/renderer/item/ItemStackRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;IIILnet/minecraft/client/renderer/entity/state/ArmedEntityRenderState;Lnet/minecraft/world/entity/HumanoidArm;)V",
                Arg.aload(1), Arg.aload(2))
        )),
        Map.entry(CLS_ITEM_FRAME_RENDERER, List.of(
            Hook.head(
                "extractRenderState",
                "(Lnet/minecraft/world/entity/decoration/ItemFrame;Lnet/minecraft/client/renderer/entity/state/ItemFrameRenderState;F)V",
                HELD_CANVAS, "onExtractItemFrame",
                "(Lnet/minecraft/world/entity/decoration/ItemFrame;Lnet/minecraft/client/renderer/entity/state/ItemFrameRenderState;)V",
                Arg.aload(1), Arg.aload(2)),
            Hook.redirectInvoke(
                "extractRenderState",
                "(Lnet/minecraft/world/entity/decoration/ItemFrame;Lnet/minecraft/client/renderer/entity/state/ItemFrameRenderState;F)V",
                InvokeMatch.first(
                    "net/minecraft/client/renderer/block/BlockModelResolver",
                    "updateForItemFrame",
                    "(Lnet/minecraft/client/renderer/block/BlockModelRenderState;ZZ)V"),
                HELD_CANVAS, "onUpdateItemFrameModel",
                "(Lnet/minecraft/client/renderer/block/BlockModelResolver;Lnet/minecraft/client/renderer/block/BlockModelRenderState;ZZLnet/minecraft/client/renderer/entity/state/ItemFrameRenderState;)V",
                Arg.aload(2)),
            Hook.redirectInvoke(
                "submit",
                "(Lnet/minecraft/client/renderer/entity/state/ItemFrameRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
                InvokeMatch.first(
                    "net/minecraft/client/renderer/item/ItemStackRenderState",
                    "submit",
                    "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;III)V"),
                HELD_CANVAS, "onSubmitItemFrameItem",
                "(Lnet/minecraft/client/renderer/item/ItemStackRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;IIILnet/minecraft/client/renderer/entity/state/ItemFrameRenderState;)V",
                Arg.aload(1))
        )),
        // .ScreenshotSaved + Ui.clipboard_set_screenshot: observe completed PNG writes on Util.ioPool().
        Map.entry(CLS_SCREENSHOT, List.of(
            Hook.redirectInvoke(
                "lambda$grab$3",
                "(Lcom/mojang/blaze3d/platform/NativeImage;Ljava/io/File;Ljava/util/function/Consumer;)V",
                InvokeMatch.first("com/mojang/blaze3d/platform/NativeImage", "writeToFile", "(Ljava/io/File;)V"),
                SCREENSHOT_CLIPBOARD, "onWriteScreenshot",
                "(Lcom/mojang/blaze3d/platform/NativeImage;Ljava/io/File;)V")
        )),
        // MEXT/MBEF v1: display extra beacon effects and compact/wrap overflowing rows in BeaconScreen.
        Map.entry(CLS_BEACON_SCREEN, List.of(
            Hook.redirectInvoke(
                "init",
                "()V",
                InvokeMatch.all("java/util/List", "get", "(I)Ljava/lang/Object;"),
                BEACON_EFFECTS, "redirectBeaconListGet",
                "(Ljava/util/List;I)Ljava/lang/Object;"),
            Hook.tail(
                "init",
                "()V",
                BEACON_EFFECTS_CLIENT, "layoutButtons",
                "(Ljava/util/List;II)V",
                Arg.field(CLS_BEACON_SCREEN, "beaconButtons", "Ljava/util/List;"),
                Arg.field(CLS_BEACON_SCREEN, "leftPos", "I"),
                Arg.field(CLS_BEACON_SCREEN, "topPos", "I"))
        )),
        Map.entry(CLS_ANVIL_SCREEN, List.of(
            Hook.head(
                "slotChanged",
                "(Lnet/minecraft/world/inventory/AbstractContainerMenu;ILnet/minecraft/world/item/ItemStack;)V",
                HELD_CANVAS, "onAnvilSlotChanged",
                "(Lnet/minecraft/client/gui/screens/inventory/AnvilScreen;ILnet/minecraft/world/item/ItemStack;)V",
                Arg.THIS, Arg.iload(2), Arg.aload(3))
        )),
        Map.entry(CLS_POTION_CONTENTS, List.of(
            Hook.tailFilterReturn(
                "getColorOr", "(I)I",
                ITEM_DISPLAY, "filterPotionColor",
                "(ILnet/minecraft/world/item/alchemy/PotionContents;)I",
                Arg.THIS)
        )),
        Map.entry(CLS_LEVEL_RENDERER, List.of(
            Hook.headVeto(
                "addSkyPass",
                "(Lcom/mojang/blaze3d/framegraph/FrameGraphBuilder;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;)V",
                ADAPTER, "shouldSkipVanillaSkyOrClouds", "()Z"),
            Hook.headVeto(
                "addCloudsPass",
                "(Lcom/mojang/blaze3d/framegraph/FrameGraphBuilder;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;)V",
                ADAPTER, "shouldSkipVanillaSkyOrClouds", "()Z"),
            Hook.headVeto("shouldRenderSky", "()Z", ADAPTER, "shouldSkipVanillaSkyOrClouds", "()Z"),
            Hook.headVeto("shouldRenderClouds", "()Z", ADAPTER, "shouldSkipVanillaSkyOrClouds", "()Z"),
            Hook.headVeto(
                "submitBlockOutline",
                "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V",
                ADAPTER, "shouldSuppressBlockOutline", "()Z"),
            // With the entities, so that translucent terrain is drawn over them. Before the features are prepared.
            Hook.afterInvoke(
                "submitFeatures",
                "(Lnet/minecraft/client/renderer/state/level/LevelRenderState;Lnet/minecraft/client/renderer/SubmitNodeCollector;Z)V",
                InvokeMatch.first(
                    "net/minecraft/client/renderer/LevelRenderer",
                    "submitEntities",
                    "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/state/level/LevelRenderState;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V"),
                ADAPTER, "onSubmitEntities",
                "(Lnet/minecraft/client/renderer/state/level/LevelRenderState;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V",
                Arg.aload(1), Arg.aload(2))
        )),
        Map.entry(CLS_LEVEL_EXTRACTOR, List.of(
            Hook.tail("extractVisibleEntities",
                "(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/culling/Frustum;Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V",
                DETACHED_CAM, "onExtractVisibleEntitiesTail",
                "(Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V",
                Arg.aload(3), Arg.aload(4)),
            Hook.headVeto("getViewBlockingState",
                "(Lnet/minecraft/client/player/LocalPlayer;Lnet/minecraft/client/renderer/culling/Frustum;)Lnet/minecraft/world/level/block/state/BlockState;",
                DETACHED_CAM, "shouldHideInBlockOverlay", "()Z"),
            Hook.redirectInvoke(
                "lambda$getViewBlockingState$1",
                "(Lnet/minecraft/client/player/LocalPlayer;Lnet/minecraft/world/phys/AABB;Lorg/apache/commons/lang3/mutable/MutableObject;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/util/Continuation;",
                InvokeMatch.first(
                    "net/minecraft/world/level/block/state/BlockState",
                    "isViewBlocking",
                    "(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/AABB;)Z"),
                COLLISION_POLICY, "isViewBlockingForEntity",
                "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/AABB;Lnet/minecraft/world/entity/Entity;)Z",
                Arg.aload(0)),
            Hook.tail(
                "extract",
                "(Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/Camera;F)V",
                ADAPTER, "onLevelExtractTail",
                "(Lnet/minecraft/client/Camera;)V",
                Arg.aload(2))
        )),
        Map.entry(CLS_ENTITY_RENDERER, List.of(
            Hook.redirectInvoke(
                "extractRenderState",
                "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/entity/state/EntityRenderState;F)V",
                InvokeMatch.first(
                    "net/minecraft/world/entity/Entity",
                    "isInvisible",
                    "()Z"),
                ENTITY_GLOW, "isEntityInvisibleForRender",
                "(Lnet/minecraft/world/entity/Entity;)Z"),
            Hook.tail(
                "extractNameTags",
                "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/entity/state/EntityRenderState;FDD)V",
                ENTITY_GLOW, "onAfterExtractNameTags",
                "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/entity/state/EntityRenderState;)V",
                Arg.aload(1), Arg.aload(2))
        )),
        Map.entry(CLS_LIVING_ENTITY_RENDERER, List.of(
            Hook.redirectInvoke(
                "extractRenderState",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V",
                InvokeMatch.first(
                    "net/minecraft/world/entity/LivingEntity",
                    "isInvisibleTo",
                    "(Lnet/minecraft/world/entity/player/Player;)Z"),
                ENTITY_GLOW, "isEntityInvisibleToForRender",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/entity/player/Player;)Z"),
            Hook.redirectInvoke(
                "shouldShowName",
                "(Lnet/minecraft/world/entity/LivingEntity;D)Z",
                InvokeMatch.first(
                    "net/minecraft/world/entity/LivingEntity",
                    "isInvisibleTo",
                    "(Lnet/minecraft/world/entity/player/Player;)Z"),
                ENTITY_GLOW, "isEntityInvisibleToForRender",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/entity/player/Player;)Z"),
            // Gpu.set_own_name_tag (#1714): bypass camera-entity check strictly for mc.player in third person.
            Hook.redirectInvoke(
                "shouldShowName",
                "(Lnet/minecraft/world/entity/LivingEntity;D)Z",
                InvokeMatch.first(
                    "net/minecraft/client/Minecraft",
                    "getCameraEntity",
                    "()Lnet/minecraft/world/entity/Entity;"),
                ENTITY_GLOW, "filterCameraEntityForNameTag",
                "(Lnet/minecraft/client/Minecraft;)Lnet/minecraft/world/entity/Entity;"),
            Hook.tail(
                "extractRenderState",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V",
                ENTITY_POSE, "onExtractRenderState",
                "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;)V",
                Arg.aload(1), Arg.aload(2)),
            Hook.afterInvoke(
                "submit",
                "(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
                InvokeMatch.first(
                    "net/minecraft/client/model/EntityModel",
                    "setupAnim",
                    "(Ljava/lang/Object;)V"),
                ENTITY_POSE, "onAfterSetupAnim",
                "(Lnet/minecraft/client/model/Model;Ljava/lang/Object;)V",
                Arg.field(CLS_LIVING_ENTITY_RENDERER, "model", "Lnet/minecraft/client/model/EntityModel;"),
                Arg.aload(1)),
            Hook.redirectInvoke(
                "getRenderType",
                "(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;ZZZ)Lnet/minecraft/client/renderer/rendertype/RenderType;",
                InvokeMatch.first(
                    CLS_LIVING_ENTITY_RENDERER,
                    "getTextureLocation",
                    "(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;)Lnet/minecraft/resources/Identifier;"),
                ENTITY_TEXTURES, "resolveBaseTexture",
                "(Lnet/minecraft/client/renderer/entity/LivingEntityRenderer;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;)Lnet/minecraft/resources/Identifier;"),
            Hook.afterInvoke(
                "submit",
                "(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
                InvokeMatch.first(
                    "net/minecraft/client/renderer/SubmitNodeCollector",
                    "submitModel",
                    "(Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/rendertype/RenderType;IIILnet/minecraft/client/renderer/texture/UvMapping;I)V"),
                ENTITY_TEXTURES, "onAfterSubmitBody",
                "(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/model/EntityModel;)V",
                Arg.aload(1),
                Arg.aload(2),
                Arg.aload(3),
                Arg.field(CLS_LIVING_ENTITY_RENDERER, "model", "Lnet/minecraft/client/model/EntityModel;")),
            Hook.tail(
                "<init>",
                "(Lnet/minecraft/client/renderer/entity/EntityRendererProvider$Context;Lnet/minecraft/client/model/EntityModel;F)V",
                WEARABLES, "onLivingRendererInit",
                "(Lnet/minecraft/client/renderer/entity/EntityRendererProvider$Context;)V",
                Arg.aload(1)),
            Hook.head(
                "submit",
                "(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
                WEARABLES, "onBeforeLivingSubmit",
                "(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;)V",
                Arg.aload(1)),
            Hook.beforeInvoke(
                "submit",
                "(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
                InvokeMatch.first("com/mojang/blaze3d/vertex/PoseStack", "popPose", "()V"),
                WEARABLES, "onSubmitLivingAttachments",
                "(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/model/EntityModel;Ljava/util/List;)V",
                Arg.aload(1),
                Arg.aload(2),
                Arg.aload(3),
                Arg.field(CLS_LIVING_ENTITY_RENDERER, "model", "Lnet/minecraft/client/model/EntityModel;"),
                Arg.field(CLS_LIVING_ENTITY_RENDERER, "layers", "Ljava/util/List;"))
        )),
        Map.entry(CLS_FIRST_PERSON_HANDS_STATE, List.of(
            Hook.tail("extractRenderState",
                "(Lnet/minecraft/client/player/LocalPlayer;FLnet/minecraft/client/renderer/state/level/FirstPersonHandsAndItemsRenderState;)V",
                DETACHED_CAM, "onFirstPersonHandsExtract",
                "(FLnet/minecraft/client/renderer/state/level/FirstPersonHandsAndItemsRenderState;)V",
                Arg.fload(2), Arg.aload(3)),
            // Suppress first-person held-item re-equip bob on component updates for MITX_FLAG_NO_REEQUIP_ANIM items.
            Hook.redirectInvoke(
                "shouldInstantlyReplaceVisibleItem",
                "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/client/player/LocalPlayer;)Z",
                InvokeMatch.first(
                    CLS_ITEM_STACK,
                    "matchesIgnoringComponents",
                    "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;Ljava/util/function/Predicate;)Z"),
                WORLD_OPS, "matchesIgnoringReequip",
                "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;Ljava/util/function/Predicate;)Z")
        )),
        Map.entry(CLS_FLUID_STATE_MODEL_SET, List.of(
            Hook.tailFilterReturn(
                "bake",
                "(Lnet/minecraft/client/resources/model/sprite/MaterialBaker;)Ljava/util/Map;",
                FLUIDS_CLIENT, "onBakeFluidModels",
                "(Ljava/util/Map;Lnet/minecraft/client/resources/model/sprite/MaterialBaker;)Ljava/util/Map;",
                Arg.aload(0))
        )),
        Map.entry(CLS_AVATAR_RENDERER, List.of(
            Hook.headVeto("submitNameDisplay",
                "(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
                DETACHED_CAM, "shouldHideAvatarNameDisplay",
                "(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;)Z",
                Arg.aload(1)),
            Hook.tail(
                "submitHand",
                "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;Lnet/minecraft/client/model/geom/ModelPart;Z)V",
                WEARABLES, "onSubmitFirstPersonHand",
                "(Lnet/minecraft/client/renderer/entity/player/AvatarRenderer;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/client/model/geom/ModelPart;)V",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.iload(3), Arg.aload(5))
        )),
        Map.entry(CLS_MODEL_FEATURE_RENDERER, List.of(
            Hook.afterInvoke(
                "prepareModel",
                "(Lnet/minecraft/client/renderer/feature/ModelFeatureRenderer$Submit;)V",
                InvokeMatch.first(
                    "net/minecraft/client/model/Model",
                    "setupAnim",
                    "(Ljava/lang/Object;)V"),
                ENTITY_POSE, "onAfterPrepareModel",
                "(Lnet/minecraft/client/renderer/feature/ModelFeatureRenderer$Submit;)V",
                Arg.aload(1))
        )),
        Map.entry(CLS_BANNER_RENDERER, List.of(
            Hook.afterInvoke(
                "submit",
                "(Lnet/minecraft/client/renderer/blockentity/state/BannerRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
                InvokeMatch.first(
                    CLS_BANNER_RENDERER,
                    "flagModel",
                    "(Lnet/minecraft/world/level/block/BannerBlock$AttachmentType;)Lnet/minecraft/client/model/object/banner/BannerFlagModel;"),
                BANNER_CLOTH, "selectFlagModel",
                "(Lnet/minecraft/client/model/object/banner/BannerFlagModel;Lnet/minecraft/client/renderer/blockentity/state/BannerRenderState;)Lnet/minecraft/client/model/object/banner/BannerFlagModel;",
                Arg.aload(1))
        )),
        Map.entry(CLS_BLOCK_ENTITY_RENDER_DISPATCHER, List.of(
            Hook.headVeto(
                "tryExtractRenderState",
                "(Lnet/minecraft/world/level/block/entity/BlockEntity;FLnet/minecraft/client/renderer/feature/ModelFeatureRenderer$CrumblingOverlay;Z)Lnet/minecraft/client/renderer/blockentity/state/BlockEntityRenderState;",
                HIDDEN_BLOCKS, "shouldSkipBlockEntity",
                "(Lnet/minecraft/world/level/block/entity/BlockEntity;)Z",
                Arg.aload(1)),
            Hook.redirectInvoke(
                "submit",
                "(Lnet/minecraft/client/renderer/blockentity/state/BlockEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
                InvokeMatch.first(
                    "net/minecraft/client/renderer/blockentity/BlockEntityRenderer",
                    "submit",
                    "(Lnet/minecraft/client/renderer/blockentity/state/BlockEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"),
                BLOCK_ENTITY_POSE, "submitWithPose",
                "(Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderer;Lnet/minecraft/client/renderer/blockentity/state/BlockEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V")
        )),
        Map.entry(CLS_RENDER_SYSTEM, List.of(
            Hook.head(
                "setCurrentPipelineCache",
                "(Lcom/mojang/blaze3d/pipeline/PipelineCache;)Lcom/mojang/blaze3d/pipeline/PipelineCache;",
                ADAPTER, "onPipelineCacheChanged", "()V")
        )),
        Map.entry(CLS_TEXTURE_ATLAS, List.of(
            Hook.head(
                "upload",
                "(Lnet/minecraft/client/renderer/texture/SpriteLoader$Preparations;)V",
                BLOCK_APPEARANCE, "onTextureAtlasUploadHead",
                "(Lnet/minecraft/client/renderer/texture/TextureAtlas;)V",
                Arg.THIS),
            Hook.tail(
                "upload",
                "(Lnet/minecraft/client/renderer/texture/SpriteLoader$Preparations;)V",
                ADAPTER, "onTextureAtlasUpload",
                "(Lnet/minecraft/client/renderer/texture/TextureAtlas;Lnet/minecraft/client/renderer/texture/SpriteLoader$Preparations;)V",
                Arg.THIS, Arg.aload(1))
        )),
        Map.entry(CLS_SPRITE_CONTENTS, List.of(
            Hook.head(
                "uploadFirstFrame",
                "(Lcom/mojang/renderpearl/api/textures/GpuTexture;I)V",
                BLOCK_APPEARANCE, "onSpriteUploadFirstFrame",
                "(Lnet/minecraft/client/renderer/texture/SpriteContents;ILcom/mojang/blaze3d/platform/NativeImage;)V",
                Arg.THIS, Arg.iload(2),
                Arg.field(CLS_SPRITE_CONTENTS, "originalImage", "Lcom/mojang/blaze3d/platform/NativeImage;")),
            Hook.head(
                "createAnimationState",
                "(Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;I)Lnet/minecraft/client/renderer/texture/SpriteContents$AnimationState;",
                BLOCK_APPEARANCE, "onSpriteCreateAnimationState",
                "(Lnet/minecraft/client/renderer/texture/SpriteContents;Lcom/mojang/blaze3d/platform/NativeImage;)V",
                Arg.THIS,
                Arg.field(CLS_SPRITE_CONTENTS, "originalImage", "Lcom/mojang/blaze3d/platform/NativeImage;"))
        )),
        // #1861: inject MEXT/MTMI armor trim material icon cases before ModelManager discovers dependencies.
        Map.entry(CLS_CLIENT_ITEM_INFO_LOADER, List.of(
            Hook.tailFilterReturn(
                "scheduleLoad",
                "(Lnet/minecraft/server/packs/resources/ResourceManager;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;",
                TRIM_MATERIAL_ICONS_CLIENT, "filterScheduledLoad",
                "(Ljava/util/concurrent/CompletableFuture;)Ljava/util/concurrent/CompletableFuture;")
        )),
        Map.entry(CLS_MODEL_MANAGER, List.of(
            Hook.tail(
                "apply",
                "(Lnet/minecraft/client/resources/model/ModelManager$ReloadState;)V",
                BLOCK_APPEARANCE, "onModelManagerApply",
                "(Lnet/minecraft/client/resources/model/ModelManager;)V",
                Arg.THIS)
        )),
        Map.entry(CLS_SECTION_COPY, List.of(
            Hook.redirectInvoke(
                "<init>",
                "(Lnet/minecraft/world/level/chunk/LevelChunk;I)V",
                InvokeMatch.first(
                    "net/minecraft/world/level/chunk/PalettedContainer",
                    "copy",
                    "()Lnet/minecraft/world/level/chunk/PalettedContainer;"),
                HIDDEN_BLOCKS, "copySectionStates",
                "(Lnet/minecraft/world/level/chunk/PalettedContainer;Lnet/minecraft/world/level/chunk/LevelChunk;I)Lnet/minecraft/world/level/chunk/PalettedContainer;",
                Arg.aload(1), Arg.iload(2))
        )),
        Map.entry(CLS_RENDER_SECTION, List.of(
            Hook.head(
                "createCompileTask",
                "(Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;)Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection$SectionTask;",
                HIDDEN_BLOCKS, "onCreateCompileTask",
                "(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.tail(
                "setSectionMesh",
                "(Lnet/minecraft/client/renderer/chunk/SectionMesh;)Lnet/minecraft/client/renderer/chunk/SectionMesh;",
                HIDDEN_BLOCKS, "onSectionMeshInstalled",
                "(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;Lnet/minecraft/client/renderer/chunk/SectionMesh;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.tail(
                "setSectionMesh",
                "(Lnet/minecraft/client/renderer/chunk/SectionMesh;)Lnet/minecraft/client/renderer/chunk/SectionMesh;",
                SEAM_MASK, "onSectionChanged",
                "(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;)V",
                Arg.THIS),
            Hook.tail(
                "reset",
                "()V",
                SEAM_MASK, "onSectionChanged",
                "(Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;)V",
                Arg.THIS)
        )),
        Map.entry(CLS_COMPILED_SECTION_MESH, List.of(
            Hook.tail(
                "<init>",
                "(Lnet/minecraft/client/renderer/chunk/TranslucencyPointOfView;Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;J)V",
                HIDDEN_BLOCKS, "onCompiledSectionMeshInit",
                "(Lnet/minecraft/client/renderer/chunk/CompiledSectionMesh;)V",
                Arg.THIS)
        )),
        Map.entry(CLS_SECTION_COMPILER, List.of(
            Hook.head(
                "compile",
                "(Lnet/minecraft/core/SectionPos;Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;)Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;",
                HIDDEN_BLOCKS, "onSectionCompileHead",
                "(Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;)V",
                Arg.aload(2)),
            Hook.redirectInvoke(
                "compile",
                "(Lnet/minecraft/core/SectionPos;Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;)Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;",
                InvokeMatch.first(
                    "net/minecraft/client/renderer/block/ModelBlockRenderer",
                    "tesselateBlock",
                    "(Lnet/minecraft/client/renderer/block/BlockQuadOutput;FFFLnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)V"),
                MIMIC_MODELS, "onTesselateBlock",
                "(Lnet/minecraft/client/renderer/block/ModelBlockRenderer;Lnet/minecraft/client/renderer/block/BlockQuadOutput;FFFLnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)V"),
            Hook.redirectInvoke(
                "compile",
                "(Lnet/minecraft/core/SectionPos;Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;)Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;",
                InvokeMatch.first(
                    "net/minecraft/client/renderer/block/FluidRenderer",
                    "tesselate",
                    "(Lnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/client/renderer/block/FluidRenderer$Output;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;)V"),
                FLUIDS_CLIENT, "onTesselateFluid",
                "(Lnet/minecraft/client/renderer/block/FluidRenderer;Lnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/client/renderer/block/FluidRenderer$Output;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;)V")
        )),
        Map.entry(CLS_ITEM_MODELS, List.of(
            Hook.tail(
                "bootstrap",
                "(Lnet/minecraft/core/WritableRegistry;)V",
                MIMIC_MODELS, "onItemModelsBootstrap",
                "(Lnet/minecraft/core/WritableRegistry;)V",
                Arg.aload(0))
        )),
        Map.entry(CLS_SPECIAL_MODEL_RENDERERS, List.of(
            Hook.tail(
                "bootstrap",
                "(Lnet/minecraft/core/WritableRegistry;)V",
                ENTITY_ITEM_RENDERER, "onSpecialModelRenderersBootstrap",
                "(Lnet/minecraft/core/WritableRegistry;)V",
                Arg.aload(0))
        )),
        Map.entry(CLS_SPECIAL_MODEL_WRAPPER_UNBAKED, List.of(
            Hook.tail(
                "resolveDependencies",
                "(Lnet/minecraft/client/resources/model/ResolvableModel$Resolver;)V",
                PATTERNED_RENDERER, "onSpecialModelResolveDependencies",
                "(Lnet/minecraft/client/renderer/item/SpecialModelWrapper$Unbaked;Lnet/minecraft/client/resources/model/ResolvableModel$Resolver;)V",
                Arg.aload(0), Arg.aload(1))
        )),
        Map.entry(CLS_CONDITIONAL_ITEM_MODEL_PROPERTIES, List.of(
            Hook.tail(
                "bootstrap",
                "(Lnet/minecraft/core/WritableRegistry;)V",
                COMPONENT_NBT_PROPERTY, "onConditionalItemModelPropertiesBootstrap",
                "(Lnet/minecraft/core/WritableRegistry;)V",
                Arg.aload(0))
        )),
        Map.entry(CLS_SPRITE_SOURCES, List.of(
            Hook.tail(
                "bootstrap",
                "(Lnet/minecraft/core/WritableRegistry;)V",
                CONCENTRIC_RINGS_SOURCE, "onSpriteSourcesBootstrap",
                "(Lnet/minecraft/core/WritableRegistry;)V",
                Arg.aload(0))
        )),
        Map.entry(CLS_BLOCK_COLORS, List.of(
            Hook.tailFilterReturn(
                "createDefault",
                "()Lnet/minecraft/client/color/block/BlockColors;",
                BLOCK_TINTS_CLIENT, "onCreateDefault",
                "(Lnet/minecraft/client/color/block/BlockColors;)Lnet/minecraft/client/color/block/BlockColors;")
        )),
        Map.entry(CLS_CREATE_BUFFET_BIOME_LIST, List.of(
            Hook.redirectInvoke(
                "filterEntries",
                "(Ljava/lang/String;)V",
                InvokeMatch.first(
                    "net/minecraft/core/Registry",
                    "listElements",
                    "()Ljava/util/stream/Stream;"),
                BLOCK_POLISH, "filterBuffetBiomes",
                "(Lnet/minecraft/core/Registry;)Ljava/util/stream/Stream;")
        )),
        Map.entry(CLS_GUI, List.of(
            Hook.head("extractRenderState", "(Lnet/minecraft/client/DeltaTracker;ZZ)V",
                ITEM_TOOLTIPS, "onGuiExtractHead", "()V"),
            Hook.head("extractRenderState", "(Lnet/minecraft/client/DeltaTracker;ZZ)V",
                HUD_PHASES, "onGuiExtractDeltaHead", "(Lnet/minecraft/client/DeltaTracker;)V",
                Arg.aload(1)),
            Hook.tail("extractRenderState", "(Lnet/minecraft/client/DeltaTracker;ZZ)V",
                ADAPTER, "onGuiExtract", "(Lnet/minecraft/client/gui/Gui;ZZ)V",
                Arg.THIS, Arg.iload(2), Arg.iload(3)),
            Hook.exit("extractRenderState", "(Lnet/minecraft/client/DeltaTracker;ZZ)V",
                HUD_PHASES, "onGuiExtractDeltaExit", "()V")
        )),
        Map.entry(CLS_ITEM_STACK, List.of(
            // Synchronous HOOK_ITEM_TOOLTIP (lines, suppression, embedded components, image suppression).
            Hook.headOverrideRef(
                "getTooltipLines",
                "(Lnet/minecraft/world/item/Item$TooltipContext;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/TooltipFlag;)Ljava/util/List;",
                TOOLTIP_BRIDGE, "onGetTooltipLines",
                "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/Item$TooltipContext;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/TooltipFlag;)Ljava/util/List;",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.aload(3)),
            Hook.headOverrideRef(
                "getTooltipImage", "()Ljava/util/Optional;",
                TOOLTIP_BRIDGE, "onGetTooltipImage",
                "(Lnet/minecraft/world/item/ItemStack;)Ljava/util/Optional;",
                Arg.THIS),
            // Static MTTP translation-key lines go right after Item.appendHoverText (below item name).
            Hook.afterInvoke(
                "addDetailsToTooltip", DESC_ADD_DETAILS_TO_TOOLTIP,
                InvokeMatch.first(CLS_ITEM, "appendHoverText", DESC_APPEND_HOVER_TEXT),
                ITEM_TOOLTIPS, "onAfterAppendHoverText", DESC_ITEM_TOOLTIP_HOOK,
                Arg.THIS, Arg.aload(2), Arg.aload(4), Arg.aload(5)),
            // Dynamic per-frame lines go right before F3+H advanced durability / ID / component count.
            Hook.beforeInvoke(
                "addDetailsToTooltip", DESC_ADD_DETAILS_TO_TOOLTIP,
                InvokeMatch.first(CLS_TOOLTIP_FLAG, "isAdvanced", "()Z"),
                ITEM_TOOLTIPS, "onBeforeAdvancedTooltip", DESC_ITEM_TOOLTIP_HOOK,
                Arg.THIS, Arg.aload(2), Arg.aload(4), Arg.aload(5))
        )),
        Map.entry(CLS_HUD, List.of(
            Hook.tail("setOverlayMessage", "(Lnet/minecraft/network/chat/Component;Z)V",
                ADAPTER, "onHudOverlayMessage", "(Lnet/minecraft/network/chat/Component;)V",
                Arg.aload(1)),
            Hook.tail("setTitle", "(Lnet/minecraft/network/chat/Component;)V",
                ADAPTER, "onHudTitle", "(Lnet/minecraft/network/chat/Component;)V",
                Arg.aload(1)),
            Hook.tail("setSubtitle", "(Lnet/minecraft/network/chat/Component;)V",
                ADAPTER, "onHudSubtitle", "(Lnet/minecraft/network/chat/Component;)V",
                Arg.aload(1)),
            // Ui.set_chat_keep (#1638): redirect only Hud.onDisconnected; F3+D in KeyboardHandler stays vanilla.
            Hook.redirectInvoke("onDisconnected", "()V",
                InvokeMatch.first(CLS_CHAT_COMPONENT, "clearMessages", "(Z)V"),
                CHAT_POLICY, "onDisconnectClearMessages",
                "(Lnet/minecraft/client/gui/components/ChatComponent;Z)V"),
            Hook.tail("onDisconnected", "()V",
                ADAPTER, "onHudDisconnected", "()V"),
            Hook.headVeto("extractRenderState", DESC_TOAST_EXTRACT,
                HUD_PHASES, "shouldSuppressAllVanillaHud", "()Z"),
            Hook.headVeto("extractTitle", DESC_TOAST_EXTRACT,
                HUD_PHASES, "shouldSuppressTitles", "()Z"),
            Hook.headVeto("extractSelectedItemName", DESC_TOAST_EXTRACT,
                HUD_PHASES, "shouldSuppressHeldItemName", "()Z"),
            Hook.headVeto("extractOverlayMessage", DESC_TOAST_EXTRACT,
                HUD_PHASES, "shouldSuppressOverlayMessage", "()Z"),
            Hook.headVeto("extractChat", DESC_TOAST_EXTRACT,
                HUD_PHASES, "shouldSuppressChat", "()Z"),
            Hook.head("extractRenderState", DESC_TOAST_EXTRACT,
                HUD_PHASES, "onHudExtractHead",
                "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.tail("extractRenderState", DESC_TOAST_EXTRACT,
                HUD_PHASES, "onHudExtractTail",
                "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.headVeto("extractItemHotbar", DESC_TOAST_EXTRACT,
                HUD_PHASES, "onHotbarHead",
                "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.tail("extractItemHotbar", DESC_TOAST_EXTRACT,
                HUD_PHASES, "onHotbarTail",
                "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.tail("extractHotbarAndDecorations", DESC_TOAST_EXTRACT,
                HUD_PHASES, "onHotbarDecorationsTail",
                "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
                Arg.THIS, Arg.aload(1)),
            // Per-bar HEAD_VETO hooks always fire PHASE_PRE_* and, when suppressed, also fire
            // PHASE_POST_* before returning early so replacement HUD mods still run both phases
            // without shifting extractPlayerHealth's armor or air-bubble Y offsets.
            Hook.headVeto("extractArmor",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;IIII)V",
                HUD_PHASES, "onArmorHead",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;IIII)Z",
                Arg.aload(0), Arg.aload(1), Arg.iload(2), Arg.iload(3), Arg.iload(4), Arg.iload(5)),
            Hook.tail("extractArmor",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;IIII)V",
                HUD_PHASES, "onArmorTail",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;IIII)V",
                Arg.aload(0), Arg.aload(1), Arg.iload(2), Arg.iload(3), Arg.iload(4), Arg.iload(5)),
            Hook.exit("extractArmor",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;IIII)V",
                HUD_PHASES, "onArmorExit", DESC_TOAST_EXTRACT,
                Arg.aload(0)),
            // Ui.set_heart_blink (#1657): filter the top-of-stack trailing boolean blinking arg
            // right before Hud.extractHearts inside Hud.extractPlayerHealth (+0 target classes).
            Hook.beforeInvoke("extractPlayerHealth", DESC_TOAST_EXTRACT,
                InvokeMatch.first(CLS_HUD, "extractHearts",
                    "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;IIIIFIIIZ)V"),
                HUD_PHASES, "filterHeartBlink", "(Z)Z"),
            Hook.headVeto("extractHearts",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;IIIIFIIIZ)V",
                HUD_PHASES, "onHeartsHead",
                "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;IIIIFIIIZ)Z",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.iload(3), Arg.iload(4), Arg.iload(5),
                Arg.iload(6), Arg.fload(7), Arg.iload(8), Arg.iload(9), Arg.iload(10), Arg.iload(11)),
            Hook.tail("extractHearts",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;IIIIFIIIZ)V",
                HUD_PHASES, "onHeartsTail",
                "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;IIIIFIIIZ)V",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.iload(3), Arg.iload(4), Arg.iload(5),
                Arg.iload(6), Arg.fload(7), Arg.iload(8), Arg.iload(9), Arg.iload(10), Arg.iload(11)),
            Hook.headVeto("extractFood",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;II)V",
                HUD_PHASES, "onFoodHead",
                "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;II)Z",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.iload(3), Arg.iload(4)),
            Hook.redirectInvoke("extractFood",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;II)V",
                InvokeMatch.first(CLS_FOOD_DATA, "getFoodLevel", "()I"),
                SERVER_POLICY, "hudFoodLevel",
                "(Lnet/minecraft/world/food/FoodData;Lnet/minecraft/world/entity/player/Player;)I",
                Arg.aload(2)),
            Hook.tail("extractFood",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;II)V",
                HUD_PHASES, "onFoodTail",
                "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;II)V",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.iload(3), Arg.iload(4)),
            Hook.headVeto("extractAirBubbles",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;III)V",
                HUD_PHASES, "onAirHead",
                "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;III)Z",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.iload(3), Arg.iload(4), Arg.iload(5)),
            Hook.tail("extractAirBubbles",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;III)V",
                HUD_PHASES, "onAirTail",
                "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;III)V",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.iload(3), Arg.iload(4), Arg.iload(5)),
            Hook.headVeto("extractVehicleHealth", DESC_TOAST_EXTRACT,
                HUD_PHASES, "shouldSuppressVehicleHealth", "()Z"),
            Hook.redirectInvoke("extractHotbarAndDecorations", DESC_TOAST_EXTRACT,
                InvokeMatch.first(CLS_CONTEXTUAL_BAR, "extractBackground", DESC_TOAST_EXTRACT),
                HUD_PHASES, "extractContextualBarBackground",
                "(Lnet/minecraft/client/gui/contextualbar/ContextualBar;Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V"),
            Hook.redirectInvoke("extractHotbarAndDecorations", DESC_TOAST_EXTRACT,
                InvokeMatch.first(CLS_CONTEXTUAL_BAR, "extractExperienceLevel",
                    "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/Font;I)V"),
                HUD_PHASES, "extractExperienceLevel",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/Font;I)V"),
            Hook.redirectInvoke("extractHotbarAndDecorations", DESC_TOAST_EXTRACT,
                InvokeMatch.first(CLS_CONTEXTUAL_BAR, "extractRenderState", DESC_TOAST_EXTRACT),
                HUD_PHASES, "extractContextualBarRenderState",
                "(Lnet/minecraft/client/gui/contextualbar/ContextualBar;Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V"),
            Hook.redirectInvoke("extractCrosshair", DESC_TOAST_EXTRACT,
                InvokeMatch.first(
                    "net/minecraft/client/gui/GuiGraphicsExtractor",
                    "blitSprite",
                    "(Lnet/minecraft/client/gui/GuiPipeline;Lnet/minecraft/resources/Identifier;IIII)V"),
                HUD_PHASES, "blitCrosshairSprite",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/GuiPipeline;Lnet/minecraft/resources/Identifier;IIII)V"),
            Hook.redirectInvoke("extractCrosshair", DESC_TOAST_EXTRACT,
                InvokeMatch.first(CLS_OPTION_INSTANCE, "get", "()Ljava/lang/Object;"),
                HUD_PHASES, "getHudAttackIndicator",
                "(Lnet/minecraft/client/OptionInstance;)Ljava/lang/Object;"),
            // Ui.set_hotbar_selection_offset (#1682): shift only HOTBAR_SELECTION_SPRITE (ordinal 1).
            Hook.redirectInvoke("extractItemHotbar", DESC_TOAST_EXTRACT,
                new InvokeMatch(
                    CLS_GUI_GRAPHICS_EXTRACTOR,
                    "blitSprite",
                    "(Lnet/minecraft/client/gui/GuiPipeline;Lnet/minecraft/resources/Identifier;IIII)V",
                    1),
                SCREEN_OFFSET, "blitHotbarSelectionSprite",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/GuiPipeline;Lnet/minecraft/resources/Identifier;IIII)V"),
            Hook.redirectInvoke("extractItemHotbar", DESC_TOAST_EXTRACT,
                InvokeMatch.first(CLS_OPTION_INSTANCE, "get", "()Ljava/lang/Object;"),
                HUD_PHASES, "getHudAttackIndicator",
                "(Lnet/minecraft/client/OptionInstance;)Ljava/lang/Object;"),
            Hook.redirectInvoke("extractSlot",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IILnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;I)V",
                InvokeMatch.first(CLS_GUI_GRAPHICS_EXTRACTOR, "item",
                    "(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/ItemStack;III)V"),
                SLOT_TINT, "drawHudSlotItem",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/ItemStack;III)V"),
            Hook.head("extractDebugOverlay", DESC_TOAST_EXTRACT,
                HUD_PHASES, "onDebugHead",
                "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.tail("extractDebugOverlay", DESC_TOAST_EXTRACT,
                HUD_PHASES, "onDebugTail",
                "(Lnet/minecraft/client/gui/Hud;Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.headVeto("displayScoreboardSidebar",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/scores/Objective;)V",
                HUD_PHASES, "shouldSuppressSidebar", "()Z"),
            Hook.redirectInvoke("displayScoreboardSidebar",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/scores/Objective;)V",
                InvokeMatch.all(
                    "net/minecraft/client/gui/GuiGraphicsExtractor",
                    "text",
                    "(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;IIIZ)V"),
                HUD_PHASES, "drawSidebarText",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;IIIZ)V"),
            Hook.headVeto("extractTextureOverlay",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/resources/Identifier;F)V",
                HUD_PHASES, "shouldSuppressTextureOverlay", "()Z"),
            Hook.headVeto("extractCrosshair", DESC_TOAST_EXTRACT,
                HUD_PHASES, "shouldSuppressCrosshair", "()Z"),
            Hook.headVeto("extractHotbarAndDecorations", DESC_TOAST_EXTRACT,
                HUD_PHASES, "shouldSuppressHotbar", "()Z"),
            Hook.headVeto("extractEffects", DESC_TOAST_EXTRACT,
                HUD_PHASES, "shouldSuppressEffects", "()Z"),
            Hook.head("extractEffects", DESC_TOAST_EXTRACT,
                HUD_PHASES, "onEffectsExtractHead", DESC_TOAST_EXTRACT,
                Arg.aload(1)),
            Hook.exit("extractEffects", DESC_TOAST_EXTRACT,
                HUD_PHASES, "onEffectsExtractExit", DESC_TOAST_EXTRACT,
                Arg.aload(1))
        )),
        Map.entry(CLS_CHEST_RENDERER, List.of(
            Hook.redirectInvoke(
                "submit",
                "(Lnet/minecraft/client/renderer/blockentity/state/ChestRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
                InvokeMatch.first(
                    "net/minecraft/client/renderer/Sheets",
                    "chooseSprite",
                    "(Lnet/minecraft/client/renderer/blockentity/state/ChestRenderState$ChestMaterialType;Lnet/minecraft/world/level/block/state/properties/ChestType;)Lnet/minecraft/client/resources/model/sprite/SpriteId;"),
                CHESTS_CLIENT, "chooseChestSprite",
                "(Lnet/minecraft/client/renderer/blockentity/state/ChestRenderState$ChestMaterialType;Lnet/minecraft/world/level/block/state/properties/ChestType;Lnet/minecraft/client/renderer/blockentity/state/ChestRenderState;)Lnet/minecraft/client/resources/model/sprite/SpriteId;",
                Arg.aload(1))
        )),
        Map.entry(CLS_SHULKER_BOX_RENDERER, List.of(
            Hook.headVeto(
                "submit",
                "(Lnet/minecraft/client/renderer/blockentity/state/ShulkerBoxRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
                CHESTS_CLIENT, "submitCustomShulkerBox",
                "(Lnet/minecraft/client/renderer/blockentity/ShulkerBoxRenderer;Lnet/minecraft/client/renderer/blockentity/state/ShulkerBoxRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;)Z",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.aload(3))
        )),
        Map.entry(CLS_SKULL_BLOCK_RENDERER, List.of(
            Hook.headOverrideRef(
                "createModel",
                "(Lnet/minecraft/client/model/geom/EntityModelSet;Lnet/minecraft/world/level/block/SkullBlock$Type;)Lnet/minecraft/client/model/object/skull/SkullModelBase;",
                SKULLS_CLIENT, "createModel",
                "(Lnet/minecraft/client/model/geom/EntityModelSet;Lnet/minecraft/world/level/block/SkullBlock$Type;)Lnet/minecraft/client/model/object/skull/SkullModelBase;",
                Arg.aload(0), Arg.aload(1)),
            Hook.headOverrideRef(
                "getSkullRenderType",
                "(Lnet/minecraft/world/level/block/SkullBlock$Type;Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/rendertype/RenderType;",
                SKULLS_CLIENT, "getSkullRenderType",
                "(Lnet/minecraft/world/level/block/SkullBlock$Type;Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/rendertype/RenderType;",
                Arg.aload(0), Arg.aload(1)),
            Hook.tail(
                "submitSkull",
                "(FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/client/model/object/skull/SkullModelBase;Lnet/minecraft/client/renderer/rendertype/RenderType;ILnet/minecraft/client/renderer/feature/ModelFeatureRenderer$CrumblingOverlay;)V",
                SKULLS_CLIENT, "onSubmitSkullTail",
                "(FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/client/model/object/skull/SkullModelBase;)V",
                Arg.fload(0), Arg.aload(1), Arg.aload(2), Arg.iload(3), Arg.aload(4))
        )),
        Map.entry(CLS_CHAT_LISTENER, List.of(
            // Bracket showMessageToPlayer so ChatComponent.logChatMessage receives the sender UUID
            // only when a player chat message passes blocking, trust, and ChatAbilities checks.
            Hook.head(
                "showMessageToPlayer",
                "(Lnet/minecraft/network/chat/ChatType$Bound;Lnet/minecraft/network/chat/PlayerChatMessage;Lnet/minecraft/network/chat/Component;Lcom/mojang/authlib/GameProfile;ZLjava/time/Instant;)Z",
                ADAPTER, "onChatPlayerBegin", "(Lnet/minecraft/network/chat/PlayerChatMessage;)V",
                Arg.aload(2)),
            Hook.tail(
                "showMessageToPlayer",
                "(Lnet/minecraft/network/chat/ChatType$Bound;Lnet/minecraft/network/chat/PlayerChatMessage;Lnet/minecraft/network/chat/Component;Lcom/mojang/authlib/GameProfile;ZLjava/time/Instant;)Z",
                ADAPTER, "onChatPlayerEnd", "()V")
        )),
        Map.entry(CLS_CHAT_COMPONENT, List.of(
            // logChatMessage runs inside addMessage strictly after visibleMessageFilter passes.
            Hook.head("logChatMessage", "(Lnet/minecraft/client/multiplayer/chat/GuiMessage;)V",
                ADAPTER, "onChatMessageDisplayed", "(Lnet/minecraft/client/multiplayer/chat/GuiMessage;)V",
                Arg.aload(1)),
            // Drops hidden-message tracking and restores vanilla's filter on F3+D and disconnect.
            Hook.tail("clearMessages", "(Z)V",
                ADAPTER, "onChatMessagesCleared", "()V"),
            // Ui.chat_line_decorate / Ui.chat_line_hide (#1713): wrap or omit display lines only
            // inside addMessageToDisplayQueue, leaving the original GuiMessage & allMessages intact.
            Hook.redirectInvoke(
                "addMessageToDisplayQueue",
                "(Lnet/minecraft/client/multiplayer/chat/GuiMessage;)V",
                InvokeMatch.first(
                    "net/minecraft/client/multiplayer/chat/GuiMessage",
                    "splitLines",
                    "(Lnet/minecraft/client/gui/Font;I)Ljava/util/List;"),
                CHAT_POLICY, "splitDisplayLines",
                "(Lnet/minecraft/client/multiplayer/chat/GuiMessage;Lnet/minecraft/client/gui/Font;I)Ljava/util/List;"),
            // Ui.chat_line_decorate / Ui.chat_line_hide (#1713): coalesce refreshTrimmedMessages()
            // to at most once per frame before ChatComponent.extractRenderState reads trimmedMessages.
            Hook.head(
                "extractRenderState",
                "(Lnet/minecraft/client/gui/components/ChatComponent$ChatGraphicsAccess;IILnet/minecraft/client/gui/components/ChatComponent$DisplayMode;)V",
                CHAT_POLICY, "flushDisplayIfDirty",
                "(Lnet/minecraft/client/gui/components/ChatComponent;)V",
                Arg.aload(0)),
            // Applies HUD_INSET_CHAT before vanilla scales the shared ChatGraphicsAccess pose so
            // rendered chat lines (background + focused), hover tooltips/tags, and click hit-testing
            // (captureClickableText) shift together while ChatScreen's input box stays in place.
            Hook.beforeInvoke(
                "extractRenderState",
                "(Lnet/minecraft/client/gui/components/ChatComponent$ChatGraphicsAccess;IILnet/minecraft/client/gui/components/ChatComponent$DisplayMode;)V",
                InvokeMatch.first(
                    "net/minecraft/client/gui/components/ChatComponent$ChatGraphicsAccess",
                    "updatePose",
                    "(Ljava/util/function/Consumer;)V"),
                HUD_PHASES, "onChatBeforeUpdatePose",
                "(Lnet/minecraft/client/gui/components/ChatComponent$ChatGraphicsAccess;)V",
                Arg.aload(1))
        )),
        // Ui.set_chat_line_style (#1678): hide GuiMessageTag colored bar and icon when
        // CHAT_LINE_HIDE_INDICATOR is set, leaving message text, hover, and clicks intact.
        Map.entry(CLS_CHAT_COMPONENT_LINE_CONSUMER, List.of(
            Hook.redirectInvoke(
                "accept",
                "(Lnet/minecraft/client/multiplayer/chat/GuiMessage$Line;IF)V",
                InvokeMatch.first(
                    "net/minecraft/client/multiplayer/chat/GuiMessage$Line",
                    "tag",
                    "()Lnet/minecraft/client/multiplayer/chat/GuiMessageTag;"),
                CHAT_POLICY, "filterLineTag",
                "(Lnet/minecraft/client/multiplayer/chat/GuiMessage$Line;)Lnet/minecraft/client/multiplayer/chat/GuiMessageTag;")
        )),
        // Audio.music_disc_playing (#1653): track active jukebox disc SoundInstances (not note blocks).
        Map.entry(CLS_LEVEL_EVENT_HANDLER, List.of(
            Hook.tail("playJukeboxSong",
                "(Lnet/minecraft/core/Holder;Lnet/minecraft/core/BlockPos;)V",
                CLIENT_VOICES, "onJukeboxSongPlayed",
                "(Ljava/util/Map;Lnet/minecraft/core/BlockPos;)V",
                Arg.field(CLS_LEVEL_EVENT_HANDLER, "playingJukeboxSongs", "Ljava/util/Map;"),
                Arg.aload(2)),
            Hook.head("stopJukeboxSong",
                "(Lnet/minecraft/core/BlockPos;)V",
                CLIENT_VOICES, "onJukeboxSongStopped",
                "(Lnet/minecraft/core/BlockPos;)V",
                Arg.aload(1))
        )),
        Map.entry(CLS_BOSS_HEALTH_OVERLAY, List.of(
            Hook.tail("update", "(Lnet/minecraft/network/protocol/game/ClientboundBossEventPacket;)V",
                ADAPTER, "onBossOverlayUpdate", "(Lnet/minecraft/network/protocol/game/ClientboundBossEventPacket;)V",
                Arg.aload(1)),
            Hook.tail("reset", "()V",
                ADAPTER, "onBossOverlayReset", "()V"),
            Hook.headVeto("extractRenderState", DESC_TOAST_EXTRACT,
                HUD_PHASES, "shouldSuppressBossbar", "()Z"),
            Hook.head("extractRenderState", DESC_TOAST_EXTRACT,
                HUD_PHASES, "onBossbarExtractHead", DESC_TOAST_EXTRACT,
                Arg.aload(1)),
            Hook.exit("extractRenderState", DESC_TOAST_EXTRACT,
                HUD_PHASES, "onBossbarExtractExit", DESC_TOAST_EXTRACT,
                Arg.aload(1))
        )),
        Map.entry(CLS_SUBTITLE_OVERLAY, List.of(
            Hook.head("extractRenderState", DESC_TOAST_EXTRACT,
                HUD_PHASES, "onSubtitlesExtractHead", DESC_TOAST_EXTRACT,
                Arg.aload(1)),
            Hook.exit("extractRenderState", DESC_TOAST_EXTRACT,
                HUD_PHASES, "onSubtitlesExtractExit", DESC_TOAST_EXTRACT,
                Arg.aload(1))
        )),
        // In 26.4.1 LoadingOverlay completes reloads in tick() and clears itself in update(), so
        // vetoing extractRenderState skips only drawing and cannot stall setOverlay(null).
        Map.entry(CLS_LOADING_OVERLAY, List.of(
            Hook.headVeto("extractRenderState", DESC_TOAST_EXTRACT,
                HUD_PHASES, "shouldSuppressOverlay", "()Z"),
            Hook.tail("tick", "()V",
                SCREEN_HOOKS, "onLoadingOverlayTick",
                "(Lnet/minecraft/client/gui/screens/LoadingOverlay;ZJ)V",
                Arg.THIS,
                Arg.field(CLS_LOADING_OVERLAY, "fadeIn", "Z"),
                Arg.field(CLS_LOADING_OVERLAY, "fadeOutStart", "J"))
        )),
        Map.entry(CLS_EFFECTS_IN_INVENTORY, List.of(
            Hook.headVeto("extractRenderState", DESC_TOAST_EXTRACT,
                HUD_PHASES, "shouldSuppressInventoryEffects", "()Z")
        )),
        Map.entry(CLS_RECIPE_BOOK_COMPONENT, List.of(
            Hook.headVeto("toggleVisibility", "()V",
                EMI_MENU, "onRecipeBookToggle",
                "(Lnet/minecraft/client/gui/screens/recipebook/RecipeBookComponent;)Z",
                Arg.THIS)
        )),
        Map.entry(CLS_DEBUG_SCREEN_ENTRY_LIST, List.of(
            Hook.headVeto("isCurrentlyEnabled", "(Lnet/minecraft/resources/ResourceKey;)Z",
                HUD_PHASES, "shouldSuppressDebugEntry", "(Lnet/minecraft/resources/ResourceKey;)Z",
                Arg.aload(1)),
            Hook.head("rebuildCurrentList", "()V",
                DEBUG_SCREEN, "onBeforeRebuildEntryList", "(Ljava/util/Map;)V",
                Arg.field(CLS_DEBUG_SCREEN_ENTRY_LIST, "allStatuses", "Ljava/util/Map;"))
        )),
        // Gpu.set_name_tag_style (#1752): name-tag-only background opacity and NORMAL-pass drop shadow.
        Map.entry(CLS_SUBMIT_NODE_COLLECTION, List.of(
            Hook.redirectInvoke(
                "submitNameTag",
                "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/world/phys/Vec3;ILnet/minecraft/network/chat/Component;ZILnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
                InvokeMatch.first(
                    "net/minecraft/client/renderer/state/OptionsRenderState",
                    "getBackgroundOpacity",
                    "(F)F"),
                ENTITY_GLOW, "filterNameTagBackgroundOpacity",
                "(Lnet/minecraft/client/renderer/state/OptionsRenderState;F)F"),
            Hook.redirectInvoke(
                "submitNameTag",
                "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/world/phys/Vec3;ILnet/minecraft/network/chat/Component;ZILnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
                InvokeMatch.all(
                    CLS_SUBMIT_NODE_COLLECTION,
                    "nameTag",
                    "(Lorg/joml/Matrix4f;FFLnet/minecraft/util/FormattedCharSequence;IIILnet/minecraft/client/gui/Font$DisplayMode;)Lnet/minecraft/client/renderer/feature/TextFeatureRenderer$Submit;"),
                ENTITY_GLOW, "createNameTagSubmit",
                "(Lorg/joml/Matrix4f;FFLnet/minecraft/util/FormattedCharSequence;IIILnet/minecraft/client/gui/Font$DisplayMode;)Lnet/minecraft/client/renderer/feature/TextFeatureRenderer$Submit;")
        )),
        Map.entry(CLS_SCREEN_EFFECT_RENDERER, List.of(
            Hook.headVeto(
                "submitFire",
                "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;)V",
                CAMERA_OPS, "onSubmitFire",
                "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;)Z",
                Arg.aload(0), Arg.aload(1), Arg.aload(2))
        )),
        Map.entry(CLS_ENTITY_HITBOX_DEBUG_RENDERER, List.of(
            Hook.headVeto(
                "emitGizmos",
                "(DDDLnet/minecraft/util/debug/DebugValueAccess;Lnet/minecraft/client/renderer/culling/Frustum;F)V",
                ENTITY_GLOW, "shouldSuppressEntityHitboxes", "()Z")
        )),
        Map.entry(CLS_DEBUG_SCREEN_OVERLAY, List.of(
            Hook.tail("<init>", "(Lnet/minecraft/client/Minecraft;)V",
                DEBUG_SCREEN, "onDebugOverlayReset", "()V"),
            Hook.tail("reset", "()V",
                DEBUG_SCREEN, "onDebugOverlayReset", "()V"),
            Hook.redirectInvoke(
                "extractRenderState",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
                InvokeMatch.first(
                    "net/minecraft/client/gui/components/debug/DebugScreenEntry",
                    "display",
                    "(Lnet/minecraft/client/gui/components/debug/DebugScreenDisplayer;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/world/level/chunk/LevelChunk;)V"),
                DEBUG_SCREEN, "onDebugEntryDisplay",
                "(Lnet/minecraft/client/gui/components/debug/DebugScreenEntry;Lnet/minecraft/client/gui/components/debug/DebugScreenDisplayer;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/resources/ResourceKey;)V",
                Arg.aload(12))
        )),
        Map.entry(CLS_DEBUG_COLUMN, List.of(
            Hook.headVeto("add",
                "(Lnet/minecraft/client/gui/components/debug/DebugGroupContents;Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/Font;I)V",
                DEBUG_SCREEN, "shouldSuppressDebugColumnAdd",
                "(Lnet/minecraft/client/gui/components/debug/DebugGroupContents;)Z",
                Arg.aload(1))
        )),
        Map.entry(CLS_DEBUG_SCREEN_ENTRIES, List.of(
            Hook.tail("bootstrap", "(Lnet/minecraft/core/WritableRegistry;)V",
                DEBUG_SCREEN, "onDebugEntriesBootstrap", "(Lnet/minecraft/core/WritableRegistry;)V",
                Arg.aload(0))
        )),
        Map.entry(CLS_KEYBOARD, List.of(
            Hook.headVeto("keyPress", "(JILnet/minecraft/client/input/KeyEvent;)V",
                ADAPTER, "onKeyPress", "(JILnet/minecraft/client/input/KeyEvent;)Z",
                Arg.lload(1), Arg.iload(3), Arg.aload(4)),
            Hook.headVeto("charTyped", "(JLnet/minecraft/client/input/CharacterEvent;)V",
                ADAPTER, "onCharTyped", "(JLnet/minecraft/client/input/CharacterEvent;)Z",
                Arg.lload(1), Arg.aload(3)),
            Hook.headVeto("handleDebugKeys", "(Lnet/minecraft/client/input/KeyEvent;)Z",
                DEBUG_SCREEN, "onDebugKey", "(Lnet/minecraft/client/input/KeyEvent;)Z",
                false, true,
                Arg.aload(1))
        )),
        Map.entry(CLS_MOUSE, List.of(
            Hook.redirectInvoke("turnPlayer", "(D)V",
                InvokeMatch.first(CLS_LOCAL_PLAYER, "turn", "(DD)V"),
                DETACHED_CAM, "onMouseTurnPlayer",
                "(Lnet/minecraft/client/player/LocalPlayer;DD)V"),
            Hook.headVeto("onButton", "(JLnet/minecraft/client/input/MouseButtonInfo;I)V",
                ADAPTER, "onMouseButton", "(JLnet/minecraft/client/input/MouseButtonInfo;I)Z",
                Arg.lload(1), Arg.aload(3), Arg.iload(4)),
            Hook.headVeto("onScroll", "(JDD)V",
                ADAPTER, "onMouseScroll", "(JDD)Z",
                Arg.lload(1), Arg.dload(3), Arg.dload(5)),
            Hook.head("onMove", "(JDDDD)V",
                ADAPTER, "onMouseMove", "(JDDDD)V",
                Arg.lload(1), Arg.dload(3), Arg.dload(5), Arg.dload(7), Arg.dload(9)),
            Hook.redirectInvoke("onButton", "(JLnet/minecraft/client/input/MouseButtonInfo;I)V",
                InvokeMatch.first(CLS_SCREEN, "mouseClicked", "(Lnet/minecraft/client/input/MouseButtonEvent;Z)Z"),
                CONTAINER_SCREEN, "onScreenMouseClicked",
                "(Lnet/minecraft/client/gui/screens/Screen;Lnet/minecraft/client/input/MouseButtonEvent;Z)Z"),
            Hook.redirectInvoke("onButton", "(JLnet/minecraft/client/input/MouseButtonInfo;I)V",
                InvokeMatch.first(CLS_SCREEN, "mouseReleased", "(Lnet/minecraft/client/input/MouseButtonEvent;)Z"),
                CONTAINER_SCREEN, "onScreenMouseReleased",
                "(Lnet/minecraft/client/gui/screens/Screen;Lnet/minecraft/client/input/MouseButtonEvent;)Z"),
            Hook.redirectInvoke("handleAccumulatedMovement", "()V",
                InvokeMatch.first(CLS_SCREEN, "mouseMoved", "(DD)V"),
                SCREEN_OFFSET, "onScreenMouseMoved",
                "(Lnet/minecraft/client/gui/screens/Screen;DD)V"),
            Hook.redirectInvoke("handleAccumulatedMovement", "()V",
                InvokeMatch.first(CLS_SCREEN, "mouseDragged", "(Lnet/minecraft/client/input/MouseButtonEvent;DD)Z"),
                CONTAINER_SCREEN, "onScreenMouseDragged",
                "(Lnet/minecraft/client/gui/screens/Screen;Lnet/minecraft/client/input/MouseButtonEvent;DD)Z"),
            Hook.redirectInvoke("onScroll", "(JDD)V",
                InvokeMatch.first(CLS_SCREEN, "mouseScrolled", "(DDDD)Z"),
                CONTAINER_SCREEN, "onScreenMouseScrolled",
                "(Lnet/minecraft/client/gui/screens/Screen;DDDD)Z")
        )),
        Map.entry(CLS_CLIENT_COMMON_NET, List.of(
            Hook.tail("send", "(Lnet/minecraft/network/protocol/Packet;)V",
                CLIENT_PROTOCOL, "onSend",
                "(Lnet/minecraft/client/multiplayer/ClientCommonPacketListenerImpl;Lnet/minecraft/network/protocol/Packet;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.tail(
                "<init>",
                "(Lnet/minecraft/client/Minecraft;Lnet/minecraft/network/Connection;Lnet/minecraft/client/multiplayer/CommonListenerCookie;)V",
                PACK_SYNC_CLIENT, "onClientListenerInit",
                "(Lnet/minecraft/client/multiplayer/ClientCommonPacketListenerImpl;Lnet/minecraft/network/Connection;Lnet/minecraft/client/multiplayer/ServerData;)V",
                Arg.THIS,
                Arg.field(CLS_CLIENT_COMMON_NET, "connection", "Lnet/minecraft/network/Connection;"),
                Arg.field(CLS_CLIENT_COMMON_NET, "serverData", "Lnet/minecraft/client/multiplayer/ServerData;")),
            Hook.headVeto(
                "handleCustomPayload",
                "(Lnet/minecraft/network/protocol/common/ClientboundCustomPayloadPacket;)V",
                ADAPTER, "onClientCustomPayload",
                "(Lnet/minecraft/client/multiplayer/ClientCommonPacketListenerImpl;Lnet/minecraft/network/protocol/common/ClientboundCustomPayloadPacket;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.head(
                "onDisconnect",
                "(Lnet/minecraft/network/DisconnectionDetails;)V",
                PACK_SYNC_CLIENT, "onClientListenerDisconnect",
                "(Lnet/minecraft/client/multiplayer/ClientCommonPacketListenerImpl;Z)V",
                Arg.THIS,
                Arg.field(CLS_CLIENT_COMMON_NET, "isTransferring", "Z")),
            Hook.beforeInvoke(
                "handleTransfer",
                "(Lnet/minecraft/network/protocol/common/ClientboundTransferPacket;)V",
                InvokeMatch.first("net/minecraft/client/gui/screens/ConnectScreen", "startConnecting", null),
                PACK_SYNC_CLIENT, "onClientTransferConnecting",
                "(Lnet/minecraft/network/protocol/common/ClientboundTransferPacket;Z)V",
                Arg.aload(1), Arg.iconst(1)),
            Hook.afterInvoke(
                "handleTransfer",
                "(Lnet/minecraft/network/protocol/common/ClientboundTransferPacket;)V",
                InvokeMatch.first("net/minecraft/client/gui/screens/ConnectScreen", "startConnecting", null),
                PACK_SYNC_CLIENT, "onClientTransferConnecting",
                "(Lnet/minecraft/network/protocol/common/ClientboundTransferPacket;Z)V",
                Arg.aload(1), Arg.iconst(0))
        )),
        Map.entry(CLS_CLIENT_CONFIG_NET, List.of(
            Hook.head(
                "handleSelectKnownPacks",
                "(Lnet/minecraft/network/protocol/configuration/ClientboundSelectKnownPacks;)V",
                PACK_SYNC_CLIENT, "onClientConfigSelectKnownPacks",
                "(Lnet/minecraft/client/multiplayer/ClientConfigurationPacketListenerImpl;)V",
                Arg.THIS)
        )),
        Map.entry(CLS_CLIENT_PACKET_LISTENER, List.of(
            Hook.tail("handleSetHeldSlot", "(Lnet/minecraft/network/protocol/game/ClientboundSetHeldSlotPacket;)V",
                CLIENT_PROTOCOL, "onSetHeldSlot",
                "(Lnet/minecraft/client/multiplayer/ClientPacketListener;Lnet/minecraft/network/protocol/game/ClientboundSetHeldSlotPacket;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.headVeto(
                "sendCommand", "(Ljava/lang/String;)V",
                ADAPTER, "onClientSendCommand", "(Ljava/lang/String;)Z",
                Arg.aload(1)),
            Hook.tail(
                "handleUpdateTags",
                "(Lnet/minecraft/network/protocol/common/ClientboundUpdateTagsPacket;)V",
                ADAPTER, "onClientTagsUpdated", "()V"),
            Hook.tail(
                "handlePlayerInfoUpdate",
                "(Lnet/minecraft/network/protocol/game/ClientboundPlayerInfoUpdatePacket;)V",
                ADAPTER, "onPlayerTabChanged", "()V"),
            Hook.tail(
                "handlePlayerInfoRemove",
                "(Lnet/minecraft/network/protocol/game/ClientboundPlayerInfoRemovePacket;)V",
                ADAPTER, "onPlayerTabChanged", "()V"),
            Hook.tail(
                "handleSetPlayerTeamPacket",
                "(Lnet/minecraft/network/protocol/game/ClientboundSetPlayerTeamPacket;)V",
                ADAPTER, "onPlayerTabChanged", "()V"),
            Hook.tail(
                "handleAddObjective",
                "(Lnet/minecraft/network/protocol/game/ClientboundSetObjectivePacket;)V",
                ADAPTER, "onClientScoreboardChanged", "()V"),
            Hook.tail(
                "handleSetScore",
                "(Lnet/minecraft/network/protocol/game/ClientboundSetScorePacket;)V",
                ADAPTER, "onClientScoreboardChanged", "()V"),
            Hook.tail(
                "handleResetScore",
                "(Lnet/minecraft/network/protocol/game/ClientboundResetScorePacket;)V",
                ADAPTER, "onClientScoreboardChanged", "()V"),
            Hook.tail(
                "handleSetDisplayObjective",
                "(Lnet/minecraft/network/protocol/game/ClientboundSetDisplayObjectivePacket;)V",
                ADAPTER, "onClientScoreboardChanged", "()V"),
            Hook.tail(
                "handleTabListCustomisation",
                "(Lnet/minecraft/network/protocol/game/ClientboundTabListPacket;)V",
                ADAPTER, "onPlayerTabText",
                "(Lnet/minecraft/network/protocol/game/ClientboundTabListPacket;)V",
                Arg.aload(1)),
            Hook.tail(
                "handleLogin",
                "(Lnet/minecraft/network/protocol/game/ClientboundLoginPacket;)V",
                WORLD_IDENTITY_CLIENT, "onClientLogin",
                "(Lnet/minecraft/client/multiplayer/ClientPacketListener;Lnet/minecraft/network/protocol/game/ClientboundLoginPacket;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.head("handleMovePlayer",
                "(Lnet/minecraft/network/protocol/game/ClientboundPlayerPositionPacket;)V",
                DETACHED_CAM, "onServerMoveHead", "()V"),
            Hook.exit("handleMovePlayer",
                "(Lnet/minecraft/network/protocol/game/ClientboundPlayerPositionPacket;)V",
                DETACHED_CAM, "onServerMoveExit", "()V"),
            Hook.tail(
                "handleRespawn",
                "(Lnet/minecraft/network/protocol/game/ClientboundRespawnPacket;)V",
                WORLD_IDENTITY_CLIENT, "onClientRespawn",
                "(Lnet/minecraft/client/multiplayer/ClientPacketListener;Lnet/minecraft/network/protocol/game/ClientboundRespawnPacket;)V",
                Arg.THIS, Arg.aload(1)),
            // Record client entity status events (e.g. totem pop = 35) once on the client thread.
            Hook.afterInvoke(
                "handleEntityEvent",
                "(Lnet/minecraft/network/protocol/game/ClientboundEntityEventPacket;)V",
                InvokeMatch.first(
                    "net/minecraft/network/protocol/PacketUtils",
                    "ensureRunningOnSameThread",
                    "(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V"),
                CLIENT_PARTICLES, "onClientEntityEvent",
                "(Lnet/minecraft/client/multiplayer/ClientPacketListener;Lnet/minecraft/network/protocol/game/ClientboundEntityEventPacket;)V",
                Arg.THIS, Arg.aload(1)),
            // Record server-sent positioned and entity-bound sound packets once on the client thread.
            Hook.afterInvoke(
                "handleSoundEvent",
                "(Lnet/minecraft/network/protocol/game/ClientboundSoundPacket;)V",
                InvokeMatch.first(
                    "net/minecraft/network/protocol/PacketUtils",
                    "ensureRunningOnSameThread",
                    "(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V"),
                CLIENT_PARTICLES, "onClientSoundEvent",
                "(Lnet/minecraft/client/multiplayer/ClientPacketListener;Lnet/minecraft/network/protocol/game/ClientboundSoundPacket;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.afterInvoke(
                "handleSoundEntityEvent",
                "(Lnet/minecraft/network/protocol/game/ClientboundSoundEntityPacket;)V",
                InvokeMatch.first(
                    "net/minecraft/network/protocol/PacketUtils",
                    "ensureRunningOnSameThread",
                    "(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V"),
                CLIENT_PARTICLES, "onClientSoundEntityEvent",
                "(Lnet/minecraft/client/multiplayer/ClientPacketListener;Lnet/minecraft/network/protocol/game/ClientboundSoundEntityPacket;)V",
                Arg.THIS, Arg.aload(1)),
            // Track server-originated sound playback depth (try/finally) for .ClientSound's FROM_SERVER flag.
            Hook.redirectInvoke(
                "handleSoundEvent",
                "(Lnet/minecraft/network/protocol/game/ClientboundSoundPacket;)V",
                InvokeMatch.first(
                    "net/minecraft/client/multiplayer/ClientLevel",
                    "playSeededSound",
                    "(Lnet/minecraft/world/entity/Entity;DDDLnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V"),
                CLIENT_VOICES, "playServerSeededSound",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/world/entity/Entity;DDDLnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V"),
            Hook.redirectInvoke(
                "handleSoundEntityEvent",
                "(Lnet/minecraft/network/protocol/game/ClientboundSoundEntityPacket;)V",
                InvokeMatch.first(
                    "net/minecraft/client/multiplayer/ClientLevel",
                    "playSeededSound",
                    "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V"),
                CLIENT_VOICES, "playServerSeededEntitySound",
                "(Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V"),
            // Record server-sent explosion packets once on the client thread and scope center explosion particles.
            Hook.afterInvoke(
                "handleExplosion",
                "(Lnet/minecraft/network/protocol/game/ClientboundExplodePacket;)V",
                InvokeMatch.first(
                    "net/minecraft/network/protocol/PacketUtils",
                    "ensureRunningOnSameThread",
                    "(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V"),
                CLIENT_PARTICLES, "onClientExplosion",
                "(Lnet/minecraft/client/multiplayer/ClientPacketListener;Lnet/minecraft/network/protocol/game/ClientboundExplodePacket;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.redirectInvoke(
                "handleExplosion",
                "(Lnet/minecraft/network/protocol/game/ClientboundExplodePacket;)V",
                InvokeMatch.all(
                    "java/util/Optional",
                    "ifPresent",
                    "(Ljava/util/function/Consumer;)V"),
                CLIENT_PARTICLES, "ifPresentInExplosionScope",
                "(Ljava/util/Optional;Ljava/util/function/Consumer;)V"),
            // Dispatch .ClientItemPickup once on the client thread before ItemEntity shrinks or is removed.
            Hook.afterInvoke(
                "handleTakeItemEntity",
                "(Lnet/minecraft/network/protocol/game/ClientboundTakeItemEntityPacket;)V",
                InvokeMatch.first(
                    "net/minecraft/network/protocol/PacketUtils",
                    "ensureRunningOnSameThread",
                    "(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V"),
                CLIENT_PARTICLES, "onClientTakeItemEntity",
                "(Lnet/minecraft/client/multiplayer/ClientPacketListener;Lnet/minecraft/network/protocol/game/ClientboundTakeItemEntityPacket;)V",
                Arg.THIS, Arg.aload(1))
        )),
        Map.entry(CLS_CLIENT_RECIPE_BOOK, List.of(
            Hook.tail(
                "rebuildCollections", "()V",
                ADAPTER, "onClientRecipeBookChanged", "()V")
        )),
        Map.entry(CLS_ENTITY_RENDERERS, List.of(
            Hook.tail(
                "bootstrap",
                "(Lnet/minecraft/core/WritableRegistry;)V",
                ADAPTER, "onRegisterEntityRenderers",
                "(Lnet/minecraft/core/WritableRegistry;)V",
                Arg.aload(0))
        )),
        Map.entry(CLS_BLOCK_ENTITY_RENDERERS, List.of(
            Hook.tail(
                "bootstrap",
                "(Lnet/minecraft/core/WritableRegistry;)V",
                CHESTS_CLIENT, "onRegisterBlockEntityRenderers",
                "(Lnet/minecraft/core/WritableRegistry;)V",
                Arg.aload(0))
        )),
        Map.entry(CLS_MENU_SCREENS, List.of(
            Hook.headVeto(
                "create",
                "(Lnet/minecraft/world/inventory/MenuType;Lnet/minecraft/client/Minecraft;ILnet/minecraft/network/chat/Component;)V",
                LARGE_CONTAINER_SCREEN, "tryOpen",
                "(Lnet/minecraft/world/inventory/MenuType;Lnet/minecraft/client/Minecraft;ILnet/minecraft/network/chat/Component;)Z",
                Arg.aload(0), Arg.aload(1), Arg.iload(2), Arg.aload(3))
        )),
        Map.entry(CLS_PARTICLE_RESOURCES, List.of(
            Hook.tail(
                "bootstrap",
                "(Lnet/minecraft/core/WritableRegistry;)V",
                CLIENT_REGISTRY_SWAP, "captureVanillaParticleProvidersOnce",
                "(Lnet/minecraft/core/WritableRegistry;Ljava/util/Map;)V",
                Arg.aload(0),
                Arg.staticField(CLS_PARTICLE_RESOURCES, "SPRITE_SETS", "Ljava/util/Map;")),
            Hook.tail(
                "bootstrap",
                "(Lnet/minecraft/core/WritableRegistry;)V",
                PARTICLES, "onRegisterParticleProviders",
                "(Lnet/minecraft/core/WritableRegistry;)V",
                Arg.aload(0)),
            Hook.tail(
                "<init>",
                "()V",
                CLIENT_REGISTRY_SWAP, "onParticleResourcesInit",
                "(Ljava/util/Map;)V",
                Arg.field(CLS_PARTICLE_RESOURCES, "providers", "Ljava/util/Map;"))
        )),
        Map.entry(CLS_WINDOW, List.of(
            Hook.head(
                "createWindow",
                "(Lcom/mojang/renderpearl/api/device/GpuBackend;IILjava/lang/String;)J",
                ADAPTER, "onBeforeWindowCreate", "()V"),
            Hook.head(
                "show", "()V",
                ADAPTER, "onBeforeWindowShow", "()V"),
            Hook.tail(
                "onFocus", "(Z)V",
                ADAPTER, "onWindowFocus", "(Z)V",
                Arg.iload(1))
        )),
        Map.entry(CLS_CREATIVE_SCREEN, List.of(
            Hook.redirectInvoke(
                "init", "()V",
                InvokeMatch.all(CLS_CREATIVE_MODE_TABS, "tabs", "()Ljava/util/List;"),
                CREATIVE_TAB_PAGES, "visibleTabs",
                "(Lnet/minecraft/world/item/CreativeModeTab;)Ljava/util/List;",
                Arg.staticField(CLS_CREATIVE_SCREEN, "selectedTab", "Lnet/minecraft/world/item/CreativeModeTab;")),
            Hook.redirectInvoke(
                "init", "()V",
                InvokeMatch.all(CLS_CREATIVE_MODE_TAB, "row", "()Lnet/minecraft/world/item/CreativeModeTab$Row;"),
                CREATIVE_TAB_PAGES, "displayRow",
                "(Lnet/minecraft/world/item/CreativeModeTab;)Lnet/minecraft/world/item/CreativeModeTab$Row;"),
            Hook.redirectInvoke(
                "init", "()V",
                InvokeMatch.all(CLS_CREATIVE_MODE_TAB, "column", "()I"),
                CREATIVE_TAB_PAGES, "displayColumn",
                "(Lnet/minecraft/world/item/CreativeModeTab;)I"),
            // Fire after selectTab in init() so the early return on !hasInfiniteMaterials() is skipped.
            Hook.afterInvoke(
                "init", "()V",
                InvokeMatch.first(CLS_CREATIVE_SCREEN, "selectTab", "(Lnet/minecraft/world/item/CreativeModeTab;)V"),
                CREATIVE_TAB_PAGES, "onAfterInit",
                "(Lnet/minecraft/client/gui/screens/inventory/CreativeModeInventoryScreen;IIILnet/minecraft/client/gui/components/tabs/TabNavigationBar;Lnet/minecraft/client/gui/components/tabs/TabNavigationBar;)V",
                Arg.THIS,
                Arg.field(CLS_CREATIVE_SCREEN, "leftPos", "I"),
                Arg.field(CLS_CREATIVE_SCREEN, "topPos", "I"),
                Arg.field(CLS_CREATIVE_SCREEN, "imageWidth", "I"),
                Arg.field(CLS_CREATIVE_SCREEN, "tabBarTop", "Lnet/minecraft/client/gui/components/tabs/TabNavigationBar;"),
                Arg.field(CLS_CREATIVE_SCREEN, "tabBarBottom", "Lnet/minecraft/client/gui/components/tabs/TabNavigationBar;")),
            Hook.redirectInvoke(
                "extractBackground", "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
                InvokeMatch.all(CLS_CREATIVE_MODE_TAB, "row", "()Lnet/minecraft/world/item/CreativeModeTab$Row;"),
                CREATIVE_TAB_PAGES, "displayRow",
                "(Lnet/minecraft/world/item/CreativeModeTab;)Lnet/minecraft/world/item/CreativeModeTab$Row;"),
            Hook.head(
                "showTab", "(Lnet/minecraft/world/item/CreativeModeTab;)V",
                CREATIVE_TAB_PAGES, "onShowTab",
                "(Lnet/minecraft/world/item/CreativeModeTab;)V",
                Arg.aload(1)),
            Hook.head(
                "selectTab", "(Lnet/minecraft/world/item/CreativeModeTab;)V",
                CREATIVE_TAB_PAGES, "onSelectTab",
                "(Lnet/minecraft/client/gui/screens/inventory/CreativeModeInventoryScreen;Lnet/minecraft/world/item/CreativeModeTab;)V",
                Arg.THIS, Arg.aload(1)),
            // Draw in the widget stratum (after extractBackground, before extractCarriedItem and tooltips).
            Hook.head(
                "extractRenderState", "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
                CREATIVE_TAB_PAGES, "onExtractRenderState",
                "(Lnet/minecraft/client/gui/screens/inventory/CreativeModeInventoryScreen;Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.headVeto(
                "mouseClicked", "(Lnet/minecraft/client/input/MouseButtonEvent;Z)Z",
                CREATIVE_TAB_PAGES, "onMouseClicked",
                "(Lnet/minecraft/client/gui/screens/inventory/CreativeModeInventoryScreen;Lnet/minecraft/client/input/MouseButtonEvent;Z)Z",
                false, true,
                Arg.THIS, Arg.aload(1), Arg.iload(2)),
            // Redirect tabBarTop.isMouseOver so vanilla's hasClickedOutside field is also cleared to false.
            Hook.redirectInvoke(
                "hasClickedOutside", "(DD)Z",
                InvokeMatch.first(CLS_TAB_NAV_BAR, "isMouseOver", "(DD)Z"),
                CREATIVE_TAB_PAGES, "isTabBarOrPageButtonOver",
                "(Lnet/minecraft/client/gui/components/tabs/TabNavigationBar;DDLnet/minecraft/client/gui/screens/inventory/CreativeModeInventoryScreen;)Z",
                Arg.THIS),
            Hook.tail(
                "removed", "()V",
                CREATIVE_TAB_PAGES, "onRemoved",
                "(Lnet/minecraft/client/gui/screens/inventory/CreativeModeInventoryScreen;)V",
                Arg.THIS)
        )),
        Map.entry(CLS_ABSTRACT_SIGN_EDIT_SCREEN, List.of(
            Hook.tail(
                "init", "()V",
                SCREEN_TEXT, "onSignEditInit",
                "(Lnet/minecraft/client/gui/screens/inventory/AbstractSignEditScreen;Lnet/minecraft/world/level/block/entity/SignBlockEntity;Lnet/minecraft/world/level/block/entity/SignTextSlot;)V",
                Arg.THIS,
                Arg.field(CLS_ABSTRACT_SIGN_EDIT_SCREEN, "sign", "Lnet/minecraft/world/level/block/entity/SignBlockEntity;"),
                Arg.field(CLS_ABSTRACT_SIGN_EDIT_SCREEN, "slot", "Lnet/minecraft/world/level/block/entity/SignTextSlot;")),
            Hook.tail(
                "removed", "()V",
                SCREEN_TEXT, "onSignEditRemoved",
                "(Lnet/minecraft/client/gui/screens/inventory/AbstractSignEditScreen;)V",
                Arg.THIS)
        )),
        Map.entry(CLS_BOOK_EDIT_SCREEN, List.of(
            Hook.tail(
                "updatePageContent", "()V",
                SCREEN_TEXT, "onBookPageUpdated",
                "(Lnet/minecraft/client/gui/screens/inventory/BookEditScreen;I)V",
                Arg.THIS,
                Arg.field(CLS_BOOK_EDIT_SCREEN, "currentPage", "I"))
        )),
        Map.entry(CLS_DYNAMIC_ATLAS_ALLOCATOR, List.of(
            Hook.tailFilterReturn(
                "reclaimSpaceFor", "(Ljava/util/Set;)Z",
                CREATIVE_TAB_PAGES, "filterReclaimSpaceFor",
                "(ZLnet/minecraft/client/gui/render/DynamicAtlasAllocator;Ljava/util/Set;)Z",
                Arg.THIS, Arg.aload(1))
        )),
        // Clamp screenWidth (arg 0, local slot 1) so vanilla tooltips flip left of right-anchored
        // overlays (HF_OUT_RIGHT_EXCL_X). Both positioners clamp flipped x >= 4 (Default) / >= 9 (Menu).
        Map.entry(CLS_DEFAULT_TOOLTIP_POSITIONER, List.of(
            Hook.filterIntArg0("positionTooltip", DESC_POSITION_TOOLTIP,
                BRIDGE, "clampTooltipScreenWidth")
        )),
        Map.entry(CLS_MENU_TOOLTIP_POSITIONER, List.of(
            Hook.filterIntArg0("positionTooltip", DESC_POSITION_TOOLTIP,
                BRIDGE, "clampTooltipScreenWidth")
        )),
        // Filter GuiGraphicsExtractor.guiWidth() so right-anchored vanilla toasts (default width 160)
        // stay left of right-anchored overlays (HF_OUT_RIGHT_EXCL_X) when room remains.
        // NowPlayingToast ignores guiWidth and stays anchored to the left edge.
        Map.entry(CLS_TOAST_MANAGER, List.of(
            Hook.afterInvoke(
                "extractRenderState", DESC_TOAST_EXTRACT,
                InvokeMatch.first(CLS_GUI_GRAPHICS_EXTRACTOR, "guiWidth", "()I"),
                BRIDGE, "clampToastRightX", "(I)I"),
            // Ui.set_toast_suppress (#1757): veto suppressed vanilla toasts before queueing (no sound).
            Hook.headVeto(
                "addToast", "(Lnet/minecraft/client/gui/components/toasts/Toast;)V",
                HUD_PHASES, "shouldSuppressToast",
                "(Lnet/minecraft/client/gui/components/toasts/Toast;)Z",
                Arg.aload(1)),
            // 26.4.1 manages NowPlayingToast in a dedicated field outside addToast().
            Hook.headVeto(
                "showNowPlayingToast", "()V",
                HUD_PHASES, "shouldSuppressNowPlayingToast", "()Z"),
            Hook.redirectInvoke(
                "setMusicToastDisplayState", "(Lnet/minecraft/client/MusicToastDisplayState;)V",
                InvokeMatch.first(
                    "net/minecraft/client/gui/components/toasts/NowPlayingToast",
                    "showToast", "(Lnet/minecraft/client/Options;)V"),
                HUD_PHASES, "onNowPlayingShowToast",
                "(Lnet/minecraft/client/gui/components/toasts/NowPlayingToast;Lnet/minecraft/client/Options;)V")
        )),
        Map.entry(CLS_KEY_MAPPING, List.of(
            Hook.tail("<init>",
                "(Ljava/lang/String;Lcom/mojang/blaze3d/platform/InputConstants$Type;ILnet/minecraft/client/KeyMapping$Category;I)V",
                KEYBINDS, "onKeyMappingCreated", "(Lnet/minecraft/client/KeyMapping;I)V",
                Arg.THIS, Arg.iload(5)),
            Hook.tail("setKey", "(Lcom/mojang/blaze3d/platform/InputConstants$Key;)V",
                KEYBINDS, "onKeyMappingSetKey", "(Lnet/minecraft/client/KeyMapping;)V",
                Arg.THIS),
            Hook.headVeto("setDown", "(Z)V",
                DETACHED_CAM, "shouldVetoKeySetDown", "(Lnet/minecraft/client/KeyMapping;)Z",
                Arg.THIS),
            Hook.tail("setDown", "(Z)V",
                KEYBINDS, "onKeyMappingStateChanged", "()V"),
            Hook.tail("click", "(Lcom/mojang/blaze3d/platform/InputConstants$Key;)V",
                KEYBINDS, "onKeyMappingStateChanged", "()V"),
            Hook.tail("release", "()V",
                KEYBINDS, "onKeyMappingStateChanged", "()V")
        )),
        Map.entry(CLS_TOGGLE_KEY_MAPPING, List.of(
            Hook.headVeto("setDown", "(Z)V",
                DETACHED_CAM, "shouldVetoKeySetDown", "(Lnet/minecraft/client/KeyMapping;)Z",
                Arg.THIS)
        )),
        Map.entry(CLS_LOCAL_PLAYER, List.of(
            Hook.tailFilterReturn(
                "isSprintingPossible", "(Z)Z",
                SERVER_POLICY, "filterClientSprintingPossible",
                "(ZLnet/minecraft/world/entity/player/Player;)Z",
                Arg.THIS),
            Hook.headVeto("move",
                "(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V",
                DETACHED_CAM, "shouldVetoLocalPlayerMove",
                "(Lnet/minecraft/client/player/LocalPlayer;)Z",
                Arg.THIS),
            Hook.head("sendChanges", "()V",
                ENTITY_CARRIER_CLIENT, "onBeforeSendChanges",
                "(Lnet/minecraft/client/player/LocalPlayer;)V",
                Arg.THIS),
            Hook.tailFilterReturn("itemUseSpeedMultiplier",
                "()F",
                ENTITY_TRAITS_CLIENT, "filterItemUseSpeedMultiplier",
                "(FLnet/minecraft/client/player/LocalPlayer;)F",
                Arg.THIS),
            Hook.tail("aiStep",
                "()V",
                ENTITY_TRAITS_CLIENT, "onLocalPlayerAiStep",
                "(Lnet/minecraft/client/player/LocalPlayer;)V",
                Arg.THIS),
            // Reapplies Ui.hide_client_message narrowing after vanilla replaces its chat filter.
            Hook.tail("refreshChatAbilities", "()V",
                ADAPTER, "onChatAbilitiesRefreshed", "(Lnet/minecraft/client/player/LocalPlayer;)V",
                Arg.THIS)
        )),
        Map.entry(CLS_LIGHTMAP, List.of(
            Hook.head("render", "(Lnet/minecraft/client/renderer/state/LightmapRenderState;)V",
                DETACHED_CAM, "onLightmapRender",
                "(Lnet/minecraft/client/renderer/state/LightmapRenderState;)V",
                Arg.aload(1))
        )),
        Map.entry(CLS_ENTITY, List.of(
            // #2278: bypass Entity.shouldRender(DDD) distance cutoff while CAM_DETACH_SHOW_FAR_ENTITIES
            // is active on the detached camera (client-only; frustum culling and hidden checks remain).
            Hook.headVeto("shouldRender", "(DDD)Z",
                DETACHED_CAM, "shouldShowFarEntities", "()Z",
                false, true)
        )),
        Map.entry(CLS_ENTITY_RENDER_DISPATCHER, List.of(
            Hook.headVeto("shouldRender",
                "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDDF)Z",
                DETACHED_CAM, "shouldVetoEntityRender",
                "(Lnet/minecraft/world/entity/Entity;)Z",
                Arg.aload(1))
        )),
        Map.entry(CLS_KEY_MAPPING_CATEGORY, List.of(
            Hook.tail("<clinit>", "()V",
                KEYBINDS, "onCategoryClinit", "(Ljava/util/List;)V",
                Arg.staticField(CLS_KEY_MAPPING_CATEGORY, "SORT_ORDER", "Ljava/util/List;"))
        )),
        Map.entry(CLS_INPUT_CONSTANTS_KEY, List.of(
            Hook.tail("<clinit>", "()V",
                KEYBINDS, "onInputKeyClinit", "(Ljava/util/Map;)V",
                Arg.staticField(CLS_INPUT_CONSTANTS_KEY, "NAME_MAP", "Ljava/util/Map;"))
        )),
        // Unified client-only HOOK_ITEM_TOOLTIP, embedded ClientTooltipComponent, placement, and slot lock.
        Map.entry(CLS_SLOT_WIDGET, List.of(
            Hook.headVeto(
                "extractTooltipForNextRenderPass", DESC_TOAST_EXTRACT,
                TOOLTIP_BRIDGE, "onSlotWidgetTooltipHead",
                "(Lnet/minecraft/client/gui/components/inventory/SlotWidget;Lnet/minecraft/client/gui/GuiGraphicsExtractor;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.exit(
                "extractTooltipForNextRenderPass", DESC_TOAST_EXTRACT,
                TOOLTIP_BRIDGE, "onSlotWidgetTooltipExit", "()V"),
            Hook.redirectInvoke(
                "extractWidgetRenderState", DESC_TOAST_EXTRACT,
                InvokeMatch.first(CLS_GUI_GRAPHICS_EXTRACTOR, "item",
                    "(Lnet/minecraft/world/item/ItemStack;III)V"),
                SLOT_TINT, "drawSlotWidgetItem",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/item/ItemStack;IIILnet/minecraft/client/gui/components/inventory/SlotWidget;)V",
                Arg.THIS)
        )),
        Map.entry(CLS_SCREEN, List.of(
            // Must precede onScreenExtractHead so HEAD_VETO keeps tooltip head/exit hooks balanced.
            Hook.headVeto(
                "extractRenderStateWithTooltipAndSubtitles", DESC_TOAST_EXTRACT,
                HUD_PHASES, "shouldSuppressScreen",
                "(Lnet/minecraft/client/gui/screens/Screen;)Z",
                Arg.THIS),
            Hook.head(
                "extractRenderStateWithTooltipAndSubtitles", DESC_TOAST_EXTRACT,
                TOOLTIP_BRIDGE, "onScreenExtractHead",
                "(Lnet/minecraft/client/gui/screens/Screen;Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.exit(
                "extractRenderStateWithTooltipAndSubtitles", DESC_TOAST_EXTRACT,
                TOOLTIP_BRIDGE, "onScreenExtractExit", "()V"),
            // Ui.set_screen_offset (#1486): shift screen content, counter-translate base backdrops.
            Hook.head(
                "extractRenderStateWithTooltipAndSubtitles", DESC_TOAST_EXTRACT,
                SCREEN_OFFSET, "onScreenExtractHead",
                "(Lnet/minecraft/client/gui/screens/Screen;Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
                Arg.THIS, Arg.aload(1)),
            Hook.exit(
                "extractRenderStateWithTooltipAndSubtitles", DESC_TOAST_EXTRACT,
                SCREEN_OFFSET, "onScreenExtractExit", DESC_TOAST_EXTRACT,
                Arg.aload(1)),
            Hook.head("extractBackground", DESC_TOAST_EXTRACT,
                SCREEN_OFFSET, "onBackgroundHead", DESC_TOAST_EXTRACT, Arg.aload(1)),
            Hook.exit("extractBackground", DESC_TOAST_EXTRACT,
                SCREEN_OFFSET, "onBackgroundExit", DESC_TOAST_EXTRACT, Arg.aload(1)),
            Hook.head("extractTransparentBackground", DESC_TOAST_EXTRACT,
                SCREEN_OFFSET, "onBackgroundHead", DESC_TOAST_EXTRACT, Arg.aload(1)),
            Hook.exit("extractTransparentBackground", DESC_TOAST_EXTRACT,
                SCREEN_OFFSET, "onBackgroundExit", DESC_TOAST_EXTRACT, Arg.aload(1)),
            Hook.head("extractMenuBackground", "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIII)V",
                SCREEN_OFFSET, "onBackgroundHead", DESC_TOAST_EXTRACT, Arg.aload(1)),
            Hook.exit("extractMenuBackground", "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIII)V",
                SCREEN_OFFSET, "onBackgroundExit", DESC_TOAST_EXTRACT, Arg.aload(1)),
            Hook.head("extractPanorama", DESC_TOAST_EXTRACT,
                SCREEN_OFFSET, "onBackgroundHead", DESC_TOAST_EXTRACT, Arg.aload(1)),
            Hook.exit("extractPanorama", DESC_TOAST_EXTRACT,
                SCREEN_OFFSET, "onBackgroundExit", DESC_TOAST_EXTRACT, Arg.aload(1)),
            // Ui.set_screen_backdrop (#1682): scale dim gradient, menu background alpha, and blur threshold.
            Hook.redirectInvoke("extractTransparentBackground", DESC_TOAST_EXTRACT,
                InvokeMatch.first(CLS_GUI_GRAPHICS_EXTRACTOR, "fillGradient", "(IIIIII)V"),
                SCREEN_OFFSET, "onTransparentBackgroundFill",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIIIII)V"),
            Hook.redirectInvoke("extractMenuBackground", "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIII)V",
                InvokeMatch.first(CLS_SCREEN, "extractMenuBackgroundTexture",
                    "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/resources/Identifier;IIFFII)V"),
                SCREEN_OFFSET, "onMenuBackgroundTexture",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/resources/Identifier;IIFFII)V"),
            Hook.redirectInvoke("extractBlurredBackground", DESC_TOAST_EXTRACT,
                InvokeMatch.first(CLS_OPTIONS, "getMenuBackgroundBlurriness", "()I"),
                SCREEN_OFFSET, "onScreenBlurriness",
                "(Lnet/minecraft/client/Options;)I"),
            Hook.head("init", "(II)V",
                TOOLTIP_BRIDGE, "onScreenInit", "(Lnet/minecraft/client/gui/screens/Screen;)V",
                Arg.THIS),
            Hook.head("removed", "()V",
                TOOLTIP_BRIDGE, "onScreenRemoved", "(Lnet/minecraft/client/gui/screens/Screen;)V",
                Arg.THIS),
            Hook.tail("init", "(II)V",
                SCREEN_HOOKS, "onScreenInitPost", "(Lnet/minecraft/client/gui/screens/Screen;II)V",
                Arg.THIS, Arg.iload(1), Arg.iload(2))
        )),
        Map.entry(CLS_GUI_GRAPHICS_EXTRACTOR, List.of(
            Hook.headVeto(
                "setTooltipForNextFrameInternal",
                "(Lnet/minecraft/client/gui/Font;Ljava/util/List;IILnet/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipPositioner;Lnet/minecraft/resources/Identifier;ZI)V",
                TOOLTIP_BRIDGE, "onSetTooltipForNextFrameInternal",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/Font;Ljava/util/List;IILnet/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipPositioner;Lnet/minecraft/resources/Identifier;ZI)Z",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.iload(3), Arg.iload(4),
                Arg.aload(5), Arg.aload(6), Arg.iload(7), Arg.iload(8)),
            Hook.headVeto(
                "tooltip",
                "(Lnet/minecraft/client/gui/Font;Ljava/util/List;IILnet/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipPositioner;Lnet/minecraft/resources/Identifier;I)V",
                TOOLTIP_BRIDGE, "onTooltipHead",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/Font;Ljava/util/List;IILnet/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipPositioner;Lnet/minecraft/resources/Identifier;I)Z",
                Arg.THIS, Arg.aload(1), Arg.aload(2), Arg.iload(3), Arg.iload(4), Arg.aload(5), Arg.aload(6), Arg.iload(7)),
            Hook.redirectInvoke(
                "tooltip",
                "(Lnet/minecraft/client/gui/Font;Ljava/util/List;IILnet/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipPositioner;Lnet/minecraft/resources/Identifier;I)V",
                InvokeMatch.first(
                    "net/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipPositioner",
                    "positionTooltip",
                    "(IIIIII)Lorg/joml/Vector2ic;"),
                TOOLTIP_BRIDGE, "onPositionTooltip",
                "(Lnet/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipPositioner;IIIIIILnet/minecraft/client/gui/Font;Ljava/util/List;Lnet/minecraft/resources/Identifier;)Lorg/joml/Vector2ic;",
                Arg.aload(1), Arg.aload(2), Arg.aload(6)),
            Hook.redirectInvoke(
                "tooltip",
                "(Lnet/minecraft/client/gui/Font;Ljava/util/List;IILnet/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipPositioner;Lnet/minecraft/resources/Identifier;I)V",
                InvokeMatch.first(CLS_TOOLTIP_RENDER_UTIL, "extractTooltipBackground",
                    "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIIILnet/minecraft/resources/Identifier;)V"),
                TOOLTIP_BRIDGE, "onExtractTooltipBackground",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIIILnet/minecraft/resources/Identifier;Ljava/util/List;)V",
                Arg.aload(2)),
            Hook.head("extractDeferredElements", "()V",
                TOOLTIP_BRIDGE, "onBeforeExtractDeferredElements", DESC_TOAST_EXTRACT,
                Arg.THIS),
            Hook.tail(
                "itemBar",
                "(Lnet/minecraft/world/item/ItemStack;II)V",
                ENTITY_TRAITS_CLIENT, "onItemBarTail",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/item/ItemStack;II)V",
                Arg.THIS, Arg.aload(1), Arg.iload(2), Arg.iload(3)),
            Hook.tail(
                "itemDecorations",
                "(Lnet/minecraft/client/gui/Font;Lnet/minecraft/world/item/ItemStack;IILjava/lang/String;)V",
                ITEM_MARKS, "onItemDecorationsTail",
                "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/item/ItemStack;II)V",
                Arg.THIS, Arg.aload(2), Arg.iload(3), Arg.iload(4)),
            // Ui.set_screen_offset (#1486): shift draw-time mouse, scissor point test, and pose-less PiP rects.
            Hook.tailFilterReturn("mouseX", "()I",
                SCREEN_OFFSET, "filterMouseX", "(IZ)I",
                Arg.field(CLS_GUI_GRAPHICS_EXTRACTOR, "mouseSuppressed", "Z")),
            Hook.tailFilterReturn("mouseY", "()I",
                SCREEN_OFFSET, "filterMouseY", "(IZ)I",
                Arg.field(CLS_GUI_GRAPHICS_EXTRACTOR, "mouseSuppressed", "Z")),
            Hook.filterIntArg0("containsPointInScissor", "(II)Z",
                SCREEN_OFFSET, "filterScissorPointX"),
            Hook.filterIntArg1From01("containsPointInScissor", "(II)Z",
                SCREEN_OFFSET, "filterScissorPointY"),
            Hook.redirectInvoke("entity",
                "(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;FLorg/joml/Vector3fc;Lorg/joml/Quaternionfc;Lorg/joml/Quaternionfc;IIII)V",
                InvokeMatch.first(CLS_GUI_RENDER_STATE, "addPicturesInPictureState",
                    "(Lnet/minecraft/client/renderer/state/gui/pip/PictureInPictureRenderState;)V"),
                SCREEN_OFFSET, "onAddPipState",
                "(Lnet/minecraft/client/renderer/state/gui/GuiRenderState;Lnet/minecraft/client/renderer/state/gui/pip/PictureInPictureRenderState;)V"),
            Hook.redirectInvoke("skin",
                "(Lnet/minecraft/client/model/Model$Simple;Lnet/minecraft/resources/Identifier;FFFFIIII)V",
                InvokeMatch.first(CLS_GUI_RENDER_STATE, "addPicturesInPictureState",
                    "(Lnet/minecraft/client/renderer/state/gui/pip/PictureInPictureRenderState;)V"),
                SCREEN_OFFSET, "onAddPipState",
                "(Lnet/minecraft/client/renderer/state/gui/GuiRenderState;Lnet/minecraft/client/renderer/state/gui/pip/PictureInPictureRenderState;)V"),
            Hook.redirectInvoke("book",
                "(Lnet/minecraft/client/model/object/book/BookModel;Lnet/minecraft/resources/Identifier;FFFIIII)V",
                InvokeMatch.first(CLS_GUI_RENDER_STATE, "addPicturesInPictureState",
                    "(Lnet/minecraft/client/renderer/state/gui/pip/PictureInPictureRenderState;)V"),
                SCREEN_OFFSET, "onAddPipState",
                "(Lnet/minecraft/client/renderer/state/gui/GuiRenderState;Lnet/minecraft/client/renderer/state/gui/pip/PictureInPictureRenderState;)V"),
            Hook.redirectInvoke("bannerPattern",
                "(Lnet/minecraft/client/model/object/banner/BannerFlagModel;Lnet/minecraft/world/item/DyeColor;Lnet/minecraft/world/level/block/entity/BannerPatternLayers;IIII)V",
                InvokeMatch.first(CLS_GUI_RENDER_STATE, "addPicturesInPictureState",
                    "(Lnet/minecraft/client/renderer/state/gui/pip/PictureInPictureRenderState;)V"),
                SCREEN_OFFSET, "onAddPipState",
                "(Lnet/minecraft/client/renderer/state/gui/GuiRenderState;Lnet/minecraft/client/renderer/state/gui/pip/PictureInPictureRenderState;)V")
        )),
        // Per-item premultiplied RGBA tint/alpha for MHP1 Ui.item_ex (zero-cost when untinted).
        Map.entry(CLS_GUI_RENDER_STATE, List.of(
            Hook.head("addItem",
                "(Lnet/minecraft/client/renderer/state/gui/GuiItemRenderState;)V",
                HUD_PHASES, "onGuiRenderStateAddItem",
                "(Lnet/minecraft/client/renderer/state/gui/GuiItemRenderState;)V",
                Arg.aload(1)),
            Hook.head("reset", "()V",
                HUD_PHASES, "onGuiRenderStateReset", "()V")
        )),
        Map.entry(CLS_GUI_RENDERER, List.of(
            Hook.redirectInvoke("submitBlitFromItemAtlas",
                "(Lnet/minecraft/client/renderer/state/gui/GuiItemRenderState;Lnet/minecraft/client/gui/render/GuiItemAtlas$SlotView;)V",
                InvokeMatch.first(CLS_GUI_RENDER_STATE, "addBlitToCurrentLayer",
                    "(Lnet/minecraft/client/renderer/state/gui/BlitRenderState;)V"),
                HUD_PHASES, "onItemAtlasAddBlit",
                "(Lnet/minecraft/client/renderer/state/gui/GuiRenderState;Lnet/minecraft/client/renderer/state/gui/BlitRenderState;Lnet/minecraft/client/renderer/state/gui/GuiItemRenderState;)V",
                Arg.aload(1))
        )),
        Map.entry(CLS_PICTURE_IN_PICTURE_RENDERER, List.of(
            Hook.redirectInvoke("blitTexture",
                "(Lnet/minecraft/client/renderer/state/gui/pip/PictureInPictureRenderState;Lnet/minecraft/client/renderer/state/gui/GuiRenderState;)V",
                InvokeMatch.first(CLS_GUI_RENDER_STATE, "addBlitToCurrentLayer",
                    "(Lnet/minecraft/client/renderer/state/gui/BlitRenderState;)V"),
                HUD_PHASES, "onPipAddBlit",
                "(Lnet/minecraft/client/renderer/state/gui/GuiRenderState;Lnet/minecraft/client/renderer/state/gui/BlitRenderState;Lnet/minecraft/client/renderer/state/gui/pip/PictureInPictureRenderState;)V",
                Arg.aload(1))
        )),
        // Inject client-side /mod and /marrow tab-completion nodes into SuggestionBox.fromPacket
        // (never fromFullTree) right after CommandDispatcher.<init>(RootCommandNode).
        Map.entry(CLS_SUGGESTION_BOX, List.of(
            Hook.afterInvoke(
                "fromPacket",
                "(Lnet/minecraft/network/protocol/game/ClientboundCommandsPacket;)Lnet/minecraft/commands/SuggestionBox;",
                InvokeMatch.first(
                    "com/mojang/brigadier/CommandDispatcher",
                    "<init>",
                    "(Lcom/mojang/brigadier/tree/RootCommandNode;)V"),
                CLIENT_COMMANDS,
                "onSuggestionBoxDispatcher",
                "(Lcom/mojang/brigadier/CommandDispatcher;)Lcom/mojang/brigadier/CommandDispatcher;")
        )),
        Map.entry(CLS_TITLE_SCREEN, List.of(
            Hook.redirectInvoke("init", "()V",
                InvokeMatch.first("com/mojang/realmsclient/gui/screens/RealmsNotificationsScreen", "init", "(II)V"),
                SCREEN_HOOKS, "onRealmsNotificationsInit",
                "(Lcom/mojang/realmsclient/gui/screens/RealmsNotificationsScreen;II)V"),
            Hook.tail("init", "()V",
                SCREEN_HOOKS, "onTitleScreenInit", "(Lnet/minecraft/client/gui/screens/TitleScreen;)V",
                Arg.THIS),
            Hook.tailFilterReturn("realmsNotificationsEnabled", "()Z",
                SCREEN_HOOKS, "filterRealmsNotificationsEnabled", "(Z)Z"),
            Hook.redirectInvoke("extractRenderState", "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
                InvokeMatch.first("net/minecraft/util/Util", "getMillis", "()J"),
                SCREEN_HOOKS, "titleFadeInStart", "()J"),
            Hook.redirectInvoke("extractRenderState", "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
                InvokeMatch.first("net/minecraft/client/resources/language/I18n", "get", "(Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/String;"),
                SCREEN_HOOKS, "onTitleModdedText", "(Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/String;")
        )),
        // Ui.set_death_screen (#1763): restyle background gradient and visitText only; buttons,
        // delayTicker, init/tick, TitleConfirmScreen, and Mc264ScreenHooks protection stay untouched.
        Map.entry(CLS_DEATH_SCREEN, List.of(
            Hook.headVeto("extractBackground", DESC_TOAST_EXTRACT,
                DEATH_SCREEN, "onExtractBackground",
                "(Lnet/minecraft/client/gui/screens/DeathScreen;Lnet/minecraft/client/gui/GuiGraphicsExtractor;)Z",
                Arg.THIS, Arg.aload(1)),
            Hook.headVeto("visitText", "(Lnet/minecraft/client/gui/ActiveTextCollector;)V",
                DEATH_SCREEN, "onVisitText",
                "(Lnet/minecraft/client/gui/screens/DeathScreen;Lnet/minecraft/client/gui/ActiveTextCollector;)Z",
                Arg.THIS, Arg.aload(1))
        )),
        Map.entry(CLS_PAUSE_SCREEN, List.of(
            Hook.redirectInvoke("createPauseMenu", "()V",
                new InvokeMatch("net/minecraft/client/gui/layouts/GridLayout$RowHelper", "addChild",
                    "(Lnet/minecraft/client/gui/layouts/LayoutElement;ILnet/minecraft/client/gui/layouts/LayoutSettings;)Lnet/minecraft/client/gui/layouts/LayoutElement;", 1),
                SCREEN_HOOKS, "onPauseAddIconRow",
                "(Lnet/minecraft/client/gui/layouts/GridLayout$RowHelper;Lnet/minecraft/client/gui/layouts/LayoutElement;ILnet/minecraft/client/gui/layouts/LayoutSettings;)Lnet/minecraft/client/gui/layouts/LayoutElement;")
        )),
        Map.entry(CLS_WORLD_CREATION_UI_STATE, List.of(
            // Apply WorldWrite.set_game_rule_default before initialWorldCreationOptions
            // gameRuleOverwrites so CreateWorldScreen shows the defaults and lets the player edit them.
            Hook.redirectInvoke(
                "<init>",
                "(Ljava/nio/file/Path;Lnet/minecraft/client/gui/screens/worldselection/WorldCreationContext;Ljava/util/Optional;Ljava/util/OptionalLong;)V",
                InvokeMatch.first(
                    "net/minecraft/world/level/gamerules/GameRules",
                    "setAll",
                    "(Lnet/minecraft/world/level/gamerules/GameRuleMap;Lnet/minecraft/server/MinecraftServer;)V"),
                GAME_RULES, "applyDefaultsThenSetAll",
                "(Lnet/minecraft/world/level/gamerules/GameRules;Lnet/minecraft/world/level/gamerules/GameRuleMap;Lnet/minecraft/server/MinecraftServer;)V")
        )),
        // #2212: capture CreateWorldScreen$WorldTab's live seed EditBox without reflection.
        Map.entry(CLS_CREATE_WORLD_WORLD_TAB, List.of(
            Hook.redirectInvoke(
                "<init>",
                "(Lnet/minecraft/client/gui/screens/worldselection/CreateWorldScreen;)V",
                InvokeMatch.first(
                    "net/minecraft/client/gui/components/EditBox",
                    "setResponder",
                    "(Ljava/util/function/Consumer;)V"),
                SCREEN_HOOKS, "onCreateWorldSeedEditResponder",
                "(Lnet/minecraft/client/gui/components/EditBox;Ljava/util/function/Consumer;Lnet/minecraft/client/gui/screens/worldselection/CreateWorldScreen;)V",
                Arg.aload(1))
        )),
        Map.entry(CLS_CREATE_WORLD_MORE_TAB, List.of(
            Hook.tail("<init>", "(Lnet/minecraft/client/gui/screens/worldselection/CreateWorldScreen;)V",
                SCREEN_HOOKS, "onCreateWorldMoreTabInit",
                "(Lnet/minecraft/client/gui/components/tabs/GridLayoutTab;Lnet/minecraft/client/gui/screens/worldselection/CreateWorldScreen;)V",
                Arg.THIS, Arg.aload(1))
        )),
        Map.entry(CLS_CLIENT_BRAND_RETRIEVER, List.of(
            Hook.headOverrideRef("getClientModName", "()Ljava/lang/String;",
                SCREEN_HOOKS, "getClientBrand", "()Ljava/lang/String;")
        ))
    );

    /** Client-only hooks installed strictly when the HTTP agent is enabled (zero overhead when {@code agent=false}). */
    private static final Map<String, List<Hook>> AGENT_CLIENT_HOOKS = Map.ofEntries(
        Map.entry(CLS_TEXT_INPUT_MANAGER, List.of(
            // stopTextInput(Object) delegates to stopTextInput() only when owner matches,
            // so hooking startTextInput(Object) and stopTextInput() tracks textInputEnabled exactly.
            Hook.tail("startTextInput", "(Ljava/lang/Object;)V",
                ADAPTER, "onTextInputStarted", "()V"),
            Hook.tail("stopTextInput", "()V",
                ADAPTER, "onTextInputStopped", "()V")
        ))
    );

    /** Client-only hooks installed strictly when both {@code headless} and {@code agentEnabled} are {@code true}. */
    private static final Map<String, List<Hook>> HEADLESS_AGENT_CLIENT_HOOKS = Map.ofEntries(
        Map.entry(CLS_WINDOW, List.of(
            Hook.headVeto("isFocused", "()Z",
                ADAPTER, "shouldSimulateWindowFocused", "()Z",
                false, true)
        )),
        Map.entry(CLS_INPUT_CONSTANTS, List.of(
            Hook.headVeto("isKeyDown", "(I)Z",
                ADAPTER, "isSynthKeyDown", "(I)Z",
                false, true,
                Arg.iload(0))
        ))
    );

    private static final Set<String> SERVER_TARGETS;
    private static final Set<String> CLIENT_BASE_TARGETS;
    private static final Set<String> CLIENT_AGENT_TARGETS;
    private static final Set<String> CLIENT_HEADLESS_AGENT_TARGETS;

    static {
        java.util.Set<String> srv = new java.util.LinkedHashSet<>(COMMON_HOOKS.keySet());
        srv.add(CLS_PACK_REPOSITORY);
        srv.add(CLS_MAPPED_REGISTRY);
        srv.add(CLS_HOLDER_REFERENCE);
        srv.add(CLS_CRAFTING_INPUT);
        srv.add(CLS_ID_MAPPER);
        srv.add(CLS_DATA_COMPONENT_INITIALIZERS);
        srv.add(CLS_STAT_TYPE);
        srv.add(CLS_CREATIVE_MODE_TABS);
        srv.add(CLS_FOOD_DATA);
        srv.add(CLS_ABSTRACT_HORSE);
        srv.add(CLS_ABSTRACT_VILLAGER);
        srv.add(CLS_TADPOLE);
        srv.add(CLS_ARMADILLO);
        srv.add(CLS_ZOMBIE_VILLAGER);
        srv.add(CLS_CAMPFIRE_BLOCK_ENTITY);
        srv.add(CLS_TRIAL_SPAWNER_STATE_DATA);
        srv.add(CLS_MOB_EFFECT_INSTANCE);
        srv.add(CLS_ITEM_DISPLAY);
        srv.add(CLS_BLOCK_DISPLAY);
        srv.add(CLS_PALETTED_CONTAINER);
        srv.add(CLS_ANVIL_MENU);
        srv.add(CLS_GRINDSTONE_MENU);
        srv.add(CLS_GRINDSTONE_RESULT_SLOT);
        srv.add(CLS_VILLAGE_SIEGE);
        SERVER_TARGETS = Set.copyOf(srv);

        java.util.Set<String> cli = new java.util.LinkedHashSet<>(srv);
        cli.addAll(CLIENT_HOOKS.keySet());
        cli.add(CLS_ABSTRACT_CONTAINER_SCREEN);
        cli.add(CLS_CREATIVE_SLOT_WRAPPER);
        cli.add(CLS_PLAYER_TAB_OVERLAY);
        cli.add(CLS_LIVING_ENTITY_RENDER_STATE);
        cli.add(CLS_BLOCK_ENTITY_RENDER_STATE);
        cli.add(CLS_CLIENT_TEXT_TOOLTIP);
        cli.add(CLS_OPTIONS_SUB_SCREEN);
        cli.add(CLS_ABSTRACT_MOUNT_INVENTORY_SCREEN);
        cli.add(CLS_CHAT_SCREEN);
        cli.add(CLS_EDIT_BOX);
        cli.add(CLS_MULTI_LINE_EDIT_BOX);
        cli.add(CLS_MERCHANT_SCREEN);
        cli.add(CLS_MODEL_BLOCK_RENDERER);
        cli.add(CLS_SECTION_BUFFER_BUILDER);
        cli.add(CLS_EQUIPMENT_LAYER_RENDERER);
        cli.add(CLS_SHADER_MANAGER);
        cli.add(CLS_KEYBOARD_INPUT);
        cli.add(CLS_SOUND_ENGINE);
        cli.add(CLS_SOUND_MANAGER);
        cli.add(CLS_MUSIC_MANAGER);
        cli.add(CLS_TEXT_DISPLAY);
        CLIENT_BASE_TARGETS = Set.copyOf(cli);

        java.util.Set<String> cliAgent = new java.util.LinkedHashSet<>(cli);
        cliAgent.addAll(AGENT_CLIENT_HOOKS.keySet());
        CLIENT_AGENT_TARGETS = Set.copyOf(cliAgent);

        java.util.Set<String> cliHeadlessAgent = new java.util.LinkedHashSet<>(cliAgent);
        cliHeadlessAgent.addAll(HEADLESS_AGENT_CLIENT_HOOKS.keySet());
        CLIENT_HEADLESS_AGENT_TARGETS = Set.copyOf(cliHeadlessAgent);
    }

    private Mc264Hooks() {}

    /**
     * Returns the full immutable set of internal class names targeted for the given side
     * (including agent and headless-agent client hooks, for verification and compatibility).
     */
    public static Set<String> targetClasses(boolean dedicatedServer) {
        return targetClasses(dedicatedServer, true, true);
    }

    /** Returns the immutable set of internal class names targeted for the given side and agent/headless mode. */
    public static Set<String> targetClasses(boolean dedicatedServer, boolean agentEnabled, boolean headless) {
        if (dedicatedServer) {
            return SERVER_TARGETS;
        }
        if (!agentEnabled) {
            return CLIENT_BASE_TARGETS;
        }
        return headless ? CLIENT_HEADLESS_AGENT_TARGETS : CLIENT_AGENT_TARGETS;
    }

    /** Returns {@code true} when {@code internalName} is in the full target set for the given side. */
    public static boolean isTargetClass(String internalName, boolean dedicatedServer) {
        return isTargetClass(internalName, dedicatedServer, true, true);
    }

    /** Returns {@code true} when {@code internalName} is patched for the given side and agent/headless mode. */
    public static boolean isTargetClass(
        String internalName,
        boolean dedicatedServer,
        boolean agentEnabled,
        boolean headless
    ) {
        return internalName != null && targetClasses(dedicatedServer, agentEnabled, headless).contains(internalName);
    }

    /** Returns all declarative hooks for {@code internalName} on the given side (including agent/headless hooks). */
    public static List<Hook> hooksFor(String internalName, boolean dedicatedServer) {
        return hooksFor(internalName, dedicatedServer, true, true);
    }

    /** Returns the declarative hooks for {@code internalName} gated by side, {@code agentEnabled}, and {@code headless}. */
    public static List<Hook> hooksFor(
        String internalName,
        boolean dedicatedServer,
        boolean agentEnabled,
        boolean headless
    ) {
        if (internalName == null) {
            return List.of();
        }
        List<Hook> common = COMMON_HOOKS.get(internalName);
        if (dedicatedServer) {
            return common != null ? common : List.of();
        }
        List<Hook> base = CLIENT_HOOKS.get(internalName);
        List<Hook> agent = agentEnabled ? AGENT_CLIENT_HOOKS.get(internalName) : null;
        List<Hook> hlAgent = (agentEnabled && headless) ? HEADLESS_AGENT_CLIENT_HOOKS.get(internalName) : null;
        if (common == null && agent == null && hlAgent == null) {
            return base != null ? base : List.of();
        }
        if (base == null && agent == null && hlAgent == null) {
            return common;
        }
        if (common == null && base == null && hlAgent == null) {
            return agent;
        }
        if (common == null && base == null && agent == null) {
            return hlAgent;
        }
        java.util.List<Hook> merged = new java.util.ArrayList<>();
        if (common != null) {
            merged.addAll(common);
        }
        if (base != null) {
            merged.addAll(base);
        }
        if (agent != null) {
            merged.addAll(agent);
        }
        if (hlAgent != null) {
            merged.addAll(hlAgent);
        }
        return List.copyOf(merged);
    }

    /**
     * Patches a single Minecraft {@code 26.4.1} classfile using the full hook set for the given side.
     *
     * @return patched bytes, or {@code null} if {@code internalName} is not targeted or unchanged.
     */
    public static byte[] patchClass(
        String internalName,
        byte[] classBytes,
        boolean dedicatedServer,
        ClassHierarchyResolver resolver
    ) {
        return patchClass(internalName, classBytes, dedicatedServer, true, true, resolver);
    }

    /**
     * Patches a single Minecraft {@code 26.4.1} classfile using hooks gated by {@code agentEnabled} and {@code headless}.
     *
     * @return patched bytes, or {@code null} if {@code internalName} is not targeted or unchanged.
     */
    public static byte[] patchClass(
        String internalName,
        byte[] classBytes,
        boolean dedicatedServer,
        boolean agentEnabled,
        boolean headless,
        ClassHierarchyResolver resolver
    ) {
        if (internalName == null || classBytes == null) {
            return null;
        }
        if (CLS_PACK_REPOSITORY.equals(internalName)) {
            return patchPackRepositoryInit(classBytes, DESC_PACK_REPO_INIT, HostAbi.MC_26_4_1, resolver);
        }
        if (CLS_MAPPED_REGISTRY.equals(internalName)) {
            return patchMappedRegistry(classBytes, resolver);
        }
        if (CLS_HOLDER_REFERENCE.equals(internalName)) {
            return patchHolderReference(classBytes, resolver);
        }
        if (CLS_CRAFTING_INPUT.equals(internalName)) {
            return patchCraftingInput(classBytes, resolver);
        }
        if (CLS_ID_MAPPER.equals(internalName)) {
            return patchIdMapper(classBytes, resolver);
        }
        if (CLS_DATA_COMPONENT_INITIALIZERS.equals(internalName)) {
            return patchDataComponentInitializers(classBytes, resolver);
        }
        if (CLS_STAT_TYPE.equals(internalName)) {
            return patchStatType(classBytes, resolver);
        }
        if (CLS_CREATIVE_MODE_TABS.equals(internalName)) {
            return patchCreativeModeTabs(classBytes, resolver);
        }
        if (!dedicatedServer && CLS_ABSTRACT_CONTAINER_SCREEN.equals(internalName)) {
            byte[] access = patchAbstractContainerScreenAccess(classBytes, resolver);
            byte[] cur = access != null ? access : classBytes;
            boolean changed = access != null;
            java.util.List<Hook> extra = new java.util.ArrayList<>(2);
            // AbstractContainerScreen.removed() does not call super.removed(); hook it idempotently.
            if (!methodCalls(cur, "removed", "()V", TOOLTIP_BRIDGE, "onScreenRemoved")) {
                extra.add(Hook.head("removed", "()V",
                    TOOLTIP_BRIDGE, "onScreenRemoved", "(Lnet/minecraft/client/gui/screens/Screen;)V",
                    Arg.THIS));
            }
            // Widget-stratum HOOK_HUD_PHASE (HUD_PHASE_CONTAINER_WIDGETS) after slots, before carried item & tooltips.
            String ecDesc = "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V";
            if (!methodCalls(cur, "extractContents", ecDesc, HUD_PHASES, "onContainerContentsTail")) {
                extra.add(Hook.tail("extractContents", ecDesc,
                    HUD_PHASES, "onContainerContentsTail",
                    "(Lnet/minecraft/client/gui/screens/inventory/AbstractContainerScreen;Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V",
                    Arg.THIS, Arg.aload(1)));
            }
            if (!extra.isEmpty()) {
                byte[] hooked = ClassFileHooker.apply(cur, extra, List.of(), resolver);
                if (hooked != null) {
                    cur = hooked;
                    changed = true;
                }
            }
            return changed ? cur : null;
        }
        if (!dedicatedServer && CLS_CREATIVE_SLOT_WRAPPER.equals(internalName)) {
            return patchSlotWrapperAccess(classBytes, resolver);
        }
        if (!dedicatedServer && CLS_PLAYER_TAB_OVERLAY.equals(internalName)) {
            return patchPlayerTabAccess(classBytes, resolver);
        }
        if (!dedicatedServer && CLS_LIVING_ENTITY_RENDER_STATE.equals(internalName)) {
            return patchLivingEntityRenderStateAccess(classBytes, resolver);
        }
        if (!dedicatedServer && CLS_CLIENT_TEXT_TOOLTIP.equals(internalName)) {
            return ClassFileHooker.implementFieldAccessors(
                classBytes,
                CLIENT_TEXT_TOOLTIP_ACCESS,
                List.of(new ClassFileHooker.FieldAccessor(
                    "text", "Lnet/minecraft/util/FormattedCharSequence;", "marrow$getText", null)),
                resolver
            );
        }
        if (!dedicatedServer && CLS_BLOCK_ENTITY_RENDER_STATE.equals(internalName)) {
            return ClassFileHooker.implementFieldAccessors(
                classBytes,
                BLOCK_ENTITY_RENDER_STATE_ACCESS,
                List.of(new ClassFileHooker.FieldAccessor(
                    "blockState", "Lnet/minecraft/world/level/block/state/BlockState;", "marrow$getBlockState", null)),
                resolver
            );
        }
        if (!dedicatedServer && CLS_OPTIONS_SUB_SCREEN.equals(internalName)) {
            return patchOptionsSubScreenAccess(classBytes, resolver);
        }
        if (!dedicatedServer && CLS_ABSTRACT_MOUNT_INVENTORY_SCREEN.equals(internalName)) {
            return patchMountScreenAccess(classBytes, resolver);
        }
        if (!dedicatedServer && CLS_MODEL_BLOCK_RENDERER.equals(internalName)) {
            return patchModelBlockRenderer(classBytes, resolver);
        }
        if (!dedicatedServer && CLS_SECTION_BUFFER_BUILDER.equals(internalName)) {
            return patchSectionBufferBuilderMaterial(classBytes, resolver);
        }
        if (!dedicatedServer && CLS_EQUIPMENT_LAYER_RENDERER.equals(internalName)) {
            return patchEquipmentLayerRenderer(classBytes, resolver);
        }
        if (!dedicatedServer && CLS_SHADER_MANAGER.equals(internalName)) {
            return patchShaderManager(classBytes, resolver);
        }
        if (!dedicatedServer && CLS_KEYBOARD_INPUT.equals(internalName)) {
            return patchKeyboardInput(classBytes, resolver);
        }
        if (!dedicatedServer && CLS_SOUND_ENGINE.equals(internalName)) {
            return patchSoundEngine(classBytes, resolver);
        }
        if (!dedicatedServer && CLS_SOUND_MANAGER.equals(internalName)) {
            return ClassFileHooker.implementFieldAccessors(
                classBytes,
                SOUND_MANAGER_ACCESS,
                List.of(new ClassFileHooker.FieldAccessor(
                    "soundEngine", "Lnet/minecraft/client/sounds/SoundEngine;", "marrow$getSoundEngine", null)),
                resolver
            );
        }
        if (!dedicatedServer && CLS_MUSIC_MANAGER.equals(internalName)) {
            return patchMusicManager(classBytes, resolver);
        }
        if (!dedicatedServer && CLS_MERCHANT_SCREEN.equals(internalName)) {
            return ClassFileHooker.implementFieldAccessors(
                classBytes,
                MERCHANT_SCREEN_ACCESS,
                List.of(
                    new ClassFileHooker.FieldAccessor(
                        "selectedOfferIndex", "I", "marrow$getSelectedOfferIndex", "marrow$setSelectedOfferIndex"),
                    new ClassFileHooker.FieldAccessor(
                        "hasSelectedTrade", "Z", "marrow$getHasSelectedTrade", "marrow$setHasSelectedTrade")
                ),
                resolver
            );
        }
        if (!dedicatedServer && CLS_CHAT_SCREEN.equals(internalName)) {
            return ClassFileHooker.implementFieldAccessors(
                classBytes,
                CHAT_SCREEN_ACCESS,
                List.of(
                    new ClassFileHooker.FieldAccessor(
                        "input", "Lnet/minecraft/client/gui/components/EditBox;", "marrow$getInput", null),
                    new ClassFileHooker.FieldAccessor(
                        "commandSuggestions",
                        "Lnet/minecraft/client/gui/components/CommandSuggestions;",
                        "marrow$getCommandSuggestions",
                        null)
                ),
                resolver
            );
        }
        if (!dedicatedServer && CLS_EDIT_BOX.equals(internalName)) {
            return ClassFileHooker.implementFieldAccessors(
                classBytes,
                EDIT_BOX_ACCESS,
                List.of(
                    new ClassFileHooker.FieldAccessor("maxLength", "I", "marrow$getMaxLength", null),
                    new ClassFileHooker.FieldAccessor("highlightPos", "I", "marrow$getHighlightPos", null),
                    new ClassFileHooker.FieldAccessor("isEditable", "Z", "marrow$isEditable", null)
                ),
                resolver
            );
        }
        if (!dedicatedServer && CLS_MULTI_LINE_EDIT_BOX.equals(internalName)) {
            return ClassFileHooker.implementFieldAccessors(
                classBytes,
                MULTI_LINE_EDIT_BOX_ACCESS,
                List.of(
                    new ClassFileHooker.FieldAccessor(
                        "textField",
                        "Lnet/minecraft/client/gui/components/MultilineTextField;",
                        "marrow$getTextField",
                        null)
                ),
                resolver
            );
        }
        if (CLS_ANVIL_MENU.equals(internalName)) {
            return patchAnvilMenu(classBytes, resolver);
        }
        if (CLS_GRINDSTONE_MENU.equals(internalName)) {
            return patchGrindstoneMenu(classBytes, resolver);
        }
        if (CLS_GRINDSTONE_RESULT_SLOT.equals(internalName)) {
            return patchGrindstoneResultSlot(classBytes, resolver);
        }
        if (CLS_VILLAGE_SIEGE.equals(internalName)) {
            return patchVillageSiege(classBytes, resolver);
        }
        if (CLS_ABSTRACT_HORSE.equals(internalName)) {
            return ClassFileHooker.implementFieldAccessors(
                classBytes,
                HORSE_INVENTORY_ACCESS,
                List.of(new ClassFileHooker.FieldAccessor(
                    "inventory", "Lnet/minecraft/world/SimpleContainer;", "marrow$getInventory", null)),
                resolver
            );
        }
        if (CLS_ABSTRACT_VILLAGER.equals(internalName)) {
            return ClassFileHooker.implementFieldAccessors(
                classBytes,
                ABSTRACT_VILLAGER_OFFERS_ACCESS,
                List.of(new ClassFileHooker.FieldAccessor(
                    "offers", "Lnet/minecraft/world/item/trading/MerchantOffers;", "marrow$getRawOffers", "marrow$setRawOffers")),
                resolver
            );
        }
        if (CLS_ZOMBIE_VILLAGER.equals(internalName)) {
            return ClassFileHooker.implementFieldAccessors(
                classBytes,
                IFACE_ZOMBIE_VILLAGER_ACCESS,
                List.of(new ClassFileHooker.FieldAccessor(
                    "villagerConversionTime", "I", "marrow$getVillagerConversionTime", null)),
                resolver
            );
        }
        if (CLS_ARMADILLO.equals(internalName)) {
            return ClassFileHooker.implementFieldAccessors(
                classBytes,
                IFACE_ARMADILLO_ACCESS,
                List.of(new ClassFileHooker.FieldAccessor(
                    "scuteTime", "I", "marrow$getScuteTime", null)),
                resolver
            );
        }
        if (CLS_ITEM_DISPLAY.equals(internalName)) {
            return ClassFileHooker.implementFieldAccessors(
                classBytes,
                ITEM_DISPLAY_ACCESS,
                List.of(),
                List.of(new ClassFileHooker.MethodInvoker(
                    "getItemStack", "()Lnet/minecraft/world/item/ItemStack;", "marrow$getItemStack")),
                resolver
            );
        }
        if (CLS_BLOCK_DISPLAY.equals(internalName)) {
            return ClassFileHooker.implementFieldAccessors(
                classBytes,
                BLOCK_DISPLAY_ACCESS,
                List.of(),
                List.of(new ClassFileHooker.MethodInvoker(
                    "getBlockState", "()Lnet/minecraft/world/level/block/state/BlockState;", "marrow$getBlockState")),
                resolver
            );
        }
        if (!dedicatedServer && CLS_TEXT_DISPLAY.equals(internalName)) {
            return ClassFileHooker.implementFieldAccessors(
                classBytes,
                TEXT_DISPLAY_ACCESS,
                List.of(),
                List.of(new ClassFileHooker.MethodInvoker(
                    "getText", "()Lnet/minecraft/network/chat/Component;", "marrow$getText")),
                resolver
            );
        }
        if (CLS_TADPOLE.equals(internalName)) {
            return ClassFileHooker.implementFieldAccessors(
                classBytes,
                IFACE_TADPOLE_ACCESS,
                List.of(),
                List.of(new ClassFileHooker.MethodInvoker(
                    "getTicksLeftUntilAdult", "()I", "marrow$getTicksLeftUntilAdult")),
                resolver
            );
        }
        if (CLS_CAMPFIRE_BLOCK_ENTITY.equals(internalName)) {
            return ClassFileHooker.implementFieldAccessors(
                classBytes,
                IFACE_CAMPFIRE_ACCESS,
                List.of(
                    new ClassFileHooker.FieldAccessor(
                        "cookingProgress", "[I", "marrow$getCookingProgress", null),
                    new ClassFileHooker.FieldAccessor(
                        "cookingTime", "[I", "marrow$getCookingTime", null)
                ),
                resolver
            );
        }
        if (CLS_TRIAL_SPAWNER_STATE_DATA.equals(internalName)) {
            return ClassFileHooker.implementFieldAccessors(
                classBytes,
                IFACE_TRIAL_SPAWNER_STATE_DATA_ACCESS,
                List.of(new ClassFileHooker.FieldAccessor(
                    "cooldownEndsAt", "J", "marrow$getCooldownEndsAt", null)),
                resolver
            );
        }
        if (CLS_MOB_EFFECT_INSTANCE.equals(internalName)) {
            return patchMobEffectInstanceAccess(classBytes, resolver);
        }
        if (CLS_PALETTED_CONTAINER.equals(internalName)) {
            return patchPalettedContainer(classBytes, resolver);
        }
        List<Hook> hooks = hooksFor(internalName, dedicatedServer, agentEnabled, headless);
        if (hooks.isEmpty()) {
            return null;
        }
        byte[] hookInput = classBytes;
        boolean prePatched = false;
        if (CLS_BLOCK_ITEM.equals(internalName)) {
            // Insert the cancelled early-return before ClassFileHooker.apply so the FINALLY hook
            // (onExitBlockItemPlace) wraps the new areturn identically to vanilla return paths.
            byte[] next = patchBlockItemPlaceCancel(classBytes, resolver);
            if (next != null) {
                hookInput = next;
                prePatched = true;
            }
        }
        byte[] patched = ClassFileHooker.apply(hookInput, hooks, List.of(), resolver);
        if (patched == null && prePatched) {
            patched = hookInput;
        }
        if (CLS_LIVING_ENTITY.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = patchLivingEntityEffectsAndTraits(base, resolver);
            if (next != null) {
                patched = next;
            }
        }
        if (CLS_BLOCK_STATE_BASE.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = patchBlockStateLightAccess(base, resolver);
            return next != null ? next : patched;
        }
        if (CLS_PLAYER.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] crit = patchPlayerCritDamage(base, resolver);
            byte[] cur = crit != null ? crit : base;
            byte[] acc = ClassFileHooker.implementFieldAccessors(
                cur,
                IFACE_PLAYER_SLEEP_ACCESS,
                List.of(
                    new ClassFileHooker.FieldAccessor("sleepCounter", "I", "marrow$getSleepCounter", "marrow$setSleepCounter")
                ),
                List.of(),
                resolver
            );
            if (acc != null) return acc;
            return crit != null ? crit : patched;
        }
        if (CLS_FOOD_DATA.equals(internalName)) {
            byte[] cur = patched != null ? patched : classBytes;
            boolean changed = patched != null;
            byte[] acc = ClassFileHooker.implementFieldAccessors(
                cur,
                IFACE_FOOD_DATA_ACCESS,
                List.of(new ClassFileHooker.FieldAccessor(
                    "exhaustionLevel", "F", "marrow$getExhaustion", "marrow$setExhaustion")),
                resolver
            );
            if (acc != null) {
                cur = acc;
                changed = true;
            }
            byte[] hr = patchFoodDataHungerRules(cur, resolver);
            if (hr != null) {
                cur = hr;
                changed = true;
            }
            return changed ? cur : null;
        }
        if (CLS_SERVER_PLAYER_GAME_MODE.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = patchCreativeInstabuild(base, resolver, false);
            return next != null ? next : patched;
        }
        if (!dedicatedServer && CLS_MULTI_PLAYER_GAME_MODE.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = patchCreativeInstabuild(base, resolver, true);
            byte[] dig = ClassFileHooker.implementFieldAccessors(
                next != null ? next : base, CLIENT_DIG_ACCESS,
                List.of(
                    new ClassFileHooker.FieldAccessor("destroyBlockPos", "Lnet/minecraft/core/BlockPos;", "marrow$getDestroyBlockPos", null),
                    new ClassFileHooker.FieldAccessor("destroyDelay", "I", "marrow$getDestroyDelay", null)
                ),
                List.of(new ClassFileHooker.MethodInvoker("ensureHasSentCarriedItem", "()V", "marrow$ensureHasSentCarriedItem")),
                resolver
            );
            return dig != null ? dig : next != null ? next : patched;
        }
        if (CLS_LIVING_ENTITY.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = ClassFileHooker.implementFieldAccessors(
                base,
                LIVING_ENTITY_SOUND_ACCESS,
                List.of(),
                List.of(
                    new ClassFileHooker.MethodInvoker(
                        "getHurtSound", "(Lnet/minecraft/world/damagesource/DamageSource;)Lnet/minecraft/sounds/SoundEvent;", "marrow$getHurtSound"),
                    new ClassFileHooker.MethodInvoker(
                        "getDeathSound", "()Lnet/minecraft/sounds/SoundEvent;", "marrow$getDeathSound")
                ),
                resolver
            );
            if (!dedicatedServer) {
                byte[] useBase = next != null ? next : base;
                byte[] useNext = ClassFileHooker.implementFieldAccessors(
                    useBase,
                    LIVING_ENTITY_USE_ITEM_ACCESS,
                    List.of(
                        new ClassFileHooker.FieldAccessor(
                            "useItem", "Lnet/minecraft/world/item/ItemStack;", null, "marrow$setUseItem"),
                        new ClassFileHooker.FieldAccessor(
                            "useItemRemaining", "I", null, "marrow$setUseItemRemaining")
                    ),
                    List.of(),
                    resolver
                );
                if (useNext != null) {
                    next = useNext;
                }
            }
            return next != null ? next : patched;
        }
        if (CLS_SERVER_GAME_NET.equals(internalName)) {
            byte[] cur = patched != null ? patched : classBytes;
            boolean changed = patched != null;
            byte[] acc = ClassFileHooker.implementFieldAccessors(
                cur,
                SERVER_GAME_NET_ACCESS,
                List.of(new ClassFileHooker.FieldAccessor(
                    "awaitingPositionFromClient",
                    "Lnet/minecraft/world/phys/Vec3;",
                    "marrow$getAwaitingPositionFromClient",
                    null)),
                List.of(),
                resolver
            );
            if (acc != null) {
                cur = acc;
                changed = true;
            }
            byte[] mov = patchServerGameNetMovementChecks(cur, resolver);
            if (mov != null) {
                cur = mov;
                changed = true;
            }
            return changed ? cur : null;
        }
        if (CLS_CREATIVE_MODE_TAB.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = ClassFileHooker.implementFieldAccessors(
                base,
                CREATIVE_TAB_ACCESS,
                List.of(
                    new ClassFileHooker.FieldAccessor(
                        "displayItemsGenerator",
                        "Lnet/minecraft/world/item/CreativeModeTab$DisplayItemsGenerator;",
                        "marrow$getDisplayItemsGenerator",
                        null),
                    new ClassFileHooker.FieldAccessor(
                        "displayItems", "Ljava/util/Collection;", null, "marrow$setDisplayItems"),
                    new ClassFileHooker.FieldAccessor(
                        "displayItemsSearchTab", "Ljava/util/Set;", null, "marrow$setDisplayItemsSearchTab")
                ),
                resolver);
            return next != null ? next : patched;
        }
        if (CLS_PLAYER_ADVANCEMENTS.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = ClassFileHooker.implementFieldAccessors(
                base,
                PLAYER_ADVANCEMENTS_ACCESS,
                List.of(new ClassFileHooker.FieldAccessor(
                    "progress", "Ljava/util/Map;", "marrow$getProgress", null)),
                List.of(),
                resolver);
            return next != null ? next : patched;
        }
        if (CLS_PLAYER_LIST.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = ClassFileHooker.implementFieldAccessors(
                base,
                PLAYER_LIST_ACCESS,
                List.of(),
                List.of(new ClassFileHooker.MethodInvoker(
                    "save",
                    "(Lnet/minecraft/server/level/ServerPlayer;)V",
                    "marrow$save")),
                resolver
            );
            return next != null ? next : patched;
        }
        if (CLS_LECTERN_BLOCK_ENTITY.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = ClassFileHooker.implementFieldAccessors(
                base,
                LECTERN_ACCESS,
                List.of(new ClassFileHooker.FieldAccessor("pageCount", "I", "marrow$getPageCount", null)),
                List.of(new ClassFileHooker.MethodInvoker("setPage", "(I)V", "marrow$setPage")),
                resolver
            );
            return next != null ? next : patched;
        }
        if (CLS_TRAP_DOOR_BLOCK.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = ClassFileHooker.implementFieldAccessors(
                base,
                TRAPDOOR_ACCESS,
                List.of(),
                List.of(new ClassFileHooker.MethodInvoker(
                    "getType",
                    "()Lnet/minecraft/world/level/block/state/properties/BlockSetType;",
                    "marrow$getType")),
                resolver
            );
            return next != null ? next : patched;
        }
        if (CLS_FIRE_BLOCK.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = ClassFileHooker.implementFieldAccessors(
                base,
                FIRE_BLOCK_ACCESS,
                List.of(),
                List.of(
                    new ClassFileHooker.MethodInvoker(
                        "getIgniteOdds",
                        "(Lnet/minecraft/world/level/block/state/BlockState;)I",
                        "marrow$getIgniteOdds"),
                    new ClassFileHooker.MethodInvoker(
                        "getBurnOdds",
                        "(Lnet/minecraft/world/level/block/state/BlockState;)I",
                        "marrow$getBurnOdds")
                ),
                resolver
            );
            return next != null ? next : patched;
        }
        if (!dedicatedServer && CLS_ANVIL_SCREEN.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = ClassFileHooker.implementFieldAccessors(
                base,
                ANVIL_SCREEN_ACCESS,
                List.of(new ClassFileHooker.FieldAccessor(
                    "name", "Lnet/minecraft/client/gui/components/EditBox;", "marrow$getNameBox", null)),
                List.of(),
                resolver
            );
            byte[] cur = next != null ? next : patched;
            byte[] screenNext = patchAnvilScreen(cur != null ? cur : classBytes, resolver);
            return screenNext != null ? screenNext : cur;
        }
        if (!dedicatedServer && CLS_CHAT_COMPONENT.equals(internalName)) {
            byte[] cur = patched != null ? patched : classBytes;
            byte[] lim = patchChatComponentHistoryLimit(cur, resolver);
            if (lim != null) {
                cur = lim;
                patched = lim;
            }
            byte[] fade = patchChatComponentLineAlpha(cur, resolver);
            if (fade != null) {
                cur = fade;
                patched = fade;
            }
            byte[] acc = ClassFileHooker.implementFieldAccessors(
                cur,
                CHAT_COMPONENT_ACCESS,
                List.of(
                    new ClassFileHooker.FieldAccessor(
                        "commandHistory", "Lnet/minecraft/client/CommandHistory;",
                        "marrow$getCommandHistory", null),
                    new ClassFileHooker.FieldAccessor(
                        "chatScrollbarPos", "I",
                        "marrow$getChatScrollbarPos", "marrow$setChatScrollbarPos")),
                List.of(new ClassFileHooker.MethodInvoker(
                    "refreshTrimmedMessages", "()V", "marrow$refreshTrimmedMessages")),
                resolver);
            return acc != null ? acc : patched;
        }
        if (!dedicatedServer && CLS_DEATH_SCREEN.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = ClassFileHooker.implementFieldAccessors(
                base,
                DEATH_SCREEN_ACCESS,
                List.of(
                    new ClassFileHooker.FieldAccessor("delayTicker", "I", "marrow$getDelayTicker", null),
                    new ClassFileHooker.FieldAccessor(
                        "causeOfDeath", "Lnet/minecraft/network/chat/Component;", "marrow$getCauseOfDeath", null),
                    new ClassFileHooker.FieldAccessor(
                        "deathScore", "Lnet/minecraft/network/chat/Component;", "marrow$getDeathScore", null)
                ),
                List.of(),
                resolver
            );
            return next != null ? next : patched;
        }
        if (!dedicatedServer && CLS_HUD.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = ClassFileHooker.implementFieldAccessors(
                base,
                HUD_TITLE_ACCESS,
                List.of(
                    new ClassFileHooker.FieldAccessor(
                        "title", "Lnet/minecraft/network/chat/Component;", "marrow$getTitle", null),
                    new ClassFileHooker.FieldAccessor(
                        "titleTime", "I", "marrow$getTitleTime", null),
                    new ClassFileHooker.FieldAccessor(
                        "titleFadeInTime", "I", "marrow$getTitleFadeInTime", null),
                    new ClassFileHooker.FieldAccessor(
                        "titleStayTime", "I", "marrow$getTitleStayTime", null),
                    new ClassFileHooker.FieldAccessor(
                        "titleFadeOutTime", "I", "marrow$getTitleFadeOutTime", null)
                ),
                List.of(),
                resolver
            );
            return next != null ? next : patched;
        }
        if (CLS_VILLAGER.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = ClassFileHooker.implementFieldAccessors(
                base,
                IFACE_VILLAGER_ACCESS,
                List.of(
                    new ClassFileHooker.FieldAccessor(
                        "numberOfRestocksToday", "I", "marrow$getNumberOfRestocksToday", null),
                    new ClassFileHooker.FieldAccessor(
                        "lastRestockGameTime", "J", "marrow$getLastRestockGameTime", null)
                ),
                List.of(),
                resolver
            );
            return next != null ? next : patched;
        }
        if (CLS_FISHING_HOOK.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = ClassFileHooker.implementFieldAccessors(
                base,
                IFACE_FISHING_HOOK_ACCESS,
                List.of(
                    new ClassFileHooker.FieldAccessor("nibble", "I", "marrow$getNibble", null),
                    new ClassFileHooker.FieldAccessor("timeUntilLured", "I", "marrow$getTimeUntilLured", "marrow$setTimeUntilLured"),
                    new ClassFileHooker.FieldAccessor("timeUntilHooked", "I", "marrow$getTimeUntilHooked", "marrow$setTimeUntilHooked")
                ),
                List.of(),
                resolver
            );
            return next != null ? next : patched;
        }
        if (CLS_EXPERIENCE_ORB.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = ClassFileHooker.implementFieldAccessors(
                base,
                IFACE_XP_ORB_ACCESS,
                List.of(
                    new ClassFileHooker.FieldAccessor("age", "I", "marrow$getAge", "marrow$setAge"),
                    new ClassFileHooker.FieldAccessor("count", "I", "marrow$getCount", "marrow$setCount"),
                    new ClassFileHooker.FieldAccessor("health", "I", "marrow$getHealth", "marrow$setHealth")
                ),
                List.of(new ClassFileHooker.MethodInvoker("setValue", "(I)V", "marrow$setValue")),
                resolver
            );
            return next != null ? next : patched;
        }
        if (CLS_BASE_SPAWNER.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = ClassFileHooker.implementFieldAccessors(
                base,
                BASE_SPAWNER_ACCESS,
                List.of(),
                List.of(new ClassFileHooker.MethodInvoker(
                    "delay", "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)V", "marrow$delay")),
                resolver
            );
            return next != null ? next : patched;
        }
        if (CLS_ITEM_ENTITY.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = ClassFileHooker.implementFieldAccessors(
                base,
                ITEM_ENTITY_ACCESS,
                List.of(new ClassFileHooker.FieldAccessor(
                    "thrower", "Lnet/minecraft/world/entity/EntityReference;", "marrow$getThrower", null)),
                List.of(),
                resolver
            );
            return next != null ? next : patched;
        }
        if (!dedicatedServer && CLS_FIRST_PERSON_HANDS.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = patchFirstPersonHandsShieldCheck(base, resolver);
            return next != null ? next : patched;
        }
        if (!dedicatedServer && CLS_LEVEL_RENDERER.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = patchLevelRendererMainPass(base, resolver);
            return next != null ? next : patched;
        }
        if (!dedicatedServer && CLS_RENDER_SYSTEM.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = patchRenderSystemGetCompiledPipeline(base, resolver);
            return next != null ? next : patched;
        }
        if (!dedicatedServer && CLS_GUI_GRAPHICS_EXTRACTOR.equals(internalName)) {
            byte[] cur = patched != null ? patched : classBytes;
            byte[] next = ClassFileHooker.implementFieldAccessors(
                cur,
                GUI_GRAPHICS_TOOLTIP_ACCESS,
                List.of(new ClassFileHooker.FieldAccessor(
                    "deferredTooltip", "Ljava/lang/Runnable;",
                    "marrow$getDeferredTooltip", "marrow$setDeferredTooltip")),
                resolver
            );
            if (next != null) {
                cur = next;
                patched = next;
            }
            byte[] blit = ClassFileHooker.implementFieldAccessors(
                cur,
                GUI_GRAPHICS_BLIT_ACCESS,
                List.of(),
                List.of(new ClassFileHooker.MethodInvoker(
                    "innerBlit",
                    "(Lnet/minecraft/client/gui/GuiPipeline;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Lcom/mojang/renderpearl/api/textures/GpuSampler;IIIIFFFFI)V",
                    "marrow$innerBlit")),
                resolver
            );
            return blit != null ? blit : patched;
        }
        if (!dedicatedServer && CLS_CREATIVE_SCREEN.equals(internalName)) {
            byte[] cur = patched != null ? patched : classBytes;
            byte[] access = patchCreativeScreenAccess(cur, resolver);
            if (access != null) {
                cur = access;
                patched = access;
            }
            byte[] reset = patchCreativeModeInventoryScreen(cur, resolver);
            return reset != null ? reset : patched;
        }
        if (!dedicatedServer && CLS_OPTIONS.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = patchOptionsAccess(base, resolver);
            return next != null ? next : patched;
        }
        if (!dedicatedServer && CLS_GUI.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = patchGuiSetScreen(base, resolver);
            return next != null ? next : patched;
        }
        if (!dedicatedServer && CLS_SCREEN.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = patchScreenAccess(base, resolver);
            return next != null ? next : patched;
        }
        if (!dedicatedServer && CLS_MINECRAFT.equals(internalName)) {
            byte[] base = patched != null ? patched : classBytes;
            byte[] next = patchLocalSkinAccess(base, resolver);
            return next != null ? next : patched;
        }
        return patched;
    }

    /**
     * Wraps the main solid/sky/translucent section of {@code LevelRenderer.lambda$addMainPass$0}
     * (after {@code prepareTranslucents}, {@code lighting().setupFor(LEVEL)}, and
     * {@code executeWaterMask}, and before {@code executeOutline} / {@code executeSeeThrough} /
     * {@code executeAlwaysOnTop}) so Bloodstream v2 can replace it cleanly with zero reflection.
     */
    static byte[] patchLevelRendererMainPass(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(classBytes);
        boolean foundMethod = false;
        for (java.lang.classfile.MethodModel mm : model.methods()) {
            if ("lambda$addMainPass$0".equals(mm.methodName().stringValue())
                && DESC_LR_MAIN_LAMBDA.equals(mm.methodType().stringValue())
                && mm.code().isPresent()) {
                for (java.lang.classfile.CodeElement el : mm.code().get()) {
                    if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                        && ADAPTER.equals(inv.owner().asInternalName())
                        && "onBloodstreamMainPass".equals(inv.name().stringValue())) {
                        return null;
                    }
                }
                foundMethod = true;
                break;
            }
        }
        if (!foundMethod) {
            throw new IllegalArgumentException(
                "Required hook did not match " + CLS_LEVEL_RENDERER + ".lambda$addMainPass$0" + DESC_LR_MAIN_LAMBDA);
        }
        java.lang.constant.ClassDesc cdLr = java.lang.constant.ClassDesc.ofInternalName(CLS_LEVEL_RENDERER);
        java.lang.constant.ClassDesc cdLrs = java.lang.constant.ClassDesc.ofInternalName(
            "net/minecraft/client/renderer/state/level/LevelRenderState");
        java.lang.constant.ClassDesc cdTargets = java.lang.constant.ClassDesc.ofInternalName(
            "net/minecraft/client/renderer/LevelTargetBundle");
        java.lang.constant.ClassDesc cdAdapter = java.lang.constant.ClassDesc.ofInternalName(ADAPTER);
        java.lang.constant.MethodTypeDesc mtdMain = java.lang.constant.MethodTypeDesc.ofDescriptor(DESC_BS_MAIN_PASS);
        java.lang.constant.MethodTypeDesc mtdLodPrep = java.lang.constant.MethodTypeDesc.ofDescriptor(DESC_LOD_PREPARE);
        java.lang.constant.MethodTypeDesc mtdLodPass = java.lang.constant.MethodTypeDesc.ofDescriptor(DESC_LOD_RENDER_PASS);
        java.lang.constant.MethodTypeDesc mtdLodOit = java.lang.constant.MethodTypeDesc.ofDescriptor(DESC_LOD_RENDER_OIT);
        java.lang.constant.MethodTypeDesc mtdOpaqueClassic = java.lang.constant.MethodTypeDesc.ofDescriptor(DESC_OPAQUE_DEPTH_CLASSIC);
        java.lang.constant.MethodTypeDesc mtdOpaqueOit = java.lang.constant.MethodTypeDesc.ofDescriptor(DESC_OPAQUE_DEPTH_OIT);
        boolean[] seen = new boolean[5];

        java.lang.classfile.CodeTransform tx = new java.lang.classfile.CodeTransform() {
            private java.lang.classfile.Label toOutline;

            @Override
            public void accept(java.lang.classfile.CodeBuilder cb, java.lang.classfile.CodeElement el) {
                if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                    && CLS_LEVEL_RENDERER.equals(inv.owner().asInternalName())) {
                    String name = inv.name().stringValue();
                    if (!seen[0] && "getImprovedFogTextures".equals(name)) {
                        // Operand stack currently holds [this]. Drain/upload LOD buffers before createRenderPass.
                        seen[0] = true;
                        cb.aload(0);
                        cb.getfield(cdLr, "levelRenderState", cdLrs);
                        cb.invokestatic(cdAdapter, "onLodPrepare", mtdLodPrep);
                        toOutline = cb.newLabel();
                        java.lang.classfile.Label fallthrough = cb.newLabel();
                        cb.aload(0);
                        cb.aload(0);
                        cb.getfield(cdLr, "levelRenderState", cdLrs);
                        cb.aload(0);
                        cb.getfield(cdLr, "targets", cdTargets);
                        cb.aload(10); // main RenderTarget
                        cb.aload(2);  // PreparedFrame
                        cb.aload(4);  // ChunkSectionsToRender
                        cb.aload(1);  // fogBuffer GpuBufferSlice
                        cb.iload(12); // hasWaterMask
                        cb.invokestatic(cdAdapter, "onBloodstreamMainPass", mtdMain);
                        cb.ifeq(fallthrough);
                        cb.aload(2);  // stack is now [this, preparedFrame]
                        cb.goto_(toOutline);
                        cb.labelBinding(fallthrough); // stack is [this]
                        cb.with(el);
                        return;
                    }
                    if (seen[0] && !seen[2] && "executeSolid".equals(name)) {
                        // Draw opaque LOD right after executeSolid and before blitSky inside the open RenderPass.
                        seen[2] = true;
                        cb.with(el);
                        cb.aload(14); // active main RenderPass
                        cb.aload(0);
                        cb.getfield(cdLr, "levelRenderState", cdLrs);
                        cb.invokestatic(cdAdapter, "onLodRenderOpaque", mtdLodPass);
                        return;
                    }
                    if (seen[2] && !seen[3] && "executeClassicTransparency".equals(name)) {
                        // Stack holds [this, sections, improvedFog, preparedFrame, pass, hasWaterMask].
                        // When opaque-depth capture is armed, split the active main RenderPass (close, copy
                        // MAIN_DEPTH outside any RenderPass, reopen with LOAD, re-bind defaults + WaterMaskSampler)
                        // and update local 14 so try-with-resources closes the reopened pass.
                        seen[3] = true;
                        cb.pop();     // drop hasWaterMask (reloaded from local 12)
                        cb.aload(10); // main RenderTarget
                        cb.aload(0);
                        cb.getfield(cdLr, "targets", cdTargets);
                        cb.aload(9);  // nearestSampler
                        cb.invokestatic(cdAdapter, "onCaptureOpaqueDepthClassic", mtdOpaqueClassic);
                        cb.dup();
                        cb.astore(14);
                        cb.iload(12); // restore hasWaterMask
                        // Draw distant translucent LOD after blitSky and before near vanilla translucents.
                        cb.aload(14); // active main RenderPass (reopened when opaque depth was captured)
                        cb.aload(0);
                        cb.getfield(cdLr, "levelRenderState", cdLrs);
                        cb.invokestatic(cdAdapter, "onLodRenderTranslucent", mtdLodPass);
                        cb.with(el);
                        return;
                    }
                    if (seen[3] && !seen[4] && "executeOit".equals(name)) {
                        // Main RenderPass is already closed here; capture opaque depth before translucent LOD/OIT.
                        seen[4] = true;
                        cb.aload(10); // main RenderTarget
                        cb.invokestatic(cdAdapter, "onCaptureOpaqueDepthOit", mtdOpaqueOit);
                        // Draw distant translucent LOD in a short LOAD pass (depthWrite=false) right before OIT.
                        cb.aload(10); // main RenderTarget
                        cb.aload(0);
                        cb.getfield(cdLr, "levelRenderState", cdLrs);
                        cb.invokestatic(cdAdapter, "onLodRenderTranslucentOit", mtdLodOit);
                        cb.with(el);
                        return;
                    }
                    if (seen[0] && !seen[1] && "executeOutline".equals(name)) {
                        // Operand stack currently holds [this, preparedFrame].
                        seen[1] = true;
                        cb.labelBinding(toOutline);
                        cb.with(el);
                        return;
                    }
                }
                cb.with(el);
            }
        };
        byte[] out = cf.transformClass(model, java.lang.classfile.ClassTransform.transformingMethodBodies(
            mm -> "lambda$addMainPass$0".equals(mm.methodName().stringValue())
                && DESC_LR_MAIN_LAMBDA.equals(mm.methodType().stringValue()),
            tx));
        if (!seen[0] || !seen[1] || !seen[2] || !seen[3] || !seen[4]) {
            throw new IllegalArgumentException(
                "LevelRenderer.lambda$addMainPass$0 anchor mismatch (fog=" + seen[0]
                    + ", outline=" + seen[1] + ", solid=" + seen[2] + ", classicTrans=" + seen[3]
                    + ", oit=" + seen[4] + ")");
        }
        return out;
    }

    /**
     * Prepends a non-null early return calling {@code Mc264Adapter.onBloodstreamRedirectPipeline}
     * to {@code RenderSystem.getCompiledPipelineNullable}, covering both
     * {@code getCompiledPipeline} and {@code getCompiledPipelineNullable} without recursion.
     */
    static byte[] patchRenderSystemGetCompiledPipeline(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(classBytes);
        boolean foundMethod = false;
        for (java.lang.classfile.MethodModel mm : model.methods()) {
            if ("getCompiledPipelineNullable".equals(mm.methodName().stringValue())
                && DESC_BS_REDIRECT_PIPELINE.equals(mm.methodType().stringValue())
                && mm.code().isPresent()) {
                for (java.lang.classfile.CodeElement el : mm.code().get()) {
                    if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                        && ADAPTER.equals(inv.owner().asInternalName())
                        && "onBloodstreamRedirectPipeline".equals(inv.name().stringValue())) {
                        return null;
                    }
                }
                foundMethod = true;
                break;
            }
        }
        if (!foundMethod) {
            throw new IllegalArgumentException(
                "Required hook did not match " + CLS_RENDER_SYSTEM
                    + ".getCompiledPipelineNullable" + DESC_BS_REDIRECT_PIPELINE);
        }
        java.lang.constant.ClassDesc cdAdapter = java.lang.constant.ClassDesc.ofInternalName(ADAPTER);
        java.lang.constant.MethodTypeDesc mtd = java.lang.constant.MethodTypeDesc.ofDescriptor(DESC_BS_REDIRECT_PIPELINE);
        java.lang.classfile.CodeTransform tx = new java.lang.classfile.CodeTransform() {
            @Override
            public void atStart(java.lang.classfile.CodeBuilder cb) {
                java.lang.classfile.Label cont = cb.newLabel();
                cb.aload(0);
                cb.aload(1);
                cb.invokestatic(cdAdapter, "onBloodstreamRedirectPipeline", mtd);
                cb.dup();
                cb.ifnull(cont);
                cb.areturn();
                cb.labelBinding(cont);
                cb.pop();
            }

            @Override
            public void accept(java.lang.classfile.CodeBuilder cb, java.lang.classfile.CodeElement el) {
                cb.with(el);
            }
        };
        return cf.transformClass(model, java.lang.classfile.ClassTransform.transformingMethodBodies(
            mm -> "getCompiledPipelineNullable".equals(mm.methodName().stringValue())
                && DESC_BS_REDIRECT_PIPELINE.equals(mm.methodType().stringValue()),
            tx));
    }

    private static boolean hasField(java.lang.classfile.ClassModel model, String name, String desc) {
        for (java.lang.classfile.FieldModel fm : model.fields()) {
            if (name.equals(fm.fieldName().stringValue()) && desc.equals(fm.fieldType().stringValue())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasMethod(java.lang.classfile.ClassModel model, String name, String desc) {
        for (java.lang.classfile.MethodModel mm : model.methods()) {
            if (name.equals(mm.methodName().stringValue()) && desc.equals(mm.methodType().stringValue())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasInterface(java.lang.classfile.ClassModel model, String internalName) {
        for (java.lang.classfile.constantpool.ClassEntry ie : model.interfaces()) {
            if (internalName.equals(ie.asInternalName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Implements {@link ContainerScreenAccess} on {@code AbstractContainerScreen} with synthetic
     * public bridge methods so {@code Mc264ContainerScreen} reads layout/hover/quick-craft state
     * and dispatches {@code slotClicked} with zero reflection.
     */
    static byte[] patchAbstractContainerScreenAccess(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, CONTAINER_SCREEN_ACCESS)) {
            return null;
        }
        String slotWidgetDesc = "Lnet/minecraft/client/gui/components/inventory/SlotWidget;";
        String slotClickedDesc = "(" + slotWidgetDesc + "IILnet/minecraft/world/inventory/ContainerInput;)V";
        if (!hasField(model, "leftPos", "I")
            || !hasField(model, "topPos", "I")
            || !hasField(model, "imageWidth", "I")
            || !hasField(model, "imageHeight", "I")
            || !hasField(model, "slotGroups", "Ljava/util/List;")
            || !hasField(model, "isQuickCrafting", "Z")
            || !hasField(model, "quickCraftingButton", "I")
            || !hasField(model, "quickCraftSlots", "Ljava/util/Set;")
            || !hasField(model, "skipNextRelease", "Z")
            || !hasField(model, "playerInventoryTitle", "Lnet/minecraft/network/chat/Component;")
            || !hasMethod(model, "getHoveredSlot", "()" + slotWidgetDesc)
            || !hasMethod(model, "getFocusedSlotWidget", "()" + slotWidgetDesc)
            || !hasMethod(model, "setQuickCrafting", "(Z)V")
            || !hasMethod(model, "slotClicked", slotClickedDesc)) {
            throw new IllegalArgumentException(
                "Required AbstractContainerScreen member missing for ContainerScreenAccess");
        }
        java.lang.constant.ClassDesc cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_ABSTRACT_CONTAINER_SCREEN);
        java.lang.constant.ClassDesc cdAccess = java.lang.constant.ClassDesc.ofInternalName(CONTAINER_SCREEN_ACCESS);
        java.lang.constant.ClassDesc cdInt = java.lang.constant.ConstantDescs.CD_int;
        java.lang.constant.ClassDesc cdBool = java.lang.constant.ConstantDescs.CD_boolean;
        java.lang.constant.ClassDesc cdList = java.lang.constant.ClassDesc.ofInternalName("java/util/List");
        java.lang.constant.ClassDesc cdSet = java.lang.constant.ClassDesc.ofInternalName("java/util/Set");
        java.lang.constant.ClassDesc cdSlotWidget =
            java.lang.constant.ClassDesc.ofInternalName("net/minecraft/client/gui/components/inventory/SlotWidget");
        java.lang.constant.ClassDesc cdContainerInput =
            java.lang.constant.ClassDesc.ofInternalName("net/minecraft/world/inventory/ContainerInput");
        int pubSynth = java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_SYNTHETIC;
        java.util.List<java.lang.constant.ClassDesc> ifaces = new java.util.ArrayList<>();
        for (java.lang.classfile.constantpool.ClassEntry ie : model.interfaces()) {
            ifaces.add(ie.asSymbol());
        }
        ifaces.add(cdAccess);
        return cf.transformClass(model, new java.lang.classfile.ClassTransform() {
            @Override
            public void accept(java.lang.classfile.ClassBuilder cb, java.lang.classfile.ClassElement ce) {
                if (ce instanceof java.lang.classfile.Interfaces) {
                    return;
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(java.lang.classfile.ClassBuilder cb) {
                cb.withInterfaceSymbols(ifaces);
                cb.withMethodBody("marrow$leftPos", java.lang.constant.MethodTypeDesc.ofDescriptor("()I"), pubSynth,
                    c -> c.aload(0).getfield(cdSelf, "leftPos", cdInt).ireturn());
                cb.withMethodBody("marrow$topPos", java.lang.constant.MethodTypeDesc.ofDescriptor("()I"), pubSynth,
                    c -> c.aload(0).getfield(cdSelf, "topPos", cdInt).ireturn());
                cb.withMethodBody("marrow$imageWidth", java.lang.constant.MethodTypeDesc.ofDescriptor("()I"), pubSynth,
                    c -> c.aload(0).getfield(cdSelf, "imageWidth", cdInt).ireturn());
                cb.withMethodBody("marrow$imageHeight", java.lang.constant.MethodTypeDesc.ofDescriptor("()I"), pubSynth,
                    c -> c.aload(0).getfield(cdSelf, "imageHeight", cdInt).ireturn());
                cb.withMethodBody("marrow$slotGroups", java.lang.constant.MethodTypeDesc.ofDescriptor("()Ljava/util/List;"), pubSynth,
                    c -> c.aload(0).getfield(cdSelf, "slotGroups", cdList).areturn());
                cb.withMethodBody("marrow$playerInventoryTitle", java.lang.constant.MethodTypeDesc.ofDescriptor("()Ljava/lang/Object;"), pubSynth,
                    c -> c.aload(0).getfield(cdSelf, "playerInventoryTitle",
                        java.lang.constant.ClassDesc.ofInternalName("net/minecraft/network/chat/Component")).areturn());
                cb.withMethodBody("marrow$hoveredSlot", java.lang.constant.MethodTypeDesc.ofDescriptor("()Ljava/lang/Object;"), pubSynth,
                    c -> c.aload(0).invokevirtual(cdSelf, "getHoveredSlot",
                        java.lang.constant.MethodTypeDesc.ofDescriptor("()" + slotWidgetDesc)).areturn());
                cb.withMethodBody("marrow$focusedSlot", java.lang.constant.MethodTypeDesc.ofDescriptor("()Ljava/lang/Object;"), pubSynth,
                    c -> c.aload(0).invokevirtual(cdSelf, "getFocusedSlotWidget",
                        java.lang.constant.MethodTypeDesc.ofDescriptor("()" + slotWidgetDesc)).areturn());
                cb.withMethodBody("marrow$isQuickCrafting", java.lang.constant.MethodTypeDesc.ofDescriptor("()Z"), pubSynth,
                    c -> c.aload(0).getfield(cdSelf, "isQuickCrafting", cdBool).ireturn());
                cb.withMethodBody("marrow$quickCraftingButton", java.lang.constant.MethodTypeDesc.ofDescriptor("()I"), pubSynth,
                    c -> c.aload(0).getfield(cdSelf, "quickCraftingButton", cdInt).ireturn());
                cb.withMethodBody("marrow$quickCraftSlots", java.lang.constant.MethodTypeDesc.ofDescriptor("()Ljava/util/Set;"), pubSynth,
                    c -> c.aload(0).getfield(cdSelf, "quickCraftSlots", cdSet).areturn());
                cb.withMethodBody("marrow$setQuickCrafting", java.lang.constant.MethodTypeDesc.ofDescriptor("(Z)V"), pubSynth,
                    c -> c.aload(0).iload(1).invokevirtual(cdSelf, "setQuickCrafting",
                        java.lang.constant.MethodTypeDesc.ofDescriptor("(Z)V")).return_());
                cb.withMethodBody("marrow$setSkipNextRelease", java.lang.constant.MethodTypeDesc.ofDescriptor("(Z)V"), pubSynth,
                    c -> c.aload(0).iload(1).putfield(cdSelf, "skipNextRelease", cdBool).return_());
                cb.withMethodBody("marrow$slotClicked",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;IILjava/lang/Object;)V"),
                    pubSynth,
                    c -> c.aload(0)
                        .aload(1).checkcast(cdSlotWidget)
                        .iload(2)
                        .iload(3)
                        .aload(4).checkcast(cdContainerInput)
                        .invokevirtual(cdSelf, "slotClicked",
                            java.lang.constant.MethodTypeDesc.ofDescriptor(slotClickedDesc))
                        .return_());
            }
        });
    }

    private static boolean methodCalls(byte[] classBytes, String mName, String mDesc, String owner, String target) {
        java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(classBytes);
        for (java.lang.classfile.MethodModel mm : cm.methods()) {
            if (mName.equals(mm.methodName().stringValue()) && mDesc.equals(mm.methodType().stringValue())) {
                if (mm.code().isEmpty()) {
                    return false;
                }
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                        && owner.equals(inv.owner().asInternalName())
                        && target.equals(inv.name().stringValue())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Implements {@link CreativeScreenAccess} on {@code CreativeModeInventoryScreen} with zero reflection. */
    static byte[] patchCreativeScreenAccess(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, CREATIVE_SCREEN_ACCESS)) {
            return null;
        }
        if (!hasField(model, "destroyItemSlot", "Lnet/minecraft/world/inventory/Slot;")) {
            throw new IllegalArgumentException(
                "Required CreativeModeInventoryScreen.destroyItemSlot field missing for CreativeScreenAccess");
        }
        java.lang.constant.ClassDesc cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_CREATIVE_SCREEN);
        java.lang.constant.ClassDesc cdAccess = java.lang.constant.ClassDesc.ofInternalName(CREATIVE_SCREEN_ACCESS);
        java.lang.constant.ClassDesc cdSlot = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/world/inventory/Slot");
        int pubSynth = java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_SYNTHETIC;
        java.util.List<java.lang.constant.ClassDesc> ifaces = new java.util.ArrayList<>();
        for (java.lang.classfile.constantpool.ClassEntry ie : model.interfaces()) {
            ifaces.add(ie.asSymbol());
        }
        ifaces.add(cdAccess);
        return cf.transformClass(model, new java.lang.classfile.ClassTransform() {
            @Override
            public void accept(java.lang.classfile.ClassBuilder cb, java.lang.classfile.ClassElement ce) {
                if (ce instanceof java.lang.classfile.Interfaces) {
                    return;
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(java.lang.classfile.ClassBuilder cb) {
                cb.withInterfaceSymbols(ifaces);
                cb.withMethodBody("marrow$destroyItemSlot",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("()Ljava/lang/Object;"),
                    pubSynth,
                    c -> c.aload(0).getfield(cdSelf, "destroyItemSlot", cdSlot).areturn());
            }
        });
    }

    /**
     * Guards the exhaustion-drain ({@code exhaustionLevel > 4.0f}) and starvation
     * ({@code foodLevel <= 0}) branches in {@code FoodData.tick(ServerPlayer)} with
     * {@code Mc264ServerPolicy.isHungerDrainOff} and {@code isHungerStarveOff}. Natural regen and
     * fast-heal are gated by the {@code redirectInvoke} on {@code Boolean.booleanValue()} in
     * {@code COMMON_HOOKS}. Fails closed if either anchor does not match exactly once.
     */
    static byte[] patchFoodDataHungerRules(byte[] classBytes, ClassHierarchyResolver resolver) {
        final String tickDesc = "(Lnet/minecraft/server/level/ServerPlayer;)V";
        java.lang.classfile.ClassModel model = java.lang.classfile.ClassFile.of().parse(classBytes);
        requireMethod(model, "tick", tickDesc);
        for (java.lang.classfile.MethodModel mm : model.methods()) {
            if ("tick".equals(mm.methodName().stringValue())
                && tickDesc.equals(mm.methodType().stringValue())
                && mm.code().isPresent()) {
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                        && SERVER_POLICY.equals(inv.owner().asInternalName())
                        && "isHungerDrainOff".equals(inv.name().stringValue())) {
                        return null;
                    }
                }
            }
        }
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        var cdPolicy = java.lang.constant.ClassDesc.ofInternalName(SERVER_POLICY);
        var mtdPred = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/server/level/ServerPlayer;)Z");
        final int[] drainSeen = { 0 };
        final int[] starveSeen = { 0 };
        java.lang.classfile.ClassTransform xform = java.lang.classfile.ClassTransform.transformingMethodBodies(
            mm -> "tick".equals(mm.methodName().stringValue())
                && tickDesc.equals(mm.methodType().stringValue()),
            new java.lang.classfile.CodeTransform() {
                private int drainState;
                private int starveState;

                @Override
                public void accept(java.lang.classfile.CodeBuilder cb, java.lang.classfile.CodeElement ce) {
                    cb.with(ce);
                    if (!(ce instanceof java.lang.classfile.Instruction)) {
                        return;
                    }
                    // DRAIN anchor: getfield exhaustionLevel:F; ldc 4.0f; fcmpl; ifle L
                    if (drainState == 0
                        && ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                        && fi.opcode() == java.lang.classfile.Opcode.GETFIELD
                        && "exhaustionLevel".equals(fi.name().stringValue())
                        && "F".equals(fi.type().stringValue())) {
                        drainState = 1;
                    } else if (drainState == 1
                        && ce instanceof java.lang.classfile.instruction.ConstantInstruction ci
                        && ci.constantValue() instanceof Float fv
                        && fv.floatValue() == 4.0f) {
                        drainState = 2;
                    } else if (drainState == 2
                        && ce instanceof java.lang.classfile.instruction.OperatorInstruction oi
                        && oi.opcode() == java.lang.classfile.Opcode.FCMPL) {
                        drainState = 3;
                    } else if (drainState == 3
                        && ce instanceof java.lang.classfile.instruction.BranchInstruction br
                        && br.opcode() == java.lang.classfile.Opcode.IFLE) {
                        cb.aload(1);
                        cb.invokestatic(cdPolicy, "isHungerDrainOff", mtdPred);
                        cb.ifne(br.target());
                        drainSeen[0]++;
                        drainState = 0;
                    } else {
                        drainState = (ce instanceof java.lang.classfile.instruction.FieldInstruction fi2
                            && fi2.opcode() == java.lang.classfile.Opcode.GETFIELD
                            && "exhaustionLevel".equals(fi2.name().stringValue())
                            && "F".equals(fi2.type().stringValue())) ? 1 : 0;
                    }

                    // STARVE anchor: getfield foodLevel:I; ifgt L
                    if (starveState == 1
                        && ce instanceof java.lang.classfile.instruction.BranchInstruction br
                        && br.opcode() == java.lang.classfile.Opcode.IFGT) {
                        cb.aload(1);
                        cb.invokestatic(cdPolicy, "isHungerStarveOff", mtdPred);
                        cb.ifne(br.target());
                        starveSeen[0]++;
                        starveState = 0;
                    } else if (ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                        && fi.opcode() == java.lang.classfile.Opcode.GETFIELD
                        && "foodLevel".equals(fi.name().stringValue())
                        && "I".equals(fi.type().stringValue())) {
                        starveState = 1;
                    } else {
                        starveState = 0;
                    }
                }
            });
        byte[] out = cf.transformClass(model, xform);
        if (drainSeen[0] != 1 || starveSeen[0] != 1) {
            throw new IllegalStateException(
                "FoodData.tick hunger-rule anchor mismatch: drain=" + drainSeen[0] + " starve=" + starveSeen[0]);
        }
        return out;
    }

    /**
     * Patches {@code ServerGamePacketListenerImpl} so {@code Mc264ServerPolicy.shouldSkipMovementCheck}
     * can skip the three inline movement checks (vehicle "moved too quickly", vehicle "moved wrongly",
     * and player "moved wrongly" inside {@code handlePlayerPositionChange}); player "moved too quickly"
     * is gated by the {@code HEAD_VETO} hook on {@code shouldCheckPlayerMovement(Z)Z}. Leaves
     * {@code containsInvalidValues}, coordinate clamping, world border, {@code isRemoved}, and
     * collision checks untouched. Fails closed if any anchor does not match exactly once.
     */
    static byte[] patchServerGameNetMovementChecks(byte[] classBytes, ClassHierarchyResolver resolver) {
        final String mvDesc = "(Lnet/minecraft/network/protocol/game/ServerboundMoveVehiclePacket;)V";
        final String mpDesc = "(DDDFFZZ)V";
        java.lang.classfile.ClassModel model = java.lang.classfile.ClassFile.of().parse(classBytes);
        requireMethod(model, "handleMoveVehicle", mvDesc);
        requireMethod(model, "handlePlayerPositionChange", mpDesc);
        for (java.lang.classfile.MethodModel mm : model.methods()) {
            if ("handleMoveVehicle".equals(mm.methodName().stringValue())
                && mvDesc.equals(mm.methodType().stringValue())
                && mm.code().isPresent()) {
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                        && SERVER_POLICY.equals(inv.owner().asInternalName())
                        && "shouldSkipMovementCheck".equals(inv.name().stringValue())) {
                        return null;
                    }
                }
            }
        }
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        var cdPolicy = java.lang.constant.ClassDesc.ofInternalName(SERVER_POLICY);
        var mtdSkip = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/server/network/ServerGamePacketListenerImpl;)Z");
        final int[] mvQuick = { 0 };
        final int[] mvWrong = { 0 };
        final int[] mpWrong = { 0 };
        java.lang.classfile.ClassTransform mvXform = java.lang.classfile.ClassTransform.transformingMethodBodies(
            mm -> "handleMoveVehicle".equals(mm.methodName().stringValue())
                && mvDesc.equals(mm.methodType().stringValue()),
            new java.lang.classfile.CodeTransform() {
                private int quickState;
                private int wrongState;

                @Override
                public void accept(java.lang.classfile.CodeBuilder cb, java.lang.classfile.CodeElement ce) {
                    cb.with(ce);
                    if (!(ce instanceof java.lang.classfile.Instruction)) {
                        return;
                    }
                    if (quickState == 1
                        && ce instanceof java.lang.classfile.instruction.BranchInstruction br
                        && br.opcode() == java.lang.classfile.Opcode.IFNE) {
                        cb.aload(0);
                        cb.invokestatic(cdPolicy, "shouldSkipMovementCheck", mtdSkip);
                        cb.ifne(br.target());
                        mvQuick[0]++;
                        quickState = 0;
                    } else if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                        && "isSingleplayerOwner".equals(inv.name().stringValue())
                        && "()Z".equals(inv.type().stringValue())) {
                        quickState = 1;
                    } else {
                        quickState = 0;
                    }
                    wrongState = stepMovedWronglyAnchor(cb, ce, wrongState, cdPolicy, mtdSkip, mvWrong);
                }
            });
        java.lang.classfile.ClassTransform mpXform = java.lang.classfile.ClassTransform.transformingMethodBodies(
            mm -> "handlePlayerPositionChange".equals(mm.methodName().stringValue())
                && mpDesc.equals(mm.methodType().stringValue()),
            new java.lang.classfile.CodeTransform() {
                private int wrongState;

                @Override
                public void accept(java.lang.classfile.CodeBuilder cb, java.lang.classfile.CodeElement ce) {
                    cb.with(ce);
                    if (!(ce instanceof java.lang.classfile.Instruction)) {
                        return;
                    }
                    wrongState = stepMovedWronglyAnchor(cb, ce, wrongState, cdPolicy, mtdSkip, mpWrong);
                }
            });
        byte[] step1 = cf.transformClass(model, mvXform);
        byte[] out = cf.transformClass(cf.parse(step1), mpXform);
        if (mvQuick[0] != 1 || mvWrong[0] != 1 || mpWrong[0] != 1) {
            throw new IllegalArgumentException(
                "Required movement-check anchors did not match " + CLS_SERVER_GAME_NET
                    + " (mvQuick=" + mvQuick[0] + ", mvWrong=" + mvWrong[0] + ", mpWrong=" + mpWrong[0] + ")");
        }
        return out;
    }

    private static int stepMovedWronglyAnchor(
        java.lang.classfile.CodeBuilder cb,
        java.lang.classfile.CodeElement ce,
        int state,
        java.lang.constant.ClassDesc cdPolicy,
        java.lang.constant.MethodTypeDesc mtdSkip,
        int[] hits
    ) {
        if (state == 0
            && ce instanceof java.lang.classfile.instruction.ConstantInstruction.LoadConstantInstruction ldc
            && ldc.constantValue() instanceof Double d
            && d.doubleValue() == 0.0625d) {
            return 1;
        }
        if (state == 1
            && ce instanceof java.lang.classfile.instruction.OperatorInstruction op
            && op.opcode() == java.lang.classfile.Opcode.DCMPL) {
            return 2;
        }
        if (state == 2
            && ce instanceof java.lang.classfile.instruction.BranchInstruction br
            && br.opcode() == java.lang.classfile.Opcode.IFLE) {
            cb.aload(0);
            cb.invokestatic(cdPolicy, "shouldSkipMovementCheck", mtdSkip);
            cb.ifne(br.target());
            hits[0]++;
            return 0;
        }
        return 0;
    }

    /**
     * Prepends an {@link ItemDef88#ITEM_NO_ANVIL} veto to {@code AnvilMenu.createResult()V} with
     * zero reflection: when either input slot holds a flagged Marrow item, clears
     * {@code resultSlots[0]}, {@code cost}, {@code repairItemCountCost}, and {@code onlyRenaming},
     * calls {@code broadcastChanges()}, and returns immediately.
     */
    static byte[] patchAnvilMenu(byte[] classBytes, ClassHierarchyResolver resolver) {
        java.lang.classfile.ClassModel model = parseAndRequireFields(
            classBytes, resolver,
            "repairItemCountCost", "I",
            "itemName", "Ljava/lang/String;",
            "cost", "Lnet/minecraft/world/inventory/DataSlot;",
            "onlyRenaming", "Z"
        );
        requireMethod(model, "createResult", "()V");
        requireMethod(model, "setItemName", "(Ljava/lang/String;)Z");
        requireMethod(model, "onTake", "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;)V");
        requireMethod(model, "lambda$onTake$0", "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)V");
        for (java.lang.classfile.MethodModel mm : model.methods()) {
            if ("createResult".equals(mm.methodName().stringValue())
                && "()V".equals(mm.methodType().stringValue())
                && mm.code().isPresent()) {
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                        && ITEM_DISPLAY.equals(inv.owner().asInternalName())
                        && "shouldVetoAnvil".equals(inv.name().stringValue())) {
                        return null;
                    }
                }
            }
        }
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        var cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_ANVIL_MENU);
        var cdContainer = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/world/Container");
        var cdResult = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/world/inventory/ResultContainer");
        var cdDataSlot = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/world/inventory/DataSlot");
        var cdStack = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/world/item/ItemStack");
        var cdDisplay = java.lang.constant.ClassDesc.ofInternalName(ITEM_DISPLAY);
        var cdPlayer = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/world/entity/player/Player");
        var cdPickupAnvil = java.lang.constant.ClassDesc.ofInternalName(PICKUP_ANVIL);
        var mtdVeto = java.lang.constant.MethodTypeDesc.ofDescriptor("(Lnet/minecraft/world/Container;)Z");
        var mtdAnvilEval = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/Container;"
            + "Lnet/minecraft/world/inventory/ResultContainer;Lnet/minecraft/world/inventory/DataSlot;"
            + "Ljava/lang/String;)I");
        var mtdSetItem = java.lang.constant.MethodTypeDesc.ofDescriptor("(ILnet/minecraft/world/item/ItemStack;)V");
        var mtdSetInt = java.lang.constant.MethodTypeDesc.ofDescriptor("(I)V");
        var mtdVoid = java.lang.constant.MethodTypeDesc.ofDescriptor("()V");
        var mtdGetInt = java.lang.constant.MethodTypeDesc.ofDescriptor("()I");
        var mtdApplyRename = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/world/inventory/DataSlot;)V");
        var mtdValidate = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Ljava/lang/String;Lnet/minecraft/world/inventory/AnvilMenu;)Ljava/lang/String;");
        var mtdAnvilMenu = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/world/inventory/AnvilMenu;)V");
        var mtdApplyWear = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/world/inventory/AnvilMenu;Lnet/minecraft/world/inventory/ResultContainer;)V");
        var mtdRollBreak = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/util/RandomSource;)F");
        int[] renameHits = { 0 };
        int[] limitHits = { 0 };
        int[] broadcastHits = { 0 };
        int[] breakRollHits = { 0 };
        var createResultXform = java.lang.classfile.ClassTransform.transformingMethodBodies(
            mm -> "createResult".equals(mm.methodName().stringValue())
                && "()V".equals(mm.methodType().stringValue()),
            new java.lang.classfile.CodeTransform() {
                @Override
                public void atStart(java.lang.classfile.CodeBuilder cb) {
                    cb.aload(0).invokestatic(cdPickupAnvil, "clearAnvilBreakChance", mtdAnvilMenu);
                    java.lang.classfile.Label proceed = cb.newLabel();
                    cb.aload(0)
                        .getfield(cdSelf, "inputSlots", cdContainer)
                        .invokestatic(cdDisplay, "shouldVetoAnvil", mtdVeto)
                        .ifeq(proceed)
                        .aload(0)
                        .getfield(cdSelf, "resultSlots", cdResult)
                        .iconst_0()
                        .getstatic(cdStack, "EMPTY", cdStack)
                        .invokevirtual(cdResult, "setItem", mtdSetItem)
                        .aload(0)
                        .getfield(cdSelf, "cost", cdDataSlot)
                        .iconst_0()
                        .invokevirtual(cdDataSlot, "set", mtdSetInt)
                        .aload(0)
                        .iconst_0()
                        .putfield(cdSelf, "repairItemCountCost", java.lang.constant.ConstantDescs.CD_int)
                        .aload(0)
                        .iconst_0()
                        .putfield(cdSelf, "onlyRenaming", java.lang.constant.ConstantDescs.CD_boolean)
                        .aload(0)
                        .invokevirtual(cdSelf, "broadcastChanges", mtdVoid)
                        .return_()
                        .labelBinding(proceed);
                    java.lang.classfile.Label passAnvil = cb.newLabel();
                    cb.aload(0)
                        .getfield(cdSelf, "player", cdPlayer)
                        .aload(0)
                        .getfield(cdSelf, "inputSlots", cdContainer)
                        .aload(0)
                        .getfield(cdSelf, "resultSlots", cdResult)
                        .aload(0)
                        .getfield(cdSelf, "cost", cdDataSlot)
                        .aload(0)
                        .getfield(cdSelf, "itemName", java.lang.constant.ConstantDescs.CD_String)
                        .invokestatic(cdPickupAnvil, "onAnvilCreateResult", mtdAnvilEval)
                        .dup()
                        .iflt(passAnvil)
                        .aload(0)
                        .swap()
                        .putfield(cdSelf, "repairItemCountCost", java.lang.constant.ConstantDescs.CD_int)
                        .aload(0)
                        .iconst_0()
                        .putfield(cdSelf, "onlyRenaming", java.lang.constant.ConstantDescs.CD_boolean)
                        .aload(0)
                        .invokestatic(cdPickupAnvil, "commitAnvilConsume", mtdAnvilMenu)
                        .aload(0)
                        .invokevirtual(cdSelf, "broadcastChanges", mtdVoid)
                        .return_()
                        .labelBinding(passAnvil)
                        .pop();
                }

                private boolean prevWasIconst1;
                private boolean prevWasDataSlotGet;
                private boolean sawOnlyRenamingTrue;

                @Override
                public void accept(java.lang.classfile.CodeBuilder cb, java.lang.classfile.CodeElement ce) {
                    if (ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                        && fi.opcode() == java.lang.classfile.Opcode.PUTFIELD
                        && CLS_ANVIL_MENU.equals(fi.owner().asInternalName())
                        && "onlyRenaming".equals(fi.name().stringValue())
                        && prevWasIconst1) {
                        cb.with(ce);
                        cb.aload(0)
                            .getfield(cdSelf, "cost", cdDataSlot)
                            .invokestatic(cdPickupAnvil, "applyAnvilRenameCost", mtdApplyRename);
                        sawOnlyRenamingTrue = true;
                        renameHits[0]++;
                        prevWasIconst1 = false;
                        prevWasDataSlotGet = false;
                        return;
                    }
                    if (sawOnlyRenamingTrue
                        && prevWasDataSlotGet
                        && ce instanceof java.lang.classfile.instruction.ConstantInstruction.ArgumentConstantInstruction ci
                        && ci.opcode() == java.lang.classfile.Opcode.BIPUSH
                        && Integer.valueOf(40).equals(ci.constantValue())) {
                        cb.invokestatic(cdPickupAnvil, "activeAnvilLimit", mtdGetInt);
                        limitHits[0]++;
                        prevWasIconst1 = false;
                        prevWasDataSlotGet = false;
                        return;
                    }
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                        && "broadcastChanges".equals(inv.name().stringValue())
                        && "()V".equals(inv.typeSymbol().descriptorString())) {
                        cb.aload(0)
                            .aload(0)
                            .getfield(cdSelf, "resultSlots", cdResult)
                            .invokestatic(cdPickupAnvil, "applyAnvilWearBeforeBroadcast", mtdApplyWear);
                        broadcastHits[0]++;
                        cb.with(ce);
                        prevWasIconst1 = false;
                        prevWasDataSlotGet = false;
                        return;
                    }
                    if (ce instanceof java.lang.classfile.instruction.ReturnInstruction) {
                        cb.invokestatic(cdPickupAnvil, "clearActiveAnvilAdjust", mtdVoid);
                        cb.with(ce);
                        prevWasIconst1 = false;
                        prevWasDataSlotGet = false;
                        return;
                    }
                    if (ce instanceof java.lang.classfile.Instruction ins) {
                        prevWasIconst1 = ins.opcode() == java.lang.classfile.Opcode.ICONST_1;
                        prevWasDataSlotGet = ins instanceof java.lang.classfile.instruction.InvokeInstruction inv
                            && "net/minecraft/world/inventory/DataSlot".equals(inv.owner().asInternalName())
                            && "get".equals(inv.name().stringValue())
                            && "()I".equals(inv.typeSymbol().descriptorString());
                    }
                    cb.with(ce);
                }
            }
        );
        var setItemNameXform = java.lang.classfile.ClassTransform.transformingMethodBodies(
            mm -> "setItemName".equals(mm.methodName().stringValue())
                && "(Ljava/lang/String;)Z".equals(mm.methodType().stringValue()),
            (cb, ce) -> {
                if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                    && CLS_ANVIL_MENU.equals(inv.owner().asInternalName())
                    && "validateName".equals(inv.name().stringValue())
                    && "(Ljava/lang/String;)Ljava/lang/String;".equals(inv.typeSymbol().descriptorString())) {
                    cb.aload(0).invokestatic(cdDisplay, "validateAnvilName", mtdValidate);
                } else {
                    cb.with(ce);
                }
            }
        );
        var mtdMayPickup = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(ZLnet/minecraft/world/inventory/DataSlot;ZLnet/minecraft/world/entity/player/Player;)Z");
        var mayPickupXform = java.lang.classfile.ClassTransform.transformingMethodBodies(
            mm -> "mayPickup".equals(mm.methodName().stringValue())
                && "(Lnet/minecraft/world/entity/player/Player;Z)Z".equals(mm.methodType().stringValue()),
            (cb, ce) -> {
                if (ce instanceof java.lang.classfile.instruction.ReturnInstruction ri
                    && ri.typeKind() == java.lang.classfile.TypeKind.INT) {
                    cb.aload(0)
                        .getfield(cdSelf, "cost", cdDataSlot)
                        .iload(2)
                        .aload(1)
                        .invokestatic(cdPickupAnvil, "filterAnvilMayPickup", mtdMayPickup);
                }
                cb.with(ce);
            }
        );
        byte[] step1 = cf.transformClass(model, createResultXform);
        if (renameHits[0] != 1 || limitHits[0] != 1 || broadcastHits[0] != 1) {
            throw new IllegalStateException(
                "AnvilMenu.createResult adjust hook mismatch: renameHits=" + renameHits[0]
                    + " limitHits=" + limitHits[0] + " broadcastHits=" + broadcastHits[0]);
        }
        int[] takeShrinkHits = new int[1];
        int[] takeSetItemHits = new int[1];
        var mtdTakeShrink = java.lang.constant.MethodTypeDesc.ofDescriptor("(Lnet/minecraft/world/item/ItemStack;I)V");
        var mtdTakeSetItem = java.lang.constant.MethodTypeDesc.ofDescriptor("(Lnet/minecraft/world/Container;ILnet/minecraft/world/item/ItemStack;)V");
        var onTakeXform = java.lang.classfile.ClassTransform.transformingMethodBodies(
            mm -> "onTake".equals(mm.methodName().stringValue())
                && "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;)V".equals(mm.methodType().stringValue()),
            new java.lang.classfile.CodeTransform() {
                @Override
                public void atStart(java.lang.classfile.CodeBuilder cb) {
                    cb.aload(0).invokestatic(cdPickupAnvil, "onAnvilTakeStart", mtdAnvilMenu);
                }
                @Override
                public void accept(java.lang.classfile.CodeBuilder cb, java.lang.classfile.CodeElement ce) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        if ("net/minecraft/world/item/ItemStack".equals(inv.owner().asInternalName())
                            && "shrink".equals(inv.name().stringValue())
                            && "(I)V".equals(inv.typeSymbol().descriptorString())) {
                            cb.invokestatic(cdPickupAnvil, "onAnvilTakeShrinkRight", mtdTakeShrink);
                            takeShrinkHits[0]++;
                            return;
                        }
                        if ("net/minecraft/world/Container".equals(inv.owner().asInternalName())
                            && "setItem".equals(inv.name().stringValue())
                            && "(ILnet/minecraft/world/item/ItemStack;)V".equals(inv.typeSymbol().descriptorString())) {
                            cb.invokestatic(cdPickupAnvil, "onAnvilTakeSetItem", mtdTakeSetItem);
                            takeSetItemHits[0]++;
                            return;
                        }
                    }
                    if (ce instanceof java.lang.classfile.instruction.ReturnInstruction) {
                        cb.invokestatic(cdPickupAnvil, "onAnvilTakeEnd", mtdVoid);
                    }
                    cb.with(ce);
                }
            }
        );
        var onTakeLambdaXform = java.lang.classfile.ClassTransform.transformingMethodBodies(
            mm -> "lambda$onTake$0".equals(mm.methodName().stringValue())
                && "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)V".equals(mm.methodType().stringValue()),
            (cb, ce) -> {
                if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                    && "net/minecraft/util/RandomSource".equals(inv.owner().asInternalName())
                    && "nextFloat".equals(inv.name().stringValue())
                    && "()F".equals(inv.typeSymbol().descriptorString())) {
                    cb.invokestatic(cdPickupAnvil, "rollAnvilBreak", mtdRollBreak);
                    breakRollHits[0]++;
                } else {
                    cb.with(ce);
                }
            }
        );
        byte[] step2 = cf.transformClass(cf.parse(step1), setItemNameXform);
        byte[] step3 = cf.transformClass(cf.parse(step2), mayPickupXform);
        byte[] step4 = cf.transformClass(cf.parse(step3), onTakeXform);
        byte[] step5 = cf.transformClass(cf.parse(step4), onTakeLambdaXform);
        if (takeShrinkHits[0] != 1 || takeSetItemHits[0] != 4) {
            throw new IllegalStateException(
                "AnvilMenu.onTake consume hook mismatch: shrinkHits=" + takeShrinkHits[0]
                    + " setItemHits=" + takeSetItemHits[0]);
        }
        if (breakRollHits[0] != 1) {
            throw new IllegalStateException(
                "AnvilMenu.lambda$onTake$0 break-roll hook mismatch: breakRollHits=" + breakRollHits[0]);
        }
        return step5;
    }

    /**
     * Hooks {@code GrindstoneMenu.createResult()V} right before {@code broadcastChanges()V} to
     * dispatch {@code .GrindstoneEval}, and {@code GrindstoneMenu.removed(Player)V} at entry to
     * clear any staged override for the closing menu (zero reflection).
     */
    static byte[] patchGrindstoneMenu(byte[] classBytes, ClassHierarchyResolver resolver) {
        java.lang.classfile.ClassModel model = parseAndRequireFields(
            classBytes, resolver,
            "repairSlots", "Lnet/minecraft/world/Container;",
            "resultSlots", "Lnet/minecraft/world/Container;"
        );
        requireMethod(model, "createResult", "()V");
        requireMethod(model, "removed", "(Lnet/minecraft/world/entity/player/Player;)V");
        if (methodCalls(classBytes, "createResult", "()V", PICKUP_ANVIL, "onGrindstoneCreateResult")) {
            return null;
        }
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        var cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_GRINDSTONE_MENU);
        var cdContainer = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/world/Container");
        var cdPickupAnvil = java.lang.constant.ClassDesc.ofInternalName(PICKUP_ANVIL);
        var mtdCreate = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/world/inventory/GrindstoneMenu;"
                + "Lnet/minecraft/world/Container;Lnet/minecraft/world/Container;)V");
        var mtdRemoved = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/world/inventory/GrindstoneMenu;)V");
        int[] hits = { 0 };
        var createXform = java.lang.classfile.ClassTransform.transformingMethodBodies(
            mm -> "createResult".equals(mm.methodName().stringValue())
                && "()V".equals(mm.methodType().stringValue()),
            (cb, ce) -> {
                if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                    && CLS_GRINDSTONE_MENU.equals(inv.owner().asInternalName())
                    && "broadcastChanges".equals(inv.name().stringValue())
                    && "()V".equals(inv.typeSymbol().descriptorString())) {
                    cb.aload(0)
                        .aload(0).getfield(cdSelf, "repairSlots", cdContainer)
                        .aload(0).getfield(cdSelf, "resultSlots", cdContainer)
                        .invokestatic(cdPickupAnvil, "onGrindstoneCreateResult", mtdCreate);
                    hits[0]++;
                }
                cb.with(ce);
            }
        );
        var removedXform = java.lang.classfile.ClassTransform.transformingMethodBodies(
            mm -> "removed".equals(mm.methodName().stringValue())
                && "(Lnet/minecraft/world/entity/player/Player;)V".equals(mm.methodType().stringValue()),
            new java.lang.classfile.CodeTransform() {
                @Override
                public void atStart(java.lang.classfile.CodeBuilder cb) {
                    cb.aload(0).invokestatic(cdPickupAnvil, "onGrindstoneRemoved", mtdRemoved);
                }
                @Override
                public void accept(java.lang.classfile.CodeBuilder cb, java.lang.classfile.CodeElement ce) {
                    cb.with(ce);
                }
            }
        );
        byte[] step1 = cf.transformClass(model, createXform);
        if (hits[0] != 1) {
            throw new IllegalStateException(
                "GrindstoneMenu.createResult broadcastChanges hook mismatch: hits=" + hits[0]);
        }
        return cf.transformClass(cf.parse(step1), removedXform);
    }

    /**
     * Hooks {@code GrindstoneMenu$4.onTake(Player, ItemStack)V} at entry so an active
     * {@code .GrindstoneEval} override applies its XP award and input-slot remainders instead of
     * vanilla's default XP and slot clearing (zero reflection).
     */
    static byte[] patchGrindstoneResultSlot(byte[] classBytes, ClassHierarchyResolver resolver) {
        java.lang.classfile.ClassModel model = parseAndRequireFields(
            classBytes, resolver,
            "this$0", "Lnet/minecraft/world/inventory/GrindstoneMenu;",
            "val$access", "Lnet/minecraft/world/inventory/ContainerLevelAccess;"
        );
        String desc = "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;)V";
        requireMethod(model, "onTake", desc);
        if (methodCalls(classBytes, "onTake", desc, PICKUP_ANVIL, "onGrindstoneTake")) {
            return null;
        }
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        var cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_GRINDSTONE_RESULT_SLOT);
        var cdMenu = java.lang.constant.ClassDesc.ofInternalName(CLS_GRINDSTONE_MENU);
        var cdAccess = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/world/inventory/ContainerLevelAccess");
        var cdContainer = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/world/Container");
        var cdPickupAnvil = java.lang.constant.ClassDesc.ofInternalName(PICKUP_ANVIL);
        var mtdOnTake = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/world/inventory/GrindstoneMenu;"
                + "Lnet/minecraft/world/inventory/ContainerLevelAccess;"
                + "Lnet/minecraft/world/Container;"
                + "Lnet/minecraft/world/entity/player/Player;"
                + "Lnet/minecraft/world/item/ItemStack;)Z");
        var onTakeXform = java.lang.classfile.ClassTransform.transformingMethodBodies(
            mm -> "onTake".equals(mm.methodName().stringValue())
                && desc.equals(mm.methodType().stringValue()),
            new java.lang.classfile.CodeTransform() {
                @Override
                public void atStart(java.lang.classfile.CodeBuilder cb) {
                    java.lang.classfile.Label proceed = cb.newLabel();
                    cb.aload(0).getfield(cdSelf, "this$0", cdMenu)
                        .aload(0).getfield(cdSelf, "val$access", cdAccess)
                        .aload(0).getfield(cdSelf, "this$0", cdMenu).getfield(cdMenu, "repairSlots", cdContainer)
                        .aload(1)
                        .aload(2)
                        .invokestatic(cdPickupAnvil, "onGrindstoneTake", mtdOnTake)
                        .ifeq(proceed)
                        .return_()
                        .labelBinding(proceed);
                }
                @Override
                public void accept(java.lang.classfile.CodeBuilder cb, java.lang.classfile.CodeElement ce) {
                    cb.with(ce);
                }
            }
        );
        return cf.transformClass(model, onTakeXform);
    }

    /**
     * Client-only patch on {@code AnvilScreen.extractLabels(GuiGraphicsExtractor)} so that when
     * {@code cost >= 40} and result slot {@code 2} holds an item, the client shows the actual
     * {@code container.repair.cost} instead of {@code TOO_EXPENSIVE_TEXT}. Empty result slots keep
     * vanilla "Too Expensive!".
     */
    static byte[] patchAnvilScreen(byte[] classBytes, ClassHierarchyResolver resolver) {
        String desc = "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V";
        if (methodCalls(classBytes, "extractLabels", desc, PICKUP_ANVIL, "shouldShowAnvilCost")) {
            return null;
        }
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(classBytes);
        requireMethod(model, "extractLabels", desc);
        var cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_ANVIL_SCREEN);
        var cdMenu = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/world/inventory/AbstractContainerMenu");
        var cdPickupAnvil = java.lang.constant.ClassDesc.ofInternalName(PICKUP_ANVIL);
        var mtdShowCost = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(ZLnet/minecraft/world/inventory/AbstractContainerMenu;)Z");
        int[] hits = { 0 };
        var xform = java.lang.classfile.ClassTransform.transformingMethodBodies(
            mm -> "extractLabels".equals(mm.methodName().stringValue())
                && desc.equals(mm.methodType().stringValue()),
            (cb, ce) -> {
                cb.with(ce);
                if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                    && "net/minecraft/client/player/LocalPlayer".equals(inv.owner().asInternalName())
                    && "hasInfiniteMaterials".equals(inv.name().stringValue())
                    && "()Z".equals(inv.typeSymbol().descriptorString())) {
                    cb.aload(0)
                        .getfield(cdSelf, "menu", cdMenu)
                        .invokestatic(cdPickupAnvil, "shouldShowAnvilCost", mtdShowCost);
                    hits[0]++;
                }
            }
        );
        byte[] out = cf.transformClass(model, xform);
        if (hits[0] != 1) {
            throw new IllegalStateException(
                "AnvilScreen.extractLabels hasInfiniteMaterials hook mismatch: hits=" + hits[0]);
        }
        return out;
    }

    /**
     * Inserts an early {@code return InteractionResult.FAIL} immediately after
     * {@code Block.setPlacedBy} inside {@code BlockItem.place(BlockPlaceContext)} when
     * {@code Mc264Adapter.isCurrentBlockItemPlaceCancelled()} returns {@code true}, skipping
     * {@code CriteriaTriggers.PLACED_BLOCK}, placement sound, {@code GameEvent.BLOCK_PLACE}, and
     * {@code ItemStack.consume}. Applied before {@link ClassFileHooker#apply} so
     * {@code onBlockItemSetPlacedBy} and {@code onExitBlockItemPlace} wrap the new return path.
     */
    static byte[] patchBlockItemPlaceCancel(byte[] classBytes, ClassHierarchyResolver resolver) {
        String placeDesc = "(Lnet/minecraft/world/item/context/BlockPlaceContext;)Lnet/minecraft/world/InteractionResult;";
        String setPlacedByDesc = "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/ItemStack;)V";
        if (methodCalls(classBytes, "place", placeDesc, ADAPTER, "isCurrentBlockItemPlaceCancelled")) {
            return null;
        }
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(classBytes);
        requireMethod(model, "place", placeDesc);
        var cdAdapter = java.lang.constant.ClassDesc.ofInternalName(ADAPTER);
        var mtdCancelled = java.lang.constant.MethodTypeDesc.ofDescriptor("()Z");
        var cdResult = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/world/InteractionResult");
        var cdFail = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/world/InteractionResult$Fail");
        boolean[] matched = new boolean[1];
        byte[] out = cf.transformClass(model, java.lang.classfile.ClassTransform.transformingMethodBodies(
            mm -> "place".equals(mm.methodName().stringValue())
                && placeDesc.equals(mm.methodType().stringValue()),
            (cb, ce) -> {
                cb.with(ce);
                if (!matched[0]
                    && ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                    && "net/minecraft/world/level/block/Block".equals(inv.owner().asInternalName())
                    && "setPlacedBy".equals(inv.name().stringValue())
                    && setPlacedByDesc.equals(inv.type().stringValue())) {
                    var cont = cb.newLabel();
                    cb.invokestatic(cdAdapter, "isCurrentBlockItemPlaceCancelled", mtdCancelled);
                    cb.ifeq(cont);
                    cb.getstatic(cdResult, "FAIL", cdFail);
                    cb.areturn();
                    cb.labelBinding(cont);
                    matched[0] = true;
                }
            }
        ));
        if (!matched[0]) {
            throw new IllegalArgumentException("Missing Block.setPlacedBy call inside BlockItem.place");
        }
        return out;
    }

    /**
     * Filters the {@code Vec3} returned by private {@code VillageSiege.findRandomSpawnPos} inside
     * {@code tryToSetupSiege(ServerLevel)Z} through {@code Mc264SpawnHooks.filterVillageSiegePos}
     * with zero reflection and without widening {@code findRandomSpawnPos}.
     */
    static byte[] patchVillageSiege(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(classBytes);
        String setupDesc = "(Lnet/minecraft/server/level/ServerLevel;)Z";
        String findDesc = "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/phys/Vec3;";
        requireMethod(model, "tryToSetupSiege", setupDesc);
        for (java.lang.classfile.MethodModel mm : model.methods()) {
            if ("tryToSetupSiege".equals(mm.methodName().stringValue())
                && setupDesc.equals(mm.methodType().stringValue())
                && mm.code().isPresent()) {
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                        && SPAWN_HOOKS.equals(inv.owner().asInternalName())
                        && "filterVillageSiegePos".equals(inv.name().stringValue())) {
                        return null;
                    }
                }
            }
        }
        var cdHooks = java.lang.constant.ClassDesc.ofInternalName(SPAWN_HOOKS);
        var mtdFilter = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/server/level/ServerLevel;)Lnet/minecraft/world/phys/Vec3;");
        boolean[] matched = new boolean[1];
        byte[] out = cf.transformClass(model, java.lang.classfile.ClassTransform.transformingMethodBodies(
            mm -> "tryToSetupSiege".equals(mm.methodName().stringValue())
                && setupDesc.equals(mm.methodType().stringValue()),
            (cb, ce) -> {
                cb.with(ce);
                if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                    && CLS_VILLAGE_SIEGE.equals(inv.owner().asInternalName())
                    && "findRandomSpawnPos".equals(inv.name().stringValue())
                    && findDesc.equals(inv.type().stringValue())) {
                    cb.aload(1).invokestatic(cdHooks, "filterVillageSiegePos", mtdFilter);
                    matched[0] = true;
                }
            }
        ));
        if (!matched[0]) {
            throw new IllegalArgumentException(
                "Missing VillageSiege.findRandomSpawnPos call inside tryToSetupSiege");
        }
        return out;
    }

    /**
     * Implements {@link SlotWrapperAccess} on client-only
     * {@code CreativeModeInventoryScreen$SlotWrapper} with zero reflection.
     */
    static byte[] patchSlotWrapperAccess(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, SLOT_WRAPPER_ACCESS)) {
            return null;
        }
        if (!hasField(model, "target", "Lnet/minecraft/world/inventory/Slot;")) {
            throw new IllegalArgumentException(
                "Required CreativeModeInventoryScreen$SlotWrapper.target field missing for SlotWrapperAccess");
        }
        java.lang.constant.ClassDesc cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_CREATIVE_SLOT_WRAPPER);
        java.lang.constant.ClassDesc cdAccess = java.lang.constant.ClassDesc.ofInternalName(SLOT_WRAPPER_ACCESS);
        java.lang.constant.ClassDesc cdSlot = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/world/inventory/Slot");
        int pubSynth = java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_SYNTHETIC;
        java.util.List<java.lang.constant.ClassDesc> ifaces = new java.util.ArrayList<>();
        for (java.lang.classfile.constantpool.ClassEntry ie : model.interfaces()) {
            ifaces.add(ie.asSymbol());
        }
        ifaces.add(cdAccess);
        return cf.transformClass(model, new java.lang.classfile.ClassTransform() {
            @Override
            public void accept(java.lang.classfile.ClassBuilder cb, java.lang.classfile.ClassElement ce) {
                if (ce instanceof java.lang.classfile.Interfaces) {
                    return;
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(java.lang.classfile.ClassBuilder cb) {
                cb.withInterfaceSymbols(ifaces);
                cb.withMethodBody("marrow$targetSlot",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("()Ljava/lang/Object;"),
                    pubSynth,
                    c -> c.aload(0).getfield(cdSelf, "target", cdSlot).areturn());
            }
        });
    }

    /**
     * Implements {@link PlayerTabAccess} on {@code PlayerTabOverlay} and installs the
     * {@code Ui.set_tab_ping_text} (row width + ping icon) and {@code HUD_PHASE_TABLIST_HEARTS}
     * hooks with zero reflection and no {@code authlib} compile dependency.
     */
    static byte[] patchPlayerTabAccess(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(classBytes);
        String contentsDesc = "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;ILnet/minecraft/world/scores/Scoreboard;Lnet/minecraft/world/scores/Objective;)V";
        String pingDesc = "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIILnet/minecraft/client/multiplayer/PlayerInfo;)V";
        String heartsDesc = "(IIILjava/util/UUID;Lnet/minecraft/client/gui/GuiGraphicsExtractor;I)V";
        String uuidDesc = "(Ljava/lang/Object;)Ljava/util/UUID;";
        boolean needAccess = !hasInterface(model, PLAYER_TAB_ACCESS);
        boolean needInfos = !hasMethod(model, "marrow$playerInfos", "()Ljava/util/List;");
        boolean needUuid = !hasMethod(model, "marrow$playerInfoUuid", uuidDesc);
        boolean needContents = !methodCalls(classBytes, "extractContents", contentsDesc, HUD_PHASES, "tabPingExtraWidth");
        boolean needPing = !methodCalls(classBytes, "extractPingIcon", pingDesc, HUD_PHASES, "onTabPingIcon");
        boolean needHearts = !methodCalls(classBytes, "extractTablistHearts", heartsDesc, HUD_PHASES, "onTablistHearts");
        if (!needAccess && !needInfos && !needUuid && !needContents && !needPing && !needHearts) {
            return null;
        }
        if (!hasMethod(model, "getPlayerInfos", "()Ljava/util/List;")) {
            throw new IllegalArgumentException(
                "Required PlayerTabOverlay.getPlayerInfos method missing for PlayerTabAccess");
        }
        if (!hasMethod(model, "extractContents", contentsDesc)
            || !hasMethod(model, "extractPingIcon", pingDesc)
            || !hasMethod(model, "extractTablistHearts", heartsDesc)) {
            throw new IllegalArgumentException(
                "Required PlayerTabOverlay extractContents/extractPingIcon/extractTablistHearts method missing");
        }
        String healthStateInternal = CLS_PLAYER_TAB_OVERLAY + "$HealthState";
        java.lang.constant.ClassDesc cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_PLAYER_TAB_OVERLAY);
        java.lang.constant.ClassDesc cdAccess = java.lang.constant.ClassDesc.ofInternalName(PLAYER_TAB_ACCESS);
        java.lang.constant.ClassDesc cdHudPhases = java.lang.constant.ClassDesc.ofInternalName(HUD_PHASES);
        java.lang.constant.ClassDesc cdPlayerInfo =
            java.lang.constant.ClassDesc.ofInternalName("net/minecraft/client/multiplayer/PlayerInfo");
        java.lang.constant.ClassDesc cdGameProfile =
            java.lang.constant.ClassDesc.ofInternalName("com/mojang/authlib/GameProfile");
        java.lang.constant.ClassDesc cdHealthState =
            java.lang.constant.ClassDesc.ofInternalName(healthStateInternal);
        java.lang.constant.MethodTypeDesc mtdList = java.lang.constant.MethodTypeDesc.ofDescriptor("()Ljava/util/List;");
        java.lang.constant.MethodTypeDesc mtdUuid = java.lang.constant.MethodTypeDesc.ofDescriptor(uuidDesc);
        java.lang.constant.MethodTypeDesc mtdExtraWidth = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/gui/components/PlayerTabOverlay;Ljava/util/List;)I");
        java.lang.constant.MethodTypeDesc mtdOnPing = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/gui/components/PlayerTabOverlay;Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIILnet/minecraft/client/multiplayer/PlayerInfo;)Z");
        java.lang.constant.MethodTypeDesc mtdOnHearts = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Ljava/util/UUID;IIIIIZ)Z");
        int pubSynth = java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_SYNTHETIC;
        java.util.List<java.lang.constant.ClassDesc> ifaces = new java.util.ArrayList<>();
        for (java.lang.classfile.constantpool.ClassEntry ie : model.interfaces()) {
            ifaces.add(ie.asSymbol());
        }
        if (needAccess) {
            ifaces.add(cdAccess);
        }
        int[] widthHits = new int[1];
        int[] heartsHits = new int[1];
        byte[] out = cf.transformClass(model, new java.lang.classfile.ClassTransform() {
            @Override
            public void accept(java.lang.classfile.ClassBuilder cb, java.lang.classfile.ClassElement ce) {
                if (needAccess && ce instanceof java.lang.classfile.Interfaces) {
                    return;
                }
                if (ce instanceof java.lang.classfile.MethodModel mm) {
                    String mn = mm.methodName().stringValue();
                    String md = mm.methodType().stringValue();
                    if (needContents && "extractContents".equals(mn) && contentsDesc.equals(md)) {
                        cb.transformMethod(mm, java.lang.classfile.MethodTransform.transformingCode(
                            new java.lang.classfile.CodeTransform() {
                                private boolean sawGetInfos;
                                private int infosSlot = -1;

                                @Override
                                public void accept(java.lang.classfile.CodeBuilder c, java.lang.classfile.CodeElement e) {
                                    if (sawGetInfos && e instanceof java.lang.classfile.Instruction) {
                                        sawGetInfos = false;
                                        if (e instanceof java.lang.classfile.instruction.StoreInstruction si
                                            && si.typeKind() == java.lang.classfile.TypeKind.REFERENCE) {
                                            infosSlot = si.slot();
                                        }
                                    }
                                    if (infosSlot < 0
                                        && e instanceof java.lang.classfile.instruction.InvokeInstruction ii
                                        && CLS_PLAYER_TAB_OVERLAY.equals(ii.owner().asInternalName())
                                        && "getPlayerInfos".equals(ii.name().stringValue())
                                        && "()Ljava/util/List;".equals(ii.type().stringValue())) {
                                        sawGetInfos = true;
                                    }
                                    c.with(e);
                                    if (e instanceof java.lang.classfile.instruction.ConstantInstruction.ArgumentConstantInstruction ci
                                        && ci.opcode() == java.lang.classfile.Opcode.BIPUSH
                                        && ci.constantValue() instanceof Integer iv
                                        && iv.intValue() == 13) {
                                        if (infosSlot < 0) {
                                            throw new IllegalArgumentException(
                                                "PlayerTabOverlay.extractContents playerInfos local not found before ping width 13");
                                        }
                                        c.aload(0)
                                            .aload(infosSlot)
                                            .invokestatic(cdHudPhases, "tabPingExtraWidth", mtdExtraWidth)
                                            .iadd();
                                        widthHits[0]++;
                                    }
                                }
                            }));
                        return;
                    }
                    if (needPing && "extractPingIcon".equals(mn) && pingDesc.equals(md)) {
                        cb.transformMethod(mm, java.lang.classfile.MethodTransform.transformingCode(
                            new java.lang.classfile.CodeTransform() {
                                @Override
                                public void atStart(java.lang.classfile.CodeBuilder c) {
                                    java.lang.classfile.Label cont = c.newLabel();
                                    c.aload(0)
                                        .aload(1)
                                        .iload(2)
                                        .iload(3)
                                        .iload(4)
                                        .aload(5)
                                        .invokestatic(cdHudPhases, "onTabPingIcon", mtdOnPing)
                                        .ifeq(cont)
                                        .return_()
                                        .labelBinding(cont);
                                }

                                @Override
                                public void accept(java.lang.classfile.CodeBuilder c, java.lang.classfile.CodeElement e) {
                                    c.with(e);
                                }
                            }));
                        return;
                    }
                    if (needHearts && "extractTablistHearts".equals(mn) && heartsDesc.equals(md)) {
                        cb.transformMethod(mm, java.lang.classfile.MethodTransform.transformingCode(
                            new java.lang.classfile.CodeTransform() {
                                private boolean sawHealthCast;
                                private int healthSlot = -1;
                                private boolean sawIsBlinking;

                                @Override
                                public void accept(java.lang.classfile.CodeBuilder c, java.lang.classfile.CodeElement e) {
                                    boolean injectAfter = false;
                                    int blinkSlot = -1;
                                    if (e instanceof java.lang.classfile.Instruction) {
                                        if (sawHealthCast) {
                                            sawHealthCast = false;
                                            if (e instanceof java.lang.classfile.instruction.StoreInstruction si
                                                && si.typeKind() == java.lang.classfile.TypeKind.REFERENCE) {
                                                healthSlot = si.slot();
                                            }
                                        }
                                        if (sawIsBlinking) {
                                            sawIsBlinking = false;
                                            if (e instanceof java.lang.classfile.instruction.StoreInstruction si
                                                && si.typeKind() == java.lang.classfile.TypeKind.INT) {
                                                blinkSlot = si.slot();
                                                injectAfter = true;
                                            }
                                        }
                                        if (healthSlot < 0
                                            && e instanceof java.lang.classfile.instruction.TypeCheckInstruction tci
                                            && tci.opcode() == java.lang.classfile.Opcode.CHECKCAST
                                            && healthStateInternal.equals(tci.type().asInternalName())) {
                                            sawHealthCast = true;
                                        }
                                        if (e instanceof java.lang.classfile.instruction.InvokeInstruction ii
                                            && healthStateInternal.equals(ii.owner().asInternalName())
                                            && "isBlinking".equals(ii.name().stringValue())
                                            && "(J)Z".equals(ii.type().stringValue())) {
                                            sawIsBlinking = true;
                                        }
                                    }
                                    c.with(e);
                                    if (injectAfter) {
                                        if (healthSlot < 0) {
                                            throw new IllegalArgumentException(
                                                "PlayerTabOverlay.extractTablistHearts HealthState local not found");
                                        }
                                        java.lang.classfile.Label cont = c.newLabel();
                                        c.aload(5)
                                            .aload(4)
                                            .iload(2)
                                            .iload(1)
                                            .iload(3)
                                            .iload(2)
                                            .isub()
                                            .iload(6)
                                            .aload(healthSlot)
                                            .invokevirtual(cdHealthState, "displayedValue",
                                                java.lang.constant.MethodTypeDesc.ofDescriptor("()I"))
                                            .iload(blinkSlot)
                                            .invokestatic(cdHudPhases, "onTablistHearts", mtdOnHearts)
                                            .ifeq(cont)
                                            .return_()
                                            .labelBinding(cont);
                                        heartsHits[0]++;
                                    }
                                }
                            }));
                        return;
                    }
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(java.lang.classfile.ClassBuilder cb) {
                if (needAccess) {
                    cb.withInterfaceSymbols(ifaces);
                }
                if (needInfos) {
                    cb.withMethodBody("marrow$playerInfos", mtdList, pubSynth,
                        c -> c.aload(0).invokevirtual(cdSelf, "getPlayerInfos", mtdList).areturn());
                }
                if (needUuid) {
                    cb.withMethodBody("marrow$playerInfoUuid", mtdUuid, pubSynth, c -> {
                        java.lang.classfile.Label popNull = c.newLabel();
                        java.lang.classfile.Label retNull = c.newLabel();
                        c.aload(1)
                            .instanceOf(cdPlayerInfo)
                            .ifeq(retNull)
                            .aload(1)
                            .checkcast(cdPlayerInfo)
                            .invokevirtual(cdPlayerInfo, "getProfile",
                                java.lang.constant.MethodTypeDesc.ofDescriptor("()Lcom/mojang/authlib/GameProfile;"))
                            .dup()
                            .ifnull(popNull)
                            .invokevirtual(cdGameProfile, "id",
                                java.lang.constant.MethodTypeDesc.ofDescriptor("()Ljava/util/UUID;"))
                            .areturn()
                            .labelBinding(popNull)
                            .pop()
                            .labelBinding(retNull)
                            .aconst_null()
                            .areturn();
                    });
                }
            }
        });
        if (needContents && widthHits[0] != 1) {
            throw new IllegalArgumentException(
                "Expected exactly 1 ping-width bipush 13 in PlayerTabOverlay.extractContents, found " + widthHits[0]);
        }
        if (needHearts && heartsHits[0] != 1) {
            throw new IllegalArgumentException(
                "Expected exactly 1 HealthState.isBlinking store in PlayerTabOverlay.extractTablistHearts, found " + heartsHits[0]);
        }
        return out;
    }

    /**
     * Implements {@link LocalSkinAccess} on {@code net.minecraft.client.Minecraft} with zero
     * reflection and no {@code authlib} compile dependency.
     */
    static byte[] patchLocalSkinAccess(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, LOCAL_SKIN_ACCESS)) {
            return null;
        }
        String cfDesc = "Ljava/util/concurrent/CompletableFuture;";
        String smDesc = "Lnet/minecraft/client/resources/SkinManager;";
        if (!hasField(model, "profileFuture", cfDesc)
            || !hasField(model, "skinManager", smDesc)
            || !hasMethod(model, "getUser", "()Lnet/minecraft/client/User;")
            || !hasMethod(model, "isLocalPlayer", "(Ljava/util/UUID;)Z")) {
            throw new IllegalArgumentException(
                "Required Minecraft profileFuture/skinManager/isLocalPlayer member missing for LocalSkinAccess");
        }
        java.lang.constant.ClassDesc cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_MINECRAFT);
        java.lang.constant.ClassDesc cdAccess = java.lang.constant.ClassDesc.ofInternalName(LOCAL_SKIN_ACCESS);
        java.lang.constant.ClassDesc cdFuture = java.lang.constant.ClassDesc.ofDescriptor(cfDesc);
        java.lang.constant.ClassDesc cdSkinMgr = java.lang.constant.ClassDesc.ofDescriptor(smDesc);
        java.lang.constant.ClassDesc cdProfileResult =
            java.lang.constant.ClassDesc.ofInternalName("com/mojang/authlib/services/ProfileResult");
        java.lang.constant.ClassDesc cdGameProfile =
            java.lang.constant.ClassDesc.ofInternalName("com/mojang/authlib/GameProfile");
        int pubSynth = java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_SYNTHETIC;
        java.util.List<java.lang.constant.ClassDesc> ifaces = new java.util.ArrayList<>();
        for (java.lang.classfile.constantpool.ClassEntry ie : model.interfaces()) {
            ifaces.add(ie.asSymbol());
        }
        ifaces.add(cdAccess);
        return cf.transformClass(model, new java.lang.classfile.ClassTransform() {
            @Override
            public void accept(java.lang.classfile.ClassBuilder cb, java.lang.classfile.ClassElement ce) {
                if (ce instanceof java.lang.classfile.Interfaces) {
                    return;
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(java.lang.classfile.ClassBuilder cb) {
                cb.withInterfaceSymbols(ifaces);
                cb.withMethodBody(
                    "marrow$profileFuture",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("()Ljava/util/concurrent/CompletableFuture;"),
                    pubSynth,
                    c -> c.aload(0).getfield(cdSelf, "profileFuture", cdFuture).areturn());
                cb.withMethodBody(
                    "marrow$createOwnSkinLookup",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)Ljava/util/function/Supplier;"),
                    pubSynth,
                    c -> {
                        java.lang.classfile.Label retNull = c.newLabel();
                        c.aload(1)
                            .instanceOf(cdProfileResult)
                            .ifeq(retNull)
                            .aload(0)
                            .getfield(cdSelf, "skinManager", cdSkinMgr)
                            .astore(2)
                            .aload(2)
                            .ifnull(retNull)
                            .aload(0)
                            .invokevirtual(cdSelf, "getUser",
                                java.lang.constant.MethodTypeDesc.ofDescriptor("()Lnet/minecraft/client/User;"))
                            .ifnull(retNull)
                            .aload(1)
                            .checkcast(cdProfileResult)
                            .invokevirtual(cdProfileResult, "profile",
                                java.lang.constant.MethodTypeDesc.ofDescriptor("()Lcom/mojang/authlib/GameProfile;"))
                            .astore(3)
                            .aload(3)
                            .ifnull(retNull)
                            .aload(3)
                            .invokevirtual(cdGameProfile, "id",
                                java.lang.constant.MethodTypeDesc.ofDescriptor("()Ljava/util/UUID;"))
                            .astore(4)
                            .aload(4)
                            .ifnull(retNull)
                            .aload(0)
                            .aload(4)
                            .invokevirtual(cdSelf, "isLocalPlayer",
                                java.lang.constant.MethodTypeDesc.ofDescriptor("(Ljava/util/UUID;)Z"))
                            .ifeq(retNull)
                            .aload(2)
                            .aload(3)
                            .iconst_0()
                            .invokevirtual(cdSkinMgr, "createLookup",
                                java.lang.constant.MethodTypeDesc.ofDescriptor(
                                    "(Lcom/mojang/authlib/GameProfile;Z)Ljava/util/function/Supplier;"))
                            .areturn()
                            .labelBinding(retNull)
                            .aconst_null()
                            .areturn();
                    });
            }
        });
    }

    /** Implements {@link MountScreenAccess} returning {@code AbstractMountInventoryScreen.mount}. */
    static byte[] patchMountScreenAccess(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, MOUNT_SCREEN_ACCESS)) {
            return null;
        }
        if (!hasField(model, "mount", "Lnet/minecraft/world/entity/LivingEntity;")) {
            throw new IllegalArgumentException(
                "Required AbstractMountInventoryScreen.mount field missing for MountScreenAccess");
        }
        java.lang.constant.ClassDesc cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_ABSTRACT_MOUNT_INVENTORY_SCREEN);
        java.lang.constant.ClassDesc cdAccess = java.lang.constant.ClassDesc.ofInternalName(MOUNT_SCREEN_ACCESS);
        java.lang.constant.ClassDesc cdLiving = java.lang.constant.ClassDesc.ofInternalName(CLS_LIVING_ENTITY);
        int pubSynth = java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_SYNTHETIC;
        java.util.List<java.lang.constant.ClassDesc> ifaces = new java.util.ArrayList<>();
        for (java.lang.classfile.constantpool.ClassEntry ie : model.interfaces()) {
            ifaces.add(ie.asSymbol());
        }
        ifaces.add(cdAccess);
        return cf.transformClass(model, new java.lang.classfile.ClassTransform() {
            @Override
            public void accept(java.lang.classfile.ClassBuilder cb, java.lang.classfile.ClassElement ce) {
                if (ce instanceof java.lang.classfile.Interfaces) {
                    return;
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(java.lang.classfile.ClassBuilder cb) {
                cb.withInterfaceSymbols(ifaces);
                cb.withMethodBody("marrow$mount", java.lang.constant.MethodTypeDesc.ofDescriptor("()Ljava/lang/Object;"), pubSynth,
                    c -> c.aload(0).getfield(cdSelf, "mount", cdLiving).areturn());
            }
        });
    }

    /**
     * Replaces {@code instanceof ShieldItem} inside
     * {@code FirstPersonHandsAndItemsRenderer.submitArmWithItem} with
     * {@code Mc264EntityTraitsClient.isShieldOrNoBlockTransform(Object)} for
     * {@code MITX_FLAG_NO_BLOCK_TRANSFORM}.
     */
    static byte[] patchFirstPersonHandsShieldCheck(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel cm = cf.parse(classBytes);
        boolean[] changed = { false };
        java.lang.constant.ClassDesc owner = java.lang.constant.ClassDesc.ofInternalName(ENTITY_TRAITS_CLIENT);
        java.lang.constant.MethodTypeDesc mtd = java.lang.constant.MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)Z");
        byte[] out = cf.transformClass(cm, (cb, el) -> {
            if (el instanceof java.lang.classfile.MethodModel mm
                && "submitArmWithItem".equals(mm.methodName().stringValue())
                && mm.code().isPresent()) {
                cb.transformMethod(mm, (mb, mel) -> {
                    if (mel instanceof java.lang.classfile.CodeModel code) {
                        mb.transformCode(code, (codeB, cel) -> {
                            if (cel instanceof java.lang.classfile.instruction.TypeCheckInstruction tci
                                && tci.opcode() == java.lang.classfile.Opcode.INSTANCEOF
                                && "net/minecraft/world/item/ShieldItem".equals(tci.type().asInternalName())) {
                                codeB.invokestatic(owner, "isShieldOrNoBlockTransform", mtd);
                                changed[0] = true;
                                return;
                            }
                            codeB.with(cel);
                        });
                        return;
                    }
                    mb.with(mel);
                });
                return;
            }
            cb.with(el);
        });
        return changed[0] ? out : null;
    }

    /** Implements {@link EntityRenderStateAccess} with a synthetic {@code int marrow$entityId} field. */
    static byte[] patchLivingEntityRenderStateAccess(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, ENTITY_RENDER_STATE_ACCESS)) {
            return null;
        }
        java.lang.constant.ClassDesc cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_LIVING_ENTITY_RENDER_STATE);
        java.lang.constant.ClassDesc cdAccess = java.lang.constant.ClassDesc.ofInternalName(ENTITY_RENDER_STATE_ACCESS);
        java.lang.constant.ClassDesc cdInt = java.lang.constant.ConstantDescs.CD_int;
        boolean addField = !hasField(model, "marrow$entityId", "I");
        int privSynth = java.lang.classfile.ClassFile.ACC_PRIVATE | java.lang.classfile.ClassFile.ACC_SYNTHETIC;
        int pubSynth = java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_SYNTHETIC;
        java.util.List<java.lang.constant.ClassDesc> ifaces = new java.util.ArrayList<>();
        for (java.lang.classfile.constantpool.ClassEntry ie : model.interfaces()) {
            ifaces.add(ie.asSymbol());
        }
        ifaces.add(cdAccess);
        return cf.transformClass(model, new java.lang.classfile.ClassTransform() {
            @Override
            public void accept(java.lang.classfile.ClassBuilder cb, java.lang.classfile.ClassElement ce) {
                if (ce instanceof java.lang.classfile.Interfaces) {
                    return;
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(java.lang.classfile.ClassBuilder cb) {
                cb.withInterfaceSymbols(ifaces);
                if (addField) {
                    cb.withField("marrow$entityId", cdInt, privSynth);
                }
                cb.withMethodBody("marrow$entityId", java.lang.constant.MethodTypeDesc.ofDescriptor("()I"), pubSynth,
                    c -> c.aload(0).getfield(cdSelf, "marrow$entityId", cdInt).ireturn());
                cb.withMethodBody("marrow$setEntityId", java.lang.constant.MethodTypeDesc.ofDescriptor("(I)V"), pubSynth,
                    c -> c.aload(0).iload(1).putfield(cdSelf, "marrow$entityId", cdInt).return_());
            }
        });
    }

    /**
     * Patches {@code ChatComponent.forEachLine} so the {@code float} returned by package-private
     * {@code ChatComponent$AlphaCalculator.calculate(GuiMessage$Line)} is multiplied by
     * {@code Mc264ChatPolicy.filterLineAlpha(float, GuiMessage$Line)} (#1678). Idempotent.
     */
    static byte[] patchChatComponentLineAlpha(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(classBytes);
        String calcOwner = "net/minecraft/client/gui/components/ChatComponent$AlphaCalculator";
        String calcDesc = "(Lnet/minecraft/client/multiplayer/chat/GuiMessage$Line;)F";
        boolean found = false;
        boolean already = false;
        for (java.lang.classfile.MethodModel mm : model.methods()) {
            if (!"forEachLine".equals(mm.methodName().stringValue()) || mm.code().isEmpty()) {
                continue;
            }
            for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                    if (calcOwner.equals(ii.owner().asInternalName())
                        && "calculate".equals(ii.name().stringValue())
                        && calcDesc.equals(ii.typeSymbol().descriptorString())) {
                        found = true;
                    } else if (CHAT_POLICY.equals(ii.owner().asInternalName())
                        && "filterLineAlpha".equals(ii.name().stringValue())) {
                        already = true;
                    }
                }
            }
        }
        if (!found) {
            throw new IllegalArgumentException("ChatComponent.forEachLine AlphaCalculator.calculate not found");
        }
        if (already) {
            return null;
        }
        java.lang.constant.ClassDesc cdPolicy = java.lang.constant.ClassDesc.ofInternalName(CHAT_POLICY);
        java.lang.constant.MethodTypeDesc mtd = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(FLnet/minecraft/client/multiplayer/chat/GuiMessage$Line;)F");
        int[] patchedCount = new int[1];
        byte[] out = cf.transformClass(model, java.lang.classfile.ClassTransform.transformingMethodBodies(
            mm -> "forEachLine".equals(mm.methodName().stringValue()),
            new java.lang.classfile.CodeTransform() {
                int lastAloadSlot = -1;
                @Override
                public void accept(java.lang.classfile.CodeBuilder cb, java.lang.classfile.CodeElement ce) {
                    cb.with(ce);
                    if (ce instanceof java.lang.classfile.instruction.LoadInstruction li
                        && li.typeKind() == java.lang.classfile.TypeKind.REFERENCE) {
                        lastAloadSlot = li.slot();
                    } else if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii
                        && calcOwner.equals(ii.owner().asInternalName())
                        && "calculate".equals(ii.name().stringValue())
                        && calcDesc.equals(ii.typeSymbol().descriptorString())) {
                        if (lastAloadSlot < 0) {
                            throw new IllegalArgumentException("Missing GuiMessage$Line aload before AlphaCalculator.calculate");
                        }
                        cb.aload(lastAloadSlot);
                        cb.invokestatic(cdPolicy, "filterLineAlpha", mtd);
                        patchedCount[0]++;
                        lastAloadSlot = -1;
                    } else if (ce instanceof java.lang.classfile.Instruction) {
                        lastAloadSlot = -1;
                    }
                }
            }
        ));
        if (patchedCount[0] != 1) {
            throw new IllegalArgumentException("Expected 1 AlphaCalculator.calculate site in forEachLine, got " + patchedCount[0]);
        }
        return out;
    }

    /**
     * Replaces the hardcoded {@code 100} ({@code MAX_CHAT_HISTORY}) constant in
     * {@code ChatComponent.addMessageToDisplayQueue}, {@code addMessageToQueue}, and
     * {@code addRecentChat} with {@code Mc264ChatPolicy.historyLimit()} (idempotent, fail-loud).
     * {@code <init>}'s {@code new ArrayListDeque(100)} is only the initial capacity and grows
     * dynamically, so it is left untouched.
     */
    static byte[] patchChatComponentHistoryLimit(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(classBytes);
        String msgDesc = "(Lnet/minecraft/client/multiplayer/chat/GuiMessage;)V";
        String strDesc = "(Ljava/lang/String;)V";
        int found = 0;
        int already = 0;
        for (java.lang.classfile.MethodModel mm : model.methods()) {
            String n = mm.methodName().stringValue();
            String d = mm.methodType().stringValue();
            boolean target = (("addMessageToDisplayQueue".equals(n) || "addMessageToQueue".equals(n)) && msgDesc.equals(d))
                || ("addRecentChat".equals(n) && strDesc.equals(d));
            if (!target) {
                continue;
            }
            found++;
            if (mm.code().isPresent()) {
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii
                        && CHAT_POLICY.equals(ii.owner().asInternalName())
                        && "historyLimit".equals(ii.name().stringValue())) {
                        already++;
                        break;
                    }
                }
            }
        }
        if (found != 3) {
            throw new IllegalArgumentException("ChatComponent history-limit methods missing (found=" + found + ")");
        }
        if (already == 3) {
            return null;
        }
        java.lang.constant.ClassDesc cdPolicy = java.lang.constant.ClassDesc.ofInternalName(CHAT_POLICY);
        java.lang.constant.MethodTypeDesc mtd = java.lang.constant.MethodTypeDesc.ofDescriptor("()I");
        int[] replaced = new int[1];
        byte[] out = cf.transformClass(model, java.lang.classfile.ClassTransform.transformingMethodBodies(
            mm -> {
                String n = mm.methodName().stringValue();
                String d = mm.methodType().stringValue();
                return (("addMessageToDisplayQueue".equals(n) || "addMessageToQueue".equals(n)) && msgDesc.equals(d))
                    || ("addRecentChat".equals(n) && strDesc.equals(d));
            },
            (cb, ce) -> {
                if (ce instanceof java.lang.classfile.instruction.ConstantInstruction ci
                    && Integer.valueOf(100).equals(ci.constantValue())) {
                    cb.invokestatic(cdPolicy, "historyLimit", mtd);
                    replaced[0]++;
                } else {
                    cb.with(ce);
                }
            }));
        if (replaced[0] + already != 3) {
            throw new IllegalArgumentException(
                "ChatComponent expected 3 MAX_CHAT_HISTORY=100 constants, replaced=" + replaced[0] + " already=" + already);
        }
        return out;
    }

    /**
     * Prepends {@code newScreen = Mc264ScreenHooks.onGuiSetScreen(this, newScreen)} at the head of
     * {@code Gui.setScreen(Screen)} so {@code HOOK_SCREEN_LIFECYCLE} can replace an opening vanilla
     * screen synchronously with zero 1-frame flash.
     */
    static byte[] patchGuiSetScreen(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(classBytes);
        String desc = "(Lnet/minecraft/client/gui/screens/Screen;)V";
        boolean found = false;
        for (java.lang.classfile.MethodModel mm : model.methods()) {
            if ("setScreen".equals(mm.methodName().stringValue()) && desc.equals(mm.methodType().stringValue())) {
                found = true;
                if (mm.code().isPresent()) {
                    for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                        if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii
                            && SCREEN_HOOKS.equals(ii.owner().asInternalName())
                            && "onGuiSetScreen".equals(ii.name().stringValue())) {
                            return null;
                        }
                    }
                }
            }
        }
        if (!found) {
            throw new IllegalArgumentException("Gui.setScreen(Screen) missing for Mc264ScreenHooks");
        }
        java.lang.constant.ClassDesc cdHooks = java.lang.constant.ClassDesc.ofInternalName(SCREEN_HOOKS);
        java.lang.constant.MethodTypeDesc mtd = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/gui/Gui;Lnet/minecraft/client/gui/screens/Screen;)Lnet/minecraft/client/gui/screens/Screen;");
        java.lang.constant.MethodTypeDesc mtdRemoved = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/gui/screens/Screen;)V");
        java.lang.constant.MethodTypeDesc mtdInit = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/gui/screens/Screen;II)V");
        int[] removedHits = new int[1];
        int[] initHits = new int[1];
        byte[] out = cf.transformClass(model, java.lang.classfile.ClassTransform.transformingMethodBodies(
            mm -> "setScreen".equals(mm.methodName().stringValue()) && desc.equals(mm.methodType().stringValue()),
            new java.lang.classfile.CodeTransform() {
                @Override
                public void atStart(java.lang.classfile.CodeBuilder cb) {
                    cb.aload(0).aload(1).invokestatic(cdHooks, "onGuiSetScreen", mtd).astore(1);
                }

                @Override
                public void accept(java.lang.classfile.CodeBuilder cb, java.lang.classfile.CodeElement ce) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii
                        && CLS_SCREEN.equals(ii.owner().asInternalName())) {
                        String name = ii.name().stringValue();
                        String idesc = ii.typeSymbol().descriptorString();
                        if ("removed".equals(name) && "()V".equals(idesc)) {
                            removedHits[0]++;
                            cb.invokestatic(cdHooks, "invokeScreenRemoved", mtdRemoved);
                            return;
                        }
                        if ("init".equals(name) && "(II)V".equals(idesc)) {
                            initHits[0]++;
                            cb.invokestatic(cdHooks, "invokeScreenInit", mtdInit);
                            return;
                        }
                    }
                    cb.with(ce);
                }
            }));
        if (removedHits[0] != 1 || initHits[0] != 1) {
            throw new IllegalArgumentException(
                "Gui.setScreen(Screen) removed/init redirect mismatch: removed="
                    + removedHits[0] + " init=" + initHits[0]);
        }
        return out;
    }

    /** Implements {@link ScreenAccess} on {@code Screen} with zero reflection. */
    static byte[] patchScreenAccess(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, SCREEN_ACCESS)) {
            return null;
        }
        String gel = "net/minecraft/client/gui/components/events/GuiEventListener";
        String addDesc = "(L" + gel + ";)L" + gel + ";";
        String remDesc = "(L" + gel + ";)V";
        if (!hasMethod(model, "addRenderableWidget", addDesc)
            || !hasMethod(model, "removeWidget", remDesc)
            || !hasMethod(model, "rebuildWidgets", "()V")) {
            throw new IllegalArgumentException("Required Screen method missing for ScreenAccess");
        }
        java.lang.constant.ClassDesc cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_SCREEN);
        java.lang.constant.ClassDesc cdAccess = java.lang.constant.ClassDesc.ofInternalName(SCREEN_ACCESS);
        java.lang.constant.ClassDesc cdGel = java.lang.constant.ClassDesc.ofInternalName(gel);
        int pubSynth = java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_SYNTHETIC;
        java.util.List<java.lang.constant.ClassDesc> ifaces = new java.util.ArrayList<>();
        for (java.lang.classfile.constantpool.ClassEntry ie : model.interfaces()) {
            ifaces.add(ie.asSymbol());
        }
        ifaces.add(cdAccess);
        return cf.transformClass(model, new java.lang.classfile.ClassTransform() {
            @Override
            public void accept(java.lang.classfile.ClassBuilder cb, java.lang.classfile.ClassElement ce) {
                if (ce instanceof java.lang.classfile.Interfaces) return;
                cb.with(ce);
            }

            @Override
            public void atEnd(java.lang.classfile.ClassBuilder cb) {
                cb.withInterfaceSymbols(ifaces);
                cb.withMethodBody("marrow$addRenderableWidget",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)V"),
                    pubSynth,
                    c -> c.aload(0).aload(1).checkcast(cdGel)
                        .invokevirtual(cdSelf, "addRenderableWidget", java.lang.constant.MethodTypeDesc.ofDescriptor(addDesc))
                        .pop().return_());
                cb.withMethodBody("marrow$removeWidget",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)V"),
                    pubSynth,
                    c -> c.aload(0).aload(1).checkcast(cdGel)
                        .invokevirtual(cdSelf, "removeWidget", java.lang.constant.MethodTypeDesc.ofDescriptor(remDesc))
                        .return_());
                cb.withMethodBody("marrow$rebuildWidgets",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("()V"),
                    pubSynth,
                    c -> c.aload(0)
                        .invokevirtual(cdSelf, "rebuildWidgets", java.lang.constant.MethodTypeDesc.ofDescriptor("()V"))
                        .return_());
            }
        });
    }

    /** Implements {@link OptionsSubScreenAccess} on {@code OptionsSubScreen} with zero reflection. */
    static byte[] patchOptionsSubScreenAccess(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, OPTIONS_SUB_SCREEN_ACCESS)) {
            return null;
        }
        String scrDesc = "Lnet/minecraft/client/gui/screens/Screen;";
        if (!hasField(model, "lastScreen", scrDesc)) {
            throw new IllegalArgumentException("OptionsSubScreen.lastScreen missing for OptionsSubScreenAccess");
        }
        java.lang.constant.ClassDesc cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_OPTIONS_SUB_SCREEN);
        java.lang.constant.ClassDesc cdAccess = java.lang.constant.ClassDesc.ofInternalName(OPTIONS_SUB_SCREEN_ACCESS);
        java.lang.constant.ClassDesc cdScr = java.lang.constant.ClassDesc.ofDescriptor(scrDesc);
        int pubSynth = java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_SYNTHETIC;
        java.util.List<java.lang.constant.ClassDesc> ifaces = new java.util.ArrayList<>();
        for (java.lang.classfile.constantpool.ClassEntry ie : model.interfaces()) {
            ifaces.add(ie.asSymbol());
        }
        ifaces.add(cdAccess);
        return cf.transformClass(model, new java.lang.classfile.ClassTransform() {
            @Override
            public void accept(java.lang.classfile.ClassBuilder cb, java.lang.classfile.ClassElement ce) {
                if (ce instanceof java.lang.classfile.Interfaces) return;
                cb.with(ce);
            }

            @Override
            public void atEnd(java.lang.classfile.ClassBuilder cb) {
                cb.withInterfaceSymbols(ifaces);
                cb.withMethodBody("marrow$getLastScreen",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("()Ljava/lang/Object;"),
                    pubSynth,
                    c -> c.aload(0).getfield(cdSelf, "lastScreen", cdScr).areturn());
            }
        });
    }

    /**
     * Strips {@code ACC_FINAL} from {@code BlockBehaviour$BlockStateBase.lightEmission} and
     * implements {@code MarrowBlockStateLightAccess.marrow$setLightEmission(int)} so vanilla block
     * light overrides mutate the backing field directly with zero reflection and zero per-call
     * overhead on the lighting hot path.
     */
    static byte[] patchBlockStateLightAccess(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, IFACE_BLOCK_STATE_LIGHT_ACCESS)) {
            return null;
        }
        boolean foundField = false;
        for (java.lang.classfile.FieldModel fm : model.fields()) {
            if ("lightEmission".equals(fm.fieldName().stringValue())
                && "I".equals(fm.fieldType().stringValue())
                && (fm.flags().flagsMask() & java.lang.classfile.ClassFile.ACC_STATIC) == 0) {
                foundField = true;
                break;
            }
        }
        if (!foundField) {
            throw new IllegalArgumentException(
                "Required instance field BlockStateBase.lightEmission:I missing for MarrowBlockStateLightAccess");
        }
        java.lang.constant.ClassDesc cdSelf = model.thisClass().asSymbol();
        java.lang.constant.ClassDesc cdAccess = java.lang.constant.ClassDesc.ofInternalName(IFACE_BLOCK_STATE_LIGHT_ACCESS);
        int pubSynth = java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_SYNTHETIC;
        java.util.List<java.lang.constant.ClassDesc> ifaces = new java.util.ArrayList<>();
        for (java.lang.classfile.constantpool.ClassEntry ie : model.interfaces()) {
            ifaces.add(ie.asSymbol());
        }
        ifaces.add(cdAccess);
        return cf.transformClass(model, new java.lang.classfile.ClassTransform() {
            @Override
            public void accept(java.lang.classfile.ClassBuilder cb, java.lang.classfile.ClassElement ce) {
                if (ce instanceof java.lang.classfile.Interfaces) {
                    return;
                }
                if (ce instanceof java.lang.classfile.FieldModel fm
                    && "lightEmission".equals(fm.fieldName().stringValue())
                    && "I".equals(fm.fieldType().stringValue())
                    && (fm.flags().flagsMask() & java.lang.classfile.ClassFile.ACC_STATIC) == 0) {
                    int flags = fm.flags().flagsMask() & ~java.lang.classfile.ClassFile.ACC_FINAL;
                    cb.withField(fm.fieldName(), fm.fieldType(), fb -> {
                        for (java.lang.classfile.FieldElement fe : fm) {
                            if (fe instanceof java.lang.classfile.AccessFlags) {
                                continue;
                            }
                            fb.with(fe);
                        }
                        fb.withFlags(flags);
                    });
                    return;
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(java.lang.classfile.ClassBuilder cb) {
                cb.withInterfaceSymbols(ifaces);
                cb.withMethodBody("marrow$setLightEmission",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("(I)V"),
                    pubSynth,
                    c -> c.aload(0).iload(1)
                        .putfield(cdSelf, "lightEmission", java.lang.constant.ConstantDescs.CD_int)
                        .return_());
            }
        });
    }
    static byte[] patchOptionsAccess(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, OPTIONS_ACCESS)) {
            return null;
        }
        String kmArrDesc = "[Lnet/minecraft/client/KeyMapping;";
        String fileDesc = "Ljava/io/File;";
        if (!hasField(model, "keyMappings", kmArrDesc) || !hasField(model, "optionsFile", fileDesc)) {
            throw new IllegalArgumentException("Required Options field missing for OptionsAccess");
        }
        java.lang.constant.ClassDesc cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_OPTIONS);
        java.lang.constant.ClassDesc cdAccess = java.lang.constant.ClassDesc.ofInternalName(OPTIONS_ACCESS);
        java.lang.constant.ClassDesc cdKmArr = java.lang.constant.ClassDesc.ofDescriptor(kmArrDesc);
        java.lang.constant.ClassDesc cdFile = java.lang.constant.ClassDesc.ofInternalName("java/io/File");
        int pubSynth = java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_SYNTHETIC;
        java.util.List<java.lang.constant.ClassDesc> ifaces = new java.util.ArrayList<>();
        for (java.lang.classfile.constantpool.ClassEntry ie : model.interfaces()) {
            ifaces.add(ie.asSymbol());
        }
        ifaces.add(cdAccess);
        return cf.transformClass(model, new java.lang.classfile.ClassTransform() {
            @Override
            public void accept(java.lang.classfile.ClassBuilder cb, java.lang.classfile.ClassElement ce) {
                if (ce instanceof java.lang.classfile.Interfaces) {
                    return;
                }
                if (ce instanceof java.lang.classfile.FieldModel fm
                    && "keyMappings".equals(fm.fieldName().stringValue())
                    && kmArrDesc.equals(fm.fieldType().stringValue())) {
                    int flags = fm.flags().flagsMask() & ~java.lang.classfile.ClassFile.ACC_FINAL;
                    cb.withField(fm.fieldName(), fm.fieldType(), fb -> {
                        for (java.lang.classfile.FieldElement fe : fm) {
                            if (fe instanceof java.lang.classfile.AccessFlags) {
                                continue;
                            }
                            fb.with(fe);
                        }
                        fb.withFlags(flags);
                    });
                    return;
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(java.lang.classfile.ClassBuilder cb) {
                cb.withInterfaceSymbols(ifaces);
                cb.withMethodBody("marrow$setKeyMappings",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)V"),
                    pubSynth,
                    c -> c.aload(0).aload(1).checkcast(cdKmArr).putfield(cdSelf, "keyMappings", cdKmArr).return_());
                cb.withMethodBody("marrow$optionsFile",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("()Ljava/io/File;"),
                    pubSynth,
                    c -> c.aload(0).getfield(cdSelf, "optionsFile", cdFile).areturn());
            }
        });
    }

    /** Prepends {@code MarrowBridge.wrapPackSources} to {@code PackRepository.<init>}. */
    static byte[] patchPackRepositoryInit(
        byte[] classBytes,
        String initDesc,
        int versionTag,
        ClassHierarchyResolver resolver
    ) {
        if (classBytes == null || initDesc == null) {
            return null;
        }
        if (classBytes.length < 24) {
            throw new IllegalArgumentException(
                "Truncated classfile for " + CLS_PACK_REPOSITORY + " (" + classBytes.length + " bytes)");
        }
        if (!initDesc.startsWith("([") || !initDesc.endsWith(")V")) {
            throw new IllegalArgumentException("Expected single array-parameter constructor descriptor: " + initDesc);
        }
        String arrayDesc = initDesc.substring(1, initDesc.length() - 2);
        String bridgeOwner = BRIDGE;
        String wrapDesc = "([Ljava/lang/Object;I)[Ljava/lang/Object;";
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(classBytes);
        boolean matched = false;
        for (java.lang.classfile.MethodModel mm : model.methods()) {
            if ("<init>".equals(mm.methodName().stringValue())
                && initDesc.equals(mm.methodType().stringValue())
                && mm.code().isPresent()) {
                for (java.lang.classfile.CodeElement el : mm.code().get()) {
                    if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                        && inv.owner().asInternalName().equals(bridgeOwner)
                        && inv.name().stringValue().equals("wrapPackSources")
                        && inv.type().stringValue().equals(wrapDesc)) {
                        return null;
                    }
                }
                matched = true;
                break;
            }
        }
        if (!matched) {
            throw new IllegalArgumentException(
                "Required hook did not match " + CLS_PACK_REPOSITORY + ".<init>" + initDesc);
        }
        java.lang.constant.ClassDesc cdBridge = java.lang.constant.ClassDesc.ofInternalName(bridgeOwner);
        java.lang.constant.MethodTypeDesc mtdWrap = java.lang.constant.MethodTypeDesc.ofDescriptor(wrapDesc);
        java.lang.constant.ClassDesc cdArray = java.lang.constant.ClassDesc.ofDescriptor(arrayDesc);
        java.lang.classfile.CodeTransform prepend = new java.lang.classfile.CodeTransform() {
            @Override
            public void atStart(java.lang.classfile.CodeBuilder cb) {
                cb.aload(1);
                cb.loadConstant(versionTag);
                cb.invokestatic(cdBridge, "wrapPackSources", mtdWrap);
                cb.checkcast(cdArray);
                cb.astore(1);
            }

            @Override
            public void accept(java.lang.classfile.CodeBuilder cb, java.lang.classfile.CodeElement el) {
                cb.with(el);
            }
        };
        return cf.transformClass(model, java.lang.classfile.ClassTransform.transformingMethodBodies(
            mm -> "<init>".equals(mm.methodName().stringValue()) && initDesc.equals(mm.methodType().stringValue()),
            prepend));
    }

    // -----------------------------------------------------------------------
    // Zero-reflection registry hot-swap interface and resetter injection
    // -----------------------------------------------------------------------

    private static final int ACC_PUBLIC_SYNTHETIC =
        java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_SYNTHETIC;
    private static final int ACC_PUBLIC_STATIC_SYNTHETIC =
        ACC_PUBLIC_SYNTHETIC | java.lang.classfile.ClassFile.ACC_STATIC;

    private static java.lang.classfile.ClassModel parseAndRequireFields(
        byte[] classBytes,
        ClassHierarchyResolver resolver,
        String... nameDescPairs
    ) {
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassModel model = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff)).parse(classBytes);
        java.util.Set<String> present = new java.util.HashSet<>();
        for (java.lang.classfile.FieldModel fm : model.fields()) {
            present.add(fm.fieldName().stringValue() + ":" + fm.fieldType().stringValue());
        }
        for (int i = 0; i + 1 < nameDescPairs.length; i += 2) {
            String key = nameDescPairs[i] + ":" + nameDescPairs[i + 1];
            if (!present.contains(key)) {
                throw new IllegalArgumentException(
                    "Missing required field " + model.thisClass().asInternalName() + "." + key);
            }
        }
        return model;
    }

    private static void requireMethod(java.lang.classfile.ClassModel model, String name, String desc) {
        for (java.lang.classfile.MethodModel mm : model.methods()) {
            if (name.equals(mm.methodName().stringValue()) && desc.equals(mm.methodType().stringValue())) {
                return;
            }
        }
        throw new IllegalArgumentException(
            "Missing required method " + model.thisClass().asInternalName() + "." + name + desc);
    }

    /** Injects {@code MarrowRegistryReset} onto {@code net.minecraft.core.MappedRegistry}. */
    static byte[] patchMappedRegistry(byte[] classBytes, ClassHierarchyResolver resolver) {
        java.lang.classfile.ClassModel model = parseAndRequireFields(
            classBytes, resolver,
            "byId", "Lit/unimi/dsi/fastutil/objects/ObjectList;",
            "toId", "Lit/unimi/dsi/fastutil/objects/Reference2IntMap;",
            "byLocation", "Ljava/util/Map;",
            "byKey", "Ljava/util/Map;",
            "byValue", "Ljava/util/Map;",
            "registrationInfos", "Ljava/util/Map;",
            "registryLifecycle", "Lcom/mojang/serialization/Lifecycle;",
            "frozenTags", "Ljava/util/Map;",
            "allTags", "Lnet/minecraft/core/MappedRegistry$TagSet;",
            "componentLookup", "Lnet/minecraft/core/component/DataComponentLookup;",
            "frozen", "Z",
            "unregisteredIntrusiveHolders", "Ljava/util/Map;"
        );
        if (model.interfaces().stream().anyMatch(ie -> IFACE_REGISTRY_RESET.equals(ie.asInternalName()))) {
            return null;
        }
        requireMethod(model, "refreshTagsInHolders", "()V");

        var cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_MAPPED_REGISTRY);
        var cdObjList = java.lang.constant.ClassDesc.ofInternalName("it/unimi/dsi/fastutil/objects/ObjectList");
        var cdRef2Int = java.lang.constant.ClassDesc.ofInternalName("it/unimi/dsi/fastutil/objects/Reference2IntMap");
        var cdMap = java.lang.constant.ConstantDescs.CD_Map;
        var cdList = java.lang.constant.ConstantDescs.CD_List;
        var cdCollection = java.lang.constant.ConstantDescs.CD_Collection;
        var cdIterator = java.lang.constant.ClassDesc.ofInternalName("java/util/Iterator");
        var cdIdentityMap = java.lang.constant.ClassDesc.ofInternalName("java/util/IdentityHashMap");
        var cdLifecycle = java.lang.constant.ClassDesc.ofInternalName("com/mojang/serialization/Lifecycle");
        var cdTagSet = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/core/MappedRegistry$TagSet");
        var cdNamed = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/core/HolderSet$Named");
        var cdCompLookup = java.lang.constant.ClassDesc.ofInternalName(
            "net/minecraft/core/component/DataComponentLookup");
        var cdSwap = java.lang.constant.ClassDesc.ofInternalName(REGISTRY_SWAP);
        var mtdVoid = java.lang.constant.ConstantDescs.MTD_void;
        var mtdBool = java.lang.constant.MethodTypeDesc.ofDescriptor("()Z");

        List<ClassFileHooker.MethodSpec> methods = List.of(
            new ClassFileHooker.MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$isIntrusive", "()Z", cb -> {
                var isNull = cb.newLabel();
                cb.aload(0);
                cb.getfield(cdSelf, "unregisteredIntrusiveHolders", cdMap);
                cb.ifnull(isNull);
                cb.iconst_1();
                cb.ireturn();
                cb.labelBinding(isNull);
                cb.iconst_0();
                cb.ireturn();
            }),
            new ClassFileHooker.MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$isFrozen", "()Z", cb -> {
                cb.aload(0);
                cb.getfield(cdSelf, "frozen", java.lang.constant.ConstantDescs.CD_boolean);
                cb.ireturn();
            }),
            new ClassFileHooker.MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$lifecycle", "()Ljava/lang/Object;", cb -> {
                cb.aload(0);
                cb.getfield(cdSelf, "registryLifecycle", cdLifecycle);
                cb.areturn();
            }),
            new ClassFileHooker.MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$byValue", "()Ljava/util/Map;", cb -> {
                cb.aload(0);
                cb.getfield(cdSelf, "byValue", cdMap);
                cb.invokestatic(
                    java.lang.constant.ClassDesc.ofInternalName("java/util/Collections"),
                    "unmodifiableMap",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("(Ljava/util/Map;)Ljava/util/Map;"));
                cb.areturn();
            }),
            new ClassFileHooker.MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$frozenTagKeys", "()Ljava/util/Set;", cb -> {
                cb.aload(0);
                cb.getfield(cdSelf, "frozenTags", cdMap);
                cb.invokestatic(cdSwap, "copyIdentityKeySet",
                    java.lang.constant.MethodTypeDesc.ofDescriptor(DESC_COPY_IDENTITY_KEY_SET));
                cb.areturn();
            }),
            new ClassFileHooker.MethodSpec(
                ACC_PUBLIC_SYNTHETIC, "marrow$captureBoundTags", "()Ljava/lang/Object;", cb -> {
                    var unbound = cb.newLabel();
                    cb.aload(0);
                    cb.getfield(cdSelf, "allTags", cdTagSet);
                    cb.astore(1);
                    cb.aload(1);
                    cb.ifnull(unbound);
                    cb.aload(1);
                    cb.invokeinterface(cdTagSet, "isBound", mtdBool);
                    cb.ifeq(unbound);
                    cb.aload(1);
                    cb.areturn();
                    cb.labelBinding(unbound);
                    cb.aconst_null();
                    cb.areturn();
                }),
            new ClassFileHooker.MethodSpec(
                ACC_PUBLIC_SYNTHETIC, "marrow$restoreBoundTags", "(Ljava/lang/Object;)V", cb -> {
                    var done = cb.newLabel();
                    cb.aload(1);
                    cb.ifnull(done);
                    cb.aload(0);
                    cb.aload(1);
                    cb.checkcast(cdTagSet);
                    cb.putfield(cdSelf, "allTags", cdTagSet);
                    cb.aload(0);
                    cb.invokevirtual(cdSelf, "refreshTagsInHolders", mtdVoid);
                    cb.labelBinding(done);
                    cb.return_();
                }),
            new ClassFileHooker.MethodSpec(
                ACC_PUBLIC_SYNTHETIC, "marrow$bindUnboundFrozenTagsToEmpty", "()V", cb -> {
                    var loop = cb.newLabel();
                    var done = cb.newLabel();
                    cb.aload(0);
                    cb.getfield(cdSelf, "frozenTags", cdMap);
                    cb.invokeinterface(cdMap, "values",
                        java.lang.constant.MethodTypeDesc.ofDescriptor("()Ljava/util/Collection;"));
                    cb.invokeinterface(cdCollection, "iterator",
                        java.lang.constant.MethodTypeDesc.ofDescriptor("()Ljava/util/Iterator;"));
                    cb.astore(1);
                    cb.labelBinding(loop);
                    cb.aload(1);
                    cb.invokeinterface(cdIterator, "hasNext", mtdBool);
                    cb.ifeq(done);
                    cb.aload(1);
                    cb.invokeinterface(cdIterator, "next",
                        java.lang.constant.MethodTypeDesc.ofDescriptor("()Ljava/lang/Object;"));
                    cb.checkcast(cdNamed);
                    cb.astore(2);
                    cb.aload(2);
                    cb.invokevirtual(cdNamed, "isBound", mtdBool);
                    cb.ifne(loop);
                    cb.aload(2);
                    cb.invokestatic(cdList, "of",
                        java.lang.constant.MethodTypeDesc.ofDescriptor("()Ljava/util/List;"), true);
                    cb.invokevirtual(cdNamed, "bind",
                        java.lang.constant.MethodTypeDesc.ofDescriptor("(Ljava/util/List;)V"));
                    cb.goto_(loop);
                    cb.labelBinding(done);
                    cb.return_();
                }),
            new ClassFileHooker.MethodSpec(
                ACC_PUBLIC_SYNTHETIC, "marrow$rebuildComponentLookup", "()V", cb -> {
                    cb.aload(0);
                    cb.new_(cdCompLookup);
                    cb.dup();
                    cb.aload(0);
                    cb.getfield(cdSelf, "byId", cdObjList);
                    cb.invokespecial(cdCompLookup, "<init>",
                        java.lang.constant.MethodTypeDesc.ofDescriptor("(Ljava/lang/Iterable;)V"));
                    cb.putfield(cdSelf, "componentLookup", cdCompLookup);
                    cb.return_();
                }),
            new ClassFileHooker.MethodSpec(
                ACC_PUBLIC_SYNTHETIC,
                "marrow$revertAndUnfreeze",
                "(IZLjava/lang/Object;Ljava/util/Set;)V",
                cb -> {
                    // Validate keepCount and truncate backing collections before clearing frozen state.
                    cb.iload(1);
                    cb.aload(0);
                    cb.getfield(cdSelf, "byId", cdObjList);
                    cb.aload(0);
                    cb.getfield(cdSelf, "toId", cdRef2Int);
                    cb.aload(0);
                    cb.getfield(cdSelf, "byLocation", cdMap);
                    cb.aload(0);
                    cb.getfield(cdSelf, "byKey", cdMap);
                    cb.aload(0);
                    cb.getfield(cdSelf, "byValue", cdMap);
                    cb.aload(0);
                    cb.getfield(cdSelf, "registrationInfos", cdMap);
                    cb.aload(0);
                    cb.getfield(cdSelf, "frozenTags", cdMap);
                    cb.aload(4);
                    cb.invokestatic(cdSwap, "truncateRegistryBacking",
                        java.lang.constant.MethodTypeDesc.ofDescriptor(DESC_TRUNCATE_REGISTRY_BACKING));

                    cb.aload(0);
                    cb.iconst_0();
                    cb.putfield(cdSelf, "frozen", java.lang.constant.ConstantDescs.CD_boolean);
                    cb.aload(0);
                    cb.aconst_null();
                    cb.putfield(cdSelf, "componentLookup", cdCompLookup);
                    cb.aload(0);
                    cb.invokestatic(cdTagSet, "unbound",
                        java.lang.constant.MethodTypeDesc.of(cdTagSet), true);
                    cb.putfield(cdSelf, "allTags", cdTagSet);

                    var skipLc = cb.newLabel();
                    cb.aload(3);
                    cb.ifnull(skipLc);
                    cb.aload(0);
                    cb.aload(3);
                    cb.checkcast(cdLifecycle);
                    cb.putfield(cdSelf, "registryLifecycle", cdLifecycle);
                    cb.labelBinding(skipLc);

                    var nonIntrusive = cb.newLabel();
                    var done = cb.newLabel();
                    cb.iload(2);
                    cb.ifeq(nonIntrusive);
                    cb.aload(0);
                    cb.new_(cdIdentityMap);
                    cb.dup();
                    cb.invokespecial(cdIdentityMap, "<init>", mtdVoid);
                    cb.putfield(cdSelf, "unregisteredIntrusiveHolders", cdMap);
                    cb.goto_(done);
                    cb.labelBinding(nonIntrusive);
                    cb.aload(0);
                    cb.aconst_null();
                    cb.putfield(cdSelf, "unregisteredIntrusiveHolders", cdMap);
                    cb.labelBinding(done);
                    cb.return_();
                })
        );
        List<Hook> aliasHooks = List.of(
            Hook.tailFilterReturn(
                "get",
                "(Lnet/minecraft/resources/Identifier;)Ljava/util/Optional;",
                BLOCK_POLISH, "filterRegistryGet",
                "(Ljava/util/Optional;Lnet/minecraft/core/Registry;Lnet/minecraft/resources/Identifier;)Ljava/util/Optional;",
                Arg.THIS, Arg.aload(1)),
            Hook.tailFilterReturn(
                "getValue",
                "(Lnet/minecraft/resources/Identifier;)Ljava/lang/Object;",
                BLOCK_POLISH, "filterRegistryGetValue",
                "(Ljava/lang/Object;Lnet/minecraft/core/Registry;Lnet/minecraft/resources/Identifier;)Ljava/lang/Object;",
                Arg.THIS, Arg.aload(1)),
            Hook.tailFilterReturn(
                "get",
                "(Lnet/minecraft/resources/ResourceKey;)Ljava/util/Optional;",
                BLOCK_POLISH, "filterRegistryGetKey",
                "(Ljava/util/Optional;Lnet/minecraft/core/Registry;Lnet/minecraft/resources/ResourceKey;)Ljava/util/Optional;",
                Arg.THIS, Arg.aload(1)),
            Hook.tailFilterReturn(
                "getValue",
                "(Lnet/minecraft/resources/ResourceKey;)Ljava/lang/Object;",
                BLOCK_POLISH, "filterRegistryGetValueKey",
                "(Ljava/lang/Object;Lnet/minecraft/core/Registry;Lnet/minecraft/resources/ResourceKey;)Ljava/lang/Object;",
                Arg.THIS, Arg.aload(1)),
            Hook.tailFilterReturn(
                "containsKey",
                "(Lnet/minecraft/resources/Identifier;)Z",
                BLOCK_POLISH, "filterRegistryContainsKey",
                "(ZLnet/minecraft/core/Registry;Lnet/minecraft/resources/Identifier;)Z",
                Arg.THIS, Arg.aload(1))
        );
        return ClassFileHooker.apply(
            classBytes, aliasHooks, List.of(), List.of(IFACE_REGISTRY_RESET), methods,
            ClassFileHooker.offlineResolver(resolver));
    }

    /**
     * Injects {@code MarrowPalettedContainerAccess} onto
     * {@code net.minecraft.world.level.chunk.PalettedContainer} so chunk-mirror encoding can
     * snapshot {@code data.palette()} and {@code data.storage()} from one volatile read of
     * {@code data} with zero reflection and zero allocation.
     */
    static byte[] patchPalettedContainer(byte[] classBytes, ClassHierarchyResolver resolver) {
        java.lang.classfile.ClassModel model = parseAndRequireFields(
            classBytes, resolver,
            "data", "Lnet/minecraft/world/level/chunk/PalettedContainer$Data;"
        );
        for (java.lang.classfile.FieldModel fm : model.fields()) {
            if ("data".equals(fm.fieldName().stringValue())
                && "Lnet/minecraft/world/level/chunk/PalettedContainer$Data;".equals(fm.fieldType().stringValue())
                && fm.flags().has(java.lang.reflect.AccessFlag.STATIC)) {
                throw new IllegalArgumentException(
                    "Expected instance field " + CLS_PALETTED_CONTAINER + ".data");
            }
        }
        var cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_PALETTED_CONTAINER);
        var cdData = java.lang.constant.ClassDesc.ofInternalName(
            "net/minecraft/world/level/chunk/PalettedContainer$Data");
        var mtdPalette = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "()Lnet/minecraft/world/level/chunk/Palette;");
        var mtdStorage = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "()Lnet/minecraft/util/BitStorage;");
        List<ClassFileHooker.MethodSpec> methods = List.of(
            new ClassFileHooker.MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$snapshotData", "([Ljava/lang/Object;)V", cb -> {
                cb.aload(0);
                cb.getfield(cdSelf, "data", cdData);
                cb.astore(2);
                cb.aload(1);
                cb.iconst_0();
                cb.aload(2);
                cb.invokevirtual(cdData, "palette", mtdPalette);
                cb.aastore();
                cb.aload(1);
                cb.iconst_1();
                cb.aload(2);
                cb.invokevirtual(cdData, "storage", mtdStorage);
                cb.aastore();
                cb.return_();
            })
        );
        return ClassFileHooker.apply(
            classBytes, List.of(), List.of(), List.of(IFACE_PALETTED_CONTAINER_ACCESS), methods,
            ClassFileHooker.offlineResolver(resolver));
    }

    /** Injects {@code MarrowIdMapperReset} onto {@code net.minecraft.core.IdMapper}. */
    static byte[] patchIdMapper(byte[] classBytes, ClassHierarchyResolver resolver) {
        parseAndRequireFields(
            classBytes, resolver,
            "nextId", "I",
            "tToId", "Lit/unimi/dsi/fastutil/objects/Reference2IntMap;",
            "idToT", "Ljava/util/List;"
        );
        var cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_ID_MAPPER);
        var cdList = java.lang.constant.ConstantDescs.CD_List;
        var cdRef2Int = java.lang.constant.ClassDesc.ofInternalName("it/unimi/dsi/fastutil/objects/Reference2IntMap");
        var cdSwap = java.lang.constant.ClassDesc.ofInternalName(REGISTRY_SWAP);
        List<ClassFileHooker.MethodSpec> methods = List.of(
            new ClassFileHooker.MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$backingSize", "()I", cb -> {
                cb.aload(0);
                cb.getfield(cdSelf, "idToT", cdList);
                cb.invokeinterface(cdList, "size", java.lang.constant.MethodTypeDesc.ofDescriptor("()I"));
                cb.ireturn();
            }),
            new ClassFileHooker.MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$truncate", "(I)V", cb -> {
                cb.iload(1);
                cb.aload(0);
                cb.getfield(cdSelf, "idToT", cdList);
                cb.aload(0);
                cb.getfield(cdSelf, "tToId", cdRef2Int);
                cb.invokestatic(cdSwap, "truncateIdMapperBacking",
                    java.lang.constant.MethodTypeDesc.ofDescriptor(DESC_TRUNCATE_ID_MAPPER_BACKING));
                cb.aload(0);
                cb.iload(1);
                cb.putfield(cdSelf, "nextId", java.lang.constant.ConstantDescs.CD_int);
                cb.return_();
            })
        );
        return ClassFileHooker.apply(
            classBytes, List.of(), List.of(), List.of(IFACE_ID_MAPPER_RESET), methods,
            ClassFileHooker.offlineResolver(resolver));
    }

    /** Injects {@code MarrowListReset} onto {@code net.minecraft.core.component.DataComponentInitializers}. */
    static byte[] patchDataComponentInitializers(byte[] classBytes, ClassHierarchyResolver resolver) {
        parseAndRequireFields(classBytes, resolver, "initializers", "Ljava/util/List;");
        var cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_DATA_COMPONENT_INITIALIZERS);
        var cdList = java.lang.constant.ConstantDescs.CD_List;
        var cdSwap = java.lang.constant.ClassDesc.ofInternalName(REGISTRY_SWAP);
        List<ClassFileHooker.MethodSpec> methods = List.of(
            new ClassFileHooker.MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$size", "()I", cb -> {
                cb.aload(0);
                cb.getfield(cdSelf, "initializers", cdList);
                cb.invokeinterface(cdList, "size", java.lang.constant.MethodTypeDesc.ofDescriptor("()I"));
                cb.ireturn();
            }),
            new ClassFileHooker.MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$truncate", "(I)V", cb -> {
                cb.aload(0);
                cb.getfield(cdSelf, "initializers", cdList);
                cb.iload(1);
                cb.invokestatic(cdSwap, "truncateList",
                    java.lang.constant.MethodTypeDesc.ofDescriptor(DESC_TRUNCATE_LIST));
                cb.return_();
            })
        );
        return ClassFileHooker.apply(
            classBytes, List.of(), List.of(), List.of(IFACE_LIST_RESET), methods,
            ClassFileHooker.offlineResolver(resolver));
    }

    /**
     * Marks {@code net.minecraft.core.Holder$Reference} with {@code MarrowComponentBindTracked}
     * and notifies {@link com.marrow.bridge.MarrowBridge#onHolderComponentsBound()} at the tail of
     * {@code bindComponents(DataComponentMap)} so item-component readiness checks stay O(1) while
     * unbound.
     */
    static byte[] patchHolderReference(byte[] classBytes, ClassHierarchyResolver resolver) {
        java.lang.classfile.ClassModel model = parseAndRequireFields(
            classBytes, resolver,
            "components", "Lnet/minecraft/core/component/DataComponentMap;"
        );
        String desc = "(Lnet/minecraft/core/component/DataComponentMap;)V";
        boolean hasIface = model.interfaces().stream()
            .anyMatch(ie -> IFACE_COMPONENT_BIND_TRACKED.equals(ie.asInternalName()));
        boolean hasHook = methodCalls(classBytes, "bindComponents", desc, BRIDGE, "onHolderComponentsBound");
        if (hasIface && hasHook) {
            return null;
        }
        List<Hook> hooks = hasHook
            ? List.of()
            : List.of(Hook.tail("bindComponents", desc, BRIDGE, "onHolderComponentsBound", "()V"));
        List<String> ifaces = hasIface ? List.of() : List.of(IFACE_COMPONENT_BIND_TRACKED);
        return ClassFileHooker.apply(
            classBytes, hooks, List.of(), ifaces, List.of(),
            ClassFileHooker.offlineResolver(resolver));
    }

    /**
     * Injects {@code MarrowCraftingInputAccess} ({@code marrow$gridPos:I}) onto
     * {@code net.minecraft.world.item.crafting.CraftingInput} and records the untrimmed grid
     * dimensions and {@code (left, top)} offset at the tail of {@code ofPositioned}.
     */
    static byte[] patchCraftingInput(byte[] classBytes, ClassHierarchyResolver resolver) {
        java.lang.classfile.ClassModel model = parseAndRequireFields(
            classBytes, resolver,
            "width", "I",
            "height", "I"
        );
        String desc = "(IILjava/util/List;)Lnet/minecraft/world/item/crafting/CraftingInput$Positioned;";
        boolean hasIface = model.interfaces().stream()
            .anyMatch(ie -> IFACE_CRAFTING_INPUT_ACCESS.equals(ie.asInternalName()));
        boolean hasHook = methodCalls(classBytes, "ofPositioned", desc, EXACT_SHAPED_RECIPE, "onCraftingInputPositioned");
        if (hasIface && hasHook) {
            return null;
        }
        var cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_CRAFTING_INPUT);
        var cdInt = java.lang.constant.ConstantDescs.CD_int;
        int privSynth = java.lang.classfile.ClassFile.ACC_PRIVATE | java.lang.classfile.ClassFile.ACC_SYNTHETIC;
        List<ClassFileHooker.FieldSpec> fields = List.of(
            new ClassFileHooker.FieldSpec(privSynth, "marrow$gridPos", "I")
        );
        List<ClassFileHooker.MethodSpec> methods = List.of(
            new ClassFileHooker.MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$getGridPos", "()I", cb -> {
                cb.aload(0);
                cb.getfield(cdSelf, "marrow$gridPos", cdInt);
                cb.ireturn();
            }),
            new ClassFileHooker.MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$setGridPos", "(I)V", cb -> {
                cb.aload(0);
                cb.iload(1);
                cb.putfield(cdSelf, "marrow$gridPos", cdInt);
                cb.return_();
            })
        );
        List<Hook> hooks = hasHook
            ? List.of()
            : List.of(Hook.tailFilterReturn(
                "ofPositioned",
                desc,
                EXACT_SHAPED_RECIPE, "onCraftingInputPositioned",
                "(Lnet/minecraft/world/item/crafting/CraftingInput$Positioned;II)Lnet/minecraft/world/item/crafting/CraftingInput$Positioned;",
                Arg.iload(0), Arg.iload(1)));
        List<String> ifaces = hasIface ? List.of() : List.of(IFACE_CRAFTING_INPUT_ACCESS);
        return ClassFileHooker.apply(
            classBytes, hooks, fields, ifaces, methods,
            ClassFileHooker.offlineResolver(resolver));
    }

    /** Injects {@code MarrowStatTypeReset} onto {@code net.minecraft.stats.StatType}. */
    static byte[] patchStatType(byte[] classBytes, ClassHierarchyResolver resolver) {
        parseAndRequireFields(
            classBytes, resolver,
            "registry", "Lnet/minecraft/core/Registry;",
            "map", "Ljava/util/Map;"
        );
        var cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_STAT_TYPE);
        var cdReg = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/core/Registry");
        var cdMap = java.lang.constant.ConstantDescs.CD_Map;
        var cdSwap = java.lang.constant.ClassDesc.ofInternalName(REGISTRY_SWAP);
        List<ClassFileHooker.MethodSpec> methods = List.of(
            new ClassFileHooker.MethodSpec(ACC_PUBLIC_SYNTHETIC, "marrow$pruneUnregistered", "()I", cb -> {
                cb.aload(0);
                cb.getfield(cdSelf, "registry", cdReg);
                cb.aload(0);
                cb.getfield(cdSelf, "map", cdMap);
                cb.invokestatic(cdSwap, "pruneStatTypeMap",
                    java.lang.constant.MethodTypeDesc.ofDescriptor(DESC_PRUNE_STAT_TYPE_MAP));
                cb.ireturn();
            })
        );
        return ClassFileHooker.apply(
            classBytes, List.of(), List.of(), List.of(IFACE_STAT_TYPE_RESET), methods,
            ClassFileHooker.offlineResolver(resolver));
    }

    /**
     * Adds {@code marrow$clearCachedParameters()} to {@code CreativeModeTabs} and registers it
     * with {@code MarrowCreativeReset} at the end of {@code <clinit>}.
     */
    static byte[] patchCreativeModeTabs(byte[] classBytes, ClassHierarchyResolver resolver) {
        java.lang.classfile.ClassModel model = parseAndRequireFields(
            classBytes, resolver,
            "CACHED_PARAMETERS", "Lnet/minecraft/world/item/CreativeModeTab$ItemDisplayParameters;"
        );
        requireMethod(model, "<clinit>", "()V");
        var cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_CREATIVE_MODE_TABS);
        var cdParams = java.lang.constant.ClassDesc.ofInternalName(
            "net/minecraft/world/item/CreativeModeTab$ItemDisplayParameters");
        return patchStaticResetter(
            classBytes,
            cdSelf,
            "marrow$clearCachedParameters",
            "registerTabsResetter",
            cb -> {
                cb.aconst_null();
                cb.putstatic(cdSelf, "CACHED_PARAMETERS", cdParams);
                cb.return_();
            },
            resolver
        );
    }

    /**
     * Adds {@code marrow$resetStaticState()} to client-only {@code CreativeModeInventoryScreen}
     * (resetting {@code selectedTab} to {@code CreativeModeTabs.getDefaultTab()} and clearing
     * {@code CONTAINER}) and registers it with {@code MarrowCreativeReset} at the end of
     * {@code <clinit>}.
     */
    static byte[] patchCreativeModeInventoryScreen(byte[] classBytes, ClassHierarchyResolver resolver) {
        java.lang.classfile.ClassModel model = parseAndRequireFields(
            classBytes, resolver,
            "selectedTab", "Lnet/minecraft/world/item/CreativeModeTab;",
            "CONTAINER", "Lnet/minecraft/world/SimpleContainer;"
        );
        requireMethod(model, "<clinit>", "()V");
        var cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_CREATIVE_SCREEN);
        var cdTabs = java.lang.constant.ClassDesc.ofInternalName(CLS_CREATIVE_MODE_TABS);
        var cdTab = java.lang.constant.ClassDesc.ofInternalName(CLS_CREATIVE_MODE_TAB);
        var cdContainer = java.lang.constant.ClassDesc.ofInternalName("net/minecraft/world/SimpleContainer");
        return patchStaticResetter(
            classBytes,
            cdSelf,
            "marrow$resetStaticState",
            "registerScreenResetter",
            cb -> {
                cb.invokestatic(cdTabs, "getDefaultTab", java.lang.constant.MethodTypeDesc.of(cdTab));
                cb.putstatic(cdSelf, "selectedTab", cdTab);
                cb.getstatic(cdSelf, "CONTAINER", cdContainer);
                cb.invokevirtual(cdContainer, "clearContent", java.lang.constant.ConstantDescs.MTD_void);
                cb.return_();
            },
            resolver
        );
    }

    private static byte[] patchStaticResetter(
        byte[] classBytes,
        java.lang.constant.ClassDesc cdOwner,
        String resetMethodName,
        String registerMethodName,
        java.util.function.Consumer<java.lang.classfile.CodeBuilder> body,
        ClassHierarchyResolver resolver
    ) {
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        byte[] withMethod = ClassFileHooker.apply(
            classBytes,
            List.of(),
            List.of(),
            List.of(),
            List.of(new ClassFileHooker.MethodSpec(ACC_PUBLIC_STATIC_SYNTHETIC, resetMethodName, "()V", body)),
            eff
        );
        if (withMethod == null) {
            return null;
        }
        var mtdVoid = java.lang.constant.ConstantDescs.MTD_void;
        var bsm = java.lang.constant.MethodHandleDesc.ofMethod(
            java.lang.constant.DirectMethodHandleDesc.Kind.STATIC,
            java.lang.constant.ClassDesc.ofInternalName("java/lang/invoke/LambdaMetafactory"),
            "metafactory",
            java.lang.constant.MethodTypeDesc.ofDescriptor(
                "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;"
                    + "Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)"
                    + "Ljava/lang/invoke/CallSite;")
        );
        var impl = java.lang.constant.MethodHandleDesc.ofMethod(
            java.lang.constant.DirectMethodHandleDesc.Kind.STATIC,
            cdOwner,
            resetMethodName,
            mtdVoid
        );
        var indy = java.lang.constant.DynamicCallSiteDesc.of(
            bsm,
            "run",
            java.lang.constant.MethodTypeDesc.ofDescriptor("()Ljava/lang/Runnable;"),
            mtdVoid,
            impl,
            mtdVoid
        );
        var cdReset = java.lang.constant.ClassDesc.ofInternalName(CREATIVE_RESET);
        var mtdReg = java.lang.constant.MethodTypeDesc.ofDescriptor("(Ljava/lang/Runnable;)V");
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(withMethod);
        java.lang.classfile.CodeTransform append = (cb, el) -> {
            if (el instanceof java.lang.classfile.instruction.ReturnInstruction) {
                cb.invokedynamic(indy);
                cb.invokestatic(cdReset, registerMethodName, mtdReg);
            }
            cb.with(el);
        };
        return cf.transformClass(model, java.lang.classfile.ClassTransform.transformingMethodBodies(
            mm -> "<clinit>".equals(mm.methodName().stringValue()) && "()V".equals(mm.methodType().stringValue()),
            append));
    }

    /**
     * Hooks {@code EquipmentLayerRenderer.renderLayers} (11-arg overload) so stacks carrying
     * {@code marrow:armor_layers} in {@code custom_data} / {@code marrow:mcp1} can replace or
     * overlay the static {@code equipment/*.json} layers per {@code LayerType} while keeping
     * vanilla {@code DataComponents.TRIM} and enchantment glint on top.
     */
    private static byte[] patchEquipmentLayerRenderer(byte[] classBytes, ClassHierarchyResolver resolver) {
        String renderDesc = "(Lnet/minecraft/client/resources/model/EquipmentClientInfo$LayerType;"
            + "Lnet/minecraft/resources/ResourceKey;"
            + "Lnet/minecraft/client/model/Model;"
            + "Ljava/lang/Object;"
            + "Lnet/minecraft/world/item/ItemStack;"
            + "Lcom/mojang/blaze3d/vertex/PoseStack;"
            + "Lnet/minecraft/client/renderer/SubmitNodeCollector;"
            + "ILnet/minecraft/resources/Identifier;II)I";
        if (methodCalls(classBytes, "renderLayers", renderDesc, ARMOR_LAYERS, "renderCustomLayers")) {
            return null;
        }
        var cdArmor = java.lang.constant.ClassDesc.ofInternalName(ARMOR_LAYERS);
        var filterDesc = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Ljava/util/List;Lnet/minecraft/client/resources/model/EquipmentClientInfo$LayerType;"
                + "Lnet/minecraft/world/item/ItemStack;)Ljava/util/List;");
        var emptyDesc = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(ZLnet/minecraft/client/resources/model/EquipmentClientInfo$LayerType;"
                + "Lnet/minecraft/world/item/ItemStack;)Z");
        var customDesc = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/resources/model/EquipmentClientInfo$LayerType;"
                + "Lnet/minecraft/client/model/Model;"
                + "Ljava/lang/Object;"
                + "Lnet/minecraft/world/item/ItemStack;"
                + "Lcom/mojang/blaze3d/vertex/PoseStack;"
                + "Lnet/minecraft/client/renderer/SubmitNodeCollector;"
                + "ILnet/minecraft/resources/Identifier;II)I");
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        var cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        var model = cf.parse(classBytes);
        boolean[] matched = { false };
        int[] hits = { 0, 0, 0 };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof java.lang.classfile.MethodModel mm && mm.code().isPresent()
                && "renderLayers".equals(mm.methodName().stringValue())
                && renderDesc.equals(mm.methodType().stringValue())) {
                var elems = mm.code().get().elementList();
                int orderSlot = -1;
                boolean sawLoad11 = false;
                boolean sawIterator = false;
                boolean sawHasNext = false;
                java.lang.classfile.Label loopExit = null;
                for (var el : elems) {
                    if (!(el instanceof java.lang.classfile.Instruction)) {
                        continue;
                    }
                    if (!sawIterator) {
                        if (el instanceof java.lang.classfile.instruction.LoadInstruction li
                            && li.typeKind() == java.lang.classfile.TypeKind.INT && li.slot() == 11) {
                            sawLoad11 = true;
                            continue;
                        }
                        if (sawLoad11 && el instanceof java.lang.classfile.instruction.StoreInstruction si
                            && si.typeKind() == java.lang.classfile.TypeKind.INT) {
                            orderSlot = si.slot();
                        }
                        sawLoad11 = false;
                        if (el instanceof java.lang.classfile.instruction.InvokeInstruction ii
                            && "java/util/List".equals(ii.owner().asInternalName())
                            && "iterator".equals(ii.name().stringValue())
                            && "()Ljava/util/Iterator;".equals(ii.type().stringValue())) {
                            sawIterator = true;
                        }
                        continue;
                    }
                    if (loopExit == null) {
                        if (el instanceof java.lang.classfile.instruction.InvokeInstruction ii
                            && "java/util/Iterator".equals(ii.owner().asInternalName())
                            && "hasNext".equals(ii.name().stringValue())
                            && "()Z".equals(ii.type().stringValue())) {
                            sawHasNext = true;
                            continue;
                        }
                        if (sawHasNext && el instanceof java.lang.classfile.instruction.BranchInstruction bi
                            && bi.opcode() == java.lang.classfile.Opcode.IFEQ) {
                            loopExit = bi.target();
                        }
                        sawHasNext = false;
                    }
                }
                if (orderSlot < 0 || loopExit == null) {
                    throw new IllegalStateException(
                        "Mc264Hooks: missing order-slot/loop-exit anchor in " + CLS_EQUIPMENT_LAYER_RENDERER);
                }
                final int nextOrderSlot = orderSlot;
                final java.lang.classfile.Label exitLabel = loopExit;
                matched[0] = true;
                cb.transformMethod(mm, java.lang.classfile.MethodTransform.transformingCode((code, elem) -> {
                    code.with(elem);
                    if (elem instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        String owner = ii.owner().asInternalName();
                        String name = ii.name().stringValue();
                        String type = ii.type().stringValue();
                        if ("net/minecraft/client/resources/model/EquipmentClientInfo".equals(owner)
                            && "getLayers".equals(name)
                            && "(Lnet/minecraft/client/resources/model/EquipmentClientInfo$LayerType;)Ljava/util/List;".equals(type)) {
                            code.aload(1);
                            code.aload(5);
                            code.invokestatic(cdArmor, "filterBaseLayers", filterDesc);
                            hits[0]++;
                        } else if (hits[1] == 0 && "java/util/List".equals(owner)
                            && "isEmpty".equals(name) && "()Z".equals(type)) {
                            code.aload(1);
                            code.aload(5);
                            code.invokestatic(cdArmor, "isEmptyAfterCustom", emptyDesc);
                            hits[1]++;
                        }
                    } else if (hits[2] == 0 && elem instanceof java.lang.classfile.instruction.LabelTarget lt
                        && lt.label().equals(exitLabel)) {
                        code.aload(1);
                        code.aload(3);
                        code.aload(4);
                        code.aload(5);
                        code.aload(6);
                        code.aload(7);
                        code.iload(8);
                        code.aload(9);
                        code.iload(10);
                        code.iload(nextOrderSlot);
                        code.invokestatic(cdArmor, "renderCustomLayers", customDesc);
                        code.istore(nextOrderSlot);
                        hits[2]++;
                    }
                }));
                return;
            }
            cb.with(ce);
        });
        if (!matched[0] || hits[0] != 1 || hits[1] != 1 || hits[2] != 1) {
            throw new IllegalStateException(
                "Mc264Hooks: unexpected renderLayers anchor counts in " + CLS_EQUIPMENT_LAYER_RENDERER
                    + " matched=" + matched[0] + " hits=" + hits[0] + "/" + hits[1] + "/" + hits[2]);
        }
        return out;
    }

    /**
     * Guards the missing-post-effect warning in {@code ShaderManager.isPostEffectValid} so an
     * undefined {@code GameRenderer.END_OF_FRAME_POST_EFFECT} ({@code minecraft:end_of_frame})
     * returns {@code false} without logging a warning on world join or resource reload (upstream
     * MC-310992).
     *
     * <p>Matches the existing guard in {@code ShaderManager$PostChainCache.loadPostChain}. Other
     * missing post effects, malformed JSON, and defined {@code minecraft:end_of_frame} chains that
     * reference inaccessible external targets still log their normal warnings, and valid
     * resource-pack {@code minecraft:end_of_frame} chains still load and apply.
     */
    private static byte[] patchShaderManager(byte[] classBytes, ClassHierarchyResolver resolver) {
        String validDesc = "(Lnet/minecraft/resources/Identifier;Ljava/util/Set;)Z";
        String missingMsg = "Requested post effect does not exist: {}";
        String idInternal = "net/minecraft/resources/Identifier";
        String idDesc = "Lnet/minecraft/resources/Identifier;";
        String loggerInternal = "org/slf4j/Logger";
        String loggerDesc = "Lorg/slf4j/Logger;";
        String warnDesc = "(Ljava/lang/String;Ljava/lang/Object;)V";
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        var cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        var model = cf.parse(classBytes);
        java.lang.classfile.MethodModel target = null;
        for (var mm : model.methods()) {
            if ("isPostEffectValid".equals(mm.methodName().stringValue())
                && validDesc.equals(mm.methodType().stringValue())
                && !mm.flags().has(java.lang.reflect.AccessFlag.STATIC)
                && mm.code().isPresent()) {
                target = mm;
                break;
            }
        }
        if (target == null) {
            throw new IllegalStateException(
                "Mc264Hooks: missing isPostEffectValid anchor in " + CLS_SHADER_MANAGER);
        }
        java.util.List<java.lang.classfile.Instruction> insns = new java.util.ArrayList<>();
        for (var el : target.code().orElseThrow()) {
            if (el instanceof java.lang.classfile.Instruction insn) {
                if (insn instanceof java.lang.classfile.instruction.FieldInstruction fi
                    && fi.opcode() == java.lang.classfile.Opcode.GETSTATIC
                    && CLS_GAME_RENDERER.equals(fi.owner().asInternalName())
                    && "END_OF_FRAME_POST_EFFECT".equals(fi.name().stringValue())
                    && idDesc.equals(fi.type().stringValue())) {
                    return null;
                }
                insns.add(insn);
            }
        }
        int anchorIdx = -1;
        int matches = 0;
        for (int i = 0; i + 3 < insns.size(); i++) {
            if (insns.get(i) instanceof java.lang.classfile.instruction.FieldInstruction fi
                && fi.opcode() == java.lang.classfile.Opcode.GETSTATIC
                && CLS_SHADER_MANAGER.equals(fi.owner().asInternalName())
                && "LOGGER".equals(fi.name().stringValue())
                && loggerDesc.equals(fi.type().stringValue())
                && insns.get(i + 1) instanceof java.lang.classfile.instruction.ConstantInstruction.LoadConstantInstruction ldc
                && missingMsg.equals(ldc.constantValue())
                && insns.get(i + 2) instanceof java.lang.classfile.instruction.LoadInstruction ld
                && ld.typeKind() == java.lang.classfile.TypeKind.REFERENCE
                && ld.slot() == 1
                && insns.get(i + 3) instanceof java.lang.classfile.instruction.InvokeInstruction inv
                && inv.opcode() == java.lang.classfile.Opcode.INVOKEINTERFACE
                && loggerInternal.equals(inv.owner().asInternalName())
                && "warn".equals(inv.name().stringValue())
                && warnDesc.equals(inv.type().stringValue())) {
                anchorIdx = i;
                matches++;
            }
        }
        if (matches != 1) {
            throw new IllegalStateException(
                "Mc264Hooks: expected 1 missing-post-effect LOGGER.warn anchor in "
                    + CLS_SHADER_MANAGER + ".isPostEffectValid, found " + matches);
        }
        final int targetInsn = anchorIdx;
        var cdGameRenderer = java.lang.constant.ClassDesc.ofInternalName(CLS_GAME_RENDERER);
        var cdIdentifier = java.lang.constant.ClassDesc.ofInternalName(idInternal);
        var mtdEquals = java.lang.constant.MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)Z");
        boolean[] inserted = { false };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof java.lang.classfile.MethodModel mm
                && mm.code().isPresent()
                && !mm.flags().has(java.lang.reflect.AccessFlag.STATIC)
                && "isPostEffectValid".equals(mm.methodName().stringValue())
                && validDesc.equals(mm.methodType().stringValue())) {
                int[] cursor = { 0 };
                cb.transformMethod(mm, java.lang.classfile.MethodTransform.transformingCode((code, el) -> {
                    if (el instanceof java.lang.classfile.Instruction) {
                        int idx = cursor[0]++;
                        if (idx == targetInsn) {
                            var warnLabel = code.newLabel();
                            code.aload(1);
                            code.ifnull(warnLabel);
                            code.aload(1);
                            code.getstatic(cdGameRenderer, "END_OF_FRAME_POST_EFFECT", cdIdentifier);
                            code.invokevirtual(cdIdentifier, "equals", mtdEquals);
                            code.ifeq(warnLabel);
                            code.iconst_0();
                            code.ireturn();
                            code.labelBinding(warnLabel);
                            inserted[0] = true;
                        }
                    }
                    code.with(el);
                }));
                return;
            }
            cb.with(ce);
        });
        if (!inserted[0]) {
            throw new IllegalStateException(
                "Mc264Hooks: failed to insert END_OF_FRAME_POST_EFFECT guard in " + CLS_SHADER_MANAGER);
        }
        return out;
    }

    /**
     * Inserts a client-only tail hook in {@code KeyboardInput.tick()V} that invokes
     * {@code Mc264ClientVoices.onKeyboardInputTick(KeyboardInput)} and, when a non-null
     * {@code Vec2} is returned, writes it to the inherited protected {@code moveVector} field
     * with zero reflection and zero {@code KeyMapping} mutation.
     */
    private static byte[] patchKeyboardInput(byte[] classBytes, ClassHierarchyResolver resolver) {
        String vec2Internal = "net/minecraft/world/phys/Vec2";
        String vec2Desc = "Lnet/minecraft/world/phys/Vec2;";
        String hookDesc = "(L" + CLS_KEYBOARD_INPUT + ";)" + vec2Desc;
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        var cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        var model = cf.parse(classBytes);
        java.lang.classfile.MethodModel target = null;
        for (var mm : model.methods()) {
            if ("tick".equals(mm.methodName().stringValue())
                && "()V".equals(mm.methodType().stringValue())
                && !mm.flags().has(java.lang.reflect.AccessFlag.STATIC)
                && mm.code().isPresent()) {
                target = mm;
                break;
            }
        }
        if (target == null) {
            throw new IllegalStateException(
                "Mc264Hooks: missing tick()V anchor in " + CLS_KEYBOARD_INPUT);
        }
        boolean sawMoveVectorWrite = false;
        for (var el : target.code().orElseThrow()) {
            if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                && inv.opcode() == java.lang.classfile.Opcode.INVOKESTATIC
                && CLIENT_VOICES.equals(inv.owner().asInternalName())
                && "onKeyboardInputTick".equals(inv.name().stringValue())
                && hookDesc.equals(inv.type().stringValue())) {
                return null;
            }
            if (el instanceof java.lang.classfile.instruction.FieldInstruction fi
                && fi.opcode() == java.lang.classfile.Opcode.PUTFIELD
                && "moveVector".equals(fi.name().stringValue())
                && vec2Desc.equals(fi.type().stringValue())) {
                sawMoveVectorWrite = true;
            }
        }
        if (!sawMoveVectorWrite) {
            throw new IllegalStateException(
                "Mc264Hooks: missing moveVector putfield anchor in " + CLS_KEYBOARD_INPUT + ".tick()V");
        }
        var cdClientVoices = java.lang.constant.ClassDesc.ofInternalName(CLIENT_VOICES);
        var cdKeyboardInput = java.lang.constant.ClassDesc.ofInternalName(CLS_KEYBOARD_INPUT);
        var cdVec2 = java.lang.constant.ClassDesc.ofInternalName(vec2Internal);
        var mtdHook = java.lang.constant.MethodTypeDesc.ofDescriptor(hookDesc);
        int[] inserted = { 0 };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof java.lang.classfile.MethodModel mm
                && mm.code().isPresent()
                && !mm.flags().has(java.lang.reflect.AccessFlag.STATIC)
                && "tick".equals(mm.methodName().stringValue())
                && "()V".equals(mm.methodType().stringValue())) {
                int[] tmpSlot = { -1 };
                cb.transformMethod(mm, java.lang.classfile.MethodTransform.transformingCode((code, el) -> {
                    if (el instanceof java.lang.classfile.instruction.ReturnInstruction ri
                        && ri.opcode() == java.lang.classfile.Opcode.RETURN) {
                        if (tmpSlot[0] < 0) {
                            tmpSlot[0] = code.allocateLocal(java.lang.classfile.TypeKind.REFERENCE);
                        }
                        var skip = code.newLabel();
                        code.aload(0);
                        code.invokestatic(cdClientVoices, "onKeyboardInputTick", mtdHook);
                        code.astore(tmpSlot[0]);
                        code.aload(tmpSlot[0]);
                        code.ifnull(skip);
                        code.aload(0);
                        code.aload(tmpSlot[0]);
                        code.putfield(cdKeyboardInput, "moveVector", cdVec2);
                        code.labelBinding(skip);
                        inserted[0]++;
                    }
                    code.with(el);
                }));
                return;
            }
            cb.with(ce);
        });
        if (inserted[0] == 0) {
            throw new IllegalStateException(
                "Mc264Hooks: failed to insert tail hook in " + CLS_KEYBOARD_INPUT + ".tick()V");
        }
        return out;
    }

    /**
     * Patches {@code SoundEngine.play(SoundInstance)} immediately after the first
     * {@code SoundInstance.getVolume()F} call (which in {@code 26.4.1} runs after
     * {@code resolveAndSelectSound} succeeded and before {@code notifyListeners} subtitles and
     * channel creation). When {@code Mc264ClientVoices.shouldCancelClientSound(instance, volume)}
     * returns {@code true}, returns {@code SoundEngine$PlayResult.NOT_STARTED}.
     */
    private static byte[] patchSoundEngine(byte[] classBytes, ClassHierarchyResolver resolver) {
        String siInternal = "net/minecraft/client/resources/sounds/SoundInstance";
        String prInternal = "net/minecraft/client/sounds/SoundEngine$PlayResult";
        String playDesc = "(L" + siInternal + ";)L" + prInternal + ";";
        String hookDesc = "(L" + siInternal + ";F)Z";
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        var cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        var model = cf.parse(classBytes);
        java.lang.classfile.MethodModel target = null;
        for (var mm : model.methods()) {
            if (!mm.flags().has(java.lang.reflect.AccessFlag.STATIC)
                && "play".equals(mm.methodName().stringValue())
                && playDesc.equals(mm.methodType().stringValue())
                && mm.code().isPresent()) {
                target = mm;
                break;
            }
        }
        if (target == null) {
            throw new IllegalStateException(
                "Mc264Hooks: missing play" + playDesc + " anchor in " + CLS_SOUND_ENGINE);
        }
        int resolveIdx = -1;
        int volIdx = -1;
        int notifyIdx = -1;
        int idx = 0;
        for (var el : target.code().orElseThrow()) {
            if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                String owner = inv.owner().asInternalName();
                String name = inv.name().stringValue();
                String desc = inv.type().stringValue();
                if (CLIENT_VOICES.equals(owner)
                    && "shouldCancelClientSound".equals(name)
                    && hookDesc.equals(desc)) {
                    return null;
                }
                if (resolveIdx < 0 && siInternal.equals(owner)
                    && "resolveAndSelectSound".equals(name)
                    && "(Lnet/minecraft/client/sounds/SoundManager;)Z".equals(desc)) {
                    resolveIdx = idx;
                } else if (volIdx < 0 && siInternal.equals(owner)
                    && "getVolume".equals(name)
                    && "()F".equals(desc)) {
                    volIdx = idx;
                } else if (notifyIdx < 0 && CLS_SOUND_ENGINE.equals(owner)
                    && "notifyListeners".equals(name)) {
                    notifyIdx = idx;
                }
            }
            idx++;
        }
        if (resolveIdx < 0 || volIdx <= resolveIdx || notifyIdx <= volIdx) {
            throw new IllegalStateException(
                "Mc264Hooks: expected resolveAndSelectSound -> getVolume -> notifyListeners in "
                    + CLS_SOUND_ENGINE + ".play (got " + resolveIdx + ", " + volIdx + ", " + notifyIdx + ")");
        }
        var cdClientVoices = java.lang.constant.ClassDesc.ofInternalName(CLIENT_VOICES);
        var cdPlayResult = java.lang.constant.ClassDesc.ofInternalName(prInternal);
        var mtdHook = java.lang.constant.MethodTypeDesc.ofDescriptor(hookDesc);
        int[] inserted = { 0 };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof java.lang.classfile.MethodModel mm
                && mm.code().isPresent()
                && !mm.flags().has(java.lang.reflect.AccessFlag.STATIC)
                && "play".equals(mm.methodName().stringValue())
                && playDesc.equals(mm.methodType().stringValue())) {
                cb.transformMethod(mm, java.lang.classfile.MethodTransform.transformingCode((code, el) -> {
                    code.with(el);
                    if (inserted[0] == 0
                        && el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                        && siInternal.equals(inv.owner().asInternalName())
                        && "getVolume".equals(inv.name().stringValue())
                        && "()F".equals(inv.type().stringValue())) {
                        var cont = code.newLabel();
                        code.dup();
                        code.aload(1);
                        code.swap();
                        code.invokestatic(cdClientVoices, "shouldCancelClientSound", mtdHook);
                        code.ifeq(cont);
                        code.pop();
                        code.getstatic(cdPlayResult, "NOT_STARTED", cdPlayResult);
                        code.areturn();
                        code.labelBinding(cont);
                        inserted[0]++;
                    }
                }));
            } else if (ce instanceof java.lang.classfile.MethodModel mm
                && mm.code().isPresent()
                && !mm.flags().has(java.lang.reflect.AccessFlag.STATIC)
                && "resume".equals(mm.methodName().stringValue())
                && "()V".equals(mm.methodType().stringValue())) {
                var mtdResume = java.lang.constant.MethodTypeDesc.ofDescriptor(
                    "(L" + CLS_SOUND_ENGINE + ";)V");
                cb.transformMethod(mm, java.lang.classfile.MethodTransform.transformingCode((code, el) -> {
                    if (el instanceof java.lang.classfile.instruction.ReturnInstruction) {
                        code.aload(0);
                        code.invokestatic(cdClientVoices, "onSoundEngineResume", mtdResume);
                    }
                    code.with(el);
                }));
            } else {
                cb.with(ce);
            }
        });
        if (inserted[0] != 1) {
            throw new IllegalStateException(
                "Mc264Hooks: failed to insert sound-watch hook in " + CLS_SOUND_ENGINE + ".play");
        }
        boolean hasLoaded = false;
        boolean hasInstMap = false;
        boolean hasQueuedMap = false;
        for (var fm : model.fields()) {
            String fn = fm.fieldName().stringValue();
            if ("loaded".equals(fn)) hasLoaded = true;
            else if ("instanceToChannel".equals(fn)) hasInstMap = true;
            else if ("queuedSounds".equals(fn)) hasQueuedMap = true;
        }
        if (hasLoaded && hasInstMap && hasQueuedMap) {
            byte[] acc = ClassFileHooker.implementFieldAccessors(
                out,
                SOUND_ENGINE_ACCESS,
                List.of(
                    new ClassFileHooker.FieldAccessor("loaded", "Z", "marrow$isLoaded", null),
                    new ClassFileHooker.FieldAccessor(
                        "instanceToChannel", "Ljava/util/Map;", "marrow$getInstanceToChannel", null),
                    new ClassFileHooker.FieldAccessor(
                        "queuedSounds", "Ljava/util/Map;", "marrow$getQueuedSounds", null)
                ),
                resolver
            );
            if (acc != null) {
                out = acc;
            }
        }
        return out;
    }

    /**
     * Client-only patch on {@code net.minecraft.client.sounds.MusicManager} for
     * {@code Audio.set_music_delay} and {@code Audio.music_state} (#1402):
     * <ol>
     *   <li>Weaves {@link #MUSIC_MANAGER_ACCESS} getters for private {@code currentMusic} and
     *       {@code nextSongDelay} with zero reflection.</li>
     *   <li>Redirects {@code Music.minDelay()I} and {@code Music.maxDelay()I} in {@code tick()V}
     *       to {@code Mc264ClientVoices.musicMinDelay} / {@code musicMaxDelay} so shorter rules
     *       clamp {@code nextSongDelay} on the next tick and longer rules are not capped by
     *       vanilla's {@code maxDelay}.</li>
     *   <li>Wraps {@code MusicManager$MusicFrequency.getNextSongDelay(Music, RandomSource)I} in
     *       {@code tick()V}, {@code stopPlaying()V}, and {@code setMinutesBetweenSongs} with
     *       {@code Mc264ClientVoices.overrideNextSongDelay(int, Music, RandomSource)I} so matching
     *       rules override {@code MusicFrequency.CONSTANT} and the 10/20-minute caps without
     *       patching the nested enum or calling its private method via reflection.</li>
     * </ol>
     */
    private static byte[] patchMusicManager(byte[] classBytes, ClassHierarchyResolver resolver) {
        String musicInternal = "net/minecraft/sounds/Music";
        String freqInternal = CLS_MUSIC_MANAGER + "$MusicFrequency";
        String randInternal = "net/minecraft/util/RandomSource";
        String getNextDesc = "(L" + musicInternal + ";L" + randInternal + ";)I";
        String minMaxHookDesc = "(L" + musicInternal + ";)I";
        String overrideDesc = "(IL" + musicInternal + ";L" + randInternal + ";)I";
        String setMinDesc = "(L" + freqInternal + ";)V";

        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        var cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        var initial = cf.parse(classBytes);
        boolean hasIface = false;
        for (var ie : initial.interfaces()) {
            if (MUSIC_MANAGER_ACCESS.equals(ie.asInternalName())) {
                hasIface = true;
                break;
            }
        }
        boolean hasHooks = false;
        for (var mm : initial.methods()) {
            if (mm.code().isEmpty()) {
                continue;
            }
            for (var el : mm.code().orElseThrow()) {
                if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                    && inv.opcode() == java.lang.classfile.Opcode.INVOKESTATIC
                    && CLIENT_VOICES.equals(inv.owner().asInternalName())
                    && "overrideNextSongDelay".equals(inv.name().stringValue())
                    && overrideDesc.equals(inv.type().stringValue())) {
                    hasHooks = true;
                    break;
                }
            }
            if (hasHooks) {
                break;
            }
        }
        if (hasIface && hasHooks) {
            return null;
        }

        byte[] cur = classBytes;
        if (!hasIface) {
            byte[] withAcc = ClassFileHooker.implementFieldAccessors(
                cur,
                MUSIC_MANAGER_ACCESS,
                List.of(
                    new ClassFileHooker.FieldAccessor(
                        "currentMusic",
                        "Lnet/minecraft/client/resources/sounds/SoundInstance;",
                        "marrow$getCurrentMusic",
                        null),
                    new ClassFileHooker.FieldAccessor(
                        "nextSongDelay", "I", "marrow$getNextSongDelay", null)
                ),
                resolver
            );
            if (withAcc != null) {
                cur = withAcc;
            }
        }
        if (hasHooks) {
            return cur;
        }

        var model = cf.parse(cur);
        var cdClientVoices = java.lang.constant.ClassDesc.ofInternalName(CLIENT_VOICES);
        var mtdMinMax = java.lang.constant.MethodTypeDesc.ofDescriptor(minMaxHookDesc);
        var mtdOverride = java.lang.constant.MethodTypeDesc.ofDescriptor(overrideDesc);
        int[] minCount = { 0 };
        int[] maxCount = { 0 };
        int[] nextCount = { 0 };
        int[] holdCount = { 0 };

        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof java.lang.classfile.MethodModel mm
                && mm.code().isPresent()
                && !mm.flags().has(java.lang.reflect.AccessFlag.STATIC)) {
                String name = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                boolean isTick = "tick".equals(name) && "()V".equals(desc);
                boolean isStop = "stopPlaying".equals(name) && "()V".equals(desc);
                boolean isSetMin = "setMinutesBetweenSongs".equals(name) && setMinDesc.equals(desc);
                if (isTick || isStop || isSetMin) {
                    int[] musicSlot = { -1 };
                    int[] randSlot = { -1 };
                    cb.transformMethod(mm, java.lang.classfile.MethodTransform.transformingCode(new java.lang.classfile.CodeTransform() {
                        @Override
                        public void atStart(java.lang.classfile.CodeBuilder code) {
                            if (isTick) {
                                var cont = code.newLabel();
                                code.invokestatic(cdClientVoices, "isMusicHeld",
                                    java.lang.constant.MethodTypeDesc.ofDescriptor("()Z"));
                                code.ifeq(cont);
                                code.return_();
                                code.labelBinding(cont);
                                holdCount[0]++;
                            }
                        }
                        @Override
                        public void accept(java.lang.classfile.CodeBuilder code, java.lang.classfile.CodeElement el) {
                        if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                            && inv.opcode() == java.lang.classfile.Opcode.INVOKEVIRTUAL) {
                            String owner = inv.owner().asInternalName();
                            String iname = inv.name().stringValue();
                            String itype = inv.type().stringValue();
                            if (isTick && musicInternal.equals(owner) && "()I".equals(itype)) {
                                if ("minDelay".equals(iname)) {
                                    code.invokestatic(cdClientVoices, "musicMinDelay", mtdMinMax);
                                    minCount[0]++;
                                    return;
                                }
                                if ("maxDelay".equals(iname)) {
                                    code.invokestatic(cdClientVoices, "musicMaxDelay", mtdMinMax);
                                    maxCount[0]++;
                                    return;
                                }
                            }
                            if (freqInternal.equals(owner)
                                && "getNextSongDelay".equals(iname)
                                && getNextDesc.equals(itype)) {
                                if (musicSlot[0] < 0) {
                                    musicSlot[0] = code.allocateLocal(java.lang.classfile.TypeKind.REFERENCE);
                                    randSlot[0] = code.allocateLocal(java.lang.classfile.TypeKind.REFERENCE);
                                }
                                code.astore(randSlot[0]);
                                code.astore(musicSlot[0]);
                                code.aload(musicSlot[0]);
                                code.aload(randSlot[0]);
                                code.with(el);
                                code.aload(musicSlot[0]);
                                code.aload(randSlot[0]);
                                code.invokestatic(cdClientVoices, "overrideNextSongDelay", mtdOverride);
                                nextCount[0]++;
                                return;
                            }
                        }
                        code.with(el);
                        }
                    }));
                    return;
                }
            }
            cb.with(ce);
        });
        if (minCount[0] != 1 || maxCount[0] != 1 || nextCount[0] != 3 || holdCount[0] != 1) {
            throw new IllegalStateException(
                "Mc264Hooks: unexpected " + CLS_MUSIC_MANAGER + " anchors (minDelay=" + minCount[0]
                    + ", maxDelay=" + maxCount[0] + ", getNextSongDelay=" + nextCount[0]
                    + ", hold=" + holdCount[0] + ")");
        }
        return out;
    }

    /**
     * Wraps {@code ModelBlockRenderer.tesselateBlock} with a thread-local
     * {@code TerrainMaterialClassifier.beginBlock} / {@code endBlock} {@code try/finally} scope so
     * every emitted terrain quad inherits its block's metadata and no stale tag leaks on return or
     * exception.
     */
    private static byte[] patchModelBlockRenderer(byte[] classBytes, ClassHierarchyResolver resolver) {
        String tessDesc = "(Lnet/minecraft/client/renderer/block/BlockQuadOutput;FFF"
            + "Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
            + "Lnet/minecraft/core/BlockPos;"
            + "Lnet/minecraft/world/level/block/state/BlockState;"
            + "Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)V";
        if (methodCalls(classBytes, "tesselateBlock", tessDesc, TERRAIN_MATERIAL, "beginBlock")) {
            return null;
        }
        var cdMat = java.lang.constant.ClassDesc.ofInternalName(TERRAIN_MATERIAL);
        var beginDesc = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/client/renderer/block/BlockAndTintGetter;"
                + "Lnet/minecraft/core/BlockPos;"
                + "Lnet/minecraft/world/level/block/state/BlockState;)I");
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        var cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        var model = cf.parse(classBytes);
        boolean[] matched = { false };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof java.lang.classfile.MethodModel mm && mm.code().isPresent()
                && "tesselateBlock".equals(mm.methodName().stringValue())
                && tessDesc.equals(mm.methodType().stringValue())) {
                matched[0] = true;
                cb.transformMethod(mm, java.lang.classfile.MethodTransform.transformingCode(
                    wrapWithMaterialScope(code -> {
                        code.aload(5); // BlockAndTintGetter
                        code.aload(6); // BlockPos
                        code.aload(7); // BlockState
                        code.invokestatic(cdMat, "beginBlock", beginDesc);
                    })));
                return;
            }
            cb.with(ce);
        });
        if (!matched[0]) {
            throw new IllegalStateException(
                "Mc264Hooks: missing tesselateBlock anchor in " + CLS_MODEL_BLOCK_RENDERER);
        }
        return out;
    }

    /**
     * Hooks {@code SectionBufferBuilder} for per-face terrain metadata and opt-in quad subdivision:
     * <ul>
     *   <li>Head of {@code public addQuad(float, float, float, BakedQuad, QuadInstance)} calls
     *       {@code TerrainStrandSubdivider.tryAddSubdivided} and returns early when subdivided.</li>
     *   <li>Inside {@code private addQuad(BakedQuad, float, float, float, int, int, long)} right
     *       after {@code ByteBufferBuilder.reserve(int)}, stamps {@code packedData2.z}
     *       ({@code facePtr + 24}) via {@code TerrainMaterialClassifier.stampFace} and then calls
     *       {@code TerrainStrandSubdivider.stampAux} (no-op when disabled; writes {@code auxBits}
     *       or {@code 0} to {@code packedData2.w} at {@code facePtr + 28} while enabled).</li>
     *   <li>Scopes {@code addFluidQuad} to {@code TAG_RIGID} so fluid and other direct non-block
     *       faces never inherit stale memory or an active block tag.</li>
     * </ul>
     */
    private static byte[] patchSectionBufferBuilderMaterial(byte[] classBytes, ClassHierarchyResolver resolver) {
        String pubAddQuadDesc = "(FFFLnet/minecraft/client/resources/model/geometry/BakedQuad;"
            + "Lcom/mojang/blaze3d/vertex/QuadInstance;)V";
        String addQuadDesc = "(Lnet/minecraft/client/resources/model/geometry/BakedQuad;FFFIIJ)V";
        String addFluidDesc = "(FFFLnet/minecraft/client/resources/model/geometry/BakedQuad;III)V";
        boolean pubAddQuadDone = methodCalls(classBytes, "addQuad", pubAddQuadDesc, TERRAIN_SUBDIV, "tryAddSubdivided");
        boolean stampFaceDone = methodCalls(classBytes, "addQuad", addQuadDesc, TERRAIN_MATERIAL, "stampFace");
        boolean stampAuxDone = methodCalls(classBytes, "addQuad", addQuadDesc, TERRAIN_SUBDIV, "stampAux");
        boolean addQuadDone = stampFaceDone && stampAuxDone;
        boolean addFluidDone = methodCalls(classBytes, "addFluidQuad", addFluidDesc, TERRAIN_MATERIAL, "beginRigid");
        if (pubAddQuadDone && addQuadDone && addFluidDone) {
            return null;
        }
        var cdMat = java.lang.constant.ClassDesc.ofInternalName(TERRAIN_MATERIAL);
        var cdSub = java.lang.constant.ClassDesc.ofInternalName(TERRAIN_SUBDIV);
        var trySubdivDesc = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lcom/mojang/blaze3d/vertex/SectionBufferBuilder;FFF"
                + "Lnet/minecraft/client/resources/model/geometry/BakedQuad;"
                + "Lcom/mojang/blaze3d/vertex/QuadInstance;)Z");
        var stampDesc = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(JLnet/minecraft/client/resources/model/geometry/BakedQuad;)V");
        var stampAuxDesc = java.lang.constant.MethodTypeDesc.ofDescriptor("(J)V");
        var beginRigidDesc = java.lang.constant.MethodTypeDesc.ofDescriptor("()I");
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        var cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        var model = cf.parse(classBytes);
        boolean[] matched = { addQuadDone, addQuadDone, addFluidDone, pubAddQuadDone };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof java.lang.classfile.MethodModel mm && mm.code().isPresent()) {
                String name = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                if (!pubAddQuadDone && "addQuad".equals(name) && pubAddQuadDesc.equals(desc)) {
                    matched[3] = true;
                    cb.transformMethod(mm, java.lang.classfile.MethodTransform.transformingCode(
                        new java.lang.classfile.CodeTransform() {
                            @Override
                            public void atStart(java.lang.classfile.CodeBuilder code) {
                                var cont = code.newLabel();
                                code.aload(0);
                                code.fload(1);
                                code.fload(2);
                                code.fload(3);
                                code.aload(4);
                                code.aload(5);
                                code.invokestatic(cdSub, "tryAddSubdivided", trySubdivDesc);
                                code.ifeq(cont);
                                code.return_();
                                code.labelBinding(cont);
                            }

                            @Override
                            public void accept(java.lang.classfile.CodeBuilder code, java.lang.classfile.CodeElement el) {
                                code.with(el);
                            }
                        }));
                    return;
                }
                if (!addQuadDone && "addQuad".equals(name) && addQuadDesc.equals(desc)) {
                    matched[0] = true;
                    cb.transformMethod(mm, java.lang.classfile.MethodTransform.transformingCode((code, el) -> {
                        if (!matched[1]
                            && !stampFaceDone
                            && el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                            && "com/mojang/blaze3d/vertex/ByteBufferBuilder".equals(inv.owner().asInternalName())
                            && "reserve".equals(inv.name().stringValue())
                            && "(I)J".equals(inv.type().stringValue())) {
                            matched[1] = true;
                            code.with(el);
                            code.dup2();
                            code.aload(1);
                            code.invokestatic(cdMat, "stampFace", stampDesc);
                            if (!stampAuxDone) {
                                code.dup2();
                                code.invokestatic(cdSub, "stampAux", stampAuxDesc);
                            }
                            return;
                        }
                        if (!matched[1]
                            && stampFaceDone
                            && !stampAuxDone
                            && el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                            && TERRAIN_MATERIAL.equals(inv.owner().asInternalName())
                            && "stampFace".equals(inv.name().stringValue())) {
                            matched[1] = true;
                            code.with(el);
                            code.dup2();
                            code.invokestatic(cdSub, "stampAux", stampAuxDesc);
                            return;
                        }
                        code.with(el);
                    }));
                    return;
                }
                if (!addFluidDone && "addFluidQuad".equals(name) && addFluidDesc.equals(desc)) {
                    matched[2] = true;
                    cb.transformMethod(mm, java.lang.classfile.MethodTransform.transformingCode(
                        wrapWithMaterialScope(code -> code.invokestatic(cdMat, "beginRigid", beginRigidDesc))));
                    return;
                }
            }
            cb.with(ce);
        });
        if (!matched[0] || !matched[1] || !matched[2] || !matched[3]) {
            throw new IllegalStateException(
                "Mc264Hooks: missing anchor in " + CLS_SECTION_BUFFER_BUILDER
                    + " (addQuad=" + matched[0] + ", reserve=" + matched[1]
                    + ", addFluidQuad=" + matched[2] + ", pubAddQuad=" + matched[3] + ")");
        }
        return out;
    }

    private static java.lang.classfile.CodeTransform wrapWithMaterialScope(
        java.util.function.Consumer<java.lang.classfile.CodeBuilder> emitBegin
    ) {
        var cdMat = java.lang.constant.ClassDesc.ofInternalName(TERRAIN_MATERIAL);
        var endDesc = java.lang.constant.MethodTypeDesc.ofDescriptor("(I)V");
        return new java.lang.classfile.CodeTransform() {
            private int prevSlot = -1;
            private java.lang.classfile.Label tryStart;

            @Override
            public void atStart(java.lang.classfile.CodeBuilder code) {
                prevSlot = code.allocateLocal(java.lang.classfile.TypeKind.INT);
                emitBegin.accept(code);
                code.istore(prevSlot);
                tryStart = code.newBoundLabel();
            }

            @Override
            public void accept(java.lang.classfile.CodeBuilder code, java.lang.classfile.CodeElement el) {
                if (el instanceof java.lang.classfile.instruction.ReturnInstruction) {
                    code.iload(prevSlot);
                    code.invokestatic(cdMat, "endBlock", endDesc);
                }
                code.with(el);
            }

            @Override
            public void atEnd(java.lang.classfile.CodeBuilder code) {
                var tryEnd = code.newBoundLabel();
                var handler = code.newBoundLabel();
                int exSlot = code.allocateLocal(java.lang.classfile.TypeKind.REFERENCE);
                code.astore(exSlot);
                code.iload(prevSlot);
                code.invokestatic(cdMat, "endBlock", endDesc);
                code.aload(exSlot);
                code.athrow();
                code.exceptionCatchAll(tryStart, tryEnd, handler);
            }
        };
    }

    /**
     * Idempotently injects {@code MarrowMobEffectInstanceAccess} with synthetic
     * {@code long marrow$appliedNanos} and {@code long marrow$updatedNanos} fields (default
     * {@code 0L} = unknown) onto {@code MobEffectInstance}. Existing constructors, {@code CODEC},
     * {@code equals}, and {@code hashCode} are left untouched.
     */
    static byte[] patchMobEffectInstanceAccess(byte[] classBytes, ClassHierarchyResolver resolver) {
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        java.lang.classfile.ClassFile cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        java.lang.classfile.ClassModel model = cf.parse(classBytes);
        if (hasInterface(model, IFACE_MOB_EFFECT_INSTANCE_ACCESS)) {
            return null;
        }
        java.lang.constant.ClassDesc cdSelf = java.lang.constant.ClassDesc.ofInternalName(CLS_MOB_EFFECT_INSTANCE);
        java.lang.constant.ClassDesc cdAccess = java.lang.constant.ClassDesc.ofInternalName(IFACE_MOB_EFFECT_INSTANCE_ACCESS);
        java.lang.constant.ClassDesc cdLong = java.lang.constant.ConstantDescs.CD_long;
        boolean addApplied = !hasField(model, "marrow$appliedNanos", "J");
        boolean addUpdated = !hasField(model, "marrow$updatedNanos", "J");
        int privSynth = java.lang.classfile.ClassFile.ACC_PRIVATE | java.lang.classfile.ClassFile.ACC_SYNTHETIC;
        int pubSynth = java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_SYNTHETIC;
        java.util.List<java.lang.constant.ClassDesc> ifaces = new java.util.ArrayList<>();
        for (java.lang.classfile.constantpool.ClassEntry ie : model.interfaces()) {
            ifaces.add(ie.asSymbol());
        }
        ifaces.add(cdAccess);
        return cf.transformClass(model, new java.lang.classfile.ClassTransform() {
            @Override
            public void accept(java.lang.classfile.ClassBuilder cb, java.lang.classfile.ClassElement ce) {
                if (ce instanceof java.lang.classfile.Interfaces) {
                    return;
                }
                cb.with(ce);
            }

            @Override
            public void atEnd(java.lang.classfile.ClassBuilder cb) {
                cb.withInterfaceSymbols(ifaces);
                if (addApplied) {
                    cb.withField("marrow$appliedNanos", cdLong, privSynth);
                }
                if (addUpdated) {
                    cb.withField("marrow$updatedNanos", cdLong, privSynth);
                }
                cb.withMethodBody("marrow$getAppliedNanos", java.lang.constant.MethodTypeDesc.ofDescriptor("()J"), pubSynth,
                    c -> c.aload(0).getfield(cdSelf, "marrow$appliedNanos", cdLong).lreturn());
                cb.withMethodBody("marrow$setAppliedNanos", java.lang.constant.MethodTypeDesc.ofDescriptor("(J)V"), pubSynth,
                    c -> c.aload(0).lload(1).putfield(cdSelf, "marrow$appliedNanos", cdLong).return_());
                cb.withMethodBody("marrow$getUpdatedNanos", java.lang.constant.MethodTypeDesc.ofDescriptor("()J"), pubSynth,
                    c -> c.aload(0).getfield(cdSelf, "marrow$updatedNanos", cdLong).lreturn());
                cb.withMethodBody("marrow$setUpdatedNanos", java.lang.constant.MethodTypeDesc.ofDescriptor("(J)V"), pubSynth,
                    c -> c.aload(0).lload(1).putfield(cdSelf, "marrow$updatedNanos", cdLong).return_());
            }
        });
    }

    /**
     * Idempotently patches {@code LivingEntity.addEffect(MobEffectInstance, Entity)} to filter or
     * cancel incoming effects via {@code Mc264EntityTraits.filterAddEffect} (applying
     * {@code TRAIT_STAT_{GOOD,BAD}_EFFECT_DURATION_MULT} and dispatching {@code .EffectApply}),
     * {@code LivingEntity.knockback(DDD,DamageSource,FZ)V} to scale incoming strength via
     * {@code Mc264EntityTraits.scaleKnockback}, and {@code onEffectAdded} /
     * {@code onEffectUpdated} / {@code forceAddEffect} to record monotonic server-side
     * application and latest-accepted-update stamps via {@code Mc264EntityInspect}.
     */
    static byte[] patchLivingEntityEffectsAndTraits(byte[] classBytes, ClassHierarchyResolver resolver) {
        String addDesc = "(Lnet/minecraft/world/effect/MobEffectInstance;Lnet/minecraft/world/entity/Entity;)Z";
        String kbDesc = "(DDDLnet/minecraft/world/damagesource/DamageSource;FZ)V";
        String effAddedDesc = "(Lnet/minecraft/world/effect/MobEffectInstance;Lnet/minecraft/world/entity/Entity;)V";
        String effUpdatedDesc = "(Lnet/minecraft/world/effect/MobEffectInstance;ZLnet/minecraft/world/entity/Entity;)V";
        String relMoveDesc = "(Lnet/minecraft/world/phys/Vec3;F)Lnet/minecraft/world/phys/Vec3;";
        boolean needAdd = !methodCalls(classBytes, "addEffect", addDesc, ENTITY_TRAITS, "filterAddEffect");
        boolean needKb = !methodCalls(classBytes, "knockback", kbDesc, ENTITY_TRAITS, "scaleKnockback");
        boolean needEffAdded = !methodCalls(classBytes, "onEffectAdded", effAddedDesc, ENTITY_INSPECT, "onLivingEffectApplied");
        boolean needEffUpdated = !methodCalls(classBytes, "onEffectUpdated", effUpdatedDesc, ENTITY_INSPECT, "onLivingEffectUpdated");
        boolean needForceAdd = !methodCalls(classBytes, "forceAddEffect", effAddedDesc, ENTITY_INSPECT, "onLivingEffectApplied");
        boolean needClimbAsc = !methodCalls(classBytes, "handleRelativeFrictionAndCalculateMovement",
            relMoveDesc, ENTITY_TRAITS, "scaleClimbAscent");
        if (!needAdd && !needKb && !needEffAdded && !needEffUpdated && !needForceAdd && !needClimbAsc) {
            return null;
        }
        var cdTraits = java.lang.constant.ClassDesc.ofInternalName(ENTITY_TRAITS);
        var cdInspect = java.lang.constant.ClassDesc.ofInternalName(ENTITY_INSPECT);
        var mtdAdd = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/world/entity/LivingEntity;"
                + "Lnet/minecraft/world/effect/MobEffectInstance;"
                + "Lnet/minecraft/world/entity/Entity;)"
                + "Lnet/minecraft/world/effect/MobEffectInstance;");
        var mtdKb = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(DLnet/minecraft/world/entity/LivingEntity;)D");
        var mtdEffApplied = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/world/entity/LivingEntity;"
                + "Lnet/minecraft/world/effect/MobEffectInstance;)V");
        var mtdEffUpdated = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/world/entity/LivingEntity;"
                + "Lnet/minecraft/world/effect/MobEffectInstance;Z)V");
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        var cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        var model = cf.parse(classBytes);
        boolean[] matchedAdd = { !needAdd };
        boolean[] matchedKb = { !needKb };
        boolean[] matchedEffAdded = { !needEffAdded };
        boolean[] matchedEffUpdated = { !needEffUpdated };
        boolean[] matchedForceAdd = { !needForceAdd };
        int[] matchedClimbAsc = { needClimbAsc ? 0 : 1 };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof java.lang.classfile.MethodModel mm && mm.code().isPresent()) {
                String mn = mm.methodName().stringValue();
                String md = mm.methodType().stringValue();
                if (needAdd && "addEffect".equals(mn) && addDesc.equals(md)) {
                    matchedAdd[0] = true;
                    cb.transformMethod(mm, java.lang.classfile.MethodTransform.transformingCode(
                        new java.lang.classfile.CodeTransform() {
                            @Override
                            public void atStart(java.lang.classfile.CodeBuilder code) {
                                code.aload(0);
                                code.aload(1);
                                code.aload(2);
                                code.invokestatic(cdTraits, "filterAddEffect", mtdAdd);
                                code.dup();
                                code.astore(1);
                                var cont = code.newLabel();
                                code.ifnonnull(cont);
                                code.iconst_0();
                                code.ireturn();
                                code.labelBinding(cont);
                            }

                            @Override
                            public void accept(java.lang.classfile.CodeBuilder code, java.lang.classfile.CodeElement el) {
                                code.with(el);
                            }
                        }));
                    return;
                }
                if (needKb && "knockback".equals(mn) && kbDesc.equals(md)) {
                    matchedKb[0] = true;
                    cb.transformMethod(mm, java.lang.classfile.MethodTransform.transformingCode(
                        new java.lang.classfile.CodeTransform() {
                            @Override
                            public void atStart(java.lang.classfile.CodeBuilder code) {
                                code.dload(1);
                                code.aload(0);
                                code.invokestatic(cdTraits, "scaleKnockback", mtdKb);
                                code.dstore(1);
                            }

                            @Override
                            public void accept(java.lang.classfile.CodeBuilder code, java.lang.classfile.CodeElement el) {
                                code.with(el);
                            }
                        }));
                    return;
                }
                if (needEffAdded && "onEffectAdded".equals(mn) && effAddedDesc.equals(md)) {
                    matchedEffAdded[0] = true;
                    cb.transformMethod(mm, java.lang.classfile.MethodTransform.transformingCode(
                        new java.lang.classfile.CodeTransform() {
                            @Override
                            public void atStart(java.lang.classfile.CodeBuilder code) {
                                code.aload(0);
                                code.aload(1);
                                code.invokestatic(cdInspect, "onLivingEffectApplied", mtdEffApplied);
                            }

                            @Override
                            public void accept(java.lang.classfile.CodeBuilder code, java.lang.classfile.CodeElement el) {
                                code.with(el);
                            }
                        }));
                    return;
                }
                if (needEffUpdated && "onEffectUpdated".equals(mn) && effUpdatedDesc.equals(md)) {
                    matchedEffUpdated[0] = true;
                    cb.transformMethod(mm, java.lang.classfile.MethodTransform.transformingCode(
                        new java.lang.classfile.CodeTransform() {
                            @Override
                            public void atStart(java.lang.classfile.CodeBuilder code) {
                                code.aload(0);
                                code.aload(1);
                                code.iload(2);
                                code.invokestatic(cdInspect, "onLivingEffectUpdated", mtdEffUpdated);
                            }

                            @Override
                            public void accept(java.lang.classfile.CodeBuilder code, java.lang.classfile.CodeElement el) {
                                code.with(el);
                            }
                        }));
                    return;
                }
                if (needForceAdd && "forceAddEffect".equals(mn) && effAddedDesc.equals(md)) {
                    cb.transformMethod(mm, java.lang.classfile.MethodTransform.transformingCode(
                        new java.lang.classfile.CodeTransform() {
                            private boolean done;

                            @Override
                            public void accept(java.lang.classfile.CodeBuilder code, java.lang.classfile.CodeElement el) {
                                code.with(el);
                                // In forceAddEffect's replacement branch (prev != null), vanilla calls
                                // onEffectUpdated(newInst, true, source) instead of onEffectAdded.
                                // Reset both applied and updated stamps to the same replacement instant.
                                if (!done
                                    && el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                                    && "onEffectUpdated".equals(inv.name().stringValue())
                                    && effUpdatedDesc.equals(inv.type().stringValue())) {
                                    code.aload(0);
                                    code.aload(1);
                                    code.invokestatic(cdInspect, "onLivingEffectApplied", mtdEffApplied);
                                    done = true;
                                    matchedForceAdd[0] = true;
                                }
                            }
                        }));
                    return;
                }
                if (needClimbAsc && "handleRelativeFrictionAndCalculateMovement".equals(mn) && relMoveDesc.equals(md)) {
                    cb.transformMethod(mm, java.lang.classfile.MethodTransform.transformingCode(
                        (code, el) -> {
                            code.with(el);
                            if (el instanceof java.lang.classfile.instruction.ConstantInstruction ci
                                && ci.constantValue() instanceof Double d
                                && d.doubleValue() == 0.2d) {
                                code.aload(0);
                                code.invokestatic(cdTraits, "scaleClimbAscent", mtdKb);
                                matchedClimbAsc[0]++;
                            }
                        }));
                    return;
                }
            }
            cb.with(ce);
        });
        if (!matchedAdd[0]) {
            throw new IllegalStateException("Mc264Hooks: missing addEffect anchor in " + CLS_LIVING_ENTITY);
        }
        if (!matchedKb[0]) {
            throw new IllegalStateException("Mc264Hooks: missing knockback anchor in " + CLS_LIVING_ENTITY);
        }
        if (!matchedEffAdded[0]) {
            throw new IllegalStateException("Mc264Hooks: missing onEffectAdded anchor in " + CLS_LIVING_ENTITY);
        }
        if (!matchedEffUpdated[0]) {
            throw new IllegalStateException("Mc264Hooks: missing onEffectUpdated anchor in " + CLS_LIVING_ENTITY);
        }
        if (!matchedForceAdd[0]) {
            throw new IllegalStateException("Mc264Hooks: missing forceAddEffect/onEffectUpdated anchor in " + CLS_LIVING_ENTITY);
        }
        if (matchedClimbAsc[0] != 1) {
            throw new IllegalStateException(
                "Mc264Hooks: expected 1 0.2d climb-ascent anchor in " + CLS_LIVING_ENTITY
                    + ".handleRelativeFrictionAndCalculateMovement, got " + matchedClimbAsc[0]);
        }
        return out;
    }

    /**
     * Idempotently hooks {@code Player.attack(Entity)}'s critical-hit decision and multiplier:
     * <ol>
     *   <li>Immediately after the {@code istore} following {@code canCriticalAttack(Entity)Z}
     *       (so {@code attackCharge <= 0.9f} hits are also observed), invokes
     *       {@code Mc264EntityTraits.onPlayerCrit(player, target, baseDamage, attackCharge, vanillaCrit)}
     *       and stores the returned boolean back into the {@code isCritical} local.</li>
     *   <li>Immediately after the {@code 1.5f} constant load, invokes
     *       {@code Mc264EntityTraits.scaleCriticalFactor(factor, player)} to apply any
     *       {@code .PlayerCrit} override factor and {@code TRAIT_STAT_CRITICAL_DAMAGE_MULT}.</li>
     * </ol>
     */
    private static byte[] patchPlayerCritDamage(byte[] classBytes, ClassHierarchyResolver resolver) {
        String atkDesc = "(Lnet/minecraft/world/entity/Entity;)V";
        boolean hasDecision = methodCalls(classBytes, "attack", atkDesc, ENTITY_TRAITS, "onPlayerCrit");
        boolean hasScale = methodCalls(classBytes, "attack", atkDesc, ENTITY_TRAITS, "scaleCriticalFactor");
        if (hasDecision && hasScale) {
            return null;
        }
        var cdTraits = java.lang.constant.ClassDesc.ofInternalName(ENTITY_TRAITS);
        var mtdOnCrit = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/Entity;FFZ)Z");
        var mtdCrit = java.lang.constant.MethodTypeDesc.ofDescriptor(
            "(FLnet/minecraft/world/entity/player/Player;)F");
        ClassHierarchyResolver eff = ClassFileHooker.offlineResolver(resolver);
        var cf = java.lang.classfile.ClassFile.of(
            java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(eff));
        var model = cf.parse(classBytes);
        boolean[] matchedDecision = { hasDecision };
        boolean[] matchedScale = { hasScale };
        byte[] out = cf.transformClass(model, (cb, ce) -> {
            if (ce instanceof java.lang.classfile.MethodModel mm && mm.code().isPresent()
                && "attack".equals(mm.methodName().stringValue())
                && atkDesc.equals(mm.methodType().stringValue())) {
                cb.transformMethod(mm, java.lang.classfile.MethodTransform.transformingCode(
                    new java.lang.classfile.CodeTransform() {
                        private boolean wantChargeStore;
                        private int chargeSlot = -1;
                        private boolean wantBaseDmgStore;
                        private int baseDmgSlot = -1;
                        private boolean sawCritCheck;
                        private boolean doneDecision = hasDecision;
                        private boolean doneScale = hasScale;

                        @Override
                        public void accept(java.lang.classfile.CodeBuilder code, java.lang.classfile.CodeElement el) {
                            code.with(el);
                            if (doneDecision && doneScale) return;
                            if (chargeSlot < 0 && el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                                && "getAttackStrengthScale".equals(inv.name().stringValue())
                                && "(F)F".equals(inv.type().stringValue())) {
                                wantChargeStore = true;
                            } else if (wantChargeStore
                                && el instanceof java.lang.classfile.instruction.StoreInstruction st
                                && st.typeKind() == java.lang.classfile.TypeKind.FLOAT) {
                                chargeSlot = st.slot();
                                wantChargeStore = false;
                            } else if (!sawCritCheck && el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                                && "getAttackDamageBonus".equals(inv.name().stringValue())) {
                                wantBaseDmgStore = true;
                            } else if (wantBaseDmgStore
                                && el instanceof java.lang.classfile.instruction.StoreInstruction st
                                && st.typeKind() == java.lang.classfile.TypeKind.FLOAT) {
                                baseDmgSlot = st.slot();
                                wantBaseDmgStore = false;
                            } else if (!sawCritCheck && el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                                && "canCriticalAttack".equals(inv.name().stringValue())
                                && "(Lnet/minecraft/world/entity/Entity;)Z".equals(inv.type().stringValue())) {
                                sawCritCheck = true;
                            } else if (sawCritCheck && !doneDecision
                                && el instanceof java.lang.classfile.instruction.StoreInstruction st
                                && st.typeKind() == java.lang.classfile.TypeKind.INT) {
                                if (baseDmgSlot >= 0 && chargeSlot >= 0) {
                                    int critSlot = st.slot();
                                    code.aload(0);
                                    code.aload(1);
                                    code.fload(baseDmgSlot);
                                    code.fload(chargeSlot);
                                    code.iload(critSlot);
                                    code.invokestatic(cdTraits, "onPlayerCrit", mtdOnCrit);
                                    code.istore(critSlot);
                                    doneDecision = true;
                                    matchedDecision[0] = true;
                                }
                            } else if (sawCritCheck && !doneScale
                                && el instanceof java.lang.classfile.instruction.ConstantInstruction.LoadConstantInstruction ldc
                                && ldc.constantValue() instanceof Float fv
                                && fv.floatValue() == 1.5f) {
                                code.aload(0);
                                code.invokestatic(cdTraits, "scaleCriticalFactor", mtdCrit);
                                doneScale = true;
                                matchedScale[0] = true;
                            }
                        }
                    }));
                return;
            }
            cb.with(ce);
        });
        if (!matchedDecision[0] || !matchedScale[0]) {
            throw new IllegalStateException("Mc264Hooks: missing canCriticalAttack/1.5f anchor in " + CLS_PLAYER
                + " (decision=" + matchedDecision[0] + ", scale=" + matchedScale[0] + ")");
        }
        return out;
    }

    /**
     * Idempotently filters {@code getfield Abilities.instabuild:Z} inside
     * {@code MultiPlayerGameMode.{startDestroyBlock,continueDestroyBlock}} (client) and
     * {@code ServerPlayerGameMode.handleBlockBreakAction} (server) so {@code MarrowBlock}
     * {@code MINING_FLAG_CREATIVE_{MINE,NO_BREAK}_{FRONT,SIDE}} overrides enter survival-speed
     * mining (or zero-progress hold) instead of instant Creative break.
     */
    private static byte[] patchCreativeInstabuild(byte[] classBytes, ClassHierarchyResolver resolver, boolean client) {
        java.lang.classfile.ClassFile cf = resolver != null
            ? java.lang.classfile.ClassFile.of(java.lang.classfile.ClassFile.ClassHierarchyResolverOption.of(resolver))
            : java.lang.classfile.ClassFile.of();
        java.lang.classfile.ClassModel cm = cf.parse(classBytes);
        String targetOwner = client ? BLOCK_OPS_CLIENT : BLOCK_OPS;
        String targetDesc = client
            ? "(ZLnet/minecraft/client/Minecraft;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)Z"
            : "(ZLnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)Z";
        var cdTarget = java.lang.constant.ClassDesc.ofInternalName(targetOwner);
        var mtdTarget = java.lang.constant.MethodTypeDesc.ofDescriptor(targetDesc);
        var cdSelf = java.lang.constant.ClassDesc.ofInternalName(client ? CLS_MULTI_PLAYER_GAME_MODE : CLS_SERVER_PLAYER_GAME_MODE);
        var cdField = java.lang.constant.ClassDesc.ofInternalName(
            client ? "net/minecraft/client/Minecraft" : "net/minecraft/server/level/ServerLevel");
        String fieldName = client ? "minecraft" : "level";
        int dirSlot = client ? 2 : 3;
        boolean[] changed = { false };
        byte[] out = cf.transformClass(cm, (cb, ce) -> {
            if (ce instanceof java.lang.classfile.MethodModel mm) {
                String name = mm.methodName().stringValue();
                String desc = mm.methodType().stringValue();
                boolean want = client
                    ? (("startDestroyBlock".equals(name) || "continueDestroyBlock".equals(name))
                        && "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/Direction;)Z".equals(desc))
                    : ("handleBlockBreakAction".equals(name)
                        && "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/network/protocol/game/ServerboundPlayerActionPacket$Action;Lnet/minecraft/core/Direction;II)V".equals(desc));
                if (want) {
                    boolean already = mm.code().map(c -> c.elementStream().anyMatch(el ->
                        el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                            && targetOwner.equals(inv.owner().asInternalName())
                            && "filterCreativeInstabuild".equals(inv.name().stringValue()))).orElse(false);
                    if (!already) {
                        cb.transformMethod(mm, java.lang.classfile.MethodTransform.transformingCode((code, el) -> {
                            code.with(el);
                            if (el instanceof java.lang.classfile.instruction.FieldInstruction fi
                                && fi.opcode() == java.lang.classfile.Opcode.GETFIELD
                                && "net/minecraft/world/entity/player/Abilities".equals(fi.owner().asInternalName())
                                && "instabuild".equals(fi.name().stringValue())
                                && "Z".equals(fi.type().stringValue())) {
                                code.aload(0);
                                code.getfield(cdSelf, fieldName, cdField);
                                code.aload(1);
                                code.aload(dirSlot);
                                code.invokestatic(cdTarget, "filterCreativeInstabuild", mtdTarget);
                                changed[0] = true;
                            }
                        }));
                        return;
                    }
                }
            }
            cb.with(ce);
        });
        return changed[0] ? out : null;
    }
}
