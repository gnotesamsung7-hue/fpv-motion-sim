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
- Phone controller on real phones (Wi-Fi latency, sensor feel, hotspot discovery).
- The Gradle/APK build itself (first Actions run), real phone, USB OTG with the controller, GL shaders on a GPU,
  MP4 recording, two-phone co-op, mic recording, in-app ZXing QR.
