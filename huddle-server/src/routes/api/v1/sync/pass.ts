import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { apiRoute, json } from "@/lib/api"

export const handleSyncPass = apiRoute(z.object({}), async () => json(501, { error: "not_implemented" }))

export const Route = createFileRoute("/api/v1/sync/pass")({
  server: {
    handlers: {
      POST: ({ request }) => handleSyncPass(request),
    },
  },
})
