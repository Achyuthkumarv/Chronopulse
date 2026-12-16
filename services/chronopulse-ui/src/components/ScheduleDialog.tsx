import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { ApiError } from '../api/client'
import { serverApi } from '../api/server'
import type { WorkflowDefinitionView } from '../api/types'
import { describeCron } from './cron'
import { Modal } from './Modal'

/** Change, remove or reset a workflow's cron. The server validates it and answers 422 with a hint. */
export function ScheduleDialog({ workflow, onClose }: { workflow: WorkflowDefinitionView; onClose: () => void }) {
  const queryClient = useQueryClient()
  const [cron, setCron] = useState(workflow.cronExpression ?? '')
  const name = workflow.workflowName

  const done = (updated: WorkflowDefinitionView) => {
    queryClient.setQueryData(['workflow', name], updated)
    void queryClient.invalidateQueries({ queryKey: ['workflows'] })
    void queryClient.invalidateQueries({ queryKey: ['workflow', name] })
    onClose()
  }
  const save = useMutation({ mutationFn: (value: string) => serverApi.updateSchedule(name, { cronExpression: value }), onSuccess: done })
  const reset = useMutation({ mutationFn: () => serverApi.clearOverride(name), onSuccess: done })
  const error = save.error ?? reset.error
  const busy = save.isPending || reset.isPending

  const trimmed = cron.trim()
  const preview = trimmed === '' ? 'No schedule: the workflow only runs when triggered.' : (describeCron(trimmed) ?? 'Not a cron this preview can read; the server will check it.')

  return (
    <Modal title={`Schedule of ${name}`} onClose={onClose}>
      <p className="muted small" style={{ margin: 0 }}>
        A cron set here overrides the one in the code (@ChronoTask). It survives restarts and new versions
        until you choose “Use the code's cron”.
      </p>
      <form
        className="field"
        onSubmit={(e) => {
          e.preventDefault()
          save.mutate(trimmed)
        }}
      >
        <label htmlFor="cron-input">Cron (6 fields: second minute hour day month weekday)</label>
        <input
          id="cron-input"
          className="mono"
          value={cron}
          onChange={(e) => {
            setCron(e.target.value)
            save.reset()
          }}
          placeholder="*/30 * * * * *"
          autoFocus
          spellCheck={false}
          aria-describedby="cron-preview cron-error"
          aria-invalid={error ? true : undefined}
        />
        <div id="cron-preview" className="small muted">
          {preview} <span>Timezone: {workflow.timezone}</span>
        </div>
        {error && (
          <div id="cron-error" className="small error-text" role="alert">
            {error.message}
            {error instanceof ApiError && error.problems.map((p) => <div key={p}>{p}</div>)}
          </div>
        )}
        <div className="dialog-actions" style={{ marginTop: 8 }}>
          {workflow.cronOverridden && (
            <button type="button" onClick={() => reset.mutate()} disabled={busy} style={{ marginRight: 'auto' }}>
              Use the code's cron ({workflow.declaredCron ?? 'no schedule'})
            </button>
          )}
          <button type="button" onClick={() => save.mutate('')} disabled={busy || workflow.cronExpression === null}>
            Remove schedule
          </button>
          <button type="button" onClick={onClose}>
            Cancel
          </button>
          <button type="submit" className="primary" disabled={busy || trimmed === ''}>
            Save
          </button>
        </div>
      </form>
    </Modal>
  )
}
