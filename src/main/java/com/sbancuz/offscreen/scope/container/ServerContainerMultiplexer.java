package com.sbancuz.offscreen.scope.container;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;

import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.gui.inventory.GuiContainerCreative;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.network.Packet;
import net.minecraft.network.play.client.C0DPacketCloseWindow;
import net.minecraft.network.play.client.C0EPacketClickWindow;
import net.minecraft.network.play.server.S01PacketJoinGame;
import net.minecraft.network.play.server.S03PacketTimeUpdate;
import net.minecraft.network.play.server.S12PacketEntityVelocity;
import net.minecraft.network.play.server.S14PacketEntity;
import net.minecraft.network.play.server.S18PacketEntityTeleport;
import net.minecraft.network.play.server.S19PacketEntityHeadLook;
import net.minecraft.network.play.server.S1CPacketEntityMetadata;
import net.minecraft.network.play.server.S20PacketEntityProperties;
import net.minecraft.network.play.server.S21PacketChunkData;
import net.minecraft.network.play.server.S22PacketMultiBlockChange;
import net.minecraft.network.play.server.S23PacketBlockChange;
import net.minecraft.network.play.server.S26PacketMapChunkBulk;
import net.minecraft.network.play.server.S29PacketSoundEffect;
import net.minecraft.network.play.server.S2APacketParticles;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.sbancuz.offscreen.config.ContainerProtocolConfig;
import com.sbancuz.offscreen.core.Driver;
import com.sbancuz.offscreen.mixins.early.MinecraftAccessor;
import com.sbancuz.offscreen.scope.ScopePipeline;
import com.sbancuz.offscreen.scope.ScreenScope;
import com.sbancuz.offscreen.scope.container.ContainerAdapter.PayloadEffect;
import com.sbancuz.offscreen.scope.container.ServerContainer.State;
import com.sbancuz.offscreen.scope.container.reopen.OpeningInteraction;
import com.sbancuz.offscreen.scope.container.routing.InboundPacketScope;
import com.sbancuz.offscreen.scope.container.routing.MainWindowScope;
import com.sbancuz.offscreen.scope.container.routing.MultiplexerScope;
import com.sbancuz.offscreen.scope.container.routing.OffThreadScope;
import com.sbancuz.offscreen.scope.container.routing.RoutingScope;
import com.sbancuz.offscreen.window.HostedScreen;
import com.sbancuz.offscreen.window.MainWindow;
import com.sbancuz.offscreen.window.Window;

/**
 * The server keeps one open container per player; this multiplexes it between every container
 * GUI the client shows, in the main window and in hosted windows: only one of them, the active
 * container, is open on the server at a time; the others are paused snapshots that are reopened
 * when the player uses them. It is the single owner of what the client knows about the server's
 * open container and the only source of changes to it. Main thread only, except the read-only
 * checks the outbound packet and click hooks make for packets from other threads.
 * <p>
 * The model is the {@link #activeContainer} (proven to be the server's open container at this
 * point of the inbound stream) and the {@link Phase}. It owns the parts the hooks work through:
 * the {@link RoutingScope} code runs in, the {@link GatedViewInput} and
 * {@link GatedViewOverlay}, the {@link ServerProbes} and the adapters. The places its views are in belong to
 * the window side: the {@link MainWindow} and the hosted {@link Window}s of the {@link Driver}.
 */
public final class ServerContainerMultiplexer {

    public static final Logger LOG = LogManager.getLogger("Offscreen/Containers");
    public static final ServerContainerMultiplexer INSTANCE = new ServerContainerMultiplexer();

    /** Frequent packets about entities, blocks and effects. Their handlers don't use the GUI globals. */
    private static final Set<Class<?>> WORLD_PACKETS = Set.of(
        S03PacketTimeUpdate.class,
        S12PacketEntityVelocity.class,
        S14PacketEntity.class,
        S14PacketEntity.S15PacketEntityRelMove.class,
        S14PacketEntity.S16PacketEntityLook.class,
        S14PacketEntity.S17PacketEntityLookMove.class,
        S18PacketEntityTeleport.class,
        S19PacketEntityHeadLook.class,
        S1CPacketEntityMetadata.class,
        S20PacketEntityProperties.class,
        S21PacketChunkData.class,
        S22PacketMultiBlockChange.class,
        S23PacketBlockChange.class,
        S26PacketMapChunkBulk.class,
        S29PacketSoundEffect.class,
        S2APacketParticles.class);

