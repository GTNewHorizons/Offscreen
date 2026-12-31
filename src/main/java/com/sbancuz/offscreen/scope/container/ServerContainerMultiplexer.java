package com.sbancuz.offscreen.scope.container;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;

import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.gui.inventory.GuiContainerCreative;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.network.Packet;
import net.minecraft.network.play.client.C0DPacketCloseWindow;
import net.minecraft.network.play.client.C0EPacketClickWindow;
import net.minecraft.network.play.server.S01PacketJoinGame;
import net.minecraft.network.play.server.S32PacketConfirmTransaction;
import net.minecraft.util.ChatComponentTranslation;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.IChatComponent;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.sbancuz.offscreen.config.ContainerProtocolConfig;
import com.sbancuz.offscreen.core.Driver;
import com.sbancuz.offscreen.mixins.early.MinecraftAccessor;
import com.sbancuz.offscreen.scope.ScopePipeline;
import com.sbancuz.offscreen.scope.ScreenScope;
import com.sbancuz.offscreen.window.MainWindow;
import com.sbancuz.offscreen.window.ScreenPlace;
import com.sbancuz.offscreen.window.Window;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent;
import io.netty.channel.ChannelPipeline;
import lombok.Getter;
import lombok.experimental.Accessors;

/**
 * A server has one open container per player. The client may show several containers. The active container is the open
 * one, and the other containers are paused snapshots. A click on a slot of a paused container reopens the container.
 * <p>
 * A procedure changes the open container with a batch of packets, and input for containers is dropped until the server
 * has answered the {@link Checkpoint} of the batch. Call only from the main thread, except the checks of outbound
 * packets.
 */
@Accessors(fluent = true)
public final class ServerContainerMultiplexer {

    public static final Logger LOG = LogManager.getLogger("Offscreen/Containers");
    public static final ServerContainerMultiplexer INSTANCE = new ServerContainerMultiplexer();
    private static final int MAX_RESETS = 4;

    public final Minecraft mc = Minecraft.getMinecraft();
    public GatedViewInput gatedInput = new GatedViewInput(this);
    public final GatedViewOverlay overlay = new GatedViewOverlay(this);
    private final OutboundPackets outbound = new OutboundPackets(this);
    @Getter
    private final List<ContainerAdapter> adapters = new CopyOnWriteArrayList<>();

    public MainWindow mainWindow;
    private Thread mainThread;
    private CallerScope callerScope;
    private CallerScope otherThreadScope;
    public @Nullable InboundPacket handledPacket;

    private boolean joined;
    private boolean isDead;
    @Getter
    private ServerContainer playerInventory;
    @Getter
    private ServerContainer active;
    private final Map<Container, ServerContainer> openedContainers = new IdentityHashMap<>();
    private final Set<Container> closeLogicRan = Collections.newSetFromMap(new WeakHashMap<>());

    /** The answer to a barrier was lost. The barrier stays off until the game restarts. */
    public boolean barrierGaveUp;
    /** The texts of two barriers differ, also after a second join on one connection. */
    public int sentBarriers;
    public ServerCheckpoints checkpoints = new ServerCheckpoints(this);
    @Getter
    private @Nullable ContainerSwitch runningSwitch;
    /** The client has sent the close of the active container, and waits for the answer. */
    @Getter
    private boolean isReleased;
    /** A packet since the last question proves which container is open. */
    private boolean hasProof;
    public boolean asksAgain;
    @Getter
    private int resets;
    private ContainerOpenRecorder openRecorder = new ContainerOpenRecorder();
    private boolean hasTakenOver;
    /** The client has one container until the next join. */
    @Getter
    private boolean hasGivenUp;
    private boolean hasAskedAgain;
    private final Queue<Runnable> whenIdle = new ArrayDeque<>();

    private boolean gotPackets;
    private int stalledTicks, stalls;
    private @Nullable Checkpoint lastOldest;

    private ServerContainerMultiplexer() {}

    public void init(final MainWindow main) {
        mainWindow = main;
        mainThread = Thread.currentThread();
        callerScope = new CallerScope(this, Caller.GAME, main);
        otherThreadScope = new CallerScope(this, Caller.OTHER_THREAD, main);
    }

