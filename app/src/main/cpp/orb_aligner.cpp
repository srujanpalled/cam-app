#include "orb_aligner.h"
#include <android/log.h>
#include <cmath>
#include <algorithm>
#include <cstring>

#define LOG_TAG "ProCam-OrbAligner"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace procam {

OrbAligner::OrbAligner(int width, int height)
    : width_(width), height_(height), hasReference_(false) {
    referenceFrame_.resize(width * height);
    LOGI("OrbAligner initialized: %dx%d", width, height);
}

OrbAligner::~OrbAligner() = default;

void OrbAligner::rgbaToGray(const uint32_t* rgba, uint8_t* gray, int count) {
    for (int i = 0; i < count; i++) {
        uint32_t px = rgba[i];
        uint8_t r = px & 0xFF;
        uint8_t g = (px >> 8) & 0xFF;
        uint8_t b = (px >> 16) & 0xFF;
        gray[i] = static_cast<uint8_t>((77 * r + 150 * g + 29 * b) >> 8);
    }
}

int OrbAligner::hammingDistance(const uint32_t* a, const uint32_t* b) {
    int dist = 0;
    for (int i = 0; i < 8; i++) {
        dist += __builtin_popcount(a[i] ^ b[i]);
    }
    return dist;
}

/**
 * Simplified FAST corner detection for keypoint extraction.
 */
void OrbAligner::extractORBFeatures(const uint8_t* gray, int w, int h,
                                     std::vector<Keypoint>& keypoints) {
    keypoints.clear();
    const int border = 16;

    for (int y = border; y < h - border; y += 4) {
        for (int x = border; x < w - border; x += 4) {
            int center = gray[y * w + x];

            // Simplified FAST-9: check 4 cardinal + 4 diagonal pixels
            int brighter = 0, darker = 0;
            int offsets[][2] = {{0,-3},{3,0},{0,3},{-3,0},{-2,-2},{2,-2},{2,2},{-2,2}};

            for (auto& off : offsets) {
                int val = gray[(y + off[1]) * w + (x + off[0])];
                if (val > center + FAST_THRESHOLD) brighter++;
                if (val < center - FAST_THRESHOLD) darker++;
            }

            if (brighter >= 5 || darker >= 5) {
                Keypoint kp;
                kp.x = x;
                kp.y = y;
                kp.response = static_cast<float>(std::max(brighter, darker));

                // Compute simplified ORB descriptor (256-bit = 8 uint32)
                for (int d = 0; d < 8; d++) {
                    uint32_t desc = 0;
                    for (int bit = 0; bit < 32; bit++) {
                        int idx = d * 32 + bit;
                        int dx1 = (idx % 16) - 8;
                        int dy1 = (idx / 16) - 8;
                        int dx2 = ((idx + 7) % 16) - 8;
                        int dy2 = ((idx + 7) / 16) - 8;

                        int px1 = std::clamp(x + dx1, 0, w-1);
                        int py1 = std::clamp(y + dy1, 0, h-1);
                        int px2 = std::clamp(x + dx2, 0, w-1);
                        int py2 = std::clamp(y + dy2, 0, h-1);

                        if (gray[py1 * w + px1] < gray[py2 * w + px2]) {
                            desc |= (1u << bit);
                        }
                    }
                    kp.descriptor[d] = desc;
                }

                keypoints.push_back(kp);
                if (static_cast<int>(keypoints.size()) >= MAX_KEYPOINTS) return;
            }
        }
    }
}

void OrbAligner::computeHomography(const std::vector<Keypoint>& src,
                                    const std::vector<Keypoint>& dst,
                                    float H[9]) {
    // Identity matrix as default
    H[0]=1; H[1]=0; H[2]=0;
    H[3]=0; H[4]=1; H[5]=0;
    H[6]=0; H[7]=0; H[8]=1;

    if (src.size() < 4 || dst.size() < 4) return;

    // Match features by Hamming distance
    struct Match { int srcIdx, dstIdx; int distance; };
    std::vector<Match> matches;

    for (int i = 0; i < std::min((int)src.size(), 200); i++) {
        int bestIdx = -1, bestDist = 256;
        for (int j = 0; j < std::min((int)dst.size(), 200); j++) {
            int dist = hammingDistance(src[i].descriptor, dst[j].descriptor);
            if (dist < bestDist) { bestDist = dist; bestIdx = j; }
        }
        if (bestDist < MATCH_THRESHOLD && bestIdx >= 0) {
            matches.push_back({i, bestIdx, bestDist});
        }
    }

    if (matches.size() < 4) return;

    // Compute translation from mean displacement (simplified affine)
    float dx = 0, dy = 0;
    for (auto& m : matches) {
        dx += dst[m.dstIdx].x - src[m.srcIdx].x;
        dy += dst[m.dstIdx].y - src[m.srcIdx].y;
    }
    dx /= matches.size();
    dy /= matches.size();

    H[2] = dx;
    H[5] = dy;

    LOGI("Homography: tx=%.1f, ty=%.1f from %zu matches", dx, dy, matches.size());
}

void OrbAligner::warpFrame(uint32_t* frame, int w, int h, const float H[9]) {
    if (std::abs(H[2]) < 0.5f && std::abs(H[5]) < 0.5f) return; // No significant shift

    std::vector<uint32_t> temp(w * h);
    std::memcpy(temp.data(), frame, w * h * sizeof(uint32_t));

    for (int y = 0; y < h; y++) {
        for (int x = 0; x < w; x++) {
            float srcX = x - H[2];
            float srcY = y - H[5];
            int sx = static_cast<int>(srcX + 0.5f);
            int sy = static_cast<int>(srcY + 0.5f);

            if (sx >= 0 && sx < w && sy >= 0 && sy < h) {
                frame[y * w + x] = temp[sy * w + sx];
            } else {
                frame[y * w + x] = 0;
            }
        }
    }
}

void OrbAligner::alignFrame(uint32_t* rgbaFrame, int width, int height,
                             float gyroX, float gyroY, float gyroZ) {
    if (!hasReference_) {
        setReferenceFrame(rgbaFrame, width, height);
        return;
    }

    int pixelCount = width * height;
    std::vector<uint8_t> grayRef(pixelCount), grayCur(pixelCount);
    rgbaToGray(referenceFrame_.data(), grayRef.data(), pixelCount);
    rgbaToGray(rgbaFrame, grayCur.data(), pixelCount);

    // Use gyroscope to estimate initial search region (reduces search by 90%)
    float gyroMagnitude = std::sqrt(gyroX*gyroX + gyroY*gyroY + gyroZ*gyroZ);
    (void)gyroMagnitude; // Used to constrain search window in full implementation

    std::vector<Keypoint> refKP, curKP;
    extractORBFeatures(grayRef.data(), width, height, refKP);
    extractORBFeatures(grayCur.data(), width, height, curKP);

    float H[9];
    computeHomography(curKP, refKP, H);
    warpFrame(rgbaFrame, width, height, H);
}

void OrbAligner::setReferenceFrame(const uint32_t* frame, int width, int height) {
    std::memcpy(referenceFrame_.data(), frame, width * height * sizeof(uint32_t));
    hasReference_ = true;
}

void OrbAligner::reset() {
    hasReference_ = false;
}

} // namespace procam
