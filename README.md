# Pixel Buds Control (Android)

An unofficial Android app for Google Pixel Buds Pro / Pro 2. It's the Android
sibling of [cosmic-applet-pixelbuds](https://github.com/BennettFourr/cosmic-applet-pixelbuds):

- **Battery** for the left bud, right bud and case, with charging state
- **Noise control:** noise cancellation, adaptive, transparency, off
- **LE Audio:** shows whether the buds are using LE Audio, and opens their Bluetooth settings to switch it
- **Settings:** in-ear detection, conversation detection, multipoint, touch controls
- **Other earbuds** (like the REDMI Clip Neo): shows the battery level Android gets from
  them. When more than one pair is connected, a toggle at the top switches between them.
  Their other settings aren't reachable: they don't use a published control protocol
- **Quick Settings tile:** shows the mode and battery; tap it to cycle noise control
  through the modes in your buds' touch-and-hold cycle (the phone version of
  middle-clicking the panel icon)

Built with Jetpack Compose and **Material 3 Expressive** (`MaterialExpressiveTheme`,
expressive motion, connected button groups, wavy progress indicators, loading
indicator, flexible top app bar), using your wallpaper's dynamic colors.

## No Google Play Services

The app talks to the buds directly over a Bluetooth RFCOMM socket using the
Maestro protocol (HDLC framing + Pigweed RPC + protobuf), ported by hand to
Kotlin. Its only dependencies are AndroidX and Kotlin coroutines: no Play
Services, Firebase, Fast Pair or protobuf runtime. It works on GrapheneOS,
LineageOS, /e/OS and other de-Googled ROMs.

It doesn't need location or scanning permissions. It only uses buds that are
already paired and connected for audio, and it never takes them away from
another device.

## Requirements

- Android 12 (API 31) or newer
- Pixel Buds Pro or Pixel Buds Pro 2, paired with the phone

## LE Audio

Android only lets the system Settings app turn LE Audio on or off for a
device; regular apps can't get the permission. So the LE Audio switch in the
app shows the real state, and tapping it opens the buds' own page in
Bluetooth settings, where the LE audio switch is. The app also finds buds
connected over LE Audio, not just classic Bluetooth.

## Build

```bash
./gradlew assembleRelease
```

The APK is written to `app/build/outputs/apk/release/app-release.apk`. It's
signed with the debug key so it can be sideloaded as-is; use your own signing
config before distributing it.

Unit tests for the protocol layer:

```bash
./gradlew testDebugUnitTest
```

## Credits

The Maestro protocol details come from [pbpctrl](https://github.com/qzed/pbpctrl)
by Maximilian Luz (MIT or Apache-2.0). Not affiliated with or endorsed by Google.
"Pixel Buds" is a trademark of Google LLC.
