package com.marrow.mc264;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

/**
 * Zero-reflection accessor woven onto {@code net.minecraft.world.level.BaseSpawner} by
 * {@link com.marrow.hostcore.Mc264Hooks} to invoke its {@code private void delay(Level, BlockPos)}.
 */
public interface BaseSpawnerAccess {
    /** Invokes {@code BaseSpawner.delay(level, pos)} to reset the spawner's countdown. */
    void marrow$delay(Level level, BlockPos pos);
}
