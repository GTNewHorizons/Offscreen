package com.sbancuz.offscreen.window;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.function.Consumer;

import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.gui.inventory.GuiInventory;

import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDLInit;
import org.lwjgl.sdl.SDLVideo;
import org.lwjglx.input.Mouse;
import org.lwjglx.opengl.ContextGL;
import org.lwjglx.opengl.Display;
import org.lwjglx.opengl.DrawableGL;

import com.sbancuz.offscreen.Offscreen;
import com.sbancuz.offscreen.api.HostUI;
import com.sbancuz.offscreen.api.UIRegistry;
import com.sbancuz.offscreen.core.Driver;
import com.sbancuz.offscreen.integration.vanilla.VanillaUI;
import com.sbancuz.offscreen.mixins.early.MinecraftAccessor;

import lombok.Getter;
import lombok.SneakyThrows;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import me.eigenraven.lwjgl3ify.client.MainThreadExec;

@Lwjgl3Aware
public final class Window {

    public static final int DEFAULT_WIDTH = 1280;
    public static final int DEFAULT_HEIGHT = 800;

    @Getter
    private volatile int id;
    private long sdlPtr;
    private ContextGL sharedContext;

    @Getter
    private final String title;

    private final Renderer renderer = new Renderer();
    private final HostedWindowInput input = HostedWindowInput.create();
    private final HostedStack screenStack = new HostedStack(input);

    @Getter
    private int pixelWidth = DEFAULT_WIDTH;
    @Getter
    private int pixelHeight = DEFAULT_HEIGHT;

    private int guiWidth = 0;
    private int guiHeight = 0;

    /** The screen's {@code handleInput()} reads the key events, so {@link #update()} polls the move key. */
    private boolean wasMoveKeyDown, isMoveRequested;

    public Window(final String title) {
        this.title = title;

        if (!MainThreadExec.runOnMainThread(() -> SDLInit.SDL_Init(SDLInit.SDL_INIT_VIDEO))) {
            Offscreen.LOG.error("[Offscreen] SDL_Init failed: {}", sdlError());
            return;
        }

        Display.glContextMutex.lock();
        try {
            if (!(Display.getDrawable() instanceof DrawableGL drawable)) {
                Offscreen.LOG.error(
                    "[Offscreen] unexpected drawable type {}",
                    Display.getDrawable()
                        .getClass());
                return;
            }
            sharedContext = drawable.createSharedContext();
        } finally {
            Display.glContextMutex.unlock();
        }

        restoreMcContext();

        sdlPtr = MainThreadExec.runOnMainThread(
            () -> SDLVideo.SDL_CreateWindow(
                title,
                DEFAULT_WIDTH,
                DEFAULT_HEIGHT,
                SDLVideo.SDL_WINDOW_OPENGL | SDLVideo.SDL_WINDOW_RESIZABLE | SDLVideo.SDL_WINDOW_HIDDEN));
        restoreMcContext();

        if (sdlPtr == 0L) {
            Offscreen.LOG.error("[Offscreen] SDL_CreateWindow failed: {}", sdlError());
            return;
        }

        id = SDLVideo.SDL_GetWindowID(sdlPtr);
        input.register(sdlPtr);

        if (!SDLVideo.SDL_GL_MakeCurrent(sdlPtr, sharedContext.sdlContext)) {
            Offscreen.LOG.error("[Offscreen] SDL_GL_MakeCurrent failed: {}", sdlError());
            return;
        }
        SDLVideo.SDL_GL_SetSwapInterval(0);
        restoreMcContext();

        probeDrawableSize();

        Driver.INSTANCE.trackWindow(this);
        MainThreadExec.runOnMainThread(() -> {
            if (!SDLVideo.SDL_ShowWindow(sdlPtr)) {
                Offscreen.LOG.warn("[Offscreen] SDL_ShowWindow failed: {}", sdlError());
            }
        });
        restoreMcContext();
    }

    public boolean isOpen() {
        return sdlPtr != 0L;
    }

