package com.modmusic.network;

import com.modmusic.ModMusic;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;

/**
 * Пачка Opus-кадров музыки (по 20 мс) от клиента к серверу.
 */
public record MusicAudioPayload(boolean echo, List<byte[]> frames) implements CustomPacketPayload {
    public static final int MAX_FRAMES = 10;
    public static final int MAX_FRAME_BYTES = 1500;

    public static final Type<MusicAudioPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(ModMusic.MODID, "audio"));

    public static final StreamCodec<RegistryFriendlyByteBuf, MusicAudioPayload> CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeBoolean(p.echo);
                buf.writeVarInt(p.frames.size());
                for (byte[] f : p.frames) buf.writeByteArray(f);
            },
            buf -> {
                boolean echo = buf.readBoolean();
                int n = buf.readVarInt();
                if (n < 0 || n > MAX_FRAMES) throw new DecoderException("Too many frames: " + n);
                List<byte[]> frames = new ArrayList<>(n);
                for (int i = 0; i < n; i++) frames.add(buf.readByteArray(MAX_FRAME_BYTES));
                return new MusicAudioPayload(echo, frames);
            });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
