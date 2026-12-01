import { createStart, createCsrfMiddleware, createMiddleware } from "@tanstack/react-start";

import { isNotFound } from "@tanstack/react-router";
import { errorResponse } from "./lib/request-diagnostics.server";

function handleUnexpectedError(error: unknown): Response {
  if (error instanceof Response || isNotFound(error)) throw error;
  return errorResponse();
}

const errorMiddleware = createMiddleware().server(async ({ next, request }) => {
  try {
    return await next();
  } catch (error) {
    if (request.signal.aborted) throw error;
    return handleUnexpectedError(error);
  }
});

// Keep thrown server-function errors out of TanStack's raw logging and serialization path.
const functionErrors = createMiddleware({ type: "function" }).server(async ({ next }) => {
  try {
    return await next();
  } catch (error) {
    throw handleUnexpectedError(error);
  }
});

// Start installs this automatically when src/start.ts is absent; defining the
// file opts out, so re-add it explicitly to keep server functions protected
// from cross-site requests.
const csrfMiddleware = createCsrfMiddleware({
  filter: (ctx) => ctx.handlerType === "serverFn",
});

export const startInstance = createStart(() => ({
  requestMiddleware: [errorMiddleware, csrfMiddleware],
  functionMiddleware: [functionErrors],
}));
