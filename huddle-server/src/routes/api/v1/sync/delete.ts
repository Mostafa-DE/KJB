import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { deleteAccount } from "@/data-access/sync"
import { apiRoute, enforceRate, idSchema, json, syncIdSchema } from "@/lib/api"
import { LIMITS } from "@/lib/limits"

/** Deletes the account of a recovery code now, with its devices and items. */
export const handleSyncDelete = apiRoute(z.object({ handle: syncIdSchema, auth: idSchema }), async ({ handle, auth }, ip) => {
  // Open's window: every call that takes the code counts in it.
  enforceRate(`sync-open:${ip}`, LIMITS.rate.syncOpen)
  await deleteAccount(handle, auth)
  return json(200, {})
})

export const Route = createFileRoute("/api/v1/sync/delete")({
  server: {
    handlers: {
      POST: ({ request }) => handleSyncDelete(request),
    },
  },
})
