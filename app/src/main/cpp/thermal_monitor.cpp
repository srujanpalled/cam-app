#include "thermal_monitor.h"
#include <android/log.h>
#include <fstream>
#include <string>
#include <dirent.h>
#include <cstring>

#define LOG_TAG "ProCam-ThermalMonitor"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace procam {

const float ThermalMonitor::THERMAL_WARNING = 45.0f;
const float ThermalMonitor::THERMAL_CRITICAL = 50.0f;

ThermalMonitor::ThermalMonitor() : lastTemperature_(25.0f), thermalZoneFd_(-1) {
    LOGI("ThermalMonitor initialized (Warning: %.0f°C, Critical: %.0f°C)",
         THERMAL_WARNING, THERMAL_CRITICAL);
}

/**
 * Read SoC temperature from Linux thermal zone sysfs.
 * Scans /sys/class/thermal/thermal_zoneN/type for CPU/SoC zone,
 * then reads the temperature from the corresponding temp file.
 * Temperature is reported in millidegrees Celsius by the kernel.
 */
bool ThermalMonitor::readThermalZone(float& tempOut) {
    // Try common thermal zone paths for Exynos SoCs
    const char* zonePaths[] = {
        "/sys/class/thermal/thermal_zone0/temp",  // Often CPU/SoC
        "/sys/class/thermal/thermal_zone1/temp",
        "/sys/class/thermal/thermal_zone3/temp",
        "/sys/devices/virtual/thermal/thermal_zone0/temp",
        nullptr
    };

    for (int i = 0; zonePaths[i] != nullptr; i++) {
        std::ifstream tempFile(zonePaths[i]);
        if (tempFile.is_open()) {
            int milliDegrees;
            if (tempFile >> milliDegrees) {
                tempOut = milliDegrees / 1000.0f;
                return true;
            }
        }
    }

    // Fallback: scan all thermal zones for one labeled "cpu" or "soc"
    DIR* dir = opendir("/sys/class/thermal/");
    if (dir) {
        struct dirent* entry;
        while ((entry = readdir(dir)) != nullptr) {
            if (strncmp(entry->d_name, "thermal_zone", 12) == 0) {
                std::string typePath = "/sys/class/thermal/" +
                    std::string(entry->d_name) + "/type";
                std::ifstream typeFile(typePath);
                if (typeFile.is_open()) {
                    std::string type;
                    typeFile >> type;
                    if (type.find("cpu") != std::string::npos ||
                        type.find("soc") != std::string::npos ||
                        type.find("big") != std::string::npos) {
                        std::string tempPath = "/sys/class/thermal/" +
                            std::string(entry->d_name) + "/temp";
                        std::ifstream tf(tempPath);
                        int milliDegrees;
                        if (tf >> milliDegrees) {
                            tempOut = milliDegrees / 1000.0f;
                            closedir(dir);
                            return true;
                        }
                    }
                }
            }
        }
        closedir(dir);
    }

    return false;
}

float ThermalMonitor::getSoCTemperature() {
    float temp;
    if (readThermalZone(temp)) {
        lastTemperature_ = temp;
    }
    return lastTemperature_;
}

/**
 * Get thermal throttle level from spec Section 8:
 * 0 = Normal: 10-frame burst, ML every 2nd frame
 * 1 = Warning (>45°C): 6-frame burst, ML every 5th frame
 * 2 = Critical (>50°C): 1-frame capture, ML every 10th frame
 */
int ThermalMonitor::getThermalLevel() {
    float temp = getSoCTemperature();

    if (temp > THERMAL_CRITICAL) {
        LOGW("THERMAL CRITICAL: %.1f°C — Falling back to single-frame mode", temp);
        return 2;
    } else if (temp > THERMAL_WARNING) {
        LOGW("THERMAL WARNING: %.1f°C — Throttling burst to 6 frames", temp);
        return 1;
    }
    return 0;
}

} // namespace procam
