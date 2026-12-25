package com.sbancuz.offscreen.window;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import com.sbancuz.offscreen.Offscreen;
import com.sbancuz.offscreen.api.WindowFrame;
import com.sbancuz.offscreen.api.WindowObserver;
import com.sbancuz.offscreen.scope.Scope;

/** The observers of one window. A failing observer affects neither the hosted screen nor the other observers. */
public final class WindowObservers implements Scope {

    private final List<WindowObserver> observers = new CopyOnWriteArrayList<>();
    /** The observers to restore for each nested run, even if they are removed during it. */
    private final Deque<List<WindowObserver>> entered = new ArrayDeque<>();

    public void add(final WindowObserver observer) {
        observers.add(observer);
    }

    public void remove(final WindowObserver observer) {
        observers.remove(observer);
    }

    public boolean isEmpty() {
        return observers.isEmpty();
    }

    @Override
    public void enter() {
        final List<WindowObserver> run = new ArrayList<>(observers.size());
        entered.push(run);
        notifyObservers(observer -> {
            observer.enter();
            run.add(observer);
        });
    }

    @Override
    public void restore() {
        final List<WindowObserver> run = entered.pop();
        for (int i = run.size() - 1; i >= 0; i--) {
            notifyObserver(run.get(i), WindowObserver::restore);
        }
    }

    public void inputHandled() {
        notifyObservers(WindowObserver::onInputHandled);
    }

    public void frameReady(final WindowFrame frame) {
        notifyObservers(observer -> observer.onFrameReady(frame));
    }

    public void guiError(final Throwable error) {
        notifyObservers(observer -> observer.onGuiError(error));
    }

    public void closed() {
        notifyObservers(WindowObserver::onClosed);
        observers.clear();
    }

    private void notifyObservers(final Consumer<WindowObserver> action) {
        for (final WindowObserver observer : observers) {
            notifyObserver(observer, action);
        }
    }

    private void notifyObserver(final WindowObserver observer, final Consumer<WindowObserver> action) {
        try {
            action.accept(observer);
        } catch (final Throwable t) {
            Offscreen.LOG.error("[Offscreen] window observer failed", t);
        }
    }
}
