package com.sbancuz.offscreen.window;

import net.minecraft.client.shader.Framebuffer;

/**
 * {@code Minecraft.getFramebuffer()} returns a {@link WindowFramebuffer} while a hosted window is drawn. NEI and other
 * mods bind Minecraft's framebuffer again after drawing to a texture.
 */
final class WindowFramebuffer extends Framebuffer {

    WindowFramebuffer() {
        super(0, 0, true);
    }

    /** {@link Renderer} creates the texture in the format of the window's {@link PresentPath}. */
    @Override
    public void createBindFramebuffer(final int width, final int height) {}
}
