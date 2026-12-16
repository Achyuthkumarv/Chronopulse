import { useQuery } from '@tanstack/react-query'
import { useEffect, useMemo, useState, type ReactElement, type ReactNode } from 'react'
import { useNavigate, useParams, useSearchParams } from 'react-router'
import {
  Bar,
  CartesianGrid,
  ComposedChart,
  Line,
  ReferenceLine,
  Rectangle,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
  type BarShapeProps,
  type TooltipContentProps,
} from 'recharts'
import { serverApi } from '../api/server'
import { streamApi } from '../api/stream'
import { ErrorNotice, Loading } from '../components/QueryState'
import { formatDuration, percent, useNow } from '../format'
import { detectorNote, fillMinutes, type MinutePoint } from './metricsSeries'
import './MetricsPage.css'

const RANGES = [15, 60, 180] as const

// Chart colours by role. Succeeded/failed are states, so they take the status colours; the two
// duration lines are categorical slots 1 and 2. Text never takes these colours.
const C = {
  succeeded: 'var(--good)',
  failed: 'var(--critical)',
  avg: 'var(--series-1)',
  max: 'var(--series-2)',
  rate: 'var(--series-1)',
}

const AXIS = { stroke: 'var(--axis)', tick: { fill: 'var(--ink-2)', fontSize: 12 }, tickLine: false } as const
/** Same y-axis width and band x-scale in all three charts, so one minute sits at the same x in each. */
const Y_WIDTH = 64

export function MetricsPage() {
  const { workflow, step } = useParams()
  const navigate = useNavigate()
  const [params, setParams] = useSearchParams()
  const minutes = Number(params.get('minutes')) || 60
  const workflows = useQuery({ queryKey: ['workflows'], queryFn: serverApi.workflows })

  // With no step in the URL, open the first step of the first workflow.
  useEffect(() => {
    const first = workflows.data?.find((w) => w.steps.length > 0)
    if (!workflow && first) navigate(`/metrics/${encodeURIComponent(first.workflowName)}/${encodeURIComponent(first.steps[0].stepKey)}`, { replace: true })
  }, [workflow, workflows.data, navigate])

  const steps = workflows.data?.find((w) => w.workflowName === workflow)?.steps ?? []
  const go = (w: string, s: string) => navigate(`/metrics/${encodeURIComponent(w)}/${encodeURIComponent(s)}?minutes=${minutes}`)

  return (
    <main className="page">
      <div className="page-head">
        <h1>Step metrics</h1>
        <span className="muted">Per-minute counts from telemetry-stream-processor.</span>
      </div>
      <div className="filters" role="group" aria-label="Filters">
        <label>
          Workflow{' '}
          <select
            value={workflow ?? ''}
            onChange={(e) => {
              const w = workflows.data?.find((x) => x.workflowName === e.target.value)
              if (w) go(w.workflowName, w.steps[0]?.stepKey ?? '')
            }}
          >
            {!workflow && <option value="">…</option>}
            {workflows.data?.map((w) => (
              <option key={w.workflowName}>{w.workflowName}</option>
            ))}
          </select>
        </label>
        <label>
          Step{' '}
          <select value={step ?? ''} onChange={(e) => go(workflow!, e.target.value)}>
            {steps.length === 0 && step && <option>{step}</option>}
            {steps.map((s) => (
              <option key={s.stepKey}>{s.stepKey}</option>
            ))}
          </select>
        </label>
        <div className="segmented" role="group" aria-label="Time range">
          {RANGES.map((m) => (
            <button key={m} aria-pressed={minutes === m} onClick={() => setParams({ minutes: String(m) })}>
              {m < 60 ? `${m} min` : `${m / 60} h`}
            </button>
          ))}
        </div>
      </div>
      {workflows.error && !workflow && <ErrorNotice error={workflows.error} what="the workflow list" />}
      {workflow && step && <StepMetricsView workflow={workflow} step={step} minutes={minutes} />}
    </main>
  )
}

