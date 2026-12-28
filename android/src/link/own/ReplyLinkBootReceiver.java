package link.own;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class ReplyLinkBootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        try {
            ReplySession.resume(context);
        } catch (IllegalStateException | SecurityException ignored) {
            // Some firmware requires opening OwnLink once before background work can start.
        }
    }
}
