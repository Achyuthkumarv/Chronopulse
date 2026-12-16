import { lazy, Suspense } from 'react'

// Recharts is most of the bundle and only the metrics page uses it, so that page loads on demand.
const MetricsPage = lazy(() => import('./MetricsPage').then((m) => ({ default: m.MetricsPage })))

export function LazyMetricsPage() {
  return (
    <Suspense fallback={<main className="page muted">Loading…</main>}>
      <MetricsPage />
    </Suspense>
  )
}
