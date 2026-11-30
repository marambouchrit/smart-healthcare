package tn.ginf.smarthealthcare.orchestrator.workflow;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Optional;

/**
 * Ce dont le workflow a besoin, indépendamment des protocoles : chaque interface est implémentée par un client
 * (SOAP, REST, GraphQL) dans le paquet « clients ». Les tests les remplacent par des faux services.
 */
public final class Ports {

    private Ports() {}

    /** Alerte reçue du service de télémétrie (gRPC), convertie en types Java. */
    public record AlerteRecue(String id, String patientId, String niveau, String type, double valeur, double seuil,
                              String message, OffsetDateTime horodatage) {}

    /** codeVignette, tauxRemboursement et dateFin sont null si le patient n'est pas affilié. */
    public record Droits(String statut, boolean priseEnCharge, Integer tauxRemboursement, String motif,
                         String codeVignette, LocalDate dateFin) {}

    public record RendezVousUrgence(String id, OffsetDateTime debut) {}

    /** Ambulance envoyée au domicile (POST /api/ambulances, P5.2). */
    public record InterventionAmbulance(String id, OffsetDateTime arriveeEstimee) {}

    /** Dernière valeur d'un type de mesure, relayée vers le tableau de bord (P2.GRPC.5, D18). */
    public record ConstanteMesuree(String type, double valeur, OffsetDateTime horodatage) {}

    /** Étape 2 — SOAP : droits CNAM du patient. */
    public interface Dossier {
        Droits verifierDroits(String patientId, LocalDate datePrestation);
    }

    /** Étape 3 — REST : créneau d'urgence ; vide si aucun créneau libre (HTTP 409) → ambulance (P5.2). */
    public interface Portail {
        Optional<RendezVousUrgence> reserverUrgence(AlerteRecue alerte, boolean aRegulariser);

        InterventionAmbulance envoyerAmbulance(AlerteRecue alerte, boolean aRegulariser);
    }

    /**
     * Résultat d'un workflow diffusé au client web (contracts/sse, événement « prise-en-charge ») ;
     * rendez-vous renseigné si etat = TERMINE, ambulance si etat = AMBULANCE, fiche sauf si ECHEC (D53).
     */
    public record PriseEnCharge(String alerteId, String patientId, String etat, boolean aRegulariser,
                                String rendezVousId, OffsetDateTime debutRendezVous, String ficheId,
                                String interventionId, OffsetDateTime arriveeEstimee, OffsetDateTime horodatage) {}

    /** Alertes et résultats poussés en direct au client web (SSE, P3.5, D6) ; ne doit jamais bloquer le workflow. */
    public interface Diffusion {
        void alerte(AlerteRecue alerte);

        void priseEnCharge(PriseEnCharge resultat);
    }

    /** Étape 4 — GraphQL : vue consolidée du tableau de bord. */
    public interface TableauDeBord {
        void enregistrerAlerte(AlerteRecue alerte);

        /** Dernier résultat de la vérification CNAM, affiché dans le dossier consolidé. */
        void mettreAJourCouverture(String patientId, Droits droits);

        /**
         * Fiche d'urgence : soit un rendez-vous (CONSULTATION_URGENCE), soit une ambulance (AMBULANCE, P5.2) ;
         * l'autre vaut null. commentaire : ambulance et/ou régularisation (P5.1), null sinon.
         */
        String creerFicheUrgence(AlerteRecue alerte, boolean aRegulariser, String commentaire,
                                 RendezVousUrgence rendezVous, InterventionAmbulance ambulance);

        /** Dernières constantes d'un patient (mutation enregistrerConstantes). */
        void enregistrerConstantes(String patientId, java.util.List<ConstanteMesuree> constantes);
    }

    /**
     * Fin d'un workflow annoncée aux autres applications par message (P6.1, D56) : contrat
     * contracts/notifications/asyncapi.yaml, message PriseEnChargeTerminee. erreur : cause d'un ECHEC, null sinon.
     */
    public record PriseEnChargeTerminee(AlerteRecue alerte, PriseEnCharge resultat, String erreur) {}

