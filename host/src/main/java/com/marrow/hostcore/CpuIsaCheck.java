package com.marrow.hostcore;

import java.io.BufferedReader;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pre-load {@code x86-64-v3} CPU ISA check run before {@code SymbolLookup.libraryLookup} maps the
 * native Marrow runtime (avoiding a raw {@code SIGILL} on pre-Haswell / {@code x86-64-v2} hosts).
 *
 * <p>Blood {@code 0.0.25} defaults to {@code x86-64-v3} on {@code x86_64}. This guard is a no-op on
 * non-{@code x86_64} architectures (such as {@code aarch64}) and returns {@link Status#UNKNOWN}
 * (allowing load) whenever host CPU features cannot be determined reliably, so a valid
 * {@code x86-64-v3} CPU is never falsely blocked.
 *
 * <p>Self-built legacy binaries compiled with {@code BLOOD_CPU=x86-64-v2} (or
 * {@code BLOOD_CPU=generic}) are allowed automatically when an ELF64
 * {@code GNU_PROPERTY_X86_ISA_1_NEEDED} note explicitly declares {@code <= x86-64-v2}, or on any
 * platform when {@code -Dmarrow.isa.allow_legacy=true} is passed.
 */
public final class CpuIsaCheck {
    /** Host-only JVM system property allowing native library load when {@code x86-64-v3} is absent. */
    public static final String PROP_ALLOW_LEGACY = "marrow.isa.allow_legacy";
    /** Diagnostic code emitted when a native library load is blocked by a missing ISA feature. */
    public static final String DIAG_CODE = "CPU_ISA_UNSUPPORTED";

    /** Required Linux {@code /proc/cpuinfo} flags for {@code x86-64-v3} (plus {@code abm}/{@code lzcnt}). */
    private static final String[] REQUIRED_LINUX_FLAGS = {
        "avx", "avx2", "bmi1", "bmi2", "f16c", "fma", "movbe", "xsave"
    };

    // Windows kernel32 IsProcessorFeaturePresent constants (winnt.h).
    static final int PF_SSSE3_INSTRUCTIONS_AVAILABLE = 36;
    static final int PF_SSE4_2_INSTRUCTIONS_AVAILABLE = 38;
    static final int PF_AVX_INSTRUCTIONS_AVAILABLE = 39;
    static final int PF_AVX2_INSTRUCTIONS_AVAILABLE = 40;

    // ELF64 GNU property note constants.
    private static final int ELF64_EHDR_SIZE = 64;
    private static final int ELF64_PHDR_SIZE = 56;
    private static final int EM_X86_64 = 62;
    private static final int PT_NOTE = 4;
    private static final int PT_GNU_PROPERTY = 0x6474_E553;
    private static final int NT_GNU_PROPERTY_TYPE_0 = 5;
    private static final int GNU_PROPERTY_X86_ISA_1_NEEDED = 0xC000_8002;
    private static final int GNU_X86_ISA_V1_OR_V2_MASK = 0x3;
    private static final int MAX_NOTE_BYTES = 65_536;
    private static final int MAX_PHNUM = 128;

    /** Outcome of probing the host CPU for {@code x86-64-v3}. */
    public enum Status {
        /** Host is non-{@code x86_64} or confirmed to support {@code x86-64-v3}. */
        SUPPORTED,
        /** Host is {@code x86_64} and confirmed to lack one or more {@code x86-64-v3} features. */
        UNSUPPORTED,
        /** Host features could not be determined reliably; callers must not block. */
        UNKNOWN
    }

    /** ISA requirement parsed from an ELF64 {@code GNU_PROPERTY_X86_ISA_1_NEEDED} note. */
    public enum ElfIsa {
        /** Note is present, non-zero, and requires only {@code x86-64-v1} / {@code x86-64-v2}. */
        BELOW_V3,
        /** Note is present and requires {@code x86-64-v3} or higher. */
        REQUIRES_V3_OR_HIGHER,
        /** Not an ELF64 {@code x86_64} file, unreadable, or no {@code ISA_1_NEEDED} note present. */
        UNKNOWN
    }

    /** Host CPU probe result. */
    public record Result(Status status, List<String> missingFeatures) {
        static final Result SUPPORTED = new Result(Status.SUPPORTED, List.of());
        static final Result UNKNOWN = new Result(Status.UNKNOWN, List.of());
    }

    /** Pre-load decision for a specific native library path. */
    public record Decision(boolean allowed, Result host, ElfIsa elfIsa, String message) {}

    private static volatile Result cachedHost;

    private CpuIsaCheck() {}

    /** Returns {@code true} when {@code osArch} denotes 64-bit x86 ({@code amd64} or {@code x86_64}). */
    static boolean isX86_64(String osArch) {
        if (osArch == null) {
            return false;
        }
        String a = osArch.trim().toLowerCase(Locale.ROOT);
        return "amd64".equals(a) || "x86_64".equals(a) || "x86-64".equals(a) || "x64".equals(a);
    }

    /** Probes (and caches) the current host CPU for {@code x86-64-v3} support. */
    public static Result detectHost() {
        Result r = cachedHost;
        if (r != null) {
            return r;
        }
        r = detectHost(System.getProperty("os.name"), System.getProperty("os.arch"), Path.of("/proc/cpuinfo"));
        cachedHost = r;
        return r;
    }

    static Result detectHost(String osName, String osArch, Path procCpuInfo) {
        if (!isX86_64(osArch)) {
            return Result.SUPPORTED;
        }
        if (osName == null) {
            return Result.UNKNOWN;
        }
        String os = osName.trim().toLowerCase(Locale.ROOT);
        if (os.contains("linux")) {
            return checkLinuxCpuInfoFile(procCpuInfo);
        }
        if (os.contains("win")) {
            return checkWindowsFeatures();
        }
        return Result.UNKNOWN;
    }

    /** Reads the first {@code flags :} line from {@code procCpuInfo}; returns {@link Status#UNKNOWN} on error. */
    static Result checkLinuxCpuInfoFile(Path procCpuInfo) {
        if (procCpuInfo == null) {
            return Result.UNKNOWN;
        }
        try (BufferedReader br = Files.newBufferedReader(procCpuInfo, StandardCharsets.UTF_8)) {
            String line;
            while ((line = br.readLine()) != null) {
                int colon = line.indexOf(':');
                if (colon <= 0) {
                    continue;
                }
                if ("flags".equalsIgnoreCase(line.substring(0, colon).trim())) {
                    return parseLinuxFlagsValue(line.substring(colon + 1));
                }
            }
            return Result.UNKNOWN;
        } catch (IOException | RuntimeException e) {
            return Result.UNKNOWN;
        }
    }

    /** Parses the first {@code flags :} line from raw {@code /proc/cpuinfo} text. */
    static Result checkLinuxCpuInfo(String content) {
        if (content == null || content.isEmpty()) {
            return Result.UNKNOWN;
        }
        int len = content.length();
        int start = 0;
        while (start < len) {
            int nl = content.indexOf('\n', start);
            int end = nl < 0 ? len : nl;
            String line = content.substring(start, end);
            int colon = line.indexOf(':');
            if (colon > 0 && "flags".equalsIgnoreCase(line.substring(0, colon).trim())) {
                return parseLinuxFlagsValue(line.substring(colon + 1));
            }
            start = end + 1;
        }
        return Result.UNKNOWN;
    }

    private static Result parseLinuxFlagsValue(String rawFlags) {
        if (rawFlags == null) {
            return Result.UNKNOWN;
        }
        String trimmed = rawFlags.trim();
        if (trimmed.isEmpty()) {
            return Result.UNKNOWN;
        }
        String[] toks = trimmed.toLowerCase(Locale.ROOT).split("\\s+");
        Set<String> present = new HashSet<>(toks.length * 2);
        Collections.addAll(present, toks);
        List<String> missing = new ArrayList<>();
        for (String req : REQUIRED_LINUX_FLAGS) {
            if (!present.contains(req)) {
                missing.add(req);
            }
        }
        // Linux reports LZCNT as "abm" on Intel/AMD; accept "lzcnt" for virtualized/alt outputs.
        // Intentionally omit "osxsave": some kernels omit it even when exposing avx/avx2 (which
        // the kernel only sets when OSXSAVE/XCR0 is enabled).
        if (!present.contains("abm") && !present.contains("lzcnt")) {
            missing.add("abm");
        }
        return missing.isEmpty() ? Result.SUPPORTED : new Result(Status.UNSUPPORTED, List.copyOf(missing));
    }

    @SuppressWarnings("restricted")
    private static Result checkWindowsFeatures() {
        try (Arena arena = Arena.ofConfined()) {
            SymbolLookup k32 = SymbolLookup.libraryLookup("kernel32", arena);
            MethodHandle fn = Linker.nativeLinker().downcallHandle(
                k32.findOrThrow("IsProcessorFeaturePresent"),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT),
                Linker.Option.critical(false)
            );
            boolean avx2 = ((int) fn.invokeExact(PF_AVX2_INSTRUCTIONS_AVAILABLE)) != 0;
            if (avx2) {
                return Result.SUPPORTED;
            }
            boolean avx = ((int) fn.invokeExact(PF_AVX_INSTRUCTIONS_AVAILABLE)) != 0;
            boolean sse42 = ((int) fn.invokeExact(PF_SSE4_2_INSTRUCTIONS_AVAILABLE)) != 0;
            boolean ssse3 = ((int) fn.invokeExact(PF_SSSE3_INSTRUCTIONS_AVAILABLE)) != 0;
            return evaluateWindowsFeatures(ssse3, sse42, avx, false);
        } catch (VirtualMachineError err) {
            throw err;
        } catch (Throwable t) {
            return Result.UNKNOWN;
        }
    }

    /**
     * Evaluates Windows {@code IsProcessorFeaturePresent} results. If all of {@code SSSE3},
     * {@code SSE4.2}, {@code AVX}, and {@code AVX2} return {@code false}, returns
     * {@link Status#UNKNOWN} so older Windows 10 builds that predate feature IDs {@code 36..40}
     * cannot falsely block a valid {@code x86-64-v3} CPU.
     */
    static Result evaluateWindowsFeatures(boolean ssse3, boolean sse42, boolean avx, boolean avx2) {
        if (avx2) {
            return Result.SUPPORTED;
        }
        if (!ssse3 && !sse42 && !avx) {
            return Result.UNKNOWN;
        }
        List<String> missing = avx ? List.of("avx2") : List.of("avx", "avx2");
        return new Result(Status.UNSUPPORTED, missing);
    }

    /**
     * Inspects an ELF64 little-endian {@code x86_64} binary's {@code PT_GNU_PROPERTY} (or
     * {@code PT_NOTE}) segment for {@code GNU_PROPERTY_X86_ISA_1_NEEDED}. Only called when the
     * host CPU is {@link Status#UNSUPPORTED}.
     */
    static ElfIsa readElfX86IsaNeeded(Path libPath) {
        if (libPath == null || !Files.isRegularFile(libPath)) {
            return ElfIsa.UNKNOWN;
        }
        try (FileChannel ch = FileChannel.open(libPath, StandardOpenOption.READ)) {
            long fileSize = ch.size();
            if (fileSize < ELF64_EHDR_SIZE) {
                return ElfIsa.UNKNOWN;
            }
            ByteBuffer eh = ByteBuffer.allocate(ELF64_EHDR_SIZE).order(ByteOrder.LITTLE_ENDIAN);
            if (!readFully(ch, 0L, eh)) {
                return ElfIsa.UNKNOWN;
            }
            if (eh.get(0) != 0x7F || eh.get(1) != 'E' || eh.get(2) != 'L' || eh.get(3) != 'F'
                || eh.get(4) != 2 || eh.get(5) != 1) {
                return ElfIsa.UNKNOWN;
            }
            if ((eh.getShort(18) & 0xFFFF) != EM_X86_64) {
                return ElfIsa.UNKNOWN;
            }
            long phoff = eh.getLong(32);
            int phentsize = eh.getShort(54) & 0xFFFF;
            int phnum = eh.getShort(56) & 0xFFFF;
            if (phoff < ELF64_EHDR_SIZE || phentsize < ELF64_PHDR_SIZE || phnum == 0 || phnum > MAX_PHNUM) {
                return ElfIsa.UNKNOWN;
            }
            long phBytes = (long) phentsize * phnum;
            if (phoff > fileSize || phBytes > fileSize - phoff) {
                return ElfIsa.UNKNOWN;
            }
            ByteBuffer ph = ByteBuffer.allocate((int) phBytes).order(ByteOrder.LITTLE_ENDIAN);
            if (!readFully(ch, phoff, ph)) {
                return ElfIsa.UNKNOWN;
            }
            for (int i = 0; i < phnum; i++) {
                int base = i * phentsize;
                int pType = ph.getInt(base);
                if (pType != PT_GNU_PROPERTY && pType != PT_NOTE) {
                    continue;
                }
                long pOff = ph.getLong(base + 8);
                long pFilesz = ph.getLong(base + 32);
                long pAlign = ph.getLong(base + 48);
                if (pFilesz < 16L || pFilesz > MAX_NOTE_BYTES || pOff < 0L || pOff > fileSize || pFilesz > fileSize - pOff) {
                    continue;
                }
                int align = (pType == PT_GNU_PROPERTY || pAlign == 8L) ? 8 : 4;
                ByteBuffer note = ByteBuffer.allocate((int) pFilesz).order(ByteOrder.LITTLE_ENDIAN);
                if (!readFully(ch, pOff, note)) {
                    continue;
                }
                ElfIsa found = parseGnuPropertyNotes(note, align);
                if (found != ElfIsa.UNKNOWN) {
                    return found;
                }
            }
            return ElfIsa.UNKNOWN;
        } catch (IOException | RuntimeException e) {
            return ElfIsa.UNKNOWN;
        }
    }

    private static ElfIsa parseGnuPropertyNotes(ByteBuffer buf, int align) {
        int limit = buf.capacity();
        int pos = 0;
        while (pos <= limit - 12) {
            int namesz = buf.getInt(pos);
            int descsz = buf.getInt(pos + 4);
            int type = buf.getInt(pos + 8);
            if (namesz < 0 || descsz < 0 || namesz > limit || descsz > limit) {
                return ElfIsa.UNKNOWN;
            }
            int nameOff = pos + 12;
            int descOff = alignUp(nameOff + namesz, align);
            int descPad = alignUp(descsz, align);
            if (descOff < nameOff || descOff > limit || descsz > limit - descOff) {
                return ElfIsa.UNKNOWN;
            }
            if (type == NT_GNU_PROPERTY_TYPE_0 && namesz == 4
                && buf.get(nameOff) == 'G' && buf.get(nameOff + 1) == 'N'
                && buf.get(nameOff + 2) == 'U' && buf.get(nameOff + 3) == 0) {
                int p = descOff;
                int pEnd = descOff + descsz;
                while (p <= pEnd - 8) {
                    int prType = buf.getInt(p);
                    int prDatasz = buf.getInt(p + 4);
                    if (prDatasz < 0 || prDatasz > pEnd - (p + 8)) {
                        break;
                    }
                    if (prType == GNU_PROPERTY_X86_ISA_1_NEEDED && prDatasz == 4) {
                        int needed = buf.getInt(p + 8);
                        if (needed != 0) {
                            return (needed & ~GNU_X86_ISA_V1_OR_V2_MASK) == 0
                                ? ElfIsa.BELOW_V3
                                : ElfIsa.REQUIRES_V3_OR_HIGHER;
                        }
                    }
                    p += 8 + alignUp(prDatasz, 8);
                }
            }
            long next = (long) descOff + descPad;
            if (next <= pos || next > limit) {
                break;
            }
            pos = (int) next;
        }
        return ElfIsa.UNKNOWN;
    }

    private static int alignUp(int v, int align) {
        int m = align - 1;
        return (v + m) & ~m;
    }

    private static boolean readFully(FileChannel ch, long pos, ByteBuffer dst) throws IOException {
        long cur = pos;
        while (dst.hasRemaining()) {
            int n = ch.read(dst, cur);
            if (n < 0) {
                return false;
            }
            cur += n;
        }
        return true;
    }

    /** Evaluates whether {@code libPath} may be loaded on the current host CPU. */
    public static Decision evaluateForLibrary(Path libPath) {
        Result host = detectHost();
        if (host.status() != Status.UNSUPPORTED) {
            return new Decision(true, host, ElfIsa.UNKNOWN, "");
        }
        boolean allowLegacy = Boolean.getBoolean(PROP_ALLOW_LEGACY);
        ElfIsa elfIsa = allowLegacy ? ElfIsa.UNKNOWN : readElfX86IsaNeeded(libPath);
        return evaluate(host, elfIsa, allowLegacy, libPath != null ? libPath.getFileName().toString() : "native library");
    }

    /** Pure decision helper for unit tests and {@link #evaluateForLibrary(Path)}. */
    static Decision evaluate(Result host, ElfIsa elfIsa, boolean allowLegacy, String libName) {
        if (host == null || host.status() != Status.UNSUPPORTED) {
            return new Decision(true, host != null ? host : Result.UNKNOWN, elfIsa, "");
        }
        if (allowLegacy || elfIsa == ElfIsa.BELOW_V3) {
            return new Decision(true, host, elfIsa, "");
        }
        String missing = String.join(", ", host.missingFeatures());
        String name = (libName == null || libName.isBlank()) ? "native library" : libName;
        String msg = "Refusing to load " + name + " before SIGILL: this x86_64 CPU is missing required "
            + "x86-64-v3 features [" + missing + "]. Prebuilt Marrow x86_64 binaries and default "
            + ".clot packs require x86-64-v3 (Intel Haswell, AMD Excavator/Zen, or newer). "
            + "Rebuild Marrow and your .clot packs from source with BLOOD_CPU=x86-64-v2 "
            + "(or BLOOD_CPU=generic), and pass -D" + PROP_ALLOW_LEGACY + "=true if your custom "
            + "binary is already built for this CPU.";
        return new Decision(false, host, elfIsa, msg);
    }
}
