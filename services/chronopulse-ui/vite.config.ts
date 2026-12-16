/// <reference types="vitest/config" />
import react from '@vitejs/plugin-react'
import { defineConfig, loadEnv, type ProxyOptions } from 'vite'

// The browser only talks to this dev server; it forwards each prefix to one backend and strips
// the prefix. The prefixes are needed because the server and the stream processor both serve
// /api/v1/... (see plan/phase-10-web-ui.md). Override a target with an environment variable.
function proxyTable(env: Record<string, string>): Record<string, ProxyOptions> {
  const route = (prefix: string, target: string): [string, ProxyOptions] => [
    prefix,
    { target, changeOrigin: true, rewrite: (path) => path.slice(prefix.length) || '/' },
  ]
  return Object.fromEntries([
    route('/server', env.CHRONOPULSE_SERVER_URL ?? 'http://localhost:8080'),
    route('/stream', env.CHRONOPULSE_STREAM_URL ?? 'http://localhost:8082'),
    route('/rca', env.CHRONOPULSE_RCA_URL ?? 'http://localhost:8000'),
  ])
}

export default defineConfig(({ mode }) => {
  const env = { ...loadEnv(mode, process.cwd(), 'CHRONOPULSE_'), ...process.env } as Record<string, string>
  const proxy = proxyTable(env)
  return {
    plugins: [react()],
    server: { port: 5173, strictPort: true, proxy },
    preview: { port: 5173, strictPort: true, proxy },
    test: {
      environment: 'jsdom',
      setupFiles: ['./src/test/setup.ts'],
      css: false,
    },
  }
})
