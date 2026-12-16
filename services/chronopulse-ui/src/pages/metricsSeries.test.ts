import { describe, expect, it } from 'vitest'
import { detectorNote, fillMinutes } from './metricsSeries'

const now = Date.parse('2026-12-15T10:05:30Z')

describe('fillMinutes', () => {
  it('has one point per minute, with zeros where nothing ran', () => {
    const points = fillMinutes(
      [{ minute: '2026-12-15T10:03:00Z', attempts: 4, failures: 3, deadLetters: 1, durationSumMs: 400, durationMaxMs: 250 }],
      5,
      now,
    )
    expect(points.map((p) => new Date(p.t).toISOString().slice(11, 16))).toEqual([
      '10:00', '10:01', '10:02', '10:03', '10:04', '10:05',
    ])
    expect(points[3]).toMatchObject({ attempts: 4, succeeded: 1, failed: 3, deadLetters: 1, failureRate: 0.75, avgMs: 100, maxMs: 250 })
    expect(points[0]).toMatchObject({ attempts: 0, failed: 0, failureRate: null, avgMs: null, maxMs: null })
  })

  it('keeps a bucket older than the range instead of dropping it', () => {
    const points = fillMinutes(
      [{ minute: '2026-12-15T09:58:00Z', attempts: 1, failures: 0, deadLetters: 0, durationSumMs: 10, durationMaxMs: 10 }],
      2,
      now,
    )
    expect(points).toHaveLength(8)
    expect(points[0].attempts).toBe(1)
  })
})

describe('detectorNote', () => {
  it('describes the settings the detector really runs with', () => {
    const note = detectorNote({ windowSeconds: 120, minSamples: 10, failureRateThreshold: 0.3, cooldownSeconds: 90 })
    expect(note).toContain('30% or more')
    expect(note).toContain('120-second sliding window')
    expect(note).toContain('at least 10 attempts')
    expect(note).toContain('quiet for 90 s')
  })
})
