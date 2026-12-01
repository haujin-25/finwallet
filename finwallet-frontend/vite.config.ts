// @lovable.dev/vite-tanstack-config already includes the following — do NOT add them manually
// or the app will break with duplicate plugins:
//   - TanStack devtools (dev-only, first), tanstackStart, viteReact, tailwindcss, tsConfigPaths,
//     nitro (build-only using cloudflare as a default target), VITE_* env injection, @ path alias,
//     React/TanStack dedupe, error logger plugins, and sandbox detection (port/host/strictPort).
// Never set ssr.external or resolve.external: the Worker has no runtime module resolution, so
// the build fails. Never add compression (compressPublicAssets, vite-plugin-compression):
// hosting already compresses at the edge.
// You can pass additional config via defineConfig({ vite: { ... }, etc... }) if needed.
import { defineConfig } from "@lovable.dev/vite-tanstack-config";
import { loadEnv } from "vite";
import { mockApiEnabled, validateApiUrl } from "./src/config/env-policy";
import { springApiUrl } from "./src/config/upstream.server";

export default defineConfig({
  // These preview loggers forward raw framework errors. Use FinWallet diagnostics instead.
  serverFnErrorLogger: false,
  ssrErrorLogger: false,
  plugins: [
    {
      name: "finwallet-environment",
      configResolved(config) {
        const building = config.command === "build";
        const release = building || config.isProduction;
        if (building && !config.isProduction) {
          throw new Error(
            "Release builds require NODE_ENV=production. Unset NODE_ENV or set it to production.",
          );
        }
        mockApiEnabled(config.env["VITE_USE_MOCK_API"], release);
        const legacyUrl = config.env["VITE_API_BASE_URL"];
        if (legacyUrl !== undefined) validateApiUrl(legacyUrl, "VITE_API_BASE_URL", release);
      },
      configureServer({ config }) {
        if (!config.isProduction && !mockApiEnabled(config.env["VITE_USE_MOCK_API"], false)) {
          const local = loadEnv(
            config.mode,
            config.envDir || config.root,
            "FINWALLET_API_BASE_URL",
          );
          const upstream = springApiUrl(local, false);
          process.env["FINWALLET_API_BASE_URL"] ??= upstream;
        }
      },
    },
  ],
  tanstackStart: {
    // Redirect TanStack Start's bundled server entry to src/server.ts (our SSR error wrapper).
    // nitro/vite builds from this
    server: { entry: "server" },
  },
});
