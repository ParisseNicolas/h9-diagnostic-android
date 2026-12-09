package app.carnet.h9diag;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final int REQ = 7;
    private static final ParcelUuid HR_UUID = ParcelUuid.fromString("0000180d-0000-1000-8000-00805f9b34fb");

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView status, scanInfo;
    private LinearLayout devices;
    private Button bScan, bStart, bStop, bShare, bCopy, bLast;
    private CheckBox cbWake;
    private EditText report;
    private BluetoothLeScanner scanner;
    private ScanCallback scanCb;
    private final HashSet<String> seen = new HashSet<>();
    private String selAddr, selName;
    private boolean waitingStop, wantScan;
    private long stopAskedAt;

    private int dp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    private TextView text(String s, int sp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setPadding(0, dp(4), 0, dp(4));
        return t;
    }

    private Button button(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        return b;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(24), dp(16), dp(24));
        sv.addView(root);
        setContentView(sv);

        root.addView(text("H9 Diagnostic", 22));
        root.addView(text("Question : la ceinture est-elle enregistrée téléphone verrouillé ?\n\n"
                + "1. Ferme dans Chrome toute page qui utilise la ceinture (une seule connexion à la fois).\n"
                + "2. Appuie sur « Chercher la ceinture » et choisis ta H9.\n"
                + "3. Appuie sur « Démarrer ». Une notification apparaît.\n"
                + "4. Verrouille le téléphone avec le bouton d'alimentation et laisse-le 10 minutes sans y toucher.\n"
                + "5. Rallume, rouvre l'application, appuie sur « Arrêter et afficher le rapport », puis « Partager le rapport ».\n\n"
                + "Essai B : recommence en cochant le wake lock partiel. Essai C : autorise en plus l'application dans les réglages de batterie.", 14));

        cbWake = new CheckBox(this);
        cbWake.setText("Wake lock partiel (garde le processeur éveillé)");
        root.addView(cbWake);

        bScan = button("1. Chercher la ceinture");
        root.addView(bScan);
        scanInfo = text("", 14);
        root.addView(scanInfo);
        devices = new LinearLayout(this);
        devices.setOrientation(LinearLayout.VERTICAL);
        root.addView(devices);

        bStart = button("2. Démarrer l'enregistrement");
        bStart.setEnabled(false);
        root.addView(bStart);
        status = text("Prêt.", 16);
        root.addView(status);
        bStop = button("3. Arrêter et afficher le rapport");
        bStop.setEnabled(false);
        root.addView(bStop);

        Button bBatt = button("Réglages d'économie de batterie (essai C)");
        root.addView(bBatt);

        report = new EditText(this);
        report.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        report.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        report.setTypeface(android.graphics.Typeface.MONOSPACE);
        report.setHint("Le rapport apparaît ici.");
        report.setMinLines(8);
        report.setGravity(android.view.Gravity.TOP);
        root.addView(report);
        bShare = button("Partager le rapport");
        bShare.setEnabled(false);
        root.addView(bShare);
        bCopy = button("Copier le rapport");
        bCopy.setEnabled(false);
        root.addView(bCopy);
        bLast = button("Afficher le dernier enregistrement du disque");
        bLast.setVisibility(new File(getFilesDir(), RecorderService.FILE).exists() ? View.VISIBLE : View.GONE);
        root.addView(bLast);

        bScan.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { wantScan = true; if (ensurePerms()) startScan(); }
        });
        bStart.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { wantScan = false; if (ensurePerms()) startRecording(); }
        });
        bStop.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { stopRecording(); }
        });
        bBatt.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); }
                catch (Exception e) { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))); }
            }
        });
        bShare.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_TEXT, report.getText().toString());
                startActivity(Intent.createChooser(i, "Partager le rapport"));
            }
        });
        bCopy.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("rapport", report.getText().toString()));
                status.setText("Rapport copié.");
            }
        });
        bLast.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { loadFromDisk(); }
        });
        ui.post(refresh);
    }

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            RecorderService.State s = RecorderService.S;
            if (s.running) {
                long el = SystemClock.elapsedRealtime() - s.startMs;
                long since = s.count > 0 ? el - s.lastMs : el;
                status.setText(String.format(Locale.FRANCE, "Enregistrement : %s\nConnexion : %s\nMesures : %d, dernière FC : %s\nSilence depuis : %.0f s",
                        Core.mmss(el), s.connected ? "active" : "en cours de reconnexion", s.count, s.lastBpm > 0 ? s.lastBpm + " bpm" : "--", since / 1000.0));
                bStop.setEnabled(true);
                bStart.setEnabled(false);
                bScan.setEnabled(false);
            } else {
                bStop.setEnabled(false);
                bScan.setEnabled(true);
                bStart.setEnabled(selAddr != null);
                if (waitingStop) {
                    if (s.finished && s.session != null) { waitingStop = false; showReport(s.session); }
                    else if (SystemClock.elapsedRealtime() - stopAskedAt > 4000) { waitingStop = false; status.setText("Arrêt non confirmé : essaie « Afficher le dernier enregistrement du disque »."); }
                }
            }
            ui.postDelayed(this, 1000);
        }
    };

    private boolean ensurePerms() {
        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.BLUETOOTH_SCAN);
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.BLUETOOTH_CONNECT);
        } else if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.POST_NOTIFICATIONS);
        if (need.isEmpty()) return true;
        requestPermissions(need.toArray(new String[0]), REQ);
        return false;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code != REQ) return;
        for (int i = 0; i < res.length; i++) {
            if (res[i] != PackageManager.PERMISSION_GRANTED && !Manifest.permission.POST_NOTIFICATIONS.equals(perms[i])) {
                status.setText("Permission refusée : l'application ne peut pas utiliser le Bluetooth. Autorise-la dans les réglages du téléphone.");
                return;
            }
        }
        if (wantScan) startScan(); else startRecording();
    }

    private void startScan() {
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
        if (ad == null || !ad.isEnabled()) { scanInfo.setText("Active le Bluetooth du téléphone, puis recommence."); return; }
        stopScan();
        devices.removeAllViews();
        seen.clear();
        scanInfo.setText("Recherche pendant 10 s...");
        scanner = ad.getBluetoothLeScanner();
        scanCb = new ScanCallback() {
            @Override
            public void onScanResult(int type, ScanResult r) {
                BluetoothDevice d = r.getDevice();
                ScanRecord rec = r.getScanRecord();
                String name = rec != null && rec.getDeviceName() != null ? rec.getDeviceName() : null;
                if (name == null) { try { name = d.getName(); } catch (SecurityException e) { name = null; } }
                boolean hr = rec != null && rec.getServiceUuids() != null && rec.getServiceUuids().contains(HR_UUID);
                boolean polar = name != null && (name.toLowerCase(Locale.ROOT).contains("polar") || name.toLowerCase(Locale.ROOT).contains("h9"));
                if (!(hr || polar) || !seen.add(d.getAddress())) return;
                addDevice(d.getAddress(), name == null ? "(sans nom)" : name, r.getRssi());
            }

            @Override
            public void onScanFailed(int code) { scanInfo.setText("Recherche impossible (code " + code + ")."); }
        };
        try {
            scanner.startScan(null, new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCb);
        } catch (Exception e) { scanInfo.setText("Recherche impossible : " + e.getClass().getSimpleName()); return; }
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                stopScan();
                if (devices.getChildCount() == 0) scanInfo.setText("Aucune ceinture trouvée. Ferme la page Chrome qui l'utilise, vérifie que la sangle est humide et portée. Sur Android 10 et 11, active aussi la localisation du téléphone.");
                else scanInfo.setText("Choisis ta ceinture :");
            }
        }, 10000);
    }

    private void stopScan() {
        try { if (scanner != null && scanCb != null) scanner.stopScan(scanCb); } catch (Exception e) { /* ignoré */ }
        scanCb = null;
    }

    private void addDevice(final String addr, final String name, int rssi) {
        Button b = button(name + "  " + addr + "  (" + rssi + " dBm)");
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                selAddr = addr; selName = name;
                scanInfo.setText("Ceinture choisie : " + name);
                bStart.setEnabled(true);
            }
        });
        devices.addView(b);
    }

    private void startRecording() {
        if (selAddr == null) { status.setText("Choisis d'abord une ceinture."); return; }
        stopScan();
        report.setText("");
        bShare.setEnabled(false);
        bCopy.setEnabled(false);
        RecorderService.S.session = null;
        RecorderService.S.finished = false;
        Intent i = new Intent(this, RecorderService.class).setAction(RecorderService.ACT_START)
                .putExtra("addr", selAddr).putExtra("name", selName).putExtra("wake", cbWake.isChecked());
        try { startForegroundService(i); } catch (Exception e) { status.setText("Démarrage impossible : " + e.getClass().getSimpleName()); return; }
        status.setText("Démarrage...");
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (!RecorderService.S.running) status.setText("Le service n'a pas démarré. Vérifie les autorisations Bluetooth et notifications dans les réglages.");
            }
        }, 3000);
    }

    private void stopRecording() {
        waitingStop = true;
        stopAskedAt = SystemClock.elapsedRealtime();
        startService(new Intent(this, RecorderService.class).setAction(RecorderService.ACT_STOP));
        status.setText("Arrêt en cours...");
    }

    private void showReport(Core.Session s) {
        report.setText(Core.report(s));
        bShare.setEnabled(true);
        bCopy.setEnabled(true);
        status.setText("Rapport prêt.");
    }

    private void loadFromDisk() {
        try {
            List<String> lines = new ArrayList<>();
            BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(new File(getFilesDir(), RecorderService.FILE)), "UTF-8"));
            String l;
            while ((l = br.readLine()) != null) lines.add(l);
            br.close();
            showReport(Core.fromLines(lines));
            status.setText("Rapport relu depuis le disque.");
        } catch (Exception e) { status.setText("Aucun enregistrement lisible."); }
    }

    @Override
    protected void onDestroy() {
        stopScan();
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
