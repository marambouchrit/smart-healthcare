// Contrôle du contrat des messages asynchrones contracts/notifications/asyncapi.yaml (P6.1, D56 ; escalade P6.3, D57) :
//  1. lecture par le parser officiel AsyncAPI (@asyncapi/parser 3.6.6, spécification 3.0.0) : aucune erreur ;
//  2. contenu attendu : exchange topic durable, file durable, opérations send / receive, binding AMQP 0.3.0 ;
//  3. chaque exemple du message est conforme au schéma du payload (ajv, formats date-time) ;
//  4. des messages invalides sont rejetés (contrôle que le schéma protège vraiment le consommateur).
// Prérequis : npm install --no-save --prefix .outils bpmn-moddle@10.3.1 @mermaid-js/mermaid-cli@11.17.1 @asyncapi/parser@3.6.6
// Usage : node scripts/check-asyncapi.mjs [fichier]   (code de sortie 1 en cas d'erreur)
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const racine = join(dirname(fileURLToPath(import.meta.url)), '..');
const outils = createRequire(join(racine, '.outils', 'node_modules', 'x.js'));
const { Parser } = outils('@asyncapi/parser');
const Ajv = outils('ajv').default;
const ajoutFormats = outils('ajv-formats').default;

const fichier = process.argv[2] ?? join(racine, 'contracts', 'notifications', 'asyncapi.yaml');
const erreurs = [];
const verifier = (ok, libelle) => {
  console.log((ok ? 'OK        ' : 'ÉCHEC     ') + libelle);
  if (!ok) erreurs.push(libelle);
};

const { document, diagnostics } = await new Parser().parse(readFileSync(fichier, 'utf8'));
const graves = diagnostics.filter((d) => d.severity === 0);
graves.forEach((d) => console.log(`          ${d.message} (${d.path.join('.')})`));
verifier(document && graves.length === 0, `spécification AsyncAPI lue sans erreur (${diagnostics.length - graves.length} remarque(s))`);
if (!document) process.exit(1);

const brut = document.json();
verifier(brut.asyncapi === '3.0.0', `version AsyncAPI ${brut.asyncapi}`);

const exchange = brut.channels.priseEnChargeTerminee?.bindings?.amqp?.exchange;
verifier(exchange?.name === 'smart-healthcare.prises-en-charge' && exchange.type === 'topic' && exchange.durable === true,
  `exchange ${exchange?.name} (${exchange?.type}, durable)`);
verifier(brut.channels.priseEnChargeTerminee.address === 'prise-en-charge.{etat}', 'clé de routage prise-en-charge.{etat}');
const file = brut.channels.fileNotifications?.bindings?.amqp?.queue;
verifier(file?.name === 'notifications.prises-en-charge' && file.durable === true, `file ${file?.name} (durable)`);
const ops = document.operations().all().map((o) => `${o.id()}:${o.action()}`).sort();
verifier(JSON.stringify(ops) === JSON.stringify(['publierEscalade:send', 'publierPriseEnCharge:send',
  'recevoirEscalade:receive', 'recevoirPriseEnCharge:receive']), `opérations ${ops.join(', ')}`);
verifier(brut.operations.publierPriseEnCharge.bindings.amqp.deliveryMode === 2, 'publication persistante (deliveryMode 2)');
verifier(brut.operations.recevoirPriseEnCharge.bindings.amqp.ack === true, 'acquittement côté consommateur');

// Escalade (P6.3) : même exchange, clé alerte.escaladee, file durable dédiée
const exchangeEscalade = brut.channels.alerteEscaladee?.bindings?.amqp?.exchange;
verifier(exchangeEscalade?.name === exchange?.name && brut.channels.alerteEscaladee.address === 'alerte.escaladee',
  `escalade : clé ${brut.channels.alerteEscaladee?.address} sur l'exchange ${exchangeEscalade?.name}`);
const fileEscalades = brut.channels.fileEscalades?.bindings?.amqp?.queue;
verifier(fileEscalades?.name === 'notifications.escalades' && fileEscalades.durable === true,
  `file ${fileEscalades?.name} (durable)`);
verifier(brut.operations.publierEscalade.bindings.amqp.deliveryMode === 2
  && brut.operations.recevoirEscalade.bindings.amqp.ack === true, 'escalade : publication persistante, ack manuel');

// Schéma du payload (références déjà résolues par le parser) et exemples
const message = document.components().messages().get('PriseEnChargeTerminee');
const schema = message.payload().json();
const ajv = new Ajv({ strict: false, allErrors: true });
ajoutFormats(ajv);
const valider = ajv.compile(schema);
const exemples = message.examples().all();
for (const ex of exemples) {
  const ok = valider(ex.payload());
  verifier(ok, `exemple « ${ex.name()} » conforme` + (ok ? '' : ' : ' + ajv.errorsText(valider.errors)));
}
verifier(exemples.length === 3, `${exemples.length} exemples (TERMINE, AMBULANCE, ECHEC)`);

const base = exemples[0].payload();
const invalides = {
  'identifiant patient invalide': { ...base, patientId: 'TN-12' },
  'état inconnu': { ...base, etat: 'EN_COURS' },
  'champ obligatoire absent (ficheId)': (({ ficheId, ...reste }) => reste)(base),
  'champ non prévu': { ...base, motDePasse: 'x' },
  'date invalide': { ...base, horodatage: 'hier' },
};
for (const [nom, payload] of Object.entries(invalides)) {
  verifier(!valider(payload), `message invalide rejeté : ${nom}`);
}

// Message AlerteEscaladee : exemples conformes, messages invalides rejetés
const escalade = document.components().messages().get('AlerteEscaladee');
const validerEscalade = ajv.compile(escalade.payload().json());
const exemplesEscalade = escalade.examples().all();
for (const ex of exemplesEscalade) {
  const ok = validerEscalade(ex.payload());
  verifier(ok, `exemple d'escalade « ${ex.name()} » conforme` + (ok ? '' : ' : ' + ajv.errorsText(validerEscalade.errors)));
}
verifier(exemplesEscalade.length === 2, `${exemplesEscalade.length} exemples d'escalade`);
const baseEscalade = exemplesEscalade[0].payload();
const escaladesInvalides = {
  'médecin invalide': { ...baseEscalade, medecinId: 'DR-4' },
  "délai qui n'est pas une durée ISO 8601": { ...baseEscalade, delaiAcquittement: '5 minutes' },
  'champ obligatoire absent (workflowId)': (({ workflowId, ...reste }) => reste)(baseEscalade),
  'état de prise en charge inconnu': { ...baseEscalade, etatPriseEnCharge: 'EN_COURS' },
};
for (const [nom, payload] of Object.entries(escaladesInvalides)) {
  verifier(!validerEscalade(payload), `escalade invalide rejetée : ${nom}`);
}

console.log(erreurs.length ? `\nASYNCAPI KO (${erreurs.length})` : '\nASYNCAPI OK');
process.exit(erreurs.length ? 1 : 0);
