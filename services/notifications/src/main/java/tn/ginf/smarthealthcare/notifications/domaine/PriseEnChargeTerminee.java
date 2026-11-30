package tn.ginf.smarthealthcare.notifications.domaine;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Set;

/**
 * Message « PriseEnChargeTerminee » (contracts/notifications/asyncapi.yaml, schéma du payload).
 * Le consommateur vérifie ce dont il a besoin ; un message qui ne respecte pas le contrat est rejeté vers la file de
 * lettres mortes ({@link MessageInvalideException}) au lieu d'être redistribué indéfiniment.
 */
public record PriseEnChargeTerminee(String alerteId, String patientId, String niveau, String type, String message,
                                    OffsetDateTime horodatageAlerte, String etat, boolean aRegulariser,
                                    String rendezVousId, OffsetDateTime debutRendezVous, String interventionId,
                                    OffsetDateTime arriveeEstimee, String ficheId, String erreur,
                                    OffsetDateTime horodatage) {

    private static final Set<String> NIVEAUX = Set.of("URGENT", "CRITIQUE");
    private static final Set<String> TYPES = Set.of("FREQUENCE_CARDIAQUE", "SPO2", "CHUTE");
    private static final Set<String> ETATS = Set.of("TERMINE", "AMBULANCE", "ECHEC");

    /** Message illisible ou non conforme au contrat : ne doit pas être redistribué. */
    public static final class MessageInvalideException extends RuntimeException {
        public MessageInvalideException(String message) {
            super(message);
        }
    }

    public static PriseEnChargeTerminee lire(byte[] corps, ObjectMapper json) {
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
        String etat = texte(n, "etat", true);
        PriseEnChargeTerminee m = new PriseEnChargeTerminee(
                motif(texte(n, "alerteId", true), "^ALR-\\d{6}$", "alerteId"),
                motif(texte(n, "patientId", true), "^TN-\\d{7}$", "patientId"),
                parmi(texte(n, "niveau", true), NIVEAUX, "niveau"),
                parmi(texte(n, "type", true), TYPES, "type"),
                texte(n, "message", true),
                date(n, "horodatageAlerte", true),
                parmi(etat, ETATS, "etat"),
                booleen(n, "aRegulariser"),
                texte(n, "rendezVousId", false), date(n, "debutRendezVous", false),
                texte(n, "interventionId", false), date(n, "arriveeEstimee", false),
                texte(n, "ficheId", false), texte(n, "erreur", false),
                date(n, "horodatage", true));
        if (etat.equals("TERMINE") && (m.rendezVousId == null || m.debutRendezVous == null)) {
            throw new MessageInvalideException("état TERMINE sans rendez-vous");
        }
        if (etat.equals("AMBULANCE") && (m.interventionId == null || m.arriveeEstimee == null)) {
            throw new MessageInvalideException("état AMBULANCE sans ambulance");
        }
        return m;
    }

    private static String texte(JsonNode n, String champ, boolean obligatoire) {
        JsonNode v = n.get(champ);
        if (v == null || v.isNull()) {
            if (obligatoire) {
                throw new MessageInvalideException("champ « " + champ + " » absent");
            }
            return null;
        }
        if (!v.isTextual()) {
            throw new MessageInvalideException("champ « " + champ + " » : texte attendu");
        }
        return v.asText();
    }

    private static boolean booleen(JsonNode n, String champ) {
        JsonNode v = n.get(champ);
        if (v == null || !v.isBoolean()) {
            throw new MessageInvalideException("champ « " + champ + " » : booléen attendu");
        }
        return v.asBoolean();
    }

    private static OffsetDateTime date(JsonNode n, String champ, boolean obligatoire) {
        String t = texte(n, champ, obligatoire);
        if (t == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(t);
        } catch (DateTimeParseException e) {
            throw new MessageInvalideException("champ « " + champ + " » : date ISO 8601 attendue");
        }
    }

    private static String motif(String v, String regex, String champ) {
        if (!v.matches(regex)) {
            throw new MessageInvalideException("champ « " + champ + " » invalide : " + v);
        }
        return v;
    }

    private static String parmi(String v, Set<String> valeurs, String champ) {
        if (!valeurs.contains(v)) {
            throw new MessageInvalideException("champ « " + champ + " » invalide : " + v);
        }
        return v;
    }
}
