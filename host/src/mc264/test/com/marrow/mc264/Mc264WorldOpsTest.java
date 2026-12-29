package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.Lifecycle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Pure unit tests for {@link Mc264WorldOps} (SNBT lexical &amp; parsed-tag bounds, forbidden
 * entity/block-entity IDs, Marrow wrapper-key rejection, UTF-8 truncation, world-border wire
 * encoding, horizontal shape-box rotation, and additive {@code BLK_*} / {@code EV_FLAG_*} bits).
 */
public final class Mc264WorldOpsTest {
    private static int checks;

    private Mc264WorldOpsTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[Mc264WorldOpsTest] " + msg);
        }
    }

    private static void checkEq(long exp, long got, String msg) {
        check(exp == got, msg + " (expected=" + exp + " got=" + got + ")");
    }

    private static void checkNear(float exp, float got, String msg) {
        check(Math.abs(exp - got) < 1e-5f, msg + " (expected=" + exp + " got=" + got + ")");
    }

    private static void testIssue1809DeathEventSetText() {
        Mc264WorldOps.resetAll();
        try {
            byte[] out = new byte[1];
            byte[] req = new byte[4];
            // Wire validation via Mc264ServerPolicy.handleSyncCall.
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_DEATH_EVENT_SET_TEXT, req, 3, out, 1),
                "i1809: short hdr");
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_DEATH_EVENT_SET_TEXT, req, 4, out, 0),
                "i1809: small out");
            req[1] = 1;
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_DEATH_EVENT_SET_TEXT, req, 4, out, 1),
                "i1809: nonzero pad");
            req[1] = 0;
            req[2] = 2;
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_DEATH_EVENT_SET_TEXT, req, 4, out, 1),
                "i1809: len mismatch");
            req[2] = 0;
            out[0] = 9;
            checkEq(1,
                Mc264ServerPolicy.handleSyncCall(null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_DEATH_EVENT_SET_TEXT, req, 4, out, 1),
                "i1809: null adapter ok=0");
            checkEq(0, out[0], "i1809: null adapter out=0");

            // Outside .PlayerDeath -> false.
            byte[] plain = "Alex died of cowardice".getBytes(StandardCharsets.UTF_8);
            check(!Mc264WorldOps.applyDeathEventSetText(null, null, PlayerOpsCodec.DEATH_TEXT_PLAIN, plain, 0, plain.length),
                "i1809: rejected outside .PlayerDeath");

            // Plain text validation helper.
            check(com.marrow.hostcore.ServerPolicyCodec.isValidPlainDeathText("Alex fell"), "i1809: valid plain");
            check(!com.marrow.hostcore.ServerPolicyCodec.isValidPlainDeathText("a\nb"), "i1809: reject C0");
            check(!com.marrow.hostcore.ServerPolicyCodec.isValidPlainDeathText("a\u007Fb"), "i1809: reject DEL");
            check(!com.marrow.hostcore.ServerPolicyCodec.isValidPlainDeathText("a\u0085b"), "i1809: reject C1");
            check(!com.marrow.hostcore.ServerPolicyCodec.isValidPlainDeathText("\u00A7cRed"), "i1809: reject section sign");

            boolean hasFullCp = false;
            try {
                Class.forName("io.netty.handler.codec.DecoderException", false, Mc264WorldOpsTest.class.getClassLoader());
                Class.forName("org.slf4j.LoggerFactory", false, Mc264WorldOpsTest.class.getClassLoader());
                hasFullCp = true;
            } catch (ClassNotFoundException ignored) {}
            // Inside .PlayerDeath: plain set, invalid does not overwrite, JSON set (rejects click_event), read-back, stage, clear.
            Mc264WorldOps.DeathContext prev = Mc264WorldOps.pushPlayerDeathContext(null, null);
            try {
                check(!Mc264WorldOps.applyDeathEventSetText(null, null, 2, plain, 0, plain.length), "i1809: bad kind");
                check(!Mc264WorldOps.applyDeathEventSetText(null, null, PlayerOpsCodec.DEATH_TEXT_PLAIN, new byte[] { (byte) 0xFF }, 0, 1), "i1809: bad utf8");
                check(!Mc264WorldOps.applyDeathEventSetText(null, null, PlayerOpsCodec.DEATH_TEXT_PLAIN, new byte[1025], 0, 1025), "i1809: plain >1024");
                check(!Mc264WorldOps.applyDeathEventSetText(null, null, PlayerOpsCodec.DEATH_TEXT_JSON, new byte[4097], 0, 4097), "i1809: json >4096");
                check(Mc264WorldOps.applyDeathEventSetText(null, null, PlayerOpsCodec.DEATH_TEXT_PLAIN, plain, 0, plain.length), "i1809: set plain");

                // Invalid JSON / click_event / section sign must NOT wipe prior valid override.
                byte[] badJson = "{nope".getBytes(StandardCharsets.UTF_8);
                byte[] clickJson = "{\"text\":\"x\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/op a\"}}".getBytes(StandardCharsets.UTF_8);
                byte[] secPlain = "\u00A74boom".getBytes(StandardCharsets.UTF_8);
                check(!Mc264WorldOps.applyDeathEventSetText(null, null, PlayerOpsCodec.DEATH_TEXT_JSON, badJson, 0, badJson.length), "i1809: bad json");
                check(!Mc264WorldOps.applyDeathEventSetText(null, null, PlayerOpsCodec.DEATH_TEXT_JSON, clickJson, 0, clickJson.length), "i1809: click_event rejected");
                check(!Mc264WorldOps.applyDeathEventSetText(null, null, PlayerOpsCodec.DEATH_TEXT_PLAIN, secPlain, 0, secPlain.length), "i1809: sec plain rejected");

                byte[] rreq = new byte[] { (byte) PlayerOpsCodec.DEATH_TEXT_PLAIN, 0, 0, 0 };
                byte[] rout = new byte[256];
                int rc = Mc264WorldOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_DEATH_EVENT_TEXT, rreq, 4, rout, rout.length);
                checkEq(12 + plain.length, rc, "i1809: read-back plain len");
                check("Alex died of cowardice".equals(new String(rout, 12, plain.length, StandardCharsets.UTF_8)), "i1809: read-back plain preserved");

                // Last writer wins: valid JSON component (requires netty-codec on full runtime CP for ComponentSerialization).
                if (hasFullCp) {
                    byte[] okJson = "{\"text\":\"Alex vanished\",\"color\":\"gold\"}".getBytes(StandardCharsets.UTF_8);
                    check(Mc264WorldOps.applyDeathEventSetText(null, null, PlayerOpsCodec.DEATH_TEXT_JSON, okJson, 0, okJson.length), "i1809: set json");
                    rc = Mc264WorldOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_DEATH_EVENT_TEXT, rreq, 4, rout, rout.length);
                    check("Alex vanished".equals(new String(rout, 12, rc - 12, StandardCharsets.UTF_8)), "i1809: read-back json as plain");
                }
            } finally {
                Mc264WorldOps.popPlayerDeathContext(prev);
            }
            check(Mc264WorldOps.hasAnyStagedDeathMessage(), "i1809: staged after pop");
            net.minecraft.network.chat.Component resolved = Mc264WorldOps.resolvePlayerDeathMessage(null);
            String expected = hasFullCp ? "Alex vanished" : "Alex died of cowardice";
            check(resolved != null && expected.equals(resolved.getString()), "i1809: resolvePlayerDeathMessage returns override");
            Mc264WorldOps.clearStagedDeathMessage(null);
            check(!Mc264WorldOps.hasAnyStagedDeathMessage(), "i1809: cleared after die exit");

            // Empty string hides death message (both PLAIN and JSON).
            prev = Mc264WorldOps.pushPlayerDeathContext(null, null);
            try {
                check(Mc264WorldOps.applyDeathEventSetText(null, null, PlayerOpsCodec.DEATH_TEXT_JSON, new byte[0], 0, 0), "i1809: hide via empty json");
                byte[] rreq = new byte[] { (byte) PlayerOpsCodec.DEATH_TEXT_PLAIN, 0, 0, 0 };
                byte[] rout = new byte[64];
                int rc = Mc264WorldOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_DEATH_EVENT_TEXT, rreq, 4, rout, rout.length);
                checkEq(12, rc, "i1809: hidden read-back empty");
                checkEq(0L, PlayerOpsCodec.le64(rout, 0), "i1809: hidden total=0");
            } finally {
                Mc264WorldOps.popPlayerDeathContext(prev);
            }
            if (hasFullCp) {
                SharedConstants.tryDetectVersion();
                Bootstrap.bootStrap();
                check(Boolean.FALSE.equals(Mc264WorldOps.getShowDeathMessagesRule(null, net.minecraft.world.level.gamerules.GameRules.SHOW_DEATH_MESSAGES)),
                    "i1809: hidden returns Boolean.FALSE for SHOW_DEATH_MESSAGES");
            }
            check(Mc264WorldOps.resolvePlayerDeathMessage(null).getString().isEmpty(), "i1809: hidden component empty");
            Mc264WorldOps.resetAll();
            check(!Mc264WorldOps.hasAnyStagedDeathMessage(), "i1809: resetAll clears staged");
        } finally {
            Mc264WorldOps.resetAll();
        }
    }

    private static void testItemDefaultsSyncCodec() {
        Mc264WorldOps.resetAll();
        try {
            checkEq(13, com.marrow.hostcore.HostCallCodec.MBS1_ITEM_DEFAULTS_SET, "MBS1_ITEM_DEFAULTS_SET == 13");
            Mc264WorldOps.onAfterServerComponentsReload();
            checkEq(12, com.marrow.hostcore.HostCallCodec.MBS1_ITEM_DEFAULTS_HDR_BYTES, "MBS1_ITEM_DEFAULTS_HDR_BYTES");
            checkEq(20, com.marrow.hostcore.HostCallCodec.MBS1_ITEM_DEFAULTS_REC_BYTES, "MBS1_ITEM_DEFAULTS_REC_BYTES");

            long hPot = 0x1111L;
            long hChest = 0x2222L;
            // Merge all ITEM_DEFAULT_* flags and -0.0f normalization.
            Mc264WorldOps.ItemDefaultOverride o1 = Mc264WorldOps.ItemDefaultOverride.merge(
                null, hPot, PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK, 16, 0, 0.0f, false);
            Mc264WorldOps.ItemDefaultOverride o2 = Mc264WorldOps.ItemDefaultOverride.merge(
                o1, hPot, PlayerOpsCodec.ITEM_DEFAULT_FOOD | PlayerOpsCodec.ITEM_DEFAULT_FIRE_IMMUNE, 0, 4, -0.0f, true);
            check(o2 != null && o2.mask() == (PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK
                | PlayerOpsCodec.ITEM_DEFAULT_FOOD | PlayerOpsCodec.ITEM_DEFAULT_FIRE_IMMUNE), "merge combined mask");
            checkEq(16, o2.maxStack(), "merge keeps maxStack");
            checkEq(0, Float.floatToRawIntBits(o2.saturation()), "merge normalizes -0.0f");
            Mc264WorldOps.ItemDefaultOverride o3 = Mc264WorldOps.ItemDefaultOverride.merge(
                o2, hPot, PlayerOpsCodec.ITEM_DEFAULT_CLEAR_FIRE_IMMUNE, 0, 0, 0.0f, false);
            check(o3 != null && (o3.mask() & PlayerOpsCodec.ITEM_DEFAULT_FIRE_IMMUNE) == 0
                && (o3.mask() & PlayerOpsCodec.ITEM_DEFAULT_CLEAR_FIRE_IMMUNE) != 0, "clear fire replaces fire immune");
            Mc264WorldOps.ItemDefaultOverride eq1 = Mc264WorldOps.ItemDefaultOverride.merge(
                null, hChest, PlayerOpsCodec.ITEM_DEFAULT_CLEAR_EQUIPPABLE, 0, 0, 0.0f, false);
            check(Mc264WorldOps.ItemDefaultOverride.merge(
                eq1, hChest, PlayerOpsCodec.ITEM_DEFAULT_RESTORE_EQUIPPABLE, 0, 0, 0.0f, false) == null,
                "restore equippable clears sole override -> null");
            check(Mc264WorldOps.ItemDefaultOverride.merge(o3, hPot, 0, 0, 0, 0.0f, false) == null,
                "mask 0 clears -> null");

            // Coalescing multiple edits to the same item in one tick into 1 record.
            Mc264WorldOps.recordServerItemDefault(hPot, PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK, 8, 0, 0f, false);
            Mc264WorldOps.recordServerItemDefault(hPot, PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK, 16, 0, 0f, false);
            Mc264WorldOps.recordServerItemDefault(hPot, PlayerOpsCodec.ITEM_DEFAULT_FOOD, 0, 6, 3.5f, false);
            java.util.List<byte[]> delta = Mc264WorldOps.drainPendingItemDefaultFrames();
            checkEq(1, delta.size(), "coalesced into 1 frame");
            checkEq(12 + 20, delta.get(0).length, "coalesced into 1 record");
            check(Mc264WorldOps.isValidItemDefaultsFrame(delta.get(0)), "delta frame valid");
            check(Mc264WorldOps.drainPendingItemDefaultFrames().isEmpty(), "second drain empty");

            // Apply via Mc264CollisionPolicy.onClientPayload (null adapter -> pure remote table test).
            check(Mc264CollisionPolicy.onClientPayload(null, delta.get(0)), "onClientPayload accepts valid frame");
            checkEq(1, Mc264WorldOps.remoteItemDefaultCount(), "remote count == 1");

            // Reject malformed frames atomically without mutating remote state.
            byte[] emptyNoReset = Mc264WorldOps.encodeItemDefaultsFrame(new Mc264WorldOps.ItemDefaultOverride[0], 0, 0, false);
            check(!Mc264WorldOps.isValidItemDefaultsFrame(emptyNoReset), "empty without RESET_FIRST rejected");
            byte[] emptyReset = Mc264WorldOps.encodeItemDefaultsFrame(new Mc264WorldOps.ItemDefaultOverride[0], 0, 0, true);
            check(Mc264WorldOps.isValidItemDefaultsFrame(emptyReset), "empty with RESET_FIRST valid");

            byte[] base = delta.get(0);
            byte[] badFlags = base.clone();
            badFlags[10] = 2;
            check(!Mc264WorldOps.applyRemoteItemDefaultsFrame(badFlags, null, null), "unknown frame flag rejected");
            byte[] badLen = java.util.Arrays.copyOf(base, base.length - 1);
            check(!Mc264WorldOps.applyRemoteItemDefaultsFrame(badLen, null, null), "truncated frame rejected");
            byte[] badPad = base.clone();
            badPad[12 + 19] = 1;
            check(!Mc264WorldOps.applyRemoteItemDefaultsFrame(badPad, null, null), "non-zero pad rejected");
            byte[] badHash = base.clone();
            com.marrow.hostcore.HostCallCodec.putLe64(badHash, 12, 0L);
            check(!Mc264WorldOps.applyRemoteItemDefaultsFrame(badHash, null, null), "zero itemHash rejected");
            byte[] badStack = base.clone();
            badStack[12 + 17] = 100;
            check(!Mc264WorldOps.applyRemoteItemDefaultsFrame(badStack, null, null), "maxStack 100 rejected");
            byte[] badNutr = base.clone();
            com.marrow.hostcore.HostCallCodec.putLe32(badNutr, 12 + 8, 101);
            check(!Mc264WorldOps.applyRemoteItemDefaultsFrame(badNutr, null, null), "nutrition 101 rejected");
            byte[] badSat = base.clone();
            com.marrow.hostcore.HostCallCodec.putLe32(badSat, 12 + 12, Float.floatToRawIntBits(Float.NaN));
            check(!Mc264WorldOps.applyRemoteItemDefaultsFrame(badSat, null, null), "NaN saturation rejected");
            byte[] badEat = base.clone();
            badEat[12 + 18] = 2;
            check(!Mc264WorldOps.applyRemoteItemDefaultsFrame(badEat, null, null), "alwaysEat=2 rejected");
            byte[] badMask = base.clone();
            badMask[12 + 16] = (byte) (PlayerOpsCodec.ITEM_DEFAULT_CLEAR_EQUIPPABLE | PlayerOpsCodec.ITEM_DEFAULT_RESTORE_EQUIPPABLE);
            check(!Mc264WorldOps.applyRemoteItemDefaultsFrame(badMask, null, null), "conflicting mask rejected");
            byte[] badUnused = Mc264WorldOps.encodeItemDefaultsFrame(
                new Mc264WorldOps.ItemDefaultOverride[] { new Mc264WorldOps.ItemDefaultOverride(hChest, 0, 0, 0, 0f, false) },
                0, 1, false);
            badUnused[12 + 17] = 16;
            check(!Mc264WorldOps.applyRemoteItemDefaultsFrame(badUnused, null, null), "non-zero unused maxStack rejected");
            checkEq(1, Mc264WorldOps.remoteItemDefaultCount(), "rejected frames did not mutate remote state");

            // Chunking > 1024 records: RESET_FIRST only on chunk 0.
            Mc264WorldOps.resetAll();
            int n = com.marrow.hostcore.HostCallCodec.MBS1_ITEM_DEFAULTS_SYNC_CHUNK + 5;
            for (int i = 1; i <= n; i++) {
                Mc264WorldOps.recordServerItemDefault(i, PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK, 16, 0, 0f, false);
            }
            java.util.List<byte[]> snap = Mc264WorldOps.encodeItemDefaultsSnapshotFrames();
            checkEq(2, snap.size(), "1029 items split into 2 frames");
            checkEq(1, com.marrow.hostcore.HostCallCodec.getLe16(snap.get(0), 10), "chunk 0 has RESET_FIRST");
            checkEq(0, com.marrow.hostcore.HostCallCodec.getLe16(snap.get(1), 10), "chunk 1 clears RESET_FIRST");
            for (byte[] f : snap) {
                check(Mc264WorldOps.applyRemoteItemDefaultsFrame(f, null, null), "snapshot chunk applied");
            }
            checkEq(n, Mc264WorldOps.remoteItemDefaultCount(), "remote count == 1029");

            // Remote cap (16384) enforced atomically.
            Mc264WorldOps.resetAll();
            int cap = com.marrow.hostcore.HostCallCodec.MBS1_ITEM_DEFAULTS_MAX_ITEMS;
            int chunk = com.marrow.hostcore.HostCallCodec.MBS1_ITEM_DEFAULTS_SYNC_CHUNK;
            Mc264WorldOps.ItemDefaultOverride[] buf = new Mc264WorldOps.ItemDefaultOverride[chunk];
            for (int off = 0; off < cap; off += chunk) {
                for (int i = 0; i < chunk; i++) {
                    buf[i] = new Mc264WorldOps.ItemDefaultOverride(off + i + 1L, PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK, 16, 0, 0f, false);
                }
                check(Mc264WorldOps.applyRemoteItemDefaultsFrame(
                    Mc264WorldOps.encodeItemDefaultsFrame(buf, 0, chunk, off == 0), null, null), "fill cap chunk " + off);
            }
            byte[] over = Mc264WorldOps.encodeItemDefaultsFrame(
                new Mc264WorldOps.ItemDefaultOverride[] {
                    new Mc264WorldOps.ItemDefaultOverride(cap + 1L, PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK, 16, 0, 0f, false)
                }, 0, 1, false);
            check(!Mc264WorldOps.applyRemoteItemDefaultsFrame(over, null, null), "exceeding 16384 remote cap rejected");
            checkEq(cap, Mc264WorldOps.remoteItemDefaultCount(), "remote count remains at cap");

            // Empty RESET_FIRST clears remote state.
            check(Mc264WorldOps.applyRemoteItemDefaultsFrame(emptyReset, null, null), "empty RESET_FIRST applied");
            checkEq(0, Mc264WorldOps.remoteItemDefaultCount(), "remote cleared by RESET_FIRST");
        } finally {
            Mc264WorldOps.resetAll();
        }
    }

    public static void main(String[] args) {
        // 1. Additive BLK_* and EV_FLAG_ITEM_CRAFTED bits are disjoint.
        checkEq(1 << 18, McntDefs.BLK_UNBREAKABLE_WHEN_ACTIVE, "BLK_UNBREAKABLE_WHEN_ACTIVE");
        checkEq(1 << 19, McntDefs.BLK_BYPASS_SPAWN_PROTECTION, "BLK_BYPASS_SPAWN_PROTECTION");
        checkEq(1 << 20, McntDefs.BLK_PROTECT_FROM_END_PLATFORM, "BLK_PROTECT_FROM_END_PLATFORM");
        checkEq(1 << 13, HostCoreRuntime.EV_FLAG_ITEM_CRAFTED, "EV_FLAG_ITEM_CRAFTED");
        check((HostCoreRuntime.EV_FLAG_ITEM_CRAFTED & HostCoreRuntime.EV_FLAG_ITEM_STACK_ON_OTHER) == 0,
            "EV_FLAG_ITEM_CRAFTED disjoint");

        // 2. SNBT lexical depth & quote-aware pre-scan.
        check(PlayerOpsCodec.checkSnbtLexicalBounds("{}", 32), "empty compound");
        check(PlayerOpsCodec.checkSnbtLexicalBounds("{a:\"{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{{\"}", 4),
            "braces inside quotes ignored");
        check(PlayerOpsCodec.checkSnbtLexicalBounds("{a:'\\\\\\\\',b:\"\\\"{\"}", 2),
            "escaped backslash and quote");
        check(!PlayerOpsCodec.checkSnbtLexicalBounds("{a:\"unclosed}", 32), "unclosed quote rejected");
        check(!PlayerOpsCodec.checkSnbtLexicalBounds("{{}", 32), "unbalanced open rejected");
        check(!PlayerOpsCodec.checkSnbtLexicalBounds("{}}", 32), "unbalanced close rejected");
        check(!PlayerOpsCodec.checkSnbtLexicalBounds("[1,2]", 32), "non-compound root rejected");
        String deep32 = "{a:".repeat(31) + "{}" + "}".repeat(31);
        String deep33 = "{a:".repeat(32) + "{}" + "}".repeat(32);
        check(PlayerOpsCodec.checkSnbtLexicalBounds(deep32, 32), "depth 32 allowed");
        check(!PlayerOpsCodec.checkSnbtLexicalBounds(deep33, 32), "depth 33 rejected");

        // 3. Strict UTF-8 + forbidden entity/block-entity IDs (pure, no LogUtils needed).
        check(Mc264WorldOps.decodeStrictUtf8(new byte[] { (byte) 0xFF }, 0, 1) == null, "invalid utf8 rejected");
        check(Mc264WorldOps.isForbiddenEntityId("minecraft:player"), "forbid player");
        check(Mc264WorldOps.isForbiddenEntityId("player"), "forbid bare player");
        check(Mc264WorldOps.isForbiddenEntityId("minecraft:command_block_minecart"), "forbid cmd minecart");
        check(Mc264WorldOps.isForbiddenEntityId("minecraft:spawner_minecart"), "forbid spawner minecart");
        check(!Mc264WorldOps.isForbiddenEntityId("minecraft:zombie"), "allow zombie");
        check(Mc264WorldOps.isForbiddenBlockEntityId("minecraft:command_block"), "forbid cmd block BE");
        check(Mc264WorldOps.isForbiddenBlockEntityId("jigsaw"), "forbid bare jigsaw BE");
        check(!Mc264WorldOps.isForbiddenBlockEntityId("minecraft:chest"), "allow chest BE");

        // 4-5. CompoundTag / TagParser checks (require com.mojang.logging.LogUtils + slf4j on runtime CP).
        boolean ranNbt = false;
        if (hasRuntimeLogging()) {
            runNbtChecks(deep33);
            ranNbt = true;
        }

        // 6. UTF-8 boundary-safe truncation.
        byte[] cjk = "a\u5251b".getBytes(StandardCharsets.UTF_8); // 1 + 3 + 1 = 5 B
        checkEq(1, Mc264WorldOps.truncateUtf8(cjk, 2), "truncate mid-3byte -> 1");
        checkEq(1, Mc264WorldOps.truncateUtf8(cjk, 3), "truncate mid-3byte 3 -> 1");
        checkEq(4, Mc264WorldOps.truncateUtf8(cjk, 4), "truncate after 3byte -> 4");
        checkEq(5, Mc264WorldOps.truncateUtf8(cjk, 10), "truncate full -> 5");

        // 7. WorldBorderInfo wire encoding (80 B) + NaN sanitization.
        byte[] wb = new byte[PlayerOpsCodec.WORLD_BORDER_WIRE_BYTES];
        Mc264WorldOps.encodeWorldBorder(wb, 0, 10.5, -20.25, 100.0, -39.5, -70.25, 60.5, 29.75, Double.NaN, 5.0, 8, 15);
        check(Double.longBitsToDouble(PlayerOpsCodec.le64(wb, 0)) == 10.5, "wb cx");
        check(Double.longBitsToDouble(PlayerOpsCodec.le64(wb, 16)) == 100.0, "wb size");
        check(Double.longBitsToDouble(PlayerOpsCodec.le64(wb, 56)) == 0.0, "wb NaN sanitized");
        checkEq(8, PlayerOpsCodec.le32(wb, 72), "wb warnBlocks");
        checkEq(15, PlayerOpsCodec.le32(wb, 76), "wb warnTime");
        // #1816: syncWorldBorder client/server guards & reply encoding.
        byte[] wbIn = new byte[4];
        byte[] wbOut = new byte[1 + PlayerOpsCodec.WORLD_BORDER_WIRE_BYTES];
        checkEq(-1, Mc264WorldOps.syncWorldBorder(null, null, wbIn, 3, wbOut, wbOut.length), "i1816: wb short in");
        checkEq(-1, Mc264WorldOps.syncWorldBorder(null, null, wbIn, 4, wbOut, 80), "i1816: wb short out");
        checkEq(-1, Mc264WorldOps.syncWorldBorder(null, null, wbIn, 4, wbOut, wbOut.length), "i1816: wb null adapter off-thread");
        check(Mc264WorldOps.matchClientWorldBorderLevel(null, 0) == null, "i1816: null clientLevel -> null");
        checkEq(1, Mc264WorldOps.encodeWorldBorderReply(null, wbOut), "i1816: null wb -> 1B");
        checkEq(0, wbOut[0], "i1816: null wb -> absent");
        try {
            Class.forName("io.netty.handler.codec.DecoderException");
            net.minecraft.world.level.border.WorldBorder liveWb = new net.minecraft.world.level.border.WorldBorder();
            liveWb.setCenter(12.5, -34.5);
            liveWb.setSize(200.0);
            liveWb.setWarningBlocks(7);
            liveWb.setWarningTime(11);
            checkEq(81, Mc264WorldOps.encodeWorldBorderReply(liveWb, wbOut), "i1816: live wb -> 81B");
            checkEq(1, wbOut[0], "i1816: live wb -> present");
            check(Double.longBitsToDouble(PlayerOpsCodec.le64(wbOut, 1)) == 12.5, "i1816: live wb cx");
            check(Double.longBitsToDouble(PlayerOpsCodec.le64(wbOut, 9)) == -34.5, "i1816: live wb cz");
            check(Double.longBitsToDouble(PlayerOpsCodec.le64(wbOut, 17)) == 200.0, "i1816: live wb size");
            checkEq(7, PlayerOpsCodec.le32(wbOut, 73), "i1816: live wb warnBlocks");
            checkEq(11, PlayerOpsCodec.le32(wbOut, 77), "i1816: live wb warnTime");
        } catch (ClassNotFoundException ignored) {
            // Compile-only 18-JAR classpath.
        }

        // 8. BlockShapeBox validation & horizontal rotation.
        check(Mc264WorldOps.isValidShapeBox(0f, 0f, 0f, 1f, 1f, 1f), "unit box valid");
        check(!Mc264WorldOps.isValidShapeBox(0.5f, 0f, 0f, 0.5f, 1f, 1f), "degenerate box invalid");
        check(!Mc264WorldOps.isValidShapeBox(Float.NaN, 0f, 0f, 1f, 1f, 1f), "NaN box invalid");
        check(!Mc264WorldOps.isValidShapeBox(-1.5f, 0f, 0f, 1f, 1f, 1f), "out-of-range box invalid");
        float[] east = Mc264WorldOps.rotateBoxHorizontal(0.25f, 0f, 0f, 0.75f, 1f, 0.5f, 1);
        checkNear(0.5f, east[0], "east x0");
        checkNear(0.25f, east[2], "east z0");
        checkNear(1.0f, east[3], "east x1");
        checkNear(0.75f, east[5], "east z1");
        float[] south = Mc264WorldOps.rotateBoxHorizontal(0.25f, 0f, 0f, 0.75f, 1f, 0.5f, 2);
        checkNear(0.5f, south[2], "south z0");
        checkNear(1.0f, south[5], "south z1");

        // 9. Act.dig tag-filter wire decoding, Refusal ordinals, TagFilter, and DropBag (pure).
        runDigTagPureChecks();

        // 10. Real Minecraft 26.4.1 registry tag resolution and Digging block-state checks.
        boolean ranDigBoot = false;
        if (hasBootstrapRuntimeDeps()) {
            DigBootstrapChecks.run();
            ranDigBoot = true;
        }

        // 11. Pillar J PR 1: ITEM_DEFAULT_* equippable/fire-immune masks, sync ops, time-set parser,
        //    MITX_FLAG_NO_REEQUIP_ANIM, client option/pause flags, and Mc264DataResources.invalidateClient.
        checkEq(28, PlayerOpsCodec.SYNC_OP_OPEN_VANILLA_MENU, "SYNC_OP_OPEN_VANILLA_MENU == 28");
        checkEq(29, PlayerOpsCodec.SYNC_OP_COMPONENT_SET_CONTAINER, "SYNC_OP_COMPONENT_SET_CONTAINER == 29");
        checkEq(0, PlayerOpsCodec.VANILLA_MENU_ENDER_CHEST, "VANILLA_MENU_ENDER_CHEST == 0");
        checkEq(256, PlayerOpsCodec.CONTAINER_SET_MAX_SLOTS, "CONTAINER_SET_MAX_SLOTS == 256");
        checkEq(99, PlayerOpsCodec.CONTAINER_SET_MAX_COUNT, "CONTAINER_SET_MAX_COUNT == 99");
        checkEq(1 << 11, com.marrow.hostcore.ItemExtras.FLAG_NO_REEQUIP_ANIM, "FLAG_NO_REEQUIP_ANIM bit 11");
        checkEq(3, com.marrow.hostcore.DebugScreenCodec.OPT_PARTICLES, "OPT_PARTICLES == 3");
        checkEq(4, com.marrow.hostcore.DebugScreenCodec.OPT_BIOME_BLEND_RADIUS, "OPT_BIOME_BLEND_RADIUS == 4");
        checkEq(5, com.marrow.hostcore.DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES, "OPT_HIDE_LIGHTNING_FLASHES == 5");
        check(com.marrow.hostcore.DebugScreenCodec.isKnownClientOption(
            com.marrow.hostcore.DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES), "OPT_HIDE_LIGHTNING_FLASHES known");
        check(!com.marrow.hostcore.DebugScreenCodec.isWritableClientOption(
            com.marrow.hostcore.DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES), "OPT_HIDE_LIGHTNING_FLASHES read-only");
        checkEq(0, Mc264DebugScreen.encodeBooleanOption(Boolean.FALSE), "encodeBooleanOption(false) == 0");
        checkEq(1, Mc264DebugScreen.encodeBooleanOption(Boolean.TRUE), "encodeBooleanOption(true) == 1");
        checkEq(-1, Mc264DebugScreen.encodeBooleanOption(null), "encodeBooleanOption(null) == -1");
        byte[] hlfGet = new byte[] { (byte) com.marrow.hostcore.DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES, 0, 0, 0 };
        byte[] hlfOut4 = new byte[4];
        checkEq(-1, Mc264DebugScreen.handleOptionGet(null, hlfGet, 4, hlfOut4, 4), "handleOptionGet null mc fails closed");
        checkEq(-1, Mc264DebugScreen.handleOptionGet(null, hlfGet, 3, hlfOut4, 4), "handleOptionGet bad inLen");
        checkEq(-1, Mc264DebugScreen.handleOptionGet(null, hlfGet, 4, hlfOut4, 3), "handleOptionGet bad outCap");
        byte[] hlfSet0 = new byte[] { (byte) com.marrow.hostcore.DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES, 0, 0, 0, 0, 0, 0, 0 };
        byte[] hlfSet1 = new byte[] { (byte) com.marrow.hostcore.DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES, 0, 0, 0, 1, 0, 0, 0 };
        byte[] hlfOut1 = new byte[] { 1 };
        checkEq(1, Mc264DebugScreen.handleOptionSet(null, hlfSet0, 8, hlfOut1, 1), "handleOptionSet(0) reply len");
        checkEq(0, hlfOut1[0], "handleOptionSet(0) refused");
        hlfOut1[0] = 1;
        checkEq(1, Mc264DebugScreen.handleOptionSet(null, hlfSet1, 8, hlfOut1, 1), "handleOptionSet(1) reply len");
        checkEq(0, hlfOut1[0], "handleOptionSet(1) refused");
        checkEq(-1, Mc264DebugScreen.handleOptionSet(null, hlfSet0, 4, hlfOut1, 1), "handleOptionSet bad inLen");
        checkEq(-1, Mc264DebugScreen.handleOptionSet(null, hlfSet0, 8, hlfOut1, 0), "handleOptionSet bad outCap");
        try (java.io.InputStream is = Mc264DebugScreen.class.getResourceAsStream("Mc264DebugScreen.class")) {
            check(is != null, "Mc264DebugScreen.class readable");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean getCallsHide = false;
            boolean setCallsWritable = false;
            int setBroadcastCalls = 0;
            int setShouldBroadcastCalls = 0;
            boolean setCallsHide = false;
            boolean resolveCallsHide = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if (!mn.equals("handleOptionGet") && !mn.equals("handleOptionSet") && !mn.equals("resolveIntOption")) {
                    continue;
                }
                if (mm.code().isEmpty()) {
                    continue;
                }
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        String desc = inv.type().stringValue();
                        boolean isHide = owner.equals("net/minecraft/client/Options")
                            && name.equals("hideLightningFlash")
                            && desc.equals("()Lnet/minecraft/client/OptionInstance;");
                        if (mn.equals("handleOptionGet") && isHide) {
                            getCallsHide = true;
                        } else if (mn.equals("handleOptionSet")) {
                            if (name.equals("hideLightningFlash")) {
                                setCallsHide = true;
                            }
                            if (owner.equals("com/marrow/hostcore/DebugScreenCodec")
                                && name.equals("isWritableClientOption")
                                && desc.equals("(I)Z")) {
                                setCallsWritable = true;
                            }
                            if (owner.equals("com/marrow/mc264/Mc264DebugScreen")
                                && name.equals("shouldBroadcastClientOption")
                                && desc.equals("(IZ)Z")) {
                                setShouldBroadcastCalls++;
                            }
                            if (owner.equals("com/marrow/mc264/Mc264ClientOptions")
                                && name.equals("broadcastIfConnected")
                                && desc.equals("(Lnet/minecraft/client/Minecraft;)V")) {
                                setBroadcastCalls++;
                            }
                        } else if (mn.equals("resolveIntOption") && name.equals("hideLightningFlash")) {
                            resolveCallsHide = true;
                        }
                    }
                }
            }
            check(getCallsHide, "handleOptionGet invokes Options.hideLightningFlash()");
            check(setCallsWritable, "handleOptionSet checks DebugScreenCodec.isWritableClientOption");
            checkEq(2, setShouldBroadcastCalls, "handleOptionSet gates both particle and int broadcasts");
            checkEq(2, setBroadcastCalls, "handleOptionSet calls Mc264ClientOptions.broadcastIfConnected");
            check(Mc264DebugScreen.shouldBroadcastClientOption(com.marrow.hostcore.DebugScreenCodec.OPT_RENDER_DISTANCE, true), "render distance broadcasts on change");
            check(Mc264DebugScreen.shouldBroadcastClientOption(com.marrow.hostcore.DebugScreenCodec.OPT_PARTICLES, true), "particles broadcasts on change");
            check(!Mc264DebugScreen.shouldBroadcastClientOption(com.marrow.hostcore.DebugScreenCodec.OPT_RENDER_DISTANCE, false), "render distance skips unchanged");
            check(!Mc264DebugScreen.shouldBroadcastClientOption(com.marrow.hostcore.DebugScreenCodec.OPT_PARTICLES, false), "particles skips unchanged");
            for (int nonBroadcast : new int[] { -1, 0, com.marrow.hostcore.DebugScreenCodec.OPT_SIMULATION_DISTANCE, com.marrow.hostcore.DebugScreenCodec.OPT_BIOME_BLEND_RADIUS, com.marrow.hostcore.DebugScreenCodec.OPT_HIDE_LIGHTNING_FLASHES, com.marrow.hostcore.DebugScreenCodec.OPT_WEATHER_RADIUS }) {
                check(!Mc264DebugScreen.shouldBroadcastClientOption(nonBroadcast, true), "opt " + nonBroadcast + " does not broadcast");
            }
            Mc264ClientOptions.broadcastIfConnected(null);
            check(!setCallsHide, "handleOptionSet never invokes hideLightningFlash");
            check(!resolveCallsHide, "resolveIntOption never invokes hideLightningFlash");

            // #1775: Mc264DebugScreen must never invoke ServerLevel.getMoonBrightness or
            // ServerLevel.environmentAttributes from the render thread; readClientMoonBrightness
            // must read ClientLevel.environmentAttributes() and guard null MoonPhase.
            boolean callsServerMoon = false;
            boolean callsServerEnvAttrs = false;
            boolean callsClientEnvAttrs = false;
            boolean hasLocalDiffCatch = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (mm.code().isEmpty()) {
                    continue;
                }
                String mn = mm.methodName().stringValue();
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        if (owner.equals("net/minecraft/server/level/ServerLevel") && name.equals("getMoonBrightness")) {
                            callsServerMoon = true;
                        }
                        if (owner.equals("net/minecraft/server/level/ServerLevel") && name.equals("environmentAttributes")) {
                            callsServerEnvAttrs = true;
                        }
                        if (mn.equals("readClientMoonBrightness")
                            && owner.equals("net/minecraft/client/multiplayer/ClientLevel")
                            && name.equals("environmentAttributes")) {
                            callsClientEnvAttrs = true;
                        }
                    } else if (mn.equals("populateLocalDifficulty")
                        && ce instanceof java.lang.classfile.instruction.ExceptionCatch) {
                        hasLocalDiffCatch = true;
                    }
                }
            }
            check(!callsServerMoon, "i1775: Mc264DebugScreen never calls ServerLevel.getMoonBrightness");
            check(!callsServerEnvAttrs, "i1775: Mc264DebugScreen never calls ServerLevel.environmentAttributes");
            check(callsClientEnvAttrs, "i1775: readClientMoonBrightness calls ClientLevel.environmentAttributes");
            check(hasLocalDiffCatch, "i1775: populateLocalDifficulty isolates transient RuntimeException");
            check(Float.isNaN(Mc264DebugScreen.moonBrightnessForPhase(null)), "i1775: null MoonPhase -> NaN");
            check(Float.isNaN(Mc264DebugScreen.readClientMoonBrightness(null, null)), "i1775: null ClientLevel -> NaN");
            com.marrow.hostcore.DebugScreenCodec.Telemetry tel = new com.marrow.hostcore.DebugScreenCodec.Telemetry();
            Mc264DebugScreen.populateLocalDifficulty(tel, null, null, null, null);
            checkEq(0, tel.flags & com.marrow.hostcore.DebugScreenCodec.MDT1_HAS_LOCAL_DIFFICULTY,
                "i1775: null inputs leave MDT1_HAS_LOCAL_DIFFICULTY clear");
            try {
                Class.forName("io.netty.handler.codec.DecoderException");
                check(Mc264DebugScreen.moonBrightnessForPhase(net.minecraft.world.level.MoonPhase.FULL_MOON) == 1.0f,
                    "i1775: FULL_MOON brightness == 1.0");
                check(Mc264DebugScreen.moonBrightnessForPhase(net.minecraft.world.level.MoonPhase.NEW_MOON) == 0.0f,
                    "i1775: NEW_MOON brightness == 0.0");
            } catch (ClassNotFoundException ignored) {
                // Compile-only 18-JAR classpath omits netty-codec needed by DimensionType.<clinit>.
            }
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] failed reading Mc264DebugScreen.class", ioe);
        }
        checkEq(1 << 13, com.marrow.hostcore.HudPhaseCodec.BAR_FLAG_PAUSED, "BAR_FLAG_PAUSED bit 13");
        checkEq(64, com.marrow.hostcore.LodBridgeCodec.CAMERA_FLAG_PAUSED, "CAMERA_FLAG_PAUSED bit 6");
        check((com.marrow.hostcore.LodBridgeCodec.CAMERA_FLAG_VALID_MASK
            & com.marrow.hostcore.LodBridgeCodec.CAMERA_FLAG_PAUSED) != 0, "CAMERA_FLAG_PAUSED in valid mask");

        check(Mc264WorldOps.isValidItemDefaultMask(0), "mask 0 valid");
        check(Mc264WorldOps.isValidItemDefaultMask(
            PlayerOpsCodec.ITEM_DEFAULT_CLEAR_EQUIPPABLE | PlayerOpsCodec.ITEM_DEFAULT_FIRE_IMMUNE),
            "clear equippable + fire immune valid");
        check(Mc264WorldOps.isValidItemDefaultMask(
            PlayerOpsCodec.ITEM_DEFAULT_RESTORE_EQUIPPABLE | PlayerOpsCodec.ITEM_DEFAULT_CLEAR_FIRE_IMMUNE),
            "restore equippable + clear fire immune valid");
        check(!Mc264WorldOps.isValidItemDefaultMask(
            PlayerOpsCodec.ITEM_DEFAULT_CLEAR_EQUIPPABLE | PlayerOpsCodec.ITEM_DEFAULT_RESTORE_EQUIPPABLE),
            "clear+restore equippable rejected");
        check(!Mc264WorldOps.isValidItemDefaultMask(
            PlayerOpsCodec.ITEM_DEFAULT_FIRE_IMMUNE | PlayerOpsCodec.ITEM_DEFAULT_CLEAR_FIRE_IMMUNE),
            "fire+clear fire rejected");
        check(!Mc264WorldOps.isValidItemDefaultMask(1 << 6), "unknown item default bit rejected");

        // 11a. Issue #1380: MBS1_ITEM_DEFAULTS_SET merge, coalescing, chunking, and strict frame validation.
        testItemDefaultsSyncCodec();
        testIssue1809DeathEventSetText();

        checkEq(0L, Mc264WorldOps.parseTimeSetTicks("0"), "time 0");
        checkEq(6000L, Mc264WorldOps.parseTimeSetTicks("6000"), "time 6000");
        checkEq(6000L, Mc264WorldOps.parseTimeSetTicks("6000t"), "time 6000t");
        checkEq(200L, Mc264WorldOps.parseTimeSetTicks("10s"), "time 10s");
        checkEq(24000L, Mc264WorldOps.parseTimeSetTicks("1d"), "time 1d");
        checkEq(-1L, Mc264WorldOps.parseTimeSetTicks("noon"), "time noon is marker");
        checkEq(-1L, Mc264WorldOps.parseTimeSetTicks("-1"), "time -1 rejected");
        checkEq(-1L, Mc264WorldOps.parseTimeSetTicks("99999999999"), "time overflow rejected");
        checkEq(-1L, Mc264WorldOps.parseTimeSetTicks("100000d"), "time day overflow rejected");
        checkEq(-1L, Mc264WorldOps.parseTimeSetTicks("t"), "bare suffix rejected");

        // 11b. Issue #883: idempotent `/difficulty <level>` parser, matcher, and Mc264Adapter wiring
        //      (pure on compile-only 18-JAR MARROW_MC264_CP; avoids Difficulty.<clinit> -> authlib).
        checkEq(com.marrow.hostcore.WorldMetaCodec.DIFFICULTY_PEACEFUL,
            Mc264WorldOps.parseDifficultySetId("/difficulty peaceful"), "parse /difficulty peaceful");
        checkEq(com.marrow.hostcore.WorldMetaCodec.DIFFICULTY_EASY,
            Mc264WorldOps.parseDifficultySetId("/difficulty easy"), "parse /difficulty easy");
        checkEq(com.marrow.hostcore.WorldMetaCodec.DIFFICULTY_NORMAL,
            Mc264WorldOps.parseDifficultySetId("/difficulty normal"), "parse /difficulty normal");
        checkEq(com.marrow.hostcore.WorldMetaCodec.DIFFICULTY_HARD,
            Mc264WorldOps.parseDifficultySetId("/difficulty hard"), "parse /difficulty hard");
        checkEq(0, Mc264WorldOps.parseDifficultySetId("difficulty peaceful"), "parse bare difficulty peaceful");
        checkEq(1, Mc264WorldOps.parseDifficultySetId("difficulty easy"), "parse bare difficulty easy");
        checkEq(2, Mc264WorldOps.parseDifficultySetId("difficulty normal"), "parse bare difficulty normal");
        checkEq(3, Mc264WorldOps.parseDifficultySetId("difficulty hard"), "parse bare difficulty hard");
        String[] badDiffCmds = {
            null, "", "/difficulty", "difficulty", "/difficulty ", "/difficulty  normal",
            "/ difficulty normal", " /difficulty normal", "/difficulty normal ",
            "/difficulty normal extra", "//difficulty normal", "/difficulty NORMAL",
            "/difficulty hardcore", "/difficulty 2", "/difficulty\tnormal", "/time set 6000"
        };
        for (String bad : badDiffCmds) {
            checkEq(-1, Mc264WorldOps.parseDifficultySetId(bad), "reject difficulty cmd: " + bad);
            check(!Mc264WorldOps.isIdempotentDifficulty(2, bad), "not idempotent for bad cmd: " + bad);
            check(!Mc264WorldOps.isIdempotentDifficulty(-1, bad), "not idempotent for -1 current: " + bad);
        }
        check(Mc264WorldOps.isIdempotentDifficulty(2, "/difficulty normal"), "normal matches normal");
        check(Mc264WorldOps.isIdempotentDifficulty(0, "difficulty peaceful"), "peaceful matches peaceful");
        check(!Mc264WorldOps.isIdempotentDifficulty(2, "/difficulty hard"), "normal != hard");
        check(!Mc264WorldOps.isIdempotentDifficulty(3, "/difficulty normal"), "hard != normal");
        check(!Mc264WorldOps.isIdempotentDifficulty(-1, "/difficulty normal"), "invalid current != normal");
        check(!Mc264WorldOps.tryHandleIdempotentDifficulty(null, "/difficulty normal"), "null srv fails closed");
        check(!Mc264WorldOps.tryHandleIdempotentDifficulty(null, null), "null srv+cmd fails closed");
        try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream("Mc264Adapter.class")) {
            check(is != null, "Mc264Adapter.class readable");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            int diffIdx = -1;
            int execIdx = -1;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (!mm.methodName().stringValue().equals("onServerCommand") || mm.code().isEmpty()) {
                    continue;
                }
                int pos = 0;
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        String desc = inv.type().stringValue();
                        if (owner.equals("com/marrow/mc264/Mc264WorldOps")
                            && name.equals("tryHandleIdempotentDifficulty")
                            && desc.equals("(Lnet/minecraft/server/MinecraftServer;Ljava/lang/String;)Z")) {
                            diffIdx = pos;
                        } else if (owner.equals("net/minecraft/commands/Commands")
                            && name.equals("performPrefixedCommand") && execIdx < 0) {
                            execIdx = pos;
                        }
                    }
                    pos++;
                }
            }
            check(diffIdx >= 0, "onServerCommand invokes Mc264WorldOps.tryHandleIdempotentDifficulty");
            check(execIdx > diffIdx, "tryHandleIdempotentDifficulty runs before Commands.performPrefixedCommand");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] failed reading Mc264Adapter.class", ioe);
        }

        // Fail-closed sync calls with null server / bad padding.
        byte[] menuOut = new byte[1];
        checkEq(1, Mc264WorldOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_OPEN_VANILLA_MENU,
            new byte[8], 8, menuOut, 1), "open_vanilla_menu null srv writes 1B");
        checkEq(0, menuOut[0], "open_vanilla_menu null srv returns false");
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_OPEN_VANILLA_MENU,
            new byte[4], 4, menuOut, 1), "open_vanilla_menu short req rejected");
        // #1589: SYNC_OP_OPEN_VANILLA_MENU_AT (921, server-only, mutating): 24 B -> 1 B.
        checkEq(921, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_OPEN_VANILLA_MENU_AT, "SYNC_OP_OPEN_VANILLA_MENU_AT == 921");
        checkEq(24, com.marrow.hostcore.ServerPolicyCodec.OPEN_VANILLA_MENU_AT_REQ_BYTES, "OPEN_VANILLA_MENU_AT_REQ_BYTES == 24");
        check(com.marrow.hostcore.ServerPolicyCodec.isServerPolicySyncOp(921), "isServerPolicySyncOp 921");
        checkEq(-1, Mc264WorldOps.syncOpenVanillaMenuAt(null, null, null, 24, menuOut, 1), "ovm_at null in");
        checkEq(-1, Mc264WorldOps.syncOpenVanillaMenuAt(null, null, new byte[23], 23, menuOut, 1), "ovm_at short in");
        checkEq(-1, Mc264WorldOps.syncOpenVanillaMenuAt(null, null, new byte[25], 25, menuOut, 1), "ovm_at long in");
        checkEq(-1, Mc264WorldOps.syncOpenVanillaMenuAt(null, null, new byte[24], 24, menuOut, 0), "ovm_at 0 outCap");
        byte[] ovmAtReq = new byte[24];
        PlayerOpsCodec.putLe32(ovmAtReq, 0, 7);
        ovmAtReq[4] = (byte) PlayerOpsCodec.VANILLA_MENU_CRAFTING;
        menuOut[0] = 9;
        checkEq(1, Mc264WorldOps.syncOpenVanillaMenuAt(null, null, ovmAtReq, 24, menuOut, 1), "ovm_at null srv writes 1B");
        checkEq(0, menuOut[0], "ovm_at null srv returns false");
        check(!Mc264WorldOps.isBlockMenuStillValid(null, null, null, null, null), "isBlockMenuStillValid null false");
        byte[] contOut = new byte[4];
        checkEq(4, Mc264WorldOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_COMPONENT_SET_CONTAINER,
            new byte[8], 8, contOut, 4), "component_set_container null srv writes 4B");
        checkEq(com.marrow.hostcore.ComponentInternBridge.META_ID_INVALID,
            PlayerOpsCodec.le32(contOut, 0), "component_set_container null srv returns META_ID_INVALID");

        Mc264DataResources dr = new Mc264DataResources(() -> null, () -> null);
        long rev0 = dr.clientRevision();
        dr.invalidateClient();
        checkEq(rev0 + 1L, dr.clientRevision(), "invalidateClient bumps clientRevision");

        testSyncSpawnEntityNbtPure();
        testItemCraftedPure();
        testChunkBlockEntitiesPure();
        testContainerInUsePure();
        testContainerNamePure();
        testCampfireInfoPure();
        testTrialSpawnerCooldownPure();
        testComparatorOutputSignalPure();
        testDebugInspectPure();
        testSignIsWaxedPure();
        testChunkTicketsPure();
        testPlayerItemCooldownPure();
        testBlockDestroyInfoPure();
        testClientClipPure();
        testBlockPlacementStateExPure();
        testBlockPropertiesPure();
        testClientPickInfoPure();
        testClientBlockRenderStackPure();
        testFurnaceAwardXpPure();
        testModContainerInfoPure();
        testAngerPiglinsPure();
        testDetachedContainersPure();
        if (ranDigBoot) {
            testChunkBlockEntitiesBootstrapped();
            ContainerInUseBootstrapChecks.run();
            ContainerNameBootstrapChecks.run();
            ChunkTicketBootstrapChecks.run();
            PlayerItemCooldownBootstrapChecks.run();
            CampfireInfoBootstrapChecks.run();
            TrialSpawnerCooldownBootstrapChecks.run();
            ComparatorOutputSignalBootstrapChecks.run();
            DebugInspectBootstrapChecks.run();
            BlockDestroyInfoBootstrapChecks.run();
            ClientClipBootstrapChecks.run();
            BlockPlacementStateExBootstrapChecks.run();
            BlockPropertiesBootstrapChecks.run();
            ClientPickInfoBootstrapChecks.run();
            ClientBlockRenderStackBootstrapChecks.run();
            SignIsWaxedBootstrapChecks.run();
            FurnaceAwardXpBootstrapChecks.run();
            ModContainerInfoBootstrapChecks.run();
            AngerPiglinsBootstrapChecks.run();
            DetachedContainerBootstrapChecks.run();
        }

        System.out.println("[Mc264WorldOpsTest] PASS (" + checks + " checks"
            + (ranNbt ? ", incl. NBT" : "; NBT skipped on compile-only CP")
            + (ranDigBoot ? ", incl. DigBootstrap" : "; DigBootstrap skipped on compile-only CP") + ")");
    }

    private static void testDetachedContainersPure() {
        Mc264DetachedContainers.reset();
        check(com.marrow.hostcore.DetachedContainerCodec.isDetachedContainerSyncOp(55), "dc op 55");
        check(com.marrow.hostcore.DetachedContainerCodec.isDetachedContainerSyncOp(56), "dc op 56");
        check(com.marrow.hostcore.DetachedContainerCodec.isDetachedContainerSyncOp(57), "dc op 57");
        check(com.marrow.hostcore.DetachedContainerCodec.isDetachedContainerSyncOp(58), "dc op 58");
        check(!com.marrow.hostcore.DetachedContainerCodec.isDetachedContainerSyncOp(54), "dc op 54 excluded");
        check(!com.marrow.hostcore.DetachedContainerCodec.isDetachedContainerSyncOp(59), "dc op 59 excluded");
        check(com.marrow.hostcore.DetachedContainerCodec.isValidPos(0.0, 64.0, -0.5), "dc valid pos");
        check(!com.marrow.hostcore.DetachedContainerCodec.isValidPos(Double.NaN, 0.0, 0.0), "dc NaN pos");
        check(!com.marrow.hostcore.DetachedContainerCodec.isValidPos(0.0, Double.POSITIVE_INFINITY, 0.0), "dc Inf pos");
        check(!com.marrow.hostcore.DetachedContainerCodec.isValidPos(30_000_001.0, 0.0, 0.0), "dc OOB pos");

        byte[] out1 = new byte[1];
        byte[] out2 = new byte[2];
        byte[] out16 = new byte[16];
        // Short requests and too-small outputs fail closed.
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264DetachedContainers.handleSyncCall(null, 55, new byte[55], 55, out1, 1), "dc open short");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264DetachedContainers.handleSyncCall(null, 55, new byte[56], 56, out1, 0), "dc open outCap 0");
        checkEq(1, Mc264DetachedContainers.handleSyncCall(null, 55, new byte[56], 56, out1, 1), "dc open null ad");
        checkEq(0, out1[0], "dc open null ad false");

        byte[] badSlotOpen = new byte[56];
        com.marrow.hostcore.HostCallCodec.putLe32(badSlotOpen, 0, 1024);
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264DetachedContainers.handleSyncCall(null, 55, badSlotOpen, 56, out1, 1), "dc open bad slot");

        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264DetachedContainers.handleSyncCall(null, 56, new byte[55], 55, out16, 16), "dc poll short");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264DetachedContainers.handleSyncCall(null, 56, new byte[56], 56, out16, 15), "dc poll small out");
        checkEq(16, Mc264DetachedContainers.handleSyncCall(null, 56, new byte[56], 56, out16, 16), "dc poll null ad");
        checkEq(com.marrow.hostcore.DetachedContainerCodec.POLL_STATUS_NONE, out16[0], "dc poll null ad none");

        byte[] closeReq = new byte[16];
        com.marrow.hostcore.HostCallCodec.putLe32(closeReq, 4, 1);
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264DetachedContainers.handleSyncCall(null, 57, closeReq, 16, out1, 1), "dc close bad pad");
        com.marrow.hostcore.HostCallCodec.putLe32(closeReq, 4, 0);
        checkEq(1, Mc264DetachedContainers.handleSyncCall(null, 57, closeReq, 16, out1, 1), "dc close null ad");
        checkEq(0, out1[0], "dc close null ad false");

        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264DetachedContainers.handleSyncCall(null, 58, new byte[11], 11, out2, 2), "dc sig short");
        checkEq(2, Mc264DetachedContainers.handleSyncCall(null, 58, new byte[12], 12, out2, 2), "dc sig empty");
        checkEq(com.marrow.hostcore.DetachedContainerCodec.SIGNAL_STATUS_NONE, out2[0], "dc sig empty none");
        Mc264DetachedContainers.clearSlot(null, 0);
        Mc264DetachedContainers.reset();
    }

    private static final class DetachedContainerBootstrapChecks {
        private static final class ClickStubLevel extends net.minecraft.server.level.ServerLevel {
            ClickStubLevel() { super(null, null, null, null, null, null, null, false); }
            @Override public net.minecraft.world.flag.FeatureFlagSet enabledFeatures() {
                return net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS;
            }
        }
        private static byte[] writeTag(net.minecraft.nbt.CompoundTag tag) {
            try {
                java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                try (java.io.DataOutputStream dos = new java.io.DataOutputStream(baos)) {
                    net.minecraft.nbt.NbtIo.write(tag, dos);
                }
                return baos.toByteArray();
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
        }

        static void run() {
            Mc264DetachedContainers.reset();
            try {
                net.minecraft.core.RegistryAccess regs =
                    net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);

                // 1. Strict allowlist: 6 single blocks + all 17 vanilla shulker boxes; double-chest halves are 27 slots.
                check(Mc264DetachedContainers.resolveKind(Blocks.CHEST.defaultBlockState())
                    == Mc264DetachedContainers.Kind.CHEST, "dc allow chest");
                check(Mc264DetachedContainers.resolveKind(
                    Blocks.CHEST.defaultBlockState().setValue(
                        net.minecraft.world.level.block.ChestBlock.TYPE,
                        net.minecraft.world.level.block.state.properties.ChestType.LEFT))
                    == Mc264DetachedContainers.Kind.CHEST, "dc allow chest left half");
                check(Mc264DetachedContainers.resolveKind(Blocks.TRAPPED_CHEST.defaultBlockState())
                    == Mc264DetachedContainers.Kind.TRAPPED_CHEST, "dc allow trapped chest");
                check(Mc264DetachedContainers.resolveKind(Blocks.BARREL.defaultBlockState())
                    == Mc264DetachedContainers.Kind.BARREL, "dc allow barrel");
                check(Mc264DetachedContainers.resolveKind(Blocks.HOPPER.defaultBlockState())
                    == Mc264DetachedContainers.Kind.HOPPER, "dc allow hopper");
                check(Mc264DetachedContainers.resolveKind(Blocks.DISPENSER.defaultBlockState())
                    == Mc264DetachedContainers.Kind.DISPENSER, "dc allow dispenser");
                check(Mc264DetachedContainers.resolveKind(Blocks.DROPPER.defaultBlockState())
                    == Mc264DetachedContainers.Kind.DROPPER, "dc allow dropper");
                int shulkerCount = 0;
                for (net.minecraft.world.level.block.Block b : BuiltInRegistries.BLOCK) {
                    if (Mc264DetachedContainers.resolveKind(b.defaultBlockState())
                        == Mc264DetachedContainers.Kind.SHULKER_BOX) {
                        shulkerCount++;
                    }
                }
                checkEq(17, shulkerCount, "dc allow all 17 vanilla shulker boxes");
                check(Mc264DetachedContainers.resolveKind(Blocks.AIR.defaultBlockState()) == null, "dc reject air");
                check(Mc264DetachedContainers.resolveKind(Blocks.FURNACE.defaultBlockState()) == null, "dc reject furnace");
                check(Mc264DetachedContainers.resolveKind(Blocks.BREWING_STAND.defaultBlockState()) == null, "dc reject brewing stand");
                check(Mc264DetachedContainers.resolveKind(Blocks.COMMAND_BLOCK.defaultBlockState()) == null, "dc reject command block");
                check(Mc264DetachedContainers.resolveKind(Blocks.ENDER_CHEST.defaultBlockState()) == null, "dc reject ender chest");
                check(Mc264DetachedContainers.resolveStateByIdStrict(-1) == null, "dc reject neg stateId");
                check(Mc264DetachedContainers.resolveStateByIdStrict(Integer.MAX_VALUE) == null, "dc reject oob stateId");

                // 2. Shulker-in-shulker prevention on DetachedBacking.
                Mc264DetachedContainers.DetachedBacking shulkerBack =
                    new Mc264DetachedContainers.DetachedBacking(Mc264DetachedContainers.Kind.SHULKER_BOX);
                check(!shulkerBack.canPlaceItem(0, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SHULKER_BOX)),
                    "dc shulker rejects shulker");
                check(shulkerBack.canPlaceItem(0, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND)),
                    "dc shulker accepts diamond");

                // 3. NBT load/save preserves custom name, lock, and item components; rejects bad NBT.
                net.minecraft.world.level.block.state.BlockState chestState = Blocks.CHEST.defaultBlockState();
                net.minecraft.world.level.block.entity.ChestBlockEntity src =
                    new net.minecraft.world.level.block.entity.ChestBlockEntity(net.minecraft.core.BlockPos.ZERO, chestState);
                net.minecraft.world.item.ItemStack namedDiamond =
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 7);
                namedDiamond.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("Ship Gem"));
                src.setItem(0, namedDiamond);
                net.minecraft.nbt.CompoundTag srcTag = src.saveWithoutMetadata(regs);
                srcTag.putString("CustomName", "Deck Chest");
                net.minecraft.nbt.CompoundTag lockTag = new net.minecraft.nbt.CompoundTag();
                lockTag.putString("items", "minecraft:tripwire_hook");
                srcTag.put("lock", lockTag);
                byte[] chestBytes = writeTag(srcTag);

                var loaded = Mc264DetachedContainers.loadUnplaced(
                    Mc264DetachedContainers.Kind.CHEST, chestState, chestBytes, regs);
                check(loaded != null, "dc load valid chest");
                check(loaded.isLocked(), "dc lock preserved");
                check("Deck Chest".equals(loaded.getDisplayName().getString()), "dc custom name preserved");
                checkEq(7, loaded.getItem(0).getCount(), "dc item count preserved");
                check("Ship Gem".equals(loaded.getItem(0).getHoverName().getString()), "dc item component preserved");

                // Reject empty, truncated, trailing byte, and mismatched id.
                check(Mc264DetachedContainers.loadUnplaced(
                    Mc264DetachedContainers.Kind.CHEST, chestState, new byte[0], regs) == null, "dc reject empty nbt");
                check(Mc264DetachedContainers.loadUnplaced(
                    Mc264DetachedContainers.Kind.CHEST, chestState, new byte[] { 0x0A, 0x00 }, regs) == null, "dc reject truncated nbt");
                byte[] trailing = java.util.Arrays.copyOf(chestBytes, chestBytes.length + 1);
                check(Mc264DetachedContainers.loadUnplaced(
                    Mc264DetachedContainers.Kind.CHEST, chestState, trailing, regs) == null, "dc reject trailing byte");
                net.minecraft.nbt.CompoundTag wrongId = new net.minecraft.nbt.CompoundTag();
                wrongId.putString("id", "minecraft:furnace");
                check(Mc264DetachedContainers.loadUnplaced(
                    Mc264DetachedContainers.Kind.CHEST, chestState, writeTag(wrongId), regs) == null, "dc reject wrong id");

                // 3b. #1993: strict NBT & Items decoding (no silently dropped stacks; all 7 kinds accept valid NBT).
                {
                    net.minecraft.world.level.block.state.BlockState[] validStates = {
                        Blocks.CHEST.defaultBlockState(),
                        Blocks.TRAPPED_CHEST.defaultBlockState(),
                        Blocks.BARREL.defaultBlockState(),
                        Blocks.SHULKER_BOX.defaultBlockState(),
                        Blocks.HOPPER.defaultBlockState(),
                        Blocks.DISPENSER.defaultBlockState(),
                        Blocks.DROPPER.defaultBlockState(),
                    };
                    byte[] emptyCompound = writeTag(new net.minecraft.nbt.CompoundTag());
                    for (var vs : validStates) {
                        var vk = Mc264DetachedContainers.resolveKind(vs);
                        check(Mc264DetachedContainers.loadUnplaced(vk, vs, emptyCompound, regs) != null,
                            "i1993: empty compound valid for " + vk);
                        var vbe = Mc264DetachedContainers.createUnplaced(vk, vs);
                        vbe.setItem(0, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.APPLE, 2));
                        var vLoaded = Mc264DetachedContainers.loadUnplaced(vk, vs, writeTag(vbe.saveWithoutMetadata(regs)), regs);
                        check(vLoaded != null && vLoaded.getItem(0).getCount() == 2,
                            "i1993: populated valid for " + vk);
                    }
                    var barrelState = Blocks.BARREL.defaultBlockState();
                    var bk = Mc264DetachedContainers.Kind.BARREL;
                    java.util.function.Function<net.minecraft.nbt.CompoundTag, byte[]> wrapOne = item -> {
                        var root = new net.minecraft.nbt.CompoundTag();
                        var list = new net.minecraft.nbt.ListTag();
                        list.add(item);
                        root.put("Items", list);
                        return writeTag(root);
                    };
                    // Unknown item ID.
                    var badId = new net.minecraft.nbt.CompoundTag();
                    badId.putByte("Slot", (byte) 0);
                    badId.putString("id", "minecraft:no_such_item");
                    badId.putInt("count", 1);
                    check(Mc264DetachedContainers.loadUnplaced(bk, barrelState, wrapOne.apply(badId), regs) == null, "i1993: reject unknown item");
                    // Air item in Items.
                    var airItem = new net.minecraft.nbt.CompoundTag();
                    airItem.putByte("Slot", (byte) 0);
                    airItem.putString("id", "minecraft:air");
                    airItem.putInt("count", 1);
                    check(Mc264DetachedContainers.loadUnplaced(bk, barrelState, wrapOne.apply(airItem), regs) == null, "i1993: reject air item");
                    // Unknown component & malformed component value.
                    var badComp = new net.minecraft.nbt.CompoundTag();
                    badComp.putByte("Slot", (byte) 0);
                    badComp.putString("id", "minecraft:diamond");
                    badComp.putInt("count", 1);
                    var comps1 = new net.minecraft.nbt.CompoundTag();
                    comps1.putInt("minecraft:no_such_component", 1);
                    badComp.put("components", comps1);
                    check(Mc264DetachedContainers.loadUnplaced(bk, barrelState, wrapOne.apply(badComp), regs) == null, "i1993: reject unknown component");
                    var badCompVal = new net.minecraft.nbt.CompoundTag();
                    badCompVal.putByte("Slot", (byte) 0);
                    badCompVal.putString("id", "minecraft:diamond_pickaxe");
                    badCompVal.putInt("count", 1);
                    var comps2 = new net.minecraft.nbt.CompoundTag();
                    comps2.putString("minecraft:damage", "not_an_int");
                    badCompVal.put("components", comps2);
                    check(Mc264DetachedContainers.loadUnplaced(bk, barrelState, wrapOne.apply(badCompVal), regs) == null, "i1993: reject bad component value");
                    // Out-of-range counts (0, -1, 100).
                    for (int badCount : new int[] { 0, -1, 100 }) {
                        var bc = new net.minecraft.nbt.CompoundTag();
                        bc.putByte("Slot", (byte) 0);
                        bc.putString("id", "minecraft:diamond");
                        bc.putInt("count", badCount);
                        check(Mc264DetachedContainers.loadUnplaced(bk, barrelState, wrapOne.apply(bc), regs) == null, "i1993: reject count " + badCount);
                    }
                    // Out-of-range Slot (-1b, 27b on barrel, 5b on hopper).
                    for (byte badSlot : new byte[] { (byte) -1, (byte) 27 }) {
                        var bs = new net.minecraft.nbt.CompoundTag();
                        bs.putByte("Slot", badSlot);
                        bs.putString("id", "minecraft:diamond");
                        bs.putInt("count", 1);
                        check(Mc264DetachedContainers.loadUnplaced(bk, barrelState, wrapOne.apply(bs), regs) == null, "i1993: reject slot " + badSlot);
                    }
                    var hopSlot = new net.minecraft.nbt.CompoundTag();
                    hopSlot.putByte("Slot", (byte) 5);
                    hopSlot.putString("id", "minecraft:diamond");
                    hopSlot.putInt("count", 1);
                    check(Mc264DetachedContainers.loadUnplaced(Mc264DetachedContainers.Kind.HOPPER,
                        Blocks.HOPPER.defaultBlockState(), wrapOne.apply(hopSlot), regs) == null, "i1993: reject hopper slot 5");
                    // Duplicate Slot.
                    var dupRoot = new net.minecraft.nbt.CompoundTag();
                    var dupList = new net.minecraft.nbt.ListTag();
                    for (int d = 0; d < 2; d++) {
                        var di = new net.minecraft.nbt.CompoundTag();
                        di.putByte("Slot", (byte) 0);
                        di.putString("id", "minecraft:diamond");
                        di.putInt("count", 1 + d);
                        dupList.add(di);
                    }
                    dupRoot.put("Items", dupList);
                    check(Mc264DetachedContainers.loadUnplaced(bk, barrelState, writeTag(dupRoot), regs) == null, "i1993: reject duplicate slot");
                    // Non-list Items & non-compound list entry.
                    var nonList = new net.minecraft.nbt.CompoundTag();
                    nonList.putInt("Items", 123);
                    check(Mc264DetachedContainers.loadUnplaced(bk, barrelState, writeTag(nonList), regs) == null, "i1993: reject non-list Items");
                    var nonCompRoot = new net.minecraft.nbt.CompoundTag();
                    var nonCompList = new net.minecraft.nbt.ListTag();
                    nonCompList.add(net.minecraft.nbt.StringTag.valueOf("bad"));
                    nonCompRoot.put("Items", nonCompList);
                    check(Mc264DetachedContainers.loadUnplaced(bk, barrelState, writeTag(nonCompRoot), regs) == null, "i1993: reject non-compound entry");
                    // Non-string id tag.
                    var nonStrId = new net.minecraft.nbt.CompoundTag();
                    nonStrId.putInt("id", 7);
                    check(Mc264DetachedContainers.loadUnplaced(bk, barrelState, writeTag(nonStrId), regs) == null, "i1993: reject non-string id");
                }

                // 4. Unrolled LootTable detected and computeSignal returns 0 without rolling.
                net.minecraft.nbt.CompoundTag lootTag = new net.minecraft.nbt.CompoundTag();
                lootTag.putString("LootTable", "minecraft:chests/simple_dungeon");
                lootTag.putLong("LootTableSeed", 12345L);
                byte[] lootBytes = writeTag(lootTag);
                var lootBe = Mc264DetachedContainers.loadUnplaced(
                    Mc264DetachedContainers.Kind.CHEST, chestState, lootBytes, regs);
                check(lootBe != null && lootBe.getLootTable() != null, "dc detects unrolled loot table");
                checkEq(0, Mc264DetachedContainers.computeSignal(chestState, lootBytes, regs), "dc loot signal 0");

                // 5. Comparator signals on empty, partial, and full hopper (5 slots).
                net.minecraft.world.level.block.state.BlockState hopperState = Blocks.HOPPER.defaultBlockState();
                net.minecraft.world.level.block.entity.HopperBlockEntity hop =
                    new net.minecraft.world.level.block.entity.HopperBlockEntity(net.minecraft.core.BlockPos.ZERO, hopperState);
                checkEq(0, Mc264DetachedContainers.computeSignal(hopperState, writeTag(hop.saveWithoutMetadata(regs)), regs),
                    "dc hopper empty sig 0");
                hop.setItem(0, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 1));
                checkEq(1, Mc264DetachedContainers.computeSignal(hopperState, writeTag(hop.saveWithoutMetadata(regs)), regs),
                    "dc hopper 1 item sig 1");
                for (int i = 0; i < 5; i++) {
                    hop.setItem(i, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 64));
                }
                checkEq(15, Mc264DetachedContainers.computeSignal(hopperState, writeTag(hop.saveWithoutMetadata(regs)), regs),
                    "dc hopper full sig 15");
                checkEq(-1, Mc264DetachedContainers.computeSignal(Blocks.FURNACE.defaultBlockState(), writeTag(new net.minecraft.nbt.CompoundTag()), regs),
                    "dc furnace sig -1");

                // 6. pollEntry state machine: TOO_SMALL keeps dirty + closed entry; multi-chunk commits on final chunk.
                Mc264DetachedContainers.EntryKey k = new Mc264DetachedContainers.EntryKey(2, 0L);
                Mc264DetachedContainers.DetachedBacking back =
                    new Mc264DetachedContainers.DetachedBacking(Mc264DetachedContainers.Kind.CHEST);
                back.loadFrom(loaded);
                Mc264DetachedContainers.Entry entry = new Mc264DetachedContainers.Entry(
                    k, Mc264DetachedContainers.Kind.CHEST, loaded, back, 0, null, 0.0, 64.0, 0.0);
                back.bind(entry);
                check(!entry.dirty, "dc initial load not dirty");
                check(Mc264DetachedContainers.putEntry(entry), "dc putEntry");
                back.setItem(1, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.GOLD_INGOT, 3));
                check(entry.dirty, "dc setItem marks dirty");

                // closeEntry keeps dirty entry for one final poll.
                check(Mc264DetachedContainers.closeEntry(k), "dc close dirty returns true");
                check(Mc264DetachedContainers.getEntryForTest(k) == entry, "dc dirty entry kept after close");

                // TOO_SMALL copies nothing and keeps entry.
                byte[] out = new byte[16 + 32];
                java.util.Arrays.fill(out, (byte) 0x77);
                int rcSmall = Mc264DetachedContainers.pollEntry(k, 0, null, 0.0, 64.0, 0.0, 4, 0, 0L, regs, out, out.length);
                checkEq(16, rcSmall, "dc poll too small hdr only");
                checkEq(com.marrow.hostcore.DetachedContainerCodec.POLL_STATUS_TOO_SMALL, out[0], "dc poll too small status");
                checkEq(0, out[1], "dc poll too small closed");
                checkEq(0x77, out[16] & 0xFF, "dc poll too small untouched payload");
                int need = com.marrow.hostcore.HostCallCodec.getLe32(out, 4);
                check(need > 32, "dc encoded len > 32 for multi-chunk test");
                check(Mc264DetachedContainers.getEntryForTest(k) == entry, "dc entry kept after too small");

                // Multi-chunk transfer using 32-byte payload window; entry stays alive until final chunk!
                byte[] assembled = new byte[need];
                int off = 0;
                long gen = 0L;
                while (off < need) {
                    int rc = Mc264DetachedContainers.pollEntry(k, 0, null, 0.0, 64.0, 0.0, need, off, gen, regs, out, 16 + 32);
                    check(rc > 16, "dc poll chunk progress");
                    checkEq(com.marrow.hostcore.DetachedContainerCodec.POLL_STATUS_OK, out[0], "dc poll chunk ok");
                    gen = com.marrow.hostcore.HostCallCodec.getLe64(out, 8);
                    int n = rc - 16;
                    System.arraycopy(out, 16, assembled, off, n);
                    off += n;
                    if (off < need) {
                        check(entry.dirty && Mc264DetachedContainers.getEntryForTest(k) == entry,
                            "dc entry stays dirty before final chunk");
                    }
                }
                check(!entry.dirty && Mc264DetachedContainers.getEntryForTest(k) == null,
                    "dc entry cleared and removed on final chunk");
                var reloaded = Mc264DetachedContainers.loadUnplaced(
                    Mc264DetachedContainers.Kind.CHEST, chestState, assembled, regs);
                check(reloaded != null && reloaded.isLocked(), "dc reloaded lock preserved");
                checkEq(7, reloaded.getItem(0).getCount(), "dc reloaded slot 0");
                checkEq(3, reloaded.getItem(1).getCount(), "dc reloaded slot 1");

                // 7. Per-slot cap (256), global cap (1024), and clearSlot isolation.
                for (int slot = 0; slot < 4; slot++) {
                    for (int i = 0; i < 256; i++) {
                        Mc264DetachedContainers.Entry e = new Mc264DetachedContainers.Entry(
                            new Mc264DetachedContainers.EntryKey(slot, i),
                            Mc264DetachedContainers.Kind.CHEST, loaded, back, 0, null, 0.0, 64.0, 0.0);
                        check(Mc264DetachedContainers.putEntry(e), "dc fill cap");
                    }
                    check(!Mc264DetachedContainers.hasCapacity(slot), "dc slot cap 256");
                }
                checkEq(1024, Mc264DetachedContainers.entryCountForTest(), "dc global 1024");
                check(!Mc264DetachedContainers.hasCapacity(9), "dc global cap blocks slot 9");
                Mc264DetachedContainers.clearSlot(null, 1);
                checkEq(768, Mc264DetachedContainers.entryCountForTest(), "dc clearSlot removes only slot 1");
                check(Mc264DetachedContainers.hasCapacity(9), "dc global cap freed");

                // 8. #1994: enforce MAX_NBT_BYTES at the detached menu boundary with exact item conservation.
                try {
                    Class<?> uc = Class.forName("sun.misc.Unsafe");
                    java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
                    uf.setAccessible(true);
                    Object unsafe = uf.get(null);
                    var stubLvl = ContainerInUseBootstrapChecks.alloc(unsafe, ClickStubLevel.class);
                    var hk = ContainerInUseBootstrapChecks.healthAccessor();
                    var sp1 = ContainerInUseBootstrapChecks.newTestPlayer(unsafe, stubLvl, 901, hk);
                    var sp2 = ContainerInUseBootstrapChecks.newTestPlayer(unsafe, stubLvl, 902, hk);
                    java.util.function.IntFunction<net.minecraft.world.item.ItemStack> mkBig = bytes -> {
                        var st = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.PAPER, 1);
                        var ct = new net.minecraft.nbt.CompoundTag();
                        ct.putByteArray("blob", new byte[bytes]);
                        st.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA,
                            net.minecraft.world.item.component.CustomData.of(ct));
                        return st;
                    };
                    var cState = Blocks.CHEST.defaultBlockState();
                    var cBe = Mc264DetachedContainers.createUnplaced(Mc264DetachedContainers.Kind.CHEST, cState);
                    var cBack = new Mc264DetachedContainers.DetachedBacking(Mc264DetachedContainers.Kind.CHEST);
                    var cKey = new Mc264DetachedContainers.EntryKey(7, 1994L);
                    var cEntry = new Mc264DetachedContainers.Entry(
                        cKey, Mc264DetachedContainers.Kind.CHEST, cBe, cBack, 0, null, 0.0, 64.0, 0.0);
                    cEntry.registries = regs;
                    cEntry.baseMetadataSmall = true;
                    cBack.bind(cEntry);
                    check(Mc264DetachedContainers.putEntry(cEntry), "i1994: putEntry");

                    var menu1 = cEntry.createMenu(11, sp1.getInventory());
                    var menu2 = cEntry.createMenu(12, sp2.getInventory());
                    var big15 = mkBig.apply(1_500_000);
                    var big07 = mkBig.apply(700_000);

                    // (a) PICKUP insert 1.5 MB fits under 2 MiB and pollEntry returns exact bytes.
                    menu1.setCarried(big15.copy());
                    menu1.clicked(0, 0, net.minecraft.world.inventory.ContainerInput.PICKUP, sp1);
                    check(menu1.getCarried().isEmpty() && cBack.getItem(0).getCount() == 1 && cEntry.dirty,
                        "i1994: 1.5 MB insert accepted");
                    int measured15 = Mc264DetachedContainers.measureEncodedWithinLimit(
                        cBe, regs, com.marrow.hostcore.DetachedContainerCodec.MAX_NBT_BYTES);
                    check(measured15 > 1_500_000 && measured15 <= com.marrow.hostcore.DetachedContainerCodec.MAX_NBT_BYTES,
                        "i1994: 1.5 MB measured within limit");
                    byte[] pOut = new byte[16 + com.marrow.hostcore.DetachedContainerCodec.SYNC_CHUNK_MAX];
                    byte[] got = new byte[measured15];
                    int pOff = 0;
                    long pGen = 0L;
                    while (pOff < measured15) {
                        int prc = Mc264DetachedContainers.pollEntry(
                            cKey, 0, null, 0.0, 64.0, 0.0, measured15, pOff, pGen, regs, pOut, pOut.length);
                        checkEq(com.marrow.hostcore.DetachedContainerCodec.POLL_STATUS_OK, pOut[0], "i1994: poll ok");
                        checkEq(measured15, com.marrow.hostcore.HostCallCodec.getLe32(pOut, 4), "i1994: poll len");
                        pGen = com.marrow.hostcore.HostCallCodec.getLe64(pOut, 8);
                        int pn = prc - 16;
                        System.arraycopy(pOut, 16, got, pOff, pn);
                        pOff += pn;
                    }
                    check(!cEntry.dirty && got.length == measured15, "i1994: poll returned exact bytes");

                    // (b) PICKUP insert 0.7 MB into slot 1 -> > 2 MiB -> rolled back with exact conservation.
                    long revBefore = cEntry.dirtyRev;
                    menu1.setCarried(big07.copy());
                    menu1.clicked(1, 0, net.minecraft.world.inventory.ContainerInput.PICKUP, sp1);
                    check(cBack.getItem(1).isEmpty() && cBack.getItem(0).getCount() == 1
                        && menu1.getCarried().getCount() == 1 && !cEntry.dirty && cEntry.dirtyRev == revBefore,
                        "i1994: PICKUP overflow rolled back");
                    menu1.setCarried(net.minecraft.world.item.ItemStack.EMPTY);

                    // (c) QUICK_MOVE (shift-click) 0.7 MB from player inv slot (menu slot 27 = inv slot 9) -> rolled back.
                    sp1.getInventory().setItem(9, big07.copy());
                    menu1.clicked(27, 0, net.minecraft.world.inventory.ContainerInput.QUICK_MOVE, sp1);
                    check(cBack.getItem(1).isEmpty() && sp1.getInventory().getItem(9).getCount() == 1 && !cEntry.dirty,
                        "i1994: QUICK_MOVE overflow rolled back");
                    sp1.getInventory().setItem(9, net.minecraft.world.item.ItemStack.EMPTY);

                    // (d) SWAP (hotbar 0) 0.7 MB into slot 1 -> rolled back.
                    sp1.getInventory().setItem(0, big07.copy());
                    menu1.clicked(1, 0, net.minecraft.world.inventory.ContainerInput.SWAP, sp1);
                    check(cBack.getItem(1).isEmpty() && sp1.getInventory().getItem(0).getCount() == 1 && !cEntry.dirty,
                        "i1994: SWAP overflow rolled back");
                    sp1.getInventory().setItem(0, net.minecraft.world.item.ItemStack.EMPTY);

                    // (e) QUICK_CRAFT (left-drag) 2x 0.7 MB across slots 1 and 2 -> rolled back.
                    menu1.setCarried(big07.copyWithCount(2));
                    menu1.clicked(-999, net.minecraft.world.inventory.AbstractContainerMenu.getQuickcraftMask(0, 0),
                        net.minecraft.world.inventory.ContainerInput.QUICK_CRAFT, sp1);
                    menu1.clicked(1, net.minecraft.world.inventory.AbstractContainerMenu.getQuickcraftMask(1, 0),
                        net.minecraft.world.inventory.ContainerInput.QUICK_CRAFT, sp1);
                    menu1.clicked(2, net.minecraft.world.inventory.AbstractContainerMenu.getQuickcraftMask(1, 0),
                        net.minecraft.world.inventory.ContainerInput.QUICK_CRAFT, sp1);
                    menu1.clicked(-999, net.minecraft.world.inventory.AbstractContainerMenu.getQuickcraftMask(2, 0),
                        net.minecraft.world.inventory.ContainerInput.QUICK_CRAFT, sp1);
                    check(cBack.getItem(1).isEmpty() && cBack.getItem(2).isEmpty()
                        && menu1.getCarried().getCount() == 2 && !cEntry.dirty,
                        "i1994: QUICK_CRAFT overflow rolled back");
                    menu1.setCarried(net.minecraft.world.item.ItemStack.EMPTY);

                    // (f) Second viewer sharing the same Entry is also blocked from overflowing.
                    menu2.setCarried(big07.copy());
                    menu2.clicked(1, 0, net.minecraft.world.inventory.ContainerInput.PICKUP, sp2);
                    check(cBack.getItem(1).isEmpty() && menu2.getCarried().getCount() == 1 && !cEntry.dirty,
                        "i1994: second viewer overflow rolled back");
                    menu2.setCarried(net.minecraft.world.item.ItemStack.EMPTY);

                    // (g) Extraction from a container already over MAX_NBT_BYTES is still allowed.
                    cBack.setItem(1, big07.copy());
                    menu1.clicked(1, 0, net.minecraft.world.inventory.ContainerInput.PICKUP, sp1);
                    check(cBack.getItem(1).isEmpty() && menu1.getCarried().getCount() == 1,
                        "i1994: extraction from over-limit container allowed");
                    menu1.setCarried(net.minecraft.world.item.ItemStack.EMPTY);

                    // (h) measureEncodedWithinLimit rejects oversized BE cleanly.
                    cBe.setItem(1, big07.copy());
                    checkEq(-1, Mc264DetachedContainers.measureEncodedWithinLimit(
                        cBe, regs, com.marrow.hostcore.DetachedContainerCodec.MAX_NBT_BYTES),
                        "i1994: measureEncodedWithinLimit returns -1 on overflow");
                } catch (Exception ex) {
                    throw new RuntimeException("i1994 test setup failed", ex);
                }
            } finally {
                Mc264DetachedContainers.reset();
            }
        }
    }

    private static byte[] blockDestroyReq(int playerId, int dim, int x, int y, int z) {
        byte[] req = new byte[com.marrow.hostcore.HostCallCodec.BLOCK_DESTROY_INFO_REQ_WIRE_BYTES];
        com.marrow.hostcore.HostCallCodec.putLe32(req, 0, playerId);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 4, dim);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 8, x);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 12, y);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 16, z);
        return req;
    }

    private static void testBlockDestroyInfoPure() {
        final int op = com.marrow.hostcore.HostCallCodec.HC_BLOCK_DESTROY_INFO;
        final int reqLen = com.marrow.hostcore.HostCallCodec.BLOCK_DESTROY_INFO_REQ_WIRE_BYTES;
        final int respLen = com.marrow.hostcore.HostCallCodec.BLOCK_DESTROY_INFO_RESP_WIRE_BYTES;
        checkEq(179, op, "bdi: HC_BLOCK_DESTROY_INFO == 179");
        check(com.marrow.hostcore.HostCallCodec.isHostCallOp(op), "bdi: in HostCallCodec range");
        checkEq(20, reqLen, "bdi: reqLen == 20");
        checkEq(10, respLen, "bdi: respLen == 10");

        byte[] req = blockDestroyReq(0, 0, 1, 64, 2);
        byte[] out = new byte[respLen];

        // Buffer-bound validation and unbound adapter.
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcBlockDestroyInfo(null, null, reqLen, out, respLen), "bdi: null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcBlockDestroyInfo(null, req, reqLen, null, respLen), "bdi: null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcBlockDestroyInfo(null, req, reqLen - 1, out, respLen), "bdi: short inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcBlockDestroyInfo(null, new byte[reqLen + 1], reqLen + 1, out, respLen), "bdi: long inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcBlockDestroyInfo(null, new byte[reqLen - 1], reqLen, out, respLen), "bdi: short backing in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264BlockOps.hcBlockDestroyInfo(null, req, reqLen, out, respLen - 1), "bdi: short outCap");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264BlockOps.hcBlockDestroyInfo(null, req, reqLen, new byte[respLen - 1], respLen), "bdi: short backing out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_UNBOUND,
            Mc264BlockOps.hcBlockDestroyInfo(null, req, reqLen, out, respLen), "bdi: null ad direct");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_UNBOUND,
            Mc264BlockOps.handleHostCall(null, op, req, reqLen, out, respLen), "bdi: null ad dispatch");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264BlockOps.encodeBlockDestroyInfo(null, null, null, null, out, respLen - 1), "bdi: encode short cap");
        out[0] = 1;
        checkEq(1, Mc264BlockOps.encodeBlockDestroyInfo(null, null, null, null, out, respLen), "bdi: encode null args len");
        checkEq(0, out[0], "bdi: encode null args absent");

        // Default ClientLookup.localPlayerGameMode() returns null (fail closed).
        Mc264BlockOps.ClientLookup stubLookup = new Mc264BlockOps.ClientLookup() {
            @Override public net.minecraft.world.level.Level levelForDim(int dim) { return null; }
            @Override public net.minecraft.world.entity.player.Player localPlayer() { return null; }
            @Override public boolean isClientThread() { return false; }
        };
        check(stubLookup.localPlayerGameMode() == null, "bdi: default localPlayerGameMode is null");

        // Bytecode contract: Mc264BlockOps & ClientLookup have zero net/minecraft/client/ refs,
        // handleHostCall dispatches hcBlockDestroyInfo, encodeBlockDestroyInfo uses getChunkNow +
        // blockActionRestricted + getDestroyProgress, and Mc264BlockOpsClient$1 calls getPlayerMode().
        for (String cls : new String[] { "Mc264BlockOps.class", "Mc264BlockOps$ClientLookup.class" }) {
            try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream(cls)) {
                check(is != null, "bdi: readable " + cls);
                java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
                boolean refsClient = false;
                for (java.lang.classfile.constantpool.PoolEntry pe : cm.constantPool()) {
                    if (pe instanceof java.lang.classfile.constantpool.ClassEntry ce
                        && ce.asInternalName().startsWith("net/minecraft/client/")) {
                        refsClient = true;
                        break;
                    }
                }
                check(!refsClient, "bdi: " + cls + " has zero net/minecraft/client/ refs");
                if (cls.equals("Mc264BlockOps.class")) {
                    boolean dispatches = false;
                    boolean callsChunkNow = false;
                    boolean callsRestricted = false;
                    boolean callsProgress = false;
                    for (java.lang.classfile.MethodModel mm : cm.methods()) {
                        if (mm.code().isEmpty()) continue;
                        String mn = mm.methodName().stringValue();
                        for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                            if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                String name = inv.name().stringValue();
                                if (mn.equals("handleHostCall") && name.equals("hcBlockDestroyInfo")) {
                                    dispatches = true;
                                } else if (mn.equals("encodeBlockDestroyInfo")) {
                                    if (name.equals("getChunkNow")) callsChunkNow = true;
                                    if (name.equals("blockActionRestricted")) callsRestricted = true;
                                    if (name.equals("getDestroyProgress")) callsProgress = true;
                                }
                            }
                        }
                    }
                    check(dispatches, "bdi: handleHostCall dispatches hcBlockDestroyInfo");
                    check(callsChunkNow, "bdi: encodeBlockDestroyInfo calls getChunkNow");
                    check(callsRestricted, "bdi: encodeBlockDestroyInfo calls blockActionRestricted");
                    check(callsProgress, "bdi: encodeBlockDestroyInfo calls getDestroyProgress");
                }
            } catch (java.io.IOException ioe) {
                throw new AssertionError("[Mc264WorldOpsTest] failed reading " + cls, ioe);
            }
        }
        try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream("Mc264BlockOpsClient$1.class")) {
            check(is != null, "bdi: readable Mc264BlockOpsClient$1.class");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean callsGetPlayerMode = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (!mm.methodName().stringValue().equals("localPlayerGameMode") || mm.code().isEmpty()) continue;
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                        && inv.owner().asInternalName().equals("net/minecraft/client/multiplayer/MultiPlayerGameMode")
                        && inv.name().stringValue().equals("getPlayerMode")
                        && inv.type().stringValue().equals("()Lnet/minecraft/world/level/GameType;")) {
                        callsGetPlayerMode = true;
                    }
                }
            }
            check(callsGetPlayerMode, "bdi: Mc264BlockOpsClient$1.localPlayerGameMode calls getPlayerMode");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] failed reading Mc264BlockOpsClient$1.class", ioe);
        }
    }

    /** Isolated so compile-only MARROW_MC264_CP never loads LocalPlayer, Blocks, or Bootstrap. */
    private static final class BlockDestroyInfoBootstrapChecks {
        private BlockDestroyInfoBootstrapChecks() {}

        private static final class StubFluidInteraction extends net.minecraft.world.entity.EntityFluidInteraction {
            boolean eyeInWater;

            @Override
            public boolean isEyeInFluid(net.minecraft.tags.TagKey<net.minecraft.world.level.material.Fluid> tag) {
                return eyeInWater && tag != null && Identifier.withDefaultNamespace("water").equals(tag.location());
            }
        }

        private static final class StubChunk extends net.minecraft.world.level.chunk.LevelChunk {
            Map<net.minecraft.core.BlockPos, BlockState> states;
            boolean empty;

            StubChunk() {
                super(null, null);
            }

            @Override public boolean isEmpty() { return empty; }

            @Override
            public BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                return states.getOrDefault(pos, Blocks.AIR.defaultBlockState());
            }
        }

        private static final class StubChunkCache extends net.minecraft.server.level.ServerChunkCache {
            Map<Long, net.minecraft.world.level.chunk.LevelChunk> loaded;

            StubChunkCache() {
                super(null, null, null, null, null, null, 0, 0, false, null);
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkNow(int cx, int cz) {
                return loaded.get(net.minecraft.world.level.ChunkPos.pack(cx, cz));
            }

            @Override
            public boolean hasChunk(int cx, int cz) {
                net.minecraft.world.level.chunk.LevelChunk c =
                    loaded.get(net.minecraft.world.level.ChunkPos.pack(cx, cz));
                return c != null && !c.isEmpty();
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkAccess getChunk(
                int cx, int cz, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load
            ) {
                throw new AssertionError("BDI unexpected synchronous getChunk(" + cx + ", " + cz + ", load=" + load + ")");
            }
        }

        private static final class StubLevel extends net.minecraft.server.level.ServerLevel {
            StubChunkCache cache;
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimKey;

            StubLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override public net.minecraft.server.level.ServerChunkCache getChunkSource() { return cache; }
            @Override public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension() { return dimKey; }
            @Override public int getMinY() { return -64; }
            @Override public int getHeight() { return 384; }

            @Override
            @SuppressWarnings("deprecation")
            public boolean hasChunk(int cx, int cz) {
                return cache.hasChunk(cx, cz);
            }

            @Override
            public BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                net.minecraft.world.level.chunk.LevelChunk c =
                    cache.getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
                if (c == null || c.isEmpty()) {
                    throw new AssertionError("BDI unexpected getBlockState on unloaded chunk at " + pos);
                }
                return c.getBlockState(pos);
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkAt(net.minecraft.core.BlockPos pos) {
                throw new AssertionError("BDI unexpected getChunkAt(" + pos + ")");
            }
        }

        private static StubFluidInteraction initPlayer(
            net.minecraft.world.entity.player.Player p,
            int id,
            net.minecraft.world.level.Level level
        ) throws Exception {
            StubFluidInteraction fi = new StubFluidInteraction();
            net.minecraft.world.entity.player.PlayerEquipment eq =
                new net.minecraft.world.entity.player.PlayerEquipment(p);
            net.minecraft.world.entity.player.Inventory inv =
                new net.minecraft.world.entity.player.Inventory(p, eq);
            net.minecraft.world.entity.player.Abilities ab =
                new net.minecraft.world.entity.player.Abilities();
            ab.mayBuild = true;
            net.minecraft.world.entity.ai.attributes.AttributeMap attrs =
                new net.minecraft.world.entity.ai.attributes.AttributeMap(
                    net.minecraft.world.entity.player.Player.createAttributes().build());
            ContainerInUseBootstrapChecks.setField(p, net.minecraft.world.entity.Entity.class, "id", id);
            ContainerInUseBootstrapChecks.setField(p, net.minecraft.world.entity.Entity.class, "level", level);
            ContainerInUseBootstrapChecks.setField(p, net.minecraft.world.entity.Entity.class, "onGround", true);
            ContainerInUseBootstrapChecks.setField(p, net.minecraft.world.entity.Entity.class, "removalReason", null);
            ContainerInUseBootstrapChecks.setField(p, net.minecraft.world.entity.Entity.class, "fluidInteraction", fi);
            ContainerInUseBootstrapChecks.setField(p, net.minecraft.world.entity.LivingEntity.class, "attributes", attrs);
            ContainerInUseBootstrapChecks.setField(p, net.minecraft.world.entity.LivingEntity.class, "activeEffects", new HashMap<>());
            ContainerInUseBootstrapChecks.setField(p, net.minecraft.world.entity.LivingEntity.class, "equipment", eq);
            ContainerInUseBootstrapChecks.setField(p, net.minecraft.world.entity.player.Player.class, "inventory", inv);
            ContainerInUseBootstrapChecks.setField(p, net.minecraft.world.entity.player.Player.class, "abilities", ab);
            return fi;
        }

        private static void checkAbsent(Mc264Adapter ad, int pid, int dim, int x, int y, int z, String label) {
            byte[] out = new byte[com.marrow.hostcore.HostCallCodec.BLOCK_DESTROY_INFO_RESP_WIRE_BYTES];
            out[0] = 1;
            int rc = Mc264BlockOps.handleHostCall(
                ad, com.marrow.hostcore.HostCallCodec.HC_BLOCK_DESTROY_INFO,
                blockDestroyReq(pid, dim, x, y, z), 20, out, out.length);
            checkEq(1, rc, label + " rc");
            checkEq(0, out[0] & 0xFF, label + " absent tag");
        }

        private static int checkPresent(
            Mc264Adapter ad, int pid, int dim, net.minecraft.core.BlockPos pos,
            BlockState expState, boolean expRestricted, boolean expNonpos, String label
        ) {
            byte[] out = new byte[com.marrow.hostcore.HostCallCodec.BLOCK_DESTROY_INFO_RESP_WIRE_BYTES];
            int rc = Mc264BlockOps.handleHostCall(
                ad, com.marrow.hostcore.HostCallCodec.HC_BLOCK_DESTROY_INFO,
                blockDestroyReq(pid, dim, pos.getX(), pos.getY(), pos.getZ()), 20, out, out.length);
            checkEq(10, rc, label + " rc");
            checkEq(1, out[0] & 0xFF, label + " present tag");
            int expFlags = (expRestricted ? com.marrow.hostcore.HostCallCodec.BLOCK_DESTROY_FLAG_RESTRICTED : 0)
                | (expNonpos ? com.marrow.hostcore.HostCallCodec.BLOCK_DESTROY_FLAG_NONPOSITIVE : 0);
            checkEq(expFlags, out[1] & 0xFF, label + " flags");
            checkEq(Block.getId(expState), com.marrow.hostcore.HostCallCodec.getLe32(out, 2), label + " stateId");
            return com.marrow.hostcore.HostCallCodec.getLe32(out, 6);
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] BlockDestroyInfoBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            if (!Mc264BlockOps.areItemComponentsBound()) {
                net.minecraft.core.HolderLookup.Provider worldLookup =
                    net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
                net.minecraft.core.HolderLookup.Provider reloadable =
                    net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
                for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> p
                    : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                    p.apply();
                }
            }

            Object unsafe = ContainerInUseBootstrapChecks.getUnsafe();
            java.nio.file.Path tmpClient = java.nio.file.Files.createTempDirectory("marrow-wops-bdi-c-");
            java.nio.file.Path tmpDed = java.nio.file.Files.createTempDirectory("marrow-wops-bdi-d-");
            HostCoreRuntime clientRt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpClient, HostAbi.MC_26_4_1, true, false, false);
            HostCoreRuntime dedRt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpDed, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter clientAd = new Mc264Adapter(clientRt);
                Mc264Adapter dedAd = new Mc264Adapter(dedRt);

                net.minecraft.core.BlockPos stonePos = new net.minecraft.core.BlockPos(1, 64, 2);
                net.minecraft.core.BlockPos dirtPos = new net.minecraft.core.BlockPos(2, 64, 2);
                net.minecraft.core.BlockPos bedrockPos = new net.minecraft.core.BlockPos(3, 64, 2);
                net.minecraft.core.BlockPos torchPos = new net.minecraft.core.BlockPos(4, 64, 2);
                net.minecraft.core.BlockPos airPos = new net.minecraft.core.BlockPos(5, 64, 2);
                net.minecraft.core.BlockPos negPos = new net.minecraft.core.BlockPos(-1, 64, -1);

                BlockState stone = Blocks.STONE.defaultBlockState();
                BlockState dirt = Blocks.DIRT.defaultBlockState();
                BlockState bedrock = Blocks.BEDROCK.defaultBlockState();
                BlockState torch = Blocks.TORCH.defaultBlockState();
                BlockState air = Blocks.AIR.defaultBlockState();

                StubChunk chunk00 = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                chunk00.states = new HashMap<>();
                chunk00.states.put(stonePos, stone);
                chunk00.states.put(dirtPos, dirt);
                chunk00.states.put(bedrockPos, bedrock);
                chunk00.states.put(torchPos, torch);
                chunk00.states.put(airPos, air);

                StubChunk chunkNeg = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                chunkNeg.states = new HashMap<>();
                chunkNeg.states.put(negPos, stone);

                StubChunk emptyChunk = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                emptyChunk.states = new HashMap<>();
                emptyChunk.empty = true;

                StubChunkCache cache = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunkCache.class);
                cache.loaded = new HashMap<>();
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(0, 0), chunk00);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(-1, -1), chunkNeg);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(2, 0), emptyChunk);

                StubLevel clientLevel = ContainerInUseBootstrapChecks.alloc(unsafe, StubLevel.class);
                clientLevel.cache = cache;
                clientLevel.dimKey = net.minecraft.world.level.Level.OVERWORLD;

                StubLevel otherLevel = ContainerInUseBootstrapChecks.alloc(unsafe, StubLevel.class);
                otherLevel.cache = cache;
                otherLevel.dimKey = net.minecraft.world.level.Level.OVERWORLD;

                net.minecraft.client.player.LocalPlayer lp =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.client.player.LocalPlayer.class);
                StubFluidInteraction lpFi = initPlayer(lp, 42, clientLevel);

                // Missing ClientLookup -> absent.
                Mc264BlockOps.setClientLookup(null);
                checkAbsent(clientAd, 0, 0, 1, 64, 2, "bdi: no lookup");

                final boolean[] onClient = { false };
                final net.minecraft.world.entity.player.Player[] activeLp = { lp };
                final net.minecraft.world.level.Level[] activeLvl = { clientLevel };
                final net.minecraft.world.level.GameType[] activeMode = { null };
                Mc264BlockOps.setClientLookup(new Mc264BlockOps.ClientLookup() {
                    @Override public net.minecraft.world.level.Level levelForDim(int dim) {
                        return dim == 0 ? activeLvl[0] : null;
                    }
                    @Override public net.minecraft.world.entity.player.Player localPlayer() { return activeLp[0]; }
                    @Override public boolean isClientThread() { return onClient[0]; }
                    @Override public net.minecraft.world.level.GameType localPlayerGameMode() { return activeMode[0]; }
                });

                // Off client thread, dedicated server off-thread, null GameType, null player, other player.
                checkAbsent(clientAd, 0, 0, 1, 64, 2, "bdi: off client thread");
                onClient[0] = true;
                checkAbsent(clientAd, 0, 0, 1, 64, 2, "bdi: null GameType");
                activeMode[0] = net.minecraft.world.level.GameType.SURVIVAL;
                checkAbsent(dedAd, 0, 0, 1, 64, 2, "bdi: dedicated server off-thread");
                activeLp[0] = null;
                checkAbsent(clientAd, 0, 0, 1, 64, 2, "bdi: null localPlayer");
                activeLp[0] = lp;
                checkAbsent(clientAd, 99, 0, 1, 64, 2, "bdi: other player on client");

                // Removed player, mismatched dim, mismatched player.level(), OOB, empty & unloaded chunk.
                ContainerInUseBootstrapChecks.setField(lp, net.minecraft.world.entity.Entity.class,
                    "removalReason", net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
                checkAbsent(clientAd, 0, 0, 1, 64, 2, "bdi: removed player");
                ContainerInUseBootstrapChecks.setField(lp, net.minecraft.world.entity.Entity.class,
                    "removalReason", null);
                checkAbsent(clientAd, 0, -1, 1, 64, 2, "bdi: mismatched dim -1");
                checkAbsent(clientAd, 0, 999, 1, 64, 2, "bdi: unknown dim 999");
                activeLvl[0] = otherLevel;
                checkAbsent(clientAd, 0, 0, 1, 64, 2, "bdi: mismatched player.level()");
                activeLvl[0] = clientLevel;
                checkAbsent(clientAd, 0, 0, 1, -65, 2, "bdi: below minY");
                checkAbsent(clientAd, 0, 0, 1, 320, 2, "bdi: above maxY");
                checkAbsent(clientAd, 0, 0, 30_000_001, 64, 2, "bdi: OOB X");
                checkAbsent(clientAd, 0, 0, 1, 64, -30_000_001, "bdi: OOB Z");
                checkAbsent(clientAd, 0, 0, 32, 64, 0, "bdi: empty chunk");
                checkAbsent(clientAd, 0, 0, 160, 64, 160, "bdi: unloaded chunk");

                // Survival: normal stone (LOCAL_PLAYER_ID and explicit 42), negative coords, air, bedrock, 0-hardness torch.
                float expStoneBare = 1.0f / 1.5f / 100.0f;
                int bits0 = checkPresent(clientAd, 0, 0, stonePos, stone, false, false, "bdi: surv stone local");
                checkNear(expStoneBare, Float.intBitsToFloat(bits0), "bdi: surv stone local prog");
                int bits42 = checkPresent(clientAd, 42, 0, stonePos, stone, false, false, "bdi: surv stone 42");
                checkNear(expStoneBare, Float.intBitsToFloat(bits42), "bdi: surv stone 42 prog");
                int bitsNeg = checkPresent(clientAd, 0, 0, negPos, stone, false, false, "bdi: surv neg coords");
                checkNear(expStoneBare, Float.intBitsToFloat(bitsNeg), "bdi: surv neg prog");
                int bitsBedrock = checkPresent(clientAd, 0, 0, bedrockPos, bedrock, false, true, "bdi: surv bedrock");
                checkEq(0, bitsBedrock, "bdi: bedrock +0.0 bits");
                int bitsTorch = checkPresent(clientAd, 0, 0, torchPos, torch, false, false, "bdi: surv torch");
                checkEq(0x7F80_0000, bitsTorch, "bdi: torch +Inf bits");
                int bitsAir = checkPresent(clientAd, 0, 0, airPos, air, false, false, "bdi: surv air");
                checkEq(0x7F80_0000, bitsAir, "bdi: air +Inf bits");

                // Survival: airborne (/ 5) and submerged (* SUBMERGED_MINING_SPEED = 0.2).
                ContainerInUseBootstrapChecks.setField(lp, net.minecraft.world.entity.Entity.class, "onGround", false);
                int bitsAirborne = checkPresent(clientAd, 0, 0, stonePos, stone, false, false, "bdi: airborne");
                checkNear(expStoneBare / 5.0f, Float.intBitsToFloat(bitsAirborne), "bdi: airborne prog");
                ContainerInUseBootstrapChecks.setField(lp, net.minecraft.world.entity.Entity.class, "onGround", true);
                lpFi.eyeInWater = true;
                float subMult = (float) lp.getAttributeValue(
                    net.minecraft.world.entity.ai.attributes.Attributes.SUBMERGED_MINING_SPEED);
                int bitsWater = checkPresent(clientAd, 0, 0, stonePos, stone, false, false, "bdi: underwater");
                checkNear(expStoneBare * subMult, Float.intBitsToFloat(bitsWater), "bdi: underwater prog");
                lpFi.eyeInWater = false;

                // Survival: custom DataComponents.TOOL patch (fast + correct, and zero-speed).
                net.minecraft.world.item.ItemStack fastStick =
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STICK);
                fastStick.set(net.minecraft.core.component.DataComponents.TOOL,
                    new net.minecraft.world.item.component.Tool(
                        List.of(net.minecraft.world.item.component.Tool.Rule.minesAndDrops(
                            net.minecraft.core.HolderSet.direct(BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.STONE)),
                            9.0f)),
                        1.0f, 1, true));
                lp.getInventory().setSelectedItem(fastStick);
                int bitsTool = checkPresent(clientAd, 0, 0, stonePos, stone, false, false, "bdi: custom TOOL");
                checkNear(9.0f / 1.5f / 30.0f, Float.intBitsToFloat(bitsTool), "bdi: custom TOOL prog");

                net.minecraft.world.item.ItemStack zeroStick =
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STICK);
                zeroStick.set(net.minecraft.core.component.DataComponents.TOOL,
                    new net.minecraft.world.item.component.Tool(List.of(), 0.0f, 1, true));
                lp.getInventory().setSelectedItem(zeroStick);
                checkEq(0, checkPresent(clientAd, 0, 0, stonePos, stone, false, true, "bdi: zero TOOL"),
                    "bdi: zero TOOL +0.0 bits");
                lp.getInventory().setSelectedItem(net.minecraft.world.item.ItemStack.EMPTY);

                // Survival: zero BLOCK_BREAK_SPEED on stone (0.0) and 0-hardness torch (0/0 = NaN -> +0.0).
                net.minecraft.world.entity.ai.attributes.AttributeInstance breakSpeedAttr =
                    lp.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.BLOCK_BREAK_SPEED);
                check(breakSpeedAttr != null, "bdi: BLOCK_BREAK_SPEED attr present");
                breakSpeedAttr.setBaseValue(0.0);
                checkEq(0, checkPresent(clientAd, 0, 0, stonePos, stone, false, true, "bdi: zero speed stone"),
                    "bdi: zero speed stone +0.0 bits");
                check(Float.isNaN(torch.getDestroyProgress(lp, clientLevel, torchPos)),
                    "bdi: vanilla 0-hardness at 0 speed yields NaN");
                checkEq(0, checkPresent(clientAd, 0, 0, torchPos, torch, false, true, "bdi: zero speed torch"),
                    "bdi: zero speed torch NaN folded to +0.0 bits");
                breakSpeedAttr.setBaseValue(1.0);

                // Adventure: empty hand denied; CAN_BREAK(stone) allows stone and denies dirt; mayBuild allows.
                activeMode[0] = net.minecraft.world.level.GameType.ADVENTURE;
                lp.getAbilities().mayBuild = false;
                checkNear(expStoneBare, Float.intBitsToFloat(
                    checkPresent(clientAd, 0, 0, stonePos, stone, true, false, "bdi: adv empty stone")),
                    "bdi: adv empty stone prog");

                net.minecraft.world.item.ItemStack canBreakStone =
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STICK);
                canBreakStone.set(net.minecraft.core.component.DataComponents.CAN_BREAK,
                    new net.minecraft.world.item.AdventureModePredicate(List.of(
                        net.minecraft.advancements.predicates.BlockPredicate.Builder.block()
                            .of(BuiltInRegistries.BLOCK, Blocks.STONE).build())));
                lp.getInventory().setSelectedItem(canBreakStone);
                checkPresent(clientAd, 0, 0, stonePos, stone, false, false, "bdi: adv CAN_BREAK stone allowed");
                checkPresent(clientAd, 0, 0, dirtPos, dirt, true, false, "bdi: adv CAN_BREAK dirt denied");
                // Unloaded chunk with CAN_BREAK held still returns absent without loading chunks.
                checkAbsent(clientAd, 0, 0, 160, 64, 160, "bdi: adv CAN_BREAK unloaded");

                // Spectator: always restricted, even with matching CAN_BREAK.
                activeMode[0] = net.minecraft.world.level.GameType.SPECTATOR;
                checkPresent(clientAd, 0, 0, stonePos, stone, true, false, "bdi: spectator restricted");

                // Adventure with mayBuild = true and Creative with empty hand: unrestricted.
                lp.getInventory().setSelectedItem(net.minecraft.world.item.ItemStack.EMPTY);
                lp.getAbilities().mayBuild = true;
                activeMode[0] = net.minecraft.world.level.GameType.ADVENTURE;
                checkPresent(clientAd, 0, 0, stonePos, stone, false, false, "bdi: adv mayBuild allowed");
                activeMode[0] = net.minecraft.world.level.GameType.CREATIVE;
                checkPresent(clientAd, 0, 0, stonePos, stone, false, false, "bdi: creative allowed");

                // Integrated / dedicated server thread: resolves ServerPlayer 42 & 99, never wildcards 0,
                // handles null gameMode, removed player, mismatched level, and stopping/stopped server.
                StubLevel serverLevel = ContainerInUseBootstrapChecks.alloc(unsafe, StubLevel.class);
                serverLevel.cache = cache;
                serverLevel.dimKey = net.minecraft.world.level.Level.OVERWORLD;

                net.minecraft.server.level.ServerPlayer sp42 =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.level.ServerPlayer.class);
                initPlayer(sp42, 42, serverLevel);
                net.minecraft.server.level.ServerPlayerGameMode gm42 =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.level.ServerPlayerGameMode.class);
                ContainerInUseBootstrapChecks.setField(gm42, net.minecraft.server.level.ServerPlayerGameMode.class,
                    "gameModeForPlayer", net.minecraft.world.level.GameType.ADVENTURE);
                sp42.getAbilities().mayBuild = false;
                ContainerInUseBootstrapChecks.setField(sp42, net.minecraft.server.level.ServerPlayer.class,
                    "gameMode", gm42);

                net.minecraft.server.level.ServerPlayer sp99 =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.level.ServerPlayer.class);
                initPlayer(sp99, 99, serverLevel);
                net.minecraft.server.level.ServerPlayerGameMode gm99 =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.level.ServerPlayerGameMode.class);
                ContainerInUseBootstrapChecks.setField(gm99, net.minecraft.server.level.ServerPlayerGameMode.class,
                    "gameModeForPlayer", net.minecraft.world.level.GameType.SURVIVAL);
                ContainerInUseBootstrapChecks.setField(sp99, net.minecraft.server.level.ServerPlayer.class,
                    "gameMode", gm99);

                net.minecraft.server.dedicated.DedicatedPlayerList plist =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.dedicated.DedicatedPlayerList.class);
                ContainerInUseBootstrapChecks.setField(plist, net.minecraft.server.players.PlayerList.class,
                    "players", List.of(sp42, sp99));

                net.minecraft.server.dedicated.DedicatedServer srv =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "playerList", plist);
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "levels", Map.of(net.minecraft.world.level.Level.OVERWORLD, serverLevel));
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", new Thread("marrow-bdi-other-server"));
                ContainerInUseBootstrapChecks.setField(clientAd, Mc264Adapter.class, "server", srv);
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "server", srv);

                // Integrated server on client thread: reads LocalPlayer (Creative, unrestricted), hides sp99.
                checkPresent(clientAd, 0, 0, stonePos, stone, false, false, "bdi: integ client reads lp");
                checkAbsent(clientAd, 99, 0, 1, 64, 2, "bdi: integ client hides sp99");
                checkAbsent(dedAd, 42, 0, 1, 64, 2, "bdi: ded off server thread");

                // Switch to server thread.
                onClient[0] = false;
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", Thread.currentThread());
                checkPresent(dedAd, 42, 0, stonePos, stone, true, false, "bdi: srv sp42 adv restricted");
                checkPresent(dedAd, 99, 0, stonePos, stone, false, false, "bdi: srv sp99 surv allowed");
                checkAbsent(dedAd, 0, 0, 1, 64, 2, "bdi: srv 0 no wildcard");
                checkAbsent(dedAd, 777, 0, 1, 64, 2, "bdi: srv missing 777");

                // Null ServerPlayerGameMode / null gameModeForPlayer / mismatched level / removed.
                ContainerInUseBootstrapChecks.setField(gm99, net.minecraft.server.level.ServerPlayerGameMode.class,
                    "gameModeForPlayer", null);
                checkAbsent(dedAd, 99, 0, 1, 64, 2, "bdi: srv null gameModeForPlayer");
                ContainerInUseBootstrapChecks.setField(sp99, net.minecraft.server.level.ServerPlayer.class,
                    "gameMode", null);
                checkAbsent(dedAd, 99, 0, 1, 64, 2, "bdi: srv null gameMode");
                ContainerInUseBootstrapChecks.setField(sp42, net.minecraft.world.entity.Entity.class,
                    "level", otherLevel);
                checkAbsent(dedAd, 42, 0, 1, 64, 2, "bdi: srv mismatched level");
                ContainerInUseBootstrapChecks.setField(sp42, net.minecraft.world.entity.Entity.class,
                    "level", serverLevel);
                ContainerInUseBootstrapChecks.setField(sp42, net.minecraft.world.entity.Entity.class,
                    "removalReason", net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
                checkAbsent(dedAd, 42, 0, 1, 64, 2, "bdi: srv removed player");
                ContainerInUseBootstrapChecks.setField(sp42, net.minecraft.world.entity.Entity.class,
                    "removalReason", null);

                // Stopping and stopped server -> absent.
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "serverStopping", true);
                checkAbsent(dedAd, 42, 0, 1, 64, 2, "bdi: srv stopping");
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "serverStopping", false);
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "serverStopped", true);
                checkAbsent(dedAd, 42, 0, 1, 64, 2, "bdi: srv stopped");
            } finally {
                Mc264BlockOps.setClientLookup(null);
                clientRt.shutdown();
                dedRt.shutdown();
                try {
                    java.nio.file.Files.deleteIfExists(tmpClient);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
                try {
                    java.nio.file.Files.deleteIfExists(tmpDed);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
            }
        }
    }

    private static byte[] clientClipReq(
        double ox, double oy, double oz,
        double dx, double dy, double dz,
        float maxDist, int blockMode, int fluidMode
    ) {
        byte[] req = new byte[com.marrow.hostcore.HostCallCodec.CLIENT_CLIP_REQ_WIRE_BYTES];
        com.marrow.hostcore.HostCallCodec.putLe64(req, 0, Double.doubleToRawLongBits(ox));
        com.marrow.hostcore.HostCallCodec.putLe64(req, 8, Double.doubleToRawLongBits(oy));
        com.marrow.hostcore.HostCallCodec.putLe64(req, 16, Double.doubleToRawLongBits(oz));
        com.marrow.hostcore.HostCallCodec.putLe64(req, 24, Double.doubleToRawLongBits(dx));
        com.marrow.hostcore.HostCallCodec.putLe64(req, 32, Double.doubleToRawLongBits(dy));
        com.marrow.hostcore.HostCallCodec.putLe64(req, 40, Double.doubleToRawLongBits(dz));
        com.marrow.hostcore.HostCallCodec.putLe32(req, 48, Float.floatToRawIntBits(maxDist));
        req[52] = (byte) blockMode;
        req[53] = (byte) fluidMode;
        return req;
    }

    private static void testClientClipPure() {
        final int op = com.marrow.hostcore.HostCallCodec.HC_CLIENT_CLIP;
        final int reqLen = com.marrow.hostcore.HostCallCodec.CLIENT_CLIP_REQ_WIRE_BYTES;
        final int respLen = com.marrow.hostcore.HostCallCodec.CLIENT_CLIP_RESP_WIRE_BYTES;
        checkEq(182, op, "cc: HC_CLIENT_CLIP == 182");
        checkEq(54, reqLen, "cc: reqLen == 54");
        checkEq(43, respLen, "cc: respLen == 43");
        check(com.marrow.hostcore.HostCallCodec.isHostCallOp(op), "cc: in HostCallCodec range");

        byte[] req = clientClipReq(0.5, 64.5, 0.5, 1.0, 0.0, 0.0, 5.0f,
            com.marrow.hostcore.HostCallCodec.CLIP_BLOCK_OUTLINE,
            com.marrow.hostcore.HostCallCodec.CLIP_FLUID_ANY);
        byte[] out = new byte[respLen];

        // Buffer bounds, invalid modes, and unbound adapter.
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcClientClip(null, null, reqLen, out, respLen), "cc: null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcClientClip(null, req, reqLen, null, respLen), "cc: null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcClientClip(null, req, reqLen - 1, out, respLen), "cc: short inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcClientClip(null, new byte[reqLen + 1], reqLen + 1, out, respLen), "cc: long inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcClientClip(null, new byte[reqLen - 1], reqLen, out, respLen), "cc: short backing in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264BlockOps.hcClientClip(null, req, reqLen, out, respLen - 1), "cc: short outCap");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264BlockOps.hcClientClip(null, req, reqLen, new byte[respLen - 1], respLen), "cc: short backing out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcClientClip(null, clientClipReq(0.5, 64.5, 0.5, 1.0, 0.0, 0.0, 5.0f, 2, 0), reqLen, out, respLen),
            "cc: bad blockMode 2");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcClientClip(null, clientClipReq(0.5, 64.5, 0.5, 1.0, 0.0, 0.0, 5.0f, 255, 0), reqLen, out, respLen),
            "cc: bad blockMode 255");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcClientClip(null, clientClipReq(0.5, 64.5, 0.5, 1.0, 0.0, 0.0, 5.0f, 0, 3), reqLen, out, respLen),
            "cc: bad fluidMode 3");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcClientClip(null, clientClipReq(0.5, 64.5, 0.5, 1.0, 0.0, 0.0, 5.0f, 0, 255), reqLen, out, respLen),
            "cc: bad fluidMode 255");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_UNBOUND,
            Mc264BlockOps.hcClientClip(null, req, reqLen, out, respLen), "cc: null ad direct");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_UNBOUND,
            Mc264BlockOps.handleHostCall(null, op, req, reqLen, out, respLen), "cc: null ad dispatch");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264BlockOps.encodeClientClip(null, null, 0, 0, 0, 1, 0, 0, 5.0f, 0, 0, out, respLen - 1),
            "cc: encode short cap");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.encodeClientClip(null, null, 0, 0, 0, 1, 0, 0, 5.0f, 2, 0, out, respLen),
            "cc: encode bad mode");
        out[0] = 1;
        checkEq(1, Mc264BlockOps.encodeClientClip(null, null, 0, 0, 0, 1, 0, 0, 5.0f, 0, 0, out, respLen),
            "cc: encode null level/camera len");
        checkEq(0, out[0], "cc: encode null level/camera absent");

        // Default ClientLookup.clientLevel() and cameraEntity() fail closed to null.
        Mc264BlockOps.ClientLookup stubLookup = new Mc264BlockOps.ClientLookup() {
            @Override public net.minecraft.world.level.Level levelForDim(int dim) { return null; }
            @Override public net.minecraft.world.entity.player.Player localPlayer() { return null; }
            @Override public boolean isClientThread() { return false; }
        };
        check(stubLookup.clientLevel() == null, "cc: default clientLevel is null");
        check(stubLookup.cameraEntity() == null, "cc: default cameraEntity is null");

        // Bytecode audit: zero reflection, zero getChunk/getChunkAt, dispatches hcClientClip,
        // calls getChunkNow + traverseBlocks + CollisionContext.of + clipWithInteractionOverride + getFluidShape.
        try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream("Mc264BlockOps.class")) {
            check(is != null, "cc: readable Mc264BlockOps.class");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean dispatches = false;
            boolean callsChunkNow = false;
            boolean callsTraverse = false;
            boolean callsCollisionCtxOf = false;
            boolean callsClipOverride = false;
            boolean callsFluidShape = false;
            boolean callsGetChunk = false;
            boolean callsReflect = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                String mn = mm.methodName().stringValue();
                boolean inClip = mn.equals("hcClientClip")
                    || mn.equals("encodeClientClip")
                    || mn.startsWith("lambda$encodeClientClip$");
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        if (mn.equals("handleHostCall") && name.equals("hcClientClip")) {
                            dispatches = true;
                        } else if (inClip) {
                            if (name.equals("getChunkNow")) callsChunkNow = true;
                            if (name.equals("traverseBlocks")) callsTraverse = true;
                            if (owner.equals("net/minecraft/world/phys/shapes/CollisionContext") && name.equals("of")) {
                                callsCollisionCtxOf = true;
                            }
                            if (name.equals("clipWithInteractionOverride")) callsClipOverride = true;
                            if (name.equals("getFluidShape")) callsFluidShape = true;
                            if (name.equals("getChunk") || name.equals("getChunkAt")) callsGetChunk = true;
                            if (owner.startsWith("java/lang/reflect/") || owner.equals("java/lang/Class")) {
                                callsReflect = true;
                            }
                        }
                    }
                }
            }
            check(dispatches, "cc: handleHostCall dispatches hcClientClip");
            check(callsChunkNow, "cc: encodeClientClip calls getChunkNow");
            check(callsTraverse, "cc: encodeClientClip calls traverseBlocks");
            check(callsCollisionCtxOf, "cc: encodeClientClip calls CollisionContext.of");
            check(callsClipOverride, "cc: encodeClientClip calls clipWithInteractionOverride");
            check(callsFluidShape, "cc: encodeClientClip calls getFluidShape");
            check(!callsGetChunk, "cc: encodeClientClip never calls getChunk/getChunkAt");
            check(!callsReflect, "cc: hcClientClip/encodeClientClip use zero reflection");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] failed reading Mc264BlockOps.class", ioe);
        }

        try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream("Mc264BlockOpsClient$1.class")) {
            check(is != null, "cc: readable Mc264BlockOpsClient$1.class");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean readsLevel = false;
            boolean callsCameraEntity = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                String mn = mm.methodName().stringValue();
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (mn.equals("clientLevel")
                        && ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                        && fi.name().stringValue().equals("level")) {
                        readsLevel = true;
                    }
                    if (mn.equals("cameraEntity")
                        && ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                        && inv.name().stringValue().equals("getCameraEntity")) {
                        callsCameraEntity = true;
                    }
                }
            }
            check(readsLevel, "cc: Mc264BlockOpsClient$1.clientLevel reads Minecraft.level");
            check(callsCameraEntity, "cc: Mc264BlockOpsClient$1.cameraEntity calls getCameraEntity");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] failed reading Mc264BlockOpsClient$1.class", ioe);
        }
    }

    /** Isolated so compile-only MARROW_MC264_CP never loads ClientLevel, LocalPlayer, Blocks, or Bootstrap. */
    private static final class ClientClipBootstrapChecks {
        private ClientClipBootstrapChecks() {}

        private record DecodedClip(
            boolean hit, boolean isFluid, boolean inside, int face,
            int x, int y, int z, int stateId, double px, double py, double pz
        ) {}

        private static final class StubChunk extends net.minecraft.world.level.chunk.LevelChunk {
            Map<net.minecraft.core.BlockPos, BlockState> states;
            boolean empty;

            StubChunk() {
                super(null, null);
            }

            @Override public boolean isEmpty() { return empty; }

            @Override
            public BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                return states.getOrDefault(pos, Blocks.AIR.defaultBlockState());
            }

            @Override
            public net.minecraft.world.level.material.FluidState getFluidState(net.minecraft.core.BlockPos pos) {
                return getBlockState(pos).getFluidState();
            }
        }

        private static final class StubClientChunkCache extends net.minecraft.client.multiplayer.ClientChunkCache {
            Map<Long, net.minecraft.world.level.chunk.LevelChunk> loaded;

            StubClientChunkCache() {
                super(null, 0);
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkNow(int cx, int cz) {
                return loaded.get(net.minecraft.world.level.ChunkPos.pack(cx, cz));
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunk(
                int cx, int cz, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load
            ) {
                throw new AssertionError("CC unexpected getChunk(" + cx + ", " + cz + ", load=" + load + ")");
            }
        }

        private static final class StubClientLevel extends net.minecraft.client.multiplayer.ClientLevel {
            StubClientChunkCache cache;
            boolean clientSide;

            StubClientLevel() {
                super(null, null, null, null, 0, 0, null, 0);
            }

            @Override public net.minecraft.client.multiplayer.ClientChunkCache getChunkSource() { return cache; }
            @Override public boolean isClientSide() { return clientSide; }
            @Override public int getMinY() { return -64; }
            @Override public int getHeight() { return 384; }

            @Override
            public BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                if (isOutsideBuildHeight(pos)) {
                    return Blocks.VOID_AIR.defaultBlockState();
                }
                net.minecraft.world.level.chunk.LevelChunk c =
                    cache.getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
                if (c == null || c.isEmpty()) {
                    throw new AssertionError("CC unexpected getBlockState on unloaded chunk at " + pos);
                }
                return c.getBlockState(pos);
            }

            @Override
            public net.minecraft.world.level.material.FluidState getFluidState(net.minecraft.core.BlockPos pos) {
                if (isOutsideBuildHeight(pos)) {
                    return net.minecraft.world.level.material.Fluids.EMPTY.defaultFluidState();
                }
                net.minecraft.world.level.chunk.LevelChunk c =
                    cache.getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
                if (c == null || c.isEmpty()) {
                    throw new AssertionError("CC unexpected getFluidState on unloaded chunk at " + pos);
                }
                return c.getFluidState(pos);
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkAt(net.minecraft.core.BlockPos pos) {
                throw new AssertionError("CC unexpected getChunkAt(" + pos + ")");
            }
        }

        private static void checkAbsent(
            Mc264Adapter ad,
            double ox, double oy, double oz,
            double dx, double dy, double dz,
            float maxDist, int bm, int fm, String msg
        ) {
            byte[] req = clientClipReq(ox, oy, oz, dx, dy, dz, maxDist, bm, fm);
            byte[] out = new byte[com.marrow.hostcore.HostCallCodec.CLIENT_CLIP_RESP_WIRE_BYTES];
            out[0] = 1;
            int rc = Mc264BlockOps.handleHostCall(
                ad, com.marrow.hostcore.HostCallCodec.HC_CLIENT_CLIP, req, req.length, out, out.length);
            checkEq(1, rc, msg + " (rc)");
            checkEq(0, out[0] & 0xFF, msg + " (absent tag)");
        }

        private static DecodedClip callPresent(
            Mc264Adapter ad,
            double ox, double oy, double oz,
            double dx, double dy, double dz,
            float maxDist, int bm, int fm, String msg
        ) {
            byte[] req = clientClipReq(ox, oy, oz, dx, dy, dz, maxDist, bm, fm);
            byte[] out = new byte[com.marrow.hostcore.HostCallCodec.CLIENT_CLIP_RESP_WIRE_BYTES];
            int rc = Mc264BlockOps.handleHostCall(
                ad, com.marrow.hostcore.HostCallCodec.HC_CLIENT_CLIP, req, req.length, out, out.length);
            checkEq(43, rc, msg + " (rc)");
            checkEq(1, out[0] & 0xFF, msg + " (present tag)");
            int flags = out[1] & 0xFF;
            checkEq(0, flags & ~0x07, msg + " (reserved flag bits zero)");
            return new DecodedClip(
                (flags & com.marrow.hostcore.HostCallCodec.CLIENT_CLIP_FLAG_HIT) != 0,
                (flags & com.marrow.hostcore.HostCallCodec.CLIENT_CLIP_FLAG_FLUID) != 0,
                (flags & com.marrow.hostcore.HostCallCodec.CLIENT_CLIP_FLAG_INSIDE) != 0,
                out[2] & 0xFF,
                com.marrow.hostcore.HostCallCodec.getLe32(out, 3),
                com.marrow.hostcore.HostCallCodec.getLe32(out, 7),
                com.marrow.hostcore.HostCallCodec.getLe32(out, 11),
                com.marrow.hostcore.HostCallCodec.getLe32(out, 15),
                Double.longBitsToDouble(com.marrow.hostcore.HostCallCodec.getLe64(out, 19)),
                Double.longBitsToDouble(com.marrow.hostcore.HostCallCodec.getLe64(out, 27)),
                Double.longBitsToDouble(com.marrow.hostcore.HostCallCodec.getLe64(out, 35))
            );
        }

        private static void checkMiss(DecodedClip d, String msg) {
            check(!d.hit(), msg + " (hit=false)");
            check(!d.isFluid(), msg + " (isFluid=false)");
            check(!d.inside(), msg + " (inside=false)");
            checkEq(255, d.face(), msg + " (face=255)");
            checkEq(0, d.x(), msg + " (x=0)");
            checkEq(0, d.y(), msg + " (y=0)");
            checkEq(0, d.z(), msg + " (z=0)");
            checkEq(0, d.stateId(), msg + " (stateId=0)");
            check(d.px() == 0.0 && d.py() == 0.0 && d.pz() == 0.0, msg + " (pos=0)");
        }

        private static void checkMatchesVanilla(
            DecodedClip got,
            net.minecraft.world.level.Level level,
            net.minecraft.world.entity.Entity camera,
            double ox, double oy, double oz,
            double dx, double dy, double dz,
            float maxDist,
            net.minecraft.world.level.ClipContext.Block bm,
            net.minecraft.world.level.ClipContext.Fluid fm,
            String msg
        ) {
            double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
            double dist = Math.min((double) maxDist, (double) com.marrow.hostcore.HostCallCodec.CLIENT_CLIP_MAX_DIST);
            net.minecraft.world.phys.Vec3 from = new net.minecraft.world.phys.Vec3(ox, oy, oz);
            net.minecraft.world.phys.Vec3 to = new net.minecraft.world.phys.Vec3(
                ox + (dx / len) * dist, oy + (dy / len) * dist, oz + (dz / len) * dist);
            net.minecraft.world.phys.BlockHitResult van = level.clip(
                new net.minecraft.world.level.ClipContext(from, to, bm, fm, camera));
            if (van.getType() == net.minecraft.world.phys.HitResult.Type.MISS) {
                checkMiss(got, msg + " vs vanilla MISS");
                return;
            }
            check(got.hit(), msg + " vs vanilla HIT");
            checkEq(van.getBlockPos().getX(), got.x(), msg + " x");
            checkEq(van.getBlockPos().getY(), got.y(), msg + " y");
            checkEq(van.getBlockPos().getZ(), got.z(), msg + " z");
            checkEq(van.getDirection().get3DDataValue(), got.face(), msg + " face");
            check(van.isInside() == got.inside(), msg + " inside");
            check(Math.abs(van.getLocation().x - got.px()) < 1e-12, msg + " px");
            check(Math.abs(van.getLocation().y - got.py()) < 1e-12, msg + " py");
            check(Math.abs(van.getLocation().z - got.pz()) < 1e-12, msg + " pz");
        }

        private static StubChunk newChunk(Object unsafe) throws Exception {
            StubChunk c = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
            c.states = new HashMap<>();
            return c;
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] ClientClipBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            final int COLLIDER = com.marrow.hostcore.HostCallCodec.CLIP_BLOCK_COLLIDER;
            final int OUTLINE = com.marrow.hostcore.HostCallCodec.CLIP_BLOCK_OUTLINE;
            final int F_NONE = com.marrow.hostcore.HostCallCodec.CLIP_FLUID_NONE;
            final int F_SRC = com.marrow.hostcore.HostCallCodec.CLIP_FLUID_SOURCE_ONLY;
            final int F_ANY = com.marrow.hostcore.HostCallCodec.CLIP_FLUID_ANY;
            final var V_COL = net.minecraft.world.level.ClipContext.Block.COLLIDER;
            final var V_OUT = net.minecraft.world.level.ClipContext.Block.OUTLINE;
            final var VF_NONE = net.minecraft.world.level.ClipContext.Fluid.NONE;
            final var VF_SRC = net.minecraft.world.level.ClipContext.Fluid.SOURCE_ONLY;
            final var VF_ANY = net.minecraft.world.level.ClipContext.Fluid.ANY;

            Object unsafe = ContainerInUseBootstrapChecks.getUnsafe();
            java.nio.file.Path tmpClient = java.nio.file.Files.createTempDirectory("marrow-wops-cc-c-");
            java.nio.file.Path tmpDed = java.nio.file.Files.createTempDirectory("marrow-wops-cc-d-");
            HostCoreRuntime clientRt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpClient, HostAbi.MC_26_4_1, true, false, false);
            HostCoreRuntime dedRt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpDed, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter clientAd = new Mc264Adapter(clientRt);
                Mc264Adapter dedAd = new Mc264Adapter(dedRt);

                StubChunk c00 = newChunk(unsafe);
                StubChunk c10 = newChunk(unsafe);
                StubChunk c20 = newChunk(unsafe);
                StubChunk c30 = newChunk(unsafe);
                StubChunk c40 = newChunk(unsafe);
                StubChunk emptyChunk = newChunk(unsafe);
                emptyChunk.empty = true;

                BlockState stone = Blocks.STONE.defaultBlockState();
                BlockState shallowWater = Blocks.WATER.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.LiquidBlock.LEVEL, 6);
                BlockState sourceWater = Blocks.WATER.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.LiquidBlock.LEVEL, 0);
                BlockState waterloggedSlab = Blocks.OAK_SLAB.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.SlabBlock.TYPE,
                        net.minecraft.world.level.block.state.properties.SlabType.BOTTOM)
                    .setValue(net.minecraft.world.level.block.SlabBlock.WATERLOGGED, true);
                BlockState dandelion = Blocks.DANDELION.defaultBlockState();
                BlockState lightBlk = Blocks.LIGHT.defaultBlockState();
                BlockState scaffold = Blocks.SCAFFOLDING.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.ScaffoldingBlock.DISTANCE, 0);

                // Row z=2: shallow flowing water (level 6 -> amount 2 -> height 2/9) at x=3, stone wall at x=4.
                c00.states.put(new net.minecraft.core.BlockPos(3, 64, 2), shallowWater);
                c00.states.put(new net.minecraft.core.BlockPos(4, 64, 2), stone);
                // Row z=4: source water (height 8/9) at x=3, stone wall at x=4.
                c00.states.put(new net.minecraft.core.BlockPos(3, 64, 4), sourceWater);
                c00.states.put(new net.minecraft.core.BlockPos(4, 64, 4), stone);
                // Row z=6: waterlogged bottom oak slab at x=3, stone wall at x=4.
                c00.states.put(new net.minecraft.core.BlockPos(3, 64, 6), waterloggedSlab);
                c00.states.put(new net.minecraft.core.BlockPos(4, 64, 6), stone);
                // Row z=8: LightBlock at x=3, ScaffoldingBlock at x=6.
                c00.states.put(new net.minecraft.core.BlockPos(3, 64, 8), lightBlk);
                c00.states.put(new net.minecraft.core.BlockPos(6, 64, 8), scaffold);
                // Build-limit stone at (8, 319, 8) and chunk-edge stone at (10, 64, 15).
                c00.states.put(new net.minecraft.core.BlockPos(8, 319, 8), stone);
                c00.states.put(new net.minecraft.core.BlockPos(10, 64, 15), stone);
                // Offset plant at y=80 with a clearly non-zero X offset.
                net.minecraft.core.BlockPos flowerPos = null;
                net.minecraft.world.phys.Vec3 flowerOff = null;
                for (int fx = 2; fx <= 13 && flowerPos == null; fx++) {
                    for (int fz = 3; fz <= 12; fz++) {
                        net.minecraft.core.BlockPos cand = new net.minecraft.core.BlockPos(fx, 80, fz);
                        net.minecraft.world.phys.Vec3 off = dandelion.getOffset(cand);
                        if (Math.abs(off.x) > 0.08) {
                            flowerPos = cand;
                            flowerOff = off;
                            break;
                        }
                    }
                }
                check(flowerPos != null && flowerOff != null, "cc: found dandelion with |offset.x| > 0.08");
                c00.states.put(flowerPos, dandelion);

                // Far block at x=70 (chunk 4,0) and in-range block at x=60 (chunk 3,0) on separate rows.
                c40.states.put(new net.minecraft.core.BlockPos(70, 64, 12), stone);
                c30.states.put(new net.minecraft.core.BlockPos(60, 64, 13), stone);

                StubClientChunkCache cache = ContainerInUseBootstrapChecks.alloc(unsafe, StubClientChunkCache.class);
                cache.loaded = new HashMap<>();
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(0, 0), c00);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(1, 0), c10);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(2, 0), c20);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(3, 0), c30);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(4, 0), c40);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(0, 2), emptyChunk);

                StubClientLevel clientLevel = ContainerInUseBootstrapChecks.alloc(unsafe, StubClientLevel.class);
                clientLevel.cache = cache;
                clientLevel.clientSide = true;

                StubClientLevel otherLevel = ContainerInUseBootstrapChecks.alloc(unsafe, StubClientLevel.class);
                otherLevel.cache = cache;
                otherLevel.clientSide = true;

                net.minecraft.client.player.LocalPlayer cam =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.client.player.LocalPlayer.class);
                BlockDestroyInfoBootstrapChecks.initPlayer(cam, 42, clientLevel);
                ContainerInUseBootstrapChecks.setField(cam, net.minecraft.world.entity.Entity.class,
                    "position", new net.minecraft.world.phys.Vec3(0.5, 64.0, 0.5));
                net.minecraft.client.player.ClientInput input = new net.minecraft.client.player.ClientInput();
                input.keyPresses = net.minecraft.world.entity.player.Input.EMPTY;
                cam.input = input;

                // Missing ClientLookup -> unavailable.
                Mc264BlockOps.setClientLookup(null);
                checkAbsent(clientAd, 1.5, 64.5, 2.5, 1, 0, 0, 6.0f, OUTLINE, F_ANY, "cc: no lookup");

                final boolean[] onClient = { false };
                final net.minecraft.world.level.Level[] activeLvl = { clientLevel };
                final net.minecraft.world.entity.Entity[] activeCam = { cam };
                Mc264BlockOps.setClientLookup(new Mc264BlockOps.ClientLookup() {
                    @Override public net.minecraft.world.level.Level levelForDim(int dim) { return activeLvl[0]; }
                    @Override public net.minecraft.world.entity.player.Player localPlayer() { return cam; }
                    @Override public boolean isClientThread() { return onClient[0]; }
                    @Override public net.minecraft.world.level.Level clientLevel() { return activeLvl[0]; }
                    @Override public net.minecraft.world.entity.Entity cameraEntity() { return activeCam[0]; }
                });

                // Gate checks: off-thread, dedicated server, null/non-client level, null/removed/other-level camera.
                checkAbsent(clientAd, 1.5, 64.5, 2.5, 1, 0, 0, 6.0f, OUTLINE, F_ANY, "cc: off-thread");
                onClient[0] = true;
                checkAbsent(dedAd, 1.5, 64.5, 2.5, 1, 0, 0, 6.0f, OUTLINE, F_ANY, "cc: dedicated server");
                activeLvl[0] = null;
                checkAbsent(clientAd, 1.5, 64.5, 2.5, 1, 0, 0, 6.0f, OUTLINE, F_ANY, "cc: null level");
                activeLvl[0] = clientLevel;
                clientLevel.clientSide = false;
                checkAbsent(clientAd, 1.5, 64.5, 2.5, 1, 0, 0, 6.0f, OUTLINE, F_ANY, "cc: non-client level");
                clientLevel.clientSide = true;
                activeCam[0] = null;
                checkAbsent(clientAd, 1.5, 64.5, 2.5, 1, 0, 0, 6.0f, OUTLINE, F_ANY, "cc: null camera");
                activeCam[0] = cam;
                ContainerInUseBootstrapChecks.setField(cam, net.minecraft.world.entity.Entity.class,
                    "removalReason", net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
                checkAbsent(clientAd, 1.5, 64.5, 2.5, 1, 0, 0, 6.0f, OUTLINE, F_ANY, "cc: removed camera");
                ContainerInUseBootstrapChecks.setField(cam, net.minecraft.world.entity.Entity.class,
                    "removalReason", null);
                ContainerInUseBootstrapChecks.setField(cam, net.minecraft.world.entity.Entity.class,
                    "level", otherLevel);
                checkAbsent(clientAd, 1.5, 64.5, 2.5, 1, 0, 0, 6.0f, OUTLINE, F_ANY, "cc: camera other level");
                ContainerInUseBootstrapChecks.setField(cam, net.minecraft.world.entity.Entity.class,
                    "level", clientLevel);

                // Integrated server thread rejected even if clientLookup exists.
                net.minecraft.server.dedicated.DedicatedServer srv =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", Thread.currentThread());
                ContainerInUseBootstrapChecks.setField(clientAd, Mc264Adapter.class, "server", srv);
                checkAbsent(clientAd, 1.5, 64.5, 2.5, 1, 0, 0, 6.0f, OUTLINE, F_ANY, "cc: server thread");
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", new Thread("marrow-cc-other-server"));

                // 1. Shallow flowing water (height 2/9 ~= 0.2222) in front of stone wall.
                DecodedClip aboveFlow = callPresent(clientAd, 1.5, 64.6, 2.5, 1, 0, 0, 6.0f, OUTLINE, F_ANY, "cc: above flowing");
                check(aboveFlow.hit() && !aboveFlow.isFluid() && !aboveFlow.inside(), "cc: above flowing hits wall");
                checkEq(4, aboveFlow.x(), "cc: above flowing wall x");
                checkEq(Block.getId(stone), aboveFlow.stateId(), "cc: above flowing wall state");
                checkMatchesVanilla(aboveFlow, clientLevel, cam, 1.5, 64.6, 2.5, 1, 0, 0, 6.0f, V_OUT, VF_ANY, "cc: above flowing");

                DecodedClip belowFlow = callPresent(clientAd, 1.5, 64.1, 2.5, 1, 0, 0, 6.0f, OUTLINE, F_ANY, "cc: below flowing");
                check(belowFlow.hit() && belowFlow.isFluid() && !belowFlow.inside(), "cc: below flowing hits water");
                checkEq(3, belowFlow.x(), "cc: below flowing water x");
                checkEq(net.minecraft.core.Direction.WEST.get3DDataValue(), belowFlow.face(), "cc: below flowing face WEST");
                checkEq(Block.getId(shallowWater), belowFlow.stateId(), "cc: below flowing state");
                checkMatchesVanilla(belowFlow, clientLevel, cam, 1.5, 64.1, 2.5, 1, 0, 0, 6.0f, V_OUT, VF_ANY, "cc: below flowing");

                DecodedClip downFlow = callPresent(clientAd, 3.5, 66.0, 2.5, 0, -1, 0, 6.0f, OUTLINE, F_ANY, "cc: down flowing");
                check(downFlow.hit() && downFlow.isFluid(), "cc: down flowing hits water");
                checkEq(net.minecraft.core.Direction.UP.get3DDataValue(), downFlow.face(), "cc: down flowing face UP");
                check(Math.abs(downFlow.py() - (64.0 + (double) (2.0f / 9.0f))) < 1e-9, "cc: down flowing surface y");
                checkMatchesVanilla(downFlow, clientLevel, cam, 3.5, 66.0, 2.5, 0, -1, 0, 6.0f, V_OUT, VF_ANY, "cc: down flowing");

                DecodedClip flowSrcOnly = callPresent(clientAd, 1.5, 64.1, 2.5, 1, 0, 0, 6.0f, OUTLINE, F_SRC, "cc: flowing SOURCE_ONLY");
                check(flowSrcOnly.hit() && !flowSrcOnly.isFluid() && flowSrcOnly.x() == 4, "cc: SOURCE_ONLY skips flowing");
                checkMatchesVanilla(flowSrcOnly, clientLevel, cam, 1.5, 64.1, 2.5, 1, 0, 0, 6.0f, V_OUT, VF_SRC, "cc: flowing SOURCE_ONLY");

                DecodedClip flowNone = callPresent(clientAd, 1.5, 64.1, 2.5, 1, 0, 0, 6.0f, OUTLINE, F_NONE, "cc: flowing NONE");
                check(flowNone.hit() && !flowNone.isFluid() && flowNone.x() == 4, "cc: NONE skips flowing");
                checkMatchesVanilla(flowNone, clientLevel, cam, 1.5, 64.1, 2.5, 1, 0, 0, 6.0f, V_OUT, VF_NONE, "cc: flowing NONE");

                // 2. Source water (height 8/9 ~= 0.8889): SOURCE_ONLY, ANY, NONE, and above surface.
                DecodedClip srcHit = callPresent(clientAd, 1.5, 64.5, 4.5, 1, 0, 0, 6.0f, OUTLINE, F_SRC, "cc: source SOURCE_ONLY");
                check(srcHit.hit() && srcHit.isFluid() && srcHit.x() == 3, "cc: SOURCE_ONLY hits source");
                checkMatchesVanilla(srcHit, clientLevel, cam, 1.5, 64.5, 4.5, 1, 0, 0, 6.0f, V_OUT, VF_SRC, "cc: source SOURCE_ONLY");

                DecodedClip srcAbove = callPresent(clientAd, 1.5, 64.95, 4.5, 1, 0, 0, 6.0f, OUTLINE, F_ANY, "cc: above source");
                check(srcAbove.hit() && !srcAbove.isFluid() && srcAbove.x() == 4, "cc: above source hits wall");
                checkMatchesVanilla(srcAbove, clientLevel, cam, 1.5, 64.95, 4.5, 1, 0, 0, 6.0f, V_OUT, VF_ANY, "cc: above source");

                DecodedClip srcNone = callPresent(clientAd, 1.5, 64.5, 4.5, 1, 0, 0, 6.0f, OUTLINE, F_NONE, "cc: source NONE");
                check(srcNone.hit() && !srcNone.isFluid() && srcNone.x() == 4, "cc: NONE skips source");

                // 3. Waterlogged bottom slab: down ANY/SOURCE_ONLY vs NONE, horizontal upper vs lower tie.
                DecodedClip wlDownAny = callPresent(clientAd, 3.5, 66.0, 6.5, 0, -1, 0, 6.0f, OUTLINE, F_ANY, "cc: wl slab down ANY");
                check(wlDownAny.hit() && wlDownAny.isFluid() && wlDownAny.x() == 3, "cc: wl slab down ANY hits fluid");
                checkEq(Block.getId(waterloggedSlab), wlDownAny.stateId(), "cc: wl slab stateId is slab");
                check(Math.abs(wlDownAny.py() - (64.0 + (double) (8.0f / 9.0f))) < 1e-9, "cc: wl slab water y");
                checkMatchesVanilla(wlDownAny, clientLevel, cam, 3.5, 66.0, 6.5, 0, -1, 0, 6.0f, V_OUT, VF_ANY, "cc: wl slab down ANY");

                DecodedClip wlDownNone = callPresent(clientAd, 3.5, 66.0, 6.5, 0, -1, 0, 6.0f, OUTLINE, F_NONE, "cc: wl slab down NONE");
                check(wlDownNone.hit() && !wlDownNone.isFluid() && Math.abs(wlDownNone.py() - 64.5) < 1e-9, "cc: wl slab down NONE hits slab");
                checkMatchesVanilla(wlDownNone, clientLevel, cam, 3.5, 66.0, 6.5, 0, -1, 0, 6.0f, V_OUT, VF_NONE, "cc: wl slab down NONE");

                DecodedClip wlUpperAny = callPresent(clientAd, 1.5, 64.7, 6.5, 1, 0, 0, 6.0f, OUTLINE, F_SRC, "cc: wl slab upper SRC");
                check(wlUpperAny.hit() && wlUpperAny.isFluid() && wlUpperAny.x() == 3, "cc: wl slab upper hits fluid");
                DecodedClip wlUpperNone = callPresent(clientAd, 1.5, 64.7, 6.5, 1, 0, 0, 6.0f, OUTLINE, F_NONE, "cc: wl slab upper NONE");
                check(wlUpperNone.hit() && !wlUpperNone.isFluid() && wlUpperNone.x() == 4, "cc: wl slab upper NONE hits wall");

                // Equal distance tie on west face of bottom slab -> block wins (isFluid == false).
                DecodedClip wlTie = callPresent(clientAd, 1.5, 64.25, 6.5, 1, 0, 0, 6.0f, OUTLINE, F_ANY, "cc: wl slab tie");
                check(wlTie.hit() && !wlTie.isFluid() && wlTie.x() == 3, "cc: wl slab tie prefers block");
                checkMatchesVanilla(wlTie, clientLevel, cam, 1.5, 64.25, 6.5, 1, 0, 0, 6.0f, V_OUT, VF_ANY, "cc: wl slab tie");

                // 4. Offset plant (dandelion): shifted center hits OUTLINE, misses COLLIDER; vacated unshifted edge misses OUTLINE.
                double fxCenter = flowerPos.getX() + 0.5 + flowerOff.x;
                double fzStart = flowerPos.getZ() - 1.5;
                DecodedClip flOut = callPresent(clientAd, fxCenter, 80.3, fzStart, 0, 0, 1, 4.0f, OUTLINE, F_NONE, "cc: flower OUTLINE");
                check(flOut.hit() && !flOut.isFluid() && flOut.x() == flowerPos.getX() && flOut.z() == flowerPos.getZ(),
                    "cc: flower OUTLINE hits shifted pos");
                checkMatchesVanilla(flOut, clientLevel, cam, fxCenter, 80.3, fzStart, 0, 0, 1, 4.0f, V_OUT, VF_NONE, "cc: flower OUTLINE");

                DecodedClip flCol = callPresent(clientAd, fxCenter, 80.3, fzStart, 0, 0, 1, 4.0f, COLLIDER, F_NONE, "cc: flower COLLIDER");
                checkMiss(flCol, "cc: flower COLLIDER misses");
                checkMatchesVanilla(flCol, clientLevel, cam, fxCenter, 80.3, fzStart, 0, 0, 1, 4.0f, V_COL, VF_NONE, "cc: flower COLLIDER");

                double fxVacated = flowerOff.x > 0.0
                    ? flowerPos.getX() + (5.0 / 16.0) + flowerOff.x * 0.4
                    : flowerPos.getX() + (11.0 / 16.0) + flowerOff.x * 0.4;
                DecodedClip flVac = callPresent(clientAd, fxVacated, 80.3, fzStart, 0, 0, 1, 4.0f, OUTLINE, F_NONE, "cc: flower vacated");
                checkMiss(flVac, "cc: flower vacated unshifted edge misses");
                checkMatchesVanilla(flVac, clientLevel, cam, fxVacated, 80.3, fzStart, 0, 0, 1, 4.0f, V_OUT, VF_NONE, "cc: flower vacated");

                // 5. Camera CollisionContext: LightBlock (holding LIGHT) and ScaffoldingBlock (above vs descending).
                DecodedClip ltEmpty = callPresent(clientAd, 1.5, 64.5, 8.5, 1, 0, 0, 4.0f, OUTLINE, F_NONE, "cc: light empty hand");
                checkMiss(ltEmpty, "cc: light empty hand misses");
                cam.getInventory().setSelectedItem(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.LIGHT));
                DecodedClip ltHeld = callPresent(clientAd, 1.5, 64.5, 8.5, 1, 0, 0, 4.0f, OUTLINE, F_NONE, "cc: light held");
                check(ltHeld.hit() && ltHeld.x() == 3 && ltHeld.stateId() == Block.getId(lightBlk), "cc: light held hits");
                cam.getInventory().setSelectedItem(net.minecraft.world.item.ItemStack.EMPTY);

                ContainerInUseBootstrapChecks.setField(cam, net.minecraft.world.entity.Entity.class,
                    "position", new net.minecraft.world.phys.Vec3(6.5, 65.0, 8.5));
                DecodedClip scStand = callPresent(clientAd, 6.5, 66.5, 8.5, 0, -1, 0, 4.0f, COLLIDER, F_NONE, "cc: scaffold standing");
                check(scStand.hit() && scStand.x() == 6 && scStand.y() == 64, "cc: scaffold standing hits top");
                checkMatchesVanilla(scStand, clientLevel, cam, 6.5, 66.5, 8.5, 0, -1, 0, 4.0f, V_COL, VF_NONE, "cc: scaffold standing");
                input.keyPresses = new net.minecraft.world.entity.player.Input(false, false, false, false, false, true, false);
                DecodedClip scSneak = callPresent(clientAd, 6.5, 66.5, 8.5, 0, -1, 0, 4.0f, COLLIDER, F_NONE, "cc: scaffold sneaking");
                checkMiss(scSneak, "cc: scaffold sneaking passes through");
                checkMatchesVanilla(scSneak, clientLevel, cam, 6.5, 66.5, 8.5, 0, -1, 0, 4.0f, V_COL, VF_NONE, "cc: scaffold sneaking");
                input.keyPresses = net.minecraft.world.entity.player.Input.EMPTY;

                // 6. Inside hits (solid block and source water).
                DecodedClip inStone = callPresent(clientAd, 4.5, 64.5, 2.5, 1, 0, 0, 4.0f, OUTLINE, F_NONE, "cc: inside stone");
                check(inStone.hit() && inStone.inside() && !inStone.isFluid() && inStone.x() == 4, "cc: inside stone");
                checkMatchesVanilla(inStone, clientLevel, cam, 4.5, 64.5, 2.5, 1, 0, 0, 4.0f, V_OUT, VF_NONE, "cc: inside stone");

                DecodedClip inWater = callPresent(clientAd, 3.5, 64.4, 4.5, 1, 0, 0, 4.0f, OUTLINE, F_ANY, "cc: inside water");
                check(inWater.hit() && inWater.inside() && inWater.isFluid() && inWater.x() == 3, "cc: inside water");
                checkMatchesVanilla(inWater, clientLevel, cam, 3.5, 64.4, 4.5, 1, 0, 0, 4.0f, V_OUT, VF_ANY, "cc: inside water");

                // 7. Above build height looking down at y=319, and looking up (clean miss).
                DecodedClip topHit = callPresent(clientAd, 8.5, 321.5, 8.5, 0, -1, 0, 5.0f, OUTLINE, F_NONE, "cc: build limit down");
                check(topHit.hit() && topHit.y() == 319 && topHit.face() == net.minecraft.core.Direction.UP.get3DDataValue(),
                    "cc: build limit down hits 319");
                DecodedClip skyMiss = callPresent(clientAd, 8.5, 325.0, 8.5, 0, 1, 0, 5.0f, OUTLINE, F_NONE, "cc: sky miss");
                checkMiss(skyMiss, "cc: sky miss");

                // 8. max_dist clamping to 64.0f and extreme finite dir normalization.
                DecodedClip clampedMiss = callPresent(clientAd, 0.5, 64.5, 12.5, 1, 0, 0, 200.0f, OUTLINE, F_NONE, "cc: clamped 64 miss");
                checkMiss(clampedMiss, "cc: x=70 beyond clamped 64.0");
                DecodedClip inRange = callPresent(clientAd, 0.5, 64.5, 13.5, 1.0e200, 0, 0, 200.0f, OUTLINE, F_NONE, "cc: 1e200 dir hit 60");
                check(inRange.hit() && inRange.x() == 60, "cc: x=60 within clamped 64.0 with 1e200 dir");
                DecodedClip tinyDir = callPresent(clientAd, 1.5, 64.6, 2.5, 1.0e-200, 0, 0, 6.0f, OUTLINE, F_NONE, "cc: 1e-200 dir");
                check(tinyDir.hit() && tinyDir.x() == 4, "cc: 1e-200 dir normalizes cleanly");

                // 9. Exact chunk-corner origin (0.0, 64.5, 0.0) aiming (+1, 0, +1) with (-1,-1) and (0,-1) unloaded.
                DecodedClip corner = callPresent(clientAd, 0.0, 64.5, 0.0, 1, 0, 1, 2.0f, OUTLINE, F_NONE, "cc: chunk corner nudge");
                checkMiss(corner, "cc: chunk corner backward nudge does not abort");

                // 10. Unloaded and empty chunks (start, cross-before-hit, hit-before-unloaded).
                checkAbsent(clientAd, 1.5, 64.5, 20.5, 0, 0, 1, 4.0f, OUTLINE, F_NONE, "cc: unloaded start");
                checkAbsent(clientAd, 1.5, 64.5, 35.5, 0, 0, 1, 4.0f, OUTLINE, F_NONE, "cc: empty start");
                checkAbsent(clientAd, 11.5, 64.5, 14.5, 0, 0, 1, 5.0f, OUTLINE, F_NONE, "cc: crosses into unloaded (0,1)");
                DecodedClip edgeHit = callPresent(clientAd, 10.5, 64.5, 13.5, 0, 0, 1, 5.0f, OUTLINE, F_NONE, "cc: hit before unloaded");
                check(edgeHit.hit() && edgeHit.z() == 15, "cc: hits z=15 before unloaded (0,1)");

                // 11. Non-finite, zero dir, non-positive max_dist, and out-of-bounds origin -> unavailable.
                checkAbsent(clientAd, Double.NaN, 64.5, 2.5, 1, 0, 0, 5.0f, OUTLINE, F_NONE, "cc: nan ox");
                checkAbsent(clientAd, 1.5, Double.POSITIVE_INFINITY, 2.5, 1, 0, 0, 5.0f, OUTLINE, F_NONE, "cc: inf oy");
                checkAbsent(clientAd, 1.5, 64.5, Double.NEGATIVE_INFINITY, 1, 0, 0, 5.0f, OUTLINE, F_NONE, "cc: -inf oz");
                checkAbsent(clientAd, 1.5, 64.5, 2.5, Double.NaN, 0, 1, 5.0f, OUTLINE, F_NONE, "cc: nan dx");
                checkAbsent(clientAd, 1.5, 64.5, 2.5, 0, Double.POSITIVE_INFINITY, 0, 5.0f, OUTLINE, F_NONE, "cc: inf dy");
                checkAbsent(clientAd, 1.5, 64.5, 2.5, 0, 0, 0, 5.0f, OUTLINE, F_NONE, "cc: zero dir");
                checkAbsent(clientAd, 1.5, 64.5, 2.5, -0.0, -0.0, -0.0, 5.0f, OUTLINE, F_NONE, "cc: -zero dir");
                checkAbsent(clientAd, 1.5, 64.5, 2.5, 1, 0, 0, 0.0f, OUTLINE, F_NONE, "cc: zero dist");
                checkAbsent(clientAd, 1.5, 64.5, 2.5, 1, 0, 0, -0.0f, OUTLINE, F_NONE, "cc: -zero dist");
                checkAbsent(clientAd, 1.5, 64.5, 2.5, 1, 0, 0, -2.0f, OUTLINE, F_NONE, "cc: neg dist");
                checkAbsent(clientAd, 1.5, 64.5, 2.5, 1, 0, 0, Float.NaN, OUTLINE, F_NONE, "cc: nan dist");
                checkAbsent(clientAd, 1.5, 64.5, 2.5, 1, 0, 0, Float.POSITIVE_INFINITY, OUTLINE, F_NONE, "cc: inf dist");
                checkAbsent(clientAd, 30_000_000.0, 64.5, 2.5, 1, 0, 0, 5.0f, OUTLINE, F_NONE, "cc: oob +x");
                checkAbsent(clientAd, -30_000_000.5, 64.5, 2.5, 1, 0, 0, 5.0f, OUTLINE, F_NONE, "cc: oob -x");
                checkAbsent(clientAd, 1.5, 64.5, 30_000_000.0, 1, 0, 0, 5.0f, OUTLINE, F_NONE, "cc: oob +z");
                checkAbsent(clientAd, 1.5, 20_000_000.5, 2.5, 1, 0, 0, 5.0f, OUTLINE, F_NONE, "cc: oob +y");
                checkAbsent(clientAd, 1.5, -20_000_000.5, 2.5, 1, 0, 0, 5.0f, OUTLINE, F_NONE, "cc: oob -y");
            } finally {
                Mc264BlockOps.setClientLookup(null);
                clientRt.shutdown();
                dedRt.shutdown();
                try {
                    java.nio.file.Files.deleteIfExists(tmpClient);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
                try {
                    java.nio.file.Files.deleteIfExists(tmpDed);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
            }
        }
    }

    private static void testBlockPlacementStateExPure() {
        int op = com.marrow.hostcore.HostCallCodec.HC_BLOCK_PLACEMENT_STATE_EX;
        int reqLen = com.marrow.hostcore.HostCallCodec.BLOCK_PLACEMENT_EX_REQ_WIRE_BYTES;
        int respLen = com.marrow.hostcore.HostCallCodec.BLOCK_PLACEMENT_EX_HC_RESP_BYTES;
        checkEq(198, op, "bpex: HC == 198");
        checkEq(52, reqLen, "bpex: req == 52");
        checkEq(8, respLen, "bpex: hc resp == 8");
        checkEq(0, com.marrow.hostcore.HostCallCodec.PLACEMENT_FLAG_NONE, "bpex: NONE == 0");
        checkEq(1, com.marrow.hostcore.HostCallCodec.PLACEMENT_IGNORE_CELL, "bpex: IGNORE_CELL == 1");
        checkEq(1, com.marrow.hostcore.HostCallCodec.PLACEMENT_FLAGS_MASK, "bpex: MASK == 1");
        check(com.marrow.hostcore.HostCallCodec.isHostCallOp(op), "bpex: in hostCall range");

        byte[] req = new byte[reqLen];
        req[20] = 1; // UP
        com.marrow.hostcore.HostCallCodec.putLe32(req, 24, Float.floatToRawIntBits(0.5f));
        com.marrow.hostcore.HostCallCodec.putLe32(req, 28, Float.floatToRawIntBits(0.5f));
        com.marrow.hostcore.HostCallCodec.putLe32(req, 32, Float.floatToRawIntBits(0.5f));
        com.marrow.hostcore.HostCallCodec.putLe64(req, 40, 0x1234L);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 48, com.marrow.hostcore.HostCallCodec.PLACEMENT_IGNORE_CELL);
        byte[] out = new byte[respLen];

        int badArg = com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
        int tooSmall = com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL;
        int unbound = com.marrow.hostcore.HostCallCodec.HC_ERR_UNBOUND;
        checkEq(badArg, Mc264BlockOps.hcBlockPlacementStateEx(null, null, reqLen, out, respLen), "bpex: null in");
        checkEq(badArg, Mc264BlockOps.hcBlockPlacementStateEx(null, req, reqLen, null, respLen), "bpex: null out");
        checkEq(badArg, Mc264BlockOps.hcBlockPlacementStateEx(null, req, 48, out, respLen), "bpex: 48B in");
        checkEq(badArg, Mc264BlockOps.hcBlockPlacementStateEx(null, new byte[reqLen + 1], reqLen + 1, out, respLen), "bpex: 53B in");
        checkEq(badArg, Mc264BlockOps.hcBlockPlacementStateEx(null, new byte[reqLen - 1], reqLen, out, respLen), "bpex: short backing in");
        checkEq(tooSmall, Mc264BlockOps.hcBlockPlacementStateEx(null, req, reqLen, out, respLen - 1), "bpex: short outCap");
        checkEq(tooSmall, Mc264BlockOps.hcBlockPlacementStateEx(null, req, reqLen, new byte[respLen - 1], respLen), "bpex: short backing out");
        checkEq(unbound, Mc264BlockOps.hcBlockPlacementStateEx(null, req, reqLen, out, respLen), "bpex: null ad");
        checkEq(unbound, Mc264BlockOps.handleHostCall(null, op, req, reqLen, out, respLen), "bpex: handleHostCall null ad");

        // Unknown flags, reserved bytes, invalid face, and non-finite hit rejected with HC_ERR_BAD_ARG.
        for (int badFlag : new int[] { 2, 3, 1 << 31, -1 }) {
            byte[] b = req.clone();
            com.marrow.hostcore.HostCallCodec.putLe32(b, 48, badFlag);
            checkEq(badArg, Mc264BlockOps.hcBlockPlacementStateEx(null, b, reqLen, out, respLen), "bpex: bad flag " + badFlag);
        }
        byte[] b21 = req.clone(); b21[21] = 2;
        checkEq(badArg, Mc264BlockOps.hcBlockPlacementStateEx(null, b21, reqLen, out, respLen), "bpex: bad side byte");
        byte[] b21ok = req.clone(); b21ok[21] = 1;
        checkEq(unbound, Mc264BlockOps.hcBlockPlacementStateEx(null, b21ok, reqLen, out, respLen), "bpex: side byte 1 ok");
        byte[] b22 = req.clone(); b22[22] = 1;
        checkEq(badArg, Mc264BlockOps.hcBlockPlacementStateEx(null, b22, reqLen, out, respLen), "bpex: reserved 22");
        byte[] b36 = req.clone(); com.marrow.hostcore.HostCallCodec.putLe32(b36, 36, 1);
        checkEq(badArg, Mc264BlockOps.hcBlockPlacementStateEx(null, b36, reqLen, out, respLen), "bpex: reserved 36");
        byte[] bFace = req.clone(); bFace[20] = 6;
        checkEq(badArg, Mc264BlockOps.hcBlockPlacementStateEx(null, bFace, reqLen, out, respLen), "bpex: face 6");
        for (int off : new int[] { 24, 28, 32 }) {
            for (float nf : new float[] { Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY }) {
                byte[] bn = req.clone();
                com.marrow.hostcore.HostCallCodec.putLe32(bn, off, Float.floatToRawIntBits(nf));
                checkEq(badArg, Mc264BlockOps.hcBlockPlacementStateEx(null, bn, reqLen, out, respLen), "bpex: non-finite @" + off);
            }
        }

        // Bytecode audit: handleHostCall dispatches hcBlockPlacementStateEx; zero reflection, zero setBlock/place.
        try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream("Mc264BlockOps.class")) {
            check(is != null, "bpex: readable Mc264BlockOps.class");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean dispatches = false;
            boolean badCall = false;
            java.util.Set<String> methods = java.util.Set.of(
                "hcBlockPlacementStateEx", "evaluatePlacementState",
                "computePlacementStateIgnoreCell", "arePlacementChunksLoaded", "findWallBlock");
            for (var mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                String mn = mm.methodName().stringValue();
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        if (mn.equals("handleHostCall") && name.equals("hcBlockPlacementStateEx")) dispatches = true;
                        if (methods.contains(mn)) {
                            if (owner.startsWith("java/lang/reflect/") || owner.equals("java/lang/Class")
                                || owner.startsWith("net/minecraft/client/")
                                || name.equals("setBlock") || name.equals("setBlockAndUpdate")
                                || name.equals("place")) {
                                badCall = true;
                            }
                        }
                    }
                }
            }
            check(dispatches, "bpex: handleHostCall dispatches hcBlockPlacementStateEx");
            check(!badCall, "bpex: zero reflection, zero client refs, zero mutation");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("bpex: failed reading Mc264BlockOps.class", ioe);
        }
    }

    /** Isolated so compile-only MARROW_MC264_CP never initializes ServerLevel or Blocks. */
    private static final class BlockPlacementStateExBootstrapChecks {
        private BlockPlacementStateExBootstrapChecks() {}

        private static long chunkKey(int cx, int cz) {
            return (((long) cx) << 32) | (cz & 0xFFFF_FFFFL);
        }

        private static final class StubPlacementLevel extends net.minecraft.server.level.ServerLevel {
            java.util.Map<net.minecraft.core.BlockPos, net.minecraft.world.level.block.state.BlockState> blocks;
            java.util.Set<Long> loadedChunks;
            boolean unobstructed;
            net.minecraft.world.level.border.WorldBorder border;

            StubPlacementLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override public boolean isClientSide() { return false; }
            @Override public int getMinY() { return -64; }
            @Override public int getHeight() { return 384; }
            @Override public boolean isInWorldBounds(net.minecraft.core.BlockPos pos) {
                return pos.getY() >= -64 && pos.getY() <= 319
                    && pos.getX() > -30_000_000 && pos.getX() < 30_000_000
                    && pos.getZ() > -30_000_000 && pos.getZ() < 30_000_000;
            }
            @Override public boolean isInValidBounds(net.minecraft.core.BlockPos pos) {
                return isInWorldBounds(pos);
            }
            @SuppressWarnings("deprecation")
            @Override public boolean hasChunk(int cx, int cz) {
                return loadedChunks.contains(Long.valueOf(chunkKey(cx, cz)));
            }
            @Override public boolean isLoaded(net.minecraft.core.BlockPos pos) {
                return isInWorldBounds(pos) && hasChunk(pos.getX() >> 4, pos.getZ() >> 4);
            }
            @Override public net.minecraft.world.level.block.state.BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                if (!hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
                    throw new AssertionError("bpex: attempted to read unloaded chunk at " + pos);
                }
                return blocks.getOrDefault(pos.immutable(), net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
            }
            @Override public net.minecraft.world.level.material.FluidState getFluidState(net.minecraft.core.BlockPos pos) {
                return getBlockState(pos).getFluidState();
            }
            @Override public boolean isUnobstructed(
                net.minecraft.world.level.block.state.BlockState state,
                net.minecraft.core.BlockPos pos,
                net.minecraft.world.phys.shapes.CollisionContext ctx
            ) {
                return unobstructed;
            }
            @Override public boolean setBlock(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state, int flags, int rec) {
                throw new AssertionError("bpex: placement query must never mutate world");
            }
            @Override public boolean hasNeighborSignal(net.minecraft.core.BlockPos pos) { return false; }
            @Override public net.minecraft.world.level.border.WorldBorder getWorldBorder() { return border; }
            @Override public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(net.minecraft.core.BlockPos pos) { return null; }
            @Override public net.minecraft.core.RegistryAccess registryAccess() {
                return net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(net.minecraft.core.registries.BuiltInRegistries.REGISTRY);
            }
            @Override public net.minecraft.world.flag.FeatureFlagSet enabledFeatures() {
                return net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS;
            }
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("BlockPlacementStateExBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            java.lang.reflect.Method alloc = uc.getMethod("allocateInstance", Class.class);

            StubPlacementLevel lvl = (StubPlacementLevel) alloc.invoke(unsafe, StubPlacementLevel.class);
            lvl.blocks = new java.util.HashMap<>();
            lvl.loadedChunks = new java.util.HashSet<>();
            lvl.loadedChunks.add(Long.valueOf(chunkKey(0, 0)));
            lvl.unobstructed = true;
            lvl.border = new net.minecraft.world.level.border.WorldBorder();

            // Allocate a ServerPlayer facing EAST (yRot = -90) without referencing authlib GameProfile at compile time.
            net.minecraft.server.level.ServerPlayer player =
                (net.minecraft.server.level.ServerPlayer) alloc.invoke(unsafe, net.minecraft.server.level.ServerPlayer.class);
            java.lang.reflect.Field fYRot = net.minecraft.world.entity.Entity.class.getDeclaredField("yRot");
            java.lang.reflect.Field fXRot = net.minecraft.world.entity.Entity.class.getDeclaredField("xRot");
            fYRot.setAccessible(true);
            fXRot.setAccessible(true);
            fYRot.setFloat(player, -90.0f); // EAST
            fXRot.setFloat(player, 0.0f);

            int none = com.marrow.hostcore.HostCallCodec.PLACEMENT_FLAG_NONE;
            int ign = com.marrow.hostcore.HostCallCodec.PLACEMENT_IGNORE_CELL;
            var pos = new net.minecraft.core.BlockPos(8, 64, 8); // interior of chunk (0, 0)
            var stone = net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
            lvl.blocks.put(pos, stone);

            int fDown = net.minecraft.core.Direction.DOWN.get3DDataValue();
            int fUp = net.minecraft.core.Direction.UP.get3DDataValue();
            int fNorth = net.minecraft.core.Direction.NORTH.get3DDataValue();
            int fEast = net.minecraft.core.Direction.EAST.get3DDataValue();

            // 1. flags == 0 still returns null on occupied stone; PLACEMENT_IGNORE_CELL returns oak stairs facing EAST.
            check(Mc264BlockOps.evaluatePlacementState(lvl, player, net.minecraft.world.item.Items.OAK_STAIRS, pos, fNorth, 0.5f, 0.8f, 0.0f, none) == null,
                "bpex: flags=0 null on stone");
            var stTop = Mc264BlockOps.evaluatePlacementState(lvl, player, net.minecraft.world.item.Items.OAK_STAIRS, pos, fNorth, 0.5f, 0.8f, 0.0f, ign);
            check(stTop != null && stTop.is(net.minecraft.world.level.block.Blocks.OAK_STAIRS)
                && stTop.getValue(net.minecraft.world.level.block.StairBlock.FACING) == net.minecraft.core.Direction.EAST
                && stTop.getValue(net.minecraft.world.level.block.StairBlock.HALF) == net.minecraft.world.level.block.state.properties.Half.TOP,
                "bpex: oak stairs on stone top/EAST, got " + stTop);
            var stBot = Mc264BlockOps.evaluatePlacementState(lvl, player, net.minecraft.world.item.Items.OAK_STAIRS, pos, fNorth, 0.5f, 0.2f, 0.0f, ign);
            check(stBot != null
                && stBot.getValue(net.minecraft.world.level.block.StairBlock.FACING) == net.minecraft.core.Direction.EAST
                && stBot.getValue(net.minecraft.world.level.block.StairBlock.HALF) == net.minecraft.world.level.block.state.properties.Half.BOTTOM,
                "bpex: oak stairs on stone bottom/EAST, got " + stBot);
            // Surrounded on all 6 sides by stone still works, and stone stays intact.
            for (var d : net.minecraft.core.Direction.values()) lvl.blocks.put(pos.relative(d), stone);
            var stBoxed = Mc264BlockOps.evaluatePlacementState(lvl, player, net.minecraft.world.item.Items.OAK_STAIRS, pos, fDown, 0.5f, 0.0f, 0.5f, ign);
            check(stBoxed != null
                && stBoxed.getValue(net.minecraft.world.level.block.StairBlock.HALF) == net.minecraft.world.level.block.state.properties.Half.TOP,
                "bpex: oak stairs boxed on all 6 sides");
            for (var d : net.minecraft.core.Direction.values()) lvl.blocks.remove(pos.relative(d));
            check(lvl.getBlockState(pos) == stone, "bpex: stone unchanged");

            // 2. Slab top/bottom half on occupied stone AND on an existing oak_slab (no spurious DOUBLE merge).
            var slTop = Mc264BlockOps.evaluatePlacementState(lvl, player, net.minecraft.world.item.Items.OAK_SLAB, pos, fNorth, 0.5f, 0.75f, 0.0f, ign);
            var slBot = Mc264BlockOps.evaluatePlacementState(lvl, player, net.minecraft.world.item.Items.OAK_SLAB, pos, fNorth, 0.5f, 0.25f, 0.0f, ign);
            var slDown = Mc264BlockOps.evaluatePlacementState(lvl, player, net.minecraft.world.item.Items.OAK_SLAB, pos, fDown, 0.5f, 0.0f, 0.5f, ign);
            var slUp = Mc264BlockOps.evaluatePlacementState(lvl, player, net.minecraft.world.item.Items.OAK_SLAB, pos, fUp, 0.5f, 1.0f, 0.5f, ign);
            check(slTop != null && slTop.getValue(net.minecraft.world.level.block.SlabBlock.TYPE) == net.minecraft.world.level.block.state.properties.SlabType.TOP, "bpex: slab hit_y=0.75 TOP");
            check(slBot != null && slBot.getValue(net.minecraft.world.level.block.SlabBlock.TYPE) == net.minecraft.world.level.block.state.properties.SlabType.BOTTOM, "bpex: slab hit_y=0.25 BOTTOM");
            check(slDown != null && slDown.getValue(net.minecraft.world.level.block.SlabBlock.TYPE) == net.minecraft.world.level.block.state.properties.SlabType.TOP, "bpex: slab DOWN TOP");
            check(slUp != null && slUp.getValue(net.minecraft.world.level.block.SlabBlock.TYPE) == net.minecraft.world.level.block.state.properties.SlabType.BOTTOM, "bpex: slab UP BOTTOM");

            lvl.blocks.put(pos, net.minecraft.world.level.block.Blocks.OAK_SLAB.defaultBlockState());
            var slSameBot = Mc264BlockOps.evaluatePlacementState(lvl, player, net.minecraft.world.item.Items.OAK_SLAB, pos, fNorth, 0.5f, 0.2f, 0.0f, ign);
            var slSameTop = Mc264BlockOps.evaluatePlacementState(lvl, player, net.minecraft.world.item.Items.OAK_SLAB, pos, fNorth, 0.5f, 0.8f, 0.0f, ign);
            var slMerge0 = Mc264BlockOps.evaluatePlacementState(lvl, null, net.minecraft.world.item.Items.OAK_SLAB, pos, fUp, 0.5f, 0.5f, 0.5f, none);
            check(slSameBot != null && slSameBot.getValue(net.minecraft.world.level.block.SlabBlock.TYPE) == net.minecraft.world.level.block.state.properties.SlabType.BOTTOM, "bpex: slab on same slab ignores cell (BOTTOM)");
            check(slSameTop != null && slSameTop.getValue(net.minecraft.world.level.block.SlabBlock.TYPE) == net.minecraft.world.level.block.state.properties.SlabType.TOP, "bpex: slab on same slab ignores cell (TOP)");
            check(slMerge0 != null && slMerge0.getValue(net.minecraft.world.level.block.SlabBlock.TYPE) == net.minecraft.world.level.block.state.properties.SlabType.DOUBLE, "bpex: flags=0 slab merge still DOUBLE");
            lvl.blocks.put(pos, stone);

            // 3. Log axis (RotatedPillarBlock).
            var logX = Mc264BlockOps.evaluatePlacementState(lvl, player, net.minecraft.world.item.Items.OAK_LOG, pos, fEast, 1.0f, 0.5f, 0.5f, ign);
            var logY = Mc264BlockOps.evaluatePlacementState(lvl, player, net.minecraft.world.item.Items.OAK_LOG, pos, fUp, 0.5f, 1.0f, 0.5f, ign);
            var logZ = Mc264BlockOps.evaluatePlacementState(lvl, player, net.minecraft.world.item.Items.OAK_LOG, pos, fNorth, 0.5f, 0.5f, 0.0f, ign);
            check(logX != null && logX.getValue(net.minecraft.world.level.block.RotatedPillarBlock.AXIS) == net.minecraft.core.Direction.Axis.X, "bpex: log axis X");
            check(logY != null && logY.getValue(net.minecraft.world.level.block.RotatedPillarBlock.AXIS) == net.minecraft.core.Direction.Axis.Y, "bpex: log axis Y");
            check(logZ != null && logZ.getValue(net.minecraft.world.level.block.RotatedPillarBlock.AXIS) == net.minecraft.core.Direction.Axis.Z, "bpex: log axis Z");

            // 4. Carpet (outer canSurvive skipped -> succeeds even with air below; flags=0 on air fails).
            var airPos = new net.minecraft.core.BlockPos(8, 70, 8);
            check(Mc264BlockOps.evaluatePlacementState(lvl, null, net.minecraft.world.item.Items.CARPET.white(), airPos, fUp, 0.5f, 0.0f, 0.5f, none) == null,
                "bpex: flags=0 floating carpet -> null");
            var carpet = Mc264BlockOps.evaluatePlacementState(lvl, player, net.minecraft.world.item.Items.CARPET.white(), pos, fUp, 0.5f, 1.0f, 0.5f, ign);
            check(carpet != null && carpet.is(net.minecraft.world.level.block.Blocks.CARPET.white()), "bpex: carpet on unsupported stone -> white_carpet");

            // 5. Lantern (internal canSurvive in LanternBlock.getStateForPlacement): unsupported -> null,
            //    supported below -> hanging=false, supported above -> hanging=true (also null-player safe!).
            check(Mc264BlockOps.evaluatePlacementState(lvl, player, net.minecraft.world.item.Items.LANTERN, pos, fUp, 0.5f, 1.0f, 0.5f, ign) == null,
                "bpex: unsupported lantern returns null (vanilla getStateForPlacement)");
            check(Mc264BlockOps.evaluatePlacementState(lvl, null, net.minecraft.world.item.Items.LANTERN, pos, fUp, 0.5f, 1.0f, 0.5f, ign) == null,
                "bpex: unsupported lantern null-player safe");
            lvl.blocks.put(pos.below(), stone);
            var lanStand = Mc264BlockOps.evaluatePlacementState(lvl, null, net.minecraft.world.item.Items.LANTERN, pos, fUp, 0.5f, 1.0f, 0.5f, ign);
            check(lanStand != null && !lanStand.getValue(net.minecraft.world.level.block.LanternBlock.HANGING), "bpex: lantern standing");
            lvl.blocks.remove(pos.below());
            lvl.blocks.put(pos.above(), stone);
            var lanHang = Mc264BlockOps.evaluatePlacementState(lvl, null, net.minecraft.world.item.Items.LANTERN, pos, fDown, 0.5f, 0.0f, 0.5f, ign);
            check(lanHang != null && lanHang.getValue(net.minecraft.world.level.block.LanternBlock.HANGING), "bpex: lantern hanging");
            lvl.blocks.remove(pos.above());

            // 6. StandingAndWallBlockItem (torch): wall torch when horizontal + supported, standing fallback otherwise.
            var torchStand = Mc264BlockOps.evaluatePlacementState(lvl, null, net.minecraft.world.item.Items.TORCH, pos, fNorth, 0.5f, 0.5f, 0.0f, ign);
            check(torchStand != null && torchStand.is(net.minecraft.world.level.block.Blocks.TORCH), "bpex: unsupported torch falls back to standing");
            lvl.blocks.put(pos.south(), stone);
            var torchWall = Mc264BlockOps.evaluatePlacementState(lvl, null, net.minecraft.world.item.Items.TORCH, pos, fNorth, 0.5f, 0.5f, 0.0f, ign);
            check(torchWall != null && torchWall.is(net.minecraft.world.level.block.Blocks.WALL_TORCH)
                && torchWall.getValue(net.minecraft.world.level.block.WallTorchBlock.FACING) == net.minecraft.core.Direction.NORTH,
                "bpex: supported wall torch facing NORTH, got " + torchWall);
            lvl.blocks.remove(pos.south());

            // 7. Obstructed cell: flags=0 returns null, PLACEMENT_IGNORE_CELL succeeds.
            lvl.unobstructed = false;
            check(Mc264BlockOps.evaluatePlacementState(lvl, null, net.minecraft.world.item.Items.STONE, airPos, fUp, 0.5f, 0.0f, 0.5f, none) == null,
                "bpex: flags=0 obstructed -> null");
            check(Mc264BlockOps.evaluatePlacementState(lvl, null, net.minecraft.world.item.Items.STONE, airPos, fUp, 0.5f, 0.0f, 0.5f, ign) == stone,
                "bpex: IGNORE_CELL skips isUnobstructed");
            lvl.unobstructed = true;

            // 8. Non-BlockItem, unknown flag, OOB, unloaded target chunk, and unloaded neighbor chunk (no chunk load!).
            check(Mc264BlockOps.evaluatePlacementState(lvl, player, net.minecraft.world.item.Items.STICK, pos, fUp, 0.5f, 0.5f, 0.5f, ign) == null, "bpex: non-BlockItem -> null");
            check(Mc264BlockOps.evaluatePlacementState(lvl, player, net.minecraft.world.item.Items.OAK_STAIRS, pos, fUp, 0.5f, 0.5f, 0.5f, 2) == null, "bpex: unknown flag -> null");
            check(Mc264BlockOps.evaluatePlacementState(lvl, player, net.minecraft.world.item.Items.OAK_STAIRS, new net.minecraft.core.BlockPos(8, 500, 8), fUp, 0.5f, 0.5f, 0.5f, ign) == null, "bpex: OOB -> null");
            check(Mc264BlockOps.evaluatePlacementState(lvl, player, net.minecraft.world.item.Items.OAK_STAIRS, new net.minecraft.core.BlockPos(24, 64, 8), fUp, 0.5f, 0.5f, 0.5f, ign) == null, "bpex: unloaded target -> null");
            var edgePos = new net.minecraft.core.BlockPos(15, 64, 8); // chunk (1, 0) is unloaded!
            lvl.blocks.put(edgePos, stone);
            check(Mc264BlockOps.evaluatePlacementState(lvl, player, net.minecraft.world.item.Items.OAK_STAIRS, edgePos, fNorth, 0.5f, 0.5f, 0.0f, ign) == null,
                "bpex: unloaded neighbor chunk returns null without reading it");
            lvl.loadedChunks.add(Long.valueOf(chunkKey(1, 0)));
            check(Mc264BlockOps.evaluatePlacementState(lvl, player, net.minecraft.world.item.Items.OAK_STAIRS, edgePos, fNorth, 0.5f, 0.5f, 0.0f, ign) != null,
                "bpex: loaded neighbor chunk succeeds at border");
        }
    }

    private static void testBlockPropertiesPure() {
        final int op = com.marrow.hostcore.HostCallCodec.HC_BLOCK_PROPERTIES;
        final int reqLen = com.marrow.hostcore.HostCallCodec.BLOCK_PROPERTIES_REQ_WIRE_BYTES;
        final int respLen = com.marrow.hostcore.HostCallCodec.BLOCK_PROPERTIES_RESP_WIRE_BYTES;
        checkEq(184, op, "bp: HC_BLOCK_PROPERTIES == 184");
        checkEq(4, reqLen, "bp: reqLen == 4");
        checkEq(25, respLen, "bp: respLen == 25");
        check(com.marrow.hostcore.HostCallCodec.isHostCallOp(op), "bp: in HostCallCodec range");

        byte[] req = new byte[reqLen];
        com.marrow.hostcore.HostCallCodec.putLe32(req, 0, 1);
        byte[] out = new byte[respLen];

        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcBlockProperties(null, null, reqLen, out, respLen), "bp: null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcBlockProperties(null, req, reqLen, null, respLen), "bp: null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcBlockProperties(null, req, reqLen - 1, out, respLen), "bp: short inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcBlockProperties(null, new byte[reqLen + 1], reqLen + 1, out, respLen), "bp: long inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcBlockProperties(null, new byte[reqLen - 1], reqLen, out, respLen), "bp: short backing in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264BlockOps.hcBlockProperties(null, req, reqLen, out, respLen - 1), "bp: short outCap");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264BlockOps.hcBlockProperties(null, req, reqLen, new byte[respLen - 1], respLen), "bp: short backing out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_UNBOUND,
            Mc264BlockOps.hcBlockProperties(null, req, reqLen, out, respLen), "bp: null ad direct");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_UNBOUND,
            Mc264BlockOps.handleHostCall(null, op, req, reqLen, out, respLen), "bp: null ad dispatch");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264BlockOps.encodeBlockProperties(0, null, out, respLen - 1), "bp: encode short cap");
        out[0] = 1;
        checkEq(1, Mc264BlockOps.encodeBlockProperties(0, null, out, respLen), "bp: null fire len");
        checkEq(0, out[0], "bp: null fire absent");
        out[0] = 1;
        checkEq(1, Mc264BlockOps.encodeBlockProperties(-1, null, out, respLen), "bp: neg stateId len");
        checkEq(0, out[0], "bp: neg stateId absent");

        // Bytecode audit: FireBlockAccess has zero client refs; Mc264BlockOps dispatches hcBlockProperties,
        // uses IdMapper.byId (never Block.stateById), reads all 4 property getters + FireBlockAccess,
        // and performs zero reflection and zero chunk lookups.
        try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream("FireBlockAccess.class")) {
            check(is != null, "bp: readable FireBlockAccess.class");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean refsClient = false;
            for (java.lang.classfile.constantpool.PoolEntry pe : cm.constantPool()) {
                if (pe instanceof java.lang.classfile.constantpool.ClassEntry ce
                    && ce.asInternalName().startsWith("net/minecraft/client/")) {
                    refsClient = true;
                    break;
                }
            }
            check(!refsClient, "bp: FireBlockAccess has zero net/minecraft/client/ refs");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] failed reading FireBlockAccess.class", ioe);
        }

        try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream("Mc264BlockOps.class")) {
            check(is != null, "bp: readable Mc264BlockOps.class");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean dispatches = false;
            boolean callsById = false;
            boolean callsStateById = false;
            boolean callsDestroy = false;
            boolean callsBlast = false;
            boolean callsJump = false;
            boolean callsSpeed = false;
            boolean callsIgnite = false;
            boolean callsBurn = false;
            boolean callsChunk = false;
            boolean callsReflect = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                String mn = mm.methodName().stringValue();
                boolean inBp = mn.equals("hcBlockProperties") || mn.equals("encodeBlockProperties");
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        if (mn.equals("handleHostCall") && name.equals("hcBlockProperties")) {
                            dispatches = true;
                        } else if (inBp) {
                            if (name.equals("byId")) callsById = true;
                            if (name.equals("stateById")) callsStateById = true;
                            if (name.equals("getDestroySpeed")) callsDestroy = true;
                            if (name.equals("getExplosionResistance")) callsBlast = true;
                            if (name.equals("getJumpFactor")) callsJump = true;
                            if (name.equals("getSpeedFactor")) callsSpeed = true;
                            if (name.equals("marrow$getIgniteOdds")) callsIgnite = true;
                            if (name.equals("marrow$getBurnOdds")) callsBurn = true;
                            if (name.equals("getChunk") || name.equals("getChunkNow") || name.equals("getChunkAt")) {
                                callsChunk = true;
                            }
                            if (owner.startsWith("java/lang/reflect/") || owner.equals("java/lang/Class")) {
                                callsReflect = true;
                            }
                        }
                    }
                }
            }
            check(dispatches, "bp: handleHostCall dispatches hcBlockProperties");
            check(callsById, "bp: encodeBlockProperties calls IdMapper.byId");
            check(!callsStateById, "bp: encodeBlockProperties never calls Block.stateById");
            check(callsDestroy && callsBlast && callsJump && callsSpeed, "bp: reads all 4 property getters");
            check(callsIgnite && callsBurn, "bp: calls FireBlockAccess ignite and burn getters");
            check(!callsChunk, "bp: zero chunk lookups");
            check(!callsReflect, "bp: zero reflection");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] failed reading Mc264BlockOps.class", ioe);
        }
    }

    /** Isolated so compile-only MARROW_MC264_CP never loads Blocks, FireBlock, or Bootstrap. */
    private static final class BlockPropertiesBootstrapChecks {
        private BlockPropertiesBootstrapChecks() {}

        private static final class SingleClassLoader extends ClassLoader {
            SingleClassLoader(ClassLoader parent) {
                super(parent);
            }

            Class<?> define(String binaryName, byte[] bytes) {
                return defineClass(binaryName, bytes, 0, bytes.length);
            }
        }

        private static FireBlockAccess loadPatchedFire(Object unsafe, boolean dedicatedServer) throws Exception {
            ClassLoader baseCl = net.minecraft.world.level.block.FireBlock.class.getClassLoader();
            byte[] raw;
            try (java.io.InputStream in = baseCl.getResourceAsStream(
                com.marrow.hostcore.Mc264Hooks.CLS_FIRE_BLOCK + ".class")) {
                check(in != null, "bp: FireBlock.class resource present");
                raw = in.readAllBytes();
            }
            byte[] patched = com.marrow.hostcore.Mc264Hooks.patchClass(
                com.marrow.hostcore.Mc264Hooks.CLS_FIRE_BLOCK,
                raw,
                dedicatedServer,
                com.marrow.hostcore.ClassFileHooker.resolverFor(baseCl));
            check(patched != null, "bp: Mc264Hooks patches FireBlock (ded=" + dedicatedServer + ")");
            List<VerifyError> vErrs = com.marrow.hostcore.ClassFileHooker.verify(
                patched, com.marrow.hostcore.ClassFileHooker.resolverFor(baseCl));
            check(vErrs.isEmpty(), "bp: patched FireBlock passes ClassFile.verify (ded=" + dedicatedServer + "): " + vErrs);
            SingleClassLoader loader = new SingleClassLoader(baseCl);
            Class<?> cls = loader.define("net.minecraft.world.level.block.FireBlock", patched);
            Object inst = ContainerInUseBootstrapChecks.alloc(unsafe, cls);
            check(inst instanceof FireBlockAccess, "bp: patched FireBlock implements FireBlockAccess");

            java.lang.reflect.Field fIgn = net.minecraft.world.level.block.FireBlock.class.getDeclaredField("igniteOdds");
            java.lang.reflect.Field fBurn = net.minecraft.world.level.block.FireBlock.class.getDeclaredField("burnOdds");
            fIgn.setAccessible(true);
            fBurn.setAccessible(true);
            ContainerInUseBootstrapChecks.setField(inst, cls, "igniteOdds", fIgn.get(Blocks.FIRE));
            ContainerInUseBootstrapChecks.setField(inst, cls, "burnOdds", fBurn.get(Blocks.FIRE));
            return (FireBlockAccess) inst;
        }

        private static void checkProps(
            FireBlockAccess fire,
            BlockState state,
            float expDestroy, float expBlast, float expJump, float expSpeed,
            int expIgnite, int expBurn,
            String label
        ) {
            int sid = Block.getId(state);
            byte[] out = new byte[com.marrow.hostcore.HostCallCodec.BLOCK_PROPERTIES_RESP_WIRE_BYTES];
            int rc = Mc264BlockOps.encodeBlockProperties(sid, fire, out, out.length);
            checkEq(25, rc, "bp: " + label + " rc");
            checkEq(1, out[0] & 0xFF, "bp: " + label + " present");
            int dBits = com.marrow.hostcore.HostCallCodec.getLe32(out, 1);
            int bBits = com.marrow.hostcore.HostCallCodec.getLe32(out, 5);
            int jBits = com.marrow.hostcore.HostCallCodec.getLe32(out, 9);
            int sBits = com.marrow.hostcore.HostCallCodec.getLe32(out, 13);
            check(dBits != 0x8000_0000 && bBits != 0x8000_0000 && jBits != 0x8000_0000 && sBits != 0x8000_0000,
                "bp: " + label + " no -0.0f");
            checkNear(expDestroy, Float.intBitsToFloat(dBits), "bp: " + label + " destroy_time");
            checkNear(expBlast, Float.intBitsToFloat(bBits), "bp: " + label + " explosion_resistance");
            checkNear(expJump, Float.intBitsToFloat(jBits), "bp: " + label + " jump_factor");
            checkNear(expSpeed, Float.intBitsToFloat(sBits), "bp: " + label + " speed_factor");
            checkEq(expIgnite, com.marrow.hostcore.HostCallCodec.getLe32(out, 17), "bp: " + label + " ignite_odds");
            checkEq(expBurn, com.marrow.hostcore.HostCallCodec.getLe32(out, 21), "bp: " + label + " burn_odds");
        }

        private static void checkAbsent(FireBlockAccess fire, int sid, String label) {
            byte[] out = new byte[com.marrow.hostcore.HostCallCodec.BLOCK_PROPERTIES_RESP_WIRE_BYTES];
            out[0] = 1;
            int rc = Mc264BlockOps.encodeBlockProperties(sid, fire, out, out.length);
            checkEq(1, rc, "bp: " + label + " rc");
            checkEq(0, out[0] & 0xFF, "bp: " + label + " absent");
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] BlockPropertiesBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            Object unsafe = ContainerInUseBootstrapChecks.getUnsafe();
            FireBlockAccess clientFire = loadPatchedFire(unsafe, false);
            FireBlockAccess serverFire = loadPatchedFire(unsafe, true);

            BlockState oakSlabDry = Blocks.OAK_SLAB.defaultBlockState()
                .setValue(net.minecraft.world.level.block.SlabBlock.WATERLOGGED, false);
            BlockState oakSlabWet = Blocks.OAK_SLAB.defaultBlockState()
                .setValue(net.minecraft.world.level.block.SlabBlock.WATERLOGGED, true);
            BlockState oakStairsDry = Blocks.OAK_STAIRS.defaultBlockState()
                .setValue(net.minecraft.world.level.block.StairBlock.WATERLOGGED, false);
            BlockState oakStairsWet = Blocks.OAK_STAIRS.defaultBlockState()
                .setValue(net.minecraft.world.level.block.StairBlock.WATERLOGGED, true);

            for (boolean ded : new boolean[] { false, true }) {
                FireBlockAccess fire = ded ? serverFire : clientFire;
                String tag = ded ? "srv/" : "cli/";
                checkProps(fire, Blocks.AIR.defaultBlockState(), 0.0f, 0.0f, 1.0f, 1.0f, 0, 0, tag + "air");
                checkProps(fire, Blocks.STONE.defaultBlockState(), 1.5f, 6.0f, 1.0f, 1.0f, 0, 0, tag + "stone");
                checkProps(fire, Blocks.HONEY_BLOCK.defaultBlockState(), 0.0f, 0.0f, 0.5f, 0.4f, 0, 0, tag + "honey");
                checkProps(fire, Blocks.SOUL_SAND.defaultBlockState(), 0.5f, 0.5f, 1.0f, 0.4f, 0, 0, tag + "soul_sand");
                checkProps(fire, Blocks.OAK_PLANKS.defaultBlockState(), 2.0f, 3.0f, 1.0f, 1.0f, 5, 20, tag + "oak_planks");
                checkProps(fire, oakSlabDry, 2.0f, 3.0f, 1.0f, 1.0f, 5, 20, tag + "oak_slab_dry");
                checkProps(fire, oakSlabWet, 2.0f, 3.0f, 1.0f, 1.0f, 0, 0, tag + "oak_slab_wet");
                checkProps(fire, oakStairsDry, 2.0f, 3.0f, 1.0f, 1.0f, 5, 20, tag + "oak_stairs_dry");
                checkProps(fire, oakStairsWet, 2.0f, 3.0f, 1.0f, 1.0f, 0, 0, tag + "oak_stairs_wet");
                checkProps(fire, Blocks.BEDROCK.defaultBlockState(), -1.0f, 3_600_000.0f, 1.0f, 1.0f, 0, 0, tag + "bedrock");
                checkProps(fire, Blocks.OAK_LEAVES.defaultBlockState(), 0.2f, 0.2f, 1.0f, 1.0f, 30, 60, tag + "oak_leaves");
                checkProps(fire, Blocks.BOOKSHELF.defaultBlockState(), 1.5f, 1.5f, 1.0f, 1.0f, 30, 20, tag + "bookshelf");
                checkProps(fire, Blocks.TNT.defaultBlockState(), 0.0f, 0.0f, 1.0f, 1.0f, 15, 100, tag + "tnt");
            }

            // Custom Marrow flammability filter runs through patched FireBlock.getIgniteOdds/getBurnOdds.
            BlockState stoneSlabDry = Blocks.STONE_SLAB.defaultBlockState()
                .setValue(net.minecraft.world.level.block.SlabBlock.WATERLOGGED, false);
            BlockState stoneSlabWet = Blocks.STONE_SLAB.defaultBlockState()
                .setValue(net.minecraft.world.level.block.SlabBlock.WATERLOGGED, true);
            Mc264CraftBlockOps.registerFireOdds(Blocks.STONE_SLAB, 12, 34);
            try {
                checkProps(clientFire, stoneSlabDry, 2.0f, 6.0f, 1.0f, 1.0f, 12, 34, "custom_fire_dry");
                checkProps(clientFire, stoneSlabWet, 2.0f, 6.0f, 1.0f, 1.0f, 0, 0, "custom_fire_wet");
            } finally {
                java.lang.reflect.Field fMap = Mc264CraftBlockOps.class.getDeclaredField("FIRE_ODDS");
                fMap.setAccessible(true);
                ((Map<?, ?>) fMap.get(null)).remove(Blocks.STONE_SLAB);
            }

            // Invalid/out-of-range state IDs and null FireBlockAccess fail closed (never fall back to AIR).
            int regSize = Block.BLOCK_STATE_REGISTRY.size();
            check(regSize > 1000, "bp: BLOCK_STATE_REGISTRY populated");
            checkAbsent(clientFire, -1, "sid -1");
            checkAbsent(clientFire, Integer.MIN_VALUE, "sid MIN_VALUE");
            checkAbsent(clientFire, regSize, "sid == size");
            checkAbsent(clientFire, regSize + 1000, "sid == size+1000");
            checkAbsent(clientFire, 0x4000_0000, "sid MOD_BLOCK_STATE_BIT");
            checkAbsent(clientFire, Integer.MAX_VALUE, "sid MAX_VALUE");
            checkAbsent(null, Block.getId(Blocks.OAK_PLANKS.defaultBlockState()), "unpatched fire");

            // Full-registry sweep: every vanilla 26.4.1 state encodes cleanly and matches defaultDestroyTime().
            byte[] sweepOut = new byte[com.marrow.hostcore.HostCallCodec.BLOCK_PROPERTIES_RESP_WIRE_BYTES];
            int badStates = 0;
            for (int sid = 0; sid < regSize; sid++) {
                BlockState st = Block.BLOCK_STATE_REGISTRY.byId(sid);
                if (st == null) continue;
                float ds = st.getDestroySpeed(
                    net.minecraft.world.level.EmptyBlockGetter.INSTANCE, net.minecraft.core.BlockPos.ZERO);
                if (Float.compare(ds, st.getBlock().defaultDestroyTime()) != 0) {
                    badStates++;
                    continue;
                }
                int rc = Mc264BlockOps.encodeBlockProperties(sid, clientFire, sweepOut, sweepOut.length);
                if (rc != 25 || sweepOut[0] != 1) {
                    badStates++;
                    continue;
                }
                if (com.marrow.hostcore.HostCallCodec.getLe32(sweepOut, 17) < 0
                    || com.marrow.hostcore.HostCallCodec.getLe32(sweepOut, 21) < 0) {
                    badStates++;
                }
            }
            checkEq(0, badStates, "bp: all " + regSize + " registry states match defaultDestroyTime and encode cleanly");

            // End-to-end handleHostCall: unpatched Blocks.FIRE fails closed (or succeeds if agent-woven),
            // and shutdown runtime fails closed.
            java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("marrow-wops-bp-");
            HostCoreRuntime rt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmp, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter ad = new Mc264Adapter(rt);
                byte[] req = new byte[4];
                com.marrow.hostcore.HostCallCodec.putLe32(req, 0, Block.getId(Blocks.OAK_PLANKS.defaultBlockState()));
                byte[] out = new byte[25];
                int rc = Mc264BlockOps.handleHostCall(
                    ad, com.marrow.hostcore.HostCallCodec.HC_BLOCK_PROPERTIES, req, 4, out, 25);
                if (Blocks.FIRE instanceof FireBlockAccess) {
                    checkEq(25, rc, "bp: agent-woven handleHostCall");
                    checkEq(5, com.marrow.hostcore.HostCallCodec.getLe32(out, 17), "bp: agent-woven oak ignite");
                } else {
                    checkEq(1, rc, "bp: unpatched Blocks.FIRE fails closed rc");
                    checkEq(0, out[0] & 0xFF, "bp: unpatched Blocks.FIRE fails closed tag");
                }
                rt.shutdown();
                out[0] = 1;
                checkEq(1, Mc264BlockOps.handleHostCall(
                    ad, com.marrow.hostcore.HostCallCodec.HC_BLOCK_PROPERTIES, req, 4, out, 25),
                    "bp: shutdown rt rc");
                checkEq(0, out[0] & 0xFF, "bp: shutdown rt absent");
            } finally {
                if (!rt.isShutdown()) rt.shutdown();
                try {
                    java.nio.file.Files.deleteIfExists(tmp);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
            }
        }
    }

    private static byte[] clientRenderStackReq(int x, int y, int z) {
        byte[] req = new byte[com.marrow.hostcore.HostCallCodec.CLIENT_RENDER_STACK_REQ_WIRE_BYTES];
        com.marrow.hostcore.HostCallCodec.putLe32(req, 0, x);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 4, y);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 8, z);
        return req;
    }

    private static void testClientBlockRenderStackPure() {
        final int op = com.marrow.hostcore.HostCallCodec.HC_CLIENT_BLOCK_RENDER_STACK;
        final int reqLen = com.marrow.hostcore.HostCallCodec.CLIENT_RENDER_STACK_REQ_WIRE_BYTES;
        final int respLen = com.marrow.hostcore.HostCallCodec.CLIENT_RENDER_STACK_RESP_WIRE_BYTES;
        checkEq(186, op, "crs: HC_CLIENT_BLOCK_RENDER_STACK == 186");
        checkEq(12, reqLen, "crs: reqLen == 12");
        checkEq(23, respLen, "crs: respLen == 23");
        check(com.marrow.hostcore.HostCallCodec.isHostCallOp(op), "crs: in HostCallCodec range");

        byte[] req = clientRenderStackReq(1, 64, 2);
        byte[] out = new byte[respLen];
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcClientBlockRenderStack(null, null, reqLen, out, respLen), "crs: null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcClientBlockRenderStack(null, req, reqLen, null, respLen), "crs: null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcClientBlockRenderStack(null, req, reqLen - 1, out, respLen), "crs: short inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcClientBlockRenderStack(null, new byte[reqLen + 1], reqLen + 1, out, respLen), "crs: long inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcClientBlockRenderStack(null, new byte[reqLen - 1], reqLen, out, respLen), "crs: short backing in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264BlockOps.hcClientBlockRenderStack(null, req, reqLen, out, respLen - 1), "crs: short outCap");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264BlockOps.hcClientBlockRenderStack(null, req, reqLen, new byte[respLen - 1], respLen), "crs: short backing out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_UNBOUND,
            Mc264BlockOps.hcClientBlockRenderStack(null, req, reqLen, out, respLen), "crs: null ad direct");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_UNBOUND,
            Mc264BlockOps.handleHostCall(null, op, req, reqLen, out, respLen), "crs: null ad dispatch");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264BlockOps.encodeClientBlockRenderStack(null, 0, 64, 0, null, out, respLen - 1), "crs: encode short cap");
        out[0] = 1;
        checkEq(1, Mc264BlockOps.encodeClientBlockRenderStack(null, 0, 64, 0, null, out, respLen), "crs: null level len");
        checkEq(0, out[0], "crs: null level absent");

        // Pure bounded LRU, dedup, generation-tag, world-swap, collision-skip, and wrap-around checks.
        Mc264BlockOps.ClientRenderStackTable<String> tbl = new Mc264BlockOps.ClientRenderStackTable<>(3);
        Object worldA = new Object();
        Object worldB = new Object();
        int[] builds = new int[1];
        long kA = tbl.intern(worldA, "pot-a", () -> { builds[0]++; return "A"; }, null);
        long kADup = tbl.intern(worldA, "pot-a", () -> { builds[0]++; return "A2"; }, null);
        check(com.marrow.hostcore.HostCallCodec.isClientRenderStackKey(kA), "crs: kA tagged");
        checkEq(kA, kADup, "crs: identical visualKey deduplicates");
        checkEq(1, builds[0], "crs: dedup hit skips supplier");
        long kB = tbl.intern(worldA, "pot-b", () -> "B", null);
        long kC = tbl.intern(worldA, "pot-c", () -> "C", null);
        check(kA != kB && kB != kC && kA != kC, "crs: distinct visualKeys get distinct handles");
        // Touch kA via resolve so kB becomes LRU eldest.
        check("A".equals(tbl.resolve(worldA, kA)), "crs: resolve kA");
        long kD = tbl.intern(worldA, "pot-d", () -> "D", null);
        checkEq(3, tbl.size(), "crs: bounded at maxEntries");
        check(tbl.resolve(worldA, kB) == null, "crs: LRU evicted kB");
        check("A".equals(tbl.resolve(worldA, kA)), "crs: touched kA retained");
        check("C".equals(tbl.resolve(worldA, kC)), "crs: kC retained");
        check("D".equals(tbl.resolve(worldA, kD)), "crs: kD retained");
        // Re-interning evicted kB gets a fresh monotonic seq (never reuses kB).
        long kB2 = tbl.intern(worldA, "pot-b", () -> "B2", null);
        check(kB2 != kB && "B2".equals(tbl.resolve(worldA, kB2)), "crs: evicted seq not reused");
        check(tbl.resolve(worldA, kB) == null, "crs: old kB stays dead");

        // World swap without explicit clear invalidates worldA handles and bumps generation.
        int genA = tbl.generation();
        check(tbl.resolve(worldB, kB2) == null, "crs: cross-world resolve fails closed");
        check(tbl.generation() != genA && tbl.size() == 0, "crs: cross-world resolve clears and bumps gen");
        long kW2 = tbl.intern(worldB, "pot-a", () -> "A-w2", null);
        check(kW2 != kA && "A-w2".equals(tbl.resolve(worldB, kW2)), "crs: new world gets new gen handle");
        check(tbl.resolve(worldB, kA) == null, "crs: stale worldA handle rejected in worldB");

        // Null level clears; explicit clear bumps generation.
        checkEq(0L, tbl.intern(null, "pot-a", () -> "X", null), "crs: null level intern rejected");
        checkEq(0, tbl.size(), "crs: null level clears table");
        long kW3 = tbl.intern(worldB, "pot-a", () -> "A-w3", null);
        tbl.clear();
        check(tbl.resolve(worldB, kW3) == null, "crs: clear invalidates handle");

        // Collision-skip predicate and all-reserved fail-closed.
        int gNow = tbl.generation();
        long skipMe = com.marrow.hostcore.HostCallCodec.packClientRenderStackKey(gNow, 1);
        long kSkip = tbl.intern(worldA, "skip", () -> "S", k -> k == skipMe);
        check(kSkip != 0L && kSkip != skipMe, "crs: skips reserved item hash");
        checkEq(0L, tbl.intern(worldA, "blocked", () -> "NO", k -> true), "crs: all-reserved returns 0");

        // Sequence exhaustion rolls generation (including 20-bit wrap 0xFFFFF -> 1) and clears prior entries.
        int maxField = com.marrow.hostcore.HostCallCodec.CLIENT_RENDER_STACK_KEY_FIELD_MASK;
        tbl.clear();
        tbl.setCountersForTest(maxField, maxField);
        long kLast = tbl.intern(worldA, "last", () -> "L", null);
        checkEq(com.marrow.hostcore.HostCallCodec.packClientRenderStackKey(maxField, maxField), kLast, "crs: max gen/seq");
        long kWrap = tbl.intern(worldA, "wrap", () -> "W", null);
        checkEq(1, tbl.generation(), "crs: gen wraps to 1 (never 0)");
        checkEq(com.marrow.hostcore.HostCallCodec.packClientRenderStackKey(1, 1), kWrap, "crs: wrapped key");
        check(tbl.resolve(worldA, kLast) == null, "crs: pre-wrap handle invalidated");
        check("W".equals(tbl.resolve(worldA, kWrap)), "crs: post-wrap handle valid");

        // 512-entry default cap.
        Mc264BlockOps.ClientRenderStackTable<Integer> big =
            new Mc264BlockOps.ClientRenderStackTable<>(com.marrow.hostcore.HostCallCodec.CLIENT_RENDER_STACK_MAX_ENTRIES);
        long firstBig = 0L;
        for (int i = 0; i < 600; i++) {
            final int v = i;
            long k = big.intern(worldA, Integer.valueOf(i), () -> Integer.valueOf(v), null);
            if (i == 0) firstBig = k;
        }
        checkEq(512, big.size(), "crs: 512 cap enforced");
        check(big.resolve(worldA, firstBig) == null, "crs: earliest of 600 evicted");

        // Bytecode audit: zero client refs, zero authlib refs, zero reflection, zero chunk loads,
        // zero inventory/loot/note-block/NBT/profile-resolve/ComponentInternBridge calls.
        for (String cls : new String[] {
            "Mc264BlockOps.class",
            "Mc264BlockOps$ClientRenderStackTable.class",
            "Mc264BlockOps$PotVisualKey.class",
            "Mc264BlockOps$SkullVisualKey.class",
            "Mc264BlockOps$SanitizedPotSide.class",
        }) {
            try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream(cls)) {
                check(is != null, "crs: readable " + cls);
                java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
                for (java.lang.classfile.constantpool.PoolEntry pe : cm.constantPool()) {
                    if (pe instanceof java.lang.classfile.constantpool.ClassEntry ce) {
                        String in = ce.asInternalName();
                        check(!in.startsWith("net/minecraft/client/"), "crs: no client ref in " + cls + ": " + in);
                        check(!in.startsWith("com/mojang/authlib/"), "crs: no authlib ref in " + cls + ": " + in);
                    }
                }
                if ("Mc264BlockOps.class".equals(cls)) {
                    boolean dispatches = false;
                    boolean callsGetChunkNow = false;
                    boolean callsGetBe = false;
                    boolean usesCheck = false;
                    boolean callsGetDecorations = false;
                    boolean callsGetOwnerProfile = false;
                    for (java.lang.classfile.MethodModel mm : cm.methods()) {
                        if (mm.code().isEmpty()) continue;
                        String mn = mm.methodName().stringValue();
                        boolean inCrs = mn.equals("hcClientBlockRenderStack")
                            || mn.equals("encodeClientBlockRenderStack")
                            || mn.equals("sanitizePotSide")
                            || mn.equals("resolveClientRenderStack")
                            || mn.startsWith("lambda$encodeClientBlockRenderStack$");
                        for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                            if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                String owner = inv.owner().asInternalName();
                                String name = inv.name().stringValue();
                                if (mn.equals("handleHostCall") && name.equals("hcClientBlockRenderStack")) {
                                    dispatches = true;
                                }
                                if (inCrs) {
                                    if (name.equals("getChunkNow")) callsGetChunkNow = true;
                                    if (name.equals("getBlockEntity")) callsGetBe = true;
                                    if (name.equals("getDecorations")) callsGetDecorations = true;
                                    if (name.equals("getOwnerProfile")) callsGetOwnerProfile = true;
                                    check(!owner.startsWith("java/lang/reflect/")
                                        && !owner.startsWith("java/lang/invoke/MethodHandle")
                                        && !(owner.equals("java/lang/Class") && name.equals("forName")),
                                        "crs: zero reflection in " + mn + ": " + owner + "." + name);
                                    check(!owner.equals("com/marrow/hostcore/ComponentInternBridge"),
                                        "crs: isolated from ComponentInternBridge in " + mn);
                                    check(!name.equals("getChunk") && !name.equals("getChunkAt")
                                        && !name.equals("getTheItem") && !name.equals("getLootTable")
                                        && !name.equals("getNoteBlockSound") && !name.equals("collectImplicitComponents")
                                        && !name.equals("getUpdateTag") && !name.equals("saveAdditional")
                                        && !name.equals("partialProfile") && !name.equals("resolveProfile")
                                        && !name.equals("fetchByNameOrId"),
                                        "crs: forbidden call in " + mn + ": " + owner + "." + name);
                                }
                            } else if (inCrs && ce instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                                if (fi.owner().asInternalName().equals("net/minecraft/world/level/chunk/LevelChunk$EntityCreationType")
                                    && fi.name().stringValue().equals("CHECK")) {
                                    usesCheck = true;
                                }
                            }
                        }
                    }
                    check(dispatches, "crs: handleHostCall dispatches hcClientBlockRenderStack");
                    check(callsGetChunkNow, "crs: uses getChunkNow");
                    check(callsGetBe && usesCheck, "crs: uses getBlockEntity(CHECK)");
                    check(callsGetDecorations, "crs: reads getDecorations");
                    check(callsGetOwnerProfile, "crs: reads getOwnerProfile");
                }
            } catch (java.io.IOException ioe) {
                throw new AssertionError("[Mc264WorldOpsTest] failed reading " + cls, ioe);
            }
        }

        // Verify Mc264HudPhases.replayItem routes through resolveItemStackForUiIcon.
        try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream("Mc264HudPhases.class")) {
            check(is != null, "crs: readable Mc264HudPhases.class");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean callsUiIcon = false;
            boolean checksKey = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (!mm.methodName().stringValue().equals("replayItem") || mm.code().isEmpty()) continue;
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        if (inv.name().stringValue().equals("resolveItemStackForUiIcon")) callsUiIcon = true;
                        if (inv.name().stringValue().equals("isClientRenderStackKey")) checksKey = true;
                    }
                }
            }
            check(callsUiIcon && checksKey, "crs: Mc264HudPhases.replayItem resolves UI render handles");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] failed reading Mc264HudPhases.class", ioe);
        }

        // Verify Mc264Adapter isolates resolveClientRenderStack to resolveItemStackForUiIcon and clears on lifecycle hooks.
        try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream("Mc264Adapter.class")) {
            check(is != null, "crs: readable Mc264Adapter.class");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            java.util.Set<String> clearCallers = new java.util.HashSet<>();
            java.util.Set<String> resolveCallers = new java.util.HashSet<>();
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                String mn = mm.methodName().stringValue();
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                        && inv.owner().asInternalName().equals("com/marrow/mc264/Mc264BlockOps")) {
                        if (inv.name().stringValue().equals("clearClientRenderStacks")) clearCallers.add(mn);
                        if (inv.name().stringValue().equals("resolveClientRenderStack")) resolveCallers.add(mn);
                    }
                }
            }
            check(resolveCallers.equals(java.util.Set.of("resolveItemStackForUiIcon")),
                "crs: only resolveItemStackForUiIcon calls resolveClientRenderStack, got " + resolveCallers);
            for (String hook : new String[] {
                "uninstall", "onHudDisconnected", "onClientDisconnect", "onClientClose", "onClientLevelChanged"
            }) {
                check(clearCallers.contains(hook), "crs: Mc264Adapter." + hook + " clears client render stacks");
            }
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] failed reading Mc264Adapter.class", ioe);
        }
    }

    private static final class ClientBlockRenderStackBootstrapChecks {
        private ClientBlockRenderStackBootstrapChecks() {}

        private record Decoded(int kind, boolean hasAppearance, int stateId, long itemHash, long renderKey) {}

        private static final class StubChunk extends net.minecraft.world.level.chunk.LevelChunk {
            Map<net.minecraft.core.BlockPos, BlockState> states;
            Map<net.minecraft.core.BlockPos, net.minecraft.world.level.block.entity.BlockEntity> bes;
            boolean empty;

            StubChunk() {
                super(null, null);
            }

            @Override public boolean isEmpty() { return empty; }

            @Override
            public BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                return states.getOrDefault(pos, Blocks.AIR.defaultBlockState());
            }

            @Override
            public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(
                net.minecraft.core.BlockPos pos,
                net.minecraft.world.level.chunk.LevelChunk.EntityCreationType type
            ) {
                check(type == net.minecraft.world.level.chunk.LevelChunk.EntityCreationType.CHECK,
                    "crs: must use EntityCreationType.CHECK");
                return bes.get(pos);
            }
        }

        private static final class StubChunkCache extends net.minecraft.client.multiplayer.ClientChunkCache {
            Map<Long, net.minecraft.world.level.chunk.LevelChunk> loaded;

            StubChunkCache() {
                super(null, 0);
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkNow(int cx, int cz) {
                return loaded.get(net.minecraft.world.level.ChunkPos.pack(cx, cz));
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunk(
                int cx, int cz, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load
            ) {
                throw new AssertionError("crs: unexpected getChunk(" + cx + ", " + cz + ", load=" + load + ")");
            }
        }

        private static final class StubClientLevel extends net.minecraft.client.multiplayer.ClientLevel {
            StubChunkCache cache;
            boolean clientSide;

            StubClientLevel() {
                super(null, null, null, null, 0, 0, null, 0);
            }

            @Override public net.minecraft.client.multiplayer.ClientChunkCache getChunkSource() { return cache; }
            @Override public boolean isClientSide() { return clientSide; }
            @Override public int getMinY() { return -64; }
            @Override public int getHeight() { return 384; }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkAt(net.minecraft.core.BlockPos pos) {
                throw new AssertionError("crs: unexpected getChunkAt(" + pos + ")");
            }
        }

        private static Decoded callPresent(Mc264Adapter ad, int x, int y, int z, String label) {
            byte[] req = clientRenderStackReq(x, y, z);
            byte[] out = new byte[com.marrow.hostcore.HostCallCodec.CLIENT_RENDER_STACK_RESP_WIRE_BYTES];
            int rc = Mc264BlockOps.handleHostCall(
                ad, com.marrow.hostcore.HostCallCodec.HC_CLIENT_BLOCK_RENDER_STACK, req, req.length, out, out.length);
            checkEq(out.length, rc, label + " rc");
            checkEq(1, out[0] & 0xFF, label + " present");
            int kind = out[1] & 0xFF;
            int flags = out[2] & 0xFF;
            checkEq(0, flags & ~com.marrow.hostcore.HostCallCodec.CLIENT_RENDER_STACK_FLAG_HAS_APPEARANCE,
                label + " reserved flags zero");
            return new Decoded(
                kind,
                (flags & com.marrow.hostcore.HostCallCodec.CLIENT_RENDER_STACK_FLAG_HAS_APPEARANCE) != 0,
                com.marrow.hostcore.HostCallCodec.getLe32(out, 3),
                com.marrow.hostcore.HostCallCodec.getLe64(out, 7),
                com.marrow.hostcore.HostCallCodec.getLe64(out, 15)
            );
        }

        private static void checkAbsent(Mc264Adapter ad, int x, int y, int z, String label) {
            byte[] req = clientRenderStackReq(x, y, z);
            byte[] out = new byte[com.marrow.hostcore.HostCallCodec.CLIENT_RENDER_STACK_RESP_WIRE_BYTES];
            out[0] = 1;
            int rc = Mc264BlockOps.handleHostCall(
                ad, com.marrow.hostcore.HostCallCodec.HC_CLIENT_BLOCK_RENDER_STACK, req, req.length, out, out.length);
            checkEq(1, rc, label + " absent len");
            checkEq(0, out[0] & 0xFF, label + " absent tag");
        }

        private static net.minecraft.world.item.component.ResolvableProfile parseStaticProfile(
            String name, int[] uuid, String texVal, String texSig
        ) {
            CompoundTag tag = new CompoundTag();
            tag.putString("name", name);
            tag.put("id", new IntArrayTag(uuid));
            ListTag props = new ListTag();
            CompoundTag prop = new CompoundTag();
            prop.putString("name", "textures");
            prop.putString("value", texVal);
            prop.putString("signature", texSig);
            props.add(prop);
            tag.put("properties", props);
            net.minecraft.world.item.component.ResolvableProfile rp =
                net.minecraft.world.item.component.ResolvableProfile.CODEC
                    .parse(net.minecraft.nbt.NbtOps.INSTANCE, tag)
                    .getOrThrow(msg -> new AssertionError("crs: profile parse failed: " + msg));
            check(rp instanceof net.minecraft.world.item.component.ResolvableProfile.Static,
                "crs: parsed profile is Static for " + name);
            return rp;
        }

        private static void applyPotDecorations(
            net.minecraft.world.level.block.entity.DecoratedPotBlockEntity pot,
            net.minecraft.world.level.block.entity.PotDecorations dec,
            CompoundTag secretCustomData
        ) {
            net.minecraft.core.component.DataComponentMap.Builder b =
                net.minecraft.core.component.DataComponentMap.builder()
                    .set(net.minecraft.core.component.DataComponents.POT_DECORATIONS, dec);
            if (secretCustomData != null) {
                b.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA,
                    net.minecraft.world.item.component.CustomData.of(secretCustomData));
                b.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("SecretPot"));
            }
            pot.applyComponents(b.build(), net.minecraft.core.component.DataComponentPatch.EMPTY);
        }

        private static void applySkullComponents(
            net.minecraft.world.level.block.entity.SkullBlockEntity skull,
            net.minecraft.world.item.component.ResolvableProfile profile,
            boolean withPrivateExtras
        ) {
            net.minecraft.core.component.DataComponentMap.Builder b =
                net.minecraft.core.component.DataComponentMap.builder();
            if (profile != null) {
                b.set(net.minecraft.core.component.DataComponents.PROFILE, profile);
            }
            if (withPrivateExtras) {
                b.set(net.minecraft.core.component.DataComponents.NOTE_BLOCK_SOUND,
                    Identifier.withDefaultNamespace("entity.creeper.primed"));
                b.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("SecretHead"));
                CompoundTag secret = new CompoundTag();
                secret.putString("cmd", "say nope");
                b.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA,
                    net.minecraft.world.item.component.CustomData.of(secret));
            }
            skull.applyComponents(b.build(), net.minecraft.core.component.DataComponentPatch.EMPTY);
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] ClientBlockRenderStackBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            if (!Mc264BlockOps.areItemComponentsBound()) {
                net.minecraft.core.HolderLookup.Provider worldLookup =
                    net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
                net.minecraft.core.HolderLookup.Provider reloadable =
                    net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
                for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> p
                    : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                    p.apply();
                }
            }

            Object unsafe = ContainerInUseBootstrapChecks.getUnsafe();
            java.nio.file.Path tmpClient = java.nio.file.Files.createTempDirectory("marrow-wops-crs-c-");
            java.nio.file.Path tmpDed = java.nio.file.Files.createTempDirectory("marrow-wops-crs-d-");
            HostCoreRuntime clientRt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpClient, HostAbi.MC_26_4_1, true, false, false);
            HostCoreRuntime dedRt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpDed, HostAbi.MC_26_4_1, true, false, true);
            Mc264BlockOps.clearClientRenderStacks();
            try {
                Mc264Adapter clientAd = new Mc264Adapter(clientRt);
                Mc264Adapter dedAd = new Mc264Adapter(dedRt);

                StubChunk chunk00 = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                chunk00.states = new HashMap<>();
                chunk00.bes = new HashMap<>();
                StubChunk chunkNeg = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                chunkNeg.states = new HashMap<>();
                chunkNeg.bes = new HashMap<>();
                StubChunk emptyChunk = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                emptyChunk.states = new HashMap<>();
                emptyChunk.bes = new HashMap<>();
                emptyChunk.empty = true;

                StubChunkCache cache = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunkCache.class);
                cache.loaded = new HashMap<>();
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(0, 0), chunk00);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(-1, -1), chunkNeg);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(0, 2), emptyChunk);

                StubClientLevel level1 = ContainerInUseBootstrapChecks.alloc(unsafe, StubClientLevel.class);
                level1.cache = cache;
                level1.clientSide = true;
                StubClientLevel level2 = ContainerInUseBootstrapChecks.alloc(unsafe, StubClientLevel.class);
                level2.cache = cache;
                level2.clientSide = true;

                final net.minecraft.world.level.Level[] activeLevel = { level1 };
                final boolean[] onClientThread = { true };
                Mc264BlockOps.setClientLookup(new Mc264BlockOps.ClientLookup() {
                    @Override public net.minecraft.world.level.Level levelForDim(int dim) { return activeLevel[0]; }
                    @Override public net.minecraft.world.entity.player.Player localPlayer() { return null; }
                    @Override public boolean isClientThread() { return onClientThread[0]; }
                    @Override public net.minecraft.world.level.Level clientLevel() { return activeLevel[0]; }
                });

                BlockState potState = Blocks.DECORATED_POT.defaultBlockState();
                int potStateId = Block.getId(potState);
                long potHash = Xxh64.hash("minecraft:decorated_pot");
                var DC = net.minecraft.core.component.DataComponents.class;
                check(DC != null, "crs: DataComponents loaded");

                // 1. Two decorated pots with identical state_id and different sherds.
                var pAngler = new net.minecraft.core.BlockPos(1, 64, 1);
                var beAngler = new net.minecraft.world.level.block.entity.DecoratedPotBlockEntity(pAngler, potState);
                var anglerTpl = new net.minecraft.world.item.ItemStackTemplate(net.minecraft.world.item.Items.ANGLER_POTTERY_SHERD);
                applyPotDecorations(beAngler, new net.minecraft.world.level.block.entity.PotDecorations(
                    java.util.Optional.empty(), java.util.Optional.empty(),
                    java.util.Optional.empty(), java.util.Optional.of(anglerTpl)), null);
                chunk00.states.put(pAngler, potState);
                chunk00.bes.put(pAngler, beAngler);

                var pArcher = new net.minecraft.core.BlockPos(2, 64, 1);
                var beArcher = new net.minecraft.world.level.block.entity.DecoratedPotBlockEntity(pArcher, potState);
                var archerTpl = new net.minecraft.world.item.ItemStackTemplate(net.minecraft.world.item.Items.ARCHER_POTTERY_SHERD);
                applyPotDecorations(beArcher, new net.minecraft.world.level.block.entity.PotDecorations(
                    java.util.Optional.empty(), java.util.Optional.empty(),
                    java.util.Optional.empty(), java.util.Optional.of(archerTpl)), null);
                chunk00.states.put(pArcher, potState);
                chunk00.bes.put(pArcher, beArcher);

                // 2. Dirty pot: stored diamond, loot table, CUSTOM_DATA, CUSTOM_NAME, and dirty sherd (count=3 + CUSTOM_DATA).
                var pDirty = new net.minecraft.core.BlockPos(3, 64, 1);
                var beDirty = new net.minecraft.world.level.block.entity.DecoratedPotBlockEntity(pDirty, potState);
                CompoundTag secret = new CompoundTag();
                secret.putString("secret", "top-secret");
                var dirtyPatch = net.minecraft.core.component.DataComponentPatch.builder()
                    .set(net.minecraft.core.component.DataComponents.CUSTOM_DATA,
                        net.minecraft.world.item.component.CustomData.of(secret))
                    .set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                        net.minecraft.network.chat.Component.literal("DirtySherd"))
                    .build();
                var dirtySherd = new net.minecraft.world.item.ItemStackTemplate(
                    BuiltInRegistries.ITEM.wrapAsHolder(net.minecraft.world.item.Items.BLADE_POTTERY_SHERD),
                    3, dirtyPatch);
                applyPotDecorations(beDirty, new net.minecraft.world.level.block.entity.PotDecorations(
                    java.util.Optional.of(dirtySherd), java.util.Optional.empty(),
                    java.util.Optional.empty(), java.util.Optional.empty()), secret);
                beDirty.setTheItem(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 12));
                beDirty.setLootTable(net.minecraft.resources.ResourceKey.create(
                    Registries.LOOT_TABLE, Identifier.withDefaultNamespace("chests/simple_dungeon")), 12345L);
                chunk00.states.put(pDirty, potState);
                chunk00.bes.put(pDirty, beDirty);

                // 3. Custom PROVIDES_POTTERY_PATTERN patched onto a STICK with CUSTOM_DATA -> stripped to BRICK + pattern, dedups with angler!
                var pCustom = new net.minecraft.core.BlockPos(4, 64, 1);
                var beCustom = new net.minecraft.world.level.block.entity.DecoratedPotBlockEntity(pCustom, potState);
                Holder<net.minecraft.world.level.block.entity.DecoratedPotPattern> anglerPat =
                    anglerTpl.get(net.minecraft.core.component.DataComponents.PROVIDES_POTTERY_PATTERN);
                check(anglerPat != null && anglerPat.isBound(), "crs: angler sherd has bound PROVIDES_POTTERY_PATTERN");
                var stickPatch = net.minecraft.core.component.DataComponentPatch.builder()
                    .set(net.minecraft.core.component.DataComponents.PROVIDES_POTTERY_PATTERN, anglerPat)
                    .set(net.minecraft.core.component.DataComponents.CUSTOM_DATA,
                        net.minecraft.world.item.component.CustomData.of(secret))
                    .build();
                var customStick = new net.minecraft.world.item.ItemStackTemplate(net.minecraft.world.item.Items.STICK, stickPatch);
                applyPotDecorations(beCustom, new net.minecraft.world.level.block.entity.PotDecorations(
                    java.util.Optional.empty(), java.util.Optional.empty(),
                    java.util.Optional.empty(), java.util.Optional.of(customStick)), null);
                chunk00.states.put(pCustom, potState);
                chunk00.bes.put(pCustom, beCustom);

                // 4. Plain pots: EMPTY, all-brick, and sherd with !provides_pottery_pattern removed -> all dedup!
                var pEmpty = new net.minecraft.core.BlockPos(5, 64, 1);
                var beEmpty = new net.minecraft.world.level.block.entity.DecoratedPotBlockEntity(pEmpty, potState);
                chunk00.states.put(pEmpty, potState);
                chunk00.bes.put(pEmpty, beEmpty);

                var pBrick = new net.minecraft.core.BlockPos(6, 64, 1);
                var beBrick = new net.minecraft.world.level.block.entity.DecoratedPotBlockEntity(pBrick, potState);
                var brickTpl = new net.minecraft.world.item.ItemStackTemplate(net.minecraft.world.item.Items.BRICK, dirtyPatch);
                applyPotDecorations(beBrick, new net.minecraft.world.level.block.entity.PotDecorations(
                    java.util.Optional.of(brickTpl), java.util.Optional.of(brickTpl),
                    java.util.Optional.of(brickTpl), java.util.Optional.of(brickTpl)), null);
                chunk00.states.put(pBrick, potState);
                chunk00.bes.put(pBrick, beBrick);

                var pRemovedPat = new net.minecraft.core.BlockPos(7, 64, 1);
                var beRemovedPat = new net.minecraft.world.level.block.entity.DecoratedPotBlockEntity(pRemovedPat, potState);
                var remPatch = net.minecraft.core.component.DataComponentPatch.builder()
                    .remove(net.minecraft.core.component.DataComponents.PROVIDES_POTTERY_PATTERN)
                    .build();
                applyPotDecorations(beRemovedPat, new net.minecraft.world.level.block.entity.PotDecorations(
                    java.util.Optional.of(new net.minecraft.world.item.ItemStackTemplate(
                        net.minecraft.world.item.Items.ANGLER_POTTERY_SHERD, remPatch)),
                    java.util.Optional.empty(), java.util.Optional.empty(), java.util.Optional.empty()), null);
                chunk00.states.put(pRemovedPat, potState);
                chunk00.bes.put(pRemovedPat, beRemovedPat);

                // Query custom stick FIRST so we also verify its sanitized carrier is BRICK without CUSTOM_DATA.
                Decoded dCustom = callPresent(clientAd, 4, 64, 1, "crs: custom pot");
                net.minecraft.world.item.ItemStack sCustom = Mc264BlockOps.resolveClientRenderStack(level1, dCustom.renderKey());
                var decCustom = sCustom.get(net.minecraft.core.component.DataComponents.POT_DECORATIONS);
                check(decCustom != null && decCustom.front().isPresent(), "crs: custom pot has front");
                check(decCustom.front().get().item().value() == net.minecraft.world.item.Items.BRICK,
                    "crs: custom pattern carrier normalized to BRICK");
                checkEq(1, decCustom.front().get().components().size(), "crs: custom carrier keeps only pattern");
                check(decCustom.front().get().get(net.minecraft.core.component.DataComponents.CUSTOM_DATA) == null,
                    "crs: custom carrier strips CUSTOM_DATA");

                Decoded dAngler = callPresent(clientAd, 1, 64, 1, "crs: angler pot");
                Decoded dArcher = callPresent(clientAd, 2, 64, 1, "crs: archer pot");
                Decoded dDirty = callPresent(clientAd, 3, 64, 1, "crs: dirty pot");
                Decoded dEmpty = callPresent(clientAd, 5, 64, 1, "crs: empty pot");
                Decoded dBrick = callPresent(clientAd, 6, 64, 1, "crs: brick pot");
                Decoded dRem = callPresent(clientAd, 7, 64, 1, "crs: removed-pattern pot");

                checkEq(potStateId, dAngler.stateId(), "crs: angler stateId");
                checkEq(potStateId, dArcher.stateId(), "crs: archer stateId");
                checkEq(potHash, dAngler.itemHash(), "crs: angler itemHash");
                checkEq(potHash, dArcher.itemHash(), "crs: archer itemHash");
                check(dAngler.kind() == 1 && dAngler.hasAppearance() && dArcher.hasAppearance(), "crs: pot kind/flag");
                check(dAngler.renderKey() != dArcher.renderKey(), "crs: distinct sherds -> distinct renderKey");
                checkEq(dCustom.renderKey(), dAngler.renderKey(), "crs: matching pattern assetId dedups");
                check(!dEmpty.hasAppearance() && !dBrick.hasAppearance() && !dRem.hasAppearance(), "crs: plain pots no appearance");
                checkEq(dEmpty.renderKey(), dBrick.renderKey(), "crs: empty and all-brick dedup");
                checkEq(dEmpty.renderKey(), dRem.renderKey(), "crs: removed-pattern dedups with empty");
                check(dEmpty.renderKey() != dAngler.renderKey(), "crs: plain distinct from sherd pot");

                net.minecraft.world.item.ItemStack sDirty = Mc264BlockOps.resolveClientRenderStack(level1, dDirty.renderKey());
                checkEq(1, sDirty.getComponentsPatch().size(), "crs: dirty pot patch has ONLY POT_DECORATIONS");
                check(sDirty.get(net.minecraft.core.component.DataComponents.CONTAINER_LOOT) == null, "crs: no CONTAINER_LOOT");
                check(sDirty.get(net.minecraft.core.component.DataComponents.BLOCK_ENTITY_DATA) == null, "crs: no BLOCK_ENTITY_DATA");
                check(sDirty.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA) == null, "crs: no CUSTOM_DATA");
                check(sDirty.get(net.minecraft.core.component.DataComponents.CUSTOM_NAME) == null, "crs: no CUSTOM_NAME");
                var dirtyCont = sDirty.get(net.minecraft.core.component.DataComponents.CONTAINER);
                check(dirtyCont == null || dirtyCont == net.minecraft.world.item.component.ItemContainerContents.EMPTY,
                    "crs: no stored diamond in CONTAINER");
                var decDirty = sDirty.get(net.minecraft.core.component.DataComponents.POT_DECORATIONS);
                check(decDirty != null && decDirty.back().isPresent(), "crs: dirty pot keeps back sherd");
                check(decDirty.back().get().item().value() == net.minecraft.world.item.Items.BLADE_POTTERY_SHERD,
                    "crs: dirty pot keeps BLADE_POTTERY_SHERD");
                checkEq(1, decDirty.back().get().count(), "crs: dirty sherd count reset to 1");
                check(decDirty.back().get().components().isEmpty(), "crs: dirty sherd components stripped");
                check(Mc264BlockOps.resolveClientRenderStack(level1, dEmpty.renderKey()).getComponentsPatch().isEmpty(),
                    "crs: plain pot has empty component patch");

                // Defensive copy check.
                sDirty.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("Mutated"));
                check(Mc264BlockOps.resolveClientRenderStack(level1, dDirty.renderKey())
                    .get(net.minecraft.core.component.DataComponents.CUSTOM_NAME) == null,
                    "crs: resolve returns defensive copy");

                // 5. Player heads (Static, wall dedup, plain, Static.EMPTY, Dynamic rejected) + skeleton skull.
                BlockState headState = Blocks.PLAYER_HEAD.defaultBlockState();
                BlockState wallHeadState = Blocks.PLAYER_WALL_HEAD.defaultBlockState();
                long headHash = Xxh64.hash("minecraft:player_head");
                var profA = parseStaticProfile("Alice", new int[] { 1, 2, 3, 4 }, "dGV4QQ==", "c2lnQQ==");
                var profB = parseStaticProfile("Bob", new int[] { 5, 6, 7, 8 }, "dGV4Qg==", "c2lnQg==");
                var profDyn = net.minecraft.world.item.component.ResolvableProfile.createUnresolved("Notch");

                var pHeadA = new net.minecraft.core.BlockPos(1, 64, 2);
                var beHeadA = new net.minecraft.world.level.block.entity.SkullBlockEntity(pHeadA, headState);
                applySkullComponents(beHeadA, profA, true);
                chunk00.states.put(pHeadA, headState);
                chunk00.bes.put(pHeadA, beHeadA);

                var pHeadB = new net.minecraft.core.BlockPos(2, 64, 2);
                var beHeadB = new net.minecraft.world.level.block.entity.SkullBlockEntity(pHeadB, headState);
                applySkullComponents(beHeadB, profB, false);
                chunk00.states.put(pHeadB, headState);
                chunk00.bes.put(pHeadB, beHeadB);

                var pWallA = new net.minecraft.core.BlockPos(3, 64, 2);
                var beWallA = new net.minecraft.world.level.block.entity.SkullBlockEntity(pWallA, wallHeadState);
                applySkullComponents(beWallA, profA, false);
                chunk00.states.put(pWallA, wallHeadState);
                chunk00.bes.put(pWallA, beWallA);

                var pHeadNull = new net.minecraft.core.BlockPos(4, 64, 2);
                var beHeadNull = new net.minecraft.world.level.block.entity.SkullBlockEntity(pHeadNull, headState);
                chunk00.states.put(pHeadNull, headState);
                chunk00.bes.put(pHeadNull, beHeadNull);

                var pHeadEmpty = new net.minecraft.core.BlockPos(5, 64, 2);
                var beHeadEmpty = new net.minecraft.world.level.block.entity.SkullBlockEntity(pHeadEmpty, headState);
                applySkullComponents(beHeadEmpty, net.minecraft.world.item.component.ResolvableProfile.Static.EMPTY, true);
                chunk00.states.put(pHeadEmpty, headState);
                chunk00.bes.put(pHeadEmpty, beHeadEmpty);

                var pHeadDyn = new net.minecraft.core.BlockPos(6, 64, 2);
                var beHeadDyn = new net.minecraft.world.level.block.entity.SkullBlockEntity(pHeadDyn, headState);
                applySkullComponents(beHeadDyn, profDyn, false);
                chunk00.states.put(pHeadDyn, headState);
                chunk00.bes.put(pHeadDyn, beHeadDyn);

                BlockState skelState = Blocks.SKELETON_WALL_SKULL.defaultBlockState();
                var pSkel = new net.minecraft.core.BlockPos(-3, 64, -5);
                var beSkel = new net.minecraft.world.level.block.entity.SkullBlockEntity(pSkel, skelState);
                applySkullComponents(beSkel, profA, true);
                chunkNeg.states.put(pSkel, skelState);
                chunkNeg.bes.put(pSkel, beSkel);

                Decoded dHeadA = callPresent(clientAd, 1, 64, 2, "crs: head A");
                Decoded dHeadB = callPresent(clientAd, 2, 64, 2, "crs: head B");
                Decoded dWallA = callPresent(clientAd, 3, 64, 2, "crs: wall head A");
                Decoded dHeadNull = callPresent(clientAd, 4, 64, 2, "crs: head null");
                Decoded dHeadEmpty = callPresent(clientAd, 5, 64, 2, "crs: head empty");
                Decoded dSkel = callPresent(clientAd, -3, 64, -5, "crs: neg-chunk skeleton wall skull");
                checkAbsent(clientAd, 6, 64, 2, "crs: dynamic profile rejected (no network lookup)");

                checkEq(dHeadA.stateId(), dHeadB.stateId(), "crs: equal head stateId");
                checkEq(headHash, dHeadA.itemHash(), "crs: head A itemHash");
                checkEq(headHash, dWallA.itemHash(), "crs: wall head itemHash is player_head");
                check(dHeadA.kind() == 2 && dHeadA.hasAppearance() && dHeadB.hasAppearance(), "crs: head kind/flag");
                check(dHeadA.renderKey() != dHeadB.renderKey(), "crs: distinct static skins -> distinct renderKey");
                checkEq(dHeadA.renderKey(), dWallA.renderKey(), "crs: floor and wall head dedup");
                check(!dHeadNull.hasAppearance() && dHeadNull.renderKey() == dHeadEmpty.renderKey(),
                    "crs: null and Static.EMPTY dedup as plain head");
                check(dHeadNull.renderKey() != dHeadA.renderKey(), "crs: plain head distinct from skinned");

                net.minecraft.world.item.ItemStack sHeadA = Mc264BlockOps.resolveClientRenderStack(level1, dHeadA.renderKey());
                checkEq(1, sHeadA.getComponentsPatch().size(), "crs: head A patch has ONLY PROFILE");
                check(profA.equals(sHeadA.get(net.minecraft.core.component.DataComponents.PROFILE)), "crs: head A keeps PROFILE");
                check(sHeadA.get(net.minecraft.core.component.DataComponents.NOTE_BLOCK_SOUND) == null, "crs: no NOTE_BLOCK_SOUND");
                check(sHeadA.get(net.minecraft.core.component.DataComponents.CUSTOM_NAME) == null, "crs: no CUSTOM_NAME on head");
                check(sHeadA.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA) == null, "crs: no CUSTOM_DATA on head");
                check(sHeadA.get(net.minecraft.core.component.DataComponents.BLOCK_ENTITY_DATA) == null, "crs: no BLOCK_ENTITY_DATA on head");

                checkEq(Xxh64.hash("minecraft:skeleton_skull"), dSkel.itemHash(), "crs: skeleton wall skull itemHash");
                check(dSkel.kind() == 2 && !dSkel.hasAppearance(), "crs: skeleton skull has no profile appearance");
                net.minecraft.world.item.ItemStack sSkel = Mc264BlockOps.resolveClientRenderStack(level1, dSkel.renderKey());
                check(sSkel.getComponentsPatch().isEmpty(), "crs: non-player skull strips PROFILE and extras");

                // 6. Strict isolation from ComponentInternBridge, resolveItemStackForIcon, and drop/write paths.
                checkEq(0, clientRt.componentBridge().size(), "crs: never interned into ComponentInternBridge");
                check(clientAd.resolveItemByHash(dHeadA.renderKey()) == null, "crs: not in itemByHash");
                check(clientAd.resolveItemStackForIcon(dHeadA.renderKey()).isEmpty(), "crs: not resolved by resolveItemStackForIcon");
                check(clientAd.resolveStackTemplateForDrop(dHeadA.renderKey(), 0, "CRS_TEST").isEmpty(),
                    "crs: rejected by resolveStackTemplateForDrop");
                check(dedAd.resolveItemStackForUiIcon(dHeadA.renderKey()).isEmpty(), "crs: dedicated server rejects UI icon");

                // 7. Unsupported, missing BE, removed BE, mismatched BE, unloaded/empty chunk, OOB, side/thread gates.
                chunk00.states.put(new net.minecraft.core.BlockPos(1, 64, 3), Blocks.STONE.defaultBlockState());
                chunk00.states.put(new net.minecraft.core.BlockPos(2, 64, 3), Blocks.CHEST.defaultBlockState());
                chunk00.states.put(new net.minecraft.core.BlockPos(3, 64, 3), potState); // missing BE
                var pRemBe = new net.minecraft.core.BlockPos(4, 64, 3);
                var beRem = new net.minecraft.world.level.block.entity.DecoratedPotBlockEntity(pRemBe, potState);
                beRem.setRemoved();
                chunk00.states.put(pRemBe, potState);
                chunk00.bes.put(pRemBe, beRem);
                var pMismatch = new net.minecraft.core.BlockPos(5, 64, 3);
                chunk00.states.put(pMismatch, potState);
                chunk00.bes.put(pMismatch, new net.minecraft.world.level.block.entity.SkullBlockEntity(pMismatch, headState));

                checkAbsent(clientAd, 0, 64, 0, "crs: air");
                checkAbsent(clientAd, 1, 64, 3, "crs: stone");
                checkAbsent(clientAd, 2, 64, 3, "crs: chest");
                checkAbsent(clientAd, 3, 64, 3, "crs: missing BE");
                checkAbsent(clientAd, 4, 64, 3, "crs: removed BE");
                checkAbsent(clientAd, 5, 64, 3, "crs: mismatched BE");
                checkAbsent(clientAd, 1, 64, 20, "crs: unloaded chunk (0,1)");
                checkAbsent(clientAd, 1, 64, 35, "crs: empty chunk (0,2)");
                checkAbsent(clientAd, 1, -65, 1, "crs: below minY");
                checkAbsent(clientAd, 1, 320, 1, "crs: above maxY");
                checkAbsent(clientAd, 30_000_000, 64, 1, "crs: oob +x");
                checkAbsent(clientAd, 1, 64, -30_000_001, "crs: oob -z");
                checkAbsent(dedAd, 1, 64, 1, "crs: dedicated server");

                onClientThread[0] = false;
                checkAbsent(clientAd, 1, 64, 1, "crs: off-thread");
                onClientThread[0] = true;

                level1.clientSide = false;
                checkAbsent(clientAd, 1, 64, 1, "crs: non-client level");
                check(Mc264BlockOps.resolveClientRenderStack(level1, dHeadA.renderKey()).isEmpty(),
                    "crs: resolve rejects non-client level");
                level1.clientSide = true;

                activeLevel[0] = null;
                checkAbsent(clientAd, 1, 64, 1, "crs: null clientLevel");

                // 8. World swap invalidates prior handles; explicit clear bumps generation.
                activeLevel[0] = level2;
                check(Mc264BlockOps.resolveClientRenderStack(level2, dHeadA.renderKey()).isEmpty(),
                    "crs: level1 handle invalid in level2");
                Decoded dHeadA2 = callPresent(clientAd, 1, 64, 2, "crs: head A in level2");
                check(dHeadA2.renderKey() != dHeadA.renderKey(), "crs: level2 gets new generation handle");
                check(!Mc264BlockOps.resolveClientRenderStack(level2, dHeadA2.renderKey()).isEmpty(),
                    "crs: level2 handle resolves");
                Mc264BlockOps.clearClientRenderStacks();
                check(Mc264BlockOps.resolveClientRenderStack(level2, dHeadA2.renderKey()).isEmpty(),
                    "crs: clearClientRenderStacks invalidates handle");
                Decoded dHeadA3 = callPresent(clientAd, 1, 64, 2, "crs: head A after clear");
                check(dHeadA3.renderKey() != dHeadA2.renderKey(), "crs: post-clear handle has new generation");
            } finally {
                Mc264BlockOps.setClientLookup(null);
                Mc264BlockOps.clearClientRenderStacks();
                clientRt.shutdown();
                dedRt.shutdown();
                try {
                    java.nio.file.Files.deleteIfExists(tmpClient);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
                try {
                    java.nio.file.Files.deleteIfExists(tmpDed);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
            }
        }
    }

    private static void testClientPickInfoPure() {
        final int op = com.marrow.hostcore.HostCallCodec.HC_CLIENT_PICK_INFO;
        final int reqLen = com.marrow.hostcore.HostCallCodec.CLIENT_PICK_INFO_REQ_WIRE_BYTES;
        final int respLen = com.marrow.hostcore.HostCallCodec.CLIENT_PICK_INFO_RESP_WIRE_BYTES;
        checkEq(185, op, "cpi: HC_CLIENT_PICK_INFO == 185");
        checkEq(0, reqLen, "cpi: reqLen == 0");
        checkEq(79, respLen, "cpi: respLen == 79");
        check(com.marrow.hostcore.HostCallCodec.isHostCallOp(op), "cpi: in HostCallCodec range");

        byte[] out = new byte[respLen];
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcClientPickInfo(null, 0, null, respLen), "cpi: null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcClientPickInfo(null, 1, out, respLen), "cpi: inLen 1");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264BlockOps.hcClientPickInfo(null, -1, out, respLen), "cpi: inLen -1");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264BlockOps.hcClientPickInfo(null, 0, out, respLen - 1), "cpi: short outCap");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264BlockOps.hcClientPickInfo(null, 0, new byte[respLen - 1], respLen), "cpi: short backing out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_UNBOUND,
            Mc264BlockOps.hcClientPickInfo(null, 0, out, respLen), "cpi: null ad direct");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_UNBOUND,
            Mc264BlockOps.handleHostCall(null, op, null, 0, out, respLen), "cpi: null ad dispatch");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264BlockOps.encodeClientPickInfo(null, null, null, 0.5f, out, respLen - 1), "cpi: encode short cap");
        out[0] = 1;
        checkEq(1, Mc264BlockOps.encodeClientPickInfo(null, null, null, 0.5f, out, respLen), "cpi: null args len");
        checkEq(0, out[0], "cpi: null args absent");

        // Default ClientLookup methods fail closed (null hitResult, NaN partialTick).
        Mc264BlockOps.ClientLookup stubLookup = new Mc264BlockOps.ClientLookup() {
            @Override public net.minecraft.world.level.Level levelForDim(int dim) { return null; }
            @Override public net.minecraft.world.entity.player.Player localPlayer() { return null; }
            @Override public boolean isClientThread() { return false; }
        };
        check(stubLookup.clientHitResult() == null, "cpi: default clientHitResult is null");
        check(Float.isNaN(stubLookup.clientPartialTick()), "cpi: default clientPartialTick is NaN");

        // Bytecode audit on Mc264BlockOps: dispatches hcClientPickInfo, calls getEyePosition + getViewVector,
        // zero reflection, zero chunk lookups.
        try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream("Mc264BlockOps.class")) {
            check(is != null, "cpi: readable Mc264BlockOps.class");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean dispatches = false;
            boolean callsEye = false;
            boolean callsView = false;
            boolean callsChunk = false;
            boolean callsReflect = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                String mn = mm.methodName().stringValue();
                boolean inCpi = mn.equals("hcClientPickInfo") || mn.equals("encodeClientPickInfo");
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        if (mn.equals("handleHostCall") && name.equals("hcClientPickInfo")) {
                            dispatches = true;
                        } else if (inCpi) {
                            if (name.equals("getEyePosition")) callsEye = true;
                            if (name.equals("getViewVector")) callsView = true;
                            if (name.equals("getChunk") || name.equals("getChunkNow") || name.equals("getChunkAt")) {
                                callsChunk = true;
                            }
                            if (owner.startsWith("java/lang/reflect/") || owner.equals("java/lang/Class")) {
                                callsReflect = true;
                            }
                        }
                    }
                }
            }
            check(dispatches, "cpi: handleHostCall dispatches hcClientPickInfo");
            check(callsEye, "cpi: encodeClientPickInfo calls getEyePosition");
            check(callsView, "cpi: encodeClientPickInfo calls getViewVector");
            check(!callsChunk, "cpi: zero chunk lookups");
            check(!callsReflect, "cpi: zero reflection");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] failed reading Mc264BlockOps.class", ioe);
        }

        // Bytecode audit on Mc264BlockOpsClient$1: reads Minecraft.hitResult via filterHitResultForLevel,
        // and calls getDeltaTracker().getGameTimeDeltaPartialTick(true) (ICONST_1).
        try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream("Mc264BlockOpsClient$1.class")) {
            check(is != null, "cpi: readable Mc264BlockOpsClient$1.class");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean readsHitResult = false;
            boolean callsFilter = false;
            boolean callsDeltaTracker = false;
            boolean callsPartialTickTrue = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                String mn = mm.methodName().stringValue();
                java.lang.classfile.Opcode prevOp = null;
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (mn.equals("clientHitResult")) {
                        if (ce instanceof java.lang.classfile.instruction.FieldInstruction fi
                            && fi.name().stringValue().equals("hitResult")) {
                            readsHitResult = true;
                        }
                        if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                            && inv.name().stringValue().equals("filterHitResultForLevel")) {
                            callsFilter = true;
                        }
                    } else if (mn.equals("clientPartialTick")) {
                        if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                            String name = inv.name().stringValue();
                            if (name.equals("getDeltaTracker")) callsDeltaTracker = true;
                            if (name.equals("getGameTimeDeltaPartialTick")
                                && prevOp == java.lang.classfile.Opcode.ICONST_1) {
                                callsPartialTickTrue = true;
                            }
                        }
                    }
                    if (ce instanceof java.lang.classfile.Instruction ins) {
                        prevOp = ins.opcode();
                    }
                }
            }
            check(readsHitResult, "cpi: clientHitResult reads Minecraft.hitResult");
            check(callsFilter, "cpi: clientHitResult calls filterHitResultForLevel");
            check(callsDeltaTracker, "cpi: clientPartialTick calls getDeltaTracker");
            check(callsPartialTickTrue, "cpi: clientPartialTick calls getGameTimeDeltaPartialTick(true)");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] failed reading Mc264BlockOpsClient$1.class", ioe);
        }

        // Bytecode audit on Mc264Adapter: world-change and disconnect invalidate Mc264BlockOpsClient pick state.
        try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream("Mc264Adapter.class")) {
            check(is != null, "cpi: readable Mc264Adapter.class");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean lvlChanged = false;
            boolean disconnected = false;
            boolean resetOnUninstall = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                String mn = mm.methodName().stringValue();
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                        && inv.owner().asInternalName().equals("com/marrow/mc264/Mc264BlockOpsClient")) {
                        String name = inv.name().stringValue();
                        if (mn.equals("onClientLevelChanged") && name.equals("onClientLevelChanged")) lvlChanged = true;
                        if (mn.equals("onClientDisconnect") && name.equals("onClientLevelChanged")) disconnected = true;
                        if (name.equals("resetPickState")) resetOnUninstall = true;
                    }
                }
            }
            check(lvlChanged, "cpi: Mc264Adapter.onClientLevelChanged invalidates pick state");
            check(disconnected, "cpi: Mc264Adapter.onClientDisconnect invalidates pick state");
            check(resetOnUninstall, "cpi: Mc264Adapter resets pick state on uninstall");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] failed reading Mc264Adapter.class", ioe);
        }
    }

    /** Isolated so compile-only MARROW_MC264_CP never loads ClientLevel, LocalPlayer, or Bootstrap. */
    private static final class ClientPickInfoBootstrapChecks {
        private ClientPickInfoBootstrapChecks() {}

        private record DecodedPick(
            int hitKind, boolean hasHitPos, float partialTick, int ptBits,
            double hx, double hy, double hz, long hxBits,
            double ex, double ey, double ez,
            double vx, double vy, double vz
        ) {}

        private static final class StubClientLevel extends net.minecraft.client.multiplayer.ClientLevel {
            boolean clientSide;

            StubClientLevel() {
                super(null, null, null, null, 0, 0, null, 0);
            }

            @Override public boolean isClientSide() { return clientSide; }

            @Override
            public net.minecraft.client.multiplayer.ClientChunkCache getChunkSource() {
                throw new AssertionError("CPI unexpected getChunkSource()");
            }
        }

        private static void checkAbsent(Mc264Adapter ad, String msg) {
            byte[] out = new byte[com.marrow.hostcore.HostCallCodec.CLIENT_PICK_INFO_RESP_WIRE_BYTES];
            out[0] = 1;
            int rc = Mc264BlockOps.handleHostCall(
                ad, com.marrow.hostcore.HostCallCodec.HC_CLIENT_PICK_INFO, new byte[0], 0, out, out.length);
            checkEq(1, rc, msg + " (rc)");
            checkEq(0, out[0] & 0xFF, msg + " (absent tag)");
        }

        private static DecodedPick callPresent(Mc264Adapter ad, byte[] in, String msg) {
            byte[] out = new byte[com.marrow.hostcore.HostCallCodec.CLIENT_PICK_INFO_RESP_WIRE_BYTES];
            int rc = Mc264BlockOps.handleHostCall(
                ad, com.marrow.hostcore.HostCallCodec.HC_CLIENT_PICK_INFO, in, 0, out, out.length);
            checkEq(79, rc, msg + " (rc)");
            checkEq(1, out[0] & 0xFF, msg + " (present tag)");
            int flags = out[1] & 0xFF;
            checkEq(0, flags & ~0x01, msg + " (reserved flag bits zero)");
            int ptBits = com.marrow.hostcore.HostCallCodec.getLe32(out, 3);
            long hxBits = com.marrow.hostcore.HostCallCodec.getLe64(out, 7);
            return new DecodedPick(
                out[2] & 0xFF,
                (flags & com.marrow.hostcore.HostCallCodec.CLIENT_PICK_FLAG_HAS_HIT_POS) != 0,
                Float.intBitsToFloat(ptBits),
                ptBits,
                Double.longBitsToDouble(hxBits),
                Double.longBitsToDouble(com.marrow.hostcore.HostCallCodec.getLe64(out, 15)),
                Double.longBitsToDouble(com.marrow.hostcore.HostCallCodec.getLe64(out, 23)),
                hxBits,
                Double.longBitsToDouble(com.marrow.hostcore.HostCallCodec.getLe64(out, 31)),
                Double.longBitsToDouble(com.marrow.hostcore.HostCallCodec.getLe64(out, 39)),
                Double.longBitsToDouble(com.marrow.hostcore.HostCallCodec.getLe64(out, 47)),
                Double.longBitsToDouble(com.marrow.hostcore.HostCallCodec.getLe64(out, 55)),
                Double.longBitsToDouble(com.marrow.hostcore.HostCallCodec.getLe64(out, 63)),
                Double.longBitsToDouble(com.marrow.hostcore.HostCallCodec.getLe64(out, 71))
            );
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] ClientPickInfoBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            Object unsafe = ContainerInUseBootstrapChecks.getUnsafe();
            java.nio.file.Path tmpClient = java.nio.file.Files.createTempDirectory("marrow-wops-cpi-c-");
            java.nio.file.Path tmpDed = java.nio.file.Files.createTempDirectory("marrow-wops-cpi-d-");
            HostCoreRuntime clientRt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpClient, HostAbi.MC_26_4_1, true, false, false);
            HostCoreRuntime dedRt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpDed, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter clientAd = new Mc264Adapter(clientRt);
                Mc264Adapter dedAd = new Mc264Adapter(dedRt);
                Mc264BlockOpsClient.resetPickState();

                StubClientLevel lvlA = ContainerInUseBootstrapChecks.alloc(unsafe, StubClientLevel.class);
                lvlA.clientSide = true;
                StubClientLevel lvlB = ContainerInUseBootstrapChecks.alloc(unsafe, StubClientLevel.class);
                lvlB.clientSide = true;

                net.minecraft.client.player.LocalPlayer cam =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.client.player.LocalPlayer.class);
                BlockDestroyInfoBootstrapChecks.initPlayer(cam, 42, lvlA);
                cam.xo = 10.0;
                cam.yo = 60.0;
                cam.zo = 20.0;
                ContainerInUseBootstrapChecks.setField(cam, net.minecraft.world.entity.Entity.class,
                    "position", new net.minecraft.world.phys.Vec3(14.0, 62.0, 28.0));
                ContainerInUseBootstrapChecks.setField(cam, net.minecraft.world.entity.Entity.class,
                    "eyeHeight", 1.62f);
                cam.xRotO = 0.0f;
                cam.yRotO = 0.0f;
                ContainerInUseBootstrapChecks.setField(cam, net.minecraft.world.entity.Entity.class, "xRot", 30.0f);
                ContainerInUseBootstrapChecks.setField(cam, net.minecraft.world.entity.Entity.class, "yRot", 90.0f);

                net.minecraft.client.player.LocalPlayer targetA =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.client.player.LocalPlayer.class);
                BlockDestroyInfoBootstrapChecks.initPlayer(targetA, 77, lvlA);
                net.minecraft.client.player.LocalPlayer targetB =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.client.player.LocalPlayer.class);
                BlockDestroyInfoBootstrapChecks.initPlayer(targetB, 78, lvlB);

                // Missing lookup -> unavailable.
                Mc264BlockOps.setClientLookup(null);
                checkAbsent(clientAd, "cpi: no lookup");

                final boolean[] onClient = { false };
                final StubClientLevel[] activeLvl = { lvlA };
                final net.minecraft.world.entity.Entity[] activeCam = { cam };
                final net.minecraft.world.phys.HitResult[] activeHit = { null };
                final float[] activePt = { 0.25f };
                Mc264BlockOps.setClientLookup(new Mc264BlockOps.ClientLookup() {
                    @Override public net.minecraft.world.level.Level levelForDim(int dim) { return activeLvl[0]; }
                    @Override public net.minecraft.world.entity.player.Player localPlayer() { return cam; }
                    @Override public boolean isClientThread() { return onClient[0]; }
                    @Override public net.minecraft.world.level.Level clientLevel() { return activeLvl[0]; }
                    @Override public net.minecraft.world.entity.Entity cameraEntity() { return activeCam[0]; }
                    @Override public net.minecraft.world.phys.HitResult clientHitResult() {
                        return Mc264BlockOpsClient.filterHitResultForLevel(activeLvl[0], activeHit[0]);
                    }
                    @Override public float clientPartialTick() { return activePt[0]; }
                });

                // Gate checks.
                checkAbsent(clientAd, "cpi: off-thread");
                onClient[0] = true;
                checkAbsent(dedAd, "cpi: dedicated server");
                activeLvl[0] = null;
                checkAbsent(clientAd, "cpi: null level");
                activeLvl[0] = lvlA;
                lvlA.clientSide = false;
                checkAbsent(clientAd, "cpi: non-client level");
                lvlA.clientSide = true;
                activeCam[0] = null;
                checkAbsent(clientAd, "cpi: null camera");
                activeCam[0] = cam;
                ContainerInUseBootstrapChecks.setField(cam, net.minecraft.world.entity.Entity.class,
                    "removalReason", net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
                checkAbsent(clientAd, "cpi: removed camera");
                ContainerInUseBootstrapChecks.setField(cam, net.minecraft.world.entity.Entity.class,
                    "removalReason", null);
                ContainerInUseBootstrapChecks.setField(cam, net.minecraft.world.entity.Entity.class,
                    "level", lvlB);
                checkAbsent(clientAd, "cpi: camera other level");
                ContainerInUseBootstrapChecks.setField(cam, net.minecraft.world.entity.Entity.class,
                    "level", lvlA);

                net.minecraft.server.dedicated.DedicatedServer srv =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", Thread.currentThread());
                ContainerInUseBootstrapChecks.setField(clientAd, Mc264Adapter.class, "server", srv);
                checkAbsent(clientAd, "cpi: server thread");
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", new Thread("marrow-cpi-other-server"));

                // Non-finite partialTick and eye_pos -> unavailable.
                activePt[0] = Float.NaN;
                checkAbsent(clientAd, "cpi: nan pt");
                activePt[0] = Float.POSITIVE_INFINITY;
                checkAbsent(clientAd, "cpi: inf pt");
                activePt[0] = Float.NEGATIVE_INFINITY;
                checkAbsent(clientAd, "cpi: -inf pt");
                activePt[0] = 0.25f;
                cam.xo = Double.NaN;
                checkAbsent(clientAd, "cpi: nan eye");
                cam.xo = 10.0;

                // 1. Missing (null hitResult) -> CLIENT_PICK_NONE, with exact interpolated eye & view.
                net.minecraft.world.phys.Vec3 expEye = cam.getEyePosition(0.25f);
                net.minecraft.world.phys.Vec3 expView = cam.getViewVector(0.25f);
                DecodedPick pNone = callPresent(clientAd, null, "cpi: NONE (null in)");
                checkEq(com.marrow.hostcore.HostCallCodec.CLIENT_PICK_NONE, pNone.hitKind(), "cpi: NONE kind");
                check(!pNone.hasHitPos() && pNone.hx() == 0.0 && pNone.hy() == 0.0 && pNone.hz() == 0.0, "cpi: NONE no hitPos");
                check(pNone.partialTick() == 0.25f, "cpi: pt 0.25");
                check(pNone.ex() == expEye.x && pNone.ey() == expEye.y && pNone.ez() == expEye.z, "cpi: exact eye");
                check(Math.abs(pNone.ex() - 11.0) < 1e-12 && Math.abs(pNone.ez() - 22.0) < 1e-12, "cpi: lerped eye xz");
                check(Math.abs(pNone.ey() - (60.5 + (double) 1.62f)) < 1e-12, "cpi: lerped eye y");
                check(pNone.vx() == expView.x && pNone.vy() == expView.y && pNone.vz() == expView.z, "cpi: exact view");

                // 2. MISS with finite location (including -0.0 folded to +0.0) and -0.0f partialTick.
                net.minecraft.world.phys.BlockHitResult missA = net.minecraft.world.phys.BlockHitResult.miss(
                    new net.minecraft.world.phys.Vec3(-0.0, 59.25, 25.5),
                    net.minecraft.core.Direction.UP,
                    new net.minecraft.core.BlockPos(0, 59, 25));
                activeHit[0] = missA;
                activePt[0] = -0.0f;
                DecodedPick pMiss = callPresent(clientAd, new byte[0], "cpi: MISS");
                checkEq(com.marrow.hostcore.HostCallCodec.CLIENT_PICK_MISS, pMiss.hitKind(), "cpi: MISS kind");
                check(pMiss.hasHitPos(), "cpi: MISS hasHitPos");
                checkEq(0, pMiss.ptBits(), "cpi: -0.0f pt folded");
                checkEq(0L, pMiss.hxBits(), "cpi: -0.0 hx folded");
                check(pMiss.hy() == 59.25 && pMiss.hz() == 25.5, "cpi: MISS yz");
                activePt[0] = 0.25f;

                // 3. MISS with null or non-finite location keeps MISS and clears hasHitPos.
                activeHit[0] = net.minecraft.world.phys.BlockHitResult.miss(
                    null, net.minecraft.core.Direction.UP, net.minecraft.core.BlockPos.ZERO);
                DecodedPick pMissNull = callPresent(clientAd, new byte[0], "cpi: MISS null loc");
                checkEq(com.marrow.hostcore.HostCallCodec.CLIENT_PICK_MISS, pMissNull.hitKind(), "cpi: MISS null kind");
                check(!pMissNull.hasHitPos(), "cpi: MISS null no hitPos");

                activeHit[0] = net.minecraft.world.phys.BlockHitResult.miss(
                    new net.minecraft.world.phys.Vec3(Double.NaN, 1.0, 2.0),
                    net.minecraft.core.Direction.UP, net.minecraft.core.BlockPos.ZERO);
                DecodedPick pMissNan = callPresent(clientAd, new byte[0], "cpi: MISS nan loc");
                checkEq(com.marrow.hostcore.HostCallCodec.CLIENT_PICK_MISS, pMissNan.hitKind(), "cpi: MISS nan kind");
                check(!pMissNan.hasHitPos() && pMissNan.hx() == 0.0, "cpi: MISS nan no hitPos");

                // 4. BLOCK and ENTITY hits.
                net.minecraft.world.phys.BlockHitResult blkA = new net.minecraft.world.phys.BlockHitResult(
                    new net.minecraft.world.phys.Vec3(12.0, 61.5, 22.25),
                    net.minecraft.core.Direction.WEST,
                    new net.minecraft.core.BlockPos(12, 61, 22), false);
                activeHit[0] = blkA;
                DecodedPick pBlk = callPresent(clientAd, new byte[0], "cpi: BLOCK");
                checkEq(com.marrow.hostcore.HostCallCodec.CLIENT_PICK_BLOCK, pBlk.hitKind(), "cpi: BLOCK kind");
                check(pBlk.hasHitPos() && pBlk.hx() == 12.0 && pBlk.hy() == 61.5 && pBlk.hz() == 22.25, "cpi: BLOCK pos");

                net.minecraft.world.phys.EntityHitResult entA = new net.minecraft.world.phys.EntityHitResult(
                    targetA, new net.minecraft.world.phys.Vec3(13.5, 61.0, 23.0));
                activeHit[0] = entA;
                DecodedPick pEnt = callPresent(clientAd, new byte[0], "cpi: ENTITY");
                checkEq(com.marrow.hostcore.HostCallCodec.CLIENT_PICK_ENTITY, pEnt.hitKind(), "cpi: ENTITY kind");
                check(pEnt.hasHitPos() && pEnt.hx() == 13.5 && pEnt.hy() == 61.0 && pEnt.hz() == 23.0, "cpi: ENTITY pos");

                // Cross-level EntityHitResult suppressed even on direct encodeClientPickInfo.
                net.minecraft.world.phys.EntityHitResult entB = new net.minecraft.world.phys.EntityHitResult(
                    targetB, new net.minecraft.world.phys.Vec3(1.0, 2.0, 3.0));
                byte[] directOut = new byte[79];
                checkEq(79, Mc264BlockOps.encodeClientPickInfo(lvlA, cam, entB, 0.25f, directOut, 79), "cpi: cross-level direct rc");
                checkEq(com.marrow.hostcore.HostCallCodec.CLIENT_PICK_NONE, directOut[2] & 0xFF, "cpi: cross-level direct NONE");
                checkEq(0, directOut[1] & 0xFF, "cpi: cross-level direct no hitPos");

                // 5. World-change & disconnect invalidation (vanilla does not clear mc.hitResult).
                activeHit[0] = missA;
                check(Mc264BlockOpsClient.filterHitResultForLevel(lvlA, missA) == missA, "cpi: lvlA accepts missA");
                Mc264BlockOpsClient.invalidatePickHitResult(lvlB, missA);
                activeLvl[0] = lvlB;
                ContainerInUseBootstrapChecks.setField(cam, net.minecraft.world.entity.Entity.class, "level", lvlB);
                DecodedPick pStale = callPresent(clientAd, new byte[0], "cpi: stale after swap");
                checkEq(com.marrow.hostcore.HostCallCodec.CLIENT_PICK_NONE, pStale.hitKind(), "cpi: stale missA suppressed");
                check(!pStale.hasHitPos(), "cpi: stale missA no hitPos");

                net.minecraft.world.phys.BlockHitResult missB = net.minecraft.world.phys.BlockHitResult.miss(
                    new net.minecraft.world.phys.Vec3(100.0, 70.0, 200.0),
                    net.minecraft.core.Direction.DOWN,
                    new net.minecraft.core.BlockPos(100, 70, 200));
                activeHit[0] = missB;
                DecodedPick pFresh = callPresent(clientAd, new byte[0], "cpi: fresh after swap");
                checkEq(com.marrow.hostcore.HostCallCodec.CLIENT_PICK_MISS, pFresh.hitKind(), "cpi: fresh missB accepted");
                check(pFresh.hasHitPos() && pFresh.hx() == 100.0, "cpi: fresh missB pos");

                // Disconnect + null-mc follow-up + rejoin lvlA while missB is still carried over.
                Mc264BlockOpsClient.invalidatePickHitResult(null, missB);
                Mc264BlockOpsClient.invalidatePickHitResult(null, null);
                check(Mc264BlockOpsClient.filterHitResultForLevel(lvlA, missB) == null, "cpi: stale missB after disconnect");
                check(Mc264BlockOpsClient.filterHitResultForLevel(lvlA, blkA) == blkA, "cpi: fresh blkA after rejoin");

                // Direct level swap without explicit hook call still suppresses carried-over blkA.
                check(Mc264BlockOpsClient.filterHitResultForLevel(lvlB, blkA) == null, "cpi: direct swap suppresses blkA");
                check(Mc264BlockOpsClient.filterHitResultForLevel(lvlB, entA) == null, "cpi: filter suppresses cross-level entA");
                check(Mc264BlockOpsClient.filterHitResultForLevel(lvlB, entB) == entB, "cpi: filter accepts same-level entB");

                // Shutdown runtime -> unavailable.
                clientRt.shutdown();
                checkAbsent(clientAd, "cpi: shutdown rt");
            } finally {
                Mc264BlockOps.setClientLookup(null);
                Mc264BlockOpsClient.resetPickState();
                if (!clientRt.isShutdown()) clientRt.shutdown();
                if (!dedRt.isShutdown()) dedRt.shutdown();
                try {
                    java.nio.file.Files.deleteIfExists(tmpClient);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
                try {
                    java.nio.file.Files.deleteIfExists(tmpDed);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
            }
        }
    }

    private static byte[] cooldownReq(int mcId, int pad, long itemHash) {
        byte[] req = new byte[16];
        PlayerOpsCodec.putLe32(req, 0, mcId);
        PlayerOpsCodec.putLe32(req, 4, pad);
        PlayerOpsCodec.putLe64(req, 8, itemHash);
        return req;
    }

    private static void testPlayerItemCooldownPure() {
        final int op = PlayerOpsCodec.SYNC_OP_PLAYER_ITEM_COOLDOWN;
        final long shieldHash = Xxh64.hash("minecraft:shield");
        byte[] req = cooldownReq(0, 0, shieldHash);
        byte[] out = new byte[4];

        // Buffer-bound validation.
        checkEq(-1, Mc264WorldOps.syncPlayerItemCooldown(null, null, null, 16, out, 4), "cd: null in");
        checkEq(-1, Mc264WorldOps.syncPlayerItemCooldown(null, null, req, 16, null, 4), "cd: null out");
        checkEq(-1, Mc264WorldOps.syncPlayerItemCooldown(null, null, req, 15, out, 4), "cd: short inLen");
        checkEq(-1, Mc264WorldOps.syncPlayerItemCooldown(null, null, new byte[17], 17, out, 4), "cd: long inLen");
        checkEq(-1, Mc264WorldOps.syncPlayerItemCooldown(null, null, new byte[15], 16, out, 4), "cd: short backing in");
        checkEq(-1, Mc264WorldOps.syncPlayerItemCooldown(null, null, req, 16, out, 3), "cd: short outCap");
        checkEq(-1, Mc264WorldOps.syncPlayerItemCooldown(null, null, req, 16, new byte[3], 4), "cd: short backing out");

        // Null server + null adapter fails closed across both dispatchers.
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, req, 16, out, 4), "cd: null srv+adapter");
        Mc264PlayerOps ops = new Mc264PlayerOps(null);
        checkEq(-1, ops.handleSyncCall(null, null, op, req, 16, out, 4), "cd: playerOps null srv+adapter");

        // ClientLookup helpers fail closed without a lookup or off the client thread.
        Mc264BlockOps.setClientLookup(null);
        try {
            check(!Mc264BlockOps.isClientThread(), "cd: no lookup not client thread");
            check(Mc264BlockOps.resolveClientLocalPlayer(0) == null, "cd: no lookup null player");
            final boolean[] onClient = { false };
            Mc264BlockOps.setClientLookup(new Mc264BlockOps.ClientLookup() {
                @Override public net.minecraft.world.level.Level levelForDim(int dim) { return null; }
                @Override public net.minecraft.world.entity.player.Player localPlayer() { return null; }
                @Override public boolean isClientThread() { return onClient[0]; }
            });
            check(!Mc264BlockOps.isClientThread(), "cd: off client thread");
            check(Mc264BlockOps.resolveClientLocalPlayer(0) == null, "cd: off client thread null player");
            onClient[0] = true;
            check(Mc264BlockOps.isClientThread(), "cd: on client thread");
            check(Mc264BlockOps.resolveClientLocalPlayer(0) == null, "cd: null localPlayer");
        } finally {
            Mc264BlockOps.setClientLookup(null);
        }

        // Bytecode contract: Mc264PlayerOps.handleSyncCall routes SYNC_OP_PLAYER_ITEM_COOLDOWN before
        // MinecraftServer.isSameThread, and no shared handler references net/minecraft/client/.
        try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream("Mc264PlayerOps.class")) {
            check(is != null, "cd: readable Mc264PlayerOps.class");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            int cdIdx = -1;
            int wbIdx = -1;
            int sameThreadIdx = -1;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (!mm.methodName().stringValue().equals("handleSyncCall") || mm.code().isEmpty()) {
                    continue;
                }
                int idx = 0;
                for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        if (cdIdx < 0 && owner.equals("com/marrow/mc264/Mc264WorldOps")
                            && name.equals("syncPlayerItemCooldown")) {
                            cdIdx = idx;
                        }
                        if (wbIdx < 0 && owner.equals("com/marrow/mc264/Mc264WorldOps")
                            && name.equals("syncWorldBorder")) {
                            wbIdx = idx;
                        }
                        if (sameThreadIdx < 0 && name.equals("isSameThread")) {
                            sameThreadIdx = idx;
                        }
                    }
                    idx++;
                }
            }
            check(cdIdx >= 0, "cd: handleSyncCall invokes Mc264WorldOps.syncPlayerItemCooldown");
            check(sameThreadIdx > cdIdx, "cd: syncPlayerItemCooldown runs before isSameThread guard");
            check(wbIdx >= 0, "i1816: handleSyncCall invokes Mc264WorldOps.syncWorldBorder");
            check(sameThreadIdx > wbIdx, "i1816: syncWorldBorder runs before isSameThread guard");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] failed reading Mc264PlayerOps.class", ioe);
        }
        for (String cls : new String[] { "Mc264PlayerOps.class", "Mc264WorldOps.class", "Mc264BlockOps.class" }) {
            try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream(cls)) {
                check(is != null, "cd: readable " + cls);
                java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
                boolean refsClient = false;
                for (java.lang.classfile.constantpool.PoolEntry pe : cm.constantPool()) {
                    if (pe instanceof java.lang.classfile.constantpool.ClassEntry ce
                        && ce.asInternalName().startsWith("net/minecraft/client/")) {
                        refsClient = true;
                        break;
                    }
                }
                check(!refsClient, "cd: " + cls + " has zero net/minecraft/client/ class refs");
            } catch (java.io.IOException ioe) {
                throw new AssertionError("[Mc264WorldOpsTest] failed reading " + cls, ioe);
            }
        }
    }

    /** Isolated so compile-only MARROW_MC264_CP never loads LocalPlayer, Items, or Bootstrap. */
    private static final class PlayerItemCooldownBootstrapChecks {
        private PlayerItemCooldownBootstrapChecks() {}

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] PlayerItemCooldownBootstrapChecks failed", e);
            }
        }

        private static float readPct(
            Mc264PlayerOps ops,
            net.minecraft.server.MinecraftServer srv,
            Mc264Adapter adapter,
            int mcId,
            int pad,
            long itemHash,
            String label
        ) {
            byte[] out = new byte[] { 1, 2, 3, 4 };
            int rc = ops.handleSyncCall(
                srv, adapter, PlayerOpsCodec.SYNC_OP_PLAYER_ITEM_COOLDOWN,
                cooldownReq(mcId, pad, itemHash), 16, out, 4);
            checkEq(4, rc, label + " rc");
            return Float.intBitsToFloat(PlayerOpsCodec.le32(out, 0));
        }

        private static void runChecked() throws Exception {
            Object unsafe = ContainerInUseBootstrapChecks.getUnsafe();
            java.nio.file.Path tmpClient = java.nio.file.Files.createTempDirectory("marrow-wops-cd-c-");
            java.nio.file.Path tmpDed = java.nio.file.Files.createTempDirectory("marrow-wops-cd-d-");
            HostCoreRuntime clientRt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpClient, HostAbi.MC_26_4_1, true, false, false);
            HostCoreRuntime dedRt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpDed, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter clientAd = new Mc264Adapter(clientRt);
                Mc264Adapter dedAd = new Mc264Adapter(dedRt);
                Mc264PlayerOps clientOps = new Mc264PlayerOps(clientRt);
                Mc264PlayerOps dedOps = new Mc264PlayerOps(dedRt);

                final int op = PlayerOpsCodec.SYNC_OP_PLAYER_ITEM_COOLDOWN;
                final long shieldHash = Xxh64.hash("minecraft:shield");
                final long pearlHash = Xxh64.hash("minecraft:ender_pearl");
                final long airHash = Xxh64.hash("minecraft:air");
                final long unknownHash = Xxh64.hash("marrow_test:does_not_exist");
                byte[] out = new byte[4];

                // Without ClientLookup installed, client-thread call fails closed with -1.
                Mc264BlockOps.setClientLookup(null);
                checkEq(-1, clientOps.handleSyncCall(null, clientAd, op, cooldownReq(0, 0, shieldHash), 16, out, 4),
                    "cd boot: missing lookup rejected");

                // Real 26.4.1 LocalPlayer with real ItemCooldowns (remote vanilla server: srv == null).
                net.minecraft.client.player.LocalPlayer lp =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.client.player.LocalPlayer.class);
                net.minecraft.world.item.ItemCooldowns lpCds = new net.minecraft.world.item.ItemCooldowns();
                ContainerInUseBootstrapChecks.setField(lp, net.minecraft.world.entity.Entity.class, "id", 42);
                ContainerInUseBootstrapChecks.setField(lp, net.minecraft.world.entity.player.Player.class, "cooldowns", lpCds);

                final boolean[] onClient = { false };
                final net.minecraft.world.entity.player.Player[] activeLp = { lp };
                Mc264BlockOps.setClientLookup(new Mc264BlockOps.ClientLookup() {
                    @Override public net.minecraft.world.level.Level levelForDim(int dim) { return null; }
                    @Override public net.minecraft.world.entity.player.Player localPlayer() { return activeLp[0]; }
                    @Override public boolean isClientThread() { return onClient[0]; }
                });

                // Off client thread -> -1.
                checkEq(-1, clientOps.handleSyncCall(null, clientAd, op, cooldownReq(0, 0, shieldHash), 16, out, 4),
                    "cd boot: off client thread rejected");

                onClient[0] = true;
                // Dedicated server rejects off-server-thread reads even if a ClientLookup is present.
                checkEq(-1, dedOps.handleSyncCall(null, dedAd, op, cooldownReq(0, 0, shieldHash), 16, out, 4),
                    "cd boot: dedicated server off-thread rejected");

                // Pre-bind item components fail closed to 0.0 without throwing.
                if (!Mc264BlockOps.areItemComponentsBound()) {
                    checkNear(0.0f, readPct(clientOps, null, clientAd, 0, 0, shieldHash, "cd boot: pre-bind"),
                        "cd boot: pre-bind 0");
                    net.minecraft.core.HolderLookup.Provider worldLookup =
                        net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
                    net.minecraft.core.HolderLookup.Provider reloadable =
                        net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
                    for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> p
                        : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                        p.apply();
                    }
                }

                // Ready before any cooldown.
                checkNear(0.0f, readPct(clientOps, null, clientAd, 0, 0, shieldHash, "cd boot: ready"), "cd boot: ready");

                // 100-tick shield disable (axe hit), then 20 ticks elapsed -> 0.8 (80/100).
                lpCds.addCooldown(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SHIELD), 100);
                checkNear(1.0f, readPct(clientOps, null, clientAd, 0, 0, shieldHash, "cd boot: shield 100/100 local"),
                    "cd boot: shield 100/100 local");
                checkNear(1.0f, readPct(clientOps, null, clientAd, 42, 0, shieldHash, "cd boot: shield 100/100 id"),
                    "cd boot: shield 100/100 id");
                checkNear(0.0f, readPct(clientOps, null, clientAd, 99, 0, shieldHash, "cd boot: other player"),
                    "cd boot: other player 0");
                for (int i = 0; i < 20; i++) {
                    lpCds.tick();
                }
                checkNear(0.8f, readPct(clientOps, null, clientAd, 0, 0, shieldHash, "cd boot: shield 80/100 local"),
                    "cd boot: shield 80/100 local");
                checkNear(0.8f, readPct(clientOps, null, clientAd, 42, 0, shieldHash, "cd boot: shield 80/100 id"),
                    "cd boot: shield 80/100 id");
                checkNear(0.0f, readPct(clientOps, null, clientAd, 99, 0, shieldHash, "cd boot: other player 80"),
                    "cd boot: other player still 0");

                // Cooldown inserted by Identifier (matching ClientPacketListener.handleItemCooldown).
                checkNear(0.0f, readPct(clientOps, null, clientAd, 0, 0, pearlHash, "cd boot: pearl ready"),
                    "cd boot: pearl ready");
                lpCds.addCooldown(Identifier.withDefaultNamespace("ender_pearl"), 20);
                for (int i = 0; i < 5; i++) {
                    lpCds.tick();
                }
                checkNear(0.75f, readPct(clientOps, null, clientAd, 0, 0, pearlHash, "cd boot: pearl 15/20"),
                    "cd boot: pearl 15/20");
                checkNear(0.75f, readPct(clientOps, null, clientAd, 0, 0, shieldHash, "cd boot: shield 75/100"),
                    "cd boot: shield 75/100");

                // Edge cases: air, unknown item, zero hash, non-zero pad, null localPlayer.
                checkNear(0.0f, readPct(clientOps, null, clientAd, 0, 0, airHash, "cd boot: air"), "cd boot: air");
                checkNear(0.0f, readPct(clientOps, null, clientAd, 0, 0, unknownHash, "cd boot: unknown"), "cd boot: unknown");
                checkNear(0.0f, readPct(clientOps, null, clientAd, 0, 0, 0L, "cd boot: zero hash"), "cd boot: zero hash");
                checkNear(0.0f, readPct(clientOps, null, clientAd, 0, 1, shieldHash, "cd boot: bad pad"), "cd boot: bad pad");
                activeLp[0] = null;
                checkNear(0.0f, readPct(clientOps, null, clientAd, 0, 0, shieldHash, "cd boot: null lp"), "cd boot: null lp");
                activeLp[0] = lp;

                // Integrated server: client thread reads LocalPlayer (0.75) and never leaks ServerPlayer 99 (0.9);
                // server thread reads ServerPlayer 42 (0.5) and 99 (0.9) and never wildcards mcId == 0.
                net.minecraft.server.level.ServerPlayer sp42 =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.level.ServerPlayer.class);
                net.minecraft.world.item.ItemCooldowns sp42Cds = new net.minecraft.world.item.ItemCooldowns();
                sp42Cds.addCooldown(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SHIELD), 10);
                for (int i = 0; i < 5; i++) {
                    sp42Cds.tick();
                }
                ContainerInUseBootstrapChecks.setField(sp42, net.minecraft.world.entity.Entity.class, "id", 42);
                ContainerInUseBootstrapChecks.setField(sp42, net.minecraft.world.entity.player.Player.class, "cooldowns", sp42Cds);

                net.minecraft.server.level.ServerPlayer sp99 =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.level.ServerPlayer.class);
                net.minecraft.world.item.ItemCooldowns sp99Cds = new net.minecraft.world.item.ItemCooldowns();
                sp99Cds.addCooldown(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SHIELD), 10);
                sp99Cds.tick();
                ContainerInUseBootstrapChecks.setField(sp99, net.minecraft.world.entity.Entity.class, "id", 99);
                ContainerInUseBootstrapChecks.setField(sp99, net.minecraft.world.entity.player.Player.class, "cooldowns", sp99Cds);

                net.minecraft.server.dedicated.DedicatedPlayerList plist =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.dedicated.DedicatedPlayerList.class);
                ContainerInUseBootstrapChecks.setField(
                    plist, net.minecraft.server.players.PlayerList.class, "players", List.of(sp42, sp99));

                net.minecraft.server.dedicated.DedicatedServer srv =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
                ContainerInUseBootstrapChecks.setField(
                    srv, net.minecraft.server.MinecraftServer.class, "playerList", plist);
                ContainerInUseBootstrapChecks.setField(
                    srv, net.minecraft.server.MinecraftServer.class, "serverThread", new Thread("fake-server"));

                checkNear(0.75f, readPct(clientOps, srv, clientAd, 0, 0, shieldHash, "cd boot: integ client 0"),
                    "cd boot: integ client reads LocalPlayer for 0");
                checkNear(0.75f, readPct(clientOps, srv, clientAd, 42, 0, shieldHash, "cd boot: integ client 42"),
                    "cd boot: integ client reads LocalPlayer for 42");
                checkNear(0.0f, readPct(clientOps, srv, clientAd, 99, 0, shieldHash, "cd boot: integ client 99"),
                    "cd boot: integ client hides other player 99");

                // Switch to server thread.
                onClient[0] = false;
                ContainerInUseBootstrapChecks.setField(
                    srv, net.minecraft.server.MinecraftServer.class, "serverThread", Thread.currentThread());
                checkNear(0.5f, readPct(dedOps, srv, dedAd, 42, 0, shieldHash, "cd boot: srv 42"),
                    "cd boot: srv 42 reads ServerPlayer");
                checkNear(0.9f, readPct(dedOps, srv, dedAd, 99, 0, shieldHash, "cd boot: srv 99"),
                    "cd boot: srv 99 reads ServerPlayer");
                checkNear(0.0f, readPct(dedOps, srv, dedAd, 0, 0, shieldHash, "cd boot: srv 0"),
                    "cd boot: srv 0 does not wildcard");
                checkNear(0.0f, readPct(dedOps, srv, dedAd, 777, 0, shieldHash, "cd boot: srv 777"),
                    "cd boot: srv missing 777");
                checkEq(4, Mc264WorldOps.handleSyncCall(srv, dedAd, op, cooldownReq(99, 0, shieldHash), 16, out, 4),
                    "cd boot: direct handleSyncCall rc");
                checkNear(0.9f, Float.intBitsToFloat(PlayerOpsCodec.le32(out, 0)),
                    "cd boot: direct handleSyncCall 99");
            } finally {
                Mc264BlockOps.setClientLookup(null);
                clientRt.shutdown();
                dedRt.shutdown();
                try {
                    java.nio.file.Files.deleteIfExists(tmpClient);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
                try {
                    java.nio.file.Files.deleteIfExists(tmpDed);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
            }
        }
    }

    private static void testChunkTicketsPure() {
        final int hcOp = com.marrow.hostcore.HostCallCodec.HC_CHUNK_TICKET;
        checkEq(173, hcOp, "HC_CHUNK_TICKET == 173");
        check(com.marrow.hostcore.HostCallCodec.isHostCallOp(hcOp), "HC_CHUNK_TICKET in HostCallCodec range");
        checkEq(24, com.marrow.hostcore.HostCallCodec.CHUNK_TICKET_REQ_WIRE_BYTES, "chunk ticket req bytes");
        checkEq(4, com.marrow.hostcore.HostCallCodec.CHUNK_TICKET_MAX_RADIUS, "chunk ticket max radius");
        checkEq(1_200, com.marrow.hostcore.HostCallCodec.CHUNK_TICKET_MAX_TICKS, "chunk ticket max ticks");
        checkEq(1_875_000, com.marrow.hostcore.HostCallCodec.CHUNK_TICKET_MAX_COORD, "chunk ticket max coord");
        checkEq(64, com.marrow.hostcore.HostCallCodec.CHUNK_TICKET_MAX_PER_SLOT, "chunk ticket max per slot");
        checkEq(256, com.marrow.hostcore.HostCallCodec.CHUNK_TICKET_MAX_GLOBAL, "chunk ticket max global");
        // Compile-time flag constant: FLAG_LOADING (2) | FLAG_KEEP_DIMENSION_ACTIVE (8) = 10; never FLAG_PERSIST (1) or FLAG_SIMULATION (4).
        checkEq(10, Mc264ChunkTickets.TICKET_FLAGS, "TICKET_FLAGS == LOADING | KEEP_DIMENSION_ACTIVE");
        check((Mc264ChunkTickets.TICKET_FLAGS & 1) == 0, "TICKET_FLAGS omits FLAG_PERSIST");
        check((Mc264ChunkTickets.TICKET_FLAGS & 4) == 0, "TICKET_FLAGS omits FLAG_SIMULATION");
        check((Mc264ChunkTickets.TICKET_FLAGS & 16) == 0, "TICKET_FLAGS omits FLAG_CAN_EXPIRE_IF_UNLOADED");

        // Wire validation through Mc264CollisionPolicy.handleHostCall (no live server required).
        byte[] req = new byte[24];
        byte[] out = new byte[1];
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264CollisionPolicy.handleHostCall(null, hcOp, req, 24, out, 0), "chunk ticket outCap 0");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264CollisionPolicy.handleHostCall(null, hcOp, req, 24, null, 1), "chunk ticket null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CollisionPolicy.handleHostCall(null, hcOp, null, 24, out, 1), "chunk ticket null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CollisionPolicy.handleHostCall(null, hcOp, req, 23, out, 1), "chunk ticket short in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CollisionPolicy.handleHostCall(null, hcOp, new byte[25], 25, out, 1), "chunk ticket long in");
        for (int pad = 17; pad <= 19; pad++) {
            req[pad] = 1;
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
                Mc264CollisionPolicy.handleHostCall(null, hcOp, req, 24, out, 1), "chunk ticket nonzero pad " + pad);
            req[pad] = 0;
        }
        // Unsigned ticks = 0xFFFF_FFFF, negative/overflow slot, null adapter -> clean bool false (1 byte).
        com.marrow.hostcore.HostCallCodec.putLe32(req, 20, -1);
        checkEq(1, Mc264CollisionPolicy.handleHostCall(null, hcOp, req, 24, out, 1), "chunk ticket u32 max rc");
        checkEq(0, out[0], "chunk ticket u32 max returns false");
        com.marrow.hostcore.HostCallCodec.putLe32(req, 20, 10);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 0, 1024);
        checkEq(1, Mc264CollisionPolicy.handleHostCall(null, hcOp, req, 24, out, 1), "chunk ticket slot 1024 rc");
        checkEq(0, out[0], "chunk ticket slot 1024 returns false");
        com.marrow.hostcore.HostCallCodec.putLe32(req, 0, 0);
        checkEq(1, Mc264CollisionPolicy.handleHostCall(null, hcOp, req, 24, out, 1), "chunk ticket null ad rc");
        checkEq(0, out[0], "chunk ticket null ad returns false");

        // State machine: bounds, extend, add-before-remove, multi-slot sharing, expiry, deferred clearSlot, caps, stop.
        Mc264ChunkTickets.reset();
        List<String> ops = new ArrayList<>();
        boolean[] failAdd = { false };
        Mc264ChunkTickets.TicketSink sink = new Mc264ChunkTickets.TicketSink() {
            @Override
            public boolean add(int dim, int cx, int cz, int radius) {
                if (failAdd[0]) return false;
                ops.add("+" + dim + ":" + cx + "," + cz + ":r" + radius);
                return true;
            }
            @Override
            public boolean remove(int dim, int cx, int cz, int radius) {
                ops.add("-" + dim + ":" + cx + "," + cz + ":r" + radius);
                return true;
            }
        };
        try {
            check(!Mc264ChunkTickets.hasAny(), "initially idle");
            check(Mc264ChunkTickets.snapshotCoveredPredicate() == null, "idle snapshot is null");
            checkEq(0, Mc264ChunkTickets.tick(sink), "idle tick expires 0");

            // Invalid bounds (including Integer.MIN_VALUE and unsigned ticks overflow).
            check(!Mc264ChunkTickets.apply(-1, 0, 0, 0, 0, 10, sink), "reject slot -1");
            check(!Mc264ChunkTickets.apply(1024, 0, 0, 0, 0, 10, sink), "reject slot 1024");
            check(!Mc264ChunkTickets.apply(0, 0, Integer.MIN_VALUE, 0, 0, 10, sink), "reject cx MIN_VALUE");
            check(!Mc264ChunkTickets.apply(0, 0, 0, Integer.MIN_VALUE, 0, 10, sink), "reject cz MIN_VALUE");
            check(!Mc264ChunkTickets.apply(0, 0, Integer.MAX_VALUE, 0, 0, 10, sink), "reject cx MAX_VALUE");
            check(!Mc264ChunkTickets.apply(0, 0, 1_875_001, 0, 0, 10, sink), "reject cx > max");
            check(!Mc264ChunkTickets.apply(0, 0, -1_875_001, 0, 0, 10, sink), "reject cx < -max");
            check(!Mc264ChunkTickets.apply(0, 0, 0, 0, -1, 10, sink), "reject radius -1");
            check(!Mc264ChunkTickets.apply(0, 0, 0, 0, 5, 10, sink), "reject radius 5");
            check(!Mc264ChunkTickets.apply(0, 0, 0, 0, 0, 1_201, sink), "reject ticks 1201");
            check(!Mc264ChunkTickets.apply(0, 0, 0, 0, 0, -1, sink), "reject ticks 0xFFFFFFFF");
            check(ops.isEmpty() && !Mc264ChunkTickets.hasAny(), "rejected calls emit no sink ops");

            // Boundary coords and max radius/ticks accepted; release with ticks == 0.
            check(Mc264ChunkTickets.apply(0, -1, -1_875_000, 1_875_000, 4, 1_200, sink), "accept boundary coords");
            checkEq(4, Mc264ChunkTickets.installedRadius(-1, -1_875_000, 1_875_000), "boundary installed r4");
            var pred = Mc264ChunkTickets.snapshotCoveredPredicate();
            check(pred != null, "active snapshot non-null");
            check(pred.isForced(-1, -1_875_004, 1_875_004), "snapshot covers outer corner");
            check(!pred.isForced(-1, -1_875_005, 1_875_000), "snapshot excludes r+1");
            check(!pred.isForced(0, -1_875_000, 1_875_000), "snapshot respects dim");
            check(!pred.isForced(-1, Integer.MIN_VALUE, Integer.MAX_VALUE), "snapshot overflow-safe");
            check(Mc264ChunkTickets.apply(0, -1, -1_875_000, 1_875_000, 0, 0, sink), "release boundary ticket");
            check(Mc264ChunkTickets.apply(0, -1, -1_875_000, 1_875_000, 0, 0, sink), "idempotent release");
            check(!Mc264ChunkTickets.hasAny(), "idle after release");
            check(ops.equals(List.of("+-1:-1875000,1875000:r4", "--1:-1875000,1875000:r4")),
                "boundary add/remove ops: " + ops);
            ops.clear();

            // Multi-slot sharing, non-shortening extension, and add-before-remove on radius upgrade/downgrade.
            check(Mc264ChunkTickets.apply(1, 0, 5, -7, 1, 5, sink), "slot 1 r1 t5");
            // Same slot asks for shorter TTL and smaller radius: keeps r1 and expiry +5, zero sink churn.
            check(Mc264ChunkTickets.apply(1, 0, 5, -7, 0, 2, sink), "slot 1 shorter does not shrink");
            checkEq(1, ops.size(), "no sink churn on no-op extend");
            // Slot 2 joins with r3 for 2 ticks: adds r3 BEFORE removing r1.
            check(Mc264ChunkTickets.apply(2, 0, 5, -7, 3, 2, sink), "slot 2 r3 t2");
            check(ops.equals(List.of("+0:5,-7:r1", "+0:5,-7:r3", "-0:5,-7:r1")),
                "upgrade adds before removing: " + ops);
            checkEq(2, Mc264ChunkTickets.activeLeaseCount(), "2 active leases");
            ops.clear();

            // Tick 1: both still active. Tick 2: slot 2 expires, downgrades r3 -> r1 (add r1 before remove r3).
            checkEq(0, Mc264ChunkTickets.tick(sink), "tick 1 expires 0");
            check(ops.isEmpty(), "tick 1 no sink ops");
            checkEq(1, Mc264ChunkTickets.tick(sink), "tick 2 expires slot 2");
            check(ops.equals(List.of("+0:5,-7:r1", "-0:5,-7:r3")),
                "downgrade adds before removing: " + ops);
            checkEq(1, Mc264ChunkTickets.installedRadius(0, 5, -7), "slot 1 r1 remains installed");
            ops.clear();

            // At tick 2, slot 1 extends by 4 ticks (expiry = 6 > 5).
            check(Mc264ChunkTickets.apply(1, 0, 5, -7, 1, 4, sink), "slot 1 extends to tick 6");
            check(ops.isEmpty(), "extend same radius emits no sink op");
            checkEq(0, Mc264ChunkTickets.tick(sink), "tick 3");
            checkEq(0, Mc264ChunkTickets.tick(sink), "tick 4");
            checkEq(0, Mc264ChunkTickets.tick(sink), "tick 5 (extended past 5)");
            checkEq(1, Mc264ChunkTickets.tick(sink), "tick 6 expires slot 1");
            check(ops.equals(List.of("-0:5,-7:r1")), "tick 6 removes r1: " + ops);
            check(!Mc264ChunkTickets.hasAny(), "idle after expiry");
            ops.clear();

            // Deferred (off-thread / mid-chunk-gen) clearSlot leaves DIRTY until next server tick.
            check(Mc264ChunkTickets.apply(3, 0, 9, 9, 2, 100, sink), "slot 3 r2");
            check(Mc264ChunkTickets.apply(4, 0, 9, 9, 2, 100, sink), "slot 4 r2");
            check(Mc264ChunkTickets.apply(3, 0, 10, 10, 0, 100, sink), "slot 3 second chunk");
            ops.clear();
            checkEq(2, Mc264ChunkTickets.clearSlot(3, null), "deferred clearSlot(3) removes 2 leases");
            check(ops.isEmpty(), "deferred clearSlot emits no off-thread sink ops");
            checkEq(1, Mc264ChunkTickets.pendingDirtyCount(), "only (10,10) is dirty; (9,9) still held by slot 4");
            checkEq(0, Mc264ChunkTickets.tick(sink), "tick flushes deferred clear without expiring slot 4");
            check(ops.equals(List.of("-0:10,10:r0")), "deferred clear removed only (10,10): " + ops);
            checkEq(2, Mc264ChunkTickets.installedRadius(0, 9, 9), "slot 4 (9,9) untouched");
            checkEq(0, Mc264ChunkTickets.pendingDirtyCount(), "dirty drained");
            ops.clear();

            // Failed sink.add (unloaded dimension) rolls back lease and returns false.
            failAdd[0] = true;
            check(!Mc264ChunkTickets.apply(4, 99, 1, 1, 0, 20, sink), "failed sink.add returns false");
            failAdd[0] = false;
            checkEq(1, Mc264ChunkTickets.activeLeaseCount(), "failed add rolled back");
            checkEq(-1, Mc264ChunkTickets.installedRadius(99, 1, 1), "failed add not installed");

            // releaseAll removes installed tickets before server stop.
            checkEq(1, Mc264ChunkTickets.releaseAll(sink), "releaseAll removes 1 installed ticket");
            check(ops.equals(List.of("-0:9,9:r2")), "releaseAll removed (9,9): " + ops);
            check(!Mc264ChunkTickets.hasAny(), "idle after releaseAll");
            ops.clear();

            // Per-slot cap (64) and global cap (256), plus renewing an existing ticket while at cap.
            for (int s = 0; s < 4; s++) {
                for (int i = 0; i < 64; i++) {
                    check(Mc264ChunkTickets.apply(s, 0, s * 100 + i, 0, 0, 50, sink),
                        "fill slot " + s + " idx " + i);
                }
                check(!Mc264ChunkTickets.apply(s, 0, 9_999, s, 0, 50, sink), "slot " + s + " rejects 65th");
                check(Mc264ChunkTickets.apply(s, 0, s * 100, 0, 0, 60, sink), "slot " + s + " renews at cap");
            }
            checkEq(256, Mc264ChunkTickets.activeLeaseCount(), "global cap 256 reached");
            check(!Mc264ChunkTickets.apply(5, 0, 777, 777, 0, 50, sink), "slot 5 rejected at global cap");
            // Clearing slot 2 via Mc264CollisionPolicy.clearSlot (null adapter -> deferred) frees 64 slots.
            Mc264CollisionPolicy.clearSlot(null, 2);
            checkEq(192, Mc264ChunkTickets.activeLeaseCount(), "192 after clearing slot 2");
            checkEq(0, Mc264ChunkTickets.activeLeaseCountForSlot(2), "slot 2 count 0");
            check(Mc264ChunkTickets.apply(5, 0, 777, 777, 0, 50, sink), "slot 5 succeeds after slot 2 cleared");
            checkEq(0, Mc264ChunkTickets.pendingDirtyCount(), "apply flushed deferred slot 2 removals");
        } finally {
            Mc264ChunkTickets.reset();
        }

        // #1479: WorldWrite.chunk_ticket_ticking (SYNC_OP_CHUNK_TICKET_TICKING = 904) pure state machine.
        {
            final int tOp = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_CHUNK_TICKET_TICKING;
            checkEq(904, tOp, "i1479: SYNC_OP_CHUNK_TICKET_TICKING == 904");
            check(com.marrow.hostcore.ServerPolicyCodec.isServerPolicySyncOp(tOp), "i1479: in ServerPolicyCodec range");
            checkEq(14, Mc264ChunkTickets.TICKING_TICKET_FLAGS, "i1479: LOADING | SIMULATION | KEEP_DIMENSION_ACTIVE");
            check((Mc264ChunkTickets.TICKING_TICKET_FLAGS & 1) == 0, "i1479: omits FLAG_PERSIST");
            check((Mc264ChunkTickets.TICKING_TICKET_FLAGS & 2) != 0, "i1479: sets FLAG_LOADING");
            check((Mc264ChunkTickets.TICKING_TICKET_FLAGS & 4) != 0, "i1479: sets FLAG_SIMULATION");
            check((Mc264ChunkTickets.TICKING_TICKET_FLAGS & 8) != 0, "i1479: sets FLAG_KEEP_DIMENSION_ACTIVE");
            check((Mc264ChunkTickets.TICKING_TICKET_FLAGS & 16) == 0, "i1479: omits FLAG_CAN_EXPIRE_IF_UNLOADED");
            checkEq(2, Mc264ChunkTickets.ENTITY_TICKING_RADIUS_OFFSET, "i1479: FULL - ENTITY_TICKING == 2");

            byte[] tReq = new byte[24];
            byte[] tOut = new byte[1];
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264ServerPolicy.handleSyncCall(null, tOp, tReq, 24, tOut, 0), "i1479: small out");
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, tOp, tReq, 23, tOut, 1), "i1479: short in");
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, tOp, new byte[25], 25, tOut, 1), "i1479: long in");
            tReq[17] = 1;
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
                Mc264ServerPolicy.handleSyncCall(null, tOp, tReq, 24, tOut, 1), "i1479: non-zero pad");
            tReq[17] = 0;
            com.marrow.hostcore.HostCallCodec.putLe32(tReq, 20, 20);
            checkEq(1, Mc264ServerPolicy.handleSyncCall(null, tOp, tReq, 24, tOut, 1), "i1479: null ad rc");
            checkEq(0, tOut[0], "i1479: null ad false");

            Mc264ChunkTickets.reset();
            java.util.List<String> tOps = new java.util.ArrayList<>();
            Mc264ChunkTickets.TicketSink tSink = new Mc264ChunkTickets.TicketSink() {
                @Override public boolean add(int dim, int cx, int cz, int r) {
                    tOps.add("+" + dim + ":" + cx + "," + cz + "@" + r);
                    return true;
                }
                @Override public boolean remove(int dim, int cx, int cz, int r) {
                    tOps.add("-" + dim + ":" + cx + "," + cz + "@" + r);
                    return true;
                }
            };
            try {
                check(!Mc264ChunkTickets.applyTicking(-1, 0, 0, 0, 0, 10, tSink), "i1479: slot -1");
                check(!Mc264ChunkTickets.applyTicking(1024, 0, 0, 0, 0, 10, tSink), "i1479: slot 1024");
                check(!Mc264ChunkTickets.applyTicking(0, 0, 1_875_001, 0, 0, 10, tSink), "i1479: cx > max");
                check(!Mc264ChunkTickets.applyTicking(0, 0, 0, -1_875_001, 0, 10, tSink), "i1479: cz < -max");
                check(!Mc264ChunkTickets.applyTicking(0, 0, 0, 0, 17, 10, tSink), "i1479: radius 17");
                check(!Mc264ChunkTickets.applyTicking(0, 0, 0, 0, 0, 72_001, tSink), "i1479: ticks 72001");
                check(!Mc264ChunkTickets.applyTicking(0, 0, 0, 0, 0, -1, tSink), "i1479: ticks u32 max");
                check(tOps.isEmpty() && !Mc264ChunkTickets.hasAny(), "i1479: rejected emit nothing");

                // Two slots sharing (0, 5, 6) coalesce and never cancel each other; independent of loading-only pool.
                check(Mc264ChunkTickets.applyTicking(1, 0, 5, 6, 1, 10, tSink), "i1479: s1 r=1");
                check(Mc264ChunkTickets.applyTicking(2, 0, 5, 6, 3, 20, tSink), "i1479: s2 r=3");
                checkEq(3, Mc264ChunkTickets.installedTickingRadius(0, 5, 6), "i1479: coalesced r=3");
                checkEq(0, Mc264ChunkTickets.activeLeaseCount(), "i1479: loading pool untouched");
                checkEq(9, Mc264ChunkTickets.activeTickingChunkCountForSlot(1), "i1479: s1 3x3=9");
                checkEq(49, Mc264ChunkTickets.activeTickingChunkCountForSlot(2), "i1479: s2 7x7=49");
                checkEq(58, Mc264ChunkTickets.activeTickingChunkCount(), "i1479: total 58");
                var pred = Mc264ChunkTickets.snapshotCoveredPredicate();
                check(pred != null && pred.isForced(0, 8, 9) && !pred.isForced(0, 9, 9), "i1479: snapshot covers ticking");
                // Slot 2 releases -> drops to slot 1's r=1 (add new before remove old).
                tOps.clear();
                check(Mc264ChunkTickets.applyTicking(2, 0, 5, 6, 0, 0, tSink), "i1479: s2 release");
                checkEq(1, Mc264ChunkTickets.installedTickingRadius(0, 5, 6), "i1479: s1 still holds r=1");
                check(tOps.equals(java.util.List.of("+0:5,6@1", "-0:5,6@3")), "i1479: add-before-remove " + tOps);
                // Slot 1 expires after 10 ticks.
                for (int i = 0; i < 9; i++) checkEq(0, Mc264ChunkTickets.tickTicking(tSink), "i1479: tick " + i);
                checkEq(1, Mc264ChunkTickets.tickTicking(tSink), "i1479: expires at tick 10");
                check(!Mc264ChunkTickets.hasAny() && Mc264ChunkTickets.activeTickingChunkCount() == 0, "i1479: idle after expiry");

                // Chunk-count budget: r=16 is 33x33=1089; 3 fit in 4096 (3267), 4th (4356) rejected.
                check(Mc264ChunkTickets.applyTicking(1, 0, 0, 0, 16, 72_000, tSink), "i1479: r16 #1");
                check(Mc264ChunkTickets.applyTicking(1, 0, 100, 0, 16, 72_000, tSink), "i1479: r16 #2");
                check(Mc264ChunkTickets.applyTicking(1, 0, 200, 0, 16, 72_000, tSink), "i1479: r16 #3");
                check(!Mc264ChunkTickets.applyTicking(1, 0, 300, 0, 16, 72_000, tSink), "i1479: r16 #4 over 4096");
                // Expanding an existing r=0 ticket to r=16 also checks budget and leaves r=0 intact on reject.
                check(Mc264ChunkTickets.applyTicking(1, 0, 300, 0, 0, 100, tSink), "i1479: r0 #4 fits");
                check(!Mc264ChunkTickets.applyTicking(1, 0, 300, 0, 16, 100, tSink), "i1479: expand over budget rejected");
                checkEq(0, Mc264ChunkTickets.installedTickingRadius(0, 300, 0), "i1479: r0 kept after reject");
                // Global 8192 chunk budget across slots: slot 2 adds 3x1089=3267 (total 6535), slot 3 adds 1x1089 (7624), 2nd rejected.
                check(Mc264ChunkTickets.applyTicking(2, 0, 0, 100, 16, 100, tSink), "i1479: s2 #1");
                check(Mc264ChunkTickets.applyTicking(2, 0, 100, 100, 16, 100, tSink), "i1479: s2 #2");
                check(Mc264ChunkTickets.applyTicking(2, 0, 200, 100, 16, 100, tSink), "i1479: s2 #3");
                check(Mc264ChunkTickets.applyTicking(3, 0, 0, 200, 16, 100, tSink), "i1479: s3 #1");
                check(!Mc264ChunkTickets.applyTicking(3, 0, 100, 200, 16, 100, tSink), "i1479: s3 #2 over 8192 global");
                // clearSlotTicking frees slot 1's budget without touching slot 2/3.
                checkEq(4, Mc264ChunkTickets.clearSlotTicking(1, tSink), "i1479: clearSlot 1");
                checkEq(0, Mc264ChunkTickets.activeTickingChunkCountForSlot(1), "i1479: s1 chunks 0");
                check(Mc264ChunkTickets.applyTicking(3, 0, 100, 200, 16, 100, tSink), "i1479: s3 #2 fits after clear");
                // releaseAllTicking clears remaining.
                checkEq(5, Mc264ChunkTickets.releaseAllTicking(tSink), "i1479: releaseAllTicking");
                check(!Mc264ChunkTickets.hasAny() && Mc264ChunkTickets.activeTickingChunkCount() == 0, "i1479: idle after releaseAll");

                // Deferred clearSlot via Mc264CollisionPolicy.clearSlot(null, slot) removes ticking leases too.
                check(Mc264ChunkTickets.applyTicking(7, 0, 1, 1, 0, 50, tSink), "i1479: s7 add");
                Mc264CollisionPolicy.clearSlot(null, 7);
                checkEq(0, Mc264ChunkTickets.activeTickingLeaseCount(), "i1479: s7 cleared via CollisionPolicy");
                checkEq(1, Mc264ChunkTickets.pendingTickingDirtyCount(), "i1479: deferred removal queued");
                Mc264ChunkTickets.tickTicking(tSink);
                check(!Mc264ChunkTickets.hasAny(), "i1479: deferred removal flushed");
            } finally {
                Mc264ChunkTickets.reset();
            }
        }

        // Bytecode audit: Mc264ChunkTickets (and its liveSink inner class) never blocks, reflects, or touches client classes.
        try {
            boolean sawAdd = false;
            boolean sawRemove = false;
            for (String res : new String[] {
                "com/marrow/mc264/Mc264ChunkTickets.class",
                "com/marrow/mc264/Mc264ChunkTickets$1.class",
                "com/marrow/mc264/Mc264ChunkTickets$Pool.class"
            }) {
                try (java.io.InputStream is = Mc264ChunkTickets.class.getClassLoader().getResourceAsStream(res)) {
                    check(is != null, "class resource present: " + res);
                    var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
                    for (var mm : cm.methods()) {
                        var codeOpt = mm.code();
                        if (codeOpt.isEmpty()) continue;
                        for (var el : codeOpt.get()) {
                            if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                                String owner = inv.owner().asInternalName();
                                String name = inv.name().stringValue();
                                check(!owner.startsWith("java/lang/reflect/"), "no reflection in " + res + ": " + owner);
                                check(!owner.startsWith("net/minecraft/client/"), "no client class in " + res + ": " + owner);
                                check(!"getChunk".equals(name), "no blocking getChunk in " + res);
                                check(!"setChunkForced".equals(name), "no setChunkForced in " + res);
                                check(!"managedBlock".equals(name), "no managedBlock in " + res);
                                check(!"addTicketAndLoadWithRadius".equals(name), "no eager addTicketAndLoadWithRadius in " + res);
                                if ("net/minecraft/server/level/ServerChunkCache".equals(owner)) {
                                    if ("addTicketWithRadius".equals(name)) sawAdd = true;
                                    if ("removeTicketWithRadius".equals(name)) sawRemove = true;
                                }
                            }
                        }
                    }
                }
            }
            check(sawAdd, "Mc264ChunkTickets invokes ServerChunkCache.addTicketWithRadius");
            check(sawRemove, "Mc264ChunkTickets invokes ServerChunkCache.removeTicketWithRadius");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] bytecode audit failed", ioe);
        }
    }

    /** Isolated so compile-only MARROW_MC264_CP never triggers TicketType/TicketStorage clinit. */
    private static final class ChunkTicketBootstrapChecks {
        private ChunkTicketBootstrapChecks() {}

        static void run() {
            net.minecraft.server.level.TicketType tt = Mc264ChunkTickets.ticketType();
            check(tt.doesLoad(), "marrow:chunk_ticket doesLoad");
            check(tt.shouldKeepDimensionActive(), "marrow:chunk_ticket keeps dimension active");
            check(!tt.persist(), "marrow:chunk_ticket never persists");
            check(!tt.doesSimulate(), "marrow:chunk_ticket does not simulate");
            check(!tt.canExpireIfUnloaded(), "marrow:chunk_ticket does not expire while unloaded");
            check(!tt.hasTimeout(), "marrow:chunk_ticket uses NO_TIMEOUT (host-managed TTL)");
            check(!tt.equals(net.minecraft.server.level.TicketType.FORCED), "distinct from FORCED");
            check(!tt.equals(net.minecraft.server.level.TicketType.PLAYER_LOADING), "distinct from PLAYER_LOADING");
            check(!tt.equals(net.minecraft.server.level.TicketType.DRAGON), "distinct from DRAGON");
            check(!tt.equals(net.minecraft.server.level.TicketType.ENDER_PEARL), "distinct from ENDER_PEARL");
            check(!tt.equals(net.minecraft.server.level.TicketType.PORTAL), "distinct from PORTAL");

            // Idempotent pre-freeze registration into a fresh MappedRegistry<TicketType>.
            MappedRegistry<net.minecraft.server.level.TicketType> reg =
                new MappedRegistry<>(Registries.TICKET_TYPE, Lifecycle.stable());
            net.minecraft.server.level.TicketType r1 = Mc264ChunkTickets.registerTypeInto(reg);
            net.minecraft.server.level.TicketType r2 = Mc264ChunkTickets.registerTypeInto(reg);
            check(r1 == r2, "registerTypeInto is idempotent before freeze");
            reg.freeze();
            net.minecraft.server.level.TicketType r3 = Mc264ChunkTickets.registerTypeInto(reg);
            check(r1 == r3, "registerTypeInto is idempotent after freeze");
            Identifier ttId = Identifier.fromNamespaceAndPath("marrow", "chunk_ticket");
            check(ttId.equals(reg.getKey(r1)), "registered under marrow:chunk_ticket");
            check(reg.getValue(ttId) == r1, "frozen registry resolves marrow:chunk_ticket");

            // Real TicketStorage: loading-only, non-forced, never serialized (even after deactivateTicketsOnClosing).
            net.minecraft.world.level.TicketStorage storage = new net.minecraft.world.level.TicketStorage();
            net.minecraft.world.level.ChunkPos pos = new net.minecraft.world.level.ChunkPos(12, -34);
            net.minecraft.world.level.ChunkPos forcedPos = new net.minecraft.world.level.ChunkPos(1, 2);
            storage.addTicketWithRadius(tt, pos, 2);
            check(storage.hasTickets(), "TicketStorage has temp ticket");
            check(storage.shouldKeepDimensionActive(), "TicketStorage keeps dim active");
            checkEq(31, storage.getTicketLevelAt(pos.pack(), false), "loading level == 33 - 2 = 31");
            check(storage.getTicketLevelAt(pos.pack(), true) > 33, "simulation level untouched");
            check(storage.getForceLoadedChunks().isEmpty(), "temp ticket not in force-loaded list");

            // Coexists with FORCED and is omitted from TicketStorage.CODEC output.
            check(storage.updateChunkForced(forcedPos, true), "FORCED added");
            var encoded = net.minecraft.world.level.TicketStorage.CODEC
                .encodeStart(net.minecraft.nbt.NbtOps.INSTANCE, storage)
                .getOrThrow();
            var decoded = net.minecraft.world.level.TicketStorage.CODEC
                .parse(net.minecraft.nbt.NbtOps.INSTANCE, encoded)
                .getOrThrow();
            decoded.activateAllDeactivatedTickets();
            check(decoded.getTickets(pos.pack()).isEmpty(), "temp ticket never persisted while active");
            check(decoded.getForceLoadedChunks().contains(forcedPos.pack()), "FORCED still persisted");

            // Removing temp ticket leaves FORCED intact; deactivateTicketsOnClosing also never persists temp ticket.
            storage.removeTicketWithRadius(tt, pos, 2);
            check(storage.getTickets(pos.pack()).isEmpty(), "temp ticket removed cleanly");
            check(storage.getForceLoadedChunks().contains(forcedPos.pack()), "FORCED untouched by remove");
            storage.addTicketWithRadius(tt, pos, 0);
            storage.deactivateTicketsOnClosing();
            var encodedClosed = net.minecraft.world.level.TicketStorage.CODEC
                .encodeStart(net.minecraft.nbt.NbtOps.INSTANCE, storage)
                .getOrThrow();
            var decodedClosed = net.minecraft.world.level.TicketStorage.CODEC
                .parse(net.minecraft.nbt.NbtOps.INSTANCE, encodedClosed)
                .getOrThrow();
            decodedClosed.activateAllDeactivatedTickets();
            check(decodedClosed.getTickets(pos.pack()).isEmpty(), "temp ticket never persisted after deactivate");
            check(decodedClosed.getForceLoadedChunks().contains(forcedPos.pack()), "FORCED persisted after deactivate");

            // #1479: marrow:chunk_ticket_ticking flags, distinctness, registration, ENTITY_TICKING level, and /forceload isolation.
            int fullLvl = net.minecraft.server.level.ChunkLevel.byStatus(net.minecraft.server.level.FullChunkStatus.FULL);
            int entLvl = net.minecraft.server.level.ChunkLevel.byStatus(net.minecraft.server.level.FullChunkStatus.ENTITY_TICKING);
            checkEq(31, entLvl, "i1479: ENTITY_TICKING level == 31");
            checkEq(Mc264ChunkTickets.ENTITY_TICKING_RADIUS_OFFSET, fullLvl - entLvl, "i1479: offset == FULL - ENTITY_TICKING");

            net.minecraft.server.level.TicketType ttt = Mc264ChunkTickets.tickingTicketType();
            check(ttt.doesLoad(), "i1479: doesLoad");
            check(ttt.doesSimulate(), "i1479: doesSimulate");
            check(ttt.shouldKeepDimensionActive(), "i1479: keeps dimension active");
            check(!ttt.persist(), "i1479: never persists");
            check(!ttt.canExpireIfUnloaded(), "i1479: does not expire while unloaded");
            check(!ttt.hasTimeout(), "i1479: NO_TIMEOUT");
            check(!ttt.equals(tt), "i1479: distinct from marrow:chunk_ticket");
            for (net.minecraft.server.level.TicketType vt : new net.minecraft.server.level.TicketType[] {
                net.minecraft.server.level.TicketType.PLAYER_SPAWN,
                net.minecraft.server.level.TicketType.SPAWN_SEARCH,
                net.minecraft.server.level.TicketType.DRAGON,
                net.minecraft.server.level.TicketType.PLAYER_LOADING,
                net.minecraft.server.level.TicketType.PLAYER_SIMULATION,
                net.minecraft.server.level.TicketType.FORCED,
                net.minecraft.server.level.TicketType.PORTAL,
                net.minecraft.server.level.TicketType.ENDER_PEARL,
                net.minecraft.server.level.TicketType.UNKNOWN,
            }) {
                check(!ttt.equals(vt), "i1479: distinct from vanilla " + vt);
            }

            MappedRegistry<net.minecraft.server.level.TicketType> treg =
                new MappedRegistry<>(Registries.TICKET_TYPE, Lifecycle.stable());
            net.minecraft.server.level.TicketType tr1 = Mc264ChunkTickets.registerTickingTypeInto(treg);
            net.minecraft.server.level.TicketType tr2 = Mc264ChunkTickets.registerTickingTypeInto(treg);
            check(tr1 == tr2, "i1479: registerTickingTypeInto idempotent before freeze");
            treg.freeze();
            check(Mc264ChunkTickets.registerTickingTypeInto(treg) == tr1, "i1479: idempotent after freeze");
            Identifier tttId = Identifier.fromNamespaceAndPath("marrow", "chunk_ticket_ticking");
            check(tttId.equals(treg.getKey(tr1)) && treg.getValue(tttId) == tr1, "i1479: registered under marrow:chunk_ticket_ticking");

            net.minecraft.world.level.TicketStorage ts = new net.minecraft.world.level.TicketStorage();
            net.minecraft.world.level.ChunkPos p0 = new net.minecraft.world.level.ChunkPos(0, 0);
            net.minecraft.world.level.ChunkPos p3 = new net.minecraft.world.level.ChunkPos(50, -50);
            net.minecraft.world.level.ChunkPos p16 = new net.minecraft.world.level.ChunkPos(200, 200);
            int off = Mc264ChunkTickets.ENTITY_TICKING_RADIUS_OFFSET;
            ts.addTicketWithRadius(ttt, p0, 0 + off);
            ts.addTicketWithRadius(ttt, p3, 3 + off);
            ts.addTicketWithRadius(ttt, p16, 16 + off);
            checkEq(31, ts.getTicketLevelAt(p0.pack(), false), "i1479: r=0 loading == 31");
            checkEq(31, ts.getTicketLevelAt(p0.pack(), true), "i1479: r=0 simulation == 31 (ENTITY_TICKING)");
            checkEq(28, ts.getTicketLevelAt(p3.pack(), true), "i1479: r=3 simulation == 28");
            checkEq(15, ts.getTicketLevelAt(p16.pack(), true), "i1479: r=16 simulation == 15");
            check(ts.shouldKeepDimensionActive(), "i1479: keeps dim active");
            check(ts.getForceLoadedChunks().isEmpty(), "i1479: never added to /forceload");

            // Same chunk (0, 0) also /forceloaded: removing ticking ticket leaves FORCED intact; CODEC never saves ticking ticket.
            check(ts.updateChunkForced(p0, true), "i1479: FORCED added at (0,0)");
            var tEnc = net.minecraft.world.level.TicketStorage.CODEC.encodeStart(net.minecraft.nbt.NbtOps.INSTANCE, ts).getOrThrow();
            var tDec = net.minecraft.world.level.TicketStorage.CODEC.parse(net.minecraft.nbt.NbtOps.INSTANCE, tEnc).getOrThrow();
            tDec.activateAllDeactivatedTickets();
            check(tDec.getTickets(p3.pack()).isEmpty() && tDec.getTickets(p16.pack()).isEmpty(), "i1479: ticking tickets never persisted");
            checkEq(1, tDec.getTickets(p0.pack()).size(), "i1479: only FORCED persisted at (0,0)");
            check(tDec.getForceLoadedChunks().contains(p0.pack()), "i1479: FORCED persisted at (0,0)");

            ts.removeTicketWithRadius(ttt, p0, 0 + off);
            check(ts.getForceLoadedChunks().contains(p0.pack()), "i1479: removing ticking ticket leaves /forceload intact");
            checkEq(1, ts.getTickets(p0.pack()).size(), "i1479: FORCED ticket still present at (0,0)");

            ts.deactivateTicketsOnClosing();
            var tEncClosed = net.minecraft.world.level.TicketStorage.CODEC.encodeStart(net.minecraft.nbt.NbtOps.INSTANCE, ts).getOrThrow();
            var tDecClosed = net.minecraft.world.level.TicketStorage.CODEC.parse(net.minecraft.nbt.NbtOps.INSTANCE, tEncClosed).getOrThrow();
            tDecClosed.activateAllDeactivatedTickets();
            check(tDecClosed.getTickets(p3.pack()).isEmpty(), "i1479: ticking ticket omitted after deactivate");
            check(tDecClosed.getForceLoadedChunks().contains(p0.pack()), "i1479: FORCED kept after deactivate");
        }
    }

    private static void testChunkBlockEntitiesPure() {
        checkEq(169, com.marrow.hostcore.HostCallCodec.HC_BLOCK_ENTITIES, "HC_BLOCK_ENTITIES == 169");
        check(com.marrow.hostcore.HostCallCodec.isHostCallOp(com.marrow.hostcore.HostCallCodec.HC_BLOCK_ENTITIES),
            "HC_BLOCK_ENTITIES in HostCallCodec range");
        checkEq(16, com.marrow.hostcore.HostCallCodec.BLOCK_ENTITY_POS_WIRE_BYTES, "BE pos wire bytes");
        checkEq(20, com.marrow.hostcore.HostCallCodec.BLOCK_ENTITIES_REQ_WIRE_BYTES, "BE req wire bytes");
        checkEq(16_384, com.marrow.hostcore.HostCallCodec.BLOCK_ENTITIES_MAX_BATCH, "BE max batch");

        byte[] req = new byte[20];
        byte[] out = new byte[128];
        int op = com.marrow.hostcore.HostCallCodec.HC_BLOCK_ENTITIES;
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, null, 20, out, out.length), "BE null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 20, null, 64), "BE null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 19, out, out.length), "BE short inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[21], 21, out, out.length), "BE long inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[8], 20, out, out.length), "BE short in backing");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 20, out, 3), "BE outCap < 4");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 20, new byte[4], 16), "BE short out backing");

        // Null adapter returns 4 bytes with count = 0 (including unsigned max_out = 0xFFFF_FFFF).
        com.marrow.hostcore.HostCallCodec.putLe32(req, 12, 0xFFFF_FFFF);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 16, 0xFFFF_FFFF);
        com.marrow.hostcore.HostCallCodec.putLe32(out, 0, 99);
        checkEq(4, Mc264PortBeOps.handleHostCall(null, op, req, 20, out, out.length), "BE null adapter len");
        checkEq(0, com.marrow.hostcore.HostCallCodec.getLe32(out, 0), "BE null adapter count");
        checkEq(4, Mc264PortBeOps.encodeChunkBlockEntities(null, 0, 0, 0L, 16, out, out.length), "BE null chunk");
        checkEq(0, com.marrow.hostcore.HostCallCodec.getLe32(out, 0), "BE null chunk count");

        // Sort order (y, z, x) across negative chunk (-1, -2), negative/zero/positive Y, and wide u32 state IDs.
        int[][] raw = {
            { -10, 319, -20, 70_001 },
            { -1, -64, -32, 11 },
            { -16, -64, -17, 22 },
            { -16, -64, -32, 0x8000_0005 },
            { -5, 0, -25, 44 },
            { -5, -1, -25, 33 },
        };
        long[] keys = new long[raw.length];
        int[] sids = new int[raw.length];
        for (int i = 0; i < raw.length; i++) {
            keys[i] = com.marrow.hostcore.HostCallCodec.packChunkBlockEntitySortKey(raw[i][0], raw[i][1], raw[i][2], i);
            sids[i] = raw[i][3];
        }
        int[][] expected = {
            { -16, -64, -32, 0x8000_0005 },
            { -1, -64, -32, 11 },
            { -16, -64, -17, 22 },
            { -5, -1, -25, 33 },
            { -5, 0, -25, 44 },
            { -10, 319, -20, 70_001 },
        };
        int w = com.marrow.hostcore.HostCallCodec.encodeChunkBlockEntitiesPage(-1, -2, keys.clone(), sids, 6, 0L, 16, out, out.length);
        checkEq(4 + 6 * 16, w, "BE full page len");
        checkEq(6, com.marrow.hostcore.HostCallCodec.getLe32(out, 0), "BE full page count");
        for (int i = 0; i < expected.length; i++) {
            int p = 4 + i * 16;
            checkEq(expected[i][0], com.marrow.hostcore.HostCallCodec.getLe32(out, p), "BE[" + i + "].x");
            checkEq(expected[i][1], com.marrow.hostcore.HostCallCodec.getLe32(out, p + 4), "BE[" + i + "].y");
            checkEq(expected[i][2], com.marrow.hostcore.HostCallCodec.getLe32(out, p + 8), "BE[" + i + "].z");
            checkEq(expected[i][3], com.marrow.hostcore.HostCallCodec.getLe32(out, p + 12), "BE[" + i + "].state_id");
        }
        // Pagination + outCap clamping (outCap = 39 fits 2 entries, not 3) + unsigned past-end offset.
        checkEq(4 + 2 * 16,
            com.marrow.hostcore.HostCallCodec.encodeChunkBlockEntitiesPage(-1, -2, keys.clone(), sids, 6, 2L, 10, out, 39),
            "BE outCap-clamped page len");
        checkEq(2, com.marrow.hostcore.HostCallCodec.getLe32(out, 0), "BE clamped count");
        checkEq(22, com.marrow.hostcore.HostCallCodec.getLe32(out, 16), "BE page[0] sid");
        checkEq(33, com.marrow.hostcore.HostCallCodec.getLe32(out, 32), "BE page[1] sid");
        checkEq(4,
            com.marrow.hostcore.HostCallCodec.encodeChunkBlockEntitiesPage(-1, -2, keys.clone(), sids, 6, 6L, 10, out, out.length),
            "BE offset == count");
        checkEq(4,
            com.marrow.hostcore.HostCallCodec.encodeChunkBlockEntitiesPage(-1, -2, keys.clone(), sids, 6, 0xFFFF_FFFFL, 10, out, out.length),
            "BE offset == u32.MAX");
        checkEq(4,
            com.marrow.hostcore.HostCallCodec.encodeChunkBlockEntitiesPage(-1, -2, keys.clone(), sids, 6, 0L, 0, out, out.length),
            "BE maxOut == 0");

        // Clamps to BLOCK_ENTITIES_MAX_BATCH even when caller buffer and maxOut are larger.
        int bigN = com.marrow.hostcore.HostCallCodec.BLOCK_ENTITIES_MAX_BATCH + 1;
        long[] bigKeys = new long[bigN];
        int[] bigSids = new int[bigN];
        for (int i = 0; i < bigN; i++) {
            int y = i >> 8;
            int z = (i >> 4) & 15;
            int x = i & 15;
            bigKeys[i] = com.marrow.hostcore.HostCallCodec.packChunkBlockEntitySortKey(x, y, z, i);
            bigSids[i] = 100 + i;
        }
        byte[] bigOut = new byte[4 + bigN * 16];
        int bw = com.marrow.hostcore.HostCallCodec.encodeChunkBlockEntitiesPage(
            0, 0, bigKeys, bigSids, bigN, 0L, Integer.MAX_VALUE, bigOut, bigOut.length);
        checkEq(4 + com.marrow.hostcore.HostCallCodec.BLOCK_ENTITIES_MAX_BATCH * 16, bw, "BE max batch clamped len");
        checkEq(com.marrow.hostcore.HostCallCodec.BLOCK_ENTITIES_MAX_BATCH,
            com.marrow.hostcore.HostCallCodec.getLe32(bigOut, 0), "BE max batch clamped count");
        int bw2 = com.marrow.hostcore.HostCallCodec.encodeChunkBlockEntitiesPage(
            0, 0, bigKeys, bigSids, bigN, com.marrow.hostcore.HostCallCodec.BLOCK_ENTITIES_MAX_BATCH,
            16, out, out.length);
        checkEq(20, bw2, "BE tail page len");
        checkEq(1, com.marrow.hostcore.HostCallCodec.getLe32(out, 0), "BE tail page count");
        checkEq(100 + com.marrow.hostcore.HostCallCodec.BLOCK_ENTITIES_MAX_BATCH,
            com.marrow.hostcore.HostCallCodec.getLe32(out, 16), "BE tail page sid");
    }

    private static void testChunkBlockEntitiesBootstrapped() {
        net.minecraft.core.BlockPos pChest = new net.minecraft.core.BlockPos(-15, 64, -30);
        net.minecraft.core.BlockPos pFurnace = new net.minecraft.core.BlockPos(-2, -10, -18);
        net.minecraft.core.BlockPos pRemoved = new net.minecraft.core.BlockPos(-8, 20, -24);
        net.minecraft.core.BlockPos pPendingOk = new net.minecraft.core.BlockPos(-1, 64, -30);
        net.minecraft.core.BlockPos pPendingStale = new net.minecraft.core.BlockPos(-3, 64, -30);
        net.minecraft.core.BlockPos pOutside = new net.minecraft.core.BlockPos(0, 64, -30);

        BlockState chestSt = Blocks.CHEST.defaultBlockState();
        BlockState furnaceSt = Blocks.FURNACE.defaultBlockState();
        BlockState barrelSt = Blocks.BARREL.defaultBlockState();
        BlockState stoneSt = Blocks.STONE.defaultBlockState();

        net.minecraft.world.level.block.entity.ChestBlockEntity chestBe =
            new net.minecraft.world.level.block.entity.ChestBlockEntity(pChest, chestSt);
        net.minecraft.world.level.block.entity.FurnaceBlockEntity furnaceBe =
            new net.minecraft.world.level.block.entity.FurnaceBlockEntity(pFurnace, furnaceSt);
        net.minecraft.world.level.block.entity.ChestBlockEntity removedBe =
            new net.minecraft.world.level.block.entity.ChestBlockEntity(pRemoved, chestSt);
        removedBe.setRemoved();
        net.minecraft.world.level.block.entity.ChestBlockEntity outsideBe =
            new net.minecraft.world.level.block.entity.ChestBlockEntity(pOutside, chestSt);

        Map<net.minecraft.core.BlockPos, net.minecraft.world.level.block.entity.BlockEntity> bes = new HashMap<>();
        bes.put(pChest, chestBe);
        bes.put(pFurnace, furnaceBe);
        bes.put(pRemoved, removedBe);
        bes.put(pOutside, outsideBe);

        java.util.Set<net.minecraft.core.BlockPos> allPos = new java.util.HashSet<>(bes.keySet());
        allPos.add(pPendingOk);
        allPos.add(pPendingStale);

        Map<net.minecraft.core.BlockPos, BlockState> states = new HashMap<>();
        states.put(pChest, chestSt);
        states.put(pFurnace, furnaceSt);
        states.put(pRemoved, chestSt);
        states.put(pPendingOk, barrelSt);
        states.put(pPendingStale, stoneSt);
        states.put(pOutside, chestSt);

        byte[] out = new byte[128];
        int w = Mc264PortBeOps.encodeBlockEntitiesFromMaps(
            -1, -2, allPos, bes, states::get, 0L, 16, out, out.length);
        checkEq(4 + 3 * 16, w, "boot BE len (furnace, chest, pending barrel)");
        checkEq(3, com.marrow.hostcore.HostCallCodec.getLe32(out, 0), "boot BE count");
        // Strictly read-only: neither removed nor pending entries were mutated.
        checkEq(4, bes.size(), "boot BE map not mutated");
        checkEq(6, allPos.size(), "boot BE pos set not mutated");

        checkEq(-2, com.marrow.hostcore.HostCallCodec.getLe32(out, 4), "boot BE[0].x (furnace)");
        checkEq(-10, com.marrow.hostcore.HostCallCodec.getLe32(out, 8), "boot BE[0].y");
        checkEq(Block.getId(furnaceSt), com.marrow.hostcore.HostCallCodec.getLe32(out, 16), "boot BE[0].sid");
        checkEq(-15, com.marrow.hostcore.HostCallCodec.getLe32(out, 20), "boot BE[1].x (chest)");
        checkEq(Block.getId(chestSt), com.marrow.hostcore.HostCallCodec.getLe32(out, 32), "boot BE[1].sid");
        checkEq(-1, com.marrow.hostcore.HostCallCodec.getLe32(out, 36), "boot BE[2].x (pending barrel)");
        checkEq(Block.getId(barrelSt), com.marrow.hostcore.HostCallCodec.getLe32(out, 48), "boot BE[2].sid");

        // Offset past filtered live count (3) but < allPos.size() (6) returns 0.
        checkEq(4, Mc264PortBeOps.encodeBlockEntitiesFromMaps(
            -1, -2, allPos, bes, states::get, 3L, 16, out, out.length), "boot BE offset past live count");
        checkEq(0, com.marrow.hostcore.HostCallCodec.getLe32(out, 0), "boot BE offset past live count == 0");
    }

    private static net.minecraft.world.Container stubContainer(String label) {
        return (net.minecraft.world.Container) java.lang.reflect.Proxy.newProxyInstance(
            Mc264WorldOpsTest.class.getClassLoader(),
            new Class<?>[] { net.minecraft.world.Container.class },
            (proxy, method, args) -> switch (method.getName()) {
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                case "toString" -> label;
                default -> throw new AssertionError("Unexpected Container call during in-use check: " + method.getName());
            }
        );
    }

    private static void testContainerInUsePure() {
        int prior = com.marrow.hostcore.HostCallCodec.CONTAINER_FLAG_HAS_LOOT_TABLE
            | com.marrow.hostcore.HostCallCodec.CONTAINER_FLAG_LOCKED
            | com.marrow.hostcore.HostCallCodec.CONTAINER_FLAG_CAN_OPEN
            | com.marrow.hostcore.HostCallCodec.CONTAINER_FLAG_IS_DOUBLE
            | com.marrow.hostcore.HostCallCodec.CONTAINER_FLAG_IS_SIDED;
        checkEq(0x1F, prior, "prior CONTAINER_FLAG_* mask == 0x1F");
        checkEq(1 << 5, com.marrow.hostcore.HostCallCodec.CONTAINER_FLAG_IN_USE, "CONTAINER_FLAG_IN_USE == 1 << 5");
        checkEq(0, prior & com.marrow.hostcore.HostCallCodec.CONTAINER_FLAG_IN_USE, "CONTAINER_FLAG_IN_USE disjoint");

        // HC_CONTAINER_INFO fails closed on bad arg, small out buffer, and null adapter (no server thread).
        int op = com.marrow.hostcore.HostCallCodec.HC_CONTAINER_INFO;
        byte[] req = new byte[20];
        byte[] out = new byte[32];
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 19, out, out.length), "CI short inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 20, out, 15), "CI outCap < 16");
        out[0] = 1;
        checkEq(1, Mc264PortBeOps.handleHostCall(null, op, req, 20, out, out.length), "CI null adapter len");
        checkEq(0, out[0], "CI null adapter absent");

        // Pure identity and CompoundContainer matching without invoking getItem/getContainerSize.
        net.minecraft.world.Container a = stubContainer("A");
        net.minecraft.world.Container b = stubContainer("B");
        net.minecraft.world.Container c = stubContainer("C");
        net.minecraft.world.CompoundContainer openAb = new net.minecraft.world.CompoundContainer(a, b);
        net.minecraft.world.CompoundContainer queryAb = new net.minecraft.world.CompoundContainer(a, b);
        net.minecraft.world.CompoundContainer openBc = new net.minecraft.world.CompoundContainer(b, c);

        check(!Mc264PortBeOps.containerMatches(null, a, a, null), "null slotContainer");
        check(!Mc264PortBeOps.containerMatches(a, null, null, null), "all-null targets");
        check(Mc264PortBeOps.containerMatches(a, a, a, null), "single exact match");
        check(!Mc264PortBeOps.containerMatches(c, a, a, null), "single mismatch");
        // Distinct CompoundContainer instances for the same double chest (ChestBlock.getContainer allocates fresh).
        check(Mc264PortBeOps.containerMatches(openAb, queryAb, a, b), "double open matches query on half A");
        check(Mc264PortBeOps.containerMatches(openAb, queryAb, b, a), "double open matches query on half B");
        check(Mc264PortBeOps.containerMatches(openAb, a, a, null), "double open matches unloaded-partner half A");
        check(Mc264PortBeOps.containerMatches(openAb, b, b, null), "double open matches unloaded-partner half B");
        check(!Mc264PortBeOps.containerMatches(openAb, c, c, null), "double open ignores unrelated chest C");
        // Single-half menu still open after pairing into a double chest.
        check(Mc264PortBeOps.containerMatches(a, queryAb, a, b), "single A open matches double query on A");
        check(Mc264PortBeOps.containerMatches(a, queryAb, b, a), "single A open matches double query on B");
        check(Mc264PortBeOps.containerMatches(b, queryAb, null, null), "target CompoundContainer contains slot B");
        check(!Mc264PortBeOps.containerMatches(c, queryAb, null, null), "target CompoundContainer excludes C");
        // Overlapping CompoundContainer sharing partner half B.
        check(Mc264PortBeOps.containerMatches(openBc, queryAb, a, b), "overlapping CompoundContainer matches partner B");

        // Null/empty level, player list, and menu guards.
        check(!Mc264PortBeOps.isContainerInUse((net.minecraft.server.level.ServerLevel) null, a, a, null), "null ServerLevel");
        check(!Mc264PortBeOps.isContainerInUse((List<net.minecraft.server.level.ServerPlayer>) null, a, a, null), "null players");
        check(!Mc264PortBeOps.isContainerInUse(List.of(), a, a, null), "empty players");
        check(!Mc264PortBeOps.menuUsesContainer(null, a, a, null), "null menu");
    }

    private static final class ContainerInUseBootstrapChecks {
        private ContainerInUseBootstrapChecks() {}

        private static Object getUnsafe() throws Exception {
            java.lang.reflect.Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            return uf.get(null);
        }

        private static <T> T alloc(Object unsafe, Class<T> cls) throws Exception {
            java.lang.reflect.Method m = unsafe.getClass().getMethod("allocateInstance", Class.class);
            return cls.cast(m.invoke(unsafe, cls));
        }

        private static void setField(Object target, Class<?> owner, String name, Object val) throws Exception {
            java.lang.reflect.Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, val);
        }

        @SuppressWarnings("unchecked")
        private static net.minecraft.network.syncher.EntityDataAccessor<Float> healthAccessor() throws Exception {
            java.lang.reflect.Field f = net.minecraft.world.entity.LivingEntity.class.getDeclaredField("DATA_HEALTH_ID");
            f.setAccessible(true);
            return (net.minecraft.network.syncher.EntityDataAccessor<Float>) f.get(null);
        }

        private static net.minecraft.server.level.ServerPlayer newTestPlayer(
            Object unsafe,
            net.minecraft.server.level.ServerLevel level,
            int id,
            net.minecraft.network.syncher.EntityDataAccessor<Float> healthKey
        ) throws Exception {
            net.minecraft.server.level.ServerPlayer sp = alloc(unsafe, net.minecraft.server.level.ServerPlayer.class);
            setField(sp, net.minecraft.world.entity.Entity.class, "id", id);
            setField(sp, net.minecraft.world.entity.Entity.class, "type", net.minecraft.world.entity.EntityTypes.PLAYER);
            setField(sp, net.minecraft.world.entity.Entity.class, "level", level);
            setField(sp, net.minecraft.world.entity.Entity.class, "blockPosition", new net.minecraft.core.BlockPos(0, 64, 0));
            net.minecraft.network.syncher.SynchedEntityData.Builder sb =
                new net.minecraft.network.syncher.SynchedEntityData.Builder(sp);
            sb.define(healthKey, 20.0f);
            java.lang.reflect.Field itemsField =
                net.minecraft.network.syncher.SynchedEntityData.Builder.class.getDeclaredField("itemsById");
            itemsField.setAccessible(true);
            Object itemsById = itemsField.get(sb);
            java.lang.reflect.Constructor<net.minecraft.network.syncher.SynchedEntityData> ctor =
                net.minecraft.network.syncher.SynchedEntityData.class.getDeclaredConstructor(
                    net.minecraft.network.syncher.SyncedDataHolder.class, itemsById.getClass());
            ctor.setAccessible(true);
            net.minecraft.network.syncher.SynchedEntityData data = ctor.newInstance(sp, itemsById);
            setField(sp, net.minecraft.world.entity.Entity.class, "entityData", data);
            net.minecraft.world.entity.EntityEquipment eq = new net.minecraft.world.entity.player.PlayerEquipment(sp);
            net.minecraft.world.entity.player.Inventory inv = new net.minecraft.world.entity.player.Inventory(sp, eq);
            setField(sp, net.minecraft.world.entity.LivingEntity.class, "equipment", eq);
            setField(sp, net.minecraft.world.entity.LivingEntity.class, "useItem", net.minecraft.world.item.ItemStack.EMPTY);
            setField(sp, net.minecraft.world.entity.player.Player.class, "inventory", inv);
            setField(sp, net.minecraft.world.entity.player.Player.class, "abilities", new net.minecraft.world.entity.player.Abilities());
            net.minecraft.world.inventory.InventoryMenu invMenu =
                new net.minecraft.world.inventory.InventoryMenu(inv, false, sp);
            setField(sp, net.minecraft.world.entity.player.Player.class, "inventoryMenu", invMenu);
            sp.containerMenu = invMenu;
            net.minecraft.server.level.ServerPlayerGameMode gm = new net.minecraft.server.level.ServerPlayerGameMode(sp);
            setField(sp, net.minecraft.server.level.ServerPlayer.class, "gameMode", gm);
            return sp;
        }

        private static net.minecraft.world.inventory.AbstractContainerMenu slotMenu(
            net.minecraft.world.entity.player.Inventory inv,
            net.minecraft.world.Container container,
            net.minecraft.world.inventory.Slot.Section section
        ) {
            return new net.minecraft.world.inventory.AbstractContainerMenu(null, 99) {
                {
                    addSlot(new net.minecraft.world.inventory.Slot(container, 0, 0, 0, section));
                    addSlot(new net.minecraft.world.inventory.Slot(
                        inv, 0, 0, 18, net.minecraft.world.inventory.Slot.Section.INVENTORY));
                }

                @Override
                public net.minecraft.world.item.ItemStack quickMoveStack(
                    net.minecraft.world.entity.player.Player player, int index) {
                    return net.minecraft.world.item.ItemStack.EMPTY;
                }

                @Override
                public boolean stillValid(net.minecraft.world.entity.player.Player player) {
                    return true;
                }
            };
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] ContainerInUseBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            Object unsafe = getUnsafe();
            net.minecraft.network.syncher.EntityDataAccessor<Float> healthKey = healthAccessor();

            net.minecraft.server.level.ServerLevel overworld = alloc(unsafe, net.minecraft.server.level.ServerLevel.class);
            List<net.minecraft.server.level.ServerPlayer> owPlayers = new ArrayList<>();
            setField(overworld, net.minecraft.server.level.ServerLevel.class, "players", owPlayers);

            net.minecraft.server.level.ServerLevel nether = alloc(unsafe, net.minecraft.server.level.ServerLevel.class);
            List<net.minecraft.server.level.ServerPlayer> netherPlayers = new ArrayList<>();
            setField(nether, net.minecraft.server.level.ServerLevel.class, "players", netherPlayers);

            net.minecraft.server.level.ServerPlayer p1 = newTestPlayer(unsafe, overworld, 101, healthKey);
            net.minecraft.server.level.ServerPlayer p2 = newTestPlayer(unsafe, overworld, 102, healthKey);
            owPlayers.add(null);
            owPlayers.add(p1);
            owPlayers.add(p2);

            net.minecraft.core.BlockPos posA = new net.minecraft.core.BlockPos(0, 64, 0);
            net.minecraft.core.BlockPos posB = new net.minecraft.core.BlockPos(1, 64, 0);
            net.minecraft.core.BlockPos posC = new net.minecraft.core.BlockPos(2, 64, 0);
            net.minecraft.world.level.block.entity.ChestBlockEntity chestA =
                new net.minecraft.world.level.block.entity.ChestBlockEntity(posA, Blocks.CHEST.defaultBlockState());
            net.minecraft.world.level.block.entity.ChestBlockEntity chestB =
                new net.minecraft.world.level.block.entity.ChestBlockEntity(posB, Blocks.CHEST.defaultBlockState());
            net.minecraft.world.level.block.entity.ChestBlockEntity chestC =
                new net.minecraft.world.level.block.entity.ChestBlockEntity(posC, Blocks.CHEST.defaultBlockState());
            net.minecraft.world.level.block.entity.BarrelBlockEntity barrel =
                new net.minecraft.world.level.block.entity.BarrelBlockEntity(posC, Blocks.BARREL.defaultBlockState());
            net.minecraft.world.level.block.entity.HopperBlockEntity hopper =
                new net.minecraft.world.level.block.entity.HopperBlockEntity(posC, Blocks.HOPPER.defaultBlockState());
            net.minecraft.world.level.block.entity.DispenserBlockEntity dispenser =
                new net.minecraft.world.level.block.entity.DispenserBlockEntity(posC, Blocks.DISPENSER.defaultBlockState());
            net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity shulker =
                new net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity(null, posC, Blocks.SHULKER_BOX.defaultBlockState());
            net.minecraft.world.level.block.entity.FurnaceBlockEntity furnace =
                new net.minecraft.world.level.block.entity.FurnaceBlockEntity(posC, Blocks.FURNACE.defaultBlockState());
            net.minecraft.world.level.block.entity.BrewingStandBlockEntity brewing =
                new net.minecraft.world.level.block.entity.BrewingStandBlockEntity(posC, Blocks.BREWING_STAND.defaultBlockState());
            net.minecraft.world.level.block.entity.CrafterBlockEntity crafter =
                new net.minecraft.world.level.block.entity.CrafterBlockEntity(posC, Blocks.CRAFTER.defaultBlockState());

            // Construct real vanilla menus while gameMode is SPECTATOR so startOpen skips level sound/tick calls
            // on these detached BlockEntities, then switch back to SURVIVAL before checking isContainerInUse.
            setField(p1.gameMode, net.minecraft.server.level.ServerPlayerGameMode.class,
                "gameModeForPlayer", net.minecraft.world.level.GameType.SPECTATOR);
            net.minecraft.world.inventory.AbstractContainerMenu singleChestMenu =
                net.minecraft.world.inventory.ChestMenu.threeRows(1, p1.getInventory(), chestA);
            net.minecraft.world.inventory.AbstractContainerMenu doubleChestMenu =
                net.minecraft.world.inventory.ChestMenu.sixRows(
                    2, p1.getInventory(), new net.minecraft.world.CompoundContainer(chestA, chestB));
            net.minecraft.world.inventory.AbstractContainerMenu barrelMenu =
                net.minecraft.world.inventory.ChestMenu.threeRows(3, p1.getInventory(), barrel);
            net.minecraft.world.inventory.AbstractContainerMenu hopperMenu =
                new net.minecraft.world.inventory.HopperMenu(4, p1.getInventory(), hopper);
            net.minecraft.world.inventory.AbstractContainerMenu dispenserMenu =
                new net.minecraft.world.inventory.DispenserMenu(5, p1.getInventory(), dispenser);
            net.minecraft.world.inventory.AbstractContainerMenu shulkerMenu =
                new net.minecraft.world.inventory.ShulkerBoxMenu(6, p1.getInventory(), shulker);
            net.minecraft.world.inventory.AbstractContainerMenu furnaceMenu =
                slotMenu(p1.getInventory(), furnace, net.minecraft.world.inventory.Slot.Section.INPUT);
            net.minecraft.world.inventory.AbstractContainerMenu brewingMenu =
                slotMenu(p1.getInventory(), brewing, net.minecraft.world.inventory.Slot.Section.CONTAINER);
            net.minecraft.world.inventory.AbstractContainerMenu crafterMenu =
                slotMenu(p1.getInventory(), crafter, net.minecraft.world.inventory.Slot.Section.INPUT);
            setField(p1.gameMode, net.minecraft.server.level.ServerPlayerGameMode.class,
                "gameModeForPlayer", net.minecraft.world.level.GameType.SURVIVAL);

            // Only inventoryMenu or null containerMenu open -> not in use.
            check(!Mc264PortBeOps.isContainerInUse(overworld, chestA, chestA, null), "inventoryMenu not in use");
            p1.containerMenu = null;
            check(!Mc264PortBeOps.isContainerInUse(overworld, chestA, chestA, null), "null containerMenu not in use");

            // Single chest open -> matches chestA, not chestC, and not another dimension.
            p1.containerMenu = singleChestMenu;
            check(Mc264PortBeOps.isContainerInUse(overworld, chestA, chestA, null), "single chest in use");
            check(!Mc264PortBeOps.isContainerInUse(overworld, chestC, chestC, null), "other chest not in use");
            check(!Mc264PortBeOps.isContainerInUse(nether, chestA, chestA, null), "other dim not in use");

            // Single-half menu open while querying newly paired double chest (either half).
            net.minecraft.world.CompoundContainer freshAb = new net.minecraft.world.CompoundContainer(chestA, chestB);
            check(Mc264PortBeOps.isContainerInUse(overworld, freshAb, chestA, chestB), "single A marks double A");
            check(Mc264PortBeOps.isContainerInUse(overworld, freshAb, chestB, chestA), "single A marks double B");

            // Double chest menu open -> marks both halves with a freshly allocated CompoundContainer.
            p1.containerMenu = doubleChestMenu;
            check(Mc264PortBeOps.isContainerInUse(overworld, freshAb, chestA, chestB), "double marks half A");
            check(Mc264PortBeOps.isContainerInUse(overworld, freshAb, chestB, chestA), "double marks half B");
            check(Mc264PortBeOps.isContainerInUse(overworld, chestB, chestB, null), "double marks single fallback B");
            check(!Mc264PortBeOps.isContainerInUse(overworld, chestC, chestC, null), "double ignores chest C");

            // Disconnected, removed, and dead players are skipped; a second live player still marks it in use.
            setField(p1, net.minecraft.server.level.ServerPlayer.class, "disconnected", true);
            check(!Mc264PortBeOps.isContainerInUse(overworld, freshAb, chestA, chestB), "disconnected skipped");
            p2.containerMenu = doubleChestMenu;
            check(Mc264PortBeOps.isContainerInUse(overworld, freshAb, chestA, chestB), "second live player matches");
            p2.containerMenu = p2.inventoryMenu;
            setField(p1, net.minecraft.server.level.ServerPlayer.class, "disconnected", false);

            setField(p1, net.minecraft.world.entity.Entity.class, "removalReason",
                net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
            check(!Mc264PortBeOps.isContainerInUse(overworld, freshAb, chestA, chestB), "removed skipped");
            setField(p1, net.minecraft.world.entity.Entity.class, "removalReason", null);

            p1.getEntityData().set(healthKey, 0.0f);
            check(!p1.isAlive(), "test player is dead at 0 HP");
            check(!Mc264PortBeOps.isContainerInUse(overworld, freshAb, chestA, chestB), "dead skipped");
            p1.getEntityData().set(healthKey, 20.0f);
            check(Mc264PortBeOps.isContainerInUse(overworld, freshAb, chestA, chestB), "alive again matches");

            // Other vanilla container types (including WorldlyContainer and containers without opener counts).
            net.minecraft.world.Container[] containers = { barrel, hopper, dispenser, shulker, furnace, brewing, crafter };
            net.minecraft.world.inventory.AbstractContainerMenu[] menus = {
                barrelMenu, hopperMenu, dispenserMenu, shulkerMenu, furnaceMenu, brewingMenu, crafterMenu
            };
            String[] names = { "barrel", "hopper", "dispenser", "shulker", "furnace", "brewing", "crafter" };
            for (int i = 0; i < containers.length; i++) {
                p1.containerMenu = menus[i];
                check(Mc264PortBeOps.isContainerInUse(overworld, containers[i], containers[i], null),
                    names[i] + " in use");
                check(!Mc264PortBeOps.isContainerInUse(overworld, chestA, chestA, null),
                    names[i] + " does not mark chestA");
            }
            p1.containerMenu = p1.inventoryMenu;
            check(!Mc264PortBeOps.isContainerInUse(overworld, crafter, crafter, null), "closed crafter not in use");
        }
    }

    private static String decodeContainerNameReply(byte[] out, int written, String label) {
        check(written >= 1, label + ": written >= 1");
        if (out[0] == 0) {
            checkEq(1, written, label + ": absent reply len == 1");
            return null;
        }
        checkEq(1, out[0] & 0xFF, label + ": present tag == 1");
        check(written >= 5, label + ": present written >= 5");
        int len = com.marrow.hostcore.HostCallCodec.getLe32(out, 1);
        checkEq(5 + len, written, label + ": exact 5 + len framing");
        check(len >= 0 && len <= com.marrow.hostcore.HostCallCodec.CONTAINER_NAME_MAX_BYTES,
            label + ": len within cap");
        return new String(out, 5, len, StandardCharsets.UTF_8);
    }

    private static void testContainerNamePure() {
        final int op = com.marrow.hostcore.HostCallCodec.HC_CONTAINER_NAME;
        final int cap = com.marrow.hostcore.HostCallCodec.CONTAINER_NAME_MAX_BYTES;
        checkEq(175, op, "HC_CONTAINER_NAME == 175");
        check(com.marrow.hostcore.HostCallCodec.isHostCallOp(op), "HC_CONTAINER_NAME in HostCallCodec range");
        checkEq(16, com.marrow.hostcore.HostCallCodec.CONTAINER_NAME_REQ_WIRE_BYTES, "CN req wire bytes == 16");
        checkEq(512, cap, "CN max bytes == 512");

        byte[] req = new byte[16];
        byte[] out = new byte[5 + cap];
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, null, 16, out, out.length), "CN null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, null, out.length), "CN null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 15, out, out.length), "CN short inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[17], 17, out, out.length), "CN long inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[8], 16, out, out.length), "CN short in backing");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, out, 0), "CN outCap == 0");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, new byte[4], 16), "CN short out backing");
        out[0] = 9;
        checkEq(1, Mc264PortBeOps.handleHostCall(null, op, req, 16, out, out.length), "CN null adapter len");
        checkEq(0, out[0], "CN null adapter absent");

        check(Mc264PortBeOps.singleContainerCustomName(null) == null, "CN single null");
        check(Mc264PortBeOps.resolveContainerCustomName(null, null) == null,
            "CN resolve null level");
        check(Mc264PortBeOps.CHEST_CUSTOM_NAME_COMBINER.acceptNone() == null, "CN combiner acceptNone");
        check(Mc264PortBeOps.CHEST_CUSTOM_NAME_COMBINER.acceptSingle(null) == null, "CN combiner acceptSingle null");
        check(Mc264PortBeOps.CHEST_CUSTOM_NAME_COMBINER.acceptDouble(null, null) == null,
            "CN combiner acceptDouble nulls");

        // encodeContainerName: null, empty, plain, styled, exact fit, too small, and UTF-8 boundary caps.
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeContainerName(null, null, 1), "CN encode null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeContainerName(null, out, 0), "CN encode outCap 0");
        check(decodeContainerNameReply(out, Mc264PortBeOps.encodeContainerName(null, out, 1), "CN absent") == null,
            "CN encode null -> absent");

        net.minecraft.network.chat.Component empty = net.minecraft.network.chat.Component.empty();
        check("".equals(decodeContainerNameReply(out, Mc264PortBeOps.encodeContainerName(empty, out, 5), "CN empty")),
            "CN encode empty -> Some(\"\")");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeContainerName(empty, out, 4), "CN encode empty outCap 4");

        net.minecraft.network.chat.Component ores = net.minecraft.network.chat.Component.literal("Ores");
        out[0] = 0x55;
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeContainerName(ores, out, 8), "CN encode Ores outCap 8");
        checkEq(0x55, out[0] & 0xFF, "CN encode too-small leaves out untouched");
        check("Ores".equals(decodeContainerNameReply(out, Mc264PortBeOps.encodeContainerName(ores, out, 9), "CN Ores")),
            "CN encode Ores exact fit");

        net.minecraft.network.chat.Component styled = net.minecraft.network.chat.Component.literal("Rare ")
            .withStyle(net.minecraft.ChatFormatting.GOLD, net.minecraft.ChatFormatting.BOLD)
            .append(net.minecraft.network.chat.Component.literal("Ores")
                .withStyle(net.minecraft.ChatFormatting.AQUA));
        check("Rare Ores".equals(decodeContainerNameReply(
            out, Mc264PortBeOps.encodeContainerName(styled, out, out.length), "CN styled")),
            "CN encode styled flattens to plain text");

        String ascii600 = "a".repeat(600);
        check("a".repeat(512).equals(decodeContainerNameReply(out,
            Mc264PortBeOps.encodeContainerName(net.minecraft.network.chat.Component.literal(ascii600), out, out.length),
            "CN ascii600")), "CN ascii truncated to 512");
        String twoSplit = "a".repeat(511) + "\u00E9";
        check("a".repeat(511).equals(decodeContainerNameReply(out,
            Mc264PortBeOps.encodeContainerName(net.minecraft.network.chat.Component.literal(twoSplit), out, out.length),
            "CN 2b split")), "CN 2-byte split drops char");
        String twoFit = "a".repeat(510) + "\u00E9";
        check(twoFit.equals(decodeContainerNameReply(out,
            Mc264PortBeOps.encodeContainerName(net.minecraft.network.chat.Component.literal(twoFit), out, out.length),
            "CN 2b fit")), "CN 2-byte exact fit");
        String threeSplit = "a".repeat(510) + "\u4E2D";
        check("a".repeat(510).equals(decodeContainerNameReply(out,
            Mc264PortBeOps.encodeContainerName(net.minecraft.network.chat.Component.literal(threeSplit), out, out.length),
            "CN 3b split")), "CN 3-byte split drops char");
        String threeFit = "a".repeat(509) + "\u4E2D";
        check(threeFit.equals(decodeContainerNameReply(out,
            Mc264PortBeOps.encodeContainerName(net.minecraft.network.chat.Component.literal(threeFit), out, out.length),
            "CN 3b fit")), "CN 3-byte exact fit");
        String emoji = "\uD83D\uDE00";
        for (int prefix : new int[] { 509, 510, 511 }) {
            String s = "a".repeat(prefix) + emoji;
            check("a".repeat(prefix).equals(decodeContainerNameReply(out,
                Mc264PortBeOps.encodeContainerName(net.minecraft.network.chat.Component.literal(s), out, out.length),
                "CN 4b split " + prefix)), "CN 4-byte split drops emoji at " + prefix);
        }
        String fourFit = "a".repeat(508) + emoji;
        check(fourFit.equals(decodeContainerNameReply(out,
            Mc264PortBeOps.encodeContainerName(net.minecraft.network.chat.Component.literal(fourFit), out, out.length),
            "CN 4b fit")), "CN 4-byte exact fit");
    }

    private static final class ContainerNameBootstrapChecks {
        private ContainerNameBootstrapChecks() {}

        private static void setCustomName(
            net.minecraft.world.level.block.entity.BlockEntity be,
            net.minecraft.network.chat.Component name
        ) {
            net.minecraft.core.component.DataComponentPatch.Builder b =
                net.minecraft.core.component.DataComponentPatch.builder();
            if (name != null) {
                b.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, name);
            }
            be.applyComponents(net.minecraft.core.component.DataComponentMap.EMPTY, b.build());
        }

        private static net.minecraft.world.level.LevelAccessor mapLevel(
            java.util.Map<net.minecraft.core.BlockPos, net.minecraft.world.level.block.state.BlockState> states,
            java.util.Map<net.minecraft.core.BlockPos, net.minecraft.world.level.block.entity.BlockEntity> bes
        ) {
            return (net.minecraft.world.level.LevelAccessor) java.lang.reflect.Proxy.newProxyInstance(
                Mc264WorldOpsTest.class.getClassLoader(),
                new Class<?>[] { net.minecraft.world.level.LevelAccessor.class },
                (proxy, method, args) -> {
                    String m = method.getName();
                    if ("getBlockState".equals(m) && args != null && args.length == 1) {
                        return states.getOrDefault(args[0], Blocks.AIR.defaultBlockState());
                    }
                    if ("getBlockEntity".equals(m) && args != null && args.length == 1) {
                        return bes.get(args[0]);
                    }
                    throw new UnsupportedOperationException("unexpected LevelAccessor call: " + m);
                }
            );
        }

        @SuppressWarnings("unchecked")
        private static net.minecraft.world.level.block.DoubleBlockCombiner.Combiner<
            net.minecraft.world.level.block.entity.ChestBlockEntity,
            java.util.Optional<net.minecraft.world.MenuProvider>
        > vanillaMenuCombiner() throws Exception {
            java.lang.reflect.Field f = net.minecraft.world.level.block.ChestBlock.class
                .getDeclaredField("MENU_PROVIDER_COMBINER");
            f.setAccessible(true);
            return (net.minecraft.world.level.block.DoubleBlockCombiner.Combiner<
                net.minecraft.world.level.block.entity.ChestBlockEntity,
                java.util.Optional<net.minecraft.world.MenuProvider>
            >) f.get(null);
        }

        private static net.minecraft.network.chat.Component combineChestName(
            net.minecraft.world.level.block.ChestBlock chestBlock,
            net.minecraft.world.level.block.state.BlockState state,
            net.minecraft.world.level.LevelAccessor level,
            net.minecraft.core.BlockPos pos
        ) {
            return net.minecraft.world.level.block.DoubleBlockCombiner.combineWithNeigbour(
                chestBlock.blockEntityType(),
                net.minecraft.world.level.block.ChestBlock::getBlockType,
                net.minecraft.world.level.block.ChestBlock::getConnectedDirection,
                net.minecraft.world.level.block.ChestBlock.FACING,
                state,
                level,
                pos,
                (lvl, p) -> false
            ).apply(Mc264PortBeOps.CHEST_CUSTOM_NAME_COMBINER);
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] ContainerNameBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(0, 64, 0);
            net.minecraft.world.level.block.Block copperBlock = Blocks.COPPER_CHEST.asList().get(0);
            check(copperBlock instanceof net.minecraft.world.level.block.ChestBlock, "copper chest is ChestBlock");
            net.minecraft.world.level.block.entity.BlockEntity copperBe =
                ((net.minecraft.world.level.block.ChestBlock) copperBlock)
                    .newBlockEntity(pos, copperBlock.defaultBlockState());

            // All vanilla BaseContainerBlockEntity types: unnamed -> null, named -> plain custom name.
            net.minecraft.world.level.block.entity.BlockEntity[] namedContainers = {
                new net.minecraft.world.level.block.entity.ChestBlockEntity(pos, Blocks.CHEST.defaultBlockState()),
                new net.minecraft.world.level.block.entity.TrappedChestBlockEntity(pos, Blocks.TRAPPED_CHEST.defaultBlockState()),
                copperBe,
                new net.minecraft.world.level.block.entity.BarrelBlockEntity(pos, Blocks.BARREL.defaultBlockState()),
                new net.minecraft.world.level.block.entity.HopperBlockEntity(pos, Blocks.HOPPER.defaultBlockState()),
                new net.minecraft.world.level.block.entity.FurnaceBlockEntity(pos, Blocks.FURNACE.defaultBlockState()),
                new net.minecraft.world.level.block.entity.BlastFurnaceBlockEntity(pos, Blocks.BLAST_FURNACE.defaultBlockState()),
                new net.minecraft.world.level.block.entity.SmokerBlockEntity(pos, Blocks.SMOKER.defaultBlockState()),
                new net.minecraft.world.level.block.entity.DispenserBlockEntity(pos, Blocks.DISPENSER.defaultBlockState()),
                new net.minecraft.world.level.block.entity.DropperBlockEntity(pos, Blocks.DROPPER.defaultBlockState()),
                new net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity(null, pos, Blocks.SHULKER_BOX.defaultBlockState()),
                new net.minecraft.world.level.block.entity.BrewingStandBlockEntity(pos, Blocks.BREWING_STAND.defaultBlockState()),
                new net.minecraft.world.level.block.entity.CrafterBlockEntity(pos, Blocks.CRAFTER.defaultBlockState()),
            };
            String[] labels = {
                "chest", "trapped_chest", "copper_chest", "barrel", "hopper", "furnace",
                "blast_furnace", "smoker", "dispenser", "dropper", "shulker_box", "brewing_stand", "crafter"
            };
            for (int i = 0; i < namedContainers.length; i++) {
                net.minecraft.world.level.block.entity.BlockEntity be = namedContainers[i];
                check(Mc264PortBeOps.singleContainerCustomName(be) == null, labels[i] + " unnamed -> null");
                String want = "Box:" + labels[i];
                setCustomName(be, net.minecraft.network.chat.Component.literal(want));
                net.minecraft.network.chat.Component got = Mc264PortBeOps.singleContainerCustomName(be);
                check(got != null && want.equals(got.getString()), labels[i] + " named -> " + want);
            }
            namedContainers[0].setRemoved();
            check(Mc264PortBeOps.singleContainerCustomName(namedContainers[0]) == null, "removed chest -> null");

            // Non-container Nameable block entities must return null even when named.
            net.minecraft.world.level.block.entity.BlockEntity[] nonContainers = {
                new net.minecraft.world.level.block.entity.BeaconBlockEntity(pos, Blocks.BEACON.defaultBlockState()),
                new net.minecraft.world.level.block.entity.EnchantingTableBlockEntity(pos, Blocks.ENCHANTING_TABLE.defaultBlockState()),
                new net.minecraft.world.level.block.entity.BannerBlockEntity(pos, Blocks.BANNER.asList().get(0).defaultBlockState()),
            };
            for (net.minecraft.world.level.block.entity.BlockEntity be : nonContainers) {
                setCustomName(be, net.minecraft.network.chat.Component.literal("NotAContainer"));
                check(Mc264PortBeOps.singleContainerCustomName(be) == null,
                    be.getClass().getSimpleName() + " excluded");
            }

            // Non-Nameable Container block entities must return null.
            net.minecraft.world.level.block.entity.BlockEntity[] unnamedContainers = {
                new net.minecraft.world.level.block.entity.ChiseledBookShelfBlockEntity(pos, Blocks.CHISELED_BOOKSHELF.defaultBlockState()),
                new net.minecraft.world.level.block.entity.DecoratedPotBlockEntity(pos, Blocks.DECORATED_POT.defaultBlockState()),
                new net.minecraft.world.level.block.entity.JukeboxBlockEntity(pos, Blocks.JUKEBOX.defaultBlockState()),
            };
            for (net.minecraft.world.level.block.entity.BlockEntity be : unnamedContainers) {
                check(Mc264PortBeOps.singleContainerCustomName(be) == null,
                    be.getClass().getSimpleName() + " -> null");
            }

            // Never reads items, unpacks loot tables, or serializes NBT.
            final boolean[] armed = { false };
            net.minecraft.world.level.block.entity.ChestBlockEntity guarded =
                new net.minecraft.world.level.block.entity.ChestBlockEntity(pos, Blocks.CHEST.defaultBlockState()) {
                    @Override
                    public net.minecraft.world.item.ItemStack getItem(int slot) {
                        if (armed[0]) throw new AssertionError("getItem must not be called");
                        return super.getItem(slot);
                    }

                    @Override
                    protected net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> getItems() {
                        if (armed[0]) throw new AssertionError("getItems must not be called");
                        return super.getItems();
                    }

                    @Override
                    public boolean isEmpty() {
                        if (armed[0]) throw new AssertionError("isEmpty must not be called");
                        return super.isEmpty();
                    }

                    @Override
                    public void unpackLootTable(net.minecraft.world.entity.player.Player player) {
                        if (armed[0]) throw new AssertionError("unpackLootTable must not be called");
                        super.unpackLootTable(player);
                    }

                    @Override
                    protected void saveAdditional(net.minecraft.world.level.storage.ValueOutput output) {
                        if (armed[0]) throw new AssertionError("saveAdditional must not be called");
                        super.saveAdditional(output);
                    }
                };
            setCustomName(guarded, net.minecraft.network.chat.Component.literal("Vault"));
            armed[0] = true;
            byte[] out = new byte[64];
            check("Vault".equals(decodeContainerNameReply(out,
                Mc264PortBeOps.encodeContainerName(Mc264PortBeOps.singleContainerCustomName(guarded), out, out.length),
                "CN guarded")), "CN guarded reads name without touching items");

            // Double-chest parity with vanilla ChestBlock.MENU_PROVIDER_COMBINER across chest, trapped, and copper.
            var vanilla = vanillaMenuCombiner();
            net.minecraft.world.level.block.ChestBlock[] chestBlocks = {
                (net.minecraft.world.level.block.ChestBlock) Blocks.CHEST,
                (net.minecraft.world.level.block.ChestBlock) Blocks.TRAPPED_CHEST,
                (net.minecraft.world.level.block.ChestBlock) copperBlock,
            };
            for (net.minecraft.world.level.block.ChestBlock cb : chestBlocks) {
                net.minecraft.world.level.block.state.BlockState rightState = cb.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.ChestBlock.FACING, net.minecraft.core.Direction.NORTH)
                    .setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                        net.minecraft.world.level.block.state.properties.ChestType.RIGHT);
                net.minecraft.core.BlockPos rightPos = new net.minecraft.core.BlockPos(10, 64, 10);
                net.minecraft.core.BlockPos leftPos =
                    rightPos.relative(net.minecraft.world.level.block.ChestBlock.getConnectedDirection(rightState));
                net.minecraft.world.level.block.state.BlockState leftState = cb.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.ChestBlock.FACING, net.minecraft.core.Direction.NORTH)
                    .setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                        net.minecraft.world.level.block.state.properties.ChestType.LEFT);
                check(net.minecraft.world.level.block.ChestBlock.getBlockType(rightState)
                    == net.minecraft.world.level.block.DoubleBlockCombiner.BlockType.FIRST, "RIGHT is FIRST");
                check(net.minecraft.world.level.block.ChestBlock.getBlockType(leftState)
                    == net.minecraft.world.level.block.DoubleBlockCombiner.BlockType.SECOND, "LEFT is SECOND");

                net.minecraft.world.level.block.entity.ChestBlockEntity rightBe =
                    (net.minecraft.world.level.block.entity.ChestBlockEntity) cb.newBlockEntity(rightPos, rightState);
                net.minecraft.world.level.block.entity.ChestBlockEntity leftBe =
                    (net.minecraft.world.level.block.entity.ChestBlockEntity) cb.newBlockEntity(leftPos, leftState);
                java.util.Map<net.minecraft.core.BlockPos, net.minecraft.world.level.block.state.BlockState> states =
                    new java.util.HashMap<>();
                java.util.Map<net.minecraft.core.BlockPos, net.minecraft.world.level.block.entity.BlockEntity> bes =
                    new java.util.HashMap<>();
                states.put(rightPos, rightState);
                states.put(leftPos, leftState);
                bes.put(rightPos, rightBe);
                bes.put(leftPos, leftBe);
                net.minecraft.world.level.LevelAccessor lvl = mapLevel(states, bes);

                String[][] cases = {
                    { null, null, null },
                    { "Ores", null, "Ores" },
                    { null, "Food", "Food" },
                    { "Ores", "Food", "Ores" },
                };
                for (String[] tc : cases) {
                    setCustomName(rightBe, tc[0] != null ? net.minecraft.network.chat.Component.literal(tc[0]) : null);
                    setCustomName(leftBe, tc[1] != null ? net.minecraft.network.chat.Component.literal(tc[1]) : null);
                    net.minecraft.network.chat.Component fromRight = combineChestName(cb, rightState, lvl, rightPos);
                    net.minecraft.network.chat.Component fromLeft = combineChestName(cb, leftState, lvl, leftPos);
                    if (tc[2] == null) {
                        check(fromRight == null && fromLeft == null,
                            cb.getClass().getSimpleName() + " unnamed double -> null (not Large Chest)");
                    } else {
                        String vTitle = vanilla.acceptDouble(rightBe, leftBe).orElseThrow().getDisplayName().getString();
                        check(tc[2].equals(vTitle), "vanilla title matches " + tc[2]);
                        check(fromRight != null && vTitle.equals(fromRight.getString()),
                            cb.getClass().getSimpleName() + " fromRight == " + vTitle);
                        check(fromLeft != null && vTitle.equals(fromLeft.getString()),
                            cb.getClass().getSimpleName() + " fromLeft == " + vTitle);
                    }
                }
            }

            // Mismatched chest + trapped chest do not combine.
            net.minecraft.world.level.block.ChestBlock plainCb =
                (net.minecraft.world.level.block.ChestBlock) Blocks.CHEST;
            net.minecraft.world.level.block.ChestBlock trapCb =
                (net.minecraft.world.level.block.ChestBlock) Blocks.TRAPPED_CHEST;
            net.minecraft.world.level.block.state.BlockState pState = plainCb.defaultBlockState()
                .setValue(net.minecraft.world.level.block.ChestBlock.FACING, net.minecraft.core.Direction.NORTH)
                .setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                    net.minecraft.world.level.block.state.properties.ChestType.LEFT);
            net.minecraft.core.BlockPos pPos = new net.minecraft.core.BlockPos(20, 64, 10);
            net.minecraft.core.BlockPos tPos =
                pPos.relative(net.minecraft.world.level.block.ChestBlock.getConnectedDirection(pState));
            net.minecraft.world.level.block.state.BlockState tState = trapCb.defaultBlockState()
                .setValue(net.minecraft.world.level.block.ChestBlock.FACING, net.minecraft.core.Direction.NORTH)
                .setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                    net.minecraft.world.level.block.state.properties.ChestType.RIGHT);
            net.minecraft.world.level.block.entity.ChestBlockEntity pBe =
                (net.minecraft.world.level.block.entity.ChestBlockEntity) plainCb.newBlockEntity(pPos, pState);
            net.minecraft.world.level.block.entity.ChestBlockEntity tBe =
                (net.minecraft.world.level.block.entity.ChestBlockEntity) trapCb.newBlockEntity(tPos, tState);
            setCustomName(tBe, net.minecraft.network.chat.Component.literal("Trap"));
            net.minecraft.world.level.LevelAccessor mixLvl = mapLevel(
                java.util.Map.of(pPos, pState, tPos, tState),
                java.util.Map.of(pPos, pBe, tPos, tBe)
            );
            check(combineChestName(plainCb, pState, mixLvl, pPos) == null,
                "plain chest does not inherit adjacent trapped chest name");

            // Stopping, stopped, null-server, and off-thread Mc264Adapter calls fail closed to absent.
            Object unsafe = ContainerInUseBootstrapChecks.getUnsafe();
            Mc264Adapter ad = ContainerInUseBootstrapChecks.alloc(unsafe, Mc264Adapter.class);
            byte[] req = new byte[16];
            int op = com.marrow.hostcore.HostCallCodec.HC_CONTAINER_NAME;
            out[0] = 1;
            checkEq(1, Mc264PortBeOps.handleHostCall(ad, op, req, 16, out, out.length), "CN null server len");
            checkEq(0, out[0], "CN null server absent");

            net.minecraft.server.dedicated.DedicatedServer srv =
                ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
            ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                "serverThread", new Thread("marrow-cn-other-thread"));
            ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "server", srv);
            out[0] = 1;
            checkEq(1, Mc264PortBeOps.handleHostCall(ad, op, req, 16, out, out.length), "CN off-thread len");
            checkEq(0, out[0], "CN off-thread absent");

            ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                "serverThread", Thread.currentThread());
            ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopping", true);
            out[0] = 1;
            checkEq(1, Mc264PortBeOps.handleHostCall(ad, op, req, 16, out, out.length), "CN stopping len");
            checkEq(0, out[0], "CN stopping absent");

            ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopping", false);
            ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopped", true);
            out[0] = 1;
            checkEq(1, Mc264PortBeOps.handleHostCall(ad, op, req, 16, out, out.length), "CN stopped len");
            checkEq(0, out[0], "CN stopped absent");
        }
    }
    private static byte[] campfireReq(int dim, int x, int y, int z) {
        byte[] req = new byte[com.marrow.hostcore.HostCallCodec.CAMPFIRE_INFO_REQ_WIRE_BYTES];
        com.marrow.hostcore.HostCallCodec.putLe32(req, 0, dim);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 4, x);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 8, y);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 12, z);
        return req;
    }

    private static void checkCampfireSlot(
        byte[] out, int slot, long expHash, long expAmt, long expAux, int expProg, int expTime, String label
    ) {
        int off = 1 + slot * com.marrow.hostcore.HostCallCodec.CAMPFIRE_SLOT_WIRE_BYTES;
        checkEq(expHash, com.marrow.hostcore.HostCallCodec.getLe64(out, off), label + " slot " + slot + " hash");
        checkEq(expAmt, com.marrow.hostcore.HostCallCodec.getLe64(out, off + 8), label + " slot " + slot + " amount");
        checkEq(expAux, com.marrow.hostcore.HostCallCodec.getLe64(out, off + 16), label + " slot " + slot + " aux");
        checkEq(expProg, com.marrow.hostcore.HostCallCodec.getLe32(out, off + 24), label + " slot " + slot + " progress");
        checkEq(expTime, com.marrow.hostcore.HostCallCodec.getLe32(out, off + 28), label + " slot " + slot + " time");
    }

    private static void testCampfireInfoPure() {
        final int op = com.marrow.hostcore.HostCallCodec.HC_CAMPFIRE_INFO;
        final int respBytes = com.marrow.hostcore.HostCallCodec.CAMPFIRE_INFO_RESP_WIRE_BYTES;
        checkEq(178, op, "HC_CAMPFIRE_INFO == 178");
        check(com.marrow.hostcore.HostCallCodec.isHostCallOp(op), "HC_CAMPFIRE_INFO in HostCallCodec range");
        checkEq(4, com.marrow.hostcore.HostCallCodec.CAMPFIRE_SLOTS, "CAMPFIRE_SLOTS == 4");
        checkEq(16, com.marrow.hostcore.HostCallCodec.CAMPFIRE_INFO_REQ_WIRE_BYTES, "CF req wire bytes == 16");
        checkEq(32, com.marrow.hostcore.HostCallCodec.CAMPFIRE_SLOT_WIRE_BYTES, "CF slot wire bytes == 32");
        checkEq(129, respBytes, "CF resp wire bytes == 129");

        byte[] req = campfireReq(0, 1, 64, 2);
        byte[] out = new byte[respBytes];
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, null, 16, out, out.length), "CF null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, null, out.length), "CF null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 15, out, out.length), "CF short inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[17], 17, out, out.length), "CF long inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[8], 16, out, out.length), "CF short in backing");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, out, 0), "CF outCap == 0");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, new byte[4], 16), "CF short out backing");
        out[0] = 9;
        checkEq(1, Mc264PortBeOps.handleHostCall(null, op, req, 16, out, out.length), "CF null adapter len");
        checkEq(0, out[0], "CF null adapter absent");

        check(Mc264PortBeOps.resolveCampfire(null, null) == null, "CF resolve null level");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeCampfireInfo(null, null, null, 1), "CF encode null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeCampfireInfo(null, null, out, 0), "CF encode outCap 0");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeCampfireInfo(null, null, new byte[2], 4), "CF encode short out backing");
        out[0] = 7;
        checkEq(1, Mc264PortBeOps.encodeCampfireInfo(null, null, out, 1), "CF encode null be len");
        checkEq(0, out[0], "CF encode null be absent");

        // Bytecode audit: resolveCampfire and encodeCampfireInfo stay non-blocking, NBT-free, and reflection-free.
        try (java.io.InputStream is = Mc264PortBeOps.class.getResourceAsStream("Mc264PortBeOps.class")) {
            check(is != null, "CF Mc264PortBeOps.class readable");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean sawGetChunkNow = false;
            boolean sawProgressAcc = false;
            boolean sawTimeAcc = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if (!"resolveCampfire".equals(mn) && !"encodeCampfireInfo".equals(mn) && !"hcCampfireInfo".equals(mn)) {
                    continue;
                }
                for (java.lang.classfile.CodeElement ce : mm.code().orElseThrow()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        String owner = ii.owner().asInternalName();
                        String name = ii.name().stringValue();
                        check(!owner.startsWith("java/lang/reflect/"), "CF no reflection in " + mn + ": " + owner);
                        check(!"getChunk".equals(name) && !"getChunkAt".equals(name),
                            "CF no blocking chunk load in " + mn + ": " + name);
                        check(!name.startsWith("saveCustom") && !name.startsWith("saveWith")
                                && !"getUpdateTag".equals(name),
                            "CF no NBT serialization in " + mn + ": " + name);
                        if ("getChunkNow".equals(name)) sawGetChunkNow = true;
                        if ("marrow$getCookingProgress".equals(name)) sawProgressAcc = true;
                        if ("marrow$getCookingTime".equals(name)) sawTimeAcc = true;
                    }
                }
            }
            check(sawGetChunkNow, "CF resolveCampfire uses getChunkNow");
            check(sawProgressAcc && sawTimeAcc, "CF encodeCampfireInfo uses MarrowCampfireAccess getters");
        } catch (java.io.IOException e) {
            throw new AssertionError("[Mc264WorldOpsTest] CF bytecode audit failed", e);
        }
    }

    private static byte[] furnaceAwardReq(int dim, int x, int y, int z, int playerId) {
        byte[] req = new byte[com.marrow.hostcore.HostCallCodec.FURNACE_AWARD_XP_REQ_WIRE_BYTES];
        com.marrow.hostcore.HostCallCodec.putLe32(req, 0, dim);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 4, x);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 8, y);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 12, z);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 16, playerId);
        return req;
    }

    private static void testFurnaceAwardXpPure() {
        final int op = com.marrow.hostcore.HostCallCodec.HC_FURNACE_AWARD_EXPERIENCE;
        checkEq(196, op, "i1305: HC_FURNACE_AWARD_EXPERIENCE == 196");
        checkEq(20, com.marrow.hostcore.HostCallCodec.FURNACE_AWARD_XP_REQ_WIRE_BYTES, "i1305: req bytes");
        checkEq(1, com.marrow.hostcore.HostCallCodec.FURNACE_AWARD_XP_RESP_WIRE_BYTES, "i1305: resp bytes");
        byte[] req = furnaceAwardReq(0, 1, 64, 2, 7);
        byte[] out = new byte[4];
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_UNBOUND,
            Mc264BlockOps.handleHostCall(null, op, req, 20, out, 1), "i1305: null adapter via BlockOps");
        out[0] = 1;
        checkEq(1, Mc264PortBeOps.handleHostCall(null, op, req, 20, out, 1), "i1305: null adapter rc");
        checkEq(0, out[0], "i1305: null adapter false");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, null, 20, out, 1), "i1305: null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 19, out, 1), "i1305: short inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 21, out, 1), "i1305: long inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[8], 20, out, 1), "i1305: short in backing");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 20, null, 1), "i1305: null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 20, out, 0), "i1305: zero outCap");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 20, new byte[1], 4), "i1305: short out backing");

        // Bytecode audit: non-blocking (getChunkNow + CHECK), reflection-free, NBT-free, client-free, calls setChanged.
        try (java.io.InputStream is = Mc264PortBeOps.class.getResourceAsStream("Mc264PortBeOps.class")) {
            check(is != null, "i1305: Mc264PortBeOps.class readable");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean sawGetChunkNow = false;
            boolean sawAward = false;
            boolean sawSetChanged = false;
            int seen = 0;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if (!"resolveFurnace".equals(mn) && !"hcFurnaceAwardExperience".equals(mn)) continue;
                seen++;
                for (java.lang.classfile.CodeElement ce : mm.code().orElseThrow()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        String owner = ii.owner().asInternalName();
                        String name = ii.name().stringValue();
                        check(!owner.startsWith("java/lang/reflect/") && !owner.startsWith("java/lang/invoke/"),
                            "i1305: no reflection in " + mn + ": " + owner);
                        check(!owner.startsWith("net/minecraft/client/"),
                            "i1305: no client ref in " + mn + ": " + owner);
                        check(!"getChunk".equals(name) && !"getChunkAt".equals(name),
                            "i1305: no blocking chunk load in " + mn + ": " + name);
                        check(!name.startsWith("saveCustom") && !name.startsWith("saveWith") && !"getUpdateTag".equals(name),
                            "i1305: no NBT in " + mn + ": " + name);
                        if ("getChunkNow".equals(name)) sawGetChunkNow = true;
                        if ("awardUsedRecipesAndPopExperience".equals(name)) sawAward = true;
                        if ("setChanged".equals(name)) sawSetChanged = true;
                    }
                }
            }
            checkEq(2, seen, "i1305: inspected both methods");
            check(sawGetChunkNow && sawAward && sawSetChanged,
                "i1305: uses getChunkNow, awardUsedRecipesAndPopExperience, and setChanged");
        } catch (java.io.IOException e) {
            throw new AssertionError("[Mc264WorldOpsTest] i1305 bytecode audit failed", e);
        }
    }

    private static final class FurnaceAwardXpBootstrapChecks {
        private FurnaceAwardXpBootstrapChecks() {}

        private static final class TrackingFurnace
            extends net.minecraft.world.level.block.entity.FurnaceBlockEntity {
            final java.util.List<String> order = new java.util.ArrayList<>();
            final java.util.List<Integer> seenRecipeCounts = new java.util.ArrayList<>();
            final Map<?, ?> recipesUsedRef;
            net.minecraft.server.level.ServerLevel lastLevel;
            net.minecraft.world.phys.Vec3 lastPos;

            TrackingFurnace(net.minecraft.core.BlockPos pos, BlockState state) throws Exception {
                super(pos, state);
                java.lang.reflect.Field f =
                    net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity.class
                        .getDeclaredField("recipesUsed");
                f.setAccessible(true);
                this.recipesUsedRef = (Map<?, ?>) f.get(this);
            }

            @Override
            public java.util.List<net.minecraft.world.item.crafting.RecipeHolder<?>> getRecipesToAwardAndPopExperience(
                net.minecraft.server.level.ServerLevel level, net.minecraft.world.phys.Vec3 pos
            ) {
                this.lastLevel = level;
                this.lastPos = pos;
                this.seenRecipeCounts.add(recipesUsedRef.size());
                return java.util.List.of();
            }

            @Override
            public void awardUsedRecipesAndPopExperience(net.minecraft.server.level.ServerPlayer player) {
                order.add("award");
                super.awardUsedRecipesAndPopExperience(player);
            }

            @Override
            public void setChanged() {
                order.add("setChanged");
                super.setChanged();
            }
        }

        private static boolean call(Mc264Adapter ad, int dim, int x, int y, int z, int pid) {
            byte[] out = new byte[1];
            int rc = Mc264BlockOps.handleHostCall(
                ad, com.marrow.hostcore.HostCallCodec.HC_FURNACE_AWARD_EXPERIENCE,
                furnaceAwardReq(dim, x, y, z, pid), 20, out, 1);
            checkEq(1, rc, "i1305: rc==1");
            return out[0] == 1;
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] FurnaceAwardXpBootstrapChecks failed", e);
            }
        }

        @SuppressWarnings("unchecked")
        private static void runChecked() throws Exception {
            Object unsafe = ContainerInUseBootstrapChecks.getUnsafe();
            java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("marrow-i1305-");
            HostCoreRuntime rt = new HostCoreRuntime(
                com.marrow.hostcore.NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter ad = new Mc264Adapter(rt);
                CampfireInfoBootstrapChecks.StubServer srv =
                    ContainerInUseBootstrapChecks.alloc(unsafe, CampfireInfoBootstrapChecks.StubServer.class);
                ContainerInUseBootstrapChecks.setField(
                    srv, net.minecraft.server.MinecraftServer.class, "serverThread", Thread.currentThread());

                CampfireInfoBootstrapChecks.StubChunk chunk =
                    ContainerInUseBootstrapChecks.alloc(unsafe, CampfireInfoBootstrapChecks.StubChunk.class);
                chunk.states = new HashMap<>();
                chunk.bes = new HashMap<>();
                chunk.empty = false;

                CampfireInfoBootstrapChecks.StubChunkCache cache =
                    ContainerInUseBootstrapChecks.alloc(unsafe, CampfireInfoBootstrapChecks.StubChunkCache.class);
                cache.loaded = new HashMap<>();
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(0, 0), chunk);

                CampfireInfoBootstrapChecks.StubLevel overworld =
                    ContainerInUseBootstrapChecks.alloc(unsafe, CampfireInfoBootstrapChecks.StubLevel.class);
                overworld.cache = cache;
                overworld.dimKey = net.minecraft.world.level.Level.OVERWORLD;
                ContainerInUseBootstrapChecks.setField(overworld, net.minecraft.world.level.Level.class, "isClientSide", false);
                ContainerInUseBootstrapChecks.setField(overworld, net.minecraft.world.level.Level.class,
                    "dimension", net.minecraft.world.level.Level.OVERWORLD);

                CampfireInfoBootstrapChecks.StubLevel nether =
                    ContainerInUseBootstrapChecks.alloc(unsafe, CampfireInfoBootstrapChecks.StubLevel.class);
                nether.cache = cache;
                nether.dimKey = net.minecraft.world.level.Level.NETHER;
                ContainerInUseBootstrapChecks.setField(nether, net.minecraft.world.level.Level.class, "isClientSide", false);
                ContainerInUseBootstrapChecks.setField(nether, net.minecraft.world.level.Level.class,
                    "dimension", net.minecraft.world.level.Level.NETHER);

                Map<Object, Object> levels = new java.util.LinkedHashMap<>();
                levels.put(net.minecraft.world.level.Level.OVERWORLD, overworld);
                levels.put(net.minecraft.world.level.Level.NETHER, nether);
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class, "levels", levels);

                net.minecraft.network.syncher.EntityDataAccessor<Float> hpKey =
                    ContainerInUseBootstrapChecks.healthAccessor();
                net.minecraft.server.level.ServerPlayer sp =
                    ContainerInUseBootstrapChecks.newTestPlayer(unsafe, overworld, 51, hpKey);
                net.minecraft.world.phys.Vec3 spPos = new net.minecraft.world.phys.Vec3(1.5, 64.0, 2.5);
                ContainerInUseBootstrapChecks.setField(sp, net.minecraft.world.entity.Entity.class, "position", spPos);
                final int[] awardRecipesCalls = { 0 };
                net.minecraft.stats.ServerRecipeBook rb = new net.minecraft.stats.ServerRecipeBook((k, c) -> {}) {
                    @Override
                    public int addRecipes(
                        java.util.Collection<net.minecraft.world.item.crafting.RecipeHolder<?>> recipes,
                        net.minecraft.server.level.ServerPlayer player
                    ) {
                        awardRecipesCalls[0]++;
                        return 0;
                    }
                };
                ContainerInUseBootstrapChecks.setField(sp, net.minecraft.server.level.ServerPlayer.class, "recipeBook", rb);
                ContainerInUseBootstrapChecks.setField(sp, net.minecraft.server.level.ServerPlayer.class, "disconnected", false);
                ContainerInUseBootstrapChecks.setField(sp.gameMode, net.minecraft.server.level.ServerPlayerGameMode.class,
                    "gameModeForPlayer", net.minecraft.world.level.GameType.SURVIVAL);

                net.minecraft.server.dedicated.DedicatedPlayerList pl =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.dedicated.DedicatedPlayerList.class);
                ContainerInUseBootstrapChecks.setField(pl, net.minecraft.server.players.PlayerList.class,
                    "players", java.util.List.of(sp));
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class, "playerList", pl);
                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "server", srv);

                // Populate furnace (with 1 stored recipe), blast furnace, smoker, removed furnace, chest, stone.
                net.minecraft.core.BlockPos pFurn = new net.minecraft.core.BlockPos(1, 64, 1);
                net.minecraft.core.BlockPos pBlast = new net.minecraft.core.BlockPos(2, 64, 1);
                net.minecraft.core.BlockPos pSmoker = new net.minecraft.core.BlockPos(3, 64, 1);
                net.minecraft.core.BlockPos pRemoved = new net.minecraft.core.BlockPos(4, 64, 1);
                net.minecraft.core.BlockPos pChest = new net.minecraft.core.BlockPos(5, 64, 1);
                net.minecraft.core.BlockPos pStone = new net.minecraft.core.BlockPos(6, 64, 1);

                TrackingFurnace furn = new TrackingFurnace(pFurn, Blocks.FURNACE.defaultBlockState());
                furn.setLevel(overworld);
                net.minecraft.resources.ResourceKey<net.minecraft.world.item.crafting.Recipe<?>> rk =
                    net.minecraft.resources.ResourceKey.create(
                        net.minecraft.core.registries.Registries.RECIPE,
                        Identifier.withDefaultNamespace("iron_ingot_from_smelting_raw_iron"));
                ((it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap<
                    net.minecraft.resources.ResourceKey<net.minecraft.world.item.crafting.Recipe<?>>>) furn.recipesUsedRef)
                    .put(rk, 3);
                chunk.states.put(pFurn, Blocks.FURNACE.defaultBlockState());
                chunk.bes.put(pFurn, furn);

                net.minecraft.world.level.block.entity.BlastFurnaceBlockEntity blast =
                    new net.minecraft.world.level.block.entity.BlastFurnaceBlockEntity(pBlast, Blocks.BLAST_FURNACE.defaultBlockState());
                blast.setLevel(overworld);
                chunk.states.put(pBlast, Blocks.BLAST_FURNACE.defaultBlockState());
                chunk.bes.put(pBlast, blast);

                net.minecraft.world.level.block.entity.SmokerBlockEntity smoker =
                    new net.minecraft.world.level.block.entity.SmokerBlockEntity(pSmoker, Blocks.SMOKER.defaultBlockState());
                smoker.setLevel(overworld);
                chunk.states.put(pSmoker, Blocks.SMOKER.defaultBlockState());
                chunk.bes.put(pSmoker, smoker);

                net.minecraft.world.level.block.entity.FurnaceBlockEntity rem =
                    new net.minecraft.world.level.block.entity.FurnaceBlockEntity(pRemoved, Blocks.FURNACE.defaultBlockState());
                rem.setRemoved();
                chunk.states.put(pRemoved, Blocks.FURNACE.defaultBlockState());
                chunk.bes.put(pRemoved, rem);

                chunk.states.put(pChest, Blocks.CHEST.defaultBlockState());
                chunk.bes.put(pChest, new net.minecraft.world.level.block.entity.ChestBlockEntity(pChest, Blocks.CHEST.defaultBlockState()));
                chunk.states.put(pStone, Blocks.STONE.defaultBlockState());

                // 1. Furnace: awards recipes, clears recipesUsed, calls setChanged() AFTER award, no double-pay on repeat.
                check(call(ad, 0, 1, 64, 1, 51), "i1305: furnace returns true");
                check(furn.order.equals(java.util.List.of("award", "setChanged")), "i1305: award then setChanged: " + furn.order);
                check(furn.seenRecipeCounts.equals(java.util.List.of(1)), "i1305: saw 1 stored recipe");
                check(furn.recipesUsedRef.isEmpty(), "i1305: recipesUsed cleared");
                check(furn.lastLevel == overworld && spPos.equals(furn.lastPos), "i1305: passed player level/pos");
                checkEq(1, awardRecipesCalls[0], "i1305: awardRecipes called");
                checkEq(1, overworld.blockEntityChangedCalls, "i1305: blockEntityChanged called for persistence");
                check(call(ad, 0, 1, 64, 1, 51), "i1305: empty furnace still returns true");
                check(furn.seenRecipeCounts.equals(java.util.List.of(1, 0)), "i1305: repeat sees 0 recipes (no double-pay)");

                // 2. Blast furnace and smoker both succeed and mark dirty.
                int bc = overworld.blockEntityChangedCalls;
                check(call(ad, 0, 2, 64, 1, 51), "i1305: blast furnace returns true");
                check(call(ad, 0, 3, 64, 1, 51), "i1305: smoker returns true");
                checkEq(bc + 2, overworld.blockEntityChangedCalls, "i1305: blast+smoker marked dirty");

                // 3. Rejections: removed BE, chest, stone, air, unloaded chunk (no getChunk!), OOB Y, wrong dim, pid=0, missing pid.
                check(!call(ad, 0, 4, 64, 1, 51), "i1305: removed furnace false");
                check(!call(ad, 0, 5, 64, 1, 51), "i1305: chest false");
                check(!call(ad, 0, 6, 64, 1, 51), "i1305: stone false");
                check(!call(ad, 0, 7, 64, 1, 51), "i1305: air false");
                check(!call(ad, 0, 160, 64, 160, 51), "i1305: unloaded chunk false");
                check(!call(ad, 0, 1, -100, 1, 51), "i1305: OOB Y false");
                check(!call(ad, -1, 1, 64, 1, 51), "i1305: wrong dim false");
                check(!call(ad, 0, 1, 64, 1, 0), "i1305: pid=0 false");
                check(!call(ad, 0, 1, 64, 1, 999), "i1305: missing pid false");

                // 4. Ineligible player states, off-thread, and stopping server.
                final boolean[] offOk = { false };
                Thread t = new Thread(() -> offOk[0] = !call(ad, 0, 1, 64, 1, 51), "i1305-off");
                t.start();
                t.join();
                check(offOk[0], "i1305: off-thread false");

                ContainerInUseBootstrapChecks.setField(sp.gameMode, net.minecraft.server.level.ServerPlayerGameMode.class,
                    "gameModeForPlayer", net.minecraft.world.level.GameType.SPECTATOR);
                check(!call(ad, 0, 1, 64, 1, 51), "i1305: spectator false");
                ContainerInUseBootstrapChecks.setField(sp.gameMode, net.minecraft.server.level.ServerPlayerGameMode.class,
                    "gameModeForPlayer", net.minecraft.world.level.GameType.SURVIVAL);

                ContainerInUseBootstrapChecks.setField(sp, net.minecraft.server.level.ServerPlayer.class, "disconnected", true);
                check(!call(ad, 0, 1, 64, 1, 51), "i1305: disconnected false");
                ContainerInUseBootstrapChecks.setField(sp, net.minecraft.server.level.ServerPlayer.class, "disconnected", false);

                ContainerInUseBootstrapChecks.setField(sp, net.minecraft.world.entity.Entity.class, "removalReason",
                    net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
                check(!call(ad, 0, 1, 64, 1, 51), "i1305: removed player false");
                ContainerInUseBootstrapChecks.setField(sp, net.minecraft.world.entity.Entity.class, "removalReason", null);

                sp.getEntityData().set(hpKey, 0.0f);
                check(!call(ad, 0, 1, 64, 1, 51), "i1305: dead player false");
                sp.getEntityData().set(hpKey, 20.0f);

                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopping", true);
                check(!call(ad, 0, 1, 64, 1, 51), "i1305: serverStopping false");
                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopping", false);
            } finally {
                rt.shutdown();
                try (java.util.stream.Stream<java.nio.file.Path> w = java.nio.file.Files.walk(tmp)) {
                    w.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                        try { java.nio.file.Files.deleteIfExists(path); } catch (java.io.IOException ignored) {}
                    });
                }
            }
        }
    }

    private static void testModContainerInfoPure() {
        // Bytecode audit for #1319: resolveContainer + hcContainerInfo stay non-blocking,
        // reflection-free, client-free, NBT-free, and never call getItem or unpackLootTable.
        try (java.io.InputStream is = Mc264PortBeOps.class.getResourceAsStream("Mc264PortBeOps.class")) {
            check(is != null, "i1319: Mc264PortBeOps.class readable");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean sawGetChunkNow = false;
            boolean sawIsLocked = false;
            boolean sawCanOpen = false;
            int seen = 0;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if (!"resolveContainer".equals(mn) && !"hcContainerInfo".equals(mn)) continue;
                seen++;
                for (java.lang.classfile.CodeElement ce : mm.code().orElseThrow()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        String owner = ii.owner().asInternalName();
                        String name = ii.name().stringValue();
                        check(!owner.startsWith("java/lang/reflect/") && !owner.startsWith("java/lang/invoke/"),
                            "i1319: no reflection in " + mn + ": " + owner);
                        check(!owner.startsWith("net/minecraft/client/"),
                            "i1319: no client ref in " + mn + ": " + owner);
                        check(!"getChunk".equals(name) && !"getChunkAt".equals(name),
                            "i1319: no blocking chunk load in " + mn + ": " + name);
                        check(!"unpackLootTable".equals(name) && !"getItem".equals(name),
                            "i1319: no loot unpack or getItem in " + mn + ": " + name);
                        check(!name.startsWith("saveCustom") && !name.startsWith("saveWith") && !"getUpdateTag".equals(name),
                            "i1319: no NBT serialization in " + mn + ": " + name);
                        check(!"predicate".equals(name) && !"addToTag".equals(name),
                            "i1319: no lock predicate read in " + mn + ": " + name);
                        if ("getChunkNow".equals(name)) sawGetChunkNow = true;
                        if ("isLocked".equals(name)) sawIsLocked = true;
                        if ("canOpen".equals(name)) sawCanOpen = true;
                    }
                }
            }
            checkEq(2, seen, "i1319: inspected resolveContainer and hcContainerInfo");
            check(sawGetChunkNow && sawIsLocked && sawCanOpen,
                "i1319: uses getChunkNow, isLocked, and canOpen");
        } catch (java.io.IOException e) {
            throw new AssertionError("[Mc264WorldOpsTest] i1319 bytecode audit failed", e);
        }
    }

    /** Regression checks for #1319: {@code container_info} on Marrow {@code BaseContainerBlockEntity} blocks. */
    private static final class ModContainerInfoBootstrapChecks {
        private ModContainerInfoBootstrapChecks() {}

        private static final class TestMarrowBarrel extends net.minecraft.world.level.block.BarrelBlock
                implements MarrowBlockBases.MarrowBlockRef {
            TestMarrowBarrel(net.minecraft.world.level.block.state.BlockBehaviour.Properties props) { super(props); }
            @Override public int defId() { return 903; }
            @Override public int wireDefId() { return 904; }
        }

        private static final class TestMarrowTrappedChest extends net.minecraft.world.level.block.TrappedChestBlock
                implements MarrowBlockBases.MarrowBlockRef {
            TestMarrowTrappedChest(net.minecraft.world.level.block.state.BlockBehaviour.Properties props) {
                super(props);
            }
            @Override public int defId() { return 904; }
            @Override public int wireDefId() { return 905; }
        }

        private static final class TestMarrowJukebox extends net.minecraft.world.level.block.JukeboxBlock
                implements MarrowBlockBases.MarrowBlockRef {
            TestMarrowJukebox(net.minecraft.world.level.block.state.BlockBehaviour.Properties props) { super(props); }
            @Override public int defId() { return 905; }
            @Override public int wireDefId() { return 906; }
        }

        private static final class GuardedChestBe extends net.minecraft.world.level.block.entity.ChestBlockEntity {
            GuardedChestBe(net.minecraft.core.BlockPos pos) {
                super(pos, Blocks.CHEST.defaultBlockState());
            }
            @Override
            public void unpackLootTable(net.minecraft.world.entity.player.Player player) {
                throw new AssertionError("i1319: container_info must never call unpackLootTable");
            }
            @Override
            public net.minecraft.world.item.ItemStack getItem(int slot) {
                throw new AssertionError("i1319: container_info must never call getItem");
            }
        }

        private static final class RecordingChestBe extends net.minecraft.world.level.block.entity.ChestBlockEntity {
            final List<net.minecraft.world.entity.player.Player> openers = new ArrayList<>();
            int changedCalls;
            RecordingChestBe(net.minecraft.core.BlockPos pos) {
                super(pos, Blocks.CHEST.defaultBlockState());
            }
            @Override
            public void unpackLootTable(net.minecraft.world.entity.player.Player player) {
                if (getLootTable() != null) {
                    openers.add(player);
                    setLootTable(null);
                }
            }
            @Override
            public void setChanged() {
                changedCalls++;
            }
        }

        private static final class StubLevel extends net.minecraft.server.level.ServerLevel {
            CampfireInfoBootstrapChecks.StubChunkCache cache;
            net.minecraft.server.MinecraftServer srv;
            List<net.minecraft.server.level.ServerPlayer> playerList;

            StubLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override public net.minecraft.server.level.ServerChunkCache getChunkSource() { return cache; }
            @Override public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension() {
                return net.minecraft.world.level.Level.OVERWORLD;
            }
            @Override public net.minecraft.server.MinecraftServer getServer() { return srv; }
            @Override public List<net.minecraft.server.level.ServerPlayer> players() { return playerList; }
            @Override public int getMinY() { return -64; }
            @Override public int getHeight() { return 384; }

            @Override
            public BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                net.minecraft.world.level.chunk.LevelChunk c = cache.getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
                if (c == null || c.isEmpty()) {
                    throw new AssertionError("i1319: unexpected getBlockState on unloaded chunk at " + pos);
                }
                return c.getBlockState(pos);
            }

            @Override
            public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(net.minecraft.core.BlockPos pos) {
                net.minecraft.world.level.chunk.LevelChunk c = cache.getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
                if (c == null || c.isEmpty()) {
                    throw new AssertionError("i1319: unexpected getBlockEntity on unloaded chunk at " + pos);
                }
                return c.getBlockEntity(pos, net.minecraft.world.level.chunk.LevelChunk.EntityCreationType.CHECK);
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkAt(net.minecraft.core.BlockPos pos) {
                throw new AssertionError("i1319: unexpected getChunkAt(" + pos + ")");
            }
        }

        private static byte[] ciReq(net.minecraft.core.BlockPos pos, int playerId) {
            byte[] req = new byte[20];
            com.marrow.hostcore.HostCallCodec.putLe32(req, 0, 0);
            com.marrow.hostcore.HostCallCodec.putLe32(req, 4, pos.getX());
            com.marrow.hostcore.HostCallCodec.putLe32(req, 8, pos.getY());
            com.marrow.hostcore.HostCallCodec.putLe32(req, 12, pos.getZ());
            com.marrow.hostcore.HostCallCodec.putLe32(req, 16, playerId);
            return req;
        }

        private static void applyStickLock(
            net.minecraft.world.level.block.entity.BaseContainerBlockEntity be,
            net.minecraft.core.HolderLookup.Provider lookup
        ) {
            net.minecraft.nbt.CompoundTag lock = new net.minecraft.nbt.CompoundTag();
            lock.putString("items", "minecraft:stick");
            net.minecraft.nbt.CompoundTag root = new net.minecraft.nbt.CompoundTag();
            root.put("lock", lock);
            be.loadCustomOnly(net.minecraft.world.level.storage.TagValueInput.create(
                net.minecraft.util.ProblemReporter.DISCARDING, lookup, root));
            check(be.isLocked(), "i1319: lock:{items:\"minecraft:stick\"} applied");
        }

        private static net.minecraft.world.level.block.state.BlockBehaviour.Properties props(String id) {
            return net.minecraft.world.level.block.state.BlockBehaviour.Properties.of()
                .setId(net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.BLOCK,
                    net.minecraft.resources.Identifier.parse(id)));
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] ModContainerInfoBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            final int op = com.marrow.hostcore.HostCallCodec.HC_CONTAINER_INFO;
            final int fLoot = com.marrow.hostcore.HostCallCodec.CONTAINER_FLAG_HAS_LOOT_TABLE;
            final int fLocked = com.marrow.hostcore.HostCallCodec.CONTAINER_FLAG_LOCKED;
            final int fCanOpen = com.marrow.hostcore.HostCallCodec.CONTAINER_FLAG_CAN_OPEN;
            final int fDouble = com.marrow.hostcore.HostCallCodec.CONTAINER_FLAG_IS_DOUBLE;
            final int fSided = com.marrow.hostcore.HostCallCodec.CONTAINER_FLAG_IS_SIDED;

            Object unsafe = ContainerInUseBootstrapChecks.getUnsafe();
            var worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            var reloadableLookup = net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);

            // Register synthetic Marrow container-base blocks (restore frozen state immediately).
            var blockReg = net.minecraft.core.registries.BuiltInRegistries.BLOCK;
            java.lang.reflect.Field fr = net.minecraft.core.MappedRegistry.class.getDeclaredField("frozen");
            fr.setAccessible(true);
            java.lang.reflect.Field ih = net.minecraft.core.MappedRegistry.class.getDeclaredField("unregisteredIntrusiveHolders");
            ih.setAccessible(true);
            fr.setBoolean(blockReg, false);
            ih.set(blockReg, new java.util.IdentityHashMap<>());
            MarrowBlockBases.MarrowChestBlock modChest;
            MarrowBlockBases.MarrowChestBlock modSingleOnlyChest;
            MarrowBlockBases.MarrowShulkerBoxBlock modShulker;
            TestMarrowBarrel modBarrel;
            TestMarrowTrappedChest modTrapped;
            TestMarrowJukebox modJukebox;
            MarrowBlock plainMarrow;
            try {
                modChest = net.minecraft.core.Registry.register(blockReg, "i1319:chest",
                    new MarrowBlockBases.MarrowChestBlock(900,
                        net.minecraft.resources.Identifier.parse("i1319:chest"), true, false, props("i1319:chest"), null));
                modSingleOnlyChest = net.minecraft.core.Registry.register(blockReg, "i1319:single_chest",
                    new MarrowBlockBases.MarrowChestBlock(901,
                        net.minecraft.resources.Identifier.parse("i1319:single_chest"), false, false, props("i1319:single_chest"), null));
                modShulker = net.minecraft.core.Registry.register(blockReg, "i1319:shulker",
                    new MarrowBlockBases.MarrowShulkerBoxBlock(902,
                        net.minecraft.resources.Identifier.parse("i1319:shulker"), false, props("i1319:shulker"), null));
                modBarrel = net.minecraft.core.Registry.register(blockReg, "i1319:barrel",
                    new TestMarrowBarrel(props("i1319:barrel")));
                modTrapped = net.minecraft.core.Registry.register(blockReg, "i1319:trapped_chest",
                    new TestMarrowTrappedChest(props("i1319:trapped_chest")));
                modJukebox = net.minecraft.core.Registry.register(blockReg, "i1319:jukebox",
                    new TestMarrowJukebox(props("i1319:jukebox")));
                plainMarrow = net.minecraft.core.Registry.register(blockReg, "i1319:plain",
                    new MarrowBlock(906, props("i1319:plain"), false,
                        net.minecraft.world.phys.shapes.Shapes.block(),
                        net.minecraft.world.phys.shapes.Shapes.block(), null));
            } finally {
                ih.set(blockReg, null);
                fr.setBoolean(blockReg, true);
            }

            java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("marrow-i1319-");
            HostCoreRuntime rt = new HostCoreRuntime(
                com.marrow.hostcore.NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter ad = new Mc264Adapter(rt);
                CampfireInfoBootstrapChecks.StubServer srv =
                    ContainerInUseBootstrapChecks.alloc(unsafe, CampfireInfoBootstrapChecks.StubServer.class);
                ContainerInUseBootstrapChecks.setField(
                    srv, net.minecraft.server.MinecraftServer.class, "serverThread", Thread.currentThread());

                CampfireInfoBootstrapChecks.StubChunk chunk00 =
                    ContainerInUseBootstrapChecks.alloc(unsafe, CampfireInfoBootstrapChecks.StubChunk.class);
                chunk00.states = new HashMap<>();
                chunk00.bes = new HashMap<>();
                chunk00.empty = false;

                CampfireInfoBootstrapChecks.StubChunkCache cache =
                    ContainerInUseBootstrapChecks.alloc(unsafe, CampfireInfoBootstrapChecks.StubChunkCache.class);
                cache.loaded = new HashMap<>();
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(0, 0), chunk00);

                StubLevel overworld = ContainerInUseBootstrapChecks.alloc(unsafe, StubLevel.class);
                overworld.cache = cache;
                overworld.srv = srv;
                ContainerInUseBootstrapChecks.setField(overworld, net.minecraft.world.level.Level.class, "isClientSide", false);
                ContainerInUseBootstrapChecks.setField(overworld, net.minecraft.world.level.Level.class,
                    "dimension", net.minecraft.world.level.Level.OVERWORLD);

                var hpKey = ContainerInUseBootstrapChecks.healthAccessor();
                net.minecraft.server.level.ServerPlayer sp =
                    ContainerInUseBootstrapChecks.newTestPlayer(unsafe, overworld, 71, hpKey);
                ContainerInUseBootstrapChecks.setField(sp.gameMode,
                    net.minecraft.server.level.ServerPlayerGameMode.class, "gameModeForPlayer",
                    net.minecraft.world.level.GameType.SURVIVAL);
                overworld.playerList = List.of(sp);

                Map<Object, Object> levels = new java.util.LinkedHashMap<>();
                levels.put(net.minecraft.world.level.Level.OVERWORLD, overworld);
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class, "levels", levels);
                var pl = ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.dedicated.DedicatedPlayerList.class);
                ContainerInUseBootstrapChecks.setField(pl, net.minecraft.server.players.PlayerList.class, "players", List.of(sp));
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class, "playerList", pl);
                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "server", srv);

                byte[] out = new byte[128];

                // 1. Single unlocked MarrowChestBlock.
                var pSingle = new net.minecraft.core.BlockPos(1, 64, 1);
                var beSingle = new GuardedChestBe(pSingle);
                chunk00.states.put(pSingle, modChest.defaultBlockState());
                chunk00.bes.put(pSingle, beSingle);
                int n = Mc264PortBeOps.handleHostCall(ad, op, ciReq(pSingle, 71), 20, out, out.length);
                checkEq(16, n, "i1319: single unlocked len");
                checkEq(1, out[0], "i1319: single unlocked present");
                checkEq(27, com.marrow.hostcore.HostCallCodec.getLe32(out, 4), "i1319: single slots 27");
                checkEq(fCanOpen, com.marrow.hostcore.HostCallCodec.getLe32(out, 8), "i1319: single unlocked flags");

                // 2. Single locked MarrowChestBlock with {lock:{items:"minecraft:stick"}}.
                applyStickLock(beSingle, reloadableLookup);
                java.util.Arrays.fill(out, (byte) 0x5A);
                n = Mc264PortBeOps.handleHostCall(ad, op, ciReq(pSingle, 0), 20, out, out.length);
                checkEq(16, n, "i1319: locked response is exact 16 B (no lock data leaked)");
                checkEq(fLocked, com.marrow.hostcore.HostCallCodec.getLe32(out, 8), "i1319: player 0 locked !canOpen");
                checkEq(0, com.marrow.hostcore.HostCallCodec.getLe32(out, 12), "i1319: locked loot_len 0");
                checkEq(0x5A, out[16] & 0xFF, "i1319: no trailing bytes written past 16");

                // Empty hand -> locked, cannot open.
                sp.getInventory().setItem(0, net.minecraft.world.item.ItemStack.EMPTY);
                Mc264PortBeOps.handleHostCall(ad, op, ciReq(pSingle, 71), 20, out, out.length);
                checkEq(fLocked, com.marrow.hostcore.HostCallCodec.getLe32(out, 8), "i1319: empty hand !canOpen");

                // Wrong item -> locked, cannot open.
                sp.getInventory().setItem(0,
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIRT));
                Mc264PortBeOps.handleHostCall(ad, op, ciReq(pSingle, 71), 20, out, out.length);
                checkEq(fLocked, com.marrow.hostcore.HostCallCodec.getLe32(out, 8), "i1319: dirt !canOpen");

                // Key item (stick) in main hand -> locked, CAN open!
                sp.getInventory().setItem(0,
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STICK));
                Mc264PortBeOps.handleHostCall(ad, op, ciReq(pSingle, 71), 20, out, out.length);
                checkEq(fLocked | fCanOpen, com.marrow.hostcore.HostCallCodec.getLe32(out, 8), "i1319: stick canOpen");

                // Spectator with empty hand -> matches vanilla LockCode.canUnlock.
                sp.getInventory().setItem(0, net.minecraft.world.item.ItemStack.EMPTY);
                ContainerInUseBootstrapChecks.setField(sp.gameMode,
                    net.minecraft.server.level.ServerPlayerGameMode.class, "gameModeForPlayer",
                    net.minecraft.world.level.GameType.SPECTATOR);
                Mc264PortBeOps.handleHostCall(ad, op, ciReq(pSingle, 71), 20, out, out.length);
                checkEq(fLocked | fCanOpen, com.marrow.hostcore.HostCallCodec.getLe32(out, 8), "i1319: spectator canOpen");
                ContainerInUseBootstrapChecks.setField(sp.gameMode,
                    net.minecraft.server.level.ServerPlayerGameMode.class, "gameModeForPlayer",
                    net.minecraft.world.level.GameType.SURVIVAL);

                // 3. Double MarrowChestBlock (allowDouble=true), partner half locked with stick.
                var leftState = modChest.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.ChestBlock.FACING, net.minecraft.core.Direction.NORTH)
                    .setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                        net.minecraft.world.level.block.state.properties.ChestType.LEFT);
                var rightState = modChest.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.ChestBlock.FACING, net.minecraft.core.Direction.NORTH)
                    .setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                        net.minecraft.world.level.block.state.properties.ChestType.RIGHT);
                var pLeft = new net.minecraft.core.BlockPos(2, 64, 2);
                var pRight = pLeft.relative(net.minecraft.world.level.block.ChestBlock.getConnectedDirection(leftState));
                var beLeft = new GuardedChestBe(pLeft);
                var beRight = new GuardedChestBe(pRight);
                applyStickLock(beRight, reloadableLookup);
                chunk00.states.put(pLeft, leftState);
                chunk00.states.put(pRight, rightState);
                chunk00.bes.put(pLeft, beLeft);
                chunk00.bes.put(pRight, beRight);
                Mc264PortBeOps.handleHostCall(ad, op, ciReq(pLeft, 71), 20, out, out.length);
                checkEq(54, com.marrow.hostcore.HostCallCodec.getLe32(out, 4), "i1319: double slots 54");
                checkEq(fDouble | fLocked, com.marrow.hostcore.HostCallCodec.getLe32(out, 8), "i1319: double partner lock !canOpen");
                sp.getInventory().setItem(0,
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STICK));
                Mc264PortBeOps.handleHostCall(ad, op, ciReq(pLeft, 71), 20, out, out.length);
                checkEq(fDouble | fLocked | fCanOpen, com.marrow.hostcore.HostCallCodec.getLe32(out, 8),
                    "i1319: double partner lock stick canOpen");

                // 4. Double chest with partner in unloaded chunk (x=15 -> x=16): no chunk load, single half.
                var pEdge = new net.minecraft.core.BlockPos(15, 64, 2);
                checkEq(16, pEdge.relative(net.minecraft.world.level.block.ChestBlock.getConnectedDirection(leftState)).getX(),
                    "i1319: edge partner is in chunk 1");
                chunk00.states.put(pEdge, leftState);
                chunk00.bes.put(pEdge, new GuardedChestBe(pEdge));
                Mc264PortBeOps.handleHostCall(ad, op, ciReq(pEdge, 71), 20, out, out.length);
                checkEq(27, com.marrow.hostcore.HostCallCodec.getLe32(out, 4), "i1319: unloaded partner stays 27");
                checkEq(fCanOpen, com.marrow.hostcore.HostCallCodec.getLe32(out, 8), "i1319: unloaded partner !IS_DOUBLE");

                // 5. allowDouble=false forced to TYPE=LEFT and mismatched neighbor block do NOT combine or leak lock/loot.
                var lootKey = net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.LOOT_TABLE,
                    net.minecraft.resources.Identifier.parse("minecraft:chests/simple_dungeon"));
                var pNoDbl = new net.minecraft.core.BlockPos(2, 64, 4);
                var noDblState = modSingleOnlyChest.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.ChestBlock.FACING, net.minecraft.core.Direction.NORTH)
                    .setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                        net.minecraft.world.level.block.state.properties.ChestType.LEFT);
                var pNoDblNbr = pNoDbl.relative(net.minecraft.world.level.block.ChestBlock.getConnectedDirection(noDblState));
                var beNbr = new GuardedChestBe(pNoDblNbr);
                applyStickLock(beNbr, reloadableLookup);
                beNbr.setLootTable(lootKey, 42L);
                chunk00.states.put(pNoDbl, noDblState);
                chunk00.states.put(pNoDblNbr, modSingleOnlyChest.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.ChestBlock.FACING, net.minecraft.core.Direction.NORTH)
                    .setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                        net.minecraft.world.level.block.state.properties.ChestType.RIGHT));
                chunk00.bes.put(pNoDbl, new GuardedChestBe(pNoDbl));
                chunk00.bes.put(pNoDblNbr, beNbr);
                sp.getInventory().setItem(0, net.minecraft.world.item.ItemStack.EMPTY);
                Mc264PortBeOps.handleHostCall(ad, op, ciReq(pNoDbl, 71), 20, out, out.length);
                checkEq(27, com.marrow.hostcore.HostCallCodec.getLe32(out, 4), "i1319: allowDouble=false stays 27");
                checkEq(fCanOpen, com.marrow.hostcore.HostCallCodec.getLe32(out, 8),
                    "i1319: allowDouble=false does not leak neighbor lock/loot");

                // Mismatched neighbor (modChest next to vanilla CHEST).
                var pMis = new net.minecraft.core.BlockPos(2, 64, 6);
                var pMisNbr = pMis.relative(net.minecraft.world.level.block.ChestBlock.getConnectedDirection(leftState));
                chunk00.states.put(pMis, leftState);
                chunk00.states.put(pMisNbr, Blocks.CHEST.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.ChestBlock.FACING, net.minecraft.core.Direction.NORTH)
                    .setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                        net.minecraft.world.level.block.state.properties.ChestType.RIGHT));
                chunk00.bes.put(pMis, new GuardedChestBe(pMis));
                chunk00.bes.put(pMisNbr, beNbr);
                Mc264PortBeOps.handleHostCall(ad, op, ciReq(pMis, 71), 20, out, out.length);
                checkEq(27, com.marrow.hostcore.HostCallCodec.getLe32(out, 4), "i1319: mismatched neighbor stays 27");
                checkEq(fCanOpen, com.marrow.hostcore.HostCallCodec.getLe32(out, 8),
                    "i1319: mismatched neighbor does not leak lock/loot");

                // 6. Unopened loot table on MarrowChestBlock: reported without calling unpackLootTable or getItem.
                var pLoot = new net.minecraft.core.BlockPos(5, 64, 1);
                var beLoot = new GuardedChestBe(pLoot);
                beLoot.setLootTable(lootKey, 99L);
                chunk00.states.put(pLoot, modChest.defaultBlockState());
                chunk00.bes.put(pLoot, beLoot);
                n = Mc264PortBeOps.handleHostCall(ad, op, ciReq(pLoot, 71), 20, out, out.length);
                String expectedLoot = "minecraft:chests/simple_dungeon";
                checkEq(16 + expectedLoot.length(), n, "i1319: loot len");
                checkEq(fLoot | fCanOpen, com.marrow.hostcore.HostCallCodec.getLe32(out, 8), "i1319: loot flags");
                check(expectedLoot.equals(new String(out, 16, expectedLoot.length(), java.nio.charset.StandardCharsets.UTF_8)),
                    "i1319: loot id matches");
                check(beLoot.getLootTable() == lootKey, "i1319: loot table still unopened");

                // 7. MarrowShulkerBoxBlock, TrappedChest, and Barrel (all BaseContainerBlockEntity).
                var pShulker = new net.minecraft.core.BlockPos(6, 64, 1);
                var beShulker = new net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity(
                    pShulker, Blocks.SHULKER_BOX.defaultBlockState());
                applyStickLock(beShulker, reloadableLookup);
                chunk00.states.put(pShulker, modShulker.defaultBlockState());
                chunk00.bes.put(pShulker, beShulker);
                Mc264PortBeOps.handleHostCall(ad, op, ciReq(pShulker, 71), 20, out, out.length);
                checkEq(27, com.marrow.hostcore.HostCallCodec.getLe32(out, 4), "i1319: shulker slots 27");
                checkEq(fLocked | fSided, com.marrow.hostcore.HostCallCodec.getLe32(out, 8), "i1319: shulker locked !canOpen");

                var pBarrel = new net.minecraft.core.BlockPos(7, 64, 1);
                var beBarrel = new net.minecraft.world.level.block.entity.BarrelBlockEntity(
                    pBarrel, Blocks.BARREL.defaultBlockState());
                applyStickLock(beBarrel, reloadableLookup);
                chunk00.states.put(pBarrel, modBarrel.defaultBlockState());
                chunk00.bes.put(pBarrel, beBarrel);
                sp.getInventory().setItem(0,
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STICK));
                Mc264PortBeOps.handleHostCall(ad, op, ciReq(pBarrel, 71), 20, out, out.length);
                checkEq(27, com.marrow.hostcore.HostCallCodec.getLe32(out, 4), "i1319: barrel slots 27");
                checkEq(fLocked | fCanOpen, com.marrow.hostcore.HostCallCodec.getLe32(out, 8), "i1319: barrel stick canOpen");

                var pTrap = new net.minecraft.core.BlockPos(8, 64, 1);
                var beTrap = new net.minecraft.world.level.block.entity.TrappedChestBlockEntity(
                    pTrap, Blocks.TRAPPED_CHEST.defaultBlockState());
                chunk00.states.put(pTrap, modTrapped.defaultBlockState());
                chunk00.bes.put(pTrap, beTrap);
                Mc264PortBeOps.handleHostCall(ad, op, ciReq(pTrap, 71), 20, out, out.length);
                checkEq(27, com.marrow.hostcore.HostCallCodec.getLe32(out, 4), "i1319: trapped chest slots 27");
                checkEq(fCanOpen, com.marrow.hostcore.HostCallCodec.getLe32(out, 8), "i1319: trapped chest canOpen");

                // 7b. #1986: WorldWrite.container_unpack_loot on a double chest with loot in both halves.
                final int unpack = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_CONTAINER_UNPACK_LOOT;
                checkEq(952, unpack, "i1986: sync op 952");
                byte[] ok = { 9 };
                checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
                    Mc264ServerPolicy.handleSyncCall(null, unpack, ciReq(pLeft, 0), 19, ok, 1), "i1986: short in");
                checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
                    Mc264ServerPolicy.handleSyncCall(null, unpack, ciReq(pLeft, 0), 20, ok, 0), "i1986: no out");
                var recLeft = new RecordingChestBe(pLeft);
                var recRight = new RecordingChestBe(pRight);
                recLeft.setLootTable(lootKey, 1L);
                recRight.setLootTable(lootKey, 2L);
                chunk00.bes.put(pLeft, recLeft);
                chunk00.bes.put(pRight, recRight);
                Mc264PortBeOps.syncContainerUnpackLoot(srv, ad, ciReq(pLeft, 72), 20, ok, 1);
                checkEq(0, ok[0], "i1986: unknown player refused");
                ContainerInUseBootstrapChecks.setField(sp.gameMode,
                    net.minecraft.server.level.ServerPlayerGameMode.class, "gameModeForPlayer",
                    net.minecraft.world.level.GameType.SPECTATOR);
                Mc264PortBeOps.syncContainerUnpackLoot(srv, ad, ciReq(pLeft, 71), 20, ok, 1);
                checkEq(0, ok[0], "i1986: spectator refused");
                ContainerInUseBootstrapChecks.setField(sp.gameMode,
                    net.minecraft.server.level.ServerPlayerGameMode.class, "gameModeForPlayer",
                    net.minecraft.world.level.GameType.SURVIVAL);
                // Re-entrancy guard blocks recursive unpack.
                Mc264PortBeOps.setInUnpackLootForTest(true);
                try {
                    Mc264PortBeOps.syncContainerUnpackLoot(srv, ad, ciReq(pLeft, 71), 20, ok, 1);
                    checkEq(0, ok[0], "i1986: recursive unpack refused");
                } finally {
                    Mc264PortBeOps.setInUnpackLootForTest(false);
                }
                check(recLeft.openers.isEmpty() && recRight.openers.isEmpty(), "i1986: refused calls roll nothing");
                Mc264PortBeOps.syncContainerUnpackLoot(srv, ad, ciReq(pLeft, 71), 20, ok, 1);
                checkEq(1, ok[0], "i1986: rolled");
                check(recLeft.openers.equals(List.of(sp)) && recRight.openers.equals(List.of(sp)), "i1986: both halves for player");
                check(recLeft.changedCalls == 1 && recRight.changedCalls == 1, "i1986: setChanged on both halves");
                Mc264PortBeOps.syncContainerUnpackLoot(srv, ad, ciReq(pLeft, 71), 20, ok, 1);
                checkEq(0, ok[0], "i1986: nothing left");
                recRight.setLootTable(lootKey, 3L);
                Mc264PortBeOps.syncContainerUnpackLoot(srv, ad, ciReq(pLeft, 0), 20, ok, 1);
                checkEq(1, ok[0], "i1986: partner-only loot for player 0");
                check(recRight.openers.size() == 2 && recRight.openers.get(1) == null && recLeft.openers.size() == 1,
                    "i1986: null opener on partner");
                Mc264PortBeOps.syncContainerUnpackLoot(srv, ad,
                    ciReq(new net.minecraft.core.BlockPos(160, 64, 2), 0), 20, ok, 1);
                checkEq(0, ok[0], "i1986: unloaded chunk refused");
                Mc264PortBeOps.resetPendingUnpackLoot();

                // 8. Plain MarrowBlock (no BE) and non-BaseContainerBlockEntity MarrowBlockRef (Jukebox) -> absent.
                var pPlain = new net.minecraft.core.BlockPos(9, 64, 1);
                chunk00.states.put(pPlain, plainMarrow.defaultBlockState());
                out[0] = 9;
                checkEq(1, Mc264PortBeOps.handleHostCall(ad, op, ciReq(pPlain, 71), 20, out, out.length), "i1319: plain len");
                checkEq(0, out[0], "i1319: plain MarrowBlock absent");

                var pJuke = new net.minecraft.core.BlockPos(10, 64, 1);
                chunk00.states.put(pJuke, modJukebox.defaultBlockState());
                chunk00.bes.put(pJuke, new net.minecraft.world.level.block.entity.JukeboxBlockEntity(
                    pJuke, Blocks.JUKEBOX.defaultBlockState()));
                out[0] = 9;
                checkEq(1, Mc264PortBeOps.handleHostCall(ad, op, ciReq(pJuke, 71), 20, out, out.length), "i1319: jukebox len");
                checkEq(0, out[0], "i1319: non-BaseContainerBlockEntity MarrowBlockRef absent");

                // 9. Unloaded chunk -> absent without loading.
                out[0] = 9;
                checkEq(1, Mc264PortBeOps.handleHostCall(ad, op, ciReq(new net.minecraft.core.BlockPos(64, 64, 0), 71),
                    20, out, out.length), "i1319: unloaded len");
                checkEq(0, out[0], "i1319: unloaded absent");

                // 10. Non-container_info callers (port_info, container_slot_get, container_slot_name) stay vanilla-only.
                byte[] piReq = new byte[17];
                com.marrow.hostcore.HostCallCodec.putLe32(piReq, 4, pSingle.getX());
                com.marrow.hostcore.HostCallCodec.putLe32(piReq, 8, pSingle.getY());
                com.marrow.hostcore.HostCallCodec.putLe32(piReq, 12, pSingle.getZ());
                piReq[16] = 0;
                out[0] = 9;
                checkEq(1, Mc264PortBeOps.handleHostCall(ad, com.marrow.hostcore.HostCallCodec.HC_PORT_INFO,
                    piReq, 17, out, out.length), "i1319: port_info still rejects MarrowChestBlock");
                checkEq(0, out[0], "i1319: port_info absent");

                byte[] csReq = new byte[18];
                com.marrow.hostcore.HostCallCodec.putLe32(csReq, 4, pSingle.getX());
                com.marrow.hostcore.HostCallCodec.putLe32(csReq, 8, pSingle.getY());
                com.marrow.hostcore.HostCallCodec.putLe32(csReq, 12, pSingle.getZ());
                checkEq(24, Mc264PortBeOps.handleHostCall(ad, com.marrow.hostcore.HostCallCodec.HC_CONTAINER_SLOT_GET,
                    csReq, 18, out, out.length), "i1319: slot_get len (did not call getItem)");
                checkEq(0L, com.marrow.hostcore.HostCallCodec.getLe64(out, 0), "i1319: slot_get empty");
                checkEq(4, Mc264PortBeOps.handleHostCall(ad, com.marrow.hostcore.HostCallCodec.HC_CONTAINER_SLOT_NAME,
                    csReq, 18, out, out.length), "i1319: slot_name len");
                checkEq(-1, com.marrow.hostcore.HostCallCodec.getLe32(out, 0), "i1319: slot_name absent");
            } finally {
                rt.shutdown();
                try (var s = java.nio.file.Files.walk(tmp)) {
                    s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                        try { java.nio.file.Files.deleteIfExists(p); } catch (java.io.IOException ignored) {}
                    });
                }
            }
        }
    }

    private static byte[] angerPiglinsReq(int playerId, int onlyIfSeenByte) {
        byte[] req = new byte[com.marrow.hostcore.HostCallCodec.ANGER_PIGLINS_REQ_WIRE_BYTES];
        com.marrow.hostcore.HostCallCodec.putLe32(req, 0, playerId);
        req[4] = (byte) onlyIfSeenByte;
        return req;
    }

    private static void testAngerPiglinsPure() {
        final int op = com.marrow.hostcore.HostCallCodec.HC_ANGER_PIGLINS;
        checkEq(197, op, "i1318: HC_ANGER_PIGLINS == 197");
        checkEq(5, com.marrow.hostcore.HostCallCodec.ANGER_PIGLINS_REQ_WIRE_BYTES, "i1318: req bytes");
        checkEq(1, com.marrow.hostcore.HostCallCodec.ANGER_PIGLINS_RESP_WIRE_BYTES, "i1318: resp bytes");
        byte[] req = angerPiglinsReq(7, 1);
        byte[] out = new byte[4];
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_UNBOUND,
            Mc264BlockOps.handleHostCall(null, op, req, 5, out, 1), "i1318: null adapter via BlockOps");
        out[0] = 1;
        checkEq(1, Mc264PortBeOps.handleHostCall(null, op, req, 5, out, 1), "i1318: null adapter rc");
        checkEq(0, out[0], "i1318: null adapter false");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, null, 5, out, 1), "i1318: null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 4, out, 1), "i1318: short inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[6], 6, out, 1), "i1318: long inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[3], 5, out, 1), "i1318: short in backing");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, angerPiglinsReq(7, 2), 5, out, 1), "i1318: only_if_seen=2 rejected");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, angerPiglinsReq(7, 255), 5, out, 1), "i1318: only_if_seen=255 rejected");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 5, null, 1), "i1318: null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 5, out, 0), "i1318: zero outCap");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 5, new byte[1], 4), "i1318: short out backing");
        check(!Mc264PortBeOps.isEligibleAngerPiglinsPlayer(null), "i1318: null player ineligible");

        // Bytecode audit: reflection-free, client-free, calls PiglinAi.angerNearbyPiglins and isSyntheticPlayer.
        try (java.io.InputStream is = Mc264PortBeOps.class.getResourceAsStream("Mc264PortBeOps.class")) {
            check(is != null, "i1318: Mc264PortBeOps.class readable");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean sawAnger = false;
            boolean sawSynth = false;
            int seen = 0;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if (!"hcAngerPiglins".equals(mn) && !"isEligibleAngerPiglinsPlayer".equals(mn)) continue;
                seen++;
                for (java.lang.classfile.CodeElement ce : mm.code().orElseThrow()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        String owner = ii.owner().asInternalName();
                        String name = ii.name().stringValue();
                        check(!owner.startsWith("java/lang/reflect/") && !owner.startsWith("java/lang/invoke/"),
                            "i1318: no reflection in " + mn + ": " + owner);
                        check(!owner.startsWith("net/minecraft/client/"),
                            "i1318: no client ref in " + mn + ": " + owner);
                        if ("net/minecraft/world/entity/monster/piglin/PiglinAi".equals(owner)
                            && "angerNearbyPiglins".equals(name)) {
                            sawAnger = true;
                        }
                        if ("isSyntheticPlayer".equals(name)) sawSynth = true;
                    }
                }
            }
            checkEq(2, seen, "i1318: inspected both methods");
            check(sawAnger && sawSynth, "i1318: calls PiglinAi.angerNearbyPiglins and isSyntheticPlayer");
        } catch (java.io.IOException e) {
            throw new AssertionError("[Mc264WorldOpsTest] i1318 bytecode audit failed", e);
        }
    }

    /** Bootstrapped 26.4.1 checks for #1318 ({@code WorldWrite.anger_piglins}). */
    private static final class AngerPiglinsBootstrapChecks {
        private AngerPiglinsBootstrapChecks() {}

        private static final class PiglinStubLevel extends net.minecraft.server.level.ServerLevel {
            int queryCount;
            Class<?> lastClass;
            net.minecraft.world.phys.AABB lastBox;
            List<net.minecraft.world.entity.monster.piglin.Piglin> piglins;
            net.minecraft.world.level.gamerules.GameRules rules;

            PiglinStubLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            int nextId = 500;
            net.minecraft.server.MinecraftServer srv;
            net.minecraft.server.ServerScoreboard scoreboard;
            net.minecraft.core.RegistryAccess regAccess;

            @Override
            public net.minecraft.server.MinecraftServer getServer() {
                return srv;
            }

            @Override
            public int getNextEntityId() {
                return ++nextId;
            }

            @Override
            public net.minecraft.server.ServerScoreboard getScoreboard() {
                return scoreboard;
            }

            @Override
            public net.minecraft.world.Difficulty getDifficulty() {
                return net.minecraft.world.Difficulty.NORMAL;
            }

            @Override
            public net.minecraft.core.RegistryAccess registryAccess() {
                return regAccess;
            }

            @Override
            public net.minecraft.world.level.gamerules.GameRules getGameRules() {
                return rules;
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T extends net.minecraft.world.entity.Entity> List<T> getEntitiesOfClass(
                Class<T> cls, net.minecraft.world.phys.AABB box
            ) {
                queryCount++;
                lastClass = cls;
                lastBox = box;
                return (List<T>) piglins;
            }
        }

        private static Class<?> defineSynthPlayerClass() {
            String name = "com.marrow.mc264.I1318SynthPlayer";
            var desc = java.lang.constant.ClassDesc.of(name);
            var superDesc = java.lang.constant.ClassDesc.of("net.minecraft.server.level.ServerPlayer");
            var ifaceDesc = java.lang.constant.ClassDesc.of("com.marrow.mc264.Mc264FakePlayer$SynthAccess");
            byte[] bytes = java.lang.classfile.ClassFile.of().build(desc, cb -> {
                cb.withFlags(java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_FINAL);
                cb.withSuperclass(superDesc);
                cb.withInterfaceSymbols(ifaceDesc);
                cb.withMethodBody("marrow$setAttackStrengthTicker",
                    java.lang.constant.MethodTypeDesc.ofDescriptor("(I)V"),
                    java.lang.classfile.ClassFile.ACC_PUBLIC,
                    code -> code.return_());
            });
            return new CampfireInfoBootstrapChecks.SingleClassLoader(
                Mc264WorldOpsTest.class.getClassLoader()).define(name, bytes);
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] AngerPiglinsBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            final int op = com.marrow.hostcore.HostCallCodec.HC_ANGER_PIGLINS;
            Object unsafe = ContainerInUseBootstrapChecks.getUnsafe();
            java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("marrow-i1318-");
            HostCoreRuntime rt = new HostCoreRuntime(
                com.marrow.hostcore.NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter ad = new Mc264Adapter(rt);
                CampfireInfoBootstrapChecks.StubServer srv =
                    ContainerInUseBootstrapChecks.alloc(unsafe, CampfireInfoBootstrapChecks.StubServer.class);
                ContainerInUseBootstrapChecks.setField(
                    srv, net.minecraft.server.MinecraftServer.class, "serverThread", Thread.currentThread());

                PiglinStubLevel nether = ContainerInUseBootstrapChecks.alloc(unsafe, PiglinStubLevel.class);
                nether.piglins = new ArrayList<>();
                nether.rules = new net.minecraft.world.level.gamerules.GameRules(
                    net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS);
                nether.srv = srv;
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "debugSubscribers", new net.minecraft.util.debug.ServerDebugSubscribers(srv));
                nether.scoreboard = new net.minecraft.server.ServerScoreboard(srv);
                nether.regAccess = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(
                    net.minecraft.core.registries.BuiltInRegistries.REGISTRY);
                ContainerInUseBootstrapChecks.setField(nether, net.minecraft.world.level.Level.class,
                    "random", net.minecraft.util.RandomSource.create(1318L));
                ContainerInUseBootstrapChecks.setField(nether, net.minecraft.world.level.Level.class, "isClientSide", false);
                ContainerInUseBootstrapChecks.setField(nether, net.minecraft.world.level.Level.class,
                    "dimension", net.minecraft.world.level.Level.NETHER);

                var hpKey = ContainerInUseBootstrapChecks.healthAccessor();
                net.minecraft.server.level.ServerPlayer sp =
                    ContainerInUseBootstrapChecks.newTestPlayer(unsafe, nether, 81, hpKey);
                var bb = new net.minecraft.world.phys.AABB(10.0, 64.0, 20.0, 10.6, 65.8, 20.6);
                ContainerInUseBootstrapChecks.setField(sp, net.minecraft.world.entity.Entity.class, "bb", bb);
                ContainerInUseBootstrapChecks.setField(sp, net.minecraft.world.entity.Entity.class,
                    "position", new net.minecraft.world.phys.Vec3(10.3, 64.0, 20.3));
                ContainerInUseBootstrapChecks.setField(sp, net.minecraft.world.entity.Entity.class,
                    "uuid", java.util.UUID.fromString("00000000-0000-4000-8000-000000001318"));
                ContainerInUseBootstrapChecks.setField(sp, net.minecraft.world.entity.LivingEntity.class,
                    "activeEffects", new HashMap<>());
                ContainerInUseBootstrapChecks.setField(sp, net.minecraft.world.entity.Entity.class,
                    "stringUUID", "00000000-0000-4000-8000-000000001318");
                Object gp = Class.forName("com.mojang.authlib.GameProfile")
                    .getConstructor(java.util.UUID.class, String.class)
                    .newInstance(sp.getUUID(), "i1318");
                ContainerInUseBootstrapChecks.setField(sp, net.minecraft.world.entity.player.Player.class,
                    "gameProfile", gp);
                // Define DATA_SHARED_FLAGS_ID on sp's SynchedEntityData for isInvisible()/isDiscrete() in TargetingConditions.
                {
                    java.lang.reflect.Field sf = net.minecraft.world.entity.Entity.class.getDeclaredField("DATA_SHARED_FLAGS_ID");
                    sf.setAccessible(true);
                    @SuppressWarnings("unchecked")
                    var flagsKey = (net.minecraft.network.syncher.EntityDataAccessor<Byte>) sf.get(null);
                    var sb = new net.minecraft.network.syncher.SynchedEntityData.Builder(sp);
                    sb.define(flagsKey, (byte) 0);
                    sb.define(hpKey, 20.0f);
                    java.lang.reflect.Field itemsF = net.minecraft.network.syncher.SynchedEntityData.Builder.class.getDeclaredField("itemsById");
                    itemsF.setAccessible(true);
                    Object items = itemsF.get(sb);
                    var ctor = net.minecraft.network.syncher.SynchedEntityData.class.getDeclaredConstructor(
                        net.minecraft.network.syncher.SyncedDataHolder.class, items.getClass());
                    ctor.setAccessible(true);
                    ContainerInUseBootstrapChecks.setField(sp, net.minecraft.world.entity.Entity.class,
                        "entityData", ctor.newInstance(sp, items));
                }
                ContainerInUseBootstrapChecks.setField(sp, net.minecraft.server.level.ServerPlayer.class, "disconnected", false);
                ContainerInUseBootstrapChecks.setField(sp.gameMode,
                    net.minecraft.server.level.ServerPlayerGameMode.class, "gameModeForPlayer",
                    net.minecraft.world.level.GameType.SURVIVAL);

                // Synthetic player (implements Mc264FakePlayer.SynthAccess) with otherwise valid live state.
                Class<?> synthCls = defineSynthPlayerClass();
                net.minecraft.server.level.ServerPlayer synth =
                    (net.minecraft.server.level.ServerPlayer) ContainerInUseBootstrapChecks.alloc(unsafe, synthCls);
                ContainerInUseBootstrapChecks.setField(synth, net.minecraft.world.entity.Entity.class, "id", 82);
                ContainerInUseBootstrapChecks.setField(synth, net.minecraft.world.entity.Entity.class, "level", nether);
                ContainerInUseBootstrapChecks.setField(synth, net.minecraft.world.entity.Entity.class,
                    "entityData", sp.getEntityData());
                ContainerInUseBootstrapChecks.setField(synth, net.minecraft.server.level.ServerPlayer.class, "disconnected", false);
                check(Mc264FakePlayer.isSyntheticPlayer(synth), "i1318: synth recognized");
                check(!Mc264PortBeOps.isEligibleAngerPiglinsPlayer(synth), "i1318: synth ineligible");

                var pl = ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.dedicated.DedicatedPlayerList.class);
                ContainerInUseBootstrapChecks.setField(pl, net.minecraft.server.players.PlayerList.class,
                    "players", List.of(sp, synth));
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class, "playerList", pl);
                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "server", srv);

                byte[] out = new byte[4];

                // Happy path: calls PiglinAi.angerNearbyPiglins with 16-block inflated AABB for both 1 and 0.
                checkEq(1, Mc264PortBeOps.handleHostCall(ad, op, angerPiglinsReq(81, 1), 5, out, 1), "i1318: seen=1 rc");
                checkEq(1, out[0], "i1318: seen=1 ok");
                checkEq(1, nether.queryCount, "i1318: queried once");
                check(nether.lastClass == net.minecraft.world.entity.monster.piglin.Piglin.class, "i1318: queried Piglin.class");
                check(bb.inflate(16.0).equals(nether.lastBox), "i1318: inflated by 16.0");

                checkEq(1, Mc264PortBeOps.handleHostCall(ad, op, angerPiglinsReq(81, 0), 5, out, 1), "i1318: seen=0 rc");
                checkEq(1, out[0], "i1318: seen=0 ok");
                checkEq(2, nether.queryCount, "i1318: queried twice");

                // Real Piglin with idle brain: only_if_seen=true skips unseen player; only_if_seen=false sets ANGRY_AT;
                // creative (invulnerable) player is skipped by vanilla canBeSeenAsEnemy().
                var piglin = new net.minecraft.world.entity.monster.piglin.Piglin(
                    net.minecraft.world.entity.EntityTypes.PIGLIN, nether);
                piglin.setPosRaw(12.0, 64.0, 20.0);
                piglin.getBrain().setActiveActivityIfPossible(net.minecraft.world.entity.schedule.Activity.IDLE);
                nether.piglins.add(piglin);

                checkEq(1, Mc264PortBeOps.handleHostCall(ad, op, angerPiglinsReq(81, 1), 5, out, 1), "i1318: unseen rc");
                checkEq(1, out[0], "i1318: unseen returns true");
                check(piglin.getBrain().getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.ANGRY_AT).isEmpty(),
                    "i1318: only_if_seen=true skips unseen player");

                // Creative (invulnerable) skipped even when only_if_seen=false.
                sp.getAbilities().invulnerable = true;
                checkEq(1, Mc264PortBeOps.handleHostCall(ad, op, angerPiglinsReq(81, 0), 5, out, 1), "i1318: creative rc");
                checkEq(1, out[0], "i1318: creative returns true");
                check(piglin.getBrain().getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.ANGRY_AT).isEmpty(),
                    "i1318: creative player not targeted");
                sp.getAbilities().invulnerable = false;

                // Survival + only_if_seen=false sets ANGRY_AT to player UUID.
                checkEq(1, Mc264PortBeOps.handleHostCall(ad, op, angerPiglinsReq(81, 0), 5, out, 1), "i1318: survival rc");
                checkEq(1, out[0], "i1318: survival returns true");
                check(sp.getUUID().equals(
                    piglin.getBrain().getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.ANGRY_AT).orElse(null)),
                    "i1318: survival player sets ANGRY_AT");

                // Rejections: player_id=0, missing, synthetic, dead, removed, disconnected, off-thread, stopping, stopped.
                int before = nether.queryCount;
                for (int badId : new int[] { 0, 999, 82 }) {
                    out[0] = 9;
                    checkEq(1, Mc264PortBeOps.handleHostCall(ad, op, angerPiglinsReq(badId, 1), 5, out, 1), "i1318: badId rc " + badId);
                    checkEq(0, out[0], "i1318: badId false " + badId);
                }

                sp.getEntityData().set(hpKey, 0.0f);
                Mc264PortBeOps.handleHostCall(ad, op, angerPiglinsReq(81, 1), 5, out, 1);
                checkEq(0, out[0], "i1318: dead rejected");
                sp.getEntityData().set(hpKey, 20.0f);

                ContainerInUseBootstrapChecks.setField(sp, net.minecraft.world.entity.Entity.class,
                    "removalReason", net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
                Mc264PortBeOps.handleHostCall(ad, op, angerPiglinsReq(81, 1), 5, out, 1);
                checkEq(0, out[0], "i1318: removed rejected");
                ContainerInUseBootstrapChecks.setField(sp, net.minecraft.world.entity.Entity.class, "removalReason", null);

                ContainerInUseBootstrapChecks.setField(sp, net.minecraft.server.level.ServerPlayer.class, "disconnected", true);
                Mc264PortBeOps.handleHostCall(ad, op, angerPiglinsReq(81, 1), 5, out, 1);
                checkEq(0, out[0], "i1318: disconnected rejected");
                ContainerInUseBootstrapChecks.setField(sp, net.minecraft.server.level.ServerPlayer.class, "disconnected", false);

                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", new Thread("other-i1318"));
                Mc264PortBeOps.handleHostCall(ad, op, angerPiglinsReq(81, 1), 5, out, 1);
                checkEq(0, out[0], "i1318: off-thread rejected");
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", Thread.currentThread());

                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopping", true);
                Mc264PortBeOps.handleHostCall(ad, op, angerPiglinsReq(81, 1), 5, out, 1);
                checkEq(0, out[0], "i1318: stopping rejected");
                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopping", false);

                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopped", true);
                Mc264PortBeOps.handleHostCall(ad, op, angerPiglinsReq(81, 1), 5, out, 1);
                checkEq(0, out[0], "i1318: stopped rejected");
                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopped", false);

                checkEq(before, nether.queryCount, "i1318: zero PiglinAi calls on rejected requests");
            } finally {
                rt.shutdown();
                try (var s = java.nio.file.Files.walk(tmp)) {
                    s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                        try { java.nio.file.Files.deleteIfExists(p); } catch (java.io.IOException ignored) {}
                    });
                }
            }
        }
    }

    private static final class CampfireInfoBootstrapChecks {
        private CampfireInfoBootstrapChecks() {}

        private static final class SingleClassLoader extends ClassLoader {
            SingleClassLoader(ClassLoader parent) {
                super(parent);
            }

            Class<?> define(String binaryName, byte[] bytes) {
                return defineClass(binaryName, bytes, 0, bytes.length);
            }
        }

        private static final class TestCampfire
            extends net.minecraft.world.level.block.entity.CampfireBlockEntity
            implements com.marrow.bridge.MarrowCampfireAccess {
            final int[] realProgress;
            final int[] realTime;
            int[] overrideProgress;
            int[] overrideTime;
            boolean useOverrides;

            TestCampfire(net.minecraft.core.BlockPos pos, BlockState state) throws Exception {
                super(pos, state);
                java.lang.reflect.Field fp =
                    net.minecraft.world.level.block.entity.CampfireBlockEntity.class
                        .getDeclaredField("cookingProgress");
                fp.setAccessible(true);
                this.realProgress = (int[]) fp.get(this);
                java.lang.reflect.Field ft =
                    net.minecraft.world.level.block.entity.CampfireBlockEntity.class
                        .getDeclaredField("cookingTime");
                ft.setAccessible(true);
                this.realTime = (int[]) ft.get(this);
            }

            @Override
            public int[] marrow$getCookingProgress() {
                return useOverrides ? overrideProgress : realProgress;
            }

            @Override
            public int[] marrow$getCookingTime() {
                return useOverrides ? overrideTime : realTime;
            }
        }

        private static final class StubChunk extends net.minecraft.world.level.chunk.LevelChunk {
            Map<net.minecraft.core.BlockPos, BlockState> states;
            Map<net.minecraft.core.BlockPos, net.minecraft.world.level.block.entity.BlockEntity> bes;
            boolean empty;
            int checkCalls;

            StubChunk() {
                super(null, null);
            }

            @Override
            public boolean isEmpty() {
                return empty;
            }

            @Override
            public BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                return states.getOrDefault(pos, Blocks.AIR.defaultBlockState());
            }

            @Override
            public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(
                net.minecraft.core.BlockPos pos,
                net.minecraft.world.level.chunk.LevelChunk.EntityCreationType type
            ) {
                check(type == net.minecraft.world.level.chunk.LevelChunk.EntityCreationType.CHECK,
                    "CF must use EntityCreationType.CHECK");
                checkCalls++;
                return bes.get(pos);
            }
        }

        private static final class StubChunkCache extends net.minecraft.server.level.ServerChunkCache {
            Map<Long, net.minecraft.world.level.chunk.LevelChunk> loaded;

            StubChunkCache() {
                super(null, null, null, null, null, null, 0, 0, false, null);
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkNow(int cx, int cz) {
                return loaded.get(net.minecraft.world.level.ChunkPos.pack(cx, cz));
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkAccess getChunk(
                int cx, int cz, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load
            ) {
                throw new AssertionError("CF unexpected synchronous getChunk(" + cx + ", " + cz + ")");
            }
        }

        private static final class StubLevel extends net.minecraft.server.level.ServerLevel {
            StubChunkCache cache;
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimKey;
            int blockEntityChangedCalls;

            StubLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override public net.minecraft.server.level.ServerChunkCache getChunkSource() { return cache; }
            @Override public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension() { return dimKey; }
            @Override public int getMinY() { return -64; }
            @Override public int getHeight() { return 384; }

            @Override
            public void blockEntityChanged(net.minecraft.core.BlockPos pos) {
                blockEntityChangedCalls++;
            }

            @Override
            public void updateNeighbourForOutputSignal(net.minecraft.core.BlockPos pos, Block block) {
                // No-op in stub level for cooldownTick's setChanged.
            }
            @Override
            public void sendBlockUpdated(
                net.minecraft.core.BlockPos pos, BlockState oldState, BlockState newState, int flags
            ) {
                // No-op in stub level for SignBlockEntity.setWaxed.
            }


            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkAt(net.minecraft.core.BlockPos pos) {
                throw new AssertionError("CF unexpected getChunkAt(" + pos + ")");
            }
        }

        private static final class StubServer extends net.minecraft.server.dedicated.DedicatedServer {
            net.minecraft.core.RegistryAccess.Frozen regAccess;

            StubServer() {
                super(null, null, null, null, java.util.Optional.empty(), null, null, null, null, null);
            }

            @Override
            public net.minecraft.core.RegistryAccess.Frozen registryAccess() {
                return regAccess;
            }
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] CampfireInfoBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            if (!Mc264BlockOps.areItemComponentsBound()) {
                net.minecraft.core.HolderLookup.Provider worldLookup =
                    net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
                net.minecraft.core.HolderLookup.Provider reloadable =
                    net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
                for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> p
                    : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                    p.apply();
                }
            }

            final int op = com.marrow.hostcore.HostCallCodec.HC_CAMPFIRE_INFO;
            final int respBytes = com.marrow.hostcore.HostCallCodec.CAMPFIRE_INFO_RESP_WIRE_BYTES;
            final long beefHash = Xxh64.hash("minecraft:beef");
            final long salmonHash = Xxh64.hash("minecraft:salmon");
            final long potatoHash = Xxh64.hash("minecraft:potato");
            final long kelpHash = Xxh64.hash("minecraft:kelp");
            final long invalidMeta = Integer.toUnsignedLong(com.marrow.hostcore.ComponentInternBridge.META_ID_INVALID);

            // 1. Both normal and soul campfires produce CampfireBlockEntity in 26.4.1.
            net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(2, 64, 3);
            BlockState litNormal = Blocks.CAMPFIRE.defaultBlockState();
            BlockState litSoul = Blocks.SOUL_CAMPFIRE.defaultBlockState();
            BlockState unlitSoul = litSoul.setValue(net.minecraft.world.level.block.CampfireBlock.LIT, false);
            check(((net.minecraft.world.level.block.CampfireBlock) Blocks.CAMPFIRE).newBlockEntity(pos, litNormal)
                    instanceof net.minecraft.world.level.block.entity.CampfireBlockEntity,
                "CF normal campfire creates CampfireBlockEntity");
            check(((net.minecraft.world.level.block.CampfireBlock) Blocks.SOUL_CAMPFIRE).newBlockEntity(pos, litSoul)
                    instanceof net.minecraft.world.level.block.entity.CampfireBlockEntity,
                "CF soul campfire creates CampfireBlockEntity");

            // 2. Real Mc264Hooks-patched 26.4.1 CampfireBlockEntity exposes backing int[] fields via MarrowCampfireAccess.
            Object unsafe = ContainerInUseBootstrapChecks.getUnsafe();
            byte[] rawCfBytes;
            ClassLoader baseCl = net.minecraft.world.level.block.entity.CampfireBlockEntity.class.getClassLoader();
            try (java.io.InputStream in = baseCl.getResourceAsStream(
                com.marrow.hostcore.Mc264Hooks.CLS_CAMPFIRE_BLOCK_ENTITY + ".class")) {
                check(in != null, "CF CampfireBlockEntity.class resource present");
                rawCfBytes = in.readAllBytes();
            }
            byte[] patchedCfBytes = com.marrow.hostcore.Mc264Hooks.patchClass(
                com.marrow.hostcore.Mc264Hooks.CLS_CAMPFIRE_BLOCK_ENTITY,
                rawCfBytes,
                true,
                com.marrow.hostcore.ClassFileHooker.resolverFor(baseCl));
            check(patchedCfBytes != null, "CF Mc264Hooks patches real CampfireBlockEntity on dedicated server");
            SingleClassLoader cfLoader = new SingleClassLoader(baseCl);
            Class<?> patchedCfCls = cfLoader.define(
                "net.minecraft.world.level.block.entity.CampfireBlockEntity", patchedCfBytes);
            Object patchedCf = patchedCfCls
                .getConstructor(net.minecraft.core.BlockPos.class, BlockState.class)
                .newInstance(pos, litNormal);
            check(patchedCf instanceof com.marrow.bridge.MarrowCampfireAccess,
                "CF patched CampfireBlockEntity implements MarrowCampfireAccess");
            com.marrow.bridge.MarrowCampfireAccess cfAcc = (com.marrow.bridge.MarrowCampfireAccess) patchedCf;
            checkEq(4, cfAcc.marrow$getCookingProgress().length, "CF patched cookingProgress len 4");
            checkEq(4, cfAcc.marrow$getCookingTime().length, "CF patched cookingTime len 4");
            int[] probeProg = { 12, 0, 345, 599 };
            int[] probeTime = { 600, 0, 600, 600 };
            ContainerInUseBootstrapChecks.setField(patchedCf, patchedCfCls, "cookingProgress", probeProg);
            ContainerInUseBootstrapChecks.setField(patchedCf, patchedCfCls, "cookingTime", probeTime);
            check(cfAcc.marrow$getCookingProgress() == probeProg, "CF patched getter returns exact cookingProgress");
            check(cfAcc.marrow$getCookingTime() == probeTime, "CF patched getter returns exact cookingTime");

            // 3. Real HostCoreRuntime + Mc264Adapter for meta_id interning and end-to-end handleHostCall.
            java.nio.file.Path tmpDir = java.nio.file.Files.createTempDirectory("marrow-wops-cf-");
            HostCoreRuntime rt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpDir, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter ad = new Mc264Adapter(rt);
                byte[] out = new byte[respBytes];

                // Normal campfire: staggered slots, empty slot with stale 600/600 timers, patched salmon, progress > time.
                TestCampfire normalCf = new TestCampfire(pos, litNormal);
                net.minecraft.world.item.ItemStack beef =
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BEEF, 1);
                net.minecraft.world.item.ItemStack namedSalmon =
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SALMON, 1);
                namedSalmon.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("Smoked Catch"));
                net.minecraft.world.item.ItemStack potato =
                    new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.POTATO, 1);
                normalCf.getItems().set(0, beef);
                normalCf.realProgress[0] = 180;
                normalCf.realTime[0] = 600;
                // Slot 1 left empty with stale timers (as left behind by vanilla cookTick).
                normalCf.realProgress[1] = 600;
                normalCf.realTime[1] = 600;
                normalCf.getItems().set(2, namedSalmon);
                normalCf.realProgress[2] = 25;
                normalCf.realTime[2] = 600;
                normalCf.getItems().set(3, potato);
                normalCf.realProgress[3] = 700;
                normalCf.realTime[3] = 600;

                // outCap 128 fails with HC_ERR_TOO_SMALL before interning.
                checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
                    Mc264PortBeOps.encodeCampfireInfo(ad, normalCf, out, respBytes - 1),
                    "CF encode outCap 128 too small");
                checkEq(Mc264ServerState.META_ID_ABSENT, ad.lookupItemStackMeta(namedSalmon),
                    "CF too-small outCap does not intern meta_id");

                // Null adapter fails closed to META_ID_INVALID on patched stack (never claims plain 0).
                checkEq(respBytes, Mc264PortBeOps.encodeCampfireInfo(null, normalCf, out, respBytes),
                    "CF encode null adapter len");
                checkCampfireSlot(out, 2, salmonHash, 1L, invalidMeta, 25, 600, "CF null-ad patched");

                // With adapter: interns real meta_id and preserves backing arrays/items untouched.
                checkEq(respBytes, Mc264PortBeOps.encodeCampfireInfo(ad, normalCf, out, respBytes),
                    "CF encode normal len");
                checkEq(1, out[0] & 0xFF, "CF encode normal present tag");
                int expectedSalmonMeta = ad.internItemStackMeta(namedSalmon);
                check(expectedSalmonMeta != com.marrow.hostcore.ComponentInternBridge.META_ID_EMPTY
                        && expectedSalmonMeta != com.marrow.hostcore.ComponentInternBridge.META_ID_INVALID,
                    "CF named salmon meta_id interned");
                checkCampfireSlot(out, 0, beefHash, 1L, 0L, 180, 600, "CF normal");
                checkCampfireSlot(out, 1, 0L, 0L, 0L, 0, 0, "CF normal empty-stale");
                checkCampfireSlot(out, 2, salmonHash, 1L, Integer.toUnsignedLong(expectedSalmonMeta), 25, 600, "CF normal");
                checkCampfireSlot(out, 3, potatoHash, 1L, 0L, 700, 600, "CF normal over");
                // Backing arrays and items are never mutated by encodeCampfireInfo.
                checkEq(600, normalCf.realProgress[1], "CF backing stale progress untouched");
                checkEq(600, normalCf.realTime[1], "CF backing stale time untouched");
                checkEq(1, normalCf.getItems().get(0).getCount(), "CF backing beef untouched");

                // Soul campfire at negative coords (-1, 64, -1): negative clamp, i32::MAX, cooldownTick, clearContent.
                net.minecraft.core.BlockPos soulPos = new net.minecraft.core.BlockPos(-1, 64, -1);
                TestCampfire soulCf = new TestCampfire(soulPos, unlitSoul);
                soulCf.getItems().set(0, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.KELP, 1));
                soulCf.realProgress[0] = 5;
                soulCf.realTime[0] = 600;
                soulCf.getItems().set(1, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BEEF, 1));
                soulCf.realProgress[1] = Integer.MIN_VALUE;
                soulCf.realTime[1] = -5;
                soulCf.getItems().set(3, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.POTATO, 1));
                soulCf.realProgress[3] = Integer.MAX_VALUE;
                soulCf.realTime[3] = Integer.MAX_VALUE;

                checkEq(respBytes, Mc264PortBeOps.encodeCampfireInfo(ad, soulCf, out, respBytes), "CF soul len");
                checkCampfireSlot(out, 0, kelpHash, 1L, 0L, 5, 600, "CF soul");
                checkCampfireSlot(out, 1, beefHash, 1L, 0L, 0, 0, "CF soul neg-clamp");
                checkCampfireSlot(out, 2, 0L, 0L, 0L, 0, 0, "CF soul empty");
                checkCampfireSlot(out, 3, potatoHash, 1L, 0L, Integer.MAX_VALUE, Integer.MAX_VALUE, "CF soul max");

                // Unpatched, null/short arrays, removed, and non-campfire block entities return 1 B absent.
                net.minecraft.world.level.block.entity.CampfireBlockEntity unpatched =
                    new net.minecraft.world.level.block.entity.CampfireBlockEntity(pos, litNormal);
                out[0] = 1;
                checkEq(1, Mc264PortBeOps.encodeCampfireInfo(ad, unpatched, out, respBytes), "CF unpatched len");
                checkEq(0, out[0], "CF unpatched absent");

                TestCampfire badArrays = new TestCampfire(pos, litNormal);
                badArrays.useOverrides = true;
                badArrays.overrideProgress = null;
                badArrays.overrideTime = new int[4];
                checkEq(1, Mc264PortBeOps.encodeCampfireInfo(ad, badArrays, out, 1), "CF null progress len");
                checkEq(0, out[0], "CF null progress absent");
                badArrays.overrideProgress = new int[3];
                checkEq(1, Mc264PortBeOps.encodeCampfireInfo(ad, badArrays, out, 1), "CF short progress len");
                checkEq(0, out[0], "CF short progress absent");
                badArrays.overrideProgress = new int[4];
                badArrays.overrideTime = new int[3];
                checkEq(1, Mc264PortBeOps.encodeCampfireInfo(ad, badArrays, out, 1), "CF short time len");
                checkEq(0, out[0], "CF short time absent");

                net.minecraft.world.level.block.entity.ChestBlockEntity chest =
                    new net.minecraft.world.level.block.entity.ChestBlockEntity(pos, Blocks.CHEST.defaultBlockState());
                net.minecraft.world.level.block.entity.FurnaceBlockEntity furnace =
                    new net.minecraft.world.level.block.entity.FurnaceBlockEntity(pos, Blocks.FURNACE.defaultBlockState());
                checkEq(1, Mc264PortBeOps.encodeCampfireInfo(ad, chest, out, respBytes), "CF chest len");
                checkEq(0, out[0], "CF chest absent");
                checkEq(1, Mc264PortBeOps.encodeCampfireInfo(ad, furnace, out, respBytes), "CF furnace len");
                checkEq(0, out[0], "CF furnace absent");

                // 4. End-to-end Mc264BlockOps -> Mc264PortBeOps dispatch over stub ServerLevel (no sync chunk loads).
                StubChunk chunk00 = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                chunk00.states = new HashMap<>();
                chunk00.bes = new HashMap<>();
                chunk00.states.put(pos, litNormal);
                chunk00.bes.put(pos, normalCf);
                net.minecraft.core.BlockPos stonePos = new net.minecraft.core.BlockPos(3, 64, 3);
                chunk00.states.put(stonePos, Blocks.STONE.defaultBlockState());
                net.minecraft.core.BlockPos chestPos = new net.minecraft.core.BlockPos(4, 64, 3);
                chunk00.states.put(chestPos, Blocks.CHEST.defaultBlockState());
                chunk00.bes.put(chestPos, chest);
                net.minecraft.core.BlockPos remPos = new net.minecraft.core.BlockPos(5, 64, 3);
                TestCampfire remCf = new TestCampfire(remPos, litNormal);
                remCf.setRemoved();
                chunk00.states.put(remPos, litNormal);
                chunk00.bes.put(remPos, remCf);

                StubChunk chunkNeg = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                chunkNeg.states = new HashMap<>();
                chunkNeg.bes = new HashMap<>();
                chunkNeg.states.put(soulPos, unlitSoul);
                chunkNeg.bes.put(soulPos, soulCf);

                StubChunk emptyChunk = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                emptyChunk.states = new HashMap<>();
                emptyChunk.bes = new HashMap<>();
                emptyChunk.empty = true;

                StubChunkCache cache = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunkCache.class);
                cache.loaded = new HashMap<>();
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(0, 0), chunk00);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(-1, -1), chunkNeg);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(2, 0), emptyChunk);

                StubLevel overworld = ContainerInUseBootstrapChecks.alloc(unsafe, StubLevel.class);
                overworld.cache = cache;
                overworld.dimKey = net.minecraft.world.level.Level.OVERWORLD;

                // Extinguished cooldownTick decrements progress by 2 and snapshot reflects the new server tick.
                net.minecraft.world.level.block.entity.CampfireBlockEntity.cooldownTick(
                    overworld, soulPos, unlitSoul, soulCf);
                checkEq(3, soulCf.realProgress[0], "CF cooldownTick 5 -> 3");
                net.minecraft.world.level.block.entity.CampfireBlockEntity.cooldownTick(
                    overworld, soulPos, unlitSoul, soulCf);
                checkEq(1, soulCf.realProgress[0], "CF cooldownTick 3 -> 1");

                // Null server -> absent.
                byte[] reqNormal = campfireReq(0, 2, 64, 3);
                out[0] = 1;
                checkEq(1, Mc264BlockOps.handleHostCall(ad, op, reqNormal, 16, out, respBytes), "CF null server len");
                checkEq(0, out[0], "CF null server absent");

                StubServer srv = ContainerInUseBootstrapChecks.alloc(unsafe, StubServer.class);
                srv.regAccess = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "levels", Map.of(net.minecraft.world.level.Level.OVERWORLD, overworld));
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", new Thread("marrow-cf-other-thread"));
                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "server", srv);

                // Off-thread -> absent.
                out[0] = 1;
                checkEq(1, Mc264BlockOps.handleHostCall(ad, op, reqNormal, 16, out, respBytes), "CF off-thread len");
                checkEq(0, out[0], "CF off-thread absent");

                // On server thread: normal + soul (negative coords) hit cleanly with zero blockEntityChanged calls.
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", Thread.currentThread());
                int changedBefore = overworld.blockEntityChangedCalls;
                checkEq(respBytes, Mc264BlockOps.handleHostCall(ad, op, reqNormal, 16, out, respBytes),
                    "CF e2e normal len");
                checkCampfireSlot(out, 0, beefHash, 1L, 0L, 180, 600, "CF e2e normal");
                checkCampfireSlot(out, 2, salmonHash, 1L, Integer.toUnsignedLong(expectedSalmonMeta), 25, 600, "CF e2e normal");

                byte[] reqSoul = campfireReq(0, -1, 64, -1);
                checkEq(respBytes, Mc264BlockOps.handleHostCall(ad, op, reqSoul, 16, out, respBytes),
                    "CF e2e soul len");
                checkCampfireSlot(out, 0, kelpHash, 1L, 0L, 1, 600, "CF e2e soul cooled");
                checkEq(changedBefore, overworld.blockEntityChangedCalls, "CF read never marks BE changed");

                // clearContent() clears items; stale timers are normalized to (0, 0).
                soulCf.clearContent();
                checkEq(respBytes, Mc264BlockOps.handleHostCall(ad, op, reqSoul, 16, out, respBytes),
                    "CF e2e soul cleared len");
                for (int i = 0; i < 4; i++) {
                    checkCampfireSlot(out, i, 0L, 0L, 0L, 0, 0, "CF e2e soul cleared");
                }

                // Absent cases: air, stone, chest, removed campfire, empty chunk, unloaded chunk, OOB, unknown dims.
                int[][] absentCoords = {
                    { 0, 0, 64, 0 },          // air
                    { 0, 3, 64, 3 },          // stone
                    { 0, 4, 64, 3 },          // chest
                    { 0, 5, 64, 3 },          // removed campfire
                    { 0, 32, 64, 0 },         // empty chunk (2, 0)
                    { 0, 160, 64, 160 },      // unloaded chunk (10, 10)
                    { 0, 2, -65, 3 },         // below minY
                    { 0, 2, 320, 3 },         // at/above maxY
                    { 0, 30_000_001, 64, 3 }, // out-of-bounds X
                    { 0, 2, 64, -30_000_001 },// out-of-bounds Z
                    { -1, 2, 64, 3 },         // unregistered nether
                    { 999, 2, 64, 3 },        // unknown dim
                };
                for (int[] c : absentCoords) {
                    out[0] = 1;
                    checkEq(1, Mc264BlockOps.handleHostCall(ad, op, campfireReq(c[0], c[1], c[2], c[3]), 16, out, respBytes),
                        "CF absent len (" + c[0] + "," + c[1] + "," + c[2] + "," + c[3] + ")");
                    checkEq(0, out[0],
                        "CF absent tag (" + c[0] + "," + c[1] + "," + c[2] + "," + c[3] + ")");
                }

                // Stopping and stopped server -> absent.
                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopping", true);
                out[0] = 1;
                checkEq(1, Mc264BlockOps.handleHostCall(ad, op, reqNormal, 16, out, respBytes), "CF stopping len");
                checkEq(0, out[0], "CF stopping absent");

                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopping", false);
                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopped", true);
                out[0] = 1;
                checkEq(1, Mc264BlockOps.handleHostCall(ad, op, reqNormal, 16, out, respBytes), "CF stopped len");
                checkEq(0, out[0], "CF stopped absent");
            } finally {
                rt.shutdown();
                try {
                    java.nio.file.Files.deleteIfExists(tmpDir);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
            }
        }
    }

    private static void testSignIsWaxedPure() {
        final int op = com.marrow.hostcore.HostCallCodec.HC_SIGN_IS_WAXED;
        final int respBytes = com.marrow.hostcore.HostCallCodec.SIGN_IS_WAXED_RESP_WIRE_BYTES;
        checkEq(180, op, "HC_SIGN_IS_WAXED == 180");
        check(com.marrow.hostcore.HostCallCodec.isHostCallOp(op), "HC_SIGN_IS_WAXED in HostCallCodec range");
        checkEq(16, com.marrow.hostcore.HostCallCodec.SIGN_IS_WAXED_REQ_WIRE_BYTES, "SW req wire bytes == 16");
        checkEq(2, respBytes, "SW resp wire bytes == 2");

        byte[] req = campfireReq(0, 1, 64, 2);
        byte[] out = new byte[respBytes];
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, null, 16, out, out.length), "SW null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, null, out.length), "SW null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 15, out, out.length), "SW short inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[17], 17, out, out.length), "SW long inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[8], 16, out, out.length), "SW short in backing");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, out, 0), "SW outCap == 0");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, out, 1), "SW outCap == 1");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, new byte[1], 2), "SW short out backing");
        out[0] = 9;
        checkEq(1, Mc264PortBeOps.handleHostCall(null, op, req, 16, out, out.length), "SW null adapter len");
        checkEq(0, out[0], "SW null adapter absent");

        check(Mc264PortBeOps.resolveSign(null, null) == null, "SW resolve null level");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeSignIsWaxed(null, null, 2), "SW encode null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeSignIsWaxed(null, out, 1), "SW encode outCap 1");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeSignIsWaxed(null, new byte[1], 2), "SW encode short out backing");
        out[0] = 7;
        checkEq(1, Mc264PortBeOps.encodeSignIsWaxed(null, out, 2), "SW encode null be len");
        checkEq(0, out[0], "SW encode null be absent");

        // Bytecode audit: resolveSign, encodeSignIsWaxed, and hcSignIsWaxed stay non-blocking,
        // NBT-free, sign-text-free, mutation-free, reflection-free, and dedicated-server safe.
        try (java.io.InputStream is = Mc264PortBeOps.class.getResourceAsStream("Mc264PortBeOps.class")) {
            check(is != null, "SW Mc264PortBeOps.class readable");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean sawGetChunkNow = false;
            boolean sawIsWaxed = false;
            boolean sawClientLevel = false;
            for (var pe : cm.constantPool()) {
                if (pe instanceof java.lang.classfile.constantpool.Utf8Entry ue) {
                    check(!ue.stringValue().contains("net/minecraft/client/"),
                        "SW Mc264PortBeOps has zero net/minecraft/client/ refs");
                }
            }
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if (!"resolveSign".equals(mn) && !"encodeSignIsWaxed".equals(mn) && !"hcSignIsWaxed".equals(mn)) {
                    continue;
                }
                for (java.lang.classfile.CodeElement ce : mm.code().orElseThrow()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        String owner = ii.owner().asInternalName();
                        String name = ii.name().stringValue();
                        check(!owner.startsWith("java/lang/reflect/"), "SW no reflection in " + mn + ": " + owner);
                        check(!"getChunk".equals(name) && !"getChunkAt".equals(name) && !"hasChunk".equals(name),
                            "SW no blocking chunk load or hasChunk in " + mn + ": " + name);
                        check(!name.startsWith("saveCustom") && !name.startsWith("saveWith")
                                && !"getUpdateTag".equals(name) && !"getUpdatePacket".equals(name),
                            "SW no NBT serialization in " + mn + ": " + name);
                        check(!"getText".equals(name) && !"setText".equals(name)
                                && !"updateText".equals(name) && !"setWaxed".equals(name),
                            "SW no sign text read or mutation in " + mn + ": " + name);
                        if ("getChunkNow".equals(name)) sawGetChunkNow = true;
                        if ("net/minecraft/world/level/block/entity/SignBlockEntity".equals(owner)
                            && "isWaxed".equals(name) && "()Z".equals(ii.type().stringValue())) {
                            sawIsWaxed = true;
                        }
                        if ("com/marrow/mc264/Mc264BiomeClimate".equals(owner)
                            && "clientLevelOnClientThread".equals(name)) {
                            sawClientLevel = true;
                        }
                    }
                }
            }
            check(sawGetChunkNow, "SW resolveSign uses getChunkNow");
            check(sawIsWaxed, "SW encodeSignIsWaxed invokes SignBlockEntity.isWaxed()Z");
            check(sawClientLevel, "SW hcSignIsWaxed uses Mc264BiomeClimate.clientLevelOnClientThread");
        } catch (java.io.IOException e) {
            throw new AssertionError("[Mc264WorldOpsTest] SW bytecode audit failed", e);
        }
    }

    private static final class SignIsWaxedBootstrapChecks {
        private SignIsWaxedBootstrapChecks() {}

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] SignIsWaxedBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            final int op = com.marrow.hostcore.HostCallCodec.HC_SIGN_IS_WAXED;
            final int respBytes = com.marrow.hostcore.HostCallCodec.SIGN_IS_WAXED_RESP_WIRE_BYTES;
            Object unsafe = ContainerInUseBootstrapChecks.getUnsafe();

            CampfireInfoBootstrapChecks.StubChunk chunk00 =
                ContainerInUseBootstrapChecks.alloc(unsafe, CampfireInfoBootstrapChecks.StubChunk.class);
            chunk00.states = new HashMap<>();
            chunk00.bes = new HashMap<>();
            CampfireInfoBootstrapChecks.StubChunk chunkNeg =
                ContainerInUseBootstrapChecks.alloc(unsafe, CampfireInfoBootstrapChecks.StubChunk.class);
            chunkNeg.states = new HashMap<>();
            chunkNeg.bes = new HashMap<>();
            CampfireInfoBootstrapChecks.StubChunk emptyChunk =
                ContainerInUseBootstrapChecks.alloc(unsafe, CampfireInfoBootstrapChecks.StubChunk.class);
            emptyChunk.states = new HashMap<>();
            emptyChunk.bes = new HashMap<>();
            emptyChunk.empty = true;

            CampfireInfoBootstrapChecks.StubChunkCache cache =
                ContainerInUseBootstrapChecks.alloc(unsafe, CampfireInfoBootstrapChecks.StubChunkCache.class);
            cache.loaded = new HashMap<>();
            cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(0, 0), chunk00);
            cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(-1, -1), chunkNeg);
            cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(2, 0), emptyChunk);

            CampfireInfoBootstrapChecks.StubLevel overworld =
                ContainerInUseBootstrapChecks.alloc(unsafe, CampfireInfoBootstrapChecks.StubLevel.class);
            overworld.cache = cache;
            overworld.dimKey = net.minecraft.world.level.Level.OVERWORLD;

            // Standing (unwaxed), wall (waxed), hanging (unwaxed), and wall hanging (waxed, negative chunk).
            net.minecraft.core.BlockPos standPos = new net.minecraft.core.BlockPos(1, 64, 1);
            net.minecraft.core.BlockPos wallPos = new net.minecraft.core.BlockPos(2, 64, 1);
            net.minecraft.core.BlockPos hangPos = new net.minecraft.core.BlockPos(3, 64, 1);
            net.minecraft.core.BlockPos wallHangPos = new net.minecraft.core.BlockPos(-2, 64, -3);
            net.minecraft.core.BlockPos stonePos = new net.minecraft.core.BlockPos(4, 64, 1);
            net.minecraft.core.BlockPos chestPos = new net.minecraft.core.BlockPos(5, 64, 1);
            net.minecraft.core.BlockPos remPos = new net.minecraft.core.BlockPos(6, 64, 1);

            var standSign = new net.minecraft.world.level.block.entity.SignBlockEntity(
                standPos, Blocks.OAK_SIGN.defaultBlockState());
            standSign.setLevel(overworld);
            var wallSign = new net.minecraft.world.level.block.entity.SignBlockEntity(
                wallPos, Blocks.OAK_WALL_SIGN.defaultBlockState());
            wallSign.setLevel(overworld);
            check(wallSign.setWaxed(true), "SW wallSign setWaxed(true)");
            var hangSign = new net.minecraft.world.level.block.entity.HangingSignBlockEntity(
                hangPos, Blocks.OAK_HANGING_SIGN.defaultBlockState());
            hangSign.setLevel(overworld);
            var wallHangSign = new net.minecraft.world.level.block.entity.HangingSignBlockEntity(
                wallHangPos, Blocks.OAK_WALL_HANGING_SIGN.defaultBlockState());
            wallHangSign.setLevel(overworld);
            check(wallHangSign.setWaxed(true), "SW wallHangSign setWaxed(true)");
            var chest = new net.minecraft.world.level.block.entity.ChestBlockEntity(
                chestPos, Blocks.CHEST.defaultBlockState());
            var remSign = new net.minecraft.world.level.block.entity.SignBlockEntity(
                remPos, Blocks.OAK_SIGN.defaultBlockState());
            remSign.setRemoved();

            // Verify SignBlockEntity.getUpdateTag carries is_waxed for client sync (including hanging signs).
            var regAccess = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
            check(!standSign.getUpdateTag(regAccess).getBooleanOr("is_waxed", true), "SW updateTag unwaxed false");
            check(wallSign.getUpdateTag(regAccess).getBooleanOr("is_waxed", false), "SW updateTag waxed true");
            check(wallHangSign.getUpdateTag(regAccess).getBooleanOr("is_waxed", false), "SW hanging updateTag waxed true");

            chunk00.states.put(standPos, Blocks.OAK_SIGN.defaultBlockState());
            chunk00.bes.put(standPos, standSign);
            chunk00.states.put(wallPos, Blocks.OAK_WALL_SIGN.defaultBlockState());
            chunk00.bes.put(wallPos, wallSign);
            chunk00.states.put(hangPos, Blocks.OAK_HANGING_SIGN.defaultBlockState());
            chunk00.bes.put(hangPos, hangSign);
            chunk00.states.put(stonePos, Blocks.STONE.defaultBlockState());
            chunk00.states.put(chestPos, Blocks.CHEST.defaultBlockState());
            chunk00.bes.put(chestPos, chest);
            chunk00.states.put(remPos, Blocks.OAK_SIGN.defaultBlockState());
            chunk00.bes.put(remPos, remSign);
            chunkNeg.states.put(wallHangPos, Blocks.OAK_WALL_HANGING_SIGN.defaultBlockState());
            chunkNeg.bes.put(wallHangPos, wallHangSign);

            java.nio.file.Path tmpDir = java.nio.file.Files.createTempDirectory("marrow-wops-sw-");
            HostCoreRuntime dedRt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpDir, HostAbi.MC_26_4_1, true, false, true);
            java.nio.file.Path cliTmp = java.nio.file.Files.createTempDirectory("marrow-wops-sw-cli-");
            HostCoreRuntime cliRt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                cliTmp, HostAbi.MC_26_4_1, true, false, false);
            java.lang.reflect.Field clF = Mc264BiomeClimate.class.getDeclaredField("clientLookup");
            clF.setAccessible(true);
            Object savedCl = clF.get(null);
            try {
                Mc264Adapter dedAd = new Mc264Adapter(dedRt);
                byte[] out = new byte[respBytes];

                // Null server on dedicated host -> absent.
                checkEq(1, Mc264BlockOps.handleHostCall(dedAd, op, campfireReq(0, 1, 64, 1), 16, out, respBytes), "SW null srv len");
                checkEq(0, out[0], "SW null srv absent");

                CampfireInfoBootstrapChecks.StubServer srv =
                    ContainerInUseBootstrapChecks.alloc(unsafe, CampfireInfoBootstrapChecks.StubServer.class);
                srv.regAccess = regAccess;
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "levels", Map.of(net.minecraft.world.level.Level.OVERWORLD, overworld));
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", Thread.currentThread());
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "server", srv);

                int changedBefore = overworld.blockEntityChangedCalls;
                checkEq(2, Mc264BlockOps.handleHostCall(dedAd, op, campfireReq(0, 1, 64, 1), 16, out, respBytes), "SW stand len");
                checkEq(1, out[0] & 0xFF, "SW stand present");
                checkEq(0, out[1] & 0xFF, "SW stand unwaxed");

                checkEq(2, Mc264BlockOps.handleHostCall(dedAd, op, campfireReq(0, 2, 64, 1), 16, out, respBytes), "SW wall len");
                checkEq(1, out[0] & 0xFF, "SW wall present");
                checkEq(1, out[1] & 0xFF, "SW wall waxed");

                checkEq(2, Mc264BlockOps.handleHostCall(dedAd, op, campfireReq(0, 3, 64, 1), 16, out, respBytes), "SW hang len");
                checkEq(1, out[0] & 0xFF, "SW hang present");
                checkEq(0, out[1] & 0xFF, "SW hang unwaxed");

                checkEq(2, Mc264BlockOps.handleHostCall(dedAd, op, campfireReq(0, -2, 64, -3), 16, out, respBytes), "SW wallHang len");
                checkEq(1, out[0] & 0xFF, "SW wallHang present");
                checkEq(1, out[1] & 0xFF, "SW wallHang waxed");
                checkEq(changedBefore, overworld.blockEntityChangedCalls, "SW read never marks BE changed");

                int[][] absentCoords = {
                    { 0, 0, 64, 0 },           // air
                    { 0, 4, 64, 1 },           // stone
                    { 0, 5, 64, 1 },           // chest
                    { 0, 6, 64, 1 },           // removed sign
                    { 0, 32, 64, 0 },          // empty chunk (2, 0)
                    { 0, 160, 64, 160 },       // unloaded chunk (10, 10)
                    { 0, 1, -65, 1 },          // below minY
                    { 0, 1, 320, 1 },          // at/above maxY
                    { 0, 30_000_001, 64, 1 },  // out-of-bounds X
                    { 0, 1, 64, -30_000_001 }, // out-of-bounds Z
                    { -1, 1, 64, 1 },          // unregistered nether
                    { 999, 1, 64, 1 },         // unknown dim
                };
                for (int[] c : absentCoords) {
                    out[0] = 1;
                    checkEq(1, Mc264BlockOps.handleHostCall(dedAd, op, campfireReq(c[0], c[1], c[2], c[3]), 16, out, respBytes),
                        "SW absent len (" + c[0] + "," + c[1] + "," + c[2] + "," + c[3] + ")");
                    checkEq(0, out[0], "SW absent tag");
                }

                // Stopping and stopped server -> absent.
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "serverStopping", true);
                checkEq(1, Mc264BlockOps.handleHostCall(dedAd, op, campfireReq(0, 2, 64, 1), 16, out, respBytes), "SW stopping len");
                checkEq(0, out[0], "SW stopping absent");
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "serverStopping", false);
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "serverStopped", true);
                checkEq(1, Mc264BlockOps.handleHostCall(dedAd, op, campfireReq(0, 2, 64, 1), 16, out, respBytes), "SW stopped len");
                checkEq(0, out[0], "SW stopped absent");
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "serverStopped", false);

                // Client-thread lookup via Mc264BiomeClimate.ClientLookup.
                boolean[] onCli = { true };
                int[] cliHits = { 0 };
                Mc264BiomeClimate.setClientLookup(new Mc264BiomeClimate.ClientLookup() {
                    @Override public boolean isClientThread() { return onCli[0]; }
                    @Override public net.minecraft.world.level.Level clientLevelForDim(int dim) {
                        cliHits[0]++;
                        return dim == 0 ? overworld : null;
                    }
                    @Override public net.minecraft.world.entity.Entity clientEntityById(int mcId) { return null; }
                    @Override public int[] sampleBlendedBiomeColors(int dim, net.minecraft.core.BlockPos pos) { return null; }
                    @Override public boolean isNearLocalPlayer(int dim, int x, int y, int z, double maxDistSq) { return false; }
                });
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", new Thread("marrow-sw-other-thread"));
                checkEq(1, Mc264BlockOps.handleHostCall(dedAd, op, campfireReq(0, 2, 64, 1), 16, out, respBytes), "SW ded off-thread len");
                checkEq(0, out[0], "SW ded off-thread absent");
                checkEq(0, cliHits[0], "SW ded never calls clientLookup");

                Mc264Adapter cliAd = new Mc264Adapter(cliRt);
                checkEq(2, Mc264BlockOps.handleHostCall(cliAd, op, campfireReq(0, 2, 64, 1), 16, out, respBytes), "SW client waxed len");
                checkEq(1, out[0] & 0xFF, "SW client waxed present");
                checkEq(1, out[1] & 0xFF, "SW client waxed true");
                checkEq(2, Mc264BlockOps.handleHostCall(cliAd, op, campfireReq(0, 3, 64, 1), 16, out, respBytes), "SW client hang unwaxed len");
                checkEq(0, out[1] & 0xFF, "SW client hang unwaxed false");
                checkEq(2, Mc264BlockOps.handleHostCall(cliAd, op, campfireReq(0, -2, 64, -3), 16, out, respBytes), "SW client wallHang waxed len");
                checkEq(1, out[1] & 0xFF, "SW client wallHang waxed true");
                checkEq(1, Mc264BlockOps.handleHostCall(cliAd, op, campfireReq(-1, 2, 64, 1), 16, out, respBytes), "SW client wrong dim len");
                checkEq(0, out[0], "SW client wrong dim absent");
                checkEq(1, Mc264BlockOps.handleHostCall(cliAd, op, campfireReq(0, 160, 64, 160), 16, out, respBytes), "SW client unloaded len");
                checkEq(0, out[0], "SW client unloaded absent");

                onCli[0] = false;
                int hitsBefore = cliHits[0];
                checkEq(1, Mc264BlockOps.handleHostCall(cliAd, op, campfireReq(0, 2, 64, 1), 16, out, respBytes), "SW off-client-thread len");
                checkEq(0, out[0], "SW off-client-thread absent");
                checkEq(hitsBefore, cliHits[0], "SW off-client-thread skips clientLevelForDim");
            } finally {
                clF.set(null, savedCl);
                cliRt.shutdown();
                dedRt.shutdown();
                try {
                    java.nio.file.Files.deleteIfExists(cliTmp);
                    java.nio.file.Files.deleteIfExists(tmpDir);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
            }
        }
    }

    private static byte[] trialSpawnerReq(int dim, int x, int y, int z) {
        byte[] req = new byte[com.marrow.hostcore.HostCallCodec.TRIAL_SPAWNER_COOLDOWN_TICKS_REQ_WIRE_BYTES];
        com.marrow.hostcore.HostCallCodec.putLe32(req, 0, dim);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 4, x);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 8, y);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 12, z);
        return req;
    }

    private static void testTrialSpawnerCooldownPure() {
        final int op = com.marrow.hostcore.HostCallCodec.HC_TRIAL_SPAWNER_COOLDOWN_TICKS;
        final int respBytes = com.marrow.hostcore.HostCallCodec.TRIAL_SPAWNER_COOLDOWN_TICKS_RESP_WIRE_BYTES;
        checkEq(181, op, "HC_TRIAL_SPAWNER_COOLDOWN_TICKS == 181");
        check(com.marrow.hostcore.HostCallCodec.isHostCallOp(op), "HC_TRIAL_SPAWNER_COOLDOWN_TICKS in HostCallCodec range");
        checkEq(16, com.marrow.hostcore.HostCallCodec.TRIAL_SPAWNER_COOLDOWN_TICKS_REQ_WIRE_BYTES, "TS req wire bytes == 16");
        checkEq(5, respBytes, "TS resp wire bytes == 5");

        byte[] req = trialSpawnerReq(0, 1, 64, 2);
        byte[] out = new byte[respBytes];
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, null, 16, out, out.length), "TS null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, null, out.length), "TS null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 15, out, out.length), "TS short inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[17], 17, out, out.length), "TS long inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[8], 16, out, out.length), "TS short in backing");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, out, 0), "TS outCap == 0");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, new byte[2], 5), "TS short out backing");
        out[0] = 9;
        checkEq(1, Mc264PortBeOps.handleHostCall(null, op, req, 16, out, out.length), "TS null adapter len");
        checkEq(0, out[0], "TS null adapter absent");

        check(Mc264PortBeOps.resolveTrialSpawner(null, null) == null, "TS resolve null level");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(null, null, null, 1), "TS encode null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(null, null, out, 0), "TS encode outCap 0");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(null, null, new byte[2], 4), "TS encode short out backing");
        out[0] = 7;
        checkEq(1, Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(null, null, out, 1), "TS encode null sl/be len");
        checkEq(0, out[0], "TS encode null sl/be absent");

        // Overflow-safe remaining-tick boundary matrix across all signed 64-bit extremes.
        long[][] cases = {
            { 0L, 0L, 0L },
            { 100L, 100L, 0L },
            { 99L, 100L, 0L },
            { Long.MIN_VALUE, 0L, 0L },
            { Long.MIN_VALUE, Long.MAX_VALUE, 0L },
            { 101L, 100L, 1L },
            { 36_100L, 100L, 36_000L },
            { Integer.MAX_VALUE, 0L, Integer.MAX_VALUE },
            { (long) Integer.MAX_VALUE + 1L, 0L, 0L },
            { Long.MAX_VALUE, 0L, 0L },
            { Long.MAX_VALUE, Long.MAX_VALUE, 0L },
            { Long.MAX_VALUE, Long.MAX_VALUE - 1L, 1L },
            { Long.MAX_VALUE, Long.MAX_VALUE - Integer.MAX_VALUE, Integer.MAX_VALUE },
            { Long.MAX_VALUE, Long.MAX_VALUE - Integer.MAX_VALUE - 1L, 0L },
            { 5L, -10L, 15L },
            { -5L, -10L, 5L },
            { -10L, -10L, 0L },
            { -11L, -10L, 0L },
            { (long) Integer.MAX_VALUE - 1L, -1L, Integer.MAX_VALUE },
            { Integer.MAX_VALUE, -1L, 0L },
            { Long.MAX_VALUE, -1L, 0L },
            { Long.MAX_VALUE, Long.MIN_VALUE, 0L },
            { 0L, Long.MIN_VALUE, 0L },
            { Long.MIN_VALUE, Long.MIN_VALUE, 0L },
            { Long.MIN_VALUE + 1L, Long.MIN_VALUE, 1L },
            { Long.MIN_VALUE + Integer.MAX_VALUE, Long.MIN_VALUE, Integer.MAX_VALUE },
            { Long.MIN_VALUE + Integer.MAX_VALUE + 1L, Long.MIN_VALUE, 0L },
        };
        for (long[] c : cases) {
            checkEq((int) c[2], Mc264PortBeOps.computeRemainingCooldownTicks(c[0], c[1]),
                "TS diff(" + c[0] + ", " + c[1] + ")");
        }

        // Bytecode audit: non-blocking, CHECK-only, reflection-free, NBT-free, config-free, mutation-free.
        try (java.io.InputStream is = Mc264PortBeOps.class.getResourceAsStream("Mc264PortBeOps.class")) {
            check(is != null, "TS Mc264PortBeOps.class readable");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            java.util.Set<String> forbidden = java.util.Set.of(
                "getChunk", "getChunkAt", "getUpdateTag", "store", "load", "pack", "apply",
                "activeConfig", "normalConfig", "ominousConfig", "getTargetCooldownLength",
                "getRequiredPlayerRange", "getOrCreateNextSpawnData", "getOrCreateDisplayEntity",
                "getDispensingItems", "isOminous", "setState", "markUpdated", "applyOminous",
                "removeOminous", "reset", "resetStatistics", "tickServer", "tickClient",
                "spawnMob", "ejectReward", "overrideEntityToSpawn", "overridePeacefulAndMobSpawnRule",
                "setPlayerDetector", "setChanged"
            );
            boolean sawGetChunkNow = false;
            boolean sawCheckType = false;
            boolean sawCooldownAcc = false;
            boolean sawCanSpawn = false;
            boolean sawGetState = false;
            boolean sawGetStateData = false;
            boolean sawGetGameTime = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if (!"resolveTrialSpawner".equals(mn)
                    && !"encodeTrialSpawnerCooldownTicks".equals(mn)
                    && !"hcTrialSpawnerCooldownTicks".equals(mn)
                    && !"computeRemainingCooldownTicks".equals(mn)) {
                    continue;
                }
                for (java.lang.classfile.CodeElement ce : mm.code().orElseThrow()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        String owner = ii.owner().asInternalName();
                        String name = ii.name().stringValue();
                        check(!owner.startsWith("java/lang/reflect/"), "TS no reflection in " + mn + ": " + owner);
                        check(!forbidden.contains(name)
                                && !name.startsWith("saveCustom")
                                && !name.startsWith("saveWith"),
                            "TS forbidden call in " + mn + ": " + owner + "." + name);
                        if ("getChunkNow".equals(name)) sawGetChunkNow = true;
                        if ("marrow$getCooldownEndsAt".equals(name)) sawCooldownAcc = true;
                        if ("canSpawnInLevel".equals(name)) sawCanSpawn = true;
                        if ("getState".equals(name)) sawGetState = true;
                        if ("getStateData".equals(name)) sawGetStateData = true;
                        if ("getGameTime".equals(name)) sawGetGameTime = true;
                    } else if (ce instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                        if ("net/minecraft/world/level/chunk/LevelChunk$EntityCreationType"
                                .equals(fi.owner().asInternalName())) {
                            check("CHECK".equals(fi.name().stringValue()),
                                "TS must only use EntityCreationType.CHECK, saw " + fi.name().stringValue());
                            sawCheckType = true;
                        }
                    }
                }
            }
            check(sawGetChunkNow, "TS resolveTrialSpawner uses getChunkNow");
            check(sawCheckType, "TS resolveTrialSpawner uses EntityCreationType.CHECK");
            check(sawCooldownAcc, "TS encode uses MarrowTrialSpawnerStateDataAccess getter");
            check(sawCanSpawn && sawGetState && sawGetStateData && sawGetGameTime,
                "TS encode checks getState, getStateData, canSpawnInLevel, and getGameTime");
        } catch (java.io.IOException e) {
            throw new AssertionError("[Mc264WorldOpsTest] TS bytecode audit failed", e);
        }
    }

    private static final class TrialSpawnerCooldownBootstrapChecks {
        private TrialSpawnerCooldownBootstrapChecks() {}

        private static final class SingleClassLoader extends ClassLoader {
            SingleClassLoader(ClassLoader parent) {
                super(parent);
            }

            Class<?> define(String binaryName, byte[] bytes) {
                return defineClass(binaryName, bytes, 0, bytes.length);
            }
        }

        private static final class TestStateData
            extends net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerStateData
            implements com.marrow.bridge.MarrowTrialSpawnerStateDataAccess {
            long cooldownEndsAtVal;

            @Override
            public long marrow$getCooldownEndsAt() {
                return cooldownEndsAtVal;
            }
        }

        private static final class StubChunk extends net.minecraft.world.level.chunk.LevelChunk {
            Map<net.minecraft.core.BlockPos, BlockState> states;
            Map<net.minecraft.core.BlockPos, net.minecraft.world.level.block.entity.BlockEntity> bes;
            boolean empty;

            StubChunk() {
                super(null, null);
            }

            @Override
            public boolean isEmpty() {
                return empty;
            }

            @Override
            public BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                return states.getOrDefault(pos, Blocks.AIR.defaultBlockState());
            }

            @Override
            public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(
                net.minecraft.core.BlockPos pos,
                net.minecraft.world.level.chunk.LevelChunk.EntityCreationType type
            ) {
                check(type == net.minecraft.world.level.chunk.LevelChunk.EntityCreationType.CHECK,
                    "TS must use EntityCreationType.CHECK");
                return bes.get(pos);
            }
        }

        private static final class StubChunkCache extends net.minecraft.server.level.ServerChunkCache {
            Map<Long, net.minecraft.world.level.chunk.LevelChunk> loaded;

            StubChunkCache() {
                super(null, null, null, null, null, null, 0, 0, false, null);
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkNow(int cx, int cz) {
                return loaded.get(net.minecraft.world.level.ChunkPos.pack(cx, cz));
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkAccess getChunk(
                int cx, int cz, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load
            ) {
                throw new AssertionError("TS unexpected synchronous getChunk(" + cx + ", " + cz + ")");
            }
        }

        private static final class StubLevel extends net.minecraft.server.level.ServerLevel {
            StubChunkCache cache;
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimKey;
            net.minecraft.world.level.gamerules.GameRules rules;
            net.minecraft.world.Difficulty difficulty;
            long gameTime;
            int blockEntityChangedCalls;

            StubLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override public net.minecraft.server.level.ServerChunkCache getChunkSource() { return cache; }
            @Override public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension() { return dimKey; }
            @Override public net.minecraft.world.level.gamerules.GameRules getGameRules() { return rules; }
            @Override public net.minecraft.world.Difficulty getDifficulty() { return difficulty; }
            @Override public long getGameTime() { return gameTime; }
            @Override public int getMinY() { return -64; }
            @Override public int getHeight() { return 384; }

            @Override
            public void blockEntityChanged(net.minecraft.core.BlockPos pos) {
                blockEntityChangedCalls++;
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkAt(net.minecraft.core.BlockPos pos) {
                throw new AssertionError("TS unexpected getChunkAt(" + pos + ")");
            }
        }

        private static final class StubServer extends net.minecraft.server.dedicated.DedicatedServer {
            net.minecraft.core.RegistryAccess.Frozen regAccess;

            StubServer() {
                super(null, null, null, null, java.util.Optional.empty(), null, null, null, null, null);
            }

            @Override
            public net.minecraft.core.RegistryAccess.Frozen registryAccess() {
                return regAccess;
            }
        }

        private static net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity makeSpawner(
            net.minecraft.core.BlockPos pos, BlockState state, TestStateData data
        ) throws Exception {
            net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity be =
                new net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity(pos, state);
            ContainerInUseBootstrapChecks.setField(
                be.getTrialSpawner(),
                net.minecraft.world.level.block.entity.trialspawner.TrialSpawner.class,
                "data",
                data);
            return be;
        }

        private static void checkAbsent(int len, byte[] out, String label) {
            checkEq(1, len, label + " len");
            checkEq(0, out[0], label + " absent tag");
        }

        private static void checkPresent(int len, byte[] out, int expectedTicks, String label) {
            checkEq(com.marrow.hostcore.HostCallCodec.TRIAL_SPAWNER_COOLDOWN_TICKS_RESP_WIRE_BYTES, len, label + " len");
            checkEq(1, out[0] & 0xFF, label + " present tag");
            checkEq(expectedTicks, com.marrow.hostcore.HostCallCodec.getLe32(out, 1), label + " ticks");
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] TrialSpawnerCooldownBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            final int op = com.marrow.hostcore.HostCallCodec.HC_TRIAL_SPAWNER_COOLDOWN_TICKS;
            final int respBytes = com.marrow.hostcore.HostCallCodec.TRIAL_SPAWNER_COOLDOWN_TICKS_RESP_WIRE_BYTES;
            net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(2, 64, 3);
            BlockState cooldownState = Blocks.TRIAL_SPAWNER.defaultBlockState()
                .setValue(net.minecraft.world.level.block.TrialSpawnerBlock.STATE,
                    net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerState.COOLDOWN);
            BlockState ominousCooldownState = cooldownState
                .setValue(net.minecraft.world.level.block.TrialSpawnerBlock.OMINOUS, true);

            // 1. Vanilla TrialSpawnerBlock produces TrialSpawnerBlockEntity.
            check(((net.minecraft.world.level.block.TrialSpawnerBlock) Blocks.TRIAL_SPAWNER)
                    .newBlockEntity(pos, cooldownState)
                    instanceof net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity,
                "TS block creates TrialSpawnerBlockEntity");

            // 2. Real Mc264Hooks-patched 26.4.1 TrialSpawnerStateData exposes cooldownEndsAt via bridge interface.
            ClassLoader baseCl =
                net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerStateData.class.getClassLoader();
            byte[] rawBytes;
            try (java.io.InputStream in = baseCl.getResourceAsStream(
                com.marrow.hostcore.Mc264Hooks.CLS_TRIAL_SPAWNER_STATE_DATA + ".class")) {
                check(in != null, "TS TrialSpawnerStateData.class resource present");
                rawBytes = in.readAllBytes();
            }
            byte[] patchedBytes = com.marrow.hostcore.Mc264Hooks.patchClass(
                com.marrow.hostcore.Mc264Hooks.CLS_TRIAL_SPAWNER_STATE_DATA,
                rawBytes,
                true,
                com.marrow.hostcore.ClassFileHooker.resolverFor(baseCl));
            check(patchedBytes != null, "TS Mc264Hooks patches real TrialSpawnerStateData on dedicated server");
            SingleClassLoader tsLoader = new SingleClassLoader(baseCl);
            Class<?> patchedCls = tsLoader.define(
                "net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerStateData", patchedBytes);
            Object patchedData = patchedCls.getConstructor().newInstance();
            check(patchedData instanceof com.marrow.bridge.MarrowTrialSpawnerStateDataAccess,
                "TS patched TrialSpawnerStateData implements MarrowTrialSpawnerStateDataAccess");
            com.marrow.bridge.MarrowTrialSpawnerStateDataAccess acc =
                (com.marrow.bridge.MarrowTrialSpawnerStateDataAccess) patchedData;
            for (long probe : new long[] { 0L, 1L, 36_000L, 1_234_567_890_123L, Long.MAX_VALUE, Long.MIN_VALUE }) {
                ContainerInUseBootstrapChecks.setField(patchedData, patchedCls, "cooldownEndsAt", probe);
                checkEq(probe, acc.marrow$getCooldownEndsAt(), "TS patched getter returns " + probe);
            }

            // 3. Direct encodeTrialSpawnerCooldownTicks + end-to-end handleHostCall over stub ServerLevel.
            Object unsafe = ContainerInUseBootstrapChecks.getUnsafe();
            StubLevel overworld = ContainerInUseBootstrapChecks.alloc(unsafe, StubLevel.class);
            overworld.dimKey = net.minecraft.world.level.Level.OVERWORLD;
            overworld.rules = new net.minecraft.world.level.gamerules.GameRules(
                net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS);
            overworld.rules.set(net.minecraft.world.level.gamerules.GameRules.SPAWNER_BLOCKS_WORK, Boolean.TRUE, null);
            overworld.rules.set(net.minecraft.world.level.gamerules.GameRules.SPAWN_MOBS, Boolean.TRUE, null);
            overworld.difficulty = net.minecraft.world.Difficulty.NORMAL;
            overworld.gameTime = 1_000L;

            TestStateData data = new TestStateData();
            data.cooldownEndsAtVal = 37_000L;
            net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity tsBe =
                makeSpawner(pos, cooldownState, data);
            byte[] out = new byte[respBytes];

            checkPresent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, respBytes),
                out, 36_000, "TS normal cooldown");
            checkEq(37_000L, data.cooldownEndsAtVal, "TS cooldownEndsAt untouched");
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, respBytes - 1),
                "TS outCap 4 too small when present");

            // Ominous cooldown at negative coords.
            net.minecraft.core.BlockPos negPos = new net.minecraft.core.BlockPos(-1, -16, -1);
            TestStateData negData = new TestStateData();
            negData.cooldownEndsAtVal = 1_001L;
            net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity ominousBe =
                makeSpawner(negPos, ominousCooldownState, negData);
            checkPresent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, ominousBe, out, respBytes),
                out, 1, "TS ominous cooldown 1 tick");

            // Boundary, expired, and overflow intervals through encodeTrialSpawnerCooldownTicks.
            data.cooldownEndsAtVal = 1_000L + Integer.MAX_VALUE;
            checkPresent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, respBytes),
                out, Integer.MAX_VALUE, "TS max i32");
            data.cooldownEndsAtVal = 1_000L + Integer.MAX_VALUE + 1L;
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, 1),
                out, "TS i32.MAX + 1");
            data.cooldownEndsAtVal = 1_000L;
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, 1),
                out, "TS exact expiry");
            data.cooldownEndsAtVal = 999L;
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, 1),
                out, "TS past expiry");
            overworld.gameTime = -10L;
            data.cooldownEndsAtVal = 5L;
            checkPresent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, respBytes),
                out, 15, "TS negative now crossing zero");
            data.cooldownEndsAtVal = Long.MAX_VALUE;
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, respBytes),
                out, "TS negative now overflow");
            overworld.gameTime = Long.MIN_VALUE;
            data.cooldownEndsAtVal = Long.MAX_VALUE;
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, respBytes),
                out, "TS MIN to MAX overflow");
            data.cooldownEndsAtVal = Long.MIN_VALUE + 7L;
            checkPresent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, respBytes),
                out, 7, "TS near Long.MIN_VALUE");
            overworld.gameTime = 1_000L;
            data.cooldownEndsAtVal = 37_000L;

            // Every non-COOLDOWN state returns absent.
            for (net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerState st
                : net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerState.values()) {
                if (st == net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerState.COOLDOWN) {
                    continue;
                }
                BlockState otherState = Blocks.TRIAL_SPAWNER.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.TrialSpawnerBlock.STATE, st);
                net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity otherBe =
                    makeSpawner(pos, otherState, data);
                out[0] = 9;
                checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, otherBe, out, respBytes),
                    out, "TS state " + st);
            }

            // canSpawnInLevel gates: PEACEFUL, SPAWN_MOBS=false, SPAWNER_BLOCKS_WORK=false, and override.
            overworld.difficulty = net.minecraft.world.Difficulty.PEACEFUL;
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, respBytes),
                out, "TS peaceful");
            overworld.difficulty = net.minecraft.world.Difficulty.HARD;
            overworld.rules.set(net.minecraft.world.level.gamerules.GameRules.SPAWN_MOBS, Boolean.FALSE, null);
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, tsBe, out, respBytes),
                out, "TS SPAWN_MOBS false");

            net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity overrideBe =
                makeSpawner(pos, cooldownState, data);
            ContainerInUseBootstrapChecks.setField(
                overrideBe.getTrialSpawner(),
                net.minecraft.world.level.block.entity.trialspawner.TrialSpawner.class,
                "overridePeacefulAndMobSpawnRule",
                Boolean.TRUE);
            overworld.difficulty = net.minecraft.world.Difficulty.PEACEFUL;
            checkPresent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, overrideBe, out, respBytes),
                out, 36_000, "TS override peaceful and SPAWN_MOBS");
            overworld.rules.set(net.minecraft.world.level.gamerules.GameRules.SPAWNER_BLOCKS_WORK, Boolean.FALSE, null);
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, overrideBe, out, respBytes),
                out, "TS SPAWNER_BLOCKS_WORK false even with override");
            overworld.rules.set(net.minecraft.world.level.gamerules.GameRules.SPAWNER_BLOCKS_WORK, Boolean.TRUE, null);
            overworld.rules.set(net.minecraft.world.level.gamerules.GameRules.SPAWN_MOBS, Boolean.TRUE, null);
            overworld.difficulty = net.minecraft.world.Difficulty.NORMAL;

            // Unpatched, null data, null spawner, and wrong BE types return absent.
            net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity unpatched =
                new net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity(pos, cooldownState);
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, unpatched, out, respBytes),
                out, "TS unpatched");
            net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity nullDataBe =
                makeSpawner(pos, cooldownState, null);
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, nullDataBe, out, respBytes),
                out, "TS null data");
            net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity nullSpawnerBe =
                new net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity(pos, cooldownState);
            ContainerInUseBootstrapChecks.setField(nullSpawnerBe,
                net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity.class, "trialSpawner", null);
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, nullSpawnerBe, out, respBytes),
                out, "TS null spawner");
            net.minecraft.world.level.block.entity.ChestBlockEntity chest =
                new net.minecraft.world.level.block.entity.ChestBlockEntity(pos, Blocks.CHEST.defaultBlockState());
            net.minecraft.world.level.block.entity.SpawnerBlockEntity mobSpawner =
                new net.minecraft.world.level.block.entity.SpawnerBlockEntity(pos, Blocks.SPAWNER.defaultBlockState());
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, chest, out, respBytes),
                out, "TS chest");
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeTrialSpawnerCooldownTicks(overworld, mobSpawner, out, respBytes),
                out, "TS mob spawner");

            // End-to-end Mc264BlockOps -> Mc264PortBeOps dispatch.
            java.nio.file.Path tmpDir = java.nio.file.Files.createTempDirectory("marrow-wops-ts-");
            HostCoreRuntime rt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpDir, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter ad = new Mc264Adapter(rt);
                StubChunk chunk00 = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                chunk00.states = new HashMap<>();
                chunk00.bes = new HashMap<>();
                chunk00.states.put(pos, cooldownState);
                chunk00.bes.put(pos, tsBe);

                net.minecraft.core.BlockPos stonePos = new net.minecraft.core.BlockPos(3, 64, 3);
                chunk00.states.put(stonePos, Blocks.STONE.defaultBlockState());
                net.minecraft.core.BlockPos chestPos = new net.minecraft.core.BlockPos(4, 64, 3);
                chunk00.states.put(chestPos, Blocks.CHEST.defaultBlockState());
                chunk00.bes.put(chestPos, chest);
                net.minecraft.core.BlockPos spawnerPos = new net.minecraft.core.BlockPos(5, 64, 3);
                chunk00.states.put(spawnerPos, Blocks.SPAWNER.defaultBlockState());
                chunk00.bes.put(spawnerPos, mobSpawner);
                net.minecraft.core.BlockPos remPos = new net.minecraft.core.BlockPos(6, 64, 3);
                net.minecraft.world.level.block.entity.TrialSpawnerBlockEntity remBe =
                    makeSpawner(remPos, cooldownState, data);
                remBe.setRemoved();
                chunk00.states.put(remPos, cooldownState);
                chunk00.bes.put(remPos, remBe);
                net.minecraft.core.BlockPos unpatchedPos = new net.minecraft.core.BlockPos(7, 64, 3);
                chunk00.states.put(unpatchedPos, cooldownState);
                chunk00.bes.put(unpatchedPos, unpatched);
                net.minecraft.core.BlockPos activePos = new net.minecraft.core.BlockPos(8, 64, 3);
                BlockState activeState = Blocks.TRIAL_SPAWNER.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.TrialSpawnerBlock.STATE,
                        net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerState.ACTIVE);
                chunk00.states.put(activePos, activeState);
                chunk00.bes.put(activePos, makeSpawner(activePos, activeState, data));

                StubChunk chunkNeg = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                chunkNeg.states = new HashMap<>();
                chunkNeg.bes = new HashMap<>();
                chunkNeg.states.put(negPos, ominousCooldownState);
                chunkNeg.bes.put(negPos, ominousBe);

                StubChunk emptyChunk = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                emptyChunk.states = new HashMap<>();
                emptyChunk.bes = new HashMap<>();
                emptyChunk.empty = true;

                StubChunkCache cache = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunkCache.class);
                cache.loaded = new HashMap<>();
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(0, 0), chunk00);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(-1, -1), chunkNeg);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(2, 0), emptyChunk);
                overworld.cache = cache;

                byte[] reqNormal = trialSpawnerReq(0, 2, 64, 3);
                out[0] = 9;
                checkAbsent(Mc264BlockOps.handleHostCall(ad, op, reqNormal, 16, out, respBytes),
                    out, "TS null server");

                StubServer srv = ContainerInUseBootstrapChecks.alloc(unsafe, StubServer.class);
                srv.regAccess = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "levels", Map.of(net.minecraft.world.level.Level.OVERWORLD, overworld));
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", new Thread("marrow-ts-other-thread"));
                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "server", srv);

                out[0] = 9;
                checkAbsent(Mc264BlockOps.handleHostCall(ad, op, reqNormal, 16, out, respBytes),
                    out, "TS off-thread");

                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", Thread.currentThread());
                int changedBefore = overworld.blockEntityChangedCalls;
                checkPresent(Mc264BlockOps.handleHostCall(ad, op, reqNormal, 16, out, respBytes),
                    out, 36_000, "TS e2e normal");
                checkPresent(Mc264BlockOps.handleHostCall(ad, op, trialSpawnerReq(0, -1, -16, -1), 16, out, respBytes),
                    out, 1, "TS e2e negative coords");
                checkEq(changedBefore, overworld.blockEntityChangedCalls, "TS read never marks BE changed");

                int[][] absentCoords = {
                    { 0, 0, 64, 0 },           // air
                    { 0, 3, 64, 3 },           // stone
                    { 0, 4, 64, 3 },           // chest
                    { 0, 5, 64, 3 },           // regular mob spawner
                    { 0, 6, 64, 3 },           // removed trial spawner
                    { 0, 7, 64, 3 },           // unpatched trial spawner
                    { 0, 8, 64, 3 },           // ACTIVE trial spawner
                    { 0, 32, 64, 0 },          // empty chunk (2, 0)
                    { 0, 160, 64, 160 },       // unloaded chunk (10, 10)
                    { 0, 2, -65, 3 },          // below minY
                    { 0, 2, 320, 3 },          // at/above maxY
                    { 0, 30_000_001, 64, 3 },  // out-of-bounds X
                    { 0, 2, 64, -30_000_001 }, // out-of-bounds Z
                    { -1, 2, 64, 3 },          // unregistered nether
                    { 999, 2, 64, 3 },         // unknown dim
                };
                for (int[] c : absentCoords) {
                    out[0] = 9;
                    checkAbsent(Mc264BlockOps.handleHostCall(ad, op,
                            trialSpawnerReq(c[0], c[1], c[2], c[3]), 16, out, respBytes),
                        out, "TS absent (" + c[0] + "," + c[1] + "," + c[2] + "," + c[3] + ")");
                }

                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopping", true);
                out[0] = 9;
                checkAbsent(Mc264BlockOps.handleHostCall(ad, op, reqNormal, 16, out, respBytes),
                    out, "TS stopping");

                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopping", false);
                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopped", true);
                out[0] = 9;
                checkAbsent(Mc264BlockOps.handleHostCall(ad, op, reqNormal, 16, out, respBytes),
                    out, "TS stopped");
            } finally {
                rt.shutdown();
                try {
                    java.nio.file.Files.deleteIfExists(tmpDir);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
            }
        }
    }

    private static byte[] comparatorOutputReq(int dim, int x, int y, int z) {
        byte[] req = new byte[com.marrow.hostcore.HostCallCodec.COMPARATOR_OUTPUT_SIGNAL_REQ_WIRE_BYTES];
        com.marrow.hostcore.HostCallCodec.putLe32(req, 0, dim);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 4, x);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 8, y);
        com.marrow.hostcore.HostCallCodec.putLe32(req, 12, z);
        return req;
    }

    private static void testComparatorOutputSignalPure() {
        final int op = com.marrow.hostcore.HostCallCodec.HC_COMPARATOR_OUTPUT_SIGNAL;
        final int respBytes = com.marrow.hostcore.HostCallCodec.COMPARATOR_OUTPUT_SIGNAL_RESP_WIRE_BYTES;
        checkEq(183, op, "HC_COMPARATOR_OUTPUT_SIGNAL == 183");
        check(com.marrow.hostcore.HostCallCodec.isHostCallOp(op), "HC_COMPARATOR_OUTPUT_SIGNAL in HostCallCodec range");
        checkEq(16, com.marrow.hostcore.HostCallCodec.COMPARATOR_OUTPUT_SIGNAL_REQ_WIRE_BYTES, "CO req wire bytes == 16");
        checkEq(2, respBytes, "CO resp wire bytes == 2");
        checkEq(15, com.marrow.hostcore.HostCallCodec.COMPARATOR_OUTPUT_SIGNAL_MAX, "CO max == 15");

        byte[] req = comparatorOutputReq(0, 1, 64, 2);
        byte[] out = new byte[respBytes];
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, null, 16, out, out.length), "CO null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, null, out.length), "CO null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, req, 15, out, out.length), "CO short inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[17], 17, out, out.length), "CO long inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264PortBeOps.handleHostCall(null, op, new byte[8], 16, out, out.length), "CO short in backing");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, out, 0), "CO outCap == 0");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.handleHostCall(null, op, req, 16, new byte[1], 2), "CO short out backing");
        out[0] = 9;
        checkEq(1, Mc264PortBeOps.handleHostCall(null, op, req, 16, out, out.length), "CO null adapter len");
        checkEq(0, out[0], "CO null adapter absent");

        check(Mc264PortBeOps.resolveComparator(null, null) == null, "CO resolve null level");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeComparatorOutputSignal(null, null, 1), "CO encode null out");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeComparatorOutputSignal(null, out, 0), "CO encode outCap 0");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264PortBeOps.encodeComparatorOutputSignal(null, new byte[1], 2), "CO encode short out backing");
        out[0] = 7;
        checkEq(1, Mc264PortBeOps.encodeComparatorOutputSignal(null, out, 1), "CO encode null be len");
        checkEq(0, out[0], "CO encode null be absent");

        // Verify 26.4.1 ComparatorBlockEntity exposes public getOutputSignal()I and does not sync to clients.
        try (java.io.InputStream is = Mc264WorldOpsTest.class.getClassLoader()
            .getResourceAsStream("net/minecraft/world/level/block/entity/ComparatorBlockEntity.class")) {
            check(is != null, "CO ComparatorBlockEntity.class readable");
            java.lang.classfile.ClassModel cbe = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean hasPublicGetter = cbe.methods().stream().anyMatch(mm ->
                "getOutputSignal".equals(mm.methodName().stringValue())
                    && "()I".equals(mm.methodType().stringValue())
                    && mm.flags().has(java.lang.reflect.AccessFlag.PUBLIC));
            boolean overridesSync = cbe.methods().stream().anyMatch(mm -> {
                String n = mm.methodName().stringValue();
                return "getUpdatePacket".equals(n) || "getUpdateTag".equals(n);
            });
            check(hasPublicGetter, "CO ComparatorBlockEntity.getOutputSignal()I is public");
            check(!overridesSync, "CO ComparatorBlockEntity does not override getUpdatePacket/getUpdateTag");
        } catch (java.io.IOException e) {
            throw new AssertionError("[Mc264WorldOpsTest] CO ComparatorBlockEntity audit failed", e);
        }

        // Bytecode audit: non-blocking, CHECK-only, reflection-free, NBT-free, neighbor-update-free, mutation-free.
        try (java.io.InputStream is = Mc264PortBeOps.class.getResourceAsStream("Mc264PortBeOps.class")) {
            check(is != null, "CO Mc264PortBeOps.class readable");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            java.util.Set<String> forbidden = java.util.Set.of(
                "getChunk", "getChunkAt", "getUpdateTag", "getUpdatePacket",
                "saveAdditional", "loadAdditional", "setOutputSignal", "setChanged",
                "setBlock", "updateNeighborsAt", "updateNeighbourForOutputSignal",
                "neighborChanged", "refreshOutputState", "calculateOutputSignal",
                "getAnalogOutputSignal", "getSignal", "getDirectSignal", "scheduleTick"
            );
            boolean sawGetChunkNow = false;
            boolean sawCheckType = false;
            boolean sawGetOutputSignal = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if (!"resolveComparator".equals(mn)
                    && !"encodeComparatorOutputSignal".equals(mn)
                    && !"hcComparatorOutputSignal".equals(mn)) {
                    continue;
                }
                for (java.lang.classfile.CodeElement ce : mm.code().orElseThrow()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        String owner = ii.owner().asInternalName();
                        String name = ii.name().stringValue();
                        check(!owner.startsWith("java/lang/reflect/"), "CO no reflection in " + mn + ": " + owner);
                        check(!forbidden.contains(name)
                                && !name.startsWith("saveCustom")
                                && !name.startsWith("saveWith"),
                            "CO forbidden call in " + mn + ": " + owner + "." + name);
                        if ("getChunkNow".equals(name)) sawGetChunkNow = true;
                        if ("getOutputSignal".equals(name)
                            && "net/minecraft/world/level/block/entity/ComparatorBlockEntity".equals(owner)) {
                            sawGetOutputSignal = true;
                        }
                    } else if (ce instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                        if ("net/minecraft/world/level/chunk/LevelChunk$EntityCreationType"
                                .equals(fi.owner().asInternalName())) {
                            check("CHECK".equals(fi.name().stringValue()),
                                "CO must only use EntityCreationType.CHECK, saw " + fi.name().stringValue());
                            sawCheckType = true;
                        }
                    }
                }
            }
            check(sawGetChunkNow, "CO resolveComparator uses getChunkNow");
            check(sawCheckType, "CO resolveComparator uses EntityCreationType.CHECK");
            check(sawGetOutputSignal, "CO encode invokes ComparatorBlockEntity.getOutputSignal");
        } catch (java.io.IOException e) {
            throw new AssertionError("[Mc264WorldOpsTest] CO bytecode audit failed", e);
        }
    }

    private static final class ComparatorOutputSignalBootstrapChecks {
        private ComparatorOutputSignalBootstrapChecks() {}

        private static final class StubChunk extends net.minecraft.world.level.chunk.LevelChunk {
            Map<net.minecraft.core.BlockPos, BlockState> states;
            Map<net.minecraft.core.BlockPos, net.minecraft.world.level.block.entity.BlockEntity> bes;
            boolean empty;

            StubChunk() {
                super(null, null);
            }

            @Override
            public boolean isEmpty() {
                return empty;
            }

            @Override
            public BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                return states.getOrDefault(pos, Blocks.AIR.defaultBlockState());
            }

            @Override
            public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(
                net.minecraft.core.BlockPos pos,
                net.minecraft.world.level.chunk.LevelChunk.EntityCreationType type
            ) {
                check(type == net.minecraft.world.level.chunk.LevelChunk.EntityCreationType.CHECK,
                    "CO must use EntityCreationType.CHECK");
                return bes.get(pos);
            }
        }

        private static final class StubChunkCache extends net.minecraft.server.level.ServerChunkCache {
            Map<Long, net.minecraft.world.level.chunk.LevelChunk> loaded;

            StubChunkCache() {
                super(null, null, null, null, null, null, 0, 0, false, null);
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkNow(int cx, int cz) {
                return loaded.get(net.minecraft.world.level.ChunkPos.pack(cx, cz));
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkAccess getChunk(
                int cx, int cz, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load
            ) {
                throw new AssertionError("CO unexpected synchronous getChunk(" + cx + ", " + cz + ")");
            }
        }

        private static final class StubLevel extends net.minecraft.server.level.ServerLevel {
            StubChunkCache cache;
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimKey;
            int blockEntityChangedCalls;
            int neighborUpdateCalls;

            StubLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override public net.minecraft.server.level.ServerChunkCache getChunkSource() { return cache; }
            @Override public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension() { return dimKey; }
            @Override public int getMinY() { return -64; }
            @Override public int getHeight() { return 384; }

            @Override
            public void blockEntityChanged(net.minecraft.core.BlockPos pos) {
                blockEntityChangedCalls++;
            }

            @Override
            public void updateNeighbourForOutputSignal(net.minecraft.core.BlockPos pos, Block block) {
                neighborUpdateCalls++;
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkAt(net.minecraft.core.BlockPos pos) {
                throw new AssertionError("CO unexpected getChunkAt(" + pos + ")");
            }
        }

        private static final class StubServer extends net.minecraft.server.dedicated.DedicatedServer {
            net.minecraft.core.RegistryAccess.Frozen regAccess;

            StubServer() {
                super(null, null, null, null, java.util.Optional.empty(), null, null, null, null, null);
            }

            @Override
            public net.minecraft.core.RegistryAccess.Frozen registryAccess() {
                return regAccess;
            }
        }

        private static void checkAbsent(int len, byte[] out, String label) {
            checkEq(1, len, label + " len");
            checkEq(0, out[0] & 0xFF, label + " absent tag");
        }

        private static void checkPresent(int len, byte[] out, int expectedSignal, String label) {
            checkEq(com.marrow.hostcore.HostCallCodec.COMPARATOR_OUTPUT_SIGNAL_RESP_WIRE_BYTES, len, label + " len");
            checkEq(1, out[0] & 0xFF, label + " present tag");
            checkEq(expectedSignal, out[1] & 0xFF, label + " signal");
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] ComparatorOutputSignalBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            final int op = com.marrow.hostcore.HostCallCodec.HC_COMPARATOR_OUTPUT_SIGNAL;
            final int respBytes = com.marrow.hostcore.HostCallCodec.COMPARATOR_OUTPUT_SIGNAL_RESP_WIRE_BYTES;
            net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(2, 64, 3);
            BlockState compareOff = Blocks.COMPARATOR.defaultBlockState();
            BlockState subtractOn = compareOff
                .setValue(net.minecraft.world.level.block.ComparatorBlock.MODE,
                    net.minecraft.world.level.block.state.properties.ComparatorMode.SUBTRACT)
                .setValue(net.minecraft.world.level.block.ComparatorBlock.POWERED, true);

            // 1. Vanilla ComparatorBlock creates ComparatorBlockEntity defaulting to 0.
            net.minecraft.world.level.block.entity.BlockEntity created =
                ((net.minecraft.world.level.block.ComparatorBlock) Blocks.COMPARATOR).newBlockEntity(pos, compareOff);
            check(created instanceof net.minecraft.world.level.block.entity.ComparatorBlockEntity,
                "CO block creates ComparatorBlockEntity");
            net.minecraft.world.level.block.entity.ComparatorBlockEntity comp =
                (net.minecraft.world.level.block.entity.ComparatorBlockEntity) created;
            checkEq(0, comp.getOutputSignal(), "CO default output is 0");

            byte[] out = new byte[respBytes];
            // 2. Genuine 0..=15 all encode as [1, v]; outCap 1 fails with HC_ERR_TOO_SMALL even for 0.
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264PortBeOps.encodeComparatorOutputSignal(comp, out, 1),
                "CO outCap 1 too small when present (0)");
            for (int v = 0; v <= 15; v++) {
                comp.setOutputSignal(v);
                out[0] = 9;
                out[1] = 99;
                checkPresent(Mc264PortBeOps.encodeComparatorOutputSignal(comp, out, respBytes),
                    out, v, "CO signal " + v);
            }

            // 3. Out-of-range stored ints clamp to 0..=15 without mutating the backing field.
            int[][] clampCases = {
                { -1, 0 },
                { Integer.MIN_VALUE, 0 },
                { 16, 15 },
                { 99, 15 },
                { Integer.MAX_VALUE, 15 },
            };
            for (int[] c : clampCases) {
                comp.setOutputSignal(c[0]);
                checkPresent(Mc264PortBeOps.encodeComparatorOutputSignal(comp, out, respBytes),
                    out, c[1], "CO clamp " + c[0]);
                checkEq(c[0], comp.getOutputSignal(), "CO backing field untouched for " + c[0]);
            }
            comp.setOutputSignal(0);

            // 4. Subtract-mode powered comparator still reports exact stored value (including 0 mid-transition).
            net.minecraft.core.BlockPos negPos = new net.minecraft.core.BlockPos(-1, -16, -1);
            net.minecraft.world.level.block.entity.ComparatorBlockEntity subComp =
                new net.minecraft.world.level.block.entity.ComparatorBlockEntity(negPos, subtractOn);
            subComp.setOutputSignal(0);
            checkPresent(Mc264PortBeOps.encodeComparatorOutputSignal(subComp, out, respBytes),
                out, 0, "CO subtract powered stored 0");
            subComp.setOutputSignal(15);
            checkPresent(Mc264PortBeOps.encodeComparatorOutputSignal(subComp, out, respBytes),
                out, 15, "CO subtract powered stored 15");

            // 5. Removed and non-comparator block entities return 1 B absent (even with outCap == 1).
            net.minecraft.world.level.block.entity.ComparatorBlockEntity remComp =
                new net.minecraft.world.level.block.entity.ComparatorBlockEntity(pos, compareOff);
            remComp.setOutputSignal(9);
            remComp.setRemoved();
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeComparatorOutputSignal(remComp, out, 1), out, "CO removed");
            net.minecraft.world.level.block.entity.ChestBlockEntity chest =
                new net.minecraft.world.level.block.entity.ChestBlockEntity(pos, Blocks.CHEST.defaultBlockState());
            net.minecraft.world.level.block.entity.FurnaceBlockEntity furnace =
                new net.minecraft.world.level.block.entity.FurnaceBlockEntity(pos, Blocks.FURNACE.defaultBlockState());
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeComparatorOutputSignal(chest, out, respBytes), out, "CO chest");
            out[0] = 9;
            checkAbsent(Mc264PortBeOps.encodeComparatorOutputSignal(furnace, out, respBytes), out, "CO furnace");

            // 6. End-to-end Mc264BlockOps -> Mc264PortBeOps dispatch over stub ServerLevel.
            Object unsafe = ContainerInUseBootstrapChecks.getUnsafe();
            java.nio.file.Path tmpDir = java.nio.file.Files.createTempDirectory("marrow-wops-co-");
            HostCoreRuntime rt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpDir, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter ad = new Mc264Adapter(rt);
                StubChunk chunk00 = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                chunk00.states = new HashMap<>();
                chunk00.bes = new HashMap<>();
                chunk00.states.put(pos, compareOff);
                chunk00.bes.put(pos, comp);

                chunk00.states.put(new net.minecraft.core.BlockPos(3, 64, 3), Blocks.STONE.defaultBlockState());
                chunk00.states.put(new net.minecraft.core.BlockPos(4, 64, 3), Blocks.REPEATER.defaultBlockState());
                chunk00.states.put(new net.minecraft.core.BlockPos(5, 64, 3), Blocks.REDSTONE_WIRE.defaultBlockState());
                net.minecraft.core.BlockPos chestPos = new net.minecraft.core.BlockPos(6, 64, 3);
                chunk00.states.put(chestPos, Blocks.CHEST.defaultBlockState());
                chunk00.bes.put(chestPos, chest);
                net.minecraft.core.BlockPos remPos = new net.minecraft.core.BlockPos(7, 64, 3);
                chunk00.states.put(remPos, compareOff);
                chunk00.bes.put(remPos, remComp);
                // Comparator blockstate whose BE is missing: CHECK must return null without creating one.
                chunk00.states.put(new net.minecraft.core.BlockPos(8, 64, 3), compareOff);

                StubChunk chunkNeg = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                chunkNeg.states = new HashMap<>();
                chunkNeg.bes = new HashMap<>();
                chunkNeg.states.put(negPos, subtractOn);
                chunkNeg.bes.put(negPos, subComp);

                StubChunk emptyChunk = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
                emptyChunk.states = new HashMap<>();
                emptyChunk.bes = new HashMap<>();
                emptyChunk.empty = true;

                StubChunkCache cache = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunkCache.class);
                cache.loaded = new HashMap<>();
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(0, 0), chunk00);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(-1, -1), chunkNeg);
                cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(2, 0), emptyChunk);

                StubLevel overworld = ContainerInUseBootstrapChecks.alloc(unsafe, StubLevel.class);
                overworld.cache = cache;
                overworld.dimKey = net.minecraft.world.level.Level.OVERWORLD;

                byte[] reqPos = comparatorOutputReq(0, 2, 64, 3);
                out[0] = 9;
                checkAbsent(Mc264BlockOps.handleHostCall(ad, op, reqPos, 16, out, respBytes), out, "CO null server");

                StubServer srv = ContainerInUseBootstrapChecks.alloc(unsafe, StubServer.class);
                srv.regAccess = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "levels", Map.of(net.minecraft.world.level.Level.OVERWORLD, overworld));
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", new Thread("marrow-co-other-thread"));
                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "server", srv);

                out[0] = 9;
                checkAbsent(Mc264BlockOps.handleHostCall(ad, op, reqPos, 16, out, respBytes), out, "CO off-thread");

                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", Thread.currentThread());
                checkPresent(Mc264BlockOps.handleHostCall(ad, op, reqPos, 16, out, respBytes),
                    out, 0, "CO e2e genuine 0");
                comp.setOutputSignal(15);
                checkPresent(Mc264BlockOps.handleHostCall(ad, op, reqPos, 16, out, respBytes),
                    out, 15, "CO e2e 15");
                comp.setOutputSignal(6);
                checkPresent(Mc264BlockOps.handleHostCall(ad, op, reqPos, 16, out, respBytes),
                    out, 6, "CO e2e 6");
                comp.setOutputSignal(0);
                checkPresent(Mc264BlockOps.handleHostCall(ad, op, reqPos, 16, out, respBytes),
                    out, 0, "CO e2e transition to 0");
                checkPresent(Mc264BlockOps.handleHostCall(ad, op, comparatorOutputReq(0, -1, -16, -1), 16, out, respBytes),
                    out, 15, "CO e2e negative coords");

                // Target replacement: comparator -> repeater -> chest -> fresh comparator (0).
                chunk00.states.put(pos, Blocks.REPEATER.defaultBlockState());
                chunk00.bes.remove(pos);
                out[0] = 9;
                checkAbsent(Mc264BlockOps.handleHostCall(ad, op, reqPos, 16, out, respBytes),
                    out, "CO replaced with repeater");
                chunk00.states.put(pos, Blocks.CHEST.defaultBlockState());
                chunk00.bes.put(pos, chest);
                out[0] = 9;
                checkAbsent(Mc264BlockOps.handleHostCall(ad, op, reqPos, 16, out, respBytes),
                    out, "CO replaced with chest");
                net.minecraft.world.level.block.entity.ComparatorBlockEntity fresh =
                    new net.minecraft.world.level.block.entity.ComparatorBlockEntity(pos, compareOff);
                chunk00.states.put(pos, compareOff);
                chunk00.bes.put(pos, fresh);
                checkPresent(Mc264BlockOps.handleHostCall(ad, op, reqPos, 16, out, respBytes),
                    out, 0, "CO replaced with fresh comparator");

                int[][] absentCoords = {
                    { 0, 0, 64, 0 },           // air
                    { 0, 3, 64, 3 },           // stone
                    { 0, 4, 64, 3 },           // repeater
                    { 0, 5, 64, 3 },           // redstone wire
                    { 0, 6, 64, 3 },           // chest
                    { 0, 7, 64, 3 },           // removed comparator
                    { 0, 8, 64, 3 },           // comparator state with missing BE
                    { 0, 32, 64, 0 },          // empty chunk (2, 0)
                    { 0, 160, 64, 160 },       // unloaded chunk (10, 10)
                    { 0, 2, -65, 3 },          // below minY
                    { 0, 2, 320, 3 },          // at/above maxY
                    { 0, 30_000_001, 64, 3 },  // out-of-bounds X
                    { 0, 2, 64, -30_000_001 }, // out-of-bounds Z
                    { -1, 2, 64, 3 },          // unregistered nether
                    { 999, 2, 64, 3 },         // unknown dim
                };
                for (int[] c : absentCoords) {
                    out[0] = 9;
                    checkAbsent(Mc264BlockOps.handleHostCall(ad, op,
                            comparatorOutputReq(c[0], c[1], c[2], c[3]), 16, out, respBytes),
                        out, "CO absent (" + c[0] + "," + c[1] + "," + c[2] + "," + c[3] + ")");
                }

                checkEq(0, overworld.blockEntityChangedCalls, "CO read never marks BE changed");
                checkEq(0, overworld.neighborUpdateCalls, "CO read never triggers neighbor updates");

                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopping", true);
                out[0] = 9;
                checkAbsent(Mc264BlockOps.handleHostCall(ad, op, reqPos, 16, out, respBytes), out, "CO stopping");

                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopping", false);
                ContainerInUseBootstrapChecks.setField(ad, Mc264Adapter.class, "serverStopped", true);
                out[0] = 9;
                checkAbsent(Mc264BlockOps.handleHostCall(ad, op, reqPos, 16, out, respBytes), out, "CO stopped");
            } finally {
                rt.shutdown();
                try {
                    java.nio.file.Files.deleteIfExists(tmpDir);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
            }
        }
    }

    private static byte[] diPermReq(int pid) {
        byte[] b = new byte[4];
        com.marrow.hostcore.HostCallCodec.putLe32(b, 0, pid);
        return b;
    }

    private static byte[] diBlockReq(int pid, int dim, int x, int y, int z) {
        byte[] b = new byte[20];
        com.marrow.hostcore.HostCallCodec.putLe32(b, 0, pid);
        com.marrow.hostcore.HostCallCodec.putLe32(b, 4, dim);
        com.marrow.hostcore.HostCallCodec.putLe32(b, 8, x);
        com.marrow.hostcore.HostCallCodec.putLe32(b, 12, y);
        com.marrow.hostcore.HostCallCodec.putLe32(b, 16, z);
        return b;
    }

    private static byte[] diEntityReq(int pid, long eid) {
        byte[] b = new byte[12];
        com.marrow.hostcore.HostCallCodec.putLe32(b, 0, pid);
        com.marrow.hostcore.HostCallCodec.putLe64(b, 4, eid);
        return b;
    }

    private static byte[] diPendingReq(long eid) {
        byte[] b = new byte[8];
        com.marrow.hostcore.HostCallCodec.putLe64(b, 0, eid);
        return b;
    }

    private static void testDebugInspectPure() {
        final int opPerm = com.marrow.hostcore.HostCallCodec.HC_PLAYER_DEBUG_PERMISSIONS;
        final int opBlt = com.marrow.hostcore.HostCallCodec.HC_BLOCK_LOOT_TABLE;
        final int opElt = com.marrow.hostcore.HostCallCodec.HC_ENTITY_LOOT_TABLE;
        final int opCbp = com.marrow.hostcore.HostCallCodec.HC_COMMAND_BLOCK_PREVIEW;
        final int opEhpl = com.marrow.hostcore.HostCallCodec.HC_ENTITY_HAS_PENDING_LOOT;
        checkEq(187, opPerm, "DI opPerm == 187");
        checkEq(188, opBlt, "DI opBlt == 188");
        checkEq(189, opElt, "DI opElt == 189");
        checkEq(190, opCbp, "DI opCbp == 190");
        checkEq(191, opEhpl, "DI opEhpl == 191");

        int[][] specs = { { opPerm, 4 }, { opBlt, 20 }, { opElt, 12 }, { opCbp, 20 }, { opEhpl, 8 } };
        byte[] out = new byte[525];
        for (int[] sp : specs) {
            int op = sp[0];
            int reqLen = sp[1];
            byte[] req = new byte[reqLen];
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
                Mc264PortBeOps.handleHostCall(null, op, null, reqLen, out, out.length), "DI null in " + op);
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
                Mc264PortBeOps.handleHostCall(null, op, req, reqLen, null, out.length), "DI null out " + op);
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
                Mc264PortBeOps.handleHostCall(null, op, req, reqLen - 1, out, out.length), "DI short in " + op);
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
                Mc264PortBeOps.handleHostCall(null, op, new byte[reqLen + 1], reqLen + 1, out, out.length), "DI long in " + op);
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
                Mc264PortBeOps.handleHostCall(null, op, new byte[reqLen - 1], reqLen, out, out.length), "DI short backing " + op);
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264PortBeOps.handleHostCall(null, op, req, reqLen, out, 0), "DI outCap 0 " + op);
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264PortBeOps.handleHostCall(null, op, req, reqLen, new byte[1], 2), "DI short out backing " + op);
            out[0] = 9;
            checkEq(1, Mc264PortBeOps.handleHostCall(null, op, req, reqLen, out, out.length), "DI null ad len " + op);
            checkEq(0, out[0] & 0xFF, "DI null ad absent " + op);
        }

        // Bytecode audit on Mc264DebugInspect.class: zero reflection, zero client refs, zero chunk loads,
        // zero loot unpacking/slot reads/chest combining, zero command exec/mutation/output/NBT.
        try (java.io.InputStream is = Mc264DebugInspect.class.getResourceAsStream("Mc264DebugInspect.class")) {
            check(is != null, "DI Mc264DebugInspect.class readable");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            java.util.Set<String> forbidden = java.util.Set.of(
                "getChunk", "getChunkAt", "unpackLootTable", "unpackChestVehicleLootTable",
                "getItemStacks", "getItem", "getChestVehicleItem", "isChestVehicleEmpty",
                "getContainerLootTableSeed", "setLootTable", "setLootTableSeed",
                "setContainerLootTable", "setContainerLootTableSeed", "combine", "createMenu",
                "canOpen", "performCommand", "setCommand", "getLastOutput", "setLastOutput",
                "getSuccessCount", "setSuccessCount", "createCommandSourceStack", "onUpdated",
                "markConditionMet", "setPowered", "setAutomatic", "setTrackOutput", "isTrackOutput",
                "getUpdateTag", "getUpdatePacket", "save", "load", "saveAdditional", "loadAdditional",
                "saveWithoutId", "tryLoadLootTable", "trySaveLootTable", "setChanged", "findServerPlayer"
            );
            boolean sawGetChunkNow = false;
            boolean sawCheck = false;
            boolean sawHasPerm = false;
            boolean sawCanUseGmb = false;
            boolean sawContainerLt = false;
            boolean sawInvis = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                for (java.lang.classfile.CodeElement ce : mm.code().orElseThrow()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                        String owner = ii.owner().asInternalName();
                        String name = ii.name().stringValue();
                        check(!owner.startsWith("java/lang/reflect/"), "DI no reflection in " + mn + ": " + owner);
                        check(!owner.startsWith("net/minecraft/client/"), "DI no client ref in " + mn + ": " + owner);
                        check(!forbidden.contains(name)
                                && !name.startsWith("saveCustom")
                                && !name.startsWith("saveWith"),
                            "DI forbidden call in " + mn + ": " + owner + "." + name);
                        if ("isEmpty".equals(name)) {
                            check("net/minecraft/world/level/chunk/LevelChunk".equals(owner)
                                    || "java/util/Optional".equals(owner),
                                "DI isEmpty only on LevelChunk/Optional, saw " + owner);
                        }
                        if ("getChunkNow".equals(name)) sawGetChunkNow = true;
                        if ("hasPermission".equals(name)) sawHasPerm = true;
                        if ("canUseGameMasterBlocks".equals(name)
                            && "net/minecraft/world/entity/player/Player".equals(owner)) sawCanUseGmb = true;
                        if ("getContainerLootTable".equals(name)) sawContainerLt = true;
                        if ("isInvisibleTo".equals(name)) sawInvis = true;
                    } else if (ce instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                        check(!fi.owner().asInternalName().startsWith("net/minecraft/client/"),
                            "DI no client field in " + mn);
                        if ("net/minecraft/world/level/chunk/LevelChunk$EntityCreationType"
                                .equals(fi.owner().asInternalName())) {
                            check("CHECK".equals(fi.name().stringValue()),
                                "DI must only use EntityCreationType.CHECK");
                            sawCheck = true;
                        }
                    }
                }
            }
            check(sawGetChunkNow && sawCheck && sawHasPerm && sawCanUseGmb && sawContainerLt && sawInvis,
                "DI expected vanilla calls present");
        } catch (java.io.IOException e) {
            throw new AssertionError("[Mc264WorldOpsTest] DI bytecode audit failed", e);
        }
    }

    /** Isolated so compile-only MARROW_MC264_CP never loads authlib, LocalPlayer, or Bootstrap. */
    private static final class DebugInspectBootstrapChecks {
        private DebugInspectBootstrapChecks() {}

        private static final class GuardedChest extends net.minecraft.world.level.block.entity.ChestBlockEntity {
            GuardedChest(net.minecraft.core.BlockPos pos, BlockState state) {
                super(pos, state);
            }

            @Override
            public void unpackLootTable(net.minecraft.world.entity.player.Player player) {
                throw new AssertionError("DI must never unpackLootTable");
            }

            @Override
            public net.minecraft.world.item.ItemStack getItem(int slot) {
                throw new AssertionError("DI must never call getItem");
            }

            @Override
            public boolean isEmpty() {
                throw new AssertionError("DI must never call Container.isEmpty");
            }
        }

        private static final class GuardedMinecartChest
            extends net.minecraft.world.entity.vehicle.minecart.MinecartChest {
            GuardedMinecartChest() {
                super(null, null);
            }

            @Override
            public net.minecraft.core.NonNullList<net.minecraft.world.item.ItemStack> getItemStacks() {
                throw new AssertionError("DI entity_has_pending_loot must never call getItemStacks");
            }

            @Override
            public void unpackChestVehicleLootTable(net.minecraft.world.entity.player.Player player) {
                throw new AssertionError("DI entity_has_pending_loot must never unpackChestVehicleLootTable");
            }

            @Override
            public boolean isInvisible() {
                return false;
            }

            @Override
            public net.minecraft.world.scores.PlayerTeam getTeam() {
                return null;
            }
        }

        private static final class StubZombie extends net.minecraft.world.entity.monster.zombie.Zombie {
            boolean invis;

            StubZombie() {
                super(null, null);
            }

            @Override
            public boolean isInvisible() {
                return invis;
            }

            @Override
            public net.minecraft.world.scores.PlayerTeam getTeam() {
                return null;
            }
        }

        private static final class StubChunk extends net.minecraft.world.level.chunk.LevelChunk {
            Map<net.minecraft.core.BlockPos, BlockState> states;
            Map<net.minecraft.core.BlockPos, net.minecraft.world.level.block.entity.BlockEntity> bes;
            boolean empty;
            int checkCalls;

            StubChunk() {
                super(null, null);
            }

            @Override public boolean isEmpty() { return empty; }

            @Override
            public BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                return states.getOrDefault(pos, Blocks.AIR.defaultBlockState());
            }

            @Override
            public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(
                net.minecraft.core.BlockPos pos,
                net.minecraft.world.level.chunk.LevelChunk.EntityCreationType type
            ) {
                check(type == net.minecraft.world.level.chunk.LevelChunk.EntityCreationType.CHECK,
                    "DI must use EntityCreationType.CHECK");
                checkCalls++;
                return bes.get(pos);
            }
        }

        private static final class StubChunkCache extends net.minecraft.server.level.ServerChunkCache {
            Map<Long, net.minecraft.world.level.chunk.LevelChunk> loaded;

            StubChunkCache() {
                super(null, null, null, null, null, null, 0, 0, false, null);
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkNow(int cx, int cz) {
                return loaded.get(net.minecraft.world.level.ChunkPos.pack(cx, cz));
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkAccess getChunk(
                int cx, int cz, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load
            ) {
                throw new AssertionError("DI unexpected synchronous getChunk(" + cx + ", " + cz + ")");
            }
        }

        private static final class StubLevel extends net.minecraft.server.level.ServerLevel {
            StubChunkCache cache;
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimKey;
            Map<Integer, net.minecraft.world.entity.Entity> entities;

            StubLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override public net.minecraft.server.level.ServerChunkCache getChunkSource() { return cache; }
            @Override public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension() { return dimKey; }
            @Override public int getMinY() { return -64; }
            @Override public int getHeight() { return 384; }
            @Override public net.minecraft.world.entity.Entity getEntity(int id) { return entities.get(id); }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkAt(net.minecraft.core.BlockPos pos) {
                throw new AssertionError("DI unexpected getChunkAt(" + pos + ")");
            }
        }

        private static final class StubServer extends net.minecraft.server.dedicated.DedicatedServer {
            Map<java.util.UUID, net.minecraft.server.permissions.LevelBasedPermissionSet> permsByUuid;

            StubServer() {
                super(null, null, null, null, java.util.Optional.empty(), null, null, null, null, null);
            }

            @Override
            public net.minecraft.server.permissions.LevelBasedPermissionSet getProfilePermissions(
                net.minecraft.server.players.NameAndId nameAndId
            ) {
                return permsByUuid.getOrDefault(
                    nameAndId.id(), net.minecraft.server.permissions.LevelBasedPermissionSet.forLevel(net.minecraft.server.permissions.PermissionLevel.ALL));
            }
        }

        private static net.minecraft.server.level.ServerPlayer makePlayer(
            Object unsafe,
            StubServer srv,
            StubLevel level,
            int id,
            java.util.UUID uuid,
            net.minecraft.world.level.GameType mode,
            boolean instabuild,
            net.minecraft.server.permissions.LevelBasedPermissionSet perms
        ) throws Exception {
            net.minecraft.server.level.ServerPlayer sp =
                ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.level.ServerPlayer.class);
            BlockDestroyInfoBootstrapChecks.initPlayer(sp, id, level);
            sp.getAbilities().instabuild = instabuild;
            // Construct GameProfile reflectively so mc264-test stays on the 18-JAR compile-only CP (no authlib).
            Object gp = Class.forName("com.mojang.authlib.GameProfile")
                .getConstructor(java.util.UUID.class, String.class)
                .newInstance(uuid, "p" + id);
            ContainerInUseBootstrapChecks.setField(sp, net.minecraft.world.entity.player.Player.class, "gameProfile", gp);
            ContainerInUseBootstrapChecks.setField(sp, net.minecraft.server.level.ServerPlayer.class, "server", srv);
            ContainerInUseBootstrapChecks.setField(sp, net.minecraft.world.entity.Entity.class,
                "position", new net.minecraft.world.phys.Vec3(0.0d, 63.0d, 0.0d));
            ContainerInUseBootstrapChecks.setField(sp, net.minecraft.world.entity.Entity.class, "eyeHeight", 1.5f);
            net.minecraft.server.level.ServerPlayerGameMode gm =
                ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.level.ServerPlayerGameMode.class);
            ContainerInUseBootstrapChecks.setField(gm, net.minecraft.server.level.ServerPlayerGameMode.class,
                "gameModeForPlayer", mode);
            ContainerInUseBootstrapChecks.setField(sp, net.minecraft.server.level.ServerPlayer.class, "gameMode", gm);
            srv.permsByUuid.put(uuid, perms);
            return sp;
        }

        private static void initEntity(
            net.minecraft.world.entity.Entity e,
            int id,
            net.minecraft.world.entity.EntityType<?> type,
            net.minecraft.world.level.Level level,
            net.minecraft.core.BlockPos bp,
            net.minecraft.world.phys.AABB bb
        ) throws Exception {
            ContainerInUseBootstrapChecks.setField(e, net.minecraft.world.entity.Entity.class, "id", id);
            ContainerInUseBootstrapChecks.setField(e, net.minecraft.world.entity.Entity.class, "type", type);
            ContainerInUseBootstrapChecks.setField(e, net.minecraft.world.entity.Entity.class, "level", level);
            ContainerInUseBootstrapChecks.setField(e, net.minecraft.world.entity.Entity.class, "blockPosition", bp);
            ContainerInUseBootstrapChecks.setField(e, net.minecraft.world.entity.Entity.class, "bb", bb);
            ContainerInUseBootstrapChecks.setField(e, net.minecraft.world.entity.Entity.class, "removalReason", null);
        }

        private static void checkAbsentNoLeak(Mc264Adapter ad, int op, byte[] req, String label) {
            byte[] out = new byte[64];
            java.util.Arrays.fill(out, (byte) 0x5A);
            int rc = Mc264BlockOps.handleHostCall(ad, op, req, req.length, out, out.length);
            checkEq(1, rc, label + " rc");
            checkEq(0, out[0] & 0xFF, label + " absent tag");
            for (int i = 1; i < out.length; i++) {
                checkEq(0x5A, out[i] & 0xFF, label + " no leak at " + i);
            }
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("[Mc264WorldOpsTest] DebugInspectBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            final int opPerm = com.marrow.hostcore.HostCallCodec.HC_PLAYER_DEBUG_PERMISSIONS;
            final int opBlt = com.marrow.hostcore.HostCallCodec.HC_BLOCK_LOOT_TABLE;
            final int opElt = com.marrow.hostcore.HostCallCodec.HC_ENTITY_LOOT_TABLE;
            final int opCbp = com.marrow.hostcore.HostCallCodec.HC_COMMAND_BLOCK_PREVIEW;
            final int opEhpl = com.marrow.hostcore.HostCallCodec.HC_ENTITY_HAS_PENDING_LOOT;
            final Object unsafe = ContainerInUseBootstrapChecks.getUnsafe();

            // Sanity-check vanilla LevelBasedPermissionSet constants.
            check(!net.minecraft.server.permissions.LevelBasedPermissionSet.forLevel(net.minecraft.server.permissions.PermissionLevel.ALL)
                    .hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER),
                "DI ALL (level 0) lacks COMMANDS_GAMEMASTER");
            check(!net.minecraft.server.permissions.LevelBasedPermissionSet.MODERATOR
                    .hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER),
                "DI MODERATOR (level 1) lacks COMMANDS_GAMEMASTER");
            check(net.minecraft.server.permissions.LevelBasedPermissionSet.GAMEMASTER
                    .hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER),
                "DI GAMEMASTER (level 2) has COMMANDS_GAMEMASTER");

            StubChunk chunk00 = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
            chunk00.states = new HashMap<>();
            chunk00.bes = new HashMap<>();
            StubChunk chunk30 = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
            chunk30.states = new HashMap<>();
            chunk30.bes = new HashMap<>();
            StubChunk chunk40 = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
            chunk40.states = new HashMap<>();
            chunk40.bes = new HashMap<>();
            StubChunk emptyChunk = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunk.class);
            emptyChunk.states = new HashMap<>();
            emptyChunk.bes = new HashMap<>();
            emptyChunk.empty = true;

            StubChunkCache cache = ContainerInUseBootstrapChecks.alloc(unsafe, StubChunkCache.class);
            cache.loaded = new HashMap<>();
            cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(0, 0), chunk00);
            cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(3, 0), chunk30);
            cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(4, 0), chunk40);
            cache.loaded.put(net.minecraft.world.level.ChunkPos.pack(2, 0), emptyChunk);

            StubLevel overworld = ContainerInUseBootstrapChecks.alloc(unsafe, StubLevel.class);
            overworld.cache = cache;
            overworld.dimKey = net.minecraft.world.level.Level.OVERWORLD;
            overworld.entities = new HashMap<>();

            StubLevel nether = ContainerInUseBootstrapChecks.alloc(unsafe, StubLevel.class);
            nether.cache = cache;
            nether.dimKey = net.minecraft.world.level.Level.NETHER;
            nether.entities = new HashMap<>();

            net.minecraft.resources.ResourceKey<net.minecraft.world.level.storage.loot.LootTable> dungeonKey =
                net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.LOOT_TABLE,
                    net.minecraft.resources.Identifier.fromNamespaceAndPath("minecraft", "chests/simple_dungeon"));
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.storage.loot.LootTable> customMobKey =
                net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.LOOT_TABLE,
                    net.minecraft.resources.Identifier.fromNamespaceAndPath("example", "entities/boss"));

            // Double chest: LEFT (2,64,3) has loot table + Long.MIN_VALUE seed; RIGHT (3,64,3) has none.
            net.minecraft.core.BlockPos leftPos = new net.minecraft.core.BlockPos(2, 64, 3);
            net.minecraft.core.BlockPos rightPos = new net.minecraft.core.BlockPos(3, 64, 3);
            BlockState leftState = Blocks.CHEST.defaultBlockState()
                .setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                    net.minecraft.world.level.block.state.properties.ChestType.LEFT);
            BlockState rightState = Blocks.CHEST.defaultBlockState()
                .setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                    net.minecraft.world.level.block.state.properties.ChestType.RIGHT);
            GuardedChest leftChest = new GuardedChest(leftPos, leftState);
            leftChest.setLootTable(dungeonKey, Long.MIN_VALUE);
            GuardedChest rightChest = new GuardedChest(rightPos, rightState);
            chunk00.states.put(leftPos, leftState);
            chunk00.bes.put(leftPos, leftChest);
            chunk00.states.put(rightPos, rightState);
            chunk00.bes.put(rightPos, rightChest);

            // DecoratedPotBlockEntity (also RandomizableContainer) with seed 0.
            net.minecraft.core.BlockPos potPos = new net.minecraft.core.BlockPos(4, 64, 3);
            BlockState potState = Blocks.DECORATED_POT.defaultBlockState();
            net.minecraft.world.level.block.entity.DecoratedPotBlockEntity pot =
                new net.minecraft.world.level.block.entity.DecoratedPotBlockEntity(potPos, potState);
            pot.setLootTable(dungeonKey, 0L);
            chunk00.states.put(potPos, potState);
            chunk00.bes.put(potPos, pot);

            // Removed chest + stone + command blocks (long, empty, surrogate-split, repeating, chain).
            net.minecraft.core.BlockPos remChestPos = new net.minecraft.core.BlockPos(5, 64, 3);
            GuardedChest remChest = new GuardedChest(remChestPos, Blocks.CHEST.defaultBlockState());
            remChest.setLootTable(dungeonKey, 7L);
            remChest.setRemoved();
            chunk00.states.put(remChestPos, Blocks.CHEST.defaultBlockState());
            chunk00.bes.put(remChestPos, remChest);
            chunk00.states.put(new net.minecraft.core.BlockPos(6, 64, 3), Blocks.STONE.defaultBlockState());

            net.minecraft.core.BlockPos cmdLongPos = new net.minecraft.core.BlockPos(7, 64, 3);
            net.minecraft.world.level.block.entity.CommandBlockEntity cmdLong =
                new net.minecraft.world.level.block.entity.CommandBlockEntity(
                    cmdLongPos, Blocks.COMMAND_BLOCK.defaultBlockState());
            String longComment = "# harmless comment 012345678901234567890123456789";
            cmdLong.getCommandBlock().setCommand(longComment);
            cmdLong.getCommandBlock().setLastOutput(net.minecraft.network.chat.Component.literal("SECRET_OUTPUT"));
            chunk00.states.put(cmdLongPos, Blocks.COMMAND_BLOCK.defaultBlockState());
            chunk00.bes.put(cmdLongPos, cmdLong);

            net.minecraft.core.BlockPos cmdEmptyPos = new net.minecraft.core.BlockPos(8, 64, 3);
            net.minecraft.world.level.block.entity.CommandBlockEntity cmdEmpty =
                new net.minecraft.world.level.block.entity.CommandBlockEntity(
                    cmdEmptyPos, Blocks.REPEATING_COMMAND_BLOCK.defaultBlockState());
            chunk00.states.put(cmdEmptyPos, Blocks.REPEATING_COMMAND_BLOCK.defaultBlockState());
            chunk00.bes.put(cmdEmptyPos, cmdEmpty);

            net.minecraft.core.BlockPos cmdSurrPos = new net.minecraft.core.BlockPos(9, 64, 3);
            net.minecraft.world.level.block.entity.CommandBlockEntity cmdSurr =
                new net.minecraft.world.level.block.entity.CommandBlockEntity(
                    cmdSurrPos, Blocks.CHAIN_COMMAND_BLOCK.defaultBlockState());
            cmdSurr.getCommandBlock().setCommand("a".repeat(36) + "\uD83D\uDE00" + "xyz");
            chunk00.states.put(cmdSurrPos, Blocks.CHAIN_COMMAND_BLOCK.defaultBlockState());
            chunk00.bes.put(cmdSurrPos, cmdSurr);

            // Reach boundary blocks: eye is (0.0, 64.5, 0.0). (63,64,0) dist=63 < 64; (64,64,0) dist=64 >= 64.
            net.minecraft.core.BlockPos nearEdge = new net.minecraft.core.BlockPos(63, 64, 0);
            GuardedChest nearChest = new GuardedChest(nearEdge, Blocks.CHEST.defaultBlockState());
            nearChest.setLootTable(dungeonKey, 63L);
            chunk30.states.put(nearEdge, Blocks.CHEST.defaultBlockState());
            chunk30.bes.put(nearEdge, nearChest);

            net.minecraft.core.BlockPos farEdge = new net.minecraft.core.BlockPos(64, 64, 0);
            GuardedChest farChest = new GuardedChest(farEdge, Blocks.CHEST.defaultBlockState());
            farChest.setLootTable(dungeonKey, 64L);
            chunk40.states.put(farEdge, Blocks.CHEST.defaultBlockState());
            chunk40.bes.put(farEdge, farChest);

            // Entities: default zombie (101), custom-loot zombie (102), invisible zombie (103),
            // item entity without loot table (104), far zombie at dist 64 (105), near-edge zombie at 63.5 (106),
            // unloaded-chunk zombie (107), nether zombie (108), unopened & empty chest minecarts (201, 202),
            // unloaded chest minecart (203), removed chest minecart (204).
            StubZombie zDef = ContainerInUseBootstrapChecks.alloc(unsafe, StubZombie.class);
            initEntity(zDef, 101, net.minecraft.world.entity.EntityTypes.ZOMBIE, overworld,
                new net.minecraft.core.BlockPos(2, 64, 0), new net.minecraft.world.phys.AABB(2, 64, 0, 3, 66, 1));
            ContainerInUseBootstrapChecks.setField(zDef, net.minecraft.world.entity.Mob.class, "lootTable", java.util.Optional.empty());
            overworld.entities.put(101, zDef);

            StubZombie zCustom = ContainerInUseBootstrapChecks.alloc(unsafe, StubZombie.class);
            initEntity(zCustom, 102, net.minecraft.world.entity.EntityTypes.ZOMBIE, overworld,
                new net.minecraft.core.BlockPos(2, 64, 0), new net.minecraft.world.phys.AABB(2, 64, 0, 3, 66, 1));
            ContainerInUseBootstrapChecks.setField(zCustom, net.minecraft.world.entity.Mob.class, "lootTable", java.util.Optional.of(customMobKey));
            overworld.entities.put(102, zCustom);

            StubZombie zInvis = ContainerInUseBootstrapChecks.alloc(unsafe, StubZombie.class);
            initEntity(zInvis, 103, net.minecraft.world.entity.EntityTypes.ZOMBIE, overworld,
                new net.minecraft.core.BlockPos(2, 64, 0), new net.minecraft.world.phys.AABB(2, 64, 0, 3, 66, 1));
            ContainerInUseBootstrapChecks.setField(zInvis, net.minecraft.world.entity.Mob.class, "lootTable", java.util.Optional.empty());
            zInvis.invis = true;
            overworld.entities.put(103, zInvis);

            StubZombie noLt = ContainerInUseBootstrapChecks.alloc(unsafe, StubZombie.class);
            initEntity(noLt, 104, net.minecraft.world.entity.EntityTypes.ITEM, overworld,
                new net.minecraft.core.BlockPos(2, 64, 0), new net.minecraft.world.phys.AABB(2, 64, 0, 3, 65, 1));
            ContainerInUseBootstrapChecks.setField(noLt, net.minecraft.world.entity.Mob.class, "lootTable", java.util.Optional.empty());
            overworld.entities.put(104, noLt);

            StubZombie zFar = ContainerInUseBootstrapChecks.alloc(unsafe, StubZombie.class);
            initEntity(zFar, 105, net.minecraft.world.entity.EntityTypes.ZOMBIE, overworld,
                new net.minecraft.core.BlockPos(64, 64, 0), new net.minecraft.world.phys.AABB(64.0, 64, -0.5, 65.0, 66, 0.5));
            ContainerInUseBootstrapChecks.setField(zFar, net.minecraft.world.entity.Mob.class, "lootTable", java.util.Optional.empty());
            overworld.entities.put(105, zFar);

            StubZombie zNear = ContainerInUseBootstrapChecks.alloc(unsafe, StubZombie.class);
            initEntity(zNear, 106, net.minecraft.world.entity.EntityTypes.ZOMBIE, overworld,
                new net.minecraft.core.BlockPos(63, 64, 0), new net.minecraft.world.phys.AABB(63.5, 64, -0.5, 64.5, 66, 0.5));
            ContainerInUseBootstrapChecks.setField(zNear, net.minecraft.world.entity.Mob.class, "lootTable", java.util.Optional.empty());
            overworld.entities.put(106, zNear);

            StubZombie zUnloaded = ContainerInUseBootstrapChecks.alloc(unsafe, StubZombie.class);
            initEntity(zUnloaded, 107, net.minecraft.world.entity.EntityTypes.ZOMBIE, overworld,
                new net.minecraft.core.BlockPos(16, 64, 0), new net.minecraft.world.phys.AABB(16, 64, 0, 17, 66, 1));
            ContainerInUseBootstrapChecks.setField(zUnloaded, net.minecraft.world.entity.Mob.class, "lootTable", java.util.Optional.empty());
            overworld.entities.put(107, zUnloaded);

            StubZombie zNether = ContainerInUseBootstrapChecks.alloc(unsafe, StubZombie.class);
            initEntity(zNether, 108, net.minecraft.world.entity.EntityTypes.ZOMBIE, nether,
                new net.minecraft.core.BlockPos(2, 64, 0), new net.minecraft.world.phys.AABB(2, 64, 0, 3, 66, 1));
            ContainerInUseBootstrapChecks.setField(zNether, net.minecraft.world.entity.Mob.class, "lootTable", java.util.Optional.empty());
            nether.entities.put(108, zNether);

            GuardedMinecartChest cartUnopened = ContainerInUseBootstrapChecks.alloc(unsafe, GuardedMinecartChest.class);
            initEntity(cartUnopened, 201, net.minecraft.world.entity.EntityTypes.CHEST_MINECART, overworld,
                new net.minecraft.core.BlockPos(2, 64, 0), new net.minecraft.world.phys.AABB(2, 64, 0, 3, 65, 1));
            cartUnopened.setContainerLootTable(dungeonKey);
            cartUnopened.setContainerLootTableSeed(-42L);
            overworld.entities.put(201, cartUnopened);

            GuardedMinecartChest cartEmpty = ContainerInUseBootstrapChecks.alloc(unsafe, GuardedMinecartChest.class);
            initEntity(cartEmpty, 202, net.minecraft.world.entity.EntityTypes.CHEST_MINECART, overworld,
                new net.minecraft.core.BlockPos(3, 64, 0), new net.minecraft.world.phys.AABB(3, 64, 0, 4, 65, 1));
            overworld.entities.put(202, cartEmpty);

            GuardedMinecartChest cartUnloaded = ContainerInUseBootstrapChecks.alloc(unsafe, GuardedMinecartChest.class);
            initEntity(cartUnloaded, 203, net.minecraft.world.entity.EntityTypes.CHEST_MINECART, overworld,
                new net.minecraft.core.BlockPos(16, 64, 0), new net.minecraft.world.phys.AABB(16, 64, 0, 17, 65, 1));
            cartUnloaded.setContainerLootTable(dungeonKey);
            overworld.entities.put(203, cartUnloaded);

            GuardedMinecartChest cartRemoved = ContainerInUseBootstrapChecks.alloc(unsafe, GuardedMinecartChest.class);
            initEntity(cartRemoved, 204, net.minecraft.world.entity.EntityTypes.CHEST_MINECART, overworld,
                new net.minecraft.core.BlockPos(4, 64, 0), new net.minecraft.world.phys.AABB(4, 64, 0, 5, 65, 1));
            cartRemoved.setContainerLootTable(dungeonKey);
            ContainerInUseBootstrapChecks.setField(cartRemoved, net.minecraft.world.entity.Entity.class,
                "removalReason", net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
            overworld.entities.put(204, cartRemoved);

            StubServer srv = ContainerInUseBootstrapChecks.alloc(unsafe, StubServer.class);
            srv.permsByUuid = new HashMap<>();
            java.util.UUID u10 = new java.util.UUID(0, 10);
            java.util.UUID u11 = new java.util.UUID(0, 11);
            java.util.UUID u20 = new java.util.UUID(0, 20);
            java.util.UUID u30 = new java.util.UUID(0, 30);
            java.util.UUID u40 = new java.util.UUID(0, 40);
            java.util.UUID u50 = new java.util.UUID(0, 50);
            net.minecraft.server.level.ServerPlayer sp10 = makePlayer(unsafe, srv, overworld, 10, u10,
                net.minecraft.world.level.GameType.SURVIVAL, false, net.minecraft.server.permissions.LevelBasedPermissionSet.forLevel(net.minecraft.server.permissions.PermissionLevel.ALL));
            net.minecraft.server.level.ServerPlayer sp11 = makePlayer(unsafe, srv, overworld, 11, u11,
                net.minecraft.world.level.GameType.CREATIVE, true, net.minecraft.server.permissions.LevelBasedPermissionSet.MODERATOR);
            net.minecraft.server.level.ServerPlayer sp20 = makePlayer(unsafe, srv, overworld, 20, u20,
                net.minecraft.world.level.GameType.SURVIVAL, false, net.minecraft.server.permissions.LevelBasedPermissionSet.GAMEMASTER);
            net.minecraft.server.level.ServerPlayer sp30 = makePlayer(unsafe, srv, overworld, 30, u30,
                net.minecraft.world.level.GameType.CREATIVE, true, net.minecraft.server.permissions.LevelBasedPermissionSet.GAMEMASTER);
            net.minecraft.server.level.ServerPlayer sp40 = makePlayer(unsafe, srv, overworld, 40, u40,
                net.minecraft.world.level.GameType.SPECTATOR, false, net.minecraft.server.permissions.LevelBasedPermissionSet.GAMEMASTER);
            net.minecraft.server.level.ServerPlayer sp50 = makePlayer(unsafe, srv, overworld, 50, u50,
                net.minecraft.world.level.GameType.CREATIVE, true, net.minecraft.server.permissions.LevelBasedPermissionSet.OWNER);
            ContainerInUseBootstrapChecks.setField(sp50, net.minecraft.server.level.ServerPlayer.class, "disconnected", true);

            net.minecraft.server.dedicated.DedicatedPlayerList plist =
                ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.server.dedicated.DedicatedPlayerList.class);
            ContainerInUseBootstrapChecks.setField(plist, net.minecraft.server.players.PlayerList.class,
                "players", List.of(sp30, sp10, sp11, sp20, sp40, sp50));
            ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class, "playerList", plist);
            ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                "levels", Map.of(
                    net.minecraft.world.level.Level.OVERWORLD, overworld,
                    net.minecraft.world.level.Level.NETHER, nether));
            ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                "serverThread", new Thread("marrow-di-other-thread"));

            java.nio.file.Path tmpClient = java.nio.file.Files.createTempDirectory("marrow-wops-di-c-");
            java.nio.file.Path tmpDed = java.nio.file.Files.createTempDirectory("marrow-wops-di-d-");
            HostCoreRuntime clientRt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpClient, HostAbi.MC_26_4_1, true, false, false);
            HostCoreRuntime dedRt = new HostCoreRuntime(
                new StubCraftBackend(com.marrow.hostcore.NativeBackend.create()),
                tmpDed, HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter clientAd = new Mc264Adapter(clientRt);
                Mc264Adapter dedAd = new Mc264Adapter(dedRt);
                ContainerInUseBootstrapChecks.setField(clientAd, Mc264Adapter.class, "server", srv);
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "server", srv);

                // Client hint: LocalPlayer 10 spoofed with ALL_PERMISSIONS + instabuild on client thread.
                net.minecraft.client.player.LocalPlayer lp =
                    ContainerInUseBootstrapChecks.alloc(unsafe, net.minecraft.client.player.LocalPlayer.class);
                BlockDestroyInfoBootstrapChecks.initPlayer(lp, 10, overworld);
                lp.getAbilities().instabuild = true;
                ContainerInUseBootstrapChecks.setField(lp, net.minecraft.client.player.LocalPlayer.class,
                    "permissions", net.minecraft.server.permissions.PermissionSet.ALL_PERMISSIONS);
                final boolean[] onClient = { true };
                final int[] clCalls = { 0 };
                Mc264BlockOps.setClientLookup(new Mc264BlockOps.ClientLookup() {
                    @Override public net.minecraft.world.level.Level levelForDim(int dim) { return null; }
                    @Override public net.minecraft.world.entity.player.Player localPlayer() { clCalls[0]++; return lp; }
                    @Override public boolean isClientThread() { clCalls[0]++; return onClient[0]; }
                });

                byte[] out = new byte[525];
                checkEq(2, Mc264BlockOps.handleHostCall(clientAd, opPerm, diPermReq(0), 4, out, 2), "DI cl hint 0");
                checkEq(3, out[1] & 0xFF, "DI cl hint 0 flags");
                checkEq(2, Mc264BlockOps.handleHostCall(clientAd, opPerm, diPermReq(10), 4, out, 2), "DI cl hint 10");
                checkEq(3, out[1] & 0xFF, "DI cl hint 10 flags");
                checkAbsentNoLeak(clientAd, opPerm, diPermReq(30), "DI cl hides sp30");
                // Dedicated server off-thread never touches ClientLookup.
                int beforeCl = clCalls[0];
                checkAbsentNoLeak(dedAd, opPerm, diPermReq(0), "DI ded off-thread perm");
                checkEq(beforeCl, clCalls[0], "DI ded never calls ClientLookup");
                // All 4 server-only ops fail closed on client/off-thread even with spoofed LocalPlayer.
                checkAbsentNoLeak(clientAd, opBlt, diBlockReq(30, 0, 2, 64, 3), "DI cl blt denied");
                checkAbsentNoLeak(clientAd, opElt, diEntityReq(30, (1L << 32) | 101L), "DI cl elt denied");
                checkAbsentNoLeak(clientAd, opCbp, diBlockReq(30, 0, 7, 64, 3), "DI cl cbp denied");
                checkAbsentNoLeak(clientAd, opEhpl, diPendingReq((1L << 32) | 201L), "DI cl ehpl denied");

                // Switch to server thread (note sp30 is FIRST in PlayerList to verify 0 is never wildcarded!).
                onClient[0] = false;
                ContainerInUseBootstrapChecks.setField(srv, net.minecraft.server.MinecraftServer.class,
                    "serverThread", Thread.currentThread());

                checkAbsentNoLeak(dedAd, opPerm, diPermReq(0), "DI srv perm 0 no wildcard");
                checkAbsentNoLeak(dedAd, opPerm, diPermReq(50), "DI srv perm disconnected");
                checkAbsentNoLeak(dedAd, opPerm, diPermReq(999), "DI srv perm unknown");
                checkEq(2, Mc264BlockOps.handleHostCall(dedAd, opPerm, diPermReq(10), 4, out, 2), "DI srv perm 10");
                checkEq(0, out[1] & 0xFF, "DI srv perm 10 ordinary (ignores client hint)");
                checkEq(2, Mc264BlockOps.handleHostCall(dedAd, opPerm, diPermReq(11), 4, out, 2), "DI srv perm 11");
                checkEq(0, out[1] & 0xFF, "DI srv perm 11 creative moderator = 0");
                checkEq(2, Mc264BlockOps.handleHostCall(dedAd, opPerm, diPermReq(20), 4, out, 2), "DI srv perm 20");
                checkEq(1, out[1] & 0xFF, "DI srv perm 20 surv gm = 1");
                checkEq(2, Mc264BlockOps.handleHostCall(dedAd, opPerm, diPermReq(30), 4, out, 2), "DI srv perm 30");
                checkEq(3, out[1] & 0xFF, "DI srv perm 30 crea gm = 3");

                // Denied callers never even probe the chunk's block entities and never leak bytes.
                int checksBefore = chunk00.checkCalls;
                for (int deniedPid : new int[] { 0, 10, 11, 50, 999 }) {
                    checkAbsentNoLeak(dedAd, opBlt, diBlockReq(deniedPid, 0, 2, 64, 3), "DI blt denied " + deniedPid);
                    checkAbsentNoLeak(dedAd, opElt, diEntityReq(deniedPid, (1L << 32) | 101L), "DI elt denied " + deniedPid);
                    checkAbsentNoLeak(dedAd, opCbp, diBlockReq(deniedPid, 0, 7, 64, 3), "DI cbp denied " + deniedPid);
                }
                // Authorized survival (20) is denied command_block_preview.
                checkAbsentNoLeak(dedAd, opCbp, diBlockReq(20, 0, 7, 64, 3), "DI cbp denied surv gm");
                checkEq(checksBefore, chunk00.checkCalls, "DI denied callers never touch chunk BEs");

                // Authorized survival (20): single-block loot table (LEFT yes, RIGHT no, pot yes, seed preserved).
                int bn = Mc264BlockOps.handleHostCall(dedAd, opBlt, diBlockReq(20, 0, 2, 64, 3), 20, out, out.length);
                String expDungeon = "minecraft:chests/simple_dungeon";
                checkEq(13 + expDungeon.length(), bn, "DI blt left len");
                checkEq(1, out[0] & 0xFF, "DI blt left tag");
                checkEq(Long.MIN_VALUE, com.marrow.hostcore.HostCallCodec.getLe64(out, 1), "DI blt left seed");
                check(expDungeon.equals(new String(out, 13, expDungeon.length(), java.nio.charset.StandardCharsets.UTF_8)),
                    "DI blt left id");
                check(leftChest.getLootTable() == dungeonKey, "DI blt left chest still unopened");
                checkAbsentNoLeak(dedAd, opBlt, diBlockReq(20, 0, 3, 64, 3), "DI blt right half not combined");
                int pn = Mc264BlockOps.handleHostCall(dedAd, opBlt, diBlockReq(20, 0, 4, 64, 3), 20, out, out.length);
                checkEq(13 + expDungeon.length(), pn, "DI blt pot len");
                checkEq(0L, com.marrow.hostcore.HostCallCodec.getLe64(out, 1), "DI blt pot seed 0");
                checkAbsentNoLeak(dedAd, opBlt, diBlockReq(20, 0, 5, 64, 3), "DI blt removed");
                checkAbsentNoLeak(dedAd, opBlt, diBlockReq(20, 0, 6, 64, 3), "DI blt stone");
                checkAbsentNoLeak(dedAd, opBlt, diBlockReq(20, 0, 7, 64, 3), "DI blt cmd block");
                checkAbsentNoLeak(dedAd, opBlt, diBlockReq(20, 0, 32, 64, 0), "DI blt empty chunk");
                checkAbsentNoLeak(dedAd, opBlt, diBlockReq(20, 0, 16, 64, 0), "DI blt unloaded chunk");
                checkAbsentNoLeak(dedAd, opBlt, diBlockReq(20, 0, 2, -65, 3), "DI blt oob y");
                checkAbsentNoLeak(dedAd, opBlt, diBlockReq(20, -1, 2, 64, 3), "DI blt wrong dim");
                checkAbsentNoLeak(dedAd, opBlt, diBlockReq(20, 999, 2, 64, 3), "DI blt unknown dim");
                // Reach boundary: 63 allowed, 64 denied.
                checkEq(13 + expDungeon.length(),
                    Mc264BlockOps.handleHostCall(dedAd, opBlt, diBlockReq(20, 0, 63, 64, 0), 20, out, out.length),
                    "DI blt reach 63 ok");
                checkAbsentNoLeak(dedAd, opBlt, diBlockReq(20, 0, 64, 64, 0), "DI blt reach 64 denied");

                // Entity loot table: default, custom, invisible (hidden from 20, visible to spectator 40), no-LT, reach, unloaded, wrong dim, bad handle.
                String expZombie = "minecraft:entities/zombie";
                int en = Mc264BlockOps.handleHostCall(dedAd, opElt, diEntityReq(20, (1L << 32) | 101L), 12, out, out.length);
                checkEq(5 + expZombie.length(), en, "DI elt zombie len");
                check(expZombie.equals(new String(out, 5, expZombie.length(), java.nio.charset.StandardCharsets.UTF_8)),
                    "DI elt zombie id");
                String expBoss = "example:entities/boss";
                int cn = Mc264BlockOps.handleHostCall(dedAd, opElt, diEntityReq(20, (1L << 32) | 102L), 12, out, out.length);
                checkEq(5 + expBoss.length(), cn, "DI elt custom len");
                check(expBoss.equals(new String(out, 5, expBoss.length(), java.nio.charset.StandardCharsets.UTF_8)),
                    "DI elt custom id");
                checkAbsentNoLeak(dedAd, opElt, diEntityReq(20, (1L << 32) | 103L), "DI elt invis hidden from surv");
                checkEq(5 + expZombie.length(),
                    Mc264BlockOps.handleHostCall(dedAd, opElt, diEntityReq(40, (1L << 32) | 103L), 12, out, out.length),
                    "DI elt invis visible to spectator gm");
                checkAbsentNoLeak(dedAd, opElt, diEntityReq(20, (1L << 32) | 104L), "DI elt item no loot table");
                checkAbsentNoLeak(dedAd, opElt, diEntityReq(20, (1L << 32) | 105L), "DI elt reach 64 denied");
                checkEq(5 + expZombie.length(),
                    Mc264BlockOps.handleHostCall(dedAd, opElt, diEntityReq(20, (1L << 32) | 106L), 12, out, out.length),
                    "DI elt reach 63.5 ok");
                checkAbsentNoLeak(dedAd, opElt, diEntityReq(20, (1L << 32) | 107L), "DI elt unloaded chunk");
                checkAbsentNoLeak(dedAd, opElt, diEntityReq(20, (1L << 32) | 108L), "DI elt wrong dim");
                checkAbsentNoLeak(dedAd, opElt, diEntityReq(20, 101L), "DI elt gen 0 rejected");
                checkAbsentNoLeak(dedAd, opElt, diEntityReq(20, (2L << 32) | 101L), "DI elt bad gen rejected");
                // Unopened chest minecart's container loot table is NOT exposed via entity_loot_table.
                checkAbsentNoLeak(dedAd, opElt, diEntityReq(20, (1L << 32) | 201L), "DI elt ignores container loot table");

                // Command block preview for authorized creative (30): long truncated, empty "", surrogate split, no lastOutput leak.
                String expLong = longComment.substring(0, 37) + "...";
                int k1 = Mc264BlockOps.handleHostCall(dedAd, opCbp, diBlockReq(30, 0, 7, 64, 3), 20, out, out.length);
                checkEq(5 + expLong.length(), k1, "DI cbp long len");
                String gotLong = new String(out, 5, expLong.length(), java.nio.charset.StandardCharsets.UTF_8);
                check(expLong.equals(gotLong) && !gotLong.contains("SECRET_OUTPUT"), "DI cbp long preview");
                check(longComment.equals(cmdLong.getCommandBlock().getCommand()), "DI cbp backing cmd untouched");
                int k2 = Mc264BlockOps.handleHostCall(dedAd, opCbp, diBlockReq(30, 0, 8, 64, 3), 20, out, out.length);
                checkEq(5, k2, "DI cbp empty len");
                checkEq(1, out[0] & 0xFF, "DI cbp empty tag");
                checkEq(0, com.marrow.hostcore.HostCallCodec.getLe32(out, 1), "DI cbp empty slen");
                String expSurr = "a".repeat(36) + "...";
                int k3 = Mc264BlockOps.handleHostCall(dedAd, opCbp, diBlockReq(30, 0, 9, 64, 3), 20, out, out.length);
                checkEq(5 + expSurr.length(), k3, "DI cbp surrogate len");
                check(expSurr.equals(new String(out, 5, expSurr.length(), java.nio.charset.StandardCharsets.UTF_8)),
                    "DI cbp surrogate preview");
                checkAbsentNoLeak(dedAd, opCbp, diBlockReq(30, 0, 2, 64, 3), "DI cbp chest absent");

                // Non-finite player eye position fails closed.
                ContainerInUseBootstrapChecks.setField(sp30, net.minecraft.world.entity.Entity.class,
                    "position", new net.minecraft.world.phys.Vec3(Double.NaN, 63.0d, 0.0d));
                checkAbsentNoLeak(dedAd, opCbp, diBlockReq(30, 0, 7, 64, 3), "DI cbp NaN pos denied");
                ContainerInUseBootstrapChecks.setField(sp30, net.minecraft.world.entity.Entity.class,
                    "position", new net.minecraft.world.phys.Vec3(0.0d, 63.0d, 0.0d));

                // Live revocation: drop instabuild -> cbp denied, blt still allowed; drop GAMEMASTER -> both denied.
                sp30.getAbilities().instabuild = false;
                checkAbsentNoLeak(dedAd, opCbp, diBlockReq(30, 0, 7, 64, 3), "DI revoke instabuild denies cbp");
                checkEq(13 + expDungeon.length(),
                    Mc264BlockOps.handleHostCall(dedAd, opBlt, diBlockReq(30, 0, 2, 64, 3), 20, out, out.length),
                    "DI revoke instabuild keeps blt");
                srv.permsByUuid.put(u30, net.minecraft.server.permissions.LevelBasedPermissionSet.forLevel(net.minecraft.server.permissions.PermissionLevel.ALL));
                checkAbsentNoLeak(dedAd, opBlt, diBlockReq(30, 0, 2, 64, 3), "DI revoke gm denies blt");
                checkAbsentNoLeak(dedAd, opElt, diEntityReq(30, (1L << 32) | 101L), "DI revoke gm denies elt");
                checkEq(2, Mc264BlockOps.handleHostCall(dedAd, opPerm, diPermReq(30), 4, out, 2), "DI revoke perm read");
                checkEq(0, out[1] & 0xFF, "DI revoke perm flags 0");

                // entity_has_pending_loot: unopened vs empty chest minecart (both untouched, no ID/seed/slots!).
                checkEq(2, Mc264BlockOps.handleHostCall(dedAd, opEhpl, diPendingReq((1L << 32) | 201L), 8, out, 2), "DI ehpl unopened len");
                checkEq(1, out[0] & 0xFF, "DI ehpl unopened tag");
                checkEq(1, out[1] & 0xFF, "DI ehpl unopened true");
                checkEq(2, Mc264BlockOps.handleHostCall(dedAd, opEhpl, diPendingReq((1L << 32) | 202L), 8, out, 2), "DI ehpl empty len");
                checkEq(1, out[0] & 0xFF, "DI ehpl empty tag");
                checkEq(0, out[1] & 0xFF, "DI ehpl empty false");
                check(cartUnopened.getContainerLootTable() == dungeonKey, "DI ehpl unopened lootTable untouched");
                checkEq(-42L, cartUnopened.getContainerLootTableSeed(), "DI ehpl unopened seed untouched");
                check(cartEmpty.getContainerLootTable() == null, "DI ehpl empty lootTable untouched");
                checkEq(0L, cartEmpty.getContainerLootTableSeed(), "DI ehpl empty seed untouched");
                checkAbsentNoLeak(dedAd, opEhpl, diPendingReq((1L << 32) | 101L), "DI ehpl zombie absent");
                checkAbsentNoLeak(dedAd, opEhpl, diPendingReq((1L << 32) | 203L), "DI ehpl unloaded cart absent");
                checkAbsentNoLeak(dedAd, opEhpl, diPendingReq((1L << 32) | 204L), "DI ehpl removed cart absent");
                checkAbsentNoLeak(dedAd, opEhpl, diPendingReq(201L), "DI ehpl gen 0 absent");
                checkAbsentNoLeak(dedAd, opEhpl, diPendingReq((1L << 32) | 999L), "DI ehpl missing absent");

                // Stopping and stopped server -> all 5 absent.
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "serverStopping", true);
                checkAbsentNoLeak(dedAd, opPerm, diPermReq(20), "DI stopping perm");
                checkAbsentNoLeak(dedAd, opBlt, diBlockReq(20, 0, 2, 64, 3), "DI stopping blt");
                checkAbsentNoLeak(dedAd, opElt, diEntityReq(20, (1L << 32) | 101L), "DI stopping elt");
                checkAbsentNoLeak(dedAd, opCbp, diBlockReq(20, 0, 7, 64, 3), "DI stopping cbp");
                checkAbsentNoLeak(dedAd, opEhpl, diPendingReq((1L << 32) | 201L), "DI stopping ehpl");
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "serverStopping", false);
                ContainerInUseBootstrapChecks.setField(dedAd, Mc264Adapter.class, "serverStopped", true);
                checkAbsentNoLeak(dedAd, opBlt, diBlockReq(20, 0, 2, 64, 3), "DI stopped blt");
                checkAbsentNoLeak(dedAd, opEhpl, diPendingReq((1L << 32) | 201L), "DI stopped ehpl");
            } finally {
                Mc264BlockOps.setClientLookup(null);
                clientRt.shutdown();
                dedRt.shutdown();
                try {
                    java.nio.file.Files.deleteIfExists(tmpClient);
                    java.nio.file.Files.deleteIfExists(tmpDed);
                } catch (java.io.IOException ignored) {
                    // Best-effort temp directory cleanup.
                }
            }
        }
    }

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264WorldOpsTest.class.getClassLoader();
        String[] req = {
            "org/slf4j/LoggerFactory.class",
            "com/mojang/logging/LogUtils.class",
            "org/apache/logging/log4j/LogManager.class",
            "org/apache/commons/lang3/StringUtils.class",
            "com/mojang/authlib/GameProfile.class"
        };
        for (String res : req) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    private static byte[] encodeActPayload(int kind, int id, int flags, int crust,
                                           boolean extended, long only, long never, long drops) {
        int len = extended ? HostAbi.CMD_ACT_TAGGED_BYTES : HostAbi.CMD_ACT_BYTES;
        byte[] raw = new byte[len];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(7); // player_id
        bb.putInt(kind);
        bb.putInt(id);
        bb.putDouble(1.0).putDouble(64.0).putDouble(-2.0);
        bb.putFloat(0.0f).putFloat(1.0f).putFloat(0.0f);
        bb.putFloat(4.0f).putFloat(10.0f).putFloat(2.0f).putFloat(0.12f);
        bb.putFloat(0.0f).putFloat(0.0f).putFloat(0.0f).putFloat(0.0f);
        bb.putInt(0).putInt(flags).putInt(crust).putInt(3);
        if (extended) {
            bb.putLong(only).putLong(never).putLong(drops);
        }
        return raw;
    }

    private static void runDigTagPureChecks() {
        // Refusal enum ordinals match packages/sdk/act.blood (0..7 unchanged, UNKNOWN_TAG == 8).
        checkEq(0, WorldActs.No.NONE.ordinal(), "No.NONE == 0");
        checkEq(1, WorldActs.No.DEAD.ordinal(), "No.DEAD == 1");
        checkEq(2, WorldActs.No.TOO_FAR.ordinal(), "No.TOO_FAR == 2");
        checkEq(3, WorldActs.No.PROTECTED.ordinal(), "No.PROTECTED == 3");
        checkEq(4, WorldActs.No.BUSY.ordinal(), "No.BUSY == 4");
        checkEq(5, WorldActs.No.NOT_ALONE.ordinal(), "No.NOT_ALONE == 5");
        checkEq(6, WorldActs.No.MISSING.ordinal(), "No.MISSING == 6");
        checkEq(7, WorldActs.No.NO_ROOM.ordinal(), "No.NO_ROOM == 7");
        checkEq(8, WorldActs.No.UNKNOWN_TAG.ordinal(), "No.UNKNOWN_TAG == 8");

        // Payload length checks: normal accepts 96/120, cancel accepts only 96.
        check(WorldActs.isValidPayloadLength(0, 96), "normal 96 B valid");
        check(WorldActs.isValidPayloadLength(1, 120), "normal 120 B valid");
        check(!WorldActs.isValidPayloadLength(0, 95), "normal 95 B invalid");
        check(!WorldActs.isValidPayloadLength(0, 97), "normal 97 B invalid");
        check(!WorldActs.isValidPayloadLength(0, 119), "normal 119 B invalid");
        check(!WorldActs.isValidPayloadLength(0, 121), "normal 121 B invalid");
        check(WorldActs.isValidPayloadLength(WorldActs.FLAG_CANCEL, 96), "cancel 96 B valid");
        check(!WorldActs.isValidPayloadLength(WorldActs.FLAG_CANCEL, 120), "cancel 120 B invalid");

        // Default-zero resolveDigTags does not touch the registry; null registry fails closed on non-zero.
        check(WorldActs.resolveDigTags(null, 0L, 0L, 0L) == Digging.TagFilter.NONE, "all-zero -> NONE");
        check(WorldActs.resolveDigTags(null, 1L, 0L, 0L) == null, "null reg + only -> null");
        check(WorldActs.resolveDigTags(null, 0L, 1L, 0L) == null, "null reg + never -> null");
        check(WorldActs.resolveDigTags(null, 0L, 0L, 1L) == null, "null reg + drops -> null");

        // Legacy 96 B vs tagged 120 B Act.read (including NaN-like and high-bit-set u64 hashes).
        byte[] legacy = encodeActPayload(2, 5, 2, 1, false, 0L, 0L, 0L);
        ByteBuffer lbuf = ByteBuffer.wrap(legacy).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(7, lbuf.getInt(), "legacy player_id");
        WorldActs.Act la = WorldActs.Act.read(lbuf);
        check(la.isValid() && !la.extended(), "legacy dig valid and not extended");
        check(la.only() == 0L && la.never() == 0L && la.drops() == 0L, "legacy dig tags are 0");

        long hOnly = Xxh64.hash("minecraft:base_stone_overworld");
        long hNever = 0x7FF8_0000_0000_0001L;
        long hDrops = 0xFFFF_FFFF_FFFF_FFFFL;
        byte[] tagged = encodeActPayload(2, 6, 2, 1, true, hOnly, hNever, hDrops);
        ByteBuffer tbuf = ByteBuffer.wrap(tagged).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(7, tbuf.getInt(), "tagged player_id");
        WorldActs.Act ta = WorldActs.Act.read(tbuf);
        check(ta.isValid() && ta.extended(), "tagged dig valid and extended");
        checkEq(hOnly, ta.only(), "tagged only preserved");
        checkEq(hNever, ta.never(), "tagged never (NaN bits) preserved");
        checkEq(hDrops, ta.drops(), "tagged drops (all-ones) preserved");

        // Extended 120 B non-dig is rejected even when trailing 24 bytes are zero.
        byte[] badBolt = encodeActPayload(3, 0, 0, 0, true, 0L, 0L, 0L);
        ByteBuffer bbuf = ByteBuffer.wrap(badBolt).order(ByteOrder.LITTLE_ENDIAN);
        bbuf.getInt();
        check(!WorldActs.Act.read(bbuf).isValid(), "extended non-dig rejected");

        // Extended 120 B dig with all-zero tags is valid and equivalent to untagged.
        byte[] zeroExt = encodeActPayload(2, 8, 0, 0, true, 0L, 0L, 0L);
        ByteBuffer zbuf = ByteBuffer.wrap(zeroExt).order(ByteOrder.LITTLE_ENDIAN);
        zbuf.getInt();
        WorldActs.Act za = WorldActs.Act.read(zbuf);
        check(za.isValid() && za.only() == 0L && za.never() == 0L && za.drops() == 0L, "zero-ext dig valid");

        // TagFilter boolean matrix (default, only, never, only+never).
        check(Digging.TagFilter.allows(false, false, false), "no filter allows");
        check(!Digging.TagFilter.allows(false, false, true), "never excludes");
        check(Digging.TagFilter.allows(true, true, false), "only allows member");
        check(!Digging.TagFilter.allows(true, false, false), "only excludes non-member");
        check(!Digging.TagFilter.allows(true, true, true), "only+never: never wins");
        check(!Digging.TagFilter.allows(true, false, true), "only+never: outside and in never");

        // TagFilter dropMode and dropsDependent matrix.
        checkEq(Digging.DROP_NONE, Digging.TagFilter.dropMode(false, 3, true, true), "gamerule off -> none");
        checkEq(Digging.DROP_NONE, Digging.TagFilter.dropMode(true, 0, true, false), "no flags/tag -> none");
        checkEq(Digging.DROP_PRIORITY, Digging.TagFilter.dropMode(true, 0, false, true), "drops tag alone -> priority");
        checkEq(Digging.DROP_OTHER, Digging.TagFilter.dropMode(true, 2, true, false), "DIG_ORES ore -> other");
        checkEq(Digging.DROP_NONE, Digging.TagFilter.dropMode(true, 2, false, false), "DIG_ORES non-ore -> none");
        checkEq(Digging.DROP_PRIORITY, Digging.TagFilter.dropMode(true, 2, true, true), "DIG_ORES + drops -> priority");
        checkEq(Digging.DROP_PRIORITY, Digging.TagFilter.dropMode(true, 1, false, true), "DIG_DROPS + drops -> priority");
        checkEq(Digging.DROP_OTHER, Digging.TagFilter.dropMode(true, 1, false, false), "DIG_DROPS untagged -> other");
        check(!Digging.TagFilter.dropsDependent(true, false), "dependent untagged does not drop");
        check(Digging.TagFilter.dropsDependent(true, true), "dependent in drops tag drops");
        check(!Digging.TagFilter.dropsDependent(false, true), "dependent respects gamerule");

        // DropBag: drops-tagged items come first under the 48-stack cap, even if met after 50 stacks of stone.
        Digging.DropBag<String> bag = new Digging.DropBag<>();
        bag.add("cobblestone", 50 * 64, false);
        bag.add("oak_door", 2, true);
        bag.add("torch", 100, true); // 2 stacks of 64 + 36
        List<String> emitted = new ArrayList<>();
        int count = bag.emit(Digging.MOST_STACKS, k -> "oak_door".equals(k) ? 1 : 64,
            (k, n) -> emitted.add(k + ":" + n));
        checkEq(Digging.MOST_STACKS, count, "DropBag caps at 48 stacks");
        check("oak_door:1".equals(emitted.get(0)) && "oak_door:1".equals(emitted.get(1)),
            "DropBag emits prioritized doors first");
        check("torch:64".equals(emitted.get(2)) && "torch:36".equals(emitted.get(3)),
            "DropBag emits prioritized torches before stone");
        check("cobblestone:64".equals(emitted.get(4)) && "cobblestone:64".equals(emitted.get(47)),
            "DropBag fills remaining 44 stacks with cobblestone");

        // DropBag: 96 untagged kinds cannot crowd out a prioritized drops-tagged kind.
        bag.clear();
        check(bag.isEmpty(), "DropBag clear empties both buckets");
        for (int i = 0; i < Digging.MOST_KINDS + 10; i++) {
            bag.add("junk_" + i, 1, false);
        }
        bag.add("oak_door", 3, true);
        emitted.clear();
        int c2 = bag.emit(Digging.MOST_STACKS, k -> 64, (k, n) -> emitted.add(k + ":" + n));
        checkEq(Digging.MOST_STACKS, c2, "DropBag full bucket caps at 48");
        check("oak_door:3".equals(emitted.get(0)), "prioritized kind survives 96+ junk kinds");
        check("junk_0:1".equals(emitted.get(1)), "other bucket preserves encounter order");

        // DropBag: legacy parity when nothing is prioritized, plus per-item saturation.
        bag.clear();
        bag.add("a", Integer.MAX_VALUE, false);
        bag.add("a", Integer.MAX_VALUE, false);
        bag.add("b", 1, false);
        emitted.clear();
        int c3 = bag.emit(100, k -> 64, (k, n) -> emitted.add(k + ":" + n));
        checkEq(Digging.MOST_STACKS + 1, c3, "per-item count saturates at MOST_DROPS_PER_ITEM");
        check("b:1".equals(emitted.get(Digging.MOST_STACKS)), "second item follows saturated first");
    }

    /** Isolated so compile-only MARROW_MC264_CP never loads Bootstrap or Blocks. */
    private static final class DigBootstrapChecks {
        private DigBootstrapChecks() {}

        static void run() {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();

            // Cross-check parseDifficultySetId and 26.4.1 LevelSettings.DifficultySettings.CODEC
            // against every real vanilla Difficulty enum constant.
            for (net.minecraft.world.Difficulty d : net.minecraft.world.Difficulty.values()) {
                checkEq(d.getId(), Mc264WorldOps.parseDifficultySetId("/difficulty " + d.getSerializedName()),
                    "vanilla Difficulty id matches " + d.getSerializedName());
                CompoundTag ds = new CompoundTag();
                ds.putString("difficulty", d.getSerializedName());
                ds.putBoolean("hardcore", false);
                ds.putBoolean("locked", false);
                net.minecraft.world.level.LevelSettings.DifficultySettings parsed =
                    net.minecraft.world.level.LevelSettings.DifficultySettings.CODEC
                        .parse(net.minecraft.nbt.NbtOps.INSTANCE, ds)
                        .getOrThrow();
                check(parsed.difficulty() == d && !parsed.hardcore() && !parsed.locked(),
                    "DifficultySettings.CODEC roundtrip " + d.getSerializedName());
            }

            // Unbound MappedRegistry fails closed with null.
            MappedRegistry<Block> unbound = new MappedRegistry<>(Registries.BLOCK, Lifecycle.stable());
            check(WorldActs.resolveDigTags(unbound, Xxh64.hash("arcana:natural"), 0L, 0L) == null,
                "unbound registry fails closed");

            TagKey<Block> natural = TagKey.create(Registries.BLOCK, Identifier.parse("arcana:natural"));
            TagKey<Block> kept = TagKey.create(Registries.BLOCK, Identifier.parse("arcana:kept"));
            TagKey<Block> loot = TagKey.create(Registries.BLOCK, Identifier.parse("arcana:loot"));
            TagKey<Block> empty = TagKey.create(Registries.BLOCK, Identifier.parse("arcana:empty"));

            Holder<Block> stone = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.STONE);
            Holder<Block> sand = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.SAND);
            Holder<Block> ironOre = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.IRON_ORE);
            Holder<Block> planks = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.OAK_PLANKS);
            Holder<Block> door = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.OAK_DOOR);
            Holder<Block> torch = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.TORCH);
            Holder<Block> water = BuiltInRegistries.BLOCK.wrapAsHolder(Blocks.WATER);

            BuiltInRegistries.BLOCK.prepareTagReload(new TagLoader.LoadResult<>(
                Registries.BLOCK,
                Map.of(
                    natural, List.of(stone, sand, ironOre, torch, door),
                    kept, List.of(planks, torch, sand, water),
                    loot, List.of(door, torch),
                    empty, List.of()
                )
            )).apply();

            long hNatural = Xxh64.hash("arcana:natural");
            long hKept = Xxh64.hash("arcana:kept");
            long hLoot = Xxh64.hash("arcana:loot");
            long hEmpty = Xxh64.hash("arcana:empty");
            long hMissing = Xxh64.hash("arcana:typo_missing");
            long hWithHash = Xxh64.hash("#arcana:natural");

            // Exact hash parity with Mc264BlockOps.collectRegistryTags (backs Data.entry_tags / tag_name).
            Map<Long, String> names = new HashMap<>();
            Map<Long, long[]> collected = Mc264BlockOps.collectRegistryTags(BuiltInRegistries.BLOCK, names);
            check(collected.containsKey(hNatural) && "arcana:natural".equals(names.get(hNatural)),
                "hash matches collectRegistryTags for arcana:natural");
            check(collected.containsKey(hEmpty) && collected.get(hEmpty).length == 0,
                "empty tag present in collectRegistryTags");

            // Unknown tag in any of only / never / drops fails closed (returns null -> No.UNKNOWN_TAG).
            check(WorldActs.resolveDigTags(BuiltInRegistries.BLOCK, hMissing, 0L, 0L) == null, "unknown only -> null");
            check(WorldActs.resolveDigTags(BuiltInRegistries.BLOCK, 0L, hMissing, 0L) == null, "unknown never -> null");
            check(WorldActs.resolveDigTags(BuiltInRegistries.BLOCK, 0L, 0L, hMissing) == null, "unknown drops -> null");
            check(WorldActs.resolveDigTags(BuiltInRegistries.BLOCK, hNatural, hKept, hMissing) == null,
                "valid only+never with unknown drops -> null");
            check(WorldActs.resolveDigTags(BuiltInRegistries.BLOCK, hWithHash, 0L, 0L) == null,
                "leading '#' tag hash is not matched");

            // Known empty tag is accepted (not refused) and matches nothing.
            Digging.TagFilter emptyOnly = WorldActs.resolveDigTags(BuiltInRegistries.BLOCK, hEmpty, 0L, 0L);
            check(emptyOnly != null && !emptyOnly.allows(Blocks.STONE), "empty only allows nothing");
            Digging.TagFilter emptyNever = WorldActs.resolveDigTags(BuiltInRegistries.BLOCK, 0L, hEmpty, 0L);
            check(emptyNever != null && emptyNever.allows(Blocks.STONE), "empty never allows stone");

            // Same tag in both only and never matches nothing (never wins).
            Digging.TagFilter same = WorldActs.resolveDigTags(BuiltInRegistries.BLOCK, hNatural, hNatural, 0L);
            check(same != null && !same.allows(Blocks.STONE), "only == never allows nothing");

            // Combined only + never + drops on real BlockStates (shared by dig, crust, fling, dependent, cone).
            Digging.TagFilter f = WorldActs.resolveDigTags(BuiltInRegistries.BLOCK, hNatural, hKept, hLoot);
            check(f != null, "valid only+never+drops resolves");
            BlockState stoneSt = Blocks.STONE.defaultBlockState();
            BlockState planksSt = Blocks.OAK_PLANKS.defaultBlockState();
            BlockState torchSt = Blocks.TORCH.defaultBlockState();
            BlockState doorSt = Blocks.OAK_DOOR.defaultBlockState();
            BlockState sandSt = Blocks.SAND.defaultBlockState();
            BlockState oreSt = Blocks.IRON_ORE.defaultBlockState();
            BlockState waterSt = Blocks.WATER.defaultBlockState();
            BlockState chestSt = Blocks.CHEST.defaultBlockState();
            BlockState furnaceSt = Blocks.FURNACE.defaultBlockState();
            BlockState bedrockSt = Blocks.BEDROCK.defaultBlockState();

            check(Digging.givesState(stoneSt, f, 10.0f, 1.5f), "stone allowed (in only, not in never)");
            check(Digging.givesState(doorSt, f, 10.0f, 3.0f), "door allowed (in only, not in never)");
            check(Digging.givesState(oreSt, f, 10.0f, 3.0f), "iron ore allowed");
            check(!Digging.givesState(planksSt, f, 10.0f, 2.0f), "planks spared (outside only and in never)");
            check(!Digging.givesState(torchSt, f, 10.0f, 0.0f), "torch spared (in only AND never)");
            check(!Digging.givesState(sandSt, f, 10.0f, 0.5f), "sand spared (in only AND never)");
            check(!Digging.canScheduleFall(sandSt, f), "protected sand not scheduled to fall");
            check(Digging.canScheduleFall(sandSt, Digging.TagFilter.NONE), "unfiltered sand may fall");
            check(!Digging.givesState(waterSt, f, 50.0f, 100.0f), "protected water spared even at force 50");
            check(Digging.givesState(waterSt, Digging.TagFilter.NONE, 50.0f, 100.0f), "unfiltered water dug at force 50");
            check(!Digging.givesState(chestSt, Digging.TagFilter.NONE, 100.0f, 2.5f), "chest (BE) always spared");
            check(!Digging.givesState(furnaceSt, Digging.TagFilter.NONE, 100.0f, 3.5f), "furnace (BE) always spared");
            check(!Digging.givesState(bedrockSt, Digging.TagFilter.NONE, 1200.0f, -1.0f), "bedrock always spared");

            // drops alone vs drops + DIG_ORES with real Digging.isOre.
            check(Digging.isOre(oreSt) && !Digging.isOre(stoneSt) && !Digging.isOre(doorSt), "isOre classification");
            checkEq(Digging.DROP_PRIORITY,
                Digging.TagFilter.dropMode(true, 0, Digging.isOre(doorSt), f.dropsTagged(Blocks.OAK_DOOR)),
                "door drops with priority from drops tag alone");
            checkEq(Digging.DROP_NONE,
                Digging.TagFilter.dropMode(true, 0, Digging.isOre(oreSt), f.dropsTagged(Blocks.IRON_ORE)),
                "ore does not drop with drops tag alone");
            checkEq(Digging.DROP_OTHER,
                Digging.TagFilter.dropMode(true, 2, Digging.isOre(oreSt), f.dropsTagged(Blocks.IRON_ORE)),
                "ore drops alongside drops tag when DIG_ORES is set");
            checkEq(Digging.DROP_NONE,
                Digging.TagFilter.dropMode(true, 2, Digging.isOre(stoneSt), f.dropsTagged(Blocks.STONE)),
                "stone does not drop under drops + DIG_ORES");
            check(Digging.TagFilter.dropsDependent(true, f.dropsTagged(Blocks.OAK_DOOR)),
                "detached door in drops tag drops");
            check(!Digging.TagFilter.dropsDependent(true, f.dropsTagged(Blocks.STONE)),
                "detached block outside drops tag does not drop");
        }
    }

    private static boolean hasRuntimeLogging() {
        try {
            Class.forName("com.mojang.logging.LogUtils");
            Class.forName("org.slf4j.LoggerFactory");
            Class.forName("com.mojang.authlib.properties.Property");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void runNbtChecks(String deep33) {
        byte[] empty = new byte[0];
        CompoundTag ec = Mc264WorldOps.parseBoundedSnbt(empty, 0, 0);
        check(ec != null && ec.isEmpty(), "empty snbt -> empty compound");
        byte[] okSnbt = "{foo:1,bar:[2,3],s:\"hi\"}".getBytes(StandardCharsets.UTF_8);
        CompoundTag okTag = Mc264WorldOps.parseBoundedSnbt(okSnbt, 0, okSnbt.length);
        check(okTag != null && okTag.contains("foo") && okTag.contains("bar"), "valid snbt parsed");
        byte[] badDepth = deep33.getBytes(StandardCharsets.UTF_8);
        check(Mc264WorldOps.parseBoundedSnbt(badDepth, 0, badDepth.length) == null, "deep33 parse rejected");
        byte[] huge = new byte[PlayerOpsCodec.SNBT_MAX_BYTES + 1];
        check(Mc264WorldOps.parseBoundedSnbt(huge, 0, huge.length) == null, "oversized snbt rejected");
        byte[] syntaxErr = "{foo:}".getBytes(StandardCharsets.UTF_8);
        check(Mc264WorldOps.parseBoundedSnbt(syntaxErr, 0, syntaxErr.length) == null, "syntax error rejected");

        CompoundTag bigArr = new CompoundTag();
        bigArr.put("x", new IntArrayTag(new int[100_000]));
        check(!Mc264WorldOps.checkTagBudget(bigArr, 32, 2048, 262_144), "big int array exceeds byte budget");
        ListTag many = new ListTag();
        for (int i = 0; i < 10; i++) {
            many.add(new CompoundTag());
        }
        check(!Mc264WorldOps.checkTagBudget(many, 32, 5, 262_144), "node cap enforced");
        check(Mc264WorldOps.checkTagBudget(many, 32, 11, 262_144), "node cap exact pass");

        CompoundTag wrap = new CompoundTag();
        wrap.putString("marrow:mcp1", "x");
        check(Mc264WorldOps.containsMarrowWrapperKey(wrap), "reject marrow:mcp1");
        CompoundTag patchBad = new CompoundTag();
        patchBad.put("minecraft:custom_data", wrap);
        check(!Mc264WorldOps.validateComponentPatchTag(patchBad), "reject patch with marrow:mcp1");
        CompoundTag bed = new CompoundTag();
        bed.putString("id", "minecraft:command_block");
        CompoundTag patchBed = new CompoundTag();
        patchBed.put("minecraft:block_entity_data", bed);
        check(!Mc264WorldOps.validateComponentPatchTag(patchBed), "reject patch with command_block BE");
        CompoundTag patchOk = new CompoundTag();
        CompoundTag cdOk = new CompoundTag();
        cdOk.putString("marrow_other_mcp1", "ok");
        patchOk.put("minecraft:custom_data", cdOk);
        check(Mc264WorldOps.validateComponentPatchTag(patchOk), "allow non-reserved custom_data key");

        // Issue #1490: SNBT_ITEM_COMPONENTS accepts up to 64 KiB / 8,192 nodes (e.g. > 20 KiB minecraft:entity_data),
        // while SNBT_ITEM_CUSTOM_DATA and client-bounded parsing stay at 16 KiB / 2,048 nodes.
        {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            var regs = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(
                net.minecraft.core.registries.BuiltInRegistries.REGISTRY);
            String note20k = "v".repeat(20_500);
            byte[] ed20k = ("{\"minecraft:entity_data\":{id:\"minecraft:villager\",note:\"" + note20k + "\"}}")
                .getBytes(StandardCharsets.UTF_8);
            check(ed20k.length > 20_000 && ed20k.length <= CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES,
                "i1490: ed20k > 20 KiB and <= 64 KiB");
            var patch20k = Mc264WorldOps.parseComponentPatchSnbt(
                regs, PlayerOpsCodec.SNBT_ITEM_COMPONENTS, ed20k, 0, ed20k.length);
            check(patch20k != null && !patch20k.isEmpty(), "i1490: >20 KiB entity_data patch parsed");
            var regOps = net.minecraft.resources.RegistryOps.create(net.minecraft.nbt.NbtOps.INSTANCE, regs);
            var rtTag = net.minecraft.core.component.DataComponentPatch.CODEC.encodeStart(regOps, patch20k)
                .result().orElse(null);
            check(rtTag instanceof CompoundTag ct
                && ct.get("minecraft:entity_data") instanceof CompoundTag ed
                && "minecraft:villager".equals(ed.getStringOr("id", ""))
                && note20k.equals(ed.getStringOr("note", "")),
                "i1490: >20 KiB entity_data round-trips intact");

            // Exact 65,536 B accepted; 65,537 B rejected.
            String pfx = "{\"minecraft:entity_data\":{id:\"minecraft:villager\",note:\"";
            String sfx = "\"}}";
            byte[] ed64k = (pfx + "v".repeat(CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES - pfx.length() - sfx.length()) + sfx)
                .getBytes(StandardCharsets.UTF_8);
            checkEq(65_536, ed64k.length, "i1490: exact 64 KiB");
            check(Mc264WorldOps.parseComponentPatchSnbt(
                regs, PlayerOpsCodec.SNBT_ITEM_COMPONENTS, ed64k, 0, ed64k.length) != null,
                "i1490: exact 64 KiB SNBT_ITEM_COMPONENTS accepted");
            byte[] ed64kPlus = (pfx + "v".repeat(CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES + 1 - pfx.length() - sfx.length()) + sfx)
                .getBytes(StandardCharsets.UTF_8);
            checkEq(65_537, ed64kPlus.length, "i1490: 64 KiB + 1");
            check(Mc264WorldOps.parseComponentPatchSnbt(
                regs, PlayerOpsCodec.SNBT_ITEM_COMPONENTS, ed64kPlus, 0, ed64kPlus.length) == null,
                "i1490: 65,537 B SNBT_ITEM_COMPONENTS rejected");

            // > 2,048 and <= 8,192 nodes accepted for SNBT_ITEM_COMPONENTS; > 8,192 rejected.
            StringBuilder n3k = new StringBuilder("{\"minecraft:entity_data\":{id:\"minecraft:villager\",l:[");
            for (int i = 0; i < 3_000; i++) {
                if (i > 0) n3k.append(',');
                n3k.append("1b");
            }
            n3k.append("]}}");
            byte[] n3kBytes = n3k.toString().getBytes(StandardCharsets.UTF_8);
            check(Mc264WorldOps.parseComponentPatchSnbt(
                regs, PlayerOpsCodec.SNBT_ITEM_COMPONENTS, n3kBytes, 0, n3kBytes.length) != null,
                "i1490: 3,000-node SNBT_ITEM_COMPONENTS accepted");
            check(Mc264WorldOps.parseComponentPatchSnbt(
                regs, PlayerOpsCodec.SNBT_ITEM_COMPONENTS, n3kBytes, 0, n3kBytes.length, false) == null,
                "i1490: client-bounded parse still rejects 3,000 nodes");

            StringBuilder n9k = new StringBuilder("{\"minecraft:entity_data\":{id:\"minecraft:villager\",l:[");
            for (int i = 0; i < 8_200; i++) {
                if (i > 0) n9k.append(',');
                n9k.append("1b");
            }
            n9k.append("]}}");
            byte[] n9kBytes = n9k.toString().getBytes(StandardCharsets.UTF_8);
            check(n9kBytes.length <= CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES, "i1490: n9k fits in 64 KiB");
            check(Mc264WorldOps.parseComponentPatchSnbt(
                regs, PlayerOpsCodec.SNBT_ITEM_COMPONENTS, n9kBytes, 0, n9kBytes.length) == null,
                "i1490: >8,192-node SNBT_ITEM_COMPONENTS rejected");

            // SNBT_ITEM_CUSTOM_DATA and client-bounded SNBT_ITEM_COMPONENTS stay at 16 KiB.
            byte[] cdOver = makeAsciiSnbt(PlayerOpsCodec.SNBT_MAX_BYTES + 1);
            check(Mc264WorldOps.parseComponentPatchSnbt(
                regs, PlayerOpsCodec.SNBT_ITEM_CUSTOM_DATA, cdOver, 0, cdOver.length) == null,
                "i1490: SNBT_ITEM_CUSTOM_DATA still rejects 16 KiB + 1");
            check(Mc264WorldOps.parseComponentPatchSnbt(
                regs, PlayerOpsCodec.SNBT_ITEM_COMPONENTS, ed20k, 0, ed20k.length, false) == null,
                "i1490: client-bounded SNBT_ITEM_COMPONENTS still rejects >16 KiB");

            // Operator/forbidden entity & block-entity checks remain enforced above 20 KiB.
            byte[] badPlayer = ("{\"minecraft:entity_data\":{id:\"minecraft:player\",note:\"" + note20k + "\"}}")
                .getBytes(StandardCharsets.UTF_8);
            byte[] badCmd = ("{\"minecraft:block_entity_data\":{id:\"minecraft:command_block\",note:\"" + note20k + "\"}}")
                .getBytes(StandardCharsets.UTF_8);
            check(Mc264WorldOps.parseComponentPatchSnbt(
                regs, PlayerOpsCodec.SNBT_ITEM_COMPONENTS, badPlayer, 0, badPlayer.length) == null,
                "i1490: >20 KiB player entity_data rejected");
            check(Mc264WorldOps.parseComponentPatchSnbt(
                regs, PlayerOpsCodec.SNBT_ITEM_COMPONENTS, badCmd, 0, badCmd.length) == null,
                "i1490: >20 KiB command_block block_entity_data rejected");
        }

        // Issue #907: entity SNBT parser accepts 0..=64 KiB (with 4x node/byte budget) and rejects > 64 KiB.
        CompoundTag eEmpty = Mc264WorldOps.parseBoundedEntitySnbt(empty, 0, 0);
        check(eEmpty != null && eEmpty.isEmpty(), "entity empty snbt -> empty compound");
        for (int len : new int[] { 1024, 16_384, 16_385, 32_768, CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES }) {
            byte[] snbt = makeAsciiSnbt(len);
            CompoundTag parsed = Mc264WorldOps.parseBoundedEntitySnbt(snbt, 0, snbt.length);
            check(parsed != null, "entity snbt parsed len=" + len);
            checkEq(len - 6, parsed.getStringOr("a", "").length(), "entity snbt payload len=" + len);
        }
        byte[] snbt16kPlus = makeAsciiSnbt(PlayerOpsCodec.SNBT_MAX_BYTES + 1);
        check(Mc264WorldOps.parseBoundedSnbt(snbt16kPlus, 0, snbt16kPlus.length) == null,
            "component parseBoundedSnbt still rejects 16 KiB + 1");
        byte[] snbt64kPlus = makeAsciiSnbt(CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES + 1);
        check(Mc264WorldOps.parseBoundedEntitySnbt(snbt64kPlus, 0, snbt64kPlus.length) == null,
            "entity snbt rejects 64 KiB + 1");

        // Multi-byte UTF-8: cap is enforced on UTF-8 bytes, not UTF-16 char count.
        // 6 + 21843 * 3 + 1 = 65536 UTF-8 bytes; +1 byte = 65537 UTF-8 bytes.
        String cjkPad = "\u5251".repeat(21_843);
        byte[] utf8Exact = ("{a:\"" + cjkPad + "x\"}").getBytes(StandardCharsets.UTF_8);
        checkEq(65_536, utf8Exact.length, "utf8Exact is 65536 bytes");
        check(Mc264WorldOps.parseBoundedEntitySnbt(utf8Exact, 0, utf8Exact.length) != null,
            "entity snbt accepts exact 64 KiB multi-byte UTF-8");
        byte[] utf8Over = ("{a:\"" + cjkPad + "xx\"}").getBytes(StandardCharsets.UTF_8);
        checkEq(65_537, utf8Over.length, "utf8Over is 65537 bytes");
        check(Mc264WorldOps.parseBoundedEntitySnbt(utf8Over, 0, utf8Over.length) == null,
            "entity snbt rejects 64 KiB + 1 multi-byte UTF-8");

        // Malformed 32 KiB, invalid UTF-8, and depth 33 rejected; depth 32 accepted.
        byte[] bad32k = makeAsciiSnbt(32_768);
        bad32k[bad32k.length - 2] = 'x';
        check(Mc264WorldOps.parseBoundedEntitySnbt(bad32k, 0, bad32k.length) == null,
            "entity snbt rejects malformed 32 KiB");
        byte[] badUtf8 = makeAsciiSnbt(32_768);
        badUtf8[100] = (byte) 0xFF;
        check(Mc264WorldOps.parseBoundedEntitySnbt(badUtf8, 0, badUtf8.length) == null,
            "entity snbt rejects invalid UTF-8 in 32 KiB");
        String deep32 = "{a:".repeat(31) + "{}" + "}".repeat(31);
        byte[] deep32Bytes = deep32.getBytes(StandardCharsets.UTF_8);
        check(Mc264WorldOps.parseBoundedEntitySnbt(deep32Bytes, 0, deep32Bytes.length) != null,
            "entity snbt accepts depth 32");
        check(Mc264WorldOps.parseBoundedEntitySnbt(badDepth, 0, badDepth.length) == null,
            "entity snbt rejects depth 33");

        // Realistic multi-node inventory-style snapshot (> 2048 nodes, <= 8192 nodes, ~35 KiB).
        StringBuilder inv = new StringBuilder(40_000);
        inv.append("{Items:[");
        for (int i = 0; i < 700; i++) {
            if (i > 0) inv.append(',');
            inv.append("{slot:").append(i).append(",item:{id:\"minecraft:cobblestone\",count:64}}");
        }
        inv.append("]}");
        byte[] invBytes = inv.toString().getBytes(StandardCharsets.UTF_8);
        check(invBytes.length > PlayerOpsCodec.SNBT_MAX_BYTES
            && invBytes.length <= CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES,
            "inventory snbt in 16..64 KiB range: " + invBytes.length);
        CompoundTag invTag = Mc264WorldOps.parseBoundedEntitySnbt(invBytes, 0, invBytes.length);
        check(invTag != null, "entity snbt accepts 3502-node inventory snapshot");
        check(!Mc264WorldOps.checkTagBudget(invTag, 32, PlayerOpsCodec.SNBT_MAX_NODES, 262_144),
            "inventory snapshot exceeds legacy 2048-node cap");

        // Node cap (> 8192 total nodes: root compound + list + 8191 ints = 8193) and 1 MiB parsed-byte cap.
        StringBuilder tooMany = new StringBuilder(20_000);
        tooMany.append("{l:[");
        for (int i = 0; i < PlayerOpsCodec.ENTITY_SPAWN_SNBT_MAX_NODES - 1; i++) {
            if (i > 0) tooMany.append(',');
            tooMany.append('0');
        }
        tooMany.append("]}");
        byte[] tooManyBytes = tooMany.toString().getBytes(StandardCharsets.UTF_8);
        check(tooManyBytes.length <= CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES, "tooMany fits in 64 KiB");
        check(Mc264WorldOps.parseBoundedEntitySnbt(tooManyBytes, 0, tooManyBytes.length) == null,
            "entity snbt rejects 8193 nodes");
        StringBuilder compTooMany = new StringBuilder(8_000);
        compTooMany.append("{l:[");
        for (int i = 0; i < PlayerOpsCodec.SNBT_MAX_NODES - 1; i++) {
            if (i > 0) compTooMany.append(',');
            compTooMany.append('0');
        }
        compTooMany.append("]}");
        byte[] compTooManyBytes = compTooMany.toString().getBytes(StandardCharsets.UTF_8);
        check(Mc264WorldOps.parseBoundedSnbt(compTooManyBytes, 0, compTooManyBytes.length) == null,
            "component snbt still rejects 2049 nodes");
        CompoundTag hugeArr = new CompoundTag();
        hugeArr.put("x", new IntArrayTag(new int[300_000]));
        check(!Mc264WorldOps.checkTagBudget(hugeArr, 32, PlayerOpsCodec.ENTITY_SPAWN_SNBT_MAX_NODES, 1_048_576),
            "entity parsed-byte 1 MiB budget enforced");

        // sanitizeEntityTag on a 32 KiB compound: forces id, strips UUID/Pos, rejects forbidden/excess passengers.
        byte[] s32 = makeAsciiSnbt(32_768);
        CompoundTag clean32 = Mc264WorldOps.parseBoundedEntitySnbt(s32, 0, s32.length);
        clean32.putString("id", "minecraft:player");
        clean32.putIntArray("UUID", new int[] { 1, 2, 3, 4 });
        clean32.put("Pos", new ListTag());
        check(Mc264WorldOps.sanitizeEntityTag(clean32, "minecraft:villager", new int[] { 1 }, 0),
            "sanitize 32 KiB villager ok");
        check("minecraft:villager".equals(clean32.getStringOr("id", "")), "sanitize forces root id");
        check(!clean32.contains("UUID") && !clean32.contains("Pos"), "sanitize strips UUID and Pos");
        for (String forbidden : new String[] {
            "minecraft:player", "player", "minecraft:command_block_minecart", "minecraft:spawner_minecart", ""
        }) {
            CompoundTag root = Mc264WorldOps.parseBoundedEntitySnbt(s32, 0, s32.length);
            ListTag pass = new ListTag();
            CompoundTag p = new CompoundTag();
            p.putString("id", forbidden);
            pass.add(p);
            root.put("Passengers", pass);
            check(!Mc264WorldOps.sanitizeEntityTag(root, "minecraft:donkey", new int[] { 1 }, 0),
                "sanitize rejects forbidden passenger: " + forbidden);
        }
        CompoundTag badPassType = new CompoundTag();
        badPassType.putString("Passengers", "nope");
        check(!Mc264WorldOps.sanitizeEntityTag(badPassType, "minecraft:donkey", new int[] { 1 }, 0),
            "sanitize rejects non-list Passengers");
        CompoundTag badPassElem = new CompoundTag();
        ListTag nonComp = new ListTag();
        nonComp.add(new IntArrayTag(new int[] { 1 }));
        badPassElem.put("Passengers", nonComp);
        check(!Mc264WorldOps.sanitizeEntityTag(badPassElem, "minecraft:donkey", new int[] { 1 }, 0),
            "sanitize rejects non-compound passenger");
        CompoundTag overPass = new CompoundTag();
        ListTag onePass = new ListTag();
        CompoundTag zPass = new CompoundTag();
        zPass.putString("id", "minecraft:zombie");
        onePass.add(zPass);
        overPass.put("Passengers", onePass);
        check(!Mc264WorldOps.sanitizeEntityTag(
            overPass, "minecraft:donkey", new int[] { PlayerOpsCodec.SNBT_MAX_PASSENGERS_TOTAL }, 0),
            "sanitize rejects total entities > SNBT_MAX_PASSENGERS_TOTAL");
    }

    private static byte[] makeAsciiSnbt(int totalLen) {
        byte[] b = new byte[totalLen];
        java.util.Arrays.fill(b, (byte) 'x');
        b[0] = '{';
        b[1] = 'a';
        b[2] = ':';
        b[3] = '"';
        b[totalLen - 2] = '"';
        b[totalLen - 1] = '}';
        return b;
    }

    private static byte[] makeSyncSpawnReq(int snbtLen, long typeHash, double x, double y, double z) {
        int hdr = PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_HDR_BYTES;
        byte[] req = new byte[hdr + snbtLen];
        PlayerOpsCodec.putLe32(req, 0, 0);
        PlayerOpsCodec.putLe32(req, 4, snbtLen);
        PlayerOpsCodec.putLe64(req, 8, Double.doubleToRawLongBits(x));
        PlayerOpsCodec.putLe64(req, 16, Double.doubleToRawLongBits(y));
        PlayerOpsCodec.putLe64(req, 24, Double.doubleToRawLongBits(z));
        PlayerOpsCodec.putLe64(req, 32, typeHash);
        if (snbtLen >= 6) {
            byte[] snbt = makeAsciiSnbt(snbtLen);
            System.arraycopy(snbt, 0, req, hdr, snbtLen);
        }
        return req;
    }

    private static void testSyncSpawnEntityNbtPure() {
        int op = PlayerOpsCodec.SYNC_OP_SPAWN_ENTITY_NBT;
        checkEq(32, op, "SYNC_OP_SPAWN_ENTITY_NBT == 32");
        checkEq(40, PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_HDR_BYTES, "sync spawn hdr == 40");
        checkEq(8, PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_RESP_BYTES, "sync spawn resp == 8");
        checkEq(16_384, PlayerOpsCodec.SNBT_MAX_BYTES, "SNBT_MAX_BYTES unchanged");
        checkEq(65_536, CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES, "ENTITY_SAVE_SNBT_MAX_BYTES == 65536");
        checkEq(8_192, PlayerOpsCodec.ENTITY_SPAWN_SNBT_MAX_NODES, "ENTITY_SPAWN_SNBT_MAX_NODES == 8192");
        checkEq(16_384, PlayerOpsCodec.componentInternSnbtMaxBytes(PlayerOpsCodec.SNBT_ITEM_CUSTOM_DATA), "i1490: custom_data max 16 KiB");
        checkEq(65_536, PlayerOpsCodec.componentInternSnbtMaxBytes(PlayerOpsCodec.SNBT_ITEM_COMPONENTS), "i1490: components max 64 KiB");
        checkEq(2_048, PlayerOpsCodec.componentInternSnbtMaxNodes(PlayerOpsCodec.SNBT_ITEM_CUSTOM_DATA), "i1490: custom_data nodes 2048");
        checkEq(8_192, PlayerOpsCodec.componentInternSnbtMaxNodes(PlayerOpsCodec.SNBT_ITEM_COMPONENTS), "i1490: components nodes 8192");
        {
            byte[] iOut = new byte[4];
            byte[] cdReq = new byte[12 + 16_385];
            cdReq[4] = (byte) PlayerOpsCodec.SNBT_ITEM_CUSTOM_DATA;
            PlayerOpsCodec.putLe32(cdReq, 8, 16_385);
            checkEq(4, Mc264WorldOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_COMPONENT_INTERN_SNBT, cdReq, cdReq.length, iOut, 4), "i1490: custom_data 16k+1 rc");
            checkEq(com.marrow.hostcore.ComponentInternBridge.META_ID_INVALID, PlayerOpsCodec.le32(iOut, 0), "i1490: custom_data 16k+1 rejected");
            byte[] cpReq = new byte[12 + 65_537];
            cpReq[4] = (byte) PlayerOpsCodec.SNBT_ITEM_COMPONENTS;
            PlayerOpsCodec.putLe32(cpReq, 8, 65_537);
            checkEq(4, Mc264WorldOps.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_COMPONENT_INTERN_SNBT, cpReq, cpReq.length, iOut, 4), "i1490: components 64k+1 rc");
            checkEq(com.marrow.hostcore.ComponentInternBridge.META_ID_INVALID, PlayerOpsCodec.le32(iOut, 0), "i1490: components 64k+1 rejected");
        }

        // Lexical pre-scan accepts 32 KiB and exact 64 KiB compounds.
        check(PlayerOpsCodec.checkSnbtLexicalBounds(
            new String(makeAsciiSnbt(32_768), StandardCharsets.UTF_8), PlayerOpsCodec.SNBT_MAX_DEPTH),
            "lexical 32 KiB ok");
        check(PlayerOpsCodec.checkSnbtLexicalBounds(
            new String(makeAsciiSnbt(65_536), StandardCharsets.UTF_8), PlayerOpsCodec.SNBT_MAX_DEPTH),
            "lexical 64 KiB ok");

        long villagerHash = Xxh64.hash("minecraft:villager".getBytes(StandardCharsets.UTF_8), 0L);
        byte[] out = new byte[8];
        for (int slen : new int[] { 0, 1024, 16_384, 16_385, 32_768, 65_536 }) {
            byte[] req = makeSyncSpawnReq(slen, villagerHash, 1.0, 64.0, 2.0);
            PlayerOpsCodec.putLe64(out, 0, -1L);
            checkEq(8, Mc264WorldOps.handleSyncCall(null, null, op, req, req.length, out, 8),
                "sync spawn framing accepted slen=" + slen);
            checkEq(0L, PlayerOpsCodec.le64(out, 0), "sync spawn null srv writes 0L slen=" + slen);
        }

        // 64 KiB + 1 and malformed framing fail closed with -1 before inspecting server.
        byte[] over = makeSyncSpawnReq(65_537, villagerHash, 1.0, 64.0, 2.0);
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, over, over.length, out, 8),
            "sync spawn rejects 64 KiB + 1");
        byte[] ok = makeSyncSpawnReq(16, villagerHash, 1.0, 64.0, 2.0);
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, null, 40, out, 8), "sync spawn null in");
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, ok, ok.length, null, 8), "sync spawn null out");
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, ok, 39, out, 8), "sync spawn short hdr");
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, ok, ok.length - 1, out, 8), "sync spawn len mismatch");
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, ok, ok.length + 1, out, 8), "sync spawn inLen > len");
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, ok, ok.length, out, 7), "sync spawn short outCap");
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, ok, ok.length, new byte[7], 8), "sync spawn short out");
        PlayerOpsCodec.putLe32(ok, 4, -1);
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, ok, ok.length, out, 8), "sync spawn neg snbtLen");
        PlayerOpsCodec.putLe32(ok, 4, Integer.MAX_VALUE);
        checkEq(-1, Mc264WorldOps.handleSyncCall(null, null, op, ok, ok.length, out, 8), "sync spawn overflow snbtLen");

        // Invalid typeHash / non-finite coords return 8 B with 0L (ENTITY_NULL).
        byte[] zeroType = makeSyncSpawnReq(16, 0L, 1.0, 64.0, 2.0);
        PlayerOpsCodec.putLe64(out, 0, -1L);
        checkEq(8, Mc264WorldOps.handleSyncCall(null, null, op, zeroType, zeroType.length, out, 8), "zero type rc");
        checkEq(0L, PlayerOpsCodec.le64(out, 0), "zero type -> 0L");
        byte[] nanPos = makeSyncSpawnReq(16, villagerHash, Double.NaN, 64.0, 2.0);
        PlayerOpsCodec.putLe64(out, 0, -1L);
        checkEq(8, Mc264WorldOps.handleSyncCall(null, null, op, nanPos, nanPos.length, out, 8), "NaN pos rc");
        checkEq(0L, PlayerOpsCodec.le64(out, 0), "NaN pos -> 0L");

        // Queued SUB_SPAWN_ENTITY_NBT fails closed on null server and OOB offset.
        check(!Mc264WorldOps.handleSpawnEntityNbt(null, null, new byte[56], 0, 56), "queued null srv rejected");
        check(!Mc264WorldOps.handleSpawnEntityNbt(null, null, new byte[56], -1, 56), "queued neg off rejected");
        // #2105: spawnEntityNbtInLevel classifies valid-payload missing level as handled no-op,
        // while unknown/forbidden entity types, malformed SNBT, and non-finite coords still fail closed.
        if (Mc264WorldOpsTest.class.getClassLoader().getResource("org/slf4j/LoggerFactory.class") != null) {
            boolean[] noOp = { false };
            byte[] emptySnbt = new byte[0];
            check(Mc264WorldOps.spawnEntityNbtInLevel(null, 160.5, 24.0, 2744.0, villagerHash, emptySnbt, 0, 0, PlayerOpsCodec.SNBT_MAX_BYTES, noOp) == null,
                "i2105: null level returns null entity");
            check(noOp[0], "i2105: valid villager spawn on absent level is handled no-op");
            noOp[0] = false;
            byte[] badSnbt = "{unclosed".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            Mc264WorldOps.spawnEntityNbtInLevel(null, 160.5, 24.0, 2744.0, villagerHash, badSnbt, 0, badSnbt.length, PlayerOpsCodec.SNBT_MAX_BYTES, noOp);
            check(!noOp[0], "i2105: malformed SNBT still fails closed");
            noOp[0] = false;
            long playerHash = Xxh64.hash("minecraft:player");
            Mc264WorldOps.spawnEntityNbtInLevel(null, 160.5, 24.0, 2744.0, playerHash, emptySnbt, 0, 0, PlayerOpsCodec.SNBT_MAX_BYTES, noOp);
            check(!noOp[0], "i2105: forbidden entity type still fails closed");
            noOp[0] = false;
            Mc264WorldOps.spawnEntityNbtInLevel(null, Double.NaN, 24.0, 2744.0, villagerHash, emptySnbt, 0, 0, PlayerOpsCodec.SNBT_MAX_BYTES, noOp);
            check(!noOp[0], "i2105: NaN coord still fails closed");
            noOp[0] = false;
            Mc264WorldOps.spawnEntityNbtInLevel(null, 160.5, 24.0, 2744.0, 0xDEAD_BEEF_1234L, emptySnbt, 0, 0, PlayerOpsCodec.SNBT_MAX_BYTES, noOp);
            check(!noOp[0], "i2105: unknown entity type still fails closed");
        }
    }

    /**
     * Issue #999 pure checks (runs on the 18-JAR compile-only {@code MARROW_MC264_CP} without
     * initializing {@code Bootstrap}, {@code Item}, or {@code ItemStack}).
     */
    private static void testItemCraftedPure() {
        check(!Mc264WorldOps.isMarrowCraftedItem(null), "i999: null is not Marrow crafted item");
        checkEq(0L, Mc264WorldOps.marrowItemHash(null), "i999: null marrowItemHash == 0");
        check(!Mc264WorldOps.isMarrowCraftDispatchSuppressed(), "i999: suppression initially false");
        Mc264WorldOps.onItemStackCraftedBy(null, null, null, 4);
        Mc264WorldOps.onCraftingMenuQuickCraft(null, null, null);
        Mc264WorldOps.onCraftingMenuQuickCraft(null, null, null, null);
        check(!Mc264WorldOps.isMarrowCraftDispatchSuppressed(), "i999: suppression stays false after null calls");

        // Bytecode contract: hook targets are public static with exact descriptors and zero reflection.
        try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream("Mc264WorldOps.class")) {
            check(is != null, "i999: Mc264WorldOps.class readable");
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean sawStackHook = false;
            boolean sawQuickHook = false;
            boolean sawReflect = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                String md = mm.methodType().stringValue();
                int flags = mm.flags().flagsMask();
                boolean pubStatic = (flags & (java.lang.classfile.ClassFile.ACC_PUBLIC
                    | java.lang.classfile.ClassFile.ACC_STATIC))
                    == (java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_STATIC);
                if (mn.equals("onItemStackCraftedBy")
                    && md.equals("(Lnet/minecraft/world/item/Item;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/player/Player;I)V")
                    && pubStatic) {
                    sawStackHook = true;
                } else if (mn.equals("onCraftingMenuQuickCraft")
                    && md.equals("(Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)V")
                    && pubStatic) {
                    sawQuickHook = true;
                }
                if ((mn.equals("onItemStackCraftedBy") || mn.equals("onCraftingMenuQuickCraft")
                    || mn.equals("onItemCraftedBy") || mn.equals("dispatchItemCrafted")
                    || mn.equals("dispatchItemCraftedRaw")) && mm.code().isPresent()) {
                    for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                        if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                            String owner = inv.owner().asInternalName();
                            if (owner.startsWith("java/lang/reflect/") || owner.equals("java/lang/Class")) {
                                sawReflect = true;
                            }
                        }
                    }
                }
            }
            check(sawStackHook, "i999: onItemStackCraftedBy public static signature");
            check(sawQuickHook, "i999: onCraftingMenuQuickCraft public static signature");
            check(!sawReflect, "i999: crafted hooks use zero reflection");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] failed reading Mc264WorldOps.class", ioe);
        }

        // Every Marrow item subclass that overrides onCraftedBy routes through Mc264WorldOps.onItemCraftedBy.
        String[] marrowItemClasses = {
            "MarrowItem.class",
            "MarrowBlockItem.class",
            "MarrowRangedItems$MarrowArrowItem.class",
            "MarrowRangedItems$MarrowBowItem.class",
            "MarrowRangedItems$MarrowCrossbowItem.class",
            "MarrowRangedItems$MarrowFishingRodItem.class",
            "MarrowRangedItems$MarrowShearsItem.class"
        };
        for (String cls : marrowItemClasses) {
            try (java.io.InputStream is = Mc264WorldOpsTest.class.getResourceAsStream(cls)) {
                check(is != null, "i999: readable " + cls);
                java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
                boolean delegates = false;
                for (java.lang.classfile.MethodModel mm : cm.methods()) {
                    if (!mm.methodName().stringValue().equals("onCraftedBy") || mm.code().isEmpty()) {
                        continue;
                    }
                    for (java.lang.classfile.CodeElement ce : mm.code().get()) {
                        if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                            && inv.owner().asInternalName().equals("com/marrow/mc264/Mc264WorldOps")
                            && inv.name().stringValue().equals("onItemCraftedBy")) {
                            delegates = true;
                        }
                    }
                }
                check(delegates, "i999: " + cls + " delegates onCraftedBy to Mc264WorldOps");
            } catch (java.io.IOException ioe) {
                throw new AssertionError("[Mc264WorldOpsTest] failed reading " + cls, ioe);
            }
        }

        // dispatchItemCraftedRaw gating, 4x4=16 torch accumulation, meta_id, and re-entrancy guard.
        java.nio.file.Path tmp;
        try {
            tmp = java.nio.file.Files.createTempDirectory("marrow-wops-craft-");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("[Mc264WorldOpsTest] temp dir failed", ioe);
        }
        StubCraftBackend be = new StubCraftBackend(com.marrow.hostcore.NativeBackend.create());
        HostCoreRuntime rt = new HostCoreRuntime(be, tmp, HostAbi.MC_26_4_1, true, false, true);
        try {
            check(rt.init(0L), "i999: runtime init");
            com.marrow.hostcore.OffHeapRegion fr = rt.hostFrame();
            long torchHash = Xxh64.hash("minecraft:torch");
            int[] calls = new int[1];
            int[] totalCount = new int[1];
            boolean[] reentrantBlocked = new boolean[1];
            byte[] setMetaReq = new byte[4];
            byte[] setMetaOut = new byte[1];
            be.onDispatch = hookBit -> {
                if (hookBit != HostAbi.HOOK_ITEM_ACTION) {
                    return 0;
                }
                calls[0]++;
                int c = fr.getInt(HostAbi.HF_HELD_STACK + 8L);
                checkEq(c, fr.getInt(HostAbi.HF_TARGET_BLOCK_ID), "i999: block_state_id matches count");
                checkEq(torchHash, fr.getLong(HostAbi.HF_COMBAT_LOOT_HASH), "i999: item hash");
                checkEq(77L, fr.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR), "i999: actor");
                checkEq(55, fr.getInt(HostAbi.HF_HELD_STACK + 12L), "i999: meta_id");
                checkEq(-1, fr.getInt(HostAbi.HF_CLICKED_FACE), "i999: face -1");
                checkEq(HostCoreRuntime.EV_FLAG_ITEM_CRAFTED | com.marrow.hostcore.WorldEventGate.EV_FLAG_SNEAKING,
                    fr.getInt(HostAbi.HF_INTERACT_FLAGS), "i999: flags");
                checkEq(12, fr.getInt(HostAbi.HF_PLAYER_BLOCK_POS), "i999: x");
                checkEq(65, fr.getInt(HostAbi.HF_PLAYER_BLOCK_POS + 4L), "i999: y");
                checkEq(-8, fr.getInt(HostAbi.HF_PLAYER_BLOCK_POS + 8L), "i999: z");
                totalCount[0] += c;
                // Vanilla (allowSetMeta=false) rejects item_crafted_set_meta.
                setMetaOut[0] = 1;
                checkEq(1, Mc264WorldOps.handleSyncCall(
                    null, null, PlayerOpsCodec.SYNC_OP_ITEM_CRAFTED_SET_META, setMetaReq, 4, setMetaOut, 1),
                    "i999: set_meta sync len");
                checkEq(0, setMetaOut[0], "i999: set_meta rejected when allowSetMeta=false");
                // Re-entrant dispatch is blocked while inside native dispatch.
                reentrantBlocked[0] = !Mc264WorldOps.dispatchItemCraftedRaw(
                    rt, null, 77L, 0, 12, 65, -8, false, false, torchHash, 4, 0, false);
                return 0;
            };

            // Unsubscribed: zero dispatches.
            fr.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, 0L);
            rt.syncHooksMask();
            check(!Mc264WorldOps.dispatchItemCraftedRaw(
                rt, null, 77L, 0, 12, 65, -8, true, false, torchHash, 4, 55, false),
                "i999: unsubscribed returns false");
            checkEq(0, calls[0], "i999: unsubscribed 0 calls");

            // Subscribed: non-positive count and zero hash are skipped.
            fr.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_ITEM_ACTION);
            rt.syncHooksMask();
            check(!Mc264WorldOps.dispatchItemCraftedRaw(
                rt, null, 77L, 0, 12, 65, -8, true, false, torchHash, 0, 55, false),
                "i999: count 0 skipped");
            check(!Mc264WorldOps.dispatchItemCraftedRaw(
                rt, null, 77L, 0, 12, 65, -8, true, false, torchHash, -4, 55, false),
                "i999: negative count skipped");
            check(!Mc264WorldOps.dispatchItemCraftedRaw(
                rt, null, 77L, 0, 12, 65, -8, true, false, 0L, 4, 55, false),
                "i999: zero hash skipped");
            checkEq(0, calls[0], "i999: invalid calls skipped");

            // 4 shift-click iterations of 4 torches = 16.
            for (int i = 0; i < 4; i++) {
                check(Mc264WorldOps.dispatchItemCraftedRaw(
                    rt, null, 77L, 0, 12, 65, -8, true, false, torchHash, 4, 55, false),
                    "i999: torch craft " + i);
            }
            checkEq(4, calls[0], "i999: 4 dispatches");
            checkEq(16, totalCount[0], "i999: 16 torches total");
            check(reentrantBlocked[0], "i999: re-entrant dispatch skipped");
        } finally {
            rt.shutdown();
            try {
                java.nio.file.Files.deleteIfExists(tmp);
            } catch (java.io.IOException ignored) {
                // Best-effort temp directory cleanup (may contain runtime files).
            }
        }
    }

    private static final class StubCraftBackend implements com.marrow.hostcore.NativeBackend {
        private final com.marrow.hostcore.NativeBackend delegate;
        java.util.function.LongToIntFunction onDispatch = hookBit -> 0;

        StubCraftBackend(com.marrow.hostcore.NativeBackend delegate) {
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
}
