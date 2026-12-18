# Real CANable USB test on the Android Automotive emulator

Tested on 2026-12-17 with a physical MCS Slcan 2.5 interface, not connected
to a CAN bus. No bus traffic was expected. After the bus-level tests, SLCAN
internal loopback was used to exercise received-frame handling as well.

## Device

- Product: `MCS Slcan 2.5 - Jhoinrch`
- Manufacturer: `ElmueSoft (netcult.ch/elmue)`
- Host VID:PID: `16d0:117e`
- Serial: `3466386030364B07`
- USB composition: CDC-ACM communication interface `02/02/01`, data interface
  `0a` with 64-byte bulk IN and bulk OUT endpoints
- Host kernel: `cdc_acm` bound before passthrough; the emulator detached and
  claimed the device through usbfs.

Screenshots of the result are in
[`real-canable.png`](screenshots/real-canable.png) and
[`real-canable-fd.png`](screenshots/real-canable-fd.png).

## Emulator setup

The stock `Automotive_Large_Portrait` API 34 image did **not** expose
`android.hardware.usb.host`, so `UsbManager` returned an empty device list even
though the guest kernel saw the CANable. This is an emulator-image issue, not
an app issue. The test AVD was booted writable and the feature was added to
its system overlay:

```bash
# On the host: allow the emulator process to claim this device node.
sudo chmod a+rw /dev/bus/usb/001/003

# Start the emulator with USB passthrough and a writable system overlay.
emulator -avd Automotive_Large_Portrait -no-snapshot -writable-system \
  -usb-passthrough vendorid=0x16d0,productid=0x117e
```

Then, inside the emulator:

```bash
adb root
adb remount
adb shell 'printf "%s\n" \
  "<permissions>" \
  "    <feature name=\"android.hardware.usb.host\" />" \
  "</permissions>" > /system/etc/permissions/android.hardware.usb.host.xml'
adb reboot
```

After reboot:

- `pm list features` contained `android.hardware.usb.host`.
- `dumpsys usb` showed the CANable under `host_manager`.
- AAOS presented its USB host app chooser. After granting access, the app
  displayed the device as `GRANTED`.

The debug package was uninstalled before testing so the chooser had only the
release package. Both release and debug registrations are identical otherwise.

Do not treat the writable-system overlay as part of the app. It was only a test
setup for this AVD, which lacked the host feature.

## Results

The release package `org.netzpfuscher.xcb_can` (universal build) reported:

```text
Device:     Slcan 2.5 - Jhoinrch · ElmueSoft (netcult.ch/elmue)
USB:        16D0:117E · 3466386030364B07
State:      GRANTED

Transport:  ElmüSoft SLCAN (USB CDC-ACM)
Board:      Jhoinrch
MCU:        STM32G431
Firmware:   2494745
SLCAN:      105
Clock:      160 MHz
Channels:   1
Serial:     3466386030364B07
CAN-FD:     supported
```

`Connect & request USB` completed the firmware query. `Start live stream`
then succeeded and computed:

```text
Nominal: BRP 1, Seg1 239, Seg2 80, SJW 80, 500000 bit/s, 75.0%
Data:    BRP 2, Seg1 29, Seg2 10, SJW 10, 2000000 bit/s, 75.0%
```

Bus health showed `Active`, `0 frames`, `0 FD`, `0 / 0` errors and `0%` bus
load. This is the expected result without a CAN bus.

Stop, disconnect and reconnect were also exercised. The device remained
listed with its permission, and a second connect/start cycle succeeded.

## Internal loopback frames

With no CAN bus attached, the normal-mode check correctly produced zero
frames. The adapter was then switched to SLCAN `Internal loopback` mode
(`OI`) to exercise the receive path without a bus:

| Test | Frame | Observed |
| :--- | :--- | :--- |
| Classic loopback | `0x7E0`, 8 bytes | `1 frames`, `0 FD` |
| CAN-FD + BRS, 8 bytes | `0x7E0` | `2 frames`, `1 FD` |
| CAN-FD + BRS, 64-byte payload | `0x7E0` | `3 frames`, `2 FD` |

The 64-byte payload was entered as 128 hex characters. The app reported
`Frame transmitted` after each action. The emulator was then switched back to
normal mode; the counters reset on the new bus-open sequence and stayed at
zero.

This proves the SLCAN classic and CAN-FD command paths can transmit and the
frame parser can receive the looped frames. It is not a substitute for a real
bus: there was no ACK, transceiver error state, second node, or bus
arbitration.

## What this does and does not prove

It proves:

- the app's Android `UsbManager` enumeration and permission flow;
- CDC-ACM claim, line coding and endpoint setup for this real interface;
- the ElmüSoft SLCAN version/capability query and feedback protocol;
- the nominal and CAN-FD bit-timing command path;
- opening and closing the CAN interface;
- classic CAN, CAN-FD and 64-byte CAN-FD internal loopback through the real
  adapter;
- clean disconnect and reconnect of the USB transport.

It does not prove:

- operation on a real, acknowledged CAN bus or with other nodes;
- behavior on an OpenR Link or any other production head unit;
- Android 12L/API 32 behavior (the test AVD was API 34);
- vehicle distraction-policy behavior.
