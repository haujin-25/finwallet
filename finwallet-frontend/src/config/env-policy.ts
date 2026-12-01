export function mockApiEnabled(value: string | undefined, release: boolean): boolean {
  if (value !== undefined && value !== "false" && value !== "true") {
    throw new Error("VITE_USE_MOCK_API must be true or false. Unset it to use live mode.");
  }
  if (value === "true" && release) {
    throw new Error("Mock API mode is development-only. Set VITE_USE_MOCK_API=false for release.");
  }
  return value === "true";
}

const loopbackHosts = new Set(["localhost", "127.0.0.1", "[::1]"]);

export function validateApiUrl(value: string, variable: string, release: boolean): string {
  const invalid = () =>
    new Error(`${variable} must be an absolute API URL, including its scheme and host.`);
  if (!/^[a-z][a-z0-9+.-]*:\/\/[^/]/i.test(value) || /[\s\\]/.test(value)) throw invalid();
  let url: URL;
  try {
    url = new URL(value);
  } catch {
    throw invalid();
  }
  if (!url.hostname) throw invalid();
  if (url.protocol !== "https:" && url.protocol !== "http:") {
    throw new Error(`${variable} must use HTTPS or local development HTTP.`);
  }
  const authority = value.split("/")[2];
  if (url.username || url.password || authority?.includes("@") || /[?#]/.test(value)) {
    throw new Error(`${variable} must omit credentials, query parameters, and fragments.`);
  }
  if (url.protocol === "http:" && (release || !loopbackHosts.has(url.hostname))) {
    throw new Error(`${variable} must use HTTPS. HTTP is allowed only for loopback development.`);
  }
  return url.href.replace(/\/+$/, "");
}
