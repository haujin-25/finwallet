import { mockApiEnabled, validateApiUrl } from "./env-policy";

// Only VITE_* settings belong in this browser module.
const legacyUrl = import.meta.env.VITE_API_BASE_URL;
export const env = {
  apiBaseUrl:
    legacyUrl !== undefined
      ? validateApiUrl(legacyUrl, "VITE_API_BASE_URL", import.meta.env.PROD)
      : undefined,
  useMockApi: mockApiEnabled(import.meta.env.VITE_USE_MOCK_API, import.meta.env.PROD),
} as const;
