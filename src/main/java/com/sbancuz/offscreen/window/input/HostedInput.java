package com.sbancuz.offscreen.window.input;

import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.function.LongSupplier;

import javax.annotation.Nullable;

import org.lwjgl.sdl.SDLKeyboard;
import org.lwjgl.sdl.SDLKeycode;
import org.lwjgl.sdl.SDLScancode;
import org.lwjgl.sdl.SDL_KeyboardEvent;
import org.lwjgl.sdl.SDL_MouseWheelEvent;
import org.lwjglx.input.KeyCodes;
import org.lwjglx.input.Keyboard;
import org.lwjglx.input.Mouse;
import org.lwjglx.opengl.Display;

import com.sbancuz.offscreen.Offscreen;
import com.sbancuz.offscreen.scope.Scope;

import lombok.SneakyThrows;
import me.eigenraven.lwjgl3ify.api.InputEvents;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import me.eigenraven.lwjgl3ify.client.MainThreadExec;
import me.eigenraven.lwjgl3ify.client.TextFieldHandler;
import me.eigenraven.lwjgl3ify.core.Config;

/**
 * {@link Mouse}, {@link Keyboard}, and {@link TextFieldHandler} have the state of the hosted window inside the scope,
 * so the {@code handleInput()} of a hosted screen and the hooks of MUI2 and NEI work without changes.
 * <p>
 * Transformers can't change the lwjgl classes of lwjgl3ify, so the scope swaps the private static fields by reflection.
 */
@Lwjgl3Aware
public final class HostedInput implements Scope {

    private static final String[] MOUSE_FIELD_NAMES = { "x", "y", "latestX", "latestY", "dx", "dy", "dxAccum",
        "dyAccum", "dxFloat", "dyFloat", "lastEventX", "lastEventY", "queue", "buttonEvents", "buttonEventStates",
        "xEvents", "yEvents", "wheelEvents", "lastxEvents", "lastyEvents", "nanoTimeEvents", "dwheel",
        "fractionalWheelPosition", "sdlMouseButtonFlags" };
    /** Positions in {@link #MOUSE_FIELD_NAMES}. The field of the y axis comes after the field of the x axis. */
    private static final int POSITION = 0, LATEST_POSITION = 2, MOVEMENT = 4, ROUNDING_REST = 6, EXACT_MOVEMENT = 8;
    private static final int X_AXIS = 0, Y_AXIS = 1;

    private static final @Nullable Field[] FIELDS = resolveFields();
    private static final int TEXT_INPUT_DEPTH = MOUSE_FIELD_NAMES.length;

    private static final HostedInput MAIN_WINDOW = new HostedInput(Display::getWindow);
    /** Null while the input of the main window is live. */
    private static @Nullable HostedInput live;

    /** Returns 0 when the window is closed. */
    private final LongSupplier sdlWindow;
    /** {@link #switchTo} updates the array when another input becomes live. */
    private final Object[] storedState = FIELDS == null ? null : emptyState();
    private final KeyEventQueue windowKeys = new KeyEventQueue();
    private Queue<Keyboard.KeyEvent> storedKeys = windowKeys;
    private ByteBuffer storedKeyStates = windowKeys.keyStates;
    private String storedText = "";
    private boolean isMainTextInputActive;
    /** The live inputs before the runs that haven't returned. Null stands for the main window. */
    private final List<HostedInput> enclosing = new ArrayList<>();

    /** {@link InputEvents} calls {@code currentScreen}, so the events wait until the hosted screen is current. */
    private final Queue<Runnable> listenerEvents = new ArrayDeque<>();

    private int heldButtons;

    public HostedInput(final LongSupplier sdlWindow) {
        this.sdlWindow = sdlWindow;
    }

    public static @Nullable HostedInput live() {
        return live;
    }

