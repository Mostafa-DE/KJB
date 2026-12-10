import { describe, expect, it } from "vitest"
import { db, storageKey } from "@/db"
import { invites } from "@/db/schema"
import { enforceRate } from "@/lib/api"
import { LIMITS } from "@/lib/limits"
import { advanceClock, call, randomId, randomIp, sealed } from "@/tests/api"
import { handleAcceptInvite } from "./accept"
import { handleCancelInvite } from "./cancel"
import { handleCreateInvite } from "./create"
import { handleDeleteInvite } from "./delete"
import { handleInviteStatus } from "./status"

const DAY_MS = 24 * 60 * 60 * 1000

async function createdInvite() {
  const ids = { invite: randomId(), owner: randomId() }
  const created = await call(handleCreateInvite, ids)
  expect(created.status).toBe(201)
  return ids
}

describe("POST /api/v1/invites/create", () => {
  it("creates a waiting invite that expires in 7 days", async () => {
    const before = Date.now()
    const created = await call(handleCreateInvite, { invite: randomId(), owner: randomId() })

    expect(created.status).toBe(201)
    expect(created.body.expiresAt).toBeGreaterThanOrEqual(before + 7 * DAY_MS)
    expect(created.body.expiresAt).toBeLessThanOrEqual(Date.now() + 7 * DAY_MS)
  })

  it("refuses an invite id or an owner id already in use", async () => {
    const ids = await createdInvite()

    const sameInvite = await call(handleCreateInvite, { invite: ids.invite, owner: randomId() })
    const sameOwner = await call(handleCreateInvite, { invite: randomId(), owner: ids.owner })

    expect(sameInvite).toMatchObject({ status: 409, body: { error: "invite_exists" } })
    expect(sameOwner).toMatchObject({ status: 409, body: { error: "invite_exists" } })
  })

  it("refuses ids that are not 43 base64url characters", async () => {
    const short = await call(handleCreateInvite, { invite: randomId().slice(1), owner: randomId() })
    const badCharacters = await call(handleCreateInvite, { invite: randomId(), owner: `${randomId().slice(1)}+` })

    expect(short).toMatchObject({ status: 400, body: { error: "bad_request", field: "invite" } })
    expect(badCharacters).toMatchObject({ status: 400, body: { error: "bad_request", field: "owner" } })
  })

  it("refuses the same id as invite and owner, so the link never carries the owner's rights", async () => {
    const id = randomId()

    const created = await call(handleCreateInvite, { invite: id, owner: id })

    expect(created).toMatchObject({ status: 400, body: { error: "bad_request", field: "owner" } })
  })

  it("stores only hashes of the ids", async () => {
    const ids = await createdInvite()

    const rows = await db.select().from(invites)

    expect(rows).toHaveLength(1)
    expect(JSON.stringify(rows)).not.toContain(ids.invite)
    expect(JSON.stringify(rows)).not.toContain(ids.owner)
  })

  it("allows 60 invites an hour from one address", async () => {
    const ip = randomIp()
    for (let i = 0; i < LIMITS.rate.inviteCreate.limit; i++) {
      const created = await call(handleCreateInvite, { invite: randomId(), owner: randomId() }, { ip })
      expect(created.status).toBe(201)
    }

    const refused = await call(handleCreateInvite, { invite: randomId(), owner: randomId() }, { ip })
    const otherAddress = await call(handleCreateInvite, { invite: randomId(), owner: randomId() })

    expect(refused).toMatchObject({ status: 429, body: { error: "rate_limited" } })
    expect(Number(refused.headers.get("Retry-After"))).toBeGreaterThan(0)
    expect(Number(refused.headers.get("Retry-After"))).toBeLessThanOrEqual(3600)
    expect(otherAddress.status).toBe(201)
  })
})

