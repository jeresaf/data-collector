import { describe, expect, it } from 'vitest'
import { apiErrorMessage } from './apiError'

describe('API error message extraction', () => {
  it('prefers a textual message over the optional error field', () => {
    expect(apiErrorMessage({ response: { data: { message: 'detail', error: 'alternate' } } }, 'fallback', true)).toBe('detail')
  })
  it('uses the error field only when requested', () => {
    const error = { response: { data: { error: 'alternate' } } }
    expect(apiErrorMessage(error, 'fallback')).toBe('fallback')
    expect(apiErrorMessage(error, 'fallback', true)).toBe('alternate')
  })
  it('falls back for absent, empty and malformed messages', () => {
    for (const error of [null, undefined, new Error('network'), { response: { data: { message: '' } } }, { response: { data: { message: { invalid: true } } } }]) {
      expect(apiErrorMessage(error, 'fallback')).toBe('fallback')
    }
  })
})
