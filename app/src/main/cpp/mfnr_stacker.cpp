#include "mfnr_stacker.h"
#include <android/log.h>
#include <cstring>
#include <algorithm>
#include <cmath>

#define LOG_TAG "ProCam-MfnrStacker"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace procam {

MfnrStacker::MfnrStacker(int width, int height, int maxFrames)
    : width_(width), height_(height), maxFrames_(maxFrames), frameCount_(0) {
    int pixelCount = width * height;
    accumR_.resize(pixelCount, 0);
    accumG_.resize(pixelCount, 0);
    accumB_.resize(pixelCount, 0);
    LOGI("MfnrStacker initialized: %dx%d, max %d frames (SNR gain: %.2fx)",
         width, height, maxFrames, std::sqrt(static_cast<float>(maxFrames)));
}

/**
 * Add an aligned RGBA frame to the accumulation buffer.
 * Uses weighted temporal averaging — later frames get slightly more weight
 * to reduce ghosting artifacts from small alignment errors.
 */
void MfnrStacker::addFrame(const uint32_t* rgbaFrame) {
    if (frameCount_ >= maxFrames_) {
        LOGI("Stack full (%d frames), ignoring additional frame", maxFrames_);
        return;
    }

    int pixelCount = width_ * height_;

    // Weight: later frames get slightly higher weight (reduces ghosting)
    // Weight ramps from 0.8 to 1.2 across the stack
    float weight = 0.8f + 0.4f * (static_cast<float>(frameCount_) / maxFrames_);

    for (int i = 0; i < pixelCount; i++) {
        uint32_t px = rgbaFrame[i];
        uint8_t r = px & 0xFF;
        uint8_t g = (px >> 8) & 0xFF;
        uint8_t b = (px >> 16) & 0xFF;

        accumR_[i] += static_cast<uint32_t>(r * weight);
        accumG_[i] += static_cast<uint32_t>(g * weight);
        accumB_[i] += static_cast<uint32_t>(b * weight);
    }

    frameCount_++;
    LOGI("Frame %d/%d added to stack (weight: %.2f)", frameCount_, maxFrames_, weight);
}

/**
 * Get the stacked result. Divides accumulated values by total weight
 * to produce the final noise-reduced image.
 */
void MfnrStacker::getResult(uint32_t* rgbaOutput) {
    if (frameCount_ == 0) {
        std::memset(rgbaOutput, 0, width_ * height_ * sizeof(uint32_t));
        return;
    }

    // Calculate total weight
    float totalWeight = 0;
    for (int f = 0; f < frameCount_; f++) {
        totalWeight += 0.8f + 0.4f * (static_cast<float>(f) / maxFrames_);
    }

    int pixelCount = width_ * height_;

    for (int i = 0; i < pixelCount; i++) {
        uint8_t r = static_cast<uint8_t>(std::min(accumR_[i] / totalWeight, 255.0f));
        uint8_t g = static_cast<uint8_t>(std::min(accumG_[i] / totalWeight, 255.0f));
        uint8_t b = static_cast<uint8_t>(std::min(accumB_[i] / totalWeight, 255.0f));

        rgbaOutput[i] = (255u << 24) | (b << 16) | (g << 8) | r;
    }

    LOGI("Stack result generated: %d frames, SNR gain: %.2fx (%.1f dB)",
         frameCount_, std::sqrt(static_cast<float>(frameCount_)),
         10.0f * std::log10(static_cast<float>(frameCount_)));
}

void MfnrStacker::reset() {
    frameCount_ = 0;
    std::fill(accumR_.begin(), accumR_.end(), 0);
    std::fill(accumG_.begin(), accumG_.end(), 0);
    std::fill(accumB_.begin(), accumB_.end(), 0);
}

} // namespace procam
