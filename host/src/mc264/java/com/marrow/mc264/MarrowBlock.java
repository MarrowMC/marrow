package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.Msh2ShapeReader;
import com.marrow.hostcore.WorldEventGate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.WorldlyContainerHolder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.ScheduledTickAccess;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BonemealSource;
import net.minecraft.world.level.block.BonemealableBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SimpleWaterloggedBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.redstone.Orientation;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Typed Minecraft {@code 26.4.1} block subclass backing a Marrow-registered block definition.
 *
 * <p>Compiled directly against unobfuscated {@code 26.4.1} on JDK 25: zero runtime bytecode
 * emission, zero {@code MVMAP}, and zero reflection.
 */
public sealed class MarrowBlock extends Block implements WorldlyContainerHolder, MarrowBlockBases.MarrowBlockRef permits MarrowBlock.Waterlogged, MarrowBlock.Bonemealable, MarrowBlock.BeaconBeam {
    /** Custom {@code active} boolean property backing {@link McntDefs#STATE_ACTIVE}. */
    public static final BooleanProperty ACTIVE = BooleanProperty.create("active");
    /** Custom {@code tier} integer property ({@code 0..3}) backing {@link McntDefs#STATE_TIER}. */
    public static final IntegerProperty TIER = IntegerProperty.create("tier", 0, 3);

    private final int defId;
    private final int wireDefId;
    static final int INTERACT_CANCEL_MASK = HostAbi.OUT_CANCEL_EVENT | HostAbi.OUT_CANCEL_INTERACT;

    private final int stateBits;
    private final BoundProp[] customProps;
    private final int shapeKeyMask;
    private final boolean faceClicked;
    private final boolean doubleTall;
    private final boolean airLike;
    private final boolean signalSource;
    private volatile boolean dynamicSignalSource;
    private volatile boolean dynamicAnalogOutput;
    private volatile Property<?> comparatorProp;
    private volatile BoundProp comparatorBoundProp;
    private volatile byte[] comparatorLevels;
    private volatile Property<?> signalProp;
    private volatile BoundProp signalBoundProp;
    private volatile byte[] signalWeak;
    private volatile byte[] signalStrong;
    private volatile int signalStrongLocalMask;
    /** Inverse of {@code Msh2ShapeReader.rotateFromNorth}: {@code UNROTATE_TO_NORTH[facing][worldFace] = localFace}. */
    private static final byte[][] UNROTATE_TO_NORTH = {
        { 2, 3, 1, 0, 4, 5 }, // facing DOWN (0)
        { 3, 2, 0, 1, 4, 5 }, // facing UP (1)
        { 0, 1, 2, 3, 4, 5 }, // facing NORTH (2)
        { 0, 1, 3, 2, 5, 4 }, // facing SOUTH (3)
        { 0, 1, 5, 4, 2, 3 }, // facing WEST (4)
        { 0, 1, 4, 5, 3, 2 }, // facing EAST (5)
    };
    private volatile boolean faceClickedOutward;
    private volatile boolean axisFromLook;
    private volatile boolean alwaysWaterlogged;
    private volatile long blockHash;
    private volatile McntDefs.BlockExtras extras = McntDefs.BlockExtras.NONE;
    private volatile TagKey<Block> supportTagKey;
    private volatile BooleanProperty canEmitProp;
    private volatile BooleanProperty opaqueProp;
    private volatile boolean unbreakableWhenActive;
    private volatile boolean bypassSpawnProtection;
    private volatile boolean protectFromEndPlatform;
    private volatile boolean cropFlag;
    private volatile boolean explosionImmune;
    private volatile boolean consumeUseClient;
    private volatile boolean lightDampenFull;
    private volatile boolean animParticleEnabled = true;
    private volatile long animParticleEpoch = -1L;
    /** Optional runtime shape override indexed by {@code Direction.get2DDataValue()} (0=S, 1=W, 2=N, 3=E). */
    private volatile VoxelShape[] shapeOverride;
    private final VoxelShape outlineShape;
    private final VoxelShape collisionShape;
    private IdentityHashMap<BlockState, VoxelShape> outlineByState;
    private IdentityHashMap<BlockState, VoxelShape> collisionByState;
    private TagKey<net.minecraft.world.item.Item> heldOutlineTag;
    private VoxelShape heldOutlineShape;
    private final HostCoreRuntime runtime;

    /** String-backed {@link Property} for arbitrary {@code TBL_STATE_PROP} {@code PROP_ENUM} definitions. */
    public static final class MarrowEnumProperty extends Property<String> {
        private final List<String> values;
        private final Map<String, Integer> indexByValue;

        public MarrowEnumProperty(String name, List<String> values) {
            super(name, String.class);
            this.values = List.copyOf(values);
            LinkedHashMap<String, Integer> idx = new LinkedHashMap<>(this.values.size() * 2);
            for (int i = 0; i < this.values.size(); i++) {
                idx.put(this.values.get(i), Integer.valueOf(i));
            }
            this.indexByValue = idx;
        }

        @Override
        public List<String> getPossibleValues() {
            return values;
        }

        @Override
        public String getName(String value) {
            return value;
        }

        @Override
        public Optional<String> getValue(String name) {
            Integer idx = indexByValue.get(name);
            return idx != null ? Optional.of(values.get(idx.intValue())) : Optional.empty();
        }

