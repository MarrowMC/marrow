package com.marrow.mc264;

import com.marrow.hostcore.Mc264WorldgenAccelHooks.ColdContainerBridge;
import com.marrow.hostcore.Mc264WorldgenAccelHooks.SectionBridge;
import com.marrow.hostcore.Xxh64;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMap;
import net.minecraft.util.BitStorage;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.util.ZeroBitStorage;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.Configuration;
import net.minecraft.world.level.chunk.GlobalPalette;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.SingleValuePalette;
import net.minecraft.world.level.chunk.Strategy;

/**
 * Bit-exact binary encoder/decoder for whole {@link LevelChunkSection} arrays.
 *
 * <p>Serializes all sections of a Ring 2 cold chunk into a single contiguous byte buffer (reading
 * Ring 1 {@link CompressedBitStorage} containers via {@link CompressedBitStorage#readRawReadOnly} so
 * already-compressed sections never permanently inflate) and compresses the entire chunk in one
 * LZ4 pass across vertical sections. Deserialization reconstructs every {@link LevelChunkSection}
 * directly with exact block/fluid/ticking counts (skipping {@code recalcBlockCounts()}).
 */
final class ColdSectionCodec {

    private static final int MAGIC = 0x32444c43; // CLD2, little endian
    private static final byte VERSION = 1;
    private static final byte SEC_TAG_EMPTY_UNIFORM = 0;
    private static final byte SEC_TAG_GENERAL = 1;

    private static final byte PALETTE_SINGLE = 0;
    private static final byte PALETTE_INDIRECT = 1;
    private static final byte PALETTE_GLOBAL = 2;

    private static final ThreadLocal<CodecScratch> TL_SCRATCH =
        ThreadLocal.withInitial(CodecScratch::new);

    static final class CodecScratch {
        byte[] rawBuf = new byte[32_768];
        byte[] compBuf = new byte[32_768];
        final Object[] fullData = new Object[4];
        final short[] counts = new short[4];
        long[] longScratch = new long[512];

        private static void checkSize(int length) {
            if (length < 0 || length > MmapColdArena.MAX_RECORD_BYTES) {
                throw new IllegalArgumentException("Cold buffer exceeds record limit");
            }
        }

        void trim() {
            if (rawBuf.length > 262_144 || compBuf.length > 262_144) TL_SCRATCH.remove();
        }

        byte[] ensureRaw(int minLen) {
            checkSize(minLen);
            if (rawBuf.length < minLen) {
                int cap = rawBuf.length;
                while (cap < minLen) {
                    cap <<= 1;
                }
                rawBuf = java.util.Arrays.copyOf(rawBuf, cap);
            }
            return rawBuf;
        }

        byte[] ensureComp(int minLen) {
            checkSize(minLen);
            if (compBuf.length < minLen) {
                int cap = compBuf.length;
                while (cap < minLen) {
                    cap <<= 1;
                }
                compBuf = new byte[cap];
            }
            return compBuf;
        }

        long[] ensureLongs(int minLongs) {
            if (minLongs < 0 || minLongs > 4096) throw new IllegalArgumentException("Cold word count");
            if (longScratch.length < minLongs) {
                longScratch = new long[minLongs];
            }
            return longScratch;
        }
    }

    /** Shared per-dimension strategies & bridge factories (zero chunk data retained). */
    record DimStrategies(
        Strategy<BlockState> blockStrategy,
        Strategy<Holder<Biome>> biomeStrategy,
        ColdContainerBridge containerFactory,
        SectionBridge sectionFactory
    ) {}

    record EncodedChunk(
        byte[] payload, int storedLen, int rawLen, byte compressedFlag,
        byte sectionCount, long nonAirMask, long nonFluidMask
    ) {
        long digest() {
            return Xxh64.hash(payload, 0, storedLen, 0);
        }
    }

    private ColdSectionCodec() {}