    @SubscribeEvent
    public void onConnectedToServer(final FMLNetworkEvent.ClientConnectedToServerEvent event) {
        final ChannelPipeline pipeline = event.manager.channel()
            .pipeline();
        if (pipeline.get(ServerConnectionHandler.NAME) != null) return;
        // other mods add handlers between FML's handler and the game
        pipeline.addBefore("fml:packet_handler", ServerConnectionHandler.NAME, new ServerConnectionHandler());
    }

    public void registerAdapter(final ContainerAdapter adapter) {
        adapters.add(0, adapter);
    }

    public void onDisplayGuiScreen(@Nullable final GuiScreen incoming, final Consumer<GuiScreen> vanilla) {
        if (!isInWorld() || !isMainThread()) {
            vanilla.accept(incoming);
            return;
        }

        final CallerScope scope = callerScope.screenScope();
        if (!hasTakenOver && scope.place == mainWindow) {
            if (incoming == null) openRecorder.screen = null;
            vanilla.accept(incoming);
        } else if (scope.caller == Caller.MAIN_SCREEN_CHANGE) vanilla.accept(incoming);
        else if (handledPacket != null && scope.caller == Caller.PACKET_HANDLER) handledPacket.show(incoming);
        else scope.place.onDisplayRequested(incoming, vanilla);
    }

    /** Returns false when vanilla has to handle the call. */
    public boolean onCloseScreen(final boolean sendsPacket) {
        if (!isTracking() || !isMainThread()) return false;
        if (isPlayerDead()) {
            onDeath();
            mainWindow.changeScreen(null);
            return true;
        }

        final CallerScope scope = callerScope.screenScope();
        if (handledPacket != null && scope.caller == Caller.PACKET_HANDLER) handledPacket.closeGui();
        else scope.place.onCloseRequested(sendsPacket);
        return true;
    }

    public void onInboundPacket(final Packet packet, final Runnable handler) {
        gotPackets = true;
        if (packet instanceof S01PacketJoinGame) {
            handler.run();
            onJoin();
        } else if (isTracking() && !InboundPacket.WORLD_PACKETS.contains(packet.getClass())) {
            new InboundPacket(this, packet).handle(handler);
        } else {
            handler.run();
            if (!isInWorld() || hasTakenOver) return;
            // a rejected click locks the inventory on the server, also after `takeOver()`
            if (packet instanceof S32PacketConfirmTransaction c)
                checkpoints.onConfirmTransaction(c.func_148889_c(), c.func_148890_d(), c.func_148888_e());
            openRecorder.onReceived(packet);
        }
    }

    public void onOutboundPacket(final Packet packet, final Runnable send) {
        if (isTracking()) {
            outbound.route(packet, send);
            return;
        }
        send.run();
        if (isInWorld() && isMainThread() && outbound.isWorldUse(packet)) openRecorder.recordUse(packet);
    }

    public boolean allowsClick(final int windowId) {
        return !isTracking() || outbound.allowsClick(windowId);
    }

    public boolean allowsClientCloseLogic(final Container c) {
        // a paused container isn't closed
        return !isTracking() || (containerOf(c) == null && !closeLogicRan.contains(c));
    }

    /**
     * Returns true to cancel the action. The action runs after a switch to the inventory, if the key is still pressed.
     */
    public boolean onWorldUse(final boolean isMountKey) {
        if (!isTracking() || !isMainThread()) return false;
        if (isIdle() && active.isPlayerInventory() && cursorStack() == null) return false;
        switchTo(playerInventory, true, isReached -> {
            if (!isReached) return;
            final KeyBinding key = isMountKey ? mc.gameSettings.keyBindInventory : mc.gameSettings.keyBindUseItem;
            if (!key.getIsKeyPressed()) return;
            if (isMountKey) mc.thePlayer.func_110322_i();
            else((MinecraftAccessor) mc).offscreen$rightClick();
        });
        return true;
    }

    private boolean isMainThread() {
        return Thread.currentThread() == mainThread;
    }

    public CallerScope callerScope() {
        return isMainThread() ? callerScope : otherThreadScope;
    }

    public CallerScope swapCallerScope(final CallerScope entered) {
        final CallerScope replaced = callerScope;
        callerScope = entered;
        return replaced;
    }

    public void runAsMultiplexer(final Runnable action) {
        new CallerScope(this, Caller.MULTIPLEXER, mainWindow).run(action);
    }