    public void destroy() {
        if (sdlPtr == 0L) return;
        input.unregister();
        renderer.awaitPresentation();
        renderer.resetGLContext();
        MainThreadExec.runOnMainThread(() -> {
            sharedContext.destroy();
            SDLVideo.SDL_DestroyWindow(sdlPtr);
        });
        sharedContext = null;
        sdlPtr = 0L;
        restoreMcContext();
        Driver.INSTANCE.removeWindow(this);
        disposeStack();
    }

    public static String sdlError() {
        return SDLError.SDL_GetError();
    }

    @SneakyThrows
    static void restoreMcContext() {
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
        if (!isOpen()) return;
        renderer.setFocused(input.isFocused());
        if (!renderer.isTimeToRender()) return;

        try {
            renderFrame();
        } finally {
            restoreMcContext();
        }
    }

    private void renderFrame() {
        renderer.awaitPresentation();
        probeDrawableSize();

        final Minecraft mc = Minecraft.getMinecraft();

        final ScaledResolution resolution = new ScaledResolution(mc, pixelWidth, pixelHeight);
        guiWidth = resolution.getScaledWidth();
        guiHeight = resolution.getScaledHeight();

        if (!renderer.ensureCorrectSize(pixelWidth, pixelHeight)) return;
        if (screenStack.isEmpty()) return;

        input.pollEvents();
        renderer.beginFrame(pixelWidth, pixelHeight, guiWidth, guiHeight);
        try {
            final long now = System.currentTimeMillis();
            final float partialTicks = ((MinecraftAccessor) mc).getTimer().renderPartialTicks;

            screenStack.runScoped(pixelWidth, pixelHeight, s -> {
                if (s.needsResize(guiWidth, guiHeight)) {
                    s.resize(guiWidth, guiHeight);
                }
                // `GuiScreen.handleMouseInput()` converts lwjgl's y-up pixel the same way
                final int mouseX = Mouse.getX() * guiWidth / pixelWidth;
                final int mouseY = guiHeight - Mouse.getY() * guiHeight / pixelHeight - 1;
                s.draw(mc, mouseX, mouseY, partialTicks, now);
            });
        } finally {
            renderer.endFrame(mc);
        }

        renderer.present(sdlPtr, sharedContext, pixelWidth, pixelHeight);
        destroyIfEmpty();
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

    public boolean isFocused() {
        return input.isFocused();
    }

    private final IntBuffer wPtr = ByteBuffer.allocateDirect(4)
        .order(ByteOrder.nativeOrder())
        .asIntBuffer();
    private final IntBuffer hPtr = ByteBuffer.allocateDirect(4)
        .order(ByteOrder.nativeOrder())
        .asIntBuffer();

    private void probeDrawableSize() {
        if (!MainThreadExec.runOnMainThread(() -> SDLVideo.SDL_GetWindowSizeInPixels(sdlPtr, wPtr, hPtr))) {
            return;
        }
        pixelWidth = wPtr.get(0);
        pixelHeight = hPtr.get(0);
        restoreMcContext();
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
        probeDrawableSize();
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
        input.pollEvents();
        if (input.isCloseRequested()) {
            close();
            return;
        }

        screenStack.runScoped(pixelWidth, pixelHeight, s -> {
            input.deliverEvents();
            s.handleInput();
            s.update();

            final boolean isMoveKeyDown = Driver.INSTANCE.mainWindow.isMoveKeyDown();
            isMoveRequested |= isMoveKeyDown && !wasMoveKeyDown;
            wasMoveKeyDown = isMoveKeyDown;
        });

        if (isMoveRequested) {
            isMoveRequested = false;
            Driver.INSTANCE.mainWindow.moveFromWindow(this);
        }
        destroyIfEmpty();
    }

    /** Disposes every hosted UI top-down. Owners guard against reentry. */
    private void disposeStack() {
        while (!screenStack.isEmpty()) {
            screenStack.pop()
                .dispose();
        }
    }
}
