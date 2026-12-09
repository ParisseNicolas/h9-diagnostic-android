# H9 Diagnostic (Android)

Mini application de test. Question posée : la ceinture Polar H9 reste-t-elle enregistrée quand le
téléphone est verrouillé ? Un service au premier plan garde la connexion et note chaque mesure avec son
heure. À la fin, un rapport indique les silences, les déconnexions et une conclusion.

Aucune donnée n'est envoyée ni conservée hors du téléphone (un seul fichier local, remplacé à chaque essai).
L'application ne contient aucune donnée personnelle : le dépôt GitHub peut rester public.

## Obtenir l'APK (compilation par GitHub)

1. Copie le contenu de ce dossier à la racine d'un dépôt GitHub (le dossier `h9-diagnostic-android` et le
   fichier `.github/workflows/build-h9-diag.yml`). Un nouveau dépôt convient.
2. Onglet **Actions**, choisis « Compiler l'APK H9 Diagnostic », puis **Run workflow**.
3. Quand l'exécution est verte, ouvre-la et télécharge l'artefact **h9-diagnostic-apk** (un zip qui contient
   `app-debug.apk`).
4. Copie l'APK sur le téléphone et ouvre-le. Autorise l'installation d'applications inconnues pour ton
   navigateur ou ton gestionnaire de fichiers. Android peut afficher un avertissement : l'APK est signé avec
   la clé de debug, ce qui est normal pour un test.

## Faire l'essai (10 minutes, trois fois)

Avant chaque essai : ferme dans Chrome toute page qui utilise la ceinture. La ceinture n'accepte qu'une
connexion à la fois.

- **Essai A** : « Chercher la ceinture », choisis ta H9, « Démarrer », verrouille le téléphone 10 minutes
  sans y toucher, rallume, « Arrêter et afficher le rapport », « Partager le rapport ».
- **Essai B** : même chose en cochant « Wake lock partiel ».
- **Essai C** : même chose en cochant « Wake lock partiel » et après avoir autorisé l'application dans les
  réglages d'économie de batterie (bouton prévu à l'écran).

Si le système tue l'application pendant l'essai, rouvre-la et appuie sur « Afficher le dernier
enregistrement du disque » : le rapport est reconstruit à partir de ce qui a été noté.

## Ce qui est vérifié, et ce qui ne l'est pas

Vérifié : compilation du code contre l'API Android 34 (javac), lecture des mesures de FC, calcul des
silences, rapport et relecture sur disque (21 contrôles, `tests/CoreCheck.java`).

Non vérifié : compilation Gradle complète (premier essai sur GitHub), exécution sur un téléphone, comportement
réel sur ton modèle. Les seuils des conclusions (silence au-delà de 3 s, écran éteint au moins 60 s,
couverture de 90 %) sont un jugement.

## Contenu

- `app/src/main/java/app/carnet/h9diag/Core.java` : logique pure (lecture, analyse, rapport).
- `RecorderService.java` : service au premier plan de type `connectedDevice`, connexion BLE, reconnexion
  automatique, enregistrement sur disque.
- `MainActivity.java` : écran (recherche, démarrage, arrêt, rapport à copier ou partager).
- Aucune bibliothèque externe : seulement le plugin Android Gradle 8.5.2 et Gradle 8.7.