    /** What is known about the server's open container. */
    private enum Phase {
        /** a reset runs; the active container is a placeholder (the player inventory) */
        RESETTING,
        /** three resets failed; everything is gated until a retry succeeds */
        DEGRADED,
        /** the active container is proven and a procedure waits for the server */
        WAITING_FOR_SERVER,
        /** the active container is proven and nothing waits */
        IDLE
    }

    public final Minecraft mc = Minecraft.getMinecraft();
    /**
     * Who the code running on the main thread acts for: the main window, until a {@link RoutingScope} is entered. A
     * scope swaps this like any scope swaps the state it stands for, and puts the enclosing one back.
     */
    private RoutingScope routing = new MainWindowScope(this);
    private final RoutingScope offThreadRouting = new OffThreadScope(this);
    private volatile Thread mainThread;
    /** The main window's screen slot, one of the places a view can be in; the {@link Driver}'s, set at mod init. */
    public MainWindow mainWindow;
    public final GatedViewInput gatedInput = new GatedViewInput(this);
    public final GatedViewOverlay overlay = new GatedViewOverlay(this);
    /** Registered adapters, latest first. */
    private final List<ContainerAdapter> adapters = new CopyOnWriteArrayList<>();
    private ServerProbes probes = new ServerProbes(this);

    /** Set on join; until then, and after a disconnect, the multiplexer does nothing. */
    private boolean joined;
    /** The player inventory's record, rebuilt with the player object (join, respawn). */
    private ServerContainer playerInventory;
    /** Proven to be the server's open container. */
    public ServerContainer active;
    private Phase phase = Phase.RESETTING;
    private @Nullable ContainerSwitch runningSwitch;
    /** Containers the server opened that are not closed for good, by client container. */
    private final Map<Container, ServerContainer> openContainers = new IdentityHashMap<>();
    /** Client containers whose close logic already ran: it runs at most once. */
    private final Set<Container> closeLogicRan = Collections.newSetFromMap(new WeakHashMap<>());

    private final List<Runnable> deferred = new ArrayList<>();
    private boolean dead;
    private int packets;
    /** Ticks without progress, counted only while the watchdog is needed. */
    public int stall;

    private ServerContainerMultiplexer() {}

    /** On the main thread, at mod init. */
    public void init(final MainWindow mainWindow) {
        this.mainWindow = mainWindow;
        mainThread = Thread.currentThread();
        gatedInput.register();
    }

    public void registerAdapter(final ContainerAdapter adapter) {
        adapters.add(0, adapter);
    }

    public boolean onMainThread() {
        final Thread t = mainThread;
        return t == null || Thread.currentThread() == t;
    }

    /**
     * The scope the running code is in. The hooks ask it what to do, so they need not know where they are called from.
     */
    public RoutingScope routing() {
        if (onMainThread()) return routing;
        return offThreadRouting;
    }

    /** Makes {@code scope} the scope the main thread's code is in and returns the one it replaces. */
    public RoutingScope replaceRouting(final RoutingScope scope) {
        final RoutingScope replaced = routing;
        routing = scope;
        return replaced;
    }

    /** {@code Minecraft.displayGuiScreen}. */
    public void onDisplayGuiScreen(@Nullable final GuiScreen incoming, final Consumer<GuiScreen> vanilla) {
        if (!isInWorld()) vanilla.accept(incoming);
        else routing().displayScreen(incoming, vanilla);
    }

    /** {@code EntityClientPlayerMP.closeScreen} / {@code closeScreenNoPacket}. Returns true if handled. */
    public boolean onCloseScreen(final boolean packet) {
        if (!onMainThread() || !isInWorld()) return false;
        if (playerDead()) {
            onDeath(); // GuiContainer.updateScreen closes on death
            mainWindow.showUnrouted(null);
            return true;
        }

        routing().closeScreen(packet);
        return true;
    }

    /** One inbound play packet. */
    public void onInboundPacket(final Packet p, final Runnable handler) {
        packets++;
        if (p instanceof S01PacketJoinGame) {
            handler.run();
            onJoin();
            return;
        }

        if (isInWorld() && !WORLD_PACKETS.contains(p.getClass())) new InboundPacketScope(this, p).handle(handler);
        else handler.run();
    }

