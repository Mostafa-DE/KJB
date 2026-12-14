import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { signOutDevice } from "@/data-access/sync"
import { apiRoute, enforceRate, idSchema, json, syncIdSchema } from "@/lib/api"
import { LIMITS } from "@/lib/limits"

/** Signs this device out by its token, or another device of the account by the recovery code. The account stays. */
export const handleSyncSignOut = apiRoute(z.union([z.object({ token: idSchema }), z.object({ handle: syncIdSchema, auth: idSchema, device: syncIdSchema })]), async (who, ip) => {
  // Open's window for the code, as for every call that takes it; a device's own token needs none.
  if (!("token" in who)) enforceRate(`sync-open:${ip}`, LIMITS.rate.syncOpen)
  await signOutDevice(who)
  return json(200, {})
})

export const Route = createFileRoute("/api/v1/sync/sign-out")({
  server: {
    handlers: {
      POST: ({ request }) => handleSyncSignOut(request),
    },
  },
})
