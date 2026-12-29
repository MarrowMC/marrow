package com.marrow.mc264;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.marrow.hostcore.HostQueryCodec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

/**
 * Lazy, bounded, clean-room loader for vanilla {@code minecraft:font/include/unifont.json}
 * {@code type: "unihex"} glyph archives.
 *
 * <p>Opens neither {@code unifont.json} nor any {@code .zip} archive until the first missing
 * non-ASCII glyph lookup arrives via {@link HostQueryCodec#OP_UNIHEX_GLYPH}, and skips providers
 * whose {@code filter} ({@code jp}, {@code uniform}) does not match without opening their archive.
 * Uses zero reflection and zero {@code net.minecraft.client.*} imports.
 */
final class Mc264UnihexFont {
    static final String UNIFONT_JSON_ID = "minecraft:font/include/unifont.json";
    static final int MAX_FONT_JSON_BYTES = 256 * 1024;
    static final int MAX_PROVIDERS = 16;
    static final int MAX_OVERRIDES_PER_PROVIDER = 256;
    static final int MAX_ZIP_COMPRESSED_BYTES = 16 * 1024 * 1024;
    static final int MAX_ZIP_ENTRIES = 64;
    static final int MAX_ZIP_UNCOMPRESSED_BYTES = 32 * 1024 * 1024;
    static final int MAX_GLYPHS_PER_ZIP = 262_144;
    static final int MAX_HEX_LINE_BYTES = 256;
    private static final int MAX_OVERRIDE_COL = 31;
    private static final byte[] HEX_UPPER = "0123456789ABCDEF".getBytes(StandardCharsets.US_ASCII);

    /** Opens a canonical {@code namespace:path} resource stream, or returns {@code null} when absent. */
    @FunctionalInterface
    interface ResourceOpener {
        InputStream open(String canonicalId) throws IOException;
    }

    /** Inclusive column-bounds override from a {@code unihex} provider's {@code size_overrides}. */
    record SizeOverride(int from, int to, int left, int right) {}

    /** Parsed {@code type: "unihex"} provider entry in {@code unifont.json} declaration order. */
    record ProviderSpec(String hexFile, Boolean filterJp, Boolean filterUniform, List<SizeOverride> overrides) {
        boolean matches(boolean jp, boolean uniform) {
            if (filterJp != null && filterJp.booleanValue() != jp) {
                return false;
            }
            if (filterUniform != null && filterUniform.booleanValue() != uniform) {
                return false;
            }
            return true;
        }

        SizeOverride findOverride(int cp) {
            for (int i = 0, n = overrides.size(); i < n; i++) {
                SizeOverride ov = overrides.get(i);
                if (cp >= ov.from && cp <= ov.to) {
                    return ov;
                }
            }
            return null;
        }
    }

    private final int maxZipCompressedBytes;
    private final int maxZipUncompressedBytes;
    private final int maxZipEntries;
    private final int maxGlyphsPerZip;

    private boolean providersLoaded;
    private List<ProviderSpec> providers = List.of();
    private final Map<String, HexTable> tables = new HashMap<>();

    Mc264UnihexFont() {
        this(MAX_ZIP_COMPRESSED_BYTES, MAX_ZIP_UNCOMPRESSED_BYTES, MAX_ZIP_ENTRIES, MAX_GLYPHS_PER_ZIP);
    }

    Mc264UnihexFont(int maxZipCompressedBytes, int maxZipUncompressedBytes, int maxZipEntries, int maxGlyphsPerZip) {
        this.maxZipCompressedBytes = maxZipCompressedBytes;
        this.maxZipUncompressedBytes = maxZipUncompressedBytes;
        this.maxZipEntries = maxZipEntries;
        this.maxGlyphsPerZip = maxGlyphsPerZip;
    }

    /** Drops cached provider definitions and parsed {@code .hex} tables after a resource reload. */
    synchronized void invalidate() {
        providersLoaded = false;
        providers = List.of();
        tables.clear();
    }

    synchronized boolean isProvidersLoaded() {
        return providersLoaded;
    }

    synchronized int loadedZipCount() {
        return tables.size();
    }

    /**
     * Looks up {@code cp} via {@code rm} and writes an {@link HostQueryCodec#OP_UNIHEX_GLYPH} reply
     * into {@code out}. Returns {@code > 0} on hit, {@code 0} when confirmed absent, or
     * {@link HostQueryCodec#ERR_NOT_FOUND} when {@code rm} is unavailable or arguments are invalid.
     */
    long lookup(ResourceManager rm, int cp, boolean jp, boolean uniform, byte[] out) {
        if (rm == null) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        return lookup(id -> openFromResourceManager(rm, id), cp, jp, uniform, out);
    }

