package link.own;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;

final class OwnLinkStyle {
    static final int NIGHT = 0xff172942;
    static final int MINT = 0xffa2eed6;
    static final int WHITE = 0xfff6f9ff;

    private OwnLinkStyle() {}

    static int dp(Context context, float size) {
        return Math.round(size * context.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable rounded(Context context, int color, float radius, int border) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(context, radius));
        if (border != 0) drawable.setStroke(dp(context, 1), border);
        return drawable;
    }

}
