#pragma once
#include <cstdint>

namespace procam {

/**
 * ARM NEON-optimized YUV_420_888 → RGBA converter.
 * From spec Section 3: Uses BT.601 coefficients matching the Halide generator.
 * Fallback for pre-Halide builds. Targets <18ms for 12.5MP on Cortex-A78.
 */
class YuvConverter {
public:
    YuvConverter(int width, int height);
    ~YuvConverter() = default;

    void convert(
        const uint8_t* yPlane, const uint8_t* uvPlane,
        int yRowStride, int uvRowStride, int uvPixelStride,
        uint32_t* rgbaOutput
    );

private:
    int width_;
    int height_;

    static inline uint8_t clampByte(int value) {
        return static_cast<uint8_t>(value < 0 ? 0 : (value > 255 ? 255 : value));
    }
};

} // namespace procam
