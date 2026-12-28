package com.sbancuz.offscreen.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.function.Supplier;

import net.minecraft.client.Minecraft;

import com.sbancuz.offscreen.scope.Scope;
import com.sbancuz.offscreen.scope.container.ServerContainerMultiplexer;
import com.sbancuz.offscreen.window.MainWindow;
import com.sbancuz.offscreen.window.Window;
import com.sbancuz.offscreen.window.input.InputRouter;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

public class Driver {

    public static final Driver INSTANCE = new Driver();

    private final Map<Integer, Window> windows = new ConcurrentHashMap<>();
    private final List<Window> closedWindows = new ArrayList<>();
    private final InputRouter router = new InputRouter(windows);
    public final MainWindow mainWindow = new MainWindow();
    public final List<Supplier<Scope>> modScopes = new ArrayList<>();

    @SubscribeEvent
    public void onRenderTick(final TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        for (final Window w : windows.values()) {
            w.tryRenderFrame();
        }
    }

    @SubscribeEvent
    public void onClientTick(final TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            router.updateMainKeyStates();
            return;
        }
        ServerContainerMultiplexer.INSTANCE.tick();
        if (Minecraft.getMinecraft().theWorld == null) {
            closeAll();
            return;
        }
        for (final Window w : windows.values()) {
            w.update();
        }
    }

    public void onFrameSubmitted() {
        for (final Window w : windows.values()) {
            w.onFrameSubmitted();
        }
        closedWindows.forEach(Window::releaseClosedWindow);
        closedWindows.clear();
    }

    public void onShutdown() {
        for (final Window w : windows.values()) {
            w.awaitPresentation();
        }
    }

    public void trackWindow(final Window window) {
        if (windows.containsKey(window.getId())) return;
        windows.put(window.getId(), window);
        ServerContainerMultiplexer.INSTANCE.takeOver();
    }

    public void removeWindow(final Window window) {
        if (!windows.containsKey(window.getId())) return;
        windows.remove(window.getId());
        closedWindows.add(window);
    }

    public Collection<Window> getWindows() {
        return Collections.unmodifiableCollection(windows.values());
    }

    public int getWindowCount() {
        return windows.size();
    }

    public Window getWindow(int id) {
        return windows.get(id);
    }

    public void closeAll() {
        for (final Window w : windows.values()) {
            w.destroy();
        }
    }

    public void closeAll(Predicate<Window> predicate) {
        for (final Window w : windows.values()) {
            if (predicate.test(w)) {
                w.destroy();
            }
        }
    }
}
