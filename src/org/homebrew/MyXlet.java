package org.homebrew;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Image;
import java.awt.Toolkit;
import java.awt.image.ColorModel;
import java.awt.image.ImageConsumer;
import java.awt.image.ImageProducer;
import java.awt.image.MemoryImageSource;
import java.awt.image.PixelGrabber;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.Hashtable;
import javax.tv.xlet.Xlet;
import javax.tv.xlet.XletContext;
import javax.tv.xlet.XletStateChangeException;
import org.dvb.event.EventManager;
import org.dvb.event.UserEvent;
import org.dvb.event.UserEventListener;
import org.dvb.event.UserEventRepository;
import org.havi.ui.HComponent;
import org.havi.ui.HScene;
import org.havi.ui.HSceneFactory;
import org.havi.ui.HSceneTemplate;
import org.havi.ui.event.HRcEvent;

public class MyXlet implements Xlet, UserEventListener, Runnable {

    private static final int SCREEN_W = 1920;
    private static final int SCREEN_H = 1080;

    // Internal render buffer stretched to 1920x1080 (source JPEGs stay full 1920x1080)
    private static final int VIEW_W = 640;
    private static final int VIEW_H = 360;

    private static final double HFOV_DEGREES = 122.0;
    private static final double START_YAW_DEGREES = 13.0;
    private static final double PITCH_OFFSET_DEGREES = -24.0;
    private static final int TOTAL_IMAGES = 7;
    private static final int TURN_STEPS = 4; // 4 turns = full 360 degrees
    private static final int ANIM_FRAMES = 10;

    private HScene scene;
    private PanoView view;
    private UserEventRepository repo;

    private int[] framePixels;
    private MemoryImageSource frameSource;
    private Image frameImage;

    private short[] srcPixels;
    private int srcW;
    private int srcH;

    // Cylindrical column lookup tables (precomputed once for VIEW_W columns)
    private double[] colAngleOffset; // radians relative to camera yaw
    private double[] colPitchScale;  // vertical tangent scale per column
    private int[] colSrcX;           // reused per-frame source column indices
    private int[] rowSrcY;           // reused per-column source row indices

    private int currentImageIndex = 1;
    private int currentTurnStep = 0;

    private double currentYaw = 0.0;
    private double startYaw = 0.0;
    private double targetYaw = 0.0;
    private int animStep = ANIM_FRAMES;

    private volatile boolean running = false;
    private volatile boolean dirty = true;
    private volatile String statusMessage = "Starting...";
    private volatile boolean scanlinesEnabled = false;
    private int[] lutR = new int[32];
    private int[] lutG = new int[64];
    private int[] lutB = new int[32];
    private int[] dimR = new int[32];
    private int[] dimG = new int[64];
    private int[] dimB = new int[32];

    private Thread renderThread;

    private class PanoView extends HComponent {
        public void paint(Graphics g) {
            if (frameImage != null && srcPixels != null) {
                g.drawImage(frameImage, 0, 0, SCREEN_W, SCREEN_H, null);
            } else {
                g.setColor(new Color(16, 32, 64));
                g.fillRect(0, 0, SCREEN_W, SCREEN_H);
                g.setColor(Color.WHITE);
                g.drawString("BDJVR: " + statusMessage, 80, 120);
            }
        }
    }

    private static short pack565(int argb) {
        int r = (argb >> 19) & 0x1F;
        int g = (argb >> 10) & 0x3F;
        int b = (argb >> 3) & 0x1F;
        return (short) ((r << 11) | (g << 5) | b);
    }

    private static final class Strip565Consumer implements ImageConsumer {
        ImageProducer producer;
        short[] target;
        ColorModel defaultModel;
        int width;
        int height;
        int rowsReceived = 0;
        volatile boolean done = false;
        volatile String error = null;

        Strip565Consumer(ImageProducer producer, short[] existing) {
            this.producer = producer;
            this.target = existing;
        }

        public void setDimensions(int w, int h) {
            width = w;
            height = h;
            int needed = w * h;
            if (target == null || target.length != needed) {
                target = null;
                System.gc();
                target = new short[needed];
            }
        }

        public void setProperties(Hashtable props) {
        }

        public void setColorModel(ColorModel model) {
            defaultModel = model;
        }

        public void setHints(int hintflags) {
        }

