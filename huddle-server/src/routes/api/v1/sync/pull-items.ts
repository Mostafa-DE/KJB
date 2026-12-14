import { createFileRoute } from "@tanstack/react-router"
import { json } from "@/lib/api"

export const handleSyncPullItems = async (_request: Request) => json(501, { error: "not_implemented" })

export const Route = createFileRoute("/api/v1/sync/pull-items")({
  server: {
    handlers: {
      POST: ({ request }) => handleSyncPullItems(request),
    },
  },
})
