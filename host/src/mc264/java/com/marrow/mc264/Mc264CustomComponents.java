package com.marrow.mc264;

import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.Codec;
import io.netty.buffer.ByteBuf;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;

/**
 * Dedicated-server-safe registry and lookup table for declarative {@code MEXT}/{@code MDCI}
 * namespaced {@code i32} {@link DataComponentType}s (#4058).
 *
 * <p>Registers entries into {@link BuiltInRegistries#DATA_COMPONENT_TYPE} in deterministic
 * unsigned-{@code idHash} order before blocks and items so client and server numeric registry IDs
 * match identically for {@code DataComponentType.STREAM_CODEC}. Uses zero
 * {@code net.minecraft.client.*} imports, zero reflection, and triggers zero Minecraft
 * {@code <clinit>} during static initialization, {@link #isRegisteredIntComponent},
 * {@link #generation}, or {@link #revertToVanilla}.
 *
 * <p>Client-only caches ({@code Mc264TooltipBridge}, {@code Mc264ItemMarks}) compare
 * {@link #generation()} alongside {@code DATA_COMPONENT_TYPE.size()} so 1-for-1 registry swaps
 * invalidate cleanly without referencing client classes from server code.
 */
public final class Mc264CustomComponents {
    private static final AtomicLong GENERATION = new AtomicLong(0L);
    private static volatile Set<String> registeredIds = Set.of();
    private static volatile Long2ObjectOpenHashMap<DataComponentType<Integer>> byHash =
        new Long2ObjectOpenHashMap<>(0);
    private static volatile boolean hasAny;

    private Mc264CustomComponents() {}

    /** Monotonic generation incremented on every registration batch or revert (catches 1-for-1 swaps). */
    public static long generation() {
        return GENERATION.get();
    }

    /** Returns {@code true} when {@code keyId} is a registered Marrow {@code MDCI} {@code i32} component. */
    public static boolean isRegisteredIntComponent(String keyId) {
        return hasAny && keyId != null && registeredIds.contains(keyId);
    }

    /** Returns the registered {@code DataComponentType<Integer>} for {@code compHash}, or {@code null}. */
    public static DataComponentType<Integer> getByHash(long compHash) {
        if (!hasAny || compHash == 0L) {
            return null;
        }
        return byHash.get(compHash);
    }

    /** Returns the number of currently tracked Marrow {@code MDCI} {@code i32} components. */
    static int registeredCount() {
        return registeredIds.size();
    }

    /**
     * Builds a persistent, network-synchronized {@code DataComponentType<Integer>} for
     * {@code [minVal, maxVal]}. Uses {@link Codec#INT} and {@link ByteBufCodecs#VAR_INT} for the
     * full {@code i32} range, or {@link Codec#intRange} and a range-checked {@code VAR_INT}
     * {@link StreamCodec} (throwing {@link IllegalArgumentException}, which Netty's
     * {@code ByteToMessageDecoder} wraps into {@code DecoderException}, keeping the compile-only
     * 18-JAR classpath free of {@code netty-codec}).
     */
    static DataComponentType<Integer> buildIntComponentType(String id, int minVal, int maxVal) {
        if (minVal > maxVal) {
            throw new IllegalArgumentException("MDCI invalid bounds for " + id + ": " + minVal + " > " + maxVal);
        }
        final Codec<Integer> codec;
        final StreamCodec<ByteBuf, Integer> streamCodec;
        if (minVal == Integer.MIN_VALUE && maxVal == Integer.MAX_VALUE) {
            codec = Codec.INT;
            streamCodec = ByteBufCodecs.VAR_INT;
        } else {
            codec = Codec.intRange(minVal, maxVal);
            streamCodec = StreamCodec.of(
                (buf, val) -> {
                    int v = val.intValue();
                    if (v < minVal || v > maxVal) {
                        throw new IllegalArgumentException(
                            "Component " + id + " value " + v + " outside [" + minVal + ", " + maxVal + "]");
                    }
                    ByteBufCodecs.VAR_INT.encode(buf, val);
                },
                buf -> {
                    int v = ByteBufCodecs.VAR_INT.decode(buf).intValue();
                    if (v < minVal || v > maxVal) {
                        throw new IllegalArgumentException(
                            "Component " + id + " value " + v + " outside [" + minVal + ", " + maxVal + "]");
                    }
                    return Integer.valueOf(v);
                }
            );
        }
        return DataComponentType.<Integer>builder()
            .persistent(codec)
            .networkSynchronized(streamCodec)
            .build();
    }

