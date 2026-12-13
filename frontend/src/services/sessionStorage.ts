// Shared storage contract for the API interceptor and authentication store.
export const ACCESS_TOKEN_STORAGE_KEY = 'odk_access_token'
export const REFRESH_TOKEN_STORAGE_KEY = 'odk_refresh_token'
export const AUTH_USER_STORAGE_KEY = 'odk_auth_user'

export function clearStoredAuth(): void {
  localStorage.removeItem(ACCESS_TOKEN_STORAGE_KEY)
  localStorage.removeItem(REFRESH_TOKEN_STORAGE_KEY)
  localStorage.removeItem(AUTH_USER_STORAGE_KEY)
}
