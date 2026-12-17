# karoo3-RR – Velometry RR, an extension for Hammerhead Karoo

An extension for Hammerhead Karoo 3 (and Karoo 2) that adds:

- **Full-screen data fields** – a ride page (speed, power with % FTP and W/kg, heart rate, cadence, grade and climb,
  wind relative to the direction of travel, distance, elevation gain, temperature) and a **trainer page** (power
  against the target, workout interval with countdown, workout preview, time to finish). Power, heart rate and grade
  zones in Karoo colours, numbers filling the whole tile; plus a compact field to sit under the map.
- **Live DFA α1** from a chest strap right on the display – as a separate field and inside the heart rate tile,
  coloured by band (below the aerobic threshold / between thresholds / above the 2nd threshold).
- **RR interval recording into the FIT file** – the times between heartbeats from the strap (Polar H10, standard BLE
  Heart Rate service) are written straight into the ride's FIT file. Karoo does not store RR intervals on its own;
  with them, DFA α1 and an aerobic threshold estimate can be computed from the ride afterwards in an analysis tool.

Nothing is sent to any server – everything stays on the Karoo and in the FIT file.

Inspired by [velovigil-karoo](https://github.com/velovigil/velovigil-karoo) (virtual heart rate sensor, experience with
`extension_info.xml` and installation on Karoo 3). Differences: RR intervals go into the FIT file, nothing is sent to
a server, and the standard BLE Heart Rate service is enough instead of the Polar SDK.

