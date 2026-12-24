# Gabriel FPV Sim

Low-poly FPV drone simulator for Android, flown with a **DJI RC Motion 3** over a USB OTG cable
(or the on-screen touch sticks). Created by **Mark Dave**.

**Windows laptop version:** download `gabriel-fpv-sim-windows.zip` from
https://github.com/gnotesamsung7-hue/fpv-motion-sim/releases/latest/download/gabriel-fpv-sim-windows.zip ,
extract it and run **Gabriel FPV Sim**. Your phone is the controller over Wi-Fi. Built by the same GitHub Actions run as the APK.

**How to use the app: see the [User Guide](USER_GUIDE.md).** This README covers setup (GitHub, building, installing).

Scenarios: Gap Practice (Wide / Med / Tight), Car Chase (drift circuit: pick the cars, 1-8 of them, Day / Golden Hour / Night), Quezon City: Memorial Circle (real map), Death Star (Practice, in space), Wedding, Real Estate one-take, Concert,
Skatepark, Beach Resort & Marina, Gate Arena, plus **Holo Gap Run (Neo)** and **Holo Drift Chase (Avata)**
built from the GabrielFPV portfolio's 3D scans. Fly the DJI Neo, Avata or **Avata 360** in any level; the Avata 360
has a 360° camera mode (look anywhere while flying) and **Reframe** (replay the flight, pick the angle, record it).
FPV or behind-the-drone view, Cine / Normal / Sport rates,
VR split-screen, framing guides, flight recording to MP4, Wi-Fi co-op, sound studio, light and dark themes,
and the FX pack (start animation, tap effects, sound effects, spinning hologram on the menu).

---

## 1. Put the project on GitHub (once)

1. Sign in at **github.com** as `gnotesamsung7-hue`.
2. Top-right **+** → **New repository**.
   - Repository name: `fpv-motion-sim` (exactly this, or the QR code will point to the wrong place)
   - Public
   - Do **not** tick "Add a README"
   - Click **Create repository**.
3. On the new empty repo page, click the link **uploading an existing file**.
4. Unzip `fpv-motion-sim.zip` on your laptop. Open the unzipped `fpv-motion-sim` folder, select **everything
   inside it** (including the `.github` folder) and drag it into the browser window.
5. Wait until all files show in the list, then click **Commit changes**.

## 2. Let GitHub build the APK

1. Click the **Actions** tab of the repo. A run called **Build APK** starts by itself.
   (If GitHub asks to enable workflows, click the green button to allow them.)
2. Wait for the green tick (about 5–8 minutes the first time).
3. If it turns red, open the run, click the failed step, copy the log and send it to me.

## 3. Download the APK

Pick any of these:
- **Releases** (right side of the repo page) → newest **Gabriel FPV Sim build N** → tap `fpv-motion-sim.apk`.
- **Actions** → the green run → scroll to **Artifacts** → `fpv-motion-sim-apk` (a .zip with `app-debug.apk` inside).
- **Scan the QR code** (in the app under *Share App*, or print `qr-card.html`). It always gives the newest build.

## 4. Install on the phone (sideload)

1. Open the download on the phone and tap the APK.
2. If Android warns about unknown apps: **Settings** → allow **Install unknown apps** for your browser or Files app → go back → **Install**.
3. Open **Gabriel FPV Sim**. The title screen shows the version and the credits.

> Updating later: without a signing key (section 6), every new build has a different signature,
> so Android says "App not installed". Uninstall the old app first. This deletes the app's saved settings
> (byte offsets, calibration, your recorded sounds).

## 5. Fly with a second phone as the controller (recommended)

Tested Dec 2026: the RC Motion 3 sends no trigger or motion data over USB (only a fixed 13-byte status),
so a second phone stands in for it.

1. Install Gabriel FPV Sim on **both** phones.
2. Put both phones on the same Wi-Fi, **or** turn on the hotspot on one phone and connect the other to it.
3. On the phone you'll **hold**: open the app → **Phone Controller** → **This phone is the controller**.
4. On the phone you'll **watch**: open the app and tap **FLY**. Within a few seconds the top-left button turns
   green: `Phone ✓ 60 Hz`.
5. Hold the controller phone like the Motion 3 grip: **right hand, phone upright, screen facing right, back in your palm**.
   Hold it at your normal resting angle (e.g. 10° tilted) and tap **Zero / Level**. The app remembers it.
   - Tilt your wrist forward = dive, back = climb
   - Tip the top of the phone right / left = bank and turn
   - **Cruise control:** each **Volume +** press = 10% faster, each **Volume −** press = 10% slower (hold to keep
     stepping). Below 0% you fly backward. The speed stays until you change it. **Stop** sets it to 0.
   - Thumb on the screen: mini joystick at the top for altitude (up/down) and sideways slide (left/right)
   - The **TRIGGER** bar below the joystick adds a boost on top of the cruise speed (slide up, springs back)
   - **Reset drone** puts the drone back at the start
6. If the controller keeps saying "Searching…", tap **Type sim IP** and type the IP shown on the simulator phone
   under **Menu → Phone Controller**.

## 5b. DJI RC Motion 3 over USB (not working with current firmware)

1. Turn the motion controller on.
2. Plug it into the phone with a **USB-C OTG** cable/adapter.
3. Android asks to open Gabriel FPV Sim for this device → **OK** (tick "always" if offered).
   Or tap **Connect OTG** in the top bar. If several USB devices are attached, pick the DJI one from the list.
4. The button turns green: `USB ✓ 60 Hz`. The touch sticks disappear while USB data is arriving.

