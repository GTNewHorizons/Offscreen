package com.sbancuz.offscreen.integration.mui2;

import java.lang.reflect.Field;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.network.Packet;
import net.minecraft.network.play.client.C0DPacketCloseWindow;

import com.cleanroommc.modularui.ModularUI;
import com.cleanroommc.modularui.api.IMuiScreen;
import com.cleanroommc.modularui.network.IPacket;
import com.cleanroommc.modularui.network.ModularNetwork;
import com.cleanroommc.modularui.network.NetworkHandler;
import com.cleanroommc.modularui.network.packets.CloseAllGuiPacket;
import com.cleanroommc.modularui.network.packets.CloseGuiPacket;
import com.cleanroommc.modularui.network.packets.OpenGuiPacket;
import com.cleanroommc.modularui.network.packets.PacketSyncHandler;
import com.cleanroommc.modularui.network.packets.ReopenGuiPacket;
import com.cleanroommc.modularui.network.packets.SyncConfig;
import com.cleanroommc.modularui.screen.ModularContainer;
import com.cleanroommc.modularui.value.sync.ModularSyncManager;
import com.cleanroommc.modularui.widgets.slot.ModularCraftingSlot;
import com.cleanroommc.modularui.widgets.slot.ModularSlot;
import com.sbancuz.offscreen.mixins.late.ClientScreenHandlerAccessor;
import com.sbancuz.offscreen.mixins.late.ModularNetworkSideInvoker;
import com.sbancuz.offscreen.scope.container.ContainerAdapter;
import com.sbancuz.offscreen.scope.container.ServerContainer;
import com.sbancuz.offscreen.scope.container.ServerContainerMultiplexer;

import cpw.mods.fml.common.network.internal.FMLProxyPacket;
import it.unimi.dsi.fastutil.objects.Reference2IntMap;

/** ModularUI2 adapter. Loaded only when ModularUI2 is present. */
public final class Mui2Adapter implements ContainerAdapter {

    public static final Mui2Adapter INSTANCE = new Mui2Adapter();
    private static final int NO_NETWORK_ID = -1;

    /** The packet that ModularUI2's {@code NetworkHandler} is sending on this thread. */
    private final ThreadLocal<IPacket> sending = new ThreadLocal<>();

    private Mui2Adapter() {}

    /** Runs {@code send}. Meanwhile {@link #classifyPayload} classifies the outbound payload by {@code packet}. */
    public void send(final IPacket packet, final Runnable send) {
        sending.set(packet);
        try {
            send.run();
        } finally {
            sending.remove();
        }
    }

    @Override
    public boolean handles(final GuiScreen screen) {
        return screen instanceof IMuiScreen mui && SyncedMui2UI.isServerBound(mui.getScreen());
    }

    /** ModularUI2 slots have an empty dummy inventory. The player inventory is behind their item handler. */
    @Override
    public int playerInventoryIndex(final Slot slot) {
        if (slot instanceof ModularSlot ms && ModularSlot.isPlayerSlot(ms)) return ms.getSlotIndex();
        return ContainerAdapter.super.playerInventoryIndex(slot);
    }

    /** Phantom and crafting-result slots don't own a stack. Other slots fall under the generic rules. */
    @Override
    public SlotOnClose slotOnClose(final Container clientContainer, final Slot slot) {
        if (!(slot instanceof ModularSlot ms)) return ContainerAdapter.super.slotOnClose(clientContainer, slot);
        if (ms.isPhantom() || slot instanceof ModularCraftingSlot) {
            return SlotOnClose.KEEPS_ITEMS;
        }
        return ContainerAdapter.super.slotOnClose(clientContainer, slot);
    }

    /** The close hook of ModularUI2 is {@code onModularContainerClosed}. */
    @Override
    public boolean hasCloseLogic(final Container clientContainer) {
        if (!(clientContainer instanceof ModularContainer))
            return ContainerAdapter.super.hasCloseLogic(clientContainer);
        return declaresMethod(clientContainer.getClass(), ModularContainer.class, "onModularContainerClosed");
    }

