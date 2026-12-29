package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.phys.Vec3;

/**
 * Opt-in, bounded, server-safe movement and resolved-damage trace for the authenticated local
 * agent driver ({@code /trace/player*}).
 *
 * <p>Zero-overhead when disarmed (single {@code volatile boolean} fast path), lazily allocates its
 * fixed-size rings on first arm, retains zero {@link ServerPlayer}/{@link DamageSource} references,
 * references zero client-only classes, and omits all identifying data (player name, UUID, IP, NBT,
 * attacker identity, and chat) from its JSON output.
 */
final class Mc264PlayerTrace {

    /** Maximum authoritative server-tick samples retained in the ring. */
    static final int MAX_TICKS = 80;
    /** Maximum resolved damage samples retained in the ring. */
    static final int MAX_DAMAGE = 64;
    /** Maximum length of a sanitized damage-type registry identifier. */
    static final int MAX_DAMAGE_TYPE_LEN = 128;

    private static volatile boolean armed;

    private static long gen;
    private static boolean frozenOnDeath;
    private static boolean dirty;
    private static String selectedName = "";
    private static int selectedEntityId;
    private static boolean pendingFallReset;
    private static boolean pendingSoftLanding;

    private static long nextSeq = 1L;
    private static long lastEvictedSeq;

    private static TickSample[] ticks;
    private static int tickHead;
    private static int tickCount;

    private static DamageSample[] damages;
    private static int damageHead;
    private static int damageCount;

    private Mc264PlayerTrace() {}

    record TickSample(
        long seq,
        int tick,
        double x, double y, double z,
        double vx, double vy, double vz,
        boolean onGround,
        boolean inWater,
        double fallDistance,
        float health,
        boolean alive,
        boolean fallReset,
        boolean softLanding
    ) {}

    record DamageSample(
        long seq,
        int tick,
        String damageType,
        float amount,
        float healthBefore,
        float healthAfter
    ) {}

    /** Fast-path guard for hot server hooks (single volatile read). */
    static boolean isArmed() {
        return armed;
    }

    static synchronized boolean isFrozenOnDeath() {
        return frozenOnDeath;
    }

    static synchronized int tickCount() {
        return tickCount;
    }

    static synchronized int damageCount() {
        return damageCount;
    }

    /** Applies one control command claimed from {@link HostCoreRuntime#QUERY_AGENT_PLAYER_TRACE}. */
    static void applyControl(HostCoreRuntime.PlayerTraceControl ctl) {
        if (ctl == null) {
            return;
        }
        switch (ctl.op()) {
            case HostCoreRuntime.PLAYER_TRACE_OP_ARM -> arm(ctl.gen(), ctl.playerName());
            case HostCoreRuntime.PLAYER_TRACE_OP_STOP -> stop(ctl.gen());
            case HostCoreRuntime.PLAYER_TRACE_OP_CLEAR -> clear(ctl.gen());
            default -> { }
        }
    }

    /** Arms (or rearms) the trace for {@code playerName} (empty selects the primary non-driver player). */
    static synchronized void arm(long newGen, String playerName) {
        if (ticks == null) {
            ticks = new TickSample[MAX_TICKS];
        }
        if (damages == null) {
            damages = new DamageSample[MAX_DAMAGE];
        }
        clearRingsLocked();
        gen = newGen;
        selectedName = playerName != null ? playerName.toLowerCase(Locale.ROOT) : "";
        selectedEntityId = 0;
        frozenOnDeath = false;
        pendingFallReset = false;
        pendingSoftLanding = false;
        armed = true;
        dirty = true;
    }

    /** Disarms recording while keeping the captured window readable until cleared or rearmed. */
    static synchronized void stop(long newGen) {
        gen = newGen;
        armed = false;
        pendingFallReset = false;
        pendingSoftLanding = false;
        dirty = true;
    }

    /** Disarms recording and clears all retained samples. */
    static synchronized void clear(long newGen) {
        gen = newGen;
        armed = false;
        frozenOnDeath = false;
        selectedName = "";
        selectedEntityId = 0;
        pendingFallReset = false;
        pendingSoftLanding = false;
        clearRingsLocked();
        dirty = true;
    }

