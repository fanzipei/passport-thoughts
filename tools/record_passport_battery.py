#!/usr/bin/env python3
"""Record Passport battery telemetry through the connected Android companion."""

import argparse
import csv
from datetime import datetime, timezone
from pathlib import Path
import subprocess
import sys


def samples(lines):
    for line in lines:
        parts = line.strip().split()
        if len(parts) != 6 or parts[0] != "sample":
            continue
        try:
            raw, millivolts, displayed, flags, uptime = map(int, parts[1:])
        except ValueError:
            continue
        if 0 <= raw <= 25600 and 2500 <= millivolts <= 4600 and 0 <= displayed <= 100:
            yield uptime, raw, millivolts, displayed, flags & 1, (flags >> 1) & 1


def record(lines, output, phase):
    with output.open("a", encoding="utf-8", newline="") as handle:
        writer = csv.writer(handle)
        if handle.tell() == 0:
            writer.writerow(("received_utc", "phase", "uptime_s", "raw_soc_q8", "voltage_mv",
                             "display_soc_pct", "usb_data_host", "charging_inferred"))
        for sample in samples(lines):
            writer.writerow((datetime.now(timezone.utc).isoformat(timespec="seconds"), phase, *sample))
            handle.flush()


def main():
    parser = argparse.ArgumentParser(
        description="Log Passport battery samples via Android BLE and ADB. Keep the app connected.")
    parser.add_argument("output", type=Path, help="Append samples to this CSV file")
    parser.add_argument("--phase", required=True, choices=("charge", "discharge", "rest"),
                        help="Actual power condition, marked by the operator")
    parser.add_argument("--adb", default="adb", help="Path to adb")
    parser.add_argument("--serial", help="Android ADB device serial")
    parser.add_argument("--stdin", action="store_true", help="Read raw PassportBattery logs from standard input")
    args = parser.parse_args()
    try:
        if args.stdin:
            record(sys.stdin, args.output, args.phase)
            return 0
        cmd = [args.adb]
        if args.serial:
            cmd += ["-s", args.serial]
        with subprocess.Popen(cmd + ["logcat", "-T", "1", "-v", "raw", "-s", "PassportBattery:I"],
                              stdout=subprocess.PIPE, text=True, encoding="utf-8", errors="replace") as process:
            try:
                record(process.stdout, args.output, args.phase)
                return process.wait()
            except KeyboardInterrupt:
                if process.poll() is None:
                    process.terminate()
                raise
    except KeyboardInterrupt:
        return 0


if __name__ == "__main__":
    raise SystemExit(main())
