package tn.ginf.smarthealthcare.orchestrator.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tn.ginf.smarthealthcare.orchestrator.workflow.WorkflowAlerte.Etat;

/** Étape NOTIFICATION (P6.1, D56) : publiée à la fin de chaque workflow, sans jamais changer la prise en charge. */
class WorkflowNotificationTest {

    /** Faux services, fausse trace et fausse diffusion de P5.3 (réglables). */
    final WorkflowRobustesseTest f = new WorkflowRobustesseTest();
    final List<Ports.PriseEnChargeTerminee> publies = new ArrayList<>();
    int pannesCourtier;
    int appelsCourtier;

    final Ports.Notifications courtier = m -> {
        appelsCourtier++;
        if (appelsCourtier <= pannesCourtier) {
            throw new ServiceIndisponibleException("RabbitMQ", false, "connexion impossible", null);
        }
        publies.add(m);
    };

    WorkflowAlerte workflow() {
        return new WorkflowAlerte(f.dossier, f.portail, f.tableauDeBord, f.diffusion, f.traces, courtier,
                Tentatives.sansAttente(3), "Africa/Tunis", WorkflowRobustesseTest.HORLOGE);
    }

    @Test
    void workflowTermineMessagePublieEtEtapeTracee() {
        var r = workflow().traiter(WorkflowRobustesseTest.ALERTE);
        assertThat(r.etat()).isEqualTo(Etat.TERMINE);
        assertThat(publies).hasSize(1);
        var m = publies.get(0);
        assertThat(m.alerte()).isEqualTo(WorkflowRobustesseTest.ALERTE);
        assertThat(m.resultat().etat()).isEqualTo("TERMINE");
        assertThat(m.resultat().rendezVousId()).isEqualTo("RDV-000001");
        assertThat(m.resultat().ficheId()).isEqualTo("FIC-000001");
        assertThat(m.erreur()).isNull();
        assertThat(f.etapes).extracting(WorkflowRobustesseTest::resume).last()
                .isEqualTo("7 NOTIFICATION AMQP x1 OK message prise-en-charge.termine publié");
        // la trace est terminée après la publication, puis le résultat est diffusé en SSE
        assertThat(f.fins).last().isEqualTo("fin TERMINE");
        assertThat(f.diffuses).containsExactly("alerte", "TERMINE");
    }

    @Test
    void ambulanceEtEchecSontAussiPublies() {
        f.rdv = Optional.empty();
        workflow().traiter(WorkflowRobustesseTest.ALERTE);
        assertThat(publies.get(0).resultat().etat()).isEqualTo("AMBULANCE");
        assertThat(publies.get(0).resultat().interventionId()).isEqualTo("AMB-000001");

        publies.clear();
        f.pannesSoap = 99;
        var r = workflow().traiter(WorkflowRobustesseTest.ALERTE);
        assertThat(r.etat()).isEqualTo(Etat.ECHEC);
        assertThat(publies).hasSize(1);
        assertThat(publies.get(0).resultat().etat()).isEqualTo("ECHEC");
        assertThat(publies.get(0).erreur()).isEqualTo("DROITS_CNAM (SOAP) après 3 essais : SOAP indisponible : pas de réponse");
    }

    @Test
    void courtierQuiRepondAuTroisiemeEssai() {
        pannesCourtier = 2;
        var r = workflow().traiter(WorkflowRobustesseTest.ALERTE);
        assertThat(r.etat()).isEqualTo(Etat.TERMINE);
        assertThat(publies).hasSize(1);
        assertThat(f.etapes).extracting(WorkflowRobustesseTest::resume).last()
                .isEqualTo("7 NOTIFICATION AMQP x3 OK message prise-en-charge.termine publié");
    }

    @Test
    void courtierEnPanneLaPriseEnChargeResteTermineeEtDiffusee() {
        pannesCourtier = 99;
        var r = workflow().traiter(WorkflowRobustesseTest.ALERTE);
        assertThat(r.etat()).isEqualTo(Etat.TERMINE);
        assertThat(r.rendezVousId()).isEqualTo("RDV-000001");
        assertThat(appelsCourtier).isEqualTo(3);
        assertThat(publies).isEmpty();
        assertThat(f.etapes).extracting(WorkflowRobustesseTest::resume).last()
                .isEqualTo("7 NOTIFICATION AMQP x3 ECHEC RabbitMQ indisponible : connexion impossible");
        assertThat(f.fins).last().isEqualTo("fin TERMINE");
        assertThat(f.diffuses).containsExactly("alerte", "TERMINE");
    }
}
