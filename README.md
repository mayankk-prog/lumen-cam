# Lumina Cam

A fast camera app for Android (built for the Samsung Galaxy M55s, works on any Android 8+ phone).

- **Quality engine (the part aimed at beating the stock camera)**
  - **HQ ×4 / Max ×8**: shoots 4 or 8 frames, picks the sharpest as reference, aligns the rest (sub-pixel), rejects anything that moved, and merges on the GPU in half-float precision. Noise drops roughly by the square root of the frame count, shadows come out cleaner, fine detail survives. Shutter takes ~2-4 s: hold steady until the "Processing" label disappears.
  - **HDR**: takes under / normal / over exposures and fuses them (exposure fusion), keeping highlights and shadows the single shot loses.
  - **Night**: the phone's own night mode if Samsung exposes it, otherwise an 8-frame stack with extra shadow lift.
  - Edge-preserving denoise + noise-aware sharpening on every photo, tuned lighter on stacked frames.
- **Live GPU filters** – 14 looks (Natural Pro, Vivid, HDR Pop, Film Gold, Cinema, Moody, Noir…) graded in one shader pass, so the preview stays smooth and recorded **video has the filter baked in**.
- **Tune** – brightness, contrast, colour, warmth, sharpness, vignette, grain, all live.
- **AI Enhance** – analyses each photo (histogram, colour cast) and auto-corrects exposure, levels, shadows/highlights, white balance. Applied at full resolution on the GPU.
- **HDR** – uses the phone's own multi-frame HDR when the camera exposes it, otherwise GPU shadow/highlight tone-mapping.
- **Night** – phone's night mode when exposed to third-party apps (the tab only appears if it is).
- **Portrait** – on-device person segmentation (ML Kit) + GPU bokeh with adjustable blur.
- **Pro** – manual ISO, shutter, focus, EV, white balance, via Camera2.
- **Video** – 720p / 1080p / 4K with stabilisation, filters recorded in.
- Lens buttons (.5x / 1x / 2x) when Samsung exposes the ultrawide camera to apps, tap-to-focus, pinch zoom, timer, grid, flash.

Photos save to DCIM/LuminaCam, videos to Movies/LuminaCam.

## Get the APK on your phone (no PC needed)

1. Create a new **private** repo on GitHub (github.com/new).
2. Upload everything in this folder (keep the `.github` folder). From a phone browser: *Add file → Upload files*; easier on a laptop, or use `git push`.
3. Open the **Actions** tab → **Build APK** → wait ~5 min for the green tick.
   (If it doesn't start by itself: *Run workflow*.)
4. Open the repo's **Releases** page → *Lumina Cam (latest build)* → tap `app-release.apk` → install
   (allow "install unknown apps" for your browser when asked).
5. Later builds install over the old one automatically (same signing key).

If the build fails, open the failed step in Actions, copy the red error text and send it to me.

## Notes
- `app/lumina.jks` is a hobby signing key committed on purpose so updates install over each other. Keep the repo private.
- RAW/DNG capture is not included (CameraX does not expose it).
