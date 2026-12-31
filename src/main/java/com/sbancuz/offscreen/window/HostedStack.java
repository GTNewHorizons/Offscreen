package com.sbancuz.offscreen.window;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.function.Consumer;
import java.util.function.Supplier;

import javax.annotation.Nullable;

import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.inventory.Container;

import com.sbancuz.offscreen.Offscreen;
import com.sbancuz.offscreen.api.HostUI;
import com.sbancuz.offscreen.api.UIRegistry;
import com.sbancuz.offscreen.core.Driver;
import com.sbancuz.offscreen.integration.vanilla.VanillaUI;
import com.sbancuz.offscreen.scope.ButtonScope;
import com.sbancuz.offscreen.scope.DisposableScope;
import com.sbancuz.offscreen.scope.Scope;
import com.sbancuz.offscreen.scope.ScopePipeline;
import com.sbancuz.offscreen.scope.ScreenScope;
import com.sbancuz.offscreen.scope.container.Caller;
import com.sbancuz.offscreen.scope.container.CallerScope;
import com.sbancuz.offscreen.scope.container.ServerContainer;
import com.sbancuz.offscreen.window.input.HostedInput;

import me.eigenraven.lwjgl3ify.client.TextFieldHandler;

/**
 * A screen that a GUI opens in a hosted window goes on top of the stack. The screen below is shown again after the top
 * one closes.
 */
public final class HostedStack extends ScreenPlace {

    private final Window window;
    private final HostedInput input;
    final DisposableScope modScopes = ScopePipeline.of(
        Driver.INSTANCE.modScopes.stream()
            .map(Supplier::get)
            .toArray(Scope[]::new));
    private final List<HostedScreen<?>> stack = new ArrayList<>();
    /** Bottom to top. */
    public final List<HostedScreen<?>> entries = Collections.unmodifiableList(stack);
    /** The code of a running screen can still use the screen after the close. */
    private final Queue<HostedScreen<?>> undisposed = new ArrayDeque<>();
    private @Nullable GuiScreen runningScreen;
    private @Nullable GuiScreen lastRunScreen;
    /** False for a window that hasn't had a screen yet. */
    private boolean isEmptied;

    public HostedStack(final Window window, final HostedInput input) {
        this.window = window;
        this.input = input;
    }

    public HostedScreen<?> top() {
        return stack.get(stack.size() - 1);
    }

    @Override
    public @Nullable GuiScreen screen() {
        return stack.isEmpty() ? null : top().getGuiScreen();
    }

    private int indexOf(final GuiScreen screen) {
        for (int i = 0; i < stack.size(); i++) {
            if (stack.get(i)
                .getGuiScreen() == screen) return i;
        }
        return -1;
    }

    private @Nullable ServerContainer containerFrom(final int index) {
        for (int i = index; i >= 0; i--) {
            final GuiScreen screen = stack.get(i)
                .getGuiScreen();
            if (multiplexer.containerOf(screen) instanceof ServerContainer c) return c;
        }
        return null;
    }

    @Override
    public @Nullable ServerContainer gatingContainer() {
        return containerFrom(stack.size() - 1);
    }

    @Override
    public @Nullable GuiScreen screenOf(final ServerContainer c) {
        for (final HostedScreen<?> hosted : stack) {
            if (multiplexer.containerOf(hosted.getGuiScreen()) == c) return hosted.getGuiScreen();
        }
        return null;
    }

    public boolean isEmptied() {
        return isEmptied && stack.isEmpty();
    }

    private record RunResult(@Nullable GuiScreen shown, boolean succeeded) {}

    public void runScoped(final Consumer<HostedScreen<?>> action) {
        runAndCheck(action);
    }

    /** Reports success only for an action that actually ran and completed. */
    boolean runAndCheck(final Consumer<HostedScreen<?>> action) {
        if (stack.isEmpty() || !multiplexer.isInWorld()) return false;
        final HostedScreen<?> hosted = top();
        if (hosted.isDisposed()) {
            closeTop(true);
            return false;
        }
        final CallerScope caller = new CallerScope(multiplexer, Caller.GUI, this);
        final RunResult result = runInScopes(hosted, caller, action);
        try {
            handleScreenChange(hosted, caller, result.shown());
        } catch (final Throwable t) {
            Offscreen.LOG.error("[Offscreen] screen-change handling failed", t);
            window.observers.guiError(t);
            return false;
        }
        return result.succeeded();
    }

    private void handleScreenChange(final HostedScreen<?> hosted, final CallerScope caller,
        final @Nullable GuiScreen shown) {
        if (!multiplexer.isInWorld()) return;
        if (caller.mayOpenGui) multiplexer.checkpoints.send(null).place = this;
        if (!stack.contains(hosted)) return;
        final boolean isUnchanged = shown == hosted.getGuiScreen();
        if (shown == null || (isUnchanged && caller.closedWithoutPacket))
            change(!caller.closedWithoutPacket, () -> close(hosted));
        else if (!isUnchanged) applyShown(hosted, shown);
    }

