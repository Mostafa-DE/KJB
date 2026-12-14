import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { apiRoute, json } from "@/lib/api"

export const handleSyncSignOut = apiRoute(z.object({}), async () => json(501, { error: "not_implemented" }))

export const Route = createFileRoute("/api/v1/sync/sign-out")({
  server: {
    handlers: {
      POST: ({ request }) => handleSyncSignOut(request),
    },
  },
})
