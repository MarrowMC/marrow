package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCallCodec.MbxBlockEntry;
import com.marrow.hostcore.HostCallCodec.MbxCloneOverride;
import com.marrow.hostcore.HostCallCodec.MbxFluidEntry;
import com.marrow.hostcore.HostCallCodec.MbxStateEntry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

/** Verifies per-build {@link MbxStateEntry} reuse and exact MBX1 state-table parity (#3581). */
public final class Mc264Mbx1StateReuseTest {
    private static int checks;

    private Mc264Mbx1StateReuseTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void testCacheTupleEqualityAndCollisions() {
        int known = HostCallCodec.MBX1_STATE_KNOWN;
        int hasFluid = known | HostCallCodec.MBX1_STATE_HAS_FLUID;
        int sourceFluid = hasFluid | HostCallCodec.MBX1_STATE_FLUID_SOURCE;

        MbxStateEntry[] cache = new MbxStateEntry[Mc264BlockOps.MBX1_STATE_CACHE_SLOTS];
        MbxStateEntry a0 = Mc264BlockOps.reuseMbxStateEntry(cache, 10, 0, known, 0);
        MbxStateEntry a1 = Mc264BlockOps.reuseMbxStateEntry(cache, 10, 0, known, 0);
        check(a0 == a1, "identical tuple reuses same instance");

        // Alternating waterlogged and lit variants of the same block coexist without evicting each other.
        MbxStateEntry wet = Mc264BlockOps.reuseMbxStateEntry(cache, 10, 0, sourceFluid, 1);
        MbxStateEntry lit = Mc264BlockOps.reuseMbxStateEntry(cache, 10, 15, known, 0);
        check(wet != a0 && lit != a0 && wet != lit, "distinct variants produce distinct entries");
        check(Mc264BlockOps.reuseMbxStateEntry(cache, 10, 0, known, 0) == a0, "dry unlit stays cached");
        check(Mc264BlockOps.reuseMbxStateEntry(cache, 10, 0, sourceFluid, 1) == wet, "waterlogged stays cached");
        check(Mc264BlockOps.reuseMbxStateEntry(cache, 10, 15, known, 0) == lit, "lit stays cached");

        // Same slot (light + flags), different blockId.
        MbxStateEntry b0 = Mc264BlockOps.reuseMbxStateEntry(cache, 11, 0, known, 0);
        check(b0 != a0 && b0.blockId() == 11, "different blockId is not reused");
        // Reordered blockId back to 10 must return blockId 10, never stale 11.
        MbxStateEntry a2 = Mc264BlockOps.reuseMbxStateEntry(cache, 10, 0, known, 0);
        check(a2.equals(a0) && a2.blockId() == 10, "reordered blockId returns accurate tuple");

        // Same slot (light + flags), different fluidIndex1Based.
        MbxStateEntry wet2 = Mc264BlockOps.reuseMbxStateEntry(cache, 10, 0, sourceFluid, 2);
        check(wet2 != wet && wet2.fluidIndex1Based() == 2, "different fluid index is not reused");

        // Same light, different flags.
        MbxStateEntry flowing = Mc264BlockOps.reuseMbxStateEntry(cache, 10, 0, hasFluid, 1);
        check(flowing != wet2 && flowing.stateFlags() == hasFluid, "different stateFlags is not reused");

        // Same flags, different light.
        MbxStateEntry dim = Mc264BlockOps.reuseMbxStateEntry(cache, 10, 7, known, 0);
        check(dim != a2 && dim.lightEmission() == 7, "different lightEmission is not reused");

        // Values colliding after slot masking still require full field equality.
        MbxStateEntry hiLight = Mc264BlockOps.reuseMbxStateEntry(cache, 10, 16, known, 0);
        check(hiLight.lightEmission() == 16 && hiLight != a2, "masked light collision checks full equality");
        MbxStateEntry hiFlags = Mc264BlockOps.reuseMbxStateEntry(cache, 10, 0, known | 8, 0);
        check(hiFlags.stateFlags() == (known | 8) && hiFlags != a2, "masked flags collision checks full equality");

        // Separate per-build caches are independent.
        MbxStateEntry[] other = new MbxStateEntry[Mc264BlockOps.MBX1_STATE_CACHE_SLOTS];
        MbxStateEntry fresh = Mc264BlockOps.reuseMbxStateEntry(other, 10, 0, known, 0);
        check(fresh != a0 && fresh != a2 && fresh.equals(a0), "per-build cache does not leak across builds");

        // Wire encoding parity including null (unknown) slots, reordered IDs, fluids, and clone overrides.
        int[][] rows = {
            { 0, 0, known, 0 },
            null,
            { 2, 12, known, 0 },
            { 2, 12, sourceFluid, 1 },
            { 2, 12, known, 0 },
            { 1, 12, known, 0 },
            { 2, 12, sourceFluid, 2 },
            { 0, 0, 0, 0 },
            { 2, 12, known, 0 },
        };
        List<MbxStateEntry> uncached = new ArrayList<>(rows.length);
        List<MbxStateEntry> reused = new ArrayList<>(rows.length);
        MbxStateEntry[] wireCache = new MbxStateEntry[Mc264BlockOps.MBX1_STATE_CACHE_SLOTS];
        for (int[] r : rows) {
            if (r == null) {
                uncached.add(null);
                reused.add(null);
            } else {
                uncached.add(new MbxStateEntry(r[0], r[1], r[2], r[3]));
                reused.add(Mc264BlockOps.reuseMbxStateEntry(wireCache, r[0], r[1], r[2], r[3]));
            }
        }
        check(uncached.equals(reused), "reused list equals uncached list");
        List<MbxBlockEntry> blocks = List.of(
            new MbxBlockEntry(1L, 0L, 0L, HostCallCodec.MBX1_HOST_SELF, "A", 0),
            new MbxBlockEntry(2L, 0L, 0L, HostCallCodec.MBX1_HOST_SELF, "B", 0),
            new MbxBlockEntry(3L, 0L, 0L, HostCallCodec.MBX1_HOST_SELF, "C", 0)
        );
        List<MbxFluidEntry> fluids = List.of(new MbxFluidEntry(10L, 11L), new MbxFluidEntry(20L, 21L));
        List<MbxCloneOverride> clones = List.of(new MbxCloneOverride(3, 99L), new MbxCloneOverride(8, 123L));
        byte[] encUncached = HostCallCodec.encodeMbx1(blocks, uncached, fluids, List.of(), List.of(), clones);
        byte[] encReused = HostCallCodec.encodeMbx1(blocks, reused, fluids, List.of(), List.of(), clones);
        check(Arrays.equals(encUncached, encReused), "encoded MBX1 bytes match with nulls, fluids, and clone overrides");
    }

