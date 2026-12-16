import { describe, expect, it } from 'vitest'
import { llmText } from './health'

// The exact shape ai-rca-engine's /healthz sends (app/api.py): llmReason sits inside "rca".
// Built without a type annotation, so a mismatch with RcaHealth fails the type check too.
const health = (llmEnabled: boolean, llmReason: string | null) => ({
  status: 'ok',
  consumer: { enabled: true, running: true, lastMessageAt: null, lastError: null },
  rca: { llmEnabled, llmReason, model: 'claude-opus-5-5', effort: 'medium', queued: 0 },
})

describe('llmText', () => {
  it('says why Claude analysis is off', () => {
    expect(llmText(health(true, null))).toBe('Claude analysis on (claude-opus-5-5)')
    expect(llmText(health(false, 'no credentials'))).toBe('Claude analysis off (no API key)')
    expect(llmText(health(false, 'disabled'))).toBe('Claude analysis off (switched off)')
  })
})
