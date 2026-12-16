import { useQuery } from '@tanstack/react-query'
import { NavLink, Outlet } from 'react-router'
import { BACKEND_NAMES, type Backend } from '../api/client'
import { rcaApi } from '../api/rca'
import { serverApi } from '../api/server'
import { streamApi } from '../api/stream'
import { llmText } from './health'
import './Layout.css'

export function Layout() {
  return (
    <>
      <header className="topbar">
        <NavLink to="/" className="brand">
          ChronoPulse
        </NavLink>
        <nav>
          <NavLink to="/" end>
            Workflows
          </NavLink>
          <NavLink to="/incidents">Alerts &amp; incidents</NavLink>
          <NavLink to="/metrics">Metrics</NavLink>
        </nav>
        <HealthStrip />
      </header>
      <Outlet />
    </>
  )
}

const HEALTH_CHECKS: Record<Backend, () => Promise<unknown>> = {
  server: serverApi.health,
  stream: streamApi.health,
  rca: rcaApi.health,
}

function HealthStrip() {
  return (
    <div className="health" aria-label="Backend health">
      <HealthDot backend="server" label="server" />
      <HealthDot backend="stream" label="stream" />
      <RcaHealthDot />
    </div>
  )
}

function useHealth(backend: Backend) {
  return useQuery({
    queryKey: ['health', backend],
    queryFn: HEALTH_CHECKS[backend],
    refetchInterval: 10_000,
    retry: false,
  })
}

function HealthDot({ backend, label, extra }: { backend: Backend; label: string; extra?: string }) {
  const { isSuccess, isPending, error } = useHealth(backend)
  const state = isPending ? 'checking' : isSuccess ? 'up' : 'down'
  const title = `${BACKEND_NAMES[backend]}: ${state === 'down' ? (error as Error).message : state}${extra ? `. ${extra}` : ''}`
  return (
    <span className={`health-item ${state}`} title={title}>
      <span className="health-dot" aria-hidden="true">
        {state === 'up' ? '●' : state === 'down' ? '✕' : '○'}
      </span>
      {label}
      <span className="sr-only">{state}</span>
    </span>
  )
}

function RcaHealthDot() {
  const { data } = useQuery({ queryKey: ['health', 'rca'], queryFn: rcaApi.health, refetchInterval: 10_000, retry: false })
  const extra = data ? `${llmText(data)}, ${data.rca.queued} queued` : undefined
  return <HealthDot backend="rca" label="rca" extra={extra} />
}
