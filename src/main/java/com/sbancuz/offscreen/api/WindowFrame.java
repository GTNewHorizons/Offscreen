package com.sbancuz.offscreen.api;

/** A drawn window frame. Only valid during {@link WindowObserver#onFrameReady}. */
public interface WindowFrame {

    /** In framebuffer pixels. */
    int width();

    /** In framebuffer pixels. */
    int height();

    /**
     * Copies the frame as opaque {@code 0xAARRGGBB} pixels, row by row from the top left. Works the same with every
     * present path.
     * <p>
     * This waits for the GPU and allocates the whole image, so use it for single screenshots, not for every frame.
     */
    int[] readPixels();
}
