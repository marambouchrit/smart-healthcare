# Contrats du service Notifications (P6.1, D56 ; escalade P6.3, D57)

| Fichier | Rôle |
|---|---|
| [`asyncapi.yaml`](asyncapi.yaml) | **Messages asynchrones** `PriseEnChargeTerminee` et `AlerteEscaladee` (AsyncAPI 3.0.0, binding AMQP 0.3.0) : publiés par l'orchestrateur, consommés par le service Notifications |
| [`notifications-openapi.yaml`](notifications-openapi.yaml) | Lecture des notifications envoyées : `GET /notifications` (OpenAPI 3.0.3) |

## Chemin d'un message

```
 Orchestrateur ── publie (persistant, confirmé) ──► exchange topic « smart-healthcare.prises-en-charge »
                   clé prise-en-charge.termine | .ambulance | .echec
                                                         │ liaison « prise-en-charge.# »
                                                         ▼
                                       file durable « notifications.prises-en-charge »
                                                         │ ack manuel après enregistrement
                                                         ▼
                                              Service Notifications ──► base « notifications »
                                                         │ message illisible : rejet sans redistribution
                                                         ▼
                      exchange « smart-healthcare.prises-en-charge.dlx » → file « notifications.prises-en-charge.rejetes »
```

Escalade (P6.3, D57) : alerte non acquittée dans le délai → l'orchestrateur publie `AlerteEscaladee` sur le même
exchange avec la clé `alerte.escaladee` → file durable « notifications.escalades » (même file de lettres mortes).

## Règles des destinataires

| Destinataire | Canal (simulé) | Quand |
|---|---|---|
| Médecin traitant du patient (`medecins.json`) | E-mail | Chaque workflow terminé : TERMINE, AMBULANCE, ECHEC |
| Contact familial (`patients.json`, `contactUrgence`) | SMS | Alerte CRITIQUE, ou ambulance envoyée |
| Urgentiste de garde (`medecins.json`, MED-004 par défaut) | E-mail **et** SMS | Alerte non acquittée dans le délai (message `AlerteEscaladee`, motif `ESCALADE`) |

Un message reçu deux fois (même `alerteId` et même motif) ne crée pas de nouvelle notification (idempotence).

## Contrôle

`node scripts/check-asyncapi.mjs` (inclus dans `bash scripts/check-contrats.sh`).
