package com.sbancuz.offscreen.window.legacyinput;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;

import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLKeyboard;
import org.lwjgl.sdl.SDLKeycode;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_CommonEvent;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjglx.input.KeyCodes;
import org.lwjglx.input.Keyboard;
import org.lwjglx.input.Mouse;

import com.sbancuz.offscreen.Offscreen;
import com.sbancuz.offscreen.window.HostedWindowInput;

import me.eigenraven.lwjgl3ify.api.InputEvents;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import me.eigenraven.lwjgl3ify.client.MainThreadExec;

/**
 * The input of a hosted window for lwjgl3ify releases without {@code WindowInput}. {@link InputRouter} takes the SDL
 * events of the window from lwjgl3ify's event pump, and {@link #pollEvents()} records them into a {@link HostedInput}
 * through the methods of lwjgl's {@code Mouse} and {@code Keyboard}.
 */
@Lwjgl3Aware
public final class LegacyWindowInput implements HostedWindowInput {

    private static final int RING_CAPACITY = 256;

    private final HostedInput input = new HostedInput();
    private final SDL_Event.Buffer ring = SDL_Event.calloc(RING_CAPACITY);
    private int ringHead;
    private int ringTail;

    private long sdlWindow;
    private int pixelHeight;
    private volatile boolean isFocused;
    private boolean isCloseRequested;

