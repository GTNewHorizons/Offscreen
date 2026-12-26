package com.sbancuz.offscreen.config;

import com.gtnewhorizon.gtnhlib.config.Config;
import com.sbancuz.offscreen.Offscreen;

@Config(modid = Offscreen.MODID, category = "general")
@Config.LangKey("offscreen.config.category.general")
@Config.Comment("Doesn't affect the main window")
public class OffscreenConfig {

    @Config.Ignore
    public static final int MIN_FPS = 1;
    @Config.Ignore
    public static final int UNCAPPED_FPS = 260;

    @Config.LangKey("offscreen.config.general.focused_fps")
    @Config.Comment("FPS limit when focused. " + UNCAPPED_FPS + " is uncapped")
    @Config.DefaultInt(60)
    @Config.RangeInt(min = MIN_FPS, max = UNCAPPED_FPS)
    public static int focusedFps;

    @Config.LangKey("offscreen.config.general.unfocused_fps")
    @Config.Comment("FPS limit when not focused. " + UNCAPPED_FPS + " is uncapped")
    @Config.DefaultInt(10)
    @Config.RangeInt(min = MIN_FPS, max = UNCAPPED_FPS)
    public static int unfocusedFps;

    @Config.LangKey("offscreen.config.general.vsync")
    @Config.Comment("Prevents tearing")
    @Config.DefaultBoolean(false)
    public static boolean vsync;
}
