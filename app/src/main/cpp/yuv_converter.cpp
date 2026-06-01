#include "yuv_converter.h"
#include <android/log.h>
#include <arm_neon.h>
#include <chrono>

#define LOG_TAG "ProCam-YuvConverter"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace procam {

YuvConverter::YuvConverter(int width, int height) : width_(width), height_(height) {
    LOGI("YuvConverter initialized: %dx%d", width, height);
}

/**
 * ARM NEON-vectorized YUV NV21/NV12 to RGBA conversion.
 * BT.601 coefficients matching spec Section 3:
 *   R = 1.164*(Y-16) + 1.596*(V-128)
 *   G = 1.164*(Y-16) - 0.391*(U-128) - 0.813*(V-128)
 *   B = 1.164*(Y-16) + 2.018*(U-128)
 *
 * Processes 8 pixels per NEON iteration using 128-bit vector width.
 */
void YuvConverter::convert(
    const uint8_t* yPlane, const uint8_t* uvPlane,
    int yRowStride, int uvRowStride, int uvPixelStride,
    uint32_t* rgbaOutput) {

    auto start = std::chrono::high_resolution_clock::now();

    // Fixed-point coefficients (shifted left by 10 bits for precision)
    const int16_t Y_FACTOR  = 1192;  // 1.164 * 1024
    const int16_t V_R_COEFF = 1634;  // 1.596 * 1024
    const int16_t U_G_COEFF = -400;  // -0.391 * 1024
    const int16_t V_G_COEFF = -833;  // -0.813 * 1024
    const int16_t U_B_COEFF = 2066;  // 2.018 * 1024

    for (int row = 0; row < height_; row++) {
        const uint8_t* yRow = yPlane + row * yRowStride;
        const uint8_t* uvRow = uvPlane + (row / 2) * uvRowStride;
        uint32_t* rgbaRow = rgbaOutput + row * width_;

        int col = 0;

        // NEON vectorized path: process 8 pixels at a time
        for (; col + 7 < width_; col += 8) {
            // Load 8 Y values
            uint8x8_t y_vec = vld1_u8(yRow + col);

            // Load 4 UV pairs (each UV pair shared by 2 horizontal pixels)
            uint8_t u_vals[4], v_vals[4];
            for (int i = 0; i < 4; i++) {
                int uvIdx = (col / 2 + i) * uvPixelStride;
                u_vals[i] = uvRow[uvIdx];
                v_vals[i] = uvRow[uvIdx + 1];
            }

            // Expand UV to match Y width (duplicate each UV for 2 pixels)
            uint8x8_t u_vec = {u_vals[0], u_vals[0], u_vals[1], u_vals[1],
                               u_vals[2], u_vals[2], u_vals[3], u_vals[3]};
            uint8x8_t v_vec = {v_vals[0], v_vals[0], v_vals[1], v_vals[1],
                               v_vals[2], v_vals[2], v_vals[3], v_vals[3]};

            // Convert to signed 16-bit and subtract offsets
            int16x8_t y16 = vreinterpretq_s16_u16(vsubl_u8(y_vec, vdup_n_u8(16)));
            int16x8_t u16 = vreinterpretq_s16_u16(vsubl_u8(u_vec, vdup_n_u8(128)));
            int16x8_t v16 = vreinterpretq_s16_u16(vsubl_u8(v_vec, vdup_n_u8(128)));

            // Y * 1.164
            int16x8_t y_scaled = vmulq_n_s16(y16, Y_FACTOR >> 2);

            // R = Y*1.164 + V*1.596
            int16x8_t r16 = vaddq_s16(y_scaled, vmulq_n_s16(v16, V_R_COEFF >> 2));
            // G = Y*1.164 - U*0.391 - V*0.813
            int16x8_t g16 = vaddq_s16(vaddq_s16(y_scaled, vmulq_n_s16(u16, U_G_COEFF >> 2)),
                                       vmulq_n_s16(v16, V_G_COEFF >> 2));
            // B = Y*1.164 + U*2.018
            int16x8_t b16 = vaddq_s16(y_scaled, vmulq_n_s16(u16, U_B_COEFF >> 2));

            // Shift right by 8 to normalize, clamp to [0, 255]
            uint8x8_t r8 = vqshrun_n_s16(r16, 8);
            uint8x8_t g8 = vqshrun_n_s16(g16, 8);
            uint8x8_t b8 = vqshrun_n_s16(b16, 8);
            uint8x8_t a8 = vdup_n_u8(255);

            // Interleave RGBA and store
            uint8x8x4_t rgba = {r8, g8, b8, a8};
            vst4_u8(reinterpret_cast<uint8_t*>(rgbaRow + col), rgba);
        }

        // Scalar fallback for remaining pixels
        for (; col < width_; col++) {
            int y = yRow[col] - 16;
            int uvIdx = (col / 2) * uvPixelStride;
            int u = uvRow[uvIdx] - 128;
            int v = uvRow[uvIdx + 1] - 128;

            int r = (Y_FACTOR * y + V_R_COEFF * v) >> 10;
            int g = (Y_FACTOR * y + U_G_COEFF * u + V_G_COEFF * v) >> 10;
            int b = (Y_FACTOR * y + U_B_COEFF * u) >> 10;

            rgbaRow[col] = (255u << 24) |
                           (clampByte(b) << 16) |
                           (clampByte(g) << 8) |
                            clampByte(r);
        }
    }

    auto end = std::chrono::high_resolution_clock::now();
    auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(end - start).count();
    if (ms > 20) {
        LOGI("YUV->RGBA conversion: %lld ms (target: <18ms)", (long long)ms);
    }
}

} // namespace procam
