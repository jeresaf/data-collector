import { describe, expect, it } from 'vitest'
import {
  ACCESS_TOKEN_STORAGE_KEY,
  AUTH_USER_STORAGE_KEY,
  REFRESH_TOKEN_STORAGE_KEY,
  clearStoredAuth,
} from './sessionStorage'

describe('session storage contract', () => {
  it('clears only the three existing authentication keys', () => {
    localStorage.setItem(ACCESS_TOKEN_STORAGE_KEY, 'synthetic-access')
    localStorage.setItem(REFRESH_TOKEN_STORAGE_KEY, 'synthetic-refresh')
    localStorage.setItem(AUTH_USER_STORAGE_KEY, '{}')
    localStorage.setItem('session-storage-test-unrelated', 'preserve')

    try {
      clearStoredAuth()
      clearStoredAuth()
      expect(localStorage.getItem(ACCESS_TOKEN_STORAGE_KEY)).toBeNull()
      expect(localStorage.getItem(REFRESH_TOKEN_STORAGE_KEY)).toBeNull()
      expect(localStorage.getItem(AUTH_USER_STORAGE_KEY)).toBeNull()
      expect(localStorage.getItem('session-storage-test-unrelated')).toBe('preserve')
    } finally {
      localStorage.removeItem('session-storage-test-unrelated')
      clearStoredAuth()
    }
  })
})
