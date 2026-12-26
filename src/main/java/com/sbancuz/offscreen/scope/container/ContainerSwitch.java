package com.sbancuz.offscreen.scope.container;

import java.util.Optional;
import java.util.function.Consumer;

import javax.annotation.Nullable;

import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

/**
 * Closes the open container and reopens the target. The server drops the cursor stack on a close, so the stack is
 * parked in the player inventory in between.
 */
public final class ContainerSwitch {

    private final ServerContainerMultiplexer multiplexer;
    private final ServerContainer from;
    /** The reopened target is a new {@link ServerContainer}, and replaces the paused one in this field. */
    public ServerContainer target;
    private final boolean leavesParked;
    public final Consumer<Boolean> onEnded;

    private int parkedIndex;
    private @Nullable ItemStack parked;

    public ContainerSwitch(final ServerContainerMultiplexer multiplexer, final ServerContainer target,
        final boolean leavesParked, final Consumer<Boolean> onEnded) {
        this.multiplexer = multiplexer;
        this.from = multiplexer.active();
        this.target = target;
        this.leavesParked = leavesParked;
        this.onEnded = onEnded;
    }

    /** Call after the answers to the player's clicks. */
    public void start() {
        final ItemStack cursor = multiplexer.cursorStack();
        final Optional<Slot> parkingSlot = cursor == null ? Optional.empty() : from.findParkingSlot(cursor);
        if (from != multiplexer.active()) {
            multiplexer.endSwitch(false);
        } else if (from != target && from.wouldDropItemsOnClose()) {
            refuse(OverlayHint.PINNED);
        } else if (cursor != null && parkingSlot.isEmpty()) {
            refuse(OverlayHint.NO_PARK_SLOT);
        } else if (!target.isPlayerInventory() && (target.openedBy == null || !target.openedBy.canReplay())) {
            refuse(OverlayHint.CANNOT_REOPEN);
        } else if (cursor == null) {
            releaseAndReopen();
        } else {
            park(parkingSlot.get(), cursor.copy());
        }
    }

    private void refuse(final OverlayHint why) {
        final ServerContainer shown = target.isPlayerInventory() ? from : target;
        shown.showHint(why);
        multiplexer.endSwitch(false);
    }

    private void park(final Slot slot, final ItemStack stack) {
        parkedIndex = from.adapter.playerInventoryIndex(slot);
        multiplexer.clickSlot(from, slot, accepted -> {
            if (accepted) {
                parked = stack;
                releaseAndReopen();
                return;
            }
            multiplexer.checkOpenContainer();
            refuse(OverlayHint.PARK_FAILED);
        });
    }

    private void releaseAndReopen() {
        if (from == target) {
            multiplexer.endSwitch(true);
            return;
        }
        multiplexer.release();
        // a parked stack may have taken the last empty hotbar slot
        if (target.openedBy != null && target.openedBy.canReplay()) target.openedBy.replay(multiplexer::send);
        multiplexer.proveOpenContainer(this::unpark);
    }

    private void unpark() {
        final ServerContainer active = multiplexer.active();
        final boolean isReached = active == target;
        if (!isReached) target.showHint(OverlayHint.NOT_REOPENED);
        if (parked == null) {
            multiplexer.endSwitch(isReached);
            return;
        }

        final Optional<Slot> slot = findUnparkSlot(active);
        if (slot.isEmpty()) {
            active.showHint(OverlayHint.HELD_ITEM_LEFT);
            multiplexer.endSwitch(isReached);
            return;
        }

        multiplexer.clickSlot(active, slot.get(), accepted -> {
            if (!accepted) {
                active.showHint(OverlayHint.HELD_ITEM_LEFT);
                multiplexer.checkOpenContainer();
            }
            multiplexer.endSwitch(isReached);
        });
    }

    private Optional<Slot> findUnparkSlot(final ServerContainer active) {
        if (leavesParked || multiplexer.cursorStack() != null) return Optional.empty();
        // a container without a screen is about to close, and the server would drop the stack
        if (multiplexer.placeOf(active) == null) return Optional.empty();
        return active.slots()
            .stream()
            .filter(s -> active.adapter.playerInventoryIndex(s) == parkedIndex)
            .filter(s -> ItemStack.areItemStacksEqual(s.getStack(), parked))
            .findFirst();
    }
}
