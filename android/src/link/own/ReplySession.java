package link.own;

import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import java.util.UUID;

final class ReplySession {
    static final String CLIENT = "replyClient";
    private static final String MIRROR = "mirror";

    private ReplySession() {}

    static boolean notificationAccess(Context context) {
        return context.getSystemService(NotificationManager.class).isNotificationListenerAccessGranted(
                new ComponentName(context, PhoneNotifications.class));
    }

    static boolean mirroring(Context context) {
        return Connection.preferences(context).getBoolean(MIRROR, false);
    }

    static boolean allowed(Context context) {
        return mirroring(context) && Connection.saved(context) != null && notificationAccess(context);
    }

    static String client(Context context) {
        return Connection.preferences(context).getString(CLIENT, "");
    }

    static void enable(Context context, boolean replies) {
        if (Connection.saved(context) == null || !notificationAccess(context)) {
            throw new IllegalStateException("Pair Fedora and grant notification access first.");
        }
        SharedPreferences.Editor settings = Connection.preferences(context).edit().putBoolean(MIRROR, true);
        if (replies && client(context).isEmpty()) settings.putString(CLIENT, newClient());
        settings.apply();
        PhoneNotifications.refreshActive();
        resume(context);
    }

    static String newClient() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    static void disableReplies(Context context) {
        Connection.preferences(context).edit().remove(CLIENT).apply();
        PhoneNotifications.refreshActive();
    }

    static void pause(Context context) {
        Connection.preferences(context).edit().putBoolean(MIRROR, false).remove(CLIENT).apply();
        context.stopService(new Intent(context, ReplyLinkService.class));
    }

    static void resume(Context context) {
        if (allowed(context)) {
            PhoneNotifications.ensureConnected(context);
            context.startForegroundService(new Intent(context, ReplyLinkService.class));
        }
    }
}
