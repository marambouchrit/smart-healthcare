package tn.ginf.smarthealthcare.graphql;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.graphql.tester.AutoConfigureGraphQlTester;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.graphql.execution.ErrorType;
import org.springframework.graphql.test.tester.GraphQlTester;

/**
 * P6.3 (D57) : suivi des alertes (contrat : type Alerte, mutations acquitterAlerte et escaladerAlerte).
 * A_ACQUITTER → ACQUITTEE (médecin) ou ESCALADEE (orchestrateur) ; l'escalade ne passe jamais devant un acquittement.
 */
@SpringBootTest
@AutoConfigureGraphQlTester
@Import(PostgresTest.class)
class SuiviAlertesTest extends PostgresTest.BaseVide {

    @Autowired GraphQlTester graphql;

    static final String SUIVI = "id statut acquitteeLe acquitteePar escaladeeLe escaladeeVers { id nom prenom }";

    @BeforeEach
    void alerteEnregistree() {
        graphql.document("""
                mutation { enregistrerAlerte(alerte: { identifiantAlerte: "ALR-000042", identifiantPatient: "TN-0012345",
                  niveau: CRITIQUE, type: FREQUENCE_CARDIAQUE, valeur: 165, seuil: 140, message: "m",
                  horodatage: "2026-11-17T10:30:00+01:00" }) { statut } }""").execute().errors().verify()
                .path("enregistrerAlerte.statut").entity(String.class).isEqualTo("A_ACQUITTER");
    }

    GraphQlTester.Response acquitter(String alerte, String par) {
        return graphql.document("mutation { acquitterAlerte(identifiantAlerte: \"%s\", acquitteePar: \"%s\") { %s } }"
                .formatted(alerte, par, SUIVI)).execute();
    }

    GraphQlTester.Response escalader(String alerte, String medecin) {
        return graphql.document("mutation { escaladerAlerte(identifiantAlerte: \"%s\", identifiantMedecin: \"%s\") { %s } }"
                .formatted(alerte, medecin, SUIVI)).execute();
    }

    @Test
    void escaladeDUneAlerteNonAcquitteeVersLUrgentiste() {
        GraphQlTester.Traversable r = escalader("ALR-000042", "MED-004").errors().verify();
        r.path("escaladerAlerte.statut").entity(String.class).isEqualTo("ESCALADEE");
        r.path("escaladerAlerte.escaladeeLe").hasValue();
        r.path("escaladerAlerte.escaladeeVers.nom").entity(String.class).isEqualTo("Jaziri");
        r.path("escaladerAlerte.acquitteeLe").valueIsNull();
        assertThat(jdbc.queryForObject("SELECT escaladee_vers FROM alerte WHERE id = 'ALR-000042'", String.class))
                .isEqualTo("MED-004");
    }

    @Test
    void uneAlerteAcquitteeNEstPasEscaladee() {
        acquitter("ALR-000042", "medecin").errors().verify()
                .path("acquitterAlerte.statut").entity(String.class).isEqualTo("ACQUITTEE");
        GraphQlTester.Traversable r = escalader("ALR-000042", "MED-004").errors().verify();
        r.path("escaladerAlerte.statut").entity(String.class).isEqualTo("ACQUITTEE");
        r.path("escaladerAlerte.acquitteePar").entity(String.class).isEqualTo("medecin");
        r.path("escaladerAlerte.escaladeeVers").valueIsNull();
    }

    @Test
    void uneSecondeEscaladeNeChangeRien() {
        String premiere = escalader("ALR-000042", "MED-004").errors().verify()
                .path("escaladerAlerte.escaladeeLe").entity(String.class).get();
        escalader("ALR-000042", "MED-001").errors().verify()
                .path("escaladerAlerte.escaladeeVers.id").entity(String.class).isEqualTo("MED-004")
                .path("escaladerAlerte.escaladeeLe").entity(String.class).isEqualTo(premiere);
    }

    @Test
    void uneAlerteEscaladeePeutEncoreEtreAcquittee() {
        escalader("ALR-000042", "MED-004").errors().verify();
        GraphQlTester.Traversable r = acquitter("ALR-000042", "medecin").errors().verify();
        r.path("acquitterAlerte.statut").entity(String.class).isEqualTo("ACQUITTEE");
        r.path("acquitterAlerte.escaladeeVers.id").entity(String.class).isEqualTo("MED-004");
        r.path("acquitterAlerte.acquitteeLe").hasValue();
    }

    @Test
    void lePremierAcquittementEstConserve() {
        String premier = acquitter("ALR-000042", "medecin").errors().verify()
                .path("acquitterAlerte.acquitteeLe").entity(String.class).get();
        acquitter("ALR-000042", "admin").errors().verify()
                .path("acquitterAlerte.acquitteePar").entity(String.class).isEqualTo("medecin")
                .path("acquitterAlerte.acquitteeLe").entity(String.class).isEqualTo(premier);
    }

    @Test
    void leSuiviApparaitDansLeDossierDuPatient() {
        acquitter("ALR-000042", "medecin").errors().verify();
        graphql.document("{ patient(id: \"TN-0012345\") { alertesRecentes(limite: 1) { id statut acquitteePar } } }")
                .execute().errors().verify()
                .path("patient.alertesRecentes[0].statut").entity(String.class).isEqualTo("ACQUITTEE")
                .path("patient.alertesRecentes[0].acquitteePar").entity(String.class).isEqualTo("medecin");
    }

    @Test
    void erreursTypees() {
        acquitter("ALR-999999", "medecin").errors()
                .expect(e -> e.getErrorType() == ErrorType.NOT_FOUND).verify();
        escalader("ALR-000042", "MED-999").errors()
                .expect(e -> e.getErrorType() == ErrorType.NOT_FOUND).verify();
        acquitter("ALR-000042", "  ").errors()
                .expect(e -> e.getErrorType() == ErrorType.BAD_REQUEST).verify();
        assertThat(jdbc.queryForObject("SELECT statut FROM alerte WHERE id = 'ALR-000042'", String.class))
                .isEqualTo("A_ACQUITTER");
    }
}
