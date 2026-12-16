import { useState } from 'react'

/** Pretty-printed JSON, collapsible. Strings are shown as they are. */
export function JsonBlock({ value, label, open = true }: { value: unknown; label?: string; open?: boolean }) {
  const [expanded, setExpanded] = useState(open)
  const empty =
    value === null ||
    value === undefined ||
    (typeof value === 'object' && Object.keys(value as object).length === 0)
  const text = typeof value === 'string' ? value : JSON.stringify(value, null, 2)

  return (
    <div className="json-block">
      {label && (
        <button type="button" className="small" onClick={() => setExpanded(!expanded)} aria-expanded={expanded}>
          {expanded ? '▾' : '▸'} {label}
        </button>
      )}
      {(expanded || !label) && (empty ? <div className="muted small">(empty)</div> : <pre>{text}</pre>)}
    </div>
  )
}
