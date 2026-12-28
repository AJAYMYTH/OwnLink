package link.own;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.Map;
import org.json.JSONObject;

final class ReplyLedger {
    private ReplyLedger() {}

    // Claim before invoking the app. A process killed between claim and completion
    // reports an uncertain result on retry instead of sending the message twice.
    static synchronized String deliver(Context context, String client, JSONObject reply) {
        String id = reply.optString("id");
        String key = reply.optString("noticeKey");
        String token = reply.optString("token");
        String text = reply.optString("text");
        if (!id.matches("[0-9a-f]{32}") || key.isEmpty() || !token.matches("[0-9a-f]{64}") ||
                text.trim().isEmpty() || text.length() > 4096) return "failed";
        SharedPreferences ledger = context.getSharedPreferences("reply-outcomes", Context.MODE_PRIVATE);
        String prior = ledger.getString(id, "");
        if (!prior.isEmpty()) return prior.substring(prior.indexOf(':') + 1);
        if (!client.equals(ReplySession.client(context)) || !ReplySession.allowed(context)) return "disabled";
        long now = System.currentTimeMillis();
        SharedPreferences.Editor update = ledger.edit();
        for (Map.Entry<String, ?> record : ledger.getAll().entrySet()) {
            if (record.getValue() instanceof String) {
                String stored = (String) record.getValue();
                int divider = stored.indexOf(':');
                if (divider > 0) {
                    try {
                        if (now - Long.parseLong(stored.substring(0, divider)) > 24 * 60 * 60 * 1000L) {
                            update.remove(record.getKey());
                        }
                    } catch (NumberFormatException ignored) {
                        update.remove(record.getKey());
                    }
                }
            }
        }
        if (!update.putString(id, now + ":uncertain").commit()) return "failed";
        String outcome = PhoneNotifications.sendReply(context, key, token, text);
        ledger.edit().putString(id, now + ":" + outcome).commit();
        return outcome;
    }
}
