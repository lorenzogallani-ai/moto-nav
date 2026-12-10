package it.lorenzo.motonav;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;

import java.util.List;
import java.util.Locale;

/**
 * "Modalità viaggio" automatica: quando parte la navigazione (pulsante destinazione o Google Maps in primo piano)
 *  1. l'orologio si fa vedere dall'iPhone via Bluetooth  -> sull'iPhone scatta l'automazione che apre GPS2IP;
 *  2. si collega all'hotspot dell'iPhone                 -> internet + GPS dell'iPhone;
 *  3. avvia il GPS dall'iPhone (e la posizione fittizia appena arrivano dati).
 * Quando Google Maps non è più in uso da qualche minuto spegne tutto e torna alla rete Wi-Fi di prima.
 */
final class NavLink {
    private NavLink() {
    }

    static final String MAPS = "com.google.android.apps.maps";
    static final long IDLE_MS = 3 * 60 * 1000L;

    static volatile boolean active = false;
    static volatile long lastNavSeen = 0;
    static volatile String fgPkg = "";
    /** Ultima volta che DiPlay (CarPlay) era davanti: intanto il Wi-Fi è in Wi-Fi Direct con l'iPhone. */
    static volatile long lastCarPlaySeen = 0;
    static final long CARPLAY_QUIET_MS = 10 * 60 * 1000L;

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences("motonav", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context c) {
        return p(c).getBoolean("navLinkAuto", true);
    }

    /** Chiamato dall'Accessibilità a ogni cambio di app in primo piano. */
    static void onForeground(Context c, String pkg) {
        if (pkg == null || pkg.equals(fgPkg)) return;
        fgPkg = pkg;
        if (isNavApp(pkg)) {
            lastNavSeen = System.currentTimeMillis();
            start(c, "aperto " + pkg);
        }
    }

    static boolean isNavApp(String pkg) {
        return MAPS.equals(pkg) || pkg.startsWith("net.osmand") || "app.organicmaps".equals(pkg);
    }

    /** Controllo periodico (dal banco prove): spegne tutto se il navigatore non si usa più. */
    static void tick(Context c) {
        // chi c'è davanti adesso? (a schermo spento resta l'ultima app vista: se era il navigatore, il viaggio continua)
        String now = KeyService.currentPackage();
        if (now != null && !now.startsWith("com.android.systemui") && !now.contains("inputmethod")) {
            if (!now.equals(fgPkg)) Dbg.log("viaggio", "app davanti: " + now);
            fgPkg = now;
            if (isNavApp(now) && !active) start(c, "navigatore aperto");
        }
        if (isNavApp(fgPkg)) lastNavSeen = System.currentTimeMillis();
        if (fgPkg.startsWith(MainActivity.DIPLAY)) lastCarPlaySeen = System.currentTimeMillis();
        if (active && !onHotspot(c) && System.currentTimeMillis() - lastJoinTry > 8000) joinHotspot(c);
        safetyNet(c);
        if (active && System.currentTimeMillis() - lastNavSeen > IDLE_MS) stop(c, "navigatore chiuso da " + (IDLE_MS / 60000) + " min");
    }

    static synchronized void start(Context c, String why) {
        lastNavSeen = System.currentTimeMillis();
        if (!enabled(c) || active) return;
        active = true;
        Dbg.log("viaggio", "INIZIO (" + why + ")");
        // 1. campanello Bluetooth per l'automazione dell'iPhone
        if (p(c).getBoolean("navLinkBt", true)) {
            try {
                c.startService(new Intent(c, RemoteService.class));
                Dbg.log("viaggio", "Bluetooth: mi faccio vedere dall'iPhone");
            } catch (Exception e) {
                Dbg.log("viaggio", "Bluetooth non avviato: " + e);
            }
        }
        // 2. hotspot dell'iPhone
        joinHotspot(c);
        // 3. GPS dall'iPhone
        try {
            c.startService(new Intent(c, IphoneGpsService.class));
        } catch (Exception e) {
            Dbg.log("viaggio", "GPS iPhone non avviato: " + e);
        }
    }

    static synchronized void stop(Context c, String why) {
        if (!active) return;
        active = false;
        Dbg.log("viaggio", "FINE (" + why + ")");
        try {
            c.stopService(new Intent(c, IphoneGpsService.class));
        } catch (Exception ignored) {
        }
        if (p(c).getBoolean("navLinkBt", true)) {
            try {
                c.startService(new Intent(c, RemoteService.class).setAction(RemoteService.ACTION_STOP));
            } catch (Exception ignored) {
            }
        }
        backToPreviousWifi(c);
    }

    // ===================== Wi-Fi =====================

    /** Rete dell'hotspot: quella salvata in preferenze, altrimenti la prima rete salvata che contiene "iphone". */
    static WifiConfiguration hotspotConfig(Context c) {
        try {
            WifiManager wm = wm(c);
            List<WifiConfiguration> list = wm.getConfiguredNetworks();
            if (list == null) return null;
            String want = p(c).getString("hotspotSsid", "");
            for (WifiConfiguration w : list) {
                String s = w.SSID == null ? "" : w.SSID.replace("\"", "");
                if (!want.isEmpty() ? s.equals(want) : s.toLowerCase(Locale.ROOT).contains("iphone")) return w;
            }
        } catch (Exception e) {
            Dbg.log("viaggio", "reti salvate non lette: " + e);
        }
        return null;
    }

    private static long lastJoinTry = 0;

