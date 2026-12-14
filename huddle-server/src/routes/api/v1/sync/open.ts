import { createFileRoute } from "@tanstack/react-router"
import { json } from "@/lib/api"

export const handleSyncOpen = async (_request: Request) => json(501, { error: "not_implemented" })

export const Route = createFileRoute("/api/v1/sync/open")({
  server: {
    handlers: {
      POST: ({ request }) => handleSyncOpen(request),
    },
  },
})