    /** One outbound packet: {@code send} lets it leave; the scope it is sent from may drop it or add a follow-up. */
    public void onOutboundPacket(final Packet p, final Runnable send) {
        Runnable action = send;
        try {
            if (isInWorld()) action = routing().routeOutbound(p, send);
        } catch (final RuntimeException e) {
            LOG.error("[Containers] outbound routing failed; passing the packet", e);
        }
        action.run();
    }

    /** Whether a click or C11 for window {@code w} may be sent by the running code. */
    public boolean allowsClick(final int w) {
        return !isInWorld() || routing().allowsClick(w);
    }

    /** A handler changed the open container silently (ModularUI2 close and reopen packets): check after it. */
    public void requestReconcile() {
        if (isInWorld()) routing().requestReconcile();
    }

    /** Whether {@code GuiContainer.onGuiClosed} may run this container's close logic itself. */
    public boolean allowsClientCloseLogic(final Container c) {
        return !isInWorld() || containerOf(c) == null && !closeLogicRan.contains(c);
    }

    /** Whether the multiplexer runs: joined, with a player and a world. */
    public boolean isInWorld() {
        return joined && mc.thePlayer != null && mc.theWorld != null;
    }

    public ServerContainer activeContainer() {
        return active;
    }

    public boolean knowsServerState() {
        return phase == Phase.WAITING_FOR_SERVER || phase == Phase.IDLE;
    }

    /** The active container is known and nothing waits for the server. */
    public boolean isIdle() {
        return phase == Phase.IDLE;
    }

    public boolean isDegraded() {
        return phase == Phase.DEGRADED;
    }

    public boolean idleAtPlayerInventory() {
        return isIdle() && active.isPlayerInventory();
    }

    public boolean isSwitching() {
        return runningSwitch != null;
    }

    /** A switch to a container the server opened runs: what opens now is that container reopening. */
    private boolean isReopening() {
        return runningSwitch != null && !runningSwitch.to.isPlayerInventory();
    }

    public ServerContainer playerInventory() {
        return playerInventory;
    }

    public ServerProbes probes() {
        return probes;
    }

    /** The record of a client container: the inventory's, an open one's, or null for one the server does not know. */
    @Nullable
    private ServerContainer containerOf(final Container c) {
        if (c == playerInventory.clientContainer) return playerInventory;
        return openContainers.get(c);
    }

    /** The container a screen shows; null for a free screen or none. */
    public @Nullable ServerContainer containerOf(@Nullable final GuiScreen s) {
        if (s instanceof GuiContainerCreative) return playerInventory;
        if (s instanceof GuiContainer gc) return containerOf(gc.inventorySlots);
        return null;
    }

    public boolean isFreeScreen(@Nullable final GuiScreen s) {
        return s != null && containerOf(s) == null;
    }

    public boolean hasOpenContainerOf(final ContainerAdapter adapter) {
        for (final ServerContainer b : openContainers.values()) if (b.adapter == adapter) return true;
        return false;
    }

    /** Closing the inventory container on the server would drop nothing: empty cursor and 2x2 grid. */
    public boolean playerInventoryDropsNothing() {
        return cursorStack() == null && !playerInventory.wouldDropItemsOnClose();
    }

    /** The inventory is the idle active container, and closing it would drop nothing. */
    public boolean idleAtQuietPlayerInventory() {
        return idleAtPlayerInventory() && playerInventoryDropsNothing();
    }

    @Nullable
    public ItemStack cursorStack() {
        return mc.thePlayer.inventory.getItemStack();
    }

    private boolean playerDead() {
        return mc.thePlayer.isDead || mc.thePlayer.getHealth() <= 0f;
    }

    /** The current screen inbound handlers see: the top screen of the active container's place. */
    public @Nullable GuiScreen screenForInboundHandlers() {
        final Optional<ScreenView> v = viewOf(active);
        if (v.isPresent()) return v.get()
            .topScreenOfPlace();
        if (mainWindow.gatingContainer() == null) return mainWindow.screen();
        return null;
    }

    /** Every hosted entry, bottom to top in each window. */
    public List<HostedScreen<?>> hostedScreens() {
        final List<HostedScreen<?>> out = new ArrayList<>();
        for (final Window w : Driver.INSTANCE.getWindows()) out.addAll(w.stack().entries);
        return out;
    }

