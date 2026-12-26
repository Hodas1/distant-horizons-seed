package com.seibel.distanthorizons.fabric.mixins.client;

import org.spongepowered.asm.mixin.Mixin;

#if MC_VER < MC_26_3_0
import net.minecraft.client.Minecraft;

/** only supported on MC 26.3 and newer */
@Mixin(Minecraft.class)
public class MixinCameraZoom { }

#else

import com.seibel.distanthorizons.common.wrappers.minecraft.ZoomKey;
import net.minecraft.client.Camera;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Camera.class)
public class MixinCameraZoom
{
	@Inject(method = "calculateFov", at = @At("RETURN"), cancellable = true)
	private void applyZoom(float partialTicks, CallbackInfoReturnable<Float> callback)
	{ callback.setReturnValue(ZoomKey.applyToFov(callback.getReturnValue())); }
	
}

#endif
