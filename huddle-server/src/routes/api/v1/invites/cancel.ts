import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { cancelInvite } from "@/data-access/invites"
import { apiRoute, idSchema, json } from "@/lib/api"

export const handleCancelInvite = apiRoute(z.object({ owner: idSchema }), async ({ owner }) =>
  json(200, await cancelInvite(owner)),
)

export const Route = createFileRoute("/api/v1/invites/cancel")({
  server: {
    handlers: {
      POST: ({ request }) => handleCancelInvite(request),
    },
  },
})
