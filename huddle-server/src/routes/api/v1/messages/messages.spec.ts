import { setTimeout as sleep } from "node:timers/promises"
import { describe, expect, it } from "vitest"
import { db, storageKey } from "@/db"
import { messages } from "@/db/schema"
import { enforceRate } from "@/lib/api"
import { LIMITS } from "@/lib/limits"
import { advanceClock, call, randomId, randomIp, sealed } from "@/tests/api"
import { handleDeleteMailboxes } from "../mailboxes/delete"
import { handleAck } from "./ack"
import { handleDeleteMessages } from "./delete"
import { handleInbox } from "./inbox"
import { handleSendMessage } from "./send"

const KIB = 1024
const MIB = 1024 * KIB
const MINUTE_MS = 60 * 1000
const HOUR_MS = 60 * MINUTE_MS
const DAY_MS = 24 * HOUR_MS

type Kind = "card" | "play" | "profile" | "now" | "camp" | "signal"

async function send(mailbox: string, kind: Kind, data = sealed(200), ip?: string) {
  const sent = await call(handleSendMessage, { mailbox, kind, data }, { ip })
  expect(sent.status).toBe(201)
  return { id: sent.body.id as string, data }
}

async function inbox(...mailboxes: Array<string | { mailbox: string; after?: string }>) {
  const asked = mailboxes.map((entry) => (typeof entry === "string" ? { mailbox: entry } : entry))
  const answer = await call(handleInbox, { mailboxes: asked })
  expect(answer.status).toBe(200)
  return answer.body as {
    now: number
    mailboxes: Array<{
      mailbox: string
      messages: Array<{ id: string; kind: Kind; data: string; sentAt: number }>
      more: boolean
    }>
  }
}

/** A read of `mailbox` held up to `wait` ms, and how long it took to answer. */
async function held(mailbox: string, wait: number, options?: { ip?: string; signal?: AbortSignal }) {
  const began = Date.now()
  const answer = await call(handleInbox, { mailboxes: [{ mailbox }], wait }, options)
  return { ...answer, tookMs: Date.now() - began }
}

