package com.marrow.hostcore;

import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Zero-reflection bridge interface implemented on Minecraft {@code 26.4.1}
 * {@code net.minecraft.client.Minecraft} by {@link Mc264Hooks} via {@code java.lang.classfile}.
 * Exposes only the startup {@code profileFuture} and a local-player-only {@code SkinManager.createLookup}
 * bridge without reflection or an {@code authlib} compile dependency.
 */
public interface LocalSkinAccess {
    /** Returns {@code Minecraft.profileFuture} without blocking on it. */
    CompletableFuture<?> marrow$profileFuture();

    /**
     * Starts vanilla's {@code SkinManager.createLookup(result.profile(), false)} for a completed
     * {@code com.mojang.authlib.services.ProfileResult} whose {@code GameProfile.id()} matches
     * {@code Minecraft.isLocalPlayer(UUID)}. Returns {@code null} otherwise.
     */
    Supplier<?> marrow$createOwnSkinLookup(Object profileResult);
}
