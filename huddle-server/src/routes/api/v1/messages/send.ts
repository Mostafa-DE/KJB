import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { sendMessage } from "@/data-access/messages"
import { storeIsFull } from "@/data-access/store"
import { storageKey } from "@/db"
import { messageKinds } from "@/db/schema"
import { ApiError, apiRoute, dataSchema, dataSize, enforceRate, idSchema, json } from "@/lib/api"
import { LIMITS } from "@/lib/limits"

export const sendSchema = z.object({ mailbox: idSchema, kind: z.enum(messageKinds), data: dataSchema })

/** A send from the HTTP API or a socket's `send` frame (src/lib/sockets.ts): every check, then the send. */
export async function checkedSend({ mailbox, kind, data }: z.output<typeof sendSchema>, ip: string) {
  const size = dataSize(data)
  if (size > LIMITS.dataBytes[kind]) throw new ApiError(413, "too_large")
  // Keyed by the hash, so the rate counters never hold a mailbox id either. Nows (a heartbeat a minute, and each
  // skip), Camp states and signals have windows of their own, so they never use up the one cards, plays and profiles
  // share.
  if (kind === "now") enforceRate(`nows:${storageKey(mailbox)}`, LIMITS.rate.mailboxNows)
  else if (kind === "camp") enforceRate(`camps:${storageKey(mailbox)}`, LIMITS.rate.mailboxCamps)
  else if (kind === "signal") enforceRate(`signals:${storageKey(mailbox)}`, LIMITS.rate.mailboxSignals)
  else enforceRate(`sends:${storageKey(mailbox)}`, LIMITS.rate.mailboxSends)
  enforceRate(`bytes:${ip}`, LIMITS.rate.ipBytes, size)
  enforceRate(`bytes-day:${ip}`, LIMITS.rate.ipBytesDay, size)
  if (await storeIsFull()) throw new ApiError(503, "storage_full")

  const sent = await sendMessage(mailbox, kind, data, size)
  if (sent.outcome === "mailbox_full") throw new ApiError(409, "mailbox_full")
  return sent
}

export const handleSendMessage = apiRoute(sendSchema, async (input, ip) => {
  const sent = await checkedSend(input, ip)
  return json(201, { id: String(sent.id), sentAt: sent.sentAt.getTime(), expiresAt: sent.expiresAt.getTime() })
})

export const Route = createFileRoute("/api/v1/messages/send")({
  server: {
    handlers: {
      POST: ({ request }) => handleSendMessage(request),
    },
  },
})
