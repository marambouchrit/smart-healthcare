package tn.ginf.smarthealthcare.graphql.modele;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/** Types du contrat GraphQL (les énumérations Java portent exactement les noms du schéma). */
public final class Modele {

    private Modele() {}

    public enum NiveauRisque { FAIBLE, MOYEN, ELEVE }
    public enum NiveauAlerte { INFO, URGENT, CRITIQUE }
    public enum TypeMesure { FREQUENCE_CARDIAQUE, SPO2, CHUTE }
    public enum StatutTraitement { EN_COURS, TERMINE }
    public enum StatutPriseEnCharge { PRISE_EN_CHARGE, A_REGULARISER }
    public enum ActionUrgence { CONSULTATION_URGENCE, AMBULANCE }
    public enum StatutCouverture { OUVERTS, EXPIRES, NON_AFFILIE }
    /** Suivi d'une alerte par l'équipe médicale (P6.3, D57). */
    public enum StatutAlerte { A_ACQUITTER, ESCALADEE, ACQUITTEE }

    public record Constante(String patientId, TypeMesure type, double valeur, OffsetDateTime horodatage) {}

    public record Couverture(String patientId, StatutCouverture statut, String codeVignette, int tauxRemboursement,
                             LocalDate dateFin, OffsetDateTime misAJourLe) {}

    /** Entrée « FiltresPatients » : critères optionnels combinés par ET. */
    public record FiltresPatients(String serviceCode, String pathologie, List<NiveauRisque> niveauRisque) {}

    public record ConstanteInput(TypeMesure type, double valeur, OffsetDateTime horodatage) {}

    public record CouvertureInput(String identifiantPatient, StatutCouverture statut, String codeVignette,
                                  int tauxRemboursement, LocalDate dateFin) {}

    public record ServiceHospitalier(String code, String libelle) {}

    public record Medecin(String id, String nom, String prenom, String specialite, String serviceCode) {}

    public record Patient(String id, String nom, String prenom, LocalDate dateNaissance, String sexe,
                          String telephone, String serviceCode, String pathologie, NiveauRisque niveauRisque,
                          String medecinTraitantId) {}

    public record Traitement(String id, String patientId, String medecinId, String medicament, String dosage,
                             String posologie, LocalDate dateDebut, LocalDate dateFin, StatutTraitement statut) {}

    /** Suivi P6.3 : escaladeeVersId = médecin prévenu lors de l'escalade (champ escaladeeVers du schéma). */
    public record Alerte(String id, String patientId, NiveauAlerte niveau, TypeMesure type, double valeur,
                         double seuil, String message, OffsetDateTime horodatage, StatutAlerte statut,
                         OffsetDateTime acquitteeLe, String acquitteePar, OffsetDateTime escaladeeLe,
                         String escaladeeVersId) {

        /** Nouvelle alerte, pas encore suivie (A_ACQUITTER). */
        public Alerte(String id, String patientId, NiveauAlerte niveau, TypeMesure type, double valeur, double seuil,
                      String message, OffsetDateTime horodatage) {
            this(id, patientId, niveau, type, valeur, seuil, message, horodatage, StatutAlerte.A_ACQUITTER, null, null,
                    null, null);
        }
    }

    public record FicheUrgence(String id, String patientId, String alerteId, StatutPriseEnCharge statutPriseEnCharge,
                               ActionUrgence action, String identifiantRendezVous, OffsetDateTime dateRendezVous,
                               String commentaire, OffsetDateTime creeeLe) {}

    // Entrées des mutations (input du schéma)
    public record AlerteInput(String identifiantAlerte, String identifiantPatient, NiveauAlerte niveau, TypeMesure type,
                              double valeur, double seuil, String message, OffsetDateTime horodatage) {}

    public record FicheUrgenceInput(String identifiantPatient, String identifiantAlerte,
                                    StatutPriseEnCharge statutPriseEnCharge, ActionUrgence action,
                                    String identifiantRendezVous, OffsetDateTime dateRendezVous, String commentaire) {}
}
