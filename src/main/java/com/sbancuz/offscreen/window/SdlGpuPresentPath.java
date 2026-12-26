package com.sbancuz.offscreen.window;

import java.lang.reflect.Field;
import java.nio.IntBuffer;
import java.util.concurrent.Callable;
import java.util.concurrent.Semaphore;

import org.lwjgl.PointerBuffer;
import org.lwjgl.opengl.GL11;
import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDLGPU;
import org.lwjgl.sdl.SDLSurface;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_GPUBlitInfo;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.Platform;

import com.gtnewhorizons.angelica.glsm.backend.BackendManager;
import com.gtnewhorizons.angelica.sdlgpu.SDLGPUGate;
import com.gtnewhorizons.angelica.sdlgpu.SDLGPURenderBackend;
import com.gtnewhorizons.angelica.sdlgpu.device.Device;
import com.gtnewhorizons.angelica.sdlgpu.device.Submits;
import com.gtnewhorizons.angelica.sdlgpu.resource.ResourceManager;
import com.gtnewhorizons.retrofuturabootstrap.MainStartOnFirstThread;
import com.sbancuz.offscreen.Offscreen;

import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.versioning.ArtifactVersion;
import cpw.mods.fml.common.versioning.DefaultArtifactVersion;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import me.eigenraven.lwjgl3ify.client.MainThreadExec;

/** Blits the window's texture to an SDL GPU swapchain on SDL's main thread, after Angelica submits the frame. */
@Lwjgl3Aware
public final class SdlGpuPresentPath implements PresentPath {

    private static final int[] NON_BLOCKING_MODES = { SDLGPU.SDL_GPU_PRESENTMODE_MAILBOX,
        SDLGPU.SDL_GPU_PRESENTMODE_IMMEDIATE };

    private long device;
    private ResourceManager resources;
    private boolean fenceQueryInverted;
    private boolean isMetal;
    private boolean isPresentModeChosen;
    private boolean isVsyncRequested;
    private boolean isVsynced;
    private volatile boolean claimed;

    private final Semaphore inFlight = new Semaphore(1);
    private volatile boolean dropped;
    private volatile boolean warned;

    // SDL's main thread only.
    private final LongArrayFIFOQueue presentFences = new LongArrayFIFOQueue();

    // Render thread only.
    private boolean staged;
    private long stagedWindow;
    private int stagedTexture;
    private int stagedWidth;
    private int stagedHeight;

    @Override
    public boolean prepare() {
        final Device gpu = SDLGPUGate.device();
        device = gpu.getDevice();
        if (device == 0L) {
            Offscreen.LOG.error("[Offscreen] Angelica's SDL GPU backend has no device");
            return false;
        }
        try {
            resources = findResourceManager((SDLGPURenderBackend) BackendManager.RENDER_BACKEND);
        } catch (final ReflectiveOperationException e) {
            Offscreen.LOG.error("[Offscreen] can't read the resource manager of this Angelica version", e);
            return false;
        }
        fenceQueryInverted = gpu.isFenceQueryInverted();
        isMetal = "metal".equals(SDLGPU.SDL_GetGPUDeviceDriver(device));
        return true;
    }

    private ResourceManager findResourceManager(final SDLGPURenderBackend backend) throws ReflectiveOperationException {
        final ArtifactVersion firstWithGetter = new DefaultArtifactVersion("2.2.54");
        final ArtifactVersion installed = Loader.instance()
            .getIndexedModList()
            .get("angelica")
            .getProcessedVersion();
        if (installed.compareTo(firstWithGetter) >= 0) return backend.getResourceManager();

        final Field field = SDLGPURenderBackend.class.getDeclaredField("resourceManager");
        field.setAccessible(true);
        return (ResourceManager) field.get(backend);
    }

    @Override
    public long windowFlags() {
        return Platform.get() == Platform.MACOSX ? SDLVideo.SDL_WINDOW_METAL : 0L;
    }

    @Override
    public int colorInternalFormat() {
        // Same as Minecraft's framebuffer, so Angelica's existing pipelines are reused.
        return GL11.GL_RGBA8;
    }

