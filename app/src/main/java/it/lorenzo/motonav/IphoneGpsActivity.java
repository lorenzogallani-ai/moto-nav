package it.lorenzo.motonav;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/** Prova del GPS dall'iPhone: stato del collegamento, posizione, precisione, età del dato. */
public class IphoneGpsActivity extends Activity {

    private TextView big, info, startBtn, mockBtn;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            show();
            h.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        root.setPadding(dp(8), dp(4), dp(8), dp(6));

        TextView title = new TextView(this);
        title.setText("GPS dall'iPhone · prova");
        title.setTextColor(0xFFFF8C00);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setGravity(Gravity.CENTER);
        root.addView(title, new LinearLayout.LayoutParams(-1, -2));

        big = new TextView(this);
        big.setTextColor(Color.WHITE);
        big.setTypeface(Typeface.DEFAULT_BOLD);
        big.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        big.setGravity(Gravity.CENTER);
        root.addView(big, new LinearLayout.LayoutParams(-1, -2));

        info = new TextView(this);
        info.setTextColor(0xFFCCCCCC);
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        info.setPadding(dp(2), dp(4), dp(2), dp(4));
        root.addView(info, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        startBtn = btn("AVVIA", 0xFF1E7D3A);
        mockBtn = btn("USA PER LE APP", 0xFF33475B);
        TextView more = btn("⚙", 0xFF262626);
        row.addView(startBtn, new LinearLayout.LayoutParams(0, dp(52), 1f));
        row.addView(mockBtn, new LinearLayout.LayoutParams(0, dp(52), 1.3f));
        row.addView(more, new LinearLayout.LayoutParams(dp(52), dp(52)));
        root.addView(row, new LinearLayout.LayoutParams(-1, -2));

        startBtn.setOnClickListener(v -> {
            if (IphoneGps.isRunning()) stopService(new Intent(this, IphoneGpsService.class));
            else startService(new Intent(this, IphoneGpsService.class));
        });
        mockBtn.setOnClickListener(v -> {
            if (IphoneGps.mockOn) IphoneGps.setMock(this, false);
            else if (!IphoneGps.setMock(this, true)) mockHelp();
        });
        more.setOnClickListener(v -> options());
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        h.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        h.removeCallbacks(tick);
    }

    private void show() {
        boolean run = IphoneGps.isRunning();
        long age = IphoneGps.ageMs();
        boolean fresh = IphoneGps.valid && age >= 0 && age < 3000;
        if (!run) {
            big.setText("Spento");
            big.setTextColor(0xFF999999);
        } else if (fresh) {
            big.setText(String.format(Locale.ITALY, "OK  ±%.0f m · %.0f km/h", IphoneGps.accuracyM(), IphoneGps.speedKmh));
            big.setTextColor(0xFF3CCF7A);
        } else {
            big.setText(IphoneGps.lines > 0 ? "Collegato, aspetto la posizione" : "Cerco l'iPhone…");
            big.setTextColor(0xFFFFC62E);
        }
        startBtn.setText(run ? "FERMA" : "AVVIA");
        ((GradientDrawable) startBtn.getBackground()).setColor(run ? 0xFF7D1E1E : 0xFF1E7D3A);
        mockBtn.setText(IphoneGps.mockOn ? "APP: iPHONE ✓" : "USA PER LE APP");
        ((GradientDrawable) mockBtn.getBackground()).setColor(IphoneGps.mockOn ? 0xFF1E5D7D : 0xFF33475B);

        info.setText(String.format(Locale.ITALY,
                "Wi-Fi: %s\n%s\nPosizione: %.6f, %.6f\nSatelliti %d · HDOP %.1f · quota %.0f m\nUltimo dato: %s · frasi %d · posizioni %d\nRicollegamenti %d · cadute %d · errori %d\nPosizione per le altre app: %s",
                IphoneGps.wifiName(this), IphoneGps.state, IphoneGps.lat, IphoneGps.lon,
                IphoneGps.sats, IphoneGps.hdop, IphoneGps.alt,
                age < 0 ? "mai" : String.format(Locale.ITALY, "%.1f s fa", age / 1000.0),
                IphoneGps.lines, IphoneGps.fixes, IphoneGps.reconnects, IphoneGps.drops, IphoneGps.badSum,
                IphoneGps.mockState));
    }

    private void options() {
        String[] items = {"Indirizzo iPhone: " + IphoneGps.findHost(this),
                "Porta: " + IphoneGps.port(this),
                "Impostazioni Wi-Fi",
                "Opzioni sviluppatore (posizione fittizia)",
                "Come si usa"};
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setItems(items, (d, w) -> {
                    if (w == 0) ask("Indirizzo iPhone (vuoto = automatico)", "igHost", false);
                    else if (w == 1) ask("Porta (GPS2IP: 11123)", "igPort", true);
                    else if (w == 2) open(Settings.ACTION_WIFI_SETTINGS);
                    else if (w == 3) open(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
                    else howTo();
                }).show();
    }

    private void ask(String t, String key, boolean number) {
        final EditText e = new EditText(this);
        e.setInputType(number ? InputType.TYPE_CLASS_NUMBER : InputType.TYPE_CLASS_TEXT);
        if (number) e.setText(String.valueOf(IphoneGps.port(this)));
        else e.setText(getSharedPreferences("motonav", MODE_PRIVATE).getString("igHost", ""));
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(t).setView(e)
                .setPositiveButton("Salva", (d, w) -> {
                    String v = e.getText().toString().trim();
                    if (number) {
                        try {
                            getSharedPreferences("motonav", MODE_PRIVATE).edit().putInt(key, Integer.parseInt(v)).apply();
                        } catch (Exception ignored) {
                        }
                    } else getSharedPreferences("motonav", MODE_PRIVATE).edit().putString(key, v).apply();
                })
                .setNegativeButton("Annulla", null).show();
    }

    private void open(String action) {
        try {
            startActivity(new Intent(action));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        }
    }

    private void mockHelp() {
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Serve un permesso")
                .setMessage("Per far usare il GPS dell'iPhone anche a OsmAnd:\n\n1. Impostazioni → Info sul telefono → tocca 7 volte \"Numero build\".\n2. Opzioni sviluppatore → \"Seleziona app per posizione fittizia\" → MotoNav.\n3. Torna qui e premi di nuovo USA PER LE APP.")
                .setPositiveButton("Apri Opzioni sviluppatore", (d, w) -> open(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                .setNegativeButton("Chiudi", null).show();
    }

    private void howTo() {
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Come si usa")
                .setMessage("iPhone:\n1. Apri GPS2IP Lite, scegli Connection Method: Socket (porta 11123) e attivalo.\n2. Attiva Hotspot personale.\n\nOrologio:\n3. Collegati in Wi-Fi all'hotspot dell'iPhone.\n4. Qui premi AVVIA: in pochi secondi diventa verde.\n\nPuoi bloccare l'iPhone e metterlo in tasca: la prova continua.")
                .setPositiveButton("OK", null).show();
    }

    private TextView btn(String t, int color) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextColor(Color.WHITE);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        v.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(10));
        v.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        v.setLayoutParams(lp);
        return v;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
