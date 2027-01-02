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

    private static boolean near(double a, double b, double eps) {
        return Math.abs(a - b) <= eps;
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
            1, 0, 1 << 7, 99, 0, 0, 60, 0, 10, 70, 10,
            0.0, 60.0, 0.0, 100.0, 70.0, 200.0, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        ) == 0, "reject reserved flag bit");
        check(Mc264PosedSpaceRegistry.nearestCardinalFace(Double.NaN, 0.0, 0.0) == 6, "NaN normal -> FACE_NONE");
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
        check(VersionPolicy.isCompatibleSdkSchemaHash(0xA9D317B917B14730L), "Branch 2 1076-op hash compatible");
        check(VersionPolicy.isCompatibleSdkSchemaHash(0xBB471CFBDF794CACL), "Branch 1 1075-op hash compatible");
        check(VersionPolicy.isCompatibleSdkSchemaHash(0xC0A1FC72FDBAD0CEL), "v0.3.31 1067-op hash compatible");
        check(VersionPolicy.isCompatibleSdkSchemaHash(0xD00194369BC0651AL), "prior main 1059-op hash compatible");
        check(VersionPolicy.isCompatibleSdkSchemaHash(0x9B81E7C2A305F701L), "v0.3.29 1058-op hash compatible");
        check(VersionPolicy.isCompatibleSdkSchemaHash(0xFF2E53DBCE241E47L), "prior 1057-op hash compatible");
        check(VersionPolicy.isCompatibleSdkSchemaHash(0xACCC2E3913EBA3D7L), "1055-op hash compatible");
        check(VersionPolicy.isCompatibleSdkSchemaHash(0x8F404B6796D99DF1L), "0.3.28 baseline hash compatible");
        check(!VersionPolicy.isCompatibleSdkSchemaHash(0x1234_5678_9ABC_DEF0L), "bogus hash rejected");
    }

    private static void testMultiSpaceRaycastHeightmapAndAliasCache() {
        Mc264PosedSpaceRegistry.Registry reg = new Mc264PosedSpaceRegistry.Registry();
        float halfS = (float) Math.sqrt(0.5d);
        int flags = ServerPolicyCodec.POSED_SPACE_FLAG_RAYCAST
            | ServerPolicyCodec.POSED_SPACE_FLAG_HEIGHTMAP;
        // Space 1: +90 deg Y around pivot (4100, 128, 4100) -> world origin (10, 64, 0), scale 1.0.
        int sid1 = reg.upsert(
            1, 0, flags, 99, 0,
            4096, 128, 4096, 4104, 134, 4104,
            4100.0d, 128.0d, 4100.0d,
            10.0d, 64.0d, 0.0d,
            0.0f, halfS, 0.0f, halfS, 1.0f, 0
        );
        // Space 2: closer along +X at world (7, 64, -1), scale 0.5 (half-size voxel!).
        int sid2 = reg.upsert(
            1, 0, flags, 99, 0,
            4200, 128, 4200, 4208, 134, 4208,
            4200.0d, 128.0d, 4200.0d,
            7.0d, 64.0d, -1.0d,
            0.0f, 0.0f, 0.0f, 1.0f, 0.5f, 0
        );
        check(sid1 != 0 && sid2 != 0, "two raycast spaces registered");

        // Multi-space raycast picks nearest hit across spaces (space 2 at x=7, dist=2 beats space 1 at x=10, dist=5).
        Mc264PosedSpaceRegistry.PosedRaycastHit nearest = Mc264PosedSpaceRegistry.raycastSpaces(
            reg, 0, 5.0d, 64.25d, -0.75d, 1.0d, 0.0d, 0.0d, 20.0d,
            (sp, ox, oy, oz, ndx, ndy, ndz, maxDist) -> Mc264PosedSpaceRegistry.traceBoundedDda(
                sp, ox, oy, oz, ndx, ndy, ndz, maxDist,
                (sx, sy, sz) -> (sx == 4100 && sy == 128 && sz == 4100) ? 77
                    : ((sx == 4200 && sy == 128 && sz == 4200) ? 88 : 0)
            )
        );
        check(nearest != null, "multi-space raycast hits nearest space");
        check(nearest.spaceId == sid2 && nearest.stateId == 88, "closer scaled space 2 wins");
        check(near(nearest.dist, 2.0d, 1.0e-5d), "scaled space 2 hit distance == 2.0");

        // Ray at y=64.75 misses 0.5-scaled space 2 (height 64..64.5) and hits rotated space 1 at x=10, dist=5!
        Mc264PosedSpaceRegistry.PosedRaycastHit rotHit = Mc264PosedSpaceRegistry.raycastSpaces(
            reg, 0, 5.0d, 64.75d, -0.5d, 1.0d, 0.0d, 0.0d, 20.0d,
            (sp, ox, oy, oz, ndx, ndy, ndz, maxDist) -> Mc264PosedSpaceRegistry.traceBoundedDda(
                sp, ox, oy, oz, ndx, ndy, ndz, maxDist,
                (sx, sy, sz) -> (sx == 4100 && sy == 128 && sz == 4100) ? 77
                    : ((sx == 4200 && sy == 128 && sz == 4200) ? 88 : 0)
            )
        );
        check(rotHit != null && rotHit.spaceId == sid1 && rotHit.stateId == 77, "rotated space 1 hit");
        check(rotHit.srcFace == 2 && rotHit.worldFace == 4, "rotated face NORTH(2) -> WEST(4)");
        check(near(rotHit.dist, 5.0d, 1.0e-5d), "rotated space 1 hit dist == 5.0");
        check(rotHit.wx == 10 && rotHit.wy == 64 && rotHit.wz == -1, "snapped world block (10, 64, -1)");

        // Heightmap roof elevation override.
        boolean[] outHas = new boolean[1];
        int folded = Mc264PosedSpaceRegistry.foldHeightmapSpaces(
            reg, 0, 10, -1, true, 60,
            (sp, cx, cz) -> {
                Mc264PosedSpaceRegistry.PosedRaycastHit h = Mc264PosedSpaceRegistry.traceBoundedDda(
                    sp, cx, sp.worldMaxY + 0.5d, cz, 0.0d, -1.0d, 0.0d, (sp.worldMaxY - sp.worldMinY) + 1.0d,
                    (sx, sy, sz) -> (sx == 4100 && sy == 128 && sz == 4100) ? 77 : 0
                );
                return h != null ? h.hitY : Double.NaN;
            },
            outHas
        );
        check(outHas[0] && folded == 65, "heightmap folds posed roof top Y=65 over base Y=60");

        // Non-power-of-two scale (0.3) and 180-deg X flip heightmap must not bump exact integer roof by +1.
        int sidNP2 = reg.upsert(
            1, 0, flags, 99, 0,
            4300, 100, 4300, 4310, 110, 4310,
            4300.0d, 100.0d, 4300.0d,
            30.0d, 64.0d, 0.0d,
            0.0f, 0.0f, 0.0f, 1.0f, 0.3f, 0
        );
        check(sidNP2 != 0, "non-power-of-two scale space registered");
        // Block at y=109 has top y = 110 -> world top = 64 + 0.3 * 10 = 67.0 exactly (even with 1e-12 FP noise).
        int foldedNp2 = Mc264PosedSpaceRegistry.foldHeightmapSpaces(
            reg, 0, 30, 0, true, 60,
            (sp, cx, cz) -> sp.spaceId == sidNP2 ? (67.0d + 1.0e-12d) : Double.NaN,
            outHas
        );
        check(outHas[0] && foldedNp2 == 67, "heightmap epsilon prevents +1 roof bump on FP rounding");
        // NaN origin rejected by rayAabbEntry even when nd == 0.
        Mc264PosedSpaceRegistry.PosedSpace spNp2 = reg.findById(sidNP2);
        check(Double.isNaN(spNp2.rayAabbEntry(Double.NaN, 64.0d, 0.0d, 0.0d, -1.0d, 0.0d, 10.0d)),
            "rayAabbEntry rejects NaN origin with zero dir");
        reg.free(1, sidNP2);

        // Overflow-safe long world chunk bounds for huge scaled spaces.
        int sidHuge = reg.upsert(
            1, 0, ServerPolicyCodec.POSED_SPACE_FLAG_VIRTUAL_TRACK, 99, 0,
            -1000, 0, -1000, 1000, 10, 1000,
            0.0d, 0.0d, 0.0d,
            29_000_000.0d, 64.0d, 0.0d,
            0.0f, 0.0f, 0.0f, 1.0f, 256.0f, 0
        );
        Mc264PosedSpaceRegistry.PosedSpace spHuge = reg.findById(sidHuge);
        check(spHuge != null && spHuge.worldMaxChunkXLong() > (29_000_000L >> 4), "long worldMaxChunkX avoids overflow");
        reg.free(1, sidHuge);

        // Bounded read-aliasing cache: 16-entry ring, 20-tick TTL, immediate invalidation on pose/free/src-block.
        reg.recordAlias(100L, 0, 10, 64, -1, sid1, 99, 4100, 128, 4100);
        Mc264PosedSpaceRegistry.ReadAlias al = reg.lookupAlias(119L, 0, 10, 64, -1);
        check(al != null && al.spaceId == sid1 && al.sx == 4100, "alias valid at tick 119 (< 120)");
        check(reg.lookupAlias(120L, 0, 10, 64, -1) == null, "alias expires at tick 120 (20-tick TTL)");

        reg.recordAlias(200L, 0, 10, 64, -1, sid1, 99, 4100, 128, 4100);
        reg.invalidateAliasesForSrcBlock(99, 4100, 128, 4100);
        check(reg.lookupAlias(201L, 0, 10, 64, -1) == null, "alias invalidated on source voxel change");

        reg.recordAlias(210L, 0, 10, 64, -1, sid1, 99, 4100, 128, 4100);
        check(reg.updatePose(1, sid1, 0, 12.0d, 64.0d, 0.0d, 0.0f, halfS, 0.0f, halfS, 1.0f) != null, "pose updated");
        check(reg.lookupAlias(211L, 0, 10, 64, -1) == null, "alias invalidated on pose update");

        // Ring eviction at capacity 16.
        for (int k = 0; k < 17; k++) {
            reg.recordAlias(300L, 0, 100 + k, 64, 0, sid1, 99, 4100, 128, 4100);
        }
        check(reg.aliasCount() == Mc264PosedSpaceRegistry.ALIAS_CAP, "alias count capped at 16");
        check(reg.lookupAlias(301L, 0, 100, 64, 0) == null, "oldest alias evicted by ring");
        check(reg.lookupAlias(301L, 0, 116, 64, 0) != null, "newest alias retained in ring");

        check(reg.free(1, sid1) != null, "free sid1");
        check(reg.aliasCount() == 0, "free immediately clears space aliases");
    }

    private static void testAudioParticleRelayAndVirtualTracking() {
        Mc264PosedSpaceRegistry.Registry reg = new Mc264PosedSpaceRegistry.Registry();
        float halfS = (float) Math.sqrt(0.5d);
        int flags = ServerPolicyCodec.POSED_SPACE_FLAG_AUDIO_PARTICLES
            | ServerPolicyCodec.POSED_SPACE_FLAG_VIRTUAL_TRACK;
        // +90 deg Y around pivot (4100, 128, 4100) -> world origin (100, 70, 200), scale 2.0.
        int sid = reg.upsert(
            1, 0, flags, 99, 0,
            4096, 128, 4096, 4111, 140, 4111,
            4100.0d, 128.0d, 4100.0d,
            100.0d, 70.0d, 200.0d,
            0.0f, halfS, 0.0f, halfS, 2.0f, 0
        );
        check(sid != 0, "relay/virtual-tracking space registered");

        // 1. 6-DOF sound relay (source (4101, 129, 4100) -> world (100, 72, 198) in dim 0).
        int[] outDim = new int[1];
        double[] outPos = new double[3];
        check(Mc264PosedSpaceRegistry.relaySound(reg, 99, 4101.0d, 129.0d, 4100.0d, outDim, outPos), "sound relayed");
        check(outDim[0] == 0, "sound relayed into world_dim 0");
        check(near(outPos[0], 100.0d, 1.0e-5d) && near(outPos[1], 72.0d, 1.0e-5d) && near(outPos[2], 198.0d, 1.0e-5d),
            "sound position transformed by T(p_src)");

        // Client sound relay transforms cross-dim sound into clientDim 0.
        double[] cPos = new double[3];
        check(Mc264PosedSpaceRegistry.relayClientSound(reg, 0, 4101.0d, 129.0d, 4100.0d, cPos), "client sound relayed");
        check(near(cPos[0], 100.0d, 1.0e-5d) && near(cPos[1], 72.0d, 1.0e-5d) && near(cPos[2], 198.0d, 1.0e-5d),
            "client sound position transformed");

        // 2. 6-DOF particle relay with count == 0 rotates velocity vector (1, 0, 0) -> (0, 0, -1).
        double[] out6 = new double[6];
        check(Mc264PosedSpaceRegistry.relayParticle(
            reg, 99, 0L, 4101.0d, 129.0d, 4100.0d, 1.0d, 0.5d, 0.0d, outDim, out6
        ), "directional particle relayed");
        check(outDim[0] == 0, "particle relayed to world_dim 0");
        check(near(out6[0], 100.0d, 1.0e-5d) && near(out6[1], 72.0d, 1.0e-5d) && near(out6[2], 198.0d, 1.0e-5d),
            "particle position transformed");
        check(near(out6[3], 0.0d, 1.0e-5d) && near(out6[4], 0.5d, 1.0e-5d) && near(out6[5], -1.0d, 1.0e-5d),
            "directional particle velocity rotated by R(q)");

        // Particle spread (count > 0) scales and rotates box extents: (0.5, 0.25, 0.1) * scale 2 -> (0.2, 0.5, 1.0).
        check(Mc264PosedSpaceRegistry.relayParticle(
            reg, 99, 8L, 4100.0d, 128.0d, 4100.0d, 0.5d, 0.25d, 0.1d, outDim, out6
        ), "spread particle relayed");
        check(near(out6[3], 0.2d, 1.0e-5d) && near(out6[4], 0.5d, 1.0e-5d) && near(out6[5], 1.0d, 1.0e-5d),
            "spread extents rotated & scaled");

        // 3. Virtual chunk tracking overlap & world chunk bounds (singleplayer + multiplayer).
        int srcCx = 4096 >> 4;
        int srcCz = 4096 >> 4;
        check(reg.hasVirtualTrackOverlap(99, srcCx, srcCz), "src chunk overlaps virtual-tracking space");
        check(!reg.hasVirtualTrackOverlap(99, srcCx + 10, srcCz), "distant src chunk does not overlap");
        check(!reg.hasVirtualTrackOverlap(0, srcCx, srcCz), "wrong dim does not overlap");
        Mc264PosedSpaceRegistry.PosedSpace sp = reg.findById(sid);
        check(sp.worldMinChunkX() <= (100 >> 4) && sp.worldMaxChunkX() >= (100 >> 4), "world AABB covers chunk X");
        check(sp.worldMinChunkZ() <= (200 >> 4) && sp.worldMaxChunkZ() >= (200 >> 4), "world AABB covers chunk Z");

        // Deduplication invariant across two spaces overlapping the same chunk and shared player IDs.
        int sidB = reg.upsert(
            1, 0, flags, 99, 0,
            4096, 150, 4096, 4111, 160, 4111,
            4100.0d, 150.0d, 4100.0d,
            100.0d, 90.0d, 200.0d,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        );
        check(sidB != 0, "second stacked space overlapping same src chunk");
        it.unimi.dsi.fastutil.ints.IntOpenHashSet dedup = new it.unimi.dsi.fastutil.ints.IntOpenHashSet(8);
        int deliveries = 0;
        Mc264PosedSpaceRegistry.PosedSpace[] snap = reg.snapshotAll();
        for (int i = 0; i < snap.length; i++) {
            if (snap[i].overlapsSrcChunkForVirtualTrack(99, srcCx, srcCz)) {
                int[] trackingPlayers = new int[] { 101, 102 };
                for (int pid : trackingPlayers) {
                    if (dedup.add(pid)) {
                        deliveries++;
                    }
                }
            }
        }
        check(deliveries == 2, "multiplayer virtual tracking deduplicates to exactly 1 packet per player");
    }

    private static void testWriVisibilityCullingRenderPoseAndInverseCamera() {
        Mc264PosedSpaceRegistry.Registry reg = new Mc264PosedSpaceRegistry.Registry();
        int wriFlag = ServerPolicyCodec.POSED_SPACE_FLAG_WRI_PASS;
        // Standard right-handed perspective looking along -Z (fovY=90 deg, aspect=1, near=0.1, far=200).
        float[] vp = new float[16];
        vp[0] = 1.0f;
        vp[5] = 1.0f;
        vp[10] = -(200.1f / 199.9f);
        vp[11] = -1.0f;
        vp[14] = -(2.0f * 200.0f * 0.1f / 199.9f);

        // Space A: in front at z=-30, WRI enabled.
        int sidA = reg.upsert(
            1, 0, wriFlag, 99, 0,
            0, 0, 0, 7, 7, 7,
            0.0d, 0.0d, 0.0d,
            -3.0d, -3.0d, -30.0d,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        );
        // Space B: closer in front at z=-12, WRI enabled.
        int sidB = reg.upsert(
            1, 0, wriFlag, 99, 0,
            16, 0, 0, 23, 7, 7,
            16.0d, 0.0d, 0.0d,
            -3.0d, -3.0d, -12.0d,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        );
        // Space C: behind camera at z=+20 -> frustum culled.
        int sidC = reg.upsert(
            1, 0, wriFlag, 99, 0,
            32, 0, 0, 39, 7, 7,
            32.0d, 0.0d, 0.0d,
            -3.0d, -3.0d, 20.0d,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        );
        // Space D: outside frustum far to the right (x=+100, z=-10) -> frustum culled.
        int sidD = reg.upsert(
            1, 0, wriFlag, 99, 0,
            48, 0, 0, 55, 7, 7,
            48.0d, 0.0d, 0.0d,
            100.0d, 0.0d, -10.0d,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        );
        // Space E: beyond render distance (z=-150 with renderDist=64) -> distance culled.
        int sidE = reg.upsert(
            1, 0, wriFlag, 99, 0,
            64, 0, 0, 71, 7, 7,
            64.0d, 0.0d, 0.0d,
            0.0d, 0.0d, -150.0d,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        );
        // Space F: in front at z=-15, but WITHOUT POSED_SPACE_FLAG_WRI_PASS -> skipped.
        int sidF = reg.upsert(
            1, 0, ServerPolicyCodec.POSED_SPACE_FLAG_RAYCAST, 99, 0,
            80, 0, 0, 87, 7, 7,
            80.0d, 0.0d, 0.0d,
            0.0d, 0.0d, -15.0d,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        );
        // Space G: wrong world dimension -> skipped.
        int sidG = reg.upsert(
            1, 0, wriFlag, 99, -1,
            96, 0, 0, 103, 7, 7,
            96.0d, 0.0d, 0.0d,
            0.0d, 0.0d, -15.0d,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        );
        check(sidA != 0 && sidB != 0 && sidC != 0 && sidD != 0 && sidE != 0 && sidF != 0 && sidG != 0,
            "all 7 visibility test spaces registered");

        Mc264PosedSpaceRegistry.PosedSpace[] out = new Mc264PosedSpaceRegistry.PosedSpace[Mc264PosedSpaceRegistry.MAX_POSED_WRI_SPACES_PER_FRAME];
        double[] distSq = new double[Mc264PosedSpaceRegistry.MAX_POSED_WRI_SPACES_PER_FRAME];
        int visible = Mc264PosedSpaceRegistry.collectVisibleWriSpaces(
            reg, 0, 0.0d, 0.0d, 0.0d, 64.0d, vp, out, distSq
        );
        check(visible == 2, "only spaces B and A pass flag/dim/distance/frustum checks (got " + visible + ")");
        check(out[0].spaceId == sidB && out[1].spaceId == sidA, "nearest-first sort puts B before A");

        // Reverse-Z [0, 1] perspective (Renderpearl 26.4.1 convention: near=0.1 -> z=1, far=200 -> z=0, m23 > 0).
        float[] vpRevZ = new float[16];
        vpRevZ[0] = 1.0f;
        vpRevZ[5] = 1.0f;
        vpRevZ[10] = 0.1f / (200.0f - 0.1f);
        vpRevZ[11] = -1.0f;
        vpRevZ[14] = (200.0f * 0.1f) / (200.0f - 0.1f);
        int visibleRevZ = Mc264PosedSpaceRegistry.collectVisibleWriSpaces(
            reg, 0, 0.0d, 0.0d, 0.0d, 64.0d, vpRevZ, out, distSq
        );
        check(visibleRevZ == 2, "reverse-Z frustum keeps only B and A (got " + visibleRevZ + ")");
        check(out[0].spaceId == sidB && out[1].spaceId == sidA, "reverse-Z nearest-first puts B before A");

        // Cap at MAX_POSED_WRI_SPACES_PER_FRAME (32) when 40 spaces are visible.
        Mc264PosedSpaceRegistry.Registry manyReg = new Mc264PosedSpaceRegistry.Registry();
        for (int i = 0; i < 40; i++) {
            int sid = manyReg.upsert(
                1, 0, wriFlag, 99, 0,
                i * 16, 0, 0, i * 16 + 7, 7, 7,
                i * 16.0d, 0.0d, 0.0d,
                0.0d, 0.0d, -(5.0d + i * 1.5d),
                0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
            );
            check(sid != 0, "manyReg space " + i);
        }
        int capped = Mc264PosedSpaceRegistry.collectVisibleWriSpaces(
            manyReg, 0, 0.0d, 0.0d, 0.0d, 256.0d, vp, out, distSq
        );
        check(capped == Mc264PosedSpaceRegistry.MAX_POSED_WRI_SPACES_PER_FRAME, "capped at 32 spaces per frame");
        for (int i = 1; i < capped; i++) {
            check(distSq[i - 1] <= distSq[i], "sorted non-decreasing distance squared at " + i);
        }

        // Inverse camera pose: +90 deg Y around pivot (4100, 128, 4100) -> world origin (100, 70, 200), scale 2.0.
        float halfS = (float) Math.sqrt(0.5d);
        int sidRot = reg.upsert(
            2, 0, wriFlag, 99, 0,
            4096, 128, 4096, 4111, 140, 4111,
            4100.0d, 128.0d, 4100.0d,
            100.0d, 70.0d, 200.0d,
            0.0f, halfS, 0.0f, halfS, 2.0f, 0
        );
        Mc264PosedSpaceRegistry.PosedSpace spRot = reg.findById(sidRot);
        // World camera at (104, 72, 198): local offset (4, 2, -2) -> inv rot (-90 deg Y) -> (2, 2, 4) -> /2 -> (1, 1, 2) + pivot.
        check(near(spRot.worldToSrcX(104.0d, 72.0d, 198.0d), 4101.0d, 1.0e-5d), "inverse camera X");
        check(near(spRot.worldToSrcY(104.0d, 72.0d, 198.0d), 129.0d, 1.0e-5d), "inverse camera Y");
        check(near(spRot.worldToSrcZ(104.0d, 72.0d, 198.0d), 4102.0d, 1.0e-5d), "inverse camera Z");
        // World look yaw=0 (looking +Z) under +90 deg Y space maps to local look along -X (MC yaw=+90 deg).
        float[] localLook = spRot.worldLookToSrc(0.0f, -15.0f);
        check(near(localLook[0], 90.0f, 1.0e-3d), "inverse camera yaw rotated +90 deg (got " + localLook[0] + ")");
        check(near(localLook[1], -15.0f, 1.0e-3d), "inverse camera pitch preserved");

        // SYNC_OP_POSED_SPACE_RENDER_POSE client handler (applyClientRenderPoseUnchecked).
        Mc264PosedSpaceRegistry.CLIENT.clearAll();
        try {
            int cSid = Mc264PosedSpaceRegistry.CLIENT.upsert(
                5, 0, wriFlag, 99, 0,
                0, 0, 0, 15, 15, 15,
                0.0d, 0.0d, 0.0d,
                10.0d, 64.0d, 20.0d,
                0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
            );
            int epochBefore = Mc264PosedSpaceRegistry.CLIENT.mutationEpoch();
            byte[] req = new byte[com.marrow.hostcore.ClientVfxCodec.POSED_SPACE_RENDER_POSE_REQ_BYTES];
            com.marrow.hostcore.HostCallCodec.putLe32(req, 0, 5);
            com.marrow.hostcore.HostCallCodec.putLe32(req, 4, cSid);
            com.marrow.hostcore.HostCallCodec.putLe32(req, 8, 0);
            com.marrow.hostcore.HostCallCodec.putLe32(req, 12, Float.floatToRawIntBits(1.5f));
            com.marrow.hostcore.HostCallCodec.putLe64(req, 16, Double.doubleToRawLongBits(55.5d));
            com.marrow.hostcore.HostCallCodec.putLe64(req, 24, Double.doubleToRawLongBits(77.25d));
            com.marrow.hostcore.HostCallCodec.putLe64(req, 32, Double.doubleToRawLongBits(-12.5d));
            com.marrow.hostcore.HostCallCodec.putLe32(req, 40, Float.floatToRawIntBits(0.0f));
            com.marrow.hostcore.HostCallCodec.putLe32(req, 44, Float.floatToRawIntBits(halfS));
            com.marrow.hostcore.HostCallCodec.putLe32(req, 48, Float.floatToRawIntBits(0.0f));
            com.marrow.hostcore.HostCallCodec.putLe32(req, 52, Float.floatToRawIntBits(halfS));
            byte[] resp = new byte[1];
            check(Mc264PosedSpaceRegistry.applyClientRenderPoseUnchecked(req, req.length, resp, 1) == 1,
                "render pose returns 1 byte");
            check(resp[0] == 1, "render pose succeeded");
            // 120 FPS pose updates must NOT bump mutationEpoch (preserves 20-frame WRI auto-throttle);
            // structural upsert/free bumps mutationEpoch.
            check(Mc264PosedSpaceRegistry.CLIENT.mutationEpoch() == epochBefore,
                "render pose preserves mutationEpoch for WRI auto-throttle");
            Mc264PosedSpaceRegistry.PosedSpace updated = Mc264PosedSpaceRegistry.CLIENT.findById(cSid);
            check(updated != null && near(updated.worldOriginX, 55.5d, 1.0e-6d) && near(updated.scale, 1.5d, 1.0e-6d),
                "client render pose updated in registry");

            // Wrong owner slot rejected (resp[0] == 0).
            com.marrow.hostcore.HostCallCodec.putLe32(req, 0, 9);
            resp[0] = 99;
            check(Mc264PosedSpaceRegistry.applyClientRenderPoseUnchecked(req, req.length, resp, 1) == 1 && resp[0] == 0,
                "wrong owner slot rejected");
            // Bad length returns HC_ERR_BAD_ARG.
            check(Mc264PosedSpaceRegistry.applyClientRenderPoseUnchecked(req, 12, resp, 1)
                == com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG, "short req rejected");
        } finally {
            Mc264PosedSpaceRegistry.CLIENT.clearAll();
        }
    }

    private static void testMimicThreadLocalOverrideAndSceneDirtyPropagation() throws Exception {
        Mc264MimicModels.reset();
        Mc264PosedSpaceRegistry.CLIENT.clearAll();
        Mc264PosedBlockScene.clearSceneStatesForTest();
        try {
            // Seed distinct tints and layer tints across activeDim=0 and posed srcDim=99 and srcDim=100.
            Mc264MimicModels.setActiveContext(0, null);
            Mc264MimicModels.putTintForTest(0, 1, 10, 64, 10, 0xFF112233);
            Mc264MimicModels.putTintForTest(99, 1, 4100, 128, 4100, 0xFF445566);
            Mc264MimicModels.putTintForTest(100, 1, 5100, 200, 5100, 0xFF778899);
            Mc264MimicModels.putLayerTintForTest(0, 1, 10, 64, 10, 1, 0xFFAABBCC);
            Mc264MimicModels.putLayerTintForTest(99, 1, 4100, 128, 4100, 1, 0xFFDDEEFF);

            // Two worker threads resolve their own ThreadLocal MimicSpaceOverride concurrently while main thread uses activeDim=0.
            java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(2);
            java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.atomic.AtomicReference<Throwable> workerErr = new java.util.concurrent.atomic.AtomicReference<>();

            Thread w1 = new Thread(() -> {
                Mc264MimicModels.setMimicSpaceOverride(new Mc264MimicModels.MimicSpaceOverride(99, 4096, 128, 4096));
                try {
                    ready.countDown();
                    go.await();
                    for (int i = 0; i < 200; i++) {
                        Mc264MimicModels.TintEntry t = Mc264MimicModels.resolveEffectiveTint(4, 0, 4);
                        if (t == null || t.argb() != 0xFF445566) {
                            throw new AssertionError("worker1 tint mismatch: " + t);
                        }
                        Mc264MimicModels.TintEntry lt = Mc264MimicModels.resolveEffectiveLayerTint(4, 0, 4, 1);
                        if (lt == null || lt.argb() != 0xFFDDEEFF) {
                            throw new AssertionError("worker1 layer tint mismatch: " + lt);
                        }
                    }
                } catch (Throwable ex) {
                    workerErr.compareAndSet(null, ex);
                } finally {
                    Mc264MimicModels.clearMimicSpaceOverride();
                }
            }, "test-mimic-w1");

            Thread w2 = new Thread(() -> {
                Mc264MimicModels.setMimicSpaceOverride(new Mc264MimicModels.MimicSpaceOverride(100, 5096, 200, 5096));
                try {
                    ready.countDown();
                    go.await();
                    for (int i = 0; i < 200; i++) {
                        Mc264MimicModels.TintEntry t = Mc264MimicModels.resolveEffectiveTint(4, 0, 4);
                        if (t == null || t.argb() != 0xFF778899) {
                            throw new AssertionError("worker2 tint mismatch: " + t);
                        }
                    }
                } catch (Throwable ex) {
                    workerErr.compareAndSet(null, ex);
                } finally {
                    Mc264MimicModels.clearMimicSpaceOverride();
                }
            }, "test-mimic-w2");

            w1.start();
            w2.start();
            check(ready.await(5, java.util.concurrent.TimeUnit.SECONDS), "mimic workers ready");
            go.countDown();

            // Main thread unaffected by worker overrides.
            for (int i = 0; i < 200; i++) {
                Mc264MimicModels.TintEntry mainT = Mc264MimicModels.resolveEffectiveTint(10, 64, 10);
                check(mainT != null && mainT.argb() == 0xFF112233, "main thread keeps activeDim=0 tint");
                Mc264MimicModels.TintEntry mainLt = Mc264MimicModels.resolveEffectiveLayerTint(10, 64, 10, 1);
                check(mainLt != null && mainLt.argb() == 0xFFAABBCC, "main thread keeps activeDim=0 layer tint");
            }
            w1.join(5000);
            w2.join(5000);
            check(workerErr.get() == null, "concurrent worker ThreadLocal mimic overrides error-free: " + workerErr.get());
            check(Mc264MimicModels.currentMimicSpaceOverride() == null, "main thread override still null");

            // Dirty propagation: linked PosedSpace (ownerSlot=3, sceneId=77, srcDim=99, min=(4096, 128, 4096)).
            int sid = Mc264PosedSpaceRegistry.CLIENT.upsert(
                3, 0, ServerPolicyCodec.POSED_SPACE_FLAG_WRI_PASS, 99, 0,
                4096, 128, 4096, 4127, 159, 4127,
                4096.0d, 128.0d, 4096.0d,
                0.0d, 64.0d, 0.0d,
                0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 77
            );
            check(sid != 0, "linked scene posed space registered");
            // Register local sections (0,0,0) and (1,0,0) as occupied in scene (slot=3, sceneId=77).
            Mc264PosedBlockScene.registerOccupiedSectionForTest(3, 77, 0, 0, 0);
            Mc264PosedBlockScene.registerOccupiedSectionForTest(3, 77, 1, 0, 0);
            check(!Mc264PosedBlockScene.isSectionPendingForTest(3, 77, 0, 0, 0), "sec (0,0,0) initially clean");
            check(!Mc264PosedBlockScene.isSectionPendingForTest(3, 77, 1, 0, 0), "sec (1,0,0) initially clean");

            // Single-block markDirty at (4100, 130, 4100) -> local (4, 2, 4) -> section (0, 0, 0) marked pending!
            int marked1 = Mc264PosedBlockScene.markDirtyForPosedSpaceBlock(99, 4100, 130, 4100);
            check(marked1 == 1, "single-block dirty propagated to 1 linked scene section");
            check(Mc264PosedBlockScene.isSectionPendingForTest(3, 77, 0, 0, 0), "sec (0,0,0) pending after block dirty");
            check(!Mc264PosedBlockScene.isSectionPendingForTest(3, 77, 1, 0, 0), "sec (1,0,0) untouched");

            // Batch section markDirty for world section (4112>>4=257, 128>>4=8, 4096>>4=256) -> local section (1, 0, 0)!
            java.util.Set<Long> secKeys = java.util.Set.of(Mc264MimicModels.packPos(4112 >> 4, 128 >> 4, 4096 >> 4));
            int marked2 = Mc264PosedBlockScene.markDirtyForPosedSpaceSections(99, secKeys);
            check(marked2 == 1, "batch section dirty propagated to sec (1,0,0)");
            check(Mc264PosedBlockScene.isSectionPendingForTest(3, 77, 1, 0, 0), "sec (1,0,0) pending after section dirty");
        } finally {
            Mc264MimicModels.clearMimicSpaceOverride();
            Mc264MimicModels.reset();
            Mc264PosedSpaceRegistry.CLIENT.clearAll();
            Mc264PosedBlockScene.clearSceneStatesForTest();
        }
    }

    private static void testLevelEventRelay() {
        check(Mc264PosedSpaceRegistry.LEVEL_EVENT_PARTICLES_SHOOT_SMOKE
            == net.minecraft.world.level.block.LevelEvent.PARTICLES_SHOOT_SMOKE,
            "LEVEL_EVENT_PARTICLES_SHOOT_SMOKE matches MC LevelEvent constant (2000)");
        check(Mc264PosedSpaceRegistry.LEVEL_EVENT_PARTICLES_SHOOT_WHITE_SMOKE
            == net.minecraft.world.level.block.LevelEvent.PARTICLES_SHOOT_WHITE_SMOKE,
            "LEVEL_EVENT_PARTICLES_SHOOT_WHITE_SMOKE matches MC LevelEvent constant (2010)");
        check(Mc264PosedSpaceRegistry.POSED_SPACE_LEVEL_EVENT_MAX_PER_TICK == 256,
            "POSED_SPACE_LEVEL_EVENT_MAX_PER_TICK == 256");

        Mc264PosedSpaceRegistry.Registry reg = new Mc264PosedSpaceRegistry.Registry();
        int apFlags = ServerPolicyCodec.POSED_SPACE_FLAG_AUDIO_PARTICLES;
        int[] outInts = new int[5];
        double[] outPosRad = new double[4];

        // 1. Position transform, BlockPos.containing rounding, and scaled broadcast radius.
        // +90 deg yaw around +Y at pivot (4100, 128, 4100) -> world origin (100, 70, 200), scale 2.0.
        float sin45 = (float) Math.sqrt(0.5d);
        int sidYaw90 = reg.upsert(
            1, 0, apFlags, 99, 0,
            4096, 128, 4096, 4111, 140, 4111,
            4100.0d, 128.0d, 4100.0d,
            100.0d, 70.0d, 200.0d,
            0.0f, sin45, 0.0f, sin45, 2.0f, 0
        );
        check(sidYaw90 != 0, "yaw90 level-event space registered");
        Mc264PosedSpaceRegistry.PosedSpace spYaw90 = reg.findById(sidYaw90);
        // Source block (4101, 129, 4100) -> center (4101.5, 129.5, 4100.5).
        // Delta from pivot = (1.5, 1.5, 0.5).
        // +90 deg Y rotates (dx, dy, dz) -> (dz, dy, -dx) = (0.5, 1.5, -1.5).
        // Scaled by 2.0 + origin (100, 70, 200) -> (101.0, 73.0, 197.0).
        check(Mc264PosedSpaceRegistry.computeLevelEventRelay(
            spYaw90, 99, 4101, 129, 4100, 1000, 0, 64.0d, outInts, outPosRad
        ), "dispenser click levelEvent relayed");
        check(outInts[0] == 0, "worldDim == 0");
        check(outInts[1] == 101 && outInts[2] == 73 && outInts[3] == 197,
            "world BlockPos == (101, 73, 197)");
        check(outInts[4] == 0, "non-directional levelEvent data preserved");
        checkNear(outPosRad[0], 101.0d, 1.0e-5d, "wx == 101.0");
        checkNear(outPosRad[1], 73.0d, 1.0e-5d, "wy == 73.0");
        checkNear(outPosRad[2], 197.0d, 1.0e-5d, "wz == 197.0");
        checkNear(outPosRad[3], 128.0d, 1.0e-5d, "radius == 64 * max(1, 2.0) == 128");

        // Non-directional event data (e.g. splash potion color 0x3F76E4) preserved verbatim.
        check(Mc264PosedSpaceRegistry.computeLevelEventRelay(
            spYaw90, 99, 4101, 129, 4100, 2002, 0x3F76E4, 64.0d, outInts, outPosRad
        ), "splash potion levelEvent relayed");
        check(outInts[4] == 0x3F76E4, "splash potion color data preserved");

        // Non-finite or non-positive baseRadius falls back to 64.0 * max(1, scale).
        check(Mc264PosedSpaceRegistry.computeLevelEventRelay(
            spYaw90, 99, 4101, 129, 4100, 1500, 1, Double.NaN, outInts, outPosRad
        ), "NaN baseRadius falls back to 64.0");
        checkNear(outPosRad[3], 128.0d, 1.0e-5d, "fallback radius scaled by 2.0");

        // 2. Directional PARTICLES_SHOOT_SMOKE (2000) and PARTICLES_SHOOT_WHITE_SMOKE (2010)
        // rotation across 90 / 180 / 270 deg yaw and +/-90 deg pitch.
        // Canonical 3D faces: 0=DOWN, 1=UP, 2=NORTH(-Z), 3=SOUTH(+Z), 4=WEST(-X), 5=EAST(+X).
        // +90 deg Y: NORTH(2)->WEST(4), SOUTH(3)->EAST(5), WEST(4)->SOUTH(3), EAST(5)->NORTH(2), UP->UP, DOWN->DOWN.
        int[] expYaw90 = { 0, 1, 4, 5, 3, 2 };
        for (int f = 0; f < 6; f++) {
            check(Mc264PosedSpaceRegistry.mapLevelEventData(spYaw90, 2000, f) == expYaw90[f],
                "yaw90 smoke face " + f + " -> " + expYaw90[f]);
            check(Mc264PosedSpaceRegistry.mapLevelEventData(spYaw90, 2010, f) == expYaw90[f],
                "yaw90 white smoke face " + f + " -> " + expYaw90[f]);
        }
        // Negative and out-of-range data wrap matching Direction.from3DDataValue(data) = abs(data % 6).
        check(Mc264PosedSpaceRegistry.mapLevelEventData(spYaw90, 2000, 8) == expYaw90[2],
            "data=8 wraps to face 2");
        check(Mc264PosedSpaceRegistry.mapLevelEventData(spYaw90, 2000, -3) == expYaw90[3],
            "data=-3 wraps to face 3");
        check(Mc264PosedSpaceRegistry.mapLevelEventData(spYaw90, 2000, Integer.MIN_VALUE) == expYaw90[2],
            "data=Integer.MIN_VALUE wraps safely to face 2");

        // 180 deg Y: q = (0, 1, 0, 0). NORTH(2)<->SOUTH(3), WEST(4)<->EAST(5).
        int sidYaw180 = reg.upsert(
            1, 0, apFlags, 99, 0,
            4200, 128, 4200, 4215, 140, 4215,
            4200.0d, 128.0d, 4200.0d, 0.0d, 64.0d, 0.0d,
            0.0f, 1.0f, 0.0f, 0.0f, 0.5f, 0
        );
        Mc264PosedSpaceRegistry.PosedSpace spYaw180 = reg.findById(sidYaw180);
        int[] expYaw180 = { 0, 1, 3, 2, 5, 4 };
        for (int f = 0; f < 6; f++) {
            check(Mc264PosedSpaceRegistry.mapLevelEventData(spYaw180, 2000, f) == expYaw180[f],
                "yaw180 smoke face " + f + " -> " + expYaw180[f]);
        }
        // Scale < 1.0 clamps radius multiplier to max(1.0, scale) == 1.0.
        check(Mc264PosedSpaceRegistry.computeLevelEventRelay(
            spYaw180, 99, 4201, 128, 4201, 2000, 2, 64.0d, outInts, outPosRad
        ), "scale 0.5 space relays smoke");
        check(outInts[4] == 3, "yaw180 NORTH(2) -> SOUTH(3)");
        checkNear(outPosRad[3], 64.0d, 1.0e-5d, "scale 0.5 keeps radius >= 64.0");

        // 270 deg Y (= -90 deg Y): q = (0, -sin45, 0, sin45).
        // NORTH(2)->EAST(5), SOUTH(3)->WEST(4), WEST(4)->NORTH(2), EAST(5)->SOUTH(3).
        int sidYaw270 = reg.upsert(
            1, 0, apFlags, 99, 0,
            4300, 128, 4300, 4315, 140, 4315,
            4300.0d, 128.0d, 4300.0d, 0.0d, 64.0d, 0.0d,
            0.0f, -sin45, 0.0f, sin45, 1.0f, 0
        );
        Mc264PosedSpaceRegistry.PosedSpace spYaw270 = reg.findById(sidYaw270);
        int[] expYaw270 = { 0, 1, 5, 4, 2, 3 };
        for (int f = 0; f < 6; f++) {
            check(Mc264PosedSpaceRegistry.mapLevelEventData(spYaw270, 2000, f) == expYaw270[f],
                "yaw270 smoke face " + f + " -> " + expYaw270[f]);
        }

        // +90 deg pitch around +X: q = (sin45, 0, 0, sin45).
        // (0,1,0) UP->SOUTH(3), (0,-1,0) DOWN->NORTH(2), (0,0,-1) NORTH->UP(1), (0,0,1) SOUTH->DOWN(0), WEST/EAST unchanged.
        int sidPitch90 = reg.upsert(
            1, 0, apFlags, 99, 0,
            4400, 128, 4400, 4415, 140, 4415,
            4400.0d, 128.0d, 4400.0d, 0.0d, 64.0d, 0.0d,
            sin45, 0.0f, 0.0f, sin45, 1.0f, 0
        );
        Mc264PosedSpaceRegistry.PosedSpace spPitch90 = reg.findById(sidPitch90);
        int[] expPitch90 = { 2, 3, 1, 0, 4, 5 };
        for (int f = 0; f < 6; f++) {
            check(Mc264PosedSpaceRegistry.mapLevelEventData(spPitch90, 2000, f) == expPitch90[f],
                "pitch+90 smoke face " + f + " -> " + expPitch90[f]);
        }

        // -90 deg pitch around +X: q = (-sin45, 0, 0, sin45).
        // UP(1)->NORTH(2), DOWN(0)->SOUTH(3), NORTH(2)->DOWN(0), SOUTH(3)->UP(1), WEST/EAST unchanged.
        int sidPitchNeg90 = reg.upsert(
            1, 0, apFlags, 99, 0,
            4500, 128, 4500, 4515, 140, 4515,
            4500.0d, 128.0d, 4500.0d, 0.0d, 64.0d, 0.0d,
            -sin45, 0.0f, 0.0f, sin45, 1.0f, 0
        );
        Mc264PosedSpaceRegistry.PosedSpace spPitchNeg90 = reg.findById(sidPitchNeg90);
        int[] expPitchNeg90 = { 3, 2, 0, 1, 4, 5 };
        for (int f = 0; f < 6; f++) {
            check(Mc264PosedSpaceRegistry.mapLevelEventData(spPitchNeg90, 2000, f) == expPitchNeg90[f],
                "pitch-90 smoke face " + f + " -> " + expPitchNeg90[f]);
        }

        // 3. POSED_SPACE_FLAG_AUDIO_PARTICLES opt-in check.
        int sidNoFlag = reg.upsert(
            1, 0, ServerPolicyCodec.POSED_SPACE_FLAG_RAYCAST, 99, 0,
            4600, 128, 4600, 4615, 140, 4615,
            4600.0d, 128.0d, 4600.0d, 0.0d, 64.0d, 0.0d,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        );
        Mc264PosedSpaceRegistry.PosedSpace spNoFlag = reg.findById(sidNoFlag);
        check(!Mc264PosedSpaceRegistry.computeLevelEventRelay(
            spNoFlag, 99, 4605, 130, 4605, 1000, 0, 64.0d, outInts, outPosRad
        ), "space without POSED_SPACE_FLAG_AUDIO_PARTICLES does not relay");

        // 4. Outside source bounds or wrong srcDim rejected.
        check(!Mc264PosedSpaceRegistry.computeLevelEventRelay(
            spYaw90, 99, 4095, 129, 4100, 1000, 0, 64.0d, outInts, outPosRad
        ), "block outside source AABB rejected");
        check(!Mc264PosedSpaceRegistry.computeLevelEventRelay(
            spYaw90, 0, 4101, 129, 4100, 1000, 0, 64.0d, outInts, outPosRad
        ), "wrong srcDim rejected");

        // 5. Same-dim recursion guard (sp.worldDim == sp.srcDim).
        int sidSameDim = reg.upsert(
            1, 0, apFlags, 0, 0,
            5000, 64, 5000, 5015, 80, 5015,
            5000.0d, 64.0d, 5000.0d, 100.0d, 64.0d, 100.0d,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        );
        Mc264PosedSpaceRegistry.PosedSpace spSameDim = reg.findById(sidSameDim);
        check(!Mc264PosedSpaceRegistry.computeLevelEventRelay(
            spSameDim, 0, 5005, 70, 5005, 1000, 0, 64.0d, outInts, outPosRad
        ), "same-dim posed space does not re-relay");

        // 6. Finiteness and int-range overflow rejection.
        int sidHuge = reg.upsert(
            1, 0, apFlags, 99, 0,
            4700, 128, 4700, 4715, 140, 4715,
            4700.0d, 128.0d, 4700.0d, 1.0e20d, 64.0d, 0.0d,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
        );
        Mc264PosedSpaceRegistry.PosedSpace spHuge = reg.findById(sidHuge);
        check(!Mc264PosedSpaceRegistry.computeLevelEventRelay(
            spHuge, 99, 4705, 130, 4705, 1000, 0, 64.0d, outInts, outPosRad
        ), "world coord exceeding int BlockPos range rejected");

        // 7. Per-tick cap (256/tick) and clean reset on clearAll().
        Mc264PosedSpaceRegistry.clearAll();
        for (int i = 0; i < Mc264PosedSpaceRegistry.POSED_SPACE_LEVEL_EVENT_MAX_PER_TICK; i++) {
            check(Mc264PosedSpaceRegistry.tryConsumeServerLevelEventBudget(100),
                "level-event budget allows slot " + i);
        }
        check(!Mc264PosedSpaceRegistry.tryConsumeServerLevelEventBudget(100),
            "level-event budget caps at 256 per tick");
        check(Mc264PosedSpaceRegistry.tryConsumeServerLevelEventBudget(101),
            "level-event budget resets on next tick");
        // Exhaust tick 101 then verify clearAll() resets even for the same tick 101.
        for (int i = 1; i < Mc264PosedSpaceRegistry.POSED_SPACE_LEVEL_EVENT_MAX_PER_TICK; i++) {
            check(Mc264PosedSpaceRegistry.tryConsumeServerLevelEventBudget(101),
                "level-event budget tick 101 slot " + i);
        }
        check(!Mc264PosedSpaceRegistry.tryConsumeServerLevelEventBudget(101),
            "level-event budget tick 101 exhausted");
        Mc264PosedSpaceRegistry.clearAll();
        check(Mc264PosedSpaceRegistry.tryConsumeServerLevelEventBudget(101),
            "clearAll() resets level-event budget cleanly");
        Mc264PosedSpaceRegistry.clearAll();
    }

    public static void main(String[] args) throws Exception {
        testRegistryLifecycleAndDisjointBounds();
        testTransformsDropsReachAndMbs1Sync();
        testDeferredProxiedActQueueAndValidator();
        testFlagsAndVersionPolicyCompat();
        testMultiSpaceRaycastHeightmapAndAliasCache();
        testAudioParticleRelayAndVirtualTracking();
        testLevelEventRelay();
        testWriVisibilityCullingRenderPoseAndInverseCamera();
        testMimicThreadLocalOverrideAndSceneDirtyPropagation();
        System.out.println("Mc264PosedSpaceTest: OK (" + passed + " assertions)");
    }
}
