package link.own;

import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import java.util.UUID;

final class ReplySession {
    static final String CLIENT = "replyClient";

    private ReplySession() {}

    static boolean allowed(Context context) {
        return Connection.saved(context) != null && Connection.preferences(context).getBoolean("mirror", false) &&
                context.getSystemService(NotificationManager.class).isNotificationListenerAccessGranted(
                        new ComponentName(context, PhoneNotifications.class));
    }

    static String client(Context context) {
        return Connection.preferences(context).getString(CLIENT, "");
    }

    static void enable(Context context) {
        if (!allowed(context)) throw new IllegalStateException("Pair Fedora and enable notification mirroring first.");
        if (client(context).isEmpty()) {
            Connection.preferences(context).edit().putString(CLIENT, newClient()).apply();
        }
        resume(context);
        PhoneNotifications.updateReplyAvailability();
    }

    static String newClient() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    static void disable(Context context) {
        Connection.preferences(context).edit().remove(CLIENT).apply();
        context.stopService(new Intent(context, ReplyLinkService.class));
        PhoneNotifications.updateReplyAvailability();
    }

    static void resume(Context context) {
        if (!client(context).isEmpty() && allowed(context)) {
            context.startForegroundService(new Intent(context, ReplyLinkService.class));
        }
    }
}
