import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { completePull, PULLED_FRAME_BYTES, readItems, signedInDevice } from "@/data-access/sync"
import { apiRoute, enforceRates, idSchema } from "@/lib/api"
import { LIMITS } from "@/lib/limits"

/**
 * A binary answer of the account's items (API.md, "Sync"), counted in the account's and the address's daily pull
 * windows.
 */
export async function pullAnswer(device: Awaited<ReturnType<typeof signedInDevice>>, wanted: Parameters<typeof readItems>[1], ip: string) {
  const read = await readItems(device.accountId, wanted)
  const top = Buffer.alloc(13)
  top.writeBigUInt64BE(BigInt(read.next))
  top[8] = read.more ? 1 : 0
  top.writeUInt32BE(read.items.length, 9)
  const headLength = Buffer.alloc(4)
  headLength.writeUInt32BE(read.head.length)
  const answer = Buffer.concat([
    top,
    ...read.items.flatMap((entry) => {
      const frame = Buffer.alloc(PULLED_FRAME_BYTES)
      entry.itemId.copy(frame)
      frame[16] = entry.kindCode
      frame.writeUInt32BE(entry.keyVersion, 17)
      frame.writeBigUInt64BE(BigInt(entry.seq), 21)
      frame.writeBigUInt64BE(BigInt(entry.updatedAt.getTime()), 29)
      if (entry.deviceId) Buffer.from(entry.deviceId, "base64url").copy(frame, 37)
      frame.writeUInt32BE(entry.blob.length, 53)
      return [frame, entry.blob]
    }),
    headLength,
    read.head,
  ])
  enforceRates([
    { key: `sync-pull:${device.accountId}`, rule: LIMITS.rate.syncAccountPullDay, cost: answer.length },
    { key: `sync-pull-day:${ip}`, rule: LIMITS.rate.syncPullDay, cost: answer.length },
  ])
  return { more: read.more, next: read.next, response: new Response(answer, { headers: { "Content-Type": "application/octet-stream", "Cache-Control": "no-store" } }) }
}

/** The account's items after a seq, paged at 1 MiB; the last page (`more` 0) counts as this device's completed pull. */
export const handleSyncPull = apiRoute(z.object({ token: idSchema, after: z.number().int().min(0) }), async ({ token, after }, ip) => {
  const device = await signedInDevice(token)
  const pulled = await pullAnswer(device, { after }, ip)
  if (!pulled.more) await completePull(device, pulled.next)
  return pulled.response
})

export const Route = createFileRoute("/api/v1/sync/pull")({
  server: {
    handlers: {
      POST: ({ request }) => handleSyncPull(request),
    },
  },
})
