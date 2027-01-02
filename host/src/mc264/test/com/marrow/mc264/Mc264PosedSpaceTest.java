package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ServerPolicyCodec;
import com.marrow.hostcore.VersionPolicy;
import com.marrow.hostcore.WorldEventGate;
import java.util.UUID;

/**
 * Pure unit tests for {@link Mc264PosedSpaceRegistry}, {@link Mc264ProxiedBlockActs},
 * {@code EV_FLAG_PROXIED}, {@code ProxiedActorScope} mailbox encoding, and
 * {@link VersionPolicy} backwards ABI schema hash compatibility.
 *
 * <p>Triggers zero Minecraft {@code <clinit>} so it runs cleanly on compile-only classpaths.
 */
public final class Mc264PosedSpaceTest {
    private static int passed;

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAILED: " + msg);
        }
        passed++;
    }

    private static void checkNear(double a, double b, double eps, String msg) {
        if (Math.abs(a - b) > eps) {
            throw new AssertionError("FAILED: " + msg + " (got " + a + ", expected " + b + ")");
        }
        passed++;
    }

    private static void testRegistryLifecycleAndDisjointBounds() {
        Mc264PosedSpaceRegistry.SERVER.clearAll();
        Mc264PosedSpaceRegistry.CLIENT.clearAll();
        check(Mc264PosedSpaceRegistry.SERVER.activeSpaceCount() == 0, "empty fast-path count");
        check(Mc264PosedSpaceRegistry.SERVER.findById(1) == null, "empty findById");
        check(Mc264PosedSpaceRegistry.SERVER.findAtBlock(99, 0, 64, 0) == null, "empty findAtBlock");

        // Reject invalid inputs (zero scale, NaN origin, degenerate bounds, non-unit quat, bad flags).
        check(Mc264PosedSpaceRegistry.SERVER.upsert(
            1, 0, 0, 99, 0, 0, 60, 0, 10, 70, 10,
            0.0, 60.0, 0.0, 100.0, 70.0, 200.0, 0.0f, 0.0f, 0.0f, 1.0f, 0.0f, 0
        ) == 0, "reject zero scale");
        check(Mc264PosedSpaceRegistry.SERVER.upsert(
            1, 0, 0, 99, 0, 10, 60, 0, 5, 70, 10,
            0.0, 60.0, 0.0, 100.0, 70.0, 200.0, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        ) == 0, "reject degenerate bounds");
        check(Mc264PosedSpaceRegistry.SERVER.upsert(
            1, 0, 0, 99, 0, 0, 60, 0, 10, 70, 10,
            0.0, 60.0, 0.0, Double.NaN, 70.0, 200.0, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        ) == 0, "reject NaN origin");
        check(Mc264PosedSpaceRegistry.SERVER.upsert(
            1, 0, 0, 99, 0, 0, 60, 0, 10, 70, 10,
            0.0, 60.0, 0.0, 100.0, 70.0, 200.0, 0.0f, 0.0f, 0.0f, 2.0f, 1.0f, 0
        ) == 0, "reject non-unit quat");
        check(Mc264PosedSpaceRegistry.SERVER.upsert(
            1, 0, 0x8000, 99, 0, 0, 60, 0, 10, 70, 10,
            0.0, 60.0, 0.0, 100.0, 70.0, 200.0, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        ) == 0, "reject invalid flags");
        check(Mc264PosedSpaceRegistry.SERVER.upsert(
            1, 0, 1 << 2, 99, 0, 0, 60, 0, 10, 70, 10,
            0.0, 60.0, 0.0, 100.0, 70.0, 200.0, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        ) == 0, "reject reserved flag bit");
        check(Mc264PosedSpaceRegistry.SERVER.upsert(
            1, 0, 0, 99, 0, 0, 60, 0, ServerPolicyCodec.POSED_SPACE_MAX_SPAN, 70, 10,
            0.0, 60.0, 0.0, 100.0, 70.0, 200.0, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        ) == 0, "reject region exceeding POSED_SPACE_MAX_SPAN");

        int sid1 = Mc264PosedSpaceRegistry.SERVER.upsert(
            1, 0, ServerPolicyCodec.POSED_SPACE_FLAG_ALIAS_OPEN_MENU_REACH, 99, 0,
            0, 60, 0, 15, 75, 15,
            0.0, 60.0, 0.0, 100.0, 70.0, 200.0,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 11
        );
        check(sid1 != 0, "slot 1 upsert succeeds");
        check(Mc264PosedSpaceRegistry.SERVER.activeSpaceCount() == 1, "activeSpaceCount == 1");
        check(Mc264PosedSpaceRegistry.SERVER.findAtBlock(99, 5, 65, 5).spaceId == sid1, "findAtBlock hits sid1");

        // Disjoint ownership enforcement: distinct slot 2 overlapping [0..15] in src_dim 99 is rejected.
        int overlap = Mc264PosedSpaceRegistry.SERVER.upsert(
            2, 0, 0, 99, 0,
            10, 60, 10, 20, 75, 20,
            10.0, 60.0, 10.0, 0.0, 0.0, 0.0,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        );
        check(overlap == 0, "distinct slot overlapping bounds rejected");

        // Slot 2 cannot hijack slot 1's space_id, update its pose, or free it.
        check(Mc264PosedSpaceRegistry.SERVER.upsert(
            2, sid1, 0, 99, 0, 100, 60, 100, 110, 70, 110,
            100.0, 60.0, 100.0, 0.0, 0.0, 0.0, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        ) == 0, "distinct slot cannot overwrite sid1");
        check(Mc264PosedSpaceRegistry.SERVER.updatePose(
            2, sid1, 0, 0.0, 0.0, 0.0, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f
        ) == null, "distinct slot cannot update sid1 pose");
        check(Mc264PosedSpaceRegistry.SERVER.free(2, sid1) == null, "distinct slot cannot free sid1");

        // Same slot 1 may update its own space_id with expanded bounds.
        int updated = Mc264PosedSpaceRegistry.SERVER.upsert(
            1, sid1, ServerPolicyCodec.POSED_SPACE_FLAG_ALIAS_OPEN_MENU_REACH, 99, 0,
            0, 60, 0, 19, 75, 15,
            0.0, 60.0, 0.0, 100.0, 70.0, 200.0,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 11
        );
        check(updated == sid1, "same slot updates own space_id");

        // Disjoint space in slot 2 succeeds; clearSlot(2) removes only slot 2.
        int sid2 = Mc264PosedSpaceRegistry.SERVER.upsert(
            2, 0, 0, 99, 0,
            20, 60, 0, 30, 75, 15,
            20.0, 60.0, 0.0, 0.0, 0.0, 0.0,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        );
        check(sid2 != 0 && sid2 != sid1, "disjoint slot 2 upsert succeeds");
        check(Mc264PosedSpaceRegistry.SERVER.clearSlot(2), "clearSlot(2) reports changed");
        check(Mc264PosedSpaceRegistry.SERVER.findById(sid2) == null, "sid2 cleared");
        check(Mc264PosedSpaceRegistry.SERVER.findById(sid1) != null, "sid1 retained");
        check(Mc264PosedSpaceRegistry.SERVER.free(1, sid1) != null, "owner frees sid1");
        check(Mc264PosedSpaceRegistry.SERVER.activeSpaceCount() == 0, "count back to 0");

        // Server hcUpsert rejects creating a new space with an arbitrary non-zero reqSpaceId (anti-squatting / ABA).
        check(Mc264PosedSpaceRegistry.SERVER.upsert(
            1, 777, 0, 99, 0, 0, 60, 0, 4, 64, 4,
            0.0, 60.0, 0.0, 0.0, 0.0, 0.0, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0, false
        ) == 0, "allowCreateWithExplicitId=false rejects arbitrary new reqSpaceId");

        // Explicit mirror reqSpaceId = 0xFFFFFFFF (-1) must NOT wrap nextSpaceId to 1 (ABA safety).
        int hi = Mc264PosedSpaceRegistry.SERVER.upsert(
            1, -1, 0, 99, 0, 0, 60, 0, 4, 64, 4,
            0.0, 60.0, 0.0, 0.0, 0.0, 0.0, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0, true
        );
        check(hi == -1, "explicit mirror 0xFFFFFFFF accepted when allowCreateWithExplicitId=true");
        int autoNext = Mc264PosedSpaceRegistry.SERVER.upsert(
            1, 0, 0, 99, 0, 10, 60, 0, 14, 64, 4,
            10.0, 60.0, 0.0, 0.0, 0.0, 0.0, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0, false
        );
        check(autoNext != 0 && autoNext != 1 && autoNext != -1, "auto-allocated ID stays monotonic after 0xFFFFFFFF");

        // PLACE_BLOCK redirects drops just like BREAK_BLOCK and USE_BLOCK.
        check(Mc264ProxiedBlockActs.shouldRedirectDrops(ServerPolicyCodec.PROXIED_ACT_PLACE_BLOCK), "PLACE_BLOCK redirects drops");

        // snapshotAll returns defensive copy.
        Mc264PosedSpaceRegistry.PosedSpace[] snapCopy = Mc264PosedSpaceRegistry.SERVER.snapshotAll();
        snapCopy[0] = null;
        check(Mc264PosedSpaceRegistry.SERVER.findById(autoNext) != null, "snapshotAll defensive copy intact");

        // Failed timeline rewind rollback preserves spaces.
        Mc264PosedSpaceRegistry.RewindBackup bak = Mc264PosedSpaceRegistry.beginTimelineRewind();
        check(Mc264PosedSpaceRegistry.SERVER.activeSpaceCount() == 0, "cleared during rewind");
        Mc264PosedSpaceRegistry.rollbackTimelineRewind(bak);
        check(Mc264PosedSpaceRegistry.SERVER.activeSpaceCount() == 2, "restored after failed rewind");
        Mc264PosedSpaceRegistry.SERVER.clearAll();
    }

    private static void testTransformsDropsReachAndMbs1Sync() {
        Mc264PosedSpaceRegistry.SERVER.clearAll();
        Mc264PosedSpaceRegistry.CLIENT.clearAll();
        float s2 = (float) Math.sqrt(0.5d);
        // 90 deg rotation around +Y with scale 2.0.
        int sid = Mc264PosedSpaceRegistry.SERVER.upsert(
            3, 0, ServerPolicyCodec.POSED_SPACE_FLAG_ALIAS_OPEN_MENU_REACH, 50, 0,
            0, 0, 0, 9, 3, 3,
            0.0, 0.0, 0.0, 100.0, 70.0, 200.0,
            0.0f, s2, 0.0f, s2, 2.0f, 55
        );
        Mc264PosedSpaceRegistry.PosedSpace sp = Mc264PosedSpaceRegistry.SERVER.findById(sid);
        check(sp != null, "findById non-null");

        // srcToWorld / worldToSrc round-trip.
        double wx = sp.srcToWorldX(3.0, 1.5, 2.0);
        double wy = sp.srcToWorldY(3.0, 1.5, 2.0);
        double wz = sp.srcToWorldZ(3.0, 1.5, 2.0);
        checkNear(wx, 104.0, 1e-5, "srcToWorldX");
        checkNear(wy, 73.0, 1e-5, "srcToWorldY");
        checkNear(wz, 194.0, 1e-5, "srcToWorldZ");
        checkNear(sp.worldToSrcX(wx, wy, wz), 3.0, 1e-5, "worldToSrcX");
        checkNear(sp.worldToSrcY(wx, wy, wz), 1.5, 1e-5, "worldToSrcY");
        checkNear(sp.worldToSrcZ(wx, wy, wz), 2.0, 1e-5, "worldToSrcZ");

        // Drop velocity rotation R(q) * (1, 0.2, 0) = (0, 0.2, -1).
        checkNear(sp.rotateVecToWorldX(1.0, 0.2, 0.0), 0.0, 1e-5, "rotateVecToWorldX");
        checkNear(sp.rotateVecToWorldY(1.0, 0.2, 0.0), 0.2, 1e-5, "rotateVecToWorldY");
        checkNear(sp.rotateVecToWorldZ(1.0, 0.2, 0.0), -1.0, 1e-5, "rotateVecToWorldZ");

        // Tight world AABB: [100,108] x [70,78] x [180,200].
        checkNear(sp.worldMinX, 100.0, 1e-4, "worldMinX");
        checkNear(sp.worldMaxX, 108.0, 1e-4, "worldMaxX");
        checkNear(sp.worldMinY, 70.0, 1e-4, "worldMinY");
        checkNear(sp.worldMaxY, 78.0, 1e-4, "worldMaxY");
        checkNear(sp.worldMinZ, 180.0, 1e-4, "worldMinZ");
        checkNear(sp.worldMaxZ, 200.0, 1e-4, "worldMaxZ");

        // World-space reach with 1.5 block velocity slop:
        // Target block (3, 1, 2) uv (0, 0.5, 0) -> src (3, 1.5, 2) -> world (104, 73, 194).
        // With blockInteractionRange = 4.5, max reach = 6.0.
        check(sp.isWithinProxiedReach(109.9, 73.0, 194.0, 3, 1, 2, 0.0f, 0.5f, 0.0f, 4.5), "within reach + slop");
        check(!sp.isWithinProxiedReach(110.2, 73.0, 194.0, 3, 1, 2, 0.0f, 0.5f, 0.0f, 4.5), "outside reach + slop");

        // Block-cube reach for scaled-up spaces (scale = 20): standing 2 blocks off the face is
        // reachable even though block center is 12 blocks away (> 6.0).
        int bigSid = Mc264PosedSpaceRegistry.SERVER.upsert(
            3, 0, 0, 51, 0, 0, 0, 0, 4, 4, 4,
            0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0f, 0.0f, 0.0f, 1.0f, 20.0f, 0
        );
        Mc264PosedSpaceRegistry.PosedSpace bigSp = Mc264PosedSpaceRegistry.SERVER.findById(bigSid);
        check(bigSp != null, "scaled-up space created");
        check(!bigSp.isWithinProxiedReach(22.0, 10.0, 10.0, 0, 0, 0, 0.5f, 0.5f, 0.5f, 4.5), "UV center reach fails at scale 20");
        check(bigSp.isWithinProxiedBlockReach(22.0, 10.0, 10.0, 0, 0, 0, 4.5), "block-cube reach succeeds 2 blocks from face");
        check(!bigSp.isWithinProxiedBlockReach(26.5, 10.0, 10.0, 0, 0, 0, 4.5), "block-cube reach fails 6.5 blocks from face");
        Mc264PosedSpaceRegistry.SERVER.free(3, bigSid);

        // Gimbal-lock yaw rotation: 90 deg around +Y, looking straight down (pitch=90, yaw=0) -> local yaw = +90.
        float[] gimbal = sp.worldLookToSrc(0.0f, 90.0f);
        checkNear(gimbal[1], 90.0, 1e-3, "gimbal local pitch");
        checkNear(gimbal[0], 90.0, 1e-3, "gimbal local yaw rotated by +90");

        // MBS1 S2C sync round-trip: UPSERT -> POSE -> FREE, verifying native client mirror payloads.
        java.util.ArrayList<byte[]> mirrored = new java.util.ArrayList<>();
        Mc264PosedSpaceRegistry.testClientSyncSink = mirrored::add;
        try {
            byte[] upsertFrame = Mc264PosedSpaceRegistry.encodeMbs1Upsert(sp);
            check(upsertFrame.length == HostCallCodec.MBS1_POSED_SPACE_UPSERT_BYTES, "upsert frame size 124");
            check(Mc264PosedSpaceRegistry.applyRemoteUpsertFrame(upsertFrame), "client applies upsert");
            Mc264PosedSpaceRegistry.PosedSpace csp = Mc264PosedSpaceRegistry.CLIENT.findById(sid);
            check(csp != null && csp.sceneId == 55 && csp.ownerSlot == 3, "client mirror matches");
            checkNear(csp.worldOriginX, 100.0, 1e-6, "client originX");
            check(mirrored.size() == 1 && mirrored.get(0).length == 117
                && mirrored.get(0)[0] == HostCoreRuntime.POSED_SPACE_CLIENT_SYNC_UPSERT, "native mirror UPSERT");

            Mc264PosedSpaceRegistry.PosedSpace moved = Mc264PosedSpaceRegistry.SERVER.updatePose(
                3, sid, -1, 50.0, 80.0, -25.0, 0.0f, 0.0f, 0.0f, 1.0f, 0.5f
            );
            check(moved != null, "server pose update");
            byte[] poseFrame = Mc264PosedSpaceRegistry.encodeMbs1Pose(moved);
            check(poseFrame.length == HostCallCodec.MBS1_POSED_SPACE_POSE_BYTES, "pose frame size 64");
            check(Mc264PosedSpaceRegistry.applyRemotePoseFrame(poseFrame), "client applies pose");
            Mc264PosedSpaceRegistry.PosedSpace csp2 = Mc264PosedSpaceRegistry.CLIENT.findById(sid);
            check(csp2 != null && csp2.worldDim == -1 && Math.abs(csp2.scale - 0.5f) < 1e-5f, "client pose updated");
            check(mirrored.size() == 2 && mirrored.get(1).length == 57
                && mirrored.get(1)[0] == HostCoreRuntime.POSED_SPACE_CLIENT_SYNC_POSE, "native mirror POSE");

            byte[] freeFrame = Mc264PosedSpaceRegistry.encodeMbs1Free(3, sid);
            check(freeFrame.length == HostCallCodec.MBS1_POSED_SPACE_FREE_BYTES, "free frame size 16");
            // Wrong-owner free frame is rejected and NOT mirrored to native.
            byte[] wrongFree = Mc264PosedSpaceRegistry.encodeMbs1Free(9, sid);
            check(!Mc264PosedSpaceRegistry.applyRemoteFreeFrame(wrongFree), "wrong-owner free rejected");
            check(mirrored.size() == 2, "wrong-owner free not mirrored to native");
            check(Mc264PosedSpaceRegistry.applyRemoteFreeFrame(freeFrame), "client applies free");
            check(Mc264PosedSpaceRegistry.CLIENT.activeSpaceCount() == 0, "client registry empty after free");
            check(mirrored.size() == 3 && mirrored.get(2).length == 9
                && mirrored.get(2)[0] == HostCoreRuntime.POSED_SPACE_CLIENT_SYNC_FREE, "native mirror FREE");

            Mc264PosedSpaceRegistry.clearRemoteBySlot(3);
            check(mirrored.size() == 4 && mirrored.get(3).length == 5
                && mirrored.get(3)[0] == HostCoreRuntime.POSED_SPACE_CLIENT_SYNC_CLEAR_SLOT
                && HostCallCodec.getLe32(mirrored.get(3), 1) == 3, "native mirror CLEAR_SLOT");

            Mc264PosedSpaceRegistry.clearRemoteClient();
            check(mirrored.size() == 5 && mirrored.get(4).length == 1
                && mirrored.get(4)[0] == HostCoreRuntime.POSED_SPACE_CLIENT_SYNC_CLEAR_ALL, "native mirror CLEAR_ALL");
        } finally {
            Mc264PosedSpaceRegistry.testClientSyncSink = null;
        }
        Mc264PosedSpaceRegistry.SERVER.clearAll();
    }

    private static void testDeferredProxiedActQueueAndValidator() {
        Mc264ProxiedBlockActs.DeferredProxiedActQueue q = new Mc264ProxiedBlockActs.DeferredProxiedActQueue();
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        byte[] out = new byte[ServerPolicyCodec.PROXIED_ACT_RESULT_BYTES];

        // Depth cap (4).
        check(q.enqueue(1, p1, 10, 42, 1, 2, 3, 1, 1, 0xFFFF, 0, 0.5f, 1.0f, 0.5f, 0.0f, 0.0f, 4, 100L)
            == -ServerPolicyCodec.PROXIED_STATUS_DENIED, "depth cap denies depth 4");

        int t1 = q.enqueue(1, p1, 10, 42, 1, 2, 3, 1, 1, 0xFFFF, 0, 0.5f, 1.0f, 0.5f, 0.0f, 0.0f, 0, 100L);
        check(t1 > 0, "enqueue t1 succeeds");

        // Pending take: owner sees PENDING, other slot sees INVALID.
        check(q.take(1, t1, out, out.length, 100L) == ServerPolicyCodec.PROXIED_ACT_RESULT_BYTES, "owner take pending");
        check((out[0] & 0xFF) == ServerPolicyCodec.PROXIED_STATUS_PENDING, "status PENDING");
        q.take(2, t1, out, out.length, 100L);
        check((out[0] & 0xFF) == ServerPolicyCodec.PROXIED_STATUS_INVALID, "non-owner pending take INVALID");

        // Poll marks ticket in-flight (take reports PENDING while executing); non-owner cannot consume completed result.
        Mc264ProxiedBlockActs.DeferredProxiedEntry e1 = q.poll();
        check(e1 != null && e1.ticket() == t1 && e1.depth() == 1, "poll returns FIFO entry");
        q.take(1, t1, out, out.length, 102L);
        check((out[0] & 0xFF) == ServerPolicyCodec.PROXIED_STATUS_PENDING, "in-flight take reports PENDING");
        q.complete(t1, 1, ServerPolicyCodec.PROXIED_STATUS_CANCELLED, true, 777, 1, 2, 3, 105L);
        q.take(2, t1, out, out.length, 106L);
        check((out[0] & 0xFF) == ServerPolicyCodec.PROXIED_STATUS_INVALID, "non-owner completed take INVALID");
        q.take(1, t1, out, out.length, 106L);
        check((out[0] & 0xFF) == ServerPolicyCodec.PROXIED_STATUS_CANCELLED && out[1] == 1
            && HostCallCodec.getLe32(out, 4) == 777, "owner take returns completed result");
        q.take(1, t1, out, out.length, 106L);
        check((out[0] & 0xFF) == ServerPolicyCodec.PROXIED_STATUS_INVALID, "second take is INVALID (once-only)");

        // TTL expiry (40 ticks).
        int tTtl = q.enqueue(1, p1, 10, 42, 1, 2, 3, 3, 0, 0xFFFF, 0, 0.5f, 0.5f, 0.5f, Float.NaN, Float.NaN, 0, 200L);
        q.poll();
        q.complete(tTtl, 1, ServerPolicyCodec.PROXIED_STATUS_CONSUMED, true, 0, 1, 2, 3, 200L);
        q.take(1, tTtl, out, out.length, 241L);
        check((out[0] & 0xFF) == ServerPolicyCodec.PROXIED_STATUS_INVALID, "expired result pruned after TTL");

        // Player disconnect completes pending actions as DENIED and retains them until TTL from live tick.
        int tLeave = q.enqueue(1, p2, 10, 99, 1, 2, 3, 3, 0, 0xFFFF, 0, 0.5f, 0.5f, 0.5f, 0.0f, 0.0f, 0, 500L);
        check(q.removeForPlayer(p2, 505L) == 1, "removeForPlayer removes p2 pending");
        q.take(1, tLeave, out, out.length, 520L);
        check((out[0] & 0xFF) == ServerPolicyCodec.PROXIED_STATUS_DENIED, "disconnected player entry DENIED within TTL");

        // Verify live tick vs stale 0L: completing at 0L would expire immediately when queried at tick 520L.
        int tLeaveExpired = q.enqueue(1, p2, 10, 99, 1, 2, 3, 3, 0, 0xFFFF, 0, 0.5f, 0.5f, 0.5f, 0.0f, 0.0f, 0, 500L);
        check(q.removeForPlayer(p2, 505L) == 1, "removeForPlayer at live tick 505");
        q.take(1, tLeaveExpired, out, out.length, 546L);
        check((out[0] & 0xFF) == ServerPolicyCodec.PROXIED_STATUS_INVALID, "disconnected entry pruned after 40-tick TTL");

        // BREAK_BLOCK, USE_BLOCK, and PLACE_BLOCK enable drop redirection; ATTACK_BLOCK does not.
        check(Mc264ProxiedBlockActs.shouldRedirectDrops(ServerPolicyCodec.PROXIED_ACT_BREAK_BLOCK), "BREAK redirects drops");
        check(Mc264ProxiedBlockActs.shouldRedirectDrops(ServerPolicyCodec.PROXIED_ACT_USE_BLOCK), "USE redirects drops");
        check(Mc264ProxiedBlockActs.shouldRedirectDrops(ServerPolicyCodec.PROXIED_ACT_PLACE_BLOCK), "PLACE redirects drops");
        check(!Mc264ProxiedBlockActs.shouldRedirectDrops(ServerPolicyCodec.PROXIED_ACT_ATTACK_BLOCK), "ATTACK does not redirect drops");

        // Boundary BlockItem placement check used by runUseBlock and runPlaceBlock.
        Mc264PosedSpaceRegistry.SERVER.clearAll();
        int bsid = Mc264PosedSpaceRegistry.SERVER.upsert(
            1, 0, 0, 99, 0, 0, 60, 0, 15, 75, 15,
            0.0, 60.0, 0.0, 100.0, 70.0, 200.0, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        );
        Mc264PosedSpaceRegistry.PosedSpace bsp = Mc264PosedSpaceRegistry.SERVER.findById(bsid);
        check(Mc264ProxiedBlockActs.isPlacementWithinSpace(bsp, 15, 75, 15), "max corner inside space");
        check(!Mc264ProxiedBlockActs.isPlacementWithinSpace(bsp, 16, 75, 15), "adjacent block outside space rejected");
        check(!Mc264ProxiedBlockActs.isPlacementWithinSpace(bsp, -1, 60, 0), "below min corner rejected");
        Mc264PosedSpaceRegistry.SERVER.clearAll();

        // Per-slot cap (16) and global queue cap (64 across 4 slots).
        for (int s = 1; s <= 4; s++) {
            for (int i = 0; i < ServerPolicyCodec.PROXIED_ACT_MAX_PENDING_PER_SLOT; i++) {
                int t = q.enqueue(s, p1, 10, 42, i, 2, 3, 4, 0, 0xFFFF, 0, 0.5f, 0.5f, 0.5f, 0.0f, 0.0f, 0, 400L);
                check(t > 0, "fill queue slot " + s + ":" + i);
            }
            check(q.enqueue(s, p1, 10, 42, 99, 2, 3, 4, 0, 0xFFFF, 0, 0.5f, 0.5f, 0.5f, 0.0f, 0.0f, 0, 400L)
                == -ServerPolicyCodec.PROXIED_STATUS_QUEUE_FULL, "17th entry for slot " + s + " returns QUEUE_FULL");
        }
        check(q.enqueue(5, p1, 10, 42, 99, 2, 3, 4, 0, 0xFFFF, 0, 0.5f, 0.5f, 0.5f, 0.0f, 0.0f, 0, 400L)
            == -ServerPolicyCodec.PROXIED_STATUS_QUEUE_FULL, "65th global entry returns QUEUE_FULL");
        check(q.clearSlot(1) == ServerPolicyCodec.PROXIED_ACT_MAX_PENDING_PER_SLOT, "clearSlot purges slot 1");
        q.clear();
        check(q.isEmpty(), "queue empty after clear");

        // Pure 52-byte request validator.
        byte[] req = new byte[ServerPolicyCodec.PROXIED_ACT_HC_REQ_BYTES];
        HostCallCodec.putLe32(req, 0, 1);
        HostCallCodec.putLe32(req, 4, 10);
        HostCallCodec.putLe32(req, 8, 42);
        req[24] = (byte) ServerPolicyCodec.PROXIED_ACT_ATTACK_BLOCK;
        req[25] = 2;
        req[26] = (byte) 0xFF;
        req[27] = (byte) 0xFF;
        HostCallCodec.putLe32(req, 28, ServerPolicyCodec.PROXIED_FLAG_USE_LIVE_SNEAK);
        HostCallCodec.putLe32(req, 32, Float.floatToRawIntBits(0.25f));
        HostCallCodec.putLe32(req, 36, Float.floatToRawIntBits(0.5f));
        HostCallCodec.putLe32(req, 40, Float.floatToRawIntBits(0.75f));
        HostCallCodec.putLe32(req, 44, Float.floatToRawIntBits(Float.NaN));
        HostCallCodec.putLe32(req, 48, Float.floatToRawIntBits(Float.NaN));
        check(Mc264ProxiedBlockActs.isValidReqBytes(req, req.length), "valid both-NaN look req");

        // Half-NaN look rejected.
        HostCallCodec.putLe32(req, 48, Float.floatToRawIntBits(0.0f));
        check(!Mc264ProxiedBlockActs.isValidReqBytes(req, req.length), "half-NaN look rejected");
        HostCallCodec.putLe32(req, 44, Float.floatToRawIntBits(90.0f));
        check(Mc264ProxiedBlockActs.isValidReqBytes(req, req.length), "finite look accepted");
        // Out-of-range pitch and hit_uv rejected.
        HostCallCodec.putLe32(req, 48, Float.floatToRawIntBits(95.0f));
        check(!Mc264ProxiedBlockActs.isValidReqBytes(req, req.length), "pitch > 90 rejected");
        HostCallCodec.putLe32(req, 48, Float.floatToRawIntBits(0.0f));
        HostCallCodec.putLe32(req, 32, Float.floatToRawIntBits(1.25f));
        check(!Mc264ProxiedBlockActs.isValidReqBytes(req, req.length), "hit_uv > 1 rejected");
        HostCallCodec.putLe32(req, 32, Float.floatToRawIntBits(0.25f));

        // Invalid kind & invalid slot rejected.
        req[24] = 9;
        check(!Mc264ProxiedBlockActs.isValidReqBytes(req, req.length), "invalid kind rejected");
        req[24] = (byte) ServerPolicyCodec.PROXIED_ACT_PLACE_BLOCK;
        req[26] = 36;
        req[27] = 0;
        check(!Mc264ProxiedBlockActs.isValidReqBytes(req, req.length), "slot 36 rejected");
        req[26] = 40;
        check(Mc264ProxiedBlockActs.isValidReqBytes(req, req.length), "offhand slot 40 accepted");
    }

    private static void testFlagsAndVersionPolicyCompat() {
        check(WorldEventGate.EV_FLAG_PROXIED == (1 << 22), "EV_FLAG_PROXIED == 1<<22");
        int packed = WorldEventGate.packEventFlags(
            WorldEventGate.EV_BLOCK_ATTACK, 0, false,
            WorldEventGate.EV_FLAG_PROXIED | WorldEventGate.EV_FLAG_CREATIVE
        );
        check((packed & WorldEventGate.EV_FLAG_PROXIED) != 0, "packEventFlags preserves EV_FLAG_PROXIED");
        check((packed & WorldEventGate.EV_FLAG_CREATIVE) != 0, "packEventFlags preserves EV_FLAG_CREATIVE");

        check(HostCoreRuntime.BLOCK_BREAK_COMMITTED_FLAG_PROXIED == (1 << 4), "BBC proxied bit == 1<<4");
        check((HostCoreRuntime.BLOCK_BREAK_COMMITTED_FLAGS_MASK & HostCoreRuntime.BLOCK_BREAK_COMMITTED_FLAG_PROXIED) != 0,
            "BBC mask includes proxied bit");

        // Backwards ABI compatibility hashes.
        check(VersionPolicy.isCompatibleSdkSchemaHash(VersionPolicy.SDK_SCHEMA_HASH), "current hash compatible");
        check(VersionPolicy.isCompatibleSdkSchemaHash(0xFF2E53DBCE241E47L), "prior 1057-op hash compatible");
        check(VersionPolicy.isCompatibleSdkSchemaHash(0xACCC2E3913EBA3D7L), "1055-op hash compatible");
        check(VersionPolicy.isCompatibleSdkSchemaHash(0x8F404B6796D99DF1L), "0.3.28 baseline hash compatible");
        check(!VersionPolicy.isCompatibleSdkSchemaHash(0x1234_5678_9ABC_DEF0L), "bogus hash rejected");
    }

    public static void main(String[] args) {
        testRegistryLifecycleAndDisjointBounds();
        testTransformsDropsReachAndMbs1Sync();
        testDeferredProxiedActQueueAndValidator();
        testFlagsAndVersionPolicyCompat();
        System.out.println("Mc264PosedSpaceTest: OK (" + passed + " assertions)");
    }
}
