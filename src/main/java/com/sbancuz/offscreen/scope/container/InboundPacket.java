package com.sbancuz.offscreen.scope.container;

import java.util.Set;

import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.network.Packet;
import net.minecraft.network.play.server.S03PacketTimeUpdate;
import net.minecraft.network.play.server.S06PacketUpdateHealth;
import net.minecraft.network.play.server.S07PacketRespawn;
import net.minecraft.network.play.server.S12PacketEntityVelocity;
import net.minecraft.network.play.server.S14PacketEntity;
import net.minecraft.network.play.server.S18PacketEntityTeleport;
import net.minecraft.network.play.server.S19PacketEntityHeadLook;
import net.minecraft.network.play.server.S1CPacketEntityMetadata;
import net.minecraft.network.play.server.S20PacketEntityProperties;
import net.minecraft.network.play.server.S21PacketChunkData;
import net.minecraft.network.play.server.S22PacketMultiBlockChange;
import net.minecraft.network.play.server.S23PacketBlockChange;
import net.minecraft.network.play.server.S26PacketMapChunkBulk;
import net.minecraft.network.play.server.S29PacketSoundEffect;
import net.minecraft.network.play.server.S2APacketParticles;
import net.minecraft.network.play.server.S2EPacketCloseWindow;
import net.minecraft.network.play.server.S2FPacketSetSlot;
import net.minecraft.network.play.server.S30PacketWindowItems;
import net.minecraft.network.play.server.S31PacketWindowProperty;
import net.minecraft.network.play.server.S32PacketConfirmTransaction;
import net.minecraft.network.play.server.S3APacketTabComplete;

import com.sbancuz.offscreen.scope.ScopePipeline;
import com.sbancuz.offscreen.scope.ScreenScope;
import com.sbancuz.offscreen.window.MainWindow;
import com.sbancuz.offscreen.window.ScreenPlace;

/**
 * Runs the vanilla handler of one packet with the screen of the active container as the current screen. The server may
 * open several GUIs, and {@link ServerCheckpoints} has the place for each one.
 */
public final class InboundPacket {

    /** Frequent packets with handlers that don't touch a GUI. */
    public static final Set<Class<?>> WORLD_PACKETS = Set.of(
        S03PacketTimeUpdate.class,
        S12PacketEntityVelocity.class,
        S14PacketEntity.class,
        S14PacketEntity.S15PacketEntityRelMove.class,
        S14PacketEntity.S16PacketEntityLook.class,
        S14PacketEntity.S17PacketEntityLookMove.class,
        S18PacketEntityTeleport.class,
        S19PacketEntityHeadLook.class,
        S1CPacketEntityMetadata.class,
        S20PacketEntityProperties.class,
        S21PacketChunkData.class,
        S22PacketMultiBlockChange.class,
        S23PacketBlockChange.class,
        S26PacketMapChunkBulk.class,
        S29PacketSoundEffect.class,
        S2APacketParticles.class);

    private final Minecraft mc = Minecraft.getMinecraft();
    private final ServerContainerMultiplexer multiplexer;
    private final MainWindow mainWindow;
    private final Packet packet;

    private @Nullable ScreenPlace activePlace;
    private @Nullable GuiContainer openedScreen;
    private @Nullable ScreenPlace openedPlace;
    public boolean checksOpenContainer;

    public InboundPacket(final ServerContainerMultiplexer multiplexer, final Packet packet) {
        this.multiplexer = multiplexer;
        this.mainWindow = multiplexer.mainWindow;
        this.packet = packet;
    }

    public void handle(final Runnable handler) {
        if (packet instanceof S07PacketRespawn) {
            // the world changes, and its screens are the main window's
            new CallerScope(multiplexer, Caller.MAIN_SCREEN_CHANGE, mainWindow).run(handler);
            if (multiplexer.isInWorld()) multiplexer.onRespawn();
            return;
        }
        if (isAnswerOrClose()) return;

        final boolean isUnexplained = isForUnknownWindow();
        final GuiScreen mainScreen = mainWindow.screen();
        boolean hasFailed = true;
        try {
            runHandler(handler);
            hasFailed = false;
        } finally {
            if (multiplexer.isInWorld()) {
                recordChanges(mainScreen);
                if (isUnexplained || (hasFailed && multiplexer.checkpoints.awaited != null)) multiplexer.reset();
                if (packet instanceof S06PacketUpdateHealth s && s.func_149332_c() <= 0f) multiplexer.onDeath();
                mainWindow.restoreIngameFocus();
            }
        }
    }

