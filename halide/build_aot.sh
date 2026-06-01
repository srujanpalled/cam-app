#!/bin/bash
# build_aot.sh — Cross-compile Halide generator for arm64-v8a
# From spec Section 3: AOT-compiled Halide pipeline.
#
# Prerequisites:
#   - Halide 17.x release downloaded to ~/halide/
#   - Android NDK installed at $ANDROID_NDK
#
# Output:
#   - halide_generated/yuv_to_rgba.a   (static lib for arm64-v8a)
#   - halide_generated/yuv_to_rgba.h   (C header)

set -e

HALIDE_DIR="${HALIDE_DIR:-$HOME/halide}"
ANDROID_NDK="${ANDROID_NDK:-$HOME/Android/Sdk/ndk/25.1.8937393}"
OUTPUT_DIR="../app/src/main/cpp/halide_generated"

echo "=== ProCam Halide AOT Build ==="
echo "Halide: $HALIDE_DIR"
echo "NDK: $ANDROID_NDK"
echo "Output: $OUTPUT_DIR"

# Step 1: Compile the generator for host (x86_64)
echo "[1/3] Compiling generator for host..."
g++ -std=c++17 \
    -I "${HALIDE_DIR}/include" \
    -L "${HALIDE_DIR}/lib" \
    generators/yuv_to_rgba_generator.cpp \
    -lHalide -lpthread -ldl -lz \
    -o yuv_to_rgba_gen

# Step 2: Run the generator to produce arm64-v8a artifacts
echo "[2/3] Generating arm64-v8a artifacts..."
mkdir -p "$OUTPUT_DIR"

LD_LIBRARY_PATH="${HALIDE_DIR}/lib:$LD_LIBRARY_PATH" \
./yuv_to_rgba_gen \
    -g yuv_to_rgba \
    -o "$OUTPUT_DIR" \
    -e static_library,h \
    target=arm-64-android-arm_v8a

# Step 3: Clean up
echo "[3/3] Cleaning up..."
rm -f yuv_to_rgba_gen

echo "=== Done! Artifacts in $OUTPUT_DIR ==="
echo "  - yuv_to_rgba.a"
echo "  - yuv_to_rgba.h"
echo ""
echo "To use: Add to CMakeLists.txt and replace yuv_converter.cpp calls."
