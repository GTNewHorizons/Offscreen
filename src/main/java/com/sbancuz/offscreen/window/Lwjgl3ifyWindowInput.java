package com.sbancuz.offscreen.window;

import java.util.ArrayDeque;
import java.util.Deque;

import me.eigenraven.lwjgl3ify.api.WindowInput;

/** Makes the {@link WindowInput} of a hosted window current in the scope. lwjgl3ify records the input. */
final class Lwjgl3ifyWindowInput implements HostedWindowInput {

    private final WindowInput input = new WindowInput();
    private final Deque<WindowInput.Restore> restores = new ArrayDeque<>();

    @Override
    public void register(final long sdlWindow) {
        input.register(sdlWindow);
    }

    @Override
    public void unregister() {
        input.unregister();
    }

    @Override
    public boolean isFocused() {
        return input.isFocused();
    }

    @Override
    public boolean isCloseRequested() {
        return input.isCloseRequested();
    }

    @Override
    public void pollEvents() {}

    @Override
    public void deliverEvents() {
        input.deliverEvents();
    }

    @Override
    public void enter() {
        restores.push(input.makeCurrent());
    }

    @Override
    public void restore() {
        restores.pop()
            .close();
    }
}
