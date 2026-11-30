# Scénario de démonstration — Smart Healthcare (P5.7)

Démonstration pas à pas de la plateforme livrée, **sans modifier le code** : tout passe par la gateway, le client
web et le simulateur de capteurs. Durée : 15 à 20 minutes.

Ce que la démonstration montre, dans l'ordre du sujet :

| Étape | Montre | Protocole / exigence du sujet |
|---|---|---|
| 1 | Plateforme en conteneurs, un seul port public | Partie B : Docker, API Gateway |
| 2 | Connexion des 3 profils | Partie B : client web unique via la gateway |
| 3 | Capteurs IoT → alertes en temps réel | Service 4 gRPC (streaming, seuils) |
| 4 | Prise en charge automatique de chaque alerte | Partie A : workflow orchestré gRPC → SOAP → REST → GraphQL |
| 5 | Fiche d'intervention sur le tableau de bord | Service 3 GraphQL |
| 6 | Patient non affilié : soins assurés, « à régulariser » | Service 1 SOAP (droits CNAM) dans le workflow |
| 7 | Vue administrateur : droits, historique, feuille de soins | Service 1 SOAP |
| 8 | Espace patient : créneaux, rendez-vous, ordonnances, profil | Service 2 REST (CRUD) |
| 9 | Trace de chaque workflow, panne d'un service | Robustesse de l'orchestrateur |
| 9.3 | Notifications asynchrones (RabbitMQ), service arrêté puis relancé | Bonus P6.1 (N.B. du sujet : services supplémentaires) |
| 9.4 | Compensation du rendez-vous, acquittement et escalade d'une alerte | Bonus P6.3 (N.B. du sujet : complexifier l'orchestration) |
| 10 | WSDL, OpenAPI, SDL, `.proto` | Documentation technique |

Les commandes sont écrites pour **Git Bash** (Windows) ou un shell Unix, depuis la racine du dépôt.

---

## 0. Préparation (une seule fois, avant la séance)

1. Docker Desktop démarré.
2. Port de la gateway : 8080 par défaut. Sur le poste de développement, 8080 est pris par Oracle : le fichier `.env`
   contient `GATEWAY_PORT=8090` (D43). Toutes les adresses ci-dessous utilisent la variable `G` :

   ```bash
   G=http://localhost:8090        # ou http://localhost:8080 sans .env
   ```

3. Construire les images (premier build : quelques minutes) :

   ```bash
   docker compose build
   docker compose --profile demo build iot-simulator
   ```

4. **Choisir la branche montrée** à l'étape 4. Une alerte réserve le premier créneau d'urgence du jour qui n'a pas
   commencé (D22, service URGENCES ouvert de 08:00 à 20:00) :
   - démonstration **en journée** : l'alerte obtient un rendez-vous d'urgence (état `TERMINE`) ;
   - **le soir**, ou quand les créneaux du jour sont pris : une ambulance est envoyée (état `AMBULANCE`, P5.2).

   Les deux branches sont normales et prévues par le workflow. Pour repartir de données neuves (créneaux du jour tous
   libres, compteurs `ALR-`, `RDV-`, `FIC-`, `WF-` à 1) : `docker compose down -v` avant l'étape 1 (efface toutes les
   données de démonstration).

---

## 1. Démarrer la plateforme

```bash
docker compose up -d
docker compose ps
```

**Attendu** : 10 conteneurs `Up` (`postgres` et `rabbitmq` en `healthy`, `soap-dossier`, `rest-portail`,
`graphql-dashboard`, `grpc-telemetrie`, `orchestrator`, `notifications`, `web-client`, `gateway`). Attendre environ
30 s que les services Spring démarrent.

Points à commenter :
- seuls trois ports sont publiés : la gateway (8090 ici), et deux outils d'administration, PostgreSQL (5433) et la
  console RabbitMQ (15672) ; les services 8081–8085 et 50051 ne sont joignables que sur le réseau Docker
  (`docs/schemas/deploiement.md`) ;
- un seul conteneur PostgreSQL, **une base par service** (D8).

Contrôle rapide :

```bash
curl -s -o /dev/null -w "%{http_code}\n" $G/                       # 200 : client web servi par la gateway
curl -s -o /dev/null -w "%{http_code}\n" -X POST $G/graphql        # 401 : jeton exigé
```

---

## 2. Se connecter : les trois profils

Ouvrir **trois onglets** sur `$G/` (le jeton est gardé en `sessionStorage`, donc propre à chaque onglet, D48) :

