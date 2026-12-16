import { request } from './client'
import type { AnomalyAlert, DetectorSettings, LoggedEvent, StepMetrics } from './types'

const enc = encodeURIComponent

export const streamApi = {
  alerts: (limit = 50) => request<AnomalyAlert[]>('stream', `/api/v1/alerts?limit=${limit}`),

  metrics: (workflow: string, step: string, minutes: number) =>
    request<StepMetrics>('stream', `/api/v1/metrics/${enc(workflow)}/${enc(step)}?minutes=${minutes}`),

  detector: () => request<DetectorSettings>('stream', '/api/v1/detector'),

  runEvents: (runId: string) => request<LoggedEvent[]>('stream', `/api/v1/runs/${enc(runId)}/events`),

  health: () => request<{ status: string }>('stream', '/actuator/health'),
}
