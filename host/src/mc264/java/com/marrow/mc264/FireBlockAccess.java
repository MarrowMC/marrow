package com.marrow.mc264;

import net.minecraft.world.level.block.state.BlockState;

/**
 * Zero-reflection accessor interface woven onto
 * {@code net.minecraft.world.level.block.FireBlock} by {@code Mc264Hooks} to invoke its
 * private {@code getIgniteOdds(BlockState)} and {@code getBurnOdds(BlockState)} methods,
 * preserving vanilla {@code WATERLOGGED} handling and Marrow's flammability tail filters.
 * Common (safe on dedicated servers).
 */
public interface FireBlockAccess {
    /** Invokes private {@code FireBlock.getIgniteOdds(BlockState)}. */
    int marrow$getIgniteOdds(BlockState state);

    /** Invokes private {@code FireBlock.getBurnOdds(BlockState)}. */
    int marrow$getBurnOdds(BlockState state);
}
