package com.sbancuz.offscreen.window;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.function.Consumer;

import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.gui.inventory.GuiInventory;

import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLInit;
import org.lwjgl.sdl.SDLKeyboard;
import org.lwjgl.sdl.SDLKeycode;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_CommonEvent;
import org.lwjgl.sdl.SDL_DisplayMode;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjglx.input.KeyCodes;
import org.lwjglx.input.Keyboard;
import org.lwjglx.input.Mouse;
import org.lwjglx.opengl.Display;

import com.sbancuz.offscreen.Offscreen;
import com.sbancuz.offscreen.api.HostUI;
import com.sbancuz.offscreen.api.UIRegistry;
import com.sbancuz.offscreen.config.OffscreenConfig;
import com.sbancuz.offscreen.core.Driver;
import com.sbancuz.offscreen.integration.vanilla.VanillaUI;
import com.sbancuz.offscreen.mixins.early.MinecraftAccessor;
import com.sbancuz.offscreen.window.input.HostedInput;

import lombok.Getter;
import lombok.Setter;
import lombok.SneakyThrows;
import me.eigenraven.lwjgl3ify.api.InputEvents;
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
    private final HostedInput input = new HostedInput();
    private final HostedStack screenStack = new HostedStack(input);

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

        MainThreadExec.runOnMainThread(() -> logFailure("SDL_StartTextInput", SDLKeyboard.SDL_StartTextInput(sdlPtr)));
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
        return sdlPtr != 0L;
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

    public void destroy() {
        if (sdlPtr == 0L) return;
        MainThreadExec.runOnMainThread(() -> {
            SDLKeyboard.SDL_StopTextInput(sdlPtr);
            SDLVideo.SDL_HideWindow(sdlPtr);
        });
        restoreMcContext();
        presentPath.awaitPresentation();
        renderer.resetGLContext();
        Driver.INSTANCE.removeWindow(this);
        closedSdlPtr = sdlPtr;
        sdlPtr = 0L;
        disposeStack();
    }

    public void onFrameSubmitted() {
        if (isOpen()) presentPath.onFrameSubmitted();
    }

    /** Call at the end of a frame. */
    public void releaseClosedWindow() {
        // detach() on Metal reads SDL's submitted command buffers without a lock. An upload that Angelica submits from
        // another thread during a frame can race with the read. Before a frame ends, Angelica submits the uploads of
        // the render thread
        MainThreadExec.runOnMainThread(() -> {
            presentPath.detach(closedSdlPtr);
            SDLVideo.SDL_DestroyWindow(closedSdlPtr);
        });
        closedSdlPtr = 0L;
        restoreMcContext();
        freeRing();
    }

    public void awaitPresentation() {
        if (isOpen()) presentPath.awaitPresentation();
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

    /** Pushes the entry for {@code s}; every screen has a host UI, vanilla's at least. */
    public HostedScreen<?> pushScreen(final GuiScreen s) {
        final HostedScreen<?> e = new HostedScreen<>(hostFor(s));
        screenStack.pushEntry(e);
        return e;
    }

    private HostUI hostFor(final GuiScreen s) {
        if (UIRegistry.resolve(s) instanceof HostUI ui) return ui;
        return new VanillaUI(s);
    }

    public void tryRenderFrame() {
        final WindowState state = windowState;
        if (!isOpen() || !state.isVisible()) return;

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
        if (screenStack.isEmpty()) return;

        if (!pollInput()) return;

        renderer.beginFrame(pixelWidth, pixelHeight, guiWidth, guiHeight);
        try {
            final long now = System.currentTimeMillis();
            final float partialTicks = ((MinecraftAccessor) mc).getTimer().renderPartialTicks;

            screenStack.runScoped(pixelWidth, pixelHeight, s -> {
                if (s.needsResize(guiWidth, guiHeight)) {
                    s.resize(guiWidth, guiHeight);
                }
                s.draw(mc, mouseX, mouseY, partialTicks, now);
            });
        } finally {
            renderer.endFrame(mc);
        }

        presentPath.present(sdlPtr, renderer, pixelWidth, pixelHeight);
        destroyIfEmpty();
    }

    /** Returns false after a close request, or after a request to move the top screen to the main window. */
    private boolean pollInput() {
        input.record(this::drainEvents);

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

    /** The close button: every screen closes top-down as if the player closed it, then the window goes. */
    public void close() {
        for (int remaining = screenStack.size(); remaining > 0 && !screenStack.isEmpty(); remaining--) {
            screenStack.closeTop(pixelWidth, pixelHeight);
        }
        destroy();
    }

    /**
     * Runs {@code action} as the window's own screen runs: inside its scopes, so {@code mc.currentScreen}, lwjgl's
     * input and the display size are the window's. For code reaching a hosted screen from outside it, such as
     * commands, keybinds or links. Client thread only; false when the window shows nothing.
     */
    public boolean runInScope(final Consumer<HostUI> action) {
        if (!isOpen() || screenStack.isEmpty()) return false;
        screenStack.runScoped(pixelWidth, pixelHeight, s -> action.accept(s.screen()));
        destroyIfEmpty();
        return true;
    }

    /** A window whose last screen closed itself goes, as the main window shows the game again. */
    private void destroyIfEmpty() {
        if (isOpen() && screenStack.isEmpty()) destroy();
    }

    /** Whether the window has keyboard focus. */
    public boolean isFocused() {
        return focusState;
    }

    public void capture(final long eventPtr) {
        MemoryUtil.memCopy(eventPtr, ring.address(ringTail), SDL_Event.SIZEOF);
        ringTail = (ringTail + 1) % RING_CAPACITY;
        if (ringTail == ringHead) {
            ringHead = (ringHead + 1) % RING_CAPACITY;
        }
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
                    final int pixelX = (int) motion.x(), pixelY = pixelHeight - 1 - (int) motion.y();
                    input.pointerMoved(pixelX, pixelY);
                    mouseX = pixelX * guiWidth / pixelWidth;
                    mouseY = guiHeight - pixelY * guiHeight / pixelHeight - 1;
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
                case SDLEvents.SDL_EVENT_WINDOW_CLOSE_REQUESTED -> closeRequested = true;
                // SDL releases the held keys itself; a drag would never see its button come up
                case SDLEvents.SDL_EVENT_WINDOW_FOCUS_LOST -> input.releaseButtons();
                case SDLEvents.SDL_EVENT_KEY_DOWN, SDLEvents.SDL_EVENT_KEY_UP -> {
                    final var key = event.key();
                    if (key.repeat() && !key.down()) break;
                    final int sdlKeyCode = key.key();
                    final int sdlScanCode = key.scancode();
                    final int lwjglKey = KeyCodes.sdlKeycodeToLwjgl(sdlKeyCode);
                    // Use sdlKeyCode directly for char (respects layout, avoids scancode->keycode roundtrip
                    // which can be off by one if struct layout mismatches). PlanNH does the same
                    // scancode->keycode via SDL_GetKeyFromScancode, but we keep both for comparison
                    // and prefer sdlKeyCode when it is printable.
                    final int rawKeyCode = SDLKeyboard.SDL_GetKeyFromScancode(sdlScanCode, key.mod(), false);
                    char c = Character.MIN_VALUE;
                    int charSource;
                    // Prefer sdlKeyCode if it is printable, else fall back to raw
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
                        // Debug aid for a->s shift: log mismatches between scancode-derived and keycode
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
                    if (Driver.INSTANCE.mainWindow.isMoveKey(scanKey)) {
                        moveRequested |= key.down() && !key.repeat();
                        break;
                    }
                    final InputEvents.KeyAction action = !key.down() ? InputEvents.KeyAction.RELEASED
                        : key.repeat() ? InputEvents.KeyAction.REPEATED : InputEvents.KeyAction.PRESSED;
                    final Keyboard.KeyState state = !key.down() ? Keyboard.KeyState.RELEASE
                        : key.repeat() ? Keyboard.KeyState.REPEAT : Keyboard.KeyState.PRESS;
                    input.keyChanged(
                        new InputEvents.KeyEvent(
                            lwjglKey,
                            scanKey,
                            sdlKeyCode,
                            sdlScanCode,
                            rawKeyCode,
                            action,
                            key.mod(),
                            0L),
                        new Keyboard.KeyEvent(scanKey, lwjglKey, c, state, System.nanoTime()));

                    if (focusState) {
                        final ByteBuffer keyArray = Keyboard.sdlKeyPressedArray;
                        if (keyArray != null && sdlScanCode > 0 && sdlScanCode < keyArray.limit()) {
                            keyArray.put(sdlScanCode, (byte) (key.down() ? 1 : 0));
                        }
                    }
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
        if (ui.getGuiScreen() instanceof GuiInventory) {
            Offscreen.LOG.error("[Offscreen] Inventories are not supported in a separate window");

            destroy();
            return;
        }
        disposeStack();
        screenStack.push(new HostedScreen<>(ui));
    }

    public void push(HostUI ui) {
        screenStack.push(new HostedScreen<>(ui));
    }

    public boolean pop() {
        if (screenStack.size() <= 1) return false;
        final HostedScreen<?> popped = screenStack.pop();
        popped.dispose();
        if (!screenStack.isEmpty()) {
            screenStack.top()
                .requestResize();
        }
        return true;
    }

    public HostUI getCurrentUI() {
        if (screenStack.isEmpty()) return null;
        return screenStack.top()
            .screen();
    }

    public int getScreenDepth() {
        return screenStack.size();
    }

    public void resize(int width, int height) {
        MainThreadExec.runOnMainThread(() -> { SDLVideo.SDL_SetWindowSize(sdlPtr, width, height); });
        if (!screenStack.isEmpty()) {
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
        if (!isOpen() || screenStack.isEmpty()) return;
        // lwjgl3ify pumps SDL at the end of the frame, so this tick sees the window's events as the main one sees its
        if (!pollInput()) return;
        screenStack.runScoped(pixelWidth, pixelHeight, s -> {
            input.deliverListenerEvents();
            s.handleInput();
            s.update();
        });
        destroyIfEmpty();
    }

    /** Disposes every hosted UI top-down. Owners guard against reentry. */
    private void disposeStack() {
        while (!screenStack.isEmpty()) {
            screenStack.pop()
                .dispose();
        }
    }

    /** @param refreshRate in Hz, or 0 when SDL doesn't have the rate of the window's display */
    private record WindowState(int pixelWidth, int pixelHeight, boolean isVisible, int refreshRate) {}
}
