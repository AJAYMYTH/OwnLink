package link.own;

import android.content.Context;
import android.annotation.SuppressLint;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import androidx.annotation.RequiresApi;

/** Captures only the strip behind the dock and bends it with a hardware shader. */
@SuppressLint("ViewConstructor") // Installed programmatically with an explicit backdrop View.
final class LiquidGlassDock extends FrameLayout {
    private final View backdrop;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bounds = new RectF();
    private final int[] position = new int[2];
    private final int[] backdropPosition = new int[2];
    private final int tint;
    private final int fallback;
    private final float radius;
    private final ViewTreeObserver.OnScrollChangedListener scroll = this::invalidateBackdrop;
    private final ViewTreeObserver.OnGlobalLayoutListener layout = this::invalidateBackdrop;
    private final Runnable capture = this::captureBackdrop;
    private Refraction refraction;
    private Bitmap sample;
    private boolean scheduled;
    private boolean hasSample;

    LiquidGlassDock(Context context, View backdrop) {
        super(context);
        this.backdrop = backdrop;
        tint = context.getColor(R.color.own_glass_tint);
        fallback = context.getColor(R.color.own_glass_fallback);
        radius = OwnLinkStyle.dp(context, 28);
        rim.setStrokeWidth(OwnLinkStyle.dp(context, 1));
        rim.setStyle(Paint.Style.STROKE);
        rim.setColor(context.getColor(R.color.own_glass_edge));
        setWillNotDraw(false);
        setBackground(OwnLinkStyle.rounded(context, android.graphics.Color.TRANSPARENT, 28, 0));
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                refraction = new Refraction();
            } catch (IllegalArgumentException unsupported) {
                refraction = null;
            }
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        getViewTreeObserver().addOnScrollChangedListener(scroll);
        getViewTreeObserver().addOnGlobalLayoutListener(layout);
        invalidateBackdrop();
    }

    @Override protected void onDetachedFromWindow() {
        getViewTreeObserver().removeOnScrollChangedListener(scroll);
        getViewTreeObserver().removeOnGlobalLayoutListener(layout);
        removeCallbacks(capture);
        scheduled = false;
        super.onDetachedFromWindow();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        bounds.set(0, 0, width, height);
        invalidateBackdrop();
    }

    void invalidateBackdrop() {
        if (refraction == null || scheduled || !isAttachedToWindow() || getVisibility() != VISIBLE) return;
        scheduled = true;
        postDelayed(capture, 32);
    }

    private void captureBackdrop() {
        scheduled = false;
        if (Build.VERSION.SDK_INT < 33 || refraction == null || !isShown() || getWidth() == 0 || getHeight() == 0 ||
                backdrop.getWidth() == 0 || !isHardwareAccelerated()) return;
        float scale = Math.min(.5f, 360f / getWidth());
        int width = Math.max(1, (int) Math.ceil(getWidth() * scale));
        int height = Math.max(1, (int) Math.ceil(getHeight() * scale));
        if (sample == null || sample.getWidth() != width || sample.getHeight() != height) {
            sample = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        }
        getLocationInWindow(position);
        backdrop.getLocationInWindow(backdropPosition);
        Canvas captureCanvas = new Canvas(sample);
        captureCanvas.drawColor(getContext().getColor(R.color.own_canvas));
        captureCanvas.scale(scale, scale);
        captureCanvas.translate(backdropPosition[0] - position[0], backdropPosition[1] - position[1]);
        try {
            backdrop.draw(captureCanvas);
            refraction.update(sample, scale, getWidth(), getHeight(), radius, tint);
            hasSample = true;
        } catch (RuntimeException unavailable) {
            refraction = null;
            hasSample = false;
        }
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        fill.setColor(fallback);
        fill.setShader(Build.VERSION.SDK_INT >= 33 && hasSample && canvas.isHardwareAccelerated() ? refraction.shader : null);
        canvas.drawRoundRect(bounds, radius, radius, fill);
        float inset = rim.getStrokeWidth() * .5f;
        canvas.drawRoundRect(inset, inset, getWidth() - inset, getHeight() - inset, radius - inset, radius - inset, rim);
    }

    @RequiresApi(33)
    private static final class Refraction {
        private static final String SOURCE = String.join("\n",
                "uniform shader backdrop;",
                "uniform float2 size;",
                "uniform float radius;",
                "layout(color) uniform half4 tint;",
                "half4 main(float2 p) {",
                "  float2 q = p - size * 0.5;",
                "  float2 edgeBox = max(size * 0.5 - radius, float2(0.0));",
                "  float2 outer = abs(q) - edgeBox;",
                "  float dist = length(max(outer, float2(0.0))) + min(max(outer.x, outer.y), 0.0) - radius;",
                "  float edge = 1.0 - smoothstep(0.0, radius * 0.75, max(-dist, 0.0));",
                "  float2 normal = q - clamp(q, -edgeBox, edgeBox);",
                "  float2 direction = normal / max(1.0, length(normal));",
                "  float2 uv = clamp(p - direction * (edge * edge * radius * 0.63), float2(0.0), size - 1.0);",
                "  half3 colors = backdrop.eval(uv).rgb * half(0.40);",
                "  colors += (backdrop.eval(uv + float2(2.0, 0.0)).rgb + backdrop.eval(uv - float2(2.0, 0.0)).rgb) * half(0.15);",
                "  colors += (backdrop.eval(uv + float2(0.0, 2.0)).rgb + backdrop.eval(uv - float2(0.0, 2.0)).rgb) * half(0.15);",
                "  half3 base = mix(colors, tint.rgb, half(0.80));",
                "  half sheen = half(edge * max(0.0, -direction.y) * 0.055);",
                "  return half4(base + sheen, 1.0);",
                "}");
        final RuntimeShader shader = new RuntimeShader(SOURCE);
        private Bitmap lastSample;
        private BitmapShader input;

        void update(Bitmap sample, float scale, int width, int height, float radius, int tint) {
            if (lastSample != sample) {
                input = new BitmapShader(sample, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                lastSample = sample;
            }
            Matrix inputTransform = new Matrix();
            inputTransform.setScale(1f / scale, 1f / scale);
            input.setLocalMatrix(inputTransform);
            shader.setInputShader("backdrop", input);
            shader.setFloatUniform("size", width, height);
            shader.setFloatUniform("radius", radius);
            shader.setColorUniform("tint", tint);
        }
    }
}