    private static void verifyVanillaStateTable(byte[] mbx, String label) {
        check(HostCallCodec.hasValidMbx1Header(mbx), label + ": valid MBX1 header");
        int sc = HostCallCodec.getLe32(mbx, 8);
        int bc = HostCallCodec.getLe32(mbx, 12);
        check(sc == Block.BLOCK_STATE_REGISTRY.size(), label + ": state count matches registry");
        check(bc == BuiltInRegistries.BLOCK.size(), label + ": block count matches registry");

        IdentityHashMap<Fluid, Integer> fluidIdx = new IdentityHashMap<>();
        int nextFluid = 0;
        int base = HostCallCodec.MBX1_HEADER_BYTES + bc * 40;
        MbxStateEntry[] cache = new MbxStateEntry[Mc264BlockOps.MBX1_STATE_CACHE_SLOTS];
        Set<MbxStateEntry> distinct = Collections.newSetFromMap(new IdentityHashMap<>());
        int knownCount = 0;

        for (int sid = 0; sid < sc; sid++) {
            int off = base + sid * 8;
            int gotBid = HostCallCodec.getLe32(mbx, off);
            int gotLight = mbx[off + 4] & 0xFF;
            int gotFlags = mbx[off + 5] & 0xFF;
            int gotFluid = HostCallCodec.getLe16(mbx, off + 6);

            BlockState st = Block.BLOCK_STATE_REGISTRY.byId(sid);
            if (st == null) {
                if (gotBid != 0 || gotLight != 0 || gotFlags != 0 || gotFluid != 0) {
                    throw new AssertionError(label + ": null state " + sid + " was not zeroed");
                }
                continue;
            }
            int wantBid = BuiltInRegistries.BLOCK.getId(st.getBlock());
            int wantFlags = HostCallCodec.MBX1_STATE_KNOWN;
            int wantFluid = 0;
            FluidState fs = st.getFluidState();
            if (fs != null && !fs.isEmpty()) {
                wantFlags |= HostCallCodec.MBX1_STATE_HAS_FLUID;
                if (fs.isSource()) {
                    wantFlags |= HostCallCodec.MBX1_STATE_FLUID_SOURCE;
                }
                Fluid fl = fs.getType();
                if (fl != null && fl != Fluids.EMPTY) {
                    Integer idx = fluidIdx.get(fl);
                    if (idx == null && nextFluid < HostCallCodec.MBX1_MAX_FLUIDS) {
                        idx = Integer.valueOf(++nextFluid);
                        fluidIdx.put(fl, idx);
                    }
                    if (idx != null) {
                        wantFluid = idx.intValue();
                    }
                }
            }
            int wantLight = Math.clamp(st.getLightEmission(), 0, 15);
            if (gotBid != wantBid || gotLight != wantLight || gotFlags != wantFlags || gotFluid != wantFluid) {
                throw new AssertionError(label + ": mismatch at sid=" + sid
                    + " got=(" + gotBid + "," + gotLight + "," + gotFlags + "," + gotFluid + ")"
                    + " want=(" + wantBid + "," + wantLight + "," + wantFlags + "," + wantFluid + ")");
            }
            knownCount++;
            distinct.add(Mc264BlockOps.reuseMbxStateEntry(cache, wantBid, wantLight, wantFlags, wantFluid));
        }
        check(knownCount == sc && distinct.size() < knownCount / 10,
            label + ": vanilla state reuse cuts unique records sharply (" + distinct.size() + " / " + knownCount + ")");
    }

