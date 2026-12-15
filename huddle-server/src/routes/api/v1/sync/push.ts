import { createFileRoute } from "@tanstack/react-router"
import { pushItems, signedInDevice, syncStoreIsFull } from "@/data-access/sync"
import { ApiError, clientIp, enforceRates, errorResponse, json, readBody } from "@/lib/api"
import { LIMITS } from "@/lib/limits"

/**
 * A push: a binary body (API.md, "Sync"), the device's token in `Authorization: Bearer`, and in `X-Sync-Seq` the seq it
 * has pulled to, which must be the account's.
 */
export async function handleSyncPush(request: Request) {
  try {
    const ip = clientIp(request)
    const device = await signedInDevice(request.headers.get("authorization")?.match(/^Bearer (\S+)$/)?.[1])
    const pulledTo = request.headers.get("x-sync-seq") ?? ""
    if (!/^(0|[1-9][0-9]{0,14})$/.test(pulledTo)) throw new ApiError(400, "bad_request")
    const body = await readBody(request, "application/octet-stream", LIMITS.syncBodyBytes)

    const items: Parameters<typeof pushItems>[2] = []
    let head = Buffer.alloc(0)
    try {
      const count = body.readUInt32BE(0)
      if (count > LIMITS.syncPushItems) throw new ApiError(413, "too_large")
      let at = 4
      for (let left = count; left > 0; left--) {
        const length = body.readUInt32BE(at + 37)
        if (length > LIMITS.syncItemBytes) throw new ApiError(413, "too_large")
        const keyVersion = body.readUInt32BE(at + 17)
        // `key_version` is a Postgres integer. The 16 bytes after it are `replaces`, for v2's key rotation: v1 takes
        // only zeros, so v2 can give them meaning.
        if (keyVersion > 0x7fffffff || body.subarray(at + 21, at + 37).some((byte) => byte !== 0)) throw new ApiError(400, "bad_request")
        items.push({ id: body.subarray(at, at + 16), kind: body[at + 16], keyVersion, sealed: body.subarray(at + 41, at + 41 + length) })
        at += 41 + length
      }
      const headLength = body.readUInt32BE(at)
      if (headLength > LIMITS.syncHeadBytes) throw new ApiError(413, "too_large")
      head = body.subarray(at + 4, at + 4 + headLength)
      if (count === 0 || headLength === 0 || at + 4 + headLength !== body.length || new Set(items.map((entry) => entry.id.toString("hex"))).size !== count) {
        throw new ApiError(400, "bad_request")
      }
    } catch (error) {
      // A length that runs past the body.
      throw error instanceof ApiError ? error : new ApiError(400, "bad_request")
    }

    // Counted in all windows or none, and given back when nothing is stored, as Huddle's sends are.
    const giveBack = enforceRates([
      { key: `sync-pushes:${device.lineageId}`, rule: LIMITS.rate.syncPushes, cost: 1 },
      { key: `sync-push-bytes:${device.lineageId}`, rule: LIMITS.rate.syncPushBytesDay, cost: body.length },
      { key: `sync-bytes:${ip}`, rule: LIMITS.rate.syncBytes, cost: body.length },
      { key: `sync-bytes-day:${ip}`, rule: LIMITS.rate.syncBytesDay, cost: body.length },
    ])
    try {
      if (await syncStoreIsFull()) throw new ApiError(507, "storage_full")
      const pushed = await pushItems(device, Number(pulledTo), items, head)
      if (pushed.outcome === "pull_first") throw new ApiError(409, "pull_first")
      if (pushed.outcome === "key_changed") throw new ApiError(409, "key_changed")
      if (pushed.outcome === "account_full") throw new ApiError(413, "account_full")
      return json(200, { seqs: pushed.seqs })
    } catch (error) {
      giveBack()
      throw error
    }
  } catch (error) {
    return errorResponse(error)
  }
}

export const Route = createFileRoute("/api/v1/sync/push")({
  server: {
    handlers: {
      POST: ({ request }) => handleSyncPush(request),
    },
  },
})
