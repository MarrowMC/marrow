package com.marrow.hostcore;

import java.util.List;
import java.util.UUID;

/**
 * Zero-reflection bridge interface implemented on Minecraft {@code 26.4.1}
 * {@code net.minecraft.client.gui.components.PlayerTabOverlay} by {@link Mc264Hooks} via
 * {@code java.lang.classfile}.
 */
public interface PlayerTabAccess {
    /**
     * Invokes {@code PlayerTabOverlay.getPlayerInfos()} ({@code List<PlayerInfo>}): the listed players in
     * vanilla display order, capped at 80 entries. Requires a non-null local player.
     */
    List<?> marrow$playerInfos();

    /**
     * Returns {@code ((PlayerInfo) playerInfo).getProfile().id()} without reflection or an
     * {@code authlib} compile dependency, or {@code null} when {@code playerInfo} is not a
     * {@code PlayerInfo} or has a {@code null} profile.
     */
    UUID marrow$playerInfoUuid(Object playerInfo);
}