    /**
     * Passa all'hotspot solo se l'iPhone lo sta trasmettendo (l'iPhone lo nasconde dopo un po' se nessuno lo usa):
     * così, finché non è visibile, l'orologio resta sulla rete che ha e non rimane mai senza Wi-Fi.
     */
    static void joinHotspot(Context c) {
        try {
            lastJoinTry = System.currentTimeMillis();
            WifiManager wm = wm(c);
            if (!wm.isWifiEnabled()) wm.setWifiEnabled(true);
            WifiConfiguration hs = hotspotConfig(c);
            if (hs == null) {
                Dbg.log("viaggio", "hotspot iPhone non trovato tra le reti salvate");
                return;
            }
            WifiInfo cur = wm.getConnectionInfo();
            int curId = cur == null ? -1 : cur.getNetworkId();
            if (curId == hs.networkId) return;
            String want = hs.SSID == null ? "" : hs.SSID.replace("\"", "");
            boolean visible = false;
            List<android.net.wifi.ScanResult> res = wm.getScanResults();
            if (res != null) for (android.net.wifi.ScanResult r : res) if (want.equals(r.SSID)) visible = true;
            wm.startScan(); // risultati freschi per il prossimo tentativo
            if (!visible) {
                Dbg.log("viaggio", "hotspot \"" + want + "\" non visibile: apri Hotspot personale sull'iPhone");
                return;
            }
            if (p(c).getInt("prevWifiId", -1) < 0 && curId >= 0) p(c).edit().putInt("prevWifiId", curId).apply();
            boolean ok = wm.enableNetwork(hs.networkId, true);
            wm.reconnect();
            Dbg.log("viaggio", "hotspot visibile: mi collego a " + want + " (" + ok + ")");
        } catch (Exception e) {
            Dbg.log("viaggio", "hotspot: " + e);
        }
    }

    private static long noWifiSince = 0;

    /**
     * Rete di sicurezza: se l'orologio resta senza Wi-Fi (l'hotspot dell'iPhone è sparito) per più di 30 secondi,
     * riabilita tutte le reti salvate così si ricollega da solo a casa o in ufficio.
     */
    static void safetyNet(Context c) {
        // con CarPlay attivo il Wi-Fi è impegnato col Wi-Fi Direct: niente ricerche di reti, fanno scattare audio e video
        if (System.currentTimeMillis() - lastCarPlaySeen < CARPLAY_QUIET_MS) {
            noWifiSince = 0;
            return;
        }
        try {
            WifiManager wm = wm(c);
            WifiInfo cur = wm.getConnectionInfo();
            boolean connected = cur != null && cur.getNetworkId() != -1 && cur.getSupplicantState() == android.net.wifi.SupplicantState.COMPLETED;
            if (connected) {
                noWifiSince = 0;
                return;
            }
            if (noWifiSince == 0) {
                noWifiSince = System.currentTimeMillis();
                return;
            }
            if (System.currentTimeMillis() - noWifiSince > 30000) {
                List<WifiConfiguration> list = wm.getConfiguredNetworks();
                if (list != null) for (WifiConfiguration w : list) wm.enableNetwork(w.networkId, false);
                wm.reconnect();
                noWifiSince = System.currentTimeMillis();
                Dbg.log("viaggio", "senza Wi-Fi da 30 s: riabilito tutte le reti salvate");
            }
        } catch (Exception e) {
            Dbg.log("viaggio", "rete di sicurezza: " + e);
        }
    }

    static boolean onHotspot(Context c) {
        try {
            WifiConfiguration hs = hotspotConfig(c);
            WifiInfo cur = wm(c).getConnectionInfo();
            return hs != null && cur != null && cur.getNetworkId() == hs.networkId;
        } catch (Exception e) {
            return false;
        }
    }

    static void backToPreviousWifi(Context c) {
        try {
            WifiManager wm = wm(c);
            // riabilita tutte le reti salvate (enableNetwork con "true" aveva disattivato le altre)
            List<WifiConfiguration> list = wm.getConfiguredNetworks();
            if (list != null) for (WifiConfiguration w : list) wm.enableNetwork(w.networkId, false);
            int prev = p(c).getInt("prevWifiId", -1);
            if (prev >= 0) {
                wm.enableNetwork(prev, false);
                // si lascia scegliere ad Android tra le reti in zona, preferendo quella di prima
                WifiInfo cur = wm.getConnectionInfo();
                WifiConfiguration hs = hotspotConfig(c);
                if (hs != null && cur != null && cur.getNetworkId() == hs.networkId) {
                    wm.disconnect();
                    wm.enableNetwork(prev, true);
                    wm.reconnect();
                    for (WifiConfiguration w : list) wm.enableNetwork(w.networkId, false);
                }
                Dbg.log("viaggio", "torno alla rete di prima (" + prev + ")");
            }
            p(c).edit().putInt("prevWifiId", -1).apply();
        } catch (Exception e) {
            Dbg.log("viaggio", "rete di prima: " + e);
        }
    }

    private static WifiManager wm(Context c) {
        return (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
    }

    static String status(Context c) {
        WifiConfiguration hs = hotspotConfig(c);
        return "viaggio " + (active ? "ATTIVO" : "spento") + " · auto " + enabled(c) + " · app davanti " + fgPkg
                + " · navigatore visto " + (lastNavSeen == 0 ? "mai" : ((System.currentTimeMillis() - lastNavSeen) / 1000) + "s fa")
                + " · hotspot salvato " + (hs == null ? "NESSUNO" : hs.SSID) + (onHotspot(c) ? " (COLLEGATO)" : "");
    }
}
