#pragma once
#include <cstdint>

namespace procam {

/**
 * Thermal Throttling Monitor.
 * From spec Section 8: Queries SoC temperature at 1Hz intervals.
 * Thresholds: >45°C = warning, >50°C = critical.
 */
class ThermalMonitor {
public:
    ThermalMonitor();
    ~ThermalMonitor() = default;

    float getSoCTemperature();
    int getThermalLevel(); // 0=normal, 1=warning(>45°C), 2=critical(>50°C)

    static const float THERMAL_WARNING;   // 45.0°C
    static const float THERMAL_CRITICAL;  // 50.0°C

private:
    float lastTemperature_;
    int thermalZoneFd_;
    bool readThermalZone(float& tempOut);
};

} // namespace procam
