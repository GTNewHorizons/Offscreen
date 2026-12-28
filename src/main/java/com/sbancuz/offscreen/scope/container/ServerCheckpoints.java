package com.sbancuz.offscreen.scope.container;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

import javax.annotation.Nullable;

import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.network.play.client.C0EPacketClickWindow;
import net.minecraft.network.play.client.C0FPacketConfirmTransaction;
import net.minecraft.network.play.client.C14PacketTabComplete;

import com.sbancuz.offscreen.config.ContainerProtocolConfig;
import com.sbancuz.offscreen.window.ScreenPlace;
import com.sbancuz.offscreen.window.Window;

/**
 * A procedure sends its packets and a {@link Checkpoint} after them. The client has handled each reply to the packets
 * when the server has answered the checkpoint.
 */
public final class ServerCheckpoints {

    public static final String BARRIER_PREFIX = "~offscreen:barrier";

    private final ServerContainerMultiplexer multiplexer;
    /** The checkpoints are in send order. Other threads add the player's packets. */
    private final Queue<Checkpoint> unanswered = new ConcurrentLinkedQueue<>();
    public volatile @Nullable Checkpoint awaited;
    /** False when the server ignores a C14. The S32 for the click of a checkpoint is then the answer. */
    public boolean barrierSupported;
    public boolean barrierConfirmed;
    /** Transaction ids of rejected clicks on the inventory, or 0. The server ignores later clicks until a C0F. */
    private short lastRejected, lastRefill;

    public ServerCheckpoints(final ServerContainerMultiplexer multiplexer) {
        this.multiplexer = multiplexer;
        this.barrierSupported = ContainerProtocolConfig.barrier && !multiplexer.barrierGaveUp;
    }

    public @Nullable Checkpoint oldest() {
        return unanswered.peek();
    }

    /**
     * The server rejects a click that predicts a stack for an empty slot, and then sends the contents of the container
     * and the cursor.
     */
    public Checkpoint waitForContents(final ServerContainer c, final Runnable onReached) {
        ItemStack predicted = null;
        if (ContainerProtocolConfig.refill) predicted = new ItemStack(Blocks.stone);
        final C0EPacketClickWindow refill = clickOutside(c, predicted);
        final Checkpoint checkpoint = waitForClick(refill, accepted -> onReached.run());
        if (c.isPlayerInventory()) lastRefill = refill.func_149547_f();
        return checkpoint;
    }

    public Checkpoint waitForClick(final C0EPacketClickWindow click, final Consumer<Boolean> onReached) {
        final Checkpoint checkpoint = send(click);
        checkpoint.onReached = onReached;
        awaited = checkpoint;
        return checkpoint;
    }

    /**
     * Runs {@code next} after the answers to the player's packets. The server drops the cursor stack when a container
     * closes, so a close right after a click could drop the stack. Doesn't run {@code next} when the server ignores
     * C14s and an answer is missing.
     */
    public void afterPlayerActions(final Runnable next) {
        if (!hasUnansweredAction()) {
            next.run();
            return;
        }
        if (!barrierSupported) return;
        final Checkpoint checkpoint = send(null);
        checkpoint.onReached = accepted -> next.run();
        awaited = checkpoint;
    }

    public boolean hasUnansweredAction() {
        for (final Checkpoint c : unanswered) if (c.mayOpenGui() || c.sentByPlayer) return true;
        return false;
    }

    /** Call right after the packet of {@code use}. */
    public void recordUse(final OpeningUse use) {
        // a pressed use key repeats, and a C14 for each use could trip a server's spam limit
        final C0EPacketClickWindow click = clickOutside(multiplexer.playerInventory(), null);
        final Checkpoint checkpoint = new Checkpoint(click, false);
        checkpoint.use = use;
        unanswered.add(checkpoint);
        unlockInventory();
        multiplexer.send(click);
    }

    public void recordPlayerClick(final C0EPacketClickWindow click) {
        unanswered.add(new Checkpoint(click, true));
    }

    /**
     * Sends {@code click} and a C14. When {@code click} is null and the server ignores C14s, the checkpoint is a click
     * outside the GUI of the active container.
     */
    public Checkpoint send(@Nullable final C0EPacketClickWindow click) {
        C0EPacketClickWindow answeredClick = click;
        if (click == null && !barrierSupported) answeredClick = clickOutside(multiplexer.active(), null);
        final Checkpoint checkpoint = new Checkpoint(answeredClick, false);
        unanswered.add(checkpoint);

        if (answeredClick != null) {
            if (checkpoint.windowId == 0) unlockInventory();
            multiplexer.send(answeredClick);
            // after a rejected click, the server ignores clicks on the window until the client confirms
            confirm(checkpoint.windowId, checkpoint.transactionId);
        }
        if (barrierSupported) sendBarrier(checkpoint);
        return checkpoint;
    }

    private void sendBarrier(final Checkpoint checkpoint) {
        checkpoint.barrierText = BARRIER_PREFIX + ++multiplexer.sentBarriers;
        multiplexer.send(new C14PacketTabComplete(checkpoint.barrierText));
    }

