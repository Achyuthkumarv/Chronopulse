import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link, useParams } from 'react-router'
import { rcaApi } from '../api/rca'
import type { IncidentView, RcaReport } from '../api/types'
import { JsonBlock } from '../components/JsonBlock'
import { ErrorNotice, Loading } from '../components/QueryState'
import { StatusBadge, Tag } from '../components/StatusBadge'
import { INCIDENT_LOOK, RCA_LOOK } from '../components/status'
import { formatTime, percent, relativeTime, useNow } from '../format'
import './IncidentPage.css'

export function IncidentPage() {
  const id = useParams().id!
  const queryClient = useQueryClient()
  const incident = useQuery({
    queryKey: ['incident', id],
    queryFn: () => rcaApi.incident(id),
    // Poll faster while an analysis is queued or running.
    refetchInterval: (q) => (q.state.data?.rca_status === 'PENDING' ? 2000 : 10_000),
  })
  const update = (i: IncidentView) => {
    queryClient.setQueryData(['incident', id], i)
    void queryClient.invalidateQueries({ queryKey: ['incidents'] })
  }
  const rerun = useMutation({ mutationFn: () => rcaApi.rerun(id), onSuccess: update })
  const resolve = useMutation({ mutationFn: () => rcaApi.resolve(id), onSuccess: update })
  const now = useNow(5000)
  const i = incident.data

  return (
    <main className="page">
      <div className="page-head">
        <h1>{i?.exception_type ?? 'Incident'}</h1>
        {i && <StatusBadge look={INCIDENT_LOOK[i.status]} />}
        <span className="spacer" />
        {i && (
          <>
            <button onClick={() => rerun.mutate()} disabled={rerun.isPending || i.rca_status === 'PENDING'}>
              Re-run analysis
            </button>
            <button onClick={() => resolve.mutate()} disabled={resolve.isPending || i.status === 'RESOLVED'}>
              Resolve
            </button>
          </>
        )}
      </div>
      {(rerun.error ?? resolve.error) && <ErrorNotice error={rerun.error ?? resolve.error} />}
      {incident.isPending && <Loading what="the incident" />}
      {incident.error && <ErrorNotice error={incident.error} what="the incident" />}
      {i && (
        <>
          <div className="grid-2">
            <section className="card">
              <h2>What happened</h2>
              <dl className="facts">
                <dt>Where</dt>
                <dd>
                  <Link to={`/workflows/${encodeURIComponent(i.workflow_name)}`}>{i.workflow_name}</Link>
                  {i.step_key && (
                    <>
                      {' / '}
                      <Link to={`/metrics/${encodeURIComponent(i.workflow_name)}/${encodeURIComponent(i.step_key)}`}>{i.step_key}</Link>
                    </>
                  )}
                </dd>
                {i.affected_steps.length > 1 && (
                  <>
                    <dt>Also in</dt>
                    <dd>{i.affected_steps.join(', ')}</dd>
                  </>
                )}
                <dt>Occurrences</dt>
                <dd className="num">{i.occurrences}</dd>
                <dt>First seen</dt>
                <dd className="num">{formatTime(i.first_seen)}</dd>
                <dt>Last seen</dt>
                <dd className="num">
                  {formatTime(i.last_seen)} <span className="muted small">{relativeTime(i.last_seen, now)}</span>
                </dd>
                <dt>Alerts</dt>
                <dd>
                  {Object.entries(i.alert_types)
                    .map(([t, n]) => `${t} ×${n}`)
                    .join(', ')}
                </dd>
                <dt>Fingerprint</dt>
                <dd className="mono small">{i.fingerprint}</dd>
              </dl>
              {i.sample_error && <pre className="error-text">{i.sample_error}</pre>}
              <JsonBlock label="Stack trace" value={i.sample_trace} open={false} />
              <div>
                <h3>Runs it happened in</h3>
                <div className="run-links">
                  {i.run_ids.map((r) => (
                    <Link key={r} to={`/runs/${r}`} className="mono small">
                      {r.slice(0, 8)}
                    </Link>
                  ))}
                </div>
              </div>
            </section>
            <section className="card">
              <div className="card-head">
                <h2>Root-cause analysis</h2>
                <StatusBadge look={RCA_LOOK[i.rca_status]} />
                {i.rca_model && <span className="muted small">{i.rca_model}</span>}
                {i.rca_generated_at && <span className="muted small">{formatTime(i.rca_generated_at)}</span>}
              </div>
              <AnalysisBody incident={i} />
            </section>
          </div>
          <PromptPreview id={i.id} />
        </>
      )}
    </main>
  )
}

