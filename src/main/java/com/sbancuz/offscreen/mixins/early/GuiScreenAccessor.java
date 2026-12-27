package com.sbancuz.offscreen.mixins.early;

import java.io.IOException;
import java.util.List;

import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(GuiScreen.class)
public interface GuiScreenAccessor {

    @Accessor("buttonList")
    List<GuiButton> offscreen$getButtonList();

    @Invoker("mouseClicked")
    void invokeMouseClicked(int mouseX, int mouseY, int mouseButton) throws IOException;

    @Invoker("mouseMovedOrUp")
    void invokeMouseMovedOrUp(int mouseX, int mouseY, int mouseButton);

    @Invoker("keyTyped")
    void invokeKeyTyped(char typedChar, int keyCode) throws IOException;
}
