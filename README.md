<div align="center">

<img src="assets/logo.png" alt="SkyHand" width="140">

# SHNetworkLevel

*Niveau de network partagé entre les serveurs (exp et niveaux en MariaDB), avec placeholders.*

<img src="https://img.shields.io/badge/Paper-26.4-f2a900?style=for-the-badge" alt="Paper 26.4"> <img src="https://img.shields.io/badge/Java-25-e76f00?style=for-the-badge" alt="Java 25"> <img src="https://img.shields.io/badge/SkyHand-Opale%20%C2%B7%20Lobby-3aa655?style=for-the-badge" alt="SkyHand Opale · Lobby">

</div>

---

## Présentation

Niveau de network partagé entre les serveurs (exp et niveaux en MariaDB), avec placeholders.

Utilisé sur : **Opale · Lobby**.

## Dépendances

- Optionnelles : `PlaceholderAPI`

## Commandes

| Commande | Alias | Description | Permission |
|---|---|---|---|
| `/shnetworklevel exp <give\|take\|set> <joueur> <nombre>` | — | Modifie l'exp. Un `give` ou un `set` fait monter de niveau tant que l'exp atteint le seuil. | `shnetworklevel.admin.exp` |
| `/shnetworklevel level <give\|take\|set> <joueur> <nombre>` | — | Modifie le niveau sans toucher à l'exp. | `shnetworklevel.admin.level` |
| `/shnetworklevel info <joueur>` | — | Niveau et exp du joueur. | `shnetworklevel.admin.info` |
| `/shnetworklevel reload` | — | Recharge `config.yml` et `messages.yml` ; si l'un est invalide, rien ne change et le message donne le fichier et l'erreur. `database` demande un redémarrage. | `shnetworklevel.admin.reload` |

Un pseudo qui n'a jamais joué est refusé, comme un nombre négatif ou un niveau au-dessus de 1 000. Toutes marchent depuis la console : d'autres plugins lancent `shnetworklevel exp give <joueur> <nombre>` pour leurs récompenses. Depuis la console, `give`, `take` et `set` ne répondent qu'en cas d'erreur. `/shnetworklevel` sans argument donne une ligne d'usage limitée aux sous-commandes autorisées.

## Permissions

| Permission | Description | Par défaut |
|---|---|---|
| `shnetworklevel.admin` | Toutes les sous-commandes (parent des quatre suivantes). | `op` |
| `shnetworklevel.admin.exp` | `/shnetworklevel exp` | `op` |
| `shnetworklevel.admin.level` | `/shnetworklevel level` | `op` |
| `shnetworklevel.admin.info` | `/shnetworklevel info` | `op` |
| `shnetworklevel.admin.reload` | `/shnetworklevel reload` | `op` |

Placeholders : `%shnetworklevel_level%`, `%shnetworklevel_exp%`, `%shnetworklevel_expneeded%`, `%shnetworklevel_progressbar%`, et ceux du bonus ci-dessous.

## Bonus des cosmétiques

Chaque cosmétique équipé ajoute un pourcentage à l'exp gagnée (section `bonus` de `config.yml` : +5 % pour un titre, +5 % pour un compagnon, +5 % pour des particules, donc +15 % avec les trois). Une source est un placeholder : elle compte quand il rend autre chose qu'un texte vide ou qu'une des `valeurs-vides` (`%shtitres_id%`, `%shcompagnons_current_pet_type%`, `%shparticules_amount%`). Sans PlaceholderAPI ou sans le plugin du placeholder, elle ne compte pas.

- Le bonus s'applique à `exp give` lancé par la console (les récompenses des autres plugins) pour un joueur connecté sur ce serveur. Une commande tapée par un joueur donne le nombre exact.
- Les fractions ne se perdent pas : +1 avec 15 % donne 1, et la septième fois 2. Elles sont gardées jusqu'à la déconnexion.
- Les messages de gain des autres plugins affichent le bonus avec `%shnetworklevel_bonus_texte%` juste après « exp de network » : `&b+10 exp de network%shnetworklevel_bonus_texte% &7(/network)` donne « +10 exp de network (+15%) (/network) ».

