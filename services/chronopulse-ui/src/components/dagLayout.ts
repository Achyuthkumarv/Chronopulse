// Places each step of a workflow in a grid. A step's column is the length of the longest chain
// of dependencies leading to it, found with Kahn's algorithm: take every step with no unplaced
// dependencies, place it, repeat. The server validates workflows the same way
// (docs/services/05, section 5.6). Within a column, steps are sorted by key.

export interface DagInput {
  key: string
  dependsOn: string[]
}

export interface DagNode {
  key: string
  column: number
  row: number
}

export interface DagEdge {
  from: string
  to: string
}

export interface DagLayout {
  nodes: DagNode[]
  edges: DagEdge[]
  columns: number
  rows: number
}

export function layoutDag(steps: DagInput[]): DagLayout {
  const keys = new Set(steps.map((s) => s.key))
  // Dependencies on unknown steps are ignored; the server never stores them.
  const deps = new Map(steps.map((s) => [s.key, s.dependsOn.filter((d) => keys.has(d))]))
  const dependents = new Map<string, string[]>(steps.map((s) => [s.key, []]))
  for (const [key, ds] of deps) for (const d of ds) dependents.get(d)!.push(key)

  const remaining = new Map([...deps].map(([key, ds]) => [key, ds.length]))
  const column = new Map<string, number>()
  let ready = [...remaining].filter(([, n]) => n === 0).map(([key]) => key)
  for (const key of ready) column.set(key, 0)

  while (ready.length > 0) {
    const next: string[] = []
    for (const key of ready) {
      for (const child of dependents.get(key)!) {
        // The child goes one column after its deepest dependency.
        column.set(child, Math.max(column.get(child) ?? 0, column.get(key)! + 1))
        const left = remaining.get(child)! - 1
        remaining.set(child, left)
        if (left === 0) next.push(child)
      }
    }
    ready = next
  }

  // A cycle never reaches the UI (the server rejects it), but don't lose the steps if one does.
  const placedColumns = [...column.values()]
  const overflow = placedColumns.length === 0 ? 0 : Math.max(...placedColumns) + 1
  for (const s of steps) if ((remaining.get(s.key) ?? 0) > 0) column.set(s.key, overflow)

  const byColumn = new Map<number, string[]>()
  for (const [key, c] of column) byColumn.set(c, [...(byColumn.get(c) ?? []), key])

  const nodes: DagNode[] = []
  for (const [c, ks] of byColumn) {
    ks.sort().forEach((key, row) => nodes.push({ key, column: c, row }))
  }
  nodes.sort((a, b) => a.column - b.column || a.row - b.row)

  const edges = steps.flatMap((s) => deps.get(s.key)!.map((d) => ({ from: d, to: s.key })))
  return {
    nodes,
    edges,
    columns: byColumn.size === 0 ? 0 : Math.max(...byColumn.keys()) + 1,
    rows: Math.max(0, ...[...byColumn.values()].map((ks) => ks.length)),
  }
}
