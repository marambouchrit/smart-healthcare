package tn.ginf.smarthealthcare.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import tn.ginf.smarthealthcare.notifications.domaine.PriseEnChargeTerminee;
import tn.ginf.smarthealthcare.notifications.domaine.PriseEnChargeTerminee.MessageInvalideException;
import tn.ginf.smarthealthcare.notifications.domaine.Referentiel;
import tn.ginf.smarthealthcare.notifications.domaine.RegleDestinataires;
import tn.ginf.smarthealthcare.notifications.domaine.RegleDestinataires.Canal;
import tn.ginf.smarthealthcare.notifications.domaine.RegleDestinataires.NotificationAEnvoyer;
import tn.ginf.smarthealthcare.notifications.domaine.RegleDestinataires.TypeDestinataire;

/** Règle des destinataires sur le référentiel réel du seed (sans réseau ni base). */
class RegleDestinatairesTest {

    final RegleDestinataires regle = new RegleDestinataires(new Referentiel(new ObjectMapper()), "Africa/Tunis");

    static PriseEnChargeTerminee message(String patient, String niveau, String etat, boolean aRegulariser) {
        OffsetDateTime t = OffsetDateTime.parse("2026-11-30T16:32:00+01:00");
        return new PriseEnChargeTerminee("ALR-000001", patient, niveau, "FREQUENCE_CARDIAQUE",
                "Fréquence cardiaque 165 bpm > 140 bpm", t, etat, aRegulariser,
                etat.equals("TERMINE") ? "RDV-000007" : null, etat.equals("TERMINE") ? t.plusMinutes(28) : null,
                etat.equals("AMBULANCE") ? "AMB-000003" : null, etat.equals("AMBULANCE") ? t.plusMinutes(20) : null,
                etat.equals("ECHEC") ? null : "FIC-000009", etat.equals("ECHEC") ? "DROITS_CNAM (SOAP) après 3 essais" : null,
                t.plusSeconds(1));
    }

    static tn.ginf.smarthealthcare.notifications.domaine.AlerteEscaladee escalade(String patient, String etat, String medecin) {
        OffsetDateTime t = OffsetDateTime.parse("2026-11-30T16:32:00+01:00");
        return new tn.ginf.smarthealthcare.notifications.domaine.AlerteEscaladee("ALR-000001", patient, "CRITIQUE",
                "FREQUENCE_CARDIAQUE", "Fréquence cardiaque 165 bpm > 140 bpm", t, "WF-000001", etat,
                java.time.Duration.ofMinutes(5), medecin, t.plusMinutes(5));
    }

    /** P6.3 (D57) : l'urgentiste de garde reçoit un e-mail et un SMS (coordonnées du seed). */
    @Test
    void escaladeUrgentisteParEmailEtSms() {
        List<NotificationAEnvoyer> l = regle.destinataires(escalade("TN-0012345", "TERMINE", "MED-004"));
        assertThat(l).extracting(NotificationAEnvoyer::canal).containsExactly(
                RegleDestinataires.Canal.EMAIL, RegleDestinataires.Canal.SMS);
        assertThat(l).extracting(NotificationAEnvoyer::adresse).containsExactly("l.jaziri@hopital.example", "+216 71 000 104");
        assertThat(l).allSatisfy(n -> {
            assertThat(n.type()).isEqualTo(RegleDestinataires.TypeDestinataire.MEDECIN);
            assertThat(n.destinataireId()).isEqualTo("MED-004");
            assertThat(n.nom()).isEqualTo("Dr Leila Jaziri");
            // texte de l'exemple du contrat contracts/notifications/notifications-openapi.yaml (NOT-000003)
            assertThat(n.contenu()).isEqualTo("ESCALADE : alerte CRITIQUE non acquittée depuis 5 min pour Hédi Mansouri "
                    + "(TN-0012345) : Fréquence cardiaque 165 bpm > 140 bpm. Merci d'intervenir.");
        });
        assertThat(regle.destinataires(escalade("TN-0012345", "ECHEC", "MED-004")).get(0).contenu())
                .contains("Prise en charge automatique en échec. Merci d'intervenir.");
    }