function StepMetricsView({ workflow, step, minutes }: { workflow: string; step: string; minutes: number }) {
  const metrics = useQuery({
    queryKey: ['metrics', workflow, step, minutes],
    queryFn: () => streamApi.metrics(workflow, step, minutes),
    refetchInterval: 10_000,
  })
  // The threshold line comes from the running detector (GET /api/v1/detector), not a copy of its config.
  const detector = useQuery({ queryKey: ['detector'], queryFn: streamApi.detector, staleTime: 60_000 })
  const threshold = detector.data?.failureRateThreshold
  const now = useNow(10_000)
  const [showTable, setShowTable] = useState(false)
  const points = useMemo(() => (metrics.data ? fillMinutes(metrics.data.buckets, minutes, now) : []), [metrics.data, minutes, now])
  const m = metrics.data

  if (metrics.isPending) return <Loading what="metrics" />
  if (metrics.error) return <ErrorNotice error={metrics.error} what="metrics" />
  if (!m) return null

  return (
    <>
      <div className="tiles">
        <Tile label="Attempts" value={m.attempts.toLocaleString()} />
        <Tile label="Failures" value={m.failures.toLocaleString()} />
        <Tile label="Dead letters" value={m.deadLetters.toLocaleString()} />
        <Tile label="Failure rate" value={m.attempts ? percent(m.failureRate) : '-'} />
        <Tile label="Average duration" value={m.attempts ? formatDuration(m.avgDurationMs) : '-'} />
        <Tile label="Longest duration" value={m.attempts ? formatDuration(m.maxDurationMs) : '-'} />
      </div>
      {m.attempts === 0 && (
        <div className="notice info">
          No attempts of {workflow} / {step} in the last {minutes} minutes. Trigger the workflow and the charts fill in within a few seconds.
        </div>
      )}

      <ChartCard title="Attempts per minute" legend={[['Succeeded', C.succeeded], ['Failed', C.failed]]}>
        <ComposedChart data={points} syncId="step-metrics" margin={{ top: 8, right: 16, bottom: 0, left: 0 }} barCategoryGap={1}>
          <CartesianGrid vertical={false} stroke="var(--grid)" />
          <XAxis dataKey="label" {...AXIS} minTickGap={24} />
          <YAxis {...AXIS} allowDecimals={false} width={Y_WIDTH} />
          <Tooltip content={(p) => <PointTooltip {...p} kind="attempts" />} cursor={{ fill: 'var(--grid)', opacity: 0.6 }} />
          <Bar dataKey="succeeded" stackId="a" fill={C.succeeded} maxBarSize={24} isAnimationActive={false} shape={(p: BarShapeProps) => <StackSegment {...p} top={p.payload.failed === 0} />} />
          <Bar dataKey="failed" stackId="a" fill={C.failed} maxBarSize={24} isAnimationActive={false} shape={(p: BarShapeProps) => <StackSegment {...p} top />} />
        </ComposedChart>
      </ChartCard>

      <ChartCard
        title="Failure rate per minute"
        note={detectorNote(detector.data)}
      >
        <ComposedChart data={points} syncId="step-metrics" margin={{ top: 8, right: 16, bottom: 0, left: 0 }}>
          <CartesianGrid vertical={false} stroke="var(--grid)" />
          <XAxis dataKey="label" {...AXIS} minTickGap={24} scale="band" />
          <YAxis {...AXIS} domain={[0, 1]} ticks={[0, 0.25, 0.5, 0.75, 1]} tickFormatter={(v: number) => percent(v)} width={Y_WIDTH} />
          <Tooltip content={(p) => <PointTooltip {...p} kind="rate" />} cursor={{ stroke: 'var(--axis)' }} />
          {threshold !== undefined && (
            <ReferenceLine
              y={threshold}
              stroke="var(--ink-2)"
              strokeWidth={1.5}
              strokeDasharray="6 4"
              label={{ value: `alert threshold ${percent(threshold)}`, position: 'insideTopRight', fill: 'var(--ink-2)', fontSize: 12 }}
            />
          )}
          <Line dataKey="failureRate" stroke={C.rate} strokeWidth={2} dot={{ r: 4, fill: C.rate, stroke: 'var(--surface)', strokeWidth: 2 }} activeDot={{ r: 5, stroke: 'var(--surface)', strokeWidth: 2 }} connectNulls={false} isAnimationActive={false} />
        </ComposedChart>
      </ChartCard>

      <ChartCard title="Duration per minute" legend={[['Average', C.avg], ['Longest', C.max]]}>
        <ComposedChart data={points} syncId="step-metrics" margin={{ top: 8, right: 16, bottom: 0, left: 0 }}>
          <CartesianGrid vertical={false} stroke="var(--grid)" />
          <XAxis dataKey="label" {...AXIS} minTickGap={24} scale="band" />
          <YAxis {...AXIS} tickFormatter={(v: number) => formatDuration(v)} width={Y_WIDTH} />
          <Tooltip content={(p) => <PointTooltip {...p} kind="duration" />} cursor={{ stroke: 'var(--axis)' }} />
          <Line dataKey="avgMs" stroke={C.avg} strokeWidth={2} dot={{ r: 4, fill: C.avg, stroke: 'var(--surface)', strokeWidth: 2 }} isAnimationActive={false} />
          <Line dataKey="maxMs" stroke={C.max} strokeWidth={2} dot={{ r: 4, fill: C.max, stroke: 'var(--surface)', strokeWidth: 2 }} isAnimationActive={false} />
        </ComposedChart>
      </ChartCard>

      <section className="card">
        <div className="card-head">
          <h2>Per-minute numbers</h2>
          <span className="spacer" />
          <button className="small" onClick={() => setShowTable(!showTable)} aria-expanded={showTable}>
            {showTable ? 'Hide table' : 'Show as table'}
          </button>
        </div>
        {showTable && <MinuteTable points={points} />}
      </section>
    </>
  )
}

