# local-patches

A personal build of the app. It is `reconnect` plus the commits that only this build needs.
Nothing on this branch is meant for upstream.

## Differences from `reconnect`

- Debug build has its own application id (`io.music_assistant.client.test`), so it installs
  independently of the Play Store app. It keeps the app's normal name.
- Launcher icon with a red "T" (`androidApp/src/debug/res/drawable/`). Themed (monochrome)
  icons do not show the colour.

## Build and install

    ./gradlew :androidApp:assembleDebug
    adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk

Android Auto lists a sideloaded app only with "Unknown sources" enabled in its developer
settings. Enable the built-in (Sendspin) player in the app to play on the phone itself.

## Tested (2026-12-22, phone and Desktop Head Unit)

- A refused play shows "Retrying n/3…".
- Network off for about 6 minutes: playback resumed by itself, about 35 s after the network returned.
- Not yet seen on a device: the "play the last media again" fallback.
- Retries that stop for a newer tap, and retries of a refused plain Play: unit tests only.

## Tested (2026-12-27, phone and Desktop Head Unit, network of the app cut for 13-28 s)

- Radio and album: status texts in the app and on the car's map card and player; sound back 7 s after the
  network returned (33 s before the fix of the audio channel).
- Pause during the outage stays paused; Play, Next, a track and a queue row tapped without a network are
  carried out afterwards.
- Not seen on a device: the new FLAC decoder after an error (the error did not come back), the message for
  lost commands, the reload of library screens, voice requests, iOS.
- Cut the network of the app only: `adb shell cmd connectivity set-chain3-enabled true`, then
  `set-package-networking-enabled false <app id>`; undo both afterwards.

## Keeping up to date

New work that could go upstream goes to `reconnect`; cherry-pick it onto `local-patches`.
