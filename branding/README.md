# ProCam — identité visuelle

![](svg/procam-horizontal.svg)

**L'idée — « Bord net » :** un sujet net, son contour allumé comme par le focus peaking. Le disque est le
sujet, l'arc vert est le bord qui « s'allume » quand la mise au point est juste. Le logo dit ce que fait
ProCam, la netteté maîtrisée, sans dessiner un appareil photo, un objectif ou un diaphragme (les clichés de
la catégorie).

![](board/mockups.png)

## Fichiers

| Dossier | Contenu |
|---|---|
| `svg/` | Masters : symbole, version petites tailles, lockups horizontal et empilé, nom seul, icône d'app, favicon — chacun en version fond clair et fond sombre (`-dark`) |
| `export/` | Versions une couleur (noir, blanc, vert, vert foncé) en SVG et PNG ; `build_exports.py` les refait, avec les icônes web |
| `export/web/` | `favicon.ico`, `favicon.svg`, PNG 16/32/48, `apple-touch-icon.png`, icônes 192/512 et maskable, `site.webmanifest`, `head-snippet.html` |
| `board/` | Planche de présentation (`board.html`) et ses diapositives PNG (les maquettes sont illustratives : noms, adresses et domaine sont fictifs) |
| `build_logo.py` | Le générateur : toute la géométrie vient de lui, y compris l'icône Android (`app/src/main/res/drawable/ic_launcher_*.xml`, `procam_mark.xml`) |

Pour modifier le logo, changez `build_logo.py` puis lancez `python3 branding/build_logo.py`, puis `python3 branding/build_exports.py` (PNG et icônes web, avec le Chromium de Playwright et ImageMagick).

## Construction

Sur une grille de 256 : disque de rayon 70, espace de 16, arc de 24 d'épaisseur (rayons 86 à 110), de
240° à 15° (sens horaire, angles par pas de 15°), extrémités arrondies. L'ensemble est centré sur sa boîte
englobante puis remonté de 2 unités (centre optique).

- **Petites tailles (≤ 32 px)** : `procam-symbol-small` — disque 64, espace 22, arc 30, pour que l'espace
  et l'arc ne se bouchent pas. À utiliser pour favicons, notifications, avatars.
- **Sur fond sombre** : `-dark` — disque 69 et arc 23, un peu affinés, car le clair sur noir paraît plus gras.

Le nom « procam » est dessiné sur mesure, en minuscules géométriques construites avec les mêmes cercles
(hauteur d'x 120, fûts 24, rondes 25 avec 1,5 de dépassement). Il n'utilise aucune police : pas de licence
à prévoir.

## Couleurs

| Nom | HEX | RGB | Usage |
|---|---|---|---|
| Vert peaking | `#9FE870` | 159 232 112 | L'arc, sur fond sombre (14,3:1 sur noir) |
| Vert peaking foncé | `#427C1D` | 66 124 29 | L'arc, sur fond clair (5,1:1 sur blanc) |
| Encre | `#111111` | 17 17 17 | Disque et nom, sur fond clair |
| Papier | `#F5F5F7` | 245 245 247 | Disque et nom, sur fond sombre |
| Noir | `#000000` | 0 0 0 | Fond de l'icône et de l'app |

Le vert `#9FE870` est trop pâle sur blanc (1,5:1) : sur fond clair, utilisez toujours le vert foncé.
En une seule couleur (noir, blanc ou vert), le logo fonctionne tel quel : l'espace entre le disque et
l'arc suffit à les séparer.

## Règles d'usage

- **Zone de protection** : autour du logo, laissez au moins la moitié du rayon du disque (35 unités sur
  256, soit environ 14 % de la hauteur du symbole).
- **Tailles minimales** : symbole 16 px (avec la version petites tailles), lockup horizontal 96 px de large,
  lockup empilé 64 px de large.
- **Fonds autorisés** : blanc ou clair (version standard), noir ou très sombre (version `-dark`), photo
  uniquement sur une zone calme et suffisamment contrastée, sinon placez le logo sur une pastille noire.
- **À éviter** : changer les couleurs ou l'angle de l'arc, séparer l'arc du disque, ajouter une ombre,
  un contour ou un dégradé, déformer, réécrire « procam » dans une autre police, mettre l'arc vert clair
  sur fond blanc.

## Icône Android

Icône adaptative : fond noir, symbole « Papier + vert peaking » inscrit dans le cercle de 48 dp (au centre du
canevas de 108 dp), et une version monochrome pour les icônes à thème d'Android 13+. Elle est générée par
`build_logo.py`.

## Limites

Aucune recherche d'antériorité de marque n'a été faite : avant un usage public ou commercial, faites
vérifier le nom et le logo (bases de marques, recherche d'image inversée).
