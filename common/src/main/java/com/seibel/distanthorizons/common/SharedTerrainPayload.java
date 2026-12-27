package com.seibel.distanthorizons.common;

#if MC_VER >= MC_1_20_6

import com.seibel.distanthorizons.core.multiplayer.shared.SharedTerrainProtocol;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.jetbrains.annotations.NotNull;

#if MC_VER <= MC_1_21_10
import net.minecraft.resources.ResourceLocation;
#else
import net.minecraft.resources.Identifier;
#endif

/** 
 * The content is only read by {@link com.seibel.distanthorizons.core.multiplayer.shared.SharedTerrainClient}
 * and the server's plugin.
 */
public record SharedTerrainPayload(byte[] message) implements CustomPacketPayload
{
	public static final Type<SharedTerrainPayload> TYPE = new Type<>(
		#if MC_VER <= MC_1_20_6
		new ResourceLocation(SharedTerrainProtocol.CHANNEL_NAMESPACE, SharedTerrainProtocol.CHANNEL_PATH)
		#elif MC_VER <= MC_1_21_10
		ResourceLocation.fromNamespaceAndPath(SharedTerrainProtocol.CHANNEL_NAMESPACE, SharedTerrainProtocol.CHANNEL_PATH)
		#else
		Identifier.fromNamespaceAndPath(SharedTerrainProtocol.CHANNEL_NAMESPACE, SharedTerrainProtocol.CHANNEL_PATH)
		#endif
	);
	
	@NotNull
	@Override
	public Type<? extends CustomPacketPayload> type() { return TYPE; }
	
	
	public static class Codec implements StreamCodec<FriendlyByteBuf, SharedTerrainPayload>
	{
		@NotNull
		@Override
		public SharedTerrainPayload decode(@NotNull FriendlyByteBuf in)
		{
			byte[] message = new byte[in.readableBytes()];
			in.readBytes(message);
			return new SharedTerrainPayload(message);
		}
		
		@Override
		public void encode(@NotNull FriendlyByteBuf out, SharedTerrainPayload payload)
		{ out.writeBytes(payload.message()); }
		
	}
	
}

#endif