    @Override
    public void register(final long sdlWindow) {
        this.sdlWindow = sdlWindow;
        MainThreadExec.runOnMainThread(() -> {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                final IntBuffer width = stack.ints(0);
                final IntBuffer height = stack.ints(0);
                SDLVideo.SDL_GetWindowSizeInPixels(sdlWindow, width, height);
                pixelHeight = height.get(0);
            }
            if (!SDLKeyboard.SDL_StartTextInput(sdlWindow)) {
                Offscreen.LOG.warn("[Offscreen] SDL_StartTextInput failed: {}", SDLError.SDL_GetError());
            }
        });
        InputRouter.instance()
            .add(SDLVideo.SDL_GetWindowID(sdlWindow), this);
    }

    @Override
    public void unregister() {
        InputRouter.instance()
            .remove(this);
        MainThreadExec.runOnMainThread(() -> { SDLKeyboard.SDL_StopTextInput(sdlWindow); });
        ringHead = 0;
        ringTail = 0;
        ring.free();
    }

    @Override
    public boolean isFocused() {
        return isFocused;
    }

    void setFocused(final boolean isFocused) {
        this.isFocused = isFocused;
    }

    @Override
    public boolean isCloseRequested() {
        final boolean wasRequested = isCloseRequested;
        isCloseRequested = false;
        return wasRequested;
    }

    @Override
    public void pollEvents() {
        input.record(this::drainEvents);
    }

    @Override
    public void deliverEvents() {
        input.deliverListenerEvents();
    }

    @Override
    public void enter() {
        input.enter();
    }

    @Override
    public void restore() {
        input.restore();
    }

    void capture(final long eventPtr) {
        MemoryUtil.memCopy(eventPtr, ring.address(ringTail), SDL_Event.SIZEOF);
        ringTail = (ringTail + 1) % RING_CAPACITY;
        if (ringTail == ringHead) {
            ringHead = (ringHead + 1) % RING_CAPACITY;
        }
    }

    private void drainEvents() {
        while (ringHead != ringTail) {
            final long evAddr = ring.address(ringHead);
            ringHead = (ringHead + 1) % RING_CAPACITY;
            final var event = SDL_Event.create(evAddr);

            switch (SDL_CommonEvent.ntype(evAddr)) {
                case SDLEvents.SDL_EVENT_MOUSE_MOTION -> {
                    // lwjgl's pixel, y up
                    final var motion = event.motion();
                    input.pointerMoved((int) motion.x(), pixelHeight - 1 - (int) motion.y());
                }
                case SDLEvents.SDL_EVENT_MOUSE_BUTTON_DOWN, SDLEvents.SDL_EVENT_MOUSE_BUTTON_UP -> input.buttonChanged(
                    Mouse.sdlToLwjglMouseButton(
                        event.button()
                            .button()),
                    event.button()
                        .down());
                case SDLEvents.SDL_EVENT_MOUSE_WHEEL -> input.wheelScrolled(
                    event.wheel()
                        .y());
                case SDLEvents.SDL_EVENT_WINDOW_PIXEL_SIZE_CHANGED -> pixelHeight = event.window()
                    .data2();
                case SDLEvents.SDL_EVENT_WINDOW_CLOSE_REQUESTED -> isCloseRequested = true;
                // SDL queues key-up events on focus loss, and no button-up for a mouse button that is down
                case SDLEvents.SDL_EVENT_WINDOW_FOCUS_LOST -> input.releaseButtons();
                case SDLEvents.SDL_EVENT_KEY_DOWN, SDLEvents.SDL_EVENT_KEY_UP -> recordKey(event);
                case SDLEvents.SDL_EVENT_TEXT_INPUT -> {
                    final String text = event.text()
                        .textString();
                    if (text != null) input.textEntered(text);
                }
                default -> {}
            }
        }
    }

    private void recordKey(final SDL_Event event) {
        final var key = event.key();
        if (key.repeat() && !key.down()) return;
        final int sdlKeyCode = key.key();
        final int sdlScanCode = key.scancode();
        final int lwjglKey = KeyCodes.sdlKeycodeToLwjgl(sdlKeyCode);
        final int rawKeyCode = SDLKeyboard.SDL_GetKeyFromScancode(sdlScanCode, key.mod(), false);
        char c = Character.MIN_VALUE;
        int charSource;
        if (sdlKeyCode >= SDLKeycode.SDLK_SPACE && sdlKeyCode <= SDLKeycode.SDLK_TILDE) {
            charSource = sdlKeyCode;
        } else if (rawKeyCode >= SDLKeycode.SDLK_SPACE && rawKeyCode <= SDLKeycode.SDLK_TILDE) {
            charSource = rawKeyCode;
        } else {
            charSource = -1;
        }
        if (charSource != -1) {
            c = (char) charSource;
            if ((key.mod() & SDLKeycode.SDL_KMOD_CTRL) != 0) {
                c = (char) (sdlKeyCode & 0x1f);
            }
            if (rawKeyCode != sdlKeyCode && rawKeyCode >= 32
                && rawKeyCode <= 126
                && sdlKeyCode >= 32
                && sdlKeyCode <= 126) {
                Offscreen.LOG.debug(
                    "[Offscreen] keycode mismatch scancode {} -> raw {} ('{}') vs sdlKey {} ('{}') lwjgl {}",
                    sdlScanCode,
                    rawKeyCode,
                    (char) rawKeyCode,
                    sdlKeyCode,
                    (char) sdlKeyCode,
                    lwjglKey);
            }
        }
        final int scanKey = KeyCodes.sdlScancodeToLwjgl(sdlScanCode);
        final InputEvents.KeyAction action = !key.down() ? InputEvents.KeyAction.RELEASED
            : key.repeat() ? InputEvents.KeyAction.REPEATED : InputEvents.KeyAction.PRESSED;
        final Keyboard.KeyState state = !key.down() ? Keyboard.KeyState.RELEASE
            : key.repeat() ? Keyboard.KeyState.REPEAT : Keyboard.KeyState.PRESS;
        input.keyChanged(
            new InputEvents.KeyEvent(lwjglKey, scanKey, sdlKeyCode, sdlScanCode, rawKeyCode, action, key.mod(), 0L),
            new Keyboard.KeyEvent(scanKey, lwjglKey, c, state, System.nanoTime()));

        if (isFocused) {
            final ByteBuffer keyArray = Keyboard.sdlKeyPressedArray;
            if (keyArray != null && sdlScanCode > 0 && sdlScanCode < keyArray.limit()) {
                keyArray.put(sdlScanCode, (byte) (key.down() ? 1 : 0));
            }
        }
    }
}
