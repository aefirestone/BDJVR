# BDJVR

**BDJVR** is a lightweight, QuickTime VR-style 360° panorama viewer written in Java 1.3 for **Blu-ray Disc Java (BD-J)**. It decodes full `1920×1080` panoramic JPEGs into packed 16-bit RGB565 memory and pans smoothly in software using a fixed-point cylindrical column lookup table, no 3D GPU or external dependencies required.

## Features

- **Software 360° panning:** Precomputes `640` column angles and vertical foreshortening scales once at startup (`initXlet`), then steps vertically with 16.16 fixed-point integer math (`yFP += stepFP`) into a `640×360` render buffer stretched to `1920×1080`.
- **Low heap usage for standalone players:** Streams decoded JPEG scanlines through a custom `ImageConsumer` (`Strip565Consumer`) straight into a single reused `short[]` RGB565 array (`~3.96 MiB` at `1920×1080`), avoiding `java.lang.OutOfMemoryError: [I` on players with tight Java heaps. Falls back to `PixelGrabber` if an `ImageProducer` completes with zero rows.
- **Live 25% scanline toggle:** Precomputes normal and dimmed (`75%` brightness) channel lookup tables (`1 KB` total) and toggles alternating scanlines on and off live with the remote's **Green** button.
- **HAVi / DVB remote handling:** Reads input through `org.dvb.event.EventManager`, `UserEventRepository`, and `HRcEvent` without relying on `java.awt.event.*` listeners.

## Controls

| Button | HAVi Constant | Action |
| :--- | :--- | :--- |
| **Left / Right** | `VK_LEFT` / `VK_RIGHT` | Smoothly turns `90°` left or right (`4` stops per full `360°` spin) |
| **Up** | `VK_UP` | Advances to the next panorama (`1.jpg` → `7.jpg`) |
| **Down** | `VK_DOWN` | Steps back to the previous panorama (`7.jpg` → `1.jpg`) |
| **Enter / OK** | `VK_ENTER` | Loops back to `1.jpg` when viewing the last image (`7.jpg`) |
| **Green** | `VK_COLORED_KEY_1` | Toggles the 25% horizontal scanline filter on or off |

## Project Layout

```text
BDJVR/
└── src/
    ├── Data/
    │   ├── 1.jpg
    │   ├── 2.jpg
    │   ├── 3.jpg
    │   ├── 4.jpg
    │   ├── 5.jpg
    │   ├── 6.jpg
    │   └── 7.jpg
    └── org/
        └── homebrew/
            └── MyXlet.java
```

### Asset Lookup Paths

When loading image `index` (`1` through `7`), `openJpegStream()` checks the packaged JAR first and then falls back to disc paths:

1. `/Data/<index>.jpg`, `Data/<index>.jpg`, and `/org/homebrew/Data/<index>.jpg` inside the JAR
2. `Data/<index>.jpg` and `BDMV/AUXDATA/<index>.jpg` on disc (including relative to `bluray.vfs.root`)

> **Tip:** Save source JPEGs as **baseline RGB** rather than progressive or CMYK so Java 1.3's built-in image decoder reads every file cleanly.

## Configuration

Key settings live at the top of `src/org/homebrew/MyXlet.java`:

```java
private static final int SCREEN_W = 1920;
private static final int SCREEN_H = 1080;

private static final int VIEW_W = 640;
private static final int VIEW_H = 360;

private static final double HFOV_DEGREES = 122.0;
private static final double START_YAW_DEGREES = 13.0;
private static final double PITCH_OFFSET_DEGREES = -24.0;
private static final int TOTAL_IMAGES = 7;
private static final int TURN_STEPS = 4;
private static final int ANIM_FRAMES = 10;
```

- Adjust `TOTAL_IMAGES` to match the number of numbered JPEGs (`1.jpg` .. `N.jpg`) in `Data/`.
- Adjust `HFOV_DEGREES`, `START_YAW_DEGREES`, and `PITCH_OFFSET_DEGREES` to tune framing and initial camera orientation.
- Set `scanlinesEnabled = true;` if you want the 25% scanline filter turned on at launch.

## Tested Targets

- **Sony BDP-S6700** (standalone Blu-ray player)
- **PlayStation 4**
- **CyberLink PowerDVD**
