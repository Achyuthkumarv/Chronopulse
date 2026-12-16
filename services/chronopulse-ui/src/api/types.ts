// TypeScript mirrors of what the three backends send. Written by hand: when a field is added on
// the backend side, add it here too. Sources:
//   libs/chronopulse-api/src/main/java/com/chronopulse/api/        WorkflowDefinitionView, StepSpec,
//       RunSummaryView, WorkflowRunView, TaskView, TriggerRunResponse, AnomalyAlert, TelemetryEvent
//   services/telemetry-stream-processor/.../api/ and .../store/        StepMetrics, MinuteBucket, LoggedEvent, Detector
//   services/ai-rca-engine/app/schemas.py                        IncidentView, RcaReport
// Java Instant values arrive as ISO-8601 strings.

export type RunStatus = 'RUNNING' | 'COMPLETED' | 'FAILED' | 'CANCELLED'

export type TaskStatus = 'BLOCKED' | 'PENDING' | 'LEASED' | 'COMPLETED' | 'DEAD_LETTER' | 'SKIPPED' | 'CANCELLED'

export type ExecutionMode = 'HTTP_CALLBACK' | 'KAFKA_COMMAND'

/** What a cron tick does while an earlier run of the workflow is still going. */
export type OverlapPolicy = 'ALLOW' | 'SKIP'

export interface StepSpec {
  stepKey: string
  dependsOn: string[]
  executionMode: ExecutionMode
  targetEndpoint: string | null
  maxRetries: number | null
  timeoutMs: number | null
}

export interface WorkflowDefinitionView {
  id: string
  workflowName: string
  version: number
  ownerService: string
  callbackBaseUrl: string | null
  /** The cron the scheduler runs. */
  cronExpression: string | null
  /** The cron the code declares in @ChronoTask. */
  declaredCron: string | null
  /** True when cronExpression was set through the API and outlives code changes. */
  cronOverridden: boolean
  timezone: string
  maxRetries: number
  active: boolean
  nextRunAt: string | null
  steps: StepSpec[]
  createdAt: string
  updatedAt: string
  overlap: OverlapPolicy
}

export interface RunSummaryView {
  id: string
  workflowName: string
  status: RunStatus
  idempotencyKey: string | null
  startedAt: string
  finishedAt: string | null
}

export interface TaskView {
  id: string
  stepKey: string
  status: TaskStatus
  dependsOn: string[]
  attemptCount: number
  maxRetries: number
  workerId: string | null
  input: unknown
  output: unknown
  lastError: string | null
  scheduledAt: string | null
  startedAt: string | null
  finishedAt: string | null
}

export interface WorkflowRunView {
  id: string
  workflowName: string
  status: RunStatus
  failureReason: string | null
  idempotencyKey: string | null
  sharedContext: Record<string, unknown> | null
  startedAt: string
  finishedAt: string | null
  tasks: TaskView[]
  /** For a booked run whose first steps are not due yet: when they will be. Else null. */
  scheduledFor: string | null
}

export interface TriggerRunResponse {
  runId: string
  workflowName: string
  status: RunStatus
  deduplicated: boolean
  /** When the first steps become due: now, or the booked time. */
  startsAt: string
}

/** Body of POST /api/v1/workflows/{name}/trigger. Give runAt or delay (ISO-8601, e.g. PT10M), not both. */
export interface TriggerRunRequest {
  input: Record<string, unknown>
  runAt?: string
  delay?: string
}

export interface UpdateScheduleRequest {
  /** Omit to leave the cron alone; "" removes the schedule. */
  cronExpression?: string
  isActive?: boolean
}

export interface TelemetryEvent {
  eventId: string
  eventType: string
  workflowName: string | null
  workflowRunId: string | null
  taskId: string | null
  stepKey: string | null
  attempt: number | null
  durationMs: number | null
  errorMessage: string | null
  stackTrace: string | null
  workerId: string | null
  status: string | null
  timestamp: string
}

export type AlertType = 'FAILURE_RATE_BREACH' | 'DEAD_LETTER'

export interface AnomalyAlert {
  alertId: string
  type: AlertType
  workflowName: string
  stepKey: string | null
  windowSeconds: number
  attempts: number
  failures: number
  failureRate: number
  sampleEvent: TelemetryEvent
  timestamp: string
}

export interface MinuteBucket {
  minute: string
  attempts: number
  failures: number
  deadLetters: number
  durationSumMs: number
  durationMaxMs: number
}

/** GET /api/v1/detector: the settings the anomaly detector runs with. */
export interface DetectorSettings {
  windowSeconds: number
  minSamples: number
  failureRateThreshold: number
  cooldownSeconds: number
}

/** One line of a run's execution log (GET /api/v1/runs/{runId}/events). */
export interface LoggedEvent {
  eventId: string
  occurredAt: string
  eventType: string
  stepKey: string | null
  taskId: string | null
  attempt: number | null
  status: string | null
  durationMs: number | null
  errorMessage: string | null
}

export interface StepMetrics {
  workflowName: string
  stepKey: string
  minutes: number
  attempts: number
  failures: number
  deadLetters: number
  failureRate: number
  avgDurationMs: number
  maxDurationMs: number
  buckets: MinuteBucket[]
}

// --- ai-rca-engine (snake_case, as FastAPI sends it) ---

export type IncidentStatus = 'OPEN' | 'RESOLVED'

export type RcaStatus = 'PENDING' | 'DONE' | 'FAILED' | 'REFUSED' | 'SKIPPED'

export interface Evidence {
  statement: string
  source: string
}

export interface RcaReport {
  summary: string
  probable_cause: string
  category: 'DEPENDENCY_DOWN' | 'BAD_INPUT' | 'TIMEOUT' | 'BUG' | 'CONFIG' | 'UNKNOWN'
  confidence: number
  evidence: Evidence[]
  remediation: string[]
}

export interface IncidentView {
  id: string
  status: IncidentStatus
  fingerprint: string
  exception_type: string | null
  workflow_name: string
  step_key: string | null
  affected_steps: string[]
  first_seen: string
  last_seen: string
  occurrences: number
  alert_types: Record<string, number>
  run_ids: string[]
  sample_error: string | null
  sample_trace: string
  rca_status: RcaStatus
  rca_runs: number
  rca_model: string | null
  rca_error: string | null
  rca_generated_at: string | null
  report: RcaReport | null
}

export interface PromptPreview {
  system: string
  user: string
}

export interface RcaHealth {
  status: string
  consumer: { enabled: boolean; running: boolean; lastMessageAt: string | null; lastError: string | null }
  rca: {
    llmEnabled: boolean
    /** Why analysis is off: "disabled" (switched off) or "no credentials" (no API key); null when on. */
    llmReason: string | null
    model: string
    effort: string
    queued: number
  }
}
