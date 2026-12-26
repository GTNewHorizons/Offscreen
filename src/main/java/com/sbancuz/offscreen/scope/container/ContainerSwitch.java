package com.sbancuz.offscreen.scope.container;

import java.util.Optional;
import java.util.function.Consumer;

import javax.annotation.Nullable;

import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;

import com.sbancuz.offscreen.scope.container.ServerContainer.State;

/**
 * Switches the server's open container from F to T: park the cursor stack, close F, reopen T,
 * settle what opened, unpark.
 * One runs at a time; the multiplexer holds it while it runs.
 */
public final class ContainerSwitch {

    private final ServerContainerMultiplexer multiplexer;
    public final ServerContainer from;
    /** The target; replaced by the container the server opens for it. */
    public ServerContainer to;
    private final boolean keepParked;
    private final Consumer<Boolean> done;
    private int parkIndex;
    /** The parked cursor stack; null when the cursor was empty. */
    private @Nullable ItemStack parked;
    /** The server hasn't accepted the park yet, and {@link #from} is still open. */
    public boolean waitingForPark;

    public ContainerSwitch(final ServerContainerMultiplexer multiplexer, final ServerContainer to,
        final boolean keepParked, final Consumer<Boolean> done) {
        this.multiplexer = multiplexer;
        this.from = multiplexer.activeContainer();
        this.to = to;
        this.keepParked = keepParked;
        this.done = done;
    }

    /** A loaded cursor is parked in a free slot first, and the server must accept it before anything closes. */
    public void start() {
        final ItemStack cursor = multiplexer.cursorStack();
        if (cursor == null) {
            releaseAndReopen();
            return;
        }

        final Slot park = from.findParkingSlot(cursor)
            .orElseThrow(); // checked before the switch started
        final ItemStack stack = cursor.copy();
        parkIndex = from.adapter.playerInventoryIndex(park);
        waitingForPark = true;
        multiplexer.clickSlot(from, park.slotNumber, ok -> afterPark(ok, stack));
    }

    private void afterPark(final boolean ok, final ItemStack stack) {
        waitingForPark = false;
        if (ok) {
            parked = stack;
            releaseAndReopen();
            return;
        }
        // the server has sent the contents again, and `from` stays open
        multiplexer.switchEnded();
        to.showHint(OverlayHint.PARK_FAILED);
        notifyDone(false);
    }

    /**
     * Closes {@link #from}, replays the opening interaction of {@link #to} and asks whether the inventory is open, in
     * one batch. When {@link #to} opens, the question is void. When the inventory is open, {@link #to} is the inventory
     * or wasn't reopened. Otherwise something opened that was not shown.
     */
    private void releaseAndReopen() {
        if (!from.isPlayerInventory()) from.adapter.closeOnServer(from, multiplexer, !from.isReopenable());
        // a parked stack may have taken the last empty hotbar slot
        if (to.openedBy != null && to.openedBy.canReplay()) to.openedBy.replay(multiplexer::sendAsMultiplexer);
        multiplexer.probes()
            .ask(multiplexer.playerInventory(), this::landedAtPlayerInventory, multiplexer::resetToPlayerInventory);
    }

    /**
     * The server has the inventory open. When {@link #to} is another container, the reopening failed.
     */
    private void landedAtPlayerInventory() {
        multiplexer.pauseContainer(from);
        multiplexer.active = multiplexer.playerInventory();
        final boolean ok = to.isPlayerInventory();
        if (!ok) to.showHint(OverlayHint.NOT_REOPENED);
        unpark(ok);
    }

    /** The server opened {@link #to} again, as {@code b}. */
    public void onTargetOpened(final ServerContainer b) {
        final ServerContainer old = to;
        b.openedBy = old.openedBy;
        to = b;
        multiplexer.pauseContainer(from);
        multiplexer.active = b;
        multiplexer.closeContainer(old);

        // what opened may be unrequested, and closed again by the batch: then the server opens another one
        multiplexer.probes()
            .ask(b, () -> unpark(true), multiplexer::resetToPlayerInventory);
    }

    /** Picks the parked stack up again through the active container's slot for the same inventory index. */
    private void unpark(final boolean ok) {
        if (parked == null) {
            settle(ok);
            return;
        }

        final ServerContainer f = multiplexer.activeContainer();
        final Optional<Slot> slot = unparkSlot(f);
        if (slot.isEmpty()) {
            f.showHint(OverlayHint.HELD_ITEM_LEFT);
            settle(ok);
            return;
        }

        multiplexer.clickSlot(f, slot.get().slotNumber, accepted -> {
            if (!accepted) f.showHint(OverlayHint.HELD_ITEM_LEFT);
            settle(ok);
        });
    }

    /** The active container's slot for the parked inventory index, if it still holds the parked stack. */
    private Optional<Slot> unparkSlot(final ServerContainer f) {
        if (keepParked || multiplexer.cursorStack() != null) return Optional.empty();
        return f.slots()
            .stream()
            .filter(s -> f.adapter.playerInventoryIndex(s) == parkIndex)
            .filter(s -> ItemStack.areItemStacksEqual(s.getStack(), parked))
            .reduce((first, last) -> last);
    }

    /** The switch is over and the multiplexer is idle again. */
    private void settle(final boolean ok) {
        final ServerContainer f = multiplexer.activeContainer();
        if (!f.isPlayerInventory()) f.setState(State.OPEN);
        multiplexer.switchEnded();
        notifyDone(ok);
    }

    /** Ends the transaction; a target that was not reached is paused again. */
    public void notifyDone(final boolean ok) {
        if (to.state == State.REOPENING) to.setState(State.PAUSED);
        done.accept(ok);
    }
}
