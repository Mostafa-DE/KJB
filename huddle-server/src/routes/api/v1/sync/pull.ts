import { createFileRoute } from "@tanstack/react-router"
import { json } from "@/lib/api"

export const handleSyncPull = async (_request: Request) => json(501, { error: "not_implemented" })

export const Route = createFileRoute("/api/v1/sync/pull")({
  server: {
    handlers: {
      POST: ({ request }) => handleSyncPull(request),
    },
  },
})
