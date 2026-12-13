// Extract only nonempty textual server errors; otherwise retain the caller's fallback.
export function apiErrorMessage(error: unknown, fallback: string, includeError = false): string {
  const data = (error as { response?: { data?: { message?: unknown; error?: unknown } } } | null | undefined)?.response?.data
  if (typeof data?.message === 'string' && data.message) return data.message
  if (includeError && typeof data?.error === 'string' && data.error) return data.error
  return fallback
}
