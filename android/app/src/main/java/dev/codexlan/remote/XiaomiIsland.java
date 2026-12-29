package dev.codexlan.remote;

import android.app.Notification;
import android.content.Context;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;

import org.json.JSONException;
import static dev.codexlan.remote.XiaomiFocusPayload.PIC;

/** HyperOS client templates. See https://dev.mi.com/xiaomihyperos/documentation/detail?pId=2131 */
final class XiaomiIsland {
    private XiaomiIsland() {}

    static int protocol(Context context) {
        try {
            return Settings.System.getInt(context.getContentResolver(), "notification_focus_protocol", 0);
        } catch (RuntimeException unavailable) {
            return 0;
        }
    }

    // Worker thread only. The provider checks this package's focus permission.
    // Xiaomi separately controls eligibility for the app and its business scenario.
    static boolean allowed(Context context) {
        if (protocol(context) < 3) return false;
        try {
            Bundle query = new Bundle();
            query.putString("package", context.getPackageName());
            Bundle result = context.getContentResolver().call(
                Uri.parse("content://miui.statusbar.notification.public"), "canShowFocus", null, query);
            return result != null && result.getBoolean("canShowFocus", false);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    // The caller checks allowed() off the UI thread and uses the same native
    // notification id for notify/cancel. Local templates need no MiPush order id.
    static void attach(Context context, Notification.Builder builder, String title,
                       String detail, String brief, boolean attention, boolean update) {
        try {
            Bundle pics = new Bundle();
            pics.putParcelable(PIC, Icon.createWithResource(context, R.drawable.live_bot));
            Bundle extras = new Bundle();
            extras.putBundle("miui.focus.pics", pics);
            extras.putString("miui.focus.param", XiaomiFocusPayload.payload(title, detail, brief, attention, update).toString());
            builder.addExtras(extras);
        } catch (JSONException | RuntimeException unavailable) {
            // Leave the original Android notification and its content intent intact.
        }
    }
}
