package com.sbancuz.offscreen.api;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraftforge.client.event.GuiScreenEvent.DrawScreenEvent;
import net.minecraftforge.common.MinecraftForge;

/** A hosted window calls {@link HostUI} to draw, update, and resize a screen. The window closes a disposed screen. */
public interface HostUI {

    default void update() {}

    void dispose();

    default boolean isDisposed() {
        return false;
    }

    default void onResize(final int width, final int height) {}

    GuiScreen getGuiScreen();

    /** Posts Forge's draw events before and after the draw. Mods can draw a tooltip in {@link DrawScreenEvent.Post}. */
    default void draw(Minecraft mc, int mouseX, int mouseY, float partialTicks, long now) {
        final GuiScreen screen = getGuiScreen();
        final DrawScreenEvent before = new DrawScreenEvent.Pre(screen, mouseX, mouseY, partialTicks);
        if (!MinecraftForge.EVENT_BUS.post(before)) screen.drawScreen(mouseX, mouseY, partialTicks);
        MinecraftForge.EVENT_BUS.post(new DrawScreenEvent.Post(screen, mouseX, mouseY, partialTicks));
    }

    /**
     * Handles the window's pending input. It runs inside the window's scopes, where lwjgl's {@code Mouse} and
     * {@code Keyboard} hold the hosted window's events, so the screen's own {@code handleInput()} handles them exactly
     * as in the main window, along with the hooks mods patch into it.
     */
    default void handleInput() {
        if (getGuiScreen().width <= 0) return;
        getGuiScreen().handleInput();
    }
}
