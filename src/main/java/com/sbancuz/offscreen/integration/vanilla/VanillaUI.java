package com.sbancuz.offscreen.integration.vanilla;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;

import com.sbancuz.offscreen.api.HostUI;
import com.sbancuz.offscreen.compat.ModCompat;
import com.sbancuz.offscreen.mixins.early.GuiContainerAccessor;
import com.sbancuz.offscreen.scope.MuiScope;
import com.sbancuz.offscreen.scope.Scope;

/** Hosts any {@link GuiScreen}; input goes through the screen's own {@code handleInput()}. */
public class VanillaUI implements HostUI {

    private final GuiScreen screen;
    /** The overlays of ModularUI2 belong to the main window. */
    private final Scope withoutOverlays;

    public VanillaUI(GuiScreen screen) {
        this.screen = screen;
        withoutOverlays = ModCompat.MODULAR_UI2.isLoaded() ? new MuiScope(null) : Scope.NOP;
    }

    @Override
    public void dispose() {

    }

    @Override
    public void update() {
        if (screen.width <= 0) return;
        screen.updateScreen();
    }

    @Override
    public GuiScreen getGuiScreen() {
        return screen;
    }

    @Override
    public void onResize(final int width, final int height) {
        if (screen instanceof GuiContainer container) {
            final GuiContainerAccessor accessor = (GuiContainerAccessor) container;
            accessor.setGuiTop((height - accessor.getYSize()) / 2);
            accessor.setGuiLeft((width - accessor.getXSize()) / 2);
        }
    }

    @Override
    public void draw(Minecraft mc, final int mouseX, final int mouseY, float partialTicks, long now) {
        withoutOverlays.run(() -> HostUI.super.draw(mc, mouseX, mouseY, partialTicks, now));
    }
}
