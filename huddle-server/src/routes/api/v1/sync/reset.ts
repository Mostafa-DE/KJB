import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { resetAccount } from "@/data-access/sync"
import { apiRoute, enforceRate, idSchema, json, syncIdSchema } from "@/lib/api"
import { LIMITS } from "@/lib/limits"

/**
 * Replaces the account of a recovery code by an empty one for a new code (`newVerifier` is the SHA-256 of the new
 * `auth`), registering this device with its nonce.
 */
export const handleSyncReset = apiRoute(z.object({ handle: syncIdSchema, auth: idSchema, newHandle: syncIdSchema, newVerifier: idSchema, deviceNonce: syncIdSchema }), async ({ handle, auth, newHandle, newVerifier, deviceNonce }, ip) => {
  // Open's window, counted before the owner lock, so calls with no good code cannot queue on it.
  enforceRate(`sync-open:${ip}`, LIMITS.rate.syncOpen)
  return json(200, await resetAccount({ handle, auth }, { handle: newHandle, verifier: newVerifier }, deviceNonce, ip))
})

export const Route = createFileRoute("/api/v1/sync/reset")({
  server: {
    handlers: {
      POST: ({ request }) => handleSyncReset(request),
    },
  },
})
