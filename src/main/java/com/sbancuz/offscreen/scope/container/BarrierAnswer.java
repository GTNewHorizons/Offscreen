package com.sbancuz.offscreen.scope.container;

import net.minecraft.network.INetHandler;
import net.minecraft.network.Packet;
import net.minecraft.network.PacketBuffer;

/** {@link BarrierAnswer} has the place of an S3A in the packet queue of the main thread. */
public final class BarrierAnswer extends Packet {

    public final String barrierText;

    public BarrierAnswer(final String barrierText) {
        this.barrierText = barrierText;
    }

    @Override
    public void readPacketData(final PacketBuffer data) {}

    @Override
    public void writePacketData(final PacketBuffer data) {}

    @Override
    public void processPacket(final INetHandler handler) {}
}
