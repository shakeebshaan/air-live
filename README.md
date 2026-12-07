# Air Live

**Live heart rate and everything else your Google Fitbit Air records, in one animated Android app.**
No account, no cloud, no analytics: your data stays on your phone.

<p align="center">
  <img src="docs/demo.webp" width="300" alt="Air Live demo: live heart gauge, motion, heart trail map, day rings">
</p>

[**Download the APK**](https://github.com/shakeebshaan/air-live/releases/latest) · Android 8.0 or newer · [What is new](https://github.com/shakeebshaan/air-live/releases)

![Air Live: the LIVE, MOVE, MAP and DAY pages](docs/screens.png)

The screens above use a made-up run and day, not anyone's real data.

## What it shows

| Page | What you get |
|---|---|
| **LIVE** | Your heart rate straight from the band over Bluetooth, about once a second, on an animated gauge. Heart zones from your age and resting heart rate. A recovery test that measures how fast your heart rate drops after effort. |
| **MOVE** | The phone's own accelerometer and gyroscope, live at 100 readings a second, a 3D force ball, steps per minute, heart beats per step and a timeline of walking, running, cycling and still. |
| **MAP** | A heart-coloured trail of your walk or run on OpenStreetMap, with speed, pace, km splits, climb, your best km and a 3D replay. A trail-only mode works offline. Recording keeps going with the screen off, with live bpm and Stop in the notification. |
| **DAY** | Steps, calories and distance as liquid goal rings, and your 24 hours of heart rate, steps and sleep on one chart. |
| **SLEEP, TRENDS, DATA** | Sleep stages, SpO2, HRV, resting heart rate, breathing, skin temperature, VO2 max and 30 days of charts, plus every reading the band shares. |

## How it works

- **Live heart rate:** turn on *Share heart rate* for the Fitbit Air in the Google Health app. The band then sends
  heart rate over the standard Bluetooth Heart Rate service, the same one gym machines use. Air Live finds the band
  and connects by itself.
- **Everything else:** Google Health syncs the band's steps, sleep, SpO2, HRV and the rest into
  [Health Connect](https://developer.android.com/health-and-fitness/guides/health-connect) on your phone. Air Live
  reads them from there and never writes anything back.
- **Motion:** the band works out steps and activity from its motion sensors on the band itself and never sends the
  raw readings out, so the MOVE page uses your phone's own sensors.

## Privacy

- No account, no analytics, no ads, no server of ours. Everything stays on the phone, and the app's files are left
  out of cloud backup and phone-to-phone transfer.
- The app itself goes online only for map tiles: OpenStreetMap's tile server sees the map area you are looking at,
  never your heart rate or your track. Trail-only mode uses no network at all.
- Two links hand over to other apps, and only when you tap them: **Open in Maps** sends that one location to Google
  Maps, and the Health Connect update link opens the Play Store.
- A log leaves the phone only when you tap **Share log** yourself.

## Set up

1. Install the APK from [Releases](https://github.com/shakeebshaan/air-live/releases/latest). Your phone will ask you to allow installs from your
   browser or file manager.
2. In the Google Health app open **Fitbit Air > Share heart rate**, so it says "Waiting to connect".
3. Open Air Live and allow what it asks for: Nearby devices (the band), Location while using the app (Bluetooth
   scanning and the map), Health Connect (the band's history), Physical activity and Notifications.

## Build from source

You need JDK 17 and the Android SDK (platform 36).

```sh
cd android
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest      # logic tests and screen renders
./gradlew recordPaparazziDebug   # writes the screen renders to app/src/test/snapshots
```

The app is Kotlin and Jetpack Compose with no chart or map library: every chart, effect and map tile is drawn by
the app itself.

## Coming next

Insights from your own history, places and phone data, heart tests including a camera pulse scan, more animations,
home-screen widgets and small games. Issues and ideas are welcome.

## Notes

- This is an independent project. It is not made by, endorsed by or affiliated with Google or Fitbit. Fitbit and
  Fitbit Air are trademarks of Google LLC.
- Air Live is not a medical device. Do not use it to diagnose or treat anything.
- Map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright).

## License

[MIT](LICENSE)
