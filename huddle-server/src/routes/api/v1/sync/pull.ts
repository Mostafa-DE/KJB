import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { completePull, pullAnswer, signedInDevice } from "@/data-access/sync"
import { apiRoute, enforceRates, idSchema } from "@/lib/api"
import { LIMITS } from "@/lib/limits"

/** The account's items after a seq, paged at 1 MiB; the last page (`more` 0) counts as this device's completed pull. */
export const handleSyncPull = apiRoute(z.object({ token: idSchema, after: z.number().int().min(0) }), async ({ token, after }, ip) => {
  const device = await signedInDevice(token)
  const pulled = await pullAnswer(device.accountId, { after })
  enforceRates([
    { key: `sync-pull:${device.accountId}`, rule: LIMITS.rate.syncAccountPullDay, cost: pulled.answer.length },
    { key: `sync-pull-day:${ip}`, rule: LIMITS.rate.syncPullDay, cost: pulled.answer.length },
  ])
  if (!pulled.more) await completePull(device, pulled.next)
  return new Response(pulled.answer, { headers: { "Content-Type": "application/octet-stream", "Cache-Control": "no-store" } })
})

export const Route = createFileRoute("/api/v1/sync/pull")({
  server: {
    handlers: {
      POST: ({ request }) => handleSyncPull(request),
    },
  },
})
