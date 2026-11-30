package tn.ginf.smarthealthcare.notifications.amqp;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.FanoutExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Topologie RabbitMQ du contrat contracts/notifications/asyncapi.yaml, déclarée au démarrage (idempotent : rien ne
 * change si elle existe déjà). L'orchestrateur déclare le même exchange : peu importe qui démarre en premier.
 * <pre>
 *  exchange topic « smart-healthcare.prises-en-charge » ──(prise-en-charge.#)──► file « notifications.prises-en-charge »
 *                                                 ──(alerte.escaladee)───► file « notifications.escalades » (P6.3)
 *  message rejeté ──► exchange fanout « …dlx » ──► file « notifications.prises-en-charge.rejetes »
 * </pre>
 */
@Configuration
public class ConfigurationRabbit {

    @Bean
    TopicExchange exchangePrisesEnCharge(@Value("${notifications.exchange}") String nom) {
        return new TopicExchange(nom, true, false);
    }

    @Bean
    FanoutExchange exchangeRejets(@Value("${notifications.exchange-rejets}") String nom) {
        return new FanoutExchange(nom, true, false);
    }

    @Bean
    Queue fileNotifications(@Value("${notifications.file}") String nom,
                            @Value("${notifications.exchange-rejets}") String exchangeRejets) {
        return QueueBuilder.durable(nom).deadLetterExchange(exchangeRejets).build();
    }

    /** P6.3 (D57) : messages AlerteEscaladee, même file de lettres mortes. */
    @Bean
    Queue fileEscalades(@Value("${notifications.file-escalades}") String nom,
                        @Value("${notifications.exchange-rejets}") String exchangeRejets) {
        return QueueBuilder.durable(nom).deadLetterExchange(exchangeRejets).build();
    }

    @Bean
    Binding liaisonEscalades(Queue fileEscalades, TopicExchange exchangePrisesEnCharge) {
        return BindingBuilder.bind(fileEscalades).to(exchangePrisesEnCharge).with("alerte.escaladee");
    }

    @Bean
    Queue fileRejets(@Value("${notifications.file-rejets}") String nom) {
        return QueueBuilder.durable(nom).build();
    }

    @Bean
    Binding liaisonPrisesEnCharge(Queue fileNotifications, TopicExchange exchangePrisesEnCharge) {
        return BindingBuilder.bind(fileNotifications).to(exchangePrisesEnCharge).with("prise-en-charge.#");
    }

    @Bean
    Binding liaisonRejets(Queue fileRejets, FanoutExchange exchangeRejets) {
        return BindingBuilder.bind(fileRejets).to(exchangeRejets);
    }
}
