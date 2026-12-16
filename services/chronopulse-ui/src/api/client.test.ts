import { afterEach, describe, expect, it, vi } from 'vitest'
import { mockFetch } from '../test/render'
import { ApiError, request } from './client'

afterEach(() => vi.unstubAllGlobals())

/** The ApiError a call rejects with; fails the test if the call succeeds. */
const failure = (call: Promise<unknown>): Promise<ApiError> =>
  call.then(
    () => {
      throw new Error('expected the call to fail')
    },
    (e: ApiError) => e,
  )

describe('request', () => {
  it('sends to the backend prefix and parses JSON', async () => {
    const fetch = mockFetch(() => ({ body: [{ workflowName: 'demo-etl' }] }))
    await expect(request('server', '/api/v1/workflows')).resolves.toEqual([{ workflowName: 'demo-etl' }])
    expect(fetch.mock.calls[0][0]).toBe('/server/api/v1/workflows')
  })

  it("turns a problem detail into an ApiError carrying the server's detail", async () => {
    mockFetch(() => ({
      status: 422,
      body: { title: 'Invalid workflow', status: 422, detail: "cron '0 6 * * *' has 5 fields; Spring cron needs 6" },
    }))
    const error = await failure(request('server', '/api/v1/workflows/x/schedule', { method: 'PATCH', body: {} }))
    expect(error).toBeInstanceOf(ApiError)
    expect(error.status).toBe(422)
    expect(error.message).toBe("cron '0 6 * * *' has 5 fields; Spring cron needs 6")
    expect(error.unreachable).toBe(false)
  })

  it('reports a network failure as the backend being unreachable', async () => {
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new TypeError('Failed to fetch')))
    const error = await failure(request('rca', '/incidents'))
    expect(error).toMatchObject({ status: 0, message: 'ai-rca-engine is unreachable' })
    expect(error.unreachable).toBe(true)
  })

  it('reports an empty 500 from the dev proxy as unreachable', async () => {
    mockFetch(() => ({ status: 500 }))
    const error = await failure(request('stream', '/api/v1/alerts'))
    expect(error).toMatchObject({ message: 'telemetry-stream-processor is unreachable' })
    expect(error.unreachable).toBe(true)
  })
})
