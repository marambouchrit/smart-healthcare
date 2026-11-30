package tn.ginf.smarthealthcare.notifications;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Service Notifications (P6.1, D56) : consomme les messages « prise en charge terminée » publiés par l'orchestrateur
 * sur RabbitMQ (contracts/notifications/asyncapi.yaml) et prévient, de façon simulée, le médecin traitant et le
 * contact familial du patient. Lecture des notifications envoyées : GET /notifications.
 */
@SpringBootApplication
public class NotificationsApplication {

    public static void main(String[] args) {
        SpringApplication.run(NotificationsApplication.class, args);
    }
}
