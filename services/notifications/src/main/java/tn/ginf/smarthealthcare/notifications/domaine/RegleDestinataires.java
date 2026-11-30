package tn.ginf.smarthealthcare.notifications.domaine;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tn.ginf.smarthealthcare.notifications.domaine.PriseEnChargeTerminee.MessageInvalideException;
import tn.ginf.smarthealthcare.notifications.domaine.Referentiel.Patient;

/**
 * Qui prévenir et avec quel texte (D56, contracts/notifications/README.md) :
 * <ul>
 *   <li>le médecin traitant, par e-mail, pour chaque workflow terminé (TERMINE, AMBULANCE, ECHEC) ;</li>
 *   <li>le contact familial, par SMS, si l'alerte est CRITIQUE ou si une ambulance a été envoyée ;</li>
 *   <li>P6.3 (D57) : alerte non acquittée dans le délai → le médecin désigné (urgentiste de garde), par e-mail et
 *       par SMS.</li>
 * </ul>
 * Règle pure (aucun accès réseau ni base) : testable sans infrastructure.
 */
@Component
public class RegleDestinataires {

    public enum TypeDestinataire { MEDECIN, FAMILLE }

    public enum Canal { EMAIL, SMS }

    /** Une notification à envoyer (puis à enregistrer). */
    public record NotificationAEnvoyer(TypeDestinataire type, String destinataireId, String nom, String lien,
                                       Canal canal, String adresse, String contenu) {}

    private static final DateTimeFormatter HEURE = DateTimeFormatter.ofPattern("HH:mm");

    private final Referentiel referentiel;
    private final ZoneId fuseau;

    public RegleDestinataires(Referentiel referentiel, @Value("${notifications.fuseau}") String fuseau) {
        this.referentiel = referentiel;
        this.fuseau = ZoneId.of(fuseau);
    }

    public List<NotificationAEnvoyer> destinataires(PriseEnChargeTerminee m) {
        Patient patient = referentiel.patient(m.patientId())
                .orElseThrow(() -> new MessageInvalideException("patient inconnu du référentiel : " + m.patientId()));
        List<NotificationAEnvoyer> liste = new ArrayList<>();

        referentiel.medecin(patient.medecinTraitantId()).ifPresent(medecin ->
                liste.add(new NotificationAEnvoyer(TypeDestinataire.MEDECIN, medecin.id(), medecin.nomComplet(), null,
                        Canal.EMAIL, medecin.email(), texteMedecin(m, patient))));

        boolean prevenirFamille = m.niveau().equals("CRITIQUE") || m.etat().equals("AMBULANCE");
        if (prevenirFamille && patient.contactUrgence() != null) {
            var contact = patient.contactUrgence();
            liste.add(new NotificationAEnvoyer(TypeDestinataire.FAMILLE, null, contact.nomComplet(), contact.lien(),
                    Canal.SMS, contact.telephone(), texteFamille(m, patient)));
        }
        return liste;
    }

    /** P6.3 : escalade — e-mail et SMS au médecin désigné par l'orchestrateur (coordonnées du seed). */
    public List<NotificationAEnvoyer> destinataires(AlerteEscaladee m) {
        Patient patient = referentiel.patient(m.patientId())
                .orElseThrow(() -> new MessageInvalideException("patient inconnu du référentiel : " + m.patientId()));
        var medecin = referentiel.medecin(m.medecinId())
                .orElseThrow(() -> new MessageInvalideException("médecin inconnu du référentiel : " + m.medecinId()));
        String texte = texteEscalade(m, patient);
        return List.of(
                new NotificationAEnvoyer(TypeDestinataire.MEDECIN, medecin.id(), medecin.nomComplet(), null, Canal.EMAIL,
                        medecin.email(), texte),
                new NotificationAEnvoyer(TypeDestinataire.MEDECIN, medecin.id(), medecin.nomComplet(), null, Canal.SMS,
                        medecin.telephone(), texte));
    }

    String texteEscalade(AlerteEscaladee m, Patient p) {
        String suite = switch (m.etatPriseEnCharge()) {
            case "TERMINE" -> "";
            case "AMBULANCE" -> " Ambulance envoyée au domicile.";
            default -> " Prise en charge automatique en échec.";
        };
        return "ESCALADE : alerte " + m.niveau() + " non acquittée depuis " + duree(m.delaiAcquittement()) + " pour "
                + p.nomComplet() + " (" + p.id() + ") : " + m.message() + "." + suite + " Merci d'intervenir.";
    }

    /** « 5 min », « 30 s ». */
    static String duree(java.time.Duration d) {
        return d.toSeconds() % 60 == 0 ? d.toMinutes() + " min" : d.toSeconds() + " s";
    }

    String texteMedecin(PriseEnChargeTerminee m, Patient p) {
        StringBuilder t = new StringBuilder("Alerte ").append(m.niveau()).append(" pour ").append(p.nomComplet())
                .append(" (").append(p.id()).append(") : ").append(m.message()).append(". ");
        switch (m.etat()) {
            case "TERMINE" -> t.append("Rendez-vous d'urgence ").append(m.rendezVousId()).append(" à ")
                    .append(heure(m.debutRendezVous())).append('.');
            case "AMBULANCE" -> t.append("Aucun créneau d'urgence libre : ambulance ").append(m.interventionId())
                    .append(" envoyée, arrivée estimée à ").append(heure(m.arriveeEstimee())).append('.');
            default -> t.append("Prise en charge automatique en échec")
                    .append(m.erreur() == null ? "" : " (" + m.erreur() + ")")
                    .append(" : intervention manuelle nécessaire.");
        }
        if (m.aRegulariser()) {
            t.append(" Prise en charge à régulariser (droits CNAM non validés).");
        }
        if (m.ficheId() != null) {
            t.append(" Fiche ").append(m.ficheId()).append('.');
        }
        return t.toString();
    }

    String texteFamille(PriseEnChargeTerminee m, Patient p) {
        String niveau = m.niveau().equals("CRITIQUE") ? "critique" : "urgente";
        String suite = switch (m.etat()) {
            case "TERMINE" -> "Une consultation d'urgence est prévue à " + heure(m.debutRendezVous()) + ".";
            case "AMBULANCE" -> "Une ambulance est en route, arrivée estimée à " + heure(m.arriveeEstimee()) + ".";
            default -> "L'équipe médicale a été prévenue et va vous contacter.";
        };
        return p.nomComplet() + " a déclenché une alerte " + niveau + " (" + m.message() + "). " + suite;
    }

    private String heure(OffsetDateTime d) {
        return d.atZoneSameInstant(fuseau).format(HEURE);
    }
}
