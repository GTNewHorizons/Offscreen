package com.sbancuz.offscreen.mixins.late;

import org.spongepowered.asm.mixin.Mixin;

import com.cleanroommc.modularui.network.IPacket;
import com.cleanroommc.modularui.network.NetworkHandler;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.sbancuz.offscreen.integration.mui2.Mui2Adapter;

/** Exposes the ModularUI2 packet object to the outbound payload classification. */
@Mixin(value = NetworkHandler.class, remap = false)
public abstract class NetworkHandlerMixin {

    @WrapMethod(method = "sendToServer")
    private static void offscreen$send(final IPacket packet, final Operation<Void> original) {
        Mui2Adapter.INSTANCE.send(packet, () -> original.call(packet));
    }
}
