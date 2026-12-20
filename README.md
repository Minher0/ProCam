# ProCam

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="branding/svg/procam-horizontal-dark.svg">
  <img alt="ProCam" src="branding/svg/procam-horizontal.svg" width="360">
</picture>

Appareil photo Android avec mode **Pro** (ISO, vitesse, balance des blancs, mise au point, correction d'exposition), capture **JPEG**, **RAW (DNG)** ou **RAW + JPEG**, et **vidéo** jusqu'en 4K, en automatique ou en **Vidéo Pro**, avec stabilisation **OIS/EIS**.

| Photo | Pro · ISO | Pro · manuel complet | Format |
|---|---|---|---|
| ![](app/screenshots/01_photo.png) | ![](app/screenshots/02_pro_iso_dial.png) | ![](app/screenshots/03_pro_manual_shutter.png) | ![](app/screenshots/05_format_menu.png) |

| Vidéo | Vidéo Pro en cours | Format vidéo | Stabilisation |
|---|---|---|---|
| ![](app/screenshots/15_video.png) | ![](app/screenshots/16_pro_video_recording.png) | ![](app/screenshots/17_video_format_menu.png) | ![](app/screenshots/18_stabilization_fr.png) |

| Format d'image et mégapixels | Ralenti |
|---|---|
| ![](app/screenshots/19_photo_ratio_fr.png) | ![](app/screenshots/20_slow_motion_fr.png) |

| Galerie | Visionneuse et infos | Vérification de l'exposition | Focus peaking |
|---|---|---|---|
| ![](app/screenshots/09_gallery_grid.png) | ![](app/screenshots/11_viewer_info.png) | ![](app/screenshots/13_exposure_check.png) | ![](app/screenshots/14_focus_peaking.png) |

*Captures générées par `ScreenshotTest` (Robolectric) ; des images peintes remplacent le flux caméra et les photos.*

## Fonctions

- **Formats** : JPEG, RAW (DNG via `DngCreator`, avec la carte de vignettage quand le capteur la fournit) ou les deux, du même déclenchement et avec le même nom de base. Si l'objectif ne fournit pas de RAW, l'app le dit et enregistre en JPEG.
- **Mode Pro** :
  - ISO et vitesse (1/8000 s à 30 s, par 1/3 IL), chacun en manuel ou en auto ;
  - **priorité ISO / priorité vitesse** : quand une seule valeur est manuelle, l'autre est calculée par un posemètre logiciel pondéré au centre, ce que Camera2 ne propose pas nativement ;
  - en manuel complet, la puce EV devient un **posemètre** (écart en IL par rapport au gris moyen) ;
  - balance des blancs en **Kelvin** (2000 à 10000 K), calculée à partir des matrices de couleur du capteur (modèle DNG), avec des préréglages sur les appareils qui ne permettent pas le réglage manuel ;
  - mise au point manuelle en mètres (∞ à la distance minimale) ;
  - correction d'exposition par 1/3 IL.
- **Vidéo** (modes **Vidéo** et **Vidéo Pro**) :
  - 720p, 1080p ou 4K ; 16:9, 4:3 ou 1:1 ; 24, 25, 30 ou 60 i/s ; H.264 ou H.265. Les combinaisons que le capteur (sa durée d'image minimale pour chaque taille) ou l'encodeur ne savent pas faire sont grisées, et un choix impossible est ramené au plus proche ;
  - **60 i/s et ralenti par le mode haute vitesse** (mode Vidéo) : quand le téléphone ne donne 60 i/s qu'en haute vitesse, la caméra tourne à 120 i/s et une passe OpenGL ne transmet qu'une image sur deux à l'encodeur, avec ses horodatages (vrai 60 i/s, avec le son) ; ralenti ×4 (120 i/s) ou ×8 (240 i/s), lu à 30 i/s, sans son. Exposition et mise au point automatiques, imposées par Android à ces cadences ;
  - quand l'exposition automatique du téléphone ne suit pas la cadence choisie (certains la plafonnent à 30 i/s), ProCam mesure la lumière et règle ISO et vitesse lui-même (vitesse à 1/(2 × cadence)) ;
  - en Vidéo Pro, les mêmes réglages manuels qu'en photo (ISO, vitesse, balance des blancs, mise au point avec focus peaking), réglables pendant l'enregistrement ; la vitesse s'arrête à 1/cadence (une image ne peut pas durer plus longtemps) ;
  - cadence constante, mise au point continue adaptée à la vidéo, son stéréo AAC 48 kHz (le micro est demandé à la première ouverture d'un mode vidéo ; sans lui, la vidéo est muette et l'app le dit) ;
  - l'enregistrement démarre sans couper le viseur (surface d'encodage persistante), compteur rouge en haut de l'image ; changer de mode, de caméra ou de format est bloqué pendant l'enregistrement ;
  - les vidéos sont dans `DCIM/ProCam` (MP4) et se lisent dans la galerie de l'app.
- **Stabilisation** (bouton en haut, en Pro et en vidéo) : optique (OIS) à couper sur trépied, électronique (EIS) en vidéo, appliquée aussi au viseur sur Android 13+ quand la caméra le permet. Chacune n'apparaît que si l'objectif la propose, et le menu affiche ce que la caméra applique réellement ; le mode Photo garde l'OIS active.
- **Vidéo pour Gyroflow** (Réglages › Vidéo) : coupe les stabilisations optique et électronique pendant l’enregistrement et ajoute au MP4 une piste de métadonnées au format Gyroflow Protobuf (gyroscope et accéléromètre à la cadence maximale du téléphone, horodatage de lecture de chaque image, durée de lecture du capteur, focale, orientation des axes). Si la caméra fournit la position de son objectif stabilisé (`STATISTICS_OIS_SAMPLES`, voir le rapport de capacités), l’OIS reste active et ses décalages sont écrits dans la piste pour que Gyroflow les annule. Sinon, elle est coupée par défaut, mais on peut la laisser active dans le menu de stabilisation : ProCam estime alors ses décalages d’après le gyroscope (`OisEstimate`) et les écrit de la même façon. Le modèle suit la partie rapide de la rotation (filtre passe-haut à 0,5 Hz), dans la course de l’objectif (±1,2°), et laisse passer les panoramiques volontaires en ne répondant qu’au tremblement qui s’y ajoute. Il sert aussi quand le téléphone garde l’OIS active malgré la consigne. L’estimation est approchée : il y a moins de flou de bougé qu’avec l’OIS coupée, mais un léger tremblement peut rester. Gyroflow ouvre la vidéo et la stabilise sans fichier à part ni synchronisation manuelle. Avec l’option, le ralenti et le 60 i/s du mode haute vitesse ne sont pas proposés (ils changent le rythme des images dans le fichier).
- **Mode nuit** (lune en haut, mode Photo ; RAW, JPEG ou les deux) : une rafale de 3 à 8 poses plus longues que celles du viseur (jusqu’à 1/8 s avec l’OIS, 1/15 s sans), tenues à la main, puis alignées et fusionnées. Chaque image est recalée sur la première par un décalage et une rotation (mesurés par zones puis affinés sur toute l’image au centième de pixel), puis pondérée zone par zone selon son écart à la référence au regard du bruit attendu à cette luminosité : ce qui a bougé n’y laisse pas de fantôme. Le RAW est fusionné couleur par couleur (les plans du filtre de Bayer ne se mélangent jamais) et enregistré en DNG avec les métadonnées d’Android, avec 16 fois plus de niveaux et un profil de bruit à jour ; le JPEG vient de la fusion des images traitées par le téléphone, puis est éclairci et tonifié comme par le mode nuit d’un téléphone (`NightTone`). Une carte de gains locale (grille d’environ 64 cases, lissée par un filtre bilatéral pour suivre les bords sans halo) amène la scène à une luminosité de nuit, avec d’autant plus de gain que la fusion a ôté de bruit (au plus 2,6 IL). Elle ouvre les ombres d’un IL de plus au maximum et courbe les lumières sous le blanc pour garder le détail des lampadaires. La couleur suit le gain, un peu plus saturée ; le bruit de couleur est adouci et s’efface dans les noirs profonds. Le DNG, lui, reste la fusion brute, à développer soi-même.
- **RAW d'une seule prise** : le DNG est la vue brute du capteur, une seule image, sans débruitage ; son profil de bruit (NoiseProfile) permet au logiciel de retouche de régler son propre débruitage. Sur certains téléphones (Xiaomi notamment), Android compresse le DNG sans perte : environ 6 Mo au lieu de 25 Mo, pour exactement les mêmes données. Réglages › Prise de vue › **DNG non compressé** les enregistre sans compression : ProCam garde toutes les informations du fichier d'Android (calibration, vignetage, distorsion, profil de bruit) et n'en remplace que l'image, par les valeurs du capteur telles quelles.
- **Exposition auto en photo** : plage de cadence élargie (jusqu'à 1/14 s environ) pour monter moins en ISO en faible lumière.
- **Format d'image et mégapixels** : 4:3, 16:9 ou 1:1 en photo (le JPEG ; le DNG garde tout le capteur), selon les tailles que la caméra propose ; la puce du haut affiche les mégapixels de la prochaine photo et le menu la taille exacte de chaque fichier.
- **Capacités de la caméra** (Réglages › Diagnostic) : rapport texte de tout ce que le téléphone déclare (tailles, cadences, plages d'exposition auto, stabilisation, encodeurs, réglages propres à la marque liés à la pleine définition), des caméras qu'il ne liste pas mais laisse ouvrir, et de ce que la dernière image a réellement utilisé, à copier ou partager.
- **Viseur** : grille des tiers, niveau d'horizon, histogramme RVB avec signal d'écrêtage, **vérification de l'exposition** (zones surexposées rayées de rouge, sous-exposées rayées de bleu, par shader GPU sur Android 13+), **focus peaking** en mise au point manuelle (contours nets colorés en ambre, vert ou magenta), mise au point au toucher, **verrou AE/AF** en appui long, correction d'exposition en glissant verticalement (mode Photo), pincement pour zoomer, balayage pour changer de mode.
- **Objectifs** : boutons 0.5× / 1× / 2× / 3×… déduits des focales réelles (caméras logiques multi-capteurs ou caméras séparées), caméra avant/arrière. ProCam essaie aussi les caméras que le téléphone ne liste pas mais laisse ouvrir : sur les Xiaomi sous HyperOS, l'ultra grand-angle et la macro apparaissent ainsi. Un module macro (petit capteur, champ proche du principal) a son propre bouton, une fleur. Le zoom (pincement ou molette) passe d'un objectif à l'autre comme sur un seul zoom : l'ultra grand-angle sert sous 1×, le principal au-dessus. **Molette de zoom** : maintenir les boutons d'objectif (ou glisser dessus) ouvre une molette graduée, avec les focales équivalentes 24×36, que le même doigt fait tourner.
- **Rafale** (Photo et Pro, désactivable dans les réglages) : maintenir le déclencheur ou volume moins prend des photos à la suite jusqu’au relâcher, jusqu’à 200, en JPEG, en RAW ou les deux. La méthode est celle d’Open Camera : plusieurs prises sont demandées à l’avance sans attendre l’enregistrement, et ces demandes ne dessinent pas l’aperçu. Chaque image (JPEG, ou RAW de 25 Mo) est copiée hors du tampon de la caméra dès son arrivée, puis écrite en arrière-plan. Quand la file d’attente est pleine, la rafale ralentit au rythme du stockage au lieu de remplir la mémoire. Les fichiers d’une rafale partagent un nom (`PRC_…_BURST001`). Un petit compteur en verre s’affiche sous la barre du haut, avec un cran haptique par photo. Un appui bref reste une photo simple.
- **Assistant de cadrage** (bouton à droite des objectifs, en Photo et Pro) : ProCam lit la scène, propose un meilleur cadrage, guide la visée puis zoome. Tenir le téléphone immobile une seconde : trois images de l’aperçu sont analysées sur le téléphone, sans réseau ni modèle à télécharger. Une carte de saillance (contraste de couleur centre-pourtour à trois échelles, différence avec les bords de l’image, densité de détails) fait ressortir le sujet principal, qui doit trancher sur ce qui l’entoure. Le cadrage proposé rapproche le sujet pour qu’il occupe environ 60 % de l’image (jusqu’à 4×). Il est centré s’il est déjà près du centre ou s’il est grand, sinon placé sur le tiers le plus proche, un peu sous le milieu pour lui laisser de l’air. Un point vert marque le centre du nouveau cadrage et un anneau la visée actuelle. Le point suit les mouvements du téléphone grâce au gyroscope. Quand l’anneau est sur le point, le zoom glisse jusqu’au cadrage proposé, et une carte explique pourquoi il fonctionne. Toucher un autre sujet le fait cadrer à la place, et « Recadrer » relance l’analyse.
- Flash (auto / activé / torche ; torche seule en vidéo), retardateur 3 s / 10 s (annulable, aussi avant une vidéo), **boutons de volume = déclencheur** (et départ/arrêt en vidéo).
- Poses longues : l'aperçu reste fluide (exposition plafonnée à 1/15 s, gain compensé) ; un arc vert autour du déclencheur suit la pose.
- Enregistrement dans `DCIM/ProCam` via MediaStore : pas de permission de stockage. Le JPEG et le DNG sont enregistrés indépendamment ; en cas d'échec, le message donne la cause. Le DNG passe par `DngCreator` d'Android, ou par le générateur DNG de ProCam quand le téléphone ne publie pas toute sa calibration.
- **Galerie intégrée** (vignette en bas à gauche) :
  - visionneuse plein écran : balayer, zoomer au pincement ou au double toucher, glisser vers le bas pour fermer ;
  - infos de prise de vue, partage, « Ouvrir avec », suppression avec confirmation ;
  - grille de toutes les photos et vidéos, avec un repère RAW et la durée des vidéos ;
  - lecture des vidéos dans l'app (toucher pour mettre en pause, barre de progression).
  - rafales regroupées en une case (badge avec le nombre de photos ; un tap ouvre la rafale) ;
  - sélection multiple (bouton « Sélectionner » ou appui long) pour partager ou supprimer plusieurs photos d’un coup.
- Déclencheur silencieux : aucun son, seulement un clignement du viseur et une vibration (désactivable).
- Interface en anglais et en français.

## Design

Basé sur trois skills :

- **Apple design (HIG)** : une seule couleur d'accent, le vert « peaking » (#9FE870, contraste 14.3:1 sur noir), la couleur d'un bord net en focus peaking, comme l'arc du logo. Elle est réservée aux valeurs manuelles et aux états actifs ; tout le reste est monochrome pour que la photo reste l'élément le plus coloré de l'écran. Un état actif met le vert en fond et le pictogramme en noir (14.3:1), parce que du vert sur un voile au-dessus d'un ciel blanc tombe sous 3:1. Échelle typographique avec un minimum à 11 sp et des chiffres tabulaires, cibles d'au moins 44 dp, libellés TalkBack sur chaque commande, en-têtes de sections en casse de phrase, contrôle segmenté à curseur surélevé.
- **Liquid Glass** (`ui/theme/Glass.kt`) : le viseur occupe l'écran depuis la barre d'état. Les commandes flottent par-dessus, chacune sur son verre : trois capsules en haut, les objectifs, les modes, la vignette et le bouton de bascule en bas. Il n'y a plus de bandeau ni de dégradé sur l'image. Le verre ne va que sur les commandes, jamais sur le contenu. Deux variantes :
  - *clair* sur l'image : voile de 45 %, 50 % quand il porte du texte, pour que le blanc reste à 3:1 ou plus même sur un ciel blanc ;
  - *standard* (presque opaque) pour les menus, le cadran Pro et la fiche d'infos.

  Chaque verre a un liseré plus lumineux en haut à gauche et en bas à droite, et s'enfonce légèrement à l'appui. Avec le texte à contraste élevé d'Android, tout le verre devient opaque. Le viseur est une TextureView que l'app ne peut pas échantillonner : le verre ne floute pas l'image et ne la déforme pas. Quand l'écran a de la place, la photo 3:4 descend sous la barre du haut et rien ne la couvre ; la vidéo 9:16 prend toute la hauteur.
- **Motionist** : ressorts nommés (famille *spatial* pour les positions, échelles et rotations ; famille *effects*, critiquement amortie, pour l'opacité et les couleurs) dans `ui/theme/Motion.kt`. Toutes les animations passent en instantané quand « Supprimer les animations » est activé, sauf le retour visuel de déclenchement.
  - **Élément signature, le cadran gradué** : suit le doigt 1:1, décide au relâcher par la vitesse puis par la position, se cale sur un cran en gardant la vitesse du geste, donne un cran haptique par graduation. En auto, il suit la valeur de la caméra ; le saisir reprend la main exactement sur la valeur affichée.
  - Icônes qui pivotent avec le téléphone (par le chemin le plus court), dernière image gelée et floutée pendant un changement de caméra, déclencheur qui se transforme en carré rouge pendant le retardateur, collimateur qui apparaît depuis 1.25×, menus qui grandissent depuis leur déclencheur, haptique sémantique désactivable.

## Installer

Téléchargez le dernier `ProCam-x.y.z.apk` dans les [Releases](https://github.com/Minher0/ProCam/releases) et ouvrez-le sur le téléphone (Android 10 ou plus récent).

## Publier une version

Tout se fait sur `main` :

1. Monter `versionCode` et `versionName` dans `app/build.gradle.kts`.
2. Écrire les notes dans `.github/release-notes/vX.Y.Z.md`.
3. Pousser sur `main`. Le workflow *Release* voit la nouvelle version, compile l'APK et publie la release `vX.Y.Z` avec l'APK. Un push sans changement de version ne publie rien.

Les releases sont signées avec la clé fixe de ProCam, pour que chaque version s'installe par-dessus la précédente. Le workflow lit la clé dans trois secrets du dépôt (*Settings › Secrets and variables › Actions*) : `PROCAM_KEYSTORE_BASE64`, `PROCAM_KEYSTORE_PASSWORD` et `PROCAM_KEY_ALIAS` (le keystore PKCS12 protège sa clé avec le mot de passe du keystore). Sans eux, il refuse de publier : une release signée avec une autre clé ne pourrait pas mettre l'app à jour. La clé n'est jamais versionnée dans le dépôt.

## Compiler

Prérequis : JDK 17+ et le SDK Android (API 36).

```bash
./gradlew assembleRelease          # app/build/outputs/apk/release/app-release.apk
./gradlew testDebugUnitTest        # tests unitaires + captures dans app/screenshots/
```

En local, l'APK release est signé avec la clé de debug pour s'installer directement.

## Architecture

```
camera/   CameraEngine (Camera2, un seul thread), LensCatalog, ColorTemperature (Kelvin → gains),
          FrameAnalyzer (histogramme + posemètre), MediaSaver (JPEG / DNG), Geometry, CameraModels,
          Framing (saillance, sujet, cadrage proposé), AimTracker (visée au gyroscope)
ui/       CameraViewModel (état, priorités, capture), CameraScreen (contenu sans état),
          components/ (ValueDial, ProControls, TopBar, BottomControls, Viewfinder, Overlays, …),
          theme/ (couleurs, typo, ressorts, haptique)
```

## Limites connues

- Interface conçue pour le portrait (les icônes pivotent, pas la mise en page). Sur tablette et pliable sous Android 16, le portrait est conservé par une option de compatibilité temporaire ; une mise en page paysage reste à faire.
- En zoom numérique sur une caméra logique, le DNG contient tout le champ du capteur actif (le recadrage n'est appliqué qu'au JPEG).
- La qualité du RAW, les plages ISO et vitesse et la disponibilité de la balance des blancs en Kelvin dépendent de ce que le fabricant expose dans Camera2.

## Mises à jour

À partir de la 1.9.0, ProCam se met à jour depuis l'app :
- au lancement (au plus deux fois par jour, désactivable dans Réglages › Mises à jour), il demande à l'API publique de GitHub la dernière release de ce dépôt ;
- si elle est plus récente, un panneau montre ses notes avec **Mettre à jour** / **Plus tard** ;
- l'APK téléchargé n'est installé que si son **empreinte SHA-256** correspond à celle que publie GitHub, et s'il s'agit bien de ProCam, en version plus récente, **signée avec la même clé** que l'app installée ; Android demande ensuite confirmation (et, la première fois, l'autorisation « Installer des applis inconnues »).

Seule requête réseau de l'app : `api.github.com` (puis le téléchargement de l'APK). Aucune donnée personnelle n'est envoyée ; l'en-tête User-Agent contient seulement la version de ProCam.

Pour publier une version : augmenter `versionCode` / `versionName` dans `app/build.gradle.kts`, ajouter `.github/release-notes/vX.Y.Z.md`, pousser sur `main`. Le workflow *Release* signe l'APK avec la clé stockée dans les secrets du dépôt (`PROCAM_KEYSTORE_BASE64`, `PROCAM_KEYSTORE_PASSWORD`, `PROCAM_KEY_ALIAS`) et publie la release.

## Identité visuelle

Logo « Bord net », icône et guide d'usage : voir [`branding/`](branding/README.md).
