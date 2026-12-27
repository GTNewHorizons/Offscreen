package com.sbancuz.offscreen.scope;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;

import com.sbancuz.offscreen.mixins.early.GuiScreenAccessor;
import com.sbancuz.offscreen.window.HostedScreen;

/**
 * A mod can add the same button objects to several screens, such as the inventory tabs of Tinkers' Construct. The init
 * of one screen moves the buttons of the other screens too, so {@link ButtonScope} moves the buttons back for a run.
 */
public final class ButtonScope implements Scope {

    private final Minecraft mc = Minecraft.getMinecraft();
    private final HostedScreen<?> hosted;
    private final Map<GuiButton, WeakReference<GuiScreen>> lastScreens;
    private @Nullable GuiScreen outerScreen;
    private List<ButtonState> outerStates;

    public ButtonScope(final HostedScreen<?> hosted, final Map<GuiButton, WeakReference<GuiScreen>> lastScreens) {
        this.hosted = hosted;
        this.lastScreens = lastScreens;
    }

    /** Call while the outer screen is the current screen. */
    @Override
    public void enter() {
        outerScreen = mc.currentScreen;
        outerStates = capture(outerScreen);
        for (final ButtonState state : hosted.buttonStates) {
            final WeakReference<GuiScreen> last = lastScreens.get(state.button());
            // a packet handler can change a button of the screen between two runs
            if (last == null || last.get() != hosted.getGuiScreen()) state.apply();
        }
    }

    @Override
    public void restore() {
        hosted.buttonStates = capture(hosted.getGuiScreen());
        if (outerScreen == null || outerScreen != mc.currentScreen) return;

        final WeakReference<GuiScreen> outer = new WeakReference<>(outerScreen);
        for (final ButtonState state : outerStates) {
            state.apply();
            lastScreens.put(state.button(), outer);
        }
    }

    private List<ButtonState> capture(@Nullable final GuiScreen screen) {
        final List<ButtonState> states = new ArrayList<>();
        if (screen == null) return states;

        final WeakReference<GuiScreen> reference = new WeakReference<>(screen);
        for (final GuiButton button : ((GuiScreenAccessor) screen).offscreen$getButtonList()) {
            states.add(new ButtonState(button));
            lastScreens.put(button, reference);
        }
        return states;
    }
}
