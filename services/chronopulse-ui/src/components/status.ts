import type { AlertType, IncidentStatus, RcaStatus, RunStatus, TaskStatus, TaskView } from '../api/types'

/** The colour family of a status. Each tone has an icon too, so colour never carries it alone. */
export type Tone = 'good' | 'warning' | 'serious' | 'critical' | 'active' | 'waiting' | 'neutral' | 'skipped'

export interface StatusLook {
  tone: Tone
  icon: string
  label: string
  hint: string
}

/** RETRY_WAITING is not a server status: it is a PENDING task that has already failed once. */
export type TaskDisplayStatus = TaskStatus | 'RETRY_WAITING'

export function taskDisplayStatus(task: Pick<TaskView, 'status' | 'attemptCount'>): TaskDisplayStatus {
  return task.status === 'PENDING' && task.attemptCount > 0 ? 'RETRY_WAITING' : task.status
}

export const TASK_LOOK: Record<TaskDisplayStatus, StatusLook> = {
  BLOCKED: { tone: 'neutral', icon: '◌', label: 'Blocked', hint: 'Waiting for the steps it depends on' },
  PENDING: { tone: 'waiting', icon: '○', label: 'Pending', hint: 'Ready; waiting for a worker to lease it' },
  LEASED: { tone: 'active', icon: '▶', label: 'Running', hint: 'Leased: a worker is running it now' },
  RETRY_WAITING: { tone: 'warning', icon: '↻', label: 'Retry waiting', hint: 'Failed; the next attempt is scheduled after a backoff' },
  COMPLETED: { tone: 'good', icon: '✓', label: 'Completed', hint: 'Finished successfully' },
  DEAD_LETTER: { tone: 'critical', icon: '✕', label: 'Dead letter', hint: 'Failed and used up all its retries' },
  SKIPPED: { tone: 'skipped', icon: '–', label: 'Skipped', hint: 'Never ran because a step it depends on failed' },
  CANCELLED: { tone: 'neutral', icon: '⊘', label: 'Cancelled', hint: 'Stopped because someone cancelled the run' },
}

export const RUN_LOOK: Record<RunStatus, StatusLook> = {
  RUNNING: { tone: 'active', icon: '▶', label: 'Running', hint: 'Some steps are not finished yet' },
  COMPLETED: { tone: 'good', icon: '✓', label: 'Completed', hint: 'Every step completed' },
  FAILED: { tone: 'critical', icon: '✕', label: 'Failed', hint: 'A step ended in the dead letter state' },
  CANCELLED: { tone: 'neutral', icon: '⊘', label: 'Cancelled', hint: 'Someone cancelled it; unfinished steps were stopped' },
}

export const RCA_LOOK: Record<RcaStatus, StatusLook> = {
  PENDING: { tone: 'active', icon: '…', label: 'Analysing', hint: 'Queued for, or in, analysis by Claude' },
  DONE: { tone: 'good', icon: '✓', label: 'Report ready', hint: 'Claude produced a report' },
  FAILED: { tone: 'critical', icon: '✕', label: 'Analysis failed', hint: 'The call to Claude failed' },
  REFUSED: { tone: 'serious', icon: '!', label: 'Refused', hint: 'Claude declined to analyse it' },
  SKIPPED: { tone: 'neutral', icon: '–', label: 'Skipped', hint: 'Analysis is switched off or has no API key' },
}

export const INCIDENT_LOOK: Record<IncidentStatus, StatusLook> = {
  OPEN: { tone: 'serious', icon: '!', label: 'Open', hint: 'Still happening or not yet resolved' },
  RESOLVED: { tone: 'good', icon: '✓', label: 'Resolved', hint: 'Marked as resolved' },
}

export const ALERT_LOOK: Record<AlertType, StatusLook> = {
  FAILURE_RATE_BREACH: { tone: 'serious', icon: '▲', label: 'Failure rate', hint: 'Failure rate in the window crossed the threshold' },
  DEAD_LETTER: { tone: 'critical', icon: '✕', label: 'Dead letter', hint: 'A task used up all its retries' },
}
