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

## v2.11.0 (25 Dec 2026): performance phases 2-5 (from the frame-pacing audit)
- **Phase 2, physics + frame pacing**:
  - `ColliderGrid` (FpvPhysicsEngine.kt): the level's fixed boxes in 16 m X/Z cells (boxes over 256 cells in a "big" list); `collide()` and `nearest()` ask the grid for nearby boxes (sorted, no duplicates, same order as the old full scan), then the moving boxes (car colliders, index >= `SceneData.staticColliders`). Checked: 240 s of random flight with long frames on every level gives IDENTICAL positions, clips, gaps and proximity to the old scan (harness Grid.kt). QC 86 -> 1.3 us per step.
  - Fixed while doing it: `nearest()` pruned with the raw distance instead of distance minus radius, so the proximity number could depend on list order. HUD only (proximity warning), gameplay unchanged.
  - `FrameClock` (FramePerf.kt): flight dt snapped to whole screen refreshes (period from the display: phone `refreshRate`, laptop GLFW video mode), tracking the real period slowly and paying back drift 5% a frame. Frames off the grid (stalls, > 4 refreshes) use the raw time. Test: wobble at 60 Hz with 1.5 ms jitter 1.5 -> 0.76 ms; clock stays within ~20 ms of real time. Trade-off: flight time per frame differs from the raw measurement by under a millisecond.
