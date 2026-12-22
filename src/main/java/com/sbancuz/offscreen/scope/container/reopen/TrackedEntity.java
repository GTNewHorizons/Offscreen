package com.sbancuz.offscreen.scope.container.reopen;

import javax.annotation.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;

/** An entity recorded by id and class. */
public record TrackedEntity(int id, Class<?> cls) {

    public TrackedEntity(final Entity e) {
        this(e.getEntityId(), e.getClass());
    }

    @Nullable
    public Entity find() {
        return Minecraft.getMinecraft().theWorld.getEntityByID(id);
    }

    public boolean alive() {
        return find() instanceof Entity e && !e.isDead && e.getClass() == cls;
    }

    public boolean gone() {
        return find() instanceof Entity e && (e.isDead || e.getClass() != cls);
    }
}
