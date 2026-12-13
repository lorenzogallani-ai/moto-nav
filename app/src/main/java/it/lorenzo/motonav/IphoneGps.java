package it.lorenzo.motonav;

import android.content.Context;
import android.location.Criteria;
import android.location.Location;
import android.location.LocationManager;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.SystemClock;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Locale;

/**
 * GPS dall'iPhone: l'orologio è collegato all'hotspot dell'iPhone, sull'iPhone gira GPS2IP
 * (modalità Socket, porta 11123) che manda le frasi NMEA. Qui le leggiamo e, se permesso,
 * le passiamo ad Android come "posizione fittizia": così anche OsmAnd usa il GPS dell'iPhone.
 */
final class IphoneGps {
    private IphoneGps() {
    }

    static final int DEFAULT_PORT = 11123;
    static final String HOTSPOT_IP = "172.20.10.1";

    // ---- stato letto dalla schermata e dal banco prove ----
    static volatile String state = "Spento";
    static volatile String host = "-";
    static volatile double lat, lon, speedKmh, course, alt;
    static volatile int sats = 0, fixQ = 0;
    static volatile float hdop = 0;
    static volatile boolean valid = false;
    static volatile long lastFixAt = 0, lastLineAt = 0, connectedAt = 0;
    static volatile long lines = 0, fixes = 0, badSum = 0, reconnects = 0, drops = 0;
    static volatile String mockState = "spenta";
    static volatile boolean mockOn = false;

    private static volatile boolean running = false;
    private static Thread worker;
    private static Socket sock;

    static boolean isRunning() {
        return running;
    }

    static synchronized void start(Context ctx) {
        if (running) return;
        final Context c = ctx.getApplicationContext();
        running = true;
        lines = fixes = badSum = reconnects = drops = 0;
        worker = new Thread(() -> loop(c), "iphone-gps");
        worker.start();
        Dbg.log("igps", "avviato");
    }

    static synchronized void stop(Context c) {
        running = false;
        try {
            if (sock != null) sock.close();
        } catch (Exception ignored) {
        }
        if (worker != null) worker.interrupt();
        setMock(c, false);
        state = "Spento";
        valid = false;
        Dbg.log("igps", "fermato");
    }

