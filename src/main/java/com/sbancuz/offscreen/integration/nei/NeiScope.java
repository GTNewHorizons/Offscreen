package com.sbancuz.offscreen.integration.nei;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.item.ItemStack;

import com.sbancuz.offscreen.Offscreen;
import com.sbancuz.offscreen.mixins.late.BookmarkPanelAccessor;
import com.sbancuz.offscreen.mixins.late.ItemPanelsAccessor;
import com.sbancuz.offscreen.mixins.late.LayoutManagerAccessor;
import com.sbancuz.offscreen.scope.Scope;

import codechicken.nei.BookmarkPanel;
import codechicken.nei.Button;
import codechicken.nei.ButtonCycled;
import codechicken.nei.FastTransferManager;
import codechicken.nei.ItemList;
import codechicken.nei.ItemList.ItemsLoadedCallback;
import codechicken.nei.ItemPanel;
import codechicken.nei.ItemQuantityField;
import codechicken.nei.ItemZoom;
import codechicken.nei.LayoutManager;
import codechicken.nei.NEIController;
import codechicken.nei.RestartableTask;
import codechicken.nei.SearchField;
import codechicken.nei.SubsetWidget;
import codechicken.nei.Widget;
import codechicken.nei.api.GuiInfo;
import codechicken.nei.api.INEIGuiHandler;
import codechicken.nei.api.IRecipeOverlayRenderer;
import codechicken.nei.api.ItemFilter;
import codechicken.nei.bookmark.BookmarkStorage;
import codechicken.nei.guihook.GuiContainerManager;
import lombok.NoArgsConstructor;

public final class NeiScope implements Scope {

    private static final Field managerField;
    private static final Map<SearchField, NeiScope> searchFieldScopes = Collections
        .synchronizedMap(new WeakHashMap<>());
    private static final Ctx MAIN_WINDOW = new Ctx();
    /** Null while NEI has the panels of the main window. */
    private static @Nullable NeiScope live;

    static {
        try {
            managerField = GuiContainer.class.getDeclaredField("manager");
            managerField.setAccessible(true);
        } catch (NoSuchFieldException e) {
            throw new RuntimeException("NEI manager field not found", e);
        }
    }

