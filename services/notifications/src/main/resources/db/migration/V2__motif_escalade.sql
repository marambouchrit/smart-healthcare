-- Escalade des alertes non acquittées (P6.3, D57) : un second motif de notification. L'urgentiste de garde reçoit un
-- e-mail et un SMS pour la même alerte : l'unicité porte désormais sur l'alerte, le motif, le type de destinataire et
-- le canal (même nom de contrainte : le traitement idempotent ne change pas).

ALTER TABLE notification
    ADD COLUMN motif VARCHAR(15) NOT NULL DEFAULT 'PRISE_EN_CHARGE' CHECK (motif IN ('PRISE_EN_CHARGE', 'ESCALADE'));

ALTER TABLE notification DROP CONSTRAINT notification_unique_par_destinataire;
ALTER TABLE notification
    ADD CONSTRAINT notification_unique_par_destinataire UNIQUE (alerte_id, motif, destinataire_type, canal);
