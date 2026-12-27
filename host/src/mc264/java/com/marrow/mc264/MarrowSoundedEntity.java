package com.marrow.mc264;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * Shared interface implemented by all Marrow-owned living entity subclasses so
 * {@code WorldWrite.entity_set_sounds} can store per-entity hurt/death sound overrides directly on
 * the entity (zero map leak on despawn, zero reflection, dedicated-server safe) and persist them
 * through {@link ValueOutput} / {@link ValueInput}.
 */
public interface MarrowSoundedEntity {
    /** NBT key storing the per-entity hurt {@link SoundEvent} identifier when overridden. */
    String KEY_HURT_SOUND = "marrow_hurt_sound";
    /** NBT key storing the per-entity death {@link SoundEvent} identifier when overridden. */
    String KEY_DEATH_SOUND = "marrow_death_sound";

    /** Replaces both per-entity sound overrides ({@code null} reverts that sound to the type/default). */
    void marrowSetSoundOverrides(SoundEvent hurt, SoundEvent death);

    /** Returns the active per-entity hurt sound override, or {@code null} when unset. */
    SoundEvent marrowHurtSoundOverride();

    /** Returns the active per-entity death sound override, or {@code null} when unset. */
    SoundEvent marrowDeathSoundOverride();

    /** Persists non-null per-entity hurt/death sound overrides as registry ID strings. */
    static void writeSounds(ValueOutput out, SoundEvent hurt, SoundEvent death) {
        if (hurt != null) {
            Identifier key = BuiltInRegistries.SOUND_EVENT.getKey(hurt);
            if (key != null) {
                out.putString(KEY_HURT_SOUND, key.toString());
            }
        }
        if (death != null) {
            Identifier key = BuiltInRegistries.SOUND_EVENT.getKey(death);
            if (key != null) {
                out.putString(KEY_DEATH_SOUND, key.toString());
            }
        }
    }

    /** Reads one persisted per-entity {@link SoundEvent} override, or {@code null} when absent/unknown. */
    static SoundEvent readSound(ValueInput in, String key) {
        String raw = in.getStringOr(key, "");
        if (raw.isEmpty()) {
            return null;
        }
        Identifier id = Identifier.tryParse(raw);
        if (id == null || !BuiltInRegistries.SOUND_EVENT.containsKey(id)) {
            return null;
        }
        return BuiltInRegistries.SOUND_EVENT.getValue(id);
    }
}
