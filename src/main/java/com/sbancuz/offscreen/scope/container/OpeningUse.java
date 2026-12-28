package com.sbancuz.offscreen.scope.container;

import java.util.function.Consumer;
import java.util.function.Predicate;

import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityClientPlayerMP;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.network.Packet;
import net.minecraft.network.play.client.C02PacketUseEntity;
import net.minecraft.network.play.client.C08PacketPlayerBlockPlacement;
import net.minecraft.network.play.client.C09PacketHeldItemChange;
import net.minecraft.network.play.client.C0BPacketEntityAction;
import net.minecraft.network.play.server.S23PacketBlockChange;
import net.minecraft.tileentity.TileEntity;

/**
 * A world interaction that opened a container is a C08, a C02, or the C0B of the inventory key on a mount. When the
 * target is unchanged, the same packet opens the container again.
 */
public final class OpeningUse {

    private static final int FACE_IN_AIR = 255;
    private static final int NO_SLOT = -1;

    private final Minecraft mc = Minecraft.getMinecraft();
    private final Packet packet;
    private final int entityId;
    private final int dimension;
    private final boolean wasSneaking;
    private final @Nullable ItemStack held;
    private final int hotbarSlot;
    private final @Nullable Object target;

    private OpeningUse(final Packet packet, @Nullable final ItemStack held, @Nullable final Entity entity) {
        final EntityClientPlayerMP player = mc.thePlayer;
        this.packet = packet;
        this.entityId = entity == null ? 0 : entity.getEntityId();
        this.dimension = player.dimension;
        this.wasSneaking = player.isSneaking();
        this.held = ItemStack.copyItemStack(held);
        this.hotbarSlot = player.inventory.currentItem;
        this.target = observeTarget();
    }

    /**
     * Returns null for an interaction that can't be repeated, such as a click on an entity that the client doesn't
     * have.
     */
    public static @Nullable OpeningUse recordPacket(final Packet packet) {
        final Minecraft mc = Minecraft.getMinecraft();
        if (packet instanceof C08PacketPlayerBlockPlacement c) {
            if (c.func_149568_f() == FACE_IN_AIR && c.func_149574_g() == null) return null;
            return new OpeningUse(packet, c.func_149574_g(), null);
        }

        Entity entity = mc.thePlayer.ridingEntity;
        if (packet instanceof C02PacketUseEntity c) entity = c.func_149564_a(mc.theWorld);
        if (entity == null) return null;
        return new OpeningUse(packet, mc.thePlayer.getHeldItem(), entity);
    }

    public boolean isRepeatOf(final OpeningUse other) {
        if (entityId != other.entityId || !isRecordedItem(other.held)) return false;
        if (packet instanceof C08PacketPlayerBlockPlacement c
            && other.packet instanceof C08PacketPlayerBlockPlacement o)
            return c.func_149576_c() == o.func_149576_c() && c.func_149571_d() == o.func_149571_d()
                && c.func_149570_e() == o.func_149570_e();
        return packet.getClass() == other.packet.getClass();
    }

    public boolean isAnsweredBy(final S23PacketBlockChange change) {
        return isOnBlock() && packet instanceof C08PacketPlayerBlockPlacement c
            && c.func_149576_c() == change.func_148879_d()
            && c.func_149571_d() == change.func_148878_e()
            && c.func_149570_e() == change.func_148877_f();
    }

    public boolean isOnBlock() {
        return packet instanceof C08PacketPlayerBlockPlacement c && c.func_149568_f() != FACE_IN_AIR;
    }

