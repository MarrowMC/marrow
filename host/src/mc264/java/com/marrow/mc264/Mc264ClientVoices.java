package com.marrow.mc264;

import com.google.gson.JsonElement;
import com.marrow.hostcore.ClientMediaCodec;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.PlayerOpsCodec;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.Xxh64;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.components.toasts.ToastManager;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.multiplayer.prediction.BlockStatePredictionHandler;
import net.minecraft.client.player.KeyboardInput;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.MusicManager;
import net.minecraft.client.sounds.ChannelAccess;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.core.Holder;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.Music;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

/**
 * Client-only dispatcher for {@link ClientMediaCodec} sync ops ({@code 600..603}), including the
 * bounded per-mod-slot looping/modulated/stoppable {@link SoundEvent} voice pool
 * ({@code Ui.play_client_sound_voice}) and {@code LocalPlayer} velocity prediction
 * ({@code InputWrite.local_player_set_velocity}).
 *
 * <p>Voices are strictly namespaced by {@code (modSlot, voiceId)} and capped at
 * {@link ClientMediaCodec#CLIENT_VOICE_MAX_PER_SLOT} ({@code 32}) active voices per slot. Both
 * looping and non-looping voices extend {@link AbstractTickableSoundInstance} so callers can
 * modulate gain, pitch, and 3D position or stop/replace a voice without overlap.
 *
 * <p>Looping and 3D world voices stop automatically when the game pauses; all voices stop on mod
 * disable, quarantine, unload, world swap, disconnect, and shutdown. {@link #clearSlot(int)} is
 * thread-safe so server-thread quarantine flushes never touch {@link SoundManager} off-thread.
 */
public final class Mc264ClientVoices {
    /** Tickable client voice supporting both looping and non-looping modulated playback. */
    static final class ModClientVoice extends AbstractTickableSoundInstance {
        final int ownerSlot;
        final long voiceId;
        final boolean isLooping;
        final boolean isUi2d;
        /** {@code true} while explicitly paused by the owning mod via {@code SOUND_PAUSE}. */
        volatile boolean modPaused;
        /** {@code true} once the underlying OpenAL {@code Channel} was observed playing. */
        volatile boolean sawPlaying;
        /** {@code true} once {@code Channel.pause()} was applied for the current {@link #modPaused} state. */
        volatile boolean pauseApplied;

        ModClientVoice(
            int ownerSlot,
            long voiceId,
            SoundEvent event,
            SoundSource source,
            float volume,
            float pitch,
            boolean looping,
            boolean ui2d,
            double x,
            double y,
            double z
        ) {
            super(event, source, SoundInstance.createUnseededRandom());
            this.ownerSlot = ownerSlot;
            this.voiceId = voiceId;
            this.isLooping = looping;
            this.isUi2d = ui2d;
            this.looping = looping;
            this.delay = 0;
            this.relative = ui2d;
            this.attenuation = ui2d ? SoundInstance.Attenuation.NONE : SoundInstance.Attenuation.LINEAR;
            update(volume, pitch, x, y, z);
        }

        void update(float volume, float pitch, double x, double y, double z) {
            this.volume = clampFloat(volume, 0.0f, ClientMediaCodec.CLIENT_VOICE_MAX_VOLUME);
            this.pitch = clampFloat(pitch, 0.0f, ClientMediaCodec.CLIENT_VOICE_MAX_PITCH);
            this.x = this.isUi2d ? 0.0d : x;
            this.y = this.isUi2d ? 0.0d : y;
            this.z = this.isUi2d ? 0.0d : z;
        }

        void requestStop() {
            stop();
        }

        @Override
        public void tick() {
            // Gain, pitch, and position are updated via SOUND_UPDATE calls.
        }
    }

    /** Minimal audio sink abstraction so pool/cap/isolation/pause rules are unit-testable without OpenAL. */
    interface VoiceSink {
        void play(ModClientVoice voice);
        void stop(ModClientVoice voice);
        boolean isActive(ModClientVoice voice);

        default boolean playResult(ModClientVoice voice) {
            play(voice);
            return true;
        }

        default void pause(ModClientVoice voice) {}

        default void unpause(ModClientVoice voice) {}

        default void probe(ModClientVoice voice) {}

        default int queryState(ModClientVoice voice) {
            if (voice == null || voice.isStopped() || !isActive(voice)) {
                return ClientMediaCodec.VOICE_NONE;
            }
            if (voice.modPaused) {
                return ClientMediaCodec.VOICE_PAUSED;
            }
            return voice.sawPlaying ? ClientMediaCodec.VOICE_PLAYING : ClientMediaCodec.VOICE_STARTING;
        }
    }

    private static final Object LOCK = new Object();
    private static final HashMap<Integer, HashMap<Long, ModClientVoice>> BY_SLOT = new HashMap<>();
    private static final ConcurrentLinkedQueue<ModClientVoice> PENDING_STOP = new ConcurrentLinkedQueue<>();
    private static volatile boolean hasAnyVoices;
    /** Lock-free fast-path flag for {@link #onSoundEngineResume(SoundEngine)}. */
    private static volatile boolean hasModPausedVoices;
    private static long lastCreativeOverrideEpoch;
    /** Per-mod-slot {@code MOVE_HELD_*} bitmask guarded by {@link #LOCK}. */
    private static final byte[] MOVEMENT_BY_SLOT = new byte[ClientMediaCodec.MAX_MOD_SLOTS];
    /** Cached OR of {@link #MOVEMENT_BY_SLOT}; read lock-free in {@link #onKeyboardInputTick}. */
    private static volatile int movementHeldMask;

    /** One deferred {@code InputWrite.use_block} request queued for execution outside native dispatch. */
    record PendingUseBlock(int ownerSlot, int x, int y, int z, int face, int hand, long generation) {}

    /** At most one pending {@code InputWrite.use_block} request, guarded by {@link #LOCK}. */
    private static PendingUseBlock pendingUseBlock;
    /** Lock-free fast-path mirror of {@code pendingUseBlock != null}. */
    private static volatile boolean hasPendingUseBlock;
    /** Monotonic generation bumped on every enqueue, take, slot clear, and reset; guarded by {@link #LOCK}. */
    private static long useBlockGeneration;
    /** {@code true} once a {@code use_block} request was queued or run in the current client tick; guarded by {@link #LOCK}. */
    private static boolean useBlockUsedThisTick;
    /** {@code true} once a {@code dig_block} action was sent in the current client tick; guarded by {@link #LOCK}. */
    private static boolean digBlockUsedThisTick;

    /** Bounded per-slot {@code Audio.set_music_delay} rule table (SoA, guarded by {@link #LOCK}). */
    private static final int[] MUSIC_RULE_SLOT = new int[ClientMediaCodec.MUSIC_DELAY_MAX_RULES];
    private static final long[] MUSIC_RULE_HASH = new long[ClientMediaCodec.MUSIC_DELAY_MAX_RULES];
    private static final int[] MUSIC_RULE_MIN = new int[ClientMediaCodec.MUSIC_DELAY_MAX_RULES];
    private static final int[] MUSIC_RULE_MAX = new int[ClientMediaCodec.MUSIC_DELAY_MAX_RULES];
    private static final long[] MUSIC_RULE_SEQ = new long[ClientMediaCodec.MUSIC_DELAY_MAX_RULES];
    private static int musicRuleCount;
    private static long musicRuleSeq;
    /** Lock-free zero-allocation fast path when no {@code Audio.set_music_delay} rule is installed. */
    private static volatile boolean hasMusicDelayRules;
    /** Single-entry client-thread cache mapping the last {@link Music} {@link Identifier} to its {@code xxh64}. */
    private static Identifier cachedMusicId;
    private static long cachedMusicHash;

    private Mc264ClientVoices() {}

    private static float clampFloat(float v, float lo, float hi) {
        if (v < lo) return lo;
        if (v > hi) return hi;
        return v;
    }

    private static VoiceSink sinkFor(SoundManager sm) {
        return new VoiceSink() {
            @Override
            public void play(ModClientVoice voice) {
                enterModSoundPlay();
                try {
                    sm.play(voice);
                } finally {
                    exitModSoundPlay();
                }
            }

            @Override
            public void stop(ModClientVoice voice) {
                sm.stop(voice);
            }

            @Override
            public boolean playResult(ModClientVoice voice) {
                enterModSoundPlay();
                try {
                    SoundEngine.PlayResult res = sm.play(voice);
                    return res != SoundEngine.PlayResult.NOT_STARTED;
                } finally {
                    exitModSoundPlay();
                }
            }

            @Override
            public boolean isActive(ModClientVoice voice) {
                return sm.isActive(voice);
            }

            @Override
            public void pause(ModClientVoice voice) {
                ChannelAccess.ChannelHandle handle = channelHandleFor(sm, voice);
                if (handle != null && !handle.isStopped()) {
                    handle.execute(ch -> {
                        if (ch.playing()) {
                            voice.sawPlaying = true;
                            if (voice.modPaused) {
                                ch.pause();
                                voice.pauseApplied = true;
                            }
                        }
                    });
                }
            }

            @Override
            public void unpause(ModClientVoice voice) {
                ChannelAccess.ChannelHandle handle = channelHandleFor(sm, voice);
                if (handle != null && !handle.isStopped()) {
                    handle.execute(ch -> {
                        if (!voice.modPaused) {
                            ch.unpause();
                            if (ch.playing()) {
                                voice.sawPlaying = true;
                            }
                        }
                    });
                }
            }

            @Override
            public void probe(ModClientVoice voice) {
                ChannelAccess.ChannelHandle handle = channelHandleFor(sm, voice);
                if (handle != null && !handle.isStopped()) {
                    handle.execute(ch -> {
                        if (ch.playing()) {
                            voice.sawPlaying = true;
                            if (voice.modPaused) {
                                ch.pause();
                                voice.pauseApplied = true;
                            }
                        }
                    });
                }
            }

            @Override
            public int queryState(ModClientVoice voice) {
                if (voice == null || voice.isStopped()) {
                    return ClientMediaCodec.VOICE_NONE;
                }
                SoundEngineAccess acc = soundEngineAccess(sm);
                if (acc != null) {
                    if (!acc.marrow$isLoaded()) {
                        return ClientMediaCodec.VOICE_NONE;
                    }
                    Map<SoundInstance, ChannelAccess.ChannelHandle> map = acc.marrow$getInstanceToChannel();
                    ChannelAccess.ChannelHandle handle = map != null ? map.get(voice) : null;
                    if (handle == null) {
                        Map<SoundInstance, Integer> queued = acc.marrow$getQueuedSounds();
                        if (queued != null && queued.containsKey(voice)) {
                            return voice.modPaused ? ClientMediaCodec.VOICE_PAUSED : ClientMediaCodec.VOICE_STARTING;
                        }
                        if (sm.isActive(voice)) {
                            if (voice.modPaused) {
                                return ClientMediaCodec.VOICE_PAUSED;
                            }
                            return voice.sawPlaying ? ClientMediaCodec.VOICE_PLAYING : ClientMediaCodec.VOICE_STARTING;
                        }
                        return ClientMediaCodec.VOICE_NONE;
                    }
                    if (handle.isStopped()) {
                        return ClientMediaCodec.VOICE_NONE;
                    }
                    if (voice.modPaused) {
                        if (!voice.pauseApplied) {
                            probe(voice);
                        }
                        return ClientMediaCodec.VOICE_PAUSED;
                    }
                    if (!voice.sawPlaying) {
                        probe(voice);
                        return ClientMediaCodec.VOICE_STARTING;
                    }
                    return ClientMediaCodec.VOICE_PLAYING;
                }
                if (!sm.isActive(voice)) {
                    return ClientMediaCodec.VOICE_NONE;
                }
                return voice.modPaused ? ClientMediaCodec.VOICE_PAUSED : ClientMediaCodec.VOICE_PLAYING;
            }
        };
    }

    private static SoundEngineAccess soundEngineAccess(SoundManager sm) {
        if (sm instanceof SoundManagerAccess sma) {
            SoundEngine se = sma.marrow$getSoundEngine();
            if (se instanceof SoundEngineAccess sea) {
                return sea;
            }
        }
        return null;
    }

    private static ChannelAccess.ChannelHandle channelHandleFor(SoundManager sm, ModClientVoice voice) {
        SoundEngineAccess acc = soundEngineAccess(sm);
        if (acc == null || !acc.marrow$isLoaded() || voice == null) {
            return null;
        }
        Map<SoundInstance, ChannelAccess.ChannelHandle> map = acc.marrow$getInstanceToChannel();
        return map != null ? map.get(voice) : null;
    }

    private static void recomputeModPausedLocked() {
        for (HashMap<Long, ModClientVoice> map : BY_SLOT.values()) {
            for (ModClientVoice v : map.values()) {
                if (v.modPaused && !v.isStopped()) {
                    hasModPausedVoices = true;
                    return;
                }
            }
        }
        hasModPausedVoices = false;
    }

    private static void removeVoiceIfSame(int modSlot, long voiceId, ModClientVoice expected) {
        synchronized (LOCK) {
            HashMap<Long, ModClientVoice> map = BY_SLOT.get(Integer.valueOf(modSlot));
            if (map != null && map.get(Long.valueOf(voiceId)) == expected) {
                map.remove(Long.valueOf(voiceId));
                if (map.isEmpty()) {
                    BY_SLOT.remove(Integer.valueOf(modSlot));
                }
                hasAnyVoices = !BY_SLOT.isEmpty();
                recomputeModPausedLocked();
            }
        }
    }

    /** Returns {@code true} when at least one tracked voice is currently mod-paused (for tests). */
    static boolean hasModPausedVoices() {
        return hasModPausedVoices;
    }

