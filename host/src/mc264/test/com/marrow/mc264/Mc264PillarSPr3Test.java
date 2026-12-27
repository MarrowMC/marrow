package com.marrow.mc264;

import com.marrow.hostcore.EntityBase;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.VirtualPackV2;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.Lifecycle;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.MobSpawnSettings;

/**
 * Unit tests for Pillar S PR 3: {@code ENT_BASE_BOAT/CHEST_BOAT/ZOMBIE}, {@code PART_FLAG_COLORED},
 * {@code MEXT} {@code MSPN}/{@code MZMB}/{@code MBX2} parsing, {@link Mc264Boats}, and
 * {@link Mc264BlockPolish} (rainbow beacon beam, 3-band SWAMP grass, hidden biomes, registry aliases).
 */
public final class Mc264PillarSPr3Test {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static int checks;

    private Mc264PillarSPr3Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("[Mc264PillarSPr3Test] FAIL: " + msg);
    }

    private static void checkEq(long exp, long got, String msg) {
        check(exp == got, msg + ": expected " + exp + " got " + got);
    }

    private static boolean hasRuntimeDeps() {
        ClassLoader cl = Mc264PillarSPr3Test.class.getClassLoader();
        for (String r : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(r) == null) return false;
        }
        return true;
    }

    public static void main(String[] args) {
        testConstantsAndMextParse();
        if (hasRuntimeDeps()) {
            BootstrapRunner.runAll();
            System.out.println("[Mc264PillarSPr3Test] PASS (" + checks + " checks, with Bootstrap)");
        } else {
            System.out.println("[Mc264PillarSPr3Test] PASS (" + checks + " compile-cp checks; Bootstrap skipped)");
        }
    }

    private static void testConstantsAndMextParse() {
        checkEq(5, EntityBase.KIND_BOAT, "KIND_BOAT");
        checkEq(6, EntityBase.KIND_CHEST_BOAT, "KIND_CHEST_BOAT");
        checkEq(7, EntityBase.KIND_ZOMBIE, "KIND_ZOMBIE");
        checkEq(10, EntityBase.KIND_MAX, "KIND_MAX");
        checkEq(1 << 6, EntityBase.FLAG_RAFT, "FLAG_RAFT");
        checkEq(EntityBase.FLAG_RAFT, EntityBase.BOAT_FLAG_RAFT, "BOAT_FLAG_RAFT alias");
        checkEq(0x7F, EntityBase.FLAGS_MASK, "EntityBase.FLAGS_MASK");
        checkEq(1 << 11, McntDefs.PART_FLAG_COLORED, "PART_FLAG_COLORED");
        testMenbRaftAndFlags();
        checkEq(0x4E50_534D, McntExtDir.MSPN_MAGIC, "MSPN_MAGIC");
        checkEq(0x424D_5A4D, McntExtDir.MZMB_MAGIC, "MZMB_MAGIC");
        checkEq(0x3258_424D, McntExtDir.MBX2_MAGIC, "MBX2_MAGIC");

        // Build MCNT with string pool + MBX2 + MZMB + MSPN (sorted by tag_magic: MBX2 < MZMB < MSPN).
        byte[] pool = "ru:baobabru:tex.png".getBytes(StandardCharsets.UTF_8);
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mbx2Off = (poolOff + pool.length + 7) & ~7;
        int mbx2Len = 16 + McntExtDir.STRIDE_BLOCK_EXT2;
        int mzmbOff = (mbx2Off + mbx2Len + 7) & ~7;
        int mzmbLen = 16 + McntExtDir.STRIDE_ZOMBIE_DEF;
        int mspnOff = (mzmbOff + mzmbLen + 7) & ~7;
        int mspnLen = 16 + McntExtDir.STRIDE_SPAWN_PLACEMENT;
        int mextOff = (mspnOff + mspnLen + 7) & ~7;
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + 3 * McntExtDir.MEXT_ENTRY_BYTES;

        byte[] raw = new byte[total];
        System.arraycopy(pool, 0, raw, poolOff, pool.length);
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, pool.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);

        long bh = Xxh64.hash("ru:dorcel");
        long eh = Xxh64.hash("ru:ashen");

        bb.putInt(mbx2Off, McntExtDir.MBX2_MAGIC);
        bb.putInt(mbx2Off + 4, 1);
        bb.putInt(mbx2Off + 8, McntExtDir.STRIDE_BLOCK_EXT2);
        bb.putInt(mbx2Off + 12, McntExtDir.MBX2_VERSION);
        bb.putLong(mbx2Off + 16, bh);
        bb.putInt(mbx2Off + 24, McntExtDir.MBX2_BEACON_BEAM_RAINBOW);
        bb.putInt(mbx2Off + 28, 0);
        bb.putFloat(mbx2Off + 32, 0.5f);
        bb.putFloat(mbx2Off + 36, 0.8f);
        bb.putFloat(mbx2Off + 40, 0.75f);
        bb.putInt(mbx2Off + 44, 0);
        bb.putInt(mbx2Off + 48, 9);
        bb.putInt(mbx2Off + 52, 0);
        bb.putLong(mbx2Off + 56, 0x1234L);

        bb.putInt(mzmbOff, McntExtDir.MZMB_MAGIC);
        bb.putInt(mzmbOff + 4, 1);
        bb.putInt(mzmbOff + 8, McntExtDir.STRIDE_ZOMBIE_DEF);
        bb.putInt(mzmbOff + 12, McntExtDir.MZMB_VERSION);
        bb.putLong(mzmbOff + 16, eh);
        bb.putInt(mzmbOff + 24, 9);
        bb.putInt(mzmbOff + 28, 10);
        bb.put(mzmbOff + 40, (byte) 7);
        bb.put(mzmbOff + 41, (byte) McntExtDir.ZOMBIE_SOUND_HUSK);

        bb.putInt(mspnOff, McntExtDir.MSPN_MAGIC);
        bb.putInt(mspnOff + 4, 1);
        bb.putInt(mspnOff + 8, McntExtDir.STRIDE_SPAWN_PLACEMENT);
        bb.putInt(mspnOff + 12, McntExtDir.MSPN_VERSION);
        bb.putLong(mspnOff + 16, eh);
        bb.put(mspnOff + 24, (byte) McntExtDir.SPAWN_PLACE_ON_GROUND);
        bb.put(mspnOff + 25, (byte) McntExtDir.SPAWN_HM_MOTION_BLOCKING_NO_LEAVES);
        bb.put(mspnOff + 26, (byte) McntExtDir.SPAWN_PRED_MONSTER);

        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 3);
        int[] tags = { McntExtDir.MBX2_MAGIC, McntExtDir.MZMB_MAGIC, McntExtDir.MSPN_MAGIC };
        int[] offs = { mbx2Off, mzmbOff, mspnOff };
        int[] lens = { mbx2Len, mzmbLen, mspnLen };
        for (int i = 0; i < 3; i++) {
            int eo = mextOff + 16 + i * 16;
            bb.putInt(eo, tags[i]);
            bb.putInt(eo + 4, offs[i]);
            bb.putInt(eo + 8, lens[i]);
            bb.putShort(eo + 12, (short) 1);
            bb.putShort(eo + 14, (short) 0);
        }

        McntExtDir.Parsed p = McntExtDir.parse(raw);
        checkEq(1, p.blockExt2().length, "MBX2 count");
        check("ru:baobab".equals(p.blockExt2()[0].soundSetId()), "MBX2 soundSetId");
        check(p.blockExt2()[0].beaconBeamRainbow(), "MBX2 rainbow");
        check(p.blockExt2()[0].speedFactor() == 0.5f, "MBX2 speedFactor");
        checkEq(0x1234L, p.blockExt2()[0].grazeRevertHash(), "MBX2 grazeRevertHash");
        checkEq(1, p.zombies().length, "MZMB count");
        check("ru:tex.png".equals(p.zombies()[0].texture()), "MZMB texture");
        checkEq(McntExtDir.ZOMBIE_SOUND_HUSK, p.zombies()[0].soundPreset(), "MZMB sound");
        checkEq(1, p.spawnPlacements().length, "MSPN count");
        checkEq(McntExtDir.SPAWN_PRED_MONSTER, p.spawnPlacements()[0].predicate(), "MSPN pred");

        // Reject invalid MBX2 speed_factor > 16.
        bb.putFloat(mbx2Off + 32, 99.0f);
        boolean rejected = false;
        try { McntExtDir.parse(raw); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "MBX2 rejects speed_factor > 16");
    }

    private static byte[] buildBoatMenbMcnt(String idStr, int entFlags, int kind, int baseFlags, long dropHash) {
        byte[] id = idStr.getBytes(StandardCharsets.UTF_8);
        int entOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolOff = entOff + McntDefs.STRIDE_ENTITY;
        int menbOff = (poolOff + id.length + 7) & ~7;
        int total = menbOff + EntityBase.HEADER_BYTES + EntityBase.ENTRY_STRIDE;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, EntityBase.CONTENT_FLAG_ENTITY_BASES);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, id.length);
        int dir = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_ENTITY * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        bb.putInt(dir, entOff);
        bb.putInt(dir + 4, 1);
        bb.putInt(dir + 8, McntDefs.STRIDE_ENTITY);
        bb.putInt(EntityBase.MCNT_MENB_DIR_EXT_OFF, menbOff);

        bb.putLong(entOff, Xxh64.hash(idStr));
        bb.putInt(entOff + 8, 0);
        bb.putInt(entOff + 12, id.length);
        bb.putFloat(entOff + 16, 1.375f);
        bb.putFloat(entOff + 20, 0.5625f);
        bb.putInt(entOff + 48, entFlags);
        System.arraycopy(id, 0, raw, poolOff, id.length);

        bb.putInt(menbOff, EntityBase.MAGIC);
        bb.putShort(menbOff + 4, (short) EntityBase.VERSION);
        bb.putShort(menbOff + 6, (short) EntityBase.ENTRY_STRIDE);
        bb.putInt(menbOff + 8, 1);
        int rec = menbOff + EntityBase.HEADER_BYTES;
        bb.putInt(rec, 0);
        raw[rec + 4] = (byte) kind;
        raw[rec + 6] = (byte) baseFlags;
        bb.putFloat(rec + 16, 1.0f);
        bb.putLong(rec + 24, dropHash);
        return raw;
    }

    private static void testMenbRaftAndFlags() {
        long dh = Xxh64.hash("bb:blazing_bamboo_raft");
        McntDefs.EntityDef[] raft = McntDefs.parseEntities(
            buildBoatMenbMcnt("bb:blazing_bamboo_raft", McntDefs.ENT_FIRE_IMMUNE,
                EntityBase.KIND_BOAT, EntityBase.BOAT_FLAG_RAFT, dh));
        check(raft[0].base.isBoat() && raft[0].base.isRaft() && !raft[0].base.isChestBoat(), "i1415: raft decoded");
        check((raft[0].flags & McntDefs.ENT_FIRE_IMMUNE) != 0, "i1415: ENT_FIRE_IMMUNE preserved");

        McntDefs.EntityDef[] craft = McntDefs.parseEntities(
            buildBoatMenbMcnt("bb:blazing_bamboo_chest_raft", 0,
                EntityBase.KIND_CHEST_BOAT, EntityBase.BOAT_FLAG_RAFT, dh));
        check(craft[0].base.isChestBoat() && craft[0].base.isRaft(), "i1415: chest raft decoded");

        McntDefs.EntityDef[] boat = McntDefs.parseEntities(
            buildBoatMenbMcnt("bb:plain_boat", 0, EntityBase.KIND_BOAT, 0, dh));
        check(boat[0].base.isBoat() && !boat[0].base.isRaft(), "i1415: v0.3.15 boat not raft");

        for (byte[] bad : List.of(
            buildBoatMenbMcnt("bb:bad1", 0, EntityBase.KIND_BOAT, 0x80, dh),
            buildBoatMenbMcnt("bb:bad2", 0, EntityBase.KIND_THROWN_ITEM, EntityBase.BOAT_FLAG_RAFT, dh),
            buildBoatMenbMcnt("bb:bad3", 0, EntityBase.KIND_ZOMBIE, EntityBase.BOAT_FLAG_RAFT, 0L),
            buildBoatMenbMcnt("bb:bad4", 0, EntityBase.KIND_BOAT, EntityBase.BOAT_FLAG_RAFT, 0L)
        )) {
            boolean threw = false;
            try { McntDefs.parseEntities(bad); } catch (IllegalArgumentException expected) { threw = true; }
            check(threw, "i1415: MENB rejects invalid raft/unknown flag");
        }
    }

    private static final class BootstrapRunner {
        private BootstrapRunner() {}

        static void runAll() {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            try {
                check(Mc264Boats.spawnHandlesReady(), "SpawnPlacements MethodHandles resolved");
                check("ru:textures/entity/boat/baobab.png".equals(
                    Mc264Boats.boatTextureFor(Identifier.parse("ru:baobab_boat"), false).toString()), "boat texture path");
                check("ru:textures/entity/chest_boat/baobab.png".equals(
                    Mc264Boats.boatTextureFor(Identifier.parse("ru:baobab_chest_boat"), true).toString()), "chest boat texture path");
                check("bb:textures/entity/boat/blazing_bamboo.png".equals(
                    Mc264Boats.boatTextureFor(Identifier.parse("bb:blazing_bamboo_raft"), false, true).toString()),
                    "i1415: raft texture path");
                check("bb:textures/entity/chest_boat/blazing_bamboo.png".equals(
                    Mc264Boats.boatTextureFor(Identifier.parse("bb:blazing_bamboo_chest_raft"), true, true).toString()),
                    "i1415: chest raft texture path");
                check("bb:textures/entity/boat/foo_raft.png".equals(
                    Mc264Boats.boatTextureFor(Identifier.parse("bb:foo_raft"), false, false).toString()),
                    "i1415: non-raft keeps _raft suffix");

                // Issue #1415: buildBoatType for all 4 (chest, raft) x fireImmune combinations + entity class + model.
                net.minecraft.world.level.Level stubLvl = allocStubLevel();
                long dh = Xxh64.hash("minecraft:bamboo_raft");
                withIntrusiveEntityHolders(() -> {
                    for (boolean raft : new boolean[] { false, true }) {
                        for (boolean chest : new boolean[] { false, true }) {
                            for (boolean fire : new boolean[] { false, true }) {
                                String idStr = "bb:t_" + (raft ? "r" : "b") + (chest ? "c" : "n") + (fire ? "f" : "p");
                                int kind = chest ? EntityBase.KIND_CHEST_BOAT : EntityBase.KIND_BOAT;
                                int bf = raft ? EntityBase.BOAT_FLAG_RAFT : 0;
                                int ef = fire ? McntDefs.ENT_FIRE_IMMUNE : 0;
                                McntDefs.EntityDef ed = McntDefs.parseEntities(buildBoatMenbMcnt(idStr, ef, kind, bf, dh))[0];
                                var key = ResourceKey.create(Registries.ENTITY_TYPE, Identifier.parse(idStr));
                                var et = Mc264Boats.buildBoatType(ed, key);
                                check(et.fireImmune() == fire, "i1415: fireImmune " + idStr);
                                check(et.getWidth() == 1.375f && et.getHeight() == 0.5625f
                                    && et.getDimensions().eyeHeight() == 0.5625f, "i1415: dims " + idStr);
                                var inst = et.create(stubLvl, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
                                Class<?> want = raft
                                    ? (chest ? net.minecraft.world.entity.vehicle.boat.ChestRaft.class
                                             : net.minecraft.world.entity.vehicle.boat.Raft.class)
                                    : (chest ? net.minecraft.world.entity.vehicle.boat.ChestBoat.class
                                             : net.minecraft.world.entity.vehicle.boat.Boat.class);
                                check(inst != null && inst.getClass() == want, "i1415: class " + idStr);
                                check(inst.fireImmune() == fire, "i1415: instance fireImmune " + idStr);
                            }
                            var model = Mc264BoatsClient.createBoatOrRaftModel(chest, raft);
                            if (raft) {
                                check(model instanceof net.minecraft.client.model.object.boat.RaftModel,
                                    "i1415: RaftModel chest=" + chest);
                            } else {
                                check(model instanceof net.minecraft.client.model.object.boat.BoatModel,
                                    "i1415: BoatModel chest=" + chest);
                            }
                        }
                    }
                });

                // MarrowColorParticleType -> ColorParticleOption.
                Mc264BiomeClimate.MarrowColorParticleType ct = new Mc264BiomeClimate.MarrowColorParticleType(false);
                ParticleOptions opts = Mc264Adapter.toParticleOptions(ct, 0xFF0080C0); // RGBA
                check(opts instanceof ColorParticleOption, "toParticleOptions returns ColorParticleOption");
                ColorParticleOption cpo = (ColorParticleOption) opts;
                check(cpo.getRed() > 0.99f && cpo.getGreen() < 0.01f, "ColorParticleOption RGB mapped");

                // Rainbow beacon beam changes over gameTime.
                int b0 = Mc264BlockPolish.rainbowBeamArgb(0L, 0, 64, 0);
                int b1 = Mc264BlockPolish.rainbowBeamArgb(80L, 0, 64, 0);
                check(b0 != b1 && (b0 & 0xFF00_0000) == 0xFF00_0000, "rainbow beacon beam shifts with gameTime");

                // 3-band SWAMP grass color.
                checkEq(0xFF4C_763C, Mc264BlockPolish.swampThreeBandColor(-0.2, 0x7DBF61), "swamp low band");
                checkEq(0xFF7D_BF61, Mc264BlockPolish.swampThreeBandColor(0.0, 0x7DBF61), "swamp mid override band");
                checkEq(0xFF6A_7039, Mc264BlockPolish.swampThreeBandColor(0.2, 0x7DBF61), "swamp high band");

                // Hidden biomes & registry aliases (including chain flattening, cycle drop, and minecraft: guard).
                VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
                mountSingle(vp, 0, "data/ru/marrow_worldgen/hidden_biomes.json",
                    "{\"biomes\":[\"ru:removed_old\"]}");
                mountSingle(vp, 1, "data/ru/marrow_worldgen/registry_aliases.json", """
                    {
                      "item": {
                        "ru:mauve_planks": "ru:wisteria_planks",
                        "ru:old_mauve": "ru:mauve_planks",
                        "ru:cyc_a": "ru:cyc_b",
                        "ru:cyc_b": "ru:cyc_a",
                        "minecraft:stone": "minecraft:dirt"
                      }
                    }
                    """);
                Set<Identifier> hidden = Mc264BlockPolish.loadHiddenBiomes(vp);
                check(hidden.contains(Identifier.parse("ru:removed_old")), "hidden_biomes loaded");

                MappedRegistry<Biome> biomeReg = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
                Biome dummy = new Biome.BiomeBuilder()
                    .hasPrecipitation(false).temperature(0.5f).downfall(0.5f)
                    .specialEffects(new BiomeSpecialEffects.Builder().waterColor(0x3F76E4).build())
                    .mobSpawnSettings(MobSpawnSettings.EMPTY)
                    .generationSettings(BiomeGenerationSettings.EMPTY).build();
                Biome dummy2 = new Biome.BiomeBuilder()
                    .hasPrecipitation(false).temperature(0.6f).downfall(0.4f)
                    .specialEffects(new BiomeSpecialEffects.Builder().waterColor(0x3F76E4).build())
                    .mobSpawnSettings(MobSpawnSettings.EMPTY)
                    .generationSettings(BiomeGenerationSettings.EMPTY).build();
                biomeReg.register(ResourceKey.create(Registries.BIOME, Identifier.parse("ru:active")), dummy, RegistrationInfo.BUILT_IN);
                biomeReg.register(ResourceKey.create(Registries.BIOME, Identifier.parse("ru:removed_old")), dummy2, RegistrationInfo.BUILT_IN);
                biomeReg.freeze();
                List<Holder.Reference<Biome>> shown = Mc264BlockPolish.filterBuffetBiomes(biomeReg, vp).toList();
                checkEq(1, shown.size(), "buffet list hides removed_old");
                check("ru:active".equals(shown.get(0).key().identifier().toString()), "buffet keeps active");

                Mc264BlockPolish.loadRegistryAliases(vp, null);
                Identifier itemReg = Registries.ITEM.identifier();
                check(Identifier.parse("ru:wisteria_planks").equals(
                    Mc264BlockPolish.resolveAlias(itemReg, Identifier.parse("ru:mauve_planks"))), "direct alias");
                check(Identifier.parse("ru:wisteria_planks").equals(
                    Mc264BlockPolish.resolveAlias(itemReg, Identifier.parse("ru:old_mauve"))), "2-hop alias flattened");
                check(Mc264BlockPolish.resolveAlias(itemReg, Identifier.parse("ru:cyc_a")) == null, "cycle alias dropped");
                check(Mc264BlockPolish.resolveAlias(itemReg, Identifier.parse("minecraft:stone")) == null, "minecraft: alias blocked");
            } finally {
                Mc264Boats.reset();
                Mc264BlockPolish.reset();
            }
        }

        private static void withIntrusiveEntityHolders(Runnable body) {
            try {
                var reg = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE;
                var ff = MappedRegistry.class.getDeclaredField("frozen");
                ff.setAccessible(true);
                boolean prevFrozen = ff.getBoolean(reg);
                var f = MappedRegistry.class.getDeclaredField("unregisteredIntrusiveHolders");
                f.setAccessible(true);
                Object prev = f.get(reg);
                ff.setBoolean(reg, false);
                f.set(reg, new java.util.IdentityHashMap<>());
                try {
                    body.run();
                } finally {
                    f.set(reg, prev);
                    ff.setBoolean(reg, prevFrozen);
                }
            } catch (ReflectiveOperationException e) {
                throw new AssertionError("withIntrusiveEntityHolders failed", e);
            }
        }

        private static net.minecraft.world.level.Level allocStubLevel() {
            try {
                Class<?> uc = Class.forName("sun.misc.Unsafe");
                var uf = uc.getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                Object u = uf.get(null);
                var lvl = (net.minecraft.world.level.Level) uc.getMethod("allocateInstance", Class.class)
                    .invoke(u, net.minecraft.client.multiplayer.ClientLevel.class);
                var f = net.minecraft.world.level.Level.class.getDeclaredField("isClientSide");
                f.setAccessible(true);
                f.setBoolean(lvl, true);
                var cpl = uc.getMethod("allocateInstance", Class.class)
                    .invoke(u, net.minecraft.client.multiplayer.ClientPacketListener.class);
                var ef = net.minecraft.client.multiplayer.ClientPacketListener.class.getDeclaredField("enabledFeatures");
                ef.setAccessible(true);
                ef.set(cpl, net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS);
                var cf = net.minecraft.client.multiplayer.ClientLevel.class.getDeclaredField("connection");
                cf.setAccessible(true);
                cf.set(lvl, cpl);
                return lvl;
            } catch (ReflectiveOperationException e) {
                throw new AssertionError("allocStubLevel failed", e);
            }
        }

        private static void mountSingle(VirtualPackV2 vp, int slot, String path, String content) {
            byte[] p = path.getBytes(StandardCharsets.UTF_8);
            byte[] d = content.getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream arena = new ByteArrayOutputStream();
            arena.write(p, 0, p.length);
            arena.write(d, 0, d.length);
            while ((arena.size() & 63) != 0) arena.write(0);
            byte[] vfs = new byte[VirtualPackV2.ASSET_ENTRY_STRIDE];
            ByteBuffer bb = ByteBuffer.wrap(vfs).order(ByteOrder.LITTLE_ENDIAN);
            bb.putLong(0, Xxh64.hash(p, 0, p.length, 0L));
            bb.putInt(8, 0);
            bb.putInt(12, p.length);
            bb.putLong(16, p.length);
            bb.putInt(24, d.length);
            bb.putInt(28, 0);
            vp.mountSlot(slot, vfs, arena.toByteArray());
        }
    }
}