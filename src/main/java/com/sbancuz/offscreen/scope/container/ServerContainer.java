package com.sbancuz.offscreen.scope.container;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;

import javax.annotation.Nullable;

import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import com.sbancuz.offscreen.config.ContainerProtocolConfig;
import com.sbancuz.offscreen.scope.container.ContainerAdapter.SlotOnClose;

/**
 * Client record of one server-backed container: the player inventory (window id 0, never
 * closed) or a container the server opened. A reopened container is a new record that takes the
 * place and the opening interaction of the one it replaces.
 */
public final class ServerContainer {

    public enum State {
        /** open on the server: the active container */
        OPEN,
        /** closed on the server, its views kept as a snapshot until it is reopened */
        PAUSED,
        /** its opening interaction was replayed; waiting for the server to open it again */
        REOPENING,
        /** gone for good */
        CLOSED
    }

    /** Whether a container class has close logic that can drop items, per class. */
    private static final Map<Class<?>, Boolean> CLOSE_LOGIC = new WeakHashMap<>();

    public final Container clientContainer;
    public final int windowId;
    public final ContainerAdapter adapter;
    /** Null for a container that can't be reopened, such as a container from a mod packet. */
    public @Nullable OpeningUse openedBy;
    public State state = State.OPEN;
    private OverlayHint hint = OverlayHint.NONE;
    private long hintUntil;

    public ServerContainer(final Container clientContainer, final int windowId, final ContainerAdapter adapter,
        @Nullable final OpeningUse openedBy) {
        this.clientContainer = clientContainer;
        this.windowId = windowId;
        this.adapter = adapter;
        this.openedBy = openedBy;
    }

    /** The player inventory: always there, nothing to replay. */
    public static ServerContainer playerInventory(final Container inventoryContainer) {
        return new ServerContainer(inventoryContainer, 0, ContainerAdapter.VANILLA, null);
    }

    /** The client container's slots; 1.7.10 keeps them in a raw list. */
    @SuppressWarnings("unchecked")
    public List<Slot> slots() {
        return clientContainer.inventorySlots;
    }

    public boolean isPlayerInventory() {
        return windowId == 0;
    }

    public boolean isReopenable() {
        return isPlayerInventory() || openedBy != null;
    }

    public State state() {
        return state;
    }

    public void setState(final State s) {
        if (state != s && ContainerProtocolConfig.debugLog)
            ServerContainerMultiplexer.LOG.info("[Containers] {} -> {}", this, s);
        state = s;
    }

    /** Where to park the cursor stack: an empty slot of the player inventory that accepts it; the hotbar last. */
    public Optional<Slot> findParkingSlot(final ItemStack cursor) {
        return slots().stream()
            .filter(s -> !s.getHasStack() && s.isItemValid(cursor))
            .filter(s -> adapter.playerInventoryIndex(s) >= 0 && adapter.playerInventoryIndex(s) < 36)
            .min(Comparator.comparing(s -> adapter.playerInventoryIndex(s) < 9));
    }

    public void showHint(final OverlayHint h) {
        if (!h.shown) return;
        hint = h;
        hintUntil = System.currentTimeMillis() + 2500;
    }

    /** The hint shown over the views now, for 2.5 seconds after it was given. */
    public Optional<OverlayHint> shownHint() {
        if (System.currentTimeMillis() >= hintUntil) return Optional.empty();
        return Optional.of(hint);
    }

    /**
     * Closing the container on the server would drop items, because a dropping slot
     * holds a stack, or an unclassified one does and {@code pinUnknownSlots} is set. A container
     * class without close logic is never pinned.
     */
    public boolean wouldDropItemsOnClose() {
        if (!CLOSE_LOGIC.computeIfAbsent(clientContainer.getClass(), c -> adapter.hasCloseLogic(clientContainer)))
            return false;

        for (final Slot slot : slots()) {
            if (!slot.getHasStack() || adapter.playerInventoryIndex(slot) >= 0) continue;
            final SlotOnClose kind = adapter.slotOnClose(clientContainer, slot);
            if (kind == SlotOnClose.DROPS_ITEMS) return true;
            if (kind == SlotOnClose.UNKNOWN && ContainerProtocolConfig.pinUnknownSlots) return true;
        }
        return false;
    }

    @Override
    public String toString() {
        if (isPlayerInventory()) return "Inventory[" + state + "]";
        final String name = clientContainer.getClass()
            .getSimpleName();
        return String.format("%s#%d[%s]", name, windowId, state);
    }
}
