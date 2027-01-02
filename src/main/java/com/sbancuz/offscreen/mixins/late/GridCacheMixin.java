package com.sbancuz.offscreen.mixins.late;

import net.minecraft.client.shader.Framebuffer;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.sbancuz.offscreen.integration.nei.NeiScope;

@Mixin(targets = "codechicken.nei.ItemsGrid$ScreenCapture", remap = false)
public class GridCacheMixin {

    @Shadow
    @Final
    private Framebuffer framebuffer;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void offscreen$onCreated(CallbackInfo ci) {
        NeiScope.onGridCacheCreated(framebuffer);
    }
}
