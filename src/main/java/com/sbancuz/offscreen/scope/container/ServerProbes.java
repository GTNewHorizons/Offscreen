package com.sbancuz.offscreen.scope.container;

import java.util.ArrayList;
import java.util.List;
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
import com.sbancuz.offscreen.scope.container.reopen.OpeningInteraction;
import com.sbancuz.offscreen.window.HostedScreen;
import com.sbancuz.offscreen.window.Window;

/**
 * Asks the server about the open container. The server answers a click with S32 only while the clicked window is open,
 * and answers each barrier (a C14) in order. A barrier follows each click that something waits on, so the barrier's
 * answer proves that an unanswered click will stay unanswered.
 */
public final class ServerProbes {

    public static final Runnable NOTHING = () -> {};
    private static final String BARRIER_TEXT = "~offscreen:barrier";
    /** The window of a question that only a barrier answers. */
    private static final int NO_WINDOW = -1;
    /** The entry of a C14 that the player sent. */
    private static final long PLAYER_REQUEST = -1;

    /** {@code cause}: what a GUI that opens before the answer is attributed to. */
    private record Question(long seq, int epoch, int windowId, short tid, @Nullable ArrivalCause cause,
        Consumer<Boolean> onAnswer, Runnable onNever) {}

    private final ServerContainerMultiplexer multiplexer;
    /** In send order. */
    private final List<Question> pending = new ArrayList<>();
    /** The question that the next S2F(-1) answers. The server ends the full contents of a window with that packet. */
    private @Nullable Question awaitingContents;
    /** The sequence numbers of the unanswered C14, oldest first. Other threads add requests of the player. */
    private final Queue<Long> barriers = new ConcurrentLinkedQueue<>();
    /** False when the server doesn't answer barriers. The multiplexer's watchdog then ends a wait without an answer. */
    public boolean barrierSupported = ContainerProtocolConfig.barrier;
    private long lastSeq;
    /** Raised when the running procedure is superseded. Callbacks of questions from an older epoch don't run. */
    public int epoch;

    public ServerProbes(final ServerContainerMultiplexer multiplexer) {
        this.multiplexer = multiplexer;
    }

    public void ask(final ServerContainer c, final Runnable ifOpen, final Runnable ifNotOpen) {
        ask(c, null, ifOpen, ifNotOpen);
    }

    /**
     * Asks whether {@code c} is open. When it is, its contents and the cursor are up to date before {@code ifOpen}
     * runs, unless {@code refill} is off.
     */
    public void ask(final ServerContainer c, @Nullable final ArrivalCause cause, final Runnable ifOpen,
        final Runnable ifNotOpen) {
        // the server rejects a click with a stack it doesn't have there, and sends the whole window again
        ItemStack predicted = null;
        if (ContainerProtocolConfig.refill) predicted = new ItemStack(Blocks.stone);
        sendAndAwait(clickOutside(c, predicted), cause, ok -> ifOpen.run(), ifNotOpen);
    }

    /** Sends {@code click} and waits for its S32. {@code onAnswer} receives whether the server accepted the click. */
    public void sendAndAwait(final C0EPacketClickWindow click, @Nullable final ArrivalCause cause,
        final Consumer<Boolean> onAnswer, final Runnable onNever) {
        sendTracked(click, cause, onAnswer, onNever);
        sendBarrier(null, NOTHING);
    }

    /** Records {@code interaction}, sent just now, as the cause of what the server opens in reply. */
    public void attributeWorldUse(final OpeningInteraction interaction) {
        // a held use key repeats, and a C14 per use could trip a server's spam limit
        sendTracked(clickOutside(multiplexer.playerInventory(), null), interaction, ok -> {}, NOTHING);
    }

    /** {@code onAnswer} runs once the server has handled everything sent before. Does nothing without barriers. */
    public void sendBarrier(@Nullable final ArrivalCause cause, final Runnable onAnswer) {
        if (!barrierSupported) return;
        pending.add(new Question(++lastSeq, epoch, NO_WINDOW, (short) 0, cause, ok -> onAnswer.run(), NOTHING));
        barriers.add(lastSeq);
        multiplexer.sendAsMultiplexer(new C14PacketTabComplete(BARRIER_TEXT));
    }

