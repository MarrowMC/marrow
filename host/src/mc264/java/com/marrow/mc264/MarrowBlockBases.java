package com.marrow.mc264;

import com.marrow.bridge.MarrowRegistryReset;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.WorldEventGate;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.stats.Stats;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.ColorRGBA;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.InsideBlockEffectApplier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.ScheduledTickAccess;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.ColoredFallingBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.GrowingPlantBodyBlock;
import net.minecraft.world.level.block.GrowingPlantHeadBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.NetherVines;
import net.minecraft.world.level.block.PressurePlateBlock;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.SimpleWaterloggedBlock;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.TorchBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.CeilingHangingSignBlock;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.StandingSignBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.WallHangingSignBlock;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.block.sounds.BlockSoundSet;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockSetType;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.WoodType;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.level.redstone.Orientation;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Minimal typed Minecraft {@code 26.4.1} subclasses of vanilla block classes backing {@code MBLB}
 * {@link McntDefs.BlockBase} entries. Each subclass preserves vanilla placement, connections,
 * waterlogging, collision, and redstone behaviour while forwarding Marrow's block event hooks.
 */
public final class MarrowBlockBases {
    /** Single-load idle fast path for minecart {@code BlockState.is(Blocks.POWERED_RAIL/ACTIVATOR_RAIL)} redirects. */
    private static volatile boolean hasCustomPoweredOrActivatorRail;

    /**
     * Redirect target for {@code BlockState.is(Object)} in {@code AbstractMinecart},
     * {@code OldMinecartBehavior}, and {@code NewMinecartBehavior} so custom
     * {@code BlockBase.Rail} {@code .Powered} and {@code .Activator} rails accelerate/brake and
     * trigger carts like vanilla {@code Blocks.POWERED_RAIL} and {@code Blocks.ACTIVATOR_RAIL}.
     */
    public static boolean isRailBlock(BlockState state, Object target) {
        if (state == null) return false;
        if (target instanceof Block b && state.is(b)) return true;
        if (!hasCustomPoweredOrActivatorRail) return false;
        if (target == Blocks.POWERED_RAIL) {
            return state.getBlock() instanceof MarrowPoweredRailBlock pr && !pr.activator;
        }
        if (target == Blocks.ACTIVATOR_RAIL) {
            return state.getBlock() instanceof MarrowPoweredRailBlock pr && pr.activator;
        }
        return false;
    }
    /** Common identity interface implemented by {@link MarrowBlock} and all vanilla-base subclasses. */
    public interface MarrowBlockRef {
        /** Zero-based Marrow content definition ID. */
        int defId();

        /** One-based wire definition ID carried in {@code EventRecord} payloads. */
        int wireDefId();
    }

    /** Marker implemented by Marrow standing and wall signs for {@code BlockEntityTypes.SIGN.isValid}. */
    public interface MarrowSignRef extends MarrowBlockRef {}

    /** Marker implemented by Marrow ceiling and wall hanging signs for {@code BlockEntityTypes.HANGING_SIGN.isValid}. */
    public interface MarrowHangingSignRef extends MarrowBlockRef {}

    /** Marker implemented by Marrow standing and wall skulls for {@code BlockEntityTypes.SKULL.isValid}. */
    public interface MarrowSkullRef extends MarrowBlockRef {}

    /** Common marker for Marrow container block bases supporting {@code container_publish_slot} and {@code comparator_set}. */
    public interface MarrowContainerBaseRef extends MarrowBlockRef {
        /** Returns {@code true} when {@code WorldWrite.comparator_set} overrides vanilla comparator output. */
        boolean hasDynamicAnalogOutput();
        /** Enables {@code WorldWrite.comparator_set} override for this block. */
        void markDynamicAnalogOutput();
    }

    /** Marker implemented by Marrow chests for {@code BlockEntityType.isValid} and {@code Mc264ChestsClient}. */
    public interface MarrowChestRef extends MarrowContainerBaseRef {
        /** Block identifier resolved through {@code Sheets.CHEST_MAPPER} ({@code entity/chest/<path>[_left|_right]}). */
        net.minecraft.resources.Identifier chestTextureId();
        /** Returns {@code true} when this chest joins into a double chest with the exact same {@link Block}. */
        boolean allowsDouble();
        /** Returns the single-chest slot count ({@code 9..252}, multiple of {@code 9}, default {@code 27}). */
        int containerSlots();
    }

    /** Marker implemented by Marrow barrels for {@code BlockEntityType.isValid}. */
    public interface MarrowBarrelRef extends MarrowContainerBaseRef {
        /** Returns the barrel slot count ({@code 9..252}, multiple of {@code 9}, default {@code 27}). */
        int containerSlots();
    }

    /** Marker implemented by Marrow shulker boxes for {@code BlockEntityTypes.SHULKER_BOX.isValid} and {@code Mc264ChestsClient}. */
    public interface MarrowShulkerBoxRef extends MarrowContainerBaseRef {
        /** Block identifier resolved through {@code Sheets.SHULKER_MAPPER} ({@code entity/shulker/<path>}). */
        net.minecraft.resources.Identifier shulkerTextureId();
        /** Returns the shulker-box slot count ({@code 9..54}, multiple of {@code 9}, default {@code 27}). */
        int containerSlots();
    }

    /** Internal post-construction hook implemented by every vanilla-base subclass in this file. */
    private interface EntityInsideTarget {
        void configureEntityInside(long blockHash, boolean enabled);
    }

    /** Internal post-construction light hook applied before {@code BlockStateBase.initCache()}. */
    private interface LightConfigTarget {
        void configureLight(int lightConfig);
    }

    /** Custom {@link net.minecraft.world.level.block.SkullBlock.Type} registered in {@code SkullBlock.Type.TYPES}. */
    public static final class MarrowSkullType implements net.minecraft.world.level.block.SkullBlock.Type {
        private final String name;
        private volatile com.marrow.hostcore.McntExtDir.SkullDef def;

        MarrowSkullType(String name, com.marrow.hostcore.McntExtDir.SkullDef def) {
            this.name = name;
            this.def = def;
        }

        @Override public String getSerializedName() { return name; }
        public com.marrow.hostcore.McntExtDir.SkullDef def() { return def; }
        void setDef(com.marrow.hostcore.McntExtDir.SkullDef def) { this.def = def; }
    }

    private static MarrowSkullType registerSkullType(String id, com.marrow.hostcore.McntExtDir.SkullDef def) {
        synchronized (net.minecraft.world.level.block.SkullBlock.Type.TYPES) {
            net.minecraft.world.level.block.SkullBlock.Type existing =
                net.minecraft.world.level.block.SkullBlock.Type.TYPES.get(id);
            if (existing instanceof MarrowSkullType mst) {
                if (def != null) mst.setDef(def);
                return mst;
            }
            MarrowSkullType created = new MarrowSkullType(id, def);
            net.minecraft.world.level.block.SkullBlock.Type.TYPES.put(id, created);
            return created;
        }
    }

    private static final ConcurrentHashMap<String, WoodType> CUSTOM_WOOD_TYPES = new ConcurrentHashMap<>();

    private MarrowBlockBases() {}

    /** Applies vanilla-expected {@link BlockBehaviour.Properties} defaults for {@code kind}. */
    static void applyBaseProperties(int kind, BlockBehaviour.Properties props) {
        switch (kind) {
            case McntDefs.BLOCK_BASE_WALL, McntDefs.BLOCK_BASE_FENCE_GATE -> props.forceSolidOn();
            case McntDefs.BLOCK_BASE_PANE, McntDefs.BLOCK_BASE_TRAPDOOR -> props.noOcclusion();
            case McntDefs.BLOCK_BASE_DOOR -> props.noOcclusion().pushReaction(PushReaction.POPPED);
            case McntDefs.BLOCK_BASE_BUTTON, McntDefs.BLOCK_BASE_PRESSURE_PLATE ->
                props.noCollision().pushReaction(PushReaction.POPPED);
            case McntDefs.BLOCK_BASE_STANDING_SIGN, McntDefs.BLOCK_BASE_WALL_SIGN,
                 McntDefs.BLOCK_BASE_CEILING_HANGING_SIGN ->
                props.forceSolidOn().noCollision();
            case McntDefs.BLOCK_BASE_WALL_HANGING_SIGN ->
                props.forceSolidOn();
            case McntDefs.BLOCK_BASE_SKULL, McntDefs.BLOCK_BASE_WALL_SKULL ->
                props.noOcclusion()
                    .instrument(net.minecraft.world.level.block.state.properties.NoteBlockInstrument.CUSTOM_HEAD)
                    .pushReaction(PushReaction.POPPED);
            case McntDefs.BLOCK_BASE_FLOWER_POT ->
                props.noOcclusion().pushReaction(PushReaction.POPPED);
            case McntDefs.BLOCK_BASE_CHEST ->
                props.noOcclusion();
            case McntDefs.BLOCK_BASE_SHULKER_BOX ->
                props.forceSolidOn().dynamicShape().noOcclusion()
                    .isSuffocating((st, lvl, pos) ->
                        !(lvl.getBlockEntity(pos) instanceof net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity sbe)
                            || sbe.isClosed())
                    .pushReaction(PushReaction.POPPED);
            case McntDefs.BLOCK_BASE_CROP, McntDefs.BLOCK_BASE_BERRY_BUSH,
                 McntDefs.BLOCK_BASE_GROWING_PLANT ->
                props.noCollision().noOcclusion().randomTicks().pushReaction(PushReaction.POPPED);
            case McntDefs.BLOCK_BASE_VINE ->
                props.replaceable().noCollision().noOcclusion().randomTicks().pushReaction(PushReaction.POPPED);
            case McntDefs.BLOCK_BASE_GROWING_PLANT_BODY, McntDefs.BLOCK_BASE_DOUBLE_PLANT,
                 McntDefs.BLOCK_BASE_TORCH, McntDefs.BLOCK_BASE_WALL_TORCH ->
                props.noCollision().noOcclusion().pushReaction(PushReaction.POPPED);
            case McntDefs.BLOCK_BASE_RAIL ->
                props.noCollision().noOcclusion();
            case McntDefs.BLOCK_BASE_LEAVES ->
                props.randomTicks().noOcclusion()
                    .isValidSpawn((st, lvl, pos, type) -> type == EntityTypes.OCELOT || type == EntityTypes.PARROT)
                    .isSuffocating((st, lvl, pos) -> false)
                    .isRedstoneConductor((st, lvl, pos) -> false)
                    .pushReaction(PushReaction.POPPED);
            default -> {}
        }
    }

    /**
     * Returns whether a block of {@code kind} can return a non-empty collision shape during
     * {@code BlockStateBase.initCache()}. Accounts for vanilla 26.4.1 bases that force
     * {@code noCollision()} and bases that override {@code getCollisionShape} without checking
     * {@code BlockBehaviour.hasCollision}.
     */
    static boolean hasCollisionShape(int kind, boolean propsHaveCollision) {
        return switch (kind) {
            case McntDefs.BLOCK_BASE_BUTTON, McntDefs.BLOCK_BASE_PRESSURE_PLATE,
                 McntDefs.BLOCK_BASE_STANDING_SIGN, McntDefs.BLOCK_BASE_WALL_SIGN,
                 McntDefs.BLOCK_BASE_CEILING_HANGING_SIGN,
                 McntDefs.BLOCK_BASE_CROP, McntDefs.BLOCK_BASE_BERRY_BUSH,
                 McntDefs.BLOCK_BASE_VINE, McntDefs.BLOCK_BASE_GROWING_PLANT,
                 McntDefs.BLOCK_BASE_GROWING_PLANT_BODY, McntDefs.BLOCK_BASE_DOUBLE_PLANT,
                 McntDefs.BLOCK_BASE_TORCH, McntDefs.BLOCK_BASE_WALL_TORCH,
                 McntDefs.BLOCK_BASE_RAIL -> false;
            case McntDefs.BLOCK_BASE_WALL, McntDefs.BLOCK_BASE_FENCE,
                 McntDefs.BLOCK_BASE_FENCE_GATE, McntDefs.BLOCK_BASE_PANE,
                 McntDefs.BLOCK_BASE_WALL_HANGING_SIGN, McntDefs.BLOCK_BASE_SKULL -> true;
            default -> propsHaveCollision;
        };
    }

    /**
     * Picks a vanilla {@link BlockSetType} from the block's extras, tool mask, sound set, and
     * minimum tool tier.
     */
    static BlockSetType blockSetTypeFor(McntDefs.BlockDef bd) {
        if (bd.extras() != null && bd.extras().hasFlag(McntDefs.MBLX_BLOCK_SET_IRON)) {
            return BlockSetType.IRON;
        }
        if (bd.isWoodLike()) {
            return woodTypeFor(bd).setType();
        }
        int kind = bd.base().kind();
        if ((kind == McntDefs.BLOCK_BASE_DOOR || kind == McntDefs.BLOCK_BASE_TRAPDOOR)
            && (bd.toolKindMask() & McntDefs.TOOL_PICKAXE) != 0
            && bd.minToolTier() >= 2) {
            return BlockSetType.IRON;
        }
        return BlockSetType.STONE;
    }

    /**
     * Picks a vanilla {@link WoodType} from the block's {@code BlockSound} for
     * {@link FenceGateBlock} and wood-like {@link BlockSetType} blocks.
     *
     * <p>In Minecraft {@code 26.4.1}, {@code CRIMSON} and {@code WARPED} share identical
     * {@code NETHER_WOOD_*} sound events and {@link BlockSetType} flags, while all other wood
     * species (including {@code PALE_OAK} and {@code POPLAR}) share {@code DEFAULT_WOOD} and
     * {@code OAK} sounds.
     */
    static WoodType woodTypeFor(McntDefs.BlockDef bd) {
        return switch (bd.sound()) {
            case McntDefs.BLOCK_SOUND_CHERRY_WOOD -> WoodType.CHERRY;
            case McntDefs.BLOCK_SOUND_BAMBOO_WOOD, McntDefs.BLOCK_SOUND_BAMBOO -> WoodType.BAMBOO;
            case McntDefs.BLOCK_SOUND_NETHER_WOOD -> WoodType.CRIMSON;
            default -> WoodType.OAK;
        };
    }

    /** Returns {@code true} when {@code kind} accepts {@code MEXT}/{@code MBSO} open/close sound overrides. */
    static boolean supportsOpenSounds(int kind) {
        return kind == McntDefs.BLOCK_BASE_DOOR
            || kind == McntDefs.BLOCK_BASE_TRAPDOOR
            || kind == McntDefs.BLOCK_BASE_FENCE_GATE
            || kind == McntDefs.BLOCK_BASE_BUTTON
            || kind == McntDefs.BLOCK_BASE_PRESSURE_PLATE;
    }

