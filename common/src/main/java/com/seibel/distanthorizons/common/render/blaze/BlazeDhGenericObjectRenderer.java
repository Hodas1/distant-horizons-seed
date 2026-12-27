/*
 *    This file is part of the Distant Horizons mod
 *    licensed under the GNU LGPL v3 License.
 *
 *    Copyright (C) 2020 James Seibel
 *
 *    This program is free software: you can redistribute it and/or modify
 *    it under the terms of the GNU Lesser General Public License as published by
 *    the Free Software Foundation, version 3.
 *
 *    This program is distributed in the hope that it will be useful,
 *    but WITHOUT ANY WARRANTY; without even the implied warranty of
 *    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *    GNU Lesser General Public License for more details.
 *
 *    You should have received a copy of the GNU Lesser General Public License
 *    along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.seibel.distanthorizons.common.render.blaze;

#if MC_VER <= MC_1_21_10
public class BlazeDhGenericObjectRenderer {}

#else

#if MC_VER <= MC_26_2_0
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
#else
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
#endif
import com.mojang.blaze3d.buffers.Std140Builder;

#if MC_VER <= MC_26_2_0
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.pipeline.RenderPipeline;
#elif MC_VER <= MC_26_3_0
import com.mojang.renderpearl.api.vertex.VertexFormat;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
#else
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.pipeline.RenderPipeline;
#endif

import com.seibel.distanthorizons.api.enums.config.EDhApiDepthDirection;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiCustomRenderRegister;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderableBoxGroup;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeGenericObjectRenderEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeGenericRenderCleanupEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeGenericRenderSetupEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.render.DhApiRenderableBox;
import com.seibel.distanthorizons.api.objects.render.DhApiRenderableBoxGroupShading;
import com.seibel.distanthorizons.common.render.blaze.objects.BlazeGenericObjectVertexContainer;
import com.seibel.distanthorizons.common.render.blaze.util.BlazeDhVertexFormatUtil;
import com.seibel.distanthorizons.common.render.blaze.util.BlazeUniformUtil;
import com.seibel.distanthorizons.common.render.blaze.wrappers.BlazeVertexFormatBuilder;
import com.seibel.distanthorizons.common.render.blaze.wrappers.RenderPassWrapper;
import com.seibel.distanthorizons.common.render.blaze.wrappers.RenderPipelineBuilderWrapper;
import com.seibel.distanthorizons.common.render.blaze.wrappers.texture.BlazeTextureViewWrapper;
import com.seibel.distanthorizons.common.wrappers.misc.LightMapWrapper;
import com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector;
import com.seibel.distanthorizons.core.logging.DhLogger;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import com.seibel.distanthorizons.core.render.RenderParam;
import com.seibel.distanthorizons.core.render.RenderThreadTaskHandler;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiGenericObjectVertexBufferContainer;
import com.seibel.distanthorizons.core.render.renderer.RenderableBoxGroup;
import com.seibel.distanthorizons.core.util.LodUtil;
import com.seibel.distanthorizons.core.util.math.DhMat4f;
import com.seibel.distanthorizons.core.util.math.DhVec3d;
import com.seibel.distanthorizons.core.wrapperInterfaces.minecraft.IMinecraftRenderWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.minecraft.IProfilerWrapper;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiGenericRenderer;
import com.seibel.distanthorizons.coreapi.DependencyInjection.ApiEventInjector;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collection;

/**
 * Handles rendering generic groups of {@link DhApiRenderableBox}.
 * 
 * @see IDhApiCustomRenderRegister
 * @see DhApiRenderableBox
 */
public class BlazeDhGenericObjectRenderer implements IDhApiGenericRenderer
{
	private static final DhLogger LOGGER = new DhLoggerBuilder().build();
	
	private static final IMinecraftRenderWrapper MC_RENDER = SingletonInjector.INSTANCE.get(IMinecraftRenderWrapper.class);
	
	public static final BlazeDhGenericObjectRenderer INSTANCE = new BlazeDhGenericObjectRenderer();
	
	
	private static final GpuDevice GPU_DEVICE = RenderSystem.getDevice();
	private static final CommandEncoder COMMAND_ENCODER = GPU_DEVICE.createCommandEncoder();
	
	private static final DhApiRenderableBoxGroupShading DEFAULT_SHADING = DhApiRenderableBoxGroupShading.getUnshaded();
	
	private static final DhApiBeforeGenericObjectRenderEvent.EventParam EVENT_PARAM = new DhApiBeforeGenericObjectRenderEvent.EventParam();
	
	
	
	
	// rendering setup
	private boolean init = false;
	
	private RenderPipeline pipeline;
	
	/** 
	 * The uniforms of all groups are stored in the same buffer. <br> 
	 * No graphics card needs a bigger alignment than this.
	 */
	private static final int UNIFORM_BYTE_STRIDE = 256;
	private ByteBuffer uniformCpuBuffer = null;
	private GpuBuffer uniformGpuBuffer = null;
	
