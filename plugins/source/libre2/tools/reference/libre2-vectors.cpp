// Reference side of the Libre 2 differential harness.
//
// Compiles the *upstream* JugglucoNG libre2_imp headers (GPL-3.0-or-later, (C) 2021 Jaap Korthals
// Altes) and prints the canonical line that Libre2SyntheticPipelineTest must reproduce.
// Floats are printed as raw bits so the comparison is exact.
//
// Build (see tools/diff-reference.py):
//   c++ -std=c++20 -O1 -DNOLOG -ffp-contract=off -I <upstream>/Common/src/main/cpp libre2-vectors.cpp
#include <cstdio>
#include <cstring>
#include <cstdint>
#include <string>
#include <vector>
#include "libre2_imp/processing/activation.hpp"

using namespace libre2_processing;

static std::uint32_t bits_of(float value) {
    std::uint32_t out;
    std::memcpy(&out, &value, sizeof(out));
    return out;
}

int main(int argc, char **argv) {
    if (argc < 2) {
        std::fprintf(stderr, "usage: %s <fram.hex>\n", argv[0]);
        return 2;
    }
    std::FILE *file = std::fopen(argv[1], "r");
    if (!file) {
        std::fprintf(stderr, "cannot open %s\n", argv[1]);
        return 2;
    }
    Fram fram{};
    for (std::size_t i = 0; i < fram.size(); ++i) {
        unsigned value = 0;
        if (std::fscanf(file, "%2x", &value) != 1) {
            std::fprintf(stderr, "short frame at byte %zu\n", i);
            return 2;
        }
        fram[i] = std::uint8_t(value);
    }
    std::fclose(file);

    const auto payload = decode_nfc_payload(fram);
    const auto initial = make_initial_state_eu(fram);
    if (!initial.accepted) {
        std::printf("REJECTED initial\n");
        return 1;
    }
    const std::uint32_t now = 1800000000u;
    const std::uint32_t start = estimate_activation_start_eu(fram, now);
    const std::int32_t day = activation_day_from_start(start);
    const auto activated = activation_complete_eu(initial.state, day, start);
    if (!activated.accepted) {
        std::printf("REJECTED activation\n");
        return 1;
    }
    const std::uint32_t timestamp = start + 240u * 60u;
    const auto processed = process_active_nfc(fram, activated.state, timestamp);
    if (!processed.accepted) {
        std::printf("REJECTED scan\n");
        return 1;
    }
    const auto &n = processed.numeric;
    std::printf(
        "glucose=%u secondary=%u quality=%u rate_hundredths=%d arrow=%u range=%u temperature=%u"
        " history_count=%u filtered=%u reported=%u computed=%u points=",
        unsigned(n.glucose), unsigned(n.secondary_glucose), unsigned(n.quality),
        int(n.rate_hundredths), unsigned(n.arrow), unsigned(n.range_category),
        unsigned(n.temperature_tenths), unsigned(n.history_count),
        bits_of(n.current.filtered_glucose), bits_of(n.reported_glucose), unsigned(payload.fram_age));
    for (std::size_t i = 0; i < 31; ++i) {
        const auto &p = n.state.history[i];
        std::printf("%s%u:%u:%u", i ? "," : "", unsigned(p.minute), unsigned(p.glucose), unsigned(p.quality));
    }
    std::printf("\n");
    return 0;
}
