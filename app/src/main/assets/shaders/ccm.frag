#version 300 es
// Color Correction Matrix Fragment Shader
// From spec Section 10: Comprehensive Multi-Camera Color Matching
// 3x3 CCM aligns ultrawide sensor color space to primary sensor under D65 daylight.
// Uploaded as mat3 uniform, applied when switching to ultrawide lens.

precision highp float;

in vec2 v_TexCoord;
out vec4 fragColor;

uniform sampler2D u_CameraTexture;
uniform mat3 u_CCMatrix;       // 3x3 Color Correction Matrix
uniform bool u_CCMEnabled;     // Only active on ultrawide lens
uniform float u_CCMIntensity;  // Blend factor (0.0 = bypass, 1.0 = full correction)

void main() {
    vec4 color = texture(u_CameraTexture, v_TexCoord);

    if (u_CCMEnabled) {
        // Apply the color correction matrix
        vec3 corrected = u_CCMatrix * color.rgb;

        // Clamp to valid range
        corrected = clamp(corrected, 0.0, 1.0);

        // Blend with original
        color.rgb = mix(color.rgb, corrected, u_CCMIntensity);
    }

    fragColor = color;
}
