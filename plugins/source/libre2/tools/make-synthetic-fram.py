#!/usr/bin/env python3
"""Generate a synthetic, deterministic Libre 2 NFC frame for the differential harness.

The frame is made up entirely of invented values; it carries no data from a real sensor.
Usage: make-synthetic-fram.py [output.hex]

Layout (see libre2_imp/processing/nfc_payload.hpp):
  0..23    chunk 0, uint16 CRC at 0 over bytes 2..23
  24..319  chunk 1, uint16 CRC at 24 over bytes 26..319
  320..343 chunk 2, uint16 CRC at 320 over bytes 322..343
"""
import sys

AGE = 240            # sensor minute
PATCH_TYPE = 0x31    # 15-day Libre 2
FACTORY_INDEX = 512
FACTORY_DAY = 6000
CORRECTION_CODE = 3
ADC_UPPER = 200
ADC_LOWER = 80
TEMPERATURE_REFERENCE = 1000
ADC = 120
THERMISTOR_NUMERATOR = 14


def crc(data: bytes) -> int:
    value = 0xFFFF
    for byte in data:
        value ^= byte
        for _ in range(8):
            value = (value >> 1) ^ (0x8408 if value & 1 else 0)
    reflected = 0
    for _ in range(16):
        reflected = ((reflected << 1) | (value & 1)) & 0xFFFF
        value >>= 1
    return reflected


def record(adc: int, numerator: int) -> bytes:
    bits = adc | (numerator << 26)
    return bits.to_bytes(6, "little")


def build() -> bytes:
    fram = bytearray(344)
    word2 = (FACTORY_INDEX << 3) | (CORRECTION_CODE & 7)
    fram[2] = word2 & 0xFF
    fram[3] = (word2 >> 8) & 0xFF
    fram[4] = 2                     # phase
    fram[26] = AGE % 16             # trend pointer
    fram[27] = ((AGE - 2) // 15) % 32
    fram[0x142] = PATCH_TYPE
    fram[0x144] = FACTORY_DAY & 0xFF
    fram[0x145] = (FACTORY_DAY >> 8) & 0xFF
    fram[0x146] = AGE & 0xFF        # footer age
    fram[0x147] = (AGE >> 8) & 0xFF
    fram[0x14E] = 13                # average delta
    fram[0x14F] = 38                # peak delta
    reference = TEMPERATURE_REFERENCE
    fram[0x150] = ADC_LOWER
    fram[0x151] = ADC_UPPER & 0xFF
    fram[0x152] = (ADC_UPPER >> 8) & 0x3F
    fram[0x154] = 0
    fram[0x156] = (reference & 0xF) << 4
    fram[0x157] = (reference >> 4) & 0xFF
    fram[316] = AGE & 0xFF
    fram[317] = (AGE >> 8) & 0xFF
    for i in range(16):
        fram[28 + 6 * i:34 + 6 * i] = record(ADC + i, THERMISTOR_NUMERATOR)
    for i in range(32):
        fram[124 + 6 * i:130 + 6 * i] = record(ADC + i, THERMISTOR_NUMERATOR)
    for start, end in ((0, 24), (24, 320), (320, 344)):
        fram[start:start + 2] = crc(bytes(fram[start + 2:end])).to_bytes(2, "little")
    return bytes(fram)


def main() -> None:
    fram = build()
    text = fram.hex()
    if len(sys.argv) > 1:
        open(sys.argv[1], "w", encoding="ascii").write(text + "\n")
    else:
        print(text)


if __name__ == "__main__":
    main()