    public void send(final Packet packet) {
        runAsMultiplexer(() -> mc.thePlayer.sendQueue.addToSendQueue(packet));
    }

    public boolean isInWorld() {
        return joined && mc.thePlayer != null && mc.theWorld != null;
    }

    public boolean isTracking() {
        return isInWorld() && hasTakenOver;
    }

    public boolean isIdle() {
        return joined && checkpoints.awaited == null;
    }

    private boolean isReopening() {
        return isReleased && runningSwitch != null && !runningSwitch.target.isPlayerInventory();
    }

    public @Nullable ItemStack cursorStack() {
        return mc.thePlayer.inventory.getItemStack();
    }

    public boolean playerInventoryDropsNothing() {
        return cursorStack() == null && !playerInventory.wouldDropItemsOnClose();
    }

    private @Nullable ServerContainer containerOf(final Container c) {
        if (c == playerInventory.clientContainer) return playerInventory;
        return openedContainers.get(c);
    }

    public @Nullable ServerContainer containerOf(@Nullable final GuiScreen screen) {
        if (!hasTakenOver) return null;
        if (screen instanceof GuiContainerCreative) return playerInventory;
        if (screen instanceof GuiContainer gc) return containerOf(gc.inventorySlots);
        return null;
    }

    public boolean hasContainerOf(final ContainerAdapter adapter) {
        for (final ServerContainer c : openedContainers.values()) if (c.adapter == adapter) return true;
        return false;
    }

    public @Nullable ScreenPlace placeOf(final ServerContainer c) {
        if (mainWindow.screenOf(c) != null) return mainWindow;
        for (final Window w : Driver.INSTANCE.getWindows()) if (w.stack()
            .screenOf(c) != null) return w.stack();
        return null;
    }

    public @Nullable ScreenPlace placeOfOpenedGui(final boolean isOpenedByServer) {
        if (isOpenedByServer && isReopening()) return placeOf(runningSwitch.target);
        final ScreenPlace place = checkpoints.placeOfOpenedGui();
        return place != null && place.canShow() ? place : mainWindow;
    }

    public ContainerAdapter adapterOf(final GuiScreen screen) {
        for (final ContainerAdapter a : adapters) if (a.handles(screen)) return a;
        return ContainerAdapter.VANILLA;
    }

    public void onInventoryOpen() {
        hasProof = true;
        final ServerContainer former = active;
        active = playerInventory;
        // the server closed the container without an S2E
        if (!isReleased) close(former);
    }

    public void onServerOpened(final GuiContainer screen, @Nullable final ScreenPlace place) {
        final ServerContainer reopened = isReopening() ? runningSwitch.target : null;
        final OpeningUse use = reopened != null ? reopened.openedBy : checkpoints.takeOpeningUse();
        active = new ServerContainer(screen.inventorySlots, adapterOf(screen), use);
        openedContainers.put(screen.inventorySlots, active);
        hasProof = true;

        if (place != null) place.replaceContainerWith(screen, reopened);
        if (reopened != null) {
            runningSwitch.target = active;
            close(reopened);
        }
        checkpoints.onServerOpened();
    }

    public void onServerClosed() {
        mc.thePlayer.inventory.setItemStack(null);
        final ServerContainer closed = active;
        // to change the page of a menu, a server closes one GUI and opens the next one
        final ScreenPlace place = placeOf(closed);
        active = playerInventory;
        hasProof = true;
        close(closed);

        if (isReleased) {
            asksAgain = true;
            return;
        }
        if (closed.isPlayerInventory()) {
            // vanilla closes any screen on an S2E
            removeScreensOf(closed);
            mainWindow.closeFreeScreen();
        }
        abandonSwitch();
        proveOpenContainer(() -> {}).place = place;
    }

    public Checkpoint proveOpenContainer(final Runnable next) {
        hasProof = false;
        stalledTicks = 0;
        return checkpoints.waitForContents(playerInventory, () -> onAsked(next));
    }

    private void onAsked(final Runnable next) {
        // a missing answer to the click on the inventory means that the former container is still open
        final boolean isUnchanged = !isReleased && !active.isPlayerInventory();
        if (!hasProof && !isUnchanged) {
            if (hasAskedAgain) {
                tryReset();
                return;
            }
            hasAskedAgain = true;
            proveOpenContainer(next);
            return;
        }

        isReleased = false;
        resets = 0;
        stalls = 0;
        hasAskedAgain = false;
        if (asksAgain) {
            asksAgain = false;
            proveOpenContainer(next);
            return;
        }
        next.run();
    }

