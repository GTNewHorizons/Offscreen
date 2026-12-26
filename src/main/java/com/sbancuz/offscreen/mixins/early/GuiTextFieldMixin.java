package com.sbancuz.offscreen.mixins.early;

import javax.annotation.Nullable;

import net.minecraft.client.gui.GuiTextField;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.sbancuz.offscreen.window.input.HostedInput;

import me.eigenraven.lwjgl3ify.client.TextFieldHandler;

/** The player can move the screen of a focused text field to another window, and the text input has to move too. */
@Mixin(GuiTextField.class)
public abstract class GuiTextFieldMixin {

    @Shadow
    private boolean isFocused;

    @Unique
    private @Nullable HostedInput offscreen$textInputWindow;

    @Inject(method = "setFocused", at = @At("HEAD"))
    private void offscreen$onFocusChange(final boolean nowFocused, final CallbackInfo ci) {
        if (nowFocused && !isFocused) offscreen$textInputWindow = HostedInput.live();
    }

    @Inject(method = "drawTextBox", at = @At("HEAD"))
    private void offscreen$moveTextInput(final CallbackInfo ci) {
        if (!isFocused || offscreen$textInputWindow == HostedInput.live()) return;
        offscreen$textInputWindow = HostedInput.live();
        TextFieldHandler.setFocusedTextField((GuiTextField) (Object) this);
        TextFieldHandler.beginTextInput();
    }
}
