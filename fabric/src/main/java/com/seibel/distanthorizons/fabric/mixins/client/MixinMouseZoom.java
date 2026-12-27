package com.seibel.distanthorizons.fabric.mixins.client;

import org.spongepowered.asm.mixin.Mixin;

#if MC_VER < MC_1_20_1
import net.minecraft.client.Minecraft;

/** only supported on MC 1.20.1 and newer */
@Mixin(Minecraft.class)
public class MixinMouseZoom { }

#else

import com.seibel.distanthorizons.common.wrappers.minecraft.ZoomKey;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** the camera would turn too quickly while zoomed in */
@Mixin(MouseHandler.class)
public class MixinMouseZoom
{
	@Shadow
	private double accumulatedDX;
	@Shadow
	private double accumulatedDY;
	
	@Inject(method = "turnPlayer", at = @At("HEAD"))
	private void slowDownWhileZoomed(#if MC_VER >= MC_1_20_6 double movementTime, #endif CallbackInfo callback)
	{
		double magnification = ZoomKey.getMagnification();
		// these are reset right after the player is turned
		this.accumulatedDX /= magnification;
		this.accumulatedDY /= magnification;
	}
	
}

#endif
