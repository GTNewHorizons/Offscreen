package com.sbancuz.offscreen.window;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;

import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.shader.Framebuffer;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.EXTFramebufferObject;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;

import com.sbancuz.offscreen.api.WindowFrame;
import com.sbancuz.offscreen.mixins.early.MinecraftAccessor;

import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;

@Lwjgl3Aware
public final class Renderer implements WindowFrame {

    /**
     * {@code Minecraft.getFramebuffer()} returns it while the window is drawn. NEI and other mods bind Minecraft's
     * framebuffer again after drawing to a texture.
     */
    private Framebuffer target;

    private Framebuffer savedFramebuffer;
    private int savedFbo;
    private final float[] savedClearColor = new float[4];
    private final ByteBuffer savedColorMask = BufferUtils.createByteBuffer(4);

    private float clearR = 0.08f;
    private float clearG = 0.09f;
    private float clearB = 0.11f;
    private float clearA = 1f;

    private @Nullable Runnable background;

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
        final Minecraft mc = Minecraft.getMinecraft();
        savedFramebuffer = mc.getFramebuffer();
        savedFbo = GL11.glGetInteger(EXTFramebufferObject.GL_FRAMEBUFFER_BINDING_EXT);
        GL11.glGetFloatv(GL11.GL_COLOR_CLEAR_VALUE, savedClearColor);
        GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, savedColorMask);
        try {
            if (target == null) target = new Framebuffer(width, height, true);
            else if (target.framebufferWidth != width || target.framebufferHeight != height)
                target.createBindFramebuffer(width, height);
            ((MinecraftAccessor) mc).setFramebuffer(target);
            setUpTarget(width, height, guiWidth, guiHeight);
        } catch (final RuntimeException | Error e) {
            restoreMcState();
            throw e;
        }
    }

    private void setUpTarget(final int width, final int height, final int guiWidth, final int guiHeight) {
        bindTarget();
        GL11.glViewport(0, 0, width, height);
        GL11.glColorMask(true, true, true, true);
        GL11.glClearColor(clearR, clearG, clearB, clearA);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_STENCIL_BUFFER_BIT);

        if (background != null) {
            background.run();
        }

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
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, target.framebufferObject);
    }

    public void endFrame(final Minecraft mc) {
        restoreMcState();
        GL11.glViewport(0, 0, mc.displayWidth, mc.displayHeight);
        mc.entityRenderer.setupOverlayRendering();
    }

    private void restoreMcState() {
        ((MinecraftAccessor) Minecraft.getMinecraft()).setFramebuffer(savedFramebuffer);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, savedFbo);
        GL11.glColorMask(
            savedColorMask.get(0) != 0,
            savedColorMask.get(1) != 0,
            savedColorMask.get(2) != 0,
            savedColorMask.get(3) != 0);
        GL11.glClearColor(savedClearColor[0], savedClearColor[1], savedClearColor[2], savedClearColor[3]);
    }

    public int colorTexture() {
        return target.framebufferTexture;
    }

    @Override
    public int width() {
        return target.framebufferWidth;
    }

    @Override
    public int height() {
        return target.framebufferHeight;
    }

    @Override
    public int[] readPixels() {
        final int width = target.framebufferWidth;
        final int height = target.framebufferHeight;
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

    public void dispose() {
        if (target != null) target.deleteFramebuffer();
    }
}
