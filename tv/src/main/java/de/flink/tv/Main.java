package de.flink.tv;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.*;
import android.media.AudioManager;
import android.net.Uri;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.*;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.*;
import android.widget.*;
import de.flink.update.Updater;
import org.json.*;
import java.io.*;
import java.net.*;
import android.webkit.CookieManager;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

public class Main extends Activity implements Server.Api {
    private static final int PORT = 8723, MAX_LIVE = 4;
    private static final String HOME = "file:///android_asset/home.html";
    private static final Set<String> ADS = new HashSet<>(Arrays.asList(
            "doubleclick.net", "googlesyndication.com", "googleadservices.com", "google-analytics.com",
            "googletagmanager.com", "googletagservices.com", "adservice.google.com", "amazon-adsystem.com",
            "adnxs.com", "adsrvr.org", "criteo.com", "criteo.net", "taboola.com", "outbrain.com",
            "pubmatic.com", "rubiconproject.com", "openx.net", "scorecardresearch.com", "quantserve.com",
            "hotjar.com", "adform.net", "smartadserver.com", "yieldlab.net", "ioam.de", "popads.net",
            "popcash.net", "propellerads.com", "moatads.com", "2mdn.net", "connect.facebook.net"));

    private static final class Tab {
        int id;
        WebView web; // null while discarded to save memory
        String url = HOME, title = "Start";
        long used, crashed;
    }

    private final List<Tab> tabs = new ArrayList<>();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Tab tab;
    private int nextId = 1;
    private SharedPreferences prefs;
    private FrameLayout root, pages, fullscreen;
    private LinearLayout bar;
    private EditText address;
    private ProgressBar progress;
    private Cursor cursor;
    private WebChromeClient.CustomViewCallback fullscreenDone;
    private Server server;
    private NsdManager.RegistrationListener nsd;
    private JSONArray bookmarks, history;
    private boolean desktop, started;
    private volatile boolean adblock;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("flink", MODE_PRIVATE);
        desktop = prefs.getBoolean("desktop", true);
        adblock = prefs.getBoolean("adblock", true);
        bookmarks = array("bookmarks");
        history = array("history");
        buildViews();

        String token = prefs.getString("token", null);
        if (token == null) {
            byte[] random = new byte[16];
            new SecureRandom().nextBytes(random);
            StringBuilder hex = new StringBuilder();
            for (byte b : random) hex.append(String.format("%02x", b));
            token = hex.toString();
            prefs.edit().putString("token", token).apply();
        }
        try {
            server = new Server(PORT, token, this);
            announce();
        } catch (IOException e) {
            toast("Fernbedienung nicht verfügbar: Port " + PORT + " ist belegt");
        }

        JSONArray open = array("tabs");
        for (int i = 0; i < open.length(); i++) {
            JSONObject o = open.optJSONObject(i);
            Tab t = new Tab();
            t.id = nextId++;
            t.url = o.optString("u", HOME);
            t.title = o.optString("t", "Tab");
            tabs.add(t);
        }
        if (tabs.isEmpty()) newTab(HOME);
        else select(tabs.get(Math.max(0, Math.min(prefs.getInt("active", 0), tabs.size() - 1))));
        if (saved == null) {
            onNewIntent(getIntent());
            Updater.check(this, "Flink-TV.apk", false);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        Uri u = intent == null ? null : intent.getData();
        if (u != null && isWeb(u.toString())) newTab(u.toString());
    }

