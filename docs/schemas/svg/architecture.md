# Architecture microservices

Une seule porte d'entrée (la gateway), quatre services qui ne s'appellent jamais entre eux, et un orchestrateur qui est
le seul à enchaîner les appels (couplage lâche, D5). Chaque service a sa propre base dans le même conteneur PostgreSQL.

![diagram](./architecture-1.svg)

| Composant | Techno | Rôle | Contrat |
|---|---|---|---|
| API Gateway | Spring Cloud Gateway (WebFlux) | Seul port publié ; émet et vérifie le JWT ; routes vers les services et le client | — (D43, D44, D51) |
| Client web | Angular 21 servi par nginx | Écrans patient, médecin (alertes en direct), administrateur | — (D48–D50) |
| Dossier & CNAM | Spring Boot + Apache CXF | Droits CNAM, feuilles de soins, historique certifié, comparaison de garanties | WSDL + XSD |
| Portail & RDV | Spring Boot + Spring MVC + JPA | Créneaux, rendez-vous, profil, ordonnances, urgences, ambulances | OpenAPI |
| Tableau de bord | Spring for GraphQL + JDBC | Vue consolidée des patients : constantes, alertes, couverture, fiches | SDL |
| Télémétrie | Python + grpcio | Reçoit les mesures, détecte et diffuse les alertes | `.proto` |
| Orchestrateur | Spring Boot | Workflow de prise en charge (compensation du rendez-vous, escalade des alertes non acquittées, P6.3), relais des constantes, flux SSE, trace | SSE, OpenAPI de la trace |
| Capteurs IoT | Python | Scénarios de mesures (normal, alertes, afflux) | `.proto` |
| RabbitMQ (P6.1) | Courtier AMQP 0.9.1 | Transporte les messages de fin de workflow, même si le destinataire est arrêté | AsyncAPI |
| Notifications (P6.1) | Spring Boot + Spring AMQP + JDBC | Prévient (simulé) le médecin traitant, la famille et, en cas d'escalade, l'urgentiste de garde (P6.3) ; lecture `GET /notifications` | AsyncAPI + OpenAPI |

Règle d'architecture : aucun service ne lit la base d'un autre ni ne l'appelle ; seul l'orchestrateur relie
SOAP, REST, GraphQL et gRPC. La flèche en pointillés est **asynchrone** (P6.1) : l'orchestrateur dépose un message
dans RabbitMQ et continue, le service Notifications le lit quand il est disponible.
