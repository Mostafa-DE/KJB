import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { joinAccount } from "@/data-access/sync"
import { storageKey } from "@/db"
import { ApiError, apiRoute, enforceRate, idSchema, json, syncIdSchema } from "@/lib/api"
import { LIMITS } from "@/lib/limits"

/** Joins the account of a recovery code from a new device. One 401 for a handle with no account and for a wrong code. */
export const handleSyncOpen = apiRoute(z.object({ handle: syncIdSchema, auth: idSchema, create: z.literal(true).optional(), pass: z.string().max(64).optional(), bootstrap: z.string().max(256).optional(), deviceNonce: syncIdSchema.optional() }), async ({ handle, auth, create }, ip) => {
  if (create) return json(501, { error: "not_implemented" })
  enforceRate(`sync-open:${ip}`, LIMITS.rate.syncOpen)
  // Every try counts against the handle and a right code takes its count back, so 10 wrong codes in an hour also stop
  // the right one.
  const giveBack = enforceRate(`sync-open-failures:${storageKey(handle)}`, LIMITS.rate.syncOpenFailures)
  const joined = await joinAccount(handle, auth)
  if (joined.outcome === "wrong_code") throw new ApiError(401, "wrong_code")
  giveBack()
  if (joined.outcome === "too_many_devices") {
    return json(409, {
      error: "too_many_devices",
      devices: joined.devices.map(({ id, lastPulled, item }) => ({
        id,
        lastPulled: lastPulled.getTime(),
        item: item ? { id: item.itemId.toString("base64url"), keyVersion: item.keyVersion, data: item.blob.toString("base64url") } : null,
      })),
    })
  }
  return json(200, { token: joined.token, device: joined.device, owner: joined.owner })
})

export const Route = createFileRoute("/api/v1/sync/open")({
  server: {
    handlers: {
      POST: ({ request }) => handleSyncOpen(request),
    },
  },
})
