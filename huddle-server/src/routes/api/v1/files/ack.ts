import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { ackFile } from "@/data-access/files"
import { apiRoute, fileIdSchema, idSchema, json } from "@/lib/api"

export const handleAckFile = apiRoute(z.object({ file: fileIdSchema, token: idSchema }), async ({ file, token }) => {
  await ackFile(file, token)
  return json(200, {})
})

export const Route = createFileRoute("/api/v1/files/ack")({
  server: {
    handlers: {
      POST: ({ request }) => handleAckFile(request),
    },
  },
})