    /** The view whose own screen shows {@code b}: the main window first, also for its covered screen. */
    private Optional<ScreenView> viewOf(final ServerContainer b) {
        if (mainWindow.hasViewOf(b)) return Optional.of(mainWindow);
        for (final Window w : Driver.INSTANCE.getWindows()) {
            for (final HostedScreen<?> e : w.stack().entries) if (containerOf(e.screen()) == b) return Optional.of(e);
        }
        return Optional.empty();
    }

    /** Removes every view that shows {@code b}. */
    private void removeViews(final ServerContainer b) {
        mainWindow.removeViewsOf(b);
        for (final HostedScreen<?> e : hostedScreens()) if (containerOf(e.screen()) == b) e.removeFromPlace();
    }

    /** The screen showing {@code b}, else the current one: the GUI a click on {@code b} is predicted for. */
    private @Nullable GuiScreen screenShowing(final ServerContainer b) {
        if (containerOf(mainWindow.covered) == b) return mainWindow.covered;
        return viewOf(b).map(ScreenView::screen)
            .orElse(mc.currentScreen);
    }

    /** Sends a packet as the multiplexer: it passes unchecked. */
    public void sendAsMultiplexer(final Packet p) {
        runAsMultiplexer(() -> mc.thePlayer.sendQueue.addToSendQueue(p));
    }

    /** Runs {@code r} (an adapter's channel write, an API trigger) so that what it sends passes unchecked. */
    public void runAsMultiplexer(final Runnable r) {
        new MultiplexerScope(this).run(r);
    }

    /** The adapter for a screen; vanilla's when no other claims it. */
    public ContainerAdapter adapterOf(final GuiScreen screen) {
        for (final ContainerAdapter a : adapters) if (a.handles(screen)) return a;
        return ContainerAdapter.VANILLA;
    }

    /** Classification of an outbound mod payload by the first adapter that knows it. */
    public PayloadEffect classifyPayload(final Packet packet) {
        for (final ContainerAdapter a : adapters) {
            final PayloadEffect o = a.classifyPayload(packet);
            if (o != PayloadEffect.UNKNOWN) return o;
        }
        return PayloadEffect.UNKNOWN;
    }

    /** A normal left click on a slot of {@code b}, with client prediction: parks and unparks the cursor stack. */
    public void clickSlot(final ServerContainer b, final int slot, final Consumer<Boolean> onAnswer) {
        final EntityClientPlayerMP player = mc.thePlayer;
        final short tid = b.clientContainer.getNextTransactionID(player.inventory);

        // predicted as the GUI showing b would predict it: with its screen and container as Minecraft's globals
        final ScreenScope itsGui = new ScreenScope(mainWindow, screenShowing(b), b.clientContainer);
        ScopePipeline.of(new MultiplexerScope(this), itsGui)
            .run(() -> {
                final ItemStack predicted = b.clientContainer.slotClick(slot, 0, 0, player);
                final C0EPacketClickWindow c = new C0EPacketClickWindow(b.windowId, slot, 0, 0, predicted, tid);
                probes.sendAndAwait(c, null, onAnswer, () -> refresh(b, () -> onAnswer.accept(false)));
            });
    }

    /** Places screens the server opens in reply to a view in that view's place; the main window gets them anyway. */
    public void attributeArrivalsTo(final ScreenView v) {
        if (v == mainWindow || !knowsServerState()) return;
        if (probes.barrierSupported) {
            probes.sendBarrier(v, ServerProbes.NOTHING);
            return;
        }

        if (!isIdle()) return;
        phase = Phase.WAITING_FOR_SERVER;
        probes.ask(active, v, this::becomeIdle, this::resetToPlayerInventory);
    }

    /** Runs {@code r} the next time the multiplexer is idle. */
    public void whenIdle(final Runnable r) {
        if (isIdle()) r.run();
        else deferred.add(r);
    }

    private void becomeIdle() {
        phase = Phase.IDLE;
        stall = 0;
        while (isIdle() && !deferred.isEmpty()) deferred.remove(0)
            .run();
    }

    /** The running procedure is superseded: older probe answers trigger nothing, a switch ends. */
    private void abandonRunningProcedure() {
        probes.epoch++;
        final ContainerSwitch t = runningSwitch;
        runningSwitch = null;
        if (t != null) t.notifyDone(false);
    }