    /**
     * Resolves the exact registered {@link SoundEvent} instance for {@code id} from
     * {@link BuiltInRegistries#SOUND_EVENT}, including before {@code freeze()} binds standalone
     * {@link Holder.Reference} values. Keeping the exact registered instance preserves fixed-range
     * settings and ensures {@code SOUND_EVENT.wrapAsHolder} yields a {@link Holder.Reference}
     * (compact registry ID on the network) instead of a direct holder.
     */
    static SoundEvent resolveRegisteredSound(Identifier id) {
        if (id == null) {
            return null;
        }
        Optional<Holder.Reference<SoundEvent>> opt = BuiltInRegistries.SOUND_EVENT.get(id);
        if (opt.isEmpty()) {
            return null;
        }
        Holder.Reference<SoundEvent> ref = opt.get();
        if (ref.isBound()) {
            return ref.value();
        }
        if (BuiltInRegistries.SOUND_EVENT instanceof MarrowRegistryReset reset) {
            for (Map.Entry<?, ?> entry : reset.marrow$byValue().entrySet()) {
                if (entry.getValue() == ref && entry.getKey() instanceof SoundEvent se) {
                    return se;
                }
            }
        }
        return null;
    }

    private static SoundEvent resolveOpenSound(
        String blockId,
        String role,
        String soundId,
        HostCoreRuntime runtime
    ) {
        if (soundId == null || soundId.isEmpty()) {
            return null;
        }
        Identifier id = McntExtDir.isValidBlockOpenSoundId(soundId) ? Identifier.tryParse(soundId) : null;
        if (id == null) {
            if (runtime != null && runtime.diagnostics() != null) {
                runtime.diagnostics().warn("MBSO_SOUND",
                    "Block " + blockId + " has invalid " + role + " sound '" + soundId + "'; keeping default");
            }
            return null;
        }
        SoundEvent resolved = resolveRegisteredSound(id);
        if (resolved == null && runtime != null && runtime.diagnostics() != null) {
            runtime.diagnostics().warn("MBSO_SOUND",
                "Block " + blockId + " references unknown " + role + " sound '" + soundId + "'; keeping default");
        }
        return resolved;
    }

    /**
     * Returns {@code base} with only the open/close (or click on/off) sound pair for {@code kind}
     * replaced, keeping every other {@link BlockSetType} field identical. Returns {@code base}
     * itself when nothing changes.
     */
    static BlockSetType withOpenSounds(BlockSetType base, int kind, SoundEvent open, SoundEvent close) {
        if (open == null && close == null) {
            return base;
        }
        SoundEvent doorClose = base.doorClose();
        SoundEvent doorOpen = base.doorOpen();
        SoundEvent trapdoorClose = base.trapdoorClose();
        SoundEvent trapdoorOpen = base.trapdoorOpen();
        SoundEvent plateOff = base.pressurePlateClickOff();
        SoundEvent plateOn = base.pressurePlateClickOn();
        SoundEvent btnOff = base.buttonClickOff();
        SoundEvent btnOn = base.buttonClickOn();
        switch (kind) {
            case McntDefs.BLOCK_BASE_DOOR -> {
                if (open != null) doorOpen = open;
                if (close != null) doorClose = close;
            }
            case McntDefs.BLOCK_BASE_TRAPDOOR -> {
                if (open != null) trapdoorOpen = open;
                if (close != null) trapdoorClose = close;
            }
            case McntDefs.BLOCK_BASE_BUTTON -> {
                if (open != null) btnOn = open;
                if (close != null) btnOff = close;
            }
            case McntDefs.BLOCK_BASE_PRESSURE_PLATE -> {
                if (open != null) plateOn = open;
                if (close != null) plateOff = close;
            }
            default -> {
                return base;
            }
        }
        if (doorClose == base.doorClose() && doorOpen == base.doorOpen()
            && trapdoorClose == base.trapdoorClose() && trapdoorOpen == base.trapdoorOpen()
            && plateOff == base.pressurePlateClickOff() && plateOn == base.pressurePlateClickOn()
            && btnOff == base.buttonClickOff() && btnOn == base.buttonClickOn()) {
            return base;
        }
        return new BlockSetType(
            base.canOpenByHand(),
            base.canOpenByWindCharge(),
            base.canButtonBeActivatedByArrows(),
            base.pressurePlateSensitivity(),
            base.blockSoundSet(),
            doorClose,
            doorOpen,
            trapdoorClose,
            trapdoorOpen,
            plateOff,
            plateOn,
            btnOff,
            btnOn
        );
    }

    /**
     * Returns {@code base} with only {@code fenceGateOpen}/{@code fenceGateClose} replaced, keeping
     * every other {@link WoodType} field identical. Returns {@code base} itself when nothing changes.
     */
    static WoodType withOpenSounds(WoodType base, SoundEvent open, SoundEvent close) {
        if (open == null && close == null) {
            return base;
        }
        SoundEvent gateClose = close != null ? close : base.fenceGateClose();
        SoundEvent gateOpen = open != null ? open : base.fenceGateOpen();
        if (gateClose == base.fenceGateClose() && gateOpen == base.fenceGateOpen()) {
            return base;
        }
        return new WoodType(
            base.name(),
            base.setType(),
            base.blockSoundSet(),
            base.hangingSignSoundSet(),
            gateClose,
            gateOpen
        );
    }

    /** Picks the {@link BlockSetType} for {@code bd}, applying an optional {@code MBSO} override. */
    static BlockSetType blockSetTypeFor(
        McntDefs.BlockDef bd,
        McntExtDir.BlockOpenSoundsDef openSounds,
        HostCoreRuntime runtime
    ) {
        BlockSetType base = blockSetTypeFor(bd);
        if (openSounds == null) {
            return base;
        }
        SoundEvent open = resolveOpenSound(bd.id(), "open", openSounds.openSound(), runtime);
        SoundEvent close = resolveOpenSound(bd.id(), "close", openSounds.closeSound(), runtime);
        return withOpenSounds(base, bd.base().kind(), open, close);
    }

    /** Picks the {@link WoodType} for a fence gate {@code bd}, applying an optional {@code MBSO} override. */
    static WoodType woodTypeFor(
        McntDefs.BlockDef bd,
        McntExtDir.BlockOpenSoundsDef openSounds,
        HostCoreRuntime runtime
    ) {
        WoodType base = woodTypeFor(bd);
        if (openSounds == null) {
            return base;
        }
        SoundEvent open = resolveOpenSound(bd.id(), "open", openSounds.openSound(), runtime);
        SoundEvent close = resolveOpenSound(bd.id(), "close", openSounds.closeSound(), runtime);
        return withOpenSounds(base, open, close);
    }

    /**
     * Resolves a vanilla or custom {@link WoodType} for a sign {@code "ns:path"} identifier.
     * Custom IDs use {@code "ns/path"} as {@link WoodType#name()} so {@code SignEditScreen}'s
     * {@code Identifier.withDefaultNamespace("textures/gui/signs/" + name + ".png")} stays valid
     * and matches {@code VirtualPackV2}'s aliased GUI texture path.
     */
    static WoodType woodTypeForSign(String woodTypeId) {
        if (woodTypeId == null || woodTypeId.isEmpty()) return WoodType.OAK;
        String key = woodTypeId;
        if (key.startsWith("minecraft:")) {
            return switch (key.substring("minecraft:".length())) {
                case "spruce" -> WoodType.SPRUCE;
                case "birch" -> WoodType.BIRCH;
                case "acacia" -> WoodType.ACACIA;
                case "cherry" -> WoodType.CHERRY;
                case "jungle" -> WoodType.JUNGLE;
                case "dark_oak" -> WoodType.DARK_OAK;
                case "pale_oak" -> WoodType.PALE_OAK;
                case "poplar" -> WoodType.POPLAR;
                case "crimson" -> WoodType.CRIMSON;
                case "warped" -> WoodType.WARPED;
                case "mangrove" -> WoodType.MANGROVE;
                case "bamboo" -> WoodType.BAMBOO;
                default -> WoodType.OAK;
            };
        }
        int colon = key.indexOf(':');
        String safeName = colon > 0 ? (key.substring(0, colon) + "/" + key.substring(colon + 1)) : key;
        return CUSTOM_WOOD_TYPES.computeIfAbsent(safeName, n -> new WoodType(n, BlockSetType.DEFAULT_WOOD));
    }

    private static DyeColor resolveSignColor(int colorId) {
        return (colorId >= 0 && colorId <= 15) ? DyeColor.byId(colorId) : DyeColor.BLACK;
    }

    private static void applyDefaultSignColor(Level level, BlockPos pos, BlockState state, BlockState oldState, DyeColor color) {
        if (color == null || color == DyeColor.BLACK || level.isClientSide() || oldState.is(state.getBlock())) {
            return;
        }
        if (level.getBlockEntity(pos) instanceof SignBlockEntity sbe) {
            sbe.setText(sbe.getText(SignTextSlot.FRONT).withColor(color), SignTextSlot.FRONT);
            sbe.setText(sbe.getText(SignTextSlot.BACK).withColor(color), SignTextSlot.BACK);
        }
    }

    /**
     * Re-applies {@code color} after {@code BlockItem.updateBlockEntityComponents} resets a freshly
     * placed {@link SignBlockEntity} to {@code SignText.EMPTY} (black), preserving any face that
     * {@code stack} explicitly supplies via {@link DataComponents#SIGN_TEXT_FRONT} or
     * {@link DataComponents#SIGN_TEXT_BACK}.
     */
    static void applyDefaultSignColorOnPlacedBy(
        Level level,
        BlockPos pos,
        LivingEntity placer,
        ItemStack stack,
        DyeColor color
    ) {
        if (color == null || color == DyeColor.BLACK || level.isClientSide()) {
            return;
        }
        if (!(level.getBlockEntity(pos) instanceof SignBlockEntity sbe)) {
            return;
        }
        boolean changed = false;
        if (stack == null || !stack.has(DataComponents.SIGN_TEXT_FRONT)) {
            var front = sbe.getText(SignTextSlot.FRONT);
            if (front.getColor() != color) {
                sbe.setText(front.withColor(color), SignTextSlot.FRONT);
                changed = true;
            }
        }
        if (stack == null || !stack.has(DataComponents.SIGN_TEXT_BACK)) {
            var back = sbe.getText(SignTextSlot.BACK);
            if (back.getColor() != color) {
                sbe.setText(back.withColor(color), SignTextSlot.BACK);
                changed = true;
            }
        }
        // ServerPlayer.openTextEdit sends ClientboundBlockUpdatePacket and ClientboundOpenSignEditorPacket
        // immediately, before ChunkHolder flushes sendBlockUpdated's block-entity update. Send the block
        // state and block-entity packet first so AbstractSignEditScreen reads the default color on open.
        if (changed && placer instanceof ServerPlayer sp && sp.connection != null) {
            sp.connection.send(new ClientboundBlockUpdatePacket(level, pos));
            sp.connection.send(sbe.getUpdatePacket());
        }
    }

