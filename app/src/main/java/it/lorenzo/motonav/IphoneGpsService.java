package it.lorenzo.motonav;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/** Tiene vivo il collegamento con il GPS dell'iPhone anche a schermo spento. */
public class IphoneGpsService extends Service {

    private PowerManager.WakeLock cpu;
    private WifiManager.WifiLock wifi;

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        startForeground(12, note());
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (cpu == null) {
                cpu = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "motonav:igps");
                cpu.acquire();
            }
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wifi == null) {
                wifi = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "motonav:igps");
                wifi.acquire();
            }
        } catch (Exception e) {
            Dbg.log("igps", "blocchi non presi: " + e);
        }
        IphoneGps.start(this);
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        IphoneGps.stop(this);
        try {
            if (cpu != null && cpu.isHeld()) cpu.release();
            if (wifi != null && wifi.isHeld()) wifi.release();
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }

    private Notification note() {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel("igps", "GPS dall'iPhone", NotificationManager.IMPORTANCE_LOW);
            if (nm != null) nm.createNotificationChannel(ch);
            b = new Notification.Builder(this, "igps");
        } else {
            b = new Notification.Builder(this).setPriority(Notification.PRIORITY_MIN);
        }
        PendingIntent pi = PendingIntent.getActivity(this, 12, new Intent(this, IphoneGpsActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        return b.setContentTitle("GPS dall'iPhone attivo")
                .setContentText("Tocca per vedere lo stato")
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }
}
