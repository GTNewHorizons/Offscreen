package com.sbancuz.offscreen.window;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.concurrent.TimeUnit;

import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.EXTFramebufferObject;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;

import com.gtnewhorizons.angelica.glsm.GLStateManager;
import com.gtnewhorizons.angelica.glsm.states.ColorMask;
import com.sbancuz.offscreen.Offscreen;
import com.sbancuz.offscreen.api.WindowFrame;
import com.sbancuz.offscreen.config.OffscreenConfig;

import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;

@Lwjgl3Aware
public final class Renderer implements WindowFrame {

    private int targetFps = OffscreenConfig.focusedFps;
    private long frameNanos = TimeUnit.SECONDS.toNanos(1) / targetFps;
    private long nextFrameNanos = System.nanoTime();

    private final int colorInternalFormat;

    private int framebuffer;
    private int colorTexture;
    private int depthStencilBuffer;
    private long targetGeneration;

    private int bufferWidth = -1;
    private int bufferHeight = -1;

    private int savedFbo;
    private final float[] savedClearColor = new float[4];
    private final ColorMask savedColorMask = new ColorMask();

    private float clearR = 0.08f;
    private float clearG = 0.09f;
    private float clearB = 0.11f;
    private float clearA = 1f;

    private @Nullable Runnable background;

    public Renderer(final int colorInternalFormat) {
        this.colorInternalFormat = colorInternalFormat;
    }

    public boolean isTimeToRender() {
        return System.nanoTime() - nextFrameNanos >= 0;
    }

    public void scheduleNextFrame() {
        final long now = System.nanoTime();
        // `now + frameNanos` would drop about every second frame when the main window runs at the target rate
        nextFrameNanos = now - nextFrameNanos > frameNanos ? now : nextFrameNanos + frameNanos;
    }

    public void setTargetFps(final int fps) {
        if (targetFps == fps) return;
        targetFps = fps;
        frameNanos = TimeUnit.SECONDS.toNanos(1) / fps;
        nextFrameNanos = System.nanoTime();
    }

    public void setClearColor(final float r, final float g, final float b, final float a) {
        clearR = r;
        clearG = g;
        clearB = b;
        clearA = a;
    }

    /** Packed {@code 0xAARRGGBB} variant of {@link #setClearColor(float, float, float, float)}. */
    public void setClearColor(final int argb) {
        setClearColor(
            ((argb >> 16) & 0xFF) / 255f,
            ((argb >> 8) & 0xFF) / 255f,
            (argb & 0xFF) / 255f,
            ((argb >>> 24) & 0xFF) / 255f);
    }

    public void setBackground(final @Nullable Runnable background) {
        this.background = background;
    }

    public void beginFrame(final int width, final int height, final int guiWidth, final int guiHeight) {
        savedFbo = GL11.glGetInteger(EXTFramebufferObject.GL_FRAMEBUFFER_BINDING_EXT);
        GL11.glGetFloatv(GL11.GL_COLOR_CLEAR_VALUE, savedClearColor);
        // Angelica before 2.2.60 doesn't redirect GL11.glGetBooleanv(), and the raw call crashes on SDL GPU
        savedColorMask.set(GLStateManager.ctx().colorMask);
        try {
            setUpTarget(width, height, guiWidth, guiHeight);
        } catch (final RuntimeException | Error e) {
            restoreMcState();
            throw e;
        }
    }

    private void setUpTarget(final int width, final int height, final int guiWidth, final int guiHeight) {
        bindTarget();
        GL11.glViewport(0, 0, width, height);
        GL11.glClearColor(clearR, clearG, clearB, clearA);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_STENCIL_BUFFER_BIT);

        if (background != null) {
            background.run();
        }

        GL11.glColorMask(true, true, true, false);

        // ModularUI2 disables the depth test after a screen of the main window. The back of a player model covers the
        // front when the test is disabled
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(1f, 1f, 1f, 1f);

        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glLoadIdentity();
        GL11.glOrtho(0, guiWidth, guiHeight, 0, 1000D, 3000D);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glLoadIdentity();

