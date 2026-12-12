package com.sbancuz.offscreen.window.legacyinput;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.annotation.Nullable;

import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDL_CommonEvent;
import org.lwjgl.sdl.SDL_EventFilter;
import org.lwjgl.sdl.SDL_WindowEvent;
import org.lwjglx.input.Keyboard;

import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;

/** Takes the SDL events of hosted windows from SDL's queue, so lwjgl3ify doesn't record them into the main window. */
@Lwjgl3Aware
final class InputRouter {

    private static @Nullable InputRouter instance;

    private final Map<Integer, LegacyWindowInput> windows = new ConcurrentHashMap<>();

    private ByteBuffer savedKeyArray;
    private final List<Short> heldScancodes = new ArrayList<>();
    private LegacyWindowInput keyShadowOwner;
    private ByteBuffer shadowKeyArray;

    private InputRouter() {
        final SDL_EventFilter filter = SDL_EventFilter.create(this::onSdlEvent);
        SDLEvents.SDL_SetEventFilter(filter, 0L);
    }

    static InputRouter instance() {
        if (instance == null) {
            instance = new InputRouter();
        }
        return instance;
    }

    void add(final int windowId, final LegacyWindowInput window) {
        windows.put(windowId, window);
    }

    void remove(final LegacyWindowInput window) {
        if (keyShadowOwner == window) {
            window.setFocused(false);
            releaseKeyStateShadow();
        }
        windows.values()
            .remove(window);
    }

    private void acquireKeyStateShadow(final LegacyWindowInput owner) {
        if (keyShadowOwner == owner) return;
        if (keyShadowOwner != null) {
            releaseKeyStateShadow();
        }
        final ByteBuffer real = Keyboard.sdlKeyPressedArray;
        if (real == null) return;
        if (shadowKeyArray == null || shadowKeyArray.capacity() != real.capacity()) {
            shadowKeyArray = ByteBuffer.allocateDirect(real.capacity());
        }
        savedKeyArray = real;
        shadowKeyArray.put(0, real, 0, real.capacity());
        Keyboard.sdlKeyPressedArray = shadowKeyArray;
        keyShadowOwner = owner;
    }

    private void releaseKeyStateShadow() {
        if (savedKeyArray == null) return;
        Keyboard.sdlKeyPressedArray = savedKeyArray;
        savedKeyArray = null;
        heldScancodes.clear();
        keyShadowOwner = null;
    }

    private void updateGlobalKeyState(final short scancode, final boolean down) {
        if (savedKeyArray == null) return;
        final ByteBuffer shadow = org.lwjglx.input.Keyboard.sdlKeyPressedArray;
        if (shadow == null || scancode < 0 || scancode >= shadow.capacity()) return;
        shadow.put(scancode, (byte) (down ? 1 : 0));
        if (down) {
            if (!heldScancodes.contains(scancode)) heldScancodes.add(scancode);
        } else {
            heldScancodes.remove((Short) scancode);
        }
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
        final LegacyWindowInput window = windows.get(evWindowId);
        if (window == null) return true;

        if (type == SDLEvents.SDL_EVENT_WINDOW_FOCUS_GAINED) {
            window.setFocused(true);
            acquireKeyStateShadow(window);
        } else if (type == SDLEvents.SDL_EVENT_WINDOW_FOCUS_LOST) {
            window.setFocused(false);
            if (keyShadowOwner == window) releaseKeyStateShadow();
        }

        window.capture(eventPtr);
        return false;
    }
}
