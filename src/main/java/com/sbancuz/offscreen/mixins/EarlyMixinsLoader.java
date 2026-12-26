package com.sbancuz.offscreen.mixins;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.gtnewhorizon.gtnhmixins.IEarlyMixinLoader;

import cpw.mods.fml.relauncher.FMLLaunchHandler;
import cpw.mods.fml.relauncher.IFMLLoadingPlugin;

@IFMLLoadingPlugin.MCVersion("1.7.10")
public class EarlyMixinsLoader implements IFMLLoadingPlugin, IEarlyMixinLoader {

    private static final String ANGELICA_COREMOD = "com.gtnewhorizons.angelica.loading.AngelicaTweaker";

    @Override
    public String[] getASMTransformerClass() {
        return null;
    }

    @Override
    public String getModContainerClass() {
        return null;
    }

    @Override
    public String getSetupClass() {
        return null;
    }

    @Override
    public void injectData(Map<String, Object> data) {}

    @Override
    public String getAccessTransformerClass() {
        return null;
    }

    @Override
    public String getMixinConfig() {
        return "mixins.offscreen.early.json";
    }

    @Override
    public List<String> getMixins(Set<String> loadedCoreMods) {
        List<String> mixins = new ArrayList<>();

        if (FMLLaunchHandler.side()
            .isClient()) {
            mixins.add("GuiContainerAccessor");
            mixins.add("GuiScreenAccessor");
            mixins.add("GuiScreenBackground");
            mixins.add("GuiTextFieldMixin");
            mixins.add("EntityRendererFocus");
            mixins.add("MinecraftAccessor");

            // Not in @Mod dependencies: dedicated servers run without Angelica.
            if (!loadedCoreMods.contains(ANGELICA_COREMOD)) {
                throw new IllegalStateException("Offscreen requires Angelica on the client");
            }
            mixins.add("NetworkManagerMixin");
            mixins.add("MinecraftMixin");
            mixins.add("GuiContainerMixin");
            mixins.add("PlayerControllerMPMixin");
            mixins.add("EntityClientPlayerMPMixin");
            mixins.add("VideoOptionsScreenMixin");
        }

        return mixins;
    }
}
