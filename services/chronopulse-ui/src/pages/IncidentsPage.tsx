import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router'
import { rcaApi } from '../api/rca'
import { streamApi } from '../api/stream'
import type { IncidentStatus } from '../api/types'
import { ErrorNotice, Loading } from '../components/QueryState'
import { StatusBadge } from '../components/StatusBadge'
import { ALERT_LOOK, RCA_LOOK } from '../components/status'
import { formatDuration, percent, relativeTime, useNow } from '../format'

export function IncidentsPage() {
  return (
    <main className="page">
      <div className="page-head">
        <h1>Alerts &amp; incidents</h1>
        <span className="muted">
          The stream processor raises alerts; the RCA engine groups alerts with the same error into one incident.
        </span>
      </div>
      <div className="grid-2">
        <AlertsPanel />
        <IncidentsPanel />
      </div>
    </main>
  )
}

const metricsLink = (workflow: string, step: string | null) =>
  step ? `/metrics/${encodeURIComponent(workflow)}/${encodeURIComponent(step)}` : `/workflows/${encodeURIComponent(workflow)}`

function AlertsPanel() {
  const alerts = useQuery({ queryKey: ['alerts'], queryFn: () => streamApi.alerts(50), refetchInterval: 5000 })
  const now = useNow(5000)
  return (
    <section className="card">
      <div className="card-head">
        <h2>Alerts</h2>
        <span className="muted small">telemetry-stream-processor, newest first</span>
      </div>
      {alerts.isPending && <Loading what="alerts" />}
      {alerts.error && <ErrorNotice error={alerts.error} what="alerts" />}
      {alerts.data?.length === 0 && <div className="muted">No alerts. Trigger demo-failing a few times to cause some.</div>}
      {alerts.data && alerts.data.length > 0 && (
        <table>
          <thead>
            <tr>
              <th>Type</th>
              <th>Step</th>
              <th>Failures</th>
              <th>When</th>
            </tr>
          </thead>
          <tbody>
            {alerts.data.map((a) => (
              <tr key={a.alertId}>
                <td>
                  <StatusBadge look={ALERT_LOOK[a.type]} />
                </td>
                <td>
                  <Link to={metricsLink(a.workflowName, a.stepKey)}>
                    {a.workflowName}
                    {a.stepKey && ` / ${a.stepKey}`}
                  </Link>
                </td>
                <td className="num" title={`Within ${formatDuration(a.windowSeconds * 1000)}`}>
                  {a.failures} of {a.attempts} <span className="muted small">({percent(a.failureRate)})</span>
                </td>
                <td className="num muted small">{relativeTime(a.timestamp, now)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  )
}

function IncidentsPanel() {
  const [status, setStatus] = useState<IncidentStatus>('OPEN')
  const incidents = useQuery({
    queryKey: ['incidents', status],
    queryFn: () => rcaApi.incidents(status, 50),
    refetchInterval: 5000,
  })
  const now = useNow(5000)
  return (
    <section className="card">
      <div className="card-head">
        <h2>Incidents</h2>
        <span className="muted small">ai-rca-engine</span>
        <span className="spacer" />
        <div className="segmented" role="group" aria-label="Incident status">
          {(['OPEN', 'RESOLVED'] as const).map((s) => (
            <button key={s} className="small" aria-pressed={status === s} onClick={() => setStatus(s)}>
              {s === 'OPEN' ? 'Open' : 'Resolved'}
            </button>
          ))}
        </div>
      </div>
      {incidents.isPending && <Loading what="incidents" />}
      {incidents.error && <ErrorNotice error={incidents.error} what="incidents" />}
      {incidents.data?.length === 0 && <div className="muted">No {status.toLowerCase()} incidents.</div>}
      {incidents.data && incidents.data.length > 0 && (
        <table>
          <thead>
            <tr>
              <th>Error</th>
              <th>Seen</th>
              <th>Analysis</th>
            </tr>
          </thead>
          <tbody>
            {incidents.data.map((i) => (
              <tr key={i.id}>
                <td>
                  <Link to={`/incidents/${i.id}`}>{i.exception_type ?? 'Unknown error'}</Link>
                  <div className="muted small">
                    {i.workflow_name}
                    {i.step_key && ` / ${i.step_key}`}
                  </div>
                </td>
                <td className="num small">
                  {i.occurrences}× <span className="muted">last {relativeTime(i.last_seen, now)}</span>
                </td>
                <td>
                  <StatusBadge look={RCA_LOOK[i.rca_status]} title={i.rca_error ?? undefined} />
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  )
}
