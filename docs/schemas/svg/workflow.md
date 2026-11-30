# Workflow de prise en charge d'une alerte

Le processus métier est modélisé en **BPMN 2.0** dans [`workflow-prise-en-charge.bpmn`](workflow-prise-en-charge.bpmn)
(à ouvrir dans Camunda Modeler ou sur https://demo.bpmn.io). Il est exécuté par le code de l'orchestrateur
(`WorkflowAlerte`, orchestration codée, D9), et chaque instance est tracée (`GET /orchestrator/workflows`, D54).

Le diagramme de séquence ci-dessous montre le même scénario, message par message, avec l'orchestration enrichie de
P6.3 (D57) : compensation du rendez-vous si une étape suivante échoue, puis escalade de l'alerte si aucun médecin ne
l'a acquittée dans le délai.

![diagram](./workflow-1.svg)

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
