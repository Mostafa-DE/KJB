import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { completeFile } from "@/data-access/files"
import { ApiError, apiRoute, fileIdSchema, idSchema, json } from "@/lib/api"

export const handleFileDone = apiRoute(z.object({ owner: idSchema, file: fileIdSchema }), async ({ owner, file }) => {
  const completed = await completeFile(owner, file)
  if (completed.outcome === "gone") throw new ApiError(404, "gone")
  if (completed.outcome === "incomplete") {
    return json(409, { error: "incomplete", missing: completed.missing, urls: completed.urls })
  }
  return json(200, {})
})

export const Route = createFileRoute("/api/v1/files/done")({
  server: {
    handlers: {
      POST: ({ request }) => handleFileDone(request),
    },
  },
})
