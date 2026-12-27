package com.marrow.mc264;

import net.minecraft.server.level.ServerPlayer;

/**
 * Zero-reflection accessor interface woven onto
 * {@code net.minecraft.server.players.PlayerList} by {@code Mc264Hooks} to invoke its
 * protected {@code save(ServerPlayer)} method. Common (safe on dedicated servers).
 */
public interface PlayerListAccess {
    /** Invokes protected {@code PlayerList.save(ServerPlayer)} (virtual dispatch to subclasses). */
    void marrow$save(ServerPlayer player);
}
