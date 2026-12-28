# Wrist Player

Plays music stored on a Wear OS watch straight to Bluetooth earbuds, with no phone needed.
A small phone app sends the songs over.

- `wear/` – watch app: song library, player, receives songs
- `phone/` – phone app: pick or share songs, sends them to the watch
- `protocol/` – the transfer format both sides use, with unit tests

## Install

Both apps must come from the same build: they only talk to each other if their signatures match.

**Phone:** open `wrist-player-PHONE.apk` on the phone and allow the install.

**Watch** (needs a computer with [adb](https://developer.android.com/tools/releases/platform-tools), same Wi-Fi as the watch):

1. Watch: Settings > System > About > Versions, tap *Build number* 7 times.
2. Watch: Settings > Developer options > Wireless debugging: turn on, then *Pair new device*.
3. Computer: `adb pair IP:PORT` with the address and code shown.
4. Computer: `adb connect IP:PORT` with the address on the main Wireless debugging screen (a different port).
5. Computer: `adb -s IP:PORT install -r wrist-player-WATCH.apk`
6. Turn wireless debugging off again; it drains the battery.

## Build

Needs JDK 17+ and the Android SDK. `./gradlew :protocol:test :wear:assembleRelease :phone:assembleRelease`

`signing.jks` is a throwaway key for installing on your own devices. Keep it, or updates will not
install over the existing app; make a new private one before publishing anywhere.
Debug builds of the watch app also play through the speaker, for testing on an emulator.
