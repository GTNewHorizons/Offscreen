package com.sbancuz.offscreen.window.input;

import java.nio.ByteBuffer;
import java.util.concurrent.ArrayBlockingQueue;

import org.lwjglx.input.KeyCodes;
import org.lwjglx.input.Keyboard;

import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;

/**
 * The press and the release of a key can be in the queue at the same time. {@link Keyboard#isKeyDown} still has to be
 * true during the press event, because NEI calls {@link Keyboard#isKeyDown} for hotkeys.
 */
@Lwjgl3Aware
public final class KeyEventQueue extends ArrayBlockingQueue<Keyboard.KeyEvent> {

    private static final int CAPACITY = 256;

    /** {@link Keyboard#isKeyDown} reads this array. The index is the SDL scancode. */
    public final ByteBuffer keyStates = ByteBuffer.allocateDirect(Keyboard.sdlKeyPressedArray.capacity());
    /** The key states after the current event, without the events that are still in the queue. */
    private final ByteBuffer handledStates = ByteBuffer.allocateDirect(keyStates.capacity());

    public KeyEventQueue() {
        super(CAPACITY);
        // `Keyboard` reads the head as the current event, also before the first `next()`
        add(new Keyboard.KeyEvent(0, 0, '\0', Keyboard.KeyState.RELEASE, System.nanoTime()));
    }

    @Override
    public boolean add(final Keyboard.KeyEvent recorded) {
        super.add(recorded);
        // `GuiScreen.handleInput()` reads the mouse events first, and a click may depend on Shift
        setState(keyStates, recorded);
        return true;
    }

    /** {@link Keyboard#next} calls this, and the new head is the current event. */
    @Override
    public Keyboard.KeyEvent remove() {
        final Keyboard.KeyEvent previous = super.remove();
        if (peek() instanceof Keyboard.KeyEvent current) setState(handledStates, current);
        keyStates.put(0, handledStates, 0, keyStates.capacity());
        return previous;
    }

    public void copyStates(final ByteBuffer source) {
        keyStates.put(0, source, 0, keyStates.capacity());
        handledStates.put(0, source, 0, keyStates.capacity());
    }

    private void setState(final ByteBuffer states, final Keyboard.KeyEvent event) {
        final int scancode = KeyCodes.lwjglToSdlScancode(event.key);
        final boolean hasState = scancode > 0 && scancode < states.capacity();
        if (hasState) states.put(scancode, (byte) (event.state.isPressed ? 1 : 0));
    }
}
