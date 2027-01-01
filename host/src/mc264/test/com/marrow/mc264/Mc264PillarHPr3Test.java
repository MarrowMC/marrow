package com.marrow.mc264;

import com.marrow.hostcore.BlockFactsCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.ItemExtras;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.Msh2ShapeReader;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.OffHeapRegion;
import com.marrow.hostcore.PlayerInvSync;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.VirtualPackV2;
import com.marrow.hostcore.Xxh64;
import java.io.InputStream;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.attribute.NestMembersAttribute;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongToIntFunction;
import java.util.function.Predicate;
import java.util.zip.CRC32;
import net.minecraft.SharedConstants;
import net.minecraft.client.resources.language.ClientLanguage;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Unit tests for Pillar H PR 3: {@code TBL_FLUID} + {@code MFLX} v1 parsing, additive
 * {@code MBLX}/{@code ENT_*}/{@code BlockFacts}/{@code TOOL_CHECK}/{@code PARTICLE_FLAG}/
 * {@code COMBAT_FLAG}/{@code PLAYER_FLAG} constants, {@code level_event} allowlist, and
 * (with full runtime CP) 4-way {@code north/east/south/west} rotation/mirroring and
 * {@code MarrowPlainEntity} non-living hierarchy.
 */
public final class Mc264PillarHPr3Test {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };
    private static int checks;

    private Mc264PillarHPr3Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void testIssue1587PathDoorBootstrap() {
        Mc264BlockLifecycle.clearPathDoors();
        try {
            check(!Mc264BlockLifecycle.hasAnyPathDoor(), "i1587: initially inactive");
            McntDefs.BlockExtras woodEx = new McntDefs.BlockExtras(
                0, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "",
                McntDefs.PATH_DOOR_WOOD << McntDefs.MBLX_HI_PATH_DOOR_SHIFT);
            McntDefs.BlockExtras ironEx = new McntDefs.BlockExtras(
                0, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "",
                McntDefs.PATH_DOOR_IRON << McntDefs.MBLX_HI_PATH_DOOR_SHIFT);
            Mc264BlockLifecycle.registerPathDoor(net.minecraft.world.level.block.Blocks.STONE, 1L, "dd:no_open", woodEx);
            check(!Mc264BlockLifecycle.hasAnyPathDoor(), "i1587: stone without open skipped");

            net.minecraft.world.level.block.Block woodBlk = net.minecraft.world.level.block.Blocks.BARREL;
            net.minecraft.world.level.block.Block ironBlk = net.minecraft.world.level.block.Blocks.IRON_TRAPDOOR;
            Mc264BlockLifecycle.registerPathDoor(woodBlk, 2L, "dd:tall_oak", woodEx);
            Mc264BlockLifecycle.registerPathDoor(ironBlk, 3L, "dd:tall_iron", ironEx);
            check(Mc264BlockLifecycle.hasAnyPathDoor(), "i1587: active after register");

            net.minecraft.world.level.block.state.BlockState wClosed = woodBlk.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN, false);
            net.minecraft.world.level.block.state.BlockState wOpen = woodBlk.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN, true);
            net.minecraft.world.level.block.state.BlockState iClosed = ironBlk.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN, false);
            net.minecraft.world.level.block.state.BlockState iOpen = ironBlk.defaultBlockState()
                .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN, true);

            check(Mc264BlockLifecycle.pathDoorOpenState(wClosed) == 0, "i1587: wClosed == 0");
            check(Mc264BlockLifecycle.pathDoorOpenState(wOpen) == 1, "i1587: wOpen == 1");
            check(Mc264BlockLifecycle.pathDoorOpenState(net.minecraft.world.level.block.Blocks.STONE.defaultBlockState()) == -1, "i1587: stone == -1");

            final net.minecraft.world.level.block.state.BlockState[] slot = new net.minecraft.world.level.block.state.BlockState[1];
            net.minecraft.world.level.BlockGetter bg = new net.minecraft.world.level.BlockGetter() {
                @Override public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(net.minecraft.core.BlockPos p) { return null; }
                @Override public net.minecraft.world.level.block.state.BlockState getBlockState(net.minecraft.core.BlockPos p) { return slot[0]; }
                @Override public net.minecraft.world.level.material.FluidState getFluidState(net.minecraft.core.BlockPos p) { return net.minecraft.world.level.material.Fluids.EMPTY.defaultFluidState(); }
                @Override public int getHeight() { return 64; }
                @Override public int getMinY() { return 0; }
            };
            slot[0] = wClosed;
            check(Mc264BlockLifecycle.overridePathDoorType(bg, net.minecraft.core.BlockPos.ZERO)
                == net.minecraft.world.level.pathfinder.PathType.DOOR_WOOD_CLOSED, "i1587: wood closed");
            slot[0] = wOpen;
            check(Mc264BlockLifecycle.overridePathDoorType(bg, net.minecraft.core.BlockPos.ZERO)
                == net.minecraft.world.level.pathfinder.PathType.DOOR_OPEN, "i1587: wood open");
            slot[0] = iClosed;
            check(Mc264BlockLifecycle.overridePathDoorType(bg, net.minecraft.core.BlockPos.ZERO)
                == net.minecraft.world.level.pathfinder.PathType.DOOR_IRON_CLOSED, "i1587: iron closed");
            slot[0] = iOpen;
            check(Mc264BlockLifecycle.overridePathDoorType(bg, net.minecraft.core.BlockPos.ZERO)
                == net.minecraft.world.level.pathfinder.PathType.DOOR_OPEN, "i1587: iron open");
            slot[0] = net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
            check(Mc264BlockLifecycle.overridePathDoorType(bg, net.minecraft.core.BlockPos.ZERO) == null, "i1587: stone null");

            Mc264BlockLifecycle.clearPathDoors();
            check(!Mc264BlockLifecycle.hasAnyPathDoor(), "i1587: cleared");
        } finally {
            Mc264BlockLifecycle.clearPathDoors();
        }
    }

    public static void main(String[] args) throws Exception {
        testConstants();
        testFluidAndMflxParse();
        testBlockBasesEntityInsideBytecode();
        testBlockBasesLightBytecode();
        testSpriteRequireCompileOnly();
        testItemMarksCompileOnly();
        testBeaconEffectsCompileOnly();

        ClassLoader cl = Mc264PillarHPr3Test.class.getClassLoader();
        boolean hasRuntime = true;
        for (String r : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(r) == null) { hasRuntime = false; break; }
        }
        if (hasRuntime) {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            EntityInsideRuntime.bindVanillaComponents();
            testItemMarksBootstrap();
            testBeaconEffectsBootstrap();
            testToolChangesBootstrap();
            testFourWayRotateMirror();
            testBlockExtrasDescKeyAndClientLanguage();
            testBlockExtrasOffsetTypeDynamicShape();
            testBlockExtrasSkylightDampenWhenActive();
            testBlockBasesLightBlocking();
            testIssue1587PathDoorBootstrap();
            EntityInsideRuntime.run();
            testRequiredGuiSpriteSingleOpen();
            testReadScratchReuseAndBounds();
            testAnimatedGuiSpriteFrameDims();
            testSpriteRequireAndReload();
            check(!net.minecraft.world.entity.LivingEntity.class.isAssignableFrom(MarrowPlainEntity.class),
                "MarrowPlainEntity must not extend LivingEntity");
            System.out.println("[Mc264PillarHPr3Test] PASS (" + checks + " checks, including bootstrap)");
        } else {
            System.out.println("[Mc264PillarHPr3Test] PASS (" + checks + " checks, bootstrap skipped)");
        }
    }

    private static void testConstants() {
        check(McntDefs.MCNT_MFLX_DIR_EXT_OFF == 0x0CC, "MFLX dir ext off == 0x0CC");
        check(McntDefs.MCNT_FLAG_FLUID_EXTRAS == (1 << 15), "MCNT_FLAG_FLUID_EXTRAS == 1<<15");
        check(McntDefs.ENT_NON_LIVING == (1 << 7) && McntDefs.ENT_NO_PHYSICS == (1 << 8) && McntDefs.ENT_INVULNERABLE == (1 << 9),
            "ENT_* bits 7..9");
        check(McntDefs.MBLX_FLAGS_MASK == 0xFFFF_FFFF, "MBLX_FLAGS_MASK 32 bits");
        check(McntDefs.MBLX_HI_BLOCKS_LIGHT == (1 << 3)
            && McntDefs.MBLX_HI_HAS_LIGHT_DAMPENING == (1 << 4)
            && McntDefs.MBLX_HI_LIGHT_DAMPENING_SHIFT == 5
            && McntDefs.MBLX_HI_LIGHT_DAMPENING_MASK == (0xF << 5)
            && McntDefs.MBLX_LIGHT_DAMPENING_MAX == 15,
            "MBLX_HI light constants");
        check(McntDefs.MBLX_HI_HAS_INSTRUMENT == (1 << 9)
            && McntDefs.MBLX_HI_INSTRUMENT_SHIFT == 10
            && McntDefs.MBLX_HI_INSTRUMENT_MASK == (0x1F << 10)
            && McntDefs.NOTE_INSTRUMENT_MAX == 26
            && McntDefs.isValidMblxFlagsHi(McntDefs.MBLX_HI_HAS_INSTRUMENT)
            && McntDefs.isValidMblxFlagsHi(McntDefs.MBLX_HI_HAS_INSTRUMENT | (26 << 10))
            && !McntDefs.isValidMblxFlagsHi(1 << 10)
            && !McntDefs.isValidMblxFlagsHi(McntDefs.MBLX_HI_HAS_INSTRUMENT | (27 << 10))
            && McntDefs.isValidMblxFlagsHi(McntDefs.PATH_DOOR_WOOD << McntDefs.MBLX_HI_PATH_DOOR_SHIFT)
            && McntDefs.isValidMblxFlagsHi(McntDefs.PATH_DOOR_IRON << McntDefs.MBLX_HI_PATH_DOOR_SHIFT)
            && !McntDefs.isValidMblxFlagsHi(3 << McntDefs.MBLX_HI_PATH_DOOR_SHIFT)
            && !McntDefs.isValidMblxFlagsHi(1 << 17),
            "MBLX_HI instrument and path_door constants and validation");
        check(McntDefs.MBLX_FLAGS_HI_MASK == 0x1FFFF, "MBLX_FLAGS_HI_MASK matches assigned high bits");
        check(HostCallCodec.BEV_MOB_DOOR == 15, "BEV_MOB_DOOR == 15");
        check(McntDefs.MBLX_VERSION == 1 && McntDefs.STRIDE_BLOCK_EXTRAS == 48, "MBLX v1 48B");
        check(McntDefs.MBLX_VERSION_V2 == 2 && McntDefs.STRIDE_BLOCK_EXTRAS_V2 == 56, "MBLX v2 56B");
        check(BlockFactsCodec.BLOCK_STURDY_DOWN == (1 << 15) && BlockFactsCodec.BLOCK_CONNECT_EXCEPTION == (1 << 23),
            "BlockFacts sturdy/center/exception bits 15..23");
        check(HostCallCodec.TOOL_CHECK_FAST_TOOL == 16 && HostCallCodec.TOOL_CHECK_DAMAGE_MASK == 0xFF00,
            "TOOL_CHECK_FAST_TOOL & damage mask");
        check(ServerEventCodec.PARTICLE_FLAG_BLOCK == (1 << 2), "PARTICLE_FLAG_BLOCK bit 2");
        check(HostCoreRuntime.COMBAT_FLAG_ITEM_ENTITY == (1 << 8), "COMBAT_FLAG_ITEM_ENTITY bit 8");
        check(HostCoreRuntime.EXT_HOOK_ID_CLIENT_BLOCK_BREAK == 9, "EXT_HOOK_ID_CLIENT_BLOCK_BREAK == 9");
        check(PlayerInvSync.PLAYER_FLAG_LEFT_HANDED == (1 << 14), "PLAYER_FLAG_LEFT_HANDED bit 14");
        check(Mc264BlockExtras.isAllowedLevelEvent(2001) && Mc264BlockExtras.isAllowedLevelEvent(1009), "level_event allows 2001/1009");
        check(!Mc264BlockExtras.isAllowedLevelEvent(9999), "level_event rejects 9999");
        check((Mc264BlockExtras.SET_BLOCK_FLAGS_MASK & (2 | 16)) == (2 | 16), "set_block_flags allows 2|16");
        check(!MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_BUTTON, true), "button base never collides");
        check(!MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_STANDING_SIGN, true), "standing sign base never collides");
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_WALL, false), "wall base always collides");
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_FENCE, false), "fence base always collides");
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_FENCE_GATE, false), "fence gate base always collides");
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_PANE, false), "pane base always collides");
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_WALL_HANGING_SIGN, false), "wall hanging sign base always collides");
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_SKULL, false), "skull base always collides");
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_PILLAR, true)
            && !MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_PILLAR, false), "pillar base follows props collision");
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_FALLING, true)
            && !MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_FALLING, false), "falling base follows props collision");
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_CHEST, true)
            && !MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_CHEST, false), "chest base follows props collision");
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_SHULKER_BOX, true)
            && !MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_SHULKER_BOX, false), "shulker base follows props collision");
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_BARREL, true)
            && !MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_BARREL, false), "barrel base follows props collision");

        // #1317: MBS1_OPEN_LARGE_MENU codec + pending-open queue (safe on 18-JAR compile-only CP).
        Mc264LargeContainers.clearPendingOpens();
        check(com.marrow.hostcore.HostCallCodec.MBS1_OPEN_LARGE_MENU == 12
            && com.marrow.hostcore.HostCallCodec.MBS1_OPEN_LARGE_MENU_BYTES == 12, "i1317: MBS1 constants");
        byte[] open12 = Mc264LargeContainers.encodeOpenFrame(7, 12);
        check(Mc264CollisionPolicy.onClientPayload(null, open12), "i1317: MBS1_OPEN_LARGE_MENU accepted");
        check(Mc264LargeContainers.consumePendingOpen(7) == 12
            && Mc264LargeContainers.consumePendingOpen(7) == 0, "i1317: consumePendingOpen is one-shot");
        check(Mc264LargeContainers.onClientOpenFrame(Mc264LargeContainers.encodeOpenFrame(1, 7))
            && Mc264LargeContainers.onClientOpenFrame(Mc264LargeContainers.encodeOpenFrame(100, 56)),
            "i1317: boundary containerId/rows accepted");
        Mc264CollisionPolicy.resetRemoteClient();
        check(Mc264LargeContainers.consumePendingOpen(1) == 0
            && Mc264LargeContainers.consumePendingOpen(100) == 0, "i1317: resetRemoteClient clears pending opens");
        check(!Mc264LargeContainers.recordPendingOpen(0, 7)
            && !Mc264LargeContainers.recordPendingOpen(101, 7)
            && !Mc264LargeContainers.recordPendingOpen(1, 6)
            && !Mc264LargeContainers.recordPendingOpen(1, 57)
            && !Mc264LargeContainers.onClientOpenFrame(null)
            && !Mc264LargeContainers.onClientOpenFrame(new byte[11])
            && !Mc264LargeContainers.onClientOpenFrame(new byte[13]),
            "i1317: invalid MBS1_OPEN_LARGE_MENU rejected fail-closed");
        byte[] badRows = open12.clone();
        badRows[10] = 57;
        check(!Mc264LargeContainers.onClientOpenFrame(badRows), "i1317: rows=57 frame rejected");
        byte[] badCid = open12.clone();
        badCid[8] = 0;
        check(!Mc264LargeContainers.onClientOpenFrame(badCid), "i1317: cid=0 frame rejected");
        for (int pk : new int[] {
            McntDefs.BLOCK_BASE_CROP, McntDefs.BLOCK_BASE_BERRY_BUSH, McntDefs.BLOCK_BASE_VINE,
            McntDefs.BLOCK_BASE_GROWING_PLANT, McntDefs.BLOCK_BASE_GROWING_PLANT_BODY,
            McntDefs.BLOCK_BASE_DOUBLE_PLANT, McntDefs.BLOCK_BASE_TORCH, McntDefs.BLOCK_BASE_WALL_TORCH,
            McntDefs.BLOCK_BASE_RAIL
        }) {
            check(!MarrowBlockBases.hasCollisionShape(pk, true)
                && !MarrowBlockBases.hasCollisionShape(pk, false), "plant base " + pk + " forces noCollision");
        }
        check(MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_LEAVES, true)
            && !MarrowBlockBases.hasCollisionShape(McntDefs.BLOCK_BASE_LEAVES, false), "leaves base follows props collision");
    }

    private static void testFluidAndMflxParse() {
        String id = "decorative_blocks:thatch";
        String still = "decorative_blocks:block/thatch_still";
        byte[] idB = id.getBytes(StandardCharsets.UTF_8);
        byte[] stB = still.getBytes(StandardCharsets.UTF_8);
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolLen = idB.length + stB.length;
        int tblOff = (poolOff + poolLen + 7) & ~7;
        int mflxOff = (tblOff + McntDefs.STRIDE_FLUID + 7) & ~7;
        int total = mflxOff + McntDefs.MFLX_HEADER_BYTES + McntDefs.STRIDE_FLUID_EXTRAS;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, McntDefs.MCNT_FLAG_FLUID_EXTRAS);
        bb.putInt(12, ItemDef88.MCNT_TABLE_COUNT);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, poolLen);
        System.arraycopy(idB, 0, raw, poolOff, idB.length);
        System.arraycopy(stB, 0, raw, poolOff + idB.length, stB.length);
        int fDir = ItemDef88.MCNT_HEADER_BYTES + McntDefs.TBL_FLUID * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        bb.putInt(fDir, tblOff);
        bb.putInt(fDir + 4, 1);
        bb.putInt(fDir + 8, McntDefs.STRIDE_FLUID);
        bb.putInt(McntDefs.MCNT_MFLX_DIR_EXT_OFF, mflxOff);

        long h = Xxh64.hash(id);
        bb.putLong(tblOff, h);
        bb.putInt(tblOff + 8, 0);
        bb.putInt(tblOff + 12, idB.length);
        bb.putInt(tblOff + 16, 0xAC8D08FF);
        bb.putInt(tblOff + 20, 200);
        bb.putInt(tblOff + 24, 2000);
        bb.putInt(tblOff + 28, 300000);

        bb.putInt(mflxOff, McntDefs.MFLX_MAGIC);
        bb.putInt(mflxOff + 4, 1);
        bb.putInt(mflxOff + 8, McntDefs.STRIDE_FLUID_EXTRAS);
        bb.putInt(mflxOff + 12, McntDefs.MFLX_VERSION);
        int rec = mflxOff + McntDefs.MFLX_HEADER_BYTES;
        bb.putLong(rec, h);
        bb.putInt(rec + 24, idB.length);
        bb.putInt(rec + 28, stB.length);
        bb.putInt(rec + 48, McntDefs.MFLX_NO_BUCKET_PICKUP | McntDefs.MFLX_DRAPE_DOWN_ONLY);
        raw[rec + 52] = 2;
        raw[rec + 53] = 4;
        bb.putShort(rec + 54, (short) 8);
        bb.putFloat(rec + 56, 100.0f);
        bb.putFloat(rec + 60, 0.2f);
        bb.putInt(rec + 64, 0xAC8D08FF);
        bb.putFloat(rec + 68, 0.25f);
        bb.putFloat(rec + 72, 1.0f);
        bb.putShort(rec + 76, (short) 60);
        bb.putShort(rec + 78, (short) 80);

        McntDefs.FluidDef[] defs = McntDefs.parseFluids(raw, 0);
        check(defs.length == 1 && defs[0].id().equals(id) && defs[0].density() == 200, "TBL_FLUID decoded");
        McntDefs.FluidExtras ex = defs[0].extras();
        check(ex.stillTex().equals(still) && ex.slopeFindDist() == 2 && ex.dropOff() == 4 && ex.tickDelay() == 8, "MFLX flow fields");
        check(ex.fireIgnite() == 60 && ex.fireBurn() == 80 && ex.hasFlag(McntDefs.MFLX_DRAPE_DOWN_ONLY), "MFLX fire & drape flags");

        // Issue #961: MFLX still_tex/flow_tex map to ResourceManager PNG paths for MSPR publishing.
        McntDefs.FluidExtras tcEx = new McntDefs.FluidExtras(
            Xxh64.hash("tconstruct:ichor"), 0L, 0L,
            "tconstruct:block/fluid/slime/ichor/still",
            "tconstruct:block/fluid/slime/ichor/flowing_inverted",
            "", McntDefs.MFLX_NO_TINT | McntDefs.MFLX_INVERTED_FLOW,
            2, 2, 30, 100.0f, 0.0f, 0, 0.25f, 1.0f, 0, 0);
        McntDefs.FluidExtras badEx = new McntDefs.FluidExtras(
            Xxh64.hash("demo:bad"), 0L, 0L,
            "nocolon", "demo:block/../escape", "", 0,
            4, 1, 5, 100.0f, 1.0f, 0, 0.25f, 1.0f, 0, 0);
        McntDefs.FluidDef[] sampleDefs = new McntDefs.FluidDef[] {
            new McntDefs.FluidDef(0, "tconstruct:ichor", tcEx.fluidHash(), 0xFFFF_FFFF, -1600, 10000, 1_000_000, 0, true, 0, tcEx),
            new McntDefs.FluidDef(1, "demo:plain", Xxh64.hash("demo:plain"), 0x1122_33FF, 1000, 1000, 300_000, 0, false, 0, McntDefs.FluidExtras.DEFAULT),
            new McntDefs.FluidDef(2, "demo:bad", badEx.fluidHash(), 0xFFFF_FFFF, 1000, 1000, 300_000, 0, false, 0, badEx),
        };
        check(tcEx.hasFlag(McntDefs.MFLX_NO_TINT), "MFLX_NO_TINT flag");
        check(Mc264HostAssets.mflxFluidTextureIds(sampleDefs).equals(List.of(
            "tconstruct:textures/block/fluid/slime/ichor/still.png",
            "tconstruct:textures/block/fluid/slime/ichor/flowing_inverted.png"
        )), "mflxFluidTextureIds resolves valid MFLX sprites and skips empty/invalid");
        check(Mc264HostAssets.mflxFluidTextureIds(null).isEmpty(), "mflxFluidTextureIds null safe");

        raw[rec + 53] = 0;
        boolean rejected = false;
        try { McntDefs.parseFluids(raw, 0); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "MFLX rejects dropOff == 0");
    }

    private static void testSpriteRequireCompileOnly() throws Exception {
        check(com.marrow.hostcore.ClientMediaCodec.SYNC_OP_SPRITE_REQUIRE == 613, "SYNC_OP_SPRITE_REQUIRE == 613");
        check(com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(613), "613 is client sync op");
        check(com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(614), "614 is client sync op");
        check(com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(615), "615 is client sync op");
        check(com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(616), "616 is client sync op");
        check(com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(617), "617 is client sync op");
        check(com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(618), "618 is client sync op");
        check(com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(619), "619 is client sync op");
        check(com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(620), "620 is client sync op");
        check(com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(621), "621 is client sync op");
        check(com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(622), "622 is client sync op");
        check(com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(623), "623 is client sync op");
        check(!com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(628), "628 unassigned");
        check(Mc264ClientVoices.handleSyncCall(null, 613, new byte[24], 24, new byte[48], 48) == -1,
            "null adapter rejected for 613");
        check(Mc264HostAssets.handleSyncSpriteRequire(null, null, new byte[24], 24, new byte[48], 48) == -1,
            "handleSyncSpriteRequire null adapter rejected");
        check(Mc264HostAssets.requireSprite(null, "minecraft:textures/entity/experience/experience_orb.png", 0, false) == null,
            "requireSprite null ResourceManager rejected");
        // Verify Mc264HostAssets never touches java.io.File, java.nio.file, or java.net (ResourceManager only).
        try (InputStream is = Mc264HostAssets.class.getResourceAsStream("Mc264HostAssets.class")) {
            check(is != null, "Mc264HostAssets.class readable");
            ClassModel cm = ClassFile.of().parse(is.readAllBytes());
            for (var cpe : cm.constantPool()) {
                if (cpe instanceof ClassEntry ce) {
                    String name = ce.asInternalName();
                    check(!name.equals("java/io/File")
                            && !name.startsWith("java/nio/file/")
                            && !name.startsWith("java/net/"),
                        "Mc264HostAssets must not reference filesystem/network class: " + name);
                }
            }
        }
        // Verify real 26.4.1 experience_orb.png exists and is 64x64.
        try (InputStream is = Mc264PillarHPr3Test.class.getClassLoader()
                .getResourceAsStream("assets/minecraft/textures/entity/experience/experience_orb.png")) {
            check(is != null, "26.4.1 experience_orb.png present");
            byte[] orb = is.readAllBytes();
            check(com.marrow.hostcore.HostAssetsCodec.peekPngDimensions(orb) == ((64L << 32) | 64L),
                "26.4.1 experience_orb.png is 64x64");
        }
    }

    private static byte[] encodeItemMarksReq(int slot, int reqFlags, int pad, Mc264ItemMarks.RawMark... marks) {
        int hdr = com.marrow.hostcore.ClientMediaCodec.ITEM_MARKS_REQ_HDR_BYTES;
        int rec = com.marrow.hostcore.ClientMediaCodec.ITEM_MARK_WIRE_BYTES;
        byte[] buf = new byte[hdr + marks.length * rec];
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(buf).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, slot);
        buf[4] = (byte) reqFlags;
        buf[5] = (byte) pad;
        bb.putShort(6, (short) marks.length);
        for (int i = 0; i < marks.length; i++) {
            int off = hdr + i * rec;
            Mc264ItemMarks.RawMark m = marks[i];
            bb.putLong(off, m.targetHash());
            bb.putLong(off + 8, m.componentHash());
            bb.putLong(off + 16, m.spriteHash());
            bb.putShort(off + 24, m.offsetX());
            bb.putShort(off + 26, m.offsetY());
            bb.putShort(off + 28, (short) m.width());
            bb.putShort(off + 30, (short) m.height());
            bb.putInt(off + 32, m.rgba());
            bb.putInt(off + 36, m.flags());
        }
        return buf;
    }

    private static void testItemMarksCompileOnly() throws Exception {
        var cmc = com.marrow.hostcore.ClientMediaCodec.class;
        check(cmc != null, "ClientMediaCodec loaded");
        check(com.marrow.hostcore.ClientMediaCodec.SYNC_OP_SET_ITEM_MARKS == 615, "SYNC_OP_SET_ITEM_MARKS == 615");
        check(com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(615), "615 is client sync op");
        check(!com.marrow.hostcore.ClientMediaCodec.isCommonSyncOp(615), "615 is not common sync op");
        check(com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(616), "616 is client sync op");
        check(com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(617), "617 is client sync op");
        check(com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(618), "618 is client sync op");
        check(com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(619), "619 is client sync op");
        check(com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(620), "620 is client sync op");
        check(com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(621), "621 is client sync op");
        check(com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(622), "622 is client sync op");
        check(com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(623), "623 is client sync op");
        check(!com.marrow.hostcore.ClientMediaCodec.isClientSyncOp(628), "628 unassigned");
        check(Mc264ClientVoices.handleSyncCall(null, 615, new byte[8], 8, new byte[1], 1) == -1,
            "null adapter rejected for 615");

        // Verify Mc264ItemMarks has zero reflection, zero OpenGL, and zero filesystem/network refs.
        try (InputStream is = Mc264ItemMarks.class.getResourceAsStream("Mc264ItemMarks.class")) {
            check(is != null, "Mc264ItemMarks.class readable");
            ClassModel cm = ClassFile.of().parse(is.readAllBytes());
            for (var cpe : cm.constantPool()) {
                if (cpe instanceof ClassEntry ce) {
                    String name = ce.asInternalName();
                    check(!name.startsWith("java/lang/reflect/")
                            && !name.equals("java/lang/invoke/MethodHandle")
                            && !name.startsWith("org/lwjgl/opengl/")
                            && !name.equals("java/io/File")
                            && !name.startsWith("java/nio/file/")
                            && !name.startsWith("java/net/"),
                        "Mc264ItemMarks must not reference forbidden class: " + name);
                }
            }
        }

        Mc264ItemMarks.resetAll();
        try {
            check(!Mc264ItemMarks.hasActiveMarks(), "initially no active marks");
            Mc264ItemMarks.onItemDecorationsTail(null, null, 0, 0);

            byte[] out = new byte[1];
            var m1 = new Mc264ItemMarks.RawMark(0x11L, 0L, 0x33L, (short) -16, (short) 32, 1, 32, 0x112233CC, 0);
            var m2 = new Mc264ItemMarks.RawMark(0x22L, 0x44L, 0x55L, (short) 10, (short) -1, 5, 5, 0xFFFFFFFF,
                com.marrow.hostcore.ClientMediaCodec.ITEM_MARK_FLAGS_MASK);
            var mZeroAlpha = new Mc264ItemMarks.RawMark(0x11L, 0L, 0x33L, (short) 0, (short) 0, 4, 4, 0xFFFFFF00, 0);

            // Zero-alpha rule is stored and counted, while keeping fast-path hasActiveMarks false.
            byte[] reqZa = encodeItemMarksReq(7, 0, 0, mZeroAlpha);
            check(Mc264ItemMarks.handleSyncSetItemMarks(reqZa, reqZa.length, out, 1) == 1 && out[0] == 1,
                "zero-alpha mark accepted");
            check(Mc264ItemMarks.totalRuleCount() == 1 && !Mc264ItemMarks.hasActiveMarks(),
                "zero-alpha-only table keeps hasActiveMarks false");
            Mc264ItemMarks.clearSlot(7);

            // Slot ordering: insert slot 5 (remote) then slot 2 (local) -> snapshot has slot 2 before slot 5.
            byte[] req5 = encodeItemMarksReq(5, com.marrow.hostcore.ClientMediaCodec.ITEM_MARKS_REQ_FLAG_REMOTE, 0, m2);
            byte[] req2 = encodeItemMarksReq(2, 0, 0, m1);
            check(Mc264ItemMarks.handleSyncSetItemMarks(req5, req5.length, out, 1) == 1 && out[0] == 1, "slot 5 set");
            check(Mc264ItemMarks.handleSyncSetItemMarks(req2, req2.length, out, 1) == 1 && out[0] == 1, "slot 2 set");
            check(Mc264ItemMarks.hasActiveMarks(), "hasActiveMarks true after visible insert");
            Mc264ItemMarks.RawMark[] snap = Mc264ItemMarks.snapshotRawMarks();
            check(snap.length == 2 && snap[0].equals(m1) && snap[1].equals(m2),
                "snapshot preserves ascending slot order and negative offset round-trip");

            // Malformed and invalid requests return -1 and preserve prior valid rules.
            check(Mc264ItemMarks.handleSyncSetItemMarks(req2, 7, out, 1) == -1, "short header rejected");
            check(Mc264ItemMarks.handleSyncSetItemMarks(req2, 47, out, 1) == -1, "truncated record rejected");
            check(Mc264ItemMarks.handleSyncSetItemMarks(req2, req2.length, out, 0) == -1, "zero outCap rejected");
            byte[] badSlot = encodeItemMarksReq(1024, 0, 0, m1);
            check(Mc264ItemMarks.handleSyncSetItemMarks(badSlot, badSlot.length, out, 1) == -1, "slot 1024 rejected");
            byte[] badReqFlag = encodeItemMarksReq(2, 2, 0, m1);
            check(Mc264ItemMarks.handleSyncSetItemMarks(badReqFlag, badReqFlag.length, out, 1) == -1, "bad reqFlags rejected");
            byte[] badPad = encodeItemMarksReq(2, 0, 1, m1);
            check(Mc264ItemMarks.handleSyncSetItemMarks(badPad, badPad.length, out, 1) == -1, "nonzero pad rejected");
            var badFlagMark = new Mc264ItemMarks.RawMark(0x11L, 0L, 0x33L, (short) 0, (short) 0, 4, 4, -1, 8);
            var badBarCap = new Mc264ItemMarks.RawMark(0x11L, 0L, 257L, (short) 2, (short) 13, 13, 2, -1,
                com.marrow.hostcore.ClientMediaCodec.ITEM_MARK_FLAG_BAR_CONTAINER);
            byte[] badBarCapReq = encodeItemMarksReq(2, 0, 0, badBarCap);
            check(Mc264ItemMarks.handleSyncSetItemMarks(badBarCapReq, badBarCapReq.length, out, 1) == -1,
                "bar capacity 257 rejected");
            check(Mc264ItemMarks.computeContainerBarWidth(0.0, 27) == 0, "bar width 0 when empty");
            check(Mc264ItemMarks.computeContainerBarWidth(Double.NaN, 27) == 0, "bar width 0 on NaN");
            check(Mc264ItemMarks.computeContainerBarWidth(1.0 / 64.0, 27) == 1, "non-empty bar width >= 1");
            check(Mc264ItemMarks.computeContainerBarWidth(13.0, 27) == 6, "13/27 -> 6 px");
            check(Mc264ItemMarks.computeContainerBarWidth(27.0, 27) == 13, "27/27 -> 13 px");
            check(Mc264ItemMarks.computeContainerBarWidth(50.0, 27) == 13, "overfull clamped to 13 px");
            byte[] badMarkReq = encodeItemMarksReq(2, 0, 0, badFlagMark);
            check(Mc264ItemMarks.handleSyncSetItemMarks(badMarkReq, badMarkReq.length, out, 1) == -1, "unknown mark flag rejected");
            var badEmptyTarget = new Mc264ItemMarks.RawMark(0L, 0L, 0x33L, (short) 0, (short) 0, 4, 4, -1, 0);
            byte[] badEmptyReq = encodeItemMarksReq(2, 0, 0, badEmptyTarget);
            check(Mc264ItemMarks.handleSyncSetItemMarks(badEmptyReq, badEmptyReq.length, out, 1) == -1, "empty target+comp rejected");
            var badTagZero = new Mc264ItemMarks.RawMark(0L, 0x44L, 0x33L, (short) 0, (short) 0, 4, 4, -1, 1);
            byte[] badTagReq = encodeItemMarksReq(2, 0, 0, badTagZero);
            check(Mc264ItemMarks.handleSyncSetItemMarks(badTagReq, badTagReq.length, out, 1) == -1, "tag flag with 0 target rejected");
            var badOff = new Mc264ItemMarks.RawMark(0x11L, 0L, 0x33L, (short) -17, (short) 0, 4, 4, -1, 0);
            byte[] badOffReq = encodeItemMarksReq(2, 0, 0, badOff);
            check(Mc264ItemMarks.handleSyncSetItemMarks(badOffReq, badOffReq.length, out, 1) == -1, "offset -17 rejected");
            check(Mc264ItemMarks.ruleCountForSlot(2) == 1 && Mc264ItemMarks.totalRuleCount() == 2,
                "invalid requests preserve prior valid rules");

            // clearRemote keeps local slot 2 and drops remote slot 5.
            Mc264ItemMarks.clearRemote();
            check(Mc264ItemMarks.ruleCountForSlot(2) == 1 && Mc264ItemMarks.ruleCountForSlot(5) == 0,
                "clearRemote drops remote slot and keeps local slot");
            check(Mc264ItemMarks.hasActiveMarks(), "local slot keeps hasActiveMarks true");

            // SYNC_OP_CLIENT_MEDIA_CLEAR_SLOT (603) clears slot 2.
            byte[] clr2 = new byte[] { 2, 0, 0, 0 };
            check(Mc264ClientVoices.handleSyncCall(null,
                com.marrow.hostcore.ClientMediaCodec.SYNC_OP_CLIENT_MEDIA_CLEAR_SLOT, clr2, 4, out, 1) == 1,
                "603 clear slot succeeds");
            check(Mc264ItemMarks.totalRuleCount() == 0 && !Mc264ItemMarks.hasActiveMarks(),
                "603 clears slot 2 item marks");

            // Per-slot 128 cap and global 512 cap without wiping prior valid rules.
            Mc264ItemMarks.RawMark[] full128 = new Mc264ItemMarks.RawMark[128];
            java.util.Arrays.fill(full128, m1);
            Mc264ItemMarks.RawMark[] over129 = new Mc264ItemMarks.RawMark[129];
            java.util.Arrays.fill(over129, m1);
            for (int s = 0; s < 4; s++) {
                byte[] r = encodeItemMarksReq(s, 0, 0, full128);
                check(Mc264ItemMarks.handleSyncSetItemMarks(r, r.length, out, 1) == 1 && out[0] == 1,
                    "slot " + s + " accepts 128 marks");
            }
            check(Mc264ItemMarks.totalRuleCount() == 512, "global count == 512");
            byte[] rOver = encodeItemMarksReq(0, 0, 0, over129);
            check(Mc264ItemMarks.handleSyncSetItemMarks(rOver, rOver.length, out, 1) == -1, "129 rejected on wire");
            check(Mc264ItemMarks.ruleCountForSlot(0) == 128, "slot 0 preserved after 129 rejection");
            // Replacing slot 0 with 128 still fits in 512.
            byte[] rRep = encodeItemMarksReq(0, 0, 0, full128);
            check(Mc264ItemMarks.handleSyncSetItemMarks(rRep, rRep.length, out, 1) == 1 && out[0] == 1,
                "replacing 128-rule slot at global 512 succeeds");
            // 5th slot rejected with out[0] == 0.
            byte[] r4 = encodeItemMarksReq(4, 0, 0, m2);
            check(Mc264ItemMarks.handleSyncSetItemMarks(r4, r4.length, out, 1) == 1 && out[0] == 0,
                "5th slot rejected over global 512 cap");
            // Shrink slot 3 to 127 -> slot 4 accepts 1, then rejects 2 keeping 1.
            Mc264ItemMarks.RawMark[] sub127 = java.util.Arrays.copyOf(full128, 127);
            check(Mc264ItemMarks.setForSlot(3, false, sub127), "slot 3 shrinks to 127");
            check(Mc264ItemMarks.setForSlot(4, false, new Mc264ItemMarks.RawMark[] { m2 }), "slot 4 accepts 1");
            check(!Mc264ItemMarks.setForSlot(4, false, new Mc264ItemMarks.RawMark[] { m2, m1 }), "slot 4 rejects 2");
            check(Mc264ItemMarks.ruleCountForSlot(4) == 1 && Mc264ItemMarks.totalRuleCount() == 512,
                "slot 4 prior rule preserved on global cap overflow");
            // Empty list clears slot 4.
            byte[] r4Empty = encodeItemMarksReq(4, 0, 0);
            check(Mc264ItemMarks.handleSyncSetItemMarks(r4Empty, r4Empty.length, out, 1) == 1 && out[0] == 1,
                "empty list clears slot 4");
            check(Mc264ItemMarks.ruleCountForSlot(4) == 0 && Mc264ItemMarks.totalRuleCount() == 511,
                "slot 4 cleared");
            Mc264ItemMarks.onItemDecorationsTail(null, null, 0, 0);
        } finally {
            Mc264ItemMarks.resetAll();
        }
    }


    private static void testBeaconEffectsCompileOnly() {
        // Primary row: 1..3 exact vanilla (center 76, stride 24, clear of pyramid 18..36 and divider 115).
        check(Mc264BeaconEffectsClient.computePrimaryRowX(1, 0) == 65, "i1428: primary 1 vanilla x=65");
        check(Mc264BeaconEffectsClient.computePrimaryRowX(2, 0) == 53
            && Mc264BeaconEffectsClient.computePrimaryRowX(2, 1) == 77, "i1428: primary 2 vanilla");
        check(Mc264BeaconEffectsClient.computePrimaryRowX(3, 0) == 41
            && Mc264BeaconEffectsClient.computePrimaryRowX(3, 1) == 65
            && Mc264BeaconEffectsClient.computePrimaryRowX(3, 2) == 89, "i1428: primary 3 clear 41..110");
        // Primary 4: stride 23 inside 10..114 (22..112), zero overlap.
        for (int i = 0; i < 4; i++) {
            int x = Mc264BeaconEffectsClient.computePrimaryRowX(4, i);
            check(x >= 10 && x + 22 - 1 <= 114, "i1428: primary 4[" + i + "] inside well: " + x);
            if (i > 0) {
                check(x - Mc264BeaconEffectsClient.computePrimaryRowX(4, i - 1) == 23, "i1428: primary 4 1px gap");
            }
        }
        // Primary 5..10: compacted inside 11..113 (never clips off panel or crosses divider).
        for (int cnt = 5; cnt <= 10; cnt++) {
            for (int i = 0; i < cnt; i++) {
                int x = Mc264BeaconEffectsClient.computePrimaryRowX(cnt, i);
                check(x >= 11 && x + 22 - 1 <= 113, "i1428: primary " + cnt + "[" + i + "] in 11..113: " + x);
            }
        }
        // Secondary 1..4: exact vanilla single row at y=47 inside 117..219.
        for (int cnt = 1; cnt <= 4; cnt++) {
            for (int i = 0; i < cnt; i++) {
                int p = Mc264BeaconEffectsClient.computeSecondaryPos(cnt, i);
                int x = p >> 16, y = (short) (p & 0xFFFF);
                check(y == 47 && x >= 117 && x + 22 - 1 <= 219, "i1428: sec " + cnt + "[" + i + "] = " + x + "," + y);
            }
        }
        // Secondary 5..8: 2-row wrap (y=47, y=72), up to 4/row, zero overlap, inside 117..219 x 42..97.
        for (int cnt = 5; cnt <= 8; cnt++) {
            for (int i = 0; i < cnt; i++) {
                int p = Mc264BeaconEffectsClient.computeSecondaryPos(cnt, i);
                int x = p >> 16, y = (short) (p & 0xFFFF);
                int wantY = i < 4 ? 47 : 72;
                check(y == wantY && x >= 117 && x + 22 - 1 <= 219 && y + 22 - 1 <= 97,
                    "i1428: sec " + cnt + "[" + i + "] = " + x + "," + y);
            }
        }
        // Secondary 9..12: 2-row compacted inside 118..218.
        for (int cnt = 9; cnt <= 12; cnt++) {
            for (int i = 0; i < cnt; i++) {
                int p = Mc264BeaconEffectsClient.computeSecondaryPos(cnt, i);
                int x = p >> 16, y = (short) (p & 0xFFFF);
                check((y == 47 || y == 72) && x >= 118 && x + 22 - 1 <= 218,
                    "i1428: sec " + cnt + "[" + i + "] in 118..218: " + x + "," + y);
            }
        }
        // Inactive fast-path does not throw.
        Mc264BeaconEffects.reset();
        check(!Mc264BeaconEffects.isActive(), "i1428: starts inactive");
        check(Mc264BeaconEffects.filterRequiredLevels(Integer.MAX_VALUE, null) == Integer.MAX_VALUE, "i1428: inactive level");
        Mc264BeaconEffectsClient.layoutButtons(List.of(), 0, 0);
    }

    private static void testBlockShapePropsBootstrap() {
        var pNorth = new McntDefs.StatePropDef(
            0, "snow:north", "north", Xxh64.hash("snow:north"),
            McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of(), false);
        var pLayers = new McntDefs.StatePropDef(
            1, "snow:layers", "layers", Xxh64.hash("snow:layers"),
            McntDefs.PROP_INT, 3, 8, 1, 0, List.of(), true);
        // Build a minimal MSH2 table for defId=0 with state_key=0 (half height) and state_key=1 (full height).
        int hdr = com.marrow.hostcore.Msh2ShapeReader.HEADER_BYTES;
        int ent = com.marrow.hostcore.Msh2ShapeReader.INDEX_ENTRY_BYTES;
        int box = com.marrow.hostcore.Msh2ShapeReader.BOX_BYTES;
        int poolOff = hdr + 2 * ent;
        int crcOff = poolOff + 2 * box;
        byte[] buf = new byte[crcOff + 4];
        var bb = java.nio.ByteBuffer.wrap(buf).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, com.marrow.hostcore.Msh2ShapeReader.MAGIC);
        bb.putShort(4, (short) com.marrow.hostcore.Msh2ShapeReader.VERSION);
        bb.putInt(8, 2);
        bb.putInt(12, 2);
        // entry 0: blk=0, sk=0, ch=0, first=0, cnt=1
        bb.putInt(hdr, 0); bb.putShort(hdr + 4, (short) 0); bb.put(hdr + 6, (byte) 0); bb.putInt(hdr + 8, 0); bb.putInt(hdr + 12, 1);
        // entry 1: blk=0, sk=1, ch=0, first=1, cnt=1
        bb.putInt(hdr + ent, 0); bb.putShort(hdr + ent + 4, (short) 1); bb.put(hdr + ent + 6, (byte) 0); bb.putInt(hdr + ent + 8, 1); bb.putInt(hdr + ent + 12, 1);
        // box 0: (0,0,0)..(64,32,64); box 1: (0,0,0)..(64,48,64)
        bb.putShort(poolOff + 6, (short) 64); bb.putShort(poolOff + 8, (short) 32); bb.putShort(poolOff + 10, (short) 64);
        bb.putShort(poolOff + box + 6, (short) 64); bb.putShort(poolOff + box + 8, (short) 48); bb.putShort(poolOff + box + 10, (short) 64);
        var crc = new java.util.zip.CRC32();
        crc.update(buf, 0, crcOff);
        bb.putInt(crcOff, (int) crc.getValue());
        var reader = com.marrow.hostcore.Msh2ShapeReader.parse(buf);

        var key = net.minecraft.resources.ResourceKey.create(
            net.minecraft.core.registries.Registries.BLOCK,
            net.minecraft.resources.Identifier.fromNamespaceAndPath("i1590", "snowy_wall"));
        MarrowBlock mb = MarrowBlock.create(
            0, 0, false, false, false, false, List.of(pNorth, pLayers),
            net.minecraft.world.level.block.state.BlockBehaviour.Properties.of().setId(key),
            false, null, null, reader, null);
        var northProp = (net.minecraft.world.level.block.state.properties.BooleanProperty) mb.getStateDefinition().getProperty("north");
        var layersProp = (net.minecraft.world.level.block.state.properties.IntegerProperty) mb.getStateDefinition().getProperty("layers");
        for (int l = 1; l <= 8; l++) {
            var s0 = mb.defaultBlockState().setValue(northProp, false).setValue(layersProp, l);
            var s1 = mb.defaultBlockState().setValue(northProp, true).setValue(layersProp, l);
            check(mb.shapeStateKeyFor(s0) == 0 && mb.shapeStateKeyFor(s1) == 1, "i1590: masked key for layers=" + l);
            if (l > 1) {
                check(mb.stateKeyFor(s0) != 0, "i1590: unmasked stateKeyFor keeps layers=" + l);
            }
            double h0 = s0.getShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, net.minecraft.core.BlockPos.ZERO)
                .max(net.minecraft.core.Direction.Axis.Y);
            double h1 = s1.getShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, net.minecraft.core.BlockPos.ZERO)
                .max(net.minecraft.core.Direction.Axis.Y);
            check(Math.abs(h0 - 0.5) < 1e-6 && Math.abs(h1 - 0.75) < 1e-6, "i1590: shape ignores layers=" + l);
        }
    }

    private static void testSizedShulkerBoxBootstrap() {
        check(McntDefs.blockBaseParamValid(McntDefs.BLOCK_BASE_SHULKER_BOX, 0, 0)
            && McntDefs.blockBaseParamValid(McntDefs.BLOCK_BASE_SHULKER_BOX, 1 << 1, 0)
            && McntDefs.blockBaseParamValid(McntDefs.BLOCK_BASE_SHULKER_BOX, 6 << 1, 0)
            && !McntDefs.blockBaseParamValid(McntDefs.BLOCK_BASE_SHULKER_BOX, 7 << 1, 0)
            && !McntDefs.blockBaseParamValid(McntDefs.BLOCK_BASE_SHULKER_BOX, 1, 0), "i1565: param validation");
        check(new McntDefs.BlockBase(McntDefs.BLOCK_BASE_SHULKER_BOX, 0, "", 5 << 1).containerSlots() == 45,
            "i1565: 5 rows -> 45 slots");
        check(new McntDefs.BlockBase(McntDefs.BLOCK_BASE_SHULKER_BOX, 0, "", 0).containerSlots() == 27,
            "i1565: 0 param -> 27 slots");

        var id5 = net.minecraft.resources.Identifier.fromNamespaceAndPath("i1565", "enderite_shulker");
        var key5 = net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.BLOCK, id5);
        var blk5 = new MarrowBlockBases.MarrowShulkerBoxBlock(
            10, id5, 45, false,
            net.minecraft.world.level.block.state.BlockBehaviour.Properties.of().setId(key5), null);
        check(blk5.containerSlots() == 45, "i1565: blk5 slots 45");
        var st5 = blk5.defaultBlockState();
        check(Mc264LargeContainers.isSizedShulkerBoxState(st5), "i1565: isSizedShulkerBoxState");
        var be = blk5.newBlockEntity(net.minecraft.core.BlockPos.ZERO, st5);
        check(be instanceof Mc264LargeContainers.MarrowShulkerBoxBlockEntity, "i1565: newBlockEntity returns MarrowShulkerBoxBlockEntity");
        var sbe = (Mc264LargeContainers.MarrowShulkerBoxBlockEntity) be;
        check(sbe.getContainerSize() == 45, "i1565: getContainerSize 45");
        int[] faceSlots = sbe.getSlotsForFace(net.minecraft.core.Direction.UP);
        check(faceSlots.length == 45 && faceSlots[0] == 0 && faceSlots[44] == 44, "i1565: getSlotsForFace 0..44");

        // Anti-nesting: vanilla shulker box rejected, diamond accepted.
        var diamond = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 3);
        var nested = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SHULKER_BOX);
        check(sbe.canPlaceItem(44, diamond) && sbe.canPlaceItemThroughFace(44, diamond, net.minecraft.core.Direction.UP),
            "i1565: diamond allowed");
        check(!sbe.canPlaceItem(0, nested) && !sbe.canPlaceItemThroughFace(0, nested, net.minecraft.core.Direction.UP),
            "i1565: shulker box rejected from nesting");

        // ItemContainerContents round-trip (including slot 44 and upgrade from smaller 27-slot box).
        sbe.setItem(44, diamond.copy());
        var comps = sbe.collectComponents();
        var contents = comps.get(net.minecraft.core.component.DataComponents.CONTAINER);
        var out45 = net.minecraft.core.NonNullList.withSize(45, net.minecraft.world.item.ItemStack.EMPTY);
        if (contents != null) contents.copyInto(out45);
        check(contents != null && out45.get(44).getCount() == 3, "i1565: collectComponents keeps slot 44");

        var sbe2 = new Mc264LargeContainers.MarrowShulkerBoxBlockEntity(net.minecraft.core.BlockPos.ZERO, st5);
        sbe2.applyComponentsFromItemStack(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SHULKER_BOX));
        var small = net.minecraft.core.NonNullList.withSize(27, net.minecraft.world.item.ItemStack.EMPTY);
        small.set(26, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.EMERALD, 5));
        var upgradedStack = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SHULKER_BOX);
        upgradedStack.set(net.minecraft.core.component.DataComponents.CONTAINER,
            net.minecraft.world.item.component.ItemContainerContents.fromItems(small));
        sbe2.applyComponentsFromItemStack(upgradedStack);
        check(sbe2.getContainerSize() == 45 && sbe2.getItem(26).getCount() == 5 && sbe2.getItem(44).isEmpty(),
            "i1565: smithing upgrade from 27-slot preserves slot 26 and keeps 45 slots");

        // ShulkerBoxSlot anti-nesting check.
        var slot = new net.minecraft.world.inventory.ShulkerBoxSlot(sbe, 0, 8, 18);
        check(!slot.mayPlace(nested) && slot.mayPlace(diamond), "i1565: ShulkerBoxSlot blocks nesting");
        check(!Mc264LargeContainers.canFitInShulkerBox(nested) && Mc264LargeContainers.canFitInShulkerBox(diamond),
            "i1565: canFitInShulkerBox");

        // Default 3-row shulker box is NOT a sized shulker box.
        var id3 = net.minecraft.resources.Identifier.fromNamespaceAndPath("i1565", "plain_shulker");
        var key3 = net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.BLOCK, id3);
        var blk3 = new MarrowBlockBases.MarrowShulkerBoxBlock(
            11, id3, 27, false,
            net.minecraft.world.level.block.state.BlockBehaviour.Properties.of().setId(key3), null);
        check(!Mc264LargeContainers.isSizedShulkerBoxState(blk3.defaultBlockState()), "i1565: 3-row stays vanilla");
    }

    private static void testFenceShapeBootstrap() {
        var fs = new McntDefs.FenceShape(3, 16, 2, 15, 24);
        check(fs.isValid() && !fs.isDefault() && fs.equals(McntDefs.FenceShape.unpack(fs.pack())), "i1560: pack/unpack");
        check(!McntDefs.isValidPackedFenceShape(0L)
            && !McntDefs.isValidPackedFenceShape(1L << 26)
            && !McntDefs.isValidPackedFenceShape(17L)
            && !McntDefs.isValidPackedFenceShape(33L << 20), "i1560: invalid packed rejected");

        var fenceKey = net.minecraft.resources.ResourceKey.create(
            net.minecraft.core.registries.Registries.BLOCK,
            net.minecraft.resources.Identifier.fromNamespaceAndPath("i1560", "whistlecane_fence"));
        var fence = new MarrowBlockBases.MarrowFenceBlock(
            0, net.minecraft.world.level.block.state.BlockBehaviour.Properties.of().setId(fenceKey), null, fs);
        var fPost = fence.defaultBlockState();
        var fShape = fPost.getShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, net.minecraft.core.BlockPos.ZERO);
        var fCol = fPost.getCollisionShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, net.minecraft.core.BlockPos.ZERO);
        var fOcc = fence.getOcclusionShape(fPost);
        // 3px centered post: [6.5/16, 9.5/16].
        check(Math.abs(fShape.min(net.minecraft.core.Direction.Axis.X) - 6.5 / 16.0) < 1e-6
            && Math.abs(fShape.max(net.minecraft.core.Direction.Axis.X) - 9.5 / 16.0) < 1e-6
            && Math.abs(fShape.max(net.minecraft.core.Direction.Axis.Y) - 1.0) < 1e-6, "i1560: fence 3px post outline");
        check(Math.abs(fCol.min(net.minecraft.core.Direction.Axis.X) - 6.5 / 16.0) < 1e-6
            && Math.abs(fCol.max(net.minecraft.core.Direction.Axis.Y) - 1.5) < 1e-6, "i1560: fence 3px post col 24px");
        check(Math.abs(fOcc.min(net.minecraft.core.Direction.Axis.X) - 6.5 / 16.0) < 1e-6, "i1560: fence 3px post occ");
        var fNorth = fPost.setValue(net.minecraft.world.level.block.FenceBlock.NORTH, true);
        var fnShape = fNorth.getShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, net.minecraft.core.BlockPos.ZERO);
        check(Math.abs(fnShape.min(net.minecraft.core.Direction.Axis.Z)) < 1e-6, "i1560: fence north rail reaches z=0");

        // Wall with 6px post, 4px rail, 12px LOW height, 32px collision height (0 = default post_height 16).
        var ws = new McntDefs.FenceShape(6, 0, 4, 12, 32);
        var wallKey = net.minecraft.resources.ResourceKey.create(
            net.minecraft.core.registries.Registries.BLOCK,
            net.minecraft.resources.Identifier.fromNamespaceAndPath("i1560", "thin_wall"));
        var wall = new MarrowBlockBases.MarrowWallBlock(
            1, net.minecraft.world.level.block.state.BlockBehaviour.Properties.of().setId(wallKey), null, ws);
        var wPost = wall.defaultBlockState();
        var wShape = wPost.getShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, net.minecraft.core.BlockPos.ZERO);
        var wCol = wPost.getCollisionShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, net.minecraft.core.BlockPos.ZERO);
        check(Math.abs(wShape.min(net.minecraft.core.Direction.Axis.X) - 5.0 / 16.0) < 1e-6
            && Math.abs(wShape.max(net.minecraft.core.Direction.Axis.X) - 11.0 / 16.0) < 1e-6
            && Math.abs(wShape.max(net.minecraft.core.Direction.Axis.Y) - 1.0) < 1e-6, "i1560: wall 6px post");
        check(Math.abs(wCol.max(net.minecraft.core.Direction.Axis.Y) - 2.0) < 1e-6, "i1560: wall 32px col");
        var wLow = wPost.setValue(net.minecraft.world.level.block.WallBlock.UP, false)
            .setValue(net.minecraft.world.level.block.WallBlock.NORTH, net.minecraft.world.level.block.state.properties.WallSide.LOW);
        var wlShape = wLow.getShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, net.minecraft.core.BlockPos.ZERO);
        check(Math.abs(wlShape.max(net.minecraft.core.Direction.Axis.Y) - 12.0 / 16.0) < 1e-6
            && Math.abs(wlShape.min(net.minecraft.core.Direction.Axis.X) - 6.0 / 16.0) < 1e-6, "i1560: wall LOW 4x12");

        // Pane with 4px post/rail (0 = default height 16, col 16).
        var ps = new McntDefs.FenceShape(4, 0, 4, 0, 0);
        var paneKey = net.minecraft.resources.ResourceKey.create(
            net.minecraft.core.registries.Registries.BLOCK,
            net.minecraft.resources.Identifier.fromNamespaceAndPath("i1560", "thick_pane"));
        var pane = new MarrowBlockBases.MarrowPaneBlock(
            2, net.minecraft.world.level.block.state.BlockBehaviour.Properties.of().setId(paneKey), null, ps);
        var pShape = pane.defaultBlockState().getShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, net.minecraft.core.BlockPos.ZERO);
        check(Math.abs(pShape.min(net.minecraft.core.Direction.Axis.X) - 6.0 / 16.0) < 1e-6
            && Math.abs(pShape.max(net.minecraft.core.Direction.Axis.X) - 10.0 / 16.0) < 1e-6
            && Math.abs(pShape.max(net.minecraft.core.Direction.Axis.Y) - 1.0) < 1e-6, "i1560: pane 4px");
    }

    private static void testToolChangesBootstrap() {
        var diag = new com.marrow.hostcore.HostDiagRing(32, 0L);
        var defs = new com.marrow.hostcore.McntExtDir.ToolChangeDef[] {
            // Pillar -> pillar preserves axis=X via Block.withPropertiesOf.
            new com.marrow.hostcore.McntExtDir.ToolChangeDef(
                Xxh64.hash("minecraft:quartz_pillar"), "minecraft:quartz_pillar",
                com.marrow.hostcore.McntExtDir.TOOL_CHANGE_AXE, "minecraft:purpur_pillar"),
            // Non-pillar -> non-pillar works without throwing.
            new com.marrow.hostcore.McntExtDir.ToolChangeDef(
                Xxh64.hash("minecraft:stone"), "minecraft:stone",
                com.marrow.hostcore.McntExtDir.TOOL_CHANGE_SHOVEL, "minecraft:cobblestone"),
            new com.marrow.hostcore.McntExtDir.ToolChangeDef(
                Xxh64.hash("minecraft:stone"), "minecraft:stone",
                com.marrow.hostcore.McntExtDir.TOOL_CHANGE_HOE, "minecraft:gravel"),
            // Unresolved target warns once and is skipped.
            new com.marrow.hostcore.McntExtDir.ToolChangeDef(
                Xxh64.hash("minecraft:sand"), "minecraft:sand",
                com.marrow.hostcore.McntExtDir.TOOL_CHANGE_AXE, "missing:nope"),
        };
        Mc264ToolChanges.reset();
        try {
            check(!Mc264ToolChanges.isActive(), "i1557: starts inactive");
            check(Mc264ToolChanges.apply(defs, diag) == 3 && Mc264ToolChanges.isActive(), "i1557: applied 3");
            check(Mc264ToolChanges.apply(defs, diag) == 3, "i1557: re-apply 3");
            long warns = diag.snapshot().stream().filter(d -> d.toString().contains("MBTC_BLOCK")).count();
            check(warns == 1L, "i1557: missing block warned once, got " + warns);

            var srcX = net.minecraft.world.level.block.Blocks.QUARTZ_PILLAR.defaultBlockState()
                .setValue(net.minecraft.world.level.block.RotatedPillarBlock.AXIS, net.minecraft.core.Direction.Axis.X);
            var outX = Mc264ToolChanges.resolveTargetState(com.marrow.hostcore.McntExtDir.TOOL_CHANGE_AXE, srcX);
            check(outX != null && outX.is(net.minecraft.world.level.block.Blocks.PURPUR_PILLAR)
                && outX.getValue(net.minecraft.world.level.block.RotatedPillarBlock.AXIS) == net.minecraft.core.Direction.Axis.X,
                "i1557: axe preserves AXIS=X");
            var outSh = Mc264ToolChanges.resolveTargetState(
                com.marrow.hostcore.McntExtDir.TOOL_CHANGE_SHOVEL,
                net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
            check(outSh != null && outSh.is(net.minecraft.world.level.block.Blocks.COBBLESTONE), "i1557: shovel stone->cobble");
            var outHoe = Mc264ToolChanges.resolveTargetState(
                com.marrow.hostcore.McntExtDir.TOOL_CHANGE_HOE,
                net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
            check(outHoe != null && outHoe.is(net.minecraft.world.level.block.Blocks.GRAVEL), "i1557: hoe stone->gravel");

            // Check transformer metadata matches vanilla 26.4.1 BlockTransformers.
            var axeT = Mc264ToolChanges.extraTransformerFor(com.marrow.hostcore.McntExtDir.TOOL_CHANGE_AXE).transforms().get(0);
            var shT = Mc264ToolChanges.extraTransformerFor(com.marrow.hostcore.McntExtDir.TOOL_CHANGE_SHOVEL).transforms().get(0);
            var hoeT = Mc264ToolChanges.extraTransformerFor(com.marrow.hostcore.McntExtDir.TOOL_CHANGE_HOE).transforms().get(0);
            check(axeT.sound().orElse(null) == net.minecraft.sounds.SoundEvents.AXE_STRIP
                && axeT.disallowedFaces().isEmpty() && axeT.itemDamagePerUse() == 1, "i1557: axe metadata");
            check(shT.sound().orElse(null) == net.minecraft.sounds.SoundEvents.SHOVEL_FLATTEN
                && shT.disallowedFaces().equals(List.of(net.minecraft.core.Direction.DOWN))
                && shT.itemDamagePerUse() == 1, "i1557: shovel metadata");
            check(hoeT.sound().orElse(null) == net.minecraft.sounds.SoundEvents.HOE_TILL
                && hoeT.disallowedFaces().equals(List.of(net.minecraft.core.Direction.DOWN))
                && hoeT.itemDamagePerUse() == 1, "i1557: hoe metadata");

            // Remote-vanilla suppression, restore, and revert.
            check(Mc264ToolChanges.suppressForRemoteVanilla() && !Mc264ToolChanges.isActive(), "i1557: suppress");
            check(Mc264ToolChanges.apply(defs, diag) == 0, "i1557: apply skipped while suppressed");
            check(Mc264ToolChanges.clearRemoteVanillaSuppression(defs, diag) == 3, "i1557: restore");
            check(Mc264ToolChanges.revertToVanilla() == 3 && !Mc264ToolChanges.isActive(), "i1557: revert");
        } finally {
            Mc264ToolChanges.reset();
        }
    }

    private static void testBeaconEffectsBootstrap() {
        var bbe = net.minecraft.world.level.block.entity.BeaconBlockEntity.BEACON_EFFECTS;
        check(bbe.size() == 4, "i1428: vanilla BEACON_EFFECTS has 4 tiers");
        check(net.minecraft.core.registries.BuiltInRegistries.MOB_EFFECT.size() >= 41,
            "i1428: 26.4.1 MOB_EFFECT has >= 41 entries");
        java.util.HashSet<net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect>> vanillaSet = new java.util.HashSet<>();
        for (var tier : bbe) {
            for (var h : tier) {
                vanillaSet.add(h);
                var key = h.unwrapKey().orElseThrow().identifier().toString();
                check(com.marrow.hostcore.McntExtDir.isVanillaBeaconEffectId(key),
                    "i1428: vanilla beacon effect recognized: " + key);
            }
        }
        check(vanillaSet.size() == 6, "i1428: exactly 6 vanilla beacon effects");

        var diag = new com.marrow.hostcore.HostDiagRing(32, 0L);
        var nv = net.minecraft.world.effect.MobEffects.NIGHT_VISION;
        var fr = net.minecraft.world.effect.MobEffects.FIRE_RESISTANCE;
        var sf = net.minecraft.world.effect.MobEffects.SLOW_FALLING;
        var ab = net.minecraft.world.effect.MobEffects.ABSORPTION;
        var lk = net.minecraft.world.effect.MobEffects.LUCK;
        var gl = net.minecraft.world.effect.MobEffects.GLOWING;
        var wb = net.minecraft.world.effect.MobEffects.WATER_BREATHING;
        var sp = net.minecraft.world.effect.MobEffects.SPEED;

        var defs = new com.marrow.hostcore.McntExtDir.BeaconEffectDef[] {
            new com.marrow.hostcore.McntExtDir.BeaconEffectDef(Xxh64.hash("minecraft:night_vision"), "minecraft:night_vision", 1),
            new com.marrow.hostcore.McntExtDir.BeaconEffectDef(Xxh64.hash("minecraft:water_breathing"), "minecraft:water_breathing", 1),
            new com.marrow.hostcore.McntExtDir.BeaconEffectDef(Xxh64.hash("minecraft:fire_resistance"), "minecraft:fire_resistance", 2),
            new com.marrow.hostcore.McntExtDir.BeaconEffectDef(Xxh64.hash("minecraft:slow_falling"), "minecraft:slow_falling", 3),
            new com.marrow.hostcore.McntExtDir.BeaconEffectDef(Xxh64.hash("minecraft:luck"), "minecraft:luck", 4),
            new com.marrow.hostcore.McntExtDir.BeaconEffectDef(Xxh64.hash("minecraft:absorption"), "minecraft:absorption", 4),
            new com.marrow.hostcore.McntExtDir.BeaconEffectDef(Xxh64.hash("minecraft:glowing"), "minecraft:glowing", 4),
            new com.marrow.hostcore.McntExtDir.BeaconEffectDef(Xxh64.hash("missing:nope"), "missing:nope", 1),
            new com.marrow.hostcore.McntExtDir.BeaconEffectDef(Xxh64.hash("minecraft:speed"), "minecraft:speed", 1),
        };
        Mc264BeaconEffects.reset();
        try {
            // Vanilla-only before apply drops night_vision.
            check(!Mc264BeaconEffects.isValidEffect(vanillaSet, nv), "i1428: nv rejected before apply");
            check(Mc264BeaconEffects.filterLoadedEffect(java.util.Optional.of(nv), vanillaSet::contains).isEmpty(),
                "i1428: loadEffect drops nv before apply");
            check(Mc264BeaconEffects.filterRequiredLevels(Integer.MAX_VALUE, nv) == Integer.MAX_VALUE,
                "i1428: req level MAX before apply");

            int applied = Mc264BeaconEffects.apply(defs, diag);
            check(applied == 7 && Mc264BeaconEffects.isActive(), "i1428: applied 7 (skipped missing + speed)");
            // Re-apply does not duplicate MBEF_EFFECT warning.
            check(Mc264BeaconEffects.apply(defs, diag) == 7, "i1428: re-apply 7");
            long warnCount = diag.snapshot().stream().filter(d -> d.toString().contains("MBEF_EFFECT")).count();
            check(warnCount == 1L, "i1428: missing effect warned once, got " + warnCount);

            check(Mc264BeaconEffects.isValidEffect(vanillaSet, sp), "i1428: vanilla speed valid");
            check(Mc264BeaconEffects.isValidEffect(vanillaSet, nv), "i1428: nv valid");
            check(Mc264BeaconEffects.isValidEffect(vanillaSet, ab), "i1428: ab valid");
            check(!Mc264BeaconEffects.isValidEffect(vanillaSet, net.minecraft.world.effect.MobEffects.POISON),
                "i1428: unadded poison rejected");
            check(Mc264BeaconEffects.filterLoadedEffect(java.util.Optional.of(nv), vanillaSet::contains).isPresent(),
                "i1428: loadEffect keeps nv");
            check(Mc264BeaconEffects.filterLoadedEffect(
                java.util.Optional.of(net.minecraft.world.effect.MobEffects.POISON), vanillaSet::contains).isEmpty(),
                "i1428: loadEffect drops poison");
            check(Mc264BeaconEffects.filterRequiredLevels(Integer.MAX_VALUE, nv) == 1, "i1428: nv lvl 1");
            check(Mc264BeaconEffects.filterRequiredLevels(Integer.MAX_VALUE, fr) == 2, "i1428: fr lvl 2");
            check(Mc264BeaconEffects.filterRequiredLevels(Integer.MAX_VALUE, sf) == 3, "i1428: sf lvl 3");
            check(Mc264BeaconEffects.filterRequiredLevels(Integer.MAX_VALUE, ab) == 4, "i1428: ab lvl 4");
            check(Mc264BeaconEffects.filterRequiredLevels(1, sp) == 1, "i1428: vanilla speed stays lvl 1");

            // redirectBeaconListGet returns merged immutable tier sorted by effectId after vanilla.
            List<?> t0 = (List<?>) Mc264BeaconEffects.redirectBeaconListGet(bbe, 0);
            check(t0.size() == 4 && t0.get(2).equals(nv) && t0.get(3).equals(wb), "i1428: tier 0 order");
            List<?> t3 = (List<?>) Mc264BeaconEffects.redirectBeaconListGet(bbe, 3);
            check(t3.size() == 4 && t3.get(1).equals(ab) && t3.get(2).equals(gl) && t3.get(3).equals(lk),
                "i1428: tier 3 sorted after regeneration");
            // Non-BEACON_EFFECTS list is passed straight through.
            check(Mc264BeaconEffects.redirectBeaconListGet(t3, 1).equals(ab), "i1428: inner List.get passthrough");

            // layoutButtons repositions tier 0 (4 buttons) and secondary (4 + 1 upgrade = 5 buttons -> 2 rows).
            int total = 4 + 3 + 2 + 5 + 2; // +2 confirm/cancel
            java.util.ArrayList<net.minecraft.client.gui.components.AbstractWidget> widgets = new java.util.ArrayList<>();
            for (int i = 0; i < total; i++) {
                widgets.add(new net.minecraft.client.gui.components.AbstractWidget(
                    0, 0, 22, 22, net.minecraft.network.chat.Component.empty()) {
                    @Override protected void extractWidgetRenderState(
                        net.minecraft.client.gui.GuiGraphicsExtractor g) {}
                    @Override protected void updateWidgetNarration(
                        net.minecraft.client.gui.narration.NarrationElementOutput n) {}
                });
            }
            Mc264BeaconEffectsClient.layoutButtons(widgets, 100, 50);
            check(widgets.get(0).getX() == 122 && widgets.get(3).getX() == 191 && widgets.get(0).getY() == 72,
                "i1428: tier 0 (4 btns) compacted to 22..112");
            // Tier 1 (3 btns) untouched (kept at 0,0).
            check(widgets.get(4).getX() == 0 && widgets.get(4).getY() == 0, "i1428: tier 1 (3 btns) untouched");
            // Secondary starts at index 4+3+2 = 9 (5 btns -> 4 on y=47, 1 on y=72).
            check(widgets.get(9).getY() == 97 && widgets.get(12).getY() == 97 && widgets.get(13).getY() == 122,
                "i1428: secondary 5th btn wrapped to row 2 (y=72)");
            // Confirm/cancel untouched.
            check(widgets.get(14).getX() == 0 && widgets.get(15).getX() == 0, "i1428: confirm/cancel untouched");

            // Remote-vanilla suppression and restore.
            check(Mc264BeaconEffects.suppressForRemoteVanilla(), "i1428: suppress reverts active");
            check(!Mc264BeaconEffects.isActive() && Mc264BeaconEffects.isSuppressedForRemoteVanilla(), "i1428: suppressed");
            check(Mc264BeaconEffects.apply(defs, diag) == 0, "i1428: apply skipped while suppressed");
            check(Mc264BeaconEffects.clearRemoteVanillaSuppression(defs, diag) == 7
                && Mc264BeaconEffects.isActive(), "i1428: restore after disconnect");

            // revertToVanilla restores exact vanilla lists and drops extra effects.
            check(Mc264BeaconEffects.revertToVanilla() == 7 && !Mc264BeaconEffects.isActive(), "i1428: revert");
            check(Mc264BeaconEffects.redirectBeaconListGet(bbe, 0) == bbe.get(0), "i1428: exact vanilla tier 0");
            check(!Mc264BeaconEffects.isValidEffect(vanillaSet, nv), "i1428: nv dropped after revert");
        } finally {
            Mc264BeaconEffects.reset();
        }
    }

    private static void testItemMarksBootstrap() throws Exception {
        Mc264HostAssets.reset();
        Mc264ItemMarks.resetAll();
        var itemReg = net.minecraft.core.registries.BuiltInRegistries.ITEM;
        try {
            // Generation invalidation hooks.
            long spGen0 = Mc264HudPhases.spriteIndexGeneration();
            Mc264HudPhases.markSpriteIndexDirty();
            check(Mc264HudPhases.spriteIndexGeneration() == spGen0 + 1 && Mc264ItemMarks.isSnapshotDirty(),
                "markSpriteIndexDirty bumps generation and dirties item marks");
            long tagGen0 = Mc264CollisionPolicy.tagGeneration();
            Mc264CollisionPolicy.onTagsUpdated();
            check(Mc264CollisionPolicy.tagGeneration() == tagGen0 + 1, "onTagsUpdated bumps tagGeneration");

            // Build a real sprite index containing a Ui.sprite_require texture (64x64 experience_orb.png).
            byte[] orbPng;
            try (InputStream is = Mc264PillarHPr3Test.class.getClassLoader()
                    .getResourceAsStream("assets/minecraft/textures/entity/experience/experience_orb.png")) {
                check(is != null, "orb png loaded for item marks");
                orbPng = is.readAllBytes();
            }
            String orbStr = "minecraft:textures/entity/experience/experience_orb.png";
            Identifier orbId = Identifier.parse(orbStr);
            long kOrb = Xxh64.hash(orbStr);
            long kMissing = Xxh64.hash("minecraft:textures/gui/sprites/marrow_test/missing.png");
            HashMap<Identifier, net.minecraft.server.packs.resources.Resource> files = new HashMap<>();
            files.put(orbId, new net.minecraft.server.packs.resources.Resource(
                stubPack("vanilla"), () -> new java.io.ByteArrayInputStream(orbPng)));
            var rm = mapResourceManager(files);
            check(Mc264HostAssets.requireSprite(rm, orbStr, 0, false) != null, "requireSprite orb for item marks");
            Map<Long, Mc264HudPhases.SpriteRef> spriteIdx = Mc264HudPhases.buildSpriteIndex(rm, null);
            check(spriteIdx.containsKey(kOrb), "spriteIdx includes required orb");

            // Item resolver over real BuiltInRegistries.ITEM.
            HashMap<Long, net.minecraft.world.item.Item> itemsByHash = new HashMap<>();
            for (var it : itemReg) {
                Identifier id = itemReg.getKey(it);
                if (id != null) itemsByHash.put(Xxh64.hash(id.toString()), it);
            }
            long hChest = Xxh64.hash("minecraft:diamond_chestplate");
            long hAir = Xxh64.hash("minecraft:air");
            long hUnknown = Xxh64.hash("marrow_test:does_not_exist");
            long hTag = Xxh64.hash("marrow_test:marked_armor");
            long hEnch = Xxh64.hash("minecraft:enchantments");
            long hFood = Xxh64.hash("minecraft:food");
            long hName = Xxh64.hash("minecraft:custom_name");
            long hDamage = Xxh64.hash("minecraft:damage");
            long hLore = Xxh64.hash("minecraft:lore");
            long hBadComp = Xxh64.hash("marrow_test:no_such_component");

            int fTag = com.marrow.hostcore.ClientMediaCodec.ITEM_MARK_FLAG_TARGET_TAG;
            int fNonDef = com.marrow.hostcore.ClientMediaCodec.ITEM_MARK_FLAG_COMPONENT_NON_DEFAULT;

            // Skipped rules: zero alpha, missing sprite, unknown item, air, unbound tag, unknown component.
            Mc264ItemMarks.RawMark[] skipRaw = new Mc264ItemMarks.RawMark[] {
                new Mc264ItemMarks.RawMark(hChest, 0L, kOrb, (short) 0, (short) 0, 4, 4, 0x11223300, 0),
                new Mc264ItemMarks.RawMark(hChest, 0L, kMissing, (short) 0, (short) 0, 4, 4, -1, 0),
                new Mc264ItemMarks.RawMark(hUnknown, 0L, kOrb, (short) 0, (short) 0, 4, 4, -1, 0),
                new Mc264ItemMarks.RawMark(hAir, 0L, kOrb, (short) 0, (short) 0, 4, 4, -1, 0),
                new Mc264ItemMarks.RawMark(hTag, 0L, kOrb, (short) 0, (short) 0, 4, 4, -1, fTag),
                new Mc264ItemMarks.RawMark(hChest, hBadComp, kOrb, (short) 0, (short) 0, 4, 4, -1, 0),
                new Mc264ItemMarks.RawMark(0L, hBadComp, kOrb, (short) 0, (short) 0, 4, 4, -1, 0),
            };
            Mc264ItemMarks.CompiledMark[] skipped = Mc264ItemMarks.compileMarks(
                skipRaw, itemsByHash::get, Mc264CollisionPolicy::resolveItemTag,
                Mc264TooltipBridge::resolveComponentType, spriteIdx::get);
            check(skipped.length == 0, "all unresolved/zero-alpha/missing-sprite rules skipped fail-closed");

            // Bind item tag and verify tag matching + reload refresh.
            var dChest = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_CHESTPLATE);
            var iChest = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_CHESTPLATE);
            var apple = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.APPLE);
            var armorTag = net.minecraft.tags.TagKey.create(
                net.minecraft.core.registries.Registries.ITEM, Identifier.parse("marrow_test:marked_armor"));
            itemReg.prepareTagReload(new net.minecraft.tags.TagLoader.LoadResult<>(
                net.minecraft.core.registries.Registries.ITEM,
                Map.of(armorTag, List.of(dChest.typeHolder())))).apply();
            Mc264CollisionPolicy.onTagsUpdated();

            Mc264ItemMarks.RawMark[] activeRaw = new Mc264ItemMarks.RawMark[] {
                // 0: exact diamond_chestplate with negative offset and RGBA 0x112233CC -> ARGB 0xCC112233
                new Mc264ItemMarks.RawMark(hChest, 0L, kOrb, (short) -2, (short) 11, 5, 6, 0x112233CC, 0),
                // 1: tag marked_armor
                new Mc264ItemMarks.RawMark(hTag, 0L, kOrb, (short) 12, (short) 0, 4, 4, 0xFFFFFFFF, fTag),
                // 2: wildcard + prototype component minecraft:food (has)
                new Mc264ItemMarks.RawMark(0L, hFood, kOrb, (short) 0, (short) 0, 3, 3, 0x00FF00FF, 0),
                // 3: wildcard + minecraft:enchantments (has -> true on default items in 26.4.1)
                new Mc264ItemMarks.RawMark(0L, hEnch, kOrb, (short) 0, (short) 0, 3, 3, 0xFFFFFFFF, 0),
                // 4: wildcard + minecraft:enchantments (non-default -> false on plain, true when enchanted)
                new Mc264ItemMarks.RawMark(0L, hEnch, kOrb, (short) 1, (short) 1, 3, 3, 0xAA00FFFF, fNonDef),
                // 5: wildcard + minecraft:custom_name (has)
                new Mc264ItemMarks.RawMark(0L, hName, kOrb, (short) 0, (short) 0, 3, 3, 0xFFFFFFFF, 0),
                // 6: wildcard + minecraft:damage (non-default)
                new Mc264ItemMarks.RawMark(0L, hDamage, kOrb, (short) 0, (short) 0, 3, 3, 0xFFFFFFFF, fNonDef),
                // 7: wildcard + minecraft:lore (non-default)
                new Mc264ItemMarks.RawMark(0L, hLore, kOrb, (short) 0, (short) 0, 3, 3, 0xFFFFFFFF, fNonDef),
            };
            Mc264ItemMarks.CompiledMark[] compiled = Mc264ItemMarks.compileMarks(
                activeRaw, itemsByHash::get, Mc264CollisionPolicy::resolveItemTag,
                Mc264TooltipBridge::resolveComponentType, spriteIdx::get);
            check(compiled.length == 8, "all 8 valid rules compiled");

            check(Mc264ItemMarks.matches(compiled[0], dChest) && !Mc264ItemMarks.matches(compiled[0], iChest),
                "exact item match");
            check(Mc264ItemMarks.matches(compiled[1], dChest) && !Mc264ItemMarks.matches(compiled[1], iChest),
                "tag match before reload");
            check(Mc264ItemMarks.matches(compiled[2], apple) && !Mc264ItemMarks.matches(compiled[2], dChest),
                "prototype component food matches apple only");
            check(Mc264ItemMarks.matches(compiled[3], dChest),
                "plain chestplate has default ENCHANTMENTS component");
            check(!Mc264ItemMarks.matches(compiled[4], dChest),
                "plain chestplate does not match non-default ENCHANTMENTS");
            check(!Mc264ItemMarks.matches(compiled[3], net.minecraft.world.item.ItemStack.EMPTY),
                "empty stack never matches");

            // Removed ENCHANTMENTS and reset-to-EMPTY ENCHANTMENTS do not match non-default.
            var removedEnch = dChest.copy();
            removedEnch.remove(net.minecraft.core.component.DataComponents.ENCHANTMENTS);
            check(!Mc264ItemMarks.matches(compiled[3], removedEnch)
                    && !Mc264ItemMarks.matches(compiled[4], removedEnch),
                "removed ENCHANTMENTS fails both has and non-default");
            var resetEnch = dChest.copy();
            resetEnch.set(net.minecraft.core.component.DataComponents.ENCHANTMENTS,
                net.minecraft.world.item.enchantment.ItemEnchantments.EMPTY);
            check(!Mc264ItemMarks.matches(compiled[4], resetEnch),
                "ENCHANTMENTS set to EMPTY stays default");

            // Real enchanted chestplate matches non-default ENCHANTMENTS.
            var worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            var prot = worldLookup.lookupOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT)
                .getOrThrow(net.minecraft.world.item.enchantment.Enchantments.PROTECTION);
            var enchChest = dChest.copy();
            enchChest.enchant(prot, 4);
            check(Mc264ItemMarks.matches(compiled[4], enchChest),
                "enchanted chestplate matches non-default ENCHANTMENTS");

            // custom_name, damage (non-default), lore (non-default).
            check(!Mc264ItemMarks.matches(compiled[5], dChest), "unnamed fails custom_name");
            var named = dChest.copy();
            named.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                net.minecraft.network.chat.Component.literal("Aegis"));
            check(Mc264ItemMarks.matches(compiled[5], named), "renamed matches custom_name");

            check(!Mc264ItemMarks.matches(compiled[6], dChest), "undamaged fails non-default damage");
            var damaged = dChest.copy();
            damaged.set(net.minecraft.core.component.DataComponents.DAMAGE, 5);
            check(Mc264ItemMarks.matches(compiled[6], damaged), "damaged matches non-default damage");

            check(!Mc264ItemMarks.matches(compiled[7], dChest), "plain fails non-default lore");
            var lored = dChest.copy();
            lored.set(net.minecraft.core.component.DataComponents.LORE,
                new net.minecraft.world.item.component.ItemLore(
                    List.of(net.minecraft.network.chat.Component.literal("note"))));
            check(Mc264ItemMarks.matches(compiled[7], lored), "lored matches non-default lore");

            // Tag reload switches membership from diamond to iron chestplate.
            itemReg.prepareTagReload(new net.minecraft.tags.TagLoader.LoadResult<>(
                net.minecraft.core.registries.Registries.ITEM,
                Map.of(armorTag, List.of(iChest.typeHolder())))).apply();
            Mc264CollisionPolicy.onTagsUpdated();
            check(!Mc264ItemMarks.matches(compiled[1], dChest) && Mc264ItemMarks.matches(compiled[1], iChest),
                "tag match updates after tag reload");

            // Verify exact blit coordinates, pipeline, texture dims, ARGB conversion, and re-entrancy guard.
            ArrayList<String> calls = new ArrayList<>();
            int[] nested = { -1 };
            Mc264ItemMarks.CompiledMark[] only0 = new Mc264ItemMarks.CompiledMark[] { compiled[0] };
            int drawn = Mc264ItemMarks.drawWithGuard((pipe, tex, x, y, w, h, tw, th, argb) -> {
                check(Mc264ItemMarks.isDrawing(), "isDrawing true inside sink");
                check(pipe == net.minecraft.client.gui.GuiPipeline.TEXTURED, "uses GuiPipeline.TEXTURED");
                calls.add(tex + "@" + x + "," + y + ":" + w + "x" + h + "/" + tw + "x" + th + "#"
                    + Integer.toHexString(argb));
                nested[0] = Mc264ItemMarks.drawWithGuard(
                    (p2, t2, x2, y2, w2, h2, tw2, th2, a2) -> calls.add("RECURSIVE"),
                    dChest, 100, 200, only0);
            }, dChest, 100, 200, only0);
            check(drawn == 1 && nested[0] == 0 && !Mc264ItemMarks.isDrawing(),
                "drawWithGuard draws once, blocks re-entry, and clears guard");
            check(calls.equals(List.of(orbStr + "@98,211:5x6/64x64#cc112233")),
                "exact blit args, got " + calls);

            // Exception inside sink still clears re-entrancy guard.
            boolean threw = false;
            try {
                Mc264ItemMarks.drawWithGuard((pipe, tex, x, y, w, h, tw, th, argb) -> {
                    throw new IllegalStateException("boom");
                }, dChest, 0, 0, only0);
            } catch (IllegalStateException expected) {
                threw = true;
            }
            check(threw && !Mc264ItemMarks.isDrawing(), "drawWithGuard clears guard on throw");

            // #1723: ITEM_MARK_FLAG_BAR_CONTAINER compilation, fullness math, durability precedence, and cache.
            int fBar = com.marrow.hostcore.ClientMediaCodec.ITEM_MARK_FLAG_BAR_CONTAINER;
            long hShulker = Xxh64.hash("minecraft:shulker_box");
            itemsByHash.put(hShulker, net.minecraft.world.item.Items.SHULKER_BOX);
            long hContainer = Xxh64.hash("minecraft:container");
            Mc264ItemMarks.RawMark[] barRaw = new Mc264ItemMarks.RawMark[] {
                new Mc264ItemMarks.RawMark(hShulker, 0L, 27L, (short) 2, (short) 13, 13, 2, 0x44AAFFCC, fBar),
                new Mc264ItemMarks.RawMark(hChest, hContainer, 1L, (short) 2, (short) 13, 13, 2, 0xFF8800FF, fBar),
                new Mc264ItemMarks.RawMark(hShulker, 0L, 27L, (short) 2, (short) 13, 13, 2, 0x44AAFF00, fBar),
                new Mc264ItemMarks.RawMark(hShulker, 0L, 0L, (short) 2, (short) 13, 13, 2, 0x44AAFFFF, fBar),
                new Mc264ItemMarks.RawMark(hShulker, 0L, 257L, (short) 2, (short) 13, 13, 2, 0x44AAFFFF, fBar),
            };
            Mc264ItemMarks.CompiledMark[] barCompiled = Mc264ItemMarks.compileMarks(
                barRaw, itemsByHash::get, Mc264CollisionPolicy::resolveItemTag,
                Mc264TooltipBridge::resolveComponentType, h -> { throw new AssertionError("bar must not resolve sprite"); });
            check(barCompiled.length == 2, "bar rules compile without sprite lookup; zero-alpha/bad-cap skipped");

            ArrayList<String> fills = new ArrayList<>();
            Mc264ItemMarks.MarkDrawSink fillSink = new Mc264ItemMarks.MarkDrawSink() {
                @Override
                public void blit(net.minecraft.client.gui.GuiPipeline p, Identifier t,
                    int x, int y, int w, int h, int tw, int th, int argb) {
                    fills.add("BLIT");
                }
                @Override
                public void fill(net.minecraft.client.gui.GuiPipeline p, int x0, int y0, int x1, int y1, int argb) {
                    check(p == net.minecraft.client.gui.GuiPipeline.DEFAULT, "bar uses GuiPipeline.DEFAULT");
                    fills.add(x0 + "," + y0 + "->" + x1 + "," + y1 + "#" + Integer.toHexString(argb));
                }
            };

            // Empty shulker box draws nothing.
            var emptyBox = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SHULKER_BOX);
            check(Mc264ItemMarks.drawWithGuard(fillSink, emptyBox, 10, 20, barCompiled) == 0 && fills.isEmpty(),
                "empty shulker box draws nothing");

            // 13 full stacks of 64 apples out of 27 slots -> round(13/27 * 13) = 6 px.
            ArrayList<net.minecraft.world.item.ItemStack> slots13 = new ArrayList<>();
            for (int i = 0; i < 13; i++) {
                slots13.add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.APPLE, 64));
            }
            var halfBox = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SHULKER_BOX);
            halfBox.set(net.minecraft.core.component.DataComponents.CONTAINER,
                net.minecraft.world.item.component.ItemContainerContents.fromItems(slots13));
            check(Mc264ItemMarks.drawWithGuard(fillSink, halfBox, 10, 20, barCompiled) == 1, "half shulker draws 1 bar");
            check(fills.equals(List.of("12,33->25,35#ff000000", "12,33->18,34#cc44aaff")),
                "exact 13x2 backing + 6x1 ARGB bar, got " + fills);
            check(Mc264ItemMarks.containerCacheSize() == 1, "container sum cached");

            // 1 apple out of 27 slots -> minimum 1 px bar.
            fills.clear();
            var tinyBox = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SHULKER_BOX);
            tinyBox.set(net.minecraft.core.component.DataComponents.CONTAINER,
                net.minecraft.world.item.component.ItemContainerContents.fromItems(
                    List.of(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.APPLE, 1))));
            check(Mc264ItemMarks.drawWithGuard(fillSink, tinyBox, 0, 0, barCompiled) == 1, "1-item shulker draws 1 bar");
            check(fills.equals(List.of("2,13->15,15#ff000000", "2,13->3,14#cc44aaff")),
                "1-item shulker shows 1 px bar, got " + fills);

            // Damaged chestplate with container: vanilla durability bar wins (skipped).
            fills.clear();
            var pocketChest = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_CHESTPLATE);
            pocketChest.set(net.minecraft.core.component.DataComponents.CONTAINER,
                net.minecraft.world.item.component.ItemContainerContents.fromItems(
                    List.of(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.APPLE, 32))));
            check(Mc264ItemMarks.drawWithGuard(fillSink, pocketChest, 0, 0, barCompiled) == 1,
                "undamaged chestplate with container draws bar");
            check(fills.equals(List.of("2,13->15,15#ff000000", "2,13->9,14#ffff8800")),
                "32/64 of cap 1 -> 7 px bar, got " + fills);
            fills.clear();
            pocketChest.setDamageValue(10);
            check(pocketChest.isBarVisible(), "damaged chestplate has vanilla bar visible");
            check(Mc264ItemMarks.drawWithGuard(fillSink, pocketChest, 0, 0, barCompiled) == 0 && fills.isEmpty(),
                "damaged chestplate skips container bar so vanilla durability bar wins");

            // Cache clears on clearRemote() (disconnect) and resetAll().
            check(Mc264ItemMarks.containerCacheSize() >= 2, "cache populated before clearRemote");
            Mc264ItemMarks.clearRemote();
            check(Mc264ItemMarks.containerCacheSize() == 0, "clearRemote clears container cache");
        } finally {
            itemReg.prepareTagReload(new net.minecraft.tags.TagLoader.LoadResult<>(
                net.minecraft.core.registries.Registries.ITEM, Map.of())).apply();
            Mc264CollisionPolicy.onTagsUpdated();
            Mc264ItemMarks.resetAll();
            Mc264HostAssets.reset();
        }
    }
    private static byte[] fakePngHeader(int w, int h) {
        return new byte[] {
            (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A,
            0, 0, 0, 13, 'I', 'H', 'D', 'R',
            (byte) (w >>> 24), (byte) (w >>> 16), (byte) (w >>> 8), (byte) w,
            (byte) (h >>> 24), (byte) (h >>> 16), (byte) (h >>> 8), (byte) h
        };
    }

    private static net.minecraft.server.packs.PackResources stubPack(String id) {
        var loc = new net.minecraft.server.packs.PackLocationInfo(
            id,
            net.minecraft.network.chat.Component.literal(id),
            net.minecraft.server.packs.repository.PackSource.BUILT_IN,
            Optional.empty());
        return new net.minecraft.server.packs.PackResources() {
            @Override public net.minecraft.server.packs.PackLocationInfo location() { return loc; }
            @Override public net.minecraft.server.packs.resources.IoSupplier<InputStream> getRootResource(String... p) { return null; }
            @Override public net.minecraft.server.packs.resources.IoSupplier<InputStream> getResource(
                net.minecraft.server.packs.PackType t, Identifier rid) { return null; }
            @Override public void listResources(net.minecraft.server.packs.PackType t, String ns, String prefix,
                net.minecraft.server.packs.PackResources.ResourceOutput out) {}
            @Override public Set<String> getNamespaces(net.minecraft.server.packs.PackType t) { return Set.of("minecraft"); }
            @Override public <T> T getMetadataSection(net.minecraft.server.packs.metadata.MetadataSectionType<T> s) { return null; }
            @Override public void close() {}
        };
    }

    private static net.minecraft.server.packs.resources.ResourceManager mapResourceManager(
        Map<Identifier, net.minecraft.server.packs.resources.Resource> entries
    ) {
        return new net.minecraft.server.packs.resources.ResourceManager() {
            @Override public Optional<net.minecraft.server.packs.resources.Resource> getResource(Identifier id) {
                return Optional.ofNullable(entries.get(id));
            }
            @Override public Set<String> getNamespaces() { return Set.of("minecraft"); }
            @Override public List<net.minecraft.server.packs.resources.Resource> getResourceStack(Identifier id) {
                var r = entries.get(id);
                return r != null ? List.of(r) : List.of();
            }
            @Override public Map<Identifier, net.minecraft.server.packs.resources.Resource> listResources(
                String prefix, net.minecraft.server.packs.resources.ResourceManager.Selector sel) {
                HashMap<Identifier, net.minecraft.server.packs.resources.Resource> out = new HashMap<>();
                String p = prefix.endsWith("/") ? prefix : prefix + "/";
                for (var e : entries.entrySet()) {
                    if (e.getKey().getPath().startsWith(p) && sel.isIncluded(e.getKey())) {
                        out.put(e.getKey(), e.getValue());
                    }
                }
                return out;
            }
            @Override public Map<Identifier, List<net.minecraft.server.packs.resources.Resource>> listResourceStacks(
                String prefix, net.minecraft.server.packs.resources.ResourceManager.Selector sel) {
                return Map.of();
            }
            @Override public java.util.stream.Stream<net.minecraft.server.packs.PackResources> listPacks() {
                return java.util.stream.Stream.empty();
            }
        };
    }

    private static int msprFindEntryFlags(byte[] mspr, long keyHash, int[] lenOut) {
        ByteBuffer bb = ByteBuffer.wrap(mspr).order(ByteOrder.LITTLE_ENDIAN);
        int count = bb.getInt(8);
        for (int i = 0; i < count; i++) {
            int eo = 24 + i * 24;
            if (bb.getLong(eo) == keyHash) {
                if (lenOut != null) lenOut[0] = bb.getInt(eo + 12);
                return bb.getInt(eo + 16);
            }
        }
        return -1;
    }

    private static void testSpriteRequireAndReload() throws Exception {
        Mc264HostAssets.reset();
        try {
            byte[] orbPng;
            try (InputStream is = Mc264PillarHPr3Test.class.getClassLoader()
                    .getResourceAsStream("assets/minecraft/textures/entity/experience/experience_orb.png")) {
                check(is != null, "orb png loaded");
                orbPng = is.readAllBytes();
            }
            var vanillaPack = stubPack("vanilla");
            var customPack = stubPack("custom_rp");
            String orbStr = "minecraft:textures/entity/experience/experience_orb.png";
            String orbAsset = "assets/minecraft/textures/entity/experience/experience_orb.png";
            long kOrb = Xxh64.hash(orbStr);
            long kOrbAsset = Xxh64.hash(orbAsset);
            Identifier orbId = Identifier.parse(orbStr);

            HashMap<Identifier, net.minecraft.server.packs.resources.Resource> files = new HashMap<>();
            files.put(orbId, new net.minecraft.server.packs.resources.Resource(
                vanillaPack, () -> new java.io.ByteArrayInputStream(orbPng)));
            files.put(Identifier.parse("minecraft:textures/entity/not_png.png"),
                new net.minecraft.server.packs.resources.Resource(
                    vanillaPack, () -> new java.io.ByteArrayInputStream("not a png at all 1234567890".getBytes(StandardCharsets.US_ASCII))));
            files.put(Identifier.parse("minecraft:textures/entity/too_big.png"),
                new net.minecraft.server.packs.resources.Resource(
                    vanillaPack, () -> new java.io.ByteArrayInputStream(fakePngHeader(4097, 16))));
            files.put(Identifier.parse("minecraft:textures/entity/max_ok.png"),
                new net.minecraft.server.packs.resources.Resource(
                    vanillaPack, () -> new java.io.ByteArrayInputStream(fakePngHeader(4096, 4096))));
            byte[] over4m = new byte[com.marrow.hostcore.HostAssetsCodec.MSPR_MAX_PNG_BYTES + 1];
            System.arraycopy(fakePngHeader(16, 16), 0, over4m, 0, 24);
            files.put(Identifier.parse("minecraft:textures/entity/over_bytes.png"),
                new net.minecraft.server.packs.resources.Resource(
                    vanillaPack, () -> new java.io.ByteArrayInputStream(over4m)));
            files.put(Identifier.parse("minecraft:textures/entity/remote_only.png"),
                new net.minecraft.server.packs.resources.Resource(
                    vanillaPack, () -> new java.io.ByteArrayInputStream(fakePngHeader(16, 16))));
            var rm = mapResourceManager(files);

            // Before sprite_require, orb is absent from both HUD phase index and MSPR (which feeds HUD_2D & Gpu.texture_from_sprite).
            check(!Mc264HudPhases.buildSpriteIndex(rm, null).containsKey(kOrb), "orb absent before require");
            byte[] mspr0 = Mc264HostAssets.buildClientSpritesBundle(null, rm, null, 1, new HashSet<>());
            check(msprFindEntryFlags(mspr0, kOrb, null) == -1, "orb absent from MSPR before require");

            // Invalid, traversal, missing, non-PNG, >4096 dim, >4 MiB, and bad slot all fail closed.
            check(Mc264HostAssets.requireSprite(rm, "minecraft:textures/../a.png", 1, false) == null, "traversal rejected");
            check(Mc264HostAssets.requireSprite(rm, "minecraft:textures/./a.png", 1, false) == null, "dot seg rejected");
            check(Mc264HostAssets.requireSprite(rm, "minecraft:textures//a.png", 1, false) == null, "double slash rejected");
            check(Mc264HostAssets.requireSprite(rm, "minecraft:models/a.png", 1, false) == null, "non-textures rejected");
            check(Mc264HostAssets.requireSprite(rm, "minecraft:textures/a.json", 1, false) == null, "non-png ext rejected");
            check(Mc264HostAssets.requireSprite(rm, "minecraft:textures/entity/missing.png", 1, false) == null, "missing rejected");
            check(Mc264HostAssets.requireSprite(rm, "minecraft:textures/entity/not_png.png", 1, false) == null, "non-png body rejected");
            check(Mc264HostAssets.requireSprite(rm, "minecraft:textures/entity/too_big.png", 1, false) == null, "4097px rejected");
            check(Mc264HostAssets.requireSprite(rm, "minecraft:textures/entity/over_bytes.png", 1, false) == null, ">4MiB rejected");
            check(Mc264HostAssets.requireSprite(rm, orbStr, -1, false) == null, "neg slot rejected");
            check(Mc264HostAssets.requireSprite(rm, orbStr, 1024, false) == null, "slot 1024 rejected");
            check(Mc264HostAssets.requiredSpriteIds().isEmpty(), "rejected calls do not consume cap");

            // Require real 26.4.1 experience_orb.png (64x64) and 4096x4096 boundary.
            var res = Mc264HostAssets.requireSprite(rm, orbStr, 1, false);
            check(res != null && !res.alreadyPublished() && res.png().length == orbPng.length, "orb required");
            check(res.aliases()[0] == kOrb && res.aliases()[1] == kOrbAsset && res.aliases()[2] == 0L, "orb alias hashes");
            check(res.flags() == 0, "vanilla orb has no override flag");
            check(Mc264HostAssets.requireSprite(rm, "minecraft:textures/entity/max_ok.png", 1, false) != null, "4096px accepted");

            var idx1 = Mc264HudPhases.buildSpriteIndex(rm, null);
            var ref1 = idx1.get(kOrb);
            check(ref1 != null && ref1.textureId().equals(orbId) && ref1.width() == 64 && ref1.height() == 64,
                "HUD phase index has 64x64 orb");
            check(ref1.equals(idx1.get(kOrbAsset)), "HUD phase index has assets/ alias");

            HashSet<String> pub1 = new HashSet<>();
            byte[] mspr1 = Mc264HostAssets.buildClientSpritesBundle(null, rm, null, 2, pub1);
            int[] len1 = new int[1];
            check(msprFindEntryFlags(mspr1, kOrb, len1) == 0 && len1[0] == orbPng.length, "MSPR has orb (feeds Gpu.texture_from_sprite)");
            check(msprFindEntryFlags(mspr1, kOrbAsset, len1) == 0 && len1[0] == orbPng.length, "MSPR has orb assets/ alias");
            check(pub1.contains(orbStr), "publishedReq contains orb");

            // Resource-pack reload overrides orb with a 128x128 PNG: both index and MSPR re-resolve with PACK_OVERRIDE.
            byte[] orb128 = fakePngHeader(128, 128);
            files.put(orbId, new net.minecraft.server.packs.resources.Resource(
                customPack, () -> new java.io.ByteArrayInputStream(orb128)));
            var idx2 = Mc264HudPhases.buildSpriteIndex(rm, null);
            var ref2 = idx2.get(kOrb);
            check(ref2 != null && ref2.width() == 128 && ref2.height() == 128, "reload updates orb size to 128x128");
            byte[] mspr2 = Mc264HostAssets.buildClientSpritesBundle(null, rm, null, 3, new HashSet<>());
            int[] len2 = new int[1];
            check(msprFindEntryFlags(mspr2, kOrb, len2) == com.marrow.hostcore.HostAssetsCodec.MSPR_FLAG_PACK_OVERRIDE
                && len2[0] == orb128.length, "reload updates MSPR orb with PACK_OVERRIDE");

            // Remote server-pushed cleanup keeps shared local+remote entry, drops remote-only entry.
            check(Mc264HostAssets.requireSprite(rm, orbStr, 9, true) != null, "remote also requires orb");
            check(Mc264HostAssets.requireSprite(rm, "minecraft:textures/entity/remote_only.png", 9, true) != null, "remote-only required");
            Mc264HostAssets.clearRemoteRequiredSprites();
            check(Mc264HostAssets.requiredSpriteIds().contains(orbStr), "local-shared orb kept on disconnect");
            check(!Mc264HostAssets.requiredSpriteIds().contains("minecraft:textures/entity/remote_only.png"),
                "remote-only dropped on disconnect");

            // Per-slot cleanup via SYNC_OP_CLIENT_MEDIA_CLEAR_SLOT removes slot 1's entries.
            byte[] clrReq = new byte[] { 1, 0, 0, 0 };
            byte[] clrOut = new byte[1];
            check(Mc264ClientVoices.handleSyncCall(null, com.marrow.hostcore.ClientMediaCodec.SYNC_OP_CLIENT_MEDIA_CLEAR_SLOT,
                clrReq, 4, clrOut, 1) == 1 && clrOut[0] == 1, "clear slot 1 ok");
            check(Mc264HostAssets.requiredSpriteIds().isEmpty(), "slot 1 entries cleared");

            // Issue #3417: overlapping catch-all textures/ pass must not reopen already-indexed mod GUI sprites,
            // while still indexing non-standard mod textures and retrying unreadable candidates on later passes.
            {
                byte[] p16 = fakePngHeader(16, 16);
                byte[] p32 = fakePngHeader(32, 32);
                for (String ns : List.of("minecraft", "demo")) {
                    for (int n : new int[] { 1, 16, 128, 512 }) {
                        int[] opens = new int[1];
                        HashMap<Identifier, net.minecraft.server.packs.resources.Resource> sf = new HashMap<>();
                        for (int i = 0; i < n; i++) {
                            Identifier sid = Identifier.tryBuild(ns, "textures/gui/sprites/i" + i + ".png");
                            sf.put(sid, new net.minecraft.server.packs.resources.Resource(
                                customPack, () -> { opens[0]++; return new java.io.ByteArrayInputStream(p16); }));
                        }
                        var sidx = Mc264HudPhases.buildSpriteIndex(mapResourceManager(sf), null);
                        check(opens[0] == n, "i3417: " + ns + " n=" + n + " opens=" + opens[0] + " (expected " + n + ")");
                        for (int i = 0; i < n; i++) {
                            var sr = sidx.get(Xxh64.hash(ns + ":textures/gui/sprites/i" + i + ".png"));
                            check(sr != null && sr.width() == 16 && sr.height() == 16, "i3417: indexed " + ns + " " + i);
                        }
                    }
                }
                // Non-standard mod texture + flaky (first open unreadable, second open valid) fallback + alias precedence.
                int[] flakyOpens = new int[1];
                int[] miscOpens = new int[1];
                HashMap<Identifier, net.minecraft.server.packs.resources.Resource> mf = new HashMap<>();
                Identifier miscId = Identifier.parse("demo:textures/icons.png");
                Identifier flakyId = Identifier.parse("demo:textures/gui/sprites/flaky.png");
                Identifier guiSprite = Identifier.parse("demo:textures/gui/sprites/dup.png");
                Identifier guiSheet = Identifier.parse("demo:textures/gui/dup.png");
                mf.put(miscId, new net.minecraft.server.packs.resources.Resource(
                    customPack, () -> { miscOpens[0]++; return new java.io.ByteArrayInputStream(p32); }));
                mf.put(flakyId, new net.minecraft.server.packs.resources.Resource(
                    customPack, () -> {
                        flakyOpens[0]++;
                        return new java.io.ByteArrayInputStream(flakyOpens[0] == 1 ? new byte[4] : p16);
                    }));
                mf.put(guiSprite, new net.minecraft.server.packs.resources.Resource(
                    customPack, () -> new java.io.ByteArrayInputStream(p16)));
                mf.put(guiSheet, new net.minecraft.server.packs.resources.Resource(
                    customPack, () -> new java.io.ByteArrayInputStream(p32)));
                var midx = Mc264HudPhases.buildSpriteIndex(mapResourceManager(mf), null);
                check(miscOpens[0] == 1 && midx.get(Xxh64.hash("demo:textures/icons.png")).width() == 32,
                    "i3417: catch-all mod texture indexed once");
                check(flakyOpens[0] == 2 && midx.get(Xxh64.hash("demo:textures/gui/sprites/flaky.png")).width() == 16,
                    "i3417: unreadable first pass retried in catch-all");
                check(midx.get(Xxh64.hash("demo:dup")).width() == 16,
                    "i3417: gui/sprites keeps first-winner precedence");
            }

            // Issue #3425: VirtualPackV2 HUD sprite indexing reads only the 24-byte PNG IHDR prefix,
            // skips truncated PNGs, and respects higher-priority slot overrides.
            {
                com.marrow.hostcore.NativeBackend mem = com.marrow.hostcore.NativeBackend.create();
                for (int bodyLen : new int[] { 1024, 16_384, 65_536, 200_000 }) {
                    int n = 16;
                    byte[] payload = new byte[bodyLen];
                    byte[] hdr = fakePngHeader(64, 48);
                    System.arraycopy(hdr, 0, payload, 0, hdr.length);
                    String[] keys = new String[n + 1];
                    for (int i = 0; i < n; i++) keys[i] = "assets/demo/i" + i + ".png";
                    keys[n] = "assets/demo/trunc.png";
                    java.util.Arrays.sort(keys, (a, b) -> Long.compareUnsigned(Xxh64.hash(a), Xxh64.hash(b)));
                    int count = keys.length;
                    byte[] vfs = new byte[count * 32];
                    java.io.ByteArrayOutputStream arenaBuf = new java.io.ByteArrayOutputStream();
                    for (int i = 0; i < count; i++) {
                        String k = keys[i];
                        byte[] kb = k.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        byte[] pb = k.endsWith("trunc.png") ? new byte[12] : payload;
                        com.marrow.hostcore.HostCallCodec.putLe64(vfs, i * 8, Xxh64.hash(k));
                        com.marrow.hostcore.HostCallCodec.putLe32(vfs, 8 * count + 4 * i, arenaBuf.size());
                        com.marrow.hostcore.HostCallCodec.putLe32(vfs, 12 * count + 4 * i, kb.length);
                        arenaBuf.writeBytes(kb);
                        com.marrow.hostcore.HostCallCodec.putLe64(vfs, 16 * count + 8 * i, arenaBuf.size());
                        com.marrow.hostcore.HostCallCodec.putLe32(vfs, 24 * count + 4 * i, pb.length);
                        arenaBuf.writeBytes(pb);
                    }
                    byte[] ab = arenaBuf.toByteArray();
                    OffHeapRegion vfsReg = mem.allocAligned(vfs.length, 64L);
                    vfsReg.putBytes(0L, vfs, 0, vfs.length);
                    OffHeapRegion rawArena = mem.allocAligned(ab.length, 64L);
                    rawArena.putBytes(0L, ab, 0, ab.length);
                    int[] maxRead = new int[1];
                    long[] payloadCopied = new long[1];
                    boolean[] trace = new boolean[1];
                    OffHeapRegion tracedArena = (OffHeapRegion) java.lang.reflect.Proxy.newProxyInstance(
                        Mc264PillarHPr3Test.class.getClassLoader(),
                        new Class<?>[] { OffHeapRegion.class },
                        (p, m, a) -> {
                            if (trace[0] && "getBytes".equals(m.getName())) {
                                int len = ((Integer) a[3]).intValue();
                                if (len > maxRead[0]) maxRead[0] = len;
                                payloadCopied[0] += len;
                            }
                            return m.invoke(rawArena, a);
                        });
                    com.marrow.hostcore.VirtualPackV2 vp = new com.marrow.hostcore.VirtualPackV2(HostAbi.MC_26_4_1);
                    vp.mountSlot(0, vfsReg, tracedArena);
                    // Prime path index before tracing buildSpriteIndex payload reads.
                    check(vp.listPaths(false, "demo", "").size() == count, "i3425: listed all entries");
                    trace[0] = true;
                    var vidx = Mc264HudPhases.buildSpriteIndex(mapResourceManager(new HashMap<>()), vp);
                    trace[0] = false;
                    check(maxRead[0] <= 24, "i3425: max arena read <= 24 (got " + maxRead[0] + " for bodyLen=" + bodyLen + ")");
                    check(payloadCopied[0] == n * 24L + 12L, "i3425: copied=" + payloadCopied[0] + " (expected " + (n * 24L + 12L) + ")");
                    check(!vidx.containsKey(Xxh64.hash("demo:trunc.png")), "i3425: truncated PNG skipped");
                    for (int i = 0; i < n; i++) {
                        var sr = vidx.get(Xxh64.hash("demo:i" + i + ".png"));
                        check(sr != null && sr.width() == 64 && sr.height() == 48, "i3425: dims exact for " + i);
                    }
                    System.out.println("i3425: bodyLen=" + bodyLen + " copied_B=" + payloadCopied[0] + " maxRead_B=" + maxRead[0]);
                }
            }

            // Cap at SPRITE_REQUIRE_MAX (512), deduplicated existing entry still succeeds.
            byte[] tiny = fakePngHeader(4, 4);
            for (int i = 0; i <= com.marrow.hostcore.HostAssetsCodec.SPRITE_REQUIRE_MAX; i++) {
                String p = "minecraft:textures/entity/cap_" + i + ".png";
                files.put(Identifier.parse(p), new net.minecraft.server.packs.resources.Resource(
                    vanillaPack, () -> new java.io.ByteArrayInputStream(tiny)));
            }
            for (int i = 0; i < com.marrow.hostcore.HostAssetsCodec.SPRITE_REQUIRE_MAX; i++) {
                check(Mc264HostAssets.requireSprite(rm, "minecraft:textures/entity/cap_" + i + ".png", 2, false) != null,
                    "cap fill " + i);
            }
            check(Mc264HostAssets.requireSprite(rm, "minecraft:textures/entity/cap_0.png", 3, false) != null,
                "dedup at cap succeeds");
            check(Mc264HostAssets.requireSprite(rm, "minecraft:textures/entity/cap_512.png", 2, false) == null,
                "513th distinct path rejected");
            check(Mc264HostAssets.requiredSpriteIds().size() == com.marrow.hostcore.HostAssetsCodec.SPRITE_REQUIRE_MAX,
                "cap stays 512");
        } finally {
            Mc264HostAssets.reset();
        }
    }

    private static void testRequiredGuiSpriteSingleOpen() {
        Mc264HostAssets.reset();
        try {
            var loc = new net.minecraft.server.packs.PackLocationInfo(
                "t3238", net.minecraft.network.chat.Component.literal("t3238"),
                net.minecraft.server.packs.repository.PackSource.DEFAULT, Optional.empty());
            var pack = new MarrowPackResources(loc, new com.marrow.hostcore.VirtualPackV2(com.marrow.hostcore.HostAbi.MC_26_4_1));
            byte[] okPng = new byte[] {
                (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A,
                0, 0, 0, 13, 'I', 'H', 'D', 'R',
                0, 0, 0, 16, 0, 0, 0, 16, 0
            };
            byte[] bigDimPng = new byte[] {
                (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A,
                0, 0, 0, 13, 'I', 'H', 'D', 'R',
                0, 0, 0x10, 0x01, 0, 0, 0, 16, 0 // 4097x16
            };
            byte[] notPng = new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 };
            byte[] overBytes = new byte[com.marrow.hostcore.HostAssetsCodec.MSPR_MAX_PNG_BYTES + 1];
            System.arraycopy(okPng, 0, overBytes, 0, okPng.length);

            net.minecraft.resources.Identifier guiId = net.minecraft.resources.Identifier.tryBuild("demo", "textures/gui/sprites/icon.png");
            net.minecraft.resources.Identifier badId = net.minecraft.resources.Identifier.tryBuild("demo", "textures/gui/sprites/bad.png");
            net.minecraft.resources.Identifier dimId = net.minecraft.resources.Identifier.tryBuild("demo", "textures/gui/sprites/huge.png");
            net.minecraft.resources.Identifier overId = net.minecraft.resources.Identifier.tryBuild("demo", "textures/gui/sprites/over.png");
            net.minecraft.resources.Identifier missId = net.minecraft.resources.Identifier.tryBuild("demo", "textures/gui/sprites/miss.png");
            net.minecraft.resources.Identifier entId = net.minecraft.resources.Identifier.tryBuild("demo", "textures/entity/orb.png");

            java.util.Map<net.minecraft.resources.Identifier, byte[]> data = new java.util.LinkedHashMap<>();
            data.put(guiId, okPng);
            data.put(badId, okPng);
            data.put(dimId, okPng);
            data.put(overId, okPng);
            data.put(missId, okPng);
            data.put(entId, okPng);
            java.util.Map<net.minecraft.resources.Identifier, Integer> opens = new java.util.HashMap<>();

            java.util.function.Function<net.minecraft.resources.Identifier, net.minecraft.server.packs.resources.Resource> mk = id ->
                new net.minecraft.server.packs.resources.Resource(pack, () -> {
                    opens.merge(id, 1, Integer::sum);
                    return new java.io.ByteArrayInputStream(data.get(id));
                });

            var rm = (net.minecraft.server.packs.resources.ResourceManager) java.lang.reflect.Proxy.newProxyInstance(
                Mc264PillarHPr3Test.class.getClassLoader(),
                new Class<?>[] { net.minecraft.server.packs.resources.ResourceManager.class },
                (p, m, a) -> {
                    if ("getResource".equals(m.getName())) {
                        var id = (net.minecraft.resources.Identifier) a[0];
                        return data.containsKey(id) ? Optional.of(mk.apply(id)) : Optional.empty();
                    }
                    if ("listResources".equals(m.getName())) {
                        if (!"textures/gui/sprites".equals(a[0])) return java.util.Map.of();
                        java.util.Map<net.minecraft.resources.Identifier, net.minecraft.server.packs.resources.Resource> out = new java.util.LinkedHashMap<>();
                        for (var id : data.keySet()) {
                            if (id.getPath().startsWith("textures/gui/sprites/")) out.put(id, mk.apply(id));
                        }
                        return out;
                    }
                    throw new AssertionError("unexpected " + m);
                });

            java.util.Map<net.minecraft.resources.Identifier, byte[]> saved = new java.util.LinkedHashMap<>(data);
            data.clear();
            data.put(guiId, okPng);
            byte[] baseline = Mc264HostAssets.buildClientSpritesBundle(null, rm, null, 1, null);
            check(Mc264HostAssets.requireSprite(rm, guiId.toString(), 0, false) != null, "3238: require guiId");
            opens.clear();
            java.util.Set<String> pub0 = new java.util.HashSet<>();
            byte[] withReq = Mc264HostAssets.buildClientSpritesBundle(null, rm, null, 1, pub0);
            check(java.util.Arrays.equals(baseline, withReq), "3238: bundle byte-identical when guiId required");
            check(opens.getOrDefault(guiId, 0) == 1, "3238: guiId opened once (got " + opens.get(guiId) + ")");
            check(pub0.contains(guiId.toString()), "3238: guiId marked published");

            data.clear();
            data.putAll(saved);
            for (var id : java.util.List.of(badId, dimId, overId, missId, entId)) {
                check(Mc264HostAssets.requireSprite(rm, id.toString(), 0, false) != null, "3238: require " + id);
            }
            data.put(badId, notPng);
            data.put(dimId, bigDimPng);
            data.put(overId, overBytes);
            data.remove(missId);
            opens.clear();
            java.util.Set<String> pub1 = new java.util.HashSet<>();
            Mc264HostAssets.buildClientSpritesBundle(null, rm, null, 2, pub1);
            check(opens.getOrDefault(guiId, 0) == 1, "3238: valid guiId still opened once");
            check(opens.getOrDefault(entId, 0) == 1, "3238: non-GUI required sprite opened once");
            check(pub1.contains(guiId.toString()) && pub1.contains(entId.toString()), "3238: valid sprites published");
            check(!pub1.contains(badId.toString()), "3238: non-PNG not marked published");
            check(!pub1.contains(dimId.toString()), "3238: 4097px PNG not marked published");
            check(!pub1.contains(overId.toString()), "3238: >4MiB PNG not marked published");
            check(!pub1.contains(missId.toString()), "3238: missing PNG not marked published");
        } finally {
            Mc264HostAssets.reset();
        }
    }

    private static void testReadScratchReuseAndBounds() throws Exception {
        Mc264HostAssets.ReadScratch scratch = new Mc264HostAssets.ReadScratch();
        // Empty stream.
        byte[] empty = Mc264HostAssets.readBounded(new java.io.ByteArrayInputStream(new byte[0]), 64, scratch);
        check(empty != null && empty.length == 0, "3237: empty stream");

        // Partial-read stream (max 3 bytes per read) and independent ownership.
        byte[] srcA = new byte[81];
        for (int i = 0; i < srcA.length; i++) srcA[i] = (byte) (i * 7 + 3);
        java.io.InputStream partialA = new java.io.ByteArrayInputStream(srcA) {
            @Override
            public int read(byte[] b, int off, int len) {
                return super.read(b, off, Math.min(len, 3));
            }
        };
        byte[] gotA = Mc264HostAssets.readBounded(partialA, 81, scratch);
        check(java.util.Arrays.equals(srcA, gotA), "3237: partial read exact maxBytes");
        check(Mc264HostAssets.readBounded(new java.io.ByteArrayInputStream(srcA), 80, scratch) == null,
            "3237: maxBytes + 1 rejected");

        byte[] srcB = new byte[] { 9, 8, 7, 6 };
        byte[] gotB = Mc264HostAssets.readBounded(new java.io.ByteArrayInputStream(srcB), 64, scratch);
        check(java.util.Arrays.equals(srcB, gotB) && java.util.Arrays.equals(srcA, gotA), "3237: returned arrays independently owned");

        // Large stream (> 64 KiB) shrinks retained accumulator back to initial 1 KiB.
        byte[] big = new byte[Mc264HostAssets.READ_SCRATCH_MAX_RETAIN_BYTES + 16384];
        for (int i = 0; i < big.length; i++) big[i] = (byte) (i & 0xFF);
        byte[] gotBig = Mc264HostAssets.readBounded(new java.io.ByteArrayInputStream(big), big.length, scratch);
        check(java.util.Arrays.equals(big, gotBig), "3237: large stream exact");
        check(scratch.retainedCapacity() == Mc264HostAssets.READ_SCRATCH_INIT_ACC_BYTES,
            "3237: large stream shrinks retained capacity");
        // Over-limit stream after growing past 64 KiB also shrinks back.
        check(Mc264HostAssets.readBounded(new java.io.ByteArrayInputStream(big), big.length - 1, scratch) == null,
            "3237: large over-limit rejected");
        check(scratch.retainedCapacity() == Mc264HostAssets.READ_SCRATCH_INIT_ACC_BYTES,
            "3237: over-limit shrinks retained capacity");

        // readValidatedRequiredPng with 1-byte partial reads and stream-close verification.
        var loc = new net.minecraft.server.packs.PackLocationInfo(
            "t3237", net.minecraft.network.chat.Component.literal("t3237"),
            net.minecraft.server.packs.repository.PackSource.DEFAULT, Optional.empty());
        var pack = new MarrowPackResources(loc, new com.marrow.hostcore.VirtualPackV2(com.marrow.hostcore.HostAbi.MC_26_4_1));
        byte[] validHdr = new byte[] {
            (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A,
            0, 0, 0, 13, 'I', 'H', 'D', 'R',
            0, 0, 0, 16, 0, 0, 0, 16, 1, 2, 3, 4
        };
        boolean[] closed = new boolean[2];
        var okRes = new net.minecraft.server.packs.resources.Resource(pack, () -> new java.io.ByteArrayInputStream(validHdr) {
            @Override public int read(byte[] b, int off, int len) { return super.read(b, off, 1); }
            @Override public void close() throws java.io.IOException { closed[0] = true; super.close(); }
        });
        check(java.util.Arrays.equals(validHdr, Mc264HostAssets.readValidatedRequiredPng(okRes, scratch)),
            "3237: validated PNG 1-byte partial read");
        check(closed[0], "3237: validated PNG closes stream on success");

        byte[] badHdr = new byte[32];
        var badRes = new net.minecraft.server.packs.resources.Resource(pack, () -> new java.io.ByteArrayInputStream(badHdr) {
            @Override public void close() throws java.io.IOException { closed[1] = true; super.close(); }
        });
        check(Mc264HostAssets.readValidatedRequiredPng(badRes, scratch) == null, "3237: non-PNG rejected");
        check(closed[1], "3237: validated PNG closes stream on rejection");
    }

    private static void testAnimatedGuiSpriteFrameDims() throws Exception {
        ClassLoader cl = Mc264PillarHPr3Test.class.getClassLoader();
        // Real 26.4.1 animated GUI sprites (square and non-square) and static heart sprite.
        check(readJarAnimDims(cl, "assets/minecraft/textures/gui/sprites/hud/locator_bar_arrow_down.png")
            == com.marrow.hostcore.HostAssetsCodec.packFrameDims(7, 5), "locator_bar_arrow_down -> 7x5");
        check(readJarAnimDims(cl, "assets/minecraft/textures/gui/sprites/icon/music_notes.png")
            == com.marrow.hostcore.HostAssetsCodec.packFrameDims(16, 16), "music_notes -> 16x16");
        check(readJarAnimDims(cl, "assets/minecraft/textures/gui/sprites/realm_status/expires_soon.png")
            == com.marrow.hostcore.HostAssetsCodec.packFrameDims(10, 28), "expires_soon -> 10x28");
        check(readJarAnimDims(cl, "assets/minecraft/textures/gui/sprites/widget/loading.png")
            == com.marrow.hostcore.HostAssetsCodec.packFrameDims(5, 2), "loading -> 5x2");
        try (java.io.InputStream in = cl.getResourceAsStream("assets/minecraft/textures/gui/sprites/hud/heart/full.png")) {
            check(in != null, "heart/full.png present in 26.4.1 jar");
            byte[] heart = in.readAllBytes();
            check(com.marrow.hostcore.HostAssetsCodec.peekPngDimensions(heart) == ((9L << 32) | 9L), "heart/full.png is 9x9");
            check(Mc264HostAssets.computeAnimatedFrameDims(null, heart) == 0, "null anim -> 0");
            // Single-frame 9x9 animation returns 0 (no crop needed).
            var single = new net.minecraft.client.resources.metadata.animation.AnimationMetadataSection(
                Optional.empty(), Optional.of(9), Optional.of(9), 1, false);
            check(Mc264HostAssets.computeAnimatedFrameDims(single, heart) == 0, "single-frame -> 0");
            // Non-divisible frame size returns 0.
            var bad = new net.minecraft.client.resources.metadata.animation.AnimationMetadataSection(
                Optional.empty(), Optional.of(4), Optional.of(4), 1, false);
            check(Mc264HostAssets.computeAnimatedFrameDims(bad, heart) == 0, "non-divisible -> 0");
            // Multi-column 2x2 animated grid (18x18 with 9x9 frames).
            byte[] grid18 = new byte[] {
                (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A,
                0, 0, 0, 13, 'I', 'H', 'D', 'R',
                0, 0, 0, 18, 0, 0, 0, 18
            };
            check(Mc264HostAssets.computeAnimatedFrameDims(single, grid18)
                == com.marrow.hostcore.HostAssetsCodec.packFrameDims(9, 9), "18x18 grid -> 9x9");
        }
    }

    private static int readJarAnimDims(ClassLoader cl, String pngPath) throws Exception {
        byte[] png;
        try (java.io.InputStream in = cl.getResourceAsStream(pngPath)) {
            check(in != null, pngPath + " present");
            png = in.readAllBytes();
        }
        try (java.io.InputStream metaIn = cl.getResourceAsStream(pngPath + ".mcmeta")) {
            check(metaIn != null, pngPath + ".mcmeta present");
            var meta = net.minecraft.server.packs.resources.ResourceMetadata.fromJsonStream(metaIn);
            var anim = meta.getSection(net.minecraft.client.resources.metadata.animation.AnimationMetadataSection.TYPE);
            check(anim.isPresent(), pngPath + " has animation metadata");
            return Mc264HostAssets.computeAnimatedFrameDims(anim.get(), png);
        }
    }

    private static void testFourWayRotateMirror() {
        BlockState s = Blocks.OAK_FENCE.defaultBlockState().setValue(BlockStateProperties.NORTH, Boolean.TRUE);
        BlockState r90 = Mc264BlockExtras.rotateFourWay(s, Rotation.CLOCKWISE_90);
        check(!r90.getValue(BlockStateProperties.NORTH) && r90.getValue(BlockStateProperties.EAST), "rotate CW90 N->E");
        BlockState m = Mc264BlockExtras.mirrorFourWay(s, Mirror.LEFT_RIGHT);
        check(!m.getValue(BlockStateProperties.NORTH) && m.getValue(BlockStateProperties.SOUTH), "mirror LR N->S");
    }

    private static final class SpyItemProps extends Item.Properties {
        String mode = "unchanged";
        String overrideKey;

        @Override
        public Item.Properties overrideDescription(String key) {
            this.mode = "override";
            this.overrideKey = key;
            return super.overrideDescription(key);
        }

        @Override
        public Item.Properties useBlockDescriptionPrefix() {
            this.mode = "block_prefix";
            return super.useBlockDescriptionPrefix();
        }

        @Override
        public Item.Properties useItemDescriptionPrefix() {
            this.mode = "item_prefix";
            return super.useItemDescriptionPrefix();
        }
    }

    private static ItemExtras itemExtrasWith(int flags, String blockId, String descKey) {
        return new ItemExtras(
            flags, 0f, 0, 0, 0, 0, 0, 0, 0,
            "", "", "", "", blockId, "", "", "", descKey,
            List.of(), List.of()
        );
    }

    private static void mountSingleEntry(VirtualPackV2 vp, int slot, String path, String json) {
        byte[] pb = path.getBytes(StandardCharsets.UTF_8);
        byte[] db = json.getBytes(StandardCharsets.UTF_8);
        byte[] arena = new byte[pb.length + db.length];
        System.arraycopy(pb, 0, arena, 0, pb.length);
        System.arraycopy(db, 0, arena, pb.length, db.length);
        byte[] vfs = new byte[VirtualPackV2.ASSET_ENTRY_STRIDE];
        ByteBuffer bb = ByteBuffer.wrap(vfs).order(ByteOrder.LITTLE_ENDIAN);
        bb.putLong(0, Xxh64.hash(pb, 0, pb.length, 0L));
        bb.putInt(8, 0);
        bb.putInt(12, pb.length);
        bb.putLong(16, pb.length);
        bb.putInt(24, db.length);
        vp.mountSlot(slot, vfs, arena);
    }

    private static void testBlockExtrasDescKeyAndClientLanguage() throws Exception {
        Field fr = MappedRegistry.class.getDeclaredField("frozen");
        fr.setAccessible(true);
        fr.setBoolean(BuiltInRegistries.BLOCK, false);
        Field ih = MappedRegistry.class.getDeclaredField("unregisteredIntrusiveHolders");
        ih.setAccessible(true);
        ih.set(BuiltInRegistries.BLOCK, new IdentityHashMap<>());

        McntDefs.BlockExtras glassEx = new McntDefs.BlockExtras(
            0, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "block.enderio.clear_glass");
        McntDefs.BlockDef glassDef = new McntDefs.BlockDef(
            0, "enderio:clear_glass_a", Xxh64.hash("enderio:clear_glass_a"),
            1.5f, 6.0f, 0, 0, 0, 0, 0, McntDefs.BLK_OPAQUE, 0, 0, 0,
            McntDefs.BlockBase.NONE, List.of(), 0, glassEx);
        ResourceKey<Block> glassKey = ResourceKey.create(
            Registries.BLOCK, Identifier.fromNamespaceAndPath("enderio", "clear_glass_a"));
        BlockBehaviour.Properties glassProps = Mc264Adapter.buildBlockProperties(glassDef).setId(glassKey);
        Block glassBlk = new Block(glassProps);
        check("block.enderio.clear_glass".equals(glassBlk.getDescriptionId()),
            "BlockExtras.desc_key overrides Block.getDescriptionId()");
        check(glassBlk.getName().getContents() instanceof TranslatableContents tc
            && "block.enderio.clear_glass".equals(tc.getKey()),
            "Block.getName() uses overridden translation key");

        McntDefs.BlockDef plainDef = new McntDefs.BlockDef(
            1, "enderio:plain_glass", Xxh64.hash("enderio:plain_glass"),
            1.5f, 6.0f, 0, 0, 0, 0, 0, McntDefs.BLK_OPAQUE, 0, 0, 0,
            McntDefs.BlockBase.NONE, List.of(), 0, McntDefs.BlockExtras.NONE);
        ResourceKey<Block> plainKey = ResourceKey.create(
            Registries.BLOCK, Identifier.fromNamespaceAndPath("enderio", "plain_glass"));
        Block plainBlk = new Block(Mc264Adapter.buildBlockProperties(plainDef).setId(plainKey));
        check("block.enderio.plain_glass".equals(plainBlk.getDescriptionId()),
            "empty BlockExtras.desc_key keeps default block.<ns>.<path>");

        // Paired BlockItem description inheritance in 26.4.1 (BlockItem does not override getDescriptionId).
        Mc264CraftBlockOps.registerBlockMetadata(glassBlk, glassDef.idHash(), glassDef);
        Mc264CraftBlockOps.registerBlockMetadata(plainBlk, plainDef.idHash(), plainDef);

        SpyItemProps pNull = new SpyItemProps();
        Mc264ItemProps.applyBlockItemDescription(pNull, glassBlk, null, "enderio:clear_glass_a");
        check("override".equals(pNull.mode) && "block.enderio.clear_glass".equals(pNull.overrideKey),
            "primary BlockItem (null extras) inherits BlockExtras.desc_key");

        SpyItemProps pEmpty = new SpyItemProps();
        Mc264ItemProps.applyBlockItemDescription(pEmpty, glassBlk, itemExtrasWith(0, "", ""), "enderio:clear_glass_a");
        check("override".equals(pEmpty.mode) && "block.enderio.clear_glass".equals(pEmpty.overrideKey),
            "primary BlockItem (empty descKey) inherits BlockExtras.desc_key");

        SpyItemProps pExplicit = new SpyItemProps();
        pExplicit.overrideDescription("item.enderio.custom_glass");
        Mc264ItemProps.applyBlockItemDescription(
            pExplicit, glassBlk, itemExtrasWith(0, "", "item.enderio.custom_glass"), "enderio:clear_glass_a");
        check("override".equals(pExplicit.mode) && "item.enderio.custom_glass".equals(pExplicit.overrideKey),
            "explicit ItemExtras.desc_key wins over BlockExtras.desc_key");

        SpyItemProps pItemPfx = new SpyItemProps();
        Mc264ItemProps.applyBlockItemDescription(
            pItemPfx, glassBlk, itemExtrasWith(ItemExtras.FLAG_USE_ITEM_DESC_PREFIX, "", ""), "enderio:clear_glass_a");
        check("item_prefix".equals(pItemPfx.mode), "FLAG_USE_ITEM_DESC_PREFIX wins over BlockExtras.desc_key");

        SpyItemProps pAlias = new SpyItemProps();
        Mc264ItemProps.applyBlockItemDescription(
            pAlias, glassBlk, itemExtrasWith(0, "enderio:clear_glass_a", ""), "enderio:glass_alias");
        check("block_prefix".equals(pAlias.mode), "secondary alias item keeps useBlockDescriptionPrefix");

        SpyItemProps pPlain = new SpyItemProps();
        Mc264ItemProps.applyBlockItemDescription(pPlain, plainBlk, null, "enderio:plain_glass");
        check("block_prefix".equals(pPlain.mode), "plain block keeps useBlockDescriptionPrefix");

        // Real 26.4.1 ClientLanguage.loadFrom + MarrowPackResources over 2 colliding VirtualPackV2 slots.
        VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
        mountSingleEntry(vp, 0, "assets/enderio/lang/en_us.json",
            "{\"block.enderio.overlay\":\"Overlay\",\"block.enderio.shared\":\"Slot0\"}");
        mountSingleEntry(vp, 1, "assets/enderio/lang/en_us.json",
            "{\"block.enderio.clear_glass\":\"Quite Clear Glass\",\"block.enderio.shared\":\"Slot1\"}");
        PackLocationInfo loc = new PackLocationInfo(
            MarrowPackResources.PACK_ID, Component.literal("Marrow"), PackSource.BUILT_IN, Optional.empty());
        MarrowPackResources pack = new MarrowPackResources(loc, vp);
        Map<String, String> listed = new LinkedHashMap<>();
        pack.listResources(PackType.CLIENT_RESOURCES, "enderio", "lang", (id, sup) -> {
            try (var in = sup.get()) {
                listed.put(id.toString(), new String(in.readAllBytes(), StandardCharsets.UTF_8));
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
        });
        check(listed.get("enderio:lang/en_us.json") != null
            && listed.get("enderio:lang/en_us.json").contains("Quite Clear Glass")
            && listed.get("enderio:lang/en_us.json").contains("Overlay"),
            "MarrowPackResources.listResources emits merged lang");
        try (MultiPackResourceManager rm = new MultiPackResourceManager(PackType.CLIENT_RESOURCES, List.of(pack))) {
            ClientLanguage cl = ClientLanguage.loadFrom(rm, List.of("en_us"), false);
            check("Quite Clear Glass".equals(cl.getOrDefault(glassBlk.getDescriptionId())),
                "ClientLanguage resolves overridden block desc_key from slot 1");
            check("Overlay".equals(cl.getOrDefault("block.enderio.overlay")),
                "ClientLanguage resolves overlay key from slot 0");
            check("Slot0".equals(cl.getOrDefault("block.enderio.shared")),
                "ClientLanguage preserves slot-0 precedence on duplicate key");
        }
    }

    private static McntDefs.BlockDef offsetBlockDef(
        int defId, String id, int flags, int offsetType, McntDefs.BlockBase base
    ) {
        McntDefs.BlockExtras ex = new McntDefs.BlockExtras(
            0, 0, offsetType, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "");
        return new McntDefs.BlockDef(
            defId, id, Xxh64.hash(id),
            1.5f, 3.0f, 0, 0, 0, 0, 0, flags, 0, 0, 0,
            base, List.of(), 0, ex);
    }

    /** Builds an MSH2 table for {@code defId} with a {@code [4,0,4]..[12,16,12]} outline and optional matching collision box. */
    private static Msh2ShapeReader buildSpikeMsh2(int defId, boolean withCollision) {
        int entryCount = 2;
        int boxCount = withCollision ? 2 : 1;
        int poolOff = Msh2ShapeReader.HEADER_BYTES + entryCount * Msh2ShapeReader.INDEX_ENTRY_BYTES;
        int crcOff = poolOff + boxCount * Msh2ShapeReader.BOX_BYTES;
        byte[] raw = new byte[crcOff + Msh2ShapeReader.CRC_BYTES];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, Msh2ShapeReader.MAGIC);
        bb.putShort(4, (short) Msh2ShapeReader.VERSION);
        bb.putShort(6, (short) 0);
        bb.putInt(8, entryCount);
        bb.putInt(12, boxCount);

        int e0 = Msh2ShapeReader.HEADER_BYTES;
        bb.putInt(e0, defId);
        bb.putShort(e0 + 4, (short) Msh2ShapeReader.STATE_DEFAULT);
        bb.put(e0 + 6, (byte) Msh2ShapeReader.OUTLINE);
        bb.put(e0 + 7, (byte) 0);
        bb.putInt(e0 + 8, 0);
        bb.putInt(e0 + 12, 1);

        int e1 = e0 + Msh2ShapeReader.INDEX_ENTRY_BYTES;
        bb.putInt(e1, defId);
        bb.putShort(e1 + 4, (short) Msh2ShapeReader.STATE_DEFAULT);
        bb.put(e1 + 6, (byte) Msh2ShapeReader.COLLISION);
        bb.put(e1 + 7, (byte) 0);
        bb.putInt(e1 + 8, withCollision ? 1 : 0);
        bb.putInt(e1 + 12, withCollision ? 1 : 0);

        for (int i = 0; i < boxCount; i++) {
            int bo = poolOff + i * Msh2ShapeReader.BOX_BYTES;
            bb.putShort(bo, (short) 16);
            bb.putShort(bo + 2, (short) 0);
            bb.putShort(bo + 4, (short) 16);
            bb.putShort(bo + 6, (short) 48);
            bb.putShort(bo + 8, (short) 64);
            bb.putShort(bo + 10, (short) 48);
        }
        CRC32 crc = new CRC32();
        crc.update(raw, 0, crcOff);
        bb.putInt(crcOff, (int) crc.getValue());
        return Msh2ShapeReader.parse(raw);
    }

    private static boolean near(double a, double b) {
        return Math.abs(a - b) < 1.0e-9;
    }

    private static void checkSpikeBounds(VoxelShape shape, Vec3 off, String label) {
        check(!shape.isEmpty(), label + " non-empty");
        check(near(shape.min(Direction.Axis.X), 0.25 + off.x)
            && near(shape.max(Direction.Axis.X), 0.75 + off.x)
            && near(shape.min(Direction.Axis.Y), 0.0 + off.y)
            && near(shape.max(Direction.Axis.Y), 1.0 + off.y)
            && near(shape.min(Direction.Axis.Z), 0.25 + off.z)
            && near(shape.max(Direction.Axis.Z), 0.75 + off.z),
            label + " matches [0.25,0,0.25]..[0.75,1,0.75] + offset");
    }

    /** Regression test for #814: colliding MBLX offset_type blocks must set Properties.dynamicShape(). */
    private static void testBlockExtrasOffsetTypeDynamicShape() throws Exception {
        // BuiltInRegistries.BLOCK was unfrozen by testBlockExtrasDescKeyAndClientLanguage().
        HostCoreRuntime rt = new HostCoreRuntime(
            NativeBackend.create(), Files.createTempDirectory("mc264-offset-dyn"),
            HostAbi.MC_26_4_1, true, false, true
        );
        try {
            Mc264Adapter adapter = new Mc264Adapter(rt);
            Map<String, Block> local = new LinkedHashMap<>();

            // 1. Colliding MarrowBlock with OFFSET_XZ and MSH2 [4,0,4]..[12,16,12] (e.g. redstone_spike).
            McntDefs.BlockDef xzDef = offsetBlockDef(
                10, "ru_test:redstone_spike", McntDefs.BLK_TICKLESS, McntDefs.OFFSET_XZ, McntDefs.BlockBase.NONE);
            Block xzBlk = adapter.registerBlockDef(
                xzDef, Identifier.parse(xzDef.id()), buildSpikeMsh2(10, true), local);
            BlockState xzState = xzBlk.defaultBlockState();
            check(xzBlk.hasDynamicShape(), "colliding OFFSET_XZ sets dynamicShape");
            check(xzState.hasOffsetFunction(), "colliding OFFSET_XZ keeps offsetFunction");
            BlockPos xzPos = new BlockPos(3, 64, 7);
            Vec3 xzOff = xzState.getOffset(xzPos);
            check((xzOff.x != 0.0 || xzOff.z != 0.0) && xzOff.y == 0.0, "OFFSET_XZ produces non-zero horizontal offset");
            checkSpikeBounds(xzState.getShape(EmptyBlockGetter.INSTANCE, xzPos), xzOff, "OFFSET_XZ outline");
            checkSpikeBounds(xzState.getCollisionShape(EmptyBlockGetter.INSTANCE, xzPos), xzOff, "OFFSET_XZ collision");
            check(!xzState.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, xzPos), "OFFSET_XZ spike not full block");

            // 2. Colliding MarrowBlock with OFFSET_XYZ and MSH2 [4,0,4]..[12,16,12].
            McntDefs.BlockDef xyzDef = offsetBlockDef(
                11, "ru_test:icicle_xyz", McntDefs.BLK_TICKLESS, McntDefs.OFFSET_XYZ, McntDefs.BlockBase.NONE);
            Block xyzBlk = adapter.registerBlockDef(
                xyzDef, Identifier.parse(xyzDef.id()), buildSpikeMsh2(11, true), local);
            BlockState xyzState = xyzBlk.defaultBlockState();
            check(xyzBlk.hasDynamicShape(), "colliding OFFSET_XYZ sets dynamicShape");
            check(xyzState.hasOffsetFunction(), "colliding OFFSET_XYZ keeps offsetFunction");
            BlockPos xyzPos = null;
            Vec3 xyzOff = Vec3.ZERO;
            for (int x = 1; x < 64; x++) {
                BlockPos cand = new BlockPos(x, 64, 7);
                Vec3 off = xyzState.getOffset(cand);
                if (off.x != 0.0 && off.y != 0.0 && off.z != 0.0) {
                    xyzPos = cand;
                    xyzOff = off;
                    break;
                }
            }
            check(xyzPos != null, "found BlockPos with non-zero OFFSET_XYZ on all axes");
            checkSpikeBounds(xyzState.getShape(EmptyBlockGetter.INSTANCE, xyzPos), xyzOff, "OFFSET_XYZ outline");
            checkSpikeBounds(xyzState.getCollisionShape(EmptyBlockGetter.INSTANCE, xyzPos), xyzOff, "OFFSET_XYZ collision");

            // 3. Colliding MarrowBlock with OFFSET_NONE stays statically cached and unshifted.
            McntDefs.BlockDef noneDef = offsetBlockDef(
                12, "ru_test:static_spike", McntDefs.BLK_TICKLESS, McntDefs.OFFSET_NONE, McntDefs.BlockBase.NONE);
            Block noneBlk = adapter.registerBlockDef(
                noneDef, Identifier.parse(noneDef.id()), buildSpikeMsh2(12, true), local);
            check(!noneBlk.hasDynamicShape(), "OFFSET_NONE does not set dynamicShape");
            check(!noneBlk.defaultBlockState().hasOffsetFunction(), "OFFSET_NONE has no offsetFunction");
            checkSpikeBounds(
                noneBlk.defaultBlockState().getCollisionShape(EmptyBlockGetter.INSTANCE, xzPos),
                Vec3.ZERO, "OFFSET_NONE collision");

            // 4. Non-colliding (BLK_NO_COLLISION, BLK_AIR, and empty MSH2 collision) keep static empty cache.
            McntDefs.BlockDef flowerDef = offsetBlockDef(
                13, "ru_test:flower_xz", McntDefs.BLK_NO_COLLISION | McntDefs.BLK_TICKLESS,
                McntDefs.OFFSET_XZ, McntDefs.BlockBase.NONE);
            Block flowerBlk = adapter.registerBlockDef(
                flowerDef, Identifier.parse(flowerDef.id()), buildSpikeMsh2(13, true), local);
            check(!flowerBlk.hasDynamicShape(), "BLK_NO_COLLISION + OFFSET_XZ stays non-dynamic");
            check(flowerBlk.defaultBlockState().hasOffsetFunction(), "BLK_NO_COLLISION + OFFSET_XZ keeps offsetFunction");
            check(flowerBlk.defaultBlockState().getCollisionShape(EmptyBlockGetter.INSTANCE, xzPos).isEmpty(),
                "BLK_NO_COLLISION + OFFSET_XZ collision is empty");
            check(!flowerBlk.defaultBlockState().hasLargeCollisionShape(),
                "BLK_NO_COLLISION + OFFSET_XZ keeps cached non-large collision");
            checkSpikeBounds(
                flowerBlk.defaultBlockState().getShape(EmptyBlockGetter.INSTANCE, xzPos),
                Vec3.ZERO, "BLK_NO_COLLISION + OFFSET_XZ outline stays unshifted");

            McntDefs.BlockDef grassDef = offsetBlockDef(
                14, "ru_test:grass_xyz", McntDefs.BLK_NO_COLLISION | McntDefs.BLK_TICKLESS,
                McntDefs.OFFSET_XYZ, McntDefs.BlockBase.NONE);
            Block grassBlk = adapter.registerBlockDef(grassDef, Identifier.parse(grassDef.id()), null, local);
            check(!grassBlk.hasDynamicShape(), "BLK_NO_COLLISION + OFFSET_XYZ stays non-dynamic");

            McntDefs.BlockDef airDef = offsetBlockDef(
                15, "ru_test:air_xz", McntDefs.BLK_AIR | McntDefs.BLK_TICKLESS,
                McntDefs.OFFSET_XZ, McntDefs.BlockBase.NONE);
            Block airBlk = adapter.registerBlockDef(airDef, Identifier.parse(airDef.id()), null, local);
            check(!airBlk.hasDynamicShape(), "BLK_AIR + OFFSET_XZ stays non-dynamic");

            McntDefs.BlockDef emptyColDef = offsetBlockDef(
                16, "ru_test:empty_col_xz", McntDefs.BLK_TICKLESS, McntDefs.OFFSET_XZ, McntDefs.BlockBase.NONE);
            Block emptyColBlk = adapter.registerBlockDef(
                emptyColDef, Identifier.parse(emptyColDef.id()), buildSpikeMsh2(16, false), local);
            check(!emptyColBlk.hasDynamicShape(), "empty MSH2 collision + OFFSET_XZ stays non-dynamic");
            check(emptyColBlk.defaultBlockState().getCollisionShape(EmptyBlockGetter.INSTANCE, xzPos).isEmpty(),
                "empty MSH2 collision + OFFSET_XZ collision is empty");

            // 5. MarrowBlockBases: colliding, unconditionally-colliding (even with BLK_NO_COLLISION), and non-colliding.
            McntDefs.BlockDef pillarDef = offsetBlockDef(
                17, "ru_test:pillar_xz", McntDefs.BLK_TICKLESS, McntDefs.OFFSET_XZ,
                new McntDefs.BlockBase(McntDefs.BLOCK_BASE_PILLAR, 0, ""));
            Block pillarBlk = adapter.registerBlockDef(pillarDef, Identifier.parse(pillarDef.id()), null, local);
            check(pillarBlk.hasDynamicShape(), "pillar base + OFFSET_XZ sets dynamicShape");

            McntDefs.BlockDef wallDef = offsetBlockDef(
                18, "ru_test:wall_nc_xz", McntDefs.BLK_NO_COLLISION | McntDefs.BLK_TICKLESS, McntDefs.OFFSET_XZ,
                new McntDefs.BlockBase(McntDefs.BLOCK_BASE_WALL, 0, ""));
            Block wallBlk = adapter.registerBlockDef(wallDef, Identifier.parse(wallDef.id()), null, local);
            check(wallBlk.hasDynamicShape(), "wall base + BLK_NO_COLLISION + OFFSET_XZ sets dynamicShape");

            McntDefs.BlockDef buttonDef = offsetBlockDef(
                19, "ru_test:button_xz", McntDefs.BLK_TICKLESS, McntDefs.OFFSET_XZ,
                new McntDefs.BlockBase(McntDefs.BLOCK_BASE_BUTTON, 0, ""));
            Block buttonBlk = adapter.registerBlockDef(buttonDef, Identifier.parse(buttonDef.id()), null, local);
            check(!buttonBlk.hasDynamicShape(), "button base + OFFSET_XZ stays non-dynamic");

            // 6. Negative control: omitting dynamicShape() on a colliding OFFSET_XZ block still triggers 26.4.1's crash.
            ResourceKey<Block> badKey = ResourceKey.create(Registries.BLOCK, Identifier.parse("ru_test:raw_bad_xz"));
            Block badBlk = Registry.register(
                BuiltInRegistries.BLOCK,
                badKey,
                new MarrowBlock(
                    20,
                    BlockBehaviour.Properties.of().offsetType(BlockBehaviour.OffsetType.XZ).setId(badKey),
                    false,
                    Block.box(4, 0, 4, 12, 16, 12),
                    Block.box(4, 0, 4, 12, 16, 12),
                    rt
                )
            );
            boolean threw = false;
            try {
                badBlk.defaultBlockState().initCache();
            } catch (IllegalStateException expected) {
                threw = expected.getMessage() != null && expected.getMessage().contains("dynamicShape");
            }
            check(threw, "26.4.1 initCache rejects colliding OFFSET_XZ without dynamicShape");
        } finally {
            rt.shutdown();
        }
    }

    private static McntDefs.BlockDef skylightBlockDef(
        int defId, String id, int stateBits, int blockFlags, int mblxFlags,
        List<McntDefs.StatePropDef> stateProps
    ) {
        McntDefs.BlockExtras ex = new McntDefs.BlockExtras(
            mblxFlags, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "");
        return new McntDefs.BlockDef(
            defId, id, Xxh64.hash(id),
            1.5f, 6.0f, 0, 0, 0, 0, stateBits, blockFlags, 0, 0, 0,
            McntDefs.BlockBase.NONE, stateProps, 0, ex);
    }

    private static BooleanProperty requireBoolProp(Block block, String name, String label) {
        Property<?> prop = block.getStateDefinition().getProperty(name);
        check(prop instanceof BooleanProperty, label + " exposes BooleanProperty " + name);
        return (BooleanProperty) prop;
    }

    private static void checkLightState(
        MarrowBlock block, BlockState state, boolean expectSkylight, int expectDampen, String label
    ) {
        check(state.propagatesSkylightDown() == expectSkylight,
            label + " cached propagatesSkylightDown expected " + expectSkylight
                + " got " + state.propagatesSkylightDown());
        check(state.getLightDampening() == expectDampen,
            label + " cached getLightDampening expected " + expectDampen
                + " got " + state.getLightDampening());
        check(block.propagatesSkylightDown(state) == expectSkylight,
            label + " direct propagatesSkylightDown expected " + expectSkylight
                + " got " + block.propagatesSkylightDown(state));
        check(block.getLightDampening(state) == expectDampen,
            label + " direct getLightDampening expected " + expectDampen
                + " got " + block.getLightDampening(state));
    }

    /** Regression test for #832: propagatesSkylightDown must return false when MBLX_LIGHT_DAMPEN_WHEN_ACTIVE is active/opaque. */
    private static void testBlockExtrasSkylightDampenWhenActive() throws Exception {
        // BuiltInRegistries.BLOCK was unfrozen by testBlockExtrasDescKeyAndClientLanguage().
        BlockState tinted = Blocks.TINTED_GLASS.defaultBlockState();
        check(!tinted.propagatesSkylightDown() && tinted.getLightDampening() == 15,
            "vanilla TINTED_GLASS baseline blocks skylight with dampening 15");

        int bothFlags = McntDefs.MBLX_PROPAGATES_SKYLIGHT | McntDefs.MBLX_LIGHT_DAMPEN_WHEN_ACTIVE;
        McntDefs.StatePropDef opaqueDef = new McntDefs.StatePropDef(
            0, "sky_test:opaque", "opaque", Xxh64.hash("sky_test:opaque"),
            McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());

        HostCoreRuntime rt = new HostCoreRuntime(
            NativeBackend.create(), Files.createTempDirectory("mc264-sky-dampen"),
            HostAbi.MC_26_4_1, true, false, true
        );
        try {
            Mc264Adapter adapter = new Mc264Adapter(rt);
            Map<String, Block> local = new LinkedHashMap<>();

            // 1. Translucent/non-opaque full cube with opaque bool prop.
            McntDefs.BlockDef shieldDef = skylightBlockDef(
                100, "sky_test:shield_translucent", 0, McntDefs.BLK_TICKLESS, bothFlags, List.of(opaqueDef));
            MarrowBlock shield = (MarrowBlock) adapter.registerBlockDef(
                shieldDef, Identifier.parse(shieldDef.id()), null, local);
            BooleanProperty shieldOpaque = requireBoolProp(shield, "opaque", "shield_translucent");
            BlockState shieldClear = shield.defaultBlockState().setValue(shieldOpaque, Boolean.FALSE);
            BlockState shieldDark = shield.defaultBlockState().setValue(shieldOpaque, Boolean.TRUE);
            checkLightState(shield, shieldClear, true, 0, "shield_translucent opaque=false");
            checkLightState(shield, shieldDark, false, 15, "shield_translucent opaque=true");
            check(LightEngine.hasDifferentLightProperties(shieldClear, shieldDark),
                "shield_translucent toggle changes LightEngine light properties");

            // 2. BLK_OPAQUE full cube (e.g. shielding_solid) with opaque bool prop.
            McntDefs.BlockDef solidDef = skylightBlockDef(
                101, "sky_test:shield_solid", 0, McntDefs.BLK_OPAQUE | McntDefs.BLK_TICKLESS,
                bothFlags, List.of(opaqueDef));
            MarrowBlock solid = (MarrowBlock) adapter.registerBlockDef(
                solidDef, Identifier.parse(solidDef.id()), null, local);
            BooleanProperty solidOpaque = requireBoolProp(solid, "opaque", "shield_solid");
            checkLightState(solid, solid.defaultBlockState().setValue(solidOpaque, Boolean.FALSE),
                true, 0, "shield_solid opaque=false");
            checkLightState(solid, solid.defaultBlockState().setValue(solidOpaque, Boolean.TRUE),
                false, 15, "shield_solid opaque=true");

            // 3. STATE_ACTIVE toggle with both flags.
            McntDefs.BlockDef activeDef = skylightBlockDef(
                102, "sky_test:dark_glass_active", McntDefs.STATE_ACTIVE, McntDefs.BLK_TICKLESS,
                bothFlags, List.of());
            MarrowBlock activeBlk = (MarrowBlock) adapter.registerBlockDef(
                activeDef, Identifier.parse(activeDef.id()), null, local);
            checkLightState(activeBlk, activeBlk.defaultBlockState().setValue(MarrowBlock.ACTIVE, Boolean.FALSE),
                true, 0, "dark_glass_active active=false");
            checkLightState(activeBlk, activeBlk.defaultBlockState().setValue(MarrowBlock.ACTIVE, Boolean.TRUE),
                false, 15, "dark_glass_active active=true");

            // 4. Both STATE_ACTIVE and opaque bool prop: either true blocks skylight.
            McntDefs.BlockDef dualDef = skylightBlockDef(
                103, "sky_test:shield_dual", McntDefs.STATE_ACTIVE, McntDefs.BLK_TICKLESS,
                bothFlags, List.of(opaqueDef));
            MarrowBlock dual = (MarrowBlock) adapter.registerBlockDef(
                dualDef, Identifier.parse(dualDef.id()), null, local);
            BooleanProperty dualOpaque = requireBoolProp(dual, "opaque", "shield_dual");
            checkLightState(dual, dual.defaultBlockState()
                .setValue(MarrowBlock.ACTIVE, Boolean.FALSE).setValue(dualOpaque, Boolean.FALSE),
                true, 0, "shield_dual active=false,opaque=false");
            checkLightState(dual, dual.defaultBlockState()
                .setValue(MarrowBlock.ACTIVE, Boolean.TRUE).setValue(dualOpaque, Boolean.FALSE),
                false, 15, "shield_dual active=true,opaque=false");
            checkLightState(dual, dual.defaultBlockState()
                .setValue(MarrowBlock.ACTIVE, Boolean.FALSE).setValue(dualOpaque, Boolean.TRUE),
                false, 15, "shield_dual active=false,opaque=true");
            checkLightState(dual, dual.defaultBlockState()
                .setValue(MarrowBlock.ACTIVE, Boolean.TRUE).setValue(dualOpaque, Boolean.TRUE),
                false, 15, "shield_dual active=true,opaque=true");

            // 5. Waterlogged subclass: waterlogged blocks skylight even when opaque=false.
            McntDefs.BlockDef wlDef = skylightBlockDef(
                104, "sky_test:shield_waterlogged", McntDefs.STATE_WATERLOGGED, McntDefs.BLK_TICKLESS,
                bothFlags, List.of(opaqueDef));
            MarrowBlock wl = (MarrowBlock) adapter.registerBlockDef(
                wlDef, Identifier.parse(wlDef.id()), null, local);
            BooleanProperty wlOpaque = requireBoolProp(wl, "opaque", "shield_waterlogged");
            checkLightState(wl, wl.defaultBlockState()
                .setValue(wlOpaque, Boolean.FALSE).setValue(BlockStateProperties.WATERLOGGED, Boolean.FALSE),
                true, 0, "shield_waterlogged opaque=false,wl=false");
            checkLightState(wl, wl.defaultBlockState()
                .setValue(wlOpaque, Boolean.FALSE).setValue(BlockStateProperties.WATERLOGGED, Boolean.TRUE),
                false, 0, "shield_waterlogged opaque=false,wl=true");
            checkLightState(wl, wl.defaultBlockState()
                .setValue(wlOpaque, Boolean.TRUE).setValue(BlockStateProperties.WATERLOGGED, Boolean.FALSE),
                false, 15, "shield_waterlogged opaque=true,wl=false");
            checkLightState(wl, wl.defaultBlockState()
                .setValue(wlOpaque, Boolean.TRUE).setValue(BlockStateProperties.WATERLOGGED, Boolean.TRUE),
                false, 15, "shield_waterlogged opaque=true,wl=true");

            // 6. MBLX_LIGHT_DAMPEN_WHEN_ACTIVE without MBLX_PROPAGATES_SKYLIGHT:
            //    non-full-cube, BLK_AIR, and full-cube variants.
            McntDefs.BlockDef partialDef = skylightBlockDef(
                105, "sky_test:partial_dampen", McntDefs.STATE_ACTIVE, McntDefs.BLK_TICKLESS,
                McntDefs.MBLX_LIGHT_DAMPEN_WHEN_ACTIVE, List.of());
            MarrowBlock partial = (MarrowBlock) adapter.registerBlockDef(
                partialDef, Identifier.parse(partialDef.id()), buildSpikeMsh2(105, true), local);
            checkLightState(partial, partial.defaultBlockState().setValue(MarrowBlock.ACTIVE, Boolean.FALSE),
                true, 0, "partial_dampen active=false");
            checkLightState(partial, partial.defaultBlockState().setValue(MarrowBlock.ACTIVE, Boolean.TRUE),
                false, 15, "partial_dampen active=true");

            McntDefs.BlockDef airDef = skylightBlockDef(
                106, "sky_test:air_dampen", McntDefs.STATE_ACTIVE,
                McntDefs.BLK_AIR | McntDefs.BLK_TICKLESS,
                McntDefs.MBLX_LIGHT_DAMPEN_WHEN_ACTIVE, List.of());
            MarrowBlock airBlk = (MarrowBlock) adapter.registerBlockDef(
                airDef, Identifier.parse(airDef.id()), null, local);
            checkLightState(airBlk, airBlk.defaultBlockState().setValue(MarrowBlock.ACTIVE, Boolean.FALSE),
                true, 0, "air_dampen active=false");
            checkLightState(airBlk, airBlk.defaultBlockState().setValue(MarrowBlock.ACTIVE, Boolean.TRUE),
                false, 15, "air_dampen active=true");

            McntDefs.BlockDef fullOnlyDef = skylightBlockDef(
                107, "sky_test:full_dampen_only", 0, McntDefs.BLK_TICKLESS,
                McntDefs.MBLX_LIGHT_DAMPEN_WHEN_ACTIVE, List.of(opaqueDef));
            MarrowBlock fullOnly = (MarrowBlock) adapter.registerBlockDef(
                fullOnlyDef, Identifier.parse(fullOnlyDef.id()), null, local);
            BooleanProperty fullOpaque = requireBoolProp(fullOnly, "opaque", "full_dampen_only");
            checkLightState(fullOnly, fullOnly.defaultBlockState().setValue(fullOpaque, Boolean.FALSE),
                false, 0, "full_dampen_only opaque=false");
            checkLightState(fullOnly, fullOnly.defaultBlockState().setValue(fullOpaque, Boolean.TRUE),
                false, 15, "full_dampen_only opaque=true");

            // 7. MBLX_PROPAGATES_SKYLIGHT alone: initCache() still caches skylight=true and dampening=0
            //    even when active=true and opaque=true.
            McntDefs.BlockDef clearOnlyDef = skylightBlockDef(
                108, "sky_test:clear_only", McntDefs.STATE_ACTIVE, McntDefs.BLK_TICKLESS,
                McntDefs.MBLX_PROPAGATES_SKYLIGHT, List.of(opaqueDef));
            MarrowBlock clearOnly = (MarrowBlock) adapter.registerBlockDef(
                clearOnlyDef, Identifier.parse(clearOnlyDef.id()), null, local);
            BooleanProperty clearOpaque = requireBoolProp(clearOnly, "opaque", "clear_only");
            checkLightState(clearOnly, clearOnly.defaultBlockState()
                .setValue(MarrowBlock.ACTIVE, Boolean.FALSE).setValue(clearOpaque, Boolean.FALSE),
                true, 0, "clear_only active=false,opaque=false");
            checkLightState(clearOnly, clearOnly.defaultBlockState()
                .setValue(MarrowBlock.ACTIVE, Boolean.TRUE).setValue(clearOpaque, Boolean.TRUE),
                true, 0, "clear_only active=true,opaque=true");

            // 8. Non-boolean "opaque" property is ignored cleanly.
            McntDefs.StatePropDef intOpaqueDef = new McntDefs.StatePropDef(
                0, "sky_test:opaque_int", "opaque", Xxh64.hash("sky_test:opaque_int"),
                McntDefs.PROP_INT, 1, 2, 0, 0, List.of());
            McntDefs.BlockDef intDef = skylightBlockDef(
                109, "sky_test:int_opaque", 0, McntDefs.BLK_TICKLESS, bothFlags, List.of(intOpaqueDef));
            MarrowBlock intBlk = (MarrowBlock) adapter.registerBlockDef(
                intDef, Identifier.parse(intDef.id()), null, local);
            Property<?> rawInt = intBlk.getStateDefinition().getProperty("opaque");
            check(rawInt instanceof IntegerProperty, "int_opaque exposes IntegerProperty opaque");
            IntegerProperty intOpaque = (IntegerProperty) rawInt;
            checkLightState(intBlk, intBlk.defaultBlockState().setValue(intOpaque, 0),
                true, 0, "int_opaque opaque=0");
            checkLightState(intBlk, intBlk.defaultBlockState().setValue(intOpaque, 1),
                true, 0, "int_opaque opaque=1");
        } finally {
            rt.shutdown();
        }
    }

    private static final String LIGHT_DAMPENING_DESC =
        "(Lnet/minecraft/world/level/block/state/BlockState;)I";
    private static final String PROPAGATES_SKYLIGHT_DESC =
        "(Lnet/minecraft/world/level/block/state/BlockState;)Z";

    private static McntDefs.BlockDef lightBaseDef(
        int defId, String id, int renderLayer, int stateBits, int blockFlags,
        McntDefs.BlockBase base, int mblxFlags, int mblxFlagsHi
    ) {
        McntDefs.BlockExtras ex = (mblxFlags == 0 && mblxFlagsHi == 0)
            ? McntDefs.BlockExtras.NONE
            : new McntDefs.BlockExtras(
                mblxFlags, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "", mblxFlagsHi);
        return new McntDefs.BlockDef(
            defId, id, Xxh64.hash(id),
            1.5f, 6.0f, 0, 0, renderLayer, 0, stateBits, blockFlags, 0, 0, 0,
            base, List.of(), 0, ex);
    }

    private static byte[] buildMbx2LightFullMcnt(String... blockIds) {
        long[] hashes = new long[blockIds.length];
        for (int i = 0; i < blockIds.length; i++) {
            hashes[i] = Xxh64.hash(blockIds[i]);
        }
        // MBX2 requires strictly ascending unsigned block_hash order.
        for (int i = 0; i < hashes.length; i++) {
            for (int j = i + 1; j < hashes.length; j++) {
                if (Long.compareUnsigned(hashes[j], hashes[i]) < 0) {
                    long tmp = hashes[i];
                    hashes[i] = hashes[j];
                    hashes[j] = tmp;
                }
            }
        }
        int mbx2Off = (ItemDef88.MCNT_HEADER_AND_DIR_BYTES + 7) & ~7;
        int mbx2Len = 16 + hashes.length * McntExtDir.STRIDE_BLOCK_EXT2;
        int mextOff = (mbx2Off + mbx2Len + 7) & ~7;
        int total = mextOff + McntExtDir.MEXT_HEADER_BYTES + McntExtDir.MEXT_ENTRY_BYTES;
        byte[] raw = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ItemDef88.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, McntExtDir.MCNT_FLAG_EXT_DIR);
        bb.putLong(16, total);
        bb.putInt(McntExtDir.MCNT_MEXT_DIR_EXT_OFF, mextOff);

        bb.putInt(mbx2Off, McntExtDir.MBX2_MAGIC);
        bb.putInt(mbx2Off + 4, hashes.length);
        bb.putInt(mbx2Off + 8, McntExtDir.STRIDE_BLOCK_EXT2);
        bb.putInt(mbx2Off + 12, McntExtDir.MBX2_VERSION);
        for (int i = 0; i < hashes.length; i++) {
            int rec = mbx2Off + 16 + i * McntExtDir.STRIDE_BLOCK_EXT2;
            bb.putLong(rec, hashes[i]);
            bb.putInt(rec + 8, McntExtDir.MBX2_LIGHT_DAMPEN_FULL);
        }

        bb.putInt(mextOff, McntExtDir.MEXT_MAGIC);
        bb.putShort(mextOff + 4, (short) McntExtDir.MEXT_VERSION);
        bb.putShort(mextOff + 6, (short) 1);
        bb.putInt(mextOff + 8, 0);
        int eo = mextOff + McntExtDir.MEXT_HEADER_BYTES;
        bb.putInt(eo, McntExtDir.MBX2_MAGIC);
        bb.putInt(eo + 4, mbx2Off);
        bb.putInt(eo + 8, mbx2Len);
        bb.putShort(eo + 12, (short) McntExtDir.MBX2_VERSION);
        return raw;
    }

    /**
     * Compile-classpath regression test for #1232: every concrete {@link MarrowBlockBases} block
     * subclass must implement {@code LightConfigTarget} and override 26.4.1's
     * {@code getLightDampening} and {@code propagatesSkylightDown} through the shared
     * {@link MarrowBlock} helpers (without calling {@code getLightDampening} from
     * {@code propagatesSkylightDown}).
     */
    private static void testBlockBasesLightBytecode() throws Exception {
        ClassLoader cl = Mc264PillarHPr3Test.class.getClassLoader();
        ClassModel bb = parseClassResource(cl, "net/minecraft/world/level/block/state/BlockBehaviour");
        check(findMethod(bb, "getLightDampening", LIGHT_DAMPENING_DESC) != null,
            "26.4.1 BlockBehaviour.getLightDampening matches expected descriptor");
        check(findMethod(bb, "propagatesSkylightDown", PROPAGATES_SKYLIGHT_DESC) != null,
            "26.4.1 BlockBehaviour.propagatesSkylightDown matches expected descriptor");

        String targetIface = "com/marrow/mc264/MarrowBlockBases$LightConfigTarget";
        Set<String> refIfaces = Set.of(
            "com/marrow/mc264/MarrowBlockBases$MarrowBlockRef",
            "com/marrow/mc264/MarrowBlockBases$MarrowSignRef",
            "com/marrow/mc264/MarrowBlockBases$MarrowHangingSignRef",
            "com/marrow/mc264/MarrowBlockBases$MarrowSkullRef",
            "com/marrow/mc264/MarrowBlockBases$MarrowChestRef",
            "com/marrow/mc264/MarrowBlockBases$MarrowBarrelRef",
            "com/marrow/mc264/MarrowBlockBases$MarrowShulkerBoxRef"
        );

        ClassModel bases = parseClassResource(cl, "com/marrow/mc264/MarrowBlockBases");
        MethodModel createMm = findMethod(bases, "create", null);
        check(createMm != null && createMm.code().isPresent(), "MarrowBlockBases.create present for light");
        boolean createPacks = false;
        boolean createConfigures = false;
        for (CodeElement el : createMm.code().orElseThrow()) {
            if (el instanceof InvokeInstruction inv) {
                if (inv.opcode() == Opcode.INVOKESTATIC
                    && inv.owner().asInternalName().equals("com/marrow/mc264/MarrowBlock")
                    && inv.name().equalsString("packLightConfig")) {
                    createPacks = true;
                } else if (inv.opcode() == Opcode.INVOKEINTERFACE
                    && inv.owner().asInternalName().equals(targetIface)
                    && inv.name().equalsString("configureLight")
                    && inv.type().equalsString("(I)V")) {
                    createConfigures = true;
                }
            }
        }
        check(createPacks, "MarrowBlockBases.create calls MarrowBlock.packLightConfig");
        check(createConfigures, "MarrowBlockBases.create calls LightConfigTarget.configureLight");

        NestMembersAttribute nest = bases.findAttribute(Attributes.nestMembers()).orElse(null);
        check(nest != null, "MarrowBlockBases has NestMembers attribute for light");
        List<String> subclasses = new ArrayList<>();
        for (ClassEntry member : nest.nestMembers()) {
            String name = member.asInternalName();
            ClassModel cm = parseClassResource(cl, name);
            if (cm.flags().has(AccessFlag.INTERFACE) || cm.flags().has(AccessFlag.ABSTRACT)) {
                continue;
            }
            String superName = cm.superclass().map(ClassEntry::asInternalName).orElse("");
            boolean isRef = false;
            boolean isTarget = false;
            for (ClassEntry iface : cm.interfaces()) {
                String in = iface.asInternalName();
                if (refIfaces.contains(in)) isRef = true;
                if (targetIface.equals(in)) isTarget = true;
            }
            if (superName.equals("com/marrow/mc264/MarrowBlockBases$MarrowGrowingPlantHeadBlock")
                || superName.equals("com/marrow/mc264/MarrowBlockBases$MarrowGrowingPlantBodyBlock")
                || superName.equals("com/marrow/mc264/MarrowBlockBases$MarrowTorchBlock")
                || superName.equals("com/marrow/mc264/MarrowBlockBases$MarrowWallTorchBlock")
                || superName.equals("com/marrow/mc264/MarrowBlockBases$MarrowSlabBlock")) {
                check(findMethod(cm, "getLightDampening", LIGHT_DAMPENING_DESC) == null,
                    name + " inherits getLightDampening without overriding");
                check(findMethod(cm, "propagatesSkylightDown", PROPAGATES_SKYLIGHT_DESC) == null,
                    name + " inherits propagatesSkylightDown without overriding");
                subclasses.add(name);
                continue;
            }
            if (!isRef && !superName.startsWith("net/minecraft/world/level/block/")) {
                continue;
            }
            subclasses.add(name);
            check(isTarget, name + " implements LightConfigTarget");
            checkLightOverrideDelegates(cm, superName, name, "resolveBaseLightDampening", "resolveBasePropagatesSkylight");
        }
        int expectedLightSubclasses = McntDefs.BLOCK_BASE_MAX + 8;
        check(subclasses.size() == expectedLightSubclasses,
            "i1232: checked all " + expectedLightSubclasses + " MarrowBlockBases subclasses (got " + subclasses.size() + ")");

        ClassModel mb = parseClassResource(cl, "com/marrow/mc264/MarrowBlock");
        String mbSuper = mb.superclass().map(ClassEntry::asInternalName).orElse("");
        checkLightOverrideDelegates(mb, mbSuper, "com/marrow/mc264/MarrowBlock",
            "resolveLightDampening", "resolvePropagatesSkylight");
        for (String sub : List.of(
            "com/marrow/mc264/MarrowBlock$Waterlogged",
            "com/marrow/mc264/MarrowBlock$WaterloggedBonemealable",
            "com/marrow/mc264/MarrowBlock$BeaconBeam",
            "com/marrow/mc264/MarrowBlock$Bonemealable"
        )) {
            ClassModel scm = parseClassResource(cl, sub);
            check(findMethod(scm, "getLightDampening", LIGHT_DAMPENING_DESC) == null,
                sub + " inherits MarrowBlock.getLightDampening");
            check(findMethod(scm, "propagatesSkylightDown", PROPAGATES_SKYLIGHT_DESC) == null,
                sub + " inherits MarrowBlock.propagatesSkylightDown");
        }
    }

    private static void checkLightOverrideDelegates(
        ClassModel cm, String superName, String label, String dampenHelper, String skylightHelper
    ) {
        MethodModel dm = findMethod(cm, "getLightDampening", LIGHT_DAMPENING_DESC);
        check(dm != null && dm.code().isPresent(), label + " overrides getLightDampening");
        boolean callsDampenHelper = false;
        boolean callsDampenSuper = false;
        for (CodeElement el : dm.code().orElseThrow()) {
            if (el instanceof InvokeInstruction inv) {
                if (inv.opcode() == Opcode.INVOKESTATIC
                    && inv.owner().asInternalName().equals("com/marrow/mc264/MarrowBlock")
                    && inv.name().equalsString(dampenHelper)) {
                    callsDampenHelper = true;
                } else if (inv.opcode() == Opcode.INVOKESPECIAL
                    && inv.owner().asInternalName().equals(superName)
                    && inv.name().equalsString("getLightDampening")
                    && inv.type().equalsString(LIGHT_DAMPENING_DESC)) {
                    callsDampenSuper = true;
                }
            }
        }
        check(callsDampenHelper, label + ".getLightDampening calls MarrowBlock." + dampenHelper);
        check(callsDampenSuper, label + ".getLightDampening falls back to super.getLightDampening");

        MethodModel sm = findMethod(cm, "propagatesSkylightDown", PROPAGATES_SKYLIGHT_DESC);
        check(sm != null && sm.code().isPresent(), label + " overrides propagatesSkylightDown");
        boolean callsSkyHelper = false;
        boolean callsSkySuper = false;
        boolean callsDampen = false;
        for (CodeElement el : sm.code().orElseThrow()) {
            if (el instanceof InvokeInstruction inv) {
                if (inv.opcode() == Opcode.INVOKESTATIC
                    && inv.owner().asInternalName().equals("com/marrow/mc264/MarrowBlock")
                    && inv.name().equalsString(skylightHelper)) {
                    callsSkyHelper = true;
                } else if (inv.opcode() == Opcode.INVOKESPECIAL
                    && inv.owner().asInternalName().equals(superName)
                    && inv.name().equalsString("propagatesSkylightDown")
                    && inv.type().equalsString(PROPAGATES_SKYLIGHT_DESC)) {
                    callsSkySuper = true;
                } else if (inv.name().equalsString("getLightDampening")) {
                    callsDampen = true;
                }
            }
        }
        check(callsSkyHelper, label + ".propagatesSkylightDown calls MarrowBlock." + skylightHelper);
        check(callsSkySuper, label + ".propagatesSkylightDown falls back to super.propagatesSkylightDown");
        check(!callsDampen, label + ".propagatesSkylightDown does not call getLightDampening");
    }

    private static void checkAllStatesLight(Block block, boolean expectSky, int expectDampen, String label) {
        for (BlockState st : block.getStateDefinition().getPossibleStates()) {
            check(st.propagatesSkylightDown() == expectSky,
                label + " " + st + " cached propagatesSkylightDown expected " + expectSky
                    + " got " + st.propagatesSkylightDown());
            check(st.getLightDampening() == expectDampen,
                label + " " + st + " cached getLightDampening expected " + expectDampen
                    + " got " + st.getLightDampening());
        }
    }

    /**
     * Full-runtime regression test for #1232: {@code MBLX_HI_BLOCKS_LIGHT},
     * {@code MBLX_HI_HAS_LIGHT_DAMPENING} ({@code 0..15}), {@code MBX2_LIGHT_DAMPEN_FULL},
     * {@code MBLX_PROPAGATES_SKYLIGHT}, and {@code MBLX_LIGHT_DAMPEN_WHEN_ACTIVE} apply to
     * plain {@link MarrowBlock} and every {@link MarrowBlockBases} subclass before
     * {@code BlockStateBase.initCache()} runs.
     */
    private static void testBlockBasesLightBlocking() throws Exception {
        // BuiltInRegistries.BLOCK was unfrozen by testBlockExtrasDescKeyAndClientLanguage().
        HostCoreRuntime rt = new HostCoreRuntime(
            NativeBackend.create(), Files.createTempDirectory("mc264-i1232"),
            HostAbi.MC_26_4_1, true, false, true
        );
        try {
            rt.mergeExtBlockDefs(McntExtDir.parse(buildMbx2LightFullMcnt(
                "lb_test:mbx2_door", "lb_test:mbx2_trapdoor")));
            Mc264Adapter adapter = new Mc264Adapter(rt);
            Map<String, Block> local = new LinkedHashMap<>();
            BlockState air = Blocks.AIR.defaultBlockState();

            // 1. Plain MarrowBlock: MBLX_HI_BLOCKS_LIGHT (including with PROPAGATES_SKYLIGHT,
            //    lower explicit dampening, WATERLOGGED, BONEMEALABLE, and BLK_AIR).
            int damp2 = McntDefs.MBLX_HI_HAS_LIGHT_DAMPENING | (2 << McntDefs.MBLX_HI_LIGHT_DAMPENING_SHIFT);
            int damp3 = McntDefs.MBLX_HI_HAS_LIGHT_DAMPENING | (3 << McntDefs.MBLX_HI_LIGHT_DAMPENING_SHIFT);
            int damp0 = McntDefs.MBLX_HI_HAS_LIGHT_DAMPENING;
            int damp1 = McntDefs.MBLX_HI_HAS_LIGHT_DAMPENING | (1 << McntDefs.MBLX_HI_LIGHT_DAMPENING_SHIFT);
            int damp15 = McntDefs.MBLX_HI_HAS_LIGHT_DAMPENING | (15 << McntDefs.MBLX_HI_LIGHT_DAMPENING_SHIFT);

            MarrowBlock plainTinted = (MarrowBlock) adapter.registerBlockDef(
                lightBaseDef(400, "lb_test:plain_tinted", McntDefs.RENDER_TRANSLUCENT,
                    McntDefs.STATE_WATERLOGGED, McntDefs.BLK_TICKLESS, McntDefs.BlockBase.NONE,
                    McntDefs.MBLX_PROPAGATES_SKYLIGHT | McntDefs.MBLX_BONEMEALABLE,
                    McntDefs.MBLX_HI_BLOCKS_LIGHT | damp2),
                Identifier.parse("lb_test:plain_tinted"), null, local);
            local.put("lb_test:plain_tinted", plainTinted);
            checkAllStatesLight(plainTinted, false, 15, "i1232: plain_tinted");
            checkLightState(plainTinted, plainTinted.defaultBlockState(), false, 15, "i1232: plain_tinted direct");

            MarrowBlock plainAirDark = (MarrowBlock) adapter.registerBlockDef(
                lightBaseDef(401, "lb_test:plain_air_dark", McntDefs.RENDER_TRANSLUCENT,
                    0, McntDefs.BLK_AIR | McntDefs.BLK_TICKLESS, McntDefs.BlockBase.NONE,
                    0, McntDefs.MBLX_HI_BLOCKS_LIGHT),
                Identifier.parse("lb_test:plain_air_dark"), null, local);
            checkLightState(plainAirDark, plainAirDark.defaultBlockState(), false, 15, "i1232: plain_air_dark");

            MarrowBlock plainLeaf = (MarrowBlock) adapter.registerBlockDef(
                lightBaseDef(402, "lb_test:plain_leaf", McntDefs.RENDER_TRANSLUCENT,
                    0, McntDefs.BLK_TICKLESS, McntDefs.BlockBase.NONE,
                    McntDefs.MBLX_PROPAGATES_SKYLIGHT, damp1),
                Identifier.parse("lb_test:plain_leaf"), null, local);
            local.put("lb_test:plain_leaf", plainLeaf);
            checkLightState(plainLeaf, plainLeaf.defaultBlockState(), false, 1, "i1232: plain_leaf (1 beats skylight)");

            MarrowBlock plainZeroClear = (MarrowBlock) adapter.registerBlockDef(
                lightBaseDef(403, "lb_test:plain_zero_clear", McntDefs.RENDER_SOLID,
                    0, McntDefs.BLK_OPAQUE | McntDefs.BLK_TICKLESS, McntDefs.BlockBase.NONE,
                    McntDefs.MBLX_PROPAGATES_SKYLIGHT, damp0),
                Identifier.parse("lb_test:plain_zero_clear"), null, local);
            checkLightState(plainZeroClear, plainZeroClear.defaultBlockState(), true, 0, "i1232: plain_zero_clear");

            MarrowBlock plainZeroNoSky = (MarrowBlock) adapter.registerBlockDef(
                lightBaseDef(404, "lb_test:plain_zero_nosky", McntDefs.RENDER_SOLID,
                    0, McntDefs.BLK_OPAQUE | McntDefs.BLK_TICKLESS, McntDefs.BlockBase.NONE,
                    0, damp0),
                Identifier.parse("lb_test:plain_zero_nosky"), null, local);
            checkLightState(plainZeroNoSky, plainZeroNoSky.defaultBlockState(), false, 0, "i1232: plain_zero_nosky");

            MarrowBlock plain15 = (MarrowBlock) adapter.registerBlockDef(
                lightBaseDef(405, "lb_test:plain_15", McntDefs.RENDER_TRANSLUCENT,
                    0, McntDefs.BLK_TICKLESS, McntDefs.BlockBase.NONE, 0, damp15),
                Identifier.parse("lb_test:plain_15"), null, local);
            checkLightState(plain15, plain15.defaultBlockState(), false, 15, "i1232: plain_15");

            MarrowBlock plainActive3 = (MarrowBlock) adapter.registerBlockDef(
                lightBaseDef(406, "lb_test:plain_active_3", McntDefs.RENDER_TRANSLUCENT,
                    McntDefs.STATE_ACTIVE, McntDefs.BLK_TICKLESS, McntDefs.BlockBase.NONE,
                    McntDefs.MBLX_LIGHT_DAMPEN_WHEN_ACTIVE | McntDefs.MBLX_PROPAGATES_SKYLIGHT, damp3),
                Identifier.parse("lb_test:plain_active_3"), null, local);
            checkLightState(plainActive3, plainActive3.defaultBlockState().setValue(MarrowBlock.ACTIVE, Boolean.FALSE),
                false, 3, "i1232: plain_active_3 inactive");
            checkLightState(plainActive3, plainActive3.defaultBlockState().setValue(MarrowBlock.ACTIVE, Boolean.TRUE),
                false, 15, "i1232: plain_active_3 active");

            // 2. Every MBLB block base (1..=BLOCK_BASE_MAX): MBLX_HI_BLOCKS_LIGHT and explicit dampening 3.
            Set<Class<?>> seenClasses = new HashSet<>();
            Block tintedDoor = null;
            for (int kind = 1; kind <= McntDefs.BLOCK_BASE_MAX; kind++) {
                String fullId = "lb_test:full_" + kind;
                McntDefs.BlockDef fullDef = lightBaseDef(
                    420 + kind, fullId, McntDefs.RENDER_TRANSLUCENT, 0, McntDefs.BLK_TICKLESS,
                    EntityInsideRuntime.baseForKind(kind, "lb_test:full_", "lb_test:plain_tinted"),
                    McntDefs.MBLX_PROPAGATES_SKYLIGHT, McntDefs.MBLX_HI_BLOCKS_LIGHT);
                Block fullBlk = adapter.registerBlockDef(fullDef, Identifier.parse(fullId), null, local);
                local.put(fullId, fullBlk);
                seenClasses.add(fullBlk.getClass());
                if (kind == McntDefs.BLOCK_BASE_DOOR) tintedDoor = fullBlk;
                checkAllStatesLight(fullBlk, false, 15, "i1232: full " + fullBlk.getClass().getSimpleName());
                BlockState fDef = fullBlk.defaultBlockState();
                check(LightEngine.getLightDampeningInto(air, fDef, Direction.DOWN, fDef.getLightDampening()) == 15,
                    "i1232: LightEngine blocks downward light into " + fullBlk.getClass().getSimpleName());

                String partId = "lb_test:part_" + kind;
                McntDefs.BlockDef partDef = lightBaseDef(
                    480 + kind, partId, McntDefs.RENDER_TRANSLUCENT, 0, McntDefs.BLK_TICKLESS,
                    EntityInsideRuntime.baseForKind(kind, "lb_test:part_", "lb_test:plain_leaf"),
                    0, damp3);
                Block partBlk = adapter.registerBlockDef(partDef, Identifier.parse(partId), null, local);
                local.put(partId, partBlk);
                checkAllStatesLight(partBlk, false, 3, "i1232: damp3 " + partBlk.getClass().getSimpleName());
            }
            int waterParam = McntDefs.BLOCK_BASE_GROWING_PLANT_UP | McntDefs.BLOCK_BASE_GROWING_PLANT_IN_WATER;
            McntDefs.BlockDef[] waterFull = new McntDefs.BlockDef[] {
                lightBaseDef(460, "lb_test:full_whead", McntDefs.RENDER_TRANSLUCENT, 0, McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_GROWING_PLANT, 0, "lb_test:full_wbody", waterParam),
                    McntDefs.MBLX_PROPAGATES_SKYLIGHT, McntDefs.MBLX_HI_BLOCKS_LIGHT),
                lightBaseDef(461, "lb_test:full_wbody", McntDefs.RENDER_TRANSLUCENT, 0, McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_GROWING_PLANT_BODY, 0, "lb_test:full_whead", waterParam),
                    McntDefs.MBLX_PROPAGATES_SKYLIGHT, McntDefs.MBLX_HI_BLOCKS_LIGHT),
                lightBaseDef(462, "lb_test:full_wtorch", McntDefs.RENDER_TRANSLUCENT, 0, McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_TORCH, 0, "minecraft:flame", McntDefs.BLOCK_BASE_TORCH_WATERLOGGABLE),
                    McntDefs.MBLX_PROPAGATES_SKYLIGHT, McntDefs.MBLX_HI_BLOCKS_LIGHT),
                lightBaseDef(463, "lb_test:full_wwtorch", McntDefs.RENDER_TRANSLUCENT, 0, McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_WALL_TORCH, 0, "lb_test:full_wtorch", McntDefs.BLOCK_BASE_TORCH_WATERLOGGABLE),
                    McntDefs.MBLX_PROPAGATES_SKYLIGHT, McntDefs.MBLX_HI_BLOCKS_LIGHT),
                lightBaseDef(464, "lb_test:full_prail", McntDefs.RENDER_CUTOUT, 0, McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_RAIL, 0, "", McntDefs.RAIL_KIND_POWERED),
                    McntDefs.MBLX_PROPAGATES_SKYLIGHT, McntDefs.MBLX_HI_BLOCKS_LIGHT),
                lightBaseDef(465, "lb_test:full_drail", McntDefs.RENDER_CUTOUT, 0, McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_RAIL, 0, "", McntDefs.RAIL_KIND_DETECTOR),
                    McntDefs.MBLX_PROPAGATES_SKYLIGHT, McntDefs.MBLX_HI_BLOCKS_LIGHT),
                lightBaseDef(466, "lb_test:full_axslab", McntDefs.RENDER_SOLID, McntDefs.STATE_AXIS, McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_SLAB, 0, ""),
                    McntDefs.MBLX_PROPAGATES_SKYLIGHT, McntDefs.MBLX_HI_BLOCKS_LIGHT),
                lightBaseDef(467, "lb_test:full_fcslab", McntDefs.RENDER_SOLID, McntDefs.STATE_FACING, McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_SLAB, 0, ""),
                    McntDefs.MBLX_PROPAGATES_SKYLIGHT, McntDefs.MBLX_HI_BLOCKS_LIGHT),
            };
            for (McntDefs.BlockDef wd : waterFull) {
                Block wb = adapter.registerBlockDef(wd, Identifier.parse(wd.id()), null, local);
                local.put(wd.id(), wb);
                seenClasses.add(wb.getClass());
                checkAllStatesLight(wb, false, 15, "i1232: full " + wb.getClass().getSimpleName());
            }
            McntDefs.BlockDef[] waterPart = new McntDefs.BlockDef[] {
                lightBaseDef(520, "lb_test:part_whead", McntDefs.RENDER_TRANSLUCENT, 0, McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_GROWING_PLANT, 0, "lb_test:part_wbody", waterParam),
                    0, damp3),
                lightBaseDef(521, "lb_test:part_wbody", McntDefs.RENDER_TRANSLUCENT, 0, McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_GROWING_PLANT_BODY, 0, "lb_test:part_whead", waterParam),
                    0, damp3),
                lightBaseDef(522, "lb_test:part_wtorch", McntDefs.RENDER_TRANSLUCENT, 0, McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_TORCH, 0, "minecraft:flame", McntDefs.BLOCK_BASE_TORCH_WATERLOGGABLE),
                    0, damp3),
                lightBaseDef(523, "lb_test:part_wwtorch", McntDefs.RENDER_TRANSLUCENT, 0, McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_WALL_TORCH, 0, "lb_test:part_wtorch", McntDefs.BLOCK_BASE_TORCH_WATERLOGGABLE),
                    0, damp3),
            };
            for (McntDefs.BlockDef wd : waterPart) {
                Block wb = adapter.registerBlockDef(wd, Identifier.parse(wd.id()), null, local);
                local.put(wd.id(), wb);
                checkAllStatesLight(wb, false, 3, "i1232: damp3 " + wb.getClass().getSimpleName());
            }
            Set<Class<?>> expectedClasses = new HashSet<>();
            for (Class<?> dc : MarrowBlockBases.class.getDeclaredClasses()) {
                if (Block.class.isAssignableFrom(dc)) {
                    expectedClasses.add(dc);
                }
            }
            check(expectedClasses.size() == McntDefs.BLOCK_BASE_MAX + 8 && seenClasses.equals(expectedClasses),
                "i1232: exercised every MarrowBlockBases Block subclass (" + seenClasses.size() + ")");

            // 3. Unflagged translucent door, trapdoor, pane, slab, and stairs keep vanilla skylight (stained glass).
            int[] clearKinds = {
                McntDefs.BLOCK_BASE_DOOR,
                McntDefs.BLOCK_BASE_TRAPDOOR,
                McntDefs.BLOCK_BASE_PANE,
                McntDefs.BLOCK_BASE_SLAB,
                McntDefs.BLOCK_BASE_STAIRS
            };
            Block clearDoor = null;
            for (int kind : clearKinds) {
                String cid = "lb_test:clear_" + kind;
                McntDefs.BlockDef cdef = lightBaseDef(
                    540 + kind, cid, McntDefs.RENDER_TRANSLUCENT, 0, McntDefs.BLK_TICKLESS,
                    EntityInsideRuntime.baseForKind(kind, "lb_test:clear_", "lb_test:plain_leaf"),
                    0, 0);
                Block cblk = adapter.registerBlockDef(cdef, Identifier.parse(cid), null, local);
                if (kind == McntDefs.BLOCK_BASE_DOOR) clearDoor = cblk;
                BlockState cs = cblk.defaultBlockState();
                check(cs.propagatesSkylightDown() && cs.getLightDampening() == 0,
                    "i1232: unflagged translucent kind=" + kind + " keeps vanilla skylight=true, dampen=0");
            }
            check(tintedDoor != null && clearDoor != null
                && LightEngine.hasDifferentLightProperties(clearDoor.defaultBlockState(), tintedDoor.defaultBlockState()),
                "i1232: tinted door differs from clear door in LightEngine");

            // 4. Explicit dampening 0 and MBLX_PROPAGATES_SKYLIGHT on opaque/full bases and waterlogged slab.
            Block clearPillar = adapter.registerBlockDef(
                lightBaseDef(570, "lb_test:clear_pillar", McntDefs.RENDER_SOLID, 0,
                    McntDefs.BLK_OPAQUE | McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_PILLAR, 0, ""),
                    McntDefs.MBLX_PROPAGATES_SKYLIGHT, damp0),
                Identifier.parse("lb_test:clear_pillar"), null, local);
            checkAllStatesLight(clearPillar, true, 0, "i1232: clear_pillar");

            Block clearShulker = adapter.registerBlockDef(
                lightBaseDef(571, "lb_test:clear_shulker", McntDefs.RENDER_TRANSLUCENT, 0,
                    McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_SHULKER_BOX, 0, ""),
                    McntDefs.MBLX_PROPAGATES_SKYLIGHT, damp0),
                Identifier.parse("lb_test:clear_shulker"), null, local);
            checkAllStatesLight(clearShulker, true, 0, "i1232: clear_shulker");

            Block clearSlab = adapter.registerBlockDef(
                lightBaseDef(572, "lb_test:clear_slab", McntDefs.RENDER_SOLID, 0,
                    McntDefs.BLK_OPAQUE | McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_SLAB, 0, ""),
                    McntDefs.MBLX_PROPAGATES_SKYLIGHT, damp0),
                Identifier.parse("lb_test:clear_slab"), null, local);
            for (BlockState st : clearSlab.getStateDefinition().getPossibleStates()) {
                boolean wl = Boolean.TRUE.equals(st.getValue(BlockStateProperties.WATERLOGGED));
                check(st.propagatesSkylightDown() == !wl && st.getLightDampening() == 0,
                    "i1232: clear_slab " + st + " skylight=" + (!wl) + " dampen=0");
            }

            // 5. MBLX_LIGHT_DAMPEN_WHEN_ACTIVE on a base without active/opaque returns 0 (or explicit dampening).
            Block activePillar0 = adapter.registerBlockDef(
                lightBaseDef(573, "lb_test:active_pillar_0", McntDefs.RENDER_SOLID, 0,
                    McntDefs.BLK_OPAQUE | McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_PILLAR, 0, ""),
                    McntDefs.MBLX_LIGHT_DAMPEN_WHEN_ACTIVE, 0),
                Identifier.parse("lb_test:active_pillar_0"), null, local);
            check(activePillar0.defaultBlockState().getLightDampening() == 0,
                "i1232: active_pillar_0 dampen=0");

            int damp4 = McntDefs.MBLX_HI_HAS_LIGHT_DAMPENING | (4 << McntDefs.MBLX_HI_LIGHT_DAMPENING_SHIFT);
            Block activePillar4 = adapter.registerBlockDef(
                lightBaseDef(574, "lb_test:active_pillar_4", McntDefs.RENDER_SOLID, 0,
                    McntDefs.BLK_OPAQUE | McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_PILLAR, 0, ""),
                    McntDefs.MBLX_LIGHT_DAMPEN_WHEN_ACTIVE, damp4),
                Identifier.parse("lb_test:active_pillar_4"), null, local);
            checkAllStatesLight(activePillar4, false, 4, "i1232: active_pillar_4");

            // 6. Existing MBX2_LIGHT_DAMPEN_FULL also applies to block bases (door and trapdoor).
            Block mbx2Door = adapter.registerBlockDef(
                lightBaseDef(575, "lb_test:mbx2_door", McntDefs.RENDER_TRANSLUCENT, 0,
                    McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_DOOR, 0, ""), 0, 0),
                Identifier.parse("lb_test:mbx2_door"), null, local);
            checkAllStatesLight(mbx2Door, false, 15, "i1232: mbx2_door");

            Block mbx2Trap = adapter.registerBlockDef(
                lightBaseDef(576, "lb_test:mbx2_trapdoor", McntDefs.RENDER_TRANSLUCENT, 0,
                    McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_TRAPDOOR, 0, ""), 0, 0),
                Identifier.parse("lb_test:mbx2_trapdoor"), null, local);
            checkAllStatesLight(mbx2Trap, false, 15, "i1232: mbx2_trapdoor");

            // 7. MarrowBlockBases.create with runtime == null still applies MBLX_HI_BLOCKS_LIGHT before initCache().
            ResourceKey<Block> nullRtKey = ResourceKey.create(Registries.BLOCK, Identifier.parse("lb_test:null_rt_door"));
            McntDefs.BlockDef nullRtDef = lightBaseDef(
                577, "lb_test:null_rt_door", McntDefs.RENDER_TRANSLUCENT, 0, McntDefs.BLK_TICKLESS,
                new McntDefs.BlockBase(McntDefs.BLOCK_BASE_DOOR, 0, ""), 0, McntDefs.MBLX_HI_BLOCKS_LIGHT);
            Block nullRtDoor = MarrowBlockBases.create(
                nullRtDef, BlockBehaviour.Properties.of().noOcclusion().setId(nullRtKey), null, null);
            Registry.register(BuiltInRegistries.BLOCK, nullRtKey, nullRtDoor);
            for (BlockState st : nullRtDoor.getStateDefinition().getPossibleStates()) {
                st.initCache();
            }
            checkAllStatesLight(nullRtDoor, false, 15, "i1232: null_rt_door");

            // 8. #1291: every 26.4.1 NoteBlockInstrument (0..=26), BASS short form, explicit HARP override,
            //    BlockBase coverage (slab, pane, skull override), and invalid-ID handling.
            var allInst = net.minecraft.world.level.block.state.properties.NoteBlockInstrument.values();
            check(allInst.length == McntDefs.NOTE_INSTRUMENT_MAX + 1,
                "i1291: 26.4.1 NoteBlockInstrument count matches NOTE_INSTRUMENT_MAX + 1 (got " + allInst.length + ")");
            Set<net.minecraft.world.level.block.state.properties.NoteBlockInstrument> mapped = new HashSet<>();
            for (int id = 0; id <= McntDefs.NOTE_INSTRUMENT_MAX; id++) {
                var want = Mc264CraftBlockOps.resolveNoteInstrument(id);
                check(want != null && mapped.add(want), "i1291: unique mapping for instrument " + id);
                check(want.worksAboveNoteBlock() == (id >= McntDefs.NOTE_INSTRUMENT_ZOMBIE),
                    "i1291: worksAboveNoteBlock matches for instrument " + id + " (" + want + ")");
                int hi = McntDefs.MBLX_HI_HAS_INSTRUMENT | (id << McntDefs.MBLX_HI_INSTRUMENT_SHIFT);
                String bid = "lb_test:inst_" + id;
                Block blk = adapter.registerBlockDef(
                    lightBaseDef(600 + id, bid, McntDefs.RENDER_SOLID, 0, McntDefs.BLK_TICKLESS,
                        McntDefs.BlockBase.NONE, 0, hi),
                    Identifier.parse(bid), null, local);
                check(blk.defaultBlockState().instrument() == want,
                    "i1291: plain block instrument " + id + " == " + want);
            }
            check(mapped.size() == allInst.length, "i1291: explicit switch covers every 26.4.1 NoteBlockInstrument");
            check(Mc264CraftBlockOps.resolveNoteInstrument(-1) == null
                    && Mc264CraftBlockOps.resolveNoteInstrument(27) == null
                    && Mc264CraftBlockOps.resolveNoteInstrument(31) == null,
                "i1291: resolveNoteInstrument returns null for out-of-range IDs");

            // Spot-check named constants, BASS short form, explicit HARP override, and BlockBase targets.
            var NBI = net.minecraft.world.level.block.state.properties.NoteBlockInstrument.class;
            check(Mc264CraftBlockOps.resolveNoteInstrument(McntDefs.NOTE_INSTRUMENT_BASEDRUM)
                    == Enum.valueOf(NBI, "BASEDRUM")
                && Mc264CraftBlockOps.resolveNoteInstrument(McntDefs.NOTE_INSTRUMENT_HAT)
                    == Enum.valueOf(NBI, "HAT")
                && Mc264CraftBlockOps.resolveNoteInstrument(McntDefs.NOTE_INSTRUMENT_TRUMPET)
                    == Enum.valueOf(NBI, "TRUMPET")
                && Mc264CraftBlockOps.resolveNoteInstrument(McntDefs.NOTE_INSTRUMENT_TRUMPET_OXIDIZED)
                    == Enum.valueOf(NBI, "TRUMPET_OXIDIZED")
                && Mc264CraftBlockOps.resolveNoteInstrument(McntDefs.NOTE_INSTRUMENT_TRUMPET_WEATHERED)
                    == Enum.valueOf(NBI, "TRUMPET_WEATHERED")
                && Mc264CraftBlockOps.resolveNoteInstrument(McntDefs.NOTE_INSTRUMENT_CUSTOM_HEAD)
                    == Enum.valueOf(NBI, "CUSTOM_HEAD"),
                "i1291: explicit switch matches named 26.4.1 constants");
            Block bassShort = adapter.registerBlockDef(
                lightBaseDef(640, "lb_test:inst_bass_short", McntDefs.RENDER_SOLID, 0, McntDefs.BLK_TICKLESS,
                    McntDefs.BlockBase.NONE, McntDefs.MBLX_INSTRUMENT_BASS, 0),
                Identifier.parse("lb_test:inst_bass_short"), null, local);
            Block harpOverBass = adapter.registerBlockDef(
                lightBaseDef(641, "lb_test:inst_harp_over_bass", McntDefs.RENDER_SOLID, 0, McntDefs.BLK_TICKLESS,
                    McntDefs.BlockBase.NONE, McntDefs.MBLX_INSTRUMENT_BASS,
                    McntDefs.MBLX_HI_HAS_INSTRUMENT | (McntDefs.NOTE_INSTRUMENT_HARP << McntDefs.MBLX_HI_INSTRUMENT_SHIFT)),
                Identifier.parse("lb_test:inst_harp_over_bass"), null, local);
            Block stoneSlab = adapter.registerBlockDef(
                lightBaseDef(642, "lb_test:inst_slab", McntDefs.RENDER_SOLID, 0, McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_SLAB, 0, ""), 0,
                    McntDefs.MBLX_HI_HAS_INSTRUMENT | (McntDefs.NOTE_INSTRUMENT_BASEDRUM << McntDefs.MBLX_HI_INSTRUMENT_SHIFT)),
                Identifier.parse("lb_test:inst_slab"), null, local);
            Block glassPane = adapter.registerBlockDef(
                lightBaseDef(643, "lb_test:inst_pane", McntDefs.RENDER_TRANSLUCENT, 0, McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_PANE, 0, ""), 0,
                    McntDefs.MBLX_HI_HAS_INSTRUMENT | (McntDefs.NOTE_INSTRUMENT_HAT << McntDefs.MBLX_HI_INSTRUMENT_SHIFT)),
                Identifier.parse("lb_test:inst_pane"), null, local);
            Block skullDefault = adapter.registerBlockDef(
                lightBaseDef(644, "lb_test:inst_skull_def", McntDefs.RENDER_SOLID, 0, McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_SKULL, 0, ""), 0, 0),
                Identifier.parse("lb_test:inst_skull_def"), null, local);
            Block skullOverride = adapter.registerBlockDef(
                lightBaseDef(645, "lb_test:inst_skull_ov", McntDefs.RENDER_SOLID, 0, McntDefs.BLK_TICKLESS,
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_SKULL, 0, ""), 0,
                    McntDefs.MBLX_HI_HAS_INSTRUMENT | (McntDefs.NOTE_INSTRUMENT_ZOMBIE << McntDefs.MBLX_HI_INSTRUMENT_SHIFT)),
                Identifier.parse("lb_test:inst_skull_ov"), null, local);
            check(bassShort.defaultBlockState().instrument() == net.minecraft.world.level.block.state.properties.NoteBlockInstrument.BASS
                && harpOverBass.defaultBlockState().instrument() == net.minecraft.world.level.block.state.properties.NoteBlockInstrument.HARP
                && stoneSlab.defaultBlockState().instrument() == net.minecraft.world.level.block.state.properties.NoteBlockInstrument.BASEDRUM
                && glassPane.defaultBlockState().instrument() == net.minecraft.world.level.block.state.properties.NoteBlockInstrument.HAT
                && skullDefault.defaultBlockState().instrument() == net.minecraft.world.level.block.state.properties.NoteBlockInstrument.CUSTOM_HEAD
                && skullOverride.defaultBlockState().instrument() == net.minecraft.world.level.block.state.properties.NoteBlockInstrument.ZOMBIE,
                "i1291: BASS short form, explicit HARP override, and BlockBase instruments (slab/pane/skull)");

            // 9. #1354: MEXT/MBCI per-state pick-block clone items (int, non-zero min int, bool 0=false/1=true,
            //    enum, lazy mod item, warn-once missing/prop/index, clone_item_hash fallback, BlockBase, MBX1).
            {
                Mc264CraftBlockOps.clearStateCloneItems();
                String potId = "lb_test:hanging_pot";
                String shiftId = "lb_test:shifted_pot";
                String boolId = "lb_test:bool_pot";
                String enumId = "lb_test:enum_pot";
                String badPropId = "lb_test:bad_prop_pot";
                String cropId = "lb_test:ci_crop";
                String barrelId = "lb_test:ci_barrel";
                String lateItemId = "lb_test:late_flower";
                long hPot = Xxh64.hash(potId);
                long hShift = Xxh64.hash(shiftId);
                long hBool = Xxh64.hash(boolId);
                long hEnum = Xxh64.hash(enumId);
                long hBadProp = Xxh64.hash(badPropId);
                long hCrop = Xxh64.hash(cropId);
                long hBarrel = Xxh64.hash(barrelId);

                var ep = com.marrow.hostcore.McntExtDir.Parsed.EMPTY;
                var ciDefs = new com.marrow.hostcore.McntExtDir.BlockCloneItemDef[] {
                    new com.marrow.hostcore.McntExtDir.BlockCloneItemDef(hPot, "flower", 1, "minecraft:rose_bush"),
                    new com.marrow.hostcore.McntExtDir.BlockCloneItemDef(hPot, "flower", 2, lateItemId),
                    new com.marrow.hostcore.McntExtDir.BlockCloneItemDef(hPot, "flower", 25, "minecraft:peony"),
                    new com.marrow.hostcore.McntExtDir.BlockCloneItemDef(hPot, "flower", 30, "minecraft:cactus"),
                    new com.marrow.hostcore.McntExtDir.BlockCloneItemDef(hShift, "level", 0, "minecraft:poppy"),
                    new com.marrow.hostcore.McntExtDir.BlockCloneItemDef(hShift, "level", 2, "minecraft:dandelion"),
                    new com.marrow.hostcore.McntExtDir.BlockCloneItemDef(hBool, "filled", 1, "minecraft:allium"),
                    new com.marrow.hostcore.McntExtDir.BlockCloneItemDef(hEnum, "plant", 1, "minecraft:fern"),
                    new com.marrow.hostcore.McntExtDir.BlockCloneItemDef(hEnum, "plant", 2, "minecraft:moss_block"),
                    new com.marrow.hostcore.McntExtDir.BlockCloneItemDef(hBadProp, "nope", 0, "minecraft:poppy"),
                    new com.marrow.hostcore.McntExtDir.BlockCloneItemDef(hCrop, "age", 3, "minecraft:wheat"),
                    new com.marrow.hostcore.McntExtDir.BlockCloneItemDef(hBarrel, "open", 1, "minecraft:cod"),
                };
                rt.mergeExtBlockDefs(new com.marrow.hostcore.McntExtDir.Parsed(
                    ep.entries(), ep.gameEvents(), ep.spawnEggs(), ep.projExtras(), ep.itemExt2(), ep.itemAttrMods(),
                    ep.skulls(), ep.smithingTemplates(), ep.blockTints(), ep.blockAnimParticles(), ep.blockTintProcs(),
                    ep.spawnPlacements(), ep.zombies(), ep.blockExt2(), ep.poiTypes(), ep.villagerProfs(),
                    ep.potions(), ep.entityExts(), ep.vanillaBlockLights(), ep.blockOpenSounds(), ciDefs, ep.beaconEffects(), ep.blockModels(), ep.stackClicks(), ep.toolChanges(), ep.raiders(), ep.villagerThreats(), ep.itemUses(), ep.itemBreaks(), ep.itemModels(), ep.blockComparatorProps(), ep.entitySounds(), ep.entityAdds(), ep.trimMaterialIcons(), ep.blockSignalProps(), ep.plantSupports(), ep.intComponents(), ep.itemIntCompDefaults(), ep.blockShapeAliases(), ep.blockHeldOutlines()));

                var flowerPropDef = new McntDefs.StatePropDef(0, "lb_test:flower", "flower", Xxh64.hash("lb_test:flower"),
                    McntDefs.PROP_INT, 5, 26, 0, 0, List.of());
                var levelPropDef = new McntDefs.StatePropDef(1, "lb_test:level", "level", Xxh64.hash("lb_test:level"),
                    McntDefs.PROP_INT, 2, 3, 1, 0, List.of());
                var filledPropDef = new McntDefs.StatePropDef(2, "lb_test:filled", "filled", Xxh64.hash("lb_test:filled"),
                    McntDefs.PROP_BOOL, 1, 2, 0, 0, List.of());
                var plantPropDef = new McntDefs.StatePropDef(3, "lb_test:plant", "plant", Xxh64.hash("lb_test:plant"),
                    McntDefs.PROP_ENUM, 2, 3, 0, 0, List.of("none", "fern", "moss"));

                var potEx = new McntDefs.BlockExtras(
                    0, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, Xxh64.hash("minecraft:flower_pot"), "", "", 0);
                MarrowBlock potBlk = (MarrowBlock) adapter.registerBlockDef(
                    new McntDefs.BlockDef(660, potId, hPot, 0.5f, 0.5f, 0, 0, McntDefs.RENDER_CUTOUT, 0, 0,
                        McntDefs.BLK_TICKLESS, 0, 0, 0, McntDefs.BlockBase.NONE, List.of(flowerPropDef), 0, potEx),
                    Identifier.parse(potId), null, local);
                MarrowBlock shiftBlk = (MarrowBlock) adapter.registerBlockDef(
                    new McntDefs.BlockDef(661, shiftId, hShift, 0.5f, 0.5f, 0, 0, McntDefs.RENDER_CUTOUT, 0, 0,
                        McntDefs.BLK_TICKLESS, 0, 0, 0, McntDefs.BlockBase.NONE, List.of(levelPropDef), 0, McntDefs.BlockExtras.NONE),
                    Identifier.parse(shiftId), null, local);
                MarrowBlock boolBlk = (MarrowBlock) adapter.registerBlockDef(
                    new McntDefs.BlockDef(662, boolId, hBool, 0.5f, 0.5f, 0, 0, McntDefs.RENDER_CUTOUT, 0, 0,
                        McntDefs.BLK_TICKLESS, 0, 0, 0, McntDefs.BlockBase.NONE, List.of(filledPropDef), 0, McntDefs.BlockExtras.NONE),
                    Identifier.parse(boolId), null, local);
                MarrowBlock enumBlk = (MarrowBlock) adapter.registerBlockDef(
                    new McntDefs.BlockDef(663, enumId, hEnum, 0.5f, 0.5f, 0, 0, McntDefs.RENDER_CUTOUT, 0, 0,
                        McntDefs.BLK_TICKLESS, 0, 0, 0, McntDefs.BlockBase.NONE, List.of(plantPropDef), 0, McntDefs.BlockExtras.NONE),
                    Identifier.parse(enumId), null, local);
                Block badPropBlk = adapter.registerBlockDef(
                    lightBaseDef(664, badPropId, McntDefs.RENDER_SOLID, 0, McntDefs.BLK_TICKLESS, McntDefs.BlockBase.NONE, 0, 0),
                    Identifier.parse(badPropId), null, local);
                Block cropBlk = adapter.registerBlockDef(
                    lightBaseDef(665, cropId, McntDefs.RENDER_CUTOUT, 0, McntDefs.BLK_TICKLESS,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_CROP, 0, "minecraft:wheat_seeds", 3), 0, 0),
                    Identifier.parse(cropId), null, local);
                Block barrelBlk = adapter.registerBlockDef(
                    lightBaseDef(666, barrelId, McntDefs.RENDER_SOLID, 0, McntDefs.BLK_TICKLESS,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_BARREL, 0, "", 0), 0, 0),
                    Identifier.parse(barrelId), null, local);

                check(!Mc264CraftBlockOps.hasStateCloneItems(badPropBlk), "i1354: unknown prop skipped");

                // #1765: MEXT/MBCP state-property comparator tables on MarrowBlock (no BLK_HAS_COMPARATOR).
                {
                    String cakeId = "lb_test:mbcp_cake";
                    String caulId = "lb_test:mbcp_caul";
                    String jarId = "lb_test:mbcp_jar";
                    String binId = "lb_test:mbcp_bin";
                    String lampId = "lb_test:mbcp_lamp";
                    String badLenId = "lb_test:mbcp_badlen";
                    long hCake = Xxh64.hash(cakeId);
                    long hCaul = Xxh64.hash(caulId);
                    long hJar = Xxh64.hash(jarId);
                    long hBin = Xxh64.hash(binId);
                    long hLamp = Xxh64.hash(lampId);
                    long hBadLen = Xxh64.hash(badLenId);
                    var cpDefs = new com.marrow.hostcore.McntExtDir.BlockComparatorPropDef[] {
                        new com.marrow.hostcore.McntExtDir.BlockComparatorPropDef(hCake, "bites", new byte[] { 14, 12, 10, 8, 6, 4, 2 }),
                        new com.marrow.hostcore.McntExtDir.BlockComparatorPropDef(hCaul, "level", new byte[] { 1, 2, 3 }),
                        new com.marrow.hostcore.McntExtDir.BlockComparatorPropDef(hJar, "filled", new byte[] { 0, 15 }),
                        new com.marrow.hostcore.McntExtDir.BlockComparatorPropDef(hBin, "plant", new byte[] { 0, 7, 13 }),
                        new com.marrow.hostcore.McntExtDir.BlockComparatorPropDef(hLamp, "lit", new byte[] { 0, 9 }),
                        new com.marrow.hostcore.McntExtDir.BlockComparatorPropDef(hBadLen, "lit", new byte[] { 0, 5, 9 }),
                    };
                    rt.mergeExtBlockDefs(new com.marrow.hostcore.McntExtDir.Parsed(
                        ep.entries(), ep.gameEvents(), ep.spawnEggs(), ep.projExtras(), ep.itemExt2(), ep.itemAttrMods(),
                        ep.skulls(), ep.smithingTemplates(), ep.blockTints(), ep.blockAnimParticles(), ep.blockTintProcs(),
                        ep.spawnPlacements(), ep.zombies(), ep.blockExt2(), ep.poiTypes(), ep.villagerProfs(),
                        ep.potions(), ep.entityExts(), ep.vanillaBlockLights(), ep.blockOpenSounds(), ep.blockCloneItems(),
                        ep.beaconEffects(), ep.blockModels(), ep.stackClicks(), ep.toolChanges(), ep.raiders(),
                        ep.villagerThreats(), ep.itemUses(), ep.itemBreaks(), ep.itemModels(), cpDefs, ep.entitySounds(), ep.entityAdds(), ep.trimMaterialIcons(), ep.blockSignalProps(), ep.plantSupports(), ep.intComponents(), ep.itemIntCompDefaults(), ep.blockShapeAliases(), ep.blockHeldOutlines()));
                    var bitesPropDef = new McntDefs.StatePropDef(4, "lb_test:bites", "bites", Xxh64.hash("lb_test:bites"),
                        McntDefs.PROP_INT, 3, 7, 0, 0, List.of());
                    MarrowBlock cakeBlk = (MarrowBlock) adapter.registerBlockDef(
                        new McntDefs.BlockDef(667, cakeId, hCake, 0.5f, 0.5f, 0, 0, McntDefs.RENDER_SOLID, 0, 0,
                            McntDefs.BLK_TICKLESS, 0, 0, 0, McntDefs.BlockBase.NONE, List.of(bitesPropDef), 0, McntDefs.BlockExtras.NONE),
                        Identifier.parse(cakeId), null, local);
                    MarrowBlock caulBlk = (MarrowBlock) adapter.registerBlockDef(
                        new McntDefs.BlockDef(668, caulId, hCaul, 0.5f, 0.5f, 0, 0, McntDefs.RENDER_SOLID, 0, 0,
                            McntDefs.BLK_TICKLESS, 0, 0, 0, McntDefs.BlockBase.NONE, List.of(levelPropDef), 0, McntDefs.BlockExtras.NONE),
                        Identifier.parse(caulId), null, local);
                    MarrowBlock jarBlk = (MarrowBlock) adapter.registerBlockDef(
                        new McntDefs.BlockDef(669, jarId, hJar, 0.5f, 0.5f, 0, 0, McntDefs.RENDER_SOLID, 0, 0,
                            McntDefs.BLK_TICKLESS, 0, 0, 0, McntDefs.BlockBase.NONE, List.of(filledPropDef), 0, McntDefs.BlockExtras.NONE),
                        Identifier.parse(jarId), null, local);
                    MarrowBlock binBlk = (MarrowBlock) adapter.registerBlockDef(
                        new McntDefs.BlockDef(670, binId, hBin, 0.5f, 0.5f, 0, 0, McntDefs.RENDER_SOLID, 0, 0,
                            McntDefs.BLK_TICKLESS, 0, 0, 0, McntDefs.BlockBase.NONE, List.of(plantPropDef), 0, McntDefs.BlockExtras.NONE),
                        Identifier.parse(binId), null, local);
                    MarrowBlock lampBlk = (MarrowBlock) adapter.registerBlockDef(
                        new McntDefs.BlockDef(671, lampId, hLamp, 0.5f, 0.5f, 0, 0, McntDefs.RENDER_SOLID, 0, McntDefs.STATE_LIT, McntDefs.BLK_TICKLESS, 0, 0, 0, McntDefs.BlockBase.NONE, List.of(), 0, McntDefs.BlockExtras.NONE),
                        Identifier.parse(lampId), null, local);
                    MarrowBlock badLenBlk = (MarrowBlock) adapter.registerBlockDef(
                        new McntDefs.BlockDef(672, badLenId, hBadLen, 0.5f, 0.5f, 0, 0, McntDefs.RENDER_SOLID, 0, McntDefs.STATE_LIT, McntDefs.BLK_TICKLESS, 0, 0, 0, McntDefs.BlockBase.NONE, List.of(), 0, McntDefs.BlockExtras.NONE),
                        Identifier.parse(badLenId), null, local);

                    check(cakeBlk.hasComparatorProp() && cakeBlk.defaultBlockState().hasAnalogOutputSignal(),
                        "i1765: hasAnalogOutputSignal true without BLK_HAS_COMPARATOR");
                    check(!badLenBlk.hasComparatorProp() && !badLenBlk.defaultBlockState().hasAnalogOutputSignal(),
                        "i1765: mismatched MBCP length ignored");
                    var bitesP = (net.minecraft.world.level.block.state.properties.IntegerProperty) cakeBlk.getStateDefinition().getProperty("bites");
                    var c0 = cakeBlk.defaultBlockState().setValue(bitesP, 0);
                    var c3 = cakeBlk.defaultBlockState().setValue(bitesP, 3);
                    var c6 = cakeBlk.defaultBlockState().setValue(bitesP, 6);
                    check(cakeBlk.getAnalogOutputSignal(c0, null, BlockPos.ZERO, net.minecraft.core.Direction.NORTH) == 14, "i1765: cake bites=0 -> 14");
                    check(cakeBlk.getAnalogOutputSignal(c3, null, BlockPos.ZERO, net.minecraft.core.Direction.NORTH) == 8, "i1765: cake bites=3 -> 8");
                    check(cakeBlk.getAnalogOutputSignal(c6, null, BlockPos.ZERO, net.minecraft.core.Direction.NORTH) == 2, "i1765: cake bites=6 -> 2");
                    // Explicit comparator_set (1..15) wins; 0 clears back to MBCP table.
                    rt.setEmittedComparator(0, 5, 64, 5, 11, cakeBlk.defId());
                    check(cakeBlk.resolveAnalogOutputSignal(c6, 0, 5, 64, 5) == 11, "i1765: comparator_set override wins");
                    rt.setEmittedComparator(0, 5, 64, 5, 0, cakeBlk.defId());
                    check(cakeBlk.resolveAnalogOutputSignal(c6, 0, 5, 64, 5) == 2, "i1765: comparator_set 0 clears back to table");
                    // Shifted int (min=1), bool (0=false, 1=true), enum (declared order), and built-in STATE_LIT.
                    var clp = (net.minecraft.world.level.block.state.properties.IntegerProperty) caulBlk.getStateDefinition().getProperty("level");
                    check(caulBlk.comparatorPropSignal(caulBlk.defaultBlockState().setValue(clp, 1)) == 1
                        && caulBlk.comparatorPropSignal(caulBlk.defaultBlockState().setValue(clp, 3)) == 3, "i1765: shifted int");
                    var jbp = (net.minecraft.world.level.block.state.properties.BooleanProperty) jarBlk.getStateDefinition().getProperty("filled");
                    check(jarBlk.comparatorPropSignal(jarBlk.defaultBlockState().setValue(jbp, false)) == 0
                        && jarBlk.comparatorPropSignal(jarBlk.defaultBlockState().setValue(jbp, true)) == 15, "i1765: bool");
                    var bep = (MarrowBlock.MarrowEnumProperty) binBlk.getStateDefinition().getProperty("plant");
                    check(binBlk.comparatorPropSignal(binBlk.defaultBlockState().setValue(bep, "none")) == 0
                        && binBlk.comparatorPropSignal(binBlk.defaultBlockState().setValue(bep, "fern")) == 7
                        && binBlk.comparatorPropSignal(binBlk.defaultBlockState().setValue(bep, "moss")) == 13, "i1765: enum");
                    check(lampBlk.comparatorPropSignal(lampBlk.defaultBlockState().setValue(
                            net.minecraft.world.level.block.state.properties.BlockStateProperties.LIT, false)) == 0
                        && lampBlk.comparatorPropSignal(lampBlk.defaultBlockState().setValue(
                            net.minecraft.world.level.block.state.properties.BlockStateProperties.LIT, true)) == 9, "i1765: built-in STATE_LIT");
                }

                // #1884: MEXT/MBSP state-property sided weak/strong redstone signal tables on MarrowBlock.
                {
                    // Verify unrotateFaceToNorth matches Msh2ShapeReader.rotateFacing for all 6x6 (facing, localFace) pairs.
                    double[][] faceSlabs = {
                        { 0.25, 0.0, 0.25, 0.75, 0.125, 0.75 }, // DOWN (0)
                        { 0.25, 0.875, 0.25, 0.75, 1.0, 0.75 }, // UP (1)
                        { 0.25, 0.25, 0.0, 0.75, 0.75, 0.125 }, // NORTH (2)
                        { 0.25, 0.25, 0.875, 0.75, 0.75, 1.0 }, // SOUTH (3)
                        { 0.0, 0.25, 0.25, 0.125, 0.75, 0.75 }, // WEST (4)
                        { 0.875, 0.25, 0.25, 1.0, 0.75, 0.75 }, // EAST (5)
                    };
                    for (int facing = 0; facing < 6; facing++) {
                        for (int lf = 0; lf < 6; lf++) {
                            double[] rot = com.marrow.hostcore.Msh2ShapeReader.rotateFacing(faceSlabs[lf], 2, facing);
                            int wf = -1;
                            if (rot[1] == 0.0) wf = 0;
                            else if (rot[4] == 1.0) wf = 1;
                            else if (rot[2] == 0.0) wf = 2;
                            else if (rot[5] == 1.0) wf = 3;
                            else if (rot[0] == 0.0) wf = 4;
                            else if (rot[3] == 1.0) wf = 5;
                            check(wf >= 0 && MarrowBlock.unrotateFaceToNorth(wf, facing) == lf,
                                "i1884: unrotateFaceToNorth matches Msh2ShapeReader for facing=" + facing + " lf=" + lf);
                        }
                    }

                    String torchId = "lb_test:mbsp_torch";
                    String dir6Id = "lb_test:mbsp_dir6";
                    String badSigId = "lb_test:mbsp_badlen";
                    long hTorch = Xxh64.hash(torchId);
                    long hDir6 = Xxh64.hash(dir6Id);
                    long hBadSig = Xxh64.hash(badSigId);
                    // lit=false -> all 0; lit=true -> weak: [D=1, U=2, N=15, S=4, W=5, E=6], strong: [0, 0, 12, 0, 0, 0] (front=NORTH).
                    byte[] wk = { 0, 0, 0, 0, 0, 0, 1, 2, 15, 4, 5, 6 };
                    byte[] st = { 0, 0, 0, 0, 0, 0, 0, 0, 12, 0, 0, 0 };
                    var spDefs = new com.marrow.hostcore.McntExtDir.BlockSignalPropDef[] {
                        new com.marrow.hostcore.McntExtDir.BlockSignalPropDef(hTorch, "lit", wk, st),
                        new com.marrow.hostcore.McntExtDir.BlockSignalPropDef(hDir6, "lit", wk, st),
                        new com.marrow.hostcore.McntExtDir.BlockSignalPropDef(hBadSig, "lit", new byte[18], new byte[0]),
                    };
                    rt.mergeExtBlockDefs(new com.marrow.hostcore.McntExtDir.Parsed(
                        ep.entries(), ep.gameEvents(), ep.spawnEggs(), ep.projExtras(), ep.itemExt2(), ep.itemAttrMods(),
                        ep.skulls(), ep.smithingTemplates(), ep.blockTints(), ep.blockAnimParticles(), ep.blockTintProcs(),
                        ep.spawnPlacements(), ep.zombies(), ep.blockExt2(), ep.poiTypes(), ep.villagerProfs(),
                        ep.potions(), ep.entityExts(), ep.vanillaBlockLights(), ep.blockOpenSounds(), ep.blockCloneItems(),
                        ep.beaconEffects(), ep.blockModels(), ep.stackClicks(), ep.toolChanges(), ep.raiders(),
                        ep.villagerThreats(), ep.itemUses(), ep.itemBreaks(), ep.itemModels(), ep.blockComparatorProps(),
                        ep.entitySounds(), ep.entityAdds(), ep.trimMaterialIcons(), spDefs, ep.plantSupports(), ep.intComponents(), ep.itemIntCompDefaults(), ep.blockShapeAliases(), ep.blockHeldOutlines()));
                    MarrowBlock torchBlk = (MarrowBlock) adapter.registerBlockDef(
                        new McntDefs.BlockDef(673, torchId, hTorch, 0.5f, 0.5f, 0, 0, McntDefs.RENDER_SOLID, 0,
                            McntDefs.STATE_LIT | McntDefs.STATE_FACING, McntDefs.BLK_TICKLESS, 0, 0, 0,
                            McntDefs.BlockBase.NONE, List.of(), 0, McntDefs.BlockExtras.NONE),
                        Identifier.parse(torchId), null, local);
                    MarrowBlock dir6Blk = (MarrowBlock) adapter.registerBlockDef(
                        new McntDefs.BlockDef(674, dir6Id, hDir6, 0.5f, 0.5f, 0, 0, McntDefs.RENDER_SOLID, 0,
                            McntDefs.STATE_LIT | McntDefs.STATE_FACING_6, McntDefs.BLK_TICKLESS, 0, 0, 0,
                            McntDefs.BlockBase.NONE, List.of(), 0, McntDefs.BlockExtras.NONE),
                        Identifier.parse(dir6Id), null, local);
                    MarrowBlock badSigBlk = (MarrowBlock) adapter.registerBlockDef(
                        new McntDefs.BlockDef(675, badSigId, hBadSig, 0.5f, 0.5f, 0, 0, McntDefs.RENDER_SOLID, 0,
                            McntDefs.STATE_LIT, McntDefs.BLK_TICKLESS, 0, 0, 0,
                            McntDefs.BlockBase.NONE, List.of(), 0, McntDefs.BlockExtras.NONE),
                        Identifier.parse(badSigId), null, local);

                    check(torchBlk.hasSignalProp() && torchBlk.hasStrongSignalProp() && torchBlk.defaultBlockState().isSignalSource(),
                        "i1884: isSignalSource true without BLK_EMITS_REDSTONE");
                    check(!badSigBlk.hasSignalProp() && !badSigBlk.defaultBlockState().isSignalSource(),
                        "i1884: mismatched MBSP row count ignored");

                    var litP = net.minecraft.world.level.block.state.properties.BlockStateProperties.LIT;
                    var hfP = net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING;
                    var f6P = net.minecraft.world.level.block.state.properties.BlockStateProperties.FACING;
                    var tOff = torchBlk.defaultBlockState().setValue(litP, false).setValue(hfP, net.minecraft.core.Direction.EAST);
                    var tEast = torchBlk.defaultBlockState().setValue(litP, true).setValue(hfP, net.minecraft.core.Direction.EAST);
                    check(torchBlk.ownSignal(tOff, null, null) == 0 && torchBlk.ownSignal(tEast, null, null) == 15, "i1884: ownSignal");
                    // Neighbor to the EAST queries with direction=WEST (from neighbor toward this block).
                    check(torchBlk.getSignal(tEast, null, null, net.minecraft.core.Direction.WEST) == 15, "i1884: EAST-facing front weak=15");
                    check(torchBlk.getDirectSignal(tEast, null, null, net.minecraft.core.Direction.WEST) == 12, "i1884: EAST-facing front strong=12");
                    check(torchBlk.getSignal(tEast, null, null, net.minecraft.core.Direction.NORTH) == 6, "i1884: EAST-facing right(SOUTH) weak=6");
                    check(torchBlk.strongWorldFaceMask(tEast) == (1 << net.minecraft.core.Direction.EAST.get3DDataValue()), "i1884: strong mask EAST");

                    // 6-way facing DOWN (e.g. ceiling torch): local NORTH -> world DOWN (neighbor below queries with UP).
                    var dDown = dir6Blk.defaultBlockState().setValue(litP, true).setValue(f6P, net.minecraft.core.Direction.DOWN);
                    check(dir6Blk.getSignal(dDown, null, null, net.minecraft.core.Direction.UP) == 15, "i1884: DOWN-facing front weak=15");
                    check(dir6Blk.getDirectSignal(dDown, null, null, net.minecraft.core.Direction.UP) == 12, "i1884: DOWN-facing front strong=12");
                    check(dir6Blk.strongWorldFaceMask(dDown) == (1 << net.minecraft.core.Direction.DOWN.get3DDataValue()), "i1884: strong mask DOWN");

                    // Explicit emittedRedstone override wins while non-zero (even for 0 faces), clearing restores MBSP.
                    long ov = com.marrow.hostcore.HostCallCodec.packRedstoneSided(
                        new byte[] { 0, 0, 0, 0, 0, 3 }, 0, new byte[] { 0, 0, 0, 0, 0, 0 }, 0);
                    rt.setEmittedRedstoneSided(0, 10, 64, 10, ov);
                    check(torchBlk.resolveRedstoneSignal(tEast, 0, 10, 64, 10, 5, false) == 3, "i1884: override weak wins");
                    check(torchBlk.resolveRedstoneSignal(tEast, 0, 10, 64, 10, 5, true) == 0, "i1884: override strong=0 wins");
                    rt.setEmittedRedstoneSided(0, 10, 64, 10, 0L);
                    check(torchBlk.resolveRedstoneSignal(tEast, 0, 10, 64, 10, 5, false) == 15
                        && torchBlk.resolveRedstoneSignal(tEast, 0, 10, 64, 10, 5, true) == 12, "i1884: cleared override restores MBSP");
                }
                {
                    // #4083: MBSA shared MSH2 block shapes reuse identical VoxelShape object references across blocks.
                    String cuId = "lb_test:mbsa_copper_pipe";
                    String snId = "lb_test:mbsa_tin_pipe";
                    String badId = "lb_test:mbsa_mismatch_pipe";
                    long hCu = Xxh64.hash(cuId);
                    long hSn = Xxh64.hash(snId);
                    long hBad = Xxh64.hash(badId);
                    var aliases = new com.marrow.hostcore.McntExtDir.BlockShapeAliasDef[] {
                        new com.marrow.hostcore.McntExtDir.BlockShapeAliasDef(hSn, hCu),
                        new com.marrow.hostcore.McntExtDir.BlockShapeAliasDef(hBad, hCu),
                    };
                    java.util.Arrays.sort(aliases, (a, b) -> Long.compareUnsigned(a.blockHash(), b.blockHash()));
                    rt.mergeExtBlockDefs(new com.marrow.hostcore.McntExtDir.Parsed(
                        ep.entries(), ep.gameEvents(), ep.spawnEggs(), ep.projExtras(), ep.itemExt2(), ep.itemAttrMods(),
                        ep.skulls(), ep.smithingTemplates(), ep.blockTints(), ep.blockAnimParticles(), ep.blockTintProcs(),
                        ep.spawnPlacements(), ep.zombies(), ep.blockExt2(), ep.poiTypes(), ep.villagerProfs(),
                        ep.potions(), ep.entityExts(), ep.vanillaBlockLights(), ep.blockOpenSounds(), ep.blockCloneItems(),
                        ep.beaconEffects(), ep.blockModels(), ep.stackClicks(), ep.toolChanges(), ep.raiders(),
                        ep.villagerThreats(), ep.itemUses(), ep.itemBreaks(), ep.itemModels(), ep.blockComparatorProps(),
                        ep.entitySounds(), ep.entityAdds(), ep.trimMaterialIcons(), ep.blockSignalProps(), ep.plantSupports(),
                        ep.intComponents(), ep.itemIntCompDefaults(), aliases, ep.blockHeldOutlines()));
                    var cuDef = new McntDefs.BlockDef(676, cuId, hCu, 1.0f, 1.0f, 0, 0, McntDefs.RENDER_SOLID, 0,
                        McntDefs.STATE_LIT, McntDefs.BLK_TICKLESS, 0, 0, 0,
                        McntDefs.BlockBase.NONE, List.of(), 0, McntDefs.BlockExtras.NONE);
                    var snDef = new McntDefs.BlockDef(677, snId, hSn, 1.0f, 1.0f, 0, 0, McntDefs.RENDER_SOLID, 0,
                        McntDefs.STATE_LIT, McntDefs.BLK_TICKLESS, 0, 0, 0,
                        McntDefs.BlockBase.NONE, List.of(), 0, McntDefs.BlockExtras.NONE);
                    var badDef = new McntDefs.BlockDef(678, badId, hBad, 1.0f, 1.0f, 0, 0, McntDefs.RENDER_SOLID, 0,
                        0, McntDefs.BLK_TICKLESS, 0, 0, 0,
                        McntDefs.BlockBase.NONE, List.of(), 0, McntDefs.BlockExtras.NONE);
                    // Build a 2-state MSH2 table for defId 676 only: state 0 = 4..12px core, state 1 = core + arm.
                    int ec = 3, bc = 4;
                    int pOff = Msh2ShapeReader.HEADER_BYTES + ec * Msh2ShapeReader.INDEX_ENTRY_BYTES;
                    int cOff = pOff + bc * Msh2ShapeReader.BOX_BYTES;
                    byte[] mbuf = new byte[cOff + Msh2ShapeReader.CRC_BYTES];
                    java.nio.ByteBuffer mbb = java.nio.ByteBuffer.wrap(mbuf).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    mbb.putInt(0, Msh2ShapeReader.MAGIC); mbb.putShort(4, (short) Msh2ShapeReader.VERSION);
                    mbb.putInt(8, ec); mbb.putInt(12, bc);
                    // (676, 0, OUTLINE) -> box 0; (676, 1, OUTLINE) -> boxes 1..2; (676, 1, COLLISION) -> box 3
                    int r0 = Msh2ShapeReader.HEADER_BYTES;
                    mbb.putInt(r0, 676); mbb.putShort(r0 + 4, (short) 0); mbb.put(r0 + 6, (byte) 0); mbb.putInt(r0 + 8, 0); mbb.putInt(r0 + 12, 1);
                    int r1 = r0 + 16;
                    mbb.putInt(r1, 676); mbb.putShort(r1 + 4, (short) 1); mbb.put(r1 + 6, (byte) 0); mbb.putInt(r1 + 8, 1); mbb.putInt(r1 + 12, 2);
                    int r2 = r1 + 16;
                    mbb.putInt(r2, 676); mbb.putShort(r2 + 4, (short) 1); mbb.put(r2 + 6, (byte) 1); mbb.putInt(r2 + 8, 3); mbb.putInt(r2 + 12, 1);
                    short[][] qbs = {
                        { 16, 16, 16, 48, 48, 48 },
                        { 16, 16, 16, 48, 48, 48 },
                        { 16, 16, 0, 48, 48, 16 },
                        { 20, 20, 20, 44, 44, 44 },
                    };
                    for (int qi = 0; qi < qbs.length; qi++) {
                        int at = pOff + qi * 12;
                        for (int k = 0; k < 6; k++) mbb.putShort(at + k * 2, qbs[qi][k]);
                    }
                    java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                    crc.update(mbuf, 0, cOff);
                    mbb.putInt(cOff, (int) crc.getValue());
                    Msh2ShapeReader pipeShapes = Msh2ShapeReader.parse(mbuf);
                    var defsMap = java.util.Map.of(hCu, cuDef, hSn, snDef, hBad, badDef);
                    var batch = new Mc264Adapter.BlockShapeBatch(defsMap);
                    // Register borrower BEFORE source to confirm order independence.
                    MarrowBlock snBlk = (MarrowBlock) adapter.registerBlockDef(snDef, Identifier.parse(snId), pipeShapes, -1, batch, local);
                    MarrowBlock cuBlk = (MarrowBlock) adapter.registerBlockDef(cuDef, Identifier.parse(cuId), pipeShapes, -1, batch, local);
                    MarrowBlock badBlk = (MarrowBlock) adapter.registerBlockDef(badDef, Identifier.parse(badId), pipeShapes, -1, batch, local);
                    var litP = net.minecraft.world.level.block.state.properties.BlockStateProperties.LIT;
                    var emptyCtx = net.minecraft.world.phys.shapes.CollisionContext.empty();
                    var eg = net.minecraft.world.level.EmptyBlockGetter.INSTANCE;
                    var z = net.minecraft.core.BlockPos.ZERO;
                    for (boolean lit : new boolean[] { false, true }) {
                        var cs = cuBlk.defaultBlockState().setValue(litP, lit);
                        var ss = snBlk.defaultBlockState().setValue(litP, lit);
                        check(cs.getShape(eg, z, emptyCtx) == ss.getShape(eg, z, emptyCtx),
                            "i4083: outline VoxelShape object shared (lit=" + lit + ")");
                        check(cs.getCollisionShape(eg, z, emptyCtx) == ss.getCollisionShape(eg, z, emptyCtx),
                            "i4083: collision VoxelShape object shared (lit=" + lit + ")");
                    }
                    check(!net.minecraft.world.level.block.Block.isShapeFullBlock(snBlk.defaultBlockState().getShape(eg, z, emptyCtx)),
                        "i4083: borrower is non-full-cube");
                    check(net.minecraft.world.level.block.Block.isShapeFullBlock(badBlk.defaultBlockState().getShape(eg, z, emptyCtx)),
                        "i4083: mismatched state_bits alias rejected on host");
                }
                {
                    // #4084: MBHO alternate outline while a player holds a matching item tag in the main hand.
                    String pipeId = "lb_test:mbho_thin_pipe";
                    String hideId = "lb_test:mbho_hide_pipe";
                    long hPipe = Xxh64.hash(pipeId);
                    long hHide = Xxh64.hash(hideId);
                    var fullQb = new Msh2ShapeReader.QuarterBox[] {
                        new Msh2ShapeReader.QuarterBox((short) 0, (short) 0, (short) 0, (short) 64, (short) 64, (short) 64)
                    };
                    var heldDefs = new com.marrow.hostcore.McntExtDir.BlockHeldOutlineDef[] {
                        new com.marrow.hostcore.McntExtDir.BlockHeldOutlineDef(hPipe, "lb_test:pipe_tools", fullQb),
                        new com.marrow.hostcore.McntExtDir.BlockHeldOutlineDef(hHide, "lb_test:pipe_tools", new Msh2ShapeReader.QuarterBox[0]),
                    };
                    java.util.Arrays.sort(heldDefs, (a, b) -> Long.compareUnsigned(a.blockHash(), b.blockHash()));
                    rt.mergeExtBlockDefs(new com.marrow.hostcore.McntExtDir.Parsed(
                        ep.entries(), ep.gameEvents(), ep.spawnEggs(), ep.projExtras(), ep.itemExt2(), ep.itemAttrMods(),
                        ep.skulls(), ep.smithingTemplates(), ep.blockTints(), ep.blockAnimParticles(), ep.blockTintProcs(),
                        ep.spawnPlacements(), ep.zombies(), ep.blockExt2(), ep.poiTypes(), ep.villagerProfs(),
                        ep.potions(), ep.entityExts(), ep.vanillaBlockLights(), ep.blockOpenSounds(), ep.blockCloneItems(),
                        ep.beaconEffects(), ep.blockModels(), ep.stackClicks(), ep.toolChanges(), ep.raiders(),
                        ep.villagerThreats(), ep.itemUses(), ep.itemBreaks(), ep.itemModels(), ep.blockComparatorProps(),
                        ep.entitySounds(), ep.entityAdds(), ep.trimMaterialIcons(), ep.blockSignalProps(), ep.plantSupports(),
                        ep.intComponents(), ep.itemIntCompDefaults(), ep.blockShapeAliases(), heldDefs));
                    // Single thin 4..12 px default MSH2 shape for defId 679 and 680.
                    int ec = 2, bc = 1;
                    int pOff = Msh2ShapeReader.HEADER_BYTES + ec * Msh2ShapeReader.INDEX_ENTRY_BYTES;
                    int cOff = pOff + bc * Msh2ShapeReader.BOX_BYTES;
                    byte[] mbuf = new byte[cOff + Msh2ShapeReader.CRC_BYTES];
                    java.nio.ByteBuffer mbb = java.nio.ByteBuffer.wrap(mbuf).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    mbb.putInt(0, Msh2ShapeReader.MAGIC); mbb.putShort(4, (short) Msh2ShapeReader.VERSION);
                    mbb.putInt(8, ec); mbb.putInt(12, bc);
                    int r0 = Msh2ShapeReader.HEADER_BYTES;
                    mbb.putInt(r0, 679); mbb.putShort(r0 + 4, (short) Msh2ShapeReader.STATE_DEFAULT); mbb.putInt(r0 + 12, 1);
                    int r1 = r0 + 16;
                    mbb.putInt(r1, 680); mbb.putShort(r1 + 4, (short) Msh2ShapeReader.STATE_DEFAULT); mbb.putInt(r1 + 12, 1);
                    short[] thin = { 16, 16, 16, 48, 48, 48 };
                    for (int k = 0; k < 6; k++) mbb.putShort(pOff + k * 2, thin[k]);
                    java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                    crc.update(mbuf, 0, cOff);
                    mbb.putInt(cOff, (int) crc.getValue());
                    Msh2ShapeReader thinShapes = Msh2ShapeReader.parse(mbuf);
                    MarrowBlock pipeBlk = (MarrowBlock) adapter.registerBlockDef(
                        new McntDefs.BlockDef(679, pipeId, hPipe, 1.0f, 1.0f, 0, 0, McntDefs.RENDER_SOLID, 0,
                            0, McntDefs.BLK_TICKLESS, 0, 0, 0, McntDefs.BlockBase.NONE, List.of(), 0, McntDefs.BlockExtras.NONE),
                        Identifier.parse(pipeId), thinShapes, local);
                    MarrowBlock hideBlk = (MarrowBlock) adapter.registerBlockDef(
                        new McntDefs.BlockDef(680, hideId, hHide, 1.0f, 1.0f, 0, 0, McntDefs.RENDER_SOLID, 0,
                            0, McntDefs.BLK_TICKLESS, 0, 0, 0, McntDefs.BlockBase.NONE, List.of(), 0, McntDefs.BlockExtras.NONE),
                        Identifier.parse(hideId), thinShapes, local);
                    check(pipeBlk.hasHeldOutline() && hideBlk.hasHeldOutline(), "i4084: held outline configured");

                    var toolTag = net.minecraft.tags.TagKey.create(
                        net.minecraft.core.registries.Registries.ITEM, Identifier.parse("lb_test:pipe_tools"));
                    var stick = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STICK);
                    var stone = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE);
                    // Unbound or non-matching tag never throws.
                    check(!MarrowBlock.matchesHeldOutlineStack(stick, toolTag), "i4084: unbound/unmatched returns false");

                    var stickHolder = (net.minecraft.core.Holder.Reference<?>) stick.typeHolder();
                    java.lang.reflect.Method bindTags = net.minecraft.core.Holder.Reference.class
                        .getDeclaredMethod("bindTags", java.util.Collection.class);
                    bindTags.setAccessible(true);
                    bindTags.invoke(stickHolder, List.of(toolTag));
                    try {
                        var eg = net.minecraft.world.level.EmptyBlockGetter.INSTANCE;
                        var z = net.minecraft.core.BlockPos.ZERO;
                        var ps = pipeBlk.defaultBlockState();
                        var hs = hideBlk.defaultBlockState();
                        var emptyCtx = net.minecraft.world.phys.shapes.CollisionContext.empty();
                        var nonPlayerCtx = new net.minecraft.world.phys.shapes.EntityCollisionContext(
                            false, false, 0.0, stick, false, null) {};
                        check(!net.minecraft.world.level.block.Block.isShapeFullBlock(ps.getShape(eg, z, emptyCtx)),
                            "i4084: empty context keeps thin outline");
                        check(!net.minecraft.world.level.block.Block.isShapeFullBlock(ps.getShape(eg, z, nonPlayerCtx)),
                            "i4084: non-player context keeps thin outline");

                        var cdSelf = java.lang.constant.ClassDesc.of("com.marrow.mc264.MbhoStubPlayer4084");
                        var cdSuper = java.lang.constant.ClassDesc.of("net.minecraft.server.level.ServerPlayer");
                        var cdStack = java.lang.constant.ClassDesc.of("net.minecraft.world.item.ItemStack");
                        var mtdGet = java.lang.constant.MethodTypeDesc.of(cdStack);
                        int pub = java.lang.classfile.ClassFile.ACC_PUBLIC;
                        byte[] stubBytes = java.lang.classfile.ClassFile.of().build(cdSelf, cb -> {
                            cb.withFlags(pub | java.lang.classfile.ClassFile.ACC_FINAL);
                            cb.withSuperclass(cdSuper);
                            cb.withField("main", cdStack, pub);
                            cb.withField("off", cdStack, pub);
                            cb.withMethodBody("getMainHandItem", mtdGet, pub,
                                code -> code.aload(0).getfield(cdSelf, "main", cdStack).areturn());
                            cb.withMethodBody("getOffhandItem", mtdGet, pub,
                                code -> code.aload(0).getfield(cdSelf, "off", cdStack).areturn());
                        });
                        Class<?> stubCls = java.lang.invoke.MethodHandles.lookup().defineClass(stubBytes);
                        Class<?> uc = Class.forName("sun.misc.Unsafe");
                        java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
                        uf.setAccessible(true);
                        Object unsafe = uf.get(null);
                        var sp = (net.minecraft.server.level.ServerPlayer) uc.getMethod("allocateInstance", Class.class).invoke(unsafe, stubCls);
                        java.lang.reflect.Field mainF = stubCls.getField("main");
                        java.lang.reflect.Field offF = stubCls.getField("off");
                        mainF.set(sp, stick);
                        offF.set(sp, net.minecraft.world.item.ItemStack.EMPTY);
                        var pCtx = new net.minecraft.world.phys.shapes.EntityCollisionContext(
                            false, false, 0.0, stick, false, sp) {};
                        check(ps.getShape(eg, z, pCtx) == net.minecraft.world.phys.shapes.Shapes.block(),
                            "i4084: main-hand tagged item shows full-cube outline");
                        check(hs.getShape(eg, z, pCtx).isEmpty(),
                            "i4084: empty MBHO box list hides outline");
                        // Collision, visual, occlusion, and interaction shapes remain unchanged (thin / empty).
                        check(!net.minecraft.world.level.block.Block.isShapeFullBlock(ps.getCollisionShape(eg, z, pCtx)),
                            "i4084: collision stays thin");
                        check(!net.minecraft.world.level.block.Block.isShapeFullBlock(ps.getVisualShape(eg, z, pCtx)),
                            "i4084: visual stays thin");
                        check(!net.minecraft.world.level.block.Block.isShapeFullBlock(ps.getOcclusionShape()),
                            "i4084: occlusion stays thin");
                        check(ps.getInteractionShape(eg, z).isEmpty(),
                            "i4084: interaction shape stays default empty");

                        // Offhand-only or untagged main-hand keeps thin outline.
                        mainF.set(sp, stone);
                        offF.set(sp, stick);
                        check(!net.minecraft.world.level.block.Block.isShapeFullBlock(ps.getShape(eg, z, pCtx)),
                            "i4084: offhand-only tagged item keeps thin outline");
                        mainF.set(sp, net.minecraft.world.item.ItemStack.EMPTY);
                        check(!net.minecraft.world.level.block.Block.isShapeFullBlock(ps.getShape(eg, z, pCtx)),
                            "i4084: empty main hand keeps thin outline");
                    } finally {
                        bindTags.invoke(stickHolder, List.of());
                    }
                }
                var fp = (net.minecraft.world.level.block.state.properties.IntegerProperty) potBlk.getStateDefinition().getProperty("flower");
                var lp = (net.minecraft.world.level.block.state.properties.IntegerProperty) shiftBlk.getStateDefinition().getProperty("level");
                var bp = (net.minecraft.world.level.block.state.properties.BooleanProperty) boolBlk.getStateDefinition().getProperty("filled");
                var enp = (MarrowBlock.MarrowEnumProperty) enumBlk.getStateDefinition().getProperty("plant");

                // Temporarily expose adapter as active so clone_item_hash fallback resolves via Mc264CraftBlockOps.
                java.lang.reflect.Field activeField = Mc264Adapter.class.getDeclaredField("active");
                activeField.setAccessible(true);
                Object prevActive = activeField.get(null);
                activeField.set(null, adapter);
                try {
                    var s0 = potBlk.defaultBlockState().setValue(fp, 0);
                    var s1 = potBlk.defaultBlockState().setValue(fp, 1);
                    var s2 = potBlk.defaultBlockState().setValue(fp, 2);
                    var s3 = potBlk.defaultBlockState().setValue(fp, 3);
                    var s25 = potBlk.defaultBlockState().setValue(fp, 25);
                    check(potBlk.getCloneItemStack(null, BlockPos.ZERO, s0, false).is(net.minecraft.world.item.Items.FLOWER_POT),
                        "i1354: flower=0 (empty) falls back to BlockExtras.clone_item_hash");
                    check(potBlk.getCloneItemStack(null, BlockPos.ZERO, s1, false).is(net.minecraft.world.item.Items.ROSE_BUSH),
                        "i1354: flower=1 -> rose_bush");
                    check(potBlk.getCloneItemStack(null, BlockPos.ZERO, s3, false).is(net.minecraft.world.item.Items.FLOWER_POT),
                        "i1354: flower=3 (unmapped) falls back to clone_item_hash");
                    check(potBlk.getCloneItemStack(null, BlockPos.ZERO, s25, false).is(net.minecraft.world.item.Items.PEONY),
                        "i1354: flower=25 -> peony");

                    // Missing mod item warns once and falls back, then resolves lazily after registration.
                    check(potBlk.getCloneItemStack(null, BlockPos.ZERO, s2, false).is(net.minecraft.world.item.Items.FLOWER_POT)
                        && potBlk.getCloneItemStack(null, BlockPos.ZERO, s2, false).is(net.minecraft.world.item.Items.FLOWER_POT),
                        "i1354: missing late_flower falls back to clone_item_hash");
                    long mbciItemWarns = rt.diagnostics().snapshot().stream()
                        .filter(d -> d.toString().contains("MBCI_ITEM") && d.toString().contains(lateItemId)).count();
                    long mbciPropWarns = rt.diagnostics().snapshot().stream()
                        .filter(d -> d.toString().contains("MBCI_PROP")).count();
                    long mbciIdxWarns = rt.diagnostics().snapshot().stream()
                        .filter(d -> d.toString().contains("MBCI_INDEX")).count();
                    check(mbciItemWarns == 1 && mbciPropWarns == 1 && mbciIdxWarns == 1,
                        "i1354: warn-once diagnostics (item=" + mbciItemWarns + " prop=" + mbciPropWarns + " idx=" + mbciIdxWarns + ")");

                    // Non-zero min IntegerProperty (1..3 -> indices 0..2).
                    check(shiftBlk.getCloneItemStack(null, BlockPos.ZERO, shiftBlk.defaultBlockState().setValue(lp, 1), false)
                            .is(net.minecraft.world.item.Items.POPPY)
                        && shiftBlk.getCloneItemStack(null, BlockPos.ZERO, shiftBlk.defaultBlockState().setValue(lp, 2), false).isEmpty()
                        && shiftBlk.getCloneItemStack(null, BlockPos.ZERO, shiftBlk.defaultBlockState().setValue(lp, 3), false)
                            .is(net.minecraft.world.item.Items.DANDELION),
                        "i1354: non-zero min int property uses value - min");

                    // BooleanProperty: 0 = false, 1 = true (NOT vanilla's inverted TRUE=0).
                    check(boolBlk.getCloneItemStack(null, BlockPos.ZERO, boolBlk.defaultBlockState().setValue(bp, false), false).isEmpty()
                        && boolBlk.getCloneItemStack(null, BlockPos.ZERO, boolBlk.defaultBlockState().setValue(bp, true), false)
                            .is(net.minecraft.world.item.Items.ALLIUM),
                        "i1354: bool property uses 0=false, 1=true");

                    // EnumProperty (MarrowEnumProperty): declared order.
                    check(enumBlk.getCloneItemStack(null, BlockPos.ZERO, enumBlk.defaultBlockState().setValue(enp, "none"), false).isEmpty()
                        && enumBlk.getCloneItemStack(null, BlockPos.ZERO, enumBlk.defaultBlockState().setValue(enp, "fern"), false)
                            .is(net.minecraft.world.item.Items.FERN)
                        && enumBlk.getCloneItemStack(null, BlockPos.ZERO, enumBlk.defaultBlockState().setValue(enp, "moss"), false)
                            .is(net.minecraft.world.item.Items.MOSS_BLOCK),
                        "i1354: enum property uses declared order");

                    // BlockBase: crop (direct override) + barrel (BlockStateBase hook helper) + vanilla/MarrowBlock skipped.
                    var ageP = (net.minecraft.world.level.block.state.properties.IntegerProperty) cropBlk.getStateDefinition().getProperty("age");
                    check(cropBlk.defaultBlockState().setValue(ageP, 0).getCloneItemStack(null, BlockPos.ZERO, false)
                            .is(net.minecraft.world.item.Items.WHEAT_SEEDS)
                        && cropBlk.defaultBlockState().setValue(ageP, 3).getCloneItemStack(null, BlockPos.ZERO, false)
                            .is(net.minecraft.world.item.Items.WHEAT),
                        "i1354: MarrowCropBlock MBCI overrides age=3 and keeps seed for age=0");
                    var openP = net.minecraft.world.level.block.BarrelBlock.OPEN;
                    check(Mc264CraftBlockOps.overrideBaseCloneItemStack(barrelBlk.defaultBlockState().setValue(openP, false)) == null
                        && Mc264CraftBlockOps.overrideBaseCloneItemStack(barrelBlk.defaultBlockState().setValue(openP, true))
                            .is(net.minecraft.world.item.Items.COD)
                        && Mc264CraftBlockOps.overrideBaseCloneItemStack(s1) == null
                        && Mc264CraftBlockOps.overrideBaseCloneItemStack(Blocks.BARREL.defaultBlockState().setValue(openP, true)) == null,
                        "i1354: overrideBaseCloneItemStack covers BlockBase only (skips MarrowBlock and vanilla)");

                    // Register late_flower AFTER the block and verify lazy resolution picks it up.
                    var itemReg = net.minecraft.core.registries.BuiltInRegistries.ITEM;
                    var frF = net.minecraft.core.MappedRegistry.class.getDeclaredField("frozen");
                    frF.setAccessible(true);
                    frF.setBoolean(itemReg, false);
                    var ihF = net.minecraft.core.MappedRegistry.class.getDeclaredField("unregisteredIntrusiveHolders");
                    ihF.setAccessible(true);
                    ihF.set(itemReg, new java.util.IdentityHashMap<>());
                    var lateItem = adapter.registerItem(700, lateItemId, new net.minecraft.world.item.Item.Properties());
                    EntityInsideRuntime.bindVanillaComponents();
                    check(potBlk.getCloneItemStack(null, BlockPos.ZERO, s2, false).is(lateItem),
                        "i1354: late-registered mod item resolves lazily");

                    // MBX1 snapshot encodes per-state clone_item_hash overrides (including default=poppy -> level=2 fallback 0).
                    byte[] mbxUnbound = Mc264BlockOps.buildMbx1(null, false);
                    check(Mc264BlockOps.refreshMbx1CloneItemsInPlace(mbxUnbound.clone(), null) == null,
                        "i3595: selective MBX1 clone refresh declines when MBCI state clone overrides exist");
                    byte[] mbx = Mc264BlockOps.buildMbx1(null, true);
                    check(mbx != null && com.marrow.hostcore.HostCallCodec.getLe32(mbx, 32)
                            == com.marrow.hostcore.HostCallCodec.MBX1_FLAG_CLONE_OVERRIDES,
                        "i1354: MBX1 sets MBX1_FLAG_CLONE_OVERRIDES");
                    int sc = com.marrow.hostcore.HostCallCodec.getLe32(mbx, 8);
                    int bc = com.marrow.hostcore.HostCallCodec.getLe32(mbx, 12);
                    int fc = com.marrow.hostcore.HostCallCodec.getLe32(mbx, 16);
                    int pc = com.marrow.hostcore.HostCallCodec.getLe32(mbx, 20);
                    int ic = com.marrow.hostcore.HostCallCodec.getLe32(mbx, 24);
                    int cc = com.marrow.hostcore.HostCallCodec.getLe32(mbx, 36);
                    int coBase = 40 + bc * 40 + sc * 8 + fc * 16 + pc * 16 + ic * 16;
                    java.util.Map<Integer, Long> ovMap = new java.util.HashMap<>();
                    int prevSid = -1;
                    for (int i = 0; i < cc; i++) {
                        int osid = com.marrow.hostcore.HostCallCodec.getLe32(mbx, coBase + i * 16);
                        check(osid > prevSid, "i1354: MBX1 clone overrides strictly ascending");
                        prevSid = osid;
                        ovMap.put(osid, com.marrow.hostcore.HostCallCodec.getLe64(mbx, coBase + i * 16 + 8));
                    }
                    check(!ovMap.containsKey(Block.getId(s0))
                        && Long.valueOf(Xxh64.hash("minecraft:rose_bush")).equals(ovMap.get(Block.getId(s1)))
                        && Long.valueOf(Xxh64.hash(lateItemId)).equals(ovMap.get(Block.getId(s2)))
                        && Long.valueOf(Xxh64.hash("minecraft:peony")).equals(ovMap.get(Block.getId(s25)))
                        && Long.valueOf(0L).equals(ovMap.get(Block.getId(shiftBlk.defaultBlockState().setValue(lp, 2))))
                        && Long.valueOf(Xxh64.hash("minecraft:cod")).equals(ovMap.get(Block.getId(barrelBlk.defaultBlockState().setValue(openP, true)))),
                        "i1354: MBX1 carries exact per-state clone_item_hash overrides for MarrowBlock and BlockBase");

                    Mc264CraftBlockOps.clearStateCloneItems();
                    byte[] mbxClean = Mc264BlockOps.buildMbx1(null, true);
                    check(!Mc264CraftBlockOps.hasAnyStateCloneItems()
                        && com.marrow.hostcore.HostCallCodec.getLe32(mbxClean, 32) == 0
                        && com.marrow.hostcore.HostCallCodec.getLe32(mbxClean, 36) == 0,
                        "i1354: clearStateCloneItems clears MBCI and restores default MBX1 header");
                } finally {
                    Mc264CraftBlockOps.clearStateCloneItems();
                    activeField.set(null, prevActive);
                }
            }
        } finally {
            rt.shutdown();
        }
    }

    private static final String ENTITY_INSIDE_DESC =
        "(Lnet/minecraft/world/level/block/state/BlockState;"
            + "Lnet/minecraft/world/level/Level;"
            + "Lnet/minecraft/core/BlockPos;"
            + "Lnet/minecraft/world/entity/Entity;"
            + "Lnet/minecraft/world/entity/InsideBlockEffectApplier;Z)V";

    private static ClassModel parseClassResource(ClassLoader cl, String internalName) throws Exception {
        try (InputStream in = cl.getResourceAsStream(internalName + ".class")) {
            check(in != null, "class resource present: " + internalName);
            return ClassFile.of().parse(in.readAllBytes());
        }
    }

    private static MethodModel findMethod(ClassModel cm, String name, String desc) {
        for (MethodModel mm : cm.methods()) {
            if (mm.methodName().equalsString(name) && (desc == null || mm.methodType().equalsString(desc))) {
                return mm;
            }
        }
        return null;
    }

    /**
     * Compile-classpath regression test for #1067: every concrete {@link MarrowBlockBases} block
     * subclass must implement {@code EntityInsideTarget} and override 26.4.1's
     * {@code BlockBehaviour.entityInside}, calling {@code super.entityInside} before the shared
     * {@code MarrowBlock.fireEntityInside} helper.
     */
    private static void testBlockBasesEntityInsideBytecode() throws Exception {
        ClassLoader cl = Mc264PillarHPr3Test.class.getClassLoader();
        ClassModel bb = parseClassResource(cl, "net/minecraft/world/level/block/state/BlockBehaviour");
        check(findMethod(bb, "entityInside", ENTITY_INSIDE_DESC) != null,
            "26.4.1 BlockBehaviour.entityInside matches expected descriptor");

        String targetIface = "com/marrow/mc264/MarrowBlockBases$EntityInsideTarget";
        Set<String> refIfaces = Set.of(
            "com/marrow/mc264/MarrowBlockBases$MarrowBlockRef",
            "com/marrow/mc264/MarrowBlockBases$MarrowSignRef",
            "com/marrow/mc264/MarrowBlockBases$MarrowHangingSignRef",
            "com/marrow/mc264/MarrowBlockBases$MarrowSkullRef",
            "com/marrow/mc264/MarrowBlockBases$MarrowChestRef",
            "com/marrow/mc264/MarrowBlockBases$MarrowBarrelRef",
            "com/marrow/mc264/MarrowBlockBases$MarrowShulkerBoxRef"
        );

        ClassModel bases = parseClassResource(cl, "com/marrow/mc264/MarrowBlockBases");
        MethodModel createMm = findMethod(bases, "create", null);
        check(createMm != null && createMm.code().isPresent(), "MarrowBlockBases.create present");
        boolean createConfigures = false;
        for (CodeElement el : createMm.code().orElseThrow()) {
            if (el instanceof InvokeInstruction inv
                && inv.opcode() == Opcode.INVOKEINTERFACE
                && inv.owner().asInternalName().equals(targetIface)
                && inv.name().equalsString("configureEntityInside")) {
                createConfigures = true;
            }
        }
        check(createConfigures, "MarrowBlockBases.create calls EntityInsideTarget.configureEntityInside");

        NestMembersAttribute nest = bases.findAttribute(Attributes.nestMembers()).orElse(null);
        check(nest != null, "MarrowBlockBases has NestMembers attribute");
        List<String> subclasses = new ArrayList<>();
        for (ClassEntry member : nest.nestMembers()) {
            String name = member.asInternalName();
            ClassModel cm = parseClassResource(cl, name);
            if (cm.flags().has(AccessFlag.INTERFACE) || cm.flags().has(AccessFlag.ABSTRACT)) {
                continue;
            }
            String superName = cm.superclass().map(ClassEntry::asInternalName).orElse("");
            boolean isRef = false;
            boolean isTarget = false;
            for (ClassEntry iface : cm.interfaces()) {
                String in = iface.asInternalName();
                if (refIfaces.contains(in)) isRef = true;
                if (targetIface.equals(in)) isTarget = true;
            }
            if (superName.equals("com/marrow/mc264/MarrowBlockBases$MarrowGrowingPlantHeadBlock")
                || superName.equals("com/marrow/mc264/MarrowBlockBases$MarrowGrowingPlantBodyBlock")
                || superName.equals("com/marrow/mc264/MarrowBlockBases$MarrowTorchBlock")
                || superName.equals("com/marrow/mc264/MarrowBlockBases$MarrowWallTorchBlock")
                || superName.equals("com/marrow/mc264/MarrowBlockBases$MarrowSlabBlock")) {
                // Water-variant subclasses add LiquidBlockContainer/SimpleWaterloggedBlock and must inherit entityInside once.
                check(findMethod(cm, "entityInside", ENTITY_INSIDE_DESC) == null,
                    name + " inherits entityInside without overriding");
                subclasses.add(name);
                continue;
            }
            if (!isRef && !superName.startsWith("net/minecraft/world/level/block/")) {
                continue;
            }
            subclasses.add(name);
            check(isTarget, name + " implements EntityInsideTarget");
            checkEntityInsideDelegates(cm, superName, name);
        }
        int expectedSubclasses = McntDefs.BLOCK_BASE_MAX + 8;
        check(subclasses.size() == expectedSubclasses,
            "checked all " + expectedSubclasses + " MarrowBlockBases subclasses (got " + subclasses.size() + ")");

        ClassModel mb = parseClassResource(cl, "com/marrow/mc264/MarrowBlock");
        String mbSuper = mb.superclass().map(ClassEntry::asInternalName).orElse("");
        checkEntityInsideDelegates(mb, mbSuper, "com/marrow/mc264/MarrowBlock");
    }

    private static void checkEntityInsideDelegates(ClassModel cm, String superName, String label) {
        MethodModel mm = findMethod(cm, "entityInside", ENTITY_INSIDE_DESC);
        check(mm != null && mm.code().isPresent(), label + " overrides entityInside");
        int idx = 0;
        int superIdx = -1;
        int helperIdx = -1;
        boolean directInvoke = false;
        for (CodeElement el : mm.code().orElseThrow()) {
            if (el instanceof InvokeInstruction inv) {
                String owner = inv.owner().asInternalName();
                String name = inv.name().stringValue();
                if (inv.opcode() == Opcode.INVOKESPECIAL
                    && owner.equals(superName)
                    && name.equals("entityInside")
                    && inv.type().equalsString(ENTITY_INSIDE_DESC)) {
                    superIdx = idx;
                } else if (inv.opcode() == Opcode.INVOKESTATIC
                    && owner.equals("com/marrow/mc264/MarrowBlock")
                    && name.equals("fireEntityInside")) {
                    helperIdx = idx;
                } else if (name.equals("invokeBlockEvent")) {
                    directInvoke = true;
                }
                idx++;
            }
        }
        check(superIdx >= 0, label + ".entityInside calls super.entityInside");
        check(helperIdx > superIdx, label + ".entityInside calls MarrowBlock.fireEntityInside after super.entityInside");
        check(!directInvoke, label + ".entityInside does not duplicate invokeBlockEvent");
    }

    /**
     * Full-runtime regression test for #1067, isolated in a nested class so the 18-jar
     * compile-only classpath never links {@code ServerLevel} or {@code ClientLevel}.
     */
    private static final class EntityInsideRuntime {
        private record CapturedEvent(
            int magic, int version, int kind, int face, int slot, int aux, int flags,
            int dim, int x, int y, int z, int srcX, int srcY, int srcZ,
            int defId, int stateId, long blockHash, long entityId,
            long itemHash, int itemCount, int itemMeta
        ) {}

        private static final class StubBlockEventBackend implements NativeBackend {
            private final NativeBackend delegate;
            private final Map<Long, OffHeapRegion> regions = new HashMap<>();
            OffHeapRegion blockEventRegion;
            LongToIntFunction onDispatch = hb -> 0;

            StubBlockEventBackend(NativeBackend delegate) {
                this.delegate = delegate;
            }

            @Override public String backendName() { return delegate.backendName(); }
            @Override public long hostCapBit() { return delegate.hostCapBit(); }
            @Override public boolean bind(String absDllPath) { return true; }
            @Override public boolean isBound() { return true; }
            @Override public OffHeapRegion allocAligned(long bytes, long align) {
                OffHeapRegion reg = delegate.allocAligned(bytes, align);
                if (reg != null) regions.put(reg.address(), reg);
                return reg;
            }
            @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
            @Override public int init(long frameAddr, long glLoaderAddr) { return 0; }
            @Override public void shutdown() {}
            @Override public int dispatch(long frameAddr, long hookBit) { return onDispatch.applyAsInt(hookBit); }
            @Override public int pollControl(long frameAddr) { return 0; }
            @Override public void onResize(long frameAddr, int width, int height) {}
            @Override public long mmapClot(long slot, String clotPath) { return 0L; }
            @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
            @Override public int setConfig(long flags, String key, String val) {
                if (HostCoreRuntime.CFG_BLOCK_EVENT_REGION.equals(key) && val != null) {
                    int colon = val.indexOf(':');
                    if (colon > 0) {
                        long addr = Long.parseUnsignedLong(val.substring(0, colon));
                        blockEventRegion = regions.get(addr);
                    }
                }
                return 0;
            }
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

        private static net.minecraft.core.HolderLookup.Provider cachedReloadable;

        static void bindVanillaComponents() {
            if (cachedReloadable == null) {
                var worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
                cachedReloadable = net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
            }
            for (var p : net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(cachedReloadable)) {
                p.apply();
            }
        }

        private static final class StubServerLevel extends net.minecraft.server.level.ServerLevel {
            int entityQueryCount;
            int nextEntityId;

            StubServerLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override
            public int getNextEntityId() {
                return ++nextEntityId;
            }

            @Override
            public <T extends net.minecraft.world.entity.Entity> List<T> getEntitiesOfClass(
                Class<T> cls, net.minecraft.world.phys.AABB box, Predicate<? super T> filter
            ) {
                entityQueryCount++;
                return List.of();
            }

            @Override
            public <T extends net.minecraft.world.entity.Entity> List<T> getEntitiesOfClass(
                Class<T> cls, net.minecraft.world.phys.AABB box
            ) {
                entityQueryCount++;
                return List.of();
            }

            Map<BlockPos, BlockState> blocks;
            List<net.minecraft.world.item.ItemStack> dropped;
            net.minecraft.sounds.SoundEvent lastSound;
            net.minecraft.core.Holder<net.minecraft.world.level.gameevent.GameEvent> lastGameEvent;
            net.minecraft.world.level.gamerules.GameRules rules;

            @Override
            public net.minecraft.world.level.gamerules.GameRules getGameRules() {
                return rules;
            }

            @Override
            public boolean addFreshEntity(net.minecraft.world.entity.Entity e) {
                if (dropped != null && e instanceof net.minecraft.world.entity.item.ItemEntity ie) {
                    dropped.add(ie.getItem().copy());
                }
                return true;
            }

            @Override
            public boolean setBlock(BlockPos p, BlockState s, int flags, int recursionLeft) {
                if (blocks != null) blocks.put(p.immutable(), s);
                return true;
            }

            @Override
            public BlockState getBlockState(BlockPos p) {
                if (blocks != null) {
                    BlockState s = blocks.get(p);
                    if (s != null) return s;
                }
                return net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
            }

            @Override
            public void playSound(
                net.minecraft.world.entity.Entity except, BlockPos p,
                net.minecraft.sounds.SoundEvent sound, net.minecraft.sounds.SoundSource src,
                float vol, float pitch
            ) {
                lastSound = sound;
            }

            @Override
            public void gameEvent(
                net.minecraft.core.Holder<net.minecraft.world.level.gameevent.GameEvent> ev,
                net.minecraft.world.phys.Vec3 p,
                net.minecraft.world.level.gameevent.GameEvent.Context ctx
            ) {
                lastGameEvent = ev;
            }

            List<net.minecraft.core.particles.ParticleOptions> particles;
            double lastPx, lastPy, lastPz;
            int scheduledFluidTicks;

            @Override
            public net.minecraft.world.level.material.FluidState getFluidState(BlockPos p) {
                return getBlockState(p).getFluidState();
            }

            @Override
            public void addParticle(
                net.minecraft.core.particles.ParticleOptions opts,
                double x, double y, double z, double vx, double vy, double vz
            ) {
                if (particles != null) particles.add(opts);
                lastPx = x; lastPy = y; lastPz = z;
            }

            @Override
            public void scheduleTick(BlockPos p, net.minecraft.world.level.material.Fluid f, int delay) {
                scheduledFluidTicks++;
            }
        }

        private static <T> T allocUnsafe(Object unsafe, Class<T> type) throws Exception {
            return type.cast(Class.forName("sun.misc.Unsafe")
                .getMethod("allocateInstance", Class.class).invoke(unsafe, type));
        }

        private static void setField(Object target, Class<?> owner, String name, Object value) throws Exception {
            Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, value);
        }

        private static McntDefs.BlockBase baseForKind(int kind, String prefix, String plantId) {
            return switch (kind) {
                case McntDefs.BLOCK_BASE_STAIRS -> new McntDefs.BlockBase(kind, 0, "minecraft:stone");
                case McntDefs.BLOCK_BASE_STANDING_SIGN, McntDefs.BLOCK_BASE_CEILING_HANGING_SIGN ->
                    new McntDefs.BlockBase(kind, 0, "minecraft:oak");
                case McntDefs.BLOCK_BASE_WALL_SIGN ->
                    new McntDefs.BlockBase(kind, 0, prefix + McntDefs.BLOCK_BASE_STANDING_SIGN);
                case McntDefs.BLOCK_BASE_WALL_HANGING_SIGN ->
                    new McntDefs.BlockBase(kind, 0, prefix + McntDefs.BLOCK_BASE_CEILING_HANGING_SIGN);
                case McntDefs.BLOCK_BASE_WALL_SKULL ->
                    new McntDefs.BlockBase(kind, 0, prefix + McntDefs.BLOCK_BASE_SKULL);
                case McntDefs.BLOCK_BASE_FLOWER_POT -> new McntDefs.BlockBase(kind, 0, plantId);
                case McntDefs.BLOCK_BASE_FALLING -> new McntDefs.BlockBase(
                    kind, 0, "", McntDefs.BLOCK_BASE_FALLING_DUST_COLOR_SET, 0xDBD3A0);
                case McntDefs.BLOCK_BASE_CROP -> new McntDefs.BlockBase(kind, 0, "minecraft:wheat_seeds", 3);
                case McntDefs.BLOCK_BASE_BERRY_BUSH -> new McntDefs.BlockBase(kind, 0, "minecraft:sweet_berries");
                case McntDefs.BLOCK_BASE_GROWING_PLANT -> new McntDefs.BlockBase(
                    kind, 0, prefix + McntDefs.BLOCK_BASE_GROWING_PLANT_BODY, McntDefs.BLOCK_BASE_GROWING_PLANT_UP);
                case McntDefs.BLOCK_BASE_GROWING_PLANT_BODY -> new McntDefs.BlockBase(
                    kind, 0, prefix + McntDefs.BLOCK_BASE_GROWING_PLANT, McntDefs.BLOCK_BASE_GROWING_PLANT_UP);
                case McntDefs.BLOCK_BASE_TORCH -> new McntDefs.BlockBase(kind, 0, "minecraft:flame");
                case McntDefs.BLOCK_BASE_WALL_TORCH -> new McntDefs.BlockBase(kind, 0, prefix + McntDefs.BLOCK_BASE_TORCH);
                default -> new McntDefs.BlockBase(kind, 0, "");
            };
        }

        private static McntDefs.BlockDef makeDef(
            int defId, String id, long idHash, McntDefs.BlockBase base, boolean entityInside, int toolKindMask
        ) {
            int mblxFlags = entityInside ? McntDefs.MBLX_ENTITY_INSIDE_EVENT : 0;
            McntDefs.BlockExtras ex = new McntDefs.BlockExtras(
                mblxFlags, 0, 0, 0, 0, 0, 0, 1.0f, 0.0f, 0.0f, 0L, "", "");
            return new McntDefs.BlockDef(
                defId, id, idHash,
                1.5f, 6.0f, 0, 0, 0, toolKindMask, 0, McntDefs.BLK_TICKLESS, 0, 0, 0,
                base, List.of(), 0, ex);
        }

        private static void assertCaptured(
            CapturedEvent ev, McntDefs.BlockDef bd, BlockState state, BlockPos pos,
            int wantDim, int wantFlags, long wantEntityId, String label
        ) {
            long wantHash = Xxh64.hash(bd.id());
            check(ev.magic() == HostCallCodec.BLOCK_EVENT_MAILBOX_MAGIC
                && ev.version() == HostCallCodec.BLOCK_EVENT_MAILBOX_VERSION, label + " mailbox header");
            check(ev.kind() == HostCallCodec.BEV_ENTITY_INSIDE, label + " kind == BEV_ENTITY_INSIDE");
            check(ev.face() == 255 && ev.slot() == 0 && ev.aux() == 0, label + " face/slot/aux");
            check(ev.flags() == wantFlags, label + " entity flags expected " + wantFlags + " got " + ev.flags());
            check(ev.dim() == wantDim, label + " dim expected " + wantDim + " got " + ev.dim());
            check(ev.x() == pos.getX() && ev.y() == pos.getY() && ev.z() == pos.getZ(), label + " pos");
            check(ev.srcX() == pos.getX() && ev.srcY() == pos.getY() && ev.srcZ() == pos.getZ(), label + " srcPos");
            check(ev.defId() == bd.defId(), label + " zero-based defId expected " + bd.defId() + " got " + ev.defId());
            check(ev.stateId() == Block.getId(state), label + " stateId");
            check(ev.blockHash() == wantHash, label + " blockHash");
            check(ev.entityId() == wantEntityId, label + " entityId");
            check(ev.itemHash() == 0L && ev.itemCount() == 0 && ev.itemMeta() == 0, label + " empty item fields");
        }

        static void run() throws Exception {
            Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);

            StubBlockEventBackend be = new StubBlockEventBackend(NativeBackend.create());
            List<CapturedEvent> events = new ArrayList<>();
            long wantHookWord = HostCoreRuntime.EXT_HOOK_DISPATCH_TAG
                | Integer.toUnsignedLong(HostCoreRuntime.EXT_HOOK_ID_BLOCK_EVENT);
            be.onDispatch = hb -> {
                if (hb == wantHookWord) {
                    OffHeapRegion r = be.blockEventRegion;
                    check(r != null, "i1067: block event mailbox region published");
                    long b = 8L;
                    events.add(new CapturedEvent(
                        r.getIntLE(0L), r.getIntLE(4L),
                        r.getByte(b) & 0xFF, r.getByte(b + 1L) & 0xFF,
                        r.getByte(b + 2L) & 0xFF, r.getByte(b + 3L) & 0xFF,
                        r.getIntLE(b + 4L), r.getIntLE(b + 8L),
                        r.getIntLE(b + 12L), r.getIntLE(b + 16L), r.getIntLE(b + 20L),
                        r.getIntLE(b + 24L), r.getIntLE(b + 28L), r.getIntLE(b + 32L),
                        r.getIntLE(b + 36L), r.getIntLE(b + 40L),
                        r.getLongLE(b + 48L), r.getLongLE(b + 56L),
                        r.getLongLE(b + 64L), r.getIntLE(b + 72L), r.getIntLE(b + 76L)
                    ));
                }
                return 0;
            };

            HostCoreRuntime rt = new HostCoreRuntime(
                be, Files.createTempDirectory("mc264-i1067"),
                HostAbi.MC_26_4_1, true, false, true
            );
            try {
                check(rt.init(0L), "i1067: runtime init");
                rt.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostCoreRuntime.EXT_HOOK_ACTIVE_BIT);
                rt.syncHooksMask();
                check(rt.hasActiveExtHooks(), "i1067: ext hooks active");

                StubServerLevel sl = allocUnsafe(unsafe, StubServerLevel.class);
                setField(sl, net.minecraft.world.level.Level.class, "isClientSide", false);
                setField(sl, net.minecraft.world.level.Level.class, "random",
                    net.minecraft.util.RandomSource.create(1067L));
                setField(sl, net.minecraft.world.level.Level.class, "dimension",
                    net.minecraft.world.level.Level.OVERWORLD);

                net.minecraft.client.multiplayer.ClientLevel clientLevel =
                    allocUnsafe(unsafe, net.minecraft.client.multiplayer.ClientLevel.class);
                setField(clientLevel, net.minecraft.world.level.Level.class, "isClientSide", true);
                setField(clientLevel, net.minecraft.world.level.Level.class, "random",
                    net.minecraft.util.RandomSource.create(1068L));
                setField(clientLevel, net.minecraft.world.level.Level.class, "dimension",
                    net.minecraft.world.level.Level.OVERWORLD);

                net.minecraft.world.entity.Marker entity = new net.minecraft.world.entity.Marker(
                    net.minecraft.world.entity.EntityTypes.MARKER, sl);
                entity.setId(777);
                entity.setShiftKeyDown(true);
                int wantFlags = Mc264CraftBlockOps.entityFlags(entity);
                check((wantFlags & HostCallCodec.BEV_FLAG_SNEAKING) != 0, "i1067: sneaking flag set on test entity");
                long wantEntityId = Mc264Adapter.liveEntityId(777);
                BlockPos pos = new BlockPos(12, 64, -34);
                var noop = net.minecraft.world.entity.InsideBlockEffectApplier.NOOP;

                Mc264Adapter adapter = new Mc264Adapter(rt);
                Map<String, Block> local = new LinkedHashMap<>();

                // Plain MarrowBlock baseline (also reused as potted target for FLOWER_POT).
                McntDefs.BlockDef plainOnDef = makeDef(
                    200, "ei_test:plain_on", Xxh64.hash("ei_test:plain_on"),
                    McntDefs.BlockBase.NONE, true, 0);
                Block plainOn = adapter.registerBlockDef(plainOnDef, Identifier.parse(plainOnDef.id()), null, local);
                local.put(plainOnDef.id(), plainOn);
                events.clear();
                plainOn.defaultBlockState().entityInside(sl, pos, entity, noop, true);
                check(events.size() == 1, "i1067: plain MarrowBlock emits 1 BEV_ENTITY_INSIDE");
                assertCaptured(events.get(0), plainOnDef, plainOn.defaultBlockState(), pos,
                    0, wantFlags, wantEntityId, "i1067: plain_on");

                McntDefs.BlockDef plainOffDef = makeDef(
                    300, "ei_test:plain_off", Xxh64.hash("ei_test:plain_off"),
                    McntDefs.BlockBase.NONE, false, 0);
                Block plainOff = adapter.registerBlockDef(plainOffDef, Identifier.parse(plainOffDef.id()), null, local);
                local.put(plainOffDef.id(), plainOff);
                events.clear();
                plainOff.defaultBlockState().entityInside(sl, pos, entity, noop, true);
                check(events.isEmpty(), "i1067: unflagged plain MarrowBlock emits 0 events");

                // All 19 MBLB block bases (1..=BLOCK_BASE_MAX), flagged and unflagged.
                Set<Class<?>> seenClasses = new HashSet<>();
                Block flaggedFence = null;
                for (int kind = 1; kind <= McntDefs.BLOCK_BASE_MAX; kind++) {
                    // Use TOOL_AXE on BUTTON so it gets a wood BlockSetType (arrow-activated)
                    // and exercises ButtonBlock.entityInside -> checkPressed -> getEntitiesOfClass.
                    int toolMask = kind == McntDefs.BLOCK_BASE_BUTTON ? McntDefs.TOOL_AXE : 0;
                    boolean expectsVanillaQuery = kind == McntDefs.BLOCK_BASE_BUTTON
                        || kind == McntDefs.BLOCK_BASE_PRESSURE_PLATE;

                    String onId = "ei_test:on_" + kind;
                    // Leave idHash == 0 on FENCE to also verify effectiveHash(0, id) fallback.
                    long onHash = kind == McntDefs.BLOCK_BASE_FENCE ? 0L : Xxh64.hash(onId);
                    McntDefs.BlockDef onDef = makeDef(
                        200 + kind, onId, onHash,
                        baseForKind(kind, "ei_test:on_", plainOnDef.id()), true, toolMask);
                    Block onBlk = adapter.registerBlockDef(onDef, Identifier.parse(onId), null, local);
                    local.put(onId, onBlk);
                    seenClasses.add(onBlk.getClass());
                    if (kind == McntDefs.BLOCK_BASE_FENCE) flaggedFence = onBlk;

                    BlockState onState = onBlk.defaultBlockState();
                    String onLabel = "i1067: " + onBlk.getClass().getSimpleName() + " (kind=" + kind + ", flagged)";

                    events.clear();
                    int queriesBefore = sl.entityQueryCount;
                    onState.entityInside(sl, pos, entity, noop, true);
                    check(events.size() == 1, onLabel + " emits 1 BEV_ENTITY_INSIDE (got " + events.size() + ")");
                    assertCaptured(events.get(0), onDef, onState, pos, 0, wantFlags, wantEntityId, onLabel);
                    if (expectsVanillaQuery) {
                        check(sl.entityQueryCount == queriesBefore + 1,
                            onLabel + " preserves vanilla super.entityInside");
                    }

                    // Client-side and null-entity guards.
                    events.clear();
                    onState.entityInside(clientLevel, pos, entity, noop, true);
                    check(events.isEmpty(), onLabel + " ignores client level");

                    events.clear();
                    onState.entityInside(sl, pos, null, noop, true);
                    check(events.isEmpty(), onLabel + " ignores null entity");

                    // Unflagged counterpart must not emit, while still preserving vanilla super.entityInside.
                    String offId = "ei_test:off_" + kind;
                    McntDefs.BlockDef offDef = makeDef(
                        300 + kind, offId, Xxh64.hash(offId),
                        baseForKind(kind, "ei_test:off_", plainOffDef.id()), false, toolMask);
                    Block offBlk = adapter.registerBlockDef(offDef, Identifier.parse(offId), null, local);
                    local.put(offId, offBlk);
                    String offLabel = "i1067: " + offBlk.getClass().getSimpleName() + " (kind=" + kind + ", unflagged)";

                    events.clear();
                    int offQueriesBefore = sl.entityQueryCount;
                    offBlk.defaultBlockState().entityInside(sl, pos, entity, noop, true);
                    check(events.isEmpty(), offLabel + " emits 0 events");
                    if (expectsVanillaQuery) {
                        check(sl.entityQueryCount == offQueriesBefore + 1,
                            offLabel + " preserves vanilla super.entityInside");
                    }
                }

                // Also exercise the two underwater LiquidBlockContainer growing-plant subclasses.
                int waterParam = McntDefs.BLOCK_BASE_GROWING_PLANT_UP | McntDefs.BLOCK_BASE_GROWING_PLANT_IN_WATER;
                McntDefs.BlockDef[] waterDefs = new McntDefs.BlockDef[] {
                    makeDef(290, "ei_test:water_head_on", Xxh64.hash("ei_test:water_head_on"),
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_GROWING_PLANT, 0, "ei_test:water_body_on", waterParam),
                        true, 0),
                    makeDef(291, "ei_test:water_body_on", Xxh64.hash("ei_test:water_body_on"),
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_GROWING_PLANT_BODY, 0, "ei_test:water_head_on", waterParam),
                        true, 0),
                    makeDef(294, "ei_test:water_torch_on", Xxh64.hash("ei_test:water_torch_on"),
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_TORCH, 0, "minecraft:soul_fire_flame", McntDefs.BLOCK_BASE_TORCH_WATERLOGGABLE),
                        true, 0),
                    makeDef(295, "ei_test:water_wall_torch_on", Xxh64.hash("ei_test:water_wall_torch_on"),
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_WALL_TORCH, 0, "ei_test:water_torch_on", McntDefs.BLOCK_BASE_TORCH_WATERLOGGABLE),
                        true, 0),
                    makeDef(296, "ei_test:powered_rail_on", Xxh64.hash("ei_test:powered_rail_on"),
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_RAIL, 0, "", McntDefs.RAIL_KIND_POWERED),
                        true, 0),
                    makeDef(297, "ei_test:activator_rail_on", Xxh64.hash("ei_test:activator_rail_on"),
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_RAIL, 0, "", McntDefs.RAIL_KIND_ACTIVATOR),
                        true, 0),
                    makeDef(298, "ei_test:detector_rail_on", Xxh64.hash("ei_test:detector_rail_on"),
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_RAIL, 0, "", McntDefs.RAIL_KIND_DETECTOR),
                        true, 0),
                    lightBaseDef(299, "ei_test:axis_slab_on", 0, McntDefs.STATE_AXIS, McntDefs.BLK_TICKLESS,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_SLAB, 0, ""), McntDefs.MBLX_ENTITY_INSIDE_EVENT, 0),
                    lightBaseDef(300, "ei_test:facing_slab_on", 0, McntDefs.STATE_FACING, McntDefs.BLK_TICKLESS,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_SLAB, 0, ""), McntDefs.MBLX_ENTITY_INSIDE_EVENT, 0),
                };
                for (McntDefs.BlockDef wd : waterDefs) {
                    Block wb = adapter.registerBlockDef(wd, Identifier.parse(wd.id()), null, local);
                    local.put(wd.id(), wb);
                    seenClasses.add(wb.getClass());
                    events.clear();
                    BlockState st = wb instanceof net.minecraft.world.level.block.DetectorRailBlock
                        ? wb.defaultBlockState().setValue(net.minecraft.world.level.block.DetectorRailBlock.POWERED, true)
                        : wb.defaultBlockState();
                    st.entityInside(sl, pos, entity, noop, true);
                    check(events.size() == 1, "i1067: " + wb.getClass().getSimpleName() + " emits 1 BEV_ENTITY_INSIDE");
                    assertCaptured(events.get(0), wd, st, pos, 0, wantFlags, wantEntityId, wd.id());
                }
                // #1967: isRailBlock matches custom Powered/Activator rails strictly against their vanilla counterpart.
                Block rPlainB = local.get("ei_test:on_" + McntDefs.BLOCK_BASE_RAIL);
                Block rPowB = local.get("ei_test:powered_rail_on");
                Block rActB = local.get("ei_test:activator_rail_on");
                Block rDetB = local.get("ei_test:detector_rail_on");
                check(!MarrowBlockBases.isRailBlock(null, Blocks.POWERED_RAIL), "i1967: null state false");
                check(MarrowBlockBases.isRailBlock(Blocks.POWERED_RAIL.defaultBlockState(), Blocks.POWERED_RAIL), "i1967: vanilla powered");
                check(MarrowBlockBases.isRailBlock(rPowB.defaultBlockState(), Blocks.POWERED_RAIL), "i1967: custom powered matches POWERED_RAIL");
                check(!MarrowBlockBases.isRailBlock(rPowB.defaultBlockState(), Blocks.ACTIVATOR_RAIL), "i1967: custom powered != ACTIVATOR_RAIL");
                check(MarrowBlockBases.isRailBlock(rActB.defaultBlockState(), Blocks.ACTIVATOR_RAIL), "i1967: custom activator matches ACTIVATOR_RAIL");
                check(!MarrowBlockBases.isRailBlock(rActB.defaultBlockState(), Blocks.POWERED_RAIL), "i1967: custom activator != POWERED_RAIL");
                check(!MarrowBlockBases.isRailBlock(rPlainB.defaultBlockState(), Blocks.POWERED_RAIL), "i1967: plain != POWERED_RAIL");
                check(!MarrowBlockBases.isRailBlock(rDetB.defaultBlockState(), Blocks.POWERED_RAIL), "i1967: detector != POWERED_RAIL");
                check(!MarrowBlockBases.isRailBlock(rDetB.defaultBlockState(), Blocks.ACTIVATOR_RAIL), "i1967: detector != ACTIVATOR_RAIL");

                // #2017: MarrowAxisSlabBlock and MarrowFacingSlabBlock state counts, defaults, rotate, mirror, and placement.
                {
                    Block axB = local.get("ei_test:axis_slab_on");
                    Block fcB = local.get("ei_test:facing_slab_on");
                    check(axB instanceof MarrowBlockBases.MarrowAxisSlabBlock, "i2017: axis slab class");
                    check(fcB instanceof MarrowBlockBases.MarrowFacingSlabBlock, "i2017: facing slab class");
                    check(axB.getStateDefinition().getPossibleStates().size() == 18, "i2017: axis slab has 18 states");
                    check(fcB.getStateDefinition().getPossibleStates().size() == 24, "i2017: facing slab has 24 states");
                    check(Mc264RegistrySwap.expectedStateCount(
                        lightBaseDef(0, "t:ax", 0, McntDefs.STATE_AXIS, 0, new McntDefs.BlockBase(McntDefs.BLOCK_BASE_SLAB, 0, ""), 0, 0)) == 18,
                        "i2017: expectedStateCountLong axis slab == 18");
                    check(Mc264RegistrySwap.expectedStateCount(
                        lightBaseDef(0, "t:fc", 0, McntDefs.STATE_FACING, 0, new McntDefs.BlockBase(McntDefs.BLOCK_BASE_SLAB, 0, ""), 0, 0)) == 24,
                        "i2017: expectedStateCountLong facing slab == 24");
                    check(Mc264RegistrySwap.expectedStateCount(
                        lightBaseDef(0, "t:pl", 0, 0, 0, new McntDefs.BlockBase(McntDefs.BLOCK_BASE_SLAB, 0, ""), 0, 0)) == 6,
                        "i2017: expectedStateCountLong plain slab == 6");

                    BlockState axDef = axB.defaultBlockState();
                    check(axDef.getValue(BlockStateProperties.AXIS) == Direction.Axis.Y
                        && axDef.getValue(net.minecraft.world.level.block.SlabBlock.TYPE) == net.minecraft.world.level.block.state.properties.SlabType.BOTTOM
                        && !axDef.getValue(net.minecraft.world.level.block.SlabBlock.WATERLOGGED),
                        "i2017: axis slab default state");
                    BlockState axX = axDef.setValue(BlockStateProperties.AXIS, Direction.Axis.X);
                    check(axX.rotate(net.minecraft.world.level.block.Rotation.CLOCKWISE_90).getValue(BlockStateProperties.AXIS) == Direction.Axis.Z
                        && axX.rotate(net.minecraft.world.level.block.Rotation.CLOCKWISE_180).getValue(BlockStateProperties.AXIS) == Direction.Axis.X
                        && axDef.rotate(net.minecraft.world.level.block.Rotation.CLOCKWISE_90).getValue(BlockStateProperties.AXIS) == Direction.Axis.Y
                        && axX.mirror(net.minecraft.world.level.block.Mirror.FRONT_BACK).getValue(BlockStateProperties.AXIS) == Direction.Axis.X,
                        "i2017: axis slab rotate/mirror");

                    BlockState fcDef = fcB.defaultBlockState();
                    check(fcDef.getValue(BlockStateProperties.HORIZONTAL_FACING) == Direction.NORTH
                        && fcDef.getValue(net.minecraft.world.level.block.SlabBlock.TYPE) == net.minecraft.world.level.block.state.properties.SlabType.BOTTOM
                        && !fcDef.getValue(net.minecraft.world.level.block.SlabBlock.WATERLOGGED),
                        "i2017: facing slab default state");
                    check(fcDef.rotate(net.minecraft.world.level.block.Rotation.CLOCKWISE_90).getValue(BlockStateProperties.HORIZONTAL_FACING) == Direction.EAST
                        && fcDef.mirror(net.minecraft.world.level.block.Mirror.LEFT_RIGHT).getValue(BlockStateProperties.HORIZONTAL_FACING) == Direction.SOUTH
                        && fcDef.setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.EAST)
                            .mirror(net.minecraft.world.level.block.Mirror.FRONT_BACK).getValue(BlockStateProperties.HORIZONTAL_FACING) == Direction.WEST,
                        "i2017: facing slab rotate/mirror");

                    // Placement: first half sets axis/facing; second half preserves existing axis/facing and clears waterlogged.
                    BlockPos sp = new BlockPos(50, 64, 50);
                    Map<BlockPos, BlockState> prevBlocks = sl.blocks;
                    sl.blocks = new HashMap<>();
                    try {
                        net.minecraft.world.phys.BlockHitResult hitEast = new net.minecraft.world.phys.BlockHitResult(
                            new net.minecraft.world.phys.Vec3(50.5, 64.2, 50.5), Direction.EAST, sp, false);
                        net.minecraft.world.item.context.BlockPlaceContext ctxEast =
                            new net.minecraft.world.item.context.BlockPlaceContext(sl, null, net.minecraft.world.InteractionHand.MAIN_HAND, net.minecraft.world.item.ItemStack.EMPTY, hitEast) {
                                @Override public BlockPos getClickedPos() { return sp; }
                                @Override public Direction getHorizontalDirection() { return Direction.WEST; }
                                @Override public Direction getNearestLookingDirection() { return Direction.SOUTH; }
                            };
                        BlockState pAx1 = axB.getStateForPlacement(ctxEast);
                        check(pAx1.getValue(BlockStateProperties.AXIS) == Direction.Axis.X
                            && pAx1.getValue(net.minecraft.world.level.block.SlabBlock.TYPE) == net.minecraft.world.level.block.state.properties.SlabType.BOTTOM,
                            "i2017: axis slab first half uses clicked face axis");
                        // BLK_AXIS_FROM_LOOK takes nearest looking direction (SOUTH -> Z) instead of clicked face (EAST -> X).
                        Block axLookB = adapter.registerBlockDef(
                            lightBaseDef(301, "ei_test:axis_look_slab", 0, McntDefs.STATE_AXIS, McntDefs.BLK_TICKLESS | McntDefs.BLK_AXIS_FROM_LOOK,
                                new McntDefs.BlockBase(McntDefs.BLOCK_BASE_SLAB, 0, ""), 0, 0),
                            Identifier.parse("ei_test:axis_look_slab"), null, local);
                        check(axLookB.getStateForPlacement(ctxEast).getValue(BlockStateProperties.AXIS) == Direction.Axis.Z,
                            "i2017: axis slab honors BLK_AXIS_FROM_LOOK");
                        // Second half placed from UP onto waterlogged axis=X bottom preserves axis=X and clears waterlogged.
                        sl.blocks.put(sp, axX.setValue(net.minecraft.world.level.block.SlabBlock.WATERLOGGED, Boolean.TRUE));
                        net.minecraft.world.item.context.BlockPlaceContext ctxUp =
                            new net.minecraft.world.item.context.BlockPlaceContext(sl, null, net.minecraft.world.InteractionHand.MAIN_HAND, net.minecraft.world.item.ItemStack.EMPTY,
                                new net.minecraft.world.phys.BlockHitResult(new net.minecraft.world.phys.Vec3(50.5, 64.5, 50.5), Direction.UP, sp, false)) {
                                @Override public BlockPos getClickedPos() { return sp; }
                                @Override public Direction getHorizontalDirection() { return Direction.NORTH; }
                            };
                        BlockState pAx2 = axB.getStateForPlacement(ctxUp);
                        check(pAx2.getValue(net.minecraft.world.level.block.SlabBlock.TYPE) == net.minecraft.world.level.block.state.properties.SlabType.DOUBLE
                            && pAx2.getValue(BlockStateProperties.AXIS) == Direction.Axis.X
                            && !pAx2.getValue(net.minecraft.world.level.block.SlabBlock.WATERLOGGED),
                            "i2017: axis slab second half preserves axis and clears waterlogged");

                        sl.blocks.remove(sp);
                        BlockState pFc1 = fcB.getStateForPlacement(ctxEast);
                        check(pFc1.getValue(BlockStateProperties.HORIZONTAL_FACING) == Direction.EAST,
                            "i2017: facing slab first half faces opposite horizontal look (WEST -> EAST)");
                        sl.blocks.put(sp, pFc1.setValue(net.minecraft.world.level.block.SlabBlock.WATERLOGGED, Boolean.TRUE));
                        BlockState pFc2 = fcB.getStateForPlacement(ctxUp);
                        check(pFc2.getValue(net.minecraft.world.level.block.SlabBlock.TYPE) == net.minecraft.world.level.block.state.properties.SlabType.DOUBLE
                            && pFc2.getValue(BlockStateProperties.HORIZONTAL_FACING) == Direction.EAST
                            && !pFc2.getValue(net.minecraft.world.level.block.SlabBlock.WATERLOGGED),
                            "i2017: facing slab second half preserves facing and clears waterlogged");
                    } finally {
                        sl.blocks = prevBlocks;
                    }
                }

                // Confirm every concrete Block subclass declared in MarrowBlockBases was exercised.
                Set<Class<?>> expectedClasses = new HashSet<>();
                for (Class<?> dc : MarrowBlockBases.class.getDeclaredClasses()) {
                    if (Block.class.isAssignableFrom(dc)) {
                        expectedClasses.add(dc);
                    }
                }
                check(expectedClasses.size() == McntDefs.BLOCK_BASE_MAX + 8 && seenClasses.equals(expectedClasses),
                    "i1067: exercised every MarrowBlockBases Block subclass (" + seenClasses.size() + ")");

                // #1230: verify BerryBush picking (custom fruit, count, sound, GameEvent, reset to age 1,
                // missing fruit fail-closed), Crop.growCrops clamping to max_age=3, and DoublePlant.setPlacedBy.
                sl.blocks = new LinkedHashMap<>();
                sl.dropped = new ArrayList<>();
                sl.rules = new net.minecraft.world.level.gamerules.GameRules(
                    net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS);
                var hit = new net.minecraft.world.phys.BlockHitResult(
                    net.minecraft.world.phys.Vec3.atCenterOf(pos), net.minecraft.core.Direction.UP, pos, false);
                var bushDef = makeDef(292, "ei_test:apple_bush", Xxh64.hash("ei_test:apple_bush"),
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_BERRY_BUSH, 0, "minecraft:golden_apple"), false, 0);
                var appleBush = (MarrowBlockBases.MarrowBerryBushBlock)
                    adapter.registerBlockDef(bushDef, Identifier.parse(bushDef.id()), null, local);
                var ageProp = net.minecraft.world.level.block.SweetBerryBushBlock.AGE;
                check(appleBush.useWithoutItem(appleBush.defaultBlockState().setValue(ageProp, 1), sl, pos, null, hit)
                        == net.minecraft.world.InteractionResult.PASS && sl.dropped.isEmpty(),
                    "i1230: berry bush age 1 does not pick");
                sl.lastSound = null;
                sl.lastGameEvent = null;
                check(appleBush.useWithoutItem(appleBush.defaultBlockState().setValue(ageProp, 2), sl, pos, null, hit)
                        == net.minecraft.world.InteractionResult.SUCCESS
                        && sl.dropped.size() == 1
                        && sl.dropped.get(0).is(net.minecraft.world.item.Items.GOLDEN_APPLE)
                        && sl.dropped.get(0).getCount() >= 1 && sl.dropped.get(0).getCount() <= 2
                        && sl.blocks.get(pos).getValue(ageProp) == 1
                        && sl.lastSound == net.minecraft.sounds.SoundEvents.SWEET_BERRY_BUSH_PICK_BERRIES
                        && sl.lastGameEvent == net.minecraft.world.level.gameevent.GameEvent.BLOCK_CHANGE,
                    "i1230: berry bush age 2 drops 1..2 custom fruit, plays sound, emits BLOCK_CHANGE, resets to age 1");
                sl.dropped.clear();
                check(appleBush.useWithoutItem(appleBush.defaultBlockState().setValue(ageProp, 3), sl, pos, null, hit)
                        == net.minecraft.world.InteractionResult.SUCCESS
                        && sl.dropped.size() == 1
                        && sl.dropped.get(0).getCount() >= 2 && sl.dropped.get(0).getCount() <= 3,
                    "i1230: berry bush age 3 drops 2..3 custom fruit");
                var badBushDef = makeDef(293, "ei_test:missing_bush", Xxh64.hash("ei_test:missing_bush"),
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_BERRY_BUSH, 0, "ei_test:no_fruit"), false, 0);
                var badBush = (MarrowBlockBases.MarrowBerryBushBlock)
                    adapter.registerBlockDef(badBushDef, Identifier.parse(badBushDef.id()), null, local);
                sl.dropped.clear();
                sl.blocks.clear();
                check(badBush.useWithoutItem(badBush.defaultBlockState().setValue(ageProp, 3), sl, pos, null, hit)
                        == net.minecraft.world.InteractionResult.PASS
                        && sl.dropped.isEmpty() && !sl.blocks.containsKey(pos),
                    "i1230: berry bush with missing fruit fails closed without resetting age");
                var crop3 = (MarrowBlockBases.MarrowCropBlock) local.get("ei_test:on_" + McntDefs.BLOCK_BASE_CROP);
                crop3.growCrops(sl, pos, crop3.getStateForAge(2));
                check(sl.blocks.get(pos).getValue(crop3.getAgeProperty()) == 3,
                    "i1230: crop growCrops clamps to max_age=3");
                var dbl = (MarrowBlockBases.MarrowDoublePlantBlock) local.get("ei_test:on_" + McntDefs.BLOCK_BASE_DOUBLE_PLANT);
                sl.blocks.clear();
                dbl.setPlacedBy(sl, pos, dbl.defaultBlockState(), null, net.minecraft.world.item.ItemStack.EMPTY);
                check(sl.blocks.get(pos.above()) != null
                        && sl.blocks.get(pos.above()).is(dbl)
                        && sl.blocks.get(pos.above()).getValue(net.minecraft.world.level.block.DoublePlantBlock.HALF)
                            == net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER,
                    "i1230: double plant setPlacedBy places UPPER half above");

                // #1259: verify Torch & WallTorch support (fence/wall), waterlogging (placement, fluid tick,
                // pop on wall removal), and animateTick (dry smoke+flame, waterlogged no smoke, empty/non-simple).
                sl.particles = new ArrayList<>();
                sl.blocks.clear();
                var rng = net.minecraft.util.RandomSource.create(1259L);
                var wlProp = net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED;
                var wTorch = (MarrowBlockBases.MarrowWaterloggedTorchBlock) local.get("ei_test:water_torch_on");
                var wwTorch = (MarrowBlockBases.MarrowWaterloggedWallTorchBlock) local.get("ei_test:water_wall_torch_on");
                var dTorch = (MarrowBlockBases.MarrowTorchBlock) local.get("ei_test:on_" + McntDefs.BLOCK_BASE_TORCH);
                sl.blocks.put(pos.below(), Blocks.OAK_FENCE.defaultBlockState());
                check(dTorch.defaultBlockState().canSurvive(sl, pos) && wTorch.defaultBlockState().canSurvive(sl, pos),
                    "i1259: standing torch survives on fence center");
                sl.blocks.remove(pos.below());
                check(!dTorch.defaultBlockState().canSurvive(sl, pos), "i1259: standing torch rejects air below");

                // Placement in source water sets waterlogged=true; in air sets waterlogged=false.
                sl.blocks.put(pos.below(), Blocks.STONE.defaultBlockState());
                sl.blocks.put(pos, Blocks.WATER.defaultBlockState());
                var inWaterCtx = new net.minecraft.world.item.context.DirectionalPlaceContext(
                    sl, pos, Direction.DOWN, net.minecraft.world.item.ItemStack.EMPTY, Direction.UP);
                check(wTorch.getStateForPlacement(inWaterCtx).getValue(wlProp),
                    "i1259: waterloggable torch placed in source water is waterlogged");
                sl.blocks.put(pos.west(), Blocks.STONE.defaultBlockState());
                var wallWaterCtx = new net.minecraft.world.item.context.DirectionalPlaceContext(
                    sl, pos, Direction.WEST, net.minecraft.world.item.ItemStack.EMPTY, Direction.EAST);
                BlockState wwPlaced = wwTorch.getStateForPlacement(wallWaterCtx);
                check(wwPlaced != null && wwPlaced.getValue(wlProp)
                        && wwPlaced.getValue(net.minecraft.world.level.block.WallTorchBlock.FACING) == Direction.EAST,
                    "i1259: waterloggable wall torch faces EAST off west wall and is waterlogged");
                sl.blocks.remove(pos);
                var inAirCtx = new net.minecraft.world.item.context.DirectionalPlaceContext(
                    sl, pos, Direction.DOWN, net.minecraft.world.item.ItemStack.EMPTY, Direction.UP);
                check(!wTorch.getStateForPlacement(inAirCtx).getValue(wlProp),
                    "i1259: waterloggable torch placed in air is dry");

                // updateShape schedules water tick when waterlogged and pops to AIR when supporting wall goes.
                sl.scheduledFluidTicks = 0;
                BlockState kept = wwTorch.updateShape(
                    wwPlaced, sl, sl, pos, Direction.NORTH, pos.north(), Blocks.AIR.defaultBlockState(), rng);
                check(kept == wwPlaced && sl.scheduledFluidTicks == 1,
                    "i1259: waterlogged wall torch schedules water tick on updateShape");
                sl.blocks.remove(pos.west());
                BlockState popped = wwTorch.updateShape(
                    wwPlaced, sl, sl, pos, Direction.WEST, pos.west(), Blocks.AIR.defaultBlockState(), rng);
                check(popped.isAir(), "i1259: wall torch pops to AIR when supporting wall is removed");

                // animateTick: dry spawns SMOKE + flame; waterlogged suppresses SMOKE; wall offsets match vanilla.
                sl.particles.clear();
                wTorch.animateTick(wTorch.defaultBlockState(), sl, pos, rng);
                check(sl.particles.size() == 2
                        && sl.particles.get(0) == net.minecraft.core.particles.ParticleTypes.SMOKE
                        && sl.particles.get(1) == net.minecraft.core.particles.ParticleTypes.SOUL_FIRE_FLAME,
                    "i1259: dry torch emits SMOKE + configured flame");
                sl.particles.clear();
                wTorch.animateTick(wTorch.defaultBlockState().setValue(wlProp, true), sl, pos, rng);
                check(sl.particles.size() == 1
                        && sl.particles.get(0) == net.minecraft.core.particles.ParticleTypes.SOUL_FIRE_FLAME,
                    "i1259: waterlogged torch suppresses SMOKE and still emits flame");
                sl.particles.clear();
                wwTorch.animateTick(wwPlaced, sl, pos, rng);
                check(sl.particles.size() == 1
                        && sl.particles.get(0) == net.minecraft.core.particles.ParticleTypes.SOUL_FIRE_FLAME
                        && Math.abs(sl.lastPx - (pos.getX() + 0.5d - 0.27d)) < 1e-9
                        && Math.abs(sl.lastPy - (pos.getY() + 0.92d)) < 1e-9
                        && Math.abs(sl.lastPz - (pos.getZ() + 0.5d)) < 1e-9,
                    "i1259: waterlogged wall torch emits inherited flame at vanilla wall offset without SMOKE");

                // Empty particle and non-SimpleParticleType (minecraft:dust) emit nothing and never crash.
                var emptyT = (MarrowBlockBases.MarrowTorchBlock) adapter.registerBlockDef(
                    makeDef(296, "ei_test:empty_torch", Xxh64.hash("ei_test:empty_torch"),
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_TORCH, 0, ""), false, 0),
                    Identifier.parse("ei_test:empty_torch"), null, local);
                var dustT = (MarrowBlockBases.MarrowTorchBlock) adapter.registerBlockDef(
                    makeDef(297, "ei_test:dust_torch", Xxh64.hash("ei_test:dust_torch"),
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_TORCH, 0, "minecraft:dust"), false, 0),
                    Identifier.parse("ei_test:dust_torch"), null, local);
                sl.particles.clear();
                emptyT.animateTick(emptyT.defaultBlockState(), sl, pos, rng);
                dustT.animateTick(dustT.defaultBlockState(), sl, pos, rng);
                check(sl.particles.isEmpty(), "i1259: empty and non-SimpleParticleType torches emit no particles");

                // #4168: BLK_CONSUME_USE_CLIENT suppresses client-side BlockItem placement prediction
                // on opt-in interactive blocks while keeping decorative blocks and server dispatch unchanged.
                {
                    var decoDef = lightBaseDef(305, "ei_test:deco_4168", 0, 0,
                        McntDefs.BLK_OPAQUE | McntDefs.BLK_TICKLESS, McntDefs.BlockBase.NONE, 0, 0);
                    var drawerDef = lightBaseDef(306, "ei_test:drawer_4168", 0, 0,
                        McntDefs.BLK_OPAQUE | McntDefs.BLK_TICKLESS | McntDefs.BLK_CONSUME_USE_CLIENT,
                        McntDefs.BlockBase.NONE, 0, 0);
                    var baseDecoDef = lightBaseDef(307, "ei_test:pillar_deco_4168", 0, 0,
                        McntDefs.BLK_OPAQUE | McntDefs.BLK_TICKLESS,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_PILLAR, 0, ""), 0, 0);
                    var baseUseDef = lightBaseDef(308, "ei_test:pillar_use_4168", 0, 0,
                        McntDefs.BLK_OPAQUE | McntDefs.BLK_TICKLESS | McntDefs.BLK_CONSUME_USE_CLIENT,
                        new McntDefs.BlockBase(McntDefs.BLOCK_BASE_PILLAR, 0, ""), 0, 0);
                    MarrowBlock decoBlk = (MarrowBlock) adapter.registerBlockDef(
                        decoDef, Identifier.parse(decoDef.id()), null, local);
                    MarrowBlock drawerBlk = (MarrowBlock) adapter.registerBlockDef(
                        drawerDef, Identifier.parse(drawerDef.id()), null, local);
                    Block baseDecoBlk = adapter.registerBlockDef(
                        baseDecoDef, Identifier.parse(baseDecoDef.id()), null, local);
                    Block baseUseBlk = adapter.registerBlockDef(
                        baseUseDef, Identifier.parse(baseUseDef.id()), null, local);
                    check(!decoBlk.isConsumeUseClientFlag() && drawerBlk.isConsumeUseClientFlag(),
                        "i4168: applyExtraFlags wires BLK_CONSUME_USE_CLIENT");
                    check(!Mc264CraftBlockOps.isConsumeUseClientBlock(baseDecoBlk)
                            && Mc264CraftBlockOps.isConsumeUseClientBlock(baseUseBlk),
                        "i4168: registerBlockMetadata tracks BLK_CONSUME_USE_CLIENT for BlockBase");

                    var cobble = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.COBBLESTONE, 64);
                    var empty = net.minecraft.world.item.ItemStack.EMPTY;
                    var mainHand = net.minecraft.world.InteractionHand.MAIN_HAND;
                    var cHit = new net.minecraft.world.phys.BlockHitResult(
                        net.minecraft.world.phys.Vec3.atCenterOf(pos), net.minecraft.core.Direction.NORTH, pos, false);

                    // Client: decorative block stays PASS (allows placement prediction).
                    check(decoBlk.useItemOn(cobble, decoBlk.defaultBlockState(), clientLevel, pos, null, mainHand, cHit)
                            == net.minecraft.world.InteractionResult.PASS,
                        "i4168: decorative MarrowBlock.useItemOn returns PASS on client");
                    check(decoBlk.useWithoutItem(decoBlk.defaultBlockState(), clientLevel, pos, null, cHit)
                            == net.minecraft.world.InteractionResult.PASS,
                        "i4168: decorative MarrowBlock.useWithoutItem returns PASS on client");

                    // Client: BLK_CONSUME_USE_CLIENT returns SUCCESS (consumesAction, skips BlockItem prediction).
                    var drawerItemRes = drawerBlk.useItemOn(
                        cobble, drawerBlk.defaultBlockState(), clientLevel, pos, null, mainHand, cHit);
                    check(drawerItemRes == net.minecraft.world.InteractionResult.SUCCESS && drawerItemRes.consumesAction(),
                        "i4168: interactive MarrowBlock.useItemOn returns SUCCESS on client");
                    check(drawerBlk.useItemOn(empty, drawerBlk.defaultBlockState(), clientLevel, pos, null, mainHand, cHit)
                            == net.minecraft.world.InteractionResult.TRY_WITH_EMPTY_HAND,
                        "i4168: empty-hand useItemOn still returns TRY_WITH_EMPTY_HAND");
                    var drawerEmptyRes = drawerBlk.useWithoutItem(
                        drawerBlk.defaultBlockState(), clientLevel, pos, null, cHit);
                    check(drawerEmptyRes == net.minecraft.world.InteractionResult.SUCCESS && drawerEmptyRes.consumesAction(),
                        "i4168: interactive MarrowBlock.useWithoutItem returns SUCCESS on client");

                    // Client: BlockBase respects BLK_CONSUME_USE_CLIENT via fireInteract.
                    check(!baseDecoBlk.defaultBlockState().useItemOn(cobble, clientLevel, null, mainHand, cHit).consumesAction(),
                        "i4168: decorative BlockBase does not consume client useItemOn");
                    check(baseUseBlk.defaultBlockState().useItemOn(cobble, clientLevel, null, mainHand, cHit).consumesAction(),
                        "i4168: interactive BlockBase consumes client useItemOn");

                    // Server: still dispatches HOOK_BLOCK_INTERACT and honors cancel_event().
                    var prevDispatch = be.onDispatch;
                    long prevMask = rt.hostFrame().getLong(HostAbi.HF_ACTIVE_HOOKS_MASK);
                    final int[] cancelRc = { 0 };
                    final int[] interactCalls = { 0 };
                    try {
                        rt.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, prevMask | HostAbi.HOOK_BLOCK_INTERACT);
                        rt.syncHooksMask();
                        be.onDispatch = hb -> {
                            if (hb == HostAbi.HOOK_BLOCK_INTERACT) {
                                interactCalls[0]++;
                                return cancelRc[0];
                            }
                            return prevDispatch.applyAsInt(hb);
                        };
                        var p1 = pos.offset(0, 0, 1);
                        var h1 = new net.minecraft.world.phys.BlockHitResult(
                            net.minecraft.world.phys.Vec3.atCenterOf(p1), net.minecraft.core.Direction.NORTH, p1, false);
                        check(drawerBlk.useItemOn(cobble, drawerBlk.defaultBlockState(), sl, p1, null, mainHand, h1)
                                == net.minecraft.world.InteractionResult.PASS && interactCalls[0] == 1,
                            "i4168: server useItemOn returns PASS when hook does not cancel");

                        cancelRc[0] = HostAbi.OUT_CANCEL_EVENT;
                        var p2 = pos.offset(0, 0, 2);
                        var h2 = new net.minecraft.world.phys.BlockHitResult(
                            net.minecraft.world.phys.Vec3.atCenterOf(p2), net.minecraft.core.Direction.NORTH, p2, false);
                        check(drawerBlk.useItemOn(cobble, drawerBlk.defaultBlockState(), sl, p2, null, mainHand, h2)
                                == net.minecraft.world.InteractionResult.SUCCESS_SERVER && interactCalls[0] == 2,
                            "i4168: server useItemOn returns SUCCESS_SERVER when hook cancels");

                        var p3 = pos.offset(0, 0, 3);
                        var h3 = new net.minecraft.world.phys.BlockHitResult(
                            net.minecraft.world.phys.Vec3.atCenterOf(p3), net.minecraft.core.Direction.NORTH, p3, false);
                        check(drawerBlk.useWithoutItem(drawerBlk.defaultBlockState(), sl, p3, null, h3)
                                == net.minecraft.world.InteractionResult.SUCCESS_SERVER && interactCalls[0] == 3,
                            "i4168: server useWithoutItem returns SUCCESS_SERVER when hook cancels");
                    } finally {
                        be.onDispatch = prevDispatch;
                        rt.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, prevMask);
                        rt.syncHooksMask();
                    }
                }
                // Non-overworld dimension ID propagates cleanly.
                check(flaggedFence != null, "i1067: flaggedFence registered");
                setField(sl, net.minecraft.world.level.Level.class, "dimension",
                    net.minecraft.world.level.Level.NETHER);
                events.clear();
                flaggedFence.defaultBlockState().entityInside(sl, pos, entity, noop, false);
                check(events.size() == 1 && events.get(0).dim() == -1,
                    "i1067: nether dimension ID (-1) propagated");

                // Inactive ext hooks suppress dispatch.
                rt.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, 0L);
                rt.syncHooksMask();
                check(!rt.hasActiveExtHooks(), "i1067: ext hooks cleared");
                events.clear();
                flaggedFence.defaultBlockState().entityInside(sl, pos, entity, noop, true);
                check(events.isEmpty(), "i1067: no dispatch when ext hooks inactive");

                // Null runtime guard.
                ResourceKey<Block> nullRtKey = ResourceKey.create(
                    Registries.BLOCK, Identifier.parse("ei_test:null_rt_fence"));
                McntDefs.BlockDef nullRtDef = makeDef(
                    400, "ei_test:null_rt_fence", Xxh64.hash("ei_test:null_rt_fence"),
                    new McntDefs.BlockBase(McntDefs.BLOCK_BASE_FENCE, 0, ""), true, 0);
                Block nullRtFence = MarrowBlockBases.create(
                    nullRtDef, BlockBehaviour.Properties.of().setId(nullRtKey), null, null);
                nullRtFence.defaultBlockState().entityInside(sl, pos, entity, noop, true);
                check(events.isEmpty(), "i1067: null runtime is a safe no-op");
                testFenceShapeBootstrap();
                testSizedShulkerBoxBootstrap();
                testBlockShapePropsBootstrap();
            } finally {
                rt.shutdown();
            }
        }
    }
}