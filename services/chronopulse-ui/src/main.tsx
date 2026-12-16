import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { createBrowserRouter, Link, RouterProvider } from 'react-router'
import { ApiError } from './api/client'
import { Layout } from './components/Layout'
import { IncidentPage } from './pages/IncidentPage'
import { IncidentsPage } from './pages/IncidentsPage'
import { LazyMetricsPage } from './pages/LazyMetricsPage'
import { RunPage } from './pages/RunPage'
import { WorkflowPage } from './pages/WorkflowPage'
import { WorkflowsPage } from './pages/WorkflowsPage'
import './index.css'

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: 2000,
      // Retry a flaky call once; a 4xx (not found, bad request) will not get better.
      retry: (count, error) => count < 1 && !(error instanceof ApiError && error.status >= 400 && error.status < 500),
    },
  },
})

const router = createBrowserRouter([
  {
    element: <Layout />,
    children: [
      { path: '/', element: <WorkflowsPage /> },
      { path: '/workflows/:name', element: <WorkflowPage /> },
      { path: '/runs/:runId', element: <RunPage /> },
      { path: '/incidents', element: <IncidentsPage /> },
      { path: '/incidents/:id', element: <IncidentPage /> },
      { path: '/metrics', element: <LazyMetricsPage /> },
      { path: '/metrics/:workflow/:step', element: <LazyMetricsPage /> },
      {
        path: '*',
        element: (
          <main className="page">
            <h1>Not found</h1>
            <Link to="/">Back to the workflows</Link>
          </main>
        ),
      },
    ],
  },
])

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <QueryClientProvider client={queryClient}>
      <RouterProvider router={router} />
    </QueryClientProvider>
  </StrictMode>,
)
