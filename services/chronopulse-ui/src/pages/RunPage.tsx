import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link, useParams, useSearchParams } from 'react-router'
import { serverApi } from '../api/server'
import type { TaskView, WorkflowRunView } from '../api/types'
import { DagView } from '../components/DagView'
import { JsonBlock } from '../components/JsonBlock'
import { RunTimeline } from '../components/RunTimeline'
import { ErrorNotice, Loading } from '../components/QueryState'
import { StatusBadge } from '../components/StatusBadge'
import { RUN_LOOK, TASK_LOOK, taskDisplayStatus } from '../components/status'
import { formatDuration, formatTime, relativeTime, runOrigin, span, useNow } from '../format'

/** While a run is unfinished it is fetched every second; once it has finished, polling stops. */
export const RUN_POLL_MS = 1000
/** A booked run that has not started yet changes rarely: every 5 s is enough. */
export const BOOKED_POLL_MS = 5000

export function RunPage() {
  const runId = useParams().runId!
  const [params] = useSearchParams()
  const run = useQuery({
    queryKey: ['run', runId],
    queryFn: () => serverApi.run(runId),
    refetchInterval: (query) => {
      const r = query.state.data
      if (r?.status !== 'RUNNING') return false
      return r.scheduledFor ? BOOKED_POLL_MS : RUN_POLL_MS
    },
  })
  const now = useNow(250)
  const [picked, setPicked] = useState<string | null>(null)
  const r = run.data

  return (
    <main className="page">
      <div className="page-head">
        <h1>Run</h1>
        <span className="mono muted">{runId}</span>
      </div>
      {params.get('deduplicated') && (
        <div className="notice info">That Idempotency-Key was used before, so the server returned this earlier run instead of starting a new one.</div>
      )}
      {run.isPending && <Loading what="the run" />}
      {run.error && <ErrorNotice error={run.error} what="the run" />}
      {r && <RunDetails run={r} now={now} selected={picked ?? defaultStep(r.tasks)} onSelect={setPicked} />}
    </main>
  )
}

/** The step worth looking at first: the one failing or running, else the first. */
function defaultStep(tasks: TaskView[]): string | null {
  const order = ['DEAD_LETTER', 'RETRY_WAITING', 'LEASED', 'PENDING']
  for (const status of order) {
    const t = tasks.find((x) => taskDisplayStatus(x) === status)
    if (t) return t.stepKey
  }
  return tasks[0]?.stepKey ?? null
}

function RunDetails({ run, now, selected, onSelect }: { run: WorkflowRunView; now: number; selected: string | null; onSelect: (k: string) => void }) {
  const tasks = new Map(run.tasks.map((t) => [t.stepKey, t]))
  const task = selected ? tasks.get(selected) : undefined

  return (
    <>
      <section className="card">
        <div className="card-head">
          <h2>
            <Link to={`/workflows/${encodeURIComponent(run.workflowName)}`}>{run.workflowName}</Link>
          </h2>
          <StatusBadge look={RUN_LOOK[run.status]} />
          {run.status === 'RUNNING' && (
            <span className="muted small">refreshing every {run.scheduledFor ? '5 seconds' : 'second'}</span>
          )}
          <span className="spacer" />
          {run.status === 'RUNNING' && <CancelRun runId={run.id} />}
        </div>
        {run.scheduledFor && (
          <div className="notice info num">
            Booked: nothing runs until {formatTime(run.scheduledFor)} ({relativeTime(run.scheduledFor, now)}). Then the first steps start.
          </div>
        )}
        <dl className="facts">
          <dt>Started by</dt>
          <dd>{runOrigin(run.idempotencyKey)}</dd>
          <dt>{run.scheduledFor ? 'Starts' : 'Started'}</dt>
          <dd className="num">{formatTime(run.startedAt)}</dd>
          <dt>Finished</dt>
          <dd className="num">{formatTime(run.finishedAt)}</dd>
          <dt>Duration</dt>
          <dd className="num">{span(run.startedAt, run.finishedAt, now)}</dd>
          {run.failureReason && (
            <>
              {/* A cancel is a person's choice, not an error: plain text, softer label. */}
              <dt>{run.status === 'CANCELLED' ? 'Reason' : 'Failure'}</dt>
              <dd className={run.status === 'CANCELLED' ? undefined : 'error-text'}>{run.failureReason}</dd>
            </>
          )}
        </dl>
      </section>
      <section className="card">
        <div className="card-head">
          <h2>Steps</h2>
          <span className="muted small">Click a step for its details.</span>
        </div>
        <DagView
          steps={run.tasks.map((t) => ({ key: t.stepKey, dependsOn: t.dependsOn }))}
          tasks={tasks}
          selected={selected}
          onSelect={onSelect}
        />
        <Legend />
      </section>
      <div className="grid-2">
        {task && <StepPanel task={task} workflow={run.workflowName} now={now} />}
        <section className="card">
          <h2>Shared context</h2>
          <div className="muted small">What each step added for the steps after it.</div>
          <JsonBlock value={run.sharedContext} />
        </section>
      </div>
      <RunTimeline runId={run.id} status={run.status} />
    </>
  )
}