    /** The running switch is over; the active container is ready. */
    public void switchEnded() {
        runningSwitch = null;
        becomeIdle();
    }

    /** Refreshes the open container's contents and the cursor, then becomes idle. */
    public void refreshActive() {
        phase = Phase.WAITING_FOR_SERVER;
        refresh(active, this::becomeIdle);
    }

    /**
     * Refreshes {@code b}, which should be open. After a rejected click the server ignores clicks until the client
     * confirms the rejection. The client has sent the confirmation by the time the first question fails, so the second
     * question decides.
     */
    private void refresh(final ServerContainer b, final Runnable done) {
        probes.ask(b, done, () -> probes.ask(b, done, this::resetToPlayerInventory));
    }

    /** Waits until the server has the inventory open. What opens before that is shown in {@code place}. */
    private void awaitPlayerInventory(@Nullable final ScreenView place) {
        phase = Phase.WAITING_FOR_SERVER;
        probes.ask(playerInventory, place, this::settleAtPlayerInventory, this::resetToPlayerInventory);
    }

    private void settleAtPlayerInventory() {
        active = playerInventory;
        becomeIdle();
    }

    /**
     * A container stops being the server's open one: paused while a view shows it, closed for
     * good otherwise.
     */
    public void pauseContainer(final ServerContainer b) {
        if (b.isPlayerInventory() || b.state == State.CLOSED) return;
        if (viewOf(b).isPresent()) b.setState(State.PAUSED);
        else closeContainer(b);
    }

    /** Closed for good: views closed, close logic run once, adapter told. */
    public void closeContainer(final ServerContainer b) {
        if (b.isPlayerInventory() || b.state == State.CLOSED) return;
        b.setState(State.CLOSED);
        removeViews(b);
        openContainers.remove(b.clientContainer);
        runClientCloseLogic(b.clientContainer);
        b.adapter.onContainerClosed(b);
    }

    /**
     * The client-side close logic of a container, at most once, with nothing it sends reaching the
     * server and the client inventory and cursor restored afterwards: the server's state is the
     * real one.
     */
    private void runClientCloseLogic(final Container clientContainer) {
        if (!closeLogicRan.add(clientContainer)) return;

        final EntityClientPlayerMP player = mc.thePlayer;
        final InventoryPlayer inventory = player.inventory;
        final ItemStack[] mainInventory = copyOf(inventory.mainInventory);
        final ItemStack[] armor = copyOf(inventory.armorInventory);
        final ItemStack held = ItemStack.copyItemStack(inventory.getItemStack());

        try {
            final ScreenScope itsGui = new ScreenScope(mainWindow, mc.currentScreen, clientContainer);
            ScopePipeline.of(new MultiplexerScope(this, true), itsGui)
                .run(() -> clientContainer.onContainerClosed(player));
        } catch (final RuntimeException e) {
            LOG.warn("[Containers] client-side container close failed", e);
        } finally {
            System.arraycopy(mainInventory, 0, inventory.mainInventory, 0, mainInventory.length);
            System.arraycopy(armor, 0, inventory.armorInventory, 0, armor.length);
            inventory.setItemStack(held);
        }
    }

    private ItemStack[] copyOf(final ItemStack[] stacks) {
        final ItemStack[] out = new ItemStack[stacks.length];
        for (int i = 0; i < stacks.length; i++) out[i] = ItemStack.copyItemStack(stacks[i]);
        return out;
    }

    /** After the close packets of the active container {@code b} left: {@code b} is paused or closed. */
    private void afterRelease(final ServerContainer b, final boolean pause) {
        abandonRunningProcedure();
        mc.thePlayer.inventory.setItemStack(null);
        if (pause) pauseContainer(b);
        else closeContainer(b);
        awaitPlayerInventory(null);
    }

    /** The active container closes for good. */
    private void closeActive(final ServerContainer b) {
        b.adapter.closeOnServer(b, this, true);
        afterRelease(b, false);
    }

    /**
     * A view of the inventory closed while it is open on the server, or the server closed it: the cursor is dropped.
     */
    public void closePlayerInventory(final boolean sendC0D) {
        final boolean dropsNothing = playerInventoryDropsNothing();
        if (sendC0D) sendAsMultiplexer(new C0DPacketCloseWindow(0));
        mc.thePlayer.inventory.setItemStack(null);
        if (!dropsNothing) awaitPlayerInventory(null);
    }