    @Test
    void escaladeVersUnMedecinInconnuMessageInvalide() {
        assertThatThrownBy(() -> regle.destinataires(escalade("TN-0012345", "TERMINE", "MED-999")))
                .isInstanceOf(PriseEnChargeTerminee.MessageInvalideException.class).hasMessageContaining("MED-999");
    }

    @Test
    void alerteCritiqueMedecinParEmailEtFamilleParSms() {
        List<NotificationAEnvoyer> l = regle.destinataires(message("TN-0012345", "CRITIQUE", "TERMINE", false));
        assertThat(l).hasSize(2);
        NotificationAEnvoyer medecin = l.get(0);
        assertThat(medecin.type()).isEqualTo(TypeDestinataire.MEDECIN);
        assertThat(medecin.destinataireId()).isEqualTo("MED-001");
        assertThat(medecin.nom()).isEqualTo("Dr Amine Ben Salah");
        assertThat(medecin.canal()).isEqualTo(Canal.EMAIL);
        assertThat(medecin.adresse()).isEqualTo("a.bensalah@hopital.example");
        assertThat(medecin.contenu()).isEqualTo("Alerte CRITIQUE pour Hédi Mansouri (TN-0012345) : Fréquence cardiaque 165 bpm > 140 bpm. "
                + "Rendez-vous d'urgence RDV-000007 à 17:00. Fiche FIC-000009.");
        NotificationAEnvoyer famille = l.get(1);
        assertThat(famille.type()).isEqualTo(TypeDestinataire.FAMILLE);
        assertThat(famille.nom()).isEqualTo("Sami Mansouri");
        assertThat(famille.lien()).isEqualTo("ENFANT");
        assertThat(famille.canal()).isEqualTo(Canal.SMS);
        assertThat(famille.adresse()).isEqualTo("+216 22 100 001");
        assertThat(famille.contenu()).isEqualTo("Hédi Mansouri a déclenché une alerte critique (Fréquence cardiaque 165 bpm > 140 bpm). "
                + "Une consultation d'urgence est prévue à 17:00.");
    }

    @Test
    void alerteUrgenteAvecRendezVousSeulementLeMedecin() {
        List<NotificationAEnvoyer> l = regle.destinataires(message("TN-0023456", "URGENT", "TERMINE", false));
        assertThat(l).extracting(NotificationAEnvoyer::type).containsExactly(TypeDestinataire.MEDECIN);
    }

    @Test
    void ambulanceFamillePrevenueMemePourUneAlerteUrgente() {
        List<NotificationAEnvoyer> l = regle.destinataires(message("TN-0089012", "URGENT", "AMBULANCE", true));
        assertThat(l).extracting(NotificationAEnvoyer::type).containsExactly(TypeDestinataire.MEDECIN, TypeDestinataire.FAMILLE);
        assertThat(l.get(0).destinataireId()).isEqualTo("MED-002");
        assertThat(l.get(0).contenu()).contains("ambulance AMB-000003 envoyée, arrivée estimée à 16:52")
                .contains("Prise en charge à régulariser (droits CNAM non validés).");
        assertThat(l.get(1).nom()).isEqualTo("Ines Jebali");
        assertThat(l.get(1).contenu()).endsWith("Une ambulance est en route, arrivée estimée à 16:52.");
    }

    @Test
    void echecMedecinAvertiQuUneInterventionManuelleEstNecessaire() {
        List<NotificationAEnvoyer> l = regle.destinataires(message("TN-0045678", "CRITIQUE", "ECHEC", false));
        assertThat(l.get(0).contenu()).contains("Prise en charge automatique en échec (DROITS_CNAM (SOAP) après 3 essais)")
                .contains("intervention manuelle nécessaire").doesNotContain("Fiche");
        assertThat(l.get(1).contenu()).endsWith("L'équipe médicale a été prévenue et va vous contacter.");
    }

    @Test
    void patientInconnuMessageInvalide() {
        assertThatThrownBy(() -> regle.destinataires(message("TN-9999999", "CRITIQUE", "TERMINE", false)))
                .isInstanceOf(MessageInvalideException.class).hasMessageContaining("TN-9999999");
    }
}