/**
 * Cancel asks once, in the page (no browser confirm() pop-up). Steps already done stay done; every
 * other step becomes CANCELLED, and a worker still busy with one is refused when it reports back.
 */
function CancelRun({ runId }: { runId: string }) {
  const queryClient = useQueryClient()
  const [asking, setAsking] = useState(false)
  const cancel = useMutation({
    mutationFn: () => serverApi.cancel(runId),
    onSuccess: (run) => {
      queryClient.setQueryData(['run', runId], run)
      setAsking(false)
    },
  })

  if (!asking) {
    return (
      <button className="small danger" onClick={() => setAsking(true)}>
        Cancel run
      </button>
    )
  }
  return (
    <div className="cancel-confirm" role="group" aria-label="Confirm cancel">
      <span className="small">Stop every unfinished step? This cannot be undone.</span>
      <button className="small" onClick={() => setAsking(false)} disabled={cancel.isPending}>
        Keep running
      </button>
      <button className="small danger" onClick={() => cancel.mutate()} disabled={cancel.isPending}>
        Yes, cancel
      </button>
      {cancel.error && (
        <span className="small error-text" role="alert">
          {cancel.error.message}
        </span>
      )}
    </div>
  )
}

function Legend() {
  return (
    <div className="dag-legend small muted">
      {Object.entries(TASK_LOOK).map(([status, look]) => (
        <StatusBadge key={status} look={look} />
      ))}
    </div>
  )
}

function StepPanel({ task, workflow, now }: { task: TaskView; workflow: string; now: number }) {
  const status = taskDisplayStatus(task)
  const nextAttemptIn = status === 'RETRY_WAITING' && task.scheduledAt ? new Date(task.scheduledAt).getTime() - now : null

  return (
    <section className="card" aria-label={`Step ${task.stepKey}`}>
      <div className="card-head">
        <h2>{task.stepKey}</h2>
        <StatusBadge look={TASK_LOOK[status]} />
        <span className="spacer" />
        <Link className="small" to={`/metrics/${encodeURIComponent(workflow)}/${encodeURIComponent(task.stepKey)}`}>
          Metrics for this step
        </Link>
      </div>
      {nextAttemptIn !== null && (
        <div className="notice warn num">
          {nextAttemptIn > 0 ? `Next attempt in ${formatDuration(nextAttemptIn)}` : 'Next attempt is due; waiting for a worker'}
          <span className="muted"> (exponential backoff after attempt {task.attemptCount})</span>
        </div>
      )}
      <dl className="facts">
        <dt>Attempts</dt>
        <dd className="num">
          {task.attemptCount} of {task.maxRetries + 1} allowed
        </dd>
        <dt>Worker</dt>
        <dd className="mono">{task.workerId ?? '-'}</dd>
        <dt>Scheduled</dt>
        <dd className="num">{formatTime(task.scheduledAt)}</dd>
        <dt>Started</dt>
        <dd className="num">{formatTime(task.startedAt)}</dd>
        <dt>Finished</dt>
        <dd className="num">{formatTime(task.finishedAt)}</dd>
        <dt>Depends on</dt>
        <dd>{task.dependsOn.length ? task.dependsOn.join(', ') : 'nothing (a root step)'}</dd>
      </dl>
      {task.lastError && (
        <div>
          <h3>{task.status === 'CANCELLED' ? 'Why it stopped' : 'Last error'}</h3>
          <pre className={task.status === 'CANCELLED' ? undefined : 'error-text'}>{task.lastError}</pre>
        </div>
      )}
      <JsonBlock label="Input" value={task.input} open={false} />
      <JsonBlock label="Output" value={task.output} />
    </section>
  )
}