    synchronized long lookup(ResourceOpener opener, int cp, boolean jp, boolean uniform, byte[] out) {
        if (opener == null || out == null || out.length < HostQueryCodec.UNIHEX_GLYPH_MAX_REPLY_BYTES) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        if (cp < 0x80 || !isValidScalar(cp)) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        if (!providersLoaded) {
            providers = loadProviders(opener);
            providersLoaded = true;
        }
        for (int i = 0, n = providers.size(); i < n; i++) {
            ProviderSpec spec = providers.get(i);
            if (!spec.matches(jp, uniform)) {
                continue;
            }
            HexTable table = tables.get(spec.hexFile);
            if (table == null) {
                table = loadZipTable(opener, spec.hexFile);
                tables.put(spec.hexFile, table);
            }
            long packed = table.find(cp);
            if (packed >= 0L) {
                int offset = (int) (packed >>> 8);
                int byteLen = (int) (packed & 0xFFL);
                SizeOverride ov = spec.findOverride(cp);
                return encodeReply(cp, table.arena, offset, byteLen, ov, out);
            }
        }
        return 0L;
    }

    private static InputStream openFromResourceManager(ResourceManager rm, String canonicalId) throws IOException {
        Identifier id = Identifier.tryParse(canonicalId);
        if (id == null || !canonicalId.equals(id.toString())) {
            return null;
        }
        Optional<Resource> opt;
        try {
            opt = rm.getResource(id);
        } catch (RuntimeException ex) {
            return null;
        }
        if (opt == null || opt.isEmpty()) {
            return null;
        }
        return opt.get().open();
    }

    private static List<ProviderSpec> loadProviders(ResourceOpener opener) {
        byte[] raw;
        try (InputStream in = opener.open(UNIFONT_JSON_ID)) {
            if (in == null) {
                return List.of();
            }
            raw = readBounded(in, MAX_FONT_JSON_BYTES);
        } catch (IOException | RuntimeException ex) {
            return List.of();
        }
        if (raw == null || raw.length == 0) {
            return List.of();
        }
        return parseUnifontJson(raw);
    }

    static List<ProviderSpec> parseUnifontJson(byte[] jsonBytes) {
        if (jsonBytes == null || jsonBytes.length == 0 || jsonBytes.length > MAX_FONT_JSON_BYTES) {
            return List.of();
        }
        JsonElement rootEl;
        try {
            rootEl = JsonParser.parseString(new String(jsonBytes, StandardCharsets.UTF_8));
        } catch (RuntimeException ex) {
            return List.of();
        }
        if (rootEl == null || !rootEl.isJsonObject()) {
            return List.of();
        }
        JsonElement provEl = rootEl.getAsJsonObject().get("providers");
        if (provEl == null || !provEl.isJsonArray()) {
            return List.of();
        }
        JsonArray arr = provEl.getAsJsonArray();
        List<ProviderSpec> out = new ArrayList<>();
        for (int i = 0, n = arr.size(); i < n; i++) {
            JsonElement item = arr.get(i);
            if (item == null || !item.isJsonObject()) {
                return List.of();
            }
            JsonObject obj = item.getAsJsonObject();
            String type = getStrictString(obj.get("type"));
            if (type == null) {
                return List.of();
            }
            if (!"unihex".equals(type)) {
                continue;
            }
            if (out.size() >= MAX_PROVIDERS) {
                return List.of();
            }
            String hexFile = normalizeHexFileId(getStrictString(obj.get("hex_file")));
            if (hexFile == null) {
                return List.of();
            }
            Boolean filterJp = null;
            Boolean filterUniform = null;
            JsonElement filterEl = obj.get("filter");
            if (filterEl != null) {
                if (!filterEl.isJsonObject()) {
                    return List.of();
                }
                JsonObject fobj = filterEl.getAsJsonObject();
                for (Map.Entry<String, JsonElement> fe : fobj.entrySet()) {
                    JsonElement fv = fe.getValue();
                    if (fv == null || !fv.isJsonPrimitive() || !fv.getAsJsonPrimitive().isBoolean()) {
                        return List.of();
                    }
                    boolean b = fv.getAsBoolean();
                    if ("jp".equals(fe.getKey())) {
                        filterJp = Boolean.valueOf(b);
                    } else if ("uniform".equals(fe.getKey())) {
                        filterUniform = Boolean.valueOf(b);
                    }
                }
            }
            List<SizeOverride> overrides = List.of();
            JsonElement ovEl = obj.get("size_overrides");
            if (ovEl != null) {
                if (!ovEl.isJsonArray()) {
                    return List.of();
                }
                JsonArray ovArr = ovEl.getAsJsonArray();
                if (ovArr.size() > MAX_OVERRIDES_PER_PROVIDER) {
                    return List.of();
                }
                List<SizeOverride> parsed = new ArrayList<>(ovArr.size());
                for (int j = 0, m = ovArr.size(); j < m; j++) {
                    SizeOverride ov = parseSizeOverride(ovArr.get(j));
                    if (ov == null) {
                        return List.of();
                    }
                    parsed.add(ov);
                }
                overrides = List.copyOf(parsed);
            }
            out.add(new ProviderSpec(hexFile, filterJp, filterUniform, overrides));
        }
        return List.copyOf(out);
    }