    private void buildViews() {
        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF0B0D10);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        bar = new LinearLayout(this);
        bar.setPadding(dp(8), dp(6), dp(8), dp(6));
        bar.setBackgroundColor(0xFF15181D);
        barButton("‹", "back");
        barButton("›", "forward");
        barButton("↻", "reload");
        barButton("⌂", "home");
        address = new EditText(this);
        address.setBackground(focusable(0xFF0B0D10));
        address.setPadding(dp(16), dp(8), dp(16), dp(8));
        address.setTextColor(0xFFF2F4F7);
        address.setHintTextColor(0xFF9AA3AF);
        address.setSingleLine();
        address.setHint("Suchen oder Adresse eingeben");
        address.setTextSize(16);
        address.setSelectAllOnFocus(true);
        address.setImeOptions(EditorInfo.IME_ACTION_GO);
        address.setInputType(android.text.InputType.TYPE_TEXT_VARIATION_URI | android.text.InputType.TYPE_CLASS_TEXT);
        address.setOnEditorActionListener((v, action, e) -> {
            command("go", v.getText().toString());
            showBar(false);
            return true;
        });
        bar.addView(address, new LinearLayout.LayoutParams(0, -2, 1));
        barButton("★", "bookmark");
        barButton("+", "newtab");
        bar.setVisibility(View.GONE);
        column.addView(bar);
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(0xFF0070D1));
        column.addView(progress, new LinearLayout.LayoutParams(-1, dp(3)));
        pages = new FrameLayout(this);
        column.addView(pages, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(column);
        fullscreen = new FrameLayout(this);
        fullscreen.setVisibility(View.GONE);
        root.addView(fullscreen);
        cursor = new Cursor(this);
        root.addView(cursor, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);
    }

    private void barButton(String label, String command) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(20);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setBackground(focusable(0x00000000));
        b.setTextColor(0xFFF2F4F7);
        b.setOnClickListener(v -> {
            showBar(false);
            command(command, "");
        });
        bar.addView(b, new LinearLayout.LayoutParams(dp(48), -2));
    }

    /** Flat rounded background with a clear ring for the TV remote's focus. */
    private android.graphics.drawable.Drawable focusable(int color) {
        android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
        for (boolean focused : new boolean[]{true, false}) {
            android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
            d.setColor(color);
            d.setCornerRadius(dp(10));
            if (focused) d.setStroke(dp(2), 0xFF0070D1);
            states.addState(focused ? new int[]{android.R.attr.state_focused} : new int[0], d);
        }
        return states;
    }

    private void showBar(boolean show) {
        bar.setVisibility(show ? View.VISIBLE : View.GONE);
        InputMethodManager keyboard = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (show) {
            address.setText(tab.url.startsWith("file:") ? "" : tab.url);
            address.requestFocus();
        } else {
            keyboard.hideSoftInputFromWindow(root.getWindowToken(), 0);
            address.clearFocus();
            if (tab.web != null) tab.web.requestFocus();
        }
    }

    // ---------- tabs ----------

    @SuppressLint("SetJavaScriptEnabled")
    private WebView createWeb(Tab t) {
        WebView w = new WebView(this);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportMultipleWindows(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        agent(w);
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true);
        w.setBackgroundColor(Color.WHITE);
        w.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                return !isWeb(url); // no intent:, market: or file: jumps out of a page
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                if (!adblock || r.isForMainFrame()) return null;
                for (String h = r.getUrl().getHost(); h != null && h.contains("."); h = h.substring(h.indexOf('.') + 1))
                    if (ADS.contains(h)) return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
                return null;
            }

            @Override
            public void doUpdateVisitedHistory(WebView v, String url, boolean reload) {
                if (!url.startsWith("about:")) t.url = url.startsWith(HOME) ? HOME : url;
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                if (isWeb(url)) remember(url, v.getTitle());
                fillHome(t);
                persist();
            }

            @Override
            public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail detail) {
                // Low memory on the stick kills the renderer: rebuild instead of crashing
                if (t == tab) leaveFullscreen();
                pages.removeView(v);
                v.destroy();
                t.web = null;
                long now = SystemClock.uptimeMillis();
                if (now - t.crashed < 30_000) t.url = HOME; // a page that keeps killing the renderer
                t.crashed = now;
                // in the background it stays discarded until onStart, so nothing autoplays
                if (t == tab) ui.post(() -> { if (started && t == tab && t.web == null && !isDestroyed()) select(t); });
                return true;
            }
        });
        w.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onReceivedTitle(WebView v, String title) {
                t.title = title;
            }

            @Override
            public void onProgressChanged(WebView v, int p) {
                if (t == tab) showProgress(p);
            }

            @Override
            public boolean onCreateWindow(WebView v, boolean dialog, boolean userGesture, Message result) {
                if (!userGesture) return false; // popup blocker
                Tab child = newTab(null);
                ((WebView.WebViewTransport) result.obj).setWebView(child.web);
                result.sendToTarget();
                return true;
            }

            @Override
            public void onCloseWindow(WebView v) {
                ui.post(() -> close(t));
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback done) {
                fullscreenDone = done;
                fullscreen.addView(view);
                fullscreen.setVisibility(View.VISIBLE);
                cursor.hide();
            }

            @Override
            public void onHideCustomView() {
                fullscreen.removeAllViews();
                fullscreen.setVisibility(View.GONE);
                fullscreenDone = null;
            }

            @Override
            public void onPermissionRequest(PermissionRequest r) {
                // DRM video only; camera, microphone etc. stay blocked
                for (String p : r.getResources())
                    if (p.equals(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID)) {
                        r.grant(new String[]{p});
                        return;
                    }
                r.deny();
            }
        });
        w.setDownloadListener((url, ua, disposition, mime, size) -> {
            if (!isWeb(url)) return;
            String name = URLUtil.guessFileName(url, disposition, mime);
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url))
                    .setMimeType(mime)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, name);
            r.addRequestHeader("User-Agent", ua);
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null) r.addRequestHeader("Cookie", cookie);
            ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(r);
            toast("Download: " + name);
        });
        return w;
    }

    private void agent(WebView w) {
        String mobile = WebSettings.getDefaultUserAgent(this);
        String version = mobile.replaceAll(".*Chrome/([\\d.]+).*", "$1");
        w.getSettings().setUserAgentString(desktop
                ? "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/" + version + " Safari/537.36"
                : mobile.replace("; wv", ""));
    }

    /** url == null creates an empty tab for a popup, which the page fills itself. */
    private Tab newTab(String url) {
        Tab t = new Tab();
        t.id = nextId++;
        t.url = url == null ? "about:blank" : url;
        t.web = createWeb(t);
        tabs.add(t);
        show(t);
        if (url != null) load(t, url);
        return t;
    }

    private void select(Tab t) {
        boolean restore = t.web == null;
        if (restore) t.web = createWeb(t);
        show(t);
        if (restore) load(t, t.url);
    }

    private void leaveFullscreen() {
        WebChromeClient.CustomViewCallback done = fullscreenDone;
        fullscreenDone = null;
        fullscreen.removeAllViews();
        fullscreen.setVisibility(View.GONE);
        if (done != null) done.onCustomViewHidden();
    }

    private void show(Tab t) {
        leaveFullscreen();
        if (tab != null && tab != t && tab.web != null) tab.web.onPause();
        tab = t;
        t.used = SystemClock.uptimeMillis();
        pages.removeAllViews();
        pages.addView(t.web);
        t.web.onResume();
        t.web.requestFocus();
        showProgress(t.web.getProgress() == 0 ? 100 : t.web.getProgress());
        trim(MAX_LIVE);
    }

    private void trim(int keep) {
        while (true) {
            Tab oldest = null;
            int live = 0;
            for (Tab t : tabs) {
                if (t.web == null) continue;
                live++;
                if (t != tab && (oldest == null || t.used < oldest.used)) oldest = t;
            }
            if (live <= keep || oldest == null) return;
            oldest.web.destroy();
            oldest.web = null;
        }
    }

    private void load(Tab t, String url) {
        t.web.loadUrl(url);
    }

    /** Hands the current pairing code and bookmarks to the start page. */
    private void fillHome(Tab t) {
        if (t == null || t.web == null || !t.url.equals(HOME)) return;
        try {
            JSONObject o = new JSONObject().put("address", address()).put("code", server == null ? "" : server.code())
                    .put("bookmarks", bookmarks).put("version", Updater.version(this));
            t.web.evaluateJavascript("window.show&&show(" + o + ")", null);
        } catch (JSONException e) { throw new AssertionError(e); }
    }

    private void close(Tab t) {
        int i = tabs.indexOf(t);
        if (i < 0) return;
        tabs.remove(i);
        if (t == tab) leaveFullscreen();
        if (t.web != null) {
            pages.removeView(t.web);
            t.web.destroy();
        }
        if (tabs.isEmpty()) newTab(HOME);
        else if (t == tab) select(tabs.get(Math.min(i, tabs.size() - 1)));
        persist();
    }

    private void showProgress(int p) {
        progress.setProgress(p);
        progress.setVisibility(p < 100 ? View.VISIBLE : View.GONE);
    }

    // ---------- storage ----------

    private JSONArray array(String key) {
        try { return new JSONArray(prefs.getString(key, "[]")); }
        catch (JSONException e) { return new JSONArray(); }
    }

    private static JSONObject entry(String title, String url) {
        try { return new JSONObject().put("t", title).put("u", url); }
        catch (JSONException e) { throw new AssertionError(e); }
    }

    private static JSONArray without(JSONArray list, String url) {
        JSONArray out = new JSONArray();
        for (int i = 0; i < list.length(); i++)
            if (!list.optJSONObject(i).optString("u").equals(url)) out.put(list.optJSONObject(i));
        return out;
    }

    private void remember(String url, String title) {
        JSONArray next = new JSONArray().put(entry(title, url));
        JSONArray rest = without(history, url);
        for (int i = 0; i < rest.length() && i < 99; i++) next.put(rest.opt(i));
        history = next;
    }

    private void persist() {
        JSONArray open = new JSONArray();
        for (Tab t : tabs) open.put(entry(t.title, t.url.equals("about:blank") ? HOME : t.url));
        prefs.edit().putString("tabs", open.toString()).putInt("active", tabs.indexOf(tab))
                .putString("history", history.toString()).putString("bookmarks", bookmarks.toString())
                .putBoolean("desktop", desktop).putBoolean("adblock", adblock).apply();
    }

    // ---------- phone remote (called from server threads) ----------

    @Override
    public byte[] page() throws IOException {
        try (InputStream in = getAssets().open("remote.html")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
            return out.toByteArray();
        }
    }

    @Override
    public String state() throws Exception {
        FutureTask<String> task = new FutureTask<>(() -> {
            JSONArray list = new JSONArray();
            for (Tab t : tabs)
                list.put(entry(t.title, t.url).put("id", t.id).put("active", t == tab));
            boolean marked = without(bookmarks, tab.url).length() != bookmarks.length();
            return new JSONObject().put("tabs", list).put("bookmarks", bookmarks).put("history", history)
                    .put("back", fullscreenDone != null || tab.web != null && tab.web.canGoBack())
                    .put("forward", tab.web != null && tab.web.canGoForward())
                    .put("loading", progress.getVisibility() == View.VISIBLE).put("marked", marked)
                    .put("desktop", desktop).put("adblock", adblock).put("version", Updater.version(this)).put("visible", started).toString();
        });
        ui.post(task);
        return task.get(3, TimeUnit.SECONDS);
    }

    @Override
    public void codeChanged(String code) {
        ui.post(() -> {
            fillHome(tab);
        });
    }

    @Override
    public void command(String name, String arg) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            ui.post(() -> command(name, arg));
            return;
        }
        if (isDestroyed()) return;
        // Phone in use while another screen is up: come back to the front. Android only allows
        // this from the background with the "display over other apps" right.
        if (!started && !name.equals("volume"))
            startActivity(new Intent(this, Main.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        if (tab.web == null) select(tab);
        WebView w = tab.web;
        switch (name) {
            case "go": if (!arg.trim().isEmpty()) load(tab, Server.toUrl(arg)); break;
            case "back": back(); break;
            case "forward": w.goForward(); break;
            case "reload": w.reload(); break;
            case "stop": w.stopLoading(); showProgress(100); break;
            case "home": load(tab, HOME); break;
            case "newtab": newTab(arg.isEmpty() ? HOME : Server.toUrl(arg)); if (arg.isEmpty()) showBar(false); break;
            case "close":
            case "select":
                for (Tab t : new ArrayList<>(tabs))
                    if (String.valueOf(t.id).equals(arg)) {
                        if (name.equals("close")) close(t); else select(t);
                    }
                break;
            case "move": {
                float[] d = pair(arg);
                cursor.move(d[0], d[1]);
                break;
            }
            case "scroll": {
                float[] d = pair(arg);
                cursor.scroll(d[0], d[1]);
                break;
            }
            case "click": cursor.click(); break;
            case "text":
                w.evaluateJavascript("document.execCommand('insertText',false," + JSONObject.quote(arg) + ")", null);
                break;
            case "key": {
                int code = arg.equals("enter") ? KeyEvent.KEYCODE_ENTER : arg.equals("tab") ? KeyEvent.KEYCODE_TAB : KeyEvent.KEYCODE_DEL;
                w.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
                w.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
                break;
            }
            case "zoom": if (arg.equals("in")) w.zoomIn(); else w.zoomOut(); break;
            case "find": if (arg.isEmpty()) w.clearMatches(); else w.findAllAsync(arg); break;
            case "findnext": w.findNext(true); break;
            case "media": media(arg); break;
            case "volume":
                ((AudioManager) getSystemService(AUDIO_SERVICE)).adjustStreamVolume(AudioManager.STREAM_MUSIC,
                        arg.equals("up") ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
                break;
            case "desktop":
                desktop = !desktop;
                for (Tab t : tabs) if (t.web != null) agent(t.web);
                w.reload();
                break;
            case "adblock": adblock = !adblock; w.reload(); break;
            case "bookmark":
                if (tab.url.equals(HOME)) break;
                JSONArray rest = without(bookmarks, tab.url);
                if (rest.length() == bookmarks.length()) {
                    rest.put(entry(tab.title, tab.url));
                    toast("Lesezeichen gespeichert");
                } else toast("Lesezeichen entfernt");
                bookmarks = rest;
                break;
            case "unbookmark": bookmarks = without(bookmarks, arg); break;
            case "update": Updater.check(this, "Flink-TV.apk", true); break;
            case "clearhistory": history = new JSONArray(); break;
            default: return;
        }
        if (!name.equals("move") && !name.equals("scroll")) persist();
    }

    private static float[] pair(String s) {
        try {
            String[] p = s.split(",");
            return new float[]{Float.parseFloat(p[0]), Float.parseFloat(p[1])};
        } catch (RuntimeException e) {
            return new float[]{0, 0};
        }
    }

    private void media(String action) {
        // shortcut: reaches videos in the top document and same-origin frames only
        String change = action.equals("toggle") ? "v.paused?v.play():v.pause()"
                : "v.currentTime+=" + (action.equals("forward") ? 10 : -10);
        if (tab.web == null) return;
        tab.web.evaluateJavascript("(()=>{const all=d=>[...d.querySelectorAll('video,audio'),"
                + "...[...d.querySelectorAll('iframe')].flatMap(f=>f.contentDocument?all(f.contentDocument):[])];"
                + "const l=all(document),v=l.find(e=>!e.paused)||l[0];if(v){" + change + "}})()", null);
    }

    private void back() {
        if (fullscreenDone != null) leaveFullscreen();
        else if (bar.getVisibility() == View.VISIBLE) showBar(false);
        else if (tab.web != null && tab.web.canGoBack()) tab.web.goBack();
        else if (tabs.size() > 1) close(tab);
        else if (!tab.url.equals(HOME)) load(tab, HOME);
        else moveTaskToBack(true);
    }

    // ---------- TV remote ----------

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int key = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (key == KeyEvent.KEYCODE_BACK) {
            if (!down) back();
            return true;
        }
        if (key == KeyEvent.KEYCODE_MENU) {
            if (!down) showBar(bar.getVisibility() != View.VISIBLE);
            return true;
        }
        if (key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || key == KeyEvent.KEYCODE_MEDIA_REWIND
                || key == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
            if (down) media(key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ? "toggle"
                    : key == KeyEvent.KEYCODE_MEDIA_REWIND ? "back" : "forward");
            return true;
        }
        if (bar.getVisibility() == View.VISIBLE) return super.dispatchKeyEvent(e);
        float step = dp(12) + dp(4) * Math.min(e.getRepeatCount(), 12);
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_LEFT: if (down) cursor.move(-step, 0); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: if (down) cursor.move(step, 0); return true;
            case KeyEvent.KEYCODE_DPAD_UP: if (down) cursor.move(0, -step); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: if (down) cursor.move(0, step); return true;
            case KeyEvent.KEYCODE_DPAD_CENTER: if (!down) cursor.click(); return true;
            default: return super.dispatchKeyEvent(e);
        }
    }

    /** Mouse pointer drawn on top of everything; it never takes touches itself. */
    private final class Cursor extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path arrow = new Path();
        private float x = -1, y = -1;
        private final Runnable fade = this::hide;

        Cursor(Context c) {
            super(c);
            float u = dp(1);
            arrow.moveTo(0, 0);
            arrow.lineTo(0, 22 * u);
            arrow.lineTo(6 * u, 17 * u);
            arrow.lineTo(10 * u, 26 * u);
            arrow.lineTo(14 * u, 24 * u);
            arrow.lineTo(10 * u, 16 * u);
            arrow.lineTo(17 * u, 16 * u);
            arrow.close();
            setVisibility(INVISIBLE);
        }

        void hide() { setVisibility(INVISIBLE); }

        private void wake() {
            if (x < 0) {
                x = root.getWidth() / 2f;
                y = root.getHeight() / 2f;
            }
            setVisibility(VISIBLE);
            ui.removeCallbacks(fade);
            ui.postDelayed(fade, 6000);
            invalidate();
        }

        void move(float dx, float dy) {
            wake();
            float nx = x + dx, ny = y + dy;
            x = Math.max(0, Math.min(nx, root.getWidth() - 1));
            y = Math.max(0, Math.min(ny, root.getHeight() - 1));
            if (nx != x || ny != y) scroll(x - nx, y - ny); // pushing against an edge scrolls
        }

        /** Positive dy moves the page content down, like a finger drag. */
        void scroll(float dx, float dy) {
            wake();
            MotionEvent.PointerProperties p = new MotionEvent.PointerProperties();
            p.toolType = MotionEvent.TOOL_TYPE_MOUSE;
            MotionEvent.PointerCoords c = new MotionEvent.PointerCoords();
            c.x = x;
            c.y = y;
            c.setAxisValue(MotionEvent.AXIS_VSCROLL, dy / dp(48));
            c.setAxisValue(MotionEvent.AXIS_HSCROLL, -dx / dp(48));
            long now = SystemClock.uptimeMillis();
            MotionEvent e = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1,
                    new MotionEvent.PointerProperties[]{p}, new MotionEvent.PointerCoords[]{c},
                    0, 0, 1, 1, 0, 0, InputDevice.SOURCE_MOUSE, 0);
            root.dispatchGenericMotionEvent(e);
            e.recycle();
        }

        void click() {
            wake();
            long now = SystemClock.uptimeMillis();
            for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
                MotionEvent e = MotionEvent.obtain(now, now + action * 40, action, x, y, 0);
                e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                root.dispatchTouchEvent(e);
                e.recycle();
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            c.translate(x, y);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
            c.drawPath(arrow, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2));
            paint.setColor(0xFF0B0D10);
            c.drawPath(arrow, paint);
        }
    }

    // ---------- helpers & lifecycle ----------

    private static boolean isWeb(String url) {
        return url.startsWith("http://") || url.startsWith("https://");
    }

    private String address() {
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces()))
                for (InetAddress a : Collections.list(n.getInetAddresses()))
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) return a.getHostAddress() + ":" + PORT;
        } catch (SocketException ignored) { }
        return "";
    }

    private void announce() {
        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceName("Flink");
        info.setServiceType("_flink._tcp.");
        info.setPort(PORT);
        nsd = new NsdManager.RegistrationListener() {
            public void onServiceRegistered(NsdServiceInfo i) { }
            public void onRegistrationFailed(NsdServiceInfo i, int code) { nsd = null; }
            public void onServiceUnregistered(NsdServiceInfo i) { }
            public void onUnregistrationFailed(NsdServiceInfo i, int code) { }
        };
        ((NsdManager) getSystemService(NSD_SERVICE)).registerService(info, NsdManager.PROTOCOL_DNS_SD, nsd);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_LOW && tab != null) trim(1);
    }

    @Override
    protected void onStop() {
        super.onStop();
        started = false;
        persist();
        CookieManager.getInstance().flush();
        if (tab.web != null) tab.web.onPause();
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        if (tab != null && tab.web == null) select(tab);
        else if (tab != null) tab.web.onResume();
    }

    @Override
    protected void onDestroy() {
        if (server != null) server.close();
        if (nsd != null) ((NsdManager) getSystemService(NSD_SERVICE)).unregisterService(nsd);
        for (Tab t : tabs) if (t.web != null) t.web.destroy();
        super.onDestroy();
    }
}