    /**
     * @param y      from the bottom of the window
     * @param deltaY up is positive
     */
    public void pointerMoved(final int x, final int y, final float deltaX, final float deltaY) {
        if (FIELDS == null) return;
        moveAxis(X_AXIS, x, deltaX);
        moveAxis(Y_AXIS, y, deltaY);
        Mouse.addButtonEvent(-1, false); // a move: no button, no wheel
    }

    @SneakyThrows(IllegalAccessException.class)
    private void moveAxis(final int axis, final int position, final float delta) {
        FIELDS[POSITION + axis].setInt(null, position);
        FIELDS[LATEST_POSITION + axis].setInt(null, position);

        final float unrounded = FIELDS[ROUNDING_REST + axis].getFloat(null) + delta;
        final int wholePixels = Math.round(unrounded);
        FIELDS[ROUNDING_REST + axis].setFloat(null, unrounded - wholePixels);
        FIELDS[MOVEMENT + axis].setInt(null, FIELDS[MOVEMENT + axis].getInt(null) + wholePixels);
        FIELDS[EXACT_MOVEMENT + axis].setFloat(null, FIELDS[EXACT_MOVEMENT + axis].getFloat(null) + delta);
    }

    public void buttonChanged(final int lwjglButton, final boolean down) {
        if (FIELDS == null || lwjglButton < 0) return;
        final int bit = 1 << (Mouse.lwjglToSdlMouseButton(lwjglButton) - 1);
        heldButtons = down ? heldButtons | bit : heldButtons & ~bit;
        Mouse.sdlMouseButtonFlags = heldButtons;
        Mouse.addButtonEvent(lwjglButton, down);
    }

    public void releaseAll() {
        windowKeys.copyStates(ByteBuffer.allocateDirect(windowKeys.keyStates.capacity()));
        if (FIELDS == null) return;
        int held = heldButtons;
        while (held != 0) {
            final int bit = Integer.lowestOneBit(held);
            held &= ~bit;
            buttonChanged(Mouse.sdlToLwjglMouseButton((byte) (Integer.numberOfTrailingZeros(bit) + 1)), false);
        }
        heldButtons = 0;
        Mouse.sdlMouseButtonFlags = 0;
    }

    public void wheelScrolled(final SDL_MouseWheelEvent wheel) {
        if (FIELDS == null) return;
        final float sideways = Config.INPUT_INVERT_X_WHEEL ? -wheel.x() : wheel.x();
        Mouse.addWheelEvent(wheel.y() == 0 ? sideways : wheel.y());
    }

    public void keyChanged(final SDL_KeyboardEvent key) {
        final int rawKeyCode = SDLKeyboard.SDL_GetKeyFromScancode(key.scancode(), key.mod(), false);
        InputEvents.KeyAction action = InputEvents.KeyAction.RELEASED;
        if (key.down()) action = key.repeat() ? InputEvents.KeyAction.REPEATED : InputEvents.KeyAction.PRESSED;

        final InputEvents.KeyEvent listenerEvent = new InputEvents.KeyEvent(
            KeyCodes.sdlKeycodeToLwjgl(key.key()),
            KeyCodes.sdlScancodeToLwjgl(key.scancode()),
            key.key(),
            key.scancode(),
            rawKeyCode,
            action,
            key.mod(),
            SDLKeyboard.nSDL_GetKeyName(key.key()));
        listenerEvents.add(() -> InputEvents.injectKeyEvent(listenerEvent));
        final char character = characterOf(key, rawKeyCode);
        Keyboard.addSdlKeyEvent(key.key(), key.scancode(), action, key.mod(), character, key.timestamp());
    }

