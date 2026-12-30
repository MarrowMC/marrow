package com.marrow.mc264;

import com.marrow.hostcore.ClientMediaCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.Xxh64;
import java.nio.charset.StandardCharsets;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/**
 * Unit tests for Pillar R PR 2: {@code ED_FLAG_*} bits 15..19, {@code HC_*} 145..153,
 * {@code SYNC_OP_NARRATE = 610}, narrator validation/rate-limit/headless guard,
 * {@link Mc264WorldTelemetry} bad-arg checks, and (with runtime CP) {@code Data.fluid_info},
 * {@code formatPossibleProps}, and {@code encodeComponentsTag} + loot-seed redaction.
 */
public final class Mc264PillarRPr2Test {
    private static int checks;

    private enum TestCadence implements net.minecraft.util.StringRepresentable {
        QUORUM("quorum"),
        VESPER("vesper"),
        CINDER_LOW("cinder_low");

        private final String serialized;

        TestCadence(String serialized) { this.serialized = serialized; }

        @Override
        public String getSerializedName() { return serialized; }
    }

    private Mc264PillarRPr2Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("[Mc264PillarRPr2Test] " + msg);
    }

    private static void checkEq(long exp, long got, String msg) {
        check(exp == got, msg + ": expected " + exp + " got " + got);
    }

    private static boolean hasClass(String name) {
        try { Class.forName(name, false, Mc264PillarRPr2Test.class.getClassLoader()); return true; }
        catch (Throwable t) { return false; }
    }

    private static void testConstantsAndValidation() {
        checkEq(1 << 15, ServerEventCodec.ED_FLAG_USING_ITEM, "ED_FLAG_USING_ITEM");
        checkEq(1 << 16, ServerEventCodec.ED_FLAG_IN_WATER_OR_RAIN, "ED_FLAG_IN_WATER_OR_RAIN");
        checkEq(1 << 17, ServerEventCodec.ED_FLAG_SHEARABLE, "ED_FLAG_SHEARABLE");
        checkEq(1 << 18, ServerEventCodec.ED_FLAG_IS_ANIMAL, "ED_FLAG_IS_ANIMAL");
        checkEq(1 << 19, ServerEventCodec.ED_FLAG_IS_MINECART, "ED_FLAG_IS_MINECART");

        for (int op = HostCallCodec.HC_ENTITY_SOUNDS; op <= HostCallCodec.HC_FLUID_INFO; op++) {
            check(HostCallCodec.isHostCallOp(op), "isHostCallOp " + op);
        }
        checkEq(155, HostCallCodec.HC_ENTITY_SOUNDS, "HC_ENTITY_SOUNDS");
        checkEq(163, HostCallCodec.HC_FLUID_INFO, "HC_FLUID_INFO");
        checkEq(610, ClientMediaCodec.SYNC_OP_NARRATE, "SYNC_OP_NARRATE");
        check(ClientMediaCodec.isClientSyncOp(610), "610 isClientSyncOp");
        check(ClientMediaCodec.isClientSyncOp(611), "611 isClientSyncOp");
        check(ClientMediaCodec.isClientSyncOp(613), "613 isClientSyncOp");
        check(ClientMediaCodec.isClientSyncOp(614), "614 isClientSyncOp");
        check(ClientMediaCodec.isClientSyncOp(615), "615 isClientSyncOp");
        check(ClientMediaCodec.isClientSyncOp(616), "616 isClientSyncOp");
        check(ClientMediaCodec.isClientSyncOp(617), "617 is client sync op");
        check(ClientMediaCodec.isClientSyncOp(618), "618 isClientSyncOp");
        check(ClientMediaCodec.isClientSyncOp(619), "619 isClientSyncOp");
        check(ClientMediaCodec.isClientSyncOp(620), "620 is client sync op");
        check(ClientMediaCodec.isClientSyncOp(621), "621 is client sync op");
        check(ClientMediaCodec.isClientSyncOp(622), "622 is client sync op");
        check(ClientMediaCodec.isClientSyncOp(623), "623 is client sync op");
        check(!ClientMediaCodec.isClientSyncOp(628), "628 unassigned");
        check(!ClientMediaCodec.isCommonSyncOp(610), "610 not common");

        // Narrate payload validation & rate limit helper (pure, no MC classes).
        byte[] ok = "Hello".getBytes(StandardCharsets.UTF_8);
        check(Mc264ClientVoices.isValidNarrateText(ok, 0, ok.length), "valid narrate text");
        check(!Mc264ClientVoices.isValidNarrateText(ok, 0, 0), "reject empty narrate");
        check(!Mc264ClientVoices.isValidNarrateText(new byte[257], 0, 257), "reject >256 narrate");
        byte[] ctrl = "Hi\n".getBytes(StandardCharsets.UTF_8);
        check(!Mc264ClientVoices.isValidNarrateText(ctrl, 0, ctrl.length), "reject newline narrate");
        byte[] badUtf8 = new byte[] { (byte) 0xFF, (byte) 0xFE };
        check(!Mc264ClientVoices.isValidNarrateText(badUtf8, 0, 2), "reject invalid UTF-8 narrate");
        check(Mc264ClientVoices.tryAcquireNarrateSlot(10_000_000_000L), "first narrate allowed");
        check(!Mc264ClientVoices.tryAcquireNarrateSlot(10_500_000_000L), "within 1s rate-limited");
        check(Mc264ClientVoices.tryAcquireNarrateSlot(11_000_000_000L), "after 1s allowed");
        Mc264ClientVoices.resetNarrateRateLimit();
        check(Mc264ClientVoices.tryAcquireNarrateSlot(11_100_000_000L), "reset clears rate limit");
        Mc264ClientVoices.resetNarrateRateLimit();

        // Bad-arg checks on Mc264WorldTelemetry.
        byte[] out = new byte[64];
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264WorldTelemetry.hcEntitySounds(null, new byte[4], 4, out, 64), "sounds bad len");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL, Mc264WorldTelemetry.hcEntitySounds(null, new byte[8], 8, out, 16), "sounds small out");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264WorldTelemetry.hcEntityContainerSlots(null, new byte[8], 8, out, 64), "cont bad len");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264WorldTelemetry.hcWorldTelemetry(null, new byte[8], 8, out, 64), "wt bad len");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264WorldTelemetry.hcItemMetaEx(null, new byte[8], 8, out, 64), "meta bad len");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264WorldTelemetry.hcItemDestroySpeed(null, new byte[8], 8, out, 64), "spd bad len");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264WorldTelemetry.hcItemComponentsSnbt(null, new byte[8], 8, out, 64), "snbt bad len");
        {
            byte[] snbtBadInc = new byte[20];
            snbtBadInc[12] = 2;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264WorldTelemetry.hcItemComponentsSnbt(null, snbtBadInc, 20, out, 64), "snbt bad include_defaults");
            byte[] snbtRender = new byte[20];
            HostCallCodec.putLe64(snbtRender, 0, HostCallCodec.packClientRenderStackKey(1, 1));
            checkEq(12, Mc264WorldTelemetry.hcItemComponentsSnbt(null, snbtRender, 20, out, 64), "snbt render key len");
            checkEq(-1L, HostCallCodec.getLe64(out, 0), "snbt render key returns -1");
            check(Mc264BlockOps.clientConnectionRegistryAccess() == null, "clientConnectionRegistryAccess null without lookup");
        }
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264WorldTelemetry.hcItemTooltipLinesServer(null, new byte[8], 8, out, 64), "tt bad len");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264WorldTelemetry.hcBlockPossibleProps(null, new byte[4], 4, out, 64), "props bad len");
        // #2082: SYNC_OP_BLOCK_STATE_PROP_VALUES (955, common, read-only) validation.
        {
            final int pvOp = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_BLOCK_STATE_PROP_VALUES;
            checkEq(955, pvOp, "i2082: sync op 955");
            check(com.marrow.hostcore.ServerPolicyCodec.isServerPolicySyncOp(pvOp), "i2082: in range");
            checkEq(12, com.marrow.hostcore.ServerPolicyCodec.BLOCK_STATE_PROP_VALUES_REQ_HDR_BYTES, "i2082: hdr bytes");
            checkEq(8192, com.marrow.hostcore.ServerPolicyCodec.BLOCK_STATE_PROP_VALUES_MAX_BYTES, "i2082: max bytes");
            byte[] pvReq = new byte[16];
            HostCallCodec.putLe32(pvReq, 0, 1);
            HostCallCodec.putLe32(pvReq, 4, 32);
            HostCallCodec.putLe32(pvReq, 8, 4);
            System.arraycopy("axis".getBytes(StandardCharsets.UTF_8), 0, pvReq, 12, 4);
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, pvOp, null, 16, out, 64), "i2082: null in");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, pvOp, pvReq, 12, out, 64), "i2082: empty name");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, pvOp, pvReq, 15, out, 64), "i2082: len mismatch");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, pvOp, new byte[77], 77, out, 64), "i2082: >64 name");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL, Mc264ServerPolicy.handleSyncCall(null, pvOp, pvReq, 16, out, 11), "i2082: small outCap");
            checkEq(HostCallCodec.HC_ERR_TOO_SMALL, Mc264ServerPolicy.handleSyncCall(null, pvOp, pvReq, 16, new byte[11], 64), "i2082: small out");
            byte[] badName = pvReq.clone();
            badName[13] = '=';
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, pvOp, badName, 16, out, 64), "i2082: '=' rejected");
            badName[13] = (byte) 0xFF;
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264ServerPolicy.handleSyncCall(null, pvOp, badName, 16, out, 64), "i2082: bad utf8 rejected");
            checkEq(12, Mc264ServerPolicy.handleSyncCall(null, pvOp, pvReq, 16, out, 64), "i2082: null adapter 12B");
            checkEq(-1L, HostCallCodec.getLe64(out, 0), "i2082: null adapter -> -1");
        }
        checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264WorldTelemetry.hcFluidInfo(new byte[4], 4, out, 64), "fluid bad len");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL, Mc264WorldTelemetry.hcFluidInfo(new byte[8], 8, out, 56), "fluid small out");
    }

    private static void testBootstrapped() {
        if (!hasClass("org.slf4j.LoggerFactory") || !hasClass("io.netty.handler.codec.DecoderException")) {
            System.out.println("[Mc264PillarRPr2Test] skipping Bootstrap checks (compile-only CP)");
            return;
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        // FluidInfo: water, lava, empty
        byte[] req = new byte[8];
        byte[] out = new byte[57];
        HostCallCodec.putLe64(req, 0, Xxh64.hash("minecraft:water"));
        checkEq(57, Mc264WorldTelemetry.hcFluidInfo(req, 8, out, 57), "water len");
        checkEq(1, out[0], "water present");
        check(HostCallCodec.getLe32(out, 1) > 0, "water block_state_id > 0");
        checkEq(1000, HostCallCodec.getLe32(out, 5), "water density");
        checkEq(300_000, HostCallCodec.getLe32(out, 13), "water temp_mk");
        checkEq(Xxh64.hash("minecraft:water_bucket"), HostCallCodec.getLe64(out, 17), "water bucket");
        checkEq(Xxh64.hash("minecraft:item.bucket.fill"), HostCallCodec.getLe64(out, 25), "water fill sound");
        checkEq(Xxh64.hash("minecraft:item.bucket.empty"), HostCallCodec.getLe64(out, 33), "water empty sound");
        checkEq(Xxh64.hash("minecraft:block.fire.extinguish"), HostCallCodec.getLe64(out, 41), "water vaporize sound");
        checkEq(0, out[49], "water lum");

        HostCallCodec.putLe64(req, 0, Xxh64.hash("minecraft:lava"));
        checkEq(57, Mc264WorldTelemetry.hcFluidInfo(req, 8, out, 57), "lava len");
        checkEq(1, out[0], "lava present");
        checkEq(3000, HostCallCodec.getLe32(out, 5), "lava density");
        checkEq(6000, HostCallCodec.getLe32(out, 9), "lava viscosity");
        checkEq(1_300_000, HostCallCodec.getLe32(out, 13), "lava temp_mk");
        checkEq(15, out[49], "lava lum");
        checkEq(0, HostCallCodec.getLe64(out, 41), "lava vaporize 0");

        HostCallCodec.putLe64(req, 0, Xxh64.hash("minecraft:empty"));
        checkEq(57, Mc264WorldTelemetry.hcFluidInfo(req, 8, out, 57), "empty len");
        checkEq(0, out[0], "empty absent");

        // Block possible props
        check("".equals(Mc264WorldTelemetry.formatPossibleProps(Blocks.STONE)), "stone stateless");
        String lampProps = Mc264WorldTelemetry.formatPossibleProps(Blocks.REDSTONE_LAMP);
        check(lampProps.contains("lit=true,false\n"), "redstone_lamp lit prop: " + lampProps);
        // #2082: block_state_prop_values on real 26.4.1 oak_log, stone, custom EnumProperty, size probe, short buffer, unknown state.
        {
            byte[] pvOut = new byte[64];
            // oak_log axis: size probe (reqMax = 0)
            checkEq(12, Mc264WorldTelemetry.encodeBlockStatePropValues(Blocks.OAK_LOG.defaultBlockState(), "axis", 0, pvOut, 64), "i2082: oak_log probe len");
            checkEq(6L, HostCallCodec.getLe64(pvOut, 0), "i2082: oak_log probe total");
            checkEq(0, HostCallCodec.getLe32(pvOut, 8), "i2082: oak_log probe copied 0");
            // oak_log axis: short buffer (reqMax = 3)
            checkEq(15, Mc264WorldTelemetry.encodeBlockStatePropValues(Blocks.OAK_LOG.defaultBlockState(), "axis", 3, pvOut, 64), "i2082: oak_log short len");
            checkEq(6L, HostCallCodec.getLe64(pvOut, 0), "i2082: oak_log short total");
            checkEq(3, HostCallCodec.getLe32(pvOut, 8), "i2082: oak_log short copied 3");
            check("x\ny".equals(new String(pvOut, 12, 3, StandardCharsets.UTF_8)), "i2082: oak_log short prefix");
            // oak_log axis: full read
            checkEq(18, Mc264WorldTelemetry.encodeBlockStatePropValues(Blocks.OAK_LOG.defaultBlockState(), "axis", 52, pvOut, 64), "i2082: oak_log full len");
            checkEq(6L, HostCallCodec.getLe64(pvOut, 0), "i2082: oak_log full total");
            check("x\ny\nz\n".equals(new String(pvOut, 12, 6, StandardCharsets.UTF_8)), "i2082: oak_log axis x/y/z");
            // stone has no axis; null/unknown state returns -1
            checkEq(12, Mc264WorldTelemetry.encodeBlockStatePropValues(Blocks.STONE.defaultBlockState(), "axis", 52, pvOut, 64), "i2082: stone no axis len");
            checkEq(-1L, HostCallCodec.getLe64(pvOut, 0), "i2082: stone no axis -> -1");
            checkEq(12, Mc264WorldTelemetry.encodeBlockStatePropValues(null, "axis", 52, pvOut, 64), "i2082: null state len");
            checkEq(-1L, HostCallCodec.getLe64(pvOut, 0), "i2082: null state -> -1");
            // Custom EnumProperty with unfamiliar names in declaration order.
            var customProp = net.minecraft.world.level.block.state.properties.EnumProperty.create("cadence", TestCadence.class);
            String wantCustom = "quorum\nvesper\ncinder_low\n";
            checkEq(12 + wantCustom.length(), Mc264WorldTelemetry.encodePropertyValues(customProp, 52, pvOut, 64), "i2082: custom enum len");
            checkEq(wantCustom.length(), HostCallCodec.getLe64(pvOut, 0), "i2082: custom enum total");
            check(wantCustom.equals(new String(pvOut, 12, wantCustom.length(), StandardCharsets.UTF_8)), "i2082: custom enum values");
            // End-to-end via Mc264Adapter + Mc264ServerPolicy.handleSyncCall for oak_log and unknown state IDs.
            try {
                java.nio.file.Path tmp = java.nio.file.Files.createTempDirectory("marrow-r2-2082-");
                com.marrow.hostcore.HostCoreRuntime rt = new com.marrow.hostcore.HostCoreRuntime(
                    com.marrow.hostcore.NativeBackend.create(), tmp, com.marrow.hostcore.HostAbi.MC_26_4_1, true, false, true);
                try {
                    Mc264Adapter ad = new Mc264Adapter(rt);
                    int oakId = net.minecraft.world.level.block.Block.getId(Blocks.OAK_LOG.defaultBlockState());
                    byte[] pvReq = new byte[16];
                    HostCallCodec.putLe32(pvReq, 0, oakId);
                    HostCallCodec.putLe32(pvReq, 4, 52);
                    HostCallCodec.putLe32(pvReq, 8, 4);
                    System.arraycopy("axis".getBytes(StandardCharsets.UTF_8), 0, pvReq, 12, 4);
                    checkEq(18, Mc264ServerPolicy.handleSyncCall(ad, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_BLOCK_STATE_PROP_VALUES, pvReq, 16, pvOut, 64), "i2082: adapter oak_log");
                    check("x\ny\nz\n".equals(new String(pvOut, 12, 6, StandardCharsets.UTF_8)), "i2082: adapter oak_log text");
                    for (int badId : new int[] { -1, 0x3FFF_FFFF, 0xC000_0000, com.marrow.hostcore.HostCoreRuntime.MOD_BLOCK_STATE_BIT | 9999 }) {
                        HostCallCodec.putLe32(pvReq, 0, badId);
                        checkEq(12, Mc264ServerPolicy.handleSyncCall(ad, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_BLOCK_STATE_PROP_VALUES, pvReq, 16, pvOut, 64), "i2082: unknown id len " + badId);
                        checkEq(-1L, HostCallCodec.getLe64(pvOut, 0), "i2082: unknown id -> -1 " + badId);
                    }
                } finally {
                    rt.shutdown();
                    try (var w = java.nio.file.Files.walk(tmp)) {
                        w.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                            try { java.nio.file.Files.deleteIfExists(p); } catch (java.io.IOException ignored) {}
                        });
                    }
                }
            } catch (java.io.IOException ioe) {
                throw new AssertionError(ioe);
            }
        }

        // Bind item components (after verifying hcFluidInfo is NPE-safe pre-bind) and test SNBT + loot-seed redaction.
        net.minecraft.core.HolderLookup.Provider worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
        net.minecraft.core.HolderLookup.Provider regs = net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
        for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> p
            : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(regs)) {
            p.apply();
        }
        RegistryOps<Tag> ops = RegistryOps.create(NbtOps.INSTANCE, regs);
        ItemStack pick = new ItemStack(Items.DIAMOND_PICKAXE);
        CompoundTag patch = Mc264WorldTelemetry.encodeComponentsTag(pick, false, ops);
        check(patch != null && patch.isEmpty(), "default pickaxe empty patch");
        CompoundTag full = Mc264WorldTelemetry.encodeComponentsTag(pick, true, ops);
        check(full != null && full.contains("minecraft:max_damage"), "full pickaxe has max_damage");

        CompoundTag root = new CompoundTag();
        CompoundTag loot = new CompoundTag();
        loot.putString("loot_table", "minecraft:chests/simple_dungeon");
        loot.putLong("seed", 123456789L);
        root.put("minecraft:container_loot", loot);
        Mc264WorldTelemetry.redactContainerLootSeed(root);
        check(!loot.contains("seed") && loot.contains("loot_table"), "loot seed redacted");

        // #1724: client-side item_components_snbt encoding, named sword, recursive loot-seed redaction, and ClientLookup gating.
        ItemStack sword = new ItemStack(Items.DIAMOND_SWORD);
        sword.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
            net.minecraft.network.chat.Component.literal("Dawnbreaker"));
        ItemStack safeSword = Mc264WorldTelemetry.sanitizeClientStackForSnbt(sword, regs);
        check(safeSword != null, "sanitizeClientStackForSnbt keeps named sword");
        byte[] snbtOut = new byte[256];
        int snbtRc = Mc264WorldTelemetry.encodeItemComponentsSnbtReply(safeSword, false, regs, 240, snbtOut, snbtOut.length);
        check(snbtRc > 12, "named sword snbt reply > 12");
        long snbtTotal = HostCallCodec.getLe64(snbtOut, 0);
        int snbtCopy = HostCallCodec.getLe32(snbtOut, 8);
        String snbtStr = new String(snbtOut, 12, snbtCopy, java.nio.charset.StandardCharsets.UTF_8);
        check(snbtTotal == snbtCopy && snbtStr.contains("minecraft:custom_name") && snbtStr.contains("Dawnbreaker"),
            "named sword snbt contains custom_name: " + snbtStr);
        // Probe with reqMax=0 returns total length and 0 copied bytes.
        checkEq(12, Mc264WorldTelemetry.encodeItemComponentsSnbtReply(safeSword, false, regs, 0, snbtOut, snbtOut.length), "snbt probe len");
        checkEq(snbtTotal, HostCallCodec.getLe64(snbtOut, 0), "snbt probe total");
        checkEq(0, HostCallCodec.getLe32(snbtOut, 8), "snbt probe copy_len 0");

        // Nested container_loot.seed inside a shulker box is recursively redacted for client SNBT.
        ItemStack innerChest = new ItemStack(Items.CHEST);
        innerChest.set(net.minecraft.core.component.DataComponents.CONTAINER_LOOT,
            new net.minecraft.world.item.component.SeededContainerLoot(
                net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.LOOT_TABLE,
                    net.minecraft.resources.Identifier.withDefaultNamespace("chests/simple_dungeon")),
                987654321L));
        ItemStack outerBox = new ItemStack(Items.SHULKER_BOX);
        outerBox.set(net.minecraft.core.component.DataComponents.CONTAINER,
            net.minecraft.world.item.component.ItemContainerContents.fromItems(java.util.List.of(innerChest)));
        ItemStack safeBox = Mc264WorldTelemetry.sanitizeClientStackForSnbt(outerBox, regs);
        check(safeBox != null, "sanitizeClientStackForSnbt accepts shulker with loot chest");
        byte[] boxOut = new byte[1024];
        int boxRc = Mc264WorldTelemetry.encodeItemComponentsSnbtReply(safeBox, false, regs, 1000, boxOut, boxOut.length);
        check(boxRc > 12, "nested loot box snbt encoded");
        String boxSnbt = new String(boxOut, 12, HostCallCodec.getLe32(boxOut, 8), java.nio.charset.StandardCharsets.UTF_8);
        check(boxSnbt.contains("chests/simple_dungeon") && !boxSnbt.contains("987654321"),
            "nested loot seed recursively redacted: " + boxSnbt);

        // ClientLookup off-thread gate returns null; on-thread returns connectionRegistryAccess.
        net.minecraft.core.RegistryAccess frozen =
            net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        boolean[] onThread = { false };
        Mc264BlockOps.setClientLookup(new Mc264BlockOps.ClientLookup() {
            @Override public net.minecraft.world.level.Level levelForDim(int dim) { return null; }
            @Override public net.minecraft.world.entity.player.Player localPlayer() { return null; }
            @Override public boolean isClientThread() { return onThread[0]; }
            @Override public net.minecraft.core.RegistryAccess connectionRegistryAccess() { return frozen; }
        });
        try {
            check(Mc264BlockOps.clientConnectionRegistryAccess() == null, "off-thread clientConnectionRegistryAccess is null");
            onThread[0] = true;
            check(Mc264BlockOps.clientConnectionRegistryAccess() == frozen, "on-thread clientConnectionRegistryAccess returns connection regs");
        } finally {
            Mc264BlockOps.setClientLookup(null);
        }

        // #1347: buildUseBlockHit centers on all 6 faces (including negative coords) & shouldSwingUseBlock.
        double[][] expectedHits = {
            { 10.5d, 64.0d, -4.5d }, // 0 DOWN
            { 10.5d, 65.0d, -4.5d }, // 1 UP
            { 10.5d, 64.5d, -5.0d }, // 2 NORTH
            { 10.5d, 64.5d, -4.0d }, // 3 SOUTH
            { 10.0d, 64.5d, -4.5d }, // 4 WEST
            { 11.0d, 64.5d, -4.5d }, // 5 EAST
        };
        net.minecraft.core.Direction[] expectedDirs = {
            net.minecraft.core.Direction.DOWN,
            net.minecraft.core.Direction.UP,
            net.minecraft.core.Direction.NORTH,
            net.minecraft.core.Direction.SOUTH,
            net.minecraft.core.Direction.WEST,
            net.minecraft.core.Direction.EAST,
        };
        net.minecraft.core.BlockPos wantPos = new net.minecraft.core.BlockPos(10, 64, -5);
        for (int face = 0; face < 6; face++) {
            net.minecraft.world.phys.BlockHitResult hit = Mc264ClientVoices.buildUseBlockHit(10, 64, -5, face);
            check(hit != null, "buildUseBlockHit non-null face=" + face);
            check(hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK, "hit type BLOCK face=" + face);
            check(wantPos.equals(hit.getBlockPos()), "hit pos face=" + face);
            check(hit.getDirection() == expectedDirs[face], "hit dir face=" + face);
            check(!hit.isInside(), "hit not inside face=" + face);
            net.minecraft.world.phys.Vec3 loc = hit.getLocation();
            check(loc.x == expectedHits[face][0] && loc.y == expectedHits[face][1] && loc.z == expectedHits[face][2],
                "hit center face=" + face + " got " + loc);
        }
        check(Mc264ClientVoices.shouldSwingUseBlock(net.minecraft.world.InteractionResult.SUCCESS), "SUCCESS swings");
        check(!Mc264ClientVoices.shouldSwingUseBlock(net.minecraft.world.InteractionResult.SUCCESS_SERVER), "SUCCESS_SERVER no client swing");
        check(!Mc264ClientVoices.shouldSwingUseBlock(net.minecraft.world.InteractionResult.CONSUME), "CONSUME no client swing");
        check(!Mc264ClientVoices.shouldSwingUseBlock(net.minecraft.world.InteractionResult.PASS), "PASS no swing");
        check(!Mc264ClientVoices.shouldSwingUseBlock(net.minecraft.world.InteractionResult.FAIL), "FAIL no swing");
        check(!Mc264ClientVoices.shouldSwingUseBlock(net.minecraft.world.InteractionResult.TRY_WITH_EMPTY_HAND), "TRY_WITH_EMPTY_HAND no swing");
        check(!Mc264ClientVoices.shouldSwingUseBlock(null), "null result no swing");

        // #1402: real Music / SoundEvent / RandomSource hooks + headless guard.
        Mc264ClientVoices.resetMusicDelays();
        String prevHeadless = System.getProperty("marrow.headless");
        try {
            System.clearProperty("marrow.headless");
            net.minecraft.resources.Identifier gameId = net.minecraft.resources.Identifier.fromNamespaceAndPath("minecraft", "music.game");
            net.minecraft.resources.Identifier menuId = net.minecraft.resources.Identifier.fromNamespaceAndPath("minecraft", "music.menu");
            net.minecraft.sounds.Music gameMusic = new net.minecraft.sounds.Music(
                net.minecraft.core.Holder.direct(net.minecraft.sounds.SoundEvent.createVariableRangeEvent(gameId)),
                12000, 24000, false);
            net.minecraft.sounds.Music menuMusic = new net.minecraft.sounds.Music(
                net.minecraft.core.Holder.direct(net.minecraft.sounds.SoundEvent.createVariableRangeEvent(menuId)),
                20, 600, true);
            net.minecraft.util.RandomSource rng = net.minecraft.util.RandomSource.create(42L);

            // Empty fast path returns vanilla values.
            checkEq(12000, Mc264ClientVoices.musicMinDelay(gameMusic), "empty minDelay");
            checkEq(24000, Mc264ClientVoices.musicMaxDelay(gameMusic), "empty maxDelay");
            checkEq(100, Mc264ClientVoices.overrideNextSongDelay(100, gameMusic, rng), "empty override");

            // Fallback (0) and specific rule (music.game).
            check(Mc264ClientVoices.setMusicDelay(1, 0L, 100, 100), "set fallback 100");
            check(Mc264ClientVoices.setMusicDelay(1, Xxh64.hash("minecraft:music.game"), 72_000_000, 72_000_000), "set game max");
            checkEq(72_000_000, Mc264ClientVoices.musicMinDelay(gameMusic), "specific minDelay");
            checkEq(72_000_000, Mc264ClientVoices.musicMaxDelay(gameMusic), "specific maxDelay");
            checkEq(72_000_000, Mc264ClientVoices.overrideNextSongDelay(100, gameMusic, rng), "specific overrides CONSTANT");
            checkEq(100, Mc264ClientVoices.musicMinDelay(menuMusic), "fallback minDelay");
            checkEq(100, Mc264ClientVoices.musicMaxDelay(menuMusic), "fallback maxDelay");
            checkEq(100, Mc264ClientVoices.overrideNextSongDelay(500, menuMusic, rng), "fallback override");

            // Range sampling stays within [min, max].
            check(Mc264ClientVoices.setMusicDelay(1, 0L, 50, 75), "set fallback range");
            for (int i = 0; i < 16; i++) {
                int d = Mc264ClientVoices.overrideNextSongDelay(999, menuMusic, rng);
                check(d >= 50 && d <= 75, "sampled delay in [50,75]: " + d);
            }

            // marrow.headless=true leaves vanilla untouched.
            System.setProperty("marrow.headless", "true");
            checkEq(12000, Mc264ClientVoices.musicMinDelay(gameMusic), "headless minDelay");
            checkEq(24000, Mc264ClientVoices.musicMaxDelay(gameMusic), "headless maxDelay");
            checkEq(100, Mc264ClientVoices.overrideNextSongDelay(100, gameMusic, rng), "headless override");
        } finally {
            if (prevHeadless != null) System.setProperty("marrow.headless", prevHeadless);
            else System.clearProperty("marrow.headless");
            Mc264ClientVoices.resetMusicDelays();
        }
    }

    private static java.util.Set<String> methodRefs(String resource, String methodName) {
        try (java.io.InputStream in = Mc264PillarRPr2Test.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new AssertionError("Missing class resource " + resource);
            }
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
            java.util.Set<String> seen = new java.util.HashSet<>();
            boolean found = false;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (!mm.methodName().equalsString(methodName)) {
                    continue;
                }
                found = true;
                mm.code().ifPresent(code -> {
                    for (java.lang.classfile.CodeElement el : code) {
                        if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                            seen.add(inv.name().stringValue());
                        } else if (el instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                            seen.add(fi.name().stringValue());
                        }
                    }
                });
            }
            check(found, resource + "#" + methodName + " exists");
            return seen;
        } catch (java.io.IOException e) {
            throw new AssertionError("Failed reading " + resource, e);
        }
    }

    private static boolean hasMethod(String resource, String methodName, String descriptor) {
        try (java.io.InputStream in = Mc264PillarRPr2Test.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                return false;
            }
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (mm.methodName().equalsString(methodName) && mm.methodType().equalsString(descriptor)) {
                    return true;
                }
            }
            return false;
        } catch (java.io.IOException e) {
            throw new AssertionError("Failed reading " + resource, e);
        }
    }

    private static void testDropHeld() {
        checkEq(611, ClientMediaCodec.SYNC_OP_LOCAL_PLAYER_DROP_HELD, "SYNC_OP_LOCAL_PLAYER_DROP_HELD");
        checkEq(1, ClientMediaCodec.DROP_HELD_REQ_BYTES, "DROP_HELD_REQ_BYTES");
        check(ClientMediaCodec.isClientSyncOp(611), "611 isClientSyncOp");
        check(!ClientMediaCodec.isCommonSyncOp(611), "611 not common");
        check(ClientMediaCodec.isClientSyncOp(613), "613 isClientSyncOp");
        check(ClientMediaCodec.isClientSyncOp(614), "614 isClientSyncOp");
        check(ClientMediaCodec.isClientSyncOp(615), "615 isClientSyncOp");
        check(ClientMediaCodec.isClientSyncOp(616), "616 isClientSyncOp");
        check(ClientMediaCodec.isClientSyncOp(617), "617 is client sync op");
        check(ClientMediaCodec.isClientSyncOp(618), "618 isClientSyncOp");
        check(ClientMediaCodec.isClientSyncOp(619), "619 isClientSyncOp");
        check(ClientMediaCodec.isClientSyncOp(620), "620 is client sync op");
        check(ClientMediaCodec.isClientSyncOp(621), "621 is client sync op");
        check(ClientMediaCodec.isClientSyncOp(622), "622 is client sync op");
        check(ClientMediaCodec.isClientSyncOp(623), "623 is client sync op");
        check(!ClientMediaCodec.isClientSyncOp(628), "628 unassigned");

        // Pure player eligibility predicate.
        check(Mc264ClientVoices.canPlayerDropHeld(false, true, false, false), "eligible player can drop");
        check(!Mc264ClientVoices.canPlayerDropHeld(true, true, false, false), "removed player rejected");
        check(!Mc264ClientVoices.canPlayerDropHeld(false, false, false, false), "dead player rejected");
        check(!Mc264ClientVoices.canPlayerDropHeld(false, true, true, false), "spectator rejected");
        check(!Mc264ClientVoices.canPlayerDropHeld(false, true, false, true), "empty held stack rejected");

        // Wire validation and null-client / null-adapter guards.
        byte[] one = new byte[] { 1 };
        byte[] zero = new byte[] { 0 };
        byte[] out = new byte[4];
        checkEq(-1, Mc264ClientVoices.syncLocalPlayerDropHeld(null, null, 1, out, 1), "null in rejected");
        checkEq(-1, Mc264ClientVoices.syncLocalPlayerDropHeld(null, one, 0, out, 1), "empty inLen rejected");
        checkEq(-1, Mc264ClientVoices.syncLocalPlayerDropHeld(null, new byte[2], 2, out, 1), "long inLen rejected");
        checkEq(-1, Mc264ClientVoices.syncLocalPlayerDropHeld(null, new byte[0], 1, out, 1), "short backing in rejected");
        checkEq(-1, Mc264ClientVoices.syncLocalPlayerDropHeld(null, new byte[] { 2 }, 1, out, 1), "entire=2 rejected");
        checkEq(-1, Mc264ClientVoices.syncLocalPlayerDropHeld(null, new byte[] { (byte) 0xFF }, 1, out, 1), "entire=255 rejected");
        checkEq(-1, Mc264ClientVoices.syncLocalPlayerDropHeld(null, one, 1, null, 1), "null out rejected");
        checkEq(-1, Mc264ClientVoices.syncLocalPlayerDropHeld(null, one, 1, out, 0), "zero outCap rejected");
        checkEq(-1, Mc264ClientVoices.syncLocalPlayerDropHeld(null, one, 1, new byte[0], 1), "empty out rejected");

        out[0] = 9;
        checkEq(1, Mc264ClientVoices.syncLocalPlayerDropHeld(null, zero, 1, out, 1), "null mc entire=false returns 1B");
        checkEq(0, out[0], "null mc entire=false -> false");
        out[0] = 9;
        checkEq(1, Mc264ClientVoices.syncLocalPlayerDropHeld(null, one, 1, out, 1), "null mc entire=true returns 1B");
        checkEq(0, out[0], "null mc entire=true -> false");

        checkEq(-1, Mc264ClientVoices.handleSyncCall(
            null, ClientMediaCodec.SYNC_OP_LOCAL_PLAYER_DROP_HELD, one, 1, out, 1),
            "handleSyncCall rejects null adapter");
        check(!Mc264ClientVoices.applyDropHeld(null, null, false), "applyDropHeld null false");
        check(!Mc264ClientVoices.applyDropHeld(null, null, true), "applyDropHeld null true");

        // Bytecode contract against Mc264ClientVoices and real Minecraft 26.4.1 classes.
        java.util.Set<String> dispatchRefs = methodRefs("com/marrow/mc264/Mc264ClientVoices.class", "handleSyncCall");
        check(dispatchRefs.contains("syncLocalPlayerDropHeld"), "handleSyncCall routes drop_held");
        check(dispatchRefs.contains("isDedicatedServer"), "handleSyncCall guards dedicated server");

        java.util.Set<String> syncRefs = methodRefs("com/marrow/mc264/Mc264ClientVoices.class", "syncLocalPlayerDropHeld");
        for (String req : new String[] { "isSameThread", "level", "getConnection", "player", "gameMode", "applyDropHeld" }) {
            check(syncRefs.contains(req), "syncLocalPlayerDropHeld checks " + req);
        }

        java.util.Set<String> applyRefs = methodRefs("com/marrow/mc264/Mc264ClientVoices.class", "applyDropHeld");
        for (String req : new String[] { "getInventory", "getSelectedItem", "isEmpty", "isRemoved", "isAlive", "isSpectator", "canPlayerDropHeld", "dropItem" }) {
            check(applyRefs.contains(req), "applyDropHeld references " + req);
        }
        check(!applyRefs.contains("swing"), "applyDropHeld does not double-swing");

        check(hasMethod("net/minecraft/client/multiplayer/MultiPlayerGameMode.class", "dropItem",
            "(Lnet/minecraft/client/player/LocalPlayer;Z)V"),
            "26.4.1 MultiPlayerGameMode.dropItem(LocalPlayer, boolean)V present");
        java.util.Set<String> gmRefs = methodRefs("net/minecraft/client/multiplayer/MultiPlayerGameMode.class", "dropItem");
        for (String req : new String[] { "DROP_ALL_ITEMS", "DROP_ITEM", "removeFromSelected", "ensureHasSentCarriedItem", "swing" }) {
            check(gmRefs.contains(req), "26.4.1 dropItem performs " + req);
        }
        check(hasMethod("net/minecraft/world/entity/player/Inventory.class", "getSelectedItem",
            "()Lnet/minecraft/world/item/ItemStack;"),
            "26.4.1 Inventory.getSelectedItem()ItemStack present");
    }

    private static byte[] encodeUseBlockSyncReq(int slot, int x, int y, int z, int face, int hand) {
        byte[] b = new byte[ClientMediaCodec.USE_BLOCK_REQ_BYTES];
        int[] vals = { slot, x, y, z };
        for (int i = 0; i < vals.length; i++) {
            int v = vals[i];
            int o = i * 4;
            b[o] = (byte) v;
            b[o + 1] = (byte) (v >>> 8);
            b[o + 2] = (byte) (v >>> 16);
            b[o + 3] = (byte) (v >>> 24);
        }
        b[16] = (byte) face;
        b[17] = (byte) hand;
        return b;
    }

    private static boolean evalUseBlockGate(int flipIdx) {
        return Mc264ClientVoices.canUseBlockState(
            flipIdx != 0,  // sameThread
            flipIdx != 1,  // hasLevel
            flipIdx != 2,  // hasPlayer
            flipIdx != 3,  // hasGameMode
            flipIdx != 4,  // hasConnection
            flipIdx == 5,  // paused
            flipIdx != 6,  // hasGui
            flipIdx == 7,  // screenOpen
            flipIdx == 8,  // overlayOpen
            flipIdx == 9,  // marrowScreenOpen
            flipIdx == 10, // playerDeadOrDying
            flipIdx == 11, // playerRemoved
            flipIdx == 12, // spectator
            flipIdx == 13, // destroying
            flipIdx == 14, // handsBusy
            flipIdx != 15, // itemEnabled
            flipIdx != 16, // inWorldBounds
            flipIdx != 17, // chunkLoaded
            flipIdx != 18, // inWorldBorder
            flipIdx != 19  // withinReach
        );
    }

    private static void testUseBlock() {
        checkEq(614, ClientMediaCodec.SYNC_OP_LOCAL_PLAYER_USE_BLOCK, "SYNC_OP_LOCAL_PLAYER_USE_BLOCK");
        checkEq(18, ClientMediaCodec.USE_BLOCK_REQ_BYTES, "USE_BLOCK_REQ_BYTES");
        checkEq(5, ClientMediaCodec.USE_BLOCK_MAX_FACE, "USE_BLOCK_MAX_FACE");
        checkEq(1, ClientMediaCodec.USE_BLOCK_MAX_HAND, "USE_BLOCK_MAX_HAND");
        check(ClientMediaCodec.isClientSyncOp(614), "614 isClientSyncOp");
        check(!ClientMediaCodec.isCommonSyncOp(614), "614 not common");
        check(ClientMediaCodec.isClientSyncOp(615), "615 isClientSyncOp");
        check(ClientMediaCodec.isClientSyncOp(616), "616 isClientSyncOp");
        check(ClientMediaCodec.isClientSyncOp(617), "617 is client sync op");
        check(ClientMediaCodec.isClientSyncOp(618), "618 isClientSyncOp");
        check(ClientMediaCodec.isClientSyncOp(619), "619 isClientSyncOp");
        check(ClientMediaCodec.isClientSyncOp(620), "620 is client sync op");
        check(ClientMediaCodec.isClientSyncOp(621), "621 is client sync op");
        check(ClientMediaCodec.isClientSyncOp(622), "622 is client sync op");
        check(ClientMediaCodec.isClientSyncOp(623), "623 is client sync op");
        check(!ClientMediaCodec.isClientSyncOp(628), "628 unassigned");

        // All 20 safety flags are individually required.
        check(evalUseBlockGate(-1), "all 20 use_block gates green");
        for (int i = 0; i < 20; i++) {
            check(!evalUseBlockGate(i), "use_block gate " + i + " rejects");
        }

        // Pure itemUsed predicate matching Minecraft.startUseItem().
        check(Mc264ClientVoices.shouldNotifyItemUsed(false, 4, 3, false), "count decreased -> itemUsed");
        check(Mc264ClientVoices.shouldNotifyItemUsed(false, 4, 4, true), "creative unchanged -> itemUsed");
        check(!Mc264ClientVoices.shouldNotifyItemUsed(false, 4, 4, false), "survival unchanged -> no itemUsed");
        check(!Mc264ClientVoices.shouldNotifyItemUsed(true, 1, 0, false), "now empty -> no itemUsed");
        check(!Mc264ClientVoices.shouldNotifyItemUsed(true, 1, 0, true), "empty creative -> no itemUsed");

        // Invalid faces return null without initializing BlockPos.
        check(Mc264ClientVoices.buildUseBlockHit(0, 0, 0, -1) == null, "face -1 -> null");
        check(Mc264ClientVoices.buildUseBlockHit(0, 0, 0, 6) == null, "face 6 -> null");
        check(!Mc264ClientVoices.executeUseBlock(null, null, 0, 0, 0, 0, 0), "executeUseBlock null false");
        check(!Mc264ClientVoices.isUseBlockAllowedNow(null, null, 0, 0, 0, 0, 0, false), "isUseBlockAllowedNow null false");
        check(!Mc264ClientVoices.drainPendingUseBlock(null, null), "drainPendingUseBlock null false");

        // Deferred single-slot queue, 1-per-tick gate, generation guard, slot clear (603), and reset.
        Mc264ClientVoices.resetUseBlock();
        try {
            check(!Mc264ClientVoices.hasPendingUseBlock(), "initially empty");
            check(!Mc264ClientVoices.isUseBlockUsedThisTick(), "initially unused");
            checkEq(0L, Mc264ClientVoices.tryEnqueueUseBlock(-1, 0, 0, 0, 0, 0), "neg slot rejected");
            checkEq(0L, Mc264ClientVoices.tryEnqueueUseBlock(ClientMediaCodec.MAX_MOD_SLOTS, 0, 0, 0, 0, 0), "oob slot rejected");
            checkEq(0L, Mc264ClientVoices.tryEnqueueUseBlock(0, 0, 0, 0, 6, 0), "bad face rejected");
            checkEq(0L, Mc264ClientVoices.tryEnqueueUseBlock(0, 0, 0, 0, 0, 2), "bad hand rejected");
            check(!Mc264ClientVoices.isUseBlockUsedThisTick(), "invalid enqueue does not consume tick");

            long g1 = Mc264ClientVoices.tryEnqueueUseBlock(7, -10, 64, 25, 3, 1);
            check(g1 != 0L, "first enqueue succeeds");
            check(Mc264ClientVoices.hasPendingUseBlock(), "pending after enqueue");
            check(Mc264ClientVoices.isUseBlockUsedThisTick(), "tick consumed after enqueue");
            checkEq(0L, Mc264ClientVoices.tryEnqueueUseBlock(8, 1, 2, 3, 0, 0), "second enqueue same tick rejected");

            // Stale generation does not consume; clearing another slot does not drop slot 7.
            check(Mc264ClientVoices.takePendingUseBlock(g1 + 99L) == null, "wrong gen ignored");
            Mc264ClientVoices.clearUseBlockSlot(8);
            check(Mc264ClientVoices.hasPendingUseBlock(), "other slot clear keeps pending");

            // New tick while still undrained keeps tick gate closed (strictly <= 1 per tick).
            Mc264ClientVoices.beginUseBlockTick(true);
            check(Mc264ClientVoices.hasPendingUseBlock(), "undrained stays pending");
            check(Mc264ClientVoices.isUseBlockUsedThisTick(), "undrained keeps tick gate closed");
            checkEq(0L, Mc264ClientVoices.tryEnqueueUseBlock(7, 1, 2, 3, 0, 0), "cannot double-queue over undrained");

            // Matching generation takes it; still used this tick until next beginUseBlockTick.
            Mc264ClientVoices.PendingUseBlock taken = Mc264ClientVoices.takePendingUseBlock(g1);
            check(taken != null && taken.ownerSlot() == 7 && taken.x() == -10 && taken.y() == 64
                && taken.z() == 25 && taken.face() == 3 && taken.hand() == 1 && taken.generation() == g1,
                "taken matches queued request");
            check(!Mc264ClientVoices.hasPendingUseBlock(), "empty after take");
            check(Mc264ClientVoices.takePendingUseBlock(g1) == null, "double take returns null");
            checkEq(0L, Mc264ClientVoices.tryEnqueueUseBlock(7, 1, 2, 3, 0, 0), "still blocked after take in same tick");

            // Next tick opens the gate again.
            Mc264ClientVoices.beginUseBlockTick(true);
            check(!Mc264ClientVoices.isUseBlockUsedThisTick(), "gate reopened on next tick");

            // SYNC_OP_CLIENT_MEDIA_CLEAR_SLOT (603) clears matching ownerSlot and bumps generation.
            long g2 = Mc264ClientVoices.tryEnqueueUseBlock(4, 2, 3, 4, 1, 0);
            check(g2 != 0L && g2 != g1, "second tick enqueue gets fresh gen");
            long genBefore = Mc264ClientVoices.useBlockGeneration();
            byte[] clrOut = new byte[1];
            checkEq(1, Mc264ClientVoices.handleSyncCall(
                null, ClientMediaCodec.SYNC_OP_CLIENT_MEDIA_CLEAR_SLOT, new byte[] { 4, 0, 0, 0 }, 4, clrOut, 1),
                "603 clears slot 4");
            check(!Mc264ClientVoices.hasPendingUseBlock(), "603 dropped slot 4 pending use_block");
            check(Mc264ClientVoices.useBlockGeneration() > genBefore, "603 bumped generation");
            check(Mc264ClientVoices.takePendingUseBlock(g2) == null, "stale g2 ignored after 603");
            checkEq(0L, Mc264ClientVoices.tryEnqueueUseBlock(4, 2, 3, 4, 1, 0), "same tick stays closed after 603");

            // Level drop in beginUseBlockTick(false) clears pending request.
            Mc264ClientVoices.beginUseBlockTick(true);
            long g3 = Mc264ClientVoices.tryEnqueueUseBlock(2, 0, 64, 0, 0, 0);
            check(g3 != 0L, "enqueue g3");
            Mc264ClientVoices.beginUseBlockTick(false);
            check(!Mc264ClientVoices.hasPendingUseBlock(), "level drop clears pending");
            check(!Mc264ClientVoices.isUseBlockUsedThisTick(), "level drop resets tick gate");

            // reset() clears pending request and resets tick gate.
            long g4 = Mc264ClientVoices.tryEnqueueUseBlock(2, 0, 64, 0, 0, 0);
            check(g4 != 0L, "enqueue g4");
            Mc264ClientVoices.reset();
            check(!Mc264ClientVoices.hasPendingUseBlock(), "reset clears pending");
            check(!Mc264ClientVoices.isUseBlockUsedThisTick(), "reset clears tick gate");
            check(Mc264ClientVoices.takePendingUseBlock(g4) == null, "stale g4 ignored after reset");

            // Wire validation and null-client / null-adapter guards.
            byte[] valid = encodeUseBlockSyncReq(3, 10, 64, -5, 5, 1);
            byte[] out = new byte[4];
            checkEq(-1, Mc264ClientVoices.syncLocalPlayerUseBlock(null, null, null, 18, out, 1), "null in");
            checkEq(-1, Mc264ClientVoices.syncLocalPlayerUseBlock(null, null, valid, 17, out, 1), "short inLen");
            checkEq(-1, Mc264ClientVoices.syncLocalPlayerUseBlock(null, null, new byte[19], 19, out, 1), "long inLen");
            checkEq(-1, Mc264ClientVoices.syncLocalPlayerUseBlock(null, null, new byte[17], 18, out, 1), "short backing in");
            checkEq(-1, Mc264ClientVoices.syncLocalPlayerUseBlock(null, null, valid, 18, null, 1), "null out");
            checkEq(-1, Mc264ClientVoices.syncLocalPlayerUseBlock(null, null, valid, 18, out, 0), "zero outCap");
            checkEq(-1, Mc264ClientVoices.syncLocalPlayerUseBlock(null, null, valid, 18, new byte[0], 1), "empty out");
            checkEq(-1, Mc264ClientVoices.syncLocalPlayerUseBlock(null, null, encodeUseBlockSyncReq(-1, 0, 0, 0, 0, 0), 18, out, 1), "slot -1");
            checkEq(-1, Mc264ClientVoices.syncLocalPlayerUseBlock(null, null, encodeUseBlockSyncReq(1024, 0, 0, 0, 0, 0), 18, out, 1), "slot 1024");
            checkEq(-1, Mc264ClientVoices.syncLocalPlayerUseBlock(null, null, encodeUseBlockSyncReq(0, 0, 0, 0, 6, 0), 18, out, 1), "face 6");
            checkEq(-1, Mc264ClientVoices.syncLocalPlayerUseBlock(null, null, encodeUseBlockSyncReq(0, 0, 0, 0, 255, 0), 18, out, 1), "face 255");
            checkEq(-1, Mc264ClientVoices.syncLocalPlayerUseBlock(null, null, encodeUseBlockSyncReq(0, 0, 0, 0, 0, 2), 18, out, 1), "hand 2");
            checkEq(-1, Mc264ClientVoices.syncLocalPlayerUseBlock(null, null, encodeUseBlockSyncReq(0, 0, 0, 0, 0, 255), 18, out, 1), "hand 255");
            out[0] = 9;
            checkEq(1, Mc264ClientVoices.syncLocalPlayerUseBlock(null, null, valid, 18, out, 1), "null mc returns 1B");
            checkEq(0, out[0], "null mc -> false");
            check(!Mc264ClientVoices.hasPendingUseBlock(), "null mc did not enqueue");
            checkEq(-1, Mc264ClientVoices.handleSyncCall(
                null, ClientMediaCodec.SYNC_OP_LOCAL_PLAYER_USE_BLOCK, valid, 18, out, 1),
                "handleSyncCall rejects null adapter for 614");
        } finally {
            Mc264ClientVoices.resetUseBlock();
        }

        // Bytecode contract: strictly deferred, re-validated, zero reflection, exact 26.4.1 signatures.
        String cv = "com/marrow/mc264/Mc264ClientVoices.class";
        java.util.Set<String> dispatchRefs = methodRefs(cv, "handleSyncCall");
        check(dispatchRefs.contains("syncLocalPlayerUseBlock"), "handleSyncCall routes use_block");
        check(dispatchRefs.contains("clearUseBlockSlot"), "handleSyncCall 603 clears use_block slot");
        check(methodRefs(cv, "reset").contains("resetUseBlock"), "reset clears use_block");
        check(methodRefs(cv, "onClientTick").contains("beginUseBlockTick"), "onClientTick advances use_block tick");

        java.util.Set<String> syncRefs = methodRefs(cv, "syncLocalPlayerUseBlock");
        for (String req : new String[] { "isUseBlockAllowedNow", "tryEnqueueUseBlock", "schedule" }) {
            check(syncRefs.contains(req), "syncLocalPlayerUseBlock calls " + req);
        }
        check(!syncRefs.contains("useItemOn") && !syncRefs.contains("executeUseBlock"),
            "syncLocalPlayerUseBlock never runs useItemOn inline");

        java.util.Set<String> drainRefs = methodRefs(cv, "drainPendingUseBlock");
        for (String req : new String[] {
            "isDedicatedServer", "isShutdown", "isSameThread", "isInNativeDispatch",
            "isInHostCall", "takePendingUseBlock", "isUseBlockAllowedNow", "executeUseBlock",
        }) {
            check(drainRefs.contains(req), "drainPendingUseBlock checks " + req);
        }

        java.util.Set<String> allowRefs = methodRefs(cv, "isUseBlockAllowedNow");
        for (String req : new String[] {
            "isDedicatedServer", "isShutdown", "isSameThread", "getConnection", "screen", "overlay",
            "isAnyMarrowScreenOpen", "isPaused", "isDeadOrDying", "isRemoved", "isSpectator",
            "isDestroying", "isHandsBusy", "isItemEnabled", "isInWorldBounds", "getChunkNow",
            "isEmpty", "getWorldBorder", "isWithinBounds", "isWithinBlockInteractionRange", "canUseBlockState",
        }) {
            check(allowRefs.contains(req), "isUseBlockAllowedNow checks " + req);
        }

        java.util.Set<String> execRefs = methodRefs(cv, "executeUseBlock");
        for (String req : new String[] {
            "buildUseBlockHit", "getItemInHand", "getInteractAnimation", "getCount", "useItemOn",
            "shouldSwingUseBlock", "swing", "shouldNotifyItemUsed", "hasInfiniteMaterials", "itemUsed",
        }) {
            check(execRefs.contains(req), "executeUseBlock calls " + req);
        }
        check(!execRefs.contains("useItem"), "executeUseBlock does not fall through to useItem");

        String ad = "com/marrow/mc264/Mc264Adapter.class";
        check(methodRefs(ad, "onClientTick").contains("drainPendingUseBlock"), "Mc264Adapter.onClientTick drains use_block");
        for (String m : new String[] { "uninstall", "onClientDisconnect", "onClientClose", "onClientLevelChanged" }) {
            check(methodRefs(ad, m).contains("reset"), "Mc264Adapter." + m + " resets client voices");
        }

        check(hasMethod("net/minecraft/client/multiplayer/MultiPlayerGameMode.class", "useItemOn",
            "(Lnet/minecraft/client/player/LocalPlayer;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;"),
            "26.4.1 MultiPlayerGameMode.useItemOn present");
        check(hasMethod("net/minecraft/world/entity/player/Player.class", "isWithinBlockInteractionRange",
            "(Lnet/minecraft/core/BlockPos;D)Z"),
            "26.4.1 Player.isWithinBlockInteractionRange present");
        check(hasMethod("net/minecraft/client/player/LocalPlayer.class", "itemUsed",
            "(Lnet/minecraft/world/InteractionHand;)V"),
            "26.4.1 LocalPlayer.itemUsed present");
        check(hasMethod("net/minecraft/world/entity/LivingEntity.class", "swing",
            "(Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/item/component/SwingAnimation;Z)Z"),
            "26.4.1 LivingEntity.swing present");
        check(hasMethod("net/minecraft/client/gui/Gui.class", "screen",
            "()Lnet/minecraft/client/gui/screens/Screen;"),
            "26.4.1 Gui.screen present");
        check(hasMethod("net/minecraft/client/gui/Gui.class", "overlay",
            "()Lnet/minecraft/client/gui/screens/Overlay;"),
            "26.4.1 Gui.overlay present");
        check(hasMethod("net/minecraft/util/thread/BlockableEventLoop.class", "schedule",
            "(Ljava/lang/Runnable;)V"),
            "26.4.1 BlockableEventLoop.schedule present");
    }

    private static boolean evalDigBlockGate(int action, int flipIdx) {
        return Mc264ClientDig.canDigBlockState(
            action,
            flipIdx != 0, // connected
            flipIdx != 1, // clientLoaded
            flipIdx == 2, // attackHeld
            flipIdx == 3, // useHeld
            flipIdx == 4, // usingItem
            flipIdx == 5, // air
            flipIdx == 6, // blockRestricted
            flipIdx != 7, // itemCanDestroy
            flipIdx == 8, // piercingWeapon
            flipIdx == 9  // attackCharging
        );
    }

    private static void testDigBlock() {
        // Manual input and connection rules bind every action; block and item rules never block a cancel.
        for (int action = ClientMediaCodec.DIG_START; action <= ClientMediaCodec.DIG_ABORT; action++) {
            check(evalDigBlockGate(action, -1), "dig action " + action + " allowed");
            for (int i = 0; i < 10; i++) {
                boolean binds = switch (action) {
                    case ClientMediaCodec.DIG_START -> true;
                    case ClientMediaCodec.DIG_CONTINUE -> i < 9;
                    default -> i < 5;
                };
                check(evalDigBlockGate(action, i) == !binds, "dig action " + action + " gate " + i);
            }
        }
        check(!evalDigBlockGate(3, -1), "unknown dig action refused");

        Mc264ClientDig.reset();
        try {
            byte[] valid = encodeUseBlockSyncReq(3, 10, 64, -5, 5, ClientMediaCodec.DIG_START);
            byte[] out = { 9 };
            checkEq(-1, Mc264ClientDig.sync(null, null, null, 18, out, 1), "dig null in");
            checkEq(-1, Mc264ClientDig.sync(null, null, valid, 17, out, 1), "dig short inLen");
            checkEq(-1, Mc264ClientDig.sync(null, null, new byte[19], 19, out, 1), "dig long inLen");
            checkEq(-1, Mc264ClientDig.sync(null, null, new byte[17], 18, out, 1), "dig short backing in");
            checkEq(-1, Mc264ClientDig.sync(null, null, valid, 18, null, 1), "dig null out");
            checkEq(-1, Mc264ClientDig.sync(null, null, valid, 18, out, 0), "dig zero outCap");
            checkEq(-1, Mc264ClientDig.sync(null, null, valid, 18, new byte[0], 1), "dig short backing out");
            for (int[] bad : new int[][] { { -1, 0, 0 }, { 1024, 0, 0 }, { 0, 6, 0 }, { 0, 255, 0 }, { 0, 0, 3 }, { 0, 0, 255 } }) {
                byte[] req = encodeUseBlockSyncReq(bad[0], 0, 0, 0, bad[1], bad[2]);
                checkEq(-1, Mc264ClientDig.sync(null, null, req, 18, out, 1),
                    "dig rejects slot " + bad[0] + " face " + bad[1] + " action " + bad[2]);
            }
            checkEq(1, Mc264ClientDig.sync(null, null, valid, 18, out, 1), "dig reply fits one byte");
            checkEq(0, out[0], "no queue without a client");

            var start = new Mc264ClientDig.Step(3, 10, 64, -5, 5, ClientMediaCodec.DIG_START);
            var hold = new Mc264ClientDig.Step(3, 10, 64, -5, 3, ClientMediaCodec.DIG_CONTINUE);
            var abort = new Mc264ClientDig.Step(3, 10, 64, -5, 3, ClientMediaCodec.DIG_ABORT);
            check(!Mc264ClientDig.enqueue(hold) && !Mc264ClientDig.enqueue(abort), "no target to continue or abort");
            check(Mc264ClientDig.enqueue(start), "refused calls do not spend the tick");
            check(Mc264ClientDig.finish(start, true), "first request takes ownership");
            check(!Mc264ClientDig.enqueue(hold), "at most one step per tick");
            Mc264ClientDig.beginTick(true);
            check(!Mc264ClientDig.enqueue(start), "an active dig cannot restart");
            check(!Mc264ClientDig.enqueue(new Mc264ClientDig.Step(4, 10, 64, -5, 3, ClientMediaCodec.DIG_ABORT)),
                "another slot cannot abort this dig");
            check(!Mc264ClientDig.enqueue(new Mc264ClientDig.Step(3, 11, 64, -5, 3, ClientMediaCodec.DIG_CONTINUE)),
                "cannot advance a different block");
            check(Mc264ClientDig.enqueue(hold), "the owner can change face on the same block");
            check(!Mc264ClientDig.finish(start, false), "old scheduled drain does not consume the new step");
            check(Mc264ClientDig.finish(hold, true), "still active");
            Mc264ClientDig.beginTick(true);
            check(Mc264ClientDig.enqueue(abort), "owner can abort");
            check(Mc264ClientDig.finish(abort, false), "abort releases ownership");
            Mc264ClientDig.beginTick(true);
            check(!Mc264ClientDig.enqueue(hold), "continued dig after abort rejected");
            check(Mc264ClientDig.enqueue(start), "a new dig can start");
            Mc264ClientVoices.handleSyncCall(null, ClientMediaCodec.SYNC_OP_CLIENT_MEDIA_CLEAR_SLOT,
                new byte[] { 3, 0, 0, 0 }, 4, out, 1);
            check(!Mc264ClientDig.finish(start, true), "cleared slot cannot drain");
            check(!Mc264ClientDig.enqueue(start), "slot reload cannot regain the tick");
            Mc264ClientDig.beginTick(true);
            check(Mc264ClientDig.enqueue(start), "next tick reopens the gate");
            Mc264ClientDig.beginTick(false);
            check(!Mc264ClientDig.finish(start, true), "no queued action crosses a level change");
        } finally {
            Mc264ClientDig.reset();
        }
    }

    private static byte[] encodeSetMusicDelayReq(int slot, long hash, int minTicks, int maxTicks) {
        byte[] b = new byte[ClientMediaCodec.SET_MUSIC_DELAY_REQ_BYTES];
        HostCallCodec.putLe32(b, 0, slot);
        HostCallCodec.putLe64(b, 4, hash);
        HostCallCodec.putLe32(b, 12, minTicks);
        HostCallCodec.putLe32(b, 16, maxTicks);
        return b;
    }

    private static void testMusicDelayAndState() {
        checkEq(618, ClientMediaCodec.SYNC_OP_SET_MUSIC_DELAY, "SYNC_OP_SET_MUSIC_DELAY");
        checkEq(20, ClientMediaCodec.SET_MUSIC_DELAY_REQ_BYTES, "SET_MUSIC_DELAY_REQ_BYTES");
        checkEq(72_000_000, ClientMediaCodec.MUSIC_DELAY_MAX_TICKS, "MUSIC_DELAY_MAX_TICKS");
        checkEq(128, ClientMediaCodec.MUSIC_DELAY_MAX_RULES, "MUSIC_DELAY_MAX_RULES");
        checkEq(619, ClientMediaCodec.SYNC_OP_MUSIC_STATE, "SYNC_OP_MUSIC_STATE");
        checkEq(21, ClientMediaCodec.MUSIC_STATE_RESP_BYTES, "MUSIC_STATE_RESP_BYTES");
        check(ClientMediaCodec.isClientSyncOp(618) && !ClientMediaCodec.isCommonSyncOp(618), "618 client-only");
        check(ClientMediaCodec.isClientSyncOp(619) && !ClientMediaCodec.isCommonSyncOp(619), "619 client-only");
        check(ClientMediaCodec.isClientSyncOp(620), "620 is client sync op");
        check(ClientMediaCodec.isClientSyncOp(621), "621 is client sync op");
        check(ClientMediaCodec.isClientSyncOp(622), "622 is client sync op");
        check(ClientMediaCodec.isClientSyncOp(623), "623 is client sync op");
        check(!ClientMediaCodec.isClientSyncOp(628), "628 unassigned");


        // Issue #1653: Audio.music_hold (622) & Audio.music_disc_playing (623).
        Mc264ClientVoices.resetMusicHolds();
        Mc264ClientVoices.clearJukeboxSongs();
        checkEq(622, ClientMediaCodec.SYNC_OP_MUSIC_HOLD, "i1653: SYNC_OP_MUSIC_HOLD");
        checkEq(623, ClientMediaCodec.SYNC_OP_MUSIC_DISC_PLAYING, "i1653: SYNC_OP_MUSIC_DISC_PLAYING");
        checkEq(5, ClientMediaCodec.MUSIC_HOLD_SYNC_BYTES, "i1653: MUSIC_HOLD_SYNC_BYTES");
        check(!Mc264ClientVoices.isMusicHeld(), "i1653: starts unheld");
        byte[] mhReq = new byte[5];
        byte[] mhOut = new byte[1];
        checkEq(-1, Mc264ClientVoices.syncMusicHold(null, null, null, 5, mhOut, 1), "i1653: null in");
        checkEq(-1, Mc264ClientVoices.syncMusicHold(null, null, mhReq, 4, mhOut, 1), "i1653: short in");
        checkEq(-1, Mc264ClientVoices.syncMusicHold(null, null, mhReq, 5, null, 1), "i1653: null out");
        checkEq(-1, Mc264ClientVoices.syncMusicHold(null, null, mhReq, 5, mhOut, 0), "i1653: zero outCap");
        mhReq[4] = 2;
        checkEq(1, Mc264ClientVoices.syncMusicHold(null, null, mhReq, 5, mhOut, 1), "i1653: bad bool -> 1B");
        checkEq(0, mhOut[0], "i1653: bad bool -> false");
        checkEq(-1, Mc264ClientVoices.setMusicHold(-1, true), "i1653: neg slot");
        checkEq(-1, Mc264ClientVoices.setMusicHold(1024, true), "i1653: over slot");
        checkEq(1, Mc264ClientVoices.setMusicHold(3, true), "i1653: 0->1 returns 1");
        check(Mc264ClientVoices.isMusicHeld(), "i1653: held after slot 3");
        checkEq(0, Mc264ClientVoices.setMusicHold(3, true), "i1653: repeat 1->1 returns 0");
        checkEq(0, Mc264ClientVoices.setMusicHold(70, true), "i1653: second slot (word 1) returns 0");
        Mc264ClientVoices.clearMusicHoldSlot(3);
        check(Mc264ClientVoices.isMusicHeld(), "i1653: still held by slot 70");
        checkEq(0, Mc264ClientVoices.setMusicHold(70, false), "i1653: release slot 70");
        check(!Mc264ClientVoices.isMusicHeld(), "i1653: unheld after last release");
        checkEq(1, Mc264ClientVoices.setMusicHold(1023, true), "i1653: slot 1023 0->1");
        Mc264ClientVoices.reset();
        check(!Mc264ClientVoices.isMusicHeld(), "i1653: reset() clears holds");
        checkEq(-1, Mc264ClientVoices.syncMusicDiscPlaying(null, 1, mhOut, 1), "i1653: disc non-empty req");
        checkEq(-1, Mc264ClientVoices.syncMusicDiscPlaying(null, 0, mhOut, 0), "i1653: disc zero outCap");
        checkEq(1, Mc264ClientVoices.syncMusicDiscPlaying(null, 0, mhOut, 1), "i1653: disc null mc -> 1B");
        checkEq(0, mhOut[0], "i1653: disc null mc -> false");
        check(Mc264ClientVoices.isWithinDiscRange(0, 64, 0, 64, 64, 0, 64.0), "i1653: 64 blocks in range");
        check(!Mc264ClientVoices.isWithinDiscRange(0, 64, 0, 64.1, 64, 0, 64.0), "i1653: 64.1 blocks out of range");
        check(!Mc264ClientVoices.isWithinDiscRange(0, 64, 0, 0, 64, 0, 0.0), "i1653: zero range false");
        check(!Mc264ClientVoices.isWithinDiscRange(0, 64, 0, 0, 64, 0, Double.NaN), "i1653: NaN range false");
        // Issue #1494: InputWrite.keep_break_progress per-slot OR, framing guards, 603 clear, and reset().
        Mc264WorldOps.clearAllKeepBreakProgress();
        check(!Mc264WorldOps.isKeepBreakProgressActive(), "i1494: starts inactive");
        byte[] kbOut = new byte[1];
        byte[] kbReq = new byte[5];
        checkEq(-1, Mc264ClientVoices.syncKeepBreakProgress(null, 5, kbOut, 1), "i1494: null in");
        checkEq(-1, Mc264ClientVoices.syncKeepBreakProgress(kbReq, 4, kbOut, 1), "i1494: short in");
        checkEq(-1, Mc264ClientVoices.syncKeepBreakProgress(kbReq, 5, kbOut, 0), "i1494: outCap 0");
        kbReq[4] = 2;
        checkEq(-1, Mc264ClientVoices.syncKeepBreakProgress(kbReq, 5, kbOut, 1), "i1494: flag 2 rejected");
        kbReq[4] = 1;
        com.marrow.hostcore.PlayerOpsCodec.putLe32(kbReq, 0, 1024);
        checkEq(-1, Mc264ClientVoices.syncKeepBreakProgress(kbReq, 5, kbOut, 1), "i1494: slot 1024 rejected");
        com.marrow.hostcore.PlayerOpsCodec.putLe32(kbReq, 0, -1);
        checkEq(-1, Mc264ClientVoices.syncKeepBreakProgress(kbReq, 5, kbOut, 1), "i1494: neg slot rejected");
        com.marrow.hostcore.PlayerOpsCodec.putLe32(kbReq, 0, 3);
        checkEq(1, Mc264ClientVoices.syncKeepBreakProgress(kbReq, 5, kbOut, 1), "i1494: enable slot 3");
        checkEq(1, kbOut[0], "i1494: enable returns 1");
        check(Mc264WorldOps.isKeepBreakProgressActive(), "i1494: active after slot 3");
        check(Mc264WorldOps.isSameItemForDestroy(null, null), "i1494: isSameItemForDestroy fast-path true");
        com.marrow.hostcore.PlayerOpsCodec.putLe32(kbReq, 0, 1023);
        checkEq(1, Mc264ClientVoices.syncKeepBreakProgress(kbReq, 5, kbOut, 1), "i1494: enable slot 1023");
        // Disable slot 3 -> slot 1023 keeps it active.
        com.marrow.hostcore.PlayerOpsCodec.putLe32(kbReq, 0, 3);
        kbReq[4] = 0;
        checkEq(1, Mc264ClientVoices.syncKeepBreakProgress(kbReq, 5, kbOut, 1), "i1494: disable slot 3");
        check(Mc264WorldOps.isKeepBreakProgressActive(), "i1494: still active via slot 1023");
        // Clear slot 1023 via SYNC_OP_CLIENT_MEDIA_CLEAR_SLOT (603).
        byte[] clrReq = new byte[4];
        com.marrow.hostcore.PlayerOpsCodec.putLe32(clrReq, 0, 1023);
        checkEq(1, Mc264ClientVoices.handleSyncCall(null, ClientMediaCodec.SYNC_OP_CLIENT_MEDIA_CLEAR_SLOT, clrReq, 4, kbOut, 1),
            "i1494: 603 clear slot 1023");
        check(!Mc264WorldOps.isKeepBreakProgressActive(), "i1494: inactive after 603");
        // Re-enable and verify Mc264ClientVoices.reset() clears (world leave/change, disconnect, close, uninstall).
        check(Mc264WorldOps.setKeepBreakProgress(7, true), "i1494: enable slot 7");
        Mc264ClientVoices.reset();
        check(!Mc264WorldOps.isKeepBreakProgressActive(), "i1494: inactive after reset");
        checkEq(-1, Mc264ClientVoices.handleSyncCall(null, ClientMediaCodec.SYNC_OP_KEEP_BREAK_PROGRESS, kbReq, 5, kbOut, 1),
            "i1494: null adapter rejected");

        // Range & active predicates.
        check(ClientMediaCodec.isValidMusicDelayRange(0, 0), "0..0 valid");
        check(ClientMediaCodec.isValidMusicDelayRange(0, 72_000_000), "0..max valid");
        check(ClientMediaCodec.isValidMusicDelayRange(-1, 100), "neg min removes");
        check(ClientMediaCodec.isValidMusicDelayRange(100, -1), "neg max removes");
        check(ClientMediaCodec.isValidMusicDelayRange(-1, -1), "both neg removes");
        check(!ClientMediaCodec.isValidMusicDelayRange(10, 9), "min > max invalid");
        check(!ClientMediaCodec.isValidMusicDelayRange(0, 72_000_001), "max > cap invalid");
        check(Mc264ClientVoices.canApplyMusicDelay(false, false, 0.5f), "active when unmuted");
        check(!Mc264ClientVoices.canApplyMusicDelay(true, false, 1.0f), "disabled when headless");
        check(!Mc264ClientVoices.canApplyMusicDelay(false, true, 1.0f), "disabled on dedicated");
        check(!Mc264ClientVoices.canApplyMusicDelay(false, false, 0.0f), "disabled when muted");

        // Table ownership, precedence, 128 cap, 603 clear, reset() survival, resetMusicDelays().
        Mc264ClientVoices.resetMusicDelays();
        try {
            check(!Mc264ClientVoices.hasMusicDelayRules(), "initially empty");
            checkEq(-1L, Mc264ClientVoices.resolveMusicDelayPacked(0x1234L), "empty -> -1");

            long evGame = Xxh64.hash("minecraft:music.game");
            long evMenu = Xxh64.hash("minecraft:music.menu");
            check(Mc264ClientVoices.setMusicDelay(1, 0L, 100, 200), "slot 1 fallback");
            check(Mc264ClientVoices.setMusicDelay(1, evGame, 20, 40), "slot 1 specific");
            check(Mc264ClientVoices.hasMusicDelayRules(), "has rules");
            checkEq((20L << 32) | 40L, Mc264ClientVoices.resolveMusicDelayPacked(evGame), "specific wins");
            checkEq((100L << 32) | 200L, Mc264ClientVoices.resolveMusicDelayPacked(evMenu), "fallback used");

            // Slot 2 fallback is newer, still loses to slot 1 specific; slot 2 specific beats slot 1 specific.
            check(Mc264ClientVoices.setMusicDelay(2, 0L, 300, 400), "slot 2 fallback");
            checkEq((20L << 32) | 40L, Mc264ClientVoices.resolveMusicDelayPacked(evGame), "specific still beats newer fallback");
            checkEq((300L << 32) | 400L, Mc264ClientVoices.resolveMusicDelayPacked(evMenu), "newer fallback wins");
            check(Mc264ClientVoices.setMusicDelay(2, evGame, 5, 10), "slot 2 specific");
            checkEq((5L << 32) | 10L, Mc264ClientVoices.resolveMusicDelayPacked(evGame), "newer specific wins");

            // reset() (disconnect / level change) preserves .Init-staged local-mod music delay rules.
            Mc264ClientVoices.reset();
            checkEq(4, Mc264ClientVoices.musicDelayRuleCount(), "reset() preserves music delay rules");

            // SYNC_OP_CLIENT_MEDIA_CLEAR_SLOT (603) clears only slot 2.
            byte[] out = new byte[32];
            checkEq(1, Mc264ClientVoices.handleSyncCall(
                null, ClientMediaCodec.SYNC_OP_CLIENT_MEDIA_CLEAR_SLOT, new byte[] { 2, 0, 0, 0 }, 4, out, 1),
                "603 clears slot 2");
            checkEq(2, Mc264ClientVoices.musicDelayRuleCount(), "slot 1 rules kept");
            checkEq((20L << 32) | 40L, Mc264ClientVoices.resolveMusicDelayPacked(evGame), "slot 1 specific restored");
            checkEq((100L << 32) | 200L, Mc264ClientVoices.resolveMusicDelayPacked(evMenu), "slot 1 fallback restored");

            // Negative removes slot 1 specific; removing absent is true no-op.
            check(Mc264ClientVoices.setMusicDelay(1, evGame, -1, 0), "remove specific");
            check(Mc264ClientVoices.setMusicDelay(1, 0x9999L, 0, -1), "remove absent");
            checkEq(1, Mc264ClientVoices.musicDelayRuleCount(), "1 rule left");

            // 128-rule cap: fill to 128, 129th fails, update existing succeeds.
            for (int i = 1; i < 128; i++) {
                check(Mc264ClientVoices.setMusicDelay(3, 0x10_000L + i, 10, 20), "fill " + i);
            }
            checkEq(128, Mc264ClientVoices.musicDelayRuleCount(), "at cap 128");
            check(!Mc264ClientVoices.setMusicDelay(3, 0x99_999L, 10, 20), "129th rejected");
            check(Mc264ClientVoices.setMusicDelay(1, 0L, 50, 60), "update at cap succeeds");
            checkEq((50L << 32) | 60L, Mc264ClientVoices.resolveMusicDelayPacked(evMenu), "updated fallback");

            // Wire validation for 615 and 616.
            byte[] valid = encodeSetMusicDelayReq(1, 0L, 100, 100);
            checkEq(-1, Mc264ClientVoices.syncSetMusicDelay(null, 20, out, 1), "615 null in");
            checkEq(-1, Mc264ClientVoices.syncSetMusicDelay(valid, 19, out, 1), "615 short inLen");
            checkEq(-1, Mc264ClientVoices.syncSetMusicDelay(new byte[21], 21, out, 1), "615 long inLen");
            checkEq(-1, Mc264ClientVoices.syncSetMusicDelay(valid, 20, null, 1), "615 null out");
            checkEq(-1, Mc264ClientVoices.syncSetMusicDelay(valid, 20, out, 0), "615 zero outCap");
            checkEq(-1, Mc264ClientVoices.syncSetMusicDelay(encodeSetMusicDelayReq(-1, 0L, 1, 2), 20, out, 1), "615 slot -1");
            checkEq(-1, Mc264ClientVoices.syncSetMusicDelay(encodeSetMusicDelayReq(1024, 0L, 1, 2), 20, out, 1), "615 slot 1024");
            checkEq(-1, Mc264ClientVoices.syncSetMusicDelay(encodeSetMusicDelayReq(1, 0L, 5, 4), 20, out, 1), "615 min>max");
            checkEq(-1, Mc264ClientVoices.syncSetMusicDelay(encodeSetMusicDelayReq(1, 0L, 0, 72_000_001), 20, out, 1), "615 >cap");
            checkEq(1, Mc264ClientVoices.syncSetMusicDelay(valid, 20, out, 1), "615 valid update");
            checkEq(1, out[0], "615 ok=1");
            checkEq(1, Mc264ClientVoices.syncSetMusicDelay(encodeSetMusicDelayReq(4, 0x777L, 1, 2), 20, out, 1), "615 full returns 1B");
            checkEq(0, out[0], "615 full ok=0");
            checkEq(-1, Mc264ClientVoices.handleSyncCall(null, 618, valid, 20, out, 1), "618 null adapter");

            checkEq(-1, Mc264ClientVoices.syncMusicState(null, new byte[1], 1, out, 21), "616 nonzero inLen");
            checkEq(-1, Mc264ClientVoices.syncMusicState(null, null, 0, null, 21), "616 null out");
            checkEq(-1, Mc264ClientVoices.syncMusicState(null, null, 0, out, 20), "616 short outCap");
            checkEq(0, Mc264ClientVoices.syncMusicState(null, null, 0, out, 21), "616 null mc -> absent");
            checkEq(-1, Mc264ClientVoices.handleSyncCall(null, 619, new byte[0], 0, out, 21), "619 null adapter");

            // encodeMusicState with fake MusicManagerAccess (idle).
            MusicManagerAccess idleAcc = new MusicManagerAccess() {
                @Override public net.minecraft.client.resources.sounds.SoundInstance marrow$getCurrentMusic() { return null; }
                @Override public int marrow$getNextSongDelay() { return 1234; }
            };
            checkEq(21, Mc264ClientVoices.encodeMusicState(idleAcc, null, out), "encodeMusicState idle len");
            checkEq(0L, HostCallCodec.getLe64(out, 0), "idle event_hash");
            checkEq(0L, HostCallCodec.getLe64(out, 8), "idle track_hash");
            checkEq(1234, HostCallCodec.getLe32(out, 16), "idle delay");
            checkEq(0, out[20], "idle playing=0");

            checkEq(21, Mc264ClientVoices.encodeMusicStateFields(0x1122L, 0x3344L, 55, true, out), "encode fields len");
            checkEq(0x1122L, HostCallCodec.getLe64(out, 0), "fields event_hash");
            checkEq(0x3344L, HostCallCodec.getLe64(out, 8), "fields track_hash");
            checkEq(55, HostCallCodec.getLe32(out, 16), "fields delay");
            checkEq(1, out[20], "fields playing=1");

            Mc264ClientVoices.resetMusicDelays();
            check(!Mc264ClientVoices.hasMusicDelayRules() && Mc264ClientVoices.musicDelayRuleCount() == 0, "resetMusicDelays clears all");
        } finally {
            Mc264ClientVoices.resetMusicDelays();
        }

        // Bytecode contract: Mc264Adapter clears music delays on uninstall & onClientClose only.
        String ad = "com/marrow/mc264/Mc264Adapter.class";
        check(methodRefs(ad, "uninstall").contains("resetMusicDelays"), "uninstall resets music delays");
        check(methodRefs(ad, "onClientClose").contains("resetMusicDelays"), "onClientClose resets music delays");
        check(!methodRefs(ad, "onClientDisconnect").contains("resetMusicDelays"), "onClientDisconnect keeps music delays");
        check(!methodRefs(ad, "onClientLevelChanged").contains("resetMusicDelays"), "onClientLevelChanged keeps music delays");
        String cv = "com/marrow/mc264/Mc264ClientVoices.class";
        java.util.Set<String> dRefs = methodRefs(cv, "handleSyncCall");
        check(dRefs.contains("clearMusicDelaySlot") && dRefs.contains("syncSetMusicDelay") && dRefs.contains("syncMusicState"),
            "handleSyncCall routes 603/615/616");
        check(methodRefs(cv, "syncMusicState").contains("isSameThread"), "syncMusicState checks client thread");
        check(methodRefs(cv, "isMusicDelayActiveNow").contains("getFinalSoundSourceVolume"), "respects music volume");
    }

    public static void main(String[] args) {
        testConstantsAndValidation();
        testDropHeld();
        testUseBlock();
        testDigBlock();
        testMusicDelayAndState();
        testBootstrapped();
        System.out.println("[Mc264PillarRPr2Test] PASS (" + checks + " checks)");
    }
}