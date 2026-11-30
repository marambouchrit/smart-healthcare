package tn.ginf.smarthealthcare.graphql.web;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.graphql.data.method.annotation.SchemaMapping;
import org.springframework.stereotype.Controller;
import tn.ginf.smarthealthcare.graphql.modele.Modele.Alerte;
import tn.ginf.smarthealthcare.graphql.modele.Modele.AlerteInput;
import tn.ginf.smarthealthcare.graphql.modele.Modele.Constante;
import tn.ginf.smarthealthcare.graphql.modele.Modele.ConstanteInput;
import tn.ginf.smarthealthcare.graphql.modele.Modele.Couverture;
import tn.ginf.smarthealthcare.graphql.modele.Modele.CouvertureInput;
import tn.ginf.smarthealthcare.graphql.modele.Modele.FicheUrgence;
import tn.ginf.smarthealthcare.graphql.modele.Modele.FicheUrgenceInput;
import tn.ginf.smarthealthcare.graphql.modele.Modele.Medecin;
import tn.ginf.smarthealthcare.graphql.modele.Modele.Patient;
import tn.ginf.smarthealthcare.graphql.modele.Modele.ServiceHospitalier;
import tn.ginf.smarthealthcare.graphql.modele.Modele.StatutTraitement;
import tn.ginf.smarthealthcare.graphql.modele.Modele.Traitement;
import tn.ginf.smarthealthcare.graphql.seed.VueConsolidee;
import tn.ginf.smarthealthcare.graphql.web.Erreurs.NonTrouve;

/**
 * Query patient(id) (dossier consolidé, P2.GQL.1) ; mutations de l'orchestrateur : enregistrerAlerte, creerFicheUrgence,
 * enregistrerConstantes (D18), mettreAJourCouverture, escaladerAlerte (P6.3) ; du client web : acquitterAlerte (P6.3).
 * patients(filtres), services et historiqueSoins : P2.GQL.2 et P2.GQL.3.
 */
@Controller
public class DashboardController {

    private static final Logger log = LoggerFactory.getLogger(DashboardController.class);

    private final VueConsolidee vue;
    private final Clock horloge;

    public DashboardController(VueConsolidee vue, Clock horloge) {
        this.vue = vue;
        this.horloge = horloge;
    }

    // ---------------- Query ----------------

    @QueryMapping
    public Patient patient(@Argument String id) {
        return vue.patient(id).orElse(null);
    }

    // ---------------- Mutations ----------------

    @MutationMapping
    public Alerte enregistrerAlerte(@Argument AlerteInput alerte) {
        exigerPatient(alerte.identifiantPatient());
        Alerte a = new Alerte(alerte.identifiantAlerte(), alerte.identifiantPatient(), alerte.niveau(), alerte.type(),
                alerte.valeur(), alerte.seuil(), alerte.message(), alerte.horodatage());
        if (!vue.enregistrer(a)) {
            // envoi répété de la même alerte (ex. nouvelle tentative de l'orchestrateur) : idempotent
            log.info("enregistrerAlerte {} déjà enregistrée : renvoi de l'existante", a.id());
            return vue.alerte(a.id()).orElseThrow();
        }
        log.info("enregistrerAlerte {} patient={} niveau={}", a.id(), a.patientId(), a.niveau());
        return vue.alerte(a.id()).orElseThrow();
    }

    @MutationMapping
    public FicheUrgence creerFicheUrgence(@Argument FicheUrgenceInput fiche) {
        exigerPatient(fiche.identifiantPatient());
        Alerte alerte = vue.alerte(fiche.identifiantAlerte())
                .orElseThrow(() -> new NonTrouve("Alerte inconnue : " + fiche.identifiantAlerte()));
        if (!alerte.patientId().equals(fiche.identifiantPatient())) {
            throw new Erreurs.Invalide("L'alerte " + alerte.id() + " ne concerne pas le patient " + fiche.identifiantPatient());
        }
        // identifiant FIC-xxxxxx attribué par la base (continue après un redémarrage)
        FicheUrgence f = vue.creerFiche(new FicheUrgence(null, fiche.identifiantPatient(),
                alerte.id(), fiche.statutPriseEnCharge(), fiche.action(), fiche.identifiantRendezVous(),
                fiche.dateRendezVous(), fiche.commentaire(), OffsetDateTime.now(horloge).withNano(0)));
        log.info("creerFicheUrgence {} patient={} alerte={} action={}", f.id(), f.patientId(), f.alerteId(), f.action());
        return f;
    }

    /** P6.3 (D57) : le médecin prend l'alerte en compte depuis le client web ; idempotent. */
    @MutationMapping
    public Alerte acquitterAlerte(@Argument String identifiantAlerte, @Argument String acquitteePar) {
        String par = acquitteePar == null ? "" : acquitteePar.strip();
        if (par.isEmpty() || par.length() > 50) {
            throw new Erreurs.Invalide("acquitteePar doit contenir de 1 à 50 caractères.");
        }
        exigerAlerte(identifiantAlerte);
        if (vue.acquitter(identifiantAlerte, par, OffsetDateTime.now(horloge).withNano(0))) {
            log.info("acquitterAlerte {} par {}", identifiantAlerte, par);
        } else {
            log.info("acquitterAlerte {} : déjà acquittée, inchangée", identifiantAlerte);
        }
        return vue.alerte(identifiantAlerte).orElseThrow();
    }

