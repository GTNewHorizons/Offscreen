package com.sbancuz.offscreen.scope.container;

import net.minecraft.network.Packet;
import net.minecraft.network.play.client.C02PacketUseEntity;
import net.minecraft.network.play.client.C08PacketPlayerBlockPlacement;
import net.minecraft.network.play.client.C0BPacketEntityAction;
import net.minecraft.network.play.client.C0DPacketCloseWindow;
import net.minecraft.network.play.client.C0EPacketClickWindow;
import net.minecraft.network.play.client.C11PacketEnchantItem;
import net.minecraft.network.play.client.C14PacketTabComplete;
import net.minecraft.network.play.client.C17PacketCustomPayload;

import com.sbancuz.offscreen.scope.container.ContainerAdapter.PayloadEffect;

import cpw.mods.fml.common.network.internal.FMLProxyPacket;

/** A packet that acts on the open container is dropped, unless the screen of the open container sent the packet. */
public final class OutboundPackets {

    private static final int OPEN_MOUNT_INVENTORY = 7;

    private final ServerContainerMultiplexer multiplexer;

    public OutboundPackets(final ServerContainerMultiplexer multiplexer) {
        this.multiplexer = multiplexer;
    }

    public void route(final Packet packet, final Runnable send) {
        final CallerScope scope = multiplexer.callerScope()
            .packetScope();
        if (scope.caller == Caller.CLOSE_LOGIC) return;
        if (scope.caller == Caller.MULTIPLEXER) {
            send.run();
        } else if (packet instanceof C14PacketTabComplete) {
            multiplexer.checkpoints.recordPlayerPacket(packet);
            send.run();
        } else if (packet instanceof C0EPacketClickWindow || packet instanceof C11PacketEnchantItem) {
            routeClick(packet, scope, send);
        } else if (packet instanceof C0DPacketCloseWindow) {
            routeClose(scope, send);
        } else if (isWorldUse(packet)) {
            routeWorldUse(packet, scope, send);
        } else if (packet instanceof C17PacketCustomPayload || packet instanceof FMLProxyPacket) {
            routePayload(packet, scope, send);
        } else {
            send.run();
        }
    }

    private void routeClick(final Packet packet, final CallerScope scope, final Runnable send) {
        int windowId = 0;
        if (packet instanceof C0EPacketClickWindow c) windowId = c.func_149548_c();
        else if (packet instanceof C11PacketEnchantItem c) windowId = c.func_149539_c();
        if (!allowsClick(windowId)) {
            ServerContainerMultiplexer.LOG.warn("click.dropped window={} active={}", windowId, multiplexer.active());
            return;
        }

        if (packet instanceof C0EPacketClickWindow) multiplexer.checkpoints.recordPlayerPacket(packet);
        scope.mayOpenGui = true;
        send.run();
    }

    /** Mods click without a screen too, such as to refill the hotbar. */
    public boolean allowsClick(final int windowId) {
        final CallerScope scope = multiplexer.callerScope()
            .packetScope();
        if (scope.caller == Caller.MULTIPLEXER) return true;
        if (!multiplexer.isIdle() || multiplexer.active().windowId != windowId) return false;
        return scope.caller != Caller.GUI || scope.isLive();
    }

    /** Handles a C0D that code sends without {@code closeScreen()}. The screen of the open container closes. */
    private void routeClose(final CallerScope scope, final Runnable send) {
        if (scope.caller != Caller.OTHER_THREAD && scope.isLive()) {
            send.run();
            scope.closedWithoutPacket = true;
            if (scope.caller == Caller.GAME) scope.place.closeTop(false);
            return;
        }

        ServerContainerMultiplexer.LOG.warn("close.dropped active={}", multiplexer.active());
        // vanilla clears the cursor along with a C0D
        if (scope.caller != Caller.OTHER_THREAD && multiplexer.isIdle())
            multiplexer.checkpoints.waitForContents(multiplexer.active(), () -> {});
    }

    private boolean isWorldUse(final Packet packet) {
        if (packet instanceof C08PacketPlayerBlockPlacement) return true;
        if (packet instanceof C02PacketUseEntity c) return c.func_149565_c() == C02PacketUseEntity.Action.INTERACT;
        return packet instanceof C0BPacketEntityAction c && c.func_149513_d() == OPEN_MOUNT_INVENTORY;
    }

    /**
     * When an interaction opens a container, the server closes the open one. {@link ServerContainerMultiplexer#release}
     * closes the open container without a loss of items.
     */
    private void routeWorldUse(final Packet packet, final CallerScope scope, final Runnable send) {
        final boolean isOtherThread = scope.caller == Caller.OTHER_THREAD;
        final boolean isInventoryOpen = multiplexer.active()
            .isPlayerInventory();
        if (!multiplexer.isIdle() || (isOtherThread && !isInventoryOpen)) {
            ServerContainerMultiplexer.LOG.warn("use.dropped active={}", multiplexer.active());
            return;
        }
        if (isOtherThread) {
            send.run();
            return;
        }

        if (!isInventoryOpen) multiplexer.release();
        send.run();
        if (OpeningUse.recordPacket(packet) instanceof OpeningUse use) multiplexer.checkpoints.recordUse(use);
        if (!isInventoryOpen) multiplexer.proveOpenContainer(() -> {});
    }

    private void routePayload(final Packet packet, final CallerScope scope, final Runnable send) {
        final PayloadEffect effect = classify(packet, scope);
        if (effect == PayloadEffect.DROP) return;
        if (effect == PayloadEffect.ACTS_ON_OPEN_CONTAINER && !scope.isLive()) {
            ServerContainerMultiplexer.LOG.warn("payload.dropped active={}", multiplexer.active());
            return;
        }

        if (effect != PayloadEffect.NEUTRAL) scope.mayOpenGui = true;
        send.run();
        if (effect == PayloadEffect.CLOSES_GUI && scope.caller != Caller.OTHER_THREAD) multiplexer.checkOpenContainer();
    }

    private PayloadEffect classify(final Packet packet, final CallerScope scope) {
        if (packet instanceof C17PacketCustomPayload c && c.func_149559_c()
            .startsWith("MC|")) {
            return switch (c.func_149559_c()) {
                case "MC|TrSel", "MC|Beacon", "MC|ItemName" -> PayloadEffect.ACTS_ON_OPEN_CONTAINER;
                default -> PayloadEffect.NEUTRAL;
            };
        }

        for (final ContainerAdapter a : multiplexer.adapters()) {
            final PayloadEffect effect = a.classifyPayload(packet);
            if (effect != PayloadEffect.UNKNOWN) return effect;
        }
        // a packet from a container screen usually acts on the container, and a packet from another screen may open a
        // GUI
        if (scope.caller != Caller.GUI) return PayloadEffect.NEUTRAL;
        if (scope.place.gatingContainer() == null) return PayloadEffect.OPENS_GUI;
        return PayloadEffect.ACTS_ON_OPEN_CONTAINER;
    }
}
