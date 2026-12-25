package com.localsend.nativeclient;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.hardware.Camera;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.LuminanceSource;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * QR code scanner: camera preview (framework Camera API, works from Android 4.0 on) decoded
 * with ZXing. Returns the code's text in {@link #EXTRA_RESULT}; callers look for an address.
 */
@SuppressWarnings("deprecation")
public final class ScanActivity extends BaseActivity implements SurfaceHolder.Callback, Camera.PreviewCallback {

    public static final String EXTRA_RESULT = "result";
    private static final String TAG = "ScanActivity";

    private FrameLayout previewBox;
    private SurfaceView surface;
    private boolean hasSurface;
    private Camera camera;
    private int previewW;
    private int previewH;
    private int displayOrientation;
    private boolean torchSupported;
    private boolean torchOn;
    private ImageView torchBtn;
    private TextView message;
    private LinearLayout messageBox;
    private boolean finished;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final QRCodeReader reader = new QRCodeReader();
    private final Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
    private final Runnable focusLoop = new Runnable() {
        @Override
        public void run() {
            if (camera == null) return;
            try {
                camera.autoFocus(null);
            } catch (Exception ignored) { }
            main.postDelayed(this, 2000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        setBarColors(Color.BLACK, Color.BLACK);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        previewBox = new FrameLayout(this);
        surface = new SurfaceView(this);
        previewBox.addView(surface, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH, Gravity.CENTER));
        root.addView(previewBox, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));
        root.addView(new Overlay(this), new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));

