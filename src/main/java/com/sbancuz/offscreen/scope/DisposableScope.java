package com.sbancuz.offscreen.scope;

public interface DisposableScope extends Scope {

    /** Call when the window is gone. */
    void dispose();
}
