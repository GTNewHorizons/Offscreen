package com.sbancuz.offscreen.window;

import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;

import com.sbancuz.offscreen.api.HostUI;
import com.sbancuz.offscreen.scope.ButtonState;

import lombok.Getter;

public final class HostedScreen<T extends HostUI> {

    private static GuiScreen bgSuppressed;

    public static boolean isSuppressingBgFor(final GuiScreen screen) {
        return screen == bgSuppressed;
    }

    private final T screen;
    private final Minecraft mc;
    public List<ButtonState> buttonStates = List.of();

    private int width = -1;
    private int height = -1;
    private boolean resizeRequested = false;
    @Getter
    private boolean isReplacedOnInit;

    public HostedScreen(T screen) {
        this.screen = screen;
        this.mc = Minecraft.getMinecraft();
    }

    public T screen() {
        return screen;
    }

    public GuiScreen getGuiScreen() {
        return screen.getGuiScreen();
    }

    public void resize(final int guiWidth, final int guiHeight) {
        this.width = guiWidth;
        this.height = guiHeight;

        screen.getGuiScreen()
            .setWorldAndResolution(mc, guiWidth, guiHeight);
        isReplacedOnInit = mc.currentScreen != screen.getGuiScreen();
        resizeRequested = isReplacedOnInit;
        screen.onResize(width, height);
    }

    public boolean isDisposed() {
        final boolean isOpened = width >= 0;
        return isOpened && screen.isDisposed();
    }

    public void dispose() {
        screen.dispose();
    }

    public boolean needsResize(final int width, final int height) {
        return resizeRequested || this.width != width || this.height != height;
    }

    public void draw(Minecraft mc, int mouseX, int mouseY, float partialTicks, long now) {
        final GuiScreen enclosing = bgSuppressed;
        bgSuppressed = screen.getGuiScreen();
        try {
            screen.draw(mc, mouseX, mouseY, partialTicks, now);
        } finally {
            bgSuppressed = enclosing;
        }
    }

    public void requestResize() {
        resizeRequested = true;
    }

    public void update() {
        screen.update();
    }

    public void handleInput() {
        screen.handleInput();
    }
}