    /** A world interaction from an unhooked path while a container is open: pause it first, the server closes it. */
    public void pauseActiveForWorldUse() {
        LOG.warn("[Containers] world interaction from an unhooked path while {} is open: pausing it", active);
        active.adapter.closeOnServer(active, this, !active.openedBy.canEverReopen());
        afterRelease(active, true);
    }

    /** A view of {@code b} went away. {@code packet == false}: nothing is sent to the server. */
    public void viewClosed(final ServerContainer b, final boolean packet) {
        if (b != active) {
            // paused: no packet. A reopening target is left to its switch.
            if (b.state != State.REOPENING) closeContainer(b);
            return;
        }
        if (!isIdle()) return; // mid-procedure: a container without a view is closed once idle

        if (b.isPlayerInventory()) closePlayerInventory(packet); // C0D(0) as vanilla does; other inventory views stay
        else if (packet) closeActive(b);
        else {
            // closeScreenNoPacket, or the C0D already left: find out what the server has
            mc.thePlayer.inventory.setItemStack(null);
            reconcileWithServer();
        }
    }

    /** Where a screen shown by a handler goes; during a switch, what opens is the target reopening in place. */
    public ArrivalTarget arrivalTarget(final boolean arrival) {
        if (arrival && isReopening()) {
            if (viewOf(runningSwitch.to).orElse(null) instanceof ScreenView v) return v;
            return ArrivalTarget.HIDDEN;
        }
        if (probes.oldestCause() instanceof ArrivalTarget t && t.canPlace()) return t;
        return mainWindow;
    }

    /** The server opened {@code clientContainer}, shown by {@code screen}; it is the open container now. */
    public void onServerOpened(final Container clientContainer, final GuiScreen screen) {
        OpeningInteraction openedBy = OpeningInteraction.NONE;
        if (probes.oldestCause() instanceof OpeningInteraction o) openedBy = o;
        final ServerContainer b = new ServerContainer(
            clientContainer,
            clientContainer.windowId,
            adapterOf(screen),
            openedBy);
        openContainers.put(clientContainer, b);
        probes.forgetPending();
        if (isReopening()) {
            runningSwitch.onTargetOpened(b);
            return;
        }

        // when the active container wasn't ready, a C0D of ours may be in flight and close what just opened
        final boolean racing = !isIdle();
        final ServerContainer former = active;
        abandonRunningProcedure();

        pauseContainer(former);
        active = b;
        phase = Phase.WAITING_FOR_SERVER;
        if (racing) probes.ask(b, this::becomeIdle, this::resetToPlayerInventory);
        else probes.awaitContents(b, this::becomeIdle);
    }

    /** The server closed its open container; the inventory is open now. */
    public void onServerClosed() {
        stall = 0;
        mc.thePlayer.inventory.setItemStack(null);
        if (!knowsServerState()) return; // the reset continues

        final ServerContainer closed = active;
        // a server menu closes one GUI and then opens the next, which belongs in the same place
        final ScreenView place = viewOf(closed).orElse(null);
        closeContainer(closed);
        active = playerInventory;
        // the server still handles the reopening behind the close. A park for the closed window fails
        if (runningSwitch != null && runningSwitch.from == closed && !runningSwitch.waitingForPark) return;

        abandonRunningProcedure();
        if (closed.isPlayerInventory()) {
            // closeScreen() while nothing was open: close the client GUI like vanilla
            removeViews(closed);
            mainWindow.closeFreeScreen();
        }
        awaitPlayerInventory(place);
    }

    /**
     * Client screens changed in a way that implies the server's open container changed without the
     * multiplexer: ask the server what it has open.
     */
    public void reconcileWithServer() {
        if (!knowsServerState() || runningSwitch != null) return;

        final ServerContainer former = active;
        abandonRunningProcedure();
        phase = Phase.WAITING_FOR_SERVER;
        probes.ask(playerInventory, () -> {
            closeContainer(former);
            settleAtPlayerInventory();
        }, () -> keepIfStillOpen(former));
    }

    /** The server still has the container open. It stays active if a view still shows it. */
    private void keepIfStillOpen(final ServerContainer former) {
        if (former.isPlayerInventory()) resetToPlayerInventory();
        else if (former.state == State.OPEN && viewOf(former).isPresent()) becomeIdle();
        else closeActive(former);
    }