    /**
     * Encodes {@code sections} into the caller's thread-local scratch buffer and compresses with
     * whole-chunk LZ4. The returned {@link EncodedChunk#payload} aliases thread-local scratch and
     * must be copied into {@link MmapColdArena} before the next codec call on this thread.
     *
     * @return encoded chunk descriptor, or {@code null} if any section is unsupported.
     */
    @SuppressWarnings("unchecked")
    static EncodedChunk encode(LevelChunkSection[] sections, DimStrategies dim) {
        if (sections == null || sections.length == 0 || sections.length > 64 || dim == null) {
            return null;
        }
        CodecScratch sc = TL_SCRATCH.get();
        try {
            return encode(sections, dim, sc);
        } finally {
            sc.trim();
        }
    }

    @SuppressWarnings("unchecked")
    private static EncodedChunk encode(LevelChunkSection[] sections, DimStrategies dim, CodecScratch sc) {
        byte[] out = sc.ensureRaw(4096);
        ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).putInt(MAGIC);
        int pos = Integer.BYTES;
        out[pos++] = VERSION;
        out[pos++] = (byte) sections.length;

        long nonAirMask = 0L;
        long nonFluidMask = 0L;
        Object[] fd = sc.fullData;
        short[] counts = sc.counts;

        for (int i = 0; i < sections.length; i++) {
            LevelChunkSection sec = sections[i];
            if (!(sec instanceof SectionBridge sb)) {
                return null;
            }
            PalettedContainer<BlockState> states = sec.getStates();
            PalettedContainerRO<Holder<Biome>> biomesRo = sec.getBiomes();
            if (!(states instanceof ColdContainerBridge spb) || !(biomesRo instanceof ColdContainerBridge bpb)
                    || !(biomesRo instanceof PalettedContainer<?> biomes)) {
                return null;
            }
            if (pos > MmapColdArena.MAX_RECORD_BYTES - 16) return null;
            states.acquire();
            try {
                biomes.acquire();
                try {
                    sb.marrow$readCounts(counts);
                    short nonEmpty = counts[0];
                    short fluid = counts[1];
                    short ticking = counts[2];
                    short tickingFluid = counts[3];
                    if (nonEmpty != 0) {
                        nonAirMask |= (1L << i);
                    }
                    if (fluid != 0) {
                        nonFluidMask |= (1L << i);
                    }

                    // Read states metadata.
                    spb.marrow$readFullData(fd);
                    Object sStrat = fd[0];
                    Configuration sCfg = (Configuration) fd[1];
                    Palette<BlockState> sPal = (Palette<BlockState>) fd[2];
                    BitStorage sSto = (BitStorage) fd[3];
                    fd[0] = fd[1] = fd[2] = fd[3] = null;
                    if (sStrat != dim.blockStrategy || sCfg == null || sPal == null || sSto == null) {
                        return null;
                    }

                    // Read biomes metadata.
                    bpb.marrow$readFullData(fd);
                    Object bStrat = fd[0];
                    Configuration bCfg = (Configuration) fd[1];
                    Palette<Holder<Biome>> bPal = (Palette<Holder<Biome>>) fd[2];
                    BitStorage bSto = (BitStorage) fd[3];
                    fd[0] = fd[1] = fd[2] = fd[3] = null;
                    if (bStrat != dim.biomeStrategy || bCfg == null || bPal == null || bSto == null) {
                        return null;
                    }

                    // Fast path: empty uniform section (all 4 counts == 0 and both palettes SingleValuePalette).
                    if (nonEmpty == 0 && fluid == 0 && ticking == 0 && tickingFluid == 0
                            && sCfg.bitsInMemory() == 0 && sPal instanceof SingleValuePalette
                            && bCfg.bitsInMemory() == 0 && bPal instanceof SingleValuePalette) {
                        int sId = dim.blockStrategy.globalMap().getId(sPal.valueFor(0));
                        int bId = dim.biomeStrategy.globalMap().getId(bPal.valueFor(0));
                        if (sId < 0 || bId < 0) {
                            return null;
                        }
                        out = sc.ensureRaw(pos + 12);
                        out[pos++] = SEC_TAG_EMPTY_UNIFORM;
                        pos = writeVarInt(out, pos, sId);
                        pos = writeVarInt(out, pos, bId);
                        continue;
                    }

                    out = sc.ensureRaw(pos + 16);
                    out[pos++] = SEC_TAG_GENERAL;
                    pos = writeShortLE(out, pos, nonEmpty);
                    pos = writeShortLE(out, pos, fluid);
                    pos = writeShortLE(out, pos, ticking);
                    pos = writeShortLE(out, pos, tickingFluid);

                    pos = writeContainer(sc, pos, dim.blockStrategy, sCfg, sPal, sSto);
                    if (pos < 0) {
                        return null;
                    }
                    pos = writeContainer(sc, pos, dim.biomeStrategy, bCfg, bPal, bSto);
                    if (pos < 0) {
                        return null;
                    }
                    out = sc.rawBuf;
                } finally {
                    biomes.release();
                }
            } finally {
                states.release();
            }
        }