function Tile({ label, value }: { label: string; value: string }) {
  return (
    <div className="tile">
      <div className="tile-label">{label}</div>
      <div className="tile-value">{value}</div>
    </div>
  )
}

function ChartCard({ title, legend, note, children }: { title: string; legend?: [string, string][]; note?: string; children: ReactNode }) {
  return (
    <section className="card">
      <div className="card-head">
        <h2>{title}</h2>
        <span className="spacer" />
        {legend && (
          <div className="legend">
            {legend.map(([name, color]) => (
              <span key={name} className="legend-item">
                <span className="legend-swatch" style={{ background: color }} />
                {name}
              </span>
            ))}
          </div>
        )}
      </div>
      {note && <div className="muted small">{note}</div>}
      <div className="chart">
        <ResponsiveContainer width="100%" height={220}>
          {children as ReactElement}
        </ResponsiveContainer>
      </div>
    </section>
  )
}

/** A stacked segment: rounded only at the top of the stack, square at the baseline. */
function StackSegment(props: BarShapeProps & { top: boolean }) {
  const { top, ...rest } = props
  if (!rest.height) return null
  return <Rectangle {...rest} radius={top ? [4, 4, 0, 0] : 0} stroke="var(--surface)" strokeWidth={2} />
}

type Kind = 'attempts' | 'rate' | 'duration'

function PointTooltip({ active, payload, kind }: TooltipContentProps & { kind: Kind }) {
  if (!active || !payload?.length) return null
  const p = payload[0].payload as MinutePoint
  const rows: [string, string, string | null][] =
    kind === 'attempts'
      ? [
          ['Succeeded', String(p.succeeded), C.succeeded],
          ['Failed', String(p.failed), C.failed],
          ['Dead letters', String(p.deadLetters), null],
        ]
      : kind === 'rate'
        ? [
            ['Failure rate', p.failureRate === null ? 'no attempts' : percent(p.failureRate), C.rate],
            ['Failed / attempts', `${p.failed} / ${p.attempts}`, null],
          ]
        : [
            ['Average', p.avgMs === null ? '-' : formatDuration(p.avgMs), C.avg],
            ['Longest', p.maxMs === null ? '-' : formatDuration(p.maxMs), C.max],
          ]
  return (
    <div className="chart-tooltip">
      <div className="chart-tooltip-title">{p.label}</div>
      {rows.map(([name, value, color]) => (
        <div key={name} className="chart-tooltip-row">
          <span className="legend-swatch" style={{ background: color ?? 'transparent' }} />
          <span>{name}</span>
          <span className="num">{value}</span>
        </div>
      ))}
    </div>
  )
}

function MinuteTable({ points }: { points: MinutePoint[] }) {
  const active = points.filter((p) => p.attempts > 0).reverse()
  if (active.length === 0) return <div className="muted">No attempts in this range.</div>
  return (
    <table className="num">
      <thead>
        <tr>
          <th>Minute</th>
          <th>Attempts</th>
          <th>Failed</th>
          <th>Dead letters</th>
          <th>Failure rate</th>
          <th>Average</th>
          <th>Longest</th>
        </tr>
      </thead>
      <tbody>
        {active.map((p) => (
          <tr key={p.t}>
            <td>{p.label}</td>
            <td>{p.attempts}</td>
            <td>{p.failed}</td>
            <td>{p.deadLetters}</td>
            <td>{p.failureRate === null ? '-' : percent(p.failureRate)}</td>
            <td>{p.avgMs === null ? '-' : formatDuration(p.avgMs)}</td>
            <td>{p.maxMs === null ? '-' : formatDuration(p.maxMs)}</td>
          </tr>
        ))}
      </tbody>
    </table>
  )
}
