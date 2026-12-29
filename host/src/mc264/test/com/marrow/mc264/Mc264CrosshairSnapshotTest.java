package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.PlayerInvSync;
import com.marrow.mc264.Mc264Adapter.CrosshairSnapshot;
import java.nio.file.Path;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

/** Unit tests for reusing unchanged {@link Mc264Adapter.CrosshairSnapshot} values (#3929). */
public final class Mc264CrosshairSnapshotTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkMatchesParity(
        CrosshairSnapshot base,
        long peid, int kind, int face,
        double x, double y, double z,
        int bx, int by, int bz, long eid,
        boolean expected, String label
    ) {
        boolean got = base.matches(peid, kind, face, x, y, z, bx, by, bz, eid);
        boolean eq = base.equals(new CrosshairSnapshot(peid, kind, face, x, y, z, bx, by, bz, eid));
        check(got == expected, label + ": expected " + expected + " got " + got);
        check(got == eq, label + ": matches() diverged from record.equals()");
    }

    public static void main(String[] args) {
        // 1. Pure component-equality and record.equals parity (runs on slim 18-JAR CP).
        CrosshairSnapshot blk = new CrosshairSnapshot(
            101L, PlayerInvSync.TARGET_BLOCK, 2, 0.5, -58.25, 3.0, 0, -59, 3, 0L);
        checkMatchesParity(blk, 101L, PlayerInvSync.TARGET_BLOCK, 2, 0.5, -58.25, 3.0, 0, -59, 3, 0L, true, "identical block");
        checkMatchesParity(blk, 102L, PlayerInvSync.TARGET_BLOCK, 2, 0.5, -58.25, 3.0, 0, -59, 3, 0L, false, "player id");
        checkMatchesParity(blk, 101L, PlayerInvSync.TARGET_ENTITY, 2, 0.5, -58.25, 3.0, 0, -59, 3, 0L, false, "kind");
        checkMatchesParity(blk, 101L, PlayerInvSync.TARGET_BLOCK, 3, 0.5, -58.25, 3.0, 0, -59, 3, 0L, false, "face");
        checkMatchesParity(blk, 101L, PlayerInvSync.TARGET_BLOCK, 2, Math.nextUp(0.5), -58.25, 3.0, 0, -59, 3, 0L, false, "sub-block x");
        checkMatchesParity(blk, 101L, PlayerInvSync.TARGET_BLOCK, 2, 0.5, Math.nextUp(-58.25), 3.0, 0, -59, 3, 0L, false, "sub-block y");
        checkMatchesParity(blk, 101L, PlayerInvSync.TARGET_BLOCK, 2, 0.5, -58.25, Math.nextDown(3.0), 0, -59, 3, 0L, false, "sub-block z");
        checkMatchesParity(blk, 101L, PlayerInvSync.TARGET_BLOCK, 2, 0.5, -58.25, 3.0, 1, -59, 3, 0L, false, "bx");
        checkMatchesParity(blk, 101L, PlayerInvSync.TARGET_BLOCK, 2, 0.5, -58.25, 3.0, 0, -58, 3, 0L, false, "by");
        checkMatchesParity(blk, 101L, PlayerInvSync.TARGET_BLOCK, 2, 0.5, -58.25, 3.0, 0, -59, 4, 0L, false, "bz");
        checkMatchesParity(blk, 101L, PlayerInvSync.TARGET_BLOCK, 2, 0.5, -58.25, 3.0, 0, -59, 3, 7L, false, "entityId");

        // Signed zero and NaN parity with record.equals.
        CrosshairSnapshot zero = new CrosshairSnapshot(
            1L, PlayerInvSync.TARGET_BLOCK, 0, 0.0, 0.0, 0.0, 0, 0, 0, 0L);
        checkMatchesParity(zero, 1L, PlayerInvSync.TARGET_BLOCK, 0, -0.0, 0.0, 0.0, 0, 0, 0, 0L, false, "signed zero x");
        checkMatchesParity(zero, 1L, PlayerInvSync.TARGET_BLOCK, 0, 0.0, -0.0, 0.0, 0, 0, 0, 0L, false, "signed zero y");
        checkMatchesParity(zero, 1L, PlayerInvSync.TARGET_BLOCK, 0, 0.0, 0.0, -0.0, 0, 0, 0, 0L, false, "signed zero z");
        CrosshairSnapshot nan = new CrosshairSnapshot(
            1L, PlayerInvSync.TARGET_ENTITY, PlayerInvSync.FACE_NONE, Double.NaN, 1.0, 2.0, 0, 0, 0, 9L);
        checkMatchesParity(nan, 1L, PlayerInvSync.TARGET_ENTITY, PlayerInvSync.FACE_NONE,
            Double.longBitsToDouble(0x7ff8000000000001L), 1.0, 2.0, 0, 0, 0, 9L, true, "canonical NaN");

        if (Mc264CrosshairSnapshotTest.class.getClassLoader().getResource("org/slf4j/Logger.class") == null
            || Mc264CrosshairSnapshotTest.class.getClassLoader().getResource("com/mojang/util/UndashedUuid.class") == null) {
            System.out.println("[Mc264CrosshairSnapshotTest] SKIP adapter transition checks on compile-only CP");
            System.out.println("[Mc264CrosshairSnapshotTest] PASS (" + checks + " checks)");
            return;
        }

        // 2. Adapter identity-reuse and transition checks on bootstrapped 26.4.1 runtime CP.
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        HostCoreRuntime rt = new HostCoreRuntime(
            NativeBackend.create(), Path.of("."), HostAbi.MC_26_4_1, true, false, false);
        Mc264Adapter ad = new Mc264Adapter(rt);
        check(ad.localCrosshairForTest() == CrosshairSnapshot.NONE, "initial is NONE");

        // Miss stays NONE.
        BlockHitResult miss = BlockHitResult.miss(new Vec3(0.5, -58.0, 3.0), Direction.NORTH, new BlockPos(0, -59, 3));
        ad.updateLocalCrosshair(10L, miss);
        check(ad.localCrosshairForTest() == CrosshairSnapshot.NONE, "miss stays NONE");

        // Block hit: first allocates, identical repeat (even with a distinct BlockHitResult instance) reuses identity.
        BlockHitResult b1 = new BlockHitResult(new Vec3(0.5, -58.25, 3.0), Direction.NORTH, new BlockPos(0, -59, 3), false);
        BlockHitResult b2 = new BlockHitResult(new Vec3(0.5, -58.25, 3.0), Direction.NORTH, new BlockPos(0, -59, 3), false);
        ad.updateLocalCrosshair(10L, b1);
        CrosshairSnapshot s1 = ad.localCrosshairForTest();
        check(s1.kind() == PlayerInvSync.TARGET_BLOCK && s1.playerEntityId() == 10L, "first block published");
        ad.updateLocalCrosshair(10L, b2);
        check(ad.localCrosshairForTest() == s1, "identical block hit reuses snapshot identity");

        // Sub-block movement within the same block publishes a new snapshot.
        BlockHitResult bMoved = new BlockHitResult(new Vec3(0.51, -58.25, 3.0), Direction.NORTH, new BlockPos(0, -59, 3), false);
        ad.updateLocalCrosshair(10L, bMoved);
        CrosshairSnapshot s2 = ad.localCrosshairForTest();
        check(s2 != s1 && s2.x() == 0.51, "sub-block move replaces snapshot");

        // Player replacement with identical hit publishes a new snapshot.
        ad.updateLocalCrosshair(11L, bMoved);
        CrosshairSnapshot s3 = ad.localCrosshairForTest();
        check(s3 != s2 && s3.playerEntityId() == 11L, "player replacement replaces snapshot");

        // Entity hit transition, reuse, and target-id change.
        ad.publishLocalCrosshair(11L, PlayerInvSync.TARGET_ENTITY, PlayerInvSync.FACE_NONE, 0.5, -59.0, 3.5, 0, 0, 0, 42L);
        CrosshairSnapshot e1 = ad.localCrosshairForTest();
        check(e1 != s3 && e1.kind() == PlayerInvSync.TARGET_ENTITY && e1.entityId() == 42L, "entity hit published");
        ad.publishLocalCrosshair(11L, PlayerInvSync.TARGET_ENTITY, PlayerInvSync.FACE_NONE, 0.5, -59.0, 3.5, 0, 0, 0, 42L);
        check(ad.localCrosshairForTest() == e1, "identical entity hit reuses snapshot identity");
        ad.publishLocalCrosshair(11L, PlayerInvSync.TARGET_ENTITY, PlayerInvSync.FACE_NONE, 0.5, -59.0, 3.5, 0, 0, 0, 43L);
        CrosshairSnapshot e2 = ad.localCrosshairForTest();
        check(e2 != e1 && e2.entityId() == 43L, "different target entity replaces snapshot");

        // EntityHitResult with null entity still works and reuses identity.
        EntityHitResult eh1 = new EntityHitResult(null, new Vec3(0.5, -59.0, 3.5));
        EntityHitResult eh2 = new EntityHitResult(null, new Vec3(0.5, -59.0, 3.5));
        ad.updateLocalCrosshair(11L, eh1);
        CrosshairSnapshot e3 = ad.localCrosshairForTest();
        check(e3 != e2 && e3.entityId() == 0L, "null-entity EntityHitResult published");
        ad.updateLocalCrosshair(11L, eh2);
        check(ad.localCrosshairForTest() == e3, "identical EntityHitResult reuses snapshot identity");

        // Null HitResult (disconnect / clear) resets to NONE, and re-hitting allocates a fresh snapshot.
        ad.updateLocalCrosshair(11L, null);
        check(ad.localCrosshairForTest() == CrosshairSnapshot.NONE, "null hit resets to NONE");
        ad.updateLocalCrosshair(10L, b1);
        CrosshairSnapshot s4 = ad.localCrosshairForTest();
        check(s4 != CrosshairSnapshot.NONE && s4.equals(s1), "re-hit after NONE publishes equal snapshot");

        // Full registry rebuild resets to NONE.
        ad.resetForFullRegistryRebuild();
        check(ad.localCrosshairForTest() == CrosshairSnapshot.NONE, "resetForFullRegistryRebuild clears to NONE");

        System.out.println("[Mc264CrosshairSnapshotTest] PASS (" + checks + " checks)");
    }
}