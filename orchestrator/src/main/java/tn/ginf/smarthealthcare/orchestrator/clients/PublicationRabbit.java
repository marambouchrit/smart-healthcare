package tn.ginf.smarthealthcare.orchestrator.clients;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;
import tn.ginf.smarthealthcare.orchestrator.workflow.Ports;
import tn.ginf.smarthealthcare.orchestrator.workflow.Ports.PriseEnCharge;
import tn.ginf.smarthealthcare.orchestrator.workflow.ServiceIndisponibleException;

/**
 * Publication du message « PriseEnChargeTerminee » sur RabbitMQ (P6.1, D56 ; contrat
 * contracts/notifications/asyncapi.yaml, opération publierPriseEnCharge).
 * <ul>
 *   <li>message persistant sur l'exchange topic durable, clé {@code prise-en-charge.<etat>} ;</li>
 *   <li>l'orchestrateur attend la <b>confirmation du courtier</b> (publisher confirms), pas le destinataire ;</li>
 *   <li>message sans file liée (mandatory) → renvoyé par le courtier → erreur : il serait perdu sinon ;</li>
 *   <li>courtier injoignable → {@link ServiceIndisponibleException} « non partie » ; confirmation absente ou
 *       négative → « partie » (le consommateur étant idempotent, un nouvel essai reste sans danger).</li>
 * </ul>
 */
@Component
public class PublicationRabbit implements Ports.Notifications, Ports.PublicationEscalade {

    /** L'exchange est déclaré par les deux côtés (idempotent) : l'ordre de démarrage est sans importance. */
    @Configuration(proxyBeanMethods = false)
    static class Topologie {
        @Bean
        TopicExchange exchangePrisesEnCharge(@Value("${orchestrateur.notifications.exchange}") String nom) {
            return new TopicExchange(nom, true, false);
        }
    }

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    private final RabbitTemplate rabbit;
    private final ObjectMapper json;
    private final String exchange;
    private final Duration delaiConfirmation;
    private final ZoneId fuseau;

    public PublicationRabbit(RabbitTemplate rabbit, ObjectMapper json,
                             @Value("${orchestrateur.notifications.exchange}") String exchange,
                             @Value("${orchestrateur.notifications.delai-confirmation}") Duration delaiConfirmation,
                             @Value("${orchestrateur.fuseau}") String fuseau) {
        this.rabbit = rabbit;
        this.json = json;
        this.exchange = exchange;
        this.delaiConfirmation = delaiConfirmation;
        this.fuseau = ZoneId.of(fuseau);
    }

    @Override
    public void publier(Ports.PriseEnChargeTerminee m) {
        PriseEnCharge r = m.resultat();
        envoyer(cleDeRoutage(r.etat()), r.alerteId(), "prise-en-charge-terminee", corps(m));
    }

    /** P6.3 (D57) : message AlerteEscaladee, clé alerte.escaladee, mêmes garanties que la fin de workflow. */
    @Override
    public void publier(Ports.AlerteEscaladee m) {
        envoyer(CLE_ESCALADE, m.escalade().alerte().id(), "alerte-escaladee", corps(m));
    }

    static final String CLE_ESCALADE = "alerte.escaladee";

    private void envoyer(String cle, String alerteId, String type, byte[] corps) {
        Message message = MessageBuilder.withBody(corps)
                .setContentType("application/json")
                .setContentEncoding("utf-8")
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                .setMessageId(alerteId)
                .setCorrelationId(alerteId)
                .setType(type)
                .setTimestamp(new Date())
                .build();
        CorrelationData confirmation = new CorrelationData(alerteId);
        try {
            rabbit.send(exchange, cle, message, confirmation);
        } catch (AmqpConnectException e) {
            throw new ServiceIndisponibleException("RabbitMQ", false, "connexion impossible (" + cause(e) + ")", e);
        } catch (AmqpException e) {
            throw new ServiceIndisponibleException("RabbitMQ", true, cause(e), e);
        }
        CorrelationData.Confirm resultat;
        try {
            resultat = confirmation.getFuture().get(delaiConfirmation.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new ServiceIndisponibleException("RabbitMQ", true, "pas de confirmation du courtier en " + delaiConfirmation, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ServiceIndisponibleException("RabbitMQ", true, "attente de la confirmation interrompue", e);
        } catch (ExecutionException e) {
            throw new ServiceIndisponibleException("RabbitMQ", true, cause(e), e);
        }
        if (!resultat.isAck()) {
            throw new ServiceIndisponibleException("RabbitMQ", true, "message refusé par le courtier (" + resultat.getReason() + ")", null);
        }
        if (confirmation.getReturned() != null) {
            // erreur de configuration, pas une panne passagère : pas de nouvel essai
            throw new IllegalStateException("message " + cle + " sans file destinataire (renvoyé par le courtier : "
                    + confirmation.getReturned().getReplyText() + ")");
        }
    }

    static String cleDeRoutage(String etat) {
        return "prise-en-charge." + etat.toLowerCase();
    }

    /** Payload du contrat : tous les champs présents, null si sans objet ; dates à la seconde, fuseau de Tunis. */
    byte[] corps(Ports.PriseEnChargeTerminee m) {
        var a = m.alerte();
        var r = m.resultat();
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("alerteId", r.alerteId());
        p.put("patientId", r.patientId());
        p.put("niveau", a.niveau());
        p.put("type", a.type());
        p.put("message", a.message());
        p.put("horodatageAlerte", date(a.horodatage()));
        p.put("etat", r.etat());
        p.put("aRegulariser", r.aRegulariser());
        p.put("rendezVousId", r.rendezVousId());
        p.put("debutRendezVous", date(r.debutRendezVous()));
        p.put("interventionId", r.interventionId());
        p.put("arriveeEstimee", date(r.arriveeEstimee()));
        p.put("ficheId", r.ficheId());
        p.put("erreur", m.erreur());
        p.put("horodatage", date(r.horodatage()));
        try {
            return json.writeValueAsBytes(p);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Message non sérialisable", e);
        }
    }

    /** Payload AlerteEscaladee du contrat ; workflowId au format public WF- + 6 chiffres. */
    byte[] corps(Ports.AlerteEscaladee m) {
        var e = m.escalade();
        var a = e.alerte();
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("alerteId", a.id());
        p.put("patientId", a.patientId());
        p.put("niveau", a.niveau());
        p.put("type", a.type());
        p.put("message", a.message());
        p.put("horodatageAlerte", date(a.horodatage()));
        p.put("workflowId", "WF-%06d".formatted(e.workflowId()));
        p.put("etatPriseEnCharge", e.etatPriseEnCharge());
        p.put("delaiAcquittement", e.delai().toString());
        p.put("medecinId", m.medecinId());
        p.put("escaladeeLe", date(m.escaladeeLe()));
        try {
            return json.writeValueAsBytes(p);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Message non sérialisable", ex);
        }
    }

    private String date(OffsetDateTime d) {
        return d == null ? null : d.atZoneSameInstant(fuseau).toOffsetDateTime().truncatedTo(ChronoUnit.SECONDS).format(ISO);
    }

    private static String cause(Throwable e) {
        Throwable c = e;
        while (c.getCause() != null) {
            c = c.getCause();
        }
        return c.getClass().getSimpleName() + (c.getMessage() == null ? "" : " : " + c.getMessage());
    }
}