    /** Call when the open container may have changed without an S2D or an S2E. */
    public void checkOpenContainer() {
        if (!isTracking()) return;
        if (handledPacket != null) handledPacket.checksOpenContainer = true;
        else if (checkpoints.awaited != null) asksAgain = true;
        else proveOpenContainer(() -> {});
    }

    /** Call {@link #proveOpenContainer} afterwards. */
    public void release() {
        final boolean isFinal = !active.isReopenable() || placeOf(active) == null;
        active.adapter.closeOnServer(active, this, isFinal);
        isReleased = true;
    }

    /** Closes the open container, whichever it is. Call after a packet that contradicts {@link #active}. */
    public void reset() {
        if (ContainerProtocolConfig.debugLog) LOG.warn("reset active={}", active, new Throwable());
        else LOG.warn("reset active={}", active);
        resets = 0;
        tryReset();
    }

    private void tryReset() {
        abandonSwitch();
        asksAgain = false;
        if (++resets > MAX_RESETS) {
            LOG.warn("reset.failed attempts={}", MAX_RESETS);
            if (!checkpoints.barrierSupported) {
                giveUp();
                return;
            }
            turnOffBarrier();
            resets = 1;
        }

        send(new C0DPacketCloseWindow(active.windowId));
        mc.thePlayer.inventory.setItemStack(null);
        isReleased = true;
        proveOpenContainer(() -> {});
    }

    /** @param leavesParked the cursor stack stays in the inventory */
    public void switchTo(final ServerContainer target, final boolean leavesParked, final Consumer<Boolean> onEnded) {
        final boolean canStart = checkpoints.barrierSupported || !checkpoints.hasUnansweredAction();
        if (!isIdle() || !canStart) {
            onEnded.accept(false);
            return;
        }
        runningSwitch = new ContainerSwitch(this, target, leavesParked, onEnded);
        checkpoints.afterPlayerActions(runningSwitch::start);
    }

    public void endSwitch(final boolean isReached) {
        final ContainerSwitch ended = runningSwitch;
        runningSwitch = null;
        ended.onEnded.accept(isReached);
    }

    private void abandonSwitch() {
        if (runningSwitch != null) endSwitch(false);
    }

    public void clickSlot(final ServerContainer c, final Slot slot, final Consumer<Boolean> onAnswered) {
        final short transactionId = c.clientContainer.getNextTransactionID(mc.thePlayer.inventory);
        final ScreenPlace place = placeOf(c);
        final GuiScreen screen = place == null ? mc.currentScreen : place.screenOf(c);
        final CallerScope caller = new CallerScope(this, Caller.MULTIPLEXER, mainWindow);

        ScopePipeline.of(caller, new ScreenScope(mainWindow, screen, c.clientContainer))
            .run(() -> {
                final ItemStack predicted = c.clientContainer.slotClick(slot.slotNumber, 0, 0, mc.thePlayer);
                checkpoints.waitForClick(
                    new C0EPacketClickWindow(c.windowId, slot.slotNumber, 0, 0, predicted, transactionId),
                    onAnswered);
            });
    }

    public void openInWindow(final Supplier<Window> window, final Runnable trigger) {
        if (!takeOver()) return;
        runWhenIdle(() -> switchTo(playerInventory, true, isReached -> {
            if (!isReached) return;
            runAsMultiplexer(trigger);
            proveOpenContainer(() -> {}).newWindow = window;
        }));
    }

    /** Call before a second window has a screen. Returns false outside a world and after {@link #giveUp}. */
    public boolean takeOver() {
        if (isTracking()) return true;
        if (!isInWorld() || hasGivenUp) return false;
        hasTakenOver = true;
        usePlayerInventory();
        final GuiContainer opened = openRecorder.screen;
        if (opened != null) {
            active = new ServerContainer(opened.inventorySlots, adapterOf(opened), openRecorder.openedBy);
            openedContainers.put(opened.inventorySlots, active);
            if (containerOf(mainWindow.screen()) == null) mainWindow.covered = opened;
        }

        checkpoints.send(null);
        // a click on the inventory doesn't get an S32 while another container is open
        if (active.isPlayerInventory()) proveOpenContainer(() -> {});
        else checkpoints.waitForContents(active, () -> { if (checkpoints.barrierSupported) checkOpenContainer(); });
        return true;
    }

