package link.own;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import java.io.IOException;
import java.util.concurrent.ThreadLocalRandom;
import org.json.JSONException;
import org.json.JSONObject;

public final class ReplyLinkService extends Service {
    private static final String CHANNEL = "ownlink-reply-link";
    private static final int NOTIFICATION = 20;
    private static final String STOP = "link.own.STOP_REPLY_LINK";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object wake = new Object();
    private final ConnectivityManager.NetworkCallback networkCallback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network network) {
            synchronized (wake) { wake.notifyAll(); }
        }
    };
    private ConnectivityManager networks;
    private Thread worker;
    private volatile boolean running;
    private String displayed;

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            ReplySession.pause(this);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!ReplySession.allowed(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (worker != null) {
            synchronized (wake) { wake.notifyAll(); }
            return START_STICKY;
        }
        manager().createNotificationChannel(new NotificationChannel(CHANNEL, "Background connection",
                NotificationManager.IMPORTANCE_LOW));
        displayed = "Connecting to Fedora…";
        Notification alert = notification(displayed);
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION, alert, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING);
        } else {
            startForeground(NOTIFICATION, alert);
        }
        networks = getSystemService(ConnectivityManager.class);
        if (networks != null) networks.registerDefaultNetworkCallback(networkCallback);
        running = true;
        worker = new Thread(this::poll, "OwnLink background sync");
        worker.start();
        return START_STICKY;
    }

    private NotificationManager manager() {
        return getSystemService(NotificationManager.class);
    }

    private Notification notification(String text) {
        int flags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
        Intent stop = new Intent(this, ReplyLinkService.class).setAction(STOP);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.nav_status)
                .setContentTitle("OwnLink background connection")
                .setContentText(text)
                .setContentIntent(PendingIntent.getActivity(this, NOTIFICATION, open, flags))
                .addAction(new Notification.Action.Builder(null, "Pause sync",
                        PendingIntent.getService(this, NOTIFICATION + 1, stop, flags)).build())
                .setOngoing(true).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE).build();
    }

    private void status(String text) {
        main.post(() -> {
            if (running && !text.equals(displayed)) {
                displayed = text;
                if (manager().areNotificationsEnabled()) manager().notify(NOTIFICATION, notification(text));
            }
        });
    }

    private void poll() {
        int delay = 2;
        while (running) {
            String client = ReplySession.client(this);
            Connection connection = Connection.saved(this);
            if (connection == null || !ReplySession.allowed(this)) {
                main.post(this::stopSelf);
                return;
            }
            try {
                boolean listenerReady = PhoneNotifications.connected();
                if (!listenerReady) PhoneNotifications.ensureConnected(this);
                boolean pollingReplies = listenerReady && !client.isEmpty();
                JSONObject reply;
                if (pollingReplies) {
                    reply = connection.nextReply(client);
                } else {
                    connection.check();
                    reply = null;
                }
                if (!running || !ReplySession.allowed(this) || !client.equals(ReplySession.client(this)) ||
                        !connection.sameAs(Connection.saved(this))) continue;
                status(listenerReady ? "Connected to Fedora" : "Waiting for Android notification access");
                if (reply != null) {
                    String outcome = ReplyLedger.deliver(this, client, reply);
                    try {
                        connection.replyResult(client, reply.optString("id"), outcome);
                    } catch (Connection.HttpError error) {
                        if (error.code != 404) throw error;
                    }
                }
                delay = 2;
                if (!pollingReplies) pause(20);
            } catch (Connection.HttpError error) {
                status(error.code == 404 ? "Update OwnLink on Fedora" :
                        error.code == 401 ? "Check your Fedora pairing" : "Waiting for Fedora");
                pause(delay);
                delay = Math.min(delay * 2, 60);
            } catch (IOException | JSONException error) {
                status("Waiting for Fedora");
                pause(delay);
                delay = Math.min(delay * 2, 60);
            }
        }
    }

    private void pause(int seconds) {
        synchronized (wake) {
            try {
                if (running) wake.wait(seconds * 1000L + ThreadLocalRandom.current().nextInt(800));
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override public void onDestroy() {
        running = false;
        if (networks != null) networks.unregisterNetworkCallback(networkCallback);
        if (worker != null) worker.interrupt();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
