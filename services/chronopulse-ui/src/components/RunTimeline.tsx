import { useQuery } from '@tanstack/react-query'
import { streamApi } from '../api/stream'
import type { LoggedEvent, RunStatus } from '../api/types'
import { formatDuration } from '../format'
import { ErrorNotice, Loading } from './QueryState'

/** While the run is going the log is re-read every 2 s; events reach the stream processor a moment after they happen. */
export const TIMELINE_POLL_MS = 2000

/**
 * The execution log of one run, as telemetry-stream-processor stored it (table execution_events).
 * The server only keeps the latest state of each task; this shows every step of the way:
 * each attempt, each failure with its error, each retry, lease expiry and cancellation.
 */
export function RunTimeline({ runId, status }: { runId: string; status: RunStatus }) {
  const events = useQuery({
    // The status is part of the key, so the log is read once more when the run finishes.
    queryKey: ['run-events', runId, status],
    queryFn: () => streamApi.runEvents(runId),
    refetchInterval: status === 'RUNNING' ? TIMELINE_POLL_MS : false,
    retry: false,
  })

  return (
    <section className="card" aria-label="Timeline">
      <div className="card-head">
        <h2>Timeline</h2>
        <span className="muted small">Every event of this run, oldest first, from telemetry-stream-processor.</span>
      </div>
      {events.isPending && <Loading what="the timeline" />}
      {events.error && <ErrorNotice error={events.error} what="the timeline" />}
      {events.data?.length === 0 && <div className="muted">No events yet. They arrive a second or two after they happen.</div>}
      {events.data && events.data.length > 0 && (
        <table>
          <thead>
            <tr>
              <th>Time</th>
              <th>Event</th>
              <th>Step</th>
              <th>Attempt</th>
              <th>Detail</th>
            </tr>
          </thead>
          <tbody>
            {events.data.map((e) => (
              <tr key={e.eventId}>
                <td className="num" title={e.occurredAt}>
                  {timeOfDay(e.occurredAt)}
                </td>
                <td className="mono small">{e.eventType}</td>
                <td>{e.stepKey ?? '-'}</td>
                <td className="num">{e.attempt ?? '-'}</td>
                <td className={isFailure(e) ? 'error-text small' : 'small'}>{detail(e)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  )
}

/**
 * Milliseconds matter here: several events can share a second. Naming one field switches off the
 * defaults, so hour, minute and second are named too (else only the milliseconds would show).
 */
function timeOfDay(iso: string): string {
  return new Date(iso).toLocaleTimeString(undefined, {
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    fractionalSecondDigits: 3,
    hour12: false,
  })
}

/** Events whose message is a reason, not an error: shown in normal ink, not red. */
const NOT_FAILURES = new Set(['RUN_SKIPPED', 'TASK_SKIPPED', 'TASK_CANCELLED', 'RUN_CANCELLED'])

function isFailure(e: LoggedEvent): boolean {
  return e.errorMessage !== null && !NOT_FAILURES.has(e.eventType)
}

function detail(e: LoggedEvent): string {
  const parts: string[] = []
  if (e.durationMs !== null) parts.push(`took ${formatDuration(e.durationMs)}`)
  if (e.status) parts.push(e.status)
  if (e.errorMessage) parts.push(e.errorMessage)
  return parts.join(' · ') || '-'
}