    @Override
    public boolean attach(final long window) {
        final Callable<String> claim = () -> {
            if (!SDLGPU.SDL_ClaimWindowForGPUDevice(device, window)) return SDLError.SDL_GetError();
            claimed = true;
            return null;
        };
        final String error = MainThreadExec.runOnMainThread(claim);
        if (error != null) {
            Offscreen.LOG.error("[Offscreen] SDL_ClaimWindowForGPUDevice failed: {}", error);
            return false;
        }
        return true;
    }

    private void choosePresentMode(final long window) {
        isVsynced = isVsyncRequested || !chooseNonBlockingMode(window);
        if (!isVsynced) return;
        if (!setPresentMode(window, SDLGPU.SDL_GPU_PRESENTMODE_VSYNC)) {
            Offscreen.LOG.warn("[Offscreen] SDL_SetGPUSwapchainParameters failed: {}", SDLError.SDL_GetError());
        }
        Offscreen.LOG.info("[Offscreen] presenting with VSYNC");
    }

    private boolean chooseNonBlockingMode(final long window) {
        for (final int mode : NON_BLOCKING_MODES) {
            if (!SDLGPU.SDL_WindowSupportsGPUPresentMode(device, window, mode)) continue;
            if (setPresentMode(window, mode)) {
                Offscreen.LOG.info("[Offscreen] presenting with {}", presentModeName(mode));
                return true;
            }
        }
        return false;
    }

    private boolean setPresentMode(final long window, final int mode) {
        return SDLGPU.SDL_SetGPUSwapchainParameters(device, window, SDLGPU.SDL_GPU_SWAPCHAINCOMPOSITION_SDR, mode);
    }

    private static String presentModeName(final int mode) {
        return mode == SDLGPU.SDL_GPU_PRESENTMODE_MAILBOX ? "MAILBOX" : "IMMEDIATE";
    }

    @Override
    public void requestVsync(final boolean isRequested) {
        if (isVsyncRequested == isRequested) return;
        isVsyncRequested = isRequested;
        isPresentModeChosen = false;
    }

    @Override
    public boolean isVsynced() {
        return isVsynced;
    }

    @Override
    public boolean beforeRender() {
        if (inFlight.availablePermits() == 0) return false;
        if (dropped) {
            dropped = false;
            return false;
        }
        return true;
    }

    @Override
    public void present(final long window, final Renderer source, final int pixelWidth, final int pixelHeight) {
        if (!source.hasTarget()) return;
        staged = true;
        stagedWindow = window;
        stagedTexture = source.colorTexture();
        stagedWidth = source.targetWidth();
        stagedHeight = source.targetHeight();
    }

    @Override
    public void onFrameSubmitted() {
        if (!staged) return;
        staged = false;
        if (!claimed) return;

        if (!isPresentModeChosen) {
            // a submit of Angelica's transfer thread during a frame can race with the change of the mode on Metal
            MainThreadExec.runOnMainThread(() -> choosePresentMode(stagedWindow));
            isPresentModeChosen = true;
        }

        // Not cached: Angelica may recreate the texture behind the same GL id.
        final long texture = resources.getTextureHandle(stagedTexture);
        if (texture == 0L) return;
        if (!inFlight.tryAcquire()) return;

        final long window = stagedWindow;
        final int width = stagedWidth;
        final int height = stagedHeight;
        boolean queued = false;
        try {
            MainStartOnFirstThread.instance()
                .execute(() -> {
                    try {
                        blitToSwapchain(window, texture, width, height);
                    } catch (final Throwable t) {
                        Offscreen.LOG.error("[Offscreen] present failed", t);
                    } finally {
                        inFlight.release();
                    }
                });
            queued = true;
        } finally {
            if (!queued) inFlight.release();
        }
    }

