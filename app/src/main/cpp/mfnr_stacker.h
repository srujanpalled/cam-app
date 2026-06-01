#pragma once
#include <cstdint>
#include <vector>

namespace procam {

/**
 * Multi-Frame Noise Reduction Stacker.
 * From spec Section 9: 8-10 frame stacking for night mode.
 * SNR improvement: sqrt(N) ≈ 3.16x (10 dB) for N=10 frames.
 * Uses temporal weighted averaging on aligned frames.
 */
class MfnrStacker {
public:
    MfnrStacker(int width, int height, int maxFrames = 10);
    ~MfnrStacker() = default;

    void addFrame(const uint32_t* rgbaFrame);
    void getResult(uint32_t* rgbaOutput);
    void reset();
    int getFrameCount() const { return frameCount_; }
    int getWidth() const { return width_; }
    int getHeight() const { return height_; }

private:
    int width_, height_, maxFrames_, frameCount_;
    // Accumulation buffers (32-bit per channel to avoid overflow)
    std::vector<uint32_t> accumR_, accumG_, accumB_;
};

} // namespace procam