describe("POST /api/v1/messages/send", () => {
  it("stores a card for 30 days and gives back its id", async () => {
    const before = Date.now()
    const sent = await call(handleSendMessage, { mailbox: randomId(), kind: "card", data: sealed(500) })

    expect(sent.status).toBe(201)
    expect(sent.body.id).toMatch(/^[1-9][0-9]*$/)
    expect(sent.body.sentAt).toBeGreaterThanOrEqual(before)
    expect(sent.body.expiresAt).toBe(sent.body.sentAt + 30 * DAY_MS)
  })

  it("keeps a play for 24 hours", async () => {
    const sent = await call(handleSendMessage, { mailbox: randomId(), kind: "play", data: sealed(100) })

    expect(sent.body.expiresAt).toBe(sent.body.sentAt + DAY_MS)
  })

  it.each([
    ["card", LIMITS.dataBytes.card],
    ["profile", LIMITS.dataBytes.profile],
    ["play", LIMITS.dataBytes.play],
    ["now", LIMITS.dataBytes.now],
    ["camp", 8 * KIB],
    ["signal", 4 * KIB],
  ] as const)("takes a %s up to its size limit and refuses one byte more", async (kind, limit) => {
    const fits = await call(handleSendMessage, { mailbox: randomId(), kind, data: sealed(limit) })
    const tooBig = await call(handleSendMessage, { mailbox: randomId(), kind, data: sealed(limit + 1) })

    expect(fits.status).toBe(201)
    expect(tooBig).toMatchObject({ status: 413, body: { error: "too_large" } })
  })

  it("takes a now with its song's cover, 10 KiB sealed, and refuses one over 12 KiB", async () => {
    // The phone pads a now with a cover to 10 KiB and seals it with 29 bytes more (format, nonce and tag).
    const cover = await call(handleSendMessage, { mailbox: randomId(), kind: "now", data: sealed(10 * KIB + 29) })
    const fits = await call(handleSendMessage, { mailbox: randomId(), kind: "now", data: sealed(12 * KIB) })
    const tooBig = await call(handleSendMessage, { mailbox: randomId(), kind: "now", data: sealed(12 * KIB + 1) })

    expect(cover.status).toBe(201)
    expect(fits.status).toBe(201)
    expect(tooBig).toMatchObject({ status: 413, body: { error: "too_large" } })
  })

  it("refuses an unknown kind and data that is not base64url", async () => {
    const badKind = await call(handleSendMessage, { mailbox: randomId(), kind: "video", data: sealed(10) })
    const badData = await call(handleSendMessage, { mailbox: randomId(), kind: "card", data: "abc+/=" })

    expect(badKind).toMatchObject({ status: 400, body: { error: "bad_request", field: "kind" } })
    expect(badData).toMatchObject({ status: 400, body: { error: "bad_request", field: "data" } })
  })

  it("stores only the hash of the mailbox id", async () => {
    const mailbox = randomId()
    await send(mailbox, "card")

    const rows = await db.select().from(messages)

    expect(rows).toHaveLength(1)
    expect(JSON.stringify(rows)).not.toContain(mailbox)
  })

  it("refuses a card when the mailbox already holds 200 cards and profiles", async () => {
    const mailbox = randomId()
    for (let i = 0; i < LIMITS.mailboxMessages - 1; i++) await send(mailbox, "card", sealed(20))
    await send(mailbox, "profile", sealed(20))

    const full = await call(handleSendMessage, { mailbox, kind: "card", data: sealed(20) })
    const play = await call(handleSendMessage, { mailbox, kind: "play", data: sealed(20) })

    expect(full).toMatchObject({ status: 409, body: { error: "mailbox_full" } })
    expect(play.status).toBe(201)
  })

  it("refuses a card when the mailbox already holds 4 MiB", async () => {
    const mailbox = randomId()
    const cardsToFill = LIMITS.mailboxBytes / LIMITS.dataBytes.card
    for (let i = 0; i < cardsToFill; i++) await send(mailbox, "card", sealed(LIMITS.dataBytes.card))

    const full = await call(handleSendMessage, { mailbox, kind: "card", data: sealed(1) })

    expect(full).toMatchObject({ status: 409, body: { error: "mailbox_full" } })
  })

  it("replaces an unread profile with the newer one", async () => {
    const mailbox = randomId()
    await send(mailbox, "profile", sealed(50))
    const newer = await send(mailbox, "profile", sealed(50))

    const answer = await inbox(mailbox)

    expect(answer.mailboxes[0].messages.map((message) => message.data)).toEqual([newer.data])
  })

  it("keeps one profile when two arrive at once", async () => {
    const mailbox = randomId()

    await Promise.all([send(mailbox, "profile", sealed(50)), send(mailbox, "profile", sealed(50))])

    expect(await db.$count(messages)).toBe(1)
  })

  it("never lets sends at once take a mailbox past 200 cards and profiles", async () => {
    const mailbox = randomId()
    for (let i = 0; i < LIMITS.mailboxMessages - 2; i++) await send(mailbox, "card", sealed(20))

    const answers = await Promise.all(
      Array.from({ length: 6 }, () => call(handleSendMessage, { mailbox, kind: "card", data: sealed(20) })),
    )

    expect(answers.map((answer) => answer.status).sort()).toEqual([201, 201, 409, 409, 409, 409])
    expect(await db.$count(messages)).toBe(LIMITS.mailboxMessages)
  })

  it("keeps only the newest 500 plays in a mailbox", async () => {
    const mailbox = randomId()
    const sentIds: string[] = []
    while (sentIds.length < LIMITS.mailboxPlays + 1) {
      const batch = Math.min(LIMITS.rate.mailboxSends.limit, LIMITS.mailboxPlays + 1 - sentIds.length)
      for (let i = 0; i < batch; i++) sentIds.push((await send(mailbox, "play", sealed(20))).id)
      advanceClock(HOUR_MS)
    }

    const received: string[] = []
    let more = true
    while (more) {
      const page = (await inbox({ mailbox, after: received.at(-1) })).mailboxes[0]
      received.push(...page.messages.map((message) => message.id))
      more = page.more
    }

    expect(received).toEqual(sentIds.slice(1))
  })

  it("allows 240 sends an hour into one mailbox", async () => {
    const mailbox = randomId()
    for (let i = 0; i < LIMITS.rate.mailboxSends.limit; i++) await send(mailbox, "play", sealed(20))

    const refused = await call(handleSendMessage, { mailbox, kind: "play", data: sealed(20) })
    const otherMailbox = await call(handleSendMessage, { mailbox: randomId(), kind: "play", data: sealed(20) })

    expect(refused).toMatchObject({ status: 429, body: { error: "rate_limited" } })
    expect(Number(refused.headers.get("Retry-After"))).toBeGreaterThan(0)
    expect(otherMailbox.status).toBe(201)
  })

  it("keeps only the newest now in a mailbox, 10 minutes at most, and never counts it against the room", async () => {
    const mailbox = randomId()
    const first = await call(handleSendMessage, { mailbox, kind: "now", data: sealed(100) })
    const newer = await send(mailbox, "now")

    expect(first.status).toBe(201)
    expect(first.body.expiresAt).toBe(first.body.sentAt + 10 * MINUTE_MS)
    expect(await db.$count(messages)).toBe(1)
    expect((await inbox(mailbox)).mailboxes[0].messages.map((message) => [message.id, message.kind])).toEqual([[newer.id, "now"]])

    await send(mailbox, "now")
    for (let i = 0; i < LIMITS.mailboxMessages; i++) await send(mailbox, "card", sealed(20))
    const full = await call(handleSendMessage, { mailbox, kind: "card", data: sealed(20) })
    const stillNow = await call(handleSendMessage, { mailbox, kind: "now", data: sealed(20) })

    expect(full).toMatchObject({ status: 409, body: { error: "mailbox_full" } })
    expect(stillNow.status).toBe(201)
  })

  it("allows 1,200 nows an hour into one mailbox, apart from the 240 sends of the other kinds", async () => {
    const mailbox = randomId()
    enforceRate(`sends:${storageKey(mailbox)}`, LIMITS.rate.mailboxSends, LIMITS.rate.mailboxSends.limit)
    const play = await call(handleSendMessage, { mailbox, kind: "play", data: sealed(20) })
    const now = await call(handleSendMessage, { mailbox, kind: "now", data: sealed(20) })
    // That now and all but one of the hour's others spent: one more goes, the next waits.
    enforceRate(`nows:${storageKey(mailbox)}`, LIMITS.rate.mailboxNows, LIMITS.rate.mailboxNows.limit - 2)
    const last = await call(handleSendMessage, { mailbox, kind: "now", data: sealed(20) })
    const over = await call(handleSendMessage, { mailbox, kind: "now", data: sealed(20) })

    expect(play.status).toBe(429)
    expect(now.status).toBe(201)
    expect(last.status).toBe(201)
    expect(over).toMatchObject({ status: 429, body: { error: "rate_limited" } })
  })

  it("keeps only the newest camp state in a mailbox, 10 minutes at most, and hands it to every read", async () => {
    const mailbox = randomId()
    const first = await call(handleSendMessage, { mailbox, kind: "camp", data: sealed(4_125) })
    const newer = await send(mailbox, "camp")

    expect(first.status).toBe(201)
    expect(first.body.expiresAt).toBe(first.body.sentAt + 10 * MINUTE_MS)
    expect(await db.$count(messages)).toBe(1)
    expect((await inbox(mailbox)).mailboxes[0].messages.map((message) => message.id)).toEqual([newer.id])
    expect((await inbox(mailbox)).mailboxes[0].messages.map((message) => message.id)).toEqual([newer.id])
  })

  it("keeps each signal 12 hours until acknowledged", async () => {
    const mailbox = randomId()
    const first = await call(handleSendMessage, { mailbox, kind: "signal", data: sealed(1_053) })
    const second = await send(mailbox, "signal")

    expect(first.body.expiresAt).toBe(first.body.sentAt + 12 * HOUR_MS)
    expect((await inbox(mailbox)).mailboxes[0].messages.map((message) => message.id)).toEqual([first.body.id, second.id])
    expect((await inbox(mailbox)).mailboxes[0].messages.map((message) => message.id)).toEqual([first.body.id, second.id])
  })

  it("never counts camp states or signals against a mailbox's room", async () => {
    const mailbox = randomId()
    for (let i = 0; i < LIMITS.mailboxMessages; i++) await send(mailbox, "card", sealed(20))

    const full = await call(handleSendMessage, { mailbox, kind: "card", data: sealed(20) })
    const camp = await call(handleSendMessage, { mailbox, kind: "camp", data: sealed(20) })
    const signal = await call(handleSendMessage, { mailbox, kind: "signal", data: sealed(20) })

    expect(full).toMatchObject({ status: 409, body: { error: "mailbox_full" } })
    expect(camp.status).toBe(201)
    expect(signal.status).toBe(201)
  })

  it("allows 1,200 camp states and 600 signals an hour into one mailbox, each in a window of its own", async () => {
    const mailbox = randomId()
    enforceRate(`sends:${storageKey(mailbox)}`, LIMITS.rate.mailboxSends, LIMITS.rate.mailboxSends.limit)
    enforceRate(`nows:${storageKey(mailbox)}`, LIMITS.rate.mailboxNows, LIMITS.rate.mailboxNows.limit)
    enforceRate(`camps:${storageKey(mailbox)}`, LIMITS.rate.mailboxCamps, 1_199)
    enforceRate(`signals:${storageKey(mailbox)}`, LIMITS.rate.mailboxSignals, 599)
    const camp = await call(handleSendMessage, { mailbox, kind: "camp", data: sealed(20) })
    const signal = await call(handleSendMessage, { mailbox, kind: "signal", data: sealed(20) })
    const campOver = await call(handleSendMessage, { mailbox, kind: "camp", data: sealed(20) })
    const signalOver = await call(handleSendMessage, { mailbox, kind: "signal", data: sealed(20) })

    expect(LIMITS.rate.mailboxCamps).toEqual({ limit: 1_200, windowMs: HOUR_MS })
    expect(LIMITS.rate.mailboxSignals).toEqual({ limit: 600, windowMs: HOUR_MS })
    expect(camp.status).toBe(201)
    expect(signal.status).toBe(201)
    expect(campOver).toMatchObject({ status: 429, body: { error: "rate_limited" } })
    expect(signalOver).toMatchObject({ status: 429, body: { error: "rate_limited" } })
  })

  it("takes a busy hour and a heavy day from 10 phones on one address, each song's cover going to 9 friends in a now of its own", async () => {
    const ip = randomIp()
    // hd4's sizing (28 MiB in a busy hour, 200 MiB in a heavy day with 8 hours of music) and the covers on top: a new
    // song every 2.5 minutes on each phone, its cover 5 s on in a now of its own, 10,269 bytes sealed.
    const coversAnHour = 10 * 9 * 24 * 10_269

    expect(() => enforceRate(`bytes:${ip}`, LIMITS.rate.ipBytes, 28 * MIB + coversAnHour)).not.toThrow()
    expect(() => enforceRate(`bytes-day:${ip}`, LIMITS.rate.ipBytesDay, 200 * MIB + 8 * coversAnHour)).not.toThrow()
    expect((await call(handleSendMessage, { mailbox: randomId(), kind: "now", data: sealed(10_269) }, { ip })).status).toBe(201)
  })

  it("takes a heavy day of cards from 10 phones on one address, each sharing 30 a day with all 9 friends", () => {
    const ip = randomIp()
    // Most cards hold one song (padded to 1 KiB, 1,053 bytes sealed), some a few (4 KiB, 4,125 sealed), a few a long
    // list (16 KiB, 16,413 sealed); and a 3-hour Camp's song-file cards, 60 songs to 9 members, on top.
    const heavyDay = 10 * 30 * 9 * (0.85 * 1_053 + 0.1 * 4_125 + 0.05 * 16_413) + 60 * 9 * 1_053

    expect(() => enforceRate(`card-bytes:${ip}`, LIMITS.rate.ipCardBytes, Math.ceil(heavyDay))).not.toThrow()
  })

  it("allows 9 MiB of cards and profiles a day from one address, whatever mailboxes they go to", async () => {
    const ip = randomIp()
    const cardsInBudget = (9 * MIB) / LIMITS.dataBytes.card
    for (let i = 0; i < cardsInBudget; i++) await send(randomId(), "card", sealed(LIMITS.dataBytes.card), ip)

    const card = await call(handleSendMessage, { mailbox: randomId(), kind: "card", data: sealed(1) }, { ip })
    const profile = await call(handleSendMessage, { mailbox: randomId(), kind: "profile", data: sealed(20) }, { ip })
    const play = await call(handleSendMessage, { mailbox: randomId(), kind: "play", data: sealed(20) }, { ip })
    advanceClock(DAY_MS)
    const nextDay = await call(handleSendMessage, { mailbox: randomId(), kind: "card", data: sealed(1) }, { ip })

    expect(card).toMatchObject({ status: 429, body: { error: "rate_limited" } })
    expect(Number(card.headers.get("Retry-After"))).toBeGreaterThan(DAY_MS / 1000 - HOUR_MS / 1000)
    expect(profile).toMatchObject({ status: 429, body: { error: "rate_limited" } })
    expect(play.status).toBe(201)
    expect(nextDay.status).toBe(201)
  })

  it("counts no card a full mailbox refused in the address's 9 MiB a day, as the phone tries it again at each sync", async () => {
    const ip = randomIp()
    const full = randomId()
    for (let i = 0; i < LIMITS.mailboxBytes / LIMITS.dataBytes.card; i++) await send(full, "card", sealed(LIMITS.dataBytes.card))
    const answers = []
    for (let i = 0; i <= (9 * MIB) / LIMITS.dataBytes.card; i++) {
      answers.push((await call(handleSendMessage, { mailbox: full, kind: "card", data: sealed(LIMITS.dataBytes.card) }, { ip })).status)
    }

    const other = await call(handleSendMessage, { mailbox: randomId(), kind: "card", data: sealed(LIMITS.dataBytes.card) }, { ip })

    expect(answers).toEqual(Array(answers.length).fill(409))
    expect(other.status).toBe(201)
  })

  it("counts no card a full mailbox refused in the mailbox's sends or the address's data, as the phone tries it again at each sync", async () => {
    const ip = randomIp()
    const full = randomId()
    for (let i = 0; i < LIMITS.mailboxBytes / LIMITS.dataBytes.card; i++) await send(full, "card", sealed(LIMITS.dataBytes.card))
    // All but one card's and one play's worth of the address's hour and day spent already.
    const left = LIMITS.dataBytes.card + LIMITS.dataBytes.play
    enforceRate(`bytes:${ip}`, LIMITS.rate.ipBytes, LIMITS.rate.ipBytes.limit - left)
    enforceRate(`bytes-day:${ip}`, LIMITS.rate.ipBytesDay, LIMITS.rate.ipBytesDay.limit - left)
    const answers = []
    for (let i = 0; i < LIMITS.rate.mailboxSends.limit; i++) {
      answers.push((await call(handleSendMessage, { mailbox: full, kind: "card", data: sealed(LIMITS.dataBytes.card) }, { ip })).status)
    }

    const play = await call(handleSendMessage, { mailbox: full, kind: "play", data: sealed(LIMITS.dataBytes.play) }, { ip })
    const other = await call(handleSendMessage, { mailbox: randomId(), kind: "card", data: sealed(LIMITS.dataBytes.card) }, { ip })

    expect(answers).toEqual(Array(answers.length).fill(409))
    expect(play.status).toBe(201)
    expect(other.status).toBe(201)
  })

  it("allows 26 MiB of plays and apart 16 MiB of Camp signals a day from one address, whatever mailboxes they go to, so two addresses cannot fill the store", async () => {
    const ip = randomIp()
    // All but one play's and one signal's worth of each day spent already.
    enforceRate(`play-bytes:${ip}`, LIMITS.rate.ipPlayBytes, LIMITS.rate.ipPlayBytes.limit - LIMITS.dataBytes.play)
    enforceRate(`signal-bytes:${ip}`, LIMITS.rate.ipSignalBytes, LIMITS.rate.ipSignalBytes.limit - LIMITS.dataBytes.signal)
    await send(randomId(), "play", sealed(LIMITS.dataBytes.play), ip)
    await send(randomId(), "signal", sealed(LIMITS.dataBytes.signal), ip)

    const play = await call(handleSendMessage, { mailbox: randomId(), kind: "play", data: sealed(20) }, { ip })
    const signal = await call(handleSendMessage, { mailbox: randomId(), kind: "signal", data: sealed(20) }, { ip })
    const card = await call(handleSendMessage, { mailbox: randomId(), kind: "card", data: sealed(20) }, { ip })
    const now = await call(handleSendMessage, { mailbox: randomId(), kind: "now", data: sealed(20) }, { ip })
    advanceClock(DAY_MS)
    const nextDay = await call(handleSendMessage, { mailbox: randomId(), kind: "play", data: sealed(20) }, { ip })
    // Stored as base64url (4/3): cards and profiles 30 days, so 31 days' windows; plays and signals two.
    const caps = LIMITS.rate
    const twoAddressesHold = 2 * (31 * caps.ipCardBytes.limit + 2 * caps.ipPlayBytes.limit + 2 * caps.ipSignalBytes.limit) * (4 / 3)

    expect([caps.ipCardBytes.limit, caps.ipPlayBytes.limit, caps.ipSignalBytes.limit]).toEqual([9 * MIB, 26 * MIB, 16 * MIB])
    expect(play).toMatchObject({ status: 429, body: { error: "rate_limited" } })
    expect(Number(play.headers.get("Retry-After"))).toBeGreaterThan(DAY_MS / 1000 - HOUR_MS / 1000)
    expect(signal).toMatchObject({ status: 429, body: { error: "rate_limited" } })
    expect(card.status).toBe(201)
    expect(now.status).toBe(201)
    expect(nextDay.status).toBe(201)
    expect(twoAddressesHold).toBeLessThan(LIMITS.storeMbDefault * MIB)
  })

  it("counts each card, play and signal at least 1 KiB on its address's day, so one-byte ones cannot fill the database", async () => {
    const ip = randomIp()
    enforceRate(`card-bytes:${ip}`, LIMITS.rate.ipCardBytes, LIMITS.rate.ipCardBytes.limit - LIMITS.storedMinBytes)
    enforceRate(`play-bytes:${ip}`, LIMITS.rate.ipPlayBytes, LIMITS.rate.ipPlayBytes.limit - LIMITS.storedMinBytes)
    enforceRate(`signal-bytes:${ip}`, LIMITS.rate.ipSignalBytes, LIMITS.rate.ipSignalBytes.limit - LIMITS.storedMinBytes)
    const answers = []
    for (const kind of ["card", "play", "signal"] as const) {
      for (let i = 0; i < 2; i++) answers.push((await call(handleSendMessage, { mailbox: randomId(), kind, data: "aa" }, { ip })).status)
    }

    expect(LIMITS.storedMinBytes).toBe(KIB)
    expect(answers).toEqual([201, 429, 201, 429, 201, 429])
  })

  it("takes a heavy day of plays and an 8-hour Camp's signals from 10 phones on one address, each with 30 % to spare", () => {
    // 8 hours of music, a song every 2.5 minutes, each play (1 KiB padded, 1,053 bytes sealed) to 9 friends; and an 8-hour
    // Camp of 160 songs: the host's 5 signals a song to each of 9 members, and each member's 2 a song, a tenth of them an
    // ADD of several songs (4 KiB, 4,029 sealed). Every one is over the 1 KiB a stored message counts at least.
    const plays = 10 * 192 * 9 * 1_053
    const signals = 160 * 9 * 5 * 1_053 + 9 * 160 * 2 * (0.9 * 1_053 + 0.1 * 4_029)

    expect(plays).toBeLessThan(0.7 * LIMITS.rate.ipPlayBytes.limit)
    expect(signals).toBeLessThan(0.7 * LIMITS.rate.ipSignalBytes.limit)
  })

  it("keeps 256 MiB for nows and Camp states: more than one address can send them, and a hundred times every friend's", () => {
    // One address's most: a fixed hour window's edge, stored as base64url (4/3). Every friend: 10 phones, each with 9
    // friends' mailboxes, each holding one now and one Camp state at most.
    const oneAddress = 2 * LIMITS.rate.ipBytes.limit * (4 / 3)
    const everyFriend = 10 * 9 * (LIMITS.dataBytes.now + LIMITS.dataBytes.camp) * (4 / 3)

    expect(LIMITS.briefStoreMb * MIB).toBe(256 * MIB)
    expect(oneAddress).toBeLessThan(LIMITS.briefStoreMb * MIB)
    expect(100 * everyFriend).toBeLessThan(LIMITS.briefStoreMb * MIB)
  })

  it("allows 64 MiB of data an hour from one address", async () => {
    const ip = randomIp()
    // All but two cards' worth of the hour spent already, as some 5,000 earlier nows with covers would have.
    expect(() => enforceRate(`bytes:${ip}`, LIMITS.rate.ipBytes, 64 * MIB - 2 * LIMITS.dataBytes.card)).not.toThrow()
    await send(randomId(), "card", sealed(LIMITS.dataBytes.card), ip)
    await send(randomId(), "card", sealed(LIMITS.dataBytes.card), ip)

    const refused = await call(handleSendMessage, { mailbox: randomId(), kind: "card", data: sealed(1) }, { ip })

    expect(refused).toMatchObject({ status: 429, body: { error: "rate_limited" } })
  })

  it("allows 640 MiB of data a day from one address", async () => {
    const ip = randomIp()
    // All but two cards' worth of the day spent already, as some 10,000 earlier cards would have.
    expect(() => enforceRate(`bytes-day:${ip}`, LIMITS.rate.ipBytesDay, 640 * MIB - 2 * LIMITS.dataBytes.card)).not.toThrow()
    await send(randomId(), "card", sealed(LIMITS.dataBytes.card), ip)
    await send(randomId(), "card", sealed(LIMITS.dataBytes.card), ip)

    advanceClock(HOUR_MS)
    const card = await call(handleSendMessage, { mailbox: randomId(), kind: "card", data: sealed(1) }, { ip })
    const play = await call(handleSendMessage, { mailbox: randomId(), kind: "play", data: sealed(20) }, { ip })
    advanceClock(DAY_MS)
    const nextDay = await call(handleSendMessage, { mailbox: randomId(), kind: "card", data: sealed(1) }, { ip })

    expect(card).toMatchObject({ status: 429, body: { error: "rate_limited" } })
    expect(Number(card.headers.get("Retry-After"))).toBeGreaterThan(HOUR_MS / 1000)
    expect(play.status).toBe(429)
    expect(nextDay.status).toBe(201)
  })
})

