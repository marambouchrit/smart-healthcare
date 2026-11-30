# Workflow de prise en charge d'une alerte

Le processus métier est modélisé en **BPMN 2.0** dans [`workflow-prise-en-charge.bpmn`](workflow-prise-en-charge.bpmn)
(à ouvrir dans Camunda Modeler ou sur https://demo.bpmn.io). Il est exécuté par le code de l'orchestrateur
(`WorkflowAlerte`, orchestration codée, D9), et chaque instance est tracée (`GET /orchestrator/workflows`, D54).

Le diagramme de séquence ci-dessous montre le même scénario, message par message, avec l'orchestration enrichie de
P6.3 (D57) : compensation du rendez-vous si une étape suivante échoue, puis escalade de l'alerte si aucun médecin ne
l'a acquittée dans le délai.

```mermaid
sequenceDiagram
    autonumber
    participant C as Capteur IoT
    participant T as Télémétrie (gRPC)
    participant O as Orchestrateur
    participant S as Dossier & CNAM (SOAP)
    participant R as Portail (REST)
    participant G as Tableau de bord (GraphQL)
    participant W as Client web (SSE)
    participant Q as RabbitMQ
    participant N as Notifications

    C->>T: EnvoyerMesures (FC 165 bpm)
    T-->>O: SuivreAlertes : alerte CRITIQUE (seuil 140 bpm)
    O-->>W: SSE « alerte »
    O->>S: verifierDroitsCNAM (patient, lettre-clé C, date)
    S-->>O: OUVERTS / EXPIRES / NON_AFFILIE
    Note over O: droits non ouverts → « à régulariser »<br/>(les soins ne sont jamais bloqués, D52)
    O->>R: POST /api/urgences
    alt créneau d'urgence libre
        R-->>O: 201 rendez-vous RDV-…
    else aucun créneau (409)
        R-->>O: 409 aucun-creneau
        O->>R: POST /api/ambulances
        R-->>O: 201 intervention AMB-…, arrivée estimée
    end
    O->>G: enregistrerAlerte, mettreAJourCouverture
    O->>G: creerFicheUrgence (CONSULTATION_URGENCE ou AMBULANCE)
    G-->>O: fiche FIC-…
    opt étape GraphQL en échec après la réservation (compensation, P6.3)
        O->>R: DELETE /api/rendez-vous/{id}
        R-->>O: 204 (créneau libéré) → workflow ECHEC
    end
    O-)Q: AMQP PriseEnChargeTerminee (persistant, confirmé)
    O-->>W: SSE « prise-en-charge » (TERMINE / AMBULANCE / ECHEC)
    Q-)N: file notifications.prises-en-charge (quand N est disponible)
    Note over N: médecin traitant (e-mail), famille (SMS) — simulé
    Note over O: échéance d'acquittement notée en base (5 min)
    opt le médecin clique « Acquitter » (client web)
        W->>G: acquitterAlerte → ACQUITTEE
    end
    O->>G: à l'échéance : escaladerAlerte (MED-004)
    alt alerte déjà acquittée
        G-->>O: ACQUITTEE → rien à faire
    else non acquittée
        G-->>O: ESCALADEE vers Dr Leila Jaziri
        O-->>W: SSE « escalade »
        O-)Q: AMQP AlerteEscaladee (clé alerte.escaladee)
        Q-)N: file notifications.escalades
        Note over N: urgentiste de garde (e-mail + SMS) — simulé
    end
    Note over O,G: chaque appel : délais 2 s / 5 s, 3 essais sûrs,<br/>étape en échec → ECHEC tracé et diffusé (D54)
```

| Étape (trace) | Service | Opération | Nouvel essai si panne |
|---|---|---|---|
| ALERTE_RECUE | gRPC | `SuivreAlertes` (niveau ≥ URGENT) | — (reconnexion toutes les 5 s) |
| DROITS_CNAM | SOAP | `verifierDroitsCNAM` | oui (lecture) |
| CRENEAU_URGENCE | REST | `POST /api/urgences` (REFUS = 409) | seulement si la requête n'est pas partie |
| AMBULANCE | REST | `POST /api/ambulances` | seulement si la requête n'est pas partie |
| ALERTE_TABLEAU_DE_BORD | GraphQL | `enregistrerAlerte` | oui (idempotent) |
| COUVERTURE | GraphQL | `mettreAJourCouverture` | oui (idempotent) |
| FICHE_URGENCE | GraphQL | `creerFicheUrgence` | seulement si la requête n'est pas partie |
| NOTIFICATION (P6.1) | AMQP | publication confirmée sur RabbitMQ | oui (le consommateur est idempotent) ; un échec ne change pas l'état |
| COMPENSATION (P6.3) | REST | `DELETE /api/rendez-vous/{id}` après un échec qui suit la réservation | oui (404 = déjà annulé) ; un échec est signalé dans la cause (« à annuler à la main ») |
| CONTROLE_ACQUITTEMENT (P6.3) | GraphQL | `escaladerAlerte` à l'échéance (OK = acquittée à temps, REFUS = escaladée) | oui (idempotent) ; panne → échéance reportée de 30 s |
| ESCALADE (P6.3) | AMQP | message `AlerteEscaladee` confirmé par le courtier | oui (consommateur idempotent) ; panne → échéance reportée de 30 s |

Les étapes CONTROLE_ACQUITTEMENT et ESCALADE s'ajoutent à la trace après la fin du workflow (son état ne change pas).
Les échéances sont conservées dans la base de l'orchestrateur (table `escalade`) : un redémarrage ne les perd pas.
