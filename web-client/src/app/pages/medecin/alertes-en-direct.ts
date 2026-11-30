import { Component, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { catchError, of } from 'rxjs';

import { AlerteEnDirect, AlertesDirectService } from '../../core/api/alertes-direct';
import { TableauDeBordService } from '../../core/api/tableau-de-bord';
import { AuthService } from '../../core/auth/auth.service';
import { dateHeure, heure, messageErreur } from '../../core/format';
import { NIVEAU } from './libelles';

/**
 * Panneau des alertes reçues en direct par SSE et du résultat de leur prise en charge (P4.5).
 * P6.3 (D57) : bouton « Acquitter » (mutation GraphQL acquitterAlerte) ; une alerte non acquittée dans le délai est
 * marquée « escaladée » à la réception de l'événement SSE `escalade`.
 */
@Component({
  selector: 'app-alertes-en-direct',
  imports: [RouterLink],
  template: `
    <section class="panneau direct" aria-live="polite">
      <div class="entete">
        <h2>Alertes en direct</h2>
        <span class="etat" [attr.data-etat]="direct.etat()">
          <span class="point"></span>{{ libelleEtat[direct.etat()] }}
        </span>
      </div>
      @if (direct.alertes().length === 0) {
        <p class="discret">Aucune alerte depuis l'ouverture de la page. Les nouvelles alertes URGENT et CRITIQUE s'affichent ici sans recharger.</p>
      } @else {
        <ul class="liste">
          @for (a of direct.alertes(); track a.alerte.id) {
            <li class="ligne" [attr.data-direct]="a.alerte.id" [class.nouvelle]="a.priseEnCharge === null">
              <div>
                <span class="badge" [class.critique]="a.alerte.niveau === 'CRITIQUE'" [class.urgent]="a.alerte.niveau === 'URGENT'">
                  {{ NIVEAU[a.alerte.niveau] }}
                </span>
                <a [routerLink]="['/medecin/patients', a.alerte.patientId]">{{ nom(a.alerte.patientId) }}</a>
                — {{ a.alerte.message }}
                <div class="discret">{{ a.alerte.id }} · {{ dateHeure(a.alerte.horodatage) }}</div>
              </div>
              <div class="resultat">
                {{ resultat(a) }}
                <div class="suivi">
                  @if (a.acquittee) {
                    <span class="badge ok" data-suivi>Acquittée</span>
                  } @else {
                    @if (a.escalade) {
                      <span class="badge critique" data-suivi>Escaladée → {{ a.escalade.medecin }}</span>
                    }
                    <button type="button" class="secondaire" [attr.data-acquitter]="a.alerte.id"
                            [disabled]="enCours().has(a.alerte.id)" (click)="acquitter(a)">Acquitter</button>
                  }
                </div>
                @if (erreurs().get(a.alerte.id); as e) {
                  <div class="erreur-acquittement" role="status">{{ e }}</div>
                }
              </div>
            </li>
          }
        </ul>
      }
    </section>
  `,
  styles: `
    .entete {
      display: flex;
      justify-content: space-between;
      align-items: baseline;
    }
    .etat {
      display: inline-flex;
      align-items: center;
      gap: 6px;
      color: var(--texte-secondaire);
      font-size: 0.9rem;
    }
    .point {
      width: 9px;
      height: 9px;
      border-radius: 50%;
      background: var(--texte-secondaire);
    }
    [data-etat='ouvert'] .point {
      background: var(--ok);
    }
    [data-etat='erreur'] .point {
      background: var(--danger);
    }
    .nouvelle {
      background: var(--danger-fond);
    }
    .resultat {
      align-self: center;
      font-weight: 600;
      text-align: right;
    }
    .suivi {
      display: flex;
      justify-content: flex-end;
      align-items: center;
      gap: 8px;
      margin-top: 6px;
      font-weight: normal;
    }
    .erreur-acquittement {
      color: var(--danger);
      font-weight: normal;
      font-size: 0.9rem;
    }
    li {
      padding-left: 8px;
      padding-right: 8px;
    }
  `,
})
export class AlertesEnDirect {
  protected readonly direct = inject(AlertesDirectService);
  protected readonly NIVEAU = NIVEAU;
  protected readonly dateHeure = dateHeure;
  protected readonly libelleEtat = { ferme: 'Déconnecté', connexion: 'Connexion…', ouvert: 'En direct', erreur: 'Flux interrompu' };

  private readonly noms = signal(new Map<string, string>());
  private readonly api = inject(TableauDeBordService);
  private readonly auth = inject(AuthService);
  protected readonly enCours = signal(new Set<string>());
  protected readonly erreurs = signal(new Map<string, string>());

  constructor() {
    this.api
      .patients({})
      .pipe(catchError(() => of([])))
      .subscribe((liste) => this.noms.set(new Map(liste.map((p) => [p.id, `${p.prenom} ${p.nom}`]))));
  }

  /** P6.3 : le médecin connecté prend l'alerte en compte (son identifiant est enregistré). */
  protected acquitter(a: AlerteEnDirect): void {
    const id = a.alerte.id;
    const par = this.auth.session()?.sujet;
    if (!par) return;
    this.enCours.update((s) => new Set(s).add(id));
    this.erreurs.update((m) => {
      const copie = new Map(m);
      copie.delete(id);
      return copie;
    });
    this.api.acquitter(id, par).subscribe({
      next: () => {
        this.direct.marquerAcquittee(id);
        this.terminer(id);
      },
      error: (e) => {
        const texte = e instanceof Error && !('status' in e) ? e.message : messageErreur(e);
        this.erreurs.update((m) => new Map(m).set(id, 'Acquittement impossible : ' + texte));
        this.terminer(id);
      },
    });
  }

  private terminer(id: string): void {
    this.enCours.update((s) => {
      const copie = new Set(s);
      copie.delete(id);
      return copie;
    });
  }

  protected nom(patientId: string): string {
    const nom = this.noms().get(patientId);
    return nom ? `${nom} (${patientId})` : patientId;
  }

  protected resultat(a: AlerteEnDirect): string {
    const p = a.priseEnCharge;
    if (!p) return 'Prise en charge en cours…';
    if (p.etat === 'ECHEC') return 'Échec de la prise en charge (service indisponible)';
    if (p.etat === 'AMBULANCE') {
      return `Fiche ${p.ficheId} · ambulance ${p.interventionId} (arrivée ${heure(p.arriveeEstimee!)})${p.aRegulariser ? ' · à régulariser' : ''}`;
    }
    const rdv = p.rendezVousId ? `${p.rendezVousId} à ${heure(p.debutRendezVous!)}` : '';
    return `Fiche ${p.ficheId} · rendez-vous ${rdv}${p.aRegulariser ? ' · à régulariser' : ''}`;
  }
}
