package com.marrow.mc264;

import com.marrow.hostcore.WorldMetaCodec;
import com.marrow.hostcore.Xxh64;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRuleTypeVisitor;
import net.minecraft.world.level.gamerules.GameRules;

/** Unit tests for {@link Mc264PlayerOps} cached game-rule descriptor sync (#3760). */
public final class Mc264GameRuleSyncTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static long referenceDigest(GameRules rules) {
        ArrayList<long[]> rows = new ArrayList<>();
        rules.visitGameRuleTypes(new GameRuleTypeVisitor() {
            @Override
            public void visitBoolean(GameRule<Boolean> rule) {
                Identifier id = rule.getIdentifier();
                if (id == null) return;
                rows.add(new long[] {
                    Xxh64.hash(id.toString()),
                    Boolean.TRUE.equals(rules.get(rule)) ? 1L : 0L,
                    WorldMetaCodec.GAME_RULE_KIND_BOOL
                });
            }

            @Override
            public void visitInteger(GameRule<Integer> rule) {
                Identifier id = rule.getIdentifier();
                if (id == null) return;
                Integer v = rules.get(rule);
                rows.add(new long[] {
                    Xxh64.hash(id.toString()),
                    v != null ? v.intValue() : 0L,
                    WorldMetaCodec.GAME_RULE_KIND_INT
                });
            }
        });
        long digest = 0x9E37_79B9_7F4A_7C15L ^ rows.size();
        for (long[] r : rows) {
            long mix = r[0] ^ (Integer.toUnsignedLong((int) r[1]) * 0xBF58_476D_1CE4_E5B9L) ^ (r[2] << 56);
            digest = Long.rotateLeft(digest ^ mix, 27) * 0x94D0_49BB_1331_11EBL + 0x52DCE729L;
        }
        return digest;
    }

    public static void main(String[] args) {
        // Pure digest and cache-key checks (always run on 18-JAR compile-only CP).
        check(Mc264PlayerOps.computeGameRulesDigest(new long[0], new byte[0], new int[0], 0)
            == 0x9E37_79B9_7F4A_7C15L, "empty digest");
        long d1 = Mc264PlayerOps.computeGameRulesDigest(
            new long[] { 10L, 20L },
            new byte[] { (byte) WorldMetaCodec.GAME_RULE_KIND_BOOL, (byte) WorldMetaCodec.GAME_RULE_KIND_INT },
            new int[] { 1, -5 }, 2);
        long d2 = Mc264PlayerOps.computeGameRulesDigest(
            new long[] { 20L, 10L },
            new byte[] { (byte) WorldMetaCodec.GAME_RULE_KIND_INT, (byte) WorldMetaCodec.GAME_RULE_KIND_BOOL },
            new int[] { -5, 1 }, 2);
        check(d1 != d2, "digest is order-sensitive");
        long d3 = Mc264PlayerOps.computeGameRulesDigest(
            new long[] { 10L, 20L },
            new byte[] { (byte) WorldMetaCodec.GAME_RULE_KIND_BOOL, (byte) WorldMetaCodec.GAME_RULE_KIND_INT },
            new int[] { 0, -5 }, 2);
        check(d1 != d3, "digest detects bool change");

        var dummy = new Mc264PlayerOps.CachedGameRules(null, 58, 3, new GameRule<?>[0], new long[0], new byte[0]);
        check(dummy.matches(null, 58, 3), "matches identical key");
        check(!dummy.matches(null, 59, 3), "invalidates on registrySize change");
        check(!dummy.matches(null, 58, 4), "invalidates on registryGen change");

        if (Mc264GameRuleSyncTest.class.getClassLoader().getResource("org/slf4j/Logger.class") == null
            || Mc264GameRuleSyncTest.class.getClassLoader().getResource("com/mojang/util/UndashedUuid.class") == null) {
            System.out.println("[Mc264GameRuleSyncTest] SKIP live GameRules checks on compile-only CP");
            System.out.println("[Mc264GameRuleSyncTest] PASS (" + checks + " checks)");
            return;
        }

        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        int regSize = BuiltInRegistries.GAME_RULE.size();
        byte[] buf = new byte[WorldMetaCodec.GAME_RULES_SET_HEADER_BYTES
            + WorldMetaCodec.GAME_RULES_MAX_BATCH * WorldMetaCodec.GAME_RULE_ENTRY_BYTES];

        // Empty, single-rule, and full default GameRules digest parity + live mutations.
        GameRules empty = new GameRules(List.of());
        GameRules single = new GameRules(List.of(GameRules.KEEP_INVENTORY));
        GameRules full = new GameRules(FeatureFlags.DEFAULT_FLAGS);
        var cEmpty = Mc264PlayerOps.describeGameRules(empty, regSize, 0);
        var cSingle = Mc264PlayerOps.describeGameRules(single, regSize, 0);
        var cFull = Mc264PlayerOps.describeGameRules(full, regSize, 0);
        check(cEmpty.rules.length == 0 && cEmpty.sampleAndDigest(empty) == referenceDigest(empty), "empty parity");
        check(cSingle.rules.length == 1 && cSingle.sampleAndDigest(single) == referenceDigest(single), "single parity");
        check(cFull.rules.length > 10 && cFull.sampleAndDigest(full) == referenceDigest(full), "full parity");
        check(!cFull.matches(new GameRules(FeatureFlags.DEFAULT_FLAGS), regSize, 0), "invalidates on replaced instance");

        Mc264PlayerOps ops = new Mc264PlayerOps(null);
        int[] published = new int[1];
        boolean[] failNext = new boolean[1];
        Mc264PlayerOps.MetaRecordSink sink = (_, _, _) -> {
            published[0]++;
            if (failNext[0]) {
                failNext[0] = false;
                return false;
            }
            return true;
        };

        // Initial publish across 3 dims sharing the same GameRules + 1 empty dim.
        ops.syncGameRules(full, 0, buf, regSize, sink);
        int perFull = published[0];
        check(perFull >= 1, "dim 0 initial publish");
        ops.syncGameRules(full, -1, buf, regSize, sink);
        ops.syncGameRules(full, 1, buf, regSize, sink);
        ops.syncGameRules(empty, 2, buf, regSize, sink);
        check(published[0] == perFull * 3 + 1, "all 4 dims published initially");
        check(ops.cachedGameRuleDimCountForTest() == 4, "4 cached dims");

        // Unchanged ticks emit zero records.
        int beforeIdle = published[0];
        for (int t = 0; t < 5; t++) {
            ops.syncGameRules(full, 0, buf, regSize, sink);
            ops.syncGameRules(full, -1, buf, regSize, sink);
            ops.syncGameRules(full, 1, buf, regSize, sink);
            ops.syncGameRules(empty, 2, buf, regSize, sink);
        }
        check(published[0] == beforeIdle, "unchanged ticks publish nothing");

        // Boolean change detected + failed batch retries on next tick.
        full.set(GameRules.KEEP_INVENTORY, !full.get(GameRules.KEEP_INVENTORY), null);
        check(cFull.sampleAndDigest(full) == referenceDigest(full), "bool mutation digest parity");
        failNext[0] = true;
        ops.syncGameRules(full, 0, buf, regSize, sink);
        int afterFail = published[0];
        check(afterFail == beforeIdle + 1, "failed batch attempted");
        ops.syncGameRules(full, 0, buf, regSize, sink);
        check(published[0] == afterFail + perFull, "failed batch retried and succeeded");
        ops.syncGameRules(full, 0, buf, regSize, sink);
        check(published[0] == afterFail + perFull, "steady after retry");

        // Integer change detected.
        full.set(GameRules.RANDOM_TICK_SPEED, full.get(GameRules.RANDOM_TICK_SPEED) + 7, null);
        check(cFull.sampleAndDigest(full) == referenceDigest(full), "int mutation digest parity");
        int beforeInt = published[0];
        ops.syncGameRules(full, 0, buf, regSize, sink);
        check(published[0] == beforeInt + perFull, "int change published");

        // Replaced GameRules instance (different rule set) on dim 2 detected.
        int beforeReplace = published[0];
        ops.syncGameRules(single, 2, buf, regSize, sink);
        check(published[0] == beforeReplace + 1, "replaced GameRules published");

        // resetPublishedMeta, onWorldLoad, onServerStop clear cached descriptors.
        ops.resetPublishedMeta();
        check(ops.cachedGameRuleDimCountForTest() == 0, "resetPublishedMeta clears cache");
        ops.syncGameRules(single, 0, buf, regSize, sink);
        check(ops.cachedGameRuleDimCountForTest() == 1, "repopulated after reset");
        ops.onWorldLoad();
        check(ops.cachedGameRuleDimCountForTest() == 0, "onWorldLoad clears cache");
        ops.syncGameRules(single, 0, buf, regSize, sink);
        ops.onServerStop();
        check(ops.cachedGameRuleDimCountForTest() == 0, "onServerStop clears cache");

        System.out.println("[Mc264GameRuleSyncTest] PASS (" + checks + " checks, rules=" + cFull.rules.length + ")");
    }
}