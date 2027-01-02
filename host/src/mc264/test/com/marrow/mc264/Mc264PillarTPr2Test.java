package com.marrow.mc264;

import com.marrow.hostcore.ChunkIngestQueue;
import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.OffHeapRegion;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.WorldGenCodec;
import com.marrow.hostcore.Xxh64;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Unit checks for Pillar T PR 2 (staged {@code HOOK_CHUNK_DECORATE}, {@link WorldGenCodec}
 * {@code 700..706}, {@code SUB_SET_SPAWNER_ENTITY = 31}, {@code .WorldSpawn} {@code MWS1},
 * spawner entity allowlist & deadlock-free write, and malformed-payload rejection).
 */
public final class Mc264PillarTPr2Test {
    private static int checks;

    private Mc264PillarTPr2Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[Mc264PillarTPr2Test] FAIL: " + msg);
        }
    }

    private static boolean hasRuntimeCp() {
        try {
            Class.forName("io.netty.handler.codec.DecoderException");
            Class.forName("org.slf4j.LoggerFactory");
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }

    private static void testConstantsAndHooks() {
        check(WorldGenCodec.WORLDGEN_SYNC_OP_BASE == 700 && WorldGenCodec.WORLDGEN_SYNC_OP_END == 799, "range 700..799");
        check(WorldGenCodec.SYNC_OP_WRITE_CHUNK_SECTION == 700, "700");
        check(WorldGenCodec.SYNC_OP_SAMPLE_GEN_COLUMNS == 701, "701");
        check(WorldGenCodec.SYNC_OP_CHUNK_STRUCTURE_REFS == 702, "702");
        check(WorldGenCodec.SYNC_OP_SET_WORLD_SPAWN == 703, "703");
        check(WorldGenCodec.SYNC_OP_READ_STAGED_BLOCKS == 704, "704");
        check(WorldGenCodec.SYNC_OP_STAGED_SET_LOOT_TABLE == 705, "705");
        check(WorldGenCodec.SYNC_OP_SET_SPAWNER_ENTITY == 706, "706");
        check(WorldGenCodec.SYNC_OP_SET_BIOME == 707, "707");
        check(WorldGenCodec.SYNC_OP_STRUCTURES_AT == 709, "709");
        check(WorldGenCodec.STRUCTURES_AT_MAX == 64, "STRUCTURES_AT_MAX == 64");
        check(WorldGenCodec.STRUCTURES_AT_REQ_BYTES == 24, "STRUCTURES_AT_REQ_BYTES == 24");
        check(WorldGenCodec.STRUCTURE_AT_BYTES == 32, "STRUCTURE_AT_BYTES == 32");
        check(WorldGenCodec.STRUCTURES_AT_FLAG_PIECES == 1, "STRUCTURES_AT_FLAG_PIECES == 1");
        check(WorldGenCodec.STRUCTURES_AT_FLAGS_MASK == 1, "STRUCTURES_AT_FLAGS_MASK == 1");
        check(WorldGenCodec.isWorldGenSyncOp(709), "709 in range");
        check(WorldGenCodec.SYNC_OP_WORLD_SPAWN == 710, "710");
        check(WorldGenCodec.WORLD_SPAWN_REQ_BYTES == 0, "WORLD_SPAWN_REQ_BYTES == 0");
        check(WorldGenCodec.WORLD_SPAWN_RESP_BYTES == 24, "WORLD_SPAWN_RESP_BYTES == 24");
        check(WorldGenCodec.isWorldGenSyncOp(710), "710 in range");
        check(WorldGenCodec.SET_BIOME_REQ_BYTES == 24, "SET_BIOME_REQ_BYTES == 24");
        check(WorldGenCodec.SET_BIOME_RESP_BYTES == 5, "SET_BIOME_RESP_BYTES == 5");
        check(WorldGenCodec.isWorldGenSyncOp(700) && WorldGenCodec.isWorldGenSyncOp(707), "in range");
        check(!WorldGenCodec.isWorldGenSyncOp(699) && !WorldGenCodec.isWorldGenSyncOp(800), "out of range");
        check(PlayerOpsCodec.SUB_SET_SPAWNER_ENTITY == 31, "SUB_SET_SPAWNER_ENTITY == 31");

        check(HostCoreRuntime.EXT_HOOK_ID_WORLD_SPAWN == 17, "EXT_HOOK_ID_WORLD_SPAWN == 17");
        check(HostCoreRuntime.WORLD_SPAWN_MAGIC == 0x3153_574D, "MWS1 magic");
        check(HostCoreRuntime.WORLD_SPAWN_VERSION == 1, "MWS1 version");
        check(HostAbi.isHookWired(Long.numberOfTrailingZeros(HostAbi.HOOK_CHUNK_DECORATE)),
            "HOOK_CHUNK_DECORATE marked wired on 26.4.1");
        check((HostAbi.HOOK_DOMAIN_SERVER_MASK & HostAbi.HOOK_CHUNK_DECORATE) != 0L,
            "HOOK_CHUNK_DECORATE in server domain");

        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_CHUNK_STATUS_TASKS, true), "server targets ChunkStatusTasks");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_SERVER, true), "server targets MinecraftServer");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_PLAYER_SPAWN_FINDER, true), "server targets PlayerSpawnFinder");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_PLAYER_SPAWN_FINDER, false), "client targets PlayerSpawnFinder");

        // Outside active .WorldSpawn dispatch, override helpers fail closed.
        check(HostCoreRuntime.activeWorldSpawnKind() == 0, "no active world spawn kind");
        check(!HostCoreRuntime.setActiveWorldSpawnResult(
            new HostCoreRuntime.WorldSpawnResult(0, 1, 64, 1, 0f, 0f)),
            "setActiveWorldSpawnResult fails closed outside dispatch");

        // Malformed sync/cmd payloads fail closed.
        byte[] out = new byte[16];
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_WRITE_CHUNK_SECTION, new byte[10], 10, out, 16) == -1,
            "write_chunk_section rejects short req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SAMPLE_GEN_COLUMNS, new byte[4], 4, out, 16) == -1,
            "sample_gen_columns rejects short req");
        // #3568: SYNC_OP_SAMPLE_GEN_COLUMNS_BUDGETED wire validation & header framing.
        check(WorldGenCodec.SYNC_OP_SAMPLE_GEN_COLUMNS_BUDGETED == 727, "i3568: sync op 727");
        byte[] bOut = new byte[32];
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SAMPLE_GEN_COLUMNS_BUDGETED, new byte[15], 15, bOut, 32) == -1,
            "i3568: rejects short req");
        byte[] bReq = new byte[24];
        bReq[4] = (byte) WorldGenCodec.HEIGHTMAP_OCEAN_FLOOR_WG;
        bReq[6] = 1; // count = 1
        bReq[8] = 100; // max_work_ns = 100
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SAMPLE_GEN_COLUMNS_BUDGETED, bReq, 24, bOut, 31) == -1,
            "i3568: rejects too-small outCap");
        bReq[5] = 0x08; // unknown flag
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SAMPLE_GEN_COLUMNS_BUDGETED, bReq, 24, bOut, 32) == -1,
            "i3568: rejects unknown flag");
        bReq[5] = 0;
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SAMPLE_GEN_COLUMNS_BUDGETED, bReq, 24, bOut, 32) == 16
            && bOut[0] == 0 && bOut[4] == WorldGenCodec.GEN_SAMPLE_STATUS_ERROR
            && bOut[5] == 0 && bOut[6] == 0 && bOut[7] == 0,
            "i3568: null adapter returns 16 B ERROR header");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_CHUNK_STRUCTURE_REFS, new byte[8], 8, out, 16) == -1,
            "chunk_structure_refs rejects short req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_WORLD_SPAWN, new byte[12], 12, out, 16) == -1,
            "set_world_spawn rejects short req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SPAWNER_ENTITY, new byte[12], 12, out, 16) == -1,
            "sync set_spawner_entity rejects short req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_BIOME, null, 24, out, 16) == -1,
            "set_biome rejects null req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_BIOME, new byte[23], 23, out, 16) == -1,
            "set_biome rejects short req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_BIOME, new byte[25], 25, out, 16) == -1,
            "set_biome rejects long req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_BIOME, new byte[24], 24, null, 5) == -1,
            "set_biome rejects null out");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_BIOME, new byte[24], 24, out, 4) == -1,
            "set_biome rejects short out");
        out[0] = 9;
        PlayerOpsCodec.putLe32(out, 1, 123);
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_BIOME, new byte[24], 24, out, 5) == 5
            && out[0] == 0 && PlayerOpsCodec.le32(out, 1) == 0,
            "set_biome with null server/adapter fails closed with 5-byte zero reply");
        // #1968: SYNC_OP_STRUCTURE_FIND (720) & SYNC_OP_STRUCTURE_FIND_POLL (721)
        check(WorldGenCodec.SYNC_OP_STRUCTURE_FIND == 720, "i1968: 720");
        check(WorldGenCodec.SYNC_OP_STRUCTURE_FIND_POLL == 721, "i1968: 721");
        check(WorldGenCodec.isWorldGenSyncOp(720) && WorldGenCodec.isWorldGenSyncOp(721), "i1968: in range");
        byte[] sfReq = new byte[WorldGenCodec.STRUCTURE_FIND_HC_REQ_BYTES];
        byte[] sfOut = new byte[4];
        byte[] spReq = new byte[WorldGenCodec.STRUCTURE_FIND_POLL_HC_REQ_BYTES];
        byte[] spOut = new byte[WorldGenCodec.STRUCTURE_FIND_POLL_RESP_BYTES];
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURE_FIND, null, 32, sfOut, 4) < 0,
            "i1968: find rejects null in");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURE_FIND, sfReq, 31, sfOut, 4) < 0,
            "i1968: find rejects short in");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURE_FIND, sfReq, 32, sfOut, 3) < 0,
            "i1968: find rejects small out");
        sfReq[28] = 2;
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURE_FIND, sfReq, 32, sfOut, 4) < 0,
            "i1968: find rejects invalid skip_known");
        sfReq[28] = 0;
        sfReq[29] = 1;
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURE_FIND, sfReq, 32, sfOut, 4) < 0,
            "i1968: find rejects nonzero pad");
        sfReq[29] = 0;
        com.marrow.hostcore.HostCallCodec.putLe32(sfReq, 0, 1);
        com.marrow.hostcore.HostCallCodec.putLe64(sfReq, 16, 0x1234L);
        com.marrow.hostcore.HostCallCodec.putLe32(sfReq, 24, 100);
        com.marrow.hostcore.HostCallCodec.putLe32(sfOut, 0, 99);
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURE_FIND, sfReq, 32, sfOut, 4) == 4
            && com.marrow.hostcore.HostCallCodec.getLe32(sfOut, 0) == 0, "i1968: find null server returns req_id 0");
        // Poll scoping, consume-on-poll, bounded retention (4), clearSlot, and reset.
        Mc264StructureFind.reset();
        try {
            check(!Mc264StructureFind.hasActiveSearches(), "i1968: idle fast path");
            check(Mc264StructureFind.isOnRingPerimeter(2, -2, 0) && !Mc264StructureFind.isOnRingPerimeter(2, 1, 1),
                "i1968: ring perimeter");
            check(Mc264StructureFind.minNextRingDistSq(1, 32) == 0.0
                && Mc264StructureFind.minNextRingDistSq(3, 10) == (20.0 * 16.0) * (20.0 * 16.0),
                "i1968: minNextRingDistSq");
            int r1 = Mc264StructureFind.recordCompletedForTest(3, WorldGenCodec.STRUCTURE_FIND_FOUND, 160, 0, -320, 0xCAFEBABEL);
            // Wrong slot cannot see or consume slot 3's result.
            com.marrow.hostcore.HostCallCodec.putLe32(spReq, 0, 4);
            com.marrow.hostcore.HostCallCodec.putLe32(spReq, 4, r1);
            check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURE_FIND_POLL, spReq, 8, spOut, 24) == 24
                && spOut[0] == WorldGenCodec.STRUCTURE_FIND_NONE, "i1968: poll scoped to owner slot");
            // Owner slot receives and consumes it.
            com.marrow.hostcore.HostCallCodec.putLe32(spReq, 0, 3);
            check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURE_FIND_POLL, spReq, 8, spOut, 24) == 24
                && spOut[0] == WorldGenCodec.STRUCTURE_FIND_FOUND
                && com.marrow.hostcore.HostCallCodec.getLe32(spOut, 4) == 160
                && com.marrow.hostcore.HostCallCodec.getLe32(spOut, 12) == -320
                && com.marrow.hostcore.HostCallCodec.getLe64(spOut, 16) == 0xCAFEBABEL, "i1968: poll returns found");
            check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURE_FIND_POLL, spReq, 8, spOut, 24) == 24
                && spOut[0] == WorldGenCodec.STRUCTURE_FIND_NONE, "i1968: poll consumes completed result");
            // Bounded retention evicts oldest beyond 4.
            int first = Mc264StructureFind.recordCompletedForTest(5, WorldGenCodec.STRUCTURE_FIND_NOT_FOUND, 0, 0, 0, 0L);
            int last = 0;
            for (int k = 0; k < Mc264StructureFind.MAX_COMPLETED_PER_SLOT; k++) {
                last = Mc264StructureFind.recordCompletedForTest(5, WorldGenCodec.STRUCTURE_FIND_NOT_FOUND, 0, 0, 0, 0L);
            }
            com.marrow.hostcore.HostCallCodec.putLe32(spReq, 0, 5);
            com.marrow.hostcore.HostCallCodec.putLe32(spReq, 4, first);
            Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURE_FIND_POLL, spReq, 8, spOut, 24);
            check(spOut[0] == WorldGenCodec.STRUCTURE_FIND_NONE, "i1968: oldest evicted past cap 4");
            Mc264StructureFind.clearSlot(5);
            com.marrow.hostcore.HostCallCodec.putLe32(spReq, 4, last);
            Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURE_FIND_POLL, spReq, 8, spOut, 24);
            check(spOut[0] == WorldGenCodec.STRUCTURE_FIND_NONE, "i1968: clearSlot removes retained results");
        } finally {
            Mc264StructureFind.reset();
        }
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURES_AT, null, 24, out, 16) == -1,
            "structures_at rejects null req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURES_AT, new byte[23], 23, out, 16) == -1,
            "structures_at rejects short req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURES_AT, new byte[25], 25, out, 16) == -1,
            "structures_at rejects long req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURES_AT, new byte[12], 24, out, 16) == -1,
            "structures_at rejects backing array shorter than inLen");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURES_AT, new byte[24], 24, null, 4) == -1,
            "structures_at rejects null out");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURES_AT, new byte[24], 24, out, 3) == -1,
            "structures_at rejects short outCap");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURES_AT, new byte[24], 24, new byte[3], 4) == -1,
            "structures_at rejects short out array");
        byte[] badFlagsReq = structuresAtReq(0, 0, 64, 0, 2, 8);
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURES_AT, badFlagsReq, 24, out, 16) == -1,
            "structures_at rejects unknown flags bit");
        PlayerOpsCodec.putLe32(out, 0, 99);
        byte[] okStructReq = structuresAtReq(0, 0, 64, 0, WorldGenCodec.STRUCTURES_AT_FLAG_PIECES, 8);
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_STRUCTURES_AT, okStructReq, 24, out, 16) == 4
            && PlayerOpsCodec.le32(out, 0) == 0,
            "structures_at with null server/adapter fails closed with 4-byte zero count");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, 799, new byte[0], 0, out, 16) == -1,
            "unknown 799 returns -1");

        // world_spawn (710) buffer guards and null-server fail-closed behavior.
        byte[] wsOut = new byte[WorldGenCodec.WORLD_SPAWN_RESP_BYTES];
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_WORLD_SPAWN, new byte[0], -1, wsOut, 24) == -1,
            "world_spawn rejects negative inLen");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_WORLD_SPAWN, new byte[1], 1, wsOut, 24) == -1,
            "world_spawn rejects non-empty inLen");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_WORLD_SPAWN, new byte[0], 0, null, 24) == -1,
            "world_spawn rejects null out");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_WORLD_SPAWN, new byte[0], 0, wsOut, 23) == -1,
            "world_spawn rejects short outCap");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_WORLD_SPAWN, new byte[0], 0, new byte[23], 24) == -1,
            "world_spawn rejects short out array");
        wsOut[0] = 0x5A;
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_WORLD_SPAWN, new byte[0], 0, wsOut, 24) == 0
            && wsOut[0] == 0x5A,
            "world_spawn with null server/adapter returns 0 and leaves out untouched");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_WORLD_SPAWN, null, 0, wsOut, 24) == 0
            && wsOut[0] == 0x5A,
            "world_spawn accepts null in when inLen == 0 and returns 0 on null server");
        check(Mc264WorldSpawn.encodeWorldSpawnData(null, wsOut, 24) == 0,
            "encodeWorldSpawnData rejects null RespawnData");
        check(Mc264WorldSpawn.encodeWorldSpawnData(null, null, 24) == 0,
            "encodeWorldSpawnData rejects null RespawnData and out");
        check(WorldGenCodec.encodeWorldSpawn(wsOut, 0, 24, 0, 4, 65, -4, -0.0f, -0.0f) == 24
            && PlayerOpsCodec.le32(wsOut, 16) == 0 && PlayerOpsCodec.le32(wsOut, 20) == 0,
            "encodeWorldSpawn folds -0.0f yaw/pitch to +0.0f");
        check(WorldGenCodec.encodeWorldSpawn(wsOut, 0, 24, 0, 4, 65, -4, Float.NaN, 0.0f) == -1,
            "encodeWorldSpawn rejects NaN yaw");
        check(WorldGenCodec.encodeWorldSpawn(wsOut, 0, 24, 0, 4, 65, -4, 0.0f, Float.NEGATIVE_INFINITY) == -1,
            "encodeWorldSpawn rejects -Inf pitch");

        // read_staged_blocks outside active stage fills BLOCK_UNLOADED.
        byte[] rreq = new byte[WorldGenCodec.READ_STAGED_BLOCKS_REQ_BYTES];
        ByteBuffer.wrap(rreq).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(16, 2).putInt(20, 1).putInt(24, 1);
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_READ_STAGED_BLOCKS, rreq, rreq.length, out, 16) == 8,
            "read_staged_blocks returns 8 B for 2 cells");
        check(PlayerOpsCodec.le32(out, 0) == WorldGenCodec.BLOCK_UNLOADED
            && PlayerOpsCodec.le32(out, 4) == WorldGenCodec.BLOCK_UNLOADED,
            "read_staged_blocks fills BLOCK_UNLOADED outside stage");

        // Queued spawner command rejects short / zero-len / mismatched slen.
        check(!Mc264SpawnerOps.handleSetSpawnerEntity(null, new byte[35], 0, 35), "spawner rejects short");
        check(!Mc264SpawnerOps.handleSetSpawnerEntity(null, new byte[36], 0, 36), "spawner rejects empty id");
        byte[] badSlen = new byte[40];
        PlayerOpsCodec.putLe32(badSlen, 32, 9);
        check(!Mc264SpawnerOps.handleSetSpawnerEntity(null, badSlen, 0, 40), "spawner rejects mismatched slen");

        // #1026: set_sign_text constants and malformed-payload rejection.
        check(WorldGenCodec.SYNC_OP_SET_SIGN_TEXT == 708, "708");
        check(WorldGenCodec.SET_SIGN_TEXT_CMD_HDR_BYTES == 36, "SET_SIGN_TEXT_CMD_HDR_BYTES == 36");
        check(WorldGenCodec.isWorldGenSyncOp(708), "708 in range");
        check(PlayerOpsCodec.SUB_SET_SIGN_TEXT == 32, "SUB_SET_SIGN_TEXT == 32");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, null, 36, out, 16) == -1,
            "sync set_sign_text rejects null req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, new byte[35], 35, out, 16) == -1,
            "sync set_sign_text rejects short req");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, new byte[36], 36, null, 1) == -1,
            "sync set_sign_text rejects null out");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, new byte[36], 36, out, 0) == -1,
            "sync set_sign_text rejects zero outCap");
        byte[] badSign = new byte[36];
        badSign[24] = 2;
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, badSign, 36, out, 16) == -1,
            "sync set_sign_text rejects front=2");
        check(!Mc264SignOps.handleSetSignText(null, badSign, 0, 36), "queued set_sign_text rejects front=2");
        badSign[24] = 1;
        badSign[25] = 1;
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, badSign, 36, out, 16) == -1,
            "sync set_sign_text rejects non-zero pad");
        badSign[25] = 0;
        PlayerOpsCodec.putLe32(badSign, 32, 4);
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, badSign, 36, out, 16) == -1,
            "sync set_sign_text rejects mismatched slen");
        byte[] overSign = new byte[36 + 513];
        PlayerOpsCodec.putLe32(overSign, 32, 513);
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, overSign, overSign.length, out, 16) == -1,
            "sync set_sign_text rejects slen=513");
        check(!Mc264SignOps.handleSetSignText(null, overSign, 0, overSign.length), "queued set_sign_text rejects slen=513");
        out[0] = 9;
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, new byte[36], 36, out, 1) == 1
            && out[0] == WorldGenCodec.SET_SIGN_TEXT_REJECTED,
            "sync set_sign_text with null server/adapter returns REJECTED");
        byte[] badLine = new byte[36];
        PlayerOpsCodec.putLe32(badLine, 28, 4);
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, badLine, 36, out, 1) == 1
            && out[0] == WorldGenCodec.SET_SIGN_TEXT_REJECTED,
            "sync set_sign_text rejects line=4");
        check(!Mc264SignOps.handleSetSignText(null, badLine, 0, 36), "queued set_sign_text rejects line=4");
        byte[] badUtf8Sign = new byte[38];
        PlayerOpsCodec.putLe32(badUtf8Sign, 32, 2);
        badUtf8Sign[36] = (byte) 0xC3;
        badUtf8Sign[37] = 0x28;
        check(!Mc264SignOps.handleSetSignText(null, badUtf8Sign, 0, 38), "queued set_sign_text rejects bad UTF-8");
        badUtf8Sign[36] = (byte) 0xC2;
        badUtf8Sign[37] = (byte) 0xA7;
        check(!Mc264SignOps.handleSetSignText(null, badUtf8Sign, 0, 38), "queued set_sign_text rejects section sign");
    }

    private static final class RecordingSpawner extends SpawnerBlockEntity {
        int setChangedCount;

        RecordingSpawner() {
            super(BlockPos.ZERO, Blocks.SPAWNER.defaultBlockState());
        }

        @Override
        public void setChanged() {
            setChangedCount++;
        }
    }

    private static final class RecordingChunk extends LevelChunk {
        BlockEntity be;
        int markUnsavedCount;

        RecordingChunk() {
            super(null, null);
        }

        @Override
        public BlockEntity getBlockEntity(BlockPos pos, EntityCreationType type) {
            return be;
        }

        @Override
        public void markUnsaved() {
            markUnsavedCount++;
        }
    }

    private static void testRuntimeBehavior() throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        // Heightmap mapping (including _WG variants).
        check(Mc264StagedChunkGen.heightmapType(WorldGenCodec.HEIGHTMAP_WORLD_SURFACE) == Heightmap.Types.WORLD_SURFACE, "hm 0");
        check(Mc264StagedChunkGen.heightmapType(WorldGenCodec.HEIGHTMAP_OCEAN_FLOOR) == Heightmap.Types.OCEAN_FLOOR, "hm 1");
        check(Mc264StagedChunkGen.heightmapType(WorldGenCodec.HEIGHTMAP_MOTION_BLOCKING) == Heightmap.Types.MOTION_BLOCKING, "hm 2");
        check(Mc264StagedChunkGen.heightmapType(WorldGenCodec.HEIGHTMAP_MOTION_BLOCKING_NO_LEAVES) == Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, "hm 3");
        check(Mc264StagedChunkGen.heightmapType(WorldGenCodec.HEIGHTMAP_WORLD_SURFACE_WG) == Heightmap.Types.WORLD_SURFACE_WG, "hm 4");
        check(Mc264StagedChunkGen.heightmapType(WorldGenCodec.HEIGHTMAP_OCEAN_FLOOR_WG) == Heightmap.Types.OCEAN_FLOOR_WG, "hm 5");
        check(Mc264StagedChunkGen.heightmapType(6) == null, "hm 6 null");

        // Spawner entity allowlist: valid mobs pass; player, command_block_minecart, unknown (no pig fallback!), bad ID, unsummonable fail.
        check(Mc264SpawnerOps.resolveAllowedSpawnerEntity("minecraft:spider") == EntityTypes.SPIDER, "allow spider");
        check(Mc264SpawnerOps.resolveAllowedSpawnerEntity("blaze") == EntityTypes.BLAZE, "allow bare blaze");
        check(Mc264SpawnerOps.resolveAllowedSpawnerEntity("minecraft:witch") == EntityTypes.WITCH, "allow witch");
        check(Mc264SpawnerOps.resolveAllowedSpawnerEntity("minecraft:player") == null, "deny player");
        check(Mc264SpawnerOps.resolveAllowedSpawnerEntity("player") == null, "deny bare player");
        check(Mc264SpawnerOps.resolveAllowedSpawnerEntity("minecraft:command_block_minecart") == null, "deny command_block_minecart");
        check(Mc264SpawnerOps.resolveAllowedSpawnerEntity("minecraft:fishing_bobber") == null, "deny unsummonable fishing_bobber");
        check(Mc264SpawnerOps.resolveAllowedSpawnerEntity("minecraft:does_not_exist_xyz") == null, "deny unknown (no pig fallback)");
        check(Mc264SpawnerOps.resolveAllowedSpawnerEntity("BAD!!ID") == null, "deny bad syntax");
        check(Mc264SpawnerOps.resolveAllowedSpawnerEntity("") == null, "deny empty");

        // Invalid Identifier on queued command fails closed.
        byte[] bad = "BAD!!ID".getBytes(StandardCharsets.UTF_8);
        byte[] pkt = new byte[36 + bad.length];
        PlayerOpsCodec.putLe32(pkt, 32, bad.length);
        System.arraycopy(bad, 0, pkt, 36, bad.length);
        check(!Mc264SpawnerOps.handleSetSpawnerEntity(null, pkt, 0, pkt.length), "queued spawner rejects invalid id");

        // applySpawnerToChunk(notifyLevel=false) skips setChanged() and calls markUnsaved().
        Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
        java.lang.reflect.Field f = unsafeCls.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        Object unsafe = f.get(null);
        java.lang.reflect.Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

        RecordingChunk chunk = (RecordingChunk) alloc.invoke(unsafe, RecordingChunk.class);
        RecordingSpawner spawner = new RecordingSpawner();
        chunk.be = spawner;
        check(Mc264SpawnerOps.applySpawnerToChunk(null, chunk, BlockPos.ZERO, EntityTypes.SPIDER, 123L, false),
            "applySpawnerToChunk(notify=false) succeeds");
        check(chunk.markUnsavedCount == 1 && spawner.setChangedCount == 0,
            "notify=false calls markUnsaved without setChanged");

        check(Mc264SpawnerOps.applySpawnerToChunk(null, chunk, BlockPos.ZERO, EntityTypes.BLAZE, 456L, true),
            "applySpawnerToChunk(notify=true) succeeds");
        check(spawner.setChangedCount == 1, "notify=true calls setChanged");

        chunk.be = new ChestBlockEntity(BlockPos.ZERO, Blocks.CHEST.defaultBlockState());
        check(!Mc264SpawnerOps.applySpawnerToChunk(null, chunk, BlockPos.ZERO, EntityTypes.ZOMBIE, 1L, false),
            "non-spawner returns false without dirtying chunk");
        check(chunk.markUnsavedCount == 1, "non-spawner leaves markUnsavedCount unchanged");
    }

    private static ClassModel readClassModel(String resource) throws IOException {
        try (InputStream is = Mc264PillarTPr2Test.class.getClassLoader().getResourceAsStream(resource)) {
            check(is != null, "class resource present: " + resource);
            return ClassFile.of().parse(is.readAllBytes());
        }
    }

    private static void testSetBiomeBytecodeInvariants() throws IOException {
        ClassModel scg = readClassModel("com/marrow/mc264/Mc264StagedChunkGen.class");
        boolean sawSyncGetChunkNow = false;
        boolean sawSyncActiveTarget = false;
        boolean sawFlushGetChunkNow = false;
        boolean sawFlushResend = false;
        for (MethodModel mm : scg.methods()) {
            String mn = mm.methodName().stringValue();
            if (!mn.equals("syncSetBiome") && !mn.equals("flushPendingBiomeResends")
                && !mn.equals("setSectionBiome") && !mn.equals("resolveBiomeByHash")) {
                continue;
            }
            var codeOpt = mm.code();
            if (codeOpt.isEmpty()) continue;
            for (CodeElement ce : codeOpt.get()) {
                if (ce instanceof InvokeInstruction inv) {
                    String owner = inv.owner().asInternalName();
                    String name = inv.name().stringValue();
                    check(!owner.startsWith("java/lang/reflect/"),
                        "i997: no reflection in " + mn + " (" + owner + "." + name + ")");
                    check(!name.equals("getChunk") && !name.equals("getChunkAt"),
                        "i997: no synchronous chunk load in " + mn + " (" + owner + "." + name + ")");
                    if (mn.equals("syncSetBiome")) {
                        if (name.equals("getChunkNow")) sawSyncGetChunkNow = true;
                        if (owner.equals("com/marrow/mc264/Mc264Adapter") && name.equals("activeChunkGenTarget")) {
                            sawSyncActiveTarget = true;
                        }
                    } else if (mn.equals("flushPendingBiomeResends")) {
                        if (name.equals("getChunkNow")) sawFlushGetChunkNow = true;
                        if (name.equals("resendBiomesForChunks")) sawFlushResend = true;
                    }
                }
            }
        }
        check(sawSyncGetChunkNow && sawSyncActiveTarget,
            "i997: syncSetBiome uses activeChunkGenTarget and getChunkNow");
        check(sawFlushGetChunkNow && sawFlushResend,
            "i997: flushPendingBiomeResends uses getChunkNow and resendBiomesForChunks");

        ClassModel ad = readClassModel("com/marrow/mc264/Mc264Adapter.class");
        boolean sawTickFlush = false;
        for (MethodModel mm : ad.methods()) {
            if (!mm.methodName().stringValue().equals("onServerTick") || mm.code().isEmpty()) continue;
            for (CodeElement ce : mm.code().get()) {
                if (ce instanceof InvokeInstruction inv
                    && inv.owner().asInternalName().equals("com/marrow/mc264/Mc264StagedChunkGen")
                    && inv.name().stringValue().equals("flushPendingBiomeResends")) {
                    sawTickFlush = true;
                }
            }
        }
        check(sawTickFlush, "i997: Mc264Adapter.onServerTick calls flushPendingBiomeResends");
    }

    private static byte[] setBiomeReq(int dim, int x, int y, int z, long biomeHash) {
        byte[] req = new byte[WorldGenCodec.SET_BIOME_REQ_BYTES];
        PlayerOpsCodec.putLe32(req, 0, dim);
        PlayerOpsCodec.putLe32(req, 4, x);
        PlayerOpsCodec.putLe32(req, 8, y);
        PlayerOpsCodec.putLe32(req, 12, z);
        PlayerOpsCodec.putLe64(req, 16, biomeHash);
        return req;
    }

    /** Isolated nested class so compile-only CP runs never eagerly verify full MC server classes. */
    private static final class SetBiomeRuntime {
        private static final class StubChunkMap extends net.minecraft.server.level.ChunkMap {
            List<List<net.minecraft.world.level.chunk.ChunkAccess>> batches;

            StubChunkMap() {
                super(null, null, null, null, null, null, null, null, null, null, 0, false);
            }

            @Override
            public void resendBiomesForChunks(List<net.minecraft.world.level.chunk.ChunkAccess> chunks) {
                batches.add(new ArrayList<>(chunks));
            }
        }

        private static final class StubChunkCache extends net.minecraft.server.level.ServerChunkCache {
            Map<Long, LevelChunk> loaded;

            StubChunkCache() {
                super(null, null, null, null, null, null, 0, 0, false, null);
            }

            @Override
            public LevelChunk getChunkNow(int cx, int cz) {
                return loaded.get(net.minecraft.world.level.ChunkPos.pack(cx, cz));
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkAccess getChunk(
                int cx, int cz, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load
            ) {
                throw new AssertionError("i997: unexpected synchronous getChunk(" + cx + ", " + cz + ")");
            }
        }

        private static final class StubServerLevel extends net.minecraft.server.level.ServerLevel {
            net.minecraft.server.MinecraftServer srv;
            StubChunkCache cache;
            net.minecraft.world.level.chunk.PalettedContainerFactory pcf;
            net.minecraft.core.RegistryAccess regAccess;
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimKey;
            int minY;
            int height;

            StubServerLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override
            public net.minecraft.server.MinecraftServer getServer() {
                return srv;
            }

            @Override
            public net.minecraft.server.level.ServerChunkCache getChunkSource() {
                return cache;
            }

            @Override
            public net.minecraft.world.level.chunk.PalettedContainerFactory palettedContainerFactory() {
                return pcf;
            }

            @Override
            public net.minecraft.core.RegistryAccess registryAccess() {
                return regAccess;
            }

            @Override
            public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension() {
                return dimKey;
            }

            @Override
            public int getMinY() {
                return minY;
            }

            @Override
            public int getHeight() {
                return height;
            }

            @Override
            public LevelChunk getChunkAt(BlockPos pos) {
                throw new AssertionError("i997: unexpected getChunkAt(" + pos + ")");
            }
        }

        private static final class CountingLevelChunk extends LevelChunk {
            int unsavedCalls;

            CountingLevelChunk(
                net.minecraft.server.level.ServerLevel lvl,
                net.minecraft.world.level.chunk.ProtoChunk proto
            ) {
                super(lvl, proto, null);
            }

            @Override
            public void markUnsaved() {
                unsavedCalls++;
                super.markUnsaved();
            }
        }

        private static final class EmptyStubChunk extends LevelChunk {
            EmptyStubChunk(net.minecraft.world.level.Level lvl, net.minecraft.world.level.ChunkPos pos) {
                super(lvl, pos);
            }

            @Override
            public boolean isEmpty() {
                return true;
            }
        }

        private static final class ReadOnlyBiomeWrapper<T>
            implements net.minecraft.world.level.chunk.PalettedContainerRO<T> {
            private final net.minecraft.world.level.chunk.PalettedContainerRO<T> delegate;

            ReadOnlyBiomeWrapper(net.minecraft.world.level.chunk.PalettedContainerRO<T> delegate) {
                this.delegate = delegate;
            }

            @Override public T get(int x, int y, int z) { return delegate.get(x, y, z); }
            @Override public void getAll(Consumer<T> c) { delegate.getAll(c); }
            @Override public void write(net.minecraft.network.FriendlyByteBuf buf) { delegate.write(buf); }
            @Override public int getSerializedSize() { return delegate.getSerializedSize(); }
            @Override public int bitsPerEntry() { return delegate.bitsPerEntry(); }
            @Override public boolean maybeHas(Predicate<T> p) { return delegate.maybeHas(p); }
            @Override public void forEachInPalette(Consumer<T> c) { delegate.forEachInPalette(c); }
            @Override public void count(net.minecraft.world.level.chunk.PalettedContainer.CountConsumer<T> c) {
                delegate.count(c);
            }
            @Override public net.minecraft.world.level.chunk.PalettedContainer<T> copy() { return delegate.copy(); }
            @Override public net.minecraft.world.level.chunk.PalettedContainer<T> recreate() {
                return delegate.recreate();
            }
            @Override public net.minecraft.world.level.chunk.PalettedContainer<T> recreate(T v, int bits) {
                return delegate.recreate(v, bits);
            }
            @Override public PackedData<T> pack(net.minecraft.world.level.chunk.Strategy<T> s) {
                return delegate.pack(s);
            }
        }

        private static void testFeatureBoxRequests() {
            check(WorldGenCodec.SYNC_OP_FEATURE_GET_BLOCKS == 717, "feature box op == 717");
            check(WorldGenCodec.FEATURE_GET_BLOCKS_REQ_BYTES == 28, "feature box req == 28");
            check(WorldGenCodec.FEATURE_GET_BLOCKS_MAX_CELLS == 4096, "feature box max cells == 4096");
            byte[] req = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(16, 2).putInt(20, 1).putInt(24, 1).array();
            byte[] out = new byte[8];
            java.util.Arrays.fill(out, (byte) 1);
            check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_FEATURE_GET_BLOCKS,
                req, req.length, out, 8) == 8, "feature box returns two cells outside scope");
            check(PlayerOpsCodec.le64(out, 0) == -1L, "feature box outside scope is unloaded");
            check(Mc264CustomFeatures.hcFeatureGetBlocks(null, 28, out, 8) < 0, "null feature box req");
            check(Mc264CustomFeatures.hcFeatureGetBlocks(req, 28, null, 8) < 0, "null feature box out");
            check(Mc264CustomFeatures.hcFeatureGetBlocks(req, 27, out, 8) < 0, "short feature box request");
            check(Mc264CustomFeatures.hcFeatureGetBlocks(req, 28, out, 7) < 0, "short feature box reply");
            check(Mc264CustomFeatures.hcFeatureGetBlocks(req, 28, out, -1) < 0, "negative outCap");
            PlayerOpsCodec.putLe32(req, 16, 0);
            check(Mc264CustomFeatures.hcFeatureGetBlocks(req, 28, out, 8) == 0, "empty feature box");
            // Negative extent rejected even when another extent is zero.
            PlayerOpsCodec.putLe32(req, 20, -1);
            check(Mc264CustomFeatures.hcFeatureGetBlocks(req, 28, out, 8) < 0, "zero + negative extent rejected");
            // Overflow and > 4096 cells rejected even with a large output buffer.
            byte[] bigOut = new byte[4097 * 4];
            PlayerOpsCodec.putLe32(req, 16, 4097);
            PlayerOpsCodec.putLe32(req, 20, 1);
            PlayerOpsCodec.putLe32(req, 24, 1);
            check(Mc264CustomFeatures.hcFeatureGetBlocks(req, 28, bigOut, bigOut.length) < 0, "> 4096 cells rejected");
            PlayerOpsCodec.putLe32(req, 16, 16);
            PlayerOpsCodec.putLe32(req, 20, 16);
            PlayerOpsCodec.putLe32(req, 24, 16);
            check(Mc264CustomFeatures.hcFeatureGetBlocks(req, 28, bigOut, 4096 * 4) == 4096 * 4, "exact 4096 cells allowed");
            PlayerOpsCodec.putLe32(req, 16, Integer.MAX_VALUE);
            PlayerOpsCodec.putLe32(req, 20, Integer.MAX_VALUE);
            PlayerOpsCodec.putLe32(req, 24, Integer.MAX_VALUE);
            check(Mc264CustomFeatures.hcFeatureGetBlocks(req, 28, bigOut, bigOut.length) < 0, "overflow feature box");
        }

        private static int compareFeatureBox(
            net.minecraft.world.level.WorldGenLevel level,
            java.util.function.Function<BlockPos, net.minecraft.world.level.block.state.BlockState> truth,
            int x0, int y0, int z0, int sx, int sy, int sz, String what
        ) {
            byte[] req = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0).putInt(x0).putInt(y0).putInt(z0).putInt(sx).putInt(sy).putInt(sz).array();
            byte[] out = new byte[sx * sy * sz * 4];
            check(Mc264CustomFeatures.readFeatureBlocks(level, 0, req, 28, out, out.length) == out.length, what + ": size");
            int bad = 0;
            int answered = 0;
            for (int i = 0; i < sx * sy * sz; i++) {
                BlockPos pos = new BlockPos(x0 + i % sx, y0 + i / (sx * sz), z0 + (i / sx) % sz);
                int expected = WorldGenCodec.BLOCK_UNLOADED;
                var state = (pos.getY() < level.getMinY() || pos.getY() > level.getMaxY()) ? null : truth.apply(pos);
                if (state != null) {
                    answered++;
                    expected = net.minecraft.world.level.block.Block.getId(state);
                }
                if (PlayerOpsCodec.le32(out, i * 4) != expected) {
                    bad++;
                }
            }
            check(bad == 0, what + ": " + bad + " cells differ");
            return answered;
        }

        private static void testFeatureBlocks(StubServerLevel level, LevelChunk chunk) {
            java.util.function.Function<BlockPos, net.minecraft.world.level.block.state.BlockState> truth =
                pos -> (pos.getX() >> 4 == -3 && pos.getZ() >> 4 == -1) ? chunk.getBlockState(pos) : null;
            var stone = Blocks.STONE.defaultBlockState();
            for (int y : new int[] {-64, 64, 319}) {
                chunk.getSection(chunk.getSectionIndex(y)).setBlockState(15, y & 15, 15, stone, false);
                check(compareFeatureBox(level, truth, -34, y - 1, -2, 3, 3, 3, "live box at y=" + y) == (y == 64 ? 12 : 8),
                    "live box at y=" + y + " reads loaded chunk only");
            }
            byte[] req = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(0).putInt(-33).putInt(64).putInt(-1).putInt(1).putInt(1).putInt(1).array();
            byte[] out = new byte[12];
            Mc264CustomFeatures.readFeatureBlocks(level, 0, req, 28, out, 12);
            check(PlayerOpsCodec.le32(out, 0) == net.minecraft.world.level.block.Block.getId(stone), "live box reads stone");
            for (int y : new int[] {-64, 64, 319}) {
                chunk.getSection(chunk.getSectionIndex(y)).setBlockState(15, y & 15, 15, Blocks.AIR.defaultBlockState(), false);
            }
            Mc264CustomFeatures.readFeatureBlocks(level, 0, req, 28, out, 12);
            check(PlayerOpsCodec.le32(out, 0) == 0, "live box sees immediate write");
            Mc264CustomFeatures.readFeatureBlocks(level, -1, req, 28, out, 12);
            check(PlayerOpsCodec.le32(out, 0) == WorldGenCodec.BLOCK_UNLOADED, "other dim is unloaded");
            PlayerOpsCodec.putLe32(req, 4, Integer.MAX_VALUE - 1);
            PlayerOpsCodec.putLe32(req, 16, 3);
            check(Mc264CustomFeatures.readFeatureBlocks(level, 0, req, 28, out, 12) == 12, "box past Integer.MAX_VALUE");
            check(PlayerOpsCodec.le32(out, 8) == WorldGenCodec.BLOCK_UNLOADED, "cell past Integer.MAX_VALUE is unloaded");
        }

        private static void testFeatureRegion(
            StubServerLevel level,
            net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> biome,
            Object unsafe,
            Method alloc
        ) throws Exception {
            int cx = 10;
            int cz = -4;
            var region = (net.minecraft.server.level.WorldGenRegion)
                alloc.invoke(unsafe, net.minecraft.server.level.WorldGenRegion.class);
            var step = net.minecraft.world.level.chunk.status.ChunkPyramid.GENERATION_PYRAMID
                .getStepTo(net.minecraft.world.level.chunk.status.ChunkStatus.FEATURES);
            var stone = Blocks.STONE.defaultBlockState();
            var caveAir = Blocks.CAVE_AIR.defaultBlockState();
            net.minecraft.util.StaticCache2D<net.minecraft.world.level.chunk.ChunkAccess> cache =
                net.minecraft.util.StaticCache2D.create(cx, cz, 8, (x, z) -> {
                    var chunk = newChunk(level, level.pcf, x, z, biome);
                    var sec = chunk.getSection(chunk.getSectionIndex(64));
                    sec.setBlockState(x & 15, 1, z & 15, stone, false);
                    sec.setBlockState(8, 2, 8, caveAir, false);
                    chunk.getSection(chunk.getSectionIndex(80)).setBlockState(8, 2, 8, caveAir, false);
                    return chunk;
                });
            Map<String, Object> fields = Map.of(
                "cache", cache, "center", cache.get(cx, cz), "level", level,
                "generatingStep", step, "centerChunkX", cx, "centerChunkZ", cz,
                "writeRadius", step.blockStateWriteRadius());
            for (var entry : fields.entrySet()) {
                Field field = net.minecraft.server.level.WorldGenRegion.class.getDeclaredField(entry.getKey());
                field.setAccessible(true);
                field.set(region, entry.getValue());
            }
            check(region.hasChunk(cx + 2, cz) && region.hasChunk(cx, cz - 2), "region has chunks 2 away");
            // 54 x 1 x 54 = 2916 <= 4096 cells per call, spanning 3 blocks outside the 3x3 (48x48) write zone on each side.
            int totalAnswered = 0;
            for (int y : new int[] {63, 64, 65, 66, 82}) {
                totalAnswered += compareFeatureBox(
                    region,
                    pos -> region.isWithinWriteZone(pos) ? region.getBlockState(pos) : null,
                    (cx - 1) * 16 - 3, y, (cz - 1) * 16 - 3, 54, 1, 54, "region slice y=" + y);
            }
            check(totalAnswered == 48 * 48 * 5, "region slices answer only 3x3 write zone, got " + totalAnswered);
            check(region.getBlockState(new BlockPos(cx * 16 + 8, 66, cz * 16 + 8)) == caveAir
                && region.getBlockState(new BlockPos(cx * 16 + 8, 82, cz * 16 + 8)) != caveAir,
                "both non-empty and air-only cave-air sections exercised");
        }

        private static CountingLevelChunk newChunk(
            StubServerLevel lvl,
            net.minecraft.world.level.chunk.PalettedContainerFactory pcf,
            int cx,
            int cz,
            net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> fill
        ) {
            var cp = new net.minecraft.world.level.ChunkPos(cx, cz);
            var proto = new net.minecraft.world.level.chunk.ProtoChunk(
                cp, net.minecraft.world.level.chunk.UpgradeData.EMPTY, lvl, pcf, null);
            proto.fillBiomes((bx, by, bz) -> fill);
            CountingLevelChunk lc = new CountingLevelChunk(lvl, proto);
            lc.unsavedCalls = 0;
            return lc;
        }

        private static int callSetBiome(
            net.minecraft.server.MinecraftServer srv,
            Mc264Adapter ad,
            int dim, int x, int y, int z, long hash,
            byte[] out
        ) {
            byte[] req = setBiomeReq(dim, x, y, z, hash);
            return Mc264StagedChunkGen.handleSyncCall(
                srv, ad, WorldGenCodec.SYNC_OP_SET_BIOME, req, req.length, out, out.length);
        }

        private static void deleteRecursive(Path root) {
            if (root == null || !Files.exists(root)) return;
            try (Stream<Path> walk = Files.walk(root)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                });
            } catch (IOException ignored) {}
        }

        static void run() throws Exception {
            var worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            var biomeLookup = worldLookup.lookupOrThrow(net.minecraft.core.registries.Registries.BIOME);
            var biomeReg = new net.minecraft.core.MappedRegistry<net.minecraft.world.level.biome.Biome>(
                net.minecraft.core.registries.Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
            var plains = biomeReg.register(
                net.minecraft.world.level.biome.Biomes.PLAINS,
                biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS).value(),
                net.minecraft.core.RegistrationInfo.BUILT_IN);
            var forest = biomeReg.register(
                net.minecraft.world.level.biome.Biomes.FOREST,
                biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.FOREST).value(),
                net.minecraft.core.RegistrationInfo.BUILT_IN);
            var desert = biomeReg.register(
                net.minecraft.world.level.biome.Biomes.DESERT,
                biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.DESERT).value(),
                net.minecraft.core.RegistrationInfo.BUILT_IN);
            var customKey = net.minecraft.resources.ResourceKey.create(
                net.minecraft.core.registries.Registries.BIOME,
                net.minecraft.resources.Identifier.fromNamespaceAndPath("mymod", "crystal_grove"));
            var custom = biomeReg.register(
                customKey,
                biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.SNOWY_PLAINS).value(),
                net.minecraft.core.RegistrationInfo.BUILT_IN);
            biomeReg.freeze();

            // Confirm 26.4.1 stores biomes at 16x16x16 per-block resolution.
            var pcf = net.minecraft.world.level.chunk.PalettedContainerFactory.create(biomeReg);
            check(pcf.biomeStrategy().countPerAxis() == 16 && pcf.biomeStrategy().entryCount() == 4096,
                "i997: 26.4.1 biomeStrategy is 16x16x16 (4096 entries)");
            check(pcf.noiseBiomeStrategy().countPerAxis() == 4 && pcf.noiseBiomeStrategy().entryCount() == 64,
                "i997: 26.4.1 noiseBiomeStrategy is 4x4x4 (64 entries)");

            var regAccess = new net.minecraft.core.RegistryAccess.ImmutableRegistryAccess(List.of(biomeReg));
            long plainsH = Xxh64.hash("minecraft:plains");
            long forestH = Xxh64.hash("minecraft:forest");
            long desertH = Xxh64.hash("minecraft:desert");
            long customH = Xxh64.hash("mymod:crystal_grove");
            long unknownH = Xxh64.hash("minecraft:does_not_exist_xyz");

            Path tmp = Files.createTempDirectory("marrow-mc264-i997-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            Mc264Adapter adapter = new Mc264Adapter(rt);
            Field serverField = Mc264Adapter.class.getDeclaredField("server");
            serverField.setAccessible(true);
            Field targetField = Mc264Adapter.class.getDeclaredField("activeChunkGenTarget");
            targetField.setAccessible(true);
            Field notifyField = Mc264Adapter.class.getDeclaredField("activeChunkGenNotifyClients");
            notifyField.setAccessible(true);
            Field chunkMapField = net.minecraft.server.level.ServerChunkCache.class.getDeclaredField("chunkMap");
            chunkMapField.setAccessible(true);
            Field threadField = net.minecraft.server.MinecraftServer.class.getDeclaredField("serverThread");
            threadField.setAccessible(true);
            Field levelsField = net.minecraft.server.MinecraftServer.class.getDeclaredField("levels");
            levelsField.setAccessible(true);

            try {
                Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
                Field uf = unsafeCls.getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                Object unsafe = uf.get(null);
                Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

                var server = (net.minecraft.server.MinecraftServer)
                    alloc.invoke(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
                threadField.set(server, Thread.currentThread());

                StubChunkMap owMap = (StubChunkMap) alloc.invoke(unsafe, StubChunkMap.class);
                owMap.batches = new ArrayList<>();
                StubChunkCache owCache = (StubChunkCache) alloc.invoke(unsafe, StubChunkCache.class);
                owCache.loaded = new HashMap<>();
                chunkMapField.set(owCache, owMap);
                StubServerLevel overworld = (StubServerLevel) alloc.invoke(unsafe, StubServerLevel.class);
                overworld.srv = server;
                overworld.cache = owCache;
                overworld.pcf = pcf;
                overworld.regAccess = regAccess;
                overworld.dimKey = net.minecraft.world.level.Level.OVERWORLD;
                overworld.minY = -64;
                overworld.height = 384;

                StubChunkMap neMap = (StubChunkMap) alloc.invoke(unsafe, StubChunkMap.class);
                neMap.batches = new ArrayList<>();
                StubChunkCache neCache = (StubChunkCache) alloc.invoke(unsafe, StubChunkCache.class);
                neCache.loaded = new HashMap<>();
                chunkMapField.set(neCache, neMap);
                StubServerLevel nether = (StubServerLevel) alloc.invoke(unsafe, StubServerLevel.class);
                nether.srv = server;
                nether.cache = neCache;
                nether.pcf = pcf;
                nether.regAccess = regAccess;
                nether.dimKey = net.minecraft.world.level.Level.NETHER;
                nether.minY = 0;
                nether.height = 256;

                Map<Object, Object> levels = new LinkedHashMap<>();
                levels.put(net.minecraft.world.level.Level.OVERWORLD, overworld);
                levels.put(net.minecraft.world.level.Level.NETHER, nether);
                levelsField.set(server, levels);
                serverField.set(adapter, server);
                Mc264StagedChunkGen.reset();

                CountingLevelChunk negChunk = newChunk(overworld, pcf, -3, -1, plains);
                CountingLevelChunk zeroChunk = newChunk(overworld, pcf, 0, 0, plains);
                CountingLevelChunk neChunk = newChunk(nether, pcf, 0, 0, forest);
                owCache.loaded.put(negChunk.getPos().pack(), negChunk);
                testFeatureBoxRequests();
                testFeatureBlocks(overworld, negChunk);
                testFeatureRegion(overworld, plains, unsafe, alloc);
                owCache.loaded.put(zeroChunk.getPos().pack(), zeroChunk);
                owCache.loaded.put(net.minecraft.world.level.ChunkPos.pack(5, 5),
                    new EmptyStubChunk(overworld, new net.minecraft.world.level.ChunkPos(5, 5)));
                neCache.loaded.put(neChunk.getPos().pack(), neChunk);

                byte[] out = new byte[5];

                // 1. Fail-closed paths (no mutation, no plains fallback, no unsaved, no pending resend).
                check(callSetBiome(server, adapter, 0, -33, 64, -1, 0L, out) == 5 && out[0] == 0, "zero hash rejected");
                check(callSetBiome(server, adapter, -1, 0, 64, 0, unknownH, out) == 5 && out[0] == 0, "unknown hash rejected");
                check(neChunk.getBiome(0, 64, 0).is(forest.key()), "unknown hash does not fall back to plains");
                check(callSetBiome(server, adapter, 0, 16, 64, 0, desertH, out) == 5 && out[0] == 0, "unloaded chunk rejected");
                check(callSetBiome(server, adapter, 0, 80, 64, 80, desertH, out) == 5 && out[0] == 0, "empty chunk rejected");
                check(callSetBiome(server, adapter, 99, 0, 64, 0, desertH, out) == 5 && out[0] == 0, "unknown dim rejected");
                check(callSetBiome(server, adapter, 0, 0, -65, 0, desertH, out) == 5 && out[0] == 0, "ow y=-65 rejected");
                check(callSetBiome(server, adapter, 0, 0, 320, 0, desertH, out) == 5 && out[0] == 0, "ow y=320 rejected");
                check(callSetBiome(server, adapter, -1, 0, -1, 0, desertH, out) == 5 && out[0] == 0, "nether y=-1 rejected");
                check(callSetBiome(server, adapter, -1, 0, 256, 0, desertH, out) == 5 && out[0] == 0, "nether y=256 rejected");
                check(callSetBiome(server, adapter, 0, -30_000_001, 64, 0, desertH, out) == 5 && out[0] == 0, "x < -MAX rejected");
                check(callSetBiome(server, adapter, 0, 30_000_000, 64, 0, desertH, out) == 5 && out[0] == 0, "x >= MAX rejected");
                check(callSetBiome(server, adapter, 0, 0, 64, -30_000_001, desertH, out) == 5 && out[0] == 0, "z < -MAX rejected");
                check(callSetBiome(server, adapter, 0, 0, 64, 30_000_000, desertH, out) == 5 && out[0] == 0, "z >= MAX rejected");
                check(callSetBiome(server, adapter, 0, Integer.MIN_VALUE, 64, Integer.MAX_VALUE, desertH, out) == 5 && out[0] == 0,
                    "int extremes rejected");

                // Off-server-thread caller fails closed.
                threadField.set(server, new Thread("not-server"));
                check(callSetBiome(server, adapter, 0, 0, 64, 0, desertH, out) == 5 && out[0] == 0, "off-thread rejected");
                threadField.set(server, Thread.currentThread());

                check(negChunk.unsavedCalls == 0 && zeroChunk.unsavedCalls == 0 && neChunk.unsavedCalls == 0,
                    "failed calls do not markUnsaved");
                check(Mc264StagedChunkGen.pendingBiomeResendCount() == 0, "failed calls do not enqueue resend");

                // 2. Per-block 16x16x16 write at negative coords (-33, 64, -1) leaves neighbors untouched.
                check(callSetBiome(server, adapter, 0, -33, 64, -1, desertH, out) == 5
                    && out[0] == 1 && PlayerOpsCodec.le32(out, 1) == biomeReg.getId(desert.value()),
                    "set_biome desert succeeds with raw ID");
                check(negChunk.getBiome(-33, 64, -1).is(desert.key()), "target block is desert");
                check(negChunk.getBiome(-34, 64, -1).is(plains.key()), "x-1 neighbor stays plains");
                check(negChunk.getBiome(-33, 65, -1).is(plains.key()), "y+1 neighbor stays plains");
                check(negChunk.getBiome(-33, 64, -2).is(plains.key()), "z-1 neighbor stays plains");
                check(negChunk.getBiome(-36, 64, -4).is(plains.key()), "quart origin stays plains");
                check(negChunk.unsavedCalls == 1 && negChunk.isUnsaved(), "chunk marked unsaved");

                // Custom biome and build-height boundaries.
                check(callSetBiome(server, adapter, 0, -48, -64, -16, customH, out) == 5
                    && out[0] == 1 && PlayerOpsCodec.le32(out, 1) == biomeReg.getId(custom.value()),
                    "custom biome at minY succeeds");
                check(negChunk.getBiome(-48, -64, -16).is(custom.key()), "custom biome stored at minY");
                check(callSetBiome(server, adapter, 0, -48, 319, -16, forestH, out) == 5 && out[0] == 1,
                    "biome at maxY=319 succeeds");
                check(negChunk.getBiome(-48, 319, -16).is(forest.key()), "biome stored at maxY=319");

                // ClientboundChunksBiomesPacket round-trip preserves exact per-block change.
                var pkt = net.minecraft.network.protocol.game.ClientboundChunksBiomesPacket.forChunks(List.of(negChunk));
                CountingLevelChunk clientCopy = newChunk(overworld, pcf, -3, -1, plains);
                clientCopy.replaceBiomes(pkt.chunkBiomeData().get(0).getReadBuffer());
                check(clientCopy.getBiome(-33, 64, -1).is(desert.key()) && clientCopy.getBiome(-34, 64, -1).is(plains.key()),
                    "ClientboundChunksBiomesPacket round-trips per-block biome");
                check(clientCopy.getBiome(-48, -64, -16).is(custom.key()),
                    "ClientboundChunksBiomesPacket round-trips custom biome");

                // 3. Coalescing across many writes in one tick (64 in negChunk, 16 in zeroChunk, 1 in nether).
                for (int dy = 0; dy < 4; dy++) {
                    for (int dz = 0; dz < 4; dz++) {
                        for (int dx = 0; dx < 4; dx++) {
                            check(callSetBiome(server, adapter, 0, -40 + dx, 64 + dy, -8 + dz, forestH, out) == 5
                                && out[0] == 1, "loop negChunk");
                        }
                    }
                }
                for (int i = 0; i < 16; i++) {
                    check(callSetBiome(server, adapter, 0, i, 64, 0, desertH, out) == 5 && out[0] == 1, "loop zeroChunk");
                }
                check(callSetBiome(server, adapter, -1, 0, 255, 0, plainsH, out) == 5
                    && out[0] == 1 && PlayerOpsCodec.le32(out, 1) == 0, "nether set to entry 0 plains");
                check(owMap.batches.isEmpty() && neMap.batches.isEmpty(), "no packets sent before end-of-tick flush");
                check(Mc264StagedChunkGen.pendingBiomeResendCount() == 3, "3 distinct dirty chunks coalesced");

                Mc264StagedChunkGen.flushPendingBiomeResends(adapter, server);
                check(Mc264StagedChunkGen.pendingBiomeResendCount() == 0, "pending cleared after flush");
                check(owMap.batches.size() == 1 && owMap.batches.get(0).size() == 2
                    && owMap.batches.get(0).contains(negChunk) && owMap.batches.get(0).contains(zeroChunk),
                    "overworld flushed in 1 coalesced batch of 2 chunks");
                check(neMap.batches.size() == 1 && neMap.batches.get(0).size() == 1
                    && neMap.batches.get(0).get(0) == neChunk,
                    "nether flushed in 1 batch of 1 chunk");

                // Second flush and idempotent repeat are no-ops.
                int prevUnsaved = negChunk.unsavedCalls;
                check(callSetBiome(server, adapter, 0, -33, 64, -1, desertH, out) == 5 && out[0] == 1,
                    "idempotent write returns true");
                check(negChunk.unsavedCalls == prevUnsaved, "idempotent write skips markUnsaved");
                check(Mc264StagedChunkGen.pendingBiomeResendCount() == 0, "idempotent write skips resend enqueue");
                Mc264StagedChunkGen.flushPendingBiomeResends(adapter, server);
                check(owMap.batches.size() == 1, "second flush sends nothing");

                // 4. Chunk unloaded before flush is skipped without synchronous getChunk.
                owMap.batches.clear();
                check(callSetBiome(server, adapter, 0, 1, 65, 1, forestH, out) == 5 && out[0] == 1, "dirty zeroChunk");
                owCache.loaded.remove(zeroChunk.getPos().pack());
                Mc264StagedChunkGen.flushPendingBiomeResends(adapter, server);
                check(owMap.batches.isEmpty() && Mc264StagedChunkGen.pendingBiomeResendCount() == 0,
                    "unloaded dirty chunk skipped cleanly");
                owCache.loaded.put(zeroChunk.getPos().pack(), zeroChunk);

                // 5. activeChunkGenTarget safety during HOOK_CHUNK_GEN (no packets mid-gen).
                CountingLevelChunk promoting = newChunk(overworld, pcf, 2, -2, plains);
                targetField.set(adapter, promoting);
                notifyField.setBoolean(adapter, false);
                check(callSetBiome(server, adapter, 0, 32, 64, -32, desertH, out) == 5 && out[0] == 1,
                    "set_biome writes activeChunkGenTarget directly");
                check(promoting.getBiome(32, 64, -32).is(desert.key()) && promoting.unsavedCalls == 1,
                    "promoting chunk updated and marked unsaved");
                check(Mc264StagedChunkGen.pendingBiomeResendCount() == 0,
                    "notifyClients=false does not enqueue promoting chunk");

                // Loaded neighbor mutated during HOOK_CHUNK_GEN is queued, never sent mid-gen.
                check(callSetBiome(server, adapter, 0, 2, 65, 2, customH, out) == 5 && out[0] == 1,
                    "loaded neighbor writable during HOOK_CHUNK_GEN");
                check(Mc264StagedChunkGen.pendingBiomeResendCount() == 1, "neighbor queued");
                // Deferred HOOK_CHUNK_GEN (notifyClients=true) queues promoting chunk, still never sends mid-gen.
                notifyField.setBoolean(adapter, true);
                check(callSetBiome(server, adapter, 0, 33, 64, -32, forestH, out) == 5 && out[0] == 1,
                    "notifyClients=true writes promoting chunk");
                check(Mc264StagedChunkGen.pendingBiomeResendCount() == 2, "promoting queued when notifyClients=true");
                Mc264StagedChunkGen.flushPendingBiomeResends(adapter, server);
                check(owMap.batches.isEmpty() && Mc264StagedChunkGen.pendingBiomeResendCount() == 2,
                    "flush is blocked while activeChunkGenTarget != null");

                targetField.set(adapter, null);
                notifyField.setBoolean(adapter, false);
                owCache.loaded.put(promoting.getPos().pack(), promoting);
                Mc264StagedChunkGen.flushPendingBiomeResends(adapter, server);
                check(owMap.batches.size() == 1 && owMap.batches.get(0).size() == 2,
                    "queued chunks flush once after HOOK_CHUNK_GEN finishes");

                // 6. Batch splitting above MAX_BIOME_RESEND_BATCH_CHUNKS (65 -> 64 + 1).
                owMap.batches.clear();
                int total = Mc264StagedChunkGen.MAX_BIOME_RESEND_BATCH_CHUNKS + 1;
                for (int i = 0; i < total; i++) {
                    int cx = 100 + i;
                    CountingLevelChunk c = newChunk(overworld, pcf, cx, 0, plains);
                    owCache.loaded.put(c.getPos().pack(), c);
                    check(callSetBiome(server, adapter, 0, cx << 4, 64, 0, desertH, out) == 5 && out[0] == 1,
                        "batch chunk " + i);
                }
                Mc264StagedChunkGen.flushPendingBiomeResends(adapter, server);
                check(owMap.batches.size() == 2
                    && owMap.batches.get(0).size() == Mc264StagedChunkGen.MAX_BIOME_RESEND_BATCH_CHUNKS
                    && owMap.batches.get(1).size() == 1,
                    "65 dirty chunks split into 64 + 1 resend batches");

                // 7. Non-PalettedContainer PalettedContainerRO fallback uses fillBiome copy cleanly.
                var wrappedSec = new net.minecraft.world.level.chunk.LevelChunkSection(
                    pcf.createForBlockStates(), new ReadOnlyBiomeWrapper<>(pcf.createForBiomes()));
                check(Mc264StagedChunkGen.setSectionBiome(wrappedSec, 8, 4, 12, desert),
                    "RO wrapper fallback updates target block");
                check(wrappedSec.getBiome(8, 4, 12).is(desert.key()) && wrappedSec.getBiome(8, 4, 11).is(plains.key()),
                    "RO wrapper fallback is per-block");

                // 8. Mc264WorldQuery.extractBiomes samples (bx << 2, by << 2, bz << 2) quart origins.
                int[] sampled = Mc264WorldQuery.extractBiomes(wrappedSec, biomeReg);
                int qIdx = (1 << 4) | (3 << 2) | 2; // (bx=2->8, by=1->4, bz=3->12)
                check(sampled != null && sampled[qIdx] == biomeReg.getId(desert.value())
                    && sampled[0] == biomeReg.getId(plains.value()),
                    "extractBiomes samples 26.4.1 quart origins (<< 2)");

                // 9. Registry swap invalidates cached biome hash index and reset() clears pending resends.
                var biomeReg2 = new net.minecraft.core.MappedRegistry<net.minecraft.world.level.biome.Biome>(
                    net.minecraft.core.registries.Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
                var desert2 = biomeReg2.register(
                    net.minecraft.world.level.biome.Biomes.DESERT,
                    biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.DESERT).value(),
                    net.minecraft.core.RegistrationInfo.BUILT_IN);
                biomeReg2.freeze();
                check(Mc264StagedChunkGen.resolveBiomeByHash(biomeReg2, desertH) == desert2,
                    "registry swap resolves against new registry");
                check(Mc264StagedChunkGen.resolveBiomeByHash(biomeReg2, forestH) == null,
                    "registry swap drops biome absent from new registry");

                check(callSetBiome(server, adapter, 0, 3, 65, 3, forestH, out) == 5 && out[0] == 1, "queue before reset");
                check(Mc264StagedChunkGen.pendingBiomeResendCount() == 1, "pending=1 before reset");
                Mc264StagedChunkGen.reset();
                check(Mc264StagedChunkGen.pendingBiomeResendCount() == 0, "reset clears pending resends");
            } finally {
                Mc264StagedChunkGen.reset();
                targetField.set(adapter, null);
                notifyField.setBoolean(adapter, false);
                serverField.set(adapter, null);
                rt.shutdown();
                deleteRecursive(tmp);
            }
        }
    }

    private static void testSetSignTextBytecodeInvariants() throws IOException {
        ClassModel cm = readClassModel("com/marrow/mc264/Mc264SignOps.class");
        boolean sawGetChunkNow = false;
        boolean sawLiteral = false;
        for (MethodModel mm : cm.methods()) {
            var codeOpt = mm.code();
            if (codeOpt.isEmpty()) continue;
            for (CodeElement ce : codeOpt.get()) {
                if (ce instanceof InvokeInstruction inv) {
                    String owner = inv.owner().asInternalName();
                    String name = inv.name().stringValue();
                    check(!owner.startsWith("net/minecraft/client/"),
                        "i1026: Mc264SignOps must not reference client class " + owner);
                    check(!owner.startsWith("java/lang/reflect/"),
                        "i1026: Mc264SignOps must not use reflection: " + owner + "." + name);
                    check(!(name.equals("getChunk") || name.equals("getChunkAt")),
                        "i1026: Mc264SignOps must never call blocking " + owner + "." + name);
                    check(!(owner.equals("net/minecraft/world/level/block/entity/SignText") && name.equals("asMutable")),
                        "i1026: Mc264SignOps must avoid 26.4.1 SignText.asMutable filteredMessages bug");
                    if (name.equals("getChunkNow")) sawGetChunkNow = true;
                    if (owner.equals("net/minecraft/network/chat/Component") && name.equals("literal")) sawLiteral = true;
                }
            }
        }
        check(sawGetChunkNow, "i1026: Mc264SignOps uses non-blocking getChunkNow");
        check(sawLiteral, "i1026: Mc264SignOps uses Component.literal");
    }

    private static byte[] setSignTextReq(int dim, int x, int y, int z, boolean front, int line, String text) {
        byte[] tb = text.getBytes(StandardCharsets.UTF_8);
        byte[] req = new byte[WorldGenCodec.SET_SIGN_TEXT_CMD_HDR_BYTES + tb.length];
        req[0] = (byte) PlayerOpsCodec.SUB_SET_SIGN_TEXT;
        PlayerOpsCodec.putLe32(req, 8, dim);
        PlayerOpsCodec.putLe32(req, 12, x);
        PlayerOpsCodec.putLe32(req, 16, y);
        PlayerOpsCodec.putLe32(req, 20, z);
        req[24] = (byte) (front ? 1 : 0);
        PlayerOpsCodec.putLe32(req, 28, line);
        PlayerOpsCodec.putLe32(req, 32, tb.length);
        System.arraycopy(tb, 0, req, WorldGenCodec.SET_SIGN_TEXT_CMD_HDR_BYTES, tb.length);
        return req;
    }

    private static final class SetSignTextRuntime {
        private static final class RecordingSign extends net.minecraft.world.level.block.entity.SignBlockEntity {
            int setChangedCount;

            RecordingSign(BlockPos pos) {
                super(pos, Blocks.OAK_SIGN.defaultBlockState());
            }

            @Override
            public void setChanged() {
                setChangedCount++;
            }
        }

        private static final class StubLightEngine extends net.minecraft.server.level.ThreadedLevelLightEngine {
            StubLightEngine() {
                super(null, null, false, null, null);
            }

            @Override public void checkBlock(BlockPos pos) {}
            @Override public void updateSectionStatus(net.minecraft.core.SectionPos pos, boolean empty) {}
        }

        private static final class SignStubChunkCache extends net.minecraft.server.level.ServerChunkCache {
            Map<Long, LevelChunk> loaded;
            List<BlockPos> blockChangedCalls;
            StubLightEngine lightEngine;

            @Override
            public net.minecraft.server.level.ThreadedLevelLightEngine getLightEngine() {
                return lightEngine;
            }

            SignStubChunkCache() {
                super(null, null, null, null, null, null, 0, 0, false, null);
            }

            @Override
            public LevelChunk getChunkNow(int cx, int cz) {
                return loaded.get(net.minecraft.world.level.ChunkPos.pack(cx, cz));
            }

            @Override
            public void blockChanged(BlockPos pos) {
                blockChangedCalls.add(pos.immutable());
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkAccess getChunk(
                int cx, int cz, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load
            ) {
                throw new AssertionError("i1026: unexpected synchronous getChunk(" + cx + ", " + cz + ")");
            }
        }

        private static final class SignStubLevel extends net.minecraft.server.level.ServerLevel {
            net.minecraft.server.MinecraftServer srv;
            SignStubChunkCache cache;
            net.minecraft.world.level.chunk.PalettedContainerFactory pcf;
            net.minecraft.core.RegistryAccess regAccess;
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimKey;
            List<BlockPos> sendBlockUpdatedCalls;
            List<BlockPos> blockEntityChangedCalls;

            SignStubLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override public net.minecraft.server.MinecraftServer getServer() { return srv; }
            @Override public net.minecraft.server.level.ServerChunkCache getChunkSource() { return cache; }
            @Override public net.minecraft.world.level.chunk.PalettedContainerFactory palettedContainerFactory() { return pcf; }
            @Override public net.minecraft.core.RegistryAccess registryAccess() { return regAccess; }
            @Override public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension() { return dimKey; }
            @Override public int getMinY() { return -64; }
            @Override public int getHeight() { return 384; }

            @Override
            public void sendBlockUpdated(
                BlockPos pos,
                net.minecraft.world.level.block.state.BlockState oldState,
                net.minecraft.world.level.block.state.BlockState newState,
                int flags
            ) {
                sendBlockUpdatedCalls.add(pos.immutable());
            }

            @Override
            public void blockEntityChanged(BlockPos pos) {
                blockEntityChangedCalls.add(pos.immutable());
            }

            @Override
            public void updateNeighbourForOutputSignal(BlockPos pos, net.minecraft.world.level.block.Block block) {
                // No-op in stub level (avoids reading neighbor chunks during setChanged).
            }

            @Override
            public boolean setBlock(BlockPos pos, net.minecraft.world.level.block.state.BlockState state, int flags, int limit) {
                LevelChunk lc = cache.getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
                if (lc == null) return false;
                return lc.setBlockState(pos, state, net.minecraft.world.level.block.Block.UPDATE_SKIP_ALL_SIDEEFFECTS) != null;
            }

            @Override
            public LevelChunk getChunkAt(BlockPos pos) {
                throw new AssertionError("i1026: unexpected getChunkAt(" + pos + ")");
            }
        }

        private static int callSync(
            net.minecraft.server.MinecraftServer srv,
            Mc264Adapter ad,
            int dim, int x, int y, int z, boolean front, int line, String text,
            byte[] out
        ) {
            byte[] req = setSignTextReq(dim, x, y, z, front, line, text);
            return Mc264StagedChunkGen.handleSyncCall(
                srv, ad, WorldGenCodec.SYNC_OP_SET_SIGN_TEXT, req, req.length, out, out.length);
        }

        private static byte[] setBlockPayload(int dim, int x, int y, int z, int stateId) {
            byte[] p = new byte[20];
            PlayerOpsCodec.putLe32(p, 0, dim);
            PlayerOpsCodec.putLe32(p, 4, x);
            PlayerOpsCodec.putLe32(p, 8, y);
            PlayerOpsCodec.putLe32(p, 12, z);
            PlayerOpsCodec.putLe32(p, 16, stateId);
            return p;
        }

        @SuppressWarnings("unchecked")
        static void run() throws Exception {
            var SignTextSlot = net.minecraft.world.level.block.entity.SignTextSlot.class;
            check(SignTextSlot != null, "i1026: SignTextSlot loaded");
            var FRONT = net.minecraft.world.level.block.entity.SignTextSlot.FRONT;
            var BACK = net.minecraft.world.level.block.entity.SignTextSlot.BACK;

            // 1. isSignBlockState covers standing, wall, hanging, and wall-hanging signs only.
            check(Mc264SignOps.isSignBlockState(Blocks.OAK_SIGN.defaultBlockState()), "i1026: oak_sign");
            check(Mc264SignOps.isSignBlockState(Blocks.OAK_WALL_SIGN.defaultBlockState()), "i1026: oak_wall_sign");
            check(Mc264SignOps.isSignBlockState(Blocks.OAK_HANGING_SIGN.defaultBlockState()), "i1026: oak_hanging_sign");
            check(Mc264SignOps.isSignBlockState(Blocks.OAK_WALL_HANGING_SIGN.defaultBlockState()), "i1026: oak_wall_hanging_sign");
            check(!Mc264SignOps.isSignBlockState(Blocks.STONE.defaultBlockState()), "i1026: stone not sign");
            check(!Mc264SignOps.isSignBlockState(Blocks.CHEST.defaultBlockState()), "i1026: chest not sign");
            check(!Mc264SignOps.isSignBlockState(Blocks.AIR.defaultBlockState()), "i1026: air not sign");
            check(!Mc264SignOps.isSignBlockState(null), "i1026: null not sign");

            // 2. withPlainLine preserves distinct filteredMessages on untouched lines, color, and glow,
            // and stores JSON/clickEvent/selector payloads strictly as plain unstyled literals.
            var orig = new net.minecraft.world.level.block.entity.SignText(
                List.of(
                    net.minecraft.network.chat.Component.literal("raw0"),
                    net.minecraft.network.chat.Component.literal("raw1"),
                    net.minecraft.network.chat.CommonComponents.EMPTY,
                    net.minecraft.network.chat.CommonComponents.EMPTY),
                List.of(
                    net.minecraft.network.chat.Component.literal("filt0"),
                    net.minecraft.network.chat.Component.literal("****"),
                    net.minecraft.network.chat.CommonComponents.EMPTY,
                    net.minecraft.network.chat.CommonComponents.EMPTY),
                net.minecraft.world.item.DyeColor.YELLOW,
                true);
            String tricky = "{\"text\":\"hi\",\"clickEvent\":{\"action\":\"run_command\",\"value\":\"/op @a\"}}";
            var next = Mc264SignOps.withPlainLine(orig, 0, tricky);
            check(tricky.equals(next.getMessages(false).get(0).getString()), "i1026: raw[0] literal");
            check(tricky.equals(next.getMessages(true).get(0).getString()), "i1026: filtered[0] matches raw[0]");
            check(next.getMessages(false).get(0).getStyle().isEmpty(), "i1026: style is empty");
            check(!next.hasAnyClickCommands(false) && !next.hasAnyClickCommands(true), "i1026: zero click commands");
            check("raw1".equals(next.getMessages(false).get(1).getString()), "i1026: raw[1] preserved");
            check("****".equals(next.getMessages(true).get(1).getString()), "i1026: filtered[1] preserved");
            check(next.getColor() == net.minecraft.world.item.DyeColor.YELLOW, "i1026: color preserved");
            check(next.hasGlowingText(), "i1026: glowing preserved");
            var cleared = Mc264SignOps.withPlainLine(next, 0, "");
            check("".equals(cleared.getMessages(false).get(0).getString())
                && "".equals(cleared.getMessages(true).get(0).getString()), "i1026: clear line");

            // 3. applySignTextToChunk(notifyLevel=false) skips setChanged, handles null level,
            // preserves isWaxed and extra DataComponentMap, and works on HangingSignBlockEntity.
            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            Field uf = unsafeCls.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

            RecordingChunk rc = (RecordingChunk) alloc.invoke(unsafe, RecordingChunk.class);
            RecordingSign rs = new RecordingSign(BlockPos.ZERO);
            var waxMap = net.minecraft.core.component.DataComponentMap.builder()
                .set(net.minecraft.core.component.DataComponents.WAXED, net.minecraft.util.Unit.INSTANCE)
                .set(net.minecraft.core.component.DataComponents.SIGN_TEXT_BACK,
                    Mc264SignOps.withPlainLine(net.minecraft.world.level.block.entity.SignText.EMPTY, 2, "KeepBack"))
                .build();
            rs.applyComponents(waxMap, net.minecraft.core.component.DataComponentPatch.EMPTY);
            var extraMap = net.minecraft.core.component.DataComponentMap.builder()
                .set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("Marker"))
                .build();
            rs.setComponents(extraMap);
            check(rs.isWaxed(), "i1026: seeded waxed");
            rc.be = rs;
            check(Mc264SignOps.applySignTextToChunk(null, rc, BlockPos.ZERO, true, 0, "Exit", false) == rs,
                "i1026: notify=false overwrites waxed sign");
            check(rs.isWaxed(), "i1026: waxed state preserved");
            check(rs.setChangedCount == 0 && rc.markUnsavedCount == 1,
                "i1026: notify=false marks unsaved without setChanged");
            check("Exit".equals(rs.getText(FRONT).getMessages(false).get(0).getString()), "i1026: front[0] set");
            check("KeepBack".equals(rs.getText(BACK).getMessages(false).get(2).getString()), "i1026: back preserved");
            check(rs.components().equals(extraMap), "i1026: extra components preserved");

            var hanging = new net.minecraft.world.level.block.entity.HangingSignBlockEntity(
                BlockPos.ZERO, Blocks.OAK_HANGING_SIGN.defaultBlockState());
            rc.be = hanging;
            check(Mc264SignOps.applySignTextToChunk(null, rc, BlockPos.ZERO, false, 3, "Tavern", false) == hanging,
                "i1026: hanging sign supported");
            check("Tavern".equals(hanging.getText(BACK).getMessages(false).get(3).getString()),
                "i1026: hanging sign back[3] set");

            rc.be = new ChestBlockEntity(BlockPos.ZERO, Blocks.CHEST.defaultBlockState());
            int unsavedBefore = rc.markUnsavedCount;
            check(Mc264SignOps.applySignTextToChunk(null, rc, BlockPos.ZERO, true, 0, "No", false) == null,
                "i1026: chest rejected");
            rs.setRemoved();
            rc.be = rs;
            check(Mc264SignOps.applySignTextToChunk(null, rc, BlockPos.ZERO, true, 0, "No", false) == null,
                "i1026: removed sign rejected");
            check(rc.markUnsavedCount == unsavedBefore, "i1026: rejected writes do not dirty chunk");

            // 4. End-to-end syncSetSignText + handleSetSignText across live, same-hook set_block,
            // HOOK_CHUNK_GEN, HOOK_CHUNK_DECORATE (worker thread), off-thread, and stopping/stopped.
            var worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            var biomeLookup = worldLookup.lookupOrThrow(net.minecraft.core.registries.Registries.BIOME);
            var biomeReg = new net.minecraft.core.MappedRegistry<net.minecraft.world.level.biome.Biome>(
                net.minecraft.core.registries.Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
            var plains = biomeReg.register(
                net.minecraft.world.level.biome.Biomes.PLAINS,
                biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS).value(),
                net.minecraft.core.RegistrationInfo.BUILT_IN);
            biomeReg.freeze();
            var pcf = net.minecraft.world.level.chunk.PalettedContainerFactory.create(biomeReg);
            var regAccess = new net.minecraft.core.RegistryAccess.ImmutableRegistryAccess(List.of(biomeReg));

            Path tmp = Files.createTempDirectory("marrow-mc264-i1026-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            Mc264Adapter adapter = new Mc264Adapter(rt);
            rt.setServerCommandListener(adapter);
            Field serverField = Mc264Adapter.class.getDeclaredField("server");
            serverField.setAccessible(true);
            Field stoppingField = Mc264Adapter.class.getDeclaredField("serverStopping");
            stoppingField.setAccessible(true);
            Field stoppedField = Mc264Adapter.class.getDeclaredField("serverStopped");
            stoppedField.setAccessible(true);
            Field targetField = Mc264Adapter.class.getDeclaredField("activeChunkGenTarget");
            targetField.setAccessible(true);
            Field notifyField = Mc264Adapter.class.getDeclaredField("activeChunkGenNotifyClients");
            notifyField.setAccessible(true);
            Field threadField = net.minecraft.server.MinecraftServer.class.getDeclaredField("serverThread");
            threadField.setAccessible(true);
            Field levelsField = net.minecraft.server.MinecraftServer.class.getDeclaredField("levels");
            levelsField.setAccessible(true);
            Field stageField = Mc264StagedChunkGen.class.getDeclaredField("ACTIVE_STAGE");
            stageField.setAccessible(true);
            var activeStageTl = (ThreadLocal<Mc264StagedChunkGen.ActiveStage>) stageField.get(null);

            try {
                var server = (net.minecraft.server.MinecraftServer)
                    alloc.invoke(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
                threadField.set(server, Thread.currentThread());

                SignStubChunkCache cache = (SignStubChunkCache) alloc.invoke(unsafe, SignStubChunkCache.class);
                cache.loaded = new HashMap<>();
                cache.blockChangedCalls = new ArrayList<>();
                cache.lightEngine = (StubLightEngine) alloc.invoke(unsafe, StubLightEngine.class);
                SignStubLevel ow = (SignStubLevel) alloc.invoke(unsafe, SignStubLevel.class);
                ow.srv = server;
                ow.cache = cache;
                ow.pcf = pcf;
                ow.regAccess = regAccess;
                ow.dimKey = net.minecraft.world.level.Level.OVERWORLD;
                ow.sendBlockUpdatedCalls = new ArrayList<>();
                ow.blockEntityChangedCalls = new ArrayList<>();

                Map<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>,
                    net.minecraft.server.level.ServerLevel> levels = new LinkedHashMap<>();
                levels.put(net.minecraft.world.level.Level.OVERWORLD, ow);
                levelsField.set(server, levels);
                serverField.set(adapter, server);

                var cp0 = new net.minecraft.world.level.ChunkPos(0, 0);
                var proto0 = new net.minecraft.world.level.chunk.ProtoChunk(
                    cp0, net.minecraft.world.level.chunk.UpgradeData.EMPTY, ow, pcf, null);
                proto0.fillBiomes((bx, by, bz) -> plains);
                proto0.setBlockState(new BlockPos(0, 64, 0), Blocks.STONE.defaultBlockState());
                LevelChunk lc0 = new LevelChunk(ow, proto0, null);
                cache.loaded.put(cp0.pack(), lc0);

                // Empty chunk at (2, 0).
                var cpEmpty = new net.minecraft.world.level.ChunkPos(2, 0);
                cache.loaded.put(cpEmpty.pack(), new SetBiomeRuntime.EmptyStubChunk(ow, cpEmpty));

                BlockPos signPos = new BlockPos(1, 64, 2);
                lc0.setBlockState(signPos, Blocks.OAK_SIGN.defaultBlockState(),
                    net.minecraft.world.level.block.Block.UPDATE_SKIP_ALL_SIDEEFFECTS);
                byte[] out = new byte[1];

                // Live loaded chunk: applies, sets changed, sends block update.
                check(callSync(server, adapter, 0, 1, 64, 2, true, 0, "Exit", out) == 1
                    && out[0] == WorldGenCodec.SET_SIGN_TEXT_APPLIED, "i1026: live sign applied");
                var liveBe = (net.minecraft.world.level.block.entity.SignBlockEntity)
                    lc0.getBlockEntity(signPos, LevelChunk.EntityCreationType.CHECK);
                check(liveBe != null && "Exit".equals(liveBe.getText(FRONT).getMessages(false).get(0).getString()),
                    "i1026: live sign text readable");
                check(ow.sendBlockUpdatedCalls.contains(signPos), "i1026: live write calls sendBlockUpdated");
                check(ow.blockEntityChangedCalls.contains(signPos), "i1026: live write calls setChanged");

                // Rejections: no sign, unloaded chunk, empty chunk, unknown dim, OOB y, bad line, newline.
                check(callSync(server, adapter, 0, 9, 64, 9, true, 0, "No", out) == 1 && out[0] == 0, "i1026: air rejected");
                check(callSync(server, adapter, 0, 16, 64, 0, true, 0, "No", out) == 1 && out[0] == 0, "i1026: unloaded rejected");
                check(callSync(server, adapter, 0, 32, 64, 0, true, 0, "No", out) == 1 && out[0] == 0, "i1026: empty chunk rejected");
                check(callSync(server, adapter, 99, 1, 64, 2, true, 0, "No", out) == 1 && out[0] == 0, "i1026: unknown dim rejected");
                check(callSync(server, adapter, 0, 1, 400, 2, true, 0, "No", out) == 1 && out[0] == 0, "i1026: OOB y rejected");
                check(callSync(server, adapter, 0, 1, 64, 2, true, 4, "No", out) == 1 && out[0] == 0, "i1026: line 4 rejected");
                check(callSync(server, adapter, 0, 1, 64, 2, true, 0, "a\nb", out) == 1 && out[0] == 0, "i1026: newline rejected");

                // Stopping / stopped rejected.
                stoppingField.setBoolean(adapter, true);
                check(callSync(server, adapter, 0, 1, 64, 2, true, 0, "Stop", out) == 1 && out[0] == 0,
                    "i1026: stopping rejected");
                stoppingField.setBoolean(adapter, false);
                stoppedField.setBoolean(adapter, true);
                check(callSync(server, adapter, 0, 1, 64, 2, true, 0, "Stop", out) == 1 && out[0] == 0,
                    "i1026: stopped rejected");
                stoppedField.setBoolean(adapter, false);

                // Off-thread outside ACTIVE_STAGE rejected; inside ACTIVE_STAGE (HOOK_CHUNK_DECORATE) succeeds.
                var cpProto = new net.minecraft.world.level.ChunkPos(5, 5);
                var protoDec = new net.minecraft.world.level.chunk.ProtoChunk(
                    cpProto, net.minecraft.world.level.chunk.UpgradeData.EMPTY, ow, pcf, null);
                BlockPos decPos = new BlockPos(82, 64, 83);
                protoDec.setBlockState(decPos, Blocks.OAK_SIGN.defaultBlockState());
                final int[] workerRes = { -9, -9, -9 };
                Thread worker = new Thread(() -> {
                    byte[] wo = new byte[1];
                    callSync(server, adapter, 0, 1, 64, 2, true, 0, "Off", wo);
                    workerRes[0] = wo[0];
                    activeStageTl.set(new Mc264StagedChunkGen.ActiveStage(
                        ow, 0, null, protoDec, WorldGenCodec.CHUNK_STAGE_TOP_LAYER));
                    try {
                        callSync(server, adapter, 0, 82, 64, 83, true, 1, "Decor", wo);
                        workerRes[1] = wo[0];
                        callSync(server, adapter, 0, 82, 65, 83, true, 0, "Air", wo);
                        workerRes[2] = wo[0];
                    } finally {
                        activeStageTl.remove();
                    }
                }, "marrow-i1026-worker");
                worker.start();
                worker.join(10_000L);
                check(workerRes[0] == WorldGenCodec.SET_SIGN_TEXT_REJECTED, "i1026: off-thread rejected");
                check(workerRes[1] == WorldGenCodec.SET_SIGN_TEXT_APPLIED, "i1026: HOOK_CHUNK_DECORATE worker applied");
                check(workerRes[2] == WorldGenCodec.SET_SIGN_TEXT_REJECTED, "i1026: HOOK_CHUNK_DECORATE air rejected");
                var decBe = (net.minecraft.world.level.block.entity.SignBlockEntity) protoDec.getBlockEntity(decPos);
                check(decBe != null && "Decor".equals(decBe.getText(FRONT).getMessages(false).get(1).getString()),
                    "i1026: ProtoChunk sign written on worker thread");

                // Same-hook after CMD_SET_BLOCK on loaded chunk: QUEUE -> stone REJECTED -> hanging QUEUE -> FIFO drain.
                int oakSignId = net.minecraft.world.level.block.Block.getId(Blocks.OAK_SIGN.defaultBlockState());
                int stoneId = net.minecraft.world.level.block.Block.getId(Blocks.STONE.defaultBlockState());
                int hangId = net.minecraft.world.level.block.Block.getId(Blocks.OAK_HANGING_SIGN.defaultBlockState());
                BlockPos qPos = new BlockPos(4, 64, 4);
                byte[] sbOak = setBlockPayload(0, 4, 64, 4, oakSignId);
                check(rt.rings().serverCmd.tryPush(
                    HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_BLOCK, 0, sbOak, 0, sbOak.length)), "i1026: push oak");
                check(callSync(server, adapter, 0, 4, 64, 4, true, 0, "First", out) == 1
                    && out[0] == WorldGenCodec.SET_SIGN_TEXT_QUEUE, "i1026: pending oak_sign returns QUEUE");
                byte[] sbStone = setBlockPayload(0, 4, 64, 4, stoneId);
                check(rt.rings().serverCmd.tryPush(
                    HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_BLOCK, 0, sbStone, 0, sbStone.length)), "i1026: push stone");
                check(callSync(server, adapter, 0, 4, 64, 4, true, 0, "Nope", out) == 1
                    && out[0] == WorldGenCodec.SET_SIGN_TEXT_REJECTED, "i1026: pending stone returns REJECTED");
                byte[] sbHang = setBlockPayload(0, 4, 64, 4, hangId);
                check(rt.rings().serverCmd.tryPush(
                    HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_BLOCK, 0, sbHang, 0, sbHang.length)), "i1026: push hang");
                check(callSync(server, adapter, 0, 4, 64, 4, true, 0, "Inn", out) == 1
                    && out[0] == WorldGenCodec.SET_SIGN_TEXT_QUEUE, "i1026: pending hanging sign returns QUEUE");
                byte[] qSign = setSignTextReq(0, 4, 64, 4, true, 0, "Inn");
                check(rt.rings().serverCmd.tryPush(
                    HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_PLAYER_OP, 0, qSign, 0, qSign.length)), "i1026: push SUB_SET_SIGN_TEXT");
                rt.drainServerCommands();
                var qBe = lc0.getBlockEntity(qPos, LevelChunk.EntityCreationType.CHECK);
                check(qBe instanceof net.minecraft.world.level.block.entity.HangingSignBlockEntity hbe
                    && "Inn".equals(hbe.getText(FRONT).getMessages(false).get(0).getString()),
                    "i1026: FIFO drain writes text onto freshly placed hanging sign");

                // HOOK_CHUNK_GEN: promoting chunk NOT in getChunkNow, same-hook set_block + set_sign_text,
                // plus direct sync write without sendBlockUpdated/setChanged.
                var cpGen = new net.minecraft.world.level.ChunkPos(3, 0);
                var protoGen = new net.minecraft.world.level.chunk.ProtoChunk(
                    cpGen, net.minecraft.world.level.chunk.UpgradeData.EMPTY, ow, pcf, null);
                protoGen.fillBiomes((bx, by, bz) -> plains);
                protoGen.setBlockState(new BlockPos(48, 64, 0), Blocks.STONE.defaultBlockState());
                SetBiomeRuntime.CountingLevelChunk lcGen = new SetBiomeRuntime.CountingLevelChunk(ow, protoGen);
                lcGen.unsavedCalls = 0;
                ow.sendBlockUpdatedCalls.clear();
                ow.blockEntityChangedCalls.clear();
                cache.blockChangedCalls.clear();
                targetField.set(adapter, lcGen);
                notifyField.setBoolean(adapter, false);

                BlockPos genPos = new BlockPos(49, 64, 1);
                byte[] sbGen = setBlockPayload(0, 49, 64, 1, oakSignId);
                check(rt.rings().serverCmd.tryPush(
                    HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_BLOCK, 0, sbGen, 0, sbGen.length)), "i1026: push gen oak");
                check(callSync(server, adapter, 0, 49, 64, 1, true, 0, "Town", out) == 1
                    && out[0] == WorldGenCodec.SET_SIGN_TEXT_QUEUE, "i1026: HOOK_CHUNK_GEN pending sign returns QUEUE");
                byte[] qGen = setSignTextReq(0, 49, 64, 1, true, 0, "Town");
                check(rt.rings().serverCmd.tryPush(
                    HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_PLAYER_OP, 0, qGen, 0, qGen.length)), "i1026: push gen sign");
                rt.drainServerCommands();
                check(callSync(server, adapter, 0, 49, 64, 1, true, 1, "Gate", out) == 1
                    && out[0] == WorldGenCodec.SET_SIGN_TEXT_APPLIED, "i1026: HOOK_CHUNK_GEN direct sign APPLIED");
                var genBe = (net.minecraft.world.level.block.entity.SignBlockEntity)
                    lcGen.getBlockEntity(genPos, LevelChunk.EntityCreationType.CHECK);
                check(genBe != null
                    && "Town".equals(genBe.getText(FRONT).getMessages(false).get(0).getString())
                    && "Gate".equals(genBe.getText(FRONT).getMessages(false).get(1).getString()),
                    "i1026: HOOK_CHUNK_GEN both lines written");
                check(ow.sendBlockUpdatedCalls.isEmpty() && ow.blockEntityChangedCalls.isEmpty(),
                    "i1026: HOOK_CHUNK_GEN skips sendBlockUpdated and setChanged");
                check(cache.blockChangedCalls.isEmpty(), "i1026: HOOK_CHUNK_GEN notify=false skips blockChanged");
                check(lcGen.unsavedCalls >= 2, "i1026: HOOK_CHUNK_GEN marks promoting chunk unsaved");

                notifyField.setBoolean(adapter, true);
                check(callSync(server, adapter, 0, 49, 64, 1, true, 2, "Open", out) == 1
                    && out[0] == WorldGenCodec.SET_SIGN_TEXT_APPLIED, "i1026: HOOK_CHUNK_GEN notify=true applied");
                check(cache.blockChangedCalls.contains(genPos), "i1026: HOOK_CHUNK_GEN notify=true calls blockChanged");
                check(ow.sendBlockUpdatedCalls.isEmpty(), "i1026: HOOK_CHUNK_GEN notify=true still skips sendBlockUpdated");
            } finally {
                activeStageTl.remove();
                targetField.set(adapter, null);
                notifyField.setBoolean(adapter, false);
                stoppingField.setBoolean(adapter, false);
                stoppedField.setBoolean(adapter, false);
                serverField.set(adapter, null);
                rt.shutdown();
                SetBiomeRuntime.deleteRecursive(tmp);
            }
        }
    }

    private static void testStructuresAtBytecodeInvariants() throws IOException {
        ClassModel scg = readClassModel("com/marrow/mc264/Mc264StagedChunkGen.class");
        boolean sawGetChunkNow = false;
        boolean sawUpdatingHolder = false;
        boolean sawGetChunkIfPresent = false;
        boolean sawStoppingGuard = false;
        boolean sawResolveStart = false;
        for (MethodModel mm : scg.methods()) {
            String mn = mm.methodName().stringValue();
            if (!mn.equals("syncStructuresAt")
                && !mn.equals("resolveStructureStartChunk")
                && !mn.equals("structureHasPieceAt")
                && !mn.equals("insertSortedStructureHit")) {
                continue;
            }
            var codeOpt = mm.code();
            if (codeOpt.isEmpty()) continue;
            for (CodeElement ce : codeOpt.get()) {
                if (ce instanceof InvokeInstruction inv) {
                    String owner = inv.owner().asInternalName();
                    String name = inv.name().stringValue();
                    check(!owner.startsWith("java/lang/reflect/"),
                        "i1097: no reflection in " + mn + " (" + owner + "." + name + ")");
                    check(!name.equals("getChunkAt")
                        && !name.equals("getChunkFuture")
                        && !name.equals("scheduleChunkGenerationTask")
                        && !name.equals("addTicket")
                        && !name.equals("startsForStructure")
                        && !name.equals("fillStartsForStructure")
                        && !name.equals("getAllStructuresAt")
                        && !name.equals("getStructureAt")
                        && !name.equals("getStructureWithPieceAt"),
                        "i1097: no blocking/loading chunk or StructureManager call in " + mn + " (" + owner + "." + name + ")");
                    if (name.equals("getChunk")) {
                        check(owner.equals("net/minecraft/server/level/WorldGenRegion"),
                            "i1097: getChunk only permitted on WorldGenRegion in " + mn + " (got " + owner + ")");
                    }
                    if (mn.equals("resolveStructureStartChunk")) {
                        if (name.equals("getChunkNow")) sawGetChunkNow = true;
                        if (name.equals("getUpdatingChunkIfPresent")) sawUpdatingHolder = true;
                        if (name.equals("getChunkIfPresent")) sawGetChunkIfPresent = true;
                    } else if (mn.equals("syncStructuresAt")) {
                        if (name.equals("isServerStoppingOrStopped")) sawStoppingGuard = true;
                        if (name.equals("resolveStructureStartChunk")) sawResolveStart = true;
                    }
                }
            }
        }
        check(sawGetChunkNow && sawUpdatingHolder && sawGetChunkIfPresent,
            "i1097: resolveStructureStartChunk uses getChunkNow + getUpdatingChunkIfPresent + getChunkIfPresent");
        check(sawStoppingGuard && sawResolveStart,
            "i1097: syncStructuresAt checks isServerStoppingOrStopped and delegates to resolveStructureStartChunk");
    }

    private static byte[] structuresAtReq(int dim, int x, int y, int z, int flags, int maxOut) {
        byte[] req = new byte[WorldGenCodec.STRUCTURES_AT_REQ_BYTES];
        PlayerOpsCodec.putLe32(req, 0, dim);
        PlayerOpsCodec.putLe32(req, 4, x);
        PlayerOpsCodec.putLe32(req, 8, y);
        PlayerOpsCodec.putLe32(req, 12, z);
        PlayerOpsCodec.putLe32(req, 16, flags);
        PlayerOpsCodec.putLe32(req, 20, maxOut);
        return req;
    }

    /** Isolated nested class exercising {@code SYNC_OP_STRUCTURES_AT} against real 26.4.1 structure classes. */
    private static final class StructuresAtRuntime {
        private static final class StubStructure extends net.minecraft.world.level.levelgen.structure.Structure {
            StubStructure() {
                super(null);
            }

            @Override
            public net.minecraft.world.level.levelgen.structure.BoundingBox adjustBoundingBox(
                net.minecraft.world.level.levelgen.structure.BoundingBox box
            ) {
                return box;
            }

            @Override
            protected java.util.Optional<GenerationStub> findGenerationPoint(GenerationContext ctx) {
                return java.util.Optional.empty();
            }

            @Override
            public net.minecraft.world.level.levelgen.structure.StructureType<?> type() {
                return null;
            }
        }

        private static final class StubPiece extends net.minecraft.world.level.levelgen.structure.StructurePiece {
            StubPiece(net.minecraft.world.level.levelgen.structure.BoundingBox box) {
                super(net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType.MINE_SHAFT_ROOM, 0, box);
            }

            @Override
            protected void addAdditionalSaveData(
                net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext ctx,
                net.minecraft.nbt.CompoundTag tag
            ) {}

            @Override
            public void postProcess(
                net.minecraft.world.level.WorldGenLevel level,
                net.minecraft.world.level.StructureManager sm,
                net.minecraft.world.level.chunk.ChunkGenerator gen,
                net.minecraft.util.RandomSource rng,
                net.minecraft.world.level.levelgen.structure.BoundingBox box,
                net.minecraft.world.level.ChunkPos pos,
                BlockPos center
            ) {}
        }

        private static final class StubChunkHolder extends net.minecraft.server.level.ChunkHolder {
            net.minecraft.world.level.chunk.ChunkAccess startsChunk;

            StubChunkHolder() {
                super(null, 0, null, null, null, null);
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkAccess getChunkIfPresent(
                net.minecraft.world.level.chunk.status.ChunkStatus status
            ) {
                if (status == net.minecraft.world.level.chunk.status.ChunkStatus.STRUCTURE_STARTS) {
                    return startsChunk;
                }
                return null;
            }

            @Override
            public java.util.concurrent.CompletableFuture<net.minecraft.server.level.ChunkResult<net.minecraft.world.level.chunk.ChunkAccess>>
            scheduleChunkGenerationTask(
                net.minecraft.world.level.chunk.status.ChunkStatus status,
                net.minecraft.server.level.ChunkMap map
            ) {
                throw new AssertionError("i1097: unexpected scheduleChunkGenerationTask(" + status + ")");
            }
        }

        private static final class StubChunkMap extends net.minecraft.server.level.ChunkMap {
            Map<Long, net.minecraft.server.level.ChunkHolder> holders;

            StubChunkMap() {
                super(null, null, null, null, null, null, null, null, null, null, 0, false);
            }

            @Override
            public net.minecraft.server.level.ChunkHolder getUpdatingChunkIfPresent(long packed) {
                return holders.get(packed);
            }
        }

        private static final class StubChunkCache extends net.minecraft.server.level.ServerChunkCache {
            Map<Long, LevelChunk> loaded;

            StubChunkCache() {
                super(null, null, null, null, null, null, 0, 0, false, null);
            }

            @Override
            public LevelChunk getChunkNow(int cx, int cz) {
                return loaded.get(net.minecraft.world.level.ChunkPos.pack(cx, cz));
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkAccess getChunk(
                int cx, int cz, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load
            ) {
                throw new AssertionError("i1097: unexpected synchronous getChunk(" + cx + ", " + cz + ", " + status + ", " + load + ")");
            }

            @Override
            public java.util.concurrent.CompletableFuture<net.minecraft.server.level.ChunkResult<net.minecraft.world.level.chunk.ChunkAccess>>
            getChunkFuture(int cx, int cz, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load) {
                throw new AssertionError("i1097: unexpected getChunkFuture(" + cx + ", " + cz + ")");
            }
        }

        private static final class StubServerLevel extends net.minecraft.server.level.ServerLevel {
            net.minecraft.server.MinecraftServer srv;
            StubChunkCache cache;
            net.minecraft.world.level.chunk.PalettedContainerFactory pcf;
            net.minecraft.core.RegistryAccess regAccess;
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimKey;

            StubServerLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override public net.minecraft.server.MinecraftServer getServer() { return srv; }
            @Override public net.minecraft.server.level.ServerChunkCache getChunkSource() { return cache; }
            @Override public net.minecraft.world.level.chunk.PalettedContainerFactory palettedContainerFactory() { return pcf; }
            @Override public net.minecraft.core.RegistryAccess registryAccess() { return regAccess; }
            @Override public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension() { return dimKey; }
            @Override public int getMinY() { return -64; }
            @Override public int getHeight() { return 384; }
            @Override public LevelChunk getChunkAt(BlockPos pos) {
                throw new AssertionError("i1097: unexpected getChunkAt(" + pos + ")");
            }
        }

        private static final class EmptyStubChunk extends LevelChunk {
            EmptyStubChunk(net.minecraft.world.level.Level lvl, net.minecraft.world.level.ChunkPos pos) {
                super(lvl, pos);
            }

            @Override public boolean isEmpty() { return true; }
        }

        private static net.minecraft.world.level.chunk.ProtoChunk newProto(
            StubServerLevel lvl,
            net.minecraft.world.level.chunk.PalettedContainerFactory pcf,
            int cx,
            int cz,
            net.minecraft.world.level.chunk.status.ChunkStatus status
        ) {
            var proto = new net.minecraft.world.level.chunk.ProtoChunk(
                new net.minecraft.world.level.ChunkPos(cx, cz),
                net.minecraft.world.level.chunk.UpgradeData.EMPTY,
                lvl,
                pcf,
                null);
            proto.setPersistedStatus(status);
            return proto;
        }

        private static LevelChunk newFullChunk(
            StubServerLevel lvl,
            net.minecraft.world.level.chunk.PalettedContainerFactory pcf,
            int cx,
            int cz
        ) {
            return new LevelChunk(lvl, newProto(lvl, pcf, cx, cz, net.minecraft.world.level.chunk.status.ChunkStatus.FULL), null);
        }

        private static net.minecraft.world.level.levelgen.structure.StructureStart makeStart(
            net.minecraft.world.level.levelgen.structure.Structure st,
            int cx,
            int cz,
            net.minecraft.world.level.levelgen.structure.BoundingBox... boxes
        ) {
            List<net.minecraft.world.level.levelgen.structure.StructurePiece> pieces = new ArrayList<>(boxes.length);
            for (var b : boxes) {
                pieces.add(new StubPiece(b));
            }
            return new net.minecraft.world.level.levelgen.structure.StructureStart(
                st,
                new net.minecraft.world.level.ChunkPos(cx, cz),
                0,
                new net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer(pieces));
        }

        private static int call(
            net.minecraft.server.MinecraftServer srv,
            Mc264Adapter ad,
            int dim, int x, int y, int z, boolean pieces, int maxOut,
            byte[] out, int outCap
        ) {
            byte[] req = structuresAtReq(dim, x, y, z, pieces ? WorldGenCodec.STRUCTURES_AT_FLAG_PIECES : 0, maxOut);
            return Mc264StagedChunkGen.handleSyncCall(
                srv, ad, WorldGenCodec.SYNC_OP_STRUCTURES_AT, req, req.length, out, outCap);
        }

        private static void checkEntry(
            byte[] out, int idx, long hash, int minX, int minY, int minZ, int maxX, int maxY, int maxZ, String label
        ) {
            int at = 4 + idx * WorldGenCodec.STRUCTURE_AT_BYTES;
            check(PlayerOpsCodec.le64(out, at) == hash, label + ": id_hash");
            check(PlayerOpsCodec.le32(out, at + 8) == minX, label + ": minX");
            check(PlayerOpsCodec.le32(out, at + 12) == minY, label + ": minY");
            check(PlayerOpsCodec.le32(out, at + 16) == minZ, label + ": minZ");
            check(PlayerOpsCodec.le32(out, at + 20) == maxX, label + ": maxX");
            check(PlayerOpsCodec.le32(out, at + 24) == maxY, label + ": maxY");
            check(PlayerOpsCodec.le32(out, at + 28) == maxZ, label + ": maxZ");
        }

        static void run() throws Exception {
            var worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            var biomeLookup = worldLookup.lookupOrThrow(net.minecraft.core.registries.Registries.BIOME);
            var biomeReg = new net.minecraft.core.MappedRegistry<net.minecraft.world.level.biome.Biome>(
                net.minecraft.core.registries.Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
            biomeReg.register(
                net.minecraft.world.level.biome.Biomes.PLAINS,
                biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS).value(),
                net.minecraft.core.RegistrationInfo.BUILT_IN);
            biomeReg.freeze();
            var pcf = net.minecraft.world.level.chunk.PalettedContainerFactory.create(biomeReg);

            // Pick two IDs spanning the signed 64-bit boundary so unsigned Xxh64 ordering is exercised.
            String loId = null;
            String hiId = null;
            for (int i = 0; i < 64 && (loId == null || hiId == null); i++) {
                String cand = "mymod:struct_" + i;
                long h = Xxh64.hash(cand);
                if (h >= 0L && loId == null) loId = cand;
                if (h < 0L && hiId == null) hiId = cand;
            }
            check(loId != null && hiId != null, "i1097: found positive and negative signed Xxh64 IDs");
            long loH = Xxh64.hash(loId);
            long hiH = Xxh64.hash(hiId);
            check(Long.compareUnsigned(loH, hiH) < 0 && loH > hiH, "i1097: unsigned order differs from signed");

            var structReg = new net.minecraft.core.MappedRegistry<net.minecraft.world.level.levelgen.structure.Structure>(
                net.minecraft.core.registries.Registries.STRUCTURE, com.mojang.serialization.Lifecycle.stable());
            var village = new StubStructure();
            var fortress = new StubStructure();
            var mineshaft = new StubStructure();
            var loStruct = new StubStructure();
            var hiStruct = new StubStructure();
            structReg.register(
                net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.STRUCTURE,
                    net.minecraft.resources.Identifier.fromNamespaceAndPath("minecraft", "village_plains")),
                village, net.minecraft.core.RegistrationInfo.BUILT_IN);
            structReg.register(
                net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.STRUCTURE,
                    net.minecraft.resources.Identifier.fromNamespaceAndPath("minecraft", "fortress")),
                fortress, net.minecraft.core.RegistrationInfo.BUILT_IN);
            structReg.register(
                net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.STRUCTURE,
                    net.minecraft.resources.Identifier.fromNamespaceAndPath("minecraft", "mineshaft")),
                mineshaft, net.minecraft.core.RegistrationInfo.BUILT_IN);
            structReg.register(
                net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.STRUCTURE,
                    net.minecraft.resources.Identifier.parse(loId)),
                loStruct, net.minecraft.core.RegistrationInfo.BUILT_IN);
            structReg.register(
                net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.STRUCTURE,
                    net.minecraft.resources.Identifier.parse(hiId)),
                hiStruct, net.minecraft.core.RegistrationInfo.BUILT_IN);
            structReg.freeze();

            long villageH = Xxh64.hash("minecraft:village_plains");
            long fortressH = Xxh64.hash("minecraft:fortress");
            long mineshaftH = Xxh64.hash("minecraft:mineshaft");

            var regAccess = new net.minecraft.core.RegistryAccess.ImmutableRegistryAccess(List.of(biomeReg, structReg));

            Path tmp = Files.createTempDirectory("marrow-mc264-i1097-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            Mc264Adapter adapter = new Mc264Adapter(rt);
            Field serverField = Mc264Adapter.class.getDeclaredField("server");
            serverField.setAccessible(true);
            Field stoppingField = Mc264Adapter.class.getDeclaredField("serverStopping");
            stoppingField.setAccessible(true);
            Field stoppedField = Mc264Adapter.class.getDeclaredField("serverStopped");
            stoppedField.setAccessible(true);
            Field targetField = Mc264Adapter.class.getDeclaredField("activeChunkGenTarget");
            targetField.setAccessible(true);
            Field chunkMapField = net.minecraft.server.level.ServerChunkCache.class.getDeclaredField("chunkMap");
            chunkMapField.setAccessible(true);
            Field threadField = net.minecraft.server.MinecraftServer.class.getDeclaredField("serverThread");
            threadField.setAccessible(true);
            Field levelsField = net.minecraft.server.MinecraftServer.class.getDeclaredField("levels");
            levelsField.setAccessible(true);
            Field activeStageField = Mc264StagedChunkGen.class.getDeclaredField("ACTIVE_STAGE");
            activeStageField.setAccessible(true);
            @SuppressWarnings("unchecked")
            ThreadLocal<Mc264StagedChunkGen.ActiveStage> activeStageTl =
                (ThreadLocal<Mc264StagedChunkGen.ActiveStage>) activeStageField.get(null);

            try {
                Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
                Field uf = unsafeCls.getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                Object unsafe = uf.get(null);
                Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

                var server = (net.minecraft.server.MinecraftServer)
                    alloc.invoke(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
                threadField.set(server, Thread.currentThread());

                StubChunkMap owMap = (StubChunkMap) alloc.invoke(unsafe, StubChunkMap.class);
                owMap.holders = new HashMap<>();
                StubChunkCache owCache = (StubChunkCache) alloc.invoke(unsafe, StubChunkCache.class);
                owCache.loaded = new HashMap<>();
                chunkMapField.set(owCache, owMap);
                StubServerLevel overworld = (StubServerLevel) alloc.invoke(unsafe, StubServerLevel.class);
                overworld.srv = server;
                overworld.cache = owCache;
                overworld.pcf = pcf;
                overworld.regAccess = regAccess;
                overworld.dimKey = net.minecraft.world.level.Level.OVERWORLD;

                Map<Object, Object> levels = new LinkedHashMap<>();
                levels.put(net.minecraft.world.level.Level.OVERWORLD, overworld);
                levelsField.set(server, levels);
                serverField.set(adapter, server);

                // Chunk (0, 0) holds a 2-piece village: [0..3, 60..65, 0..3] and [8..10, 60..65, 0..3].
                // Outer box is [0..10, 60..65, 0..3]; (5, 62, 1) is in the gap; (15, 62, 1) is outside in the same chunk.
                LevelChunk c00 = newFullChunk(overworld, pcf, 0, 0);
                var vStart = makeStart(village, 0, 0,
                    new net.minecraft.world.level.levelgen.structure.BoundingBox(0, 60, 0, 3, 65, 3),
                    new net.minecraft.world.level.levelgen.structure.BoundingBox(8, 60, 0, 10, 65, 3));
                c00.setStartForStructure(village, vStart);
                c00.addReferenceForStructure(village, net.minecraft.world.level.ChunkPos.pack(0, 0));
                // Also reference an unloaded neighbor (9, 9) and an EMPTY-only holder (8, 8) and a corrupt MIN_VALUE pos.
                c00.addReferenceForStructure(village, net.minecraft.world.level.ChunkPos.pack(9, 9));
                c00.addReferenceForStructure(village, net.minecraft.world.level.ChunkPos.pack(8, 8));
                c00.addReferenceForStructure(village, net.minecraft.world.level.ChunkPos.pack(Integer.MIN_VALUE, 0));
                StubChunkHolder emptyHolder = (StubChunkHolder) alloc.invoke(unsafe, StubChunkHolder.class);
                emptyHolder.startsChunk = null;
                owMap.holders.put(net.minecraft.world.level.ChunkPos.pack(8, 8), emptyHolder);

                // Neighbor (1, 0) is NOT FULL; it is only present at STRUCTURE_STARTS via ChunkHolder.
                var p10 = newProto(overworld, pcf, 1, 0,
                    net.minecraft.world.level.chunk.status.ChunkStatus.STRUCTURE_STARTS);
                var fStart = makeStart(fortress, 1, 0,
                    new net.minecraft.world.level.levelgen.structure.BoundingBox(2, 50, 0, 20, 70, 10));
                p10.setStartForStructure(fortress, fStart);
                StubChunkHolder startsHolder = (StubChunkHolder) alloc.invoke(unsafe, StubChunkHolder.class);
                startsHolder.startsChunk = p10;
                owMap.holders.put(net.minecraft.world.level.ChunkPos.pack(1, 0), startsHolder);
                c00.addReferenceForStructure(fortress, net.minecraft.world.level.ChunkPos.pack(1, 0));

                // Neighbor (-1, -1) is FULL and holds a negative-coord mineshaft + unsigned-sort/dedup test.
                LevelChunk cNeg = newFullChunk(overworld, pcf, -1, -1);
                var mStart = makeStart(mineshaft, -1, -1,
                    new net.minecraft.world.level.levelgen.structure.BoundingBox(-12, 10, -12, -4, 20, -4));
                cNeg.setStartForStructure(mineshaft, mStart);
                cNeg.addReferenceForStructure(mineshaft, net.minecraft.world.level.ChunkPos.pack(-1, -1));

                // Chunk (2, 0) and (2, 1) and (2, 2) test unsigned hash ordering, tie-break by min coords, and dedup.
                LevelChunk c20 = newFullChunk(overworld, pcf, 2, 0);
                LevelChunk c21 = newFullChunk(overworld, pcf, 2, 1);
                LevelChunk c22 = newFullChunk(overworld, pcf, 2, 2);
                var loBoxB = new net.minecraft.world.level.levelgen.structure.BoundingBox(32, 60, 0, 40, 70, 8);
                var loBoxA = new net.minecraft.world.level.levelgen.structure.BoundingBox(30, 60, 0, 40, 70, 8);
                var hiBox = new net.minecraft.world.level.levelgen.structure.BoundingBox(33, 60, 0, 40, 70, 8);
                c20.setStartForStructure(loStruct, makeStart(loStruct, 2, 0, loBoxB));
                c21.setStartForStructure(loStruct, makeStart(loStruct, 2, 1, loBoxA));
                // Duplicate box in c22 for loStruct should be deduplicated.
                c22.setStartForStructure(loStruct, makeStart(loStruct, 2, 2, loBoxA));
                c20.setStartForStructure(hiStruct, makeStart(hiStruct, 2, 0, hiBox));
                c20.addReferenceForStructure(hiStruct, net.minecraft.world.level.ChunkPos.pack(2, 0));
                c20.addReferenceForStructure(loStruct, net.minecraft.world.level.ChunkPos.pack(2, 0));
                c20.addReferenceForStructure(loStruct, net.minecraft.world.level.ChunkPos.pack(2, 1));
                c20.addReferenceForStructure(loStruct, net.minecraft.world.level.ChunkPos.pack(2, 2));

                owCache.loaded.put(c00.getPos().pack(), c00);
                owCache.loaded.put(cNeg.getPos().pack(), cNeg);
                owCache.loaded.put(c20.getPos().pack(), c20);
                owCache.loaded.put(c21.getPos().pack(), c21);
                owCache.loaded.put(c22.getPos().pack(), c22);
                owCache.loaded.put(net.minecraft.world.level.ChunkPos.pack(5, 5),
                    new EmptyStubChunk(overworld, new net.minecraft.world.level.ChunkPos(5, 5)));

                // Verify parity with vanilla StructureManager.structureHasPieceAt.
                var vanillaSm = new net.minecraft.world.level.StructureManager(null, null, null);
                check(vanillaSm.structureHasPieceAt(1, 62, 1, vStart)
                    == Mc264StagedChunkGen.structureHasPieceAt(vStart.getPieces(), 1, 62, 1),
                    "i1097: matches StructureManager.structureHasPieceAt (inside)");
                check(!vanillaSm.structureHasPieceAt(5, 62, 1, vStart)
                    && !Mc264StagedChunkGen.structureHasPieceAt(vStart.getPieces(), 5, 62, 1),
                    "i1097: matches StructureManager.structureHasPieceAt (gap)");

                byte[] out = new byte[4 + WorldGenCodec.STRUCTURES_AT_MAX * WorldGenCodec.STRUCTURE_AT_BYTES];

                // 1. Same chunk (0, 0), 15 blocks outside village & fortress -> 0.
                check(call(server, adapter, 0, 15, 62, 15, false, 16, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0,
                    "i1097: outside box in same chunk returns 0");

                // 2. Inclusive corner (0, 60, 0): inside village piece 1, outside fortress (minX=2).
                check(call(server, adapter, 0, 0, 60, 0, true, 16, out, out.length) == 36
                    && PlayerOpsCodec.le32(out, 0) == 1,
                    "i1097: inclusive corner hits village with pieces=true");
                checkEntry(out, 0, villageH, 0, 60, 0, 10, 65, 3, "i1097: village corner");

                // 3. Gap (5, 62, 1): inside village outer box AND fortress (STRUCTURE_STARTS neighbor).
                //    pieces=false -> both (sorted unsigned); pieces=true -> fortress only!
                check(call(server, adapter, 0, 5, 62, 1, false, 16, out, out.length) == 68
                    && PlayerOpsCodec.le32(out, 0) == 2,
                    "i1097: gap with pieces=false returns village + STRUCTURE_STARTS fortress");
                long firstH = Long.compareUnsigned(villageH, fortressH) < 0 ? villageH : fortressH;
                long secondH = firstH == villageH ? fortressH : villageH;
                check(PlayerOpsCodec.le64(out, 4) == firstH && PlayerOpsCodec.le64(out, 36) == secondH,
                    "i1097: village and fortress sorted unsigned");
                check(call(server, adapter, 0, 5, 62, 1, true, 16, out, out.length) == 36
                    && PlayerOpsCodec.le32(out, 0) == 1,
                    "i1097: gap with pieces=true excludes village and keeps fortress");
                checkEntry(out, 0, fortressH, 2, 50, 0, 20, 70, 10, "i1097: fortress from STRUCTURE_STARTS holder");

                // 4. Negative coordinates: inside (-12, 10, -12) and 1 block outside (-13, 10, -12).
                check(call(server, adapter, 0, -12, 10, -12, true, 16, out, out.length) == 36
                    && PlayerOpsCodec.le32(out, 0) == 1,
                    "i1097: negative coords inclusive hit");
                checkEntry(out, 0, mineshaftH, -12, 10, -12, -4, 20, -4, "i1097: mineshaft");
                check(call(server, adapter, 0, -13, 10, -12, false, 16, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0,
                    "i1097: negative coords 1 block outside misses");

                // 5. Unsigned hash sort, min-coord tie-break, dedup, and truncation (reqMax, outCap, 0xFFFFFFFF).
                check(call(server, adapter, 0, 35, 65, 4, false, -1, out, out.length) == 4 + 3 * 32
                    && PlayerOpsCodec.le32(out, 0) == 3,
                    "i1097: unsigned reqMax=0xFFFFFFFF clamps to max and deduplicates 4 -> 3");
                checkEntry(out, 0, loH, 30, 60, 0, 40, 70, 8, "i1097: sort[0] loBoxA");
                checkEntry(out, 1, loH, 32, 60, 0, 40, 70, 8, "i1097: sort[1] loBoxB");
                checkEntry(out, 2, hiH, 33, 60, 0, 40, 70, 8, "i1097: sort[2] hiBox");

                check(call(server, adapter, 0, 35, 65, 4, false, 2, out, out.length) == 4 + 2 * 32
                    && PlayerOpsCodec.le32(out, 0) == 2,
                    "i1097: reqMax=2 keeps lexicographically smallest 2");
                checkEntry(out, 0, loH, 30, 60, 0, 40, 70, 8, "i1097: trunc[0]");
                checkEntry(out, 1, loH, 32, 60, 0, 40, 70, 8, "i1097: trunc[1]");

                check(call(server, adapter, 0, 35, 65, 4, false, 16, out, 40) == 36
                    && PlayerOpsCodec.le32(out, 0) == 1,
                    "i1097: outCap=40 fits 1 entry");
                check(call(server, adapter, 0, 35, 65, 4, false, 0, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0,
                    "i1097: reqMax=0 returns 0");

                // 6. Unloaded query chunk, empty chunk, unknown dim, out-of-range x/z.
                check(call(server, adapter, 0, 1000, 64, 1000, false, 16, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0, "i1097: unloaded chunk returns 0");
                check(call(server, adapter, 0, 80, 64, 80, false, 16, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0, "i1097: empty chunk returns 0");
                check(call(server, adapter, 99, 0, 60, 0, false, 16, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0, "i1097: unknown dim returns 0");
                check(call(server, adapter, 0, Integer.MAX_VALUE, 60, 0, false, 16, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0, "i1097: invalid chunk coord returns 0");

                // 7. Guards: null server, off-thread, stopping, stopped.
                check(call(null, adapter, 0, 0, 60, 0, false, 16, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0, "i1097: null server returns 0");
                threadField.set(server, new Thread("i1097-other"));
                check(call(server, adapter, 0, 0, 60, 0, false, 16, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0, "i1097: off-thread returns 0");

                // 8. ACTIVE_STAGE (HOOK_CHUNK_DECORATE) on a worker thread reads center chunk without touching ServerChunkCache.
                var stageProto = newProto(overworld, pcf, 4, 4,
                    net.minecraft.world.level.chunk.status.ChunkStatus.STRUCTURE_REFERENCES);
                stageProto.setStartForStructure(village, makeStart(village, 4, 4,
                    new net.minecraft.world.level.levelgen.structure.BoundingBox(64, 60, 64, 70, 70, 70)));
                stageProto.addReferenceForStructure(village, net.minecraft.world.level.ChunkPos.pack(4, 4));
                stageProto.addReferenceForStructure(fortress, net.minecraft.world.level.ChunkPos.pack(9, 9));
                activeStageTl.set(new Mc264StagedChunkGen.ActiveStage(
                    overworld, 0, null, stageProto, WorldGenCodec.CHUNK_STAGE_RAW_GEN));
                try {
                    check(call(server, adapter, 0, 66, 65, 66, true, 16, out, out.length) == 36
                        && PlayerOpsCodec.le32(out, 0) == 1,
                        "i1097: ACTIVE_STAGE worker reads center chunk without touching ServerChunkCache");
                    checkEntry(out, 0, villageH, 64, 60, 64, 70, 70, 70, "i1097: staged village");
                    check(call(server, adapter, -1, 66, 65, 66, false, 16, out, out.length) == 4
                        && PlayerOpsCodec.le32(out, 0) == 0,
                        "i1097: ACTIVE_STAGE rejects other dimension");
                    // Chunk below STRUCTURE_REFERENCES fails closed.
                    stageProto.setPersistedStatus(net.minecraft.world.level.chunk.status.ChunkStatus.STRUCTURE_STARTS);
                    check(call(server, adapter, 0, 66, 65, 66, false, 16, out, out.length) == 4
                        && PlayerOpsCodec.le32(out, 0) == 0,
                        "i1097: query chunk below STRUCTURE_REFERENCES returns 0");
                } finally {
                    activeStageTl.remove();
                }

                threadField.set(server, Thread.currentThread());
                // 9. HOOK_CHUNK_GEN activeChunkGenTarget (not yet in getChunkNow).
                LevelChunk genChunk = newFullChunk(overworld, pcf, 6, 6);
                genChunk.setStartForStructure(village, makeStart(village, 6, 6,
                    new net.minecraft.world.level.levelgen.structure.BoundingBox(96, 60, 96, 100, 65, 100)));
                genChunk.addReferenceForStructure(village, net.minecraft.world.level.ChunkPos.pack(6, 6));
                targetField.set(adapter, genChunk);
                check(call(server, adapter, 0, 98, 62, 98, false, 16, out, out.length) == 36
                    && PlayerOpsCodec.le32(out, 0) == 1,
                    "i1097: activeChunkGenTarget readable during HOOK_CHUNK_GEN");
                targetField.set(adapter, null);

                stoppingField.setBoolean(adapter, true);
                check(call(server, adapter, 0, 0, 60, 0, false, 16, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0, "i1097: serverStopping returns 0");
                stoppingField.setBoolean(adapter, false);
                stoppedField.setBoolean(adapter, true);
                check(call(server, adapter, 0, 0, 60, 0, false, 16, out, out.length) == 4
                    && PlayerOpsCodec.le32(out, 0) == 0, "i1097: serverStopped returns 0");
                stoppedField.setBoolean(adapter, false);
            } finally {
                activeStageTl.remove();
                targetField.set(adapter, null);
                stoppingField.setBoolean(adapter, false);
                stoppedField.setBoolean(adapter, false);
                serverField.set(adapter, null);
                rt.shutdown();
                SetBiomeRuntime.deleteRecursive(tmp);
            }
        }
    }

    private static void testDetailFeaturesBytecodeInvariants() throws IOException {
        java.util.Set<String> forbidden = java.util.Set.of(
            "net/minecraft/world/level/chunk/storage/SerializableChunkData.read",
            "net/minecraft/world/level/chunk/storage/SimpleRegionStorage.write",
            "net/minecraft/world/level/chunk/storage/SimpleRegionStorage.isOldChunkAround",
            "net/minecraft/server/level/ChunkMap.write",
            "net/minecraft/server/level/ChunkMap.isOldChunkAround",
            "net/minecraft/server/level/ServerLevel.updatePOIOnBlockStateChange",
            "net/minecraft/server/level/ServerLevel.onStructureStartsAvailable",
            "net/minecraft/server/level/ServerLevel.addFreshEntity",
            "net/minecraft/server/level/ServerLevel.setBlock",
            "net/minecraft/server/level/WorldGenRegion.setBlock",
            "net/minecraft/server/level/WorldGenRegion.addFreshEntity",
            "net/minecraft/world/level/chunk/status/ChunkStatusTasks.generateStructureStarts",
            "net/minecraft/world/level/chunk/status/ChunkStatusTasks.generateFeatures",
            "net/minecraft/world/level/levelgen/structure/StructureCheck.incrementReference",
            "net/minecraft/world/level/levelgen/structure/StructureCheck.checkStart"
        );
        for (String res : new String[] {
            "com/marrow/mc264/Mc264WorldQuery.class",
            "com/marrow/mc264/Mc264WorldQuery$IsolatedWorldGenRegion.class",
            "com/marrow/mc264/Mc264WorldQuery$IsolatedStructureManager.class",
            "com/marrow/mc264/Mc264WorldQuery$IsolatedChunkSource.class",
            "com/marrow/mc264/Mc264WorldQuery$IsolatedChunkHolder.class"
        }) {
            ClassModel cm = readClassModel(res);
            for (MethodModel mm : cm.methods()) {
                var codeOpt = mm.code();
                if (codeOpt.isEmpty()) continue;
                for (CodeElement ce : codeOpt.get()) {
                    if (ce instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String sig = owner + "." + inv.name().stringValue();
                        check(!owner.startsWith("net/minecraft/client/"),
                            "i462: " + res + " must not reference client class " + owner);
                        check(!owner.startsWith("java/lang/reflect/"),
                            "i462: " + res + " must not use reflection: " + sig);
                        check(!forbidden.contains(sig),
                            "i462: " + res + " must never call " + sig);
                    }
                }
            }
        }
        ClassModel wgrCm = readClassModel("com/marrow/mc264/Mc264WorldQuery$IsolatedWorldGenRegion.class");
        java.util.Set<String> wgrMethods = new java.util.HashSet<>();
        for (MethodModel mm : wgrCm.methods()) wgrMethods.add(mm.methodName().stringValue());
        for (String req : new String[] {
            "setBlock", "ensureCanWrite", "setCurrentlyGenerating",
            "addFreshEntity", "addFreshEntityWithPassengers",
            "getBlockTicks", "getFluidTicks", "isOldChunkAround",
            "getLightEngine", "getChunkSource", "getCurrentDifficultyAt",
            "getUncachedBiome", "updateNeighborsAt"
        }) {
            check(wgrMethods.contains(req), "i462: IsolatedWorldGenRegion overrides " + req);
        }
        ClassModel smCm = readClassModel("com/marrow/mc264/Mc264WorldQuery$IsolatedStructureManager.class");
        java.util.Set<String> smMethods = new java.util.HashSet<>();
        for (MethodModel mm : smCm.methods()) smMethods.add(mm.methodName().stringValue());
        for (String req : new String[] {
            "forWorldGenRegion", "startsForStructure", "fillStartsForStructure",
            "getAllStructuresAt", "checkStructurePresence", "addReference"
        }) {
            check(smMethods.contains(req), "i462: IsolatedStructureManager overrides " + req);
        }
        check(!Mc264WorldQuery.isInPreviewDecoration(), "i462: isInPreviewDecoration false outside preview");
        check(!Mc264WorldQuery.markSkippedCustomFeature(null), "i462: markSkippedCustomFeature(null) false");
    }

    private static final class DetailFeaturesRuntime {
        private static final class RecordingChunkMap extends net.minecraft.server.level.ChunkMap {
            java.util.concurrent.atomic.AtomicInteger writes;
            java.util.concurrent.atomic.AtomicInteger oldChunkCalls;

            RecordingChunkMap() {
                super(null, null, null, null, null, null, null, null, null, null, 0, false);
            }

            @Override
            public boolean isOldChunkAround(net.minecraft.world.level.ChunkPos pos, int radius) {
                oldChunkCalls.incrementAndGet();
                return false;
            }

            @Override
            public java.util.concurrent.CompletableFuture<Void> write(
                net.minecraft.world.level.ChunkPos pos, net.minecraft.nbt.CompoundTag tag
            ) {
                writes.incrementAndGet();
                return java.util.concurrent.CompletableFuture.completedFuture(null);
            }

            @Override
            public java.util.concurrent.CompletableFuture<Void> write(
                net.minecraft.world.level.ChunkPos pos,
                java.util.function.Supplier<net.minecraft.nbt.CompoundTag> tag
            ) {
                writes.incrementAndGet();
                return java.util.concurrent.CompletableFuture.completedFuture(null);
            }
        }

        private static final class RecordingChunkCache extends net.minecraft.server.level.ServerChunkCache {
            volatile net.minecraft.world.level.chunk.ChunkGenerator generator;
            volatile net.minecraft.world.level.levelgen.RandomState randomState;
            volatile net.minecraft.world.level.chunk.ChunkGeneratorStructureState structureState;
            java.util.concurrent.atomic.AtomicInteger blockingGetChunk;
            java.util.concurrent.atomic.AtomicInteger getChunkNowCalls;

            RecordingChunkCache() {
                super(null, null, null, null, null, null, 0, 0, false, null);
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkGenerator getGenerator() {
                return generator;
            }

            @Override
            public net.minecraft.world.level.levelgen.RandomState randomState() {
                return randomState;
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkGeneratorStructureState getGeneratorState() {
                return structureState;
            }

            @Override
            public LevelChunk getChunkNow(int cx, int cz) {
                getChunkNowCalls.incrementAndGet();
                return null;
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkAccess getChunk(
                int cx, int cz, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load
            ) {
                blockingGetChunk.incrementAndGet();
                throw new AssertionError("i462: unexpected live getChunk(" + cx + ", " + cz + ")");
            }
        }

        private static final class RecordingServerLevel extends net.minecraft.server.level.ServerLevel {
            net.minecraft.server.MinecraftServer srv;
            RecordingChunkCache cache;
            net.minecraft.world.level.chunk.PalettedContainerFactory pcf;
            net.minecraft.core.RegistryAccess regAccess;
            net.minecraft.world.level.dimension.DimensionType dimType;
            net.minecraft.world.level.storage.LevelData data;
            long seed;
            java.util.concurrent.atomic.AtomicInteger poiUpdates;
            java.util.concurrent.atomic.AtomicInteger structStartsAvail;
            java.util.concurrent.atomic.AtomicInteger liveSetBlock;
            java.util.concurrent.atomic.AtomicInteger liveAddEntity;
            java.util.concurrent.atomic.AtomicInteger liveLightEngine;
            java.util.concurrent.atomic.AtomicInteger liveMoonBrightness;
            java.util.concurrent.atomic.AtomicInteger liveClockTime;
            java.util.concurrent.atomic.AtomicInteger liveUncachedBiome;
            java.util.concurrent.atomic.AtomicInteger liveStructureManager;

            RecordingServerLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override public net.minecraft.server.MinecraftServer getServer() { return srv; }
            @Override public net.minecraft.server.level.ServerChunkCache getChunkSource() { return cache; }
            @Override public net.minecraft.world.level.chunk.PalettedContainerFactory palettedContainerFactory() { return pcf; }
            @Override public net.minecraft.core.RegistryAccess registryAccess() { return regAccess; }
            @Override public net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension() {
                return net.minecraft.world.level.Level.OVERWORLD;
            }
            @Override public net.minecraft.world.level.dimension.DimensionType dimensionType() { return dimType; }
            @Override public net.minecraft.world.level.storage.LevelData getLevelData() { return data; }
            @Override public long getSeed() { return seed; }
            @Override public int getMinY() { return -64; }
            @Override public int getHeight() { return 384; }
            @Override public int getSeaLevel() { return 63; }
            @Override public net.minecraft.world.flag.FeatureFlagSet enabledFeatures() {
                return net.minecraft.world.flag.FeatureFlags.VANILLA_SET;
            }
            @Override public net.minecraft.world.level.border.WorldBorder getWorldBorder() {
                return new net.minecraft.world.level.border.WorldBorder();
            }
            @Override public net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager getStructureTemplateManager() {
                return null;
            }
            @Override public void updatePOIOnBlockStateChange(
                BlockPos pos,
                net.minecraft.world.level.block.state.BlockState oldState,
                net.minecraft.world.level.block.state.BlockState newState
            ) {
                poiUpdates.incrementAndGet();
            }
            @Override public void onStructureStartsAvailable(net.minecraft.world.level.chunk.ChunkAccess chunk) {
                structStartsAvail.incrementAndGet();
            }
            @Override public boolean setBlock(
                BlockPos pos, net.minecraft.world.level.block.state.BlockState state, int flags, int rec
            ) {
                liveSetBlock.incrementAndGet();
                return false;
            }
            @Override public boolean addFreshEntity(net.minecraft.world.entity.Entity entity) {
                liveAddEntity.incrementAndGet();
                return false;
            }
            @Override public net.minecraft.world.level.lighting.LevelLightEngine getLightEngine() {
                liveLightEngine.incrementAndGet();
                return net.minecraft.world.level.lighting.LevelLightEngine.EMPTY;
            }
            @Override public float getMoonBrightness(BlockPos pos) {
                liveMoonBrightness.incrementAndGet();
                return 0.0f;
            }
            @Override public long getOverworldClockTime() {
                liveClockTime.incrementAndGet();
                return 0L;
            }
            @Override public net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> getUncachedBiome(int x, int y, int z) {
                liveUncachedBiome.incrementAndGet();
                return null;
            }
            @Override public net.minecraft.world.level.StructureManager structureManager() {
                liveStructureManager.incrementAndGet();
                throw new AssertionError("i462: DETAIL_FEATURES must not touch live ServerLevel.structureManager()");
            }
        }

        private static final class MarkerPiece extends net.minecraft.world.level.levelgen.structure.StructurePiece {
            private final BlockPos marker;

            MarkerPiece(net.minecraft.world.level.levelgen.structure.BoundingBox box, BlockPos marker) {
                super(net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType.MINE_SHAFT_ROOM, 0, box);
                this.marker = marker;
            }

            @Override
            protected void addAdditionalSaveData(
                net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext ctx,
                net.minecraft.nbt.CompoundTag tag
            ) {}

            @Override
            public void postProcess(
                net.minecraft.world.level.WorldGenLevel level,
                net.minecraft.world.level.StructureManager sm,
                net.minecraft.world.level.chunk.ChunkGenerator gen,
                net.minecraft.util.RandomSource rng,
                net.minecraft.world.level.levelgen.structure.BoundingBox box,
                net.minecraft.world.level.ChunkPos pos,
                BlockPos center
            ) {
                if (box.isInside(marker)) {
                    level.setBlock(marker, Blocks.GOLD_BLOCK.defaultBlockState(), 2);
                    level.setBlock(marker.above(), Blocks.BELL.defaultBlockState(), 2);
                }
            }
        }

        private static final class MarkerStructure extends net.minecraft.world.level.levelgen.structure.Structure {
            private final int startCx;
            private final int startCz;
            private final BlockPos marker;

            MarkerStructure(
                net.minecraft.core.HolderSet<net.minecraft.world.level.biome.Biome> biomes,
                int startCx,
                int startCz,
                BlockPos marker
            ) {
                super(new StructureSettings(
                    biomes,
                    Map.of(),
                    net.minecraft.world.level.levelgen.GenerationStep.Decoration.SURFACE_STRUCTURES,
                    net.minecraft.world.level.levelgen.structure.TerrainAdjustment.NONE
                ));
                this.startCx = startCx;
                this.startCz = startCz;
                this.marker = marker;
            }

            @Override
            protected java.util.Optional<GenerationStub> findGenerationPoint(GenerationContext ctx) {
                if (ctx.chunkPos().x() != startCx || ctx.chunkPos().z() != startCz) {
                    return java.util.Optional.empty();
                }
                int sx = startCx << 4;
                int sz = startCz << 4;
                var box = new net.minecraft.world.level.levelgen.structure.BoundingBox(
                    Math.min(sx, marker.getX()), -60, Math.min(sz, marker.getZ()),
                    Math.max(sx + 15, marker.getX()), -40, Math.max(sz + 15, marker.getZ())
                );
                return java.util.Optional.of(new GenerationStub(
                    new BlockPos(sx, -59, sz),
                    builder -> builder.addPiece(new MarkerPiece(box, marker))
                ));
            }

            @Override
            public net.minecraft.world.level.levelgen.structure.StructureType<?> type() {
                return null;
            }
        }

        private static final class ProbeGenerator extends net.minecraft.world.level.levelgen.FlatLevelSource {
            final int mode; // 0=isolation probe, 1=cancel, 2=timeout, 3=throw
            final java.util.concurrent.atomic.AtomicBoolean cancelFlag;
            boolean sawInPreview;
            boolean sawDetachedChest;
            boolean neighborWriteOk;
            boolean outerWriteRejected;
            boolean belowMinRejected;
            boolean entityDropped;
            boolean oldChunkFalse;
            boolean emptyLight;
            boolean isolatedCsOk;
            boolean diffOk;
            boolean uncachedOk;
            boolean smSafe;
            boolean customFeatSkipped;

            ProbeGenerator(
                net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings settings,
                int mode,
                java.util.concurrent.atomic.AtomicBoolean cancelFlag
            ) {
                super(settings);
                this.mode = mode;
                this.cancelFlag = cancelFlag;
            }

            @Override
            public void applyBiomeDecoration(
                net.minecraft.world.level.WorldGenLevel wgl,
                net.minecraft.world.level.chunk.ChunkAccess chunk,
                net.minecraft.world.level.StructureManager sm
            ) {
                sawInPreview = Mc264WorldQuery.isInPreviewDecoration();
                if (mode == 1) {
                    cancelFlag.set(true);
                    wgl.setCurrentlyGenerating(() -> "probe:cancel");
                    return;
                }
                if (mode == 2) {
                    try {
                        Thread.sleep(70L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    wgl.setCurrentlyGenerating(() -> "probe:timeout");
                    return;
                }
                if (mode == 3) {
                    throw new IllegalStateException("probe boom");
                }
                int bx = chunk.getPos().getMinBlockX();
                int bz = chunk.getPos().getMinBlockZ();
                wgl.setCurrentlyGenerating(() -> "probe:isolation");
                // POI blocks (must NOT invoke ServerLevel.updatePOIOnBlockStateChange).
                wgl.setBlock(new BlockPos(bx + 1, -59, bz + 1), Blocks.BEEHIVE.defaultBlockState(), 2);
                wgl.setBlock(new BlockPos(bx + 2, -59, bz + 1), Blocks.BELL.defaultBlockState(), 2);
                wgl.setBlock(new BlockPos(bx + 3, -59, bz + 1), Blocks.COMPOSTER.defaultBlockState(), 2);
                // BlockEntity stays detached (level == null) inside throwaway ProtoChunk.
                BlockPos chestPos = new BlockPos(bx + 4, -59, bz + 1);
                wgl.setBlock(chestPos, Blocks.CHEST.defaultBlockState(), 2);
                BlockEntity be = wgl.getBlockEntity(chestPos);
                sawDetachedChest = (be instanceof ChestBlockEntity) && be.getLevel() == null;
                // Write-zone and build-height enforcement.
                neighborWriteOk = wgl.setBlock(new BlockPos(bx + 18, -59, bz + 1), Blocks.OAK_LEAVES.defaultBlockState(), 2);
                outerWriteRejected = !wgl.setBlock(new BlockPos(bx + 40, -59, bz + 1), Blocks.STONE.defaultBlockState(), 2);
                belowMinRejected = !wgl.setBlock(new BlockPos(bx + 1, -100, bz + 1), Blocks.STONE.defaultBlockState(), 2);
                // Entities and ticks are dropped.
                entityDropped = !wgl.addFreshEntity(null);
                wgl.addFreshEntityWithPassengers(null);
                wgl.scheduleTick(new BlockPos(bx + 1, -59, bz + 2), Blocks.SAND, 1);
                wgl.scheduleTick(new BlockPos(bx + 1, -59, bz + 3), net.minecraft.world.level.material.Fluids.WATER, 1);
                // Old-chunk, light engine, chunk source, difficulty, uncached biome, structure manager.
                oldChunkFalse = !((net.minecraft.server.level.WorldGenRegion) wgl).isOldChunkAround(chunk.getPos(), 2);
                emptyLight = wgl.getLightEngine() == net.minecraft.world.level.lighting.LevelLightEngine.EMPTY;
                var cs = wgl.getChunkSource();
                isolatedCsOk = cs.getChunk(chunk.getPos().x() + 99, chunk.getPos().z(),
                    net.minecraft.world.level.chunk.status.ChunkStatus.EMPTY, true) == null
                    && cs.getChunkNow(chunk.getPos().x(), chunk.getPos().z()) == null
                    && !cs.updateChunkForced(chunk.getPos(), true)
                    && cs.getLightEngine() == net.minecraft.world.level.lighting.LevelLightEngine.EMPTY;
                diffOk = wgl.getCurrentDifficultyAt(chestPos).getDifficulty() == net.minecraft.world.Difficulty.HARD;
                uncachedOk = wgl.getUncachedBiome(bx, -59, bz) != null;
                sm.addReference(null);
                smSafe = sm.checkStructurePresence(chunk.getPos(), null, null, false)
                    == net.minecraft.world.level.levelgen.structure.StructureCheckResult.CHUNK_LOAD_NEEDED;
                // Custom native marrow:feature is skipped and marks partial/unpreviewed.
                var mf = new Mc264CustomFeatures.MarrowFeature(
                    net.minecraft.resources.Identifier.fromNamespaceAndPath("demo", "probe"), 0, "");
                customFeatSkipped = !mf.place(wgl, this, wgl.getRandom(), chestPos);
                wgl.setCurrentlyGenerating(null);
            }
        }

        private static byte[] popResp(com.marrow.hostcore.DualSpscRing ring) {
            int len = ring.peekLength();
            if (len < 0) return null;
            byte[] buf = new byte[len];
            int got = ring.tryPop(buf);
            return got == len ? buf : null;
        }

        private static <T> net.minecraft.core.MappedRegistry<T> copyRegistry(
            net.minecraft.core.HolderLookup.Provider provider,
            net.minecraft.resources.ResourceKey<? extends net.minecraft.core.Registry<T>> key
        ) {
            var reg = new net.minecraft.core.MappedRegistry<T>(key, com.mojang.serialization.Lifecycle.stable());
            provider.lookupOrThrow(key).listElements().forEach(ref ->
                reg.register(ref.key(), ref.value(), net.minecraft.core.RegistrationInfo.BUILT_IN));
            reg.freeze();
            return reg;
        }

        static void run() throws Exception {
            var featStatus = net.minecraft.world.level.chunk.status.ChunkStatus.FEATURES;
            var featStep = net.minecraft.world.level.chunk.status.ChunkPyramid.GENERATION_PYRAMID.getStepTo(featStatus);
            check(featStatus.getIndex() == 6, "i462: 26.4.1 ChunkStatus.FEATURES index == 6");
            check(featStep.directDependencies().getRadius() == 8, "i462: FEATURES halo radius == 8");
            check(featStep.directDependencies().getRadiusOf(
                net.minecraft.world.level.chunk.status.ChunkStatus.TERRAIN) == 1,
                "i462: FEATURES TERRAIN radius == 1");
            check(featStep.blockStateWriteRadius() == 1, "i462: FEATURES blockStateWriteRadius == 1");

            // Bind real vanilla SERVER_DATA tags (e.g. #minecraft:supports_vegetation, #minecraft:replaceable_by_trees)
            // so real vanilla TreeFeature and vegetation features place normally in the scratch region.
            var staticAccess = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(
                net.minecraft.core.registries.BuiltInRegistries.REGISTRY);
            try (var rm = new net.minecraft.server.packs.resources.MultiPackResourceManager(
                net.minecraft.server.packs.PackType.SERVER_DATA,
                List.of(net.minecraft.server.packs.repository.ServerPacksSource.createVanillaPackSource().fullResources()))) {
                for (var pt : net.minecraft.tags.TagLoader.loadTagsForExistingRegistries(rm, staticAccess)) {
                    pt.apply();
                }
            }

            var worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            var biomeReg = copyRegistry(worldLookup, net.minecraft.core.registries.Registries.BIOME);
            var placedReg = copyRegistry(worldLookup, net.minecraft.core.registries.Registries.PLACED_FEATURE);
            var dimTypeReg = copyRegistry(worldLookup, net.minecraft.core.registries.Registries.DIMENSION_TYPE);
            var noiseLookup = worldLookup.lookupOrThrow(net.minecraft.core.registries.Registries.NOISE);
            var forest = biomeReg.getOrThrow(net.minecraft.world.level.biome.Biomes.FOREST);
            var plains = biomeReg.getOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS);

            // Structure registry containing a cross-chunk MarkerStructure starting at (3, 0) and placing into (0, 0).
            BlockPos markerPos = new BlockPos(4, -55, 4);
            var structReg = new net.minecraft.core.MappedRegistry<net.minecraft.world.level.levelgen.structure.Structure>(
                net.minecraft.core.registries.Registries.STRUCTURE, com.mojang.serialization.Lifecycle.stable());
            var markerKey = net.minecraft.resources.ResourceKey.create(
                net.minecraft.core.registries.Registries.STRUCTURE,
                net.minecraft.resources.Identifier.fromNamespaceAndPath("demo", "marker"));
            var markerHolder = structReg.register(
                markerKey,
                new MarkerStructure(net.minecraft.core.HolderSet.direct(plains, forest), 3, 0, markerPos),
                net.minecraft.core.RegistrationInfo.BUILT_IN);
            structReg.freeze();

            var setReg = new net.minecraft.core.MappedRegistry<net.minecraft.world.level.levelgen.structure.StructureSet>(
                net.minecraft.core.registries.Registries.STRUCTURE_SET, com.mojang.serialization.Lifecycle.stable());
            var setKey = net.minecraft.resources.ResourceKey.create(
                net.minecraft.core.registries.Registries.STRUCTURE_SET,
                net.minecraft.resources.Identifier.fromNamespaceAndPath("demo", "marker_set"));
            var markerSetHolder = setReg.register(
                setKey,
                new net.minecraft.world.level.levelgen.structure.StructureSet(
                    markerHolder,
                    new net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement(
                        1, 0, net.minecraft.world.level.levelgen.structure.placement.RandomSpreadType.LINEAR, 12345)),
                net.minecraft.core.RegistrationInfo.BUILT_IN);
            setReg.freeze();

            var regAccess = new net.minecraft.core.RegistryAccess.ImmutableRegistryAccess(
                List.of(biomeReg, placedReg, dimTypeReg, structReg, setReg));
            var pcf = net.minecraft.world.level.chunk.PalettedContainerFactory.create(biomeReg);
            var owDimTypeHolder = dimTypeReg.getOrThrow(net.minecraft.world.level.dimension.BuiltinDimensionTypes.OVERWORLD);
            var owDimType = owDimTypeHolder.value();

            var levelData = new net.minecraft.world.level.storage.LevelData() {
                @Override public RespawnData getRespawnData() { return RespawnData.DEFAULT; }
                @Override public long getGameTime() { return 0L; }
                @Override public boolean isHardcore() { return false; }
                @Override public net.minecraft.world.Difficulty getDifficulty() { return net.minecraft.world.Difficulty.HARD; }
                @Override public boolean isDifficultyLocked() { return false; }
            };

            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            Field uf = unsafeCls.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

            var server = (net.minecraft.server.MinecraftServer)
                alloc.invoke(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
            Field levelsField = net.minecraft.server.MinecraftServer.class.getDeclaredField("levels");
            levelsField.setAccessible(true);
            Field wgsField = net.minecraft.server.MinecraftServer.class.getDeclaredField("worldGenSettings");
            wgsField.setAccessible(true);
            Field chunkMapField = net.minecraft.server.level.ServerChunkCache.class.getDeclaredField("chunkMap");
            chunkMapField.setAccessible(true);

            RecordingChunkMap recMap = (RecordingChunkMap) alloc.invoke(unsafe, RecordingChunkMap.class);
            recMap.writes = new java.util.concurrent.atomic.AtomicInteger();
            recMap.oldChunkCalls = new java.util.concurrent.atomic.AtomicInteger();

            RecordingChunkCache recCache = (RecordingChunkCache) alloc.invoke(unsafe, RecordingChunkCache.class);
            recCache.blockingGetChunk = new java.util.concurrent.atomic.AtomicInteger();
            recCache.getChunkNowCalls = new java.util.concurrent.atomic.AtomicInteger();
            chunkMapField.set(recCache, recMap);

            RecordingServerLevel level = (RecordingServerLevel) alloc.invoke(unsafe, RecordingServerLevel.class);
            level.srv = server;
            level.cache = recCache;
            level.pcf = pcf;
            level.regAccess = regAccess;
            level.dimType = owDimType;
            level.data = levelData;
            level.seed = 424242L;
            level.poiUpdates = new java.util.concurrent.atomic.AtomicInteger();
            level.structStartsAvail = new java.util.concurrent.atomic.AtomicInteger();
            level.liveSetBlock = new java.util.concurrent.atomic.AtomicInteger();
            level.liveAddEntity = new java.util.concurrent.atomic.AtomicInteger();
            level.liveLightEngine = new java.util.concurrent.atomic.AtomicInteger();
            level.liveMoonBrightness = new java.util.concurrent.atomic.AtomicInteger();
            level.liveClockTime = new java.util.concurrent.atomic.AtomicInteger();
            level.liveUncachedBiome = new java.util.concurrent.atomic.AtomicInteger();
            level.liveStructureManager = new java.util.concurrent.atomic.AtomicInteger();

            Map<Object, Object> levels = new LinkedHashMap<>();
            levels.put(net.minecraft.world.level.Level.OVERWORLD, level);
            levelsField.set(server, levels);
            var noStructOpts = new net.minecraft.world.level.levelgen.WorldOptions(level.seed, false, false);
            var structOpts = new net.minecraft.world.level.levelgen.WorldOptions(level.seed, true, false);

            // Case A: Real vanilla FlatLevelSource (FOREST, decoration enabled) places real features above y=-60.
            var forestSettings = new net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings(
                java.util.Optional.empty(), forest, List.of());
            forestSettings.getLayersInfo().add(new net.minecraft.world.level.levelgen.flat.FlatLayerInfo(1, Blocks.BEDROCK));
            forestSettings.getLayersInfo().add(new net.minecraft.world.level.levelgen.flat.FlatLayerInfo(3, Blocks.DIRT));
            forestSettings.getLayersInfo().add(new net.minecraft.world.level.levelgen.flat.FlatLayerInfo(1, Blocks.GRASS_BLOCK));
            forestSettings.updateLayers();
            forestSettings.setDecoration();
            var forestGen = new net.minecraft.world.level.levelgen.FlatLevelSource(forestSettings);
            var worldDims = new net.minecraft.world.level.levelgen.WorldDimensions(Map.of(
                net.minecraft.world.level.dimension.LevelStem.OVERWORLD,
                new net.minecraft.world.level.dimension.LevelStem(owDimTypeHolder, forestGen)));
            wgsField.set(server, new net.minecraft.world.level.levelgen.WorldGenSettings(noStructOpts, worldDims));
            recCache.generator = forestGen;
            recCache.randomState = net.minecraft.world.level.levelgen.RandomState.createForGenerator(
                noiseLookup, level.seed, forestGen, level);

            var resForest = Mc264WorldQuery.generateFeaturesPreview(
                level, 0, 0, noStructOpts, net.minecraft.world.Difficulty.HARD,
                false, 8, () -> false, true, System.nanoTime() + 15_000_000_000L, null, null);
            check(resForest.outcome() == Mc264WorldQuery.FeaturePreviewOutcome.OK && resForest.center() != null,
                "i462: vanilla FOREST FlatLevelSource preview succeeds, got " + resForest.outcome());
            check(resForest.center().getPersistedStatus() == featStatus, "i462: center status is FEATURES");
            check(resForest.mcsFlags() == com.marrow.hostcore.ChunkSnapshotCodec.FLAG_PREVIEW_ONLY,
                "i462: FOREST mcsFlags == PREVIEW_ONLY, got " + resForest.mcsFlags());
            int placedAbove = 0;
            int placedLogs = 0;
            int placedLeaves = 0;
            for (int y = -59; y < -30; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        var st = resForest.center().getBlockState(new BlockPos(x, y, z));
                        if (!st.isAir()) {
                            placedAbove++;
                            if (st.is(net.minecraft.tags.BlockTags.LOGS)) placedLogs++;
                            if (st.is(net.minecraft.tags.BlockTags.LEAVES)) placedLeaves++;
                        }
                    }
                }
            }
            check(placedAbove > 0 && placedLogs > 0 && placedLeaves > 0,
                "i462: vanilla FOREST placed real trees/features above y=-60 (total="
                    + placedAbove + ", logs=" + placedLogs + ", leaves=" + placedLeaves + ")");
            System.out.println("[Mc264PillarTPr2Test] i462 FOREST flat preview placed total="
                + placedAbove + " logs=" + placedLogs + " leaves=" + placedLeaves);
            check(resForest.center().getEntities().isEmpty(), "i462: no entities stored on preview ProtoChunk");
            check(!Mc264WorldQuery.isInPreviewDecoration(), "i462: preview flag cleared after FOREST");

            // Case A1b: Real vanilla NoiseBasedChunkGenerator (OVERWORLD settings, FOREST biome).
            var noiseSettingsHolder = worldLookup
                .lookupOrThrow(net.minecraft.core.registries.Registries.NOISE_SETTINGS)
                .getOrThrow(net.minecraft.world.level.levelgen.NoiseGeneratorSettings.OVERWORLD);
            var noiseGen = new net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator(
                new net.minecraft.world.level.biome.FixedBiomeSource(forest), noiseSettingsHolder);
            recCache.generator = noiseGen;
            recCache.randomState = net.minecraft.world.level.levelgen.RandomState.createForGenerator(
                noiseLookup, level.seed, noiseGen, level);
            long t0 = System.nanoTime();
            var resNoise = Mc264WorldQuery.generateFeaturesPreview(
                level, 0, 0, noStructOpts, net.minecraft.world.Difficulty.NORMAL,
                false, 8, () -> false, true, System.nanoTime() + 20_000_000_000L, null, null);
            long noiseMs = (System.nanoTime() - t0) / 1_000_000L;
            check(resNoise.outcome() == Mc264WorldQuery.FeaturePreviewOutcome.OK
                && resNoise.center() != null
                && resNoise.center().getPersistedStatus() == featStatus
                && resNoise.mcsFlags() == com.marrow.hostcore.ChunkSnapshotCodec.FLAG_PREVIEW_ONLY,
                "i462: NoiseBasedChunkGenerator OVERWORLD preview OK, got " + resNoise.outcome());
            System.out.println("[Mc264PillarTPr2Test] i462 NoiseBasedChunkGenerator OVERWORLD preview OK in " + noiseMs + " ms");

            // Case A2: DebugLevelSource places BARRIER at y=60 and does not flag partialStructures.
            var debugGen = new net.minecraft.world.level.levelgen.DebugLevelSource(plains);
            recCache.generator = debugGen;
            recCache.randomState = net.minecraft.world.level.levelgen.RandomState.createForGenerator(
                noiseLookup, level.seed, debugGen, level);
            var resDebug = Mc264WorldQuery.generateFeaturesPreview(
                level, 0, 0, structOpts, net.minecraft.world.Difficulty.NORMAL,
                true, 0, () -> false, false, 0L, null, null);
            check(resDebug.outcome() == Mc264WorldQuery.FeaturePreviewOutcome.OK
                && resDebug.center().getBlockState(new BlockPos(0, 60, 0)).is(Blocks.BARRIER)
                && resDebug.mcsFlags() == com.marrow.hostcore.ChunkSnapshotCodec.FLAG_PREVIEW_ONLY,
                "i462: DebugLevelSource preview places barrier at y=60 without partial flag");

            // Case B: Adversarial isolation probe generator.
            var plainSettings = new net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings(
                java.util.Optional.of(net.minecraft.core.HolderSet.direct(markerSetHolder)), plains, List.of());
            plainSettings.getLayersInfo().add(new net.minecraft.world.level.levelgen.flat.FlatLayerInfo(1, Blocks.BEDROCK));
            plainSettings.getLayersInfo().add(new net.minecraft.world.level.levelgen.flat.FlatLayerInfo(3, Blocks.DIRT));
            plainSettings.getLayersInfo().add(new net.minecraft.world.level.levelgen.flat.FlatLayerInfo(1, Blocks.GRASS_BLOCK));
            plainSettings.updateLayers();
            var probe = new ProbeGenerator(plainSettings, 0, new java.util.concurrent.atomic.AtomicBoolean());
            recCache.generator = probe;
            recCache.randomState = net.minecraft.world.level.levelgen.RandomState.createForGenerator(
                noiseLookup, level.seed, probe, level);
            var resProbe = Mc264WorldQuery.generateFeaturesPreview(
                level, -2, 3, noStructOpts, net.minecraft.world.Difficulty.HARD,
                false, 8, () -> false, false, 0L, null, null);
            check(resProbe.outcome() == Mc264WorldQuery.FeaturePreviewOutcome.OK, "i462: probe OK");
            check(probe.sawInPreview && !Mc264WorldQuery.isInPreviewDecoration(), "i462: probe scoped preview flag");
            check(probe.sawDetachedChest, "i462: probe chest BlockEntity detached (level == null)");
            check(probe.neighborWriteOk && probe.outerWriteRejected && probe.belowMinRejected,
                "i462: probe write-zone and build-height enforced");
            check(probe.entityDropped && resProbe.center().getEntities().isEmpty(), "i462: probe entities dropped");
            check(resProbe.center().getBlockTicks().count() == 0 && resProbe.center().getFluidTicks().count() == 0,
                "i462: probe block/fluid ticks blackholed");
            check(probe.oldChunkFalse && probe.emptyLight && probe.isolatedCsOk && probe.diffOk
                && probe.uncachedOk && probe.smSafe && probe.customFeatSkipped,
                "i462: probe isolated all WorldGenRegion/StructureManager/custom-feature hooks");
            int wantProbeFlags = com.marrow.hostcore.ChunkSnapshotCodec.FLAG_PREVIEW_ONLY
                | com.marrow.hostcore.ChunkSnapshotCodec.FLAG_PREVIEW_PARTIAL
                | com.marrow.hostcore.ChunkSnapshotCodec.FLAG_UNPREVIEWED_GEN_MOD;
            check(resProbe.mcsFlags() == wantProbeFlags,
                "i462: skipped marrow:feature sets PREVIEW_PARTIAL | UNPREVIEWED_GEN_MOD");
            check(resProbe.center().getBlockState(new BlockPos(-32 + 1, -59, 48 + 1)).is(Blocks.BEEHIVE),
                "i462: POI block written to scratch ProtoChunk");

            // Case C: Cross-chunk StructureStart at (3, 0) placed into (0, 0) at radius 8; omitted + PARTIAL at radius 0.
            var structGen = new net.minecraft.world.level.levelgen.FlatLevelSource(plainSettings);
            recCache.generator = structGen;
            recCache.randomState = net.minecraft.world.level.levelgen.RandomState.createForGenerator(
                noiseLookup, level.seed, structGen, level);
            recCache.structureState = structGen.createState(setReg, recCache.randomState, level.seed);
            recCache.structureState.ensureStructuresGenerated();
            var resStruct = Mc264WorldQuery.generateFeaturesPreview(
                level, 0, 0, structOpts, net.minecraft.world.Difficulty.NORMAL,
                true, 8, () -> false, false, 0L, null, null);
            check(resStruct.outcome() == Mc264WorldQuery.FeaturePreviewOutcome.OK,
                "i462: cross-chunk structure preview OK, got " + resStruct.outcome());
            check(resStruct.center().getBlockState(markerPos).is(Blocks.GOLD_BLOCK)
                && resStruct.center().getBlockState(markerPos.above()).is(Blocks.BELL),
                "i462: cross-chunk structure from (3,0) placed GOLD_BLOCK + BELL in (0,0)");
            check(resStruct.mcsFlags() == com.marrow.hostcore.ChunkSnapshotCodec.FLAG_PREVIEW_ONLY,
                "i462: full structure radius 8 is not marked PARTIAL");
            var resStructCap = Mc264WorldQuery.generateFeaturesPreview(
                level, 0, 0, structOpts, net.minecraft.world.Difficulty.NORMAL,
                false, 0, () -> false, false, 0L, null, null);
            check(resStructCap.outcome() == Mc264WorldQuery.FeaturePreviewOutcome.OK
                && resStructCap.center().getBlockState(markerPos).isAir()
                && (resStructCap.mcsFlags() & com.marrow.hostcore.ChunkSnapshotCodec.FLAG_PREVIEW_PARTIAL) != 0,
                "i462: structure radius 0 skips structures and sets PREVIEW_PARTIAL");

            // Case D: Cooperative cancel, timeout, and throwing generator all reset preview scope.
            var cancelFlag = new java.util.concurrent.atomic.AtomicBoolean();
            recCache.generator = new ProbeGenerator(plainSettings, 1, cancelFlag);
            var resCancel = Mc264WorldQuery.generateFeaturesPreview(
                level, 0, 0, noStructOpts, net.minecraft.world.Difficulty.NORMAL,
                false, 8, cancelFlag::get, false, 0L, null, null);
            check(resCancel.outcome() == Mc264WorldQuery.FeaturePreviewOutcome.CANCELLED
                && !Mc264WorldQuery.isInPreviewDecoration(), "i462: cancel aborts cleanly");

            recCache.generator = new ProbeGenerator(plainSettings, 2, new java.util.concurrent.atomic.AtomicBoolean());
            var resTimeout = Mc264WorldQuery.generateFeaturesPreview(
                level, 0, 0, noStructOpts, net.minecraft.world.Difficulty.NORMAL,
                false, 8, () -> false, true, System.nanoTime() + 20_000_000L, null, null);
            check(resTimeout.outcome() == Mc264WorldQuery.FeaturePreviewOutcome.TIMED_OUT
                && !Mc264WorldQuery.isInPreviewDecoration(), "i462: timeout aborts cleanly");

            recCache.generator = new ProbeGenerator(plainSettings, 3, new java.util.concurrent.atomic.AtomicBoolean());
            var resErr = Mc264WorldQuery.generateFeaturesPreview(
                level, 0, 0, noStructOpts, net.minecraft.world.Difficulty.NORMAL,
                false, 8, () -> false, false, 0L, null, null);
            check(resErr.outcome() == Mc264WorldQuery.FeaturePreviewOutcome.ERROR
                && !Mc264WorldQuery.isInPreviewDecoration(), "i462: throwing generator returns ERROR cleanly");

            // Case E: End-to-end Mc264WorldQuery over MWQ1 rings (disabled, max_queued=0, SKIP_VANILLA, enabled).
            Path tmp = Files.createTempDirectory("marrow-mc264-i462-");
            Path regionDir = Files.createDirectories(tmp.resolve("region"));
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            Field initField = HostCoreRuntime.class.getDeclaredField("initialized");
            initField.setAccessible(true);
            initField.setBoolean(rt, true);
            Mc264WorldQuery wq = new Mc264WorldQuery(rt);
            try {
                recCache.generator = structGen;
                wgsField.set(server, new net.minecraft.world.level.levelgen.WorldGenSettings(structOpts, worldDims));
                rt.ensureWorldQueryRings();
                var reqRing = com.marrow.hostcore.DualSpscRing.attach(rt.worldQueryReqRing());
                var respRing = com.marrow.hostcore.DualSpscRing.attach(rt.worldQueryRespRing());

                // E1: features_enabled=false -> STATUS_ERR (no fallback to DETAIL_TERRAIN).
                rt.setWorldQueryPolicy(new com.marrow.hostcore.WorldQueryCodec.Policy(
                    1, 35.0, true, false, 1, 16, 2_000L, 8));
                byte[] r1 = com.marrow.hostcore.WorldQueryCodec.encodeReqTerrainSample(
                    1L, 0, 0, 0, 0, com.marrow.hostcore.WorldQueryCodec.DETAIL_FEATURES, 1, 16, 16, 0, 0);
                check(reqRing.tryPush(r1), "i462: push r1");
                wq.onServerTickBefore(server);
                byte[] raw1 = popResp(respRing);
                var h1 = com.marrow.hostcore.WorldQueryCodec.decodeResponseHeader(raw1);
                check(h1 != null && h1.id() == 1L && h1.status() == com.marrow.hostcore.WorldQueryCodec.STATUS_ERR
                    && h1.payloadLen() == 0, "i462: disabled policy returns STATUS_ERR");

                // E2: features_max_queued=0 -> STATUS_ERR.
                rt.setWorldQueryPolicy(new com.marrow.hostcore.WorldQueryCodec.Policy(
                    1, 35.0, true, true, 1, 0, 2_000L, 8));
                byte[] r2 = com.marrow.hostcore.WorldQueryCodec.encodeReqTerrainSample(
                    2L, 0, 0, 0, 0, com.marrow.hostcore.WorldQueryCodec.DETAIL_FEATURES, 1, 16, 16, 0, 0);
                check(reqRing.tryPush(r2), "i462: push r2");
                wq.onServerTickBefore(server);
                byte[] raw2 = popResp(respRing);
                var h2 = com.marrow.hostcore.WorldQueryCodec.decodeResponseHeader(raw2);
                check(h2 != null && h2.id() == 2L && h2.status() == com.marrow.hostcore.WorldQueryCodec.STATUS_ERR,
                    "i462: max_queued=0 returns STATUS_ERR");

                // E3: SKIP_VANILLA -> STATUS_OK, status=6, accuracy=4, empty payload.
                rt.setWorldQueryPolicy(new com.marrow.hostcore.WorldQueryCodec.Policy(
                    1, 35.0, true, true, 1, 4, 10_000L, 8));
                byte[] r3 = com.marrow.hostcore.WorldQueryCodec.encodeReqTerrainSample(
                    3L, 0, 0, 0, 0, com.marrow.hostcore.WorldQueryCodec.DETAIL_FEATURES, 1, 16, 16,
                    com.marrow.hostcore.WorldQueryCodec.TERRAIN_FLAG_SKIP_VANILLA, 0);
                check(reqRing.tryPush(r3), "i462: push r3");
                wq.onServerTickBefore(server);
                byte[] raw3 = popResp(respRing);
                var h3 = com.marrow.hostcore.WorldQueryCodec.decodeResponseHeader(raw3);
                check(h3 != null && h3.id() == 3L && h3.status() == com.marrow.hostcore.WorldQueryCodec.STATUS_OK
                    && h3.chunkStatus() == 6
                    && h3.accuracy() == com.marrow.hostcore.ChunkSnapshotCodec.ACCURACY_FEATURES
                    && h3.flags() == com.marrow.hostcore.ChunkSnapshotCodec.FLAG_PREVIEW_ONLY
                    && h3.payloadLen() == 0 && h3.seed() == level.seed,
                    "i462: SKIP_VANILLA returns FEATURES metadata");

                // E4: Full async DETAIL_FEATURES request -> valid MCS1 with ACCURACY_FEATURES + PREVIEW_ONLY.
                byte[] r4 = com.marrow.hostcore.WorldQueryCodec.encodeReqTerrainSample(
                    4L, 0, 0, 0, 0, com.marrow.hostcore.WorldQueryCodec.DETAIL_FEATURES, 1, 16, 16, 0, 0);
                check(reqRing.tryPush(r4), "i462: push r4");
                wq.onServerTickBefore(server);
                byte[] raw4 = null;
                long waitEnd = System.nanoTime() + 10_000_000_000L;
                while (System.nanoTime() < waitEnd) {
                    wq.onServerTickAfter(server);
                    raw4 = popResp(respRing);
                    if (raw4 != null) break;
                    Thread.sleep(10L);
                }
                var h4 = com.marrow.hostcore.WorldQueryCodec.decodeResponseHeader(raw4);
                check(h4 != null && h4.id() == 4L && h4.status() == com.marrow.hostcore.WorldQueryCodec.STATUS_OK
                    && h4.chunkStatus() == 6
                    && h4.accuracy() == com.marrow.hostcore.ChunkSnapshotCodec.ACCURACY_FEATURES
                    && h4.flags() == com.marrow.hostcore.ChunkSnapshotCodec.FLAG_PREVIEW_ONLY
                    && h4.payloadLen() > 0,
                    "i462: async MWQ1 DETAIL_FEATURES succeeded");
                var mcsHdr = com.marrow.hostcore.ChunkSnapshotCodec.validate(
                    raw4, com.marrow.hostcore.WorldQueryCodec.RESP_DONE_HDR_BYTES, h4.payloadLen());
                check(mcsHdr.accuracy() == com.marrow.hostcore.ChunkSnapshotCodec.ACCURACY_FEATURES
                    && mcsHdr.status() == 6
                    && mcsHdr.flags() == com.marrow.hostcore.ChunkSnapshotCodec.FLAG_PREVIEW_ONLY
                    && mcsHdr.cx() == 0 && mcsHdr.cz() == 0 && mcsHdr.sectionCount() == 24,
                    "i462: async MCS1 header matches FEATURES preview");

                // E5: Zero files written to disk.
                try (Stream<Path> files = Files.list(regionDir)) {
                    check(files.findAny().isEmpty(), "i462: zero region files written");
                }
            } finally {
                wq.shutdown();
                initField.setBoolean(rt, false);
                rt.shutdown();
                SetBiomeRuntime.deleteRecursive(tmp);
            }

            // Final isolation check across all cases A..E: zero live-world calls or writes.
            check(level.poiUpdates.get() == 0, "i462: zero POI updates (" + level.poiUpdates.get() + ")");
            check(level.structStartsAvail.get() == 0, "i462: zero onStructureStartsAvailable");
            check(level.liveSetBlock.get() == 0, "i462: zero live setBlock");
            check(level.liveAddEntity.get() == 0, "i462: zero live addFreshEntity");
            check(level.liveLightEngine.get() == 0, "i462: zero live getLightEngine");
            check(level.liveMoonBrightness.get() == 0, "i462: zero live getMoonBrightness");
            check(level.liveClockTime.get() == 0, "i462: zero live getOverworldClockTime");
            check(level.liveUncachedBiome.get() == 0, "i462: zero live getUncachedBiome");
            check(level.liveStructureManager.get() == 0, "i462: zero live structureManager");
            check(recMap.writes.get() == 0, "i462: zero ChunkMap.write");
            check(recMap.oldChunkCalls.get() == 0, "i462: zero ChunkMap.isOldChunkAround");
            check(recCache.blockingGetChunk.get() == 0, "i462: zero live blocking getChunk");
            check(recCache.getChunkNowCalls.get() == 0, "i462: zero live getChunkNow");
        }
    }

    private static void testWriteChunkSectionBytecodeInvariants() throws IOException {
        ClassModel scg = readClassModel("com/marrow/mc264/Mc264StagedChunkGen.class");
        boolean foundSyncWrite = false;
        int markUnsavedIdx = -1;
        int markDirtyIdx = -1;
        int markDirtyCalls = 0;
        boolean sawImposterUnwrap = false;
        for (MethodModel mm : scg.methods()) {
            if (!mm.methodName().stringValue().equals("syncWriteChunkSection") || mm.code().isEmpty()) {
                continue;
            }
            foundSyncWrite = true;
            int idx = 0;
            for (CodeElement ce : mm.code().get()) {
                if (ce instanceof InvokeInstruction inv) {
                    String owner = inv.owner().asInternalName();
                    String name = inv.name().stringValue();
                    String desc = inv.typeSymbol().descriptorString();
                    check(!owner.startsWith("java/lang/reflect/"),
                        "i1237: no reflection in syncWriteChunkSection (" + owner + "." + name + ")");
                    check(!name.equals("getChunk") && !name.equals("getChunkAt"),
                        "i1237: no synchronous chunk load in syncWriteChunkSection (" + owner + "." + name + ")");
                    check(!name.equals("onLevelChunkBlockChanged") && !name.equals("recordBlockChange"),
                        "i1237: syncWriteChunkSection does not emit block_change_ring records (" + name + ")");
                    if (name.equals("markUnsaved") && markUnsavedIdx < 0) {
                        markUnsavedIdx = idx;
                    }
                    if (owner.equals("net/minecraft/world/level/chunk/ImposterProtoChunk")
                        && name.equals("getWrapped")) {
                        sawImposterUnwrap = true;
                    }
                    if (owner.equals("com/marrow/mc264/Mc264Adapter")
                        && name.equals("markServerSectionDirty")
                        && desc.equals("(Lnet/minecraft/world/level/Level;III)V")) {
                        if (markDirtyIdx < 0) markDirtyIdx = idx;
                        markDirtyCalls++;
                    }
                    idx++;
                }
            }
        }
        check(foundSyncWrite, "i1237: found Mc264StagedChunkGen.syncWriteChunkSection");
        check(markUnsavedIdx >= 0 && markDirtyIdx > markUnsavedIdx && markDirtyCalls == 1,
            "i1237: syncWriteChunkSection calls markServerSectionDirty(Level,III) once after markUnsaved");
        check(sawImposterUnwrap, "i1237: syncWriteChunkSection unwraps ImposterProtoChunk.getWrapped");

        ClassModel ad = readClassModel("com/marrow/mc264/Mc264Adapter.class");
        boolean posDelegates = false;
        boolean secEnqueues = false;
        boolean tickDrainsBeforeDispatch = false;
        boolean runGenOrderOk = false;
        for (MethodModel mm : ad.methods()) {
            String mn = mm.methodName().stringValue();
            String md = mm.methodType().stringValue();
            if (mm.code().isEmpty()) continue;
            if (mn.equals("markServerSectionDirty")
                && md.equals("(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)V")) {
                for (CodeElement ce : mm.code().get()) {
                    if (ce instanceof InvokeInstruction inv
                        && inv.owner().asInternalName().equals("com/marrow/mc264/Mc264Adapter")
                        && inv.name().stringValue().equals("markServerSectionDirty")
                        && inv.typeSymbol().descriptorString().equals("(Lnet/minecraft/world/level/Level;III)V")) {
                        posDelegates = true;
                    }
                }
            } else if (mn.equals("markServerSectionDirty")
                && md.equals("(Lnet/minecraft/world/level/Level;III)V")) {
                for (CodeElement ce : mm.code().get()) {
                    if (ce instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        check(!name.equals("chunkIngestRingForDrain")
                            && !name.equals("flushSectionAndPriorityNow")
                            && !name.equals("drainFlagged"),
                            "i1237: markServerSectionDirty stays lock-leaf (no " + name + ")");
                        if (owner.equals("com/marrow/hostcore/ChunkIngestQueue")
                            && name.equals("enqueueSection")) {
                            secEnqueues = true;
                        }
                    }
                }
            } else if (mn.equals("onServerTick")) {
                int drainIdx = -1;
                int rtTickIdx = -1;
                int idx = 0;
                for (CodeElement ce : mm.code().get()) {
                    if (ce instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        if (owner.equals("com/marrow/mc264/Mc264Adapter")
                            && name.equals("drainServerChunkIngest") && drainIdx < 0) {
                            drainIdx = idx;
                        }
                        if (owner.equals("com/marrow/hostcore/HostCoreRuntime")
                            && name.equals("onServerTick") && rtTickIdx < 0) {
                            rtTickIdx = idx;
                        }
                        idx++;
                    }
                }
                tickDrainsBeforeDispatch = drainIdx >= 0 && rtTickIdx > drainIdx;
            } else if (mn.equals("runChunkGen")) {
                int writeColIdx = -1;
                int dispatchIdx = -1;
                int finishIdx = -1;
                int idx = 0;
                for (CodeElement ce : mm.code().get()) {
                    if (ce instanceof InvokeInstruction inv) {
                        String name = inv.name().stringValue();
                        if (name.equals("writeColumnNowFlagged") && writeColIdx < 0) writeColIdx = idx;
                        if (name.equals("dispatchChunkGen") && dispatchIdx < 0) dispatchIdx = idx;
                        if (name.equals("finishFullChunkGen") && finishIdx < 0) finishIdx = idx;
                        idx++;
                    }
                }
                runGenOrderOk = writeColIdx >= 0 && dispatchIdx > writeColIdx && finishIdx > dispatchIdx;
            }
        }
        check(posDelegates, "i1237: markServerSectionDirty(Level,BlockPos) delegates to (Level,III)");
        check(secEnqueues, "i1237: markServerSectionDirty(Level,III) calls ChunkIngestQueue.enqueueSection");
        check(tickDrainsBeforeDispatch, "i1237: onServerTick drains chunk ingest before runtime.onServerTick");
        check(runGenOrderOk, "i1237: runChunkGen runs writeColumnNowFlagged -> dispatchChunkGen -> finishFullChunkGen");
    }

    private static final class WriteChunkSectionDirtyRuntime {
        private record DrainedSection(int dim, int sx, int sy, int sz, boolean playerEdit) {}

        private static byte[] buildWriteReq(
            int dim, int cx, int cz, int secY, int flags, int[] palette, int[] cellIndices, int[] cellPal
        ) {
            int palLen = palette.length;
            int total = WorldGenCodec.WRITE_CHUNK_SECTION_HDR_BYTES
                + palLen * 4
                + WorldGenCodec.WRITE_CHUNK_SECTION_INDICES_BYTES;
            byte[] req = new byte[total];
            PlayerOpsCodec.putLe32(req, 0, dim);
            PlayerOpsCodec.putLe32(req, 4, cx);
            PlayerOpsCodec.putLe32(req, 8, cz);
            PlayerOpsCodec.putLe32(req, 12, secY);
            PlayerOpsCodec.putLe32(req, 16, flags);
            PlayerOpsCodec.putLe32(req, 20, palLen);
            for (int p = 0; p < palLen; p++) {
                PlayerOpsCodec.putLe32(req, WorldGenCodec.WRITE_CHUNK_SECTION_HDR_BYTES + p * 4, palette[p]);
            }
            int idxBase = WorldGenCodec.WRITE_CHUNK_SECTION_HDR_BYTES + palLen * 4;
            for (int i = 0; i < WorldGenCodec.CHUNK_SECTION_VOL; i++) {
                int at = idxBase + (i << 1);
                req[at] = (byte) 0xFF;
                req[at + 1] = (byte) 0xFF;
            }
            for (int k = 0; k < cellIndices.length; k++) {
                int at = idxBase + (cellIndices[k] << 1);
                int pv = cellPal[k];
                req[at] = (byte) (pv & 0xFF);
                req[at + 1] = (byte) ((pv >>> 8) & 0xFF);
            }
            return req;
        }

        private static int cellIndex(int lx, int ly, int lz) {
            return (ly << 8) | (lz << 4) | lx;
        }

        private static int callWrite(
            net.minecraft.server.MinecraftServer srv, Mc264Adapter ad, byte[] req, byte[] out
        ) {
            return Mc264StagedChunkGen.handleSyncCall(
                srv, ad, WorldGenCodec.SYNC_OP_WRITE_CHUNK_SECTION, req, req.length, out, out.length);
        }

        private static void simulatePreHookColumnIngest(
            ChunkIngestQueue ciq, OffHeapRegion ring, int dim, int cx, int cz, int minSy, int maxSy
        ) {
            check(ciq.enqueueColumnLoad(dim, cx, cz, minSy, maxSy),
                "i1237: enqueueColumnLoad(" + dim + "," + cx + "," + cz + ")");
            check(ciq.writeColumnNowFlagged(
                ring, dim, cx, cz, minSy, maxSy,
                (r, d, sx, sy, sz, gen, pe, extra) -> ChunkIngestQueue.WriteOutcome.WRITTEN),
                "i1237: writeColumnNowFlagged(" + dim + "," + cx + "," + cz + ")");
            check(!ciq.hasPendingColumnSections(dim, cx, cz),
                "i1237: writeColumnNowFlagged cleared queued sections");
        }

        private static List<DrainedSection> drainAll(ChunkIngestQueue ciq, OffHeapRegion ring) {
            List<DrainedSection> out = new ArrayList<>();
            ciq.drainFlagged(
                ring, 64, 64, List.of(),
                (r, d, sx, sy, sz, gen, pe, extra) -> {
                    out.add(new DrainedSection(d, sx, sy, sz, pe));
                    return ChunkIngestQueue.WriteOutcome.WRITTEN;
                });
            return out;
        }

        @SuppressWarnings("unchecked")
        static void run() throws Exception {
            var worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            var biomeLookup = worldLookup.lookupOrThrow(net.minecraft.core.registries.Registries.BIOME);
            var biomeReg = new net.minecraft.core.MappedRegistry<net.minecraft.world.level.biome.Biome>(
                net.minecraft.core.registries.Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
            var plains = biomeReg.register(
                net.minecraft.world.level.biome.Biomes.PLAINS,
                biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS).value(),
                net.minecraft.core.RegistrationInfo.BUILT_IN);
            biomeReg.freeze();
            var pcf = net.minecraft.world.level.chunk.PalettedContainerFactory.create(biomeReg);
            var regAccess = new net.minecraft.core.RegistryAccess.ImmutableRegistryAccess(List.of(biomeReg));

            Path tmp = Files.createTempDirectory("marrow-mc264-i1237-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            Mc264Adapter adapter = new Mc264Adapter(rt);
            Field serverField = Mc264Adapter.class.getDeclaredField("server");
            serverField.setAccessible(true);
            Field targetField = Mc264Adapter.class.getDeclaredField("activeChunkGenTarget");
            targetField.setAccessible(true);
            Field notifyField = Mc264Adapter.class.getDeclaredField("activeChunkGenNotifyClients");
            notifyField.setAccessible(true);
            Field ciqField = Mc264Adapter.class.getDeclaredField("chunkIngestQueue");
            ciqField.setAccessible(true);
            Field capsField = HostCoreRuntime.class.getDeclaredField("activeCapsMask");
            capsField.setAccessible(true);
            Field threadField = net.minecraft.server.MinecraftServer.class.getDeclaredField("serverThread");
            threadField.setAccessible(true);
            Field levelsField = net.minecraft.server.MinecraftServer.class.getDeclaredField("levels");
            levelsField.setAccessible(true);
            Field stageField = Mc264StagedChunkGen.class.getDeclaredField("ACTIVE_STAGE");
            stageField.setAccessible(true);
            var activeStageTl = (ThreadLocal<Mc264StagedChunkGen.ActiveStage>) stageField.get(null);

            adapter.install();
            try {
                Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
                Field uf = unsafeCls.getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                Object unsafe = uf.get(null);
                Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

                var server = (net.minecraft.server.MinecraftServer)
                    alloc.invoke(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
                threadField.set(server, Thread.currentThread());

                var owCache = (SetBiomeRuntime.StubChunkCache)
                    alloc.invoke(unsafe, SetBiomeRuntime.StubChunkCache.class);
                owCache.loaded = new HashMap<>();
                var overworld = (SetBiomeRuntime.StubServerLevel)
                    alloc.invoke(unsafe, SetBiomeRuntime.StubServerLevel.class);
                overworld.srv = server;
                overworld.cache = owCache;
                overworld.pcf = pcf;
                overworld.regAccess = regAccess;
                overworld.dimKey = net.minecraft.world.level.Level.OVERWORLD;
                overworld.minY = -64;
                overworld.height = 384;

                var neCache = (SetBiomeRuntime.StubChunkCache)
                    alloc.invoke(unsafe, SetBiomeRuntime.StubChunkCache.class);
                neCache.loaded = new HashMap<>();
                var nether = (SetBiomeRuntime.StubServerLevel)
                    alloc.invoke(unsafe, SetBiomeRuntime.StubServerLevel.class);
                nether.srv = server;
                nether.cache = neCache;
                nether.pcf = pcf;
                nether.regAccess = regAccess;
                nether.dimKey = net.minecraft.world.level.Level.NETHER;
                nether.minY = 0;
                nether.height = 256;

                Map<Object, Object> levels = new LinkedHashMap<>();
                levels.put(net.minecraft.world.level.Level.OVERWORLD, overworld);
                levels.put(net.minecraft.world.level.Level.NETHER, nether);
                levelsField.set(server, levels);
                serverField.set(adapter, server);
                capsField.setLong(rt, HostAbi.CAP_WORLD_READ);
                Mc264StagedChunkGen.reset();

                ChunkIngestQueue ciq = (ChunkIngestQueue) ciqField.get(adapter);
                OffHeapRegion ring = rt.initChunkIngestRing(65536L);
                int stoneId = net.minecraft.world.level.block.Block.getId(Blocks.STONE.defaultBlockState());
                int dirtId = net.minecraft.world.level.block.Block.getId(Blocks.DIRT.defaultBlockState());
                byte[] out = new byte[1];

                // 1. LevelChunk at negative (cx=-3, cz=-1) and negative secY=-4 (secIdx=0):
                //    changedAny == true marks exact section-Y (-4), not section index (0), as priority.
                var owChunk = SetBiomeRuntime.newChunk(overworld, pcf, -3, -1, plains);
                simulatePreHookColumnIngest(ciq, ring, 0, -3, -1, owChunk.getMinSectionY(), owChunk.getMaxSectionY());
                targetField.set(adapter, owChunk);
                notifyField.setBoolean(adapter, false);

                byte[] writeNeg = buildWriteReq(
                    0, -3, -1, -4, 0, new int[] { stoneId }, new int[] { cellIndex(2, 3, 5) }, new int[] { 0 });
                check(callWrite(server, adapter, writeNeg, out) == 1 && out[0] == 1,
                    "i1237: write_chunk_sections on LevelChunk secY=-4 succeeds");
                check(owChunk.getBlockState(new BlockPos(-46, -61, -11)).is(Blocks.STONE),
                    "i1237: LevelChunk contains written stone at (-46,-61,-11)");
                check(owChunk.unsavedCalls == 1, "i1237: LevelChunk marked unsaved once");
                check(ciq.pendingSectionCount() == 1 && ciq.hasPendingColumnSections(0, -3, -1),
                    "i1237: exactly one section queued after write");
                int wrongFlush = ciq.flushSectionAndPriorityNow(
                    ring, 0, -3, 0, -1, 0,
                    (r, d, sx, sy, sz, gen, pe, extra) -> ChunkIngestQueue.WriteOutcome.WRITTEN);
                check(wrongFlush == 0 && ciq.pendingSectionCount() == 1,
                    "i1237: secIdx=0 was not queued in place of secY=-4");
                List<DrainedSection> drained = drainAll(ciq, ring);
                check(drained.size() == 1 && drained.get(0).equals(new DrainedSection(0, -3, -4, -1, true)),
                    "i1237: drained exact priority section (0,-3,-4,-1), got " + drained);
                check(ciq.isIdle(), "i1237: queue idle after drain");

                // 2. changedAny == false (all UNCHANGED and identical-state overwrite) does not dirty.
                byte[] allUnchanged = buildWriteReq(
                    0, -3, -1, -4, 0, new int[] { stoneId }, new int[0], new int[0]);
                check(callWrite(server, adapter, allUnchanged, out) == 1 && out[0] == 1,
                    "i1237: all-unchanged write returns ok");
                check(owChunk.unsavedCalls == 1 && ciq.pendingSectionCount() == 0 && ciq.isIdle(),
                    "i1237: all-unchanged write does not dirty section");
                check(callWrite(server, adapter, writeNeg, out) == 1 && out[0] == 1,
                    "i1237: identical-state rewrite returns ok");
                check(owChunk.unsavedCalls == 1 && ciq.pendingSectionCount() == 0 && ciq.isIdle(),
                    "i1237: identical-state rewrite does not dirty section");

                // 3. SEC_FLAG_PRIME_HEIGHTMAPS_NOW still marks dirty, repeat writes dedup,
                //    finishFullChunkGen keeps the section queued, and flushSectionAndPriorityNow refreshes it.
                byte[] writePrime = buildWriteReq(
                    0, -3, -1, 4, WorldGenCodec.SEC_FLAG_PRIME_HEIGHTMAPS_NOW,
                    new int[] { stoneId }, new int[] { cellIndex(0, 0, 0) }, new int[] { 0 });
                check(callWrite(server, adapter, writePrime, out) == 1 && out[0] == 1,
                    "i1237: write with SEC_FLAG_PRIME_HEIGHTMAPS_NOW succeeds");
                check(ciq.pendingSectionCount() == 1, "i1237: PRIME_HEIGHTMAPS_NOW still dirties section");
                byte[] writeSecond = buildWriteReq(
                    0, -3, -1, 4, 0,
                    new int[] { dirtId }, new int[] { cellIndex(1, 2, 3) }, new int[] { 0 });
                check(callWrite(server, adapter, writeSecond, out) == 1 && out[0] == 1,
                    "i1237: second write to same section succeeds");
                Mc264StagedChunkGen.finishFullChunkGen(overworld, owChunk);
                check(ciq.pendingSectionCount() == 1,
                    "i1237: repeat writes dedup and survive finishFullChunkGen");
                check(owChunk.getHeight(Heightmap.Types.WORLD_SURFACE, 1, 3) == 66,
                    "i1237: finishFullChunkGen primed heightmap for y=66 dirt");
                final int[] observedMirrorIds = { -1, -1 };
                int flushed = ciq.flushSectionAndPriorityNow(
                    ring, 0, -3, 4, -1, 0,
                    (r, d, sx, sy, sz, gen, pe, extra) -> {
                        var sec = owChunk.getSections()[owChunk.getSectionIndexFromSectionY(sy)];
                        observedMirrorIds[0] = Mc264Adapter.encodeMirrorStateId(sec.getBlockState(0, 0, 0));
                        observedMirrorIds[1] = Mc264Adapter.encodeMirrorStateId(sec.getBlockState(1, 2, 3));
                        return (d == 0 && sx == -3 && sy == 4 && sz == -1 && pe)
                            ? ChunkIngestQueue.WriteOutcome.WRITTEN
                            : ChunkIngestQueue.WriteOutcome.SKIP;
                    });
                check(flushed == 1 && observedMirrorIds[0] == stoneId && observedMirrorIds[1] == dirtId
                    && ciq.isIdle(),
                    "i1237: flushSectionAndPriorityNow writes live updated states and clears queue");

                // 4. Out-of-bounds secY and invalid palette state fail closed without dirtying.
                for (int badSy : new int[] { -5, 20, Integer.MIN_VALUE, Integer.MAX_VALUE }) {
                    byte[] oob = buildWriteReq(
                        0, -3, -1, badSy, 0, new int[] { stoneId }, new int[] { 0 }, new int[] { 0 });
                    check(callWrite(server, adapter, oob, out) == 1 && out[0] == 0,
                        "i1237: OOB secY=" + badSy + " rejected");
                }
                byte[] badPal = buildWriteReq(
                    0, -3, -1, 4, 0, new int[] { -1 }, new int[] { 0 }, new int[] { 0 });
                check(callWrite(server, adapter, badPal, out) == 1 && out[0] == 0,
                    "i1237: invalid palette state rejected");
                check(ciq.pendingSectionCount() == 0 && ciq.isIdle(),
                    "i1237: rejected writes do not dirty queue");

                // 5. Non-overworld dimension (Nether, dim=-1) uses dimensionId(level).
                var neChunk = SetBiomeRuntime.newChunk(nether, pcf, 2, -2, plains);
                simulatePreHookColumnIngest(ciq, ring, -1, 2, -2, neChunk.getMinSectionY(), neChunk.getMaxSectionY());
                targetField.set(adapter, neChunk);
                byte[] writeNe = buildWriteReq(
                    -1, 2, -2, 7, 0, new int[] { stoneId }, new int[] { cellIndex(4, 5, 6) }, new int[] { 0 });
                check(callWrite(server, adapter, writeNe, out) == 1 && out[0] == 1,
                    "i1237: nether write succeeds");
                List<DrainedSection> neDrained = drainAll(ciq, ring);
                check(neDrained.size() == 1 && neDrained.get(0).equals(new DrainedSection(-1, 2, 7, -2, true)),
                    "i1237: nether drained exact (-1,2,7,-2), got " + neDrained);

                // 6. Empty LevelChunk is not queued.
                var emptyChunk = new SetBiomeRuntime.EmptyStubChunk(
                    overworld, new net.minecraft.world.level.ChunkPos(7, 7));
                simulatePreHookColumnIngest(ciq, ring, 0, 7, 7, -4, 19);
                targetField.set(adapter, emptyChunk);
                byte[] writeEmpty = buildWriteReq(
                    0, 7, 7, 0, 0, new int[] { stoneId }, new int[] { 0 }, new int[] { 0 });
                check(callWrite(server, adapter, writeEmpty, out) == 1 && out[0] == 1,
                    "i1237: empty chunk write handled");
                check(ciq.pendingSectionCount() == 0, "i1237: empty LevelChunk not queued dirty");

                // 7. CAP_WORLD_READ inactive skips queueing.
                targetField.set(adapter, owChunk);
                capsField.setLong(rt, 0L);
                byte[] writeNoCap = buildWriteReq(
                    0, -3, -1, 5, 0, new int[] { stoneId }, new int[] { 0 }, new int[] { 0 });
                check(callWrite(server, adapter, writeNoCap, out) == 1 && out[0] == 1,
                    "i1237: write succeeds without CAP_WORLD_READ");
                check(ciq.pendingSectionCount() == 0, "i1237: no dirty enqueue without CAP_WORLD_READ");
                capsField.setLong(rt, HostAbi.CAP_WORLD_READ);
                targetField.set(adapter, null);

                // 8. Plain ProtoChunk and ImposterProtoChunk during HOOK_CHUNK_DECORATE on a worker thread.
                var proto = new net.minecraft.world.level.chunk.ProtoChunk(
                    new net.minecraft.world.level.ChunkPos(5, 5),
                    net.minecraft.world.level.chunk.UpgradeData.EMPTY, overworld, pcf, null);
                // Even if (0,5,5) is tracked in ciq, a plain ProtoChunk must not dirty it.
                simulatePreHookColumnIngest(ciq, ring, 0, 5, 5, -4, 19);

                var wrappedLoaded = SetBiomeRuntime.newChunk(overworld, pcf, 6, 6, plains);
                simulatePreHookColumnIngest(ciq, ring, 0, 6, 6, -4, 19);
                var impLoaded = new net.minecraft.world.level.chunk.ImposterProtoChunk(wrappedLoaded);

                var wrappedUnloaded = SetBiomeRuntime.newChunk(overworld, pcf, 8, 8, plains);
                var impUnloaded = new net.minecraft.world.level.chunk.ImposterProtoChunk(wrappedUnloaded);

                final int[] workerOk = { -1, -1, -1, -1 };
                final int[] pendingAfter = { -1, -1, -1, -1 };
                final Throwable[] workerErr = { null };
                Thread worker = new Thread(() -> {
                    try {
                        byte[] wo = new byte[1];
                        activeStageTl.set(new Mc264StagedChunkGen.ActiveStage(
                            overworld, 0, null, proto, WorldGenCodec.CHUNK_STAGE_TOP_LAYER));
                        try {
                            byte[] req = buildWriteReq(
                                0, 5, 5, 4, 0, new int[] { stoneId }, new int[] { cellIndex(1, 1, 1) }, new int[] { 0 });
                            workerOk[0] = callWrite(server, adapter, req, wo) == 1 ? wo[0] : -1;
                            pendingAfter[0] = ciq.pendingSectionCount();
                        } finally {
                            activeStageTl.remove();
                        }

                        activeStageTl.set(new Mc264StagedChunkGen.ActiveStage(
                            overworld, 0, null, impUnloaded, WorldGenCodec.CHUNK_STAGE_TOP_LAYER));
                        try {
                            byte[] req = buildWriteReq(
                                0, 8, 8, 2, 0, new int[] { stoneId }, new int[] { cellIndex(0, 1, 0) }, new int[] { 0 });
                            workerOk[1] = callWrite(server, adapter, req, wo) == 1 ? wo[0] : -1;
                            pendingAfter[1] = ciq.pendingSectionCount();
                        } finally {
                            activeStageTl.remove();
                        }

                        activeStageTl.set(new Mc264StagedChunkGen.ActiveStage(
                            overworld, 0, null, impLoaded, WorldGenCodec.CHUNK_STAGE_TOP_LAYER));
                        try {
                            byte[] req = buildWriteReq(
                                0, 6, 6, 3, 0, new int[] { stoneId }, new int[] { cellIndex(2, 2, 2) }, new int[] { 0 });
                            workerOk[2] = callWrite(server, adapter, req, wo) == 1 ? wo[0] : -1;
                            pendingAfter[2] = ciq.pendingSectionCount();
                        } finally {
                            activeStageTl.remove();
                        }
                    } catch (Throwable t) {
                        workerErr[0] = t;
                    }
                }, "marrow-i1237-worker");
                worker.start();
                worker.join(10_000L);
                check(workerErr[0] == null, "i1237: worker threw " + workerErr[0]);
                check(workerOk[0] == 1 && pendingAfter[0] == 0
                    && proto.getBlockState(new BlockPos(81, 65, 81)).is(Blocks.STONE),
                    "i1237: plain ProtoChunk write succeeds without dirtying chunkIngestQueue");
                check(workerOk[1] == 1 && pendingAfter[1] == 0
                    && wrappedUnloaded.getBlockState(new BlockPos(128, 33, 128)).is(Blocks.STONE),
                    "i1237: unloaded ImposterProtoChunk write is safe and not queued");
                check(workerOk[2] == 1 && pendingAfter[2] == 1
                    && wrappedLoaded.getBlockState(new BlockPos(98, 50, 98)).is(Blocks.STONE),
                    "i1237: loaded ImposterProtoChunk write dirties wrapped LevelChunk section");
                List<DrainedSection> impDrained = drainAll(ciq, ring);
                check(impDrained.size() == 1 && impDrained.get(0).equals(new DrainedSection(0, 6, 3, 6, true)),
                    "i1237: ImposterProtoChunk drained exact (0,6,3,6), got " + impDrained);

                // Identical rewrite on ImposterProtoChunk does not re-dirty.
                activeStageTl.set(new Mc264StagedChunkGen.ActiveStage(
                    overworld, 0, null, impLoaded, WorldGenCodec.CHUNK_STAGE_TOP_LAYER));
                try {
                    byte[] req = buildWriteReq(
                        0, 6, 6, 3, 0, new int[] { stoneId }, new int[] { cellIndex(2, 2, 2) }, new int[] { 0 });
                    workerOk[3] = callWrite(server, adapter, req, out) == 1 ? out[0] : -1;
                    pendingAfter[3] = ciq.pendingSectionCount();
                } finally {
                    activeStageTl.remove();
                }
                check(workerOk[3] == 1 && pendingAfter[3] == 0,
                    "i1237: unchanged ImposterProtoChunk rewrite does not dirty");
            } finally {
                Mc264StagedChunkGen.reset();
                targetField.set(adapter, null);
                notifyField.setBoolean(adapter, false);
                serverField.set(adapter, null);
                capsField.setLong(rt, 0L);
                adapter.uninstall();
                rt.shutdown();
                SetBiomeRuntime.deleteRecursive(tmp);
            }
        }
    }

    private static boolean classHasMethod(ClassModel cm, String name, String desc) {
        for (MethodModel mm : cm.methods()) {
            if (mm.methodName().stringValue().equals(name)
                && mm.methodType().stringValue().equals(desc)) {
                return true;
            }
        }
        return false;
    }

    /** Issue #1252 bytecode contract (runs unconditionally on 18-JAR compile-only CP). */
    private static void testWorldSpawnBytecodeInvariants() throws IOException {
        ClassModel scg = readClassModel("com/marrow/mc264/Mc264StagedChunkGen.class");
        boolean routed = false;
        for (MethodModel mm : scg.methods()) {
            if (!mm.methodName().stringValue().equals("handleSyncCall")) continue;
            var codeOpt = mm.code();
            if (codeOpt.isEmpty()) continue;
            for (CodeElement ce : codeOpt.get()) {
                if (ce instanceof InvokeInstruction inv
                    && inv.owner().asInternalName().equals("com/marrow/mc264/Mc264WorldSpawn")
                    && inv.name().stringValue().equals("syncWorldSpawn")) {
                    routed = true;
                }
            }
        }
        check(routed, "i1252: Mc264StagedChunkGen.handleSyncCall routes to Mc264WorldSpawn.syncWorldSpawn");

        ClassModel ws = readClassModel("com/marrow/mc264/Mc264WorldSpawn.class");
        boolean sawSameThread = false;
        boolean sawStopping = false;
        boolean sawStopped = false;
        boolean sawGetRespawnData = false;
        boolean sawGetLevel = false;
        boolean sawEncodeData = false;
        boolean sawDimId = false;
        boolean sawEncodeCodec = false;
        boolean sawIsFinite = false;
        for (MethodModel mm : ws.methods()) {
            String mn = mm.methodName().stringValue();
            var codeOpt = mm.code();
            if (codeOpt.isEmpty()) continue;
            boolean isRead = mn.equals("syncWorldSpawn") || mn.equals("encodeWorldSpawnData");
            for (CodeElement ce : codeOpt.get()) {
                if (ce instanceof InvokeInstruction inv) {
                    String owner = inv.owner().asInternalName();
                    String name = inv.name().stringValue();
                    check(!owner.startsWith("net/minecraft/client/"),
                        "i1252: Mc264WorldSpawn is dedicated-server safe (" + owner + "." + name + ")");
                    if (!isRead) continue;
                    check(!owner.startsWith("java/lang/reflect/"),
                        "i1252: no reflection in " + mn + " (" + owner + "." + name + ")");
                    check(!name.equals("getChunk")
                        && !name.equals("getChunkNow")
                        && !name.equals("getChunkAt")
                        && !name.equals("getChunkFuture")
                        && !name.equals("getBlockState")
                        && !name.equals("getHeightmapPos")
                        && !name.equals("getWorldBorderAdjustedRespawnData")
                        && !name.equals("findRespawnDimension")
                        && !name.equals("findSpawn")
                        && !name.equals("setRespawnData")
                        && !name.equals("setSpawn")
                        && !name.equals("updateEffectiveRespawnData")
                        && !name.equals("addTicket"),
                        "i1252: no chunk-loading or mutating call in " + mn + " (" + owner + "." + name + ")");
                    if (mn.equals("syncWorldSpawn")) {
                        if (name.equals("isSameThread")) sawSameThread = true;
                        if (name.equals("isServerStoppingOrStopped")) sawStopping = true;
                        if (name.equals("isStopped")) sawStopped = true;
                        if (name.equals("getRespawnData")) sawGetRespawnData = true;
                        if (name.equals("getLevel")) sawGetLevel = true;
                        if (name.equals("encodeWorldSpawnData")) sawEncodeData = true;
                    } else {
                        if (name.equals("dimensionId")) sawDimId = true;
                        if (name.equals("encodeWorldSpawn")) sawEncodeCodec = true;
                        if (name.equals("isFinite")) sawIsFinite = true;
                    }
                }
            }
        }
        check(sawSameThread && sawStopping && sawStopped && sawGetRespawnData && sawGetLevel && sawEncodeData,
            "i1252: syncWorldSpawn enforces thread/stopping/stopped/dimension guards and reads getRespawnData");
        check(sawDimId && sawEncodeCodec && sawIsFinite,
            "i1252: encodeWorldSpawnData validates finiteness, maps dimensionId, and calls WorldGenCodec.encodeWorldSpawn");

        ClassModel ms = readClassModel("net/minecraft/server/MinecraftServer.class");
        check(classHasMethod(ms, "getRespawnData", "()Lnet/minecraft/world/level/storage/LevelData$RespawnData;"),
            "i1252: 26.4.1 MinecraftServer.getRespawnData present");
        check(classHasMethod(ms, "isStopped", "()Z"),
            "i1252: 26.4.1 MinecraftServer.isStopped present");
        check(classHasMethod(ms, "getLevel", "(Lnet/minecraft/resources/ResourceKey;)Lnet/minecraft/server/level/ServerLevel;"),
            "i1252: 26.4.1 MinecraftServer.getLevel present");
        ClassModel rd = readClassModel("net/minecraft/world/level/storage/LevelData$RespawnData.class");
        check(classHasMethod(rd, "globalPos", "()Lnet/minecraft/core/GlobalPos;"),
            "i1252: 26.4.1 RespawnData.globalPos present");
        check(classHasMethod(rd, "dimension", "()Lnet/minecraft/resources/ResourceKey;"),
            "i1252: 26.4.1 RespawnData.dimension present");
        check(classHasMethod(rd, "pos", "()Lnet/minecraft/core/BlockPos;"),
            "i1252: 26.4.1 RespawnData.pos present");
        check(classHasMethod(rd, "yaw", "()F"),
            "i1252: 26.4.1 RespawnData.yaw present");
        check(classHasMethod(rd, "pitch", "()F"),
            "i1252: 26.4.1 RespawnData.pitch present");
    }

    /** Isolated nested class exercising {@code SYNC_OP_WORLD_SPAWN} against real 26.4.1 classes. */
    private static final class WorldSpawnRuntime {
        private static int call(
            net.minecraft.server.MinecraftServer srv,
            Mc264Adapter ad,
            byte[] out,
            int outCap
        ) {
            return Mc264StagedChunkGen.handleSyncCall(
                srv, ad, WorldGenCodec.SYNC_OP_WORLD_SPAWN, new byte[0], 0, out, outCap);
        }

        private static void checkSpawn(
            byte[] out, int dim, int x, int y, int z, float yaw, float pitch, String label
        ) {
            check(PlayerOpsCodec.le32(out, 0) == dim, label + ": dim");
            check(PlayerOpsCodec.le32(out, 4) == x, label + ": x");
            check(PlayerOpsCodec.le32(out, 8) == y, label + ": y");
            check(PlayerOpsCodec.le32(out, 12) == z, label + ": z");
            check(PlayerOpsCodec.le32(out, 16) == Float.floatToRawIntBits(yaw), label + ": yaw bits");
            check(PlayerOpsCodec.le32(out, 20) == Float.floatToRawIntBits(pitch), label + ": pitch bits");
        }

        static void run() throws Exception {
            Path tmp = Files.createTempDirectory("marrow-mc264-i1252-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            Mc264Adapter adapter = new Mc264Adapter(rt);
            Field serverField = Mc264Adapter.class.getDeclaredField("server");
            serverField.setAccessible(true);
            Field stoppingField = Mc264Adapter.class.getDeclaredField("serverStopping");
            stoppingField.setAccessible(true);
            Field stoppedField = Mc264Adapter.class.getDeclaredField("serverStopped");
            stoppedField.setAccessible(true);
            Field threadField = net.minecraft.server.MinecraftServer.class.getDeclaredField("serverThread");
            threadField.setAccessible(true);
            Field levelsField = net.minecraft.server.MinecraftServer.class.getDeclaredField("levels");
            levelsField.setAccessible(true);
            Field respawnField = net.minecraft.server.MinecraftServer.class.getDeclaredField("effectiveRespawnData");
            respawnField.setAccessible(true);
            Field srvStoppedField = net.minecraft.server.MinecraftServer.class.getDeclaredField("stopped");
            srvStoppedField.setAccessible(true);

            try {
                Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
                Field uf = unsafeCls.getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                Object unsafe = uf.get(null);
                Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

                var server = (net.minecraft.server.MinecraftServer)
                    alloc.invoke(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
                threadField.set(server, Thread.currentThread());

                var dummyLevel = (net.minecraft.server.level.ServerLevel)
                    alloc.invoke(unsafe, net.minecraft.server.level.ServerLevel.class);
                var customKey = net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.DIMENSION,
                    net.minecraft.resources.Identifier.fromNamespaceAndPath("mymod", "aether"));
                var missingKey = net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.DIMENSION,
                    net.minecraft.resources.Identifier.fromNamespaceAndPath("mymod", "missing"));

                Map<Object, Object> levels = new LinkedHashMap<>();
                levels.put(net.minecraft.world.level.Level.OVERWORLD, dummyLevel);
                levels.put(net.minecraft.world.level.Level.NETHER, dummyLevel);
                levels.put(net.minecraft.world.level.Level.END, dummyLevel);
                levels.put(customKey, dummyLevel);
                levelsField.set(server, levels);
                serverField.set(adapter, server);

                byte[] out = new byte[WorldGenCodec.WORLD_SPAWN_RESP_BYTES];

                // 1. Null effectiveRespawnData -> 0, buffer untouched.
                respawnField.set(server, null);
                out[0] = 0x33;
                check(call(server, adapter, out, 24) == 0 && out[0] == 0x33,
                    "i1252: null respawnData returns 0 without touching out");

                // 2. Overworld, Nether, End, and custom mapped dimension.
                respawnField.set(server, net.minecraft.world.level.storage.LevelData.RespawnData.of(
                    net.minecraft.world.level.Level.OVERWORLD, new BlockPos(-5, 70, 12), 0.0f, 0.0f));
                check(call(server, adapter, out, 24) == 24, "i1252: overworld returns 24");
                checkSpawn(out, 0, -5, 70, 12, 0.0f, 0.0f, "i1252: overworld");
                check(call(server, adapter, out, 64) == 24, "i1252: outCap clamped to out.length");

                respawnField.set(server, net.minecraft.world.level.storage.LevelData.RespawnData.of(
                    net.minecraft.world.level.Level.NETHER, new BlockPos(10, 64, -20), 90.5f, -15.25f));
                check(call(server, adapter, out, 24) == 24, "i1252: nether returns 24");
                checkSpawn(out, -1, 10, 64, -20, 90.5f, -15.25f, "i1252: nether");

                respawnField.set(server, net.minecraft.world.level.storage.LevelData.RespawnData.of(
                    net.minecraft.world.level.Level.END, new BlockPos(0, 50, 0), -180.0f, 45.0f));
                check(call(server, adapter, out, 24) == 24, "i1252: end returns 24");
                checkSpawn(out, 1, 0, 50, 0, -180.0f, 45.0f, "i1252: end");

                int customDim = Mc264WorldIdentity.dimensionId(customKey);
                check(customDim != 0 && customDim != -1 && customDim != 1, "i1252: custom dim guarded");
                respawnField.set(server, net.minecraft.world.level.storage.LevelData.RespawnData.of(
                    customKey, new BlockPos(128, 120, -256), -45.0f, 12.5f));
                check(call(server, adapter, out, 24) == 24, "i1252: custom dim returns 24");
                checkSpawn(out, customDim, 128, 120, -256, -45.0f, 12.5f, "i1252: custom dim");

                // 3. Unmapped dimension returns 0 (no silent Overworld fallback).
                respawnField.set(server, net.minecraft.world.level.storage.LevelData.RespawnData.of(
                    missingKey, new BlockPos(1, 2, 3), 0.0f, 0.0f));
                check(call(server, adapter, out, 24) == 0, "i1252: unmapped dimension returns 0");

                // 4. -0.0f yaw and pitch fold to +0.0f (raw bits 0).
                respawnField.set(server, new net.minecraft.world.level.storage.LevelData.RespawnData(
                    net.minecraft.core.GlobalPos.of(net.minecraft.world.level.Level.OVERWORLD, new BlockPos(8, 64, 8)),
                    -0.0f, -0.0f));
                check(call(server, adapter, out, 24) == 24, "i1252: -0.0 returns 24");
                checkSpawn(out, 0, 8, 64, 8, 0.0f, 0.0f, "i1252: -0.0 folded");
                check(PlayerOpsCodec.le32(out, 16) == 0 && PlayerOpsCodec.le32(out, 20) == 0,
                    "i1252: -0.0 raw bits are 0");

                // 5. Null nested fields and non-finite angles return 0.
                respawnField.set(server, new net.minecraft.world.level.storage.LevelData.RespawnData(null, 0f, 0f));
                check(call(server, adapter, out, 24) == 0, "i1252: null globalPos returns 0");
                respawnField.set(server, new net.minecraft.world.level.storage.LevelData.RespawnData(
                    new net.minecraft.core.GlobalPos(null, new BlockPos(1, 2, 3)), 0f, 0f));
                check(call(server, adapter, out, 24) == 0, "i1252: null dimension returns 0");
                respawnField.set(server, new net.minecraft.world.level.storage.LevelData.RespawnData(
                    new net.minecraft.core.GlobalPos(net.minecraft.world.level.Level.OVERWORLD, null), 0f, 0f));
                check(call(server, adapter, out, 24) == 0, "i1252: null pos returns 0");
                var owPos = net.minecraft.core.GlobalPos.of(
                    net.minecraft.world.level.Level.OVERWORLD, new BlockPos(1, 2, 3));
                for (float bad : new float[] { Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY }) {
                    respawnField.set(server, new net.minecraft.world.level.storage.LevelData.RespawnData(owPos, bad, 0f));
                    check(call(server, adapter, out, 24) == 0, "i1252: non-finite yaw returns 0");
                    respawnField.set(server, new net.minecraft.world.level.storage.LevelData.RespawnData(owPos, 0f, bad));
                    check(call(server, adapter, out, 24) == 0, "i1252: non-finite pitch returns 0");
                }

                // 6. Null adapter, off-thread, stopping, and stopped guards.
                respawnField.set(server, net.minecraft.world.level.storage.LevelData.RespawnData.of(
                    net.minecraft.world.level.Level.OVERWORLD, new BlockPos(1, 64, 1), 10f, 5f));
                check(call(server, null, out, 24) == 0, "i1252: null adapter returns 0");

                Thread other = new Thread(() -> {}, "marrow-i1252-other");
                threadField.set(server, other);
                check(call(server, adapter, out, 24) == 0, "i1252: off-thread returns 0");
                threadField.set(server, Thread.currentThread());

                stoppingField.setBoolean(adapter, true);
                check(call(server, adapter, out, 24) == 0, "i1252: serverStopping returns 0");
                stoppingField.setBoolean(adapter, false);

                stoppedField.setBoolean(adapter, true);
                check(call(server, adapter, out, 24) == 0, "i1252: serverStopped returns 0");
                stoppedField.setBoolean(adapter, false);

                srvStoppedField.setBoolean(server, true);
                check(call(server, adapter, out, 24) == 0, "i1252: srv.isStopped returns 0");
                srvStoppedField.setBoolean(server, false);

                check(call(server, adapter, out, 24) == 24, "i1252: readable again once active");
            } finally {
                stoppingField.setBoolean(adapter, false);
                stoppedField.setBoolean(adapter, false);
                serverField.set(adapter, null);
                adapter.uninstall();
                rt.shutdown();
                SetBiomeRuntime.deleteRecursive(tmp);
            }
        }
    }

    private static void testFullChunkStatusBytecodeInvariants() throws IOException {
        ClassModel ad = readClassModel("com/marrow/mc264/Mc264Adapter.class");
        String fcsDesc = "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/server/level/FullChunkStatus;)V";
        boolean found = false;
        boolean sawUnload = false;
        boolean sawActiveOrQueued = false;
        boolean sawGetChunkNow = false;
        boolean sawGetFullStatus = false;
        boolean sawEnqueue = false;
        boolean setLoadedChecksStatus = false;
        boolean enqChecksStatus = false;
        boolean writeLvlChecksStatus = false;
        boolean runGenChecksStatus = false;
        boolean runGenUnloads = false;
        for (MethodModel mm : ad.methods()) {
            String mn = mm.methodName().stringValue();
            String md = mm.methodType().stringValue();
            if (mm.code().isEmpty()) continue;
            if (mn.equals("onServerFullChunkStatusChange") && md.equals(fcsDesc)) {
                found = mm.flags().has(java.lang.reflect.AccessFlag.PUBLIC)
                    && mm.flags().has(java.lang.reflect.AccessFlag.STATIC);
                for (CodeElement ce : mm.code().get()) {
                    if (ce instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        check(!owner.startsWith("java/lang/reflect/"),
                            "i1392: no reflection in onServerFullChunkStatusChange");
                        check(!name.equals("getChunk") && !name.equals("getChunkAt"),
                            "i1392: no blocking chunk load in onServerFullChunkStatusChange");
                        check(!name.equals("onChunkLoadEvent"),
                            "i1392: onServerFullChunkStatusChange does not double-fire HOOK_CHUNK_LOAD/UNLOAD");
                        check(!name.equals("dispatchChunkGen") && !name.equals("runChunkGen"),
                            "i1392: onServerFullChunkStatusChange does not re-fire HOOK_CHUNK_GEN");
                        if (owner.equals("com/marrow/hostcore/ChunkIngestQueue") && name.equals("enqueueColumnUnload")) {
                            sawUnload = true;
                        }
                        if (owner.equals("com/marrow/hostcore/ChunkIngestQueue") && name.equals("isColumnActiveOrQueued")) {
                            sawActiveOrQueued = true;
                        }
                        if (name.equals("getChunkNow")) sawGetChunkNow = true;
                        if (name.equals("getFullStatus")) sawGetFullStatus = true;
                        if (owner.equals("com/marrow/mc264/Mc264Adapter") && name.equals("enqueueServerChunkForIngest")) {
                            sawEnqueue = true;
                        }
                    }
                }
            } else if (mn.equals("onLevelChunkSetLoaded")
                || mn.equals("enqueueServerChunkForIngest")
                || mn.equals("writeLevelSection")
                || mn.equals("runChunkGen")) {
                for (CodeElement ce : mm.code().get()) {
                    if (ce instanceof InvokeInstruction inv) {
                        String name = inv.name().stringValue();
                        if (name.equals("getFullStatus")) {
                            if (mn.equals("onLevelChunkSetLoaded")) setLoadedChecksStatus = true;
                            if (mn.equals("enqueueServerChunkForIngest")) enqChecksStatus = true;
                            if (mn.equals("writeLevelSection")) writeLvlChecksStatus = true;
                            if (mn.equals("runChunkGen")) runGenChecksStatus = true;
                        }
                        if (mn.equals("runChunkGen") && name.equals("enqueueColumnUnload")) {
                            runGenUnloads = true;
                        }
                    }
                }
            }
        }
        check(found, "i1392: public static Mc264Adapter.onServerFullChunkStatusChange present");
        check(sawUnload && sawActiveOrQueued && sawGetChunkNow && sawGetFullStatus && sawEnqueue,
            "i1392: onServerFullChunkStatusChange wires unload, active/queued guard, getChunkNow, getFullStatus, enqueue");
        check(setLoadedChecksStatus, "i1392: onLevelChunkSetLoaded checks getFullStatus");
        check(enqChecksStatus, "i1392: enqueueServerChunkForIngest checks getFullStatus");
        check(writeLvlChecksStatus, "i1392: writeLevelSection checks getFullStatus");
        check(runGenChecksStatus && runGenUnloads, "i1392: runChunkGen unloads chunk if below FULL");
        // Null-argument safety without an installed adapter (compile-only safe).
        Mc264Adapter.onServerFullChunkStatusChange(null, null, null);
    }

    private static final class FullChunkStatusMirrorRuntime {
        private static Integer queryHeightmapY(
            net.minecraft.server.MinecraftServer srv, Mc264Adapter ad, int dim, int x, int z
        ) {
            byte[] req = new byte[16];
            PlayerOpsCodec.putLe32(req, 0, dim);
            PlayerOpsCodec.putLe32(req, 4, x);
            PlayerOpsCodec.putLe32(req, 8, z);
            req[12] = (byte) ClientVfxCodec.HEIGHTMAP_WORLD_SURFACE;
            byte[] out = new byte[5];
            int rc = Mc264BiomeClimate.handleSyncCall(
                srv, ad, ClientVfxCodec.SYNC_OP_HEIGHTMAP_Y, req, req.length, out, out.length);
            check(rc == 5, "i1392: SYNC_OP_HEIGHTMAP_Y rc == 5");
            return out[0] == 1 ? Integer.valueOf(PlayerOpsCodec.le32(out, 1)) : null;
        }

        static void run() throws Exception {
            var FULL = net.minecraft.server.level.FullChunkStatus.FULL;
            var BLOCK_TICKING = net.minecraft.server.level.FullChunkStatus.BLOCK_TICKING;
            var ENTITY_TICKING = net.minecraft.server.level.FullChunkStatus.ENTITY_TICKING;
            var INACCESSIBLE = net.minecraft.server.level.FullChunkStatus.INACCESSIBLE;

            // Verify 26.4.1 ChunkLevel boundary: 33 == FULL, 34 == INACCESSIBLE and generationStatus < FULL.
            check(net.minecraft.server.level.ChunkLevel.fullStatus(33) == FULL
                && net.minecraft.server.level.ChunkLevel.generationStatus(33)
                    == net.minecraft.world.level.chunk.status.ChunkStatus.FULL,
                "i1392: ticket level 33 is FULL");
            var gen34 = net.minecraft.server.level.ChunkLevel.generationStatus(34);
            check(net.minecraft.server.level.ChunkLevel.fullStatus(34) == INACCESSIBLE
                && (gen34 == null || gen34.isBefore(net.minecraft.world.level.chunk.status.ChunkStatus.FULL)),
                "i1392: ticket level 34 is INACCESSIBLE and below ChunkStatus.FULL");

            var worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            var biomeLookup = worldLookup.lookupOrThrow(net.minecraft.core.registries.Registries.BIOME);
            var biomeReg = new net.minecraft.core.MappedRegistry<net.minecraft.world.level.biome.Biome>(
                net.minecraft.core.registries.Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
            var plains = biomeReg.register(
                net.minecraft.world.level.biome.Biomes.PLAINS,
                biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS).value(),
                net.minecraft.core.RegistrationInfo.BUILT_IN);
            biomeReg.freeze();
            var pcf = net.minecraft.world.level.chunk.PalettedContainerFactory.create(biomeReg);
            var regAccess = new net.minecraft.core.RegistryAccess.ImmutableRegistryAccess(List.of(biomeReg));

            Path tmp = Files.createTempDirectory("marrow-mc264-i1392-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true);
            Mc264Adapter adapter = new Mc264Adapter(rt);
            Field serverField = Mc264Adapter.class.getDeclaredField("server");
            serverField.setAccessible(true);
            Field ciqField = Mc264Adapter.class.getDeclaredField("chunkIngestQueue");
            ciqField.setAccessible(true);
            Field capsField = HostCoreRuntime.class.getDeclaredField("activeCapsMask");
            capsField.setAccessible(true);
            Field threadField = net.minecraft.server.MinecraftServer.class.getDeclaredField("serverThread");
            threadField.setAccessible(true);
            Field levelsField = net.minecraft.server.MinecraftServer.class.getDeclaredField("levels");
            levelsField.setAccessible(true);
            Method writeLvl = Mc264Adapter.class.getDeclaredMethod(
                "writeLevelSection",
                OffHeapRegion.class, net.minecraft.world.level.Level.class,
                int.class, int.class, int.class, int.class, int.class, boolean.class, int.class);
            writeLvl.setAccessible(true);

            adapter.install();
            try {
                Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
                Field uf = unsafeCls.getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                Object unsafe = uf.get(null);
                Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);

                var server = (net.minecraft.server.MinecraftServer)
                    alloc.invoke(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
                threadField.set(server, Thread.currentThread());

                var owCache = (SetBiomeRuntime.StubChunkCache)
                    alloc.invoke(unsafe, SetBiomeRuntime.StubChunkCache.class);
                owCache.loaded = new HashMap<>();
                var overworld = (SetBiomeRuntime.StubServerLevel)
                    alloc.invoke(unsafe, SetBiomeRuntime.StubServerLevel.class);
                overworld.srv = server;
                overworld.cache = owCache;
                overworld.pcf = pcf;
                overworld.regAccess = regAccess;
                overworld.dimKey = net.minecraft.world.level.Level.OVERWORLD;
                overworld.minY = -64;
                overworld.height = 384;

                var neCache = (SetBiomeRuntime.StubChunkCache)
                    alloc.invoke(unsafe, SetBiomeRuntime.StubChunkCache.class);
                neCache.loaded = new HashMap<>();
                var nether = (SetBiomeRuntime.StubServerLevel)
                    alloc.invoke(unsafe, SetBiomeRuntime.StubServerLevel.class);
                nether.srv = server;
                nether.cache = neCache;
                nether.pcf = pcf;
                nether.regAccess = regAccess;
                nether.dimKey = net.minecraft.world.level.Level.NETHER;
                nether.minY = 0;
                nether.height = 256;

                Map<Object, Object> levels = new LinkedHashMap<>();
                levels.put(net.minecraft.world.level.Level.OVERWORLD, overworld);
                levels.put(net.minecraft.world.level.Level.NETHER, nether);
                levelsField.set(server, levels);
                serverField.set(adapter, server);
                capsField.setLong(rt, HostAbi.CAP_WORLD_READ);

                ChunkIngestQueue ciq = (ChunkIngestQueue) ciqField.get(adapter);
                OffHeapRegion ring = rt.initChunkIngestRing(65536L);
                ChunkIngestQueue.FlaggedSectionWriter okWriter =
                    (r, d, sx, sy, sz, gen, pe, extra) -> ChunkIngestQueue.WriteOutcome.WRITTEN;

                // 1. Initial load at FULL (negative coords -3, -1): mirrored and heightmap_y is Some(64).
                var chunk = SetBiomeRuntime.newChunk(overworld, pcf, -3, -1, plains);
                var pos = chunk.getPos();
                chunk.getSection(chunk.getSectionIndex(63)).setBlockState(0, 63 & 15, 0, Blocks.STONE.defaultBlockState(), false);
                Heightmap.primeHeightmaps(chunk, java.util.EnumSet.of(Heightmap.Types.WORLD_SURFACE));
                var statusRef = new net.minecraft.server.level.FullChunkStatus[] { FULL };
                chunk.setFullStatus(() -> statusRef[0]);
                owCache.loaded.put(pos.pack(), chunk);

                Mc264Adapter.onLevelChunkSetLoaded(chunk, true);
                check(ciq.isColumnLoaded(0, -3, -1) && ciq.pendingSectionCount() == 24,
                    "i1392: setLoaded(true) at FULL queues 24 sections");
                ciq.drainFlagged(ring, 64, 64, List.of(), okWriter);
                check(ciq.emittedColumnCount() == 1 && ciq.isIdle() && ciq.isColumnActiveOrQueued(0, -3, -1),
                    "i1392: FULL chunk emitted to mirror");
                Integer hm0 = queryHeightmapY(server, adapter, 0, -48, -16);
                check(Integer.valueOf(64).equals(hm0),
                    "i1392: heightmap_y returns Some(64) for FULL chunk, got " + hm0);

                // 2. Transitions staying >= FULL do not re-enqueue or unload.
                for (var st : new net.minecraft.server.level.FullChunkStatus[] {
                    FULL, BLOCK_TICKING, ENTITY_TICKING, BLOCK_TICKING, FULL
                }) {
                    statusRef[0] = st;
                    Mc264Adapter.onServerFullChunkStatusChange(overworld, pos, st);
                    check(ciq.emittedColumnCount() == 1 && ciq.pendingSectionCount() == 0
                        && ciq.pendingUnloadCount() == 0,
                        "i1392: transition to " + st + " is a no-op while already mirrored");
                }

                // 3. Demotion FULL -> INACCESSIBLE without setLoaded(false): unloads from mirror.
                statusRef[0] = INACCESSIBLE;
                owCache.loaded.remove(pos.pack());
                check(queryHeightmapY(server, adapter, 0, -48, -16) == null,
                    "i1392: heightmap_y returns None once getChunkNow is null");
                Mc264Adapter.onServerFullChunkStatusChange(overworld, pos, INACCESSIBLE);
                check(!ciq.isColumnLoaded(0, -3, -1) && ciq.emittedColumnCount() == 0
                    && ciq.pendingUnloadCount() == 1,
                    "i1392: demotion to INACCESSIBLE queues mirror unload");
                int drainedUnload = ciq.drainFlagged(ring, 64, 64, List.of(), okWriter);
                check(drainedUnload == 1 && ciq.isIdle() && ciq.pendingUnloadCount() == 0,
                    "i1392: OP_UNLOAD_COLUMN drained cleanly");

                // 4. Stale FULL callback while getChunkNow is null or chunk is still INACCESSIBLE is ignored.
                Mc264Adapter.onServerFullChunkStatusChange(overworld, pos, FULL);
                check(!ciq.isColumnLoaded(0, -3, -1) && ciq.pendingSectionCount() == 0,
                    "i1392: stale FULL with null getChunkNow ignored");
                owCache.loaded.put(pos.pack(), chunk); // simulates stale 4-entry lastChunk cache
                Mc264Adapter.onServerFullChunkStatusChange(overworld, pos, FULL);
                check(!ciq.isColumnLoaded(0, -3, -1) && ciq.pendingSectionCount() == 0,
                    "i1392: stale FULL with INACCESSIBLE chunk ignored");
                Object skipOut = writeLvl.invoke(adapter, ring, overworld, 0, -3, 0, -1, 1, false, 0);
                check(skipOut == ChunkIngestQueue.WriteOutcome.SKIP,
                    "i1392: writeLevelSection skips INACCESSIBLE server chunk");

                // 5. Re-promotion INACCESSIBLE -> BLOCK_TICKING (direct jump, no setLoaded(true)).
                statusRef[0] = BLOCK_TICKING;
                Mc264Adapter.onServerFullChunkStatusChange(overworld, pos, BLOCK_TICKING);
                check(ciq.isColumnLoaded(0, -3, -1) && ciq.pendingSectionCount() == 24,
                    "i1392: re-promotion to BLOCK_TICKING re-queues 24 sections without setLoaded(true)");
                ciq.drainFlagged(ring, 64, 64, List.of(), okWriter);
                check(ciq.emittedColumnCount() == 1 && ciq.isIdle(),
                    "i1392: re-promoted chunk emitted");
                check(Integer.valueOf(64).equals(queryHeightmapY(server, adapter, 0, -48, -16)),
                    "i1392: heightmap_y returns Some(64) after re-promotion");

                // 6. Same-tick demote + re-promote keeps unload ahead of reload and finishes emitted.
                statusRef[0] = INACCESSIBLE;
                owCache.loaded.remove(pos.pack());
                Mc264Adapter.onServerFullChunkStatusChange(overworld, pos, INACCESSIBLE);
                statusRef[0] = FULL;
                owCache.loaded.put(pos.pack(), chunk);
                Mc264Adapter.onServerFullChunkStatusChange(overworld, pos, FULL);
                check(ciq.pendingUnloadCount() == 1 && ciq.pendingSectionCount() == 24,
                    "i1392: same-tick demote+re-promote keeps pending unload and queued sections");
                final boolean[] sawUnloadClearedBeforeWrite = { true };
                int total = ciq.drainFlagged(ring, 64, 64, List.of(), (r, d, sx, sy, sz, gen, pe, extra) -> {
                    if (ciq.pendingUnloadCount() != 0) sawUnloadClearedBeforeWrite[0] = false;
                    return ChunkIngestQueue.WriteOutcome.WRITTEN;
                });
                check(total == 25 && sawUnloadClearedBeforeWrite[0]
                    && ciq.emittedColumnCount() == 1 && ciq.isIdle(),
                    "i1392: same-tick demote+re-promote drains unload before 24 sections");

                // 7. Subsequent scheduleUnload -> setLoaded(false) after demotion does not double-unload.
                statusRef[0] = INACCESSIBLE;
                owCache.loaded.remove(pos.pack());
                Mc264Adapter.onServerFullChunkStatusChange(overworld, pos, INACCESSIBLE);
                ciq.drainFlagged(ring, 64, 64, List.of(), okWriter);
                Mc264Adapter.onLevelChunkSetLoaded(chunk, false);
                check(ciq.pendingUnloadCount() == 0 && ciq.emittedColumnCount() == 0 && ciq.isIdle(),
                    "i1392: setLoaded(false) after demotion emits no duplicate OP_UNLOAD_COLUMN");

                // 8. Premature setLoaded(true) drained while getChunkNow is null (all SKIP):
                //    not marked emitted, and recovered when onFullChunkStatusChange(FULL) fires.
                var early = SetBiomeRuntime.newChunk(overworld, pcf, 4, 5, plains);
                early.setFullStatus(() -> FULL);
                Mc264Adapter.onLevelChunkSetLoaded(early, true);
                ciq.drainFlagged(ring, 64, 64, List.of(),
                    (r, d, sx, sy, sz, gen, pe, extra) -> ChunkIngestQueue.WriteOutcome.SKIP);
                check(ciq.emittedColumnCount() == 0 && !ciq.isColumnActiveOrQueued(0, 4, 5),
                    "i1392: premature SKIP does not emit or lock out column");
                owCache.loaded.put(early.getPos().pack(), early);
                Mc264Adapter.onServerFullChunkStatusChange(overworld, early.getPos(), FULL);
                check(ciq.pendingSectionCount() == 24 && ciq.isColumnActiveOrQueued(0, 4, 5),
                    "i1392: onFullChunkStatusChange(FULL) recovers all-SKIPped column");
                ciq.drainFlagged(ring, 64, 64, List.of(), okWriter);
                check(ciq.emittedColumnCount() == 1, "i1392: recovered column emitted");

                // 9. setLoaded(true) when already INACCESSIBLE (ticket dropped before full task ran) is skipped.
                var dropped = SetBiomeRuntime.newChunk(overworld, pcf, 9, 9, plains);
                dropped.setFullStatus(() -> INACCESSIBLE);
                Mc264Adapter.onLevelChunkSetLoaded(dropped, true);
                check(!ciq.isColumnLoaded(0, 9, 9) && ciq.pendingSectionCount() == 0,
                    "i1392: setLoaded(true) at INACCESSIBLE does not enqueue");

                // 10. Nether (dim = -1) demote/re-promote and inactive CAP_WORLD_READ gate.
                var neChunk = SetBiomeRuntime.newChunk(nether, pcf, 1, -2, plains);
                var neStatus = new net.minecraft.server.level.FullChunkStatus[] { FULL };
                neChunk.setFullStatus(() -> neStatus[0]);
                neCache.loaded.put(neChunk.getPos().pack(), neChunk);
                Mc264Adapter.onServerFullChunkStatusChange(nether, neChunk.getPos(), ENTITY_TICKING);
                check(ciq.isColumnLoaded(-1, 1, -2) && ciq.pendingSectionCount() == 16,
                    "i1392: nether promotion queues 16 sections under dim=-1");
                neStatus[0] = INACCESSIBLE;
                Mc264Adapter.onServerFullChunkStatusChange(nether, neChunk.getPos(), INACCESSIBLE);
                check(!ciq.isColumnLoaded(-1, 1, -2) && ciq.pendingSectionCount() == 0
                    && ciq.pendingUnloadCount() == 0,
                    "i1392: demoting un-emitted nether column cancels pending sections without unload");
                capsField.setLong(rt, 0L);
                neStatus[0] = FULL;
                Mc264Adapter.onServerFullChunkStatusChange(nether, neChunk.getPos(), FULL);
                check(!ciq.isColumnLoaded(-1, 1, -2), "i1392: inactive CAP_WORLD_READ skips enqueue");
            } finally {
                serverField.set(adapter, null);
                capsField.setLong(rt, 0L);
                adapter.uninstall();
                rt.shutdown();
                SetBiomeRuntime.deleteRecursive(tmp);
            }
        }
    }

    private static void testIssue1695ConstantsAndSlices() {
        check(WorldGenCodec.SYNC_OP_WRITE_CHUNK_BIOMES == 714, "i1695: 714");
        check(WorldGenCodec.SYNC_OP_DIM_WORLDGEN_INFO == 715, "i1695: 715");
        check(WorldGenCodec.SYNC_OP_DIM_WORLDGEN_JSON == 716, "i1695: 716");
        check(WorldGenCodec.isWorldGenSyncOp(714) && WorldGenCodec.isWorldGenSyncOp(715) && WorldGenCodec.isWorldGenSyncOp(716), "i1695: 714..716 in range");
        check(WorldGenCodec.CHUNK_STAGE_NOISE == 3 && WorldGenCodec.CHUNK_STAGE_SURFACE == 4 && WorldGenCodec.CHUNK_STAGE_CARVE == 5, "i1695: stage ordinals");
        check(WorldGenCodec.WRITE_CHUNK_BIOMES_MAX_REQ_BYTES == 596, "i1695: max biome req 596");
        check(WorldGenCodec.DIM_WG_INFO_RESP_BYTES == 37, "i1695: info resp 37");
        check(WorldGenCodec.DIM_WG_JSON_RESP_HDR_BYTES + WorldGenCodec.DIM_WG_JSON_MAX_CHUNK_BYTES == 4096, "i1695: json chunk fits 4096 scratch");
        check(HostAbi.isHookWired(Long.numberOfTrailingZeros(HostAbi.HOOK_CHUNK_NOISE)), "i1695: HOOK_CHUNK_NOISE wired");
        check(HostAbi.isHookWired(Long.numberOfTrailingZeros(HostAbi.HOOK_CHUNK_SURFACE)), "i1695: HOOK_CHUNK_SURFACE wired");
        check(HostAbi.isHookWired(Long.numberOfTrailingZeros(HostAbi.HOOK_CHUNK_CARVE)), "i1695: HOOK_CHUNK_CARVE wired");
        check(Mc264StagedChunkGen.isTerrainStage(WorldGenCodec.CHUNK_STAGE_NOISE), "i1695: NOISE is terrain stage");
        check(Mc264StagedChunkGen.isTerrainStage(WorldGenCodec.CHUNK_STAGE_SURFACE), "i1695: SURFACE is terrain stage");
        check(Mc264StagedChunkGen.isTerrainStage(WorldGenCodec.CHUNK_STAGE_CARVE), "i1695: CARVE is terrain stage");
        check(!Mc264StagedChunkGen.isTerrainStage(WorldGenCodec.CHUNK_STAGE_RAW_GEN), "i1695: RAW_GEN not terrain stage");

        // Malformed / null-adapter sync calls fail closed.
        byte[] out = new byte[64];
        check(Mc264StagedChunkGen.syncWriteChunkBiomes(null, null, new byte[84], 84, out, 1) == -1, "i1695: biomes null ad");
        check(Mc264StagedChunkGen.syncDimWorldgenInfo(null, null, new byte[3], 3, out, 37) == -1, "i1695: info bad len");
        check(Mc264StagedChunkGen.syncDimWorldgenInfo(null, null, new byte[4], 4, out, 37) == 37 && out[0] == 0, "i1695: info null ad -> not found");
        byte[] jreq = new byte[16];
        jreq[4] = 4;
        check(Mc264StagedChunkGen.syncDimWorldgenJson(null, null, jreq, 16, out, 64) == -1, "i4209: json bad kind 4");
        jreq[4] = 3;
        check(Mc264StagedChunkGen.syncDimWorldgenJson(null, null, jreq, 16, out, 64) == 8 && PlayerOpsCodec.le32(out, 0) == -1, "i4209: json kind 3 null ad -> -1");
        jreq[4] = 0;
        check(Mc264StagedChunkGen.syncDimWorldgenJson(null, null, jreq, 16, out, 64) == 8 && PlayerOpsCodec.le32(out, 0) == -1, "i1695: json null ad -> -1");

        // Slice helper: probe (want=0), partial offset, past-EOF offset.
        byte[] sample = "{\"sea_level\":63}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        check(Mc264StagedChunkGen.copyDimWorldgenJsonSlice(sample, 0L, 0, out, 64) == 8, "i1695: probe rc=8");
        check(PlayerOpsCodec.le32(out, 0) == sample.length && PlayerOpsCodec.le32(out, 4) == 0, "i1695: probe total");
        check(Mc264StagedChunkGen.copyDimWorldgenJsonSlice(sample, 2L, 9, out, 64) == 17, "i1695: slice rc=17");
        check("sea_level".equals(new String(out, 8, 9, java.nio.charset.StandardCharsets.UTF_8)), "i1695: slice text");
        check(Mc264StagedChunkGen.copyDimWorldgenJsonSlice(sample, 999L, 16, out, 64) == 8 && PlayerOpsCodec.le32(out, 4) == 0, "i1695: past EOF");
    }

    private static final class Issue1695Runtime {
        static void run() {
            var regs = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            var biomeLookup = regs.lookupOrThrow(net.minecraft.core.registries.Registries.BIOME);
            var plains = biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS);
            var desert = biomeLookup.getOrThrow(net.minecraft.world.level.biome.Biomes.DESERT);
            var noiseLookup = regs.lookupOrThrow(net.minecraft.core.registries.Registries.NOISE_SETTINGS);
            var owSettings = noiseLookup.getOrThrow(net.minecraft.world.level.levelgen.NoiseGeneratorSettings.OVERWORLD);
            var bs = new net.minecraft.world.level.biome.FixedBiomeSource(plains);
            var gen = new net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator(bs, owSettings);

            // 1. encodeDimWorldgenInfo on real 26.4.1 Overworld NoiseBasedChunkGenerator.
            byte[] info = new byte[WorldGenCodec.DIM_WG_INFO_RESP_BYTES];
            Mc264StagedChunkGen.encodeDimWorldgenInfo(123456789L, gen, info);
            check(info[0] == 1, "i1695-rt: info found");
            check(PlayerOpsCodec.le64(info, 1) == 123456789L, "i1695-rt: seed");
            check(PlayerOpsCodec.le32(info, 9) == -64, "i1695-rt: min_y -64");
            check(PlayerOpsCodec.le32(info, 13) == 384, "i1695-rt: height 384");
            check(PlayerOpsCodec.le32(info, 17) == 63, "i1695-rt: sea_level 63");
            check(PlayerOpsCodec.le32(info, 21) == net.minecraft.world.level.block.Block.getId(
                net.minecraft.world.level.block.Blocks.WATER.defaultBlockState()), "i1695-rt: default fluid water");
            int flags = PlayerOpsCodec.le32(info, 25);
            check((flags & WorldGenCodec.DIM_WG_FLAG_NOISE_BASED) != 0, "i1695-rt: noise_based flag");
            check((flags & WorldGenCodec.DIM_WG_FLAG_AQUIFERS) != 0, "i1695-rt: aquifers flag");
            check(PlayerOpsCodec.le64(info, 29) == com.marrow.hostcore.Xxh64.hash("minecraft:overworld"), "i1695-rt: settings hash");

            // 2. Real RegistryOps JSON export via NoiseGeneratorSettings.DIRECT_CODEC, BiomeSource.CODEC, MaterialRule.DIRECT_CODEC.
            var ops = net.minecraft.resources.RegistryOps.create(com.mojang.serialization.JsonOps.INSTANCE, regs);
            var nsJson = net.minecraft.world.level.levelgen.NoiseGeneratorSettings.DIRECT_CODEC.encodeStart(ops, owSettings.value()).result();
            var bsJson = net.minecraft.world.level.biome.BiomeSource.CODEC.encodeStart(ops, bs).result();
            var mrJson = net.minecraft.world.level.levelgen.material.rule.MaterialRule.DIRECT_CODEC.encodeStart(ops, owSettings.value().materialRule().value()).result();
            check(nsJson.isPresent() && nsJson.get().toString().contains("\"sea_level\":63"), "i1695-rt: NoiseGeneratorSettings JSON");
            check(bsJson.isPresent() && bsJson.get().toString().contains("minecraft:plains"), "i1695-rt: BiomeSource JSON");
            check(mrJson.isPresent() && !mrJson.get().toString().isEmpty(), "i1695-rt: MaterialRule JSON");

            // 3. applyQuartBiomesToSection on real 26.4.1 LevelChunkSection (16x16x16 per-block) + ProtoChunk.NoiseBiomeChunk (4x4x4).
            var biomeReg = new net.minecraft.core.MappedRegistry<>(
                net.minecraft.core.registries.Registries.BIOME, com.mojang.serialization.Lifecycle.stable());
            var pRef = biomeReg.register(net.minecraft.world.level.biome.Biomes.PLAINS, plains.value(), net.minecraft.core.RegistrationInfo.BUILT_IN);
            var dRef = biomeReg.register(net.minecraft.world.level.biome.Biomes.DESERT, desert.value(), net.minecraft.core.RegistrationInfo.BUILT_IN);
            biomeReg.freeze();
            var regAccess = new net.minecraft.core.RegistryAccess.ImmutableRegistryAccess(List.of(biomeReg));
            var factory = net.minecraft.world.level.chunk.PalettedContainerFactory.create(regAccess);
            var heightAcc = net.minecraft.world.level.LevelHeightAccessor.create(-64, 384);
            var proto = new net.minecraft.world.level.chunk.ProtoChunk(
                new net.minecraft.world.level.ChunkPos(0, 0),
                net.minecraft.world.level.chunk.UpgradeData.EMPTY,
                heightAcc, factory, null);
            var staged = new Mc264StagedChunkGen.NoiseBiomes(proto);
            byte[] quart = new byte[WorldGenCodec.CHUNK_BIOME_QUART_VOL];
            for (int y = -4; y < 20; y++) {
                if (y == 19) quart[63] = (byte) WorldGenCodec.CHUNK_BIOME_UNCHANGED;
                staged.write(y, List.of(pRef), quart, 0);
            }
            check(!staged.commit(HostAbi.OUT_CANCEL_EVENT, proto, factory)
                && proto.getNoiseBiomeChunk() == null, "i2243-rt: missing quart discards staged field");
            java.util.Arrays.fill(quart, (byte) WorldGenCodec.CHUNK_BIOME_UNCHANGED);
            quart[63] = 0;
            staged.write(19, List.of(dRef), quart, 0);
            check(!staged.commit(0, proto, factory) && !staged.commit(-1, proto, factory)
                && proto.getNoiseBiomeChunk() == null, "i2243-rt: uncancelled or failed dispatch discards");
            check(staged.commit(HostAbi.OUT_CANCEL_EVENT, proto, factory)
                && proto.getNoiseBiomeChunk().getSection(19).get(3, 3, 3) == dRef
                && proto.getNoiseBiomeChunk().getSection(-4).get(0, 0, 0) == pRef
                && proto.getSection(23).getBiome(15, 15, 15) == pRef,
                "i2243-rt: commit publishes only noise quarts");
            proto.fillNoiseBiomesFromNoise(factory, (qx, qy, qz) -> pRef);
            var sec = proto.getSection(proto.getSectionIndexFromSectionY(4));
            byte[] idxs = new byte[WorldGenCodec.CHUNK_BIOME_QUART_VOL];
            java.util.Arrays.fill(idxs, (byte) WorldGenCodec.CHUNK_BIOME_UNCHANGED);
            idxs[0] = 1; // quart (0,0,0) -> desert
            idxs[63] = 1; // quart (3,3,3) -> desert
            Mc264StagedChunkGen.applyQuartBiomesToSection(sec, proto, 4, List.of(pRef, dRef), idxs, 0);
            check(sec.getBiome(0, 0, 0).is(net.minecraft.world.level.biome.Biomes.DESERT), "i1695-rt: (0,0,0) desert");
            check(sec.getBiome(3, 3, 3).is(net.minecraft.world.level.biome.Biomes.DESERT), "i1695-rt: (3,3,3) desert");
            check(sec.getBiome(4, 0, 0).is(net.minecraft.world.level.biome.Biomes.PLAINS), "i1695-rt: (4,0,0) unchanged plains");
            check(sec.getBiome(15, 15, 15).is(net.minecraft.world.level.biome.Biomes.DESERT), "i1695-rt: (15,15,15) desert");
            check(proto.getNoiseBiomeChunk().getSection(4).get(3, 3, 3).is(net.minecraft.world.level.biome.Biomes.DESERT), "i1695-rt: NoiseBiomeChunk updated");
            check(proto.getNoiseBiomeChunk().getSection(4).get(1, 0, 0).is(net.minecraft.world.level.biome.Biomes.PLAINS), "i1695-rt: NoiseBiomeChunk unchanged");

            // 4. encodeDimWorldgenJson through Mc264StagedChunkGen helper using FixedBiomeSource.
            byte[] bsBytes = Mc264StagedChunkGen.encodeDimWorldgenJson(
                new net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator(
                    new net.minecraft.world.level.biome.FixedBiomeSource(pRef), owSettings),
                regAccess, WorldGenCodec.DIM_WG_JSON_BIOME_SOURCE);
            check(bsBytes != null && new String(bsBytes, java.nio.charset.StandardCharsets.UTF_8).contains("minecraft:plains"),
                "i1695-rt: encodeDimWorldgenJson biome_source");
            byte[] brBytes = Mc264StagedChunkGen.encodeDimWorldgenJson(
                new net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator(
                    new net.minecraft.world.level.biome.FixedBiomeSource(pRef), owSettings),
                regAccess, WorldGenCodec.DIM_WG_JSON_BIOME_REGIONS);
            check(brBytes == null, "i4209-rt: encodeDimWorldgenJson biome_regions null when no plan");
        }
    }

    private static void testIssue1874BlockOutlineBoxesCodec() {
        check(WorldGenCodec.isWorldGenSyncOp(WorldGenCodec.SYNC_OP_BLOCK_OUTLINE_BOXES), "i1874: in range");
        check(WorldGenCodec.BLOCK_OUTLINE_BOXES_HC_REQ_BYTES == 24, "i1874: req bytes 24");
        check(WorldGenCodec.BLOCK_OUTLINE_MAX_BOXES == 256, "i1874: max boxes 256");
        byte[] out = new byte[128];
        byte[] req = new byte[24];
        PlayerOpsCodec.putLe32(req, 16, 4);
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_BLOCK_OUTLINE_BOXES, new byte[23], 23, out, out.length) == -1, "i1874: short");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_BLOCK_OUTLINE_BOXES, new byte[25], 25, out, out.length) == -1, "i1874: long");
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_BLOCK_OUTLINE_BOXES, req, 24, out, 3) == -1, "i1874: outCap 3");
        req[20] = 2;
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_BLOCK_OUTLINE_BOXES, req, 24, out, out.length) == -1, "i1874: bad side");
        req[20] = 0;
        req[22] = 1;
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_BLOCK_OUTLINE_BOXES, req, 24, out, out.length) == -1, "i1874: bad pad");
        req[22] = 0;
        // No client lookup / no server -> returns 4 bytes with total=0.
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_BLOCK_OUTLINE_BOXES, req, 24, out, out.length) == 4
            && PlayerOpsCodec.le32(out, 0) == 0, "i1874: client no lookup -> 0");
        req[20] = 1;
        check(Mc264StagedChunkGen.handleSyncCall(null, null, WorldGenCodec.SYNC_OP_BLOCK_OUTLINE_BOXES, req, 24, out, out.length) == 4
            && PlayerOpsCodec.le32(out, 0) == 0, "i1874: server null -> 0");
        check(Mc264BlockOps.encodeVoxelShapeBoxes(null, 4, out) == 4 && PlayerOpsCodec.le32(out, 0) == 0, "i1874: null shape -> 0");
    }

    private static final class Issue1874Runtime {
        static void run() {
            byte[] out = new byte[4 + 16 * 24];
            var empty = net.minecraft.world.level.EmptyBlockGetter.INSTANCE;
            var ctx = net.minecraft.world.phys.shapes.CollisionContext.empty();
            var pos = new net.minecraft.core.BlockPos(3, 64, 7);

            // Air -> 0 boxes.
            var airShape = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState().getShape(empty, pos, ctx);
            check(Mc264BlockOps.encodeVoxelShapeBoxes(airShape, 16, out) == 4 && PlayerOpsCodec.le32(out, 0) == 0, "i1874-rt: air empty");

            // Oak fence outline is height 1.0 (not 1.5 collision).
            var fenceShape = net.minecraft.world.level.block.Blocks.OAK_FENCE.defaultBlockState().getShape(empty, pos, ctx);
            int fn = Mc264BlockOps.encodeVoxelShapeBoxes(fenceShape, 16, out);
            check(fn == 28 && PlayerOpsCodec.le32(out, 0) == 1, "i1874-rt: fence 1 box");
            check(Float.intBitsToFloat(PlayerOpsCodec.le32(out, 4 + 16)) == 1.0f, "i1874-rt: fence outline maxY == 1.0");

            // Oak stairs -> 2 merged boxes; truncation to 1 or 0 still returns total == 2.
            var stairShape = net.minecraft.world.level.block.Blocks.OAK_STAIRS.defaultBlockState().getShape(empty, pos, ctx);
            int stTotal = stairShape.toAabbs().size();
            check(stTotal == 2, "i1874-rt: stairs toAabbs == 2");
            check(Mc264BlockOps.encodeVoxelShapeBoxes(stairShape, 0, out) == 4 && PlayerOpsCodec.le32(out, 0) == 2, "i1874-rt: stairs probe total 2");
            check(Mc264BlockOps.encodeVoxelShapeBoxes(stairShape, 1, out) == 28 && PlayerOpsCodec.le32(out, 0) == 2, "i1874-rt: stairs trunc 1 total 2");
            check(Mc264BlockOps.encodeVoxelShapeBoxes(stairShape, 16, out) == 52 && PlayerOpsCodec.le32(out, 0) == 2, "i1874-rt: stairs full 2");

            // Poppy includes BlockState.getOffset(pos).
            var poppy = net.minecraft.world.level.block.Blocks.POPPY.defaultBlockState();
            var off = poppy.getOffset(pos);
            var poppyShape = poppy.getShape(empty, pos, ctx);
            check(Mc264BlockOps.encodeVoxelShapeBoxes(poppyShape, 16, out) == 28 && PlayerOpsCodec.le32(out, 0) == 1, "i1874-rt: poppy 1 box");
            float minX = Float.intBitsToFloat(PlayerOpsCodec.le32(out, 4));
            float minZ = Float.intBitsToFloat(PlayerOpsCodec.le32(out, 12));
            check(Math.abs(minX - (float) (5.0 / 16.0 + off.x)) < 1.0e-5f
                && Math.abs(minZ - (float) (5.0 / 16.0 + off.z)) < 1.0e-5f, "i1874-rt: poppy includes getOffset");
        }
    }
    private static void testIssue2243NoiseBiomesAndBiomeBatch() {
        check(HostAbi.isHookWired(56) && HostAbi.HOOK_CHUNK_NOISE_BIOMES == (1L << 56)
            && HostAbi.HOOK_ACTIVE_COUNT == 57
            && WorldGenCodec.CHUNK_STAGE_NOISE_BIOMES == 6
            && WorldGenCodec.SYNC_OP_WRITE_CHUNK_BIOMES_BATCH == 726
            && WorldGenCodec.CHUNK_BIOME_BATCH_MAX_SECTIONS == 256
            && WorldGenCodec.CHUNK_BIOME_BATCH_MAX_REQ_BYTES == 149_520,
            "i2243: hook 56 and biome batch constants");

        // Empty (count=0), reserved != 0, and count=257 rejected.
        byte[] hdr = new byte[WorldGenCodec.WRITE_CHUNK_BIOMES_BATCH_REQ_HDR_BYTES];
        check(WorldGenCodec.validateChunkBiomesBatchRequest(hdr, hdr.length) < 0, "i2243: empty batch rejected");
        hdr[12] = 1; hdr[13] = 1; // 257
        check(WorldGenCodec.validateChunkBiomesBatchRequest(hdr, hdr.length) < 0, "i2243: 257 rejected");

        // Mixed uniform + paletted (16 + 16 + 88 = 120 B).
        var batch = java.nio.ByteBuffer.allocate(120).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        batch.position(12);
        batch.putShort((short) 2).putShort((short) 0);
        batch.putInt(-4).put((byte) 1).put((byte) WorldGenCodec.BIOME_REC_FLAG_UNIFORM).putShort((short) 0).putLong(1L);
        batch.putInt(19).put((byte) 2).put((byte) 0).putShort((short) 0).putLong(1L).putLong(2L).put(new byte[64]);
        batch.put(119, (byte) WorldGenCodec.CHUNK_BIOME_UNCHANGED);
        byte[] raw = batch.array();
        check(WorldGenCodec.validateChunkBiomesBatchRequest(raw, 120) == 2, "i2243: mixed batch valid");
        byte[] out = new byte[1];
        check(Mc264StagedChunkGen.handleSyncCall(
            null, null, WorldGenCodec.SYNC_OP_WRITE_CHUNK_BIOMES_BATCH, raw, 120, out, 1) == 1
            && out[0] == 0, "i2243: valid batch with null adapter returns ok=0");
        for (int len = 0; len < 120; len++) {
            check(WorldGenCodec.validateChunkBiomesBatchRequest(raw, len) < 0, "i2243: truncated len=" + len);
        }
        byte[] trail = java.util.Arrays.copyOf(raw, 121);
        check(WorldGenCodec.validateChunkBiomesBatchRequest(trail, 121) < 0, "i2243: trailing byte rejected");
        // Zero biome hash rejected during validation (parity with Blood).
        byte[] zeroHash = raw.clone();
        java.util.Arrays.fill(zeroHash, 24, 32, (byte) 0);
        check(WorldGenCodec.validateChunkBiomesBatchRequest(zeroHash, 120) < 0, "i2243: zero biome hash rejected");
        check(Mc264StagedChunkGen.handleSyncCall(
            null, null, WorldGenCodec.SYNC_OP_WRITE_CHUNK_BIOMES_BATCH, zeroHash, 120, out, 1) < 0,
            "i2243: handleSyncCall rejects zero biome hash");
        // Non-zero header reserved rejected.
        byte[] badRsv = raw.clone();
        badRsv[14] = 1;
        check(WorldGenCodec.validateChunkBiomesBatchRequest(badRsv, 120) < 0, "i2243: header reserved rejected");
        // Out-of-range index and duplicate sec_y rejected.
        byte[] badIdx = raw.clone();
        badIdx[119] = 2;
        check(WorldGenCodec.validateChunkBiomesBatchRequest(badIdx, 120) < 0, "i2243: invalid index rejected");
        byte[] dupY = raw.clone();
        System.arraycopy(dupY, 16, dupY, 32, 4);
        check(WorldGenCodec.validateChunkBiomesBatchRequest(dupY, 120) < 0, "i2243: duplicate sec_y rejected");

        // 256-section uniform batch (4,112 B).
        var b256 = java.nio.ByteBuffer.allocate(16 + 256 * 16).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b256.position(12);
        b256.putShort((short) 256).putShort((short) 0);
        for (int i = 0; i < 256; i++) {
            b256.putInt(-128 + i).put((byte) 1).put((byte) WorldGenCodec.BIOME_REC_FLAG_UNIFORM).putShort((short) 0).putLong(9L);
        }
        check(WorldGenCodec.validateChunkBiomesBatchRequest(b256.array(), b256.capacity()) == 256,
            "i2243: 256-section uniform batch valid");
    }
    private static void testIssue2231UniformAndBatchChunkSections() throws Exception {
        byte[] out = new byte[1];
        // 1. Single-section uniform 28 B wire rejection with null adapter / malformed lengths.
        check(Mc264StagedChunkGen.handleSyncCall(
            null, null, WorldGenCodec.SYNC_OP_WRITE_CHUNK_SECTION, new byte[27], 27, out, 1) < 0,
            "i2231: 27 B single rejected");
        check(Mc264StagedChunkGen.handleSyncCall(
            null, null, WorldGenCodec.SYNC_OP_WRITE_CHUNK_SECTION, new byte[29], 29, out, 1) < 0,
            "i2231: 29 B single rejected");

        // 2. Batch wire validation: empty, 24-section, 254-section, mixed uniform+paletted, and rejections.
        byte[] emptyBatch = new byte[WorldGenCodec.WRITE_CHUNK_SECTIONS_BATCH_REQ_HDR_BYTES];
        check(WorldGenCodec.validateChunkSectionsBatchRequest(emptyBatch, emptyBatch.length) == 0,
            "i2231: empty batch valid");
        check(Mc264StagedChunkGen.handleSyncCall(
            null, null, WorldGenCodec.SYNC_OP_WRITE_CHUNK_SECTIONS_BATCH, emptyBatch, emptyBatch.length, out, 1) == 1
            && out[0] == 0, "i2231: valid empty batch outside stage returns ok=0");
        emptyBatch[18] = 1; // reserved != 0
        check(WorldGenCodec.validateChunkSectionsBatchRequest(emptyBatch, emptyBatch.length) < 0,
            "i2231: non-zero reserved rejected");
        emptyBatch[18] = 0;
        emptyBatch[12] = (byte) WorldGenCodec.SEC_BATCH_FLAG_UNIFORM; // invalid chunk_flags
        check(WorldGenCodec.validateChunkSectionsBatchRequest(emptyBatch, emptyBatch.length) < 0,
            "i2231: invalid chunk_flags rejected");

        // 254-section uniform batch (-127..126).
        int n254 = 254;
        byte[] b254 = new byte[20 + n254 * 12];
        b254[12] = (byte) WorldGenCodec.SEC_FLAG_PRIME_HEIGHTMAPS_NOW;
        b254[16] = (byte) (n254 & 0xFF);
        b254[17] = (byte) ((n254 >>> 8) & 0xFF);
        for (int s = 0; s < n254; s++) {
            int off = 20 + s * 12;
            int sy = -127 + s;
            b254[off] = (byte) sy;
            b254[off + 1] = (byte) (sy >>> 8);
            b254[off + 2] = (byte) (sy >>> 16);
            b254[off + 3] = (byte) (sy >>> 24);
            b254[off + 4] = (byte) WorldGenCodec.SEC_BATCH_FLAG_UNIFORM;
            b254[off + 6] = 1; // palette_len = 1
            b254[off + 8] = 1; // state_id = 1
        }
        check(WorldGenCodec.validateChunkSectionsBatchRequest(b254, b254.length) == 254,
            "i2231: 254-section uniform batch valid");
        check(WorldGenCodec.validateChunkSectionsBatchRequest(b254, b254.length - 1) < 0,
            "i2231: truncated batch rejected");
        byte[] b254Trail = java.util.Arrays.copyOf(b254, b254.length + 1);
        check(WorldGenCodec.validateChunkSectionsBatchRequest(b254Trail, b254Trail.length) < 0,
            "i2231: trailing byte rejected");
        // Duplicate sec_y rejected.
        byte[] bDup = b254.clone();
        System.arraycopy(bDup, 20, bDup, 32, 4);
        check(WorldGenCodec.validateChunkSectionsBatchRequest(bDup, bDup.length) < 0,
            "i2231: duplicate sec_y rejected");
        // UNIFORM with palette_len = 2 rejected.
        byte[] bBadPal = b254.clone();
        bBadPal[26] = 2;
        check(WorldGenCodec.validateChunkSectionsBatchRequest(bBadPal, bBadPal.length) < 0,
            "i2231: uniform palette_len != 1 rejected");
        // 257 sections rejected.
        byte[] b257 = new byte[20];
        b257[16] = 1;
        b257[17] = 1;
        check(WorldGenCodec.validateChunkSectionsBatchRequest(b257, b257.length) < 0,
            "i2231: 257 sections rejected");

        // Mixed uniform + paletted (with CHUNK_SECTION_UNCHANGED and out-of-range index rejection).
        byte[] mixed = new byte[20 + 12 + 8 + 8 + 8192];
        mixed[16] = 2;
        mixed[20] = -4; mixed[21] = -1; mixed[22] = -1; mixed[23] = -1;
        mixed[24] = (byte) WorldGenCodec.SEC_BATCH_FLAG_UNIFORM;
        mixed[26] = 1;
        mixed[32] = 0; // sec_y = 0
        mixed[38] = 2; // palette_len = 2
        int idxOff = 48;
        java.util.Arrays.fill(mixed, idxOff, idxOff + 8192, (byte) 0xFF); // CHUNK_SECTION_UNCHANGED
        mixed[idxOff] = 1; mixed[idxOff + 1] = 0;
        check(WorldGenCodec.validateChunkSectionsBatchRequest(mixed, mixed.length) == 2,
            "i2231: mixed batch valid");
        mixed[idxOff + 2] = 2; mixed[idxOff + 3] = 0; // out of range
        check(WorldGenCodec.validateChunkSectionsBatchRequest(mixed, mixed.length) < 0,
            "i2231: out-of-range palette index rejected");
        check(Mc264StagedChunkGen.handleSyncCall(
            null, null, WorldGenCodec.SYNC_OP_WRITE_CHUNK_SECTIONS_BATCH, mixed, mixed.length, out, 1) < 0,
            "i2231: handleSyncCall rejects malformed batch");

        // #3427: compact INDICES_U8 and SPARSE batch records + strict rejections.
        byte[] u8Batch = new byte[20 + 8 + 8 + 4096];
        u8Batch[16] = 1;
        u8Batch[24] = (byte) WorldGenCodec.SEC_BATCH_FLAG_INDICES_U8;
        u8Batch[26] = 2; // palette_len = 2
        java.util.Arrays.fill(u8Batch, 36, 36 + 4096, (byte) 0xFF);
        u8Batch[36] = 1;
        check(WorldGenCodec.validateChunkSectionsBatchRequest(u8Batch, u8Batch.length) == 1,
            "i3427: dense u8 batch valid");
        u8Batch[37] = 2; // out of range
        check(WorldGenCodec.validateChunkSectionsBatchRequest(u8Batch, u8Batch.length) < 0,
            "i3427: dense u8 OOB index rejected");
        u8Batch[37] = 0;
        u8Batch[24] = (byte) (WorldGenCodec.SEC_BATCH_FLAG_INDICES_U8 | WorldGenCodec.SEC_BATCH_FLAG_SPARSE);
        check(WorldGenCodec.validateChunkSectionsBatchRequest(u8Batch, u8Batch.length) < 0,
            "i3427: combined encoding flags rejected");
        byte[] u8TooBigPal = new byte[20 + 8 + 256 * 4 + 4096];
        u8TooBigPal[16] = 1;
        u8TooBigPal[24] = (byte) WorldGenCodec.SEC_BATCH_FLAG_INDICES_U8;
        u8TooBigPal[27] = 1; // palette_len = 256
        check(WorldGenCodec.validateChunkSectionsBatchRequest(u8TooBigPal, u8TooBigPal.length) < 0,
            "i3427: dense u8 palette_len 256 rejected");

        byte[] spBatch = new byte[20 + 8 + 4 + 2 + 2 * 4];
        spBatch[16] = 1;
        spBatch[24] = (byte) WorldGenCodec.SEC_BATCH_FLAG_SPARSE;
        spBatch[26] = 1; // palette_len = 1
        spBatch[32] = 2; // edit_count = 2
        spBatch[34] = 5; // local_idx = 5, pal_idx = 0
        spBatch[38] = 9; // local_idx = 9, pal_idx = 0
        check(WorldGenCodec.validateChunkSectionsBatchRequest(spBatch, spBatch.length) == 1,
            "i3427: sparse batch valid");
        check(WorldGenCodec.validateChunkSectionsBatchRequest(spBatch, spBatch.length - 1) < 0,
            "i3427: truncated sparse batch rejected");
        spBatch[38] = 5; // duplicate local_idx
        check(WorldGenCodec.validateChunkSectionsBatchRequest(spBatch, spBatch.length) < 0,
            "i3427: duplicate sparse local_idx rejected");
        spBatch[38] = 3; // unsorted local_idx
        check(WorldGenCodec.validateChunkSectionsBatchRequest(spBatch, spBatch.length) < 0,
            "i3427: unsorted sparse local_idx rejected");
        spBatch[38] = 0; spBatch[39] = 0x10; // local_idx = 4096
        check(WorldGenCodec.validateChunkSectionsBatchRequest(spBatch, spBatch.length) < 0,
            "i3427: OOB sparse local_idx rejected");
        spBatch[38] = 9; spBatch[39] = 0;
        spBatch[40] = 1; // pal_idx = 1 >= 1
        check(WorldGenCodec.validateChunkSectionsBatchRequest(spBatch, spBatch.length) < 0,
            "i3427: OOB sparse pal_idx rejected");
        spBatch[40] = (byte) 0xFF; spBatch[41] = (byte) 0xFF; // sentinel disallowed in sparse
        check(WorldGenCodec.validateChunkSectionsBatchRequest(spBatch, spBatch.length) < 0,
            "i3427: sentinel sparse pal_idx rejected");
        byte[] spEmpty = new byte[20 + 8 + 2];
        spEmpty[16] = 1;
        spEmpty[24] = (byte) WorldGenCodec.SEC_BATCH_FLAG_SPARSE;
        check(WorldGenCodec.validateChunkSectionsBatchRequest(spEmpty, spEmpty.length) == 1,
            "i3427: empty sparse batch valid");

        // 3. Bytecode invariants on syncWriteChunkSectionsBatch and applyUniformSection.
        ClassModel scg = readClassModel("com/marrow/mc264/Mc264StagedChunkGen.class");
        boolean foundBatch = false;
        boolean foundUniform = false;
        int batchPrimeCalls = 0;
        int batchMarkUnsaved = -1;
        int batchMarkDirty = -1;
        boolean batchImposter = false;
        boolean uniformUsesRecreate = false;
        boolean uniformConstructsSection = false;
        for (MethodModel mm : scg.methods()) {
            String mn = mm.methodName().stringValue();
            if (mm.code().isEmpty()) continue;
            if (mn.equals("syncWriteChunkSectionsBatch")) {
                foundBatch = true;
                int idx = 0;
                for (CodeElement ce : mm.code().get()) {
                    if (ce instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        check(!owner.startsWith("java/lang/reflect/"), "i2231: no reflection in batch");
                        check(!name.equals("getChunk") && !name.equals("getChunkAt"), "i2231: no sync chunk load in batch");
                        check(!name.equals("onLevelChunkBlockChanged") && !name.equals("recordBlockChange"),
                            "i2231: batch does not emit block_change_ring");
                        if (name.equals("primeHeightmapsFor")) batchPrimeCalls++;
                        if (name.equals("markUnsaved") && batchMarkUnsaved < 0) batchMarkUnsaved = idx;
                        if (owner.equals("com/marrow/mc264/Mc264Adapter") && name.equals("markServerSectionDirty")
                            && batchMarkDirty < 0) batchMarkDirty = idx;
                        if (owner.equals("net/minecraft/world/level/chunk/ImposterProtoChunk") && name.equals("getWrapped")) {
                            batchImposter = true;
                        }
                        idx++;
                    }
                }
            } else if (mn.equals("applyUniformSection")) {
                foundUniform = true;
                for (CodeElement ce : mm.code().get()) {
                    if (ce instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        check(!owner.startsWith("java/lang/reflect/"), "i2231: no reflection in applyUniformSection");
                        if (owner.equals("net/minecraft/world/level/chunk/PalettedContainer") && name.equals("recreate")) {
                            uniformUsesRecreate = true;
                        }
                        if (owner.equals("net/minecraft/world/level/chunk/LevelChunkSection") && name.equals("<init>")) {
                            uniformConstructsSection = true;
                        }
                    }
                }
            }
        }
        check(foundBatch && batchPrimeCalls == 1, "i2231: batch primes heightmaps once");
        check(batchMarkUnsaved >= 0 && batchMarkDirty > batchMarkUnsaved && batchImposter,
            "i2231: batch marks dirty after markUnsaved and unwraps ImposterProtoChunk");
        check(foundUniform && uniformUsesRecreate && uniformConstructsSection,
            "i2231: applyUniformSection uses O(1) PalettedContainer.recreate + LevelChunkSection.<init>");
    }
    private static void testIssue2159GenCellReservations() throws Exception {
        Mc264GenCellReservations.reset();
        try {
            // Codec validation & outside-stage fail-closed (returns rc=1, ok=0, no error).
            byte[] out = new byte[WorldGenCodec.GEN_CELL_READ_RESP_BYTES];
            check(Mc264StagedChunkGen.handleSyncCall(
                null, null, WorldGenCodec.SYNC_OP_RESERVE_GENERATION_CELLS, new byte[10], 10, out, 1) < 0,
                "i2159: short reserve req rejected");
            check(Mc264StagedChunkGen.handleSyncCall(
                null, null, WorldGenCodec.SYNC_OP_RESERVED_GENERATION_CELLS, new byte[8], 8, out, out.length) < 0,
                "i2159: short read req rejected");
            check(Mc264StagedChunkGen.handleSyncCall(
                null, null, WorldGenCodec.SYNC_OP_RESERVED_GENERATION_CELLS, new byte[16], 16, out, 512) < 0,
                "i2159: small read out rejected");
            byte[] rreq = new byte[WorldGenCodec.GEN_CELL_RESERVE_HC_REQ_BYTES];
            check(Mc264StagedChunkGen.handleSyncCall(
                null, null, WorldGenCodec.SYNC_OP_RESERVE_GENERATION_CELLS, rreq, rreq.length, out, 1) == 1
                && out[0] == 0, "i2159: reserve outside stage returns ok=0");
            check(Mc264StagedChunkGen.handleSyncCall(
                null, null, WorldGenCodec.SYNC_OP_RESERVED_GENERATION_CELLS, new byte[16], 16, out, out.length) == 1
                && out[0] == 0, "i2159: read outside stage returns ok=0");

            // All-zero claim does not allocate.
            long[] zero = new long[64];
            long[] got = new long[64];
            check(Mc264GenCellReservations.reserveUnchecked(1, 0, 0, 0, 4, zero), "i2159: zero claim ok");
            check(Mc264GenCellReservations.trackedChunkCount() == 0
                && Mc264GenCellReservations.trackedSectionCount() == 0
                && !Mc264GenCellReservations.hasAny(), "i2159: zero claim no-alloc");

            // Two slots, same-slot merge, atomic cross-slot overlap rejection, clearSlot, releaseChunk.
            long[] m1 = new long[64];
            m1[0] = 0b0011L;
            long[] m1b = new long[64];
            m1b[0] = 0b0110L;
            check(Mc264GenCellReservations.reserveUnchecked(1, 0, 2, 3, 4, m1), "i2159: slot 1 claim");
            check(Mc264GenCellReservations.reserveUnchecked(1, 0, 2, 3, 4, m1b), "i2159: slot 1 merge");
            long[] m2Bad = new long[64];
            m2Bad[0] = 0b1001L; // bit 0 conflicts with slot 1, bit 3 must not leak
            check(!Mc264GenCellReservations.reserveUnchecked(2, 0, 2, 3, 4, m2Bad), "i2159: slot 2 overlap rejected");
            Mc264GenCellReservations.readUnchecked(0, 2, 3, 4, got);
            check(got[0] == 0b0111L, "i2159: atomic reject left mask 0b0111");
            long[] m2Ok = new long[64];
            m2Ok[0] = 0b1000L;
            m2Ok[63] = 1L << 63;
            check(Mc264GenCellReservations.reserveUnchecked(2, 0, 2, 3, 4, m2Ok), "i2159: slot 2 disjoint ok");
            Mc264GenCellReservations.readUnchecked(0, 2, 3, 4, got);
            check(got[0] == 0b1111L && got[63] == (1L << 63), "i2159: union matches");
            Mc264GenCellReservations.readUnchecked(0, 2, 3, 5, got);
            check(got[0] == 0L && got[63] == 0L, "i2159: unclaimed section is zeros");

            Mc264GenCellReservations.clearSlot(1);
            Mc264GenCellReservations.readUnchecked(0, 2, 3, 4, got);
            check(got[0] == 0b1000L && got[63] == (1L << 63), "i2159: clearSlot kept slot 2");
            Mc264GenCellReservations.releaseChunk(0, 2, 3);
            check(Mc264GenCellReservations.trackedChunkCount() == 0
                && Mc264GenCellReservations.trackedSectionCount() == 0
                && !Mc264GenCellReservations.hasAny(), "i2159: releaseChunk cleared counters");

            // #3094: single-owner mask isolation, stay-single on merge/rejected overlap, promote on 2nd owner, sole clear.
            long[] iso = new long[64];
            iso[0] = 0b0001L;
            check(Mc264GenCellReservations.reserveUnchecked(3, 0, 7, 8, 1, iso), "i3094: sole claim");
            iso[0] = 0xFFFFL; // mutate caller array after claim
            Mc264GenCellReservations.readUnchecked(0, 7, 8, 1, got);
            check(got[0] == 0b0001L, "i3094: caller input isolated");
            check(Mc264GenCellReservations.isSingleOwner(0, 7, 8, 1), "i3094: stays single-owner");
            long[] isoMerge = new long[64];
            isoMerge[0] = 0b0010L;
            check(Mc264GenCellReservations.reserveUnchecked(3, 0, 7, 8, 1, isoMerge), "i3094: sole merge");
            check(!Mc264GenCellReservations.reserveUnchecked(4, 0, 7, 8, 1, isoMerge), "i3094: overlap rejected");
            check(Mc264GenCellReservations.isSingleOwner(0, 7, 8, 1), "i3094: still single-owner after merge/reject");
            Mc264GenCellReservations.clearSlot(4); // unrelated slot leaves sole owner intact
            check(Mc264GenCellReservations.trackedSectionCount() == 1, "i3094: unrelated clearSlot keeps section");
            Mc264GenCellReservations.clearSlot(3);
            check(Mc264GenCellReservations.trackedSectionCount() == 0
                && Mc264GenCellReservations.trackedChunkCount() == 0, "i3094: sole clearSlot drops section+chunk");
            check(Mc264GenCellReservations.reserveUnchecked(3, 0, 7, 8, 1, isoMerge), "i3094: reclaim");
            long[] iso2 = new long[64];
            iso2[0] = 0b0100L;
            check(Mc264GenCellReservations.reserveUnchecked(4, 0, 7, 8, 1, iso2), "i3094: promote 2nd owner");
            check(!Mc264GenCellReservations.isSingleOwner(0, 7, 8, 1), "i3094: promoted to multi-owner");
            Mc264GenCellReservations.releaseChunk(0, 7, 8);

            // #3095: per-slot section counts, unrelated clearSlot skip, slot reuse, and concurrent claim+clear.
            Mc264GenCellReservations.reset();
            long[] s0m = new long[64];
            s0m[0] = 1L;
            long[] s1m = new long[64];
            s1m[0] = 2L;
            check(Mc264GenCellReservations.reserveUnchecked(0, 0, 10, 10, 0, s0m), "i3095: s0 claim");
            check(Mc264GenCellReservations.reserveUnchecked(0, 0, 10, 10, 0, s0m), "i3095: s0 merge");
            check(!Mc264GenCellReservations.reserveUnchecked(1, 0, 10, 10, 0, s0m), "i3095: s1 overlap");
            check(Mc264GenCellReservations.trackedSlotSectionCount(0) == 1
                && Mc264GenCellReservations.trackedSlotSectionCount(1) == 0, "i3095: counts after merge/reject");
            Mc264GenCellReservations.clearSlot(1);
            check(Mc264GenCellReservations.trackedSectionCount() == 1
                && Mc264GenCellReservations.trackedSlotSectionCount(0) == 1, "i3095: empty slot clear no-op");
            check(Mc264GenCellReservations.reserveUnchecked(1, 0, 10, 10, 0, s1m), "i3095: s1 disjoint");
            check(Mc264GenCellReservations.trackedSlotSectionCount(1) == 1, "i3095: s1 count=1");
            Mc264GenCellReservations.releaseChunk(0, 10, 10);
            check(Mc264GenCellReservations.trackedSlotSectionCount(0) == 0
                && Mc264GenCellReservations.trackedSlotSectionCount(1) == 0, "i3095: releaseChunk decrements all");
            // Reuse slot 1 after release and test concurrent reserve/clearSlot consistency.
            check(Mc264GenCellReservations.reserveUnchecked(1, 0, 11, 11, 0, s1m), "i3095: s1 reuse");
            Mc264GenCellReservations.clearSlot(1);
            check(Mc264GenCellReservations.trackedSlotSectionCount(1) == 0
                && Mc264GenCellReservations.trackedSectionCount() == 0, "i3095: s1 cleared");
            java.util.concurrent.ExecutorService rpool = java.util.concurrent.Executors.newFixedThreadPool(4);
            java.util.List<java.util.concurrent.Future<?>> rfuts = new java.util.ArrayList<>();
            for (int t = 0; t < 32; t++) {
                final int cx = t;
                rfuts.add(rpool.submit(() -> Mc264GenCellReservations.reserveUnchecked(5, 0, cx, 0, 0, s0m)));
                rfuts.add(rpool.submit(() -> { Mc264GenCellReservations.clearSlot(5); return null; }));
            }
            for (java.util.concurrent.Future<?> f : rfuts) f.get();
            rpool.shutdownNow();
            Mc264GenCellReservations.clearSlot(5);
            check(Mc264GenCellReservations.trackedSlotSectionCount(5) == 0
                && Mc264GenCellReservations.trackedSectionCount() == 0
                && Mc264GenCellReservations.trackedChunkCount() == 0, "i3095: concurrent clearSlot drained cleanly");

            // #3096: randomized parity of subtractive union clearing against full recomputed union.
            Mc264GenCellReservations.reset();
            java.util.SplittableRandom rng = new java.util.SplittableRandom(0x3096L);
            long[][] ref = new long[16][64];
            long[] expectedUnion = new long[64];
            for (int step = 0; step < 200; step++) {
                int sl = rng.nextInt(16);
                if (rng.nextInt(3) == 0) {
                    Mc264GenCellReservations.clearSlot(sl);
                    java.util.Arrays.fill(ref[sl], 0L);
                } else {
                    long[] cand = new long[64];
                    int w = rng.nextInt(4);
                    cand[w] = 1L << rng.nextInt(16);
                    boolean conflict = false;
                    for (int o = 0; o < 16; o++) {
                        if (o != sl && (ref[o][w] & cand[w]) != 0L) { conflict = true; break; }
                    }
                    boolean ok = Mc264GenCellReservations.reserveUnchecked(sl, 0, 50, 50, 2, cand);
                    check(ok == !conflict, "i3096: step " + step + " reserve parity");
                    if (ok) ref[sl][w] |= cand[w];
                }
                java.util.Arrays.fill(expectedUnion, 0L);
                for (int o = 0; o < 16; o++) {
                    for (int w = 0; w < 64; w++) expectedUnion[w] |= ref[o][w];
                }
                Mc264GenCellReservations.readUnchecked(0, 50, 50, 2, got);
                check(java.util.Arrays.equals(got, expectedUnion), "i3096: step " + step + " union parity");
            }
            Mc264GenCellReservations.reset();

            // Multi-threaded determinism across forward & reversed chunk orders and worker counts 1, 2, 4, 8.
            int numChunks = 64;
            for (int workers : new int[] { 1, 2, 4, 8 }) {
                for (boolean reverse : new boolean[] { false, true }) {
                    Mc264GenCellReservations.reset();
                    java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(workers);
                    java.util.List<java.util.concurrent.Future<?>> futs = new java.util.ArrayList<>(numChunks);
                    for (int idx = 0; idx < numChunks; idx++) {
                        final int c = reverse ? (numChunks - 1 - idx) : idx;
                        futs.add(pool.submit(() -> {
                            long[] a = new long[64];
                            a[c & 63] = 0x0FL;
                            long[] b = new long[64];
                            b[c & 63] = 0xF0L;
                            long[] conflict = new long[64];
                            conflict[c & 63] = 0x101L;
                            if (!Mc264GenCellReservations.reserveUnchecked(1, 0, c, 0, 4, a)) {
                                throw new AssertionError("slot 1 failed c=" + c);
                            }
                            if (Mc264GenCellReservations.reserveUnchecked(2, 0, c, 0, 4, conflict)) {
                                throw new AssertionError("conflict accepted c=" + c);
                            }
                            if (!Mc264GenCellReservations.reserveUnchecked(2, 0, c, 0, 4, b)) {
                                throw new AssertionError("slot 2 failed c=" + c);
                            }
                        }));
                    }
                    for (java.util.concurrent.Future<?> f : futs) {
                        f.get();
                    }
                    check(Mc264GenCellReservations.trackedChunkCount() == numChunks
                        && Mc264GenCellReservations.trackedSectionCount() == numChunks,
                        "i2159: mt counts w=" + workers + " rev=" + reverse);
                    // Concurrent reads and releases (plus contested single-section mutual exclusion).
                    futs.clear();
                    for (int idx = 0; idx < numChunks; idx++) {
                        final int c = reverse ? idx : (numChunks - 1 - idx);
                        futs.add(pool.submit(() -> {
                            long[] rd = new long[64];
                            Mc264GenCellReservations.readUnchecked(0, c, 0, 4, rd);
                            if (rd[c & 63] != 0xFFL) {
                                throw new AssertionError("bad union c=" + c + " got=" + rd[c & 63]);
                            }
                            Mc264GenCellReservations.releaseChunk(0, c, 0);
                        }));
                    }
                    for (java.util.concurrent.Future<?> f : futs) {
                        f.get();
                    }
                    pool.shutdownNow();
                    check(Mc264GenCellReservations.trackedChunkCount() == 0
                        && Mc264GenCellReservations.trackedSectionCount() == 0
                        && !Mc264GenCellReservations.hasAny(),
                        "i2159: mt released w=" + workers + " rev=" + reverse);
                }
            }

            // Contested same-bit claim from 8 distinct slots: exactly 1 slot wins.
            java.util.concurrent.ExecutorService cpool = java.util.concurrent.Executors.newFixedThreadPool(8);
            java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.atomic.AtomicInteger wins = new java.util.concurrent.atomic.AtomicInteger();
            java.util.List<java.util.concurrent.Future<?>> cfuts = new java.util.ArrayList<>(8);
            for (int s = 0; s < 8; s++) {
                final int slot = s;
                cfuts.add(cpool.submit(() -> {
                    start.await();
                    long[] m = new long[64];
                    m[0] = 1L | (1L << (slot + 8));
                    if (Mc264GenCellReservations.reserveUnchecked(slot, 0, 99, 99, 0, m)) {
                        wins.incrementAndGet();
                    }
                    return null;
                }));
            }
            start.countDown();
            for (java.util.concurrent.Future<?> f : cfuts) {
                f.get();
            }
            cpool.shutdownNow();
            check(wins.get() == 1, "i2159: exactly 1 slot wins contested bit, got " + wins.get());
            Mc264GenCellReservations.readUnchecked(0, 99, 99, 0, got);
            check(Long.bitCount(got[0]) == 2, "i2159: no loser bits leaked into contested section");
        } finally {
            Mc264GenCellReservations.reset();
        }
    }

    private static final class StubDataRevBackend implements NativeBackend {
        private final NativeBackend alloc = NativeBackend.create();
        final List<Long> publishedRevisions = new ArrayList<>();
        final List<Long> terrainRevisions = new ArrayList<>();
        final List<Integer> terrainStages = new ArrayList<>();
        long planSeed;
        long planRevision = -1L;

        @Override public String backendName() { return "stub-i2313"; }
        @Override public long hostCapBit() { return 0L; }
        @Override public boolean bind(String absDllPath) { return true; }
        @Override public boolean isBound() { return true; }
        @Override public OffHeapRegion allocAligned(long bytes, long align) { return alloc.allocAligned(bytes, align); }
        @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
        @Override public int init(long frameAddr, long glLoaderAddr) { return 0; }
        @Override public void shutdown() {}
        @Override public int dispatch(long frameAddr, long hookBit) { return 0; }
        @Override public int pollControl(long frameAddr) { return 0; }
        @Override public void onResize(long frameAddr, int width, int height) {}
        @Override public long mmapClot(long slot, String clotPath) { return 0L; }
        @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
        @Override public int setConfig(long flags, String key, String val) { return 0; }
        @Override public long query(long kind, long arg, long outAddr, long outCap) { return 0L; }
        @Override public int threadEnter() { return 0; }
        @Override public void threadLeave() {}
        @Override public int lastTrap() { return 0; }
        @Override public void releaseFence() {}
        @Override public void acquireFence() {}
        @Override public long loadLongAcquire(long addr) { return 0L; }
        @Override public void storeLongRelease(long addr, long value) {}

        @Override
        public int setConfigBytes(long flags, String key, byte[] val) {
            if (com.marrow.hostcore.HostQueryCodec.CTL_DATA_REVISION.equals(key) && val != null && val.length == 8) {
                publishedRevisions.add(ByteBuffer.wrap(val).order(ByteOrder.LITTLE_ENDIAN).getLong());
                return 0;
            }
            return 0;
        }

        @Override
        public int dispatchTerrain(int stage, int dim, int cx, int cz, long seed, long dataRevision) {
            terrainStages.add(stage);
            terrainRevisions.add(dataRevision);
            return (seed == planSeed && dataRevision == planRevision) ? HostAbi.OUT_CANCEL_EVENT : 0;
        }
    }

    private static void testIssue2313DataRevisionBeforeWorldSpawnAndLoad() throws Exception {
        // 1. Bytecode invariants on Mc264Adapter: initial data_revision is synced before
        //    WorldSpawn/early worldgen and before HOOK_WORLD_LOAD on both integrated & dedicated servers,
        //    and onServerTick routes through the same helper without bumping directly.
        ClassModel cm = readClassModel("com/marrow/mc264/Mc264Adapter.class");
        boolean beforeLoadReset = false;
        boolean beforeLoadSync = false;
        boolean beforeLoadResetPrecedesSync = false;
        boolean wgMetaSyncBeforeDyn = false;
        boolean loadLevelEnsureInitBeforeSync = false;
        boolean loadLevelSyncBeforeWorldLoad = false;
        boolean tickCallsSync = false;
        boolean tickDirectBump = false;
        for (MethodModel mm : cm.methods()) {
            String mn = mm.methodName().stringValue();
            var codeOpt = mm.code();
            if (codeOpt.isEmpty()) continue;
            if (mn.equals("onBeforeServerLoadLevel")) {
                for (CodeElement ce : codeOpt.get()) {
                    if (ce instanceof InvokeInstruction inv) {
                        String name = inv.name().stringValue();
                        if (name.equals("resetServerDataRevisionTracking")) {
                            beforeLoadReset = true;
                        } else if (name.equals("syncServerDataRevisionIfNeeded")) {
                            beforeLoadSync = true;
                            if (beforeLoadReset) beforeLoadResetPrecedesSync = true;
                        }
                    }
                }
            } else if (mn.equals("ensureWorldGenMetaPublished")) {
                boolean sawSync = false;
                for (CodeElement ce : codeOpt.get()) {
                    if (ce instanceof InvokeInstruction inv) {
                        String name = inv.name().stringValue();
                        if (name.equals("syncServerDataRevisionIfNeeded")) {
                            sawSync = true;
                        } else if (name.equals("publishDynamicRegistryIdsIfNeeded") && sawSync) {
                            wgMetaSyncBeforeDyn = true;
                        }
                    }
                }
            } else if (mn.equals("onServerLoadLevel")) {
                boolean sawEnsureInit = false;
                boolean sawSync = false;
                for (CodeElement ce : codeOpt.get()) {
                    if (ce instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        if (name.equals("ensureServerInitialized")) {
                            sawEnsureInit = true;
                        } else if (name.equals("syncServerDataRevisionIfNeeded")) {
                            sawSync = true;
                            if (sawEnsureInit) loadLevelEnsureInitBeforeSync = true;
                        } else if (owner.equals("com/marrow/hostcore/HostCoreRuntime")
                            && name.equals("onWorldLoad") && sawSync) {
                            loadLevelSyncBeforeWorldLoad = true;
                        }
                    }
                }
            } else if (mn.equals("onServerTick")) {
                for (CodeElement ce : codeOpt.get()) {
                    if (ce instanceof InvokeInstruction inv) {
                        String name = inv.name().stringValue();
                        if (name.equals("syncServerDataRevisionIfNeeded")) {
                            tickCallsSync = true;
                        } else if (name.equals("bumpServerRevision") || name.equals("publishDataRevision")) {
                            tickDirectBump = true;
                        }
                    }
                }
            } else if (mn.equals("syncServerDataRevisionIfNeeded")
                || mn.equals("syncServerDataRevisionForManagers")
                || mn.equals("resetServerDataRevisionTracking")) {
                for (CodeElement ce : codeOpt.get()) {
                    if (ce instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        check(!owner.startsWith("net/minecraft/client/"),
                            "i2313: " + mn + " is dedicated-server safe (" + owner + ")");
                        check(!owner.startsWith("java/lang/reflect/"),
                            "i2313: no reflection in " + mn + " (" + owner + ")");
                    }
                }
            }
        }
        check(beforeLoadReset && beforeLoadSync && beforeLoadResetPrecedesSync,
            "i2313: onBeforeServerLoadLevel resets tracking before syncing data revision");
        check(wgMetaSyncBeforeDyn,
            "i2313: ensureWorldGenMetaPublished syncs data revision before dynamic registry IDs");
        check(loadLevelEnsureInitBeforeSync,
            "i2313: onServerLoadLevel ensures dedicated server init before syncing data revision");
        check(loadLevelSyncBeforeWorldLoad,
            "i2313: onServerLoadLevel syncs data revision before HostCoreRuntime.onWorldLoad");
        check(tickCallsSync && !tickDirectBump,
            "i2313: onServerTick delegates data revision sync without direct bump");

        // 2. Lifecycle test for both integrated (dedicated=false) and dedicated (dedicated=true) runtimes.
        Field initField = HostCoreRuntime.class.getDeclaredField("initialized");
        initField.setAccessible(true);
        Field hooksField = HostCoreRuntime.class.getDeclaredField("activeHooksMask");
        hooksField.setAccessible(true);
        long seed = 6146925661799798529L;

        for (boolean dedicated : new boolean[] { false, true }) {
            String tag = dedicated ? "i2313/ded" : "i2313/int";
            Path tmp = Files.createTempDirectory("marrow-mc264-i2313-");
            StubDataRevBackend backend = new StubDataRevBackend();
            HostCoreRuntime rt = new HostCoreRuntime(backend, tmp, HostAbi.MC_26_4_1, dedicated, false, true);
            Mc264Adapter adapter = new Mc264Adapter(rt);
            try {
                Object rm1 = new Object();
                Object res1 = new Object();
                Object rm2 = new Object();
                Object res2 = new Object();
                Object rm3 = new Object();
                Object res3 = new Object();

                // Uninitialized runtime must not bump or latch managers.
                check(!adapter.syncServerDataRevisionForManagers(rm1, res1), tag + ": uninit skipped");
                check(backend.publishedRevisions.isEmpty(), tag + ": uninit did not publish");

                initField.setBoolean(rt, true);
                hooksField.setLong(rt, HostAbi.HOOK_CHUNK_NOISE | HostAbi.HOOK_CHUNK_NOISE_BIOMES);

                // Null managers do not bump.
                check(!adapter.syncServerDataRevisionForManagers(null, null), tag + ": null managers skipped");
                check(backend.publishedRevisions.isEmpty(), tag + ": null managers did not publish");

                // WorldSpawn / early worldgen establishes revision 1 without running /reload invalidation.
                long tagGen0 = Mc264CollisionPolicy.tagGeneration();
                check(adapter.syncServerDataRevisionForManagers(rm1, res1), tag + ": WorldSpawn publishes rev 1");
                check(backend.publishedRevisions.equals(List.of(1L)), tag + ": rev 1 published once");
                check(Mc264CollisionPolicy.tagGeneration() == tagGen0, tag + ": initial load is not a /reload");

                // Mod publishes terrain plan at WorldSpawn/WorldLoad using Data.data_revision() == 1.
                backend.planSeed = seed;
                backend.planRevision = 1L;
                check(rt.dispatchChunkNoiseBiomes(0, 0, 0, seed, false) == HostAbi.OUT_CANCEL_EVENT,
                    tag + ": spawn ChunkNoiseBiomes acquires rev 1 plan");
                check(rt.dispatchChunkNoise(0, 0, 0, seed, false) == HostAbi.OUT_CANCEL_EVENT,
                    tag + ": spawn ChunkNoise acquires rev 1 plan");

                // prepareLevels -> WorldLoad -> first ServerTick -> second ServerTick keep rev 1.
                check(!adapter.syncServerDataRevisionForManagers(rm1, res1), tag + ": prepareLevels no bump");
                check(!adapter.syncServerDataRevisionForManagers(rm1, res1), tag + ": WorldLoad no bump");
                check(!adapter.syncServerDataRevisionForManagers(rm1, res1), tag + ": tick 1 no bump");
                check(!adapter.syncServerDataRevisionForManagers(rm1, res1), tag + ": tick 2 no bump");
                check(backend.publishedRevisions.equals(List.of(1L)), tag + ": still single rev 1 publish after ticks");
                check(rt.dispatchChunkNoiseBiomes(0, 64, 0, seed, false) == HostAbi.OUT_CANCEL_EVENT,
                    tag + ": post-tick ChunkNoiseBiomes still acquires rev 1 plan");
                check(rt.dispatchChunkNoise(0, 64, 0, seed, false) == HostAbi.OUT_CANCEL_EVENT,
                    tag + ": post-tick ChunkNoise still acquires rev 1 plan");

                // Real /reload swaps RecipeManager/ResourceManager -> bumps to rev 2 and invalidates old plan.
                check(adapter.syncServerDataRevisionForManagers(rm2, res2), tag + ": /reload bumps to rev 2");
                check(backend.publishedRevisions.equals(List.of(1L, 2L)), tag + ": rev 2 published");
                check(Mc264CollisionPolicy.tagGeneration() == tagGen0 + 1L, tag + ": /reload invalidates tag caches");
                check(rt.dispatchChunkNoiseBiomes(0, 65, 0, seed, false) == 0,
                    tag + ": old rev 1 plan expires on ChunkNoiseBiomes after /reload");
                check(rt.dispatchChunkNoise(0, 65, 0, seed, false) == 0,
                    tag + ": old rev 1 plan expires on ChunkNoise after /reload");
                check(!adapter.syncServerDataRevisionForManagers(rm2, res2), tag + ": post-reload tick no bump");

                // World switch / reset bumps monotonically to rev 3 without /reload invalidation,
                // and remains stable across WorldLoad and first ServerTick.
                long tagGen1 = Mc264CollisionPolicy.tagGeneration();
                adapter.resetServerDataRevisionTracking();
                check(adapter.syncServerDataRevisionForManagers(rm3, res3), tag + ": world 2 bumps to rev 3");
                check(backend.publishedRevisions.equals(List.of(1L, 2L, 3L)), tag + ": rev 3 published");
                check(Mc264CollisionPolicy.tagGeneration() == tagGen1, tag + ": world 2 load is not a /reload");
                check(!adapter.syncServerDataRevisionForManagers(rm3, res3), tag + ": world 2 tick 1 no bump");
                backend.planRevision = 3L;
                check(rt.dispatchChunkNoise(0, 0, 0, seed, false) == HostAbi.OUT_CANCEL_EVENT,
                    tag + ": world 2 rev 3 plan acquired");

                // Reset also bumps even if the same manager references are presented again.
                adapter.resetServerDataRevisionTracking();
                check(adapter.syncServerDataRevisionForManagers(rm3, res3), tag + ": reset + same refs bumps to rev 4");
                check(backend.publishedRevisions.equals(List.of(1L, 2L, 3L, 4L)), tag + ": rev 4 published");
                check(backend.terrainRevisions.equals(List.of(1L, 1L, 1L, 1L, 2L, 2L, 3L)),
                    tag + ": exact terrain worker revision sequence");
            } finally {
                rt.shutdown();
                try (Stream<Path> walk = Files.walk(tmp)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                    });
                }
            }
        }
    }

    private static void testIssue3497SkipVanillaBiomeDecoration() throws Exception {
        // 1. Flag predicate: only positive masks carrying OUT_CANCEL_EVENT skip vanilla decoration.
        check(!Mc264StagedChunkGen.shouldSkipBiomeDecoration(0), "i3497: 0 keeps vanilla");
        check(!Mc264StagedChunkGen.shouldSkipBiomeDecoration(-1), "i3497: -1 error keeps vanilla");
        check(!Mc264StagedChunkGen.shouldSkipBiomeDecoration(Integer.MIN_VALUE | HostAbi.OUT_CANCEL_EVENT),
            "i3497: negative with low bit keeps vanilla");
        check(!Mc264StagedChunkGen.shouldSkipBiomeDecoration(2), "i3497: unrelated flag keeps vanilla");
        check(Mc264StagedChunkGen.shouldSkipBiomeDecoration(HostAbi.OUT_CANCEL_EVENT),
            "i3497: OUT_CANCEL_EVENT skips vanilla");
        check(Mc264StagedChunkGen.shouldSkipBiomeDecoration(HostAbi.OUT_CANCEL_EVENT | 8),
            "i3497: OUT_CANCEL_EVENT with other positive bits skips vanilla");

        // 2. Adjacent chunk origins: skip first, retain second, keep vanilla on error, ignore TOP_LAYER cancel.
        java.util.List<String> log = new java.util.ArrayList<>();
        int[] vanillaCalls = new int[1];
        // Origin A: RAW_GEN cancels -> skip applyBiomeDecoration, still run TOP_LAYER.
        Mc264StagedChunkGen.runGenerateFeaturesStages(stage -> {
            log.add("A:" + stage);
            return stage == WorldGenCodec.CHUNK_STAGE_RAW_GEN ? HostAbi.OUT_CANCEL_EVENT : 0;
        }, () -> {
            vanillaCalls[0]++;
            log.add("A:vanilla");
        });
        // Origin B: RAW_GEN does not cancel -> run applyBiomeDecoration, then TOP_LAYER.
        Mc264StagedChunkGen.runGenerateFeaturesStages(stage -> {
            log.add("B:" + stage);
            return 0;
        }, () -> {
            vanillaCalls[0]++;
            log.add("B:vanilla");
        });
        // Origin C: RAW_GEN returns error (-1) -> fail open to vanilla, then TOP_LAYER.
        Mc264StagedChunkGen.runGenerateFeaturesStages(stage -> {
            log.add("C:" + stage);
            return stage == WorldGenCodec.CHUNK_STAGE_RAW_GEN ? -1 : HostAbi.OUT_CANCEL_EVENT;
        }, () -> {
            vanillaCalls[0]++;
            log.add("C:vanilla");
        });
        check(vanillaCalls[0] == 2, "i3497: vanilla called for B and C only (got " + vanillaCalls[0] + ")");
        check(log.equals(java.util.List.of(
            "A:1", "A:2",
            "B:1", "B:vanilla", "B:2",
            "C:1", "C:vanilla", "C:2"
        )), "i3497: exact stage order with TOP_LAYER always dispatched: " + log);

        // 3. Bytecode invariant on onGenerateFeaturesApplyBiomeDecoration: returns int from dispatchStage,
        //    checks shouldSkipBiomeDecoration, branches around applyBiomeDecoration, and dispatches TOP_LAYER.
        byte[] clsBytes;
        try (var in = Mc264StagedChunkGen.class.getResourceAsStream("Mc264StagedChunkGen.class")) {
            check(in != null, "i3497: Mc264StagedChunkGen.class readable");
            clsBytes = in.readAllBytes();
        }
        var cm = java.lang.classfile.ClassFile.of().parse(clsBytes);
        boolean foundHook = false;
        boolean foundDispatchInt = false;
        for (var mm : cm.methods()) {
            String mn = mm.methodName().stringValue();
            if ("dispatchStage".equals(mn)) {
                foundDispatchInt = mm.methodType().stringValue().endsWith(")I");
            } else if ("onGenerateFeaturesApplyBiomeDecoration".equals(mn)) {
                foundHook = true;
                int dispatchCalls = 0;
                boolean sawSkipCheck = false;
                boolean sawBranch = false;
                boolean sawApply = false;
                for (var el : mm.code().orElseThrow()) {
                    if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String iname = inv.name().stringValue();
                        if ("dispatchStage".equals(iname)) dispatchCalls++;
                        if ("shouldSkipBiomeDecoration".equals(iname)) sawSkipCheck = true;
                        if ("applyBiomeDecoration".equals(iname)) sawApply = true;
                    } else if (el instanceof java.lang.classfile.instruction.BranchInstruction) {
                        sawBranch = true;
                    }
                }
                check(dispatchCalls == 2, "i3497: hook calls dispatchStage twice (got " + dispatchCalls + ")");
                check(sawSkipCheck && sawBranch && sawApply,
                    "i3497: hook guards applyBiomeDecoration with shouldSkipBiomeDecoration branch");
            }
        }
        check(foundHook && foundDispatchInt, "i3497: hook and int-returning dispatchStage present");
    }

    public static void main(String[] args) throws Exception {
        testConstantsAndHooks();
        testSetBiomeBytecodeInvariants();
        testSetSignTextBytecodeInvariants();
        testStructuresAtBytecodeInvariants();
        testDetailFeaturesBytecodeInvariants();
        testWriteChunkSectionBytecodeInvariants();
        testWorldSpawnBytecodeInvariants();
        testFullChunkStatusBytecodeInvariants();
        testIssue1695ConstantsAndSlices();
        testIssue1874BlockOutlineBoxesCodec();
        testIssue2159GenCellReservations();
        testIssue2231UniformAndBatchChunkSections();
        testIssue2243NoiseBiomesAndBiomeBatch();
        testIssue2313DataRevisionBeforeWorldSpawnAndLoad();
        testIssue3497SkipVanillaBiomeDecoration();
        boolean rt = hasRuntimeCp();
        if (rt) {
            testRuntimeBehavior();
            SetBiomeRuntime.run();
            SetSignTextRuntime.run();
            StructuresAtRuntime.run();
            DetailFeaturesRuntime.run();
            WriteChunkSectionDirtyRuntime.run();
            WorldSpawnRuntime.run();
            FullChunkStatusMirrorRuntime.run();
            Issue1695Runtime.run();
            Issue1874Runtime.run();
        }
        System.out.println("[Mc264PillarTPr2Test] PASS (" + checks + " checks, runtimeCp=" + rt + ")");
    }
}