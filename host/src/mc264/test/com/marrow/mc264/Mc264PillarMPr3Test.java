package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.EntityBase;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.ItemExtras;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.Xxh64;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

/**
 * Unit tests for Pillar M PR 3: {@code MENB} projectile kinds/flags, {@code MEXT} {@code MPRJ}/{@code MIT2}/{@code MIAM}
 * constants, {@code MPJ1} {@code .ProjectileEvent} offset alignment, {@code CombatEntityCodec} 502..505,
 * {@code CRF1} brewing sub-kinds, velocity bounce reflection, extra supported enchantments,
 * {@code ED_FLAG_IS_PASSENGER}, and 26.4.1 canonical vanilla effects 40/41.
 */
public final class Mc264PillarMPr3Test {
    private static int checks;
    private Mc264PillarMPr3Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("[Mc264PillarMPr3Test] FAIL: " + msg);
    }

    private static boolean near(double a, double b) { return Math.abs(a - b) < 1e-5d; }

    public static void main(String[] args) {
        check(EntityBase.KIND_ARROW == 2 && EntityBase.KIND_THROWN_WEAPON == 3 && EntityBase.KIND_FUSED_THROWN == 4, "MENB kinds");
        check(EntityBase.KIND_MAX >= 4 && EntityBase.FLAGS_MASK == 0x7F && (0x3F & ~EntityBase.FLAGS_MASK) == 0, "MENB max/mask");
        check(McntExtDir.MPRJ_MAGIC == 0x4A52_504D && McntExtDir.STRIDE_PROJ_EXTRA == 40, "MPRJ");
        check(McntExtDir.MIT2_MAGIC == 0x3254_494D && McntExtDir.STRIDE_ITEM_EXT2 == 64, "MIT2");
        check(McntExtDir.MIAM_MAGIC == 0x4D41_494D && McntExtDir.STRIDE_ITEM_ATTR_MOD == 48, "MIAM");
        check(ItemExtras.FLAG_CAN_SWEEP == (1 << 15) && ItemExtras.FLAG_EXPLICIT_START_USE == (1 << 16), "MITX 15/16");
        check(ServerEventCodec.ED_FLAG_IS_PASSENGER == (1 << 13), "ED_FLAG_IS_PASSENGER");
        check(PlayerOpsCodec.SUB_ENTITY_SET_INVULN_TIME == 28
            && PlayerOpsCodec.SUB_PLAYER_RESET_ATTACK_STRENGTH == 29, "SUB 28..29");
        check(CombatEntityCodec.SYNC_OP_SPAWN_PROJECTILE_EX == 503
            && CombatEntityCodec.SYNC_OP_PROJECTILE_SET_STATE == 504
            && CombatEntityCodec.SYNC_OP_PLAYER_ATTACK_STRENGTH == 505
            && CombatEntityCodec.SYNC_OP_PLAYER_START_USING_ITEM == 506, "SYNC_OP 503..506");
        check(HostCoreRuntime.EXT_HOOK_ID_PROJECTILE_EVENT == 12, "EXT_HOOK_ID_PROJECTILE_EVENT");
        check(HostCoreRuntime.PROJECTILE_EVENT_MAGIC == 0x314A_504D, "MPJ1 magic");
        check(HostAbi.HF_COMBAT_LOOT_OUT_AMT - HostAbi.HF_COMBAT_LOOT_MAILBOX == 28L, "MPJ1 out_damage aligns with OUT_AMT");
        check(HostCallCodec.CRAFT_KIND_CRAFTING == 0 && HostCallCodec.CRAFT_KIND_BREWING == 1
            && HostCallCodec.CRAFT_KIND_BREW_TAKE == 2, "CRAFT_KIND");
        check("minecraft:breath_of_the_nautilus".equals(HostCoreRuntime.canonicalVanillaEffectId(40)), "effect 40");
        check("minecraft:freezing".equals(HostCoreRuntime.canonicalVanillaEffectId(41)), "effect 41");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_ABSTRACT_SKELETON, true), "server hooks AbstractSkeleton");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_RANGED_BOW_ATTACK_GOAL, true), "server hooks RangedBowAttackGoal");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_BREWING_POTION_SLOT, true), "server hooks PotionSlot");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_BREWING_STAND_BLOCK_ENTITY, true),
            "server hooks BrewingStandBlockEntity");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_BREWING_STAND_BLOCK_ENTITY, false, false, false),
            "base client hooks BrewingStandBlockEntity");

        // Bounce reflection across X/Y/Z axes (Direction.<clinit> requires commons-lang3 from runtime CP).
        boolean hasRuntimeCp = false;
        try {
            Class.forName("org.apache.commons.lang3.StringEscapeUtils");
            hasRuntimeCp = true;
        } catch (ClassNotFoundException ignored) {}
        if (hasRuntimeCp) {
            Vec3 rY = Mc264Projectiles.reflectVelocity(new Vec3(1.0d, -2.0d, 0.5d), Direction.UP, 0.5f);
            check(near(rY.x, 0.8d) && near(rY.y, 1.0d) && near(rY.z, 0.4d), "reflect Y");
            Vec3 rX = Mc264Projectiles.reflectVelocity(new Vec3(2.0d, 1.0d, -1.0d), Direction.WEST, 0.25f);
            check(near(rX.x, -0.5d) && near(rX.y, 0.8d) && near(rX.z, -0.8d), "reflect X");
        }

        boolean hasBootstrapCp = false;
        try {
            Class.forName("io.netty.handler.codec.DecoderException", false, Mc264PillarMPr3Test.class.getClassLoader());
            Class.forName("org.slf4j.LoggerFactory", false, Mc264PillarMPr3Test.class.getClassLoader());
            hasBootstrapCp = true;
        } catch (ClassNotFoundException ignored) {}
        if (hasBootstrapCp) {
            BrewRuntimeChecks.run();
        }

        // Extra supported enchantments (Loyalty) + reset.
        long jav = Xxh64.hash("spartanweaponry:iron_javelin");
        long loy = Xxh64.hash("minecraft:loyalty");
        long rip = Xxh64.hash("minecraft:riptide");
        Mc264BlockEntityNbt.resetExtraSupportedEnchants();
        try {
            Mc264BlockEntityNbt.registerExtraSupportedEnchants(jav, "minecraft:loyalty", false);
            check(Mc264BlockEntityNbt.isExtraEnchantAllowedForTest(jav, loy, false), "loyalty supported");
            check(!Mc264BlockEntityNbt.isExtraEnchantAllowedForTest(jav, loy, true), "loyalty not primary unless flagged");
            check(!Mc264BlockEntityNbt.isExtraEnchantAllowedForTest(jav, rip, false), "riptide not granted");
            Mc264BlockEntityNbt.registerExtraSupportedEnchants(jav, "minecraft:loyalty", true);
            check(Mc264BlockEntityNbt.isExtraEnchantAllowedForTest(jav, loy, true), "loyalty primary when flagged");
        } finally {
            Mc264BlockEntityNbt.resetExtraSupportedEnchants();
        }
        check(!Mc264BlockEntityNbt.isExtraEnchantAllowedForTest(jav, loy, false), "extra enchants cleared on reset");

        // Full 100% armor pierce returns unreduced damage without calling CombatRules.
        check(near(Mc264Projectiles.splitArmorPierce(null, 10.0f, null, 20.0f, 8.0f, 1.0f), 10.0f), "100% armor pierce");

        testThrownItemBytecodeContracts();
        testOwnerMovementContracts();

        System.out.println("[Mc264PillarMPr3Test] PASS (" + checks + " checks, bootstrapCp=" + hasBootstrapCp + ")");
    }

    private static java.lang.classfile.ClassModel readClass(String resource) {
        try (java.io.InputStream in = Mc264PillarMPr3Test.class.getClassLoader().getResourceAsStream(resource)) {
            check(in != null, "class resource present: " + resource);
            return java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
        } catch (java.io.IOException ioe) {
            throw new AssertionError("failed to read " + resource, ioe);
        }
    }

    private static java.lang.classfile.MethodModel findMethod(java.lang.classfile.ClassModel cm, String name) {
        for (java.lang.classfile.MethodModel mm : cm.methods()) {
            if (mm.methodName().equalsString(name)) return mm;
        }
        throw new AssertionError("missing method " + name + " in " + cm.thisClass().asInternalName());
    }

    private static void testThrownItemBytecodeContracts() {
        java.lang.classfile.ClassModel thrown = readClass("com/marrow/mc264/MarrowThrownItemEntity.class");
        java.lang.classfile.MethodModel th = findMethod(thrown, "typeHash");
        check(th.methodTypeSymbol().descriptorString().equals("()J"), "MarrowThrownItemEntity.typeHash()J");

        // onHitEntity: dispatchThrownItemEvent runs before hurtServer with cancel/removed early return.
        {
            int i = 0;
            int dispatchAt = -1;
            int cancelledAt = -1;
            int earlyRetAt = -1;
            int hurtAt = -1;
            boolean checksRemoved = false;
            for (java.lang.classfile.CodeElement el : findMethod(thrown, "onHitEntity").code().orElseThrow()) {
                if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                    if (inv.name().equalsString("dispatchThrownItemEvent")) dispatchAt = i;
                    else if (inv.name().equalsString("cancelled")) cancelledAt = i;
                    else if (inv.name().equalsString("isRemoved")) checksRemoved = true;
                    else if (inv.name().equalsString("hurtServer")) hurtAt = i;
                } else if (el instanceof java.lang.classfile.instruction.ReturnInstruction
                    && dispatchAt >= 0 && hurtAt < 0) {
                    earlyRetAt = i;
                }
                i++;
            }
            check(dispatchAt >= 0 && cancelledAt > dispatchAt && earlyRetAt > cancelledAt && hurtAt > earlyRetAt,
                "onHitEntity dispatches and returns on cancel before hurtServer");
            check(checksRemoved, "onHitEntity checks isRemoved");
        }

        // onHitBlock: dispatchThrownItemEvent runs before super.onHitBlock with cancel/removed early return.
        {
            int i = 0;
            int dispatchAt = -1;
            int cancelledAt = -1;
            int earlyRetAt = -1;
            int superAt = -1;
            boolean checksRemoved = false;
            for (java.lang.classfile.CodeElement el : findMethod(thrown, "onHitBlock").code().orElseThrow()) {
                if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                    if (inv.name().equalsString("dispatchThrownItemEvent")) dispatchAt = i;
                    else if (inv.name().equalsString("cancelled")) cancelledAt = i;
                    else if (inv.name().equalsString("isRemoved")) checksRemoved = true;
                    else if (inv.name().equalsString("onHitBlock")) superAt = i;
                } else if (el instanceof java.lang.classfile.instruction.ReturnInstruction
                    && dispatchAt >= 0 && superAt < 0) {
                    earlyRetAt = i;
                }
                i++;
            }
            check(dispatchAt >= 0 && cancelledAt > dispatchAt && earlyRetAt > cancelledAt && superAt > earlyRetAt,
                "onHitBlock dispatches and returns on cancel before super.onHitBlock");
            check(checksRemoved, "onHitBlock checks isRemoved");
        }

        // onHit: super.onHit runs before sendParticles/playSound/discard with early return guard.
        {
            int i = 0;
            int superAt = -1;
            int earlyRetAt = -1;
            int particlesAt = -1;
            int soundAt = -1;
            int discardAt = -1;
            boolean checksRemoved = false;
            for (java.lang.classfile.CodeElement el : findMethod(thrown, "onHit").code().orElseThrow()) {
                if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                    if (inv.name().equalsString("onHit")) superAt = i;
                    else if (inv.name().equalsString("isRemoved")) checksRemoved = true;
                    else if (inv.name().equalsString("sendParticles")) particlesAt = i;
                    else if (inv.name().equalsString("playSound")) soundAt = i;
                    else if (inv.name().equalsString("discard")) discardAt = i;
                } else if (el instanceof java.lang.classfile.instruction.ReturnInstruction
                    && superAt >= 0 && particlesAt < 0) {
                    earlyRetAt = i;
                }
                i++;
            }
            check(superAt >= 0 && earlyRetAt > superAt && particlesAt > earlyRetAt
                && soundAt > particlesAt && discardAt > soundAt,
                "onHit guards particles/sound/discard behind cancel/removed return after super.onHit");
            check(checksRemoved, "onHit checks isRemoved");
        }

        // Mc264ThrownItem.register hashes the entity Identifier for typeHash.
        java.lang.classfile.ClassModel reg = readClass("com/marrow/mc264/Mc264ThrownItem.class");
        boolean hashesType = false;
        for (java.lang.classfile.CodeElement el : findMethod(reg, "register").code().orElseThrow()) {
            if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                && inv.owner().asInternalName().equals("com/marrow/hostcore/Xxh64")
                && inv.name().equalsString("hash")) {
                hashesType = true;
            }
        }
        check(hashesType, "Mc264ThrownItem.register computes Xxh64 typeHash");

        // No active adapter -> zero-tax passthrough.
        HostCoreRuntime.ProjectileEventResult noAd = Mc264Projectiles.dispatchThrownItemEvent(
            null, null, CombatEntityCodec.PROJ_EV_HIT_ENTITY, 255, null, null, 0, 0, 0, 0, 3.5f);
        check(!noAd.cancelled() && noAd.outDamage() == 3.5f, "dispatchThrownItemEvent without adapter is no-op");
    }

    private static void testOwnerMovementContracts() {
        check(CombatEntityCodec.PROJ_SPAWN_ADD_OWNER_MOVEMENT == (1 << 6), "PROJ_SPAWN_ADD_OWNER_MOVEMENT bit 6");
        check(CombatEntityCodec.PROJ_SPAWN_FLAGS_MASK == 0x7F, "PROJ_SPAWN_FLAGS_MASK == 0x7F");
        check((0x3F & ~CombatEntityCodec.PROJ_SPAWN_FLAGS_MASK) == 0, "v0.3.15 flags remain valid");
        check((0x80 & ~CombatEntityCodec.PROJ_SPAWN_FLAGS_MASK) != 0, "unknown bit 7 rejected by mask");

        java.lang.classfile.ClassModel proj = readClass("com/marrow/mc264/Mc264Projectiles.class");
        int i = 0;
        int shootAt = -1;
        int addAt = -1;
        for (java.lang.classfile.CodeElement el : findMethod(proj, "applyVelocity").code().orElseThrow()) {
            if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                if (inv.name().equalsString("shoot")) shootAt = i;
                else if (inv.name().equalsString("addOwnerKnownMovement")) addAt = i;
            }
            i++;
        }
        check(shootAt >= 0 && addAt > shootAt, "applyVelocity calls addOwnerKnownMovement after shoot");

        boolean callsKnown = false;
        boolean callsOnGround = false;
        boolean callsAddDelta = false;
        for (java.lang.classfile.CodeElement el : findMethod(proj, "addOwnerKnownMovement").code().orElseThrow()) {
            if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                if (inv.name().equalsString("getKnownMovement")) callsKnown = true;
                else if (inv.name().equalsString("onGround")) callsOnGround = true;
                else if (inv.name().equalsString("addDeltaMovement")) callsAddDelta = true;
            }
        }
        check(callsKnown && callsOnGround && callsAddDelta,
            "addOwnerKnownMovement uses getKnownMovement, onGround, and addDeltaMovement");

        // #1629: syncSpawnProjectileEx looks up THROWN_ITEM entries via Mc264ThrownItem.find.
        boolean callsThrownFind = false;
        for (java.lang.classfile.CodeElement el : findMethod(proj, "syncSpawnProjectileEx").code().orElseThrow()) {
            if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv
                && inv.owner().asInternalName().equals("com/marrow/mc264/Mc264ThrownItem")
                && inv.name().equalsString("find")) {
                callsThrownFind = true;
            }
        }
        check(callsThrownFind, "i1629: syncSpawnProjectileEx calls Mc264ThrownItem.find");
        Mc264ThrownItem.reset();
        check(Mc264ThrownItem.find(123L, 0) == null && Mc264ThrownItem.find(0L, 1) == null,
            "i1629: Mc264ThrownItem.find empty -> null");

        // #1643: projectile_watch bounds, validation (no wipe on reject), slot clear, and global cap.
        check(CombatEntityCodec.SYNC_OP_PROJECTILE_WATCH == 550, "i1643: 550");
        check(CombatEntityCodec.isCombatEntitySyncOp(550), "i1643: in range");
        check(CombatEntityCodec.PROJECTILE_WATCH_MAX_PER_SLOT == 64 && CombatEntityCodec.PROJECTILE_WATCH_MAX_GLOBAL == 512, "i1643: caps");
        Mc264Projectiles.resetWatches();
        try {
            check(!Mc264Projectiles.hasWatchedProjectiles() && !Mc264Projectiles.onProjectileHit(null, null), "i1643: empty fast path");
            check(Mc264Projectiles.setProjectileWatch(0, new long[] { 10L, 20L }), "i1643: set slot 0");
            check(Mc264Projectiles.hasWatchedProjectiles() && Mc264Projectiles.totalWatchEntries() == 2, "i1643: count 2");
            // Reject 0, duplicate, and > 64 without wiping prior valid set.
            check(!Mc264Projectiles.setProjectileWatch(0, new long[] { 10L, 0L }), "i1643: reject 0");
            check(!Mc264Projectiles.setProjectileWatch(0, new long[] { 10L, 10L }), "i1643: reject dup");
            long[] over65 = new long[65];
            for (int k = 0; k < 65; k++) over65[k] = 1000L + k;
            check(!Mc264Projectiles.setProjectileWatch(0, over65), "i1643: reject 65");
            check(Mc264Projectiles.totalWatchEntries() == 2, "i1643: prior set preserved");
            // Empty clears slot 0.
            check(Mc264Projectiles.setProjectileWatch(0, new long[0]), "i1643: empty clears");
            check(!Mc264Projectiles.hasWatchedProjectiles() && Mc264Projectiles.totalWatchEntries() == 0, "i1643: cleared");
            // Global cap 512 = 8 * 64.
            for (int s = 0; s < 8; s++) {
                long[] full = new long[64];
                for (int k = 0; k < 64; k++) full[k] = (s + 1) * 1000L + k;
                check(Mc264Projectiles.setProjectileWatch(s, full), "i1643: fill slot " + s);
            }
            check(Mc264Projectiles.totalWatchEntries() == 512, "i1643: 512 global");
            check(!Mc264Projectiles.setProjectileWatch(8, new long[] { 99999L }), "i1643: reject 513th");
            // Replacing slot 0 with 64 stays at 512.
            long[] rep0 = new long[64];
            for (int k = 0; k < 64; k++) rep0[k] = 50_000L + k;
            check(Mc264Projectiles.setProjectileWatch(0, rep0), "i1643: replace at cap");
            Mc264Projectiles.clearWatchSlot(0);
            check(Mc264Projectiles.totalWatchEntries() == 448, "i1643: clearWatchSlot");
            // Wire guards.
            byte[] wOut = new byte[1];
            check(Mc264EntityCombat.handleSyncCall(null, null, 550, new byte[7], 7, wOut, 1) == -2, "i1643: short in");
            byte[] wBad = new byte[8];
            PlayerOpsCodec.putLe32(wBad, 4, 1);
            check(Mc264EntityCombat.handleSyncCall(null, null, 550, wBad, 8, wOut, 1) == -2, "i1643: len mismatch");
            check(Mc264EntityCombat.handleSyncCall(null, null, 550, new byte[8], 8, wOut, 1) == 1 && wOut[0] == 0, "i1643: null srv false");
        } finally {
            Mc264Projectiles.resetWatches();
        }

        // Pure delta math checks (Vec3).
        check(Mc264Projectiles.ownerMovementDelta(null, false) == Vec3.ZERO, "ownerMovementDelta null -> ZERO");
        Vec3 gnd = Mc264Projectiles.ownerMovementDelta(new Vec3(0.5, -0.4, 1.25), true);
        check(near(gnd.x, 0.5) && gnd.y == 0.0 && near(gnd.z, 1.25), "ownerMovementDelta grounded zeroes y");
        Vec3 air = Mc264Projectiles.ownerMovementDelta(new Vec3(0.5, -0.4, 1.25), false);
        check(near(air.x, 0.5) && near(air.y, -0.4) && near(air.z, 1.25), "ownerMovementDelta airborne keeps y");
        Vec3 bad = Mc264Projectiles.ownerMovementDelta(
            new Vec3(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY), false);
        check(bad == Vec3.ZERO, "ownerMovementDelta all non-finite -> ZERO");
        Vec3 mix = Mc264Projectiles.ownerMovementDelta(new Vec3(0.75, Double.NaN, Double.POSITIVE_INFINITY), false);
        check(near(mix.x, 0.75) && mix.y == 0.0 && mix.z == 0.0, "ownerMovementDelta ignores non-finite components");
    }
    /** Isolated runtime checks for {@link MarrowThrownItemEntity} (#1295) and {@code spawn_projectile_ex} (#1296). */
    private static final class ProjectileRuntimeChecks {
        private ProjectileRuntimeChecks() {}

        private record CapturedProjEvent(
            int kind, int face, int flags, int dim,
            long projectileId, float damage, long ownerId, long targetId,
            long typeHash, long itemHash, int defId,
            double x, double y, double z,
            int bx, int by, int bz, int blockStateId
        ) {}

        private static final class StubProjBackend implements com.marrow.hostcore.NativeBackend {
            private final com.marrow.hostcore.NativeBackend delegate;
            java.util.function.LongToIntFunction onDispatch = hookBit -> 0;

            StubProjBackend(com.marrow.hostcore.NativeBackend delegate) {
                this.delegate = delegate;
            }

            @Override public String backendName() { return delegate.backendName(); }
            @Override public long hostCapBit() { return delegate.hostCapBit(); }
            @Override public boolean bind(String absDllPath) { return true; }
            @Override public boolean isBound() { return true; }
            @Override public com.marrow.hostcore.OffHeapRegion allocAligned(long bytes, long align) {
                return delegate.allocAligned(bytes, align);
            }
            @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
            @Override public int init(long frameAddr, long glLoaderAddr) { return 0; }
            @Override public void shutdown() {}
            @Override public int dispatch(long frameAddr, long hookBit) {
                return onDispatch.applyAsInt(hookBit);
            }
            @Override public int pollControl(long frameAddr) { return 0; }
            @Override public void onResize(long frameAddr, int width, int height) {}
            @Override public long mmapClot(long slot, String clotPath) { return 0L; }
            @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
            @Override public int setConfig(long flags, String key, String val) { return 0; }
            @Override public long query(long kind, long arg, long outAddr, long outCap) {
                if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH && outAddr != 0L && outCap >= 8L) {
                    delegate.storeLongRelease(outAddr, HostAbi.ABI_SCHEMA_HASH);
                    return 8L;
                }
                return -1L;
            }
            @Override public int threadEnter() { return 0; }
            @Override public void threadLeave() {}
            @Override public int lastTrap() { return 0; }
            @Override public void releaseFence() { delegate.releaseFence(); }
            @Override public void acquireFence() { delegate.acquireFence(); }
            @Override public long loadLongAcquire(long addr) { return delegate.loadLongAcquire(addr); }
            @Override public void storeLongRelease(long addr, long value) { delegate.storeLongRelease(addr, value); }
        }

        private static final class StubProjLevel extends net.minecraft.server.level.ServerLevel {
            net.minecraft.server.MinecraftServer serverRef;
            net.minecraft.core.RegistryAccess regAccess;
            net.minecraft.util.RandomSource rng;
            net.minecraft.world.level.block.state.BlockState blockState;
            java.util.List<String> order;
            java.util.Map<Integer, net.minecraft.world.entity.Entity> entitiesById;
            java.util.List<net.minecraft.world.entity.Entity> spawned;
            int nextId;
            int particleCalls;
            int lastParticleCount;
            int soundCalls;
            int blockHitSoundCalls;
            net.minecraft.sounds.SoundEvent lastSound;

            StubProjLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            void resetCounts() {
                particleCalls = 0;
                lastParticleCount = 0;
                soundCalls = 0;
                blockHitSoundCalls = 0;
                lastSound = null;
            }

            @Override public int getNextEntityId() { return nextId++; }
            @Override public net.minecraft.world.entity.Entity getEntity(int id) {
                return entitiesById != null ? entitiesById.get(Integer.valueOf(id)) : null;
            }
            boolean rejectAdd;
            @Override public boolean addFreshEntity(net.minecraft.world.entity.Entity entity) { if (rejectAdd) return false;
                if (spawned != null) spawned.add(entity);
                return true;
            }
            @Override public net.minecraft.server.MinecraftServer getServer() { return serverRef; }
            @Override public net.minecraft.core.RegistryAccess registryAccess() { return regAccess; }
            @Override public net.minecraft.util.RandomSource getRandom() { return rng; }
            @Override public net.minecraft.world.level.block.state.BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                return blockState;
            }
            @Override public void gameEvent(
                net.minecraft.core.Holder<net.minecraft.world.level.gameevent.GameEvent> ev,
                Vec3 pos,
                net.minecraft.world.level.gameevent.GameEvent.Context ctx
            ) {}
            @Override public <T extends net.minecraft.core.particles.ParticleOptions> int sendParticles(
                T particle, double x, double y, double z, int count,
                double dx, double dy, double dz, double speed
            ) {
                particleCalls++;
                lastParticleCount = count;
                if (order != null) order.add("particles");
                return 1;
            }
            @Override public void playSound(
                net.minecraft.world.entity.Entity except, double x, double y, double z,
                net.minecraft.sounds.SoundEvent sound, net.minecraft.sounds.SoundSource source,
                float volume, float pitch
            ) {
                if (source == net.minecraft.sounds.SoundSource.BLOCKS) {
                    blockHitSoundCalls++;
                    if (order != null && !order.contains("block_hit")) order.add("block_hit");
                } else {
                    soundCalls++;
                    lastSound = sound;
                    if (order != null) order.add("sound");
                }
            }
            @Override public void playSound(
                net.minecraft.world.entity.Entity except, net.minecraft.core.BlockPos pos,
                net.minecraft.sounds.SoundEvent sound, net.minecraft.sounds.SoundSource source,
                float volume, float pitch
            ) {
                if (source == net.minecraft.sounds.SoundSource.BLOCKS) {
                    blockHitSoundCalls++;
                    if (order != null && !order.contains("block_hit")) order.add("block_hit");
                } else {
                    soundCalls++;
                    lastSound = sound;
                    if (order != null) order.add("sound");
                }
            }
            @Override public void playSeededSound(
                net.minecraft.world.entity.Entity except, double x, double y, double z,
                net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> sound,
                net.minecraft.sounds.SoundSource source, float volume, float pitch, long seed
            ) {
                if (source == net.minecraft.sounds.SoundSource.BLOCKS) {
                    blockHitSoundCalls++;
                    if (order != null && !order.contains("block_hit")) order.add("block_hit");
                } else {
                    soundCalls++;
                    lastSound = sound.value();
                    if (order != null) order.add("sound");
                }
            }
        }

        private static final class StubClientLevel extends net.minecraft.client.multiplayer.ClientLevel {
            net.minecraft.world.level.block.state.BlockState blockState;
            int nextId;
            int getBlockStateCalls;

            StubClientLevel() {
                super(null, null, null, null, 0, 0, null, 0);
            }

            @Override public int getNextEntityId() { return nextId++; }
            @Override public net.minecraft.world.level.block.state.BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                getBlockStateCalls++;
                return blockState;
            }
            @Override public void gameEvent(
                net.minecraft.core.Holder<net.minecraft.world.level.gameevent.GameEvent> ev,
                Vec3 pos,
                net.minecraft.world.level.gameevent.GameEvent.Context ctx
            ) {}
        }

        private static final class StubTargetEntity extends net.minecraft.world.entity.Entity {
            java.util.List<String> order;
            int hurtCalls;
            float lastDamage = -1.0f;
            boolean overrideKnown;
            Vec3 knownMovement;

            @Override public Vec3 getKnownMovement() {
                return overrideKnown ? knownMovement : super.getKnownMovement();
            }

            StubTargetEntity(net.minecraft.world.level.Level level) {
                super(net.minecraft.world.entity.EntityTypes.MARKER, level);
            }

            @Override protected void defineSynchedData(net.minecraft.network.syncher.SynchedEntityData.Builder b) {}
            @Override protected void readAdditionalSaveData(net.minecraft.world.level.storage.ValueInput in) {}
            @Override protected void addAdditionalSaveData(net.minecraft.world.level.storage.ValueOutput out) {}
            @Override public boolean hurtServer(
                net.minecraft.server.level.ServerLevel sl,
                net.minecraft.world.damagesource.DamageSource src,
                float amount
            ) {
                hurtCalls++;
                lastDamage = amount;
                if (order != null) order.add("hurt");
                return true;
            }
        }

        private static void setField(Object target, Class<?> owner, String name, Object val) throws Exception {
            java.lang.reflect.Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, val);
        }

        @SuppressWarnings("unchecked")
        private static net.minecraft.world.entity.EntityType<MarrowThrownItemEntity> snowballType() {
            return (net.minecraft.world.entity.EntityType<MarrowThrownItemEntity>)
                (net.minecraft.world.entity.EntityType<?>) net.minecraft.world.entity.EntityTypes.SNOWBALL;
        }

        @SuppressWarnings("unchecked")
        private static net.minecraft.world.entity.EntityType<MarrowFusedThrownEntity> fusedType() {
            return (net.minecraft.world.entity.EntityType<MarrowFusedThrownEntity>)
                (net.minecraft.world.entity.EntityType<?>) net.minecraft.world.entity.EntityTypes.SNOWBALL;
        }

        @SuppressWarnings("unchecked")
        private static net.minecraft.world.entity.EntityType<MarrowArrowEntity> arrowType() {
            return (net.minecraft.world.entity.EntityType<MarrowArrowEntity>)
                (net.minecraft.world.entity.EntityType<?>) net.minecraft.world.entity.EntityTypes.ARROW;
        }

        private static byte[] encodeSpawnSpec(
            long typeHash, long ownerBits, double vx, double vy, double vz, int flags
        ) {
            byte[] in = new byte[CombatEntityCodec.PROJ_SPAWN_SPEC_BYTES];
            PlayerOpsCodec.putLe32(in, 0, 0);
            PlayerOpsCodec.putLe32(in, 4, 0);
            PlayerOpsCodec.putLe64(in, 8, typeHash);
            PlayerOpsCodec.putLe64(in, 16, ownerBits);
            PlayerOpsCodec.putLe64(in, 24, Double.doubleToRawLongBits(0.0));
            PlayerOpsCodec.putLe64(in, 32, Double.doubleToRawLongBits(65.0));
            PlayerOpsCodec.putLe64(in, 40, Double.doubleToRawLongBits(0.0));
            PlayerOpsCodec.putLe64(in, 48, Double.doubleToRawLongBits(vx));
            PlayerOpsCodec.putLe64(in, 56, Double.doubleToRawLongBits(vy));
            PlayerOpsCodec.putLe64(in, 64, Double.doubleToRawLongBits(vz));
            in[117] = 1; // PROJ_PICKUP_ALLOWED
            in[119] = (byte) flags;
            return in;
        }

        @SuppressWarnings("unchecked")
        private static void testSpawnProjectileExOwnerMovement(
            Object unsafe, java.lang.reflect.Method alloc,
            net.minecraft.server.dedicated.DedicatedServer stubSrv,
            Mc264Adapter stubAd, StubProjLevel level
        ) throws Exception {
            setField(stubSrv, net.minecraft.server.MinecraftServer.class, "levels",
                java.util.Map.of(net.minecraft.world.level.Level.OVERWORLD, level));
            setField(stubAd, Mc264Adapter.class, "server", stubSrv);
            level.entitiesById = new java.util.HashMap<>();
            level.spawned = new java.util.ArrayList<>();

            long fusedHash = Xxh64.hash("dynamite:fused_test");
            long arrowHash = Xxh64.hash("dynamite:arrow_test");
            EntityBase fusedBase = new EntityBase(
                EntityBase.KIND_FUSED_THROWN, 0, 0, 2.0f, 0.03f, 1.0f, Xxh64.hash("minecraft:tnt"), 0L);
            EntityBase arrowBase = new EntityBase(
                EntityBase.KIND_ARROW, 0, 0, 2.0f, 0.05f, 1.0f, Xxh64.hash("minecraft:arrow"), 0L);

            java.lang.reflect.Field fusedMapF = Mc264Projectiles.class.getDeclaredField("FUSED_BY_HASH");
            fusedMapF.setAccessible(true);
            var fusedMap = (java.util.Map<Long, Mc264Projectiles.FusedEntry>) fusedMapF.get(null);
            java.lang.reflect.Field arrowMapF = Mc264Projectiles.class.getDeclaredField("ARROWS_BY_HASH");
            arrowMapF.setAccessible(true);
            var arrowMap = (java.util.Map<Long, Mc264Projectiles.ArrowEntry>) arrowMapF.get(null);

            Mc264Projectiles.reset();
            try {
                fusedMap.put(Long.valueOf(fusedHash), new Mc264Projectiles.FusedEntry(
                    11, fusedHash, fusedType(), fusedBase, McntExtDir.ProjectileExtraDef.DEFAULT));
                arrowMap.put(Long.valueOf(arrowHash), new Mc264Projectiles.ArrowEntry(
                    12, arrowHash, arrowType(), arrowBase, McntExtDir.ProjectileExtraDef.DEFAULT));

                // Owner has deltaMovement == ZERO so any added velocity must come from getKnownMovement().
                StubTargetEntity owner = new StubTargetEntity(level);
                owner.setDeltaMovement(Vec3.ZERO);
                owner.knownMovement = new Vec3(0.6, -0.4, 1.2);
                owner.overrideKnown = true;
                setField(owner, net.minecraft.world.entity.Entity.class, "onGround", Boolean.FALSE);
                level.entitiesById.put(Integer.valueOf(owner.getId()), owner);
                long ownerBits = Mc264Adapter.liveEntityId(owner.getId());

                byte[] out = new byte[8];

                // 1. Flag unset: owner movement is NOT added.
                int rc = Mc264Projectiles.syncSpawnProjectileEx(stubSrv, stubAd,
                    encodeSpawnSpec(fusedHash, ownerBits, 0.0, 0.0, 1.5, CombatEntityCodec.PROJ_SPAWN_USE_DEF_DAMAGE),
                    128, out, 8);
                check(rc == 8 && PlayerOpsCodec.le64(out, 0) != 0L && level.spawned.size() == 1,
                    "i1296: flag unset spawns");
                Vec3 v = level.spawned.get(0).getDeltaMovement();
                check(near(v.x, 0.0) && near(v.y, 0.0) && near(v.z, 1.5), "i1296: flag unset ignores owner vel " + v);

                // 2. Grounded owner: x and z added, y = 0.
                setField(owner, net.minecraft.world.entity.Entity.class, "onGround", Boolean.TRUE);
                rc = Mc264Projectiles.syncSpawnProjectileEx(stubSrv, stubAd,
                    encodeSpawnSpec(fusedHash, ownerBits, 0.0, 0.0, 1.5,
                        CombatEntityCodec.PROJ_SPAWN_USE_DEF_DAMAGE | CombatEntityCodec.PROJ_SPAWN_ADD_OWNER_MOVEMENT),
                    128, out, 8);
                check(rc == 8 && PlayerOpsCodec.le64(out, 0) != 0L && level.spawned.size() == 2,
                    "i1296: grounded spawns");
                v = level.spawned.get(1).getDeltaMovement();
                check(near(v.x, 0.6) && near(v.y, 0.0) && near(v.z, 2.7), "i1296: grounded adds x/z only " + v);

                // 3. Airborne/gliding owner: x, y, and z added, matching vanilla shootFromRotation.
                setField(owner, net.minecraft.world.entity.Entity.class, "onGround", Boolean.FALSE);
                rc = Mc264Projectiles.syncSpawnProjectileEx(stubSrv, stubAd,
                    encodeSpawnSpec(fusedHash, ownerBits, 0.0, 0.0, 1.5,
                        CombatEntityCodec.PROJ_SPAWN_ADD_OWNER_MOVEMENT),
                    128, out, 8);
                check(rc == 8 && PlayerOpsCodec.le64(out, 0) != 0L && level.spawned.size() == 3,
                    "i1296: airborne fused spawns");
                v = level.spawned.get(2).getDeltaMovement();
                check(near(v.x, 0.6) && near(v.y, -0.4) && near(v.z, 2.7), "i1296: airborne adds x/y/z " + v);

                MarrowThrownItemEntity vanillaRef = new MarrowThrownItemEntity(
                    snowballType(), 0.0, 65.0, 0.0, level,
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SNOWBALL),
                    0, 0L, EntityBase.NONE);
                vanillaRef.shootFromRotation(owner, 0.0f, 0.0f, 0.0f, 1.5f, 0.0f);
                Vec3 rv = vanillaRef.getDeltaMovement();
                check(near(v.x, rv.x) && near(v.y, rv.y) && near(v.z, rv.z),
                    "i1296: matches 26.4.1 shootFromRotation " + v + " vs " + rv);

                // 4. ArrowEntry airborne and grounded.
                rc = Mc264Projectiles.syncSpawnProjectileEx(stubSrv, stubAd,
                    encodeSpawnSpec(arrowHash, ownerBits, 0.0, 0.0, 1.5,
                        CombatEntityCodec.PROJ_SPAWN_ADD_OWNER_MOVEMENT),
                    128, out, 8);
                check(rc == 8 && PlayerOpsCodec.le64(out, 0) != 0L && level.spawned.size() == 4,
                    "i1296: airborne arrow spawns");
                v = level.spawned.get(3).getDeltaMovement();
                check(near(v.x, 0.6) && near(v.y, -0.4) && near(v.z, 2.7), "i1296: airborne arrow vel " + v);

                setField(owner, net.minecraft.world.entity.Entity.class, "onGround", Boolean.TRUE);
                rc = Mc264Projectiles.syncSpawnProjectileEx(stubSrv, stubAd,
                    encodeSpawnSpec(arrowHash, ownerBits, 0.0, 0.0, 1.5,
                        CombatEntityCodec.PROJ_SPAWN_FLAGS_MASK),
                    128, out, 8);
                check(rc == 8 && PlayerOpsCodec.le64(out, 0) != 0L && level.spawned.size() == 5,
                    "i1296: all valid flags (0x7F) arrow spawns");
                v = level.spawned.get(4).getDeltaMovement();
                check(near(v.x, 0.6) && near(v.y, 0.0) && near(v.z, 2.7), "i1296: grounded arrow vel " + v);

                // 5. Real ServerPlayer owner reads lastKnownClientMovement (not deltaMovement).
                var sp = (net.minecraft.server.level.ServerPlayer)
                    alloc.invoke(unsafe, net.minecraft.server.level.ServerPlayer.class);
                setField(sp, net.minecraft.world.entity.Entity.class, "id", Integer.valueOf(901));
                setField(sp, net.minecraft.world.entity.Entity.class, "uuid",
                    new java.util.UUID(0x1296L, 0x901L));
                setField(sp, net.minecraft.world.entity.Entity.class, "deltaMovement", Vec3.ZERO);
                setField(sp, net.minecraft.world.entity.Entity.class, "onGround", Boolean.FALSE);
                setField(sp, net.minecraft.server.level.ServerPlayer.class, "lastKnownClientMovement",
                    new Vec3(1.1, -0.35, 0.8));
                level.entitiesById.put(Integer.valueOf(901), sp);
                rc = Mc264Projectiles.syncSpawnProjectileEx(stubSrv, stubAd,
                    encodeSpawnSpec(fusedHash, Mc264Adapter.liveEntityId(901), 0.0, 0.0, 1.5,
                        CombatEntityCodec.PROJ_SPAWN_ADD_OWNER_MOVEMENT),
                    128, out, 8);
                check(rc == 8 && PlayerOpsCodec.le64(out, 0) != 0L && level.spawned.size() == 6,
                    "i1296: ServerPlayer owner spawns");
                v = level.spawned.get(5).getDeltaMovement();
                check(near(v.x, 1.1) && near(v.y, -0.35) && near(v.z, 2.3),
                    "i1296: ServerPlayer gliding movement added " + v);

                // 6. Zero shot velocity still inherits owner movement.
                setField(owner, net.minecraft.world.entity.Entity.class, "onGround", Boolean.FALSE);
                rc = Mc264Projectiles.syncSpawnProjectileEx(stubSrv, stubAd,
                    encodeSpawnSpec(fusedHash, ownerBits, 0.0, 0.0, 0.0,
                        CombatEntityCodec.PROJ_SPAWN_ADD_OWNER_MOVEMENT),
                    128, out, 8);
                check(rc == 8 && PlayerOpsCodec.le64(out, 0) != 0L && level.spawned.size() == 7,
                    "i1296: zero-speed drop spawns");
                v = level.spawned.get(6).getDeltaMovement();
                check(near(v.x, 0.6) && near(v.y, -0.4) && near(v.z, 1.2), "i1296: zero-speed inherits owner " + v);

                // 7. owner == null (owner_eid == 0): clean no-op, still spawns normally.
                rc = Mc264Projectiles.syncSpawnProjectileEx(stubSrv, stubAd,
                    encodeSpawnSpec(fusedHash, 0L, 0.0, 0.0, 1.5,
                        CombatEntityCodec.PROJ_SPAWN_ADD_OWNER_MOVEMENT),
                    128, out, 8);
                check(rc == 8 && PlayerOpsCodec.le64(out, 0) != 0L && level.spawned.size() == 8,
                    "i1296: null owner still spawns");
                v = level.spawned.get(7).getDeltaMovement();
                check(near(v.x, 0.0) && near(v.y, 0.0) && near(v.z, 1.5), "i1296: null owner keeps shot vel " + v);

                // 8. owner.getKnownMovement() == null and non-finite components (NaN / +-Inf) are guarded.
                owner.knownMovement = null;
                rc = Mc264Projectiles.syncSpawnProjectileEx(stubSrv, stubAd,
                    encodeSpawnSpec(fusedHash, ownerBits, 0.0, 0.0, 1.5,
                        CombatEntityCodec.PROJ_SPAWN_ADD_OWNER_MOVEMENT),
                    128, out, 8);
                check(rc == 8 && PlayerOpsCodec.le64(out, 0) != 0L && level.spawned.size() == 9,
                    "i1296: null knownMovement still spawns");
                v = level.spawned.get(8).getDeltaMovement();
                check(near(v.x, 0.0) && near(v.y, 0.0) && near(v.z, 1.5), "i1296: null knownMovement no-op");

                owner.knownMovement = new Vec3(0.5, Double.NaN, Double.NEGATIVE_INFINITY);
                rc = Mc264Projectiles.syncSpawnProjectileEx(stubSrv, stubAd,
                    encodeSpawnSpec(fusedHash, ownerBits, 0.0, 0.0, 1.5,
                        CombatEntityCodec.PROJ_SPAWN_ADD_OWNER_MOVEMENT),
                    128, out, 8);
                check(rc == 8 && PlayerOpsCodec.le64(out, 0) != 0L && level.spawned.size() == 10,
                    "i1296: non-finite knownMovement spawns");
                v = level.spawned.get(9).getDeltaMovement();
                check(v.isFinite() && near(v.x, 0.5) && near(v.y, 0.0) && near(v.z, 1.5),
                    "i1296: non-finite components ignored " + v);

                // Overflow guard: cur + delta -> Infinity must keep finite velocity.
                vanillaRef.setDeltaMovement(Double.MAX_VALUE, 0.0, 1.0);
                owner.knownMovement = new Vec3(Double.MAX_VALUE, 0.25, Double.POSITIVE_INFINITY);
                Mc264Projectiles.addOwnerKnownMovement(vanillaRef, owner);
                Vec3 ov = vanillaRef.getDeltaMovement();
                check(ov.isFinite() && ov.x == Double.MAX_VALUE && near(ov.y, 0.25) && near(ov.z, 1.0),
                    "i1296: overflow to Infinity ignored " + ov);

                // 9. Unknown flag bit 0x80 rejected fail-closed (returns 8, out == 0, nothing spawned).
                int before = level.spawned.size();
                for (int badFlags : new int[] { 0x80, CombatEntityCodec.PROJ_SPAWN_ADD_OWNER_MOVEMENT | 0x80, 0xFF }) {
                    rc = Mc264Projectiles.syncSpawnProjectileEx(stubSrv, stubAd,
                        encodeSpawnSpec(fusedHash, ownerBits, 0.0, 0.0, 1.5, badFlags),
                        128, out, 8);
                    check(rc == 8 && PlayerOpsCodec.le64(out, 0) == 0L && level.spawned.size() == before,
                        "i1296: unknown flags 0x" + Integer.toHexString(badFlags) + " rejected");
                }
                // 10. #1629: THROWN_ITEM (set_entity_thrown_item) spawns via syncSpawnProjectileEx.
                long thrownHash = Xxh64.hash("splashmilk:milk_bottle");
                EntityBase thrownBase = new EntityBase(
                    EntityBase.KIND_THROWN_ITEM, 0, 0, 0.0f, 0.05f, 1.0f, Xxh64.hash("minecraft:milk_bucket"), 0L);
                var thrownEntry = new Mc264ThrownItem.Entry(13, thrownHash, snowballType(), thrownBase);
                java.lang.reflect.Field byDefF = Mc264ThrownItem.class.getDeclaredField("BY_DEF_ID");
                byDefF.setAccessible(true);
                java.lang.reflect.Field byHashF = Mc264ThrownItem.class.getDeclaredField("BY_TYPE_HASH");
                byHashF.setAccessible(true);
                ((java.util.Map<Integer, Mc264ThrownItem.Entry>) byDefF.get(null)).put(Integer.valueOf(13), thrownEntry);
                ((java.util.Map<Long, Mc264ThrownItem.Entry>) byHashF.get(null)).put(Long.valueOf(thrownHash), thrownEntry);
                check(Mc264ThrownItem.find(thrownHash, 0) == thrownEntry, "i1629: find by typeHash");
                check(Mc264ThrownItem.find(0L, 13) == thrownEntry, "i1629: find by defId");

                // 10a. By typeHash with default item fallback, owner, NO_GRAVITY, fireSecs, and ADD_OWNER_MOVEMENT.
                owner.knownMovement = new Vec3(0.4, -0.2, 0.5);
                setField(owner, net.minecraft.world.entity.Entity.class, "onGround", Boolean.FALSE);
                byte[] tSpec = encodeSpawnSpec(thrownHash, ownerBits, 0.0, 0.0, 1.5,
                    CombatEntityCodec.PROJ_SPAWN_NO_GRAVITY | CombatEntityCodec.PROJ_SPAWN_ADD_OWNER_MOVEMENT);
                tSpec[120] = 5; tSpec[121] = 0; // fireSecs = 5
                int beforeT = level.spawned.size();
                rc = Mc264Projectiles.syncSpawnProjectileEx(stubSrv, stubAd, tSpec, 128, out, 8);
                long gotId = PlayerOpsCodec.le64(out, 0);
                check(rc == 8 && gotId != 0L && level.spawned.size() == beforeT + 1, "i1629: thrown item spawns by hash");
                var spawnedT = (MarrowThrownItemEntity) level.spawned.get(beforeT);
                check(gotId == Mc264Adapter.liveEntityId(spawnedT.getId()), "i1629: returns live EntityId");
                check(spawnedT.defId() == 13 && spawnedT.typeHash() == thrownHash, "i1629: defId/typeHash");
                check(spawnedT.getOwner() == owner, "i1629: owner set");
                check(spawnedT.isNoGravity(), "i1629: NO_GRAVITY set");
                check(spawnedT.getRemainingFireTicks() > 0, "i1629: fireSecs applied");
                check(spawnedT.getItem().is(net.minecraft.world.item.Items.MILK_BUCKET), "i1629: default item fallback");
                Vec3 tv = spawnedT.getDeltaMovement();
                check(near(tv.x, 0.4) && near(tv.y, -0.2) && near(tv.z, 2.0), "i1629: owner movement added " + tv);

                // 10b. By defId (typeHash == 0) with explicit itemHash (splash_potion) + custom_name component meta_id.
                var customStack = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SPLASH_POTION);
                customStack.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("Splash Milk"));
                setField(stubSrv, net.minecraft.server.MinecraftServer.class, "registries",
                    net.minecraft.server.RegistryLayer.createRegistryAccess());
                Mc264Adapter realAd = new Mc264Adapter(stubAd.runtime());
                setField(realAd, Mc264Adapter.class, "server", stubSrv);
                stubAd.runtime().setComponentSerializer(realAd.stackSerializer());
                int metaId = realAd.internItemStackMeta(customStack);
                check(metaId != com.marrow.hostcore.ComponentInternBridge.META_ID_INVALID && metaId != 0,
                    "i1629: interned meta_id");
                byte[] dSpec = encodeSpawnSpec(0L, 0L, 1.0, 0.0, 0.0, 0);
                PlayerOpsCodec.putLe32(dSpec, 0, 13);
                PlayerOpsCodec.putLe64(dSpec, 72, Xxh64.hash("minecraft:splash_potion"));
                PlayerOpsCodec.putLe32(dSpec, 96, metaId);
                rc = Mc264Projectiles.syncSpawnProjectileEx(stubSrv, realAd, dSpec, 128, out, 8);
                check(rc == 8 && PlayerOpsCodec.le64(out, 0) != 0L && level.spawned.size() == beforeT + 2,
                    "i1629: thrown item spawns by defId");
                var spawnedD = (MarrowThrownItemEntity) level.spawned.get(beforeT + 1);
                check(spawnedD.getItem().is(net.minecraft.world.item.Items.SPLASH_POTION), "i1629: explicit item");
                var cname = spawnedD.getItem().get(net.minecraft.core.component.DataComponents.CUSTOM_NAME);
                check(cname != null && "Splash Milk".equals(cname.getString()), "i1629: component meta_id preserved");

                // 10c. Refusal from addFreshEntity returns 0; unknown typeHash returns 0; reset clears BY_TYPE_HASH.
                level.rejectAdd = true;
                try {
                    rc = Mc264Projectiles.syncSpawnProjectileEx(stubSrv, stubAd, tSpec, 128, out, 8);
                    check(rc == 8 && PlayerOpsCodec.le64(out, 0) == 0L, "i1629: addFreshEntity false -> 0");
                } finally {
                    level.rejectAdd = false;
                }
                Mc264ThrownItem.reset();
                check(Mc264ThrownItem.find(thrownHash, 0) == null && Mc264ThrownItem.find(0L, 13) == null,
                    "i1629: reset clears BY_TYPE_HASH and BY_DEF_ID");
                rc = Mc264Projectiles.syncSpawnProjectileEx(stubSrv, stubAd, tSpec, 128, out, 8);
                check(rc == 8 && PlayerOpsCodec.le64(out, 0) == 0L, "i1629: unregistered -> 0");
            } finally {
                Mc264Projectiles.reset();
                Mc264ThrownItem.reset();
            }
        }
        static void run(net.minecraft.core.HolderLookup.Provider worldLookup) {
            java.nio.file.Path tmp = null;
            HostCoreRuntime rt = null;
            java.lang.reflect.Field activeF = null;
            Object prevActive = null;
            try {
                Class<?> uc = Class.forName("sun.misc.Unsafe");
                java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                Object unsafe = uf.get(null);
                java.lang.reflect.Method alloc = uc.getMethod("allocateInstance", Class.class);

                var stubSrv = (net.minecraft.server.dedicated.DedicatedServer)
                    alloc.invoke(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
                setField(stubSrv, net.minecraft.server.MinecraftServer.class, "serverThread", Thread.currentThread());

                java.util.ArrayList<String> order = new java.util.ArrayList<>();
                StubProjLevel level = (StubProjLevel) alloc.invoke(unsafe, StubProjLevel.class);
                level.serverRef = stubSrv;
                level.regAccess = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(
                    net.minecraft.core.registries.BuiltInRegistries.REGISTRY);
                level.rng = net.minecraft.util.RandomSource.create(1295L);
                level.blockState = net.minecraft.world.level.block.Blocks.AMETHYST_BLOCK.defaultBlockState();
                level.order = order;
                level.nextId = 200;
                setField(level, net.minecraft.world.level.Level.class, "isClientSide", false);
                setField(level, net.minecraft.world.level.Level.class, "dimension", net.minecraft.world.level.Level.OVERWORLD);
                setField(level, net.minecraft.world.level.Level.class, "random", level.rng);
                setField(level, net.minecraft.world.level.Level.class, "registryAccess", level.regAccess);
                setField(level, net.minecraft.world.level.Level.class, "damageSources",
                    new net.minecraft.world.damagesource.DamageSources(worldLookup));

                tmp = java.nio.file.Files.createTempDirectory("marrow-i1295-");
                StubProjBackend be = new StubProjBackend(com.marrow.hostcore.NativeBackend.create());
                rt = new HostCoreRuntime(be, tmp, HostAbi.MC_26_4_1, true, false, true);
                check(rt.init(0L), "i1295: runtime init");

                final com.marrow.hostcore.OffHeapRegion frame = rt.hostFrame();
                final long expectedHookBit = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG
                    | Integer.toUnsignedLong(HostCoreRuntime.EXT_HOOK_ID_PROJECTILE_EVENT);
                final java.util.ArrayList<CapturedProjEvent> events = new java.util.ArrayList<>();
                final int[] nextReturn = { 0 };
                final float[] overrideDamage = { Float.NaN };
                final Runnable[] hookAction = { null };
                be.onDispatch = hookBit -> {
                    if (hookBit != expectedHookBit) return 0;
                    long b = HostAbi.HF_COMBAT_LOOT_MAILBOX;
                    check(frame.getInt(b) == HostCoreRuntime.PROJECTILE_EVENT_MAGIC, "i1295: MPJ1 magic");
                    events.add(new CapturedProjEvent(
                        frame.getByte(b + 6L) & 0xFF,
                        frame.getByte(b + 7L) & 0xFF,
                        frame.getInt(b + 8L),
                        frame.getInt(b + 12L),
                        frame.getLong(b + 16L),
                        frame.getFloat(b + 24L),
                        frame.getLong(b + 32L),
                        frame.getLong(b + 40L),
                        frame.getLong(b + 48L),
                        frame.getLong(b + 56L),
                        frame.getInt(b + 68L),
                        frame.getDouble(b + 72L),
                        frame.getDouble(b + 80L),
                        frame.getDouble(b + 88L),
                        frame.getInt(b + 96L),
                        frame.getInt(b + 100L),
                        frame.getInt(b + 104L),
                        frame.getInt(b + 108L)
                    ));
                    order.add("event");
                    if (Float.isFinite(overrideDamage[0])) {
                        frame.putFloat(HostAbi.HF_COMBAT_LOOT_OUT_AMT, overrideDamage[0]);
                    }
                    if (hookAction[0] != null) {
                        hookAction[0].run();
                    }
                    return nextReturn[0];
                };

                activeF = Mc264Adapter.class.getDeclaredField("active");
                activeF.setAccessible(true);
                prevActive = activeF.get(null);
                Mc264Adapter stubAd = (Mc264Adapter) alloc.invoke(unsafe, Mc264Adapter.class);
                setField(stubAd, Mc264Adapter.class, "runtime", rt);
                activeF.set(null, stubAd);

                long itemHash = Xxh64.hash("minecraft:snowball");
                long soundHash = Xxh64.hash("minecraft:entity.snowball.throw");
                long typeHash = Xxh64.hash("dynamite:stick");
                EntityBase base = new EntityBase(
                    EntityBase.KIND_THROWN_ITEM, 8, 0, 3.5f, 0.03f, 1.0f, itemHash, soundHash);
                EntityBase zeroDmgBase = new EntityBase(
                    EntityBase.KIND_THROWN_ITEM, 4, 0, 0.0f, 0.03f, 1.0f, itemHash, 0L);

                StubTargetEntity owner = new StubTargetEntity(level);
                StubTargetEntity target = new StubTargetEntity(level);
                target.order = order;

                // 1. Unsubscribed (no active ext hooks): zero events, normal damage/particles/sound/discard.
                frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, 0L);
                rt.syncHooksMask();
                {
                    MarrowThrownItemEntity p = new MarrowThrownItemEntity(
                        snowballType(), 1.0, 65.0, 2.0, level,
                        new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SNOWBALL),
                        7, typeHash, base);
                    p.setOwner(owner);
                    p.onHit(new net.minecraft.world.phys.EntityHitResult(target, new Vec3(1.25, 65.5, 2.5)));
                    check(events.isEmpty(), "i1295: unsubscribed fires no event");
                    check(target.hurtCalls == 1 && target.lastDamage == 3.5f, "i1295: unsubscribed hurts target");
                    check(level.particleCalls == 1 && level.lastParticleCount == 8, "i1295: unsubscribed emits particles");
                    check(level.soundCalls == 1, "i1295: unsubscribed plays sound");
                    check(p.isRemoved(), "i1295: unsubscribed discards");
                }

                // Enable extended hooks for remaining server-side checks.
                frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT);
                rt.syncHooksMask();

                // 2. Entity hit (not cancelled): event fires strictly before hurt, particles, sound, discard; no double-fire.
                {
                    events.clear(); order.clear(); level.resetCounts(); target.hurtCalls = 0; target.lastDamage = -1.0f;
                    nextReturn[0] = 0; overrideDamage[0] = Float.NaN; hookAction[0] = null;
                    MarrowThrownItemEntity p = new MarrowThrownItemEntity(
                        snowballType(), 1.0, 65.0, 2.0, level,
                        new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SNOWBALL),
                        7, typeHash, base);
                    p.setOwner(owner);
                    p.onHit(new net.minecraft.world.phys.EntityHitResult(target, new Vec3(1.25, 65.5, 2.5)));
                    check(events.size() == 1, "i1295: entity hit fires once");
                    CapturedProjEvent ev = events.get(0);
                    check(ev.kind() == CombatEntityCodec.PROJ_EV_HIT_ENTITY && ev.face() == 255, "i1295: entity hit kind/face");
                    check(ev.defId() == 7 && ev.typeHash() == typeHash && ev.itemHash() == itemHash, "i1295: entity hit ids");
                    check(ev.projectileId() == Mc264Adapter.liveEntityId(p.getId()), "i1295: entity hit projectileId");
                    check(ev.ownerId() == Mc264Adapter.liveEntityId(owner.getId()), "i1295: entity hit ownerId");
                    check(ev.targetId() == Mc264Adapter.liveEntityId(target.getId()), "i1295: entity hit targetId");
                    check(ev.damage() == 3.5f && near(ev.x(), 1.25) && near(ev.y(), 65.5) && near(ev.z(), 2.5),
                        "i1295: entity hit damage/pos");
                    check(order.equals(java.util.List.of("event", "hurt", "particles", "sound")),
                        "i1295: entity hit order=" + order);
                    check(target.hurtCalls == 1 && target.lastDamage == 3.5f && p.isRemoved(), "i1295: entity hit applied");
                    // Second onHit on removed entity must not double-fire or double-emit.
                    p.onHit(new net.minecraft.world.phys.EntityHitResult(target, new Vec3(1.25, 65.5, 2.5)));
                    check(events.size() == 1 && target.hurtCalls == 1 && level.particleCalls == 1 && level.soundCalls == 1,
                        "i1295: removed entity hit does not double-fire");
                }

                // 3. Entity hit with set_damage_out override.
                {
                    events.clear(); order.clear(); level.resetCounts(); target.hurtCalls = 0; target.lastDamage = -1.0f;
                    nextReturn[0] = 0; overrideDamage[0] = 9.25f; hookAction[0] = null;
                    MarrowThrownItemEntity p = new MarrowThrownItemEntity(
                        snowballType(), 1.0, 65.0, 2.0, level,
                        new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SNOWBALL),
                        7, typeHash, base);
                    p.onHit(new net.minecraft.world.phys.EntityHitResult(target, new Vec3(1.0, 65.0, 2.0)));
                    check(events.size() == 1 && target.hurtCalls == 1 && target.lastDamage == 9.25f && p.isRemoved(),
                        "i1295: set_damage_out overrides hurtServer damage");
                }

                // 4. Entity hit with 0.0f hitDamage still calls hurtServer (aggro/knockback/advancements).
                {
                    events.clear(); order.clear(); level.resetCounts(); target.hurtCalls = 0; target.lastDamage = -1.0f;
                    nextReturn[0] = 0; overrideDamage[0] = Float.NaN; hookAction[0] = null;
                    MarrowThrownItemEntity p = new MarrowThrownItemEntity(
                        snowballType(), 1.0, 65.0, 2.0, level,
                        new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SNOWBALL),
                        7, typeHash, zeroDmgBase);
                    p.onHit(new net.minecraft.world.phys.EntityHitResult(target, new Vec3(1.0, 65.0, 2.0)));
                    check(events.size() == 1 && target.hurtCalls == 1 && target.lastDamage == 0.0f
                        && level.particleCalls == 1 && level.soundCalls == 0 && p.isRemoved(),
                        "i1295: zero damage still calls hurtServer");
                }

                // 5. Entity hit cancelled: skips damage/particles/sound/discard, and does not leak to next hit.
                {
                    events.clear(); order.clear(); level.resetCounts(); target.hurtCalls = 0;
                    nextReturn[0] = HostAbi.OUT_CANCEL_EVENT; overrideDamage[0] = Float.NaN; hookAction[0] = null;
                    MarrowThrownItemEntity p = new MarrowThrownItemEntity(
                        snowballType(), 1.0, 65.0, 2.0, level,
                        new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SNOWBALL),
                        7, typeHash, base);
                    p.onHit(new net.minecraft.world.phys.EntityHitResult(target, new Vec3(1.0, 65.0, 2.0)));
                    check(events.size() == 1 && target.hurtCalls == 0 && level.particleCalls == 0
                        && level.soundCalls == 0 && !p.isRemoved(),
                        "i1295: cancelled entity hit skips built-in impact and discard");

                    nextReturn[0] = 0;
                    p.onHit(new net.minecraft.world.phys.EntityHitResult(target, new Vec3(1.0, 65.0, 2.0)));
                    check(events.size() == 2 && target.hurtCalls == 1 && level.particleCalls == 1
                        && level.soundCalls == 1 && p.isRemoved(),
                        "i1295: subsequent uncancelled hit still runs built-in impact");
                }

                // 6. Entity hit where mod discards projectile inside hook (without cancel_event).
                {
                    events.clear(); order.clear(); level.resetCounts(); target.hurtCalls = 0;
                    nextReturn[0] = 0; overrideDamage[0] = Float.NaN;
                    MarrowThrownItemEntity p = new MarrowThrownItemEntity(
                        snowballType(), 1.0, 65.0, 2.0, level,
                        new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SNOWBALL),
                        7, typeHash, base);
                    hookAction[0] = p::discard;
                    p.onHit(new net.minecraft.world.phys.EntityHitResult(target, new Vec3(1.0, 65.0, 2.0)));
                    check(events.size() == 1 && target.hurtCalls == 0 && level.particleCalls == 0
                        && level.soundCalls == 0 && p.isRemoved(),
                        "i1295: mod-discarded entity hit skips remaining built-in impact");
                    p.onHit(new net.minecraft.world.phys.EntityHitResult(target, new Vec3(1.0, 65.0, 2.0)));
                    check(events.size() == 1, "i1295: mod-discarded entity hit does not double-fire");
                }

                // 7. Block hit (not cancelled): event fires strictly before Block.onProjectileHit, particles, sound, discard.
                net.minecraft.core.BlockPos bp = new net.minecraft.core.BlockPos(4, 64, -7);
                int amethystSid = net.minecraft.world.level.block.Block.getId(level.blockState);
                check(amethystSid > 0, "i1295: amethyst block state id > 0");
                var bhr = new net.minecraft.world.phys.BlockHitResult(
                    new Vec3(4.5, 64.5, -7.0), Direction.NORTH, bp, false);
                {
                    events.clear(); order.clear(); level.resetCounts();
                    nextReturn[0] = 0; overrideDamage[0] = Float.NaN; hookAction[0] = null;
                    MarrowThrownItemEntity p = new MarrowThrownItemEntity(
                        snowballType(), 4.5, 64.5, -7.0, level,
                        new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SNOWBALL),
                        7, typeHash, base);
                    p.setOwner(owner);
                    p.onHit(bhr);
                    check(events.size() == 1, "i1295: block hit fires once");
                    CapturedProjEvent ev = events.get(0);
                    check(ev.kind() == CombatEntityCodec.PROJ_EV_HIT_BLOCK
                        && ev.face() == Direction.NORTH.get3DDataValue(), "i1295: block hit kind/face");
                    check(ev.targetId() == 0L && ev.bx() == 4 && ev.by() == 64 && ev.bz() == -7
                        && ev.blockStateId() == amethystSid, "i1295: block hit coords/state");
                    check(ev.defId() == 7 && ev.typeHash() == typeHash && ev.itemHash() == itemHash,
                        "i1295: block hit ids");
                    check(level.blockHitSoundCalls > 0 && level.particleCalls == 1 && level.soundCalls == 1 && p.isRemoved(),
                        "i1295: block hit ran block effect, particles, sound, discard");
                    check(order.equals(java.util.List.of("event", "block_hit", "particles", "sound")),
                        "i1295: block hit order=" + order);
                    p.onHit(bhr);
                    check(events.size() == 1 && level.particleCalls == 1 && level.soundCalls == 1,
                        "i1295: removed block hit does not double-fire");
                }

                // 8. Block hit cancelled: skips Block.onProjectileHit, particles, sound, and discard.
                {
                    events.clear(); order.clear(); level.resetCounts();
                    nextReturn[0] = HostAbi.OUT_CANCEL_EVENT; overrideDamage[0] = Float.NaN; hookAction[0] = null;
                    MarrowThrownItemEntity p = new MarrowThrownItemEntity(
                        snowballType(), 4.5, 64.5, -7.0, level,
                        new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SNOWBALL),
                        7, typeHash, base);
                    p.onHit(bhr);
                    check(events.size() == 1 && level.blockHitSoundCalls == 0 && level.particleCalls == 0
                        && level.soundCalls == 0 && !p.isRemoved(),
                        "i1295: cancelled block hit skips block effect, particles, sound, discard");
                }

                // 9. Block hit where mod discards projectile inside hook (without cancel_event).
                {
                    events.clear(); order.clear(); level.resetCounts();
                    nextReturn[0] = 0; overrideDamage[0] = Float.NaN;
                    MarrowThrownItemEntity p = new MarrowThrownItemEntity(
                        snowballType(), 4.5, 64.5, -7.0, level,
                        new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SNOWBALL),
                        7, typeHash, base);
                    hookAction[0] = p::discard;
                    p.onHit(bhr);
                    check(events.size() == 1 && level.blockHitSoundCalls == 0 && level.particleCalls == 0
                        && level.soundCalls == 0 && p.isRemoved(),
                        "i1295: mod-discarded block hit skips remaining built-in impact");
                }

                // 10. Client-side onHit (block + entity): zero dispatch, no crash, not discarded.
                {
                    events.clear(); order.clear(); level.resetCounts(); target.hurtCalls = 0;
                    nextReturn[0] = 0; overrideDamage[0] = Float.NaN; hookAction[0] = null;
                    StubClientLevel clientLevel = (StubClientLevel) alloc.invoke(unsafe, StubClientLevel.class);
                    clientLevel.blockState = net.minecraft.world.level.block.Blocks.AMETHYST_BLOCK.defaultBlockState();
                    clientLevel.nextId = 500;
                    setField(clientLevel, net.minecraft.world.level.Level.class, "isClientSide", true);
                    setField(clientLevel, net.minecraft.world.level.Level.class, "dimension", net.minecraft.world.level.Level.OVERWORLD);
                    setField(clientLevel, net.minecraft.world.level.Level.class, "random",
                        net.minecraft.util.RandomSource.create(1295L));
                    setField(clientLevel, net.minecraft.world.level.Level.class, "registryAccess", level.regAccess);
                    MarrowThrownItemEntity cp = new MarrowThrownItemEntity(
                        snowballType(), 4.5, 64.5, -7.0, clientLevel,
                        new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SNOWBALL),
                        7, typeHash, base);
                    cp.onHit(bhr);
                    cp.onHit(new net.minecraft.world.phys.EntityHitResult(target, new Vec3(4.5, 64.5, -7.0)));
                    check(events.isEmpty() && target.hurtCalls == 0 && !cp.isRemoved()
                        && clientLevel.getBlockStateCalls > 0,
                        "i1295: client-side onHit does not dispatch, crash, or discard");
                }

                testSpawnProjectileExOwnerMovement(unsafe, alloc, stubSrv, stubAd, level);

                // #1643: watched vanilla Arrow/Snowball hits emit .ProjectileEvent without double-firing Marrow projectiles.
                Mc264Projectiles.resetWatches();
                try {
                    long arrowTypeHash = Xxh64.hash("minecraft:arrow");
                    long snowballTypeHash = Xxh64.hash("minecraft:snowball");
                    var vArrow = new net.minecraft.world.entity.projectile.arrow.Arrow(
                        net.minecraft.world.entity.EntityTypes.ARROW, level);
                    vArrow.setPos(4.5, 64.5, -7.0);
                    vArrow.setCritArrow(true);
                    vArrow.igniteForSeconds(5);
                    var vSnow = new net.minecraft.world.entity.projectile.throwableitemprojectile.Snowball(
                        net.minecraft.world.entity.EntityTypes.SNOWBALL, level);
                    vSnow.setPos(4.5, 64.5, -7.0);
                    var mThrown = new MarrowThrownItemEntity(
                        snowballType(), 4.5, 64.5, -7.0, level,
                        new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SNOWBALL),
                        7, snowballTypeHash, base);

                    events.clear();
                    nextReturn[0] = 0; overrideDamage[0] = Float.NaN; hookAction[0] = null;
                    // Unwatched -> no event.
                    check(!Mc264Projectiles.onProjectileHit(vArrow, bhr) && events.isEmpty(), "i1643/bs: unwatched skipped");
                    frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT);
                    rt.extHooksMaskRegion().storeLongRelease(0L, HostCoreRuntime.extHookBit(HostCoreRuntime.EXT_HOOK_ID_PROJECTILE_EVENT));
                    rt.syncHooksMask();
                    // Watch arrow + snowball.
                    check(Mc264Projectiles.setProjectileWatch(1, new long[] { arrowTypeHash, snowballTypeHash }), "i1643/bs: watch set");
                    // Burning crit arrow hits block -> PROJ_EV_HIT_BLOCK with ON_FIRE | CRIT, block pos, face, stateId.
                    check(!Mc264Projectiles.onProjectileHit(vArrow, bhr) && events.size() == 1, "i1643/bs: arrow block hit");
                    var evB = events.get(0);
                    check(evB.kind() == CombatEntityCodec.PROJ_EV_HIT_BLOCK
                        && evB.typeHash() == arrowTypeHash
                        && (evB.flags() & CombatEntityCodec.PROJ_EV_FLAG_ON_FIRE) != 0
                        && (evB.flags() & CombatEntityCodec.PROJ_EV_FLAG_CRIT) != 0
                        && evB.defId() == 0, "i1643/bs: arrow block hit fields");
                    // Snowball hits entity + cancelled -> returns true.
                    events.clear();
                    nextReturn[0] = HostAbi.OUT_CANCEL_EVENT;
                    var ehr = new net.minecraft.world.phys.EntityHitResult(target, new Vec3(4.5, 64.5, -7.0));
                    check(Mc264Projectiles.onProjectileHit(vSnow, ehr) && events.size() == 1, "i1643/bs: snowball entity hit cancelled");
                    check(events.get(0).kind() == CombatEntityCodec.PROJ_EV_HIT_ENTITY
                        && events.get(0).typeHash() == snowballTypeHash
                        && events.get(0).targetId() == Mc264Adapter.liveEntityId(target.getId()), "i1643/bs: snowball entity fields");
                    // MarrowThrownItemEntity is skipped even when its EntityType (snowball) is watched!
                    events.clear();
                    nextReturn[0] = 0;
                    check(!Mc264Projectiles.onProjectileHit(mThrown, bhr) && events.isEmpty(), "i1643/bs: Marrow projectile not double-fired");
                    // Slot clear stops events.
                    Mc264Projectiles.clearWatchSlot(1);
                    check(!Mc264Projectiles.onProjectileHit(vArrow, bhr) && events.isEmpty(), "i1643/bs: cleared slot skipped");
                } finally {
                    Mc264Projectiles.resetWatches();
                }
            } catch (Exception ex) {
                throw new AssertionError("projectile runtime check failed", ex);
            } finally {
                if (activeF != null) {
                    try { activeF.set(null, prevActive); } catch (IllegalAccessException ignored) {}
                }
                if (rt != null) {
                    rt.shutdown();
                }
                if (tmp != null) {
                    try (var walk = java.nio.file.Files.walk(tmp)) {
                        walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                            try { java.nio.file.Files.deleteIfExists(p); } catch (java.io.IOException ignored) {}
                        });
                    } catch (java.io.IOException ignored) {}
                }
            }
        }
    }
    /** Isolated so compile-only {@code MARROW_MC264_CP} runs never load {@code Bootstrap} or {@code ItemStack}. */
    private static final class BrewRuntimeChecks {
        private BrewRuntimeChecks() {}

        private static final class CountingStand extends net.minecraft.world.level.block.entity.BrewingStandBlockEntity {
            int dirtyCalls;

            CountingStand(net.minecraft.core.BlockPos pos) {
                super(pos, net.minecraft.world.level.block.Blocks.BREWING_STAND.defaultBlockState());
            }

            @Override
            public void setChanged() {
                dirtyCalls++;
                super.setChanged();
            }
        }

        private static net.minecraft.world.item.ItemStack xpBook(int count, int xp, String owner) {
            net.minecraft.world.item.ItemStack st = new net.minecraft.world.item.ItemStack(
                net.minecraft.world.item.Items.BOOK, count);
            net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
            tag.putInt("xp", xp);
            tag.putString("owner", owner);
            st.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA,
                net.minecraft.world.item.component.CustomData.of(tag));
            return st;
        }

        private static int readXp(net.minecraft.world.item.ItemStack st) {
            net.minecraft.world.item.component.CustomData cd =
                st.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
            return cd == null ? -1 : cd.copyTag().getIntOr("xp", -1);
        }

        private static String readOwner(net.minecraft.world.item.ItemStack st) {
            net.minecraft.world.item.component.CustomData cd =
                st.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
            return cd == null ? "" : cd.copyTag().getStringOr("owner", "");
        }

        private static net.minecraft.world.item.ItemStack tagged(
            net.minecraft.world.item.Item item, int count, String key, int val
        ) {
            net.minecraft.world.item.ItemStack st = new net.minecraft.world.item.ItemStack(item, count);
            net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
            tag.putInt(key, val);
            st.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA,
                net.minecraft.world.item.component.CustomData.of(tag));
            return st;
        }

        private static int readIntTag(net.minecraft.world.item.ItemStack st, String key) {
            net.minecraft.world.item.component.CustomData cd =
                st.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
            return cd == null ? 0 : cd.copyTag().getIntOr(key, 0);
        }

        static void run() {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            net.minecraft.core.HolderLookup.Provider worldLookup =
                net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            net.minecraft.core.HolderLookup.Provider reloadable =
                net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
            for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> p
                : net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                p.apply();
            }

            testDecodeBrewEvalWithMcp1(worldLookup);
            testApplyBrewSequentialAndClear();
            testApplyBrewEmptyRemainders();
            testApplyBrewStackedReagent();
            testApplyBrewMixedAndNoOp();
            ProjectileRuntimeChecks.run(worldLookup);
        }

        private static void testDecodeBrewEvalWithMcp1(net.minecraft.core.HolderLookup.Provider lookup) {
            java.util.Map<Long, net.minecraft.world.item.Item> byHash = new java.util.HashMap<>();
            for (net.minecraft.world.item.Item item : net.minecraft.core.registries.BuiltInRegistries.ITEM) {
                net.minecraft.resources.Identifier id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item);
                if (id != null) {
                    byHash.put(Xxh64.hash(id.toString()), item);
                }
            }
            com.marrow.hostcore.HostDiagRing diag = new com.marrow.hostcore.HostDiagRing(64, 0L);
            Mc264StackSerializer ser = new Mc264StackSerializer(() -> lookup, byHash::get, diag);
            com.marrow.hostcore.ComponentInternBridge bridge = new com.marrow.hostcore.ComponentInternBridge();

            long bookH = Xxh64.hash("minecraft:book");
            long xpBottleH = Xxh64.hash("minecraft:experience_bottle");
            long paperH = Xxh64.hash("minecraft:paper");

            net.minecraft.world.item.ItemStack book15 = xpBook(1, 15, "alex");
            book15.set(net.minecraft.core.component.DataComponents.ITEM_NAME,
                net.minecraft.network.chat.Component.literal("XP Tome"));
            int meta15 = bridge.internStack(book15, ser);
            check(meta15 != com.marrow.hostcore.ComponentInternBridge.META_ID_EMPTY
                && meta15 != com.marrow.hostcore.ComponentInternBridge.META_ID_INVALID, "interned book MCP1");

            java.util.function.Function<HostCallCodec.CraftStack, net.minecraft.world.item.ItemStack> builder = cs -> {
                if (cs == null || cs.isEmpty()
                    || cs.metaId() == com.marrow.hostcore.ComponentInternBridge.META_ID_INVALID) {
                    return net.minecraft.world.item.ItemStack.EMPTY;
                }
                net.minecraft.world.item.Item item = byHash.get(cs.itemHash());
                if (item == null) return net.minecraft.world.item.ItemStack.EMPTY;
                if (cs.metaId() == com.marrow.hostcore.ComponentInternBridge.META_ID_EMPTY) {
                    return new net.minecraft.world.item.ItemStack(item, cs.count());
                }
                byte[] mcp1 = bridge.lookupBytes(cs.metaId());
                if (mcp1 == null) return net.minecraft.world.item.ItemStack.EMPTY;
                net.minecraft.world.item.ItemStack dec = ser.decodeStack(item, cs.count(), cs.metaId(), mcp1);
                return dec == null ? net.minecraft.world.item.ItemStack.EMPTY : dec;
            };

            HostCallCodec.CraftStack outCs = new HostCallCodec.CraftStack(xpBottleH, 1, 0);

            // Unmatched.
            MarrowCustomBrewingRecipe.BrewEval miss = MarrowCustomBrewingRecipe.decodeBrewEval(
                HostCallCodec.CraftEvalResult.NO_MATCH, builder, builder);
            check(miss != null && !miss.matched() && !miss.hasReagentRemainder(), "decode NO_MATCH");

            // Empty remainders -> vanilla default consumption.
            MarrowCustomBrewingRecipe.BrewEval noRem = MarrowCustomBrewingRecipe.decodeBrewEval(
                new HostCallCodec.CraftEvalResult(true, false, outCs, new HostCallCodec.CraftStack[0]),
                builder, builder);
            check(noRem != null && noRem.matched() && !noRem.hasReagentRemainder()
                && noRem.reagentRemainder().isEmpty(), "decode empty remainders");

            // 2-entry remainders uses last entry and preserves full MCP1 components (custom_data + item_name).
            MarrowCustomBrewingRecipe.BrewEval kept = MarrowCustomBrewingRecipe.decodeBrewEval(
                new HostCallCodec.CraftEvalResult(true, true, outCs, new HostCallCodec.CraftStack[] {
                    HostCallCodec.CraftStack.EMPTY,
                    new HostCallCodec.CraftStack(bookH, 1, meta15),
                }), builder, builder);
            check(kept != null && kept.matched() && kept.hasReagentRemainder(), "decode MCP1 remainder matched");
            check(kept.reagentRemainder().is(net.minecraft.world.item.Items.BOOK)
                && kept.reagentRemainder().getCount() == 1
                && readXp(kept.reagentRemainder()) == 15
                && "alex".equals(readOwner(kept.reagentRemainder()))
                && "XP Tome".equals(kept.reagentRemainder()
                    .get(net.minecraft.core.component.DataComponents.ITEM_NAME).getString()),
                "decode MCP1 remainder preserves custom_data and item_name");

            // Explicit empty last entry stays distinct from empty remainders list.
            MarrowCustomBrewingRecipe.BrewEval cleared = MarrowCustomBrewingRecipe.decodeBrewEval(
                new HostCallCodec.CraftEvalResult(true, true, outCs, new HostCallCodec.CraftStack[] {
                    new HostCallCodec.CraftStack(paperH, 1, 0),
                    HostCallCodec.CraftStack.EMPTY,
                }), builder, builder);
            check(cleared != null && cleared.matched() && cleared.hasReagentRemainder()
                && cleared.reagentRemainder().isEmpty(), "decode explicit empty reagent remainder");

            // Unknown remainder meta_id, unknown remainder item, and unknown output all fail closed (null).
            check(MarrowCustomBrewingRecipe.decodeBrewEval(
                new HostCallCodec.CraftEvalResult(true, true, outCs, new HostCallCodec.CraftStack[] {
                    HostCallCodec.CraftStack.EMPTY,
                    new HostCallCodec.CraftStack(bookH, 1, 0x7FFF_1234),
                }), builder, builder) == null, "decode fails closed on unknown remainder meta_id");
            check(MarrowCustomBrewingRecipe.decodeBrewEval(
                new HostCallCodec.CraftEvalResult(true, true, outCs, new HostCallCodec.CraftStack[] {
                    HostCallCodec.CraftStack.EMPTY,
                    new HostCallCodec.CraftStack(0xDEAD_BEEF_1234L, 1, 0),
                }), builder, builder) == null, "decode fails closed on unknown remainder item");
            check(MarrowCustomBrewingRecipe.decodeBrewEval(
                new HostCallCodec.CraftEvalResult(true, false,
                    new HostCallCodec.CraftStack(0xDEAD_BEEF_1234L, 1, 0), new HostCallCodec.CraftStack[0]),
                builder, builder) == null, "decode fails closed on unknown output item");

            // Wrong remainder length (1 != 2) does not apply a custom remainder.
            MarrowCustomBrewingRecipe.BrewEval badLen = MarrowCustomBrewingRecipe.decodeBrewEval(
                new HostCallCodec.CraftEvalResult(true, true, outCs, new HostCallCodec.CraftStack[] {
                    new HostCallCodec.CraftStack(bookH, 1, meta15),
                }), builder, builder);
            check(badLen != null && badLen.matched() && !badLen.hasReagentRemainder(),
                "decode ignores wrong-length remainders");
        }

        private static void testApplyBrewSequentialAndClear() {
            net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(1, 64, 2);
            net.minecraft.world.item.Item glass = net.minecraft.world.item.Items.GLASS_BOTTLE;
            net.minecraft.world.item.Item xpBot = net.minecraft.world.item.Items.EXPERIENCE_BOTTLE;

            // 1. Partial drain: 25 XP, 3 bottles, 10 XP each -> 2 brewed, 1 left, book keeps 5 XP + owner.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(2, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, xpBook(1, 25, "alex"));
                stand.dirtyCalls = 0;
                java.util.List<Integer> seenXp = new java.util.ArrayList<>();
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> {
                    check(bi.reagent().getCount() == 1, "partial drain probe count == 1");
                    int xp = readXp(bi.reagent());
                    seenXp.add(xp);
                    if (xp < 10) return null;
                    return new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot),
                        true, xpBook(1, xp - 10, readOwner(bi.reagent())));
                }, drops::add);
                check(handled, "partial drain handled");
                check(seenXp.equals(java.util.List.of(25, 15, 5)), "partial drain saw updated XP: " + seenXp);
                check(stand.getItem(0).is(xpBot) && stand.getItem(1).is(xpBot) && stand.getItem(2).is(glass),
                    "partial drain bottle outputs");
                check(stand.getItem(3).is(net.minecraft.world.item.Items.BOOK)
                    && stand.getItem(3).getCount() == 1
                    && readXp(stand.getItem(3)) == 5
                    && "alex".equals(readOwner(stand.getItem(3))),
                    "partial drain keeps book with 5 XP and owner (no extra shrink)");
                check(drops.isEmpty() && stand.dirtyCalls > 0, "partial drain no drops and setChanged called");
            }

            // 2. Explicit empty remainder on 2nd bottle clears slot 3 and stops before bottle 3.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(2, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, xpBook(1, 20, "alex"));
                stand.dirtyCalls = 0;
                int[] calls = new int[1];
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> {
                    calls[0]++;
                    int xp = readXp(bi.reagent());
                    if (xp < 10) return null;
                    int next = xp - 10;
                    net.minecraft.world.item.ItemStack rem = next == 0
                        ? net.minecraft.world.item.ItemStack.EMPTY
                        : xpBook(1, next, "alex");
                    return new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot), true, rem);
                }, drops::add);
                check(handled && calls[0] == 2, "explicit empty stops before bottle 3 (calls=" + calls[0] + ")");
                check(stand.getItem(0).is(xpBot) && stand.getItem(1).is(xpBot) && stand.getItem(2).is(glass),
                    "explicit empty does not grant free 3rd bottle");
                check(stand.getItem(3).isEmpty() && drops.isEmpty() && stand.dirtyCalls > 0,
                    "explicit empty clears reagent slot");
            }

            // 3. Reagent changes into a different item before bottle 1 is matched.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, xpBook(1, 10, "alex"));
                java.util.List<net.minecraft.world.item.Item> seenItems = new java.util.ArrayList<>();
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> {
                    seenItems.add(bi.reagent().getItem());
                    if (!bi.reagent().is(net.minecraft.world.item.Items.BOOK)) return null;
                    return new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot),
                        true, tagged(net.minecraft.world.item.Items.PAPER, 1, "spent", 1));
                }, drops::add);
                check(handled, "reagent transform handled");
                check(seenItems.equals(java.util.List.of(
                    net.minecraft.world.item.Items.BOOK, net.minecraft.world.item.Items.PAPER)),
                    "bottle 1 observed transformed reagent");
                check(stand.getItem(0).is(xpBot) && stand.getItem(1).is(glass), "reagent transform bottles");
                check(stand.getItem(3).is(net.minecraft.world.item.Items.PAPER)
                    && stand.getItem(3).getCount() == 1
                    && readIntTag(stand.getItem(3), "spent") == 1 && drops.isEmpty(),
                    "reagent transform kept paper with custom_data");
            }
        }

        private static void testApplyBrewEmptyRemainders() {
            net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(0, 64, 0);
            net.minecraft.world.item.Item glass = net.minecraft.world.item.Items.GLASS_BOTTLE;
            net.minecraft.world.item.Item xpBot = net.minecraft.world.item.Items.EXPERIENCE_BOTTLE;

            // 1. Plain reagent without crafting remainder shrinks by 1 for all 3 bottles.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(2, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.NETHER_WART, 2));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi ->
                    new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot), false,
                        net.minecraft.world.item.ItemStack.EMPTY), drops::add);
                check(handled && stand.getItem(0).is(xpBot) && stand.getItem(1).is(xpBot)
                    && stand.getItem(2).is(xpBot), "empty remainders brews all 3 bottles");
                check(stand.getItem(3).is(net.minecraft.world.item.Items.NETHER_WART)
                    && stand.getItem(3).getCount() == 1 && drops.isEmpty(),
                    "empty remainders shrinks 1 reagent");
            }

            // 2. Single water_bucket applies vanilla getCraftingRemainder() -> bucket.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.WATER_BUCKET));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi ->
                    new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot), false,
                        net.minecraft.world.item.ItemStack.EMPTY), drops::add);
                check(handled && stand.getItem(3).is(net.minecraft.world.item.Items.BUCKET)
                    && stand.getItem(3).getCount() == 1 && drops.isEmpty(),
                    "empty remainders applies vanilla water_bucket -> bucket");
            }

            // 3. Stacked reagent with vanilla getCraftingRemainder() shrinks 1 and drops the remainder.
            net.minecraft.world.item.Item honey = net.minecraft.world.item.Items.HONEY_BOTTLE;
            if (honey.getCraftingRemainder() != null) {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, new net.minecraft.world.item.ItemStack(honey, 3));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi ->
                    new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot), false,
                        net.minecraft.world.item.ItemStack.EMPTY), drops::add);
                check(handled && stand.getItem(3).is(honey) && stand.getItem(3).getCount() == 2
                    && drops.size() == 1 && drops.get(0).is(glass) && drops.get(0).getCount() == 1,
                    "empty remainders stacked honey_bottle shrinks 1 and drops glass_bottle");
            }
        }

        private static void testApplyBrewStackedReagent() {
            net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(0, 64, 0);
            net.minecraft.world.item.Item glass = net.minecraft.world.item.Items.GLASS_BOTTLE;
            net.minecraft.world.item.Item xpBot = net.minecraft.world.item.Items.EXPERIENCE_BOTTLE;
            net.minecraft.world.item.Item book = net.minecraft.world.item.Items.BOOK;
            net.minecraft.world.item.Item paper = net.minecraft.world.item.Items.PAPER;
            net.minecraft.world.item.Item feather = net.minecraft.world.item.Items.FEATHER;

            // 1. 3x book{xp: 20} + 1 bottle (costs 10) -> keeps 2x book{xp: 20}, drops 1x book{xp: 10}.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, xpBook(3, 20, "alex"));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> {
                    check(bi.reagent().getCount() == 1, "stacked reagent evaluated with count 1");
                    return new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot),
                        true, xpBook(1, readXp(bi.reagent()) - 10, "alex"));
                }, drops::add);
                check(handled && stand.getItem(0).is(xpBot), "stacked partial brewed");
                check(stand.getItem(3).is(book) && stand.getItem(3).getCount() == 2
                    && readXp(stand.getItem(3)) == 20, "stacked partial keeps 2 untouched books");
                check(drops.size() == 1 && drops.get(0).is(book) && drops.get(0).getCount() == 1
                    && readXp(drops.get(0)) == 10 && "alex".equals(readOwner(drops.get(0))),
                    "stacked partial drops modified 1x book{xp: 10}");
            }

            // 2. 3x book{xp: 20} + 3 bottles (costs 10, EMPTY at 0) -> 2 brewed, 2 untouched books remain, 0 drops.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(2, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, xpBook(3, 20, "alex"));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> {
                    int next = readXp(bi.reagent()) - 10;
                    return new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot), true,
                        next <= 0 ? net.minecraft.world.item.ItemStack.EMPTY : xpBook(1, next, "alex"));
                }, drops::add);
                check(handled && stand.getItem(0).is(xpBot) && stand.getItem(1).is(xpBot)
                    && stand.getItem(2).is(glass), "stacked consume uses only 1 reagent per cycle");
                check(stand.getItem(3).is(book) && stand.getItem(3).getCount() == 2
                    && readXp(stand.getItem(3)) == 20 && drops.isEmpty(),
                    "stacked consume preserves remaining 2 books with no drops");
            }

            // 3. 3x reusable catalyst (identical item + components) merges cleanly back to 3x, 0 drops.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(2, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, xpBook(3, 20, "alex"));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi ->
                    new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot),
                        true, bi.reagent().copy()), drops::add);
                check(handled && stand.getItem(0).is(xpBot) && stand.getItem(1).is(xpBot)
                    && stand.getItem(2).is(xpBot), "stacked catalyst brews all 3");
                check(stand.getItem(3).is(book) && stand.getItem(3).getCount() == 3
                    && readXp(stand.getItem(3)) == 20 && drops.isEmpty(),
                    "stacked catalyst merges back to 3 with no dupe or drop");
            }

            // 4. Full 64x stack returning 2x identical item caps slot at 64 and drops 1 overflow.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, new net.minecraft.world.item.ItemStack(book, 64));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi ->
                    new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot),
                        true, new net.minecraft.world.item.ItemStack(book, 2)), drops::add);
                check(handled && stand.getItem(3).getCount() == 64
                    && drops.size() == 1 && drops.get(0).is(book) && drops.get(0).getCount() == 1,
                    "stacked overflow caps at 64 and drops 1");
            }

            // 5. Mid-cycle 1 -> 3 split followed by consuming 1 of the 3 into feather drops the other 2 paper.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, new net.minecraft.world.item.ItemStack(book, 1));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> {
                    if (bi.reagent().is(book)) {
                        return new MarrowCustomBrewingRecipe.SlotMatch(
                            true, new net.minecraft.world.item.ItemStack(xpBot),
                            true, new net.minecraft.world.item.ItemStack(paper, 3));
                    }
                    if (bi.reagent().is(paper)) {
                        return new MarrowCustomBrewingRecipe.SlotMatch(
                            true, new net.minecraft.world.item.ItemStack(xpBot),
                            true, new net.minecraft.world.item.ItemStack(feather, 1));
                    }
                    return null;
                }, drops::add);
                check(handled && stand.getItem(3).is(feather) && stand.getItem(3).getCount() == 1
                    && drops.size() == 1 && drops.get(0).is(paper) && drops.get(0).getCount() == 2,
                    "mid-cycle split keeps feather and drops 2 leftover paper");
            }

            // 6. Mid-cycle 1 -> 3 split followed by explicit EMPTY puts leftover 2 paper into slot 3.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(2, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, new net.minecraft.world.item.ItemStack(book, 1));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> {
                    if (bi.reagent().is(book)) {
                        return new MarrowCustomBrewingRecipe.SlotMatch(
                            true, new net.minecraft.world.item.ItemStack(xpBot),
                            true, new net.minecraft.world.item.ItemStack(paper, 3));
                    }
                    if (bi.reagent().is(paper)) {
                        return new MarrowCustomBrewingRecipe.SlotMatch(
                            true, new net.minecraft.world.item.ItemStack(xpBot),
                            true, net.minecraft.world.item.ItemStack.EMPTY);
                    }
                    return null;
                }, drops::add);
                check(handled && stand.getItem(0).is(xpBot) && stand.getItem(1).is(xpBot)
                    && stand.getItem(2).is(glass)
                    && stand.getItem(3).is(paper) && stand.getItem(3).getCount() == 2 && drops.isEmpty(),
                    "mid-cycle split to empty places leftover 2 paper in slot 3");
            }
        }

        private static void testApplyBrewMixedAndNoOp() {
            net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(0, 64, 0);
            net.minecraft.world.item.Item glass = net.minecraft.world.item.Items.GLASS_BOTTLE;
            net.minecraft.world.item.Item potion = net.minecraft.world.item.Items.POTION;
            net.minecraft.world.item.Item splash = net.minecraft.world.item.Items.SPLASH_POTION;
            net.minecraft.world.item.Item xpBot = net.minecraft.world.item.Items.EXPERIENCE_BOTTLE;
            net.minecraft.world.item.Item wart = net.minecraft.world.item.Items.NETHER_WART;
            net.minecraft.world.item.Item paper = net.minecraft.world.item.Items.PAPER;

            // 1. Custom-with-remainder (0) + vanilla (1) + custom-with-remainder (2):
            //    slots 0 and 2 brew, slot 1 is deferred (no free vanilla brew, no extra shrink).
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(potion));
                stand.setItem(2, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, new net.minecraft.world.item.ItemStack(wart, 1));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> {
                    if (bi.input().is(glass)) {
                        int used = readIntTag(bi.reagent(), "used") + 1;
                        return new MarrowCustomBrewingRecipe.SlotMatch(
                            true, new net.minecraft.world.item.ItemStack(xpBot),
                            true, tagged(wart, 1, "used", used));
                    }
                    if (bi.input().is(potion)) {
                        return new MarrowCustomBrewingRecipe.SlotMatch(
                            false, new net.minecraft.world.item.ItemStack(splash),
                            false, net.minecraft.world.item.ItemStack.EMPTY);
                    }
                    return null;
                }, drops::add);
                check(handled && stand.getItem(0).is(xpBot) && stand.getItem(1).is(potion)
                    && stand.getItem(2).is(xpBot), "mixed custom-first defers vanilla bottle");
                check(stand.getItem(3).is(wart) && stand.getItem(3).getCount() == 1
                    && readIntTag(stand.getItem(3), "used") == 2 && drops.isEmpty(),
                    "mixed custom-first keeps updated reagent without extra shrink");
            }

            // 2. Vanilla (0) + custom-with-remainder (1):
            //    returns true (vetoes vanilla doBrew), brews slot 0, defers slot 1, shrinks 1 wart.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(potion));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, new net.minecraft.world.item.ItemStack(wart, 1));
                java.util.List<net.minecraft.world.item.ItemStack> drops = new java.util.ArrayList<>();
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> {
                    if (bi.input().is(potion)) {
                        return new MarrowCustomBrewingRecipe.SlotMatch(
                            false, new net.minecraft.world.item.ItemStack(splash),
                            false, net.minecraft.world.item.ItemStack.EMPTY);
                    }
                    if (bi.input().is(glass)) {
                        return new MarrowCustomBrewingRecipe.SlotMatch(
                            true, new net.minecraft.world.item.ItemStack(xpBot),
                            true, new net.minecraft.world.item.ItemStack(paper, 1));
                    }
                    return null;
                }, drops::add);
                check(handled, "mixed vanilla-first still vetoes vanilla doBrew");
                check(stand.getItem(0).is(splash) && stand.getItem(1).is(glass)
                    && stand.getItem(3).isEmpty() && drops.isEmpty(),
                    "mixed vanilla-first brews vanilla, defers custom-remainder, consumes 1 wart");
            }

            // 3. Custom with empty remainders (0) + vanilla (1): both brew together, 1 wart consumed.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(1, new net.minecraft.world.item.ItemStack(potion));
                stand.setItem(3, new net.minecraft.world.item.ItemStack(wart, 1));
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> {
                    if (bi.input().is(glass)) {
                        return new MarrowCustomBrewingRecipe.SlotMatch(
                            true, new net.minecraft.world.item.ItemStack(xpBot),
                            false, net.minecraft.world.item.ItemStack.EMPTY);
                    }
                    return new MarrowCustomBrewingRecipe.SlotMatch(
                        false, new net.minecraft.world.item.ItemStack(splash),
                        false, net.minecraft.world.item.ItemStack.EMPTY);
                }, d -> check(false, "unexpected drop"));
                check(handled && stand.getItem(0).is(xpBot) && stand.getItem(1).is(splash)
                    && stand.getItem(3).isEmpty(), "mixed default-consume custom + vanilla share 1 reagent");
            }

            // 4. Pure vanilla and 0-match both return false without mutating the stand or marking dirty.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(0, new net.minecraft.world.item.ItemStack(potion));
                stand.setItem(3, xpBook(2, 25, "alex"));
                stand.dirtyCalls = 0;
                boolean pureVanilla = MarrowCustomBrewingRecipe.applyBrew(stand, bi ->
                    new MarrowCustomBrewingRecipe.SlotMatch(
                        false, new net.minecraft.world.item.ItemStack(splash),
                        false, net.minecraft.world.item.ItemStack.EMPTY),
                    d -> check(false, "unexpected drop on pure vanilla"));
                check(!pureVanilla && stand.getItem(0).is(potion) && stand.getItem(3).getCount() == 2
                    && readXp(stand.getItem(3)) == 25 && stand.dirtyCalls == 0,
                    "pure vanilla returns false without mutating stand");

                boolean zeroMatch = MarrowCustomBrewingRecipe.applyBrew(stand, bi -> null,
                    d -> check(false, "unexpected drop on zero match"));
                check(!zeroMatch && stand.getItem(0).is(potion) && stand.getItem(3).getCount() == 2
                    && readXp(stand.getItem(3)) == 25 && stand.dirtyCalls == 0,
                    "zero match returns false without mutating stand");
            }

            // 5. Sparse slot (only slot 1 occupied) + matches/onDoBrew guards never mutate reagent.
            {
                CountingStand stand = new CountingStand(pos);
                stand.setItem(1, new net.minecraft.world.item.ItemStack(glass));
                stand.setItem(3, xpBook(1, 15, "alex"));
                boolean handled = MarrowCustomBrewingRecipe.applyBrew(stand, bi ->
                    new MarrowCustomBrewingRecipe.SlotMatch(
                        true, new net.minecraft.world.item.ItemStack(xpBot),
                        true, xpBook(1, 5, "alex")),
                    d -> check(false, "unexpected drop on sparse"));
                check(handled && stand.getItem(0).isEmpty() && stand.getItem(1).is(xpBot)
                    && stand.getItem(2).isEmpty() && readXp(stand.getItem(3)) == 5,
                    "sparse slot 1 brews cleanly");

                MarrowCustomBrewingRecipe recipe = new MarrowCustomBrewingRecipe(
                    net.minecraft.resources.Identifier.fromNamespaceAndPath("test", "xp_brew"),
                    new net.minecraft.world.item.crafting.PotionIngredient(
                        net.minecraft.world.item.crafting.Ingredient.of(glass), java.util.Optional.empty()),
                    new net.minecraft.world.item.crafting.PotionIngredient(
                        net.minecraft.world.item.crafting.Ingredient.of(net.minecraft.world.item.Items.BOOK),
                        java.util.Optional.empty()),
                    new net.minecraft.world.item.ItemStackTemplate(xpBot));
                net.minecraft.world.item.ItemStack rg = xpBook(3, 25, "alex");
                net.minecraft.world.item.crafting.BrewingInput bi =
                    new net.minecraft.world.item.crafting.BrewingInput(
                        new net.minecraft.world.item.ItemStack(glass), rg);
                check(!recipe.matches(bi, null) && !recipe.matches(bi), "matches returns false without active server");
                check(rg.getCount() == 3 && readXp(rg) == 25, "matches does not mutate reagent stack");
                stand.dirtyCalls = 0;
                check(!MarrowCustomBrewingRecipe.onDoBrew(null, pos, stand) && stand.dirtyCalls == 0,
                    "onDoBrew null level guard returns false without mutating stand");
            }
        }
    }
}
