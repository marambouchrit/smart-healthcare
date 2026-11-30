package tn.ginf.smarthealthcare.orchestrator.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tn.ginf.smarthealthcare.orchestrator.workflow.Ports.AlerteRecue;
import tn.ginf.smarthealthcare.orchestrator.workflow.Ports.Droits;
import tn.ginf.smarthealthcare.orchestrator.workflow.Ports.EscaladePlanifiee;
import tn.ginf.smarthealthcare.orchestrator.workflow.Ports.EtapeTrace;
import tn.ginf.smarthealthcare.orchestrator.workflow.Ports.InterventionAmbulance;
import tn.ginf.smarthealthcare.orchestrator.workflow.Ports.RendezVousUrgence;
import tn.ginf.smarthealthcare.orchestrator.workflow.WorkflowAlerte.Etat;

/**
 * P6.3 (D57) côté workflow : compensation (saga) — le rendez-vous réservé est annulé si une étape suivante échoue —
 * et planification de l'échéance d'acquittement de chaque alerte enregistrée dans le tableau de bord.
 */
class WorkflowCompensationTest {

    final WorkflowRobustesseTest f = new WorkflowRobustesseTest();

    // ---------- tableau de bord réglable : étape en échec ----------
    String etapeEnPanne;
    final Ports.TableauDeBord tableauDeBord = new Ports.TableauDeBord() {
        public void enregistrerAlerte(AlerteRecue a) { panne("ALERTE"); }
        public void mettreAJourCouverture(String p, Droits d) { panne("COUVERTURE"); }
        public void enregistrerConstantes(String p, List<Ports.ConstanteMesuree> c) {}
        public String creerFicheUrgence(AlerteRecue a, boolean r, String c, RendezVousUrgence v, InterventionAmbulance m) {
            panne("FICHE");
            return "FIC-000001";
        }
        void panne(String etape) {
            if (etape.equals(etapeEnPanne)) throw new ServiceIndisponibleException("GraphQL", false, "connexion impossible", null);
        }
    };

    // ---------- compensation réglable ----------
    final List<String> annules = new ArrayList<>();
    int pannesAnnulation;
    int appelsAnnulation;
    final Ports.Compensation compensation = id -> {
        if (++appelsAnnulation <= pannesAnnulation) throw new ServiceIndisponibleException("REST", true, "pas de réponse", null);
        annules.add(id);
    };

    // ---------- fausses échéances ----------
    final List<EscaladePlanifiee> planifiees = new ArrayList<>();
    final Ports.Escalades escalades = new Ports.Escalades() {
        public void planifier(EscaladePlanifiee e) { planifiees.add(e); }
        public List<EscaladePlanifiee> aEcheance(OffsetDateTime m, int l) { return List.of(); }
        public void reporter(String a, OffsetDateTime e, String err) {}
        public void clore(String a, String s, OffsetDateTime le) {}
        public void tracer(long w, EtapeTrace e) {}
    };

    WorkflowAlerte workflow() {
        return new WorkflowAlerte(f.dossier, f.portail, tableauDeBord, f.diffusion, f.traces, Tentatives.sansAttente(3),
                "Africa/Tunis", WorkflowRobustesseTest.HORLOGE)
                .avecCompensationEtEscalade(compensation, escalades, Duration.ofMinutes(5));
    }

    @Test
    void ficheEnEchecLeRendezVousEstAnnule() {
        etapeEnPanne = "FICHE";
        var r = workflow().traiter(WorkflowRobustesseTest.ALERTE);
        assertThat(r.etat()).isEqualTo(Etat.ECHEC);
        assertThat(r.rendezVousId()).isNull();
        assertThat(annules).containsExactly("RDV-000001");
        assertThat(f.etapes).extracting(WorkflowRobustesseTest::resume).containsSubsequence(
                "3 CRENEAU_URGENCE REST x1 OK RDV-000001 à 08:00",
                "6 FICHE_URGENCE GraphQL x3 ECHEC GraphQL indisponible : connexion impossible",
                "7 COMPENSATION REST x1 OK RDV-000001 annulé (créneau libéré) après l'échec");
        assertThat(f.fins).last().isEqualTo("fin ECHEC : FICHE_URGENCE (GraphQL) après 3 essais : GraphQL indisponible : connexion impossible"
                + " — compensation : rendez-vous RDV-000001 annulé");
        assertThat(f.diffuses).containsExactly("alerte", "ECHEC");
    }

