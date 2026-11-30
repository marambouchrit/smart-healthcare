package tn.ginf.smarthealthcare.notifications.domaine;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tn.ginf.smarthealthcare.notifications.domaine.RegleDestinataires.NotificationAEnvoyer;

/** Notifications envoyées, base « notifications » (JDBC + Flyway, comme le tableau de bord, D36). */
@Repository
public class DepotNotifications {

    /** Schéma Notification de contracts/notifications/notifications-openapi.yaml. */
    public record Destinataire(String type, String identifiant, String nom, String lien) {}

    public record Notification(String id, String alerteId, String patientId, String motif, String etatPriseEnCharge,
                               Destinataire destinataire, String canal, String adresse, String contenu,
                               OffsetDateTime envoyeeLe) {}

    private final JdbcTemplate jdbc;
    private final ZoneId fuseau;

    public DepotNotifications(JdbcTemplate jdbc, @Value("${notifications.fuseau}") String fuseau) {
        this.jdbc = jdbc;
        this.fuseau = ZoneId.of(fuseau);
    }

    /**
     * Enregistre les notifications d'un message dans une seule transaction. Idempotent : une notification déjà
     * enregistrée pour la même alerte, le même motif, le même type de destinataire et le même canal est ignorée
     * (message redistribué).
     *
     * @return les notifications réellement ajoutées (vide si le message avait déjà été traité)
     */
    @Transactional
    public List<NotificationAEnvoyer> enregistrer(PriseEnChargeTerminee m, List<NotificationAEnvoyer> liste) {
        return enregistrer(m.alerteId(), m.patientId(), "PRISE_EN_CHARGE", m.etat(), liste);
    }

    /** P6.3 : notifications d'escalade (motif ESCALADE), idempotentes de la même façon. */
    @Transactional
    public List<NotificationAEnvoyer> enregistrer(AlerteEscaladee m, List<NotificationAEnvoyer> liste) {
        return enregistrer(m.alerteId(), m.patientId(), "ESCALADE", m.etatPriseEnCharge(), liste);
    }

    private List<NotificationAEnvoyer> enregistrer(String alerteId, String patientId, String motif, String etat,
                                                   List<NotificationAEnvoyer> liste) {
        List<NotificationAEnvoyer> ajoutees = new ArrayList<>();
        for (NotificationAEnvoyer n : liste) {
            int lignes = jdbc.update("""
                    INSERT INTO notification (alerte_id, patient_id, motif, etat_prise_en_charge, destinataire_type,
                                              destinataire_id, destinataire_nom, destinataire_lien, canal, adresse, contenu)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT ON CONSTRAINT notification_unique_par_destinataire DO NOTHING""",
                    alerteId, patientId, motif, etat, n.type().name(), n.destinataireId(), n.nom(), n.lien(),
                    n.canal().name(), n.adresse(), n.contenu());
            if (lignes == 1) {
                ajoutees.add(n);
            }
        }
        return ajoutees;
    }

    public List<Notification> lister(String patientId, String alerteId, int limite) {
        StringBuilder sql = new StringBuilder("SELECT * FROM notification WHERE 1 = 1");
        List<Object> parametres = new ArrayList<>();
        if (patientId != null) {
            sql.append(" AND patient_id = ?");
            parametres.add(patientId);
        }
        if (alerteId != null) {
            sql.append(" AND alerte_id = ?");
            parametres.add(alerteId);
        }
        sql.append(" ORDER BY id DESC LIMIT ?");
        parametres.add(limite);
        return jdbc.query(sql.toString(), (rs, i) -> new Notification(
                "NOT-%06d".formatted(rs.getLong("id")), rs.getString("alerte_id"), rs.getString("patient_id"),
                rs.getString("motif"), rs.getString("etat_prise_en_charge"),
                new Destinataire(rs.getString("destinataire_type"), rs.getString("destinataire_id"),
                        rs.getString("destinataire_nom"), rs.getString("destinataire_lien")),
                rs.getString("canal"), rs.getString("adresse"), rs.getString("contenu"),
                rs.getObject("envoyee_le", OffsetDateTime.class).atZoneSameInstant(fuseau).toOffsetDateTime()
                        .truncatedTo(ChronoUnit.SECONDS)),
                parametres.toArray());
    }
}
