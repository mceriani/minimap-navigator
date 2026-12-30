#include "minimap/playback.h"

#include <algorithm>
#include <cmath>

namespace minimap {

namespace {

constexpr float kPi = 3.14159265f;
/** Senza posizioni nuove l'auto prosegue alla stessa velocità, ma non oltre. */
constexpr int32_t kGuessMs = 1000;
/** Una distanza così grande tra due posizioni è un salto, non strada fatta. */
constexpr float kJumpM = 200;

float turn(uint16_t v) { return static_cast<float>(v) * (2 * kPi / 65536); }

Moment still(const Pose& p) {
    return {p.at, turn(p.heading), static_cast<float>(p.zoom) / 2048, static_cast<float>(p.speed) / 100, static_cast<float>(p.doneDm), static_cast<float>(p.colouredDm), p};
}

}  // namespace

float unitsPerMeter(World at) {
    // y va da 0 a 2^32: cos(lat) = 1 / cosh(pi * (1 - 2y)).
    const float y = kPi * (1.0f - 2.0f * (static_cast<float>(at.y) / 4294967296.0f));
    return 4294967296.0f / 40075016.686f * std::cosh(y);
}

bool Playback::at(const std::deque<Session::Arrived>& poses, uint32_t delayMs, uint32_t now, Moment& out) {
    if (poses.empty()) return false;
    // Si guarda solo la differenza da un istante fisso, così stanno tutti in numeri piccoli.
    if (!known_) base_ = poses.back().at - poses.back().pose.atMs;
    float least = 1e9f;
    for (const Session::Arrived& a : poses) least = std::min(least, static_cast<float>(static_cast<int32_t>(a.at - a.pose.atMs - base_)));
    if (!known_ || std::fabs(least - ahead_) > 500) {
        ahead_ = least;
        known_ = true;
    } else {
        // Al massimo il 2% più in fretta o più piano: non si nota.
        const float most = static_cast<float>(now - last_) * 0.02f;
        ahead_ += std::clamp(least - ahead_, -most, most);
    }
    last_ = now;
    const uint32_t phone = now - base_ - static_cast<uint32_t>(static_cast<int32_t>(ahead_)) - delayMs;

    // L'ultima posizione già passata.
    size_t i = poses.size();
    while (i > 0 && static_cast<int32_t>(phone - poses[i - 1].pose.atMs) < 0) i--;
    if (i == 0) {
        out = still(poses.front().pose);
        return true;
    }
    const Pose& a = poses[i - 1].pose;
    out = still(a);
    const int32_t past = static_cast<int32_t>(phone - a.atMs);
    if ((a.flags & Pose::Valid) == 0 || (a.flags & Pose::Paused) != 0) return true;
    if (i < poses.size()) {
        const Pose& b = poses[i].pose;
        const int32_t dx = static_cast<int32_t>(b.at.x - a.at.x), dy = static_cast<int32_t>(b.at.y - a.at.y);
        const float far = std::hypot(static_cast<float>(dx), static_cast<float>(dy)) / unitsPerMeter(a.at);
        if ((b.flags & Pose::Valid) == 0 || far > kJumpM) return true;
        const float f = std::clamp(static_cast<float>(past) / static_cast<float>(std::max<int32_t>(1, static_cast<int32_t>(b.atMs - a.atMs))), 0.0f, 1.0f);
        const auto mix = [f](float p, float q) { return p + (q - p) * f; };
        out.at.x += static_cast<uint32_t>(static_cast<int32_t>(std::lround(static_cast<float>(dx) * f)));
        out.at.y += static_cast<uint32_t>(static_cast<int32_t>(std::lround(static_cast<float>(dy) * f)));
        out.heading += turn(static_cast<uint16_t>(static_cast<int16_t>(b.heading - a.heading) < 0 ? 0 : b.heading - a.heading)) * f;
        if (static_cast<int16_t>(b.heading - a.heading) < 0) out.heading -= turn(static_cast<uint16_t>(a.heading - b.heading)) * f;
        out.zoom = mix(out.zoom, static_cast<float>(b.zoom) / 2048);
        out.speed = mix(out.speed, static_cast<float>(b.speed) / 100);
        if (a.route == b.route) {
            out.doneDm = mix(out.doneDm, static_cast<float>(b.doneDm));
            out.colouredDm = mix(out.colouredDm, static_cast<float>(b.colouredDm));
        }
        return true;
    }
    const float s = static_cast<float>(std::min(past, kGuessMs)) / 1000;
    const float units = out.speed * s * unitsPerMeter(a.at);
    out.at.x += static_cast<uint32_t>(static_cast<int32_t>(std::lround(std::sin(out.heading) * units)));
    out.at.y -= static_cast<uint32_t>(static_cast<int32_t>(std::lround(std::cos(out.heading) * units)));
    if (a.route != 0) out.doneDm += out.speed * s * 10;
    return true;
}

}  // namespace minimap
