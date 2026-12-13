import { describe, expect, it } from "vitest";
import { mockApiEnabled, validateApiUrl } from "./env-policy";
import { springApiUrl, validateReleaseEnvironment } from "./upstream.server";

const upstream = (url: string) => ({ FINWALLET_API_BASE_URL: url });

describe("API mode", () => {
  it.each([undefined, "false"])("uses live mode for %s", (setting) => {
    expect(mockApiEnabled(setting, false)).toBe(false);
    expect(mockApiEnabled(setting, true)).toBe(false);
  });

  it("allows explicit mock development", () => {
    expect(mockApiEnabled("true", false)).toBe(true);
    expect(() => validateReleaseEnvironment({ VITE_USE_MOCK_API: "true" }, false)).not.toThrow();
  });

  it.each(["", "TRUE", "yes"])("rejects invalid flags (%j)", (setting) => {
    expect(() => mockApiEnabled(setting, false)).toThrow(/must be true or false/);
  });

  it("rejects mock mode in a release build and production runtime", () => {
    expect(() => mockApiEnabled("true", true)).toThrow(/development-only/);
    expect(() =>
      validateReleaseEnvironment({ NODE_ENV: "production", VITE_USE_MOCK_API: "true" }, false),
    ).toThrow(/development-only/);
  });
});

describe("Spring API upstream", () => {
  it("requires a runtime URL even if a release artifact is run with NODE_ENV=development", () => {
    expect(() => validateReleaseEnvironment({ NODE_ENV: "development" }, true)).toThrow(
      /Set FINWALLET_API_BASE_URL/,
    );
  });

  it.each(["/api", "https:example.test/api", "https://", "https://exa mple.test/api"])(
    "rejects malformed URLs (%s)",
    (value) => {
      expect(() => springApiUrl(upstream(value), true)).toThrow(/absolute API URL/);
    },
  );

  it("rejects unsupported protocols", () => {
    expect(() => springApiUrl(upstream("ftp://spring.test/api"), false)).toThrow(/must use HTTPS/);
  });

  it.each([
    "https://user:fake-password@spring.test/api",
    "https://spring.test/api?token=fake-token",
    "https://spring.test/api#fragment",
  ])(
    "rejects credentials, query parameters, and fragments without echoing them (case %#)",
    (value) => {
      expect(() => springApiUrl(upstream(value), false)).toThrow(
        /^FINWALLET_API_BASE_URL must omit credentials, query parameters, and fragments\.$/,
      );
    },
  );

  it("rejects HTTP in releases and rejects non-loopback HTTP in development", () => {
    expect(() => springApiUrl(upstream("http://localhost:8080/api"), true)).toThrow(
      /must use HTTPS/,
    );
    expect(() => springApiUrl(upstream("http://spring.test/api"), false)).toThrow(/must use HTTPS/);
  });

  it("accepts a production HTTPS URL without network access", () => {
    const settings = upstream("https://spring.test/api/");
    expect(() => validateReleaseEnvironment(settings, true)).not.toThrow();
    expect(springApiUrl(settings, true)).toBe("https://spring.test/api");
  });

  it.each([
    "http://localhost:8080/api",
    "http://127.0.0.1:8080/api",
    "http://[::1]:8080/api",
    "https://127.0.0.1:8443/api",
  ])("preserves development API URL %s", (value) => {
    expect(springApiUrl(upstream(value), false)).toBe(value);
  });

  it("applies the same protocol rules to the optional public legacy URL", () => {
    expect(() => validateApiUrl("http://localhost:3000/api/v1", "VITE_API_BASE_URL", true)).toThrow(
      /VITE_API_BASE_URL must use HTTPS/,
    );
  });
});
