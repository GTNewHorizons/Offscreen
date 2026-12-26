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
 * The player inventory, or a container that the server opened. The active container is open on the server, and the
 * other ones are paused. A reopened container is a new {@link ServerContainer}.
 */
public final class ServerContainer {

    private static final int HINT_MILLIS = 2500;
    private static final Map<Class<?>, Boolean> CLOSE_LOGIC = new WeakHashMap<>();

    public final Container clientContainer;
    public final int windowId;
    public final ContainerAdapter adapter;
    /** Null for a container that can't be reopened, such as a container from a mod packet. */
    public final @Nullable OpeningUse openedBy;
    private @Nullable OverlayHint hint;
    private long hintUntil;

    public ServerContainer(final Container clientContainer, final ContainerAdapter adapter,
        @Nullable final OpeningUse openedBy) {
        this.clientContainer = clientContainer;
        this.windowId = clientContainer.windowId;
        this.adapter = adapter;
        this.openedBy = openedBy;
    }

    public boolean isPlayerInventory() {
        return windowId == 0;
    }

    public boolean isReopenable() {
        return isPlayerInventory() || openedBy != null;
    }

    @SuppressWarnings("unchecked")
    public List<Slot> slots() {
        return clientContainer.inventorySlots;
    }

    public Optional<Slot> findParkingSlot(final ItemStack cursor) {
        return slots().stream()
            .filter(s -> !s.getHasStack() && s.isItemValid(cursor))
            .filter(s -> adapter.playerInventoryIndex(s) >= 0 && adapter.playerInventoryIndex(s) < 36)
            .min(Comparator.comparing(s -> adapter.playerInventoryIndex(s) < 9));
    }

    public boolean wouldDropItemsOnClose() {
        if (!CLOSE_LOGIC.computeIfAbsent(clientContainer.getClass(), c -> adapter.hasCloseLogic(clientContainer)))
            return false;

        for (final Slot slot : slots()) {
            if (!slot.getHasStack() || adapter.playerInventoryIndex(slot) >= 0) continue;
            final SlotOnClose onClose = adapter.slotOnClose(clientContainer, slot);
            if (onClose == SlotOnClose.DROPS_ITEMS) return true;
            if (onClose == SlotOnClose.UNKNOWN && ContainerProtocolConfig.pinUnknownSlots) return true;
        }
        return false;
    }

    public void showHint(final OverlayHint shown) {
        hint = shown;
        hintUntil = System.currentTimeMillis() + HINT_MILLIS;
    }

    public @Nullable OverlayHint shownHint() {
        if (System.currentTimeMillis() >= hintUntil) hint = null;
        return hint;
    }

    @Override
    public String toString() {
        return clientContainer.getClass()
            .getSimpleName() + "#"
            + windowId;
    }
}
