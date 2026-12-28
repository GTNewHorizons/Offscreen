package com.sbancuz.offscreen.mixins.early;

import net.minecraft.client.Minecraft;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.util.Timer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Minecraft.class)
public interface MinecraftAccessor {

    @Accessor("timer")
    Timer getTimer();

    @Accessor("framebufferMc")
    void setFramebuffer(Framebuffer framebuffer);

    @Invoker("func_147121_ag")
    void offscreen$rightClick();
}