	/** all groups that will be drawn by {@link #finishRendering} */
	private final ArrayList<BlazeGenericObjectVertexContainer> queuedContainers = new ArrayList<>();
	
	
	
	//=============//
	// constructor //
	//=============//
	//region
	
	private BlazeDhGenericObjectRenderer() { }
	
	@Override
	public void preRender(DhApiRenderParam renderEventParam)
	{
		if (this.init)
		{
			return;
		}
		this.init = true;
		
		this.createPipelines(renderEventParam);
	}
	private void createPipelines(DhApiRenderParam renderEventParam)
	{
		RenderPipelineBuilderWrapper pipelineBuilder = new RenderPipelineBuilderWrapper();
		{
			pipelineBuilder.withFaceCulling(true);
			pipelineBuilder.withDepthWrite(true);
			if (renderEventParam.renderDefinition.getDepthDirection() == EDhApiDepthDirection.FORWARD_Z)
			{
				pipelineBuilder.withDepthTest(RenderPipelineBuilderWrapper.EDhDepthTest.LESS);
			}
			else
			{
				pipelineBuilder.withDepthTest(RenderPipelineBuilderWrapper.EDhDepthTest.GREATER);
			}
			pipelineBuilder.withBlend(BlendFunction.TRANSLUCENT); // TRANSLUCENT = new BlendFunction(SourceFactor.SRC_ALPHA, DestFactor.ONE_MINUS_SRC_ALPHA, SourceFactor.ONE, DestFactor.ONE_MINUS_SRC_ALPHA);
			pipelineBuilder.withColorWrite(true);
			pipelineBuilder.withPolygonMode(RenderPipelineBuilderWrapper.EDhPolygonMode.FILL);
			pipelineBuilder.withName("generic_objects");
			
			pipelineBuilder.withVertexShader("generic/blaze/vert");
			pipelineBuilder.withFragmentShader("generic/blaze/frag");
			
			pipelineBuilder.withSampler("uLightMap");
			
			pipelineBuilder.withUniformBuffer("vertUniformBlock");
			
			VertexFormat vertexFormat = new BlazeVertexFormatBuilder()
				.add("vPosition", BlazeDhVertexFormatUtil.FLOAT_XYZ_POS)
				.add("aColor", BlazeDhVertexFormatUtil.RGBA_UBYTE_COLOR)
				.add("aMaterial", BlazeDhVertexFormatUtil.IRIS_MATERIAL)
				
				.add("paddingOne", BlazeDhVertexFormatUtil.BYTE_PAD)
				.add("paddingTwo", BlazeDhVertexFormatUtil.BYTE_PAD)
				.add("paddingThree", BlazeDhVertexFormatUtil.BYTE_PAD)
				.build();
			pipelineBuilder.withVertexFormat(vertexFormat);
			pipelineBuilder.withVertexMode(RenderPipelineBuilderWrapper.EDhVertexMode.TRIANGLES);
		}
		this.pipeline = pipelineBuilder.build();
	}
	
	//endregion
	
	
	
	//===========//
	// rendering //
	//===========//
	//region
	
	@Override
	public void render(DhApiRenderParam apiRenderEventParam, IDhApiRenderableBoxGroup boxGroup)
	{
		RenderParam renderEventParam = (RenderParam)apiRenderEventParam;
		
		DhApiRenderableBoxGroupShading shading = boxGroup.getShading();
		if (shading == null)
		{
			shading = DEFAULT_SHADING;
		}
		
		
		
		// uniforms //
		{
			// create data //
			
			DhMat4f projectionMvmMatrix = new DhMat4f(renderEventParam.dhProjectionMatrix);
			projectionMvmMatrix.multiply(renderEventParam.dhModelViewMatrix);
			
			DhVec3d camPos = MC_RENDER.getCameraExactPosition();
			
			
			// queue data //
			
			// everything is uploaded together in finishRendering()
			this.createUniformBuilder(this.queuedContainers.size())
				.putIVec3(
					LodUtil.getChunkPosFromDouble(boxGroup.getOriginBlockPos().x),
					LodUtil.getChunkPosFromDouble(boxGroup.getOriginBlockPos().y),
					LodUtil.getChunkPosFromDouble(boxGroup.getOriginBlockPos().z)
				) // uOffsetChunk
				.putVec3(
					LodUtil.getSubChunkPosFromDouble(boxGroup.getOriginBlockPos().x),
					LodUtil.getSubChunkPosFromDouble(boxGroup.getOriginBlockPos().y),
					LodUtil.getSubChunkPosFromDouble(boxGroup.getOriginBlockPos().z)
				) // uOffsetSubChunk
				.putIVec3(
					LodUtil.getChunkPosFromDouble(camPos.x),
					LodUtil.getChunkPosFromDouble(camPos.y),
					LodUtil.getChunkPosFromDouble(camPos.z)
				) // uCameraPosChunk
				.putVec3(
					LodUtil.getSubChunkPosFromDouble(camPos.x),
					LodUtil.getSubChunkPosFromDouble(camPos.y),
					LodUtil.getSubChunkPosFromDouble(camPos.z)
				) // uCameraPosSubChunk
				
				.putMat4f(DhMat4f.createJomlMatrix(projectionMvmMatrix)) // uProjectionMvm
				.putInt(boxGroup.getSkyLight()) // uSkyLight
				.putInt(RenderableBoxGroup.getShaderBlockLight(boxGroup, apiRenderEventParam.renderDefinition)) // uBlockLight
				
				.putFloat(shading.north)
				.putFloat(shading.south)
				.putFloat(shading.east)
				.putFloat(shading.west)
				.putFloat(shading.top)
				.putFloat(shading.bottom)
			;
		}
		
		this.queuedContainers.add((BlazeGenericObjectVertexContainer) boxGroup.getRenderVertexBufferContainer());
	}
	private Std140Builder createUniformBuilder(int index)
	{
		int offset = index * UNIFORM_BYTE_STRIDE;
		if (this.uniformCpuBuffer == null || this.uniformCpuBuffer.capacity() < offset + UNIFORM_BYTE_STRIDE)
		{
			ByteBuffer oldBuffer = this.uniformCpuBuffer;
			this.uniformCpuBuffer = ByteBuffer.allocateDirect(Math.max(offset * 2, 64 * UNIFORM_BYTE_STRIDE)).order(ByteOrder.nativeOrder());
			if (oldBuffer != null)
			{
				oldBuffer.clear();
				this.uniformCpuBuffer.put(oldBuffer);
			}
		}
		
		return Std140Builder.intoBuffer(this.uniformCpuBuffer.slice(offset, UNIFORM_BYTE_STRIDE).order(ByteOrder.nativeOrder()));
	}
	
