import { verify } from "node:crypto"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { db } from "@/db"
import { messages } from "@/db/schema"
import { enforceRate } from "@/lib/api"
import { LIMITS } from "@/lib/limits"
import { handleSendMessage } from "@/routes/api/v1/messages/send"
import { advanceClock, apiRequest, call, randomId, randomIp, sealed } from "@/tests/api"
import { fakeFcm, pushToken } from "@/tests/fcm"

const MINUTE_MS = 60 * 1000

const UNREGISTERED = {
  status: 404,
  body: {
    error: {
      code: 404,
      message: "Requested entity was not found.",
      status: "NOT_FOUND",
      details: [{ "@type": "type.googleapis.com/google.firebase.fcm.v1.FcmError", errorCode: "UNREGISTERED" }],
    },
  },
}

/** The iPhone's part of every wake-up; until when Apple keeps it is asked on its own. */
const IPHONE_ALERT = {
  headers: { "apns-priority": "10", "apns-expiration": expect.stringMatching(/^\d+$/), "apns-collapse-id": "kjb" },
  payload: {
    aps: {
      alert: { title: "KJB", body: "Your friends sent something. Open KJB to see it." },
      sound: "default",
      "mutable-content": 1,
    },
  },
}

let fcm: Awaited<ReturnType<typeof fakeFcm>>

beforeEach(async () => {
  fcm = await fakeFcm()
})

afterEach(async () => {
  await fcm.close()
})

function sendWith(wake: string, kind = "card", options?: { ip?: string; mailbox?: string }) {
  return call(handleSendMessage, { mailbox: options?.mailbox ?? randomId(), kind, data: sealed(200), wake }, options)
}

function decoded(part: string) {
  return JSON.parse(Buffer.from(part, "base64url").toString())
}

