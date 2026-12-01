# Art prompts – FPV Motion Sim

The 3D worlds are drawn in code, so only these three images have a slot. Generate them with any image
generator, save with the exact file name and size, and put them in the listed folder.

**Style line (add to every prompt):**
> low-poly flat-shaded 3D render, clean geometric facets, soft gradient sky, cinematic FPV drone aesthetic,
> teal #38D9F5 and amber #FFB020 accents on deep navy #0E1A2B, crisp, no text, no logos, no watermark

---

## 1. App icon foreground
- File: `ic_launcher_fg.png` – 432 × 432 px, transparent background
- Folder: `app/src/main/res/drawable-nodpi/` **and delete** `app/src/main/res/drawable/ic_launcher_fg.xml`
- Keep the drone inside the middle 288 × 288 px (Android crops the edges into circles/squircles).

> A single small cinewhoop FPV drone seen from slightly above, four ducted propeller guards glowing teal,
> amber body, centered, front-facing, on a transparent background, icon-ready silhouette + style line

## 2. Title screen background
- File: `title_bg.jpg` – 1920 × 1080 px
- Folder: `app/src/main/assets/` (create the folder). The app picks it up automatically and darkens it so the buttons stay readable.

> Wide cinematic establishing shot of a low-poly cliffside wedding venue at golden hour, floral arch and
> rows of white chairs, string lights, a small FPV drone flying low through the arch toward the camera,
> sea and faceted mountains in the distance, empty space in the center for a title + style line

## 3. QR card banner
- File: `card_art.jpg` – 1200 × 400 px
- Folder: repo root (next to `qr-card.html`). The card shows it above the title when present.

> Panoramic low-poly montage strip: racing gates glowing neon, a sports car on a winding mountain road,
> a concert stage with spotlight beams, a skatepark bowl and a yacht marina, all blending left to right,
> FPV drone silhouette in the middle + style line