    /**
     * Runs {@code done} when the contents of the just opened {@code c} have arrived. When a mod doesn't send contents
     * after the open, the answer to a question ends the wait.
     */
    public void awaitContents(final ServerContainer c, final Runnable done) {
        if (barrierSupported) sendBarrier(null, done);
        else sendTracked(clickOutside(c, null), null, ok -> done.run(), NOTHING);
        awaitingContents = pending.get(pending.size() - 1);
    }

    /** A drop-key click outside the GUI. {@code Container.slotClick()} ignores it. */
    private C0EPacketClickWindow clickOutside(final ServerContainer c, @Nullable final ItemStack predicted) {
        final short tid = c.clientContainer.getNextTransactionID(multiplexer.mc.thePlayer.inventory);
        return new C0EPacketClickWindow(c.windowId, -999, 0, 4, predicted, tid);
    }

    private void sendTracked(final C0EPacketClickWindow click, @Nullable final ArrivalCause cause,
        final Consumer<Boolean> onAnswer, final Runnable onNever) {
        final int window = click.func_149548_c();
        pending.add(new Question(++lastSeq, epoch, window, click.func_149547_f(), cause, onAnswer, onNever));
        multiplexer.sendAsMultiplexer(click);
    }

    /** Keeps the answers to the player's own C14 apart from the answers to barriers. */
    public void recordTabComplete(final boolean fromMultiplexer) {
        if (!fromMultiplexer) barriers.add(PLAYER_REQUEST);
    }

    /** An S32. Returns false when the packet doesn't answer a question. */
    public boolean onConfirmTransaction(final int w, final short tid, final boolean accepted) {
        for (final Question q : pending) {
            if (q.windowId != w || q.tid != tid) continue;
            // the server answers in order, so it doesn't answer a barrier sent before this click
            if (barriers.removeIf(seq -> seq != PLAYER_REQUEST && seq < q.seq)) {
                barrierSupported = false;
                ServerContainerMultiplexer.LOG
                    .warn("[Containers] the server does not answer the barrier; disabled for this session");
            }

            dropOlderThan(q.seq);
            if (accepted) {
                answer(q, true);
                return true;
            }
            // the server ignores clicks on the window until this confirmation
            multiplexer.sendAsMultiplexer(new C0FPacketConfirmTransaction(w, tid, true));
            awaitingContents = q;
            return true;
        }
        return false;
    }

    /** An S3A. Returns true when the packet answers a barrier. */
    public boolean onTabCompleteAnswer() {
        final Long seq = barriers.poll();
        if (seq == null || seq == PLAYER_REQUEST) return false;
        dropOlderThan(seq);
        if (!pending.isEmpty() && pending.get(0).seq == seq) answer(pending.get(0), true);
        return true;
    }

    /** An S2F(-1). */
    public void onContentsComplete() {
        final Question q = awaitingContents;
        awaitingContents = null;
        if (q != null) answer(q, false);
    }

    private void answer(final Question q, final boolean accepted) {
        if (pending.remove(q) && q.epoch == epoch) q.onAnswer.accept(accepted);
    }

    /** The questions sent before {@code seq} will never be answered. */
    private void dropOlderThan(final long seq) {
        multiplexer.stall = 0;
        final List<Question> gone = new ArrayList<>();
        while (!pending.isEmpty() && pending.get(0).seq < seq) gone.add(pending.remove(0));
        for (final Question q : gone) if (q.epoch == epoch) q.onNever.run();
    }

    /** The cause of the oldest question with a cause. The server handles packets in order. */
    @Nullable
    public ArrivalCause oldestCause() {
        for (final Question q : pending) if (q.cause != null) return q.cause;
        return null;
    }

    /** Whether what the server opens next may belong in {@code w}. */
    public boolean mayOpenIn(final Window w) {
        for (final Question q : pending) if (q.cause instanceof HostedScreen<?>h && h.window() == w) return true;
        return false;
    }

    /** Drops the questions from before the server opened a container. */
    public void forgetPending() {
        pending.clear();
        awaitingContents = null;
    }
}
