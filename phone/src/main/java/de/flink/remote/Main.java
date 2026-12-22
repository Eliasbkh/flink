package de.flink.remote;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.view.HapticFeedbackConstants;
import android.widget.Toast;
import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions;
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning;
import de.flink.update.Updater;
import org.json.JSONObject;
import android.content.SharedPreferences;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Bundle;
import android.webkit.*;
import android.widget.FrameLayout;

/** Shell around the remote page served by the TV; finds the TV on the local network. */
public class Main extends Activity {
    private static final String SEARCH = "file:///android_asset/connect.html";
    private WebView web;
    private SharedPreferences prefs;
    private NsdManager nsd;
    private NsdManager.DiscoveryListener discovery;
    private boolean connected, scanWanted;
    private final java.util.Set<String> asked = new java.util.HashSet<>();
    private static final String SCAN = "de.flink.remote.SCAN";

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences("remote", MODE_PRIVATE);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.setBackgroundColor(0);
        web.setWebChromeClient(new WebChromeClient()); // needed for confirm()
        web.addJavascriptInterface(new Bridge(), "Native");
        web.setWebViewClient(new WebViewClient() {
            private boolean failed;

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return !local(r.getUrl().toString()); // the bridge is only for the TV's page
            }

            @Override
            public void onPageStarted(WebView v, String url, android.graphics.Bitmap icon) {
                failed = false;
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (!r.isForMainFrame()) return;
                failed = true;
                connected = false;
                v.loadUrl(SEARCH);
                discover();
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                if (failed || !url.startsWith("http://")) return;
                connected = true;
                prefs.edit().putString("tv", url).apply();
                stopDiscovery();
                if (scanWanted) {
                    scanWanted = false;
                    scan();
                }
            }
        });
        // Android 15 draws behind the system bars unless the insets are applied
        FrameLayout frame = new FrameLayout(this);
        frame.setFitsSystemWindows(true);
        frame.setBackgroundColor(getColor(R.color.bg));
        frame.addView(web);
        setContentView(frame);
        nsd = (NsdManager) getSystemService(NSD_SERVICE);
        scanWanted = SCAN.equals(getIntent().getAction());
        web.loadUrl(prefs.getString("tv", SEARCH));
        discover();
        if (saved == null) Updater.check(this, "Flink-Remote.apk", false);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (!SCAN.equals(intent.getAction())) return;
        if (connected) scan();
        else scanWanted = true;
    }

    private static boolean local(String url) {
        return url.startsWith("file:///android_asset/")
                || url.matches("http://(10\\.|192\\.168\\.|172\\.(1[6-9]|2\\d|3[01])\\.|localhost)[\\d.]*(:\\d+)?/.*");
    }

    /** Google's code scanner: full-screen camera UI, needs no camera permission. */
    private void scan() {
        GmsBarcodeScanning.getClient(this, new GmsBarcodeScannerOptions.Builder()
                        .setBarcodeFormats(Barcode.FORMAT_QR_CODE).enableAutoZoom().build())
                .startScan()
                .addOnSuccessListener(code -> {
                    String value = code.getRawValue();
                    if (value == null || value.length() > 4000) return;
                    web.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    web.evaluateJavascript("window.onScan&&onScan(" + JSONObject.quote(value) + ")", null);
                })
                .addOnFailureListener(e -> Toast.makeText(this,
                        "Scanner wird noch von Google Play geladen. Gleich nochmal tippen.", Toast.LENGTH_LONG).show());
    }

    /** Called by the remote page. */
    private final class Bridge {
        @JavascriptInterface
        public void scan() { runOnUiThread(Main.this::scan); }

        @JavascriptInterface
        public String version() { return Updater.version(Main.this); }

        @JavascriptInterface
        public void update() { runOnUiThread(() -> Updater.check(Main.this, "Flink-Remote.apk", true)); }
    }

    private void discover() {
        if (discovery != null) return;
        discovery = new NsdManager.DiscoveryListener() {
            public void onStartDiscoveryFailed(String type, int code) { discovery = null; }
            public void onStopDiscoveryFailed(String type, int code) { }
            public void onDiscoveryStarted(String type) { }
            public void onDiscoveryStopped(String type) { }
            public void onServiceLost(NsdServiceInfo info) { }

            public void onServiceFound(NsdServiceInfo found) {
                nsd.resolveService(found, new NsdManager.ResolveListener() {
                    public void onResolveFailed(NsdServiceInfo info, int code) { }

                    public void onServiceResolved(NsdServiceInfo info) {
                        String url = "http://" + info.getHost().getHostAddress() + ":" + info.getPort() + "/";
                        runOnUiThread(() -> found(url));
                    }
                });
            }
        };
        nsd.discoverServices("_flink._tcp.", NsdManager.PROTOCOL_DNS_SD, discovery);
    }

    /** A known TV is never replaced silently: anything on the network can announce itself. */
    private void found(String url) {
        if (connected || isFinishing() || !local(url)) return;
        String saved = prefs.getString("tv", null);
        if (saved == null || saved.equals(url)) {
            web.loadUrl(url);
            return;
        }
        if (asked.add(url))
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Anderer Fernseher gefunden")
                    .setMessage("Mit " + android.net.Uri.parse(url).getHost() + " verbinden?")
                    .setPositiveButton("Verbinden", (d, w) -> web.loadUrl(url))
                    .setNegativeButton("Nein", null)
                    .show();
    }

    private void stopDiscovery() {
        if (discovery != null) nsd.stopServiceDiscovery(discovery);
        discovery = null;
    }

    @Override
    protected void onDestroy() {
        stopDiscovery();
        web.destroy();
        super.onDestroy();
    }
}