    /** Indirizzo dell'iPhone: il "router" della rete Wi-Fi a cui è collegato l'orologio. */
    static String findHost(Context c) {
        String manual = c.getSharedPreferences("motonav", Context.MODE_PRIVATE).getString("igHost", "");
        if (manual != null && manual.trim().length() > 0) return manual.trim();
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            int gw = wm.getDhcpInfo().gateway;
            if (gw != 0)
                return String.format(Locale.ROOT, "%d.%d.%d.%d", gw & 0xff, (gw >> 8) & 0xff, (gw >> 16) & 0xff, (gw >> 24) & 0xff);
        } catch (Exception ignored) {
        }
        return HOTSPOT_IP;
    }

    static int port(Context c) {
        return c.getSharedPreferences("motonav", Context.MODE_PRIVATE).getInt("igPort", DEFAULT_PORT);
    }

    static String wifiName(Context c) {
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (!wm.isWifiEnabled()) return "Wi-Fi spento";
            WifiInfo wi = wm.getConnectionInfo();
            if (wi == null || wi.getNetworkId() == -1) return "nessuna rete";
            String s = wi.getSSID();
            return s == null ? "?" : s.replace("\"", "");
        } catch (Exception e) {
            return "?";
        }
    }

    private static void loop(Context c) {
        int fails = 0;
        while (running) {
            // senza hotspot dell'iPhone (e senza indirizzo scritto a mano) non c'è nessun iPhone da cercare:
            // aspetto in silenzio invece di riprovare ogni 2 secondi, che consuma batteria per niente
            String manual = c.getSharedPreferences("motonav", Context.MODE_PRIVATE).getString("igHost", "");
            if ((manual == null || manual.trim().isEmpty()) && !NavLink.onHotspot(c)) {
                state = "In attesa dell'hotspot dell'iPhone (ora: " + wifiName(c) + ")";
                valid = false;
                fails = 0;
                try {
                    Thread.sleep(30000);
                } catch (InterruptedException ie) {
                    break;
                }
                continue;
            }
            host = findHost(c);
            int p = port(c);
            state = "Cerco l'iPhone su " + host + ":" + p + "…";
            try {
                Socket s = new Socket();
                sock = s;
                s.connect(new InetSocketAddress(host, p), 4000);
                s.setSoTimeout(5000); // se per 5 s non arriva nulla, la connessione è caduta
                connectedAt = SystemClock.elapsedRealtime();
                state = "Collegato all'iPhone";
                fails = 0;
                Dbg.log("igps", "collegato a " + host + ":" + p);
                BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), "US-ASCII"));
                String line;
                while (running && (line = r.readLine()) != null) {
                    lastLineAt = SystemClock.elapsedRealtime();
                    lines++;
                    parse(c, line.trim());
                }
                if (running) {
                    drops++;
                    Dbg.log("igps", "l'iPhone ha chiuso la connessione");
                }
            } catch (java.net.SocketTimeoutException e) {
                drops++;
                state = "Nessun dato dall'iPhone da 5 s: riprovo";
                Dbg.log("igps", "timeout dati");
            } catch (Exception e) {
                state = "iPhone non raggiungibile (" + e.getClass().getSimpleName() + ")";
            } finally {
                try {
                    if (sock != null) sock.close();
                } catch (Exception ignored) {
                }
                valid = false;
            }
            if (!running) break;
            reconnects++;
            fails++;
            // 2, 4, 8, 16, 32 s e poi al massimo un tentativo al minuto
            long wait = Math.min(60000L, 2000L << Math.min(fails - 1, 5));
            try {
                Thread.sleep(wait);
            } catch (InterruptedException ie) {
                break;
            }
        }
    }

    // ===================== NMEA =====================

    private static boolean checksumOk(String s) {
        int star = s.lastIndexOf('*');
        if (!s.startsWith("$") || star < 0 || star + 3 > s.length()) return false;
        int x = 0;
        for (int i = 1; i < star; i++) x ^= s.charAt(i);
        try {
            return x == Integer.parseInt(s.substring(star + 1, star + 3), 16);
        } catch (Exception e) {
            return false;
        }
    }

    private static double coord(String v, String hemi) {
        if (v == null || v.length() < 4) return Double.NaN;
        int dot = v.indexOf('.');
        int degLen = (dot < 0 ? v.length() : dot) - 2;
        double deg = Double.parseDouble(v.substring(0, degLen));
        double min = Double.parseDouble(v.substring(degLen));
        double d = deg + min / 60.0;
        return ("S".equals(hemi) || "W".equals(hemi)) ? -d : d;
    }

    private static double num(String v, double def) {
        try {
            return v == null || v.isEmpty() ? def : Double.parseDouble(v);
        } catch (Exception e) {
            return def;
        }
    }

    static void parse(Context c, String s) {
        if (!checksumOk(s)) {
            if (s.startsWith("$")) badSum++;
            return;
        }
        String body = s.substring(1, s.lastIndexOf('*'));
        String[] f = body.split(",", -1);
        if (f.length < 1 || f[0].length() < 5) return;
        String type = f[0].substring(2);
        try {
            if ("GGA".equals(type) && f.length > 9) {
                fixQ = (int) num(f[6], 0);
                sats = (int) num(f[7], 0);
                hdop = (float) num(f[8], 0);
                alt = num(f[9], alt);
                if (fixQ > 0) {
                    double la = coord(f[2], f[3]), lo = coord(f[4], f[5]);
                    if (!Double.isNaN(la) && !Double.isNaN(lo)) {
                        lat = la;
                        lon = lo;
                    }
                }
            } else if ("RMC".equals(type) && f.length > 8) {
                boolean ok = "A".equals(f[2]);
                if (ok) {
                    double la = coord(f[3], f[4]), lo = coord(f[5], f[6]);
                    if (!Double.isNaN(la) && !Double.isNaN(lo)) {
                        lat = la;
                        lon = lo;
                        speedKmh = num(f[7], 0) * 1.852;
                        course = num(f[8], course);
                        valid = true;
                        fixes++;
                        lastFixAt = SystemClock.elapsedRealtime();
                        if (mockOn) pushMock(c);
                    }
                } else {
                    valid = false;
                }
            }
        } catch (Exception e) {
            Dbg.log("igps", "frase non letta: " + s);
        }
    }

    /** Precisione stimata in metri (dall'HDOP, se l'iPhone lo manda). */
    static float accuracyM() {
        return hdop > 0 ? Math.max(3f, hdop * 5f) : 10f;
    }

    static long ageMs() {
        return lastFixAt == 0 ? -1 : SystemClock.elapsedRealtime() - lastFixAt;
    }

    // ===================== posizione fittizia per Android =====================

    static boolean setMock(Context c, boolean on) {
        LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        if (on) {
            try {
                try {
                    lm.removeTestProvider(LocationManager.GPS_PROVIDER);
                } catch (Exception ignored) {
                }
                lm.addTestProvider(LocationManager.GPS_PROVIDER, false, true, false, false, true, true, true,
                        Criteria.POWER_LOW, Criteria.ACCURACY_FINE);
                lm.setTestProviderEnabled(LocationManager.GPS_PROVIDER, true);
                mockOn = true;
                mockState = "attiva: le app usano il GPS dell'iPhone";
                Dbg.log("igps", "posizione fittizia attiva");
                return true;
            } catch (SecurityException e) {
                mockOn = false;
                mockState = "non permessa: scegli MotoNav in Opzioni sviluppatore → App di posizione fittizia";
                Dbg.log("igps", "mock non permesso: " + e.getMessage());
                return false;
            } catch (Exception e) {
                mockOn = false;
                mockState = "errore: " + e;
                return false;
            }
        } else {
            boolean was = mockOn;
            mockOn = false;
            if (was) {
                try {
                    lm.setTestProviderEnabled(LocationManager.GPS_PROVIDER, false);
                    lm.removeTestProvider(LocationManager.GPS_PROVIDER);
                } catch (Exception ignored) {
                }
            }
            mockState = "spenta";
            return true;
        }
    }

    private static void pushMock(Context c) {
        try {
            LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
            Location l = new Location(LocationManager.GPS_PROVIDER);
            l.setLatitude(lat);
            l.setLongitude(lon);
            l.setAltitude(alt);
            l.setAccuracy(accuracyM());
            l.setSpeed((float) (speedKmh / 3.6));
            l.setBearing((float) course);
            l.setTime(System.currentTimeMillis());
            if (Build.VERSION.SDK_INT >= 17) l.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
            lm.setTestProviderLocation(LocationManager.GPS_PROVIDER, l);
        } catch (Exception e) {
            mockOn = false;
            mockState = "interrotta: " + e.getClass().getSimpleName();
            Dbg.log("igps", "mock interrotto: " + e);
        }
    }

    /** Riga di stato per il banco prove. */
    static String status(Context c) {
        long age = ageMs();
        return String.format(Locale.ITALY,
                "iPhone GPS: %s | rete %s | host %s:%d | fix %s %.6f,%.6f ±%.0fm sat %d hdop %.1f | %.0f km/h | età %s | frasi %d fix %d errori %d ricollegamenti %d cadute %d | finta %s",
                state, wifiName(c), host, port(c), valid ? "SI" : "no", lat, lon, accuracyM(), sats, hdop, speedKmh,
                age < 0 ? "-" : (age / 1000.0) + "s", lines, fixes, badSum, reconnects, drops, mockState);
    }
}
