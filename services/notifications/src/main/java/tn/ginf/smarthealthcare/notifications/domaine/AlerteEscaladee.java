package tn.ginf.smarthealthcare.notifications.domaine;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Set;
import tn.ginf.smarthealthcare.notifications.domaine.PriseEnChargeTerminee.MessageInvalideException;

/**
 * Message « AlerteEscaladee » (P6.3, D57 ; contracts/notifications/asyncapi.yaml) : alerte non acquittée dans le délai,
 * escaladée vers un médecin. Un message non conforme est rejeté vers la file de lettres mortes.
 */
public record AlerteEscaladee(String alerteId, String patientId, String niveau, String type, String message,
                              OffsetDateTime horodatageAlerte, String workflowId, String etatPriseEnCharge,
                              Duration delaiAcquittement, String medecinId, OffsetDateTime escaladeeLe) {

    private static final Set<String> NIVEAUX = Set.of("URGENT", "CRITIQUE");
    private static final Set<String> TYPES = Set.of("FREQUENCE_CARDIAQUE", "SPO2", "CHUTE");
    private static final Set<String> ETATS = Set.of("TERMINE", "AMBULANCE", "ECHEC");

    public static AlerteEscaladee lire(byte[] corps, ObjectMapper json) {
        JsonNode n;
        try {
            n = json.readTree(corps);
        } catch (JsonProcessingException e) {
            throw new MessageInvalideException("JSON illisible : " + e.getOriginalMessage());
        } catch (IOException e) {
            throw new MessageInvalideException("JSON illisible : " + e.getMessage());
        }
        if (n == null || !n.isObject()) {
            throw new MessageInvalideException("le message n'est pas un objet JSON");
        }
        return new AlerteEscaladee(
                PriseEnChargeTerminee.motif(PriseEnChargeTerminee.texte(n, "alerteId", true), "^ALR-\\d{6}$", "alerteId"),
                PriseEnChargeTerminee.motif(PriseEnChargeTerminee.texte(n, "patientId", true), "^TN-\\d{7}$", "patientId"),
                PriseEnChargeTerminee.parmi(PriseEnChargeTerminee.texte(n, "niveau", true), NIVEAUX, "niveau"),
                PriseEnChargeTerminee.parmi(PriseEnChargeTerminee.texte(n, "type", true), TYPES, "type"),
                PriseEnChargeTerminee.texte(n, "message", true),
                PriseEnChargeTerminee.date(n, "horodatageAlerte", true),
                PriseEnChargeTerminee.motif(PriseEnChargeTerminee.texte(n, "workflowId", true), "^WF-\\d{6}$", "workflowId"),
                PriseEnChargeTerminee.parmi(PriseEnChargeTerminee.texte(n, "etatPriseEnCharge", true), ETATS, "etatPriseEnCharge"),
                duree(PriseEnChargeTerminee.texte(n, "delaiAcquittement", true)),
                PriseEnChargeTerminee.motif(PriseEnChargeTerminee.texte(n, "medecinId", true), "^MED-\\d{3}$", "medecinId"),
                PriseEnChargeTerminee.date(n, "escaladeeLe", true));
    }

    private static Duration duree(String texte) {
        try {
            return Duration.parse(texte);
        } catch (DateTimeParseException e) {
            throw new MessageInvalideException("champ « delaiAcquittement » : durée ISO 8601 attendue");
        }
    }
}
