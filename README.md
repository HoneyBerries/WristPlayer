# Wrist Player

Plays music stored on a Wear OS watch straight to Bluetooth earbuds, with no phone needed.
A small phone app sends the songs over.

On the watch:

- Browse by songs, favourites, playlists, artists or albums (albums play in track order)
- Shuffle, repeat one song or all, volume with the crown, and a sleep timer
- Picks up where you left off
- Hold a song to delete it

Playlists are made in the phone app and show up on the watch.

- `wear/` – watch app: song library, player, receives songs
- `phone/` – phone app: pick or share songs, sends them to the watch
- `protocol/` – the transfer format both sides use, with unit tests

## Install

**Put each APK on the right device.** `wrist-player-PHONE.apk` goes on the phone,
`wrist-player-WATCH.apk` goes on the watch. If the watch APK ended up on a phone, uninstall it
first: both share one app ID, so it is in the way of the phone app.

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

Checks: `./gradlew ktlintCheck lint` (`./gradlew ktlintFormat` fixes most style problems).
GitHub Actions runs these, the tests and both builds on every push and pull request.

`signing.jks`, the private signing key, is not in this repository. With your copy in the project
folder, builds install over the apps you already have. Without it, builds are signed with your
computer's debug key: the two apps still work together, but Android will not install them over
copies signed with a different key.
Debug builds of the watch app also play through the speaker, for testing on an emulator.

## License

[GNU General Public License, version 3](LICENSE), with an
[additional permission](LICENSE-EXCEPTION.md) to combine it with Google Play services libraries.
