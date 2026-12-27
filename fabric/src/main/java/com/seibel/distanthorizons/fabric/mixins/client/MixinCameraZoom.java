package com.seibel.distanthorizons.fabric.mixins.client;

import org.spongepowered.asm.mixin.Mixin;

#if MC_VER < MC_1_20_1
import net.minecraft.client.Minecraft;

/** only supported on MC 1.20.1 and newer */
@Mixin(Minecraft.class)
public class MixinCameraZoom { }

#else

import com.seibel.distanthorizons.common.wrappers.minecraft.ZoomKey;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

#if MC_VER > MC_1_21_11
@Mixin(Camera.class)
public class MixinCameraZoom
{
	@Inject(method = "calculateFov", at = @At("RETURN"), cancellable = true)
	private void applyZoom(float partialTicks, CallbackInfoReturnable<Float> callback)
	{ callback.setReturnValue(ZoomKey.applyToFov(callback.getReturnValue())); }
	
}
#else
@Mixin(GameRenderer.class)
public class MixinCameraZoom
{
	/** @param useFovSetting false for the player's hand */
	@Inject(method = "getFov", at = @At("RETURN"), cancellable = true)
	#if MC_VER >= MC_1_21_3
	private void applyZoom(Camera camera, float partialTicks, boolean useFovSetting, CallbackInfoReturnable<Float> callback)
	#else
	private void applyZoom(Camera camera, float partialTicks, boolean useFovSetting, CallbackInfoReturnable<Double> callback)
	#endif
	{
		if (useFovSetting)
		{
			callback.setReturnValue(#if MC_VER < MC_1_21_3 (double) #endif ZoomKey.applyToFov(callback.getReturnValue().floatValue()));
		}
	}
	
}
#endif

#endif