    private RunResult runInScopes(final HostedScreen<?> hosted, final CallerScope caller,
        final Consumer<HostedScreen<?>> action) {
        final GuiScreen screen = hosted.getGuiScreen();
        Container open = mc.thePlayer.inventoryContainer;
        if (screen instanceof GuiContainer gc) open = gc.inventorySlots;
        else if (containerFrom(stack.indexOf(hosted)) instanceof ServerContainer c) open = c.clientContainer;
        final ScreenScope globals = new ScreenScope(
            multiplexer.mainWindow,
            screen,
            open,
            window.getPixelWidth(),
            window.getPixelHeight());

        final ButtonScope buttons = new ButtonScope(hosted, multiplexer.mainWindow.lastScreens);

        final GuiScreen enclosing = runningScreen;
        final Scope enclosingModScopes = multiplexer.mainWindow.enteredModScopes;
        runningScreen = screen;
        try {
            if (enclosingModScopes != null) enclosingModScopes.restore();
            multiplexer.mainWindow.enteredModScopes = modScopes;
            ScopePipeline.of(caller, buttons, globals, input, modScopes, window.observers)
                .run(() -> {
                    // lwjgl3ify does the same at a screen change of the main window
                    if (lastRunScreen != screen) TextFieldHandler.resetTextInput();
                    lastRunScreen = screen;
                    action.accept(hosted);
                });
        } catch (final Throwable t) {
            Offscreen.LOG.error("[Offscreen] scoped action failed", t);
            window.observers.guiError(t);
            return new RunResult(globals.screenAtEnd, false);
        } finally {
            runningScreen = enclosing;
            multiplexer.mainWindow.enteredModScopes = enclosingModScopes;
            if (enclosingModScopes != null) enclosingModScopes.enter();
            disposeClosed();
        }
        return new RunResult(globals.screenAtEnd, true);
    }

    private void applyShown(final HostedScreen<?> hosted, final GuiScreen shown) {
        final int existing = indexOf(shown);
        if (existing >= 0) {
            change(true, () -> removeFrom(existing + 1));
            return;
        }

        final ServerContainer replaced = gatingContainer();
        final ServerContainer replacement = multiplexer.containerOf(shown);
        change(false, () -> {
            if (replaced != null && replacement != null && replaced != replacement) removeScreensOf(replaced);
            if (hosted.isReplacedOnInit()) close(hosted);
            pushScreen(shown);
        });
    }

    public void pushUI(final HostUI ui) {
        final HostedScreen<?> hosted = new HostedScreen<>(ui);
        hosted.requestResize();
        stack.add(hosted);
        isEmptied = false;
    }

    public void pushScreen(final GuiScreen screen) {
        final HostUI ui = UIRegistry.resolve(screen);
        pushUI(ui != null ? ui : new VanillaUI(screen));
    }

    @Override
    public boolean canShow() {
        return window.isOpen();
    }

    @Override
    public GuiScreen show(final GuiScreen incoming) {
        pushScreen(incoming);
        final ScaledResolution size = new ScaledResolution(mc, window.getPixelWidth(), window.getPixelHeight());
        runInScopes(
            top(),
            new CallerScope(multiplexer, Caller.GUI, this),
            hosted -> hosted.resize(size.getScaledWidth(), size.getScaledHeight()));
        return incoming;
    }

    @Override
    public void replaceContainerWith(final GuiScreen opened, @Nullable final ServerContainer reopened) {
        final int index = indexOf(opened);
        if (index < 0) return;
        final HostedScreen<?> arrived = stack.remove(index);
        ServerContainer replaced = reopened;
        if (replaced == null) replaced = multiplexer.containerOf(screen());
        if (replaced != null) removeScreensOf(replaced);

        stack.add(arrived);
        arrived.requestResize();
        isEmptied = false;
    }

    @Override
    public void removeScreensOf(final ServerContainer c) {
        final GuiScreen screen = screenOf(c);
        if (screen != null) removeFrom(indexOf(screen));
    }

    private void removeFrom(final int index) {
        while (stack.size() > index) close(top());
    }

    private void close(final HostedScreen<?> closing) {
        if (!stack.remove(closing)) return;
        undisposed.add(closing);
        // the layout of a disposed ModularUI2 screen throws when `NeiScope` is entered
        if (multiplexer.isInWorld() && !closing.isDisposed()) runInScopes(
            closing,
            new CallerScope(multiplexer, Caller.GUI, this),
            hosted -> hosted.getGuiScreen()
                .onGuiClosed());
        disposeClosed();
        if (stack.isEmpty()) isEmptied = true;
        else top().requestResize();
    }

    private void disposeClosed() {
        if (isRunning()) return;
        while (!undisposed.isEmpty()) undisposed.remove()
            .dispose();
    }

    public boolean isRunning() {
        return runningScreen != null;
    }

    @Override
    public void closeTop(final boolean sendsPacket) {
        change(sendsPacket, () -> close(top()));
    }

    @Override
    public void onDisplayRequested(@Nullable final GuiScreen incoming, final Consumer<GuiScreen> vanilla) {
        // `runScoped()` changes the stack when the GUI's code has returned
        mc.currentScreen = incoming;
    }

    @Override
    public void onCloseRequested(final boolean sendsPacket) {
        mc.currentScreen = null;
        final CallerScope caller = multiplexer.callerScope()
            .screenScope();
        caller.closedWithoutPacket |= !sendsPacket;
    }

    /** Removes the top screen without closing the screen. A covered container screen moves too. */
    public List<HostedScreen<?>> takeTop() {
        final ServerContainer gating = gatingContainer();
        final GuiScreen base = gating == null ? screen() : screenOf(gating);
        final List<HostedScreen<?>> top = stack.subList(indexOf(base), stack.size());
        final List<HostedScreen<?>> taken = new ArrayList<>(top);
        top.clear();
        if (!stack.isEmpty()) top().requestResize();
        return taken;
    }

    public void putBack(final List<HostedScreen<?>> taken) {
        stack.addAll(taken);
        top().requestResize();
    }

    /** Call when the world or the window is gone. The screens aren't closed. */
    public void disposeAll() {
        for (final HostedScreen<?> hosted : stack) hosted.dispose();
        stack.clear();
    }
}