describe("POST /api/v1/invites/accept", () => {
  it("lets the first friend accept and hands their data to the owner", async () => {
    const ids = await createdInvite()
    const hello = sealed(300)

    const accepted = await call(handleAcceptInvite, { invite: ids.invite, data: hello })
    const status = await call(handleInviteStatus, { owner: ids.owner })

    expect(accepted.status).toBe(200)
    expect(accepted.body.acceptedAt).toBeTypeOf("number")
    expect(status).toMatchObject({
      status: 200,
      body: { state: "accepted", data: hello, acceptedAt: accepted.body.acceptedAt },
    })
  })

  it("accepts only once", async () => {
    const ids = await createdInvite()
    const first = sealed(100)
    await call(handleAcceptInvite, { invite: ids.invite, data: first })

    const second = await call(handleAcceptInvite, { invite: ids.invite, data: sealed(100) })
    const status = await call(handleInviteStatus, { owner: ids.owner })

    expect(second).toMatchObject({ status: 409, body: { error: "already_accepted" } })
    expect(status.body.data).toBe(first)
  })

  it("answers the same accept again with the first acceptedAt, so a lost answer is safe to retry", async () => {
    const ids = await createdInvite()
    const hello = sealed(300)
    const first = await call(handleAcceptInvite, { invite: ids.invite, data: hello })

    advanceClock(60 * 1000)
    const again = await call(handleAcceptInvite, { invite: ids.invite, data: hello })
    const other = await call(handleAcceptInvite, { invite: ids.invite, data: sealed(300) })
    const status = await call(handleInviteStatus, { owner: ids.owner })

    expect(again).toMatchObject({ status: 200, body: { acceptedAt: first.body.acceptedAt } })
    expect(other).toMatchObject({ status: 409, body: { error: "already_accepted" } })
    expect(status.body).toMatchObject({ data: hello, acceptedAt: first.body.acceptedAt })
  })

  it("lets only one of two friends accepting at once win", async () => {
    const ids = await createdInvite()

    const answers = await Promise.all([
      call(handleAcceptInvite, { invite: ids.invite, data: sealed(50) }),
      call(handleAcceptInvite, { invite: ids.invite, data: sealed(50) }),
    ])

    expect(answers.map((answer) => answer.status).sort()).toEqual([200, 409])
  })

  it("does not know an invite nobody created", async () => {
    const accepted = await call(handleAcceptInvite, { invite: randomId(), data: sealed(10) })

    expect(accepted).toMatchObject({ status: 404, body: { error: "not_found" } })
  })

  it("refuses data over 4,096 bytes", async () => {
    const ids = await createdInvite()

    const fits = await call(handleAcceptInvite, { invite: ids.invite, data: sealed(LIMITS.acceptBytes) })
    const other = await createdInvite()
    const tooBig = await call(handleAcceptInvite, { invite: other.invite, data: sealed(LIMITS.acceptBytes + 1) })

    expect(fits.status).toBe(200)
    expect(tooBig).toMatchObject({ status: 413, body: { error: "too_large" } })
  })

  it("allows 60 accepts an hour from one address", async () => {
    const ip = randomIp()
    for (let i = 0; i < LIMITS.rate.inviteAccept.limit; i++) {
      const accepted = await call(handleAcceptInvite, { invite: randomId(), data: sealed(10) }, { ip })
      expect(accepted.status).toBe(404)
    }

    const refused = await call(handleAcceptInvite, { invite: randomId(), data: sealed(10) }, { ip })

    expect(refused).toMatchObject({ status: 429, body: { error: "rate_limited" } })
  })

  it("counts no data an accept refused with 404 or 409 in the address's hour and day, only the try itself", async () => {
    const ip = randomIp()
    const taken = await createdInvite()
    expect((await call(handleAcceptInvite, { invite: taken.invite, data: sealed(10) })).status).toBe(200)
    // All but one answer's worth of the address's hour and day spent already.
    enforceRate(`bytes:${ip}`, LIMITS.rate.ipBytes, LIMITS.rate.ipBytes.limit - LIMITS.acceptBytes)
    enforceRate(`bytes-day:${ip}`, LIMITS.rate.ipBytesDay, LIMITS.rate.ipBytesDay.limit - LIMITS.acceptBytes)

    const unknown = await call(handleAcceptInvite, { invite: randomId(), data: sealed(LIMITS.acceptBytes) }, { ip })
    const used = await call(handleAcceptInvite, { invite: taken.invite, data: sealed(LIMITS.acceptBytes) }, { ip })
    const fresh = await createdInvite()
    const accepted = await call(handleAcceptInvite, { invite: fresh.invite, data: sealed(LIMITS.acceptBytes) }, { ip })

    expect(unknown.status).toBe(404)
    expect(used.status).toBe(409)
    expect(accepted.status).toBe(200)
  })

  it("counts each answer it keeps, at least 1 KiB, in the address's day of cards, which a week's keep fits under", async () => {
    const ip = randomIp()
    enforceRate(`card-bytes:${ip}`, LIMITS.rate.ipCardBytes, LIMITS.rate.ipCardBytes.limit - LIMITS.storedMinBytes)
    const first = await createdInvite()
    const second = await createdInvite()

    const kept = await call(handleAcceptInvite, { invite: first.invite, data: "aa" }, { ip })
    const over = await call(handleAcceptInvite, { invite: second.invite, data: "aa" }, { ip })

    expect(kept.status).toBe(200)
    expect(over).toMatchObject({ status: 429, body: { error: "rate_limited" } })
  })

  it("gives back what a retried accept took, as its answer is kept already", async () => {
    const ip = randomIp()
    enforceRate(`card-bytes:${ip}`, LIMITS.rate.ipCardBytes, LIMITS.rate.ipCardBytes.limit - 2 * LIMITS.storedMinBytes)
    const first = await createdInvite()
    const second = await createdInvite()

    const kept = await call(handleAcceptInvite, { invite: first.invite, data: "aa" }, { ip })
    const retried = await call(handleAcceptInvite, { invite: first.invite, data: "aa" }, { ip })
    const next = await call(handleAcceptInvite, { invite: second.invite, data: "aa" }, { ip })

    expect([kept.status, retried.status, next.status]).toEqual([200, 200, 200])
  })

  it("counts no try for the same accept again, so a phone that resends a Camp join at each sync is never refused", async () => {
    const ip = randomIp()
    const ids = await createdInvite()
    const hello = sealed(300)
    for (let i = 0; i <= LIMITS.rate.inviteAccept.limit; i++) {
      expect((await call(handleAcceptInvite, { invite: ids.invite, data: hello }, { ip })).status).toBe(200)
    }

    const another = await call(handleAcceptInvite, { invite: randomId(), data: sealed(10) }, { ip })

    expect(another.status).toBe(404)
  })

  it("refuses an invite that waited more than 7 days", async () => {
    const ids = await createdInvite()

    advanceClock(7 * DAY_MS + 1000)
    const accepted = await call(handleAcceptInvite, { invite: ids.invite, data: sealed(10) })
    const status = await call(handleInviteStatus, { owner: ids.owner })

    expect(accepted).toMatchObject({ status: 404, body: { error: "not_found" } })
    expect(status).toMatchObject({ status: 404, body: { error: "not_found" } })
  })

  it("answers 409 used, not 404, to a new accept of an invite whose owner read the join, until its expiry", async () => {
    const ids = await createdInvite()
    const accepted = await call(handleAcceptInvite, { invite: ids.invite, data: sealed(300) })
    await call(handleInviteStatus, { owner: ids.owner })
    await call(handleDeleteInvite, { owner: ids.owner })

    advanceClock(6 * DAY_MS)
    const reopened = await call(handleAcceptInvite, { invite: ids.invite, data: sealed(300) })
    const status = await call(handleInviteStatus, { owner: ids.owner })
    advanceClock(DAY_MS + 1000)
    const ended = await call(handleAcceptInvite, { invite: ids.invite, data: sealed(300) })

    expect(accepted.status).toBe(200)
    expect(reopened).toMatchObject({ status: 409, body: { error: "used" } })
    expect(status).toMatchObject({ status: 404, body: { error: "not_found" } })
    expect(ended).toMatchObject({ status: 404, body: { error: "not_found" } })
  })

  it("still answers the same accept with the first acceptedAt once the owner read it, so a lost answer is safe to retry", async () => {
    const ids = await createdInvite()
    const hello = sealed(300)
    const first = await call(handleAcceptInvite, { invite: ids.invite, data: hello })
    await call(handleDeleteInvite, { owner: ids.owner })

    advanceClock(60 * 1000)
    const again = await call(handleAcceptInvite, { invite: ids.invite, data: hello })

    expect(again).toMatchObject({ status: 200, body: { acceptedAt: first.body.acceptedAt } })
  })

  it("keeps of a used invite only its hashes and times, never the friend's answer", async () => {
    const ids = await createdInvite()
    const hello = sealed(300)
    const accepted = await call(handleAcceptInvite, { invite: ids.invite, data: hello })

    const deleted = await call(handleDeleteInvite, { owner: ids.owner })
    const again = await call(handleDeleteInvite, { owner: ids.owner })
    const rows = await db.select().from(invites)

    expect(deleted).toMatchObject({ status: 200, body: { deleted: 1 } })
    expect(again).toMatchObject({ status: 200, body: { deleted: 0 } })
    expect(rows).toEqual([
      {
        inviteHash: storageKey(ids.invite),
        ownerHash: storageKey(ids.owner),
        data: null,
        dataHash: storageKey(hello),
        createdAt: expect.any(Date),
        acceptedAt: new Date(accepted.body.acceptedAt),
        expiresAt: new Date(accepted.body.acceptedAt + 7 * DAY_MS),
      },
    ])
    expect(JSON.stringify(rows)).not.toContain(hello)
  })

  it("answers 404 not_found to an invite its owner cancelled before anyone joined", async () => {
    const ids = await createdInvite()
    await call(handleDeleteInvite, { owner: ids.owner })

    const accepted = await call(handleAcceptInvite, { invite: ids.invite, data: sealed(10) })

    expect(accepted).toMatchObject({ status: 404, body: { error: "not_found" } })
    expect(await db.$count(invites)).toBe(0)
  })

  it("answers in the shapes 4.1 and 4.2 phones read", async () => {
    const ids = await createdInvite()
    const hello = sealed(300)
    const waiting = await call(handleInviteStatus, { owner: ids.owner })
    const accepted = await call(handleAcceptInvite, { invite: ids.invite, data: hello })
    const taken = await call(handleAcceptInvite, { invite: ids.invite, data: sealed(300) })
    const status = await call(handleInviteStatus, { owner: ids.owner })
    const deleted = await call(handleDeleteInvite, { owner: ids.owner })
    const used = await call(handleAcceptInvite, { invite: ids.invite, data: sealed(300) })
    const read = await call(handleInviteStatus, { owner: ids.owner })
    const unknown = await call(handleAcceptInvite, { invite: randomId(), data: sealed(10) })

    expect(waiting).toMatchObject({ status: 200, body: { state: "waiting", expiresAt: expect.any(Number) } })
    expect(Object.keys(waiting.body).sort()).toEqual(["expiresAt", "state"])
    expect(accepted).toMatchObject({ status: 200, body: { acceptedAt: expect.any(Number) } })
    expect(Object.keys(accepted.body)).toEqual(["acceptedAt"])
    expect(taken).toEqual(expect.objectContaining({ status: 409, body: { error: "already_accepted" } }))
    expect(status).toEqual(
      expect.objectContaining({
        status: 200,
        body: { state: "accepted", data: hello, acceptedAt: accepted.body.acceptedAt, expiresAt: accepted.body.acceptedAt + 7 * DAY_MS },
      }),
    )
    expect(deleted).toEqual(expect.objectContaining({ status: 200, body: { deleted: 1 } }))
    expect(used).toEqual(expect.objectContaining({ status: 409, body: { error: "used" } }))
    expect(read).toEqual(expect.objectContaining({ status: 404, body: { error: "not_found" } }))
    expect(unknown).toEqual(expect.objectContaining({ status: 404, body: { error: "not_found" } }))
  })

  it("keeps an accepted invite for 7 days after the accept", async () => {
    const ids = await createdInvite()
    advanceClock(6 * DAY_MS)
    await call(handleAcceptInvite, { invite: ids.invite, data: sealed(10) })

    advanceClock(6 * DAY_MS)
    const stillThere = await call(handleInviteStatus, { owner: ids.owner })
    advanceClock(DAY_MS + 1000)
    const gone = await call(handleInviteStatus, { owner: ids.owner })

    expect(stillThere).toMatchObject({ status: 200, body: { state: "accepted" } })
    expect(gone).toMatchObject({ status: 404, body: { error: "not_found" } })
  })
})