describe("wake-ups", () => {
  it("wakes an Android phone with an empty high-priority message, kept a day for a card and 10 minutes for a signal", async () => {
    const token = pushToken()
    const card = await sendWith(token, "card")
    const signal = await sendWith(token, "signal")

    expect(card).toMatchObject({ status: 201, body: { id: expect.any(String), wake: "sent" } })
    expect(signal).toMatchObject({ status: 201, body: { wake: "sent" } })
    expect(await db.$count(messages)).toBe(2)
    expect(fcm.sends).toEqual([
      {
        path: "/v1/projects/kjb-test/messages:send",
        authorization: "Bearer access-1",
        body: { message: { token, data: { w: "1" }, android: { priority: "HIGH", ttl: "86400s", collapseKey: "kjb" }, apns: IPHONE_ALERT } },
      },
      {
        path: "/v1/projects/kjb-test/messages:send",
        authorization: "Bearer access-1",
        body: { message: { token, data: { w: "1" }, android: { priority: "HIGH", ttl: "600s", collapseKey: "kjb" }, apns: IPHONE_ALERT } },
      },
    ])
  })

  it("shows an iPhone one alert that names no one and nothing, kept as long, with Android's block as it was", async () => {
    const before = Math.floor(Date.now() / 1000)
    await sendWith(pushToken(), "card")
    await sendWith(pushToken(), "signal")
    const after = Math.ceil(Date.now() / 1000)

    const messages = fcm.sends.map((send) => (send.body as { message: Record<string, unknown> }).message)
    expect(messages.map((message) => message.android)).toEqual([
      { priority: "HIGH", ttl: "86400s", collapseKey: "kjb" },
      { priority: "HIGH", ttl: "600s", collapseKey: "kjb" },
    ])
    // iOS shows the alert itself, as KJB does not run then: the same words whatever came, so Google and Apple learn nothing.
    for (const message of messages)
      expect(message.apns).toEqual(IPHONE_ALERT)
    const kept = messages.map((message) => Number((message.apns as { headers: Record<string, string> }).headers["apns-expiration"]))
    for (const [i, seconds] of [86_400, 600].entries()) {
      expect(kept[i]).toBeGreaterThanOrEqual(before + seconds)
      expect(kept[i]).toBeLessThanOrEqual(after + seconds)
    }
  })

  it("answers KJB 4.6.0, and has Firebase wake its phones, byte for byte as before the iPhone's part", async () => {
    const wake = pushToken()
    const response = await handleSendMessage(apiRequest({ mailbox: randomId(), kind: "card", data: sealed(200), wake }))
    const text = await response.text()
    const { id, sentAt, expiresAt } = JSON.parse(text)

    expect(response.status).toBe(201)
    expect([...response.headers]).toEqual([["cache-control", "no-store"], ["content-type", "application/json"]])
    expect(text).toBe(`{"id":"${id}","sentAt":${sentAt},"expiresAt":${expiresAt},"wake":"sent"}`)
    const { apns: _apns, ...message } = (fcm.sends[0].body as { message: Record<string, unknown> }).message
    expect(JSON.stringify({ message })).toBe(
      `{"message":{"token":"${wake}","data":{"w":"1"},"android":{"priority":"HIGH","ttl":"86400s","collapseKey":"kjb"}}}`,
    )
  })

  it("signs its own RS256 token for the service account, an hour long, and exchanges it at token_uri", async () => {
    const before = Math.floor(Date.now() / 1000)
    await sendWith(pushToken())
    const after = Math.ceil(Date.now() / 1000)

    expect(fcm.tokenRequests).toHaveLength(1)
    const [request] = fcm.tokenRequests
    expect(request.contentType).toBe("application/x-www-form-urlencoded")
    expect([...request.form.keys()]).toEqual(["grant_type", "assertion"])
    expect(request.form.get("grant_type")).toBe("urn:ietf:params:oauth:grant-type:jwt-bearer")
    const [header, claims, signature] = (request.form.get("assertion") ?? "").split(".")
    expect(decoded(header)).toEqual({ alg: "RS256", typ: "JWT" })
    const claimSet = decoded(claims)
    expect(claimSet).toEqual({
      iss: fcm.account.client_email,
      scope: "https://www.googleapis.com/auth/firebase.messaging",
      aud: fcm.account.token_uri,
      iat: expect.any(Number),
      exp: claimSet.iat + 3600,
    })
    expect(claimSet.iat).toBeGreaterThanOrEqual(before)
    expect(claimSet.iat).toBeLessThanOrEqual(after)
    expect(verify("sha256", Buffer.from(`${header}.${claims}`), fcm.publicKey, Buffer.from(signature, "base64url"))).toBe(true)
  })

  it("keeps the access token until 5 minutes before it expires, then fetches a new one", async () => {
    await sendWith(pushToken())
    await sendWith(pushToken())
    advanceClock(3599_000 - 5 * MINUTE_MS - 1000)
    await sendWith(pushToken())
    const kept = fcm.tokenRequests.length
    advanceClock(2000)
    await sendWith(pushToken())

    expect(kept).toBe(1)
    expect(fcm.tokenRequests).toHaveLength(2)
    expect(fcm.sends.map((send) => send.authorization)).toEqual([
      "Bearer access-1",
      "Bearer access-1",
      "Bearer access-1",
      "Bearer access-2",
    ])
  })

  it("keeps using its access token until Google's own expiry when fetching the next one fails", async () => {
    vi.spyOn(console, "error").mockImplementation(() => {})
    await sendWith(pushToken())
    fcm.answer.token = () => ({ status: 503, body: { error: "unavailable" } })
    advanceClock(3599_000 - 60_000)
    const inMargin = await sendWith(pushToken())
    advanceClock(60_000)
    const expired = await sendWith(pushToken())
    vi.mocked(console.error).mockRestore()

    expect(inMargin.body.wake).toBe("sent")
    expect(expired.body.wake).toBe("failed")
    expect(fcm.tokenRequests).toHaveLength(3)
    expect(fcm.sends.map((send) => send.authorization)).toEqual(["Bearer access-1", "Bearer access-1"])
  })

  it("fetches one access token for wake-ups that start at once", async () => {
    const answers = await Promise.all([sendWith(pushToken()), sendWith(pushToken()), sendWith(pushToken())])

    expect(answers.map((answer) => answer.body.wake)).toEqual(["sent", "sent", "sent"])
    expect(fcm.tokenRequests).toHaveLength(1)
  })

  it("answers gone when Firebase says the phone's token is unregistered, still sending the message", async () => {
    fcm.answer.send = () => UNREGISTERED
    const gone = await sendWith(pushToken())
    fcm.answer.send = () => ({ status: 404, body: { error: { code: 404, status: "NOT_FOUND", message: "No project." } } })
    const notFound = await sendWith(pushToken())

    expect(gone).toMatchObject({ status: 201, body: { wake: "gone" } })
    expect(notFound).toMatchObject({ status: 201, body: { wake: "failed" } })
    expect(await db.$count(messages)).toBe(2)
  })

  it("answers failed, still sending the message, when the token exchange or Firebase fails, never logging a token or id", async () => {
    const errors = vi.spyOn(console, "error").mockImplementation(() => {})
    const token = pushToken()
    const mailbox = randomId()
    fcm.answer.token = () => ({ status: 400, body: { error: "invalid_grant" } })
    const refused = await sendWith(token, "card", { mailbox })
    fcm.answer.token = (count) => ({ status: 200, body: { access_token: `access-${count}`, expires_in: 3599 } })
    fcm.answer.send = () => ({ status: 500, body: { error: { code: 500, status: "INTERNAL" } } })
    const broken = await sendWith(token, "card", { mailbox })
    const logged = errors.mock.calls.flat().join(" ")
    errors.mockRestore()

    expect(refused).toMatchObject({ status: 201, body: { wake: "failed" } })
    expect(broken).toMatchObject({ status: 201, body: { wake: "failed" } })
    expect(await db.$count(messages)).toBe(2)
    expect(logged).toContain("500")
    expect(logged).not.toContain(token)
    expect(logged).not.toContain(mailbox)
    expect(logged).not.toContain("access-")
  })

  it("drops its access token when Firebase refuses it, and fetches a new one for the next wake-up", async () => {
    vi.spyOn(console, "error").mockImplementation(() => {})
    fcm.answer.send = (count) => (count === 1 ? { status: 401, body: { error: { code: 401, status: "UNAUTHENTICATED" } } } : { status: 200, body: {} })
    const refused = await sendWith(pushToken())
    const next = await sendWith(pushToken())
    vi.mocked(console.error).mockRestore()

    expect(refused.body.wake).toBe("failed")
    expect(next.body.wake).toBe("sent")
    expect(fcm.sends.map((send) => send.authorization)).toEqual(["Bearer access-1", "Bearer access-2"])
  })

  it("keeps its access token when only Apple's key is refused, and says so in the log", async () => {
    const errors = vi.spyOn(console, "error").mockImplementation(() => {})
    const details = [{ "@type": "type.googleapis.com/google.firebase.fcm.v1.FcmError", errorCode: "THIRD_PARTY_AUTH_ERROR" }]
    fcm.answer.send = (count) => (count === 1 ? { status: 401, body: { error: { code: 401, status: "UNAUTHENTICATED", details } } } : { status: 200, body: {} })
    const iphone = await sendWith(pushToken())
    const android = await sendWith(pushToken())
    const logged = errors.mock.calls.map((line) => line.join(" "))
    errors.mockRestore()

    expect(iphone.body.wake).toBe("failed")
    expect(android.body.wake).toBe("sent")
    expect(fcm.sends.map((send) => send.authorization)).toEqual(["Bearer access-1", "Bearer access-1"])
    expect(logged).toEqual(["huddle: wake-up failed: FCM 401 THIRD_PARTY_AUTH_ERROR"])
  })

  it("skips wake-ups, still sending the message, without FCM_SERVICE_ACCOUNT or with one it cannot read", async () => {
    vi.spyOn(console, "error").mockImplementation(() => {})
    delete process.env.FCM_SERVICE_ACCOUNT
    const missing = await sendWith(pushToken())
    process.env.FCM_SERVICE_ACCOUNT = "not a service account"
    const unreadable = await sendWith(pushToken())
    process.env.FCM_SERVICE_ACCOUNT = Buffer.from(JSON.stringify({ project_id: "kjb-test" })).toString("base64")
    const incomplete = await sendWith(pushToken())
    vi.mocked(console.error).mockRestore()

    expect([missing, unreadable, incomplete].map((answer) => answer.status)).toEqual([201, 201, 201])
    expect([missing, unreadable, incomplete].map((answer) => answer.body.wake)).toEqual(["skipped", "skipped", "skipped"])
    expect(await db.$count(messages)).toBe(3)
    expect(fcm.tokenRequests).toHaveLength(0)
    expect(fcm.sends).toHaveLength(0)
  })

  it("takes the service account as JSON too, not only base64", async () => {
    process.env.FCM_SERVICE_ACCOUNT = JSON.stringify(fcm.account, null, 2)

    expect((await sendWith(pushToken())).body.wake).toBe("sent")
  })

  it("wakes one phone 120 times an hour, then answers failed and still sends the message", async () => {
    const token = pushToken()
    const mailbox = randomId()
    for (let i = 0; i < 120; i++) expect((await sendWith(token, "signal", { mailbox })).body.wake).toBe("sent")
    const over = await sendWith(token, "signal", { mailbox })
    const otherPhone = await sendWith(pushToken(), "signal", { mailbox })
    advanceClock(60 * MINUTE_MS)
    const nextHour = await sendWith(token, "signal", { mailbox })

    expect(over).toMatchObject({ status: 201, body: { wake: "failed" } })
    expect(otherPhone.body.wake).toBe("sent")
    expect(nextHour.body.wake).toBe("sent")
    expect(fcm.sends).toHaveLength(122)
  })

  it("wakes phones 600 times an hour from one address, then answers failed", async () => {
    const ip = randomIp()
    for (let i = 0; i < 600; i++) expect((await sendWith(pushToken(), "signal", { ip })).body.wake).toBe("sent")
    const over = await sendWith(pushToken(), "signal", { ip })
    const otherAddress = await sendWith(pushToken(), "signal")

    expect(over).toMatchObject({ status: 201, body: { wake: "failed" } })
    expect(otherAddress.body.wake).toBe("sent")
  })

  it("counts no wake-up the address's 600 refused against the phone's 120", async () => {
    const ip = randomIp()
    const token = pushToken()
    enforceRate(`pushes-ip:${ip}`, LIMITS.rate.ipPushes, LIMITS.rate.ipPushes.limit)
    for (let i = 0; i < LIMITS.rate.tokenPushes.limit; i++) expect((await sendWith(token, "signal", { ip })).body.wake).toBe("failed")
    const fromAnotherAddress = await sendWith(token, "signal")

    expect(fromAnotherAddress.body.wake).toBe("sent")
  })

  it("answers no wake field for a send without one", async () => {
    const sent = await call(handleSendMessage, { mailbox: randomId(), kind: "card", data: sealed(200) })

    expect(sent.status).toBe(201)
    expect(sent.body).not.toHaveProperty("wake")
    expect(fcm.sends).toHaveLength(0)
  })

  it("refuses a wake-up with a play, a now, a Camp state or a profile, and a token not shaped like Firebase's", async () => {
    const refused = []
    for (const kind of ["play", "now", "camp", "profile"]) refused.push(await sendWith(pushToken(), kind))
    const short = await sendWith("a".repeat(99))
    const long = await sendWith("a".repeat(4097))
    const odd = await sendWith(`${pushToken()}/x`)

    expect(refused.map((answer) => answer.status)).toEqual([400, 400, 400, 400])
    expect(refused[0].body).toEqual({ error: "bad_request", field: "wake" })
    for (const answer of [short, long, odd]) expect(answer).toMatchObject({ status: 400, body: { error: "bad_request", field: "wake" } })
    expect(await db.$count(messages)).toBe(0)
    expect(fcm.sends).toHaveLength(0)
  })
})
