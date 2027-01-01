package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ServerPolicyCodec;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerTickRateManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityProcessor;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.boss.enderdragon.EnderDragonPart;
import net.minecraft.world.entity.decoration.BlockAttachedEntity;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.minecart.MinecartCommandBlock;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.GameMasterBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.piston.MovingPistonBlock;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.LevelTicks;
import net.minecraft.world.ticks.SavedTick;
import net.minecraft.world.ticks.ScheduledTick;

/**
 * Box operations and world control for mods without {@code .Host}:
 * {@code WorldWrite.region_clone} / {@code region_fill}, {@code WorldRead.region_diff} /
 * {@code region_first_block}, {@code WorldWrite.tick_hold}, and {@code WorldWrite.world_save} /
 * {@code WorldRead.world_save_state}.
 *
 * <p>Every box operation runs within its call on the server thread, is limited to
 * {@link ServerPolicyCodec#REGION_MAX_BLOCKS} blocks, checks all its arguments and chunks before the
 * first change, and never loads a chunk. Blocks are written like {@code /clone ... strict}: no
 * neighbor updates, drops, or placement logic.
 */
public final class Mc264WorldRegions {
    /** {@code setBlock} flags of {@code /clone ... strict} and {@code /fill ... strict}. */
    private static final int STRICT = Block.UPDATE_CLIENTS | Block.UPDATE_SKIP_ALL_SIDEEFFECTS;

    private static final TickHold HOLD = new TickHold();
    private static final SaveQueue SAVES = new SaveQueue();

    private Mc264WorldRegions() {}

    // ---------------------------------------------------------------------------------------------
    // Geometry (no Minecraft classes, shared with the tests)
    // ---------------------------------------------------------------------------------------------

    /** A box of blocks with its lowest corner and sizes, as sent in the first 28 bytes of a region request. */
    record Box(int dim, int x, int y, int z, int sx, int sy, int sz) {
        static Box read(byte[] in) {
            return new Box(
                HostCallCodec.getLe32(in, 0), HostCallCodec.getLe32(in, 4), HostCallCodec.getLe32(in, 8),
                HostCallCodec.getLe32(in, 12), HostCallCodec.getLe32(in, 16), HostCallCodec.getLe32(in, 20),
                HostCallCodec.getLe32(in, 24));
        }

        /** Returns {@code true} for sizes of at least 1, a bounded volume, and corners inside the {@code int} range. */
        boolean valid() {
            int max = ServerPolicyCodec.REGION_MAX_BLOCKS;
            // Sizes are unsigned on the wire, so an oversized one is negative here.
            if (sx < 1 || sy < 1 || sz < 1 || sx > max || sy > max || sz > max) return false;
            if ((long) sx * sy * sz > max) return false;
            return fits(x, sx) && fits(y, sy) && fits(z, sz);
        }

        private static boolean fits(int lo, int size) {
            return (long) lo + size - 1L <= Integer.MAX_VALUE;
        }

        int volume() {
            return sx * sy * sz;
        }

        /** Returns the place of a block of this box in the order X, Z, Y. */
        int index(int bx, int by, int bz) {
            return ((by - y) * sz + (bz - z)) * sx + (bx - x);
        }

        int maxX() {
            return x + sx - 1;
        }

        int maxY() {
            return y + sy - 1;
        }

        int maxZ() {
            return z + sz - 1;
        }

        boolean contains(int px, int py, int pz) {
            return px >= x && px <= maxX() && py >= y && py <= maxY() && pz >= z && pz <= maxZ();
        }

        boolean overlaps(Box o) {
            return dim == o.dim && x <= o.maxX() && o.x <= maxX() && y <= o.maxY() && o.y <= maxY()
                && z <= o.maxZ() && o.z <= maxZ();
        }
    }

    /** Where the blocks and points of {@code src} land when it is turned and placed at {@code dst}. */
    record Placement(Box src, Box dst, int rotation) {
        /** Returns the placement, or {@code null} when a box or the rotation is not valid. */
        static Placement of(Box src, int dim, int x, int y, int z, int rotation) {
            if (!src.valid() || rotation < 0 || rotation > 3) return null;
            boolean turned = (rotation & 1) != 0;
            Box dst = new Box(dim, x, y, z, turned ? src.sz : src.sx, src.sy, turned ? src.sx : src.sz);
            return dst.valid() ? new Placement(src, dst, rotation) : null;
        }

        int blockX(int px, int pz) {
            int lx = px - src.x;
            int lz = pz - src.z;
            return dst.x + switch (rotation) {
                case 1 -> src.sz - 1 - lz;
                case 2 -> src.sx - 1 - lx;
                case 3 -> lz;
                default -> lx;
            };
        }

        int blockZ(int px, int pz) {
            int lx = px - src.x;
            int lz = pz - src.z;
            return dst.z + switch (rotation) {
                case 1 -> lx;
                case 2 -> src.sz - 1 - lz;
                case 3 -> src.sx - 1 - lx;
                default -> lz;
            };
        }

        int blockY(int py) {
            return dst.y + (py - src.y);
        }

        double pointX(double px, double pz) {
            double lx = px - src.x;
            double lz = pz - src.z;
            return dst.x + switch (rotation) {
                case 1 -> src.sz - lz;
                case 2 -> src.sx - lx;
                case 3 -> lz;
                default -> lx;
            };
        }

