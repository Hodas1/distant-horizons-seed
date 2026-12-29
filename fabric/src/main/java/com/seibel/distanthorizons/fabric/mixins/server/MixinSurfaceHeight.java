package com.seibel.distanthorizons.fabric.mixins.server;

import org.spongepowered.asm.mixin.Mixin;

#if !(MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || (MC_VER >= MC_26_2_0 && MC_VER <= MC_26_3_0))
import net.minecraft.server.MinecraftServer;

/** only needed for generating terrain from a seed, newer versions always use the real height of the world */
@Mixin(MinecraftServer.class)
public class MixinSurfaceHeight { }

#else

import com.seibel.distanthorizons.common.wrappers.worldGeneration.seed.SurfaceChunk;
import net.minecraft.world.level.LevelHeightAccessor;
#if MC_VER >= MC_26_3_0
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
#else
import net.minecraft.world.level.levelgen.NoiseChunk;
import org.spongepowered.asm.mixin.injection.ModifyArg;
#endif
import org.spongepowered.asm.mixin.injection.At;

/** @see SurfaceChunk */
#if MC_VER >= MC_26_3_0
@Mixin(WorldGenerationContext.class)
#else
@Mixin(NoiseChunk.class)
#endif
public class MixinSurfaceHeight
{
	#if MC_VER >= MC_26_3_0
	/** the position of caves and bedrock depends on the real height of the world */
	@ModifyVariable(method = "<init>(Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/world/level/LevelHeightAccessor;)V", at = @At("HEAD"), argsOnly = true)
	private static LevelHeightAccessor useFullHeight(LevelHeightAccessor height)
	{ return (height instanceof SurfaceChunk.VisibleHeight) ? ((SurfaceChunk.VisibleHeight) height).fullHeight : height; }
	#else
	/** Minecraft fills the blocks between these heights, but would still calculate the whole chunk */
	@ModifyArg(method = "forChunk", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/NoiseSettings;clampToHeightAccessor(Lnet/minecraft/world/level/LevelHeightAccessor;)Lnet/minecraft/world/level/levelgen/NoiseSettings;"))
	private static LevelHeightAccessor useVisibleHeight(LevelHeightAccessor chunk)
	{ return (chunk instanceof SurfaceChunk) ? ((SurfaceChunk) chunk).getHeightAccessorForGeneration() : chunk; }
	#endif
	
}

#endif