    public void runWhenIdle(final Runnable action) {
        whenIdle.add(action);
        if (isIdle()) onProcedureEnded();
    }

    public void onProcedureEnded() {
        if (!isIdle()) return;
        stalledTicks = 0;
        if (asksAgain) {
            asksAgain = false;
            proveOpenContainer(() -> {});
        }
        closeUnshown();
        while (isIdle() && !whenIdle.isEmpty()) whenIdle.remove()
            .run();
    }

    public void onScreenClosed(final ServerContainer c, final boolean sendsPacket) {
        if (!isTracking()) return;
        if (c == active && c.isPlayerInventory()) {
            if (isIdle()) closePlayerInventory(sendsPacket);
        } else if (c == active && !sendsPacket) {
            mc.thePlayer.inventory.setItemStack(null);
            checkOpenContainer();
        }
        closeUnshown();
    }

    /** The server drops the cursor stack and the items in the crafting grid when the inventory closes. */
    public void closePlayerInventory(final boolean sendsPacket) {
        final boolean isUnchanged = playerInventoryDropsNothing();
        if (sendsPacket) send(new C0DPacketCloseWindow(0));
        checkpoints.send(null).closesInventory = true;
        mc.thePlayer.inventory.setItemStack(null);
        if (!isUnchanged) checkOpenContainer();
    }

    private void closeUnshown() {
        if (!isIdle()) return;
        ServerContainer closing = findClosing();
        while (closing != null) {
            close(closing);
            closing = findClosing();
        }

        if (active.isPlayerInventory() || placeOf(active) != null) return;
        checkpoints.afterPlayerActions(() -> {
            // the container may have a screen again after the wait
            if (active.isPlayerInventory() || placeOf(active) != null) return;
            release();
            mc.thePlayer.inventory.setItemStack(null);
            proveOpenContainer(() -> {});
        });
    }

    private @Nullable ServerContainer findClosing() {
        for (final ServerContainer c : openedContainers.values()) {
            if (c == active) continue;
            if (placeOf(c) == null || (c.openedBy != null && c.openedBy.isTargetGone())) return c;
        }
        return null;
    }

    private void close(final ServerContainer c) {
        if (!openedContainers.containsKey(c.clientContainer)) return;
        // remove the screens first. `allowsClientCloseLogic()` is false for a container in `openedContainers`
        removeScreensOf(c);
        openedContainers.remove(c.clientContainer);
        runClientCloseLogic(c.clientContainer);
        c.adapter.onContainerClosed(c);
    }

    private void removeScreensOf(final ServerContainer c) {
        mainWindow.removeScreensOf(c);
        for (final Window w : Driver.INSTANCE.getWindows()) w.stack()
            .removeScreensOf(c);
    }

    /**
     * Close logic may move or drop items on the client. The items on the server are unchanged, so the inventory is
     * restored.
     */
    private void runClientCloseLogic(final Container c) {
        if (!closeLogicRan.add(c)) return;
        final InventoryPlayer inventory = mc.thePlayer.inventory;
        final ItemStack[] mainInventory = copyStacks(inventory.mainInventory);
        final ItemStack[] armor = copyStacks(inventory.armorInventory);
        final ItemStack cursor = ItemStack.copyItemStack(inventory.getItemStack());

        final CallerScope caller = new CallerScope(this, Caller.CLOSE_LOGIC, mainWindow);
        try {
            ScopePipeline.of(caller, new ScreenScope(mainWindow, mc.currentScreen, c))
                .run(() -> c.onContainerClosed(mc.thePlayer));
        } catch (final RuntimeException e) {
            LOG.warn("closeLogic.failed container={}", c.getClass(), e);
        } finally {
            System.arraycopy(mainInventory, 0, inventory.mainInventory, 0, mainInventory.length);
            System.arraycopy(armor, 0, inventory.armorInventory, 0, armor.length);
            inventory.setItemStack(cursor);
        }
    }

    private ItemStack[] copyStacks(final ItemStack[] stacks) {
        final ItemStack[] copies = new ItemStack[stacks.length];
        for (int i = 0; i < stacks.length; i++) copies[i] = ItemStack.copyItemStack(stacks[i]);
        return copies;
    }

