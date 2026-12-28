# Bigme Quick Setting

A floating quick‑settings panel for the **Bigme HiBreak S** e‑ink phone, meant to be bound to the side **Custom key**. Adjust the frontlight (cold ☀ / warm 🌡 brightness) with modes, your own presets and sliders, and toggle **Wi‑Fi / Bluetooth** — without opening the full Control Center.

Designed for e‑ink: pure black/white, high contrast, large touch targets. Mimics the look of the stock Control Center.

![screenshot](docs/screenshot.png)

## Features
- Frontlight modes: **Off / Day / Night / Evening / Manual**. Each mode **remembers its own brightness**, in the same settings the stock Control Center uses, so both panels always agree.
- **Your own presets** (up to 6): save the current brightness with one tap, rename / overwrite / delete with a long‑press. Presets are fixed: moving a slider never changes them.
- **Reset** restores the stock defaults of all modes and keeps your presets.
- **Cold** and **warm** light sliders — 37 steps, current value shown inside the thumb, with **− / +** step buttons.
- **Wi‑Fi**, **Bluetooth** and **auto‑rotate** pills: **tap = toggle**, **long‑press = open system settings**. Wi‑Fi shows the connected SSID.
- Drives the frontlight hardware directly via root (instant response while dragging) and mirrors the values to the stock settings, so the OEM Control Center stays in sync and brightness **survives screen‑off / reboot**.
- **No background service → no battery drain** (only runs while the panel is open).
- Localized: **English / Russian**, follows the device language.
- Tap outside the panel (or Back) to close.

## Requirements
- **Bigme HiBreak S** (MediaTek MT6765, Android 14). Tested on firmware `Bigme_HiBreak_V1.0_20260720`.
  - Most likely also works on the non‑S **Bigme HiBreak** (same frontlight hardware).
  - Other models (**Pro**, **Color**) need a one‑line change — see [Adapting to other models](#adapting-to-other-models).
- **Root (Magisk)** — the frontlight can only be driven by writing to a root‑only sysfs node. There is no non‑root way on this firmware (verified: `Settings` writes don’t drive the hardware, and the framework call is denied to shell/app UIDs).

## Install
1. Root your device with **Magisk**.
2. Download the APK from [**Releases**](../../releases) (or the [`release/`](release) folder) and install it.
3. Launch it once and tap **Grant** when Magisk asks for root.
4. Bind it to the side **Custom key**: open the device’s button/shortcut settings and choose **Quick Setting**.

**Upgrading from the 1.0 APK:** 1.1 is signed with a different key, so uninstall 1.0 first, then grant root again.

## Usage
- **Tap a mode** to apply it; **drag a slider** or use **− / +** to fine‑tune. The change is remembered for the highlighted mode, like in the stock panel. **Off** is always 0 / 0: moving a slider from there switches to **Manual**.
- **+ Save** stores the current brightness as a preset (`cold / warm`). **Tap** a preset to apply it, **long‑press** to edit it. Moving a slider while a preset is active switches to **Manual** and leaves the preset as it was.
- **Tap** the Wi‑Fi / Bluetooth pill to toggle it; **long‑press** to open the corresponding system settings page.

## How it works
The frontlight is driven by the `lm3630a` LED driver. The app writes brightness values as root to:

```
/sys/devices/platform/11009000.i2c2/i2c-2/2-0036/lm3630a_cold_light
/sys/devices/platform/11009000.i2c2/i2c-2/2-0036/lm3630a_warm_light
```

Values range **0–188**; the slider maps its 37 steps through the stock `warmLightBW` table. On touch‑release the app also writes the stock keys (`ColdValue`, `WarmValue`, `screen_brightness_cold`, `screen_brightness_warm`, `LightMode`) so the OEM Control Center reflects the same state and re‑applies it after the screen turns on.

Since firmware `20260720` the stock panel keeps a separate brightness per mode (`LightDay_*`, `LightNight_*`, `LightBed_*`, `LightUser_*`, each with `_Brightness` = cold and `_ColorTemp` = warm) and **re‑applies it every time it opens**. The app reads and writes the same keys. An active preset is shown to the stock panel as **Manual** with the preset's values; the previous Manual brightness comes back when you leave the preset.

Wi‑Fi/Bluetooth are toggled with `svc wifi|bluetooth enable|disable`; state is read from the Android APIs and the SSID from `dumpsys wifi`.

## Adapting to other models
The sysfs node path and value table are model‑specific. To adapt (e.g. for the **HiBreak Pro**):

1. Find your frontlight nodes as root:
   ```
   su -c "find /sys -iname '*cold*' -o -iname '*warm*'"
   ```
   Look for a `*_cold_light` / `*_warm_light` (or similar) pair under the i2c LED driver.
2. Update `COLD_NODE` / `WARM_NODE` in [`Light.kt`](app/src/main/java/uk/edhost/qsbutton/Light.kt).
3. Verify the range by writing test values: `su -c "echo 100 > <node>"`. Adjust the `HW` table (the slider max follows it) if your device uses a different range.
4. If the device has a single frontlight, only one node will respond — keep just that slider.

## Building
```
./gradlew assembleRelease
```
Requires JDK 17 and Android SDK platform‑34. Output: `app/build/outputs/apk/release/app-release.apk` (signed with the debug key for easy sideloading).

## Disclaimer
This app writes to a system hardware node as **root**. It was tested only on the **HiBreak S**. **Use at your own risk** — pointing it at the wrong node/values on another model could behave unexpectedly. Not affiliated with Bigme.

## Credits
Mode and Wi‑Fi/Bluetooth icons are vector assets taken from the stock Bigme Control Center (`xMenu.apk`), recolored for e‑ink.
