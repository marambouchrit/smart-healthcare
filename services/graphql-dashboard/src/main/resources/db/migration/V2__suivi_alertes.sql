-- Suivi des alertes par l'équipe médicale (P6.3, D57 ; contrat : type Alerte, mutations acquitterAlerte et
-- escaladerAlerte de contracts/graphql/dashboard.graphqls).
-- A_ACQUITTER à l'enregistrement → ACQUITTEE (médecin, client web) ou ESCALADEE (orchestrateur, délai dépassé) ;
-- une alerte escaladée peut encore être acquittée (la trace de l'escalade est conservée).

ALTER TABLE alerte
    ADD COLUMN statut         VARCHAR(12) NOT NULL DEFAULT 'A_ACQUITTER'
        CHECK (statut IN ('A_ACQUITTER', 'ESCALADEE', 'ACQUITTEE')),
    ADD COLUMN acquittee_le   TIMESTAMPTZ,
    ADD COLUMN acquittee_par  VARCHAR(50),
    ADD COLUMN escaladee_le   TIMESTAMPTZ,
    ADD COLUMN escaladee_vers VARCHAR(7)  REFERENCES medecin (id),
    ADD CONSTRAINT alerte_acquittee_complete
        CHECK (statut <> 'ACQUITTEE' OR (acquittee_le IS NOT NULL AND acquittee_par IS NOT NULL)),
    ADD CONSTRAINT alerte_escalade_complete CHECK (escaladee_le IS NULL OR escaladee_vers IS NOT NULL);
