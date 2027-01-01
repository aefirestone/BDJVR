# Playing Around With BDJVR

This guide walks through how `src/org/homebrew/MyXlet.java` works under the hood, safe tweaks you can test right away, and what to compare against `JAR_old/`.

## What You Can Learn From This Codebase

- **Cylindrical column projection without per-pixel trig:** `buildCylinderTables()` precomputes `colAngleOffset[x]` and `colPitchScale[x]` once at startup for all `640` columns. During each turn frame, `renderFrame()` runs one `Math.atan` per column (`640` calls total) and steps down each column with `16.16` fixed-point integer addition (`yFP += stepFP`).
- **Keeping `1920×1080` textures inside a tight Blu-ray heap:** `Strip565Consumer` implements `ImageConsumer` to stream decoded JPEG rows straight into one reused `short[]` RGB565 array (`~3.96 MiB` at `1920×1080`) instead of letting `PixelGrabber` allocate a second full 32-bit `int[]` buffer (`~7.91 MiB`).
- **Why `volatile` matters inside software pixel loops:** Copying `scanlinesEnabled` into a plain local variable (`boolean doScan = scanlinesEnabled;`) once per `renderFrame()` call prevents `230,400` repeated `volatile` reads per frame (`640 × 360`), keeping turns near `~25 fps` on a Sony BDP-S6700 whether scanlines are on or off.
- **HAVi and DVB input without AWT event listeners:** Remote keys register through `UserEventRepository` and `EventManager` using `HRcEvent` constants, while painting goes through `HComponent.paint(Graphics)` triggered by `repaint()`.

## Easy Experiments to Try

### 1. Change Turn Count and Turn Feel
Near the top of `src/org/homebrew/MyXlet.java`:
- Set `TURN_STEPS = 8;` for `45°` stops around the room instead of `90°` stops (`4`).
- Raise `ANIM_FRAMES` from `10` to `15` for slower, heavier turns, or lower it to `6` for quick snaps.
- Adjust `HFOV_DEGREES` (default `110.0`) to test tighter or wider framing per stop.

### 2. Swap In Your Own Panoramas
- Save equirectangular or wide cylindrical captures as **baseline RGB** JPEGs (avoid progressive or CMYK encoding for Java 1.3 compatibility).
- Name them `1.jpg`, `2.jpg`, ... inside `src/Data/` (or `BDMV/AUXDATA/` on disc) and update `TOTAL_IMAGES` to match your count.

### 3. Tune the Scanline Strength
Inside `renderFrame()`, odd rows (`(y & 1) == 1`) darken `rgb` by `25%` (`75%` brightness):

```java
// 25% dip (default)
rgb = 0xFF000000 | ((rgb & 0x00FFFFFF) - ((rgb >> 2) & 0x003F3F3F));

// 12.5% dip (lighter)
rgb = 0xFF000000 | ((rgb & 0x00FFFFFF) - ((rgb >> 3) & 0x001F1F1F));

// 50% dip (stronger arcade look)
rgb = 0xFF000000 | ((rgb >> 1) & 0x007F7F7F);
```

### 4. Compare `src/` Against `JAR_old/`
Compare `src/org/homebrew/MyXlet.java` against `JAR_old/` to see how `HRcEvent.VK_COLORED_KEY_1` (the **Green** button) and the hoisted local `boolean doScan` flag plug into the original loop without adding per-pixel array lookups or extra trig calls.

## ⚠ Gotchas When Modding on Real Players

- Keep `framePixels` as `int[]` because Java 1.3's `MemoryImageSource` accepts `int[]` or `byte[]`, not `short[]`.
- Always hoist flags read inside `for (int y = 0; y < VIEW_H; y++)` into local variables before entering the `x`/`y` loops.
- Test on standalone hardware (not just PowerDVD) whenever you raise `VIEW_W`/`VIEW_H` or add math inside the `y` loop.
