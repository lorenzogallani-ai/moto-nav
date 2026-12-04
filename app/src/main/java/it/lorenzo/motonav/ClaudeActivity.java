package it.lorenzo.motonav;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/** claude.ai a tutto schermo dentro MotoNav, con l'abbonamento di Lorenzo. Resta collegato tra un'apertura e l'altra. */
public class ClaudeActivity extends Activity {

    private static final String HOME = "https://claude.ai/new";
    private WebView web;
    private ProgressBar bar;
    private TextView zoomLbl;
    private ValueCallback<Uri[]> fileCb;
    private PermissionRequest pendingMic;

    static final String[] FIREFOX = {"org.mozilla.firefox", "org.mozilla.firefox_beta", "org.mozilla.fenix"};

    /** Firefox ha un motore moderno: se c'è, claude.ai si apre lì (la WebView di sistema è Chrome 52). */
    static boolean openInFirefox(android.content.Context c) {
        for (String pkg : FIREFOX) {
            try {
                c.getPackageManager().getPackageInfo(pkg, 0);
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(HOME)).setPackage(pkg)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
                c.getSharedPreferences("motonav", MODE_PRIVATE).edit().putLong("claudeOpenedAt", System.currentTimeMillis()).apply();
                Dbg.log("claude", "aperto in " + pkg);
                return true;
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    /**
     * Chiude Firefox appena non è più in primo piano, per non appesantire l'orologio.
     * Android chiude solo le app in sottofondo: se Firefox è aperto davanti a te non succede nulla.
     * L'accesso a claude.ai resta salvato.
     */
    static void closeFirefoxIfIdle(android.content.Context c) {
        android.content.SharedPreferences p = c.getSharedPreferences("motonav", MODE_PRIVATE);
        long at = p.getLong("claudeOpenedAt", 0);
        if (at == 0) return;
        if (System.currentTimeMillis() - at > 3 * 60 * 60 * 1000L) {
            p.edit().putLong("claudeOpenedAt", 0).apply();
            return;
        }
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) c.getSystemService(ACTIVITY_SERVICE);
            boolean front = false;
            for (android.app.ActivityManager.RunningAppProcessInfo pi : am.getRunningAppProcesses()) {
                for (String pkg : FIREFOX)
                    if (pi.processName != null && pi.processName.startsWith(pkg)
                            && pi.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) front = true;
            }
            if (front) return;
            for (String pkg : FIREFOX) am.killBackgroundProcesses(pkg);
            p.edit().putLong("claudeOpenedAt", 0).apply();
            Dbg.log("claude", "Firefox chiuso dopo l'uso");
        } catch (Exception e) {
            Dbg.log("claude", "chiusura Firefox: " + e);
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (!getIntent().getBooleanExtra("webview", false) && openInFirefox(this)) {
            finish();
            return;
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);

        // barra in alto: indietro, nuova chat, zoom, chiudi
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = btn("◀");
        back.setOnClickListener(v -> {
            if (web.canGoBack()) web.goBack();
            else finish();
        });
        TextView fresh = btn("NUOVA");
        fresh.setOnClickListener(v -> web.loadUrl(HOME));
        TextView minus = btn("A−");
        TextView plus = btn("A+");
        zoomLbl = new TextView(this);
        zoomLbl.setTextColor(0xFF999999);
        zoomLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        zoomLbl.setGravity(Gravity.CENTER);
        TextView close = btn("✕");
        close.setOnClickListener(v -> finish());
        top.addView(back, new LinearLayout.LayoutParams(0, dp(40), 1f));
        top.addView(fresh, new LinearLayout.LayoutParams(0, dp(40), 1.5f));
        top.addView(minus, new LinearLayout.LayoutParams(0, dp(40), 1f));
        top.addView(zoomLbl, new LinearLayout.LayoutParams(0, dp(40), 0.9f));
        top.addView(plus, new LinearLayout.LayoutParams(0, dp(40), 1f));
        top.addView(close, new LinearLayout.LayoutParams(0, dp(40), 1f));
        root.addView(top, new LinearLayout.LayoutParams(-1, -2));

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        root.addView(bar, new LinearLayout.LayoutParams(-1, dp(3)));

        web = new WebView(this);
        root.addView(web, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportMultipleWindows(false);
        s.setTextZoom(getSharedPreferences("motonav", MODE_PRIVATE).getInt("claudeZoom", 100));
        // si presenta come un normale Chrome per telefono (senza la sigla "wv" della WebView)
        s.setUserAgentString(s.getUserAgentString().replace("; wv)", ")"));
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(web, true);
        showZoom();
        minus.setOnClickListener(v -> zoom(-10));
        plus.setOnClickListener(v -> zoom(10));

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return outside(r.getUrl());
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                return outside(Uri.parse(url));
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                CookieManager.getInstance().flush();
                Dbg.log("claude", "pagina: " + url);
            }

            @Override
            public void onReceivedError(WebView v, int code, String desc, String url) {
                Dbg.log("claude", "errore " + code + " " + desc + " " + url);
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView v, int p) {
                bar.setProgress(p);
                bar.setVisibility(p >= 100 ? View.INVISIBLE : View.VISIBLE);
            }

            @Override
            public void onPermissionRequest(PermissionRequest req) {
                // microfono per la dettatura di claude.ai
                runOnUiThread(() -> {
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        req.grant(req.getResources());
                    } else {
                        pendingMic = req;
                        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 5);
                    }
                });
            }

            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                try {
                    startActivityForResult(p.createIntent(), 6);
                } catch (Exception e) {
                    fileCb = null;
                    return false;
                }
                return true;
            }

            @Override
            public boolean onConsoleMessage(android.webkit.ConsoleMessage m) {
                if (m.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR)
                    Dbg.log("claude", "js: " + m.message());
                return true;
            }
        });

        String ua = s.getUserAgentString();
        Dbg.log("claude", "motore web: " + ua);
        if (b != null) web.restoreState(b);
        else web.loadUrl(HOME);
    }

    /** I link che non sono di Claude (o del suo accesso) si aprono nel browser. */
    private boolean outside(Uri u) {
        String h = u.getHost() == null ? "" : u.getHost();
        boolean ours = h.endsWith("claude.ai") || h.endsWith("anthropic.com") || h.endsWith("claude.com")
                || h.endsWith("accounts.google.com") || h.endsWith("appleid.apple.com") || h.endsWith("cloudflare.com")
                || h.endsWith("stripe.com") || h.endsWith("intercom.io");
        if (ours || "about".equals(u.getScheme()) || "blob".equals(u.getScheme()) || "data".equals(u.getScheme())) return false;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, u));
        } catch (Exception ignored) {
        }
        return true;
    }

    private void zoom(int d) {
        int z = Math.max(60, Math.min(200, web.getSettings().getTextZoom() + d));
        web.getSettings().setTextZoom(z);
        getSharedPreferences("motonav", MODE_PRIVATE).edit().putInt("claudeZoom", z).apply();
        showZoom();
    }

    private void showZoom() {
        zoomLbl.setText(web.getSettings().getTextZoom() + "%");
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        if (code == 5 && pendingMic != null) {
            if (r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) pendingMic.grant(pendingMic.getResources());
            else pendingMic.deny();
            pendingMic = null;
        }
    }

    @Override
    protected void onActivityResult(int code, int res, Intent data) {
        if (code == 6 && fileCb != null) {
            fileCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
            fileCb = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onSaveInstanceState(Bundle o) {
        super.onSaveInstanceState(o);
        web.saveState(o);
    }

    @Override
    protected void onPause() {
        super.onPause();
        CookieManager.getInstance().flush();
    }

    private TextView btn(String t) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextColor(Color.WHITE);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        v.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setColor(0xFF262626);
        g.setCornerRadius(dp(8));
        g.setStroke(dp(1), 0xFF000000);
        v.setBackground(g);
        return v;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
