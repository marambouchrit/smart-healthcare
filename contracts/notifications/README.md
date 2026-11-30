# Contrats du service Notifications (P6.1, D56)

| Fichier | Rôle |
|---|---|
| [`asyncapi.yaml`](asyncapi.yaml) | **Message asynchrone** `PriseEnChargeTerminee` (AsyncAPI 3.0.0, binding AMQP 0.3.0) : publié par l'orchestrateur, consommé par le service Notifications |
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

## Règles des destinataires

| Destinataire | Canal (simulé) | Quand |
|---|---|---|
| Médecin traitant du patient (`medecins.json`) | E-mail | Chaque workflow terminé : TERMINE, AMBULANCE, ECHEC |
| Contact familial (`patients.json`, `contactUrgence`) | SMS | Alerte CRITIQUE, ou ambulance envoyée |

Un message reçu deux fois (même `alerteId`) ne crée pas de nouvelle notification (idempotence).

## Contrôle

`node scripts/check-asyncapi.mjs` (inclus dans `bash scripts/check-contrats.sh`).
