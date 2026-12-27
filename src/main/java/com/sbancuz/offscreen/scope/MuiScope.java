package com.sbancuz.offscreen.scope;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.annotation.Nullable;

import com.cleanroommc.modularui.api.IMuiScreen;
import com.cleanroommc.modularui.screen.ModularScreen;
import com.sbancuz.offscreen.mixins.late.ClientScreenHandlerAccessor;
import com.sbancuz.offscreen.mixins.late.OverlayStackAccessor;
import com.sbancuz.offscreen.mixins.late.StencilAccessor;

public final class MuiScope implements Scope {

    private record SavedList<T> (List<T> live, List<T> contents) {

        private SavedList(final List<T> live) {
            this(live, new ArrayList<>(live));
        }

        private void restore() {
            live.clear();
            live.addAll(contents);
        }
    }

    /** Null for a screen of another GUI library. */
    private final @Nullable ModularScreen screen;
    private ModularScreen savedCurrentScreen;
    private IMuiScreen savedLastMui;
    private List<SavedList<?>> savedLists;
    private int savedStencilValue;

    public MuiScope(@Nullable final ModularScreen screen) {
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

        for (final SavedList<?> list : savedLists) list.live.clear();
        final IMuiScreen wrapper = screen == null ? null : screen.getScreenWrapper();
        if (wrapper != null) muiStack.add(wrapper);
        ClientScreenHandlerAccessor.setCurrentScreenMui(screen);
        ClientScreenHandlerAccessor.setLastMui(wrapper);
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
