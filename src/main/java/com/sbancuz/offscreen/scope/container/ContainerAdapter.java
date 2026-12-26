package com.sbancuz.offscreen.scope.container;

import java.lang.reflect.Method;
import java.util.regex.PatternSyntaxException;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.Entity;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.ContainerChest;
import net.minecraft.inventory.ContainerEnchantment;
import net.minecraft.inventory.ContainerHorseInventory;
import net.minecraft.inventory.ContainerRepair;
import net.minecraft.inventory.InventoryCraftResult;
import net.minecraft.inventory.InventoryCrafting;
import net.minecraft.inventory.InventoryMerchant;
import net.minecraft.inventory.Slot;
import net.minecraft.inventory.SlotCrafting;
import net.minecraft.inventory.SlotMerchantResult;
import net.minecraft.network.Packet;
import net.minecraft.network.play.client.C0DPacketCloseWindow;
import net.minecraft.tileentity.TileEntity;

import com.sbancuz.offscreen.config.ContainerProtocolConfig;

/**
 * Knowledge about one UI family where the generic rules are not enough. Every method but
 * {@link #handles} has a generic default, which is all vanilla needs. Third parties
 * register adapters the same way the built-in integrations do.
 */
public interface ContainerAdapter {

    enum PayloadEffect {
        /** acts on the server's open container: only the active view may send it */
        ACTS_ON_OPEN_CONTAINER,
        /** makes the server open or switch a GUI: what opens goes to the view that sent it */
        OPENS_GUI,
        /** may make the server close the open container: the client checks what is open afterwards */
        CLOSES_GUI,
        /** addressed by session, coordinates or entity, or without effect on the server slot */
        NEUTRAL,
        /** must not leave the client in the current state */
        DROP,
        /** the adapter does not know the packet: the code that sends it decides */
        UNKNOWN
    }

    enum SlotOnClose {
        DROPS_ITEMS,
        KEEPS_ITEMS,
        /** no rule applies; {@code pinUnknownSlots} decides */
        UNKNOWN
    }

    ContainerAdapter VANILLA = screen -> true;

    boolean handles(GuiScreen screen);

    /** The player inventory index that {@code slot} stands for, or -1 for a slot of another inventory. */
    default int playerInventoryIndex(final Slot slot) {
        if (slot.inventory == Minecraft.getMinecraft().thePlayer.inventory) return slot.getSlotIndex();
        return -1;
    }

    default SlotOnClose slotOnClose(final Container clientContainer, final Slot slot) {
        if (slot instanceof SlotCrafting || slot instanceof SlotMerchantResult) return SlotOnClose.KEEPS_ITEMS;
        if (slot.inventory instanceof InventoryCraftResult) return SlotOnClose.KEEPS_ITEMS;
        if (slot.inventory instanceof InventoryCrafting || slot.inventory instanceof InventoryMerchant) {
            return SlotOnClose.DROPS_ITEMS;
        }
        if (clientContainer instanceof ContainerRepair || clientContainer instanceof ContainerEnchantment)
            return SlotOnClose.DROPS_ITEMS;

        if (slot.inventory instanceof TileEntity || slot.inventory instanceof Entity) return SlotOnClose.KEEPS_ITEMS;
        if (clientContainer instanceof ContainerChest || clientContainer instanceof ContainerHorseInventory)
            return SlotOnClose.KEEPS_ITEMS;
        return configuredSlotOnClose(clientContainer);
    }

    private SlotOnClose configuredSlotOnClose(final Container clientContainer) {
        final String name = clientContainer.getClass()
            .getName();

        try {
            for (final String p : ContainerProtocolConfig.persistentContainers) {
                if (name.matches(p)) return SlotOnClose.KEEPS_ITEMS;
            }
        } catch (final PatternSyntaxException e) {
            ServerContainerMultiplexer.LOG.warn("[Containers] bad persistentContainers pattern", e);
        }
        return SlotOnClose.UNKNOWN;
    }

    default boolean declaresMethod(final Class<?> cls, final Class<?> stopAt, final String... names) {
        for (Class<?> c = cls; c != null && c != stopAt; c = c.getSuperclass()) {
            try {
                for (final Method m : c.getDeclaredMethods()) {
                    for (final String n : names) if (m.getName()
                        .equals(n)) return true;
                }
            } catch (final LinkageError e) {
                // a signature names a class that does not exist on the client: nothing to see here
            }
        }
        return false;
    }

    default boolean hasCloseLogic(final Container clientContainer) {
        return declaresMethod(clientContainer.getClass(), Container.class, "onContainerClosed", "func_75134_a");
    }

    default PayloadEffect classifyPayload(final Packet packet) {
        return PayloadEffect.UNKNOWN;
    }

    /** Closes the container on the server. {@code isFinal}: it won't be opened again. */
    default void closeOnServer(final ServerContainer container, final ServerContainerMultiplexer multiplexer,
        final boolean isFinal) {
        multiplexer.send(new C0DPacketCloseWindow(container.windowId));
    }

    default void onContainerClosed(final ServerContainer container) {}

    /** The screen moves to a hosted window: take it out of the main window without displayGuiScreen side effects. */
    default void detachFromMainWindow(final GuiScreen screen) {}

    /** Runs once the player inventory is the active container again after a respawn. */
    default void afterRespawn(final ServerContainerMultiplexer multiplexer) {}
}
