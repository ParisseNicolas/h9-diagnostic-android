package app.carnet.h9diag;

import java.util.ArrayList;
import java.util.List;

/** Contrôles de la logique pure. Lancer : javac -d out app/src/main/java/app/carnet/h9diag/Core.java tests/CoreCheck.java && java -cp out app.carnet.h9diag.CoreCheck */
public class CoreCheck {
    static int ok = 0;

    static void check(String name, boolean c) {
        System.out.println((c ? "OK  " : "ECHEC ") + name);
        if (!c) throw new AssertionError(name);
        ok++;
    }

    static Core.Session base() {
        Core.Session s = new Core.Session();
        s.started = "2026-12-08 10:00:00"; s.model = "TEST Telephone"; s.android = "10 (API 29)"; s.mode = "service au premier plan, wake lock partiel : non"; s.device = "Polar H9 TEST";
        return s;
    }

    public static void main(String[] a) {
        // ---- lecture des mesures
        Core.Hr h = Core.parse(new byte[] {0x10, 72, 0, 4, 0, 4});
        check("8 bits + 2 intervalles RR : 72 bpm, rr=2, contact inconnu", h.ok && h.bpm == 72 && h.rr == 2 && h.contact == -1);
        h = Core.parse(new byte[] {0x11, (byte) 0x2C, 0x01});
        check("16 bits : 0x012C = 300 bpm, hors plage donc rejeté", !h.ok && h.bpm == 300);
        h = Core.parse(new byte[] {0x17, (byte) 150, 0, 0x55, 0x01, 0x55, 0x01});
        check("16 bits 150 bpm + 2 RR + contact détecté", h.ok && h.bpm == 150 && h.rr == 2 && h.contact == 1);
        h = Core.parse(new byte[] {0x04, 80});
        check("contact pris en charge mais non détecté", h.ok && h.contact == 0);
        h = Core.parse(new byte[] {0x18, 90, 0x10, 0x00, 0x00, 0x04});
        check("énergie dépensée sautée (2 octets) puis 1 RR", h.ok && h.bpm == 90 && h.rr == 1);
        check("valeur trop courte rejetée", !Core.parse(new byte[] {0x00}).ok && !Core.parse(null).ok && !Core.parse(new byte[] {0x01, 70}).ok);
        check("bpm 20 rejeté, 30 accepté", !Core.parse(new byte[] {0x00, 20}).ok && Core.parse(new byte[] {0x00, 30}).ok);

        // ---- A : réception continue écran éteint (10 min, écran éteint de 1:00 à 8:00)
        Core.Session s = base();
        s.addEvent(0, "Départ de l'enregistrement");
        s.addEvent(60000, "Écran éteint");
        for (int i = 0; i < 600; i++) s.addHr(3000 + i * 1000L + (i % 7 == 0 ? 600 : 0), 120, 1, 1);
        s.addEvent(480000, "Écran allumé");
        s.stop(600000, true);
        String r = Core.report(s);
        System.out.println(r);
        check("A : conclusion réception continue", r.contains("Réception continue écran éteint") && r.contains("100,0 % de couverture"));
        check("A : 600 mesures, écran éteint 7:00, aucun silence", r.contains("Mesures reçues : 600") && r.contains("total 7:00") && r.contains("Silences de plus de 3 s : 0"));
        check("A : mesures écran éteint = 420 (1:00 à 8:00)", r.contains("Mesures reçues écran éteint : 420 (attendu environ 420)"));

        // ---- B : rien écran éteint de 2:00 à 8:00, sans déconnexion
        s = base();
        s.addEvent(60000, "Écran éteint");
        for (int i = 0; i < 600; i++) {
            long t = 3000 + i * 1000L;
            if (t >= 120000 && t < 480000) continue;
            s.addHr(t, 118, 1, 1);
        }
        s.addEvent(480000, "Écran allumé");
        s.stop(600000, true);
        r = Core.report(s);
        check("B : silence détecté de 2:00 à 8:00 (360 s)", r.contains("Silences de plus de 3 s : 1") && r.contains("pendant 360,0 s") || r.contains("pendant 361,0 s"));
        check("B : conclusion mesures manquantes sans déconnexion", r.contains("Mesures manquantes écran éteint") && r.contains("sans déconnexion"));
        // couverture écran éteint : écran éteint 1:00-8:00 = 420 s, silence dans l'écran éteint ~ 360 s => environ 14 %
        check("B : couverture écran éteint proche de 14 %", r.contains("14,") || r.contains("13,"));

        // ---- C : déconnexion pendant l'essai
        s = base();
        s.addEvent(60000, "Écran éteint");
        for (int i = 0; i < 600; i++) { long t = 3000 + i * 1000L; if (t >= 120000 && t < 480000) continue; s.addHr(t, 118, 1, 1); }
        s.addEvent(125000, "Déconnecté (statut 8)");
        s.addEvent(480000, "Écran allumé");
        s.stop(600000, true);
        r = Core.report(s);
        check("C : conclusion déconnexions", r.contains("Déconnexions pendant l'essai (1)") && r.contains("Déconnexions : 1"));

        // ---- D : écran éteint trop court
        s = base();
        s.addEvent(60000, "Écran éteint");
        for (int i = 0; i < 100; i++) s.addHr(3000 + i * 1000L, 118, 1, 1);
        s.addEvent(90000, "Écran allumé");
        s.stop(100000, true);
        r = Core.report(s);
        check("D : essai non concluant (écran éteint 0:30)", r.contains("Essai non concluant") && r.contains("0:30"));

        // ---- E : aucune mesure
        s = base();
        s.addEvent(0, "Connexion en cours");
        s.stop(30000, true);
        check("E : aucune mesure", Core.report(s).contains("Aucune mesure reçue"));

        // ---- F : sauvegarde disque et relecture, avec et sans arrêt propre, ligne tronquée
        s = base();
        List<String> lines = new ArrayList<>();
        lines.add(Core.headerLine(s));
        lines.add(Core.eventLine(60000, "Écran éteint"));
        for (int i = 0; i < 400; i++) lines.add(Core.hrLine(3000 + i * 1000L, 121, 1, 1));
        lines.add("N|404000|12");   // ligne tronquée par une coupure brutale
        Core.Session back = Core.fromLines(lines);
        r = Core.report(back);
        check("F : relecture sans arrêt propre : durée = dernière donnée (6:42), processus tué", r.contains("Durée : 6:42") && r.contains("processus a été tué"));
        check("F : 400 mesures relues, ligne tronquée ignorée", back.count() == 400 && r.contains("Mesures reçues : 400"));
        lines.remove(lines.size() - 1);
        lines.add(Core.stopLine(500000, false));
        check("F : service arrêté par le système signalé", Core.report(Core.fromLines(lines)).contains("service arrêté par le système"));
        lines.set(lines.size() - 1, Core.stopLine(500000, true));
        check("F : arrêt propre signalé", Core.report(Core.fromLines(lines)).contains("(arrêt propre)"));
        check("barres verticales neutralisées dans le fichier", Core.eventLine(1, "a|b").equals("E|1|a/b"));
        System.out.println("\n" + ok + " contrôles OK");
    }
}
