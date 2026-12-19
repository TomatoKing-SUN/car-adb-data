#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""独立版 CarAdbBridge 的 PC 客户端（标准库，无第三方依赖）。

前置：
  1) 车机上已启动独立桥（见 README）：
       adb shell "nohup app_process -Djava.class.path=/data/local/tmp/car-adb-bridge.jar \
           /system/bin caradb.CarAdbBridge 23999 /data/local/tmp/vehicle_properties.json \
           >/data/local/tmp/car_bridge.log 2>&1 &"
  2) adb forward tcp:23999 tcp:23999
  3) 车机内可直接连 127.0.0.1:23999，无需 adb forward。

用法：
  python car_adb_client.py all                       # 读取全部属性 -> 打印统计
  python car_adb_client.py all --out all.txt         # 保存原始行
  python car_adb_client.py readable
  python car_adb_client.py get 0x6700037E            # 单条读取
  python car_adb_client.py get ID_POWER_SOC
  python car_adb_client.py sub ID_DRV_INFO_SPEED_INFO speed 10
"""
import argparse
import socket
import sys
import time

DEFAULT_PORT = 23999


class Reader:
    def __init__(self, sock):
        self.sock = sock
        self.buf = b""
        self.eof = False

    def readline(self, timeout):
        """返回行文本；超时返回 ''；连接关闭返回 None。"""
        deadline = time.time() + timeout
        while True:
            i = self.buf.find(b"\n")
            if i >= 0:
                line = self.buf[:i]
                self.buf = self.buf[i + 1:]
                return line.decode("utf-8", "replace").rstrip("\r")
            if self.eof:
                if self.buf:
                    line, self.buf = self.buf, b""
                    return line.decode("utf-8", "replace").rstrip("\r")
                return None
            remain = deadline - time.time()
            if remain <= 0:
                return ""
            self.sock.settimeout(min(0.25, max(0.02, remain)))
            try:
                data = self.sock.recv(65536)
            except socket.timeout:
                continue
            except OSError:
                data = b""
            if not data:
                self.eof = True
            else:
                self.buf += data


def collect(reader, stop_line, timeout, save=None):
    lines = []
    deadline = time.time() + timeout
    while time.time() < deadline:
        line = reader.readline(0.5)
        if line is None:
            break
        if line == "":
            continue
        lines.append(line)
        if save is not None:
            save.write(line + "\n")
        if stop_line is not None and line.strip() == stop_line:
            break
    return lines


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=DEFAULT_PORT)
    sub = ap.add_subparsers(dest="cmd", required=True)

    p = sub.add_parser("all", help="读取全部属性")
    p.add_argument("--out", default="")
    p.add_argument("--timeout", type=float, default=60.0)

    p = sub.add_parser("readable", help="仅读取 catalog 中 readable=true 属性")
    p.add_argument("--out", default="")
    p.add_argument("--timeout", type=float, default=60.0)

    p = sub.add_parser("get", help="单条读取")
    p.add_argument("spec")

    p = sub.add_parser("sub", help="订阅属性变化")
    p.add_argument("spec")
    p.add_argument("key")
    p.add_argument("--rate", type=float, default=1.0)
    p.add_argument("--seconds", type=float, default=10.0)

    a = ap.parse_args()
    sock = socket.create_connection((a.host, a.port), timeout=5)
    r = Reader(sock)
    out = None
    try:
        if a.cmd in ("all", "readable"):
            if a.out:
                out = open(a.out, "w", encoding="utf-8")
            sock.sendall((("ALL" if a.cmd == "all" else "ALL_READABLE") + "\n").encode())
            t0 = time.time()
            lines = collect(r, "END", a.timeout, save=out)
            k = [x for x in lines if x.startswith("K ")]
            print("lines=%d K=%d elapsed=%.2fs" % (len(lines), len(k), time.time() - t0))
            for x in k[:12]:
                print(x)
            print("...")
            for x in k[-5:]:
                print(x)
        elif a.cmd == "get":
            sock.sendall(("GET " + a.spec + "\n").encode())
            line = r.readline(5.0)
            print(line if line is not None else "connection closed")
        elif a.cmd == "sub":
            sock.sendall(("SUB %s %s %s\n" % (a.spec, a.key, a.rate)).encode())
            deadline = time.time() + a.seconds
            while time.time() < deadline:
                line = r.readline(min(0.5, max(0.05, deadline - time.time())))
                if line is None:
                    break
                if line:
                    print(line)
    finally:
        if out is not None:
            out.close()
        try:
            sock.close()
        except Exception:
            pass


if __name__ == "__main__":
    sys.exit(main())
