// One fetch wrapper for all three backends. Every call goes to this page's own origin; Vite
// forwards /server, /stream and /rca to the right service (vite.config.ts).

export type Backend = 'server' | 'stream' | 'rca'

export const BACKEND_NAMES: Record<Backend, string> = {
  server: 'chronopulse-server',
  stream: 'telemetry-stream-processor',
  rca: 'ai-rca-engine',
}

/** A failed call. `status` is 0 when the backend could not be reached at all. */
export class ApiError extends Error {
  readonly status: number
  readonly problems: string[]

  constructor(status: number, message: string, problems: string[] = []) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.problems = problems
  }

  /** True when no answer came from the backend itself (it is down, or the proxy could not reach it). */
  get unreachable(): boolean {
    return this.status === 0 || this.status === 502
  }
}

interface RequestOptions {
  method?: 'GET' | 'POST' | 'PATCH' | 'DELETE'
  body?: unknown
  headers?: Record<string, string>
}

export async function request<T>(backend: Backend, path: string, options: RequestOptions = {}): Promise<T> {
  const headers: Record<string, string> = { Accept: 'application/json', ...options.headers }
  if (options.body !== undefined) headers['Content-Type'] = 'application/json'

  let response: Response
  try {
    response = await fetch(`/${backend}${path}`, {
      method: options.method ?? 'GET',
      headers,
      body: options.body === undefined ? undefined : JSON.stringify(options.body),
    })
  } catch {
    throw new ApiError(0, `${BACKEND_NAMES[backend]} is unreachable`)
  }

  const text = await response.text()
  const json = parseJson(text)
  if (!response.ok) throw toApiError(backend, response.status, json)
  return json as T
}

function parseJson(text: string): unknown {
  if (text === '') return undefined
  try {
    return JSON.parse(text)
  } catch {
    return text
  }
}

// Spring answers with a problem detail ({detail, problems}); FastAPI with {detail}. When the
// backend is down, the Vite proxy itself answers (500, 502 or 504) with an empty body.
function toApiError(backend: Backend, status: number, body: unknown): ApiError {
  const problem = typeof body === 'object' && body !== null ? (body as Record<string, unknown>) : undefined
  if (problem === undefined && status >= 500) {
    return new ApiError(502, `${BACKEND_NAMES[backend]} is unreachable`)
  }
  const problems = Array.isArray(problem?.problems) ? problem.problems.map(String) : []
  if (typeof problem?.detail === 'string') return new ApiError(status, problem.detail, problems)
  if (typeof problem?.status === 'string') {
    // Actuator health answers 503 {"status":"DOWN"} when the service runs but is unhealthy.
    return new ApiError(status, `${BACKEND_NAMES[backend]} reports ${problem.status}`)
  }
  return new ApiError(status, `${BACKEND_NAMES[backend]} answered ${status}`, problems)
}
