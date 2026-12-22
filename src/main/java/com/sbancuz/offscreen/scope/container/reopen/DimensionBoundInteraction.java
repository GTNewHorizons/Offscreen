package com.sbancuz.offscreen.scope.container.reopen;

import net.minecraft.client.entity.EntityClientPlayerMP;

/** An interaction in one dimension: in any other its target is gone. */
public abstract class DimensionBoundInteraction extends OpeningInteraction {

    private final int dimension;

    protected DimensionBoundInteraction(final EntityClientPlayerMP player) {
        this.dimension = player.dimension;
    }

    protected abstract boolean reachableInDimension();

    protected abstract boolean goneInDimension();

    @Override
    public final boolean canReplayNow() {
        return mc.thePlayer.dimension == dimension && reachableInDimension();
    }

    @Override
    public final boolean targetGoneForGood() {
        return mc.thePlayer.dimension != dimension || goneInDimension();
    }
}
