import { describe, expect, it } from 'vitest'
import { layoutDag } from './dagLayout'

const place = (steps: [string, string[]][]) =>
  Object.fromEntries(
    layoutDag(steps.map(([key, dependsOn]) => ({ key, dependsOn }))).nodes.map((n) => [n.key, [n.column, n.row]]),
  )

describe('layoutDag', () => {
  it('puts a chain in one row, one column per step', () => {
    expect(place([['load', ['transform']], ['extract', []], ['transform', ['extract']]])).toEqual({
      extract: [0, 0],
      transform: [1, 0],
      load: [2, 0],
    })
  })

  it('spreads a diamond over three columns, the middle sorted by key', () => {
    const layout = layoutDag([
      { key: 'a', dependsOn: [] },
      { key: 'c', dependsOn: ['a'] },
      { key: 'b', dependsOn: ['a'] },
      { key: 'd', dependsOn: ['b', 'c'] },
    ])
    expect(layout.nodes.map((n) => [n.key, n.column, n.row])).toEqual([
      ['a', 0, 0],
      ['b', 1, 0],
      ['c', 1, 1],
      ['d', 2, 0],
    ])
    expect(layout.columns).toBe(3)
    expect(layout.rows).toBe(2)
    expect(layout.edges).toHaveLength(4)
  })

  it('puts two independent roots in the first column', () => {
    expect(place([['left', []], ['right', []], ['join', ['left', 'right']]])).toEqual({
      left: [0, 0],
      right: [0, 1],
      join: [1, 0],
    })
  })

  it('places a step after its deepest dependency', () => {
    // report needs both a shallow step (root) and a deep one (root -> mid -> deep).
    expect(place([['root', []], ['mid', ['root']], ['deep', ['mid']], ['report', ['root', 'deep']]])).toMatchObject({
      report: [3, 0],
    })
  })

  it('ignores dependencies on steps that do not exist', () => {
    const layout = layoutDag([{ key: 'only', dependsOn: ['ghost'] }])
    expect(layout.nodes).toEqual([{ key: 'only', column: 0, row: 0 }])
    expect(layout.edges).toEqual([])
  })

  it('handles an empty workflow', () => {
    expect(layoutDag([])).toEqual({ nodes: [], edges: [], columns: 0, rows: 0 })
  })
})
