package com.sbancuz.offscreen.integration.mui2;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.network.Packet;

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
import com.cleanroommc.modularui.screen.PanelManager;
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

public final class Mui2Adapter implements ContainerAdapter {

    public static final Mui2Adapter INSTANCE = new Mui2Adapter();
    private static final int NO_NETWORK_ID = -1;

    private final ThreadLocal<IPacket> sending = new ThreadLocal<>();

    private Mui2Adapter() {}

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

    @Override
    public SlotOnClose slotOnClose(final Container clientContainer, final Slot slot) {
        if (!(slot instanceof ModularSlot ms)) return ContainerAdapter.super.slotOnClose(clientContainer, slot);
        if (ms.isPhantom() || slot instanceof ModularCraftingSlot) {
            return SlotOnClose.KEEPS_ITEMS;
        }
        return ContainerAdapter.super.slotOnClose(clientContainer, slot);
    }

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
        // the server would switch to the container of the client screen that is shown again
        if (p instanceof ReopenGuiPacket) return PayloadEffect.DROP;

        final ServerContainerMultiplexer multiplexer = ServerContainerMultiplexer.INSTANCE;
        if (p instanceof CloseAllGuiPacket)
            return multiplexer.hasContainerOf(this) ? PayloadEffect.DROP : PayloadEffect.NEUTRAL;
        if (!(p instanceof CloseGuiPacket)) return PayloadEffect.UNKNOWN;
        // the server closes whatever is open
        if (multiplexer.callerScope()
            .isLive()) return PayloadEffect.CLOSES_GUI;
        return isInventoryQuiet(multiplexer) ? PayloadEffect.NEUTRAL : PayloadEffect.DROP;
    }

    private boolean isInventoryQuiet(final ServerContainerMultiplexer multiplexer) {
        return multiplexer.isIdle() && multiplexer.active()
            .isPlayerInventory() && multiplexer.playerInventoryDropsNothing();
    }

    @Override
    public void closeOnServer(final ServerContainer c, final ServerContainerMultiplexer multiplexer,
        final boolean isFinal) {
        final int networkId = networkIdOf(c);
        final Runnable dispose = () -> NetworkHandler.sendToServer(new CloseGuiPacket(networkId, true));
        if (networkId != NO_NETWORK_ID && isFinal) {
            // closes the container like a C0D, and ends the session on the server too
            multiplexer.runAsMultiplexer(dispose);
            return;
        }
        ContainerAdapter.super.closeOnServer(c, multiplexer, isFinal);
        // a reopened container has a new session. The end of a session closes the inventory too, and may drop items
        if (networkId != NO_NETWORK_ID && multiplexer.playerInventoryDropsNothing())
            multiplexer.runAsMultiplexer(dispose);
    }

    @Override
    public void onContainerClosed(final ServerContainer c) {
        final int networkId = networkIdOf(c);
        if (networkId == NO_NETWORK_ID) return;
        final PanelManager panels = ((ModularContainer) c.clientContainer).getScreen()
            .getPanelManager();
        if (panels.isClosed()) panels.dispose();
        clientNetwork().offscreen$deactivate(networkId, true);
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
        if (multiplexer.hasContainerOf(this) || !isInventoryQuiet(multiplexer)) return;
        multiplexer.runAsMultiplexer(() -> NetworkHandler.sendToServer(new CloseAllGuiPacket()));
        ModularNetwork.CLIENT.closeAll(Minecraft.getMinecraft().thePlayer, false);
    }
}
