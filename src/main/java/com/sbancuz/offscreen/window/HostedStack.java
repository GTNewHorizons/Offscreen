package com.sbancuz.offscreen.window;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.gui.inventory.GuiContainer;

import com.sbancuz.offscreen.Offscreen;
import com.sbancuz.offscreen.api.HostUI;
import com.sbancuz.offscreen.api.UIRegistry;
import com.sbancuz.offscreen.compat.ModCompat;
import com.sbancuz.offscreen.core.Driver;
import com.sbancuz.offscreen.integration.nei.NeiScope;
import com.sbancuz.offscreen.integration.vanilla.VanillaUI;
import com.sbancuz.offscreen.scope.Scope;
import com.sbancuz.offscreen.scope.ScopePipeline;
import com.sbancuz.offscreen.scope.container.ServerContainer;
import com.sbancuz.offscreen.scope.container.ServerContainerMultiplexer;
import com.sbancuz.offscreen.scope.container.ServerProbes;
import com.sbancuz.offscreen.scope.container.routing.ViewScope;
import com.sbancuz.offscreen.window.input.HostedInput;

import me.eigenraven.lwjgl3ify.client.TextFieldHandler;

/**
 * The screens of one hosted window, bottom to top: a screen its GUI opens is pushed over it, and closing it shows
 * the one below again. Every change to the stack is made here, and so is every run of an entry's code.
 */
public final class HostedStack {

    private final ServerContainerMultiplexer multiplexer = ServerContainerMultiplexer.INSTANCE;
    private final Window window;
    private final HostedInput input;
    private Scope nei = Scope.NOP;
    private final List<HostedScreen<?>> stack = new ArrayList<>();
    /** The screens, bottom to top. Read-only: the stack changes through the methods here. */
    public final List<HostedScreen<?>> entries = Collections.unmodifiableList(stack);

    /** The last entry was removed: the window has nothing left to show. */
    private boolean emptied;
    private @Nullable GuiScreen lastRunScreen;

    /** {@code input} is the window's lwjgl input, live while any of its screens runs. */
    public HostedStack(final Window window, final HostedInput input) {
        this.window = window;
        this.input = input;
        if (ModCompat.NEI.isLoaded()) {
            nei = new NeiScope(this::resolveCurrentContainer, this::resolveMainWindowContainer);
        }
    }

    private @Nullable GuiContainer resolveMainWindowContainer() {
        return multiplexer.mainWindow.screen() instanceof GuiContainer gc ? gc : null;
    }

    /** The container screen of the entry whose code runs now, for NEI. */
    private @Nullable GuiContainer resolveCurrentContainer() {
        final GuiScreen running = multiplexer.routing()
            .view()
            .screen();
        return running instanceof GuiContainer gc ? gc : null;
    }

    public HostedScreen<?> top() {
        return stack.get(stack.size() - 1);
    }

    public @Nullable HostedScreen<?> findEntry(final GuiScreen screen) {
        for (final HostedScreen<?> hostedScreen : stack) {
            if (hostedScreen.screen() == screen) return hostedScreen;
        }
        return null;
    }

    /** The entry {@code entry} hangs on: the nearest container screen at or below it, else itself. */
    public HostedScreen<?> boundBaseOf(final HostedScreen<?> entry) {
        for (int i = stack.indexOf(entry); i >= 0; i--) {
            final HostedScreen<?> e = stack.get(i);
            if (multiplexer.containerOf(e.screen()) != null) return e;
        }
        return entry;
    }

    /** Whether the stack lost its last entry and got no new one since. */
    public boolean wasEmptied() {
        return emptied && stack.isEmpty();
    }

    /**
     * Runs {@code action} on the top screen in its scopes, so that Minecraft's globals, lwjgl's input and the
     * statics of other mods are that screen's, as they are the main window's for a main-window screen.
     */
    public void runScoped(final Consumer<HostedScreen<?>> action) {
        if (!stack.isEmpty()) runScoped(top(), true, action);
    }

    /**
     * The scopes of a run, outermost first: the entry's view (who the code acts for), its screen (Minecraft's GUI
     * globals), the window's (lwjgl input, NEI), the UI's own. Screen changes the entry's GUI asks for meanwhile are
     * applied when the view's scope ends, unless {@code applyRequests} is false (layout, disposal). A run may start
     * inside another one of the same window.
     */
    private void runScoped(final HostedScreen<?> entry, final boolean applyRequests,
        final Consumer<HostedScreen<?>> action) {
        // hosted screens live in a world; between its unload and the windows closing nothing runs
        if (!multiplexer.isInWorld()) return;
        final ViewScope view = new ViewScope(multiplexer, entry, applyRequests);
        try {
            ScopePipeline.of(view, entry.screenScope(), input, nei, entry.scope())
                .run(() -> {
                    // lwjgl3ify does the same at a screen change of the main window
                    if (lastRunScreen != entry.screen()) TextFieldHandler.resetTextInput();
                    lastRunScreen = entry.screen();
                    action.accept(entry);
                });
        } catch (final Throwable t) {
            Offscreen.LOG.error("[Offscreen] scoped action failed", t);
        }
    }

