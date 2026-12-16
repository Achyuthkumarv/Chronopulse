import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { mockFetch, renderAt } from '../test/render'
import { TriggerDialog } from './TriggerDialog'

afterEach(() => vi.unstubAllGlobals())

const response = { runId: 'run-9', workflowName: 'demo-etl', status: 'RUNNING', deduplicated: false, startsAt: '2026-12-18T09:30:00Z' }

const sentBody = (fetch: ReturnType<typeof mockFetch>) => JSON.parse(String(fetch.mock.calls[0][1]?.body))

describe('TriggerDialog', () => {
  it('starts now when no start time is given', async () => {
    const fetch = mockFetch(() => ({ status: 202, body: response }))
    renderAt(<TriggerDialog name="demo-etl" onClose={vi.fn()} />)

    await userEvent.click(screen.getByRole('button', { name: 'Trigger' }))

    await waitFor(() => expect(screen.getByText('elsewhere')).toBeInTheDocument())
    expect(fetch.mock.calls[0][0]).toBe('/server/api/v1/workflows/demo-etl/trigger')
    expect(sentBody(fetch)).toEqual({ input: {} })
  })

  it('books a run for a local time, sent as an instant', async () => {
    const fetch = mockFetch(() => ({ status: 202, body: response }))
    renderAt(<TriggerDialog name="demo-etl" onClose={vi.fn()} />)

    await userEvent.type(screen.getByLabelText(/^Start at/), '2026-12-18T15:00')
    await userEvent.click(screen.getByRole('button', { name: 'Book run' }))

    await waitFor(() => expect(fetch).toHaveBeenCalled())
    expect(sentBody(fetch)).toEqual({ input: {}, runAt: new Date('2026-12-18T15:00').toISOString() })
  })
})
