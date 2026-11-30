-- Échéances d'acquittement des alertes (P6.3, D57) : notées à la fin du workflow, traitées par la tâche planifiée
-- SurveillanceAcquittements, conservées en base pour reprendre après un redémarrage de l'orchestrateur.
-- EN_ATTENTE → ESCALADEE (urgentiste prévenu) ou ACQUITTEE (acquittée à temps) ; une panne reporte l'échéance.

CREATE TABLE escalade (
    alerte_id           VARCHAR(40)      PRIMARY KEY,
    workflow_id         BIGINT           NOT NULL REFERENCES workflow (id) ON DELETE CASCADE,
    patient_id          VARCHAR(10)      NOT NULL,
    niveau              VARCHAR(10)      NOT NULL,
    type                VARCHAR(30)      NOT NULL,
    valeur              DOUBLE PRECISION NOT NULL,
    seuil               DOUBLE PRECISION NOT NULL,
    message             VARCHAR(300)     NOT NULL,
    horodatage_alerte   TIMESTAMPTZ      NOT NULL,
    etat_prise_en_charge VARCHAR(10)     NOT NULL CHECK (etat_prise_en_charge IN ('TERMINE', 'AMBULANCE', 'ECHEC')),
    delai               VARCHAR(20)      NOT NULL,   -- durée ISO 8601 (PT5M)
    echeance            TIMESTAMPTZ      NOT NULL,
    statut              VARCHAR(10)      NOT NULL DEFAULT 'EN_ATTENTE'
                                         CHECK (statut IN ('EN_ATTENTE', 'ESCALADEE', 'ACQUITTEE')),
    reports             INTEGER          NOT NULL DEFAULT 0,
    derniere_erreur     VARCHAR(500),
    cloturee_le         TIMESTAMPTZ
);

CREATE INDEX idx_escalade_en_attente ON escalade (echeance) WHERE statut = 'EN_ATTENTE';
