// Contrôle du contrat des messages asynchrones contracts/notifications/asyncapi.yaml (P6.1, D56) :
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
verifier(JSON.stringify(ops) === JSON.stringify(['publierPriseEnCharge:send', 'recevoirPriseEnCharge:receive']),
  `opérations ${ops.join(', ')}`);
verifier(brut.operations.publierPriseEnCharge.bindings.amqp.deliveryMode === 2, 'publication persistante (deliveryMode 2)');
verifier(brut.operations.recevoirPriseEnCharge.bindings.amqp.ack === true, 'acquittement côté consommateur');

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

console.log(erreurs.length ? `\nASYNCAPI KO (${erreurs.length})` : '\nASYNCAPI OK');
process.exit(erreurs.length ? 1 : 0);