    /** Returns the type of the target, or null when the client doesn't have the chunk or the entity. */
    private @Nullable Object observeTarget() {
        if (packet instanceof C08PacketPlayerBlockPlacement c) {
            // a use in the air doesn't have a target that can change
            if (c.func_149568_f() == FACE_IN_AIR) return packet;
            final int x = c.func_149576_c(), y = c.func_149571_d(), z = c.func_149570_e();
            if (!mc.theWorld.getChunkProvider()
                .chunkExists(x >> 4, z >> 4)) return null;
            // a running machine may swap its block, such as the furnace and the lit furnace
            if (mc.theWorld.getTileEntity(x, y, z) instanceof TileEntity tile) return tile.getClass();
            return mc.theWorld.getBlock(x, y, z);
        }

        final Entity entity = mc.theWorld.getEntityByID(entityId);
        if (entity == null) return null;
        return entity.isDead ? Void.class : entity.getClass();
    }

    public boolean canReplay() {
        final Object now = observeTarget();
        if (mc.thePlayer.dimension != dimension || now == null || !now.equals(target)) return false;
        if (!usesHeldItem()) return mc.thePlayer.ridingEntity == mc.theWorld.getEntityByID(entityId);
        return findReplaySlot() != NO_SLOT;
    }

    public boolean isTargetGone() {
        if (mc.thePlayer.dimension != dimension) return true;
        final Object now = observeTarget();
        return now != null && !now.equals(target);
    }

    private boolean usesHeldItem() {
        return !(packet instanceof C0BPacketEntityAction);
    }

    private int findReplaySlot() {
        final InventoryPlayer inventory = mc.thePlayer.inventory;
        if (isRecordedItem(inventory.mainInventory[inventory.currentItem])) return inventory.currentItem;
        if (isRecordedItem(inventory.mainInventory[hotbarSlot])) return hotbarSlot;
        final int slot = findHotbarSlot(this::isRecordedItem);
        if (slot != NO_SLOT || wasSneaking || target == packet) return slot;
        // a tool could change the target, such as a wrench that turns a machine
        return findHotbarSlot(s -> s == null || s.getItem() instanceof ItemBlock);
    }

    /** Powered items change their tag while their GUI is open, so tag and count don't matter. */
    private boolean isRecordedItem(@Nullable final ItemStack stack) {
        if (held == null || stack == null) return held == stack;
        if (stack.getItem() != held.getItem()) return false;
        return !stack.getHasSubtypes() || stack.getItemDamage() == held.getItemDamage();
    }

    private int findHotbarSlot(final Predicate<ItemStack> matches) {
        for (int i = 0; i < InventoryPlayer.getHotbarSize(); i++) {
            if (matches.test(mc.thePlayer.inventory.mainInventory[i])) return i;
        }
        return NO_SLOT;
    }

    /** Repeats the interaction without the use code of the client. Mods open client screens from the use code. */
    public void replay(final Consumer<Packet> send) {
        if (!usesHeldItem()) {
            send.accept(packet);
            return;
        }

        final EntityClientPlayerMP player = mc.thePlayer;
        final int slot = findReplaySlot();
        final boolean isSneaking = player.isSneaking();
        if (wasSneaking != isSneaking) send.accept(sneakPacket(wasSneaking));

        // the client may not have sent the current hotbar slot yet
        send.accept(new C09PacketHeldItemChange(slot));
        send.accept(usePacket(player.inventory.mainInventory[slot]));
        if (slot != player.inventory.currentItem)
            send.accept(new C09PacketHeldItemChange(player.inventory.currentItem));
        if (wasSneaking != isSneaking) send.accept(sneakPacket(isSneaking));
    }

    private Packet sneakPacket(final boolean isSneaking) {
        return new C0BPacketEntityAction(mc.thePlayer, isSneaking ? 1 : 2);
    }

    private Packet usePacket(@Nullable final ItemStack stack) {
        if (!(packet instanceof C08PacketPlayerBlockPlacement c)) return packet;
        return new C08PacketPlayerBlockPlacement(
            c.func_149576_c(),
            c.func_149571_d(),
            c.func_149570_e(),
            c.func_149568_f(),
            stack,
            c.func_149573_h(),
            c.func_149569_i(),
            c.func_149575_j());
    }
}
