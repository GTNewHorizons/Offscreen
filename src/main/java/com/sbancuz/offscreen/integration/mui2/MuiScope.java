package com.sbancuz.offscreen.integration.mui2;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import net.minecraft.client.Minecraft;

import com.cleanroommc.modularui.api.IMuiScreen;
import com.cleanroommc.modularui.screen.ModularScreen;
import com.sbancuz.offscreen.mixins.late.ClientScreenHandlerAccessor;
import com.sbancuz.offscreen.mixins.late.OverlayStackAccessor;
import com.sbancuz.offscreen.mixins.late.StencilAccessor;
import com.sbancuz.offscreen.scope.Scope;

/** ModularUI2 has the current screen, the overlays, and the stencils of one window in static fields. */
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

    private ModularScreen savedCurrentScreen;
    private IMuiScreen savedLastMui;
    private List<SavedList<?>> savedLists;
    private int savedStencilValue;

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
        StencilAccessor.offscreen$setStencilValue(0);

        final IMuiScreen hosted = Minecraft.getMinecraft().currentScreen instanceof IMuiScreen mui ? mui : null;
        if (hosted != null) muiStack.add(hosted);
        ClientScreenHandlerAccessor.setCurrentScreenMui(hosted == null ? null : hosted.getScreen());
        ClientScreenHandlerAccessor.setLastMui(hosted);
    }

    @Override
    public void restore() {
        for (final SavedList<?> list : savedLists) list.restore();
        ClientScreenHandlerAccessor.setCurrentScreenMui(savedCurrentScreen);
        ClientScreenHandlerAccessor.setLastMui(savedLastMui);
        StencilAccessor.offscreen$setStencilValue(savedStencilValue);
    }
}
