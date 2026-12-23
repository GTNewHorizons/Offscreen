package com.sbancuz.offscreen.api;

import com.sbancuz.offscreen.scope.Scope;
import com.sbancuz.offscreen.window.Window;

/**
 * Observes one {@link Window}. As a {@link Scope}, it surrounds every hosted screen action, including input, update,
 * drawing and {@link Window#runInScope}.
 * <p>
 * Everything here runs synchronously on the client thread. Don't block, close the window or start another update or
 * render from a callback.
 */
public interface WindowObserver extends Scope {

    @Override
    default void enter() {}

    @Override
    default void restore() {}

    /**
     * The screen handled all input that reached the window before this client tick. Drawing can record input earlier,
     * but the screen handles it only here. Not called if the tick threw, see {@link #onGuiError}.
     */
    default void onInputHandled() {}

    /**
     * The screen is drawn, but not yet presented. Its framebuffer is bound in Minecraft's context with every present
     * path, so it can be read there. Restore any GL state you change.
     * <p>
     * This runs on the render thread in every frame of the window, so slow work here, such as a synchronous
     * {@code glReadPixels}, directly lowers the frame rate of the whole game.
     *
     * @param width  in framebuffer pixels
     * @param height in framebuffer pixels
     */
    default void onFrameReady(final int width, final int height) {}

    /** A hosted screen action or the screen change after it threw. Offscreen also logs the error. */
    default void onGuiError(final Throwable error) {}

    /** The window was destroyed. Only {@link #restore} can still follow, if that happened inside the scope. */
    default void onClosed() {}
}