    /**
     * Tail hook on {@code SoundEngine.resume()V}. Re-pauses voices explicitly paused by a mod via
     * {@code SOUND_PAUSE} so leaving the pause screen never wakes them.
     */
    public static void onSoundEngineResume(SoundEngine engine) {
        if (!hasModPausedVoices || !(engine instanceof SoundEngineAccess acc) || !acc.marrow$isLoaded()) {
            return;
        }
        ArrayList<ModClientVoice> pausedVoices = null;
        synchronized (LOCK) {
            for (HashMap<Long, ModClientVoice> map : BY_SLOT.values()) {
                for (ModClientVoice v : map.values()) {
                    if (v.modPaused && !v.isStopped()) {
                        v.pauseApplied = false;
                        if (pausedVoices == null) {
                            pausedVoices = new ArrayList<>();
                        }
                        pausedVoices.add(v);
                    }
                }
            }
            if (pausedVoices == null) {
                hasModPausedVoices = false;
                return;
            }
        }
        Map<SoundInstance, ChannelAccess.ChannelHandle> map = acc.marrow$getInstanceToChannel();
        if (map == null) {
            return;
        }
        for (ModClientVoice v : pausedVoices) {
            ChannelAccess.ChannelHandle handle = map.get(v);
            if (handle != null && !handle.isStopped()) {
                handle.execute(ch -> {
                    if (v.modPaused && ch.playing()) {
                        ch.pause();
                        v.pauseApplied = true;
                    }
                });
            }
        }
    }

