package com.agonyapp.primalegge;

import android.Manifest;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.speech.tts.TextToSpeech;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;

import java.util.Locale;

/**
 * Prima Legge — Creato da AgonyApp.
 * La parte nativa: i "sensi" del telefono diventano verbi del gioco.
 * Tutto resta sul telefono: nessun dato esce dal dispositivo.
 */
public class MainActivity extends Activity implements SensorEventListener {
    static final String CH = "prima_legge";
    static final int AWAY_BASE = 700, AWAY_MAX = 8;
    static final int REQ_MIC = 9, REQ_NOTIF = 8;

    WebView web;
    TextToSpeech tts;
    boolean ttsOk = false;
    final Handler h = new Handler(Looper.getMainLooper());

    SensorManager sm;
    Sensor acc, light;
    float gx, gy, gz = 9.8f;
    String orient = "dritto", pendingOrient = "dritto";
    long pendingSince = 0, lastShakePeak = 0, lastShake = 0;
    int shakePeaks = 0;
    float lastLux = -1;
    long lastLuxSent = 0;

    volatile boolean micWanted = false;
    volatile int micGen = 0;
    Thread micThread;

    BroadcastReceiver batt;
    int charging = -1;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
        web = new WebView(this);
        web.setBackgroundColor(0xff000000);
        setContentView(web);
        hideBars();

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(true);

        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient());
        web.loadUrl("file:///android_asset/index.html");

        tts = new TextToSpeech(this, st -> {
            if (st == TextToSpeech.SUCCESS) {
                int r = tts.setLanguage(Locale.ITALIAN);
                ttsOk = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED;
                if (!ttsOk) { tts.setLanguage(Locale.getDefault()); ttsOk = true; }
            }
        });

        sm = (SensorManager) getSystemService(SENSOR_SERVICE);
        if (sm != null) {
            acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            light = sm.getDefaultSensor(Sensor.TYPE_LIGHT);
        }
        createChannel(this);
    }

    // ---------- verso il JavaScript ----------
    void send(final String name, final String value) {
        h.post(() -> {
            if (web != null) web.evaluateJavascript("window.PL&&PL.sense('" + name + "','" + value + "')", null);
        });
    }

    void hideBars() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }

    @Override
    public void onWindowFocusChanged(boolean f) {
        super.onWindowFocusChanged(f);
        if (f) hideBars();
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
        cancelAway(this);
        if (sm != null) {
            if (acc != null) sm.registerListener(this, acc, SensorManager.SENSOR_DELAY_GAME);
            if (light != null) sm.registerListener(this, light, SensorManager.SENSOR_DELAY_NORMAL);
        }
        batt = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                int p = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                int ch = p != 0 ? 1 : 0;
                if (ch != charging) { charging = ch; send("carica", String.valueOf(ch)); }
            }
        };
        charging = -1;
        registerReceiver(batt, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (micWanted) startMic();
        web.evaluateJavascript("window.PL&&PL.onBackIn()", null);
    }

    @Override
    protected void onPause() {
        web.evaluateJavascript("window.PL&&PL.onAway()", null);
        if (sm != null) sm.unregisterListener(this);
        try { if (batt != null) unregisterReceiver(batt); } catch (Exception ignored) { }
        batt = null;
        stopMic();
        web.onPause();
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("window.PL&&PL.onBack()", null);
    }

    @Override
    protected void onDestroy() {
        micWanted = false;
        stopMic();
        if (tts != null) tts.shutdown();
        super.onDestroy();
    }

    // ---------- sensori ----------
    @Override
    public void onSensorChanged(SensorEvent e) {
        long now = SystemClock.uptimeMillis();
        if (e.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
            float x = e.values[0], y = e.values[1], z = e.values[2];
            final float a = 0.85f;
            gx = a * gx + (1 - a) * x;
            gy = a * gy + (1 - a) * y;
            gz = a * gz + (1 - a) * z;
            // scossa: picchi di accelerazione lineare
            float lx = x - gx, ly = y - gy, lz = z - gz;
            float mag = (float) Math.sqrt(lx * lx + ly * ly + lz * lz);
            if (mag > 13f) {
                if (now - lastShakePeak > 120) {
                    shakePeaks = (now - lastShakePeak < 700) ? shakePeaks + 1 : 1;
                    lastShakePeak = now;
                    if (shakePeaks >= 3 && now - lastShake > 2000) {
                        lastShake = now;
                        shakePeaks = 0;
                        send("scossa", "1");
                    }
                }
            }
            // orientamento
            String o;
            if (gz < -7.2f) o = "giu";
            else if (gy < -6.2f) o = "capovolto";
            else if (gy > 3f || gz > 3f || Math.abs(gx) > 6f) o = "dritto";
            else o = orient;
            if (!o.equals(pendingOrient)) { pendingOrient = o; pendingSince = now; }
            if (!pendingOrient.equals(orient) && now - pendingSince > 450) {
                orient = pendingOrient;
                send("orient", orient);
            }
        } else if (e.sensor.getType() == Sensor.TYPE_LIGHT) {
            float lux = e.values[0];
            boolean big = lastLux < 0 || Math.abs(lux - lastLux) > Math.max(2f, lastLux * 0.15f);
            if (big && now - lastLuxSent > 350) {
                lastLux = lux;
                lastLuxSent = now;
                send("luce", String.valueOf(Math.round(lux)));
            }
        }
    }

    @Override
    public void onAccuracyChanged(Sensor s, int a) { }

    // ---------- microfono: solo il volume, niente registrazioni ----------
    boolean hasMicPerm() {
        return Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    void startMic() {
        if ((micThread != null && micThread.isAlive()) || !hasMicPerm()) return;
        final int gen = ++micGen;
        micThread = new Thread(() -> {
            AudioRecord ar = null;
            try {
                int rate = 16000;
                int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                int size = Math.max(min, 3200);
                ar = new AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size);
                if (ar.getState() != AudioRecord.STATE_INITIALIZED) return;
                ar.startRecording();
                short[] buf = new short[1600];
                while (gen == micGen) {
                    int n = ar.read(buf, 0, buf.length);
                    if (n <= 0) continue;
                    double sum = 0;
                    for (int i = 0; i < n; i++) sum += (double) buf[i] * buf[i];
                    double rms = Math.sqrt(sum / n) / 32768.0;
                    double db = 20 * Math.log10(Math.max(rms, 1e-6)); // da -120 a 0
                    send("mic", String.valueOf(Math.round(db)));
                }
            } catch (Exception ignored) {
            } finally {
                try { if (ar != null) { ar.stop(); ar.release(); } } catch (Exception ignored) { }
            }
        });
        micThread.start();
    }

    void stopMic() {
        micGen++;
        Thread t = micThread;
        if (t != null && t.isAlive()) { try { t.join(400); } catch (InterruptedException ignored) { } }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] g) {
        if (code == REQ_MIC) {
            boolean ok = g.length > 0 && g[0] == PackageManager.PERMISSION_GRANTED;
            send("micperm", ok ? "1" : "0");
            if (ok) { micWanted = true; startMic(); }
        }
    }

    // ---------- ponte ----------
    class Bridge {
        @JavascriptInterface
        public void vibrate(String json) {
            try {
                JSONArray a = new JSONArray(json);
                long[] p = new long[a.length() + 1];
                p[0] = 0;
                for (int i = 0; i < a.length(); i++) p[i + 1] = a.getLong(i);
                Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
                if (v == null || !v.hasVibrator()) return;
                if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createWaveform(p, -1));
                else v.vibrate(p, -1);
            } catch (Exception ignored) { }
        }

        @JavascriptInterface
        public String sensors() {
            return "{\"luce\":" + (light != null) + ",\"acc\":" + (acc != null) + ",\"mic\":" + hasMicPerm() + "}";
        }

        @JavascriptInterface
        public void askMic() {
            if (hasMicPerm()) { micWanted = true; startMic(); send("micperm", "1"); return; }
            runOnUiThread(() -> requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC));
        }

        @JavascriptInterface
        public void micOn(boolean on) {
            micWanted = on && hasMicPerm();
            if (micWanted) startMic(); else stopMic();
        }

        @JavascriptInterface
        public void speak(String t, float pitch, float rate) {
            if (!ttsOk) return;
            tts.setPitch(Math.max(0.1f, pitch));
            tts.setSpeechRate(Math.max(0.3f, rate));
            tts.speak(t, TextToSpeech.QUEUE_FLUSH, null, "u" + System.nanoTime());
        }

        @JavascriptInterface
        public void stopSpeak() { if (ttsOk) tts.stop(); }

        @JavascriptInterface
        public void notify(String title, String text) {
            post(MainActivity.this, title, text, (int) (System.currentTimeMillis() % 100000));
        }

        @JavascriptInterface
        public void away(String json) { scheduleAway(MainActivity.this, json); }

        @JavascriptInterface
        public void requestNotif() {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
                runOnUiThread(() -> requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF));
        }

        @JavascriptInterface
        public void setIcon(String which) {
            try {
                PackageManager pm = getPackageManager();
                ComponentName a = new ComponentName(MainActivity.this, "com.agonyapp.primalegge.Legge");
                ComponentName b = new ComponentName(MainActivity.this, "com.agonyapp.primalegge.Mondo");
                boolean m = "mondo".equals(which);
                pm.setComponentEnabledSetting(m ? b : a, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
                pm.setComponentEnabledSetting(m ? a : b, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
            } catch (Exception ignored) { }
        }

        @JavascriptInterface
        public void exit() { runOnUiThread(() -> finishAndRemoveTask()); }
    }

    // ---------- notifiche ----------
    static void createChannel(Context c) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CH, "Il mondo", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Quello che succede mentre non guardi");
            ((NotificationManager) c.getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(ch);
        }
    }

    static void post(Context c, String title, String text, int id) {
        try {
            createChannel(c);
            Intent i = new Intent(c, MainActivity.class);
            i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notification.Builder nb = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, CH) : new Notification.Builder(c);
            nb.setSmallIcon(R.drawable.ic_stat).setContentTitle(title).setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text)).setAutoCancel(true).setContentIntent(pi);
            if (Build.VERSION.SDK_INT < 26) nb.setPriority(Notification.PRIORITY_HIGH).setDefaults(Notification.DEFAULT_ALL);
            ((NotificationManager) c.getSystemService(NOTIFICATION_SERVICE)).notify(id, nb.build());
        } catch (Exception ignored) { }
    }

    static void scheduleAway(Context c, String json) {
        try {
            cancelAway(c);
            JSONArray a = new JSONArray(json);
            AlarmManager am = (AlarmManager) c.getSystemService(ALARM_SERVICE);
            for (int i = 0; i < a.length() && i < AWAY_MAX; i++) {
                JSONArray e = a.getJSONArray(i);
                Intent it = new Intent(c, NotifReceiver.class);
                it.putExtra("t", e.getString(1));
                it.putExtra("x", e.getString(2));
                it.putExtra("id", AWAY_BASE + i);
                PendingIntent pi = PendingIntent.getBroadcast(c, AWAY_BASE + i, it, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                long at = System.currentTimeMillis() + e.getLong(0) * 1000L;
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            }
        } catch (Exception ignored) { }
    }

    static void cancelAway(Context c) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(ALARM_SERVICE);
            for (int i = 0; i < AWAY_MAX; i++) {
                Intent it = new Intent(c, NotifReceiver.class);
                PendingIntent pi = PendingIntent.getBroadcast(c, AWAY_BASE + i, it, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_NO_CREATE);
                if (pi != null) { am.cancel(pi); pi.cancel(); }
            }
        } catch (Exception ignored) { }
    }
}
