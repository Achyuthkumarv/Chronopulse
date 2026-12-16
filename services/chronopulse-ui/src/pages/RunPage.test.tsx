import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { LoggedEvent, TaskView, WorkflowRunView } from '../api/types'
import { mockFetch, renderAt } from '../test/render'
import { RunPage } from './RunPage'

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

const task = (stepKey: string, status: TaskView['status'], dependsOn: string[] = [], attemptCount = 0): TaskView => ({
  id: `t-${stepKey}`,
  stepKey,
  status,
  dependsOn,
  attemptCount,
  maxRetries: 2,
  workerId: null,
  input: {},
  output: null,
  lastError: null,
  scheduledAt: null,
  startedAt: null,
  finishedAt: null,
})

const run = (status: WorkflowRunView['status'], tasks: TaskView[]): WorkflowRunView => ({
  id: 'run-1',
  workflowName: 'demo-etl',
  status,
  failureReason: null,
  idempotencyKey: null,
  sharedContext: {},
  startedAt: new Date().toISOString(),
  finishedAt: status === 'RUNNING' ? null : new Date().toISOString(),
  tasks,
  scheduledFor: null,
})

const RUN_URL = '/server/api/v1/runs/run-1'
const EVENTS_URL = '/stream/api/v1/runs/run-1/events'

/** The page reads the run from the server and its timeline from the stream processor. */
const routes = (serve: (url: string, init: RequestInit) => { status?: number; body?: unknown }) =>
  mockFetch((url, init) => (url === EVENTS_URL ? { body: [] } : serve(url, init)))

const serverCalls = (fetch: ReturnType<typeof mockFetch>) => fetch.mock.calls.filter(([url]) => String(url).startsWith('/server/')).length

const node = (key: string) => screen.getByRole('button', { name: new RegExp(`^${key}`) })

