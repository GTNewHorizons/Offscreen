package com.sbancuz.offscreen.mixins.early;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.sbancuz.offscreen.core.Driver;

/** Routes the main window's input, and the end of each frame, to {@link Driver}. */
// Angelica destroys the GPU device at the head of shutdownMinecraftApplet() too. offscreen$onShutdown() has to run
// first, and handlers of lower-priority mixins are injected first
@Mixin(value = Minecraft.class, priority = 900)
public abstract class MinecraftMixin {

    @WrapOperation(
        method = "runTick",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiScreen;handleInput()V"))
    private void offscreen$gateScreenInput(final GuiScreen screen, final Operation<Void> original) {
        Driver.INSTANCE.mainWindow.onHandleInput(screen, () -> original.call(screen));
    }

    // func_147120_f() also runs before mods load. An injection in func_147120_f() would create Driver too early
    @Inject(
        method = "runGameLoop",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;func_147120_f()V", shift = At.Shift.AFTER))
    private void offscreen$onFrameSubmitted(final CallbackInfo ci) {
        Driver.INSTANCE.onFrameSubmitted();
    }

    @Inject(method = "shutdownMinecraftApplet", at = @At("HEAD"))
    private void offscreen$onShutdown(final CallbackInfo ci) {
        Driver.INSTANCE.onShutdown();
    }
}
