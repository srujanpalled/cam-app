#version 300 es
// Frequency Separation Beauty Mode Fragment Shader
// From spec Section 7: Dedicated Beauty Mode Retouching (Opt-In Only)
// Splits image into high-frequency (pores, eyelashes) and low-frequency (tone, color)
// bands. Bilateral smooth on low-freq only within face bbox, preserving natural texture.

precision highp float;

in vec2 v_TexCoord;
out vec4 fragColor;

uniform sampler2D u_CameraTexture;
uniform bool u_BeautyEnabled;
uniform float u_SmoothIntensity;    // 0.0–1.0 smoothing strength
uniform vec4 u_FaceBBox;            // Normalized face bounding box (x, y, w, h)
uniform vec2 u_TexelSize;           // 1.0/width, 1.0/height

const int BLUR_RADIUS = 5;

// Check if current texcoord is within the face bounding box
bool isInFaceRegion(vec2 coord) {
    return coord.x >= u_FaceBBox.x &&
           coord.x <= u_FaceBBox.x + u_FaceBBox.z &&
           coord.y >= u_FaceBBox.y &&
           coord.y <= u_FaceBBox.y + u_FaceBBox.w;
}

// Gaussian blur for low-frequency extraction
vec3 gaussianBlur(vec2 center) {
    vec3 sum = vec3(0.0);
    float totalWeight = 0.0;
    float sigma = float(BLUR_RADIUS) * 0.5;

    for (int x = -BLUR_RADIUS; x <= BLUR_RADIUS; x++) {
        for (int y = -BLUR_RADIUS; y <= BLUR_RADIUS; y++) {
            vec2 offset = vec2(float(x), float(y)) * u_TexelSize;
            vec3 sample_color = texture(u_CameraTexture, center + offset).rgb;

            // Spatial weight (Gaussian)
            float dist2 = float(x*x + y*y);
            float spatialWeight = exp(-dist2 / (2.0 * sigma * sigma));

            // Range weight (bilateral — preserves edges)
            vec3 centerColor = texture(u_CameraTexture, center).rgb;
            float colorDist = length(sample_color - centerColor);
            float rangeWeight = exp(-colorDist * colorDist / 0.1);

            float weight = spatialWeight * rangeWeight;
            sum += sample_color * weight;
            totalWeight += weight;
        }
    }

    return sum / max(totalWeight, 0.001);
}

void main() {
    vec4 original = texture(u_CameraTexture, v_TexCoord);

    if (u_BeautyEnabled && isInFaceRegion(v_TexCoord)) {
        // Step 1: Extract low-frequency layer (bilateral blur)
        vec3 lowFreq = gaussianBlur(v_TexCoord);

        // Step 2: Extract high-frequency layer (original - lowFreq)
        vec3 highFreq = original.rgb - lowFreq;

        // Step 3: Smooth the low-frequency layer (reduce blemishes)
        // The bilateral blur already smooths color transitions

        // Step 4: Recombine — smoothed low + preserved high = natural beauty
        vec3 result = lowFreq + highFreq * (1.0 - u_SmoothIntensity * 0.5);

        fragColor = vec4(mix(original.rgb, result, u_SmoothIntensity), original.a);
    } else {
        fragColor = original;
    }
}
