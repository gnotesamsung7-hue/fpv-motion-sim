# NOTES – Gabriel FPV Sim (repo fpv-motion-sim)

Source of truth for decisions. Update on every change.

## Identity
- Repo: `gnotesamsung7-hue/fpv-motion-sim` (public)
- Package / applicationId: `com.markdave.fpvsim` (changing it = users must uninstall, losing saved data)
- Version: `versionName` in `app/build.gradle.kts` (shown on the title screen and the QR card). Bump `versionCode` too.
- Credits: "Created by Mark Dave" on the title screen, Credits dialog, share text and QR card.
- QR / share link: `https://github.com/gnotesamsung7-hue/fpv-motion-sim/releases/latest/download/fpv-motion-sim.apk`
  (built from `repoOwner` / `repoName` in `app/build.gradle.kts`; the workflow publishes a release asset with this exact name)

## Build
- GitHub Actions only (`.github/workflows/build-apk.yml`): JDK 17 Temurin, setup-android v3, `./gradlew assembleDebug`.
- AGP 8.5.2, Gradle 8.7 wrapper, Kotlin 1.9.24, compileSdk/targetSdk 34, minSdk 26.
- Dependencies: kotlinx-coroutines-android, zxing core (QR). No AndroidX, no game engine.
- Signing: optional secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`. Without them: throwaway debug key per build.

## Architecture
- `DjiUsbHidManager` – USB host, permission receiver, auto-connect on attach (manifest filter vendor 11427), device picker.
  Prefers HID interrupt IN; falls back to any interrupt/bulk IN endpoint. Reads on Dispatchers.IO.
- `ControllerState.kt` – shared input/telemetry + `ByteMap` (offsets, IMU scale, inverts, zero baseline in SharedPreferences).
- `ByteTunerPanel` – live hex/decimal bytes 0–31, highlighted mapped bytes, +/- offsets.
- `FpvPhysicsEngine` – point-to-fly kinematics, sphere-vs-AABB collisions (0.15 m prop-guard radius), gap zones
  (cleared = enter + exit through the far side with no clip), proximity distance.
- `LowPolyMeshBuilder` – flat-shaded triangles, 10 floats/vertex (pos, face normal, color, emissive).
- `Scenarios` – all 8 worlds built in code; colliders and gap zones created together with the geometry.
- `FpvGlRenderer` – GLES 3.0, one shader, sky dome, fog, additive glow pass, VR split-screen.
- `FlightRecorder` – MediaRecorder surface input; scene rendered a second time into it at 30 fps (EGL_RECORDABLE config).
- `CoopLink` – UDP port 47800, host broadcasts beacon + pose 20 Hz; joiner follows host scenario + scene clock.
- `SoundStudio` – mic recordings per event (m4a in app storage), synthesized default tones.
- `HudOverlayView` – OSD, framing guides, proximity warning, flashes, touch sticks.

## Phone controller (v1.1.0)
- RC Motion 3 tested over USB OTG on 1 Dec 2026: 13-byte reports at ~5 Hz, constant `00…00 7E 37` whatever the
  controls do; Windows joy.cpl shows no game controller. Not tested: linked to goggles/drone.
- Replacement: `ControllerActivity` (portrait) on a 2nd phone. Gravity sensor → pitch/roll relative to Zero;
  thumb trigger (spring-back) + mini joystick. UDP port 47801: sim broadcasts beacon `FPS1` 1/s, controller sends
  26-byte `FPC1` packets at ~60 Hz (trigger, pitch°, roll°, joyX, joyY, reset counter).
- Input priority in the renderer: phone controller > USB > touch sticks.
- v1.2.0: pistol grip (right hand, upright, screen facing right). pitch = atan2(gx, gy), roll = -atan2(gz, gy), relative to a
  Zero saved in prefs ("pad"). Volume+/- held = throttle +1/-1 (backward allowed, sim clamps -1..1); else trigger bar.
  Layout: joystick at the top under the thumb, trigger bar below, buttons + status at the bottom.
- v1.3.0: volume buttons are cruise control: ±10% per press (hold repeats every 160 ms), range -100..+100%, Stop button = 0.
  Sent thrust = cruise + trigger bar (boost), clamped -1..1.

## v2.1.0 (19 Dec 2026): DJI Avata 360, drone picker, 360 mode + Reframe
- New drone **DJI Avata 360**, modelled (no scan exists): `models/avata360/make_avata360.py` (Blender 5 Python, re-run to change it), `avata360.glb`, `avata360.blend`. App asset `app/src/main/assets/avata360.json` is written by the same script.
  - Size from DJI specs 246 x 199 x 55.5 mm. 3,764 triangles. Colours: graphite body, lighter battery, app cyan accent on lights and lens rings.
  - JSON format extended (old scans unchanged): `color` (main colour), `parts` [{pstl, pcol, pemit, pg}] and `gc` (gimbal pivot). pg=1 parts twist about X with the gimbal: 0° = lenses up/down (360), -90° = one lens forward (Single Lens).
  - glb actions: Spin_FL/FR/RL/RR, GimbalTwist.
- **Drone picker** (`Drone:` button), saved per level as `drone_<SCENARIO>`. Default: Neo for Holo Gap Run, Avata everywhere else (classic levels used to show the Neo scan in Behind view; now the Avata, same flight feel as before).
  - `DroneKind` (Drones.kt): Neo 0.75x speed, 1.25x reaction, 0.11 m hitbox. Avata 1.0x, 0.15 m. Avata 360 1.05x speed, 0.85x reaction, 0.17 m. From DJI top speeds (Neo 12 m/s Sport, Avata 2 16, Avata 360 18 m/s Sport; 455 g).
- **Cam: 360° / Single Lens** (Avata 360 only, pref `cam360`). 360°: drag = look (grab-the-scene), pinch = FOV 40-120°, double-tap = recenter, horizon kept level. Behind view: drag orbits the chase cam.
- **Reframe**: in 360° mode the flight is logged (`FlightLog`, 30 Hz, 3 min max, memory only). Reframe replays it (pose + level clock, so cars/crowds match) while you aim; ● REC records the reframed view to Movies and stops at the end of the flight. Log clears on reset, level change, drone change, and switching to 360°.
- Title hologram cycles Neo → Avata → Avata 360; the Avata 360 twists its gimbal every 4 s (Full FX only).
- **Chase cars from Mark's STL files** (complete.stl = sports car, Asia_Towner.stl, Daihatsu_Hijet.stl): `models/cars/make_chase_cars.py` turns them into `app/src/main/assets/{sportscar,towner,hijet}.json` (+ .glb/.blend in `models/cars/`).
  - Real size: sports car 4.36 m, Towner 3.20 m, Hijet 3.30 m. Vans' 4 loose print wheels are placed in the wheel wells (found by ray-casting: x -23 / +25 file units, centre z 0.5, track +-15).
  - Colours: paint (red / blue / white), glass, dark trim and tyres, glowing head- and taillights stuck onto the body by ray-cast. Body cut along the window edges, flat panels merged, then cut down to ~6-6.6k triangles each.
  - **Suzuki Every-style van** modelled from Mark's 2 reference pictures (no STL): `models/cars/make_every.py` → `assets/every.json` (+ .glb/.blend). 3.395 x 1.475 x 1.895 m, 2.43 m wheelbase, cream paint, 1,216 triangles, no badge or plate text.
  - **Car Chase is now a drift circuit** (replaces the 1 km mountain road, its bridges and truck gaps): 439 m closed loop, 12 m wide, tightest bend 12.8 m radius. Kerbs in the bends, tyre walls outside them, guard rails on the straights, grandstand with crowd on the main straight, 3 gantries (gaps: Start / Finish, Gantry 2, Gantry 3), light towers. 4 cars drift in a train 9 m apart (sports car, Every, Towner, Hijet), same drift logic as the holo chase: lead car slows into bends, slip angle follows curvature (up to ~40°). Cars: Slow 8-15 m/s, Fast 12-24 m/s. `LowPolyMeshBuilder.truck()` removed (only the old road used it).
  - `CarModels` (Cars.kt) loads them at start (~160 ms, before the levels build). Car Chase and Holo Drift Chase now have 3 cars each (sports car leads in Holo). Holo cars: dark green fill + neon outline lines (`DynamicObject.lines`, edges at 50°). If a file is missing, that car falls back to the old box car.

## v2.0.0 (12 Dec 2026): holo levels, FX pack, rename
- App name "Gabriel FPV Sim" (Mark's choice). Package `com.markdave.fpvsim`, repo name and QR link unchanged.
- `assets/neo.json`, `assets/avata.json`: the GabrielFPV portfolio's 3D scans (binary STL in base64 + 4 props with hub and
  spin direction). `DroneModel.kt` loads them like the site: Z-up -> Y-up, centered, 1 unit across, 35° outline edges.
  Noses: Neo faces +Z, Avata faces -Z (as on the site).
- avata.json now includes a modelled battery pack (144 triangles merged into the body STL; bbox unchanged, so the site's
  scaling is identical). Generator: battery between the cage rails, rear overhang, gold contacts. Same file works on the site.
- Levels: HOLO_GAPS (30 gates 11 m apart, block windows 2.3x1.6 -> 1.9x1.3 -> 1.5x1.05 per 10 gates, or rings r 1.25/1.0/0.8,
  seeded so the course is fixed) and HOLO_CHASE (the site's loop course, 2 drifting neon cars, pace 13–25 m/s by curvature,
  5 gantries counted as gaps). Neon look = dark fill + emissive core bars + additive glow bars.
- View toggle FPV / Behind, saved per level (holo levels default Behind). Chase cam 1.05 m back, 0.38 m up, smoothed.
  Own drone: Neo 0.32 m, Avata 0.36 m, solid scan + faint green outline + ground ring. OSD "CAR x m" in car levels.
- FX pack: BootView (2.8 s full on first launch / new version, 1 s quick, tap to skip, none when FX Off), TouchFxLayer
  (ripple + lock-on bracket at taps, never takes touches), sounds BOOT/BUTTON/WHOOSH synthesized (sound studio can
  replace them), volume + mute, title hologram (holo shader: fresnel + slow scanlines; additive on dark, alpha on light),
  FX Full/Lite/Off (reduce-motion phones start in Lite). Glow pulses are slow (<1 Hz).
- Light/dark: `Palette` (theme = follow phone / light / dark in Settings, applied with setTheme before first paint,
  windowDisablePreview). Menus, HUD panels, dialogs, controller screen follow it; 3D worlds keep their own look.

## Assumptions / open points
- The RC Motion 3 USB report layout is unknown (DJI doesn't publish it). Default offsets are guesses: trigger 8,
  pitch 2–3, roll 4–5, joyX 10, joyY 11, IMU scale 90°/32767. Tune with the Bytes panel and record the real values here.
- Public reports differ on whether the RC Motion 3 streams over USB at all (one Steam user reports it not detected).
- Recorded video has no OSD and no audio (clean feed).

## Verified (Dec 2026, v1.0.0)
- All Kotlin compiles against android.jar (API 33) with zero errors/warnings (coroutines/zxing/BuildConfig stubbed).
- All 8 scenarios (+3 gap tiers) build on the JVM; spawn points are clear; 20 s test flights have no NaN; gap and clip events fire;
  roll → right turn, pitch → climb, joystick → strafe/climb confirmed. Real-estate one-take path (front door → terrace) is clear.
- Software-rendered previews of every scenario looked correct.
- QR card renders in headless Chrome; its QR decodes to the latest-release URL.

## Not tested yet
- v2.0.0 on a phone: holo levels frame rate (~200k vertices), title hologram, boot animation, tap effects, themes, sounds.
- v2.1.0 on a phone: Avata 360 look-drag and pinch feel, Reframe replay and recording, gimbal twist animation, drone picker per level.
- Phone controller on real phones (Wi-Fi latency, sensor feel, hotspot discovery).
- The Gradle/APK build itself (first Actions run), real phone, USB OTG with the controller, GL shaders on a GPU,
  MP4 recording, two-phone co-op, mic recording, in-app ZXing QR.