**First-time byte mapping.** DJI does not publish the USB packet layout, so map it once:
1. Tap **Bytes**. The panel shows the raw bytes 0–31 live, in hex and decimal.
2. Squeeze the trigger slowly. Watch which byte goes from ~0 to ~255. Set **Trigger** to that index with − / +.
3. Tilt your wrist forward/back. Find the pair of bytes that changes smoothly; set **Pitch** to the first byte of the pair.
4. Roll your wrist left/right; set **Roll** the same way.
5. Push the mini joystick left/right and up/down; set **Joy X** and **Joy Y**.
6. If a direction is backwards, tap **Pitch: normal / Roll: normal** to invert it. Use **× / ÷** if the
   IMU angles are too small or too large (wrist at 45° should show about 45° in the green line).
7. Hold the controller level and tap **Zero / Calibrate**.

Everything saves automatically. If the panel shows **no bytes at all**, your controller firmware may not
send data over USB. Tell me what the USB button and the device list show.

## 6. Optional: fixed signing key (updates without uninstalling)

The repo is public, so the key goes in **GitHub Secrets**, never in the files.
Ask me to generate a keystore for you. Save the file and its passwords in `Documents\Secrets\fpv-motion-sim\`
on your personal laptop (add a line to `README.txt` there and copy the folder to your USB backup).
Then add these four secrets:
**Settings** → **Secrets and variables** → **Actions** → **New repository secret**:

| Name | Value |
|---|---|
| `KEYSTORE_BASE64` | the long base64 text of the keystore file |
| `KEYSTORE_PASSWORD` | keystore password |
| `KEY_ALIAS` | key alias |
| `KEY_PASSWORD` | key password |

The next build uses it automatically. **Keep a backup of the keystore file and passwords** somewhere safe
(e.g. a password manager). If you lose them, everyone has to uninstall to update again.
The first install with the new key also needs one uninstall of the old (debug-signed) app.

## 7. Controls

| Input | Controller | Touch fallback |
|---|---|---|
| Forward thrust | Trigger | THR slider (stays where you leave it) |
| Climb / dive angle | Wrist pitch | Right stick up/down |
| Bank + turn | Wrist roll | Right stick left/right |
| Altitude | Mini joystick up/down | Left stick up/down |
| Sideways crab slide | Mini joystick left/right | Left stick left/right |

Top bar: USB · Scenario · Gap tier (Gaps) / Cars Slow-Fast (car chases) · Rate · View (FPV / Behind) ·
Drone (Neo / Avata / Avata 360) · Cam 360° / Single Lens and Reframe (Avata 360) ·
Zero / Calibrate · Reset Position · ● REC · Grid · VR · Bytes · Menu.

Menu (title screen): FLY · Phone Controller · Wi-Fi Co-op · Sound Studio · Settings (theme, effects, volume, mute) ·
Share App (QR) · Credits, with the Neo / Avata / Avata 360 hologram on the right (drag to rotate, pinch to zoom).

**Chase cars:** `models/cars/` holds `make_chase_cars.py` (turns the three STL files into the app's car files), `make_every.py` (the modelled Suzuki Every), plus each car's `.glb`
and `.blend`. Run it the same way with the STL folder and an output folder, then copy the three `.json` files to `app/src/main/assets/`.

**Real places:** `models/city/` holds `osm_city.py` (OpenStreetMap export to 3D city), the Quezon City export `qc_circle.osm`,
the Blender script for the Quezon Memorial Shrine `make_qc_shrine.py` (with its `.glb` and `.blend`; run with `python3 make_qc_shrine.py out` after `pip install bpy`),
and the result as `.glb` and a top-view picture. Map data © OpenStreetMap contributors, ODbL (openstreetmap.org/copyright).
Run `python3 models/city/osm_city.py models/city/qc_circle.osm --out out --name qc_circle --skip w5137720,w582383884,w582383885,w582383886,w582383887,w582383888 --clear="-253.7,83.8,72" --paths "Elliptical Road"` and copy `out/qc_circle.fpvsim.bin` to `app/src/main/assets/`.

**Death Star stage:** `models/deathstar/` holds `make_deathstar.py` (Mark's Death Star STL to a 1 km station with a tunnel hole,
plus the surface radius map the physics uses) and `make_ships.py` (his Millennium Falcon, X-wing, TIE fighter and DeLorean STL files
at real size), with each model's `.glb` and `.blend`. Run with `python3 make_deathstar.py -- <deathstar_1_5_10_5.stl> out` and
`python3 make_ships.py -- <folder with the STL files> out` (after `pip install bpy`), then copy `out/*.fpvsim.bin` and `out/deathstar_r.bin`
to `app/src/main/assets/`. The source STL files are Mark's own and are not in the repo; personal use only.

**Avata 360 model:** `models/avata360/` holds the Blender script, `.glb` and `.blend`. To change the model, edit
`make_avata360.py`, run it with Blender's Python (`pip install bpy`, then `python3 make_avata360.py out`) on a personal
computer, and copy `out/avata360.json` to `app/src/main/assets/`.

**Recording:** ● REC saves the clean camera view (no OSD) as a 1280×720 MP4 to *Movies/Gabriel FPV Sim*.

**Phone controller:** see section 5. It takes priority over USB and the touch sticks.

**Wi-Fi co-op:** Menu → Wi-Fi Co-op. One phone hosts, the other joins (same Wi-Fi, or join the host's
hotspot). You see each other's drone; the friend follows the host's scenario and timing.

**Sound studio:** Menu → Sound Studio. Record your own voice for gap cleared, clip, streak, start,
controller connected, recording, the start animation, button taps and screen changes. Reset goes back to the built-in sounds.
