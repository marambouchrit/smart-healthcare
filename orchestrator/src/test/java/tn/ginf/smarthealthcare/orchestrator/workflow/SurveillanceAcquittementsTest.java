package tn.ginf.smarthealthcare.orchestrator.workflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tn.ginf.smarthealthcare.orchestrator.workflow.Ports.EscaladePlanifiee;
import tn.ginf.smarthealthcare.orchestrator.workflow.Ports.EtapeTrace;
import tn.ginf.smarthealthcare.orchestrator.workflow.Ports.SuiviAlerte;

/** P6.3 (D57) : traitement des échéances d'acquittement dépassées (escalade, acquittement à temps, pannes). */
class SurveillanceAcquittementsTest {

    static final EscaladePlanifiee ECHEANCE = new EscaladePlanifiee(7, WorkflowRobustesseTest.ALERTE, "TERMINE",
            Duration.ofMinutes(5), OffsetDateTime.parse("2026-11-22T18:15:01+01:00"));
    static final SuiviAlerte ESCALADEE = new SuiviAlerte("ESCALADEE", null, null, "MED-004", "Dr Leila Jaziri");

    // ---------- fausses échéances ----------
    List<EscaladePlanifiee> dues = new ArrayList<>(List.of(ECHEANCE));
    final List<String> journal = new ArrayList<>();
    final List<EtapeTrace> etapes = new ArrayList<>();
    final Ports.Escalades escalades = new Ports.Escalades() {
        public void planifier(EscaladePlanifiee e) {}
        public List<EscaladePlanifiee> aEcheance(OffsetDateTime m, int l) { return dues; }
        public void reporter(String a, OffsetDateTime e, String err) { journal.add("reportée " + a + " à " + e.toInstant() + " : " + err); }
        public void clore(String a, String s, OffsetDateTime le) { journal.add("close " + a + " " + s); }
        public void tracer(long w, EtapeTrace e) { assertThat(w).isEqualTo(7); etapes.add(e); }
    };

    // ---------- faux tableau de bord, SSE, courtier ----------
    SuiviAlerte reponse = ESCALADEE;
    int pannesGraphql;
    int appelsGraphql;
    final List<String> escaladees = new ArrayList<>();
    final Ports.SuiviAlertes suivi = (alerte, medecin) -> {
        appelsGraphql++;
        if (appelsGraphql <= pannesGraphql) throw new ServiceIndisponibleException("GraphQL", true, "pas de réponse", null);
        escaladees.add(alerte + "→" + medecin);
        return reponse;
    };
    final List<Ports.EscaladeDiffusee> diffusees = new ArrayList<>();
    final Ports.DiffusionEscalade sse = diffusees::add;
    int pannesCourtier;
    int appelsCourtier;
    final List<Ports.AlerteEscaladee> publies = new ArrayList<>();
    final Ports.PublicationEscalade courtier = m -> {
        appelsCourtier++;
        if (appelsCourtier <= pannesCourtier) throw new ServiceIndisponibleException("RabbitMQ", false, "connexion impossible", null);
        publies.add(m);
    };

    SurveillanceAcquittements surveillance() {
        return new SurveillanceAcquittements(escalades, suivi, sse, courtier, "MED-004", Duration.ofSeconds(30),
                Tentatives.sansAttente(3), "Africa/Tunis", WorkflowRobustesseTest.HORLOGE);
    }

    static String resume(EtapeTrace e) {
        return e.nom() + " " + e.service() + " x" + e.tentatives() + " " + e.statut() + " " + e.detail();
    }

    @Test
    void alerteNonAcquitteeEscaladeeVersLUrgentiste() {
        surveillance().verifier();
        assertThat(escaladees).containsExactly("ALR-000001→MED-004");
        assertThat(etapes).extracting(SurveillanceAcquittementsTest::resume).containsExactly(
                "CONTROLE_ACQUITTEMENT GraphQL x1 REFUS non acquittée après 5 min : escaladée vers Dr Leila Jaziri (MED-004)",
                "ESCALADE AMQP x1 OK message alerte.escaladee publié → Dr Leila Jaziri (MED-004)");
        assertThat(diffusees).hasSize(1);
        var d = diffusees.get(0);
        assertThat(d.alerteId()).isEqualTo("ALR-000001");
        assertThat(d.medecin()).isEqualTo("Dr Leila Jaziri");
        assertThat(d.delai()).isEqualTo(Duration.ofMinutes(5));
        assertThat(d.horodatage()).isEqualTo(OffsetDateTime.parse("2026-11-22T18:20:01+01:00"));
        assertThat(publies).hasSize(1);
        assertThat(publies.get(0).medecinId()).isEqualTo("MED-004");
        assertThat(publies.get(0).escalade()).isEqualTo(ECHEANCE);
        assertThat(journal).containsExactly("close ALR-000001 ESCALADEE");
    }

