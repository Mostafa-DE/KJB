import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { createFile } from "@/data-access/files"
import { bucketIsFull } from "@/data-access/store"
import { storageKey } from "@/db"
import { ApiError, apiRoute, eachMailboxOnce, enforceRate, enforceRates, idSchema, json } from "@/lib/api"
import { LIMITS } from "@/lib/limits"

export const handleCreateFile = apiRoute(
  z
    .object({
      owner: idSchema,
      size: z.number().int().min(1),
      recipients: z.array(z.object({ mailbox: idSchema, token: idSchema })).min(1).max(LIMITS.fileRecipients),
    })
    // A token is a recipient's right to read: one per recipient, and never the owner's, which also deletes and grants.
    .refine(
      ({ owner, recipients }) =>
        eachMailboxOnce(recipients) && new Set([owner, ...recipients.map(({ token }) => token)]).size === recipients.length + 1,
      { path: ["recipients"] },
    ),
  async ({ owner, size, recipients }, ip) => {
    enforceRate(`file-create:${ip}`, LIMITS.rate.fileCreate)
    if (size > LIMITS.fileBytes) throw new ApiError(413, "too_large")
    if (await bucketIsFull(size)) throw new ApiError(503, "storage_full")
    // The song counts once in each recipient's mailbox and once for the address, or nowhere when one is over. Counted
    // before the file is made, so two creates at once cannot both pass; given back when none is made.
    const giveBack = enforceRates([
      ...recipients.map(({ mailbox }) => ({ key: `file-bytes:${storageKey(mailbox)}`, rule: LIMITS.rate.mailboxFileBytes, cost: size })),
      { key: `file-bytes-ip:${ip}`, rule: LIMITS.rate.ipFileBytes, cost: size },
      { key: `file-bytes-ip-hour:${ip}`, rule: LIMITS.rate.ipFileBytesHour, cost: size },
    ])

    const created = await createFile(owner, size, recipients).catch((error: unknown) => {
      giveBack()
      throw error
    })
    if (!created) {
      giveBack()
      throw new ApiError(409, "file_exists")
    }
    return json(201, { file: created.file, parts: created.parts, expiresAt: created.expiresAt.getTime(), urls: created.urls })
  },
)

export const Route = createFileRoute("/api/v1/files/create")({
  server: {
    handlers: {
      POST: ({ request }) => handleCreateFile(request),
    },
  },
})