    /**
     * Repeats the barrier of the awaited checkpoint, and doesn't change anything on the server. Returns false when the
     * checkpoint doesn't have a barrier.
     */
    public boolean repeatBarrier() {
        if (awaited == null || awaited.barrierText == null) return false;
        sendBarrier(awaited);
        return true;
    }

    /** {@code Container.slotClick()} ignores a drop-key click outside the GUI. */
    private C0EPacketClickWindow clickOutside(final ServerContainer c, @Nullable final ItemStack predicted) {
        final short transactionId = c.clientContainer.getNextTransactionID(multiplexer.mc.thePlayer.inventory);
        return new C0EPacketClickWindow(c.windowId, -999, 0, 4, predicted, transactionId);
    }

    /** The server ignores a C0F while a container is open, so the inventory may still be locked after the first C0F. */
    private void unlockInventory() {
        if (lastRejected != 0) confirm(0, lastRejected);
        if (lastRefill != 0 && lastRefill != lastRejected) confirm(0, lastRefill);
    }

    private void confirm(final int windowId, final short transactionId) {
        multiplexer.send(new C0FPacketConfirmTransaction(windowId, transactionId, true));
    }

    /** Returns false when vanilla has to handle the packet too. */
    public boolean onConfirmTransaction(final int windowId, final short transactionId, final boolean accepted) {
        if (windowId == 0 && !accepted) lastRejected = transactionId;
        boolean skippedBarrier = false;
        Checkpoint answered = null;
        for (final Checkpoint c : unanswered) {
            if (c.windowId == windowId && c.transactionId == transactionId) {
                answered = c;
                break;
            }
            skippedBarrier |= c.barrierText != null;
        }

        if (answered == null) return false;
        if (skippedBarrier && barrierSupported) {
            barrierSupported = false;
            barrierConfirmed = false;
            ServerContainerMultiplexer.LOG.warn("barrier.unsupported: a watchdog recovers from lost answers instead");
        }

        if (windowId == 0) multiplexer.onInventoryOpen();
        answered.accepted = accepted;
        if (!accepted && answered.sentByPlayer) for (final Checkpoint c : unanswered) c.isAnswerLost = true;
        if (answered.barrierText != null && barrierSupported) return true;
        removeUntil(answered);
        // the contents follow a rejection
        if (!accepted) answered.endsWithContents = true;
        else if (answered == awaited) finish(answered);
        return !answered.sentByPlayer;
    }

    public void onBarrierAnswer(final BarrierAnswer answer) {
        for (final Checkpoint c : unanswered) {
            if (!answer.barrierText.equals(c.barrierText)) continue;
            // the barrier stays off after a late answer
            barrierConfirmed = barrierSupported;
            removeUntil(c);
            if (c == awaited) finish(c);
            return;
        }
    }

    /** The server sends an S2F for the cursor after the contents of a container. */
    public void onContents() {
        final Checkpoint checkpoint = awaited;
        if (checkpoint != null && checkpoint.endsWithContents) finish(checkpoint);
    }

    private void removeUntil(final Checkpoint reached) {
        Checkpoint first = unanswered.poll();
        while (first != null && first != reached) first = unanswered.poll();
    }

    private void finish(final Checkpoint checkpoint) {
        awaited = null;
        checkpoint.onReached.accept(checkpoint.accepted);
        multiplexer.onProcedureEnded();
    }

    /**
     * A C14 of the running procedure stays the awaited checkpoint. In the other cases, the client waits for the
     * contents of the opened container.
     */
    public void onServerOpened() {
        if (hasUnansweredClose()) multiplexer.asksAgain = true;
        final Checkpoint running = awaited;
        final boolean isPlainOpen = running == null || running.endsWithContents;
        if (barrierSupported && !isPlainOpen) return;

        final Checkpoint checkpoint = send(null);
        if (running != null) checkpoint.onReached = running.onReached;
        // some mods don't send contents behind an open, and then the answer ends the wait
        checkpoint.endsWithContents = barrierSupported;
        awaited = checkpoint;
    }

    private boolean hasUnansweredClose() {
        for (final Checkpoint c : unanswered) if (c.closesInventory) return true;
        return false;
    }

    /**
     * The interaction that opened the new container, or null when several interactions may have opened the container.
     */
    public @Nullable OpeningUse takeOpeningUse() {
        final Checkpoint cause = openCause();
        if (cause == null || cause.use == null) return null;
        final OpeningUse use = cause.use;
        for (final Checkpoint c : unanswered) {
            if (c.use != null && cause.isAnswerLost && !c.use.isRepeatOf(use)) return null;
        }

        cause.use = null;
        for (final Checkpoint c : unanswered) c.isAnswerLost = true;
        return use;
    }

    private @Nullable Checkpoint openCause() {
        for (final Checkpoint c : unanswered) if (c.mayOpenGui()) return c;
        return null;
    }

    public @Nullable ScreenPlace placeOfOpenedGui() {
        final Checkpoint cause = openCause();
        if (cause == null) return null;
        if (cause.newWindow != null) {
            final Window window = cause.newWindow.get();
            cause.newWindow = null;
            if (window.isOpen()) cause.place = window.stack();
        }
        return cause.place;
    }

    public boolean mayOpenIn(final ScreenPlace place) {
        for (final Checkpoint c : unanswered) if (c.place == place) return true;
        return false;
    }
}
