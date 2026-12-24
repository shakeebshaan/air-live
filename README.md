# Air Live

**Live heart rate and everything else your Google Fitbit Air records, in one clear Android app.**
No account, no cloud, no analytics: your data stays on your phone.

<p align="center">
  <img src="docs/demo.webp" width="300" alt="Air Live demo: the five tabs MOVE, HEART, WORKOUTS, SLEEP and WEEK, then Heart alerts">
</p>

[**Download the APK**](https://github.com/shakeebshaan/air-live/releases/latest) · Android 8.0 or newer · [What is new](https://github.com/shakeebshaan/air-live/releases)

> **On 4.0, 6.0.0 or 6.0.1 with the Safety check-in on?** Those versions can text your contact by mistake. Update to
> [6.0.2](https://github.com/shakeebshaan/air-live/releases/tag/v6.0.2), or keep the check-in off until you do.

![Air Live: the MOVE, HEART, WORKOUTS and SLEEP tabs](docs/screens.png)

The screens above use made-up data, not anyone's real data. They were made with 6.0.0, before the bug button.

## What it shows

Five tabs. Each opens on its main number against your goal or your usual range, then the last 7 days, then the pages
under it. Every value says what it is measured against and which window it covers ("resting this morning", "HRV 7
nights", "live now"), and the same quantity shows the same value on every page.

| Tab | What you get |
|---|---|
| **MOVE** | Steps against your goal, distance, hours moved, 7 days, your streak and how long you have sat still. Then steps hour by hour, the move reminder, a guided hourly circuit, energy, eating and fasting, and weight. |
| **HEART** | Your heart rate straight from the band over Bluetooth, about once a second, in your zones; resting heart rate, HRV, recovery after effort and fitness. Then the heart graph (any range, minute by minute), live heart, zones, ready for today, resting heart rate, HRV, stress and heart alerts. |
| **WORKOUTS** | Active minutes against the WHO's 150 a week, your workouts, the last one and the routes of the week. Then recording a route (it can start by itself), trails for a day, week, month or year on the map, personal bests, strength, a walk-to-run plan and training load. |
| **SLEEP** | Last night's score, bedtime and wake against your usual, 7 nights against your need, sleep debt and how regular your bedtime is. Then last night in detail, your rhythm and body clock, what helps your sleep, the phone at night, tonight and a jet-lag plan. |
| **WEEK** | These 7 days against the 7 before, 8 weeks of steps, what got better and what got worse. Then your week story, records and streaks, every day of the year, week by hour, big numbers, comparing two days, any past day, patterns, experiments and all 25 numbers. |

Air Live has one dark look; sunlight mode (Settings) draws it in high-contrast colours for bright light. Text scales
with the phone's font size. Numbers the app works out itself say so and explain how with an (i).

**Heart alerts** (HEART > Heart alerts, off until you switch them on): a buzz, a sound and a notification when your
heart stays high while you are still, or under a floor outside your sleep hours, for most of the window, or when you
leave the zone you picked. They work only while the band is linked to the phone (Air Live open or recording). Not a
medical alarm.

**Safety check-in** (WORKOUTS > Record a route, off until you switch it on): when GPS has shown you in one place for the
minutes you chose (5 to 30), the phone asks "OK?". With no answer in 60 seconds, one text with a map link to your last
place goes to the one number you typed. Its limits:

- It works only in a recording you start yourself, and sends at most one text in a recording.
- Only **I'm OK** answers it, on the page or on the notification. Swiping the question away or walking on does not.
- Where GPS is weak it may ask late or not at all, and lost GPS never asks. Do not rely on it alone.
- If the question cannot be shown (notifications off), no text goes and the page says so.

**Bug button** (on every page; Settings > Bug button switches it off): it takes a picture of the page you are on, adds
your note and opens the share sheet.

## How it works

- **Live heart rate:** turn on *Share heart rate* for the Fitbit Air in the Google Health app. The band then sends
  heart rate over the standard Bluetooth Heart Rate service, the same one gym machines use. Air Live finds the band
  and connects by itself.
- **Everything else:** Google Health syncs the band's steps, sleep, SpO2, HRV and the rest into
  [Health Connect](https://developer.android.com/health-and-fitness/guides/health-connect) on your phone. Air Live
  reads them from there and never writes anything back.
- **Motion:** the band works out steps and activity from its motion sensors on the band itself and never sends the
  raw readings out, so the Activity tab uses your phone's own sensors.
- **Band buzz (optional, off by default):** the move reminder can buzz the band too. Air Live asks the band for one
  short pulse over its own Bluetooth channel, the way the open-source
  [fitbit_air](https://pub.dev/packages/fitbit_air) package found (MIT), on Fitbit's open-source Golden Gate stack
  (Apache License 2.0). It reads the band's vibration strength back so it stays as you set it, waits for Google
  Health's sync and skips the band buzz if the band stays busy, and switches itself off after 2 refusals or a dropped
  link. The phone's own buzz always carries the alert.

## Privacy

- No account, no analytics, no ads, no server of ours. Everything stays on the phone (the one exception is AI
  insights, off by default, below), and the app's files are left out of cloud backup and phone-to-phone transfer.
- Network use (all of it is listed in Settings > Privacy and licences, and *Network requests* there shows each request
  that left the phone): map tiles from OpenStreetMap while a street map is on screen (its tile server sees the map area
  you look at, never your heart rate or your track; switch **Street map** off under WORKOUTS > Record a route for
  none). Only after you switch them on: weather from Open-Meteo (your place rounded to about 1 km, at most once an
  hour), the offline map from the Mapsforge download mirror when you open its region list or download a region, and
  Android's town look-up when you tap **Look up towns**. Cloud readings and Drive backup need your own Google sign-in
  and run only after you set them up.
- AI insights are off by default. They use Groq's free API with your own key (pasted in Settings > AI insights,
  stored encrypted with an Android Keystore key, never in a log or a backup). Only after you save a key, read **What is
  sent** and switch them on, the app sends rounded daily and weekly summaries of the band's numbers, its own scores
  with your usual ranges and workout type, length and heart rate, with days as offsets ("day -1"), never dates, names,
  places, ids or minute-by-minute readings. A typed question is sent with emails, phone numbers, links and dates taken
  out. Every number in an AI answer is checked against the numbers sent, and a point that does not match is dropped.
  Groq says it does not keep API requests by default, may log one for up to 30 days to fix errors or look into abuse
  unless Zero Data Retention is on in your Groq account, and keeps data in the United States
  ([Groq: Your data](https://console.groq.com/docs/your-data), read 8 Dec 2026).
- Camera view (Tools > Show) asks for the camera only when you tap **Start camera**; the picture is drawn on the
  screen under your live readings and is never saved or sent. The camera is never used for heart readings.
- The Safety check-in sends one text, with your last place, to the one number you type, only after an unanswered "OK?" in
  a recording you started. It needs the SMS permission; without it no text can go.
- The Health Connect update link opens the Play Store, only when you tap it.
- A log or a GPX file leaves the phone only when you tap **Share** yourself. A bug button report (the page's picture, your
  note and a line with the app version, page, time and band link) goes only to the app you pick in the share sheet.

## Set up

1. Install the APK from [Releases](https://github.com/shakeebshaan/air-live/releases/latest). Your phone will ask you to allow installs from your
   browser or file manager.
2. In the Google Health app open **Fitbit Air > Share heart rate**, so it says "Waiting to connect".
3. Open Air Live. A setup screen lists what each permission is for; *Allow all* walks you through them, and for the
   ones Android keeps in its Settings app (location all the time, battery, usage access) it shows the exact screens
   to tap. Anything you skip can be turned on later from the card that needs it or from Settings > Permissions.

## Check your download

Each release ships `SHA256SUMS`, `signer.txt` (the signing certificate) and `parts.txt` (every library inside, with
its version and licence). In the folder you downloaded them to:

```sh
sha256sum -c SHA256SUMS                                   # every file: OK
apksigner verify --print-certs AirLive-<version>.apk      # its certificate SHA-256 must match signer.txt
```

On the phone, Settings > Privacy and licences > Check this copy shows the installed app's certificate SHA-256 and, on
a tap, the installed file's SHA-256: both should match the release page.

A zero-network build can be made from source (`./gradlew assembleOffline`, below): the same app with no Internet
permission at all, so Android's own App info shows that nothing can leave the phone. Maps, weather, AI insights, the
Google account and pushing to your own server are absent in it.

## Build from source

You need JDK 17 and the Android SDK (platform 36).

```sh
cd android
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleOffline        # the zero-network build (no INTERNET permission)
./gradlew testDebugUnitTest      # logic tests and screen renders
./gradlew recordPaparazziDebug   # writes the screen renders to app/src/test/snapshots
```

The app is Kotlin and Jetpack Compose (Material 3) with no chart library: every chart and the street map are drawn by
the app itself; the offline map is read with Mapsforge (LGPL-3.0). Text is set in Inter (SIL Open Font License).

The band buzz needs Golden Gate's native libraries (`libgg.so`, `libxp.so`), which this repository does not carry.
Copy them from the fitbit_air package (`android/src/main/jniLibs/arm64-v8a` and `armeabi-v7a`) into
`android/app/src/main/jniLibs/`. Without them the app builds and runs as usual and the band buzz says the phone
cannot run it.

## Feedback

Issues and ideas are welcome. Issues are public: leave out pictures that show your own numbers.

## Notes

- This is an independent project. It is not made by, endorsed by or affiliated with Google or Fitbit. Fitbit and
  Fitbit Air are trademarks of Google LLC.
- Air Live is not a medical device. Do not use it to diagnose or treat anything.
- Map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright).

## License

[MIT](LICENSE). The Golden Gate bindings in `android/app/src/main/java/com/fitbit/goldengate` are Fitbit's, under
the Apache License 2.0 (each file says so); the licence texts the app ships are in `android/app/src/main/res/raw`.
