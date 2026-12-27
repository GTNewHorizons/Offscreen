package com.sbancuz.offscreen.window;

import java.nio.IntBuffer;
import java.util.function.Consumer;

import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.util.MathHelper;

import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLInit;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_CommonEvent;
import org.lwjgl.sdl.SDL_DisplayMode;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDL_MouseMotionEvent;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjglx.input.KeyCodes;
import org.lwjglx.input.Mouse;
import org.lwjglx.opengl.Display;

import com.sbancuz.offscreen.Offscreen;
import com.sbancuz.offscreen.api.HostUI;
import com.sbancuz.offscreen.api.WindowObserver;
import com.sbancuz.offscreen.config.OffscreenConfig;
import com.sbancuz.offscreen.core.Driver;
import com.sbancuz.offscreen.mixins.early.MinecraftAccessor;
import com.sbancuz.offscreen.scope.container.ServerContainerMultiplexer;
import com.sbancuz.offscreen.window.input.HostedInput;

import lombok.Getter;
import lombok.Setter;
import lombok.SneakyThrows;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import me.eigenraven.lwjgl3ify.client.MainThreadExec;

@Lwjgl3Aware
public final class Window {

    public static final int DEFAULT_WIDTH = 1280;
    public static final int DEFAULT_HEIGHT = 800;
    private static final int RING_CAPACITY = 256;
    private static final long INVISIBLE_FLAGS = SDLVideo.SDL_WINDOW_HIDDEN | SDLVideo.SDL_WINDOW_MINIMIZED
        | SDLVideo.SDL_WINDOW_OCCLUDED;

    @Getter
    private volatile int id;
    private long sdlPtr;
    private long closedSdlPtr;
    private final PresentPath presentPath = PresentPath.create();

    @Getter
    private final String title;

    // Must come after presentPath.
    private final Renderer renderer = new Renderer(presentPath.colorInternalFormat());
    /** The lwjgl input the hosted screens read; SDL events are recorded into it as they are drained. */
    private final HostedInput input = new HostedInput(() -> sdlPtr);
    final WindowObservers observers = new WindowObservers();
    private final HostedStack screenStack = new HostedStack(this, input);

    @Getter
    private int pixelWidth = DEFAULT_WIDTH;
    @Getter
    private int pixelHeight = DEFAULT_HEIGHT;

    private volatile WindowState windowState = new WindowState(DEFAULT_WIDTH, DEFAULT_HEIGHT, false, 0);

    private int guiWidth = 0;
    private int guiHeight = 0;

    private final SDL_Event.Buffer ring = SDL_Event.calloc(RING_CAPACITY);
    private int ringHead;
    private int ringTail;

    @Setter
    private volatile boolean focusState;

    /** The pointer in GUI coordinates, -1 before it entered the window. */
    private int mouseX = -1, mouseY = -1;
    private boolean closeRequested, moveRequested;
    private boolean isDestroyPending;

    public Window(final String title) {
        this.title = title;

        if (!MainThreadExec.runOnMainThread(() -> logFailure("SDL_Init", SDLInit.SDL_Init(SDLInit.SDL_INIT_VIDEO)))) {
            abandonCreation();
            return;
        }

        if (!presentPath.prepare()) {
            abandonCreation();
            return;
        }

        restoreMcContext();

        final long windowFlags = presentPath.windowFlags() | SDLVideo.SDL_WINDOW_RESIZABLE | SDLVideo.SDL_WINDOW_HIDDEN;
        sdlPtr = MainThreadExec.runOnMainThread(() -> {
            final long created = SDLVideo.SDL_CreateWindow(title, DEFAULT_WIDTH, DEFAULT_HEIGHT, windowFlags);
            logFailure("SDL_CreateWindow", created != 0L);
            return created;
        });
        restoreMcContext();

        if (sdlPtr == 0L) {
            abandonCreation();
            return;
        }

        id = SDLVideo.SDL_GetWindowID(sdlPtr);

        if (!presentPath.attach(sdlPtr)) {
            abandonCreation();
            return;
        }
        restoreMcContext();

        Driver.INSTANCE.trackWindow(this);
        MainThreadExec.runOnMainThread(() -> {
            logFailure("SDL_ShowWindow", SDLVideo.SDL_ShowWindow(sdlPtr));
            refreshWindowState();
            focusState = (SDLVideo.SDL_GetWindowFlags(sdlPtr) & SDLVideo.SDL_WINDOW_INPUT_FOCUS) != 0L;
        });
        pixelWidth = windowState.pixelWidth();
        pixelHeight = windowState.pixelHeight();
        restoreMcContext();

    }

