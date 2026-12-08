# Air Live

**Live heart rate and everything else your Google Fitbit Air records, in one clear Android app.**
No account, no cloud, no analytics: your data stays on your phone.

<p align="center">
  <img src="docs/demo.webp" width="300" alt="Air Live demo: setup, Today, Heart now pulsing with each beat, a number's history, the hourly circuit, Sleep and Trends">
</p>

[**Download the APK**](https://github.com/shakeebshaan/air-live/releases/latest) · Android 8.0 or newer · [What is new](https://github.com/shakeebshaan/air-live/releases)

![Air Live: Today, Heart now, a number's history and Sleep, in light and dark](docs/screens.png)

The screens above use made-up data, not anyone's real data.

## What it shows

Five tabs, each a column of summary cards; a tap on a card opens its detail, and every number with a history opens
the same history view (7 days to all time, your usual range, compare with the period before, every year).

| Tab | What you get |
|---|---|
| **Today** | How you are today in one look: readiness, your heart right now, steps, last night, and the cards that matter at this moment (move reminder, next meeting, your week, on this day). |
| **Heart** | Your heart rate straight from the band over Bluetooth, about once a second, with a heart that beats with each real beat. Zones, resting heart rate, HRV, stress, a recovery test, fitness, heart alerts and your heart across your day. |
| **Activity** | Steps, a move reminder and a guided hourly circuit, workouts, routes on OpenStreetMap coloured by heart rate, places, calories, eating windows, weight and the phone's own motion sensors. |
| **Sleep** | Last night's stages, the night's heart, sleep score, sleep debt against your need, your rhythm and what helps your sleep. |
| **Trends** | Every number over time, records and streaks, every day of the year, your body clock and your week. |

Light and dark follow the phone (or pick one in Settings), text scales with the phone's font size, and every chart
reads its values to TalkBack. Numbers the app works out itself say so and explain how with an (i).

## How it works

- **Live heart rate:** turn on *Share heart rate* for the Fitbit Air in the Google Health app. The band then sends
  heart rate over the standard Bluetooth Heart Rate service, the same one gym machines use. Air Live finds the band
  and connects by itself.
- **Everything else:** Google Health syncs the band's steps, sleep, SpO2, HRV and the rest into
  [Health Connect](https://developer.android.com/health-and-fitness/guides/health-connect) on your phone. Air Live
  reads them from there and never writes anything back.
- **Motion:** the band works out steps and activity from its motion sensors on the band itself and never sends the
  raw readings out, so the Activity tab uses your phone's own sensors.

## Privacy

- No account, no analytics, no ads, no server of ours. Everything stays on the phone, and the app's files are left
  out of cloud backup and phone-to-phone transfer.
- Network use: map tiles from OpenStreetMap while a street map is on screen (its tile server sees the map area you look
  at, never your heart rate or your track; switch **Street map** off for none). Weather from Open-Meteo (your place
  rounded to about 1 km, at most once an hour) only after you switch it on; Android's town look-up only when you tap
  **Look up towns**.
- The safety check-in sends one text to the one number you type, only after an unanswered "OK?" on a recorded outing.
- The Health Connect update link opens the Play Store, only when you tap it.
- A log or a GPX file leaves the phone only when you tap **Share** yourself.

## Set up

1. Install the APK from [Releases](https://github.com/shakeebshaan/air-live/releases/latest). Your phone will ask you to allow installs from your
   browser or file manager.
2. In the Google Health app open **Fitbit Air > Share heart rate**, so it says "Waiting to connect".
3. Open Air Live. A setup screen lists what each permission is for; *Allow all* walks you through them, and for the
   ones Android keeps in its Settings app (location all the time, battery, usage access) it shows the exact screens
   to tap. Anything you skip can be turned on later from the card that needs it or from Settings > Permissions.

## Build from source

You need JDK 17 and the Android SDK (platform 36).

```sh
cd android
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest      # logic tests and screen renders
./gradlew recordPaparazziDebug   # writes the screen renders to app/src/test/snapshots
```

The app is Kotlin and Jetpack Compose (Material 3) with no chart or map library: every chart and map tile is drawn by
the app itself. Text is set in Inter (SIL Open Font License).

## Coming next

Heart tests, home-screen widgets and more from your own history. Issues and ideas are welcome.

## Notes

- This is an independent project. It is not made by, endorsed by or affiliated with Google or Fitbit. Fitbit and
  Fitbit Air are trademarks of Google LLC.
- Air Live is not a medical device. Do not use it to diagnose or treat anything.
- Map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright).

## License

[MIT](LICENSE)