        if (pos > MmapColdArena.MAX_RECORD_BYTES) return null;
        int rawLen = pos;
        byte[] raw = sc.rawBuf;
        byte[] comp = sc.ensureComp(rawLen);
        int maxComp = rawLen - 64;
        int compLen = maxComp > 16 ? Lz4BlockCodec.compressBytes(raw, rawLen, comp, maxComp) : -1;
        if (compLen > 0 && compLen <= maxComp) {
            return new EncodedChunk(comp, compLen, rawLen, (byte) 1, (byte) sections.length, nonAirMask, nonFluidMask);
        }
        return new EncodedChunk(raw, rawLen, rawLen, (byte) 0, (byte) sections.length, nonAirMask, nonFluidMask);
    }

    private static <T> int writeContainer(
        CodecScratch sc,
        int pos,
        Strategy<T> strategy,
        Configuration cfg,
        Palette<T> palette,
        BitStorage storage
    ) {
        // Global palettes can use a different bit width on disk and in memory.
        if (pos < 0 || pos > MmapColdArena.MAX_RECORD_BYTES - 16) return -1;
        int bits = cfg.bitsInStorage();
        IdMap<T> globalMap = strategy.globalMap();
        if (bits == 0 || storage instanceof ZeroBitStorage) {
            if (!(palette instanceof SingleValuePalette)) {
                return -1;
            }
            int id = globalMap.getId(palette.valueFor(0));
            if (id < 0) {
                return -1;
            }
            byte[] out = sc.ensureRaw(pos + 8);
            out[pos++] = 0;
            out[pos++] = PALETTE_SINGLE;
            return writeVarInt(out, pos, id);
        }

        int rawLongs;
        long[] words;
        if (storage instanceof SimpleBitStorage sbs) {
            words = sbs.getRaw();
            rawLongs = words.length;
        } else if (storage instanceof CompressedBitStorage cbs) {
            rawLongs = cbs.rawLength();
            if (rawLongs < 1 || rawLongs > strategy.entryCount()) return -1;
            words = sc.ensureLongs(rawLongs);
            cbs.readRawReadOnly(words);
        } else {
            return -1;
        }

        boolean global = palette instanceof GlobalPalette;
        int size = global ? 0 : palette.getSize();
        long limit = pos + 16L + size * 5L + rawLongs * 8L;
        if (size < 0 || size > strategy.entryCount() || rawLongs < 1 || rawLongs > strategy.entryCount()
                || limit > MmapColdArena.MAX_RECORD_BYTES) return -1;
        byte[] out = sc.ensureRaw((int) limit);
        out[pos++] = (byte) bits;
        out[pos++] = global ? PALETTE_GLOBAL : PALETTE_INDIRECT;
        if (!global) {
            pos = writeVarInt(out, pos, size);
            for (int p = 0; p < size; p++) {
                int gid = globalMap.getId(palette.valueFor(p));
                if (gid < 0) return -1;
                pos = writeVarInt(out, pos, gid);
            }
        }
        pos = writeVarInt(out, pos, rawLongs);
        ByteBuffer.wrap(out, pos, rawLongs << 3).order(ByteOrder.LITTLE_ENDIAN)
            .asLongBuffer().put(words, 0, rawLongs);
        return pos + (rawLongs << 3);
    }

    /**
     * Decodes a chunk from {@link MmapColdArena.SlabSlice} back into a fresh
     * {@link LevelChunkSection} array with bit-exact state, biomes, and section counters.
     */
    static LevelChunkSection[] decodeBytes(
        byte[] stored,
        int storedLen,
        long digest,
        int rawLen,
        byte compressedFlag,
        DimStrategies dim
    ) {
        if (stored == null || storedLen <= 0 || storedLen > stored.length
                || rawLen < Integer.BYTES + 2 || rawLen > MmapColdArena.MAX_RECORD_BYTES
                || (compressedFlag == 0 ? storedLen != rawLen : compressedFlag != 1)) {
            throw new IllegalStateException("Invalid cold record length or flags");
        }
        if (Xxh64.hash(stored, 0, storedLen, 0) != digest) {
            throw new IllegalStateException("Cold record checksum mismatch");
        }
        if (compressedFlag == 0) {
            return decodeRaw(ByteBuffer.wrap(stored, 0, rawLen).order(ByteOrder.LITTLE_ENDIAN), dim);
        }
        CodecScratch sc = TL_SCRATCH.get();
        try {
            byte[] raw = sc.ensureRaw(rawLen);
            Lz4BlockCodec.decompressBlock(stored, storedLen, raw, rawLen);
            return decodeRaw(ByteBuffer.wrap(raw, 0, rawLen).order(ByteOrder.LITTLE_ENDIAN), dim);
        } finally {
            sc.trim();
        }
    }

    static LevelChunkSection[] decode(
        MmapColdArena.SlabSlice slice,
        long digest,
        int rawLen,
        byte compressedFlag,
        DimStrategies dim
    ) {
        if (rawLen < Integer.BYTES + 2 || rawLen > MmapColdArena.MAX_RECORD_BYTES
                || (compressedFlag == 0 ? slice.length != rawLen : compressedFlag != 1)) {
            throw new IllegalStateException("Invalid cold record length or flags");
        }
        CodecScratch sc = TL_SCRATCH.get();
        try {
            byte[] raw = sc.ensureRaw(rawLen);
            byte[] stored = compressedFlag == 1 ? sc.ensureComp(slice.length) : raw;
            slice.readInto(stored);
            if (Xxh64.hash(stored, 0, slice.length, 0) != digest) {
                throw new IllegalStateException("Cold record checksum mismatch");
            }
            if (compressedFlag == 1) Lz4BlockCodec.decompressBlock(stored, slice.length, raw, rawLen);
            return decodeRaw(ByteBuffer.wrap(raw, 0, rawLen).order(ByteOrder.LITTLE_ENDIAN), dim);
        } finally {
            sc.trim();
        }
    }

    private static LevelChunkSection[] decodeRaw(ByteBuffer in, DimStrategies dim) {
        if (in.getInt() != MAGIC) throw new IllegalStateException("Invalid cold record magic");
        byte version = in.get();
        if (version != VERSION) {
            throw new IllegalStateException("Unsupported ColdSectionCodec version: " + version);
        }
        int sectionCount = in.get() & 0xFF;
        if (sectionCount == 0 || sectionCount > 64) throw new IllegalStateException("Invalid section count");
        LevelChunkSection[] sections = new LevelChunkSection[sectionCount];

        for (int i = 0; i < sectionCount; i++) {
            byte tag = in.get();
            if (tag == SEC_TAG_EMPTY_UNIFORM) {
                int sId = readVarInt(in);
                int bId = readVarInt(in);
                BlockState state = dim.blockStrategy.globalMap().byIdOrThrow(sId);
                Holder<Biome> biome = dim.biomeStrategy.globalMap().byIdOrThrow(bId);
                PalettedContainer<BlockState> states =
                    new PalettedContainer<>(state, dim.blockStrategy);
                PalettedContainer<Holder<Biome>> biomes =
                    new PalettedContainer<>(biome, dim.biomeStrategy);
                sections[i] = (LevelChunkSection) dim.sectionFactory.marrow$createSection(
                    states, biomes, (short) 0, (short) 0, (short) 0, (short) 0
                );
                continue;
            }
            if (tag != SEC_TAG_GENERAL) {
                throw new IllegalStateException("Corrupt ColdSectionCodec tag: " + tag);
            }
            short nonEmpty = in.getShort();
            short fluid = in.getShort();
            short ticking = in.getShort();
            short tickingFluid = in.getShort();
            PalettedContainer<BlockState> states =
                readContainer(in, dim.containerFactory, dim.blockStrategy);
            PalettedContainer<Holder<Biome>> biomes =
                readContainer(in, dim.containerFactory, dim.biomeStrategy);
            sections[i] = (LevelChunkSection) dim.sectionFactory.marrow$createSection(
                states, biomes, nonEmpty, fluid, ticking, tickingFluid
            );
        }
        if (in.hasRemaining()) throw new IllegalStateException("Trailing bytes in cold record");
        return sections;
    }

    @SuppressWarnings("unchecked")
    private static <T> PalettedContainer<T> readContainer(
        ByteBuffer in,
        ColdContainerBridge factory,
        Strategy<T> strategy
    ) {
        int bits = in.get() & 0xFF;
        byte palKind = in.get();
        if (palKind == PALETTE_SINGLE) {
            int gid = readVarInt(in);
            T val = strategy.globalMap().byIdOrThrow(gid);
            return new PalettedContainer<>(val, strategy);
        }

        Configuration cfg = (Configuration) factory.marrow$configForBits(strategy, bits);
        Palette<T> palette;
        if (palKind == PALETTE_INDIRECT) {
            int palSize = readVarInt(in);
            if (palSize < 1 || palSize > strategy.entryCount() || palSize > in.remaining()) {
                throw new IllegalStateException("Invalid cold palette size");
            }
            List<T> entries = new ArrayList<>(palSize);
            IdMap<T> map = strategy.globalMap();
            for (int p = 0; p < palSize; p++) {
                entries.add(map.byIdOrThrow(readVarInt(in)));
            }
            palette = cfg.createPalette(strategy, entries);
        } else if (palKind == PALETTE_GLOBAL) {
            palette = strategy.globalPalette();
        } else {
            throw new IllegalStateException("Unknown ColdSectionCodec palette kind: " + palKind);
        }

        int rawLongs = readVarInt(in);
        int width = cfg.bitsInMemory();
        if (width < 1 || width > 32 || rawLongs != Math.ceilDiv(strategy.entryCount(), 64 / width)
                || rawLongs > in.remaining() / Long.BYTES) {
            throw new IllegalStateException("Invalid cold storage length");
        }
        long[] words = new long[rawLongs];
        in.asLongBuffer().get(words);
        in.position(in.position() + rawLongs * Long.BYTES);
        BitStorage storage = new SimpleBitStorage(cfg.bitsInMemory(), strategy.entryCount(), words);
        return (PalettedContainer<T>) factory.marrow$createContainer(strategy, cfg, storage, palette);
    }

    private static int writeShortLE(byte[] out, int pos, short v) {
        out[pos++] = (byte) v;
        out[pos++] = (byte) (v >>> 8);
        return pos;
    }

    private static int writeVarInt(byte[] out, int pos, int v) {
        while ((v & ~0x7F) != 0) {
            out[pos++] = (byte) ((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out[pos++] = (byte) v;
        return pos;
    }

    private static int readVarInt(ByteBuffer in) {
        int result = 0;
        for (int shift = 0; shift <= 28; shift += 7) {
            int b = in.get() & 0xff;
            if (shift == 28 && b > 7) break;
            result |= (b & 0x7f) << shift;
            if (b < 128) return result;
        }
        throw new IllegalStateException("Invalid cold record varint");
    }
}
