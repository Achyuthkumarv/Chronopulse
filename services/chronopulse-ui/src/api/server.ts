import { request } from './client'
import type {
  RunSummaryView,
  TriggerRunRequest,
  TriggerRunResponse,
  UpdateScheduleRequest,
  WorkflowDefinitionView,
  WorkflowRunView,
} from './types'

const enc = encodeURIComponent

export const serverApi = {
  workflows: () => request<WorkflowDefinitionView[]>('server', '/api/v1/workflows'),

  workflow: (name: string) => request<WorkflowDefinitionView>('server', `/api/v1/workflows/${enc(name)}`),

  runs: (name: string, limit = 50) =>
    request<RunSummaryView[]>('server', `/api/v1/workflows/${enc(name)}/runs?limit=${limit}`),

  run: (runId: string) => request<WorkflowRunView>('server', `/api/v1/runs/${enc(runId)}`),

  trigger: (name: string, body: TriggerRunRequest, idempotencyKey?: string) =>
    request<TriggerRunResponse>('server', `/api/v1/workflows/${enc(name)}/trigger`, {
      method: 'POST',
      body,
      headers: idempotencyKey ? { 'Idempotency-Key': idempotencyKey } : {},
    }),

  /** Stops a RUNNING run: unfinished steps become CANCELLED. 409 if it already finished. */
  cancel: (runId: string) => request<WorkflowRunView>('server', `/api/v1/runs/${enc(runId)}/cancel`, { method: 'POST' }),

  updateSchedule: (name: string, change: UpdateScheduleRequest) =>
    request<WorkflowDefinitionView>('server', `/api/v1/workflows/${enc(name)}/schedule`, {
      method: 'PATCH',
      body: change,
    }),

  clearOverride: (name: string) =>
    request<WorkflowDefinitionView>('server', `/api/v1/workflows/${enc(name)}/schedule/override`, {
      method: 'DELETE',
    }),

  health: () => request<{ status: string }>('server', '/actuator/health'),
}
