#!/usr/bin/env python3
"""Generate a synthetic, deterministic Libre 2 NFC frame for the differential harness.

The frame is made up entirely of invented values; it carries no data from a real sensor.
Usage: make-synthetic-fram.py [output.hex] [--age N] [--factory-index N] [--patch-type HH]
                              [--adc N] [--phase N]

Layout (see libre2_imp/processing/nfc_payload.hpp):
  0..23    chunk 0, uint16 CRC at 0 over bytes 2..23
  24..319  chunk 1, uint16 CRC at 24 over bytes 26..319
  320..343 chunk 2, uint16 CRC at 320 over bytes 322..343
"""
import argparse

ADC_LOWER = 80
PATCH_TYPE = 0x31
FACTORY_DAY = 6000
CORRECTION_CODE = 3
ADC_UPPER = 200
TEMPERATURE_REFERENCE = 1000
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


def build(age: int, factory_index: int, patch_type: int, adc: int, phase: int) -> bytes:
    fram = bytearray(344)
    word2 = (factory_index << 3) | (CORRECTION_CODE & 7)
    fram[2] = word2 & 0xFF
    fram[3] = (word2 >> 8) & 0xFF
    fram[4] = phase
    fram[26] = age % 16             # trend pointer
    fram[27] = ((age - 2) // 15) % 32
    fram[0x142] = patch_type
    fram[0x144] = FACTORY_DAY & 0xFF
    fram[0x145] = (FACTORY_DAY >> 8) & 0xFF
    fram[0x146] = age & 0xFF        # footer age
    fram[0x147] = (age >> 8) & 0xFF
    fram[0x14E] = 13                # average delta
    fram[0x14F] = 38                # peak delta
    reference = TEMPERATURE_REFERENCE
    fram[0x150] = ADC_LOWER
    fram[0x151] = ADC_UPPER & 0xFF
    fram[0x152] = (ADC_UPPER >> 8) & 0x3F
    fram[0x156] = (reference & 0xF) << 4
    fram[0x157] = (reference >> 4) & 0xFF
    fram[316] = age & 0xFF
    fram[317] = (age >> 8) & 0xFF
    for i in range(16):
        fram[28 + 6 * i:34 + 6 * i] = record(adc + i, THERMISTOR_NUMERATOR)
    for i in range(32):
        fram[124 + 6 * i:130 + 6 * i] = record(adc + i, THERMISTOR_NUMERATOR)
    for start, end in ((0, 24), (24, 320), (320, 344)):
        fram[start:start + 2] = crc(bytes(fram[start + 2:end])).to_bytes(2, "little")
    return bytes(fram)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("output", nargs="?", help="write the hex here instead of stdout")
    parser.add_argument("--age", type=int, default=240)
    parser.add_argument("--factory-index", type=int, default=512)
    parser.add_argument("--patch-type", type=lambda v: int(v, 16), default=PATCH_TYPE)
    parser.add_argument("--adc", type=int, default=120)
    parser.add_argument("--phase", type=int, default=2)
    args = parser.parse_args()
    text = build(args.age, args.factory_index, args.patch_type, args.adc, args.phase).hex()
    if args.output:
        open(args.output, "w", encoding="ascii").write(text + "\n")
    else:
        print(text)


if __name__ == "__main__":
    main()
