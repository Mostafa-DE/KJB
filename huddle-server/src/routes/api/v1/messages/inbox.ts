import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { deleteReadPlays, listen, readInbox } from "@/data-access/messages"
import { ApiError, apiRoute, eachMailboxOnce, enforceRate, idSchema, json, messageIdSchema } from "@/lib/api"
import { LIMITS } from "@/lib/limits"

export const inboxSchema = z.object({
  mailboxes: z
    .array(z.object({ mailbox: idSchema, after: messageIdSchema.optional() }))
    .min(1)
    .max(LIMITS.inboxMailboxes)
    .refine(eachMailboxOnce),
  wait: z.number().int().min(0).optional(),
  // The kinds this phone acks besides cards: `["plays"]` from the KJB after 4.6.0. Anything else reads as none, never a
  // bad request (D12).
  acks: z.array(z.string()).optional().catch(undefined),
})

/**
 * Reads the asked mailboxes. With `wait` (ms) and nothing waiting, the read is held until a message is sent into one of
 * them, `wait` passes (`LIMITS.inboxWaitMs` at most) or the phone goes; then read again and answered. Without it, the
 * read is answered at once, as before.
 */
export const handleInbox = apiRoute(
  inboxSchema,
  async ({ mailboxes, wait = 0, acks }, ip, signal) => {
    const until = Date.now() + Math.min(wait, LIMITS.inboxWaitMs)
    let holds = wait > 0
    try {
      if (holds) enforceRate(`waits:${ip}`, LIMITS.rate.inboxWaits)
    } catch (error) {
      if (!(error instanceof ApiError) || error.status !== 429) throw error
      // Past its own window: answered at once, as without `wait`.
      holds = false
    }
    let landed = false
    let wake = () => {}
    // Listening starts before the first read, so a message sent while it runs ends the wait too. Null past the caps of
    // held reads: answered at once.
    const stop = holds
      ? listen(
          ip,
          mailboxes.map((entry) => entry.mailbox),
          () => {
            landed = true
            wake()
          },
        )
      : null
    try {
      // A phone that acks plays asks the next page after the last id of the one before, before it kept it: only its ack
      // lets them go.
      if (acks?.includes("plays") !== true) await deleteReadPlays(mailboxes)
      for (;;) {
        // A phone already gone gets nothing read.
        if (signal.aborted) {
          return json(200, { now: Date.now(), mailboxes: mailboxes.map(({ mailbox }) => ({ mailbox, messages: [], more: false })) })
        }
        const now = new Date()
        const read = await readInbox(mailboxes, now)
        const left = until - Date.now()
        if (!stop || left <= 0 || read.some((entry) => entry.messages.length > 0 || entry.more)) {
          return json(200, { now: now.getTime(), mailboxes: read })
        }
        // Woken by a send, the time up or the phone gone.
        if (!landed) {
          await new Promise<void>((resolve) => {
            const timer = setTimeout(done, left)
            signal.addEventListener("abort", done)
            wake = done
            function done() {
              clearTimeout(timer)
              signal.removeEventListener("abort", done)
              resolve()
            }
          })
        }
        landed = false
      }
    } finally {
      stop?.()
    }
  },
)

export const Route = createFileRoute("/api/v1/messages/inbox")({
  server: {
    handlers: {
      POST: ({ request }) => handleInbox(request),
    },
  },
})
