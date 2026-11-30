package tn.ginf.smarthealthcare.notifications.amqp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tn.ginf.smarthealthcare.notifications.domaine.AlerteEscaladee;
import tn.ginf.smarthealthcare.notifications.domaine.DepotNotifications;
import tn.ginf.smarthealthcare.notifications.domaine.PriseEnChargeTerminee;
import tn.ginf.smarthealthcare.notifications.domaine.PriseEnChargeTerminee.MessageInvalideException;
import tn.ginf.smarthealthcare.notifications.domaine.RegleDestinataires;
import tn.ginf.smarthealthcare.notifications.domaine.RegleDestinataires.NotificationAEnvoyer;

/**
 * Consommateur des files « notifications.prises-en-charge » (opération recevoirPriseEnCharge du contrat AsyncAPI) et
 * « notifications.escalades » (opération recevoirEscalade, P6.3, D57).
 * Acquittement manuel :
 * <ul>
 *   <li>ack seulement après l'enregistrement des notifications : un arrêt brutal avant l'ack fait redistribuer le
 *       message, et l'idempotence du dépôt évite les doublons ;</li>
 *   <li>message non conforme au contrat → reject sans redistribution → file de lettres mortes ;</li>
 *   <li>autre erreur (base indisponible…) → nack avec redistribution, après une courte attente.</li>
 * </ul>
 */
@Component
public class ReceptionPrisesEnCharge {

    private static final Logger log = LoggerFactory.getLogger(ReceptionPrisesEnCharge.class);

    private final ObjectMapper json;
    private final RegleDestinataires regle;
    private final DepotNotifications depot;
    private final Duration attente;

    public ReceptionPrisesEnCharge(ObjectMapper json, RegleDestinataires regle, DepotNotifications depot,
                                   @Value("${notifications.attente-avant-nouvel-essai}") Duration attente) {
        this.json = json;
        this.regle = regle;
        this.depot = depot;
        this.attente = attente;
    }

    @RabbitListener(queues = "${notifications.file}")
    public void recevoir(Message message, Channel canal) throws IOException {
        traiter(message, canal, () -> {
            PriseEnChargeTerminee m = PriseEnChargeTerminee.lire(message.getBody(), json);
            return new Traite(m.alerteId(), depot.enregistrer(m, regle.destinataires(m)));
        });
    }

    /** P6.3 : alerte non acquittée → urgentiste de garde prévenu (e-mail et SMS). */
    @RabbitListener(queues = "${notifications.file-escalades}")
    public void recevoirEscalade(Message message, Channel canal) throws IOException {
        traiter(message, canal, () -> {
            AlerteEscaladee m = AlerteEscaladee.lire(message.getBody(), json);
            return new Traite(m.alerteId(), depot.enregistrer(m, regle.destinataires(m)));
        });
    }

    private record Traite(String alerteId, List<NotificationAEnvoyer> ajoutees) {}

    private void traiter(Message message, Channel canal, java.util.function.Supplier<Traite> traitement) throws IOException {
        long etiquette = message.getMessageProperties().getDeliveryTag();
        try {
            Traite t = traitement.get();
            if (t.ajoutees().isEmpty()) {
                log.info("[{}] Message déjà traité (redistribution) : aucune nouvelle notification", t.alerteId());
            }
            // Envoi simulé : la notification est écrite dans le journal (et déjà enregistrée en base)
            t.ajoutees().forEach(n -> log.info("[{}] [SIMULATION] {} → {} ({}) : {}", t.alerteId(), n.canal(), n.nom(),
                    n.adresse(), n.contenu()));
            canal.basicAck(etiquette, false);
        } catch (MessageInvalideException e) {
            log.warn("Message rejeté vers la file de lettres mortes : {}", e.getMessage());
            canal.basicReject(etiquette, false);
        } catch (RuntimeException e) {
            log.error("Traitement impossible, message remis en file dans {} : {}", attente, e.getMessage());
            pause();
            canal.basicNack(etiquette, false, true);
        }
    }

    private void pause() {
        try {
            Thread.sleep(attente.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
