#version 300 es
// Zebra Stripes Highlight Clipping Warning Fragment Shader
// From spec Section 5: Live Zebra Stripes
// Overlays animated diagonal stripes on overexposed pixels (luminance > threshold).
// Prevents blown-out skies and overexposed water reflections.

precision highp float;

in vec2 v_TexCoord;
out vec4 fragColor;

uniform sampler2D u_CameraTexture;
uniform float u_ZebraThreshold;   // 0.95 = 95% white, 1.0 = pure white
uniform float u_Time;             // Animation time for stripe movement
uniform bool u_ZebraEnabled;      // Toggle on/off

const vec3 LUMA_WEIGHTS = vec3(0.2126, 0.7152, 0.0722); // BT.709 luminance
const float STRIPE_WIDTH = 8.0;
const float STRIPE_SPEED = 2.0;
const vec3 ZEBRA_COLOR = vec3(1.0, 0.0, 0.0); // Red warning stripes

void main() {
    vec4 color = texture(u_CameraTexture, v_TexCoord);

    if (u_ZebraEnabled) {
        float luminance = dot(color.rgb, LUMA_WEIGHTS);

        if (luminance > u_ZebraThreshold) {
            // Calculate animated diagonal stripe pattern
            vec2 fragCoord = v_TexCoord * vec2(1920.0, 1080.0); // Approximate resolution
            float stripe = mod(fragCoord.x + fragCoord.y + u_Time * STRIPE_SPEED * 100.0, STRIPE_WIDTH * 2.0);

            if (stripe < STRIPE_WIDTH) {
                // Overlay red zebra stripe with semi-transparency
                color.rgb = mix(color.rgb, ZEBRA_COLOR, 0.6);
            }
        }
    }

    fragColor = color;
}
