const API_ROOT = '/api/v1'

let accessToken: string | null = null
let refreshFlight: Promise<boolean> | null = null

export function setAccessToken(token: string | null) { accessToken = token }
export function hasAccessToken() { return accessToken !== null }

export async function refreshAccessToken(): Promise<boolean> {
  if (!refreshFlight) {
    refreshFlight = fetch(`${API_ROOT}/auth/refresh`, { method: 'POST', credentials: 'include' })
      .then(async (response) => {
        if (!response.ok) return false
        const body = await response.json() as { accessToken: string }
        accessToken = body.accessToken
        return true
      })
      .catch(() => false)
      .finally(() => { refreshFlight = null })
  }
  return refreshFlight
}

export async function apiRequest<T>(path: string, init: RequestInit = {}, retry = true): Promise<T> {
  const headers = new Headers(init.headers)
  if (accessToken) headers.set('Authorization', `Bearer ${accessToken}`)
  if (init.body && !headers.has('Content-Type')) headers.set('Content-Type', 'application/json')
  const response = await fetch(`${API_ROOT}${path}`, { ...init, headers, credentials: 'include' })
  if (response.status === 401 && retry && !path.startsWith('/auth/')) {
    if (await refreshAccessToken()) return apiRequest<T>(path, init, false)
    accessToken = null
  }
  if (!response.ok) {
    const problem = await response.json().catch(() => ({})) as { detail?: string; message?: string; title?: string }
    throw new Error(problem.detail || problem.message || problem.title || `Request failed (${response.status})`)
  }
  if (response.status === 204) return undefined as T
  return response.json() as Promise<T>
}

export async function authRequest<T>(path: string, body?: unknown): Promise<T> {
  return apiRequest<T>(`/auth/${path}`, { method: 'POST', body: body === undefined ? undefined : JSON.stringify(body) }, false)
}
