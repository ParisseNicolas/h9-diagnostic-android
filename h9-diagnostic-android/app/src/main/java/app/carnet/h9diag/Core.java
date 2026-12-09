package app.carnet.h9diag;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Logique pure (sans API Android) : lecture d'une mesure de FC Bluetooth, journal d'une session,
 * analyse des silences et texte du rapport. Testable avec un simple JDK.
 */
public final class Core {
    private Core() {}

    /** Seuil au-delà duquel l'absence de mesure compte comme un silence (JUGEMENT : la H9 envoie environ 1 mesure par s). */
    public static final long GAP_MS = 3000;
    /** Durée minimale d'écran éteint pour conclure (JUGEMENT). */
    public static final long MIN_OFF_MS = 60000;

    public static final class Hr {
        public final boolean ok;
        public final int bpm, rr, contact;

        Hr(boolean ok, int bpm, int rr, int contact) {
            this.ok = ok; this.bpm = bpm; this.rr = rr; this.contact = contact;
        }
    }

    /** Mesure de FC du profil Bluetooth standard (caractéristique 0x2A37). contact : 1 oui, 0 non, -1 non géré. */
    public static Hr parse(byte[] v) {
        Hr bad = new Hr(false, 0, 0, -1);
        if (v == null || v.length < 2) return bad;
        int flags = v[0] & 0xFF, i, bpm;
        if ((flags & 1) != 0) {
            if (v.length < 3) return bad;
            bpm = (v[1] & 0xFF) | ((v[2] & 0xFF) << 8);
            i = 3;
        } else {
            bpm = v[1] & 0xFF;
            i = 2;
        }
        if ((flags & 8) != 0) i += 2;
        int rr = 0;
        if ((flags & 16) != 0) for (; i + 1 < v.length; i += 2) rr++;
        int contact = ((flags & 4) != 0) ? (((flags & 2) != 0) ? 1 : 0) : -1;
        return new Hr(bpm >= 30 && bpm <= 250, bpm, rr, contact);
    }

    public static final class Session {
        public String started = "", model = "", android = "", mode = "", device = "";
        public long durMs;
        public boolean stopped, cleanStop;
        private final ArrayList<long[]> notifs = new ArrayList<>();
        private final ArrayList<Object[]> events = new ArrayList<>();

        public synchronized void addHr(long ms, int bpm, int rr, int contact) {
            notifs.add(new long[] {ms, bpm, rr, contact});
            if (!stopped && ms > durMs) durMs = ms;
        }

        public synchronized void addEvent(long ms, String text) {
            events.add(new Object[] {ms, text});
            if (!stopped && ms > durMs) durMs = ms;
        }

        public synchronized void stop(long ms, boolean clean) {
            stopped = true;
            cleanStop = clean;
            durMs = Math.max(0, ms);
        }

        public synchronized int count() { return notifs.size(); }

        synchronized List<long[]> notifsCopy() { return new ArrayList<>(notifs); }

        synchronized List<Object[]> eventsCopy() { return new ArrayList<>(events); }
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace('|', '/').replace('\n', ' ');
    }

    public static String headerLine(Session s) {
        return "H|" + clean(s.started) + "|" + clean(s.model) + "|" + clean(s.android) + "|" + clean(s.mode) + "|" + clean(s.device);
    }

    public static String hrLine(long ms, int bpm, int rr, int contact) {
        return "N|" + ms + "|" + bpm + "|" + rr + "|" + contact;
    }

    public static String eventLine(long ms, String text) {
        return "E|" + ms + "|" + clean(text);
    }

    public static String stopLine(long ms, boolean clean) {
        return "X|" + ms + "|" + (clean ? "1" : "0");
    }

