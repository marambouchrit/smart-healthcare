package tn.ginf.smarthealthcare.notifications.web;

import java.net.URI;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tn.ginf.smarthealthcare.notifications.domaine.DepotNotifications;
import tn.ginf.smarthealthcare.notifications.domaine.DepotNotifications.Notification;

/**
 * Lecture des notifications envoyées (contracts/notifications/notifications-openapi.yaml) ; exposée par la gateway
 * sur {@code /notifications} avec jeton JWT (D56).
 */
@RestController
public class NotificationsController {

    private final DepotNotifications depot;

    public NotificationsController(DepotNotifications depot) {
        this.depot = depot;
    }

    @GetMapping("/notifications")
    public List<Notification> listerNotifications(@RequestParam(required = false) String patientId,
                                                  @RequestParam(required = false) String alerteId,
                                                  @RequestParam(required = false) String limite) {
        if (patientId != null && !patientId.matches("^TN-[0-9]{7}$")) {
            throw requeteInvalide("Le paramètre patientId doit être TN- suivi de 7 chiffres.");
        }
        if (alerteId != null && !alerteId.matches("^ALR-[0-9]{6}$")) {
            throw requeteInvalide("Le paramètre alerteId doit être ALR- suivi de 6 chiffres.");
        }
        int n = 50;
        if (limite != null) {
            try {
                n = Integer.parseInt(limite);
            } catch (NumberFormatException e) {
                n = -1;
            }
            if (n < 1 || n > 200) {
                throw requeteInvalide("Le paramètre limite doit être un entier de 1 à 200.");
            }
        }
        return depot.lister(patientId, alerteId, n);
    }

    private static ErrorResponseException requeteInvalide(String detail) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
        p.setType(URI.create("/problemes/requete-invalide"));
        p.setTitle("Requête invalide");
        return new ErrorResponseException(HttpStatus.BAD_REQUEST, p, null);
    }
}