describe("POST /api/v1/invites/status", () => {
  it("shows a waiting invite with its expiry", async () => {
    const ids = await createdInvite()

    const status = await call(handleInviteStatus, { owner: ids.owner })

    expect(status.status).toBe(200)
    expect(status.body).toEqual({ state: "waiting", expiresAt: expect.any(Number) })
  })

  it("tells nothing to someone who only knows the link", async () => {
    const ids = await createdInvite()
    await call(handleAcceptInvite, { invite: ids.invite, data: sealed(10) })

    const status = await call(handleInviteStatus, { owner: ids.invite })

    expect(status).toMatchObject({ status: 404, body: { error: "not_found" } })
  })
})

describe("POST /api/v1/invites/delete", () => {
  it("deletes with the owner id only, and is safe to repeat", async () => {
    const ids = await createdInvite()

    const byLinkHolder = await call(handleDeleteInvite, { owner: ids.invite })
    const byOwner = await call(handleDeleteInvite, { owner: ids.owner })
    const again = await call(handleDeleteInvite, { owner: ids.owner })
    const status = await call(handleInviteStatus, { owner: ids.owner })

    expect(byLinkHolder).toMatchObject({ status: 200, body: { deleted: 0 } })
    expect(byOwner).toMatchObject({ status: 200, body: { deleted: 1 } })
    expect(again).toMatchObject({ status: 200, body: { deleted: 0 } })
    expect(status.status).toBe(404)
  })
})

