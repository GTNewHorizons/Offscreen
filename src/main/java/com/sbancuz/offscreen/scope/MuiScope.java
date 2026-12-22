package com.sbancuz.offscreen.scope;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.cleanroommc.modularui.api.IMuiScreen;
import com.cleanroommc.modularui.screen.ModularScreen;
import com.sbancuz.offscreen.mixins.late.ClientScreenHandlerAccessor;
import com.sbancuz.offscreen.mixins.late.OverlayStackAccessor;
import com.sbancuz.offscreen.mixins.late.StencilAccessor;

/**
 * ModularUI2 static state for one run of a hosted view: {@code ClientScreenHandler} statics, the global
 * {@code OverlayStack} (main-window overlays are not part of a hosted view) and the global {@code Stencil} stack.
 */
public final class MuiScope implements Scope {

    /** A live list of ModularUI2, and the contents to put back after the run. */
    private record SavedList<T> (List<T> live, List<T> contents) {

        private SavedList(final List<T> live) {
            this(live, new ArrayList<>(live));
        }

        private void restore() {
            live.clear();
            live.addAll(contents);
        }
    }

    private final ModularScreen screen;
    private ModularScreen savedCurrentScreen;
    private IMuiScreen savedLastMui;
    private List<SavedList<?>> savedLists;
    private int savedStencilValue;

    public MuiScope(final ModularScreen screen) {
        this.screen = screen;
    }

    @Override
    public void enter() {
        final List<IMuiScreen> muiStack = ClientScreenHandlerAccessor.getMuiStack();
        savedCurrentScreen = ClientScreenHandlerAccessor.getCurrentScreenMui();
        savedLastMui = ClientScreenHandlerAccessor.getLastMui();
        savedStencilValue = StencilAccessor.offscreen$getStencilValue();
        savedLists = Arrays.asList(
            new SavedList<>(muiStack),
            new SavedList<>(OverlayStackAccessor.offscreen$getOverlay()),
            new SavedList<>(StencilAccessor.offscreen$getStencils()),
            new SavedList<>(StencilAccessor.offscreen$getStencilShapes()));

        // the hosted screen starts with no overlay and no stencil
        for (final SavedList<?> list : savedLists) list.live.clear();
        muiStack.add(screen.getScreenWrapper());
        ClientScreenHandlerAccessor.setCurrentScreenMui(screen);
        ClientScreenHandlerAccessor.setLastMui(screen.getScreenWrapper());
        StencilAccessor.offscreen$setStencilValue(0);
    }

    @Override
    public void restore() {
        for (final SavedList<?> list : savedLists) list.restore();
        ClientScreenHandlerAccessor.setCurrentScreenMui(savedCurrentScreen);
        ClientScreenHandlerAccessor.setLastMui(savedLastMui);
        StencilAccessor.offscreen$setStencilValue(savedStencilValue);
    }
}
