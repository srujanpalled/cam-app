/**
 * native_bridge.cpp — JNI entry points for ProCam native pipeline.
 *
 * Bridges Kotlin camera lifecycle to the native C++ processing layer.
 * Provides JNI methods for:
 * - Pipeline initialization/teardown
 * - YUV frame processing
 * - ORB alignment for multi-frame stacking
 * - MFNR noise reduction
 * - SoC temperature monitoring
 */

#include <jni.h>
#include <android/log.h>
#include <android/hardware_buffer.h>
#include <string>

#include "frame_processor.h"
#include "yuv_converter.h"
#include "orb_aligner.h"
#include "mfnr_stacker.h"
#include "thermal_monitor.h"

#define LOG_TAG "ProCam-Native"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// Global instances
static procam::FrameProcessor* g_frameProcessor = nullptr;
static procam::YuvConverter* g_yuvConverter = nullptr;
static procam::OrbAligner* g_orbAligner = nullptr;
static procam::MfnrStacker* g_mfnrStacker = nullptr;
static procam::ThermalMonitor* g_thermalMonitor = nullptr;

extern "C" {

// ══════════════════════════════════════════════════════════════════════════
//  PIPELINE LIFECYCLE
// ══════════════════════════════════════════════════════════════════════════

JNIEXPORT jboolean JNICALL
Java_com_srujan_procam_NativeBridge_nativeInitPipeline(
    JNIEnv* env, jobject thiz, jint width, jint height) {
    LOGI("Initializing native pipeline: %dx%d", width, height);

    g_yuvConverter = new procam::YuvConverter(width, height);
    g_frameProcessor = new procam::FrameProcessor(width, height);
    g_orbAligner = new procam::OrbAligner(width, height);
    g_mfnrStacker = new procam::MfnrStacker(width, height, 10);
    g_thermalMonitor = new procam::ThermalMonitor();

    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_srujan_procam_NativeBridge_nativeDestroyPipeline(JNIEnv* env, jobject thiz) {
    LOGI("Destroying native pipeline");
    delete g_frameProcessor;  g_frameProcessor = nullptr;
    delete g_yuvConverter;    g_yuvConverter = nullptr;
    delete g_orbAligner;      g_orbAligner = nullptr;
    delete g_mfnrStacker;     g_mfnrStacker = nullptr;
    delete g_thermalMonitor;  g_thermalMonitor = nullptr;
}

// ══════════════════════════════════════════════════════════════════════════
//  YUV → RGBA CONVERSION
// ══════════════════════════════════════════════════════════════════════════

JNIEXPORT void JNICALL
Java_com_srujan_procam_NativeBridge_nativeConvertYuvToRgba(
    JNIEnv* env, jobject thiz,
    jbyteArray yPlane, jbyteArray uvPlane,
    jint yRowStride, jint uvRowStride, jint uvPixelStride,
    jint width, jint height,
    jintArray outputRgba) {

    if (!g_yuvConverter) return;

    jbyte* yData = env->GetByteArrayElements(yPlane, nullptr);
    jbyte* uvData = env->GetByteArrayElements(uvPlane, nullptr);
    jint* rgbaData = env->GetIntArrayElements(outputRgba, nullptr);

    g_yuvConverter->convert(
        reinterpret_cast<uint8_t*>(yData),
        reinterpret_cast<uint8_t*>(uvData),
        yRowStride, uvRowStride, uvPixelStride,
        reinterpret_cast<uint32_t*>(rgbaData)
    );

    env->ReleaseByteArrayElements(yPlane, yData, JNI_ABORT);
    env->ReleaseByteArrayElements(uvPlane, uvData, JNI_ABORT);
    env->ReleaseIntArrayElements(outputRgba, rgbaData, 0);
}

// ══════════════════════════════════════════════════════════════════════════
//  MULTI-FRAME ALIGNMENT & STACKING
// ══════════════════════════════════════════════════════════════════════════

JNIEXPORT void JNICALL
Java_com_srujan_procam_NativeBridge_nativeAddFrameToStack(
    JNIEnv* env, jobject thiz,
    jintArray rgbaFrame, jint width, jint height,
    jfloat gyroX, jfloat gyroY, jfloat gyroZ) {

    if (!g_orbAligner || !g_mfnrStacker) return;

    jint* frameData = env->GetIntArrayElements(rgbaFrame, nullptr);

    // Align frame using gyroscope-seeded ORB matching
    g_orbAligner->alignFrame(
        reinterpret_cast<uint32_t*>(frameData), width, height,
        gyroX, gyroY, gyroZ
    );

    // Add aligned frame to the MFNR stacker
    g_mfnrStacker->addFrame(reinterpret_cast<uint32_t*>(frameData));

    env->ReleaseIntArrayElements(rgbaFrame, frameData, JNI_ABORT);
}

JNIEXPORT jintArray JNICALL
Java_com_srujan_procam_NativeBridge_nativeGetStackedResult(
    JNIEnv* env, jobject thiz) {

    if (!g_mfnrStacker) return nullptr;

    int width = g_mfnrStacker->getWidth();
    int height = g_mfnrStacker->getHeight();
    int pixelCount = width * height;

    jintArray result = env->NewIntArray(pixelCount);
    jint* resultData = env->GetIntArrayElements(result, nullptr);

    g_mfnrStacker->getResult(reinterpret_cast<uint32_t*>(resultData));

    env->ReleaseIntArrayElements(result, resultData, 0);
    g_mfnrStacker->reset();

    return result;
}

// ══════════════════════════════════════════════════════════════════════════
//  THERMAL MONITORING
// ══════════════════════════════════════════════════════════════════════════

JNIEXPORT jfloat JNICALL
Java_com_srujan_procam_NativeBridge_nativeGetSoCTemperature(JNIEnv* env, jobject thiz) {
    if (!g_thermalMonitor) return -1.0f;
    return g_thermalMonitor->getSoCTemperature();
}

JNIEXPORT jint JNICALL
Java_com_srujan_procam_NativeBridge_nativeGetThermalLevel(JNIEnv* env, jobject thiz) {
    if (!g_thermalMonitor) return 0;
    return g_thermalMonitor->getThermalLevel();
}

} // extern "C"
