import { describe, expect, it } from 'vitest'
import { formatDuration, span } from './format'

describe('formatDuration', () => {
  it('reads naturally at each scale', () => {
    expect(formatDuration(250)).toBe('250 ms')
    expect(formatDuration(1500)).toBe('1.5 s')
    expect(formatDuration(75_000)).toBe('1 min 15 s')
    expect(formatDuration(90 * 60_000)).toBe('1 h 30 min')
    expect(formatDuration(3 * 86_400_000)).toBe('3 days')
  })

  it('never shows 60 of a smaller unit', () => {
    expect(formatDuration(59_700)).toBe('1 min')
    expect(formatDuration(9 * 60_000 + 59_700)).toBe('10 min')
    expect(formatDuration(3_600_000 - 200)).toBe('1 h')
    expect(formatDuration(2 * 3_600_000 - 20_000)).toBe('2 h')
  })
})

describe('span', () => {
  const now = Date.parse('2026-12-16T10:00:00Z')

  it('runs up to now while unfinished', () => {
    expect(span('2026-12-16T09:59:30Z', null, now)).toBe('30 s')
    expect(span('2026-12-16T09:59:30Z', '2026-12-16T09:59:40Z', now)).toBe('10 s')
  })

  it('has no duration for a run booked for later, or cancelled before it started', () => {
    expect(span('2026-12-16T11:00:00Z', null, now)).toBe('-')
    expect(span('2026-12-16T11:00:00Z', '2026-12-16T09:58:00Z', now)).toBe('-')
  })
})
