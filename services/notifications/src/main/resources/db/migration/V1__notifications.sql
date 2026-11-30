-- Notifications envoyées (simulées) par le service Notifications (P6.1, D56).
-- Une ligne par destinataire et par alerte : la contrainte d'unicité rend le traitement d'un message idempotent
-- (un message redistribué par RabbitMQ ne crée pas de seconde notification).

CREATE TABLE notification (
    id                  BIGINT       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    alerte_id           VARCHAR(10)  NOT NULL CHECK (alerte_id ~ '^ALR-[0-9]{6}$'),
    patient_id          VARCHAR(10)  NOT NULL CHECK (patient_id ~ '^TN-[0-9]{7}$'),
    etat_prise_en_charge VARCHAR(10) NOT NULL CHECK (etat_prise_en_charge IN ('TERMINE', 'AMBULANCE', 'ECHEC')),
    destinataire_type   VARCHAR(10)  NOT NULL CHECK (destinataire_type IN ('MEDECIN', 'FAMILLE')),
    destinataire_id     VARCHAR(7),
    destinataire_nom    VARCHAR(200) NOT NULL,
    destinataire_lien   VARCHAR(20),
    canal               VARCHAR(5)   NOT NULL CHECK (canal IN ('EMAIL', 'SMS')),
    adresse             VARCHAR(200) NOT NULL,
    contenu             TEXT         NOT NULL,
    envoyee_le          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT notification_unique_par_destinataire UNIQUE (alerte_id, destinataire_type)
);

CREATE INDEX notification_patient ON notification (patient_id, envoyee_le DESC);
