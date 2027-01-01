package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.ServerPolicyCodec;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.SavedTick;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickPriority;

/** Tests for {@link Mc264WorldRegions} that need no running server. */
public final class Mc264WorldRegionsTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static Mc264WorldRegions.Box box(int x, int y, int z, int sx, int sy, int sz) {
        return new Mc264WorldRegions.Box(0, x, y, z, sx, sy, sz);
    }

    private static void testBoxLimits() {
        check(box(0, 0, 0, 64, 64, 64).valid(), "64 cubed is the largest cube");
        check(!box(0, 0, 0, 64, 64, 65).valid(), "above the limit");
        check(!box(0, 0, 0, 0, 1, 1).valid() && !box(0, 0, 0, 1, -1, 1).valid(), "empty and negative sizes");
        check(!box(0, 0, 0, 65536, 65536, 1).valid() && !box(0, 0, 0, 262144, 262144, 262144).valid(), "no overflow");
        check(box(Integer.MAX_VALUE, 0, 0, 1, 1, 1).valid() && !box(Integer.MAX_VALUE, 0, 0, 2, 1, 1).valid(), "int range");
        check(box(0, 0, 0, 4, 4, 4).overlaps(box(3, 3, 3, 1, 1, 1)), "shared corner block");
        check(!box(0, 0, 0, 4, 4, 4).overlaps(box(4, 0, 0, 4, 4, 4)), "neighbors do not overlap");
        check(!box(0, 0, 0, 4, 4, 4).overlaps(new Mc264WorldRegions.Box(-1, 0, 0, 0, 4, 4, 4)), "other dimension");
    }

    private static void testPlacementIsOneToOneAndMatchesPoints() {
        Random rng = new Random(984);
        for (int round = 0; round < 400; round++) {
            Mc264WorldRegions.Box src = box(rng.nextInt(200) - 100, rng.nextInt(50), rng.nextInt(200) - 100,
                1 + rng.nextInt(7), 1 + rng.nextInt(4), 1 + rng.nextInt(7));
            int rot = round & 3;
            Mc264WorldRegions.Placement p = Mc264WorldRegions.Placement.of(src, 1, 500, 64, -300, rot);
            check(p != null && p.dst().volume() == src.volume(), "same volume");
            Set<Long> seen = new HashSet<>();
            for (int y = src.y(); y <= src.maxY(); y++) {
                for (int z = src.z(); z <= src.maxZ(); z++) {
                    for (int x = src.x(); x <= src.maxX(); x++) {
                        int bx = p.blockX(x, z);
                        int by = p.blockY(y);
                        int bz = p.blockZ(x, z);
                        check(p.dst().contains(bx, by, bz), "stays in the turned box");
                        check(seen.add((bx + 1000L) * 4_000_000L + (by + 1000L) * 2000L + bz + 1000L), "no two blocks land on one");
                        // The middle of a block is the middle of the block that it becomes.
                        check(p.pointX(x + 0.5, z + 0.5) == bx + 0.5 && p.pointZ(x + 0.5, z + 0.5) == bz + 0.5, "points follow blocks");
                    }
                }
            }
        }
        // A quarter turn clockwise brings north-west to north-east, like a structure block.
        Mc264WorldRegions.Placement cw = Mc264WorldRegions.Placement.of(box(0, 0, 0, 3, 1, 2), 0, 10, 0, 10, 1);
        check(cw.dst().sx() == 2 && cw.dst().sz() == 3, "sides swap");
        check(cw.blockX(0, 0) == 11 && cw.blockZ(0, 0) == 10, "north-west goes to north-east");
        check(Mc264WorldRegions.Placement.of(box(0, 0, 0, 1, 1, 1), 0, 0, 0, 0, 4) == null, "unknown rotation");
    }

    private static CompoundTag entity(UUID id, double x, double y, double z) {
        CompoundTag t = new CompoundTag();
        t.store("UUID", UUIDUtil.CODEC, id);
        t.store("Pos", Vec3.CODEC, new Vec3(x, y, z));
        return t;
    }

    private static void testEntityDataMoves() {
        Mc264WorldRegions.Placement p = Mc264WorldRegions.Placement.of(box(0, 64, 0, 8, 4, 8), 0, 100, 80, 200, 1);
        UUID horse = UUID.randomUUID();
        UUID rider = UUID.randomUUID();
        UUID llama = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        CompoundTag a = entity(horse, 1.5, 65.0, 2.25);
        CompoundTag onTop = entity(rider, 1.5, 66.0, 2.25);
        onTop.putIntArray("sleeping_pos", new int[] {50, 64, 50});
        ListTag riders = new ListTag();
        riders.add(onTop);
        a.put("Passengers", riders);
        ListTag seats = new ListTag();
        for (UUID who : List.of(rider, stranger)) {
            CompoundTag seat = new CompoundTag();
            seat.putInt("seat", 2);
            seat.putLong("u0", who.getMostSignificantBits());
            seat.putLong("u1", who.getLeastSignificantBits());
            seats.add(seat);
        }
        a.put(MarrowEntity.KEY_SAVED_SEATS, seats);
        a.putIntArray("home_pos", new int[] {7, 64, 0});
        a.putIntArray("hive_pos", new int[] {50, 64, 50});
        a.putIntArray("some_color", new int[] {1, 65, 1});
        CompoundTag b = entity(llama, 3.0, 64.0, 3.0);
        CompoundTag lead = new CompoundTag();
        lead.store("UUID", UUIDUtil.CODEC, horse);
        b.put("leash", lead);
        CompoundTag c = entity(UUID.randomUUID(), 4.0, 64.0, 4.0);
        CompoundTag lead2 = new CompoundTag();
        lead2.store("UUID", UUIDUtil.CODEC, stranger);
        c.put("leash", lead2);
        CompoundTag d = entity(UUID.randomUUID(), 4.0, 64.0, 4.0);
        d.putIntArray("leash", new int[] {2, 65, 1});
        CompoundTag e = entity(UUID.randomUUID(), 4.0, 64.0, 4.0);
        e.putIntArray("leash", new int[] {-1, 65, 1});

        // Where the copy goes, something else holds the lead.
        CompoundTag f = entity(UUID.randomUUID(), 4.0, 64.0, 4.0);
        f.putIntArray("leash", new int[] {101, 81, 201});

        Mc264WorldRegions.moveEntityData(List.of(a, b, c, d, e, f), p);

        UUID newHorse = a.read("UUID", UUIDUtil.CODEC).orElseThrow();
        check(!newHorse.equals(horse), "fresh UUID");
        check(a.read("Pos", Vec3.CODEC).orElseThrow().equals(new Vec3(100 + 8 - 2.25, 81.0, 201.5)), "turned position");
        check(List.of(107, 80, 207).equals(ints(a, "home_pos")), "home inside the region moves");
        check(List.of(50, 64, 50).equals(ints(a, "hive_pos")), "positions outside stay");
        check(List.of(1, 65, 1).equals(ints(a, "some_color")), "three numbers under another name are no position");
        CompoundTag moved = (CompoundTag) a.getListOrEmpty("Passengers").get(0);
        check(!moved.read("UUID", UUIDUtil.CODEC).orElseThrow().equals(rider), "riders get fresh UUIDs too");
        UUID newRider = moved.read("UUID", UUIDUtil.CODEC).orElseThrow();
        CompoundTag taken = (CompoundTag) a.getListOrEmpty(MarrowEntity.KEY_SAVED_SEATS).get(0);
        check(newRider.equals(new UUID(taken.getLongOr("u0", 0L), taken.getLongOr("u1", 0L))) && taken.getIntOr("seat", 0) == 2, "a rider keeps its seat");
        CompoundTag other = (CompoundTag) a.getListOrEmpty(MarrowEntity.KEY_SAVED_SEATS).get(1);
        check(stranger.equals(new UUID(other.getLongOr("u0", 0L), other.getLongOr("u1", 0L))), "the seat of somebody else stays");
        check(!moved.contains("sleeping_pos"), "a bed outside the region would pull the copy back");
        CompoundTag bLeash = (CompoundTag) b.get("leash");
        check(bLeash.read("UUID", UUIDUtil.CODEC).orElseThrow().equals(newHorse), "a leash follows the copied holder");
        check(!c.contains("leash"), "a leash to an entity that stays is dropped");
        check(List.of(106, 81, 202).equals(ints(d, "leash")), "a leash knot inside moves");
        check(!e.contains("leash"), "a leash knot outside is dropped");
        check(!f.contains("leash"), "also when it is inside the destination");
    }

    private static List<String> names(List<SavedTick<String>> ticks) {
        return ticks.stream().map(t -> t.type() + t.delay()).toList();
    }

    private static void testPlannedTicks() {
        Mc264WorldRegions.Box b = box(0, 64, 0, 4, 4, 4);
        check(b.index(0, 64, 0) == 0 && b.index(1, 64, 0) == 1 && b.index(0, 64, 1) == 4 && b.index(3, 67, 3) == 63, "X, then Z, then Y");
        // As read from disk: the chunk is loaded and does not tick yet.
        LevelChunkTicks<String> t = new LevelChunkTicks<>(List.of(
            new SavedTick<>("repeater", new BlockPos(1, 64, 1), 4, TickPriority.HIGH),
            new SavedTick<>("outside", new BlockPos(9, 64, 1), 2, TickPriority.NORMAL)));
        check(t.getAll().findAny().isEmpty(), "the game keeps them apart");
        check(names(Mc264WorldRegions.ticksIn(t, 100L, b)).equals(List.of("repeater4")), "ticks from disk are copied too");
        // Later ones follow in the order in which they were planned, whatever their time.
        t.schedule(new ScheduledTick<>("late", new BlockPos(2, 64, 1), 130L, TickPriority.NORMAL, 7L));
        t.schedule(new ScheduledTick<>("soon", new BlockPos(3, 64, 1), 103L, TickPriority.NORMAL, 8L));
        check(names(Mc264WorldRegions.ticksIn(t, 100L, b)).equals(List.of("repeater4", "late30", "soon3")), "order");

        Mc264WorldRegions.clearTicks(t, 100L, at -> at.getX() == 20);
        check(t.getAll().count() == 2L, "nothing there: ticks from disk stay as they are");
        Mc264WorldRegions.clearTicks(t, 100L, at -> at.getX() == 1 || at.getX() == 3);
        check(names(Mc264WorldRegions.ticksIn(t, 100L, b)).equals(List.of("late30")), "cleared, also from disk");
        check(t.hasScheduledTick(new BlockPos(9, 64, 1), "outside") && t.count() == 2, "others stay");
        t.schedule(new ScheduledTick<>("repeater", new BlockPos(1, 64, 1), 105L, TickPriority.HIGH, 9L));
        check(t.count() == 3, "a cleared place can be planned again");
    }

    private static List<Integer> ints(CompoundTag t, String key) {
        List<Integer> out = new ArrayList<>();
        for (int v : t.getIntArray(key).orElseThrow()) out.add(v);
        return out;
    }

    /** Game time with the rules of {@code ServerTickRateManager}. */
    private static final class FakeTime implements Mc264WorldRegions.GameTime {
        boolean frozen;
        boolean sprinting;
        boolean frozenBeforeSprint;
        int steps;
        int packets;

        @Override
        public boolean frozen() {
            return frozen;
        }

        @Override
        public void setFrozen(boolean f) {
            frozen = f;
            packets++;
        }

        @Override
        public boolean sprinting() {
            return sprinting;
        }

        @Override
        public boolean stepping() {
            return steps > 0;
        }

        @Override
        public void freezeAfterSprint(boolean f) {
            frozenBeforeSprint = f;
        }

        void sprint() {
            sprinting = true;
            frozenBeforeSprint = frozen;
            frozen = false;
        }

        void endSprint() {
            sprinting = false;
            frozen = frozenBeforeSprint;
        }
    }

    private static void testTickHold() {
        Mc264WorldRegions.TickHold h = new Mc264WorldRegions.TickHold();
        FakeTime t = new FakeTime();
        check(h.set(3, 2, 100L, 0L, t), "accepted");
        check(t.frozen && h.isHeld(), "stops at once");
        h.tick(100L, 0L, t);
        h.tick(101L, 0L, t);
        check(t.frozen && t.packets == 1, "holds for two ticks without more packets");
        h.tick(102L, 0L, t);
        check(!t.frozen && !h.isHeld(), "ends by itself");

        // Time stays stopped until every mod has let go.
        h.set(1, 10, 200L, 0L, t);
        h.set(2, 50, 200L, 0L, t);
        h.set(1, 0, 201L, 0L, t);
        check(t.frozen, "the other mod still holds");
        h.clearSlot(2, 0L, null);
        check(t.frozen, "cleared from another thread: the next tick lets go");
        h.tick(202L, 0L, t);
        check(!t.frozen, "let go");

        // A world that was frozen before stays frozen.
        t.frozen = true;
        h.set(1, 5, 300L, 0L, t);
        h.set(1, 0, 301L, 0L, t);
        check(t.frozen, "an operator's freeze is kept");
        t.frozen = false;

        // On a server that hardly ticks, the clock ends the hold. It may wrap around.
        long start = Long.MAX_VALUE - 5L;
        long max = Mc264WorldRegions.TickHold.MAX_NANOS;
        check(max == 60_000_000_000L, "a minute");
        h.set(1, 1200, 400L, start, t);
        h.tick(401L, start + max - 1L, t);
        check(t.frozen, "not yet");
        h.tick(402L, start + max, t);
        check(!t.frozen && !h.isHeld(), "a minute has passed after two ticks");

        h.set(1, 5, 600L, 0L, t);
        h.releaseAll(0L, t);
        check(!t.frozen && !h.isHeld(), "a stopping server runs again");
    }

    private static void testOperatorsOverruleAHold() {
        Mc264WorldRegions.TickHold h = new Mc264WorldRegions.TickHold();
        FakeTime t = new FakeTime();
        long minute = Mc264WorldRegions.TickHold.MAX_NANOS;
        h.set(1, 100, 10L, 0L, t);
        h.set(2, 100, 10L, 0L, t);
        int packets = t.packets;
        t.frozen = false;
        h.tick(11L, 0L, t);
        check(!t.frozen && !h.isHeld() && t.packets == packets, "/tick unfreeze ends the holds of all mods");
        check(!h.set(1, 100, 12L, 1L, t) && !h.set(2, 100, 12L, 1L, t) && !t.frozen, "they cannot renew them");
        check(h.set(3, 1, 12L, 1L, t) && t.frozen, "another mod may still ask");
        h.tick(13L, 1L, t);
        check(!t.frozen, "and its hold ends");
        check(h.set(1, 0, 13L, 1L, t) && h.set(1, 5, 13L, 1L, t) && t.frozen, "a mod that lets go may ask again");
        h.set(1, 0, 14L, 1L, t);
        check(!h.set(2, 5, 14L, minute - 1L, t) && h.set(2, 5, 14L, minute, t), "or after a minute");
        h.set(2, 0, 14L, minute, t);

        // Seen by a renewal before the end of the tick. The world was frozen before, and the operator ends that too.
        t.frozen = true;
        h.set(1, 5, 20L, 0L, t);
        t.frozen = false;
        check(!h.set(1, 5, 21L, 0L, t) && !t.frozen && !h.isHeld(), "overruled by the time it renews");
        h.clearSlot(1, 0L, t);
        check(!t.frozen && h.set(1, 5, 22L, 0L, t), "a reloaded mod starts over");
        h.set(1, 0, 22L, 0L, t);

        // A sprint is not stopped, neither before nor during a hold, and never leaves the world frozen.
        t.sprint();
        check(!h.set(1, 5, 30L, 0L, t) && t.sprinting && !h.isHeld(), "refused during a sprint");
        t.endSprint();
        check(!t.frozen && h.set(1, 5, 31L, 0L, t), "then accepted");
        t.sprint();
        h.tick(32L, 0L, t);
        check(t.sprinting && !t.frozen && !h.isHeld(), "a sprint during a hold ends the hold");
        t.endSprint();
        check(!t.frozen, "and time goes on after it");
        h.set(1, 0, 33L, 0L, t);
        t.frozen = true;
        h.set(1, 5, 33L, 0L, t);
        t.sprint();
        h.tick(34L, 0L, t);
        t.endSprint();
        check(t.frozen, "a world that was frozen before is frozen again after the sprint");
        h.set(1, 0, 35L, 0L, t);

        // Steps run to their end.
        t.steps = 4;
        check(!h.set(1, 5, 40L, 0L, t) && t.steps == 4 && t.frozen, "refused during a step");
        t.steps = 0;
        t.frozen = false;
        h.set(1, 50, 41L, 0L, t);
        t.steps = 4;
        h.tick(42L, 0L, t);
        check(t.steps == 4 && t.frozen && h.isHeld(), "a step during a hold goes on, and so does the hold");
        check(!h.set(1, 50, 43L, 0L, t) && h.isHeld(), "only the renewal waits");
        check(h.set(1, 0, 43L, 0L, t) && !t.frozen, "letting go always works");
    }

    private static long[] state(Mc264WorldRegions.SaveQueue q) {
        byte[] out = new byte[ServerPolicyCodec.WORLD_SAVE_STATE_RESP_BYTES];
        q.encode(out);
        return new long[] {HostCallCodec.getLe64(out, 0), HostCallCodec.getLe64(out, 8), HostCallCodec.getLe64(out, 16)};
    }

    private static void checkState(Mc264WorldRegions.SaveQueue q, long writing, long done, long ok, String msg) {
        long[] s = state(q);
        check(s[0] == writing && s[1] == done && s[2] == ok, msg + ": " + s[0] + " " + s[1] + " " + s[2]);
    }

    private static void testSaveLimit() {
        Mc264WorldRegions.SaveQueue q = new Mc264WorldRegions.SaveQueue();
        int max = ServerPolicyCodec.WORLD_SAVE_MAX_PER_WINDOW;
        int window = ServerPolicyCodec.WORLD_SAVE_WINDOW_TICKS;
        int[] begun = new int[3 * window];
        for (int t = 0; t < begun.length; t++) {
            int now = t;
            q.request();
            q.tick(t, () -> true, () -> {
                begun[now]++;
                return true;
            });
        }
        for (int t = 0; t < begun.length; t++) {
            check(begun[t] == (t % window < max ? 1 : 0), "a mod that always asks gets " + max + " saves in " + window + " ticks: " + t);
        }
        q.reset();
        q.request();
        q.tick(begun.length, () -> true, () -> true);
        checkState(q, 0L, 1L, 1L, "a new server starts over");
    }

    private static void testSaveQueue() {
        Mc264WorldRegions.SaveQueue q = new Mc264WorldRegions.SaveQueue();
        int[] saves = {0};
        q.tick(1L, () -> true, () -> {
            throw new AssertionError("nothing was asked for");
        });
        check(q.request() == 1L && q.request() == 1L, "requests share a ticket");
        q.tick(2L, () -> false, () -> true);
        checkState(q, 0L, 0L, 0L, "waits until the server is ready");
        q.tick(3L, () -> true, () -> {
            saves[0]++;
            checkState(q, 1L, 0L, 0L, "the save sees its own ticket");
            check(q.request() == 2L, "a request during the save waits for the next one");
            return true;
        });
        check(saves[0] == 1, "one save");
        checkState(q, 0L, 1L, 1L, "done");
        q.tick(4L, () -> true, () -> false);
        checkState(q, 0L, 2L, 0L, "a failed save says so");
        q.request();
        try {
            q.tick(100L, () -> true, () -> {
                throw new IllegalStateException("disk");
            });
            throw new AssertionError("must pass the error on");
        } catch (IllegalStateException expected) {
            checkState(q, 0L, 3L, 0L, "an error ends the save");
        }
        q.reset();
        check(q.request() == 1L, "a new server starts over");
    }

    private static void testRequestsWithoutServer() {
        byte[] out = new byte[64];
        byte[] in = new byte[64];
        for (int i = 16; i <= 24; i += 4) HostCallCodec.putLe32(in, i, 2);
        HostCallCodec.putLe32(in, 32, 100);
        check(Mc264WorldRegions.hcRegionClone(null, in, 51, out, 12) == HostCallCodec.HC_ERR_BAD_ARG, "clone size");
        check(Mc264WorldRegions.hcRegionClone(null, in, 52, out, 11) == HostCallCodec.HC_ERR_TOO_SMALL, "clone reply size");
        check(Mc264WorldRegions.hcRegionClone(null, in, 52, out, 12) == 12, "clone reply");
        check(HostCallCodec.getLe32(out, 0) == ServerPolicyCodec.REGION_ERR_UNAVAILABLE, "no server");
        HostCallCodec.putLe32(in, 32, 1);
        Mc264WorldRegions.hcRegionClone(null, in, 52, out, 12);
        check(HostCallCodec.getLe32(out, 0) == ServerPolicyCodec.REGION_ERR_OVERLAP, "overlap");
        HostCallCodec.putLe32(in, 48, 8);
        Mc264WorldRegions.hcRegionClone(null, in, 52, out, 12);
        check(HostCallCodec.getLe32(out, 0) == ServerPolicyCodec.REGION_ERR_BAD_ARG, "unknown flag");
        check(Mc264WorldRegions.hcRegionDiff(null, in, 56, out, 8) == 8
            && HostCallCodec.getLe64(out, 0) == ServerPolicyCodec.REGION_BAD_ARG, "diff flag");
        check(Mc264WorldRegions.hcRegionFirstBlock(null, in, 32, out, 8) == 8
            && HostCallCodec.getLe64(out, 0) == ServerPolicyCodec.REGION_UNAVAILABLE, "first block without server");
        out[0] = 1;
        check(Mc264WorldRegions.hcRegionLoaded(null, in, 32, out, 1) == 1 && out[0] == 0, "nothing is loaded without server");
        check(Mc264WorldRegions.hcRegionLoaded(null, in, 31, out, 1) == HostCallCodec.HC_ERR_BAD_ARG, "loaded size");
        HostCallCodec.putLe32(in, 36, ServerPolicyCodec.REGION_ALLOW_OPERATOR);
        check(Mc264WorldRegions.hcRegionFill(null, in, 40, out, 8) == 8
            && HostCallCodec.getLe64(out, 0) == ServerPolicyCodec.REGION_ERR_UNAVAILABLE, "fill without server");
        HostCallCodec.putLe32(in, 36, ServerPolicyCodec.REGION_ENTITIES);
        check(Mc264WorldRegions.hcRegionFill(null, in, 40, out, 8) == 8
            && HostCallCodec.getLe64(out, 0) == ServerPolicyCodec.REGION_ERR_BAD_ARG, "fill flag");
        check(Mc264WorldRegions.hcRegionFill(null, in, 36, out, 8) == HostCallCodec.HC_ERR_BAD_ARG, "fill size");
        check(Mc264WorldRegions.hcTickHold(null, in, 8, out, 1) == 1 && out[0] == 0, "hold without server");
        check(Mc264WorldRegions.hcWorldSave(null, in, 0, out, 8) == 8 && HostCallCodec.getLe64(out, 0) == 0L, "save without server");
        check(Mc264WorldRegions.hcWorldSaveState(null, null, 0, out, 24) == 24, "save state");
    }

    /** NBT codecs need the game's logging and network jars, which the compile-only class path leaves out. */
    private static boolean hasRuntimeCodecs() {
        ClassLoader cl = Mc264WorldRegionsTest.class.getClassLoader();
        for (String name : new String[] {"com.mojang.logging.LogUtils", "org.slf4j.Logger", "io.netty.handler.codec.EncoderException"}) {
            try {
                Class.forName(name, false, cl);
            } catch (ClassNotFoundException e) {
                return false;
            }
        }
        return true;
    }

    public static void main(String[] args) {
        testBoxLimits();
        testPlacementIsOneToOneAndMatchesPoints();
        boolean codecs = hasRuntimeCodecs();
        if (codecs) testEntityDataMoves();
        testTickHold();
        testOperatorsOverruleAHold();
        try {
            testPlannedTicks();
        } catch (NoClassDefFoundError e) {
            System.out.println("[Mc264WorldRegionsTest] SKIP planned ticks (compile-only MARROW_MC264_CP): " + e.getMessage());
        }
        testSaveQueue();
        testSaveLimit();
        testRequestsWithoutServer();
        System.out.println("[Mc264WorldRegionsTest] PASS" + (codecs ? "" : " (entity data skipped on compile-only CP)"));
    }
}
