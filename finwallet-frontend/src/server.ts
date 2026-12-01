import { validateReleaseEnvironment } from "./config/upstream.server";
import { handleRequest, installRequestConsoleGuard } from "./lib/request-diagnostics.server";

const restoreConsole = installRequestConsoleGuard();
import.meta.hot?.dispose(restoreConsole);

type ServerEntry = {
  fetch: (request: Request, env: unknown, ctx: unknown) => Promise<Response> | Response;
};

let serverEntryPromise: Promise<ServerEntry> | undefined;

async function getServerEntry(): Promise<ServerEntry> {
  if (!serverEntryPromise) {
    serverEntryPromise = import("@tanstack/react-start/server-entry").then(
      (m) => (m.default ?? m) as ServerEntry,
    );
  }
  return serverEntryPromise;
}

export default {
  fetch(request: Request, env: unknown, ctx: unknown) {
    return handleRequest(
      async () => (await getServerEntry()).fetch(request, env, ctx),
      () => validateReleaseEnvironment(process.env, import.meta.env.PROD),
    );
  },
};
