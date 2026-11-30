package tn.ginf.smarthealthcare.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tn.ginf.smarthealthcare.notifications.domaine.PriseEnChargeTerminee;
import tn.ginf.smarthealthcare.notifications.domaine.PriseEnChargeTerminee.MessageInvalideException;

/** Le consommateur lit les exemples du contrat AsyncAPI tels quels et refuse les messages non conformes. */
class MessagesDuContratTest {

    static final ObjectMapper JSON = new ObjectMapper();

    /** Les 3 exemples de contracts/notifications/asyncapi.yaml (source unique, pas de copie). */
    static List<ObjectNode> exemplesDuContrat() throws Exception {
        var yaml = new ObjectMapper(new YAMLFactory()).readTree(new File("../../contracts/notifications/asyncapi.yaml"));
        List<ObjectNode> liste = new ArrayList<>();
        yaml.at("/components/messages/PriseEnChargeTerminee/examples").forEach(e -> liste.add((ObjectNode) e.get("payload")));
        return liste;
    }

    @Test
    void lesTroisExemplesDuContratSontLus() throws Exception {
        List<ObjectNode> exemples = exemplesDuContrat();
        assertThat(exemples).hasSize(3);
        List<String> etats = new ArrayList<>();
        for (ObjectNode e : exemples) {
            PriseEnChargeTerminee m = PriseEnChargeTerminee.lire(JSON.writeValueAsBytes(e), JSON);
            etats.add(m.etat());
            assertThat(m.alerteId()).matches("ALR-\\d{6}");
        }
        assertThat(etats).containsExactly("TERMINE", "AMBULANCE", "ECHEC");
    }

    /** P6.3 : les exemples du message AlerteEscaladee du contrat. */
    static List<ObjectNode> exemplesEscalade() throws Exception {
        var yaml = new ObjectMapper(new YAMLFactory()).readTree(new File("../../contracts/notifications/asyncapi.yaml"));
        List<ObjectNode> liste = new ArrayList<>();
        yaml.at("/components/messages/AlerteEscaladee/examples").forEach(e -> liste.add((ObjectNode) e.get("payload")));
        return liste;
    }

    @Test
    void lesExemplesDEscaladeDuContratSontLus() throws Exception {
        List<ObjectNode> exemples = exemplesEscalade();
        assertThat(exemples).hasSize(2);
        for (ObjectNode e : exemples) {
            var m = tn.ginf.smarthealthcare.notifications.domaine.AlerteEscaladee.lire(JSON.writeValueAsBytes(e), JSON);
            assertThat(m.medecinId()).isEqualTo("MED-004");
            assertThat(m.delaiAcquittement()).isEqualTo(java.time.Duration.ofMinutes(5));
        }
        ObjectNode base = exemples.get(0);
        for (var invalide : List.of(base.deepCopy().put("medecinId", "DR-4"), base.deepCopy().put("delaiAcquittement", "5 min"),
                base.deepCopy().put("workflowId", "WF-1"), (ObjectNode) base.deepCopy().without("escaladeeLe"))) {
            assertThatThrownBy(() -> tn.ginf.smarthealthcare.notifications.domaine.AlerteEscaladee.lire(
                    JSON.writeValueAsBytes(invalide), JSON)).isInstanceOf(MessageInvalideException.class);
        }
    }

    @Test
    void messagesNonConformesRejetes() throws Exception {
        ObjectNode base = exemplesDuContrat().get(0);
        assertThatThrownBy(() -> PriseEnChargeTerminee.lire("pas du json".getBytes(), JSON))
                .isInstanceOf(MessageInvalideException.class).hasMessageContaining("JSON illisible");
        assertThatThrownBy(() -> lire(base.deepCopy().put("patientId", "TN-12")))
                .isInstanceOf(MessageInvalideException.class).hasMessageContaining("patientId");
        assertThatThrownBy(() -> lire(base.deepCopy().put("etat", "EN_COURS")))
                .isInstanceOf(MessageInvalideException.class).hasMessageContaining("etat");
        assertThatThrownBy(() -> lire((ObjectNode) base.deepCopy().without("horodatage")))
                .isInstanceOf(MessageInvalideException.class).hasMessageContaining("horodatage");
        assertThatThrownBy(() -> lire(base.deepCopy().put("aRegulariser", "non")))
                .isInstanceOf(MessageInvalideException.class).hasMessageContaining("aRegulariser");
        assertThatThrownBy(() -> lire(base.deepCopy().putNull("rendezVousId")))
                .isInstanceOf(MessageInvalideException.class).hasMessageContaining("TERMINE sans rendez-vous");
    }

    private static PriseEnChargeTerminee lire(ObjectNode n) throws Exception {
        return PriseEnChargeTerminee.lire(JSON.writeValueAsBytes(n), JSON);
    }
}