| Placeholder | Rend |
|---|---|
| `%shnetworklevel_bonus%` | Bonus total en pourcentage (`15`) |
| `%shnetworklevel_bonus_texte%` | ` (+15%)`, vide sans bonus (`bonus.texte` et `bonus.texte-aucun` de `messages.yml`) |
| `%shnetworklevel_bonus_<source>%` | Pourcentage de la source si elle est équipée, sinon `0` |
| `%shnetworklevel_bonus_<source>_etat%` | Ligne de menu `✔ Titre +5%` ou `✘ Titre +5%` (`bonus.source-active` et `bonus.source-inactive`) |

## Barre d'action après un gain d'exp

Quand un joueur connecté sur ce serveur gagne de l'exp de network sans changer de niveau, une barre d'action lui montre où il en est : `Niveau 12 ■■■■■■■■■■■■■■■ 340/500 exp`, avec la progress bar de la section `Progress-bar`. Les cases que le joueur vient de gagner sont d'une autre couleur (`barre-action.couleur-gain` ; un gain trop petit pour remplir une case colore la dernière pleine). Rien n'est montré au passage de niveau, qui a son message et son son.

- Un joueur reçoit au plus une barre toutes les `barre-action.intervalle-secondes` secondes (3 par défaut). Des gains qui arrivent à moins de `barre-action.regroupement-ticks` ticks les uns des autres donnent une seule barre, avec l'état final.
- `barre-action.actif: false` coupe la barre. Le texte est `barre-action` dans `messages.yml` (`%level%`, `%exp%`, `%expneeded%`, `%progressbar%`), un texte vide la supprime.
- Elle suit un `exp give` (console ou joueur) pour un joueur connecté sur ce serveur.

Sous le ou les messages de niveau, une ligne (`level-up-next`) donne le niveau atteint et l'exp qui manque pour le suivant.

À chaque niveau gagné, le joueur reçoit le message `level-up` de `messages.yml`, entend le son de `sounds.levelup` et les commandes de `rewards` sont exécutées pour lui (`levelup-commands` à chaque niveau, ou `rewards.<niveau>.commands` pour un niveau précis). Un joueur hors ligne n'en reçoit pas.

## Plusieurs serveurs

Les niveaux sont dans une base commune à tous les serveurs (table `shnetworklevel`, une ligne par pseudo). Le cache ne sert qu'à l'affichage : chaque changement part de la ligne lue en base à l'instant, et ne l'écrit que si elle n'a pas bougé entre-temps, sinon il repart de sa nouvelle valeur. Deux serveurs qui donnent de l'exp au même joueur au même moment ne perdent donc rien, et la récompense d'un niveau n'est donnée qu'une fois.

Un seul fil lit et écrit la base, dans l'ordre des commandes. Quand la base ne répond pas, un changement est rejoué `database.retry-attempts` fois (3 par défaut), toutes les `database.retry-delay` secondes (10), puis abandonné avec une ligne en console ; les changements suivants du même joueur l'attendent, ceux des autres passent. Une lecture ratée n'est jamais écrite : le niveau d'un joueur ne peut pas revenir à 0 à cause d'une panne.

## Configuration

Fichiers par défaut, avec des valeurs d'exemple. Cliquez sur un fichier pour l'ouvrir :

<pre>
plugins/SHNetworkLevel/
├── <a href="src/main/resources/config.yml">config.yml</a>
└── <a href="src/main/resources/messages.yml">messages.yml</a>
</pre>

## Compilation

Java 25 et Maven :

```bash
mvn clean package
```

Le pom parent et les classes communes viennent de [SHSocle](https://github.com/CryLegende/SHSocle) : `mvn install` dans son dossier avant la première compilation.

Le jar est généré dans `target/`. Les tests (calculs, ordre des changements, pannes de la base) tournent sans serveur.

---

<div align="center">

<sub>Développé par <b>Cry_Legende</b> pour le serveur <b>SkyHand</b> · Tous droits réservés</sub>

</div>
