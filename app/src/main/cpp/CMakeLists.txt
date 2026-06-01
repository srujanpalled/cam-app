cmake_minimum_required(VERSION 3.22.1)
project("procam_native" LANGUAGES CXX)

# C++17 standard
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Native library: procam_native
add_library(procam_native SHARED
    native_bridge.cpp
    frame_processor.cpp
    yuv_converter.cpp
    orb_aligner.cpp
    mfnr_stacker.cpp
    thermal_monitor.cpp
)

# Find required Android NDK libraries
find_library(log-lib log)
find_library(android-lib android)

# Link against NDK libraries:
# - camera2ndk: Camera2 NDK API (AImageReader)
# - mediandk: Media NDK (AImage, AHardwareBuffer)
# - android: Android native APIs
# - EGL/GLESv3: OpenGL ES 3.0 for GPU shader pipeline
# - jnigraphics: Bitmap access from native
target_link_libraries(procam_native
    ${log-lib}
    ${android-lib}
    camera2ndk
    mediandk
    EGL
    GLESv3
    jnigraphics
)

# Enable ARM NEON vectorization for Cortex-A78 performance
if(ANDROID_ABI STREQUAL "arm64-v8a")
    target_compile_options(procam_native PRIVATE -march=armv8-a+simd)
endif()
