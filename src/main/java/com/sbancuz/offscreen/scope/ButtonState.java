package com.sbancuz.offscreen.scope;

import net.minecraft.client.gui.GuiButton;

/** The fields of a button that can differ between the screens with the button. */
public record ButtonState(GuiButton button, int id, int x, int y, boolean isEnabled, boolean isVisible) {

    public ButtonState(final GuiButton button) {
        this(button, button.id, button.xPosition, button.yPosition, button.enabled, button.visible);
    }

    public void apply() {
        button.id = id;
        button.xPosition = x;
        button.yPosition = y;
        button.enabled = isEnabled;
        button.visible = isVisible;
    }
}
