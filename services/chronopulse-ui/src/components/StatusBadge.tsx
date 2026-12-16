import type { ReactNode } from 'react'
import type { StatusLook } from './status'
import './StatusBadge.css'

export function StatusBadge({ look, title }: { look: StatusLook; title?: string }) {
  return (
    <span className={`badge tone-${look.tone}`} title={title ?? look.hint}>
      <span className="badge-icon" aria-hidden="true">
        {look.icon}
      </span>
      {look.label}
    </span>
  )
}

/** A small neutral label, e.g. "API override". */
export function Tag({ children, tone = 'neutral', title }: { children: ReactNode; tone?: string; title?: string }) {
  return (
    <span className={`tag tone-${tone}`} title={title}>
      {children}
    </span>
  )
}
