package com.sbancuz.offscreen.window.input;

import java.nio.ByteBuffer;
import java.util.Map;

import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLKeyboard;
import org.lwjgl.sdl.SDL_CommonEvent;
import org.lwjgl.sdl.SDL_EventFilter;
import org.lwjgl.sdl.SDL_WindowEvent;
import org.lwjglx.input.Keyboard;

import com.sbancuz.offscreen.window.Window;

import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;

@Lwjgl3Aware
public final class InputRouter {

    private final Map<Integer, Window> windows;
    private boolean isHostedWindowFocused;

    public InputRouter(final Map<Integer, Window> windows) {
        this.windows = windows;
        final SDL_EventFilter filter = SDL_EventFilter.create(this::onSdlEvent);
        SDLEvents.SDL_SetEventFilter(filter, 0L);
    }

    /** {@link Keyboard#isKeyDown} is false in the main window while the player types in a hosted window. */
    public void updateMainKeyStates() {
        boolean isFocused = false;
        for (final Window w : windows.values()) isFocused |= w.isFocused();
        if (isFocused == isHostedWindowFocused) return;
        isHostedWindowFocused = isFocused;
        final ByteBuffer sdlStates = SDLKeyboard.SDL_GetKeyboardState();
        Keyboard.sdlKeyPressedArray = isFocused ? ByteBuffer.allocateDirect(sdlStates.capacity()) : sdlStates;
    }

    private boolean onSdlEvent(final long userdata, final long eventPtr) {
        if (windows.isEmpty()) return true;

        final int type = SDL_CommonEvent.ntype(eventPtr);

        final boolean relevant = (type >= SDLEvents.SDL_EVENT_WINDOW_FIRST && type <= SDLEvents.SDL_EVENT_WINDOW_LAST)
            || type == SDLEvents.SDL_EVENT_KEY_DOWN
            || type == SDLEvents.SDL_EVENT_KEY_UP
            || type == SDLEvents.SDL_EVENT_TEXT_INPUT
            || type == SDLEvents.SDL_EVENT_MOUSE_MOTION
            || type == SDLEvents.SDL_EVENT_MOUSE_BUTTON_DOWN
            || type == SDLEvents.SDL_EVENT_MOUSE_BUTTON_UP
            || type == SDLEvents.SDL_EVENT_MOUSE_WHEEL;
        if (!relevant) return true;

        final int evWindowId = SDL_WindowEvent.nwindowID(eventPtr);
        final Window window = windows.get(evWindowId);
        if (window == null) return true;

        if (type >= SDLEvents.SDL_EVENT_WINDOW_FIRST && type <= SDLEvents.SDL_EVENT_WINDOW_LAST) {
            window.refreshWindowState();
        }
        if (type == SDLEvents.SDL_EVENT_WINDOW_FOCUS_GAINED) {
            window.setFocusState(true);
        } else if (type == SDLEvents.SDL_EVENT_WINDOW_FOCUS_LOST) {
            window.setFocusState(false);
        }

        window.capture(eventPtr);
        return false;
    }
}
