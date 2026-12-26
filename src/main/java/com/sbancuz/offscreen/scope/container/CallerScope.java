package com.sbancuz.offscreen.scope.container;

import com.sbancuz.offscreen.scope.Scope;
import com.sbancuz.offscreen.window.ScreenPlace;

public final class CallerScope implements Scope {

    private final ServerContainerMultiplexer multiplexer;
    public final Caller caller;
    /** Where the screen of a {@link Caller#GUI} is, and the main window for any other caller. */
    public final ScreenPlace place;
    private final boolean wasLiveAtStart;
    private CallerScope enclosing;

    public boolean mayOpenGui;
    public boolean closedWithoutPacket;

    public CallerScope(final ServerContainerMultiplexer multiplexer, final Caller caller, final ScreenPlace place) {
        this.multiplexer = multiplexer;
        this.caller = caller;
        this.place = place;
        this.wasLiveAtStart = caller == Caller.GUI && place.isLive();
    }

    @Override
    public void enter() {
        enclosing = multiplexer.swapCallerScope(this);
    }

    @Override
    public void restore() {
        multiplexer.swapCallerScope(enclosing);
    }

    public boolean isLive() {
        // a GUI such as Baubles replaces its screen before the packet, so the state at the start of the scope counts
        return wasLiveAtStart || (caller == Caller.GAME && place.isLive());
    }

    public CallerScope screenScope() {
        if (caller == Caller.MULTIPLEXER || caller == Caller.CLOSE_LOGIC) return enclosing.screenScope();
        return this;
    }

    public CallerScope packetScope() {
        if (caller == Caller.MAIN_SCREEN_CHANGE) return enclosing.packetScope();
        return this;
    }
}
