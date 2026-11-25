import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { grantFile } from "@/data-access/files"
import { storageKey } from "@/db"
import { ApiError, apiRoute, enforceRate, fileIdSchema, idSchema, json } from "@/lib/api"
import { LIMITS } from "@/lib/limits"

export const handleGrantFile = apiRoute(
  z
    .object({ owner: idSchema, file: fileIdSchema, mailbox: idSchema, token: idSchema })
    .refine(({ owner, token }) => owner !== token, { path: ["token"] }),
  async ({ owner, file, mailbox, token }) => {
    const granted = await grantFile(owner, file, mailbox, token, (size) =>
      enforceRate(`file-bytes:${storageKey(mailbox)}`, LIMITS.rate.mailboxFileBytes, size),
    )
    if (granted.outcome === "gone") throw new ApiError(404, "gone")
    if (granted.outcome === "too_many") throw new ApiError(409, "too_many_recipients")
    return json(200, { expiresAt: granted.expiresAt.getTime() })
  },
)

export const Route = createFileRoute("/api/v1/files/grant")({
  server: {
    handlers: {
      POST: ({ request }) => handleGrantFile(request),
    },
  },
})
