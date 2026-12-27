package com.seibel.distanthorizons.fabric.mixins.server;

import org.spongepowered.asm.mixin.Mixin;

#if !(MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || (MC_VER == MC_1_21_1 || MC_VER == MC_1_21_11 || MC_VER >= MC_26_2_0))
import net.minecraft.server.MinecraftServer;

/** only needed for generating terrain from a seed */
@Mixin(MinecraftServer.class)
public class MixinStructureTemplatePalette { }

#else

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 
 * The same structure can be created by one DH world gen thread and placed by another,
 * both use this cache, which normally isn't thread safe.
 */
@Mixin(StructureTemplate.Palette.class)
public class MixinStructureTemplatePalette
{
	@Shadow
	@Final
	@Mutable
	private Map<Block, List<StructureTemplate.StructureBlockInfo>> cache;
	
	@Inject(method = "<init>", at = @At("TAIL"))
	private void useThreadSafeCache(CallbackInfo callback) { this.cache = new ConcurrentHashMap<>(); }
	
}

#endif
