import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { WorkflowDefinitionView } from '../api/types'
import { mockFetch, renderAt } from '../test/render'
import { ScheduleDialog } from './ScheduleDialog'

afterEach(() => vi.unstubAllGlobals())

const workflow = (overrides: Partial<WorkflowDefinitionView> = {}): WorkflowDefinitionView => ({
  id: 'def-1',
  workflowName: 'demo-etl',
  version: 2,
  ownerService: 'chronopulse-demo-client',
  callbackBaseUrl: 'http://localhost:8081',
  cronExpression: '0 0 6 * * *',
  declaredCron: '0 0 6 * * *',
  cronOverridden: false,
  timezone: 'UTC',
  maxRetries: 2,
  active: true,
  nextRunAt: null,
  steps: [],
  createdAt: '2026-12-15T00:00:00Z',
  updatedAt: '2026-12-15T00:00:00Z',
  overlap: 'ALLOW',
  ...overrides,
})

describe('ScheduleDialog', () => {
  it("shows the server's 422 message under the field", async () => {
    const hint = "cron '0 6 * * *' has 5 fields; Spring cron needs 6 (second minute hour day month weekday). Did you mean '0 0 6 * * *'?"
    const fetch = mockFetch(() => ({ status: 422, body: { status: 422, detail: hint } }))
    const onClose = vi.fn()
    renderAt(<ScheduleDialog workflow={workflow()} onClose={onClose} />)

    const field = screen.getByLabelText(/^Cron/)
    await userEvent.clear(field)
    await userEvent.type(field, '0 6 * * *')
    await userEvent.click(screen.getByRole('button', { name: 'Save' }))

    expect(await screen.findByRole('alert')).toHaveTextContent(hint)
    expect(field).toHaveAttribute('aria-invalid', 'true')
    expect(onClose).not.toHaveBeenCalled()
    const [url, init] = fetch.mock.calls[0]
    expect(url).toBe('/server/api/v1/workflows/demo-etl/schedule')
    expect(init).toMatchObject({ method: 'PATCH', body: JSON.stringify({ cronExpression: '0 6 * * *' }) })
  })

  it("offers the code's cron only when the schedule is overridden", async () => {
    renderAt(<ScheduleDialog workflow={workflow()} onClose={() => {}} />)
    expect(screen.queryByRole('button', { name: /Use the code's cron/ })).not.toBeInTheDocument()
  })

  it("resets an override with DELETE .../schedule/override", async () => {
    const fetch = mockFetch(() => ({ body: workflow() }))
    const onClose = vi.fn()
    renderAt(<ScheduleDialog workflow={workflow({ cronExpression: '*/30 * * * * *', cronOverridden: true })} onClose={onClose} />)

    await userEvent.click(screen.getByRole('button', { name: "Use the code's cron (0 0 6 * * *)" }))

    await waitFor(() => expect(onClose).toHaveBeenCalled())
    expect(fetch.mock.calls[0][0]).toBe('/server/api/v1/workflows/demo-etl/schedule/override')
    expect(fetch.mock.calls[0][1]).toMatchObject({ method: 'DELETE' })
  })

  it('previews the cron in words as you type', async () => {
    renderAt(<ScheduleDialog workflow={workflow()} onClose={() => {}} />)
    const field = screen.getByLabelText(/^Cron/)
    await userEvent.clear(field)
    await userEvent.type(field, '*/30 * * * * *')
    expect(screen.getByText(/Every 30 seconds/)).toBeInTheDocument()
  })
})