    /**
     * P6.3 (D57) : l'orchestrateur, à l'échéance du délai d'acquittement. N'escalade que si l'alerte est encore
     * A_ACQUITTER ; sinon elle est renvoyée inchangée et l'appelant lit son statut.
     */
    @MutationMapping
    public Alerte escaladerAlerte(@Argument String identifiantAlerte, @Argument String identifiantMedecin) {
        exigerAlerte(identifiantAlerte);
        vue.medecin(identifiantMedecin).orElseThrow(() -> new NonTrouve("Médecin inconnu : " + identifiantMedecin));
        boolean escaladee = vue.escalader(identifiantAlerte, identifiantMedecin, OffsetDateTime.now(horloge).withNano(0));
        Alerte a = vue.alerte(identifiantAlerte).orElseThrow();
        log.info("escaladerAlerte {} → {} : {}", identifiantAlerte, identifiantMedecin,
                escaladee ? "escaladée" : "inchangée (statut " + a.statut() + ")");
        return a;
    }

    @MutationMapping
    public List<Constante> enregistrerConstantes(@Argument String identifiantPatient, @Argument List<ConstanteInput> constantes) {
        exigerPatient(identifiantPatient);
        if (constantes.isEmpty()) {
            throw new Erreurs.Invalide("La liste des constantes est vide.");
        }
        constantes.forEach(c -> vue.enregistrer(new Constante(identifiantPatient, c.type(), c.valeur(), c.horodatage())));
        log.info("enregistrerConstantes patient={} : {}", identifiantPatient,
                constantes.stream().map(c -> c.type() + "=" + c.valeur()).toList());
        return vue.dernieresConstantes(identifiantPatient);
    }

    @MutationMapping
    public Couverture mettreAJourCouverture(@Argument CouvertureInput couverture) {
        exigerPatient(couverture.identifiantPatient());
        if (couverture.tauxRemboursement() < 0 || couverture.tauxRemboursement() > 100) {
            throw new Erreurs.Invalide("Taux de remboursement hors de 0..100 : " + couverture.tauxRemboursement());
        }
        Couverture c = new Couverture(couverture.identifiantPatient(), couverture.statut(), couverture.codeVignette(),
                couverture.tauxRemboursement(), couverture.dateFin(), OffsetDateTime.now(horloge).withNano(0));
        vue.enregistrer(c);
        log.info("mettreAJourCouverture patient={} statut={} taux={} %", c.patientId(), c.statut(), c.tauxRemboursement());
        return c;
    }

    private void exigerAlerte(String id) {
        vue.alerte(id).orElseThrow(() -> new NonTrouve("Alerte inconnue : " + id));
    }

    private void exigerPatient(String id) {
        vue.patient(id).orElseThrow(() -> new NonTrouve("Patient inconnu : " + id));
    }

    // ---------------- Champs calculés ----------------

    @SchemaMapping
    public ServiceHospitalier service(Patient p) { return vue.service(p.serviceCode()).orElseThrow(); }

    @SchemaMapping
    public Medecin medecinTraitant(Patient p) { return vue.medecin(p.medecinTraitantId()).orElse(null); }

    /** Dernière valeur de chaque type de mesure (enregistrerConstantes, D18). */
    @SchemaMapping
    public List<Constante> dernieresConstantes(Patient p) { return vue.dernieresConstantes(p.id()); }

    /** Dernière couverture CNAM transmise par l'orchestrateur ; null si jamais vérifiée. */
    @SchemaMapping
    public Couverture couverture(Patient p) { return vue.couverture(p.id()).orElse(null); }

    @SchemaMapping
    public List<Alerte> alertesRecentes(Patient p, @Argument int limite) { return vue.alertesRecentes(p.id(), limite); }

    @SchemaMapping
    public List<FicheUrgence> fichesUrgence(Patient p, @Argument int limite) { return vue.fiches(p.id(), limite); }

    @SchemaMapping
    public List<Traitement> traitementsEnCours(Patient p) {
        return vue.traitements(p.id()).stream().filter(t -> t.statut() == StatutTraitement.EN_COURS).toList();
    }

    @SchemaMapping(typeName = "Medecin", field = "service")
    public ServiceHospitalier serviceDuMedecin(Medecin m) { return vue.service(m.serviceCode()).orElseThrow(); }

    @SchemaMapping
    public Medecin prescripteur(Traitement t) { return vue.medecin(t.medecinId()).orElseThrow(); }

    @SchemaMapping(typeName = "FicheUrgence", field = "patient")
    public Patient patientDeLaFiche(FicheUrgence f) { return vue.patient(f.patientId()).orElseThrow(); }

    /** P6.3 : médecin prévenu lors de l'escalade ; null si l'alerte n'a pas été escaladée. */
    @SchemaMapping(typeName = "Alerte", field = "escaladeeVers")
    public Medecin escaladeeVers(Alerte a) {
        return a.escaladeeVersId() == null ? null : vue.medecin(a.escaladeeVersId()).orElse(null);
    }

    @SchemaMapping(typeName = "FicheUrgence", field = "alerte")
    public Alerte alerteDeLaFiche(FicheUrgence f) { return vue.alerte(f.alerteId()).orElseThrow(); }
}
