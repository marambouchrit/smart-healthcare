package tn.ginf.smarthealthcare.orchestrator.clients;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.testcontainers.containers.RabbitMQContainer;
import tn.ginf.smarthealthcare.orchestrator.workflow.Ports;
import tn.ginf.smarthealthcare.orchestrator.workflow.Ports.AlerteRecue;
import tn.ginf.smarthealthcare.orchestrator.workflow.Ports.PriseEnCharge;
import tn.ginf.smarthealthcare.orchestrator.workflow.ServiceIndisponibleException;

/**
 * Publication sur un vrai RabbitMQ (Testcontainers, même image que docker-compose.yml) : message conforme au contrat
 * contracts/notifications/asyncapi.yaml, persistant, confirmé ; sans file destinataire → erreur ; courtier injoignable
 * → panne « requête non partie ».
 */
class PublicationRabbitTest {

    static final RabbitMQContainer RABBITMQ = new RabbitMQContainer("rabbitmq:4.4.1-management-alpine");
    static final String EXCHANGE = "smart-healthcare.prises-en-charge";
    static CachingConnectionFactory connexions;
    static RabbitAdmin admin;

    static final AlerteRecue ALERTE = new AlerteRecue("ALR-000042", "TN-0089012", "CRITIQUE", "FREQUENCE_CARDIAQUE", 165, 140,
            "Fréquence cardiaque 165 bpm > 140 bpm", OffsetDateTime.parse("2026-11-30T20:10:00.123Z"));
    static final PriseEnCharge AMBULANCE = new PriseEnCharge("ALR-000042", "TN-0089012", "AMBULANCE", true, null, null,
            "FIC-000012", "AMB-000004", OffsetDateTime.parse("2026-11-30T21:30:00+01:00"), OffsetDateTime.parse("2026-11-30T21:10:01+01:00"));

    @BeforeAll
    static void demarrer() {
        RABBITMQ.start();
        connexions = fabrique(RABBITMQ.getAmqpPort());
        admin = new RabbitAdmin(connexions);
    }

    @AfterAll
    static void arreter() {
        connexions.destroy();
    }

    static CachingConnectionFactory fabrique(int port) {
        CachingConnectionFactory c = new CachingConnectionFactory(RABBITMQ.getHost(), port);
        c.setUsername(RABBITMQ.getAdminUsername());
        c.setPassword(RABBITMQ.getAdminPassword());
        c.setConnectionTimeout(2000);
        c.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        c.setPublisherReturns(true);
        return c;
    }

    static PublicationRabbit publication(CachingConnectionFactory c) {
        RabbitTemplate t = new RabbitTemplate(c);
        t.setMandatory(true);
        return new PublicationRabbit(t, new ObjectMapper(), EXCHANGE, Duration.ofSeconds(5), "Africa/Tunis");
    }

