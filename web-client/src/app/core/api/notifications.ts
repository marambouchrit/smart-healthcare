import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

/*
 * Notifications envoyées par le service Notifications (P6.1, D56), lues via la gateway
 * (contrat : contracts/notifications/notifications-openapi.yaml). Les types reprennent le schéma du contrat.
 */

export interface Destinataire {
  type: 'MEDECIN' | 'FAMILLE';
  identifiant: string | null;
  nom: string;
  lien: 'CONJOINT' | 'ENFANT' | 'PARENT' | 'FRERE_SOEUR' | 'AUTRE' | null;
}

export interface Notification {
  id: string;
  alerteId: string;
  patientId: string;
  /** ESCALADE : alerte non acquittée, urgentiste de garde prévenu (P6.3, D57). */
  motif: 'PRISE_EN_CHARGE' | 'ESCALADE';
  etatPriseEnCharge: 'TERMINE' | 'AMBULANCE' | 'ECHEC';
  destinataire: Destinataire;
  canal: 'EMAIL' | 'SMS';
  adresse: string;
  contenu: string;
  envoyeeLe: string;
}

@Injectable({ providedIn: 'root' })
export class NotificationsService {
  private readonly http = inject(HttpClient);

  /** Notifications d'un patient, les plus récentes d'abord. */
  duPatient(patientId: string, limite = 20): Observable<Notification[]> {
    const params = new HttpParams().set('patientId', patientId).set('limite', limite);
    return this.http.get<Notification[]>('/notifications', { params });
  }
}
