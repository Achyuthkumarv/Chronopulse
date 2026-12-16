import { useMutation, useQueryClient } from '@tanstack/react-query'
import { serverApi } from '../api/server'

/** Pause or resume a workflow's schedule (PATCH .../schedule {isActive}). */
export function useToggleActive(name: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (active: boolean) => serverApi.updateSchedule(name, { isActive: active }),
    onSuccess: (updated) => {
      queryClient.setQueryData(['workflow', name], updated)
      void queryClient.invalidateQueries({ queryKey: ['workflows'] })
    },
  })
}
