package tn.ginf.smarthealthcare.orchestrator.workflow;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tn.ginf.smarthealthcare.orchestrator.workflow.Ports.EscaladePlanifiee;
import tn.ginf.smarthealthcare.orchestrator.workflow.Ports.EtapeTrace;
import tn.ginf.smarthealthcare.orchestrator.workflow.Ports.SuiviAlerte;

/**
 * Escalade des alertes non acquittées (P6.3, D57). Les échéances sont notées en base par {@link WorkflowAlerte} ; une
 * tâche planifiée traite celles qui sont dépassées, y compris après un redémarrage de l'orchestrateur :
 * <ol>
 *   <li>GraphQL escaladerAlerte vers l'urgentiste de garde (étape CONTROLE_ACQUITTEMENT) : la mutation n'escalade que
 *       si l'alerte est encore A_ACQUITTER, donc jamais une alerte acquittée entre-temps ;</li>
 *   <li>acquittée → clôture, rien d'autre ; escaladée → événement SSE « escalade » puis message AlerteEscaladee sur
 *       RabbitMQ (étape ESCALADE), et clôture ;</li>
 *   <li>panne (GraphQL ou courtier, après les essais prévus) → étape ECHEC, échéance reportée, nouvel essai : la
 *       mutation et le consommateur sont idempotents, l'urgentiste n'est prévenu qu'une fois.</li>
 * </ol>
 * Les étapes s'ajoutent à la trace du workflow d'origine ; son état (TERMINE, AMBULANCE, ECHEC) ne change pas.
 */
@Component
public class SurveillanceAcquittements {

    private static final Logger log = LoggerFactory.getLogger(SurveillanceAcquittements.class);
    private static final DateTimeFormatter HEURE = DateTimeFormatter.ofPattern("HH:mm");
    /** Échéances traitées par passage (les suivantes attendent le passage suivant). */
    static final int LOT = 20;

    private final Ports.Escalades escalades;
    private final Ports.SuiviAlertes suivi;
    private final Ports.DiffusionEscalade diffusion;
    private final Ports.PublicationEscalade publication;
    private final String medecin;
    private final Duration report;
    private final Tentatives tentatives;
    private final ZoneId fuseau;
    private final Clock horloge;

    @Autowired
    public SurveillanceAcquittements(Ports.Escalades escalades, Ports.SuiviAlertes suivi,
                                     Ports.DiffusionEscalade diffusion, Ports.PublicationEscalade publication,
                                     @Value("${orchestrateur.escalade.medecin}") String medecin,
                                     @Value("${orchestrateur.escalade.report}") Duration report,
                                     @Value("${orchestrateur.appels.tentatives}") int maximumEssais,
                                     @Value("${orchestrateur.appels.attente-initiale}") Duration attenteInitiale,
                                     @Value("${orchestrateur.fuseau}") String fuseau) {
        this(escalades, suivi, diffusion, publication, medecin, report,
                new Tentatives(maximumEssais, attenteInitiale, d -> Thread.sleep(d.toMillis())), fuseau, Clock.systemUTC());
    }

    SurveillanceAcquittements(Ports.Escalades escalades, Ports.SuiviAlertes suivi, Ports.DiffusionEscalade diffusion,
                              Ports.PublicationEscalade publication, String medecin, Duration report,
                              Tentatives tentatives, String fuseau, Clock horloge) {
        this.escalades = escalades;
        this.suivi = suivi;
        this.diffusion = diffusion;
        this.publication = publication;
        this.medecin = medecin;
        this.report = report;
        this.tentatives = tentatives;
        this.fuseau = ZoneId.of(fuseau);
        this.horloge = horloge;
    }

    /** Passage périodique (un seul à la fois : délai fixe entre la fin d'un passage et le début du suivant). */
    @Scheduled(fixedDelayString = "${orchestrateur.escalade.verification}",
               initialDelayString = "${orchestrateur.escalade.verification}")
    public void verifier() {
        List<EscaladePlanifiee> dues;
        try {
            dues = escalades.aEcheance(OffsetDateTime.now(horloge), LOT);
        } catch (RuntimeException e) {
            log.warn("Échéances d'acquittement illisibles (base de l'orchestrateur) : {}", e.getMessage());
            return;
        }
        dues.forEach(this::traiter);
    }

