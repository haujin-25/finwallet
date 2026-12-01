import { mockApiEnabled, validateApiUrl } from "./env-policy";

type RuntimeEnvironment = Record<string, string | undefined>;

export function springApiUrl(environment: RuntimeEnvironment, release: boolean): string {
  const value = environment["FINWALLET_API_BASE_URL"];
  if (!value) {
    throw new Error(
      "Set FINWALLET_API_BASE_URL in the TanStack Start server environment to the Spring API base URL.",
    );
  }
  return validateApiUrl(value, "FINWALLET_API_BASE_URL", release);
}

export function isReleaseRuntime(environment: RuntimeEnvironment, releaseBuild: boolean): boolean {
  return releaseBuild || environment["NODE_ENV"] === "production";
}

export function validateReleaseEnvironment(
  environment: RuntimeEnvironment,
  releaseBuild: boolean,
): void {
  if (!isReleaseRuntime(environment, releaseBuild)) return;
  mockApiEnabled(environment["VITE_USE_MOCK_API"], true);
  springApiUrl(environment, true);
}
