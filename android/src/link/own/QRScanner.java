package link.own;

import android.Manifest;
import androidx.appcompat.app.AppCompatActivity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.ImageFormat;
import android.hardware.Camera;
import android.os.Bundle;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import com.google.android.material.button.MaterialButton;
import android.widget.FrameLayout;
import android.widget.TextView;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@SuppressWarnings("deprecation")
public final class QRScanner extends AppCompatActivity implements TextureView.SurfaceTextureListener {
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private Camera camera;
    private TextureView view;
    private int previewWidth;
    private int previewHeight;
    private int rotation;
    private TextView hint;
    private FrameGuide guide;
    private boolean resumed;
    private boolean ready;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout layout = new FrameLayout(this);
        layout.setBackgroundColor(Color.BLACK);
        getWindow().setStatusBarColor(OwnLinkStyle.NIGHT);
        getWindow().setNavigationBarColor(OwnLinkStyle.NIGHT);
        getWindow().getDecorView().setSystemUiVisibility(0);
        view = new TextureView(this);
        view.setSurfaceTextureListener(this);
        layout.addView(view, new FrameLayout.LayoutParams(-1, -1));
        guide = new FrameGuide();
        guide.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        layout.addView(guide, new FrameLayout.LayoutParams(-1, -1));

        MaterialButton close = new OwnLinkButton(this, com.google.android.material.R.attr.materialButtonStyle);
        close.setText("Back");
        close.setIconResource(R.drawable.ic_back);
        close.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        close.setIconTint(ColorStateList.valueOf(OwnLinkStyle.WHITE));
        close.setCornerRadius(dp(16));
        close.setContentDescription("Close scanner");
        close.setAllCaps(false);
        close.setMinHeight(dp(48));
        close.setTextColor(OwnLinkStyle.WHITE);
        close.setBackgroundTintList(ColorStateList.valueOf(0xea172942));
        close.setOnClickListener(clicked -> finish());
        FrameLayout.LayoutParams top = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        top.setMargins(dp(18), dp(15), dp(18), 0);
        layout.addView(close, top);

