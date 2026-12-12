import { createFileRoute } from "@tanstack/react-router"
import { z } from "zod"
import { acceptInvite } from "@/data-access/invites"
import { storeIsFull } from "@/data-access/store"
import { ApiError, apiRoute, dataSchema, dataSize, enforceRate, enforceRates, idSchema, json } from "@/lib/api"
import { LIMITS } from "@/lib/limits"

export const handleAcceptInvite = apiRoute(
  z.object({ invite: idSchema, data: dataSchema }),
  async ({ invite, data }, ip) => {
    const giveBackTry = enforceRate(`invite-accept:${ip}`, LIMITS.rate.inviteAccept)
    const size = dataSize(data)
    if (size > LIMITS.acceptBytes) throw new ApiError(413, "too_large")
    // All or none, and given back when nothing is stored; the try itself stays counted above, unless it is a retry. An
    // answer is kept 7 days at most, so it counts in the address's day of cards (kept 30), whose bound in the store
    // guard then holds for both.
    const giveBack = enforceRates([
      { key: `bytes:${ip}`, rule: LIMITS.rate.ipBytes, cost: size },
      { key: `bytes-day:${ip}`, rule: LIMITS.rate.ipBytesDay, cost: size },
      { key: `card-bytes:${ip}`, rule: LIMITS.rate.ipCardBytes, cost: Math.max(size, LIMITS.storedMinBytes) },
    ])
    try {
      if (await storeIsFull()) throw new ApiError(503, "storage_full")
      const accepted = await acceptInvite(invite, data)
      if (accepted.outcome === "not_found") throw new ApiError(404, "not_found")
      if (accepted.outcome === "already_accepted") throw new ApiError(409, "already_accepted")
      // 409, not a new status: 4.1 and 4.2 phones read any 409 as taken ("Someone already used this invite").
      if (accepted.outcome === "used") throw new ApiError(409, "used")
      // A retry whose answer was lost keeps nothing new, and a phone resending a Camp join at each sync is not refused.
      if (accepted.again) {
        giveBack()
        giveBackTry()
      }
      return json(200, { acceptedAt: accepted.acceptedAt.getTime() })
    } catch (error) {
      giveBack()
      throw error
    }
  },
)

export const Route = createFileRoute("/api/v1/invites/accept")({
  server: {
    handlers: {
      POST: ({ request }) => handleAcceptInvite(request),
    },
  },
})
