package com.seibel.distanthorizons.fabric;

import com.seibel.distanthorizons.core.wrapperInterfaces.misc.ISharedTerrainPacketSender;

#if MC_VER >= MC_1_20_6
import com.seibel.distanthorizons.common.SharedTerrainPayload;
import com.seibel.distanthorizons.core.api.internal.ClientApi;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
#endif

public class FabricSharedTerrainPacketSender implements ISharedTerrainPacketSender
{
	#if MC_VER < MC_1_20_6
	
	// not supported
	@Override
	public boolean canSendToServer() { return false; }
	@Override
	public void sendToServer(byte[] message) { }
	
	#else
	
	/** has to be called once when the client starts */
	public static void register()
	{
		#if MC_VER <= MC_1_21_11
		PayloadTypeRegistry.playC2S().register(SharedTerrainPayload.TYPE, new SharedTerrainPayload.Codec());
		PayloadTypeRegistry.playS2C().register(SharedTerrainPayload.TYPE, new SharedTerrainPayload.Codec());
		#else
		PayloadTypeRegistry.serverboundPlay().register(SharedTerrainPayload.TYPE, new SharedTerrainPayload.Codec());
		PayloadTypeRegistry.clientboundPlay().register(SharedTerrainPayload.TYPE, new SharedTerrainPayload.Codec());
		#endif
		ClientPlayNetworking.registerGlobalReceiver(SharedTerrainPayload.TYPE, (payload, context) -> ClientApi.INSTANCE.sharedTerrainMessageReceived(payload.message()));
	}
	
	@Override
	public boolean canSendToServer()
	{
		return Minecraft.getInstance().getConnection() != null
			&& ClientPlayNetworking.canSend(SharedTerrainPayload.TYPE);
	}
	@Override
	public void sendToServer(byte[] message) { ClientPlayNetworking.send(new SharedTerrainPayload(message)); }
	
	#endif
	
}