    /**
     * Registers {@code defs} into {@link BuiltInRegistries#DATA_COMPONENT_TYPE} in deterministic
     * unsigned-{@code idHash} order. Rejects invalid/reserved IDs, inverted bounds, and duplicate
     * or already-registered keys with a diagnostic warning.
     */
    static synchronized int registerAll(McntExtDir.IntComponentDef[] defs, HostDiagRing diag) {
        if (defs == null || defs.length == 0) {
            return 0;
        }
        McntExtDir.IntComponentDef[] sorted = defs.clone();
        Arrays.sort(sorted, (a, b) -> {
            if (a == b) return 0;
            if (a == null) return 1;
            if (b == null) return -1;
            int c = Long.compareUnsigned(a.idHash(), b.idHash());
            return c != 0 ? c : a.id().compareTo(b.id());
        });
        HashSet<String> nextIds = new HashSet<>(registeredIds);
        Long2ObjectOpenHashMap<DataComponentType<Integer>> nextByHash = new Long2ObjectOpenHashMap<>(byHash);
        int count = 0;
        for (McntExtDir.IntComponentDef d : sorted) {
            if (d == null) continue;
            if (!McntExtDir.isValidIntComponentId(d.id()) || d.minVal() > d.maxVal()) {
                if (diag != null) {
                    diag.warn("MDCI_INVALID", "Skipping invalid int component definition: " + d.id());
                }
                continue;
            }
            Identifier parsed = Identifier.tryParse(d.id());
            if (parsed == null) {
                if (diag != null) {
                    diag.warn("MDCI_ID", "Skipping unparseable int component ID: " + d.id());
                }
                continue;
            }
            String canonical = parsed.toString();
            if (nextIds.contains(canonical) || BuiltInRegistries.DATA_COMPONENT_TYPE.containsKey(parsed)) {
                if (diag != null) {
                    diag.warn("MDCI_DUP", "Skipping duplicate or already-registered int component: " + canonical);
                }
                continue;
            }
            DataComponentType<Integer> type = buildIntComponentType(canonical, d.minVal(), d.maxVal());
            DataComponentType<Integer> reg = Registry.register(BuiltInRegistries.DATA_COMPONENT_TYPE, parsed, type);
            long h = d.idHash() != 0L ? d.idHash() : Xxh64.hash(canonical);
            nextIds.add(canonical);
            nextByHash.put(h, reg);
            nextByHash.put(Xxh64.hash(canonical), reg);
            count++;
        }
        if (count > 0) {
            registeredIds = Collections.unmodifiableSet(nextIds);
            byHash = nextByHash;
            hasAny = !nextIds.isEmpty();
            GENERATION.incrementAndGet();
        }
        return count;
    }

    /** Clears all tracked Marrow {@code MDCI} component lookups and bumps {@link #generation()}. */
    static synchronized void revertToVanilla() {
        registeredIds = Set.of();
        byHash = new Long2ObjectOpenHashMap<>(0);
        hasAny = false;
        GENERATION.incrementAndGet();
    }

    /** Package-private test helper recording a component ID/type without mutating a frozen registry. */
    static synchronized void putForTest(String id, DataComponentType<Integer> type) {
        HashSet<String> nextIds = new HashSet<>(registeredIds);
        Long2ObjectOpenHashMap<DataComponentType<Integer>> nextByHash = new Long2ObjectOpenHashMap<>(byHash);
        nextIds.add(id);
        if (type != null) {
            nextByHash.put(Xxh64.hash(id), type);
        }
        registeredIds = Collections.unmodifiableSet(nextIds);
        byHash = nextByHash;
        hasAny = true;
        GENERATION.incrementAndGet();
    }
}
