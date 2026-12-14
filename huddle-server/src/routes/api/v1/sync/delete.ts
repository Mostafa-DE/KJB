import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { apiRoute, json } from "@/lib/api"

export const handleSyncDelete = apiRoute(z.object({}), async () => json(501, { error: "not_implemented" }))

export const Route = createFileRoute("/api/v1/sync/delete")({
  server: {
    handlers: {
      POST: ({ request }) => handleSyncDelete(request),
    },
  },
})