    /** @param rawKeyCode the key code with the modifiers applied */
    private char characterOf(final SDL_KeyboardEvent key, final int rawKeyCode) {
        final int modifiers = key.mod();
        final char typed = rawKeyCode < Character.MAX_VALUE ? (char) rawKeyCode : Character.MIN_VALUE;
        final boolean isPrintable = rawKeyCode >= SDLKeycode.SDLK_SPACE && rawKeyCode <= SDLKeycode.SDLK_TILDE;
        final boolean isLetterKey = key.scancode() >= SDLScancode.SDL_SCANCODE_A
            && key.scancode() <= SDLScancode.SDL_SCANCODE_Z;
        if (!isPrintable && !isLetterKey) return isKeypadDigit(rawKeyCode, modifiers)
            ? Character.forDigit((rawKeyCode - SDLKeycode.SDLK_KP_1 + 1) % 10, 10)
            : typed;

        // on Windows, AltGr has the modifiers of Ctrl and Alt
        boolean isText = (modifiers & SDLKeycode.SDL_KMOD_ALT) != 0 && Config.INPUT_CTRL_ALT_TEXT;
        if ((modifiers & SDLKeycode.SDL_KMOD_RALT) != 0) isText = !Config.INPUT_ALTGR_ESCAPE_CODES;
        final boolean isCtrlOnly = (modifiers & SDLKeycode.SDL_KMOD_CTRL) != 0
            && (modifiers & SDLKeycode.SDL_KMOD_GUI) == 0;
        if (isText || !isCtrlOnly) return typed;

        // mods compare the character of Ctrl and a letter with the ASCII control code, such as 3 for Ctrl+C
        final int lowercase = rawKeyCode | 0x20;
        if (lowercase >= 'a' && lowercase <= 'z') return (char) (lowercase - 'a' + 1);
        // a keyboard layout without Latin letters, such as a Russian layout
        if (!isPrintable) return (char) (key.scancode() - SDLScancode.SDL_SCANCODE_A + 1);
        // the code of a digit would be the code of a letter, such as Ctrl+V for 6
        final boolean hasControlCode = isLetterKey
            || (key.key() >= SDLKeycode.SDLK_AT && key.key() <= SDLKeycode.SDLK_TILDE);
        return hasControlCode ? (char) (key.key() & 0x1f) : Character.MIN_VALUE;
    }

    /** While the text input is active, {@code SDL_EVENT_TEXT_INPUT} has the digit too. */
    private boolean isKeypadDigit(final int rawKeyCode, final int modifiers) {
        final int otherModifiers = SDLKeycode.SDL_KMOD_SHIFT | SDLKeycode.SDL_KMOD_CTRL
            | SDLKeycode.SDL_KMOD_ALT
            | SDLKeycode.SDL_KMOD_GUI;
        return rawKeyCode >= SDLKeycode.SDLK_KP_1 && rawKeyCode <= SDLKeycode.SDLK_KP_0
            && (modifiers & SDLKeycode.SDL_KMOD_NUM) != 0
            && (modifiers & otherModifiers) == 0
            && !SDLKeyboard.SDL_TextInputActive(sdlWindow.getAsLong());
    }

    public void copyKeyStates() {
        windowKeys.copyStates(SDLKeyboard.SDL_GetKeyboardState());
    }

    public void textEntered(final String text) {
        final InputEvents.TextEvent listenerEvent = new InputEvents.TextEvent(text);
        listenerEvents.add(() -> InputEvents.injectTextEvent(listenerEvent));
        text.chars()
            .forEachOrdered(c -> Keyboard.addCharEvent(Keyboard.KEY_NONE, c));
    }

    public void deliverListenerEvents() {
        for (Runnable event = listenerEvents.poll(); event != null; event = listenerEvents.poll()) event.run();
    }

    public void discardListenerEvents() {
        listenerEvents.clear();
    }

    @Override
    public void enter() {
        if (enclosing.isEmpty()) isMainTextInputActive = SDLKeyboard.SDL_TextInputActive(Display.getWindow());
        enclosing.add(live);
        switchTo(this);
    }

