#!/usr/bin/env python3
"""Stands in for XREAL One glasses (docs/XREAL-PROTOCOL.md): the control and the sensor port, with a
head that moves. For the debug build's diag `xreal:sim`, to try the app without the glasses:

    python tools/xreal-sim/server.py [--motion still|yaw|pitch|roll] [--mute] [--refuse] [--drop <s>]
                                     [--silent <s>] [--spike] [--keep-inches] [--panel-diagonal]
    adb reverse tcp:52999 tcp:52999
    adb reverse tcp:52998 tcp:52998
    adb shell am broadcast ... --es check xreal:sim      # or xreal:sim:1s

Screen distance follows the 1S menu: 1 to 10 whole metres, encoded as float32.
The simulated diagonal uses 32.2 inches per metre at a size factor of 1 by default.
With --panel-diagonal it models the 450-inch reading at 9 metres and factor 1.30.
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
NAMES = {
    0x271C: "brightness", 0x2727: "lens tint", 0x2822: "input mode",
    0x2827: "recenter",
    0x282C: "spatial mode", 0x289E: "screen size factor", 0x28A1: "distance (m)", 0x28A7: "stabilizer",
    0x28B9: "read diagonal (inches)",
}
# Compare the settings against float32 endpoints, including 0.35 rounded down on the wire.
FOV_MIN, FOV_MAX = struct.unpack("<ff", struct.pack("<ff", 0.35, 1.30))
ANCHOR, FOLLOW = 0, 1
mode = FOLLOW
stabilizer = 1
brightness = 5
tint = 0
size_factor = 0.95
distance_m = 4.0
settings_lock = threading.Lock()


def brightness_count():
    return 14 if mode == FOLLOW and not stabilizer else 10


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


REFUSED = b"\x08" + varint(10001)


def setting(message, payload, refuse, keep_inches=False, panel_diagonal=False):
    global mode, stabilizer, brightness, tint, size_factor, distance_m
    if payload == b"\x18\x00":
        if message in TEXT:
            text = TEXT[message].encode()
            return b"\x12" + varint(len(text)) + text
        if message in (0x289D, 0x28A0):
            return b"\x15" + struct.pack("<f", size_factor if message == 0x289D else distance_m)
        if message == 0x28B9:
            inches_per_metre = 500.0 / 13.0 if panel_diagonal else 32.2
            return b"\x15" + struct.pack("<f", inches_per_metre * distance_m * size_factor)
        readings = {0x28B5: mode, 0x28A6: stabilizer,
                    0x271A: brightness_count(), 0x271B: brightness, 0x2726: tint}
        if message in readings:
            level = readings[message]
            return b"\x10" + varint(level) if level else b""
        return REFUSED
    if refuse:
        return REFUSED
    if message == 0x2827:
        # One-shot action. The simulated IMU describes the head, not the screen's orientation.
        return b"" if payload == b"\x1a\x00" else REFUSED
    if message in (0x289E, 0x28A1):
        if len(payload) != 7 or payload[:3] != b"\x1a\x05\x0d":
            return REFUSED
        value, = struct.unpack("<f", payload[3:])
        if not math.isfinite(value):
            return REFUSED
        if message == 0x289E and FOV_MIN <= value <= FOV_MAX:
            size_factor = value
        elif message == 0x28A1 and 1.0 <= value <= 10.0 and value.is_integer():
            if keep_inches:
                # A distance change can push readback outside the size setter's limits.
                size_factor *= distance_m / value
            distance_m = value
        else:
            return REFUSED
        return b""
    if len(payload) != 4 or payload[:3] != b"\x1a\x02\x08":
        return REFUSED
    value = payload[3]
    choices = {0x2822: (0, 1), 0x282C: (ANCHOR, FOLLOW), 0x28A7: (0, 1),
               0x271C: range(brightness_count()), 0x2727: (0, 1, 2)}
    if value not in choices.get(message, ()):
        return REFUSED
    if message == 0x282C:
        mode = value
    elif message == 0x28A7:
        # Exercise the firmware behavior where changing stabilization also selects Follow.
        mode, stabilizer = FOLLOW, value
    elif message == 0x271C:
        brightness = value
    elif message == 0x2727:
        tint = value
    brightness = min(brightness, brightness_count() - 1)
    return b""


def control(s, args):
    began = time.perf_counter()
    mute, silent = getattr(args, "mute", False), getattr(args, "silent", 0)
    refuse = getattr(args, "refuse", False)
    keep_inches = getattr(args, "keep_inches", False)
    panel_diagonal = getattr(args, "panel_diagonal", False)
    while True:
        message, length = struct.unpack(">HI", exact(s, 6))
        if not 4 <= length <= 4096:
            raise ConnectionError(f"invalid control length {length}")
        body = exact(s, length)
        transaction = struct.unpack(">I", body[:4])[0] & 0x7FFFFFFF
        if mute or (silent and time.perf_counter() - began > silent):
            print(f"control 0x{message:04x}: not answered")
            continue
        with settings_lock:
            inner = setting(message, body[4:], refuse, keep_inches, panel_diagonal)
        detail = ""
        if inner == REFUSED:
            detail = " refused"
        elif len(body) == 8:
            detail = f" = {body[7]}"
        elif len(body) == 11:
            detail = f" = {struct.unpack_from('<f', body, 7)[0]:g}"
        print(f"control 0x{message:04x} {NAMES.get(message, 'read')}{detail}")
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
    p.add_argument("--keep-inches", action="store_true", help="preserve the screen diagonal when changing distance")
    p.add_argument("--panel-diagonal", action="store_true", help="simulate 1S diagonal readback up to 500 inches")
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