describe("POST /api/v1/invites/cancel", () => {
  it("deletes an invite nobody accepted, after which an accept finds nothing, and says it is gone when asked again", async () => {
    const ids = await createdInvite()

    const byLinkHolder = await call(handleCancelInvite, { owner: ids.invite })
    const cancelled = await call(handleCancelInvite, { owner: ids.owner })
    const again = await call(handleCancelInvite, { owner: ids.owner })
    const accepted = await call(handleAcceptInvite, { invite: ids.invite, data: sealed(300) })

    expect(byLinkHolder).toMatchObject({ status: 200, body: { state: "gone" } })
    expect(cancelled).toMatchObject({ status: 200, body: { state: "cancelled" } })
    expect(again).toMatchObject({ status: 200, body: { state: "gone" } })
    expect(accepted).toMatchObject({ status: 404, body: { error: "not_found" } })
  })

  it("answers an accept that came first with its data, and leaves it for the owner to read", async () => {
    const ids = await createdInvite()
    const hello = sealed(300)
    await call(handleAcceptInvite, { invite: ids.invite, data: hello })

    const cancelled = await call(handleCancelInvite, { owner: ids.owner })
    const status = await call(handleInviteStatus, { owner: ids.owner })
    const retried = await call(handleAcceptInvite, { invite: ids.invite, data: hello })

    expect(cancelled).toEqual(expect.objectContaining({ status: 200, body: { state: "accepted", data: hello } }))
    expect(status).toMatchObject({ status: 200, body: { state: "accepted", data: hello } })
    expect(retried.status).toBe(200)
  })

  it("says used once the owner read the accept, and gone once the invite expired unaccepted", async () => {
    const read = await createdInvite()
    await call(handleAcceptInvite, { invite: read.invite, data: sealed(300) })
    await call(handleDeleteInvite, { owner: read.owner })
    const waited = await createdInvite()

    const used = await call(handleCancelInvite, { owner: read.owner })
    advanceClock(7 * DAY_MS + 1000)
    const expired = await call(handleCancelInvite, { owner: waited.owner })

    expect(used).toMatchObject({ status: 200, body: { state: "used" } })
    expect(expired).toMatchObject({ status: 200, body: { state: "gone" } })
  })
})

