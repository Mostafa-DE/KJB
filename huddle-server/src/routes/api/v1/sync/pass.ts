import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { makeOwnerPass } from "@/data-access/sync"
import { apiRoute, enforceRate, idSchema, json, syncIdSchema } from "@/lib/api"
import { LIMITS } from "@/lib/limits"

/** A pass for a friend to create an account with, made by a device of the owner account with its code. */
export const handleSyncPass = apiRoute(z.object({ handle: syncIdSchema, auth: idSchema }), async ({ handle, auth }, ip) => {
  // Open's window, counted before the owner lock, so calls with no good code cannot queue on it.
  enforceRate(`sync-open:${ip}`, LIMITS.rate.syncOpen)
  const made = await makeOwnerPass(handle, auth)
  return json(200, { pass: made.pass, expiresAt: made.expiresAt.getTime() })
})

export const Route = createFileRoute("/api/v1/sync/pass")({
  server: {
    handlers: {
      POST: ({ request }) => handleSyncPass(request),
    },
  },
})