    private void onJoin() {
        forgetEverything();
        joined = true;
    }

    private void usePlayerInventory() {
        playerInventory = new ServerContainer(mc.thePlayer.inventoryContainer, ContainerAdapter.VANILLA, null);
        active = playerInventory;
    }

    public void onRespawn() {
        closeEverything();
        usePlayerInventory();
        isDead = false;
        reset();
        runWhenIdle(() -> { for (final ContainerAdapter a : adapters) a.afterRespawn(this); });
    }

    private boolean isPlayerDead() {
        return mc.thePlayer.isDead || mc.thePlayer.getHealth() <= 0f;
    }

    public void onDeath() {
        if (isDead) return;
        isDead = true;
        if (!active.isPlayerInventory()) send(new C0DPacketCloseWindow(active.windowId));
        closeEverything();
        active = playerInventory;
        proveOpenContainer(() -> {});
    }

    private void closeEverything() {
        abandonSwitch();
        while (!openedContainers.isEmpty()) close(
            openedContainers.values()
                .iterator()
                .next());
        removeScreensOf(playerInventory);
    }

    /** Call after a disconnect. Packets can't be sent. */
    private void forgetEverything() {
        joined = false;
        abandonSwitch();
        Driver.INSTANCE.closeAll();
        stopTracking();
        hasGivenUp = false;
    }

    private void stopTracking() {
        hasTakenOver = false;
        openRecorder = new ContainerOpenRecorder();
        mainWindow.covered = null;
        openedContainers.clear();
        whenIdle.clear();
        checkpoints = new ServerCheckpoints(this);
        gatedInput = new GatedViewInput(this);

        isReleased = false;
        asksAgain = false;
        hasAskedAgain = false;
        resets = 0;
        stalls = 0;
        isDead = false;
    }

    public void tick() {
        if (!isInWorld()) {
            if (joined) forgetEverything();
            return;
        }

        if (hasTakenOver) {
            if (isPlayerDead()) onDeath();
            else isDead = false;
            recoverIfStalled();
            closeUnshown();
            if (canHandBack()) stopTracking();
        }
        mainWindow.restoreIngameFocus();
    }

    private boolean canHandBack() {
        final boolean isPending = !isIdle() || runningSwitch != null || checkpoints.oldest() != null;
        return !isPending && openedContainers.isEmpty() && Driver.INSTANCE.getWindowCount() == 0;
    }

    private void recoverIfStalled() {
        final boolean isRunning = gotPackets && !mc.isGamePaused();
        gotPackets = false;
        // a switch is refused while a click is unanswered
        final boolean isWaiting = !isIdle() || (!checkpoints.barrierConfirmed && checkpoints.hasUnansweredAction());
        final Checkpoint oldest = checkpoints.oldest();
        if (!isWaiting || oldest != lastOldest) stalledTicks = 0;
        lastOldest = oldest;
        if (!isWaiting || !isRunning) return;

        stalledTicks++;
        if (stalledTicks < ContainerProtocolConfig.watchdogTicks) return;
        LOG.warn("stalled ticks={} active={}", stalledTicks, active);
        stalledTicks = 0;
        stalls++;
        // a reset can drop the cursor stack
        if (stalls == 1 && checkpoints.repeatBarrier()) return;
        if (stalls > 2) {
            giveUp();
            return;
        }
        if (checkpoints.barrierSupported) turnOffBarrier();
        reset();
    }

    private void turnOffBarrier() {
        barrierGaveUp = true;
        checkpoints.barrierSupported = false;
        checkpoints.barrierConfirmed = false;
        tellPlayer("offscreen.chat.barrier_gave_up", EnumChatFormatting.YELLOW);
    }

    private void giveUp() {
        LOG.error("gaveUp active={}: the server's open container is unknown", active);
        closeEverything();
        stopTracking();
        hasGivenUp = true;
        tellPlayer("offscreen.chat.gave_up", EnumChatFormatting.YELLOW);
    }

    public void tellPlayer(final String translationKey, final EnumChatFormatting color) {
        final IChatComponent notice = new ChatComponentTranslation(translationKey);
        notice.getChatStyle()
            .setColor(color);
        mc.thePlayer.addChatMessage(notice);
    }
}
