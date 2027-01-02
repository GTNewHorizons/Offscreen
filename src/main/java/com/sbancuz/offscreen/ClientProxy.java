package com.sbancuz.offscreen;

import java.util.function.IntConsumer;
import java.util.function.IntFunction;
import java.util.function.IntSupplier;

import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.resources.I18n;
import net.minecraft.client.settings.KeyBinding;
import net.minecraftforge.common.MinecraftForge;

import org.lwjglx.input.Keyboard;

import com.gtnewhorizon.gtnhlib.config.ConfigurationManager;
import com.gtnewhorizons.angelica.api.options.VideoSettings;
import com.sbancuz.offscreen.api.UIRegistry;
import com.sbancuz.offscreen.compat.ModCompat;
import com.sbancuz.offscreen.config.OffscreenConfig;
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
        registerVideoSettings();

        ModCompat.registerClient();
        UIRegistry.register(GuiScreen.class, screen -> new VanillaUI((GuiScreen) screen));

        if (OffscreenDebugConfig.enableTestUIs) {
            DebugKeys.init();
            FMLCommonHandler.instance()
                .bus()
                .register(this);
        }
    }

    private static void registerVideoSettings() {
        // one instance, so that Apply saves the config file once
        final Runnable save = () -> ConfigurationManager.save(OffscreenConfig.class);
        registerFpsSlider(
            "focused_fps",
            () -> OffscreenConfig.focusedFps,
            fps -> OffscreenConfig.focusedFps = fps,
            save);
        registerFpsSlider(
            "unfocused_fps",
            () -> OffscreenConfig.unfocusedFps,
            fps -> OffscreenConfig.unfocusedFps = fps,
            save);
        VideoSettings.booleanOption(Offscreen.MODID, "offscreen.config.general.vsync")
            .tooltip("offscreen.config.general.vsync.tooltip")
            .binding(() -> OffscreenConfig.vsync, isOn -> OffscreenConfig.vsync = isOn)
            .onSave(save)
            .register();
    }

    private static void registerFpsSlider(final String settingName, final IntSupplier getter, final IntConsumer setter,
        final Runnable save) {
        final IntFunction<String> fpsText = fps -> fps == OffscreenConfig.UNCAPPED_FPS
            ? I18n.format("options.framerateLimit.max")
            : I18n.format("options.framerate", fps);
        VideoSettings.intOption(Offscreen.MODID, "offscreen.config.general." + settingName)
            .range(OffscreenConfig.MIN_FPS, OffscreenConfig.UNCAPPED_FPS)
            .valueText(fpsText)
            .tooltip("offscreen.config.general." + settingName + ".tooltip")
            .binding(getter, setter)
            .onSave(save)
            .register();
    }

    @SubscribeEvent
    public void onKeyInput(final InputEvent.KeyInputEvent event) {
        DebugKeys.onKeyInput(event);
    }
}