    /** Une échéance dépassée ; aucune exception ne sort (les autres échéances sont traitées quand même). */
    void traiter(EscaladePlanifiee e) {
        String id = e.alerte().id();
        try {
            OffsetDateTime debut = OffsetDateTime.now(horloge);
            long t0 = horloge.millis();
            Tentatives.Issue<SuiviAlerte> controle = tentatives.executer(false, () -> suivi.escalader(id, medecin));
            long duree = horloge.millis() - t0;
            if (!controle.reussie()) {
                tracer(e, "CONTROLE_ACQUITTEMENT", "GraphQL", debut, duree, controle.essais(), "ECHEC",
                        controle.erreur().getMessage());
                reporter(e, "CONTROLE_ACQUITTEMENT (GraphQL) : " + controle.erreur().getMessage());
                return;
            }
            SuiviAlerte s = controle.valeur();
            switch (s.statut()) {
                case "ACQUITTEE" -> {
                    tracer(e, "CONTROLE_ACQUITTEMENT", "GraphQL", debut, duree, controle.essais(), "OK",
                            "acquittée par " + s.acquitteePar() + (s.acquitteeLe() == null ? "" : " à " + heure(s.acquitteeLe()))
                                    + " : pas d'escalade");
                    escalades.clore(id, "ACQUITTEE", OffsetDateTime.now(horloge));
                    log.info("[{}] Alerte acquittée par {} : pas d'escalade", id, s.acquitteePar());
                }
                case "ESCALADEE" -> {
                    tracer(e, "CONTROLE_ACQUITTEMENT", "GraphQL", debut, duree, controle.essais(), "REFUS",
                            "non acquittée après " + duree(e.delai()) + " : escaladée vers " + s.medecin() + " (" + s.medecinId() + ")");
                    log.warn("[{}] Alerte non acquittée après {} : escalade vers {} ({})", id, duree(e.delai()), s.medecin(), s.medecinId());
                    escalader(e, s);
                }
                default -> {
                    tracer(e, "CONTROLE_ACQUITTEMENT", "GraphQL", debut, duree, controle.essais(), "ECHEC",
                            "statut inattendu après escaladerAlerte : " + s.statut());
                    reporter(e, "statut inattendu : " + s.statut());
                }
            }
        } catch (RuntimeException ex) {
            log.error("[{}] Échéance d'acquittement non traitée : {}", id, ex.getMessage());
        }
    }

    /** Alerte escaladée dans le tableau de bord : médecin prévenu en direct (SSE) puis par message (RabbitMQ). */
    private void escalader(EscaladePlanifiee e, SuiviAlerte s) {
        String id = e.alerte().id();
        OffsetDateTime maintenant = arrondi(OffsetDateTime.now(horloge));
        try {
            diffusion.escalade(new Ports.EscaladeDiffusee(id, e.alerte().patientId(), e.alerte().niveau(),
                    e.alerte().message(), e.delai(), s.medecinId(), s.medecin(), maintenant));
        } catch (RuntimeException ex) {
            log.warn("[{}] Diffusion SSE de l'escalade impossible : {}", id, ex.getMessage());
        }
        OffsetDateTime debut = OffsetDateTime.now(horloge);
        long t0 = horloge.millis();
        Tentatives.Issue<Void> envoi = tentatives.executer(false, () -> {
            publication.publier(new Ports.AlerteEscaladee(e, s.medecinId(), maintenant));
            return null;
        });
        long duree = horloge.millis() - t0;
        if (!envoi.reussie()) {
            tracer(e, "ESCALADE", "AMQP", debut, duree, envoi.essais(), "ECHEC", envoi.erreur().getMessage());
            reporter(e, "ESCALADE (AMQP) : " + envoi.erreur().getMessage());
            return;
        }
        tracer(e, "ESCALADE", "AMQP", debut, duree, envoi.essais(), "OK",
                "message alerte.escaladee publié → " + s.medecin() + " (" + s.medecinId() + ")");
        escalades.clore(id, "ESCALADEE", OffsetDateTime.now(horloge));
        log.info("[{}] Escalade publiée sur RabbitMQ (alerte.escaladee)", id);
    }

    private void reporter(EscaladePlanifiee e, String erreur) {
        OffsetDateTime suivante = OffsetDateTime.now(horloge).plus(report);
        log.warn("[{}] Escalade reportée à {} : {}", e.alerte().id(), heure(suivante), erreur);
        escalades.reporter(e.alerte().id(), suivante, tronquer(erreur));
    }

    private void tracer(EscaladePlanifiee e, String nom, String service, OffsetDateTime debut, long dureeMs, int essais,
                        String statut, String detail) {
        try {
            escalades.tracer(e.workflowId(), new EtapeTrace(0, nom, service, debut, dureeMs, essais, statut, tronquer(detail)));
        } catch (RuntimeException ex) {
            log.warn("[{}] Trace impossible : {}", e.alerte().id(), ex.getMessage());
        }
    }

    /** « 5 min », « 30 s » : délai lisible dans la trace. */
    static String duree(Duration d) {
        if (d.toSeconds() % 60 == 0) {
            return d.toMinutes() + " min";
        }
        return d.toSeconds() + " s";
    }

    private String heure(OffsetDateTime d) {
        return d.atZoneSameInstant(fuseau).format(HEURE);
    }

    private OffsetDateTime arrondi(OffsetDateTime d) {
        return d.atZoneSameInstant(fuseau).toOffsetDateTime().truncatedTo(ChronoUnit.SECONDS);
    }

    private static String tronquer(String texte) {
        return texte == null || texte.length() <= 500 ? texte : texte.substring(0, 497) + "…";
    }
}
