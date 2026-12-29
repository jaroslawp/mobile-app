# local-patches

A personal build of the app: `reconnect` and `radio-ui` merged, plus what only this build needs.
Nothing on this branch is meant for upstream.

- `reconnect` (from upstream `main`): slow starts, lost and changing networks, and the texts about them.
- `radio-ui` (from upstream `main`, independent of `reconnect`): covers, station names and logos, no "0:00"
  for a stream, Next and Previous switch between favorite stations.
- Only in the merge: the note replaces the old cover while another item starts, a switch of station drops
  a kept Play and passes the station's name on.

## Only on this branch

- Debug build has its own application id (`io.music_assistant.client.test`), so it installs
  independently of the Play Store app. It keeps the app's normal name.
- Launcher icon with a red "T" (`androidApp/src/debug/res/drawable/`). Themed (monochrome)
  icons do not show the colour.
- No heart for the song on air on a radio stream: the server finds such a song only in its own music
  sources, and with local files only it refuses nearly always (the car then showed the error over the
  whole player). The phone's player shows the station's own heart instead.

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

## Tested later on 2026-12-27 (phone and Desktop Head Unit, small card and full player)

- Radio, 3.5 min without a network: "Reconnecting…" throughout, playing again by itself 20 s after the network
  returned. 60 s: 12 s. Not tried: the full 30 min limit for resuming.
- The same with the final build and a slow Wi-Fi: open list loaded after 10-15 s, sound after 19 s. The build before
  needed over a minute: the audio link sat out its own retry pause; it now tries when the server is reachable.
- Play pressed without a network: starts by itself 10 s after the network returned.
- App started without a network: says so, and the open lists load by themselves later.
- A station that sends no sound, while another one plays: "Connecting…", "Retrying…" (three tries), "Could not
  play" for 8 s, then the old title. The old station plays on.
- An item without a picture, played after one with a picture: the old cover goes. The case of a slow picture is
  covered by a unit test only.
- Wi-Fi switched off and on by hand while the radio plays: off = playing over mobile data after about 20 s (17 s of
  silence); on = the app moves back 3 s after Android ("The system uses another network now"), 7 s of silence.
  The move is not done on iOS.
- On weak mobile data (LTE) FLAC stuttered: 5 short gaps in 17 s. Opus needs far less data (not tried).
- Known gap: a Next pressed in the first seconds of an outage, before the loss is noticed, is lost.
- With the map on the full screen, Android Auto's bar shows the text for some seconds only, then the buttons.
- Android Auto shows BUFFERING as STOPPED in its own messages.

## Tested (2026-12-29, phone and Desktop Head Unit)

- "ARTIST / TITLE" sent as one title: title and artist on their own lines, in the full player and on the map card.
  The driver display gets artist, station (as the album) and title, each once. A build that joined the station to
  the artist showed it twice on a real car's driver display: that line and the car's second line are the same field.
- The car's own screen shows the station only while connecting or without a song title. Android Auto has no
  third line there, neither with nor without the progress bar (compared on a normal and a wide screen).
- "Buffering…" for over a minute was true: the audio arrived about 9 s too late and was dropped (652 chunks). Now a
  stream that brings only late audio for 5 s is played that much later (`fallBehind` in `Scheduler.kt`); no command
  goes to the server. Tested with a throwaway build that held all audio back by 9 s: sound after 6.4 s of late audio,
  and silent after a pause.
- A pause within seconds of connecting to the car is undone by Android Auto itself (its own Play, 0.5 s later).
- Next and Previous on a station leave one item in the queue. Before, the old queue stayed behind the station and
  the server went on to it when the station sent no sound.
- Not tried on the phone: a station that does not start with the new queue rule.

## Keeping up to date

New work goes to `reconnect` or `radio-ui`; then merge that branch into `local-patches`.
Check each branch by itself: `./gradlew detektAll testAndroidHostTest :androidApp:testDebug`, one task at a time
on a computer with little memory.
