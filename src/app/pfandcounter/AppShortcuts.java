package app.pfandcounter;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.Icon;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * The launcher icon's long-press menu: "Scan", "Check a code only", "Add crate".
 *
 * Set at runtime, not in a shortcuts XML: a static shortcut names its target package literally,
 * and the application id differs between builds (app-id.local). Here the intent names the class
 * of this very installation. Dynamic shortcuts also keep the running task (static ones clear it).
 * They exist from the first start on, which comes first anyway (the notice about mistakes).
 *
 * MainActivity is exported, so any app can send these actions: each may only open something or
 * switch "check only" on or off; none counts, saves or changes data.
 */
final class AppShortcuts {
    static final String SCAN = "app.pfandcounter.action.SCAN";
    static final String CHECK = "app.pfandcounter.action.CHECK";
    static final String CRATE = "app.pfandcounter.action.CRATE";

    private AppShortcuts() {
    }

    /**
     * The shortcut an intent asks for, or null. An intent the system hands over again from the
     * recent apps (the screen was closed, the card tapped) is not asked for a second time.
     */
    static String request(String action, int flags) {
        if ((flags & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return null;
        return SCAN.equals(action) || CHECK.equals(action) || CRATE.equals(action) ? action : null;
    }

    /** Whether "check only" is on after the shortcut: "Scan" and "Add crate" mean counting again. */
    static boolean checkAfter(String asked, boolean now) {
        return asked == null ? now : CHECK.equals(asked);
    }

    /**
     * Sets or refreshes the three; labels follow the app's language. Any thread, one after the other:
     * a screen that a rebuild has replaced meanwhile leaves them to the new one.
     */
    @android.annotation.SuppressLint("ReportShortcutUsage") // nothing is ranked by use
    static synchronized void publish(android.app.Activity ctx) {
        if (ctx.isDestroyed()) return;
        try {
            ShortcutManager manager = ctx.getSystemService(ShortcutManager.class);
            if (manager == null) return;
            List<ShortcutInfo> all = new ArrayList<ShortcutInfo>();
            all.add(one(ctx, "scan", SCAN, ctx.getString(R.string.h_scan_t), ctx.getString(R.string.tile_label),
                    R.mipmap.shortcut_scan, 0));
            all.add(one(ctx, "check", CHECK, ctx.getString(R.string.check_open), ctx.getString(R.string.check_open),
                    R.mipmap.shortcut_check, 1));
            all.add(one(ctx, "crate", CRATE, ctx.getString(R.string.shortcut_crate),
                    ctx.getString(R.string.shortcut_crate), R.mipmap.shortcut_crate, 2));
            manager.setDynamicShortcuts(all);
            manager.updateShortcuts(all);   // the pinned ones too, for a new language
        } catch (RuntimeException e) { // a locked user profile or a launcher without shortcuts
            Log.w(Store.TAG, Store.failure("cannot set the app shortcuts", e));
        }
    }

    private static ShortcutInfo one(Context ctx, String id, String action, String shortLabel, String longLabel,
                                    int icon, int rank) {
        return new ShortcutInfo.Builder(ctx, id)
                .setShortLabel(shortLabel)
                .setLongLabel(longLabel)
                .setIcon(Icon.createWithResource(ctx, icon))
                .setRank(rank)
                .setIntent(new Intent(action).setClass(ctx, MainActivity.class))
                .build();
    }
}