| Onglet | Identifiant | Mot de passe | Écran obtenu |
|---|---|---|---|
| A | `medecin` | `medecin_dev` | Tableau de bord + panneau « Alertes en direct » |
| B | `admin` | `admin_dev` | Administration — Dossier & CNAM (SOAP) |
| C | `patient` | `patient_dev` | Mon espace (patient TN-0012345) |

Le jeton JWT est émis par la gateway (`POST /auth/login`, D44). Dans un terminal, obtenir le même jeton et suivre le
flux temps réel que reçoit le navigateur :

```bash
JETON=$(curl -s -X POST -H 'Content-Type: application/json' \
  -d '{"identifiant":"medecin","motDePasse":"medecin_dev"}' $G/auth/login \
  | python -c "import sys,json;print(json.load(sys.stdin)['jeton'])")

curl -N "$G/events?access_token=$JETON"      # laisser ouvert (terminal 1)
```

**Attendu** : le flux reste ouvert (commentaire `:connecte`, puis `:ping` toutes les 20 s).

---

## 3. Capteurs IoT : alertes gRPC en temps réel

Dans un deuxième terminal, lancer le scénario de démonstration (5 patients, 1 capteur chacun, D34) :

```bash
docker compose run --rm -e SCENARIO=scenarios/demo-alertes.json iot-simulator
```

Le simulateur ouvre un flux gRPC **client streaming** par capteur (`EnvoyerMesures`). Le service de télémétrie compare
chaque mesure aux seuils de `services/grpc-telemetrie/seuils.json` (D32, D33) et diffuse les alertes en **server
streaming** (`SuivreAlertes`) à l'orchestrateur.

**Attendu dans le terminal 2** (environ 15 s) : les mesures défilent, les valeurs injectées sont marquées
`<- événement`, puis le récapitulatif :

```
capteur-TN-0012345-frequence_cardiaque : 10 mesure(s), 1 alerte(s)
capteur-TN-0023456-frequence_cardiaque : 20 mesure(s), 2 alerte(s)
capteur-TN-0034567-spo2 : 10 mesure(s), 3 alerte(s)
capteur-TN-0056789-chute : 10 mesure(s), 1 alerte(s)
capteur-TN-0078901-frequence_cardiaque : 10 mesure(s), 0 alerte(s)
Total : 60 mesure(s), 7 alerte(s), 0 capteur(s) en erreur
```

| Patient | Événement injecté | Alertes (niveau) |
|---|---|---|
| TN-0012345 | FC 165 bpm | CRITIQUE (> 140) |
| TN-0034567 | SpO2 91, 88 puis 82 % | INFO, URGENT, CRITIQUE (désaturation progressive) |
| TN-0056789 | chute | CRITIQUE |
| TN-0023456 | FC 112 puis 128 bpm | INFO, URGENT |
| TN-0078901 | aucun | aucune (patient témoin) |

---

## 4. Prise en charge automatique (workflow orchestré)

Seules les alertes **URGENT** et **CRITIQUE** déclenchent le workflow (D33) : 5 des 7 alertes. Pour chacune,
l'orchestrateur enchaîne (`docs/schemas/workflow-prise-en-charge.bpmn`) :

1. réception de l'alerte (gRPC) ;
2. `verifierDroitsCNAM` (SOAP) ;
3. `POST /api/urgences` : créneau d'urgence (REST), **ou**, si aucun n'est libre (409), `POST /api/ambulances` ;
4. `enregistrerAlerte`, `mettreAJourCouverture`, `creerFicheUrgence` (GraphQL) ;
5. publication du résultat au navigateur (SSE).

**Attendu dans le terminal 1** (flux SSE) : 5 événements `alerte`, chacun suivi d'un événement `prise-en-charge`
moins d'une seconde plus tard. Exemple observé le soir (branche ambulance) :

```
event:alerte
data:{"id":"ALR-000028","patientId":"TN-0012345","niveau":"CRITIQUE","type":"FREQUENCE_CARDIAQUE","valeur":165.0,"seuil":140.0,"message":"Fréquence cardiaque 165 bpm > 140 bpm",...}
event:prise-en-charge
data:{"alerteId":"ALR-000028","patientId":"TN-0012345","etat":"AMBULANCE","aRegulariser":false,"rendezVousId":null,"ficheId":"FIC-000020","interventionId":"AMB-000006","arriveeEstimee":"2026-11-22T22:39:32+01:00",...}
```

