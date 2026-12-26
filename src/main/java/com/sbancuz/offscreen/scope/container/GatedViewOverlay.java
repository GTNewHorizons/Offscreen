package com.sbancuz.offscreen.scope.container;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.util.StatCollector;

import org.lwjgl.opengl.GL11;

import com.sbancuz.offscreen.window.ScreenPlace;

import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;

@Lwjgl3Aware
public final class GatedViewOverlay {

    private final ServerContainerMultiplexer multiplexer;
    private final Minecraft mc = Minecraft.getMinecraft();

    public GatedViewOverlay(final ServerContainerMultiplexer multiplexer) {
        this.multiplexer = multiplexer;
    }

    public void draw(final ScreenPlace place, final int width, final int height) {
        final ServerContainer c = place.gatingContainer();
        if (c == null || !multiplexer.isInWorld()) return;
        final boolean isGated = !place.receivesInput();
        final OverlayHint hint = c.shownHint();
        if (!isGated && hint == null) return;

        GL11.glPushMatrix();
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT);
        GL11.glTranslatef(0f, 0f, 400f);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_DEPTH_TEST);

        if (isGated) drawBadge(c, width, height);
        if (hint != null) drawHint(hint, width);
        GL11.glPopAttrib();
        GL11.glPopMatrix();
    }

    public boolean isOnBadge(final ServerContainer c, final int x, final int y) {
        final int right = 10 + mc.fontRenderer.getStringWidth(badgeLabel(c));
        return y >= 2 && y < 14 && x >= 2 && x < right;
    }

    /** The cursor stack belongs to the open container. */
    public boolean drawsCursor(final GuiContainer screen) {
        if (!multiplexer.isInWorld()) return true;
        final ScreenPlace place = multiplexer.callerScope().place;
        final ServerContainer c = place.gatingContainer();
        return place.screen() != screen || c == null || c == multiplexer.active();
    }

    private String badgeLabel(final ServerContainer c) {
        if (multiplexer.isDegraded()) return StatCollector.translateToLocal("offscreen.container.status.unknown");
        final ContainerSwitch running = multiplexer.runningSwitch();
        if (c == multiplexer.active() || (running != null && running.target == c))
            return StatCollector.translateToLocal("offscreen.container.status.busy");
        if (c.isReopenable()) return StatCollector.translateToLocal("offscreen.container.status.snapshot");
        return StatCollector.translateToLocal("offscreen.container.status.paused");
    }

    private void drawBadge(final ServerContainer c, final int width, final int height) {
        final FontRenderer fr = mc.fontRenderer;
        final String label = badgeLabel(c);
        Gui.drawRect(0, 0, width, height, 0x60101018);
        Gui.drawRect(2, 2, 10 + fr.getStringWidth(label), 14, 0xC0000000);

        int color = 0xFFD080;
        if (multiplexer.isDegraded()) color = 0xFF5555;
        fr.drawStringWithShadow(label, 6, 4, color);
    }

    private void drawHint(final OverlayHint hint, final int width) {
        final FontRenderer fr = mc.fontRenderer;
        final String text = StatCollector.translateToLocal(hint.translationKey);
        final int w = fr.getStringWidth(text);
        final int x = (width - w) / 2;
        Gui.drawRect(x - 4, 18, x + w + 4, 30, 0xC0000000);
        fr.drawStringWithShadow(text, x, 20, 0xFF8080);
    }
}
