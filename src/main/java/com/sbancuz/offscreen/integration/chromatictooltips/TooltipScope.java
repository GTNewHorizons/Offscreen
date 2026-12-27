package com.sbancuz.offscreen.integration.chromatictooltips;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;

import com.sbancuz.offscreen.Offscreen;
import com.sbancuz.offscreen.scope.Scope;

import lombok.SneakyThrows;

/**
 * ChromaticTooltips has the hovered tooltip in static fields until the next {@code DrawScreenEvent.Post}. The mouse can
 * rest on an item in two windows at once, so {@link TooltipScope} swaps the fields for each window.
 */
public final class TooltipScope implements Scope {

    private final List<SwappedField> fields = new ArrayList<>();

    public TooltipScope() {
        try {
            final Class<?> handler = Class.forName("com.slprime.chromatictooltips.TooltipHandler");
            fields.add(new SwappedField(handler.getDeclaredField("lastMousePosition"), null));
            fields.add(new SwappedField(handler.getDeclaredField("renderLastTooltip"), null));

            for (final String name : new String[] { "tooltipCache", "showDelayTracker" }) {
                final Field holder = handler.getDeclaredField(name);
                holder.setAccessible(true);
                final Object owner = holder.get(null);
                for (final Field field : owner.getClass()
                    .getDeclaredFields()) fields.add(new SwappedField(field, owner));
            }
        } catch (final ReflectiveOperationException e) {
            fields.clear();
            Offscreen.LOG.warn("[Offscreen] unknown ChromaticTooltips version, the windows share one tooltip", e);
        }
    }

    @Override
    public void enter() {
        fields.forEach(SwappedField::swap);
    }

    @Override
    public void restore() {
        fields.forEach(SwappedField::swap);
    }

    private static final class SwappedField {

        private final Field field;
        private final @Nullable Object owner;
        private @Nullable Object otherValue;

        private SwappedField(final Field field, @Nullable final Object owner) {
            this.field = field;
            this.owner = owner;
            field.setAccessible(true);
            // the default value of the type, such as 0 or null
            otherValue = Array.get(Array.newInstance(field.getType(), 1), 0);
        }

        @SneakyThrows
        private void swap() {
            final Object live = field.get(owner);
            field.set(owner, otherValue);
            otherValue = live;
        }
    }
}
