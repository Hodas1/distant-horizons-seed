package com.seibel.distanthorizons.common.render.blaze.wrappers;

#if MC_VER <= MC_1_21_10
public class RenderPassWrapper {}
#else

import com.seibel.distanthorizons.common.render.blaze.util.BlazeDhVertexFormatUtil;
import com.seibel.distanthorizons.common.render.blaze.wrappers.texture.IDhBlazeTexture;
import com.seibel.distanthorizons.common.render.blaze.wrappers.uniform.BlazeUniformBufferWrapper;
import com.seibel.distanthorizons.core.dataObjects.render.bufferBuilding.SharedTerrainBuffer;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;

import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
#if MC_VER > MC_26_2_0
import org.lwjgl.PointerBuffer;
#endif

import java.nio.IntBuffer;
import java.util.function.Supplier;

#if MC_VER <= MC_26_2_0
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
#elif MC_VER <= MC_26_3_0
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
#else
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import net.minecraft.client.renderer.RenderPassLayouts;
import com.mojang.renderpearl.api.GpuFormat;
#endif

#if MC_VER <= MC_26_2_0
import com.mojang.blaze3d.pipeline.RenderPipeline;
#elif MC_VER <= MC_26_3_0
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
#else
import com.mojang.blaze3d.pipeline.RenderPipeline;
#endif

#if MC_VER <= MC_26_1_2
#elif MC_VER <= MC_26_2_0
import com.mojang.blaze3d.IndexType;
#else
#endif

public class RenderPassWrapper implements AutoCloseable
{
	public static final DhLogger LOGGER = new DhLoggerBuilder().build();
	
	private static final GpuDevice GPU_DEVICE = RenderSystem.getDevice();
	private static final CommandEncoder COMMAND_ENCODER = GPU_DEVICE.createCommandEncoder();
	
	
	#if MC_VER > MC_26_2_0
	/** always 0 */
	private static PointerBuffer firstIndexOffsets = null;
	#endif
	
	private final RenderPass renderPass;
	/** 
	 * False if this wraps a render pass owned by someone else (IE MC). 
	 * We only close render passes we own
	 */
	private final boolean ownsRenderPass;
	
	
	
	//=============//
	// constructor //
	//=============//
	//region

	/**
	 * Wraps a render pass that's already open (IE one of MC's). <br>
	 * Closing this wrapper won't close the wrapped render pass.
	 */
	public RenderPassWrapper(final RenderPass existingRenderPass)
	{
		this.renderPass = existingRenderPass;
		this.ownsRenderPass = false;
	}

	public RenderPassWrapper(
		final Supplier<String> nameGetterFunc, 
		final IDhBlazeTexture colorTexture, 
		final IDhBlazeTexture depthTexture)
	{
		this.ownsRenderPass = true;

		#if MC_VER <= MC_26_1_2
		this.renderPass = COMMAND_ENCODER.createRenderPass(
			nameGetterFunc,
			colorTexture.getTextureView(),
			/*optionalClearColorAsInt*/ OptionalInt.empty(),
			depthTexture.getTextureView(),
			/*optionalDepthValueAsDouble*/ OptionalDouble.empty());
		#elif MC_VER <= MC_26_3_0
		this.renderPass = COMMAND_ENCODER.createRenderPass(
			nameGetterFunc,
			colorTexture.getTextureView(),
			/*clearColor*/ Optional.empty(),
			depthTexture.getTextureView(),
			/*clearDepth*/ OptionalDouble.empty());
		#else
		
		this.renderPass = COMMAND_ENCODER.createRenderPass(
			nameGetterFunc,
			// should match what's used in BlazeTextureWrapper
			// and what's used by MC's own render pass (in order for BlazeDhMcCompositeRenderer to work properly)
			RenderPassLayout.simple("Color + Depth", GpuFormat.RGBA8_UNORM, new GpuFormat[]{GpuFormat.D32_FLOAT}),
			colorTexture.getTextureView(), 
			/*clearColor*/ Optional.empty(), 
			depthTexture.getTextureView(), 
			/*clearDepth*/ OptionalDouble.empty());
		#endif
	}
	
	//endregion
	
	
	
	//=======//
	// setup //
	//=======//
	//region
	
	public void bindTexture(
		final String name, 
		final IDhBlazeTexture textureView) 
	{
		#if MC_VER <= MC_26_2_0
		this.renderPass.bindTexture(
			name,
			textureView.getTextureView(),
			textureView.getTextureSampler());
		#else
		this.renderPass.setUniform(
			name,
			textureView.getTextureView(),
			textureView.getTextureSampler());
		#endif
	}
	
