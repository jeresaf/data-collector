import axios from 'axios'

import { ACCESS_TOKEN_STORAGE_KEY, clearStoredAuth } from './sessionStorage'

export {
  ACCESS_TOKEN_STORAGE_KEY,
  REFRESH_TOKEN_STORAGE_KEY,
  AUTH_USER_STORAGE_KEY,
} from './sessionStorage'

const api = axios.create({
  baseURL: import.meta.env.VITE_API_URL || 'http://localhost:8080/api',
  headers: {
    'Content-Type': 'application/json',
  },
})

api.interceptors.request.use((config) => {
  const token = localStorage.getItem(ACCESS_TOKEN_STORAGE_KEY)

  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }

  return config
})

api.interceptors.response.use(
  (response) => response,
  (error) => {
    if (error.response?.status === 401) {
      clearStoredAuth()

      if (window.location.pathname !== '/login') {
        const redirect =
          `${window.location.pathname}${window.location.search}${window.location.hash}`

        window.location.href = `/login?redirect=${encodeURIComponent(redirect)}`
      }
    }

    return Promise.reject(error)
  },
)

export default api
