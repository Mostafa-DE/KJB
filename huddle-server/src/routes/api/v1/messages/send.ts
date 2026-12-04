import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { sendMessage } from "@/data-access/messages"
import { storeIsFull } from "@/data-access/store"
import { storageKey } from "@/db"
import { messageKinds } from "@/db/schema"
import { ApiError, apiRoute, dataSchema, dataSize, enforceRates, idSchema, json } from "@/lib/api"
import { LIMITS } from "@/lib/limits"
import { pushTokenSchema, wakePhone } from "@/lib/push"

export const sendSchema = z
  .object({ mailbox: idSchema, kind: z.enum(messageKinds), data: dataSchema, wake: pushTokenSchema.optional() })
  // Only what a phone shows (a card, a Camp invite, a song asked for again) wakes it: Firebase ranks down the high
  // priority of an app whose wake-ups show nothing.
  .refine(({ kind, wake }) => wake === undefined || kind === "card" || kind === "signal", { path: ["wake"] })

/**
 * A send from the HTTP API or a socket's `send` frame (src/lib/sockets.ts): every check, then the send, then with
 * `wake` the friend's phone is woken (src/lib/push.ts).
 */
export async function checkedSend({ mailbox, kind, data, wake }: z.output<typeof sendSchema>, ip: string) {
  const size = dataSize(data)
  if (size > LIMITS.dataBytes[kind]) throw new ApiError(413, "too_large")
  // Keyed by the hash, so the rate counters never hold a mailbox id either. Nows (a heartbeat a minute, and each
  // skip), Camp states and signals have windows of their own, so they never use up the one cards, plays and profiles
  // share.
  const { counter, rule } =
    kind === "now"
      ? { counter: "nows", rule: LIMITS.rate.mailboxNows }
      : kind === "camp"
        ? { counter: "camps", rule: LIMITS.rate.mailboxCamps }
        : kind === "signal"
          ? { counter: "signals", rule: LIMITS.rate.mailboxSignals }
          : { counter: "sends", rule: LIMITS.rate.mailboxSends }
  // Cards and profiles stay 30 days unless read, plays a day and signals 12 hours, so the store's room each takes from
  // one address has a day's cap of its own, whatever mailboxes they go to, each message at least a row's worth. Nows
  // and Camp states replace their own and go in 10 minutes: never refused for the store, and not measured in it.
  // Counted in all windows or none, and a send that stores nothing gives them all back: a phone tries a card a full
  // mailbox refused again at each sync.
  const kept =
    kind === "card" || kind === "profile"
      ? { counter: "card-bytes", rule: LIMITS.rate.ipCardBytes }
      : kind === "play"
        ? { counter: "play-bytes", rule: LIMITS.rate.ipPlayBytes }
        : kind === "signal"
          ? { counter: "signal-bytes", rule: LIMITS.rate.ipSignalBytes }
          : undefined
  const giveBack = enforceRates([
    { key: `${counter}:${storageKey(mailbox)}`, rule, cost: 1 },
    { key: `bytes:${ip}`, rule: LIMITS.rate.ipBytes, cost: size },
    { key: `bytes-day:${ip}`, rule: LIMITS.rate.ipBytesDay, cost: size },
    ...(kept ? [{ key: `${kept.counter}:${ip}`, rule: kept.rule, cost: Math.max(size, LIMITS.storedMinBytes) }] : []),
  ])
  const full =
    kept !== undefined &&
    (await storeIsFull().catch((error: unknown) => {
      giveBack()
      throw error
    }))
  if (full) {
    giveBack()
    throw new ApiError(503, "storage_full")
  }

  const sent = await sendMessage(mailbox, kind, data, size).catch((error: unknown) => {
    giveBack()
    throw error
  })
  if (sent.outcome === "mailbox_full") {
    giveBack()
    throw new ApiError(409, "mailbox_full")
  }
  return { ...sent, wake: wake && (kind === "card" || kind === "signal") ? await wakePhone(wake, kind, mailbox, ip) : undefined }
}

export const handleSendMessage = apiRoute(sendSchema, async (input, ip) => {
  const sent = await checkedSend(input, ip)
  return json(201, { id: String(sent.id), sentAt: sent.sentAt.getTime(), expiresAt: sent.expiresAt.getTime(), wake: sent.wake })
})

export const Route = createFileRoute("/api/v1/messages/send")({
  server: {
    handlers: {
      POST: ({ request }) => handleSendMessage(request),
    },
  },
})
