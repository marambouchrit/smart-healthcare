package tn.ginf.smarthealthcare.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.time.Instant;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;

/**
 * De bout en bout dans le service, sur un vrai RabbitMQ et un vrai PostgreSQL (Testcontainers, mêmes images que
 * docker-compose.yml) : message publié sur l'exchange du contrat → notifications en base → GET /notifications.
 */
@SpringBootTest(properties = "notifications.attente-avant-nouvel-essai=PT0.1S")
@AutoConfigureMockMvc
@Import(ReceptionRabbitMqTest.Conteneurs.class)
class ReceptionRabbitMqTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Conteneurs {
        static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:18.7-alpine");
        static final RabbitMQContainer RABBITMQ = new RabbitMQContainer("rabbitmq:4.4.1-management-alpine");

        static {
            POSTGRES.start();
            RABBITMQ.start();
        }

        @Bean
        @ServiceConnection
        PostgreSQLContainer<?> postgres() {
            return POSTGRES;
        }

        @Bean
        @ServiceConnection
        RabbitMQContainer rabbitmq() {
            return RABBITMQ;
        }
    }

    static final String EXCHANGE = "smart-healthcare.prises-en-charge";

    @Autowired RabbitTemplate rabbit;
    @Autowired RabbitAdmin admin;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void viderLaBase() {
        jdbc.update("DELETE FROM notification");
        admin.purgeQueue("notifications.prises-en-charge.rejetes", false);
    }

    void publier(ObjectNode payload) throws Exception {
        String cle = "prise-en-charge." + payload.get("etat").asText().toLowerCase();
        Message m = MessageBuilder.withBody(json.writeValueAsBytes(payload)).setContentType("application/json")
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT).build();
        rabbit.send(EXCHANGE, cle, m);
    }

    int notifications(String alerteId) {
        return jdbc.queryForObject("SELECT count(*) FROM notification WHERE alerte_id = ?", Integer.class, alerteId);
    }

    static void attendre(BooleanSupplier condition, String quoi) throws InterruptedException {
        Instant limite = Instant.now().plus(Duration.ofSeconds(15));
        while (!condition.getAsBoolean()) {
            assertThat(Instant.now()).as("délai dépassé : " + quoi).isBefore(limite);
            Thread.sleep(100);
        }
    }

    @Test
    void topologieDuContratDeclaree() {
        assertThat(admin.getQueueInfo("notifications.prises-en-charge")).isNotNull();
        assertThat(admin.getQueueInfo("notifications.prises-en-charge.rejetes")).isNotNull();
        assertThat(admin.getQueueInfo("notifications.escalades")).isNotNull();
    }

    /** P6.3 (D57) : message AlerteEscaladee → e-mail et SMS à l'urgentiste, à côté des notifications de fin. */
    @Test
    void escaladeUrgentistePrevenuSansDoublon() throws Exception {
        publier(MessagesDuContratTest.exemplesDuContrat().get(0));                // ALR-000001 TERMINE : médecin + famille
        attendre(() -> notifications("ALR-000001") == 2, "notifications de fin");
        ObjectNode escalade = MessagesDuContratTest.exemplesEscalade().get(0);    // ALR-000001, MED-004
        Message m = MessageBuilder.withBody(json.writeValueAsBytes(escalade)).setContentType("application/json")
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT).build();
        rabbit.send(EXCHANGE, "alerte.escaladee", m);
        rabbit.send(EXCHANGE, "alerte.escaladee", m);                            // republiée après une panne
        attendre(() -> notifications("ALR-000001") == 4, "notifications d'escalade");
        Thread.sleep(500);
        assertThat(notifications("ALR-000001")).isEqualTo(4);

        mvc.perform(get("/notifications").param("alerteId", "ALR-000001"))
                .andExpect(jsonPath("$.length()").value(4))
                .andExpect(jsonPath("$[0].motif").value("ESCALADE"))
                .andExpect(jsonPath("$[0].destinataire.identifiant").value("MED-004"))
                .andExpect(jsonPath("$[0].canal").value("SMS"))
                .andExpect(jsonPath("$[0].adresse").value("+216 71 000 104"))
                .andExpect(jsonPath("$[1].motif").value("ESCALADE"))
                .andExpect(jsonPath("$[1].canal").value("EMAIL"))
                .andExpect(jsonPath("$[1].contenu").value(org.hamcrest.Matchers.startsWith("ESCALADE : alerte CRITIQUE")))
                .andExpect(jsonPath("$[2].motif").value("PRISE_EN_CHARGE"))
                .andExpect(jsonPath("$[3].motif").value("PRISE_EN_CHARGE"));

        // escalade non conforme → lettres mortes
        rabbit.send(EXCHANGE, "alerte.escaladee", MessageBuilder.withBody(
                json.writeValueAsBytes(escalade.deepCopy().put("medecinId", "MED-999"))).build());
        attendre(() -> admin.getQueueInfo("notifications.prises-en-charge.rejetes").getMessageCount() == 1,
                "escalade rejetée");
    }

    @Test
    void messageDuContratNotificationsEnregistreesEtLisibles() throws Exception {
        ObjectNode ambulance = MessagesDuContratTest.exemplesDuContrat().get(1); // TN-0089012, AMBULANCE, CRITIQUE
        publier(ambulance);
        attendre(() -> notifications("ALR-000002") == 2, "2 notifications pour ALR-000002");

        mvc.perform(get("/notifications").param("patientId", "TN-0089012"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(org.hamcrest.Matchers.matchesPattern("NOT-\\d{6}")))
                .andExpect(jsonPath("$[0].destinataire.type").value("FAMILLE"))
                .andExpect(jsonPath("$[0].destinataire.nom").value("Ines Jebali"))
                .andExpect(jsonPath("$[0].destinataire.lien").value("FRERE_SOEUR"))
                .andExpect(jsonPath("$[0].canal").value("SMS"))
                .andExpect(jsonPath("$[0].adresse").value("+216 22 100 008"))
                .andExpect(jsonPath("$[0].etatPriseEnCharge").value("AMBULANCE"))
                .andExpect(jsonPath("$[0].envoyeeLe").value(org.hamcrest.Matchers.endsWith("+01:00")))
                .andExpect(jsonPath("$[1].destinataire.type").value("MEDECIN"))
                .andExpect(jsonPath("$[1].destinataire.identifiant").value("MED-002"))
                .andExpect(jsonPath("$[1].canal").value("EMAIL"))
                .andExpect(jsonPath("$[1].contenu").value(org.hamcrest.Matchers.containsString("ambulance AMB-000001")));
    }

    @Test
    void messageRecuDeuxFoisPasDeDoublon() throws Exception {
        ObjectNode rdv = MessagesDuContratTest.exemplesDuContrat().get(0); // CRITIQUE → médecin + famille
        publier(rdv);
        publier(rdv);
        ObjectNode autre = rdv.deepCopy().put("alerteId", "ALR-000099");
        publier(autre); // traité après les deux premiers (prefetch 1, une seule file)
        attendre(() -> notifications("ALR-000099") == 2, "message suivant traité");
        assertThat(notifications("ALR-000001")).isEqualTo(2);
    }

    @Test
    void messageNonConformeVersLaFileDeLettresMortes() throws Exception {
        ObjectNode invalide = MessagesDuContratTest.exemplesDuContrat().get(0).put("patientId", "TN-12");
        publier(invalide);
        attendre(() -> admin.getQueueInfo("notifications.prises-en-charge.rejetes").getMessageCount() == 1,
                "message dans la file de lettres mortes");
        assertThat(notifications("ALR-000001")).isZero();

        ObjectNode inconnu = MessagesDuContratTest.exemplesDuContrat().get(0).put("patientId", "TN-9999999");
        publier(inconnu);
        attendre(() -> admin.getQueueInfo("notifications.prises-en-charge.rejetes").getMessageCount() == 2,
                "patient inconnu rejeté");
    }

    @Test
    void parametresInvalidesProblemDetails() throws Exception {
        mvc.perform(get("/notifications").param("patientId", "TN-12"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.type").value("/problemes/requete-invalide"));
        mvc.perform(get("/notifications").param("limite", "500")).andExpect(status().isBadRequest());
        mvc.perform(get("/notifications").param("alerteId", "X")).andExpect(status().isBadRequest());
    }
}