> **Status:** the APK is built by GitHub Actions and the logic has JVM tests. Installation on Karoo 3 and the pages
> are verified on the device; what remains to be verified is listed under [Verification](#verification).

**Download:** [latest release](https://github.com/qwerts59/karoo3-rr/releases/latest)

## How it works

```
Polar H10 ──BLE (Heart Rate service 0x180D, RR in 1/1024 s)──▶ extension ──1× per s──▶ FIT `record` (developer fields)
     │                                                           │
     └──ANT+ (optional, heart rate for Karoo)──▶ Karoo           └──▶ virtual heart rate sensor "Velometry RR" (optional)
```

- **FIT recording** (`fitFile="true"`): while a ride is being recorded, the extension writes the beats received since
  the last tick into the `record` message once per second (tick = whole second of elapsed time). Beats arriving
  during a pause are discarded.
- **Virtual heart rate sensor** (`scansDevices="true"`): "Velometry RR (strap heart rate)" appears in
  *Sensors → Search*. Once paired, it passes heart rate to Karoo from the same BLE connection.
- **"RR beats" data field**: number of beats written during the ride – shows that recording is running.
- **"DFA α1" data field** (since 0.2.0): live α1 from the last 2 minutes of beats, recalculated every 5 s. The
  calculation (`rrcore/.../Dfa.kt`) matches the reference implementation used for post-ride analysis; `DfaTest`
  checks it against precomputed values. Colour: green ≥ 0.75 (below the aerobic threshold), orange 0.5–0.75
  (between thresholds), red < 0.5 (above the 2nd threshold). Without a value it shows "–" and the reason: countdown
  of the first 2 minutes, "too few beats" (strap dropout), "artifacts X %" (above 5 % it is not computed). The value
  describes the past 2 minutes, so it reacts to a change in intensity with a ~1 min delay. It is an estimate.
  The field draws its value itself (graphical field): a numeric Karoo field would round it to a whole number.
- **"Velometry map strip" data field** (since 0.3.0, graphical): a compact field to sit under the map – speed,
  3 s power and heart rate in zone colours (zone limits from the rider profile in Karoo), cadence, grade in grade
  colour and an **elevation profile of the next 5 km** in 100 m steps coloured by grade, with the rest of the climb
  above it ("top in 1.4 km · ↑ 96 m") or the next climb. The profile is shown only when navigating a route
  (elevation profile and climbs from `OnNavigationState`, position = route length − distance to destination); off
  route or without navigation only the values are shown. In a low field (below ~200 px) the profile is hidden. It is
  redrawn only when something changes.
  The field has two layouts: on the Map page (Karoo 3 gives it ~a quarter of the display) a **low** one – five values
  in a row (speed in whole km/h, smaller decimal part of grade) like the built-in Karoo fields, numbers as large as
  possible (autoSize), with a low profile with km ticks underneath (hidden without navigation, the numbers then get
  the full height); from ~300 px height a **tall** one.
- **"Velometry ride page" data field** (since 0.4.0, graphical, full page): speed with average, 3 s power with zone,
  % FTP, **W/kg** (weight from the Karoo profile), NP and average, heart rate with zone and live DFA α1, cadence with
  average, grade (with the rest of the climb when navigating), wind relative to the direction of travel, distance,
  elevation gain, temperature. Karoo does not provide **wind** to extensions – it is fetched from Open-Meteo through
  the Karoo HTTP bridge (connection via phone / Wi-Fi), sending only a position rounded to ≈ 1 km, refreshed every
  15 min or 3 km. It is a forecast for 10 m above ground, not a measurement. Without a connection: "no wind data".
- **"Velometry trainer page" data field** (since 0.6.0, graphical, full page): 3 s power with the same column as the
  ride page; the **workout interval** – step number ("interval 4/8"), time to the end of the step, target (power in
  zone colour, cadence), a **workout preview** and a gauge of power against the target band; heart rate with live
  DFA α1, cadence, ride time and time to the end of the workout. karoo-ext does not expose the full workout plan
  (only the current step, step count, target and countdowns), so the preview is **built up as the workout runs**
  (`rrcore/.../WorkoutTrack.kt`): completed steps with their real duration and target, the current step, and the
  rest of the workout as one grey block. Karoo sends the remaining workout time only once at the start and does not
  update it, so the extension counts "left" down itself from the step countdown; a new total (another workout)
  resets it. Without a loaded workout: "no workout".

### Look

- No labels (since 0.5.0): pictograms on the left instead of labels, numbers as large as possible (autoSize, digits
  fill ~85 % of the tile height – `Digits.kt`), decimal part in a smaller font. Units in small type after the number
  (km/h, W, °C) or above it (km, m, wind km/h).
- **Power, heart rate and grade zones in Karoo colours** (since 0.6.0; the "Karoo" palette from the Barberfish
  extension – Hammerhead does not publish its colours; `rrcore/.../RideColors.kt`).
- Power column: zone badge · % FTP, W/kg, NP, average. Heart rate tile: zone on the left and α1 on the right in one
  row (since 0.6.2), α1 coloured by band (≥ 0.75 green, 0.5–0.75 yellow, below 0.5 red, "–" without a valid value);
  the page keeps its own connection to the strap.
- Wind compass with a thick arrow coloured by effect (headwind red, tailwind green, crosswind yellow).
- Long values without decimals (≥ 100 km, grade ≤ −10 %, climbs over 10 km); the grade wedge is not drawn on flat road.
- Texts on the Karoo are in English (decimal point). Code comments are in Czech.

### Why developer fields in `record` and not the `hrv` message
The FIT SDK has an `hrv` message (78) for RR intervals. The Karoo SDK (`karoo-ext` 1.1.x, `FitEffect`), however,
only lets extensions write to `record` (1 Hz), `session` and `event`. Hence 5 fixed slots per second (up to
300 bpm) and a beat sequence number:

| field (developer, number) | type | unit | meaning |
|---|---|---|---|
| `rr_interval_seq` (0) | uint32 | beats | sequence number of the first beat in the record; also increases for discarded beats |
| `rr_interval_count` (1) | uint8 | beats | how many slots in the record are valid (0–5) |
| `rr_interval_1` … `_5` (2–6) | uint16 | ms | intervals in order of arrival |

The sequence number covers what we do not know about Karoo: a repeated record (same number) is not counted twice,
and lost beats (a gap in the numbers – pause, overwritten record, restart) can be counted by the reader as artifacts
and the affected DFA window skipped. Writer: `rrcore/.../RrFitProtocol.kt`. **Any reader must follow the same
protocol.**

The field names contain "rr_interval", so tools that treat heart rate data as health data can recognise and
filter them.

### Changes in 0.6.5

- The saved strap is first found by a Bluetooth scan and the extension connects to the device it found (a direct
  connection by address kept failing on Karoo 3 although the scan saw the strap). If it is not seen within 12 s, a
  direct connection is tried anyway.
- A connection attempt that does not answer within 20 s is cancelled and retried (a hung attempt used to block all
  further ones).
- When the strap is not connected, the app shows the number of attempts and the last problem (e.g. "connect failed
  (status 133)", "strap not seen in scan").

### Changes in 0.6.4

- Fixed: the extension sometimes never connected to the strap over Bluetooth ("searching for strap", no α1, no RR in
  the FIT file). When Karoo closed one extension page and opened another right away (ride start, page switch), the
  pending connection request was dropped.
- The Velometry RR app now shows the live strap state: connected or searching, heart rate from the strap, α1 or why it
  is missing, and which parts of the extension use the strap. While the app is open it keeps the strap connected, so
  the connection can be tested without a ride.

## Installation and use

1. **Install from a phone**: open
   `https://github.com/qwerts59/karoo3-rr/releases/latest/download/velometry-rr.apk`
   in the phone's browser and use **Share** to send it to the **Hammerhead Companion** app – the Karoo downloads and
   installs the APK. Companion sometimes refuses unverified extensions ("DOWNLOAD FAILED"); then use
   `adb install -r velometry-rr.apk` from a computer (USB debugging: Settings → System → Developer options).
2. On the Karoo open the **Velometry RR** app → *Allow Bluetooth* (Karoo 3: Nearby devices; Karoo 2: Location) →
   *Search for straps* → pick the H10 (wear the strap, otherwise it does not transmit). Without a choice, the first Polar
   H10 in range is used.
3. Heart rate for Karoo – one of:
   - **A (recommended)**: keep the H10 paired in Karoo via **ANT+** (not BLE). The extension uses BLE only for RR.
   - **B**: remove the H10 from Karoo and pair **Velometry RR (strap heart rate)** in *Sensors → Search*.
   An H10 paired in Karoo via BLE may take the connection the extension needs.
4. Add the **RR beats** data field to a page and ride. During the ride the number should grow by roughly the heart
   rate per minute. Optionally add **DFA α1** – it connects to the strap by itself and shows a value 2 min after
   connecting (even before recording starts). For the full pages add **Velometry ride page** or **Velometry trainer
   page** as the only field on a page.
5. Upload the FIT file to an analysis tool that reads the RR developer fields to get DFA α1 for the whole ride.

## Build and release

- The `.github/workflows/release.yml` workflow builds the APK on every change to `main` (or manually: Actions →
  release → Run workflow). If `versionName` in `app/build.gradle.kts` is new, it publishes release `v<version>` with
  `velometry-rr.apk`, an icon and `manifest.json` (Karoo uses it to offer updates – `MANIFEST_URL` in
  `AndroidManifest.xml`). **New version = bump both `versionName` and `versionCode`.**
- Signing: repository secrets `KAROO_KEYSTORE_B64`, `KAROO_KEYSTORE_PASSWORD`, `KAROO_KEY_ALIAS`,
  `KAROO_KEY_PASSWORD`. Without them the APK is signed with the runner's debug key, which differs on every run – a
  new version then cannot be installed over the old one (uninstall first).
- Locally (Android SDK 34, JDK 17, a GitHub token with `read:packages` for karoo-ext):
  ```bash
  export GPR_USER=<github-user> GPR_KEY=<token>
  ./gradlew :rrcore:test assembleRelease
  ```
  Logic tests only, without the Android SDK: `./gradlew -PcoreOnly :rrcore:test`.

## Verification

Still to be checked on a real Karoo 3:
- BLE connection to the H10 alongside ANT+ (option A) and as a virtual sensor (B);
- the `rr_interval_*` developer fields in the FIT file – whether Karoo repeats unchanged values and how often a batch
  is overwritten (gaps in `rr_interval_seq` without a pause);
- DFA α1 from the recorded RR against Kubios / Intervals.icu on the same ride;
- the trainer page with a real workout: the "left" countdown and its behaviour when the workout is paused;
- the pages in the light theme.

Verified: the APK installs and the extension appears on Karoo 3; the ride and trainer pages render on the device
(2026-12-09). 15 min at rest with an H10 – no lost beats; live DFA from the beats of the same file, in one-second
batches, gave the same value as the reference calculation in 153 of 156 windows, the remaining 3 windows at the
window boundary differed by at most 0.06.

## Structure

| path | contents |
|---|---|
| `rrcore/` | plain Kotlin without Android: `HeartRateMeasurementParser` (0x2A37), `RrBatcher` (queue, sequence numbers), `RrFitProtocol` (FIT fields), `Dfa` + `LiveDfa` (live α1), `WorkoutTrack` (workout preview), `RideColors`; JUnit tests |
| `app/.../RrExtension.kt` | `KarooExtension` service: virtual sensor, `startFit` (per-second recording), data fields |
| `app/.../DfaDataType.kt` | graphical DFA α1 data field (RemoteViews, band colour) |
| `app/.../CompactDataType.kt` | map strip field |
| `app/.../RidePageDataType.kt`, `TrainerDataType.kt`, `Page.kt` | full ride and trainer pages, shared tile rendering |
| `app/.../RideLive.kt` | ride and workout data streams from Karoo |
| `app/.../HrStrap.kt` | GATT client for the Heart Rate service, reconnection, saved strap |
| `app/.../MainActivity.kt` | permissions and strap selection |
