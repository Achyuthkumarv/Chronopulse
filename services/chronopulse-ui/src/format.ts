import { useEffect, useState } from 'react'

/** The current time, refreshed every `intervalMs`, so relative times tick on screen. */
export function useNow(intervalMs = 1000): number {
  const [now, setNow] = useState(() => Date.now())
  useEffect(() => {
    const id = setInterval(() => setNow(Date.now()), intervalMs)
    return () => clearInterval(id)
  }, [intervalMs])
  return now
}

export function formatDuration(ms: number): string {
  if (!Number.isFinite(ms)) return '-'
  const abs = Math.abs(ms)
  if (abs < 1000) return `${Math.round(ms)} ms`
  if (abs < 59_500) return `${(ms / 1000).toFixed(abs < 10_000 ? 1 : 0)} s`
  // Round first, then split, so 9 min 59.6 s reads "10 min", never "9 min 60 s".
  if (abs < 3_600_000 - 500) {
    const total = Math.round(abs / 1000)
    const m = Math.floor(total / 60)
    const s = total % 60
    return `${ms < 0 ? '-' : ''}${m} min${s ? ` ${s} s` : ''}`
  }
  if (abs >= 2 * 86_400_000) return `${ms < 0 ? '-' : ''}${Math.round(abs / 86_400_000)} days`
  const total = Math.round(abs / 60_000)
  const h = Math.floor(total / 60)
  const m = total % 60
  return `${ms < 0 ? '-' : ''}${h} h${m ? ` ${m} min` : ''}`
}

/** "in 12 s", "3 min ago". */
export function relativeTime(iso: string | null | undefined, now: number): string {
  if (!iso) return '-'
  const diff = new Date(iso).getTime() - now
  if (Math.abs(diff) < 1000) return 'now'
  return diff > 0 ? `in ${formatDuration(diff)}` : `${formatDuration(-diff)} ago`
}

export function formatTime(iso: string | null | undefined): string {
  if (!iso) return '-'
  const d = new Date(iso)
  const sameDay = d.toDateString() === new Date().toDateString()
  return sameDay
    ? d.toLocaleTimeString(undefined, { hour12: false })
    : d.toLocaleString(undefined, { hour12: false, month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit' })
}

/**
 * Elapsed time between two instants; an unfinished span runs up to `now`. A run booked for later
 * has its start in the future, and one cancelled before it started ends before its start: neither
 * has a duration yet, so both show "-".
 */
export function span(start: string | null, end: string | null, now: number): string {
  if (!start) return '-'
  const ms = (end ? new Date(end).getTime() : now) - new Date(start).getTime()
  return ms < 0 ? '-' : formatDuration(ms)
}

export function percent(rate: number): string {
  return `${(rate * 100).toFixed(rate > 0 && rate < 0.1 ? 1 : 0)}%`
}

/** How a run was started, read from its idempotency key (cron runs get "cron:<workflowName>:<fireTime>"). */
export function runOrigin(idempotencyKey: string | null): string {
  if (!idempotencyKey) return 'manual'
  if (idempotencyKey.startsWith('cron:')) return 'cron'
  return `key ${idempotencyKey}`
}
