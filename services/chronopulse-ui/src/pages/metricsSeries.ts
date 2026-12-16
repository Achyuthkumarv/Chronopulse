import type { DetectorSettings, MinuteBucket } from '../api/types'
import { percent } from '../format'

export interface MinutePoint {
  /** Start of the minute, epoch ms. */
  t: number
  label: string
  attempts: number
  succeeded: number
  failed: number
  deadLetters: number
  /** null when nothing ran that minute: a gap, not a zero. */
  failureRate: number | null
  avgMs: number | null
  maxMs: number | null
}

const MINUTE = 60_000

/**
 * One point per minute from `minutes` ago up to the current minute. The stream processor only
 * stores minutes in which something happened, so the missing ones are filled with zero attempts.
 */
export function fillMinutes(buckets: MinuteBucket[], minutes: number, now: number): MinutePoint[] {
  const byMinute = new Map(buckets.map((b) => [Math.floor(new Date(b.minute).getTime() / MINUTE) * MINUTE, b]))
  const last = Math.floor(now / MINUTE) * MINUTE
  const first = Math.min(last - minutes * MINUTE, ...byMinute.keys())
  const points: MinutePoint[] = []
  for (let t = first; t <= last; t += MINUTE) {
    const b = byMinute.get(t)
    const attempts = b?.attempts ?? 0
    const failed = b?.failures ?? 0
    points.push({
      t,
      label: new Date(t).toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit', hour12: false }),
      attempts,
      succeeded: attempts - failed,
      failed,
      deadLetters: b?.deadLetters ?? 0,
      failureRate: attempts > 0 ? failed / attempts : null,
      avgMs: attempts > 0 ? b!.durationSumMs / attempts : null,
      maxMs: attempts > 0 ? b!.durationMaxMs : null,
    })
  }
  return points
}

/** The note under the failure-rate chart, built from the detector's real settings. */
export function detectorNote(d: DetectorSettings | undefined): string {
  if (!d) return 'Loading the detector settings from telemetry-stream-processor...'
  return (
    `The detector raises an alert when a step fails ${percent(d.failureRateThreshold)} or more of its attempts ` +
    `in a ${d.windowSeconds}-second sliding window (at least ${d.minSamples} attempts), ` +
    `then stays quiet for ${d.cooldownSeconds} s. Minutes above the line are the ones that alert.`
  )
}