    /** Clears and disarms all trace state on server stop, world unload, or adapter uninstall. */
    static synchronized void reset() {
        armed = false;
        gen = 0L;
        frozenOnDeath = false;
        dirty = false;
        selectedName = "";
        selectedEntityId = 0;
        pendingFallReset = false;
        pendingSoftLanding = false;
        clearRingsLocked();
    }

    private static void clearRingsLocked() {
        if (ticks != null) {
            for (int i = 0; i < MAX_TICKS; i++) {
                ticks[i] = null;
            }
        }
        tickHead = 0;
        tickCount = 0;
        if (damages != null) {
            for (int i = 0; i < MAX_DAMAGE; i++) {
                damages[i] = null;
            }
        }
        damageHead = 0;
        damageCount = 0;
        nextSeq = 1L;
        lastEvictedSeq = 0L;
    }

    /** Latches that a host/mod fall-distance reset applied to {@code player} during the current tick. */
    static void noteFallReset(ServerPlayer player) {
        if (!armed || player == null) {
            return;
        }
        synchronized (Mc264PlayerTrace.class) {
            if (armed && !frozenOnDeath && matchesLocked(player)) {
                pendingFallReset = true;
            }
        }
    }

    /** Latches that a soft-landing or no-fall guard applied to {@code player} during the current tick. */
    static void noteSoftLanding(ServerPlayer player) {
        if (!armed || player == null) {
            return;
        }
        synchronized (Mc264PlayerTrace.class) {
            if (armed && !frozenOnDeath && matchesLocked(player)) {
                pendingSoftLanding = true;
            }
        }
    }

    static synchronized void noteFallResetForTest() {
        if (armed && !frozenOnDeath) {
            pendingFallReset = true;
        }
    }

    static synchronized void noteSoftLandingForTest() {
        if (armed && !frozenOnDeath) {
            pendingSoftLanding = true;
        }
    }

    /** Records resolved post-mitigation damage right before {@code setHealth} in {@code actuallyHurt}. */
    static void onActuallyHurt(ServerPlayer victim, ServerLevel level, DamageSource source, float postMitigation) {
        if (!armed || victim == null || level == null || !Float.isFinite(postMitigation) || postMitigation <= 0.0f) {
            return;
        }
        synchronized (Mc264PlayerTrace.class) {
            if (!armed || frozenOnDeath || !matchesLocked(victim)) {
                return;
            }
            float healthBefore = Math.max(0.0f, finiteFloat(victim.getHealth()));
            float healthAfter = Math.max(0.0f, healthBefore - postMitigation);
            float actual = healthBefore - healthAfter;
            String rawType = null;
            if (source != null) {
                Optional<ResourceKey<DamageType>> key = source.typeHolder().unwrapKey();
                if (key.isPresent()) {
                    rawType = key.get().identifier().toString();
                }
            }
            MinecraftServer srv = level.getServer();
            int tick = srv != null ? srv.getTickCount() : 0;
            recordDamageSampleLocked(tick, rawType, actual, healthBefore, healthAfter);
        }
    }

    /** Captures a final death sample and freezes the window until rearmed or cleared. */
    static void onPlayerDeath(ServerPlayer player) {
        if (!armed || player == null) {
            return;
        }
        synchronized (Mc264PlayerTrace.class) {
            if (!armed || frozenOnDeath || !matchesLocked(player)) {
                return;
            }
            ServerLevel level = player.level();
            MinecraftServer srv = level != null ? level.getServer() : null;
            int tick = srv != null ? srv.getTickCount() : 0;
            Vec3 vel = player.getKnownMovement();
            recordTickSampleLocked(
                tick,
                player.getX(), player.getY(), player.getZ(),
                vel != null ? vel.x : 0.0, vel != null ? vel.y : 0.0, vel != null ? vel.z : 0.0,
                player.onGround(),
                player.isInWater(),
                player.fallDistance,
                Math.max(0.0f, finiteFloat(player.getHealth())),
                false
            );
            frozenOnDeath = true;
            dirty = true;
        }
    }

