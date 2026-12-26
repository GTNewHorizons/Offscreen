package com.sbancuz.offscreen.scope.container;

import java.util.function.Consumer;
import java.util.function.Supplier;

import javax.annotation.Nullable;

import net.minecraft.network.play.client.C0EPacketClickWindow;

import com.sbancuz.offscreen.window.ScreenPlace;
import com.sbancuz.offscreen.window.Window;

/** The server answers packets in order, so the answer to a checkpoint comes after the replies to earlier packets. */
public final class Checkpoint {

    private static final int NO_WINDOW = -1;

    public final int windowId;
    public final short transactionId;
    /** A C14 is part of the checkpoint. A vanilla server answers a C14 in any state. */
    public final boolean hasBarrier;
    public final boolean sentByPlayer;

    public Consumer<Boolean> onReached = accepted -> {};
    public boolean accepted;
    public boolean endsWithContents;

    /**
     * A C0D for the inventory is right before the checkpoint. The server may have opened a container before the C0D,
     * and then the C0D closes that container.
     */
    public boolean closesInventory;

    public @Nullable OpeningUse use;
    /**
     * The server opened a container before the answer. A server with an open container ignores clicks on the inventory.
     */
    public boolean isAnswerLost;
    public @Nullable ScreenPlace place;
    public @Nullable Supplier<Window> newWindow;

    public Checkpoint(@Nullable final C0EPacketClickWindow click, final boolean hasBarrier,
        final boolean sentByPlayer) {
        this.windowId = click == null ? NO_WINDOW : click.func_149548_c();
        this.transactionId = click == null ? 0 : click.func_149547_f();
        this.hasBarrier = hasBarrier;
        this.sentByPlayer = sentByPlayer;
    }

    public boolean mayOpenGui() {
        return use != null || place != null || newWindow != null;
    }
}
