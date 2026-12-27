package com.seibel.distanthorizons.fabric.mixins.server;

import org.spongepowered.asm.mixin.Mixin;

#if MC_VER < MC_26_3_0
import net.minecraft.server.MinecraftServer;

/** only needed for generating terrain from a seed */
@Mixin(MinecraftServer.class)
public class MixinJigsawPlacer { }

#else

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.seed.FastJigsawSpace;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.injection.At;

/** @see FastJigsawSpace */
@Mixin(targets = "net.minecraft.world.level.levelgen.structure.pools.JigsawPlacement$Placer")
public class MixinJigsawPlacer
{
	// not required, other mods may replace the same code 
	@WrapOperation(method = "tryPlacingChildren", require = 0, 
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/shapes/Shapes;joinIsNotEmpty(Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/BooleanOp;)Z"))
	private boolean checkUsedBoxes(VoxelShape freeSpace, VoxelShape box, BooleanOp operator, Operation<Boolean> original)
	{ return FastJigsawSpace.isUsed(freeSpace, box, operator) || original.call(freeSpace, box, operator); }
	
	@WrapOperation(method = "tryPlacingChildren", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/shapes/Shapes;joinUnoptimized(Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/BooleanOp;)Lnet/minecraft/world/phys/shapes/VoxelShape;"))
	private VoxelShape addUsedBox(VoxelShape freeSpace, VoxelShape box, BooleanOp operator, Operation<VoxelShape> original)
	{ return FastJigsawSpace.tryUseSpace(freeSpace, box, operator) ? freeSpace : original.call(freeSpace, box, operator); }
	
}

#endif