describe("POST /api/v1/messages/inbox", () => {
  it("returns waiting messages oldest first, with the server clock", async () => {
    const mailbox = randomId()
    const card = await send(mailbox, "card")
    const profile = await send(mailbox, "profile")

    const answer = await inbox(mailbox)

    expect(answer.now).toBeTypeOf("number")
    expect(answer.mailboxes).toEqual([
      {
        mailbox,
        messages: [
          { id: card.id, kind: "card", data: card.data, sentAt: expect.any(Number) },
          { id: profile.id, kind: "profile", data: profile.data, sentAt: expect.any(Number) },
        ],
        more: false,
      },
    ])
  })

  it("gives nothing for a wrong mailbox id", async () => {
    const mailbox = randomId()
    await send(mailbox, "card")
    await send(mailbox, "play")

    const answer = await inbox(randomId())

    expect(answer.mailboxes[0].messages).toEqual([])
    expect(answer.mailboxes[0].more).toBe(false)
  })

  it("answers several mailboxes in the order asked", async () => {
    const first = randomId()
    const second = randomId()
    await send(second, "card")

    const answer = await inbox(first, second)

    expect(answer.mailboxes.map((entry) => [entry.mailbox, entry.messages.length])).toEqual([
      [first, 0],
      [second, 1],
    ])
  })

  it("returns only messages after the cursor", async () => {
    const mailbox = randomId()
    const first = await send(mailbox, "card")
    const second = await send(mailbox, "card")
    const third = await send(mailbox, "card")

    const answer = await inbox({ mailbox, after: first.id })

    expect(answer.mailboxes[0].messages.map((message) => message.id)).toEqual([second.id, third.id])
  })

  it("keeps a play until an ack or, for a phone that acks no plays, a later read's after covers it, and a card until ack", async () => {
    const mailbox = randomId()
    const play = await send(mailbox, "play")
    const card = await send(mailbox, "card")

    const first = await inbox(mailbox)
    const again = await inbox(mailbox)
    await inbox({ mailbox, after: play.id })
    const covered = await inbox(mailbox)
    const later = await send(mailbox, "play")
    await call(handleAck, { acks: [{ mailbox, upTo: later.id }] })
    const acked = await inbox(mailbox)

    expect(first.mailboxes[0].messages.map((message) => message.kind)).toEqual(["play", "card"])
    expect(again.mailboxes[0].messages.map((message) => message.id)).toEqual([play.id, card.id])
    expect(covered.mailboxes[0].messages.map((message) => message.id)).toEqual([card.id])
    expect(acked.mailboxes[0].messages).toEqual([])
  })

  it("keeps the plays a phone that acks plays read through each page's after until its ack, and takes other acks as a phone that does not", async () => {
    const mailbox = randomId()
    const play = await send(mailbox, "play")
    const next = await send(mailbox, "play")
    const legacy = randomId()
    const old = await send(legacy, "play")

    // HuddleClient asks the next page after the last id of the one before, before Huddle kept it.
    const paged = await call(handleInbox, { mailboxes: [{ mailbox, after: play.id }], acks: ["plays"] })
    const kept = await inbox(mailbox)
    await call(handleAck, { acks: [{ mailbox, upTo: next.id }] })
    const acked = await inbox(mailbox)
    const other = await call(handleInbox, { mailboxes: [{ mailbox: legacy, after: old.id }], acks: "plays" })

    expect(paged.status).toBe(200)
    expect(kept.mailboxes[0].messages.map((message) => message.id)).toEqual([play.id, next.id])
    expect(acked.mailboxes[0].messages).toEqual([])
    expect(other.status).toBe(200)
    expect((await inbox(legacy)).mailboxes[0].messages).toEqual([])
  })

  it("pages at 100 messages per mailbox", async () => {
    const mailbox = randomId()
    for (let i = 0; i < LIMITS.inboxMessagesPerMailbox + 5; i++) await send(mailbox, "card", sealed(10))

    const first = (await inbox(mailbox)).mailboxes[0]
    const last = first.messages.at(-1)?.id
    const rest = (await inbox({ mailbox, after: last })).mailboxes[0]

    expect(first.messages).toHaveLength(LIMITS.inboxMessagesPerMailbox)
    expect(first.more).toBe(true)
    expect(rest.messages).toHaveLength(5)
    expect(rest.more).toBe(false)
  })

  it("stops at about 1 MiB of data per answer", async () => {
    const mailbox = randomId()
    const other = randomId()
    const cardsInBudget = LIMITS.inboxBytes / LIMITS.dataBytes.card
    for (let i = 0; i < cardsInBudget + 2; i++) await send(mailbox, "card", sealed(LIMITS.dataBytes.card))
    await send(other, "card", sealed(10))

    const answer = await inbox(mailbox, other)

    expect(answer.mailboxes[0].messages).toHaveLength(cardsInBudget)
    expect(answer.mailboxes[0].more).toBe(true)
    expect(answer.mailboxes[1]).toMatchObject({ mailbox: other, messages: [], more: true })
  })

  it("says more only where something waits, once the answer is full", async () => {
    const mailbox = randomId()
    const waiting = randomId()
    const empty = randomId()
    const cardsInBudget = LIMITS.inboxBytes / LIMITS.dataBytes.card
    for (let i = 0; i < cardsInBudget; i++) await send(mailbox, "card", sealed(LIMITS.dataBytes.card))
    const card = await send(waiting, "card", sealed(10))

    const answer = await inbox(mailbox, waiting, empty)
    const after = await inbox(mailbox, { mailbox: waiting, after: card.id })

    expect(answer.mailboxes.slice(1).map((entry) => [entry.messages.length, entry.more])).toEqual([
      [0, true],
      [0, false],
    ])
    expect(after.mailboxes[1]).toMatchObject({ messages: [], more: false })
  })

  it("hands every play to each of several calls that overlap, so none goes to a call whose answer never reached the phone", async () => {
    const mailbox = randomId()
    const plays = []
    for (let i = 0; i < 5; i++) plays.push((await send(mailbox, "play", sealed(20))).id)

    const answers = await Promise.all([inbox(mailbox), inbox(mailbox), inbox(mailbox)])

    expect(answers.map((answer) => answer.mailboxes[0].messages.map((message) => message.id))).toEqual([plays, plays, plays])
  })

  it("drops a play after 24 hours and a card after 30 days", async () => {
    const mailbox = randomId()
    await send(mailbox, "play")
    await send(mailbox, "card")

    advanceClock(DAY_MS + 1000)
    const nextDay = await inbox(mailbox)
    advanceClock(29 * DAY_MS)
    const nextMonth = await inbox(mailbox)

    expect(nextDay.mailboxes[0].messages.map((message) => message.kind)).toEqual(["card"])
    expect(nextMonth.mailboxes[0].messages).toEqual([])
  })

  it("drops a camp state after 10 minutes and a signal after 12 hours", async () => {
    const mailbox = randomId()
    await send(mailbox, "camp")
    await send(mailbox, "signal")

    advanceClock(10 * MINUTE_MS + 1000)
    const later = await inbox(mailbox)
    advanceClock(12 * HOUR_MS)
    const nextDay = await inbox(mailbox)

    expect(later.mailboxes[0].messages.map((message) => message.kind)).toEqual(["signal"])
    expect(nextDay.mailboxes[0].messages).toEqual([])
  })

  it("hands the newest now to every read, to a read after it only a newer one, and drops it after 10 minutes", async () => {
    const mailbox = randomId()
    const now = await send(mailbox, "now")

    const first = await inbox(mailbox)
    const second = await inbox(mailbox)
    const past = await inbox({ mailbox, after: now.id })
    const newer = await send(mailbox, "now")
    const next = await inbox({ mailbox, after: now.id })
    advanceClock(10 * MINUTE_MS + 1000)
    const later = await inbox(mailbox)

    expect(first.mailboxes[0].messages.map((message) => message.id)).toEqual([now.id])
    expect(second.mailboxes[0].messages.map((message) => message.id)).toEqual([now.id])
    expect(past.mailboxes[0].messages).toEqual([])
    expect(next.mailboxes[0].messages.map((message) => message.id)).toEqual([newer.id])
    expect(later.mailboxes[0].messages).toEqual([])
  })

  it("holds a read whose cursor is past the newest now, and answers it with the next now", async () => {
    const mailbox = randomId()
    const seen = await send(mailbox, "now")
    let answered = false
    const reading = (async () => {
      const began = Date.now()
      const answer = await call(handleInbox, { mailboxes: [{ mailbox, after: seen.id }], wait: 5_000 })
      answered = true
      return { ...answer, tookMs: Date.now() - began }
    })()
    await sleep(300)
    const heldPastIt = !answered
    const newer = await send(mailbox, "now")
    const answer = await reading

    expect(heldPastIt).toBe(true)
    expect(answer.tookMs).toBeLessThan(2_000)
    expect(answer.body.mailboxes[0].messages.map((message: { id: string }) => message.id)).toEqual([newer.id])
  })

  it("holds a read with wait until a message lands in one of its mailboxes, then answers with it", async () => {
    const mailbox = randomId()
    const other = randomId()
    let answered = false
    const reading = (async () => {
      const began = Date.now()
      const answer = await call(handleInbox, { mailboxes: [{ mailbox: other }, { mailbox }], wait: 5_000 })
      answered = true
      return { ...answer, tookMs: Date.now() - began }
    })()
    await sleep(300)
    const heldWhileEmpty = !answered
    const landed = await send(mailbox, "now")
    const answer = await reading

    expect(heldWhileEmpty).toBe(true)
    expect(answer.status).toBe(200)
    expect(answer.tookMs).toBeLessThan(2_000)
    expect(answer.body.mailboxes.map((entry: { messages: unknown[] }) => entry.messages.length)).toEqual([0, 1])
    expect(answer.body.mailboxes[1].messages[0].id).toBe(landed.id)
  })

  it("answers a held read at once when something waits already, and a read without wait at once, as before", async () => {
    const mailbox = randomId()
    await send(mailbox, "card")

    const waiting = await held(mailbox, 5_000)
    const before = Date.now()
    const plain = await call(handleInbox, { mailboxes: [{ mailbox: randomId() }] })

    expect(waiting.tookMs).toBeLessThan(1_000)
    expect(waiting.body.mailboxes[0].messages).toHaveLength(1)
    expect(plain.body.mailboxes[0].messages).toEqual([])
    expect(Date.now() - before).toBeLessThan(1_000)
  })

  it("answers a held read with nothing once its wait is up, a longer wait cut to the server's own", async () => {
    const empty = await held(randomId(), 400)
    const longest = LIMITS.inboxWaitMs
    LIMITS.inboxWaitMs = 300
    try {
      const cut = await held(randomId(), 60_000)

      expect(cut.tookMs).toBeGreaterThanOrEqual(280)
      expect(cut.tookMs).toBeLessThan(2_000)
    } finally {
      LIMITS.inboxWaitMs = longest
    }
    expect(empty.status).toBe(200)
    expect(empty.tookMs).toBeGreaterThanOrEqual(380)
    expect(empty.tookMs).toBeLessThan(1_500)
    expect(empty.body.mailboxes[0]).toMatchObject({ messages: [], more: false })
  })

  it("lets a held read go when its phone goes, and holds only so many at once, answering the rest at once", async () => {
    const cap = LIMITS.inboxWaiters
    LIMITS.inboxWaiters = 1
    try {
      const gone = new AbortController()
      const first = held(randomId(), 10_000, { signal: gone.signal })
      await sleep(200)
      const over = await held(randomId(), 5_000)
      gone.abort()
      const left = Date.now()
      await first
      const after = await held(randomId(), 400)

      expect(over.tookMs).toBeLessThan(1_000)
      expect(Date.now() - left).toBeLessThan(1_500)
      expect(after.tookMs).toBeGreaterThanOrEqual(380)
    } finally {
      LIMITS.inboxWaiters = cap
    }
  })

  it("holds only so many reads at once from one address, answering its others at once", async () => {
    const most = LIMITS.inboxWaitersPerIp
    LIMITS.inboxWaitersPerIp = 2
    try {
      const ip = randomIp()
      const parked = [held(randomId(), 1_500, { ip }), held(randomId(), 1_500, { ip })]
      await sleep(200)
      const over = await held(randomId(), 1_500, { ip })
      const other = await held(randomId(), 400)
      const answers = await Promise.all(parked)

      expect(over.tookMs).toBeLessThan(1_000)
      expect(other.tookMs).toBeGreaterThanOrEqual(380)
      expect(answers.every((answer) => answer.tookMs >= 1_400)).toBe(true)
      expect((await held(randomId(), 400, { ip })).tookMs).toBeGreaterThanOrEqual(380)
    } finally {
      LIMITS.inboxWaitersPerIp = most
    }
  })

  it("reads nothing for a phone already gone, so its plays wait for its next read", async () => {
    const mailbox = randomId()
    const play = await send(mailbox, "play")
    const gone = new AbortController()
    gone.abort()

    const answer = await call(handleInbox, { mailboxes: [{ mailbox }], wait: 5_000 }, { signal: gone.signal })
    const next = await inbox(mailbox)

    expect(answer.body.mailboxes[0].messages).toEqual([])
    expect(next.mailboxes[0].messages.map((message) => message.id)).toEqual([play.id])
  })

  it("counts held reads in their own window per address, and past it answers at once", async () => {
    const ip = randomIp()
    enforceRate(`waits:${ip}`, LIMITS.rate.inboxWaits, LIMITS.rate.inboxWaits.limit)

    const spent = await held(randomId(), 400, { ip })
    const other = await held(randomId(), 400)

    expect(spent.status).toBe(200)
    expect(spent.tookMs).toBeLessThan(300)
    expect(other.tookMs).toBeGreaterThanOrEqual(380)
  })

  it("refuses more than 64 mailboxes, the same mailbox twice, and a bad cursor", async () => {
    const tooMany = await call(handleInbox, {
      mailboxes: Array.from({ length: LIMITS.inboxMailboxes + 1 }, () => ({ mailbox: randomId() })),
    })
    const mailbox = randomId()
    const twice = await call(handleInbox, { mailboxes: [{ mailbox }, { mailbox }] })
    const badCursor = await call(handleInbox, { mailboxes: [{ mailbox, after: "12a" }] })

    expect(tooMany).toMatchObject({ status: 400, body: { error: "bad_request", field: "mailboxes" } })
    expect(twice).toMatchObject({ status: 400, body: { error: "bad_request", field: "mailboxes" } })
    expect(badCursor).toMatchObject({ status: 400, body: { error: "bad_request", field: "mailboxes.0.after" } })
  })
})