    public static @Nullable GuiContainerManager getManager(final GuiContainer container) {
        try {
            return (GuiContainerManager) managerField.get(container);
        } catch (final IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    private final Supplier<GuiContainer> containerSupplier;
    private final Supplier<GuiContainer> mainWindowContainer;
    private final Ctx own = new Ctx();
    private @Nullable GuiContainer container;
    /** The scopes before the runs that haven't returned. */
    private final List<Enclosing> enclosing = new ArrayList<>();
    /**
     * Filters the items for this window's search off the game thread, as NEI's own {@code ItemList.updateFilter} does
     * for the main window; a change while it runs restarts it. The result waits in {@link #filteredItems} for the next
     * entry, which hands it to the panel on the game thread.
     */
    private final RestartableTask filterTask = new RestartableTask("Offscreen NEI Item Filtering") {

        @Override
        public void execute() {
            if (!ItemList.loadFinished) return;
            final ItemFilter filter = own.searchField.getFilter();
            final ArrayList<ItemStack> filtered;
            try {
                filtered = ItemList.forkJoinPool.submit(
                    () -> ItemList.items.parallelStream()
                        .filter(item -> filter == null || filter.matches(item))
                        .collect(Collectors.toCollection(ArrayList::new)))
                    .get();
            } catch (final InterruptedException | ExecutionException e) {
                Offscreen.LOG.warn("[Offscreen] NEI item filtering failed", e);
                return;
            }
            if (!interrupted()) filteredItems.set(filtered);
        }
    };
    private final AtomicReference<ArrayList<ItemStack>> filteredItems = new AtomicReference<>();

    public NeiScope(final Supplier<GuiContainer> containerSupplier, final Supplier<GuiContainer> mainWindowContainer) {
        this.containerSupplier = containerSupplier;
        this.mainWindowContainer = mainWindowContainer;

        final Ctx saved = new Ctx();
        saved.capture();

        BookmarkPanel originalBookmarkPanel = saved.bookmarkPanel;
        final BookmarkStorage originalStorage = ((BookmarkPanelAccessor) originalBookmarkPanel).getStorage();

        final BookmarkPanel offscreenPanel = new BookmarkPanel();
        ((BookmarkPanelAccessor) offscreenPanel).setStorage(originalStorage);

        ItemPanelsAccessor.setItemPanel(new ItemPanel());
        ItemPanelsAccessor.setBookmarkPanel(offscreenPanel);
        LayoutManagerAccessor.invokeInit();
        LayoutManager.getLayoutStyle()
            .init();
        LayoutManager.itemZoom = new InertItemZoom();

        own.capture();

        GuiContainerManager.inputHandlers.remove(own.itemZoom);
        synchronized (ItemList.itemFilterers) {
            ItemList.itemFilterers.remove(own.searchField);
        }

        saved.apply();

        searchFieldScopes.put(own.searchField, this);
        filterTask.restart();

        ItemsLoadedCallback loadCallback = filterTask::restart;
        ItemList.loadCallbacks.add(loadCallback);
    }

    @Override
    public void enter() {
        enclosing.add(new Enclosing(live, live == null ? null : live.container));
        switchTo(this);
        LayoutManager.bookmarkPanel.update();

        final ArrayList<ItemStack> filtered = filteredItems.getAndSet(null);
        if (filtered != null) {
            own.itemPanel.getGrid()
                .setItems(filtered);
            own.itemPanel.realItems = filtered;
        }
        showPanelsOn(containerSupplier.get());

        if (!LayoutManager.itemsLoaded) {
            ItemList.loadItems.restart();
        }
    }

    private void switchTo(@Nullable final NeiScope next) {
        if (next == live) return;
        final Ctx previous = live == null ? MAIN_WINDOW : live.own;
        final Ctx loaded = next == null ? MAIN_WINDOW : next.own;
        live = next;

        previous.capture();
        previous.captureViewState();
        loaded.apply();
        loaded.applyViewState();
        if (next == null) MAIN_WINDOW.clear();
    }

    private void showPanelsOn(@Nullable final GuiContainer shown) {
        container = shown;
        NEIController.manager = shown == null ? null : getManager(shown);
        layOut(shown);
    }

    private void layOut(@Nullable final GuiContainer container) {
        // the manager is null until `setWorldAndResolution()`. `LayoutManager.layout()` throws before that call
        if (container == null || getManager(container) == null) return;

        final Minecraft mc = Minecraft.getMinecraft();
        final GuiScreen current = mc.currentScreen;
        mc.currentScreen = container;
        try {
            LayoutManager.layout(container);
        } finally {
            mc.currentScreen = current;
        }
    }

    @Override
    public void restore() {
        final Enclosing outside = enclosing.remove(enclosing.size() - 1);
        switchTo(outside.scope);
        container = null;

        // the bookmark panels share a grid, and the slot highlight uses the grid before the next `renderObjects()`
        if (outside.scope == null) layOut(mainWindowContainer.get());
        else outside.scope.showPanelsOn(outside.container);
    }

    public static boolean isOffscreenSearchField(SearchField field) {
        return searchFieldScopes.containsKey(field);
    }

    public static void onOffscreenSearchChanged(SearchField field) {
        final NeiScope scope = searchFieldScopes.get(field);
        if (scope != null) {
            scope.filterTask.restart();
        }
    }

    private record Enclosing(@Nullable NeiScope scope, @Nullable GuiContainer container) {}

    private static final class InertItemZoom extends ItemZoom {

        @Override
        public void draw(final int mousex, final int mousey) {}

        @Override
        public void resize(final GuiContainer gui) {}

        @Override
        public boolean mouseScrolled(final GuiContainer gui, final int mousex, final int mousey, final int scrolled) {
            return false;
        }

        @Override
        public boolean lastKeyTyped(final GuiContainer gui, final char keyChar, final int keyID) {
            return false;
        }
    }

    @NoArgsConstructor
    private static final class Ctx {

        private static final Ctx NULL_CTX = new Ctx();

        private ItemPanel itemPanel;
        private BookmarkPanel bookmarkPanel;
        private SubsetWidget dropDown;
        private SearchField searchField;
        private ItemZoom itemZoom;
        private ButtonCycled options;
        private ButtonCycled bookmarksButton;
        private Button more;
        private Button less;
        private ItemQuantityField quantity;
        private Button delete;
        private ButtonCycled gamemode;
        private Button rain;
        private ButtonCycled magnet;
        private Button heal;
        private Button[] timeButtons;
        private GuiContainerManager manager;
        private Widget inputFocused;
        private Set<Widget> drawWidgets;
        private Set<Widget> controlWidgets;
        private FastTransferManager fastTransferManager;
        private IRecipeOverlayRenderer overlayRenderer;
        private List<INEIGuiHandler> guiHandlers = new ArrayList<>();

        private void captureViewState() {
            fastTransferManager = NEIController.fastTransferManager;
            overlayRenderer = LayoutManager.overlayRenderer;

            // the GUI handlers that are containers belong to the view, the rest are global
            final List<INEIGuiHandler> list = new ArrayList<>();
            GuiInfo.readLock.lock();
            try {
                for (final INEIGuiHandler h : GuiInfo.guiHandlers) {
                    if (h instanceof GuiContainer) list.add(h);
                }
            } finally {
                GuiInfo.readLock.unlock();
            }
            guiHandlers = list;
        }

        private void applyViewState() {
            NEIController.fastTransferManager = fastTransferManager;
            LayoutManager.overlayRenderer = overlayRenderer;

            GuiInfo.writeLock.lock();
            try {
                GuiInfo.guiHandlers.removeIf(h -> h instanceof GuiContainer);
                GuiInfo.guiHandlers.addAll(guiHandlers);
            } finally {
                GuiInfo.writeLock.unlock();
            }
        }

        public void capture() {
            this.manager = NEIController.manager;
            this.itemPanel = ItemPanelsAccessor.getItemPanel();
            this.bookmarkPanel = LayoutManager.bookmarkPanel;
            this.dropDown = LayoutManager.dropDown;
            this.searchField = LayoutManager.searchField;
            this.itemZoom = LayoutManager.itemZoom;
            this.options = LayoutManager.options;
            this.bookmarksButton = LayoutManager.bookmarksButton;
            this.more = LayoutManager.more;
            this.less = LayoutManager.less;
            this.quantity = LayoutManager.quantity;
            this.delete = LayoutManager.delete;
            this.gamemode = LayoutManager.gamemode;
            this.rain = LayoutManager.rain;
            this.magnet = LayoutManager.magnet;
            this.heal = LayoutManager.heal;
            this.timeButtons = LayoutManager.timeButtons;
            this.inputFocused = LayoutManager.getInputFocused();
            this.drawWidgets = LayoutManagerAccessor.getDrawWidgets();
            this.controlWidgets = LayoutManagerAccessor.getControlWidgets();
        }

        public void apply() {
            NEIController.manager = this.manager;
            ItemPanelsAccessor.setItemPanel(this.itemPanel);
            ItemPanelsAccessor.setBookmarkPanel(this.bookmarkPanel);
            LayoutManager.itemPanel = this.itemPanel;
            LayoutManager.bookmarkPanel = this.bookmarkPanel;
            LayoutManager.dropDown = this.dropDown;
            LayoutManager.searchField = this.searchField;
            LayoutManager.itemZoom = this.itemZoom;
            LayoutManager.options = this.options;
            LayoutManager.bookmarksButton = this.bookmarksButton;
            LayoutManager.more = this.more;
            LayoutManager.less = this.less;
            LayoutManager.quantity = this.quantity;
            LayoutManager.delete = this.delete;
            LayoutManager.gamemode = this.gamemode;
            LayoutManager.rain = this.rain;
            LayoutManager.magnet = this.magnet;
            LayoutManager.heal = this.heal;
            LayoutManager.timeButtons = this.timeButtons;
            LayoutManager.setInputFocused(this.inputFocused);
            LayoutManagerAccessor.setDrawWidgets(this.drawWidgets);
            LayoutManagerAccessor.setControlWidgets(this.controlWidgets);
        }

        public void clear() {
            swap(NULL_CTX);
        }

        public void swap(Ctx other) {
            this.itemPanel = other.itemPanel;
            this.bookmarkPanel = other.bookmarkPanel;
            this.dropDown = other.dropDown;
            this.searchField = other.searchField;
            this.itemZoom = other.itemZoom;
            this.options = other.options;
            this.bookmarksButton = other.bookmarksButton;
            this.more = other.more;
            this.less = other.less;
            this.quantity = other.quantity;
            this.delete = other.delete;
            this.gamemode = other.gamemode;
            this.rain = other.rain;
            this.magnet = other.magnet;
            this.heal = other.heal;
            this.timeButtons = other.timeButtons;
            this.manager = other.manager;
            this.inputFocused = other.inputFocused;
            this.drawWidgets = other.drawWidgets;
            this.controlWidgets = other.controlWidgets;
        }
    }
}
