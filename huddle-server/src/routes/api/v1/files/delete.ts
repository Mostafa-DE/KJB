import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { deleteOwnedFile } from "@/data-access/files"
import { apiRoute, fileIdSchema, idSchema, json } from "@/lib/api"

export const handleDeleteFile = apiRoute(z.object({ owner: idSchema, file: fileIdSchema }), async ({ owner, file }) =>
  json(200, { deleted: await deleteOwnedFile(owner, file) }),
)

export const Route = createFileRoute("/api/v1/files/delete")({
  server: {
    handlers: {
      POST: ({ request }) => handleDeleteFile(request),
    },
  },
})
