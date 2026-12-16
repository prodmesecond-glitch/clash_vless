package com.clashvless;

import android.service.quicksettings.Tile;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;

/**
 * Host-side tests for QR decoding, scan cancellation and image sampling.
 */
public final class ScanImportTest {

    private static final String SAMPLE_SUB = "https://remnawave.example.com/api/v1/sub?token=happ_secret_token_99";
    private static final String SAMPLE_VLESS_1 = "vless://11111111-1111-1111-1111-111111111111@a.example:443?security=reality&sni=a.example&pbk=pubkey123&type=tcp#Exit1";
    private static final String SAMPLE_VLESS_2 = "vless://22222222-2222-2222-2222-222222222222@b.example:443?security=none&type=grpc&serviceName=svc#Exit2";
    private static final String SAMPLE_HWID = "e2b4f910-67a3-4819-b5d1-190f84a86c02";

    private static final String DENSE_VLESS_V9 =
            "vless://a1b2c3d4-e5f6-4789-abcd-ef0123456789@edge-eu-01.example.com:443"
            + "?encryption=none&security=reality&sni=cdn.example.net&fp=chrome"
            + "&pbk=AbCdEfGhIjKlMnOpQrStUvWxYz0123456789AbCdEfG&sid=1a2b3c4d&type=tcp#Frankfurt-01";
    private static final String DENSE_VLESS_V12 =
            "vless://a1b2c3d4-e5f6-4789-abcd-ef0123456789@edge-frankfurt-01.remnawave.example.com:443"
            + "?encryption=none&flow=xtls-rprx-vision&security=reality&sni=images.apple.com&fp=chrome"
            + "&pbk=mN9pQ2rS5tU8vW1xY4zA7bC0dE3fG6hI9jK2lM5nO8pQ&sid=9a8b7c6d5e4f"
            + "&spx=%2Fapi%2Fv2%2Ftelemetry%2Fstream&type=tcp&headerType=none#Germany-Reality-Primary";
    private static final String DENSE_VLESS_V17 =
            "vless://f9e8d7c6-b5a4-4321-8765-43210fedcba9@gateway-tokyo-premium-04.remnawave.example.com:8443"
            + "?encryption=none&flow=xtls-rprx-vision&security=reality&sni=swcdn.apple.com&fp=randomized"
            + "&pbk=ZyXwVuTsRqPoNmLkJiHgFeDcBa9876543210ZyXwVuTs&sid=deadbeefcafebabe"
            + "&spx=%2Fcdn-cgi%2Ftrace%2Fedge%2Fv1%2Fsession%2Fkeepalive%3Fmode%3Dfast"
            + "&type=xhttp&host=cdn.example.org&path=%2Fws%2Fvless%2Fstream%2Fchannel04&mode=auto"
            + "&extra=%7B%22scMaxEachPostBytes%22%3A1000000%2C%22scMinPostsIntervalMs%22%3A30%7D#Tokyo-XHTTP-Ultra";

    public static void main(String[] args) throws Exception {
        System.out.println("Starting ScanImportTest...");

        testSubscriptionQRExportAndScan();
        testExitRouteSingleQRExportAndScan();
        testExitRouteMultiQRExportAndScan();
        testExitRouteBase64QRExportAndScan();
        testHWIDQRExportAndScan();
        testCameraPreviewYUVAllOrientations();
        testDenseDesktopCodes();
        testDenseDesktopNearestNeighborVariants();
        testSimulatedCameraMonitorFrames();
        testChoosePreviewSize();
        testVpnTileStateFormatting();
        testCorruptedDataGracefulNull();
        testCancelledScanDropsQueuedResult();
        testImageSamplingBounds();

        System.out.println("ALL SCAN & IMPORT TESTS PASSED!");
    }

    private static void assertEquals(String expected, String actual, String msg) {
        if (!expected.equals(actual)) {
            throw new AssertionError(msg + " - Expected: " + expected + ", Actual: " + actual);
        }
    }

    private static void assertTrue(boolean condition, String msg) {
        if (!condition) {
            throw new AssertionError(msg);
        }
    }

