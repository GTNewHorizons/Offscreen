package com.sbancuz.offscreen.scope.container.routing;

import java.util.function.Consumer;

import javax.annotation.Nullable;

import net.minecraft.client.gui.GuiScreen;

import com.sbancuz.offscreen.scope.container.ContainerAdapter.PayloadEffect;
import com.sbancuz.offscreen.scope.container.ScreenView;
import com.sbancuz.offscreen.scope.container.ServerContainerMultiplexer;

/**
 * Routes code outside every other scope, such as world, tick, and event code. The main window's GUI runs in a
 * {@link ViewScope}.
 */
public final class MainWindowScope extends RoutingScope {

    public MainWindowScope(final ServerContainerMultiplexer multiplexer) {
        super(multiplexer);
    }

    @Override
    public boolean actsForActiveView() {
        return multiplexer.mainWindow.isActiveView();
    }

    /** Mods click without a screen, such as to refill the hotbar. */
    @Override
    public boolean mayClick() {
        return true;
    }

    @Override
    public boolean blocksOutbound() {
        return false;
    }

    @Override
    public PayloadEffect effectOfUnknownPayload() {
        return PayloadEffect.NEUTRAL;
    }

    @Override
    public void displayScreen(@Nullable final GuiScreen s, final Consumer<GuiScreen> vanilla) {
        multiplexer.mainWindow.onDisplayRequested(s, vanilla);
    }

    @Override
    public void closeScreen(final boolean packet) {
        multiplexer.mainWindow.onCloseRequested(packet);
    }

    @Override
    public void runAfterScope(final Runnable r) {
        r.run();
    }

    @Override
    public void requestReconcile() {
        multiplexer.reconcileWithServer();
    }

    @Override
    public ScreenView view() {
        return multiplexer.mainWindow;
    }
}
