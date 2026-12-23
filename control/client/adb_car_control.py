#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Standalone ADB car-control client.

Pushes/uses adb-car-control.jar on the head unit and runs it as uid 2000 (adb shell)
through Android's app_process. No Android app / root / car-manager package is required.

Examples:
  python adb_car_control.py deploy
  python adb_car_control.py get 0x0200000A --area 16
  python adb_car_control.py setint 0x0C000023 30
  python adb_car_control.py setfloat 0x0200000A 17.0 --area 16
  python adb_car_control.py acstep 0.5 0 16 64
  python adb_car_control.py seatmem 1 16

Only the Python standard library and Android platform-tools `adb` are required.
"""
import argparse
import os
import shlex
import subprocess
import sys

CLASS = "adbcar.CarPropertyCtl"
DEFAULT_JAR = "/data/local/tmp/adb-car-control.jar"
LOCAL_JAR = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                         "dist", "adb-car-control.jar")


def run_cmd(argv, capture=False):
    print("+ " + " ".join(shlex.quote(a) for a in argv), file=sys.stderr)
    if capture:
        return subprocess.check_output(argv, text=True, errors="replace")
    return subprocess.run(argv).returncode


def adb_prefix(args):
    p = [args.adb]
    if args.serial:
        p += ["-s", args.serial]
    return p


def helper_argv(args, helper_args):
    inner = " ".join(shlex.quote(x) for x in
                     ["app_process", "-Djava.class.path=" + args.jar, "/system/bin", CLASS] + helper_args)
    return adb_prefix(args) + ["shell", inner]


def run_helper(args, helper_args):
    return subprocess.run(helper_argv(args, helper_args)).returncode


def main(argv=None):
    ap = argparse.ArgumentParser(
        description="ADB vehicle property control for Chery SA8295 (uid 2000, no root).")
    ap.add_argument("--adb", default=os.environ.get("ADB", "adb"), help="adb executable (default: adb)")
    ap.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL"),
                    help="adb serial / -s value (optional; useful with several devices)")
    ap.add_argument("--jar", default=DEFAULT_JAR, help="remote jar path on the head unit")
    sub = ap.add_subparsers(dest="cmd", required=True)

    p = sub.add_parser("deploy", help="push adb-car-control.jar to /data/local/tmp")
    p.add_argument("--file", default=LOCAL_JAR, help="local jar (default: dist/adb-car-control.jar)")
    p.add_argument("--jar-remote", default=None, help="remote path (overrides --jar)")

    p = sub.add_parser("get", help="read one vehicle property")
    p.add_argument("spec", help="property id: 0x0200000A or decimal")
    p.add_argument("--area", type=int, default=0)

    p = sub.add_parser("setint", help="write an integer vehicle property")
    p.add_argument("spec")
    p.add_argument("value", type=int)
    p.add_argument("--area", type=int, default=0)

    p = sub.add_parser("setfloat", help="write an AC temperature property (HAL raw float)")
    p.add_argument("spec")
    p.add_argument("value")
    p.add_argument("--area", type=int, default=0)

    sub.add_parser("getall-audio", help="read the audio DSP property set")

    p = sub.add_parser("acstep", help="read current AC temp, add delta C, write same target to areas")
    p.add_argument("delta", help="temperature delta in C, e.g. 0.5 or -0.5")
    p.add_argument("isreev", choices=["0", "1"])
    p.add_argument("areas", nargs="+", help="16=driver 64=passenger 1792=rear")

    p = sub.add_parser("seatmem", help="run seat-memory sequence (slot 1-3, area 16 or 64)")
    p.add_argument("slot")
    p.add_argument("area", choices=["16", "64"])

    p = sub.add_parser("raw", help="pass remaining arguments directly to adbcar.CarPropertyCtl")
    p.add_argument("rest", nargs=argparse.REMAINDER)

    args = ap.parse_args(argv)

    if args.cmd == "deploy":
        remote = args.jar_remote or args.jar
        if not os.path.isfile(args.file):
            print("jar not found: " + args.file, file=sys.stderr)
            return 2
        return run_cmd(adb_prefix(args) + ["push", args.file, remote])

    if args.cmd == "get":
        h = ["--get", args.spec] + (["--area", str(args.area)] if args.area else [])
        return run_helper(args, h)
    if args.cmd == "setint":
        h = ["--setint", args.spec, str(args.value)] + (["--area", str(args.area)] if args.area else [])
        return run_helper(args, h)
    if args.cmd == "setfloat":
        h = ["--setfloat", args.spec, args.value] + (["--area", str(args.area)] if args.area else [])
        return run_helper(args, h)
    if args.cmd == "getall-audio":
        return run_helper(args, ["--getall-audio"])
    if args.cmd == "acstep":
        return run_helper(args, ["--acstep", args.delta, args.isreev] + args.areas)
    if args.cmd == "seatmem":
        return run_helper(args, ["--seatmem", args.slot, "--area", args.area])
    if args.cmd == "raw":
        rest = list(args.rest)
        if rest and rest[0] == "--":
            rest = rest[1:]
        return run_helper(args, rest)
    return 2


if __name__ == "__main__":
    sys.exit(main())
