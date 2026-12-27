package com.sbancuz.offscreen.compat;

import com.sbancuz.offscreen.core.Driver;
import com.sbancuz.offscreen.integration.chromatictooltips.TooltipScope;
import com.sbancuz.offscreen.integration.mui2.Mui2Adapter;
import com.sbancuz.offscreen.integration.mui2.MuiScope;
import com.sbancuz.offscreen.integration.nei.NeiAdapter;
import com.sbancuz.offscreen.integration.nei.NeiScope;
import com.sbancuz.offscreen.scope.container.ServerContainerMultiplexer;

import cpw.mods.fml.common.Loader;

public enum ModCompat {

    NEI("NotEnoughItems", () -> {
        ServerContainerMultiplexer.INSTANCE.registerAdapter(NeiAdapter.INSTANCE);
        Driver.INSTANCE.modScopes.add(NeiScope::new);
    }),
    CHROMATIC_TOOLTIPS("chromatictooltips", () -> Driver.INSTANCE.modScopes.add(TooltipScope::new)),
    MODULAR_UI2("modularui2", () -> {
        Mui2Compat.registerClient();
        ServerContainerMultiplexer.INSTANCE.registerAdapter(Mui2Adapter.INSTANCE);
        Driver.INSTANCE.modScopes.add(MuiScope::new);
    });

    private final String modId;
    private final Runnable clientIntegration;
    private volatile Boolean loaded;

    ModCompat(final String modId, final Runnable clientIntegration) {
        this.modId = modId;
        this.clientIntegration = clientIntegration;
    }

    public static void registerClient() {
        for (final ModCompat mod : values()) {
            if (mod.isLoaded()) mod.clientIntegration.run();
        }
    }

    public String modId() {
        return modId;
    }

    public boolean isLoaded() {
        Boolean cached = loaded;
        if (cached == null) {
            cached = Loader.isModLoaded(modId);
            loaded = cached;
        }
        return cached;
    }
}