        double pointZ(double px, double pz) {
            double lx = px - src.x;
            double lz = pz - src.z;
            return dst.z + switch (rotation) {
                case 1 -> lx;
                case 2 -> src.sz - lz;
                case 3 -> src.sx - lx;
                default -> lz;
            };
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Host calls
    // ---------------------------------------------------------------------------------------------

    private static int checkArgs(byte[] in, int inLen, int want, byte[] out, int outCap, int reply) {
        if (inLen != want || (want > 0 && (in == null || in.length < want))) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < reply || out.length < reply) return HostCallCodec.HC_ERR_TOO_SMALL;
        return 0;
    }

    private static MinecraftServer serverNow(Mc264Adapter ad) {
        if (ad == null || ad.isServerStoppingOrStopped()) return null;
        MinecraftServer srv = ad.server();
        return srv != null && srv.isSameThread() && !Mc264StagedChunkGen.isInChunkGen(ad) ? srv : null;
    }

    /** Handles {@link ServerPolicyCodec#SYNC_OP_REGION_CLONE}. */
    static int hcRegionClone(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        int bad = checkArgs(in, inLen, ServerPolicyCodec.REGION_CLONE_REQ_BYTES, out, outCap, ServerPolicyCodec.REGION_CLONE_RESP_BYTES);
        if (bad != 0) return bad;
        int flags = HostCallCodec.getLe32(in, 48);
        Placement p = readPlacement(in);
        if (p == null || (flags & ~ServerPolicyCodec.REGION_CLONE_FLAGS_MASK) != 0) {
            return replyClone(out, ServerPolicyCodec.REGION_ERR_BAD_ARG, 0, 0);
        }
        if (p.src().overlaps(p.dst())) return replyClone(out, ServerPolicyCodec.REGION_ERR_OVERLAP, 0, 0);
        if (serverNow(ad) == null) return replyClone(out, ServerPolicyCodec.REGION_ERR_UNAVAILABLE, 0, 0);
        boolean entities = (flags & ServerPolicyCodec.REGION_ENTITIES) != 0;
        ServerLevel from = ad.levelForDim(p.src().dim());
        ServerLevel to = ad.levelForDim(p.dst().dim());
        int ready = ready(from, p.src(), entities);
        if (ready == 0) ready = ready(to, p.dst(), entities);
        if (ready != 0) return replyClone(out, ready, 0, 0);
        return clone(from, to, p, flags, out);
    }

    /** Handles {@link ServerPolicyCodec#SYNC_OP_REGION_FILL}. */
    static int hcRegionFill(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        int bad = checkArgs(in, inLen, ServerPolicyCodec.REGION_FILL_REQ_BYTES, out, outCap, 8);
        if (bad != 0) return bad;
        Box b = Box.read(in);
        int stateId = HostCallCodec.getLe32(in, 28);
        int onlyId = HostCallCodec.getLe32(in, 32);
        if (!b.valid()) return replyI64(out, ServerPolicyCodec.REGION_ERR_BAD_ARG);
        if (serverNow(ad) == null) return replyI64(out, ServerPolicyCodec.REGION_ERR_UNAVAILABLE);
        ServerLevel lvl = ad.levelForDim(b.dim());
        int ready = ready(lvl, b, false);
        if (ready != 0) return replyI64(out, ready);
        BlockState state = ad.resolveBlockState(stateId, "region_fill");
        BlockState only = onlyId == ServerPolicyCodec.REGION_ANY_STATE ? null : ad.resolveBlockState(onlyId, "region_fill");
        if (state == null || (only == null && onlyId != ServerPolicyCodec.REGION_ANY_STATE)) {
            return replyI64(out, ServerPolicyCodec.REGION_ERR_BAD_ARG);
        }
        long changed = 0L;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        try {
            for (int y = b.y(); y <= b.maxY(); y++) {
                for (int z = b.z(); z <= b.maxZ(); z++) {
                    for (int x = b.x(); x <= b.maxX(); x++) {
                        BlockState cur = lvl.getBlockState(pos.set(x, y, z));
                        if (cur == state || (only != null && cur != only)) continue;
                        if (lvl.setBlock(pos.immutable(), state, STRICT)) changed++;
                    }
                }
            }
        } catch (RuntimeException e) {
            warn("region_fill", e);
            return replyI64(out, ServerPolicyCodec.REGION_ERR_UNAVAILABLE);
        }
        return replyI64(out, changed);
    }

