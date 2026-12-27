package com.sbancuz.offscreen;

import net.minecraft.client.gui.GuiScreen;

import com.sbancuz.offscreen.api.UIRegistry;
import com.sbancuz.offscreen.compat.ModCompat;
import com.sbancuz.offscreen.config.OffscreenDebugConfig;
import com.sbancuz.offscreen.core.Driver;
import com.sbancuz.offscreen.debug.DebugKeys;
import com.sbancuz.offscreen.integration.vanilla.VanillaUI;
import com.sbancuz.offscreen.scope.container.ServerContainerMultiplexer;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.InputEvent;

public class ClientProxy extends CommonProxy {

    @Override
    public void init(final FMLInitializationEvent event) {
        super.init(event);

        FMLCommonHandler.instance()
            .bus()
            .register(Driver.INSTANCE);
        Driver.INSTANCE.mainWindow.register();

        ServerContainerMultiplexer.INSTANCE.init(Driver.INSTANCE.mainWindow);
        ModCompat.registerClient();
        UIRegistry.register(GuiScreen.class, screen -> new VanillaUI((GuiScreen) screen));

        if (OffscreenDebugConfig.enableTestUIs) {
            DebugKeys.init();
            FMLCommonHandler.instance()
                .bus()
                .register(this);
        }
    }

    @SubscribeEvent
    public void onKeyInput(final InputEvent.KeyInputEvent event) {
        DebugKeys.onKeyInput(event);
    }
}