	/** draws all groups in a single render pass, starting one is expensive */
	@Override
	public void finishRendering(DhApiRenderParam apiRenderEventParam)
	{
		int groupCount = this.queuedContainers.size();
		if (groupCount == 0)
		{
			return;
		}
		
		// uniforms //
		{
			int byteCount = groupCount * UNIFORM_BYTE_STRIDE;
			this.uniformGpuBuffer = BlazeUniformUtil.createBuffer("vertUniformBlock", this.uniformCpuBuffer.capacity(), this.uniformGpuBuffer);
			this.uniformCpuBuffer.clear();
			this.uniformCpuBuffer.limit(byteCount);
			COMMAND_ENCODER.writeToBuffer(new GpuBufferSlice(this.uniformGpuBuffer, 0, byteCount), this.uniformCpuBuffer);
			this.uniformCpuBuffer.clear();
		}
		
		
		// rendering //
		try (RenderPassWrapper renderPassWrapper = new RenderPassWrapper(
			this::getRenderPassName,
			BlazeDhMetaRenderer.INSTANCE.dhColorTextureWrapper,
			BlazeDhMetaRenderer.INSTANCE.dhDepthTextureWrapper))
		{
			LightMapWrapper lightMapWrapper = (LightMapWrapper) ((RenderParam) apiRenderEventParam).lightmap;
			BlazeTextureViewWrapper lightmapTextureViewWrapper = lightMapWrapper.getTextureViewWrapper();
			renderPassWrapper.bindTexture("uLightMap", lightmapTextureViewWrapper);
			
			// set pipeline
			renderPassWrapper.setPipeline(this.pipeline);
			
			
			for (int i = 0; i < groupCount; i++)
			{
				BlazeGenericObjectVertexContainer vertexContainer = this.queuedContainers.get(i);
				if (vertexContainer.uploadedBoxCount <= 0)
				{
					continue;
				}
				
				renderPassWrapper.setUniform("vertUniformBlock", new GpuBufferSlice(this.uniformGpuBuffer, (long) i * UNIFORM_BYTE_STRIDE, UNIFORM_BYTE_STRIDE));
				renderPassWrapper.setIndexBuffer(vertexContainer.indexGpuBuffer);
				renderPassWrapper.setVertexBuffer(vertexContainer.vboGpuBuffer);
				
				// 36 = 6 faces * 6 verticies per face
				renderPassWrapper.drawIndexed(vertexContainer.uploadedBoxCount * 36);
			}
		}
		this.queuedContainers.clear();
	}
	private String getRenderPassName() { return "distantHorizons:GenericObjectRenderer"; }
	
	@Override 
	public void postRender(DhApiRenderParam renderEventParam)
	{
		
	}
	
	//endregion
	
	
	
	//================//
	// base overrides //
	//================//
	//region
	
	@Override
	public void close()
	{
		// close is called outside the render thread and buffer closing must be done on the render thread
		RenderThreadTaskHandler.INSTANCE.queueRunningOnRenderThread("Generic Obj Cleanup", () ->
		{
			if (this.uniformGpuBuffer != null)
			{
				this.uniformGpuBuffer.close();
				this.uniformGpuBuffer = null;
			}
		});
	}
	
	//endregion
	
	
	
}
#endif