function AnalysisBody({ incident: i }: { incident: IncidentView }) {
  if (i.report) return <Report report={i.report} />
  switch (i.rca_status) {
    case 'PENDING':
      return <div className="muted">Claude is analysing this incident. The report appears here when it is ready.</div>
    case 'SKIPPED':
      return (
        <div className="notice info">
          <strong>No analysis was made.</strong> {sentence(i.rca_error ?? 'Claude is switched off for this service')} Everything
          else still works: the incident was grouped and recorded. Use “Show prompt” below to see exactly what Claude
          would be sent.
        </div>
      )
    default:
      return (
        <div className="notice error">
          <strong>{RCA_LOOK[i.rca_status].label}.</strong> {i.rca_error ?? ''}
        </div>
      )
  }
}

/** Ends a message from the backend with a full stop, so the next sentence reads correctly. */
const sentence = (text: string) => (/[.!?]$/.test(text.trim()) ? text.trim() : `${text.trim()}.`)

function Report({ report }: { report: RcaReport }) {
  return (
    <div className="report">
      <p className="report-summary">{report.summary}</p>
      <div>
        <h3>Probable cause</h3>
        <p>{report.probable_cause}</p>
      </div>
      <div className="report-meta">
        <Tag>{report.category.replace('_', ' ').toLowerCase()}</Tag>
        <div className="confidence" title="How strongly the data supports the probable cause">
          <span className="muted small">Confidence</span>
          <span className="confidence-track" role="meter" aria-valuemin={0} aria-valuemax={1} aria-valuenow={report.confidence}>
            <span className="confidence-fill" style={{ width: percent(report.confidence) }} />
          </span>
          <span className="num small">{percent(report.confidence)}</span>
        </div>
      </div>
      <div>
        <h3>Evidence</h3>
        <ul className="evidence">
          {report.evidence.map((e, n) => (
            <li key={n}>
              {e.statement} <code className="muted">{e.source}</code>
            </li>
          ))}
        </ul>
      </div>
      <div>
        <h3>What to do</h3>
        <ol>
          {report.remediation.map((step, n) => (
            <li key={n}>{step}</li>
          ))}
        </ol>
      </div>
    </div>
  )
}

function PromptPreview({ id }: { id: string }) {
  const [open, setOpen] = useState(false)
  const prompt = useQuery({ queryKey: ['prompt', id], queryFn: () => rcaApi.prompt(id), enabled: open })
  return (
    <section className="card">
      <div className="card-head">
        <h2>Prompt</h2>
        <span className="muted small">The exact text the next analysis sends to Claude.</span>
        <span className="spacer" />
        <button className="small" onClick={() => setOpen(!open)} aria-expanded={open}>
          {open ? 'Hide prompt' : 'Show prompt'}
        </button>
      </div>
      {open && prompt.isPending && <Loading what="the prompt" />}
      {open && prompt.error && <ErrorNotice error={prompt.error} />}
      {open && prompt.data && (
        <>
          <JsonBlock label="System prompt" value={prompt.data.system} open={false} />
          <JsonBlock label="User message" value={prompt.data.user} />
        </>
      )}
    </section>
  )
}
