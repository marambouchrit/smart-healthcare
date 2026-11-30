package tn.ginf.smarthealthcare.notifications.domaine;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * Médecins et patients (avec leur contact familial) lus dans contracts/seed, copié dans le classpath par le pom.
 * Aucun appel à un autre service (D5) : le service garde son propre référentiel, comme les autres services.
 */
@Component
public class Referentiel {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Medecin(String id, String nom, String prenom, String telephone, String email) {
        public String nomComplet() {
            return "Dr " + prenom + " " + nom;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ContactUrgence(String nom, String prenom, String lien, String telephone) {
        public String nomComplet() {
            return prenom + " " + nom;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Patient(String id, String nom, String prenom, String medecinTraitantId, ContactUrgence contactUrgence) {
        public String nomComplet() {
            return prenom + " " + nom;
        }
    }

    private final Map<String, Medecin> medecins;
    private final Map<String, Patient> patients;

    public Referentiel(ObjectMapper json) {
        this.medecins = charger(json, "seed/medecins.json", Medecin[].class, Medecin::id);
        this.patients = charger(json, "seed/patients.json", Patient[].class, Patient::id);
    }

    public Optional<Patient> patient(String id) {
        return Optional.ofNullable(patients.get(id));
    }

    public Optional<Medecin> medecin(String id) {
        return Optional.ofNullable(medecins.get(id));
    }

    private static <T> Map<String, T> charger(ObjectMapper json, String chemin, Class<T[]> type, Function<T, String> cle) {
        try (InputStream in = new ClassPathResource(chemin).getInputStream()) {
            return Arrays.stream(json.readValue(in, type)).collect(Collectors.toUnmodifiableMap(cle, Function.identity()));
        } catch (IOException e) {
            throw new UncheckedIOException("Référentiel illisible : " + chemin, e);
        }
    }
}
