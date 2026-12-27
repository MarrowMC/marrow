package com.marrow.mc264;

/**
 * Zero-reflection field-accessor interface woven onto
 * {@code net.minecraft.client.gui.screens.inventory.MerchantScreen} by {@code Mc264Hooks}.
 * Client-only.
 */
public interface MerchantScreenAccess {
    /** Reads private {@code MerchantScreen.selectedOfferIndex}. */
    int marrow$getSelectedOfferIndex();

    /** Writes private {@code MerchantScreen.selectedOfferIndex}. */
    void marrow$setSelectedOfferIndex(int index);

    /** Reads private {@code MerchantScreen.hasSelectedTrade}. */
    boolean marrow$getHasSelectedTrade();

    /** Writes private {@code MerchantScreen.hasSelectedTrade}. */
    void marrow$setHasSelectedTrade(boolean selected);
}