        hint = new TextView(this);
        hint.setText("Center the Fedora QR code inside the frame");
        hint.setGravity(Gravity.CENTER);
        hint.setTextColor(OwnLinkStyle.WHITE);
        hint.setTextSize(17);
        hint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        hint.setPadding(dp(17), dp(12), dp(17), dp(12));
        hint.setBackground(OwnLinkStyle.rounded(this, 0xea172942, 18, 0xff829ac1));
        FrameLayout.LayoutParams bottom = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        bottom.setMargins(dp(20), 0, dp(20), dp(24));
        layout.addView(hint, bottom);
        setContentView(layout);
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 1);
        }
    }

    @Override public void onResume() {
        super.onResume();
        resumed = true;
        startCamera();
    }

    @Override public void onPause() {
        resumed = false;
        closeCamera();
        super.onPause();
    }

    @Override public void onDestroy() {
        decoder.shutdownNow();
        super.onDestroy();
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
        ready = true;
        startCamera();
    }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
        alignPreview();
    }

    @Override public void onSurfaceTextureUpdated(SurfaceTexture surface) {}

    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
        ready = false;
        closeCamera();
        return true;
    }

    private void alignPreview() {
        int width = view.getWidth();
        int height = view.getHeight();
        if (previewWidth <= 0 || previewHeight <= 0 || width <= 0 || height <= 0) return;
        float[] crop = PreviewGeometry.centerCrop(width, height, previewWidth, previewHeight, rotation);
        Matrix transform = new Matrix();
        transform.setScale(crop[0], crop[1], width / 2f, height / 2f);
        view.setTransform(transform);
    }

    private int dp(float value) {
        return OwnLinkStyle.dp(this, value);
    }

    private final class FrameGuide extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();

        FrameGuide() {
            super(QRScanner.this);
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float side = Math.min(Math.min(getWidth() * .72f, getHeight() * .55f), dp(350));
            float x = getWidth() / 2f;
            float y = getHeight() / 2f;
            box.set(x - side / 2f, y - side / 2f, x + side / 2f, y + side / 2f);
            canvas.save();
            canvas.clipOutRect(box);
            canvas.drawColor(0x83091527);
            canvas.restore();
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2));
            paint.setColor(OwnLinkStyle.MINT);
            canvas.drawRoundRect(box, dp(16), dp(16), paint);
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (grants.length == 0 || grants[0] != PackageManager.PERMISSION_GRANTED) {
            setResult(RESULT_CANCELED, new Intent().putExtra("error", "Camera access is required to scan a QR code."));
            finish();
            return;
        }
        startCamera();
    }

    private void startCamera() {
        if (!ready || !resumed || camera != null ||
                checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        try {
            Camera.CameraInfo info = new Camera.CameraInfo();
            int index = 0;
            for (; index < Camera.getNumberOfCameras(); index++) {
                Camera.getCameraInfo(index, info);
                if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) break;
            }
            if (index == Camera.getNumberOfCameras()) throw new IOException("No back camera");
            camera = Camera.open(index);
            int displayRotation = getWindowManager().getDefaultDisplay().getRotation();
            int displayDegrees = displayRotation == Surface.ROTATION_90 ? 90 :
                    displayRotation == Surface.ROTATION_180 ? 180 :
                    displayRotation == Surface.ROTATION_270 ? 270 : 0;
            rotation = PreviewGeometry.orientation(info.orientation, displayDegrees);
            camera.setDisplayOrientation(rotation);
            Camera.Parameters params = camera.getParameters();
            params.setPreviewFormat(ImageFormat.NV21);
            List<String> focus = params.getSupportedFocusModes();
            if (focus != null && focus.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                params.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            }
            Camera.Size best = params.getPreviewSize();
            for (Camera.Size candidate : params.getSupportedPreviewSizes()) {
                if (Math.abs(candidate.width - 1280) < Math.abs(best.width - 1280)) best = candidate;
            }
            params.setPreviewSize(best.width, best.height);
            camera.setParameters(params);
            previewWidth = best.width;
            previewHeight = best.height;
            SurfaceTexture surface = view.getSurfaceTexture();
            if (surface == null) throw new IOException("Preview surface unavailable");
            surface.setDefaultBufferSize(best.width, best.height);
            alignPreview();
            camera.setPreviewTexture(surface);
            camera.startPreview();
            if (OwnLinkMotion.enabled()) {
                guide.setAlpha(.55f);
                guide.animate().alpha(1f).setInterpolator(OwnLinkMotion.ENTER).setDuration(175).start();
            }
            frame(camera, best.width, best.height);
        } catch (RuntimeException | IOException error) {
            closeCamera();
            hint.setText("The camera is unavailable. Close other camera apps and try again.");
        }
    }

    private void frame(Camera source, int width, int height) {
        source.setOneShotPreviewCallback((bytes, current) -> {
            if (current != camera) return;
            if (bytes == null || bytes.length < width * height) {
                view.postDelayed(() -> {
                    if (camera == source) frame(source, width, height);
                }, 100);
                return;
            }
            decoder.execute(() -> {
                String decoded = null;
                try {
                    PlanarYUVLuminanceSource image = new PlanarYUVLuminanceSource(bytes, width, height,
                            0, 0, width, height, false);
                    decoded = new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(image))).getText();
                } catch (ReaderException ignored) {
                    // Keep scanning until a readable code appears.
                }
                String code = decoded;
                runOnUiThread(() -> {
                    if (camera != current || isFinishing()) return;
                    if (code != null && code.startsWith("ownlink://pair?")) {
                        if (android.os.Build.VERSION.SDK_INT >= 30) {
                            guide.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
                        }
                        setResult(RESULT_OK, new Intent().putExtra("qr", code));
                        finish();
                    } else {
                        if (code != null) hint.setText("Scan the pairing QR code shown in OwnLink on Fedora.");
                        frame(source, width, height);
                    }
                });
            });
        });
    }

    private void closeCamera() {
        if (camera == null) return;
        Camera previous = camera;
        camera = null;
        previous.release();
    }
}
