import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { pullAnswer, signedInDevice } from "@/data-access/sync"
import { apiRoute, enforceRates, idSchema, syncIdSchema } from "@/lib/api"
import { LIMITS } from "@/lib/limits"

/** The account's items of these ids, answered as a pull is; never a completed pull. */
export const handleSyncPullItems = apiRoute(
  z.object({ token: idSchema, items: z.array(syncIdSchema).min(1).max(LIMITS.syncPullIds) }),
  async ({ token, items }, ip) => {
    const device = await signedInDevice(token)
    const pulled = await pullAnswer(device.accountId, { ids: items.map((id) => Buffer.from(id, "base64url")) })
    enforceRates([
      { key: `sync-pull:${device.accountId}`, rule: LIMITS.rate.syncAccountPullDay, cost: pulled.answer.length },
      { key: `sync-pull-day:${ip}`, rule: LIMITS.rate.syncPullDay, cost: pulled.answer.length },
    ])
    return new Response(pulled.answer, { headers: { "Content-Type": "application/octet-stream", "Cache-Control": "no-store" } })
  },
)

export const Route = createFileRoute("/api/v1/sync/pull-items")({
  server: {
    handlers: {
      POST: ({ request }) => handleSyncPullItems(request),
    },
  },
})
