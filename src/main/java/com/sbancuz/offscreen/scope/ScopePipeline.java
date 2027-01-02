package com.sbancuz.offscreen.scope;

import javax.annotation.Nullable;

import com.sbancuz.offscreen.Offscreen;

/** Runs code inside several scopes. Don't enter a pipeline again before {@link #restore}. */
public final class ScopePipeline implements DisposableScope {

    private final Scope[] scopes;
    private int enteredCount;

    private ScopePipeline(final Scope[] scopes) {
        this.scopes = scopes;
    }

    /** The scopes of one run, outermost first. */
    public static ScopePipeline of(final Scope... scopes) {
        return new ScopePipeline(scopes);
    }

    @Override
    public void enter() {
        int i = 0;
        try {
            for (; i < scopes.length; i++) {
                scopes[i].enter();
            }
            enteredCount = scopes.length;
        } catch (final Throwable enterFailure) {
            enteredCount = i + 1;
            unwind(enterFailure);
            throw (enterFailure instanceof RuntimeException) ? (RuntimeException) enterFailure
                : new RuntimeException(enterFailure);
        }
    }

    @Override
    public void restore() {
        unwind(null);
    }

    @Override
    public void dispose() {
        for (final Scope scope : scopes) if (scope instanceof DisposableScope disposable) disposable.dispose();
    }

    private void unwind(final @Nullable Throwable enterFailureOrNull) {
        if (enterFailureOrNull != null) {
            Offscreen.LOG
                .error("[Offscreen] scope enter() failed; unwinding already-entered scopes", enterFailureOrNull);
        }
        for (int i = enteredCount - 1; i >= 0; i--) {
            try {
                scopes[i].restore();
            } catch (final Throwable restoreFailure) {
                Offscreen.LOG.error(
                    "[Offscreen] scope restore() failed during unwind; continuing with the rest",
                    restoreFailure);
            }
        }
        enteredCount = 0;
    }
}