- **Phase 3, tiles + culling** (`MeshChunks.kt`, shared): the level's static 3D is cut into 100 m tiles (by triangle middle, order kept; levels under 30k vertices stay one piece). `Frustum` (planes from view-projection) skips tiles whose real bounding box is off screen; visible tiles drawn nearest first (`WorldTiles`). Moving objects skipped when their bounding sphere (mesh radius x scale) is off screen. Checked (harness Cull.kt, 60 random cameras on 4 levels): no tile or object with a corner on screen is ever skipped; QC draws ~36% of tiles and ~33% of cars per view, Death Star ~30%. Draw calls go from ~30 to ~60-150 in QC; still small.
- **Phase 4, far trees** (QC): `osm_city.py --split-trees` writes the city without trees plus `qc_circle_trees` (the 94-triangle rain trees) and `qc_circle_trees_far` (20 triangles: 4-sided trunk, one 6-sided crown as wide as the three lumps, the tree's own leaf colour, no random numbers so everything else is byte-identical; checked: city + trees = the old file exactly). Both files carry `group_tris`; `MeshChunks.splitPaired` puts each tree in the same tile in both, so a tile swaps whole trees. Tiles beyond 200 m (+-10 m so they don't flicker) use the far trees. Trade-off: a visible change past ~200 m (simpler crowns), and a swap when crossing it.
- **Phase 5, lighter shader**: the window code in the fragment shader is now inside `#ifdef WALLS`. The main program skips it; building walls (emit 2) are kept in their own mesh per tile and drawn with a second program compiled with `#define WALLS`. Same picture; every non-wall pixel runs the short shader.
- Context loss: `WorldTiles.forget()` drops tiles without deleting dead buffers. Desktop uses the shared `GpuMesh` / `MeshChunks` (added to the shared list); the smoke run prints vertices and draws per screenshot.
- Not done, and why: car LOD (cars are seen close up in Car Chase, would change the look: ask Mark first); recording rendered once and copied (can't test MediaRecorder here, risk to video quality); sky drawn last (depth changes, risk to the look); cheaper window hash (changes which windows are lit); lighter phone motion blur (Off already exists).

## v2.10.0 (25 Dec 2026): performance phases 0 + 1 (from the frame-pacing audit)
- **Phase 0, measuring**: `FramePerf` (shared, allocation-free): last 240 frame times -> avg / p95 / max, hitches (> 33 ms) in the last 10 s, CPU time for flight+traffic and for issuing draw commands, vertices and draw calls per frame (counted in `GpuMesh.draw`). Phone: Settings > **Performance overlay** (`Fx.showPerf`, two lines above the bottom of the OSD). Laptop: **F3**. No GPU timer queries (not in Android's GLES30 API); frame time minus CPU time ~ graphics chip + waiting for the screen.
- **Phase 1, same picture and gameplay**:
  - Vertex format on the graphics chip 40 -> 20 bytes (`GpuMesh`, phone and laptop): float3 position, normalized signed-byte normal, unsigned-byte colour, emit byte x60 (shader `vEmit = aEmit / 60.0`). Checked on every mesh of every level (1.72M vertices): positions identical, colours identical (all were 8-bit), emit values 0.1...3 exact, normals within 0.37 degrees. Quezon City VBOs 21.5 MB -> 10.8 MB.
  - One reusable upload buffer per scene build (`GpuMesh.freeStaging()` after), instead of a new direct buffer per mesh.
  - `SceneData.solid` emptied after upload (QC: 16 MB of heap freed). A lost GL context rebuilds the level as before.
  - Quezon City **time of day no longer rebuilds the level**: `SceneData.env` is a var; phone `renderer.refreshEnv`, laptop `Scene.refreshEnv()` swap the env and the sky mesh only (`Scenarios.qcEnv()`).
  - Scratch vectors reused in the camera / station-frame code (no per-frame FloatArrays); the Death Star orbit text is re-formatted only when a shown number changes.
- Not done in phase 1: drawing the sky last (needs depth changes, risk to the look) and rewriting the phone HUD's text formatting (measured minor: ~8 short strings 30x a second).

## v2.9.2 (24 Dec 2026): Windows still lagging -> draw smaller when needed
- The 3D view is now always drawn into the MotionBlur off-screen target at `Scene.renderScale` x the window size and scaled up: `MotionBlur.end(..., outW, outH)` (blur on) or new `MotionBlur.endPlain(outW, outH)` (blur off: MSAA resolve + linear blit). Phone app unchanged (defaults).
- `Main.autoResolution()` (once a second): fps < 50 -> scale -0.1 (min 50%); fps >= 58 for 3 s -> +0.05; never above full-HD worth of pixels (high-DPI / 4K laptops). HUD shows `res NN%`.
- Motion blur starts Off on the laptop (B turns it on). Window has no MSAA of its own any more (the off-screen target has 4x).
- HUD picture capped at 1600 px wide and stretched, so big screens don't cost more to redraw/upload.

## v2.9.1 (24 Dec 2026): Windows stutter fix
- Mark: "windows stutters". Cause: the HUD overlay (redrawn 20 times a second) was copied pixel by pixel into a byte buffer through a new full-screen int array each time: ~15-20 ms and 8 MB of garbage per redraw at 1920x1080, so every third frame or so hitched, plus GC pauses. Now `Overlay.upload()` hands the BufferedImage's own int array to OpenGL as GL_BGRA / GL_UNSIGNED_INT_8_8_8_8_REV through a reused direct IntBuffer: ~0.8 ms, no allocation (measured with a JVM benchmark here). Smoke test prints `TIME overlay`.

## v2.9.0 (24 Dec 2026): QC park life, night time, branching trees (from Mark's walking-tour video)
- **Trees rebuilt** (osm_city.py `tree()` + `tube()`): Mark asked for distinct branches and no blocky shapes. 5-sided tapered trunk to a low fork (0.28-0.34 h), three limbs as 3-sided tubes in two segments (steep, then out), each ending in its own canopy lump: 8-sided, puffy (height 0.52-0.62 of radius), wobbly ring. Everything smooth shaded (per-corner normals; `Mesh.tri(..., nrms=)`), lump edges tilted a touch up so undersides aren't black. ~94 triangles per tree; caps 380 park + 380 street (760 trees, 71k triangles).
- **Time of day for Quezon City** (`Scenarios.qcTime`, pref `qcTime`, default Day): phone = the level button **Time: Day / Golden Hour / Night** (reuses tierBtn); laptop = **T**. Night uses CITY_NIGHT (NIGHT with fog 0.004 so the city stays visible).
- **Night lights**: emit marker 3 (FPVC byte 3). Shader (app + desktop): `if (vEmit > 2.5) emit = uNight` before the window branch, so these glow at golden hour (~0.27) and night (1), and are plain coloured by day.
- **Park details** (`models/city/make_qc_park.py` -> `assets/qc_park.fpvsim.bin`, `CityModels.qcPark`, level coordinates): re-runs `osm_city.build()` with the city's settings to get the same trees (`info["tree_spots"]`, dropped from the city file). Inside Elliptical Road (point in its loop, 15-20 m in from the road): 260 lampposts every 26 m along footways/pedestrian/service paths (glowing lanterns); 2.6 km of 0.8 m hedges along footways/promenades within 230 m of the two plazas; fairy-light strings between neighbouring park trees (one per tree, 6-34 m, 0.2 m glowing ribbons); light-wrapped trunks on the 70 trees nearest the plazas; 4 glowing heart arches round Liwasang Aurora; 80 food stalls (body + sloping coloured tarp), 26 umbrellas and 17 white tents along the park roads nearest Liwasang Aurora, with bulb strings along each row; Liwasang Aurora red tiles (its OSM area), 35 m flagpole with the Philippine flag at the centre (-137, 12), a generic bronze figure on a stone pedestal at (-156, 30) (not a likeness). ~62k vertices, 844 colliders.
- Level total ~538k vertices (was ~385k): trees 214k, park 62k, cars 133k. Heaviest level by far; not measured on a phone. If it's slow: lower MAX_TREES / MAX_STREET_TREES, or fewer avenue cars.

## v2.8.0 (24 Dec 2026): QC rain trees, power lines, Quezon City Hall (from Mark's dashcam drive video)
- **Rain trees** (osm_city.py `tree()`): 12-18 m acacias, fork at 0.38 h, three limbs, 2-3 domed 5-sided canopy lumps (3 when crown radius > 9 m), crown radius 0.55-0.7 h but stopped 1.5 m short of building walls. Street trees lean their first lump over the road. Undersides use a fake outward/up normal so canopies seen from below aren't black. Colliders: crown from 0.62 h up (fly under it), trunk. Park spacing 17 m (woods 13 m), street spacing ~19 m, min 10 m apart; caps 600 park + 600 street (1,200 trees, ~41k triangles).
- Street trees and poles may stand on footpaths now: `on_road(p, cars_only=True)` checks car roads only (WALKWAYS excluded).
- **Poles and power lines** (`poles_and_wires()`): concrete posts (9.6 m) every 38 m along primary/secondary/tertiary roads, left side of two-way roads, outer (right) kerb of one-way carriageways (Elliptical Road's outer side, like the video), 1.8 m off the road edge. Cross-arm with 3 wires at 9.15 m (sag 0.55 m) plus a telecom bundle at 6.8 m (sag 0.8 m); wires are 45-degree ribbons (visible from the side and above). Collider boxes ~5 m long round the upper bundle (8.9-9.35 m minus sag): hitting a line is a bump. 262 poles, ~8k triangles.
- **Quezon City Hall** (`models/city/make_qc_cityhall.py` -> `assets/qc_cityhall.fpvsim.bin`, `CityModels.qcCityHall`, already in level coordinates): Wikipedia's 14.6468 N 121.0500 E is ~85 m past the export's south edge, so it stands at (-60, 526) on a paved plaza outside the mapped area. 64 x 18 x 50 m slab (14 floors, windows via emit 2) with roof overhang, orange core to 55 m, ring on top (to ~66 m), slim green glass column at the east end, low white building in front (dark arches + sloping wall; the mural is left as a plain grey panel, not reproduced), yellow covered walkways with a taller gateway, 3 flagpoles (blue, Philippine colours, yellow). ~4k vertices, 18 colliders. Orientation and exact footprint are a best guess from the video.
- Level total ~385k vertices (city 243k, cars ~133k); physics ~100 µs/step with 11.3k colliders (desktop JVM).

## v2.7.0 (24 Dec 2026): Quezon City upgrade (from the "3D city with AI" Shanghai video Mark shared)
- **Windows on every building**, drawn by the shader (no extra triangles): osm_city.py writes emit = 2 on building walls (not roofs, sheds, garages, kiosks, canopies, or walls under 3 m). FPVC keeps the byte as 2. Fragment shader (app FpvGlRenderer + desktop Scene, same code): if vEmit > 1.5 and the face is a wall, cells 2.8 m wide x 3.2 m floors from highp world position along the wall; ground floor = wide shop fronts; glass = dark blue mixed with the fog/sky colour at grazing angles; far away the pattern blends to its average (fwidth) so it doesn't shimmer. Lit windows (warm, ~45% of them, picked by a per-window hash) scale with `uNight`, set from the sun colour's brightness: 0 by day, ~0.3 at golden hour, 1 at night. QC itself stays Day.
- **Building variety**: walls without an OSM colour pick from WALL_PALETTE (white, cream, grey, peach, taupe, sage, terracotta); buildings 24 m and up are glass (GLASS_PALETTE). School/hospital/church etc. keep their own colours.
- **Street trees**: both sides of trunk/primary/secondary/tertiary roads every ~14 m, 2.6 m off the kerb, kept off roads, buildings, the shrine plaza and each other (6 m); up to 1,300 on top of the 1,100 park trees (now 1,842 trees in all).
- **Avenue traffic**: `osm_city.py --carriageways` chains each one-way side of a dual road into its own driving line ("Name#1", "Name#2", longest first), clipped to the map area (ways run past the export's edge). `Scenarios.avenueTraffic()` drives cars along open lines (hidden for the jump back to the start): Commonwealth #1/#2 (Every + Hijet, 2 Every), Quezon Ave #2/#4 (the 4-lane main roads; Every + sports car, Every), North Ave #1/#2 (Every each). East Avenue left out: inside the map it is under 120 m. 15 cars in all.
- City: 173k vertices, 11,058 colliders; level total ~312k vertices with all cars (was ~217k). Test harness QC.kt: walls marked, 3 min of traffic stays on the map and never inside a building.
- Re-run: `python3 models/city/osm_city.py models/city/qc_circle.osm --out out --name qc_circle --skip w5137720,w582383884,w582383885,w582383886,w582383887,w582383888 --clear="-253.7,83.8,72" --paths "Elliptical Road" --carriageways "Commonwealth Avenue;Quezon Avenue;East Avenue;North Avenue" --split-trees` (since 2.11.0; copy all three .fpvsim.bin files to assets).
- Not done: building heights from Overture Maps (no download access from Claude's workspace; heights still OSM / type defaults), a Golden Hour / Night choice for QC (the shader is ready for it).

## v2.6.3 (24 Dec 2026): version + build on the icon
- "ver.G" spot now shows the real version and build (e.g. v2.6.3 / BUILD 16; build = GitHub Actions run number = release tag build-N). `make_icon.py` (cairo, run by hand) writes gabriel_base.png + gabriel_plain.png; `stamp_icon.py VERSION BUILD` (Pillow only) adds the version/build and writes gabriel.png, icon-*.png, gabriel.ico. main.yml runs the stamp in desktop-test and windows before the Gradle build; the stamped icon-256.png also goes to the ci-shots branch. Committed icon files say BUILD dev.

## v2.6.2 (24 Dec 2026): icon lettering
- Icon lettered GABRIEL / FPV / SIM / ver.G over the Neo (Orbitron Black/Bold, SIL OFL, TTFs + OFL-Orbitron.txt in desktop/icons; from the @fontsource/orbitron npm package). White with cyan outline and glow, soft dark shadow. 16/24/32 px icons leave the lettering off (unreadable that small); 48 px and up have it. Layout from Mark's sketch.

## v2.6.1 (24 Dec 2026): Windows icon = DJI Neo top view
- `desktop/icons/make_icon.py` now draws the Neo from straight above, from the app's own Neo scan (assets/neo.json), neon-shaded (cyan edges, green props, flat top shell plain), with a cyan glow, on the same hex badge. Mark asked for it instead of the drawn quad.

## v2.6.0 (24 Dec 2026): Windows laptop version
- **desktop/** = standalone Gradle build (Kotlin JVM 1.9.24, LWJGL 3.3.4: GLFW + OpenGL 3.3 core). Reuses the app's shared code straight from `app/src/main/java` (Scenarios, LowPolyMeshBuilder, FpvPhysicsEngine, Drones, Cars, Cities, DroneModel, AutoPilot, RemoteControllerLink, MotionBlur) and the app's assets as resources, so levels/physics/ships stay identical. Version read from the app's `versionName`.
- Shim `desktop/src/main/kotlin/android/opengl/GLES30.kt` + `Matrix.kt` forwards the GLES calls to LWJGL and rewrites `#version 300 es` to `#version 330 core`. HUD = Java2D image uploaded as a texture (Overlay.kt).
- Main.kt: title screen (level list, craft picker, QR to the APK, controller status + PC IPs), flight HUD, H help, keyboard flying (W/S, arrows, A/D, Space/Shift, 1-3, V, C, Tab, G, E, B, R, F11, Esc). Phone controller = same UDP link (47801, beacon) as the phone sim; phone wins over keys when connected. Altitude on the Death Star = height above the station surface. Opens maximised.
- Icon (2.6.0, replaced in 2.6.1): `desktop/icons/make_icon.py` (original neon quad on a hex badge, cyan #2DE2FF / green #3DFFB0) makes gabriel.png, icon-16..256.png and gabriel.ico.
- CI (main.yml): `desktop-test` builds on Ubuntu and flies a `--smoke` run under Xvfb + Mesa (7 screenshots, force-pushed to the `ci-shots` branch for checking); `windows` packages with jpackage (app-image with its own trimmed Java, no install) and uploads `gabriel-fpv-sim-windows.zip` to the same release as the APK. Link: releases/latest/download/gabriel-fpv-sim-windows.zip.
- Not in the Windows version yet: sounds, Race Setup, 360 cam / Reframe, recording, VR, co-op, sound studio, ENGAGE from the controller phone. Not tested on a real Windows PC (only the Linux software-GL smoke run). Mac version dropped (Mark: "we won't use mac").

## v2.5.0 (24 Dec 2026): flyable ships, film-style trench, station "down", orbital physics
- **Flyable ships**: DroneKind FALCON / XWING / TIE / DELOREAN (isShip): real length as `size`, hitbox radius 12 / 5 / 3.3 / 1.3 m, speedMul 3.0 / 3.5 / 3.5 / 1.41 (DeLorean Sport top speed 141 km/h = 88 mph), agility 0.45 / 0.8 / 0.95 / 0.9. Drawn from the ship FPVC meshes (renderer `shipGpu`), nose follows pitch, banks with roll; Behind camera distance x size*1.43. Title hologram cycles only `DroneKind.DRONES`. ENGAGE is hidden for hitbox > 3.5 m (Falcon, X-wing: wider than the 8 m windows; the TIE fits).
- **Trench rebuilt** (make_deathstar.py, our own design): 40 m wide, floor r 455 (~45 m deep), 907 blocks (walls stacked from the floor, towers on the rims, low floor blocks off the centre lane), 732 lit windows, floor strips; tunnel mouth = hole in the floor (|y| < 13.5, |lon| < 2°) with a glowing frame; collar removed. Fine band radius map `deathstar_band.bin` ("FPVB", 3600 x 85, 0.1°, lat ±4.2°) raycast from the finished mesh; `StationShell.band` uses it within the band. Station decimated to 30k; level ~224k vertices.
- **Station "down"** (`SceneData.upAt`, physics `upAt`/`up`/`head`): on the Death Star up = away from the centre (in the tunnel and hall: +X, along the shaft). Turning is about up, climb along up, camera horizon follows; full forward tilt = straight down (pitch x1.5). Renderer camera, chase camera and drone/ship drawing use the frame. Other levels unchanged (world up). Reframe replay on this level uses the old world camera.
- **Ships fly floor-down**: X-wing + 2 TIEs in the trench (r 476, mid-depth, y 0 / ±7), Falcon + TIE outside (r 610, y 70), DeLorean (r 560, y -170, the other way); roll = acos(y / |p|) so each ship's top points away from the centre.
- **Orbital physics** (physics `orbitGM`, `orbitR0/R1`): GM = 22² x 610 (circular orbit at r 610 = 22 m/s, the ships' speed; surface gravity 1.2 m/s²). Blends in from r 560 to 600: drone handling (velocity lag) fades out, gravity and thrust-as-acceleration fade in (3 m/s² x speedMul, joystick RCS 1 m/s² x speedMul). Periapsis/apoapsis from the two-body orbit, shown on the HUD (`Telemetry.orbitText`). Tested: a no-thrust lap at r 610 takes 174 s and holds radius ±0.2 m; dropped from 800 m you fall and the drone handling catches you at ~572 m; a 2 s prograde burn raises Ap to ~1.9 km. Inspired by JoeyPhatsJr/orbitsim (Mark's reference).

## v2.4.0 (24 Dec 2026): motion blur, smooth ships, trench lap, ENGAGE
- **Motion blur** (MotionBlur.kt): camera motion blur by reprojection. The 3D view is drawn into an off-screen 4x MSAA buffer (falls back to 1x, or no blur, if the phone can't), resolved to colour + depth textures, then one full-screen pass smears each pixel along (this frame's position - last frame's position) found from depth and last frame's view-projection; 12 taps with per-pixel noise offset (smooth streaks, no copies), length capped at 6% of the screen. Shutter 0.5 (Normal) or 1.0 (Strong). Jumps over 5 m (reset, teleport) start sharp. Separate instance for video recording (30 fps, so recordings get a film-like 180° blur). Off in VR goggles. Settings > Motion blur (Off / Normal / Strong), pref `motionBlur`; default Normal, Off if the phone's "remove animations" is on. Mark's reference: AbubakrChan/product-launch-motion does the same idea offline (FFmpeg tmix of sub-frames); not installed, because it is for rendered videos, not a live game.
- **Smooth ships**: make_ships.py shades smooth by angle (40°) and exports corner normals, so curved hulls are smooth and hard edges stay crisp. The Death Star already uses smooth vertex normals.
- **Trench lap**: the tunnel collar's side posts now stop at the trench walls (|y| > 9 m), so the equator trench is open all the way round (tested: full lap at 70 km/h, no bumps). The **Tunnel entrance** gate moved down into the mouth itself (x 468-476).
- **ENGAGE autopilot** (AutoPilot.kt, `SceneData.engage`/`EngageSpot`, renderer `autoStep`): within 80 m of the mouth (495, -2, 0) and outside (x > 470) an ENGAGE button shows (MainActivity, polled every 250 ms). Tapping builds a Catmull-Rom path from the drone (plus 12 m ahead if it points toward the tunnel, plus an approach point at (530, -2, 0) unless it is already in the trench) through fixed waypoints: over the mouth, in, the three baffle windows, round the core, through the Reactor core gate, stop at (-64, 0, 0). 16 m/s outside, easing to 9 m/s inside. Kinematic (physics.follow: no collisions, no gate scoring). TAKE CONTROL hands back with the same speed and direction. Tested from 4 starting spots: no box hits, never into the station, all 5 gates crossed. Button on the sim phone only (the controller phone has no ENGAGE button yet).

## v2.3.0 (24 Dec 2026): Death Star practice stage
- New level `Scenario.DEATH_STAR` ("Death Star (Practice)"), added at the end of the enum. Space: SPACE env (black, fog 0.00022), no floor (floorY -3000), ceiling 3000 m, far plane 3200 m (new `SceneData.ceiling`, `.far`, `.shell`; renderer passes ceiling/shell to physics and uses `sc.far`).
- Station: Mark's STL (deathstar_1_5_10_5, full sphere) at 1,000 m across, centred on (0,0,0), dish to the west (lat 25, lon 177). `models/deathstar/make_deathstar.py`: decimated to 40k triangles with smooth normals and panel/recess shading, the equator band (|y| < 21.8 m, ~2.5 deg) rebuilt from the radius map at 0.75 x 0.5 deg so the visible trench matches the physics, skirt under the band edges, square hole on +X for the tunnel. Asset `deathstar.fpvsim.bin` (FPVC v2, 154k vertices, 3.1 MB).
- Physics: `RadiusMap` (deathstar_r.bin, "FPVR", 720 x 361, 0.5 deg, decimetres; raycast from the full-detail mesh) and `StationShell`: pushes the drone out along the surface normal (from the map's slope), only in the outer 40 m and not inside the tunnel box. Trench ~18 m deep, ~15 m wide; dish floor r 430. ~14 µs per step.
- Reactor tunnel and hall are our own design (not the cutaway poster Mark sent): 30 x 24 m tunnel from x 84 to the collar at 512, light ribs every 25 m, 3 baffle walls with one 8 m window each (Baffle 1-3), 160 m cube hall with a glowing core on a shaft, 4 pylons, "Reactor core" gate on the far side. Outside gates: Orbit North / West / South, North Pole (30 m frames).
- Ships from Mark's STL files at real size (`make_ships.py`): Millennium Falcon 34.75 m, X-wing T-65B 13.4 m (xwing_Rescaled file; the sliced one is the same ship in print parts), TIE fighter 7.24 m (sizes from the starwars.com databank / Wikipedia), DeLorean time machine (flying mode) 4.30 m overall. DeLorean voxel-remeshed (2.2 cm) before cutting down, because the file is many loose open parts. Falcon + X-wing + 3 TIEs loop anticlockwise at r 610, y 70, 22 m/s; DeLorean clockwise at r 560, y -170, 17 m/s. New `Pose.roll` (bank). Ships are chase targets and solid.
- Level total ~238k vertices (holo levels ~240k). Not tested on a phone yet.
- Personal use: Mark said licences don't matter for him; the repo and download link are public. The X-wing was not modelled by us; we waited for his file.

## v2.2.1 (23 Dec 2026): fixed signing key
- APK is now signed with Mark's own fixed key (alias `fpvsim`) from GitHub Secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`. Key and passwords are only in his Secrets folder (personal laptop + USB backup) and GitHub Secrets, never in the repo.
- Builds up to 8 (v2.2.0) used a throwaway debug key per run, so moving to 2.2.1 needs one uninstall (loses saved settings). From 2.2.1 on, updates install over the old app.
- No code changes. versionCode 8.

## v2.2.0 (23 Dec 2026): Car Chase race setup, Quezon City level
- **Race Setup** button (Car Chase only): tick which cars run (sports car, Suzuki Every, Asia Towner, Daihatsu Hijet), number of cars 1-8 (picked cars repeat in order), and time of day Day / Golden Hour / Night. Golden Hour is the default. Saved in prefs `chaseCars`, `chaseCount`, `chaseTime`; Start rebuilds the level (`renderer.rebuildScene`), so the flight restarts.
- Uses the existing GOLDEN and NIGHT lighting (sky, fog, sun). Night adds amber marker lights along both track edges every ~9 m.
- Train start moves forward with more cars, so the drone still starts ~44 m behind the last car.
- Not synced in co-op: each phone uses its own race setup.
- **New level: Quezon City: Memorial Circle** (`Scenario.QC_CIRCLE`, added at the end of the enum). Built with the new **osm-city-builder** skill from Mark's OpenStreetMap export (`models/city/qc_circle.osm`, 14.6476-14.6556 N, 121.0442-121.0569 E): 1.37 x 0.88 km, 1,490 buildings, 574 roads, 1,100 wide shade trees, ~47k triangles, 9,574 box colliders (plus the shrine). Asset `assets/qc_circle.fpvsim.bin` (FPVC v2, 3.1 MB), loaded by `CityModels` (Cities.kt) before levels build. Script `models/city/osm_city.py`, plus `qc_circle.glb` and `qc_circle_top.png`.
  - Quezon Memorial Shrine is a Blender model, `models/city/make_qc_shrine.py` (→ `qc_shrine.glb`, `.blend`, and `assets/qc_shrine.fpvsim.bin`, same FPVC v2 format as the city, ~2k triangles, 22 colliders), loaded by `CityModels.qcShrine` and placed at (-253.7, 83.83). Made from Mark's drone video (Recording_2026-12-23) on the spot OSM gives it (the video confirms it stands west of the Liwasang Aurora plaza, not at the circle's centre): three tapered white 66 m pylons as open frames with cross bars and cap blocks, ring beam at 55-60 m, bronze angels on top (robe, head, raised wings, wreath; to ~73 m), drum with slit windows, 3-step white triangular platform with stairs and dark plaques, red-brick six-point star plaza on dry grass, 3 fountains. Its OSM outlines are left out with `--skip`, and `--clear` keeps trees off the plaza.
  - Big "QC" letters sign (blue Q with a red tail, red C, Blender text on a white base) on the plaza, 19 m in front of the start, from the TikTok walk-through; part of the same Blender model. Start at (-251, 3, 135) facing north.
  - **Traffic on Elliptical Road**: 6 vehicles (3 Suzuki Every minivans, the sports car, Asia Towner, Daihatsu Hijet) drive the one-way 8-lane loop counter-clockwise (right-hand traffic), each in its own lane at a steady 25-40 km/h, spaced evenly round the 1.95 km loop. Path = Elliptical Road centre line saved in the city file by `osm_city.py --paths` (driving direction kept from the one-way ways), read by `CityModels.path()`, driven by `Scenarios.traffic()`. Solid (box colliders). Traffic adds ~69k vertices (level total ~217k, under the holo levels).
  - Trees are now kept off the full road width (segment distance to each road ribbon + 1.5 m), not just near road nodes.
  - The 150 m communication tower (north-west) is now red-and-white banded like the real one in the video; the physics ceiling is 120 m.
  - Lighter haze (CITY_DAY, fog 0.0018). HUD shows "Map data © OpenStreetMap contributors" on this level (ODbL); also in Credits, guide, README.
  - Re-run: `python3 models/city/osm_city.py models/city/qc_circle.osm --out out --name qc_circle --skip w5137720,w582383884,w582383885,w582383886,w582383887,w582383888 --clear="-253.7,83.8,72" --paths "Elliptical Road"`, copy the .fpvsim.bin to assets.
  - Ideas from the videos not built yet: playgrounds, plant-nursery stalls, flag-lined walkway, MRT-7 construction in the Commonwealth median, traffic on the avenues (Commonwealth, Quezon Ave, East/North Ave).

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
- v2.2.0 on a phone: Race Setup dialog, frame rate with 8 cars, how Golden Hour and Night look; Quezon City frame rate (125k vertices, 8k colliders).
- Phone controller on real phones (Wi-Fi latency, sensor feel, hotspot discovery).
- The Gradle/APK build itself (first Actions run), real phone, USB OTG with the controller, GL shaders on a GPU,
  MP4 recording, two-phone co-op, mic recording, in-app ZXing QR.