    /** Relit une session enregistrée sur disque (utile si le système a tué le processus). */
    public static Session fromLines(List<String> lines) {
        Session s = new Session();
        long last = 0;
        for (String line : lines) {
            String[] p = line.split("\\|", -1);
            try {
                if (p[0].equals("H") && p.length >= 6) {
                    s.started = p[1]; s.model = p[2]; s.android = p[3]; s.mode = p[4]; s.device = p[5];
                } else if (p[0].equals("N") && p.length >= 5) {
                    long ms = Long.parseLong(p[1]);
                    s.addHr(ms, Integer.parseInt(p[2]), Integer.parseInt(p[3]), Integer.parseInt(p[4]));
                    last = Math.max(last, ms);
                } else if (p[0].equals("E") && p.length >= 3) {
                    long ms = Long.parseLong(p[1]);
                    s.addEvent(ms, p[2]);
                    last = Math.max(last, ms);
                } else if (p[0].equals("X") && p.length >= 3) {
                    s.stop(Long.parseLong(p[1]), p[2].equals("1"));
                }
            } catch (NumberFormatException e) {
                // ligne tronquée par une coupure brutale : ignorée
            }
        }
        if (!s.stopped) s.durMs = last;
        return s;
    }

    static String mmss(long ms) {
        long s = Math.max(0, Math.round(ms / 1000.0));
        return (s / 60) + ":" + (s % 60 < 10 ? "0" : "") + (s % 60);
    }

    private static String f1(double v) { return String.format(Locale.FRANCE, "%.1f", v); }

    private static long overlap(long a0, long a1, long b0, long b1) { return Math.max(0, Math.min(a1, b1) - Math.max(a0, b0)); }

