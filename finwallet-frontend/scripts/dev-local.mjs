import { spawn } from "node:child_process";
import { statSync } from "node:fs";
import { createRequire } from "node:module";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { loadEnv } from "vite";

const frontend = fileURLToPath(new URL("../", import.meta.url));
const certificate = process.env.NODE_EXTRA_CA_CERTS
  ? resolve(process.env.NODE_EXTRA_CA_CERTS)
  : resolve(frontend, "../finwallet-api/target/compose-backend.pem");

if (!statSync(certificate, { throwIfNoEntry: false })?.isFile()) {
  console.error(`Backend public certificate not found: ${certificate}
Start the Compose backend, then run these commands from finwallet-frontend:
  cd ../finwallet-api
  node -e "require('node:fs').mkdirSync('target', { recursive: true })"
  docker compose cp backend:/trust/backend.pem target/compose-backend.pem
Return to finwallet-frontend and retry bun run dev:local.
If NODE_EXTRA_CA_CERTS already points elsewhere, correct or unset it.`);
  process.exit(1);
}

const require = createRequire(import.meta.url);
const vite = resolve(dirname(require.resolve("vite/package.json")), "bin/vite.js");
const { FINWALLET_API_BASE_URL } = loadEnv("development", frontend, "FINWALLET_API_BASE_URL");
const server = spawn(process.execPath, [vite, "dev", "--port", "5173", ...process.argv.slice(2)], {
  cwd: frontend,
  env: {
    ...process.env,
    NODE_EXTRA_CA_CERTS: certificate,
    FINWALLET_API_BASE_URL: FINWALLET_API_BASE_URL ?? "https://127.0.0.1:8443/api",
  },
  stdio: "inherit",
});

server.on("error", (error) => {
  console.error("Could not start Vite:", error.message);
  process.exitCode = 1;
});
server.on("exit", (code) => {
  process.exitCode = code ?? 1;
});
