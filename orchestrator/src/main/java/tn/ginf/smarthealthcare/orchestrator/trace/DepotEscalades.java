package tn.ginf.smarthealthcare.orchestrator.trace;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tn.ginf.smarthealthcare.orchestrator.workflow.Ports;
import tn.ginf.smarthealthcare.orchestrator.workflow.Ports.AlerteRecue;
import tn.ginf.smarthealthcare.orchestrator.workflow.Ports.EscaladePlanifiee;
import tn.ginf.smarthealthcare.orchestrator.workflow.Ports.EtapeTrace;

/**
 * Échéances d'acquittement (P6.3, D57 ; migration V2__escalades.sql) et étapes d'escalade ajoutées à la trace du
 * workflow d'origine, après sa fin.
 */
@Repository
public class DepotEscalades implements Ports.Escalades {

    private final JdbcTemplate jdbc;

    public DepotEscalades(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Une seule échéance par alerte : une alerte déjà planifiée (alerte reçue deux fois) n'est pas replanifiée. */
    @Override
    public void planifier(EscaladePlanifiee e) {
        AlerteRecue a = e.alerte();
        String message = a.message().length() <= 300 ? a.message() : a.message().substring(0, 300);
        jdbc.update("INSERT INTO escalade (alerte_id, workflow_id, patient_id, niveau, type, valeur, seuil, message, "
                        + "horodatage_alerte, etat_prise_en_charge, delai, echeance) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                        + "ON CONFLICT (alerte_id) DO NOTHING",
                a.id(), e.workflowId(), a.patientId(), a.niveau(), a.type(), a.valeur(), a.seuil(), message,
                a.horodatage(), e.etatPriseEnCharge(), e.delai().toString(), e.echeance());
    }

    @Override
    public List<EscaladePlanifiee> aEcheance(OffsetDateTime maintenant, int limite) {
        return jdbc.query("SELECT * FROM escalade WHERE statut = 'EN_ATTENTE' AND echeance <= ? ORDER BY echeance LIMIT ?",
                (rs, n) -> new EscaladePlanifiee(rs.getLong("workflow_id"),
                        new AlerteRecue(rs.getString("alerte_id"), rs.getString("patient_id"), rs.getString("niveau"),
                                rs.getString("type"), rs.getDouble("valeur"), rs.getDouble("seuil"), rs.getString("message"),
                                rs.getObject("horodatage_alerte", OffsetDateTime.class)),
                        rs.getString("etat_prise_en_charge"), Duration.parse(rs.getString("delai")),
                        rs.getObject("echeance", OffsetDateTime.class)),
                maintenant, limite);
    }

    @Override
    public void reporter(String alerteId, OffsetDateTime nouvelleEcheance, String erreur) {
        jdbc.update("UPDATE escalade SET echeance = ?, reports = reports + 1, derniere_erreur = ? WHERE alerte_id = ?",
                nouvelleEcheance, erreur, alerteId);
    }

    @Override
    public void clore(String alerteId, String statut, OffsetDateTime le) {
        jdbc.update("UPDATE escalade SET statut = ?, cloturee_le = ? WHERE alerte_id = ?", statut, le, alerteId);
    }

    /** Étape ajoutée après la dernière étape du workflow (numéro suivant calculé par la base). */
    @Override
    public void tracer(long workflowId, EtapeTrace e) {
        jdbc.update("INSERT INTO workflow_etape (workflow_id, ordre, nom, service, debut, duree_ms, tentatives, statut, detail) "
                        + "SELECT ?, COALESCE(MAX(ordre), 0) + 1, ?, ?, ?, ?, ?, ?, ? FROM workflow_etape WHERE workflow_id = ?",
                workflowId, e.nom(), e.service(), e.debut(), e.dureeMs(), e.tentatives(), e.statut(), e.detail(), workflowId);
    }
}
