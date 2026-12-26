package com.sbancuz.offscreen.window;

import com.gtnewhorizons.angelica.sdlgpu.SDLGPUGate;

/** Copies the texture that {@link Renderer} draws into to an SDL window. */
public interface PresentPath {

    static PresentPath create() {
        return SDLGPUGate.isActive() ? new SdlGpuPresentPath() : new GlPresentPath();
    }

    boolean prepare();

    long windowFlags();

    int colorInternalFormat();

    boolean attach(long window);

    /** Takes effect from the next presented frame. */
    void requestVsync(boolean isRequested);

    /** Can be true without a request, when the display doesn't have another mode. */
    boolean isVsynced();

    /** Returns false to skip this frame. */
    boolean beforeRender();

    void present(long window, Renderer source, int pixelWidth, int pixelHeight);

    /**
     * Call after the swap of Minecraft's main window. During the swap, Angelica's SDL GPU backend submits the draws of
     * all windows.
     */
    void onFrameSubmitted();

    void awaitPresentation();

    /** Main thread, before {@code SDL_DestroyWindow}. {@code window} is 0 if creation failed before it existed. */
    void detach(long window);
}
