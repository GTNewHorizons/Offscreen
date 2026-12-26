package com.sbancuz.offscreen.mixins.early;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.sbancuz.offscreen.core.Driver;
import com.sbancuz.offscreen.scope.container.ServerContainerMultiplexer;

// Angelica destroys the GPU device at the head of shutdownMinecraftApplet() too. offscreen$onShutdown() has to run
// first, and handlers of lower-priority mixins are injected first
@Mixin(value = Minecraft.class, priority = 900)
public abstract class MinecraftMixin {

    @WrapMethod(method = "displayGuiScreen")
    private void offscreen$routeDisplayGuiScreen(final GuiScreen screen, final Operation<Void> original) {
        ServerContainerMultiplexer.INSTANCE.onDisplayGuiScreen(screen, s -> original.call(s));
    }

    @WrapOperation(
        method = "runTick",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiScreen;handleInput()V"))
    private void offscreen$gateScreenInput(final GuiScreen screen, final Operation<Void> original) {
        Driver.INSTANCE.mainWindow.onHandleInput(screen, () -> original.call(screen));
    }

    @WrapOperation(
        method = "runTick",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiScreen;updateScreen()V"))
    private void offscreen$gateScreenUpdate(final GuiScreen screen, final Operation<Void> original) {
        Driver.INSTANCE.mainWindow.onUpdateScreen(screen, () -> original.call(screen));
    }

    @Inject(method = "func_147121_ag", at = @At("HEAD"), cancellable = true)
    private void offscreen$routeRightClick(final CallbackInfo ci) {
        if (ServerContainerMultiplexer.INSTANCE.onWorldUse(false)) ci.cancel();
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
