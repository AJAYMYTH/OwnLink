package link.own;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.ImageView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;

final class OwnLinkToast {
    enum Kind { INFO, SUCCESS, ERROR }

    private final MaterialCardView bar;
    private final ImageView glyph;
    private final TextView text;
    private final int offset;
    private int version;
    private final Runnable dismiss = this::hide;

    OwnLinkToast(FrameLayout container) {
        Context context = container.getContext();
        offset = OwnLinkStyle.dp(context, 14);
        bar = new MaterialCardView(context);
        bar.setRadius(OwnLinkStyle.dp(context, 21));
        bar.setCardBackgroundColor(OwnLinkStyle.NIGHT);
        bar.setStrokeWidth(OwnLinkStyle.dp(context, 1));
        bar.setCardElevation(OwnLinkStyle.dp(context, 12));
        LinearLayout body = new LinearLayout(context);
        body.setGravity(Gravity.CENTER_VERTICAL);
        body.setPadding(offset, OwnLinkStyle.dp(context, 6), OwnLinkStyle.dp(context, 6), OwnLinkStyle.dp(context, 6));
        body.setMinimumHeight(OwnLinkStyle.dp(context, 58));
        bar.addView(body, new FrameLayout.LayoutParams(-1, -2));
        glyph = new ImageView(context);
        glyph.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        int glyphSize = OwnLinkStyle.dp(context, 23);
        body.addView(glyph, new LinearLayout.LayoutParams(glyphSize, glyphSize));
        text = new TextView(context);
        text.setTextSize(14);
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        text.setTextColor(OwnLinkStyle.WHITE);
        text.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout.LayoutParams copy = new LinearLayout.LayoutParams(0, -2, 1);
        copy.setMarginStart(OwnLinkStyle.dp(context, 10));
        body.addView(text, copy);
        MaterialButton close = new MaterialButton(context);
        close.setIconResource(R.drawable.ic_dismiss);
        close.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        close.setIconTint(ColorStateList.valueOf(OwnLinkStyle.WHITE));
        close.setBackgroundTintList(ColorStateList.valueOf(Color.TRANSPARENT));
        close.setMinWidth(0);
        close.setMinimumWidth(0);
        close.setInsetTop(0);
        close.setInsetBottom(0);
        close.setPadding(0, 0, 0, 0);
        close.setIconPadding(0);
        close.setStateListAnimator(null);
        close.setContentDescription("Dismiss message");
        close.setOnClickListener(view -> hide());
        int affordance = OwnLinkStyle.dp(context, 48);
        body.addView(close, new LinearLayout.LayoutParams(affordance, affordance));
        FrameLayout.LayoutParams placement = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        placement.setMargins(offset, 0, offset, OwnLinkStyle.dp(context, 101));
        container.addView(bar, placement);
        bar.setVisibility(View.GONE);
    }

    void show(String message, Kind kind) {
        boolean visible = bar.getVisibility() == View.VISIBLE;
        version++;
        bar.removeCallbacks(dismiss);
        bar.animate().cancel();
        int accent = kind == Kind.SUCCESS ? OwnLinkStyle.MINT : kind == Kind.ERROR ? 0xffffbdc3 : 0xffc1d5ff;
        glyph.setImageResource(kind == Kind.SUCCESS ? R.drawable.ic_synced :
                kind == Kind.ERROR ? R.drawable.ic_warning : R.drawable.ic_info);
        glyph.setImageTintList(ColorStateList.valueOf(accent));
        bar.setStrokeColor(accent);
        bar.setVisibility(View.VISIBLE);
        text.setText(message);
        if (OwnLinkMotion.enabled()) {
            bar.setAlpha(visible ? Math.max(.75f, bar.getAlpha()) : 0f);
            bar.setTranslationY(visible ? 0f : offset);
            bar.animate().alpha(1f).translationY(0f).setDuration(210)
                    .setInterpolator(OwnLinkMotion.ENTER).start();
        } else {
            bar.setAlpha(1f);
            bar.setTranslationY(0f);
        }
        bar.postDelayed(dismiss, kind == Kind.ERROR ? 6200 : 3800);
    }

    void setDockVisible(boolean visible) {
        FrameLayout.LayoutParams placement = (FrameLayout.LayoutParams) bar.getLayoutParams();
        int margin = OwnLinkStyle.dp(bar.getContext(), visible ? 101 : 12);
        if (placement.bottomMargin != margin) {
            placement.bottomMargin = margin;
            bar.setLayoutParams(placement);
        }
    }

    void close() {
        version++;
        bar.removeCallbacks(dismiss);
        bar.animate().cancel();
        bar.setVisibility(View.GONE);
    }

    private void hide() {
        bar.removeCallbacks(dismiss);
        if (bar.getVisibility() != View.VISIBLE) return;
        int current = ++version;
        bar.animate().cancel();
        if (OwnLinkMotion.enabled()) {
            bar.animate().alpha(0f).translationY(offset).setDuration(145).setInterpolator(OwnLinkMotion.EXIT).withEndAction(() -> {
                if (current == version) bar.setVisibility(View.GONE);
            }).start();
        } else {
            bar.setVisibility(View.GONE);
        }
    }
}