    @Override
    public void restore() {
        switchTo(enclosing.remove(enclosing.size() - 1));
        if (live == this) return;

        // `TextFieldHandler` starts and stops the text input of the main window for the fields of each window
        setTextInputActive(Display.getWindow(), isMainTextInputActive);
        final long window = sdlWindow.getAsLong();
        if (window != 0L && FIELDS != null) setTextInputActive(window, (int) storedState[TEXT_INPUT_DEPTH] > 0);
    }

    private void switchTo(@Nullable final HostedInput next) {
        if (next == live) return;
        final HostedInput previous = live == null ? MAIN_WINDOW : live;
        final HostedInput loaded = next == null ? MAIN_WINDOW : next;
        live = next;

        previous.storedKeys = Keyboard.eventQueue;
        Keyboard.eventQueue = loaded.storedKeys;
        previous.storedKeyStates = Keyboard.sdlKeyPressedArray;
        Keyboard.sdlKeyPressedArray = loaded.storedKeyStates;

        previous.storedText = TextFieldHandler.textBuffer.toString();
        TextFieldHandler.textBuffer.setLength(0);
        TextFieldHandler.textBuffer.append(loaded.storedText);
        exchangeState(previous.storedState, loaded.storedState);
    }

    private void setTextInputActive(final long window, final boolean isActive) {
        if (SDLKeyboard.SDL_TextInputActive(window) == isActive) return;
        MainThreadExec.runOnMainThread(() -> {
            if (isActive) SDLKeyboard.SDL_StartTextInput(window);
            else SDLKeyboard.SDL_StopTextInput(window);
        });
    }

    @SneakyThrows(IllegalAccessException.class)
    private static void exchangeState(final Object[] into, final Object[] from) {
        if (FIELDS == null) return;
        for (int i = 0; i < FIELDS.length; i++) {
            into[i] = FIELDS[i].get(null);
            FIELDS[i].set(null, from[i]);
        }
    }

    private static @Nullable Field[] resolveFields() {
        try {
            final Field[] fields = new Field[MOUSE_FIELD_NAMES.length + 3];
            for (int i = 0; i < MOUSE_FIELD_NAMES.length; i++) {
                fields[i] = Mouse.class.getDeclaredField(MOUSE_FIELD_NAMES[i]);
            }
            fields[MOUSE_FIELD_NAMES.length] = TextFieldHandler.class.getDeclaredField("textInputDepth");
            fields[MOUSE_FIELD_NAMES.length + 1] = TextFieldHandler.class.getDeclaredField("focusedTextInput");
            fields[MOUSE_FIELD_NAMES.length + 2] = Keyboard.class.getDeclaredField("doRepeatEvents");
            for (final Field field : fields) field.setAccessible(true);
            return fields;
        } catch (final ReflectiveOperationException | RuntimeException e) {
            Offscreen.LOG
                .error("[Offscreen] unknown lwjgl3ify version, so hosted windows get no mouse or text input", e);
            return null;
        }
    }

    @SneakyThrows(ReflectiveOperationException.class)
    private static Object[] emptyState() {
        final Object[] state = new Object[FIELDS.length];
        for (int i = 0; i < state.length; i++) {
            final Class<?> type = FIELDS[i].getType();
            final Object live = FIELDS[i].get(null);
            if (type.isArray()) state[i] = Array.newInstance(type.getComponentType(), Array.getLength(live));
            else if (type == int.class) state[i] = 0;
            else if (type == float.class) state[i] = 0f;
            else if (type == double.class) state[i] = 0d;
            else if (type == boolean.class) state[i] = false;
            else if (type == WeakReference.class) state[i] = new WeakReference<>(null);
            else state[i] = emptyQueueLike(live);
        }
        return state;
    }

    private static Object emptyQueueLike(final Object live) throws ReflectiveOperationException {
        final Method capacity = live.getClass()
            .getDeclaredMethod("getMaxEvents");
        capacity.setAccessible(true);
        final Constructor<?> queue = live.getClass()
            .getDeclaredConstructor(int.class);
        queue.setAccessible(true);
        return queue.newInstance((int) capacity.invoke(live));
    }
}
