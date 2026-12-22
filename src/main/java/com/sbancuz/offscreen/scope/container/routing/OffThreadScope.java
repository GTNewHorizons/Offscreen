package com.sbancuz.offscreen.scope.container.routing;

import java.util.function.Consumer;

import javax.annotation.Nullable;

import net.minecraft.client.gui.GuiScreen;

import com.sbancuz.offscreen.scope.container.ContainerAdapter.PayloadEffect;
import com.sbancuz.offscreen.scope.container.ScreenView;
import com.sbancuz.offscreen.scope.container.ServerContainerMultiplexer;

/** Any thread but the main one: no view, no routing. */
public final class OffThreadScope extends RoutingScope {

    public OffThreadScope(final ServerContainerMultiplexer multiplexer) {
        super(multiplexer);
    }

    @Override
    public boolean actsForActiveView() {
        return false;
    }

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
        vanilla.accept(s);
    }

    @Override
    public void closeScreen(final boolean packet) {}

    @Override
    public void runAfterScope(final Runnable r) {
        r.run();
    }

    @Override
    public void requestReconcile() {}

    @Override
    public ScreenView view() {
        return multiplexer.mainWindow;
    }
}
