import { useMutation } from '@tanstack/react-query'
import { useState } from 'react'
import { useNavigate } from 'react-router'
import { serverApi } from '../api/server'
import type { TriggerRunRequest } from '../api/types'
import { Modal } from './Modal'

/**
 * Starts a run with optional JSON input, an optional Idempotency-Key and an optional start time,
 * then opens the run. With a start time the run is booked: it exists at once, its first steps wait.
 */
export function TriggerDialog({ name, onClose }: { name: string; onClose: () => void }) {
  const navigate = useNavigate()
  const [input, setInput] = useState('{}')
  const [key, setKey] = useState('')
  /** A datetime-local value such as "2026-12-18T15:00", in the browser's time zone; "" means now. */
  const [runAt, setRunAt] = useState('')
  const [parseError, setParseError] = useState<string | null>(null)

  const trigger = useMutation({
    mutationFn: (body: TriggerRunRequest) => serverApi.trigger(name, body, key.trim() || undefined),
    onSuccess: (r) => navigate(`/runs/${r.runId}${r.deduplicated ? '?deduplicated=1' : ''}`),
  })

  const submit = () => {
    let parsed: unknown
    try {
      parsed = JSON.parse(input || '{}')
    } catch (e) {
      setParseError(`Not valid JSON: ${(e as Error).message}`)
      return
    }
    if (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed)) {
      setParseError('The input must be a JSON object, like {"day": "2026-12-15"}')
      return
    }
    const body: TriggerRunRequest = { input: parsed as Record<string, unknown> }
    if (runAt) {
      const at = new Date(runAt)
      if (Number.isNaN(at.getTime())) {
        setParseError('Not a valid start time')
        return
      }
      body.runAt = at.toISOString()
    }
    setParseError(null)
    trigger.mutate(body)
  }

  return (
    <Modal title={`Trigger ${name}`} onClose={onClose}>
      <div className="field">
        <label htmlFor="trigger-input">Input (JSON object, given to every step)</label>
        <textarea id="trigger-input" value={input} onChange={(e) => setInput(e.target.value)} spellCheck={false} />
      </div>
      <div className="field">
        <label htmlFor="trigger-key">Idempotency-Key (optional)</label>
        <input id="trigger-key" value={key} onChange={(e) => setKey(e.target.value)} placeholder="e.g. invoice-2026-12-15" />
        <div className="small muted">Triggering twice with the same key returns the first run instead of starting another.</div>
      </div>
      <div className="field">
        <label htmlFor="trigger-run-at">Start at (optional, your local time)</label>
        <input id="trigger-run-at" type="datetime-local" value={runAt} onChange={(e) => setRunAt(e.target.value)} />
        <div className="small muted">Empty starts it now. A time in the past also starts it now; at most 366 days ahead.</div>
      </div>
      {(parseError ?? trigger.error) && (
        <div className="small error-text" role="alert">
          {parseError ?? trigger.error?.message}
        </div>
      )}
      <div className="dialog-actions">
        <button type="button" onClick={onClose}>
          Cancel
        </button>
        <button type="button" className="primary" onClick={submit} disabled={trigger.isPending}>
          {runAt ? 'Book run' : 'Trigger'}
        </button>
      </div>
    </Modal>
  )
}