    @Override
    public PayloadEffect classifyPayload(final Packet packet) {
        final IPacket p = sending.get();
        if (p == null || !(packet instanceof FMLProxyPacket fp) || !ModularUI.ID.equals(fp.channel())) {
            return PayloadEffect.UNKNOWN;
        }
        if (p instanceof PacketSyncHandler || p instanceof SyncConfig) return PayloadEffect.NEUTRAL;
        if (p instanceof OpenGuiPacket) return PayloadEffect.OPENS_GUI;
        final ServerContainerMultiplexer multiplexer = ServerContainerMultiplexer.INSTANCE;
        if (p instanceof CloseAllGuiPacket)
            return multiplexer.hasOpenContainerOf(this) ? PayloadEffect.DROP : PayloadEffect.NEUTRAL;
        if (!(p instanceof ReopenGuiPacket || p instanceof CloseGuiPacket)) return PayloadEffect.UNKNOWN;

        final int active = networkIdOf(multiplexer.activeContainer());
        final boolean forActive = active >= 0 && networkIdIn(p) == active;
        // the client never needs to reopen anything but the active container itself (a no-op)
        if (p instanceof ReopenGuiPacket) return forActive ? PayloadEffect.NEUTRAL : PayloadEffect.DROP;
        // CloseGui closes whatever the server has open: only for the active container itself, or while that is harmless
        if (forActive && multiplexer.routing()
            .actsForActiveView()) return PayloadEffect.CLOSES_GUI;
        return multiplexer.idleAtQuietPlayerInventory() ? PayloadEffect.NEUTRAL : PayloadEffect.DROP;
    }

    /** The private {@code networkId} of ReopenGuiPacket and CloseGuiPacket, or -1. */
    private int networkIdIn(final IPacket p) {
        try {
            final Field f = p.getClass()
                .getDeclaredField("networkId");
            f.setAccessible(true);
            return f.getInt(p);
        } catch (final ReflectiveOperationException | RuntimeException e) {
            return -1;
        }
    }

    @Override
    public void closeOnServer(final ServerContainer b, final ServerContainerMultiplexer multiplexer,
        final boolean finalClose) {
        final int networkId = networkIdOf(b);
        final Runnable dispose = () -> NetworkHandler.sendToServer(new CloseGuiPacket(networkId, true));
        if (networkId >= 0 && finalClose) {
            // instead of C0D: closes the open container and disposes the server session
            multiplexer.runAsMultiplexer(dispose);
            return;
        }
        multiplexer.sendAsMultiplexer(new C0DPacketCloseWindow(b.windowId));
        // a replay opens a new session. Disposing this one closes the inventory too, which may drop items
        if (networkId >= 0 && multiplexer.playerInventoryDropsNothing()) multiplexer.runAsMultiplexer(dispose);
    }

    @Override
    public void onContainerClosed(final ServerContainer b) {
        final int networkId = networkIdOf(b);
        if (networkId != NO_NETWORK_ID) clientNetwork().offscreen$deactivate(networkId, true);
    }

    private int networkIdOf(final ServerContainer c) {
        if (!(c.clientContainer instanceof ModularContainer modular) || modular.isClientOnly()) return NO_NETWORK_ID;
        final Reference2IntMap<ModularSyncManager> networkIds = clientNetwork().offscreen$getNetworkIds();
        final ModularSyncManager syncManager = modular.getSyncManager();
        return networkIds.containsKey(syncManager) ? networkIds.getInt(syncManager) : NO_NETWORK_ID;
    }

    private ModularNetworkSideInvoker clientNetwork() {
        final Object client = ModularNetwork.CLIENT;
        return (ModularNetworkSideInvoker) client;
    }

    @Override
    public void detachFromMainWindow(final GuiScreen screen) {
        if (!(screen instanceof IMuiScreen mui)) return;
        if (ClientScreenHandlerAccessor.getCurrentScreenMui() == mui.getScreen()) {
            ClientScreenHandlerAccessor.setCurrentScreenMui(null);
        }
        if (ClientScreenHandlerAccessor.getLastMui() == mui) ClientScreenHandlerAccessor.setLastMui(null);
        ClientScreenHandlerAccessor.getMuiStack()
            .remove(mui);
    }

    /** The server keeps sessions by player UUID across a respawn: close them all once that is harmless. */
    @Override
    public void afterRespawn(final ServerContainerMultiplexer multiplexer) {
        if (multiplexer.hasOpenContainerOf(this) || !multiplexer.idleAtQuietPlayerInventory()) return;
        multiplexer.runAsMultiplexer(() -> NetworkHandler.sendToServer(new CloseAllGuiPacket()));
        ModularNetwork.CLIENT.closeAll(Minecraft.getMinecraft().thePlayer, false);
    }
}
