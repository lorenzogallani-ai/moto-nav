package it.lorenzo.motonav;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Dopo un aggiornamento o un riavvio riaccende da solo il banco prove (se era acceso). */
public class Restart extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        try {
            if (Bridge.on(c)) c.startService(new Intent(c, Bridge.class));
            Dbg.log("ponte", "ripartito dopo " + i.getAction());
        } catch (Exception e) {
            Dbg.log("ponte", "ripartenza non riuscita: " + e);
        }
    }
}