    /** Call on the thread of the SDL call. SDL has a separate error for each thread. */
    private boolean logFailure(final String sdlFunction, final boolean succeeded) {
        if (!succeeded) Offscreen.LOG.error("[Offscreen] {} failed: {}", sdlFunction, sdlError());
        return succeeded;
    }

    /** Call on SDL's main thread. */
    public void refreshWindowState() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            final IntBuffer width = stack.mallocInt(1);
            final IntBuffer height = stack.mallocInt(1);
            if (!SDLVideo.SDL_GetWindowSizeInPixels(sdlPtr, width, height)) return;

            final boolean isVisible = (SDLVideo.SDL_GetWindowFlags(sdlPtr) & INVISIBLE_FLAGS) == 0L;
            final int display = SDLVideo.SDL_GetDisplayForWindow(sdlPtr);
            final SDL_DisplayMode mode = display == 0 ? null : SDLVideo.SDL_GetCurrentDisplayMode(display);
            final int refreshRate = mode == null ? 0 : (int) mode.refresh_rate();
            windowState = new WindowState(width.get(0), height.get(0), isVisible, refreshRate);
        }
    }

    public boolean isOpen() {
        return sdlPtr != 0L && !isDestroyPending;
    }

    /** Client thread only. */
    public void addObserver(final WindowObserver observer) {
        if (!isOpen()) throw new IllegalStateException("Window is closed");
        observers.add(observer);
    }

    /** Client thread only. */
    public void removeObserver(final WindowObserver observer) {
        observers.remove(observer);
    }

    private void abandonCreation() {
        final long window = sdlPtr;
        MainThreadExec.runOnMainThread(() -> {
            presentPath.detach(window);
            if (window != 0L) SDLVideo.SDL_DestroyWindow(window);
        });
        sdlPtr = 0L;
        freeRing();
        restoreMcContext();
    }

    /** The window and the framebuffer have to exist until the code of a running screen returns. */
    public void destroy() {
        if (sdlPtr == 0L) return;
        isDestroyPending = screenStack.isRunning();
        if (isDestroyPending) return;

        focusState = false;
        final long window = sdlPtr;
        MainThreadExec.runOnMainThread(() -> { SDLVideo.SDL_HideWindow(window); });
        restoreMcContext();
        presentPath.awaitPresentation();
        renderer.resetGLContext();
        Driver.INSTANCE.removeWindow(this);
        closedSdlPtr = window;
        sdlPtr = 0L;
        try {
            screenStack.disposeAll();
        } finally {
            observers.closed();
        }
    }

    public void onFrameSubmitted() {
        if (sdlPtr != 0L) presentPath.onFrameSubmitted();
    }

    /** Call at the end of a frame. */
    public void releaseClosedWindow() {
        // detach() on Metal reads SDL's submitted command buffers without a lock. An upload that Angelica submits from
        // another thread during a frame can race with the read. Before a frame ends, Angelica submits the uploads of
        // the render thread
        final long window = closedSdlPtr;
        MainThreadExec.runOnMainThread(() -> {
            presentPath.detach(window);
            SDLVideo.SDL_DestroyWindow(window);
        });
        closedSdlPtr = 0L;
        restoreMcContext();
        freeRing();
    }

    public void awaitPresentation() {
        if (sdlPtr != 0L) presentPath.awaitPresentation();
    }

    public static String sdlError() {
        return SDLError.SDL_GetError();
    }

    @SneakyThrows
    private static void restoreMcContext() {
        Display.getDrawable()
            .makeCurrent();
    }

    public HostedStack stack() {
        return screenStack;
    }

    public void tryRenderFrame() {
        destroyIfDue();
        if (!isOpen()) return;
        final WindowState state = windowState;
        if (!state.isVisible()) return;

        presentPath.requestVsync(OffscreenConfig.vsync);
        final int fpsLimit = focusState ? OffscreenConfig.focusedFps : OffscreenConfig.unfocusedFps;
        int targetFps = fpsLimit == OffscreenConfig.UNCAPPED_FPS ? Integer.MAX_VALUE : fpsLimit;
        // presenting at the full refresh rate fills the swapchain. The next acquire of SDL GPU then blocks SDL's main
        // thread, and the next swap of OpenGL blocks the game
        if (presentPath.isVsynced() && state.refreshRate() > 1)
            targetFps = Math.min(targetFps, state.refreshRate() - 1);
        renderer.setTargetFps(targetFps);
        if (!renderer.isTimeToRender()) return;

        try {
            renderFrame(state);
        } finally {
            restoreMcContext();
        }
    }

    private void renderFrame(final WindowState state) {
        if (!presentPath.beforeRender()) return;
        renderer.scheduleNextFrame();
        pixelWidth = state.pixelWidth();
        pixelHeight = state.pixelHeight();

        final Minecraft mc = Minecraft.getMinecraft();

        final ScaledResolution resolution = new ScaledResolution(mc, pixelWidth, pixelHeight);
        guiWidth = resolution.getScaledWidth();
        guiHeight = resolution.getScaledHeight();

        if (!renderer.ensureCorrectSize(pixelWidth, pixelHeight)) return;
        if (screenStack.entries.isEmpty()) return;

        if (!pollInput()) return;

        renderer.beginFrame(pixelWidth, pixelHeight, guiWidth, guiHeight);
        try {
            final long now = System.currentTimeMillis();
            final float partialTicks = ((MinecraftAccessor) mc).getTimer().renderPartialTicks;

            final HostedScreen<?> screen = screenStack.top();
            final boolean drawn = screenStack.runAndCheck(s -> {
                if (s.needsResize(guiWidth, guiHeight)) {
                    s.resize(guiWidth, guiHeight);
                }
                if (s.isReplacedOnInit()) return;
                s.draw(mc, mouseX, mouseY, partialTicks, now);
                ServerContainerMultiplexer.INSTANCE.overlay.draw(screenStack, guiWidth, guiHeight);
            });
            if (drawn && !screen.isReplacedOnInit() && isOpen() && !observers.isEmpty()) {
                // The screen can leave another framebuffer bound
                renderer.bindTarget();
                observers.frameReady(renderer);
            }
        } finally {
            renderer.endFrame(mc);
        }
        // a screen may have closed its own window
        if (!isOpen()) return;

        presentPath.present(sdlPtr, renderer, pixelWidth, pixelHeight);
    }

    /** Returns false after a close request, or after a request to move the top screen to the main window. */
    private boolean pollInput() {
        input.run(this::drainEvents);

        if (closeRequested) {
            closeRequested = false;
            close();
            return false;
        }
        if (moveRequested) {
            moveRequested = false;
            Driver.INSTANCE.mainWindow.moveFromWindow(this);
            return false;
        }
        return true;
    }

    public void close() {
        closeScreens();
        destroy();
    }

    private void closeScreens() {
        while (!screenStack.entries.isEmpty()) screenStack.closeTop(true);
    }

    /**
     * Runs {@code action} as the window's own screen runs: inside its scopes, so {@code mc.currentScreen}, lwjgl's
     * input and the display size are the window's. For code reaching a hosted screen from outside it, such as
     * commands, keybinds or links. Client thread only; false when the window shows nothing.
     */
    public boolean runInScope(final Consumer<HostUI> action) {
        if (!isOpen() || screenStack.entries.isEmpty()) return false;
        screenStack.runScoped(s -> action.accept(s.screen()));
        return true;
    }

    private void destroyIfDue() {
        final boolean isUnused = screenStack.isEmptied()
            && !ServerContainerMultiplexer.INSTANCE.checkpoints.mayOpenIn(screenStack);
        if (isDestroyPending || isUnused) destroy();
    }

    /** Whether the window has keyboard focus. */
    public boolean isFocused() {
        return focusState;
    }

    public void capture(final long eventPtr) {
        mergeMoves(eventPtr);
        MemoryUtil.memCopy(eventPtr, ring.address(ringTail), SDL_Event.SIZEOF);
        ringTail = (ringTail + 1) % RING_CAPACITY;
        if (ringTail == ringHead) {
            ringHead = (ringHead + 1) % RING_CAPACITY;
        }
    }

    /** The moves of a fast mouse would fill the ring and drop clicks. */
    private void mergeMoves(final long eventPtr) {
        if (ringHead == ringTail) return;
        final int previous = (ringTail + RING_CAPACITY - 1) % RING_CAPACITY;
        final long previousPtr = ring.address(previous);
        final int motion = SDLEvents.SDL_EVENT_MOUSE_MOTION;
        if (SDL_CommonEvent.ntype(eventPtr) != motion || SDL_CommonEvent.ntype(previousPtr) != motion) return;

        SDL_MouseMotionEvent
            .nxrel(eventPtr, SDL_MouseMotionEvent.nxrel(eventPtr) + SDL_MouseMotionEvent.nxrel(previousPtr));
        SDL_MouseMotionEvent
            .nyrel(eventPtr, SDL_MouseMotionEvent.nyrel(eventPtr) + SDL_MouseMotionEvent.nyrel(previousPtr));
        ringTail = previous;
    }

    private void freeRing() {
        ringHead = 0;
        ringTail = 0;
        ring.free();
    }

    /** Records the window's SDL events into its lwjgl input, as lwjgl3ify records the main window's. */
    private void drainEvents() {
        while (ringHead != ringTail) {
            final long evAddr = ring.address(ringHead);
            ringHead = (ringHead + 1) % RING_CAPACITY;
            final var event = SDL_Event.create(evAddr);

            switch (SDL_CommonEvent.ntype(evAddr)) {
                case SDLEvents.SDL_EVENT_MOUSE_MOTION -> {
                    // lwjgl's pixel, y up; the GUI position follows from it as in GuiScreen.handleMouseInput
                    final var motion = event.motion();
                    final int pixelX = MathHelper.clamp_int((int) motion.x(), 0, pixelWidth - 1);
                    final int pixelY = MathHelper.clamp_int(pixelHeight - 1 - (int) motion.y(), 0, pixelHeight - 1);
                    input.pointerMoved(pixelX, pixelY, motion.xrel(), -motion.yrel());
                    mouseX = pixelX * guiWidth / pixelWidth;
                    mouseY = guiHeight - pixelY * guiHeight / pixelHeight - 1;
                }
                case SDLEvents.SDL_EVENT_MOUSE_BUTTON_DOWN, SDLEvents.SDL_EVENT_MOUSE_BUTTON_UP -> input.buttonChanged(
                    Mouse.sdlToLwjglMouseButton(
                        event.button()
                            .button()),
                    event.button()
                        .down());
                case SDLEvents.SDL_EVENT_MOUSE_WHEEL -> input.wheelScrolled(event.wheel());
                case SDLEvents.SDL_EVENT_WINDOW_CLOSE_REQUESTED -> closeRequested = true;
                // a key such as Shift may be down while the focus changes
                case SDLEvents.SDL_EVENT_WINDOW_FOCUS_GAINED -> input.copyKeyStates();
                // the window doesn't get the release of a key or a button after the focus is lost
                case SDLEvents.SDL_EVENT_WINDOW_FOCUS_LOST -> input.releaseAll();
                case SDLEvents.SDL_EVENT_KEY_DOWN, SDLEvents.SDL_EVENT_KEY_UP -> {
                    final var key = event.key();
                    if (Driver.INSTANCE.mainWindow.isMoveKey(KeyCodes.sdlScancodeToLwjgl(key.scancode())))
                        moveRequested |= key.down() && !key.repeat();
                    else input.keyChanged(key);
                }
                case SDLEvents.SDL_EVENT_TEXT_INPUT -> {
                    final String text = event.text()
                        .textString();
                    if (text != null) input.textEntered(text);
                }
                default -> {}
            }
        }
    }

    public void setUI(HostUI ui) {
        closeScreens();
        screenStack.pushUI(ui);
    }

    public void push(HostUI ui) {
        screenStack.pushUI(ui);
    }

    /** Closes the top screen as if the player closed it. The last screen is not popped. */
    public boolean pop() {
        if (screenStack.entries.size() <= 1) return false;
        screenStack.closeTop(true);
        return true;
    }

    public HostUI getCurrentUI() {
        if (screenStack.entries.isEmpty()) return null;
        return screenStack.top()
            .screen();
    }

    public int getScreenDepth() {
        return screenStack.entries.size();
    }

    public void resize(int width, int height) {
        MainThreadExec.runOnMainThread(() -> { SDLVideo.SDL_SetWindowSize(sdlPtr, width, height); });
        if (!screenStack.entries.isEmpty()) {
            screenStack.top()
                .requestResize();
        }
        restoreMcContext();
    }

    public void setTitle(String title) {
        MainThreadExec.runOnMainThread(() -> { SDLVideo.SDL_SetWindowTitle(sdlPtr, title); });
        restoreMcContext();
    }

    public void setClearColor(final float r, final float g, final float b, final float a) {
        renderer.setClearColor(r, g, b, a);
    }

    /** Packed {@code 0xAARRGGBB} variant of {@link #setClearColor(float, float, float, float)}. */
    public void setClearColor(final int argb) {
        renderer.setClearColor(argb);
    }

    public void setBackground(final @Nullable Runnable background) {
        renderer.setBackground(background);
    }

    /**
     * The client tick, as {@code Minecraft.runTick} runs the main window's screen: input, then {@code updateScreen}.
     * Input waits for the tick as in the main window, so a screen polling {@code Mouse.next()} while drawing (vanilla
     * lists scroll this way) gets the events that arrive between ticks.
     */
    public void update() {
        destroyIfDue();
        if (!isOpen() || screenStack.entries.isEmpty()) return;
        // lwjgl3ify pumps SDL at the end of the frame, so this tick sees the window's events as the main one sees its
        if (!pollInput()) return;
        final boolean receivesInput = screenStack.receivesInput();
        final boolean handled = screenStack.runAndCheck(s -> {
            if (receivesInput) input.deliverListenerEvents();
            else input.discardListenerEvents();
            ServerContainerMultiplexer.INSTANCE.gatedInput.handleInput(screenStack, s::handleInput);
            final GuiScreen screen = s.getGuiScreen();
            final boolean isShown = Minecraft.getMinecraft().currentScreen == screen && screenStack.screen() == screen;
            if (isShown && screenStack.receivesInput()) s.update();
        });
        if (handled && receivesInput && isOpen()) observers.inputHandled();
    }

    /** @param refreshRate in Hz, or 0 when SDL doesn't have the rate of the window's display */
    private record WindowState(int pixelWidth, int pixelHeight, boolean isVisible, int refreshRate) {}
}