    /** Instantiates the vanilla-base {@link Block} subclass for {@code bd}. */
    static Block create(
        McntDefs.BlockDef bd,
        BlockBehaviour.Properties props,
        BlockState stairBaseState,
        HostCoreRuntime runtime
    ) {
        int defId = bd.defId();
        int kind = bd.base().kind();
        long blockHash = Mc264RegistrySwap.effectiveHash(bd.idHash(), bd.id());
        boolean entityInsideEvent = bd.extras() != null && bd.extras().hasFlag(McntDefs.MBLX_ENTITY_INSIDE_EVENT);
        McntExtDir.BlockExt2Def ext2 = runtime != null ? runtime.blockExt2(blockHash) : null;
        int lightConfig = MarrowBlock.packLightConfig(bd.extras(), ext2 != null && ext2.lightDampenFull());
        McntExtDir.BlockOpenSoundsDef openSounds = runtime != null ? runtime.blockOpenSounds(blockHash) : null;
        if (openSounds != null && !supportsOpenSounds(kind) && runtime.diagnostics() != null) {
            runtime.diagnostics().warn("MBSO_BASE",
                "Ignoring open/close sound override on block " + bd.id() + " (unsupported base kind " + kind + ")");
        }
        // Door, trapdoor, button, pressure plate, and fence gate constructors overwrite props.sound(...)
        // with their BlockSetType/WoodType sound set. Keep an explicit non-default BlockSound instead,
        // while leaving default (STONE = 0) blocks on their existing BlockSetType/WoodType sound.
        Optional<ResourceKey<BlockSoundSet>> soundOverride = bd.sound() != McntDefs.BLOCK_SOUND_STONE
            ? Optional.of(Mc264Adapter.resolveBlockSound(bd.sound()))
            : null;
        Block block = switch (kind) {
            case McntDefs.BLOCK_BASE_STAIRS -> {
                if (stairBaseState == null) {
                    throw new IllegalStateException("Stairs block '" + bd.id() + "' missing resolved base state");
                }
                yield new MarrowStairBlock(defId, stairBaseState, props, runtime);
            }
            case McntDefs.BLOCK_BASE_SLAB -> switch (bd.stateBits()) {
                case 0 -> new MarrowSlabBlock(defId, props, runtime);
                case McntDefs.STATE_AXIS -> new MarrowAxisSlabBlock(
                    defId, (bd.flags() & McntDefs.BLK_AXIS_FROM_LOOK) != 0, props, runtime);
                case McntDefs.STATE_FACING -> new MarrowFacingSlabBlock(defId, props, runtime);
                default -> throw new IllegalArgumentException(
                    "Slab block '" + bd.id() + "' has unsupported stateBits 0x"
                        + Integer.toHexString(bd.stateBits()));
            };
            case McntDefs.BLOCK_BASE_WALL -> new MarrowWallBlock(defId, props, runtime, bd.base().fenceShape());
            case McntDefs.BLOCK_BASE_FENCE -> new MarrowFenceBlock(defId, props, runtime, bd.base().fenceShape());
            case McntDefs.BLOCK_BASE_FENCE_GATE ->
                new MarrowFenceGateBlock(
                    defId, woodTypeFor(bd, openSounds, runtime), props, runtime, soundOverride);
            case McntDefs.BLOCK_BASE_PANE -> new MarrowPaneBlock(defId, props, runtime, bd.base().fenceShape());
            case McntDefs.BLOCK_BASE_DOOR ->
                new MarrowDoorBlock(
                    defId, blockSetTypeFor(bd, openSounds, runtime), props, runtime, soundOverride);
            case McntDefs.BLOCK_BASE_TRAPDOOR ->
                new MarrowTrapDoorBlock(
                    defId, blockSetTypeFor(bd, openSounds, runtime), props, runtime, soundOverride);
            case McntDefs.BLOCK_BASE_BUTTON -> {
                BlockSetType setType = blockSetTypeFor(bd, openSounds, runtime);
                int ticks = setType.canButtonBeActivatedByArrows() ? 30 : 20;
                yield new MarrowButtonBlock(defId, setType, ticks, props, runtime, soundOverride);
            }
            case McntDefs.BLOCK_BASE_PRESSURE_PLATE ->
                new MarrowPressurePlateBlock(
                    defId, blockSetTypeFor(bd, openSounds, runtime), props, runtime, soundOverride);
            case McntDefs.BLOCK_BASE_PILLAR -> new MarrowPillarBlock(defId, props, runtime);
            case McntDefs.BLOCK_BASE_STANDING_SIGN ->
                new MarrowStandingSignBlock(defId, woodTypeForSign(bd.base().of()), resolveSignColor(bd.base().defaultTextColorId()), props, runtime);
            case McntDefs.BLOCK_BASE_WALL_SIGN -> {
                Block parent = stairBaseState != null ? stairBaseState.getBlock() : null;
                WoodType wt = parent instanceof SignBlock sb ? sb.type() : WoodType.OAK;
                DyeColor col = parent instanceof MarrowStandingSignBlock ms ? ms.defaultTextColor : DyeColor.BLACK;
                MarrowWallSignBlock ws = new MarrowWallSignBlock(defId, wt, col, props, runtime);
                if (parent instanceof MarrowStandingSignBlock ms) ms.setPairedWallBlock(ws);
                yield ws;
            }
            case McntDefs.BLOCK_BASE_CEILING_HANGING_SIGN ->
                new MarrowCeilingHangingSignBlock(defId, woodTypeForSign(bd.base().of()), resolveSignColor(bd.base().defaultTextColorId()), props, runtime);
            case McntDefs.BLOCK_BASE_WALL_HANGING_SIGN -> {
                Block parent = stairBaseState != null ? stairBaseState.getBlock() : null;
                WoodType wt = parent instanceof SignBlock sb ? sb.type() : WoodType.OAK;
                DyeColor col = parent instanceof MarrowCeilingHangingSignBlock mc ? mc.defaultTextColor : DyeColor.BLACK;
                MarrowWallHangingSignBlock ws = new MarrowWallHangingSignBlock(defId, wt, col, props, runtime);
                if (parent instanceof MarrowCeilingHangingSignBlock mc) mc.setPairedWallBlock(ws);
                yield ws;
            }
            case McntDefs.BLOCK_BASE_SKULL -> {
                com.marrow.hostcore.McntExtDir.SkullDef skDef = runtime != null ? runtime.skullDef(blockHash) : null;
                MarrowSkullType st = registerSkullType(bd.id(), skDef);
                net.minecraft.resources.Identifier noteSound =
                    (skDef != null && !skDef.noteBlockSound().isEmpty())
                        ? net.minecraft.resources.Identifier.tryParse(skDef.noteBlockSound())
                        : null;
                yield new MarrowSkullBlock(defId, st, noteSound, props, runtime);
            }
            case McntDefs.BLOCK_BASE_WALL_SKULL -> {
                Block parent = stairBaseState != null ? stairBaseState.getBlock() : null;
                net.minecraft.world.level.block.SkullBlock.Type st =
                    parent instanceof net.minecraft.world.level.block.AbstractSkullBlock asb
                        ? asb.getType()
                        : net.minecraft.world.level.block.SkullBlock.Types.SKELETON;
                net.minecraft.resources.Identifier noteSound =
                    parent instanceof MarrowSkullBlock ms ? ms.noteBlockSound() : null;
                MarrowWallSkullBlock ws = new MarrowWallSkullBlock(defId, st, noteSound, props, runtime);
                if (parent instanceof MarrowSkullBlock ms) ms.setPairedWallBlock(ws);
                yield ws;
            }
            case McntDefs.BLOCK_BASE_FLOWER_POT -> {
                if (stairBaseState == null) {
                    throw new IllegalStateException("FlowerPot block '" + bd.id() + "' missing resolved potted plant block");
                }
                if (stairBaseState.getBlock() instanceof net.minecraft.world.level.block.FlowerPotBlock) {
                    throw new IllegalStateException("FlowerPot block '" + bd.id() + "' cannot reference another flower pot");
                }
                Mc264FlowerPots.captureVanillaOnce();
                yield new MarrowFlowerPotBlock(defId, stairBaseState.getBlock(), props, runtime);
            }
            case McntDefs.BLOCK_BASE_FALLING ->
                new MarrowFallingBlock(defId, bd.base().dustColorRgb(), props, runtime);
            case McntDefs.BLOCK_BASE_CHEST -> {
                if (!McntDefs.blockBaseParamValid(kind, bd.base().param(), 0)) {
                    throw new IllegalArgumentException(
                        "Chest block '" + bd.id() + "' has invalid param " + bd.base().param());
                }
                yield new MarrowChestBlock(
                    defId,
                    net.minecraft.resources.Identifier.parse(bd.id()),
                    bd.base().isDoubleChest(),
                    bd.base().containerSlots(),
                    (bd.flags() & McntDefs.BLK_HAS_COMPARATOR) != 0,
                    props,
                    runtime);
            }
            case McntDefs.BLOCK_BASE_BARREL -> {
                if (!McntDefs.blockBaseParamValid(kind, bd.base().param(), 0)) {
                    throw new IllegalArgumentException(
                        "Barrel block '" + bd.id() + "' has invalid param " + bd.base().param());
                }
                yield new MarrowBarrelBlock(
                    defId,
                    bd.base().containerSlots(),
                    (bd.flags() & McntDefs.BLK_HAS_COMPARATOR) != 0,
                    props,
                    runtime);
            }
            case McntDefs.BLOCK_BASE_SHULKER_BOX -> {
                if (!McntDefs.blockBaseParamValid(kind, bd.base().param(), 0)) {
                    throw new IllegalArgumentException(
                        "Shulker box block '" + bd.id() + "' has invalid param " + bd.base().param());
                }
                yield new MarrowShulkerBoxBlock(
                    defId,
                    net.minecraft.resources.Identifier.parse(bd.id()),
                    bd.base().containerSlots(),
                    (bd.flags() & McntDefs.BLK_HAS_COMPARATOR) != 0,
                    props,
                    runtime);
            }
            case McntDefs.BLOCK_BASE_CROP -> {
                int maxAge = bd.base().cropMaxAge();
                IntegerProperty ageProp = cropAgeProperty(maxAge);
                Identifier seedId = requirePlantItemId(bd.id(), "seed", bd.base().of());
                int supRule = bd.extras() != null ? bd.extras().supportRule() : McntDefs.SUPPORT_NONE;
                TagKey<Block> supTag = resolveSupportTag(bd.extras());
                yield MarrowCropBlock.create(defId, bd.id(), maxAge, ageProp, seedId, supRule, supTag, props, runtime);
            }
            case McntDefs.BLOCK_BASE_BERRY_BUSH -> {
                Identifier fruitId = requirePlantItemId(bd.id(), "fruit", bd.base().of());
                int supRule = bd.extras() != null ? bd.extras().supportRule() : McntDefs.SUPPORT_NONE;
                TagKey<Block> supTag = resolveSupportTag(bd.extras());
                yield new MarrowBerryBushBlock(defId, bd.id(), fruitId, supRule, supTag, props, runtime);
            }
            case McntDefs.BLOCK_BASE_VINE ->
                new MarrowVineBlock(defId, props, runtime);
            case McntDefs.BLOCK_BASE_GROWING_PLANT -> {
                if (!McntDefs.blockBaseParamValid(kind, bd.base().param(), 0)) {
                    throw new IllegalArgumentException(
                        "GrowingPlant block '" + bd.id() + "' has invalid param " + bd.base().param());
                }
                Identifier bodyId = requirePlantPartnerId(bd.id(), "body", bd.base().of());
                boolean up = bd.base().growsUp();
                boolean inWater = bd.base().isInWater();
                TagKey<Block> anchorTag = resolveGrowingPlantSupportTag(bd.extras(), up);
                yield inWater
                    ? new MarrowWaterGrowingPlantHeadBlock(defId, bd.id(), bodyId, up, anchorTag, props, runtime)
                    : new MarrowGrowingPlantHeadBlock(defId, bd.id(), bodyId, up, false, anchorTag, props, runtime);
            }
            case McntDefs.BLOCK_BASE_GROWING_PLANT_BODY -> {
                if (!McntDefs.blockBaseParamValid(kind, bd.base().param(), 0)) {
                    throw new IllegalArgumentException(
                        "GrowingPlantBody block '" + bd.id() + "' has invalid param " + bd.base().param());
                }
                Identifier headId = requirePlantPartnerId(bd.id(), "head", bd.base().of());
                boolean up = bd.base().growsUp();
                boolean inWater = bd.base().isInWater();
                TagKey<Block> anchorTag = resolveGrowingPlantSupportTag(bd.extras(), up);
                yield inWater
                    ? new MarrowWaterGrowingPlantBodyBlock(defId, bd.id(), headId, up, anchorTag, props, runtime)
                    : new MarrowGrowingPlantBodyBlock(defId, bd.id(), headId, up, false, anchorTag, props, runtime);
            }
            case McntDefs.BLOCK_BASE_DOUBLE_PLANT -> {
                int supRule = bd.extras() != null ? bd.extras().supportRule() : McntDefs.SUPPORT_NONE;
                TagKey<Block> supTag = resolveSupportTag(bd.extras());
                yield new MarrowDoublePlantBlock(defId, supRule, supTag, props, runtime);
            }
            case McntDefs.BLOCK_BASE_LEAVES ->
                new MarrowLeavesBlock(defId, props, runtime);
            case McntDefs.BLOCK_BASE_TORCH -> {
                if (!McntDefs.blockBaseParamValid(kind, bd.base().param(), 0)) {
                    throw new IllegalArgumentException(
                        "Torch block '" + bd.id() + "' has invalid param " + bd.base().param());
                }
                Identifier particleId = parseOptionalTorchParticleId(bd.id(), bd.base().of());
                TorchParticleRef pref = new TorchParticleRef(particleId);
                yield bd.base().isWaterloggableTorch()
                    ? new MarrowWaterloggedTorchBlock(defId, bd.id(), pref, props, runtime)
                    : new MarrowTorchBlock(defId, bd.id(), pref, props, runtime);
            }
            case McntDefs.BLOCK_BASE_WALL_TORCH -> {
                if (!McntDefs.blockBaseParamValid(kind, bd.base().param(), 0)) {
                    throw new IllegalArgumentException(
                        "WallTorch block '" + bd.id() + "' has invalid param " + bd.base().param());
                }
                Block parent = stairBaseState != null ? stairBaseState.getBlock() : null;
                if (!(parent instanceof TorchBlock) || parent instanceof WallTorchBlock) {
                    throw new IllegalStateException(
                        "WallTorch block '" + bd.id() + "' must reference a standing TorchBlock, got '" + bd.base().of() + "'");
                }
                boolean wl = bd.base().isWaterloggableTorch();
                if (parent instanceof MarrowTorchBlock mt && (mt instanceof SimpleWaterloggedBlock) != wl) {
                    throw new IllegalStateException(
                        "WallTorch block '" + bd.id() + "' waterloggable=" + wl
                            + " does not match standing torch '" + bd.base().of() + "'");
                }
                // Match vanilla Blocks.wallVariant(parent, true) unless explicitly overridden via MBLX.
                if (bd.extras() == null || !bd.extras().hasFlag(McntDefs.MBLX_NO_LOOT_TABLE)) {
                    props.overrideLootTable(parent.getLootTable());
                }
                if (bd.extras() == null || bd.extras().descKey().isEmpty()) {
                    props.overrideDescription(parent.getDescriptionId());
                }
                TorchParticleRef pref = parent instanceof MarrowTorchBlock mt
                    ? mt.particleRef
                    : new TorchParticleRef(vanillaTorchParticleId(parent));
                MarrowWallTorchBlock wt = wl
                    ? new MarrowWaterloggedWallTorchBlock(defId, bd.id(), pref, props, runtime)
                    : new MarrowWallTorchBlock(defId, bd.id(), pref, props, runtime);
                if (parent instanceof MarrowTorchBlock mt) {
                    mt.setPairedWallBlock(wt);
                }
                yield wt;
            }
            case McntDefs.BLOCK_BASE_RAIL -> switch (bd.base().param()) {
                case McntDefs.RAIL_KIND_PLAIN -> new MarrowRailBlock(defId, props, runtime);
                case McntDefs.RAIL_KIND_POWERED -> new MarrowPoweredRailBlock(defId, false, props, runtime);
                case McntDefs.RAIL_KIND_ACTIVATOR -> new MarrowPoweredRailBlock(defId, true, props, runtime);
                case McntDefs.RAIL_KIND_DETECTOR -> new MarrowDetectorRailBlock(defId, props, runtime);
                default -> throw new IllegalArgumentException(
                    "Rail block '" + bd.id() + "' has invalid param " + bd.base().param());
            };
            default -> throw new IllegalArgumentException("Unsupported MBLB block base kind " + kind + " for '" + bd.id() + "'");
        };
        ((EntityInsideTarget) block).configureEntityInside(blockHash, entityInsideEvent);
        ((LightConfigTarget) block).configureLight(lightConfig);
        return block;
    }

    static boolean fireInteract(
        HostCoreRuntime runtime,
        Block self,
        BlockState state,
        Level level,
        BlockPos pos,
        Player player,
        BlockHitResult hit,
        int hand,
        ItemStack stack
    ) {
        if (runtime == null) {
            return false;
        }
        int flags = (player != null && player.isCreative()) ? WorldEventGate.EV_FLAG_CREATIVE : 0;
        HostCoreRuntime.EventHitSnapshot prevHit = level.isClientSide() ? null : Mc264BlockOps.stageHit(runtime, pos, hit);
        int rc;
        try {
            rc = runtime.onBlockEvent(
                level.isClientSide(),
                false,
                HostAbi.EV_BLOCK_INTERACT,
                player != null ? player.getId() : 0L,
                Mc264Adapter.dimensionId(level),
                pos.getX(), pos.getY(), pos.getZ(),
                hit.getDirection().get3DDataValue(),
                state != null ? state : self,
                hand,
                player != null && player.isShiftKeyDown(),
                stack,
                flags
            );
        } finally {
            if (!level.isClientSide()) {
                runtime.popEventHit(prevHit);
            }
        }
        if ((rc & MarrowBlock.INTERACT_CANCEL_MASK) != 0) {
            if (!level.isClientSide()) {
                Mc264Adapter.noteBlockInteractCancelled();
                if (player != null) {
                    long gt = level.getGameTime();
                    if (stack != null && !stack.isEmpty()) {
                        runtime.recordHandledItemUseOn(player.getId(), hand, gt);
                    }
                    if (hand == 0) {
                        runtime.recordSuppressedOffhandUse(player.getId(), gt);
                    }
                }
            }
            return true;
        }
        return level.isClientSide() && Mc264CraftBlockOps.isConsumeUseClientBlock(self);
    }