    /**
     * Closes whatever is open and checks that the inventory is: three tries, then degraded. With debug logging the
     * trace shows the trigger.
     */
    public void resetToPlayerInventory() {
        if (ContainerProtocolConfig.debugLog) LOG.warn("[Containers] reset (active {})", active, new Throwable());
        else LOG.warn("[Containers] reset (active {})", active);
        abandonRunningProcedure();
        active = playerInventory;
        stall = 0;
        if (phase != Phase.DEGRADED) phase = Phase.RESETTING;
        resetAttempt(1);
    }

    private void resetAttempt(final int n) {
        if (n > 3) {
            LOG.error("[Containers] degraded: the server's open container is still unknown after three resets");
            phase = Phase.DEGRADED;
            return;
        }

        sendAsMultiplexer(new C0DPacketCloseWindow(0));
        probes.ask(playerInventory, () -> {
            for (final ServerContainer b : new ArrayList<>(openContainers.values())) pauseContainer(b);
            settleAtPlayerInventory();
        }, () -> resetAttempt(n + 1));
    }

    /** Containers without a view, or whose target is gone, are closed; checked each tick while idle. */
    private void closeUnreachable() {
        for (final ServerContainer b : new ArrayList<>(openContainers.values())) {
            if (viewOf(b).isEmpty()) {
                // the active container is open on the server too
                if (b == active) closeActive(b);
                else closeContainer(b);
            } else if (b.state == State.PAUSED && b.openedBy.targetGoneForGood()) {
                LOG.info("[Containers] {} lost access; closing it", b);
                closeContainer(b);
            }
            if (!isIdle()) return;
        }
    }

    /**
     * Starts switching the server's open container from the active one to {@code to}. Returns
     * {@link OverlayHint#NONE} when it started, else why it was refused; then nothing was sent
     * and {@code done} will not run.
     *
     * @param keepParked a parked cursor stack stays in the inventory
     * @param done       receives whether {@code to} ended up the idle active container
     */
    public OverlayHint switchTo(final ServerContainer to, final boolean keepParked, final Consumer<Boolean> done) {
        final OverlayHint refused = whySwitchRefused(to);
        if (refused != OverlayHint.NONE) return refused;

        final ContainerSwitch t = new ContainerSwitch(this, to, keepParked, done);
        runningSwitch = t;
        phase = Phase.WAITING_FOR_SERVER;
        if (!to.isPlayerInventory()) to.setState(State.REOPENING);
        t.start();
        return OverlayHint.NONE;
    }

    /** Why a switch would be refused, in this order. */
    private OverlayHint whySwitchRefused(final ServerContainer to) {
        if (!isIdle() || to.state == State.CLOSED || active == to) return OverlayHint.BUSY;
        if (active.wouldDropItemsOnClose()) return OverlayHint.PINNED;
        final ItemStack cursor = cursorStack();
        if (cursor != null && active.findParkingSlot(cursor)
            .isEmpty()) return OverlayHint.NO_PARK_SLOT;
        if (!to.openedBy.canReplayNow()) return OverlayHint.CANNOT_REOPEN;
        return OverlayHint.NONE;
    }

    /** Right click on a block or entity, item use, horse inventory request. Returns true to cancel it. */
    public boolean onWorldUse(final boolean horse) {
        if (!onMainThread() || !isInWorld()) return false;
        if (!isIdle()) return true;
        final Consumer<Boolean> again = ok -> { if (ok) repeatUse(horse); };
        if (!active.isPlayerInventory()) {
            active.showHint(switchTo(playerInventory, true, again)); // close the active container first
            return true;
        }

        if (cursorStack() == null) return false;
        parkCursorThen(() -> repeatUse(horse));
        return true;
    }

    /** Parks a loaded cursor before opening another GUI. A refused or rejected park stops the action. */
    private void parkCursorThen(final Runnable done) {
        final ItemStack cursor = cursorStack();
        if (cursor == null) {
            done.run();
            return;
        }

        final Optional<Slot> slot = active.findParkingSlot(cursor);
        if (slot.isEmpty()) {
            active.showHint(OverlayHint.NO_PARK_SLOT);
            return;
        }

        phase = Phase.WAITING_FOR_SERVER;
        clickSlot(active, slot.get().slotNumber, ok -> {
            if (ok) deferred.add(0, done);
            else active.showHint(OverlayHint.PARK_FAILED);
            becomeIdle();
        });
    }

