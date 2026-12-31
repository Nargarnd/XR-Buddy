#!/usr/bin/env python3
"""Stands in for XREAL One glasses (docs/XREAL-PROTOCOL.md): the control and the sensor port, with a
head that moves. For the debug build's diag `xreal:sim`, to try the app without the glasses:

    python tools/xreal-sim/server.py [--motion still|yaw|pitch|roll] [--mute] [--refuse] [--drop <s>]
                                     [--silent <s>] [--spike]
    adb reverse tcp:52999 tcp:52999
    adb reverse tcp:52998 tcp:52998
    adb shell am broadcast ... --es check xreal:sim

Needs Python 3.9, no packages. What it sends follows the protocol document, not real glasses: that
the app works with it does not show that it works with a pair.
"""
import argparse
import json
import math
import socket
import struct
import threading
import time

TILT = math.radians(-35.6)  # the sensor against the picture
G = 9.80665
RATE = 1000
BIAS = (-0.0044, -0.0017, -0.0014)
# Unlike a serial number on purpose.
CONFIG = json.dumps({
    "FSN": "SIMULATED",
    "glasses_version": 8,
    "IMU": {"num_of_imus": 1, "device_1": {
        "accel_bias": [0.01, 0.01, 0.01],
        "gyro_bias_temp_data": [{"bias": list(BIAS), "temp": 25.0}, {"bias": list(BIAS), "temp": 45.0}],
    }},
    "display": {
        "target_type": "IMU", "resolution": [1920, 1080],
        "target_q_left_display": [math.sin(TILT / 2), 0, 0, math.cos(TILT / 2)],
        "target_q_right_display": [math.sin(TILT / 2), 0, 0, math.cos(TILT / 2)],
        "k_left_display": [2300, 0, 960, 0, 2300, 540, 0, 0, 1],
        "k_right_display": [2300, 0, 960, 0, 2300, 540, 0, 0, 1],
    },
    "padding": "x" * 200_000,  # the real one is large: its distortion grids
})
TEXT = {0x271D: "SIM.1.0", 0x272D: "SIM.DSP.1", 0x271F: CONFIG}
NAMES = {0x271C: "brightness", 0x2727: "lens tint", 0x2822: "input mode", 0x28A7: "stabilizer"}
stabilizer = 1


def varint(v):
    out = bytearray()
    while v > 0x7F:
        out.append(v & 0x7F | 0x80)
        v >>= 7
    out.append(v)
    return bytes(out)


def exact(s, n):
    b = bytearray()
    while len(b) < n:
        part = s.recv(n - len(b))
        if not part:
            raise ConnectionError("closed")
        b += part
    return bytes(b)


def control(s, args):
    global stabilizer
    began = time.perf_counter()
    while True:
        message, length = struct.unpack(">HI", exact(s, 6))
        body = exact(s, length)
        transaction = struct.unpack(">I", body[:4])[0] & 0x7FFFFFFF
        value = body[7] if body[4] == 0x1A else None
        if args.mute or (args.silent and time.perf_counter() - began > args.silent):
            print(f"control 0x{message:04x}: not answered")
            continue
        if message in TEXT:
            text = TEXT[message].encode()
            inner = b"\x12" + varint(len(text)) + text
        elif message == 0x28A6:
            inner = b"\x10\x01" if stabilizer else b""
        elif args.refuse:
            inner = b"\x08" + varint(10001)
        else:
            inner = b""
            if message == 0x28A7:
                stabilizer = value
        print(f"control 0x{message:04x} {NAMES.get(message, 'read')}" + ("" if value is None else f" = {value}"))
        reply = struct.pack(">I", transaction) + b"\x22" + varint(len(inner)) + inner
        # Something nobody asked for first, as the glasses do.
        s.sendall(struct.pack(">HI", 0x278A, 8) + bytes(8) + struct.pack(">HI", message, len(reply)) + reply)


def sensor(s, args):
    """1000 reports a second. The head turns about one axis of the app's frame (x right, y up, z back)."""
    axis = {"yaw": 1, "pitch": 0, "roll": 2}.get(args.motion)
    amplitude, period = math.radians(20), 6.0
    began = time.perf_counter()
    n = 0
    c, d = math.cos(TILT), math.sin(TILT)
    while True:
        if args.drop and n > args.drop * RATE:
            print("sensor: dropped")
            return
        block = bytearray()
        for _ in range(10):
            t = n / RATE
            angle = rate = 0.0
            if axis is not None:
                angle = amplitude * math.sin(2 * math.pi * t / period)
                rate = amplitude * 2 * math.pi / period * math.cos(2 * math.pi * t / period)
            gyro = [0.0, 0.0, 0.0]
            if axis is not None:
                gyro[axis] = rate
            up = [0.0, 1.0, 0.0]
            if axis == 0:
                up = [0.0, math.cos(angle), -math.sin(angle)]
            elif axis == 2:
                up = [math.sin(angle), math.cos(angle), 0.0]

            def to_sensor(v):
                x, y, z = v[0], -v[1], -v[2]  # the app's frame to the picture's
                return x, c * y - d * z, d * y + c * z
            g = [a + b for a, b in zip(to_sensor(gyro), BIAS)]
            a = [G * v + 0.01 for v in to_sensor(up)]
            if args.spike and n % 500 == 250:
                g[1] = 1e6
            body = struct.pack("<QQQI10fB3s", 0, 5_000_000_000 + n * 1_000_000, 0, 0x0B, *g, *a, 0, 0, 0, 31.0, 2, (n & 0xFFFFFF).to_bytes(3, "little"))
            block += struct.pack(">HI", 0x2836, 128) + body.ljust(128, b"\0")
            if n % 5 == 0:
                body = struct.pack("<QQQI10fB3s", 0, 5_000_000_000 + n * 1_000_000, 0, 0x04, 0, 0, 0, 0, 0, 0, 20, -10, 25, 31.0, 2, b"\0\0\0")
                block += struct.pack(">HI", 0x2836, 128) + body.ljust(128, b"\0")
            n += 1
        s.sendall(block)
        ahead = n / RATE - (time.perf_counter() - began)
        if ahead > 0:
            time.sleep(ahead)


def serve(port, handler, args):
    with socket.create_server((args.bind, port)) as server:
        while True:
            s, _ = server.accept()
            s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            print(f"port {port}: connected")

            def run(s=s):
                with s:
                    try:
                        handler(s, args)
                    except OSError as e:
                        print(f"port {port}: {e}")
            threading.Thread(target=run, daemon=True).start()


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--motion", choices=["still", "yaw", "pitch", "roll"], default="yaw")
    p.add_argument("--mute", action="store_true", help="answer no control request")
    p.add_argument("--refuse", action="store_true", help="refuse every setting")
    p.add_argument("--drop", type=float, default=0, help="end each sensor connection after this many seconds")
    p.add_argument("--silent", type=float, default=0, help="answer nothing more on a control connection this old, and keep it open")
    p.add_argument("--spike", action="store_true", help="twice a second, a gyroscope value that is impossible")
    p.add_argument("--bind", default="127.0.0.1")
    args = p.parse_args()
    threading.Thread(target=serve, args=(52999, control, args), daemon=True).start()
    print("simulated XREAL One: control 52999, sensor 52998")
    serve(52998, sensor, args)


if __name__ == "__main__":
    main()
