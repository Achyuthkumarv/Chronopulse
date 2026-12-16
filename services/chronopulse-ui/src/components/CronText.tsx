import { describeCron } from './cron'
import './CronText.css'
import { Tag } from './StatusBadge'

interface Props {
  cron: string | null
  declaredCron: string | null
  overridden: boolean
}

/** The running schedule, where it comes from, and what the code declares if that differs. */
export function CronText({ cron, declaredCron, overridden }: Props) {
  const source = overridden ? (
    <Tag tone="active" title="Set through the server's API; it outlives code changes until reset">
      API override
    </Tag>
  ) : (
    <Tag title="Declared in the code with @ChronoTask">code</Tag>
  )
  const codeDiffers = overridden && declaredCron !== cron

  return (
    <div className="cron">
      <div className="cron-line">
        {cron ? <span>{describeCron(cron) ?? 'Custom schedule'}</span> : <span className="muted">No schedule (trigger only)</span>}
        {source}
      </div>
      {cron && <code className="muted small">{cron}</code>}
      {codeDiffers && (
        <div className="muted small">
          code declares <code>{declaredCron ?? 'no schedule'}</code>
        </div>
      )}
    </div>
  )
}