    public static void main(String[] args) {
        testCacheTupleEqualityAndCollisions();
        if (Mc264Mbx1StateReuseTest.class.getClassLoader().getResource("org/slf4j/LoggerFactory.class") == null) {
            System.out.println("[Mc264Mbx1StateReuseTest] PASS (bootstrap skipped, " + checks + " checks)");
            return;
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        byte[] unbound1 = Mc264BlockOps.buildMbx1(null, false);
        byte[] unbound2 = Mc264BlockOps.buildMbx1(null, false);
        check(Arrays.equals(unbound1, unbound2), "unbound MBX1 is deterministic across builds");
        verifyVanillaStateTable(unbound1, "unbound");

        var worldLookup = VanillaRegistries.createWorldLookup();
        var reloadable = VanillaRegistries.createReloadableLookup(worldLookup);
        for (var pending : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
            pending.apply();
        }
        byte[] bound = Mc264BlockOps.buildMbx1(null, true);
        verifyVanillaStateTable(bound, "bound");

        int sc = HostCallCodec.getLe32(unbound1, 8);
        int bc = HostCallCodec.getLe32(unbound1, 12);
        int begin = HostCallCodec.MBX1_HEADER_BYTES + bc * 40;
        int end = begin + sc * 8;
        check(Arrays.equals(unbound1, begin, end, bound, begin, end),
            "unbound and bound MBX1 share identical state-table bytes");

        System.out.println("[Mc264Mbx1StateReuseTest] PASS (" + checks + " checks, states=" + sc + ")");
    }
}