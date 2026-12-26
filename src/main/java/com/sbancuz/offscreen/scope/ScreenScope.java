package com.sbancuz.offscreen.scope;

import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.inventory.Container;

import com.sbancuz.offscreen.window.MainWindow;

public final class ScreenScope implements Scope {

    private record Globals(@Nullable GuiScreen screen, @Nullable Container openContainer, int displayWidth,
        int displayHeight) {}

    private final Minecraft mc = Minecraft.getMinecraft();
    private final EntityClientPlayerMP player = mc.thePlayer;
    private final MainWindow mainWindow;
    private final Globals inside;
    private Globals outside;
    public @Nullable GuiScreen screenAtEnd;

    public ScreenScope(final MainWindow mainWindow, @Nullable final GuiScreen screen, final Container openContainer,
        final int pixelWidth, final int pixelHeight) {
        this.mainWindow = mainWindow;
        this.inside = new Globals(screen, openContainer, pixelWidth, pixelHeight);
    }

    public ScreenScope(final MainWindow mainWindow, @Nullable final GuiScreen screen, final Container openContainer) {
        this.mainWindow = mainWindow;
        this.inside = new Globals(screen, openContainer, mc.displayWidth, mc.displayHeight);
    }

    @Override
    public void enter() {
        outside = capture();
        screenAtEnd = inside.screen;
        if (mainWindow.borrower == null) mainWindow.borrower = this;
        apply(inside);
    }

    @Override
    public void restore() {
        screenAtEnd = mc.currentScreen;
        apply(outside);
        if (mainWindow.borrower != this) return;
        mainWindow.borrower = null;
        mainWindow.syncOpenContainer();
    }

    public @Nullable GuiScreen mainScreen() {
        // `borrower` is the outermost scope, so the replaced globals are the main window's
        return outside.screen;
    }

    public void lendBack(final Runnable change) {
        final Globals borrowed = capture();
        apply(outside);
        mainWindow.borrower = null;
        try {
            change.run();
        } finally {
            outside = capture();
            mainWindow.borrower = this;
            apply(borrowed);
        }
    }

    private Globals capture() {
        final Container openContainer = player == null ? null : player.openContainer;
        return new Globals(mc.currentScreen, openContainer, mc.displayWidth, mc.displayHeight);
    }

    private void apply(final Globals globals) {
        mc.currentScreen = globals.screen;
        mc.displayWidth = globals.displayWidth;
        mc.displayHeight = globals.displayHeight;
        if (player != null) player.openContainer = globals.openContainer;
    }
}