        @Override
        public int getInternalIndex(String value) {
            Integer idx = indexByValue.get(value);
            return idx != null ? idx.intValue() : -1;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof MarrowEnumProperty ep) || !super.equals(other)) {
                return false;
            }
            return values.equals(ep.values);
        }

        @Override
        public int generateHashCode() {
            return 31 * super.generateHashCode() + values.hashCode();
        }
    }

    /** Waterloggable {@link MarrowBlock} variant implementing {@link SimpleWaterloggedBlock}. */
    public static sealed class Waterlogged extends MarrowBlock implements SimpleWaterloggedBlock permits WaterloggedBonemealable {
        Waterlogged(
            int defId,
            int stateBits,
            boolean faceClicked,
            boolean doubleTall,
            List<McntDefs.StatePropDef> stateProps,
            BlockBehaviour.Properties properties,
            boolean signalSource,
            VoxelShape outlineShape,
            VoxelShape collisionShape,
            Msh2ShapeReader shapes,
            HostCoreRuntime runtime,
            boolean airLike
        ) {
            super(defId, stateBits, faceClicked, doubleTall, airLike, stateProps, properties,
                signalSource, outlineShape, collisionShape, shapes, runtime);
        }

        @Override
        protected FluidState getFluidState(BlockState state) {
            return state.getValue(BlockStateProperties.WATERLOGGED)
                ? Fluids.WATER.getSource()
                : super.getFluidState(state);
        }

        @Override
        protected BlockState updateShape(
            BlockState state,
            LevelReader level,
            ScheduledTickAccess ticks,
            BlockPos pos,
            Direction direction,
            BlockPos neighborPos,
            BlockState neighborState,
            RandomSource random
        ) {
            if (state.getValue(BlockStateProperties.WATERLOGGED)) {
                ticks.scheduleTick(pos, Fluids.WATER, Fluids.WATER.getTickDelay(level));
            }
            return super.updateShape(state, level, ticks, pos, direction, neighborPos, neighborState, random);
        }

        @Override
        public boolean canPlaceLiquid(LivingEntity entity, BlockGetter level, BlockPos pos, BlockState state, FluidState fluid) {
            if (isAlwaysWaterlogged()) return false;
            if (hasExtrasFlag(McntDefs.MBLX_NO_WATERLOG_FULL_CUBE) && isFullCubeState(state)) return false;
            return SimpleWaterloggedBlock.super.canPlaceLiquid(entity, level, pos, state, fluid);
        }

        @Override
        public boolean placeLiquid(LevelAccessor level, BlockPos pos, BlockState state, FluidState fluid) {
            if (hasExtrasFlag(McntDefs.MBLX_NO_WATERLOG_FULL_CUBE) && isFullCubeState(state)) return false;
            if (hasExtrasFlag(McntDefs.MBLX_WATER_EXTINGUISHES) && fluid.getType() == Fluids.WATER
                && !state.getValue(BlockStateProperties.WATERLOGGED)) {
                if (state.hasProperty(BlockStateProperties.LIT) && Boolean.TRUE.equals(state.getValue(BlockStateProperties.LIT))) {
                    if (!level.isClientSide()) {
                        level.setBlock(pos, state.setValue(BlockStateProperties.WATERLOGGED, Boolean.TRUE)
                            .setValue(BlockStateProperties.LIT, Boolean.FALSE), 3);
                        level.scheduleTick(pos, fluid.getType(), fluid.getType().getTickDelay(level));
                        level.playSound(null, pos, net.minecraft.sounds.SoundEvents.GENERIC_EXTINGUISH_FIRE,
                            net.minecraft.sounds.SoundSource.BLOCKS, 1.0f, 1.0f);
                    }
                    return true;
                }
            }
            return SimpleWaterloggedBlock.super.placeLiquid(level, pos, state, fluid);
        }

        @Override
        public ItemStack pickupBlock(LivingEntity entity, LevelAccessor level, BlockPos pos, BlockState state) {
            if (isAlwaysWaterlogged()) return ItemStack.EMPTY;
            return SimpleWaterloggedBlock.super.pickupBlock(entity, level, pos, state);
        }
    }

    /** {@link MarrowBlock} subclass implementing {@link net.minecraft.world.level.block.BeaconBeamBlock} for {@code MBX2} beacon tinting. */
    public static final class BeaconBeam extends MarrowBlock implements net.minecraft.world.level.block.BeaconBeamBlock {
        private final int beamColor;
        BeaconBeam(
            int defId, int stateBits, boolean faceClicked, boolean doubleTall, boolean airLike,
            List<McntDefs.StatePropDef> stateProps, BlockBehaviour.Properties properties,
            boolean signalSource, VoxelShape outlineShape, VoxelShape collisionShape,
            Msh2ShapeReader shapes, HostCoreRuntime runtime, int beamColor
        ) {
            super(defId, stateBits, faceClicked, doubleTall, airLike, stateProps, properties,
                signalSource, outlineShape, collisionShape, shapes, runtime);
            this.beamColor = beamColor;
        }
        @Override public int getColor() { return this.beamColor; }
    }

    /** {@link MarrowBlock} subclass implementing {@link BonemealableBlock} when {@link McntDefs#MBLX_BONEMEALABLE} is set. */
    public static final class Bonemealable extends MarrowBlock implements BonemealableBlock {
        Bonemealable(
            int defId, int stateBits, boolean faceClicked, boolean doubleTall, boolean airLike,
            List<McntDefs.StatePropDef> stateProps, BlockBehaviour.Properties properties,
            boolean signalSource, VoxelShape outlineShape, VoxelShape collisionShape,
            Msh2ShapeReader shapes, HostCoreRuntime runtime
        ) {
            super(defId, stateBits, faceClicked, doubleTall, airLike, stateProps, properties,
                signalSource, outlineShape, collisionShape, shapes, runtime);
        }
        @Override public boolean isValidBonemealTarget(LevelReader l, BlockPos p, BlockState s, BonemealSource src) {
            return checkBonemealTarget(l, p, s, src);
        }
        @Override public boolean isBonemealSuccess(Level l, RandomSource r, BlockPos p, BlockState s, BonemealSource src) {
            return true;
        }
        @Override public void performBonemeal(ServerLevel l, RandomSource r, BlockPos p, BlockState s, BonemealSource src) {
            applyBonemealEvent(l, p, s, src);
        }
    }

    /** Waterloggable + bonemealable {@link MarrowBlock} subclass (for example submerged crops like rice). */
    public static final class WaterloggedBonemealable extends Waterlogged implements BonemealableBlock {
        WaterloggedBonemealable(
            int defId, int stateBits, boolean faceClicked, boolean doubleTall,
            List<McntDefs.StatePropDef> stateProps, BlockBehaviour.Properties properties,
            boolean signalSource, VoxelShape outlineShape, VoxelShape collisionShape,
            Msh2ShapeReader shapes, HostCoreRuntime runtime, boolean airLike
        ) {
            super(defId, stateBits, faceClicked, doubleTall, stateProps, properties,
                signalSource, outlineShape, collisionShape, shapes, runtime, airLike);
        }
        @Override public boolean isValidBonemealTarget(LevelReader l, BlockPos p, BlockState s, BonemealSource src) {
            return checkBonemealTarget(l, p, s, src);
        }
        @Override public boolean isBonemealSuccess(Level l, RandomSource r, BlockPos p, BlockState s, BonemealSource src) {
            return true;
        }
        @Override public void performBonemeal(ServerLevel l, RandomSource r, BlockPos p, BlockState s, BonemealSource src) {
            applyBonemealEvent(l, p, s, src);
        }
    }

    private static final BoundProp[] EMPTY_PROPS = new BoundProp[0];

    private record BoundProp(
        Property<?> property,
        int kind,
        int bits,
        int minVal,
        int defaultIdx,
        boolean doubleHalf,
        boolean lowerFirst,
        boolean shapeIgnored
    ) {
        int mask() {
            return bits >= 31 ? -1 : ((1 << bits) - 1);
        }

        @SuppressWarnings("unchecked")
        BlockState applyDefault(BlockState state) {
            if (doubleHalf) {
                boolean wantLower = lowerFirst ? (defaultIdx == 0) : (defaultIdx != 0);
                return state.setValue(
                    BlockStateProperties.DOUBLE_BLOCK_HALF,
                    wantLower ? DoubleBlockHalf.LOWER : DoubleBlockHalf.UPPER);
            }
            return switch (kind) {
                case McntDefs.PROP_BOOL -> state.setValue((BooleanProperty) property, defaultIdx != 0);
                case McntDefs.PROP_INT -> {
                    IntegerProperty ip = (IntegerProperty) property;
                    List<Integer> vals = ip.getPossibleValues();
                    int idx = Math.clamp(defaultIdx, 0, vals.size() - 1);
                    yield state.setValue(ip, vals.get(idx));
                }
                case McntDefs.PROP_ENUM -> {
                    MarrowEnumProperty ep = (MarrowEnumProperty) property;
                    List<String> vals = ep.getPossibleValues();
                    int idx = Math.clamp(defaultIdx, 0, vals.size() - 1);
                    yield state.setValue(ep, vals.get(idx));
                }
                case McntDefs.PROP_DIR -> {
                    EnumProperty<Direction> dp = (EnumProperty<Direction>) property;
                    Direction[] dirs = Direction.values();
                    int idx = Math.clamp(defaultIdx, 0, dirs.length - 1);
                    yield state.setValue(dp, dirs[idx]);
                }
                case McntDefs.PROP_AXIS -> {
                    EnumProperty<Direction.Axis> ap = (EnumProperty<Direction.Axis>) property;
                    Direction.Axis[] axes = Direction.Axis.values();
                    int idx = Math.clamp(defaultIdx, 0, axes.length - 1);
                    yield state.setValue(ap, axes[idx]);
                }
                default -> state;
            };
        }

        @SuppressWarnings("unchecked")
        int indexOf(BlockState state) {
            if (doubleHalf) {
                DoubleBlockHalf h = state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF);
                if (lowerFirst) {
                    return h == DoubleBlockHalf.LOWER ? 0 : 1;
                }
                return h == DoubleBlockHalf.UPPER ? 0 : 1;
            }
            return switch (kind) {
                case McntDefs.PROP_BOOL -> state.getValue((BooleanProperty) property) ? 1 : 0;
                case McntDefs.PROP_INT -> Math.max(0, state.getValue((IntegerProperty) property) - minVal);
                case McntDefs.PROP_ENUM -> Math.max(0, ((MarrowEnumProperty) property).getInternalIndex(
                    state.getValue((MarrowEnumProperty) property)));
                case McntDefs.PROP_DIR -> state.getValue((EnumProperty<Direction>) property).get3DDataValue();
                case McntDefs.PROP_AXIS -> state.getValue((EnumProperty<Direction.Axis>) property).ordinal();
                default -> 0;
            };
        }
    }

    private static int bitsForCount(int count, int declaredBits) {
        int needed = count <= 1 ? 1 : (32 - Integer.numberOfLeadingZeros(count - 1));
        return Math.max(needed, Math.min(declaredBits, 12));
    }

    private static BoundProp[] buildCustomProps(
        int stateBits,
        List<McntDefs.StatePropDef> defs,
        HostCoreRuntime runtime
    ) {
        if (defs == null || defs.isEmpty()) {
            return EMPTY_PROPS;
        }
        McntDefs.validateDistinctStatePropNames(null, defs);
        Set<String> used = new HashSet<>();
        ArrayList<BoundProp> out = new ArrayList<>(defs.size());
        for (McntDefs.StatePropDef sp : defs) {
            if (sp == null) {
                continue;
            }
            String name = sp.propName();
            if (!McntDefs.isValidPropertyToken(name)) {
                if (runtime != null) {
                    runtime.diagnostics().warn("MCNT_STATE_PROP_SKIP",
                        "Skipped invalid or duplicate state property '" + sp.id() + "'");
                }
                continue;
            }
            String builtIn = McntDefs.stateBitNameForProperty(stateBits, name);
            if (builtIn != null) {
                if (!McntDefs.matchesStateBitProperty(stateBits, sp) && runtime != null) {
                    runtime.diagnostics().warn("MCNT_STATE_PROP_SKIP",
                        "Skipped state property '" + sp.id()
                            + "' conflicting with built-in " + builtIn + " ('" + name + "')");
                }
                continue;
            }
            if (!used.add(name)) {
                if (runtime != null) {
                    runtime.diagnostics().warn("MCNT_STATE_PROP_SKIP",
                        "Skipped invalid or duplicate state property '" + sp.id() + "'");
                }
                continue;
            }
            BoundProp bp = switch (sp.kind()) {
                case McntDefs.PROP_BOOL -> new BoundProp(
                    BooleanProperty.create(name), McntDefs.PROP_BOOL,
                    bitsForCount(2, sp.bitWidth()), 0, sp.defaultVal(), false, false, sp.shapeIgnored());
                case McntDefs.PROP_INT -> {
                    if (sp.valueCount() < 1 || sp.valueCount() > 256 || sp.minVal() < 0) {
                        yield null;
                    }
                    int max = sp.minVal() + sp.valueCount() - 1;
                    yield new BoundProp(
                        IntegerProperty.create(name, sp.minVal(), max), McntDefs.PROP_INT,
                        bitsForCount(sp.valueCount(), sp.bitWidth()), sp.minVal(), sp.defaultVal(), false, false, sp.shapeIgnored());
                }
                case McntDefs.PROP_ENUM -> {
                    List<String> vals = sp.enumValues();
                    if (vals.isEmpty() || vals.size() > 256) {
                        yield null;
                    }
                    boolean valid = true;
                    for (String v : vals) {
                        if (!McntDefs.isValidPropertyToken(v)) {
                            valid = false;
                            break;
                        }
                    }
                    if (!valid) {
                        yield null;
                    }
                    if (sp.isDoubleBlockHalf()) {
                        boolean lowerFirst = "lower".equals(vals.getFirst());
                        yield new BoundProp(
                            BlockStateProperties.DOUBLE_BLOCK_HALF, McntDefs.PROP_ENUM,
                            bitsForCount(2, sp.bitWidth()), 0, sp.defaultVal(), true, lowerFirst, sp.shapeIgnored());
                    }
                    yield new BoundProp(
                        new MarrowEnumProperty(name, vals), McntDefs.PROP_ENUM,
                        bitsForCount(vals.size(), sp.bitWidth()), 0, sp.defaultVal(), false, false, sp.shapeIgnored());
                }
                case McntDefs.PROP_DIR -> new BoundProp(
                    EnumProperty.create(name, Direction.class), McntDefs.PROP_DIR,
                    bitsForCount(6, sp.bitWidth()), 0, sp.defaultVal(), false, false, sp.shapeIgnored());
                case McntDefs.PROP_AXIS -> new BoundProp(
                    EnumProperty.create(name, Direction.Axis.class), McntDefs.PROP_AXIS,
                    bitsForCount(3, sp.bitWidth()), 0, sp.defaultVal(), false, false, sp.shapeIgnored());
                default -> null;
            };
            if (bp == null) {
                used.remove(name);
                if (runtime != null) {
                    runtime.diagnostics().warn("MCNT_STATE_PROP_SKIP",
                        "Skipped unsupported state property '" + sp.id() + "' kind=" + sp.kind());
                }
                continue;
            }
            out.add(bp);
        }
        return out.isEmpty() ? EMPTY_PROPS : out.toArray(EMPTY_PROPS);
    }

    /** Creates a {@link MarrowBlock} (or {@link Waterlogged} subclass when {@code STATE_WATERLOGGED} is set). */
    public static MarrowBlock create(
        int defId,
        int stateBits,
        boolean faceClicked,
        boolean doubleTall,
        List<McntDefs.StatePropDef> stateProps,
        BlockBehaviour.Properties properties,
        boolean signalSource,
        VoxelShape outlineShape,
        VoxelShape collisionShape,
        Msh2ShapeReader shapes,
        HostCoreRuntime runtime
    ) {
        return create(defId, stateBits, faceClicked, doubleTall, false, stateProps, properties,
            signalSource, outlineShape, collisionShape, shapes, runtime);
    }

    /** Creates a {@link MarrowBlock} (or {@link Waterlogged} subclass), optionally flagged {@link McntDefs#BLK_AIR}. */
    public static MarrowBlock create(
        int defId,
        int stateBits,
        boolean faceClicked,
        boolean doubleTall,
        boolean airLike,
        List<McntDefs.StatePropDef> stateProps,
        BlockBehaviour.Properties properties,
        boolean signalSource,
        VoxelShape outlineShape,
        VoxelShape collisionShape,
        Msh2ShapeReader shapes,
        HostCoreRuntime runtime
    ) {
        return create(defId, stateBits, faceClicked, doubleTall, airLike, false, stateProps, properties,
            signalSource, outlineShape, collisionShape, shapes, runtime);
    }

    /** Creates a {@link MarrowBlock} with optional waterlogging and {@link BonemealableBlock} support. */
    public static MarrowBlock create(
        int defId, int stateBits, boolean faceClicked, boolean doubleTall, boolean airLike, boolean bonemealable,
        List<McntDefs.StatePropDef> stateProps, BlockBehaviour.Properties properties,
        boolean signalSource, VoxelShape outlineShape, VoxelShape collisionShape,
        Msh2ShapeReader shapes, HostCoreRuntime runtime
    ) {
        boolean wl = (stateBits & McntDefs.STATE_WATERLOGGED) != 0;
        if (wl && bonemealable) {
            return new WaterloggedBonemealable(defId, stateBits, faceClicked, doubleTall, stateProps, properties,
                signalSource, outlineShape, collisionShape, shapes, runtime, airLike);
        }
        if (wl) {
            return new Waterlogged(defId, stateBits, faceClicked, doubleTall, stateProps, properties,
                signalSource, outlineShape, collisionShape, shapes, runtime, airLike);
        }
        if (bonemealable) {
            return new Bonemealable(defId, stateBits, faceClicked, doubleTall, airLike, stateProps, properties,
                signalSource, outlineShape, collisionShape, shapes, runtime);
        }
        return new MarrowBlock(defId, stateBits, faceClicked, doubleTall, airLike, stateProps, properties,
            signalSource, outlineShape, collisionShape, shapes, runtime);
    }

    private net.minecraft.world.phys.Vec3 stuckSpeed;

    /** Configures optional {@code MEXT}/{@code MBHO} main-hand held-item outline override. */
    void configureHeldOutline(com.marrow.hostcore.McntExtDir.BlockHeldOutlineDef def) {
        if (def == null || def.itemTag() == null) {
            this.heldOutlineTag = null;
            this.heldOutlineShape = null;
            return;
        }
        Identifier id = Identifier.tryParse(def.itemTag());
        if (id == null) {
            this.heldOutlineTag = null;
            this.heldOutlineShape = null;
            return;
        }
        Msh2ShapeReader.QuarterBox[] qbs = def.boxes();
        double[][] boxes = new double[qbs.length][];
        for (int i = 0; i < qbs.length; i++) {
            Msh2ShapeReader.QuarterBox q = qbs[i];
            boxes[i] = new double[] {
                q.minX / 64.0d, q.minY / 64.0d, q.minZ / 64.0d,
                q.maxX / 64.0d, q.maxY / 64.0d, q.maxZ / 64.0d,
            };
        }
        VoxelShape built = toVoxelShape(boxes);
        this.heldOutlineShape = built != null ? built : Shapes.empty();
        this.heldOutlineTag = TagKey.create(Registries.ITEM, id);
    }

    boolean hasHeldOutline() {
        return this.heldOutlineTag != null;
    }

    static boolean matchesHeldOutline(CollisionContext ctx, TagKey<net.minecraft.world.item.Item> tag) {
        if (tag == null || !(ctx instanceof net.minecraft.world.phys.shapes.EntityCollisionContext ecc)) {
            return false;
        }
        if (!(ecc.getEntity() instanceof Player player)) {
            return false;
        }
        return matchesHeldOutlineStack(player.getMainHandItem(), tag);
    }

    static boolean matchesHeldOutlineStack(ItemStack held, TagKey<net.minecraft.world.item.Item> tag) {
        if (tag == null || held == null || held.isEmpty()) {
            return false;
        }
        try {
            return held.is(tag);
        } catch (IllegalStateException unbound) {
            return false;
        }
    }

    /** Configures optional {@code MBX2} {@code makeStuckInBlock} multiplier vector. */
    void configureStuckSpeed(float xz, float y) {
        if (xz > 0.0f) {
            float ey = y > 0.0f ? y : xz;
            this.stuckSpeed = new net.minecraft.world.phys.Vec3(xz, ey, xz);
        }
    }

    /** Creates a {@link BeaconBeam} {@link MarrowBlock} implementing {@code BeaconBeamBlock}. */
    static MarrowBlock createBeaconBeam(
        int defId, int stateBits, boolean faceClicked, boolean doubleTall, boolean airLike,
        List<McntDefs.StatePropDef> stateProps, BlockBehaviour.Properties properties,
        boolean signalSource, VoxelShape outlineShape, VoxelShape collisionShape,
        Msh2ShapeReader shapes, HostCoreRuntime runtime, int beamColor
    ) {
        return new BeaconBeam(defId, stateBits, faceClicked, doubleTall, airLike, stateProps, properties,
            signalSource, outlineShape, collisionShape, shapes, runtime, beamColor);
    }

    /** Configures {@code MCNT} flags and optional {@code MBLX} extras immediately after construction. */
    void configureExtras(long hash, int blockFlags, McntDefs.BlockExtras ex) {
        this.blockHash = hash;
        this.animParticleEnabled = true;
        this.animParticleEpoch = -1L;
        this.faceClickedOutward = (blockFlags & McntDefs.BLK_FACE_CLICKED_OUTWARD) != 0;
        this.axisFromLook = (blockFlags & McntDefs.BLK_AXIS_FROM_LOOK) != 0;
        this.alwaysWaterlogged = (blockFlags & McntDefs.BLK_ALWAYS_WATERLOGGED) != 0
            && (this.stateBits & McntDefs.STATE_WATERLOGGED) != 0;
        if (this.alwaysWaterlogged) {
            this.registerDefaultState(this.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, Boolean.TRUE));
        }
        this.extras = ex != null ? ex : McntDefs.BlockExtras.NONE;
        if (this.extras.hasFlag(McntDefs.MBLX_DEFAULT_LIT) && (this.stateBits & McntDefs.STATE_LIT) != 0) {
            boolean lit = !(this.alwaysWaterlogged && this.extras.hasFlag(McntDefs.MBLX_WATER_EXTINGUISHES));
            this.registerDefaultState(this.defaultBlockState().setValue(BlockStateProperties.LIT, Boolean.valueOf(lit)));
        }
        if (!this.extras.supportTag().isEmpty()) {
            Identifier tid = Identifier.tryParse(this.extras.supportTag());
            this.supportTagKey = tid != null ? TagKey.create(Registries.BLOCK, tid) : null;
        } else {
            this.supportTagKey = null;
        }
        Property<?> ce = this.getStateDefinition().getProperty("can_emit");
        this.canEmitProp = (this.extras.hasFlag(McntDefs.MBLX_SIGNAL_SOURCE_PROP) && ce instanceof BooleanProperty bp) ? bp : null;
        Property<?> oq = this.getStateDefinition().getProperty("opaque");
        this.opaqueProp = (this.extras.hasFlag(McntDefs.MBLX_LIGHT_DAMPEN_WHEN_ACTIVE) && oq instanceof BooleanProperty bp) ? bp : null;
    }

    boolean isAlwaysWaterlogged() {
        return alwaysWaterlogged;
    }

    boolean hasExtrasFlag(int bit) {
        return this.extras != null && this.extras.hasFlag(bit);
    }

    long blockHash() {
        return this.blockHash;
    }

    boolean isFullCubeState(BlockState state) {
        VoxelShape s = outlineFor(state);
        return s != null && !s.isEmpty() && (s == Shapes.block() || Block.isShapeFullBlock(s));
    }

    public MarrowBlock(
        int defId,
        BlockBehaviour.Properties properties,
        boolean signalSource,
        VoxelShape outlineShape,
        VoxelShape collisionShape,
        HostCoreRuntime runtime
    ) {
        this(defId, 0, properties, signalSource, outlineShape, collisionShape, null, runtime);
    }

    public MarrowBlock(
        int defId,
        int stateBits,
        BlockBehaviour.Properties properties,
        boolean signalSource,
        VoxelShape outlineShape,
        VoxelShape collisionShape,
        HostCoreRuntime runtime
    ) {
        this(defId, stateBits, properties, signalSource, outlineShape, collisionShape, null, runtime);
    }

    public MarrowBlock(
        int defId,
        int stateBits,
        BlockBehaviour.Properties properties,
        boolean signalSource,
        VoxelShape outlineShape,
        VoxelShape collisionShape,
        Msh2ShapeReader shapes,
        HostCoreRuntime runtime
    ) {
        this(defId, stateBits, false, properties, signalSource, outlineShape, collisionShape, shapes, runtime);
    }

    public MarrowBlock(
        int defId,
        int stateBits,
        boolean faceClicked,
        BlockBehaviour.Properties properties,
        boolean signalSource,
        VoxelShape outlineShape,
        VoxelShape collisionShape,
        Msh2ShapeReader shapes,
        HostCoreRuntime runtime
    ) {
        this(defId, stateBits, faceClicked, false, List.of(), properties,
            signalSource, outlineShape, collisionShape, shapes, runtime);
    }

    public MarrowBlock(
        int defId,
        int stateBits,
        boolean faceClicked,
        boolean doubleTall,
        List<McntDefs.StatePropDef> stateProps,
        BlockBehaviour.Properties properties,
        boolean signalSource,
        VoxelShape outlineShape,
        VoxelShape collisionShape,
        Msh2ShapeReader shapes,
        HostCoreRuntime runtime
    ) {
        this(defId, stateBits, faceClicked, doubleTall, false, stateProps, properties,
            signalSource, outlineShape, collisionShape, shapes, runtime);
    }

    @SuppressWarnings("this-escape")
    public MarrowBlock(
        int defId,
        int stateBits,
        boolean faceClicked,
        boolean doubleTall,
        boolean airLike,
        List<McntDefs.StatePropDef> stateProps,
        BlockBehaviour.Properties properties,
        boolean signalSource,
        VoxelShape outlineShape,
        VoxelShape collisionShape,
        Msh2ShapeReader shapes,
        HostCoreRuntime runtime
    ) {
        // Assign before super() (JDK 25 JEP 513) because Block.<init> invokes createBlockStateDefinition.
        BoundProp[] builtProps = buildCustomProps(stateBits, stateProps, runtime);
        this.stateBits = stateBits;
        this.customProps = builtProps;
        this.shapeKeyMask = shapeKeyMaskFor(stateBits & ~McntDefs.STATE_WATERLOGGED, builtProps);
        super(properties);
        this.defId = defId;
        this.wireDefId = defId + 1;
        this.faceClicked = faceClicked;
        boolean hasHalf = (stateBits & McntDefs.STATE_DOUBLE_HALF) != 0;
        if (!hasHalf) {
            for (BoundProp bp : builtProps) {
                if (bp.doubleHalf()) {
                    hasHalf = true;
                    break;
                }
            }
        }
        this.doubleTall = doubleTall || hasHalf;
        this.airLike = airLike;
        this.signalSource = signalSource;
        this.outlineShape = airLike ? Shapes.empty() : (outlineShape != null ? outlineShape : Shapes.block());
        this.collisionShape = (airLike || !this.hasCollision)
            ? Shapes.empty()
            : (collisionShape != null ? collisionShape : this.outlineShape);
        if (shapes != null) {
            initPerStateShapes(shapes, defId, null);
        }
        this.runtime = runtime;
        if (stateBits != 0 || builtProps.length > 0) {
            BlockState def = this.stateDefinition.any();
            if ((stateBits & McntDefs.STATE_FACING_6) != 0) {
                def = def.setValue(BlockStateProperties.FACING, Direction.NORTH);
            } else if ((stateBits & McntDefs.STATE_FACING) != 0) {
                def = def.setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH);
            }
            if ((stateBits & McntDefs.STATE_LIT) != 0) {
                def = def.setValue(BlockStateProperties.LIT, Boolean.FALSE);
            }
            if ((stateBits & McntDefs.STATE_TIER) != 0) {
                def = def.setValue(TIER, 0);
            }
            if ((stateBits & McntDefs.STATE_AXIS) != 0) {
                def = def.setValue(BlockStateProperties.AXIS, Direction.Axis.Y);
            }
            if ((stateBits & McntDefs.STATE_OPEN) != 0) {
                def = def.setValue(BlockStateProperties.OPEN, Boolean.FALSE);
            }
            if ((stateBits & McntDefs.STATE_POWERED) != 0) {
                def = def.setValue(BlockStateProperties.POWERED, Boolean.FALSE);
            }
            if ((stateBits & McntDefs.STATE_WATERLOGGED) != 0) {
                def = def.setValue(BlockStateProperties.WATERLOGGED, Boolean.FALSE);
            }
            if ((stateBits & McntDefs.STATE_ACTIVE) != 0) {
                def = def.setValue(ACTIVE, Boolean.FALSE);
            }
            if ((stateBits & McntDefs.STATE_DOUBLE_HALF) != 0) {
                def = def.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.LOWER);
            }
            for (BoundProp bp : builtProps) {
                def = bp.applyDefault(def);
            }
            this.registerDefaultState(def);
        }
    }

    /** {@code MCNT} {@code BlockDef.stateBits} bitmask declared by this block. */
    public int stateBits() {
        return stateBits;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        if ((stateBits & McntDefs.STATE_FACING_6) != 0) {
            builder.add(BlockStateProperties.FACING);
        } else if ((stateBits & McntDefs.STATE_FACING) != 0) {
            builder.add(BlockStateProperties.HORIZONTAL_FACING);
        }
        if ((stateBits & McntDefs.STATE_LIT) != 0) {
            builder.add(BlockStateProperties.LIT);
        }
        if ((stateBits & McntDefs.STATE_TIER) != 0) {
            builder.add(TIER);
        }
        if ((stateBits & McntDefs.STATE_AXIS) != 0) {
            builder.add(BlockStateProperties.AXIS);
        }
        if ((stateBits & McntDefs.STATE_OPEN) != 0) {
            builder.add(BlockStateProperties.OPEN);
        }
        if ((stateBits & McntDefs.STATE_POWERED) != 0) {
            builder.add(BlockStateProperties.POWERED);
        }
        if ((stateBits & McntDefs.STATE_WATERLOGGED) != 0) {
            builder.add(BlockStateProperties.WATERLOGGED);
        }
        if ((stateBits & McntDefs.STATE_ACTIVE) != 0) {
            builder.add(ACTIVE);
        }
        if ((stateBits & McntDefs.STATE_DOUBLE_HALF) != 0) {
            builder.add(BlockStateProperties.DOUBLE_BLOCK_HALF);
        }
        for (BoundProp bp : customProps) {
            builder.add(bp.property());
        }
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext ctx) {
        BlockState state = this.defaultBlockState();
        if (ctx == null) {
            return state;
        }
        if (doubleTall) {
            BlockPos pos = ctx.getClickedPos();
            Level level = ctx.getLevel();
            // Level.getMaxY() is inclusive in 26.4.1 (matches DoorBlock.getStateForPlacement).
            if (pos.getY() >= level.getMaxY() || !level.getBlockState(pos.above()).canBeReplaced(ctx)) {
                return null;
            }
        }
        Direction horizFacing = ctx.getHorizontalDirection().getOpposite();
        if (stateBits != 0) {
            if ((stateBits & McntDefs.STATE_FACING_6) != 0) {
                Direction facing = faceClickedOutward
                    ? ctx.getClickedFace()
                    : (faceClicked ? ctx.getClickedFace().getOpposite() : ctx.getNearestLookingDirection().getOpposite());
                state = state.setValue(BlockStateProperties.FACING, facing);
                if (facing.getAxis().isHorizontal()) horizFacing = facing;
            } else if ((stateBits & McntDefs.STATE_FACING) != 0) {
                state = state.setValue(BlockStateProperties.HORIZONTAL_FACING, horizFacing);
            }
            if ((stateBits & McntDefs.STATE_AXIS) != 0) {
                Direction along = axisFromLook ? ctx.getNearestLookingDirection() : ctx.getClickedFace();
                state = state.setValue(BlockStateProperties.AXIS, along.getAxis());
            }
            if ((stateBits & McntDefs.STATE_WATERLOGGED) != 0) {
                FluidState fluid = ctx.getLevel().getFluidState(ctx.getClickedPos());
                boolean isWater = fluid.isSourceOfType(Fluids.WATER);
                if (alwaysWaterlogged && !isWater) {
                    return null;
                }
                boolean wl = alwaysWaterlogged || (isWater && !(this.extras.hasFlag(McntDefs.MBLX_NO_WATERLOG_FULL_CUBE) && isFullCubeState(state)));
                state = state.setValue(BlockStateProperties.WATERLOGGED, wl);
                if (wl && (stateBits & McntDefs.STATE_LIT) != 0 && this.extras.hasFlag(McntDefs.MBLX_WATER_EXTINGUISHES)) {
                    state = state.setValue(BlockStateProperties.LIT, Boolean.FALSE);
                }
            }
        }
        McntDefs.BlockExtras ex = this.extras;
        if (ex.partnerRule() != McntDefs.PARTNER_NONE) {
            BlockPos pos = ctx.getClickedPos();
            Level level = ctx.getLevel();
            BlockPos partner = switch (ex.partnerRule()) {
                case McntDefs.PARTNER_CCW_HORIZONTAL -> pos.relative(horizFacing.getCounterClockWise());
                case McntDefs.PARTNER_CW_HORIZONTAL -> pos.relative(horizFacing.getClockWise());
                case McntDefs.PARTNER_FORWARD_HORIZONTAL -> pos.relative(horizFacing);
                case McntDefs.PARTNER_BACK_HORIZONTAL -> pos.relative(horizFacing.getOpposite());
                case McntDefs.PARTNER_ABOVE -> pos.above();
                default -> null;
            };
            if (partner != null) {
                if (!level.isInWorldBounds(partner)
                    || !level.getWorldBorder().isWithinBounds(partner)
                    || !level.getBlockState(partner).canBeReplaced(ctx)) {
                    return null;
                }
            }
        }
        if (ex.hasFlag(McntDefs.MBLX_PLACE_CHECK) && runtime != null && ctx.getLevel() instanceof ServerLevel sl) {
            BlockPos pos = ctx.getClickedPos();
            Player pl = ctx.getPlayer();
            ItemStack held = ctx.getItemInHand();
            long ih = 0L;
            int ic = 0;
            int im = 0;
            if (held != null && !held.isEmpty()) {
                ih = Mc264PortBeOps.itemHashOf(held.getItem());
                ic = held.getCount();
                Mc264Adapter ad = Mc264Adapter.activeAdapter();
                im = (held.getComponentsPatch().isEmpty() || ad == null)
                    ? ComponentInternBridge.META_ID_EMPTY
                    : ad.internItemStackMeta(held);
                if (im == ComponentInternBridge.META_ID_INVALID) im = 0;
            }
            HostCallCodec.BlockEventReply rep = runtime.invokeBlockEvent(
                HostCallCodec.BEV_PLACE_CHECK,
                ctx.getClickedFace().get3DDataValue(), 0, 0,
                Mc264CraftBlockOps.entityFlags(pl),
                Mc264Adapter.dimensionId(sl), pos.getX(), pos.getY(), pos.getZ(),
                pos.getX(), pos.getY(), pos.getZ(),
                this.defId, Block.getId(state), this.blockHash,
                pl != null ? Mc264Adapter.liveEntityId(pl.getId()) : 0L,
                ih, ic, im
            );
            if (rep.cancelled()) {
                return null;
            }
        }
        return state;
    }

    @Override
    @SuppressWarnings("unchecked")
    protected BlockState rotate(BlockState state, Rotation rotation) {
        if (state == null || rotation == null || (stateBits == 0 && customProps.length == 0)) {
            return state;
        }
        if ((stateBits & McntDefs.STATE_FACING_6) != 0) {
            state = state.setValue(
                BlockStateProperties.FACING,
                rotation.rotate(state.getValue(BlockStateProperties.FACING))
            );
        } else if ((stateBits & McntDefs.STATE_FACING) != 0) {
            state = state.setValue(
                BlockStateProperties.HORIZONTAL_FACING,
                rotation.rotate(state.getValue(BlockStateProperties.HORIZONTAL_FACING))
            );
        }
        if ((stateBits & McntDefs.STATE_AXIS) != 0) {
            state = RotatedPillarBlock.rotatePillar(state, rotation);
        }
        for (BoundProp bp : customProps) {
            if (bp.kind() == McntDefs.PROP_DIR) {
                EnumProperty<Direction> dp = (EnumProperty<Direction>) bp.property();
                state = state.setValue(dp, rotation.rotate(state.getValue(dp)));
            } else if (bp.kind() == McntDefs.PROP_AXIS
                && (rotation == Rotation.CLOCKWISE_90 || rotation == Rotation.COUNTERCLOCKWISE_90)) {
                EnumProperty<Direction.Axis> ap = (EnumProperty<Direction.Axis>) bp.property();
                Direction.Axis ax = state.getValue(ap);
                if (ax == Direction.Axis.X) {
                    state = state.setValue(ap, Direction.Axis.Z);
                } else if (ax == Direction.Axis.Z) {
                    state = state.setValue(ap, Direction.Axis.X);
                }
            }
        }
        return Mc264BlockExtras.rotateFourWay(state, rotation);
    }

    @Override
    @SuppressWarnings("unchecked")
    protected BlockState mirror(BlockState state, Mirror mirror) {
        if (state == null || mirror == null || (stateBits == 0 && customProps.length == 0)) {
            return state;
        }
        if ((stateBits & McntDefs.STATE_FACING_6) != 0) {
            state = state.setValue(
                BlockStateProperties.FACING,
                mirror.mirror(state.getValue(BlockStateProperties.FACING))
            );
        } else if ((stateBits & McntDefs.STATE_FACING) != 0) {
            state = state.setValue(
                BlockStateProperties.HORIZONTAL_FACING,
                mirror.mirror(state.getValue(BlockStateProperties.HORIZONTAL_FACING))
            );
        }
        for (BoundProp bp : customProps) {
            if (bp.kind() == McntDefs.PROP_DIR) {
                EnumProperty<Direction> dp = (EnumProperty<Direction>) bp.property();
                state = state.setValue(dp, mirror.mirror(state.getValue(dp)));
            }
        }
        return Mc264BlockExtras.mirrorFourWay(state, mirror);
    }

    /** Zero-based Marrow content definition ID. */
    public int defId() {
        return defId;
    }

    /** One-based wire definition ID carried in {@code EventRecord} payloads. */
    public int wireDefId() {
        return wireDefId;
    }

    /**
     * Computes the {@code MSH2} {@code state_key} for {@code state} by packing each active
     * {@code stateBits} property from least-significant bit upward:
     * {@code FACING}/{@code HORIZONTAL_FACING} (3 bits, {@link Direction#get3DDataValue()}
     * {@code 0..5}), {@code AXIS} (2 bits, {@code 0..2}), {@code OPEN} (1 bit), {@code LIT}
     * (1 bit), {@code POWERED} (1 bit), {@code ACTIVE} (1 bit), and {@code TIER} (2 bits,
     * {@code 0..3}). {@link McntDefs#STATE_WATERLOGGED} is intentionally excluded because water
     * does not alter voxel geometry and would otherwise map {@code waterlogged=true} on a
     * waterloggable-only block to {@code 1}, colliding with {@code MSH2} connection-arm mask {@code 1}.
     *
     * <p>A block with only {@code STATE_FACING_6} or {@code STATE_FACING} (optionally plus
     * {@code STATE_WATERLOGGED}) therefore maps directly to {@code FACE_DOWN..FACE_EAST}
     * ({@code 0..5}). Returns {@link Msh2ShapeReader#STATE_DEFAULT} when no shape-bearing
     * {@code stateBits} are set or {@code state == null}. Followed by {@code STATE_DOUBLE_HALF}
     * (1 bit, {@code lower=0, upper=1}) and any linked {@code MBSP} properties in declared order
     * when called via {@link #stateKeyFor(BlockState)}.
     */
    public static int stateKeyFor(BlockState state, int stateBits) {
        return stateKeyFor(state, stateBits, EMPTY_PROPS);
    }

    /** Computes the full unmasked {@code state_key} including all linked {@code MBSP} properties. */
    public int stateKeyFor(BlockState state) {
        return stateKeyFor(state, this.stateBits, this.customProps);
    }

    /** Computes the {@code MSH2} lookup {@code state_key} with {@code MBSP_LINK_SHAPE_IGNORED} properties masked to {@code 0}. */
    public int shapeStateKeyFor(BlockState state) {
        return maskShapeKey(stateKeyFor(state, this.stateBits, this.customProps), this.shapeKeyMask);
    }

    private static int maskShapeKey(int key, int mask) {
        return key == Msh2ShapeReader.STATE_DEFAULT ? key : (key & mask);
    }

    private static int shapeKeyMaskFor(int stateBits, BoundProp[] customProps) {
        int shift = 0;
        if ((stateBits & (McntDefs.STATE_FACING_6 | McntDefs.STATE_FACING)) != 0) shift += 3;
        if ((stateBits & McntDefs.STATE_AXIS) != 0) shift += 2;
        if ((stateBits & McntDefs.STATE_OPEN) != 0) shift += 1;
        if ((stateBits & McntDefs.STATE_LIT) != 0) shift += 1;
        if ((stateBits & McntDefs.STATE_POWERED) != 0) shift += 1;
        if ((stateBits & McntDefs.STATE_ACTIVE) != 0) shift += 1;
        if ((stateBits & McntDefs.STATE_TIER) != 0) shift += 2;
        if ((stateBits & McntDefs.STATE_DOUBLE_HALF) != 0) shift += 1;
        int mask = shift == 0 ? 0 : ((1 << shift) - 1);
        if (customProps != null) {
            for (BoundProp bp : customProps) {
                int bits = bp.bits();
                if (shift + bits > 15) {
                    break;
                }
                if (!bp.shapeIgnored()) {
                    mask |= bp.mask() << shift;
                }
                shift += bits;
            }
        }
        return mask;
    }

    private static int stateKeyFor(BlockState state, int stateBits, BoundProp[] customProps) {
        int shapeBits = stateBits & ~McntDefs.STATE_WATERLOGGED;
        if (state == null || (shapeBits == 0 && (customProps == null || customProps.length == 0))) {
            return Msh2ShapeReader.STATE_DEFAULT;
        }
        int key = 0;
        int shift = 0;
        if ((stateBits & McntDefs.STATE_FACING_6) != 0) {
            key |= state.getValue(BlockStateProperties.FACING).get3DDataValue() << shift;
            shift += 3;
        } else if ((stateBits & McntDefs.STATE_FACING) != 0) {
            key |= state.getValue(BlockStateProperties.HORIZONTAL_FACING).get3DDataValue() << shift;
            shift += 3;
        }
        if ((stateBits & McntDefs.STATE_AXIS) != 0) {
            key |= state.getValue(BlockStateProperties.AXIS).ordinal() << shift;
            shift += 2;
        }
        if ((stateBits & McntDefs.STATE_OPEN) != 0) {
            if (state.getValue(BlockStateProperties.OPEN)) {
                key |= 1 << shift;
            }
            shift += 1;
        }
        if ((stateBits & McntDefs.STATE_LIT) != 0) {
            if (state.getValue(BlockStateProperties.LIT)) {
                key |= 1 << shift;
            }
            shift += 1;
        }
        if ((stateBits & McntDefs.STATE_POWERED) != 0) {
            if (state.getValue(BlockStateProperties.POWERED)) {
                key |= 1 << shift;
            }
            shift += 1;
        }
        if ((stateBits & McntDefs.STATE_ACTIVE) != 0) {
            if (state.getValue(ACTIVE)) {
                key |= 1 << shift;
            }
            shift += 1;
        }
        if ((stateBits & McntDefs.STATE_TIER) != 0) {
            key |= (state.getValue(TIER) & 0x3) << shift;
            shift += 2;
        }
        if ((stateBits & McntDefs.STATE_DOUBLE_HALF) != 0) {
            if (state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) {
                key |= 1 << shift;
            }
            shift += 1;
        }
        if (customProps != null) {
            for (BoundProp bp : customProps) {
                int bits = bp.bits();
                if (shift + bits > 15) {
                    break;
                }
                key |= (bp.indexOf(state) & bp.mask()) << shift;
                shift += bits;
            }
        }
        return key >= Msh2ShapeReader.STATE_DEFAULT ? Msh2ShapeReader.STATE_DEFAULT : key;
    }

    private static int facingKeyFor(BlockState state, int stateBits) {
        if ((stateBits & McntDefs.STATE_FACING_6) != 0) {
            return state.getValue(BlockStateProperties.FACING).get3DDataValue();
        }
        if ((stateBits & McntDefs.STATE_FACING) != 0) {
            return state.getValue(BlockStateProperties.HORIZONTAL_FACING).get3DDataValue();
        }
        return -1;
    }

    /**
     * Populates per-state outline and collision {@link VoxelShape} maps from {@code shapes} at
     * {@code shapeDefId} (which may be a shared {@code MEXT}/{@code MBSA} source block index).
     * When {@code sharedCache} is supplied, blocks sharing the same cached {@code double[][]}
     * arrays reuse the exact same built {@link VoxelShape} instances.
     */
    void initPerStateShapes(Msh2ShapeReader shapes, int shapeDefId, IdentityHashMap<double[][], VoxelShape> sharedCache) {
        // Waterlogging never changes voxel geometry; exclude it so STATE_WATERLOGGED-only blocks
        // (for example cables) do not map waterlogged=true to MSH2 connection-arm mask 1.
        int shapeBits = this.stateBits & ~McntDefs.STATE_WATERLOGGED;
        if (this.airLike || shapes == null || (shapeBits == 0 && this.customProps.length == 0)
            || !shapes.hasPerStateShape(shapeDefId)) {
            this.outlineByState = null;
            this.collisionByState = null;
            return;
        }
        List<BlockState> possible = this.stateDefinition.getPossibleStates();
        IdentityHashMap<BlockState, VoxelShape> outMap = new IdentityHashMap<>(possible.size());
        IdentityHashMap<BlockState, VoxelShape> colMap = new IdentityHashMap<>(possible.size());
        IdentityHashMap<double[][], VoxelShape> built = sharedCache != null ? sharedCache : new IdentityHashMap<>();
        for (BlockState st : possible) {
            int sk = maskShapeKey(stateKeyFor(st, shapeBits, this.customProps), this.shapeKeyMask);
            int fk = facingKeyFor(st, shapeBits);
            double[][] outBoxes = lookupChannelForState(shapes, shapeDefId, sk, fk, Msh2ShapeReader.OUTLINE);
            VoxelShape out = outBoxes != null
                ? built.computeIfAbsent(outBoxes, MarrowBlock::toVoxelShape)
                : this.outlineShape;
            VoxelShape col;
            if (!this.hasCollision) {
                col = Shapes.empty();
            } else {
                double[][] colBoxes = lookupChannelForState(shapes, shapeDefId, sk, fk, Msh2ShapeReader.COLLISION);
                col = colBoxes != null
                    ? built.computeIfAbsent(colBoxes, MarrowBlock::toVoxelShape)
                    : out;
            }
            outMap.put(st, out);
            colMap.put(st, col);
        }
        this.outlineByState = outMap;
        this.collisionByState = colMap;
    }

    private static double[][] lookupChannelForState(
        Msh2ShapeReader shapes, int defId, int stateKey, int facingKey, int channel
    ) {
        double[][] exact = shapes.lookupExact(defId, stateKey, channel);
        if (exact != null) {
            return exact;
        }
        if (facingKey >= 0 && facingKey != stateKey) {
            double[][] byFacing = shapes.lookupExact(defId, facingKey, channel);
            if (byFacing != null) {
                return byFacing;
            }
        }
        return shapes.lookupExact(defId, Msh2ShapeReader.STATE_DEFAULT, channel);
    }

    /**
     * Converts block-space {@code double[6]} boxes ({@code [minX, minY, minZ, maxX, maxY, maxZ]})
     * into a Minecraft {@link VoxelShape}. Returns {@code null} for {@code null} input and
     * {@link Shapes#empty()} for an empty or zero-volume box list.
     */
    public static VoxelShape toVoxelShape(double[][] boxes) {
        if (boxes == null) {
            return null;
        }
        if (boxes.length == 0) {
            return Shapes.empty();
        }
        if (boxes.length == 1 && boxes[0] != null && boxes[0].length >= 6) {
            double[] b = boxes[0];
            if (b[0] == 0.0 && b[1] == 0.0 && b[2] == 0.0 && b[3] == 1.0 && b[4] == 1.0 && b[5] == 1.0) {
                return Shapes.block();
            }
            return Shapes.create(b[0], b[1], b[2], b[3], b[4], b[5]);
        }
        VoxelShape acc = Shapes.empty();
        for (double[] b : boxes) {
            if (b == null || b.length < 6) {
                continue;
            }
            VoxelShape part = Shapes.create(b[0], b[1], b[2], b[3], b[4], b[5]);
            if (!part.isEmpty()) {
                acc = acc.isEmpty() ? part : Shapes.or(acc, part);
            }
        }
        return acc;
    }

    private VoxelShape outlineFor(BlockState state) {
        if (outlineByState != null && state != null) {
            VoxelShape s = outlineByState.get(state);
            if (s != null) {
                return s;
            }
        }
        return outlineShape;
    }

    private VoxelShape collisionFor(BlockState state) {
        if (collisionByState != null && state != null) {
            VoxelShape s = collisionByState.get(state);
            if (s != null) {
                return s;
            }
        }
        return collisionShape;
    }

    private VoxelShape overrideShapeFor(BlockState state) {
        VoxelShape[] ov = this.shapeOverride;
        if (ov == null) {
            return null;
        }
        if (state != null) {
            if ((stateBits & McntDefs.STATE_FACING_6) != 0) {
                int idx = state.getValue(BlockStateProperties.FACING).get2DDataValue();
                if (idx >= 0 && idx < ov.length) {
                    return ov[idx];
                }
            } else if ((stateBits & McntDefs.STATE_FACING) != 0) {
                int idx = state.getValue(BlockStateProperties.HORIZONTAL_FACING).get2DDataValue();
                if (idx >= 0 && idx < ov.length) {
                    return ov[idx];
                }
            }
        }
        return ov[Direction.NORTH.get2DDataValue()];
    }

    /** Installs a 4-facing runtime {@link VoxelShape} override (indexed by {@code Direction.get2DDataValue()}). */
    void setShapeOverride(VoxelShape[] byHorizontal2d) {
        this.shapeOverride = byHorizontal2d;
    }

    /** Clears any runtime {@link VoxelShape} override, restoring the static {@code MSH2} shape. */
    void clearShapeOverride() {
        this.shapeOverride = null;
    }

    /** Applies additive {@link McntDefs}{@code .BLK_*} policy flags after construction. */
    void applyExtraFlags(int flags) {
        this.unbreakableWhenActive = (flags & McntDefs.BLK_UNBREAKABLE_WHEN_ACTIVE) != 0;
        this.bypassSpawnProtection = (flags & McntDefs.BLK_BYPASS_SPAWN_PROTECTION) != 0;
        this.protectFromEndPlatform = (flags & McntDefs.BLK_PROTECT_FROM_END_PLATFORM) != 0;
        this.cropFlag = (flags & McntDefs.BLK_CROP) != 0;
        this.explosionImmune = (flags & McntDefs.BLK_EXPLOSION_IMMUNE) != 0;
        this.consumeUseClient = (flags & McntDefs.BLK_CONSUME_USE_CLIENT) != 0;
    }

    /** Marks this block as {@code MBX2_LIGHT_DAMPEN_FULL} (blocks all sky/block light like tinted glass). */
    void setLightDampenFull(boolean full) {
        this.lightDampenFull = full;
    }

    /** Returns {@code true} when declared with {@link McntDefs#BLK_CROP}. */
    boolean isCropFlag() {
        return cropFlag;
    }

    /** Returns {@code true} when declared with {@link McntDefs#BLK_EXPLOSION_IMMUNE}. */
    boolean isExplosionImmuneFlag() {
        return explosionImmune;
    }

    /** Returns {@code true} when declared with {@link McntDefs#BLK_CONSUME_USE_CLIENT}. */
    boolean isConsumeUseClientFlag() {
        return consumeUseClient;
    }

    /** Returns {@code true} when declared with {@link McntDefs#BLK_BYPASS_SPAWN_PROTECTION}. */
    boolean bypassesSpawnProtection() {
        return bypassSpawnProtection;
    }

    /** Returns {@code true} when declared with {@link McntDefs#BLK_PROTECT_FROM_END_PLATFORM}. */
    boolean isProtectedFromEndPlatform() {
        return protectFromEndPlatform;
    }

    private VoxelShape applyOffset(BlockState state, BlockPos pos, VoxelShape shape) {
        // Match vanilla SpeleothemBlock and BambooStalkBlock so colliding offset blocks keep
        // outline and collision aligned with their shifted model; leave non-colliding foliage
        // (such as tall grass and double plants) on their declared outline box.
        if (this.hasCollision && state.hasOffsetFunction() && pos != null && !shape.isEmpty()) {
            Vec3 off = state.getOffset(pos);
            if (off.x != 0.0 || off.y != 0.0 || off.z != 0.0) {
                return shape.move(off);
            }
        }
        return shape;
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        if (Mc264BlockExtras.hasAnyImitates()) {
            VoxelShape im = Mc264BlockExtras.resolveImitateShape(this, level, pos, ctx);
            if (im != null) return im;
        }
        if (Mc264DynamicShapes.hasAny() && this.extras != null && this.extras.hasFlag(McntDefs.MBLX_DYNAMIC_SHAPE)) {
            VoxelShape dyn = Mc264DynamicShapes.resolveOutline(level, pos);
            if (dyn != null) return dyn;
        }
        if (this.heldOutlineTag != null && matchesHeldOutline(ctx, this.heldOutlineTag)) {
            return applyOffset(state, pos, this.heldOutlineShape);
        }
        VoxelShape ov = overrideShapeFor(state);
        return applyOffset(state, pos, ov != null ? ov : outlineFor(state));
    }

    @Override
    protected VoxelShape getInteractionShape(BlockState state, BlockGetter level, BlockPos pos) {
        if (Mc264BlockExtras.hasAnyImitates()) {
            VoxelShape im = Mc264BlockExtras.resolveImitateInteractionShape(this, level, pos);
            if (im != null) return im;
        }
        if (Mc264DynamicShapes.hasAny() && this.extras != null && this.extras.hasFlag(McntDefs.MBLX_DYNAMIC_SHAPE)) {
            VoxelShape dyn = Mc264DynamicShapes.resolveRaycast(level, pos);
            if (dyn != null) return dyn;
        }
        return super.getInteractionShape(state, level, pos);
    }

    @Override
    protected VoxelShape getVisualShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        if (Mc264BlockExtras.hasAnyImitates()) {
            VoxelShape im = Mc264BlockExtras.resolveImitateVisualShape(this, level, pos, ctx);
            if (im != null) return im;
        }
        return super.getVisualShape(state, level, pos, ctx);
    }

    @Override
    protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        if (Mc264CollisionPolicy.hasAnyBlockPolicies()) {
            Mc264CollisionPolicy.Verdict v = Mc264CollisionPolicy.evaluate(level, pos, this.blockHash, ctx);
            if (v == Mc264CollisionPolicy.Verdict.PASS) return Shapes.empty();
            if (v == Mc264CollisionPolicy.Verdict.SOLID_INSET) return Mc264CollisionPolicy.insetShape();
            if (v == Mc264CollisionPolicy.Verdict.SOLID) {
                if (Mc264BlockExtras.hasAnyImitates()) {
                    VoxelShape im = Mc264BlockExtras.resolveImitateCollisionShape(this, level, pos, ctx);
                    if (im != null && !im.isEmpty()) return im;
                }
                if (Mc264DynamicShapes.hasAny() && this.extras != null && this.extras.hasFlag(McntDefs.MBLX_DYNAMIC_SHAPE)) {
                    VoxelShape dyn = Mc264DynamicShapes.resolveCollision(level, pos);
                    if (dyn != null && !dyn.isEmpty()) return dyn;
                }
                if (!this.hasCollision) return Shapes.block();
                VoxelShape ov = overrideShapeFor(state);
                VoxelShape base = ov != null ? ov : collisionFor(state);
                return base.isEmpty() ? Shapes.block() : applyOffset(state, pos, base);
            }
        }
        if (!this.hasCollision) {
            return Shapes.empty();
        }
        if (Mc264BlockExtras.hasAnyImitates()) {
            VoxelShape im = Mc264BlockExtras.resolveImitateCollisionShape(this, level, pos, ctx);
            if (im != null) return im;
        }
        if (Mc264DynamicShapes.hasAny() && this.extras != null && this.extras.hasFlag(McntDefs.MBLX_DYNAMIC_SHAPE)) {
            VoxelShape dyn = Mc264DynamicShapes.resolveCollision(level, pos);
            if (dyn != null) return dyn;
        }
        VoxelShape ov = overrideShapeFor(state);
        return applyOffset(state, pos, ov != null ? ov : collisionFor(state));
    }

    @Override
    protected VoxelShape getOcclusionShape(BlockState state) {
        if (this.extras != null && this.extras.hasFlag(McntDefs.MBLX_EMPTY_OCCLUSION)) {
            return Shapes.empty();
        }
        VoxelShape ov = overrideShapeFor(state);
        return ov != null ? ov : outlineFor(state);
    }

    @Override
    protected boolean skipRendering(BlockState state, BlockState adjacentState, Direction side) {
        if (this.extras != null && this.extras.hasFlag(McntDefs.MBLX_SKIP_SAME_NEIGHBOR)
            && adjacentState != null && adjacentState.is(this)) {
            return true;
        }
        return super.skipRendering(state, adjacentState, side);
    }

    private boolean isActiveOrOpaque(BlockState state) {
        if (state == null) {
            return false;
        }
        if ((this.stateBits & McntDefs.STATE_ACTIVE) != 0 && Boolean.TRUE.equals(state.getValue(ACTIVE))) {
            return true;
        }
        BooleanProperty oq = this.opaqueProp;
        return oq != null && Boolean.TRUE.equals(state.getValue(oq));
    }

    static final int LIGHT_CFG_BLOCKS_LIGHT = 1 << 0;
    static final int LIGHT_CFG_DAMPEN_WHEN_ACTIVE = 1 << 1;
    static final int LIGHT_CFG_PROPAGATES_SKYLIGHT = 1 << 2;
    static final int LIGHT_CFG_HAS_DAMPENING = 1 << 3;
    static final int LIGHT_CFG_DAMPENING_SHIFT = 4;
    static final int LIGHT_CFG_DAMPENING_MASK = 0xF << LIGHT_CFG_DAMPENING_SHIFT;

    /**
     * Packs {@code MBLX} and {@code MBX2} light overrides into one {@code int}
     * ({@code 0} keeps the vanilla block class default).
     */
    static int packLightConfig(McntDefs.BlockExtras ex, boolean lightDampenFull) {
        int cfg = lightDampenFull ? LIGHT_CFG_BLOCKS_LIGHT : 0;
        if (ex == null) {
            return cfg;
        }
        if (ex.blocksLight()) {
            cfg |= LIGHT_CFG_BLOCKS_LIGHT;
        }
        if (ex.hasFlag(McntDefs.MBLX_LIGHT_DAMPEN_WHEN_ACTIVE)) {
            cfg |= LIGHT_CFG_DAMPEN_WHEN_ACTIVE;
        }
        if (ex.hasFlag(McntDefs.MBLX_PROPAGATES_SKYLIGHT)) {
            cfg |= LIGHT_CFG_PROPAGATES_SKYLIGHT;
        }
        if (ex.hasLightDampening()) {
            cfg |= LIGHT_CFG_HAS_DAMPENING | ((ex.lightDampening() & 0xF) << LIGHT_CFG_DAMPENING_SHIFT);
        }
        return cfg;
    }

    /**
     * Returns the overridden {@code getLightDampening} level ({@code 0..15}), or {@code -1} to
     * delegate to {@code super.getLightDampening(state)}.
     * Shared by {@link MarrowBlock} and all {@link MarrowBlockBases} subclasses.
     */
    static int resolveLightDampening(int lightConfig, boolean activeOrOpaque) {
        if (lightConfig == 0) {
            return -1;
        }
        if ((lightConfig & LIGHT_CFG_BLOCKS_LIGHT) != 0) {
            return 15;
        }
        if ((lightConfig & LIGHT_CFG_DAMPEN_WHEN_ACTIVE) != 0) {
            if (activeOrOpaque) {
                return 15;
            }
            return (lightConfig & LIGHT_CFG_HAS_DAMPENING) != 0
                ? ((lightConfig & LIGHT_CFG_DAMPENING_MASK) >>> LIGHT_CFG_DAMPENING_SHIFT)
                : 0;
        }
        if ((lightConfig & LIGHT_CFG_HAS_DAMPENING) != 0) {
            return (lightConfig & LIGHT_CFG_DAMPENING_MASK) >>> LIGHT_CFG_DAMPENING_SHIFT;
        }
        return -1;
    }

    /**
     * Returns {@code 1} for {@code true}, {@code 0} for {@code false}, or {@code -1} to delegate
     * to {@code super.propagatesSkylightDown(state)}.
     * Shared by {@link MarrowBlock} and all {@link MarrowBlockBases} subclasses.
     *
     * <p>Checks the packed config directly rather than calling {@code getLightDampening(state)}:
     * {@code BlockStateBase.initCache()} caches {@code propagatesSkylightDown} before
     * {@code lightDampening}, and {@code BlockBehaviour.getLightDampening} reads the cached
     * {@code state.propagatesSkylightDown()} field.
     */
    static int resolvePropagatesSkylight(
        int lightConfig, boolean airLike, boolean activeOrOpaque, BlockState state
    ) {
        if ((lightConfig & LIGHT_CFG_BLOCKS_LIGHT) != 0) {
            return 0;
        }
        if ((lightConfig & LIGHT_CFG_DAMPEN_WHEN_ACTIVE) != 0 && activeOrOpaque) {
            return 0;
        }
        if ((lightConfig & LIGHT_CFG_HAS_DAMPENING) != 0
            && ((lightConfig & LIGHT_CFG_DAMPENING_MASK) >>> LIGHT_CFG_DAMPENING_SHIFT) > 0) {
            return 0;
        }
        if (airLike || (lightConfig & LIGHT_CFG_PROPAGATES_SKYLIGHT) != 0) {
            return state.getFluidState().isEmpty() ? 1 : 0;
        }
        return -1;
    }

    private static boolean isBaseActiveOrOpaque(int lightConfig, BlockState state) {
        if ((lightConfig & LIGHT_CFG_DAMPEN_WHEN_ACTIVE) == 0 || state == null) {
            return false;
        }
        Property<?> ap = state.getBlock().getStateDefinition().getProperty("active");
        if (ap instanceof BooleanProperty bp && Boolean.TRUE.equals(state.getValue(bp))) {
            return true;
        }
        Property<?> op = state.getBlock().getStateDefinition().getProperty("opaque");
        return op instanceof BooleanProperty bp && Boolean.TRUE.equals(state.getValue(bp));
    }

    /** Shared {@code getLightDampening} entry point for {@link MarrowBlockBases} subclasses. */
    static int resolveBaseLightDampening(int lightConfig, BlockState state) {
        if (lightConfig == 0) {
            return -1;
        }
        return resolveLightDampening(lightConfig, isBaseActiveOrOpaque(lightConfig, state));
    }

    /** Shared {@code propagatesSkylightDown} entry point for {@link MarrowBlockBases} subclasses. */
    static int resolveBasePropagatesSkylight(int lightConfig, BlockState state) {
        if (lightConfig == 0) {
            return -1;
        }
        return resolvePropagatesSkylight(lightConfig, false, isBaseActiveOrOpaque(lightConfig, state), state);
    }

    @Override
    protected int getLightDampening(BlockState state) {
        int cfg = packLightConfig(this.extras, this.lightDampenFull);
        boolean active = (cfg & LIGHT_CFG_DAMPEN_WHEN_ACTIVE) != 0 && isActiveOrOpaque(state);
        int ov = resolveLightDampening(cfg, active);
        return ov >= 0 ? ov : super.getLightDampening(state);
    }

    /** Returns {@code true} when this block was declared with {@link McntDefs#BLK_AIR}. */
    public boolean isAirLike() {
        return airLike;
    }

    @Override
    protected RenderShape getRenderShape(BlockState state) {
        return airLike ? RenderShape.INVISIBLE : super.getRenderShape(state);
    }

    @Override
    protected boolean propagatesSkylightDown(BlockState state) {
        int cfg = packLightConfig(this.extras, this.lightDampenFull);
        boolean active = (cfg & LIGHT_CFG_DAMPEN_WHEN_ACTIVE) != 0 && isActiveOrOpaque(state);
        int ov = resolvePropagatesSkylight(cfg, this.airLike, active, state);
        return ov >= 0 ? ov != 0 : super.propagatesSkylightDown(state);
    }

    @Override
    protected boolean isPathfindable(BlockState state, net.minecraft.world.level.pathfinder.PathComputationType type) {
        if (this.extras != null && this.extras.pathDoor() != McntDefs.PATH_DOOR_NONE) {
            int open = Mc264BlockLifecycle.pathDoorOpenState(state);
            if (open >= 0) {
                return type != net.minecraft.world.level.pathfinder.PathComputationType.WATER && open == 1;
            }
        }
        if (this.extras != null && this.extras.hasFlag(McntDefs.MBLX_NOT_PATHFINDABLE)) {
            return false;
        }
        return super.isPathfindable(state, type);
    }

    @Override
    public boolean dropFromExplosion(net.minecraft.world.level.Explosion explosion) {
        if (this.explosionImmune) {
            return false;
        }
        return super.dropFromExplosion(explosion);
    }

    @Override
    protected float getShadeBrightness(BlockState state, BlockGetter level, BlockPos pos) {
        if (airLike || (this.extras != null && this.extras.hasFlag(McntDefs.MBLX_FULL_SHADE_BRIGHTNESS))) {
            return 1.0f;
        }
        return super.getShadeBrightness(state, level, pos);
    }

    /** Marks this block type as a redstone signal source after a live {@code redstone_set} call. */
    public void markDynamicSignalSource() {
        this.dynamicSignalSource = true;
    }

    /** Marks this block type as a comparator analog output source after a live {@code comparator_set} call. */
    public void markDynamicAnalogOutput() {
        this.dynamicAnalogOutput = true;
    }

    /** Returns {@code true} once {@link #markDynamicAnalogOutput()} has been called for this block type. */
    public boolean hasDynamicAnalogOutput() {
        return this.dynamicAnalogOutput;
    }

    private int emittedSignal(BlockGetter level, BlockPos pos) {
        if (runtime == null || !(level instanceof Level lvl) || pos == null) {
            return 0;
        }
        return runtime.getEmittedRedstone(Mc264Adapter.dimensionId(lvl), pos.getX(), pos.getY(), pos.getZ());
    }

    @Override
    protected boolean isSignalSource(BlockState state) {
        BooleanProperty ce = this.canEmitProp;
        if (ce != null && state != null) {
            return Boolean.TRUE.equals(state.getValue(ce));
        }
        return signalSource || dynamicSignalSource || signalWeak != null;
    }

    @Override
    protected int getSignal(BlockState state, BlockGetter level, BlockPos pos, Direction direction) {
        if (direction == null) {
            return 0;
        }
        int outFace = direction.getOpposite().get3DDataValue();
        if (level instanceof Level lvl && pos != null && runtime != null) {
            long packed = runtime.getEmittedRedstonePacked(Mc264Adapter.dimensionId(lvl), pos.getX(), pos.getY(), pos.getZ());
            if (packed != 0L) {
                return com.marrow.hostcore.HostCallCodec.unpackRedstoneWeak(packed, outFace);
            }
        }
        if (signalWeak != null) {
            int ps = signalPropValue(state, outFace, false);
            if (ps != 0) return ps;
        }
        if (!(level instanceof Level lvl) || pos == null) {
            return 0;
        }
        return Mc264BlockExtras.hasAnyImitates()
            ? Mc264BlockExtras.resolveImitateSignal(this, lvl, pos, direction, false)
            : 0;
    }

    @Override
    protected int getDirectSignal(BlockState state, BlockGetter level, BlockPos pos, Direction direction) {
        if (direction == null) {
            return 0;
        }
        int outFace = direction.getOpposite().get3DDataValue();
        if (level instanceof Level lvl && pos != null && runtime != null) {
            long packed = runtime.getEmittedRedstonePacked(Mc264Adapter.dimensionId(lvl), pos.getX(), pos.getY(), pos.getZ());
            if (packed != 0L) {
                return com.marrow.hostcore.HostCallCodec.unpackRedstoneStrong(packed, outFace);
            }
        }
        if (signalStrong != null) {
            int ps = signalPropValue(state, outFace, true);
            if (ps != 0) return ps;
        }
        if (!(level instanceof Level lvl) || pos == null) {
            return 0;
        }
        return Mc264BlockExtras.hasAnyImitates()
            ? Mc264BlockExtras.resolveImitateSignal(this, lvl, pos, direction, true)
            : 0;
    }

    @Override
    protected int ownSignal(BlockState state, BlockGetter level, BlockPos pos) {
        int sig = emittedSignal(level, pos);
        if (sig != 0) return sig;
        if (signalWeak != null) {
            int ps = signalPropOwnMax(state);
            if (ps != 0) return ps;
        }
        if (Mc264BlockExtras.hasAnyImitates() && level instanceof Level lvl) {
            return Mc264BlockExtras.resolveImitateOwnSignal(this, lvl, pos);
        }
        return 0;
    }

    /**
     * Binds (or clears when {@code def == null}) a declarative {@code MEXT}/{@code MBSP}
     * state-property sided weak/strong redstone signal table on this block. Marks
     * {@link #isSignalSource} {@code true} automatically when valid; warns and ignores on missing
     * property or mismatched row count.
     */
    void configureSignalProp(
        String blockId,
        com.marrow.hostcore.McntExtDir.BlockSignalPropDef def,
        HostCoreRuntime rt
    ) {
        if (def == null) {
            this.signalProp = null;
            this.signalBoundProp = null;
            this.signalWeak = null;
            this.signalStrong = null;
            this.signalStrongLocalMask = 0;
            return;
        }
        Property<?> prop = this.getStateDefinition().getProperty(def.propName());
        if (prop == null) {
            if (rt != null && rt.diagnostics() != null) {
                rt.diagnostics().warn("MBSP_PROP",
                    "Block '" + blockId + "' has no state property '" + def.propName() + "' for MBSP signal table");
            }
            return;
        }
        byte[] weak = def.weak();
        byte[] strong = def.strong();
        int valCount = prop.getPossibleValues().size();
        int expected = valCount * 6;
        if (weak.length != expected || (strong.length != 0 && strong.length != expected)) {
            if (rt != null && rt.diagnostics() != null) {
                rt.diagnostics().warn("MBSP_LEN",
                    "Block '" + blockId + "' MBSP table for '" + def.propName() + "' has " + (weak.length / 6)
                        + " rows (strong " + strong.length + " B), expected " + valCount + "; ignoring");
            }
            return;
        }
        BoundProp matched = null;
        for (BoundProp bp : customProps) {
            if (bp.property == prop) {
                matched = bp;
                break;
            }
        }
        int strongMask = 0;
        for (int i = 0; i < strong.length; i++) {
            if ((strong[i] & 0x0F) != 0) {
                strongMask |= 1 << (i % 6);
            }
        }
        this.signalProp = prop;
        this.signalBoundProp = matched;
        this.signalWeak = weak;
        this.signalStrong = strongMask != 0 ? strong : null;
        this.signalStrongLocalMask = strongMask;
        this.dynamicSignalSource = true;
    }

    /** Returns {@code true} when a valid {@code MEXT}/{@code MBSP} signal table is bound. */
    boolean hasSignalProp() {
        return signalWeak != null;
    }

    /** Returns {@code true} when any entry in the bound {@code MBSP} table emits strong power. */
    boolean hasStrongSignalProp() {
        return signalStrongLocalMask != 0;
    }

    /** Maps a world outward face ({@code 0..5}) to the north-oriented local face for {@code facing}. */
    static int unrotateFaceToNorth(int worldFace, int facing) {
        if (worldFace < 0 || worldFace > 5 || facing < 0 || facing > 5) {
            return worldFace;
        }
        return UNROTATE_TO_NORTH[facing][worldFace];
    }

    private static int resolveSignalFacing(BlockState state) {
        if (state != null) {
            if (state.hasProperty(BlockStateProperties.FACING)) {
                return state.getValue(BlockStateProperties.FACING).get3DDataValue();
            }
            if (state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
                return state.getValue(BlockStateProperties.HORIZONTAL_FACING).get3DDataValue();
            }
        }
        return Direction.NORTH.get3DDataValue();
    }

    private static int resolveTablePropIndex(Property<?> prop, BoundProp bp, BlockState state) {
        if (prop instanceof BooleanProperty boolProp) {
            return state.getValue(boolProp).booleanValue() ? 1 : 0;
        }
        if (bp != null && bp.kind != McntDefs.PROP_DIR) {
            return bp.indexOf(state);
        }
        return comparatorInternalIndex(prop, state);
    }

    /** Zero-allocation lookup of the {@code MEXT}/{@code MBSP} weak or strong signal on world outward {@code outFace}. */
    int signalPropValue(BlockState state, int outFace, boolean strong) {
        byte[] table = strong ? this.signalStrong : this.signalWeak;
        Property<?> prop = this.signalProp;
        if (table == null || prop == null || state == null || outFace < 0 || outFace > 5 || !state.hasProperty(prop)) {
            return 0;
        }
        int idx = resolveTablePropIndex(prop, this.signalBoundProp, state);
        int base = idx * 6;
        if (idx < 0 || base + 6 > table.length) {
            return 0;
        }
        int localFace = unrotateFaceToNorth(outFace, resolveSignalFacing(state));
        return table[base + localFace] & 0x0F;
    }

    /** Zero-allocation max of weak and strong {@code MEXT}/{@code MBSP} signals across all 6 faces for {@code state}. */
    int signalPropOwnMax(BlockState state) {
        byte[] weak = this.signalWeak;
        Property<?> prop = this.signalProp;
        if (weak == null || prop == null || state == null || !state.hasProperty(prop)) {
            return 0;
        }
        int idx = resolveTablePropIndex(prop, this.signalBoundProp, state);
        int base = idx * 6;
        if (idx < 0 || base + 6 > weak.length) {
            return 0;
        }
        byte[] strong = this.signalStrong;
        int max = 0;
        for (int f = 0; f < 6; f++) {
            int w = weak[base + f] & 0x0F;
            if (w > max) max = w;
            if (strong != null && base + f < strong.length) {
                int s = strong[base + f] & 0x0F;
                if (s > max) max = s;
            }
        }
        return max;
    }

    /**
     * Resolves the server-side redstone signal for {@code (state, dim, x, y, z, outFace, strong)}:
     * a non-zero {@code emittedRedstone} entry wins; otherwise falls back to {@link #signalPropValue}.
     */
    int resolveRedstoneSignal(BlockState state, int dim, int x, int y, int z, int outFace, boolean strong) {
        if (runtime != null) {
            long packed = runtime.getEmittedRedstonePacked(dim, x, y, z);
            if (packed != 0L) {
                return strong
                    ? com.marrow.hostcore.HostCallCodec.unpackRedstoneStrong(packed, outFace)
                    : com.marrow.hostcore.HostCallCodec.unpackRedstoneWeak(packed, outFace);
            }
        }
        return signalPropValue(state, outFace, strong);
    }

    /** Bitmask of world outward faces ({@code 0..5}) that can emit strong {@code MBSP} power for {@code state}'s facing. */
    int strongWorldFaceMask(BlockState state) {
        int localMask = this.signalStrongLocalMask;
        if (localMask == 0) {
            return 0;
        }
        int facing = resolveSignalFacing(state);
        if (facing == Direction.NORTH.get3DDataValue()) {
            return localMask;
        }
        int out = 0;
        for (int wf = 0; wf < 6; wf++) {
            if ((localMask & (1 << UNROTATE_TO_NORTH[facing][wf])) != 0) {
                out |= 1 << wf;
            }
        }
        return out;
    }

    private void notifyStrongFaceMask(Level level, BlockPos pos, int worldFaceMask) {
        if (worldFaceMask == 0) {
            return;
        }
        for (Direction dir : Direction.values()) {
            if ((worldFaceMask & (1 << dir.get3DDataValue())) != 0) {
                BlockPos nb = pos.relative(dir);
                if (level.hasChunk(nb.getX() >> 4, nb.getZ() >> 4)) {
                    level.updateNeighborsAt(nb, this, null);
                }
            }
        }
    }

    /**
     * Binds (or clears when {@code def == null}) a declarative {@code MEXT}/{@code MBCP}
     * state-property comparator signal table on this block. Marks {@link #hasAnalogOutputSignal}
     * {@code true} automatically when valid; warns and ignores on missing property or mismatched
     * value count.
     */
    void configureComparatorProp(
        String blockId,
        com.marrow.hostcore.McntExtDir.BlockComparatorPropDef def,
        HostCoreRuntime rt
    ) {
        if (def == null) {
            this.comparatorProp = null;
            this.comparatorBoundProp = null;
            this.comparatorLevels = null;
            return;
        }
        Property<?> prop = this.getStateDefinition().getProperty(def.propName());
        if (prop == null) {
            if (rt != null && rt.diagnostics() != null) {
                rt.diagnostics().warn("MBCP_PROP",
                    "Block '" + blockId + "' has no state property '" + def.propName() + "' for MBCP comparator table");
            }
            return;
        }
        byte[] levels = def.levels();
        int valCount = prop.getPossibleValues().size();
        if (levels.length != valCount) {
            if (rt != null && rt.diagnostics() != null) {
                rt.diagnostics().warn("MBCP_LEN",
                    "Block '" + blockId + "' MBCP table for '" + def.propName() + "' has " + levels.length
                        + " levels, expected " + valCount + "; ignoring");
            }
            return;
        }
        BoundProp matched = null;
        for (BoundProp bp : customProps) {
            if (bp.property == prop) {
                matched = bp;
                break;
            }
        }
        this.comparatorProp = prop;
        this.comparatorBoundProp = matched;
        this.comparatorLevels = levels;
        this.dynamicAnalogOutput = true;
    }

    /** Returns {@code true} when a valid {@code MEXT}/{@code MBCP} comparator table is bound. */
    boolean hasComparatorProp() {
        return comparatorLevels != null;
    }

    private static <T extends Comparable<T>> int comparatorInternalIndex(Property<T> prop, BlockState state) {
        return prop.getInternalIndex(state.getValue(prop));
    }

    /** Zero-allocation lookup of the {@code MEXT}/{@code MBCP} comparator level for {@code state}. */
    int comparatorPropSignal(BlockState state) {
        byte[] levels = this.comparatorLevels;
        Property<?> prop = this.comparatorProp;
        if (levels == null || prop == null || state == null || !state.hasProperty(prop)) {
            return 0;
        }
        int idx;
        BoundProp bp = this.comparatorBoundProp;
        if (prop instanceof BooleanProperty boolProp) {
            idx = state.getValue(boolProp).booleanValue() ? 1 : 0;
        } else if (bp != null && bp.kind != McntDefs.PROP_DIR) {
            idx = bp.indexOf(state);
        } else {
            idx = comparatorInternalIndex(prop, state);
        }
        if (idx < 0 || idx >= levels.length) {
            return 0;
        }
        return levels[idx] & 0x0F;
    }

    /**
     * Resolves the server-side comparator output for {@code (state, dim, x, y, z)}: an explicit
     * non-zero {@code WorldWrite.comparator_set} override ({@code 1..15}) wins; otherwise falls
     * back to {@link #comparatorPropSignal(BlockState)} ({@code 0} when unbound).
     */
    int resolveAnalogOutputSignal(BlockState state, int dim, int x, int y, int z) {
        if (runtime != null && runtime.hasEmittedComparator()) {
            int override = runtime.getEmittedComparator(dim, x, y, z);
            if (override > 0) {
                return Math.min(15, override);
            }
        }
        return comparatorPropSignal(state);
    }

    @Override
    protected boolean hasAnalogOutputSignal(BlockState state) {
        return dynamicAnalogOutput || comparatorLevels != null;
    }

    @Override
    protected int getAnalogOutputSignal(BlockState state, Level level, BlockPos pos, Direction direction) {
        if (runtime != null && runtime.hasEmittedComparator() && level != null && !level.isClientSide() && pos != null) {
            int override = runtime.getEmittedComparator(Mc264Adapter.dimensionId(level), pos.getX(), pos.getY(), pos.getZ());
            if (override > 0) {
                return Math.min(15, override);
            }
        }
        return comparatorPropSignal(state);
    }

    @Override
    protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean movedByPiston) {
        super.onPlace(state, level, pos, oldState, movedByPiston);
        if (signalStrongLocalMask != 0 && !level.isClientSide() && (oldState == null || !oldState.equals(state))) {
            int mask = strongWorldFaceMask(state);
            if (oldState != null && oldState.is(this)) {
                mask |= strongWorldFaceMask(oldState);
            }
            notifyStrongFaceMask(level, pos, mask);
        }
        if (runtime != null && !level.isClientSide()) {
            int dim = Mc264Adapter.dimensionId(level);
            if (runtime.isWorldReadActive()) {
                runtime.publishRedstoneSignalIfChanged(
                    dim,
                    pos.getX(), pos.getY(), pos.getZ(),
                    level.getBestOwnOrNeighbourSignal(pos)
                );
            }
            // Emit EV_BLOCK_PLACE for non-player placements (/setblock, /fill, /clone, structures,
            // pistons, WorldWrite.set_block); MarrowBlockItem.place fires setPlacedBy with the real placer.
            if ((oldState == null || !oldState.is(this))
                && !MarrowBlockItem.isInsideBlockItemPlace()
                && !Mc264Adapter.isCapturingBlockItemPlace()
                && !runtime.isInBlockPlaceRollback()) {
                // LevelChunk.setBlockState invokes onPlace before markUnsaved/onLevelChunkBlockChanged.
                Mc264Adapter.markServerSectionDirty(level, pos);
                runtime.onBlockEvent(
                    false,
                    false,
                    HostAbi.EV_BLOCK_PLACE,
                    0L,
                    dim,
                    pos.getX(), pos.getY(), pos.getZ(),
                    resolveStateFacing(state),
                    state != null ? state : this,
                    0,
                    false,
                    ItemStack.EMPTY,
                    0
                );
            }
        }
    }

    /** Resolves block facing without consuming {@link MarrowBlockItem}'s pending clicked face. */
    static int resolveStateFacing(BlockState state) {
        if (state != null) {
            if (state.hasProperty(BlockStateProperties.FACING)) {
                return state.getValue(BlockStateProperties.FACING).get3DDataValue();
            }
            if (state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
                return state.getValue(BlockStateProperties.HORIZONTAL_FACING).get3DDataValue();
            }
        }
        return 0;
    }

    /** Resolves the clicked face captured by {@link MarrowBlockItem#place}, falling back to block facing. */
    static int resolvePlacedFace(BlockState state) {
        int pending = MarrowBlockItem.consumePendingClickedFace();
        if (pending >= 0 && pending <= 5) {
            return pending;
        }
        return resolveStateFacing(state);
    }

    @Override
    protected InteractionResult useWithoutItem(
        BlockState state,
        Level level,
        BlockPos pos,
        Player player,
        BlockHitResult hit
    ) {
        if (runtime == null) {
            return InteractionResult.PASS;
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
                state != null ? state : this,
                0,
                player != null && player.isShiftKeyDown(),
                ItemStack.EMPTY,
                flags
            );
        } finally {
            if (!level.isClientSide()) {
                runtime.popEventHit(prevHit);
            }
        }
        if ((rc & INTERACT_CANCEL_MASK) != 0) {
            if (!level.isClientSide()) {
                Mc264Adapter.noteBlockInteractCancelled();
                if (player != null) {
                    runtime.recordSuppressedOffhandUse(player.getId(), level.getGameTime());
                }
            }
            return level.isClientSide() ? InteractionResult.SUCCESS : InteractionResult.SUCCESS_SERVER;
        }
        if (level.isClientSide() && consumeUseClient) {
            return InteractionResult.SUCCESS;
        }
        return InteractionResult.PASS;
    }

    @Override
    protected InteractionResult useItemOn(
        ItemStack stack,
        BlockState state,
        Level level,
        BlockPos pos,
        Player player,
        InteractionHand hand,
        BlockHitResult hit
    ) {
        if (stack == null || stack.isEmpty()) {
            return InteractionResult.TRY_WITH_EMPTY_HAND;
        }
        if (runtime == null) {
            return InteractionResult.PASS;
        }
        int handOrdinal = hand.ordinal();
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
                state != null ? state : this,
                handOrdinal,
                player != null && player.isShiftKeyDown(),
                stack,
                flags
            );
        } finally {
            if (!level.isClientSide()) {
                runtime.popEventHit(prevHit);
            }
        }
        if ((rc & INTERACT_CANCEL_MASK) != 0) {
            if (!level.isClientSide()) {
                Mc264Adapter.noteBlockInteractCancelled();
                if (player != null) {
                    long gt = level.getGameTime();
                    runtime.recordHandledItemUseOn(player.getId(), handOrdinal, gt);
                    if (hand == InteractionHand.MAIN_HAND) {
                        runtime.recordSuppressedOffhandUse(player.getId(), gt);
                    }
                }
            }
            return level.isClientSide() ? InteractionResult.SUCCESS : InteractionResult.SUCCESS_SERVER;
        }
        if (level.isClientSide() && consumeUseClient) {
            return InteractionResult.SUCCESS;
        }
        return InteractionResult.PASS;
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        int face = resolvePlacedFace(state);
        if (runtime == null) {
            return;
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
            state != null ? state : this,
            0,
            placer != null && placer.isShiftKeyDown(),
            (!clientSide && runtime.isInHostCall() && stack != null && !stack.isEmpty()) ? stack.copy() : stack,
            flags
        );
        if (!clientSide && HostCoreRuntime.isEventCancelled(rc)) {
            Mc264Adapter.markBlockItemPlaceCancelled(level, pos, actorId);
        }
    }

    /**
     * Clears per-position host state when a cancelled {@link HostAbi#EV_BLOCK_PLACE} restores the
     * previous block with {@link Mc264Adapter#BLOCK_PLACE_ROLLBACK_FLAGS} (which skips
     * {@link #affectNeighborsAfterRemoval} and must not emit {@link HostAbi#EV_BLOCK_BREAK}).
     */
    void clearHostStateOnRollback(ServerLevel level, BlockPos pos) {
        if (runtime == null || level == null || pos == null) {
            return;
        }
        int dim = Mc264Adapter.dimensionId(level);
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        boolean hadEmittedRedstone = runtime.setEmittedRedstoneSided(dim, x, y, z, 0L) != 0L;
        runtime.setEmittedComparator(dim, x, y, z, 0);
        runtime.setPosMiningOverride(dim, x, y, z, null);
        Mc264BlockExtras.clearImitate(level, dim, pos);
        Mc264CollisionPolicy.clearPos(level, dim, pos);
        Mc264Adapter.onMarrowBlockRemoved(level, pos);
        if (runtime.isWorldReadActive()) {
            if (hadEmittedRedstone) {
                runtime.publishRedstoneSignal(dim, x, y, z, 0);
            } else {
                runtime.publishRedstoneSignalIfChanged(dim, x, y, z, 0);
            }
        }
    }

    @Override
    public BlockState playerWillDestroy(Level level, BlockPos pos, BlockState state, Player player) {
        if (runtime != null) {
            if (!level.isClientSide() && pos != null) {
                Mc264Adapter.flushPublishedContainerAt(level, pos);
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
                state != null ? state : this,
                0,
                player != null && player.isShiftKeyDown(),
                player != null ? player.getMainHandItem() : ItemStack.EMPTY,
                flags
            );
        }
        return super.playerWillDestroy(level, pos, state, player);
    }

    @Override
    public void playerDestroy(
        ServerLevel level,
        ServerPlayer player,
        BlockPos pos,
        BlockState state,
        BlockEntity blockEntity,
        ItemStack tool
    ) {
        if (runtime != null && pos != null
            && runtime.shouldSuppressPlayerDestroyDrops(
                level, WorldEventGate.packBlockPos(pos.getX(), pos.getY(), pos.getZ()))) {
            if (player != null) {
                player.awardStat(Stats.BLOCK_MINED.get(this));
                player.causeFoodExhaustion(0.005f);
            }
            return;
        }
        super.playerDestroy(level, player, pos, state, blockEntity, tool);
    }

    @Override
    protected void affectNeighborsAfterRemoval(BlockState state, ServerLevel level, BlockPos pos, boolean movedByPiston) {
        super.affectNeighborsAfterRemoval(state, level, pos, movedByPiston);
        if (runtime != null) {
            int dim = Mc264Adapter.dimensionId(level);
            boolean hadEmittedRedstone =
                runtime.setEmittedRedstoneSided(dim, pos.getX(), pos.getY(), pos.getZ(), 0L) != 0L;
            if (hadEmittedRedstone) {
                level.updateNeighborsAt(pos, this, null);
                for (Direction dir : Direction.values()) {
                    BlockPos nb = pos.relative(dir);
                    if (level.hasChunk(nb.getX() >> 4, nb.getZ() >> 4)) {
                        level.updateNeighborsAt(nb, this, null);
                    }
                }
            } else if (!movedByPiston && signalStrongLocalMask != 0) {
                notifyStrongFaceMask(level, pos, strongWorldFaceMask(state));
            }
            if (runtime.setEmittedComparator(dim, pos.getX(), pos.getY(), pos.getZ(), 0) != 0
                || comparatorLevels != null) {
                level.updateNeighbourForOutputSignal(pos, this);
            }
            runtime.setPosMiningOverride(dim, pos.getX(), pos.getY(), pos.getZ(), null);
            Mc264BlockExtras.clearImitate(level, dim, pos);
            Mc264CollisionPolicy.clearPos(level, dim, pos);
            Mc264Adapter.onMarrowBlockRemoved(level, pos);
            if (runtime.isWorldReadActive()) {
                if (hadEmittedRedstone) {
                    runtime.publishRedstoneSignal(dim, pos.getX(), pos.getY(), pos.getZ(), 0);
                } else {
                    runtime.publishRedstoneSignalIfChanged(dim, pos.getX(), pos.getY(), pos.getZ(), 0);
                }
            }
            // LevelChunk.setBlockState invokes affectNeighborsAfterRemoval before markUnsaved.
            Mc264Adapter.markServerSectionDirty(level, pos);
            if (!runtime.isInBlockPlaceRollback() && !runtime.isInBlockRelocating()) {
                runtime.onBlockEvent(
                    false,
                    true,
                    HostAbi.EV_BLOCK_BREAK,
                    0L,
                    dim,
                    pos.getX(), pos.getY(), pos.getZ(),
                    0,
                    state != null ? state : this,
                    0,
                    false,
                    ItemStack.EMPTY
                );
                Mc264Adapter.onPassiveBlockBreakCommitted(
                    level, pos, state != null ? state : defaultBlockState()
                );
            }
        }
    }

    @Override
    protected void neighborChanged(
        BlockState state,
        Level level,
        BlockPos pos,
        Block neighborBlock,
        Orientation orientation,
        boolean movedByPiston
    ) {
        super.neighborChanged(state, level, pos, neighborBlock, orientation, movedByPiston);
        if (runtime != null && !level.isClientSide()) {
            int dim = Mc264Adapter.dimensionId(level);
            int neighborSig = level.getBestNeighborSignal(pos);
            if (runtime.isWorldReadActive()) {
                runtime.publishRedstoneSignalIfChanged(
                    dim, pos.getX(), pos.getY(), pos.getZ(), level.getBestOwnOrNeighbourSignal(pos)
                );
            }
            if (this.extras.hasFlag(McntDefs.MBLX_NEIGHBOR_EVENT) && level instanceof ServerLevel && runtime.hasActiveExtHooks()) {
                runtime.invokeBlockEvent(
                    HostCallCodec.BEV_NEIGHBOR_CHANGED, 255, 0, neighborSig & 0x0F, 0,
                    dim, pos.getX(), pos.getY(), pos.getZ(),
                    pos.getX(), pos.getY(), pos.getZ(),
                    this.defId, Block.getId(state), this.blockHash,
                    0L, 0L, 0, 0
                );
            }
            runtime.onBlockEvent(
                false,
                false,
                HostAbi.EV_NEIGHBOR_CHANGED,
                0L,
                dim,
                WorldEventGate.packBlockPos(pos.getX(), pos.getY(), pos.getZ()),
                0,
                this.wireDefId,
                neighborSig & 0x0F,
                0,
                false,
                ItemStack.EMPTY
            );
        }
    }

    boolean checkBonemealTarget(LevelReader level, BlockPos pos, BlockState state, BonemealSource src) {
        if (!extras.hasFlag(McntDefs.MBLX_BONEMEALABLE)) return false;
        if (runtime != null && level instanceof ServerLevel sl) {
            HostCallCodec.BlockEventReply rep = runtime.invokeBlockEvent(
                HostCallCodec.BEV_BONEMEAL_CHECK, 255, 0, src != null ? src.ordinal() : 0, 0,
                Mc264Adapter.dimensionId(sl), pos.getX(), pos.getY(), pos.getZ(),
                pos.getX(), pos.getY(), pos.getZ(),
                this.defId, Block.getId(state), this.blockHash, 0L, 0L, 0, 0
            );
            return !rep.cancelled();
        }
        return true;
    }

    void applyBonemealEvent(ServerLevel level, BlockPos pos, BlockState state, BonemealSource src) {
        if (runtime == null || !extras.hasFlag(McntDefs.MBLX_BONEMEALABLE)) return;
        runtime.invokeBlockEvent(
            HostCallCodec.BEV_BONEMEAL_APPLY, 255, 0, src != null ? src.ordinal() : 0, 0,
            Mc264Adapter.dimensionId(level), pos.getX(), pos.getY(), pos.getZ(),
            pos.getX(), pos.getY(), pos.getZ(),
            this.defId, Block.getId(state), this.blockHash, 0L, 0L, 0, 0
        );
    }

    @Override
    protected void tick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        if (runtime == null || !runtime.hasActiveBlockEvent()) return;
        runtime.invokeBlockEvent(
            HostCallCodec.BEV_SCHEDULED_TICK, 255, 0, 0, 0,
            Mc264Adapter.dimensionId(level), pos.getX(), pos.getY(), pos.getZ(),
            pos.getX(), pos.getY(), pos.getZ(),
            this.defId, Block.getId(state), this.blockHash, 0L, 0L, 0, 0
        );
    }

    @Override
    protected void randomTick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
        if (runtime == null || !extras.hasFlag(McntDefs.MBLX_RANDOM_TICKS)) return;
        runtime.invokeBlockEvent(
            HostCallCodec.BEV_RANDOM_TICK, 255, 0, 0, 0,
            Mc264Adapter.dimensionId(level), pos.getX(), pos.getY(), pos.getZ(),
            pos.getX(), pos.getY(), pos.getZ(),
            this.defId, Block.getId(state), this.blockHash, 0L, 0L, 0, 0
        );
    }

    @Override
    public void stepOn(Level level, BlockPos pos, BlockState state, Entity entity) {
        super.stepOn(level, pos, state, entity);
        if (runtime != null && entity != null && extras.hasFlag(McntDefs.MBLX_STEP_ON_EVENT)
            && level instanceof ServerLevel sl) {
            runtime.invokeBlockEvent(
                HostCallCodec.BEV_STEP_ON, 255, 0, 0, Mc264CraftBlockOps.entityFlags(entity),
                Mc264Adapter.dimensionId(sl), pos.getX(), pos.getY(), pos.getZ(),
                pos.getX(), pos.getY(), pos.getZ(),
                this.defId, Block.getId(state), this.blockHash,
                Mc264Adapter.liveEntityId(entity.getId()), 0L, 0, 0
            );
        }
    }

    @Override
    public void animateTick(BlockState state, Level level, BlockPos pos, RandomSource random) {
        super.animateTick(state, level, pos, random);
        HostCoreRuntime rt = this.runtime;
        if (rt == null || !isAnimParticleEnabled(rt)) {
            return;
        }
        Mc264BlockLifecycle.onAnimateTick(rt, this.blockHash, state, level, pos, random);
    }

    /** Returns the cached per-block {@code MBAP} enabled flag, refreshing only when the host epoch changes. */
    boolean isAnimParticleEnabled(HostCoreRuntime rt) {
        if (rt == null) {
            return true;
        }
        long epoch = rt.blockAnimParticleEpoch();
        if (epoch != this.animParticleEpoch) {
            this.animParticleEnabled = rt.isBlockAnimParticleEnabled(this.blockHash);
            this.animParticleEpoch = epoch;
        }
        return this.animParticleEnabled;
    }

    @Override
    public void fallOn(Level level, BlockState state, BlockPos pos, Entity entity, double fallDistance) {
        McntDefs.BlockExtras ex = this.extras;
        if (runtime != null && entity != null && ex.hasFlag(McntDefs.MBLX_FALL_ON_EVENT)
            && level instanceof ServerLevel sl) {
            double clamped = Double.isFinite(fallDistance) && fallDistance > 0.0 ? fallDistance : 0.0;
            int fallMilli = (int) Math.clamp(Math.round(clamped * 1000.0), 0L, Integer.MAX_VALUE);
            double vy = entity.getDeltaMovement() != null ? entity.getDeltaMovement().y : 0.0;
            int velYMilli = Double.isFinite(vy)
                ? Math.clamp(Math.round(vy * 1000.0), Integer.MIN_VALUE, Integer.MAX_VALUE)
                : 0;
            int fallBits = Float.floatToRawIntBits((float) clamped);
            HostCallCodec.BlockEventReply rep = runtime.invokeBlockEvent(
                HostCallCodec.BEV_FALL_ON, 255, 0, 0, Mc264CraftBlockOps.entityFlags(entity),
                Mc264Adapter.dimensionId(sl), pos.getX(), pos.getY(), pos.getZ(),
                fallMilli, velYMilli, fallBits,
                this.defId, Block.getId(state), this.blockHash,
                Mc264Adapter.liveEntityId(entity.getId()), 0L, 0, 0
            );
            if (rep.hasFallDist()) {
                fallDistance = rep.damage() / 1000.0;
                entity.fallDistance = fallDistance;
            }
            if (rep.cancelled()) {
                if (rep.hasFallDist() && fallDistance > 0.0) {
                    Mc264BlockLifecycle.preserveFallDistance(entity, fallDistance);
                }
                return;
            }
        }
        if (ex.fallDamageMult() != 1.0f && entity != null) {
            if (ex.hasFlag(McntDefs.MBLX_BOUNCE_SUPPRESS_FALL) && entity.isSuppressingBounce()) {
                super.fallOn(level, state, pos, entity, fallDistance);
                return;
            }
            entity.causeFallDamage(fallDistance, ex.fallDamageMult(), entity.damageSources().fall());
            return;
        }
        super.fallOn(level, state, pos, entity, fallDistance);
    }

    @Override
    @SuppressWarnings("deprecation")
    protected boolean canSurvive(BlockState state, LevelReader level, BlockPos pos) {
        int rule = this.extras.supportRule();
        if (rule == McntDefs.SUPPORT_NONE) return super.canSurvive(state, level, pos);
        return switch (rule) {
            case McntDefs.SUPPORT_SOLID_BELOW -> level.getBlockState(pos.below()).isSolid();
            case McntDefs.SUPPORT_STURDY_BELOW -> level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), Direction.UP);
            case McntDefs.SUPPORT_TAG_BELOW -> {
                TagKey<Block> tk = this.supportTagKey;
                yield tk != null && level.getBlockState(pos.below()).is(tk, s -> true);
            }
            case McntDefs.SUPPORT_BLOCK_ABOVE -> !level.getBlockState(pos.above()).isAir();
            case McntDefs.SUPPORT_TAG_ABOVE -> {
                TagKey<Block> tk = this.supportTagKey;
                yield tk != null && level.getBlockState(pos.above()).is(tk, s -> true);
            }
            default -> true;
        };
    }

    @Override
    protected BlockState updateShape(
        BlockState state, LevelReader level, ScheduledTickAccess ticks, BlockPos pos,
        Direction direction, BlockPos neighborPos, BlockState neighborState, RandomSource random
    ) {
        if (this.extras.supportRule() != McntDefs.SUPPORT_NONE && !state.canSurvive(level, pos)) {
            return Blocks.AIR.defaultBlockState();
        }
        return super.updateShape(state, level, ticks, pos, direction, neighborPos, neighborState, random);
    }

    @Override
    protected void entityInside(
        BlockState state, Level level, BlockPos pos, Entity entity,
        net.minecraft.world.entity.InsideBlockEffectApplier applier, boolean intersects
    ) {
        super.entityInside(state, level, pos, entity, applier, intersects);
        if (this.stuckSpeed != null && entity != null) {
            entity.makeStuckInBlock(state, this.stuckSpeed);
        }
        fireEntityInside(
            this.runtime, this.defId, this.blockHash,
            this.extras.hasFlag(McntDefs.MBLX_ENTITY_INSIDE_EVENT),
            state, level, pos, entity
        );
    }

    /**
     * Dispatches {@link HostCallCodec#BEV_ENTITY_INSIDE} on the server when {@code enabled}
     * ({@link McntDefs#MBLX_ENTITY_INSIDE_EVENT}) is set and an extended-hook mod is active.
     * Shared by {@link MarrowBlock} and all {@link MarrowBlockBases} subclasses.
     */
    static void fireEntityInside(
        HostCoreRuntime runtime,
        int defId,
        long blockHash,
        boolean enabled,
        BlockState state,
        Level level,
        BlockPos pos,
        Entity entity
    ) {
        if (enabled && runtime != null && entity != null
            && level instanceof ServerLevel sl && runtime.hasActiveExtHooks()) {
            runtime.invokeBlockEvent(
                HostCallCodec.BEV_ENTITY_INSIDE, 255, 0, 0, Mc264CraftBlockOps.entityFlags(entity),
                Mc264Adapter.dimensionId(sl), pos.getX(), pos.getY(), pos.getZ(),
                pos.getX(), pos.getY(), pos.getZ(),
                defId, Block.getId(state), blockHash,
                Mc264Adapter.liveEntityId(entity.getId()), 0L, 0, 0
            );
        }
    }

    @Override
    protected void onProjectileHit(
        Level level, BlockState state, net.minecraft.world.phys.BlockHitResult hit,
        net.minecraft.world.entity.projectile.Projectile projectile
    ) {
        super.onProjectileHit(level, state, hit, projectile);
        if (!(level instanceof ServerLevel sl) || hit == null) return;
        BlockPos pos = hit.getBlockPos();
        if (this.extras.hasFlag(McntDefs.MBLX_PROJECTILE_RELIGHT)) {
            Mc264BlockExtras.tryProjectileRelight(sl, pos, state, projectile);
        }
        if (runtime != null && this.extras.hasFlag(McntDefs.MBLX_PROJECTILE_HIT_EVENT) && runtime.hasActiveExtHooks()) {
            runtime.invokeBlockEvent(
                HostCallCodec.BEV_PROJECTILE_HIT, hit.getDirection().get3DDataValue(), 0, 0,
                Mc264CraftBlockOps.entityFlags(projectile),
                Mc264Adapter.dimensionId(sl), pos.getX(), pos.getY(), pos.getZ(),
                pos.getX(), pos.getY(), pos.getZ(),
                this.defId, Block.getId(state), this.blockHash,
                projectile != null ? Mc264Adapter.liveEntityId(projectile.getId()) : 0L,
                0L, 0, 0
            );
        }
    }

    /** Returns the declared 0-based index of {@code prop} on {@code state} if it is a custom {@code MBSP} property, else {@code -1}. */
    int customPropIndex(Property<?> prop, BlockState state) {
        for (BoundProp bp : customProps) {
            if (bp.property == prop) {
                return bp.indexOf(state);
            }
        }
        return -1;
    }

    @Override
    protected ItemStack getCloneItemStack(LevelReader level, BlockPos pos, BlockState state, boolean includeData) {
        ItemStack posPick = Mc264ServerPolicy.resolveBlockPickItem(level, pos);
        if (posPick != null) return posPick;
        ItemStack imitated = Mc264BlockExtras.resolveImitateClone(level, pos, includeData);
        if (imitated != null && !imitated.isEmpty()) return imitated;
        if (Mc264DynamicShapes.hasAny()) {
            ItemStack dynPick = Mc264DynamicShapes.resolveCloneItem(level, pos);
            if (dynPick != null && !dynPick.isEmpty()) return dynPick;
        }
        ItemStack stateClone = Mc264CraftBlockOps.resolveStateCloneItem(this, state);
        if (stateClone != null) return stateClone;
        long ch = this.extras.cloneItemHash();
        if (ch != 0L) {
            ItemStack cloned = Mc264CraftBlockOps.resolveCloneItem(ch);
            if (cloned != null) return cloned;
        }
        return super.getCloneItemStack(level, pos, state, includeData);
    }

    @Override
    protected float getDestroyProgress(BlockState state, Player player, BlockGetter level, BlockPos pos) {
        if (unbreakableWhenActive && (stateBits & McntDefs.STATE_ACTIVE) != 0
            && state != null && state.getValue(ACTIVE)) {
            return 0.0f;
        }
        float base = Mc264BlockExtras.applyImitateDestroyProgress(
            level, pos, player, super.getDestroyProgress(state, player, level, pos));
        return Mc264CraftBlockOps.computeDestroyProgress(runtime, this.blockHash, state, player, level, pos, base);
    }

    @Override
    public WorldlyContainer getContainer(BlockState state, LevelAccessor level, BlockPos pos) {
        if (runtime == null || !(level instanceof ServerLevel sl) || pos == null) {
            return null;
        }
        WorldlyContainer pub = Mc264Adapter.getPublishedContainer(sl, pos);
        if (pub != null) {
            return pub;
        }
        return MarrowPortWorldlyContainer.forBlock(runtime, sl, pos);
    }
}
