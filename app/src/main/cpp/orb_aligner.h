#pragma once
#include <cstdint>
#include <vector>

namespace procam {

/**
 * Gyroscope-Seeded ORB Frame Aligner.
 * From spec Section 9: Uses gyroscope data to seed initial rotation estimate,
 * then refines with ORB feature detection + homography computation.
 * Cuts feature-matching search time by 90%.
 */
class OrbAligner {
public:
    OrbAligner(int width, int height);
    ~OrbAligner();

    void alignFrame(uint32_t* rgbaFrame, int width, int height,
                    float gyroX, float gyroY, float gyroZ);
    void setReferenceFrame(const uint32_t* frame, int width, int height);
    void reset();

private:
    int width_, height_;
    std::vector<uint32_t> referenceFrame_;
    bool hasReference_;

    struct Keypoint { int x, y; uint32_t descriptor[8]; float response; };

    void extractORBFeatures(const uint8_t* grayImage, int w, int h,
                           std::vector<Keypoint>& keypoints);
    void computeHomography(const std::vector<Keypoint>& src,
                          const std::vector<Keypoint>& dst,
                          float homography[9]);
    void warpFrame(uint32_t* frame, int w, int h, const float homography[9]);
    void rgbaToGray(const uint32_t* rgba, uint8_t* gray, int count);
    int hammingDistance(const uint32_t* a, const uint32_t* b);

    // FAST corner detection threshold
    static const int FAST_THRESHOLD = 20;
    static const int MAX_KEYPOINTS = 500;
    static const int MATCH_THRESHOLD = 64;
};

} // namespace procam
