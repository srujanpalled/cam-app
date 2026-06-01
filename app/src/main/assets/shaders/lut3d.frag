#version 300 es
// 3D LUT Color Correction Fragment Shader
// From spec Section 4: Color Science Equity — ML Kit & GPU 3D LUTs
// Dynamically loaded MST 3D LUT for skin tone calibration.
// Executes in under 0.5ms on Mali-G68 GPU.

precision highp float;

in vec2 v_TexCoord;
out vec4 fragColor;

uniform sampler2D u_CameraTexture;      // Camera preview frame
uniform highp sampler3D u_3DLutTexture;  // Dynamically loaded MST 3D LUT (33x33x33)
uniform float u_LutIntensity;           // 0.0 = bypass, 1.0 = full correction

void main() {
    vec4 rawColor = texture(u_CameraTexture, v_TexCoord);

    // Clamp to valid LUT coordinate range [0, 1]
    vec3 lutCoord = clamp(rawColor.rgb, 0.0, 1.0);

    // Sample the 3D LUT — trilinear interpolation is hardware-accelerated
    vec3 correctedColor = texture(u_3DLutTexture, lutCoord).rgb;

    // Blend between original and corrected based on intensity
    vec3 finalColor = mix(rawColor.rgb, correctedColor, u_LutIntensity);

    fragColor = vec4(finalColor, rawColor.a);
}
