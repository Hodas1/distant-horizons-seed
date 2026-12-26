#version 330
// needed for "layout(location = 0)" required as as of MC 26.3
#extension GL_ARB_separate_shader_objects : require

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

layout (std140) uniform fragUniformBlock
{
    float uStartFadeBlockDistance;
    float uEndFadeBlockDistance;
    
    // inverted model view matrix and projection matrix
    mat4 uDhInvMvmProj;
    
    bool uDepthIsZeroToPositiveOne;

    // ends of the terrain in each direction, 4 per vector
    vec4 uTerrainEdge[16];
    bool uFadeTerrainEdge;
};

uniform sampler2D uMcColorTexture;
uniform sampler2D uDhDepthTexture;
uniform sampler2D uDhColorTexture;


/** 
 * this method is shared across several shaders,
 * if updated, make sure to update the other versions as well.
 */
vec3 calcViewPosition(float fragmentDepth, mat4 invMvmProj)
{
    // normalized device coordinates
    vec4 ndc = vec4(texCoord.xy, fragmentDepth, 1.0);
    if (uDepthIsZeroToPositiveOne)
    {
        // Z already in [0,1], don't remap
        ndc.xy = ndc.xy * 2.0 - 1.0;
    }
    else
    {
        // UV [0,1] -> NDC [-1,+1]
        ndc.xyz = ndc.xyz * 2.0 - 1.0;   
    }
    
    vec4 eyeCoord = invMvmProj * ndc;
    return eyeCoord.xyz / eyeCoord.w;
}



float getTerrainEdgeDistance(int direction)
{
    direction = direction & 63;
    return uTerrainEdge[direction >> 2][direction & 3];
}

/** 1 = visible, 0 = hidden by the sky */
float getTerrainEdgeVisibility(vec2 horizontalOffset)
{
    if (!uFadeTerrainEdge)
    {
        return 1.0;
    }

    // which two directions is this between?
    float direction = atan(horizontalOffset.y, horizontalOffset.x) / 6.28318531 * 64.0;
    int directionIndex = int(floor(direction));
    float edge = mix(
        getTerrainEdgeDistance(directionIndex), 
        getTerrainEdgeDistance(directionIndex + 1),
        direction - floor(direction));

    float fadeLength = clamp(edge * 0.35, 48.0, 1200.0);
    float fadeEnd = edge * 0.97;
    return 1.0 - smoothstep(fadeEnd - fadeLength, fadeEnd, length(horizontalOffset));
}

/**
 * Used to fade out vanilla chunks so the transition
 * between DH and vanilla is smoother.
 */
void main() 
{
    // includes both the vanilla chunks as well as DH
    vec4 combinedMcDhColor = texture(uMcColorTexture, texCoord);
    // just the DH render pass
    vec4 dhColor = texture(uDhColorTexture, texCoord);
    
    
    
    // ignore anything that DH hasn't drawn to
    if (dhColor.a == 0.0f)
    {
        // if not done vanilla clouds will render incorrectly at night
        dhColor = combinedMcDhColor;
    }
    
    
    float dhFragmentDepth = texture(uDhDepthTexture, texCoord).r;
    vec3 dhVertexWorldPos = calcViewPosition(dhFragmentDepth, uDhInvMvmProj);
    float dhFragmentDistance = length(dhVertexWorldPos.xzy);
    
    
    float startFade = uEndFadeBlockDistance;
    float endFade = uStartFadeBlockDistance;
    
    // Smoothly transition between combinedMcDhColor and uDhColorTexture
    // as the depth increases from the camera
    float fadeStep = smoothstep(startFade, endFade, dhFragmentDistance);
    fadeStep *= getTerrainEdgeVisibility(dhVertexWorldPos.xz);
    fragColor = mix(combinedMcDhColor, dhColor, fadeStep);
    fragColor.a = 1.0;
    
}