// A KJB before 4.7 never calls invites/cancel: its create, accept, status and delete answer as they did before the route.
describe("an app before invites/cancel", () => {
  it("gets the same answers for an invite accepted, retried, read and deleted, and for one deleted before anyone accepted", async () => {
    const ids = await createdInvite()
    const hello = sealed(300)

    const accepted = await call(handleAcceptInvite, { invite: ids.invite, data: hello })
    const retried = await call(handleAcceptInvite, { invite: ids.invite, data: hello })
    const another = await call(handleAcceptInvite, { invite: ids.invite, data: sealed(300) })
    const status = await call(handleInviteStatus, { owner: ids.owner })
    const deleted = await call(handleDeleteInvite, { owner: ids.owner })
    const read = await call(handleInviteStatus, { owner: ids.owner })
    const retriedAfterRead = await call(handleAcceptInvite, { invite: ids.invite, data: hello })
    const anotherAfterRead = await call(handleAcceptInvite, { invite: ids.invite, data: sealed(300) })
    const unaccepted = await createdInvite()
    const cancelled = await call(handleDeleteInvite, { owner: unaccepted.owner })
    const late = await call(handleAcceptInvite, { invite: unaccepted.invite, data: hello })
    const deletedAgain = await call(handleDeleteInvite, { owner: unaccepted.owner })

    const acceptedAt = accepted.body.acceptedAt
    expect(accepted).toMatchObject({ status: 200, body: { acceptedAt: expect.any(Number) } })
    expect(retried).toMatchObject({ status: 200, body: { acceptedAt } })
    expect(another).toMatchObject({ status: 409, body: { error: "already_accepted" } })
    expect(status).toMatchObject({ status: 200, body: { state: "accepted", data: hello, acceptedAt } })
    expect(deleted).toMatchObject({ status: 200, body: { deleted: 1 } })
    expect(read).toMatchObject({ status: 404, body: { error: "not_found" } })
    expect(retriedAfterRead).toMatchObject({ status: 200, body: { acceptedAt } })
    expect(anotherAfterRead).toMatchObject({ status: 409, body: { error: "used" } })
    expect(cancelled).toMatchObject({ status: 200, body: { deleted: 1 } })
    expect(late).toMatchObject({ status: 404, body: { error: "not_found" } })
    expect(deletedAgain).toMatchObject({ status: 200, body: { deleted: 0 } })
  })

  it("is still held to 60 accept tries an hour from one address for invites it does not hold", async () => {
    const ip = randomIp()
    for (let i = 0; i < LIMITS.rate.inviteAccept.limit; i++) {
      expect((await call(handleAcceptInvite, { invite: randomId(), data: sealed(10) }, { ip })).status).toBe(404)
    }

    const refused = await call(handleAcceptInvite, { invite: randomId(), data: sealed(10) }, { ip })

    expect(refused).toMatchObject({ status: 429, body: { error: "rate_limited" } })
  })
})

