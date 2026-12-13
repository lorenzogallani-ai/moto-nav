package it.lorenzo.motonav;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Toast;

/**
 * Ascolta i tasti fisici dell'orologio anche quando sei dentro OsmAnd o altre app.
 * Sul tasto scelto: pressione lunga = Siri sull'iPhone, pressione breve = funzione normale del tasto.
 */
public class KeyService extends AccessibilityService {

    static volatile boolean learning = false;
    static KeyService instance;

    private static final long LONG_PRESS = 600;

    private final Handler h = new Handler(Looper.getMainLooper());
    private Store store;
    private boolean fired = false;
    private boolean down = false;

    private final Runnable longPress = () -> {
        fired = true;
        RemoteService.siri(this);
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        store = new Store(this);
    }

    @Override
    public void onDestroy() {
        instance = null;
        super.onDestroy();
    }

    @Override
    protected boolean onKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        if (code == KeyEvent.KEYCODE_POWER || code == KeyEvent.KEYCODE_UNKNOWN) return false;

        if (learning) {
            if (e.getAction() == KeyEvent.ACTION_UP) {
                learning = false;
                store.setSiriKey(code);
                Toast.makeText(this, "Tasto per Siri salvato (" + KeyEvent.keyCodeToString(code)
                        + "). Tienilo premuto per attivare Siri.", Toast.LENGTH_LONG).show();
            }
            return true;
        }

