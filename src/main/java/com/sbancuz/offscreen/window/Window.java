package com.sbancuz.offscreen.window;

import java.util.function.Consumer;

import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.util.MathHelper;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_CommonEvent;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDL_MouseMotionEvent;
import org.lwjgl.system.MemoryUtil;
import org.lwjglx.input.KeyCodes;
import org.lwjglx.input.Mouse;

import com.gtnewhorizons.angelica.api.window.WindowSurface;
import com.gtnewhorizons.angelica.api.window.WindowSurfaces;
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
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import me.eigenraven.lwjgl3ify.client.MainThreadExec;

@Lwjgl3Aware
public final class Window {

    public static final int DEFAULT_WIDTH = 1280;
    public static final int DEFAULT_HEIGHT = 800;
    private static final int RING_CAPACITY = 256;

    @Getter
    private volatile int id;
    private long sdlPtr;
    private WindowSurface surface;

    @Getter
    private final String title;

    private final Renderer renderer = new Renderer();
    /** The lwjgl input the hosted screens read; SDL events are recorded into it as they are drained. */
    private final HostedInput input = new HostedInput(() -> sdlPtr);
    final WindowObservers observers = new WindowObservers();
    private final HostedStack screenStack = new HostedStack(this, input);

    @Getter
    private int pixelWidth = DEFAULT_WIDTH;
    @Getter
    private int pixelHeight = DEFAULT_HEIGHT;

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
        if (!WindowSurfaces.isSupported()) {
            Offscreen.LOG.error("[Offscreen] extra windows need a lwjgl3ify with SDL");
            abandonCreation();
            return;
        }

        final long windowFlags = WindowSurfaces.windowFlags() | SDLVideo.SDL_WINDOW_RESIZABLE
            | SDLVideo.SDL_WINDOW_HIDDEN;
        sdlPtr = MainThreadExec.runOnMainThread(() -> {
            final long created = SDLVideo.SDL_CreateWindow(title, DEFAULT_WIDTH, DEFAULT_HEIGHT, windowFlags);
            logFailure("SDL_CreateWindow", created != 0L);
            return created;
        });

        if (sdlPtr == 0L) {
            abandonCreation();
            return;
        }

        id = SDLVideo.SDL_GetWindowID(sdlPtr);

        try {
            surface = WindowSurfaces.open(sdlPtr);
        } catch (final IllegalStateException e) {
            Offscreen.LOG.error("[Offscreen] can't draw to the window", e);
            abandonCreation();
            return;
        }

        Driver.INSTANCE.trackWindow(this);
        MainThreadExec.runOnMainThread(() -> {
            logFailure("SDL_ShowWindow", SDLVideo.SDL_ShowWindow(sdlPtr));
            focusState = (SDLVideo.SDL_GetWindowFlags(sdlPtr) & SDLVideo.SDL_WINDOW_INPUT_FOCUS) != 0L;
        });
        pixelWidth = surface.width();
        pixelHeight = surface.height();
    }

    /** Call on the thread of the SDL call. SDL has a separate error for each thread. */
    private void logFailure(final String sdlFunction, final boolean succeeded) {
        if (!succeeded) Offscreen.LOG.error("[Offscreen] {} failed: {}", sdlFunction, sdlError());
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
        if (window != 0L) MainThreadExec.runOnMainThread(() -> { SDLVideo.SDL_DestroyWindow(window); });
        sdlPtr = 0L;
        freeRing();
        screenStack.modScopes.dispose();
    }

    /** The window and the framebuffer have to exist until the code of a running screen returns. */
    public void destroy() {
        if (sdlPtr == 0L) return;
        isDestroyPending = screenStack.isRunning();
        if (isDestroyPending) return;

        focusState = false;
        final long window = sdlPtr;
        surface.close();
        // deleting leaves no framebuffer bound, and something else can be drawing
        final int boundFramebuffer = GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING);
        renderer.dispose();
        screenStack.modScopes.dispose();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, boundFramebuffer);
        Driver.INSTANCE.removeWindow(this);
        MainThreadExec.runOnMainThread(() -> { SDLVideo.SDL_DestroyWindow(window); });
        freeRing();
        sdlPtr = 0L;
        try {
            screenStack.disposeAll();
        } finally {
            observers.closed();
        }
    }

    public static String sdlError() {
        return SDLError.SDL_GetError();
    }

    /** @deprecated Angelica reads the state of the window. */
    @Deprecated
    public void refreshWindowState() {}

    /** @deprecated Angelica presents the window. */
    @Deprecated
    public void onFrameSubmitted() {}

    /** @deprecated {@link #destroy} releases the window. */
    @Deprecated
    public void releaseClosedWindow() {}

    /** @deprecated Angelica waits where it has to. */
    @Deprecated
    public void awaitPresentation() {}

    public HostedStack stack() {
        return screenStack;
    }

    public void tryRenderFrame() {
        destroyIfDue();
        if (!isOpen()) return;
        surface.setVsync(OffscreenConfig.vsync);
        final int fpsLimit = focusState ? OffscreenConfig.focusedFps : OffscreenConfig.unfocusedFps;
        surface.setMaxFps(fpsLimit == OffscreenConfig.UNCAPPED_FPS ? 0 : fpsLimit);
        if (!surface.isReady()) return;

        renderFrame();
    }

    private void renderFrame() {
        pixelWidth = surface.width();
        pixelHeight = surface.height();

        final Minecraft mc = Minecraft.getMinecraft();

        final ScaledResolution resolution = new ScaledResolution(mc, pixelWidth, pixelHeight);
        guiWidth = resolution.getScaledWidth();
        guiHeight = resolution.getScaledHeight();

        if (screenStack.entries.isEmpty() || pixelWidth == 0 || pixelHeight == 0) return;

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

        surface.present(renderer.colorTexture(), renderer.width(), renderer.height());
    }

    /** Returns false after a close request, or after a request to move the top screen to the main window. */
    private boolean pollInput() {
        if (ringHead != ringTail) input.run(this::drainEvents);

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
    }

    public void setTitle(String title) {
        MainThreadExec.runOnMainThread(() -> { SDLVideo.SDL_SetWindowTitle(sdlPtr, title); });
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
}