    static boolean firePlaced(
        HostCoreRuntime runtime,
        Block self,
        BlockState state,
        Level level,
        BlockPos pos,
        LivingEntity placer,
        ItemStack stack
    ) {
        int face = MarrowBlock.resolvePlacedFace(state);
        if (runtime == null) {
            return false;
        }
        boolean clientSide = level.isClientSide();
        if (!clientSide) {
            Mc264Adapter.freezeBlockItemPlaceCapture(level, pos);
        }
        int flags = (placer instanceof Player p && p.isCreative()) ? WorldEventGate.EV_FLAG_CREATIVE : 0;
        long actorId = placer != null ? placer.getId() : 0L;
        int rc = runtime.onBlockEvent(
            clientSide,
            false,
            HostAbi.EV_BLOCK_PLACE,
            actorId,
            Mc264Adapter.dimensionId(level),
            pos.getX(), pos.getY(), pos.getZ(),
            face,
            state != null ? state : self,
            0,
            placer != null && placer.isShiftKeyDown(),
            (!clientSide && runtime.isInHostCall() && stack != null && !stack.isEmpty()) ? stack.copy() : stack,
            flags
        );
        return !clientSide
            && HostCoreRuntime.isEventCancelled(rc)
            && Mc264Adapter.markBlockItemPlaceCancelled(level, pos, actorId);
    }

    static void firePlayerBreak(
        HostCoreRuntime runtime,
        Block self,
        BlockState state,
        Level level,
        BlockPos pos,
        Player player
    ) {
        if (runtime == null) {
            return;
        }
        int flags = (player != null && player.isCreative()) ? WorldEventGate.EV_FLAG_CREATIVE : 0;
        if (player != null && state != null && player.hasCorrectToolForDrops(state)) {
            flags |= WorldEventGate.EV_FLAG_CAN_HARVEST;
        }
        runtime.onBlockEvent(
            level.isClientSide(),
            false,
            HostAbi.EV_BLOCK_BREAK,
            player != null ? player.getId() : 0L,
            Mc264Adapter.dimensionId(level),
            pos.getX(), pos.getY(), pos.getZ(),
            0,
            state != null ? state : self,
            0,
            player != null && player.isShiftKeyDown(),
            player != null ? player.getMainHandItem() : ItemStack.EMPTY,
            flags
        );
    }

    static boolean suppressPlayerDestroy(
        HostCoreRuntime runtime,
        Block self,
        ServerLevel level,
        ServerPlayer player,
        BlockPos pos
    ) {
        if (runtime != null && pos != null
            && runtime.shouldSuppressPlayerDestroyDrops(
                level, WorldEventGate.packBlockPos(pos.getX(), pos.getY(), pos.getZ()))) {
            if (player != null) {
                player.awardStat(Stats.BLOCK_MINED.get(self));
                player.causeFoodExhaustion(0.005f);
            }
            return true;
        }
        return false;
    }

    static void fireRemoved(HostCoreRuntime runtime, Block self, ServerLevel level, BlockPos pos) {
        if (level != null && pos != null) {
            Mc264CollisionPolicy.clearPos(level, Mc264Adapter.dimensionId(level), pos);
        }
        if (runtime == null) {
            return;
        }
        // LevelChunk.setBlockState invokes affectNeighborsAfterRemoval before markUnsaved.
        Mc264Adapter.markServerSectionDirty(level, pos);
        if (!runtime.isInBlockPlaceRollback() && !runtime.isInBlockRelocating()) {
            runtime.onBlockEvent(
                false, true, HostAbi.EV_BLOCK_BREAK, 0L,
                Mc264Adapter.dimensionId(level), pos.getX(), pos.getY(), pos.getZ(),
                0, self, 0, false, ItemStack.EMPTY
            );
        }
    }

    static void fireRemoved(
        HostCoreRuntime runtime, Block self, ServerLevel level, BlockPos pos, BlockState state
    ) {
        fireRemoved(runtime, self, level, pos);
        if (runtime != null && !runtime.isInBlockPlaceRollback() && !runtime.isInBlockRelocating()) {
            Mc264Adapter.onPassiveBlockBreakCommitted(
                level, pos, state != null ? state : (self != null ? self.defaultBlockState() : null)
            );
        }
    }

    static void fireNeighbor(HostCoreRuntime runtime, Block self, Level level, BlockPos pos) {
        if (runtime == null || level.isClientSide()) {
            return;
        }
        runtime.onBlockEvent(
            false, false, HostAbi.EV_NEIGHBOR_CHANGED, 0L,
            Mc264Adapter.dimensionId(level), pos.getX(), pos.getY(), pos.getZ(),
            0, self, 0, false, ItemStack.EMPTY
        );
    }

    private static VoxelShape applyCollisionPolicy(
        Block self, BlockGetter level, BlockPos pos, CollisionContext ctx, VoxelShape base
    ) {
        if (!Mc264CollisionPolicy.hasAnyBlockPolicies()) {
            return base;
        }
        Mc264CollisionPolicy.Verdict v = Mc264CollisionPolicy.evaluate(
            level, pos, Mc264CollisionPolicy.blockHashOf(self), ctx);
        if (v == Mc264CollisionPolicy.Verdict.PASS) return Shapes.empty();
        if (v == Mc264CollisionPolicy.Verdict.SOLID_INSET) return Mc264CollisionPolicy.insetShape();
        if (v == Mc264CollisionPolicy.Verdict.SOLID) return base.isEmpty() ? Shapes.block() : base;
        return base;
    }

    private static void clearContainerBaseState(HostCoreRuntime runtime, Block self, ServerLevel level, BlockPos pos) {
        if (level == null || pos == null) {
            return;
        }
        if (runtime != null) {
            int dim = Mc264Adapter.dimensionId(level);
            if (runtime.setEmittedComparator(dim, pos.getX(), pos.getY(), pos.getZ(), 0) != 0) {
                level.updateNeighbourForOutputSignal(pos, self);
            }
        }
        Mc264Adapter.onMarrowBlockRemoved(level, pos);
    }

    static final class MarrowChestBlock extends net.minecraft.world.level.block.ChestBlock
            implements MarrowChestRef, net.minecraft.world.WorldlyContainerHolder, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final net.minecraft.resources.Identifier textureId;
        private final boolean allowDouble;
        private final int slots;
        private final HostCoreRuntime runtime;
        private volatile boolean dynamicAnalogOutput;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;

        MarrowChestBlock(
            int defId,
            net.minecraft.resources.Identifier textureId,
            boolean allowDouble,
            boolean hasComparator,
            BlockBehaviour.Properties props,
            HostCoreRuntime runtime
        ) {
            this(defId, textureId, allowDouble, McntDefs.BLOCK_BASE_CONTAINER_DEFAULT_SLOTS,
                hasComparator, props, runtime);
        }

        MarrowChestBlock(
            int defId,
            net.minecraft.resources.Identifier textureId,
            boolean allowDouble,
            int slots,
            boolean hasComparator,
            BlockBehaviour.Properties props,
            HostCoreRuntime runtime
        ) {
            super(
                slots == McntDefs.BLOCK_BASE_CONTAINER_DEFAULT_SLOTS
                    ? () -> net.minecraft.world.level.block.entity.BlockEntityTypes.CHEST
                    : Mc264LargeContainers::chestType,
                net.minecraft.sounds.SoundEvents.CHEST_OPEN,
                net.minecraft.sounds.SoundEvents.CHEST_CLOSE,
                props
            );
            if (!McntDefs.isValidContainerSlots(slots)) {
                throw new IllegalArgumentException("Invalid chest slot count: " + slots);
            }
            this.defId = defId;
            this.textureId = textureId;
            this.allowDouble = allowDouble;
            this.slots = slots;
            this.dynamicAnalogOutput = hasComparator;
            this.runtime = runtime;
        }

        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override public net.minecraft.resources.Identifier chestTextureId() { return textureId; }
        @Override public boolean allowsDouble() { return allowDouble; }
        @Override public int containerSlots() { return slots; }

