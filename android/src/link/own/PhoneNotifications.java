package link.own;

import android.app.Notification;
import android.app.KeyguardManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Base64;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;
import org.json.JSONObject;

public final class PhoneNotifications extends NotificationListenerService {
    private static volatile PhoneNotifications listener;
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1);
    private final LinkedHashMap<String, Pending> queue = new LinkedHashMap<>();
    private boolean scheduled;

    @Override public void onListenerConnected() {
        super.onListenerConnected();
        listener = this;
        if (!ReplySession.client(this).isEmpty()) updateReplyAvailability();
    }

    @Override public void onListenerDisconnected() {
        if (listener == this) listener = null;
        super.onListenerDisconnected();
    }

    static boolean connected() { return listener != null; }

    static void updateReplyAvailability() {
        PhoneNotifications current = listener;
        if (current == null) return;
        new Handler(Looper.getMainLooper()).post(() -> {
            if (listener != current) return;
            try {
                StatusBarNotification[] active = current.getActiveNotifications();
                if (active == null) return;
                Arrays.sort(active, Comparator.comparingLong(StatusBarNotification::getPostTime));
                for (int i = Math.max(0, active.length - 25); i < active.length; i++) {
                    current.publish(active[i], true);
                }
            } catch (SecurityException ignored) {
                // Android may revoke access while refreshing.
            }
        });
    }

    @Override
    public void onNotificationPosted(StatusBarNotification posted) {
        publish(posted, false);
    }

    private void publish(StatusBarNotification posted, boolean quiet) {
        if (getPackageName().equals(posted.getPackageName()) || !canMirror(posted) ||
                !Connection.preferences(this).getBoolean("mirror", false)) return;
        Connection connection = Connection.saved(this);
        if (connection == null) return;
        Notification notification = posted.getNotification();
        String title = title(notification);
        String body = body(notification);
        if (title.isEmpty() && body.isEmpty()) return;
        String key;
        JSONObject data;
        try {
            key = keyOf(posted);
            data = new JSONObject().put("key", key).put("app", limit(appName(posted), 120))
                    .put("title", title).put("body", body);
            if (quiet) data.put("quiet", true);
            String client = ReplySession.client(this);
            ReplyAction action = client.isEmpty() ? null : replyAction(posted);
            if (action != null) {
                data.put("replyClient", client).put("replyToken", tokenOf(posted, action));
            }
        } catch (JSONException | NoSuchAlgorithmException ignoredError) {
            return;
        }
        synchronized (queue) {
            if (worker.isShutdown()) return;
            queue.remove(key);
            queue.put(key, new Pending(key, data, connection));
            if (queue.size() > 48) queue.remove(queue.keySet().iterator().next());
            if (!scheduled) schedule(0);
        }
    }

    private void schedule(int delaySeconds) {
        scheduled = true;
        worker.schedule(this::drainOne, delaySeconds, TimeUnit.SECONDS);
    }

    private void drainOne() {
        Pending pending;
        synchronized (queue) {
            if (queue.isEmpty() || worker.isShutdown()) {
                scheduled = false;
                return;
            }
            pending = queue.values().iterator().next();
        }
        int retry = 0;
        if (Connection.preferences(this).getBoolean("mirror", false) &&
                pending.connection.sameAs(Connection.saved(this)) &&
                SystemClock.elapsedRealtime() - pending.queuedAt < 15 * 60_000) {
            try {
                pending.connection.notify(pending.data);
            } catch (Connection.HttpError error) {
                if (error.code >= 500 || error.code == 429) retry = pending.delay();
            } catch (IOException error) {
                retry = pending.delay();
            }
        }
        synchronized (queue) {
            if (queue.get(pending.key) == pending && retry == 0) queue.remove(pending.key);
            if (queue.isEmpty() || worker.isShutdown()) scheduled = false;
            else schedule(retry);
        }
    }

    @Override
    public void onDestroy() {
        if (listener == this) listener = null;
        synchronized (queue) {
            worker.shutdownNow();
            queue.clear();
        }
        super.onDestroy();
    }

    private static boolean canMirror(StatusBarNotification posted) {
        Notification notification = posted.getNotification();
        int ignored = Notification.FLAG_GROUP_SUMMARY | Notification.FLAG_LOCAL_ONLY;
        return notification.extras != null && notification.visibility != Notification.VISIBILITY_SECRET &&
                (notification.flags & ignored) == 0;
    }

    private static String title(Notification notification) {
        return limit(notification.extras.getCharSequence(Notification.EXTRA_TITLE), 220);
    }

    private static String body(Notification notification) {
        CharSequence expanded = notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
        return limit(expanded != null ? expanded : notification.extras.getCharSequence(Notification.EXTRA_TEXT), 1400);
    }

    private static String keyOf(StatusBarNotification posted) throws NoSuchAlgorithmException {
        return Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(
                posted.getKey().getBytes(StandardCharsets.UTF_8)), Base64.URL_SAFE | Base64.NO_WRAP);
    }

    private static String tokenOf(StatusBarNotification posted, ReplyAction reply) throws NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        Notification notification = posted.getNotification();
        String[] fields = {posted.getKey(), Long.toString(posted.getPostTime()), title(notification),
                body(notification), reply.input.getResultKey(), String.valueOf(reply.action.title)};
        for (String field : fields) {
            byte[] bytes = field.getBytes(StandardCharsets.UTF_8);
            digest.update((byte) (bytes.length >>> 24));
            digest.update((byte) (bytes.length >>> 16));
            digest.update((byte) (bytes.length >>> 8));
            digest.update((byte) bytes.length);
            digest.update(bytes);
        }
        StringBuilder token = new StringBuilder(64);
        for (byte part : digest.digest()) {
            token.append(Character.forDigit((part >>> 4) & 15, 16)).append(Character.forDigit(part & 15, 16));
        }
        return token.toString();
    }

    private static ReplyAction replyAction(StatusBarNotification posted) {
        Notification.Action[] actions = posted.getNotification().actions;
        if (actions == null) return null;
        ReplyAction legacy = null;
        for (Notification.Action action : actions) {
            PendingIntent target = action.actionIntent;
            RemoteInput[] inputs = action.getRemoteInputs();
            if (target == null || inputs == null || !posted.getPackageName().equals(target.getCreatorPackage()) ||
                    (Build.VERSION.SDK_INT >= 31 && (target.isImmutable() || target.isActivity()))) continue;
            int semantic = action.getSemanticAction();
            if (semantic != Notification.Action.SEMANTIC_ACTION_REPLY && semantic != Notification.Action.SEMANTIC_ACTION_NONE) continue;
            for (RemoteInput input : inputs) {
                if (!input.getAllowFreeFormInput()) continue;
                ReplyAction candidate = new ReplyAction(action, input);
                if (semantic == Notification.Action.SEMANTIC_ACTION_REPLY) return candidate;
                if (legacy == null) legacy = candidate;
                break;
            }
        }
        return legacy;
    }

    static String sendReply(Context context, String key, String token, String text) {
        PhoneNotifications current = listener;
        if (current == null) return "changed";
        try {
            StatusBarNotification[] active = current.getActiveNotifications();
            if (active == null) return "changed";
            for (StatusBarNotification posted : active) {
                if (!key.equals(keyOf(posted)) || !canMirror(posted)) continue;
                ReplyAction selected = replyAction(posted);
                if (selected == null || !token.equals(tokenOf(posted, selected))) return "changed";
                if (Build.VERSION.SDK_INT >= 31 && selected.action.isAuthenticationRequired() &&
                        context.getSystemService(KeyguardManager.class).isDeviceLocked()) return "locked";
                Intent intent = new Intent();
                Bundle results = new Bundle();
                results.putCharSequence(selected.input.getResultKey(), text);
                RemoteInput.addResultsToIntent(new RemoteInput[]{selected.input}, intent, results);
                RemoteInput.setResultsSource(intent, RemoteInput.SOURCE_FREE_FORM_INPUT);
                selected.action.actionIntent.send(context, 0, intent);
                return "sent";
            }
        } catch (PendingIntent.CanceledException ignored) {
            return "changed";
        } catch (NoSuchAlgorithmException | RuntimeException ignored) {
            return "failed";
        }
        return "changed";
    }

    private static final class ReplyAction {
        final Notification.Action action;
        final RemoteInput input;

        ReplyAction(Notification.Action action, RemoteInput input) {
            this.action = action;
            this.input = input;
        }
    }

    private String appName(StatusBarNotification posted) {
        PackageManager pm = getPackageManager();
        try {
            return pm.getApplicationLabel(pm.getApplicationInfo(posted.getPackageName(), 0)).toString();
        } catch (PackageManager.NameNotFoundException ignored) {
            return posted.getPackageName();
        }
    }

    private static String limit(CharSequence value, int max) {
        if (value == null) return "";
        String text = value.toString();
        int length = text.codePointCount(0, text.length());
        return text.substring(0, text.offsetByCodePoints(0, Math.min(length, max)));
    }

    private static final class Pending {
        final String key;
        final JSONObject data;
        final Connection connection;
        final long queuedAt = SystemClock.elapsedRealtime();
        int attempts;

        Pending(String key, JSONObject data, Connection connection) {
            this.key = key;
            this.data = data;
            this.connection = connection;
        }

        int delay() {
            return 1 << Math.min(++attempts, 5);
        }
    }
}
