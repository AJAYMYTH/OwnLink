package link.own;

import android.animation.ValueAnimator;
import android.view.View;
import android.view.animation.AlphaAnimation;
import android.view.animation.Animation;
import android.view.animation.AnimationSet;
import android.view.animation.PathInterpolator;
import android.view.animation.TranslateAnimation;

final class OwnLinkMotion {
    static final PathInterpolator ENTER = new PathInterpolator(.2f, 0f, 0f, 1f);
    static final PathInterpolator EXIT = new PathInterpolator(.4f, 0f, 1f, 1f);

    private OwnLinkMotion() {}

    static boolean enabled() {
        return ValueAnimator.areAnimatorsEnabled();
    }

    static Animation pageIn(float offset) {
        AnimationSet incoming = new AnimationSet(true);
        incoming.addAnimation(new AlphaAnimation(.55f, 1f));
        incoming.addAnimation(new TranslateAnimation(0, 0, offset, 0));
        incoming.setDuration(175);
        incoming.setInterpolator(ENTER);
        return incoming;
    }

    static void connectionChanged(View badge) {
        if (!enabled()) return;
        badge.animate().cancel();
        badge.setScaleX(.96f);
        badge.setScaleY(.96f);
        badge.setAlpha(.8f);
        badge.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(220).setInterpolator(ENTER).start();
    }
}