        if (store == null || code != store.siriKey()) return false;

        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (e.getRepeatCount() == 0 && !down) {
                down = true;
                fired = false;
                h.postDelayed(longPress, LONG_PRESS);
            }
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_UP) {
            down = false;
            h.removeCallbacks(longPress);
            if (!fired) normalAction(code);
            return true;
        }
        return true;
    }

    /** Pressione breve: il tasto fa quello che faceva prima. */
    private void normalAction(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
                performGlobalAction(GLOBAL_ACTION_BACK);
                break;
            case KeyEvent.KEYCODE_HOME:
                performGlobalAction(GLOBAL_ACTION_HOME);
                break;
            case KeyEvent.KEYCODE_APP_SWITCH:
                performGlobalAction(GLOBAL_ACTION_RECENTS);
                break;
            default:
                break;
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event != null && event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && event.getPackageName() != null) {
            String pkg = event.getPackageName().toString();
            // tastiera, finestre di sistema e MotoNav stesso non cambiano "l'app che stai usando"
            if (!pkg.startsWith("com.android.systemui") && !pkg.contains("inputmethod") && !pkg.equals(getPackageName()))
                NavLink.onForeground(this, pkg);
            else if (pkg.equals(getPackageName())) NavLink.fgPkg = pkg;
        }
    }

    @Override
    public void onInterrupt() {
    }

    // ===================== mani a distanza (banco prove) =====================

    /** App attualmente davanti (null se lo schermo è spento o non leggibile). */
    static String currentPackage() {
        KeyService k = instance;
        if (k == null) return null;
        try {
            AccessibilityNodeInfo r = k.getRootInActiveWindow();
            return r == null || r.getPackageName() == null ? null : r.getPackageName().toString();
        } catch (Exception e) {
            return null;
        }
    }

    static String ui(String[] w) {
        KeyService k = instance;
        if (k == null) return "servizio accessibilità di MotoNav spento: va acceso a mano in Impostazioni → Accessibilità";
        String sub = w.length > 1 ? w[1].toLowerCase(Locale.ROOT) : "dump";
        String rest = join(w, 2);
        try {
            switch (sub) {
                case "dump":
                    return k.dump();
                case "click": {
                    int n = 1;
                    String t = rest;
                    int sp = t.lastIndexOf(' ');
                    if (sp > 0) {
                        try {
                            n = Integer.parseInt(t.substring(sp + 1));
                            t = t.substring(0, sp);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    StringBuilder r = new StringBuilder();
                    for (int i = 0; i < n; i++) {
                        r.append(k.click(t)).append(i < n - 1 ? " · " : "");
                        if (n > 1) Thread.sleep(250);
                    }
                    return r.toString();
                }
                case "find":
                    return k.scrollTo(rest);
                case "type":
                    return k.type(rest);
                case "scroll":
                    return k.scroll(!"up".equals(rest)) ? "scorso" : "niente da scorrere";
                case "back":
                    return "indietro " + k.performGlobalAction(GLOBAL_ACTION_BACK);
                case "home":
                    return "home " + k.performGlobalAction(GLOBAL_ACTION_HOME);
                case "tap":
                    return k.tap(Float.parseFloat(w[2]), Float.parseFloat(w[3]));
                case "wait":
                    Thread.sleep(Long.parseLong(rest));
                    return "atteso " + rest + " ms";
                default:
                    return "ui dump | click testo [volte] | find testo | type testo | scroll [up] | back | home | tap x y | wait ms";
            }
        } catch (Exception e) {
            return "errore " + e;
        }
    }

    private static String join(String[] w, int from) {
        StringBuilder b = new StringBuilder();
        for (int i = from; i < w.length; i++) b.append(i > from ? " " : "").append(w[i]);
        return b.toString();
    }

    private AccessibilityNodeInfo root() {
        AccessibilityNodeInfo r = getRootInActiveWindow();
        if (r == null && android.os.Build.VERSION.SDK_INT >= 21) {
            for (android.view.accessibility.AccessibilityWindowInfo wi : getWindows()) {
                if (wi.isActive() && wi.getRoot() != null) return wi.getRoot();
            }
        }
        return r;
    }

    private String dump() {
        AccessibilityNodeInfo r = root();
        if (r == null) return "schermo non leggibile";
        StringBuilder sb = new StringBuilder("app: " + r.getPackageName() + "\n");
        walk(r, 0, sb);
        return sb.length() > 6000 ? sb.substring(0, 6000) + "…" : sb.toString();
    }

    private void walk(AccessibilityNodeInfo n, int d, StringBuilder sb) {
        if (n == null || sb.length() > 6500) return;
        CharSequence t = n.getText(), cd = n.getContentDescription();
        String label = t != null ? t.toString() : cd != null ? cd.toString() : "";
        if (label.trim().length() > 0 || n.isScrollable()) {
            Rect b = new Rect();
            n.getBoundsInScreen(b);
            sb.append(n.isClickable() ? "[*] " : n.isScrollable() ? "[↕] " : "    ")
                    .append(label.replace('\n', ' ')).append(n.isChecked() ? " ✓" : "")
                    .append("  @").append(b.centerX()).append(',').append(b.centerY()).append('\n');
        }
        for (int i = 0; i < n.getChildCount(); i++) walk(n.getChild(i), d + 1, sb);
    }

    private AccessibilityNodeInfo find(AccessibilityNodeInfo n, String want) {
        if (n == null) return null;
        CharSequence t = n.getText(), cd = n.getContentDescription();
        String l = (t != null ? t.toString() : cd != null ? cd.toString() : "").toLowerCase(Locale.ROOT);
        // "=TESTO" cerca il testo esatto (es. "=install" trova il pulsante e non la frase che contiene "install")
        boolean hit = want.startsWith("=") ? l.equals(want.substring(1)) : l.contains(want);
        if (l.length() > 0 && hit) return n;
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo f = find(n.getChild(i), want);
            if (f != null) return f;
        }
        return null;
    }

    /** Scrive il testo nel primo campo modificabile (quello col cursore, se c'è): serve per i campi numerici delle app. */
    private String type(String text) {
        AccessibilityNodeInfo r = root();
        if (r == null) return "nessuna schermata";
        AccessibilityNodeInfo f = r.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (f == null || !f.isEditable()) f = firstEditable(r);
        if (f == null) return "nessun campo da scrivere";
        android.os.Bundle b = new android.os.Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        return "scritto \"" + text + "\": " + f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
    }

    private AccessibilityNodeInfo firstEditable(AccessibilityNodeInfo n) {
        if (n == null) return null;
        if (n.isEditable()) return n;
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = firstEditable(n.getChild(i));
            if (c != null) return c;
        }
        return null;
    }

    private String click(String text) {
        AccessibilityNodeInfo r = root();
        if (r == null) return "schermo non leggibile";
        String want = text.toLowerCase(Locale.ROOT);
        AccessibilityNodeInfo n = find(r, want);
        if (n == null) return "non trovo \"" + text + "\"";
        AccessibilityNodeInfo c = n;
        while (c != null && !c.isClickable()) c = c.getParent();
        if (c != null && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "toccato \"" + text + "\"";
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        return tap(b.centerX(), b.centerY());
    }

    private boolean scroll(boolean down) {
        AccessibilityNodeInfo r = root();
        List<AccessibilityNodeInfo> q = new ArrayList<>();
        q.add(r);
        while (!q.isEmpty()) {
            AccessibilityNodeInfo n = q.remove(0);
            if (n == null) continue;
            if (n.isScrollable())
                return n.performAction(down ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
            for (int i = 0; i < n.getChildCount(); i++) q.add(n.getChild(i));
        }
        return false;
    }

    private String scrollTo(String text) throws InterruptedException {
        String want = text.toLowerCase(Locale.ROOT);
        for (int i = 0; i < 4; i++) {
            if (find(root(), want) != null) return "trovato \"" + text + "\"";
            scroll(false);
            Thread.sleep(300);
        }
        for (int i = 0; i < 15; i++) {
            if (find(root(), want) != null) return "trovato \"" + text + "\"";
            if (!scroll(true)) break;
            Thread.sleep(400);
        }
        return find(root(), want) != null ? "trovato \"" + text + "\"" : "non trovo \"" + text + "\"";
    }

    private String tap(float x, float y) {
        if (android.os.Build.VERSION.SDK_INT < 24) return "tocco non disponibile";
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 60)).build();
        return "tocco a " + (int) x + "," + (int) y + " " + dispatchGesture(g, null, null);
    }
}
