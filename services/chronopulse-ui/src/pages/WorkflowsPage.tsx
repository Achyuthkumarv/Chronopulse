import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router'
import { serverApi } from '../api/server'
import type { WorkflowDefinitionView } from '../api/types'
import { CronText } from '../components/CronText'
import { ErrorNotice, Loading } from '../components/QueryState'
import { ScheduleDialog } from '../components/ScheduleDialog'
import { StatusBadge, Tag } from '../components/StatusBadge'
import { RUN_LOOK } from '../components/status'
import { TriggerDialog } from '../components/TriggerDialog'
import { useToggleActive } from '../components/useToggleActive'
import { relativeTime, useNow } from '../format'

export function WorkflowsPage() {
  const workflows = useQuery({ queryKey: ['workflows'], queryFn: serverApi.workflows, refetchInterval: 5000 })
  const now = useNow()
  const [editing, setEditing] = useState<WorkflowDefinitionView | null>(null)
  const [triggering, setTriggering] = useState<string | null>(null)

  return (
    <main className="page">
      <div className="page-head">
        <h1>Workflows</h1>
        <span className="muted">Registered by services at startup; the newest version of each.</span>
      </div>
      <section className="card">
        {workflows.isPending && <Loading what="workflows" />}
        {workflows.error && <ErrorNotice error={workflows.error} what="the workflows" />}
        {workflows.data?.length === 0 && (
          <div className="muted">No workflows yet. Start chronopulse-demo-client and it registers four.</div>
        )}
        {workflows.data && workflows.data.length > 0 && (
          <table>
            <thead>
              <tr>
                <th>Workflow</th>
                <th>Schedule</th>
                <th>Next run</th>
                <th>State</th>
                <th>Last run</th>
                <th className="actions">
                  <span className="sr-only">Actions</span>
                </th>
              </tr>
            </thead>
            <tbody>
              {workflows.data.map((w) => (
                <tr key={w.id}>
                  <td>
                    <Link to={`/workflows/${encodeURIComponent(w.workflowName)}`}>{w.workflowName}</Link>{' '}
                    <span className="muted small">v{w.version}</span>
                    <div className="muted small">{w.ownerService}</div>
                  </td>
                  <td>
                    <CronText cron={w.cronExpression} declaredCron={w.declaredCron} overridden={w.cronOverridden} />
                  </td>
                  <td className="num">{w.active && w.cronExpression ? relativeTime(w.nextRunAt, now) : '-'}</td>
                  <td>{w.active ? <Tag tone="good">Active</Tag> : <Tag tone="warning">Paused</Tag>}</td>
                  <td>
                    <LastRun name={w.workflowName} />
                  </td>
                  <td className="actions">
                    <button className="small" onClick={() => setTriggering(w.workflowName)}>
                      Trigger
                    </button>
                    <PauseButton workflow={w} />
                    <button className="small" onClick={() => setEditing(w)}>
                      Edit schedule
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </section>
      {editing && <ScheduleDialog workflow={editing} onClose={() => setEditing(null)} />}
      {triggering && <TriggerDialog name={triggering} onClose={() => setTriggering(null)} />}
    </main>
  )
}

export function PauseButton({ workflow }: { workflow: WorkflowDefinitionView }) {
  const toggle = useToggleActive(workflow.workflowName)
  return (
    <button
      className="small"
      onClick={() => toggle.mutate(!workflow.active)}
      disabled={toggle.isPending}
      title={toggle.error?.message ?? (workflow.active ? 'Stop scheduled and manual runs' : 'Allow runs again')}
    >
      {workflow.active ? 'Pause' : 'Resume'}
    </button>
  )
}

function LastRun({ name }: { name: string }) {
  const runs = useQuery({ queryKey: ['runs', name, 1], queryFn: () => serverApi.runs(name, 1), refetchInterval: 5000 })
  const now = useNow(5000)
  const run = runs.data?.[0]
  if (runs.error) return <span className="muted small">unavailable</span>
  if (!run) return <span className="muted small">{runs.isPending ? '…' : 'never'}</span>
  return (
    <Link to={`/runs/${run.id}`} className="last-run">
      <StatusBadge look={RUN_LOOK[run.status]} /> <span className="muted small">{relativeTime(run.startedAt, now)}</span>
    </Link>
  )
}