    /** Dispatches client-only {@link ClientMediaCodec} sync calls (no client types in signature). */
    static int handleSyncCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        if (op == ClientMediaCodec.SYNC_OP_CLIENT_MEDIA_CLEAR_SLOT) {
            if (in == null || inLen != 4 || out == null || outCap < 1) {
                return -1;
            }
            int slot = PlayerOpsCodec.le32(in, 0);
            clearSlot(slot);
            clearMovementSlot(slot);
            clearUseBlockSlot(slot);
            clearMusicDelaySlot(slot);
            clearMusicHoldSlot(slot);
            Mc264CreativeVariants.clearSlot(slot);
            Mc264FrameReadback.clearSlot(slot);
            Mc264HeldCanvas.clearSlot(slot);
            Mc264ItemDisplay.clearPotionColorsForSlot(slot);
            Mc264HostAssets.clearRequiredSpritesForSlot(slot);
            Mc264ItemMarks.clearSlot(slot);
            Mc264DebugScreen.clearHiddenLinesForSlot(slot);
            Mc264ChatPolicy.clearSlot(slot);
            Mc264HudPhases.clearHeartBlinkSlot(slot);
            Mc264HudPhases.clearToastSuppressSlot(slot);
            clearToastsForSlot(slot);
            clearSoundWatchForSlot(slot);
            Mc264WorldOps.clearKeepBreakProgressForSlot(slot);
            Mc264ClientBlockCollider.clearSlot(slot);
            Mc264DeathScreen.clearSlot(slot);
            if (ad != null) ad.clearClientPreviewSlot(slot);
            out[0] = 1;
            return 1;
        }
        if (ad == null || ad.hostRuntime() == null || ad.hostRuntime().isDedicatedServer()) {
            return -1;
        }
        return switch (op) {
            case ClientMediaCodec.SYNC_OP_CREATIVE_TAB_SET_STACKS ->
                Mc264CreativeVariants.handleSyncSetStacks(ad, in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_CLIENT_SOUND_VOICE ->
                syncClientSoundVoice(ad, ad.clientInstance(), in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_LOCAL_PLAYER_SET_VELOCITY ->
                syncLocalPlayerSetVelocity(ad.clientInstance(), in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_CAPTURE_WORLD_REQUEST ->
                Mc264FrameReadback.handleSyncCaptureRequest(ad.clientInstance(), in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_CAPTURE_WORLD_POLL ->
                Mc264FrameReadback.handleSyncCapturePoll(in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_SET_LOOK_SENSITIVITY ->
                Mc264FrameReadback.handleSyncSetLookSensitivity(in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_SET_HELD_CANVAS ->
                Mc264HeldCanvas.handleSyncSetHeldCanvas(in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_SET_ITEM_FRAME_CANVAS ->
                Mc264HeldCanvas.handleSyncSetItemFrameCanvas(in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_SET_POTION_COLOR_OVERRIDE ->
                Mc264ItemDisplay.handleSyncSetPotionColorOverride(in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_NARRATE ->
                syncNarrate(ad, ad.clientInstance(), in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_LOCAL_PLAYER_DROP_HELD ->
                syncLocalPlayerDropHeld(ad.clientInstance(), in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_LOCAL_PLAYER_MOVEMENT_SET_HELD ->
                syncLocalPlayerMovementSetHeld(ad.clientInstance(), in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_SPRITE_REQUIRE ->
                Mc264HostAssets.handleSyncSpriteRequire(ad, ad.clientInstance(), in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_LOCAL_PLAYER_USE_BLOCK ->
                syncLocalPlayerUseBlock(ad, ad.clientInstance(), in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_SET_ITEM_MARKS ->
                Mc264ItemMarks.handleSyncSetItemMarks(in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_SHOW_TOAST ->
                syncShowToast(ad, ad.clientInstance(), in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_SOUND_WATCH ->
                syncSoundWatch(ad.clientInstance(), in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_SET_MUSIC_DELAY ->
                syncSetMusicDelay(in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_MUSIC_STATE ->
                syncMusicState(ad.clientInstance(), in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_KEEP_BREAK_PROGRESS ->
                syncKeepBreakProgress(in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_BLOCK_SCENE_COLLIDE ->
                Mc264ClientBlockCollider.handleSyncCollide(ad, ad.clientInstance(), in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_MUSIC_HOLD ->
                syncMusicHold(ad, ad.clientInstance(), in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_MUSIC_DISC_PLAYING ->
                syncMusicDiscPlaying(ad.clientInstance(), inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_SET_DEATH_SCREEN ->
                Mc264DeathScreen.handleSyncSetDeathScreen(in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_CLIENT_VOICE_STATE ->
                syncClientVoiceState(ad.clientInstance(), in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_CANVAS_TEX_DESTROYED ->
                Mc264HeldCanvas.handleSyncCanvasTexDestroyed(in, inLen, out, outCap);
            case ClientMediaCodec.SYNC_OP_LOCAL_PLAYER_DIG_BLOCK ->
                syncLocalPlayerDigBlock(ad, ad.clientInstance(), in, inLen, out, outCap);
            default -> -1;
        };
    }

    private static int syncClientSoundVoice(
        Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || inLen != ClientMediaCodec.CLIENT_VOICE_SYNC_REQ_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int modSlot = PlayerOpsCodec.le32(in, 0);
        long soundHash = PlayerOpsCodec.le64(in, 4);
        long voiceId = PlayerOpsCodec.le64(in, 12);
        double x = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 20));
        double y = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 28));
        double z = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 36));
        float volume = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 44));
        float pitch = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 48));
        int srcOrd = in[52] & 0xFF;
        int pad = in[53] & 0xFF;
        int flags = (in[54] & 0xFF) | ((in[55] & 0xFF) << 8);
        SoundSource[] sources = SoundSource.values();
        if (modSlot < 0 || modSlot >= ClientMediaCodec.MAX_MOD_SLOTS
            || pad != 0
            || srcOrd >= sources.length
            || !ClientMediaCodec.isValidClientVoiceFlags(flags)
            || !Float.isFinite(volume) || !Float.isFinite(pitch)
            || volume < 0.0f || pitch < 0.0f
            || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return -1;
        }
        if (mc == null || !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        SoundManager sm = mc.getSoundManager();
        if (sm == null) {
            out[0] = 0;
            return 1;
        }
        drainPendingStops(sm);
        boolean ok = applyVoiceCommand(
            modSlot,
            voiceId,
            soundHash,
            () -> ad.resolveSoundByHash(soundHash),
            sources[srcOrd],
            volume,
            pitch,
            flags,
            x,
            y,
            z,
            mc.isPaused(),
            sinkFor(sm)
        );
        out[0] = ok ? (byte) 1 : (byte) 0;
        return 1;
    }

    /** Core voice-pool state transition (package-private for deterministic unit tests). */
    static boolean applyVoiceCommand(
        int modSlot,
        long voiceId,
        long soundHash,
        java.util.function.Supplier<SoundEvent> resolver,
        SoundSource source,
        float volume,
        float pitch,
        int flags,
        double x,
        double y,
        double z,
        boolean paused,
        VoiceSink sink
    ) {
        if (modSlot < 0 || modSlot >= ClientMediaCodec.MAX_MOD_SLOTS || sink == null
            || !ClientMediaCodec.isValidClientVoiceFlags(flags)) {
            return false;
        }
        boolean stop = (flags & HostAbi.SOUND_STOP) != 0;
        boolean loop = (flags & HostAbi.SOUND_LOOP) != 0;
        boolean update = (flags & HostAbi.SOUND_UPDATE) != 0;
        boolean ui2d = (flags & HostAbi.SOUND_UI_2D) != 0;
        boolean pause = (flags & ClientMediaCodec.SOUND_PAUSE) != 0;
        boolean resume = (flags & ClientMediaCodec.SOUND_RESUME) != 0;

        if (stop) {
            if (voiceId == 0L) {
                List<ModClientVoice> removed = removeAllForSlot(modSlot);
                for (ModClientVoice v : removed) {
                    v.requestStop();
                    sink.stop(v);
                }
                return true;
            }
            ModClientVoice prev;
            synchronized (LOCK) {
                HashMap<Long, ModClientVoice> map = BY_SLOT.get(Integer.valueOf(modSlot));
                prev = map != null ? map.remove(Long.valueOf(voiceId)) : null;
                if (map != null && map.isEmpty()) {
                    BY_SLOT.remove(Integer.valueOf(modSlot));
                }
                hasAnyVoices = !BY_SLOT.isEmpty();
                recomputeModPausedLocked();
            }
            if (prev != null) {
                prev.modPaused = false;
                prev.pauseApplied = false;
                prev.requestStop();
                sink.stop(prev);
            }
            return true;
        }

        if (voiceId == 0L) {
            return false;
        }

        if (pause || resume) {
            ModClientVoice existing;
            synchronized (LOCK) {
                HashMap<Long, ModClientVoice> map = BY_SLOT.get(Integer.valueOf(modSlot));
                existing = map != null ? map.get(Long.valueOf(voiceId)) : null;
            }
            if (existing == null || existing.isStopped()
                || sink.queryState(existing) == ClientMediaCodec.VOICE_NONE) {
                if (existing != null) {
                    removeVoiceIfSame(modSlot, voiceId, existing);
                }
                return false;
            }
            if (update) {
                existing.update(volume, pitch, x, y, z);
            }
            if (pause) {
                synchronized (LOCK) {
                    existing.modPaused = true;
                    existing.pauseApplied = false;
                    hasModPausedVoices = true;
                }
                sink.pause(existing);
            } else {
                synchronized (LOCK) {
                    existing.modPaused = false;
                    existing.pauseApplied = false;
                    recomputeModPausedLocked();
                }
                if (!paused) {
                    sink.unpause(existing);
                }
            }
            return true;
        }

        if (paused && (loop || !ui2d)) {
            return false;
        }

        if (update) {
            ModClientVoice existing;
            synchronized (LOCK) {
                HashMap<Long, ModClientVoice> map = BY_SLOT.get(Integer.valueOf(modSlot));
                existing = map != null ? map.get(Long.valueOf(voiceId)) : null;
            }
            if (existing != null && !existing.isStopped() && sink.isActive(existing)) {
                existing.update(volume, pitch, x, y, z);
                return true;
            }
            if (existing != null) {
                synchronized (LOCK) {
                    HashMap<Long, ModClientVoice> map = BY_SLOT.get(Integer.valueOf(modSlot));
                    if (map != null && map.get(Long.valueOf(voiceId)) == existing) {
                        map.remove(Long.valueOf(voiceId));
                        if (map.isEmpty()) {
                            BY_SLOT.remove(Integer.valueOf(modSlot));
                        }
                        hasAnyVoices = !BY_SLOT.isEmpty();
                    }
                }
            }
            if (!loop) {
                return false;
            }
        }

        if (soundHash == 0L || resolver == null) {
            return false;
        }
        SoundEvent event = resolver.get();
        if (event == null) {
            return false;
        }

        ModClientVoice replaced = null;
        ModClientVoice created = new ModClientVoice(
            modSlot, voiceId, event, source, volume, pitch, loop, ui2d, x, y, z
        );
        synchronized (LOCK) {
            HashMap<Long, ModClientVoice> map = BY_SLOT.get(Integer.valueOf(modSlot));
            if (map != null) {
                // Prune finished non-looping voices before checking the per-slot cap.
                Iterator<Map.Entry<Long, ModClientVoice>> it = map.entrySet().iterator();
                while (it.hasNext()) {
                    ModClientVoice v = it.next().getValue();
                    if (v.isStopped() || !sink.isActive(v)) {
                        it.remove();
                    }
                }
                replaced = map.get(Long.valueOf(voiceId));
                if (replaced == null && map.size() >= ClientMediaCodec.CLIENT_VOICE_MAX_PER_SLOT) {
                    return false;
                }
            } else {
                map = new HashMap<>();
                BY_SLOT.put(Integer.valueOf(modSlot), map);
            }
            map.put(Long.valueOf(voiceId), created);
            hasAnyVoices = true;
        }
        if (replaced != null) {
            replaced.modPaused = false;
            replaced.pauseApplied = false;
            synchronized (LOCK) {
                recomputeModPausedLocked();
            }
            replaced.requestStop();
            sink.stop(replaced);
        }
        if (!sink.playResult(created)) {
            removeVoiceIfSame(modSlot, voiceId, created);
            return false;
        }
        sink.probe(created);
        return true;
    }

    /** Handles {@link ClientMediaCodec#SYNC_OP_CLIENT_VOICE_STATE} ({@code mod_slot:u32, voice_id:u64 -> state:u8}). */
    static int syncClientVoiceState(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientMediaCodec.CLIENT_VOICE_STATE_REQ_BYTES
            || in.length < inLen || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        int modSlot = PlayerOpsCodec.le32(in, 0);
        long voiceId = PlayerOpsCodec.le64(in, 4);
        if (modSlot < 0 || modSlot >= ClientMediaCodec.MAX_MOD_SLOTS) {
            return -1;
        }
        out[0] = (byte) ClientMediaCodec.VOICE_NONE;
        if (voiceId == 0L || !hasAnyVoices || mc == null || !mc.isSameThread()) {
            return 1;
        }
        SoundManager sm = mc.getSoundManager();
        if (sm == null) {
            return 1;
        }
        drainPendingStops(sm);
        out[0] = (byte) queryVoiceState(modSlot, voiceId, sinkFor(sm));
        return 1;
    }

    /** Returns the {@code VOICE_*} state of {@code (modSlot, voiceId)}, pruning dead entries. */
    static int queryVoiceState(int modSlot, long voiceId, VoiceSink sink) {
        if (modSlot < 0 || modSlot >= ClientMediaCodec.MAX_MOD_SLOTS
            || voiceId == 0L || sink == null || !hasAnyVoices) {
            return ClientMediaCodec.VOICE_NONE;
        }
        ModClientVoice existing;
        synchronized (LOCK) {
            HashMap<Long, ModClientVoice> map = BY_SLOT.get(Integer.valueOf(modSlot));
            existing = map != null ? map.get(Long.valueOf(voiceId)) : null;
        }
        if (existing == null) {
            return ClientMediaCodec.VOICE_NONE;
        }
        if (existing.isStopped()) {
            removeVoiceIfSame(modSlot, voiceId, existing);
            return ClientMediaCodec.VOICE_NONE;
        }
        int st = sink.queryState(existing);
        if (st == ClientMediaCodec.VOICE_NONE) {
            removeVoiceIfSame(modSlot, voiceId, existing);
        }
        return ClientMediaCodec.isValidVoiceState(st) ? st : ClientMediaCodec.VOICE_NONE;
    }

    private static int syncLocalPlayerSetVelocity(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientMediaCodec.LOCAL_VEL_REQ_BYTES || out == null || outCap < 1) {
            return -1;
        }
        float vx = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 0));
        float vy = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 4));
        float vz = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 8));
        int flags = PlayerOpsCodec.le32(in, 12);
        if (!Float.isFinite(vx) || !Float.isFinite(vy) || !Float.isFinite(vz)
            || !ClientMediaCodec.isValidLocalVelFlags(flags)) {
            return -1;
        }
        if (mc == null || !mc.isSameThread() || mc.level == null || mc.isPaused()) {
            out[0] = 0;
            return 1;
        }
        LocalPlayer player = mc.player;
        if (player == null) {
            out[0] = 0;
            return 1;
        }
        if ((flags & ClientMediaCodec.LOCAL_VEL_STOP_FALL_FLYING) != 0 && player.isFallFlying()) {
            player.stopFallFlying();
        }
        if ((flags & ClientMediaCodec.LOCAL_VEL_RESET_FALL_DISTANCE) != 0) {
            player.resetFallDistance();
        }
        if ((flags & ClientMediaCodec.LOCAL_VEL_SET) != 0) {
            player.setDeltaMovement(
                ClientMediaCodec.clampVelocity(vx),
                ClientMediaCodec.clampVelocity(vy),
                ClientMediaCodec.clampVelocity(vz)
            );
        } else if ((flags & ClientMediaCodec.LOCAL_VEL_ADD) != 0) {
            Vec3 cur = player.getDeltaMovement();
            player.setDeltaMovement(
                ClientMediaCodec.clampVelocity(cur.x + ClientMediaCodec.clampVelocity(vx)),
                ClientMediaCodec.clampVelocity(cur.y + ClientMediaCodec.clampVelocity(vy)),
                ClientMediaCodec.clampVelocity(cur.z + ClientMediaCodec.clampVelocity(vz))
            );
        }
        out[0] = 1;
        return 1;
    }

    /** Pure player-state eligibility check for {@link ClientMediaCodec#SYNC_OP_LOCAL_PLAYER_DROP_HELD}. */
    static boolean canPlayerDropHeld(boolean removed, boolean alive, boolean spectator, boolean heldEmpty) {
        return !removed && alive && !spectator && !heldEmpty;
    }

    /**
     * Drops one item or the entire selected hotbar stack on the client thread via vanilla
     * {@link MultiPlayerGameMode#dropItem(LocalPlayer, boolean)}, which removes from the selected
     * slot, calls {@code ensureHasSentCarriedItem()}, sends {@code ServerboundPlayerActionPacket}
     * ({@code DROP_ALL_ITEMS} or {@code DROP_ITEM}), and swings {@code MAIN_HAND}.
     */
    static boolean applyDropHeld(LocalPlayer player, MultiPlayerGameMode gameMode, boolean entire) {
        if (player == null || gameMode == null) {
            return false;
        }
        Inventory inv = player.getInventory();
        boolean heldEmpty = inv == null || inv.getSelectedItem().isEmpty();
        if (!canPlayerDropHeld(player.isRemoved(), player.isAlive(), player.isSpectator(), heldEmpty)) {
            return false;
        }
        gameMode.dropItem(player, entire);
        return true;
    }

    static int syncLocalPlayerDropHeld(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientMediaCodec.DROP_HELD_REQ_BYTES
            || in.length < ClientMediaCodec.DROP_HELD_REQ_BYTES
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        int entireByte = in[0] & 0xFF;
        if (entireByte > 1) {
            return -1;
        }
        out[0] = 0;
        if (mc == null || !mc.isSameThread()) {
            return 1;
        }
        if (mc.level == null || mc.getConnection() == null) {
            return 1;
        }
        if (applyDropHeld(mc.player, mc.gameMode, entireByte == 1)) {
            out[0] = 1;
        }
        return 1;
    }

    /** Returns the OR-composed {@code MOVE_HELD_*} mask across all active mod slots. */
    static int activeMovementHeldMask() {
        return movementHeldMask;
    }

    private static void recomputeMovementHeldMaskLocked() {
        int acc = 0;
        for (int i = 0; i < MOVEMENT_BY_SLOT.length; i++) {
            acc |= MOVEMENT_BY_SLOT[i] & ClientMediaCodec.MOVE_HELD_MASK;
        }
        movementHeldMask = acc;
    }

    /** Thread-safely sets or clears {@code slot}'s {@code MOVE_HELD_*} mask and refreshes the union. */
    static void setMovementSlot(int slot, int mask) {
        if (slot < 0 || slot >= MOVEMENT_BY_SLOT.length) {
            return;
        }
        int clean = mask & ClientMediaCodec.MOVE_HELD_MASK;
        synchronized (LOCK) {
            int prev = MOVEMENT_BY_SLOT[slot] & ClientMediaCodec.MOVE_HELD_MASK;
            if (prev == clean) {
                return;
            }
            MOVEMENT_BY_SLOT[slot] = (byte) clean;
            if ((prev & ~clean) == 0) {
                movementHeldMask = (movementHeldMask | clean) & ClientMediaCodec.MOVE_HELD_MASK;
            } else {
                recomputeMovementHeldMaskLocked();
            }
        }
    }

    /** Thread-safely clears {@code slot}'s {@code MOVE_HELD_*} mask. */
    static void clearMovementSlot(int slot) {
        if (movementHeldMask == 0 || slot < 0 || slot >= MOVEMENT_BY_SLOT.length) {
            return;
        }
        synchronized (LOCK) {
            if (MOVEMENT_BY_SLOT[slot] != 0) {
                MOVEMENT_BY_SLOT[slot] = 0;
                recomputeMovementHeldMaskLocked();
            }
        }
    }

    /** Thread-safely clears all mod slots' {@code MOVE_HELD_*} masks. */
    static void resetMovementHeld() {
        synchronized (LOCK) {
            if (movementHeldMask != 0) {
                Arrays.fill(MOVEMENT_BY_SLOT, (byte) 0);
                movementHeldMask = 0;
            }
        }
    }

    /** Handles {@link ClientMediaCodec#SYNC_OP_LOCAL_PLAYER_MOVEMENT_SET_HELD} ({@code 8 B}: slot, mask). */
    static int syncLocalPlayerMovementSetHeld(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientMediaCodec.MOVEMENT_SET_HELD_REQ_BYTES
            || in.length < ClientMediaCodec.MOVEMENT_SET_HELD_REQ_BYTES
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        int mask = PlayerOpsCodec.le32(in, 4);
        if (slot < 0 || slot >= ClientMediaCodec.MAX_MOD_SLOTS
            || (mask & ~ClientMediaCodec.MOVE_HELD_MASK) != 0) {
            return -1;
        }
        out[0] = 0;
        if (mask == 0) {
            // Clearing is thread-safe and always succeeds so releases and quarantine flushes never stick.
            clearMovementSlot(slot);
            out[0] = 1;
            return 1;
        }
        if (mc == null || !mc.isSameThread() || mc.level == null || mc.player == null) {
            return 1;
        }
        setMovementSlot(slot, mask);
        out[0] = 1;
        return 1;
    }

    /** Pure eligibility gate for applying {@code InputWrite.movement_set_held} during {@code KeyboardInput.tick()}. */
    static boolean canApplyMovementHeld(
        boolean paused,
        boolean hasLevel,
        boolean hasPlayer,
        boolean playerDeadOrDying,
        boolean playerRemoved,
        boolean matchesPlayerInput,
        Class<?> screenClass,
        boolean builtinMarrowOpen
    ) {
        return !paused
            && hasLevel
            && hasPlayer
            && !playerDeadOrDying
            && !playerRemoved
            && matchesPlayerInput
            && Mc264HudPhases.canSuppressOverlay(screenClass, builtinMarrowOpen);
    }

    /**
     * ORs the 7 {@code MOVE_HELD_*} bits in {@code mask} into {@code cur}, returning {@code cur}
     * unchanged (zero allocation) when every requested bit is already pressed.
     */
    static Input mergeMovementInput(Input cur, int mask) {
        Input base = cur != null ? cur : Input.EMPTY;
        int clean = mask & ClientMediaCodec.MOVE_HELD_MASK;
        if (clean == 0) {
            return base;
        }
        boolean fwd = base.forward() || (clean & ClientMediaCodec.MOVE_HELD_FORWARD) != 0;
        boolean back = base.backward() || (clean & ClientMediaCodec.MOVE_HELD_BACK) != 0;
        boolean left = base.left() || (clean & ClientMediaCodec.MOVE_HELD_LEFT) != 0;
        boolean right = base.right() || (clean & ClientMediaCodec.MOVE_HELD_RIGHT) != 0;
        boolean jump = base.jump() || (clean & ClientMediaCodec.MOVE_HELD_JUMP) != 0;
        boolean shift = base.shift() || (clean & ClientMediaCodec.MOVE_HELD_SNEAK) != 0;
        boolean sprint = base.sprint() || (clean & ClientMediaCodec.MOVE_HELD_SPRINT) != 0;
        if (fwd == base.forward()
            && back == base.backward()
            && left == base.left()
            && right == base.right()
            && jump == base.jump()
            && shift == base.shift()
            && sprint == base.sprint()) {
            return base;
        }
        return new Input(fwd, back, left, right, jump, shift, sprint);
    }

    /**
     * Recomputes {@code ClientInput.moveVector} matching Minecraft {@code 26.4.1}
     * {@code KeyboardInput.tick()}: opposite directions cancel to {@code 0}, {@code x = left - right},
     * {@code y = forward - backward}, normalized via {@link Vec2#normalized()}.
     */
    static Vec2 computeMoveVector(Input in) {
        if (in == null) {
            return Vec2.ZERO;
        }
        float fwd = in.forward() == in.backward() ? 0.0f : (in.forward() ? 1.0f : -1.0f);
        float left = in.left() == in.right() ? 0.0f : (in.left() ? 1.0f : -1.0f);
        if (left == 0.0f && fwd == 0.0f) {
            return Vec2.ZERO;
        }
        return new Vec2(left, fwd).normalized();
    }

    /**
     * Tail hook on {@code KeyboardInput.tick()}. Returns the replacement normalized
     * {@code moveVector} when {@code input.keyPresses} changed, or {@code null} to leave
     * {@code moveVector} untouched (zero-allocation fast path when no movement hold is active).
     */
    public static Vec2 onKeyboardInputTick(KeyboardInput input) {
        int mask = movementHeldMask;
        if (mask == 0 || input == null) {
            return null;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return null;
        }
        Minecraft mc = ad.clientInstance();
        if (mc == null) {
            return null;
        }
        LocalPlayer player = mc.player;
        Screen screen = mc.gui != null ? mc.gui.screen() : null;
        if (!canApplyMovementHeld(
            mc.isPaused(),
            mc.level != null,
            player != null,
            player != null && player.isDeadOrDying(),
            player != null && player.isRemoved(),
            player != null && player.input == input,
            screen != null ? screen.getClass() : null,
            ad.isBuiltinMarrowScreenOpen()
        )) {
            return null;
        }
        Input cur = input.keyPresses;
        Input merged = mergeMovementInput(cur, mask);
        if (merged == cur) {
            return null;
        }
        input.keyPresses = merged;
        return computeMoveVector(merged);
    }

    /** Returns {@code true} when a deferred {@code InputWrite.use_block} request is currently queued. */
    static boolean hasPendingUseBlock() {
        return hasPendingUseBlock;
    }

    /** Returns {@code true} when {@code InputWrite.use_block} has already been queued or used this client tick. */
    static boolean isUseBlockUsedThisTick() {
        synchronized (LOCK) {
            return useBlockUsedThisTick;
        }
    }

    /** Returns the current monotonic {@code InputWrite.use_block} generation counter (for tests). */
    static long useBlockGeneration() {
        synchronized (LOCK) {
            return useBlockGeneration;
        }
    }

    /**
     * Advances the once-per-client-tick {@code InputWrite.use_block} gate at the start of
     * {@link #onClientTick(Minecraft)}. Drops any pending request when {@code hasLevel} is
     * {@code false}; otherwise keeps the tick gate closed if an undrained request is still waiting
     * so at most one {@code useItemOn} executes per client tick.
     */
    static void beginUseBlockTick(boolean hasLevel) {
        synchronized (LOCK) {
            if (!hasLevel && pendingUseBlock != null) {
                pendingUseBlock = null;
                hasPendingUseBlock = false;
                useBlockGeneration++;
            }
            useBlockUsedThisTick = pendingUseBlock != null;
        }
    }

    /**
     * Atomically reserves the single per-tick {@code InputWrite.use_block} slot and returns its
     * non-zero generation, or {@code 0L} when arguments are invalid or a request was already queued
     * or executed this client tick.
     */
    static long tryEnqueueUseBlock(int ownerSlot, int x, int y, int z, int face, int hand) {
        if (ownerSlot < 0 || ownerSlot >= ClientMediaCodec.MAX_MOD_SLOTS
            || face < 0 || face > ClientMediaCodec.USE_BLOCK_MAX_FACE
            || hand < 0 || hand > ClientMediaCodec.USE_BLOCK_MAX_HAND) {
            return 0L;
        }
        synchronized (LOCK) {
            if (useBlockUsedThisTick || pendingUseBlock != null) {
                return 0L;
            }
            long gen = ++useBlockGeneration;
            if (gen == 0L) {
                gen = ++useBlockGeneration;
            }
            pendingUseBlock = new PendingUseBlock(ownerSlot, x, y, z, face, hand, gen);
            hasPendingUseBlock = true;
            useBlockUsedThisTick = true;
            return gen;
        }
    }

    /**
     * Atomically removes and returns the pending {@code InputWrite.use_block} request when
     * {@code expectedGen == 0L} or matches the stored generation; otherwise returns {@code null}.
     */
    static PendingUseBlock takePendingUseBlock(long expectedGen) {
        if (!hasPendingUseBlock) {
            return null;
        }
        synchronized (LOCK) {
            PendingUseBlock cur = pendingUseBlock;
            if (cur == null || (expectedGen != 0L && cur.generation() != expectedGen)) {
                return null;
            }
            pendingUseBlock = null;
            hasPendingUseBlock = false;
            useBlockGeneration++;
            return cur;
        }
    }

    /** Thread-safely drops a pending {@code InputWrite.use_block} request owned by {@code slot}. */
    static void clearUseBlockSlot(int slot) {
        if (!hasPendingUseBlock || slot < 0 || slot >= ClientMediaCodec.MAX_MOD_SLOTS) {
            return;
        }
        synchronized (LOCK) {
            if (pendingUseBlock != null && pendingUseBlock.ownerSlot() == slot) {
                pendingUseBlock = null;
                hasPendingUseBlock = false;
                useBlockGeneration++;
            }
        }
    }

    /** Handles {@link ClientMediaCodec#SYNC_OP_KEEP_BREAK_PROGRESS} ({@code mod_slot: u32 LE, enabled: u8}). */
    static int syncKeepBreakProgress(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientMediaCodec.KEEP_BREAK_PROGRESS_SYNC_BYTES
            || in.length < ClientMediaCodec.KEEP_BREAK_PROGRESS_SYNC_BYTES
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        int flag = in[4] & 0xFF;
        if (slot < 0 || slot >= Mc264WorldOps.KEEP_BREAK_MAX_SLOTS || flag > 1) {
            return -1;
        }
        out[0] = Mc264WorldOps.setKeepBreakProgress(slot, flag == 1) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /** Thread-safely clears any pending {@code InputWrite.use_block} request and resets the tick gate. */
    static void resetUseBlock() {
        synchronized (LOCK) {
            pendingUseBlock = null;
            hasPendingUseBlock = false;
            useBlockUsedThisTick = false;
            useBlockGeneration++;
        }
    }

    /** Pure gameplay and safety gate evaluated at both queue time and deferred execution time. */
    static boolean canUseBlockState(
        boolean sameThread,
        boolean hasLevel,
        boolean hasPlayer,
        boolean hasGameMode,
        boolean hasConnection,
        boolean paused,
        boolean hasGui,
        boolean screenOpen,
        boolean overlayOpen,
        boolean marrowScreenOpen,
        boolean playerDeadOrDying,
        boolean playerRemoved,
        boolean spectator,
        boolean destroying,
        boolean handsBusy,
        boolean itemEnabled,
        boolean inWorldBounds,
        boolean chunkLoaded,
        boolean inWorldBorder,
        boolean withinReach
    ) {
        return sameThread
            && hasLevel
            && hasPlayer
            && hasGameMode
            && hasConnection
            && !paused
            && hasGui
            && !screenOpen
            && !overlayOpen
            && !marrowScreenOpen
            && !playerDeadOrDying
            && !playerRemoved
            && !spectator
            && !destroying
            && !handsBusy
            && itemEnabled
            && inWorldBounds
            && chunkLoaded
            && inWorldBorder
            && withinReach;
    }

    /** Evaluates all client-thread, screen, player, chunk, border, and strict vanilla reach checks. */
    static boolean isUseBlockAllowedNow(Mc264Adapter ad, Minecraft mc, int x, int y, int z, int face, int hand) {
        if (ad == null || mc == null
            || face < 0 || face > ClientMediaCodec.USE_BLOCK_MAX_FACE
            || hand < 0 || hand > ClientMediaCodec.USE_BLOCK_MAX_HAND) {
            return false;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || rt.isDedicatedServer() || rt.isShutdown() || !mc.isSameThread()) {
            return false;
        }
        ClientLevel level = mc.level;
        LocalPlayer player = mc.player;
        MultiPlayerGameMode gameMode = mc.gameMode;
        boolean hasConnection = mc.getConnection() != null;
        boolean hasGui = mc.gui != null;
        boolean screenOpen = hasGui && mc.gui.screen() != null;
        boolean overlayOpen = hasGui && mc.gui.overlay() != null;
        boolean marrowScreenOpen = ad.isAnyMarrowScreenOpen();
        if (level == null || player == null || gameMode == null) {
            return false;
        }
        InteractionHand interactionHand = hand == 0 ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND;
        ItemStack stack = player.getItemInHand(interactionHand);
        boolean itemEnabled = stack != null && stack.isItemEnabled(level.enabledFeatures());
        BlockPos pos = new BlockPos(x, y, z);
        boolean inWorldBounds = level.isInWorldBounds(pos);
        boolean chunkLoaded = false;
        boolean inWorldBorder = false;
        boolean withinReach = false;
        if (inWorldBounds) {
            ClientChunkCache chunkSource = level.getChunkSource();
            LevelChunk chunk = chunkSource != null ? chunkSource.getChunkNow(x >> 4, z >> 4) : null;
            chunkLoaded = chunk != null && !chunk.isEmpty();
            WorldBorder border = level.getWorldBorder();
            inWorldBorder = border != null && border.isWithinBounds(pos);
            withinReach = player.isWithinBlockInteractionRange(pos, 0.0d);
        }
        return canUseBlockState(
            true,
            true,
            true,
            true,
            hasConnection,
            mc.isPaused(),
            hasGui,
            screenOpen,
            overlayOpen,
            marrowScreenOpen,
            player.isDeadOrDying(),
            player.isRemoved(),
            player.isSpectator() || gameMode.isSpectator(),
            gameMode.isDestroying(),
            player.isHandsBusy(),
            itemEnabled,
            inWorldBounds,
            chunkLoaded,
            inWorldBorder,
            withinReach
        );
    }

    /** Builds a {@link BlockHitResult} centered on {@code face} ({@code 0..5}) of {@code (x, y, z)}. */
    static BlockHitResult buildUseBlockHit(int x, int y, int z, int face) {
        if (face < 0 || face > ClientMediaCodec.USE_BLOCK_MAX_FACE) {
            return null;
        }
        BlockPos pos = new BlockPos(x, y, z);
        Direction dir = Direction.from3DDataValue(face);
        Vec3 hitPos = Vec3.atCenterOf(pos).add(
            dir.getStepX() * 0.5d,
            dir.getStepY() * 0.5d,
            dir.getStepZ() * 0.5d
        );
        return new BlockHitResult(hitPos, dir, pos, false);
    }

    /** Matches Minecraft {@code 26.4.1} {@code Minecraft.startUseItem()} client swing predicate. */
    static boolean shouldSwingUseBlock(InteractionResult result) {
        return result instanceof InteractionResult.Success success
            && success.swingSource() == InteractionResult.SwingSource.PREDICTED;
    }

    /** Matches Minecraft {@code 26.4.1} {@code Minecraft.startUseItem()} {@code LocalPlayer.itemUsed} predicate. */
    static boolean shouldNotifyItemUsed(boolean stackEmpty, int prevCount, int newCount, boolean infiniteMaterials) {
        return !stackEmpty && (newCount != prevCount || infiniteMaterials);
    }

    /**
     * Calls {@link MultiPlayerGameMode#useItemOn(LocalPlayer, InteractionHand, BlockHitResult)} and,
     * on a {@link InteractionResult.Success} with {@link InteractionResult.SwingSource#PREDICTED},
     * swings and notifies {@link LocalPlayer#itemUsed(InteractionHand)} matching
     * {@code Minecraft.startUseItem()}.
     */
    static boolean executeUseBlock(
        LocalPlayer player, MultiPlayerGameMode gameMode, int x, int y, int z, int face, int hand
    ) {
        if (player == null || gameMode == null || hand < 0 || hand > ClientMediaCodec.USE_BLOCK_MAX_HAND) {
            return false;
        }
        BlockHitResult hit = buildUseBlockHit(x, y, z, face);
        if (hit == null) {
            return false;
        }
        InteractionHand interactionHand = hand == 0 ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND;
        ItemStack stack = player.getItemInHand(interactionHand);
        if (stack == null) {
            return false;
        }
        SwingAnimation swingAnim = stack.getInteractAnimation();
        int prevCount = stack.getCount();
        InteractionResult result = gameMode.useItemOn(player, interactionHand, hit);
        if (shouldSwingUseBlock(result)) {
            player.swing(interactionHand, swingAnim, false);
            if (shouldNotifyItemUsed(stack.isEmpty(), prevCount, stack.getCount(), player.hasInfiniteMaterials())) {
                player.itemUsed(interactionHand);
            }
        }
        return true;
    }

    /**
     * Handles {@link ClientMediaCodec#SYNC_OP_LOCAL_PLAYER_USE_BLOCK}
     * ({@code 18 B}: {@code mod_slot, x, y, z, face, hand}). Validates all gates at queue time and
     * defers {@code useItemOn} via {@link Minecraft#schedule(Runnable)} (plus post-dispatch drain in
     * {@link Mc264Adapter#onClientTick(Minecraft)}) so native dispatch never re-enters.
     */
    static int syncLocalPlayerUseBlock(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientMediaCodec.USE_BLOCK_REQ_BYTES
            || in.length < ClientMediaCodec.USE_BLOCK_REQ_BYTES
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        int x = PlayerOpsCodec.le32(in, 4);
        int y = PlayerOpsCodec.le32(in, 8);
        int z = PlayerOpsCodec.le32(in, 12);
        int face = in[16] & 0xFF;
        int hand = in[17] & 0xFF;
        if (slot < 0 || slot >= ClientMediaCodec.MAX_MOD_SLOTS
            || face > ClientMediaCodec.USE_BLOCK_MAX_FACE
            || hand > ClientMediaCodec.USE_BLOCK_MAX_HAND) {
            return -1;
        }
        out[0] = 0;
        if (hasPendingUseBlock || isUseBlockUsedThisTick()) {
            return 1;
        }
        if (!isUseBlockAllowedNow(ad, mc, x, y, z, face, hand)) {
            return 1;
        }
        long gen = tryEnqueueUseBlock(slot, x, y, z, face, hand);
        if (gen == 0L) {
            return 1;
        }
        mc.schedule(() -> drainScheduledUseBlock(gen));
        out[0] = 1;
        return 1;
    }

    private static void drainScheduledUseBlock(long expectedGen) {
        if (!hasPendingUseBlock) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            takePendingUseBlock(expectedGen);
            return;
        }
        drainPendingUseBlock(ad, ad.clientInstance(), expectedGen);
    }

    /** Drains the queued {@code InputWrite.use_block} request on the client thread outside native dispatch. */
    static boolean drainPendingUseBlock(Mc264Adapter ad, Minecraft mc) {
        if (!hasPendingUseBlock) {
            return false;
        }
        return drainPendingUseBlock(ad, mc, 0L);
    }

    static boolean drainPendingUseBlock(Mc264Adapter ad, Minecraft mc, long expectedGen) {
        if (!hasPendingUseBlock || ad == null || mc == null) {
            return false;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || rt.isDedicatedServer()) {
            return false;
        }
        if (rt.isShutdown()) {
            takePendingUseBlock(expectedGen);
            return false;
        }
        if (!mc.isSameThread() || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return false;
        }
        PendingUseBlock req = takePendingUseBlock(expectedGen);
        if (req == null) {
            return false;
        }
        if (!isUseBlockAllowedNow(ad, mc, req.x(), req.y(), req.z(), req.face(), req.hand())) {
            return false;
        }
        return executeUseBlock(mc.player, mc.gameMode, req.x(), req.y(), req.z(), req.face(), req.hand());
    }

    /** Opens the once-per-client-tick {@code InputWrite.dig_block} gate on a new client tick or level. */
    static void resetDigBlockGate() {
        synchronized (LOCK) {
            digBlockUsedThisTick = false;
        }
    }

    /** Claims the single {@code InputWrite.dig_block} action of this client tick, shared by every mod slot. */
    static boolean tryAcquireDigBlockGate() {
        synchronized (LOCK) {
            if (digBlockUsedThisTick) {
                return false;
            }
            digBlockUsedThisTick = true;
            return true;
        }
    }

    /**
     * Pure dig-only gate applied on top of {@link #isUseBlockAllowedNow}. Manual input always wins.
     * {@code DIG_ABORT} only cancels, so it skips the block and held-item rules: the block may
     * already be gone, or the player may have switched items since {@code DIG_START}.
     */
    static boolean canDigBlockState(
        int action,
        boolean connected,
        boolean clientLoaded,
        boolean attackHeld,
        boolean useHeld,
        boolean usingItem,
        boolean air,
        boolean blockRestricted,
        boolean itemCanDestroy,
        boolean piercingWeapon,
        boolean attackCharging
    ) {
        if (!connected || !clientLoaded || attackHeld || useHeld || usingItem) {
            return false;
        }
        return switch (action) {
            case ClientMediaCodec.DIG_START ->
                !air && !blockRestricted && itemCanDestroy && !piercingWeapon && !attackCharging;
            case ClientMediaCodec.DIG_STOP -> !air && !blockRestricted && itemCanDestroy && !piercingWeapon;
            case ClientMediaCodec.DIG_ABORT -> true;
            default -> false;
        };
    }

    /** Evaluates the shared {@code use_block} checks plus vanilla's client-side mining restrictions. */
    static boolean isDigBlockAllowedNow(Mc264Adapter ad, Minecraft mc, int x, int y, int z, int face, int action) {
        if (!isUseBlockAllowedNow(ad, mc, x, y, z, face, 0)) {
            return false;
        }
        LocalPlayer player = mc.player;
        ClientPacketListener connection = mc.getConnection();
        BlockPos pos = new BlockPos(x, y, z);
        BlockState state = mc.level.getBlockState(pos);
        ItemStack stack = player.getMainHandItem();
        return canDigBlockState(
            action,
            connection.getConnection().isConnected(),
            connection.hasClientLoaded(),
            mc.options.keyAttack.isDown(),
            mc.options.keyUse.isDown(),
            player.isUsingItem(),
            state.isAir(),
            player.blockActionRestricted(mc.level, pos, mc.gameMode.getPlayerMode()),
            stack.canDestroyBlock(state, mc.level, pos, player),
            stack.has(DataComponents.PIERCING_WEAPON),
            player.cannotAttackWithItem(stack, 0)
        );
    }

    /** Resolves vanilla's package-private prediction handler getter on first use, so no prior block action is needed. */
    static final class PredictionAccess {
        static final MethodHandle GET_HANDLER;

        static {
            try {
                GET_HANDLER = MethodHandles.privateLookupIn(ClientLevel.class, MethodHandles.lookup()).findVirtual(
                    ClientLevel.class,
                    "getBlockStatePredictionHandler",
                    MethodType.methodType(BlockStatePredictionHandler.class)
                );
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        private PredictionAccess() {}

        static BlockStatePredictionHandler handler(ClientLevel level) {
            try {
                return (BlockStatePredictionHandler) GET_HANDLER.invokeExact(level);
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable e) {
                throw new AssertionError(e);
            }
        }
    }

    /**
     * Sends one dig packet inside vanilla's own prediction scope, like
     * {@code MultiPlayerGameMode.startPrediction}, and returns its sequence, or {@code 0} when a
     * prediction is already open or this tick's action is spent. The local level and vanilla's
     * destroy target stay untouched; the server decides the result.
     */
    private static int sendDigBlock(Minecraft mc, int x, int y, int z, int face, int action) {
        ServerboundPlayerActionPacket.Action packetAction = switch (action) {
            case ClientMediaCodec.DIG_START -> ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK;
            case ClientMediaCodec.DIG_STOP -> ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK;
            case ClientMediaCodec.DIG_ABORT -> ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK;
            default -> throw new IllegalArgumentException("dig action " + action);
        };
        BlockStatePredictionHandler handler = PredictionAccess.handler(mc.level);
        if (handler.isPredicting() || handler.currentSequence() == Integer.MAX_VALUE || !tryAcquireDigBlockGate()) {
            return 0;
        }
        try (BlockStatePredictionHandler prediction = handler.startPredicting()) {
            int sequence = prediction.currentSequence();
            mc.getConnection().send(new ServerboundPlayerActionPacket(
                packetAction, new BlockPos(x, y, z), Direction.from3DDataValue(face), sequence
            ));
            return sequence;
        }
    }

    /**
     * Handles {@link ClientMediaCodec#SYNC_OP_LOCAL_PLAYER_DIG_BLOCK}
     * ({@code 18 B}: {@code mod_slot, x, y, z, face, action}). Runs inline because sending the
     * packet never re-enters native dispatch. Refused calls do not spend the tick's action.
     */
    static int syncLocalPlayerDigBlock(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientMediaCodec.DIG_BLOCK_REQ_BYTES
            || in.length < ClientMediaCodec.DIG_BLOCK_REQ_BYTES
            || out == null || outCap < ClientMediaCodec.DIG_BLOCK_RESP_BYTES
            || out.length < ClientMediaCodec.DIG_BLOCK_RESP_BYTES) {
            return -1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        int x = PlayerOpsCodec.le32(in, 4);
        int y = PlayerOpsCodec.le32(in, 8);
        int z = PlayerOpsCodec.le32(in, 12);
        int face = in[16] & 0xFF;
        int action = in[17] & 0xFF;
        if (slot < 0 || slot >= ClientMediaCodec.MAX_MOD_SLOTS
            || face > ClientMediaCodec.DIG_BLOCK_MAX_FACE
            || action > ClientMediaCodec.DIG_ABORT) {
            return -1;
        }
        int sequence = isDigBlockAllowedNow(ad, mc, x, y, z, face, action)
            ? sendDigBlock(mc, x, y, z, face, action)
            : 0;
        PlayerOpsCodec.putLe32(out, 0, sequence);
        return ClientMediaCodec.DIG_BLOCK_RESP_BYTES;
    }

    /** Returns {@code true} when at least one {@code Audio.set_music_delay} rule is installed. */
    static boolean hasMusicDelayRules() {
        return hasMusicDelayRules;
    }

    /** Returns the total number of installed {@code Audio.set_music_delay} rules (for tests). */
    static int musicDelayRuleCount() {
        synchronized (LOCK) {
            return musicRuleCount;
        }
    }

    /**
     * Thread-safely sets or removes {@code slot}'s delay rule for {@code musicHash} ({@code 0L} =
     * fallback). Passing either {@code minTicks < 0} or {@code maxTicks < 0} removes the rule and
     * returns {@code true} (no-op if absent). Returns {@code false} for invalid arguments or when
     * inserting a new rule would exceed {@link ClientMediaCodec#MUSIC_DELAY_MAX_RULES}.
     */
    static boolean setMusicDelay(int slot, long musicHash, int minTicks, int maxTicks) {
        if (slot < 0 || slot >= ClientMediaCodec.MAX_MOD_SLOTS
            || !ClientMediaCodec.isValidMusicDelayRange(minTicks, maxTicks)) {
            return false;
        }
        boolean remove = minTicks < 0 || maxTicks < 0;
        synchronized (LOCK) {
            for (int i = 0; i < musicRuleCount; i++) {
                if (MUSIC_RULE_SLOT[i] == slot && MUSIC_RULE_HASH[i] == musicHash) {
                    if (remove) {
                        int last = --musicRuleCount;
                        if (i != last) {
                            MUSIC_RULE_SLOT[i] = MUSIC_RULE_SLOT[last];
                            MUSIC_RULE_HASH[i] = MUSIC_RULE_HASH[last];
                            MUSIC_RULE_MIN[i] = MUSIC_RULE_MIN[last];
                            MUSIC_RULE_MAX[i] = MUSIC_RULE_MAX[last];
                            MUSIC_RULE_SEQ[i] = MUSIC_RULE_SEQ[last];
                        }
                        hasMusicDelayRules = musicRuleCount > 0;
                    } else {
                        MUSIC_RULE_MIN[i] = minTicks;
                        MUSIC_RULE_MAX[i] = maxTicks;
                        MUSIC_RULE_SEQ[i] = ++musicRuleSeq;
                    }
                    return true;
                }
            }
            if (remove) {
                return true;
            }
            if (musicRuleCount >= ClientMediaCodec.MUSIC_DELAY_MAX_RULES) {
                return false;
            }
            int idx = musicRuleCount++;
            MUSIC_RULE_SLOT[idx] = slot;
            MUSIC_RULE_HASH[idx] = musicHash;
            MUSIC_RULE_MIN[idx] = minTicks;
            MUSIC_RULE_MAX[idx] = maxTicks;
            MUSIC_RULE_SEQ[idx] = ++musicRuleSeq;
            hasMusicDelayRules = true;
            return true;
        }
    }

    /** Thread-safely removes every {@code Audio.set_music_delay} rule owned by {@code slot}. */
    static void clearMusicDelaySlot(int slot) {
        if (!hasMusicDelayRules || slot < 0 || slot >= ClientMediaCodec.MAX_MOD_SLOTS) {
            return;
        }
        synchronized (LOCK) {
            int i = 0;
            while (i < musicRuleCount) {
                if (MUSIC_RULE_SLOT[i] == slot) {
                    int last = --musicRuleCount;
                    if (i != last) {
                        MUSIC_RULE_SLOT[i] = MUSIC_RULE_SLOT[last];
                        MUSIC_RULE_HASH[i] = MUSIC_RULE_HASH[last];
                        MUSIC_RULE_MIN[i] = MUSIC_RULE_MIN[last];
                        MUSIC_RULE_MAX[i] = MUSIC_RULE_MAX[last];
                        MUSIC_RULE_SEQ[i] = MUSIC_RULE_SEQ[last];
                    }
                } else {
                    i++;
                }
            }
            hasMusicDelayRules = musicRuleCount > 0;
        }
    }

    /**
     * Clears all {@code Audio.set_music_delay} rules across all slots (client close and
     * {@code uninstall()} only, so {@code .Init}-staged local-mod rules survive world swaps and
     * title-screen {@code disconnectWithProgressScreen()}).
     */
    static void resetMusicDelays() {
        synchronized (LOCK) {
            musicRuleCount = 0;
            hasMusicDelayRules = false;
            cachedMusicId = null;
            cachedMusicHash = 0L;
        }
    }

    /**
     * Zero-allocation lookup returning {@code ((long) minTicks << 32) | (maxTicks & 0xFFFF_FFFFL)},
     * or {@code -1L} when no rule matches {@code eventHash}. Any specific ({@code != 0L}) rule
     * beats any fallback ({@code 0L}) rule; most-recently-set wins ties across mod slots.
     */
    static long resolveMusicDelayPacked(long eventHash) {
        if (!hasMusicDelayRules) {
            return -1L;
        }
        synchronized (LOCK) {
            long specSeq = -1L;
            int specMin = 0;
            int specMax = 0;
            long fbSeq = -1L;
            int fbMin = 0;
            int fbMax = 0;
            for (int i = 0; i < musicRuleCount; i++) {
                long h = MUSIC_RULE_HASH[i];
                long seq = MUSIC_RULE_SEQ[i];
                if (eventHash != 0L && h == eventHash) {
                    if (seq > specSeq) {
                        specSeq = seq;
                        specMin = MUSIC_RULE_MIN[i];
                        specMax = MUSIC_RULE_MAX[i];
                    }
                } else if (h == 0L && seq > fbSeq) {
                    fbSeq = seq;
                    fbMin = MUSIC_RULE_MIN[i];
                    fbMax = MUSIC_RULE_MAX[i];
                }
            }
            if (specSeq >= 0L) {
                return (((long) specMin) << 32) | (specMax & 0xFFFF_FFFFL);
            }
            if (fbSeq >= 0L) {
                return (((long) fbMin) << 32) | (fbMax & 0xFFFF_FFFFL);
            }
            return -1L;
        }
    }

    /** Pure check for whether music delay overrides should apply without forcing muted/headless audio on. */
    static boolean canApplyMusicDelay(boolean headless, boolean dedicatedServer, float finalMusicVolume) {
        return !headless && !dedicatedServer && finalMusicVolume > 0.0f;
    }

    private static boolean isMusicDelayActiveNow() {
        if (Boolean.getBoolean("marrow.headless")) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return true;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        boolean headless = rt != null && rt.isHeadless();
        boolean dedicated = rt != null && rt.isDedicatedServer();
        Minecraft mc = ad.clientInstance();
        float vol = (mc != null && mc.options != null)
            ? mc.options.getFinalSoundSourceVolume(SoundSource.MUSIC)
            : 1.0f;
        return canApplyMusicDelay(headless, dedicated, vol);
    }

    private static long musicEventHash(Music music) {
        if (music == null) {
            return 0L;
        }
        Holder<SoundEvent> holder = music.sound();
        if (holder == null) {
            return 0L;
        }
        SoundEvent ev = holder.value();
        if (ev == null) {
            return 0L;
        }
        Identifier id = ev.location();
        if (id == null) {
            return 0L;
        }
        if (id == cachedMusicId) {
            return cachedMusicHash;
        }
        long h = Xxh64.hash(id.toString());
        cachedMusicId = id;
        cachedMusicHash = h;
        return h;
    }

    /** Redirect target for {@code Music.minDelay()} inside {@code MusicManager.tick()}. */
    public static int musicMinDelay(Music music) {
        int vanilla = music != null ? music.minDelay() : 0;
        if (!hasMusicDelayRules || music == null || !isMusicDelayActiveNow()) {
            return vanilla;
        }
        long packed = resolveMusicDelayPacked(musicEventHash(music));
        return packed >= 0L ? (int) (packed >>> 32) : vanilla;
    }

    /** Redirect target for {@code Music.maxDelay()} inside {@code MusicManager.tick()}. */
    public static int musicMaxDelay(Music music) {
        int vanilla = music != null ? music.maxDelay() : 0;
        if (!hasMusicDelayRules || music == null || !isMusicDelayActiveNow()) {
            return vanilla;
        }
        long packed = resolveMusicDelayPacked(musicEventHash(music));
        return packed >= 0L ? (int) packed : vanilla;
    }

    /**
     * Post-call hook wrapping {@code MusicManager$MusicFrequency.getNextSongDelay(Music, RandomSource)}
     * inside {@code MusicManager}.
     */
    public static int overrideNextSongDelay(int vanillaDelay, Music music, RandomSource random) {
        if (!hasMusicDelayRules || music == null || random == null || !isMusicDelayActiveNow()) {
            return vanillaDelay;
        }
        long packed = resolveMusicDelayPacked(musicEventHash(music));
        if (packed < 0L) {
            return vanillaDelay;
        }
        int minTicks = (int) (packed >>> 32);
        int maxTicks = (int) packed;
        return Mth.nextInt(random, minTicks, maxTicks);
    }

    /** Handles {@link ClientMediaCodec#SYNC_OP_SET_MUSIC_DELAY} ({@code 20 B}, {@code .Init}-safe). */
    static int syncSetMusicDelay(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientMediaCodec.SET_MUSIC_DELAY_REQ_BYTES
            || in.length < ClientMediaCodec.SET_MUSIC_DELAY_REQ_BYTES
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        long musicHash = PlayerOpsCodec.le64(in, 4);
        int minTicks = PlayerOpsCodec.le32(in, 12);
        int maxTicks = PlayerOpsCodec.le32(in, 16);
        if (slot < 0 || slot >= ClientMediaCodec.MAX_MOD_SLOTS
            || !ClientMediaCodec.isValidMusicDelayRange(minTicks, maxTicks)) {
            return -1;
        }
        out[0] = setMusicDelay(slot, musicHash, minTicks, maxTicks) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /** Encodes a 21-byte {@link ClientMediaCodec#SYNC_OP_MUSIC_STATE} reply into {@code out}. */
    static int encodeMusicStateFields(long eventHash, long trackHash, int nextSongDelay, boolean playing, byte[] out) {
        if (out == null || out.length < ClientMediaCodec.MUSIC_STATE_RESP_BYTES) {
            return -1;
        }
        PlayerOpsCodec.putLe64(out, 0, eventHash);
        PlayerOpsCodec.putLe64(out, 8, trackHash);
        PlayerOpsCodec.putLe32(out, 16, nextSongDelay);
        out[20] = playing ? (byte) 1 : (byte) 0;
        return ClientMediaCodec.MUSIC_STATE_RESP_BYTES;
    }

    /** Reads {@link MusicManagerAccess} and encodes a 21-byte {@code MusicState} reply (zero reflection). */
    static int encodeMusicState(MusicManagerAccess acc, SoundManager sm, byte[] out) {
        if (acc == null) {
            return 0;
        }
        SoundInstance cur = acc.marrow$getCurrentMusic();
        int delay = acc.marrow$getNextSongDelay();
        boolean playing = cur != null && (sm == null || sm.isActive(cur));
        long eventHash = 0L;
        long trackHash = 0L;
        if (playing) {
            Identifier evId = cur.getIdentifier();
            if (evId != null) {
                eventHash = Xxh64.hash(evId.toString());
            }
            Sound snd = cur.getSound();
            if (snd != null && snd.getLocation() != null) {
                trackHash = Xxh64.hash(snd.getLocation().toString());
            }
        }
        return encodeMusicStateFields(eventHash, trackHash, delay, playing, out);
    }

    /** Handles {@link ClientMediaCodec#SYNC_OP_MUSIC_STATE} ({@code 0 B} req -> {@code 0 B} or {@code 21 B}). */
    static int syncMusicState(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 0 || out == null
            || outCap < ClientMediaCodec.MUSIC_STATE_RESP_BYTES
            || out.length < ClientMediaCodec.MUSIC_STATE_RESP_BYTES) {
            return -1;
        }
        if (mc == null || !mc.isSameThread()) {
            return 0;
        }
        MusicManager mm = mc.getMusicManager();
        if (!(mm instanceof MusicManagerAccess acc)) {
            return 0;
        }
        return encodeMusicState(acc, mc.getSoundManager(), out);
    }

    // -----------------------------------------------------------------------
    // Audio.music_hold (622) & Audio.music_disc_playing (623) (#1653)
    // -----------------------------------------------------------------------

    private static final Object MUSIC_HOLD_LOCK = new Object();
    private static final long[] MUSIC_HOLD_MASK = new long[ClientMediaCodec.MUSIC_HOLD_MAX_MOD_SLOTS / 64];
    private static volatile boolean musicHeld;
    /** Active jukebox disc {@code SoundInstance}s keyed by {@code BlockPos.asLong()} (client thread only). */
    private static final HashMap<Long, SoundInstance> ACTIVE_JUKEBOX_SONGS = new HashMap<>();

    /** Head-veto hook target on {@code MusicManager.tick()} (single {@code volatile boolean} read). */
    public static boolean isMusicHeld() {
        return musicHeld;
    }

    /**
     * Sets or clears {@code slot}'s music hold (per-slot OR).
     * Returns {@code -1} on invalid slot, {@code 1} on a {@code 0 -> 1} transition (caller should
     * stop the active track), and {@code 0} otherwise.
     */
    static int setMusicHold(int slot, boolean on) {
        if (slot < 0 || slot >= ClientMediaCodec.MUSIC_HOLD_MAX_MOD_SLOTS) {
            return -1;
        }
        int w = slot >>> 6;
        long bit = 1L << (slot & 63);
        synchronized (MUSIC_HOLD_LOCK) {
            boolean wasHeld = musicHeld;
            if (on) {
                MUSIC_HOLD_MASK[w] |= bit;
                musicHeld = true;
                return wasHeld ? 0 : 1;
            }
            if ((MUSIC_HOLD_MASK[w] & bit) != 0L) {
                MUSIC_HOLD_MASK[w] &= ~bit;
                musicHeld = anyMusicHoldLocked();
            }
            return 0;
        }
    }

    private static boolean anyMusicHoldLocked() {
        for (long word : MUSIC_HOLD_MASK) {
            if (word != 0L) {
                return true;
            }
        }
        return false;
    }

    /** Thread-safely clears {@code slot}'s {@code Audio.music_hold} bit. */
    static void clearMusicHoldSlot(int slot) {
        if (!musicHeld || slot < 0 || slot >= ClientMediaCodec.MUSIC_HOLD_MAX_MOD_SLOTS) {
            return;
        }
        setMusicHold(slot, false);
    }

    /** Thread-safely clears all {@code Audio.music_hold} bits (world leave, disconnect, pack swap, close, uninstall). */
    static void resetMusicHolds() {
        synchronized (MUSIC_HOLD_LOCK) {
            java.util.Arrays.fill(MUSIC_HOLD_MASK, 0L);
            musicHeld = false;
        }
    }

    /** Handles {@link ClientMediaCodec#SYNC_OP_MUSIC_HOLD} ({@code mod_slot:u32, on:u8} = 5 B -> 1 B bool). */
    static int syncMusicHold(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientMediaCodec.MUSIC_HOLD_SYNC_BYTES || in.length < inLen
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        if (mc != null && !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        int onByte = in[4] & 0xFF;
        if (onByte > 1) {
            out[0] = 0;
            return 1;
        }
        int tr = setMusicHold(slot, onByte == 1);
        if (tr < 0) {
            out[0] = 0;
            return 1;
        }
        if (tr == 1 && mc != null && (ad == null || !Mc264ScreenHooks.isHeadless(ad.hostRuntime()))) {
            MusicManager mm = mc.getMusicManager();
            if (mm != null) {
                mm.stopPlaying();
            }
        }
        out[0] = 1;
        return 1;
    }

    /** Tail hook on {@code LevelEventHandler.playJukeboxSong(Holder, BlockPos)}. */
    public static void onJukeboxSongPlayed(java.util.Map<?, ?> playingJukeboxSongs, net.minecraft.core.BlockPos pos) {
        if (playingJukeboxSongs == null || pos == null) {
            return;
        }
        Object v = playingJukeboxSongs.get(pos);
        if (v instanceof SoundInstance si) {
            synchronized (ACTIVE_JUKEBOX_SONGS) {
                ACTIVE_JUKEBOX_SONGS.put(Long.valueOf(pos.asLong()), si);
            }
        }
    }

    /** Head hook on {@code LevelEventHandler.stopJukeboxSong(BlockPos)}. */
    public static void onJukeboxSongStopped(net.minecraft.core.BlockPos pos) {
        if (pos == null) {
            return;
        }
        synchronized (ACTIVE_JUKEBOX_SONGS) {
            if (!ACTIVE_JUKEBOX_SONGS.isEmpty()) {
                ACTIVE_JUKEBOX_SONGS.remove(Long.valueOf(pos.asLong()));
            }
        }
    }

    static void clearJukeboxSongs() {
        synchronized (ACTIVE_JUKEBOX_SONGS) {
            ACTIVE_JUKEBOX_SONGS.clear();
        }
    }

    static boolean isWithinDiscRange(double lx, double ly, double lz, double sx, double sy, double sz, double range) {
        if (!Double.isFinite(range) || range <= 0.0) {
            return false;
        }
        double dx = lx - sx;
        double dy = ly - sy;
        double dz = lz - sz;
        return dx * dx + dy * dy + dz * dz <= range * range;
    }

    /** Handles {@link ClientMediaCodec#SYNC_OP_MUSIC_DISC_PLAYING} ({@code 0 B} req -> {@code 1 B} bool). */
    static int syncMusicDiscPlaying(Minecraft mc, int inLen, byte[] out, int outCap) {
        if (inLen != 0 || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        out[0] = (byte) (isMusicDiscPlaying(mc) ? 1 : 0);
        return 1;
    }

    static boolean isMusicDiscPlaying(Minecraft mc) {
        if (mc == null || !mc.isSameThread() || mc.level == null) {
            return false;
        }
        SoundManager sm = mc.getSoundManager();
        if (sm == null) {
            return false;
        }
        net.minecraft.world.entity.Entity listener = mc.getCameraEntity();
        if (listener == null) {
            listener = mc.player;
        }
        if (listener == null) {
            return false;
        }
        double lx = listener.getX();
        double ly = listener.getY();
        double lz = listener.getZ();
        synchronized (ACTIVE_JUKEBOX_SONGS) {
            if (ACTIVE_JUKEBOX_SONGS.isEmpty()) {
                return false;
            }
            java.util.Iterator<SoundInstance> it = ACTIVE_JUKEBOX_SONGS.values().iterator();
            while (it.hasNext()) {
                SoundInstance si = it.next();
                if (si == null || !sm.isActive(si)) {
                    it.remove();
                    continue;
                }
                if (si.isRelative()) {
                    return true;
                }
                net.minecraft.client.resources.sounds.Sound snd = si.getSound();
                double att = snd != null ? snd.getAttenuationDistance() : 16.0;
                double range = Math.max(si.getVolume(), 1.0f) * att;
                if (isWithinDiscRange(lx, ly, lz, si.getX(), si.getY(), si.getZ(), range)) {
                    return true;
                }
            }
            return false;
        }
    }
    /** Called once per client tick on the render thread to refresh open creative-tab icons, drain deferred stops, and stop voices on pause. */
    static void onClientTick(Minecraft mc) {
        if (mc == null) {
            return;
        }
        beginUseBlockTick(mc.level != null);
        resetDigBlockGate();
        Mc264FrameReadback.onClientTick(mc);
        Mc264HeldCanvas.onClientTick(mc);
        if (!PENDING_TOAST_HIDE.isEmpty() && mc.gui != null && mc.gui.toastManager() != null) {
            drainPendingToastHides(mc.gui.toastManager());
        }
        long curEpoch = Mc264CreativeVariants.overrideEpoch();
        if (curEpoch != lastCreativeOverrideEpoch) {
            lastCreativeOverrideEpoch = curEpoch;
            if (mc.gui != null && mc.gui.screen() instanceof net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen cs) {
                CreativeTabPages.rebuildForVariantChange(cs);
            }
        }
        if (!hasAnyVoices && PENDING_STOP.isEmpty()) {
            return;
        }
        SoundManager sm = mc.getSoundManager();
        if (sm == null) {
            return;
        }
        drainPendingStops(sm);
        if (hasAnyVoices) {
            tickVoices(mc.isPaused(), sinkFor(sm));
        }
    }

    /** Stops looping and 3D voices while paused, and prunes stopped/inactive voices. */
    static void tickVoices(boolean paused, VoiceSink sink) {
        if (!hasAnyVoices || sink == null) {
            return;
        }
        ArrayList<ModClientVoice> toStop = null;
        ArrayList<ModClientVoice> toProbe = null;
        synchronized (LOCK) {
            Iterator<Map.Entry<Integer, HashMap<Long, ModClientVoice>>> sit = BY_SLOT.entrySet().iterator();
            while (sit.hasNext()) {
                HashMap<Long, ModClientVoice> map = sit.next().getValue();
                Iterator<Map.Entry<Long, ModClientVoice>> vit = map.entrySet().iterator();
                while (vit.hasNext()) {
                    ModClientVoice v = vit.next().getValue();
                    if (v.isStopped() || !sink.isActive(v)) {
                        v.modPaused = false;
                        vit.remove();
                    } else if (paused && (v.isLooping || !v.isUi2d)) {
                        v.modPaused = false;
                        vit.remove();
                        if (toStop == null) {
                            toStop = new ArrayList<>();
                        }
                        toStop.add(v);
                    } else if (!v.sawPlaying || (v.modPaused && !v.pauseApplied)) {
                        if (toProbe == null) {
                            toProbe = new ArrayList<>();
                        }
                        toProbe.add(v);
                    }
                }
                if (map.isEmpty()) {
                    sit.remove();
                }
            }
            hasAnyVoices = !BY_SLOT.isEmpty();
            recomputeModPausedLocked();
        }
        if (toProbe != null) {
            for (ModClientVoice v : toProbe) {
                sink.probe(v);
            }
        }
        if (toStop != null) {
            for (ModClientVoice v : toStop) {
                v.requestStop();
                sink.stop(v);
            }
        }
    }

    private static List<ModClientVoice> removeAllForSlot(int modSlot) {
        synchronized (LOCK) {
            HashMap<Long, ModClientVoice> map = BY_SLOT.remove(Integer.valueOf(modSlot));
            hasAnyVoices = !BY_SLOT.isEmpty();
            recomputeModPausedLocked();
            if (map == null || map.isEmpty()) {
                return List.of();
            }
            return new ArrayList<>(map.values());
        }
    }

    private static void drainPendingStops(SoundManager sm) {
        ModClientVoice v;
        while ((v = PENDING_STOP.poll()) != null) {
            v.requestStop();
            sm.stop(v);
        }
    }

    private static void stopOrQueue(List<ModClientVoice> voices) {
        if (voices.isEmpty()) {
            return;
        }
        for (ModClientVoice v : voices) {
            v.requestStop();
        }
        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (Throwable ignored) {
            // Unit-test JVM without an initialized Minecraft singleton.
        }
        if (mc != null && mc.isSameThread() && mc.getSoundManager() != null) {
            SoundManager sm = mc.getSoundManager();
            for (ModClientVoice v : voices) {
                sm.stop(v);
            }
        } else {
            PENDING_STOP.addAll(voices);
        }
    }

    /** Thread-safely stops all voices owned by {@code modSlot}. */
    static void clearSlot(int modSlot) {
        if (!hasAnyVoices) {
            return;
        }
        stopOrQueue(removeAllForSlot(modSlot));
    }

    /** Stops all active client voices across all slots (world swap, disconnect, or shutdown). */
    private static final java.util.concurrent.atomic.AtomicLong LAST_NARRATE_NS = new java.util.concurrent.atomic.AtomicLong(Long.MIN_VALUE);

    static void resetNarrateRateLimit() {
        LAST_NARRATE_NS.set(Long.MIN_VALUE);
    }

    static boolean tryAcquireNarrateSlot(long nowNs) {
        while (true) {
            long prev = LAST_NARRATE_NS.get();
            if (prev != Long.MIN_VALUE && nowNs - prev < ClientMediaCodec.NARRATE_MIN_INTERVAL_NS) {
                return false;
            }
            if (LAST_NARRATE_NS.compareAndSet(prev, nowNs)) {
                return true;
            }
        }
    }

    static boolean isValidNarrateText(byte[] buf, int off, int len) {
        if (buf == null || off < 0 || len <= 0 || len > ClientMediaCodec.NARRATE_MAX_BYTES || off > buf.length - len) {
            return false;
        }
        for (int i = 0; i < len; i++) {
            int b = buf[off + i] & 0xFF;
            if (b < 0x20 || b == 0x7F) return false;
        }
        try {
            java.nio.charset.CharsetDecoder dec = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
            dec.decode(java.nio.ByteBuffer.wrap(buf, off, len));
            return true;
        } catch (java.nio.charset.CharacterCodingException e) {
            return false;
        }
    }

    private static int syncNarrate(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < 5 || inLen > 4 + ClientMediaCodec.NARRATE_MAX_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int intr = in[0] & 0xFF;
        int tlen = (in[2] & 0xFF) | ((in[3] & 0xFF) << 8);
        if (intr > 1 || in[1] != 0 || 4 + tlen != inLen || !isValidNarrateText(in, 4, tlen)) {
            return -1;
        }
        out[0] = 0;
        if (ad.hostRuntime().isHeadless() || Boolean.getBoolean("marrow.headless") || mc == null || !mc.isSameThread()) {
            return 1;
        }
        if (mc.options == null || mc.options.narrator() == null) return 1;
        net.minecraft.client.NarratorStatus status = mc.options.narrator().get();
        if (status == null || !status.shouldNarrateSystem()) return 1;
        net.minecraft.client.GameNarrator narrator = mc.getNarrator();
        if (narrator == null || !narrator.isActive()) return 1;
        if (!tryAcquireNarrateSlot(System.nanoTime())) return 1;
        String msg = new String(in, 4, tlen, java.nio.charset.StandardCharsets.UTF_8);
        if (intr == 1) {
            narrator.saySystemNow(msg);
        } else {
            narrator.saySystemQueued(net.minecraft.network.chat.Component.literal(msg));
        }
        out[0] = 1;
        return 1;
    }

    // ---- Client-only SystemToast dispatch (SYNC_OP_SHOW_TOAST) ----

    /** Per-mod-slot key scoping fresh {@link SystemToast.SystemToastId} tokens. */
    record ToastKey(int ownerSlot, long id) {}

    /** Minimal {@link ToastManager} adapter so LRU, cap, and rate-limit logic stays directly testable. */
    interface ToastSink {
        boolean isPresent(SystemToast.SystemToastId token);

        void addOrUpdate(SystemToast.SystemToastId token, Component title, Component body);

        void forceHide(SystemToast.SystemToastId token);
    }

    private static final Object TOAST_LOCK = new Object();
    private static final LinkedHashMap<ToastKey, SystemToast.SystemToastId> TOAST_IDS =
        new LinkedHashMap<>(32, 0.75f, true);
    private static final long[] TOAST_ADD_NS = new long[ClientMediaCodec.TOAST_MAX_PER_SECOND];
    private static int toastAddHead;
    private static int toastAddCount;
    private static final ConcurrentLinkedQueue<SystemToast.SystemToastId> PENDING_TOAST_HIDE =
        new ConcurrentLinkedQueue<>();

    private static ToastSink toastSinkFor(ToastManager tm) {
        return new ToastSink() {
            @Override
            public boolean isPresent(SystemToast.SystemToastId token) {
                return tm.getToast(SystemToast.class, token) != null;
            }

            @Override
            public void addOrUpdate(SystemToast.SystemToastId token, Component title, Component body) {
                SystemToast.addOrUpdate(tm, token, title, body);
            }

            @Override
            public void forceHide(SystemToast.SystemToastId token) {
                SystemToast.forceHide(tm, token);
            }
        };
    }

    /** Strictly decodes bounded UTF-8 without NUL bytes; returns {@code null} on any violation. */
    static String decodeStrictToastUtf8(byte[] buf, int off, int len, boolean allowEmpty, int maxBytes) {
        if (buf == null || off < 0 || len < 0 || len > maxBytes || off > buf.length - len) {
            return null;
        }
        if (len == 0) {
            return allowEmpty ? "" : null;
        }
        for (int i = 0; i < len; i++) {
            if (buf[off + i] == 0) {
                return null;
            }
        }
        try {
            CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
            return dec.decode(ByteBuffer.wrap(buf, off, len)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    /** Converts a validated toast title or non-empty body string into a {@link Component}. */
    static Component parseToastComponent(
        DynamicOps<JsonElement> ops, String text, boolean json, HostDiagRing diag
    ) {
        if (text == null || text.isEmpty() || text.indexOf('\0') >= 0) {
            return null;
        }
        if (json) {
            return Mc264PlayerOps.parseClientJsonComponent(ops, text, diag);
        }
        return Component.literal(text);
    }

    private static boolean tryAcquireToastAddLocked(long nowNs) {
        int cap = TOAST_ADD_NS.length;
        while (toastAddCount > 0 && nowNs - TOAST_ADD_NS[toastAddHead] >= ClientMediaCodec.TOAST_RATE_WINDOW_NS) {
            toastAddHead = (toastAddHead + 1) % cap;
            toastAddCount--;
        }
        if (toastAddCount >= cap) {
            return false;
        }
        int tail = (toastAddHead + toastAddCount) % cap;
        TOAST_ADD_NS[tail] = nowNs;
        toastAddCount++;
        return true;
    }

    /**
     * Submits a toast for {@code (ownerSlot, id)} under the bounded {@link ClientMediaCodec#TOAST_MAX_IDS}
     * LRU, {@link ClientMediaCodec#TOAST_MAX_QUEUED} active/queued cap, and
     * {@link ClientMediaCodec#TOAST_MAX_PER_SECOND} rolling 1-second rate limit. Updates to an
     * already-present token bypass both the queue cap and the rate limit.
     */
    static boolean submitToast(
        int ownerSlot, long id, Component title, Component body, long nowNs, ToastSink sink
    ) {
        if (ownerSlot < 0 || ownerSlot >= ClientMediaCodec.MAX_MOD_SLOTS || sink == null) {
            return false;
        }
        ToastKey key = new ToastKey(ownerSlot, id);
        final SystemToast.SystemToastId token;
        synchronized (TOAST_LOCK) {
            SystemToast.SystemToastId existing = TOAST_IDS.get(key);
            if (existing != null && sink.isPresent(existing)) {
                token = existing;
            } else {
                int active = 0;
                for (SystemToast.SystemToastId v : TOAST_IDS.values()) {
                    if (sink.isPresent(v)) {
                        active++;
                        if (active >= ClientMediaCodec.TOAST_MAX_QUEUED) {
                            return false;
                        }
                    }
                }
                if (!tryAcquireToastAddLocked(nowNs)) {
                    return false;
                }
                if (existing != null) {
                    token = existing;
                } else {
                    if (TOAST_IDS.size() >= ClientMediaCodec.TOAST_MAX_IDS) {
                        ToastKey evict = null;
                        for (Map.Entry<ToastKey, SystemToast.SystemToastId> e : TOAST_IDS.entrySet()) {
                            if (evict == null) {
                                evict = e.getKey();
                            }
                            if (!sink.isPresent(e.getValue())) {
                                evict = e.getKey();
                                break;
                            }
                        }
                        if (evict != null) {
                            TOAST_IDS.remove(evict);
                        }
                    }
                    // Fresh instance uses Object identity; never collides with vanilla SystemToastId constants.
                    token = new SystemToast.SystemToastId();
                    TOAST_IDS.put(key, token);
                }
            }
        }
        sink.addOrUpdate(token, title, body);
        return true;
    }

    static int syncShowToast(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < ClientMediaCodec.SHOW_TOAST_REQ_HDR_BYTES || inLen > in.length
            || out == null || outCap < 1) {
            return -1;
        }
        int ownerSlot = PlayerOpsCodec.le32(in, 0);
        long id = PlayerOpsCodec.le64(in, 4);
        int flags = PlayerOpsCodec.le32(in, 12);
        int tlen = (in[16] & 0xFF) | ((in[17] & 0xFF) << 8);
        int blen = (in[18] & 0xFF) | ((in[19] & 0xFF) << 8);
        if (ownerSlot < 0 || ownerSlot >= ClientMediaCodec.MAX_MOD_SLOTS
            || (flags & ~ClientMediaCodec.TOAST_FLAGS_MASK) != 0
            || ClientMediaCodec.SHOW_TOAST_REQ_HDR_BYTES + tlen + blen != inLen) {
            return -1;
        }
        out[0] = 0;
        int maxTitle = ClientMediaCodec.toastTitleMaxBytes(flags);
        int maxBody = ClientMediaCodec.toastBodyMaxBytes(flags);
        int tOff = ClientMediaCodec.SHOW_TOAST_REQ_HDR_BYTES;
        String title = decodeStrictToastUtf8(in, tOff, tlen, false, maxTitle);
        String body = decodeStrictToastUtf8(in, tOff + tlen, blen, true, maxBody);
        if (title == null || body == null) {
            return 1;
        }
        if (mc == null || !mc.isSameThread() || mc.font == null || mc.gui == null) {
            return 1;
        }
        ToastManager tm = mc.gui.toastManager();
        if (tm == null) {
            return 1;
        }
        boolean json = (flags & ClientMediaCodec.TOAST_FLAG_JSON) != 0;
        DynamicOps<JsonElement> ops = JsonOps.INSTANCE;
        if (json) {
            if (mc.level != null) {
                ops = mc.level.registryAccess().createSerializationContext(JsonOps.INSTANCE);
            } else if (mc.getConnection() != null) {
                ops = mc.getConnection().registryAccess().createSerializationContext(JsonOps.INSTANCE);
            }
        }
        HostDiagRing diag = (ad != null && ad.hostRuntime() != null) ? ad.hostRuntime().diagnostics() : null;
        Component titleComp = parseToastComponent(ops, title, json, diag);
        if (titleComp == null) {
            return 1;
        }
        Component bodyComp = null;
        if (!body.isEmpty()) {
            bodyComp = parseToastComponent(ops, body, json, diag);
            if (bodyComp == null) {
                return 1;
            }
        }
        if (submitToast(ownerSlot, id, titleComp, bodyComp, System.nanoTime(), toastSinkFor(tm))) {
            out[0] = 1;
        }
        return 1;
    }

    private static void drainPendingToastHides(ToastManager tm) {
        SystemToast.SystemToastId token;
        while ((token = PENDING_TOAST_HIDE.poll()) != null) {
            SystemToast.forceHide(tm, token);
        }
    }

    private static void hideOrQueueToasts(List<SystemToast.SystemToastId> tokens, boolean clearIfNoMc) {
        if (tokens.isEmpty() && !clearIfNoMc) {
            return;
        }
        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (Throwable ignored) {
            // Unit-test JVM without Minecraft.
        }
        if (mc == null) {
            if (clearIfNoMc) {
                PENDING_TOAST_HIDE.clear();
            }
            return;
        }
        if (mc.isSameThread() && mc.gui != null && mc.gui.toastManager() != null) {
            ToastManager tm = mc.gui.toastManager();
            drainPendingToastHides(tm);
            for (SystemToast.SystemToastId token : tokens) {
                SystemToast.forceHide(tm, token);
            }
        } else if (!tokens.isEmpty()) {
            PENDING_TOAST_HIDE.addAll(tokens);
        }
    }

    /** Thread-safely removes and hides all tracked {@code SystemToastId} tokens owned by {@code modSlot}. */
    static void clearToastsForSlot(int modSlot) {
        ArrayList<SystemToast.SystemToastId> removed = new ArrayList<>();
        synchronized (TOAST_LOCK) {
            if (TOAST_IDS.isEmpty()) {
                return;
            }
            Iterator<Map.Entry<ToastKey, SystemToast.SystemToastId>> it = TOAST_IDS.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<ToastKey, SystemToast.SystemToastId> e = it.next();
                if (e.getKey().ownerSlot() == modSlot) {
                    removed.add(e.getValue());
                    it.remove();
                }
            }
        }
        hideOrQueueToasts(removed, false);
    }

    /** Clears all tracked mod toast tokens and resets the new-toast rate-limit window. */
    static void resetToasts() {
        ArrayList<SystemToast.SystemToastId> removed;
        synchronized (TOAST_LOCK) {
            removed = new ArrayList<>(TOAST_IDS.values());
            TOAST_IDS.clear();
            Arrays.fill(TOAST_ADD_NS, 0L);
            toastAddHead = 0;
            toastAddCount = 0;
        }
        hideOrQueueToasts(removed, true);
    }

    /** Returns the number of tracked {@code (ownerSlot, id)} toast tokens (for tests). */
    static int trackedToastIdCount() {
        synchronized (TOAST_LOCK) {
            return TOAST_IDS.size();
        }
    }

    /** Returns the tracked {@code SystemToastId} for {@code (ownerSlot, id)} without refreshing LRU order (for tests). */
    static SystemToast.SystemToastId peekToastId(int ownerSlot, long id) {
        synchronized (TOAST_LOCK) {
            for (Map.Entry<ToastKey, SystemToast.SystemToastId> e : TOAST_IDS.entrySet()) {
                if (e.getKey().ownerSlot() == ownerSlot && e.getKey().id() == id) {
                    return e.getValue();
                }
            }
            return null;
        }
    }

    static void reset() {
        resetMovementHeld();
        resetUseBlock();
        resetDigBlockGate();
        resetMusicHolds();
        clearJukeboxSongs();
        Mc264WorldOps.clearAllKeepBreakProgress();
        resetNarrateRateLimit();
        resetToasts();
        Mc264FrameReadback.reset();
        Mc264HeldCanvas.reset();
        Mc264ItemDisplay.resetPotionColors();
        Mc264ClientBlockCollider.reset();
        ArrayList<ModClientVoice> all = new ArrayList<>();
        synchronized (LOCK) {
            for (HashMap<Long, ModClientVoice> map : BY_SLOT.values()) {
                all.addAll(map.values());
            }
            BY_SLOT.clear();
            hasAnyVoices = false;
            hasModPausedVoices = false;
        }
        stopOrQueue(all);
        Minecraft mc = null;
        try {
            mc = Minecraft.getInstance();
        } catch (Throwable ignored) {
            // Unit-test JVM without Minecraft.
        }
        if (mc != null && mc.isSameThread() && mc.getSoundManager() != null) {
            drainPendingStops(mc.getSoundManager());
        } else if (mc == null) {
            PENDING_STOP.clear();
        }
    }

    /** Returns the number of tracked voices for {@code modSlot} (for tests). */
    static int activeCountForSlot(int modSlot) {
        synchronized (LOCK) {
            HashMap<Long, ModClientVoice> map = BY_SLOT.get(Integer.valueOf(modSlot));
            return map != null ? map.size() : 0;
        }
    }

    // ---- Ui.sound_watch / .ClientSound (SYNC_OP_SOUND_WATCH = 617, EXT_HOOK_ID_CLIENT_SOUND = 26) ----

    private record SoundWatchEntry(long[] hashes, boolean remote) {}

    private static final int SOUND_ID_SCRATCH_MAX = 4096;
    private static final Object WATCH_LOCK = new Object();
    private static final HashMap<Integer, SoundWatchEntry> WATCH_BY_SLOT = new HashMap<>();
    private static final LongOpenHashSet EMPTY_WATCH_SET = new LongOpenHashSet(0);
    /** Immutable-after-publish union of all slots' watched sound-ID hashes. */
    private static volatile LongOpenHashSet watchedSoundHashes = EMPTY_WATCH_SET;
    /** Single volatile gate checked at the head of {@link #shouldCancelClientSound}. */
    private static volatile boolean hasWatchedSounds;
    /** Client-thread-only ASCII scratch buffer for zero-allocation {@link Identifier} XXH64 hashing. */
    private static byte[] soundIdScratch = new byte[256];
    /** Client-thread-only depth counter while inside server sound-packet {@code playSeededSound}. */
    private static int serverSoundDepth;
    /** Client-thread-only re-entrancy depth while dispatching {@code .ClientSound}. */
    private static int clientSoundDispatchDepth;
    /** Client-thread-only suppression depth while playing a mod-initiated client sound. */
    private static int modSoundPlayDepth;

    /** Marks the start of a mod-initiated client sound play so {@code .ClientSound} does not self-loop. */
    static void enterModSoundPlay() {
        modSoundPlayDepth++;
    }

    /** Marks the end of a mod-initiated client sound play. */
    static void exitModSoundPlay() {
        if (modSoundPlayDepth > 0) {
            modSoundPlayDepth--;
        }
    }

    /**
     * Redirect target for {@code ClientLevel.playSeededSound} (positioned) inside
     * {@code ClientPacketListener.handleSoundEvent}, after {@code ensureRunningOnSameThread}.
     */
    public static void playServerSeededSound(
        ClientLevel level,
        Entity except,
        double x,
        double y,
        double z,
        Holder<SoundEvent> sound,
        SoundSource source,
        float volume,
        float pitch,
        long seed
    ) {
        if (level == null) {
            return;
        }
        serverSoundDepth++;
        try {
            level.playSeededSound(except, x, y, z, sound, source, volume, pitch, seed);
        } finally {
            serverSoundDepth--;
        }
    }

    /**
     * Redirect target for {@code ClientLevel.playSeededSound} (entity-bound) inside
     * {@code ClientPacketListener.handleSoundEntityEvent}, after {@code ensureRunningOnSameThread}.
     */
    public static void playServerSeededEntitySound(
        ClientLevel level,
        Entity except,
        Entity target,
        Holder<SoundEvent> sound,
        SoundSource source,
        float volume,
        float pitch,
        long seed
    ) {
        if (level == null) {
            return;
        }
        serverSoundDepth++;
        try {
            level.playSeededSound(except, target, sound, source, volume, pitch, seed);
        } finally {
            serverSoundDepth--;
        }
    }

    /**
     * Computes {@code xxh64("ns:path", 0)} on the client thread without allocating for standard
     * ASCII {@link Identifier} values.
     */
    static long hashIdentifierClientThread(Identifier id) {
        if (id == null) {
            return 0L;
        }
        String ns = id.getNamespace();
        String path = id.getPath();
        int nsLen = ns.length();
        int pLen = path.length();
        int total = nsLen + 1 + pLen;
        if (total > SOUND_ID_SCRATCH_MAX) {
            return Xxh64.hash(id.toString());
        }
        byte[] buf = soundIdScratch;
        if (total > buf.length) {
            int nextCap = buf.length;
            while (nextCap < total) {
                nextCap <<= 1;
            }
            buf = new byte[Math.min(nextCap, SOUND_ID_SCRATCH_MAX)];
            soundIdScratch = buf;
        }
        for (int i = 0; i < nsLen; i++) {
            char c = ns.charAt(i);
            if (c > 0x7F) {
                return Xxh64.hash(id.toString());
            }
            buf[i] = (byte) c;
        }
        buf[nsLen] = (byte) ':';
        for (int i = 0; i < pLen; i++) {
            char c = path.charAt(i);
            if (c > 0x7F) {
                return Xxh64.hash(id.toString());
            }
            buf[nsLen + 1 + i] = (byte) c;
        }
        return Xxh64.hash(buf, 0, total, 0L);
    }

    /**
     * Hook invoked from {@code SoundEngine.play(SoundInstance)} immediately after
     * {@code resolveAndSelectSound} succeeded and {@code getVolume()} returned {@code resolvedVolume},
     * before {@code notifyListeners} (subtitles) or channel playback.
     * Returns {@code true} to cancel playback with {@code SoundEngine.PlayResult.NOT_STARTED}.
     */
    public static boolean shouldCancelClientSound(SoundInstance instance, float resolvedVolume) {
        if (!hasWatchedSounds || instance == null) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return false;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || rt.isDedicatedServer()
            || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_CLIENT_SOUND)) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || !mc.isSameThread()) {
            return false;
        }
        return evaluateClientSound(rt, instance, resolvedVolume);
    }

    /**
     * Evaluates {@code .ClientSound} on the client thread for an already-resolved
     * {@link SoundInstance} without requiring a live {@link Minecraft} singleton.
     */
    static boolean evaluateClientSound(HostCoreRuntime rt, SoundInstance instance, float resolvedVolume) {
        if (!hasWatchedSounds || rt == null || instance == null || rt.isDedicatedServer()
            || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_CLIENT_SOUND)
            || clientSoundDispatchDepth > 0 || modSoundPlayDepth > 0
            || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return false;
        }
        LongOpenHashSet watched = watchedSoundHashes;
        if (watched.isEmpty()) {
            return false;
        }
        Identifier id = instance.getIdentifier();
        if (id == null) {
            return false;
        }
        long soundHash = hashIdentifierClientThread(id);
        if (soundHash == 0L || !watched.contains(soundHash)) {
            return false;
        }
        SoundSource source = instance.getSource();
        if (source == null) {
            return false;
        }
        int category = source.ordinal();
        if (category < 0 || category >= HudPhaseCodec.SOUND_SOURCE_COUNT) {
            return false;
        }
        double x = instance.getX();
        double y = instance.getY();
        double z = instance.getZ();
        float pitch = instance.getPitch();
        int flags = (serverSoundDepth > 0 ? HostCoreRuntime.CLIENT_SOUND_FLAG_FROM_SERVER : 0)
            | (instance.isRelative() ? HostCoreRuntime.CLIENT_SOUND_FLAG_RELATIVE : 0);
        clientSoundDispatchDepth++;
        try {
            int out = rt.dispatchClientSound(soundHash, x, y, z, resolvedVolume, pitch, category, flags);
            return (out & HostAbi.OUT_CANCEL_EVENT) != 0;
        } finally {
            clientSoundDispatchDepth--;
        }
    }

    private static int syncSoundWatch(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        return applySyncSoundWatch(in, inLen, out, outCap, mc != null && mc.isSameThread());
    }

    /** Parses and applies a {@link ClientMediaCodec#SYNC_OP_SOUND_WATCH} request. */
    static int applySyncSoundWatch(byte[] in, int inLen, byte[] out, int outCap, boolean onClientThread) {
        final int hdr = ClientMediaCodec.SOUND_WATCH_REQ_HDR_BYTES;
        if (in == null || out == null || inLen < hdr || in.length < inLen
            || outCap < 1 || out.length < 1) {
            return -1;
        }
        int ownerSlot = PlayerOpsCodec.le32(in, 0);
        int flags = in[4] & 0xFF;
        int pad = in[5] & 0xFF;
        int count = (in[6] & 0xFF) | ((in[7] & 0xFF) << 8);
        if (ownerSlot < 0 || ownerSlot >= ClientMediaCodec.MAX_MOD_SLOTS
            || (flags & ~ClientMediaCodec.SOUND_WATCH_FLAG_REMOTE) != 0
            || pad != 0
            || count > ClientMediaCodec.SOUND_WATCH_MAX_PER_SLOT
            || inLen != hdr + count * 8) {
            return -1;
        }
        long[] raw = count == 0 ? new long[0] : new long[count];
        for (int i = 0; i < count; i++) {
            long h = PlayerOpsCodec.le64(in, hdr + i * 8);
            if (h == 0L) {
                return -1;
            }
            raw[i] = h;
        }
        if (!onClientThread) {
            out[0] = 0;
            return 1;
        }
        boolean remote = (flags & ClientMediaCodec.SOUND_WATCH_FLAG_REMOTE) != 0;
        out[0] = setSoundWatchForSlot(ownerSlot, raw, remote) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /**
     * Atomically replaces {@code ownerSlot}'s watched sound-ID hash set, deduplicating and
     * enforcing {@link ClientMediaCodec#SOUND_WATCH_MAX_PER_SLOT} and
     * {@link ClientMediaCodec#SOUND_WATCH_MAX_TOTAL}.
     */
    static boolean setSoundWatchForSlot(int ownerSlot, long[] rawHashes, boolean remote) {
        if (ownerSlot < 0 || ownerSlot >= ClientMediaCodec.MAX_MOD_SLOTS
            || rawHashes == null || rawHashes.length > ClientMediaCodec.SOUND_WATCH_MAX_PER_SLOT) {
            return false;
        }
        if (rawHashes.length == 0) {
            clearSoundWatchForSlot(ownerSlot);
            return true;
        }
        long[] copy = Arrays.copyOf(rawHashes, rawHashes.length);
        for (long h : copy) {
            if (h == 0L) {
                return false;
            }
        }
        Arrays.sort(copy);
        int uniq = 1;
        for (int i = 1; i < copy.length; i++) {
            if (copy[i] != copy[uniq - 1]) {
                copy[uniq++] = copy[i];
            }
        }
        long[] dedup = uniq == copy.length ? copy : Arrays.copyOf(copy, uniq);
        Integer key = Integer.valueOf(ownerSlot);
        synchronized (WATCH_LOCK) {
            LongOpenHashSet next = new LongOpenHashSet(Math.min(
                ClientMediaCodec.SOUND_WATCH_MAX_TOTAL,
                watchedSoundHashes.size() + dedup.length
            ));
            for (Map.Entry<Integer, SoundWatchEntry> e : WATCH_BY_SLOT.entrySet()) {
                if (!e.getKey().equals(key)) {
                    for (long h : e.getValue().hashes()) {
                        next.add(h);
                    }
                }
            }
            for (long h : dedup) {
                next.add(h);
                if (next.size() > ClientMediaCodec.SOUND_WATCH_MAX_TOTAL) {
                    return false;
                }
            }
            WATCH_BY_SLOT.put(key, new SoundWatchEntry(dedup, remote));
            watchedSoundHashes = next;
            hasWatchedSounds = !next.isEmpty();
            return true;
        }
    }

    private static void rebuildWatchedUnionLocked() {
        if (WATCH_BY_SLOT.isEmpty()) {
            watchedSoundHashes = EMPTY_WATCH_SET;
            hasWatchedSounds = false;
            return;
        }
        LongOpenHashSet next = new LongOpenHashSet();
        for (SoundWatchEntry e : WATCH_BY_SLOT.values()) {
            for (long h : e.hashes()) {
                next.add(h);
            }
        }
        watchedSoundHashes = next.isEmpty() ? EMPTY_WATCH_SET : next;
        hasWatchedSounds = !next.isEmpty();
    }

    /** Thread-safely clears {@code slot}'s watched sound-ID hashes (disable/quarantine/unload). */
    static void clearSoundWatchForSlot(int slot) {
        synchronized (WATCH_LOCK) {
            if (WATCH_BY_SLOT.remove(Integer.valueOf(slot)) != null) {
                rebuildWatchedUnionLocked();
            }
        }
    }

    /** Thread-safely clears watched sound-ID hashes owned by remote server-pushed mods (disconnect/pack restore). */
    static void clearRemoteSoundWatches() {
        synchronized (WATCH_LOCK) {
            if (WATCH_BY_SLOT.entrySet().removeIf(e -> e.getValue().remote())) {
                rebuildWatchedUnionLocked();
            }
        }
    }

    /** Thread-safely clears all watched sound-ID hashes (client close / {@code uninstall()}). */
    static void clearAllSoundWatches() {
        synchronized (WATCH_LOCK) {
            WATCH_BY_SLOT.clear();
            watchedSoundHashes = EMPTY_WATCH_SET;
            hasWatchedSounds = false;
        }
    }

    /** Returns {@code true} when at least one sound-ID hash is watched (for tests). */
    static boolean hasWatchedSounds() {
        return hasWatchedSounds;
    }

    /** Returns the current distinct watched sound-ID hash count across all slots (for tests). */
    static int watchedSoundCount() {
        return watchedSoundHashes.size();
    }

    /** Returns {@code true} when {@code soundHash} is in the published union set (for tests). */
    static boolean isSoundWatched(long soundHash) {
        return hasWatchedSounds && watchedSoundHashes.contains(soundHash);
    }

    /** Returns the current client-thread server-sound nesting depth (for tests). */
    static int serverSoundDepth() {
        return serverSoundDepth;
    }

    /** Returns the number of deferred off-thread stop entries (for tests). */
    static int pendingStopCount() {
        return PENDING_STOP.size();
    }
}
