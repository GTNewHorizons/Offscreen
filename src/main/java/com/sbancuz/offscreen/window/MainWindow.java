package com.sbancuz.offscreen.window;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;

import javax.annotation.Nullable;

import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.util.ChatComponentTranslation;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.IChatComponent;
import net.minecraftforge.client.event.GuiScreenEvent;

import org.lwjglx.input.Keyboard;
import org.lwjglx.opengl.Display;

import com.sbancuz.offscreen.ClientProxy;
import com.sbancuz.offscreen.config.ContainerProtocolConfig;
import com.sbancuz.offscreen.scope.Scope;
import com.sbancuz.offscreen.scope.ScreenScope;
import com.sbancuz.offscreen.scope.container.Caller;
import com.sbancuz.offscreen.scope.container.CallerScope;
import com.sbancuz.offscreen.scope.container.ContainerAdapter;
import com.sbancuz.offscreen.scope.container.ServerContainer;

import cpw.mods.fml.common.eventhandler.EventPriority;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import me.eigenraven.lwjgl3ify.api.Lwjgl3Aware;
import me.eigenraven.lwjgl3ify.client.TextFieldHandler;

@Lwjgl3Aware
public final class MainWindow extends ScreenPlace {

    /** The outermost scope that replaced Minecraft's GUI globals, or null. */
    public @Nullable ScreenScope borrower;
    /** The mod scopes of the hosted window whose code runs, or null. */
    public @Nullable Scope enteredModScopes;
    /** The container screen under a screen without a container. */
    public @Nullable GuiScreen covered;
    /** The screen in any window that last moved the button. */
    public final Map<GuiButton, WeakReference<GuiScreen>> lastScreens = new WeakHashMap<>();

    /** The key is polled, because the screen's input handling drains the key events. */
    private boolean wasMoveKeyDown, isMovePending;
    private boolean hadScreen, wasInactive;

    public boolean isMoveKey(final int keyCode) {
        return keyCode == ClientProxy.moveKey.getKeyCode();
    }

    @Override
    public @Nullable GuiScreen screen() {
        return borrower == null ? mc.currentScreen : borrower.mainScreen();
    }

    @Override
    public @Nullable GuiScreen screenOf(final ServerContainer c) {
        if (multiplexer.containerOf(screen()) == c) return screen();
        return multiplexer.containerOf(covered) == c ? covered : null;
    }

    @Override
    public @Nullable ServerContainer gatingContainer() {
        final ServerContainer own = multiplexer.containerOf(screen());
        return own != null ? own : multiplexer.containerOf(covered);
    }

    private boolean isFree(@Nullable final GuiScreen screen) {
        return screen != null && multiplexer.containerOf(screen) == null;
    }

    public void onHandleInput(final GuiScreen screen, final Runnable original) {
        if (isForeign(screen)) {
            original.run();
            return;
        }
        final boolean isMoving = isMovePending;
        isMovePending = false;
        if (isMoving && moveToNewWindow()) return;
        if (multiplexer.isTracking()) runAsGui(() -> multiplexer.gatedInput.handleInput(this, original));
        else original.run();
    }

    /** A paused container is a snapshot, so the screen isn't updated. */
    public void onUpdateScreen(final GuiScreen screen, final Runnable original) {
        if (isForeign(screen) || !multiplexer.isTracking()) original.run();
        else if (receivesInput()) runAsGui(original);
    }

    private boolean isForeign(final GuiScreen screen) {
        return borrower != null || screen != mc.currentScreen || !multiplexer.isInWorld();
    }