    /** Rapport texte, prêt à être copié ou partagé. */
    public static String report(Session s) {
        List<long[]> n = s.notifsCopy();
        List<Object[]> ev = s.eventsCopy();
        long dur = s.durMs;
        StringBuilder r = new StringBuilder();
        r.append("DIAGNOSTIC H9 EN ARRIERE-PLAN (application Android)\n");
        r.append("Départ : ").append(s.started).append("\n");
        r.append("Téléphone : ").append(s.model).append(", Android ").append(s.android).append("\n");
        r.append("Mode : ").append(s.mode).append("\n");
        r.append("Ceinture : ").append(s.device).append("\n");
        r.append("Durée : ").append(mmss(dur)).append(s.cleanStop ? " (arrêt propre)" : s.stopped ? " (service arrêté par le système)" : " (enregistrement interrompu sans arrêt propre : le processus a été tué)").append("\n");

        // écran éteint
        List<long[]> off = new ArrayList<>();
        long open = -1;
        for (Object[] e : ev) {
            long t = (Long) e[0];
            String tx = (String) e[1];
            if (tx.startsWith("Écran éteint")) { if (open < 0) open = t; }
            else if (tx.startsWith("Écran allumé") && open >= 0) { off.add(new long[] {open, t}); open = -1; }
        }
        if (open >= 0) off.add(new long[] {open, Math.max(open, dur)});
        long offTotal = 0;
        for (long[] o : off) offTotal += o[1] - o[0];

        // silences à partir de la première mesure
        List<long[]> gaps = new ArrayList<>();
        long first = n.isEmpty() ? 0 : n.get(0)[0];
        long prev = first, longest = 0, silent = 0;
        for (int i = 1; i < n.size(); i++) {
            long t = n.get(i)[0], d = t - prev;
            if (d > GAP_MS) { gaps.add(new long[] {prev, d}); silent += d; }
            longest = Math.max(longest, d);
            prev = t;
        }
        if (!n.isEmpty() && dur - prev > GAP_MS) { gaps.add(new long[] {prev, dur - prev}); silent += dur - prev; longest = Math.max(longest, dur - prev); }
        long active = n.isEmpty() ? 0 : Math.max(1, dur - first);

        r.append("Mesures reçues : ").append(n.size());
        if (!n.isEmpty()) r.append(" (").append(f1(n.size() * 1000.0 / active)).append(" par s depuis la première mesure, à ").append(mmss(first)).append(")");
        r.append("\n");
        r.append("Écran éteint : ").append(off.size()).append(" période(s), total ").append(mmss(offTotal)).append("\n");

        long offGot = 0, silentOff = 0;
        for (long[] x : n) for (long[] o : off) if (x[0] >= o[0] && x[0] < o[1]) { offGot++; break; }
        for (long[] g : gaps) for (long[] o : off) silentOff += overlap(g[0], g[0] + g[1], o[0], o[1]);
        if (offTotal > 0) r.append("Mesures reçues écran éteint : ").append(offGot).append(" (attendu environ ").append(Math.round(offTotal / 1000.0)).append(")\n");

        r.append("Plus long silence : ").append(f1(longest / 1000.0)).append(" s\n");
        r.append("Silences de plus de ").append(GAP_MS / 1000).append(" s : ").append(gaps.size());
        if (!gaps.isEmpty()) {
            r.append(" (total ").append(mmss(silent)).append(")\n");
            for (int i = 0; i < gaps.size() && i < 20; i++) r.append("  à ").append(mmss(gaps.get(i)[0])).append(" pendant ").append(f1(gaps.get(i)[1] / 1000.0)).append(" s\n");
            if (gaps.size() > 20) r.append("  ... ").append(gaps.size() - 20).append(" autres\n");
        } else r.append("\n");
        double cover = active > 0 ? 100.0 * (active - silent) / active : 0;
        r.append("Couverture (temps moins silences) : ").append(f1(cover)).append(" %\n");

        int disc = 0, conn = 0;
        for (Object[] e : ev) {
            String tx = (String) e[1];
            if (tx.startsWith("Déconnecté")) disc++;
            if (tx.startsWith("Notifications activées")) conn++;
        }
        r.append("Déconnexions : ").append(disc).append(", activations de notifications : ").append(conn).append("\n");

        int minutes = (int) Math.ceil(dur / 60000.0);
        r.append("Mesures par minute :");
        for (int m = 0; m < minutes; m++) {
            int c = 0;
            for (long[] x : n) if (x[0] >= m * 60000L && x[0] < (m + 1) * 60000L) c++;
            r.append(' ').append(c);
        }
        r.append("\n\nConclusion (JUGEMENT, seuils : silence au-delà de 3 s, écran éteint au moins 60 s, couverture 90 %) :\n");
        if (n.isEmpty()) r.append("Aucune mesure reçue : la connexion n'a jamais abouti. Voir le journal.\n");
        else if (offTotal < MIN_OFF_MS) r.append("Essai non concluant : l'écran n'est resté éteint que ").append(mmss(offTotal)).append(". Refais l'essai en verrouillant le téléphone au moins 1 minute.\n");
        else {
            double coverOff = 100.0 * (offTotal - silentOff) / offTotal;
            if (!s.cleanStop && !s.stopped) r.append("Le processus a été tué par le système : le service n'a pas survécu (dernière donnée à ").append(mmss(dur)).append(").\n");
            else if (coverOff >= 90) r.append("Réception continue écran éteint (").append(f1(coverOff)).append(" % de couverture) : le service au premier plan tient sur ce téléphone.\n");
            else if (disc > 0) r.append("Déconnexions pendant l'essai (").append(disc).append(") et couverture écran éteint de ").append(f1(coverOff)).append(" % : la ceinture a été perdue. Voir le journal.\n");
            else r.append("Mesures manquantes écran éteint (").append(f1(coverOff)).append(" % de couverture) sans déconnexion : le système suspend la réception. Refais l'essai avec le wake lock partiel, puis avec l'exemption d'économie de batterie.\n");
        }

        r.append("\nJournal :\n");
        int shown = 0;
        for (Object[] e : ev) {
            if (shown++ >= 120) { r.append("  ...\n"); break; }
            r.append("  ").append(mmss((Long) e[0])).append("  ").append((String) e[1]).append("\n");
        }
        return r.toString();
    }
}