describe("POST /api/v1/messages/ack", () => {
  it("deletes up to and including the cursor, in several mailboxes at once", async () => {
    const first = randomId()
    const second = randomId()
    await send(first, "card")
    const b = await send(first, "card")
    const c = await send(first, "card")
    const d = await send(second, "profile")

    const acked = await call(handleAck, {
      acks: [
        { mailbox: first, upTo: b.id },
        { mailbox: second, upTo: d.id },
      ],
    })
    const again = await call(handleAck, { acks: [{ mailbox: first, upTo: b.id }] })
    const answer = await inbox(first, second)

    expect(acked).toMatchObject({ status: 200, body: { deleted: 3 } })
    expect(again.body).toEqual({ deleted: 0 })
    expect(answer.mailboxes[0].messages.map((message) => message.id)).toEqual([c.id])
    expect(answer.mailboxes[1].messages).toEqual([])
  })

  it("never deletes a now: it stays the newest until a newer one or its 10 minutes", async () => {
    const mailbox = randomId()
    const now = await send(mailbox, "now")
    const card = await send(mailbox, "card")

    const acked = await call(handleAck, { acks: [{ mailbox, upTo: card.id }] })
    const answer = await inbox(mailbox)

    expect(acked.body).toEqual({ deleted: 1 })
    expect(answer.mailboxes[0].messages.map((message) => message.id)).toEqual([now.id])
  })

  it("never deletes a camp state, and deletes a signal like a card", async () => {
    const mailbox = randomId()
    const camp = await send(mailbox, "camp")
    const signal = await send(mailbox, "signal")

    const acked = await call(handleAck, { acks: [{ mailbox, upTo: signal.id }] })
    const answer = await inbox(mailbox)

    expect(acked.body).toEqual({ deleted: 1 })
    expect(answer.mailboxes[0].messages.map((message) => message.id)).toEqual([camp.id])
  })

  it("deletes nothing through a wrong mailbox id", async () => {
    const mailbox = randomId()
    const card = await send(mailbox, "card")

    const acked = await call(handleAck, { acks: [{ mailbox: randomId(), upTo: card.id }] })

    expect(acked.body).toEqual({ deleted: 0 })
    expect((await inbox(mailbox)).mailboxes[0].messages).toHaveLength(1)
  })
})