    @Test
    void messageConformeAuContratPersistantEtConfirme() throws Exception {
        TopicExchange exchange = new TopicExchange(EXCHANGE, true, false);
        Queue file = new Queue("test.prises-en-charge", true);
        admin.declareExchange(exchange);
        admin.declareQueue(file);
        admin.declareBinding(BindingBuilder.bind(file).to(exchange).with("prise-en-charge.#"));

        publication(connexions).publier(new Ports.PriseEnChargeTerminee(ALERTE, AMBULANCE, null));

        Message recu = new RabbitTemplate(connexions).receive("test.prises-en-charge", 5000);
        assertThat(recu).isNotNull();
        assertThat(recu.getMessageProperties().getReceivedRoutingKey()).isEqualTo("prise-en-charge.ambulance");
        assertThat(recu.getMessageProperties().getReceivedDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(recu.getMessageProperties().getContentType()).isEqualTo("application/json");
        assertThat(recu.getMessageProperties().getMessageId()).isEqualTo("ALR-000042");
        JsonNode p = new ObjectMapper().readTree(recu.getBody());
        assertThat(p.fieldNames()).toIterable().containsExactly("alerteId", "patientId", "niveau", "type", "message",
                "horodatageAlerte", "etat", "aRegulariser", "rendezVousId", "debutRendezVous", "interventionId",
                "arriveeEstimee", "ficheId", "erreur", "horodatage");
        assertThat(p.get("horodatageAlerte").asText()).isEqualTo("2026-11-30T21:10:00+01:00");  // Tunis, à la seconde
        assertThat(p.get("etat").asText()).isEqualTo("AMBULANCE");
        assertThat(p.get("aRegulariser").asBoolean()).isTrue();
        assertThat(p.get("rendezVousId").isNull()).isTrue();
        assertThat(p.get("interventionId").asText()).isEqualTo("AMB-000004");
        assertThat(p.get("arriveeEstimee").asText()).isEqualTo("2026-11-30T21:30:00+01:00");
        assertThat(p.get("erreur").isNull()).isTrue();
    }

    /** P6.3 (D57) : message AlerteEscaladee, clé alerte.escaladee, champs du contrat dans l'ordre. */
    @Test
    void escaladeConformeAuContrat() throws Exception {
        TopicExchange exchange = new TopicExchange(EXCHANGE, true, false);
        Queue file = new Queue("test.escalades", true);
        admin.declareExchange(exchange);
        admin.declareQueue(file);
        admin.declareBinding(BindingBuilder.bind(file).to(exchange).with("alerte.escaladee"));

        var echeance = new Ports.EscaladePlanifiee(12, ALERTE, "AMBULANCE", Duration.ofMinutes(5),
                OffsetDateTime.parse("2026-11-30T21:15:01+01:00"));
        publication(connexions).publier(new Ports.AlerteEscaladee(echeance, "MED-004",
                OffsetDateTime.parse("2026-11-30T20:15:02.456Z")));

        Message recu = new RabbitTemplate(connexions).receive("test.escalades", 5000);
        assertThat(recu).isNotNull();
        assertThat(recu.getMessageProperties().getReceivedRoutingKey()).isEqualTo("alerte.escaladee");
        assertThat(recu.getMessageProperties().getReceivedDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(recu.getMessageProperties().getType()).isEqualTo("alerte-escaladee");
        assertThat(recu.getMessageProperties().getMessageId()).isEqualTo("ALR-000042");
        JsonNode p = new ObjectMapper().readTree(recu.getBody());
        assertThat(p.fieldNames()).toIterable().containsExactly("alerteId", "patientId", "niveau", "type", "message",
                "horodatageAlerte", "workflowId", "etatPriseEnCharge", "delaiAcquittement", "medecinId", "escaladeeLe");
        assertThat(p.get("workflowId").asText()).isEqualTo("WF-000012");
        assertThat(p.get("delaiAcquittement").asText()).isEqualTo("PT5M");
        assertThat(p.get("escaladeeLe").asText()).isEqualTo("2026-11-30T21:15:02+01:00");
        assertThat(p.get("etatPriseEnCharge").asText()).isEqualTo("AMBULANCE");
    }

    @Test
    void sansFileDestinataireLeMessageNEstPasPerduSilencieusement() {
        admin.declareExchange(new TopicExchange("test.sans-file", true, false));
        RabbitTemplate t = new RabbitTemplate(connexions);
        t.setMandatory(true);
        var p = new PublicationRabbit(t, new ObjectMapper(), "test.sans-file", Duration.ofSeconds(5), "Africa/Tunis");
        assertThatThrownBy(() -> p.publier(new Ports.PriseEnChargeTerminee(ALERTE, AMBULANCE, null)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("sans file destinataire");
    }

    @Test
    void courtierInjoignablePanneRequeteNonPartie() {
        CachingConnectionFactory mauvaisPort = fabrique(1);   // aucun courtier sur ce port
        try {
            assertThatThrownBy(() -> publication(mauvaisPort).publier(new Ports.PriseEnChargeTerminee(ALERTE, AMBULANCE, null)))
                    .isInstanceOfSatisfying(ServiceIndisponibleException.class, e -> {
                        assertThat(e.requeteEnvoyee()).isFalse();
                        assertThat(e.getMessage()).startsWith("RabbitMQ indisponible : connexion impossible");
                    });
        } finally {
            mauvaisPort.destroy();
        }
    }
}