    private void runAsGui(final Runnable body) {
        final GuiScreen before = mc.currentScreen;
        final CallerScope caller = new CallerScope(multiplexer, Caller.GUI, this);
        caller.run(body);
        if (caller.closedWithoutPacket && before == screen()) closeTop(false);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onDrawScreenPost(final GuiScreenEvent.DrawScreenEvent.Post event) {
        if (isForeign(event.gui)) return;
        final int key = ClientProxy.moveKey.getKeyCode();
        final boolean isDown = Display.isActive() && key > 0 && Keyboard.isKeyDown(key);
        isMovePending |= isDown && !wasMoveKeyDown;
        wasMoveKeyDown = isDown;
        multiplexer.overlay.draw(this, event.gui.width, event.gui.height);
    }

    private boolean moveToNewWindow() {
        multiplexer.takeOver();
        final boolean isUntracked = multiplexer.hasGivenUp() && mc.currentScreen instanceof GuiContainer;
        final boolean isAllowed = gatingContainer() == null || ContainerProtocolConfig.allowMovingInventories;
        if (isUntracked || !isAllowed) {
            final IChatComponent refusal = new ChatComponentTranslation("offscreen.chat.moving_inventories_disabled");
            refusal.getChatStyle()
                .setColor(EnumChatFormatting.RED);
            mc.thePlayer.addChatMessage(refusal);
            return false;
        }

        final GuiScreen moved = mc.currentScreen;
        if (multiplexer.runningSwitch() != null) return false;
        final Window window = new Window(
            moved.getClass()
                .getSimpleName());
        if (!window.isOpen()) return false;

        final GuiScreen under = covered;
        covered = null;
        mc.currentScreen = null;
        TextFieldHandler.resetTextInput();
        syncOpenContainer();
        if (under != null) moveTo(window, under);
        moveTo(window, moved);

        if (Display.isActive() && !mc.inGameHasFocus) mc.setIngameFocus();
        restoreIngameFocus();
        return true;
    }

    private void moveTo(final Window window, final GuiScreen screen) {
        for (final ContainerAdapter adapter : multiplexer.adapters()) adapter.detachFromMainWindow(screen);
        window.stack()
            .pushScreen(screen);
    }

    public void moveFromWindow(final Window window) {
        final boolean isBusy = borrower != null || multiplexer.runningSwitch() != null || !multiplexer.isInWorld();
        if (isBusy || screen() != null) return;
        final HostedStack stack = window.stack();
        final List<HostedScreen<?>> moving = stack.takeTop();

        for (final HostedScreen<?> hosted : moving) {
            final GuiScreen before = mc.currentScreen;
            changeScreen(hosted.getGuiScreen());
            if (mc.currentScreen != hosted.getGuiScreen()) {
                // a listener of `GuiOpenEvent` has canceled the change
                changeScreen(null);
                covered = null;
                stack.putBack(moving);
                return;
            }
            onScreenChanged(before);
        }
        if (stack.entries.isEmpty()) window.destroy();
    }

    public void changeScreen(@Nullable final GuiScreen next) {
        final Runnable change = () -> {
            mc.displayGuiScreen(next);
            syncOpenContainer();
        };
        new CallerScope(multiplexer, Caller.MAIN_SCREEN_CHANGE, this).run(() -> {
            if (borrower == null) change.run();
            else borrower.lendBack(change);
        });
    }

    public void syncOpenContainer() {
        if (mc.thePlayer == null) return;
        mc.thePlayer.openContainer = mc.thePlayer.inventoryContainer;
        if (mc.currentScreen instanceof GuiContainer gc && gc.inventorySlots != null)
            mc.thePlayer.openContainer = gc.inventorySlots;
    }

    /** Call after a screen change, when the container of the new screen is registered. */
    public void onScreenChanged(@Nullable final GuiScreen old) {
        if (!isFree(screen())) covered = null;
        else if (multiplexer.containerOf(old) != null) covered = old;
        if (borrower == null) syncOpenContainer();
        restoreIngameFocus();
    }

    public void restoreIngameFocus() {
        if (borrower != null || !multiplexer.isInWorld()) return;
        final boolean hasScreen = mc.currentScreen != null;
        final boolean isInactive = !Display.isActive();
        final boolean regainsFocus = !hasScreen && !isInactive && (hadScreen || wasInactive);
        if (regainsFocus && !mc.inGameHasFocus) mc.setIngameFocus();
        hadScreen = hasScreen;
        wasInactive = isInactive;
    }

    @Override
    public boolean canShow() {
        return true;
    }

    @Override
    public GuiScreen show(final GuiScreen incoming) {
        final GuiScreen before = screen();
        changeScreen(incoming);
        final GuiScreen shown = screen();
        return shown == null || shown == before ? incoming : shown;
    }

    @Override
    public void replaceContainerWith(final GuiScreen opened, @Nullable final ServerContainer reopened) {
        // `displayGuiScreen()` has replaced the screen already
    }

    @Override
    public void removeScreensOf(final ServerContainer c) {
        final boolean isCovered = multiplexer.containerOf(covered) == c;
        if (isCovered) covered = null;
        if (multiplexer.containerOf(screen()) != c && !(isCovered && isFree(screen()))) return;
        changeScreen(null);
        restoreIngameFocus();
    }

    public void closeFreeScreen() {
        if (covered == null && isFree(screen())) changeScreen(null);
    }

    @Override
    public void closeTop(final boolean sendsPacket) {
        final GuiScreen closing = screen();
        change(sendsPacket, () -> {
            changeScreen(isFree(closing) ? covered : null);
            onScreenChanged(closing);
        });
    }

    @Override
    public void onDisplayRequested(@Nullable final GuiScreen incoming, final Consumer<GuiScreen> vanilla) {
        final GuiScreen old = screen();
        change(true, () -> {
            vanilla.accept(incoming);
            onScreenChanged(old);
        });
    }

    @Override
    public void onCloseRequested(final boolean sendsPacket) {
        final boolean isInventoryOpen = multiplexer.isIdle() && multiplexer.active()
            .isPlayerInventory();
        if (screen() != null) closeTop(sendsPacket);
        // a C0D without a screen still drops the cursor stack
        else if (sendsPacket && isInventoryOpen) multiplexer.closePlayerInventory(true);
    }
}