    private static int[] generateQRPixels(String text, int size) throws Exception {
        QRCodeWriter writer = new QRCodeWriter();
        BitMatrix matrix = writer.encode(text, BarcodeFormat.QR_CODE, size, size);
        int w = matrix.getWidth(), h = matrix.getHeight();
        int[] pixels = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                pixels[y * w + x] = matrix.get(x, y) ? 0xFF000000 : 0xFFFFFFFF;
            }
        }
        return pixels;
    }

    private static byte[] pixelsToNV21(int[] pixels, int width, int height) {
        byte[] yuv = new byte[width * height * 3 / 2];
        for (int i = 0; i < width * height; i++) {
            int c = pixels[i];
            int r = (c >> 16) & 0xFF;
            int g = (c >> 8) & 0xFF;
            int b = c & 0xFF;
            // RGB to Y (luminance)
            int y = (66 * r + 129 * g + 25 * b + 128) >> 8;
            yuv[i] = (byte) Math.min(255, Math.max(0, y + 16));
        }
        // Fill UV plane with neutral 128
        for (int i = width * height; i < yuv.length; i++) {
            yuv[i] = (byte) 128;
        }
        return yuv;
    }

    private static void testSubscriptionQRExportAndScan() throws Exception {
        System.out.println("Testing Subscription QR Export and Scan...");
        int size = 240;
        int[] pixels = generateQRPixels(SAMPLE_SUB, size);
        String decoded = QrScanner.decodePixels(pixels, size, size);
        assertEquals(SAMPLE_SUB, decoded, "Subscription URL QR scan mismatch");
        assertTrue(decoded.startsWith("https://") || decoded.startsWith("http://"), "Must be valid http(s) URL");
        System.out.println("  PASSED: Subscription QR scan decoded correctly: " + decoded);
    }

    private static void testExitRouteSingleQRExportAndScan() throws Exception {
        System.out.println("Testing Single Exit Route QR Export and Scan...");
        int size = 260;
        int[] pixels = generateQRPixels(SAMPLE_VLESS_1, size);
        String decoded = QrScanner.decodePixels(pixels, size, size);
        assertEquals(SAMPLE_VLESS_1, decoded, "Exit route VLESS link QR scan mismatch");
        assertTrue(decoded.startsWith("vless://"), "Must start with vless://");
        System.out.println("  PASSED: Single exit route QR scan decoded correctly: " + decoded);
    }

    private static void testExitRouteMultiQRExportAndScan() throws Exception {
        System.out.println("Testing Multi-Exit Route QR Export and Scan...");
        String joined = SAMPLE_VLESS_1 + "\n" + SAMPLE_VLESS_2;
        int size = 300;
        int[] pixels = generateQRPixels(joined, size);
        String decoded = QrScanner.decodePixels(pixels, size, size);
        assertEquals(joined, decoded, "Multi-exit QR scan mismatch");
        String[] lines = decoded.split("\\r?\\n");
        assertEquals(String.valueOf(2), String.valueOf(lines.length), "Expected 2 exit lines");
        assertEquals(SAMPLE_VLESS_1, lines[0], "First exit mismatch");
        assertEquals(SAMPLE_VLESS_2, lines[1], "Second exit mismatch");
        System.out.println("  PASSED: Multi-exit QR scan decoded correctly");
    }

    private static void testExitRouteBase64QRExportAndScan() throws Exception {
        System.out.println("Testing Base64 Subscription Exit Route QR Export and Scan...");
        String joined = SAMPLE_VLESS_1 + "\n" + SAMPLE_VLESS_2;
        String b64 = Base64.getEncoder().encodeToString(joined.getBytes(StandardCharsets.UTF_8));
        int size = 300;
        int[] pixels = generateQRPixels(b64, size);
        String decoded = QrScanner.decodePixels(pixels, size, size);
        assertEquals(b64, decoded, "Base64 exit QR scan mismatch");

        byte[] unb64 = Base64.getDecoder().decode(decoded);
        String text = new String(unb64, StandardCharsets.UTF_8);
        assertEquals(joined, text, "Unbased text mismatch");
        System.out.println("  PASSED: Base64 exit route QR scan decoded and unpacked correctly");
    }

    private static void testHWIDQRExportAndScan() throws Exception {
        System.out.println("Testing HWID QR Export and Scan...");
        int size = 200;
        int[] pixels = generateQRPixels(SAMPLE_HWID, size);
        String decoded = QrScanner.decodePixels(pixels, size, size);
        assertEquals(SAMPLE_HWID, decoded, "HWID QR scan mismatch");
        assertTrue(decoded.matches("[a-zA-Z0-9=-]{10,64}"), "HWID format validation must pass");
        System.out.println("  PASSED: HWID QR scan decoded correctly: " + decoded);
    }

    private static void testCameraPreviewYUVAllOrientations() throws Exception {
        System.out.println("Testing Camera Preview YUV Frame decoding across all orientations...");
        int size = 240;
        int[] pixels = generateQRPixels(SAMPLE_SUB, size);
        byte[] yuv = pixelsToNV21(pixels, size, size);

        // 0 degrees
        String d0 = QrScanner.decodeYUV(yuv, size, size, 0);
        assertEquals(SAMPLE_SUB, d0, "YUV 0° decoding failed");

        // 90 degrees
        byte[] yuv90 = new byte[yuv.length];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                yuv90[x * size + (size - y - 1)] = yuv[y * size + x];
            }
        }
        String d90 = QrScanner.decodeYUV(yuv90, size, size, 90);
        assertEquals(SAMPLE_SUB, d90, "YUV 90° decoding failed");

        // 180 degrees
        byte[] yuv180 = new byte[yuv.length];
        for (int i = 0; i < size * size; i++) {
            yuv180[size * size - 1 - i] = yuv[i];
        }
        String d180 = QrScanner.decodeYUV(yuv180, size, size, 180);
        assertEquals(SAMPLE_SUB, d180, "YUV 180° decoding failed");

        // 270 degrees
        byte[] yuv270 = new byte[yuv.length];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                yuv270[(size - x - 1) * size + y] = yuv[y * size + x];
            }
        }
        String d270 = QrScanner.decodeYUV(yuv270, size, size, 270);
        assertEquals(SAMPLE_SUB, d270, "YUV 270° decoding failed");

        System.out.println("  PASSED: Camera preview YUV decoding works in all 4 orientations (0°, 90°, 180°, 270°)");
    }

    private static void testDenseDesktopCodes() throws Exception {
        // The desktop dialog draws a 260 px square at 1x. For versions 13 and 17 this
        // gives neighboring modules different pixel widths, even in a sharp image.
        int side = 260;
        for (int version : new int[]{13, 17}) {
            BitMatrix modules = new QRCodeWriter().encode(SAMPLE_VLESS_2, BarcodeFormat.QR_CODE,
                    0, 0, Collections.singletonMap(EncodeHintType.QR_VERSION, version));
            int[] pixels = new int[side * side];
            for (int y = 0; y < side; y++) {
                for (int x = 0; x < side; x++) {
                    int col = (2 * x + 1) * modules.getWidth() / (2 * side);
                    int row = (2 * y + 1) * modules.getHeight() / (2 * side);
                    pixels[y * side + x] = modules.get(col, row) ? 0xff000000 : 0xffffffff;
                }
            }
            assertEquals(SAMPLE_VLESS_2, QrScanner.decodePixels(pixels, side, side),
                    "Dense desktop export from an image, version " + version);
            assertEquals(SAMPLE_VLESS_2, QrScanner.decodeYUV(pixelsToNV21(pixels, side, side), side, side, 90),
                    "Dense desktop export from a camera frame, version " + version);
        }
    }

    private static void testDenseDesktopNearestNeighborVariants() throws Exception {
        System.out.println("Testing dense desktop exports (v9, v12, v13, v17) at 260..520px...");
        int[] versions = {9, 12, 13, 17};
        String[] payloads = {DENSE_VLESS_V9, DENSE_VLESS_V12, DENSE_VLESS_V12, DENSE_VLESS_V17};
        int[] sizes = {260, 325, 390, 520};

        QRCodeWriter writer = new QRCodeWriter();
        for (int i = 0; i < versions.length; i++) {
            int version = versions[i];
            String payload = payloads[i];
            BitMatrix modules = writer.encode(payload, BarcodeFormat.QR_CODE,
                    0, 0, Collections.singletonMap(EncodeHintType.QR_VERSION, version));
            int srcSide = modules.getWidth();

            for (int side : sizes) {
                for (boolean centerSample : new boolean[]{false, true}) {
                    int[] pixels = new int[side * side];
                    for (int y = 0; y < side; y++) {
                        int row = centerSample
                                ? (int) ((2L * y + 1) * srcSide / (2L * side))
                                : (int) ((long) y * srcSide / side);
                        for (int x = 0; x < side; x++) {
                            int col = centerSample
                                    ? (int) ((2L * x + 1) * srcSide / (2L * side))
                                    : (int) ((long) x * srcSide / side);
                            pixels[y * side + x] = modules.get(col, row) ? 0xFF000000 : 0xFFFFFFFF;
                        }
                    }
                    String tag = "v" + version + " side=" + side + " center=" + centerSample;
                    assertEquals(payload, QrScanner.decodePixels(pixels, side, side),
                            "Dense desktop decodePixels failed (" + tag + ")");
                    assertEquals(payload, QrScanner.decodeYUV(pixelsToNV21(pixels, side, side), side, side, 90),
                            "Dense desktop decodeYUV failed (" + tag + ")");
                }
            }
        }
        System.out.println("  PASSED: Dense desktop exports decoded for all versions and sampling modes");
    }

    private static void testSimulatedCameraMonitorFrames() throws Exception {
        System.out.println("Testing simulated 1280x720 & 1920x1080 monitor camera frames...");
        int[][] frames = {{1280, 720, 480}, {1920, 1080, 680}};
        int[] versions = {12, 17};
        String[] payloads = {DENSE_VLESS_V12, DENSE_VLESS_V17};

        QRCodeWriter writer = new QRCodeWriter();
        for (int f = 0; f < frames.length; f++) {
            int frameW = frames[f][0];
            int frameH = frames[f][1];
            int qrDisplaySide = frames[f][2];
            for (int v = 0; v < versions.length; v++) {
                BitMatrix modules = writer.encode(payloads[v], BarcodeFormat.QR_CODE,
                        0, 0, Collections.singletonMap(EncodeHintType.QR_VERSION, versions[v]));
                byte[] nv21 = renderSimulatedMonitorFrame(modules, frameW, frameH, qrDisplaySide);
                String decoded = QrScanner.decodeYUV(nv21, frameW, frameH, 90);
                assertEquals(payloads[v], decoded,
                        "Simulated monitor frame failed (" + frameW + "x" + frameH + " v" + versions[v] + ")");
            }
        }
        System.out.println("  PASSED: Simulated monitor frames (blur + rotation + bloom + moire) decoded");
    }

    private static byte[] renderSimulatedMonitorFrame(BitMatrix modules, int frameW, int frameH, int qrSide) {
        int srcSide = modules.getWidth();
        float[] clean = new float[frameW * frameH];
        // Dark monitor surround (~28 luma)
        Arrays.fill(clean, 28.0f);

        // Rotate slightly (~2.5 degrees) and render bright white dialog card + QR modules
        double angle = Math.toRadians(2.5);
        double cos = Math.cos(angle);
        double sin = Math.sin(angle);
        double cx = frameW / 2.0;
        double cy = frameH / 2.0;
        double halfQr = qrSide / 2.0;
        double quietPad = qrSide * 0.08;

        for (int y = 0; y < frameH; y++) {
            for (int x = 0; x < frameW; x++) {
                double dx = x - cx;
                double dy = y - cy;
                double rx = dx * cos + dy * sin;
                double ry = -dx * sin + dy * cos;
                if (Math.abs(rx) <= halfQr + quietPad && Math.abs(ry) <= halfQr + quietPad) {
                    if (Math.abs(rx) < halfQr && Math.abs(ry) < halfQr) {
                        int col = (int) ((rx + halfQr) * srcSide / qrSide);
                        int row = (int) ((ry + halfQr) * srcSide / qrSide);
                        col = Math.max(0, Math.min(srcSide - 1, col));
                        row = Math.max(0, Math.min(srcSide - 1, row));
                        clean[y * frameW + x] = modules.get(col, row) ? 18.0f : 248.0f;
                    } else {
                        clean[y * frameW + x] = 248.0f;
                    }
                }
            }
        }

        // Optical blur + white blooming into black modules + monitor subpixel moire
        float[] blurred = new float[frameW * frameH];
        for (int y = 1; y < frameH - 1; y++) {
            int row = y * frameW;
            for (int x = 1; x < frameW - 1; x++) {
                float center = clean[row + x];
                float avg = (clean[row - frameW + x] + clean[row + frameW + x]
                        + clean[row + x - 1] + clean[row + x + 1]) * 0.14f + center * 0.44f;
                // Overexposure / blooming: bright neighbors bleed strongly into dark pixels
                float maxNeighbor = Math.max(
                        Math.max(clean[row - frameW + x], clean[row + frameW + x]),
                        Math.max(clean[row + x - 1], clean[row + x + 1]));
                float bloomed = avg + 0.28f * Math.max(0.0f, maxNeighbor - avg);
                // Gamma lift (screen overexposure)
                double norm = Math.max(0.0, Math.min(1.0, bloomed / 255.0));
                float exposed = (float) (255.0 * Math.pow(norm, 0.58));
                // Monitor pixel-grid moire
                float moire = (((x & 1) == 0 ? 14.0f : -14.0f) + ((y & 1) == 0 ? 10.0f : -10.0f));
                blurred[row + x] = Math.max(0.0f, Math.min(255.0f, exposed + moire));
            }
        }

        byte[] nv21 = new byte[frameW * frameH * 3 / 2];
        for (int i = 0; i < frameW * frameH; i++) {
            nv21[i] = (byte) Math.round(blurred[i]);
        }
        Arrays.fill(nv21, frameW * frameH, nv21.length, (byte) 128);
        return nv21;
    }

    private static void testChoosePreviewSize() {
        System.out.println("Testing choosePreviewSize...");
        List<int[]> vivoSizes = Arrays.asList(
                new int[]{3840, 2160},
                new int[]{1920, 1440},
                new int[]{1920, 1080},
                new int[]{1280, 720},
                new int[]{640, 480}
        );
        int[] chosen = QrScanner.choosePreviewSize(vivoSizes);
        assertTrue(chosen != null && chosen[0] == 1920 && chosen[1] == 1080,
                "Expected 1920x1080 over 1920x1440, 1280x720 and 4K, got " + Arrays.toString(chosen));

        List<int[]> unalignedVsAligned = Arrays.asList(
                new int[]{1924, 1080},
                new int[]{1920, 1080},
                new int[]{1080, 1080}
        );
        int[] aligned = QrScanner.choosePreviewSize(unalignedVsAligned);
        assertTrue(aligned != null && aligned[0] == 1920 && aligned[1] == 1080,
                "Expected w%16==0 and <=1920 size 1920x1080, got " + Arrays.toString(aligned));

        List<int[]> onlyLowRes = Arrays.asList(
                new int[]{3840, 2160},
                new int[]{960, 540},
                new int[]{640, 480}
        );
        int[] fallback = QrScanner.choosePreviewSize(onlyLowRes);
        assertTrue(fallback != null && fallback[0] == 960 && fallback[1] == 540,
                "Expected fallback closest to 1280x720 (960x540), got " + Arrays.toString(fallback));
        System.out.println("  PASSED: choosePreviewSize selects optimal 1080p and caps 4K");
    }

    private static void testCorruptedDataGracefulNull() {
        System.out.println("Testing corrupted/empty data graceful handling...");
        assertTrue(QrScanner.decodePixels(null, 10, 10) == null, "Null pixels should return null");
        assertTrue(QrScanner.decodePixels(new int[100], 10, 10) == null, "Blank pixels should return null");
        assertTrue(QrScanner.decodeYUV(null, 10, 10, 0) == null, "Null YUV should return null");
        assertTrue(QrScanner.decodeYUV(new byte[100], 10, 10, 0) == null, "Blank YUV should return null");
        assertTrue(QrScanner.decodePixels(new int[10], Integer.MAX_VALUE, Integer.MAX_VALUE) == null, "Overflowing dimensions must be rejected");
        assertTrue(QrScanner.decodeYUV(new byte[10], 100, 100, 90) == null, "Truncated YUV must be rejected before rotation");
        System.out.println("  PASSED: Corrupted/empty data gracefully handled without exceptions");
    }

    private static void testCancelledScanDropsQueuedResult() {
        QrScanner.ScanSession cancelled = new QrScanner.ScanSession();
        assertTrue(cancelled.queueResult(), "A decoded result must be queued");
        cancelled.cancel();
        assertTrue(!cancelled.deliverResult(), "Cancel must discard a result already queued on the UI thread");
        assertTrue(!cancelled.isActive() && !cancelled.queueResult(), "Cancelled scanners must reject later frames");

        QrScanner.ScanSession closed = new QrScanner.ScanSession();
        closed.cancel();
        assertTrue(!closed.queueResult(), "Closing before decoding must discard the result");

        QrScanner.ScanSession success = new QrScanner.ScanSession();
        assertTrue(success.queueResult(), "A live scan must accept its first result");
        assertTrue(!success.queueResult(), "A second frame must not enqueue another result");
        assertTrue(success.deliverResult(), "A live queued result must be delivered");
        assertTrue(!success.deliverResult(), "A result must be delivered only once");
        success.cancel();
        System.out.println("  PASSED: Scan cancellation drops queued results; successful scans deliver once");
    }

    private static void testImageSamplingBounds() {
        int[][] cases = {{240, 240, 1}, {2048, 2048, 1}, {2049, 2048, 2},
                {8000, 6000, 4}, {6000, 8000, 4}, {12000, 9000, 8}, {1, Integer.MAX_VALUE, 1048576}};
        for (int[] dims : cases) {
            int sample = QrScanner.imageSampleSize(dims[0], dims[1]);
            assertTrue(sample == dims[2], "Unexpected image downsampling factor");
            long width = ((long) dims[0] + sample - 1) / sample;
            long height = ((long) dims[1] + sample - 1) / sample;
            assertTrue(width <= 2048 && height <= 2048, "A decoded image must fit the memory bound");
        }
        System.out.println("  PASSED: Large images are sampled before allocation, including 48 MP and portrait photos");
    }

    private static void testVpnTileStateFormatting() {
        System.out.println("Testing VpnTileService state & subtitle formatting...");
        assertTrue(!VpnTileService.isOnline(false, null), "Off with null status must not be online");
        assertTrue(!VpnTileService.isOnline(false, 2), "Off with Tier>0 must not be online");
        assertTrue(VpnTileService.tileState(false) == Tile.STATE_INACTIVE, "Off tile state must be STATE_INACTIVE");
        assertEquals("Off", VpnTileService.tileSubtitle(false, false), "Off subtitle mismatch");
        assertEquals("clashvless VPN, off", VpnTileService.tileDescription(false, false), "Off description mismatch");

        assertTrue(!VpnTileService.isOnline(true, null), "Running with null status must be connecting");
        assertTrue(!VpnTileService.isOnline(true, 0), "Running with Tier==0 must be connecting");
        assertTrue(VpnTileService.tileState(true) == Tile.STATE_ACTIVE, "Connecting tile state must be STATE_ACTIVE");
        assertEquals("Connecting", VpnTileService.tileSubtitle(true, false), "Connecting subtitle mismatch");
        assertEquals("clashvless VPN, connecting", VpnTileService.tileDescription(true, false), "Connecting description mismatch");

        assertTrue(VpnTileService.isOnline(true, 2), "Running with Tier>0 must be online");
        assertTrue(VpnTileService.tileState(true) == Tile.STATE_ACTIVE, "Connected tile state must be STATE_ACTIVE");
        assertEquals("Connected", VpnTileService.tileSubtitle(true, true), "Connected subtitle mismatch");
        assertEquals("clashvless VPN, connected", VpnTileService.tileDescription(true, true), "Connected description mismatch");
        System.out.println("  PASSED: VpnTileService state/subtitle formatting verified");
    }
}
