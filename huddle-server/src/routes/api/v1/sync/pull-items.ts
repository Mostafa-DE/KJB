import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { signedInDevice } from "@/data-access/sync"
import { apiRoute, idSchema, syncIdSchema } from "@/lib/api"
import { LIMITS } from "@/lib/limits"
import { pullAnswer } from "./pull"

/** The account's items of these ids, answered as a pull is; never a completed pull. */
export const handleSyncPullItems = apiRoute(
  z.object({ token: idSchema, items: z.array(syncIdSchema).min(1).max(LIMITS.syncPullIds) }),
  async ({ token, items }, ip) => {
    const device = await signedInDevice(token)
    return (await pullAnswer(device, { ids: items.map((id) => Buffer.from(id, "base64url")) }, ip)).response
  },
)

export const Route = createFileRoute("/api/v1/sync/pull-items")({
  server: {
    handlers: {
      POST: ({ request }) => handleSyncPullItems(request),
    },
  },
})
