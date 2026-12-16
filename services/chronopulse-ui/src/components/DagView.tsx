import type { TaskView } from '../api/types'
import { layoutDag, type DagInput } from './dagLayout'
import { TASK_LOOK, taskDisplayStatus } from './status'
import './DagView.css'

const NODE_W = 172
const NODE_H = 58
const COL_GAP = 64
const ROW_GAP = 18
const PAD = 4

interface Props {
  steps: DagInput[]
  /** Tasks of a run, by step key. Without them the graph is drawn uncoloured (a definition). */
  tasks?: Map<string, TaskView>
  /** Text under a step's name in the uncoloured graph. */
  stepNote?: (key: string) => string
  selected?: string | null
  onSelect?: (key: string) => void
}

/** A workflow as a left-to-right graph: arrows run from a dependency to the step that needs it. */
export function DagView({ steps, tasks, stepNote, selected, onSelect }: Props) {
  const layout = layoutDag(steps)
  const x = (column: number) => PAD + column * (NODE_W + COL_GAP)
  const y = (row: number) => PAD + row * (NODE_H + ROW_GAP)
  const at = new Map(layout.nodes.map((n) => [n.key, n]))
  const width = Math.max(0, layout.columns * (NODE_W + COL_GAP) - COL_GAP) + PAD * 2
  const height = Math.max(0, layout.rows * (NODE_H + ROW_GAP) - ROW_GAP) + PAD * 2

  return (
    <div className="dag-scroll">
      <div className="dag" style={{ width, height }}>
        <svg width={width} height={height} aria-hidden="true">
          <defs>
            <marker id="dag-arrow" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto">
              <path d="M0,0 L10,5 L0,10 z" className="dag-arrowhead" />
            </marker>
          </defs>
          {layout.edges.map(({ from, to }) => {
            const a = at.get(from)!
            const b = at.get(to)!
            const x1 = x(a.column) + NODE_W
            const y1 = y(a.row) + NODE_H / 2
            const x2 = x(b.column) - 2
            const y2 = y(b.row) + NODE_H / 2
            const bend = (x2 - x1) / 2
            const done = tasks?.get(from)?.status === 'COMPLETED'
            return (
              <path
                key={`${from}->${to}`}
                d={`M${x1},${y1} C${x1 + bend},${y1} ${x2 - bend},${y2} ${x2},${y2}`}
                className={`dag-edge${done ? ' done' : ''}`}
                markerEnd="url(#dag-arrow)"
              />
            )
          })}
        </svg>
        {layout.nodes.map((n) => {
          const task = tasks?.get(n.key)
          const status = task ? taskDisplayStatus(task) : null
          const look = status ? TASK_LOOK[status] : null
          const className = [
            'dag-node',
            look ? `tone-${look.tone} status-${status!.toLowerCase()}` : 'plain',
            selected === n.key ? 'selected' : '',
          ].join(' ')
          return (
            <button
              key={n.key}
              type="button"
              className={className}
              style={{ left: x(n.column), top: y(n.row), width: NODE_W, height: NODE_H }}
              onClick={() => onSelect?.(n.key)}
              title={look?.hint}
              aria-pressed={onSelect ? selected === n.key : undefined}
            >
              <span className="dag-key">{n.key}</span>
              {task && look ? (
                <span className="dag-meta">
                  <span aria-hidden="true">{look.icon}</span> {look.label}
                  <span className="dag-attempts num" title="attempts made / attempts allowed">
                    {task.attemptCount}/{task.maxRetries + 1}
                  </span>
                </span>
              ) : (
                <span className="dag-meta muted">{stepNote?.(n.key)}</span>
              )}
            </button>
          )
        })}
      </div>
    </div>
  )
}