    /**
     * Polls pending control commands, records one authoritative tick sample when armed and not
     * frozen, and publishes the bounded snapshot JSON when dirty.
     */
    static void onServerTick(MinecraftServer srv, HostCoreRuntime runtime) {
        if (srv == null || runtime == null || !runtime.isAgentEnabled() || !runtime.isInitialized()) {
            return;
        }
        HostCoreRuntime.PlayerTraceControl ctl = runtime.pollAgentPlayerTrace();
        if (ctl != null) {
            applyControl(ctl);
        }
        String toPublish = null;
        synchronized (Mc264PlayerTrace.class) {
            if (armed && !frozenOnDeath && srv.getPlayerList() != null) {
                ServerPlayer target = selectTargetLocked(srv.getPlayerList().getPlayers());
                if (target != null) {
                    selectedEntityId = target.getId();
                    Vec3 vel = target.getKnownMovement();
                    float hp = Math.max(0.0f, finiteFloat(target.getHealth()));
                    boolean alive = target.isAlive() && hp > 0.0f;
                    recordTickSampleLocked(
                        srv.getTickCount(),
                        target.getX(), target.getY(), target.getZ(),
                        vel != null ? vel.x : 0.0, vel != null ? vel.y : 0.0, vel != null ? vel.z : 0.0,
                        target.onGround(),
                        target.isInWater(),
                        target.fallDistance,
                        hp,
                        alive
                    );
                }
            }
            if (dirty) {
                toPublish = encodeSnapshotJsonLocked();
            }
        }
        if (toPublish != null && runtime.publishPlayerTraceJson(toPublish)) {
            synchronized (Mc264PlayerTrace.class) {
                dirty = false;
            }
        }
    }

    private static ServerPlayer selectTargetLocked(List<ServerPlayer> players) {
        if (players == null || players.isEmpty()) {
            return null;
        }
        if (selectedName.isEmpty()) {
            return Mc264ServerState.selectPrimaryPlayer(players, null);
        }
        for (int i = 0; i < players.size(); i++) {
            ServerPlayer p = players.get(i);
            if (p != null && selectedName.equals(p.getScoreboardName().toLowerCase(Locale.ROOT))) {
                return p;
            }
        }
        return null;
    }

    private static boolean matchesLocked(ServerPlayer player) {
        if (selectedName.isEmpty()) {
            return selectedEntityId != 0
                ? player.getId() == selectedEntityId
                : !Mc264DriverPlayers.isDriverPlayer(player);
        }
        return selectedName.equals(player.getScoreboardName().toLowerCase(Locale.ROOT));
    }

    /** Pure tick-sample recorder (package-private for 18-JAR compile-only unit tests). */
    static synchronized void recordTickSample(
        int tick,
        double x, double y, double z,
        double vx, double vy, double vz,
        boolean onGround,
        boolean inWater,
        double fallDistance,
        float health,
        boolean alive
    ) {
        if (!armed || frozenOnDeath) {
            return;
        }
        recordTickSampleLocked(tick, x, y, z, vx, vy, vz, onGround, inWater, fallDistance, health, alive);
    }

    private static void recordTickSampleLocked(
        int tick,
        double x, double y, double z,
        double vx, double vy, double vz,
        boolean onGround,
        boolean inWater,
        double fallDistance,
        float health,
        boolean alive
    ) {
        boolean fr = pendingFallReset;
        boolean sl = pendingSoftLanding;
        pendingFallReset = false;
        pendingSoftLanding = false;
        long seq = nextSeq++;
        float hp = finiteFloat(health);
        boolean isAlive = alive && hp > 0.0f;
        TickSample sample = new TickSample(
            seq, tick,
            finite(x), finite(y), finite(z),
            finite(vx), finite(vy), finite(vz),
            onGround, inWater, finite(fallDistance),
            hp, isAlive, fr, sl
        );
        if (tickCount == MAX_TICKS) {
            TickSample evicted = ticks[tickHead];
            if (evicted != null && evicted.seq() > lastEvictedSeq) {
                lastEvictedSeq = evicted.seq();
            }
            ticks[tickHead] = sample;
            tickHead = (tickHead + 1) % MAX_TICKS;
        } else {
            ticks[(tickHead + tickCount) % MAX_TICKS] = sample;
            tickCount++;
        }
        if (!isAlive) {
            frozenOnDeath = true;
        }
        dirty = true;
    }

