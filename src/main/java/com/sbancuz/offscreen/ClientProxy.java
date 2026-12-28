package com.sbancuz.offscreen;

import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.settings.KeyBinding;
import net.minecraftforge.common.MinecraftForge;

import org.lwjglx.input.Keyboard;

import com.sbancuz.offscreen.api.UIRegistry;
import com.sbancuz.offscreen.compat.ModCompat;
import com.sbancuz.offscreen.config.OffscreenDebugConfig;
import com.sbancuz.offscreen.core.Driver;
import com.sbancuz.offscreen.debug.DebugKeys;
import com.sbancuz.offscreen.integration.vanilla.VanillaUI;
import com.sbancuz.offscreen.scope.container.ServerContainerMultiplexer;

import cpw.mods.fml.client.registry.ClientRegistry;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.InputEvent;

public class ClientProxy extends CommonProxy {

    public final static KeyBinding refreshKey = new KeyBinding(
        "key.offscreen.refresh",
        Keyboard.KEY_F6,
        "key.offscreen");
    public final static KeyBinding moveKey = new KeyBinding("key.offscreen.move", Keyboard.KEY_F7, "key.offscreen");

    @Override
    public void init(final FMLInitializationEvent event) {
        super.init(event);

        ServerContainerMultiplexer.INSTANCE.init(Driver.INSTANCE.mainWindow);
        FMLCommonHandler.instance()
            .bus()
            .register(Driver.INSTANCE);

        FMLCommonHandler.instance()
            .bus()
            .register(ServerContainerMultiplexer.INSTANCE);
        MinecraftForge.EVENT_BUS.register(Driver.INSTANCE.mainWindow);

        ClientRegistry.registerKeyBinding(moveKey);
        ClientRegistry.registerKeyBinding(refreshKey);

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
