import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { listDevices, signedInDevice } from "@/data-access/sync"
import { apiRoute, idSchema, json } from "@/lib/api"

/** The devices of the caller's account, longest unseen first; the phone names them from their sealed `device` items. */
export const handleSyncDevices = apiRoute(z.object({ token: idSchema }), async ({ token }) => {
  const device = await signedInDevice(token)
  const devices = await listDevices(device.accountId)
  return json(200, {
    devices: devices.map(({ id, createdAt, lastPulled }) => ({ id, createdAt: createdAt.getTime(), lastPulled: lastPulled.getTime(), you: id === device.id })),
  })
})

export const Route = createFileRoute("/api/v1/sync/devices")({
  server: {
    handlers: {
      POST: ({ request }) => handleSyncDevices(request),
    },
  },
})