describe("POST /api/v1/messages/delete", () => {
  it("lets the sender take back a card the friend has not acknowledged", async () => {
    const mailbox = randomId()
    const card = await send(mailbox, "card")

    const wrongMailbox = await call(handleDeleteMessages, { mailbox: randomId(), ids: [card.id] })
    const undone = await call(handleDeleteMessages, { mailbox, ids: [card.id] })
    const again = await call(handleDeleteMessages, { mailbox, ids: [card.id] })

    expect(wrongMailbox.body).toEqual({ deleted: 0 })
    expect(undone).toMatchObject({ status: 200, body: { deleted: 1 } })
    expect(again.body).toEqual({ deleted: 0 })
    expect((await inbox(mailbox)).mailboxes[0].messages).toEqual([])
  })

  it("refuses an empty list and more than 100 ids", async () => {
    const empty = await call(handleDeleteMessages, { mailbox: randomId(), ids: [] })
    const tooMany = await call(handleDeleteMessages, {
      mailbox: randomId(),
      ids: Array.from({ length: LIMITS.deleteIds + 1 }, (_, i) => String(i + 1)),
    })

    expect(empty).toMatchObject({ status: 400, body: { field: "ids" } })
    expect(tooMany).toMatchObject({ status: 400, body: { field: "ids" } })
  })
})

describe("POST /api/v1/mailboxes/delete", () => {
  it("empties both directions of a friendship", async () => {
    const toFriend = randomId()
    const fromFriend = randomId()
    const keep = randomId()
    await send(toFriend, "card")
    await send(toFriend, "play")
    await send(fromFriend, "profile")
    await send(keep, "card")

    const dropped = await call(handleDeleteMailboxes, { mailboxes: [toFriend, fromFriend] })
    const answer = await inbox(toFriend, fromFriend, keep)

    expect(dropped).toMatchObject({ status: 200, body: { deleted: 3 } })
    expect(answer.mailboxes.map((entry) => entry.messages.length)).toEqual([0, 0, 1])
  })
})