        GL11.glTranslatef(0f, 0f, -2000f);
    }

    public void bindTarget() {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
    }

    public void endFrame(final Minecraft mc) {
        restoreMcState();
        GL11.glViewport(0, 0, mc.displayWidth, mc.displayHeight);
        mc.entityRenderer.setupOverlayRendering();
    }

    private void restoreMcState() {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, savedFbo);
        GL11.glColorMask(savedColorMask.red, savedColorMask.green, savedColorMask.blue, savedColorMask.alpha);
        GL11.glClearColor(savedClearColor[0], savedClearColor[1], savedClearColor[2], savedClearColor[3]);
    }

    public boolean hasTarget() {
        return framebuffer != 0;
    }

    public int framebuffer() {
        return framebuffer;
    }

    public int colorTexture() {
        return colorTexture;
    }

    @Override
    public int width() {
        return bufferWidth;
    }

    @Override
    public int height() {
        return bufferHeight;
    }

    @Override
    public int[] readPixels() {
        final int width = bufferWidth;
        final int height = bufferHeight;
        final IntBuffer buffer = BufferUtils.createIntBuffer(width * height);
        // Also saves the pixel pack buffer binding
        GL11.glPushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT);
        try {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 4);
            GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_ROWS, 0);
            GL11.glPixelStorei(GL11.GL_PACK_SKIP_PIXELS, 0);
            GL11.glPixelStorei(GL11.GL_PACK_SWAP_BYTES, GL11.GL_FALSE);
            GL11.glReadPixels(0, 0, width, height, GL12.GL_BGRA, GL12.GL_UNSIGNED_INT_8_8_8_8_REV, buffer);
        } finally {
            GL11.glPopClientAttrib();
        }

        final int[] pixels = new int[width * height];
        // OpenGL's first row is the bottom one
        for (int y = height - 1; y >= 0; y--) {
            buffer.get(pixels, y * width, width);
        }
        for (int i = 0; i < pixels.length; i++) {
            pixels[i] |= 0xFF000000;
        }
        return pixels;
    }

    public long targetGeneration() {
        return targetGeneration;
    }

    public boolean ensureCorrectSize(int width, int height) {
        if (bufferWidth == width && bufferHeight == height && framebuffer != 0) return true;
        resetGLContext();

        bufferWidth = width;
        bufferHeight = height;

        final int fboToRestore = GL11.glGetInteger(EXTFramebufferObject.GL_FRAMEBUFFER_BINDING_EXT);
        colorTexture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, colorTexture);
        GL11.glTexImage2D(
            GL11.GL_TEXTURE_2D,
            0,
            colorInternalFormat,
            width,
            height,
            0,
            GL12.GL_BGRA,
            GL11.GL_UNSIGNED_BYTE,
            (ByteBuffer) null);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);

        framebuffer = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        GL30.glFramebufferTexture2D(
            GL30.GL_FRAMEBUFFER,
            GL30.GL_COLOR_ATTACHMENT0,
            GL11.GL_TEXTURE_2D,
            colorTexture,
            0);
        depthStencilBuffer = GL30.glGenRenderbuffers();
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, depthStencilBuffer);
        GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL30.GL_DEPTH24_STENCIL8, width, height);
        GL30.glFramebufferRenderbuffer(
            GL30.GL_FRAMEBUFFER,
            GL30.GL_DEPTH_STENCIL_ATTACHMENT,
            GL30.GL_RENDERBUFFER,
            depthStencilBuffer);
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, 0);

        final int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            Offscreen.LOG.error("[Offscreen] offscreen framebuffer incomplete: {}", status);
            resetGLContext();
            return false;
        }

        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fboToRestore);
        return true;
    }

    public void resetGLContext() {
        targetGeneration++;
        if (framebuffer != 0) {
            GL30.glDeleteFramebuffers(framebuffer);
            framebuffer = 0;
        }
        if (colorTexture != 0) {
            GL11.glDeleteTextures(colorTexture);
            colorTexture = 0;
        }
        if (depthStencilBuffer != 0) {
            GL30.glDeleteRenderbuffers(depthStencilBuffer);
            depthStencilBuffer = 0;
        }
        bufferWidth = -1;
        bufferHeight = -1;
    }
}
