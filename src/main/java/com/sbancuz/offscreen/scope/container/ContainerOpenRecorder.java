package com.sbancuz.offscreen.scope.container;

import java.util.ArrayDeque;
import java.util.Queue;

import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.network.Packet;
import net.minecraft.network.play.server.S23PacketBlockChange;

/**
 * A paused container is reopened with a repeat of the interaction that opened the container. The interaction is
 * recorded here while there isn't a second window, because the container can move to a second window later.
 */
public final class ContainerOpenRecorder {

    private static final int USE_ANSWER_MILLIS = 2000;

    /** @param use null for an interaction that can't be repeated */
    private record SentUse(@Nullable OpeningUse use, long sentAt) {}

    private final Minecraft mc = Minecraft.getMinecraft();
    private final Queue<SentUse> unanswered = new ArrayDeque<>();
    public @Nullable GuiContainer screen;
    public @Nullable OpeningUse openedBy;

    public void recordUse(final Packet packet) {
        removeExpired();
        unanswered.add(new SentUse(OpeningUse.recordPacket(packet), System.currentTimeMillis()));
    }

    /** Call after the handler of {@code packet}. The window id is 0 at the screen change. */
    public void onReceived(final Packet packet) {
        if (packet instanceof S23PacketBlockChange change) {
            removeAnswered(change);
            return;
        }
        if (!(mc.currentScreen instanceof GuiContainer shown) || shown.inventorySlots.windowId == 0) return;
        if (screen != null && screen.inventorySlots == shown.inventorySlots) return;
        screen = shown;
        openedBy = takeOpeningUse();
    }

    /** An S23 for the clicked block arrives after the block's GUI. */
    private void removeAnswered(final S23PacketBlockChange change) {
        for (final SentUse sent : unanswered) {
            if (sent.use == null || !sent.use.isAnsweredBy(change)) continue;
            while (unanswered.remove() != sent) continue;
            return;
        }
    }

    private @Nullable OpeningUse takeOpeningUse() {
        removeExpired();
        final SentUse first = unanswered.peek();
        if (first == null || first.use == null) return null;
        if (first.use.isOnBlock()) return first.use;

        // a use in the air and a use of an entity don't get an answer, so a later use may have opened the container
        unanswered.remove();
        for (final SentUse sent : unanswered) if (sent.use == null || !sent.use.isRepeatOf(first.use)) return null;
        return first.use;
    }

    private void removeExpired() {
        final long oldest = System.currentTimeMillis() - USE_ANSWER_MILLIS;
        unanswered.removeIf(sent -> sent.sentAt < oldest);
    }
}
