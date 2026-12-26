package com.sbancuz.offscreen.window;

import java.util.function.Consumer;

import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;

import com.sbancuz.offscreen.scope.container.ServerContainer;
import com.sbancuz.offscreen.scope.container.ServerContainerMultiplexer;

/**
 * The main window and each hosted window have a stack of screens. A screen without a server container may cover a
 * container screen. The covered container stays open.
 */
public sealed abstract class ScreenPlace permits MainWindow,HostedStack {

    protected final ServerContainerMultiplexer multiplexer = ServerContainerMultiplexer.INSTANCE;
    protected final Minecraft mc = Minecraft.getMinecraft();

    public final boolean receivesInput() {
        // input for a paused container would act on the open one
        return multiplexer.containerOf(screen()) == null || isLive();
    }

    public abstract @Nullable GuiScreen screen();

    public final boolean isLive() {
        return multiplexer.isIdle() && gatingContainer() == multiplexer.active();
    }

    /** Returns the container of the nearest screen from the top down. */
    public abstract @Nullable ServerContainer gatingContainer();

    public abstract @Nullable GuiScreen screenOf(ServerContainer c);

    public abstract boolean canShow();

    /**
     * Adds a screen from a packet handler on top, and lays out the screen. Returns the current screen, because another
     * mod may have replaced {@code incoming}.
     */
    public abstract GuiScreen show(GuiScreen incoming);

    /**
     * @param opened   the top screen
     * @param reopened the container whose screens {@code opened} replaces, or null for the container screen under
     *                 {@code opened}
     */
    public abstract void replaceContainerWith(GuiScreen opened, @Nullable ServerContainer reopened);

    /**
     * Removes the screens of {@code c} and the screens above them. Doesn't call
     * {@link ServerContainerMultiplexer#onScreenClosed}.
     */
    public abstract void removeScreensOf(ServerContainer c);

    /** @param sendsPacket whether a C0D still has to be sent */
    public abstract void closeTop(boolean sendsPacket);

    public abstract void onDisplayRequested(@Nullable GuiScreen incoming, Consumer<GuiScreen> vanilla);

    public abstract void onCloseRequested(boolean sendsPacket);

    protected final void change(final boolean sendsPacket, final Runnable change) {
        final ServerContainer before = gatingContainer();
        change.run();
        if (before != null && gatingContainer() != before) multiplexer.onScreenClosed(before, sendsPacket);
    }
}
