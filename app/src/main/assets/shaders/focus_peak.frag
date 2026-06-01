#version 300 es
// Real-Time Focus Peaking Fragment Shader
// From spec Section 5: Sobel-filters the luminance (Y) channel.
// Highlights in-focus edges with neon green overlay when gradient magnitude
// exceeds user-defined threshold.

precision highp float;

in vec2 v_TexCoord;
out vec4 fragColor;

uniform sampler2D u_CameraTexture;
uniform float u_PeakingThreshold;  // Edge gradient threshold (0.05–0.3)
uniform bool u_PeakingEnabled;     // Toggle on/off
uniform vec2 u_TexelSize;          // 1.0/width, 1.0/height

const vec3 LUMA_WEIGHTS = vec3(0.2126, 0.7152, 0.0722);
const vec3 PEAKING_COLOR = vec3(0.0, 1.0, 0.2); // Neon green

float getLuminance(vec2 coord) {
    return dot(texture(u_CameraTexture, coord).rgb, LUMA_WEIGHTS);
}

void main() {
    vec4 color = texture(u_CameraTexture, v_TexCoord);

    if (u_PeakingEnabled) {
        // Sobel filter kernel (3x3)
        // Sample 8 neighbors
        float tl = getLuminance(v_TexCoord + vec2(-u_TexelSize.x,  u_TexelSize.y));
        float t  = getLuminance(v_TexCoord + vec2(          0.0,  u_TexelSize.y));
        float tr = getLuminance(v_TexCoord + vec2( u_TexelSize.x,  u_TexelSize.y));
        float l  = getLuminance(v_TexCoord + vec2(-u_TexelSize.x,           0.0));
        float r  = getLuminance(v_TexCoord + vec2( u_TexelSize.x,           0.0));
        float bl = getLuminance(v_TexCoord + vec2(-u_TexelSize.x, -u_TexelSize.y));
        float b  = getLuminance(v_TexCoord + vec2(          0.0, -u_TexelSize.y));
        float br = getLuminance(v_TexCoord + vec2( u_TexelSize.x, -u_TexelSize.y));

        // Sobel horizontal and vertical gradients
        float gx = -tl - 2.0*l - bl + tr + 2.0*r + br;
        float gy = -tl - 2.0*t - tr + bl + 2.0*b + br;

        // Gradient magnitude
        float edgeMagnitude = sqrt(gx*gx + gy*gy);

        // Highlight edges above threshold
        if (edgeMagnitude > u_PeakingThreshold) {
            float intensity = clamp((edgeMagnitude - u_PeakingThreshold) * 5.0, 0.0, 1.0);
            color.rgb = mix(color.rgb, PEAKING_COLOR, intensity * 0.8);
        }
    }

    fragColor = color;
}
