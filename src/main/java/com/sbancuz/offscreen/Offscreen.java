package com.sbancuz.offscreen;

import java.util.Collections;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.MissingModsException;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.SidedProxy;
import cpw.mods.fml.common.event.FMLConstructionEvent;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPostInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.common.event.FMLServerStartingEvent;
import cpw.mods.fml.common.versioning.VersionParser;

@Mod(
    modid = Offscreen.MODID,
    version = Tags.VERSION,
    name = "Offscreen",
    acceptedMinecraftVersions = "[1.7.10]",
    dependencies = "required-after:lwjgl3ify;after:" + Offscreen.ANGELICA + ";after:modularui2;after:NotEnoughItems")
public class Offscreen {

    public static final String MODID = "offscreen";
    static final String ANGELICA = "angelica@[2.3.0,)";
    public static final Logger LOG = LogManager.getLogger(MODID);

    @SidedProxy(clientSide = "com.sbancuz.offscreen.ClientProxy", serverSide = "com.sbancuz.offscreen.CommonProxy")
    public static CommonProxy proxy;

    /** Angelica isn't a required dependency, because dedicated servers run without it. */
    @Mod.EventHandler
    public void construct(FMLConstructionEvent event) {
        if (event.getSide()
            .isClient() && !Loader.isModLoaded("angelica"))
            throw new MissingModsException(Collections.singleton(VersionParser.parseVersionReference(ANGELICA)));
    }

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        proxy.preInit(event);
    }

    @Mod.EventHandler
    // load "Do your mod setup. Build whatever data structures you care about. Register recipes." (Remove if not needed)
    public void init(FMLInitializationEvent event) {
        proxy.init(event);
    }

    @Mod.EventHandler
    // postInit "Handle interaction with other mods, complete your setup based on this." (Remove if not needed)
    public void postInit(FMLPostInitializationEvent event) {
        proxy.postInit(event);
    }

    @Mod.EventHandler
    // register server commands in this event handler (Remove if not needed)
    public void serverStarting(FMLServerStartingEvent event) {
        proxy.serverStarting(event);
    }
}