    /**
     * Publication asynchrone sur RabbitMQ (P6.1, D56) : l'orchestrateur attend la confirmation du courtier, jamais le
     * destinataire. Une panne lève {@link ServiceIndisponibleException} ; elle ne change pas l'état du workflow.
     */
    public interface Notifications {
        void publier(PriseEnChargeTerminee message);
    }

    // ------------------------------------------------------------------ P6.3 (D57) : compensation et escalade

    /**
     * Compensation (saga) : annulation du rendez-vous d'urgence réservé quand une étape suivante échoue
     * (REST DELETE /api/rendez-vous/{id}). Idempotente : un rendez-vous déjà supprimé (404) n'est pas une erreur.
     */
    public interface Compensation {
        void annulerRendezVous(String rendezVousId);
    }

    /**
     * Suivi d'une alerte dans le tableau de bord, après la mutation escaladerAlerte : statut A_ACQUITTER, ESCALADEE ou
     * ACQUITTEE ; médecin prévenu (« Dr Prénom Nom ») si l'alerte a été escaladée.
     */
    public record SuiviAlerte(String statut, String acquitteePar, OffsetDateTime acquitteeLe, String medecinId,
                              String medecin) {}

    /** GraphQL escaladerAlerte : n'escalade que si l'alerte est encore A_ACQUITTER, renvoie son suivi. */
    public interface SuiviAlertes {
        SuiviAlerte escalader(String alerteId, String medecinId);
    }

    /** Échéance d'acquittement d'une alerte, conservée dans la base de l'orchestrateur (reprise après redémarrage). */
    public record EscaladePlanifiee(long workflowId, AlerteRecue alerte, String etatPriseEnCharge,
                                    java.time.Duration delai, OffsetDateTime echeance) {}

    /** Échéances d'acquittement en attente (table escalade) et étapes ajoutées à la trace après la fin du workflow. */
    public interface Escalades {
        void planifier(EscaladePlanifiee escalade);

        /** Échéances EN_ATTENTE dépassées, les plus anciennes d'abord. */
        java.util.List<EscaladePlanifiee> aEcheance(OffsetDateTime maintenant, int limite);

        /** Panne pendant le traitement : nouvel essai à la nouvelle échéance. */
        void reporter(String alerteId, OffsetDateTime nouvelleEcheance, String erreur);

        /** Traitement terminé : ESCALADEE (urgentiste prévenu) ou ACQUITTEE (acquittée à temps). */
        void clore(String alerteId, String statut, OffsetDateTime le);

        /** Étape ajoutée à la fin de la trace du workflow (l'ordre fourni est ignoré : suivant le dernier). */
        void tracer(long workflowId, EtapeTrace etape);
    }

    /** Événement SSE « escalade » (contracts/sse/README.md). */
    public record EscaladeDiffusee(String alerteId, String patientId, String niveau, String message,
                                   java.time.Duration delai, String medecinId, String medecin, OffsetDateTime horodatage) {}

    public interface DiffusionEscalade {
        void escalade(EscaladeDiffusee escalade);
    }

    /** Message AlerteEscaladee (contracts/notifications/asyncapi.yaml). */
    public record AlerteEscaladee(EscaladePlanifiee escalade, String medecinId, OffsetDateTime escaladeeLe) {}

    /** Publication confirmée par le courtier ; panne → {@link ServiceIndisponibleException}. */
    public interface PublicationEscalade {
        void publier(AlerteEscaladee message);
    }

    /** Une étape tracée (contrat contracts/orchestrateur/workflows-openapi.yaml, schéma Etape). */
    public record EtapeTrace(int ordre, String nom, String service, OffsetDateTime debut, long dureeMs, int tentatives,
                             String statut, String detail) {}

    /**
     * Trace de chaque instance de workflow (P5.3, D54), écrite dans la base de l'orchestrateur ; comme la diffusion,
     * une panne de la trace n'interrompt jamais la prise en charge.
     */
    public interface Traces {
        /** Nouvelle instance EN_COURS ; renvoie son identifiant interne. */
        long demarrer(AlerteRecue alerte, OffsetDateTime debut);

        void etape(long workflowId, EtapeTrace etape);

        /** Fin de l'instance (instant précis, pour la durée) : état final, résultats et cause de l'échec éventuel. */
        void terminer(long workflowId, PriseEnCharge resultat, String erreur, OffsetDateTime fin);
    }
}