En journée, l'état est `TERMINE` avec `rendezVousId` et `debutRendezVous` renseignés (format complet :
`contracts/sse/README.md`).

**Attendu dans la onglet A (médecin)** : le panneau « Alertes en direct » affiche les alertes au fur et à mesure,
puis leur résultat (rendez-vous ou ambulance et heure d'arrivée estimée), **sans recharger la page**.

---

## 5. Fiche d'intervention sur le tableau de bord (GraphQL)

Onglet A (médecin) :

1. Tableau « Patients suivis » : la colonne « Dernière alerte » est à jour pour les 4 patients alertés. Filtrer par
   **risque** ou par service hospitalier (`patients(filtres)`), puis « Réinitialiser ».
2. Cliquer sur **TN-0012345** : la fiche patient est obtenue en **une seule requête GraphQL** : identité et suivi,
   **dernières constantes** (relayées par l'orchestrateur toutes les 10 s, D39), **fiches d'urgence** (action, statut,
   commentaire), **alertes récentes**, **traitements en cours**.
3. Section « Historique des soins » : bouton **Calculer** → agrégat calculé à la demande (`historiqueSoins`).

Même requête en ligne de commande (facultatif) :

```bash
curl -s -H "Authorization: Bearer $JETON" -H 'Content-Type: application/json' \
  -d '{"query":"{ patient(id:\"TN-0012345\"){ nom prenom couverture{ statut } dernieresConstantes{ type valeur } alertesRecentes(limite:2){ id niveau message } fichesUrgence{ id action statutPriseEnCharge } } }"}' \
  $G/graphql
```

---

## 6. Patient non affilié : soins assurés, prise en charge « à régulariser »

Patient **TN-0089012** (aucune couverture CNAM dans le seed) : une seule mesure critique, à la 2ᵉ mesure.

```bash
docker compose run --rm -e SCENARIO= iot-simulator \
  python -m capteur.simulateur --patient TN-0089012 --mesures 3 --critique-a 2
```

(`SCENARIO=` vide est nécessaire : sinon le scénario `normal.json` du conteneur s'applique.)

**Attendu** :
- terminal 1 : `alerte` puis `prise-en-charge` avec **`"aRegulariser":true`** ;
- onglet A, fiche de TN-0089012 : couverture `NON_AFFILIE`, fiche d'urgence au statut **à régulariser**, commentaire
  « À régulariser : patient non affilié à la CNAM — … Soins assurés, dossier administratif à compléter. »

Message à faire passer : le contrôle SOAP **ne bloque jamais les soins** (D52) ; il qualifie le dossier administratif.

---

## 7. Vue administrateur : le service SOAP (Dossier & CNAM)

Onglet B (admin). Chaque bloc affiche la **requête SOAP** envoyée et la **réponse** reçue (enveloppes XML écrites
à la main par le client, D50).

1. **Droits CNAM** (choisir le patient, la prestation en lettre-clé et la date, puis « Vérifier ») : `TN-0012345` →
   ouverts, prise en charge accordée, vignette `VIG-2026-100001`, 80 % ; `TN-0067890` → **expirés** (vignette valide
   du 2025-01-01 au 2025-12-31), pas de prise en charge ; `TN-0089012` → **non affilié**.
2. **Historique médical certifié** de TN-0012345 (« Consulter ») : date de certification, puis tableau date, type,
   description, médecin, numéro de feuille de soins.

Les deux autres opérations du WSDL n'ont pas d'écran : on les montre avec les requêtes d'exemple du contrat
(`contracts/soap/exemples/`), dans SoapUI (importer `$G/ws/dossier?wsdl`) ou avec `curl` :

```bash
JETON_ADMIN=$(curl -s -X POST -H 'Content-Type: application/json' \
  -d '{"identifiant":"admin","motDePasse":"admin_dev"}' $G/auth/login \
  | python -c "import sys,json;print(json.load(sys.stdin)['jeton'])")
for op in emettreFeuilleDeSoins comparerGaranties; do
  { echo '<soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/"><soapenv:Body>'
    sed '1{/^<?xml/d}' contracts/soap/exemples/$op-requete.xml
    echo '</soapenv:Body></soapenv:Envelope>'; } > /tmp/$op.xml
  curl -s -H "Authorization: Bearer $JETON_ADMIN" -H 'Content-Type: text/xml; charset=utf-8' \
    -H "SOAPAction: \"http://hopital.tn/dossier/$op\"" --data-binary @/tmp/$op.xml $G/ws/dossier; echo
done
```

**Attendu** : `emettreFeuilleDeSoins` → feuille `FS-2026-…` pour TN-0012345 (actes `CS` et `K` cotés en
lettres-clés, montants, part remboursée à 80 %) ; `comparerGaranties` → garanties de deux prises en charge
(statut, taux, montant de l'acte, montant remboursé) et leurs écarts. Une feuille demandée avec une vignette qui
n'est pas valide pour le patient est refusée par un SOAP Fault `VIGNETTE_INVALIDE` (D26).

Vérification des droits en ligne de commande (facultatif) :

```bash
cat > /tmp/droits.xml <<'EOF'
<soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/" xmlns:d="http://hopital.tn/dossier"><soapenv:Body>
<d:verifierDroitsCNAM><d:identifiantPatient>TN-0067890</d:identifiantPatient><d:lettreCle>CS</d:lettreCle><d:datePrestation>2026-11-22</d:datePrestation></d:verifierDroitsCNAM>
</soapenv:Body></soapenv:Envelope>
EOF
curl -s -H "Authorization: Bearer $JETON" -H 'Content-Type: text/xml; charset=utf-8' \
  -H 'SOAPAction: "http://hopital.tn/dossier/verifierDroitsCNAM"' --data-binary @/tmp/droits.xml $G/ws/dossier
```

**Attendu** : `<statut>EXPIRES</statut><priseEnCharge>false</priseEnCharge>` … `VIG-2025-100006` … `80`.

---

## 8. Espace patient : le service REST (CRUD)

Onglet C (patient TN-0012345) :

1. **Mes rendez-vous** → « Prendre un rendez-vous » → « Voir les créneaux libres » (créneaux de consultation à venir ;
   le service URGENCES est réservé à l'orchestrateur, D49) → réserver un créneau (`POST`).
2. Sur ce rendez-vous : **Modifier le motif** (`PATCH`), **Changer de créneau** (`PUT`), puis **Annuler**
   (`PATCH statut: ANNULE` : le rendez-vous passe dans l'historique, D28).
3. **Mes ordonnances** : ordonnances et lignes de traitement (Bisoprolol 5 mg…).
4. **Mon profil** : modifier le téléphone ou l'adresse → enregistrer (`PATCH /api/patients/TN-0012345`).

Le contrat de ces appels se lit dans Swagger UI (étape 10).

---

## 9. Trace des workflows et robustesse

### 9.1 Trace de chaque instance (D54)

```bash
curl -s -H "Authorization: Bearer $JETON" "$G/orchestrator/workflows?limite=6"
curl -s -H "Authorization: Bearer $JETON" "$G/orchestrator/workflows/WF-000012"   # identifiant lu dans la liste
```

**Attendu** : une instance par alerte prise en charge (`WF-…`), avec état, durée, fiche ; le détail liste les étapes
dans l'ordre. Exemple observé (TN-0089012, le soir) :

| # | Étape | Service | Statut | Détail |
|---|---|---|---|---|
| 1 | ALERTE_RECUE | gRPC | OK | CRITIQUE — Fréquence cardiaque 165 bpm > 140 bpm |
| 2 | DROITS_CNAM | SOAP | OK | NON_AFFILIE |
| 3 | CRENEAU_URGENCE | REST | REFUS | aucun créneau d'urgence libre (409) |
| 4 | AMBULANCE | REST | OK | AMB-000011, arrivée estimée à 22:39 |
| 5 | ALERTE_TABLEAU_DE_BORD | GraphQL | OK | ALR-000033 |
| 6 | COUVERTURE | GraphQL | OK | NON_AFFILIE |
| 7 | FICHE_URGENCE | GraphQL | OK | FIC-000024 (à régulariser) |

En journée, l'étape 3 est `OK` (rendez-vous `RDV-…`) et il n'y a pas d'étape AMBULANCE (6 étapes).

### 9.2 Panne d'un service : le service SOAP est arrêté

```bash
docker compose stop soap-dossier
docker compose run --rm -e SCENARIO= iot-simulator \
  python -m capteur.simulateur --patient TN-0045678 --mesures 2 --critique-a 1
curl -s -H "Authorization: Bearer $JETON" "$G/orchestrator/workflows?limite=1"
docker compose start soap-dossier
```

**Attendu** : l'alerte arrive quand même (terminal 1 : `alerte`, puis `prise-en-charge` à l'état `ECHEC`) ; la trace
indique l'état `ECHEC` et la cause : `DROITS_CNAM (SOAP) après 3 essais : SOAP indisponible : connexion impossible
(…)`. Les autres services continuent de répondre ; après `start`, les alertes suivantes sont de nouveau prises en
charge. (Délais : 2 s à la connexion, 5 s pour la réponse ; 3 essais espacés de 0,5 s puis 1 s, D54.)

### 9.3 Notifications asynchrones (bonus P6.1)

À la fin de chaque workflow, l'orchestrateur **publie un message** dans RabbitMQ et continue sans attendre. Le service
Notifications le lit et prévient le **médecin traitant** (e-mail) et, si l'alerte est CRITIQUE ou si une ambulance
part, le **contact familial** (SMS). L'envoi est simulé : il est écrit dans le journal et en base.

1. Onglet A (médecin), fiche d'un patient alerté à l'étape 3 : section **« Notifications envoyées »**, avec le nom,
   le canal, l'adresse et le texte de chaque notification.
2. Console RabbitMQ : http://localhost:15672 (`smart_healthcare` / `smart_healthcare_dev`), onglet **Queues** :
   file `notifications.prises-en-charge`, 1 consommateur.
3. Preuve de l'asynchrone : le destinataire est arrêté, le message attend dans la file.

```bash
docker compose stop notifications
docker compose run --rm -e SCENARIO= iot-simulator   python -m capteur.simulateur --patient TN-0056789 --mesures 2 --critique-a 1
docker compose exec -T rabbitmq rabbitmqctl -q list_queues name messages consumers
docker compose start notifications
docker compose logs -f notifications          # Ctrl+C après les lignes [SIMULATION]
curl -s -H "Authorization: Bearer $JETON" "$G/notifications?patientId=TN-0056789"
```

**Attendu** :
- pendant l'arrêt, la prise en charge se fait normalement (rendez-vous ou ambulance, fiche, SSE) ;
- `list_queues` affiche `notifications.prises-en-charge 1 0` (1 message, 0 consommateur) ;
- après `start`, le message est traité : deux lignes
  `[SIMULATION] EMAIL → Dr Karim Gharbi …` et `[SIMULATION] SMS → Nadia Ayari …`, la file revient à `0 1` ;
- `GET /notifications` renvoie les deux notifications (`NOT-…`).

Variante : `docker compose stop rabbitmq`. Les alertes sont toujours prises en charge ; dans la trace, seule l'étape
`NOTIFICATION` est en `ECHEC` (3 essais). Redémarrer avec `docker compose start rabbitmq`.

### 9.4 Orchestration enrichie : acquittement, escalade, compensation (bonus P6.3)

Pour la démonstration, raccourcir le délai d'acquittement (5 min par défaut, D57) avant le démarrage :

```bash
ORCHESTRATEUR_DELAI_ACQUITTEMENT=PT45S docker compose up -d orchestrator
```

**Acquittement.** Onglet A (médecin), panneau « Alertes en direct » : chaque nouvelle alerte porte un bouton
**« Acquitter »**. Déclencher une alerte (étape 3) et cliquer « Acquitter » : la ligne affiche « Acquittée » ; dans la
fiche du patient, l'alerte est marquée « Acquittée par MED-… ». À l'échéance, la trace du workflow reçoit l'étape
`CONTROLE_ACQUITTEMENT` en `OK` (« acquittée par … : pas d'escalade »).

**Escalade.** Déclencher une autre alerte et **ne pas** l'acquitter. Au bout du délai :
- la ligne affiche « Escaladée → Dr Leila Jaziri » (événement SSE `escalade`), le bouton reste disponible ;
- fiche du patient : alerte « Escaladée le … vers Dr Leila Jaziri » ; « Notifications envoyées » : deux notifications
  « urgentiste de garde (escalade) », e-mail et SMS ;
- trace : `CONTROLE_ACQUITTEMENT` (GraphQL, `REFUS`) puis `ESCALADE` (AMQP, `OK`), ajoutées après la fin du workflow,
  dont l'état ne change pas ;
- console RabbitMQ : file `notifications.escalades`.

Variante (échéances conservées en base) : `docker compose restart orchestrator` pendant le délai ; l'escalade a lieu
quand même. Avec `docker compose stop graphql-dashboard` à l'échéance, l'étape `CONTROLE_ACQUITTEMENT` est en `ECHEC`
et l'escalade est reportée de 30 s jusqu'au retour du service.

**Compensation (saga).** Il faut un créneau d'urgence libre aujourd'hui (le soir, il n'y en a plus : branche
ambulance, rien à compenser). Arrêter le tableau de bord, puis déclencher une alerte :

```bash
docker compose stop graphql-dashboard
docker compose run --rm -e SCENARIO= iot-simulator python -m capteur.simulateur --patient TN-0078901 --mesures 3 --critique-a 2
curl -s -H "Authorization: Bearer $JETON" "$G/orchestrator/workflows?patientId=TN-0078901&limite=1"
docker compose start graphql-dashboard
```

**Attendu** : workflow `ECHEC` ; étapes `CRENEAU_URGENCE` OK (`RDV-…`), `ALERTE_TABLEAU_DE_BORD` ECHEC ×3, puis
`COMPENSATION` (REST) OK « RDV-… annulé (créneau libéré) » ; la cause se termine par « compensation : rendez-vous RDV-…
annulé » ; `GET $G/api/rendez-vous/RDV-…` → 404 et le créneau est de nouveau proposé dans `GET /api/creneaux`.
Une ambulance n'est jamais annulée.

Remettre le délai par défaut à la fin : `docker compose up -d orchestrator`.

---

## 10. Documentation technique, servie par la gateway

Accessibles sans jeton (outils de consultation, D44) :

| Contrat | Adresse | Fichier source |
|---|---|---|
| WSDL (SOAP) | `$G/ws/dossier?wsdl` | `contracts/soap/dossier.wsdl` + `dossier.xsd` |
| OpenAPI (REST) | `$G/swagger-ui.html` (bouton « Authorize » : coller le jeton) | `contracts/rest/portail-openapi.yaml` |
| SDL (GraphQL) | `$G/graphiql` (ajouter l'en-tête `{"Authorization": "Bearer <jeton>"}` pour exécuter) | `contracts/graphql/dashboard.graphqls` |
| `.proto` (gRPC) | non exposé au navigateur (D6) | `contracts/grpc/telemetrie.proto` |
| AsyncAPI (messages RabbitMQ, P6.1) | à ouvrir dans https://studio.asyncapi.com | `contracts/notifications/asyncapi.yaml` |

Index de tous les contrats : `contracts/README.md`. Contrôle de tous les contrats en une commande :
`PYTHON=.venv-contrats/Scripts/python bash scripts/check-contrats.sh`.

---

## 11. Fin de la démonstration

```bash
# Ctrl+C dans le terminal 1 (flux SSE)
docker compose down          # arrête la plateforme, garde les données
docker compose down -v       # ou : efface aussi les données (prochaine démo sur une base neuve)
```

---

## Rejouer la démonstration automatiquement

Le test d'intégration exécute les étapes 2 à 4, 6 et 9.1 sans intervention et vérifie chaque service :

```bash
python -X utf8 scripts/test_integration.py
```

Avec l'escalade (9.4), sur une stack démarrée avec un délai court :

```bash
ORCHESTRATEUR_DELAI_ACQUITTEMENT=PT30S docker compose up -d orchestrator
python -X utf8 scripts/test_integration.py --escalade 30
```

**Attendu** : `CONFORME`, code de sortie 0.

## Dépannage

| Symptôme | Cause et solution |
|---|---|
| `502` ou `500` juste après `up` | Les services Spring démarrent encore : attendre 30 s (`docker compose ps`, `docker compose logs -f orchestrator`). |
| Aucun événement dans le flux SSE | Le jeton a expiré (1 h, D44) : le redemander ; ou l'orchestrateur vient de redémarrer : attendre qu'il se réabonne au flux gRPC (quelques secondes). |
| `prise-en-charge` toujours `AMBULANCE` | Plus aucun créneau d'urgence libre aujourd'hui (soir, ou démo déjà jouée) : comportement prévu (P5.2) ; `docker compose down -v` pour repartir de données neuves. |
| Le simulateur lance `normal.json` au lieu du patient demandé | Ajouter `-e SCENARIO=` (vide) à `docker compose run`. |
| `base "orchestrator" inexistante` | Volume PostgreSQL créé avant P5.3 : `docker compose down -v` puis `up` (ou la commande de création de `CLAUDE.md`). |
| JSON accentué refusé par `curl` sous Windows | Écrire le corps dans un fichier UTF-8 et l'envoyer avec `--data-binary @fichier`. |
