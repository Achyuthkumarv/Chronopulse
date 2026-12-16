import type { RcaHealth } from '../api/types'

/** "on (model)", "off (no API key)" or "off (switched off)": the engine says which via llmReason. */
export function llmText(health: RcaHealth): string {
  if (health.rca.llmEnabled) return `Claude analysis on (${health.rca.model})`
  if (health.rca.llmReason === 'no credentials') return 'Claude analysis off (no API key)'
  if (health.rca.llmReason === 'disabled') return 'Claude analysis off (switched off)'
  return 'Claude analysis off'
}
