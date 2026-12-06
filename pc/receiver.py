"""
Phone Wheel - PC receiver (Windows)

Phone se steering / gas / brake / buttons leta hai aur PC pe ek
Xbox 360 controller ban jata hai. Forza aur baqi games isay normal
controller samajhti hain.

Phone aur PC ka ek hi WiFi pe hona zaroori NAHI:
  - USB cable + phone mein "USB tethering" ON   (sab se behtar, lag nahi)
  - ya PC ko phone ke Hotspot se jor do
  - ya dono ek hi WiFi pe
"""

import os
import socket
import struct
import sys
import time

PORT = 5555

BITS = None  # filled after vgamepad import


def local_ips():
    ips = set()
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ips.add(info[4][0])
    except Exception:
        pass
    return sorted(i for i in ips if not i.startswith("127."))


def install_driver_hint(vg_module):
    print()
    print("  Controller driver (ViGEmBus) install nahi hai.")
    msi = None
    if vg_module is not None:
        base = os.path.dirname(vg_module.__file__)
        cand = os.path.join(base, "win", "vigem", "install", "x64", "ViGEmBusSetup_x64.msi")
        if os.path.exists(cand):
            msi = cand
    if msi:
        print("  Installer khul raha hai - 'Next' dabate jao, phir ye program dobara chalao.")
        try:
            os.startfile(msi)
        except Exception as e:
            print("  Installer khud nahi khula:", e)
            print("  Yahan se chalao:", msi)
    else:
        print("  Yahan se download karke install karo:")
        print("  https://github.com/nefarius/ViGEmBus/releases  (ViGEmBus_Setup_x64.exe)")
    input("\n  Enter dabao band karne ke liye...")


def disable_quick_edit():
    """Clicking inside a Windows console pauses the program (QuickEdit).
    A paused receiver = 'disconnect', so switch that off."""
    try:
        import ctypes
        k = ctypes.windll.kernel32
        h = k.GetStdHandle(-10)  # STD_INPUT_HANDLE
        mode = ctypes.c_uint32()
        if k.GetConsoleMode(h, ctypes.byref(mode)):
            k.SetConsoleMode(h, (mode.value & ~0x0040) | 0x0080)  # -QUICK_EDIT, +EXTENDED_FLAGS
    except Exception:
        pass


def main():
    os.system("")  # enable colours / \r on Windows console
    disable_quick_edit()
    print("=" * 60)
    print("  PHONE WHEEL - PC Receiver")
    print("=" * 60)

    vg = None
    try:
        import vgamepad as vg  # noqa
        pad = vg.VX360Gamepad()
    except Exception as e:
        print("  Error:", e)
        install_driver_hint(vg)
        return

    B = vg.XUSB_BUTTON
    bits = [
        (1, B.XUSB_GAMEPAD_A), (2, B.XUSB_GAMEPAD_B), (4, B.XUSB_GAMEPAD_X), (8, B.XUSB_GAMEPAD_Y),
        (16, B.XUSB_GAMEPAD_LEFT_SHOULDER), (32, B.XUSB_GAMEPAD_RIGHT_SHOULDER),
        (64, B.XUSB_GAMEPAD_BACK), (128, B.XUSB_GAMEPAD_START),
        (256, B.XUSB_GAMEPAD_LEFT_THUMB), (512, B.XUSB_GAMEPAD_RIGHT_THUMB),
        (1024, B.XUSB_GAMEPAD_DPAD_UP), (2048, B.XUSB_GAMEPAD_DPAD_DOWN),
        (4096, B.XUSB_GAMEPAD_DPAD_LEFT), (8192, B.XUSB_GAMEPAD_DPAD_RIGHT),
    ]

    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    try:
        sock.bind(("", PORT))
    except OSError as e:
        print("  Port", PORT, "busy hai (shayad receiver pehle se khula hai):", e)
        input("  Enter dabao...")
        return
    try:
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 1 << 20)
    except OSError:
        pass
    sock.settimeout(0.2)

    state = {"phone": None, "last_rumble": 0.0}

    def on_rumble(client, target, large_motor, small_motor, led_number, user_data):
        phone = state["phone"]
        now = time.time()
        if phone is None or now - state["last_rumble"] < 0.05:
            return
        state["last_rumble"] = now
        try:
            sock.sendto(b"RUM" + bytes([large_motor & 255, small_motor & 255]), phone)
        except Exception:
            pass

    try:
        pad.register_notification(callback_function=on_rumble)
    except Exception:
        pass

    print("  Xbox controller ban gaya. Ab phone pe 'Phone Wheel' app kholo.")
    print("  Is PC ke IP:", ", ".join(local_ips()) or "-")
    print("  Windows Firewall pucchay to 'Allow access' dabao (Private aur Public dono).")
    print("  Band karne ke liye ye window band kar do.")
    print("-" * 60)

    last_packet = 0.0
    last_ack = 0.0
    last_print = 0.0
    pressed = 0
    connected = False
    released = False

    while True:
        try:
            data, addr = sock.recvfrom(64)
        except socket.timeout:
            data, addr = None, None
        except OSError:
            # Windows gives this when the phone side goes away; just keep listening
            data, addr = None, None

        now = time.time()

        if data and len(data) >= 20 and data[:4] == b"WHL1":
            steer, gas, brake, btn = struct.unpack("<fffi", data[4:20])
            steer = max(-1.0, min(1.0, steer))
            gas = max(0.0, min(1.0, gas))
            brake = max(0.0, min(1.0, brake))

            if not connected:
                connected = True
                print("\n  Phone connect ho gaya:", addr[0])
            state["phone"] = (addr[0], 5556)
            last_packet = now
            released = False

            pad.left_joystick_float(x_value_float=steer, y_value_float=0.0)
            pad.right_trigger_float(value_float=gas)
            pad.left_trigger_float(value_float=brake)
            if btn != pressed:
                for bit, xb in bits:
                    if btn & bit and not pressed & bit:
                        pad.press_button(button=xb)
                    elif pressed & bit and not btn & bit:
                        pad.release_button(button=xb)
                pressed = btn
            pad.update()

            if now - last_ack > 0.3:
                last_ack = now
                try:
                    sock.sendto(b"ACK", state["phone"])
                except Exception:
                    pass

            if now - last_print > 0.1:
                last_print = now
                n = 21
                pos = int(round((steer + 1) / 2 * (n - 1)))
                bar = "".join("#" if i == pos else ("|" if i == n // 2 else "-") for i in range(n))
                sys.stdout.write("\r  Steer [%s] %+4d%%  Gas %3d%%  Brake %3d%%   " %
                                 (bar, int(steer * 100), int(gas * 100), int(brake * 100)))
                sys.stdout.flush()

        # keep saying hello to the phone even when its packets are late
        if state["phone"] and now - last_ack > 0.3:
            last_ack = now
            try:
                sock.sendto(b"ACK", state["phone"])
            except Exception:
                pass

        gap = now - last_packet
        if connected and gap > 0.6 and not released:
            # short hiccup: let go of gas/brake/buttons for safety, stay connected
            released = True
            pressed = 0
            pad.reset()
            pad.update()
        if connected and gap > 5.0:
            connected = False
            print("\n  Phone ka signal 5 second se band hai. Intezar...")


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        pass
