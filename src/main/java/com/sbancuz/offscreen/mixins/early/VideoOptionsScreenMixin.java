package com.sbancuz.offscreen.mixins.early;

import java.util.List;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.sbancuz.offscreen.integration.angelica.VideoSettingsTab;

import me.flashyreese.mods.reeses_sodium_options.client.gui.ReeseSodiumVideoOptionsScreen;
import me.jellysquid.mods.sodium.client.gui.options.OptionPage;

/** Angelica's API for video settings of other mods only has on/off options, on a page shared by all mods. */
@Mixin(value = ReeseSodiumVideoOptionsScreen.class, remap = false)
public abstract class VideoOptionsScreenMixin {

    @Shadow
    @Final
    private List<OptionPage> pages;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void offscreen$addTab(final CallbackInfo ci) {
        pages.add(new VideoSettingsTab().createPage());
    }
}