    @Test
    void alerteTableauDeBordEnEchecAussiCompensee() {
        etapeEnPanne = "ALERTE";
        var r = workflow().traiter(WorkflowRobustesseTest.ALERTE);
        assertThat(r.etat()).isEqualTo(Etat.ECHEC);
        assertThat(annules).containsExactly("RDV-000001");
        // l'alerte n'est pas dans le tableau de bord : aucun médecin ne peut l'acquitter, pas d'échéance
        assertThat(planifiees).isEmpty();
    }

    @Test
    void annulationReessayeePuisReussie() {
        etapeEnPanne = "COUVERTURE";
        pannesAnnulation = 2;
        workflow().traiter(WorkflowRobustesseTest.ALERTE);
        assertThat(annules).containsExactly("RDV-000001");
        assertThat(f.etapes).extracting(WorkflowRobustesseTest::resume).last()
                .isEqualTo("6 COMPENSATION REST x3 OK RDV-000001 annulé (créneau libéré) après l'échec");
    }

    @Test
    void annulationImpossibleSignaleeDansLaCause() {
        etapeEnPanne = "FICHE";
        pannesAnnulation = 99;
        var r = workflow().traiter(WorkflowRobustesseTest.ALERTE);
        assertThat(r.etat()).isEqualTo(Etat.ECHEC);
        assertThat(f.etapes).extracting(WorkflowRobustesseTest::resume).last()
                .isEqualTo("7 COMPENSATION REST x3 ECHEC REST indisponible : pas de réponse");
        assertThat(f.fins).last().asString().endsWith("— compensation impossible : rendez-vous RDV-000001 à annuler à la main");
    }

    @Test
    void aucuneCompensationSansRendezVous() {
        // SOAP en panne : rien n'a été réservé
        f.pannesSoap = 99;
        workflow().traiter(WorkflowRobustesseTest.ALERTE);
        assertThat(appelsAnnulation).isZero();
        assertThat(f.etapes).extracting(EtapeTrace::nom).doesNotContain("COMPENSATION");

        // ambulance envoyée puis fiche en échec : une ambulance n'est jamais rappelée
        f.pannesSoap = 0;
        f.rdv = Optional.empty();
        etapeEnPanne = "FICHE";
        var r = workflow().traiter(WorkflowRobustesseTest.ALERTE);
        assertThat(r.etat()).isEqualTo(Etat.ECHEC);
        assertThat(appelsAnnulation).isZero();
    }

    @Test
    void echeanceDAcquittementPlanifieeQuelQueSoitLEtat() {
        var r = workflow().traiter(WorkflowRobustesseTest.ALERTE);
        assertThat(r.etat()).isEqualTo(Etat.TERMINE);
        assertThat(planifiees).hasSize(1);
        EscaladePlanifiee e = planifiees.get(0);
        assertThat(e.workflowId()).isEqualTo(7);
        assertThat(e.alerte()).isEqualTo(WorkflowRobustesseTest.ALERTE);
        assertThat(e.etatPriseEnCharge()).isEqualTo("TERMINE");
        assertThat(e.delai()).isEqualTo(Duration.ofMinutes(5));
        assertThat(e.echeance().toInstant()).isEqualTo(WorkflowRobustesseTest.HORLOGE.instant().plusSeconds(300));

        // échec après l'enregistrement de l'alerte : elle doit quand même être acquittée
        planifiees.clear();
        etapeEnPanne = "FICHE";
        workflow().traiter(WorkflowRobustesseTest.ALERTE);
        assertThat(planifiees).extracting(EscaladePlanifiee::etatPriseEnCharge).containsExactly("ECHEC");
    }

    @Test
    void sansTraceAucuneEcheance() {
        Ports.Traces enPanne = new Ports.Traces() {
            public long demarrer(AlerteRecue a, OffsetDateTime d) { throw new IllegalStateException("base indisponible"); }
            public void etape(long id, EtapeTrace e) {}
            public void terminer(long id, Ports.PriseEnCharge r, String err, OffsetDateTime fin) {}
        };
        var r = new WorkflowAlerte(f.dossier, f.portail, tableauDeBord, f.diffusion, enPanne, Tentatives.sansAttente(3),
                "Africa/Tunis", WorkflowRobustesseTest.HORLOGE)
                .avecCompensationEtEscalade(compensation, escalades, Duration.ofMinutes(5))
                .traiter(WorkflowRobustesseTest.ALERTE);
        assertThat(r.etat()).isEqualTo(Etat.TERMINE);
        assertThat(planifiees).isEmpty();
    }
}
