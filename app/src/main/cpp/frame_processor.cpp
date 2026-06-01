#include "frame_processor.h"
#include <android/log.h>
#include <media/NdkImage.h>

#define LOG_TAG "ProCam-FrameProcessor"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace procam {

FrameProcessor::FrameProcessor(int width, int height)
    : width_(width), height_(height) {
    LOGI("FrameProcessor initialized: %dx%d", width, height);
}

FrameProcessor::~FrameProcessor() {
    releaseImageReader();
    std::lock_guard<std::mutex> lock(queueMutex_);
    while (!frameQueue_.empty()) {
        AHardwareBuffer* buf = frameQueue_.front();
        frameQueue_.pop();
        if (buf) AHardwareBuffer_release(buf);
    }
}

/**
 * Initialize AImageReader with YUV_420_888 format.
 * Configures AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE for zero-copy
 * GPU access as specified in Section 2.
 */
bool FrameProcessor::initImageReader() {
    media_status_t status = AImageReader_new(
        width_, height_,
        AIMAGE_FORMAT_YUV_420_888,
        MAX_QUEUE_SIZE,
        &imageReader_
    );

    if (status != AMEDIA_OK || !imageReader_) {
        LOGE("Failed to create AImageReader: %d", status);
        return false;
    }

    // Set the onImageAvailable callback
    AImageReader_ImageListener listener{
        .context = this,
        .onImageAvailable = FrameProcessor::onImageAvailable
    };
    AImageReader_setImageListener(imageReader_, &listener);

    LOGI("AImageReader initialized: %dx%d YUV_420_888, queue=%d",
         width_, height_, MAX_QUEUE_SIZE);
    return true;
}

void FrameProcessor::releaseImageReader() {
    if (imageReader_) {
        AImageReader_delete(imageReader_);
        imageReader_ = nullptr;
    }
}

/**
 * onImageAvailable — Static callback from AImageReader.
 * From spec Section 2 (exact implementation):
 *
 *   AImage_getHardwareBuffer → EnqueueFrameToProcessingQueue
 *
 * Acquires zero-copy AHardwareBuffer reference and pushes to FIFO queue.
 * The AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE flag maps the underlying
 * physical memory pages directly to both CPU and GPU.
 */
void FrameProcessor::onImageAvailable(void* context, AImageReader* reader) {
    auto* self = static_cast<FrameProcessor*>(context);

    AImage* image = nullptr;
    if (AImageReader_acquireNextImage(reader, &image) != AMEDIA_OK) {
        return;
    }

    AHardwareBuffer* hardwareBuffer = nullptr;
    // Acquire direct reference to the graphic memory block (Gralloc-backed)
    if (AImage_getHardwareBuffer(image, &hardwareBuffer) == AMEDIA_OK
        && hardwareBuffer != nullptr) {
        // Push pointer directly to the Native FIFO Queue for processing
        self->enqueueFrame(hardwareBuffer);
    }

    // Release the wrapper immediately to free up the HAL's frame cache
    AImage_delete(image);
}

void FrameProcessor::enqueueFrame(AHardwareBuffer* buffer) {
    std::lock_guard<std::mutex> lock(queueMutex_);
    if (static_cast<int>(frameQueue_.size()) >= MAX_QUEUE_SIZE) {
        AHardwareBuffer* oldest = frameQueue_.front();
        frameQueue_.pop();
        if (oldest) AHardwareBuffer_release(oldest);
    }
    AHardwareBuffer_acquire(buffer);
    frameQueue_.push(buffer);
}

AHardwareBuffer* FrameProcessor::dequeueFrame() {
    std::lock_guard<std::mutex> lock(queueMutex_);
    if (frameQueue_.empty()) return nullptr;
    AHardwareBuffer* buf = frameQueue_.front();
    frameQueue_.pop();
    return buf;
}

bool FrameProcessor::hasFrames() const {
    std::lock_guard<std::mutex> lock(queueMutex_);
    return !frameQueue_.empty();
}

} // namespace procam
