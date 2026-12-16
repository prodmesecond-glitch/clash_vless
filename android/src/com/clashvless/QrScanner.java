package com.clashvless;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.ContentResolver;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Camera;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.TextureView;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.LuminanceSource;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.GlobalHistogramBinarizer;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Real-time camera viewfinder and image scanner for QR codes using ZXing.
 */
public final class QrScanner {
    private static final int TEXT = 0xFFdee6ef;
    private static final int MUTED = 0xFF919dab;
    private static final int CARD = 0xFF1a222d;
    private static final int BORDER = 0xFF2b3541;
    private static final int ACCENT = 0xFF00cc99;
    private static final int CONTROL = 0xFF1f2731;
    private static final int BLACK = 0xFF000000;

    public static final int REQ_PICK_IMAGE = 2001;
    private static final int MAX_IMAGE_SIDE = 2048;
    private static final Map<DecodeHintType, Object> DECODE_HINTS =
            Collections.singletonMap(DecodeHintType.TRY_HARDER, Boolean.TRUE);
    private static final byte[] BLOOM_LUT = new byte[256];

    static {
        for (int i = 0; i < 256; i++) {
            BLOOM_LUT[i] = (byte) ((i * i * i) / (255 * 255));
        }
    }

    private QrScanner() { }

    static int imageSampleSize(int width, int height) {
        if (width <= 0 || height <= 0) throw new IllegalArgumentException("Invalid image dimensions");
        int sample = 1;
        while ((width - 1) / sample + 1 > MAX_IMAGE_SIDE || (height - 1) / sample + 1 > MAX_IMAGE_SIDE) {
            sample *= 2;
        }
        return sample;
    }

