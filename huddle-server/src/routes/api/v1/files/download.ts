import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { downloadFile } from "@/data-access/files"
import { ApiError, apiRoute, enforceRate, fileIdSchema, idSchema, json } from "@/lib/api"
import { LIMITS } from "@/lib/limits"

export const handleDownloadFile = apiRoute(z.object({ file: fileIdSchema, token: idSchema }), async ({ file, token }, ip) => {
  enforceRate(`file-download:${ip}`, LIMITS.rate.fileDownload)
  const download = await downloadFile(file, token)
  if (!download) throw new ApiError(404, "gone")
  return json(200, { ...download, expiresAt: download.expiresAt.getTime() })
})

export const Route = createFileRoute("/api/v1/files/download")({
  server: {
    handlers: {
      POST: ({ request }) => handleDownloadFile(request),
    },
  },
})
