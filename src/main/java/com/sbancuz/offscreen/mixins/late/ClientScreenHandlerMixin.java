package com.sbancuz.offscreen.mixins.late;

import net.minecraft.client.Minecraft;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import com.cleanroommc.modularui.network.ModularNetwork;
import com.cleanroommc.modularui.screen.ClientScreenHandler;

/** A main-window close must not close every ModularUI2 session. */
@Mixin(value = ClientScreenHandler.class, remap = false)
public abstract class ClientScreenHandlerMixin {

    @Redirect(
        method = "onGuiChanged",
        at = @At(value = "INVOKE", target = "Lcom/cleanroommc/modularui/network/ModularNetwork$Client;closeAll()V"),
        remap = false)
    private static void offscreen$containCloseAll(final ModularNetwork.Client client) {
        final Minecraft mc = Minecraft.getMinecraft();
        // in a world, the multiplexer closes a session together with the session's container
        if (mc.thePlayer == null || mc.theWorld == null) client.closeAll();
    }
}
