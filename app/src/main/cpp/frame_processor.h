#pragma once
#include <cstdint>
#include <queue>
#include <mutex>
#include <android/hardware_buffer.h>
#include <media/NdkImageReader.h>

namespace procam {

/**
 * Frame Processor — AImageReader + AHardwareBuffer Zero-Copy Queue.
 * From spec Section 2: Low-Latency Frame Ingestion & Zero-Copy Topology.
 *
 * Uses AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE to map physical memory
 * directly to both CPU and GPU, eliminating memory copying overhead.
 */
class FrameProcessor {
public:
    FrameProcessor(int width, int height);
    ~FrameProcessor();

    // AImageReader lifecycle
    bool initImageReader();
    void releaseImageReader();

    // Zero-copy buffer queue
    void enqueueFrame(AHardwareBuffer* buffer);
    AHardwareBuffer* dequeueFrame();
    bool hasFrames() const;

    int getWidth() const { return width_; }
    int getHeight() const { return height_; }

    // Static callback — matches spec Section 2 exactly
    static void onImageAvailable(void* context, AImageReader* reader);

private:
    int width_;
    int height_;
    AImageReader* imageReader_ = nullptr;
    std::queue<AHardwareBuffer*> frameQueue_;
    mutable std::mutex queueMutex_;
    static const int MAX_QUEUE_SIZE = 4;
};

} // namespace procam
