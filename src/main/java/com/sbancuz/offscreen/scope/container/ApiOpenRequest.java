package com.sbancuz.offscreen.scope.container;

import java.util.function.Supplier;

import net.minecraft.client.gui.GuiScreen;

import com.sbancuz.offscreen.window.Window;

/**
 * Shows what the server opens for an API request in the requested window. The window is created when the first GUI
 * opens.
 */
public final class ApiOpenRequest implements ArrivalTarget {

    private final ServerContainerMultiplexer multiplexer;
    private Supplier<Window> window;

    public ApiOpenRequest(final ServerContainerMultiplexer multiplexer, final Supplier<Window> window) {
        this.multiplexer = multiplexer;
        this.window = window;
    }

    @Override
    public boolean canPlace() {
        return true;
    }

    /** On top of what the window shows, or in the main window if the window could not open. */
    @Override
    public Runnable place(final GuiScreen s) {
        final Window w = window.get();
        window = () -> w;
        if (!w.isOpen()) return multiplexer.mainWindow.place(s);
        w.stack()
            .pushNow(s);
        return ServerProbes.NOTHING;
    }
}
