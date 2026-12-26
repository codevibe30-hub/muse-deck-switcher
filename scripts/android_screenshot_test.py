#!/usr/bin/env python3
"""Screenshot UI NYATA Muse Deck di emulator (bukan mockup).

Alur: install baru -> pilih Bahasa Indonesia -> tour 5 langkah
(screenshot tiap langkah) -> halaman akun (gugus floating vertikal
Dashboard/Switch/Muat ulang, tanpa bar bawah) -> ketuk ikon
Dashboard -> dashboard -> scroll ke Menu Cepat (Monitor/Sesi/
Pengaturan berikon) -> Monitor -> kembali -> drag gugus floating
ke posisi lain -> ketuk Switch (popup Pilih akun).
Screenshot disimpan ke emulator-artifacts/ sebagai artifact.
"""
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PKG = os.environ.get("MUSEDECK_PKG", "com.kuro.musedeckswitcher.debug")
APK = sys.argv[1] if len(sys.argv) > 1 else ""
OUT = os.path.join(os.getcwd(), "emulator-artifacts")
os.makedirs(OUT, exist_ok=True)
step_no = 0


def adb(*args, timeout=120, binary=False):
    result = subprocess.run(["adb", *args], capture_output=True,
                            timeout=timeout)
    return result.stdout if binary else result.stdout.decode(
        "utf-8", "replace")


def screenshot(name):
    global step_no
    step_no += 1
    path = os.path.join(OUT, f"{step_no:02d}-{name}.png")
    data = adb("exec-out", "screencap", "-p", binary=True)
    with open(path, "wb") as f:
        f.write(data)
    print(f"[shot] {path} ({len(data)} bytes)", flush=True)


def dump_ui():
    adb("shell", "uiautomator", "dump", "/sdcard/window_dump.xml",
        timeout=60)
    return adb("exec-out", "cat", "/sdcard/window_dump.xml")


def nodes(xml):
    try:
        return list(ET.fromstring(xml).iter("node"))
    except ET.ParseError:
        return []


def find(xml, text=None, contains=None, desc=None):
    for n in nodes(xml):
        t, d = n.get("text", ""), n.get("content-desc", "")
        if text is not None and t.lower() != text.lower():
            continue
        if contains is not None and contains not in t:
            continue
        if desc is not None and d.lower() != desc.lower():
            continue
        return n
    return None


def center(node):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]",
                 node.get("bounds", ""))
    assert m, f"node tanpa bounds: {node.attrib}"
    x1, y1, x2, y2 = map(int, m.groups())
    return (x1 + x2) // 2, (y1 + y2) // 2


def wait_for(label, timeout=60, **kw):
    deadline = time.time() + timeout
    while time.time() < deadline:
        node = find(dump_ui(), **kw)
        if node is not None:
            print(f"[ok] {label}", flush=True)
            return node
        time.sleep(1.5)
    screenshot(f"FAIL-{label}")
    raise AssertionError(f"timeout menunggu {label}")


def tap(node):
    x, y = center(node)
    print(f"[tap] ({x},{y}) text={node.get('text')!r} "
          f"desc={node.get('content-desc')!r}", flush=True)
    adb("shell", "input", "tap", str(x), str(y))
    time.sleep(1.5)


def swipe(x1, y1, x2, y2, ms=600):
    adb("shell", "input", "swipe", str(x1), str(y1), str(x2),
        str(y2), str(ms))
    time.sleep(1.5)


def main():
    if APK:
        print(adb("install", "-r", APK), flush=True)
    adb("shell", "pm", "clear", PKG)
    time.sleep(10)
    adb("shell", "am", "start", "-n",
        f"{PKG}/com.musedeck.app.MainActivity",
        "--ez", "musedeck_test_no_home", "true")
    time.sleep(5)
    screenshot("awal")
    # Onboarding bisa tampil atau tidak (bahasa/tour/izin
    # notifikasi): tangani yang muncul, jangan wajibkan.
    for _ in range(12):
        xml = dump_ui()
        if find(xml, text="Bahasa Indonesia") is not None:
            tap(find(xml, text="Bahasa Indonesia"))
        elif find(xml, text="Allow") is not None:
            tap(find(xml, text="Allow"))
        elif find(xml, contains="Langkah ") is not None:
            screenshot("tour")
            node = find(xml, text="Selesai") or find(xml, text="Lanjut")
            if node is None:
                break
            tap(node)
        else:
            break
        time.sleep(1)
    # Cold start langsung dashboard; gugus floating vertikal
    # Dashboard/Switch/Muat ulang, tanpa bar bawah.
    wait_for("ikon Dashboard", desc="Dashboard")
    wait_for("ikon Switch", desc="Switch")
    wait_for("ikon Muat ulang", desc="Muat ulang")
    screenshot("dashboard-floating")
    for _ in range(10):
        if find(dump_ui(), text="Monitor") is not None:
            break
        swipe(400, 1600, 400, 800, ms=400)
    wait_for("Menu Cepat", text="Menu Cepat")
    for item in ("Monitor", "Sesi", "Pengaturan", "Proxy/VPN",
                 "Repo/Skill", "Sync Project"):
        wait_for(f"Menu Cepat {item}", text=item)
    screenshot("dashboard-menu-cepat")
    tap(wait_for("Monitor", text="Monitor"))
    screenshot("monitor")
    # Ikon Dashboard: ke tab Dashboard, ketuk lagi menutup ke
    # halaman akun.
    tap(wait_for("Dashboard lagi", desc="Dashboard"))
    time.sleep(1)
    tap(wait_for("tutup Dashboard", desc="Dashboard"))
    screenshot("halaman-akun")
    # Drag gugus floating ke kiri-atas: posisi harus pindah,
    # klik tidak terpicu (popup Switch tidak terbuka).
    node = wait_for("gugus untuk drag", desc="Switch")
    x, y = center(node)
    swipe(x, y, 160, 500, ms=900)
    screenshot("floating-sesudah-drag")
    moved = wait_for("gugus sesudah drag", desc="Switch")
    mx, my = center(moved)
    assert abs(mx - x) > 200 and abs(my - y) > 200, \
        f"gugus tidak pindah: ({x},{y}) -> ({mx},{my})"
    print(f"[ok] gugus pindah ({x},{y}) -> ({mx},{my})", flush=True)
    assert find(dump_ui(), text="Pilih akun") is None, \
        "drag memicu klik Switch"
    # Ketuk Switch sesudah drag tetap berfungsi.
    tap(wait_for("Switch sesudah drag", desc="Switch"))
    wait_for("popup Pilih akun", text="Pilih akun")
    screenshot("popup-switch")
    print("[ok] screenshot UI nyata selesai", flush=True)


if __name__ == "__main__":
    try:
        main()
    except Exception as e:
        print(f"SCREENSHOT TEST GAGAL: {e}", flush=True)
        try:
            screenshot("gagal")
        except Exception:
            pass
        sys.exit(1)
