import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { apiRoute, json } from "@/lib/api"

/** The server's clock in ms with a fraction, for a phone's clock samples while it has no socket (API.md, "Sockets"). */
export const handleClock = apiRoute(z.object({}), async () => json(200, { now: performance.timeOrigin + performance.now() }))

export const Route = createFileRoute("/api/v1/clock")({
  server: {
    handlers: {
      POST: ({ request }) => handleClock(request),
    },
  },
})