        public void setPixels(int x, int y, int w, int h, ColorModel model,
                              byte[] pixels, int off, int scansize) {
            if (target == null) {
                return;
            }
            ColorModel cm = (model != null) ? model : defaultModel;
            for (int row = 0; row < h; row++) {
                int dstRow = (y + row) * width + x;
                int srcRow = off + row * scansize;
                for (int col = 0; col < w; col++) {
                    int b = pixels[srcRow + col] & 0xFF;
                    int argb = (cm != null) ? cm.getRGB(b) : (0xFF000000 | (b << 16) | (b << 8) | b);
                    target[dstRow + col] = pack565(argb);
                }
            }
            rowsReceived += h;
        }

        public void setPixels(int x, int y, int w, int h, ColorModel model,
                              int[] pixels, int off, int scansize) {
            if (target == null) {
                return;
            }
            ColorModel cm = (model != null) ? model : defaultModel;
            boolean direct = (cm == null || cm == ColorModel.getRGBdefault());
            for (int row = 0; row < h; row++) {
                int dstRow = (y + row) * width + x;
                int srcRow = off + row * scansize;
                for (int col = 0; col < w; col++) {
                    int raw = pixels[srcRow + col];
                    int argb = direct ? raw : cm.getRGB(raw);
                    target[dstRow + col] = pack565(argb);
                }
            }
            rowsReceived += h;
        }

        public void imageComplete(int status) {
            if (producer != null) {
                producer.removeConsumer(this);
            }
            if ((status & (IMAGEERROR | IMAGEABORTED)) != 0 && rowsReceived == 0) {
                error = "JPEG decode aborted (status " + status + ")";
            }
            done = true;
        }
    }

    public void initXlet(XletContext ctx) throws XletStateChangeException {
        HSceneFactory factory = HSceneFactory.getInstance();
        HSceneTemplate template = new HSceneTemplate();
        template.setPreference(
            HSceneTemplate.SCENE_PIXEL_DIMENSION,
            new Dimension(SCREEN_W, SCREEN_H),
            HSceneTemplate.REQUIRED
        );
        scene = factory.getBestScene(template);
        if (scene == null) {
            scene = factory.getDefaultHScene();
        }
        scene.setBounds(0, 0, SCREEN_W, SCREEN_H);
        scene.setLayout(null);
        scene.setVisible(false);

        view = new PanoView();
        view.setBounds(0, 0, SCREEN_W, SCREEN_H);
        scene.add(view);

        framePixels = new int[VIEW_W * VIEW_H];
        frameSource = new MemoryImageSource(VIEW_W, VIEW_H, framePixels, 0, VIEW_W);
        frameSource.setAnimated(true);
        frameSource.setFullBufferUpdates(true);
        frameImage = Toolkit.getDefaultToolkit().createImage(frameSource);

        buildCylinderTables();

        repo = new UserEventRepository("BDJVRKeys");
        repo.addKey(HRcEvent.VK_LEFT);
        repo.addKey(HRcEvent.VK_RIGHT);
        repo.addKey(HRcEvent.VK_UP);
        repo.addKey(HRcEvent.VK_DOWN);
        repo.addKey(HRcEvent.VK_ENTER);
        repo.addKey(HRcEvent.VK_COLORED_KEY_1); // Green button toggles 25% scanlines

        for (int i = 0; i < 32; i++) {
            int v = (i << 3) | (i >> 2);
            int d = (v * 3) >> 2;
            lutR[i] = 0xFF000000 | (v << 16);
            dimR[i] = 0xFF000000 | (d << 16);
            lutB[i] = v;
            dimB[i] = d;
        }
        for (int i = 0; i < 64; i++) {
            int v = (i << 2) | (i >> 4);
            int d = (v * 3) >> 2;
            lutG[i] = v << 8;
            dimG[i] = d << 8;
        }

    }

    public void startXlet() throws XletStateChangeException {
        EventManager.getInstance().addUserEventListener(this, repo);
        scene.setVisible(true);
        view.setVisible(true);
        view.repaint();

        running = true;
        dirty = true;
        renderThread = new Thread(this);
        renderThread.start();
    }

    public void pauseXlet() {
        running = false;
        EventManager.getInstance().removeUserEventListener(this);
        if (scene != null) {
            scene.setVisible(false);
        }
    }

    public void destroyXlet(boolean unconditional) throws XletStateChangeException {
        running = false;
        EventManager.getInstance().removeUserEventListener(this);
        if (scene != null) {
            scene.setVisible(false);
            HSceneFactory.getInstance().dispose(scene);
            scene = null;
        }
        srcPixels = null;
        framePixels = null;
        frameImage = null;
        frameSource = null;
    }

