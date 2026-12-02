#!/usr/bin/env python3
"""Differential check: Kotlin port versus the upstream C++ libre2_imp, same synthetic frame.

Usage:
  diff-reference.py --upstream <JugglucoNG checkout at d54709218> [--fram <hex>]

The upstream tree must contain Common/src/main/cpp/libre2_imp (backend and processing). The
script compiles tools/reference/libre2-vectors.cpp against those headers, runs it, runs
:plugins:source:libre2:jvmTest and compares the CANONICAL line.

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


def reference_line(upstream: Path, fram: Path) -> str:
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
        return subprocess.run([str(binary), str(fram)], check=True, capture_output=True, text=True).stdout.strip()


def kotlin_line() -> str:
    report = module / "build/libre2-canonical.txt"
    if report.exists():
        report.unlink()
    subprocess.run(
        ["./gradlew", ":plugins:source:libre2:jvmTest", "--configure-on-demand", "--rerun", "-q",
         "--tests", "app.aaps.plugins.source.libre2.Libre2SyntheticPipelineTest"],
        cwd=repository, check=True, capture_output=True, text=True,
    )
    if not report.is_file():
        sys.exit("the Kotlin test wrote no canonical line")
    return report.read_text().strip()


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--upstream", required=True, type=Path, help="JugglucoNG tree at d54709218")
    parser.add_argument("--fram", type=Path, default=module / "src/jvmTest/resources/fram-synthetic-1.hex")
    args = parser.parse_args()

    expected = reference_line(args.upstream, args.fram)
    actual = kotlin_line()
    if expected == actual:
        print("MATCH")
        print(actual)
        return
    print("MISMATCH")
    for name, left, right in (("C++", expected, actual), ("Kotlin", actual, expected)):
        fields = left.split(" ")
        other = dict(f.split("=", 1) for f in right.split(" ") if "=" in f)
        for field in fields:
            key, _, value = field.partition("=")
            if other.get(key) != value:
                print(f"  {name} {key}: {value} != {other.get(key)}")
    sys.exit(1)


if __name__ == "__main__":
    main()
