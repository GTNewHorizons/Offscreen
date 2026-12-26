package com.sbancuz.offscreen.scope.container;

/** The caller of the running code decides which packets are allowed, and where a new screen is shown. */
public enum Caller {
    /** code outside every scope on the main thread, such as world, tick, and event code */
    GAME,
    GUI,
    PACKET_HANDLER,
    MAIN_SCREEN_CHANGE,
    MULTIPLEXER,
    CLOSE_LOGIC,
    OTHER_THREAD
}
