import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { Link, useParams } from 'react-router'
import { serverApi } from '../api/server'
import { CronText } from '../components/CronText'
import { DagView } from '../components/DagView'
import { ErrorNotice, Loading } from '../components/QueryState'
import { ScheduleDialog } from '../components/ScheduleDialog'
import { StatusBadge, Tag } from '../components/StatusBadge'
import { RUN_LOOK } from '../components/status'
import { TriggerDialog } from '../components/TriggerDialog'
import { formatTime, relativeTime, runOrigin, span, useNow } from '../format'
import { PauseButton } from './WorkflowsPage'

export function WorkflowPage() {
  const name = useParams().name!
  const workflow = useQuery({ queryKey: ['workflow', name], queryFn: () => serverApi.workflow(name), refetchInterval: 10_000 })
  const runs = useQuery({ queryKey: ['runs', name, 50], queryFn: () => serverApi.runs(name, 50), refetchInterval: 5000 })
  const now = useNow()
  const [editing, setEditing] = useState(false)
  const [triggering, setTriggering] = useState(false)
  const w = workflow.data

  return (
    <main className="page">
      <div className="page-head">
        <h1>{name}</h1>
        {w && <span className="muted">version {w.version}</span>}
        <span className="spacer" />
        {w && (
          <>
            <button onClick={() => setTriggering(true)}>Trigger</button>
            <PauseButton workflow={w} />
          </>
        )}
      </div>
      {workflow.isPending && <Loading what="the workflow" />}
      {workflow.error && <ErrorNotice error={workflow.error} what="the workflow" />}
      {w && (
        <>
          <section className="card">
            <h2>Steps</h2>
            <DagView
              steps={w.steps.map((s) => ({ key: s.stepKey, dependsOn: s.dependsOn }))}
              stepNote={(key) => {
                const s = w.steps.find((x) => x.stepKey === key)!
                const retries = s.maxRetries ?? w.maxRetries
                return `${s.executionMode === 'KAFKA_COMMAND' ? 'Kafka' : 'HTTP'} · ${retries} ${retries === 1 ? 'retry' : 'retries'}`
              }}
            />
          </section>
          <div className="grid-2">
            <section className="card">
              <div className="card-head">
                <h2>Schedule</h2>
                <span className="spacer" />
                <button className="small" onClick={() => setEditing(true)}>
                  Edit schedule
                </button>
              </div>
              <CronText cron={w.cronExpression} declaredCron={w.declaredCron} overridden={w.cronOverridden} />
              <dl className="facts">
                <dt>State</dt>
                <dd>{w.active ? <Tag tone="good">Active</Tag> : <Tag tone="warning">Paused</Tag>}</dd>
                <dt>Next run</dt>
                <dd className="num">
                  {w.active && w.cronExpression ? `${relativeTime(w.nextRunAt, now)} (${formatTime(w.nextRunAt)})` : '-'}
                </dd>
                <dt>Timezone</dt>
                <dd>{w.timezone}</dd>
                <dt>If still running</dt>
                <dd>
                  {w.overlap === 'SKIP'
                    ? 'skip the tick: no new run while the last one is still going'
                    : 'start another run anyway (overlap ALLOW)'}
                </dd>
              </dl>
            </section>
            <section className="card">
              <h2>Definition</h2>
              <dl className="facts">
                <dt>Owner</dt>
                <dd>{w.ownerService}</dd>
                <dt>Callback URL</dt>
                <dd className="mono">{w.callbackBaseUrl ?? '-'}</dd>
                <dt>Retries</dt>
                <dd>{w.maxRetries} per step, unless a step sets its own</dd>
                <dt>Registered</dt>
                <dd>{formatTime(w.createdAt)}</dd>
                <dt>Steps</dt>
                <dd>
                  {w.steps.map((s, i) => (
                    <span key={s.stepKey}>
                      {i > 0 && ', '}
                      <Link to={`/metrics/${encodeURIComponent(name)}/${encodeURIComponent(s.stepKey)}`}>{s.stepKey}</Link>
                    </span>
                  ))}
                </dd>
              </dl>
            </section>
          </div>
        </>
      )}
      <section className="card">
        <h2>Recent runs</h2>
        {runs.error && <ErrorNotice error={runs.error} what="the runs" />}
        {runs.data?.length === 0 && <div className="muted">No runs yet.</div>}
        {runs.data && runs.data.length > 0 && (
          <table>
            <thead>
              <tr>
                <th>Status</th>
                <th>Started by</th>
                <th>Started</th>
                <th>Duration</th>
                <th>Run</th>
              </tr>
            </thead>
            <tbody>
              {runs.data.map((r) => (
                <tr key={r.id}>
                  <td>
                    <StatusBadge look={RUN_LOOK[r.status]} />
                  </td>
                  <td className="small">{runOrigin(r.idempotencyKey)}</td>
                  <td className="num" title={r.startedAt}>
                    {formatTime(r.startedAt)} <span className="muted small">{relativeTime(r.startedAt, now)}</span>
                  </td>
                  <td className="num">{span(r.startedAt, r.finishedAt, now)}</td>
                  <td>
                    <Link to={`/runs/${r.id}`} className="mono">
                      {r.id.slice(0, 8)}
                    </Link>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </section>
      {editing && w && <ScheduleDialog workflow={w} onClose={() => setEditing(false)} />}
      {triggering && <TriggerDialog name={name} onClose={() => setTriggering(false)} />}
    </main>
  )
}