    /** Pure damage-sample recorder (package-private for 18-JAR compile-only unit tests). */
    static synchronized void recordDamageSample(
        int tick, String rawDamageType, float amount, float healthBefore, float healthAfter
    ) {
        if (!armed || frozenOnDeath) {
            return;
        }
        recordDamageSampleLocked(tick, rawDamageType, amount, healthBefore, healthAfter);
    }

    private static void recordDamageSampleLocked(
        int tick, String rawDamageType, float amount, float healthBefore, float healthAfter
    ) {
        long seq = nextSeq++;
        DamageSample sample = new DamageSample(
            seq, tick, sanitizeDamageType(rawDamageType),
            finiteFloat(amount), finiteFloat(healthBefore), finiteFloat(healthAfter)
        );
        if (damageCount == MAX_DAMAGE) {
            DamageSample evicted = damages[damageHead];
            if (evicted != null && evicted.seq() > lastEvictedSeq) {
                lastEvictedSeq = evicted.seq();
            }
            damages[damageHead] = sample;
            damageHead = (damageHead + 1) % MAX_DAMAGE;
        } else {
            damages[(damageHead + damageCount) % MAX_DAMAGE] = sample;
            damageCount++;
        }
        dirty = true;
    }

    /** Restricts a damage-type string to a bounded Minecraft registry identifier (no PII/NBT/escaping). */
    static String sanitizeDamageType(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > MAX_DAMAGE_TYPE_LEN) {
            return "unknown";
        }
        for (int i = 0, n = raw.length(); i < n; i++) {
            char c = raw.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9')
                || c == '_' || c == '.' || c == '/' || c == ':' || c == '-';
            if (!ok) {
                return "unknown";
            }
        }
        return raw;
    }

    private static double finite(double v) {
        return Double.isFinite(v) ? v : 0.0;
    }

    private static float finiteFloat(float v) {
        return Float.isFinite(v) ? v : 0.0f;
    }

    /** Encodes the current bounded snapshot JSON (no identifying data, NBT, or chat). */
    static synchronized String encodeSnapshotJson() {
        return encodeSnapshotJsonLocked();
    }

    private static String encodeSnapshotJsonLocked() {
        StringBuilder sb = new StringBuilder(128 + tickCount * 220 + damageCount * 128);
        sb.append("{\"gen\":").append(gen)
            .append(",\"armed\":").append(armed)
            .append(",\"frozen_on_death\":").append(frozenOnDeath)
            .append(",\"next_seq\":").append(nextSeq)
            .append(",\"last_evicted_seq\":").append(lastEvictedSeq)
            .append(",\"ticks\":[");
        for (int i = 0; i < tickCount; i++) {
            if (i > 0) sb.append(',');
            TickSample t = ticks[(tickHead + i) % MAX_TICKS];
            sb.append("{\"seq\":").append(t.seq())
                .append(",\"tick\":").append(t.tick())
                .append(",\"x\":").append(t.x())
                .append(",\"y\":").append(t.y())
                .append(",\"z\":").append(t.z())
                .append(",\"vx\":").append(t.vx())
                .append(",\"vy\":").append(t.vy())
                .append(",\"vz\":").append(t.vz())
                .append(",\"on_ground\":").append(t.onGround())
                .append(",\"in_water\":").append(t.inWater())
                .append(",\"fall_distance\":").append(t.fallDistance())
                .append(",\"health\":").append(t.health())
                .append(",\"alive\":").append(t.alive())
                .append(",\"fall_reset\":").append(t.fallReset())
                .append(",\"soft_landing\":").append(t.softLanding())
                .append('}');
        }
        sb.append("],\"damage\":[");
        for (int i = 0; i < damageCount; i++) {
            if (i > 0) sb.append(',');
            DamageSample d = damages[(damageHead + i) % MAX_DAMAGE];
            sb.append("{\"seq\":").append(d.seq())
                .append(",\"tick\":").append(d.tick())
                .append(",\"damage_type\":\"").append(d.damageType()).append('"')
                .append(",\"amount\":").append(d.amount())
                .append(",\"health_before\":").append(d.healthBefore())
                .append(",\"health_after\":").append(d.healthAfter())
                .append('}');
        }
        sb.append("]}");
        return sb.toString();
    }
}