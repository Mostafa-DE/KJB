import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { deleteAccount } from "@/data-access/sync"
import { apiRoute, idSchema, json, syncIdSchema } from "@/lib/api"

/** Deletes the account of a recovery code now, with its devices and items. */
export const handleSyncDelete = apiRoute(z.object({ handle: syncIdSchema, auth: idSchema }), async ({ handle, auth }) => {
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