    public static String decodeImage(ContentResolver resolver, Uri uri) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream stream = resolver.openInputStream(uri)) {
            BitmapFactory.decodeStream(stream, null, options);
        }
        if (options.outWidth <= 0 || options.outHeight <= 0) return null;
        options.inSampleSize = imageSampleSize(options.outWidth, options.outHeight);
        options.inJustDecodeBounds = false;
        Bitmap bitmap = null;
        try (InputStream stream = resolver.openInputStream(uri)) {
            bitmap = BitmapFactory.decodeStream(stream, null, options);
            return decodeBitmap(bitmap);
        } finally {
            if (bitmap != null) bitmap.recycle();
        }
    }

    /** Decodes a QR code from a standard RGB Bitmap. */
    public static String decodeBitmap(Bitmap bitmap) {
        if (bitmap == null) return null;
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        Bitmap scaled = bitmap;
        try {
            if (width > MAX_IMAGE_SIDE || height > MAX_IMAGE_SIDE) {
                double ratio = (double) MAX_IMAGE_SIDE / Math.max(width, height);
                width = Math.max(1, (int) (width * ratio));
                height = Math.max(1, (int) (height * ratio));
                scaled = Bitmap.createScaledBitmap(bitmap, width, height, true);
            }
            int[] pixels = new int[width * height];
            scaled.getPixels(pixels, 0, width, 0, 0, width, height);
            return decodePixels(pixels, width, height);
        } finally {
            if (scaled != bitmap) scaled.recycle();
        }
    }

    private static String decodeLuminance(LuminanceSource source, QRCodeReader reader) {
        try {
            return reader.decode(new BinaryBitmap(new HybridBinarizer(source)), DECODE_HINTS).getText();
        } catch (Exception e1) {
            try {
                return reader.decode(new BinaryBitmap(new GlobalHistogramBinarizer(source)), DECODE_HINTS).getText();
            } catch (Exception e2) {
                return null;
            }
        }
    }

    /** Decodes a QR code from raw ARGB/RGB pixel array. */
    public static String decodePixels(int[] pixels, int width, int height) {
        if (pixels == null || width <= 0 || height <= 0 || pixels.length < (long) width * height) return null;
        QRCodeReader reader = new QRCodeReader();

        // Pass 1: original RGB luminance
        RGBLuminanceSource source = new RGBLuminanceSource(width, height, pixels);
        String text = decodeLuminance(source, reader);
        if (text != null) return text;

        // Pass 2: rotated 90 degrees
        int total = width * height;
        int[] rot = new int[total];
        for (int y = 0; y < height; y++) {
            int srcRow = y * width;
            int dstCol = height - 1 - y;
            for (int x = 0; x < width; x++) {
                rot[x * height + dstCol] = pixels[srcRow + x];
            }
        }
        text = decodeLuminance(new RGBLuminanceSource(height, width, rot), reader);
        if (text != null) return text;

        // Pass 3: grayscale luma -> 2x2 downsample -> bloom LUT -> inverted
        byte[] gray = new byte[total];
        for (int i = 0; i < total; i++) {
            int c = pixels[i];
            int r = (c >> 16) & 0xFF;
            int g = (c >> 8) & 0xFF;
            int b = c & 0xFF;
            int luma = (66 * r + 129 * g + 25 * b + 128) >> 8;
            if (luma < 0) luma = 0;
            else if (luma > 255) luma = 255;
            gray[i] = (byte) luma;
        }

        if (Math.min(width, height) >= 480) {
            int halfW = width / 2;
            int halfH = height / 2;
            byte[] down = new byte[halfW * halfH];
            for (int y = 0; y < halfH; y++) {
                int r0 = (y * 2) * width;
                int r1 = r0 + width;
                int dstRow = y * halfW;
                for (int x = 0; x < halfW; x++) {
                    int x2 = x * 2;
                    int avg = ((gray[r0 + x2] & 0xFF) + (gray[r0 + x2 + 1] & 0xFF)
                            + (gray[r1 + x2] & 0xFF) + (gray[r1 + x2 + 1] & 0xFF) + 2) >> 2;
                    down[dstRow + x] = (byte) avg;
                }
            }
            text = decodeLuminance(new PlanarYUVLuminanceSource(down, halfW, halfH, 0, 0, halfW, halfH, false), reader);
            if (text != null) return text;
        }

        for (int i = 0; i < total; i++) {
            gray[i] = BLOOM_LUT[gray[i] & 0xFF];
        }
        text = decodeLuminance(new PlanarYUVLuminanceSource(gray, width, height, 0, 0, width, height, false), reader);
        if (text != null) return text;

        return decodeLuminance(source.invert(), reader);
    }

    /** Decodes a QR code from camera preview NV21 byte array with display orientation correction. */
    public static String decodeYUV(byte[] data, int width, int height, int orientation) {
        if (data == null || width <= 0 || height <= 0 || data.length < (long) width * height) return null;
        int side = Math.min(width, height);
        int cropLeft = (width - side) / 2;
        int cropTop = (height - side) / 2;
        QRCodeReader reader = new QRCodeReader();

        // Pass 1: zero-copy center square, unrotated
        PlanarYUVLuminanceSource centerSource = new PlanarYUVLuminanceSource(
                data, width, height, cropLeft, cropTop, side, side, false);
        String text = decodeLuminance(centerSource, reader);
        if (text != null) return text;

        // Pass 2: zero-copy full frame, unrotated (when non-square)
        if (width != height) {
            PlanarYUVLuminanceSource fullSource = new PlanarYUVLuminanceSource(
                    data, width, height, 0, 0, width, height, false);
            text = decodeLuminance(fullSource, reader);
            if (text != null) return text;
        }

        // Pass 3: center square rotated 90 degrees
        byte[] rot = new byte[side * side];
        for (int y = 0; y < side; y++) {
            int srcRow = (cropTop + y) * width + cropLeft;
            int dstCol = side - 1 - y;
            for (int x = 0; x < side; x++) {
                rot[x * side + dstCol] = data[srcRow + x];
            }
        }
        text = decodeLuminance(new PlanarYUVLuminanceSource(rot, side, side, 0, 0, side, side, false), reader);
        if (text != null) return text;

        // Pass 4: 2x2 box-averaged downsample of center square (beats subpixel moire & noise)
        byte[] down = null;
        int half = side / 2;
        if (side >= 480) {
            down = new byte[half * half];
            for (int y = 0; y < half; y++) {
                int r0 = (cropTop + y * 2) * width + cropLeft;
                int r1 = r0 + width;
                int dstRow = y * half;
                for (int x = 0; x < half; x++) {
                    int x2 = x * 2;
                    int avg = ((data[r0 + x2] & 0xFF) + (data[r0 + x2 + 1] & 0xFF)
                            + (data[r1 + x2] & 0xFF) + (data[r1 + x2 + 1] & 0xFF) + 2) >> 2;
                    down[dstRow + x] = (byte) avg;
                }
            }
            text = decodeLuminance(new PlanarYUVLuminanceSource(down, half, half, 0, 0, half, half, false), reader);
            if (text != null) return text;
        }

        // Pass 5: screen-bloom recovery on center square (and downsampled square if available)
        byte[] bloom = new byte[side * side];
        for (int y = 0; y < side; y++) {
            int srcRow = (cropTop + y) * width + cropLeft;
            int dstRow = y * side;
            for (int x = 0; x < side; x++) {
                bloom[dstRow + x] = BLOOM_LUT[data[srcRow + x] & 0xFF];
            }
        }
        text = decodeLuminance(new PlanarYUVLuminanceSource(bloom, side, side, 0, 0, side, side, false), reader);
        if (text != null) return text;

        if (down != null) {
            for (int i = 0; i < down.length; i++) {
                down[i] = BLOOM_LUT[down[i] & 0xFF];
            }
            text = decodeLuminance(new PlanarYUVLuminanceSource(down, half, half, 0, 0, half, half, false), reader);
            if (text != null) return text;
        }

        // Pass 6: inverted center square
        return decodeLuminance(centerSource.invert(), reader);
    }

    static int[] choosePreviewSize(List<int[]> sizes) {
        if (sizes == null || sizes.isEmpty()) return null;
        int[] bestQualifying = null;
        int[] bestFallback = null;
        int bestFallbackDiff = Integer.MAX_VALUE;

        for (int[] s : sizes) {
            if (s == null || s.length < 2 || s[0] <= 0 || s[1] <= 0) continue;
            int w = s[0];
            int h = s[1];
            int max = Math.max(w, h);
            int min = Math.min(w, h);
            if (max <= 1920 && min <= 1080 && min >= 720) {
                if (bestQualifying == null || isBetterPreviewSize(w, h, bestQualifying[0], bestQualifying[1])) {
                    bestQualifying = new int[]{w, h};
                }
            } else {
                int diff = Math.abs(w - 1280) + Math.abs(h - 720);
                if (diff < bestFallbackDiff) {
                    bestFallbackDiff = diff;
                    bestFallback = new int[]{w, h};
                }
            }
        }
        return bestQualifying != null ? bestQualifying : bestFallback;
    }

    private static boolean isBetterPreviewSize(int w, int h, int bw, int bh) {
        boolean aligned = (w % 16) == 0;
        boolean bestAligned = (bw % 16) == 0;
        if (aligned != bestAligned) return aligned;
        long area = (long) w * h;
        long bestArea = (long) bw * bh;
        if (area != bestArea) return area > bestArea;
        int diff = Math.abs(w - 1920) + Math.abs(h - 1080);
        int bestDiff = Math.abs(bw - 1920) + Math.abs(bh - 1080);
        return diff < bestDiff;
    }

    /** Launches the system image picker to choose a QR code image from storage. */
    public static void pickImage(Activity activity) {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("image/*");
        activity.startActivityForResult(Intent.createChooser(intent, "Choose QR Code image"), REQ_PICK_IMAGE);
    }

    /** Opens an in-app live camera viewfinder dialog to scan a QR code. */
    public static void showScanner(Activity activity, String title, Runnable onPickImage, Consumer<String> onResult) {
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_ESCAPE && event.getAction() == KeyEvent.ACTION_UP) {
                dialog.dismiss();
                return true;
            }
            return false;
        });

        int dp1 = (int) (activity.getResources().getDisplayMetrics().density + 0.5f);
        int dialogWidth = Math.min((int) (activity.getResources().getDisplayMetrics().widthPixels * 0.92f), dp1 * 400);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp1 * 18, dp1 * 16, dp1 * 18, dp1 * 16);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD);
        bg.setCornerRadius(dp1 * 12);
        bg.setStroke(dp1, BORDER);
        root.setBackground(bg);

        TextView titleView = new TextView(activity);
        titleView.setText(title);
        titleView.setTextSize(16);
        titleView.setTextColor(TEXT);
        titleView.setTypeface(null, android.graphics.Typeface.BOLD);
        root.addView(titleView);

        TextView hintView = new TextView(activity);
        hintView.setText("Align QR code within the frame (tap to focus) or choose an image");
        hintView.setTextSize(12);
        hintView.setTextColor(MUTED);
        LinearLayout.LayoutParams hintParams = new LinearLayout.LayoutParams(-1, -2);
        hintParams.setMargins(0, dp1 * 4, 0, dp1 * 12);
        root.addView(hintView, hintParams);

        int previewSide = Math.min(dialogWidth - dp1 * 36, dp1 * 280);
        FrameLayout previewContainer = new FrameLayout(activity);
        GradientDrawable containerBg = new GradientDrawable();
        containerBg.setColor(BLACK);
        containerBg.setCornerRadius(dp1 * 8);
        previewContainer.setBackground(containerBg);
        previewContainer.setClipToOutline(true);

        TextureView textureView = new TextureView(activity);
        previewContainer.addView(textureView, new FrameLayout.LayoutParams(-1, -1));

        View reticleView = new ReticleView(activity, dp1);
        previewContainer.addView(reticleView, new FrameLayout.LayoutParams(-1, -1));

        TextView errorView = new TextView(activity);
        errorView.setText("Camera preview unavailable\nUse \"Choose image\" below");
        errorView.setTextColor(MUTED);
        errorView.setTextSize(13);
        errorView.setGravity(Gravity.CENTER);
        errorView.setVisibility(View.GONE);
        previewContainer.addView(errorView, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout.LayoutParams previewParams = new LinearLayout.LayoutParams(previewSide, previewSide);
        previewParams.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(previewContainer, previewParams);

        LinearLayout buttons = new LinearLayout(activity);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.END);
        LinearLayout.LayoutParams btnParams = new LinearLayout.LayoutParams(-1, -2);
        btnParams.setMargins(0, dp1 * 14, 0, 0);

        Button zoomBtn = makeButton(activity, "2x", false, dp1, null);
        zoomBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams zoomParams = new LinearLayout.LayoutParams(-2, -2);
        zoomParams.setMargins(0, 0, dp1 * 8, 0);

        Button pickBtn = makeButton(activity, "Choose image", false, dp1, () -> {
            dialog.dismiss();
            if (onPickImage != null) onPickImage.run();
        });
        Button cancelBtn = makeButton(activity, "Cancel", false, dp1, dialog::dismiss);

        buttons.addView(zoomBtn, zoomParams);
        buttons.addView(pickBtn);
        View spacer = new View(activity);
        buttons.addView(spacer, new LinearLayout.LayoutParams(dp1 * 8, 1));
        buttons.addView(cancelBtn);
        root.addView(buttons, btnParams);

        dialog.setContentView(root);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }

        CameraHolder holder = new CameraHolder(activity, textureView, errorView, zoomBtn, onResult, dialog);
        zoomBtn.setOnClickListener(v -> zoomBtn.setText(holder.toggleZoom() ? "1x" : "2x"));
        previewContainer.setOnClickListener(v -> holder.focusCenter());
        dialog.setOnDismissListener(d -> holder.release());
        dialog.show();
    }

    private static Button makeButton(Context context, String label, boolean primary, int dp1, Runnable action) {
        Button button = new Button(context);
        button.setText(label);
        button.setTextSize(13);
        button.setTextColor(primary ? BLACK : TEXT);
        button.setTypeface(null, android.graphics.Typeface.BOLD);
        GradientDrawable d = new GradientDrawable();
        d.setColor(primary ? ACCENT : CONTROL);
        d.setCornerRadius(dp1 * 6);
        d.setStroke(dp1, primary ? ACCENT : BORDER);
        button.setBackground(d);
        button.setPadding(dp1 * 14, 0, dp1 * 14, 0);
        if (action != null) {
            button.setOnClickListener(v -> action.run());
        }
        return button;
    }

    private static class ReticleView extends View {
        private final int dp1;
        private final Paint borderPaint;
        private final Paint scrimPaint;

        ReticleView(Context context, int dp1) {
            super(context);
            this.dp1 = dp1;
            borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            borderPaint.setColor(ACCENT);
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(dp1 * 3);

            scrimPaint = new Paint();
            scrimPaint.setColor(0x64000000);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            int boxSide = (int) (Math.min(w, h) * 0.72f);
            int left = (w - boxSide) / 2;
            int top = (h - boxSide) / 2;
            int right = left + boxSide;
            int bottom = top + boxSide;

            // Draw scrim around the viewfinder
            canvas.drawRect(0, 0, w, top, scrimPaint);
            canvas.drawRect(0, bottom, w, h, scrimPaint);
            canvas.drawRect(0, top, left, bottom, scrimPaint);
            canvas.drawRect(right, top, w, bottom, scrimPaint);

            // Draw corner reticles
            int cornerLen = dp1 * 20;
            // Top-left
            canvas.drawLine(left, top, left + cornerLen, top, borderPaint);
            canvas.drawLine(left, top, left, top + cornerLen, borderPaint);
            // Top-right
            canvas.drawLine(right, top, right - cornerLen, top, borderPaint);
            canvas.drawLine(right, top, right, top + cornerLen, borderPaint);
            // Bottom-left
            canvas.drawLine(left, bottom, left + cornerLen, bottom, borderPaint);
            canvas.drawLine(left, bottom, left, bottom - cornerLen, borderPaint);
            // Bottom-right
            canvas.drawLine(right, bottom, right - cornerLen, bottom, borderPaint);
            canvas.drawLine(right, bottom, right, bottom - cornerLen, borderPaint);
        }
    }

    static final class ScanSession {
        private int state;

        synchronized boolean isActive() { return state == 0; }

        synchronized boolean queueResult() {
            if (state != 0) return false;
            state = 1;
            return true;
        }

        synchronized boolean deliverResult() {
            if (state != 1) return false;
            state = 2;
            return true;
        }

        synchronized void cancel() { state = 3; }
    }

    private static class CameraHolder implements TextureView.SurfaceTextureListener, DisplayManager.DisplayListener {
        private final Activity activity;
        private final TextureView textureView;
        private final TextView errorView;
        private final Button zoomBtn;
        private final Consumer<String> onResult;
        private final Dialog dialog;
        private final ExecutorService executor = Executors.newSingleThreadExecutor();
        private final AtomicBoolean isAnalyzing = new AtomicBoolean(false);
        private final ScanSession session = new ScanSession();
        private final Runnable restoreFocusTask = this::restoreContinuousFocus;
        private Camera camera;
        private final Camera.CameraInfo cameraInfo = new Camera.CameraInfo();
        private volatile int orientationDegrees;
        private int previewWidth = 0;
        private int previewHeight = 0;
        private String defaultFocusMode = null;
        private int zoom2xIndex = -1;
        private boolean isZoomed = false;

        CameraHolder(Activity activity, TextureView textureView, TextView errorView,
                     Button zoomBtn, Consumer<String> onResult, Dialog dialog) {
            this.activity = activity;
            this.textureView = textureView;
            this.errorView = errorView;
            this.zoomBtn = zoomBtn;
            this.onResult = onResult;
            this.dialog = dialog;
            textureView.setSurfaceTextureListener(this);
            activity.getSystemService(DisplayManager.class).registerDisplayListener(this, null);
        }

        @Override
        public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
            startCamera(surface);
        }

        @Override
        public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
            updatePreview();
        }

        @Override public void onDisplayAdded(int displayId) { }
        @Override public void onDisplayRemoved(int displayId) { }
        @Override public void onDisplayChanged(int displayId) {
            updatePreview();
        }

        private synchronized void updatePreview() {
            int width = textureView.getWidth(), height = textureView.getHeight();
            if (camera == null || width == 0 || height == 0 || previewWidth == 0 || previewHeight == 0) return;
            int degrees = activity.getWindowManager().getDefaultDisplay().getRotation() * 90;
            int angle = cameraInfo.facing == Camera.CameraInfo.CAMERA_FACING_FRONT
                    ? (360 - (cameraInfo.orientation + degrees) % 360) % 360
                    : (cameraInfo.orientation - degrees + 360) % 360;
            if (angle != orientationDegrees) {
                try {
                    camera.setDisplayOrientation(angle);
                } catch (RuntimeException e) {
                    stopCamera();
                    errorView.setVisibility(View.VISIBLE);
                    return;
                }
                orientationDegrees = angle;
            }
            // TextureView stretches the rotated buffer to its bounds. Undo the stretch
            // by cropping the long axis about the center of the viewfinder.
            boolean sideways = angle == 90 || angle == 270;
            float aspect = sideways ? (float) previewHeight / previewWidth : (float) previewWidth / previewHeight;
            float ratio = aspect * height / width;
            Matrix transform = new Matrix();
            transform.setScale(Math.max(1f, ratio), Math.max(1f, 1f / ratio), width / 2f, height / 2f);
            textureView.setTransform(transform);
        }

        @Override
        public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
            stopCamera();
            return true;
        }

        @Override
        public void onSurfaceTextureUpdated(SurfaceTexture surface) { }

        private void startCamera(SurfaceTexture surface) {
            new Thread(() -> openCamera(surface)).start();
        }

        private synchronized void openCamera(SurfaceTexture surface) {
            if (!session.isActive()) return;
            int count = Camera.getNumberOfCameras();
            int cameraId = -1;
            for (int i = 0; i < count; i++) {
                Camera.getCameraInfo(i, cameraInfo);
                if (cameraInfo.facing == Camera.CameraInfo.CAMERA_FACING_BACK) {
                    cameraId = i;
                    break;
                }
            }
            if (cameraId == -1 && count > 0) cameraId = 0;

            try {
                camera = cameraId >= 0 ? Camera.open(cameraId) : Camera.open();
            } catch (Exception e) {
                camera = null;
            }

            if (camera == null) {
                activity.runOnUiThread(() -> errorView.setVisibility(View.VISIBLE));
                return;
            }

            try {
                if (cameraId >= 0) {
                    Camera.getCameraInfo(cameraId, cameraInfo);
                } else {
                    cameraInfo.orientation = 90;
                }
                orientationDegrees = 0;

                Camera.Parameters params = camera.getParameters();
                List<Integer> formats = params.getSupportedPreviewFormats();
                if (formats != null && formats.contains(ImageFormat.NV21)) {
                    params.setPreviewFormat(ImageFormat.NV21);
                }

                List<String> focusModes = params.getSupportedFocusModes();
                defaultFocusMode = null;
                if (focusModes != null) {
                    String[] priority = {
                            Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE,
                            Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO,
                            Camera.Parameters.FOCUS_MODE_AUTO,
                            Camera.Parameters.FOCUS_MODE_MACRO
                    };
                    for (String mode : priority) {
                        if (focusModes.contains(mode)) {
                            params.setFocusMode(mode);
                            defaultFocusMode = mode;
                            break;
                        }
                    }
                }

                List<Camera.Size> sizes = params.getSupportedPreviewSizes();
                if (sizes != null && !sizes.isEmpty()) {
                    List<int[]> sizePairs = new ArrayList<>(sizes.size());
                    for (Camera.Size s : sizes) {
                        sizePairs.add(new int[]{s.width, s.height});
                    }
                    int[] chosen = choosePreviewSize(sizePairs);
                    if (chosen != null) {
                        params.setPreviewSize(chosen[0], chosen[1]);
                    }
                }

                camera.setParameters(params);
                Camera.Parameters actualParams = camera.getParameters();
                Camera.Size actual = actualParams.getPreviewSize();
                previewWidth = actual.width;
                previewHeight = actual.height;
                int actualFormat = actualParams.getPreviewFormat();

                try {
                    Camera.Parameters optParams = camera.getParameters();
                    boolean changed = false;
                    if (optParams.getMaxNumFocusAreas() > 0) {
                        optParams.setFocusAreas(Collections.singletonList(
                                new Camera.Area(new Rect(-350, -350, 350, 350), 1000)));
                        changed = true;
                    }
                    if (optParams.getMaxNumMeteringAreas() > 0) {
                        optParams.setMeteringAreas(Collections.singletonList(
                                new Camera.Area(new Rect(-350, -350, 350, 350), 1000)));
                        changed = true;
                    }
                    if (changed) {
                        camera.setParameters(optParams);
                    }
                } catch (Exception ignored) { }

                zoom2xIndex = -1;
                isZoomed = false;
                try {
                    if (actualParams.isZoomSupported()) {
                        List<Integer> ratios = actualParams.getZoomRatios();
                        if (ratios != null && !ratios.isEmpty()) {
                            int bestIdx = -1;
                            int bestDiff = Integer.MAX_VALUE;
                            for (int i = 0; i < ratios.size(); i++) {
                                int r = ratios.get(i);
                                if (r >= 150) {
                                    int diff = Math.abs(r - 200);
                                    if (diff < bestDiff) {
                                        bestDiff = diff;
                                        bestIdx = i;
                                    }
                                }
                            }
                            zoom2xIndex = bestIdx;
                        }
                    }
                } catch (Exception ignored) { }

                camera.setPreviewTexture(surface);
                int bpp = ImageFormat.getBitsPerPixel(actualFormat);
                int minNv21 = (int) ((long) previewWidth * previewHeight * 3 / 2);
                int bufSize = bpp > 0 ? Math.max(minNv21, (int) ((long) previewWidth * previewHeight * bpp / 8)) : minNv21;
                camera.addCallbackBuffer(new byte[bufSize]);
                camera.addCallbackBuffer(new byte[bufSize]);
                camera.setPreviewCallbackWithBuffer((data, cam) -> {
                    if (data == null) return;
                    if (!session.isActive() || !isAnalyzing.compareAndSet(false, true)) {
                        returnCallbackBuffer(cam, data);
                        return;
                    }
                    try {
                        executor.execute(() -> {
                            try {
                                String text = decodeYUV(data, previewWidth, previewHeight, orientationDegrees);
                                if (text != null && !text.trim().isEmpty()) {
                                    if (session.queueResult()) {
                                        activity.runOnUiThread(() -> {
                                            if (!dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) return;
                                            if (!session.deliverResult()) return;
                                            textureView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                                            dialog.dismiss();
                                            onResult.accept(text.trim());
                                        });
                                    }
                                }
                            } catch (Exception ignored) {
                            } finally {
                                isAnalyzing.set(false);
                                returnCallbackBuffer(cam, data);
                            }
                        });
                    } catch (RejectedExecutionException ignored) {
                        isAnalyzing.set(false);
                        returnCallbackBuffer(cam, data);
                    }
                });
                camera.startPreview();
                final boolean showZoom = zoom2xIndex > 0;
                activity.runOnUiThread(() -> {
                    updatePreview();
                    if (zoomBtn != null) {
                        zoomBtn.setVisibility(showZoom ? View.VISIBLE : View.GONE);
                    }
                });
            } catch (Exception e) {
                stopCamera();
                activity.runOnUiThread(() -> errorView.setVisibility(View.VISIBLE));
            }
        }

        synchronized void focusCenter() {
            textureView.removeCallbacks(restoreFocusTask);
            if (camera == null || !session.isActive()) return;
            try {
                camera.cancelAutoFocus();
                Camera.Parameters params = camera.getParameters();
                List<String> focusModes = params.getSupportedFocusModes();
                boolean changed = false;
                if (focusModes != null && focusModes.contains(Camera.Parameters.FOCUS_MODE_AUTO)) {
                    params.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
                    changed = true;
                }
                if (params.getMaxNumFocusAreas() > 0) {
                    params.setFocusAreas(Collections.singletonList(
                            new Camera.Area(new Rect(-350, -350, 350, 350), 1000)));
                    changed = true;
                }
                if (params.getMaxNumMeteringAreas() > 0) {
                    params.setMeteringAreas(Collections.singletonList(
                            new Camera.Area(new Rect(-350, -350, 350, 350), 1000)));
                    changed = true;
                }
                if (changed) {
                    camera.setParameters(params);
                }
                camera.autoFocus((success, cam) -> {
                    if (Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE.equals(defaultFocusMode)
                            || Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO.equals(defaultFocusMode)) {
                        textureView.postDelayed(restoreFocusTask, 2000);
                    }
                });
            } catch (RuntimeException ignored) { }
        }

        private synchronized void restoreContinuousFocus() {
            if (camera == null || !session.isActive() || defaultFocusMode == null) return;
            try {
                camera.cancelAutoFocus();
                Camera.Parameters params = camera.getParameters();
                params.setFocusMode(defaultFocusMode);
                camera.setParameters(params);
            } catch (RuntimeException ignored) { }
        }

        synchronized boolean toggleZoom() {
            if (camera == null || !session.isActive() || zoom2xIndex <= 0) return isZoomed;
            try {
                Camera.Parameters params = camera.getParameters();
                int target = isZoomed ? 0 : zoom2xIndex;
                if (target <= params.getMaxZoom()) {
                    params.setZoom(target);
                    camera.setParameters(params);
                    isZoomed = !isZoomed;
                }
            } catch (RuntimeException ignored) { }
            return isZoomed;
        }

        private static void returnCallbackBuffer(Camera cam, byte[] data) {
            if (cam == null || data == null) return;
            try {
                cam.addCallbackBuffer(data);
            } catch (Exception ignored) { }
        }

        private synchronized void stopCamera() {
            textureView.removeCallbacks(restoreFocusTask);
            if (camera != null) {
                try {
                    camera.setPreviewCallbackWithBuffer(null);
                    camera.stopPreview();
                    camera.release();
                } catch (Exception ignored) { }
                camera = null;
            }
        }

        synchronized void release() {
            session.cancel();
            textureView.removeCallbacks(restoreFocusTask);
            activity.getSystemService(DisplayManager.class).unregisterDisplayListener(this);
            stopCamera();
            executor.shutdownNow();
        }
    }
}
