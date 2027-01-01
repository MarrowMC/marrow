package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.WorldRenderCodec;
import com.marrow.hostcore.WorldRenderCodec.PlayerArm;
import com.marrow.hostcore.WorldRenderCodec.UiEntity;
import com.marrow.hostcore.WorldRenderCodec.WorldItemBuffer;
import com.marrow.hostcore.WorldRenderCodec.WorldText;
import com.marrow.hostcore.Xxh64;
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.LongFunction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.gui.render.pip.GuiEntityRenderer;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.block.BlockModelRenderState;
import net.minecraft.client.renderer.block.BlockModelResolver;
import net.minecraft.client.renderer.entity.DisplayRenderer;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.BoatRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Client-only renderer for {@code Gpu.world_item_draw} (in-world and first-person held-item
 * sub-items), {@code Gpu.world_text_draw} (crisp Minecraft-font 3D text), and {@code Ui.entity}
 * (3D entity model preview in HUD/GUI) on standalone vanilla Minecraft {@code 26.4.1}.
 *
 * <p>Uses Renderpearl / {@link FeatureRenderDispatcher} and {@link GuiGraphicsExtractor#entity}
 * exclusively (zero OpenGL paths). All queues are strictly bounded per frame and cleared at
 * {@link #endFrame()}, level change, disconnect, and shutdown.
 */
public final class Mc264WorldItemText implements AutoCloseable {
    /** Resolves {@code (itemHash, metaId)} into a display {@link ItemStack} (never throws). */
    @FunctionalInterface
    public interface StackResolver {
        ItemStack resolve(long itemHash, int metaId);
    }

    private record StackKey(long itemHash, int metaId) {}

    private static final int STACK_CACHE_MAX = 1024;
    private static final int PREVIEW_ENTITY_CACHE_MAX = 32;
    private static final int MAX_PIP_GUI_DIM = 512;
    private static final double DEPTH_BIAS_BLOCKS = 0.002;

    private final StackResolver stackResolver;
    private final LongFunction<Entity> liveEntityResolver;

    private final WorldItemBuffer worldItems = new WorldItemBuffer(WorldRenderCodec.MAX_WORLD_ITEMS_PER_FRAME);
    private final WorldItemBuffer mainHandItems = new WorldItemBuffer(WorldRenderCodec.MAX_HAND_ITEMS_PER_FRAME);
    private final WorldItemBuffer offHandItems = new WorldItemBuffer(WorldRenderCodec.MAX_HAND_ITEMS_PER_FRAME);
    private final WorldItemBuffer cameraItems = new WorldItemBuffer(WorldRenderCodec.MAX_HAND_ITEMS_PER_FRAME);
    private final ArrayList<PlayerArm> playerArms = new ArrayList<>();
    private final ArrayList<WorldText> worldTexts = new ArrayList<>();
    private final ArrayList<WorldText> cameraTexts = new ArrayList<>();
    private int[] worldTextSpaceIndices = new int[64];
    private final Mc264PosedSpaceRegistry.PosedSpace[] wriSpaces =
        new Mc264PosedSpaceRegistry.PosedSpace[Mc264PosedSpaceRegistry.MAX_POSED_WRI_SPACES_PER_FRAME];
    private int activeEnqueueSpaceIndex;
    private static volatile int activeWorldEntitySpaceIndex;
    private final ArrayList<UiEntity> uiEntities = new ArrayList<>();
    private final ArrayList<UiEntity> hudLayerUiEntities = new ArrayList<>();

    private record WorldEntityCmd(
        int slot, long typeHash, double x, double y, double z,
        float yawDeg, float pitchDeg, float scale, int flags, int previewHandle, int spaceIndex
    ) {}
    private record PreviewKey(int slot, long typeHash, String snbt) {}
    private record PreviewEntry(int handle, int slot, long typeHash, String snbt, Entity entity) {}
    private static final float SPAWNER_BASE_SCALE = 0.53125f;
    private static final ArrayList<WorldEntityCmd> PENDING_WORLD_ENTITIES = new ArrayList<>();
    private static final String[] PREVIEW_STRIPPED_TAGS = {
        "id", "UUID", "Pos", "Motion", "Rotation", "Passengers", "PortalCooldown", "fall_distance",
        "Brain", "ActiveEffects", "active_effects", "Offers", "Inventory", "Items",
        "Command", "command_storage"
    };
    private static final Object PREVIEW_LOCK = new Object();
    private static final HashMap<PreviewKey, Integer> PREVIEW_BY_KEY = new HashMap<>();
    private static final HashMap<Integer, PreviewEntry> PREVIEW_BY_HANDLE = new HashMap<>();
    private static final HashMap<Integer, Integer> PREVIEW_COUNT_BY_SLOT = new HashMap<>();
    private static final HashMap<Long, EntityType<?>> STATIC_ENTITY_TYPE_BY_HASH = new HashMap<>();
    private static int staticIndexedEntityTypeCount = -1;
    private static net.minecraft.world.level.Level internedPreviewLevel;
    private static int nextPreviewHandle = 1;

    /** Handles {@link com.marrow.hostcore.ClientVfxCodec#SYNC_OP_WORLD_ENTITY_DRAW}. */
    static int syncWorldEntityDraw(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 4) return -1;
        if (mc == null || !mc.isSameThread() || mc.level == null) {
            com.marrow.hostcore.HostCallCodec.putLe32(out, 0, 0);
            return 4;
        }
        return syncWorldEntityDrawUncheckedThread(in, inLen, out, outCap);
    }

    /** Handles {@link com.marrow.hostcore.ClientVfxCodec#SYNC_OP_WORLD_ENTITY_DRAW_EX}. */
    static int syncWorldEntityDrawEx(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 4) return -1;
        if (mc == null || !mc.isSameThread() || mc.level == null) {
            com.marrow.hostcore.HostCallCodec.putLe32(out, 0, 0);
            return 4;
        }
        return syncWorldEntityDrawExUncheckedThread(in, inLen, out, outCap);
    }

    /** Thread-check-free {@code SYNC_OP_WORLD_ENTITY_DRAW} handler shared with unit tests. */
    static int syncWorldEntityDrawUncheckedThread(byte[] in, int inLen, byte[] out, int outCap) {
        return enqueueWorldEntities(in, inLen, out, outCap, false);
    }

    /** Thread-check-free {@code SYNC_OP_WORLD_ENTITY_DRAW_EX} handler shared with unit tests. */
    static int syncWorldEntityDrawExUncheckedThread(byte[] in, int inLen, byte[] out, int outCap) {
        return enqueueWorldEntities(in, inLen, out, outCap, true);
    }

    private static int enqueueWorldEntities(byte[] in, int inLen, byte[] out, int outCap, boolean hasPreview) {
        if (in == null || inLen < 8 || out == null || outCap < 4) return -1;
        int slot = com.marrow.hostcore.HostCallCodec.getLe32(in, 0);
        int count = com.marrow.hostcore.HostCallCodec.getLe32(in, 4);
        int stride = hasPreview
            ? com.marrow.hostcore.ClientVfxCodec.WORLD_ENTITY_EX_INSTANCE_BYTES
            : com.marrow.hostcore.ClientVfxCodec.WORLD_ENTITY_INSTANCE_BYTES;
        int maxPerFrame = com.marrow.hostcore.ClientVfxCodec.WORLD_ENTITY_MAX_PER_FRAME;
        if (count < 0 || count > maxPerFrame || inLen != 8 + count * stride) return -1;
        int accepted = 0;
        synchronized (PENDING_WORLD_ENTITIES) {
            for (int i = 0; i < count && PENDING_WORLD_ENTITIES.size() < maxPerFrame; i++) {
                int at = 8 + i * stride;
                long typeHash = com.marrow.hostcore.HostCallCodec.getLe64(in, at);
                double x = Double.longBitsToDouble(com.marrow.hostcore.HostCallCodec.getLe64(in, at + 8));
                double y = Double.longBitsToDouble(com.marrow.hostcore.HostCallCodec.getLe64(in, at + 16));
                double z = Double.longBitsToDouble(com.marrow.hostcore.HostCallCodec.getLe64(in, at + 24));
                float yaw = Float.intBitsToFloat(com.marrow.hostcore.HostCallCodec.getLe32(in, at + 32));
                float pitch = Float.intBitsToFloat(com.marrow.hostcore.HostCallCodec.getLe32(in, at + 36));
                float scale = Float.intBitsToFloat(com.marrow.hostcore.HostCallCodec.getLe32(in, at + 40));
                int flags = com.marrow.hostcore.HostCallCodec.getLe32(in, at + 44);
                int previewHandle = hasPreview ? com.marrow.hostcore.HostCallCodec.getLe32(in, at + 48) : 0;
                if (typeHash == 0L
                    || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                    || !Float.isFinite(yaw) || !Float.isFinite(pitch)
                    || !Float.isFinite(scale) || scale <= 0.0f
                    || scale > com.marrow.hostcore.ClientVfxCodec.WORLD_ENTITY_MAX_SCALE
                    || !com.marrow.hostcore.ClientVfxCodec.isValidWorldEntityFlags(flags)) {
                    continue;
                }
                PENDING_WORLD_ENTITIES.add(new WorldEntityCmd(
                    slot, typeHash, x, y, z, yaw, pitch, scale, flags, previewHandle, activeWorldEntitySpaceIndex));
                accepted++;
            }
        }
        com.marrow.hostcore.HostCallCodec.putLe32(out, 0, accepted);
        return 4;
    }

    /** Handles {@link com.marrow.hostcore.ClientVfxCodec#SYNC_OP_ENTITY_PREVIEW_INTERN}. */
    static int syncEntityPreviewIntern(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 4) return -1;
        if (mc == null || !mc.isSameThread() || mc.level == null) {
            com.marrow.hostcore.HostCallCodec.putLe32(out, 0, 0);
            return 4;
        }
        return syncEntityPreviewInternForLevel(mc.level, in, inLen, out, outCap);
    }

    /**
     * Thread-check-free {@code SYNC_OP_ENTITY_PREVIEW_INTERN} handler shared with unit tests.
     * Creates and loads the preview entity without ever adding it to {@code level}.
     */
    static int syncEntityPreviewInternForLevel(
        net.minecraft.world.level.Level level, byte[] in, int inLen, byte[] out, int outCap
    ) {
        int hdr = com.marrow.hostcore.ClientVfxCodec.ENTITY_PREVIEW_INTERN_HDR_BYTES;
        if (in == null || inLen < hdr || inLen > in.length || out == null || outCap < 4) return -1;
        int slot = com.marrow.hostcore.HostCallCodec.getLe32(in, 0);
        long typeHash = com.marrow.hostcore.HostCallCodec.getLe64(in, 4);
        int snbtLen = com.marrow.hostcore.HostCallCodec.getLe32(in, 12);
        if (snbtLen < 0 || snbtLen > com.marrow.hostcore.ClientVfxCodec.ENTITY_PREVIEW_SNBT_MAX_BYTES
            || inLen != hdr + snbtLen) {
            return -1;
        }
        if (level == null || typeHash == 0L || snbtLen == 0) {
            com.marrow.hostcore.HostCallCodec.putLe32(out, 0, 0);
            return 4;
        }
        String snbt = Mc264WorldOps.decodeStrictUtf8(in, hdr, snbtLen);
        if (snbt == null || snbt.indexOf('\0') >= 0 || snbt.trim().isEmpty()) {
            com.marrow.hostcore.HostCallCodec.putLe32(out, 0, 0);
            return 4;
        }
        PreviewKey key = new PreviewKey(slot, typeHash, snbt);
        Integer slotKey = Integer.valueOf(slot);
        synchronized (PREVIEW_LOCK) {
            if (internedPreviewLevel != level) {
                clearEntityPreviewsLocked();
                internedPreviewLevel = level;
            }
            Integer existing = PREVIEW_BY_KEY.get(key);
            if (existing != null) {
                com.marrow.hostcore.HostCallCodec.putLe32(out, 0, existing.intValue());
                return 4;
            }
            if (PREVIEW_BY_HANDLE.size() >= com.marrow.hostcore.ClientVfxCodec.ENTITY_PREVIEW_MAX_GLOBAL
                || PREVIEW_COUNT_BY_SLOT.getOrDefault(slotKey, 0).intValue()
                    >= com.marrow.hostcore.ClientVfxCodec.ENTITY_PREVIEW_MAX_PER_SLOT) {
                com.marrow.hostcore.HostCallCodec.putLe32(out, 0, 0);
                return 4;
            }
        }
        EntityType<?> type = resolveEntityTypeStatic(typeHash);
        if (type == null || type == net.minecraft.world.entity.EntityTypes.PLAYER) {
            com.marrow.hostcore.HostCallCodec.putLe32(out, 0, 0);
            return 4;
        }
        net.minecraft.nbt.CompoundTag tag = Mc264WorldOps.parseBoundedSnbt(in, hdr, snbtLen);
        if (tag == null) {
            com.marrow.hostcore.HostCallCodec.putLe32(out, 0, 0);
            return 4;
        }
        stripPreviewEntityTag(tag);
        Entity created = createLoadedPreviewEntity(level, type, tag);
        if (created == null) {
            com.marrow.hostcore.HostCallCodec.putLe32(out, 0, 0);
            return 4;
        }
        int handle;
        synchronized (PREVIEW_LOCK) {
            if (internedPreviewLevel != level) {
                clearEntityPreviewsLocked();
                internedPreviewLevel = level;
            }
            Integer existing = PREVIEW_BY_KEY.get(key);
            if (existing != null) {
                com.marrow.hostcore.HostCallCodec.putLe32(out, 0, existing.intValue());
                return 4;
            }
            int slotCount = PREVIEW_COUNT_BY_SLOT.getOrDefault(slotKey, 0).intValue();
            if (PREVIEW_BY_HANDLE.size() >= com.marrow.hostcore.ClientVfxCodec.ENTITY_PREVIEW_MAX_GLOBAL
                || slotCount >= com.marrow.hostcore.ClientVfxCodec.ENTITY_PREVIEW_MAX_PER_SLOT) {
                com.marrow.hostcore.HostCallCodec.putLe32(out, 0, 0);
                return 4;
            }
            handle = nextPreviewHandle;
            while (handle == 0 || PREVIEW_BY_HANDLE.containsKey(Integer.valueOf(handle))) {
                handle++;
            }
            nextPreviewHandle = handle + 1;
            if (nextPreviewHandle == 0) nextPreviewHandle = 1;
            Integer hKey = Integer.valueOf(handle);
            PREVIEW_BY_KEY.put(key, hKey);
            PREVIEW_BY_HANDLE.put(hKey, new PreviewEntry(handle, slot, typeHash, snbt, created));
            PREVIEW_COUNT_BY_SLOT.put(slotKey, Integer.valueOf(slotCount + 1));
        }
        com.marrow.hostcore.HostCallCodec.putLe32(out, 0, handle);
        return 4;
    }

    /** Synthetic preview-only SNBT boolean tag controlling {@code Mob.setAggressive(true)} (#2281). */
    static final String PREVIEW_TAG_AGGRESSIVE = "marrow:aggressive";

    /** Reads and removes {@link #PREVIEW_TAG_AGGRESSIVE} from {@code tag} so it never enters vanilla NBT. */
    static boolean consumePreviewAggressive(net.minecraft.nbt.CompoundTag tag) {
        if (tag == null) return false;
        boolean aggressive = tag.getBooleanOr(PREVIEW_TAG_AGGRESSIVE, false);
        tag.remove(PREVIEW_TAG_AGGRESSIVE);
        return aggressive;
    }

    /** Strips non-visual, identity, transform, AI, inventory, and command tags from a preview SNBT compound. */
    static void stripPreviewEntityTag(net.minecraft.nbt.CompoundTag tag) {
        if (tag == null) return;
        for (String k : PREVIEW_STRIPPED_TAGS) {
            tag.remove(k);
        }
    }

    /** Shared {@code ignoreChecks = true} request for unspawned client-side preview entities. */
    private static final EntitySpawnRequest PREVIEW_SPAWN_REQUEST =
        new EntitySpawnRequest(EntitySpawnReason.LOAD, true);

    /**
     * Instantiates an unspawned client-side preview entity for {@code type} without adding it to
     * {@code level}. Passes {@code ignoreChecks = true} on {@link EntitySpawnRequest} so monsters
     * still render on {@code Difficulty.PEACEFUL}, while preserving the
     * {@link EntityType#isEnabled(net.minecraft.world.flag.FeatureFlagSet)} check that
     * {@code ignoreChecks} would otherwise skip. Never use on real world-spawning paths.
     */
    static Entity createPreviewEntity(net.minecraft.world.level.Level level, EntityType<?> type) {
        if (level == null || type == null || type == net.minecraft.world.entity.EntityTypes.PLAYER) {
            return null;
        }
        net.minecraft.world.flag.FeatureFlagSet features = level.enabledFeatures();
        if (features == null || !type.isEnabled(features)) {
            return null;
        }
        try {
            return type.create(level, PREVIEW_SPAWN_REQUEST);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** Creates an unspawned preview entity for {@code type}, loads {@code tag}, and resets position to origin. */
    static Entity createLoadedPreviewEntity(
        net.minecraft.world.level.Level level, EntityType<?> type, net.minecraft.nbt.CompoundTag tag
    ) {
        try {
            Entity created = createPreviewEntity(level, type);
            if (created == null) return null;
            created.setId(-1);
            boolean aggressive = consumePreviewAggressive(tag);
            if (tag != null && !tag.isEmpty()) {
                net.minecraft.world.level.storage.ValueInput vi =
                    net.minecraft.world.level.storage.TagValueInput.create(
                        net.minecraft.util.ProblemReporter.DISCARDING, level.registryAccess(), tag);
                created.load(vi);
            }
            if (aggressive && created instanceof net.minecraft.world.entity.Mob mob) {
                mob.setAggressive(true);
            }
            created.setId(-1);
            created.setPos(0.0d, 0.0d, 0.0d);
            return created;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static EntityType<?> resolveEntityTypeStatic(long typeHash) {
        if (typeHash == 0L) return null;
        synchronized (STATIC_ENTITY_TYPE_BY_HASH) {
            int sz = BuiltInRegistries.ENTITY_TYPE.size();
            if (sz != staticIndexedEntityTypeCount) {
                STATIC_ENTITY_TYPE_BY_HASH.clear();
                for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
                    Identifier key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
                    if (key != null) {
                        STATIC_ENTITY_TYPE_BY_HASH.put(Long.valueOf(Xxh64.hash(key.toString())), type);
                    }
                }
                staticIndexedEntityTypeCount = sz;
            }
            return STATIC_ENTITY_TYPE_BY_HASH.get(Long.valueOf(typeHash));
        }
    }

    /** Resolves a slot-scoped interned preview entity matching {@code (level, slot, typeHash, handle)}, or {@code null}. */
    static Entity resolveInternedPreview(
        net.minecraft.world.level.Level level, int slot, long typeHash, int handle
    ) {
        if (handle == 0 || level == null || typeHash == 0L) return null;
        synchronized (PREVIEW_LOCK) {
            if (internedPreviewLevel != level) {
                clearEntityPreviewsLocked();
                return null;
            }
            PreviewEntry e = PREVIEW_BY_HANDLE.get(Integer.valueOf(handle));
            if (e == null || e.slot() != slot || e.typeHash() != typeHash) {
                return null;
            }
            return e.entity();
        }
    }

    /** Removes all interned preview entities owned by {@code slot}. */
    static void clearEntityPreviewsBySlot(int slot) {
        synchronized (PREVIEW_LOCK) {
            Integer slotKey = Integer.valueOf(slot);
            if (PREVIEW_COUNT_BY_SLOT.remove(slotKey) == null) return;
            PREVIEW_BY_KEY.keySet().removeIf(k -> k.slot() == slot);
            PREVIEW_BY_HANDLE.values().removeIf(e -> e.slot() == slot);
        }
    }

    /** Clears all interned preview entities across all slots (level change, disconnect, pack swap, close, uninstall). */
    static void clearEntityPreviews() {
        synchronized (PREVIEW_LOCK) {
            clearEntityPreviewsLocked();
        }
    }

    private static void clearEntityPreviewsLocked() {
        PREVIEW_BY_KEY.clear();
        PREVIEW_BY_HANDLE.clear();
        PREVIEW_COUNT_BY_SLOT.clear();
        internedPreviewLevel = null;
    }

    static int internedPreviewCount() {
        synchronized (PREVIEW_LOCK) {
            return PREVIEW_BY_HANDLE.size();
        }
    }

    static int pendingWorldEntityPreviewHandle(int index) {
        synchronized (PENDING_WORLD_ENTITIES) {
            return index >= 0 && index < PENDING_WORLD_ENTITIES.size()
                ? PENDING_WORLD_ENTITIES.get(index).previewHandle()
                : -1;
        }
    }

    static int pendingWorldEntitySpaceIndex(int index) {
        synchronized (PENDING_WORLD_ENTITIES) {
            return index >= 0 && index < PENDING_WORLD_ENTITIES.size()
                ? PENDING_WORLD_ENTITIES.get(index).spaceIndex()
                : -1;
        }
    }

    /** Removes queued in-world entity draws and interned entity previews owned by {@code slot}. */
    static void clearWorldEntitiesBySlot(int slot) {
        synchronized (PENDING_WORLD_ENTITIES) {
            PENDING_WORLD_ENTITIES.removeIf(c -> c.slot() == slot);
        }
        clearEntityPreviewsBySlot(slot);
    }

    /** Clears all queued in-world entity draws (used by frame end, reset, and unit tests). */
    static void clearPendingWorldEntities() {
        synchronized (PENDING_WORLD_ENTITIES) {
            PENDING_WORLD_ENTITIES.clear();
        }
    }

    static int pendingWorldEntityCount() {
        synchronized (PENDING_WORLD_ENTITIES) {
            return PENDING_WORLD_ENTITIES.size();
        }
    }

    // Reusable render-thread buffers (no per-frame SubmitNodeStorage/PoseStack churn).
    private SubmitNodeStorage levelNodes;
    private SubmitNodeStorage flatNodes;
    private SubmitNodeStorage gui3dNodes;
    private final ArrayList<ItemStackRenderState> itemStatePool = new ArrayList<>();
    private int itemStateCursor;
    private final ArrayList<BlockModelRenderState> blockStatePool = new ArrayList<>();
    private int blockStateCursor;
    private BlockModelResolver blockModelResolver;
    private ModelManager boundModelManager;
    private final HashMap<Long, Block> blockByHash = new HashMap<>();
    private int indexedBlockCount = -1;
    private PoseStack poseStack;
    private final Quaternionf quatScratch = new Quaternionf();
    private final Quaternionf spaceQuatScratch = new Quaternionf();
    private final Matrix4f invViewRotScratch = new Matrix4f();
    private BlockPos.MutableBlockPos posScratch;
    private ProjectionMatrixBuffer worldProjBuf;

    // Dedicated GuiRenderer for Ui.entity and Ui.block_scene between base and elevated ui48 layers.
    private GuiRenderState entityGuiState;
    private GuiRenderer entityGuiRenderer;
    private FeatureRenderDispatcher boundFrd;
    private EntityRenderDispatcher boundErd;

    private final Map<StackKey, ItemStack> stackCache = new LinkedHashMap<>(128, 0.75f, true) {
        private static final long serialVersionUID = 1L;
        @Override
        protected boolean removeEldestEntry(Map.Entry<StackKey, ItemStack> eldest) {
            return size() > STACK_CACHE_MAX;
        }
    };
    private final Map<Long, Entity> previewEntities = new LinkedHashMap<>(16, 0.75f, true) {
        private static final long serialVersionUID = 1L;
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Entity> eldest) {
            return size() > PREVIEW_ENTITY_CACHE_MAX;
        }
    };
    private ClientLevel previewEntityLevel;
    private final HashMap<Long, EntityType<?>> entityTypeByHash = new HashMap<>();
    private int indexedEntityTypeCount = -1;
    private boolean warnedWorldFail;
    private boolean warnedEntityFail;
    private boolean warnedEntityPhaseLate;

    public Mc264WorldItemText(StackResolver stackResolver, LongFunction<Entity> liveEntityResolver) {
        this.stackResolver = stackResolver;
        this.liveEntityResolver = liveEntityResolver;
    }

    /** Returns {@code true} when at least one {@code Ui.entity} preview is queued for post-GUI flush. */
    public boolean hasPendingUiEntities() {
        return !uiEntities.isEmpty() || Mc264BlockScene.hasPendingUiScenes() || Mc264HudPhases.hasPendingHud2dMaps();
    }

    /** Returns the queued world-space item count (for tests). */
    public int pendingWorldItemCount() {
        return worldItems.size();
    }

    /** Returns the queued first-person hand and camera-space item count (for tests). */
    public int pendingHandItemCount() {
        return mainHandItems.size() + offHandItems.size() + cameraItems.size();
    }

    /** Returns the queued {@code WORLD_ITEM_SPACE_CAMERA} item count (for tests). */
    public int pendingCameraItemCount() {
        return cameraItems.size();
    }

    /** Returns the queued {@code WORLD_TEXT_FLAG_CAMERA_SPACE} text count (for tests). */
    public int pendingCameraTextCount() {
        return cameraTexts.size();
    }

    /** Returns the queued {@code Gpu.player_arm_draw} count (for tests). */
    public int pendingPlayerArmCount() {
        return playerArms.size();
    }

    /** Returns the queued world-space text count (for tests). */
    public int pendingWorldTextCount() {
        return worldTexts.size();
    }

    /** Returns the queued world-space text command at {@code index} (for tests). */
    WorldText pendingWorldText(int index) {
        return worldTexts.get(index);
    }

    /** Returns the queued {@code Ui.entity} count (for tests). */
    public int pendingUiEntityCount() {
        return uiEntities.size();
    }

    /** Returns {@code true} when at least one {@code ENTITY_UI_HUD_LAYER} preview is queued. */
    public boolean hasPendingHudLayerUiEntities() {
        return !hudLayerUiEntities.isEmpty();
    }

    /** Returns the queued {@code ENTITY_UI_HUD_LAYER} {@code Ui.entity_ex} count (for tests). */
    public int pendingHudLayerUiEntityCount() {
        return hudLayerUiEntities.size();
    }

    /** Registers posed space {@code sp} under 1-based {@code spaceIndex} for the active frame. */
    public void registerWriSpace(int spaceIndex, Mc264PosedSpaceRegistry.PosedSpace sp) {
        if (spaceIndex > 0 && spaceIndex <= wriSpaces.length) {
            wriSpaces[spaceIndex - 1] = sp;
        }
    }

    /** Sets the active posed WRI {@code spaceIndex} ({@code 0} = Pass 0 world, {@code 1..32} = posed space). */
    public void setActiveEnqueueSpaceIndex(int spaceIndex) {
        int clamped = (spaceIndex > 0 && spaceIndex <= wriSpaces.length) ? spaceIndex : 0;
        this.activeEnqueueSpaceIndex = clamped;
        activeWorldEntitySpaceIndex = clamped;
    }

    /** Returns the active posed WRI {@code spaceIndex} ({@code 0} = Pass 0 world, {@code 1..32} = posed space). */
    static int activeWriSpaceIndex() {
        return activeWorldEntitySpaceIndex;
    }

    /** Returns the posed space registered under 1-based {@code spaceIndex} for the active frame, or {@code null}. */
    Mc264PosedSpaceRegistry.PosedSpace wriSpace(int spaceIndex) {
        return wriSpaceForIndex(spaceIndex);
    }

    private Mc264PosedSpaceRegistry.PosedSpace wriSpaceForIndex(int spaceIndex) {
        return (spaceIndex > 0 && spaceIndex <= wriSpaces.length) ? wriSpaces[spaceIndex - 1] : null;
    }

    /** Returns the queued world-space item's posed space index (for tests). */
    public int pendingWorldItemSpaceIndex(int index) {
        return worldItems.spaceIndex(index);
    }

    /** Returns the queued world-space text's posed space index (for tests). */
    public int pendingWorldTextSpaceIndex(int index) {
        if (index < 0 || index >= worldTexts.size()) {
            throw new IndexOutOfBoundsException(index);
        }
        return index < worldTextSpaceIndices.length ? worldTextSpaceIndices[index] : 0;
    }

    private void recordWorldTextSpaces(int fromIdx, int toIdx, int spaceIdx) {
        if (toIdx <= fromIdx) return;
        if (toIdx > worldTextSpaceIndices.length) {
            int next = Math.max(toIdx, worldTextSpaceIndices.length << 1);
            worldTextSpaceIndices = java.util.Arrays.copyOf(worldTextSpaceIndices, next);
        }
        for (int i = fromIdx; i < toIdx; i++) {
            worldTextSpaceIndices[i] = spaceIdx;
        }
    }

    /**
     * Decodes a {@code CMD_MRHI_RESOURCE} packet ({@code 26..28}) immediately on the render thread
     * so shared MRHI arena slices can be marked consumed right away.
     */
    public boolean applyResourcePacket(ByteBuffer bb) {
        if (bb == null || bb.remaining() < WorldRenderCodec.HEADER_BYTES) {
            return false;
        }
        int rawSub = bb.getInt(bb.position());
        int sub = bb.order() == ByteOrder.LITTLE_ENDIAN ? rawSub : Integer.reverseBytes(rawSub);
        int spaceIdx = activeEnqueueSpaceIndex;
        if (sub == WorldRenderCodec.MRHI_RES_WORLD_ITEMS) {
            int before = worldItems.size();
            int decoded = spaceIdx > 0
                ? WorldRenderCodec.decodeWorldItems(
                    bb, worldItems, null, null, null,
                    mainHandItems.size() + offHandItems.size() + cameraItems.size())
                : WorldRenderCodec.decodeWorldItems(bb, worldItems, mainHandItems, offHandItems, cameraItems);
            if (decoded < 0) return false;
            worldItems.setSpaceIndexRange(before, worldItems.size(), spaceIdx);
            return true;
        }
        if (sub == WorldRenderCodec.MRHI_RES_WORLD_TEXT) {
            int before = worldTexts.size();
            int decoded = spaceIdx > 0
                ? WorldRenderCodec.decodeWorldTexts(bb, worldTexts, null, cameraTexts.size())
                : WorldRenderCodec.decodeWorldTexts(bb, worldTexts, cameraTexts);
            if (decoded < 0) return false;
            recordWorldTextSpaces(before, worldTexts.size(), spaceIdx);
            return true;
        }
        if (sub == WorldRenderCodec.MRHI_RES_UI_ENTITY) {
            if (spaceIdx > 0) return true;
            UiEntity cmd = WorldRenderCodec.decodeUiEntity(bb);
            if (cmd == null) return false;
            if (uiEntities.size() + hudLayerUiEntities.size() < WorldRenderCodec.MAX_UI_ENTITIES_PER_FRAME) {
                if ((cmd.flags() & WorldRenderCodec.ENTITY_UI_HUD_LAYER) != 0) {
                    hudLayerUiEntities.add(cmd);
                } else {
                    uiEntities.add(cmd);
                }
            }
            return true;
        }
        if (sub == WorldRenderCodec.MRHI_RES_PLAYER_ARM) {
            if (spaceIdx > 0) return true;
            PlayerArm cmd = WorldRenderCodec.decodePlayerArm(bb);
            if (cmd == null) return false;
            if (playerArms.size() < WorldRenderCodec.MAX_PLAYER_ARMS_PER_FRAME) {
                playerArms.add(cmd);
            }
            return true;
        }
        return false;
    }

    /** Maps a validated SDK {@code ITEM_DISPLAY_*} code to {@link ItemDisplayContext}. */
    static ItemDisplayContext mapDisplayContext(int code) {
        return switch (code) {
            case 0 -> ItemDisplayContext.NONE;
            case 1 -> ItemDisplayContext.THIRD_PERSON_LEFT_HAND;
            case 2 -> ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;
            case 3 -> ItemDisplayContext.FIRST_PERSON_LEFT_HAND;
            case 4 -> ItemDisplayContext.FIRST_PERSON_RIGHT_HAND;
            case 5 -> ItemDisplayContext.HEAD;
            case 6 -> ItemDisplayContext.GUI;
            case 7 -> ItemDisplayContext.GROUND;
            case 8 -> ItemDisplayContext.FIXED;
            case 9 -> ItemDisplayContext.ON_SHELF;
            default -> ItemDisplayContext.FIXED;
        };
    }

    /** Computes auto-fit or explicit GUI-pixels-per-block scale for {@code Ui.entity}. */
    public static float computeEntityScale(float requested, int boxW, int boxH, float bbWidth, float bbHeight) {
        if (requested > 0.0f && Float.isFinite(requested)) {
            return Math.min(requested, WorldRenderCodec.MAX_UI_ENTITY_SCALE);
        }
        float extent = Math.max(0.5f, Math.max(
            Float.isFinite(bbWidth) ? bbWidth : 0.6f,
            Float.isFinite(bbHeight) ? bbHeight : 1.8f));
        float box = Math.max(1, Math.min(boxW, boxH));
        return Math.max(1.0f, Math.min(WorldRenderCodec.MAX_UI_ENTITY_SCALE, (box * 0.62f) / extent));
    }

    /** Computes packed Minecraft light coords for an item or text command. */
    static int resolvePackedLight(
        ClientLevel level, BlockPos.MutableBlockPos scratch,
        double x, double y, double z,
        int blockLight, int skyLight,
        boolean fullbright, boolean autoLight, boolean minLight
    ) {
        if (fullbright) {
            return LightCoordsUtil.FULL_BRIGHT;
        }
        int bl = Math.max(0, Math.min(15, blockLight));
        int sl = Math.max(0, Math.min(15, skyLight));
        if (autoLight && level != null) {
            scratch.set(Mth.floor(x), Mth.floor(y), Mth.floor(z));
            int sb = level.getBrightness(LightLayer.BLOCK, scratch);
            int ss = level.getBrightness(LightLayer.SKY, scratch);
            if (minLight) {
                bl = Math.max(bl, sb);
                sl = Math.max(sl, ss);
            } else {
                bl = sb;
                sl = ss;
            }
        }
        return LightCoordsUtil.pack(bl, sl);
    }

    /** Computes horizontal text X offset in font pixels for {@code WORLD_TEXT_ALIGN_*}. */
    public static float computeAlignedTextX(int flags, int textWidthPx) {
        int align = flags & WorldRenderCodec.TEXT_ALIGN_MASK;
        if (align == WorldRenderCodec.TEXT_ALIGN_CENTER) {
            return -textWidthPx * 0.5f;
        }
        if (align == WorldRenderCodec.TEXT_ALIGN_RIGHT) {
            return -textWidthPx;
        }
        return 0.0f;
    }

    /** Prepares an extracted {@link EntityRenderState} for clean GUI portrait rendering. */
    public static void prepareGuiEntityState(EntityRenderState state) {
        prepareGuiEntityState(state, false);
    }

    /**
     * Prepares an extracted {@link EntityRenderState} for clean GUI portrait rendering.
     * When {@code keepLook} is {@code true}, preserves {@link LivingEntityRenderState#yRot} (head
     * yaw relative to body) and {@link LivingEntityRenderState#xRot} (head pitch) for live entities.
     */
    public static void prepareGuiEntityState(EntityRenderState state, boolean keepLook) {
        if (state == null) return;
        state.shadowPieces.clear();
        state.shadowRadius = 0.0f;
        state.outlineColor = 0;
        state.nameTag = null;
        state.scoreText = null;
        state.leashStates = null;
        if (state instanceof BoatRenderState boat) {
            // Required in 26.4.1 to avoid the OIT water-mask crash inside GUI PiP passes.
            boat.isUnderWater = true;
            boat.yRot = 0.0f;
        }
        if (state instanceof LivingEntityRenderState living) {
            float sc = living.scale;
            if (Float.isFinite(sc) && sc > 1.0e-4f && sc != 1.0f) {
                living.boundingBoxWidth /= sc;
                living.boundingBoxHeight /= sc;
                living.eyeHeight /= sc;
            }
            living.scale = 1.0f;
            living.bodyRot = 180.0f;
            if (!keepLook) {
                living.yRot = 0.0f;
                living.xRot = 0.0f;
            }
        }
    }

    private ItemStackRenderState nextItemState() {
        if (itemStateCursor < itemStatePool.size()) {
            ItemStackRenderState st = itemStatePool.get(itemStateCursor++);
            st.clear();
            return st;
        }
        ItemStackRenderState st = new ItemStackRenderState();
        itemStatePool.add(st);
        itemStateCursor++;
        return st;
    }

    private BlockModelRenderState nextBlockState() {
        if (blockStateCursor < blockStatePool.size()) {
            BlockModelRenderState st = blockStatePool.get(blockStateCursor++);
            st.clear();
            return st;
        }
        BlockModelRenderState st = new BlockModelRenderState();
        blockStatePool.add(st);
        blockStateCursor++;
        return st;
    }

    private BlockModelResolver resolveBlockModelResolver(Minecraft mc) {
        ModelManager mm = mc.getModelManager();
        if (mm == null) return null;
        if (blockModelResolver == null || boundModelManager != mm) {
            blockModelResolver = new BlockModelResolver(mm);
            boundModelManager = mm;
        }
        return blockModelResolver;
    }

    /**
     * Maps {@link WorldRenderCodec#ITEM_FLAG_OVERLAY_WHITE} and
     * {@link WorldRenderCodec#ITEM_FLAG_OVERLAY_HURT} to packed {@link OverlayTexture} coordinates,
     * matching {@code TntMinecartRenderer.submitWhiteSolidBlock} and
     * {@code LivingEntityRenderer.getOverlayCoords}.
     */
    static int resolveOverlayCoords(int flags) {
        boolean white = (flags & WorldRenderCodec.ITEM_FLAG_OVERLAY_WHITE) != 0;
        boolean hurt = (flags & WorldRenderCodec.ITEM_FLAG_OVERLAY_HURT) != 0;
        if (!white && !hurt) {
            return OverlayTexture.NO_OVERLAY;
        }
        return OverlayTexture.pack(OverlayTexture.u(white ? 1.0f : 0.0f), OverlayTexture.v(hurt));
    }

    BlockState resolveBlockState(long blockHash, int stateId) {
        if (stateId != 0) {
            if (stateId < 0) return null;
            BlockState st = Block.stateById(stateId);
            return (st == null || st.isAir()) ? null : st;
        }
        if (blockHash == 0L) return null;
        int sz = BuiltInRegistries.BLOCK.size();
        if (indexedBlockCount != sz) {
            blockByHash.clear();
            for (Block b : BuiltInRegistries.BLOCK) {
                Identifier key = BuiltInRegistries.BLOCK.getKey(b);
                if (key != null) {
                    blockByHash.putIfAbsent(Long.valueOf(Xxh64.hash(key.toString())), b);
                }
            }
            indexedBlockCount = sz;
        }
        Block b = blockByHash.get(Long.valueOf(blockHash));
        if (b == null) return null;
        BlockState st = b.defaultBlockState();
        return st.isAir() ? null : st;
    }

    private ItemStack lookupStack(long itemHash, int metaId) {
        if (stackResolver == null || itemHash == 0L) return ItemStack.EMPTY;
        StackKey key = new StackKey(itemHash, metaId);
        ItemStack cached = stackCache.get(key);
        if (cached != null) return cached;
        ItemStack resolved = stackResolver.resolve(itemHash, metaId);
        if (resolved == null || resolved.isEmpty()) {
            // Do not negatively cache non-zero metaId in case its MCP1 delta arrives next tick.
            if (metaId == 0) {
                stackCache.put(key, ItemStack.EMPTY);
            }
            return ItemStack.EMPTY;
        }
        stackCache.put(key, resolved);
        return resolved;
    }

    private void ensureNodes() {
        if (levelNodes == null) {
            levelNodes = new SubmitNodeStorage();
            flatNodes = new SubmitNodeStorage();
            gui3dNodes = new SubmitNodeStorage();
            poseStack = new PoseStack();
            posScratch = new BlockPos.MutableBlockPos();
        }
    }

    /**
     * Submits the {@link WorldRenderCodec#ITEM_FLAG_ENTITY_PHASE} items queued before this frame's world
     * ({@code on_frame_begin}) next to the entities of the level, and leaves the others for {@link #flushWorldPost}.
     * The model-view stack already holds the camera rotation here, as it does for entities.
     */
    void submitEntityPhaseItems(
        Minecraft mc, HostCoreRuntime runtime, CameraRenderState camera, SubmitNodeCollector collector
    ) {
        if (worldItems.isEmpty() || mc == null || mc.level == null || camera == null || camera.pos == null) {
            return;
        }
        ItemModelResolver imr = mc.getItemModelResolver();
        if (imr == null) return;
        ensureNodes();
        int kept = 0;
        try {
            for (int i = 0, n = worldItems.size(); i < n; i++) {
                if ((worldItems.flags(i) & WorldRenderCodec.ITEM_FLAG_ENTITY_PHASE) == 0) {
                    worldItems.copySlot(i, kept++);
                } else {
                    submitWorldItem(worldItems, i, mc, imr, mc.level, camera, collector);
                }
            }
        } catch (RuntimeException ex) {
            warnWorldFail(runtime, ex);
        }
        worldItems.truncate(kept);
    }

    /** Which lighting an item was submitted for, or {@code NONE} when it has nothing to draw. */
    private enum Lit { NONE, LEVEL, FLAT, GUI_3D }

    /** Submits one world-space item to {@code levelTarget}, or to {@link #flatNodes} / {@link #gui3dNodes} when flat lit. */
    private Lit submitWorldItem(
        WorldItemBuffer items, int idx, Minecraft mc, ItemModelResolver imr, ClientLevel level,
        CameraRenderState camera, SubmitNodeCollector levelTarget
    ) {
        return submitItem(items, idx, mc, imr, level, camera, levelTarget, false, null);
    }

    /** Submits one world-space or camera-space item to {@code levelTarget}, or to flat-lit node storages. */
    private Lit submitItem(
        WorldItemBuffer items, int idx, Minecraft mc, ItemModelResolver imr, ClientLevel level,
        CameraRenderState camera, SubmitNodeCollector levelTarget,
        boolean cameraSpace, Matrix4f invViewRot
    ) {
        Vec3 camPos = camera.pos;
        int flags = items.flags(idx);
        long itemHash = items.itemHash(idx);
        int metaId = items.metaId(idx);
        boolean isBlock = (flags & WorldRenderCodec.ITEM_FLAG_BLOCK_STATE) != 0;
        ItemStackRenderState state = null;
        BlockModelRenderState blockState = null;
        if (isBlock) {
            BlockModelResolver bmr = resolveBlockModelResolver(mc);
            BlockState bs = bmr != null ? resolveBlockState(itemHash, metaId) : null;
            if (bs == null) return Lit.NONE;
            blockState = nextBlockState();
            bmr.update(blockState, bs, DisplayRenderer.BLOCK_DISPLAY_CONTEXT);
            if (blockState.isEmpty()) return Lit.NONE;
        } else {
            ItemStack stack = lookupStack(itemHash, metaId);
            if (stack.isEmpty()) return Lit.NONE;
            state = nextItemState();
            int seed = (int) (itemHash ^ (itemHash >>> 32)) ^ metaId;
            imr.updateForTopItem(
                state, stack, mapDisplayContext(items.displayCtx(idx)), level,
                cameraSpace ? mc.player : null, seed);
            if (state.isEmpty()) return Lit.NONE;
        }

        double wx = items.x(idx);
        double wy = items.y(idx);
        double wz = items.z(idx);
        int itemSpaceIdx = !cameraSpace ? items.spaceIndex(idx) : 0;
        Mc264PosedSpaceRegistry.PosedSpace posedSp = itemSpaceIdx > 0 ? wriSpaceForIndex(itemSpaceIdx) : null;
        if (itemSpaceIdx > 0 && posedSp == null) return Lit.NONE;
        double worldX = posedSp != null ? posedSp.srcToWorldX(wx, wy, wz) : wx;
        double worldY = posedSp != null ? posedSp.srcToWorldY(wx, wy, wz) : wy;
        double worldZ = posedSp != null ? posedSp.srcToWorldZ(wx, wy, wz) : wz;
        double dx = cameraSpace ? wx : worldX - camPos.x;
        double dy = cameraSpace ? wy : worldY - camPos.y;
        double dz = cameraSpace ? wz : worldZ - camPos.z;
        if ((flags & WorldRenderCodec.ITEM_FLAG_DEPTH_BIAS) != 0) {
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (dist > 0.05) {
                double pull = 1.0 - Math.min(0.05, DEPTH_BIAS_BLOCKS / dist);
                dx *= pull;
                dy *= pull;
                dz *= pull;
            }
        }
        double lx = cameraSpace ? camPos.x : worldX;
        double ly = cameraSpace ? camPos.y : worldY;
        double lz = cameraSpace ? camPos.z : worldZ;
        int light = resolvePackedLight(
            level, posScratch, lx, ly, lz,
            items.blockLight(idx), items.skyLight(idx),
            (flags & WorldRenderCodec.ITEM_FLAG_FULLBRIGHT) != 0,
            (flags & WorldRenderCodec.ITEM_FLAG_AUTO_LIGHT) != 0,
            (flags & WorldRenderCodec.ITEM_FLAG_MIN_LIGHT) != 0);

        Lit lit = Lit.LEVEL;
        if ((flags & WorldRenderCodec.ITEM_FLAG_FLAT_LIGHT) != 0) {
            lit = isBlock || state.usesBlockLight() ? Lit.GUI_3D : Lit.FLAT;
        }
        SubmitNodeCollector target = switch (lit) {
            case FLAT -> flatNodes;
            case GUI_3D -> gui3dNodes;
            default -> levelTarget;
        };

        quatScratch.set(items.qx(idx), items.qy(idx), items.qz(idx), items.qw(idx)).normalize();
        boolean viewSpaceLight = lit != Lit.LEVEL;
        poseStack.pushPose();
        try {
            if (cameraSpace) {
                // Match GameRenderer.renderItemInHand: cancel ModelView's viewRotationMatrix for
                // camera-local placement while keeping normals world-oriented for LEVEL lighting.
                // Flat-lit items run with identity ModelView, so they stay directly in camera space.
                if (!viewSpaceLight && invViewRot != null) {
                    poseStack.mulPose(invViewRot);
                }
            } else if (viewSpaceLight && camera.viewRotationMatrix != null) {
                // Bake viewRotationMatrix into poseStack for flat-lit items (with identity ModelView)
                // so ITEMS_FLAT/LEVEL light normals uniformly on all 4 cardinal block facings.
                poseStack.mulPose(camera.viewRotationMatrix);
            }
            poseStack.translate(dx, dy, dz);
            if (posedSp != null) {
                spaceQuatScratch.set(posedSp.qx, posedSp.qy, posedSp.qz, posedSp.qw);
                poseStack.rotate(spaceQuatScratch);
                poseStack.scale(posedSp.scale, posedSp.scale, posedSp.scale);
            }
            poseStack.rotate(quatScratch);
            poseStack.scale(items.sx(idx), items.sy(idx), items.sz(idx));
            if (isBlock) {
                if ((flags & WorldRenderCodec.ITEM_FLAG_BLOCK_CORNER_ORIGIN) == 0) {
                    poseStack.translate(-0.5f, -0.5f, -0.5f);
                }
                blockState.submit(poseStack, target, light, resolveOverlayCoords(flags), 0);
            } else {
                state.submit(poseStack, target, light, resolveOverlayCoords(flags), 0);
            }
        } finally {
            poseStack.popPose();
        }
        return lit;
    }

    private void warnWorldFail(HostCoreRuntime runtime, RuntimeException ex) {
        if (!warnedWorldFail && runtime != null) {
            warnedWorldFail = true;
            runtime.diagnostics().warn(
                "WORLD_ITEM_TEXT_FAIL",
                "Failed rendering world items/text: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
    }

    /**
     * Renders queued world-space 3D {@link ItemStack}s and 3D Minecraft-font text into
     * {@code mainRenderTarget} right after {@code LevelRenderer.render} (before {@code render3dHud}
     * clears the world depth buffer).
     */
    public void flushWorldPost(
        Minecraft mc, HostCoreRuntime runtime, CameraRenderState camera, Matrix4f projection
    ) {
        Mc264BlockScene.drainPendingClose();
        boolean hasBlockScenes = Mc264BlockScene.hasPendingWorldDraws();
        boolean hasWorldEntities;
        synchronized (PENDING_WORLD_ENTITIES) {
            hasWorldEntities = !PENDING_WORLD_ENTITIES.isEmpty();
        }
        if (worldItems.isEmpty() && worldTexts.isEmpty() && !hasBlockScenes && !hasWorldEntities) {
            java.util.Arrays.fill(wriSpaces, null);
            activeEnqueueSpaceIndex = 0;
            activeWorldEntitySpaceIndex = 0;
            return;
        }
        try {
            if (mc == null || mc.level == null || mc.gameRenderer == null
                || camera == null || camera.pos == null || projection == null) {
                return;
            }
            GpuDevice device = RenderSystem.tryGetDevice();
            RenderTarget rt = mc.gameRenderer.mainRenderTarget();
            FeatureRenderDispatcher frd = mc.gameRenderer.featureRenderDispatcher();
            ItemModelResolver imr = mc.getItemModelResolver();
            if (device == null || rt == null || frd == null || imr == null) return;
            GpuTextureView color = rt.getColorTextureView();
            GpuTextureView depth = rt.getDepthTextureView();
            if (color == null || depth == null) return;

            ClientLevel level = mc.level;
            Vec3 camPos = camera.pos;
            ensureNodes();
            levelNodes.setUseImprovedTransparency(false);
            flatNodes.setUseImprovedTransparency(false);
            gui3dNodes.setUseImprovedTransparency(false);
            itemStateCursor = 0;
            blockStateCursor = 0;

            int levelCount = 0;
            int flatCount = 0;
            int gui3dCount = 0;

            for (int i = 0, n = worldItems.size(); i < n; i++) {
                if ((worldItems.flags(i) & WorldRenderCodec.ITEM_FLAG_ENTITY_PHASE) != 0 && !warnedEntityPhaseLate && runtime != null) {
                    warnedEntityPhaseLate = true;
                    runtime.diagnostics().warn(
                        "WORLD_ITEM_ENTITY_PHASE_LATE",
                        "WORLD_ITEM_FLAG_ENTITY_PHASE items came after the world was drawn, so water and stained glass hide them: "
                            + "queue them from on_frame_begin");
                }
                switch (submitWorldItem(worldItems, i, mc, imr, level, camera, levelNodes)) {
                    case LEVEL -> levelCount++;
                    case FLAT -> flatCount++;
                    case GUI_3D -> gui3dCount++;
                    case NONE -> { }
                }
            }

            Font font = mc.font;
            if (font != null && !worldTexts.isEmpty()) {
                for (int i = 0, n = worldTexts.size(); i < n; i++) {
                    WorldText wt = worldTexts.get(i);
                    FormattedCharSequence seq = Component.literal(wt.text()).getVisualOrderText();
                    int tw = font.width(seq);
                    float tx = computeAlignedTextX(wt.flags(), tw);
                    float ty = (wt.flags() & WorldRenderCodec.TEXT_FLAG_VCENTER) != 0
                        ? -font.lineHeight * 0.5f : 0.0f;
                    Font.DisplayMode mode;
                    if ((wt.flags() & WorldRenderCodec.TEXT_FLAG_SEE_THROUGH) != 0) {
                        mode = Font.DisplayMode.SEE_THROUGH;
                    } else if ((wt.flags() & WorldRenderCodec.TEXT_FLAG_POLYGON_OFFSET) != 0) {
                        mode = Font.DisplayMode.POLYGON_OFFSET;
                    } else {
                        mode = Font.DisplayMode.NORMAL;
                    }
                    boolean shadow = (wt.flags() & WorldRenderCodec.TEXT_FLAG_SHADOW) != 0;
                    int textSpaceIdx = i < worldTextSpaceIndices.length ? worldTextSpaceIndices[i] : 0;
                    Mc264PosedSpaceRegistry.PosedSpace textSp = textSpaceIdx > 0 ? wriSpaceForIndex(textSpaceIdx) : null;
                    if (textSpaceIdx > 0 && textSp == null) continue;
                    double txW = textSp != null ? textSp.srcToWorldX(wt.x(), wt.y(), wt.z()) : wt.x();
                    double tyW = textSp != null ? textSp.srcToWorldY(wt.x(), wt.y(), wt.z()) : wt.y();
                    double tzW = textSp != null ? textSp.srcToWorldZ(wt.x(), wt.y(), wt.z()) : wt.z();
                    int light = resolvePackedLight(
                        level, posScratch, txW, tyW, tzW,
                        wt.blockLight(), wt.skyLight(),
                        (wt.flags() & WorldRenderCodec.TEXT_FLAG_FULLBRIGHT) != 0,
                        (wt.flags() & WorldRenderCodec.TEXT_FLAG_AUTO_LIGHT) != 0,
                        (wt.flags() & WorldRenderCodec.TEXT_FLAG_MIN_LIGHT) != 0);

                    boolean isBillboard = (wt.flags() & WorldRenderCodec.TEXT_FLAG_BILLBOARD) != 0 && camera.orientation != null;
                    if (isBillboard) {
                        quatScratch.set(camera.orientation);
                    } else {
                        quatScratch.set(wt.qx(), wt.qy(), wt.qz(), wt.qw()).normalize();
                    }
                    poseStack.pushPose();
                    try {
                        poseStack.translate(txW - camPos.x, tyW - camPos.y, tzW - camPos.z);
                        if (textSp != null && !isBillboard) {
                            spaceQuatScratch.set(textSp.qx, textSp.qy, textSp.qz, textSp.qw);
                            poseStack.rotate(spaceQuatScratch);
                            poseStack.scale(textSp.scale, textSp.scale, textSp.scale);
                        }
                        poseStack.rotate(quatScratch);
                        float effScale = (textSp != null && isBillboard) ? (wt.scale() * textSp.scale) : wt.scale();
                        // Minecraft Font draws with +Y down; flip Y so identity quat faces +Z with +Y up.
                        poseStack.scale(effScale, -effScale, effScale);
                        levelNodes.order(1).submitText(
                            poseStack, tx, ty, seq, shadow, mode, light, wt.argb(), wt.bgArgb(), wt.outlineArgb());
                        levelCount++;
                    } finally {
                        poseStack.popPose();
                    }
                }
            }

            if (hasWorldEntities) {
                EntityRenderDispatcher erd = mc.getEntityRenderDispatcher();
                WorldEntityCmd[] batch;
                synchronized (PENDING_WORLD_ENTITIES) {
                    batch = PENDING_WORLD_ENTITIES.toArray(new WorldEntityCmd[0]);
                    PENDING_WORLD_ENTITIES.clear();
                }
                if (erd != null) {
                    for (WorldEntityCmd cmd : batch) {
                        try {
                            int tintArgb = com.marrow.hostcore.ClientVfxCodec.unpackWorldEntityTintArgb(cmd.flags());
                            if ((tintArgb >>> 24) == 0) continue;
                            Entity ent = cmd.previewHandle() != 0
                                ? resolveInternedPreview(level, cmd.slot(), cmd.typeHash(), cmd.previewHandle())
                                : null;
                            if (ent == null) {
                                ent = resolvePreviewEntity(level, 0L, cmd.typeHash());
                            }
                            if (ent == null) continue;
                            boolean spawnerFit = (cmd.flags() & com.marrow.hostcore.ClientVfxCodec.WORLD_ENTITY_FLAG_SPAWNER_FIT) != 0;
                            boolean fullbright = (cmd.flags() & com.marrow.hostcore.ClientVfxCodec.WORLD_ENTITY_FLAG_FULLBRIGHT) != 0;
                            int entSpaceIdx = cmd.spaceIndex();
                            Mc264PosedSpaceRegistry.PosedSpace entSp = entSpaceIdx > 0 ? wriSpaceForIndex(entSpaceIdx) : null;
                            if (entSpaceIdx > 0 && entSp == null) continue;
                            double lx = spawnerFit ? cmd.x() + 0.5d : cmd.x();
                            double ly = spawnerFit ? cmd.y() + 0.5d : cmd.y();
                            double lz = spawnerFit ? cmd.z() + 0.5d : cmd.z();
                            double wlx = entSp != null ? entSp.srcToWorldX(lx, ly, lz) : lx;
                            double wly = entSp != null ? entSp.srcToWorldY(lx, ly, lz) : ly;
                            double wlz = entSp != null ? entSp.srcToWorldZ(lx, ly, lz) : lz;
                            ent.setPosRaw(wlx, wly, wlz);
                            ent.setYRot(0.0f);
                            ent.setXRot(0.0f);
                            EntityRenderState rs = erd.extractEntity(ent, 0.0f);
                            if (rs == null) continue;
                            rs.lightCoords = resolvePackedLight(level, posScratch, wlx, wly, wlz, 0, 0, fullbright, true, false);
                            rs.shadowRadius = 0.0f;
                            rs.shadowPieces.clear();
                            if (rs instanceof LivingEntityRenderState lrs) {
                                lrs.bodyRot = 0.0f;
                                lrs.yRot = 0.0f;
                                lrs.xRot = 0.0f;
                            }
                            double exW = entSp != null ? entSp.srcToWorldX(cmd.x(), cmd.y(), cmd.z()) : cmd.x();
                            double eyW = entSp != null ? entSp.srcToWorldY(cmd.x(), cmd.y(), cmd.z()) : cmd.y();
                            double ezW = entSp != null ? entSp.srcToWorldZ(cmd.x(), cmd.y(), cmd.z()) : cmd.z();
                            poseStack.pushPose();
                            try {
                                poseStack.translate(exW - camPos.x, eyW - camPos.y, ezW - camPos.z);
                                if (entSp != null) {
                                    spaceQuatScratch.set(entSp.qx, entSp.qy, entSp.qz, entSp.qw);
                                    poseStack.rotate(spaceQuatScratch);
                                    poseStack.scale(entSp.scale, entSp.scale, entSp.scale);
                                }
                                SubmitNodeCollector entityTarget = Mc264HeldItemTint.wrapCollector(levelNodes, tintArgb);
                                if (spawnerFit) {
                                    float maxDim = Math.max(ent.getBbWidth(), ent.getBbHeight());
                                    float fit = (maxDim > 1.0f ? SPAWNER_BASE_SCALE / maxDim : SPAWNER_BASE_SCALE) * cmd.scale();
                                    net.minecraft.client.renderer.blockentity.SpawnerRenderer.submitEntityInSpawner(
                                        poseStack, entityTarget, rs, erd, cmd.yawDeg(), fit, camera);
                                } else {
                                    if (cmd.yawDeg() != 0.0f) {
                                        poseStack.rotateDegrees(com.mojang.math.Axis.YP, cmd.yawDeg());
                                    }
                                    if (cmd.pitchDeg() != 0.0f) {
                                        poseStack.rotateDegrees(com.mojang.math.Axis.XP, cmd.pitchDeg());
                                    }
                                    poseStack.scale(cmd.scale(), cmd.scale(), cmd.scale());
                                    erd.submit(rs, camera, 0.0d, 0.0d, 0.0d, poseStack, entityTarget);
                                }
                                levelCount++;
                            } finally {
                                poseStack.popPose();
                            }
                        } catch (RuntimeException ex) {
                            if (!warnedEntityFail && runtime != null) {
                                warnedEntityFail = true;
                                runtime.diagnostics().warn(
                                    "WORLD_ENTITY_DRAW_FAIL",
                                    "Failed rendering world entity: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
                            }
                        }
                    }
                }
            }

            if (levelCount == 0 && flatCount == 0 && gui3dCount == 0 && !hasBlockScenes) {
                return;
            }

            if (worldProjBuf == null) {
                worldProjBuf = new ProjectionMatrixBuffer("marrow_world_items_text");
            }
            if (hasBlockScenes) {
                Mc264BlockScene.flushWorldPost(this, mc, runtime, device, color, depth, camera, projection, worldProjBuf);
            }
            if (levelCount == 0 && flatCount == 0 && gui3dCount == 0) {
                return;
            }
            RenderSystem.backupProjectionMatrix();
            Matrix4fStack mv = RenderSystem.getModelViewStack();
            mv.pushMatrix();
            try {
                RenderSystem.setProjectionMatrix(worldProjBuf.getBuffer(projection), ProjectionType.PERSPECTIVE);
                CommandEncoder encoder = device.createCommandEncoder();
                if (flatCount > 0) {
                    mc.gameRenderer.lighting().setupFor(Lighting.Entry.ITEMS_FLAT);
                    executeNodes(encoder, frd, flatNodes, color, depth, "marrow_world_items_flat");
                }
                if (gui3dCount > 0) {
                    // Y-up view-space 3D block items: LEVEL lights from above (+Y) and both +/-Z sides.
                    mc.gameRenderer.lighting().setupFor(Lighting.Entry.LEVEL);
                    executeNodes(encoder, frd, gui3dNodes, color, depth, "marrow_world_items_3d");
                }
                mc.gameRenderer.lighting().setupFor(Lighting.Entry.LEVEL);
                if (levelCount > 0) {
                    if (camera.viewRotationMatrix != null) {
                        mv.mul(camera.viewRotationMatrix);
                    }
                    executeNodes(encoder, frd, levelNodes, color, depth, "marrow_world_items_text");
                }
            } finally {
                mv.popMatrix();
                RenderSystem.restoreProjectionMatrix();
            }
        } catch (RuntimeException ex) {
            warnWorldFail(runtime, ex);
        } finally {
            worldItems.clear();
            worldTexts.clear();
            clearPendingWorldEntities();
            java.util.Arrays.fill(wriSpaces, null);
            activeEnqueueSpaceIndex = 0;
            activeWorldEntitySpaceIndex = 0;
            itemStateCursor = 0;
            blockStateCursor = 0;
        }
    }

    private static void executeNodes(
        CommandEncoder encoder, FeatureRenderDispatcher frd, SubmitNodeStorage nodes,
        GpuTextureView color, GpuTextureView depth, String label
    ) {
        try (FeatureRenderDispatcher.PreparedFrame prepared = frd.prepareFrame(nodes);
             RenderPass pass = encoder.createRenderPass(
                 () -> label,
                 RenderPassLayouts.COLOR_DEPTH,
                 color, Optional.empty(),
                 depth, OptionalDouble.empty())) {
            RenderSystem.bindDefaultUniforms(pass);
            FeatureRenderDispatcher.renderAllFeatures(pass, prepared);
        }
    }

    /**
     * Returns {@code true} when the camera-space first-person hand pass should draw. Matches
     * {@code GameRenderer.renderItemInHand} (and {@link RenderpearlFrameAccel#maybeClear3dHudDepth})
     * plus detached-camera and capture hand suppression, while deliberately ignoring
     * {@code Gpu.set_hand_hidden(true)} so mods can replace the vanilla hand cleanly.
     */
    static boolean shouldRenderCameraSpacePass(
        boolean panoramic, boolean hasPlayer, boolean firstPerson, boolean sleeping,
        boolean hudHidden, boolean spectator, boolean detachedHideHand, boolean captureHideHand
    ) {
        return !panoramic && hasPlayer && firstPerson && !sleeping && !hudHidden && !spectator
            && !detachedHideHand && !captureHideHand;
    }

    /** Resolves {@code mainHand} against the local player's configured {@link HumanoidArm}. */
    static HumanoidArm resolvePlayerArm(HumanoidArm playerMainArm, boolean mainHand) {
        HumanoidArm base = playerMainArm != null ? playerMainArm : HumanoidArm.RIGHT;
        return mainHand ? base : base.getOpposite();
    }

    /**
     * Applies the exact {@code 26.4.1} first-person hand-pass transform ({@code GameRenderer.bobHurt},
     * {@code GameRenderer.bobView} when {@code bobViewEnabled} is {@code true}, and
     * {@code FirstPersonHandsAndItemsRenderer.submitHandsWithItems} turn sway) onto {@code pose}
     * before the mod's {@code player_arm_draw_ex} pose. Routes through {@link Mc264CameraOps} so
     * {@code Gpu.set_hurt_tilt} and {@code Gpu.set_view_bobbing} apply identically to vanilla hands,
     * and still works when {@code Gpu.set_hand_hidden(true)} vetoes {@code renderItemInHand}.
     */
    static void applyHandPassTransform(
        PoseStack pose,
        CameraRenderState camera,
        net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState hands,
        boolean bobViewEnabled,
        double damageTiltStrength
    ) {
        if (pose == null) return;
        var ent = camera != null ? camera.entityRenderState : null;
        if (ent != null && ent.isLiving) {
            float hurt = ent.hurtTime;
            if (ent.isDeadOrDying) {
                float d = Math.min(ent.deathTime, 20.0f);
                Mc264CameraOps.rotateBobHurt(pose, com.mojang.math.Axis.ZP, 40.0f - 8000.0f / (d + 200.0f));
            }
            if (hurt >= 0.0f && ent.hurtDuration > 0) {
                hurt /= (float) ent.hurtDuration;
                hurt = net.minecraft.util.Mth.sin((double) (hurt * hurt * hurt * hurt * (float) Math.PI));
                float dir = ent.hurtDir;
                Mc264CameraOps.rotateBobHurt(pose, com.mojang.math.Axis.YP, -dir);
                float tilt = (float) ((double) (-hurt) * 14.0d * damageTiltStrength);
                Mc264CameraOps.rotateBobHurt(pose, com.mojang.math.Axis.ZP, tilt);
                Mc264CameraOps.rotateBobHurt(pose, com.mojang.math.Axis.YP, dir);
            }
        }
        if (bobViewEnabled) {
            Mc264CameraOps.onBobViewHand(null, camera, pose);
        }
        if (hands != null) {
            pose.rotateDegrees(com.mojang.math.Axis.XP, (hands.viewXRot - hands.xBob) * 0.1f);
            pose.rotateDegrees(com.mojang.math.Axis.YP, (hands.viewYRot - hands.yBob) * 0.1f);
        }
    }

    /**
     * Submits queued {@code Gpu.player_arm_draw} arms into {@code levelTarget} using vanilla's
     * {@link AvatarRenderer#submitRightHand} / {@link AvatarRenderer#submitLeftHand} (matching
     * {@code FirstPersonHandsAndItemsRenderer.submitPlayerHand} for skin, slim/wide model, and
     * sleeve layers), lit at {@code camera.pos}. Returns the number of submitted arms.
     */
    private int submitPlayerArms(
        Minecraft mc, ClientLevel level, CameraRenderState camera,
        PlayerRenderState player, boolean bobViewEnabled, double damageTiltStrength,
        Matrix4f invViewRot, SubmitNodeCollector levelTarget
    ) {
        if (playerArms.isEmpty()) return 0;
        AvatarRenderState avatar = player.avatarRenderState;
        if (avatar == null || avatar.isInvisible || avatar.skin == null || avatar.skin.body() == null) {
            return 0;
        }
        Identifier skinTex = avatar.skin.body().texturePath();
        EntityRenderDispatcher erd = mc.getEntityRenderDispatcher();
        if (skinTex == null || erd == null) return 0;
        AvatarRenderer<?> renderer = erd.getRenderer(avatar);
        if (renderer == null) return 0;

        HumanoidArm playerMainArm = avatar.mainArm != null
            ? avatar.mainArm
            : (mc.player != null ? mc.player.getMainArm() : HumanoidArm.RIGHT);
        Vec3 camPos = camera.pos;
        int armLight = resolvePackedLight(
            level, posScratch, camPos.x, camPos.y, camPos.z, 0, 0, false, true, false);

        int submitted = 0;
        for (int i = 0, n = playerArms.size(); i < n; i++) {
            PlayerArm arm = playerArms.get(i);
            HumanoidArm side = resolvePlayerArm(playerMainArm, arm.mainHand());
            quatScratch.set(arm.qx(), arm.qy(), arm.qz(), arm.qw()).normalize();
            poseStack.pushPose();
            try {
                if (invViewRot != null) {
                    poseStack.mulPose(invViewRot);
                }
                if (arm.followHand()) {
                    applyHandPassTransform(
                        poseStack, camera, player.firstPersonHandsAndItems, bobViewEnabled, damageTiltStrength);
                }
                poseStack.translate(arm.x(), arm.y(), arm.z());
                poseStack.rotate(quatScratch);
                poseStack.scale(arm.sx(), arm.sy(), arm.sz());
                if (side == HumanoidArm.RIGHT) {
                    renderer.submitRightHand(poseStack, levelTarget, armLight, skinTex, avatar.showRightSleeve);
                } else {
                    renderer.submitLeftHand(poseStack, levelTarget, armLight, skinTex, avatar.showLeftSleeve);
                }
                submitted++;
            } finally {
                poseStack.popPose();
            }
        }
        // AvatarRenderer.submitHand sets both leftSleeve.visible and rightSleeve.visible to the
        // single arm's flag while submitModelPart retains the ModelPart lazily until prepareFrame.
        // Restore each sleeve independently so drawing both arms in one pass honors asymmetric toggles.
        if (submitted > 0) {
            PlayerModel model = renderer.getModel();
            if (model != null) {
                model.rightSleeve.visible = avatar.showRightSleeve;
                model.leftSleeve.visible = avatar.showLeftSleeve;
            }
        }
        return submitted;
    }

    /**
     * Renders queued {@link WorldRenderCodec#SPACE_CAMERA} items and {@code Gpu.player_arm_draw}
     * arms right after {@code GameRenderer.renderItemInHand} inside {@code render3dHud}, using the
     * already-bound unscaled {@code hudFov} projection and cleared 3D HUD {@code depthView} with no
     * vanilla hand swing, bob, hurt tilt, or equip offset. Still draws when
     * {@code Gpu.set_hand_hidden(true)} is active.
     */
    public void flushCameraSpace(
        Minecraft mc, HostCoreRuntime runtime,
        CameraRenderState camera, PlayerRenderState player, GpuTextureView depthView
    ) {
        flushCameraSpace(mc, runtime, camera, player, depthView, null);
    }

    /**
     * Same as {@link #flushCameraSpace(Minecraft, HostCoreRuntime, CameraRenderState, PlayerRenderState, GpuTextureView)},
     * also running {@code cameraVfxFlush} (camera-space VFX surfaces and {@code BEAM_CAMERA_SPACE}
     * strokes) after opaque hand items/arms and before {@link WorldRenderCodec#TEXT_FLAG_CAMERA_SPACE}
     * text under the same first-person visibility gates and cleared 3D HUD {@code depthView}.
     */
    public void flushCameraSpace(
        Minecraft mc, HostCoreRuntime runtime,
        CameraRenderState camera, PlayerRenderState player, GpuTextureView depthView,
        Runnable cameraVfxFlush
    ) {
        if (cameraItems.isEmpty() && playerArms.isEmpty() && cameraTexts.isEmpty() && cameraVfxFlush == null) {
            return;
        }
        try {
            if (mc == null || mc.level == null || mc.gameRenderer == null
                || camera == null || camera.pos == null || player == null || depthView == null) {
                return;
            }
            GameRenderState grs = mc.gameRenderer.gameRenderState();
            if (grs == null || grs.optionsRenderState == null
                || grs.optionsRenderState.cameraType == null || grs.guiRenderState == null) {
                return;
            }
            boolean sleeping = camera.entityRenderState != null && camera.entityRenderState.isSleeping;
            boolean spectator = mc.gameMode != null && mc.gameMode.getPlayerMode() == GameType.SPECTATOR;
            if (!shouldRenderCameraSpacePass(
                camera.isPanoramicMode, player.hasPlayer,
                grs.optionsRenderState.cameraType.isFirstPerson(),
                sleeping, grs.guiRenderState.isHudHidden, spectator,
                Mc264DetachedCamera.shouldHideHand(), Mc264FrameReadback.shouldHideHand())) {
                return;
            }
            GpuDevice device = RenderSystem.tryGetDevice();
            RenderTarget rt = mc.gameRenderer.mainRenderTarget();
            FeatureRenderDispatcher frd = mc.gameRenderer.featureRenderDispatcher();
            if (device == null || rt == null || frd == null) return;
            GpuTextureView color = rt.getColorTextureView();
            if (color == null) return;
            ItemModelResolver imr = cameraItems.isEmpty() ? null : mc.getItemModelResolver();

            boolean hasViewRot = camera.viewRotationMatrix != null
                && Math.abs(camera.viewRotationMatrix.determinant()) > 1.0e-6f;
            Matrix4f invViewRot = hasViewRot ? camera.viewRotationMatrix.invert(invViewRotScratch) : null;

            ClientLevel level = mc.level;
            ensureNodes();
            levelNodes.setUseImprovedTransparency(false);
            flatNodes.setUseImprovedTransparency(false);
            gui3dNodes.setUseImprovedTransparency(false);
            itemStateCursor = 0;
            blockStateCursor = 0;

            int levelCount = 0;
            int flatCount = 0;
            int gui3dCount = 0;
            if (imr != null) {
                for (int i = 0, n = cameraItems.size(); i < n; i++) {
                    switch (submitItem(cameraItems, i, mc, imr, level, camera, levelNodes, true, invViewRot)) {
                        case LEVEL -> levelCount++;
                        case FLAT -> flatCount++;
                        case GUI_3D -> gui3dCount++;
                        case NONE -> { }
                    }
                }
            }
            levelCount += submitPlayerArms(
                mc, level, camera, player,
                grs.optionsRenderState.bobView, grs.optionsRenderState.damageTiltStrength,
                invViewRot, levelNodes);
            if (levelCount > 0 || flatCount > 0 || gui3dCount > 0) {
                Matrix4fStack mv = RenderSystem.getModelViewStack();
                mv.pushMatrix();
                boolean changedLighting = false;
                try {
                    CommandEncoder encoder = device.createCommandEncoder();
                    if (flatCount > 0) {
                        changedLighting = true;
                        mc.gameRenderer.lighting().setupFor(Lighting.Entry.ITEMS_FLAT);
                        executeNodes(encoder, frd, flatNodes, color, depthView, "marrow_camera_items_flat");
                    }
                    if (gui3dCount > 0) {
                        mc.gameRenderer.lighting().setupFor(Lighting.Entry.LEVEL);
                        changedLighting = false;
                        executeNodes(encoder, frd, gui3dNodes, color, depthView, "marrow_camera_items_3d");
                    }
                    if (changedLighting) {
                        mc.gameRenderer.lighting().setupFor(Lighting.Entry.LEVEL);
                        changedLighting = false;
                    }
                    if (levelCount > 0) {
                        mc.gameRenderer.lighting().setupFor(Lighting.Entry.LEVEL);
                        if (hasViewRot) {
                            mv.mul(camera.viewRotationMatrix);
                        }
                        executeNodes(encoder, frd, levelNodes, color, depthView, "marrow_camera_hand");
                    }
                } finally {
                    if (changedLighting) {
                        mc.gameRenderer.lighting().setupFor(Lighting.Entry.LEVEL);
                    }
                    mv.popMatrix();
                }
            }

            // 2. Camera-space translucent VFX surfaces, then BEAM_CAMERA_SPACE strokes.
            if (cameraVfxFlush != null) {
                cameraVfxFlush.run();
            }

            // 3. Camera-space 3D text in (+X right, +Y up, -Z forward) with identity view rotation.
            Font font = mc.font;
            if (font != null && !cameraTexts.isEmpty()) {
                Vec3 camPos = camera.pos;
                int textCount = 0;
                for (int i = 0, n = cameraTexts.size(); i < n; i++) {
                    WorldText wt = cameraTexts.get(i);
                    FormattedCharSequence seq = Component.literal(wt.text()).getVisualOrderText();
                    int tw = font.width(seq);
                    float tx = computeAlignedTextX(wt.flags(), tw);
                    float ty = (wt.flags() & WorldRenderCodec.TEXT_FLAG_VCENTER) != 0
                        ? -font.lineHeight * 0.5f : 0.0f;
                    Font.DisplayMode mode;
                    if ((wt.flags() & WorldRenderCodec.TEXT_FLAG_SEE_THROUGH) != 0) {
                        mode = Font.DisplayMode.SEE_THROUGH;
                    } else if ((wt.flags() & WorldRenderCodec.TEXT_FLAG_POLYGON_OFFSET) != 0) {
                        mode = Font.DisplayMode.POLYGON_OFFSET;
                    } else {
                        mode = Font.DisplayMode.NORMAL;
                    }
                    boolean shadow = (wt.flags() & WorldRenderCodec.TEXT_FLAG_SHADOW) != 0;
                    int light = resolvePackedLight(
                        level, posScratch, camPos.x, camPos.y, camPos.z,
                        wt.blockLight(), wt.skyLight(),
                        (wt.flags() & WorldRenderCodec.TEXT_FLAG_FULLBRIGHT) != 0,
                        (wt.flags() & WorldRenderCodec.TEXT_FLAG_AUTO_LIGHT) != 0,
                        (wt.flags() & WorldRenderCodec.TEXT_FLAG_MIN_LIGHT) != 0);
                    if ((wt.flags() & WorldRenderCodec.TEXT_FLAG_BILLBOARD) != 0) {
                        quatScratch.identity();
                    } else {
                        quatScratch.set(wt.qx(), wt.qy(), wt.qz(), wt.qw()).normalize();
                    }
                    poseStack.pushPose();
                    try {
                        poseStack.translate(wt.x(), wt.y(), wt.z());
                        poseStack.rotate(quatScratch);
                        poseStack.scale(wt.scale(), -wt.scale(), wt.scale());
                        flatNodes.order(1).submitText(
                            poseStack, tx, ty, seq, shadow, mode, light, wt.argb(), wt.bgArgb(), wt.outlineArgb());
                        textCount++;
                    } finally {
                        poseStack.popPose();
                    }
                }
                if (textCount > 0) {
                    CommandEncoder encoder = device.createCommandEncoder();
                    executeNodes(encoder, frd, flatNodes, color, depthView, "marrow_camera_text");
                }
            }
        } catch (RuntimeException ex) {
            // Drop potentially half-populated node storages so a failed frame cannot leak into the next.
            levelNodes = null;
            flatNodes = null;
            gui3dNodes = null;
            warnWorldFail(runtime, ex);
        } finally {
            cameraItems.clear();
            playerArms.clear();
            cameraTexts.clear();
            itemStateCursor = 0;
            blockStateCursor = 0;
        }
    }

    /**
     * Submits queued first-person held-item sub-items (for example cooking food in a held skillet)
     * directly inside {@code FirstPersonHandsAndItemsRenderer.submitArmWithItem}'s {@link PoseStack}.
     */
    public void onFirstPersonItemSubmit(
        Minecraft mc, HostCoreRuntime runtime,
        InteractionHand hand, PoseStack handPose, SubmitNodeCollector collector, int handLight
    ) {
        WorldItemBuffer list = hand == InteractionHand.OFF_HAND ? offHandItems : mainHandItems;
        if (list.isEmpty() || mc == null || mc.level == null || handPose == null || collector == null) {
            return;
        }
        ItemModelResolver imr = mc.getItemModelResolver();
        if (imr == null) {
            list.clear();
            return;
        }
        try {
            for (int i = 0, n = list.size(); i < n; i++) {
                int flags = list.flags(i);
                long itemHash = list.itemHash(i);
                int metaId = list.metaId(i);
                boolean isBlock = (flags & WorldRenderCodec.ITEM_FLAG_BLOCK_STATE) != 0;
                ItemStackRenderState state = null;
                BlockModelRenderState blockState = null;
                if (isBlock) {
                    BlockModelResolver bmr = resolveBlockModelResolver(mc);
                    BlockState bs = bmr != null ? resolveBlockState(itemHash, metaId) : null;
                    if (bs == null) continue;
                    blockState = new BlockModelRenderState();
                    bmr.update(blockState, bs, DisplayRenderer.BLOCK_DISPLAY_CONTEXT);
                    if (blockState.isEmpty()) continue;
                } else {
                    ItemStack stack = lookupStack(itemHash, metaId);
                    if (stack.isEmpty()) continue;
                    state = new ItemStackRenderState();
                    int seed = (int) (itemHash ^ (itemHash >>> 32)) ^ metaId;
                    imr.updateForTopItem(state, stack, mapDisplayContext(list.displayCtx(i)), mc.level, mc.player, seed);
                    if (state.isEmpty()) continue;
                }

                int light;
                if ((flags & WorldRenderCodec.ITEM_FLAG_FULLBRIGHT) != 0) {
                    light = LightCoordsUtil.FULL_BRIGHT;
                } else if ((flags & WorldRenderCodec.ITEM_FLAG_AUTO_LIGHT) != 0) {
                    if ((flags & WorldRenderCodec.ITEM_FLAG_MIN_LIGHT) != 0) {
                        light = LightCoordsUtil.pack(
                            Math.max(LightCoordsUtil.block(handLight), list.blockLight(i)),
                            Math.max(LightCoordsUtil.sky(handLight), list.skyLight(i)));
                    } else {
                        light = handLight;
                    }
                } else {
                    light = LightCoordsUtil.pack(list.blockLight(i), list.skyLight(i));
                }

                quatScratch.set(list.qx(i), list.qy(i), list.qz(i), list.qw(i)).normalize();
                handPose.pushPose();
                try {
                    handPose.translate(list.x(i), list.y(i), list.z(i));
                    handPose.rotate(quatScratch);
                    handPose.scale(list.sx(i), list.sy(i), list.sz(i));
                    if (isBlock) {
                        if ((flags & WorldRenderCodec.ITEM_FLAG_BLOCK_CORNER_ORIGIN) == 0) {
                            handPose.translate(-0.5f, -0.5f, -0.5f);
                        }
                        blockState.submit(handPose, collector, light, resolveOverlayCoords(flags), 0);
                    } else {
                        state.submit(handPose, collector, light, resolveOverlayCoords(flags), 0);
                    }
                } finally {
                    handPose.popPose();
                }
            }
        } catch (RuntimeException ex) {
            if (!warnedWorldFail && runtime != null) {
                warnedWorldFail = true;
                runtime.diagnostics().warn(
                    "HAND_SUB_ITEM_FAIL",
                    "Failed rendering held-item sub-item: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
            }
        } finally {
            list.clear();
        }
    }

    private EntityType<?> resolveEntityType(long typeHash) {
        if (typeHash == 0L) return null;
        int sz = BuiltInRegistries.ENTITY_TYPE.size();
        if (sz != indexedEntityTypeCount) {
            entityTypeByHash.clear();
            for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
                Identifier key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
                if (key != null) {
                    entityTypeByHash.put(Xxh64.hash(key.toString()), type);
                }
            }
            indexedEntityTypeCount = sz;
        }
        return entityTypeByHash.get(typeHash);
    }

    Entity resolvePreviewEntity(ClientLevel level, long entityBits, long typeHash) {
        if (level == null) return null;
        if (previewEntityLevel != level) {
            previewEntities.clear();
            previewEntityLevel = level;
        }
        if (entityBits != 0L && liveEntityResolver != null) {
            Entity live = liveEntityResolver.apply(entityBits);
            if (live != null && !live.isRemoved() && live.level() == level) {
                return live;
            }
        }
        if (typeHash == 0L) return null;
        Entity cached = previewEntities.get(typeHash);
        if (cached != null) return cached;
        EntityType<?> type = resolveEntityType(typeHash);
        Entity created = createPreviewEntity(level, type);
        if (created == null) return null;
        created.setId(-1);
        previewEntities.put(typeHash, created);
        return created;
    }

    private GuiRenderer ensureEntityGuiRenderer(FeatureRenderDispatcher frd, EntityRenderDispatcher erd) {
        if (entityGuiRenderer == null || boundFrd != frd || boundErd != erd) {
            if (entityGuiRenderer != null) {
                entityGuiRenderer.close();
            }
            entityGuiState = new GuiRenderState();
            entityGuiRenderer = new GuiRenderer(entityGuiState, frd, List.of(
                new GuiEntityRenderer(erd), new Mc264BlockScene.BlockScenePipRenderer()));
            boundFrd = frd;
            boundErd = erd;
        }
        return entityGuiRenderer;
    }

    /**
     * Renders queued {@code Ui.entity} and {@code Ui.block_scene} 3D previews after base
     * {@code ui48} panels and before elevated {@code ui48} overlay layers (popovers, dragged
     * stacks, tooltips) and {@code /screenshot} readback, using
     * {@link EntityRenderDispatcher#extractEntity} and {@link GuiGraphicsExtractor#entity}.
     */
    public void flushUiEntities(Minecraft mc, HostCoreRuntime runtime) {
        boolean hasUiScenes = Mc264BlockScene.hasPendingUiScenes();
        boolean hasUiMaps = Mc264HudPhases.hasPendingHud2dMaps();
        if (uiEntities.isEmpty() && !hasUiScenes && !hasUiMaps) return;
        try {
            if (mc == null || mc.level == null || mc.gameRenderer == null) return;
            FeatureRenderDispatcher frd = mc.gameRenderer.featureRenderDispatcher();
            EntityRenderDispatcher erd = mc.getEntityRenderDispatcher();
            if (frd == null || erd == null) return;
            GuiRenderer gr = ensureEntityGuiRenderer(frd, erd);
            float pt = mc.getDeltaTracker() != null ? mc.getDeltaTracker().getGameTimeDeltaPartialTick(false) : 0.0f;

            RenderSystem.backupProjectionMatrix();
            try {
                renderUiEntityList(mc, runtime, uiEntities, gr, erd, pt);
                if (hasUiScenes) {
                    Mc264BlockScene.flushUiScenes(this, mc, runtime, gr, entityGuiState);
                }
                if (hasUiMaps) {
                    Mc264HudPhases.flushPendingHud2dMaps(mc, runtime, gr, entityGuiState);
                }
                gr.endFrame();
            } finally {
                RenderSystem.restoreProjectionMatrix();
            }
        } finally {
            uiEntities.clear();
            Mc264HudPhases.clearPendingHud2dMaps();
        }
    }

    /**
     * Flushes queued {@link WorldRenderCodec#ENTITY_UI_HUD_LAYER} previews in the same frame right
     * before vanilla {@code GuiRenderer.render()} in {@code GameRenderer.render()}, placing them
     * above the 3D world and below chat, F3, toasts, and open screens without sharing vanilla's
     * single-texture {@code GuiEntityRenderer}.
     */
    public void flushHudLayerUiEntities(Minecraft mc, HostCoreRuntime runtime) {
        if (hudLayerUiEntities.isEmpty()) return;
        try {
            if (mc == null || mc.level == null || mc.gameRenderer == null || mc.gui == null) return;
            if ((mc.gui.hud != null && mc.gui.hud.isHidden())
                || mc.gui.screen() instanceof net.minecraft.client.gui.screens.LevelLoadingScreen) {
                return;
            }
            FeatureRenderDispatcher frd = mc.gameRenderer.featureRenderDispatcher();
            EntityRenderDispatcher erd = mc.getEntityRenderDispatcher();
            if (frd == null || erd == null) return;
            GuiRenderer gr = ensureEntityGuiRenderer(frd, erd);
            float pt = mc.getDeltaTracker() != null ? mc.getDeltaTracker().getGameTimeDeltaPartialTick(false) : 0.0f;
            RenderSystem.backupProjectionMatrix();
            try {
                renderUiEntityList(mc, runtime, hudLayerUiEntities, gr, erd, pt);
                gr.endFrame();
            } finally {
                RenderSystem.restoreProjectionMatrix();
            }
        } finally {
            hudLayerUiEntities.clear();
        }
    }

    private void renderUiEntityList(
        Minecraft mc, HostCoreRuntime runtime, ArrayList<UiEntity> list,
        GuiRenderer gr, EntityRenderDispatcher erd, float pt
    ) {
        for (int i = 0, n = list.size(); i < n; i++) {
            UiEntity cmd = list.get(i);
            int x0 = Math.round(cmd.rx());
            int y0 = Math.round(cmd.ry());
            int x1 = Math.round(cmd.rx() + cmd.rw());
            int y1 = Math.round(cmd.ry() + cmd.rh());
            int bw = x1 - x0;
            int bh = y1 - y0;
            if (bw <= 0 || bh <= 0 || bw > MAX_PIP_GUI_DIM || bh > MAX_PIP_GUI_DIM) continue;
            int sx0 = Math.max(x0, (int) Math.floor(cmd.cx()));
            int sy0 = Math.max(y0, (int) Math.floor(cmd.cy()));
            int sx1 = Math.min(x1, (int) Math.ceil(cmd.cx() + cmd.cw()));
            int sy1 = Math.min(y1, (int) Math.ceil(cmd.cy() + cmd.ch()));
            if (sx1 <= sx0 || sy1 <= sy0) continue;

            try {
                boolean isLive = false;
                Entity ent = null;
                if ((cmd.flags() & WorldRenderCodec.ENTITY_UI_PREVIEW) != 0) {
                    ent = resolveInternedPreview(mc.level, cmd.slot(), cmd.typeHash(), (int) cmd.entityBits());
                } else if (cmd.entityBits() != 0L && liveEntityResolver != null) {
                    Entity live = liveEntityResolver.apply(cmd.entityBits());
                    if (live != null && !live.isRemoved() && live.level() == mc.level) {
                        ent = live;
                        isLive = true;
                    }
                }
                if (ent == null) {
                    ent = resolvePreviewEntity(mc.level, 0L, cmd.typeHash());
                }
                if (ent == null) continue;
                EntityRenderState state = erd.extractEntity(ent, pt);
                if (state == null) continue;
                boolean keepLook = isLive && (cmd.flags() & WorldRenderCodec.ENTITY_UI_KEEP_LOOK) != 0;
                prepareGuiEntityState(state, keepLook);

                float effScale = computeEntityScale(
                    cmd.scale(), bw, bh, state.boundingBoxWidth, state.boundingBoxHeight);
                // Positive pitchDeg looks slightly down from above (matching Minecraft camera pitch).
                Quaternionf camRot = new Quaternionf()
                    .rotateX((float) Math.toRadians(-cmd.pitchDeg()))
                    .rotateY((float) Math.toRadians(cmd.yawDeg()));
                Quaternionf rot = new Quaternionf().rotateZ((float) Math.PI).mul(camRot);
                Vector3f offset = new Vector3f(0.0f, state.boundingBoxHeight * 0.5f, 0.0f);

                entityGuiState.reset();
                GuiGraphicsExtractor extractor = new GuiGraphicsExtractor(mc, entityGuiState, 0, 0);
                extractor.enableScissor(sx0, sy0, sx1, sy1);
                extractor.entity(state, effScale, offset, rot, camRot, x0, y0, x1, y1);
                extractor.disableScissor();
                // Render each entity separately because GuiEntityRenderer owns one PiP texture.
                gr.render();
            } catch (RuntimeException ex) {
                if (entityGuiState != null) entityGuiState.reset();
                if (!warnedEntityFail && runtime != null) {
                    warnedEntityFail = true;
                    runtime.diagnostics().warn(
                        "UI_ENTITY_RENDER_FAIL",
                        "Failed rendering Ui.entity preview: " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
                }
            }
        }
    }

    /** Drops any unconsumed per-frame commands (for example hand sub-items while the hand is hidden). */
    public void endFrame() {
        worldItems.clear();
        mainHandItems.clear();
        offHandItems.clear();
        cameraItems.clear();
        playerArms.clear();
        worldTexts.clear();
        cameraTexts.clear();
        java.util.Arrays.fill(wriSpaces, null);
        activeEnqueueSpaceIndex = 0;
        activeWorldEntitySpaceIndex = 0;
        uiEntities.clear();
        hudLayerUiEntities.clear();
        clearPendingWorldEntities();
        itemStateCursor = 0;
        blockStateCursor = 0;
        Mc264BlockScene.endFrame();
        Mc264HudPhases.clearPendingHud2dMaps();
    }

    /** Clears queued commands and level-scoped caches on world change or disconnect. */
    public void reset() {
        endFrame();
        stackCache.clear();
        previewEntities.clear();
        previewEntityLevel = null;
        clearEntityPreviews();
        itemStatePool.clear();
        blockStatePool.clear();
        warnedWorldFail = false;
        warnedEntityFail = false;
        warnedEntityPhaseLate = false;
        Mc264BlockScene.reset();
    }

    @Override
    public void close() {
        reset();
        Mc264BlockScene.close();
        entityTypeByHash.clear();
        indexedEntityTypeCount = -1;
        blockByHash.clear();
        indexedBlockCount = -1;
        blockModelResolver = null;
        boundModelManager = null;
        if (entityGuiRenderer != null) {
            entityGuiRenderer.close();
            entityGuiRenderer = null;
        }
        entityGuiState = null;
        boundFrd = null;
        boundErd = null;
        if (worldProjBuf != null) {
            worldProjBuf.close();
            worldProjBuf = null;
        }
    }
}
