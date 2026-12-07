#!/usr/bin/env python3
"""Differential check: Kotlin port versus the upstream C++ libre2_imp, same synthetic frames.

Usage:
  diff-reference.py --upstream <JugglucoNG checkout at d54709218> [--fram <hex> ...]

The upstream tree must contain Common/src/main/cpp/libre2_imp (backend and processing). The
script compiles tools/reference/libre2-vectors.cpp against those headers, runs every frame through
both sides and compares the canonical lines field by field.

Requires a host C++20 compiler (CXX, default c++) and a working Gradle build.
"""
import argparse
import os
import shlex
import subprocess
import sys
import tempfile
from pathlib import Path

module = Path(__file__).resolve().parents[1]
repository = module.parents[2]
resources = module / "src/jvmTest/resources"
default_frames = sorted(resources.glob("fram-synthetic-*.hex"))


def reference_lines(upstream: Path, frames: list[Path]) -> list[str]:
    cpp = upstream / "Common/src/main/cpp"
    if not (cpp / "libre2_imp/processing/activation.hpp").is_file():
        sys.exit(f"no libre2_imp headers under {cpp}")
    with tempfile.TemporaryDirectory(prefix="libre2-ref-") as directory:
        binary = Path(directory) / "libre2-vectors"
        subprocess.run(
            shlex.split(os.environ.get("CXX", "c++"))
            + [
                "-std=c++20", "-O1", "-DNOLOG", "-ffp-contract=off",
                "-I", str(cpp), str(module / "tools/reference/libre2-vectors.cpp"), "-o", str(binary),
            ],
            check=True,
        )
        lines = []
        for frame in frames:
            out = subprocess.run([str(binary), str(frame)], check=True, capture_output=True, text=True).stdout.strip()
            lines.append(f"{frame.name} {out}")
        return lines


def kotlin_lines() -> list[str]:
    report = module / "build/libre2-canonical.txt"
    if report.exists():
        report.unlink()
    subprocess.run(
        ["./gradlew", ":plugins:source:libre2:jvmTest", "--configure-on-demand", "--rerun", "-q"],
        cwd=repository, check=True, capture_output=True, text=True,
    )
    if not report.is_file():
        sys.exit("the Kotlin test wrote no canonical line")
    return report.read_text().strip().splitlines()


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--upstream", required=True, type=Path, help="JugglucoNG tree at d54709218")
    parser.add_argument("--fram", type=Path, action="append", help="frame to check (default: every jvmTest resource)")
    args = parser.parse_args()
    frames = args.fram or default_frames
    if not frames:
        sys.exit("no frames to check")

    expected = reference_lines(args.upstream, frames)
    actual = kotlin_lines()
    if expected == actual:
        print("MATCH")
        for line in actual:
            print(line)
        return
    print("MISMATCH")
    for left, right in zip(expected, actual):
        name = left.split(" ", 1)[0]
        fields = left.split(" ")
        other = dict(f.split("=", 1) for f in right.split(" ") if "=" in f)
        for field in fields[1:]:
            key, _, value = field.partition("=")
            if other.get(key) != value:
                print(f"  {name} {key}: C++ {value} != Kotlin {other.get(key)}")
    if len(expected) != len(actual):
        print(f"  different vector count: C++ {len(expected)}, Kotlin {len(actual)}")
    sys.exit(1)


if __name__ == "__main__":
    main()
