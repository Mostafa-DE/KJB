import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { createAccount, joinAccount } from "@/data-access/sync"
import { ApiError, apiRoute, enforceRate, idSchema, json, syncIdSchema } from "@/lib/api"
import { LIMITS } from "@/lib/limits"

/**
 * Joins the account of a recovery code from a new device (one 401 for a handle with no account and for a wrong code),
 * or with `create` makes the account, by a pass or the owner setup code.
 */
export const handleSyncOpen = apiRoute(
  z.object({
    handle: syncIdSchema,
    auth: idSchema,
    deviceNonce: syncIdSchema.optional(),
    create: z.literal(true).optional(),
    // Blank counts as not sent, so the phone is asked for the owner setup code and no create is counted.
    pass: z.string().max(100).optional().transform((value) => (value?.trim() ? value : undefined)),
    bootstrap: z.string().max(256).optional().transform((value) => (value?.trim() ? value : undefined)),
  }),
  async ({ handle, auth, deviceNonce, create, pass, bootstrap }, ip) => {
    enforceRate(`sync-open:${ip}`, LIMITS.rate.syncOpen)
    if (create) {
      // The phone asks for the owner setup code on this answer, so it counts toward no create window.
      if (bootstrap === undefined && pass === undefined) throw new ApiError(403, "pass_or_setup_needed")
      // One credential a call: a stale setup code beside a good pass would otherwise decide which one counts.
      if (bootstrap !== undefined && pass !== undefined) throw new ApiError(400, "pass_and_setup")
      enforceRate(`sync-creates:${ip}`, LIMITS.rate.syncCreates)
      return json(200, await createAccount(handle, auth, bootstrap === undefined ? { pass: pass ?? "" } : { bootstrap }))
    }
    const joined = await joinAccount(handle, auth, deviceNonce)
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
  },
)

export const Route = createFileRoute("/api/v1/sync/open")({
  server: {
    handlers: {
      POST: ({ request }) => handleSyncOpen(request),
    },
  },
})
