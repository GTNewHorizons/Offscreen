package com.sbancuz.offscreen.scope.container;

import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.inventory.Slot;

import org.lwjglx.input.Keyboard;
import org.lwjglx.input.Mouse;

import com.sbancuz.offscreen.mixins.early.GuiContainerAccessor;
import com.sbancuz.offscreen.window.ScreenPlace;

import cpw.mods.fml.client.registry.ClientRegistry;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;

/**
 * Input for a container that isn't open on the server is dropped. A press switches to the container, and is repeated
 * after the switch.
 */
@Lwjgl3Aware
public final class GatedViewInput {

    private static final int POINTER_DRIFT = 2;
    private static final int NO_SLOT = -1;

    private record HeldPress(ScreenPlace place, int button, int x, int y, int slotNumber) {}

    private final ServerContainerMultiplexer multiplexer;
    private final Minecraft mc = Minecraft.getMinecraft();
    private final KeyBinding refreshKey = new KeyBinding("key.offscreen.refresh", Keyboard.KEY_F6, "key.offscreen");
    private @Nullable HeldPress heldPress;

    public GatedViewInput(final ServerContainerMultiplexer multiplexer) {
        this.multiplexer = multiplexer;
    }

    public void register() {
        ClientRegistry.registerKeyBinding(refreshKey);
    }

    public void handleInput(final ScreenPlace place, final Runnable original) {
        if (place.receivesInput()) {
            repeatHeldPress(place);
            original.run();
            return;
        }

        // `Minecraft.runTick()` would handle the events that are left in the queue
        final GuiScreen screen = place.screen();
        while (Mouse.next()) {
            onMouseEvent(place);
            if (mc.currentScreen != screen) return;
        }
        while (Keyboard.next()) {
            onKeyEvent(place);
            if (mc.currentScreen != screen) return;
        }
    }

    /**
     * Queues the press as a mouse event, so mods that patch the input handling get the press too. The event has the
     * current pointer position, so a press is dropped when the pointer has left the slot.
     */
    private void repeatHeldPress(final ScreenPlace place) {
        final HeldPress press = heldPress;
        if (press == null || press.place != place || !place.isLive()) return;
        heldPress = null;
        // drop the events from before the switch
        while (Mouse.next()) continue;

        final GuiScreen screen = place.screen();
        final int x = guiX(screen, Mouse.getX());
        final int y = guiY(screen, Mouse.getY());
        final int slotNumber = slotNumberAt(screen, x, y);
        final boolean hasMoved = Math.abs(x - press.x) > POINTER_DRIFT || Math.abs(y - press.y) > POINTER_DRIFT;
        if (slotNumber != press.slotNumber || (slotNumber == NO_SLOT && hasMoved)) return;

        Mouse.addButtonEvent(press.button, true);
        if (!Mouse.isButtonDown(press.button)) Mouse.addButtonEvent(press.button, false);
    }

    private void onMouseEvent(final ScreenPlace place) {
        final GuiScreen screen = place.screen();
        final int x = guiX(screen, Mouse.getEventX());
        final int y = guiY(screen, Mouse.getEventY());
        final int button = Mouse.getEventButton();
        final boolean isPress = button >= 0 && Mouse.getEventButtonState();
        final ServerContainer c = place.gatingContainer();
        final boolean isOnBadge = isPress && multiplexer.overlay.isOnBadge(c, x, y);
        if (!isPress) return;
        if (multiplexer.isDegraded()) {
            multiplexer.reset();
            return;
        }
        if (isOnBadge) {
            refresh(c);
            return;
        }

        final HeldPress press = new HeldPress(place, button, x, y, slotNumberAt(screen, x, y));
        heldPress = press;
        multiplexer.switchTo(c, false, isReached -> { if (!isReached && heldPress == press) heldPress = null; });
    }

    private void onKeyEvent(final ScreenPlace place) {
        if (!Keyboard.getEventKeyState()) return;
        final int key = Keyboard.getEventKey();
        if (key == Keyboard.KEY_ESCAPE || key == mc.gameSettings.keyBindInventory.getKeyCode())
            multiplexer.onCloseScreen(true);
        else if (key == refreshKey.getKeyCode()) refresh(place.gatingContainer());
    }

    /**
     * The server sends the contents of a container when the container opens, so a refresh is a switch to {@code c} and
     * back.
     */
    private void refresh(final ServerContainer c) {
        final ServerContainer before = multiplexer.active();
        if (!multiplexer.isIdle() || c == before) return;
        if (!before.isReopenable()) {
            c.showHint(OverlayHint.REFRESH_WOULD_LOSE);
            return;
        }
        multiplexer.switchTo(
            c,
            false,
            isReached -> {
                if (isReached) multiplexer.runWhenIdle(() -> multiplexer.switchTo(before, false, isBack -> {}));
            });
    }

    private int slotNumberAt(@Nullable final GuiScreen screen, final int x, final int y) {
        if (!(screen instanceof GuiContainerAccessor gc)) return NO_SLOT;
        return gc.offscreen$getSlotAtPosition(x, y) instanceof Slot slot ? slot.slotNumber : NO_SLOT;
    }

    private int guiX(final GuiScreen screen, final int pixelX) {
        return pixelX * screen.width / Math.max(1, mc.displayWidth);
    }

    private int guiY(final GuiScreen screen, final int pixelY) {
        return screen.height - pixelY * screen.height / Math.max(1, mc.displayHeight) - 1;
    }
}