	public void setVertexBuffer(GpuBuffer buffer)
	{
		#if MC_VER <= MC_26_1_2
		this.renderPass.setVertexBuffer(/*slot*/0, buffer);
		#else
		this.renderPass.setVertexBuffer(/*slot*/0, buffer.slice());
		#endif
	}
	
	public void setIndexBuffer(GpuBuffer buffer)
	{
		#if MC_VER <= MC_26_1_2
		this.renderPass.setIndexBuffer(buffer, VertexFormat.IndexType.INT);
		#else
		this.renderPass.setIndexBuffer(buffer, IndexType.INT);
		#endif
	}
	
	public void setUniform(String uniformName, BlazeUniformBufferWrapper uniformBuffer) { this.renderPass.setUniform(uniformName, uniformBuffer.getGpuBuffer()); }
	public void setUniform(String uniformName, GpuBufferSlice uniformSlice) { this.renderPass.setUniform(uniformName, uniformSlice); }
	public void setTexelBuffer(String name, GpuBuffer buffer) { this.renderPass.setUniform(name, buffer); }

	public RenderPass getRenderPass() { return this.renderPass; }
	
	public void setPipeline(RenderPipeline pipeline) 
	{
		#if MC_VER <= MC_26_2_0
		this.renderPass.setPipeline(pipeline);
		#elif MC_VER <= MC_26_3_0
		CompiledRenderPipeline compiledPipeline = RenderSystem.getCompiledPipeline(pipeline);
		this.renderPass.setPipeline(compiledPipeline);
		#else
		CompiledRenderPipeline compiledPipeline = RenderSystem.getCompiledPipeline(pipeline, this.renderPass.activeSubpass());
		this.renderPass.setPipeline(compiledPipeline);
		#endif
	}
	
	//endregion
	
	
	
	//===========//
	// rendering //
	//===========//
	//region
	
	public void draw(int vertexCount)
	{
		#if MC_VER <= MC_26_1_2
		this.renderPass.draw(0, vertexCount);
		#else
		this.renderPass.draw(vertexCount, /*instanceCount*/1, /*firstVertex*/0, /*firstInstance*/0);
		#endif
	}
	
	/** Draws everything that was added to the buffer, the buffer has to be bound before calling this */
	public void drawAll(SharedTerrainBuffer sharedBuffer)
	{
		int drawCount = sharedBuffer.getDrawCount();
		IntBuffer indexCounts = sharedBuffer.getIndexCounts();
		IntBuffer vertexOffsets = sharedBuffer.getVertexOffsets();
		
		#if MC_VER > MC_26_2_0
		if (GPU_DEVICE.getDeviceInfo().features().multiDrawDirectSeparate())
		{
			if (firstIndexOffsets == null || firstIndexOffsets.capacity() < drawCount)
			{
				firstIndexOffsets = PointerBuffer.allocateDirect(indexCounts.capacity());
			}
			firstIndexOffsets.clear();
			firstIndexOffsets.limit(drawCount);
			
			IntBuffer drawnIndexCounts = indexCounts.duplicate();
			drawnIndexCounts.flip();
			IntBuffer drawnVertexOffsets = vertexOffsets.duplicate();
			drawnVertexOffsets.flip();
			this.renderPass.multiDrawIndexed(firstIndexOffsets, drawnIndexCounts, drawnVertexOffsets, drawCount);
			return;
		}
		#endif
		
		for (int i = 0; i < drawCount; i++)
		{
			this.drawIndexed(vertexOffsets.get(i), 0, indexCounts.get(i));
		}
	}
	
	public void drawIndexed(int indexCount) { this.drawIndexed(0, 0, indexCount); }
	public void drawIndexed(int vertexOffset, int firstIndex, int indexCount)
	{ 
		#if MC_VER <= MC_26_1_2
		this.renderPass.drawIndexed(
			vertexOffset,
			firstIndex,
			indexCount,
			/*instanceCount*/1);
		#else
		this.renderPass.drawIndexed(
			indexCount,
			/*instanceCount*/1,
			firstIndex,
			vertexOffset,
			/*firstInstance*/0);
		#endif
		
	}
	
	//endregion
	
	
	
	//================//
	// base overrides //
	//================//
	//region
	
	@Override 
	public void close()
	{
		if (this.ownsRenderPass)
		{
			this.renderPass.close();
		}
	}
	
	//endregion
	
	
	
}
#endif