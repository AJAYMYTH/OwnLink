package link.own;

import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.provider.CallLog;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class PhoneData {
    private PhoneData() {}

    static boolean granted(Context context, String permission) {
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    static JSONObject read(Context context, boolean includeContacts, boolean includeHistory) throws JSONException {
        return new JSONObject()
                .put("contacts", includeContacts ? contacts(context) : new JSONArray())
                .put("recent", includeHistory ? recent(context) : new JSONArray());
    }

    private static JSONArray contacts(Context context) throws JSONException {
        JSONArray output = new JSONArray();
        try (Cursor cursor = context.getContentResolver().query(Phone.CONTENT_URI,
                new String[]{Phone.DISPLAY_NAME, Phone.NUMBER}, null, null, Phone.DISPLAY_NAME + " ASC")) {
            while (cursor != null && output.length() < 500 && cursor.moveToNext()) {
                String number = value(cursor, 1);
                if (!number.isEmpty()) {
                    output.put(new JSONObject().put("name", value(cursor, 0)).put("number", number));
                }
            }
        }
        return output;
    }

    private static JSONArray recent(Context context) throws JSONException {
        JSONArray output = new JSONArray();
        Uri uri = CallLog.Calls.CONTENT_URI.buildUpon().appendQueryParameter(CallLog.Calls.LIMIT_PARAM_KEY, "100").build();
        try (Cursor cursor = context.getContentResolver().query(uri,
                new String[]{CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE},
                null, null, CallLog.Calls.DATE + " DESC")) {
            while (cursor != null && output.length() < 100 && cursor.moveToNext()) {
                output.put(new JSONObject().put("name", value(cursor, 0)).put("number", value(cursor, 1))
                        .put("kind", kind(cursor.getInt(2))).put("time", cursor.getLong(3)));
            }
        }
        return output;
    }

    private static String value(Cursor cursor, int column) {
        String value = cursor.getString(column);
        if (value == null) return "";
        int count = Math.min(120, value.codePointCount(0, value.length()));
        return value.substring(0, value.offsetByCodePoints(0, count));
    }

    private static String kind(int type) {
        switch (type) {
            case CallLog.Calls.INCOMING_TYPE: return "Incoming";
            case CallLog.Calls.OUTGOING_TYPE: return "Outgoing";
            case CallLog.Calls.MISSED_TYPE: return "Missed";
            case CallLog.Calls.REJECTED_TYPE: return "Declined";
            case CallLog.Calls.BLOCKED_TYPE: return "Blocked";
            default: return "Call";
        }
    }
}