        @Override public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
            return slots == McntDefs.BLOCK_BASE_CONTAINER_DEFAULT_SLOTS
                ? new net.minecraft.world.level.block.entity.ChestBlockEntity(pos, state)
                : new Mc264LargeContainers.MarrowChestBlockEntity(pos, state);
        }

        @Override protected net.minecraft.world.MenuProvider getMenuProvider(BlockState state, Level level, BlockPos pos) {
            if (slots == McntDefs.BLOCK_BASE_CONTAINER_DEFAULT_SLOTS) {
                return super.getMenuProvider(state, level, pos);
            }
            return combine(state, level, pos, false)
                .apply(Mc264LargeContainers.chestMenuProviderCombiner())
                .orElse(null);
        }
        @Override public boolean hasDynamicAnalogOutput() { return dynamicAnalogOutput; }
        @Override public void markDynamicAnalogOutput() { this.dynamicAnalogOutput = true; }

        @Override public boolean chestCanConnectTo(BlockState state) {
            return allowDouble && state != null && state.is(this);
        }

        @Override public BlockState getStateForPlacement(net.minecraft.world.item.context.BlockPlaceContext ctx) {
            BlockState placed = super.getStateForPlacement(ctx);
            if (!allowDouble && placed != null) {
                return placed.setValue(TYPE, net.minecraft.world.level.block.state.properties.ChestType.SINGLE);
            }
            return placed;
        }

        @Override protected BlockState updateShape(
            BlockState state,
            net.minecraft.world.level.LevelReader level,
            net.minecraft.world.level.ScheduledTickAccess ticks,
            BlockPos pos,
            net.minecraft.core.Direction dir,
            BlockPos neighborPos,
            BlockState neighborState,
            net.minecraft.util.RandomSource random
        ) {
            BlockState next = super.updateShape(state, level, ticks, pos, dir, neighborPos, neighborState, random);
            if (!allowDouble && next.hasProperty(TYPE)
                && next.getValue(TYPE) != net.minecraft.world.level.block.state.properties.ChestType.SINGLE) {
                return next.setValue(TYPE, net.minecraft.world.level.block.state.properties.ChestType.SINGLE);
            }
            return next;
        }

        @Override public net.minecraft.world.level.block.DoubleBlockCombiner.NeighborCombineResult<
            ? extends net.minecraft.world.level.block.entity.ChestBlockEntity> combine(
            BlockState state, Level level, BlockPos pos, boolean ignoreBlocked
        ) {
            BlockState eff = (!allowDouble && state.hasProperty(TYPE))
                ? state.setValue(TYPE, net.minecraft.world.level.block.state.properties.ChestType.SINGLE)
                : state;
            return super.combine(eff, level, pos, ignoreBlocked);
        }

        @Override public net.minecraft.world.WorldlyContainer getContainer(
            BlockState state, net.minecraft.world.level.LevelAccessor level, BlockPos pos
        ) {
            if (!(level instanceof ServerLevel sl) || pos == null) {
                return null;
            }
            if (runtime != null) {
                net.minecraft.world.WorldlyContainer pub = Mc264Adapter.getPublishedContainer(sl, pos);
                if (pub != null) return pub;
                net.minecraft.world.WorldlyContainer port = MarrowPortWorldlyContainer.forBlock(runtime, sl, pos);
                if (port != null) return port;
            }
            return Mc264PublishedContainers.wrapAsWorldly(
                net.minecraft.world.level.block.ChestBlock.getContainer(this, state, sl, pos, true));
        }

        @Override protected int getAnalogOutputSignal(
            BlockState state, Level level, BlockPos pos, net.minecraft.core.Direction direction
        ) {
            if (dynamicAnalogOutput) {
                if (runtime == null || level == null || level.isClientSide() || pos == null) return 0;
                return Math.clamp(
                    runtime.getEmittedComparator(Mc264Adapter.dimensionId(level), pos.getX(), pos.getY(), pos.getZ()),
                    0, 15);
            }
            return super.getAnalogOutputSignal(state, level, pos, direction);
        }

        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY)
                ? InteractionResult.SUCCESS_SERVER
                : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m);
            clearContainerBaseState(runtime, this, l, p);
            fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowBarrelBlock extends net.minecraft.world.level.block.BarrelBlock
            implements MarrowBarrelRef, net.minecraft.world.WorldlyContainerHolder, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final int slots;
        private final HostCoreRuntime runtime;
        private volatile boolean dynamicAnalogOutput;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;

        MarrowBarrelBlock(
            int defId,
            int slots,
            boolean hasComparator,
            BlockBehaviour.Properties props,
            HostCoreRuntime runtime
        ) {
            super(props);
            if (!McntDefs.isValidContainerSlots(slots)) {
                throw new IllegalArgumentException("Invalid barrel slot count: " + slots);
            }
            this.defId = defId;
            this.slots = slots;
            this.dynamicAnalogOutput = hasComparator;
            this.runtime = runtime;
        }

        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override public int containerSlots() { return slots; }
        @Override public boolean hasDynamicAnalogOutput() { return dynamicAnalogOutput; }
        @Override public void markDynamicAnalogOutput() { this.dynamicAnalogOutput = true; }

        @Override public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
            return slots == McntDefs.BLOCK_BASE_CONTAINER_DEFAULT_SLOTS
                ? new net.minecraft.world.level.block.entity.BarrelBlockEntity(pos, state)
                : new Mc264LargeContainers.MarrowBarrelBlockEntity(pos, state);
        }

        @Override protected void tick(
            BlockState state, ServerLevel level, BlockPos pos, net.minecraft.util.RandomSource random
        ) {
            if (level.getBlockEntity(pos) instanceof Mc264LargeContainers.MarrowBarrelBlockEntity bbe) {
                bbe.recheckOpen();
                return;
            }
            super.tick(state, level, pos, random);
        }

        @Override public net.minecraft.world.WorldlyContainer getContainer(
            BlockState state, net.minecraft.world.level.LevelAccessor level, BlockPos pos
        ) {
            if (!(level instanceof ServerLevel sl) || pos == null) {
                return null;
            }
            if (runtime != null) {
                net.minecraft.world.WorldlyContainer pub = Mc264Adapter.getPublishedContainer(sl, pos);
                if (pub != null) return pub;
                net.minecraft.world.WorldlyContainer port = MarrowPortWorldlyContainer.forBlock(runtime, sl, pos);
                if (port != null) return port;
            }
            BlockEntity be = sl.getBlockEntity(pos);
            return be instanceof net.minecraft.world.Container c
                ? Mc264PublishedContainers.wrapAsWorldly(c)
                : null;
        }

        @Override protected int getAnalogOutputSignal(
            BlockState state, Level level, BlockPos pos, net.minecraft.core.Direction direction
        ) {
            if (dynamicAnalogOutput) {
                if (runtime == null || level == null || level.isClientSide() || pos == null) return 0;
                return Math.clamp(
                    runtime.getEmittedComparator(Mc264Adapter.dimensionId(level), pos.getX(), pos.getY(), pos.getZ()),
                    0, 15);
            }
            return super.getAnalogOutputSignal(state, level, pos, direction);
        }

        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            if (fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            if (slots == McntDefs.BLOCK_BASE_CONTAINER_DEFAULT_SLOTS) {
                return super.useWithoutItem(s, l, p, pl, h);
            }
            if (l instanceof ServerLevel sl
                && sl.getBlockEntity(p) instanceof Mc264LargeContainers.MarrowBarrelBlockEntity bbe) {
                pl.openMenu(bbe);
                pl.awardStat(net.minecraft.stats.Stats.OPEN_BARREL);
                net.minecraft.world.entity.monster.piglin.PiglinAi.angerNearbyPiglins(sl, pl, true);
            }
            return InteractionResult.SUCCESS;
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m);
            clearContainerBaseState(runtime, this, l, p);
            fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowShulkerBoxBlock extends net.minecraft.world.level.block.ShulkerBoxBlock
            implements MarrowShulkerBoxRef, net.minecraft.world.WorldlyContainerHolder, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final net.minecraft.resources.Identifier textureId;
        private final int containerSlots;
        private final HostCoreRuntime runtime;
        private volatile boolean dynamicAnalogOutput;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;

        MarrowShulkerBoxBlock(
            int defId,
            net.minecraft.resources.Identifier textureId,
            boolean hasComparator,
            BlockBehaviour.Properties props,
            HostCoreRuntime runtime
        ) {
            this(defId, textureId, McntDefs.BLOCK_BASE_CONTAINER_DEFAULT_SLOTS, hasComparator, props, runtime);
        }

        MarrowShulkerBoxBlock(
            int defId,
            net.minecraft.resources.Identifier textureId,
            int containerSlots,
            boolean hasComparator,
            BlockBehaviour.Properties props,
            HostCoreRuntime runtime
        ) {
            super(null, props);
            if (!McntDefs.isValidShulkerBoxSlots(containerSlots)) {
                throw new IllegalArgumentException("Invalid shulker box slot count: " + containerSlots);
            }
            this.defId = defId;
            this.textureId = textureId;
            this.containerSlots = containerSlots;
            this.dynamicAnalogOutput = hasComparator;
            this.runtime = runtime;
        }

        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override public net.minecraft.resources.Identifier shulkerTextureId() { return textureId; }
        @Override public int containerSlots() { return containerSlots; }

        @Override public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
            if (containerSlots == McntDefs.BLOCK_BASE_CONTAINER_DEFAULT_SLOTS) {
                return super.newBlockEntity(pos, state);
            }
            return new Mc264LargeContainers.MarrowShulkerBoxBlockEntity(pos, state);
        }

        @Override public <T extends BlockEntity> net.minecraft.world.level.block.entity.BlockEntityTicker<T> getTicker(
            Level level, BlockState state, net.minecraft.world.level.block.entity.BlockEntityType<T> type
        ) {
            if (containerSlots == McntDefs.BLOCK_BASE_CONTAINER_DEFAULT_SLOTS) {
                return super.getTicker(level, state, type);
            }
            var expected = Mc264LargeContainers.shulkerBoxTypeOrNull();
            if (expected == null) {
                return null;
            }
            return createTickerHelper(
                type, expected, net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity::tick);
        }
        @Override public boolean hasDynamicAnalogOutput() { return dynamicAnalogOutput; }
        @Override public void markDynamicAnalogOutput() { this.dynamicAnalogOutput = true; }

        @Override public net.minecraft.world.WorldlyContainer getContainer(
            BlockState state, net.minecraft.world.level.LevelAccessor level, BlockPos pos
        ) {
            if (!(level instanceof ServerLevel sl) || pos == null) {
                return null;
            }
            if (runtime != null) {
                net.minecraft.world.WorldlyContainer pub = Mc264Adapter.getPublishedContainer(sl, pos);
                if (pub != null) return pub;
                net.minecraft.world.WorldlyContainer port = MarrowPortWorldlyContainer.forBlock(runtime, sl, pos);
                if (port != null) return port;
            }
            return sl.getBlockEntity(pos) instanceof net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity sbe
                ? sbe : null;
        }

        @Override protected int getAnalogOutputSignal(
            BlockState state, Level level, BlockPos pos, net.minecraft.core.Direction direction
        ) {
            if (dynamicAnalogOutput) {
                if (runtime == null || level == null || level.isClientSide() || pos == null) return 0;
                return Math.clamp(
                    runtime.getEmittedComparator(Mc264Adapter.dimensionId(level), pos.getX(), pos.getY(), pos.getZ()),
                    0, 15);
            }
            return super.getAnalogOutputSignal(state, level, pos, direction);
        }

        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY)
                ? InteractionResult.SUCCESS_SERVER
                : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m);
            clearContainerBaseState(runtime, this, l, p);
            fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowFallingBlock extends ColoredFallingBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final boolean hasExplicitDustColor;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        MarrowFallingBlock(int defId, int dustColorRgb, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(new ColorRGBA(dustColorRgb >= 0 ? (0xFF00_0000 | (dustColorRgb & McntDefs.BLOCK_BASE_DUST_COLOR_MAX)) : 0), props);
            this.defId = defId;
            this.hasExplicitDustColor = dustColorRgb >= 0;
            this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override public int getDustColor(BlockState s, BlockGetter l, BlockPos p) {
            return hasExplicitDustColor ? super.getDustColor(s, l, p) : s.getMapColor(l, p).col;
        }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowFlowerPotBlock extends net.minecraft.world.level.block.FlowerPotBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        MarrowFlowerPotBlock(int defId, Block potted, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(potted, props); this.defId = defId; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowStairBlock extends StairBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        MarrowStairBlock(int defId, BlockState baseState, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(baseState, props); this.defId = defId; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static class MarrowSlabBlock extends SlabBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        MarrowSlabBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(props); this.defId = defId; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowAxisSlabBlock extends MarrowSlabBlock {
        private final boolean axisFromLook;
        MarrowAxisSlabBlock(int defId, boolean axisFromLook, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(defId, props, runtime);
            this.axisFromLook = axisFromLook;
            registerDefaultState(this.defaultBlockState().setValue(BlockStateProperties.AXIS, Direction.Axis.Y));
        }
        @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
            super.createBlockStateDefinition(builder);
            builder.add(BlockStateProperties.AXIS);
        }
        @Override public BlockState getStateForPlacement(BlockPlaceContext ctx) {
            BlockState existing = ctx.getLevel().getBlockState(ctx.getClickedPos());
            if (existing.is(this)) {
                return existing.setValue(TYPE, net.minecraft.world.level.block.state.properties.SlabType.DOUBLE)
                    .setValue(WATERLOGGED, Boolean.FALSE);
            }
            BlockState placed = super.getStateForPlacement(ctx);
            if (placed == null) return null;
            Direction along = axisFromLook ? ctx.getNearestLookingDirection() : ctx.getClickedFace();
            return placed.setValue(BlockStateProperties.AXIS, along.getAxis());
        }
        @Override protected BlockState rotate(BlockState s, net.minecraft.world.level.block.Rotation rotation) {
            return RotatedPillarBlock.rotatePillar(s, rotation);
        }
    }

    static final class MarrowFacingSlabBlock extends MarrowSlabBlock {
        MarrowFacingSlabBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(defId, props, runtime);
            registerDefaultState(this.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH));
        }
        @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
            super.createBlockStateDefinition(builder);
            builder.add(BlockStateProperties.HORIZONTAL_FACING);
        }
        @Override public BlockState getStateForPlacement(BlockPlaceContext ctx) {
            BlockState existing = ctx.getLevel().getBlockState(ctx.getClickedPos());
            if (existing.is(this)) {
                return existing.setValue(TYPE, net.minecraft.world.level.block.state.properties.SlabType.DOUBLE)
                    .setValue(WATERLOGGED, Boolean.FALSE);
            }
            BlockState placed = super.getStateForPlacement(ctx);
            if (placed == null) return null;
            return placed.setValue(BlockStateProperties.HORIZONTAL_FACING, ctx.getHorizontalDirection().getOpposite());
        }
        @Override protected BlockState rotate(BlockState s, net.minecraft.world.level.block.Rotation rotation) {
            return s.setValue(BlockStateProperties.HORIZONTAL_FACING,
                rotation.rotate(s.getValue(BlockStateProperties.HORIZONTAL_FACING)));
        }
        @Override protected BlockState mirror(BlockState s, net.minecraft.world.level.block.Mirror mirror) {
            return s.setValue(BlockStateProperties.HORIZONTAL_FACING,
                mirror.mirror(s.getValue(BlockStateProperties.HORIZONTAL_FACING)));
        }
    }

    static final class MarrowWallBlock extends WallBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        private final java.util.function.Function<BlockState, VoxelShape> customShapes;
        private final java.util.function.Function<BlockState, VoxelShape> customCollisionShapes;
        MarrowWallBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            this(defId, props, runtime, null);
        }
        MarrowWallBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime, McntDefs.FenceShape fs) {
            super(props); this.defId = defId; this.runtime = runtime;
            if (fs != null && !fs.isDefault()) {
                double pw = fs.postWidth() > 0 ? fs.postWidth() : 8.0;
                double ph = fs.postHeight() > 0 ? fs.postHeight() : 16.0;
                double rw = fs.railWidth() > 0 ? fs.railWidth() : 6.0;
                double rh = fs.railHeight() > 0 ? fs.railHeight() : 14.0;
                double ch = fs.collisionHeight() > 0 ? fs.collisionHeight() : 24.0;
                this.customShapes = buildWallShapes(pw, ph, rw, rh);
                this.customCollisionShapes = buildWallShapes(pw, ch, rw, ch);
            } else {
                this.customShapes = null;
                this.customCollisionShapes = null;
            }
        }
        private java.util.function.Function<BlockState, VoxelShape> buildWallShapes(
            double postW, double topH, double railW, double lowH
        ) {
            VoxelShape post = Block.column(postW, 0.0, topH);
            double zMax = 8.0 + railW * 0.5;
            java.util.Map<Direction, VoxelShape> low = Shapes.rotateHorizontal(Block.boxZ(railW, 0.0, lowH, 0.0, zMax));
            java.util.Map<Direction, VoxelShape> tall = Shapes.rotateHorizontal(Block.boxZ(railW, 0.0, topH, 0.0, zMax));
            return this.getShapeForEachState(st -> {
                VoxelShape acc = st.getValue(WallBlock.UP) ? post : Shapes.empty();
                for (var e : WallBlock.PROPERTY_BY_DIRECTION.entrySet()) {
                    acc = switch (st.getValue(e.getValue())) {
                        case NONE -> acc;
                        case LOW -> Shapes.or(acc, low.get(e.getKey()));
                        case TALL -> Shapes.or(acc, tall.get(e.getKey()));
                    };
                }
                return acc;
            }, WallBlock.WATERLOGGED);
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return customShapes != null ? customShapes.apply(s) : super.getShape(s, l, p, ctx);
        }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            VoxelShape base = customCollisionShapes != null ? customCollisionShapes.apply(s) : super.getCollisionShape(s, l, p, ctx);
            return applyCollisionPolicy(this, l, p, ctx, base);
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowFenceBlock extends FenceBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        private final java.util.function.Function<BlockState, VoxelShape> customShapes;
        private final java.util.function.Function<BlockState, VoxelShape> customCollisionShapes;
        private final java.util.function.Function<BlockState, VoxelShape> customOcclusionShapes;
        MarrowFenceBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            this(defId, props, runtime, null);
        }
        MarrowFenceBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime, McntDefs.FenceShape fs) {
            super(props); this.defId = defId; this.runtime = runtime;
            if (fs != null && !fs.isDefault()) {
                float pw = fs.postWidth() > 0 ? fs.postWidth() : 4.0f;
                float ph = fs.postHeight() > 0 ? fs.postHeight() : 16.0f;
                float rw = fs.railWidth() > 0 ? fs.railWidth() : 4.0f;
                float rh = fs.railHeight() > 0 ? fs.railHeight() : 16.0f;
                float ch = fs.collisionHeight() > 0 ? fs.collisionHeight() : 24.0f;
                float occRw = fs.railWidth() > 0 ? fs.railWidth() : 2.0f;
                float occTop = fs.railHeight() > 0 ? fs.railHeight() : 15.0f;
                float occBot = Math.min(6.0f, occTop);
                this.customShapes = this.makeShapes(pw, ph, rw, 0.0f, rh);
                this.customCollisionShapes = this.makeShapes(pw, ch, rw, 0.0f, ch);
                this.customOcclusionShapes = this.makeShapes(pw, ph, occRw, occBot, occTop);
            } else {
                this.customShapes = null;
                this.customCollisionShapes = null;
                this.customOcclusionShapes = null;
            }
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return customShapes != null ? customShapes.apply(s) : super.getShape(s, l, p, ctx);
        }
        @Override protected VoxelShape getOcclusionShape(BlockState s) {
            return customOcclusionShapes != null ? customOcclusionShapes.apply(s) : super.getOcclusionShape(s);
        }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            VoxelShape base = customCollisionShapes != null ? customCollisionShapes.apply(s) : super.getCollisionShape(s, l, p, ctx);
            return applyCollisionPolicy(this, l, p, ctx, base);
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowFenceGateBlock extends FenceGateBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        private final Optional<ResourceKey<BlockSoundSet>> soundOverride;
        MarrowFenceGateBlock(int defId, WoodType woodType, BlockBehaviour.Properties props, HostCoreRuntime runtime,
                Optional<ResourceKey<BlockSoundSet>> soundOverride) {
            super(woodType, props); this.defId = defId; this.runtime = runtime; this.soundOverride = soundOverride;
        }
        @Override protected Optional<ResourceKey<BlockSoundSet>> getSounds(BlockState s) {
            return soundOverride != null ? soundOverride : super.getSounds(s);
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowPaneBlock extends IronBarsBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        private final java.util.function.Function<BlockState, VoxelShape> customShapes;
        private final java.util.function.Function<BlockState, VoxelShape> customCollisionShapes;
        MarrowPaneBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            this(defId, props, runtime, null);
        }
        MarrowPaneBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime, McntDefs.FenceShape fs) {
            super(props); this.defId = defId; this.runtime = runtime;
            if (fs != null && !fs.isDefault()) {
                float pw = fs.postWidth() > 0 ? fs.postWidth() : 2.0f;
                float ph = fs.postHeight() > 0 ? fs.postHeight() : 16.0f;
                float rw = fs.railWidth() > 0 ? fs.railWidth() : 2.0f;
                float rh = fs.railHeight() > 0 ? fs.railHeight() : 16.0f;
                float ch = fs.collisionHeight() > 0 ? fs.collisionHeight() : 16.0f;
                this.customShapes = this.makeShapes(pw, ph, rw, 0.0f, rh);
                this.customCollisionShapes = this.makeShapes(pw, ch, rw, 0.0f, ch);
            } else {
                this.customShapes = null;
                this.customCollisionShapes = null;
            }
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return customShapes != null ? customShapes.apply(s) : super.getShape(s, l, p, ctx);
        }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            VoxelShape base = customCollisionShapes != null ? customCollisionShapes.apply(s) : super.getCollisionShape(s, l, p, ctx);
            return applyCollisionPolicy(this, l, p, ctx, base);
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowDoorBlock extends DoorBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        private final Optional<ResourceKey<BlockSoundSet>> soundOverride;
        MarrowDoorBlock(int defId, BlockSetType setType, BlockBehaviour.Properties props, HostCoreRuntime runtime,
                Optional<ResourceKey<BlockSoundSet>> soundOverride) {
            super(setType, props); this.defId = defId; this.runtime = runtime; this.soundOverride = soundOverride;
        }
        @Override protected Optional<ResourceKey<BlockSoundSet>> getSounds(BlockState s) {
            return soundOverride != null ? soundOverride : super.getSounds(s);
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowTrapDoorBlock extends TrapDoorBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        private final Optional<ResourceKey<BlockSoundSet>> soundOverride;
        MarrowTrapDoorBlock(int defId, BlockSetType setType, BlockBehaviour.Properties props, HostCoreRuntime runtime,
                Optional<ResourceKey<BlockSoundSet>> soundOverride) {
            super(setType, props); this.defId = defId; this.runtime = runtime; this.soundOverride = soundOverride;
        }
        @Override protected Optional<ResourceKey<BlockSoundSet>> getSounds(BlockState s) {
            return soundOverride != null ? soundOverride : super.getSounds(s);
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowButtonBlock extends ButtonBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        private final Optional<ResourceKey<BlockSoundSet>> soundOverride;
        MarrowButtonBlock(int defId, BlockSetType setType, int ticks, BlockBehaviour.Properties props, HostCoreRuntime runtime,
                Optional<ResourceKey<BlockSoundSet>> soundOverride) {
            super(setType, ticks, props); this.defId = defId; this.runtime = runtime; this.soundOverride = soundOverride;
        }
        @Override protected Optional<ResourceKey<BlockSoundSet>> getSounds(BlockState s) {
            return soundOverride != null ? soundOverride : super.getSounds(s);
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowPressurePlateBlock extends PressurePlateBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        private final Optional<ResourceKey<BlockSoundSet>> soundOverride;
        MarrowPressurePlateBlock(int defId, BlockSetType setType, BlockBehaviour.Properties props, HostCoreRuntime runtime,
                Optional<ResourceKey<BlockSoundSet>> soundOverride) {
            super(setType, props); this.defId = defId; this.runtime = runtime; this.soundOverride = soundOverride;
        }
        @Override protected Optional<ResourceKey<BlockSoundSet>> getSounds(BlockState s) {
            return soundOverride != null ? soundOverride : super.getSounds(s);
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowPillarBlock extends RotatedPillarBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        MarrowPillarBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(props); this.defId = defId; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowRailBlock extends net.minecraft.world.level.block.RailBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        MarrowRailBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(props); this.defId = defId; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowPoweredRailBlock extends net.minecraft.world.level.block.PoweredRailBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        final boolean activator;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        MarrowPoweredRailBlock(int defId, boolean activator, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(props);
            this.defId = defId;
            this.activator = activator;
            this.runtime = runtime;
            hasCustomPoweredOrActivatorRail = true;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowDetectorRailBlock extends net.minecraft.world.level.block.DetectorRailBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        MarrowDetectorRailBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(props); this.defId = defId; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowStandingSignBlock extends StandingSignBlock implements MarrowSignRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        final DyeColor defaultTextColor;
        private volatile Block pairedWallBlock;
        MarrowStandingSignBlock(int defId, WoodType wt, DyeColor color, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(wt, props); this.defId = defId; this.defaultTextColor = color; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        Block pairedWallBlock() { return pairedWallBlock; }
        void setPairedWallBlock(Block wall) { this.pairedWallBlock = wall; }
        @Override protected void onPlace(BlockState s, Level l, BlockPos p, BlockState old, boolean m) {
            super.onPlace(s, l, p, old, m); applyDefaultSignColor(l, p, s, old, defaultTextColor);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            applyDefaultSignColorOnPlacedBy(l, p, pl, st, defaultTextColor);
            if (!firePlaced(runtime, this, s, l, p, pl, st) && l.getBlockState(p).is(this)) {
                super.setPlacedBy(l, p, s, pl, st);
            }
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowWallSignBlock extends WallSignBlock implements MarrowSignRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        final DyeColor defaultTextColor;
        MarrowWallSignBlock(int defId, WoodType wt, DyeColor color, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(wt, props); this.defId = defId; this.defaultTextColor = color; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected void onPlace(BlockState s, Level l, BlockPos p, BlockState old, boolean m) {
            super.onPlace(s, l, p, old, m); applyDefaultSignColor(l, p, s, old, defaultTextColor);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            applyDefaultSignColorOnPlacedBy(l, p, pl, st, defaultTextColor);
            if (!firePlaced(runtime, this, s, l, p, pl, st) && l.getBlockState(p).is(this)) {
                super.setPlacedBy(l, p, s, pl, st);
            }
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowCeilingHangingSignBlock extends CeilingHangingSignBlock implements MarrowHangingSignRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        final DyeColor defaultTextColor;
        private volatile Block pairedWallBlock;
        MarrowCeilingHangingSignBlock(int defId, WoodType wt, DyeColor color, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(wt, props); this.defId = defId; this.defaultTextColor = color; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        Block pairedWallBlock() { return pairedWallBlock; }
        void setPairedWallBlock(Block wall) { this.pairedWallBlock = wall; }
        @Override protected void onPlace(BlockState s, Level l, BlockPos p, BlockState old, boolean m) {
            super.onPlace(s, l, p, old, m); applyDefaultSignColor(l, p, s, old, defaultTextColor);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            applyDefaultSignColorOnPlacedBy(l, p, pl, st, defaultTextColor);
            if (!firePlaced(runtime, this, s, l, p, pl, st) && l.getBlockState(p).is(this)) {
                super.setPlacedBy(l, p, s, pl, st);
            }
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowWallHangingSignBlock extends WallHangingSignBlock implements MarrowHangingSignRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        final DyeColor defaultTextColor;
        MarrowWallHangingSignBlock(int defId, WoodType wt, DyeColor color, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(wt, props); this.defId = defId; this.defaultTextColor = color; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected void onPlace(BlockState s, Level l, BlockPos p, BlockState old, boolean m) {
            super.onPlace(s, l, p, old, m); applyDefaultSignColor(l, p, s, old, defaultTextColor);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            applyDefaultSignColorOnPlacedBy(l, p, pl, st, defaultTextColor);
            if (!firePlaced(runtime, this, s, l, p, pl, st) && l.getBlockState(p).is(this)) {
                super.setPlacedBy(l, p, s, pl, st);
            }
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowSkullBlock extends net.minecraft.world.level.block.SkullBlock implements MarrowSkullRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        private final net.minecraft.resources.Identifier noteBlockSound;
        private volatile Block pairedWallBlock;
        MarrowSkullBlock(
            int defId, net.minecraft.world.level.block.SkullBlock.Type type,
            net.minecraft.resources.Identifier noteBlockSound,
            BlockBehaviour.Properties props, HostCoreRuntime runtime
        ) {
            super(type, props);
            this.defId = defId;
            this.noteBlockSound = noteBlockSound;
            this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        net.minecraft.resources.Identifier noteBlockSound() { return noteBlockSound; }
        Block pairedWallBlock() { return pairedWallBlock; }
        void setPairedWallBlock(Block wall) { this.pairedWallBlock = wall; }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowWallSkullBlock extends net.minecraft.world.level.block.WallSkullBlock implements MarrowSkullRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        private final net.minecraft.resources.Identifier noteBlockSound;
        MarrowWallSkullBlock(
            int defId, net.minecraft.world.level.block.SkullBlock.Type type,
            net.minecraft.resources.Identifier noteBlockSound,
            BlockBehaviour.Properties props, HostCoreRuntime runtime
        ) {
            super(type, props);
            this.defId = defId;
            this.noteBlockSound = noteBlockSound;
            this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        net.minecraft.resources.Identifier noteBlockSound() { return noteBlockSound; }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    // -----------------------------------------------------------------------
    // Plant block bases (#1230): crop, berry bush, vine, growing plant, double plant, leaves
    // -----------------------------------------------------------------------

    // Block.<init> invokes createBlockStateDefinition and CropBlock.<init> invokes getAgeProperty
    // before MarrowCropBlock's instance fields are assigned.
    private static final ThreadLocal<IntegerProperty> PENDING_CROP_AGE = new ThreadLocal<>();
    private static final double KELP_GROW_PER_TICK_PROBABILITY = 0.14d;

    // Lazy holder so MarrowBlockBases.<clinit> does not initialize net.minecraft.world.level.block.Block
    // (which loads slf4j) when pure helpers like hasCollisionShape run on the compile-only classpath.
    private static final class PlantHolder {
        // BlockStateProperties defines AGE_1..AGE_5 and AGE_7, omitting AGE_6.
        static final IntegerProperty CROP_AGE_6 = IntegerProperty.create("age", 0, 6);
        static final VoxelShape KELP_HEAD_UP_SHAPE = Block.column(16.0d, 0.0d, 9.0d);
        static final VoxelShape KELP_HEAD_DOWN_SHAPE = Block.column(16.0d, 7.0d, 16.0d);
        static final VoxelShape VINE_HEAD_UP_SHAPE = Block.column(8.0d, 0.0d, 15.0d);
        static final VoxelShape VINE_HEAD_DOWN_SHAPE = Block.column(8.0d, 9.0d, 16.0d);
        static final VoxelShape VINE_BODY_UP_SHAPE = Block.column(8.0d, 0.0d, 16.0d);
        static final VoxelShape VINE_BODY_DOWN_SHAPE = Block.column(14.0d, 0.0d, 16.0d);
        private PlantHolder() {}
    }

    /** Returns the canonical {@code age} {@link IntegerProperty} for a crop {@code maxAge} in {@code 1..=7}. */
    static IntegerProperty cropAgeProperty(int maxAge) {
        return switch (maxAge) {
            case 1 -> BlockStateProperties.AGE_1;
            case 2 -> BlockStateProperties.AGE_2;
            case 3 -> BlockStateProperties.AGE_3;
            case 4 -> BlockStateProperties.AGE_4;
            case 5 -> BlockStateProperties.AGE_5;
            case 6 -> PlantHolder.CROP_AGE_6;
            case 7 -> BlockStateProperties.AGE_7;
            default -> throw new IllegalArgumentException("Crop max_age must be in 1..=7, got " + maxAge);
        };
    }

    private static Identifier requirePlantItemId(String ownerId, String role, String raw) {
        if (raw == null || !McntDefs.isValidChannelId(raw) || "minecraft:air".equals(raw)) {
            throw new IllegalArgumentException(
                "Plant block '" + ownerId + "' has invalid " + role + " item ID: '" + raw + "'");
        }
        Identifier id = Identifier.tryParse(raw);
        if (id == null) {
            throw new IllegalArgumentException(
                "Plant block '" + ownerId + "' has invalid " + role + " item ID: '" + raw + "'");
        }
        return id;
    }

    private static Identifier requirePlantPartnerId(String ownerId, String role, String raw) {
        if (raw == null || !McntDefs.isValidChannelId(raw) || raw.equals(ownerId)) {
            throw new IllegalArgumentException(
                "Growing plant block '" + ownerId + "' has invalid " + role + " block ID: '" + raw + "'");
        }
        Identifier id = Identifier.tryParse(raw);
        if (id == null) {
            throw new IllegalArgumentException(
                "Growing plant block '" + ownerId + "' has invalid " + role + " block ID: '" + raw + "'");
        }
        return id;
    }

    private static TagKey<Block> resolveSupportTag(McntDefs.BlockExtras ex) {
        if (ex == null || ex.supportTag().isEmpty()) return null;
        Identifier tid = Identifier.tryParse(ex.supportTag());
        return tid != null ? TagKey.create(Registries.BLOCK, tid) : null;
    }

    private static TagKey<Block> resolveGrowingPlantSupportTag(McntDefs.BlockExtras ex, boolean up) {
        if (ex == null) return null;
        int want = up ? McntDefs.SUPPORT_TAG_BELOW : McntDefs.SUPPORT_TAG_ABOVE;
        return ex.supportRule() == want ? resolveSupportTag(ex) : null;
    }

    @SuppressWarnings("deprecation")
    private static Boolean checkVegetationGround(
        BlockState ground, BlockGetter level, BlockPos groundPos, int supportRule, TagKey<Block> supportTag
    ) {
        return switch (supportRule) {
            case McntDefs.SUPPORT_TAG_BELOW ->
                Boolean.valueOf(supportTag != null && ground.is(supportTag, s -> true));
            case McntDefs.SUPPORT_SOLID_BELOW -> Boolean.valueOf(ground.isSolid());
            case McntDefs.SUPPORT_STURDY_BELOW ->
                Boolean.valueOf(ground.isFaceSturdy(level, groundPos, Direction.UP));
            default -> null;
        };
    }

    private static VoxelShape growingPlantHeadShape(boolean up, boolean inWater) {
        if (inWater) return up ? PlantHolder.KELP_HEAD_UP_SHAPE : PlantHolder.KELP_HEAD_DOWN_SHAPE;
        return up ? PlantHolder.VINE_HEAD_UP_SHAPE : PlantHolder.VINE_HEAD_DOWN_SHAPE;
    }

    private static VoxelShape growingPlantBodyShape(boolean up, boolean inWater) {
        if (inWater) return Shapes.block();
        return up ? PlantHolder.VINE_BODY_UP_SHAPE : PlantHolder.VINE_BODY_DOWN_SHAPE;
    }

    /**
     * Resolves and validates every {@link MarrowGrowingPlantHeadBlock} and
     * {@link MarrowGrowingPlantBodyBlock} partner link in {@code blocks} once a registration batch
     * finishes, failing closed on missing or incompatible targets regardless of declaration order.
     */
    static void validateGrowingPlantLinks(Iterable<? extends Block> blocks) {
        if (blocks == null) return;
        for (Block b : blocks) {
            if (b instanceof MarrowGrowingPlantHeadBlock head) {
                head.resolveBody();
            } else if (b instanceof MarrowGrowingPlantBodyBlock body) {
                body.resolveHead();
            }
        }
    }

    static final class MarrowCropBlock extends CropBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final String ownerId;
        private final int maxAge;
        private final IntegerProperty ageProp;
        private final Identifier seedId;
        private final int supportRule;
        private final TagKey<Block> supportTag;
        private final HostCoreRuntime runtime;
        private volatile Item resolvedSeed;
        private volatile boolean warnedMissingSeed;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;

        static MarrowCropBlock create(
            int defId, String ownerId, int maxAge, IntegerProperty ageProp, Identifier seedId,
            int supportRule, TagKey<Block> supportTag, BlockBehaviour.Properties props, HostCoreRuntime runtime
        ) {
            IntegerProperty prev = PENDING_CROP_AGE.get();
            PENDING_CROP_AGE.set(ageProp);
            try {
                return new MarrowCropBlock(defId, ownerId, maxAge, ageProp, seedId, supportRule, supportTag, props, runtime);
            } finally {
                if (prev != null) PENDING_CROP_AGE.set(prev);
                else PENDING_CROP_AGE.remove();
            }
        }

        private MarrowCropBlock(
            int defId, String ownerId, int maxAge, IntegerProperty ageProp, Identifier seedId,
            int supportRule, TagKey<Block> supportTag, BlockBehaviour.Properties props, HostCoreRuntime runtime
        ) {
            super(props);
            this.defId = defId;
            this.ownerId = ownerId;
            this.maxAge = maxAge;
            this.ageProp = ageProp;
            this.seedId = seedId;
            this.supportRule = supportRule;
            this.supportTag = supportTag;
            this.runtime = runtime;
        }

        Item resolveSeed() {
            Item cached = resolvedSeed;
            if (cached != null) return cached;
            if (BuiltInRegistries.ITEM.containsKey(seedId)) {
                Item found = BuiltInRegistries.ITEM.getValue(seedId);
                if (found != null && found != Items.AIR) {
                    resolvedSeed = found;
                    return found;
                }
            }
            if (!warnedMissingSeed) {
                warnedMissingSeed = true;
                if (runtime != null && runtime.diagnostics() != null) {
                    runtime.diagnostics().warn("MBLB_PLANT_ITEM",
                        "Crop block '" + ownerId + "' references missing seed item '" + seedId + "'");
                }
            }
            return Items.AIR;
        }

        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected IntegerProperty getAgeProperty() {
            IntegerProperty p = this.ageProp;
            return p != null ? p : PENDING_CROP_AGE.get();
        }
        @Override public int getMaxAge() { return maxAge; }
        @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
            builder.add(getAgeProperty());
        }
        @Override protected ItemLike getBaseSeedId() { return resolveSeed(); }
        @Override protected ItemStack getCloneItemStack(LevelReader l, BlockPos p, BlockState s, boolean includeData) {
            ItemStack posPick = Mc264ServerPolicy.resolveBlockPickItem(l, p);
            if (posPick != null) return posPick;
            ItemStack stateClone = Mc264CraftBlockOps.resolveStateCloneItem(this, s);
            if (stateClone != null) return stateClone;
            Item seed = resolveSeed();
            return seed == Items.AIR ? ItemStack.EMPTY : new ItemStack(seed);
        }
        @Override protected boolean mayPlaceOn(BlockState s, BlockGetter l, BlockPos p) {
            Boolean override = checkVegetationGround(s, l, p, supportRule, supportTag);
            return override != null ? override.booleanValue() : super.mayPlaceOn(s, l, p);
        }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowBerryBushBlock extends SweetBerryBushBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final String ownerId;
        private final Identifier fruitId;
        private final int supportRule;
        private final TagKey<Block> supportTag;
        private final HostCoreRuntime runtime;
        private volatile Item resolvedFruit;
        private volatile boolean warnedMissingFruit;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;

        MarrowBerryBushBlock(
            int defId, String ownerId, Identifier fruitId,
            int supportRule, TagKey<Block> supportTag, BlockBehaviour.Properties props, HostCoreRuntime runtime
        ) {
            super(props);
            this.defId = defId;
            this.ownerId = ownerId;
            this.fruitId = fruitId;
            this.supportRule = supportRule;
            this.supportTag = supportTag;
            this.runtime = runtime;
        }

        Item resolveFruit() {
            Item cached = resolvedFruit;
            if (cached != null) return cached;
            if (BuiltInRegistries.ITEM.containsKey(fruitId)) {
                Item found = BuiltInRegistries.ITEM.getValue(fruitId);
                if (found != null && found != Items.AIR) {
                    resolvedFruit = found;
                    return found;
                }
            }
            if (!warnedMissingFruit) {
                warnedMissingFruit = true;
                if (runtime != null && runtime.diagnostics() != null) {
                    runtime.diagnostics().warn("MBLB_PLANT_ITEM",
                        "BerryBush block '" + ownerId + "' references missing fruit item '" + fruitId + "'");
                }
            }
            return Items.AIR;
        }

        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected ItemStack getCloneItemStack(LevelReader l, BlockPos p, BlockState s, boolean includeData) {
            ItemStack posPick = Mc264ServerPolicy.resolveBlockPickItem(l, p);
            if (posPick != null) return posPick;
            ItemStack stateClone = Mc264CraftBlockOps.resolveStateCloneItem(this, s);
            if (stateClone != null) return stateClone;
            Item fruit = resolveFruit();
            return fruit == Items.AIR ? ItemStack.EMPTY : new ItemStack(fruit);
        }
        @Override protected boolean mayPlaceOn(BlockState s, BlockGetter l, BlockPos p) {
            Boolean override = checkVegetationGround(s, l, p, supportRule, supportTag);
            return override != null ? override.booleanValue() : super.mayPlaceOn(s, l, p);
        }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            if (fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            int age = s.getValue(AGE).intValue();
            if (age <= 1) {
                return InteractionResult.PASS;
            }
            // Vanilla 26.4.1 SweetBerryBushBlock.useWithoutItem reads BuiltInLootTables.HARVEST_SWEET_BERRY_BUSH,
            // which hardcodes minecraft:sweet_berry_bush and minecraft:sweet_berries (1..2 at age 2, 2..3 at age 3).
            Item fruit = resolveFruit();
            if (fruit == Items.AIR) {
                return InteractionResult.PASS;
            }
            if (l instanceof ServerLevel sl) {
                int count = 1 + sl.getRandom().nextInt(2) + (age == MAX_AGE ? 1 : 0);
                Block.popResource(sl, p, new ItemStack(fruit, count));
                sl.playSound(null, p, SoundEvents.SWEET_BERRY_BUSH_PICK_BERRIES, SoundSource.BLOCKS,
                    1.0f, 0.8f + sl.getRandom().nextFloat() * 0.4f);
                BlockState next = s.setValue(AGE, Integer.valueOf(1));
                sl.setBlock(p, next, 2);
                sl.gameEvent(GameEvent.BLOCK_CHANGE, p, GameEvent.Context.of(pl, next));
            }
            return InteractionResult.SUCCESS;
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowVineBlock extends VineBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        MarrowVineBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(props); this.defId = defId; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static class MarrowGrowingPlantHeadBlock extends GrowingPlantHeadBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final String ownerId;
        private final Identifier bodyId;
        final boolean inWater;
        final TagKey<Block> anchorSupportTag;
        private final HostCoreRuntime runtime;
        private volatile GrowingPlantBodyBlock resolvedBody;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;

        MarrowGrowingPlantHeadBlock(
            int defId, String ownerId, Identifier bodyId, boolean up, boolean inWater,
            TagKey<Block> anchorSupportTag, BlockBehaviour.Properties props, HostCoreRuntime runtime
        ) {
            super(
                props,
                up ? Direction.UP : Direction.DOWN,
                growingPlantHeadShape(up, inWater),
                inWater,
                inWater ? KELP_GROW_PER_TICK_PROBABILITY : NetherVines.GROW_PER_TICK_PROBABILITY
            );
            this.defId = defId;
            this.ownerId = ownerId;
            this.bodyId = bodyId;
            this.inWater = inWater;
            this.anchorSupportTag = anchorSupportTag;
            this.runtime = runtime;
        }

        GrowingPlantBodyBlock resolveBody() {
            GrowingPlantBodyBlock cached = resolvedBody;
            if (cached != null) return cached;
            if (!BuiltInRegistries.BLOCK.containsKey(bodyId)) {
                throw new IllegalStateException(
                    "GrowingPlant block '" + ownerId + "' references missing body block '" + bodyId + "'");
            }
            Block target = BuiltInRegistries.BLOCK.getValue(bodyId);
            if (!(target instanceof GrowingPlantBodyBlock body)) {
                throw new IllegalStateException(
                    "GrowingPlant block '" + ownerId + "' body '" + bodyId + "' is not a GrowingPlantBodyBlock");
            }
            resolvedBody = body;
            return body;
        }

        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected Block getBodyBlock() { return resolveBody(); }
        @Override protected boolean canGrowInto(BlockState s) {
            return inWater ? s.is(Blocks.WATER) : NetherVines.isValidGrowthState(s);
        }
        @Override protected int getBlocksToGrowWhenBonemealed(RandomSource random) {
            return inWater ? 1 : NetherVines.getBlocksToGrowWhenBonemealed(random);
        }
        @Override protected boolean canAttachTo(BlockState s) {
            if (s.is(this) || s.is(resolveBody())) return true;
            if (anchorSupportTag != null) return s.is(anchorSupportTag, st -> true);
            return !inWater || !s.is(BlockTags.CANNOT_SUPPORT_KELP);
        }
        @Override protected boolean canSurvive(BlockState s, LevelReader l, BlockPos p) {
            if (anchorSupportTag != null) {
                BlockState attach = l.getBlockState(p.relative(this.growthDirection.getOpposite()));
                return attach.is(this) || attach.is(resolveBody()) || attach.is(anchorSupportTag, st -> true);
            }
            return super.canSurvive(s, l, p);
        }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    // Separate subclass because FlowingFluid and BucketItem branch on `instanceof LiquidBlockContainer`
    // directly, so dry growing plants must not implement it.
    static final class MarrowWaterGrowingPlantHeadBlock extends MarrowGrowingPlantHeadBlock implements LiquidBlockContainer {
        MarrowWaterGrowingPlantHeadBlock(
            int defId, String ownerId, Identifier bodyId, boolean up,
            TagKey<Block> anchorSupportTag, BlockBehaviour.Properties props, HostCoreRuntime runtime
        ) {
            super(defId, ownerId, bodyId, up, true, anchorSupportTag, props, runtime);
        }
        @Override @SuppressWarnings("deprecation")
        public BlockState getStateForPlacement(BlockPlaceContext ctx) {
            FluidState fs = ctx.getClickedFluidState();
            return fs.is(FluidTags.WATER) && fs.isFull() ? super.getStateForPlacement(ctx) : null;
        }
        @Override protected FluidState getFluidState(BlockState s) { return Fluids.WATER.getSource(); }
        @Override public boolean canPlaceLiquid(LivingEntity e, BlockGetter l, BlockPos p, BlockState s, FluidState fs) {
            return false;
        }
        @Override public boolean placeLiquid(LevelAccessor l, BlockPos p, BlockState s, FluidState fs) {
            return false;
        }
    }

    static class MarrowGrowingPlantBodyBlock extends GrowingPlantBodyBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final String ownerId;
        private final Identifier headId;
        final boolean inWater;
        private final TagKey<Block> anchorSupportTag;
        private final HostCoreRuntime runtime;
        private volatile GrowingPlantHeadBlock resolvedHead;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;

        MarrowGrowingPlantBodyBlock(
            int defId, String ownerId, Identifier headId, boolean up, boolean inWater,
            TagKey<Block> anchorSupportTag, BlockBehaviour.Properties props, HostCoreRuntime runtime
        ) {
            super(props, up ? Direction.UP : Direction.DOWN, growingPlantBodyShape(up, inWater), inWater);
            this.defId = defId;
            this.ownerId = ownerId;
            this.headId = headId;
            this.inWater = inWater;
            this.anchorSupportTag = anchorSupportTag;
            this.runtime = runtime;
        }

        GrowingPlantHeadBlock resolveHead() {
            GrowingPlantHeadBlock cached = resolvedHead;
            if (cached != null) return cached;
            if (!BuiltInRegistries.BLOCK.containsKey(headId)) {
                throw new IllegalStateException(
                    "GrowingPlantBody block '" + ownerId + "' references missing head block '" + headId + "'");
            }
            Block target = BuiltInRegistries.BLOCK.getValue(headId);
            if (!(target instanceof GrowingPlantHeadBlock head)) {
                throw new IllegalStateException(
                    "GrowingPlantBody block '" + ownerId + "' head '" + headId + "' is not a GrowingPlantHeadBlock");
            }
            resolvedHead = head;
            return head;
        }

        private TagKey<Block> effectiveAnchorTag(GrowingPlantHeadBlock head) {
            if (anchorSupportTag != null) return anchorSupportTag;
            return head instanceof MarrowGrowingPlantHeadBlock mh ? mh.anchorSupportTag : null;
        }

        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected GrowingPlantHeadBlock getHeadBlock() { return resolveHead(); }
        @Override protected boolean canAttachTo(BlockState s) {
            GrowingPlantHeadBlock head = resolveHead();
            if (s.is(this) || s.is(head)) return true;
            TagKey<Block> tag = effectiveAnchorTag(head);
            if (tag != null) return s.is(tag, st -> true);
            return !inWater || !s.is(BlockTags.CANNOT_SUPPORT_KELP);
        }
        @Override protected boolean canSurvive(BlockState s, LevelReader l, BlockPos p) {
            GrowingPlantHeadBlock head = resolveHead();
            TagKey<Block> tag = effectiveAnchorTag(head);
            if (tag != null) {
                BlockState attach = l.getBlockState(p.relative(this.growthDirection.getOpposite()));
                return attach.is(this) || attach.is(head) || attach.is(tag, st -> true);
            }
            return super.canSurvive(s, l, p);
        }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowWaterGrowingPlantBodyBlock extends MarrowGrowingPlantBodyBlock implements LiquidBlockContainer {
        MarrowWaterGrowingPlantBodyBlock(
            int defId, String ownerId, Identifier headId, boolean up,
            TagKey<Block> anchorSupportTag, BlockBehaviour.Properties props, HostCoreRuntime runtime
        ) {
            super(defId, ownerId, headId, up, true, anchorSupportTag, props, runtime);
        }
        @Override protected FluidState getFluidState(BlockState s) { return Fluids.WATER.getSource(); }
        @Override public boolean canPlaceLiquid(LivingEntity e, BlockGetter l, BlockPos p, BlockState s, FluidState fs) {
            return false;
        }
        @Override public boolean placeLiquid(LevelAccessor l, BlockPos p, BlockState s, FluidState fs) {
            return false;
        }
    }

    static final class MarrowDoublePlantBlock extends DoublePlantBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final int supportRule;
        private final TagKey<Block> supportTag;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        MarrowDoublePlantBlock(
            int defId, int supportRule, TagKey<Block> supportTag,
            BlockBehaviour.Properties props, HostCoreRuntime runtime
        ) {
            super(props);
            this.defId = defId;
            this.supportRule = supportRule;
            this.supportTag = supportTag;
            this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected boolean mayPlaceOn(BlockState s, BlockGetter l, BlockPos p) {
            Boolean override = checkVegetationGround(s, l, p, supportRule, supportTag);
            return override != null ? override.booleanValue() : super.mayPlaceOn(s, l, p);
        }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl);
            // DoublePlantBlock drops inside playerWillDestroy (and passes AIR to playerDestroy), so
            // honor Marrow drop suppression here before super.playerWillDestroy runs dropResources.
            if (!l.isClientSide() && pl != null && !pl.preventsBlockDrops()
                && runtime != null && p != null
                && runtime.shouldSuppressPlayerDestroyDrops(l, WorldEventGate.packBlockPos(p.getX(), p.getY(), p.getZ()))) {
                preventDropFromBottomPart(l, p, s, pl);
                spawnDestroyByEntityParticles(l, pl, p, s);
                l.gameEvent(GameEvent.BLOCK_DESTROY, p, GameEvent.Context.of(pl, s));
                return s;
            }
            return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowLeavesBlock extends LeavesBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;
        MarrowLeavesBlock(int defId, BlockBehaviour.Properties props, HostCoreRuntime runtime) {
            super(Optional.empty(), props); this.defId = defId; this.runtime = runtime;
        }
        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    // -----------------------------------------------------------------------
    // Torch block bases (#1259): standing and wall, optional particle & waterlogging
    // -----------------------------------------------------------------------

    private static Identifier parseOptionalTorchParticleId(String ownerId, String raw) {
        if (raw == null || raw.isEmpty()) return null;
        if (!McntDefs.isValidChannelId(raw)) {
            throw new IllegalArgumentException(
                "Torch block '" + ownerId + "' has invalid particle ID: '" + raw + "'");
        }
        Identifier id = Identifier.tryParse(raw);
        if (id == null) {
            throw new IllegalArgumentException(
                "Torch block '" + ownerId + "' has invalid particle ID: '" + raw + "'");
        }
        return id;
    }

    private static Identifier vanillaTorchParticleId(Block parent) {
        if (parent == Blocks.SOUL_TORCH) return Identifier.withDefaultNamespace("soul_fire_flame");
        if (parent == Blocks.COPPER_TORCH) return Identifier.withDefaultNamespace("copper_fire_flame");
        return Identifier.withDefaultNamespace("flame");
    }

    /** Lazy, fail-closed lookup for a torch's optional {@link SimpleParticleType} (supports mod particles registered after blocks). */
    private static final class TorchParticleRef {
        final Identifier id;
        private volatile SimpleParticleType resolved;
        private volatile boolean warned;

        TorchParticleRef(Identifier id) {
            this.id = id;
        }

        SimpleParticleType resolve(String ownerId, HostCoreRuntime runtime) {
            if (id == null) return null;
            SimpleParticleType cached = resolved;
            if (cached != null) return cached;
            if (BuiltInRegistries.PARTICLE_TYPE.containsKey(id)) {
                ParticleType<?> pt = BuiltInRegistries.PARTICLE_TYPE.getValue(id);
                if (pt instanceof SimpleParticleType spt) {
                    resolved = spt;
                    return spt;
                }
                if (!warned) {
                    warned = true;
                    if (runtime != null && runtime.diagnostics() != null) {
                        runtime.diagnostics().warn("MBLB_TORCH_PARTICLE",
                            "Torch block '" + ownerId + "' particle '" + id + "' is not a SimpleParticleType; emitting no particles");
                    }
                }
                return null;
            }
            if (!warned) {
                warned = true;
                if (runtime != null && runtime.diagnostics() != null) {
                    runtime.diagnostics().warn("MBLB_TORCH_PARTICLE",
                        "Torch block '" + ownerId + "' references missing particle type '" + id + "'");
                }
            }
            return null;
        }
    }

    static class MarrowTorchBlock extends TorchBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final String ownerId;
        final TorchParticleRef particleRef;
        private final HostCoreRuntime runtime;
        private volatile Block pairedWallBlock;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;

        MarrowTorchBlock(
            int defId, String ownerId, TorchParticleRef particleRef,
            BlockBehaviour.Properties props, HostCoreRuntime runtime
        ) {
            super(ParticleTypes.FLAME, props);
            this.defId = defId;
            this.ownerId = ownerId;
            this.particleRef = particleRef;
            this.runtime = runtime;
        }

        Block pairedWallBlock() { return pairedWallBlock; }
        void setPairedWallBlock(Block wall) { this.pairedWallBlock = wall; }
        SimpleParticleType resolveFlameParticle() { return particleRef.resolve(ownerId, runtime); }
        boolean isTorchWaterlogged(BlockState s) { return false; }

        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override public void animateTick(BlockState s, Level l, BlockPos p, RandomSource r) {
            SimpleParticleType flame = resolveFlameParticle();
            if (flame == null) return;
            double x = p.getX() + 0.5d;
            double y = p.getY() + 0.7d;
            double z = p.getZ() + 0.5d;
            if (!isTorchWaterlogged(s)) {
                l.addParticle(ParticleTypes.SMOKE, x, y, z, 0.0d, 0.0d, 0.0d);
            }
            l.addParticle(flame, x, y, z, 0.0d, 0.0d, 0.0d);
        }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    // Separate subclass so non-waterloggable torches are not instanceof SimpleWaterloggedBlock /
    // LiquidBlockContainer and still get washed away by flowing water like vanilla torches.
    static final class MarrowWaterloggedTorchBlock extends MarrowTorchBlock implements SimpleWaterloggedBlock {
        MarrowWaterloggedTorchBlock(
            int defId, String ownerId, TorchParticleRef particleRef,
            BlockBehaviour.Properties props, HostCoreRuntime runtime
        ) {
            super(defId, ownerId, particleRef, props, runtime);
            registerDefaultState(this.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, Boolean.FALSE));
        }
        @Override boolean isTorchWaterlogged(BlockState s) {
            return s.getValue(BlockStateProperties.WATERLOGGED).booleanValue();
        }
        @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
            super.createBlockStateDefinition(builder);
            builder.add(BlockStateProperties.WATERLOGGED);
        }
        @Override public BlockState getStateForPlacement(BlockPlaceContext ctx) {
            BlockState base = super.getStateForPlacement(ctx);
            if (base == null) return null;
            return base.setValue(BlockStateProperties.WATERLOGGED,
                Boolean.valueOf(ctx.getClickedFluidState().isSourceOfType(Fluids.WATER)));
        }
        @Override protected BlockState updateShape(
            BlockState s, LevelReader l, ScheduledTickAccess ticks, BlockPos p,
            Direction dir, BlockPos np, BlockState ns, RandomSource r
        ) {
            if (s.getValue(BlockStateProperties.WATERLOGGED).booleanValue()) {
                ticks.scheduleTick(p, Fluids.WATER, Fluids.WATER.getTickDelay(l));
            }
            return super.updateShape(s, l, ticks, p, dir, np, ns, r);
        }
        @Override protected FluidState getFluidState(BlockState s) {
            return s.getValue(BlockStateProperties.WATERLOGGED).booleanValue()
                ? Fluids.WATER.getSource()
                : super.getFluidState(s);
        }
    }

    static class MarrowWallTorchBlock extends WallTorchBlock implements MarrowBlockRef, EntityInsideTarget, LightConfigTarget {
        private final int defId;
        private final String ownerId;
        final TorchParticleRef particleRef;
        private final HostCoreRuntime runtime;
        private volatile long blockHash;
        private volatile boolean entityInsideEvent;
        private volatile int lightConfig;

        MarrowWallTorchBlock(
            int defId, String ownerId, TorchParticleRef particleRef,
            BlockBehaviour.Properties props, HostCoreRuntime runtime
        ) {
            super(ParticleTypes.FLAME, props);
            this.defId = defId;
            this.ownerId = ownerId;
            this.particleRef = particleRef;
            this.runtime = runtime;
        }

        SimpleParticleType resolveFlameParticle() { return particleRef.resolve(ownerId, runtime); }
        boolean isTorchWaterlogged(BlockState s) { return false; }

        @Override public int defId() { return defId; }
        @Override public int wireDefId() { return defId + 1; }
        @Override public void animateTick(BlockState s, Level l, BlockPos p, RandomSource r) {
            SimpleParticleType flame = resolveFlameParticle();
            if (flame == null) return;
            Direction opp = s.getValue(FACING).getOpposite();
            double x = p.getX() + 0.5d + 0.27d * opp.getStepX();
            double y = p.getY() + 0.7d + 0.22d;
            double z = p.getZ() + 0.5d + 0.27d * opp.getStepZ();
            if (!isTorchWaterlogged(s)) {
                l.addParticle(ParticleTypes.SMOKE, x, y, z, 0.0d, 0.0d, 0.0d);
            }
            l.addParticle(flame, x, y, z, 0.0d, 0.0d, 0.0d);
        }
        @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext ctx) {
            return applyCollisionPolicy(this, l, p, ctx, super.getCollisionShape(s, l, p, ctx));
        }
        @Override protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) {
            return fireInteract(runtime, this, s, l, p, pl, h, 0, ItemStack.EMPTY) ? InteractionResult.SUCCESS_SERVER : super.useWithoutItem(s, l, p, pl, h);
        }
        @Override protected InteractionResult useItemOn(ItemStack st, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hd, BlockHitResult h) {
            if (st != null && !st.isEmpty() && fireInteract(runtime, this, s, l, p, pl, h, hd.ordinal(), st)) {
                return InteractionResult.SUCCESS_SERVER;
            }
            return super.useItemOn(st, s, l, p, pl, hd, h);
        }
        @Override public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity pl, ItemStack st) {
            super.setPlacedBy(l, p, s, pl, st); firePlaced(runtime, this, s, l, p, pl, st);
        }
        @Override public BlockState playerWillDestroy(Level l, BlockPos p, BlockState s, Player pl) {
            firePlayerBreak(runtime, this, s, l, p, pl); return super.playerWillDestroy(l, p, s, pl);
        }
        @Override public void playerDestroy(ServerLevel l, ServerPlayer pl, BlockPos p, BlockState s, BlockEntity be, ItemStack tool) {
            if (!suppressPlayerDestroy(runtime, this, l, pl, p)) { super.playerDestroy(l, pl, p, s, be, tool); }
        }
        @Override protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {
            super.affectNeighborsAfterRemoval(s, l, p, m); fireRemoved(runtime, this, l, p, s);
        }
        @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block nb, Orientation o, boolean m) {
            super.neighborChanged(s, l, p, nb, o, m); fireNeighbor(runtime, this, l, p);
        }
        @Override public void configureEntityInside(long blockHash, boolean enabled) {
            this.blockHash = blockHash; this.entityInsideEvent = enabled;
        }
        @Override protected void entityInside(BlockState s, Level l, BlockPos p, Entity e, InsideBlockEffectApplier a, boolean i) {
            super.entityInside(s, l, p, e, a, i);
            MarrowBlock.fireEntityInside(runtime, defId, blockHash, entityInsideEvent, s, l, p, e);
        }
        @Override public void configureLight(int lightConfig) { this.lightConfig = lightConfig; }
        @Override protected int getLightDampening(BlockState s) {
            int ov = MarrowBlock.resolveBaseLightDampening(lightConfig, s);
            return ov >= 0 ? ov : super.getLightDampening(s);
        }
        @Override protected boolean propagatesSkylightDown(BlockState s) {
            int ov = MarrowBlock.resolveBasePropagatesSkylight(lightConfig, s);
            return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(s);
        }
    }

    static final class MarrowWaterloggedWallTorchBlock extends MarrowWallTorchBlock implements SimpleWaterloggedBlock {
        MarrowWaterloggedWallTorchBlock(
            int defId, String ownerId, TorchParticleRef particleRef,
            BlockBehaviour.Properties props, HostCoreRuntime runtime
        ) {
            super(defId, ownerId, particleRef, props, runtime);
            registerDefaultState(this.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, Boolean.FALSE));
        }
        @Override boolean isTorchWaterlogged(BlockState s) {
            return s.getValue(BlockStateProperties.WATERLOGGED).booleanValue();
        }
        @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
            super.createBlockStateDefinition(builder);
            builder.add(BlockStateProperties.WATERLOGGED);
        }
        @Override public BlockState getStateForPlacement(BlockPlaceContext ctx) {
            BlockState base = super.getStateForPlacement(ctx);
            if (base == null) return null;
            return base.setValue(BlockStateProperties.WATERLOGGED,
                Boolean.valueOf(ctx.getClickedFluidState().isSourceOfType(Fluids.WATER)));
        }
        @Override protected BlockState updateShape(
            BlockState s, LevelReader l, ScheduledTickAccess ticks, BlockPos p,
            Direction dir, BlockPos np, BlockState ns, RandomSource r
        ) {
            if (s.getValue(BlockStateProperties.WATERLOGGED).booleanValue()) {
                ticks.scheduleTick(p, Fluids.WATER, Fluids.WATER.getTickDelay(l));
            }
            return super.updateShape(s, l, ticks, p, dir, np, ns, r);
        }
        @Override protected FluidState getFluidState(BlockState s) {
            return s.getValue(BlockStateProperties.WATERLOGGED).booleanValue()
                ? Fluids.WATER.getSource()
                : super.getFluidState(s);
        }
    }
}
