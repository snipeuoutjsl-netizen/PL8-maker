// Windowed-sinc sample-rate conversion used when samples are imported.
// Runs once per sample on the control thread, so it favours quality over speed.

#include <algorithm>
#include <cmath>
#include <vector>

#include "pl8/Engine.h"

namespace pl8 {
namespace {

constexpr double kPi = 3.14159265358979323846;
constexpr int kPhases = 1024;    // table resolution between input samples
constexpr int kZeroCrossings = 24;  // per side, at full bandwidth

double blackmanHarris(double x) {  // x in [-1, 1]
    const double t = (x + 1.0) * 0.5;  // 0..1
    return 0.35875 - 0.48829 * std::cos(2 * kPi * t) + 0.14128 * std::cos(4 * kPi * t) -
           0.01168 * std::cos(6 * kPi * t);
}

}  // namespace

std::vector<float> resample(const float* in, int64_t frames, int channels, int fromRate, int toRate,
                            int64_t* outFrames) {
    if (fromRate == toRate || frames == 0) {
        *outFrames = frames;
        return std::vector<float>(in, in + frames * channels);
    }
    const double ratio = static_cast<double>(toRate) / fromRate;  // output per input
    // Lower the cutoff when downsampling so nothing folds back (aliases).
    const double cutoff = std::min(1.0, ratio) * 0.97;
    const int halfWidth = static_cast<int>(std::ceil(kZeroCrossings / cutoff));  // input samples per side
    const int taps = 2 * halfWidth;

    // table[phase][k]: weight of input sample (base - halfWidth + 1 + k) for a
    // fractional position `phase / kPhases` past `base`.
    std::vector<float> table(static_cast<size_t>(kPhases + 1) * taps);
    for (int p = 0; p <= kPhases; ++p) {
        const double frac = static_cast<double>(p) / kPhases;
        double sum = 0.0;
        for (int k = 0; k < taps; ++k) {
            const double dist = (k - halfWidth + 1) - frac;  // in input samples
            const double x = dist * cutoff;
            const double sinc = (std::abs(x) < 1e-12) ? 1.0 : std::sin(kPi * x) / (kPi * x);
            const double w = std::abs(dist) >= halfWidth ? 0.0 : blackmanHarris(dist / halfWidth);
            const double v = sinc * w;
            table[static_cast<size_t>(p) * taps + k] = static_cast<float>(v);
            sum += v;
        }
        // Normalise for unity gain at DC.
        for (int k = 0; k < taps; ++k) table[static_cast<size_t>(p) * taps + k] /= static_cast<float>(sum);
    }

    const int64_t outCount = static_cast<int64_t>(std::floor(frames * ratio));
    std::vector<float> out(static_cast<size_t>(outCount) * channels, 0.0f);
    const double step = 1.0 / ratio;  // input samples per output sample

    for (int64_t o = 0; o < outCount; ++o) {
        const double srcPos = o * step;
        const int64_t base = static_cast<int64_t>(std::floor(srcPos));
        const double phaseF = (srcPos - base) * kPhases;
        const int phase = static_cast<int>(phaseF);
        const float t = static_cast<float>(phaseF - phase);
        const float* row0 = &table[static_cast<size_t>(phase) * taps];
        const float* row1 = row0 + taps;
        for (int c = 0; c < channels; ++c) {
            float acc = 0.0f;
            for (int k = 0; k < taps; ++k) {
                const int64_t idx = base - halfWidth + 1 + k;
                if (idx < 0 || idx >= frames) continue;
                const float w = row0[k] + (row1[k] - row0[k]) * t;
                acc += w * in[idx * channels + c];
            }
            out[static_cast<size_t>(o) * channels + c] = acc;
        }
    }
    *outFrames = outCount;
    return out;
}

}  // namespace pl8
