import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { describeCron } from './cron'
import { CronText } from './CronText'

describe('CronText', () => {
  it("describes Spring's 6-field cron with seconds in words", () => {
    expect(describeCron('*/30 * * * * *')).toBe('Every 30 seconds')
    render(<CronText cron="*/30 * * * * *" declaredCron="*/30 * * * * *" overridden={false} />)
    expect(screen.getByText('Every 30 seconds')).toBeInTheDocument()
    expect(screen.getByText('code')).toBeInTheDocument()
  })

  it('shows both crons when an API override differs from the code', () => {
    render(<CronText cron="0 */5 * * * *" declaredCron="0 0 6 * * *" overridden />)
    expect(screen.getByText('API override')).toBeInTheDocument()
    expect(screen.getByText('0 */5 * * * *')).toBeInTheDocument()
    expect(screen.getByText('0 0 6 * * *')).toBeInTheDocument()
  })

  it('says when a workflow has no schedule', () => {
    render(<CronText cron={null} declaredCron={null} overridden={false} />)
    expect(screen.getByText('No schedule (trigger only)')).toBeInTheDocument()
  })
})
