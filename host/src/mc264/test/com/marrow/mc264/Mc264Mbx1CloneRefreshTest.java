package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;

/** Verifies selective MBX1 {@code cloneItemHash} refresh on item-component bind (#3595). */
public final class Mc264Mbx1CloneRefreshTest {
    private static int checks;

    private Mc264Mbx1CloneRefreshTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void testRejectsInvalidHeaders() {
        check(Mc264BlockOps.refreshMbx1CloneItemsInPlace(null, null) == null, "null snapshot rejected");
        check(Mc264BlockOps.refreshMbx1CloneItemsInPlace(new byte[0], null) == null, "empty snapshot rejected");
        check(Mc264BlockOps.refreshMbx1CloneItemsInPlace(new byte[39], null) == null, "short snapshot rejected");
        byte[] badMagic = new byte[64];
        badMagic[0] = 1;
        byte[] badMagicCopy = badMagic.clone();
        check(Mc264BlockOps.refreshMbx1CloneItemsInPlace(badMagic, null) == null, "bad magic rejected");
        check(Arrays.equals(badMagic, badMagicCopy), "bad magic not mutated");
    }

    private static void checkRejectedUnchanged(byte[] candidate, String label) {
        byte[] before = candidate.clone();
        check(Mc264BlockOps.refreshMbx1CloneItemsInPlace(candidate, null) == null, label + " rejected");
        check(Arrays.equals(before, candidate), label + " left unmutated");
    }

    private static void testVanillaBootstrapRefresh() {
        check(!Mc264BlockOps.areItemComponentsBound(), "components start unbound");
        check(!Mc264CraftBlockOps.hasAnyStateCloneItems(), "no state clone overrides in vanilla");
        byte[] unbound = Mc264BlockOps.buildMbx1(null, false);
        check(HostCallCodec.hasValidMbx1Header(unbound), "unbound MBX1 valid");

        var worldLookup = VanillaRegistries.createWorldLookup();
        var reloadable = VanillaRegistries.createReloadableLookup(worldLookup);
        for (var pending : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
            pending.apply();
        }
        check(Mc264BlockOps.areItemComponentsBound(), "components are bound after apply");

        byte[] fullBound = Mc264BlockOps.buildMbx1(null, true);
        check(fullBound != null && fullBound.length == unbound.length, "bound MBX1 same length as unbound");

        int bc = HostCallCodec.getLe32(unbound, 12);
        int changedBytes = 0;
        Set<Integer> changedBlocks = new HashSet<>();
        for (int i = 0; i < fullBound.length; i++) {
            if (unbound[i] != fullBound[i]) {
                int rel = i - HostCallCodec.MBX1_HEADER_BYTES;
                int bid = rel / 40;
                int col = rel % 40;
                if (rel < 0 || bid >= bc || col < 16 || col >= 24) {
                    throw new AssertionError("unexpected diff outside cloneItemHash at offset " + i);
                }
                changedBytes++;
                changedBlocks.add(Integer.valueOf(bid));
            }
        }
        check(changedBytes > 0 && !changedBlocks.isEmpty(),
            "binding changes cloneItemHash fields (bytes=" + changedBytes + ", blocks=" + changedBlocks.size() + ")");

        // Happy path: refreshed copy matches full rebuild byte for byte.
        byte[] copy = unbound.clone();
        byte[] refreshed = Mc264BlockOps.refreshMbx1CloneItemsInPlace(copy, null);
        check(refreshed == copy, "returns caller-owned buffer in place");
        check(Arrays.equals(fullBound, refreshed), "refreshed MBX1 matches full bound build byte for byte");

        // Guard checks: header mismatches, flags, clone overrides, truncation, trailing bytes, negative counts.
        byte[] badStates = unbound.clone();
        HostCallCodec.putLe32(badStates, 8, HostCallCodec.getLe32(unbound, 8) - 1);
        checkRejectedUnchanged(badStates, "mismatched stateCount");

        byte[] badBlocks = unbound.clone();
        HostCallCodec.putLe32(badBlocks, 12, bc - 1);
        checkRejectedUnchanged(badBlocks, "mismatched blockCount");

        byte[] badFlags = unbound.clone();
        HostCallCodec.putLe32(badFlags, 32, HostCallCodec.MBX1_FLAG_CLONE_OVERRIDES);
        checkRejectedUnchanged(badFlags, "non-zero header flags");

        byte[] badCc = unbound.clone();
        HostCallCodec.putLe32(badCc, 36, 1);
        checkRejectedUnchanged(badCc, "non-zero clone override count");

        byte[] badPool = unbound.clone();
        HostCallCodec.putLe32(badPool, 28, -1);
        checkRejectedUnchanged(badPool, "negative poolLen");

        byte[] badFluids = unbound.clone();
        HostCallCodec.putLe32(badFluids, 16, HostCallCodec.MBX1_MAX_FLUIDS + 1);
        checkRejectedUnchanged(badFluids, "out-of-range fluidCount");

        byte[] truncated = Arrays.copyOf(unbound, unbound.length - 1);
        checkRejectedUnchanged(truncated, "truncated snapshot");

        byte[] extended = Arrays.copyOf(unbound, unbound.length + 1);
        checkRejectedUnchanged(extended, "extended snapshot");

        System.out.println("[Mc264Mbx1CloneRefreshTest] PASS (" + checks + " checks, len="
            + fullBound.length + ", changedBytes=" + changedBytes + ", changedBlocks=" + changedBlocks.size() + ")");
    }

    public static void main(String[] args) {
        testRejectsInvalidHeaders();
        if (Mc264Mbx1CloneRefreshTest.class.getClassLoader().getResource("org/slf4j/LoggerFactory.class") == null) {
            System.out.println("[Mc264Mbx1CloneRefreshTest] PASS (bootstrap skipped, " + checks + " checks)");
            return;
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        testVanillaBootstrapRefresh();
    }
}