package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.mojang.serialization.Lifecycle;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import net.minecraft.world.level.block.entity.TrappedChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * Regression tests for {@code HOOK_CHUNK_GEN} block overwrites on a promoting
 * ({@code !LevelChunk.isInLevel()}) {@link LevelChunk} in Minecraft {@code 26.4.1} (#4207).
 */
public final class Mc264PromotingChunkBlockEntityTest {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };
    private static int checks;

    private Mc264PromotingChunkBlockEntityTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) throws Exception {
        check(HostAbi.ABI_SCHEMA_HASH == 0x115DB6A9205AF6A3L, "ABI_SCHEMA_HASH preserved");
        testBytecodeWiring();

        ClassLoader cl = Mc264PromotingChunkBlockEntityTest.class.getClassLoader();
        boolean hasRuntime = true;
        for (String r : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(r) == null) {
                hasRuntime = false;
                break;
            }
        }
        if (hasRuntime) {
            RuntimeChecks.run();
            System.out.println("[Mc264PromotingChunkBlockEntityTest] PASS (" + checks + " checks, including bootstrap)");
        } else {
            System.out.println("[Mc264PromotingChunkBlockEntityTest] PASS (" + checks + " pure checks; bootstrap skipped on compile-only CP)");
        }
    }

    private static void testBytecodeWiring() throws Exception {
        ClassLoader cl = Mc264PromotingChunkBlockEntityTest.class.getClassLoader();
        byte[] bytes;
        try (InputStream in = cl.getResourceAsStream("com/marrow/mc264/Mc264Adapter.class")) {
            check(in != null, "Mc264Adapter.class readable");
            bytes = in.readAllBytes();
        }
        ClassModel cm = ClassFile.of().parse(bytes);
        String lcOwner = "net/minecraft/world/level/chunk/LevelChunk";
        boolean sawApplyClearBeforeSet = false;
        boolean sawDeferredClearBeforeSet = false;
        boolean sawDeferredBounds = false;
        for (MethodModel mm : cm.methods()) {
            if (mm.code().isEmpty()) {
                continue;
            }
            String mn = mm.methodName().stringValue();
            if (!"applyServerBlockWrite".equals(mn) && !"applyDeferredWritesToChunk".equals(mn)) {
                continue;
            }
            boolean sawClear = false;
            boolean sawSetAfterClear = false;
            for (CodeElement el : mm.code().get()) {
                if (el instanceof InvokeInstruction inv) {
                    String owner = inv.owner().asInternalName();
                    String name = inv.name().stringValue();
                    if ("clearReplacedBlockEntity".equals(name)) {
                        sawClear = true;
                    } else if (lcOwner.equals(owner) && "setBlockState".equals(name) && sawClear) {
                        sawSetAfterClear = true;
                    }
                    if ("applyDeferredWritesToChunk".equals(mn)) {
                        check(!"setBlock".equals(name), "applyDeferredWritesToChunk must not call setBlock");
                        if ("isInValidBounds".equals(name)) {
                            sawDeferredBounds = true;
                        }
                    }
                }
            }
            if ("applyServerBlockWrite".equals(mn)) {
                sawApplyClearBeforeSet = sawSetAfterClear;
            } else {
                sawDeferredClearBeforeSet = sawSetAfterClear;
            }
        }
        check(sawApplyClearBeforeSet, "applyServerBlockWrite calls clearReplacedBlockEntity before LevelChunk.setBlockState");
        check(sawDeferredClearBeforeSet, "applyDeferredWritesToChunk calls clearReplacedBlockEntity before LevelChunk.setBlockState");
        check(sawDeferredBounds, "applyDeferredWritesToChunk retains isInValidBounds check");
    }

    private static final class RuntimeChecks {
        private static final class StubLightEngine extends ThreadedLevelLightEngine {
            StubLightEngine() {
                super(null, null, false, null, null);
            }

            @Override
            public void checkBlock(BlockPos pos) {}

            @Override
            public void updateSectionStatus(SectionPos pos, boolean isEmpty) {}
        }

        private static final class StubChunkCache extends ServerChunkCache {
            StubLightEngine light;
            final List<BlockPos> changed = new ArrayList<>();

            StubChunkCache() {
                super(null, null, null, null, null, null, 0, 0, false, null);
            }

            @Override
            public ThreadedLevelLightEngine getLightEngine() {
                return light;
            }

            @Override
            public LevelChunk getChunkNow(int cx, int cz) {
                return null;
            }

            @Override
            public ChunkAccess getChunk(int cx, int cz, ChunkStatus status, boolean load) {
                throw new AssertionError("unexpected synchronous getChunk(" + cx + ", " + cz + ")");
            }

            @Override
            public void onSectionEmptinessChanged(int cx, int sy, int cz, boolean isEmpty) {}

            @Override
            public void blockChanged(BlockPos pos) {
                changed.add(pos.immutable());
            }
        }

        private static final class StubServerLevel extends ServerLevel {
            StubChunkCache cache;
            PalettedContainerFactory pcf;

            StubServerLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override
            public ServerChunkCache getChunkSource() {
                return cache;
            }

            @Override
            public PalettedContainerFactory palettedContainerFactory() {
                return pcf;
            }

            @Override
            public ResourceKey<Level> dimension() {
                return Level.OVERWORLD;
            }

            @Override
            public boolean isClientSide() {
                return false;
            }

            @Override
            public int getMinY() {
                return -64;
            }

            @Override
            public int getHeight() {
                return 384;
            }

            @Override
            public boolean isInValidBounds(BlockPos pos) {
                return pos.getY() >= -64 && pos.getY() < 320;
            }

            @Override
            public void addBlockEntityTicker(TickingBlockEntity ticker) {}

            @Override
            public LevelChunk getChunkAt(BlockPos pos) {
                throw new AssertionError("unexpected getChunkAt(" + pos + ")");
            }
        }

        static void run() throws Exception {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();

            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            Field uf = unsafeCls.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

            MappedRegistry<Biome> biomeReg = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
            Biome dummyBiome = (Biome) alloc.invoke(unsafe, Biome.class);
            var plains = biomeReg.register(Biomes.PLAINS, dummyBiome, RegistrationInfo.BUILT_IN);
            biomeReg.freeze();
            PalettedContainerFactory pcf = PalettedContainerFactory.create(biomeReg);

            StubLightEngine light = (StubLightEngine) alloc.invoke(unsafe, StubLightEngine.class);
            StubChunkCache cache = (StubChunkCache) alloc.invoke(unsafe, StubChunkCache.class);
            cache.light = light;
            StubServerLevel lvl = (StubServerLevel) alloc.invoke(unsafe, StubServerLevel.class);
            lvl.cache = cache;
            lvl.pcf = pcf;

            // Create a real promoting LevelChunk (loaded == false, isClientSide == false -> !isInLevel()).
            ChunkPos cp = new ChunkPos(-2, 3);
            ProtoChunk proto = new ProtoChunk(cp, UpgradeData.EMPTY, lvl, pcf, null);
            proto.fillBiomes((bx, by, bz) -> plains);

            // Seed two positions with pending BlockEntity NBT (as copied from ProtoChunk during promotion).
            BlockPos pendingToAir = new BlockPos(-30, -40, 50);
            BlockPos pendingToBarrel = new BlockPos(-29, -40, 50);
            BlockState campfireLit = Blocks.CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, true);
            BlockState campfireUnlit = Blocks.CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, false);
            BlockState barrel = Blocks.BARREL.defaultBlockState();
            BlockState trappedChest = Blocks.TRAPPED_CHEST.defaultBlockState();
            BlockState caveAir = Blocks.CAVE_AIR.defaultBlockState();

            proto.setBlockState(pendingToAir, campfireLit);
            CompoundTag nbt1 = new CompoundTag();
            nbt1.putInt("x", pendingToAir.getX());
            nbt1.putInt("y", pendingToAir.getY());
            nbt1.putInt("z", pendingToAir.getZ());
            nbt1.putString("id", "minecraft:campfire");
            proto.setBlockEntityNbt(nbt1);

            proto.setBlockState(pendingToBarrel, campfireLit);
            CompoundTag nbt2 = new CompoundTag();
            nbt2.putInt("x", pendingToBarrel.getX());
            nbt2.putInt("y", pendingToBarrel.getY());
            nbt2.putInt("z", pendingToBarrel.getZ());
            nbt2.putString("id", "DUMMY");
            proto.setBlockEntityNbt(nbt2);

            LevelChunk promoting = new LevelChunk(lvl, proto, null);
            Field loadedField = LevelChunk.class.getDeclaredField("loaded");
            loadedField.setAccessible(true);
            check(!loadedField.getBoolean(promoting), "promoting LevelChunk has loaded == false (!isInLevel)");
            check(promoting.getBlockEntityNbt(pendingToAir) != null, "pending NBT copied for pendingToAir");
            check(promoting.getBlockEntityNbt(pendingToBarrel) != null, "pending NBT copied for pendingToBarrel");

            Mc264Adapter adapter = (Mc264Adapter) alloc.invoke(unsafe, Mc264Adapter.class);
            Field targetField = Mc264Adapter.class.getDeclaredField("activeChunkGenTarget");
            targetField.setAccessible(true);
            targetField.set(adapter, promoting);

            Method applyWrite = Mc264Adapter.class.getDeclaredMethod(
                "applyServerBlockWrite", ServerLevel.class, int.class, int.class, int.class, BlockState.class);
            applyWrite.setAccessible(true);

            // 1. Overwrite campfire with cave_air -> stale CampfireBlockEntity removed and marked removed.
            BlockPos pAir = new BlockPos(-32, -42, 48);
            applyWrite.invoke(adapter, lvl, pAir.getX(), pAir.getY(), pAir.getZ(), campfireLit);
            BlockEntity cf1 = promoting.getBlockEntities().get(pAir);
            check(cf1 instanceof CampfireBlockEntity, "campfire write inserted CampfireBlockEntity");
            applyWrite.invoke(adapter, lvl, pAir.getX(), pAir.getY(), pAir.getZ(), caveAir);
            check(promoting.getBlockState(pAir) == caveAir, "state updated to cave_air");
            check(promoting.getBlockEntities().get(pAir) == null, "stale CampfireBlockEntity removed on cave_air");
            check(cf1.isRemoved(), "removed CampfireBlockEntity marked isRemoved()");

            // 2. Overwrite campfire with barrel, then trapped_chest -> clean replacement each time.
            BlockPos pSwap = new BlockPos(-31, -42, 48);
            applyWrite.invoke(adapter, lvl, pSwap.getX(), pSwap.getY(), pSwap.getZ(), campfireLit);
            BlockEntity cf2 = promoting.getBlockEntities().get(pSwap);
            check(cf2 instanceof CampfireBlockEntity, "swap: initial CampfireBlockEntity");
            applyWrite.invoke(adapter, lvl, pSwap.getX(), pSwap.getY(), pSwap.getZ(), barrel);
            BlockEntity br = promoting.getBlockEntities().get(pSwap);
            check(cf2.isRemoved(), "swap: old CampfireBlockEntity marked removed");
            check(br instanceof BarrelBlockEntity && !br.isRemoved() && br.isValidBlockState(barrel),
                "swap: BarrelBlockEntity installed and valid");
            applyWrite.invoke(adapter, lvl, pSwap.getX(), pSwap.getY(), pSwap.getZ(), trappedChest);
            BlockEntity tc = promoting.getBlockEntities().get(pSwap);
            check(br.isRemoved(), "swap: old BarrelBlockEntity marked removed");
            check(tc instanceof TrappedChestBlockEntity && !tc.isRemoved() && tc.isValidBlockState(trappedChest),
                "swap: TrappedChestBlockEntity installed and valid");

            // 3. Same-block property change (campfire lit -> unlit) keeps the existing BlockEntity.
            BlockPos pKeep = new BlockPos(-28, -42, 48);
            applyWrite.invoke(adapter, lvl, pKeep.getX(), pKeep.getY(), pKeep.getZ(), campfireLit);
            BlockEntity cfKeep = promoting.getBlockEntities().get(pKeep);
            applyWrite.invoke(adapter, lvl, pKeep.getX(), pKeep.getY(), pKeep.getZ(), campfireUnlit);
            check(promoting.getBlockEntities().get(pKeep) == cfKeep && !cfKeep.isRemoved(),
                "same-block state change preserves BlockEntity instance");
            check(cfKeep.getBlockState() == campfireUnlit, "preserved BlockEntity state updated");

            // 4. Pending BlockEntity NBT is cleared when overwritten with cave_air or barrel.
            applyWrite.invoke(adapter, lvl, pendingToAir.getX(), pendingToAir.getY(), pendingToAir.getZ(), caveAir);
            check(promoting.getBlockEntityNbt(pendingToAir) == null, "pending NBT cleared on cave_air");
            check(promoting.getBlockEntities().get(pendingToAir) == null, "no BE left after pending -> cave_air");

            applyWrite.invoke(adapter, lvl, pendingToBarrel.getX(), pendingToBarrel.getY(), pendingToBarrel.getZ(), barrel);
            check(promoting.getBlockEntityNbt(pendingToBarrel) == null, "pending DUMMY NBT cleared on barrel");
            BlockEntity pbr = promoting.getBlockEntities().get(pendingToBarrel);
            check(pbr instanceof BarrelBlockEntity && !pbr.isRemoved(), "BarrelBlockEntity created after pending -> barrel");

            // 5. applyDeferredWritesToChunk on a promoting LevelChunk also clears stale BlockEntity.
            BlockPos pDef = new BlockPos(-27, -42, 48);
            Class<?> dwCls = Class.forName("com.marrow.mc264.Mc264Adapter$DeferredBlockWrite");
            Constructor<?> dwCtor = dwCls.getDeclaredConstructor(int.class, int.class, int.class, BlockState.class);
            dwCtor.setAccessible(true);
            ArrayDeque<Object> q = new ArrayDeque<>();
            q.addLast(dwCtor.newInstance(pDef.getX(), pDef.getY(), pDef.getZ(), campfireLit));
            q.addLast(dwCtor.newInstance(pDef.getX(), pDef.getY(), pDef.getZ(), caveAir));
            Method applyDeferred = Mc264Adapter.class.getDeclaredMethod(
                "applyDeferredWritesToChunk", ServerLevel.class, LevelChunk.class, ArrayDeque.class, boolean.class);
            applyDeferred.setAccessible(true);
            applyDeferred.invoke(adapter, lvl, promoting, q, false);
            check(promoting.getBlockState(pDef) == caveAir, "deferred: state is cave_air");
            check(promoting.getBlockEntities().get(pDef) == null, "deferred: stale CampfireBlockEntity removed");

            // 6. Mc264StagedChunkGen.updateBlockEntity on a promoting LevelChunk clears stale BlockEntity.
            BlockPos pStaged = new BlockPos(-26, -42, 48);
            applyWrite.invoke(adapter, lvl, pStaged.getX(), pStaged.getY(), pStaged.getZ(), campfireLit);
            BlockEntity cfStaged = promoting.getBlockEntities().get(pStaged);
            check(cfStaged instanceof CampfireBlockEntity, "staged: initial CampfireBlockEntity");
            promoting.getSection(promoting.getSectionIndex(pStaged.getY()))
                .setBlockState(pStaged.getX() & 15, pStaged.getY() & 15, pStaged.getZ() & 15, caveAir, false);
            Method stagedUpdate = Mc264StagedChunkGen.class.getDeclaredMethod(
                "updateBlockEntity", ChunkAccess.class, BlockPos.class, BlockState.class, BlockState.class);
            stagedUpdate.setAccessible(true);
            stagedUpdate.invoke(null, promoting, pStaged, campfireLit, caveAir);
            check(promoting.getBlockEntities().get(pStaged) == null && cfStaged.isRemoved(),
                "staged: stale CampfireBlockEntity removed and marked removed");

            // 7. Every remaining BlockEntity in the promoting chunk matches its block state.
            for (var entry : promoting.getBlockEntities().entrySet()) {
                BlockState cur = promoting.getBlockState(entry.getKey());
                check(entry.getValue().isValidBlockState(cur),
                    "remaining BE valid at " + entry.getKey() + " for " + cur);
            }
        }
    }
}
