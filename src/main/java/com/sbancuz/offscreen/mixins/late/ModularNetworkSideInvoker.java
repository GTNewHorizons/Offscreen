package com.sbancuz.offscreen.mixins.late;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import com.cleanroommc.modularui.network.ModularNetworkSide;
import com.cleanroommc.modularui.value.sync.ModularSyncManager;

import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;

@Mixin(value = ModularNetworkSide.class, remap = false)
public interface ModularNetworkSideInvoker {

    @Invoker(value = "deactivate", remap = false)
    void offscreen$deactivate(int networkId, boolean dispose);

    @Accessor(value = "inverseActiveScreens", remap = false)
    Reference2IntOpenHashMap<ModularSyncManager> offscreen$getNetworkIds();
}