describe('RunPage', () => {
  it('draws one node per task, coloured by status, and stops polling once the run finishes', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    const answers = [
      run('RUNNING', [task('extract', 'LEASED', [], 1), task('transform', 'BLOCKED', ['extract']), task('load', 'BLOCKED', ['transform'])]),
      run('RUNNING', [task('extract', 'COMPLETED', [], 1), task('transform', 'PENDING', ['extract'], 1), task('load', 'BLOCKED', ['transform'])]),
      run('COMPLETED', [task('extract', 'COMPLETED', [], 1), task('transform', 'COMPLETED', ['extract'], 2), task('load', 'COMPLETED', ['transform'], 1)]),
    ]
    let calls = 0
    const fetch = routes(() => ({ body: answers[Math.min(calls++, answers.length - 1)] }))

    renderAt(<RunPage />, '/runs/run-1', '/runs/:runId')

    await waitFor(() => expect(node('extract')).toHaveClass('status-leased'))
    expect(node('transform')).toHaveClass('status-blocked')
    expect(node('load')).toHaveClass('status-blocked')
    expect(fetch.mock.calls[0][0]).toBe(RUN_URL)

    // A PENDING task that already failed once is shown as waiting for a retry.
    await vi.advanceTimersByTimeAsync(1000)
    await waitFor(() => expect(node('transform')).toHaveClass('status-retry_waiting'))
    expect(node('extract')).toHaveClass('status-completed')

    await vi.advanceTimersByTimeAsync(1000)
    await waitFor(() => expect(node('load')).toHaveClass('status-completed'))
    expect(serverCalls(fetch)).toBe(3)

    // Final state: no more requests.
    await vi.advanceTimersByTimeAsync(5000)
    expect(serverCalls(fetch)).toBe(3)
  })

  it('marks skipped and dead-letter steps', async () => {
    routes(() => ({
      body: run('FAILED', [task('extract', 'COMPLETED', [], 1), task('fail_always', 'DEAD_LETTER', ['extract'], 3), task('load', 'SKIPPED', ['fail_always'])]),
    }))
    renderAt(<RunPage />, '/runs/run-1', '/runs/:runId')
    await waitFor(() => expect(node('fail_always')).toHaveClass('status-dead_letter'))
    expect(node('load')).toHaveClass('status-skipped')
    expect(node('fail_always')).toHaveTextContent('3/3')
  })

  it('cancels after asking once in the page, then shows every unfinished step as cancelled', async () => {
    const before = run('RUNNING', [task('extract', 'COMPLETED', [], 1), task('load', 'LEASED', ['extract'], 1)])
    const after = { ...run('CANCELLED', [task('extract', 'COMPLETED', [], 1), task('load', 'CANCELLED', ['extract'], 1)]), failureReason: 'Cancelled' }
    const fetch = routes((_url, init) => (init.method === 'POST' ? { body: after } : { body: before }))
    renderAt(<RunPage />, '/runs/run-1', '/runs/:runId')

    await userEvent.click(await screen.findByRole('button', { name: 'Cancel run' }))
    const confirm = screen.getByRole('group', { name: 'Confirm cancel' })
    expect(fetch.mock.calls.some(([, init]) => init?.method === 'POST')).toBe(false)
    await userEvent.click(within(confirm).getByRole('button', { name: 'Yes, cancel' }))

    await waitFor(() => expect(node('load')).toHaveClass('status-cancelled'))
    const post = fetch.mock.calls.find(([, init]) => init?.method === 'POST')!
    expect(post[0]).toBe('/server/api/v1/runs/run-1/cancel')
    expect(screen.queryByRole('button', { name: 'Cancel run' })).toBeNull()
    expect(screen.getAllByText('Cancelled').length).toBeGreaterThan(0)
    // A cancel is not a failure: neutral label, not red.
    const reason = screen.getByText('Reason').nextElementSibling!
    expect(reason).toHaveTextContent('Cancelled')
    expect(reason).not.toHaveClass('error-text')
    expect(screen.queryByText('Failure')).toBeNull()
  })

  it("shows the server's reason when a cancel comes too late", async () => {
    routes((_url, init) =>
      init.method === 'POST'
        ? { status: 409, body: { status: 409, detail: 'Run run-1 already finished: COMPLETED' } }
        : { body: run('RUNNING', [task('extract', 'LEASED', [], 1)]) },
    )
    renderAt(<RunPage />, '/runs/run-1', '/runs/:runId')

    await userEvent.click(await screen.findByRole('button', { name: 'Cancel run' }))
    await userEvent.click(screen.getByRole('button', { name: 'Yes, cancel' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('already finished')
  })

  it('says when a booked run will start', async () => {
    const inTenMinutes = new Date(Date.now() + 10 * 60_000).toISOString()
    routes(() => ({ body: { ...run('RUNNING', [task('extract', 'PENDING')]), startedAt: inTenMinutes, scheduledFor: inTenMinutes } }))
    renderAt(<RunPage />, '/runs/run-1', '/runs/:runId')

    expect(await screen.findByText(/nothing runs until/)).toHaveTextContent(/in 10 min/)
    expect(screen.getByText('Starts')).toBeInTheDocument()
  })

  it('lists the execution log in the Timeline card', async () => {
    const event = (eventType: string, extra: Partial<LoggedEvent> = {}): LoggedEvent => ({
      eventId: `e-${eventType}`,
      occurredAt: '2026-12-16T10:00:00.250Z',
      eventType,
      stepKey: 'extract',
      taskId: 't-extract',
      attempt: 1,
      status: null,
      durationMs: null,
      errorMessage: null,
      ...extra,
    })
    mockFetch((url) =>
      url === EVENTS_URL
        ? { body: [event('TASK_STARTED'), event('TASK_FAILED', { durationMs: 1500, errorMessage: 'Connection refused' })] }
        : { body: run('FAILED', [task('extract', 'DEAD_LETTER', [], 1)]) },
    )
    renderAt(<RunPage />, '/runs/run-1', '/runs/:runId')

    const timeline = await screen.findByRole('region', { name: 'Timeline' })
    await waitFor(() => expect(within(timeline).getAllByRole('row')).toHaveLength(3))
    expect(within(timeline).getByText('TASK_FAILED')).toBeInTheDocument()
    expect(within(timeline).getByText(/took 1.5 s · Connection refused/)).toHaveClass('error-text')
    // The full time of day, not just the milliseconds.
    expect(within(timeline).getAllByRole('row')[1]).toHaveTextContent(/\d{2}:\d{2}:\d{2}.250/)
  })

  it('shows a skipped cron tick as information, not as an error', async () => {
    const skipped: LoggedEvent = {
      eventId: 'e-skip',
      occurredAt: '2026-12-16T10:00:20.000Z',
      eventType: 'RUN_SKIPPED',
      stepKey: null,
      taskId: null,
      attempt: null,
      status: 'RUNNING',
      durationMs: null,
      errorMessage: 'Cron tick 2026-12-16T10:00:20Z skipped: this run was still going (overlap SKIP)',
    }
    mockFetch((url) => (url === EVENTS_URL ? { body: [skipped] } : { body: run('RUNNING', [task('slow', 'LEASED', [], 1)]) }))
    renderAt(<RunPage />, '/runs/run-1', '/runs/:runId')

    const reason = await screen.findByText(/skipped: this run was still going/)
    expect(reason).not.toHaveClass('error-text')
  })
})