    private void buildCylinderTables() {
        colAngleOffset = new double[VIEW_W];
        colPitchScale = new double[VIEW_W];
        colSrcX = new int[VIEW_W];
        rowSrcY = new int[VIEW_H];

        double halfFovX = Math.tan((HFOV_DEGREES * 0.5) * Math.PI / 180.0);
        double aspect = (double) VIEW_H / (double) VIEW_W;
        double halfFovY = halfFovX * aspect;

        for (int x = 0; x < VIEW_W; x++) {
            double nx = 2.0 * ((x + 0.5) / (double) VIEW_W) - 1.0;
            double px = nx * halfFovX;
            colAngleOffset[x] = Math.atan(px);
            colPitchScale[x] = halfFovY / Math.sqrt(px * px + 1.0);
        }

    }

    private InputStream openJpegStream(int index) {
        String name = index + ".jpg";
        String[] resPaths = new String[] {
            "/Data/" + name,
            "Data/" + name,
            "/org/homebrew/Data/" + name
        };
        for (int i = 0; i < resPaths.length; i++) {
            InputStream in = MyXlet.class.getResourceAsStream(resPaths[i]);
            if (in != null) {
                return in;
            }
        }

        String vfsRoot = System.getProperty("bluray.vfs.root");
        String[] diskPaths = new String[] {
            "Data/" + name,
"BDMV/AUXDATA/" + name,
vfsRoot != null ? vfsRoot + "/BDMV/AUXDATA/" + name : null,
vfsRoot != null ? vfsRoot + "/Data/" + name : null
};
for (int i = 0; i < diskPaths.length; i++) {
if (diskPaths[i] == null) {
continue;
}
try {
File f = new File(diskPaths[i]);
if (f.exists()) {
return new FileInputStream(f);
}
} catch (Throwable ignored) {
}
}
return null;
}
private byte[] readAllBytes(InputStream in) throws Exception {
ByteArrayOutputStream out = new ByteArrayOutputStream(65536);
byte[] buf = new byte[16384];
int n;
while ((n = in.read(buf)) != -1) {
out.write(buf, 0, n);
}
return out.toByteArray();
}
private void loadPanorama(int index) {
statusMessage = "Loading Data/" + index + ".jpg...";
view.repaint();
InputStream in = null;
Image img = null;
byte[] jpegBytes = null;
try {
in = openJpegStream(index);
if (in == null) {
srcPixels = null;
statusMessage = "Missing Data/" + index + ".jpg in JAR or BDMV/AUXDATA";
dirty = true;
return;
}
jpegBytes = readAllBytes(in);
in.close();
in = null;
Toolkit tk = Toolkit.getDefaultToolkit();
img = tk.createImage(jpegBytes);
// Start production directly without racing tk.prepareImage on the same source
ImageProducer prod = img.getSource();
Strip565Consumer consumer = new Strip565Consumer(prod, srcPixels);
srcPixels = null;
prod.startProduction(consumer);
int waitTicks = 0;
while (!consumer.done && waitTicks < 1000) {
Thread.sleep(10L);
waitTicks++;
}
if (consumer.target != null && consumer.width > 0 && consumer.rowsReceived > 0) {
srcW = consumer.width;
srcH = consumer.height;
srcPixels = consumer.target;
statusMessage = "";
} else {
// Fallback single-pass PixelGrabber if ImageProducer ended with rows=0
img.flush();
img = tk.createImage(jpegBytes);
PixelGrabber probe = new PixelGrabber(img, 0, 0, -1, -1, false);
probe.grabPixels();
int w = probe.getWidth();
int h = probe.getHeight();
if (w > 0 && h > 0) {
int[] temp = new int[w * h];
PixelGrabber grabber = new PixelGrabber(img, 0, 0, w, h, temp, 0, w);
if (grabber.grabPixels()) {
short[] packed = new short[w * h];
for (int i = 0; i < packed.length; i++) {
packed[i] = pack565(temp[i]);
}
temp = null;
srcW = w;
srcH = h;
srcPixels = packed;
statusMessage = "";
}
}
if (srcPixels == null) {
statusMessage = (consumer.error != null ? consumer.error : "Decode failed")
+ " (bytes=" + jpegBytes.length + ", rows=" + consumer.rowsReceived + ")";
dirty = true;
return;
}
}
} catch (Throwable t) {
srcPixels = null;
statusMessage = t.getClass().getName() + ": " + t.getMessage();
} finally {
if (in != null) {
try {
in.close();
} catch (Throwable ignored) {
}
}
if (img != null) {
img.flush();
}
jpegBytes = null;
System.gc();
}
        double startRad = START_YAW_DEGREES * Math.PI / 180.0;
        currentTurnStep = 0;
        currentYaw = startRad;
        startYaw = startRad;
        targetYaw = startRad;
        animStep = ANIM_FRAMES;
        dirty = true;
    }
public void userEventReceived(UserEvent e) {
if (e.getType() != HRcEvent.KEY_PRESSED) {
return;
}
int code = e.getCode();
double stepRad = (2.0 * Math.PI) / (double) TURN_STEPS;
if (code == HRcEvent.VK_RIGHT) {
currentTurnStep = (currentTurnStep + 1) % TURN_STEPS;
startYaw = currentYaw;
targetYaw = currentYaw + stepRad;
animStep = 0;
dirty = true;
} else if (code == HRcEvent.VK_LEFT) {
currentTurnStep = (currentTurnStep + TURN_STEPS - 1) % TURN_STEPS;
startYaw = currentYaw;
targetYaw = currentYaw - stepRad;
animStep = 0;
dirty = true;
} else if (code == HRcEvent.VK_UP) {
if (currentImageIndex < TOTAL_IMAGES) {
currentImageIndex++;
statusMessage = "";
srcPixels = null;
dirty = true;
}
} else if (code == HRcEvent.VK_DOWN) {
if (currentImageIndex > 1) {
currentImageIndex--;
statusMessage = "";
srcPixels = null;
dirty = true;
}
} else if (code == HRcEvent.VK_ENTER) {
if (currentImageIndex == TOTAL_IMAGES) {
currentImageIndex = 1;
statusMessage = "";
srcPixels = null;
dirty = true;
}
        } else if (code == HRcEvent.VK_COLORED_KEY_1) {
            scanlinesEnabled = !scanlinesEnabled;
            dirty = true;
        }

}

public void run() {
loadPanorama(currentImageIndex);
while (running) {
if (srcPixels == null && statusMessage.length() == 0) {
loadPanorama(currentImageIndex);
}
if (animStep < ANIM_FRAMES) {
animStep++;
double t = (double) animStep / (double) ANIM_FRAMES;
double ease = 1.0 - (1.0 - t) * (1.0 - t);
currentYaw = startYaw + (targetYaw - startYaw) * ease;
dirty = true;
}
if (dirty) {
renderFrame();
frameSource.newPixels();
view.repaint();
dirty = false;
}
try {
Thread.sleep(16L);
} catch (InterruptedException ignored) {
}
}
}
private void renderFrame() {
short[] src = srcPixels;
if (src == null || srcW <= 0 || srcH <= 0) {
return;
}
int w = srcW;
int h = srcH;
int maxY = h - 1;
double twoPi = 2.0 * Math.PI;
double scaleX = w / twoPi;
                double trueHorizon = h * 0.5;
        double pitchTan = Math.tan(PITCH_OFFSET_DEGREES * Math.PI / 180.0);
        double halfFovX = Math.tan((HFOV_DEGREES * 0.5) * Math.PI / 180.0);
        double halfFovY = halfFovX * ((double) VIEW_H / (double) VIEW_W);
        double invPi = 1.0 / Math.PI;

        // Precompute source X index once per output column (640 lookups total)
        for (int x = 0; x < VIEW_W; x++) {
            double lon = currentYaw + colAngleOffset[x] + Math.PI;
            int sx = (int) (lon * scaleX) % w;
            if (sx < 0) {
                sx += w;
            }
            colSrcX[x] = sx;
        }

        // Anchor foreshortening on trueHorizon (h * 0.5) so the concrete ledge stays ruler-flat
        for (int x = 0; x < VIEW_W; x++) {
            int sx = colSrcX[x];
            double cosCol = colPitchScale[x] / halfFovY;
            double yTop = trueHorizon - Math.atan((halfFovY + pitchTan) * cosCol) * invPi * h;
            double yBot = trueHorizon - Math.atan((-halfFovY + pitchTan) * cosCol) * invPi * h;
            double yStep = (yBot - yTop) / (double) VIEW_H;

            int yFP = (int) (yTop * 65536.0);
            int stepFP = (int) (yStep * 65536.0);
            int dst = x;


            for (int y = 0; y < VIEW_H; y++) {
                int sy = yFP >> 16;
                if (sy < 0) {
                    sy = 0;
                } else if (sy > maxY) {
                    sy = maxY;
                }
                int c = src[sy * w + sx] & 0xFFFF;
                int r = (c >> 11) & 0x1F;
                int g = (c >> 5) & 0x3F;
                int b = c & 0x1F;
                if (scanlinesEnabled && ((y & 1) == 1)) {
                    framePixels[dst] = dimR[r] | dimG[g] | dimB[b];
                } else {
                    framePixels[dst] = lutR[r] | lutG[g] | lutB[b];
                }
                yFP += stepFP;
                dst += VIEW_W;
            }
        }
    }
}