    /** Handles {@link ServerPolicyCodec#SYNC_OP_REGION_DIFF}. */
    static int hcRegionDiff(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        int bad = checkArgs(in, inLen, ServerPolicyCodec.REGION_DIFF_REQ_BYTES, out, outCap, 8);
        if (bad != 0) return bad;
        int flags = HostCallCodec.getLe32(in, 48);
        int ignoreId = HostCallCodec.getLe32(in, 52);
        Placement p = readPlacement(in);
        if (p == null || (flags & ~ServerPolicyCodec.REGION_SKIP_AIR) != 0) return replyI64(out, ServerPolicyCodec.REGION_BAD_ARG);
        if (serverNow(ad) == null) return replyI64(out, ServerPolicyCodec.REGION_UNAVAILABLE);
        ServerLevel la = ad.levelForDim(p.src().dim());
        ServerLevel lb = ad.levelForDim(p.dst().dim());
        int ready = ready(la, p.src(), false);
        if (ready == 0) ready = ready(lb, p.dst(), false);
        if (ready != 0) return replyI64(out, readCode(ready));
        boolean any = ignoreId == ServerPolicyCodec.REGION_ANY_STATE;
        BlockState ignore = any ? null : ad.resolveBlockState(ignoreId, "region_diff");
        if (ignore == null && !any) return replyI64(out, ServerPolicyCodec.REGION_BAD_ARG);
        try {
            return replyI64(out, diff(la, lb, p, (flags & ServerPolicyCodec.REGION_SKIP_AIR) != 0, ignore));
        } catch (RuntimeException e) {
            warn("region_diff", e);
            return replyI64(out, ServerPolicyCodec.REGION_UNAVAILABLE);
        }
    }

    /** Handles {@link ServerPolicyCodec#SYNC_OP_REGION_FIRST_BLOCK}. */
    static int hcRegionFirstBlock(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        int bad = checkArgs(in, inLen, ServerPolicyCodec.REGION_FIRST_BLOCK_REQ_BYTES, out, outCap, 8);
        if (bad != 0) return bad;
        Box b = Box.read(in);
        int ignoreId = HostCallCodec.getLe32(in, 28);
        if (!b.valid()) return replyI64(out, ServerPolicyCodec.REGION_BAD_ARG);
        if (serverNow(ad) == null) return replyI64(out, ServerPolicyCodec.REGION_UNAVAILABLE);
        ServerLevel lvl = ad.levelForDim(b.dim());
        int ready = ready(lvl, b, false);
        if (ready != 0) return replyI64(out, readCode(ready));
        boolean any = ignoreId == ServerPolicyCodec.REGION_ANY_STATE;
        BlockState ignore = any ? null : ad.resolveBlockState(ignoreId, "region_first_block");
        if (ignore == null && !any) return replyI64(out, ServerPolicyCodec.REGION_BAD_ARG);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        long index = 0L;
        for (int y = b.y(); y <= b.maxY(); y++) {
            for (int z = b.z(); z <= b.maxZ(); z++) {
                for (int x = b.x(); x <= b.maxX(); x++, index++) {
                    BlockState s = lvl.getBlockState(pos.set(x, y, z));
                    if (!s.isAir() && s != ignore) return replyI64(out, index);
                }
            }
        }
        return replyI64(out, ServerPolicyCodec.REGION_NONE);
    }

    /** Handles {@link ServerPolicyCodec#SYNC_OP_REGION_LOADED}. */
    static int hcRegionLoaded(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        int bad = checkArgs(in, inLen, ServerPolicyCodec.REGION_LOADED_REQ_BYTES, out, outCap, 1);
        if (bad != 0) return bad;
        Box b = Box.read(in);
        int entities = HostCallCodec.getLe32(in, 28);
        out[0] = 0;
        if (b.valid() && (entities == 0 || entities == 1) && serverNow(ad) != null
            && ready(ad.levelForDim(b.dim()), b, entities == 1) == 0) {
            out[0] = 1;
        }
        return 1;
    }

    /** Handles {@link ServerPolicyCodec#SYNC_OP_TICK_HOLD}. */
    static int hcTickHold(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        int bad = checkArgs(in, inLen, ServerPolicyCodec.TICK_HOLD_REQ_BYTES, out, outCap, 1);
        if (bad != 0) return bad;
        int slot = HostCallCodec.getLe32(in, 0);
        int ticks = HostCallCodec.getLe32(in, 4);
        out[0] = 0;
        if (slot < 0 || slot >= HostCallCodec.CHUNK_TICKET_MAX_SLOTS) return 1;
        if (ticks < 0 || ticks > ServerPolicyCodec.TICK_HOLD_MAX_TICKS) return 1;
        if (ad == null || ad.isServerStoppingOrStopped()) return 1;
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || srv.tickRateManager() == null) return 1;
        HOLD.set(slot, ticks, srv.getTickCount(), new ServerTime(srv.tickRateManager()));
        out[0] = 1;
        return 1;
    }

    /** Handles {@link ServerPolicyCodec#SYNC_OP_WORLD_SAVE}. */
    static int hcWorldSave(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        int bad = checkArgs(in, inLen, 0, out, outCap, 8);
        if (bad != 0) return bad;
        MinecraftServer srv = ad == null || ad.isServerStoppingOrStopped() ? null : ad.server();
        boolean ok = srv != null && srv.isSameThread() && srv.isRunning() && !srv.isStopped();
        return replyI64(out, ok ? SAVES.request() : 0L);
    }

    /** Handles {@link ServerPolicyCodec#SYNC_OP_WORLD_SAVE_STATE}. */
    static int hcWorldSaveState(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        int bad = checkArgs(in, inLen, 0, out, outCap, ServerPolicyCodec.WORLD_SAVE_STATE_RESP_BYTES);
        if (bad != 0) return bad;
        SAVES.encode(out);
        return ServerPolicyCodec.WORLD_SAVE_STATE_RESP_BYTES;
    }

