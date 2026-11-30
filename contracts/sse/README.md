# Contrat du flux SSE `/events` — alertes en direct (P3.5, D6, D45 ; état AMBULANCE : P5.2, D53 ; escalade : P6.3, D57)

Le navigateur ne parle pas gRPC (D6) : l'orchestrateur relaie au client web, en **Server-Sent Events**, les alertes
qu'il reçoit du service de télémétrie et le résultat du workflow de prise en charge.

## Accès

| | |
|---|---|
| URL publique | `GET http://<gateway>/events` (gateway, port 8080 ; 8090 sur le poste de développement, D43) |
| Service | orchestrateur, port 8084 (non publié) |
| Réponse | `200`, `Content-Type: text/event-stream;charset=UTF-8` |
| Authentification | jeton JWT de `POST /auth/login` : en-tête `Authorization: Bearer <jeton>` **ou** `?access_token=<jeton>` (seul chemin où le paramètre est accepté, car `EventSource` ne peut pas envoyer d'en-tête — D44) |
| Sans jeton / jeton invalide | `401` (gateway) |

Le flux ne rejoue pas le passé : un abonné reçoit les événements survenus **après** sa connexion. L'historique se lit
dans le tableau de bord GraphQL. La connexion est fermée par l'orchestrateur au bout de 30 minutes ; `EventSource`
se reconnecte alors tout seul.

## Événements

Chaque événement a un nom (`event:`), un identifiant (`id:`) et une donnée JSON sur une ligne (`data:`).
Dates : ISO 8601 avec décalage, à la seconde, fuseau Africa/Tunis (comme les autres services, D23 / D39).

### `alerte` — dès la réception d'une alerte (étape 1 du workflow)

Seules les alertes de niveau URGENT ou CRITIQUE sont prises en charge par l'orchestrateur (D33).

```
event: alerte
id: ALR-000001
data: {"id":"ALR-000001","patientId":"TN-0012345","niveau":"CRITIQUE","type":"FREQUENCE_CARDIAQUE","valeur":168.0,"seuil":140.0,"message":"Fréquence cardiaque 168 bpm > 140 bpm","horodatage":"2026-11-22T17:20:00+01:00"}
```

| Champ | Type | Valeurs |
|---|---|---|
| `id` | chaîne | `ALR-` + 6 chiffres (service gRPC) |
| `patientId` | chaîne | `TN-` + 7 chiffres |
| `niveau` | chaîne | `URGENT`, `CRITIQUE` (énumération `Niveau` de `telemetrie.proto`) |
| `type` | chaîne | `FREQUENCE_CARDIAQUE`, `SPO2`, `CHUTE` (énumération `TypeMesure`) |
| `valeur`, `seuil` | nombre | valeur mesurée et seuil franchi |
| `message` | chaîne | libellé de l'alerte |
| `horodatage` | date-heure | instant de la mesure |

### `prise-en-charge` — à la fin du workflow

Rendez-vous d'urgence réservé :

```
event: prise-en-charge
id: ALR-000001
data: {"alerteId":"ALR-000001","patientId":"TN-0012345","etat":"TERMINE","aRegulariser":false,"rendezVousId":"RDV-000001","debutRendezVous":"2026-11-22T17:30:00+01:00","ficheId":"FIC-000001","interventionId":null,"arriveeEstimee":null,"horodatage":"2026-11-22T17:20:01+01:00"}
```

Aucun créneau d'urgence libre : ambulance envoyée au domicile (P5.2) :

```
event: prise-en-charge
id: ALR-000002
data: {"alerteId":"ALR-000002","patientId":"TN-0089012","etat":"AMBULANCE","aRegulariser":true,"rendezVousId":null,"debutRendezVous":null,"ficheId":"FIC-000002","interventionId":"AMB-000001","arriveeEstimee":"2026-11-22T23:41:00+01:00","horodatage":"2026-11-22T23:21:01+01:00"}
```

| Champ | Type | Valeurs |
|---|---|---|
| `alerteId`, `patientId` | chaîne | alerte et patient concernés |
| `etat` | chaîne | `TERMINE` (rendez-vous d'urgence + fiche créés), `AMBULANCE` (aucun créneau d'urgence libre : ambulance envoyée + fiche créée, P5.2), `ECHEC` (un service n'a pas répondu) |
| `aRegulariser` | booléen | `true` si les droits CNAM ne sont pas ouverts (prise en charge « à régulariser ») |
| `rendezVousId`, `debutRendezVous` | chaîne, date-heure ou `null` | rendez-vous d'urgence réservé (service REST) ; renseignés seulement si `etat` = `TERMINE` |
| `interventionId`, `arriveeEstimee` | chaîne, date-heure ou `null` | intervention d'ambulance (`AMB-` + 6 chiffres, `POST /api/ambulances`) et heure d'arrivée estimée ; renseignés seulement si `etat` = `AMBULANCE` |
| `ficheId` | chaîne ou `null` | fiche d'urgence créée (tableau de bord GraphQL) ; renseigné si `etat` = `TERMINE` ou `AMBULANCE`, `null` si `ECHEC` |
| `horodatage` | date-heure | fin du workflow |

Compensation (P6.3, D57) : si le workflow échoue après la réservation du rendez-vous d'urgence, le rendez-vous est
annulé avant la fin ; l'événement est alors `ECHEC` avec `rendezVousId` à `null` (détail dans la trace de l'orchestrateur).

### `escalade` — alerte non acquittée dans le délai (P6.3, D57)

Envoyé une fois par alerte, quand le délai d'acquittement (5 min par défaut) est écoulé sans qu'un médecin ait cliqué
« Acquitter » : l'alerte passe `ESCALADEE` dans le tableau de bord GraphQL et l'urgentiste de garde est prévenu
(message RabbitMQ `AlerteEscaladee`). Rien n'est envoyé si l'alerte a été acquittée à temps. En cas de nouvel essai
après une panne, le même événement peut arriver deux fois : le client le traite par `alerteId`.

```
event: escalade
id: ALR-000001
data: {"alerteId":"ALR-000001","patientId":"TN-0012345","niveau":"CRITIQUE","message":"Fréquence cardiaque 168 bpm > 140 bpm","delaiAcquittement":"PT5M","medecinId":"MED-004","medecin":"Dr Leila Jaziri","horodatage":"2026-11-22T17:25:02+01:00"}
```

| Champ | Type | Valeurs |
|---|---|---|
| `alerteId`, `patientId` | chaîne | alerte non acquittée et patient concerné |
| `niveau`, `message` | chaîne | rappel de l'alerte (`URGENT`, `CRITIQUE`) |
| `delaiAcquittement` | chaîne | délai écoulé, durée ISO 8601 (`PT5M`) |
| `medecinId`, `medecin` | chaîne | médecin prévenu (`MED-004`, « Dr Prénom Nom ») |
| `horodatage` | date-heure | instant de l'escalade |

Historique : jusqu'à P5.2, un état `AUCUN_CRENEAU` signalait l'absence de créneau sans autre action ; il est
remplacé par `AMBULANCE` (D53).

### Maintien de la connexion

À l'ouverture, l'orchestrateur envoie le commentaire SSE `:connecte` (les en-têtes partent aussitôt). Ensuite, toutes
les 20 secondes, il envoie `:ping`, qui garde la connexion ouverte à travers la gateway et détecte les clients partis.
`EventSource` ignore les commentaires.

## Exemple (navigateur)

```js
const source = new EventSource(`/events?access_token=${jeton}`);
source.addEventListener('alerte', e => afficherAlerte(JSON.parse(e.data)));
source.addEventListener('prise-en-charge', e => afficherFiche(JSON.parse(e.data)));
source.addEventListener('escalade', e => marquerEscaladee(JSON.parse(e.data)));
```
