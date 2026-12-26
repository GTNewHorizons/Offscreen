package com.sbancuz.offscreen.integration.angelica;

import java.util.function.Consumer;
import java.util.function.Supplier;

import net.minecraft.client.resources.I18n;

import com.google.common.collect.ImmutableList;
import com.gtnewhorizon.gtnhlib.config.ConfigurationManager;
import com.sbancuz.offscreen.config.OffscreenConfig;

import me.jellysquid.mods.sodium.client.gui.options.Option;
import me.jellysquid.mods.sodium.client.gui.options.OptionGroup;
import me.jellysquid.mods.sodium.client.gui.options.OptionImpl;
import me.jellysquid.mods.sodium.client.gui.options.OptionPage;
import me.jellysquid.mods.sodium.client.gui.options.control.SliderControl;
import me.jellysquid.mods.sodium.client.gui.options.control.TickBoxControl;
import me.jellysquid.mods.sodium.client.gui.options.storage.OptionStorage;

/** Edits {@link OffscreenConfig} in Angelica's video settings, and saves the config file on Apply. */
public final class VideoSettingsTab implements OptionStorage<Void> {

    public OptionPage createPage() {
        final OptionGroup fpsLimits = OptionGroup.createBuilder()
            .add(
                createFpsSlider(
                    "focused_fps",
                    () -> OffscreenConfig.focusedFps,
                    fps -> OffscreenConfig.focusedFps = fps))
            .add(
                createFpsSlider(
                    "unfocused_fps",
                    () -> OffscreenConfig.unfocusedFps,
                    fps -> OffscreenConfig.unfocusedFps = fps))
            .build();
        final OptionGroup presentation = OptionGroup.createBuilder()
            .add(
                createOption(boolean.class, "vsync").setControl(TickBoxControl::new)
                    .setBinding((data, isOn) -> OffscreenConfig.vsync = isOn, data -> OffscreenConfig.vsync)
                    .build())
            .build();
        return new OptionPage(I18n.format("offscreen.video_settings.tab"), ImmutableList.of(fpsLimits, presentation));
    }

    private Option<Integer> createFpsSlider(final String settingName, final Supplier<Integer> getter,
        final Consumer<Integer> setter) {
        return createOption(int.class, settingName)
            .setControl(
                option -> new SliderControl(
                    option,
                    OffscreenConfig.MIN_FPS,
                    OffscreenConfig.UNCAPPED_FPS,
                    1,
                    this::formatFps))
            .setBinding((data, fps) -> setter.accept(fps), data -> getter.get())
            .build();
    }

    private <T> OptionImpl.Builder<Void, T> createOption(final Class<T> type, final String settingName) {
        return OptionImpl.createBuilder(type, this)
            .setName(I18n.format("offscreen.config.general." + settingName))
            .setTooltip(I18n.format("offscreen.config.general." + settingName + ".tooltip"));
    }

    private String formatFps(final int fps) {
        return fps == OffscreenConfig.UNCAPPED_FPS ? I18n.format("options.framerateLimit.max")
            : I18n.format("options.framerate", fps);
    }

    @Override
    public Void getData() {
        return null;
    }

    @Override
    public void save() {
        ConfigurationManager.save(OffscreenConfig.class);
    }
}
