# BDJVR

QuickTime VR-style panorama viewer in Java 1.3 for Blu-ray Disc Java. Decodes `1920×1080` JPEGs into 16-bit RGB565 memory and pans in software without a GPU.

## Highlights

- Precomputes `640` column angles and vertical scale values once during startup, then renders a `640×360` view stretched to `1920×1080` with fixed-point row stepping.
- Reuses one `short[]` buffer (`~3.96 MiB`) filled scanline by scanline so tight standalone player heaps avoid out-of-memory errors, with a `PixelGrabber` fallback when needed.
- Applies a 25% darkening mask to odd rows when toggled on. Reading the toggle flag into a local `boolean doScan` once per frame avoids `230,400` repeated `volatile` reads and keeps real hardware near `~25 fps` whether enabled or disabled.
- Handles Blu-ray remote presses through HAVi and DVB event classes rather than AWT listeners.

## Remote Buttons

- **Left / Right (`VK_LEFT`, `VK_RIGHT`)**: Smooth `90°` turn (`4` stops around `360°`).
- **Up (`VK_UP`)**: Next numbered room (`1.jpg` up to `7.jpg`).
- **Down (`VK_DOWN`)**: Previous numbered room.
- **Enter (`VK_ENTER`)**: Wraps back to `1.jpg` when viewing the last image.
- **Green (`VK_COLORED_KEY_1`)**: Turns odd-row 25% scanlines on or off live.

## Repository Folders

- `src/`: Active build with the hoisted scanline toggle and `~25 fps` turn loop.
- `JAR_old/`: Previous JAR (and source code) kept alongside `src/` so visitors can diff changes directly.
- `BDJVR_BDMV/`: Packaged Blu-ray disc layout ready for testing.
- `src/Data/1.jpg` to `7.jpg`: Baseline RGB panorama images (also checked inside JAR paths and `BDMV/AUXDATA/`).

## Tuning Constants

Edit the top of `MyXlet.java` (`1920×1080` output, `640×360` internal view, `110.0` horizontal FOV, `7` images, `4` turn stops, `10` animation steps) to match your own set of baseline RGB panoramas.

## Hardware Tested

- Sony BDP-S6700 (`~25 fps` with scanlines on or off)
- PlayStation 4
- CyberLink PowerDVD
