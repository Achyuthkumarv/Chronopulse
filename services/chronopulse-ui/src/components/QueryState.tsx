import { ApiError } from '../api/client'

/** The message for a failed query, with a hint when the backend is simply not running. */
export function ErrorNotice({ error, what }: { error: unknown; what?: string }) {
  const message = error instanceof Error ? error.message : String(error)
  const unreachable = error instanceof ApiError && error.unreachable
  return (
    <div className={`notice ${unreachable ? 'warn' : 'error'}`} role="alert">
      {what && <strong>Could not load {what}. </strong>}
      {message}
      {unreachable && <span className="muted"> Is it running? docs/services/09 lists the start commands.</span>}
      {error instanceof ApiError && error.problems.length > 0 && (
        <ul>
          {error.problems.map((p) => (
            <li key={p}>{p}</li>
          ))}
        </ul>
      )}
    </div>
  )
}

export function Loading({ what }: { what: string }) {
  return <div className="muted">Loading {what}…</div>
}
