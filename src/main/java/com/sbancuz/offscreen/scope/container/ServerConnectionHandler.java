package com.sbancuz.offscreen.scope.container;

import java.util.ArrayDeque;
import java.util.Queue;

import net.minecraft.network.play.client.C14PacketTabComplete;
import net.minecraft.network.play.server.S01PacketJoinGame;
import net.minecraft.network.play.server.S3APacketTabComplete;

import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;

/**
 * Another client mod can drop a packet between the connection and the game. {@link ServerConnectionHandler} is closer
 * to the connection than the handlers of other mods, and replaces the answer to a barrier with a {@link BarrierAnswer}.
 */
public final class ServerConnectionHandler extends ChannelDuplexHandler {

    public static final String NAME = "offscreen:server_connection";

    /** S3As arrive in the send order of the C14s, and don't have the text of the C14. */
    private final Queue<String> unansweredTexts = new ArrayDeque<>();

    @Override
    public void write(final ChannelHandlerContext context, final Object message, final ChannelPromise promise)
        throws Exception {
        if (message instanceof C14PacketTabComplete c) unansweredTexts.add(c.func_149419_c());
        super.write(context, message, promise);
    }

    @Override
    public void channelRead(final ChannelHandlerContext context, final Object message) throws Exception {
        // a proxy can change the server on one connection, and C14s to the former server don't get an S3A
        if (message instanceof S01PacketJoinGame) unansweredTexts.clear();

        Object passed = message;
        if (message instanceof S3APacketTabComplete) {
            final String text = unansweredTexts.poll();
            if (text != null && text.startsWith(ServerCheckpoints.BARRIER_PREFIX)) passed = new BarrierAnswer(text);
        }
        super.channelRead(context, passed);
    }
}
