package com.seibel.distanthorizons.fabric.mixins.server;

import org.spongepowered.asm.mixin.Mixin;

#if !(MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || (MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || MC_VER >= MC_26_2_0))
import net.minecraft.server.MinecraftServer;

/** only needed for generating terrain from a seed */
@Mixin(MinecraftServer.class)
public class MixinJigsawPlacer { }

#else

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.seibel.distanthorizons.common.wrappers.worldGeneration.seed.FastJigsawSpace;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** @see FastJigsawSpace */
@Mixin(targets = "net.minecraft.world.level.levelgen.structure.pools.JigsawPlacement$Placer")
public class MixinJigsawPlacer
{
	@Shadow
	@Final
	private ChunkGenerator chunkGenerator;
	
	/** null if Minecraft's own methods should be used */
	@Unique
	@Nullable
	private FastJigsawSpace distantHorizons$fastSpace;
	
	
	
	@Inject(method = "<init>", at = @At("TAIL"))
	private void createFastSpace(CallbackInfo callback) { this.distantHorizons$fastSpace = FastJigsawSpace.createFor(this.chunkGenerator); }
	
	// not required, other mods may replace the same code 
	@WrapOperation(method = "tryPlacingChildren", require = 0, 
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/shapes/Shapes;joinIsNotEmpty(Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/BooleanOp;)Z"))
	private boolean checkUsedBoxes(VoxelShape freeSpace, VoxelShape box, BooleanOp operator, Operation<Boolean> original)
	{ return (this.distantHorizons$fastSpace != null && this.distantHorizons$fastSpace.isUsed(freeSpace, box, operator)) || original.call(freeSpace, box, operator); }
	
	@WrapOperation(method = "tryPlacingChildren", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/shapes/Shapes;joinUnoptimized(Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/BooleanOp;)Lnet/minecraft/world/phys/shapes/VoxelShape;"))
	private VoxelShape addUsedBox(VoxelShape freeSpace, VoxelShape box, BooleanOp operator, Operation<VoxelShape> original)
	{ return (this.distantHorizons$fastSpace != null && this.distantHorizons$fastSpace.tryUseSpace(freeSpace, box, operator)) ? freeSpace : original.call(freeSpace, box, operator); }
	
}

#endif