    /**
     * Returns whether the packet is handled. Vanilla has to handle a rejected click of the player, and confirms the
     * click.
     */
    private boolean isAnswerOrClose() {
        if (packet instanceof S3APacketTabComplete) return multiplexer.checkpoints.onTabComplete();
        if (packet instanceof S32PacketConfirmTransaction s) {
            return multiplexer.checkpoints
                .onConfirmTransaction(s.func_148889_c(), s.func_148890_d(), s.func_148888_e());
        }
        if (!(packet instanceof S2EPacketCloseWindow)) return false;
        multiplexer.onServerClosed();
        return true;
    }

    private boolean isForUnknownWindow() {
        int windowId = 0;
        if (packet instanceof S2FPacketSetSlot s) windowId = s.func_149175_c();
        else if (packet instanceof S30PacketWindowItems s) windowId = s.func_148911_c();
        else if (packet instanceof S31PacketWindowProperty s) windowId = s.func_149182_c();
        else if (packet instanceof S32PacketConfirmTransaction s) windowId = s.func_148889_c();

        final boolean isKnown = windowId <= 0 || windowId == multiplexer.active().windowId;
        return !isKnown && multiplexer.resets() == 0;
    }

    private void runHandler(final Runnable handler) {
        activePlace = multiplexer.placeOf(multiplexer.active());
        if (activePlace == null && mainWindow.gatingContainer() == null) activePlace = mainWindow;
        final GuiScreen screen = activePlace == null ? null : activePlace.screen();

        multiplexer.handledPacket = this;
        try {
            ScopePipeline
                .of(
                    new CallerScope(multiplexer, Caller.PACKET_HANDLER, mainWindow),
                    new ScreenScope(mainWindow, screen, multiplexer.active().clientContainer))
                .run(handler);
        } finally {
            multiplexer.handledPacket = null;
        }
    }

    public void show(@Nullable final GuiScreen incoming) {
        if (incoming == null) {
            closeGui();
            return;
        }

        final ServerContainer known = multiplexer.containerOf(incoming);
        final boolean isOpenedByServer = known == null && incoming instanceof GuiContainer;
        // the server may have switched to the inventory
        if (known != null) checksOpenContainer = true;
        final ScreenPlace place = multiplexer.placeOfOpenedGui(isOpenedByServer);
        final GuiScreen shown = place == null ? incoming : place.show(incoming);

        // the handler sets the window id of `openContainer` after this call
        mc.currentScreen = shown;
        if (!(shown instanceof GuiContainer gc) || gc.inventorySlots == null) return;
        mc.thePlayer.openContainer = gc.inventorySlots;
        if (!isOpenedByServer) return;
        openedScreen = gc;
        openedPlace = place;
    }

    public void closeGui() {
        checksOpenContainer = true;
        mc.currentScreen = null;
        if (activePlace == mainWindow) mainWindow.changeScreen(null);
        else if (activePlace != null) activePlace.removeScreensOf(multiplexer.active());
    }

    private void recordChanges(@Nullable final GuiScreen mainScreen) {
        if (packet instanceof S2FPacketSetSlot s && s.func_149175_c() == -1) multiplexer.checkpoints.onContents();
        // a handler may have set the window id of the inventory container
        mc.thePlayer.inventoryContainer.windowId = 0;

        // a container without a window id exists only on the client
        final boolean isOpened = openedScreen != null && openedScreen.inventorySlots.windowId != 0
            && multiplexer.containerOf(openedScreen) == null;
        if (isOpened) multiplexer.onServerOpened(openedScreen, openedPlace);
        mainWindow.onScreenChanged(mainScreen);
        if (checksOpenContainer) multiplexer.checkOpenContainer();
    }
}