    private static Placement readPlacement(byte[] in) {
        return Placement.of(
            Box.read(in), HostCallCodec.getLe32(in, 28), HostCallCodec.getLe32(in, 32), HostCallCodec.getLe32(in, 36),
            HostCallCodec.getLe32(in, 40), HostCallCodec.getLe32(in, 44));
    }

    private static int replyClone(byte[] out, int status, int blocks, int entities) {
        HostCallCodec.putLe32(out, 0, status);
        HostCallCodec.putLe32(out, 4, blocks);
        HostCallCodec.putLe32(out, 8, entities);
        return ServerPolicyCodec.REGION_CLONE_RESP_BYTES;
    }

    private static int replyI64(byte[] out, long v) {
        HostCallCodec.putLe64(out, 0, v);
        return 8;
    }

    private static long readCode(int status) {
        return status == ServerPolicyCodec.REGION_ERR_BAD_ARG ? ServerPolicyCodec.REGION_BAD_ARG : ServerPolicyCodec.REGION_UNLOADED;
    }

    private static void warn(String what, Throwable e) {
        System.err.println("[marrow] " + what + " failed: " + e);
    }

    // ---------------------------------------------------------------------------------------------
    // Blocks
    // ---------------------------------------------------------------------------------------------

    /** Returns 0 when every chunk of {@code b} is loaded (with its entities when asked), or the error status. */
    private static int ready(ServerLevel lvl, Box b, boolean entities) {
        if (lvl == null) return ServerPolicyCodec.REGION_ERR_NOT_LOADED;
        if (!lvl.isInValidBounds(new BlockPos(b.x(), b.y(), b.z()))
            || !lvl.isInValidBounds(new BlockPos(b.maxX(), b.maxY(), b.maxZ()))) {
            return ServerPolicyCodec.REGION_ERR_BAD_ARG;
        }
        for (int cx = b.x() >> 4; cx <= b.maxX() >> 4; cx++) {
            for (int cz = b.z() >> 4; cz <= b.maxZ() >> 4; cz++) {
                if (lvl.getChunkSource().getChunkNow(cx, cz) == null
                    || (entities && !lvl.areEntitiesLoaded(ChunkPos.pack(cx, cz)))) {
                    return ServerPolicyCodec.REGION_ERR_NOT_LOADED;
                }
            }
        }
        return 0;
    }

    private static Rotation rotation(int r) {
        return switch (r) {
            case 1 -> Rotation.CLOCKWISE_90;
            case 2 -> Rotation.CLOCKWISE_180;
            case 3 -> Rotation.COUNTERCLOCKWISE_90;
            default -> Rotation.NONE;
        };
    }