    @Test
    void alerteAcquitteeATempsPasDEscalade() {
        reponse = new SuiviAlerte("ACQUITTEE", "medecin", OffsetDateTime.parse("2026-11-22T18:17:30+01:00"), null, null);
        surveillance().verifier();
        assertThat(etapes).extracting(SurveillanceAcquittementsTest::resume).containsExactly(
                "CONTROLE_ACQUITTEMENT GraphQL x1 OK acquittée par medecin à 18:17 : pas d'escalade");
        assertThat(diffusees).isEmpty();
        assertThat(publies).isEmpty();
        assertThat(journal).containsExactly("close ALR-000001 ACQUITTEE");
    }

    @Test
    void tableauDeBordEnPanneEcheanceReportee() {
        pannesGraphql = 99;
        surveillance().verifier();
        assertThat(etapes).extracting(SurveillanceAcquittementsTest::resume).containsExactly(
                "CONTROLE_ACQUITTEMENT GraphQL x3 ECHEC GraphQL indisponible : pas de réponse");
        assertThat(journal).containsExactly("reportée ALR-000001 à 2026-11-22T17:20:31Z : "
                + "CONTROLE_ACQUITTEMENT (GraphQL) : GraphQL indisponible : pas de réponse");
        assertThat(publies).isEmpty();
    }

    @Test
    void courtierEnPanneReporteePuisPublieeAuPassageSuivant() {
        pannesCourtier = 3;
        surveillance().verifier();
        assertThat(etapes).extracting(SurveillanceAcquittementsTest::resume).last().isEqualTo(
                "ESCALADE AMQP x3 ECHEC RabbitMQ indisponible : connexion impossible");
        assertThat(journal).singleElement().asString().startsWith("reportée ALR-000001");
        assertThat(publies).isEmpty();

        // passage suivant : la mutation renvoie l'alerte déjà escaladée, le message part enfin
        journal.clear();
        surveillance().verifier();
        assertThat(publies).hasSize(1);
        assertThat(journal).containsExactly("close ALR-000001 ESCALADEE");
        assertThat(escaladees).hasSize(2);
    }

    @Test
    void uneEcheanceEnErreurNEmpechePasLesSuivantes() {
        var autre = new EscaladePlanifiee(7, new Ports.AlerteRecue("ALR-000002", "TN-0023456", "URGENT", "SPO2", 88, 90,
                "SpO2 88 % < 90 %", OffsetDateTime.parse("2026-11-22T18:10:00+01:00")), "AMBULANCE", Duration.ofMinutes(5),
                OffsetDateTime.parse("2026-11-22T18:15:30+01:00"));
        dues = List.of(ECHEANCE, autre);
        Ports.Escalades fragile = new Ports.Escalades() {
            public void planifier(EscaladePlanifiee e) {}
            public List<EscaladePlanifiee> aEcheance(OffsetDateTime m, int l) { return dues; }
            public void reporter(String a, OffsetDateTime e, String err) {}
            public void clore(String a, String s, OffsetDateTime le) {
                if (a.equals("ALR-000001")) throw new IllegalStateException("base indisponible");
                journal.add("close " + a + " " + s);
            }
            public void tracer(long w, EtapeTrace e) {}
        };
        new SurveillanceAcquittements(fragile, suivi, sse, courtier, "MED-004", Duration.ofSeconds(30),
                Tentatives.sansAttente(3), "Africa/Tunis", WorkflowRobustesseTest.HORLOGE).verifier();
        assertThat(journal).containsExactly("close ALR-000002 ESCALADEE");
    }

    @Test
    void delaiLisible() {
        assertThat(SurveillanceAcquittements.duree(Duration.ofMinutes(5))).isEqualTo("5 min");
        assertThat(SurveillanceAcquittements.duree(Duration.ofSeconds(45))).isEqualTo("45 s");
    }
}
