import { request } from './client'
import type { IncidentStatus, IncidentView, PromptPreview, RcaHealth } from './types'

const enc = encodeURIComponent

export const rcaApi = {
  incidents: (status: IncidentStatus, limit = 50) =>
    request<IncidentView[]>('rca', `/incidents?status=${status}&limit=${limit}`),

  incident: (id: string) => request<IncidentView>('rca', `/incidents/${enc(id)}`),

  prompt: (id: string) => request<PromptPreview>('rca', `/incidents/${enc(id)}/prompt`),

  rerun: (id: string) => request<IncidentView>('rca', `/incidents/${enc(id)}/rca`, { method: 'POST' }),

  resolve: (id: string) => request<IncidentView>('rca', `/incidents/${enc(id)}/resolve`, { method: 'POST' }),

  health: () => request<RcaHealth>('rca', '/healthz'),
}