    private static int clone(ServerLevel from, ServerLevel to, Placement p, int flags, byte[] out) {
        boolean skipAir = (flags & ServerPolicyCodec.REGION_SKIP_AIR) != 0;
        boolean operator = (flags & ServerPolicyCodec.REGION_ALLOW_OPERATOR) != 0;
        Box s = p.src();
        Rotation rot = rotation(p.rotation());
        List<CompoundTag> copies = new ArrayList<>();
        List<Entity> made = new ArrayList<>();
        int blocks = 0;
        try {
            // Everything that can refuse the copy is read before the first change.
            BlockState[] states = new BlockState[s.volume()];
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            int i = 0;
            for (int y = s.y(); y <= s.maxY(); y++) {
                for (int z = s.z(); z <= s.maxZ(); z++) {
                    for (int x = s.x(); x <= s.maxX(); x++) {
                        BlockState st = from.getBlockState(pos.set(x, y, z));
                        if (!operator && st.getBlock() instanceof GameMasterBlock) {
                            return replyClone(out, ServerPolicyCodec.REGION_ERR_OPERATOR, 0, 0);
                        }
                        states[i++] = st;
                    }
                }
            }
            if ((flags & ServerPolicyCodec.REGION_ENTITIES) != 0) {
                List<Entity> roots = entitiesIn(from, s);
                if (!operator && roots.stream().flatMap(Entity::getSelfAndPassengers).anyMatch(Mc264WorldRegions::isOperatorOnly)) {
                    return replyClone(out, ServerPolicyCodec.REGION_ERR_OPERATOR, 0, 0);
                }
                for (Entity e : roots) {
                    TagValueOutput tag = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, from.registryAccess());
                    if (!e.saveAsPassenger(tag)) return replyClone(out, ServerPolicyCodec.REGION_ERR_ENTITY, 0, 0);
                    copies.add(tag.buildResult());
                }
                moveEntityData(copies, p);
            }

            i = 0;
            for (int y = s.y(); y <= s.maxY(); y++) {
                for (int z = s.z(); z <= s.maxZ(); z++) {
                    for (int x = s.x(); x <= s.maxX(); x++) {
                        BlockState st = states[i++];
                        if (skipAir && st.isAir()) continue;
                        BlockPos at = new BlockPos(p.blockX(x, z), p.blockY(y), p.blockZ(x, z));
                        BlockState turned = st.rotate(rot);
                        // An old block entity of the same type would otherwise stay and keep its data.
                        if (to.getBlockState(at).hasBlockEntity()) to.setBlock(at, Blocks.BARRIER.defaultBlockState(), STRICT);
                        to.setBlock(at, turned, STRICT);
                        blocks++;
                        if (st.hasBlockEntity()) copyBlockEntity(from, new BlockPos(x, y, z), to, at, rot);
                    }
                }
            }
            copyTicks(from, to, p, states, skipAir);

            EntitySpawnRequest request = new EntitySpawnRequest(EntitySpawnReason.LOAD, true);
            int entities = 0;
            for (CompoundTag tag : copies) {
                Entity root = EntityType.loadEntityRecursive(tag, to, request, EntityProcessor.NOP);
                int want = countEntities(tag);
                List<Entity> all = root == null ? List.of() : root.getSelfAndPassengers().toList();
                for (Entity e : all) turn(e, rot);
                made.addAll(all);
                if (all.size() != want || !Mc264SpawnHooks.tryAddFreshEntityWithPassengersChecked(to, root)
                    || !all.stream().allMatch(e -> to.getEntity(e.getUUID()) == e)) {
                    discard(made);
                    return replyClone(out, ServerPolicyCodec.REGION_ERR_ENTITY, blocks, 0);
                }
                entities += want;
            }
            return replyClone(out, ServerPolicyCodec.REGION_OK, blocks, entities);
        } catch (RuntimeException e) {
            warn("region_clone", e);
            discard(made);
            return replyClone(out, ServerPolicyCodec.REGION_ERR_UNAVAILABLE, blocks, 0);
        }
    }

    private static void copyBlockEntity(ServerLevel from, BlockPos src, ServerLevel to, BlockPos dst, Rotation rot) {
        BlockEntity a = from.getBlockEntity(src);
        if (a == null) return;
        BlockEntity b = to.getBlockEntity(dst);
        if (b == null && a instanceof PistonMovingBlockEntity m) {
            // The block makes none by itself: a piston puts it there.
            b = MovingPistonBlock.newMovingBlockEntity(dst, to.getBlockState(dst), m.getMovedState().rotate(rot),
                rot.rotate(m.getDirection()), m.isExtending(), m.isSourcePiston());
            to.setBlockEntity(b);
        }
        if (b == null) return;
        b.loadCustomOnly(TagValueInput.create(ProblemReporter.DISCARDING, to.registryAccess(), turnedData(from, a, rot)));
        b.setComponents(a.components());
        b.setChanged();
    }

    /** Returns the saved data of {@code a} as it is in a copy turned by {@code rot}. */
    private static CompoundTag turnedData(ServerLevel lvl, BlockEntity a, Rotation rot) {
        CompoundTag tag = a.saveCustomOnly(lvl.registryAccess());
        if (rot != Rotation.NONE && a instanceof PistonMovingBlockEntity m) {
            tag.store("blockState", BlockState.CODEC, m.getMovedState().rotate(rot));
            tag.putByte("facing", (byte) rot.rotate(m.getDirection()).get3DDataValue());
        }
        return tag;
    }

    private static void copyTicks(ServerLevel from, ServerLevel to, Placement p, BlockState[] states, boolean skipAir) {
        Box s = p.src();
        Box d = p.dst();
        // What the destination had planned would fire in the copy, or keep a copied tick out.
        BitSet kept = new BitSet();
        if (skipAir) {
            int i = 0;
            for (int y = s.y(); y <= s.maxY(); y++) {
                for (int z = s.z(); z <= s.maxZ(); z++) {
                    for (int x = s.x(); x <= s.maxX(); x++, i++) {
                        if (states[i].isAir()) kept.set(d.index(p.blockX(x, z), p.blockY(y), p.blockZ(x, z)));
                    }
                }
            }
        }
        Predicate<BlockPos> written = at -> d.contains(at.getX(), at.getY(), at.getZ()) && !kept.get(d.index(at.getX(), at.getY(), at.getZ()));
        for (int cx = d.x() >> 4; cx <= d.maxX() >> 4; cx++) {
            for (int cz = d.z() >> 4; cz <= d.maxZ() >> 4; cz++) {
                LevelChunk chunk = to.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;
                if (chunk.getBlockTicks() instanceof LevelChunkTicks<?> t) clearTicks(t, to.getGameTime(), written);
                if (chunk.getFluidTicks() instanceof LevelChunkTicks<?> t) clearTicks(t, to.getGameTime(), written);
            }
        }
        for (int cx = s.x() >> 4; cx <= s.maxX() >> 4; cx++) {
            for (int cz = s.z() >> 4; cz <= s.maxZ() >> 4; cz++) {
                LevelChunk chunk = from.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;
                copyTicks(chunk.getBlockTicks(), from, to.getBlockTicks(), to, p, states, skipAir);
                copyTicks(chunk.getFluidTicks(), from, to.getFluidTicks(), to, p, states, skipAir);
            }
        }
    }

    /**
     * Returns the ticks planned in {@code b} in the order in which they would run. A chunk that is
     * loaded but not ticking still keeps those from disk apart, and {@code getAll} leaves them out.
     */
    static <T> List<SavedTick<T>> ticksIn(LevelChunkTicks<T> ticks, long time, Box b) {
        return ticks.pack(time).stream().filter(t -> b.contains(t.pos().getX(), t.pos().getY(), t.pos().getZ())).toList();
    }

    /** Removes the planned ticks at positions for which {@code at} holds. */
    static <T> void clearTicks(LevelChunkTicks<T> ticks, long time, Predicate<BlockPos> at) {
        if (ticks.count() == 0 || ticks.pack(time).stream().noneMatch(t -> at.test(t.pos()))) return;
        // Ticks from disk can only be removed once they wait with the others.
        ticks.unpack(time);
        ticks.removeIf(t -> at.test(t.pos()));
    }

    private static <T> void copyTicks(Object chunkTicks, ServerLevel from, LevelTicks<T> to, ServerLevel lvl, Placement p, BlockState[] states, boolean skipAir) {
        if (!(chunkTicks instanceof LevelChunkTicks<?> ticks) || ticks.count() == 0) return;
        @SuppressWarnings("unchecked")
        LevelChunkTicks<T> typed = (LevelChunkTicks<T>) ticks;
        Box s = p.src();
        // The order within a tick is part of how a machine behaves, so copies keep it.
        for (SavedTick<T> t : ticksIn(typed, from.getGameTime(), s)) {
            BlockPos at = t.pos();
            if (skipAir && states[s.index(at.getX(), at.getY(), at.getZ())].isAir()) continue;
            BlockPos dst = new BlockPos(p.blockX(at.getX(), at.getZ()), p.blockY(at.getY()), p.blockZ(at.getX(), at.getZ()));
            to.schedule(new ScheduledTick<>(t.type(), dst, lvl.getGameTime() + t.delay(), t.priority(), lvl.nextSubTickCount()));
        }
    }

    private static long diff(ServerLevel la, ServerLevel lb, Placement p, boolean skipAir, BlockState ignore) {
        Box a = p.src();
        Rotation rot = rotation(p.rotation());
        BlockPos.MutableBlockPos pa = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos pb = new BlockPos.MutableBlockPos();
        long index = 0L;
        for (int y = a.y(); y <= a.maxY(); y++) {
            for (int z = a.z(); z <= a.maxZ(); z++) {
                for (int x = a.x(); x <= a.maxX(); x++, index++) {
                    BlockState sa = la.getBlockState(pa.set(x, y, z));
                    if ((skipAir && sa.isAir()) || sa == ignore) continue;
                    BlockState sb = lb.getBlockState(pb.set(p.blockX(x, z), p.blockY(y), p.blockZ(x, z)));
                    if (sb != sa.rotate(rot)) return index;
                    if (sa.hasBlockEntity() && !sameBlockEntity(la, la.getBlockEntity(pa), lb, lb.getBlockEntity(pb), rot)) return index;
                }
            }
        }
        return ServerPolicyCodec.REGION_NONE;
    }

    private static boolean sameBlockEntity(ServerLevel la, BlockEntity a, ServerLevel lb, BlockEntity b, Rotation rot) {
        if (a == null || b == null) return a == b;
        return a.components().equals(b.components())
            && turnedData(la, a, rot).equals(b.saveCustomOnly(lb.registryAccess()));
    }

    // ---------------------------------------------------------------------------------------------
    // Entities
    // ---------------------------------------------------------------------------------------------

    /** Returns the entities at the bottom of their stack whose block position lies in {@code b}, without players. */
    private static List<Entity> entitiesIn(ServerLevel lvl, Box b) {
        AABB near = new AABB(b.x() - 1.0, b.y() - 1.0, b.z() - 1.0, b.maxX() + 2.0, b.maxY() + 2.0, b.maxZ() + 2.0);
        return lvl.getEntities((Entity) null, near, e -> {
            if (e.isPassenger() || e.isRemoved() || e instanceof Player || e instanceof EnderDragonPart) return false;
            BlockPos at = e instanceof BlockAttachedEntity h ? h.getPos() : e.blockPosition();
            return e.getType().canSerialize() && b.contains(at.getX(), at.getY(), at.getZ());
        });
    }

    private static boolean isOperatorOnly(Entity e) {
        return e instanceof MinecartCommandBlock
            || (e instanceof FallingBlockEntity f && f.getBlockState().getBlock() instanceof GameMasterBlock);
    }

    /**
     * Gives the saved entities new UUIDs and the place they have in the copy. Block positions that an
     * entity keeps in its own data (its bed, home, hive, or the block it hangs on) move along when
     * they lie in the region, and a leash moves along when its other end is copied too.
     */
    static void moveEntityData(List<CompoundTag> roots, Placement p) {
        Map<UUID, UUID> ids = new HashMap<>();
        for (CompoundTag tag : roots) renameEntities(tag, ids);
        for (CompoundTag tag : roots) moveEntityData(tag, p, ids);
    }

    private static void renameEntities(CompoundTag tag, Map<UUID, UUID> ids) {
        UUID fresh = UUID.randomUUID();
        tag.read("UUID", UUIDUtil.CODEC).ifPresent(old -> ids.put(old, fresh));
        tag.store("UUID", UUIDUtil.CODEC, fresh);
        for (CompoundTag rider : riders(tag)) renameEntities(rider, ids);
    }

    private static void moveEntityData(CompoundTag tag, Placement p, Map<UUID, UUID> ids) {
        tag.read("Pos", Vec3.CODEC).ifPresent(at -> tag.store("Pos", Vec3.CODEC,
            new Vec3(p.pointX(at.x, at.z), at.y - p.src().y() + p.dst().y(), p.pointZ(at.x, at.z))));
        for (String key : List.copyOf(tag.keySet())) {
            if (!(tag.get(key) instanceof IntArrayTag array) || array.size() != 3) continue;
            int[] at = array.getAsIntArray();
            int[] moved = movedPos(at, p);
            if (moved != null) {
                tag.putIntArray(key, moved);
            } else if (key.equals("sleeping_pos")) {
                // Loading would put the copy back into the bed outside the region.
                tag.remove(key);
            }
        }
        for (Tag seat : tag.getListOrEmpty(MarrowEntity.KEY_SAVED_SEATS)) {
            if (!(seat instanceof CompoundTag entry)) continue;
            UUID rider = ids.get(new UUID(entry.getLongOr("u0", 0L), entry.getLongOr("u1", 0L)));
            if (rider == null) continue;
            entry.putLong("u0", rider.getMostSignificantBits());
            entry.putLong("u1", rider.getLeastSignificantBits());
        }
        Tag leash = tag.get("leash");
        if (leash instanceof CompoundTag held) {
            UUID holder = held.read("UUID", UUIDUtil.CODEC).map(ids::get).orElse(null);
            if (holder != null) held.store("UUID", UUIDUtil.CODEC, holder);
            else tag.remove("leash");
        } else if (leash instanceof IntArrayTag knot && knot.size() == 3) {
            int[] at = knot.getAsIntArray();
            if (!p.dst().contains(at[0], at[1], at[2])) tag.remove("leash");
        }
        for (CompoundTag rider : riders(tag)) moveEntityData(rider, p, ids);
    }

    private static int[] movedPos(int[] at, Placement p) {
        if (!p.src().contains(at[0], at[1], at[2])) return null;
        return new int[] {p.blockX(at[0], at[2]), p.blockY(at[1]), p.blockZ(at[0], at[2])};
    }

    private static List<CompoundTag> riders(CompoundTag tag) {
        ListTag list = tag.getListOrEmpty("Passengers");
        List<CompoundTag> out = new ArrayList<>(list.size());
        for (Tag t : list) {
            if (t instanceof CompoundTag c) out.add(c);
        }
        return out;
    }

    private static int countEntities(CompoundTag tag) {
        int n = 1;
        for (CompoundTag rider : riders(tag)) n += countEntities(rider);
        return n;
    }

    private static void turn(Entity e, Rotation rot) {
        if (rot == Rotation.NONE) return;
        float before = e.getYRot();
        float yaw = e.rotate(rot);
        Vec3 v = e.getDeltaMovement();
        e.setDeltaMovement(switch (rot) {
            case CLOCKWISE_90 -> new Vec3(-v.z, v.y, v.x);
            case CLOCKWISE_180 -> new Vec3(-v.x, v.y, -v.z);
            default -> new Vec3(v.z, v.y, -v.x);
        });
        // Paintings and frames take their position and yaw from the block and side they hang on.
        if (e instanceof BlockAttachedEntity) return;
        float head = e.getYHeadRot() + (yaw - before);
        float body = e instanceof LivingEntity le ? le.yBodyRot + (yaw - before) : yaw;
        e.snapTo(e.getX(), e.getY(), e.getZ(), yaw, e.getXRot());
        e.setYHeadRot(head);
        e.setYBodyRot(body);
    }

    private static void discard(List<Entity> made) {
        for (Entity e : made) {
            if (!e.isRemoved()) e.discard();
        }
        made.clear();
    }

    // ---------------------------------------------------------------------------------------------
    // Time and saving
    // ---------------------------------------------------------------------------------------------

    /** The parts of {@link ServerTickRateManager} that {@link TickHold} uses. */
    interface GameTime {
        boolean frozen();

        void setFrozen(boolean frozen);

        /** Ends a running sprint and step. A sprint then goes back to the frozen state from before it. */
        void endRuns();
    }

    private record ServerTime(ServerTickRateManager trm) implements GameTime {
        @Override
        public boolean frozen() {
            return trm.isFrozen();
        }

        @Override
        public void setFrozen(boolean frozen) {
            trm.setFrozen(frozen);
        }

        @Override
        public void endRuns() {
            trm.stopSprinting(null);
            trm.stopStepping();
        }
    }

    /** Leases of {@code WorldWrite.tick_hold}, one for each mod slot. Time stands still while one is left. */
    static final class TickHold {
        private final Map<Integer, Long> until = new HashMap<>();
        private boolean held;
        private boolean frozenBefore;

        synchronized void set(int slot, int ticks, long now, GameTime time) {
            if (ticks == 0) until.remove(slot);
            else until.put(slot, now + ticks);
            apply(time);
        }

        /** Drops the lease of a mod. Without {@code time}, the next {@link #tick} lets go of the freeze. */
        synchronized void clearSlot(int slot, GameTime time) {
            if (until.remove(slot) != null && time != null) apply(time);
        }

        /** Runs at the end of every server tick, after the mods had the chance to renew their leases. */
        synchronized void tick(long now, GameTime time) {
            until.values().removeIf(end -> now >= end);
            apply(time);
        }

        synchronized void releaseAll(GameTime time) {
            until.clear();
            apply(time);
        }

        synchronized void forget() {
            until.clear();
            held = false;
        }

        synchronized boolean isHeld() {
            return held;
        }

        private void apply(GameTime time) {
            if (until.isEmpty()) {
                if (held) {
                    held = false;
                    if (time.frozen() != frozenBefore) time.setFrozen(frozenBefore);
                }
                return;
            }
            time.endRuns();
            if (!held) {
                held = true;
                frozenBefore = time.frozen();
            } else if (!time.frozen()) {
                // An operator let time go on, so it goes on when the hold ends.
                frozenBefore = false;
            }
            if (!time.frozen()) time.setFrozen(true);
        }
    }

    /** Requests of {@code WorldWrite.world_save}: all requests until a save begins share its ticket. */
    static final class SaveQueue {
        private long last;
        private long pending;
        private long writing;
        private long done;
        private boolean ok;
        /** The ticks of the last saves, overwritten in turn. */
        private final long[] ticks = new long[ServerPolicyCodec.WORLD_SAVE_MAX_PER_WINDOW];
        private long count;

        synchronized long request() {
            if (pending == 0L) pending = ++last;
            return pending;
        }

        /** Saves when a request waits, not too many were written lately, and {@code ready} agrees. */
        void tick(long now, BooleanSupplier ready, BooleanSupplier save) {
            synchronized (this) {
                if (pending == 0L || writing != 0L) return;
                int oldest = (int) (count % ticks.length);
                if (count >= ticks.length && now - ticks[oldest] < ServerPolicyCodec.WORLD_SAVE_WINDOW_TICKS) return;
                if (!ready.getAsBoolean()) return;
                ticks[oldest] = now;
                count++;
                writing = pending;
                pending = 0L;
            }
            boolean saved = false;
            try {
                saved = save.getAsBoolean();
            } finally {
                synchronized (this) {
                    done = writing;
                    writing = 0L;
                    ok = saved;
                }
            }
        }

        synchronized void encode(byte[] out) {
            HostCallCodec.putLe64(out, 0, writing);
            HostCallCodec.putLe64(out, 8, done);
            HostCallCodec.putLe64(out, 16, ok ? 1L : 0L);
        }

        synchronized void reset() {
            last = 0L;
            pending = 0L;
            writing = 0L;
            done = 0L;
            ok = false;
            count = 0L;
        }
    }

    /** Ends expired holds and writes a requested save. Runs at the end of the server tick, outside native dispatch. */
    static void onServerTickAfter(Mc264Adapter ad, MinecraftServer srv) {
        if (ad == null || srv == null || !srv.isSameThread() || ad.isServerStoppingOrStopped()) return;
        long now = srv.getTickCount();
        if (srv.tickRateManager() != null) HOLD.tick(now, new ServerTime(srv.tickRateManager()));
        SAVES.tick(now, () -> canSave(ad, srv), () -> save(ad, srv));
    }

    private static boolean canSave(Mc264Adapter ad, MinecraftServer srv) {
        if (!srv.isRunning() || srv.isStopped() || srv.isCurrentlySaving() || Mc264WorldBackup.isSavePaused()) return false;
        if (ad.timelineSidecar.isJobActive() || ad.timelineSidecar.isFlushPending()) return false;
        HostCoreRuntime rt = ad.runtime();
        return rt != null && !rt.isInNativeDispatch() && !rt.isInHostCall();
    }

    /** Counts the chunks that the game could not write. */
    private static final AtomicLong CHUNK_SAVE_FAILURES = new AtomicLong();

    /** The game could not write a chunk or its entities. Safe on any thread. */
    static void onChunkSaveFailure() {
        CHUNK_SAVE_FAILURES.incrementAndGet();
    }

    private static boolean save(Mc264Adapter ad, MinecraftServer srv) {
        long failures = CHUNK_SAVE_FAILURES.get();
        try {
            // The game says true as soon as it has tried, and throws only for some failed chunks.
            if (!srv.saveEverything(true, true, true) || CHUNK_SAVE_FAILURES.get() != failures) return false;
            // The save hook has written the data of the mods. What it could not write is still waiting.
            HostCoreRuntime rt = ad.runtime();
            return rt != null && rt.flushDirtySaveBlobs();
        } catch (RuntimeException e) {
            warn("world_save", e);
            return false;
        }
    }

    /** Lets go of the hold of a mod slot that is disabled, reloaded, or quarantined. Safe on any thread. */
    static void clearSlot(Mc264Adapter ad, int slot) {
        MinecraftServer srv = ad != null && !ad.isServerStoppingOrStopped() ? ad.server() : null;
        boolean now = srv != null && srv.isSameThread() && srv.tickRateManager() != null;
        HOLD.clearSlot(slot, now ? new ServerTime(srv.tickRateManager()) : null);
    }

    /** Lets time go on before the server stops and drops requests that the stop itself fulfils. */
    static void onBeforeServerStop(MinecraftServer srv) {
        if (srv != null && srv.isSameThread() && srv.tickRateManager() != null) {
            HOLD.releaseAll(new ServerTime(srv.tickRateManager()));
        }
        reset();
    }

    /** Forgets every lease and request, for a new server. */
    static void reset() {
        HOLD.forget();
        SAVES.reset();
    }
}