        // Top bar over the preview.
        LinearLayout bar = Ui.hbox(this);
        Ui.pad(bar, 4, 8, 4, 8);
        bar.addView(Ui.iconButton(this, R.drawable.ic_back, Color.WHITE, v -> finish()));
        TextView title = Ui.oneLine(Ui.text(this, L.s(R.string.scan_qr), 20, Color.WHITE));
        Ui.pad(title, 8, 0, 0, 0);
        bar.addView(title, Ui.lp(0, Ui.WRAP, 1f));
        torchBtn = Ui.iconButton(this, R.drawable.ic_flash_off, Color.WHITE, v -> setTorch(!torchOn));
        torchBtn.setContentDescription(L.s(R.string.flashlight));
        torchBtn.setVisibility(View.GONE);
        bar.addView(torchBtn);
        root.addView(bar, new FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.TOP));

        // Bottom: hint, or an error with actions.
        LinearLayout bottom = Ui.vbox(this);
        bottom.setGravity(Gravity.CENTER_HORIZONTAL);
        Ui.pad(bottom, 24, 16, 24, 32);
        messageBox = Ui.vbox(this);
        messageBox.setGravity(Gravity.CENTER_HORIZONTAL);
        message = Ui.text(this, L.s(R.string.scan_hint), 15, Color.WHITE);
        message.setGravity(Gravity.CENTER);
        messageBox.addView(message, Ui.lp(Ui.MATCH, Ui.WRAP));
        bottom.addView(messageBox, Ui.lp(Ui.MATCH, Ui.WRAP));
        TextView manual = Ui.button(this, L.s(R.string.enter_address_instead), Ui.BTN_TONAL, v -> manualEntry());
        LinearLayout.LayoutParams ml = Ui.lp(Ui.WRAP, Ui.WRAP);
        ml.topMargin = Ui.dp(this, 16);
        bottom.addView(manual, ml);
        root.addView(bottom, new FrameLayout.LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.BOTTOM));

        setContentView(root);
        surface.getHolder().addCallback(this);
        if (Camera.getNumberOfCameras() == 0) {
            showProblem(L.s(R.string.no_camera), false);
        } else if (!granted(Manifest.permission.CAMERA)) {
            requestPerms(() -> {
                if (granted(Manifest.permission.CAMERA)) startCamera();
                else showProblem(L.s(R.string.camera_denied), true);
            }, Manifest.permission.CAMERA);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Camera.getNumberOfCameras() > 0 && granted(Manifest.permission.CAMERA)) {
            messageBox.removeAllViews();
            messageBox.addView(message, Ui.lp(Ui.MATCH, Ui.WRAP));
            message.setText(L.s(R.string.scan_hint));
            startCamera();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopCamera();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        worker.shutdownNow();
    }

    private void manualEntry() {
        Ui.prompt(this, L.s(R.string.enter_address), null, L.s(R.string.address_hint),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, null, null, this::deliver);
    }

    private void deliver(String text) {
        if (finished) return;
        finished = true;
        setResult(RESULT_OK, new Intent().putExtra(EXTRA_RESULT, text));
        finish();
    }

    private void showProblem(String text, boolean settings) {
        messageBox.removeAllViews();
        TextView t = Ui.text(this, text, 15, Color.WHITE);
        t.setGravity(Gravity.CENTER);
        messageBox.addView(t, Ui.lp(Ui.MATCH, Ui.WRAP));
        if (settings) {
            TextView b = Ui.button(this, L.s(R.string.open_settings), Ui.BTN_FILLED, v -> openAppSettings());
            LinearLayout.LayoutParams bl = Ui.lp(Ui.WRAP, Ui.WRAP);
            bl.topMargin = Ui.dp(this, 12);
            messageBox.addView(b, bl);
        }
    }

    // ------------------------------------------------------------------ camera

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        hasSurface = true;
        if (granted(Manifest.permission.CAMERA) && !isFinishing()) startCamera();
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        hasSurface = false;
        stopCamera();
    }

    private static int backCamera() {
        Camera.CameraInfo info = new Camera.CameraInfo();
        for (int i = 0; i < Camera.getNumberOfCameras(); i++) {
            Camera.getCameraInfo(i, info);
            if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) return i;
        }
        return 0;
    }

    private void startCamera() {
        if (camera != null || !hasSurface || finished) return;
        try {
            int id = backCamera();
            camera = Camera.open(id);
            if (camera == null) throw new RuntimeException("Camera.open returned null");
            Camera.Parameters prm = camera.getParameters();
            Camera.Size size = choosePreviewSize(prm.getSupportedPreviewSizes());
            if (size != null) prm.setPreviewSize(size.width, size.height);
            List<String> focus = prm.getSupportedFocusModes();
            boolean continuous = false;
            if (focus != null && focus.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                prm.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
                continuous = true;
            } else if (focus != null && focus.contains(Camera.Parameters.FOCUS_MODE_AUTO)) {
                prm.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
            }
            List<String> flash = prm.getSupportedFlashModes();
            torchSupported = flash != null && flash.contains(Camera.Parameters.FLASH_MODE_TORCH);
            try {
                camera.setParameters(prm);
            } catch (RuntimeException e) {
                Log.w(TAG, "setParameters: " + e);
            }
            Camera.Size actual = camera.getParameters().getPreviewSize();
            previewW = actual.width;
            previewH = actual.height;
            displayOrientation = orientationFor(id);
            camera.setDisplayOrientation(displayOrientation);
            camera.setPreviewDisplay(surface.getHolder());
            camera.startPreview();
            layoutPreview();
            torchBtn.setVisibility(torchSupported ? View.VISIBLE : View.GONE);
            if (torchOn) setTorch(true);
            if (!continuous && focus != null && focus.contains(Camera.Parameters.FOCUS_MODE_AUTO)) {
                main.postDelayed(focusLoop, 500);
            }
            requestFrame();
        } catch (Exception e) {
            Log.w(TAG, "camera", e);
            stopCamera();
            showProblem(L.s(R.string.camera_error) + "\n" + e.getMessage(), false);
        }
    }

    private void stopCamera() {
        main.removeCallbacks(focusLoop);
        if (camera == null) return;
        try {
            camera.setPreviewCallback(null);
            camera.stopPreview();
        } catch (Exception ignored) { }
        try {
            camera.release();
        } catch (Exception ignored) { }
        camera = null;
    }

    private void setTorch(boolean on) {
        torchOn = on;
        torchBtn.setImageResource(on ? R.drawable.ic_flash_on : R.drawable.ic_flash_off);
        if (camera == null || !torchSupported) return;
        try {
            Camera.Parameters prm = camera.getParameters();
            prm.setFlashMode(on ? Camera.Parameters.FLASH_MODE_TORCH : Camera.Parameters.FLASH_MODE_OFF);
            camera.setParameters(prm);
        } catch (RuntimeException e) {
            Log.w(TAG, "torch: " + e);
        }
    }

    /** About 720p: sharp enough for small codes, light enough for old phones. */
    private static Camera.Size choosePreviewSize(List<Camera.Size> sizes) {
        if (sizes == null || sizes.isEmpty()) return null;
        Camera.Size best = null;
        long bestScore = Long.MAX_VALUE;
        for (Camera.Size s : sizes) {
            long score = Math.abs((long) s.width * s.height - 1280L * 720L);
            if (Math.max(s.width, s.height) > 1920) score += 1L << 40;
            if (score < bestScore) {
                best = s;
                bestScore = score;
            }
        }
        return best;
    }

    private int orientationFor(int id) {
        Camera.CameraInfo info = new Camera.CameraInfo();
        Camera.getCameraInfo(id, info);
        int rotation = getWindowManager().getDefaultDisplay().getRotation();
        int degrees = rotation == Surface.ROTATION_90 ? 90 : rotation == Surface.ROTATION_180 ? 180
                : rotation == Surface.ROTATION_270 ? 270 : 0;
        if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) {
            return (360 - (info.orientation + degrees) % 360) % 360;
        }
        return (info.orientation - degrees + 360) % 360;
    }

    /** Scales the preview to cover the screen without distortion (cropping the overflow). */
    private void layoutPreview() {
        previewBox.post(() -> {
            int bw = previewBox.getWidth();
            int bh = previewBox.getHeight();
            if (bw == 0 || bh == 0 || previewW == 0) return;
            boolean rotated = displayOrientation % 180 != 0;
            float pw = rotated ? previewH : previewW;
            float ph = rotated ? previewW : previewH;
            float scale = Math.max(bw / pw, bh / ph);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    Math.round(pw * scale), Math.round(ph * scale), Gravity.CENTER);
            surface.setLayoutParams(lp);
        });
    }

    private void requestFrame() {
        if (camera != null && !finished) {
            try {
                camera.setOneShotPreviewCallback(this);
            } catch (RuntimeException ignored) { }
        }
    }

    @Override
    public void onPreviewFrame(final byte[] data, Camera cam) {
        if (finished || data == null) return;
        final int w = previewW;
        final int h = previewH;
        try {
            worker.execute(() -> {
                final String text = decode(data, w, h);
                main.post(() -> {
                    if (text != null) deliver(text);
                    else requestFrame();
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) { }
    }

    /** Decodes the centre of an NV21 frame (normal and inverted, for codes on dark screens). */
    private String decode(byte[] data, int w, int h) {
        int side = Math.min(w, h) * 4 / 5;
        int left = (w - side) / 2;
        int top = (h - side) / 2;
        try {
            LuminanceSource src = new PlanarYUVLuminanceSource(data, w, h, left, top, side, side, false);
            String r = tryDecode(src);
            if (r == null) r = tryDecode(src.invert());
            return r;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private String tryDecode(LuminanceSource src) {
        try {
            Result r = reader.decode(new BinaryBitmap(new HybridBinarizer(src)), hints);
            return r.getText();
        } catch (ReaderException e) {
            return null;
        } finally {
            reader.reset();
        }
    }

    /** Dims everything but the scan window and draws its corners. */
    private final class Overlay extends View {
        private final Paint dim = new Paint();
        private final Paint corner = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private final Path path = new Path();

        Overlay(Context c) {
            super(c);
            dim.setColor(0x99000000);
            corner.setColor(Color.WHITE);
            corner.setStyle(Paint.Style.STROKE);
            corner.setStrokeWidth(Ui.dp(c, 4));
            corner.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float side = Math.min(w, h) * 0.7f;
            float l = (w - side) / 2;
            float t = (h - side) / 2 - Ui.dp(getContext(), 24);
            box.set(l, t, l + side, t + side);
            canvas.drawRect(0, 0, w, box.top, dim);
            canvas.drawRect(0, box.bottom, w, h, dim);
            canvas.drawRect(0, box.top, box.left, box.bottom, dim);
            canvas.drawRect(box.right, box.top, w, box.bottom, dim);
            float len = side / 6;
            float r = Ui.dp(getContext(), 16);
            path.reset();
            // four rounded corners
            path.moveTo(box.left, box.top + len);
            path.lineTo(box.left, box.top + r);
            path.quadTo(box.left, box.top, box.left + r, box.top);
            path.lineTo(box.left + len, box.top);
            path.moveTo(box.right - len, box.top);
            path.lineTo(box.right - r, box.top);
            path.quadTo(box.right, box.top, box.right, box.top + r);
            path.lineTo(box.right, box.top + len);
            path.moveTo(box.right, box.bottom - len);
            path.lineTo(box.right, box.bottom - r);
            path.quadTo(box.right, box.bottom, box.right - r, box.bottom);
            path.lineTo(box.right - len, box.bottom);
            path.moveTo(box.left + len, box.bottom);
            path.lineTo(box.left + r, box.bottom);
            path.quadTo(box.left, box.bottom, box.left, box.bottom - r);
            path.lineTo(box.left, box.bottom - len);
            canvas.drawPath(path, corner);
        }
    }
}