describe("POST /api/v1/invites/cancel without the owner id", () => {
  it("refuses a body without a well-formed owner, and tells a guessed or link-only id nothing but gone, leaving the invite as it was", async () => {
    const ids = await createdInvite()

    const empty = await call(handleCancelInvite, {})
    const malformed = await call(handleCancelInvite, { owner: "not-an-id" })
    const notJson = await call(handleCancelInvite, "owner", { contentType: "text/plain" })
    const guessed = await call(handleCancelInvite, { owner: randomId() })
    const linkOnly = await call(handleCancelInvite, { owner: ids.invite })
    const status = await call(handleInviteStatus, { owner: ids.owner })

    expect(empty).toEqual(expect.objectContaining({ status: 400, body: { error: "bad_request", field: "owner" } }))
    expect(malformed).toEqual(expect.objectContaining({ status: 400, body: { error: "bad_request", field: "owner" } }))
    expect(notJson).toEqual(expect.objectContaining({ status: 415, body: { error: "unsupported_media_type" } }))
    expect(guessed).toEqual(expect.objectContaining({ status: 200, body: { state: "gone" } }))
    expect(linkOnly).toEqual(expect.objectContaining({ status: 200, body: { state: "gone" } }))
    expect(status).toMatchObject({ status: 200, body: { state: "waiting" } })
  })
})