    public HostedScreen<?> pushUI(final HostUI ui) {
        final HostedScreen<?> e = new HostedScreen<>(window, ui);
        e.requestResize();
        stack.add(e);
        emptied = false;
        return e;
    }

    /** Pushes the entry for {@code s}; every screen has a host UI, vanilla's at least. */
    public HostedScreen<?> pushScreen(final GuiScreen s) {
        if (UIRegistry.resolve(s) instanceof HostUI ui) return pushUI(ui);
        return pushUI(new VanillaUI(s));
    }

    /** Pushes {@code s} and lays it out now: initGui must run before the packet handler writes the window id. */
    public HostedScreen<?> pushNow(final GuiScreen s) {
        final HostedScreen<?> e = pushScreen(s);
        final ScaledResolution resolution = new ScaledResolution(
            Minecraft.getMinecraft(),
            window.getPixelWidth(),
            window.getPixelHeight());
        runScoped(e, false, entry -> entry.resize(resolution.getScaledWidth(), resolution.getScaledHeight()));
        return e;
    }

    /**
     * Removes {@code e} and everything above it, each as the player closing it would: its {@code onGuiClosed}
     * inside its scopes, then disposal. Containers that lose their view this way are left to the caller.
     */
    public void removeFrom(final HostedScreen<?> e) {
        while (stack.contains(e)) {
            final HostedScreen<?> closing = stack.remove(stack.size() - 1);
            runScoped(
                closing,
                false,
                s -> s.screen()
                    .onGuiClosed());
            closing.dispose();
        }

        // an emptied window is destroyed by its owner on its next frame or tick
        if (stack.isEmpty()) emptied = true;
        else top().requestResize();
    }

    /**
     * Removes the top screen and the container screen under the top screen without closing them. Returns them bottom to
     * top.
     */
    public List<HostedScreen<?>> takeTopPlace() {
        final List<HostedScreen<?>> place = stack.subList(stack.indexOf(boundBaseOf(top())), stack.size());
        final List<HostedScreen<?>> taken = new ArrayList<>(place);
        place.clear();
        return taken;
    }

    /** Undoes {@link #takeTopPlace}. */
    public void putBack(final List<HostedScreen<?>> taken) {
        stack.addAll(taken);
        top().requestResize();
    }

    /**
     * Pushes a GUI the server opened on top, also when {@code entry} has closed since. Once the new container is known,
     * the GUI replaces {@code entry} if {@code entry} shows a container too.
     */
    public Runnable placeArrivalOver(final HostedScreen<?> entry, final GuiScreen s) {
        if (!window.isOpen()) return Driver.INSTANCE.mainWindow.place(s);
        final HostedScreen<?> arrived = pushNow(s);
        if (multiplexer.containerOf(entry.screen()) == null) return ServerProbes.NOTHING;
        return () -> {
            if (!stack.contains(entry) || !stack.remove(arrived)) return;
            removeFrom(entry);
            stack.add(arrived);
            arrived.requestResize();
            emptied = false;
        };
    }

    /**
     * The GUI of {@code entry} displayed {@code incoming}: back to a screen of the stack, a child, or a replacement.
     */
    public void applyDisplayRequest(final HostedScreen<?> entry, final GuiScreen incoming) {
        final HostedScreen<?> existing = findEntry(incoming);
        if (existing != null) {
            // back to a screen of this stack: the ones above it close
            final int above = stack.indexOf(existing) + 1;
            if (above < stack.size()) removeFrom(stack.get(above));
            return;
        }

        final ServerContainer old = entry.gatingContainer();
        final ServerContainer now = multiplexer.containerOf(incoming);
        if (!stack.contains(entry) || old == null || now == null || now == old) {
            pushScreen(incoming); // a child of the entry
            return;
        }

        // the GUI replaced itself by one of another container (Baubles back to the inventory)
        removeFrom(boundBaseOf(entry));
        pushScreen(incoming);
        multiplexer.viewClosed(old, false);
    }

    /** Drops every entry without closing it for the multiplexer (world unload, window destruction). */
    public void disposeAll() {
        while (!stack.isEmpty()) stack.remove(stack.size() - 1)
            .dispose();
    }
}
