package link.own;

import android.content.Context;
import com.google.android.material.button.MaterialButton;

final class OwnLinkButton extends MaterialButton {
    private boolean compressed;

    OwnLinkButton(Context context, int style) {
        super(context, null, style);
    }

    @Override protected void drawableStateChanged() {
        super.drawableStateChanged();
        boolean pressed = isPressed() && isEnabled();
        if (!isAttachedToWindow() || pressed == compressed) return;
        compressed = pressed;
        animate().cancel();
        if (OwnLinkMotion.enabled()) {
            float size = pressed ? .976f : 1f;
            animate().scaleX(size).scaleY(size).setDuration(pressed ? 85 : 145)
                    .setInterpolator(OwnLinkMotion.ENTER).start();
        } else {
            setScaleX(1f);
            setScaleY(1f);
        }
    }
}