    /** The interaction is repeated once if its key is still down. */
    private void repeatUse(final boolean horse) {
        if (horse && mc.gameSettings.keyBindInventory.getIsKeyPressed()) mc.thePlayer.func_110322_i();
        if (horse || !mc.gameSettings.keyBindUseItem.getIsKeyPressed()) return;
        if (mc instanceof MinecraftAccessor accessor) accessor.offscreen$rightClick();
    }

    /**
     * Opens what {@code trigger} makes the server open into the window {@code where} supplies,
     * which is asked for when the server opens something.
     */
    public void openInWindow(final Supplier<Window> where, final Runnable trigger) {
        if (!isInWorld() || isDegraded()) return;
        final ApiOpenRequest req = new ApiOpenRequest(this, where);

        final Runnable fire = () -> {
            phase = Phase.WAITING_FOR_SERVER;
            runAsMultiplexer(trigger);
            probes.ask(playerInventory, req, this::becomeIdle, this::resetToPlayerInventory);
        };
        whenIdle(() -> {
            if (active.isPlayerInventory()) parkCursorThen(fire);
            else active.showHint(switchTo(playerInventory, true, ok -> { if (ok) fire.run(); }));
        });
    }

    /** S01: tests whether the server answers barriers, then the inventory is the active container. */
    private void onJoin() {
        forgetEverything();
        joined = true;
        playerInventory = ServerContainer.playerInventory(mc.thePlayer.inventoryContainer);
        active = playerInventory;

        // a server with barrier support answers this before the click of ask()
        probes.sendBarrier(null, ServerProbes.NOTHING);
        probes.ask(playerInventory, this::settleAtPlayerInventory, this::resetToPlayerInventory);
    }

    /** S07: the player object was replaced. */
    public void onRespawn() {
        closeAllButPlayerInventory();
        playerInventory = ServerContainer.playerInventory(mc.thePlayer.inventoryContainer);
        dead = false;
        resetToPlayerInventory();
        whenIdle(() -> { for (final ContainerAdapter a : adapters) a.afterRespawn(this); });
    }

    /**
     * S06 with health 0, or a dead player at a tick: C0D as vanilla sends it, then check that the inventory is open.
     */
    public void onDeath() {
        if (dead) return;
        dead = true;
        if (knowsServerState() && !active.isPlayerInventory())
            sendAsMultiplexer(new C0DPacketCloseWindow(active.windowId));
        closeAllButPlayerInventory();
        if (knowsServerState()) phase = Phase.WAITING_FOR_SERVER;
        probes.ask(playerInventory, this::settleAtPlayerInventory, this::resetToPlayerInventory);
    }

    /** Every container but the inventory closes for good, and so do their views. */
    private void closeAllButPlayerInventory() {
        abandonRunningProcedure();
        for (final ServerContainer b : new ArrayList<>(openContainers.values())) closeContainer(b);
        removeViews(playerInventory);
    }

    /** Disconnect, world unload: drop everything, no packets. */
    private void forgetEverything() {
        Driver.INSTANCE.closeAll();
        mainWindow.covered = null;
        for (final ServerContainer b : openContainers.values()) b.state = State.CLOSED;
        openContainers.clear();

        deferred.clear();
        probes = new ServerProbes(this);
        runningSwitch = null;
        phase = Phase.RESETTING;
        joined = false;
        dead = false;
    }

    public void tick() {
        if (!isInWorld()) {
            if (joined) forgetEverything();
            return;
        }

        if (playerDead()) onDeath();
        else dead = false;
        resetIfStalled();
        if (isIdle()) closeUnreachable();
        mainWindow.restoreIngameFocus();
    }

    /**
     * Watchdog, only without a barrier: reset when nothing progressed for a while; it also retries degraded. A
     * premature reset is safe.
     */
    private void resetIfStalled() {
        final boolean watched = isDegraded() || !probes.barrierSupported;
        final boolean moving = !mc.isGamePaused() && packets > 0;
        packets = 0;
        if (isIdle() || !watched) stall = 0;
        else if (moving && ++stall >= ContainerProtocolConfig.watchdogTicks) resetToPlayerInventory();
    }
}