    private static SizeOverride parseSizeOverride(JsonElement el) {
        if (el == null || !el.isJsonObject()) {
            return null;
        }
        JsonObject obj = el.getAsJsonObject();
        int from = parseSingleScalar(getStrictString(obj.get("from")));
        int to = parseSingleScalar(getStrictString(obj.get("to")));
        Integer left = getStrictInt(obj.get("left"));
        Integer right = getStrictInt(obj.get("right"));
        if (from < 0 || to < 0 || from > to || left == null || right == null) {
            return null;
        }
        int lv = left.intValue();
        int rv = right.intValue();
        if (lv < 0 || rv < lv || rv > MAX_OVERRIDE_COL) {
            return null;
        }
        return new SizeOverride(from, to, lv, rv);
    }

    private static String getStrictString(JsonElement el) {
        if (el == null || !el.isJsonPrimitive()) {
            return null;
        }
        JsonPrimitive p = el.getAsJsonPrimitive();
        return p.isString() ? p.getAsString() : null;
    }

    private static Integer getStrictInt(JsonElement el) {
        if (el == null || !el.isJsonPrimitive()) {
            return null;
        }
        JsonPrimitive p = el.getAsJsonPrimitive();
        if (!p.isNumber()) {
            return null;
        }
        try {
            return Integer.valueOf(Integer.parseInt(p.getAsString()));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static int parseSingleScalar(String s) {
        if (s == null || s.isEmpty() || s.codePointCount(0, s.length()) != 1) {
            return -1;
        }
        int cp = s.codePointAt(0);
        return isValidScalar(cp) ? cp : -1;
    }

    static String normalizeHexFileId(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > 256) {
            return null;
        }
        int colon = raw.indexOf(':');
        String ns;
        String path;
        if (colon < 0) {
            ns = "minecraft";
            path = raw;
        } else {
            if (raw.indexOf(':', colon + 1) >= 0) {
                return null;
            }
            ns = raw.substring(0, colon);
            path = raw.substring(colon + 1);
        }
        if (ns.isEmpty() || path.isEmpty() || !path.endsWith(".zip") || path.startsWith("/") || path.contains("//")) {
            return null;
        }
        for (int i = 0; i < ns.length(); i++) {
            char c = ns.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.')) {
                return null;
            }
        }
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.' || c == '/')) {
                return null;
            }
        }
        if (hasDotDotSegment(path)) {
            return null;
        }
        return ns + ":" + path;
    }

    private static boolean hasDotDotSegment(String path) {
        int start = 0;
        int n = path.length();
        while (start <= n) {
            int slash = path.indexOf('/', start);
            int end = slash < 0 ? n : slash;
            if (end - start == 2 && path.charAt(start) == '.' && path.charAt(start + 1) == '.') {
                return true;
            }
            if (slash < 0) {
                break;
            }
            start = slash + 1;
        }
        return false;
    }

    private static boolean isSafeZipEntryName(String name) {
        if (name == null || name.isEmpty() || name.length() > 512) {
            return false;
        }
        if (name.startsWith("/") || name.indexOf('\\') >= 0) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return false;
            }
        }
        return !hasDotDotSegment(name);
    }

    private HexTable loadZipTable(ResourceOpener opener, String hexFile) {
        byte[] zipBytes;
        try (InputStream in = opener.open(hexFile)) {
            if (in == null) {
                return HexTable.EMPTY;
            }
            zipBytes = readBounded(in, maxZipCompressedBytes);
        } catch (IOException | RuntimeException ex) {
            return HexTable.EMPTY;
        }
        if (zipBytes == null || zipBytes.length < 4 || zipBytes[0] != 'P' || zipBytes[1] != 'K') {
            return HexTable.EMPTY;
        }
        boolean localHdr = zipBytes[2] == 3 && zipBytes[3] == 4;
        boolean emptyEocd = zipBytes[2] == 5 && zipBytes[3] == 6;
        if (!localHdr && !emptyEocd) {
            return HexTable.EMPTY;
        }
        if (emptyEocd) {
            return HexTable.EMPTY;
        }
        HexTable.Builder builder = new HexTable.Builder(maxGlyphsPerZip);
        byte[] chunk = new byte[8192];
        byte[] lineBuf = new byte[MAX_HEX_LINE_BYTES];
        byte[] decoded = new byte[64];
        int entries = 0;
        long totalUncompressed = 0L;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries++;
                if (entries > maxZipEntries) {
                    return HexTable.EMPTY;
                }
                String name = entry.getName();
                if (!isSafeZipEntryName(name)) {
                    return HexTable.EMPTY;
                }
                if (entry.isDirectory() || !name.toLowerCase(Locale.ROOT).endsWith(".hex")) {
                    zis.closeEntry();
                    continue;
                }
                int lineLen = 0;
                boolean discardLine = false;
                int n;
                while ((n = zis.read(chunk)) != -1) {
                    totalUncompressed += n;
                    if (totalUncompressed > maxZipUncompressedBytes) {
                        return HexTable.EMPTY;
                    }
                    for (int i = 0; i < n; i++) {
                        byte b = chunk[i];
                        if (b == '\n') {
                            if (!discardLine && lineLen > 0) {
                                if (!ingestHexLine(builder, lineBuf, lineLen, decoded)) {
                                    return HexTable.EMPTY;
                                }
                            }
                            lineLen = 0;
                            discardLine = false;
                        } else if (!discardLine) {
                            if (lineLen < MAX_HEX_LINE_BYTES) {
                                lineBuf[lineLen++] = b;
                            } else {
                                discardLine = true;
                            }
                        }
                    }
                }
                if (!discardLine && lineLen > 0) {
                    if (!ingestHexLine(builder, lineBuf, lineLen, decoded)) {
                        return HexTable.EMPTY;
                    }
                }
                zis.closeEntry();
            }
        } catch (IOException | RuntimeException ex) {
            return HexTable.EMPTY;
        }
        return builder.build();
    }

    /**
     * Parses one GNU Unifont {@code .hex} line. Malformed lines are skipped (returns {@code true});
     * returns {@code false} only when the per-zip glyph cap is exceeded (fail closed).
     */
    private static boolean ingestHexLine(HexTable.Builder builder, byte[] line, int len, byte[] decoded) {
        int end = len;
        while (end > 0 && (line[end - 1] == '\r' || line[end - 1] == '\n')) {
            end--;
        }
        if (end == 0) {
            return true;
        }
        int colon = -1;
        int scanMax = Math.min(end, 7);
        for (int i = 0; i < scanMax; i++) {
            if (line[i] == ':') {
                colon = i;
                break;
            }
        }
        if (colon < 4 || colon > 6) {
            return true;
        }
        int hexLen = end - (colon + 1);
        if (hexLen != 32 && hexLen != 64 && hexLen != 96 && hexLen != 128) {
            return true;
        }
        int cp = 0;
        for (int i = 0; i < colon; i++) {
            int nib = hexNibble(line[i]);
            if (nib < 0) {
                return true;
            }
            cp = (cp << 4) | nib;
        }
        if (!isValidScalar(cp)) {
            return true;
        }
        int byteLen = hexLen >>> 1;
        int p = colon + 1;
        for (int i = 0; i < byteLen; i++) {
            int hi = hexNibble(line[p++]);
            int lo = hexNibble(line[p++]);
            if (hi < 0 || lo < 0) {
                return true;
            }
            decoded[i] = (byte) ((hi << 4) | lo);
        }
        return builder.put(cp, decoded, byteLen);
    }

    private static long encodeReply(int cp, byte[] arena, int offset, int byteLen, SizeOverride ov, byte[] out) {
        int cpDigits = cp <= 0xFFFF ? 4 : (cp <= 0xFFFFF ? 5 : 6);
        int lineLen = cpDigits + 1 + (byteLen * 2);
        if (lineLen > HostQueryCodec.UNIHEX_GLYPH_MAX_LINE_BYTES) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        if (ov != null) {
            out[0] = (byte) HostQueryCodec.UNIHEX_FLAG_HAS_OVERRIDE;
            out[1] = (byte) ov.left;
            out[2] = (byte) ov.right;
        } else {
            out[0] = 0;
            out[1] = 0;
            out[2] = 0;
        }
        out[3] = (byte) lineLen;
        int pos = HostQueryCodec.UNIHEX_GLYPH_REPLY_HDR_BYTES;
        for (int shift = (cpDigits - 1) * 4; shift >= 0; shift -= 4) {
            out[pos++] = HEX_UPPER[(cp >>> shift) & 0xF];
        }
        out[pos++] = ':';
        for (int i = 0; i < byteLen; i++) {
            int v = arena[offset + i] & 0xFF;
            out[pos++] = HEX_UPPER[v >>> 4];
            out[pos++] = HEX_UPPER[v & 0xF];
        }
        return pos;
    }

    private static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.min(maxBytes, 8192));
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            if (n > maxBytes - total) {
                return null;
            }
            bos.write(buf, 0, n);
            total += n;
        }
        return bos.toByteArray();
    }

    private static int hexNibble(byte b) {
        if (b >= '0' && b <= '9') {
            return b - '0';
        }
        if (b >= 'A' && b <= 'F') {
            return 10 + (b - 'A');
        }
        if (b >= 'a' && b <= 'f') {
            return 10 + (b - 'a');
        }
        return -1;
    }

    static boolean isValidScalar(int cp) {
        return cp >= 0 && cp <= Character.MAX_CODE_POINT
            && (cp < Character.MIN_SURROGATE || cp > Character.MAX_SURROGATE);
    }

    /** Compact open-addressed codepoint-to-bitmap table backed by a single flat {@code byte[]} arena. */
    private static final class HexTable {
        static final HexTable EMPTY = new HexTable(new int[0], new long[0], new byte[0]);

        final int[] keys;
        final long[] vals;
        final byte[] arena;

        private HexTable(int[] keys, long[] vals, byte[] arena) {
            this.keys = keys;
            this.vals = vals;
            this.arena = arena;
        }

        long find(int cp) {
            int len = keys.length;
            if (len == 0) {
                return -1L;
            }
            int mask = len - 1;
            int slot = mix(cp) & mask;
            while (true) {
                int k = keys[slot];
                if (k == cp) {
                    return vals[slot];
                }
                if (k < 0) {
                    return -1L;
                }
                slot = (slot + 1) & mask;
            }
        }

        private static int mix(int x) {
            int h = x * 0x9E3779B9;
            return h ^ (h >>> 16);
        }

        static final class Builder {
            private final int maxGlyphs;
            private int[] keys;
            private long[] vals;
            private int size;
            private byte[] arena = new byte[1024];
            private int arenaLen;

            Builder(int maxGlyphs) {
                this.maxGlyphs = maxGlyphs;
                this.keys = new int[64];
                Arrays.fill(this.keys, -1);
                this.vals = new long[64];
            }

            boolean put(int cp, byte[] data, int byteLen) {
                if ((size + 1) * 10 >= keys.length * 7) {
                    rehash(keys.length << 1);
                }
                int mask = keys.length - 1;
                int slot = mix(cp) & mask;
                while (true) {
                    int k = keys[slot];
                    if (k == cp) {
                        int off = appendArena(data, byteLen);
                        vals[slot] = (((long) off) << 8) | (byteLen & 0xFFL);
                        return true;
                    }
                    if (k < 0) {
                        if (size >= maxGlyphs) {
                            return false;
                        }
                        int off = appendArena(data, byteLen);
                        keys[slot] = cp;
                        vals[slot] = (((long) off) << 8) | (byteLen & 0xFFL);
                        size++;
                        return true;
                    }
                    slot = (slot + 1) & mask;
                }
            }

            private int appendArena(byte[] data, int byteLen) {
                int need = arenaLen + byteLen;
                if (need > arena.length) {
                    int next = arena.length;
                    while (next < need) {
                        next <<= 1;
                    }
                    arena = Arrays.copyOf(arena, next);
                }
                int off = arenaLen;
                System.arraycopy(data, 0, arena, off, byteLen);
                arenaLen = need;
                return off;
            }

            private void rehash(int newCap) {
                int[] oldK = keys;
                long[] oldV = vals;
                int[] nk = new int[newCap];
                Arrays.fill(nk, -1);
                long[] nv = new long[newCap];
                int mask = newCap - 1;
                for (int i = 0; i < oldK.length; i++) {
                    int k = oldK[i];
                    if (k >= 0) {
                        int slot = mix(k) & mask;
                        while (nk[slot] >= 0) {
                            slot = (slot + 1) & mask;
                        }
                        nk[slot] = k;
                        nv[slot] = oldV[i];
                    }
                }
                keys = nk;
                vals = nv;
            }

            HexTable build() {
                if (size == 0) {
                    return EMPTY;
                }
                byte[] trimmed = arenaLen == arena.length ? arena : Arrays.copyOf(arena, arenaLen);
                return new HexTable(keys, vals, trimmed);
            }
        }
    }
}
