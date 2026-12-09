package app.carnet.h9diag;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;

/**
 * Service au premier plan (type connectedDevice) qui garde la connexion à la ceinture et
 * enregistre chaque mesure avec son heure, écran allumé ou éteint.
 */
public class RecorderService extends Service {
    public static final String ACT_START = "app.carnet.h9diag.START";
    public static final String ACT_STOP = "app.carnet.h9diag.STOP";
    public static final String FILE = "dernier-enregistrement.txt";

    private static final String CHANNEL = "h9rec";
    private static final int NOTIF_ID = 1;
    private static final UUID HR_SERVICE = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb");
    private static final UUID HR_MEASURE = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb");
    private static final UUID CCC = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    /** État partagé avec l'écran (même processus). */
    public static final class State {
        public volatile boolean running, connected, finished;
        public volatile int count, lastBpm;
        public volatile long startMs, lastMs;
        public volatile Core.Session session;
    }

    public static final State S = new State();

    private final Handler main = new Handler(Looper.getMainLooper());
    private BluetoothGatt gatt;
    private BluetoothDevice device;
    private PowerManager.WakeLock wake;
    private BufferedWriter out;
    private boolean screenOff;
    private long t0;

    private final BroadcastReceiver screenRx = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (i == null || i.getAction() == null) return;
            if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) ev("Écran éteint");
            else if (Intent.ACTION_SCREEN_ON.equals(i.getAction())) ev("Écran allumé");
        }
    };

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!S.running) return;
            try { if (out != null) out.flush(); } catch (IOException e) { /* ignoré */ }
            updateNotif();
            main.postDelayed(this, 5000);
        }
    };

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent == null ? null : intent.getAction();
        if (ACT_STOP.equals(a)) {
            finish(true);
            return START_NOT_STICKY;
        }
        if (S.running) return START_NOT_STICKY;
        String addr = intent == null ? null : intent.getStringExtra("addr");
        String name = intent == null ? "" : intent.getStringExtra("name");
        boolean useWake = intent != null && intent.getBooleanExtra("wake", false);
        if (addr == null) { stopSelf(); return START_NOT_STICKY; }
        try {
            startForegroundCompat();
        } catch (Exception e) {
            S.finished = true;
            stopSelf();
            return START_NOT_STICKY;
        }
        begin(addr, name == null ? "" : name, useWake);
        return START_NOT_STICKY;
    }

    private void startForegroundCompat() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Enregistrement de la ceinture", NotificationManager.IMPORTANCE_LOW));
        Notification n = buildNotif("Connexion à la ceinture");
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        else startForeground(NOTIF_ID, n);
    }

    private Notification buildNotif(String text) {
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL)
                .setContentTitle("H9 : enregistrement en cours")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setOngoing(true)
                .setContentIntent(pi)
                .build();
    }

    private void updateNotif() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(NOTIF_ID, buildNotif(S.count + " mesures, " + (S.connected ? "connectée" : "reconnexion")));
        } catch (Exception e) { /* ignoré */ }
    }

    private void begin(String addr, String name, boolean useWake) {
        t0 = SystemClock.elapsedRealtime();
        Core.Session s = new Core.Session();
        s.started = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.FRANCE).format(new Date());
        s.model = Build.MANUFACTURER + " " + Build.MODEL;
        s.android = Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")";
        s.device = name + " " + addr;
        boolean ign = false;
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        try { ign = pm.isIgnoringBatteryOptimizations(getPackageName()); } catch (Exception e) { /* ignoré */ }
        s.mode = "service au premier plan (connectedDevice), wake lock partiel : " + (useWake ? "oui" : "non") + ", exemption d'économie de batterie : " + (ign ? "oui" : "non");
        S.session = s;
        S.count = 0; S.lastBpm = 0; S.lastMs = 0; S.startMs = t0; S.connected = false; S.finished = false; S.running = true;
        try {
            out = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(new File(getFilesDir(), FILE), false), "UTF-8"));
            w(Core.headerLine(s));
        } catch (IOException e) { out = null; }
        if (useWake) {
            try {
                wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "h9diag:rec");
                wake.acquire(60L * 60L * 1000L);
            } catch (Exception e) { ev("Wake lock refusé"); }
        }
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(screenRx, f);
        ev("Départ de l'enregistrement");
        connect(addr);
        main.postDelayed(tick, 5000);
    }

    private synchronized void w(String line) {
        if (out == null) return;
        try { out.write(line); out.write('\n'); } catch (IOException e) { /* ignoré */ }
    }

    private long now() { return SystemClock.elapsedRealtime() - t0; }

    private void ev(String text) {
        long ms = now();
        Core.Session s = S.session;
        if (s != null) s.addEvent(ms, text);
        w(Core.eventLine(ms, text));
    }

    private void connect(final String addr) {
        if (!S.running) return;
        try {
            BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter ad = bm.getAdapter();
            device = ad.getRemoteDevice(addr);
            ev("Connexion en cours");
            gatt = device.connectGatt(this, false, cb, BluetoothDevice.TRANSPORT_LE);
        } catch (Exception e) {
            ev("Connexion impossible : " + e.getClass().getSimpleName());
            retry(addr);
        }
    }

    private void retry(final String addr) {
        if (!S.running) return;
        main.postDelayed(new Runnable() {
            @Override
            public void run() { connect(addr); }
        }, 2000);
    }

    private void handle(byte[] v) {
        if (!S.running) return;
        Core.Hr h = Core.parse(v);
        if (!h.ok) return;
        long ms = now();
        Core.Session s = S.session;
        if (s != null) s.addHr(ms, h.bpm, h.rr, h.contact);
        w(Core.hrLine(ms, h.bpm, h.rr, h.contact));
        S.lastBpm = h.bpm;
        S.lastMs = ms;
        S.count++;
    }

    private final BluetoothGattCallback cb = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(final BluetoothGatt g, final int status, final int newState) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                S.connected = true;
                ev("Connecté (statut " + status + ")");
                try { g.discoverServices(); } catch (Exception e) { ev("Découverte impossible : " + e.getClass().getSimpleName()); }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                S.connected = false;
                ev("Déconnecté (statut " + status + ")");
                try { g.close(); } catch (Exception e) { /* ignoré */ }
                if (S.running && device != null) {
                    final String addr = device.getAddress();
                    main.post(new Runnable() {
                        @Override
                        public void run() { retry(addr); }
                    });
                }
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            try {
                BluetoothGattService svc = g.getService(HR_SERVICE);
                BluetoothGattCharacteristic ch = svc == null ? null : svc.getCharacteristic(HR_MEASURE);
                if (ch == null) { ev("Service de FC introuvable (statut " + status + ")"); return; }
                g.setCharacteristicNotification(ch, true);
                BluetoothGattDescriptor d = ch.getDescriptor(CCC);
                d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                g.writeDescriptor(d);
            } catch (Exception e) {
                ev("Abonnement impossible : " + e.getClass().getSimpleName());
            }
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            ev("Notifications activées (statut " + status + ")");
        }

        // Android 13 et plus
        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic ch, byte[] value) {
            handle(value);
        }

        // Android 12 et moins
        @Override
        @SuppressWarnings("deprecation")
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic ch) {
            handle(ch.getValue());
        }
    };

    private void finish(boolean clean) {
        if (!S.running) { stopSelf(); return; }
        S.running = false;
        main.removeCallbacksAndMessages(null);
        try { if (gatt != null) { gatt.disconnect(); gatt.close(); } } catch (Exception e) { /* ignoré */ }
        gatt = null;
        try { unregisterReceiver(screenRx); } catch (Exception e) { /* ignoré */ }
        try { if (wake != null && wake.isHeld()) wake.release(); } catch (Exception e) { /* ignoré */ }
        long ms = now();
        Core.Session s = S.session;
        if (s != null) s.stop(ms, clean);
        w(Core.stopLine(ms, clean));
        try { if (out != null) { out.flush(); out.close(); } } catch (IOException e) { /* ignoré */ }
        out = null;
        S.connected = false;
        S.finished = true;
        stopForeground(true);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        if (S.running) {
            ev("Service détruit par le système");
            finish(false);
        }
        super.onDestroy();
    }
}
