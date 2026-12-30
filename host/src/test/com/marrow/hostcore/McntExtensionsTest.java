package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Unit tests for {@code TBL_STATE_PROP}/{@code MBSP}, {@code MITM}, {@code TBL_KEYBIND}, map colors, and break/item flags. */
public final class McntExtensionsTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkThrows(Runnable r, String msg) {
        checks++;
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("FAIL (expected IllegalArgumentException): " + msg);
    }

    private static int align8(int n) {
        return (n + 7) & ~7;
    }

    private static int[] addStr(ByteArrayOutputStream pool, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        int off = pool.size();
        pool.write(b, 0, b.length);
        return new int[] { off, b.length };
    }

    private static void putDir(ByteBuffer bb, int tbl, int off, int cnt, int stride, int ext) {
        int base = ItemDef88.MCNT_HEADER_BYTES + tbl * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        bb.putInt(base, off);
        bb.putInt(base + 4, cnt);
        bb.putInt(base + 8, stride);
        bb.putInt(base + 12, ext);
    }

    public static void main(String[] args) {
        testMapColorAndKeybindCategory();
        testEventAndItemFlags();
        testMbspMitmAndKeybinds();
        testScopedStatePropIds();
        testStateBitPropertyOverlap();
        testMttpAndTooltipWire();
        testMblxV1AndV2DescKey();
        testMblxFlagsHi();
        testMvprV1AndV2HeroGift();
        testMbapV1AndV2CfgKey();
        testMbapV3BoxAndMultiBinding();
        testMitxKeepCraftRemainderComponentsFlag();
        testMit2CraftDamage();
        testMblbFallingBlock();
        testMblbPlantBlocks();
        testMblbTorchBlocks();
        testMvblVanillaBlockLight();
        testMvblV2StateFilterAndCfgKey();
        testMbsoBlockOpenSounds();
        testMbciBlockCloneItems();
        testMbefBeaconEffects();
        testMsckStackClicks();
        testMbmdBlockModels();
        testMbtcToolChanges();
        testMradRaiders();
        testMvthVillagerThreats();
        testMiusItemUses();
        testMibkItemBreaks();
        testMimdItemModels();
        testMbcpBlockComparatorProps();
        testMbspBlockSignalProps();
        testMesdEntitySounds();
        testMeadEntityAdds();
        testMtmiTrimMaterialIcons();
        testMplsPlantSupports();
        testMdciMidcIntComponents();
        testMbsaBlockShapeAliases();
        testMbhoBlockHeldOutlines();
        System.out.println("McntExtensionsTest: OK (" + checks + " checks)");
    }

    private static void testMapColorAndKeybindCategory() {
        check(McntDefs.extractMapColorRgb(0) == -1, "0 -> unspecified");
        check(McntDefs.extractMapColorRgb(0xFF707070) == 0x707070, "ARGB stone");
        check(McntDefs.extractMapColorRgb(0x707070FF) == 0x707070, "RGBA stone");
        check(McntDefs.extractMapColorRgb(0xFF8F7748) == 0x8F7748, "ARGB wood");
        check(McntDefs.extractMapColorRgb(0x00707070) == 0x707070, "24-bit RGB");
        check(McntDefs.extractMapColorRgb(0xFFFFFFFF) == 0xFFFFFF, "white");

        check(Arrays.equals(new String[] { "theoneprobe", "keys" },
            McntDefs.parseKeybindCategory("key.category.theoneprobe.keys", "theoneprobe")), "26.4 key.category.*");
        check(Arrays.equals(new String[] { "constructionwand", "constructionwand" },
            McntDefs.parseKeybindCategory("key.categories.constructionwand", "constructionwand")), "legacy key.categories.<mod>");
        check(Arrays.equals(new String[] { "minecraft", "misc" },
            McntDefs.parseKeybindCategory("key.categories.misc", "demo")), "vanilla misc");
        check(Arrays.equals(new String[] { "demo", "custom" },
            McntDefs.parseKeybindCategory("demo:custom", "demo")), "explicit ns:path");
        check(Arrays.equals(new String[] { "jei", "jei" },
            McntDefs.parseKeybindCategory("jei", "jei")), "bare mod category");
        check(McntDefs.parseKeybindCategory("", "demo") == null, "empty category rejected");

        check(McntDefs.isValidPropertyToken("half_2"), "valid prop token");
        check(!McntDefs.isValidPropertyToken("Half"), "uppercase rejected");
        check(!McntDefs.isValidPropertyToken("a-b"), "hyphen rejected");
        check(!McntDefs.isValidPropertyToken(""), "empty rejected");
        check(Msh2ShapeReader.MAX_STATE_KEY == 4095, "MSH2 MAX_STATE_KEY=4095");
    }

    private static void testEventAndItemFlags() {
        int brk = WorldEventGate.packEventFlags(WorldEventGate.EV_BLOCK_BREAK, 0, true,
            WorldEventGate.EV_FLAG_CAN_HARVEST | WorldEventGate.EV_FLAG_CREATIVE | (1 << 12));
        check((brk & WorldEventGate.EV_FLAG_CAN_HARVEST) != 0, "CAN_HARVEST kept on BREAK");
        check((brk & WorldEventGate.EV_FLAG_CREATIVE) != 0, "CREATIVE kept on BREAK");
        check((brk & (1 << 12)) == 0, "unknown bit stripped");

        int inter = WorldEventGate.packEventFlags(WorldEventGate.EV_BLOCK_INTERACT, 0, false,
            WorldEventGate.EV_FLAG_CAN_HARVEST);
        check((inter & WorldEventGate.EV_FLAG_CAN_HARVEST) == 0, "CAN_HARVEST stripped on INTERACT");
        int place = WorldEventGate.packEventFlags(WorldEventGate.EV_BLOCK_PLACE, 0, false,
            WorldEventGate.EV_FLAG_CAN_HARVEST);
        check((place & WorldEventGate.EV_FLAG_CAN_HARVEST) == 0, "CAN_HARVEST stripped on PLACE");

        check(ItemDetailsCodec.FLAG_MASK == 0x003F_FFFF, "ItemDetails FLAG_MASK=0x3FFFFF");
        byte[] sum = new byte[ItemDetailsCodec.SUMMARY_BYTES];
        int inFlags = ItemDetailsCodec.FLAG_GLINT
            | (ItemDetailsCodec.EQUIP_HEAD << ItemDetailsCodec.FLAG_EQUIP_SLOT_SHIFT)
            | (ItemDetailsCodec.FLAG_MASK + 1);
        check(ItemDetailsCodec.encodeSummary(sum, 0, 1, 0, 165, inFlags, 0L, 0, 0, 0) == 36, "encodeSummary");
        int outFlags = Xxh64.le32(sum, 12);
        check(((outFlags & ItemDetailsCodec.FLAG_EQUIP_SLOT_MASK) >>> ItemDetailsCodec.FLAG_EQUIP_SLOT_SHIFT)
            == ItemDetailsCodec.EQUIP_HEAD, "EQUIP_HEAD preserved");
        check((outFlags & (ItemDetailsCodec.FLAG_MASK + 1)) == 0, "reserved flag stripped");
    }

    private static void testMbspMitmAndKeybinds() {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] sBlk = addStr(pool, "fwaystones:waystone");
        int[] sHalf = addStr(pool, "fwaystones:half");
        int[] sHalfVals = addStr(pool, "lower,upper");
        int[] sMossy = addStr(pool, "fwaystones:mossy");
        int[] sAge = addStr(pool, "demo:age");
        int[] sKb = addStr(pool, "theoneprobe:toggle_visible");
        int[] sKbCat = addStr(pool, "key.category.theoneprobe.keys");
        int[] sRep = addStr(pool, "#minecraft:iron_tool_materials");
        int[] sAst = addStr(pool, "minecraft:iron");
        int[] sSnd = addStr(pool, "minecraft:item.armor.equip_iron");
        byte[] poolBytes = pool.toByteArray();

        int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES; // 320
        int kbOff = align8(blkOff + McntDefs.STRIDE_BLOCK);
        int spOff = align8(kbOff + McntDefs.STRIDE_KEYBIND);
        int poolOff = align8(spOff + 3 * McntDefs.STRIDE_STATE_PROP);
        int mbspOff = align8(poolOff + poolBytes.length);
        int mbspLen = McntDefs.MBSP_HEADER_BYTES + McntDefs.STRIDE_MBSP_ENTRY + 2 * 4;
        int mitmOff = align8(mbspOff + mbspLen);
        int mitmLen = McntDefs.MITM_HEADER_BYTES + McntDefs.STRIDE_ITEM_META;
        int total = mitmOff + mitmLen;

        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, 1 | McntDefs.MCNT_FLAG_BLOCK_STATE_PROPS | McntDefs.MCNT_FLAG_ITEM_META);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);

        putDir(bb, McntDefs.TBL_BLOCK, blkOff, 1, McntDefs.STRIDE_BLOCK, 0);
        putDir(bb, McntDefs.TBL_CHEMICAL, 0, 0, 0, mitmOff);
        putDir(bb, McntDefs.TBL_KEYBIND, kbOff, 1, McntDefs.STRIDE_KEYBIND, 0);
        putDir(bb, McntDefs.TBL_STATE_PROP, spOff, 3, McntDefs.STRIDE_STATE_PROP, mbspOff);

        // Block 0
        bb.putLong(blkOff, Xxh64.hash("fwaystones:waystone"));
        bb.putInt(blkOff + 8, sBlk[0]);
        bb.putInt(blkOff + 12, sBlk[1]);
        bb.putFloat(blkOff + 16, 4.0f);
        bb.putFloat(blkOff + 20, 6.0f);
        raw[blkOff + McntDefs.BLOCK_SOUND_OFFSET] = (byte) McntDefs.BLOCK_SOUND_DEEPSLATE;
        bb.putShort(blkOff + 30, (short) (McntDefs.STATE_FACING | McntDefs.STATE_WATERLOGGED));
        bb.putInt(blkOff + 44, 0x707070FF);

        // Keybind 0
        bb.putLong(kbOff, Xxh64.hash("theoneprobe:toggle_visible"));
        bb.putInt(kbOff + 8, sKb[0]);
        bb.putInt(kbOff + 12, sKb[1]);
        bb.putInt(kbOff + 16, sKbCat[0]);
        bb.putInt(kbOff + 20, sKbCat[1]);
        bb.putShort(kbOff + 24, (short) 0);
        bb.putShort(kbOff + 26, (short) 0);
        raw[kbOff + 28] = McntDefs.KEYCTX_INGAME;

        // StateProp 0: mossy (bool), 1: half (enum lower,upper), 2: age (int 0..3)
        bb.putLong(spOff, Xxh64.hash("fwaystones:mossy"));
        bb.putInt(spOff + 8, sMossy[0]); bb.putInt(spOff + 12, sMossy[1]);
        raw[spOff + 24] = McntDefs.PROP_BOOL; raw[spOff + 25] = 1;
        bb.putShort(spOff + 26, (short) 2);

        int sp1 = spOff + 32;
        bb.putLong(sp1, Xxh64.hash("fwaystones:half"));
        bb.putInt(sp1 + 8, sHalf[0]); bb.putInt(sp1 + 12, sHalf[1]);
        bb.putInt(sp1 + 16, sHalfVals[0]); bb.putInt(sp1 + 20, sHalfVals[1]);
        raw[sp1 + 24] = McntDefs.PROP_ENUM; raw[sp1 + 25] = 1;
        bb.putShort(sp1 + 26, (short) 2);

        int sp2 = spOff + 64;
        bb.putLong(sp2, Xxh64.hash("demo:age"));
        bb.putInt(sp2 + 8, sAge[0]); bb.putInt(sp2 + 12, sAge[1]);
        raw[sp2 + 24] = McntDefs.PROP_INT; raw[sp2 + 25] = 2;
        bb.putShort(sp2 + 26, (short) 4);
        bb.putShort(sp2 + 28, (short) 0);

        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);

        // MBSP links block 0 -> [1 (half), 0 (mossy)] in exact insertion order (not sorted by propIdx).
        bb.putInt(mbspOff, McntDefs.MBSP_MAGIC);
        bb.putInt(mbspOff + 4, 1);
        bb.putInt(mbspOff + 8, McntDefs.STRIDE_MBSP_ENTRY);
        bb.putInt(mbspOff + 12, 2);
        bb.putInt(mbspOff + 16, 0);
        bb.putShort(mbspOff + 20, (short) 0);
        raw[mbspOff + 22] = 2;
        raw[mbspOff + 23] = 0;
        bb.putInt(mbspOff + 24, 1);
        bb.putInt(mbspOff + 28, 0);

        // MITM entry for item_idx 1 (of 2)
        bb.putInt(mitmOff, McntDefs.MITM_MAGIC);
        bb.putInt(mitmOff + 4, 1);
        bb.putInt(mitmOff + 8, McntDefs.STRIDE_ITEM_META);
        bb.putInt(mitmOff + 12, McntDefs.MITM_VERSION);
        bb.putInt(mitmOff + 16, 1);
        bb.putInt(mitmOff + 20, 0);
        bb.putInt(mitmOff + 24, sRep[0]); bb.putInt(mitmOff + 28, sRep[1]);
        bb.putInt(mitmOff + 32, sAst[0]); bb.putInt(mitmOff + 36, sAst[1]);
        bb.putInt(mitmOff + 40, sSnd[0]); bb.putInt(mitmOff + 44, sSnd[1]);

        McntDefs.BlockDef[] blocks = McntDefs.decodeBlocksFromMcnt(raw, 0);
        check(blocks.length == 1, "1 block decoded");
        check(blocks[0].sound() == McntDefs.BLOCK_SOUND_DEEPSLATE, "MBSP preserves BlockDef sound");
        List<McntDefs.StatePropDef> linked = blocks[0].stateProps();
        check(linked.size() == 2, "2 linked MBSP props");
        check("half".equals(linked.get(0).propName()) && linked.get(0).isDoubleBlockHalf(), "first is half (DoubleBlockHalf)");
        check(linked.get(0).allowedValueStrings().equals(Set.of("lower", "upper")), "half allowed values");
        check("mossy".equals(linked.get(1).propName()) && !linked.get(1).isDoubleBlockHalf(), "second is mossy");
        check(linked.get(1).allowedValueStrings().equals(Set.of("false", "true")), "mossy allowed values");

        McntDefs.StatePropDef[] allProps = McntDefs.parseStateProps(raw);
        check(allProps[2].allowedValueStrings().equals(Set.of("0", "1", "2", "3")), "age 0..3");

        McntDefs.KeybindDef[] kbs = McntDefs.parseKeybinds(raw, 5);
        check(kbs.length == 1 && kbs[0].defId() == 5, "keybind rebased");
        check("theoneprobe:toggle_visible".equals(kbs[0].id()) && kbs[0].defaultKey() == 0, "keybind fields");

        Map<Integer, McntDefs.ItemMeta> metas = McntDefs.parseItemMeta(raw, 2, 10);
        check(metas.size() == 1 && metas.containsKey(11), "MITM rebased to 11");
        McntDefs.ItemMeta im = metas.get(11);
        check("#minecraft:iron_tool_materials".equals(im.repairIngredient()), "MITM repair");
        check("minecraft:iron".equals(im.equipAsset()), "MITM asset");
        check("minecraft:item.armor.equip_iron".equals(im.equipSound()), "MITM sound");

        // Negative validation checks.
        byte[] badMbsp = raw.clone();
        ByteBuffer.wrap(badMbsp).order(ByteOrder.LITTLE_ENDIAN).putInt(mbspOff + 24, 99);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badMbsp, 0), "MBSP prop_idx OOB");

        byte[] badMitm = raw.clone();
        ByteBuffer.wrap(badMitm).order(ByteOrder.LITTLE_ENDIAN).putInt(mitmOff + 20, 1);
        checkThrows(() -> McntDefs.parseItemMeta(badMitm, 2, 0), "MITM non-zero flags");
    }

    private static byte[] buildStatePropMcnt(
        String[] blockIds,
        String[] propIds,
        int[] propKinds,
        String[] propValues,
        int[][] blockPropLinks
    ) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[][] sBlocks = new int[blockIds.length][];
        for (int i = 0; i < blockIds.length; i++) {
            sBlocks[i] = addStr(pool, blockIds[i]);
        }
        int[][] sProps = new int[propIds.length][];
        int[][] sVals = new int[propIds.length][];
        for (int i = 0; i < propIds.length; i++) {
            sProps[i] = addStr(pool, propIds[i]);
            sVals[i] = propValues[i].isEmpty() ? new int[] { 0, 0 } : addStr(pool, propValues[i]);
        }
        byte[] poolBytes = pool.toByteArray();

        int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int spOff = align8(blkOff + blockIds.length * McntDefs.STRIDE_BLOCK);
        int poolOff = align8(spOff + propIds.length * McntDefs.STRIDE_STATE_PROP);
        int entryCount = 0;
        int indexCount = 0;
        for (int[] links : blockPropLinks) {
            if (links.length > 0) {
                entryCount++;
                indexCount += links.length;
            }
        }
        boolean hasMbsp = entryCount > 0;
        int mbspOff = hasMbsp ? align8(poolOff + poolBytes.length) : 0;
        int mbspLen = hasMbsp ? McntDefs.MBSP_HEADER_BYTES + entryCount * McntDefs.STRIDE_MBSP_ENTRY + indexCount * 4 : 0;
        int total = hasMbsp ? mbspOff + mbspLen : poolOff + poolBytes.length;

        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, hasMbsp ? (1 | McntDefs.MCNT_FLAG_BLOCK_STATE_PROPS) : 1);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);

        if (blockIds.length > 0) {
            putDir(bb, McntDefs.TBL_BLOCK, blkOff, blockIds.length, McntDefs.STRIDE_BLOCK, 0);
        }
        putDir(bb, McntDefs.TBL_STATE_PROP, spOff, propIds.length, McntDefs.STRIDE_STATE_PROP, mbspOff);

        for (int i = 0; i < blockIds.length; i++) {
            int at = blkOff + i * McntDefs.STRIDE_BLOCK;
            bb.putLong(at, Xxh64.hash(blockIds[i]));
            bb.putInt(at + 8, sBlocks[i][0]);
            bb.putInt(at + 12, sBlocks[i][1]);
            bb.putFloat(at + 16, 1.5f);
            bb.putFloat(at + 20, 6.0f);
        }
        for (int i = 0; i < propIds.length; i++) {
            int at = spOff + i * McntDefs.STRIDE_STATE_PROP;
            bb.putLong(at, Xxh64.hash(propIds[i]));
            bb.putInt(at + 8, sProps[i][0]);
            bb.putInt(at + 12, sProps[i][1]);
            bb.putInt(at + 16, sVals[i][0]);
            bb.putInt(at + 20, sVals[i][1]);
            raw[at + 24] = (byte) propKinds[i];
            int valCount = propKinds[i] == McntDefs.PROP_ENUM ? propValues[i].split(",", -1).length : 2;
            raw[at + 25] = (byte) (valCount > 2 ? 2 : 1);
            bb.putShort(at + 26, (short) valCount);
        }
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);

        if (hasMbsp) {
            bb.putInt(mbspOff, McntDefs.MBSP_MAGIC);
            bb.putInt(mbspOff + 4, entryCount);
            bb.putInt(mbspOff + 8, McntDefs.STRIDE_MBSP_ENTRY);
            bb.putInt(mbspOff + 12, indexCount);
            int recOff = mbspOff + McntDefs.MBSP_HEADER_BYTES;
            int idxOff = recOff + entryCount * McntDefs.STRIDE_MBSP_ENTRY;
            int curStart = 0;
            for (int bi = 0; bi < blockPropLinks.length; bi++) {
                int[] links = blockPropLinks[bi];
                if (links.length == 0) {
                    continue;
                }
                bb.putInt(recOff, bi);
                bb.putShort(recOff + 4, (short) curStart);
                raw[recOff + 6] = (byte) links.length;
                raw[recOff + 7] = 0;
                recOff += McntDefs.STRIDE_MBSP_ENTRY;
                for (int pidx : links) {
                    bb.putInt(idxOff + curStart * 4, pidx);
                    curStart++;
                }
            }
        }
        return raw;
    }

    private static void testScopedStatePropIds() {
        // Valid unscoped, scoped, nested-scope, and dotted/hyphenated-namespace IDs.
        check("north".equals(McntDefs.parseStatePropName("tconstruct:north")), "unscoped ns:name");
        check("north".equals(McntDefs.parseStatePropName("tconstruct:channel/north")), "scoped ns:scope/name");
        check("north_1".equals(McntDefs.parseStatePropName("tconstruct:smeltery/channel_2/north_1")),
            "nested scoped ns:a/b/name");
        check("north".equals(McntDefs.parseStatePropName("my-mod.v2:scope_1/north")),
            "namespace allows hyphen and dot");

        // Invalid IDs fail closed in parseStatePropName, parseStateProps, and decodeBlocksFromMcnt.
        checkThrows(() -> McntDefs.parseStatePropName(null), "null state prop id rejected");
        String[] invalidIds = {
            "",
            "north",
            ":north",
            "ns:",
            "ns:/",
            "ns://",
            "ns:/north",
            "ns:scope/",
            "ns:a//north",
            "ns:a/b/",
            "ns:Scope/north",
            "ns:scope/North",
            "ns:a-b/north",
            "ns:scope/a-b",
            "ns:../north",
            "ns:./north",
            "ns:a:b",
            "ns:a:b/north",
            "ns:scope\\north",
            "ns:scope/north ",
            "ns:scope/north\n",
            "NS:north",
            "ns/bad:north"
        };
        for (String bad : invalidIds) {
            checkThrows(() -> McntDefs.parseStatePropName(bad), "parseStatePropName rejects '" + bad + "'");
            byte[] badRaw = buildStatePropMcnt(
                new String[] { "tconstruct:blk" },
                new String[] { bad },
                new int[] { McntDefs.PROP_BOOL },
                new String[] { "" },
                new int[][] { { 0 } });
            checkThrows(() -> McntDefs.parseStateProps(badRaw), "parseStateProps rejects '" + bad + "'");
            checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badRaw, 0), "decodeBlocksFromMcnt rejects '" + bad + "'");
        }

        // Same namespace, distinct scoped TBL_STATE_PROP entries sharing derived propName on different blocks.
        byte[] okRaw = buildStatePropMcnt(
            new String[] { "tconstruct:platform", "tconstruct:seared_channel" },
            new String[] { "tconstruct:north", "tconstruct:channel/north", "tconstruct:smeltery/door/half" },
            new int[] { McntDefs.PROP_BOOL, McntDefs.PROP_ENUM, McntDefs.PROP_ENUM },
            new String[] { "", "none,in,out", "lower,upper" },
            new int[][] { { 0 }, { 1, 2 } });
        McntDefs.StatePropDef[] props = McntDefs.parseStateProps(okRaw);
        check(props.length == 3, "3 scoped/unscoped state props parsed");
        check("tconstruct:north".equals(props[0].id()) && "north".equals(props[0].propName()),
            "unscoped north keeps id and propName");
        check("tconstruct:channel/north".equals(props[1].id()) && "north".equals(props[1].propName()),
            "scoped channel/north keeps full id and derives north");
        check(props[0].idHash() != props[1].idHash(), "unscoped and scoped north have distinct idHash");
        check("half".equals(props[2].propName()) && props[2].isDoubleBlockHalf(),
            "nested scoped half recognized as DoubleBlockHalf");

        McntDefs.BlockDef[] blocks = McntDefs.decodeBlocksFromMcnt(okRaw, 0);
        check(blocks.length == 2, "2 blocks decoded with same-name scoped props");
        check(blocks[0].stateProps().size() == 1
                && blocks[0].stateProps().get(0).allowedValueStrings().equals(Set.of("false", "true")),
            "platform gets bool north");
        check(blocks[1].stateProps().size() == 2
                && blocks[1].stateProps().get(0).allowedValueStrings().equals(Set.of("none", "in", "out"))
                && "half".equals(blocks[1].stateProps().get(1).propName()),
            "seared_channel gets enum north + scoped half");

        // Same block linking two distinct TBL_STATE_PROP entries with the same derived propName fails closed.
        String[][] collidingPairs = {
            { "tconstruct:north", "tconstruct:channel/north" },
            { "tconstruct:a/north", "tconstruct:b/north" },
            { "mod_a:north", "mod_b:north" }
        };
        for (String[] pair : collidingPairs) {
            byte[] dupRaw = buildStatePropMcnt(
                new String[] { "tconstruct:broken" },
                pair,
                new int[] { McntDefs.PROP_BOOL, McntDefs.PROP_ENUM },
                new String[] { "", "none,in,out" },
                new int[][] { { 0, 1 } });
            checkThrows(() -> McntDefs.decodeBlocksFromMcnt(dupRaw, 0),
                "MBSP rejects colliding propName: " + pair[0] + " vs " + pair[1]);
        }

        // Direct BlockDef construction also fails closed on distinct entries sharing propName,
        // while keeping identical-entry tolerance and STATE_DOUBLE_HALF + single ext:half compatibility.
        McntDefs.StatePropDef pA = new McntDefs.StatePropDef(
            0, "tconstruct:a/north", "north", Xxh64.hash("tconstruct:a/north"),
            McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
        McntDefs.StatePropDef pB = new McntDefs.StatePropDef(
            1, "tconstruct:b/north", "north", Xxh64.hash("tconstruct:b/north"),
            McntDefs.PROP_ENUM, 2, 3, 0, 0, List.of("none", "in", "out"));
        checkThrows(() -> new McntDefs.BlockDef(
            0, "tconstruct:broken", Xxh64.hash("tconstruct:broken"), 1.0f, 1.0f, 0, 0,
            McntDefs.RENDER_SOLID, 0, 0, McntDefs.BLK_OPAQUE, 0, 0, 0,
            McntDefs.BlockBase.NONE, List.of(pA, pB)),
            "BlockDef rejects distinct stateProps with duplicate propName");
        McntDefs.validateDistinctStatePropNames("tconstruct:same", List.of(pA, pA));
        McntDefs.StatePropDef halfProp = new McntDefs.StatePropDef(
            0, "ext:half", "half", Xxh64.hash("ext:half"),
            McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
        McntDefs.BlockDef tallCompat = new McntDefs.BlockDef(
            0, "ext:tall", Xxh64.hash("ext:tall"), 1.0f, 1.0f, 0, 0,
            McntDefs.RENDER_SOLID, 0, McntDefs.STATE_DOUBLE_HALF, McntDefs.BLK_OPAQUE, 0, 0, 0,
            McntDefs.BlockBase.NONE, List.of(halfProp));
        check(tallCompat.stateProps().size() == 1, "STATE_DOUBLE_HALF + single ext:half remains allowed");
    }

    private static McntDefs.StatePropDef makeProp(
        String id, int kind, int bitWidth, int valueCount, int minVal, int defaultVal, List<String> enumValues
    ) {
        return new McntDefs.StatePropDef(
            0, id, McntDefs.parseStatePropName(id), Xxh64.hash(id),
            kind, bitWidth, valueCount, minVal, defaultVal, enumValues);
    }

    private static void testStateBitPropertyOverlap() {
        // stateBitNameForProperty covers all 10 STATE_* bits, precedence, and null/unset cases.
        check(McntDefs.stateBitNameForProperty(0, "facing") == null, "no stateBits -> null");
        check(McntDefs.stateBitNameForProperty(McntDefs.STATE_FACING, null) == null, "null name -> null");
        check(McntDefs.stateBitNameForProperty(McntDefs.STATE_FACING, "direction") == null, "unowned name -> null");
        check(McntDefs.stateBitNameForProperty(McntDefs.STATE_FACING_6, "facing_6") == null, "facing_6 unowned");
        check("STATE_FACING".equals(McntDefs.stateBitNameForProperty(McntDefs.STATE_FACING, "facing")),
            "STATE_FACING owns facing");
        check("STATE_FACING_6".equals(McntDefs.stateBitNameForProperty(McntDefs.STATE_FACING_6, "facing")),
            "STATE_FACING_6 owns facing");
        check("STATE_FACING_6".equals(McntDefs.stateBitNameForProperty(
            McntDefs.STATE_FACING_6 | McntDefs.STATE_FACING, "facing")),
            "STATE_FACING_6 takes precedence over STATE_FACING");
        check("STATE_LIT".equals(McntDefs.stateBitNameForProperty(McntDefs.STATE_LIT, "lit")), "STATE_LIT");
        check("STATE_TIER".equals(McntDefs.stateBitNameForProperty(McntDefs.STATE_TIER, "tier")), "STATE_TIER");
        check("STATE_AXIS".equals(McntDefs.stateBitNameForProperty(McntDefs.STATE_AXIS, "axis")), "STATE_AXIS");
        check("STATE_OPEN".equals(McntDefs.stateBitNameForProperty(McntDefs.STATE_OPEN, "open")), "STATE_OPEN");
        check("STATE_POWERED".equals(McntDefs.stateBitNameForProperty(McntDefs.STATE_POWERED, "powered")), "STATE_POWERED");
        check("STATE_WATERLOGGED".equals(McntDefs.stateBitNameForProperty(McntDefs.STATE_WATERLOGGED, "waterlogged")),
            "STATE_WATERLOGGED");
        check("STATE_ACTIVE".equals(McntDefs.stateBitNameForProperty(McntDefs.STATE_ACTIVE, "active")), "STATE_ACTIVE");
        check("STATE_DOUBLE_HALF".equals(McntDefs.stateBitNameForProperty(McntDefs.STATE_DOUBLE_HALF, "half")),
            "STATE_DOUBLE_HALF");

        // Null / unset stateBits never match.
        McntDefs.StatePropDef mekActive = makeProp("mekanism:active", McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
        check(!McntDefs.matchesStateBitProperty(0, mekActive), "0 stateBits does not match");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_ACTIVE, null), "null prop does not match");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_LIT, mekActive), "wrong bit does not match");

        // Real Marrow Tech / Workshop compatible duplicates (issue #985) match cleanly.
        McntDefs.StatePropDef mekFacing = makeProp("mekanism:facing", McntDefs.PROP_DIR, 2, 4, 0, 0, List.of());
        McntDefs.StatePropDef mekWater = makeProp("mekanism:waterlogged", McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
        McntDefs.StatePropDef eioFacing = makeProp("enderio:facing", McntDefs.PROP_DIR, 2, 4, 0, 0, List.of());
        McntDefs.StatePropDef eioLit = makeProp("enderio:lit", McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
        McntDefs.StatePropDef eioPowered = makeProp("enderio:powered", McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
        McntDefs.StatePropDef eioWater = makeProp("enderio:waterlogged", McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
        McntDefs.StatePropDef rsActive = makeProp("refinedstorage:active", McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
        McntDefs.StatePropDef rsPowered = makeProp("refinedstorage:powered", McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
        McntDefs.StatePropDef lioFacing6 = makeProp("laserio:facing", McntDefs.PROP_DIR, 3, 6, 0, 2, List.of());
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_ACTIVE, mekActive), "mekanism:active matches");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_FACING, mekFacing), "mekanism:facing matches");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_WATERLOGGED, mekWater), "mekanism:waterlogged matches");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_FACING, eioFacing), "enderio:facing matches");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_LIT, eioLit), "enderio:lit matches");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_POWERED, eioPowered), "enderio:powered matches");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_WATERLOGGED, eioWater), "enderio:waterlogged matches");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_ACTIVE, rsActive), "refinedstorage:active matches");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_POWERED, rsPowered), "refinedstorage:powered matches");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_FACING_6 | McntDefs.STATE_FACING, lioFacing6),
            "6-way PROP_DIR matches STATE_FACING_6");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_OPEN,
            makeProp("ext:open", McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of())), "open bool matches");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_ACTIVE,
            makeProp("ext:machine/active", McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of())), "scoped active matches");

        // Facing cardinality mismatches and PROP_ENUM equivalents.
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_FACING, lioFacing6),
            "6-way PROP_DIR conflicts with 4-way STATE_FACING");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_FACING_6, mekFacing),
            "4-way PROP_DIR conflicts with 6-way STATE_FACING_6");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_FACING_6 | McntDefs.STATE_FACING, mekFacing),
            "4-way PROP_DIR conflicts when STATE_FACING_6 overrides STATE_FACING");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_FACING,
            makeProp("ext:facing", McntDefs.PROP_ENUM, 2, 4, 0, 0, List.of("north", "east", "south", "west"))),
            "4-way PROP_ENUM matches STATE_FACING");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_FACING,
            makeProp("ext:facing", McntDefs.PROP_ENUM, 2, 4, 0, 0, List.of("north", "north", "south", "east"))),
            "duplicate-value PROP_ENUM does not match STATE_FACING");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_FACING_6,
            makeProp("ext:facing", McntDefs.PROP_ENUM, 3, 6, 0, 0,
                List.of("north", "south", "east", "west", "up", "down"))),
            "6-way PROP_ENUM matches STATE_FACING_6");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_FACING,
            makeProp("ext:facing", McntDefs.PROP_INT, 2, 4, 0, 0, List.of())),
            "PROP_INT facing conflicts with STATE_FACING");

        // Boolean default/kind mismatches.
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_LIT,
            makeProp("ext:lit", McntDefs.PROP_BOOL, 1, 2, 0, 1, List.of())),
            "PROP_BOOL default=true conflicts with STATE_LIT default=false");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_ACTIVE,
            makeProp("ext:active", McntDefs.PROP_ENUM, 2, 3, 0, 0, List.of("off", "idle", "on"))),
            "PROP_ENUM active conflicts with STATE_ACTIVE");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_POWERED,
            makeProp("ext:powered", McntDefs.PROP_INT, 4, 16, 0, 0, List.of())),
            "PROP_INT powered conflicts with STATE_POWERED");

        // STATE_TIER (int 0..3, default 0) vs matching int and conflicting mod-side PROP_ENUMs.
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_TIER,
            makeProp("ext:tier", McntDefs.PROP_INT, 2, 4, 0, 0, List.of())), "int 0..3 matches STATE_TIER");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_TIER,
            makeProp("ext:tier", McntDefs.PROP_INT, 2, 4, 1, 0, List.of())), "int 1..4 conflicts with STATE_TIER");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_TIER,
            makeProp("ext:tier", McntDefs.PROP_INT, 3, 5, 0, 0, List.of())), "int 0..4 conflicts with STATE_TIER");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_TIER,
            makeProp("ext:tier", McntDefs.PROP_INT, 2, 4, 0, 1, List.of())), "int default=1 conflicts with STATE_TIER");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_TIER,
            makeProp("mekanism:tier", McntDefs.PROP_ENUM, 3, 5, 0, 0,
                List.of("basic", "advanced", "elite", "ultimate", "creative"))),
            "mekanism:tier 5-value enum conflicts with STATE_TIER");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_TIER,
            makeProp("enderio:tier", McntDefs.PROP_ENUM, 2, 4, 0, 0,
                List.of("simple", "basic", "advanced", "vibrant"))),
            "enderio:tier 4-value enum conflicts with STATE_TIER");

        // STATE_AXIS and STATE_DOUBLE_HALF.
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_AXIS,
            makeProp("ext:axis", McntDefs.PROP_AXIS, 2, 3, 0, 1, List.of())), "3-way PROP_AXIS matches STATE_AXIS");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_AXIS,
            makeProp("ext:axis", McntDefs.PROP_AXIS, 1, 2, 0, 0, List.of())), "2-way PROP_AXIS conflicts with STATE_AXIS");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_AXIS,
            makeProp("ext:axis", McntDefs.PROP_ENUM, 2, 3, 0, 1, List.of("x", "y", "z"))),
            "x,y,z PROP_ENUM matches STATE_AXIS");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_AXIS,
            makeProp("ext:axis", McntDefs.PROP_ENUM, 1, 2, 0, 0, List.of("x", "z"))),
            "x,z PROP_ENUM conflicts with STATE_AXIS");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_DOUBLE_HALF,
            makeProp("ext:half", McntDefs.PROP_ENUM, 1, 2, 0, 0, List.of("lower", "upper"))),
            "lower,upper default=0 matches STATE_DOUBLE_HALF");
        check(McntDefs.matchesStateBitProperty(McntDefs.STATE_DOUBLE_HALF,
            makeProp("ext:half", McntDefs.PROP_ENUM, 1, 2, 0, 1, List.of("upper", "lower"))),
            "upper,lower default=1 (lower) matches STATE_DOUBLE_HALF");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_DOUBLE_HALF,
            makeProp("ext:half", McntDefs.PROP_ENUM, 1, 2, 0, 1, List.of("lower", "upper"))),
            "lower,upper default=1 (upper) conflicts with STATE_DOUBLE_HALF");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_DOUBLE_HALF,
            makeProp("ext:half", McntDefs.PROP_ENUM, 1, 2, 0, 0, List.of("bottom", "top"))),
            "bottom,top conflicts with STATE_DOUBLE_HALF");
        check(!McntDefs.matchesStateBitProperty(McntDefs.STATE_DOUBLE_HALF,
            makeProp("ext:half", McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of())),
            "PROP_BOOL half conflicts with STATE_DOUBLE_HALF");
    }

    private static void testMttpAndTooltipWire() {
        check(McntDefs.MCNT_MTTP_DIR_EXT_OFF == 0xAC, "MTTP dir ext offset is 0xAC (TBL_EFFECT + 12)");
        check(McntDefs.MCNT_MTTP_DIR_EXT_OFF
            == ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_EFFECT * ItemDef88.MCNT_DIR_ENTRY_BYTES + 12,
            "MTTP dir ext offset matches TBL_EFFECT");

        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] k0 = addStr(pool, "tooltip.wand.desc");
        int[] k1 = addStr(pool, "tooltip.wand.shift");
        int[] k2 = addStr(pool, "tooltip.chisel.caf\u00e9");
        int[] kCtrl = addStr(pool, "bad\nkey");
        byte[] poolBytes = pool.toByteArray();

        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mttpOff = align8(poolOff + poolBytes.length);
        int entriesOff = mttpOff + McntDefs.MTTP_HEADER_BYTES;
        int linesOff = entriesOff + 2 * McntDefs.STRIDE_ITEM_TOOLTIP_ENTRY;
        int total = linesOff + 3 * McntDefs.STRIDE_ITEM_TOOLTIP_LINE;

        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntDefs.MCNT_FLAG_ITEM_TOOLTIPS);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        putDir(bb, McntDefs.TBL_EFFECT, 0, 0, McntDefs.STRIDE_EFFECT, mttpOff);

        // MTTP header: 2 entries, 3 lines.
        bb.putInt(mttpOff, McntDefs.MTTP_MAGIC);
        bb.putInt(mttpOff + 4, 2);
        bb.putInt(mttpOff + 8, McntDefs.STRIDE_ITEM_TOOLTIP_ENTRY);
        bb.putInt(mttpOff + 12, McntDefs.MTTP_VERSION);
        bb.putInt(mttpOff + 16, 3);
        bb.putInt(mttpOff + 20, McntDefs.STRIDE_ITEM_TOOLTIP_LINE);
        // Entry 0: item_idx=0, start=0, count=2.
        bb.putInt(entriesOff, 0);
        bb.putShort(entriesOff + 4, (short) 0);
        raw[entriesOff + 6] = 2;
        raw[entriesOff + 7] = 0;
        // Entry 1: item_idx=2, start=2, count=1.
        bb.putInt(entriesOff + 8, 2);
        bb.putShort(entriesOff + 12, (short) 2);
        raw[entriesOff + 14] = 1;
        raw[entriesOff + 15] = 0;
        // Lines 0..2.
        bb.putInt(linesOff, k0[0]);
        bb.putInt(linesOff + 4, k0[1]);
        bb.putInt(linesOff + 8, 0);
        raw[linesOff + 12] = 0;
        int l1 = linesOff + 16;
        bb.putInt(l1, k1[0]);
        bb.putInt(l1 + 4, k1[1]);
        bb.putInt(l1 + 8, 0x55FFFF);
        raw[l1 + 12] = (byte) (McntDefs.ITEM_TOOLTIP_FLAG_ITALIC | McntDefs.ITEM_TOOLTIP_FLAG_BOLD);
        int l2 = linesOff + 32;
        bb.putInt(l2, k2[0]);
        bb.putInt(l2 + 4, k2[1]);
        bb.putInt(l2 + 8, 0);
        raw[l2 + 12] = (byte) McntDefs.ITEM_TOOLTIP_FLAG_HAS_COLOR;

        Map<Integer, List<McntDefs.ItemTooltipLine>> parsed = McntDefs.parseItemTooltips(raw, 3, 20);
        check(parsed.size() == 2 && parsed.containsKey(20) && parsed.containsKey(22), "MTTP rebased keys");
        check(parsed.get(20).size() == 2, "MTTP item 20 has 2 lines");
        check("tooltip.wand.desc".equals(parsed.get(20).get(0).key()) && parsed.get(20).get(0).colorRgb() == 0, "MTTP line 0");
        check("tooltip.wand.shift".equals(parsed.get(20).get(1).key())
            && parsed.get(20).get(1).colorRgb() == 0x55FFFF
            && parsed.get(20).get(1).flags() == (McntDefs.ITEM_TOOLTIP_FLAG_ITALIC | McntDefs.ITEM_TOOLTIP_FLAG_BOLD),
            "MTTP line 1 styled");
        check("tooltip.chisel.caf\u00e9".equals(parsed.get(22).get(0).key())
            && parsed.get(22).get(0).flags() == McntDefs.ITEM_TOOLTIP_FLAG_HAS_COLOR, "MTTP line 2 UTF-8 + black");

        // Flag clear -> empty map (legacy .clot compatibility).
        byte[] noFlag = raw.clone();
        ByteBuffer.wrap(noFlag).order(ByteOrder.LITTLE_ENDIAN).putInt(8, 1);
        check(McntDefs.parseItemTooltips(noFlag, 3, 0).isEmpty(), "MTTP absent when flag clear");

        // Negative MTTP checks.
        checkThrows(() -> McntDefs.parseItemTooltips(raw, 0, 0), "MTTP entry_count > itemCount=0");
        checkThrows(() -> McntDefs.parseItemTooltips(raw, 3, -1), "MTTP negative baseDefIndex");
        checkThrows(() -> McntDefs.parseItemTooltips(raw, 3, Integer.MAX_VALUE), "MTTP defId overflow");
        byte[] badMagic = raw.clone();
        ByteBuffer.wrap(badMagic).order(ByteOrder.LITTLE_ENDIAN).putInt(mttpOff, 0x12345678);
        checkThrows(() -> McntDefs.parseItemTooltips(badMagic, 3, 0), "MTTP bad magic");
        byte[] badVer = raw.clone();
        ByteBuffer.wrap(badVer).order(ByteOrder.LITTLE_ENDIAN).putInt(mttpOff + 12, 2);
        checkThrows(() -> McntDefs.parseItemTooltips(badVer, 3, 0), "MTTP bad version");
        byte[] badUnsorted = raw.clone();
        ByteBuffer.wrap(badUnsorted).order(ByteOrder.LITTLE_ENDIAN).putInt(entriesOff + 8, 0);
        checkThrows(() -> McntDefs.parseItemTooltips(badUnsorted, 3, 0), "MTTP unsorted item_idx");
        byte[] badRsvd = raw.clone();
        badRsvd[entriesOff + 7] = 1;
        checkThrows(() -> McntDefs.parseItemTooltips(badRsvd, 3, 0), "MTTP entry reserved byte");
        byte[] badColor = raw.clone();
        ByteBuffer.wrap(badColor).order(ByteOrder.LITTLE_ENDIAN).putInt(linesOff + 8, 0xFF000000);
        checkThrows(() -> McntDefs.parseItemTooltips(badColor, 3, 0), "MTTP color > 24-bit");
        byte[] badFlags = raw.clone();
        badFlags[linesOff + 12] = 0x20;
        checkThrows(() -> McntDefs.parseItemTooltips(badFlags, 3, 0), "MTTP unknown flag");
        byte[] badPad = raw.clone();
        badPad[linesOff + 15] = 1;
        checkThrows(() -> McntDefs.parseItemTooltips(badPad, 3, 0), "MTTP line pad non-zero");
        byte[] badCtrl = raw.clone();
        ByteBuffer.wrap(badCtrl).order(ByteOrder.LITTLE_ENDIAN).putInt(linesOff, kCtrl[0]).putInt(linesOff + 4, kCtrl[1]);
        checkThrows(() -> McntDefs.parseItemTooltips(badCtrl, 3, 0), "MTTP control char in key");
        byte[] badUtf8 = raw.clone();
        badUtf8[poolOff + k0[0]] = (byte) 0xFF;
        checkThrows(() -> McntDefs.parseItemTooltips(badUtf8, 3, 0), "MTTP invalid UTF-8");
        byte[] badGap = raw.clone();
        badGap[entriesOff + 6] = 1;
        checkThrows(() -> McntDefs.parseItemTooltips(badGap, 3, 0), "MTTP non-contiguous CSR");

        // MHD1_OP_TOOLTIP_TARGET encode checks.
        byte[] tb = new byte[HudBridgeCodec.MHD1_TOOLTIP_TARGET_BYTES];
        check(HudBridgeCodec.encodeTooltipTarget(new byte[55], 0, 1L, 2L, 3L, 1, 0, 0, 0, -1, 0) == 0, "target short buf");
        check(HudBridgeCodec.encodeTooltipTarget(tb, 0, 0L, 2L, 3L, 1, 0, 0, 0, -1, 0) == 0, "target seq=0 rejected");
        check(HudBridgeCodec.encodeTooltipTarget(tb, 0, 1L, 2L, 3L, 1, 0, 0, 0, -2, 0) == 0, "target slot<-1 rejected");
        check(HudBridgeCodec.encodeTooltipTarget(tb, 0, 1L, 2L, 3L, 1, 0, 0, 0, 0, 0x40) == 0, "target bad flag rejected");
        int tw = HudBridgeCodec.encodeTooltipTarget(
            tb, 0, 9L, 0x1122L, 0x3344L, 4, 5, 100, 7, 3,
            HudBridgeCodec.TOOLTIP_CTX_SHIFT | HudBridgeCodec.TOOLTIP_CTX_ADVANCED);
        check(tw == 56 && Xxh64.le32(tb, 4) == HudBridgeCodec.MHD1_OP_TOOLTIP_TARGET && Xxh64.le64(tb, 8) == 9L,
            "target encoded");
        check(HudBridgeCodec.encodeTooltipTargetClear(tb, 0) == 56
            && Xxh64.le64(tb, 8) == 0L && Xxh64.le32(tb, 48) == -1, "target clear encoded");

        // MTL1 decode checks (valid + strict rejections).
        byte[] s0 = "Energy: 500 FE".getBytes(StandardCharsets.UTF_8);
        byte[] s1 = "tooltip.demo.key".getBytes(StandardCharsets.UTF_8);
        int mtlLen = HudBridgeCodec.MTL1_HEADER_BYTES + 3 * HudBridgeCodec.MTL1_LINE_HEADER_BYTES + s0.length + s1.length;
        byte[] mtl = new byte[mtlLen];
        ByteBuffer mb = ByteBuffer.wrap(mtl).order(ByteOrder.LITTLE_ENDIAN);
        mb.putInt(HudBridgeCodec.MTL1_MAGIC).putInt(3).putLong(42L);
        mb.putInt(0x55FF55).putInt(HudBridgeCodec.TOOLTIP_LINE_BOLD).putInt(s0.length).put(s0);
        mb.putInt(0).putInt(0).putInt(0); // blank spacer line
        mb.putInt(0).putInt(HudBridgeCodec.TOOLTIP_LINE_TRANSLATABLE).putInt(s1.length).put(s1);
        HudBridgeCodec.TooltipLinesPacket pkt = HudBridgeCodec.decodeTooltipLines(mtl, 0, mtlLen);
        check(pkt != null && pkt.targetSeq() == 42L && pkt.lines().size() == 3, "MTL1 decoded 3 lines");
        check("Energy: 500 FE".equals(pkt.lines().get(0).text()) && !pkt.lines().get(0).isTranslatable(), "MTL1 line 0");
        check("".equals(pkt.lines().get(1).text()), "MTL1 blank spacer");
        check("tooltip.demo.key".equals(pkt.lines().get(2).text()) && pkt.lines().get(2).isTranslatable(), "MTL1 line 2");

        check(HudBridgeCodec.decodeTooltipLines(mtl, 0, mtlLen - 1) == null, "MTL1 truncated rejected");
        byte[] trailing = java.util.Arrays.copyOf(mtl, mtlLen + 1);
        check(HudBridgeCodec.decodeTooltipLines(trailing, 0, trailing.length) == null, "MTL1 trailing byte rejected");
        byte[] emptyKey = mtl.clone();
        int spacerOff = HudBridgeCodec.MTL1_HEADER_BYTES + HudBridgeCodec.MTL1_LINE_HEADER_BYTES + s0.length;
        ByteBuffer.wrap(emptyKey).order(ByteOrder.LITTLE_ENDIAN).putInt(spacerOff + 4, HudBridgeCodec.TOOLTIP_LINE_TRANSLATABLE);
        check(HudBridgeCodec.decodeTooltipLines(emptyKey, 0, mtlLen) == null, "MTL1 empty translatable rejected");
        byte[] badMtlUtf8 = mtl.clone();
        badMtlUtf8[HudBridgeCodec.MTL1_HEADER_BYTES + HudBridgeCodec.MTL1_LINE_HEADER_BYTES] = (byte) 0x80;
        check(HudBridgeCodec.decodeTooltipLines(badMtlUtf8, 0, mtlLen) == null, "MTL1 bad UTF-8 rejected");
        byte[] badMtlCtrl = mtl.clone();
        badMtlCtrl[HudBridgeCodec.MTL1_HEADER_BYTES + HudBridgeCodec.MTL1_LINE_HEADER_BYTES] = 0x0A;
        check(HudBridgeCodec.decodeTooltipLines(badMtlCtrl, 0, mtlLen) == null, "MTL1 newline rejected");
        byte[] badMtlSeq = mtl.clone();
        ByteBuffer.wrap(badMtlSeq).order(ByteOrder.LITTLE_ENDIAN).putLong(8, 0L);
        check(HudBridgeCodec.decodeTooltipLines(badMtlSeq, 0, mtlLen) == null, "MTL1 seq=0 rejected");
    }

    private static byte[] buildMblxMcnt(int version, int stride, String descKey, int descOffOverride, boolean includeSecond) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] sBlk0 = addStr(pool, "enderio:clear_glass_a");
        int[] sBlk1 = addStr(pool, "enderio:wild_crop");
        int[] sTag = addStr(pool, "minecraft:dirt");
        int[] sDesc = (descKey != null && !descKey.isEmpty()) ? addStr(pool, descKey) : new int[] { 0, 0 };
        byte[] poolBytes = pool.toByteArray();

        int blkCount = includeSecond ? 2 : 1;
        int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolOff = align8(blkOff + blkCount * McntDefs.STRIDE_BLOCK);
        int mblxOff = align8(poolOff + poolBytes.length);
        int recStride = version == McntDefs.MBLX_VERSION_V2 ? McntDefs.STRIDE_BLOCK_EXTRAS_V2 : McntDefs.STRIDE_BLOCK_EXTRAS;
        int total = mblxOff + McntDefs.MBLX_HEADER_BYTES + blkCount * recStride;

        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntDefs.MCNT_FLAG_BLOCK_EXTRAS);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);

        putDir(bb, McntDefs.TBL_BLOCK, blkOff, blkCount, McntDefs.STRIDE_BLOCK, 0);
        bb.putInt(McntDefs.MCNT_MBLX_DIR_EXT_OFF, mblxOff);

        bb.putLong(blkOff, Xxh64.hash("enderio:clear_glass_a"));
        bb.putInt(blkOff + 8, sBlk0[0]);
        bb.putInt(blkOff + 12, sBlk0[1]);
        bb.putFloat(blkOff + 16, 1.5f);
        bb.putFloat(blkOff + 20, 6.0f);
        if (includeSecond) {
            int b1 = blkOff + McntDefs.STRIDE_BLOCK;
            bb.putLong(b1, Xxh64.hash("enderio:wild_crop"));
            bb.putInt(b1 + 8, sBlk1[0]);
            bb.putInt(b1 + 12, sBlk1[1]);
        }

        bb.putInt(mblxOff, McntDefs.MBLX_MAGIC);
        bb.putInt(mblxOff + 4, blkCount);
        bb.putInt(mblxOff + 8, stride);
        bb.putInt(mblxOff + 12, version);

        int r0 = mblxOff + McntDefs.MBLX_HEADER_BYTES;
        bb.putInt(r0, 0);
        bb.putInt(r0 + 4, version == McntDefs.MBLX_VERSION ? McntDefs.MBLX_RANDOM_TICKS : 0);
        bb.putFloat(r0 + 16, 1.0f);
        if (version == McntDefs.MBLX_VERSION_V2) {
            bb.putInt(r0 + 48, descOffOverride >= 0 ? descOffOverride : sDesc[0]);
            bb.putInt(r0 + 52, sDesc[1]);
        }
        if (includeSecond) {
            int r1 = r0 + recStride;
            bb.putInt(r1, 1);
            bb.putInt(r1 + 4, McntDefs.MBLX_RANDOM_TICKS);
            raw[r1 + 10] = (byte) McntDefs.SUPPORT_TAG_BELOW;
            bb.putFloat(r1 + 16, 1.0f);
            bb.putInt(r1 + 40, sTag[0]);
            bb.putInt(r1 + 44, sTag[1]);
        }
        return raw;
    }

    private static void testMblxV1AndV2DescKey() {
        // 12-arg constructor preserves backwards compatibility with empty descKey.
        McntDefs.BlockExtras compat = new McntDefs.BlockExtras(0, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "");
        check(compat.isNone() && compat.descKey().isEmpty(), "BlockExtras 12-arg compat equals NONE");

        // Legacy MBLX v1 (stride 48) decodes cleanly with empty descKey.
        byte[] v1 = buildMblxMcnt(McntDefs.MBLX_VERSION, McntDefs.STRIDE_BLOCK_EXTRAS, "", -1, true);
        McntDefs.BlockDef[] d1 = McntDefs.decodeBlocksFromMcnt(v1, 0);
        check(d1.length == 2, "MBLX v1 block count");
        check(d1[0].extras().hasFlag(McntDefs.MBLX_RANDOM_TICKS) && d1[0].extras().descKey().isEmpty(),
            "MBLX v1 block 0 empty descKey");
        check("minecraft:dirt".equals(d1[1].extras().supportTag()) && d1[1].extras().descKey().isEmpty(),
            "MBLX v1 block 1 supportTag + empty descKey");

        // MBLX v2 (stride 56) decodes descKey-only and empty-descKey records.
        byte[] v2 = buildMblxMcnt(McntDefs.MBLX_VERSION_V2, McntDefs.STRIDE_BLOCK_EXTRAS_V2,
            "block.enderio.clear_glass", -1, true);
        McntDefs.BlockDef[] d2 = McntDefs.decodeBlocksFromMcnt(v2, 0);
        check(d2.length == 2, "MBLX v2 block count");
        check(!d2[0].extras().isNone() && "block.enderio.clear_glass".equals(d2[0].extras().descKey()),
            "MBLX v2 block 0 descKey");
        check("minecraft:dirt".equals(d2[1].extras().supportTag()) && d2[1].extras().descKey().isEmpty(),
            "MBLX v2 block 1 empty descKey");

        // Exact 256-byte UTF-8 descKey accepted; 257-byte rejected.
        String maxKey = "k".repeat(256);
        byte[] v2Max = buildMblxMcnt(McntDefs.MBLX_VERSION_V2, McntDefs.STRIDE_BLOCK_EXTRAS_V2, maxKey, -1, false);
        check(maxKey.equals(McntDefs.decodeBlocksFromMcnt(v2Max, 0)[0].extras().descKey()), "MBLX v2 256-byte descKey");
        byte[] v2Over = buildMblxMcnt(McntDefs.MBLX_VERSION_V2, McntDefs.STRIDE_BLOCK_EXTRAS_V2, "k".repeat(257), -1, false);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(v2Over, 0), "MBLX v2 >256-byte descKey rejected");

        // Header version/stride mismatches and truncated v2.
        byte[] badVer = buildMblxMcnt(3, McntDefs.STRIDE_BLOCK_EXTRAS, "", -1, false);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badVer, 0), "MBLX version 3 rejected");
        byte[] badS1 = buildMblxMcnt(McntDefs.MBLX_VERSION, McntDefs.STRIDE_BLOCK_EXTRAS_V2, "", -1, false);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badS1, 0), "MBLX v1 with stride 56 rejected");
        byte[] badS2 = buildMblxMcnt(McntDefs.MBLX_VERSION_V2, McntDefs.STRIDE_BLOCK_EXTRAS, "block.a.b", -1, false);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badS2, 0), "MBLX v2 with stride 48 rejected");
        byte[] trunc = java.util.Arrays.copyOf(v2, v2.length - 4);
        ByteBuffer.wrap(trunc).order(ByteOrder.LITTLE_ENDIAN).putLong(16, trunc.length);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(trunc, 0), "MBLX v2 truncated rejected");

        // Non-zero offset for empty descKey, OOB span, invalid UTF-8, control char, and DEL.
        byte[] badNz = buildMblxMcnt(McntDefs.MBLX_VERSION_V2, McntDefs.STRIDE_BLOCK_EXTRAS_V2, "", 4, false);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badNz, 0), "MBLX v2 non-zero offset for empty descKey");
        byte[] badOob = buildMblxMcnt(McntDefs.MBLX_VERSION_V2, McntDefs.STRIDE_BLOCK_EXTRAS_V2, "block.a.b", 9999, false);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badOob, 0), "MBLX v2 OOB descKey");
        byte[] badCtrl = buildMblxMcnt(McntDefs.MBLX_VERSION_V2, McntDefs.STRIDE_BLOCK_EXTRAS_V2, "block.a\nb", -1, false);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badCtrl, 0), "MBLX v2 control char descKey");
        byte[] badDel = buildMblxMcnt(McntDefs.MBLX_VERSION_V2, McntDefs.STRIDE_BLOCK_EXTRAS_V2, "block.a\u007fb", -1, false);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badDel, 0), "MBLX v2 DEL descKey");
        byte[] badUtf8 = v2.clone();
        int mblxOff = Xxh64.le32(badUtf8, McntDefs.MCNT_MBLX_DIR_EXT_OFF);
        int poolOff = Xxh64.le32(badUtf8, 24);
        int descOff = Xxh64.le32(badUtf8, mblxOff + McntDefs.MBLX_HEADER_BYTES + 48);
        badUtf8[poolOff + descOff] = (byte) 0xFF;
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badUtf8, 0), "MBLX v2 invalid UTF-8 descKey");
    }

    private static void testMblxFlagsHi() {
        check(McntDefs.MBLX_FLAGS_MASK == 0xFFFF_FFFF, "MBLX_FLAGS_MASK all 32 low bits");
        check(McntDefs.MBLX_HI_BLOCKS_LIGHT == (1 << 3), "MBLX_HI_BLOCKS_LIGHT == 1<<3");
        check(McntDefs.MBLX_HI_HAS_LIGHT_DAMPENING == (1 << 4), "MBLX_HI_HAS_LIGHT_DAMPENING == 1<<4");
        check(McntDefs.MBLX_HI_LIGHT_DAMPENING_SHIFT == 5, "MBLX_HI_LIGHT_DAMPENING_SHIFT == 5");
        check(McntDefs.MBLX_HI_LIGHT_DAMPENING_MASK == (0xF << 5), "MBLX_HI_LIGHT_DAMPENING_MASK == 0xF<<5");
        check(McntDefs.MBLX_LIGHT_DAMPENING_MAX == 15, "MBLX_LIGHT_DAMPENING_MAX == 15");
        check(McntDefs.MBLX_HI_HAS_INSTRUMENT == (1 << 9), "MBLX_HI_HAS_INSTRUMENT == 1<<9");
        check(McntDefs.MBLX_HI_INSTRUMENT_SHIFT == 10, "MBLX_HI_INSTRUMENT_SHIFT == 10");
        check(McntDefs.MBLX_HI_INSTRUMENT_MASK == (0x1F << 10), "MBLX_HI_INSTRUMENT_MASK == 0x1F<<10");
        check(McntDefs.NOTE_INSTRUMENT_MAX == 26, "NOTE_INSTRUMENT_MAX == 26");
        check(McntDefs.MBLX_HI_PATH_DOOR_SHIFT == 15, "MBLX_HI_PATH_DOOR_SHIFT == 15");
        check(McntDefs.MBLX_HI_PATH_DOOR_MASK == (0x3 << 15), "MBLX_HI_PATH_DOOR_MASK == 0x3<<15");
        check(McntDefs.PATH_DOOR_NONE == 0 && McntDefs.PATH_DOOR_WOOD == 1 && McntDefs.PATH_DOOR_IRON == 2 && McntDefs.PATH_DOOR_MAX == 2, "PATH_DOOR constants");
        check(McntDefs.MBLX_FLAGS_HI_MASK == 0x1FFFF, "MBLX_FLAGS_HI_MASK matches assigned high bits");

        // 12-arg and 13-arg constructors default flagsHi to 0; 14-arg sets flagsHi directly.
        McntDefs.BlockExtras c12 = new McntDefs.BlockExtras(0, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "");
        McntDefs.BlockExtras c13 = new McntDefs.BlockExtras(0, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "");
        McntDefs.BlockExtras c14Zero = new McntDefs.BlockExtras(0, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "", 0);
        McntDefs.BlockExtras c14Hi = new McntDefs.BlockExtras(0, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "", 1 << 31);
        check(c12.isNone() && c12.flagsHi() == 0 && !c12.hasFlagHi(1), "BlockExtras 12-arg flagsHi == 0");
        check(c13.isNone() && c13.flagsHi() == 0 && !c13.hasFlagHi(1), "BlockExtras 13-arg flagsHi == 0");
        check(c14Zero.isNone() && c14Zero.flagsHi() == 0, "BlockExtras 14-arg zero equals NONE");
        check(!c14Hi.isNone() && c14Hi.flagsHi() == (1 << 31)
            && c14Hi.hasFlagHi(1 << 31) && !c14Hi.hasFlagHi(1) && !c14Hi.hasFlag(1 << 31),
            "BlockExtras 14-arg flagsHi isolated from flags and breaks isNone");

        // v1 (48 B) and v2 (56 B) layout parity around offset +28 (bounceOther @ +24, flagsHi @ +28, cloneItemHash @ +32).
        byte[] v1 = buildMblxMcnt(McntDefs.MBLX_VERSION, McntDefs.STRIDE_BLOCK_EXTRAS, "", -1, true);
        int v1R0 = Xxh64.le32(v1, McntDefs.MCNT_MBLX_DIR_EXT_OFF) + McntDefs.MBLX_HEADER_BYTES;
        int v1R1 = v1R0 + McntDefs.STRIDE_BLOCK_EXTRAS;
        ByteBuffer bb1 = ByteBuffer.wrap(v1).order(ByteOrder.LITTLE_ENDIAN);
        bb1.putInt(v1R0 + 4, McntDefs.MBLX_FLAGS_MASK);
        bb1.putFloat(v1R0 + 24, 0.75f);
        bb1.putInt(v1R0 + 28, 0);
        bb1.putLong(v1R0 + 32, 0x0102_0304_0506_0708L);
        McntDefs.BlockDef[] d1 = McntDefs.decodeBlocksFromMcnt(v1, 0);
        check(d1[0].extras().flags() == McntDefs.MBLX_FLAGS_MASK
            && d1[0].extras().flagsHi() == 0
            && d1[0].extras().bounceOther() == 0.75f
            && d1[0].extras().cloneItemHash() == 0x0102_0304_0506_0708L,
            "MBLX v1 offset +28 layout and flagsHi == 0");
        check(d1[1].extras().flagsHi() == 0, "MBLX v1 second record flagsHi == 0");

        byte[] v2 = buildMblxMcnt(McntDefs.MBLX_VERSION_V2, McntDefs.STRIDE_BLOCK_EXTRAS_V2,
            "block.enderio.clear_glass", -1, true);
        int v2R0 = Xxh64.le32(v2, McntDefs.MCNT_MBLX_DIR_EXT_OFF) + McntDefs.MBLX_HEADER_BYTES;
        int v2R1 = v2R0 + McntDefs.STRIDE_BLOCK_EXTRAS_V2;
        ByteBuffer bb2 = ByteBuffer.wrap(v2).order(ByteOrder.LITTLE_ENDIAN);
        bb2.putInt(v2R0 + 4, McntDefs.MBLX_DYNAMIC_SHAPE);
        bb2.putFloat(v2R0 + 24, 0.5f);
        bb2.putInt(v2R0 + 28, 0);
        bb2.putLong(v2R0 + 32, 0x1122_3344_5566_7788L);
        McntDefs.BlockDef[] d2 = McntDefs.decodeBlocksFromMcnt(v2, 0);
        check(d2[0].extras().flags() == McntDefs.MBLX_DYNAMIC_SHAPE
            && d2[0].extras().flagsHi() == 0
            && d2[0].extras().bounceOther() == 0.5f
            && d2[0].extras().cloneItemHash() == 0x1122_3344_5566_7788L
            && "block.enderio.clear_glass".equals(d2[0].extras().descKey()),
            "MBLX v2 offset +28 layout and flagsHi == 0");
        check(d2[1].extras().flagsHi() == 0, "MBLX v2 second record flagsHi == 0");

        // Every unassigned bit in flags_hi at offset +28 fails closed in both v1 and v2.
        int unassigned = ~McntDefs.MBLX_FLAGS_HI_MASK;
        for (int b = 0; b < 32; b++) {
            int bit = 1 << b;
            if ((bit & unassigned) == 0) continue;
            byte[] badV1 = v1.clone();
            ByteBuffer.wrap(badV1).order(ByteOrder.LITTLE_ENDIAN).putInt(v1R0 + 28, bit);
            checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badV1, 0), "MBLX v1 unassigned flags_hi bit " + b);

            byte[] badV2 = v2.clone();
            ByteBuffer.wrap(badV2).order(ByteOrder.LITTLE_ENDIAN).putInt(v2R0 + 28, bit);
            checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badV2, 0), "MBLX v2 unassigned flags_hi bit " + b);
        }
        if (unassigned != 0) {
            byte[] badV1R1 = v1.clone();
            ByteBuffer.wrap(badV1R1).order(ByteOrder.LITTLE_ENDIAN).putInt(v1R1 + 28, unassigned);
            checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badV1R1, 0), "MBLX v1 rec 1 all unassigned flags_hi");

            byte[] badV2R1 = v2.clone();
            ByteBuffer.wrap(badV2R1).order(ByteOrder.LITTLE_ENDIAN).putInt(v2R1 + 28, unassigned);
            checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badV2R1, 0), "MBLX v2 rec 1 all unassigned flags_hi");
        }

        // MBLX_HI_BLOCKS_LIGHT and explicit 0..15 light_dampening decode cleanly in v1 and v2.
        check(!c12.blocksLight() && !c12.hasLightDampening() && c12.lightDampening() == -1,
            "BlockExtras default has no light override");
        byte[] blkV1 = v1.clone();
        ByteBuffer.wrap(blkV1).order(ByteOrder.LITTLE_ENDIAN).putInt(v1R0 + 28, McntDefs.MBLX_HI_BLOCKS_LIGHT);
        McntDefs.BlockExtras db1 = McntDefs.decodeBlocksFromMcnt(blkV1, 0)[0].extras();
        check(db1.blocksLight() && !db1.hasLightDampening() && db1.lightDampening() == -1,
            "MBLX v1 decodes MBLX_HI_BLOCKS_LIGHT");
        for (int lvl = 0; lvl <= McntDefs.MBLX_LIGHT_DAMPENING_MAX; lvl++) {
            int packed = McntDefs.MBLX_HI_HAS_LIGHT_DAMPENING | (lvl << McntDefs.MBLX_HI_LIGHT_DAMPENING_SHIFT);
            check(McntDefs.isValidMblxFlagsHi(packed), "isValidMblxFlagsHi accepts level " + lvl);
            byte[] okV1 = v1.clone();
            ByteBuffer.wrap(okV1).order(ByteOrder.LITTLE_ENDIAN).putInt(v1R0 + 28, packed);
            McntDefs.BlockExtras ex1 = McntDefs.decodeBlocksFromMcnt(okV1, 0)[0].extras();
            check(!ex1.blocksLight() && ex1.hasLightDampening() && ex1.lightDampening() == lvl,
                "MBLX v1 light_dampening " + lvl);

            byte[] okV2 = v2.clone();
            ByteBuffer.wrap(okV2).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(v2R0 + 28, McntDefs.MBLX_HI_BLOCKS_LIGHT | packed);
            McntDefs.BlockExtras ex2 = McntDefs.decodeBlocksFromMcnt(okV2, 0)[0].extras();
            check(ex2.blocksLight() && ex2.hasLightDampening() && ex2.lightDampening() == lvl,
                "MBLX v2 MBLX_HI_BLOCKS_LIGHT + light_dampening " + lvl);
        }
        // Stray dampening bits without MBLX_HI_HAS_LIGHT_DAMPENING fail closed in both v1 and v2.
        for (int lvl = 1; lvl <= McntDefs.MBLX_LIGHT_DAMPENING_MAX; lvl++) {
            int stray = lvl << McntDefs.MBLX_HI_LIGHT_DAMPENING_SHIFT;
            check(!McntDefs.isValidMblxFlagsHi(stray), "isValidMblxFlagsHi rejects stray level " + lvl);
            byte[] badV1 = v1.clone();
            ByteBuffer.wrap(badV1).order(ByteOrder.LITTLE_ENDIAN).putInt(v1R0 + 28, stray);
            checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badV1, 0), "MBLX v1 stray light_dampening " + lvl);

            byte[] badV2 = v2.clone();
            ByteBuffer.wrap(badV2).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(v2R0 + 28, McntDefs.MBLX_HI_BLOCKS_LIGHT | stray);
            checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badV2, 0), "MBLX v2 stray light_dampening " + lvl);
        }

        // Explicit 0..26 note block instrument decodes cleanly in v1 and v2; stray and 27..31 fail closed.
        check(!c12.hasInstrument() && c12.instrument() == -1, "BlockExtras default has no instrument override");
        for (int id = 0; id <= McntDefs.NOTE_INSTRUMENT_MAX; id++) {
            int packed = McntDefs.MBLX_HI_HAS_INSTRUMENT | (id << McntDefs.MBLX_HI_INSTRUMENT_SHIFT);
            check(McntDefs.isValidMblxFlagsHi(packed), "isValidMblxFlagsHi accepts instrument " + id);
            byte[] okV1 = v1.clone();
            ByteBuffer.wrap(okV1).order(ByteOrder.LITTLE_ENDIAN).putInt(v1R0 + 28, packed);
            McntDefs.BlockExtras ex1 = McntDefs.decodeBlocksFromMcnt(okV1, 0)[0].extras();
            check(ex1.hasInstrument() && ex1.instrument() == id && !ex1.hasLightDampening(),
                "MBLX v1 instrument " + id);

            int both = packed | McntDefs.MBLX_HI_HAS_LIGHT_DAMPENING | (3 << McntDefs.MBLX_HI_LIGHT_DAMPENING_SHIFT);
            byte[] okV2 = v2.clone();
            ByteBuffer.wrap(okV2).order(ByteOrder.LITTLE_ENDIAN).putInt(v2R0 + 28, both);
            McntDefs.BlockExtras ex2 = McntDefs.decodeBlocksFromMcnt(okV2, 0)[0].extras();
            check(ex2.hasInstrument() && ex2.instrument() == id && ex2.lightDampening() == 3,
                "MBLX v2 instrument + light_dampening " + id);
        }
        for (int id = 1; id <= 31; id++) {
            int stray = id << McntDefs.MBLX_HI_INSTRUMENT_SHIFT;
            check(!McntDefs.isValidMblxFlagsHi(stray), "isValidMblxFlagsHi rejects stray instrument " + id);
            byte[] badV1 = v1.clone();
            ByteBuffer.wrap(badV1).order(ByteOrder.LITTLE_ENDIAN).putInt(v1R0 + 28, stray);
            checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badV1, 0), "MBLX v1 stray instrument " + id);
            if (id > McntDefs.NOTE_INSTRUMENT_MAX) {
                int oor = McntDefs.MBLX_HI_HAS_INSTRUMENT | stray;
                check(!McntDefs.isValidMblxFlagsHi(oor), "isValidMblxFlagsHi rejects out-of-range instrument " + id);
                byte[] badV2 = v2.clone();
                ByteBuffer.wrap(badV2).order(ByteOrder.LITTLE_ENDIAN).putInt(v2R0 + 28, oor);
                checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badV2, 0), "MBLX v2 out-of-range instrument " + id);
                McntDefs.BlockExtras rawOor = new McntDefs.BlockExtras(0, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "", oor);
                check(rawOor.hasInstrument() && rawOor.instrument() == -1, "BlockExtras.instrument() clamps invalid " + id + " to -1");
            }
        }
        // #1587: path_door 0..=2 accepted, reserved 3 rejected in v1 and v2.
        for (int pd = 0; pd <= 2; pd++) {
            int packed = pd << McntDefs.MBLX_HI_PATH_DOOR_SHIFT;
            check(McntDefs.isValidMblxFlagsHi(packed), "isValidMblxFlagsHi accepts path_door " + pd);
            McntDefs.BlockExtras exPd = new McntDefs.BlockExtras(0, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "", packed);
            check(exPd.pathDoor() == pd, "BlockExtras.pathDoor() == " + pd);
        }
        int badPd = 3 << McntDefs.MBLX_HI_PATH_DOOR_SHIFT;
        check(!McntDefs.isValidMblxFlagsHi(badPd), "isValidMblxFlagsHi rejects path_door 3");
        byte[] badPdV1 = v1.clone();
        ByteBuffer.wrap(badPdV1).order(ByteOrder.LITTLE_ENDIAN).putInt(v1R0 + 28, badPd);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badPdV1, 0), "MBLX v1 rejects path_door 3");
        byte[] badPdV2 = v2.clone();
        ByteBuffer.wrap(badPdV2).order(ByteOrder.LITTLE_ENDIAN).putInt(v2R0 + 28, badPd);
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(badPdV2, 0), "MBLX v2 rejects path_door 3");
    }

    private static byte[] buildMvprMcnt(
        int dirVer, int hdrVer, int hdrStride, int recStride,
        String gift0, int gift0OffOverride, int gift0LenOverride,
        boolean includeSecond, boolean swapOrder
    ) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] sId0 = addStr(pool, "modern_industrialization:industrialist");
        int[] sPoi0 = addStr(pool, "modern_industrialization:forge_hammer");
        int[] sSnd0 = addStr(pool, "minecraft:entity.villager.work_toolsmith");
        int[] sKey0 = addStr(pool, "entity.minecraft.villager.industrialist");
        int[] sTrd0 = addStr(pool, "1=modern_industrialization:industrialist/level_1");
        int[] sGift0 = (gift0 != null && !gift0.isEmpty()) ? addStr(pool, gift0) : new int[] { 0, 0 };
        int[] sId1 = addStr(pool, "aa:engineer");
        int[] sPoi1 = addStr(pool, "aa:engineer");
        byte[] poolBytes = pool.toByteArray();

        int cnt = includeSecond ? 2 : 1;
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mvprOff = align8(poolOff + poolBytes.length);
        int mvprLen = 16 + cnt * recStride;
        int mextOff = align8(mvprOff + mvprLen);
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;

        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);

        bb.putInt(mvprOff, McntExtDir.MVPR_MAGIC);
        bb.putInt(mvprOff + 4, cnt);
        bb.putInt(mvprOff + 8, hdrStride);
        bb.putInt(mvprOff + 12, hdrVer);

        long h0 = Xxh64.hash("modern_industrialization:industrialist");
        long h1 = Xxh64.hash("aa:engineer");
        boolean firstIs0 = !includeSecond || (Long.compareUnsigned(h0, h1) < 0) ^ swapOrder;
        int r0 = mvprOff + 16 + (firstIs0 ? 0 : recStride);
        bb.putLong(r0, h0);
        bb.putInt(r0 + 8, sId0[0]);
        bb.putInt(r0 + 12, sId0[1]);
        bb.putInt(r0 + 16, sPoi0[0]);
        bb.putInt(r0 + 20, sPoi0[1]);
        bb.putInt(r0 + 24, sSnd0[0]);
        bb.putInt(r0 + 28, sSnd0[1]);
        bb.putInt(r0 + 32, sKey0[0]);
        bb.putInt(r0 + 36, sKey0[1]);
        bb.putInt(r0 + 40, sTrd0[0]);
        bb.putInt(r0 + 44, sTrd0[1]);
        if (recStride >= McntExtDir.STRIDE_VILLAGER_PROF_V2) {
            bb.putInt(r0 + 48, gift0OffOverride >= 0 ? gift0OffOverride : sGift0[0]);
            bb.putInt(r0 + 52, gift0LenOverride != Integer.MIN_VALUE ? gift0LenOverride : sGift0[1]);
        }
        if (includeSecond) {
            int r1 = mvprOff + 16 + (firstIs0 ? recStride : 0);
            bb.putLong(r1, h1);
            bb.putInt(r1 + 8, sId1[0]);
            bb.putInt(r1 + 12, sId1[1]);
            bb.putInt(r1 + 16, sPoi1[0]);
            bb.putInt(r1 + 20, sPoi1[1]);
        }

        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 8, 0);
        bb.putInt(mextOff + 12, 0);
        bb.putInt(mextOff + 16, McntExtDir.MVPR_MAGIC);
        bb.putInt(mextOff + 20, mvprOff);
        bb.putInt(mextOff + 24, mvprLen);
        bb.putShort(mextOff + 28, (short) dirVer);
        bb.putShort(mextOff + 30, (short) 0);
        return raw;
    }

    private static void testMvprV1AndV2HeroGift() {
        String gift = "modern_industrialization:gameplay/hero_of_the_village/industrialist_gift";
        McntExtDir.VillagerProfDef legacy = new McntExtDir.VillagerProfDef(1L, "a:b", "a:p", "", "", "");
        check(legacy.heroGiftLootTable().isEmpty(), "VillagerProfDef 6-arg ctor defaults empty gift");
        McntExtDir.VillagerProfDef nullGift = new McntExtDir.VillagerProfDef(1L, "a:b", "a:p", "", "", "", null);
        check(nullGift.heroGiftLootTable().isEmpty(), "VillagerProfDef null gift normalizes to empty");

        // MVPR v1 (48 B) decodes with empty heroGiftLootTable.
        byte[] v1 = buildMvprMcnt(1, 1, 48, 48, "", -1, Integer.MIN_VALUE, false, false);
        McntExtDir.Parsed p1 = McntExtDir.parse(v1);
        check(p1.villagerProfs().length == 1
            && "modern_industrialization:industrialist".equals(p1.villagerProfs()[0].id())
            && "modern_industrialization:forge_hammer".equals(p1.villagerProfs()[0].poiId())
            && p1.villagerProfs()[0].heroGiftLootTable().isEmpty(),
            "MVPR v1 decodes with empty heroGiftLootTable");

        // MVPR v2 (56 B) decodes both populated and empty gift spans.
        byte[] v2 = buildMvprMcnt(2, 2, 56, 56, gift, -1, Integer.MIN_VALUE, true, false);
        McntExtDir.Parsed p2 = McntExtDir.parse(v2);
        check(p2.villagerProfs().length == 2, "MVPR v2 count == 2");
        boolean foundInd = false;
        boolean foundEng = false;
        for (McntExtDir.VillagerProfDef d : p2.villagerProfs()) {
            if ("modern_industrialization:industrialist".equals(d.id())) {
                check(gift.equals(d.heroGiftLootTable()), "MVPR v2 industrialist gift");
                foundInd = true;
            } else if ("aa:engineer".equals(d.id())) {
                check(d.heroGiftLootTable().isEmpty(), "MVPR v2 engineer empty gift");
                foundEng = true;
            }
        }
        check(foundInd && foundEng, "MVPR v2 both professions decoded");

        // Malformed versions, strides, lengths, ordering, and spans fail closed.
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(0, 0, 48, 48, "", -1, Integer.MIN_VALUE, false, false)), "MVPR ver 0");
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(3, 3, 56, 56, gift, -1, Integer.MIN_VALUE, false, false)), "MVPR ver 3");
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(2, 1, 56, 56, gift, -1, Integer.MIN_VALUE, false, false)), "MVPR dir 2 hdr 1");
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(1, 2, 48, 48, "", -1, Integer.MIN_VALUE, false, false)), "MVPR dir 1 hdr 2");
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(1, 1, 56, 56, "", -1, Integer.MIN_VALUE, false, false)), "MVPR v1 stride 56");
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(2, 2, 48, 48, "", -1, Integer.MIN_VALUE, false, false)), "MVPR v2 stride 48");
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(2, 2, 56, 48, "", -1, Integer.MIN_VALUE, false, false)), "MVPR v2 truncated len");
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(2, 2, 56, 56, "", 4, 0, false, false)), "MVPR v2 non-zero off for empty gift");
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(2, 2, 56, 56, gift, -1, -1, false, false)), "MVPR v2 negative gift len");
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(2, 2, 56, 56, gift, 99999, Integer.MIN_VALUE, false, false)), "MVPR v2 OOB gift off");
        checkThrows(() -> McntExtDir.parse(buildMvprMcnt(2, 2, 56, 56, gift, -1, Integer.MIN_VALUE, true, true)), "MVPR v2 unsorted id_hash");

        byte[] badUtf8 = buildMvprMcnt(2, 2, 56, 56, "mi:gift", -1, Integer.MIN_VALUE, false, false);
        int mextOff = Xxh64.le32(badUtf8, McntExtDir.MCNT_MEXT_DIR_EXT_OFF);
        int mvprOff = Xxh64.le32(badUtf8, mextOff + 20);
        int gOff = Xxh64.le32(badUtf8, mvprOff + 16 + 48);
        badUtf8[ItemDef88.MCNT_HEADER_AND_DIR_BYTES + gOff + 3] = (byte) 0xFF;
        checkThrows(() -> McntExtDir.parse(badUtf8), "MVPR v2 invalid UTF-8 gift");

        for (String bad : new String[] { "no_colon", ":path", "ns:", "ns:a:b", "NS:gift", "ns:Gift", "ns:bad space", "ns:bad\ngift" }) {
            byte[] raw = buildMvprMcnt(2, 2, 56, 56, bad, -1, Integer.MIN_VALUE, false, false);
            checkThrows(() -> McntExtDir.parse(raw), "MVPR v2 invalid Identifier: " + bad);
        }
    }

    private static byte[] buildMbapMcnt(
        int dirVer, int hdrVer, int hdrStride, int recStride,
        String key0, int key0OffOverride, int key0LenOverride,
        boolean includeSecond, boolean swapOrder
    ) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] sKey0 = (key0 != null && !key0.isEmpty()) ? addStr(pool, key0) : new int[] { 0, 0 };
        byte[] poolBytes = pool.toByteArray();

        int cnt = includeSecond ? 2 : 1;
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mbapOff = align8(poolOff + poolBytes.length);
        int mbapLen = 16 + cnt * recStride;
        int mextOff = align8(mbapOff + mbapLen);
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;

        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);

        bb.putInt(mbapOff, McntExtDir.MBAP_MAGIC);
        bb.putInt(mbapOff + 4, cnt);
        bb.putInt(mbapOff + 8, hdrStride);
        bb.putInt(mbapOff + 12, hdrVer);

        long h0 = Xxh64.hash("quartzelv:elevator");
        long h1 = Xxh64.hash("quartzelv:always_on");
        boolean firstIs0 = !includeSecond || ((Long.compareUnsigned(h0, h1) < 0) ^ swapOrder);
        int r0 = mbapOff + 16 + (firstIs0 ? 0 : recStride);
        bb.putLong(r0, h0);
        bb.putLong(r0 + 8, Xxh64.hash("minecraft:reverse_portal"));
        bb.putFloat(r0 + 16, 1.0f);
        bb.putInt(r0 + 20, 0);
        if (recStride >= McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V2) {
            bb.putInt(r0 + 24, key0OffOverride >= 0 ? key0OffOverride : sKey0[0]);
            bb.putInt(r0 + 28, key0LenOverride != Integer.MIN_VALUE ? key0LenOverride : sKey0[1]);
        }
        if (includeSecond) {
            int r1 = mbapOff + 16 + (firstIs0 ? recStride : 0);
            bb.putLong(r1, h1);
            bb.putLong(r1 + 8, Xxh64.hash("minecraft:smoke"));
            bb.putFloat(r1 + 16, 0.25f);
            bb.putInt(r1 + 20, McntExtDir.BLOCK_ANIM_PARTICLE_BELOW);
            if (recStride >= McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V2) {
                bb.putInt(r1 + 24, 0);
                bb.putInt(r1 + 28, 0);
            }
        }

        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 8, 0);
        bb.putInt(mextOff + 12, 0);
        bb.putInt(mextOff + 16, McntExtDir.MBAP_MAGIC);
        bb.putInt(mextOff + 20, mbapOff);
        bb.putInt(mextOff + 24, mbapLen);
        bb.putShort(mextOff + 28, (short) dirVer);
        bb.putShort(mextOff + 30, (short) 0);
        return raw;
    }

    private static void testMbapV1AndV2CfgKey() {
        String key = "quartzelv.displayParticles";
        // MBAP v1 (24 B) decodes with empty cfgKey.
        McntExtDir.Parsed p1 = McntExtDir.parse(buildMbapMcnt(1, 1, 24, 24, "", -1, Integer.MIN_VALUE, false, false));
        check(p1.blockAnimParticles().length == 1, "MBAP v1 count == 1");
        check(p1.blockAnimParticles()[0].cfgKey().isEmpty(), "MBAP v1 empty cfgKey");
        check(p1.blockAnimParticles()[0].isFullBox(), "MBAP v1 default full box");
        check(new McntExtDir.BlockAnimParticleDef(1L, 2L, 0.5f, 0).cfgKey().isEmpty(), "MBAP 4-arg ctor empty cfgKey");
        check(new McntExtDir.BlockAnimParticleDef(1L, 2L, 0.5f, 0).isFullBox(), "MBAP 4-arg ctor full box");
        check(new McntExtDir.BlockAnimParticleDef(1L, 2L, 0.5f, 0, null).cfgKey().isEmpty(), "MBAP null cfgKey -> empty");
        check(new McntExtDir.BlockAnimParticleDef(1L, 2L, 0.5f, 0, null).isFullBox(), "MBAP 5-arg ctor full box");

        // MBAP v2 (32 B) decodes both gated and ungated records.
        McntExtDir.Parsed p2 = McntExtDir.parse(buildMbapMcnt(2, 2, 32, 32, key, -1, Integer.MIN_VALUE, true, false));
        check(p2.blockAnimParticles().length == 2, "MBAP v2 count == 2");
        boolean foundElv = false;
        boolean foundOn = false;
        for (McntExtDir.BlockAnimParticleDef d : p2.blockAnimParticles()) {
            if (d.blockHash() == Xxh64.hash("quartzelv:elevator")) {
                check(key.equals(d.cfgKey()), "MBAP v2 elevator cfgKey");
                foundElv = true;
            } else if (d.blockHash() == Xxh64.hash("quartzelv:always_on")) {
                check(d.cfgKey().isEmpty(), "MBAP v2 always_on empty cfgKey");
                foundOn = true;
            }
        }
        check(foundElv && foundOn, "MBAP v2 both records decoded");

        // Exact 256-byte UTF-8 boundary (ASCII and multibyte) and depth 64 boundary.
        String ok256 = "q." + "a".repeat(254);
        String bad257 = "q." + "a".repeat(255);
        check(McntExtDir.parse(buildMbapMcnt(2, 2, 32, 32, ok256, -1, Integer.MIN_VALUE, false, false))
            .blockAnimParticles()[0].cfgKey().equals(ok256), "MBAP v2 256 B ASCII ok");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(2, 2, 32, 32, bad257, -1, Integer.MIN_VALUE, false, false)),
            "MBAP v2 257 B ASCII rejected");
        String okUtf8 = "q." + "\u00E9".repeat(127); // 2 + 254 = 256 UTF-8 bytes
        String badUtf8Len = "q." + "\u00E9".repeat(127) + "a"; // 257 UTF-8 bytes, 130 chars
        check(McntExtDir.isValidBlockAnimParticleCfgKey(okUtf8), "MBAP v2 256 B UTF-8 ok");
        check(!McntExtDir.isValidBlockAnimParticleCfgKey(badUtf8Len), "MBAP v2 257 B UTF-8 rejected");
        check(!McntExtDir.isValidBlockAnimParticleCfgKey("q.\uD800"), "MBAP v2 lone surrogate rejected");
        String d64 = "q." + "k.".repeat(63) + "k";
        String d65 = d64 + ".k";
        check(McntExtDir.isValidBlockAnimParticleCfgKey(d64), "MBAP v2 depth 64 ok");
        check(!McntExtDir.isValidBlockAnimParticleCfgKey(d65), "MBAP v2 depth 65 rejected");
        check(McntExtDir.isValidBlockAnimParticleCfgKey("a".repeat(64) + ".k"), "MBAP v2 64 B mod_id ok");
        check(!McntExtDir.isValidBlockAnimParticleCfgKey("a".repeat(65) + ".k"), "MBAP v2 65 B mod_id rejected");

        // Header/version/stride/span rejections.
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(0, 0, 24, 24, "", -1, Integer.MIN_VALUE, false, false)), "MBAP ver 0");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(3, 3, 32, 32, key, -1, Integer.MIN_VALUE, false, false)), "MBAP v3 stride 32");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(4, 4, 56, 56, key, -1, Integer.MIN_VALUE, false, false)), "MBAP v4 stride 56");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(5, 5, 64, 64, key, -1, Integer.MIN_VALUE, false, false)), "MBAP v5 stride 64");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(6, 6, 72, 72, key, -1, Integer.MIN_VALUE, false, false)), "MBAP ver 6");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(3, 3, 64, 64, key, -1, Integer.MIN_VALUE, false, false)), "MBAP v3 stride 64");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(4, 3, 64, 64, key, -1, Integer.MIN_VALUE, false, false)), "MBAP dir 4 hdr 3");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(3, 4, 56, 56, key, -1, Integer.MIN_VALUE, false, false)), "MBAP dir 3 hdr 4");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(4, 4, 64, 56, key, -1, Integer.MIN_VALUE, false, false)), "MBAP v4 truncated len");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(2, 2, 56, 56, key, -1, Integer.MIN_VALUE, false, false)), "MBAP v2 stride 56");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(3, 2, 56, 56, key, -1, Integer.MIN_VALUE, false, false)), "MBAP dir 3 hdr 2");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(2, 3, 32, 32, key, -1, Integer.MIN_VALUE, false, false)), "MBAP dir 2 hdr 3");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(3, 3, 56, 32, key, -1, Integer.MIN_VALUE, false, false)), "MBAP v3 truncated len");

        // MBAP v1 and v2 still reject duplicate block_hash.
        byte[] dupV1 = buildMbapMcnt(1, 1, 24, 24, "", -1, Integer.MIN_VALUE, true, false);
        int dupV1Off = Xxh64.le32(dupV1, Xxh64.le32(dupV1, McntExtDir.MCNT_MEXT_DIR_EXT_OFF) + 20);
        System.arraycopy(dupV1, dupV1Off + 16, dupV1, dupV1Off + 16 + 24, 8);
        checkThrows(() -> McntExtDir.parse(dupV1), "MBAP v1 duplicate block_hash");
        byte[] dupV2 = buildMbapMcnt(2, 2, 32, 32, key, -1, Integer.MIN_VALUE, true, false);
        int dupV2Off = Xxh64.le32(dupV2, Xxh64.le32(dupV2, McntExtDir.MCNT_MEXT_DIR_EXT_OFF) + 20);
        System.arraycopy(dupV2, dupV2Off + 16, dupV2, dupV2Off + 16 + 32, 8);
        checkThrows(() -> McntExtDir.parse(dupV2), "MBAP v2 duplicate block_hash");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(2, 1, 32, 32, key, -1, Integer.MIN_VALUE, false, false)), "MBAP dir 2 hdr 1");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(1, 2, 24, 24, "", -1, Integer.MIN_VALUE, false, false)), "MBAP dir 1 hdr 2");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(1, 1, 32, 32, "", -1, Integer.MIN_VALUE, false, false)), "MBAP v1 stride 32");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(2, 2, 24, 24, "", -1, Integer.MIN_VALUE, false, false)), "MBAP v2 stride 24");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(2, 2, 32, 24, "", -1, Integer.MIN_VALUE, false, false)), "MBAP v2 truncated len");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(2, 2, 32, 32, "", 4, 0, false, false)), "MBAP v2 non-zero off for empty key");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(2, 2, 32, 32, key, -1, -1, false, false)), "MBAP v2 negative key len");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(2, 2, 32, 32, key, 99999, Integer.MIN_VALUE, false, false)), "MBAP v2 OOB key off");
        checkThrows(() -> McntExtDir.parse(buildMbapMcnt(2, 2, 32, 32, key, -1, Integer.MIN_VALUE, true, true)), "MBAP v2 unsorted block_hash");

        byte[] badUtf8 = buildMbapMcnt(2, 2, 32, 32, "q.flag", -1, Integer.MIN_VALUE, false, false);
        int mextOff = Xxh64.le32(badUtf8, McntExtDir.MCNT_MEXT_DIR_EXT_OFF);
        int mbapOff = Xxh64.le32(badUtf8, mextOff + 20);
        int kOff = Xxh64.le32(badUtf8, mbapOff + 16 + 24);
        badUtf8[ItemDef88.MCNT_HEADER_AND_DIR_BYTES + kOff + 2] = (byte) 0xFF;
        checkThrows(() -> McntExtDir.parse(badUtf8), "MBAP v2 invalid UTF-8 key");

        for (String bad : new String[] {
            "nodot", ".k", "q.", "q..k", "q.k.", "q.__secret", "marrow.dev", "Q.flag",
            "marrow-server-sync.flag", "game_dir.flag", "world_dir.flag", "clot_path.0", "clot_path0.flag",
            "ui.vanilla_recipes_mrc2_hex", "ui.vanilla_tags_mtag_hex",
            "jei.open_category", "jei.show_recipes", "jei.show_uses", "jei.search",
            "con.flag", "prn.flag", "aux.flag", "nul.flag", "com9.flag", "lpt1.flag",
            "q.has space", "q.has\n", "q.has\t", "q.has\u0000", "q.has\u007F", "q.has\u0085",
            "q.\uFEFFk", "q.a=b", "q.a:b", "q.a\"b", "q.a[b]", "q.a\\b", "q.a#b", "q.a;b", "q.a//b"
        }) {
            byte[] raw = buildMbapMcnt(2, 2, 32, 32, bad, -1, Integer.MIN_VALUE, false, false);
            checkThrows(() -> McntExtDir.parse(raw), "MBAP v2 invalid cfg_key: " + bad);
        }
    }

    private static byte[] buildMbapV3Mcnt(
        long[] blockHashes, long[] particleHashes, String[] cfgKeys, float[][] boxes
    ) {
        int cnt = blockHashes.length;
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] offs = new int[cnt];
        int[] lens = new int[cnt];
        for (int i = 0; i < cnt; i++) {
            String k = cfgKeys[i];
            if (k != null && !k.isEmpty()) {
                int[] sp = addStr(pool, k);
                offs[i] = sp[0];
                lens[i] = sp[1];
            }
        }
        byte[] poolBytes = pool.toByteArray();
        int stride = McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V3;
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mbapOff = align8(poolOff + poolBytes.length);
        int mbapLen = 16 + cnt * stride;
        int mextOff = align8(mbapOff + mbapLen);
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);

        bb.putInt(mbapOff, McntExtDir.MBAP_MAGIC);
        bb.putInt(mbapOff + 4, cnt);
        bb.putInt(mbapOff + 8, stride);
        bb.putInt(mbapOff + 12, McntExtDir.MBAP_VERSION_V3);
        for (int i = 0; i < cnt; i++) {
            int at = mbapOff + 16 + i * stride;
            bb.putLong(at, blockHashes[i]);
            bb.putLong(at + 8, particleHashes[i]);
            bb.putFloat(at + 16, 1.0f);
            bb.putInt(at + 20, 0);
            bb.putInt(at + 24, offs[i]);
            bb.putInt(at + 28, lens[i]);
            float[] bx = boxes[i];
            for (int c = 0; c < 6; c++) {
                bb.putFloat(at + 32 + c * 4, bx[c]);
            }
        }
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MBAP_MAGIC);
        bb.putInt(mextOff + 20, mbapOff);
        bb.putInt(mextOff + 24, mbapLen);
        bb.putShort(mextOff + 28, (short) McntExtDir.MBAP_VERSION_V3);
        return raw;
    }

    private static void testMbapV3BoxAndMultiBinding() {
        check(McntExtDir.MBAP_VERSION_V3 == 3, "MBAP_VERSION_V3 == 3");
        check(McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V3 == 56, "STRIDE_BLOCK_ANIM_PARTICLE_V3 == 56");
        check(McntExtDir.BLOCK_ANIM_PARTICLE_MAX_PER_BLOCK == 16, "BLOCK_ANIM_PARTICLE_MAX_PER_BLOCK == 16");

        long hLow = 0x200L;
        long hHigh = 0x8000_0000_0000_0005L;
        long pSmoke = Xxh64.hash("minecraft:smoke");
        long pFlame = Xxh64.hash("minecraft:flame");

        // Two bindings on hLow (fixed point + -0.0 normalization) and extended [-16, 32] box on hHigh.
        McntExtDir.Parsed p3 = McntExtDir.parse(buildMbapV3Mcnt(
            new long[] { hLow, hLow, hHigh },
            new long[] { pSmoke, pFlame, pSmoke },
            new String[] { "at.smoke", "", "" },
            new float[][] {
                { 8.0f, 11.2f, 8.0f, 8.0f, 11.2f, 8.0f },
                { -0.0f, 0.0f, 0.0f, 16.0f, 16.0f, 16.0f },
                { -16.0f, -16.0f, -16.0f, 32.0f, 32.0f, 32.0f }
            }
        ));
        check(p3.blockAnimParticles().length == 3, "MBAP v3 count == 3");
        McntExtDir.BlockAnimParticleDef d0 = p3.blockAnimParticles()[0];
        McntExtDir.BlockAnimParticleDef d1 = p3.blockAnimParticles()[1];
        McntExtDir.BlockAnimParticleDef d2 = p3.blockAnimParticles()[2];
        check(d0.blockHash() == hLow && d0.particleHash() == pSmoke && "at.smoke".equals(d0.cfgKey()), "MBAP v3[0] meta");
        check(!d0.isFullBox() && d0.minX() == 8.0f && d0.minY() == 11.2f && d0.maxY() == 11.2f, "MBAP v3[0] fixed point");
        check(d1.blockHash() == hLow && d1.particleHash() == pFlame && d1.isFullBox(), "MBAP v3[1] full box");
        check(Float.floatToRawIntBits(d1.minX()) == 0, "MBAP v3 -0.0f normalized to +0.0f");
        check(d2.blockHash() == hHigh && d2.minX() == -16.0f && d2.maxZ() == 32.0f, "MBAP v3[2] extended bounds");

        // Unsorted unsigned block_hash rejected.
        checkThrows(() -> McntExtDir.parse(buildMbapV3Mcnt(
            new long[] { hHigh, hLow },
            new long[] { pSmoke, pFlame },
            new String[] { "", "" },
            new float[][] { { 0, 0, 0, 16, 16, 16 }, { 0, 0, 0, 16, 16, 16 } }
        )), "MBAP v3 unsorted unsigned block_hash");

        // Invalid cfg_key rejected in v3.
        checkThrows(() -> McntExtDir.parse(buildMbapV3Mcnt(
            new long[] { hLow }, new long[] { pSmoke }, new String[] { "marrow.bad" },
            new float[][] { { 8, 8, 8, 8, 8, 8 } }
        )), "MBAP v3 invalid cfg_key");

        // Exact per-block cap: 16 + 16 across two blocks accepted; 17 on one block rejected.
        int cap = McntExtDir.BLOCK_ANIM_PARTICLE_MAX_PER_BLOCK;
        long[] bh32 = new long[cap * 2];
        long[] ph32 = new long[cap * 2];
        String[] ck32 = new String[cap * 2];
        float[][] bx32 = new float[cap * 2][];
        for (int i = 0; i < cap * 2; i++) {
            bh32[i] = i < cap ? hLow : hHigh;
            ph32[i] = (i & 1) == 0 ? pSmoke : pFlame;
            ck32[i] = "";
            bx32[i] = new float[] { 8, 11.2f, 8, 8, 11.2f, 8 };
        }
        check(McntExtDir.parse(buildMbapV3Mcnt(bh32, ph32, ck32, bx32)).blockAnimParticles().length == cap * 2,
            "MBAP v3 16+16 bindings accepted");
        bh32[cap] = hLow;
        checkThrows(() -> McntExtDir.parse(buildMbapV3Mcnt(bh32, ph32, ck32, bx32)),
            "MBAP v3 17 bindings on one block rejected");

        // Invalid boxes: inverted, out of [-16, 32], NaN, +Inf, -Inf on every axis.
        float belowMin = Math.nextDown(-16.0f);
        float aboveMax = Math.nextUp(32.0f);
        float[][] badBoxes = {
            { 9, 0, 0, 8, 16, 16 },
            { 0, 9, 0, 16, 8, 16 },
            { 0, 0, 9, 16, 16, 8 },
            { belowMin, 0, 0, 16, 16, 16 },
            { 0, belowMin, 0, 16, 16, 16 },
            { 0, 0, belowMin, 16, 16, 16 },
            { 0, 0, 0, aboveMax, 16, 16 },
            { 0, 0, 0, 16, aboveMax, 16 },
            { 0, 0, 0, 16, 16, aboveMax }
        };
        for (int i = 0; i < badBoxes.length; i++) {
            float[] bad = badBoxes[i];
            check(!McntExtDir.isValidBlockAnimParticleBox(bad[0], bad[1], bad[2], bad[3], bad[4], bad[5]),
                "MBAP v3 isValid false #" + i);
            checkThrows(() -> McntExtDir.parse(buildMbapV3Mcnt(
                new long[] { hLow }, new long[] { pFlame }, new String[] { "" }, new float[][] { bad }
            )), "MBAP v3 bad box #" + i);
        }
        for (int c = 0; c < 6; c++) {
            for (float nf : new float[] { Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY }) {
                float[] bad = { 0, 0, 0, 16, 16, 16 };
                bad[c] = nf;
                checkThrows(() -> McntExtDir.parse(buildMbapV3Mcnt(
                    new long[] { hLow }, new long[] { pFlame }, new String[] { "" }, new float[][] { bad }
                )), "MBAP v3 non-finite coord " + c + "=" + nf);
            }
        }
        testMbapV4StateFilter();
        testMbapV5TintAndScale();
    }

    private static byte[] buildMbapV4Mcnt(
        long[] blockHashes, long[] particleHashes, String[] cfgKeys, String[] filters,
        int overrideFilterOff, int overrideFilterLen
    ) {
        int cnt = blockHashes.length;
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] kOffs = new int[cnt];
        int[] kLens = new int[cnt];
        int[] fOffs = new int[cnt];
        int[] fLens = new int[cnt];
        for (int i = 0; i < cnt; i++) {
            if (cfgKeys[i] != null && !cfgKeys[i].isEmpty()) {
                int[] sp = addStr(pool, cfgKeys[i]);
                kOffs[i] = sp[0]; kLens[i] = sp[1];
            }
            if (filters[i] != null && !filters[i].isEmpty()) {
                int[] sp = addStr(pool, filters[i]);
                fOffs[i] = sp[0]; fLens[i] = sp[1];
            }
        }
        byte[] poolBytes = pool.toByteArray();
        int stride = McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V4;
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mbapOff = align8(poolOff + poolBytes.length);
        int mbapLen = 16 + cnt * stride;
        int mextOff = align8(mbapOff + mbapLen);
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);

        bb.putInt(mbapOff, McntExtDir.MBAP_MAGIC);
        bb.putInt(mbapOff + 4, cnt);
        bb.putInt(mbapOff + 8, stride);
        bb.putInt(mbapOff + 12, McntExtDir.MBAP_VERSION_V4);
        for (int i = 0; i < cnt; i++) {
            int at = mbapOff + 16 + i * stride;
            bb.putLong(at, blockHashes[i]);
            bb.putLong(at + 8, particleHashes[i]);
            bb.putFloat(at + 16, 0.75f);
            bb.putInt(at + 20, 0);
            bb.putInt(at + 24, kOffs[i]);
            bb.putInt(at + 28, kLens[i]);
            bb.putFloat(at + 32, 4.0f);
            bb.putFloat(at + 36, 3.0f);
            bb.putFloat(at + 40, -0.5f);
            bb.putFloat(at + 44, 12.0f);
            bb.putFloat(at + 48, 6.0f);
            bb.putFloat(at + 52, -0.5f);
            bb.putInt(at + 56, (i == 0 && overrideFilterOff >= 0) ? overrideFilterOff : fOffs[i]);
            bb.putInt(at + 60, (i == 0 && overrideFilterLen != Integer.MIN_VALUE) ? overrideFilterLen : fLens[i]);
        }
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MBAP_MAGIC);
        bb.putInt(mextOff + 20, mbapOff);
        bb.putInt(mextOff + 24, mbapLen);
        bb.putShort(mextOff + 28, (short) McntExtDir.MBAP_VERSION_V4);
        return raw;
    }

    private static void testMbapV4StateFilter() {
        check(McntExtDir.MBAP_VERSION_V4 == 4, "MBAP_VERSION_V4 == 4");
        check(McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V4 == 64, "STRIDE_BLOCK_ANIM_PARTICLE_V4 == 64");
        check(McntExtDir.BLOCK_ANIM_PARTICLE_MAX_FILTER_BYTES == 256, "BLOCK_ANIM_PARTICLE_MAX_FILTER_BYTES == 256");
        check(new McntExtDir.BlockAnimParticleDef(1L, 2L, 1f, 0).stateFilter().isEmpty(), "MBAP 4-arg empty filter");
        check(new McntExtDir.BlockAnimParticleDef(1L, 2L, 1f, 0, "", 0, 0, 0, 16, 16, 16).stateFilter().isEmpty(), "MBAP 11-arg empty filter");
        check(new McntExtDir.BlockAnimParticleDef(1L, 2L, 1f, 0, "", 0, 0, 0, 16, 16, 16, null).stateFilter().isEmpty(), "MBAP null filter -> empty");

        long hStove = Xxh64.hash("ends_delight:end_stove");
        long pFlame = Xxh64.hash("minecraft:flame");
        long pSmoke = Xxh64.hash("minecraft:smoke");
        McntExtDir.Parsed p4 = McntExtDir.parse(buildMbapV4Mcnt(
            new long[] { hStove, hStove },
            new long[] { pFlame, pSmoke },
            new String[] { "ends_delight.fx", "" },
            new String[] { "lit=true,facing=north", "" },
            -1, Integer.MIN_VALUE));
        check(p4.blockAnimParticles().length == 2, "MBAP v4 count == 2");
        check("lit=true,facing=north".equals(p4.blockAnimParticles()[0].stateFilter()), "MBAP v4[0] filter");
        check("ends_delight.fx".equals(p4.blockAnimParticles()[0].cfgKey()), "MBAP v4[0] cfgKey");
        check(p4.blockAnimParticles()[1].stateFilter().isEmpty(), "MBAP v4[1] empty filter");

        checkThrows(() -> McntExtDir.parse(buildMbapV4Mcnt(
            new long[] { hStove }, new long[] { pFlame }, new String[] { "" }, new String[] { "" }, 4, 0)),
            "MBAP v4 non-zero filter_off for empty filter");
        checkThrows(() -> McntExtDir.parse(buildMbapV4Mcnt(
            new long[] { hStove }, new long[] { pFlame }, new String[] { "" }, new String[] { "lit=true" }, -1, -1)),
            "MBAP v4 negative filter_len");
        checkThrows(() -> McntExtDir.parse(buildMbapV4Mcnt(
            new long[] { hStove }, new long[] { pFlame }, new String[] { "" }, new String[] { "lit=true" }, 99999, Integer.MIN_VALUE)),
            "MBAP v4 OOB filter_off");
        String tooLong = "a=" + "b".repeat(255);
        for (String bad : new String[] { "[lit=true]", "lit = true", "lit=true,lit=false", "LIT=true", "lit=true,", "lit", tooLong }) {
            checkThrows(() -> McntExtDir.parse(buildMbapV4Mcnt(
                new long[] { hStove }, new long[] { pFlame }, new String[] { "" }, new String[] { bad }, -1, Integer.MIN_VALUE)),
                "MBAP v4 bad filter: " + bad);
        }
    }

    private static byte[] buildMbapV5Mcnt(long bh, long ph, int flags, int colorRgba, float scale) {
        int stride = McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V5;
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mbapOff = align8(poolOff);
        int mbapLen = 16 + stride;
        int mextOff = align8(mbapOff + mbapLen);
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, 0);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        bb.putInt(mbapOff, McntExtDir.MBAP_MAGIC);
        bb.putInt(mbapOff + 4, 1);
        bb.putInt(mbapOff + 8, stride);
        bb.putInt(mbapOff + 12, McntExtDir.MBAP_VERSION_V5);
        int at = mbapOff + 16;
        bb.putLong(at, bh);
        bb.putLong(at + 8, ph);
        bb.putFloat(at + 16, 1.0f);
        bb.putInt(at + 20, flags);
        bb.putFloat(at + 44, 16.0f);
        bb.putFloat(at + 48, 16.0f);
        bb.putFloat(at + 52, 16.0f);
        bb.putInt(at + 64, colorRgba);
        bb.putFloat(at + 68, scale);
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MBAP_MAGIC);
        bb.putInt(mextOff + 20, mbapOff);
        bb.putInt(mextOff + 24, mbapLen);
        bb.putShort(mextOff + 28, (short) McntExtDir.MBAP_VERSION_V5);
        return raw;
    }

    private static void testMbapV5TintAndScale() {
        check(McntExtDir.MBAP_VERSION_V5 == 5, "MBAP_VERSION_V5 == 5");
        check(McntExtDir.STRIDE_BLOCK_ANIM_PARTICLE_V5 == 72, "STRIDE_BLOCK_ANIM_PARTICLE_V5 == 72");
        check(McntExtDir.BLOCK_ANIM_PARTICLE_HAS_TINT == 8, "HAS_TINT == 8");
        McntExtDir.BlockAnimParticleDef d12 = new McntExtDir.BlockAnimParticleDef(1L, 2L, 1f, 0, "", 0, 0, 0, 16, 16, 16, "");
        check(d12.colorRgba() == 0xFFFF_FFFF && d12.scale() == 1.0f, "MBAP 12-arg defaults");

        long bh = Xxh64.hash("ct:redstone_torch");
        long ph = Xxh64.hash("minecraft:dust");
        McntExtDir.Parsed ok = McntExtDir.parse(buildMbapV5Mcnt(bh, ph, McntExtDir.BLOCK_ANIM_PARTICLE_HAS_TINT, 0xFF00_00FF, 0.75f));
        check(ok.blockAnimParticles().length == 1, "MBAP v5 count == 1");
        check(ok.blockAnimParticles()[0].colorRgba() == 0xFF00_00FF, "MBAP v5 colorRgba");
        check(ok.blockAnimParticles()[0].scale() == 0.75f, "MBAP v5 scale");
        check(McntExtDir.parse(buildMbapV5Mcnt(bh, ph, 0, 0x00FF_00FF, 0.01f)).blockAnimParticles()[0].scale() == 0.01f, "MBAP v5 min scale");
        check(McntExtDir.parse(buildMbapV5Mcnt(bh, ph, 0, 0x00FF_00FF, 4.0f)).blockAnimParticles()[0].scale() == 4.0f, "MBAP v5 max scale");
        for (float bad : new float[] { 0.0f, 0.009f, -1.0f, 4.01f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY }) {
            checkThrows(() -> McntExtDir.parse(buildMbapV5Mcnt(bh, ph, 0, 0xFF00_00FF, bad)), "MBAP v5 bad scale " + bad);
        }
        checkThrows(() -> McntExtDir.parse(buildMbapV5Mcnt(bh, ph, 16, 0xFF00_00FF, 1.0f)), "MBAP v5 bad flag 16");
        // HAS_TINT rejected on v4.
        byte[] v4 = buildMbapV4Mcnt(new long[] { bh }, new long[] { ph }, new String[] { "" }, new String[] { "" }, -1, Integer.MIN_VALUE);
        int v4MbapOff = align8(ItemDef88.MCNT_HEADER_AND_DIR_BYTES);
        ByteBuffer.wrap(v4).order(ByteOrder.LITTLE_ENDIAN).putInt(v4MbapOff + 16 + 20, McntExtDir.BLOCK_ANIM_PARTICLE_HAS_TINT);
        checkThrows(() -> McntExtDir.parse(v4), "MBAP v4 rejects HAS_TINT");
    }
    private static byte[] buildSingleItemMitxMcnt(String itemId, int mitxFlags, String craftRemainder) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] sId = addStr(pool, itemId);
        int[] sRem = craftRemainder.isEmpty() ? new int[] { 0, 0 } : addStr(pool, craftRemainder);
        byte[] poolBytes = pool.toByteArray();

        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int itemOff = align8(poolOff + poolBytes.length);
        int mitxOff = align8(itemOff + ItemDef88.STRIDE);
        int total = mitxOff + ItemExtras.HEADER_BYTES + ItemExtras.ENTRY_STRIDE;

        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, ItemExtras.CONTENT_FLAG_ITEM_EXTRAS);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        putDir(bb, ItemDef88.TBL_ITEM, itemOff, 1, ItemDef88.STRIDE, 0);
        putDir(bb, ItemExtras.TBL_ENCHANTMENT, 0, 0, 0, mitxOff);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);

        bb.putLong(itemOff + ItemDef88.OFF_ID_HASH, Xxh64.hash(itemId));
        bb.putInt(itemOff + ItemDef88.OFF_NAME_OFF, sId[0]);
        bb.putInt(itemOff + ItemDef88.OFF_NAME_LEN, sId[1]);
        bb.putShort(itemOff + ItemDef88.OFF_MAX_STACK, (short) 1);
        bb.putInt(itemOff + ItemDef88.OFF_DURABILITY, 64);
        raw[itemOff + ItemDef88.OFF_CATEGORY] = (byte) ItemDef88.ITEM_TOOL;

        bb.putInt(mitxOff, ItemExtras.MAGIC);
        bb.putShort(mitxOff + 4, (short) ItemExtras.VERSION);
        bb.putShort(mitxOff + 6, (short) ItemExtras.ENTRY_STRIDE);
        bb.putInt(mitxOff + 8, 1);
        bb.putInt(mitxOff + 12, 0);

        int rec = mitxOff + ItemExtras.HEADER_BYTES;
        bb.putInt(rec, 0);
        bb.putInt(rec + 4, mitxFlags);
        // String slot 1 is craft_remainder (offset 32 + 1 * 8 = 40).
        bb.putInt(rec + 40, sRem[0]);
        bb.putInt(rec + 44, sRem[1]);
        return raw;
    }

    private static void testMit2CraftDamage() {
        for (int version : new int[] { McntExtDir.MIT2_VERSION, McntExtDir.MIT2_VERSION_V2 }) {
            int stride = version == 1 ? McntExtDir.STRIDE_ITEM_EXT2 : McntExtDir.STRIDE_ITEM_EXT2_V2;
            int table = align8(ItemDef88.MCNT_HEADER_AND_DIR_BYTES);
            int record = table + 16;
            int dir = record + stride;
            int total = dir + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;
            ByteBuffer bb = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
            bb.putInt(ItemDef88.MCNT_MAGIC).putInt(ItemDef88.MCNT_VERSION)
                .putInt(McntExtDir.MCNT_FLAG_EXT_DIR).putInt(ItemDef88.MCNT_TABLE_COUNT).putLong(total);
            bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, dir);
            bb.position(table).putInt(McntExtDir.MIT2_MAGIC).putInt(1).putInt(stride).putInt(version);
            bb.putLong(Xxh64.hash("hc:hammer"));
            bb.put(record + 14, (byte) 150).putFloat(record + 16, 2.5f);
            bb.position(dir).putInt(McntExtDir.MEXT_MAGIC).putShort((short) McntExtDir.MEXT_VERSION).putShort((short) 1);
            bb.position(dir + 16).putInt(McntExtDir.MIT2_MAGIC).putInt(table).putInt(16 + stride).putShort((short) version);
            for (int cost : new int[] { 0, 1, 128, 255 }) {
                bb.put(record + 15, (byte) cost);
                var def = McntExtDir.parse(bb.array()).itemExt2()[0];
                check(def.craftDamage() == cost && def.maxAnvilNameLen() == 150 && def.disableBlockingSecs() == 2.5f,
                    "MIT2 v" + version + " unsigned craft damage " + cost + " preserves adjacent fields");
            }
            bb.put(record + 14, (byte) 201);
            checkThrows(() -> McntExtDir.parse(bb.array()), "MIT2 still checks anvil bounds");
        }
    }

    private static void testMitxKeepCraftRemainderComponentsFlag() {
        check(ItemExtras.FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS == (1 << 21),
            "FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS is bit 21");
        check(ItemExtras.FLAGS_MASK == ((1 << 24) - 1), "ItemExtras.FLAGS_MASK covers 24 bits");
        check(ItemExtras.FLAG_DYNAMIC_CRAFT_REMAINDER == (1 << 23), "i4088: FLAG_DYNAMIC_CRAFT_REMAINDER is bit 23");
        check((ItemExtras.FLAG_DYNAMIC_CRAFT_REMAINDER & ((1 << 23) - 1)) == 0, "i4088: FLAG_DYNAMIC_CRAFT_REMAINDER disjoint from bits 0..22");
        ItemDef88[] dynRem = ItemDef88.decodeTableFromMcnt(
            buildSingleItemMitxMcnt("gt:lv_wrench", ItemExtras.FLAG_DYNAMIC_CRAFT_REMAINDER, ""));
        check(dynRem.length == 1 && dynRem[0].extras.hasFlag(ItemExtras.FLAG_DYNAMIC_CRAFT_REMAINDER),
            "i4088: MITX decodes FLAG_DYNAMIC_CRAFT_REMAINDER");
        check((ItemExtras.FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS & ((1 << 21) - 1)) == 0,
            "FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS disjoint from bits 0..20");

        ItemDef88[] withSelf = ItemDef88.decodeTableFromMcnt(
            buildSingleItemMitxMcnt("hc:mortar", ItemExtras.FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS, "hc:mortar"));
        check(withSelf.length == 1
            && withSelf[0].extras.hasFlag(ItemExtras.FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS)
            && "hc:mortar".equals(withSelf[0].extras.craftRemainder),
            "MITX decodes FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS with self craft_remainder");

        ItemDef88[] withEmpty = ItemDef88.decodeTableFromMcnt(
            buildSingleItemMitxMcnt("hc:pestle", ItemExtras.FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS, ""));
        check(withEmpty.length == 1
            && withEmpty[0].extras.hasFlag(ItemExtras.FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS)
            && withEmpty[0].extras.craftRemainder.isEmpty(),
            "MITX decodes FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS with empty craft_remainder");

        checkThrows(
            () -> ItemDef88.decodeTableFromMcnt(buildSingleItemMitxMcnt("hc:bad", 1 << 24, "hc:bad")),
            "MITX rejects reserved bit 24");
        checkThrows(
            () -> ItemDef88.decodeTableFromMcnt(buildSingleItemMitxMcnt(
                "hc:bad2", ItemExtras.FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS | (1 << 24), "")),
            "MITX rejects reserved bit 24 combined with bit 21");

        // #2012: MITX_FLAG_NO_BLOCK (bit 22) decodes and rejects conflicting block_id / ITEM_BLOCK_ITEM.
        check(ItemExtras.FLAG_NO_BLOCK == (1 << 22), "i2012: FLAG_NO_BLOCK is bit 22");
        check((ItemExtras.FLAG_NO_BLOCK & ((1 << 22) - 1)) == 0, "i2012: FLAG_NO_BLOCK disjoint from bits 0..21");
        ItemDef88[] noBlk = ItemDef88.decodeTableFromMcnt(
            buildSingleItemMitxMcnt("farm:rye", ItemExtras.FLAG_NO_BLOCK, ""));
        check(noBlk.length == 1 && noBlk[0].extras.hasFlag(ItemExtras.FLAG_NO_BLOCK) && noBlk[0].extras.blockId.isEmpty(),
            "i2012: MITX decodes FLAG_NO_BLOCK");
        // Non-empty MITX.block_id (string slot 4, offset 32 + 4 * 8 = 64) fails closed.
        byte[] withMitxBlk = buildSingleItemMitxMcnt("farm:rye", ItemExtras.FLAG_NO_BLOCK, "farm:rye");
        int mitxOff = Xxh64.le32(withMitxBlk, ItemExtras.MCNT_MITX_DIR_EXT_OFF);
        int rec = mitxOff + ItemExtras.HEADER_BYTES;
        Xxh64.putLe32(withMitxBlk, rec + 64, Xxh64.le32(withMitxBlk, rec + 40));
        Xxh64.putLe32(withMitxBlk, rec + 68, Xxh64.le32(withMitxBlk, rec + 44));
        checkThrows(() -> ItemDef88.decodeTableFromMcnt(withMitxBlk), "i2012: FLAG_NO_BLOCK + MITX.block_id rejected");
        // Non-zero ItemDef.block_id fails closed.
        byte[] withDefBlk = buildSingleItemMitxMcnt("farm:rye", ItemExtras.FLAG_NO_BLOCK, "");
        int itmOff = Xxh64.le32(withDefBlk, ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * ItemDef88.MCNT_DIR_ENTRY_BYTES);
        Xxh64.putLe32(withDefBlk, itmOff + ItemDef88.OFF_BLOCK_ID, 1);
        checkThrows(() -> ItemDef88.decodeTableFromMcnt(withDefBlk), "i2012: FLAG_NO_BLOCK + ItemDef.block_id rejected");
        // ITEM_BLOCK_ITEM (even with block_id == 0) fails closed.
        byte[] withCatBlk = buildSingleItemMitxMcnt("farm:rye", ItemExtras.FLAG_NO_BLOCK, "");
        withCatBlk[itmOff + ItemDef88.OFF_CATEGORY] = (byte) ItemDef88.ITEM_BLOCK_ITEM;
        checkThrows(() -> ItemDef88.decodeTableFromMcnt(withCatBlk), "i2012: FLAG_NO_BLOCK + ITEM_BLOCK_ITEM rejected");
    }

    private static byte[] buildSingleMblbMcnt(
        String id, int stateBits, int kind, int flags, int param, int rsvHi, int ofOff, int ofLen
    ) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] ns = addStr(pool, id);
        byte[] poolBytes = pool.toByteArray();
        int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolOff = blkOff + McntDefs.STRIDE_BLOCK;
        int mblbOff = align8(poolOff + poolBytes.length);
        int total = mblbOff + McntDefs.MBLB_HEADER_BYTES + McntDefs.STRIDE_BLOCK_BASE;
        ByteBuffer bb = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, McntDefs.MCNT_FLAG_BLOCK_BASES);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        putDir(bb, McntDefs.TBL_BLOCK, blkOff, 1, McntDefs.STRIDE_BLOCK, 0);
        putDir(bb, McntDefs.TBL_FLUID, 0, 0, 0, mblbOff);
        bb.putLong(blkOff, Xxh64.hash(id));
        bb.putInt(blkOff + 8, ns[0]);
        bb.putInt(blkOff + 12, ns[1]);
        bb.putFloat(blkOff + 16, 0.5f);
        bb.putFloat(blkOff + 20, 0.5f);
        bb.putShort(blkOff + 28, (short) McntDefs.TOOL_SHOVEL);
        bb.putShort(blkOff + 30, (short) stateBits);
        bb.position(poolOff);
        bb.put(poolBytes);
        bb.putInt(mblbOff, McntDefs.MBLB_MAGIC);
        bb.putInt(mblbOff + 4, 1);
        bb.putInt(mblbOff + 8, McntDefs.STRIDE_BLOCK_BASE);
        bb.putInt(mblbOff + 12, McntDefs.MBLB_VERSION);
        int rec = mblbOff + McntDefs.MBLB_HEADER_BYTES;
        bb.putInt(rec, 0);
        bb.put(rec + 4, (byte) kind);
        bb.put(rec + 5, (byte) flags);
        bb.put(rec + 6, (byte) param);
        bb.put(rec + 7, (byte) rsvHi);
        bb.putInt(rec + 8, ofOff);
        bb.putInt(rec + 12, ofLen);
        return bb.array();
    }

    private static void testMblbFallingBlock() {
        int k = McntDefs.BLOCK_BASE_FALLING;
        int set = McntDefs.BLOCK_BASE_FALLING_DUST_COLOR_SET;
        check(k == 19 && McntDefs.BLOCK_BASE_MAX == 32, "BLOCK_BASE_FALLING == 19, BLOCK_BASE_MAX == 32");

        McntDefs.BlockDef[] def = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:dust", 0, k, 0, 0, 0, 0, 0), 0);
        check(def[0].base().kind() == k && def[0].base().dustColorRgb() == -1
            && def[0].base().defaultTextColorId() == -1 && def[0].base().of().isEmpty(),
            "falling default dust color is -1");

        McntDefs.BlockDef[] sand = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:silt", 0, k, McntDefs.BLOCK_BASE_FLAG_NO_DEFAULT_TAGS, set, 0, 0xDBD3A0, 0), 0);
        check(sand[0].base().dustColorRgb() == 0xDBD3A0 && sand[0].base().noDefaultTags()
            && sand[0].base().defaultTextColorId() == -1,
            "falling explicit RGB dust color and flag");

        McntDefs.BlockDef[] black = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:ash", 0, k, 0, set, 0, 0x000000, 0), 0);
        check(black[0].base().dustColorRgb() == 0, "falling explicit black 0x000000 distinct from -1");

        McntDefs.BlockDef[] white = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:salt", 0, k, 0, set, 0, 0x00FF_FFFF, 0), 0);
        check(white[0].base().dustColorRgb() == 0x00FF_FFFF, "falling max 24-bit RGB white");

        // Sign param bit 0 (dye 1 -> 0x81) does not leak into dustColorRgb, and non-sign 0x80 does not leak into defaultTextColorId.
        McntDefs.BlockBase signBase = new McntDefs.BlockBase(McntDefs.BLOCK_BASE_STANDING_SIGN, 0, "minecraft:oak", 0x81);
        check(signBase.defaultTextColorId() == 1 && signBase.dustColorRgb() == -1, "sign base has no dustColorRgb");
        McntDefs.BlockBase fallRaw = new McntDefs.BlockBase(k, 0, "", 0x80, 0);
        check(fallRaw.defaultTextColorId() == -1, "falling base has no defaultTextColorId");

        // Fail-closed wire validation.
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, McntDefs.BLOCK_BASE_MAX + 1, 0, 0, 0, 0, 0), 0), "kind MAX+1");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, k, 0x02, 0, 0, 0, 0), 0), "falling unknown flag");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, k, 0, 2, 0, 0, 0), 0), "falling param 2");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, k, 0, 0x80, 0, 0, 0), 0), "falling param 0x80");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, k, 0, 0, 1, 0, 0), 0), "falling rsvHi 1");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, k, 0, set, 1, 0x112233, 0), 0), "falling colored rsvHi 1");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, k, 0, 0, 0, 1, 0), 0), "falling dust color without param bit");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, k, 0, set, 0, 0x0100_0000, 0), 0), "falling dust color > 24-bit");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, k, 0, set, 0, 0xFFFF_FFFF, 0), 0), "falling dust color 0xFFFFFFFF");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, k, 0, 0, 0, 0, 1), 0), "falling non-zero of_len (unset)");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, k, 0, set, 0, 0x112233, 1), 0), "falling non-zero of_len (set)");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", McntDefs.STATE_LIT, k, 0, 0, 0, 0, 0), 0), "falling conflicting stateBits");

        // BlockBaseAssets: cube_all default client assets, respects explicit item model, no default vanilla tags.
        Map<String, String> assets = BlockBaseAssets.synthesizeClientAssets(def[0], Set.of("textures/block/dust.png"));
        check("{\"variants\":{\"\":{\"model\":\"ex:block/dust\"}}}".equals(assets.get("blockstates/dust.json")),
            "falling blockstate synthesized");
        check("{\"parent\":\"minecraft:block/cube_all\",\"textures\":{\"all\":\"ex:block/dust\"}}"
                .equals(assets.get("models/block/dust.json")),
            "falling cube_all model synthesized");
        check(assets.containsKey("items/dust.json"), "falling item def synthesized");
        Map<String, String> withItemModel = BlockBaseAssets.synthesizeClientAssets(
            def[0], Set.of("textures/block/dust.png", "models/item/dust.json"));
        check(!withItemModel.containsKey("items/dust.json"), "falling skips items/*.json when models/item exists");
        check(BlockBaseAssets.synthesizeDefaultTags(List.of(def[0]), Set.of("ex:dust")).isEmpty(),
            "falling synthesizes no default minecraft:* tags");

        // BLOCK_BASE_CHEST (20) and BLOCK_BASE_SHULKER_BOX (21) (#1095).
        int ck = McntDefs.BLOCK_BASE_CHEST;
        int sk = McntDefs.BLOCK_BASE_SHULKER_BOX;
        int dbl = McntDefs.BLOCK_BASE_CHEST_DOUBLE;
        check(ck == 20 && sk == 21 && dbl == 0x01 && McntDefs.BLOCK_BASE_MAX == 32,
            "BLOCK_BASE_CHEST == 20, BLOCK_BASE_SHULKER_BOX == 21, BLOCK_BASE_MAX == 32");

        McntDefs.BlockDef[] singleChest = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:iron_chest", 0, ck, 0, 0, 0, 0, 0), 0);
        check(singleChest[0].base().kind() == ck && !singleChest[0].base().isDoubleChest()
            && singleChest[0].base().dustColorRgb() == -1 && singleChest[0].base().defaultTextColorId() == -1,
            "single chest base decoded");
        McntDefs.BlockDef[] doubleChest = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:oak_var_chest", 0, ck, 0, dbl, 0, 0, 0), 0);
        check(doubleChest[0].base().kind() == ck && doubleChest[0].base().isDoubleChest()
            && doubleChest[0].base().dustColorRgb() == -1,
            "double chest base decoded");
        McntDefs.BlockDef[] shulker = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:iron_shulker", 0, sk, 0, 0, 0, 0, 0), 0);
        check(shulker[0].base().kind() == sk && !shulker[0].base().isDoubleChest(),
            "shulker box base decoded");
        check(!sand[0].base().isDoubleChest() && !signBase.isDoubleChest(),
            "non-chest param bit 0 does not leak into isDoubleChest");

        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, ck, 0, 29 << 1, 0, 0, 0), 0), "chest param rows=29");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, ck, 0, dbl, 1, 0, 0), 0), "chest rsvHi 1");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, ck, 0, 0, 0, 1, 0), 0), "chest non-zero of_off");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, ck, 0, 0, 0, 0, 1), 0), "chest non-zero of_len");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", McntDefs.STATE_FACING, ck, 0, 0, 0, 0, 0), 0), "chest stateBits");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, sk, 0, 1, 0, 0, 0), 0), "shulker param 1");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, sk, 0, 0, 1, 0, 0), 0), "shulker rsvHi 1");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, sk, 0, 0, 0, 1, 0), 0), "shulker non-zero of_off");

        Map<String, String> cAssets = BlockBaseAssets.synthesizeClientAssets(singleChest[0], Set.of());
        check("{\"variants\":{\"\":{\"model\":\"ex:block/iron_chest\"}}}".equals(cAssets.get("blockstates/iron_chest.json")),
            "chest blockstate synthesized");
        check("{\"textures\":{\"particle\":\"minecraft:block/oak_planks\"}}".equals(cAssets.get("models/block/iron_chest.json")),
            "chest default particle model synthesized");
        check(cAssets.get("items/iron_chest.json").contains("\"type\":\"minecraft:chest\"")
            && cAssets.get("items/iron_chest.json").contains("\"texture\":\"ex:iron_chest\""),
            "chest 3D special item synthesized");
        Map<String, String> cPart = BlockBaseAssets.synthesizeClientAssets(
            singleChest[0], Set.of("textures/block/iron_chest.png"));
        check("{\"textures\":{\"particle\":\"ex:block/iron_chest\"}}".equals(cPart.get("models/block/iron_chest.json")),
            "chest uses custom block particle texture when present");
        Map<String, String> cExplicit = BlockBaseAssets.synthesizeClientAssets(
            singleChest[0], Set.of("models/item/iron_chest.json"));
        check(!cExplicit.containsKey("items/iron_chest.json") && !cExplicit.containsKey("models/item/iron_chest.json"),
            "chest skips item synthesis when models/item exists");

        Map<String, String> sAssets = BlockBaseAssets.synthesizeClientAssets(shulker[0], Set.of());
        check("{\"textures\":{\"particle\":\"minecraft:block/shulker_box\"}}".equals(sAssets.get("models/block/iron_shulker.json")),
            "shulker default particle model synthesized");
        check(sAssets.get("items/iron_shulker.json").contains("\"type\":\"minecraft:shulker_box\"")
            && sAssets.get("items/iron_shulker.json").contains("\"texture\":\"ex:iron_shulker\"")
            && sAssets.get("items/iron_shulker.json").contains("\"translation\":[0.5,1.4995,0.5]"),
            "shulker 3D special item synthesized with 26.4.1 transform");

        Map<String, String> csTags = BlockBaseAssets.synthesizeDefaultTags(
            List.of(singleChest[0], shulker[0]), Set.of("ex:iron_chest", "ex:iron_shulker"));
        check(csTags.get("tags/block/guarded_by_piglins.json").contains("\"ex:iron_chest\""),
            "chest added to block/guarded_by_piglins");
        check(csTags.get("tags/block/shulker_boxes.json").contains("\"ex:iron_shulker\""),
            "shulker added to block/shulker_boxes");
        check(!csTags.containsKey("tags/item/shulker_boxes.json"),
            "shulker omitted from item/shulker_boxes to avoid vanilla dye downgrade");

        // Sized BLOCK_BASE_CHEST (20) and BLOCK_BASE_BARREL (31) (#1317).
        int bk = McntDefs.BLOCK_BASE_BARREL;
        check(bk == 31 && McntDefs.BLOCK_BASE_CONTAINER_ROWS_SHIFT == 1
            && McntDefs.BLOCK_BASE_CONTAINER_ROWS_MASK == 0x3E
            && McntDefs.BLOCK_BASE_CONTAINER_DEFAULT_SLOTS == 27
            && McntDefs.BLOCK_BASE_CONTAINER_MAX_ROWS == 28
            && McntDefs.BLOCK_BASE_CONTAINER_MAX_SLOTS == 252,
            "i1317: container constants");
        check(singleChest[0].base().containerSlots() == 27 && doubleChest[0].base().containerSlots() == 27
            && shulker[0].base().containerSlots() == 27
            && def[0].base().containerSlots() == -1,
            "i1317/i1565: default chest/shulker slots == 27 and falling == -1");
        check(McntDefs.BLOCK_BASE_SHULKER_BOX_MAX_ROWS == 6
            && McntDefs.BLOCK_BASE_SHULKER_BOX_MAX_SLOTS == 54
            && McntDefs.isValidShulkerBoxSlots(9) && McntDefs.isValidShulkerBoxSlots(54)
            && !McntDefs.isValidShulkerBoxSlots(0) && !McntDefs.isValidShulkerBoxSlots(63)
            && McntDefs.blockBaseParamValid(sk, 6 << 1, 0)
            && !McntDefs.blockBaseParamValid(sk, 7 << 1, 0)
            && !McntDefs.blockBaseParamValid(sk, 1, 0)
            && new McntDefs.BlockBase(sk, 0, "", 5 << 1).containerSlots() == 45
            && new McntDefs.BlockBase(sk, 0, "", 7 << 1).containerSlots() == -1,
            "i1565: shulker box 1..6 rows validation");
        check(McntDefs.encodeContainerParam(27, false) == 0
            && McntDefs.encodeContainerParam(27, true) == dbl
            && McntDefs.encodeContainerParam(45, false) == (5 << 1)
            && McntDefs.encodeContainerParam(252, true) == ((28 << 1) | dbl),
            "i1317: encodeContainerParam canonical");
        for (int bad : new int[] { -9, 0, 1, 8, 10, 253, 256, 261 }) {
            check(!McntDefs.isValidContainerSlots(bad), "i1317: invalid slots " + bad);
            checkThrows(() -> McntDefs.encodeContainerParam(bad, false), "i1317: encode rejects " + bad);
        }
        for (int rows = 0; rows <= 28; rows++) {
            int wantSlots = rows == 0 ? 27 : rows * 9;
            int rp = rows << McntDefs.BLOCK_BASE_CONTAINER_ROWS_SHIFT;
            McntDefs.BlockDef[] sc = McntDefs.decodeBlocksFromMcnt(
                buildSingleMblbMcnt("ex:c_" + rows, 0, ck, 0, rp, 0, 0, 0), 0);
            McntDefs.BlockDef[] dc = McntDefs.decodeBlocksFromMcnt(
                buildSingleMblbMcnt("ex:dc_" + rows, 0, ck, 0, rp | dbl, 0, 0, 0), 0);
            McntDefs.BlockDef[] br = McntDefs.decodeBlocksFromMcnt(
                buildSingleMblbMcnt("ex:b_" + rows, 0, bk, 0, rp, 0, 0, 0), 0);
            check(sc[0].base().containerSlots() == wantSlots && !sc[0].base().isDoubleChest(),
                "i1317: single chest rows=" + rows);
            check(dc[0].base().containerSlots() == wantSlots && dc[0].base().isDoubleChest(),
                "i1317: double chest rows=" + rows);
            check(br[0].base().containerSlots() == wantSlots && !br[0].base().isDoubleChest(),
                "i1317: barrel rows=" + rows);
        }
        for (int badP : new int[] { 29 << 1, 30 << 1, 31 << 1, 0x40, 0x80, 0xFF }) {
            checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
                buildSingleMblbMcnt("ex:bad", 0, ck, 0, badP, 0, 0, 0), 0), "i1317: chest bad param " + badP);
            checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
                buildSingleMblbMcnt("ex:bad", 0, bk, 0, badP, 0, 0, 0), 0), "i1317: barrel bad param " + badP);
        }
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, bk, 0, 1, 0, 0, 0), 0), "i1317: barrel bit 0 rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, bk, 0, 0, 1, 0, 0), 0), "i1317: barrel rsvHi 1");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", 0, bk, 0, 0, 0, 1, 0), 0), "i1317: barrel of_off 1");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:bad", McntDefs.STATE_FACING_6, bk, 0, 0, 0, 0, 0), 0), "i1317: barrel stateBits");

        McntDefs.BlockDef[] copperBarrel = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("ex:copper_barrel", 0, bk, 0, McntDefs.encodeContainerParam(45, false), 0, 0, 0), 0);
        Map<String, String> bAssets = BlockBaseAssets.synthesizeClientAssets(copperBarrel[0], Set.of(
            "textures/block/copper_barrel_side.png",
            "textures/block/copper_barrel_bottom.png",
            "textures/block/copper_barrel_top.png",
            "textures/block/copper_barrel_top_open.png"));
        String bbs = bAssets.get("blockstates/copper_barrel.json");
        check(bbs != null && bbs.contains("\"facing=up,open=false\":{\"model\":\"ex:block/copper_barrel\"}")
            && bbs.contains("\"facing=down,open=true\":{\"model\":\"ex:block/copper_barrel_open\",\"x\":180}")
            && bbs.contains("\"facing=west,open=true\":{\"model\":\"ex:block/copper_barrel_open\",\"x\":90,\"y\":270}"),
            "i1317: barrel 12-variant blockstate synthesized");
        check(bAssets.get("models/block/copper_barrel.json").contains("\"parent\":\"minecraft:block/cube_bottom_top\"")
            && bAssets.get("models/block/copper_barrel.json").contains("\"top\":\"ex:block/copper_barrel_top\"")
            && bAssets.get("models/block/copper_barrel_open.json").contains("\"top\":\"ex:block/copper_barrel_top_open\"")
            && bAssets.get("items/copper_barrel.json").contains("\"ex:block/copper_barrel\""),
            "i1317: barrel closed/open/item models synthesized");
        Map<String, String> bFallback = BlockBaseAssets.synthesizeClientAssets(
            copperBarrel[0], Set.of("textures/block/copper_barrel.png", "models/item/copper_barrel.json"));
        check(bFallback.get("models/block/copper_barrel_open.json").contains("\"top\":\"ex:block/copper_barrel\"")
            && !bFallback.containsKey("items/copper_barrel.json"),
            "i1317: barrel falls back to <path>.png and skips explicit item model");
        Map<String, String> bTags = BlockBaseAssets.synthesizeDefaultTags(
            List.of(copperBarrel[0]), Set.of("ex:copper_barrel"));
        check(bTags.get("tags/block/guarded_by_piglins.json").contains("\"ex:copper_barrel\"")
            && !bTags.containsKey("tags/block/mineable/axe.json"),
            "i1317: barrel joins guarded_by_piglins without forcing mineable/axe");
    }

    private static byte[] buildMultiMblbMcnt(String[] ids, int[] kinds, int[] flags, int[] params, String[] ofs) {
        int n = ids.length;
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[][] nameSpans = new int[n][];
        int[][] ofSpans = new int[n][];
        for (int i = 0; i < n; i++) {
            nameSpans[i] = addStr(pool, ids[i]);
            ofSpans[i] = (ofs[i] != null && !ofs[i].isEmpty()) ? addStr(pool, ofs[i]) : new int[] { 0, 0 };
        }
        byte[] poolBytes = pool.toByteArray();
        int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolOff = blkOff + n * McntDefs.STRIDE_BLOCK;
        int mblbOff = align8(poolOff + poolBytes.length);
        int baseCount = 0;
        for (int k : kinds) if (k != McntDefs.BLOCK_BASE_NONE) baseCount++;
        int total = mblbOff + McntDefs.MBLB_HEADER_BYTES + baseCount * McntDefs.STRIDE_BLOCK_BASE;
        ByteBuffer bb = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, McntDefs.MCNT_FLAG_BLOCK_BASES);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        putDir(bb, McntDefs.TBL_BLOCK, blkOff, n, McntDefs.STRIDE_BLOCK, 0);
        putDir(bb, McntDefs.TBL_FLUID, 0, 0, 0, mblbOff);
        for (int i = 0; i < n; i++) {
            int at = blkOff + i * McntDefs.STRIDE_BLOCK;
            bb.putLong(at, Xxh64.hash(ids[i]));
            bb.putInt(at + 8, nameSpans[i][0]);
            bb.putInt(at + 12, nameSpans[i][1]);
        }
        bb.position(poolOff);
        bb.put(poolBytes);
        bb.putInt(mblbOff, McntDefs.MBLB_MAGIC);
        bb.putInt(mblbOff + 4, baseCount);
        bb.putInt(mblbOff + 8, McntDefs.STRIDE_BLOCK_BASE);
        bb.putInt(mblbOff + 12, McntDefs.MBLB_VERSION);
        int ri = 0;
        for (int i = 0; i < n; i++) {
            if (kinds[i] == McntDefs.BLOCK_BASE_NONE) continue;
            int rec = mblbOff + McntDefs.MBLB_HEADER_BYTES + ri * McntDefs.STRIDE_BLOCK_BASE;
            bb.putInt(rec, i);
            bb.put(rec + 4, (byte) kinds[i]);
            bb.put(rec + 5, (byte) flags[i]);
            bb.put(rec + 6, (byte) params[i]);
            bb.put(rec + 7, (byte) 0);
            bb.putInt(rec + 8, ofSpans[i][0]);
            bb.putInt(rec + 12, ofSpans[i][1]);
            ri++;
        }
        return bb.array();
    }

    private static void testMblbPlantBlocks() {
        int up = McntDefs.BLOCK_BASE_GROWING_PLANT_UP;
        int water = McntDefs.BLOCK_BASE_GROWING_PLANT_IN_WATER;
        McntDefs.BlockDef[] defs = McntDefs.decodeBlocksFromMcnt(buildMultiMblbMcnt(
            new String[] {
                "fl:beet", "fl:wheat", "fl:bush", "fl:ivy",
                "fl:kelp_plant", "fl:kelp", "fl:weep", "fl:weep_plant",
                "fl:reed", "fl:leaves"
            },
            new int[] {
                McntDefs.BLOCK_BASE_CROP, McntDefs.BLOCK_BASE_CROP,
                McntDefs.BLOCK_BASE_BERRY_BUSH, McntDefs.BLOCK_BASE_VINE,
                McntDefs.BLOCK_BASE_GROWING_PLANT_BODY, McntDefs.BLOCK_BASE_GROWING_PLANT,
                McntDefs.BLOCK_BASE_GROWING_PLANT, McntDefs.BLOCK_BASE_GROWING_PLANT_BODY,
                McntDefs.BLOCK_BASE_DOUBLE_PLANT, McntDefs.BLOCK_BASE_LEAVES
            },
            new int[10],
            new int[] { 3, 7, 0, 0, up | water, up | water, 0, 0, 0, 0 },
            new String[] {
                "fl:beet_seeds", "fl:wheat", "fl:berries", "",
                "fl:kelp", "fl:kelp_plant", "fl:weep_plant", "fl:weep",
                "", ""
            }
        ), 0);
        check(defs[0].base().cropMaxAge() == 3 && "fl:beet_seeds".equals(defs[0].base().of())
            && !defs[0].base().isDoubleChest() && !defs[0].base().growsUp(), "crop max_age=3 decoded");
        check(defs[1].base().cropMaxAge() == 7 && "fl:wheat".equals(defs[1].base().of()),
            "crop max_age=7 with same-ID seed decoded");
        check(defs[2].base().kind() == McntDefs.BLOCK_BASE_BERRY_BUSH && defs[2].base().cropMaxAge() == -1
            && "fl:berries".equals(defs[2].base().of()), "berry bush decoded");
        check(defs[3].base().kind() == McntDefs.BLOCK_BASE_VINE, "vine decoded");
        check(defs[4].base().growsUp() && defs[4].base().isInWater() && "fl:kelp".equals(defs[4].base().of()),
            "kelp body decoded (body before head)");
        check(defs[5].base().growsUp() && defs[5].base().isInWater() && "fl:kelp_plant".equals(defs[5].base().of()),
            "kelp head decoded");
        check(!defs[6].base().growsUp() && !defs[6].base().isInWater(), "weeping vine head down/dry decoded");
        check(defs[8].base().kind() == McntDefs.BLOCK_BASE_DOUBLE_PLANT, "double plant decoded");
        check(defs[9].base().kind() == McntDefs.BLOCK_BASE_LEAVES, "leaves decoded");

        // Fail-closed invalid encodings.
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(buildMultiMblbMcnt(
            new String[] { "fl:b" }, new int[] { McntDefs.BLOCK_BASE_CROP }, new int[] { 0 },
            new int[] { 0 }, new String[] { "fl:s" }), 0), "crop max_age 0 rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(buildMultiMblbMcnt(
            new String[] { "fl:b" }, new int[] { McntDefs.BLOCK_BASE_CROP }, new int[] { 0 },
            new int[] { 8 }, new String[] { "fl:s" }), 0), "crop max_age 8 rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(buildMultiMblbMcnt(
            new String[] { "fl:b" }, new int[] { McntDefs.BLOCK_BASE_CROP }, new int[] { 0 },
            new int[] { 3 }, new String[] { "minecraft:air" }), 0), "crop seed minecraft:air rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(buildMultiMblbMcnt(
            new String[] { "fl:b" }, new int[] { McntDefs.BLOCK_BASE_BERRY_BUSH }, new int[] { 0 },
            new int[] { 0 }, new String[] { "minecraft:air" }), 0), "berry bush fruit minecraft:air rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(buildMultiMblbMcnt(
            new String[] { "fl:b" }, new int[] { McntDefs.BLOCK_BASE_BERRY_BUSH }, new int[] { 0 },
            new int[] { 0 }, new String[] { "" }), 0), "berry bush empty fruit rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(buildMultiMblbMcnt(
            new String[] { "fl:b" }, new int[] { McntDefs.BLOCK_BASE_BERRY_BUSH }, new int[] { 0 },
            new int[] { 1 }, new String[] { "fl:f" }), 0), "berry bush non-zero param rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(buildMultiMblbMcnt(
            new String[] { "fl:k" }, new int[] { McntDefs.BLOCK_BASE_GROWING_PLANT }, new int[] { 0 },
            new int[] { up }, new String[] { "fl:k" }), 0), "growing plant self-ref rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(buildMultiMblbMcnt(
            new String[] { "fl:k" }, new int[] { McntDefs.BLOCK_BASE_GROWING_PLANT }, new int[] { 0 },
            new int[] { up }, new String[] { "fl:missing" }), 0), "growing plant missing body rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(buildMultiMblbMcnt(
            new String[] { "fl:k", "fl:s" },
            new int[] { McntDefs.BLOCK_BASE_GROWING_PLANT, McntDefs.BLOCK_BASE_NONE },
            new int[2], new int[] { up, 0 }, new String[] { "fl:s", "" }), 0),
            "growing plant non-body target rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(buildMultiMblbMcnt(
            new String[] { "fl:k", "fl:kp" },
            new int[] { McntDefs.BLOCK_BASE_GROWING_PLANT, McntDefs.BLOCK_BASE_GROWING_PLANT_BODY },
            new int[2], new int[] { up | water, up }, new String[] { "fl:kp", "fl:k" }), 0),
            "growing plant mismatched param rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(buildMultiMblbMcnt(
            new String[] { "fl:k", "fl:kp" },
            new int[] { McntDefs.BLOCK_BASE_GROWING_PLANT, McntDefs.BLOCK_BASE_GROWING_PLANT_BODY },
            new int[2], new int[] { 4, 4 }, new String[] { "fl:kp", "fl:k" }), 0),
            "growing plant unknown param bit rejected");
        for (int noOf : new int[] { McntDefs.BLOCK_BASE_VINE, McntDefs.BLOCK_BASE_DOUBLE_PLANT, McntDefs.BLOCK_BASE_LEAVES }) {
            checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
                buildSingleMblbMcnt("fl:x", 0, noOf, 0, 1, 0, 0, 0), 0), "plant " + noOf + " param 1 rejected");
            checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
                buildSingleMblbMcnt("fl:x", 0, noOf, 0, 0, 1, 0, 0), 0), "plant " + noOf + " rsvHi 1 rejected");
            checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
                buildSingleMblbMcnt("fl:x", 0, noOf, 0, 0, 0, 1, 0), 0), "plant " + noOf + " of_off rejected");
        }
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("fl:x", McntDefs.STATE_DOUBLE_HALF, McntDefs.BLOCK_BASE_DOUBLE_PLANT, 0, 0, 0, 0, 0), 0),
            "double plant rejects custom stateBits");

        // Default tag synthesis and SYNTH_TAG_PATHS coverage.
        Map<String, String> tags = BlockBaseAssets.synthesizeDefaultTags(
            List.of(defs), Set.of("fl:leaves", "fl:ivy", "fl:kelp", "fl:reed"));
        for (String path : tags.keySet()) {
            check(BlockBaseAssets.isSynthesizedTagPath(path), "SYNTH_TAG_PATHS includes " + path);
        }
        check(tags.get("tags/block/crops.json").contains("\"fl:beet\"")
            && tags.get("tags/block/maintains_farmland.json").contains("\"fl:wheat\""), "crop default tags");
        check(tags.get("tags/block/bee_growables.json").contains("\"fl:bush\"")
            && tags.get("tags/block/fall_damage_resetting.json").contains("\"fl:bush\""), "berry bush default tags");
        check(tags.get("tags/block/climbable.json").contains("\"fl:ivy\"")
            && tags.get("tags/block/climbable.json").contains("\"fl:weep\"")
            && tags.get("tags/block/climbable.json").contains("\"fl:weep_plant\"")
            && !tags.get("tags/block/climbable.json").contains("\"fl:kelp\""),
            "vine and dry growing plants are climbable; underwater kelp is not");
        check(tags.get("tags/block/replaceable.json").contains("\"fl:ivy\"")
            && !tags.get("tags/block/replaceable.json").contains("\"fl:reed\""),
            "vine is replaceable; double plant is not forced replaceable");
        check(tags.get("tags/block/leaves.json").contains("\"fl:leaves\"")
            && tags.get("tags/item/leaves.json").contains("\"fl:leaves\""), "leaves block + item default tags");
        check(tags.get("tags/block/washed_away_by_fluids.json").contains("\"fl:beet\"")
            && tags.get("tags/block/washed_away_by_fluids.json").contains("\"fl:reed\"")
            && !tags.get("tags/block/washed_away_by_fluids.json").contains("\"fl:leaves\""),
            "washed_away_by_fluids includes plants, excludes leaves");

        // Fallback client asset synthesis.
        Map<String, String> beetA = BlockBaseAssets.synthesizeClientAssets(
            defs[0], Set.of("textures/block/beet_stage0.png"));
        check(beetA.get("blockstates/beet.json").contains("\"age=3\"")
            && !beetA.get("blockstates/beet.json").contains("\"age=4\"")
            && beetA.get("models/block/beet_stage0.json").contains("fl:block/beet_stage0")
            && beetA.get("models/block/beet_stage3.json").contains("minecraft:block/crop"),
            "crop fallback blockstate/models match max_age=3");
        Map<String, String> bushA = BlockBaseAssets.synthesizeClientAssets(defs[2], Set.of());
        check(bushA.get("blockstates/bush.json").contains("\"age=3\"")
            && bushA.get("models/block/bush_stage2.json").contains("minecraft:block/cross"),
            "berry bush fallback assets");
        Map<String, String> ivyA = BlockBaseAssets.synthesizeClientAssets(defs[3], Set.of());
        check(ivyA.get("blockstates/ivy.json").contains("\"multipart\"")
            && ivyA.get("blockstates/ivy.json").contains("\"x\":270")
            && ivyA.get("models/block/ivy.json").contains("minecraft:block/vine")
            && ivyA.containsKey("items/ivy.json"), "vine fallback assets");
        Map<String, String> kelpA = BlockBaseAssets.synthesizeClientAssets(defs[5], Set.of());
        Map<String, String> kelpBodyA = BlockBaseAssets.synthesizeClientAssets(defs[4], Set.of());
        check(kelpA.get("models/block/kelp.json").contains("fl:block/kelp\"")
            && kelpA.containsKey("items/kelp.json")
            && kelpBodyA.get("models/block/kelp_plant.json").contains("fl:block/kelp\"")
            && !kelpBodyA.containsKey("items/kelp_plant.json"),
            "growing plant head keeps own texture and body falls back to head without item def");
        Map<String, String> reedA = BlockBaseAssets.synthesizeClientAssets(
            defs[8], Set.of("textures/block/reed_top.png", "textures/block/reed_bottom.png"));
        check(reedA.get("blockstates/reed.json").contains("\"half=lower\"")
            && reedA.get("blockstates/reed.json").contains("\"half=upper\"")
            && reedA.get("models/item/reed.json").contains("fl:block/reed_top"),
            "double plant fallback assets");
        Map<String, String> leafA = BlockBaseAssets.synthesizeClientAssets(defs[9], Set.of());
        check(leafA.get("models/block/leaves.json").contains("minecraft:block/leaves")
            && leafA.get("items/leaves.json").contains("fl:block/leaves"),
            "leaves fallback assets");
    }

    private static void testMblbTorchBlocks() {
        int wl = McntDefs.BLOCK_BASE_TORCH_WATERLOGGABLE;
        McntDefs.BlockDef[] defs = McntDefs.decodeBlocksFromMcnt(buildMultiMblbMcnt(
            new String[] { "aq:torch", "aq:wall_torch", "aq:sea_wall", "aq:sea_torch", "aq:unlit" },
            new int[] {
                McntDefs.BLOCK_BASE_TORCH, McntDefs.BLOCK_BASE_WALL_TORCH,
                McntDefs.BLOCK_BASE_WALL_TORCH, McntDefs.BLOCK_BASE_TORCH,
                McntDefs.BLOCK_BASE_TORCH
            },
            new int[5],
            new int[] { 0, 0, wl, wl, 0 },
            new String[] { "minecraft:flame", "aq:torch", "aq:sea_torch", "aq:aqua_flame", "" }
        ), 0);
        check(defs[0].base().kind() == McntDefs.BLOCK_BASE_TORCH && !defs[0].base().isWaterloggableTorch()
            && "minecraft:flame".equals(defs[0].base().of()), "dry torch decoded");
        check(defs[1].base().kind() == McntDefs.BLOCK_BASE_WALL_TORCH && !defs[1].base().isWaterloggableTorch()
            && "aq:torch".equals(defs[1].base().of()), "dry wall torch decoded");
        check(defs[2].base().isWaterloggableTorch() && !defs[2].base().isDoubleChest()
            && !defs[2].base().growsUp() && "aq:sea_torch".equals(defs[2].base().of()),
            "waterloggable wall torch decoded before standing torch");
        check(defs[3].base().isWaterloggableTorch() && "aq:aqua_flame".equals(defs[3].base().of()),
            "waterloggable torch with custom particle decoded");
        check(defs[4].base().of().isEmpty() && !defs[4].base().isWaterloggableTorch(),
            "torch with empty particle decoded");

        // Fail-closed invalid encodings.
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("aq:b", 0, McntDefs.BLOCK_BASE_TORCH, 0, 0, 0, 1, 0), 0),
            "torch empty particle with non-zero of_off rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("aq:b", 0, McntDefs.BLOCK_BASE_TORCH, 0, 2, 0, 0, 0), 0),
            "torch param 2 rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("aq:b", 0, McntDefs.BLOCK_BASE_TORCH, 0, wl, 1, 0, 0), 0),
            "torch rsvHi 1 rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("aq:b", McntDefs.STATE_WATERLOGGED, McntDefs.BLOCK_BASE_TORCH, 0, 0, 0, 0, 0), 0),
            "torch custom stateBits rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(buildMultiMblbMcnt(
            new String[] { "aq:b" }, new int[] { McntDefs.BLOCK_BASE_TORCH }, new int[1],
            new int[1], new String[] { "Bad:Particle" }), 0), "torch invalid particle ID rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(buildMultiMblbMcnt(
            new String[] { "aq:w" }, new int[] { McntDefs.BLOCK_BASE_WALL_TORCH }, new int[1],
            new int[1], new String[] { "" }), 0), "wall torch empty of rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(buildMultiMblbMcnt(
            new String[] { "aq:w" }, new int[] { McntDefs.BLOCK_BASE_WALL_TORCH }, new int[1],
            new int[1], new String[] { "aq:w" }), 0), "wall torch self-ref rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(buildMultiMblbMcnt(
            new String[] { "aq:w" }, new int[] { McntDefs.BLOCK_BASE_WALL_TORCH }, new int[1],
            new int[1], new String[] { "aq:missing" }), 0), "wall torch missing target rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(buildMultiMblbMcnt(
            new String[] { "aq:s", "aq:w" },
            new int[] { McntDefs.BLOCK_BASE_NONE, McntDefs.BLOCK_BASE_WALL_TORCH },
            new int[2], new int[2], new String[] { "", "aq:s" }), 0), "wall torch non-torch target rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(buildMultiMblbMcnt(
            new String[] { "aq:t", "aq:w" },
            new int[] { McntDefs.BLOCK_BASE_TORCH, McntDefs.BLOCK_BASE_WALL_TORCH },
            new int[2], new int[] { wl, 0 }, new String[] { "minecraft:flame", "aq:t" }), 0),
            "wall torch mismatched waterloggable rejected");

        // Default tags: standing torches join wall_post_override; only dry torches join washed_away_by_fluids.
        Map<String, String> tags = BlockBaseAssets.synthesizeDefaultTags(
            List.of(defs), Set.of("aq:torch", "aq:sea_torch", "aq:unlit"));
        check(BlockBaseAssets.isSynthesizedTagPath("tags/block/wall_post_override.json"),
            "SYNTH_TAG_PATHS includes wall_post_override");
        String wpo = tags.get("tags/block/wall_post_override.json");
        String waf = tags.get("tags/block/washed_away_by_fluids.json");
        check(wpo.contains("\"aq:torch\"") && wpo.contains("\"aq:sea_torch\"")
            && !wpo.contains("\"aq:wall_torch\"") && !wpo.contains("\"aq:sea_wall\""),
            "only standing torches join wall_post_override");
        check(waf.contains("\"aq:torch\"") && waf.contains("\"aq:wall_torch\"")
            && !waf.contains("\"aq:sea_torch\"") && !waf.contains("\"aq:sea_wall\""),
            "only non-waterloggable torches join washed_away_by_fluids");

        // Fallback client assets.
        Map<String, String> tA = BlockBaseAssets.synthesizeClientAssets(defs[0], Set.of());
        Map<String, String> wA = BlockBaseAssets.synthesizeClientAssets(defs[1], Set.of());
        check(tA.get("models/block/torch.json").contains("minecraft:block/template_torch")
            && tA.get("models/item/torch.json").contains("aq:block/torch")
            && tA.containsKey("items/torch.json"), "standing torch fallback assets");
        check(wA.get("blockstates/wall_torch.json").contains("\"facing=north\":{\"model\":\"aq:block/wall_torch\",\"y\":270}")
            && wA.get("blockstates/wall_torch.json").contains("\"facing=east\":{\"model\":\"aq:block/wall_torch\"}")
            && wA.get("models/block/wall_torch.json").contains("minecraft:block/template_torch_wall")
            && wA.get("models/block/wall_torch.json").contains("aq:block/torch")
            && !wA.containsKey("items/wall_torch.json"),
            "wall torch fallback assets reuse standing texture and omit item def");

        // #1967: BLOCK_BASE_RAIL (32) validation, tags, and synthesized client assets.
        check(McntDefs.BLOCK_BASE_RAIL == 32 && McntDefs.BLOCK_BASE_MAX == 32, "i1967: BLOCK_BASE_RAIL == 32");
        check(!McntDefs.blockBaseUsesOf(McntDefs.BLOCK_BASE_RAIL) && !McntDefs.blockBaseRefsBlock(McntDefs.BLOCK_BASE_RAIL),
            "i1967: rail has no of");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("cr:bad", 0, McntDefs.BLOCK_BASE_RAIL, 0, 4, 0, 0, 0), 0), "i1967: param 4 rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("cr:bad", 0, McntDefs.BLOCK_BASE_RAIL, 0, 0, 1, 0, 0), 0), "i1967: pad 1 rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("cr:bad", McntDefs.STATE_WATERLOGGED, McntDefs.BLOCK_BASE_RAIL, 0, 0, 0, 0, 0), 0),
            "i1967: nonzero state_bits rejected");
        McntDefs.BlockDef[] rPlain = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("cr:rail", 0, McntDefs.BLOCK_BASE_RAIL, 0, McntDefs.RAIL_KIND_PLAIN, 0, 0, 0), 0);
        McntDefs.BlockDef[] rPow = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("cr:prail", 0, McntDefs.BLOCK_BASE_RAIL, 0, McntDefs.RAIL_KIND_POWERED, 0, 0, 0), 0);
        McntDefs.BlockDef[] rAct = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("cr:arail", 0, McntDefs.BLOCK_BASE_RAIL, 0, McntDefs.RAIL_KIND_ACTIVATOR, 0, 0, 0), 0);
        McntDefs.BlockDef[] rDet = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("cr:drail", 0, McntDefs.BLOCK_BASE_RAIL, 0, McntDefs.RAIL_KIND_DETECTOR, 0, 0, 0), 0);
        check(BlockBaseAssets.isSynthesizedTagPath("tags/block/rails.json")
            && BlockBaseAssets.isSynthesizedTagPath("tags/item/rails.json"), "i1967: rails in SYNTH_TAG_PATHS");
        Map<String, String> rTags = BlockBaseAssets.synthesizeDefaultTags(
            List.of(rPlain[0], rPow[0], rAct[0], rDet[0]), Set.of("cr:rail", "cr:prail", "cr:arail", "cr:drail"));
        check(rTags.get("tags/block/rails.json").contains("\"cr:rail\"")
            && rTags.get("tags/block/rails.json").contains("\"cr:drail\"")
            && rTags.get("tags/item/rails.json").contains("\"cr:prail\"")
            && rTags.get("tags/item/rails.json").contains("\"cr:arail\""), "i1967: rails block+item tags");
        Map<String, String> rpA = BlockBaseAssets.synthesizeClientAssets(
            rPlain[0], Set.of("textures/block/rail.png", "textures/block/rail_corner.png"));
        check(rpA.get("blockstates/rail.json").contains("\"shape=north_east\":{\"model\":\"cr:block/rail_corner\",\"y\":270}")
            && rpA.get("models/block/rail.json").contains("minecraft:block/rail_flat")
            && rpA.get("models/block/rail_corner.json").contains("minecraft:block/rail_curved")
            && rpA.get("models/block/rail_corner.json").contains("cr:block/rail_corner")
            && rpA.get("models/block/rail_raised_ne.json").contains("minecraft:block/template_rail_raised_ne")
            && rpA.get("models/block/rail_raised_sw.json").contains("minecraft:block/template_rail_raised_sw")
            && rpA.get("models/item/rail.json").contains("cr:block/rail")
            && rpA.get("items/rail.json").contains("cr:item/rail"), "i1967: plain rail assets");
        Map<String, String> rwA = BlockBaseAssets.synthesizeClientAssets(
            rPow[0], Set.of("textures/block/prail.png", "textures/block/prail_on.png"));
        String rwBs = rwA.get("blockstates/prail.json");
        check(rwBs.contains("\"powered=true,shape=ascending_east\":{\"model\":\"cr:block/prail_on_raised_ne\",\"y\":90}")
            && rwBs.endsWith("\"powered=true,shape=north_south\":{\"model\":\"cr:block/prail_on\"}}}")
            && !rwA.containsKey("models/block/prail_corner.json")
            && rwA.get("models/block/prail_on.json").contains("cr:block/prail_on")
            && rwA.get("models/block/prail_on_raised_sw.json").contains("cr:block/prail_on"), "i1967: powered rail assets");
        // Verify balanced braces on both synthesized blockstates.
        for (String bs : List.of(rpA.get("blockstates/rail.json"), rwBs)) {
            int depth = 0;
            for (int i = 0; i < bs.length(); i++) {
                char c = bs.charAt(i);
                if (c == '{') depth++;
                else if (c == '}') depth--;
                check(depth >= 0, "i1967: non-negative brace depth");
            }
            check(depth == 0, "i1967: balanced blockstate braces");
        }
        Map<String, String> rwExp = BlockBaseAssets.synthesizeClientAssets(
            rPow[0], Set.of("models/item/prail.json"));
        check(!rwExp.containsKey("models/item/prail.json") && !rwExp.containsKey("items/prail.json"),
            "i1967: explicit item model respected");

        // #2017: BLOCK_BASE_SLAB accepts STATE_AXIS or STATE_FACING (mutually exclusive) and synthesizes variants.
        check(McntDefs.blockBaseStateBitsValid(McntDefs.BLOCK_BASE_SLAB, 0)
            && McntDefs.blockBaseStateBitsValid(McntDefs.BLOCK_BASE_SLAB, McntDefs.STATE_AXIS)
            && McntDefs.blockBaseStateBitsValid(McntDefs.BLOCK_BASE_SLAB, McntDefs.STATE_FACING)
            && !McntDefs.blockBaseStateBitsValid(McntDefs.BLOCK_BASE_SLAB, McntDefs.STATE_AXIS | McntDefs.STATE_FACING)
            && !McntDefs.blockBaseStateBitsValid(McntDefs.BLOCK_BASE_SLAB, McntDefs.STATE_FACING_6)
            && !McntDefs.blockBaseStateBitsValid(McntDefs.BLOCK_BASE_SLAB, McntDefs.STATE_WATERLOGGED)
            && !McntDefs.blockBaseStateBitsValid(McntDefs.BLOCK_BASE_WALL, McntDefs.STATE_AXIS)
            && !McntDefs.blockBaseStateBitsValid(McntDefs.BLOCK_BASE_WALL, McntDefs.STATE_FACING),
            "i2017: blockBaseStateBitsValid");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("m:bad", McntDefs.STATE_AXIS | McntDefs.STATE_FACING, McntDefs.BLOCK_BASE_SLAB, 0, 0, 0, 0, 0), 0),
            "i2017: slab AXIS|FACING rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("m:bad", McntDefs.STATE_FACING_6, McntDefs.BLOCK_BASE_SLAB, 0, 0, 0, 0, 0), 0),
            "i2017: slab FACING_6 rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("m:bad", McntDefs.STATE_LIT, McntDefs.BLOCK_BASE_SLAB, 0, 0, 0, 0, 0), 0),
            "i2017: slab LIT rejected");
        checkThrows(() -> McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("m:bad", McntDefs.STATE_AXIS, McntDefs.BLOCK_BASE_WALL, 0, 0, 0, 0, 0), 0),
            "i2017: wall AXIS rejected");
        McntDefs.BlockDef[] axSlab = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("m:log_slab", McntDefs.STATE_AXIS, McntDefs.BLOCK_BASE_SLAB, 0, 0, 0, 0, 0), 0);
        McntDefs.BlockDef[] fcSlab = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("m:glazed_slab", McntDefs.STATE_FACING, McntDefs.BLOCK_BASE_SLAB, 0, 0, 0, 0, 0), 0);
        McntDefs.BlockDef[] plSlab = McntDefs.decodeBlocksFromMcnt(
            buildSingleMblbMcnt("m:plain_slab", 0, McntDefs.BLOCK_BASE_SLAB, 0, 0, 0, 0, 0), 0);
        String axBs = BlockBaseAssets.synthesizeClientAssets(axSlab[0], Set.of("textures/block/log_slab.png")).get("blockstates/log_slab.json");
        String fcBs = BlockBaseAssets.synthesizeClientAssets(fcSlab[0], Set.of("textures/block/glazed_slab.png")).get("blockstates/glazed_slab.json");
        String plBs = BlockBaseAssets.synthesizeClientAssets(plSlab[0], Set.of("textures/block/plain_slab.png")).get("blockstates/plain_slab.json");
        check(axBs.contains("\"axis=x,type=bottom\":{\"model\":\"m:block/log_slab\",\"y\":90}")
            && axBs.contains("\"axis=x,type=double\":{\"model\":\"m:block/log_slab_double\",\"x\":90,\"y\":90}")
            && axBs.contains("\"axis=y,type=top\":{\"model\":\"m:block/log_slab_top\"}")
            && axBs.contains("\"axis=z,type=double\":{\"model\":\"m:block/log_slab_double\",\"x\":90}")
            && !axBs.contains("\"axis=z,type=bottom\":{\"model\":\"m:block/log_slab\",\"x\":90}"),
            "i2017: axis slab blockstate");
        check(fcBs.contains("\"facing=north,type=bottom\":{\"model\":\"m:block/glazed_slab\"}")
            && fcBs.contains("\"facing=east,type=top\":{\"model\":\"m:block/glazed_slab_top\",\"y\":90}")
            && fcBs.contains("\"facing=south,type=double\":{\"model\":\"m:block/glazed_slab_double\",\"y\":180}")
            && fcBs.contains("\"facing=west,type=bottom\":{\"model\":\"m:block/glazed_slab\",\"y\":270}"),
            "i2017: facing slab blockstate");
        check(plBs.contains("\"type=bottom\"") && !plBs.contains("axis=") && !plBs.contains("facing="),
            "i2017: plain slab blockstate unchanged");
        for (String bs : List.of(axBs, fcBs, plBs)) {
            int depth = 0;
            for (int i = 0; i < bs.length(); i++) {
                char c = bs.charAt(i);
                if (c == '{') depth++;
                else if (c == '}') depth--;
                check(depth >= 0, "i2017: non-negative brace depth");
            }
            check(depth == 0, "i2017: balanced slab blockstate braces");
        }
    }

    private static byte[] buildMvblMcnt(
        String[] ids,
        int[] lights,
        int dirVer,
        int hdrVer,
        int hdrStride,
        boolean swapFirstTwo,
        boolean corruptFirstHash,
        int flags0,
        int rsv0,
        int rsv1
    ) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int n = ids.length;
        int[][] spans = new int[n][];
        Integer[] order = new Integer[n];
        long[] hashes = new long[n];
        for (int i = 0; i < n; i++) {
            spans[i] = addStr(pool, ids[i]);
            hashes[i] = Xxh64.hash(ids[i]);
            order[i] = Integer.valueOf(i);
        }
        Arrays.sort(order, (a, b) -> Long.compareUnsigned(hashes[a.intValue()], hashes[b.intValue()]));
        if (swapFirstTwo && n >= 2) {
            Integer tmp = order[0];
            order[0] = order[1];
            order[1] = tmp;
        }
        byte[] poolBytes = pool.toByteArray();
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mvblOff = align8(poolOff + poolBytes.length);
        int mvblLen = 16 + n * McntExtDir.STRIDE_VANILLA_BLOCK_LIGHT;
        int mextOff = align8(mvblOff + mvblLen);
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;

        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);

        bb.putInt(mvblOff, McntExtDir.MVBL_MAGIC);
        bb.putInt(mvblOff + 4, n);
        bb.putInt(mvblOff + 8, hdrStride);
        bb.putInt(mvblOff + 12, hdrVer);
        for (int i = 0; i < n; i++) {
            int src = order[i].intValue();
            int at = mvblOff + 16 + i * McntExtDir.STRIDE_VANILLA_BLOCK_LIGHT;
            bb.putLong(at, (i == 0 && corruptFirstHash) ? (hashes[src] ^ 1L) : hashes[src]);
            bb.putInt(at + 8, spans[src][0]);
            bb.putInt(at + 12, spans[src][1]);
            raw[at + 16] = (byte) lights[src];
            raw[at + 17] = (byte) (i == 0 ? flags0 : 0);
            bb.putShort(at + 18, (short) (i == 0 ? rsv0 : 0));
            bb.putInt(at + 20, i == 0 ? rsv1 : 0);
        }

        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 8, 0);
        bb.putInt(mextOff + 12, 0);
        bb.putInt(mextOff + 16, McntExtDir.MVBL_MAGIC);
        bb.putInt(mextOff + 20, mvblOff);
        bb.putInt(mextOff + 24, mvblLen);
        bb.putShort(mextOff + 28, (short) dirVer);
        bb.putShort(mextOff + 30, (short) 0);
        return raw;
    }

    private static void testMvblVanillaBlockLight() {
        check(McntExtDir.isValidVanillaBlockId("minecraft:torchflower"), "MVBL valid torchflower");
        check(McntExtDir.isValidVanillaBlockId("minecraft:a"), "MVBL valid min length");
        check(McntExtDir.isValidVanillaBlockId("minecraft:" + "a".repeat(246)), "MVBL valid max length 256");
        check(!McntExtDir.isValidVanillaBlockId("minecraft:" + "a".repeat(247)), "MVBL rejects 257 bytes");
        check(!McntExtDir.isValidVanillaBlockId("minecraft:"), "MVBL rejects empty path");
        check(!McntExtDir.isValidVanillaBlockId("ember:torchflower"), "MVBL rejects non-minecraft ns");
        check(!McntExtDir.isValidVanillaBlockId("minecraft:Torch"), "MVBL rejects uppercase");
        check(!McntExtDir.isValidVanillaBlockId("minecraft:a:b"), "MVBL rejects second colon");
        check(!McntExtDir.isValidVanillaBlockId(null), "MVBL rejects null");

        int st = McntExtDir.STRIDE_VANILLA_BLOCK_LIGHT;
        byte[] ok = buildMvblMcnt(
            new String[] { "minecraft:torchflower", "minecraft:potted_torchflower", "minecraft:jack_o_lantern" },
            new int[] { 10, 0, 15 },
            1, 1, st, false, false, 0, 0, 0);
        McntExtDir.Parsed parsed = McntExtDir.parse(ok);
        check(parsed.vanillaBlockLights().length == 3, "MVBL parsed 3 records");
        Map<String, Integer> got = new java.util.HashMap<>();
        long prev = 0L;
        for (int i = 0; i < parsed.vanillaBlockLights().length; i++) {
            McntExtDir.VanillaBlockLightDef d = parsed.vanillaBlockLights()[i];
            if (i > 0) {
                check(Long.compareUnsigned(d.blockHash(), prev) > 0, "MVBL strictly ascending hash");
            }
            prev = d.blockHash();
            got.put(d.blockId(), Integer.valueOf(d.light()));
        }
        check(Integer.valueOf(10).equals(got.get("minecraft:torchflower")), "MVBL torchflower=10");
        check(Integer.valueOf(0).equals(got.get("minecraft:potted_torchflower")), "MVBL potted_torchflower=0");
        check(Integer.valueOf(15).equals(got.get("minecraft:jack_o_lantern")), "MVBL jack_o_lantern=15");

        // Fail-closed wire validation.
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 16 }, 1, 1, st, false, false, 0, 0, 0)),
            "MVBL rejects light 16");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 255 }, 1, 1, st, false, false, 0, 0, 0)),
            "MVBL rejects light 255");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "ember:torchflower" }, new int[] { 10 }, 1, 1, st, false, false, 0, 0, 0)),
            "MVBL rejects mod namespace");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:Torchflower" }, new int[] { 10 }, 1, 1, st, false, false, 0, 0, 0)),
            "MVBL rejects uppercase id");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:" }, new int[] { 10 }, 1, 1, st, false, false, 0, 0, 0)),
            "MVBL rejects empty path");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:" + "a".repeat(247) }, new int[] { 10 }, 1, 1, st, false, false, 0, 0, 0)),
            "MVBL rejects >256-byte id");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, 2, 2, st, false, false, 0, 0, 0)),
            "MVBL v2 rejects stride 24");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, 3, 3, st, false, false, 0, 0, 0)),
            "MVBL rejects dir version 3");
        check(parsed.vanillaBlockLights()[0].isPlain(), "MVBL v1 isPlain");
        check(new McntExtDir.VanillaBlockLightDef(1L, "minecraft:a", 5).isPlain(), "MVBL 3-arg ctor isPlain");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, 1, 2, st, false, false, 0, 0, 0)),
            "MVBL rejects header version 2");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, 1, 1, 16, false, false, 0, 0, 0)),
            "MVBL rejects bad stride");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower", "minecraft:stone" }, new int[] { 10, 5 },
            1, 1, st, true, false, 0, 0, 0)),
            "MVBL rejects unsorted");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower", "minecraft:torchflower" }, new int[] { 10, 12 },
            1, 1, st, false, false, 0, 0, 0)),
            "MVBL rejects duplicate");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, 1, 1, st, false, true, 0, 0, 0)),
            "MVBL rejects hash mismatch");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, 1, 1, st, false, false, 1, 0, 0)),
            "MVBL rejects non-zero flags");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, 1, 1, st, false, false, 0, 1, 0)),
            "MVBL rejects non-zero rsv0");
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, 1, 1, st, false, false, 0, 0, 1)),
            "MVBL rejects non-zero rsv1");

        // Zero block_hash rejected.
        byte[] zeroHash = buildMvblMcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, 1, 1, st, false, false, 0, 0, 0);
        int mextOff = Xxh64.le32(zeroHash, McntExtDir.MCNT_MEXT_DIR_EXT_OFF);
        int mvblOff = Xxh64.le32(zeroHash, mextOff + 20);
        ByteBuffer.wrap(zeroHash).order(ByteOrder.LITTLE_ENDIAN).putLong(mvblOff + 16, 0L);
        checkThrows(() -> McntExtDir.parse(zeroHash), "MVBL rejects zero hash");

        // Count > 1024 rejected.
        int over = McntExtDir.VANILLA_BLOCK_LIGHT_MAX_COUNT + 1;
        String[] overIds = new String[over];
        int[] overLights = new int[over];
        for (int i = 0; i < over; i++) {
            overIds[i] = "minecraft:b_" + i;
            overLights[i] = i & 15;
        }
        checkThrows(() -> McntExtDir.parse(buildMvblMcnt(
            overIds, overLights, 1, 1, st, false, false, 0, 0, 0)),
            "MVBL rejects count > 1024");

        // HostCoreRuntime merges MVBL with higher-value-wins across zero-item MCNT blobs and clears cleanly.
        try {
            java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("marrow-mvbl-hcr-");
            HostCoreRuntime rt = new HostCoreRuntime(
                new FfmNativeBackend(), tmp, HostAbi.MC_26_4_1, true, false, false);
            try {
                byte[] p1 = buildMvblMcnt(
                    new String[] { "minecraft:torchflower", "minecraft:potted_torchflower" },
                    new int[] { 6, 12 }, 1, 1, st, false, false, 0, 0, 0);
                byte[] p2 = buildMvblMcnt(
                    new String[] { "minecraft:torchflower", "minecraft:potted_torchflower", "minecraft:glow_lichen" },
                    new int[] { 10, 4, 9 }, 1, 1, st, false, false, 0, 0, 0);
                rt.loadContentDefs(p1, 0, true);
                rt.loadContentDefs(p2, 0, false);
                McntExtDir.VanillaBlockLightDef[] merged = rt.vanillaBlockLightDefs();
                check(merged.length == 3, "HCR MVBL merged count 3");
                Map<String, Integer> mm = new java.util.HashMap<>();
                for (McntExtDir.VanillaBlockLightDef d : merged) {
                    mm.put(d.blockId(), Integer.valueOf(d.light()));
                }
                check(Integer.valueOf(10).equals(mm.get("minecraft:torchflower")), "HCR MVBL higher wins (6 vs 10)");
                check(Integer.valueOf(12).equals(mm.get("minecraft:potted_torchflower")), "HCR MVBL higher wins (12 vs 4)");
                check(Integer.valueOf(9).equals(mm.get("minecraft:glow_lichen")), "HCR MVBL keeps unique");
                rt.clearContentDefs();
                check(rt.vanillaBlockLightDefs().length == 0, "HCR clearContentDefs clears MVBL");
            } finally {
                rt.shutdown();
                java.nio.file.Files.deleteIfExists(tmp);
            }
        } catch (java.io.IOException ioe) {
            throw new AssertionError(ioe);
        }
    }

    private static byte[] buildMvblV2Mcnt(
        String[] ids, int[] lights, String[] filters, String[] cfgKeys,
        int dirVer, int hdrVer, int hdrStride, boolean sortByHash
    ) {
        int n = ids.length;
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] nOff = new int[n];
        int[] nLen = new int[n];
        int[] fOff = new int[n];
        int[] fLen = new int[n];
        int[] kOff = new int[n];
        int[] kLen = new int[n];
        long[] hashes = new long[n];
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            int[] ns = addStr(pool, ids[i]);
            nOff[i] = ns[0];
            nLen[i] = ns[1];
            if (filters[i] != null && !filters[i].isEmpty()) {
                int[] fs = addStr(pool, filters[i]);
                fOff[i] = fs[0];
                fLen[i] = fs[1];
            }
            if (cfgKeys[i] != null && !cfgKeys[i].isEmpty()) {
                int[] ks = addStr(pool, cfgKeys[i]);
                kOff[i] = ks[0];
                kLen[i] = ks[1];
            }
            hashes[i] = Xxh64.hash(ids[i]);
            order[i] = Integer.valueOf(i);
        }
        if (sortByHash) {
            java.util.Arrays.sort(order, (a, b) -> {
                int c = Long.compareUnsigned(hashes[a.intValue()], hashes[b.intValue()]);
                return c != 0 ? c : Integer.compare(a.intValue(), b.intValue());
            });
        }
        byte[] poolBytes = pool.toByteArray();
        int recStride = McntExtDir.STRIDE_VANILLA_BLOCK_LIGHT_V2;
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mvblOff = align8(poolOff + poolBytes.length);
        int mvblLen = 16 + n * recStride;
        int mextOff = align8(mvblOff + mvblLen);
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);

        bb.putInt(mvblOff, McntExtDir.MVBL_MAGIC);
        bb.putInt(mvblOff + 4, n);
        bb.putInt(mvblOff + 8, hdrStride);
        bb.putInt(mvblOff + 12, hdrVer);
        for (int i = 0; i < n; i++) {
            int s = order[i].intValue();
            int at = mvblOff + 16 + i * recStride;
            bb.putLong(at, hashes[s]);
            bb.putInt(at + 8, nOff[s]);
            bb.putInt(at + 12, nLen[s]);
            raw[at + 16] = (byte) lights[s];
            bb.putInt(at + 24, fOff[s]);
            bb.putInt(at + 28, fLen[s]);
            bb.putInt(at + 32, kOff[s]);
            bb.putInt(at + 36, kLen[s]);
        }
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MVBL_MAGIC);
        bb.putInt(mextOff + 20, mvblOff);
        bb.putInt(mextOff + 24, mvblLen);
        bb.putShort(mextOff + 28, (short) dirVer);
        return raw;
    }

    private static void testMvblV2StateFilterAndCfgKey() {
        int st2 = McntExtDir.STRIDE_VANILLA_BLOCK_LIGHT_V2;
        check(McntExtDir.MVBL_VERSION_V2 == 2 && st2 == 40, "MVBL v2 version/stride");
        check(McntExtDir.VANILLA_BLOCK_LIGHT_MAX_COUNT_V2 == 8192, "MVBL v2 max count 8192");
        check(McntExtDir.VANILLA_BLOCK_LIGHT_MAX_PER_BLOCK == 64, "MVBL v2 max per block 64");

        byte[] ok = buildMvblV2Mcnt(
            new String[] { "minecraft:torchflower_crop", "minecraft:torchflower_crop", "minecraft:torchflower" },
            new int[] { 3, 7, 12 },
            new String[] { "age=0", "age=1", "" },
            new String[] { "gt.crop_young", "gt.crop_grown", "" },
            2, 2, st2, true);
        McntExtDir.Parsed p = McntExtDir.parse(ok);
        check(p.vanillaBlockLights().length == 3, "MVBL v2 count == 3");
        int cropSeen = 0;
        for (McntExtDir.VanillaBlockLightDef d : p.vanillaBlockLights()) {
            if ("minecraft:torchflower_crop".equals(d.blockId())) {
                if (cropSeen == 0) {
                    check(d.light() == 3 && "age=0".equals(d.stateFilter()) && "gt.crop_young".equals(d.cfgKey()),
                        "MVBL v2 crop[0]");
                } else {
                    check(d.light() == 7 && "age=1".equals(d.stateFilter()) && "gt.crop_grown".equals(d.cfgKey()),
                        "MVBL v2 crop[1]");
                }
                check(!d.isPlain(), "MVBL v2 crop !isPlain");
                cropSeen++;
            } else {
                check(d.light() == 12 && d.isPlain(), "MVBL v2 torchflower isPlain");
            }
        }
        check(cropSeen == 2, "MVBL v2 preserved both crop entries in order");

        // Header/version/stride/span rejections.
        checkThrows(() -> McntExtDir.parse(buildMvblV2Mcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, new String[] { "" }, new String[] { "" },
            3, 3, st2, true)), "MVBL v2 rejects ver 3");
        checkThrows(() -> McntExtDir.parse(buildMvblV2Mcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, new String[] { "" }, new String[] { "" },
            2, 1, st2, true)), "MVBL v2 rejects dir 2 hdr 1");
        checkThrows(() -> McntExtDir.parse(buildMvblV2Mcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, new String[] { "" }, new String[] { "" },
            2, 2, 24, true)), "MVBL v2 rejects hdr stride 24");
        checkThrows(() -> McntExtDir.parse(buildMvblV2Mcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, new String[] { "" }, new String[] { "" },
            1, 1, st2, true)), "MVBL v1 rejects stride 40");

        byte[] badSpan = buildMvblV2Mcnt(
            new String[] { "minecraft:torchflower" }, new int[] { 10 }, new String[] { "" }, new String[] { "" },
            2, 2, st2, true);
        int mvOff = Xxh64.le32(badSpan, Xxh64.le32(badSpan, McntExtDir.MCNT_MEXT_DIR_EXT_OFF) + 20);
        ByteBuffer.wrap(badSpan).order(ByteOrder.LITTLE_ENDIAN).putInt(mvOff + 16 + 24, 4);
        checkThrows(() -> McntExtDir.parse(badSpan), "MVBL v2 non-zero filter_off for empty filter");
        ByteBuffer.wrap(badSpan).order(ByteOrder.LITTLE_ENDIAN).putInt(mvOff + 16 + 24, 0);
        ByteBuffer.wrap(badSpan).order(ByteOrder.LITTLE_ENDIAN).putInt(mvOff + 16 + 32, 4);
        checkThrows(() -> McntExtDir.parse(badSpan), "MVBL v2 non-zero cfg_key_off for empty cfg_key");

        // Unsorted block_hash rejected.
        String idA = "minecraft:torchflower";
        String idB = "minecraft:stone";
        String hi = Long.compareUnsigned(Xxh64.hash(idA), Xxh64.hash(idB)) > 0 ? idA : idB;
        String lo = hi.equals(idA) ? idB : idA;
        checkThrows(() -> McntExtDir.parse(buildMvblV2Mcnt(
            new String[] { hi, lo }, new int[] { 1, 2 }, new String[] { "", "" }, new String[] { "", "" },
            2, 2, st2, false)), "MVBL v2 rejects unsorted");

        // Invalid filters.
        for (String bf : new String[] {
            "age", "age=", "=1", "age=1,", ",age=1", "age=1,,lit=true",
            "age=1, lit=true", "[age=1]", "Age=1", "age=True", "age=1=2",
            "age=0,age=1", "age=1-2", "a=" + "x".repeat(255)
        }) {
            check(!McntExtDir.isValidVanillaBlockLightFilter(bf), "MVBL filter invalid: " + bf);
            checkThrows(() -> McntExtDir.parse(buildMvblV2Mcnt(
                new String[] { "minecraft:torchflower_crop" }, new int[] { 3 },
                new String[] { bf }, new String[] { "" }, 2, 2, st2, true)),
                "MVBL v2 rejects filter: " + bf);
        }
        check(McntExtDir.isValidVanillaBlockLightFilter("a=" + "x".repeat(254)), "MVBL filter 256 B ok");

        // Invalid / bare / host-only / secret / reserved / ephemeral cfg_keys (Java host requires scoped).
        for (String bk : new String[] {
            "crop_light_grown", "__secret", "gt.__secret", "marrow.dev", "marrow-server-sync.x",
            "minecraft.x", "c.x", "ui.vanilla_tags_mtag_hex", "ui.flag", "shader.x",
            "agent.x", "runtime.x", "host.x", "game_dir.x", "world_dir.x",
            "clot_path.0", "clot_path0.x", "jei.search", "jei.open_category",
            "gt.api_key", "gt.myPassword", "gt.auth_token", "gt.secret", "gt.world_seed", "gt.seed", "gt.salt", "gt.hash_salt",
            "gt.save_path", "gt.data_dir", "con.x", "gt.has space"
        }) {
            check(!McntExtDir.isValidVanillaBlockLightCfgKey(bk), "MVBL cfg_key invalid: " + bk);
            checkThrows(() -> McntExtDir.parse(buildMvblV2Mcnt(
                new String[] { "minecraft:torchflower" }, new int[] { 10 },
                new String[] { "" }, new String[] { bk }, 2, 2, st2, true)),
                "MVBL v2 rejects cfg_key: " + bk);
        }
        check(McntExtDir.isValidVanillaBlockLightCfgKey("gt.crop_light_grown"), "MVBL cfg_key valid");
        check(McntExtDir.isValidVanillaBlockLightCfgKey("gt.light.seeds_glow"), "MVBL cfg_key sectioned valid");
        check(McntExtDir.isValidVanillaBlockLightCfgKey("gt.seed_light"), "MVBL cfg_key seed_light valid (#1921)");
        check(McntExtDir.isValidVanillaBlockLightCfgKey("gt.salt_lamp"), "MVBL cfg_key salt_lamp valid (#1921)");

        // Per-block cap: 64 + 64 accepted, 65 on one block rejected.
        int cap = McntExtDir.VANILLA_BLOCK_LIGHT_MAX_PER_BLOCK;
        String[] ids128 = new String[cap * 2];
        int[] l128 = new int[cap * 2];
        String[] f128 = new String[cap * 2];
        String[] k128 = new String[cap * 2];
        for (int i = 0; i < cap * 2; i++) {
            ids128[i] = i < cap ? "minecraft:a" : "minecraft:b";
            l128[i] = i & 15;
            f128[i] = "age=" + (i % cap);
            k128[i] = "";
        }
        check(McntExtDir.parse(buildMvblV2Mcnt(ids128, l128, f128, k128, 2, 2, st2, true))
            .vanillaBlockLights().length == cap * 2, "MVBL v2 64+64 accepted");
        String[] ids65 = new String[cap + 1];
        int[] l65 = new int[cap + 1];
        String[] f65 = new String[cap + 1];
        String[] k65 = new String[cap + 1];
        for (int i = 0; i <= cap; i++) {
            ids65[i] = "minecraft:a";
            l65[i] = 1;
            f65[i] = "age=" + i;
            k65[i] = "";
        }
        checkThrows(() -> McntExtDir.parse(buildMvblV2Mcnt(ids65, l65, f65, k65, 2, 2, st2, true)),
            "MVBL v2 65 on one block rejected");

        // Distinct block cap: 1024 distinct + 1 extra state on b_0 (1025 total) accepted; 1025 distinct rejected.
        int dCap = McntExtDir.VANILLA_BLOCK_LIGHT_MAX_COUNT;
        String[] dIds = new String[dCap + 1];
        int[] dL = new int[dCap + 1];
        String[] dF = new String[dCap + 1];
        String[] dK = new String[dCap + 1];
        for (int i = 0; i < dCap; i++) {
            dIds[i] = "minecraft:b_" + i;
            dL[i] = 1;
            dF[i] = "";
            dK[i] = "";
        }
        dIds[dCap] = "minecraft:b_0";
        dL[dCap] = 7;
        dF[dCap] = "age=1";
        dK[dCap] = "";
        check(McntExtDir.parse(buildMvblV2Mcnt(dIds, dL, dF, dK, 2, 2, st2, true))
            .vanillaBlockLights().length == dCap + 1, "MVBL v2 1024 distinct / 1025 total accepted");
        dIds[dCap] = "minecraft:b_overflow";
        checkThrows(() -> McntExtDir.parse(buildMvblV2Mcnt(dIds, dL, dF, dK, 2, 2, st2, true)),
            "MVBL v2 1025 distinct rejected");

        // HostCoreRuntime preserves v2 multi-entry order and appends v2 onto v1.
        try {
            java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("marrow-mvbl2-hcr-");
            HostCoreRuntime rt = new HostCoreRuntime(
                new FfmNativeBackend(), tmp, HostAbi.MC_26_4_1, true, false, false);
            try {
                byte[] v1 = buildMvblMcnt(
                    new String[] { "minecraft:torchflower_crop" }, new int[] { 2 },
                    1, 1, McntExtDir.STRIDE_VANILLA_BLOCK_LIGHT, false, false, 0, 0, 0);
                rt.loadContentDefs(v1, 0, true);
                rt.loadContentDefs(ok, 0, false);
                McntExtDir.VanillaBlockLightDef[] merged = rt.vanillaBlockLightDefs();
                check(merged.length == 4, "HCR MVBL v1+v2 merged count == 4");
                int[] cropLights = new int[3];
                int ci = 0;
                for (McntExtDir.VanillaBlockLightDef d : merged) {
                    if ("minecraft:torchflower_crop".equals(d.blockId())) {
                        cropLights[ci++] = d.light();
                    }
                }
                check(ci == 3 && cropLights[0] == 2 && cropLights[1] == 3 && cropLights[2] == 7,
                    "HCR MVBL v1+v2 preserves order [2, 3, 7]");
            } finally {
                rt.shutdown();
                java.nio.file.Files.deleteIfExists(tmp);
            }
        } catch (java.io.IOException ioe) {
            throw new AssertionError(ioe);
        }
    }

    private static byte[] buildMbsoMcnt(
        long[] hashes,
        String[] opens,
        String[] closes,
        int dirVer,
        int hdrVer,
        int hdrStride,
        boolean swapFirstTwo
    ) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int n = hashes.length;
        int[][] oSpans = new int[n][];
        int[][] cSpans = new int[n][];
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            oSpans[i] = opens[i].isEmpty() ? new int[] { 0, 0 } : addStr(pool, opens[i]);
            cSpans[i] = closes[i].isEmpty() ? new int[] { 0, 0 } : addStr(pool, closes[i]);
            order[i] = Integer.valueOf(i);
        }
        Arrays.sort(order, (a, b) -> Long.compareUnsigned(hashes[a.intValue()], hashes[b.intValue()]));
        if (swapFirstTwo && n >= 2) {
            Integer tmp = order[0];
            order[0] = order[1];
            order[1] = tmp;
        }
        byte[] poolBytes = pool.toByteArray();
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mbsoOff = align8(poolOff + poolBytes.length);
        int mbsoLen = 16 + n * McntExtDir.STRIDE_BLOCK_OPEN_SOUNDS;
        int mextOff = align8(mbsoOff + mbsoLen);
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;

        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);

        bb.putInt(mbsoOff, McntExtDir.MBSO_MAGIC);
        bb.putInt(mbsoOff + 4, n);
        bb.putInt(mbsoOff + 8, hdrStride);
        bb.putInt(mbsoOff + 12, hdrVer);
        for (int i = 0; i < n; i++) {
            int src = order[i].intValue();
            int at = mbsoOff + 16 + i * McntExtDir.STRIDE_BLOCK_OPEN_SOUNDS;
            bb.putLong(at, hashes[src]);
            bb.putInt(at + 8, oSpans[src][0]);
            bb.putInt(at + 12, oSpans[src][1]);
            bb.putInt(at + 16, cSpans[src][0]);
            bb.putInt(at + 20, cSpans[src][1]);
        }

        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 8, 0);
        bb.putInt(mextOff + 12, 0);
        bb.putInt(mextOff + 16, McntExtDir.MBSO_MAGIC);
        bb.putInt(mextOff + 20, mbsoOff);
        bb.putInt(mextOff + 24, mbsoLen);
        bb.putShort(mextOff + 28, (short) dirVer);
        bb.putShort(mextOff + 30, (short) 0);
        return raw;
    }

    private static void testMbsoBlockOpenSounds() {
        check(McntExtDir.MBSO_MAGIC == 0x4F53_424D, "MBSO magic");
        check(McntExtDir.STRIDE_BLOCK_OPEN_SOUNDS == 24, "MBSO stride 24");
        check(McntExtDir.BLOCK_OPEN_SOUNDS_MAX_COUNT == 8192, "MBSO max count 8192");

        // Strict resource ID parity with Blood content.is_strict_resource_id.
        check(McntExtDir.isValidBlockOpenSoundId("minecraft:block.wooden_door.open"), "MBSO valid vanilla dotted");
        check(McntExtDir.isValidBlockOpenSoundId("mcwdoors:door/shoji_open-1"), "MBSO valid mod slashed");
        check(McntExtDir.isValidBlockOpenSoundId("a:b"), "MBSO valid min 3 bytes");
        check(McntExtDir.isValidBlockOpenSoundId("a.b:c.d"), "MBSO valid inner dots");
        check(McntExtDir.isValidBlockOpenSoundId("a".repeat(64) + ":" + "b".repeat(191)), "MBSO valid max 64+1+191=256");
        check(!McntExtDir.isValidBlockOpenSoundId(null), "MBSO rejects null");
        check(!McntExtDir.isValidBlockOpenSoundId(""), "MBSO rejects empty");
        check(!McntExtDir.isValidBlockOpenSoundId("wooden_door"), "MBSO rejects missing colon");
        check(!McntExtDir.isValidBlockOpenSoundId(":open"), "MBSO rejects empty ns");
        check(!McntExtDir.isValidBlockOpenSoundId("ember:"), "MBSO rejects empty path");
        check(!McntExtDir.isValidBlockOpenSoundId("ember:a:b"), "MBSO rejects second colon");
        check(!McntExtDir.isValidBlockOpenSoundId("Ember:open"), "MBSO rejects uppercase ns");
        check(!McntExtDir.isValidBlockOpenSoundId("ember:Open"), "MBSO rejects uppercase path");
        check(!McntExtDir.isValidBlockOpenSoundId("ember:open sound"), "MBSO rejects space");
        check(!McntExtDir.isValidBlockOpenSoundId("ember:open\n"), "MBSO rejects control char");
        check(!McntExtDir.isValidBlockOpenSoundId(".ember:open"), "MBSO rejects leading dot in ns");
        check(!McntExtDir.isValidBlockOpenSoundId("ember.:open"), "MBSO rejects trailing dot in ns");
        check(!McntExtDir.isValidBlockOpenSoundId("em..ber:open"), "MBSO rejects dotdot in ns");
        check(!McntExtDir.isValidBlockOpenSoundId("ember:/open"), "MBSO rejects leading slash");
        check(!McntExtDir.isValidBlockOpenSoundId("ember:open/"), "MBSO rejects trailing slash");
        check(!McntExtDir.isValidBlockOpenSoundId("ember:a//b"), "MBSO rejects empty path segment");
        check(!McntExtDir.isValidBlockOpenSoundId("ember:."), "MBSO rejects lone dot path");
        check(!McntExtDir.isValidBlockOpenSoundId("ember:a/./b"), "MBSO rejects dot segment");
        check(!McntExtDir.isValidBlockOpenSoundId("ember:../evil"), "MBSO rejects traversal");
        check(!McntExtDir.isValidBlockOpenSoundId("ember:a..b"), "MBSO rejects dotdot in path");
        check(!McntExtDir.isValidBlockOpenSoundId("a".repeat(65) + ":b"), "MBSO rejects 65-byte ns");
        check(!McntExtDir.isValidBlockOpenSoundId("a:" + "b".repeat(192)), "MBSO rejects 192-byte path");
        check(!McntExtDir.isValidBlockOpenSoundId("a".repeat(64) + ":" + "b".repeat(192)), "MBSO rejects 257-byte id");

        int st = McntExtDir.STRIDE_BLOCK_OPEN_SOUNDS;
        long hDoor = Xxh64.hash("ember:paper_door");
        long hTd = Xxh64.hash("ember:stone_trapdoor");
        long hGate = Xxh64.hash("ember:garden_gate");
        byte[] ok = buildMbsoMcnt(
            new long[] { hDoor, hTd, hGate },
            new String[] { "ember:shoji_open", "minecraft:block.wooden_trapdoor.open", "" },
            new String[] { "ember:shoji_close", "", "minecraft:block.cherry_wood_fence_gate.close" },
            1, 1, st, false);
        McntExtDir.Parsed parsed = McntExtDir.parse(ok);
        check(parsed.blockOpenSounds().length == 3, "MBSO parsed 3 records");
        Map<Long, McntExtDir.BlockOpenSoundsDef> got = new java.util.HashMap<>();
        long prev = 0L;
        for (int i = 0; i < parsed.blockOpenSounds().length; i++) {
            McntExtDir.BlockOpenSoundsDef d = parsed.blockOpenSounds()[i];
            if (i > 0) {
                check(Long.compareUnsigned(d.blockHash(), prev) > 0, "MBSO strictly ascending hash");
            }
            prev = d.blockHash();
            got.put(Long.valueOf(d.blockHash()), d);
        }
        check("ember:shoji_open".equals(got.get(Long.valueOf(hDoor)).openSound())
            && "ember:shoji_close".equals(got.get(Long.valueOf(hDoor)).closeSound()), "MBSO door both");
        check("minecraft:block.wooden_trapdoor.open".equals(got.get(Long.valueOf(hTd)).openSound())
            && got.get(Long.valueOf(hTd)).closeSound().isEmpty(), "MBSO trapdoor open-only");
        check(got.get(Long.valueOf(hGate)).openSound().isEmpty()
            && "minecraft:block.cherry_wood_fence_gate.close".equals(got.get(Long.valueOf(hGate)).closeSound()),
            "MBSO gate close-only");

        // Fail-closed wire validation.
        checkThrows(() -> McntExtDir.parse(buildMbsoMcnt(
            new long[] { hDoor }, new String[] { "" }, new String[] { "" }, 1, 1, st, false)),
            "MBSO rejects both empty");
        checkThrows(() -> McntExtDir.parse(buildMbsoMcnt(
            new long[] { 0L }, new String[] { "ember:open" }, new String[] { "" }, 1, 1, st, false)),
            "MBSO rejects zero block_hash");
        checkThrows(() -> McntExtDir.parse(buildMbsoMcnt(
            new long[] { hDoor }, new String[] { "ember:Bad" }, new String[] { "" }, 1, 1, st, false)),
            "MBSO rejects invalid open ID");
        checkThrows(() -> McntExtDir.parse(buildMbsoMcnt(
            new long[] { hDoor }, new String[] { "" }, new String[] { "ember:../bad" }, 1, 1, st, false)),
            "MBSO rejects invalid close ID");
        checkThrows(() -> McntExtDir.parse(buildMbsoMcnt(
            new long[] { hDoor }, new String[] { "a:" + "b".repeat(192) }, new String[] { "" }, 1, 1, st, false)),
            "MBSO rejects 192-byte path on wire");
        checkThrows(() -> McntExtDir.parse(buildMbsoMcnt(
            new long[] { hDoor }, new String[] { "ember:open" }, new String[] { "" }, 2, 2, st, false)),
            "MBSO rejects dir version 2");
        checkThrows(() -> McntExtDir.parse(buildMbsoMcnt(
            new long[] { hDoor }, new String[] { "ember:open" }, new String[] { "" }, 1, 2, st, false)),
            "MBSO rejects header version 2");
        checkThrows(() -> McntExtDir.parse(buildMbsoMcnt(
            new long[] { hDoor }, new String[] { "ember:open" }, new String[] { "" }, 1, 1, 16, false)),
            "MBSO rejects bad stride");
        checkThrows(() -> McntExtDir.parse(buildMbsoMcnt(
            new long[] { hDoor, hTd }, new String[] { "ember:a", "ember:b" }, new String[] { "", "" }, 1, 1, st, true)),
            "MBSO rejects unsorted");
        checkThrows(() -> McntExtDir.parse(buildMbsoMcnt(
            new long[] { hDoor, hDoor }, new String[] { "ember:a", "ember:b" }, new String[] { "", "" }, 1, 1, st, false)),
            "MBSO rejects duplicate");

        // Non-zero offset on empty open/close slot and out-of-bounds pool span rejected.
        byte[] badCloseOff = buildMbsoMcnt(
            new long[] { hDoor }, new String[] { "ember:open" }, new String[] { "" }, 1, 1, st, false);
        int mextOff = Xxh64.le32(badCloseOff, McntExtDir.MCNT_MEXT_DIR_EXT_OFF);
        int mbsoOff = Xxh64.le32(badCloseOff, mextOff + 20);
        ByteBuffer.wrap(badCloseOff).order(ByteOrder.LITTLE_ENDIAN).putInt(mbsoOff + 16 + 16, 1);
        checkThrows(() -> McntExtDir.parse(badCloseOff), "MBSO rejects non-zero close_off for empty close");

        byte[] badOpenOff = buildMbsoMcnt(
            new long[] { hDoor }, new String[] { "" }, new String[] { "ember:close" }, 1, 1, st, false);
        int mextOff2 = Xxh64.le32(badOpenOff, McntExtDir.MCNT_MEXT_DIR_EXT_OFF);
        int mbsoOff2 = Xxh64.le32(badOpenOff, mextOff2 + 20);
        ByteBuffer.wrap(badOpenOff).order(ByteOrder.LITTLE_ENDIAN).putInt(mbsoOff2 + 16 + 8, 1);
        checkThrows(() -> McntExtDir.parse(badOpenOff), "MBSO rejects non-zero open_off for empty open");

        byte[] badSpan = buildMbsoMcnt(
            new long[] { hDoor }, new String[] { "ember:open" }, new String[] { "" }, 1, 1, st, false);
        int mextOff3 = Xxh64.le32(badSpan, McntExtDir.MCNT_MEXT_DIR_EXT_OFF);
        int mbsoOff3 = Xxh64.le32(badSpan, mextOff3 + 20);
        ByteBuffer.wrap(badSpan).order(ByteOrder.LITTLE_ENDIAN).putInt(mbsoOff3 + 16 + 8, 999);
        checkThrows(() -> McntExtDir.parse(badSpan), "MBSO rejects out-of-bounds pool offset");

        // Count > 8192 rejected.
        int over = McntExtDir.BLOCK_OPEN_SOUNDS_MAX_COUNT + 1;
        long[] overH = new long[over];
        String[] overO = new String[over];
        String[] overC = new String[over];
        for (int i = 0; i < over; i++) {
            overH[i] = i + 1L;
            overO[i] = "a:b";
            overC[i] = "";
        }
        checkThrows(() -> McntExtDir.parse(buildMbsoMcnt(overH, overO, overC, 1, 1, st, false)),
            "MBSO rejects count > 8192");

        // HostCoreRuntime loads, merges keep-first, replaces on replace=true, and clears cleanly.
        try {
            java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("marrow-mbso-hcr-");
            HostCoreRuntime rt = new HostCoreRuntime(
                new FfmNativeBackend(), tmp, HostAbi.MC_26_4_1, true, false, false);
            try {
                byte[] p1 = buildMbsoMcnt(
                    new long[] { hDoor }, new String[] { "ember:first_open" }, new String[] { "ember:first_close" },
                    1, 1, st, false);
                byte[] p2 = buildMbsoMcnt(
                    new long[] { hDoor, hTd },
                    new String[] { "ember:second_open", "ember:td_open" },
                    new String[] { "ember:second_close", "" },
                    1, 1, st, false);
                rt.loadContentDefs(p1, 0, true);
                rt.loadContentDefs(p2, 0, false);
                McntExtDir.BlockOpenSoundsDef d1 = rt.blockOpenSounds(hDoor);
                McntExtDir.BlockOpenSoundsDef d2 = rt.blockOpenSounds(hTd);
                check(d1 != null && "ember:first_open".equals(d1.openSound())
                    && "ember:first_close".equals(d1.closeSound()), "HCR MBSO keep-first on duplicate");
                check(d2 != null && "ember:td_open".equals(d2.openSound()) && d2.closeSound().isEmpty(),
                    "HCR MBSO merges new block");
                check(rt.blockOpenSounds(hGate) == null, "HCR MBSO absent returns null");
                rt.loadContentDefs(p2, 0, true);
                check("ember:second_open".equals(rt.blockOpenSounds(hDoor).openSound()),
                    "HCR MBSO replace=true swaps override");
                rt.clearContentDefs();
                check(rt.blockOpenSounds(hDoor) == null && rt.blockOpenSounds(hTd) == null,
                    "HCR clearContentDefs clears MBSO");
            } finally {
                rt.shutdown();
                java.nio.file.Files.deleteIfExists(tmp);
            }
        } catch (java.io.IOException ioe) {
            throw new AssertionError(ioe);
        }
    }

    private static byte[] buildMbciMcnt(
        long[] hashes,
        String[] props,
        int[] indices,
        String[] items,
        int dirVer,
        int hdrVer,
        int hdrStride,
        boolean swapFirstTwo
    ) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int n = hashes.length;
        int[][] pSpans = new int[n][];
        int[][] iSpans = new int[n][];
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            pSpans[i] = props[i].isEmpty() ? new int[] { 0, 0 } : addStr(pool, props[i]);
            iSpans[i] = items[i].isEmpty() ? new int[] { 0, 0 } : addStr(pool, items[i]);
            order[i] = Integer.valueOf(i);
        }
        Arrays.sort(order, (a, b) -> {
            int c = Long.compareUnsigned(hashes[a.intValue()], hashes[b.intValue()]);
            return c != 0 ? c : Integer.compare(indices[a.intValue()], indices[b.intValue()]);
        });
        if (swapFirstTwo && n >= 2) {
            Integer tmp = order[0];
            order[0] = order[1];
            order[1] = tmp;
        }
        byte[] poolBytes = pool.toByteArray();
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mbciOff = align8(poolOff + poolBytes.length);
        int mbciLen = 16 + n * McntExtDir.STRIDE_BLOCK_CLONE_ITEM;
        int mextOff = align8(mbciOff + mbciLen);
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;

        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);

        bb.putInt(mbciOff, McntExtDir.MBCI_MAGIC);
        bb.putInt(mbciOff + 4, n);
        bb.putInt(mbciOff + 8, hdrStride);
        bb.putInt(mbciOff + 12, hdrVer);
        for (int i = 0; i < n; i++) {
            int src = order[i].intValue();
            int at = mbciOff + 16 + i * McntExtDir.STRIDE_BLOCK_CLONE_ITEM;
            bb.putLong(at, hashes[src]);
            bb.putInt(at + 8, pSpans[src][0]);
            bb.putInt(at + 12, pSpans[src][1]);
            bb.putInt(at + 16, iSpans[src][0]);
            bb.putInt(at + 20, iSpans[src][1]);
            bb.putShort(at + 24, (short) indices[src]);
            bb.putShort(at + 26, (short) 0);
            bb.putInt(at + 28, 0);
        }

        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 8, 0);
        bb.putInt(mextOff + 12, 0);
        bb.putInt(mextOff + 16, McntExtDir.MBCI_MAGIC);
        bb.putInt(mextOff + 20, mbciOff);
        bb.putInt(mextOff + 24, mbciLen);
        bb.putShort(mextOff + 28, (short) dirVer);
        bb.putShort(mextOff + 30, (short) 0);
        return raw;
    }

    private static void testMbciBlockCloneItems() {
        int st = McntExtDir.STRIDE_BLOCK_CLONE_ITEM;
        check(McntExtDir.MBCI_MAGIC == 0x4943_424D && McntExtDir.MBCI_VERSION == 1 && st == 32
            && McntExtDir.BLOCK_CLONE_ITEMS_MAX_COUNT == 8192
            && McntExtDir.BLOCK_CLONE_ITEMS_MAX_PER_BLOCK == 256
            && McntExtDir.BLOCK_CLONE_ITEMS_MAX_PROP_BYTES == 64
            && McntExtDir.BLOCK_CLONE_ITEMS_MAX_ID_BYTES == 256, "MBCI constants");
        check(McntExtDir.isValidBlockClonePropName("flower_0")
            && !McntExtDir.isValidBlockClonePropName("")
            && !McntExtDir.isValidBlockClonePropName("Flower")
            && !McntExtDir.isValidBlockClonePropName("a-b")
            && !McntExtDir.isValidBlockClonePropName("a".repeat(65)), "MBCI prop name validation");
        check(McntExtDir.isValidBlockCloneItemId("minecraft:rose_bush")
            && !McntExtDir.isValidBlockCloneItemId("minecraft:air")
            && !McntExtDir.isValidBlockCloneItemId("minecraft:Bad")
            && !McntExtDir.isValidBlockCloneItemId("a:../b"), "MBCI item ID validation");

        long hPot = Xxh64.hash("beautify:hanging_pot");
        long hLat = Xxh64.hash("beautify:lattice");
        byte[] ok = buildMbciMcnt(
            new long[] { hPot, hPot, hLat },
            new String[] { "flower", "flower", "filled" },
            new int[] { 1, 255, 1 },
            new String[] { "minecraft:rose_bush", "minecraft:peony", "minecraft:vine" },
            1, 1, st, false);
        McntExtDir.Parsed parsed = McntExtDir.parse(ok);
        check(parsed.blockCloneItems().length == 3, "MBCI valid parse count == 3");

        // Fail-closed rejections.
        checkThrows(() -> McntExtDir.parse(buildMbciMcnt(
            new long[] { hPot }, new String[] { "flower" }, new int[] { 0 }, new String[] { "minecraft:poppy" },
            2, 1, st, false)), "MBCI bad dirVer");
        checkThrows(() -> McntExtDir.parse(buildMbciMcnt(
            new long[] { hPot }, new String[] { "flower" }, new int[] { 0 }, new String[] { "minecraft:poppy" },
            1, 2, st, false)), "MBCI bad hdrVer");
        checkThrows(() -> McntExtDir.parse(buildMbciMcnt(
            new long[] { hPot }, new String[] { "flower" }, new int[] { 0 }, new String[] { "minecraft:poppy" },
            1, 1, 24, false)), "MBCI bad stride");
        checkThrows(() -> McntExtDir.parse(buildMbciMcnt(
            new long[] { 0L }, new String[] { "flower" }, new int[] { 0 }, new String[] { "minecraft:poppy" },
            1, 1, st, false)), "MBCI zero hash");
        checkThrows(() -> McntExtDir.parse(buildMbciMcnt(
            new long[] { hPot, hPot }, new String[] { "flower", "flower" }, new int[] { 1, 1 },
            new String[] { "minecraft:poppy", "minecraft:fern" }, 1, 1, st, false)), "MBCI dup index");
        checkThrows(() -> McntExtDir.parse(buildMbciMcnt(
            new long[] { hPot, hPot }, new String[] { "flower", "flower" }, new int[] { 1, 2 },
            new String[] { "minecraft:poppy", "minecraft:fern" }, 1, 1, st, true)), "MBCI unsorted index");
        checkThrows(() -> McntExtDir.parse(buildMbciMcnt(
            new long[] { hPot, hLat }, new String[] { "flower", "filled" }, new int[] { 0, 0 },
            new String[] { "minecraft:poppy", "minecraft:vine" }, 1, 1, st, true)), "MBCI unsorted hash");
        checkThrows(() -> McntExtDir.parse(buildMbciMcnt(
            new long[] { hPot, hPot }, new String[] { "flower", "stage" }, new int[] { 1, 2 },
            new String[] { "minecraft:poppy", "minecraft:fern" }, 1, 1, st, false)), "MBCI conflicting prop");
        checkThrows(() -> McntExtDir.parse(buildMbciMcnt(
            new long[] { hPot }, new String[] { "flower" }, new int[] { 256 },
            new String[] { "minecraft:poppy" }, 1, 1, st, false)), "MBCI valueIndex 256");
        checkThrows(() -> McntExtDir.parse(buildMbciMcnt(
            new long[] { hPot }, new String[] { "flower" }, new int[] { 0 },
            new String[] { "minecraft:air" }, 1, 1, st, false)), "MBCI minecraft:air");
        checkThrows(() -> McntExtDir.parse(buildMbciMcnt(
            new long[] { hPot }, new String[] { "Bad" }, new int[] { 0 },
            new String[] { "minecraft:poppy" }, 1, 1, st, false)), "MBCI bad prop");
        checkThrows(() -> McntExtDir.parse(buildMbciMcnt(
            new long[] { hPot }, new String[] { "flower" }, new int[] { 0 },
            new String[] { "a:../b" }, 1, 1, st, false)), "MBCI traversal item");

        int rec0 = parsed.entries().get(Integer.valueOf(McntExtDir.MBCI_MAGIC)).offset() + 16;
        byte[] badFl = ok.clone();
        ByteBuffer.wrap(badFl).order(ByteOrder.LITTLE_ENDIAN).putShort(rec0 + 26, (short) 1);
        checkThrows(() -> McntExtDir.parse(badFl), "MBCI non-zero flags");
        byte[] badRsv = ok.clone();
        ByteBuffer.wrap(badRsv).order(ByteOrder.LITTLE_ENDIAN).putInt(rec0 + 28, 1);
        checkThrows(() -> McntExtDir.parse(badRsv), "MBCI non-zero reserved");
        byte[] badSpan = ok.clone();
        ByteBuffer.wrap(badSpan).order(ByteOrder.LITTLE_ENDIAN).putInt(rec0 + 16, 0x7FFF_FFFF);
        checkThrows(() -> McntExtDir.parse(badSpan), "MBCI OOB pool offset");

        int over = McntExtDir.BLOCK_CLONE_ITEMS_MAX_COUNT + 1;
        long[] overH = new long[over];
        String[] overP = new String[over];
        int[] overI = new int[over];
        String[] overIt = new String[over];
        for (int i = 0; i < over; i++) {
            overH[i] = i + 1L;
            overP[i] = "p";
            overI[i] = 0;
            overIt[i] = "a:b";
        }
        checkThrows(() -> McntExtDir.parse(buildMbciMcnt(overH, overP, overI, overIt, 1, 1, st, false)),
            "MBCI rejects count > 8192");

        // HostCoreRuntime merge (keep-first whole-group), replace, and clear.
        try {
            java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("marrow-mbci-test-");
            HostCoreRuntime rt = new HostCoreRuntime(NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            try {
                byte[] p1 = buildMbciMcnt(
                    new long[] { hPot, hPot }, new String[] { "flower", "flower" }, new int[] { 1, 3 },
                    new String[] { "minecraft:rose_bush", "minecraft:peony" }, 1, 1, st, false);
                byte[] p2 = buildMbciMcnt(
                    new long[] { hPot, hLat }, new String[] { "other", "filled" }, new int[] { 0, 1 },
                    new String[] { "minecraft:cactus", "minecraft:vine" }, 1, 1, st, false);
                rt.loadContentDefs(p1, 0, true);
                rt.loadContentDefs(p2, 0, false);
                List<McntExtDir.BlockCloneItemDef> gPot = rt.blockCloneItems(hPot);
                check(gPot.size() == 2 && "flower".equals(gPot.get(0).propName())
                    && gPot.get(0).valueIndex() == 1 && "minecraft:rose_bush".equals(gPot.get(0).itemId())
                    && gPot.get(1).valueIndex() == 3, "HCR MBCI keep-first preserves whole slot-0 group");
                check(rt.blockCloneItems(hLat).size() == 1
                    && "minecraft:vine".equals(rt.blockCloneItems(hLat).get(0).itemId()), "HCR MBCI merges new block");
                check(rt.blockCloneItems(Xxh64.hash("beautify:none")).isEmpty(), "HCR MBCI absent returns empty");
                rt.loadContentDefs(p2, 0, true);
                check(rt.blockCloneItems(hPot).size() == 1
                    && "minecraft:cactus".equals(rt.blockCloneItems(hPot).get(0).itemId()), "HCR MBCI replace=true swaps");
                rt.clearContentDefs();
                check(rt.blockCloneItems(hPot).isEmpty() && rt.blockCloneItems(hLat).isEmpty(), "HCR clearContentDefs clears MBCI");
            } finally {
                rt.shutdown();
                java.nio.file.Files.deleteIfExists(tmp);
            }
        } catch (java.io.IOException ioe) {
            throw new AssertionError(ioe);
        }
    }

    private static byte[] buildMbefMcnt(
        long[] hashes,
        String[] ids,
        int[] levels,
        int dirVer,
        int hdrVer,
        int hdrStride,
        boolean swapFirstTwo
    ) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int n = hashes.length;
        int[][] spans = new int[n][];
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            spans[i] = ids[i].isEmpty() ? new int[] { 0, 0 } : addStr(pool, ids[i]);
            order[i] = Integer.valueOf(i);
        }
        Arrays.sort(order, (a, b) -> Long.compareUnsigned(hashes[a.intValue()], hashes[b.intValue()]));
        if (swapFirstTwo && n >= 2) {
            Integer tmp = order[0];
            order[0] = order[1];
            order[1] = tmp;
        }
        byte[] poolBytes = pool.toByteArray();
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mbefOff = align8(poolOff + poolBytes.length);
        int mbefLen = 16 + n * McntExtDir.STRIDE_BEACON_EFFECT;
        int mextOff = align8(mbefOff + mbefLen);
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;

        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);

        bb.putInt(mbefOff, McntExtDir.MBEF_MAGIC);
        bb.putInt(mbefOff + 4, n);
        bb.putInt(mbefOff + 8, hdrStride);
        bb.putInt(mbefOff + 12, hdrVer);
        for (int i = 0; i < n; i++) {
            int src = order[i].intValue();
            int at = mbefOff + 16 + i * McntExtDir.STRIDE_BEACON_EFFECT;
            bb.putLong(at, hashes[src]);
            bb.putInt(at + 8, spans[src][0]);
            bb.putInt(at + 12, spans[src][1]);
            bb.put(at + 16, (byte) levels[src]);
            bb.put(at + 17, (byte) 0);
            bb.putShort(at + 18, (short) 0);
            bb.putInt(at + 20, 0);
        }

        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MBEF_MAGIC);
        bb.putInt(mextOff + 20, mbefOff);
        bb.putInt(mextOff + 24, mbefLen);
        bb.putShort(mextOff + 28, (short) dirVer);
        bb.putShort(mextOff + 30, (short) 0);
        return raw;
    }

    private static byte[] buildMplsMcnt(String[] plants, String[] soils, int[] flags) {
        int n = plants.length;
        byte[][] pb = new byte[n][];
        byte[][] sb = new byte[n][];
        int poolLen = 0;
        for (int i = 0; i < n; i++) {
            pb[i] = plants[i].getBytes(StandardCharsets.UTF_8);
            sb[i] = soils[i].getBytes(StandardCharsets.UTF_8);
            poolLen += pb[i].length + sb[i].length;
        }
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int off = align8(poolOff + poolLen);
        int len = 16 + n * McntExtDir.STRIDE_PLANT_SUPPORT;
        int mextOff = align8(off + len);
        int total = mextOff + 32;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC); bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR); bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total); bb.putInt(24, poolOff); bb.putInt(28, poolLen);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        bb.putInt(off, McntExtDir.MPLS_MAGIC); bb.putInt(off + 4, n);
        bb.putInt(off + 8, McntExtDir.STRIDE_PLANT_SUPPORT); bb.putInt(off + 12, McntExtDir.MPLS_VERSION);
        int cur = 0;
        for (int i = 0; i < n; i++) {
            int pOff = cur;
            System.arraycopy(pb[i], 0, raw, poolOff + cur, pb[i].length);
            cur += pb[i].length;
            int sOff = cur;
            System.arraycopy(sb[i], 0, raw, poolOff + cur, sb[i].length);
            cur += sb[i].length;
            int r = off + 16 + i * McntExtDir.STRIDE_PLANT_SUPPORT;
            bb.putLong(r, Xxh64.hash(plants[i]));
            bb.putLong(r + 8, Xxh64.hash(soils[i]));
            bb.putInt(r + 16, pOff);
            bb.putShort(r + 20, (short) pb[i].length);
            bb.putShort(r + 22, (short) sb[i].length);
            bb.putInt(r + 24, sOff);
            raw[r + 28] = (byte) flags[i];
        }
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC); bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MPLS_MAGIC); bb.putInt(mextOff + 20, off);
        bb.putInt(mextOff + 24, len); bb.putShort(mextOff + 28, (short) 1);
        return raw;
    }


    private static byte[] buildMdciMidcMcnt(
        String[] ids, int[] mins, int[] maxs,
        long[] defItems, long[] defComps, int[] defVals
    ) {
        int nc = ids.length;
        byte[][] ib = new byte[nc][];
        int poolLen = 0;
        for (int i = 0; i < nc; i++) {
            ib[i] = ids[i].getBytes(StandardCharsets.UTF_8);
            poolLen += ib[i].length;
        }
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int midcOff = align8(poolOff + poolLen);
        int nd = defItems.length;
        int midcLen = nd > 0 ? 16 + nd * McntExtDir.STRIDE_ITEM_INT_COMP_DEFAULT : 0;
        int mdciOff = align8(midcOff + midcLen);
        int mdciLen = nc > 0 ? 16 + nc * McntExtDir.STRIDE_INT_COMPONENT : 0;
        int mextOff = align8(mdciOff + mdciLen);
        int nEntries = (nd > 0 ? 1 : 0) + (nc > 0 ? 1 : 0);
        int total = mextOff + 16 + nEntries * 16;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC); bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR); bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total); bb.putInt(24, poolOff); bb.putInt(28, poolLen);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        if (nd > 0) {
            bb.putInt(midcOff, McntExtDir.MIDC_MAGIC); bb.putInt(midcOff + 4, nd);
            bb.putInt(midcOff + 8, McntExtDir.STRIDE_ITEM_INT_COMP_DEFAULT); bb.putInt(midcOff + 12, McntExtDir.MIDC_VERSION);
            for (int i = 0; i < nd; i++) {
                int r = midcOff + 16 + i * McntExtDir.STRIDE_ITEM_INT_COMP_DEFAULT;
                bb.putLong(r, defItems[i]);
                bb.putLong(r + 8, defComps[i]);
                bb.putInt(r + 16, defVals[i]);
            }
        }
        int cur = 0;
        if (nc > 0) {
            bb.putInt(mdciOff, McntExtDir.MDCI_MAGIC); bb.putInt(mdciOff + 4, nc);
            bb.putInt(mdciOff + 8, McntExtDir.STRIDE_INT_COMPONENT); bb.putInt(mdciOff + 12, McntExtDir.MDCI_VERSION);
            for (int i = 0; i < nc; i++) {
                int pOff = cur;
                System.arraycopy(ib[i], 0, raw, poolOff + cur, ib[i].length);
                cur += ib[i].length;
                int r = mdciOff + 16 + i * McntExtDir.STRIDE_INT_COMPONENT;
                bb.putLong(r, Xxh64.hash(ids[i]));
                bb.putInt(r + 8, pOff);
                bb.putInt(r + 12, ib[i].length);
                bb.putInt(r + 16, mins[i]);
                bb.putInt(r + 20, maxs[i]);
            }
        }
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC); bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) nEntries);
        // MIDC (0x4344494D) < MDCI (0x4943444D) strictly ascending by tag_magic.
        int eo = mextOff + 16;
        if (nd > 0) {
            bb.putInt(eo, McntExtDir.MIDC_MAGIC); bb.putInt(eo + 4, midcOff);
            bb.putInt(eo + 8, midcLen); bb.putShort(eo + 12, (short) 1);
            eo += 16;
        }
        if (nc > 0) {
            bb.putInt(eo, McntExtDir.MDCI_MAGIC); bb.putInt(eo + 4, mdciOff);
            bb.putInt(eo + 8, mdciLen); bb.putShort(eo + 12, (short) 1);
        }
        return raw;
    }


    private static byte[] buildMbsaMcnt(long[] blocks, long[] sources, long[] reserved) {
        int n = blocks.length;
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mbsaOff = align8(poolOff);
        int mbsaLen = 16 + n * McntExtDir.STRIDE_BLOCK_SHAPE_ALIAS;
        int mextOff = align8(mbsaOff + mbsaLen);
        int total = mextOff + 32;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC); bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR); bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total); bb.putInt(24, poolOff); bb.putInt(28, 0);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        bb.putInt(mbsaOff, McntExtDir.MBSA_MAGIC); bb.putInt(mbsaOff + 4, n);
        bb.putInt(mbsaOff + 8, McntExtDir.STRIDE_BLOCK_SHAPE_ALIAS); bb.putInt(mbsaOff + 12, McntExtDir.MBSA_VERSION);
        for (int i = 0; i < n; i++) {
            int r = mbsaOff + 16 + i * McntExtDir.STRIDE_BLOCK_SHAPE_ALIAS;
            bb.putLong(r, blocks[i]);
            bb.putLong(r + 8, sources[i]);
            bb.putLong(r + 16, reserved != null ? reserved[i] : 0L);
        }
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC); bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        int eo = mextOff + 16;
        bb.putInt(eo, McntExtDir.MBSA_MAGIC); bb.putInt(eo + 4, mbsaOff);
        bb.putInt(eo + 8, mbsaLen); bb.putShort(eo + 12, (short) 1);
        return raw;
    }


    private static byte[] buildMbhoMcnt(long[] blocks, String[] tags, int[] firstBox, int[] boxCnt, int[] flags, short[][] pool) {
        int n = blocks.length;
        byte[][] tb = new byte[n][];
        int poolLen = 0;
        for (int i = 0; i < n; i++) {
            tb[i] = tags[i].getBytes(StandardCharsets.UTF_8);
            poolLen += tb[i].length;
        }
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mbhoOff = align8(poolOff + poolLen);
        int mbhoLen = 16 + n * McntExtDir.STRIDE_BLOCK_HELD_OUTLINE + pool.length * McntExtDir.BLOCK_HELD_OUTLINE_BOX_BYTES;
        int mextOff = align8(mbhoOff + mbhoLen);
        int total = mextOff + 32;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC); bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR); bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total); bb.putInt(24, poolOff); bb.putInt(28, poolLen);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        bb.putInt(mbhoOff, McntExtDir.MBHO_MAGIC); bb.putInt(mbhoOff + 4, n);
        bb.putInt(mbhoOff + 8, McntExtDir.STRIDE_BLOCK_HELD_OUTLINE); bb.putInt(mbhoOff + 12, McntExtDir.MBHO_VERSION);
        int cur = 0;
        for (int i = 0; i < n; i++) {
            System.arraycopy(tb[i], 0, raw, poolOff + cur, tb[i].length);
            int r = mbhoOff + 16 + i * McntExtDir.STRIDE_BLOCK_HELD_OUTLINE;
            bb.putLong(r, blocks[i]);
            bb.putInt(r + 8, cur);
            bb.putInt(r + 12, tb[i].length);
            bb.putInt(r + 16, firstBox[i]);
            bb.putShort(r + 20, (short) boxCnt[i]);
            bb.putShort(r + 22, (short) (flags != null ? flags[i] : 0));
            cur += tb[i].length;
        }
        int bBase = mbhoOff + 16 + n * McntExtDir.STRIDE_BLOCK_HELD_OUTLINE;
        for (int i = 0; i < pool.length; i++) {
            int at = bBase + i * 12;
            for (int k = 0; k < 6; k++) bb.putShort(at + k * 2, pool[i][k]);
        }
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC); bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        int eo = mextOff + 16;
        bb.putInt(eo, McntExtDir.MBHO_MAGIC); bb.putInt(eo + 4, mbhoOff);
        bb.putInt(eo + 8, mbhoLen); bb.putShort(eo + 12, (short) 1);
        return raw;
    }

    private static void testMbhoBlockHeldOutlines() {
        check(McntExtDir.MBHO_MAGIC == 0x4F48_424D && McntExtDir.STRIDE_BLOCK_HELD_OUTLINE == 24
            && McntExtDir.MBHO_VERSION == 1 && McntExtDir.BLOCK_HELD_OUTLINE_MAX_BOXES == 64
            && McntExtDir.BLOCK_HELD_OUTLINE_MAX_PER_MOD == 16_384
            && McntExtDir.BLOCK_HELD_OUTLINE_MAX_COUNT == 65_536, "MBHO constants");
        long hA = Xxh64.hash("gt:copper_pipe");
        long hB = Xxh64.hash("gt:tin_pipe");
        if (Long.compareUnsigned(hA, hB) > 0) { long t = hA; hA = hB; hB = t; }
        short[][] full = { { 0, 0, 0, 64, 64, 64 } };
        McntExtDir.Parsed ok = McntExtDir.parse(buildMbhoMcnt(
            new long[] { hA, hB }, new String[] { "c:tools/wrench", "gt:hide" },
            new int[] { 0, 0 }, new int[] { 1, 0 }, null, full));
        check(ok.blockHeldOutlines().length == 2
            && "c:tools/wrench".equals(ok.blockHeldOutlines()[0].itemTag())
            && ok.blockHeldOutlines()[0].boxes().length == 1
            && ok.blockHeldOutlines()[1].boxes().length == 0, "MBHO roundtrip + empty + dedup pool");
        final long fA = hA, fB = hB;
        checkThrows(() -> McntExtDir.parse(buildMbhoMcnt(new long[] { fB, fA }, new String[] { "c:a", "c:b" }, new int[] { 0, 0 }, new int[] { 1, 1 }, null, full)), "MBHO unsorted");
        checkThrows(() -> McntExtDir.parse(buildMbhoMcnt(new long[] { 0L }, new String[] { "c:a" }, new int[] { 0 }, new int[] { 1 }, null, full)), "MBHO zero hash");
        checkThrows(() -> McntExtDir.parse(buildMbhoMcnt(new long[] { fA }, new String[] { "#c:a" }, new int[] { 0 }, new int[] { 1 }, null, full)), "MBHO leading hash rejected");
        checkThrows(() -> McntExtDir.parse(buildMbhoMcnt(new long[] { fA }, new String[] { "c:a" }, new int[] { 0 }, new int[] { 1 }, new int[] { 1 }, full)), "MBHO non-zero flags");
        checkThrows(() -> McntExtDir.parse(buildMbhoMcnt(new long[] { fA }, new String[] { "c:a" }, new int[] { 1 }, new int[] { 0 }, null, full)), "MBHO non-zero first_box for empty");
        checkThrows(() -> McntExtDir.parse(buildMbhoMcnt(new long[] { fA }, new String[] { "c:a" }, new int[] { 0 }, new int[] { 2 }, null, full)), "MBHO box span OOB");
        checkThrows(() -> McntExtDir.parse(buildMbhoMcnt(new long[] { fA }, new String[] { "c:a" }, new int[] { 0 }, new int[] { 1 }, null, new short[][] { { 0, 0, 0, 64, 97, 64 } })), "MBHO coord > 96");
        checkThrows(() -> McntExtDir.parse(buildMbhoMcnt(new long[] { fA }, new String[] { "c:a" }, new int[] { 0 }, new int[] { 1 }, null, new short[][] { { 32, 0, 0, 16, 64, 64 } })), "MBHO inverted box");
    }

    private static void testMbsaBlockShapeAliases() {
        check(McntExtDir.MBSA_MAGIC == 0x4153_424D && McntExtDir.STRIDE_BLOCK_SHAPE_ALIAS == 24
            && McntExtDir.MBSA_VERSION == 1 && McntExtDir.BLOCK_SHAPE_ALIAS_MAX_PER_MOD == 16_384
            && McntExtDir.BLOCK_SHAPE_ALIAS_MAX_COUNT == 65_536, "MBSA constants");
        long hSrc = Xxh64.hash("gt:copper_pipe");
        long hA = Xxh64.hash("gt:tin_pipe");
        long hB = Xxh64.hash("gt:gold_pipe");
        if (Long.compareUnsigned(hA, hB) > 0) { long t = hA; hA = hB; hB = t; }
        McntExtDir.Parsed ok = McntExtDir.parse(buildMbsaMcnt(new long[] { hA, hB }, new long[] { hSrc, hSrc }, null));
        check(ok.blockShapeAliases().length == 2
            && ok.blockShapeAliases()[0].blockHash() == hA && ok.blockShapeAliases()[0].sourceHash() == hSrc
            && ok.blockShapeAliases()[1].blockHash() == hB && ok.blockShapeAliases()[1].sourceHash() == hSrc,
            "MBSA roundtrip");
        final long fA = hA, fB = hB;
        checkThrows(() -> McntExtDir.parse(buildMbsaMcnt(new long[] { fB, fA }, new long[] { hSrc, hSrc }, null)), "MBSA unsorted");
        checkThrows(() -> McntExtDir.parse(buildMbsaMcnt(new long[] { fA, fA }, new long[] { hSrc, hSrc }, null)), "MBSA duplicate");
        checkThrows(() -> McntExtDir.parse(buildMbsaMcnt(new long[] { fA }, new long[] { fA }, null)), "MBSA self-alias");
        checkThrows(() -> McntExtDir.parse(buildMbsaMcnt(new long[] { 0L }, new long[] { hSrc }, null)), "MBSA zero block");
        checkThrows(() -> McntExtDir.parse(buildMbsaMcnt(new long[] { fA }, new long[] { 0L }, null)), "MBSA zero source");
        checkThrows(() -> McntExtDir.parse(buildMbsaMcnt(new long[] { fA }, new long[] { hSrc }, new long[] { 1L })), "MBSA non-zero reserved");
        checkThrows(() -> McntExtDir.parse(buildMbsaMcnt(new long[] { fA, fB }, new long[] { hSrc, fA }, null)), "MBSA chained alias");
    }

    private static void testMdciMidcIntComponents() {
        check(McntExtDir.MDCI_MAGIC == 0x4943_444D && McntExtDir.STRIDE_INT_COMPONENT == 32
            && McntExtDir.MIDC_MAGIC == 0x4344_494D && McntExtDir.STRIDE_ITEM_INT_COMP_DEFAULT == 24
            && McntExtDir.INT_COMPONENT_MAX_PER_MOD == 256 && McntExtDir.INT_COMPONENT_MAX_COUNT == 4096,
            "MDCI/MIDC constants");
        check(McntExtDir.isValidIntComponentId("dyson:tier")
            && McntExtDir.isValidIntComponentId("dyson:sub/tier_1")
            && !McntExtDir.isValidIntComponentId("minecraft:tier")
            && !McntExtDir.isValidIntComponentId("marrow:tier")
            && !McntExtDir.isValidIntComponentId("c:tier")
            && !McntExtDir.isValidIntComponentId("Dyson:tier")
            && !McntExtDir.isValidIntComponentId("dyson:../tier")
            && !McntExtDir.isValidIntComponentId("dyson:a//b"), "MDCI id validation");

        String a = "dyson:tier";
        String b = "dyson:charge";
        boolean aFirst = Long.compareUnsigned(Xxh64.hash(a), Xxh64.hash(b)) < 0;
        String[] ids = aFirst ? new String[] { a, b } : new String[] { b, a };
        int[] mins = aFirst ? new int[] { 0, Integer.MIN_VALUE } : new int[] { Integer.MIN_VALUE, 0 };
        int[] maxs = aFirst ? new int[] { 64, Integer.MAX_VALUE } : new int[] { Integer.MAX_VALUE, 64 };
        long hItem = Xxh64.hash("dyson:sail");
        long hTier = Xxh64.hash(a);
        byte[] ok = buildMdciMidcMcnt(ids, mins, maxs, new long[] { hItem }, new long[] { hTier }, new int[] { 1 });
        McntExtDir.Parsed p = McntExtDir.parse(ok);
        check(p.intComponents().length == 2 && p.itemIntCompDefaults().length == 1
            && p.itemIntCompDefaults()[0].defaultVal() == 1, "MDCI/MIDC roundtrip");

        // Reject unsorted, duplicate, reserved namespace, inverted bounds, undeclared comp, out-of-range default, non-zero flags.
        checkThrows(() -> McntExtDir.parse(buildMdciMidcMcnt(
            new String[] { ids[1], ids[0] }, new int[] { 0, 0 }, new int[] { 10, 10 },
            new long[0], new long[0], new int[0])), "MDCI unsorted");
        checkThrows(() -> McntExtDir.parse(buildMdciMidcMcnt(
            new String[] { a, a }, new int[] { 0, 0 }, new int[] { 10, 10 },
            new long[0], new long[0], new int[0])), "MDCI duplicate");
        checkThrows(() -> McntExtDir.parse(buildMdciMidcMcnt(
            new String[] { "minecraft:foo" }, new int[] { 0 }, new int[] { 10 },
            new long[0], new long[0], new int[0])), "MDCI reserved ns");
        checkThrows(() -> McntExtDir.parse(buildMdciMidcMcnt(
            new String[] { a }, new int[] { 10 }, new int[] { 5 },
            new long[0], new long[0], new int[0])), "MDCI min > max");
        checkThrows(() -> McntExtDir.parse(buildMdciMidcMcnt(
            ids, mins, maxs, new long[] { hItem }, new long[] { Xxh64.hash("dyson:missing") }, new int[] { 1 })),
            "MIDC undeclared comp");
        checkThrows(() -> McntExtDir.parse(buildMdciMidcMcnt(
            ids, mins, maxs, new long[] { hItem }, new long[] { hTier }, new int[] { 65 })),
            "MIDC default out of range");
        checkThrows(() -> McntExtDir.parse(buildMdciMidcMcnt(
            ids, mins, maxs, new long[] { hItem, hItem }, new long[] { hTier, hTier }, new int[] { 1, 2 })),
            "MIDC duplicate key");
        int mdciRec0 = p.entries().get(Integer.valueOf(McntExtDir.MDCI_MAGIC)).offset() + 16;
        byte[] badFl = ok.clone(); badFl[mdciRec0 + 24] = 1;
        checkThrows(() -> McntExtDir.parse(badFl), "MDCI non-zero flags");
        byte[] badRsv = ok.clone(); badRsv[mdciRec0 + 28] = 1;
        checkThrows(() -> McntExtDir.parse(badRsv), "MDCI non-zero reserved");
    }
    private static void testMplsPlantSupports() {
        check(McntExtDir.MPLS_MAGIC == 0x534C_504D && McntExtDir.MPLS_VERSION == 1
            && McntExtDir.STRIDE_PLANT_SUPPORT == 32
            && McntExtDir.PLANT_SUPPORTS_MAX_PER_MOD == 512
            && McntExtDir.PLANT_SUPPORTS_MAX_COUNT == 4_096
            && McntExtDir.PLANT_SUPPORTS_MAX_ENTRY_BYTES == 257, "MPLS constants");
        check(McntExtDir.isValidPlantSupportEntry("minecraft:poppy")
            && McntExtDir.isValidPlantSupportEntry("#minecraft:flowers")
            && !McntExtDir.isValidPlantSupportEntry("")
            && !McntExtDir.isValidPlantSupportEntry("poppy")
            && !McntExtDir.isValidPlantSupportEntry("minecraft:air")
            && !McntExtDir.isValidPlantSupportEntry("minecraft:Poppy")
            && !McntExtDir.isValidPlantSupportEntry("minecraft:../x"), "MPLS selector validation");

        String pA = "#minecraft:flowers", sA = "#minecraft:leaves";
        String pB = "minecraft:oak_sapling", sB = "minecraft:stone";
        int fA = McntExtDir.PLANT_SUPPORT_FLAG_PLANT_TAG | McntExtDir.PLANT_SUPPORT_FLAG_SOIL_TAG;
        int fB = 0;
        boolean aFirst = McntExtDir.comparePlantSupportKey(
            Xxh64.hash(pA), Xxh64.hash(sA), Xxh64.hash(pB), Xxh64.hash(sB)) < 0;
        String[] ps = aFirst ? new String[] { pA, pB } : new String[] { pB, pA };
        String[] ss = aFirst ? new String[] { sA, sB } : new String[] { sB, sA };
        int[] fs = aFirst ? new int[] { fA, fB } : new int[] { fB, fA };
        byte[] ok = buildMplsMcnt(ps, ss, fs);
        McntExtDir.Parsed p = McntExtDir.parse(ok);
        check(p.plantSupports().length == 2
            && ps[0].equals(p.plantSupports()[0].plant())
            && ss[0].equals(p.plantSupports()[0].soil())
            && ps[1].equals(p.plantSupports()[1].plant())
            && ss[1].equals(p.plantSupports()[1].soil())
            && p.plantSupports()[aFirst ? 0 : 1].plantIsTag()
            && p.plantSupports()[aFirst ? 0 : 1].soilIsTag()
            && !p.plantSupports()[aFirst ? 1 : 0].plantIsTag()
            && !p.plantSupports()[aFirst ? 1 : 0].soilIsTag(), "MPLS roundtrip");

        // Unsorted, duplicate, mismatched tag flags, reserved bits, bad hash, and minecraft:air.
        checkThrows(() -> McntExtDir.parse(buildMplsMcnt(
            new String[] { ps[1], ps[0] }, new String[] { ss[1], ss[0] }, new int[] { fs[1], fs[0] })), "MPLS unsorted");
        checkThrows(() -> McntExtDir.parse(buildMplsMcnt(
            new String[] { pA, pA }, new String[] { sA, sA }, new int[] { fA, fA })), "MPLS duplicate");
        checkThrows(() -> McntExtDir.parse(buildMplsMcnt(
            new String[] { pA }, new String[] { sA }, new int[] { 0 })), "MPLS tag flag mismatch");
        checkThrows(() -> McntExtDir.parse(buildMplsMcnt(
            new String[] { pA }, new String[] { sA }, new int[] { fA | 4 })), "MPLS reserved flag bit");
        checkThrows(() -> McntExtDir.parse(buildMplsMcnt(
            new String[] { "minecraft:air" }, new String[] { sB }, new int[] { 0 })), "MPLS air rejected");
        byte[] one = buildMplsMcnt(new String[] { pA }, new String[] { sA }, new int[] { fA });
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int off = align8(poolOff + pA.length() + sA.length());
        byte[] badRes = one.clone(); badRes[off + 16 + 29] = 1;
        checkThrows(() -> McntExtDir.parse(badRes), "MPLS reserved0 != 0");
        byte[] badHash = one.clone(); ByteBuffer.wrap(badHash).order(ByteOrder.LITTLE_ENDIAN).putLong(off + 16, 123L);
        checkThrows(() -> McntExtDir.parse(badHash), "MPLS plant_hash mismatch");
    }

    private static void testMtmiTrimMaterialIcons() {
        check(McntExtDir.MTMI_MAGIC == 0x494D_544D && McntExtDir.MTMI_VERSION == 1
            && McntExtDir.STRIDE_TRIM_MATERIAL_ICON == 24
            && McntExtDir.TRIM_MATERIAL_ICONS_MAX_COUNT == 1_024, "MTMI constants");
        check(McntExtDir.isValidTrimMaterialSuffix("platinum_1-a.0")
            && !McntExtDir.isValidTrimMaterialSuffix("")
            && !McntExtDir.isValidTrimMaterialSuffix(".")
            && !McntExtDir.isValidTrimMaterialSuffix("a..b")
            && !McntExtDir.isValidTrimMaterialSuffix("a/b")
            && !McntExtDir.isValidTrimMaterialSuffix("A"), "MTMI suffix validation");
        byte[] mat = "ii:platinum".getBytes(StandardCharsets.UTF_8);
        byte[] sfx = "platinum".getBytes(StandardCharsets.UTF_8);
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolLen = mat.length + sfx.length;
        int off = align8(poolOff + poolLen);
        int len = 16 + McntExtDir.STRIDE_TRIM_MATERIAL_ICON;
        int mextOff = align8(off + len);
        int total = mextOff + 32;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC); bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR); bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total); bb.putInt(24, poolOff); bb.putInt(28, poolLen);
        System.arraycopy(mat, 0, raw, poolOff, mat.length);
        System.arraycopy(sfx, 0, raw, poolOff + mat.length, sfx.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        bb.putInt(off, McntExtDir.MTMI_MAGIC); bb.putInt(off + 4, 1);
        bb.putInt(off + 8, McntExtDir.STRIDE_TRIM_MATERIAL_ICON); bb.putInt(off + 12, McntExtDir.MTMI_VERSION);
        int r0 = off + 16;
        bb.putLong(r0, Xxh64.hash("ii:platinum"));
        bb.putInt(r0 + 8, 0); bb.putInt(r0 + 12, mat.length);
        bb.putInt(r0 + 16, mat.length); bb.putShort(r0 + 20, (short) sfx.length);
        bb.putShort(r0 + 22, (short) 0);
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC); bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MTMI_MAGIC); bb.putInt(mextOff + 20, off);
        bb.putInt(mextOff + 24, len); bb.putShort(mextOff + 28, (short) 1);
        McntExtDir.Parsed p = McntExtDir.parse(raw);
        check(p.trimMaterialIcons().length == 1
            && "ii:platinum".equals(p.trimMaterialIcons()[0].material())
            && "platinum".equals(p.trimMaterialIcons()[0].suffix()), "MTMI roundtrip");
        byte[] badFlags = raw.clone(); ByteBuffer.wrap(badFlags).order(ByteOrder.LITTLE_ENDIAN).putShort(r0 + 22, (short) 1);
        checkThrows(() -> McntExtDir.parse(badFlags), "MTMI flags != 0");
        byte[] badHash = raw.clone(); ByteBuffer.wrap(badHash).order(ByteOrder.LITTLE_ENDIAN).putLong(r0, 99L);
        checkThrows(() -> McntExtDir.parse(badHash), "MTMI hash mismatch");
        byte[] badSfx = raw.clone(); badSfx[poolOff + mat.length] = '/';
        checkThrows(() -> McntExtDir.parse(badSfx), "MTMI bad suffix");
    }

    private static void testMeadEntityAdds() {
        check(McntExtDir.MEAD_MAGIC == 0x4441_454D && McntExtDir.MEAD_VERSION == 1
            && McntExtDir.STRIDE_ENTITY_ADD == 24 && McntExtDir.ENTITY_ADDS_MAX_COUNT == 4_096
            && McntExtDir.ENTITY_ADDS_MAX_ENTRY_BYTES == 257 && McntExtDir.ENTITY_ADD_FLAG_TAG == 1,
            "MEAD constants");
        check(McntExtDir.isValidEntityAddEntry("minecraft:tnt")
            && McntExtDir.isValidEntityAddEntry("#minecraft:boat")
            && !McntExtDir.isValidEntityAddEntry("minecraft:player")
            && !McntExtDir.isValidEntityAddEntry("minecraft:air"), "MEAD selector validation");
        byte[] ent = "minecraft:tnt".getBytes(StandardCharsets.UTF_8);
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int off = align8(poolOff + ent.length);
        int len = 16 + McntExtDir.STRIDE_ENTITY_ADD;
        int mextOff = align8(off + len);
        int total = mextOff + 32;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, ent.length);
        System.arraycopy(ent, 0, raw, poolOff, ent.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        bb.putInt(off, McntExtDir.MEAD_MAGIC);
        bb.putInt(off + 4, 1);
        bb.putInt(off + 8, McntExtDir.STRIDE_ENTITY_ADD);
        bb.putInt(off + 12, McntExtDir.MEAD_VERSION);
        int r0 = off + 16;
        bb.putLong(r0, Xxh64.hash("minecraft:tnt"));
        bb.putInt(r0 + 8, 0);
        bb.putInt(r0 + 12, ent.length);
        raw[r0 + 16] = 0;
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MEAD_MAGIC);
        bb.putInt(mextOff + 20, off);
        bb.putInt(mextOff + 24, len);
        bb.putShort(mextOff + 28, (short) 1);
        McntExtDir.Parsed p = McntExtDir.parse(raw);
        check(p.entityAdds().length == 1 && "minecraft:tnt".equals(p.entityAdds()[0].entry())
            && !p.entityAdds()[0].isTag(), "MEAD roundtrip");
        byte[] badFlag = raw.clone(); badFlag[r0 + 16] = 1;
        checkThrows(() -> McntExtDir.parse(badFlag), "MEAD tag flag mismatch");
        byte[] badRsv = raw.clone(); badRsv[r0 + 17] = 1;
        checkThrows(() -> McntExtDir.parse(badRsv), "MEAD reserved0 != 0");
        byte[] badHash = raw.clone(); ByteBuffer.wrap(badHash).order(ByteOrder.LITTLE_ENDIAN).putLong(r0, 123L);
        checkThrows(() -> McntExtDir.parse(badHash), "MEAD entry_hash mismatch");
    }

    private static void testMesdEntitySounds() {
        check(McntExtDir.MESD_MAGIC == 0x4453_454D && McntExtDir.MESD_VERSION == 1
            && McntExtDir.STRIDE_ENTITY_SOUND == 32 && McntExtDir.ENTITY_SOUNDS_MAX_COUNT == 4_096,
            "MESD constants");
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int off = align8(poolOff);
        int len = 16 + McntExtDir.STRIDE_ENTITY_SOUND;
        int mextOff = align8(off + len);
        int total = mextOff + 32;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, 0);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        bb.putInt(off, McntExtDir.MESD_MAGIC);
        bb.putInt(off + 4, 1);
        bb.putInt(off + 8, McntExtDir.STRIDE_ENTITY_SOUND);
        bb.putInt(off + 12, McntExtDir.MESD_VERSION);
        int r0 = off + 16;
        long eh = Xxh64.hash("gv:guard");
        long hh = Xxh64.hash("minecraft:entity.player.hurt");
        long dh = Xxh64.hash("minecraft:entity.player.death");
        bb.putLong(r0, eh);
        bb.putLong(r0 + 8, hh);
        bb.putLong(r0 + 16, dh);
        bb.putLong(r0 + 24, 0L);
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MESD_MAGIC);
        bb.putInt(mextOff + 20, off);
        bb.putInt(mextOff + 24, len);
        bb.putShort(mextOff + 28, (short) 1);
        McntExtDir.Parsed p = McntExtDir.parse(raw);
        check(p.entitySounds().length == 1 && p.entitySounds()[0].entityHash() == eh
            && p.entitySounds()[0].hurtHash() == hh && p.entitySounds()[0].deathHash() == dh, "MESD roundtrip");
        byte[] badZero = raw.clone(); ByteBuffer.wrap(badZero).order(ByteOrder.LITTLE_ENDIAN).putLong(r0, 0L);
        checkThrows(() -> McntExtDir.parse(badZero), "MESD zero entity_hash");
        byte[] badBoth = raw.clone();
        ByteBuffer.wrap(badBoth).order(ByteOrder.LITTLE_ENDIAN).putLong(r0 + 8, 0L).putLong(r0 + 16, 0L);
        checkThrows(() -> McntExtDir.parse(badBoth), "MESD both sounds zero");
        byte[] badRsv = raw.clone(); ByteBuffer.wrap(badRsv).order(ByteOrder.LITTLE_ENDIAN).putLong(r0 + 24, 1L);
        checkThrows(() -> McntExtDir.parse(badRsv), "MESD reserved != 0");
    }

    private static void testMbspBlockSignalProps() {
        check(McntExtDir.MBSP_MAGIC == 0x5053_424D && McntExtDir.MBSP_VERSION == 1
            && McntExtDir.STRIDE_BLOCK_SIGNAL_PROP == 32
            && McntExtDir.BLOCK_SIGNAL_PROPS_MAX_COUNT == 8_192
            && McntExtDir.BLOCK_SIGNAL_PROPS_MAX_PROP_BYTES == 64
            && McntExtDir.BLOCK_SIGNAL_PROPS_MAX_VALUES == 256
            && McntExtDir.BLOCK_SIGNAL_PROPS_MAX_HEX_BYTES == 1_536
            && McntExtDir.BLOCK_SIGNAL_MAX_LEVEL == 15, "MBSP constants");
        byte[] prop = "lit".getBytes(StandardCharsets.UTF_8);
        byte[] weak = "0000000fffff".getBytes(StandardCharsets.UTF_8);
        byte[] strong = "0000000f0000".getBytes(StandardCharsets.UTF_8);
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolLen = prop.length + weak.length + strong.length;
        int off = align8(poolOff + poolLen);
        int len = 16 + McntExtDir.STRIDE_BLOCK_SIGNAL_PROP;
        int mextOff = align8(off + len);
        int total = mextOff + 32;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolLen);
        System.arraycopy(prop, 0, raw, poolOff, prop.length);
        System.arraycopy(weak, 0, raw, poolOff + prop.length, weak.length);
        System.arraycopy(strong, 0, raw, poolOff + prop.length + weak.length, strong.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        bb.putInt(off, McntExtDir.MBSP_MAGIC);
        bb.putInt(off + 4, 1);
        bb.putInt(off + 8, McntExtDir.STRIDE_BLOCK_SIGNAL_PROP);
        bb.putInt(off + 12, McntExtDir.MBSP_VERSION);
        int r0 = off + 16;
        bb.putLong(r0, Xxh64.hash("ember:torch"));
        bb.putInt(r0 + 8, 0);
        bb.putInt(r0 + 12, prop.length);
        bb.putInt(r0 + 16, prop.length);
        bb.putShort(r0 + 20, (short) weak.length);
        bb.putShort(r0 + 22, (short) strong.length);
        bb.putInt(r0 + 24, prop.length + weak.length);
        bb.putInt(r0 + 28, 0);
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MBSP_MAGIC);
        bb.putInt(mextOff + 20, off);
        bb.putInt(mextOff + 24, len);
        bb.putShort(mextOff + 28, (short) 1);
        McntExtDir.Parsed p = McntExtDir.parse(raw);
        check(p.blockSignalProps().length == 1
            && "lit".equals(p.blockSignalProps()[0].propName())
            && p.blockSignalProps()[0].weak().length == 12
            && p.blockSignalProps()[0].weak()[6] == 0
            && p.blockSignalProps()[0].weak()[7] == 15
            && p.blockSignalProps()[0].strong()[7] == 15
            && p.blockSignalProps()[0].strong()[8] == 0, "MBSP roundtrip");

        // All-zero strong encoded as strong_len=0, strong_off=0 succeeds; non-zero strong_off fails.
        byte[] noStrong = raw.clone();
        ByteBuffer.wrap(noStrong).order(ByteOrder.LITTLE_ENDIAN).putShort(r0 + 22, (short) 0).putInt(r0 + 24, 0);
        check(McntExtDir.parse(noStrong).blockSignalProps()[0].strong().length == 0, "MBSP empty strong");

        byte[] badStrongOff = noStrong.clone();
        ByteBuffer.wrap(badStrongOff).order(ByteOrder.LITTLE_ENDIAN).putInt(r0 + 24, 1);
        checkThrows(() -> McntExtDir.parse(badStrongOff), "MBSP non-zero strong_off when empty");

        byte[] badFlags = raw.clone();
        ByteBuffer.wrap(badFlags).order(ByteOrder.LITTLE_ENDIAN).putInt(r0 + 28, 1);
        checkThrows(() -> McntExtDir.parse(badFlags), "MBSP non-zero flags");

        byte[] badUpper = raw.clone();
        badUpper[poolOff + prop.length + 7] = 'F';
        checkThrows(() -> McntExtDir.parse(badUpper), "MBSP uppercase hex rejected");

        byte[] badLen = raw.clone();
        ByteBuffer.wrap(badLen).order(ByteOrder.LITTLE_ENDIAN).putShort(r0 + 22, (short) 6);
        checkThrows(() -> McntExtDir.parse(badLen), "MBSP strong_len != weak_len rejected");
    }

    private static void testMbcpBlockComparatorProps() {
        check(McntExtDir.MBCP_MAGIC == 0x5043_424D && McntExtDir.MBCP_VERSION == 1
            && McntExtDir.STRIDE_BLOCK_COMPARATOR_PROP == 24
            && McntExtDir.BLOCK_COMPARATOR_PROPS_MAX_COUNT == 8_192
            && McntExtDir.BLOCK_COMPARATOR_PROPS_MAX_PROP_BYTES == 64
            && McntExtDir.BLOCK_COMPARATOR_PROPS_MAX_LEVELS == 256
            && McntExtDir.BLOCK_COMPARATOR_MAX_LEVEL == 15, "MBCP constants");
        byte[] prop = "bites".getBytes(StandardCharsets.UTF_8);
        byte[] hex = "eca8642".getBytes(StandardCharsets.UTF_8);
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolLen = prop.length + hex.length;
        int off = align8(poolOff + poolLen);
        int len = 16 + McntExtDir.STRIDE_BLOCK_COMPARATOR_PROP;
        int mextOff = align8(off + len);
        int total = mextOff + 32;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolLen);
        System.arraycopy(prop, 0, raw, poolOff, prop.length);
        System.arraycopy(hex, 0, raw, poolOff + prop.length, hex.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        bb.putInt(off, McntExtDir.MBCP_MAGIC);
        bb.putInt(off + 4, 1);
        bb.putInt(off + 8, McntExtDir.STRIDE_BLOCK_COMPARATOR_PROP);
        bb.putInt(off + 12, McntExtDir.MBCP_VERSION);
        int r0 = off + 16;
        bb.putLong(r0, Xxh64.hash("bakery:cake"));
        bb.putInt(r0 + 8, 0);
        bb.putInt(r0 + 12, prop.length);
        bb.putInt(r0 + 16, prop.length);
        bb.putShort(r0 + 20, (short) hex.length);
        bb.putShort(r0 + 22, (short) 0);
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MBCP_MAGIC);
        bb.putInt(mextOff + 20, off);
        bb.putInt(mextOff + 24, len);
        bb.putShort(mextOff + 28, (short) 1);
        McntExtDir.Parsed p = McntExtDir.parse(raw);
        check(p.blockComparatorProps().length == 1
            && "bites".equals(p.blockComparatorProps()[0].propName())
            && Arrays.equals(new byte[] { 14, 12, 10, 8, 6, 4, 2 }, p.blockComparatorProps()[0].levels()),
            "MBCP roundtrip");
        byte[] badUpper = raw.clone(); badUpper[poolOff + prop.length] = 'E';
        checkThrows(() -> McntExtDir.parse(badUpper), "MBCP uppercase hex rejected");
        byte[] badHex = raw.clone(); badHex[poolOff + prop.length] = 'g';
        checkThrows(() -> McntExtDir.parse(badHex), "MBCP non-hex rejected");
        byte[] badZeroLen = raw.clone(); ByteBuffer.wrap(badZeroLen).order(ByteOrder.LITTLE_ENDIAN).putShort(r0 + 20, (short) 0);
        checkThrows(() -> McntExtDir.parse(badZeroLen), "MBCP levels_len == 0 rejected");
        byte[] badFlags = raw.clone(); ByteBuffer.wrap(badFlags).order(ByteOrder.LITTLE_ENDIAN).putShort(r0 + 22, (short) 1);
        checkThrows(() -> McntExtDir.parse(badFlags), "MBCP flags != 0 rejected");
        byte[] badProp = raw.clone(); badProp[poolOff] = 'B';
        checkThrows(() -> McntExtDir.parse(badProp), "MBCP uppercase prop rejected");
        byte[] badHash = raw.clone(); ByteBuffer.wrap(badHash).order(ByteOrder.LITTLE_ENDIAN).putLong(r0, 0L);
        checkThrows(() -> McntExtDir.parse(badHash), "MBCP zero block_hash rejected");
    }

    private static void testMimdItemModels() {
        check(McntExtDir.MIMD_MAGIC == 0x444D_494D && McntExtDir.MIMD_VERSION == 1
            && McntExtDir.STRIDE_ITEM_MODEL == 64 && McntExtDir.ITEM_MODELS_MAX_COUNT == 32_768
            && McntExtDir.ITEM_MODELS_MAX_TINTS == 8, "MIMD constants");
        byte[] par = "minecraft:item/generated".getBytes(StandardCharsets.UTF_8);
        byte[] tex = "layer0=dy:item/gem".getBytes(StandardCharsets.UTF_8);
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolLen = par.length + tex.length;
        int off = align8(poolOff + poolLen);
        int len = 16 + McntExtDir.STRIDE_ITEM_MODEL;
        int mextOff = align8(off + len);
        int total = mextOff + 32;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolLen);
        System.arraycopy(par, 0, raw, poolOff, par.length);
        System.arraycopy(tex, 0, raw, poolOff + par.length, tex.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        bb.putInt(off, McntExtDir.MIMD_MAGIC);
        bb.putInt(off + 4, 1);
        bb.putInt(off + 8, McntExtDir.STRIDE_ITEM_MODEL);
        bb.putInt(off + 12, McntExtDir.MIMD_VERSION);
        int r0 = off + 16;
        bb.putLong(r0, Xxh64.hash("dy:red_gem"));
        bb.putInt(r0 + 8, 0);
        bb.putInt(r0 + 12, par.length);
        bb.putInt(r0 + 16, par.length);
        bb.putInt(r0 + 20, tex.length);
        raw[r0 + 24] = 2;
        bb.putInt(r0 + 32, 0xFF80A755);
        bb.putInt(r0 + 36, 0xFFFFFFFF);
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MIMD_MAGIC);
        bb.putInt(mextOff + 20, off);
        bb.putInt(mextOff + 24, len);
        bb.putShort(mextOff + 28, (short) 1);
        McntExtDir.Parsed p = McntExtDir.parse(raw);
        check(p.itemModels().length == 1 && p.itemModels()[0].tints().length == 2
            && p.itemModels()[0].tints()[0] == 0xFF80A755
            && p.itemModels()[0].textures().size() == 1, "MIMD roundtrip");
        byte[] badTc = raw.clone(); badTc[r0 + 24] = 9;
        checkThrows(() -> McntExtDir.parse(badTc), "MIMD tint_count > 8");
        byte[] badTrail = raw.clone(); ByteBuffer.wrap(badTrail).order(ByteOrder.LITTLE_ENDIAN).putInt(r0 + 40, 1);
        checkThrows(() -> McntExtDir.parse(badTrail), "MIMD non-zero trailing tint");
        byte[] badRsv = raw.clone(); badRsv[r0 + 25] = 1;
        checkThrows(() -> McntExtDir.parse(badRsv), "MIMD reserved0 != 0");
    }

    private static void testMibkItemBreaks() {
        check(McntExtDir.MIBK_MAGIC == 0x4B42_494D && McntExtDir.MIBK_VERSION == 1
            && McntExtDir.STRIDE_ITEM_BREAK == 24 && McntExtDir.ITEM_BREAKS_MAX_COUNT == 4096
            && McntExtDir.ITEM_BREAKS_MAX_ENTRY_BYTES == 257 && McntExtDir.ITEM_BREAK_FLAG_TAG == 1,
            "MIBK constants");
        String s1 = "#pockets:has_pockets";
        String s2 = "minecraft:golden_sword";
        long h1 = Xxh64.hash(s1), h2 = Xxh64.hash(s2);
        String[] entries = Long.compareUnsigned(h1, h2) < 0 ? new String[] { s1, s2 } : new String[] { s2, s1 };
        byte[] p0 = entries[0].getBytes(StandardCharsets.UTF_8);
        byte[] p1 = entries[1].getBytes(StandardCharsets.UTF_8);
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolLen = p0.length + p1.length;
        int mibkOff = (poolOff + poolLen + 7) & ~7;
        int mibkLen = 16 + 2 * McntExtDir.STRIDE_ITEM_BREAK;
        int mextOff = (mibkOff + mibkLen + 7) & ~7;
        int total = mextOff + 32;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolLen);
        System.arraycopy(p0, 0, raw, poolOff, p0.length);
        System.arraycopy(p1, 0, raw, poolOff + p0.length, p1.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        bb.putInt(mibkOff, McntExtDir.MIBK_MAGIC);
        bb.putInt(mibkOff + 4, 2);
        bb.putInt(mibkOff + 8, McntExtDir.STRIDE_ITEM_BREAK);
        bb.putInt(mibkOff + 12, McntExtDir.MIBK_VERSION);
        int[] offs = { 0, p0.length };
        int[] lens = { p0.length, p1.length };
        for (int i = 0; i < 2; i++) {
            int at = mibkOff + 16 + i * McntExtDir.STRIDE_ITEM_BREAK;
            bb.putLong(at, Xxh64.hash(entries[i]));
            bb.putInt(at + 8, offs[i]);
            bb.putInt(at + 12, lens[i]);
            raw[at + 16] = (byte) (entries[i].startsWith("#") ? 1 : 0);
        }
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MIBK_MAGIC);
        bb.putInt(mextOff + 20, mibkOff);
        bb.putInt(mextOff + 24, mibkLen);
        bb.putShort(mextOff + 28, (short) 1);
        McntExtDir.Parsed p = McntExtDir.parse(raw);
        check(p.itemBreaks().length == 2 && p.itemBreaks()[0].entry().equals(entries[0]) && p.itemBreaks()[1].entry().equals(entries[1]), "MIBK roundtrip");
        byte[] badFlag = raw.clone();
        badFlag[mibkOff + 16 + 16] ^= 1;
        checkThrows(() -> McntExtDir.parse(badFlag), "MIBK tag flag mismatch");
        byte[] badVer = raw.clone();
        ByteBuffer.wrap(badVer).order(ByteOrder.LITTLE_ENDIAN).putShort(mextOff + 28, (short) 2);
        checkThrows(() -> McntExtDir.parse(badVer), "MIBK bad dirVer");
    }

    private static void testMiusItemUses() {
        check(McntExtDir.MIUS_MAGIC == 0x5355_494D && McntExtDir.MIUS_VERSION == 1
            && McntExtDir.STRIDE_ITEM_USE == 24 && McntExtDir.ITEM_USES_MAX_COUNT == 4096
            && McntExtDir.ITEM_USES_MAX_ENTRY_BYTES == 257 && McntExtDir.ITEM_USE_FLAG_TAG == 1,
            "MIUS constants");
        String s1 = "#c:tools/igniter";
        String s2 = "minecraft:bowl";
        long h1 = Xxh64.hash(s1), h2 = Xxh64.hash(s2);
        String[] entries = Long.compareUnsigned(h1, h2) < 0 ? new String[] { s1, s2 } : new String[] { s2, s1 };
        byte[] p0 = entries[0].getBytes(StandardCharsets.UTF_8);
        byte[] p1 = entries[1].getBytes(StandardCharsets.UTF_8);
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolLen = p0.length + p1.length;
        int miusOff = (poolOff + poolLen + 7) & ~7;
        int miusLen = 16 + 2 * McntExtDir.STRIDE_ITEM_USE;
        int mextOff = (miusOff + miusLen + 7) & ~7;
        int total = mextOff + 32;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolLen);
        System.arraycopy(p0, 0, raw, poolOff, p0.length);
        System.arraycopy(p1, 0, raw, poolOff + p0.length, p1.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        bb.putInt(miusOff, McntExtDir.MIUS_MAGIC);
        bb.putInt(miusOff + 4, 2);
        bb.putInt(miusOff + 8, McntExtDir.STRIDE_ITEM_USE);
        bb.putInt(miusOff + 12, McntExtDir.MIUS_VERSION);
        int[] offs = { 0, p0.length };
        int[] lens = { p0.length, p1.length };
        for (int i = 0; i < 2; i++) {
            int at = miusOff + 16 + i * McntExtDir.STRIDE_ITEM_USE;
            bb.putLong(at, Xxh64.hash(entries[i]));
            bb.putInt(at + 8, offs[i]);
            bb.putInt(at + 12, lens[i]);
            raw[at + 16] = (byte) (entries[i].startsWith("#") ? 1 : 0);
        }
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MIUS_MAGIC);
        bb.putInt(mextOff + 20, miusOff);
        bb.putInt(mextOff + 24, miusLen);
        bb.putShort(mextOff + 28, (short) 1);
        McntExtDir.Parsed p = McntExtDir.parse(raw);
        check(p.itemUses().length == 2 && p.itemUses()[0].entry().equals(entries[0]) && p.itemUses()[1].entry().equals(entries[1]), "MIUS roundtrip");
        byte[] badFlag = raw.clone();
        badFlag[miusOff + 16 + 16] ^= 1;
        checkThrows(() -> McntExtDir.parse(badFlag), "MIUS tag flag mismatch");
        byte[] badRsv = raw.clone();
        badRsv[miusOff + 16 + 17] = 1;
        checkThrows(() -> McntExtDir.parse(badRsv), "MIUS reserved0 != 0");
        byte[] badVer = raw.clone();
        ByteBuffer.wrap(badVer).order(ByteOrder.LITTLE_ENDIAN).putShort(mextOff + 28, (short) 2);
        checkThrows(() -> McntExtDir.parse(badVer), "MIUS bad dirVer");
    }

    private static void testMsckStackClicks() {
        check(McntExtDir.MSCK_MAGIC == 0x4B43_534D && McntExtDir.MSCK_VERSION == 1
            && McntExtDir.STRIDE_STACK_CLICK == 24 && McntExtDir.STACK_CLICKS_MAX_COUNT == 4096
            && McntExtDir.STACK_CLICKS_MAX_ENTRY_BYTES == 257 && McntExtDir.STACK_CLICK_FLAG_TAG == 1,
            "MSCK constants");
        check(McntExtDir.isValidStackClickEntry("minecraft:shulker_box"), "MSCK valid item");
        check(McntExtDir.isValidStackClickEntry("#minecraft:foot_armor"), "MSCK valid tag");
        check(McntExtDir.isValidStackClickEntry("#c:tools/melee_weapon"), "MSCK valid nested tag");
        for (String bad : new String[] {
            null, "", "bucket", "minecraft:air", "##minecraft:logs", "minecraft:Bad",
            "minecraft:a b", "minecraft:../x", "minecraft:a//b", "minecraft:/a", "minecraft:a/",
            ".mc:a", "mc.:a", "a..b:c", "a:b:c", "a:" + "x".repeat(255)
        }) {
            check(!McntExtDir.isValidStackClickEntry(bad), "MSCK rejects " + bad);
        }
        // Build a minimal 2-record MSCK MCNT image (sorted by unsigned xxh64).
        String s1 = "#minecraft:foot_armor";
        String s2 = "minecraft:shulker_box";
        long h1 = Xxh64.hash(s1), h2 = Xxh64.hash(s2);
        String[] entries = Long.compareUnsigned(h1, h2) < 0 ? new String[] { s1, s2 } : new String[] { s2, s1 };
        byte[] p0 = entries[0].getBytes(StandardCharsets.UTF_8);
        byte[] p1 = entries[1].getBytes(StandardCharsets.UTF_8);
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolLen = p0.length + p1.length;
        int msckOff = (poolOff + poolLen + 7) & ~7;
        int msckLen = 16 + 2 * McntExtDir.STRIDE_STACK_CLICK;
        int mextOff = (msckOff + msckLen + 7) & ~7;
        int mextLen = 16 + 16;
        byte[] raw = new byte[mextOff + mextLen];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, raw.length);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolLen);
        System.arraycopy(p0, 0, raw, poolOff, p0.length);
        System.arraycopy(p1, 0, raw, poolOff + p0.length, p1.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        bb.putInt(msckOff, McntExtDir.MSCK_MAGIC);
        bb.putInt(msckOff + 4, 2);
        bb.putInt(msckOff + 8, McntExtDir.STRIDE_STACK_CLICK);
        bb.putInt(msckOff + 12, McntExtDir.MSCK_VERSION);
        int off = 0;
        for (int i = 0; i < 2; i++) {
            int at = msckOff + 16 + i * 24;
            int len = i == 0 ? p0.length : p1.length;
            bb.putLong(at, Xxh64.hash(entries[i]));
            bb.putInt(at + 8, off);
            bb.putInt(at + 12, len);
            raw[at + 16] = (byte) (entries[i].startsWith("#") ? 1 : 0);
            off += len;
        }
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MSCK_MAGIC);
        bb.putInt(mextOff + 20, msckOff);
        bb.putInt(mextOff + 24, msckLen);
        bb.putShort(mextOff + 28, (short) McntExtDir.MSCK_VERSION);
        McntExtDir.Parsed parsed = McntExtDir.parse(raw);
        check(parsed.stackClicks().length == 2, "MSCK parsed 2 entries");
        check(parsed.stackClicks()[0].entry().equals(entries[0])
            && parsed.stackClicks()[0].isTag() == entries[0].startsWith("#"), "MSCK entry 0");
        // Flip tag flag -> must reject.
        raw[msckOff + 16 + 16] ^= 1;
        boolean threw = false;
        try { McntExtDir.parse(raw); } catch (IllegalArgumentException ex) { threw = true; }
        check(threw, "MSCK rejects mismatched tag flag");
    }

    private static void testMbefBeaconEffects() {
        int st = McntExtDir.STRIDE_BEACON_EFFECT;
        check(McntExtDir.MBEF_MAGIC == 0x4645_424D && McntExtDir.MBEF_VERSION == 1 && st == 24
            && McntExtDir.BEACON_EFFECTS_MAX_COUNT == 64
            && McntExtDir.BEACON_EFFECTS_MAX_ID_BYTES == 256
            && McntExtDir.BEACON_EFFECT_MIN_LEVEL == 1
            && McntExtDir.BEACON_EFFECT_MAX_LEVEL == 4, "MBEF constants");
        for (String v : new String[] {
            "minecraft:speed", "minecraft:haste", "minecraft:resistance",
            "minecraft:jump_boost", "minecraft:strength", "minecraft:regeneration"
        }) {
            check(McntExtDir.isVanillaBeaconEffectId(v) && !McntExtDir.isValidBeaconEffectId(v),
                "MBEF rejects vanilla beacon effect " + v);
        }
        check(McntExtDir.isValidBeaconEffectId("minecraft:night_vision")
            && McntExtDir.isValidBeaconEffectId("ember:long_reach")
            && !McntExtDir.isValidBeaconEffectId("a:../b")
            && !McntExtDir.isValidBeaconEffectId("Bad:id"), "MBEF ID validation");

        String nv = "minecraft:night_vision";
        String lr = "ember:long_reach";
        long hNv = Xxh64.hash(nv);
        long hLr = Xxh64.hash(lr);
        byte[] ok = buildMbefMcnt(new long[] { hNv, hLr }, new String[] { nv, lr }, new int[] { 1, 4 }, 1, 1, st, false);
        McntExtDir.Parsed parsed = McntExtDir.parse(ok);
        check(parsed.beaconEffects().length == 2, "MBEF valid parse count == 2");

        checkThrows(() -> McntExtDir.parse(buildMbefMcnt(new long[] { hNv }, new String[] { nv }, new int[] { 1 }, 2, 1, st, false)), "MBEF bad dirVer");
        checkThrows(() -> McntExtDir.parse(buildMbefMcnt(new long[] { hNv }, new String[] { nv }, new int[] { 1 }, 1, 2, st, false)), "MBEF bad hdrVer");
        checkThrows(() -> McntExtDir.parse(buildMbefMcnt(new long[] { hNv }, new String[] { nv }, new int[] { 1 }, 1, 1, 16, false)), "MBEF bad stride");
        checkThrows(() -> McntExtDir.parse(buildMbefMcnt(new long[] { 0L }, new String[] { nv }, new int[] { 1 }, 1, 1, st, false)), "MBEF zero hash");
        checkThrows(() -> McntExtDir.parse(buildMbefMcnt(new long[] { hNv ^ 1L }, new String[] { nv }, new int[] { 1 }, 1, 1, st, false)), "MBEF forged hash");
        checkThrows(() -> McntExtDir.parse(buildMbefMcnt(new long[] { hNv, hNv }, new String[] { nv, nv }, new int[] { 1, 2 }, 1, 1, st, false)), "MBEF dup hash");
        checkThrows(() -> McntExtDir.parse(buildMbefMcnt(new long[] { hNv, hLr }, new String[] { nv, lr }, new int[] { 1, 4 }, 1, 1, st, true)), "MBEF unsorted hash");
        checkThrows(() -> McntExtDir.parse(buildMbefMcnt(new long[] { hNv }, new String[] { nv }, new int[] { 0 }, 1, 1, st, false)), "MBEF level 0");
        checkThrows(() -> McntExtDir.parse(buildMbefMcnt(new long[] { hNv }, new String[] { nv }, new int[] { 5 }, 1, 1, st, false)), "MBEF level 5");
        checkThrows(() -> McntExtDir.parse(buildMbefMcnt(new long[] { Xxh64.hash("minecraft:speed") }, new String[] { "minecraft:speed" }, new int[] { 1 }, 1, 1, st, false)), "MBEF vanilla speed");
        checkThrows(() -> McntExtDir.parse(buildMbefMcnt(new long[] { Xxh64.hash("a:../b") }, new String[] { "a:../b" }, new int[] { 1 }, 1, 1, st, false)), "MBEF traversal");

        int rec0 = parsed.entries().get(Integer.valueOf(McntExtDir.MBEF_MAGIC)).offset() + 16;
        byte[] badFl = ok.clone(); badFl[rec0 + 17] = 1;
        checkThrows(() -> McntExtDir.parse(badFl), "MBEF non-zero flags");
        byte[] badR0 = ok.clone(); badR0[rec0 + 18] = 1;
        checkThrows(() -> McntExtDir.parse(badR0), "MBEF non-zero reserved0");
        byte[] badR1 = ok.clone(); badR1[rec0 + 20] = 1;
        checkThrows(() -> McntExtDir.parse(badR1), "MBEF non-zero reserved1");
        byte[] badSpan = ok.clone();
        ByteBuffer.wrap(badSpan).order(ByteOrder.LITTLE_ENDIAN).putInt(rec0 + 8, 99999);
        checkThrows(() -> McntExtDir.parse(badSpan), "MBEF OOB pool offset");

        long[] h65 = new long[65]; String[] s65 = new String[65]; int[] l65 = new int[65];
        for (int i = 0; i < 65; i++) { s65[i] = "ember:e" + i; h65[i] = Xxh64.hash(s65[i]); l65[i] = 1; }
        checkThrows(() -> McntExtDir.parse(buildMbefMcnt(h65, s65, l65, 1, 1, st, false)), "MBEF count 65");

        // HostCoreRuntime keep-first, replace=true, clearContentDefs, and 64-cap.
        try {
            java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("marrow-mbef-test");
            HostCoreRuntime rt = new HostCoreRuntime(
                new FfmNativeBackend(), tmp, HostAbi.MC_26_4_1, true, false, false);
            try {
                String sf = "minecraft:slow_falling";
                long hSf = Xxh64.hash(sf);
                byte[] p1 = buildMbefMcnt(new long[] { hNv }, new String[] { nv }, new int[] { 1 }, 1, 1, st, false);
                byte[] p2 = buildMbefMcnt(new long[] { hNv, hSf }, new String[] { nv, sf }, new int[] { 4, 3 }, 1, 1, st, false);
                rt.loadContentDefs(p1, 0, true);
                rt.loadContentDefs(p2, 0, false);
                McntExtDir.BeaconEffectDef[] merged = rt.beaconEffectDefs();
                check(merged.length == 2, "HCR MBEF merged count == 2");
                for (McntExtDir.BeaconEffectDef d : merged) {
                    if (d.effectHash() == hNv) check(d.level() == 1, "HCR MBEF keep-first keeps level 1");
                    if (d.effectHash() == hSf) check(d.level() == 3, "HCR MBEF merges slow_falling level 3");
                }
                rt.loadContentDefs(p2, 0, true);
                for (McntExtDir.BeaconEffectDef d : rt.beaconEffectDefs()) {
                    if (d.effectHash() == hNv) check(d.level() == 4, "HCR MBEF replace=true updates level 4");
                }
                rt.clearContentDefs();
                check(rt.beaconEffectDefs().length == 0, "HCR clearContentDefs clears MBEF");
            } finally {
                rt.shutdown();
                java.nio.file.Files.deleteIfExists(tmp);
            }
        } catch (java.io.IOException ioe) {
            throw new AssertionError(ioe);
        }
    }

    private static byte[] buildMbmdMcnt(
        long[] hashes,
        String[] parents,
        String[] texSpecs,
        int dirVer,
        int hdrVer,
        int hdrStride,
        boolean swapFirstTwo
    ) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int n = hashes.length;
        int[][] pSpans = new int[n][];
        int[][] tSpans = new int[n][];
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            pSpans[i] = parents[i].isEmpty() ? new int[] { 0, 0 } : addStr(pool, parents[i]);
            tSpans[i] = texSpecs[i].isEmpty() ? new int[] { 0, 0 } : addStr(pool, texSpecs[i]);
            order[i] = Integer.valueOf(i);
        }
        Arrays.sort(order, (a, b) -> Long.compareUnsigned(hashes[a.intValue()], hashes[b.intValue()]));
        if (swapFirstTwo && n >= 2) {
            Integer tmp = order[0];
            order[0] = order[1];
            order[1] = tmp;
        }
        byte[] poolBytes = pool.toByteArray();
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int mbmdOff = align8(poolOff + poolBytes.length);
        int mbmdLen = 16 + n * McntExtDir.STRIDE_BLOCK_MODEL;
        int mextOff = align8(mbmdOff + mbmdLen);
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;

        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);

        bb.putInt(mbmdOff, McntExtDir.MBMD_MAGIC);
        bb.putInt(mbmdOff + 4, n);
        bb.putInt(mbmdOff + 8, hdrStride);
        bb.putInt(mbmdOff + 12, hdrVer);
        for (int i = 0; i < n; i++) {
            int src = order[i].intValue();
            int at = mbmdOff + 16 + i * McntExtDir.STRIDE_BLOCK_MODEL;
            bb.putLong(at, hashes[src]);
            bb.putInt(at + 8, pSpans[src][0]);
            bb.putInt(at + 12, pSpans[src][1]);
            bb.putInt(at + 16, tSpans[src][0]);
            bb.putInt(at + 20, tSpans[src][1]);
        }

        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MBMD_MAGIC);
        bb.putInt(mextOff + 20, mbmdOff);
        bb.putInt(mextOff + 24, mbmdLen);
        bb.putShort(mextOff + 28, (short) dirVer);
        bb.putShort(mextOff + 30, (short) 0);
        return raw;
    }

    private static void testMbmdBlockModels() {
        int st = McntExtDir.STRIDE_BLOCK_MODEL;
        check(McntExtDir.MBMD_MAGIC == 0x444D_424D && McntExtDir.MBMD_VERSION == 1 && st == 24
            && McntExtDir.BLOCK_MODELS_MAX_COUNT == 32_768
            && McntExtDir.BLOCK_MODELS_MAX_TEXTURES == 16
            && McntExtDir.BLOCK_MODELS_MAX_KEY_BYTES == 64
            && McntExtDir.BLOCK_MODELS_MAX_ID_BYTES == 256
            && McntExtDir.BLOCK_MODELS_MAX_TEXTURES_BYTES == 5_152, "MBMD constants");
        check(McntExtDir.isValidBlockModelTextureKey("all_0.a-b")
            && !McntExtDir.isValidBlockModelTextureKey("")
            && !McntExtDir.isValidBlockModelTextureKey("All")
            && McntExtDir.isValidBlockModelTextureValue("#all")
            && !McntExtDir.isValidBlockModelTextureValue("#")
            && McntExtDir.isValidBlockModelTextureValue("minecraft:block/stone")
            && !McntExtDir.isValidBlockModelTextureValue("a:../b"), "MBMD key/value validation");

        long h1 = Xxh64.hash("comp:stone_3");
        long h2 = Xxh64.hash("comp:plain");
        byte[] ok = buildMbmdMcnt(
            new long[] { h1, h2 },
            new String[] { "comp:block/tier_3", "minecraft:block/stone" },
            new String[] { "all=minecraft:block/stone,particle=#all", "" },
            1, 1, st, false);
        McntExtDir.Parsed p = McntExtDir.parse(ok);
        check(p.blockModels().length == 2, "MBMD valid parse count == 2");

        checkThrows(() -> McntExtDir.parse(buildMbmdMcnt(new long[] { h1 }, new String[] { "comp:block/t" }, new String[] { "" }, 2, 1, st, false)), "MBMD bad dirVer");
        checkThrows(() -> McntExtDir.parse(buildMbmdMcnt(new long[] { h1 }, new String[] { "comp:block/t" }, new String[] { "" }, 1, 2, st, false)), "MBMD bad hdrVer");
        checkThrows(() -> McntExtDir.parse(buildMbmdMcnt(new long[] { h1 }, new String[] { "comp:block/t" }, new String[] { "" }, 1, 1, 16, false)), "MBMD bad stride");
        checkThrows(() -> McntExtDir.parse(buildMbmdMcnt(new long[] { 0L }, new String[] { "comp:block/t" }, new String[] { "" }, 1, 1, st, false)), "MBMD zero hash");
        checkThrows(() -> McntExtDir.parse(buildMbmdMcnt(new long[] { h1, h1 }, new String[] { "comp:block/t", "comp:block/t" }, new String[] { "", "" }, 1, 1, st, false)), "MBMD dup hash");
        checkThrows(() -> McntExtDir.parse(buildMbmdMcnt(new long[] { h1, h2 }, new String[] { "comp:block/t", "comp:block/t" }, new String[] { "", "" }, 1, 1, st, true)), "MBMD unsorted");
        checkThrows(() -> McntExtDir.parse(buildMbmdMcnt(new long[] { h1 }, new String[] { "comp:../t" }, new String[] { "" }, 1, 1, st, false)), "MBMD bad parent");
        checkThrows(() -> McntExtDir.parse(buildMbmdMcnt(new long[] { h1 }, new String[] { "comp:block/t" }, new String[] { "all=minecraft:block/stone,all=minecraft:block/dirt" }, 1, 1, st, false)), "MBMD dup key");
        checkThrows(() -> McntExtDir.parse(buildMbmdMcnt(new long[] { h1 }, new String[] { "comp:block/t" }, new String[] { "all=minecraft:block/stone," }, 1, 1, st, false)), "MBMD trailing comma");
        checkThrows(() -> McntExtDir.parse(buildMbmdMcnt(new long[] { h1 }, new String[] { "comp:block/t" }, new String[] { "Bad=minecraft:block/stone" }, 1, 1, st, false)), "MBMD bad key");
        checkThrows(() -> McntExtDir.parse(buildMbmdMcnt(new long[] { h1 }, new String[] { "comp:block/t" }, new String[] { "all=a:../b" }, 1, 1, st, false)), "MBMD bad val");

        // Non-zero offset with empty textures rejected.
        byte[] emptyTex = buildMbmdMcnt(new long[] { h1 }, new String[] { "comp:block/t" }, new String[] { "" }, 1, 1, st, false);
        int rec0 = McntExtDir.parse(emptyTex).entries().get(Integer.valueOf(McntExtDir.MBMD_MAGIC)).offset() + 16;
        ByteBuffer.wrap(emptyTex).order(ByteOrder.LITTLE_ENDIAN).putInt(rec0 + 16, 1);
        checkThrows(() -> McntExtDir.parse(emptyTex), "MBMD non-zero off for empty textures");

        // HostCoreRuntime keep-first and clear.
        try {
            java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("marrow-mbmd-test");
            HostCoreRuntime rt = new HostCoreRuntime(
                new FfmNativeBackend(), tmp, HostAbi.MC_26_4_1, true, false, false);
            try {
                byte[] p2 = buildMbmdMcnt(new long[] { h1 }, new String[] { "comp:block/tier_9" }, new String[] { "" }, 1, 1, st, false);
                rt.loadContentDefs(ok, 0, true);
                rt.loadContentDefs(p2, 0, false);
                check("comp:block/tier_3".equals(rt.blockModel(h1).parent()), "HCR MBMD keep-first");
                check(rt.blockModel(h2).textures().isEmpty(), "HCR MBMD empty textures");
                rt.clearContentDefs();
                check(rt.blockModel(h1) == null, "HCR clearContentDefs clears MBMD");
            } finally {
                rt.shutdown();
                java.nio.file.Files.deleteIfExists(tmp);
            }
        } catch (java.io.IOException ioe) {
            throw new AssertionError(ioe);
        }
    }

    private static byte[] buildMbtcMcnt(
        long[] hashes, String[] froms, int[] tools, String[] targets,
        int dirVer, int hdrVer, int hdrStride, boolean swapFirstTwo
    ) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int n = hashes.length;
        int[][] fSp = new int[n][];
        int[][] tSp = new int[n][];
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            fSp[i] = addStr(pool, froms[i]);
            tSp[i] = addStr(pool, targets[i]);
            order[i] = Integer.valueOf(i);
        }
        Arrays.sort(order, (a, b) -> {
            int c = Long.compareUnsigned(hashes[a.intValue()], hashes[b.intValue()]);
            return c != 0 ? c : Integer.compare(tools[a.intValue()], tools[b.intValue()]);
        });
        if (swapFirstTwo && n >= 2) {
            Integer tmp = order[0]; order[0] = order[1]; order[1] = tmp;
        }
        byte[] poolBytes = pool.toByteArray();
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int off = align8(poolOff + poolBytes.length);
        int len = 16 + n * McntExtDir.STRIDE_TOOL_CHANGE;
        int mextOff = align8(off + len);
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolBytes.length);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        bb.putInt(off, McntExtDir.MBTC_MAGIC);
        bb.putInt(off + 4, n);
        bb.putInt(off + 8, hdrStride);
        bb.putInt(off + 12, hdrVer);
        for (int i = 0; i < n; i++) {
            int s = order[i].intValue();
            int at = off + 16 + i * McntExtDir.STRIDE_TOOL_CHANGE;
            bb.putLong(at, hashes[s]);
            bb.putInt(at + 8, fSp[s][0]);
            bb.putInt(at + 12, fSp[s][1]);
            bb.putInt(at + 16, tSp[s][0]);
            bb.putInt(at + 20, tSp[s][1]);
            bb.put(at + 24, (byte) tools[s]);
        }
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MBTC_MAGIC);
        bb.putInt(mextOff + 20, off);
        bb.putInt(mextOff + 24, len);
        bb.putShort(mextOff + 28, (short) dirVer);
        bb.putShort(mextOff + 30, (short) 0);
        return raw;
    }

    private static byte[] buildMradMcnt(long[] hashes, byte[][] waves, int dirVer, int hdrVer, int hdrStride) {
        int n = hashes.length;
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int off = align8(poolOff);
        int len = 16 + n * McntExtDir.STRIDE_RAIDER;
        int mextOff = align8(off + len);
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, 0);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        bb.putInt(off, McntExtDir.MRAD_MAGIC);
        bb.putInt(off + 4, n);
        bb.putInt(off + 8, hdrStride);
        bb.putInt(off + 12, hdrVer);
        for (int i = 0; i < n; i++) {
            int at = off + 16 + i * McntExtDir.STRIDE_RAIDER;
            bb.putLong(at, hashes[i]);
            System.arraycopy(waves[i], 0, raw, at + 8, 8);
        }
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MRAD_MAGIC);
        bb.putInt(mextOff + 20, off);
        bb.putInt(mextOff + 24, len);
        bb.putShort(mextOff + 28, (short) dirVer);
        bb.putShort(mextOff + 30, (short) 0);
        return raw;
    }

    private static byte[] buildMvthMcnt(long[] hashes, float[] dists, int[] rsvs, int dirVer, int hdrVer, int hdrStride) {
        int n = hashes.length;
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int off = align8(poolOff);
        int len = 16 + n * McntExtDir.STRIDE_VILLAGER_THREAT;
        int mextOff = align8(off + len);
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, ItemDef88.MCNT_VERSION);
        bb.putInt(8, 1 | McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, 0);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);
        bb.putInt(off, McntExtDir.MVTH_MAGIC);
        bb.putInt(off + 4, n);
        bb.putInt(off + 8, hdrStride);
        bb.putInt(off + 12, hdrVer);
        for (int i = 0; i < n; i++) {
            int at = off + 16 + i * McntExtDir.STRIDE_VILLAGER_THREAT;
            bb.putLong(at, hashes[i]);
            bb.putInt(at + 8, Float.floatToRawIntBits(dists[i]));
            bb.putInt(at + 12, rsvs[i]);
        }
        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 16, McntExtDir.MVTH_MAGIC);
        bb.putInt(mextOff + 20, off);
        bb.putInt(mextOff + 24, len);
        bb.putShort(mextOff + 28, (short) dirVer);
        bb.putShort(mextOff + 30, (short) 0);
        return raw;
    }

    private static void testMvthVillagerThreats() {
        check(McntExtDir.MVTH_MAGIC == 0x4854_564D && McntExtDir.MVTH_VERSION == 1
            && McntExtDir.STRIDE_VILLAGER_THREAT == 16 && McntExtDir.VILLAGER_THREATS_MAX_COUNT == 1_024
            && McntExtDir.VILLAGER_THREAT_MAX_DISTANCE == 64.0f, "MVTH constants");
        McntExtDir.Parsed p = McntExtDir.parse(buildMvthMcnt(new long[] { 10L, 20L }, new float[] { 12.0f, 64.0f }, new int[] { 0, 0 }, 1, 1, 16));
        check(p.villagerThreats().length == 2 && p.villagerThreats()[0].distance() == 12.0f && p.villagerThreats()[1].distance() == 64.0f, "MVTH roundtrip");
        checkThrows(() -> McntExtDir.parse(buildMvthMcnt(new long[] { 0L }, new float[] { 8.0f }, new int[] { 0 }, 1, 1, 16)), "MVTH zero hash");
        checkThrows(() -> McntExtDir.parse(buildMvthMcnt(new long[] { 10L, 10L }, new float[] { 8.0f, 9.0f }, new int[] { 0, 0 }, 1, 1, 16)), "MVTH dup");
        checkThrows(() -> McntExtDir.parse(buildMvthMcnt(new long[] { 20L, 10L }, new float[] { 8.0f, 9.0f }, new int[] { 0, 0 }, 1, 1, 16)), "MVTH unsorted");
        checkThrows(() -> McntExtDir.parse(buildMvthMcnt(new long[] { 10L }, new float[] { 0.0f }, new int[] { 0 }, 1, 1, 16)), "MVTH 0 dist");
        checkThrows(() -> McntExtDir.parse(buildMvthMcnt(new long[] { 10L }, new float[] { -1.0f }, new int[] { 0 }, 1, 1, 16)), "MVTH neg dist");
        checkThrows(() -> McntExtDir.parse(buildMvthMcnt(new long[] { 10L }, new float[] { 64.5f }, new int[] { 0 }, 1, 1, 16)), "MVTH >64");
        checkThrows(() -> McntExtDir.parse(buildMvthMcnt(new long[] { 10L }, new float[] { Float.NaN }, new int[] { 0 }, 1, 1, 16)), "MVTH NaN");
        checkThrows(() -> McntExtDir.parse(buildMvthMcnt(new long[] { 10L }, new float[] { 8.0f }, new int[] { 1 }, 1, 1, 16)), "MVTH rsv!=0");
        checkThrows(() -> McntExtDir.parse(buildMvthMcnt(new long[] { 10L }, new float[] { 8.0f }, new int[] { 0 }, 2, 1, 16)), "MVTH bad dirVer");
        checkThrows(() -> McntExtDir.parse(buildMvthMcnt(new long[] { 10L }, new float[] { 8.0f }, new int[] { 0 }, 1, 2, 16)), "MVTH bad hdrVer");
        checkThrows(() -> McntExtDir.parse(buildMvthMcnt(new long[] { 10L }, new float[] { 8.0f }, new int[] { 0 }, 1, 1, 24)), "MVTH bad stride");
    }

    private static void testMradRaiders() {
        check(McntExtDir.MRAD_MAGIC == 0x4441_524D && McntExtDir.MRAD_VERSION == 1
            && McntExtDir.STRIDE_RAIDER == 16 && McntExtDir.RAIDERS_MAX_COUNT == 1_024
            && McntExtDir.RAIDER_WAVE_COUNT == 8 && McntExtDir.RAIDER_MAX_PER_WAVE == 64, "MRAD constants");
        byte[] w1 = new byte[] { 0, 0, 0, 1, 1, 2, 1, 2 };
        byte[] w2 = new byte[] { 0, 1, 0, 0, 0, 0, 0, 64 };
        McntExtDir.Parsed p = McntExtDir.parse(buildMradMcnt(new long[] { 10L, 20L }, new byte[][] { w1, w2 }, 1, 1, 16));
        check(p.raiders().length == 2, "MRAD count 2");
        check(p.raiders()[0].countForWave(3, false, 7) == 1, "MRAD wave 3");
        check(p.raiders()[0].countForWave(5, false, 7) == 2, "MRAD wave 5");
        check(p.raiders()[1].countForWave(8, true, 7) == 64, "MRAD bonus wave uses numGroups");
        check(p.raiders()[1].countForWave(8, false, 7) == 0, "MRAD out-of-range wave 0");
        checkThrows(() -> McntExtDir.parse(buildMradMcnt(new long[] { 0L }, new byte[][] { w1 }, 1, 1, 16)), "MRAD zero hash");
        checkThrows(() -> McntExtDir.parse(buildMradMcnt(new long[] { 10L, 10L }, new byte[][] { w1, w2 }, 1, 1, 16)), "MRAD dup hash");
        checkThrows(() -> McntExtDir.parse(buildMradMcnt(new long[] { 20L, 10L }, new byte[][] { w1, w2 }, 1, 1, 16)), "MRAD unsorted");
        checkThrows(() -> McntExtDir.parse(buildMradMcnt(new long[] { 10L }, new byte[][] { new byte[8] }, 1, 1, 16)), "MRAD all-zero");
        checkThrows(() -> McntExtDir.parse(buildMradMcnt(new long[] { 10L }, new byte[][] { new byte[] { 0, 65, 0, 0, 0, 0, 0, 0 } }, 1, 1, 16)), "MRAD >64");
        checkThrows(() -> McntExtDir.parse(buildMradMcnt(new long[] { 10L }, new byte[][] { w1 }, 2, 1, 16)), "MRAD bad dirVer");
        checkThrows(() -> McntExtDir.parse(buildMradMcnt(new long[] { 10L }, new byte[][] { w1 }, 1, 2, 16)), "MRAD bad hdrVer");
        checkThrows(() -> McntExtDir.parse(buildMradMcnt(new long[] { 10L }, new byte[][] { w1 }, 1, 1, 24)), "MRAD bad stride");
    }

    private static void testMbtcToolChanges() {
        int st = McntExtDir.STRIDE_TOOL_CHANGE;
        check(McntExtDir.MBTC_MAGIC == 0x4354_424D && McntExtDir.MBTC_VERSION == 1 && st == 32
            && McntExtDir.TOOL_CHANGES_MAX_COUNT == 4_096
            && McntExtDir.TOOL_CHANGE_AXE == 0 && McntExtDir.TOOL_CHANGE_SHOVEL == 1
            && McntExtDir.TOOL_CHANGE_HOE == 2 && McntExtDir.TOOL_CHANGE_MAX == 2, "MBTC constants");
        String f = "sb:soil";
        long hf = Xxh64.hash(f);
        byte[] ok = buildMbtcMcnt(
            new long[] { hf, hf }, new String[] { f, f }, new int[] { 2, 1 },
            new String[] { "minecraft:farmland", "minecraft:dirt_path" }, 1, 1, st, false);
        McntExtDir.Parsed p = McntExtDir.parse(ok);
        check(p.toolChanges().length == 2 && p.toolChanges()[0].tool() == 1 && p.toolChanges()[1].tool() == 2, "MBTC sorted");

        checkThrows(() -> McntExtDir.parse(buildMbtcMcnt(new long[] { hf }, new String[] { f }, new int[] { 0 }, new String[] { "sb:b" }, 2, 1, st, false)), "MBTC bad dirVer");
        checkThrows(() -> McntExtDir.parse(buildMbtcMcnt(new long[] { hf }, new String[] { f }, new int[] { 0 }, new String[] { "sb:b" }, 1, 2, st, false)), "MBTC bad hdrVer");
        checkThrows(() -> McntExtDir.parse(buildMbtcMcnt(new long[] { hf }, new String[] { f }, new int[] { 0 }, new String[] { "sb:b" }, 1, 1, 24, false)), "MBTC bad stride");
        checkThrows(() -> McntExtDir.parse(buildMbtcMcnt(new long[] { 0L }, new String[] { f }, new int[] { 0 }, new String[] { "sb:b" }, 1, 1, st, false)), "MBTC zero hash");
        checkThrows(() -> McntExtDir.parse(buildMbtcMcnt(new long[] { hf ^ 1L }, new String[] { f }, new int[] { 0 }, new String[] { "sb:b" }, 1, 1, st, false)), "MBTC forged hash");
        checkThrows(() -> McntExtDir.parse(buildMbtcMcnt(new long[] { hf }, new String[] { f }, new int[] { 3 }, new String[] { "sb:b" }, 1, 1, st, false)), "MBTC tool 3");
        checkThrows(() -> McntExtDir.parse(buildMbtcMcnt(new long[] { hf }, new String[] { f }, new int[] { 0 }, new String[] { f }, 1, 1, st, false)), "MBTC self-loop");
        checkThrows(() -> McntExtDir.parse(buildMbtcMcnt(new long[] { hf, hf }, new String[] { f, f }, new int[] { 1, 1 }, new String[] { "sb:a", "sb:b" }, 1, 1, st, false)), "MBTC dup key");
        checkThrows(() -> McntExtDir.parse(buildMbtcMcnt(new long[] { hf, hf }, new String[] { f, f }, new int[] { 1, 2 }, new String[] { "sb:a", "sb:b" }, 1, 1, st, true)), "MBTC unsorted");
        int rec0 = p.entries().get(Integer.valueOf(McntExtDir.MBTC_MAGIC)).offset() + 16;
        byte[] badFl = ok.clone(); badFl[rec0 + 25] = 1;
        checkThrows(() -> McntExtDir.parse(badFl), "MBTC non-zero flags");
        byte[] badR0 = ok.clone(); badR0[rec0 + 26] = 1;
        checkThrows(() -> McntExtDir.parse(badR0), "MBTC non-zero rsv0");
        byte[] badR1 = ok.clone(); badR1[rec0 + 28] = 1;
        checkThrows(() -> McntExtDir.parse(badR1), "MBTC non-zero rsv1");
    }
}
