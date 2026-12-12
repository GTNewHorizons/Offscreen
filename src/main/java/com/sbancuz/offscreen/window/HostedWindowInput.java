package com.sbancuz.offscreen.window;

import com.sbancuz.offscreen.scope.Scope;
import com.sbancuz.offscreen.window.legacyinput.LegacyWindowInput;

/**
 * The lwjgl input of a hosted window, live while the scope is entered. From the release with {@code WindowInput} on,
 * lwjgl3ify records the input of each SDL window. An older lwjgl3ify records only the main window, so
 * {@link LegacyWindowInput} records the SDL events of the hosted window.
 */
public interface HostedWindowInput extends Scope {

    static HostedWindowInput create() {
        return new LegacyWindowInput();
    }

    void register(long sdlWindow);

    /** Call before {@code SDL_DestroyWindow}. */
    void unregister();

    boolean isFocused();

    /** Returns whether the user asked to close the window since the last call. */
    boolean isCloseRequested();

    void pollEvents();

    /** Sends the key and text events of the window to the keyboard listeners. Call inside the scope. */
    void deliverEvents();
}
