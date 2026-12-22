package de.flink.update;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.*;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.Toast;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Updates the app from the latest GitHub release. Android itself rejects an APK
 * that is not signed with the same key as the installed app.
 */
public final class Updater {
    private static final String BASE = "https://github.com/Eliasbkh/flink/releases/latest/download/";
    private static final String STATUS = ".UPDATE_STATUS";
    private static boolean busy, registered;

    private Updater() { }

    public static String version(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; }
        catch (Exception e) { return "?"; }
    }

    /** version.txt is "<versionCode> <versionName>"; returns the name if it is newer, else null. */
    static String newer(String text, long installed) {
        String[] p = text.trim().split("\\s+");
        if (p.length != 2 || !p[0].matches("\\d{1,9}") || !p[1].matches("[\\w.-]{1,20}")) return null;
        return Long.parseLong(p[0]) > installed ? p[1] : null;
    }

    /** manual: also report "up to date" and errors; the automatic check stays silent. */
    public static void check(Activity a, String apk, boolean manual) {
        if (busy) return;
        busy = true;
        new Thread(() -> {
            String found = null, error = null;
            try (InputStream in = open(BASE + "version.txt")) {
                byte[] b = new byte[64];
                int n = 0;
                for (int r; n < b.length && (r = in.read(b, n, b.length - n)) > 0; ) n += r;
                @SuppressWarnings("deprecation")
                long installed = a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionCode;
                found = newer(new String(b, 0, n, "UTF-8"), installed);
            } catch (Exception e) {
                error = "Update-Suche nicht möglich. Bist du online?";
            }
            String name = found, problem = error;
            a.runOnUiThread(() -> {
                busy = false;
                if (a.isFinishing() || a.isDestroyed()) return;
                if (name != null) offer(a, apk, name);
                else if (manual) toast(a, problem != null ? problem : "Du hast die neueste Version (" + version(a) + ")");
            });
        }).start();
    }

    private static void offer(Activity a, String apk, String name) {
        new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Update verfügbar")
                .setMessage("Version " + name + " ist da (installiert: " + version(a) + ").")
                .setPositiveButton("Installieren", (d, w) -> install(a, apk))
                .setNegativeButton("Später", null)
                .show();
    }

    private static void install(Activity a, String apk) {
        if (Build.VERSION.SDK_INT >= 26 && !a.getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("Einmal erlauben")
                    .setMessage("Erlaube dieser App, Updates zu installieren, und suche danach erneut. "
                            + "Am Fire TV: Einstellungen → Mein Fire TV → Entwickleroptionen → Unbekannte Apps installieren.")
                    .setPositiveButton("Öffnen", (d, w) -> {
                        try {
                            a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + a.getPackageName())));
                        } catch (ActivityNotFoundException e) {
                            toast(a, "Bitte in den Einstellungen erlauben");
                        }
                    })
                    .setNegativeButton("Später", null)
                    .show();
            return;
        }
        listen(a.getApplicationContext());
        busy = true;
        toast(a, "Update wird geladen …");
        Context app = a.getApplicationContext();
        new Thread(() -> {
            PackageInstaller installer = app.getPackageManager().getPackageInstaller();
            try {
                PackageInstaller.SessionParams params =
                        new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                params.setAppPackageName(app.getPackageName());
                if (Build.VERSION.SDK_INT >= 31)
                    params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
                int id = installer.createSession(params);
                try (PackageInstaller.Session session = installer.openSession(id)) {
                    try (InputStream in = open(BASE + apk); OutputStream out = session.openWrite("app", 0, -1)) {
                        byte[] b = new byte[65536];
                        for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
                        session.fsync(out);
                    }
                    int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                    Intent status = new Intent(app.getPackageName() + STATUS).setPackage(app.getPackageName());
                    session.commit(PendingIntent.getBroadcast(app, id, status, flags).getIntentSender());
                } catch (IOException e) {
                    installer.abandonSession(id);
                    throw e;
                }
            } catch (Exception e) {
                a.runOnUiThread(() -> toast(app, "Update fehlgeschlagen. Versuch es nochmal."));
            }
            busy = false;
        }).start();
    }

    private static void listen(Context app) {
        if (registered) return;
        registered = true;
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            @SuppressWarnings("deprecation")
            public void onReceive(Context c, Intent i) {
                int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                    if (confirm != null) c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } else if (status != PackageInstaller.STATUS_SUCCESS && status != PackageInstaller.STATUS_FAILURE_ABORTED) {
                    toast(c, "Installation fehlgeschlagen");
                }
            }
        };
        IntentFilter filter = new IntentFilter(app.getPackageName() + STATUS);
        // Only this app (and the installer acting with our PendingIntent) may reach the receiver:
        // it starts the intent it is handed, so a foreign broadcast must never get in.
        String permission = app.getPackageName() + ".UPDATE_STATUS_ONLY";
        if (Build.VERSION.SDK_INT >= 33)
            app.registerReceiver(receiver, filter, permission, null, Context.RECEIVER_NOT_EXPORTED);
        else app.registerReceiver(receiver, filter, permission, null);
    }

    private static InputStream open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(20000);
        c.setUseCaches(false);
        if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
        return c.getInputStream();
    }

    private static void toast(Context c, String text) {
        Toast.makeText(c, text, Toast.LENGTH_LONG).show();
    }
}