    private void blitToSwapchain(final long window, final long source, final int srcWidth, final int srcHeight) {
        if (!claimed || SDLGPUGate.device()
            .getDevice() != device) return;

        // Metal before SDL 3.4.18 clears a fence that the render thread may be reading in a submit. The clear is safe
        // after clearFinishedSubmits() takes the command buffer of the fence off SDL's submitted list
        final boolean isFenceReleaseDue = presentFences.size() >= Device.framesInFlight();
        if (isFenceReleaseDue && !(SDLGPU.SDL_WaitForGPUSwapchain(device, window) && clearFinishedSubmits())) {
            warnOnce("waiting for the swapchain failed: {}", SDLError.SDL_GetError());
            dropped = true;
            return;
        }

        final long commandBuffer = SDLGPU.SDL_AcquireGPUCommandBuffer(device);
        if (commandBuffer == 0L) {
            warnOnce("SDL_AcquireGPUCommandBuffer failed: {}", SDLError.SDL_GetError());
            return;
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            final PointerBuffer swapchain = stack.pointers(0L);
            final IntBuffer width = stack.ints(0);
            final IntBuffer height = stack.ints(0);
            final boolean ok = fenceQueryInverted
                ? SDLGPU.SDL_WaitAndAcquireGPUSwapchainTexture(commandBuffer, window, swapchain, width, height)
                : SDLGPU.SDL_AcquireGPUSwapchainTexture(commandBuffer, window, swapchain, width, height);
            if (isFenceReleaseDue) SDLGPU.SDL_ReleaseGPUFence(device, presentFences.dequeueLong());
            final long target = swapchain.get(0);
            if (!ok || target == 0L) {
                if (!ok) warnOnce("SDL_AcquireGPUSwapchainTexture failed: {}", SDLError.SDL_GetError());
                // Only allowed because nothing was acquired.
                SDLGPU.SDL_CancelGPUCommandBuffer(commandBuffer);
                dropped = true;
                return;
            }

            final SDL_GPUBlitInfo blit = SDL_GPUBlitInfo.calloc(stack)
                .source(
                    r -> r.texture(source)
                        .w(srcWidth)
                        .h(srcHeight))
                .destination(
                    r -> r.texture(target)
                        .w(width.get(0))
                        .h(height.get(0)))
                .load_op(SDLGPU.SDL_GPU_LOADOP_DONT_CARE)
                .filter(SDLGPU.SDL_GPU_FILTER_LINEAR)
                // GL-convention target: row 0 is the bottom.
                .flip_mode(SDLSurface.SDL_FLIP_VERTICAL);
            SDLGPU.SDL_BlitGPUTexture(commandBuffer, blit);
        }

        // onFrameSubmitted() would catch the crash of Device.reportGpuFailure(). Only the first call for a loss throws
        if (!submit(commandBuffer)) warnOnce("submitting the blit failed: {}", SDLError.SDL_GetError());
    }

    private boolean clearFinishedSubmits() {
        final long commandBuffer = SDLGPU.SDL_AcquireGPUCommandBuffer(device);
        return commandBuffer != 0L && Submits.submit(commandBuffer);
    }

    private boolean submit(final long commandBuffer) {
        if (!isMetal) return Submits.submit(commandBuffer);
        final long fence = Submits.submitAndAcquireFence(commandBuffer);
        if (fence == 0L) return false;
        presentFences.enqueue(fence);
        return true;
    }

    private void warnOnce(final String message, final String error) {
        if (warned) return;
        warned = true;
        Offscreen.LOG.warn("[Offscreen] " + message, error);
    }

    @Override
    public void awaitPresentation() {
        staged = false;
        // The blit runs on the main thread; waiting for it there would deadlock.
        if (MainThreadExec.isMainThread()) return;
        inFlight.acquireUninterruptibly();
        inFlight.release();
    }

    @Override
    public void detach(final long window) {
        if (!claimed) return;
        claimed = false;
        // Destroying the device already released every claimed window.
        if (SDLGPUGate.device()
            .getDevice() != device) return;
        SDLGPU.SDL_ReleaseWindowFromGPUDevice(device, window);
        while (!presentFences.isEmpty()) SDLGPU.SDL_ReleaseGPUFence(device, presentFences.dequeueLong());
    }
}
