import { randomBytes } from "node:crypto"
import { once } from "node:events"
import { createServer } from "node:http"
import { type AddressInfo, connect } from "node:net"
import { setTimeout as sleep } from "node:timers/promises"
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest"
import WebSocket from "ws"
import { storageKey } from "@/db"
import { ApiError, enforceRate } from "@/lib/api"
import { LIMITS } from "@/lib/limits"
import { attachSockets, closeSockets } from "@/lib/sockets"
import { handleInbox } from "@/routes/api/v1/messages/inbox"
import { handleSendMessage } from "@/routes/api/v1/messages/send"
import { call, randomId, randomIp, sealed } from "@/tests/api"
import { fakeFcm, pushToken } from "@/tests/fcm"

const KIB = 1024

type Message = { id: string; kind: string; data: string; sentAt: number }

/** Every field a server frame can carry (API.md, "Sockets"). */
type Frame = {
  t: string
  r?: number
  v?: number
  now?: number
  pingMs?: number
  mailbox?: string
  messages?: Message[]
  more?: boolean
  mailboxes?: string[]
  error?: string
  retryAfter?: number
  id?: string
  sentAt?: number
  expiresAt?: number
  deleted?: number
  wake?: string
}

type PhoneOptions = { ip?: string; path?: string; protocol?: string | null; origin?: string; autoPong?: boolean }

let server: ReturnType<typeof createServer>
let base: string

beforeAll(async () => {
  server = createServer()
  attachSockets(server)
  server.listen(0, "127.0.0.1")
  await once(server, "listening")
  base = `ws://127.0.0.1:${(server.address() as AddressInfo).port}`
})

afterAll(async () => {
  server.close()
  await once(server, "close")
})

/** A phone's socket to the server, its frames kept in the order they came. */
function phone({ ip = randomIp(), path = "/ws", protocol = "kjb.huddle.v1", origin, autoPong = true }: PhoneOptions = {}) {
  const socket = new WebSocket(`${base}${path}`, protocol ? [protocol] : [], { headers: { "X-Real-IP": ip }, origin, autoPong })
  const frames: Frame[] = []
  socket.on("message", (data) => frames.push(JSON.parse(String(data))))
  // A refused or dropped socket is checked through `refused` and `closed`.
  socket.on("error", () => {})
  const closed = new Promise<{ code: number; reason: string }>((resolve) => {
    socket.on("close", (code, reason) => resolve({ code, reason: String(reason) }))
  })
  const refused = new Promise<{ status: number; retryAfter?: string; body: string }>((resolve) => {
    socket.on("unexpected-response", (_, response) => {
      let body = ""
      response.on("data", (chunk) => (body += chunk))
      response.on("end", () => resolve({ status: response.statusCode ?? 0, retryAfter: response.headers["retry-after"], body }))
    })
  })
  return {
    socket,
    frames,
    closed,
    refused,
    opened: once(socket, "open"),
    send(frame: object) {
      socket.send(JSON.stringify(frame))
    },
    /** The next frame, within 3 s. */
    async next() {
      for (const until = Date.now() + 3_000; frames.length === 0; await sleep(10)) {
        if (Date.now() > until) throw new Error("no frame came")
      }
      return frames.shift() as Frame
    },
  }
}

type Phone = ReturnType<typeof phone>

/** Says hello for `boxes` (with `acks`, when given), and gives back `ready` and the frames of the replay, up to `synced`. */
async function hello(to: Phone, boxes: Array<string | { mailbox: string; after?: string }>, acks?: unknown) {
  await to.opened
  to.send({ t: "hello", v: 1, app: "test", boxes: boxes.map((box) => (typeof box === "string" ? { mailbox: box } : box)), acks })
  const ready = await to.next()
  const replay = []
  for (let frame = await to.next(); frame.t !== "synced"; frame = await to.next()) replay.push(frame)
  return { ready, replay }
}

async function send(mailbox: string, kind: string, data = sealed(200)) {
  const sent = await call(handleSendMessage, { mailbox, kind, data })
  expect(sent.status).toBe(201)
  return { id: sent.body.id as string, kind, data, sentAt: sent.body.sentAt as number }
}

/** Uses up the rest of `key`'s window. */
function spend(key: string, rule: { limit: number; windowMs: number }) {
  for (;;) {
    try {
      enforceRate(key, rule)
    } catch (error) {
      if (error instanceof ApiError) return
      throw error
    }
  }
}

describe("opening /ws", () => {
  it("opens for a phone asking kjb.huddle.v1 with no Origin, and refuses a browser, another path and another protocol", async () => {
    const opened = phone()
    await opened.opened
    const browser = await phone({ origin: "https://example.test" }).refused
    const otherPath = await phone({ path: "/other" }).refused
    const noProtocol = await phone({ protocol: null }).refused
    const otherProtocol = await phone({ protocol: "kjb.huddle.v2" }).refused
    opened.socket.close()

    expect(opened.socket.protocol).toBe("kjb.huddle.v1")
    expect(browser.status).toBe(403)
    expect(otherPath.status).toBe(404)
    expect(noProtocol.status).toBe(426)
    expect(otherProtocol.status).toBe(426)
    expect(JSON.parse(browser.body)).toEqual({ error: "forbidden" })
  })

  it("counts each open on the address's API calls and on 120 opens per 10 minutes, refusing past either with Retry-After", async () => {
    const ip = randomIp()
    enforceRate(`wsopen:${ip}`, LIMITS.rate.socketOpens, LIMITS.rate.socketOpens.limit - 1)
    const last = phone({ ip })
    await last.opened
    const overOpens = await phone({ ip }).refused
    const busy = randomIp()
    spend(`ip:${busy}`, LIMITS.rate.ip)
    const overCalls = await phone({ ip: busy }).refused
    const counted = randomIp()
    const one = phone({ ip: counted })
    await one.opened
    last.socket.close()
    one.socket.close()

    expect(overOpens.status).toBe(429)
    expect(Number(overOpens.retryAfter)).toBeGreaterThan(0)
    expect(JSON.parse(overOpens.body)).toEqual({ error: "rate_limited" })
    expect(overCalls.status).toBe(429)
    expect(() => enforceRate(`ip:${counted}`, LIMITS.rate.ip, LIMITS.rate.ip.limit)).toThrow(ApiError)
  })

  it("shares the held reads' places, 20 per address, a socket or a held read each, answers 503 past them, and frees its place on close", async () => {
    const most = LIMITS.inboxWaitersPerIp
    LIMITS.inboxWaitersPerIp = 2
    try {
      const ip = randomIp()
      const first = phone({ ip })
      await first.opened
      const holding = call(handleInbox, { mailboxes: [{ mailbox: randomId() }], wait: 1_500 }, { ip })
      await sleep(200)
      const over = await phone({ ip }).refused
      const elsewhere = phone()
      await elsewhere.opened
      await holding
      const second = phone({ ip })
      await second.opened
      const began = Date.now()
      const notHeld = await call(handleInbox, { mailboxes: [{ mailbox: randomId() }], wait: 1_500 }, { ip })
      const notHeldMs = Date.now() - began
      first.socket.close()
      await first.closed
      await sleep(100)
      const again = phone({ ip })
      await again.opened
      for (const open of [elsewhere, second, again]) open.socket.close()

      expect(over.status).toBe(503)
      expect(JSON.parse(over.body)).toEqual({ error: "busy" })
      expect(notHeld.status).toBe(200)
      expect(notHeldMs).toBeLessThan(1_000)
    } finally {
      LIMITS.inboxWaitersPerIp = most
    }
  })

  it("answers 503 past the server's 1,000 places", async () => {
    const most = LIMITS.inboxWaiters
    LIMITS.inboxWaiters = 0
    try {
      expect((await phone().refused).status).toBe(503)
    } finally {
      LIMITS.inboxWaiters = most
    }
  })
})

describe("hello", () => {
  it("answers ready, then each mailbox with news after its cursor, then synced", async () => {
    const cards = randomId()
    const empty = randomId()
    const plays = randomId()
    const seen = await send(cards, "card")
    const card = await send(cards, "card")
    const play = await send(plays, "play")
    const to = phone()

    const { ready, replay } = await hello(to, [{ mailbox: cards, after: seen.id }, empty, plays])
    to.socket.close()

    expect(ready).toEqual({ t: "ready", v: 1, now: expect.any(Number), pingMs: 25_000 })
    expect(replay).toEqual([
      { t: "msgs", mailbox: cards, messages: [{ id: card.id, kind: "card", data: card.data, sentAt: card.sentAt }], more: false, now: expect.any(Number) },
      { t: "msgs", mailbox: plays, messages: [{ id: play.id, kind: "play", data: play.data, sentAt: play.sentAt }], more: false, now: expect.any(Number) },
    ])
  })

  it("names the mailboxes whose news did not fit the 1 MiB answer in a wake, and read brings them", async () => {
    const full = randomId()
    const waiting = randomId()
    const cardsInBudget = LIMITS.inboxBytes / LIMITS.dataBytes.card
    for (let i = 0; i < cardsInBudget + 1; i++) await send(full, "card", sealed(LIMITS.dataBytes.card))
    const card = await send(waiting, "card")
    const to = phone()

    const { replay } = await hello(to, [full, waiting])
    to.send({ t: "read", mailbox: waiting })
    const read = await to.next()
    const last = replay[0].messages?.at(-1)?.id
    to.send({ t: "read", mailbox: full, after: last })
    const rest = await to.next()
    to.socket.close()

    expect(replay.map((frame) => [frame.t, frame.mailbox, frame.messages?.length, frame.more, frame.mailboxes])).toEqual([
      ["msgs", full, cardsInBudget, true, undefined],
      ["wake", undefined, undefined, undefined, [waiting]],
    ])
    expect(read).toMatchObject({ t: "msgs", mailbox: waiting, messages: [{ id: card.id }], more: false })
    expect(rest).toMatchObject({ t: "msgs", mailbox: full, more: false })
    expect(rest.messages).toHaveLength(1)
  })

  it("closes a socket with no hello in time (4401), an unknown version (4426), a frame that is not JSON or bad (4400), and one before hello (4400)", async () => {
    const wait = LIMITS.socketHelloWaitMs
    LIMITS.socketHelloWaitMs = 300
    try {
      const silent = phone()
      const newer = phone()
      const garbled = phone()
      const badId = phone()
      const tooMany = phone()
      const early = phone()
      await Promise.all([silent, newer, garbled, badId, tooMany, early].map((open) => open.opened))
      newer.send({ t: "hello", v: 2, app: "test", boxes: [{ mailbox: randomId() }] })
      garbled.socket.send("not json")
      badId.send({ t: "hello", v: 1, app: "test", boxes: [{ mailbox: "not an id" }] })
      tooMany.send({ t: "hello", v: 1, app: "test", boxes: Array.from({ length: 65 }, () => ({ mailbox: randomId() })) })
      early.send({ t: "clock", r: 1 })

      expect((await silent.closed).code).toBe(4401)
      expect((await newer.closed).code).toBe(4426)
      expect((await garbled.closed).code).toBe(4400)
      expect(await badId.closed).toEqual({ code: 4400, reason: "boxes.0.mailbox" })
      expect((await tooMany.closed).code).toBe(4400)
      expect((await early.closed).code).toBe(4400)
    } finally {
      LIMITS.socketHelloWaitMs = wait
    }
  })

  it("answers a frame of an unknown type with unknown_type and stays open", async () => {
    const to = phone()
    await hello(to, [randomId()])

    to.send({ t: "dance", r: 7 })
    const unknown = await to.next()
    to.send({ t: "clock", r: 8 })
    const clock = await to.next()
    to.socket.close()

    expect(unknown).toEqual({ t: "error", error: "unknown_type" })
    expect(clock).toMatchObject({ t: "clock", r: 8 })
  })
})

describe("news on a socket", () => {
  // No ping comes soon after a push, so no pong lets a play go during a test: only what the test does.
  const afterPush = LIMITS.socketPushPingMs
  beforeEach(() => {
    LIMITS.socketPushPingMs = 60_000
  })
  afterEach(() => {
    LIMITS.socketPushPingMs = afterPush
  })

  it("pushes a message the moment it lands, and then only newer ones", async () => {
    const mailbox = randomId()
    const to = phone()
    await hello(to, [mailbox])

    const began = Date.now()
    const card = await send(mailbox, "card")
    const pushed = await to.next()
    const tookMs = Date.now() - began
    const newer = await send(mailbox, "card")
    const next = await to.next()
    to.socket.close()

    expect(pushed).toEqual({ t: "msgs", mailbox, messages: [{ id: card.id, kind: "card", data: card.data, sentAt: card.sentAt }], more: false, now: expect.any(Number) })
    expect(tookMs).toBeLessThan(1_000)
    expect(next.messages?.map((message) => message.id)).toEqual([newer.id])
  })

  it("hands a play to every reader of its mailbox while the server keeps it: both of its sockets and an inbox read", async () => {
    const mailbox = randomId()
    const one = phone()
    const two = phone()
    await hello(one, [mailbox])
    await hello(two, [mailbox])

    const play = await send(mailbox, "play")
    const pushed = [await one.next(), await two.next()]
    const read = await call(handleInbox, { mailboxes: [{ mailbox }] })
    const handed = [...pushed, ...one.frames, ...two.frames].flatMap((frame) => frame.messages ?? []).map((message) => message.id)
    one.socket.close()
    two.socket.close()

    expect(handed).toEqual([play.id, play.id])
    expect(read.body.mailboxes[0].messages.map((message: Message) => message.id)).toEqual([play.id])
  })

  it("keeps the plays pushed to a phone that never acks them (KJB 4.6.0) until its read or hello after covers them (or its pong, below), pushing each once", async () => {
    const mailbox = randomId()
    const to = phone()
    await hello(to, [mailbox])
    const first = await send(mailbox, "play")
    const pushedFirst = await to.next()
    const kept = await call(handleInbox, { mailboxes: [{ mailbox }] })
    to.send({ t: "read", mailbox, after: first.id })
    const readAnswer = await to.next()
    const afterRead = await call(handleInbox, { mailboxes: [{ mailbox }] })
    const second = await send(mailbox, "play")
    const pushedSecond = await to.next()
    to.socket.close()
    await to.closed
    const again = phone()
    const { replay } = await hello(again, [{ mailbox, after: second.id }])
    const afterHello = await call(handleInbox, { mailboxes: [{ mailbox }] })
    again.socket.close()

    const ids = (messages: Message[] = []) => messages.map((message) => message.id)
    expect(ids(pushedFirst.messages)).toEqual([first.id])
    expect(ids(kept.body.mailboxes[0].messages)).toEqual([first.id])
    expect(ids(readAnswer.messages)).toEqual([])
    expect(ids(afterRead.body.mailboxes[0].messages)).toEqual([])
    expect(ids(pushedSecond.messages)).toEqual([second.id])
    expect(replay.flatMap((frame) => ids(frame.messages))).toEqual([])
    expect(ids(afterHello.body.mailboxes[0].messages)).toEqual([])
  }, 10_000)

  it("hands a play again after a reconnect when the socket it was pushed into no longer reached the phone", async () => {
    // D12: a dead network, the server pushing into the old socket until its ping fails.
    const mailbox = randomId()
    const left = phone()
    await hello(left, [mailbox])
    left.socket.pause()
    const play = await send(mailbox, "play")
    await sleep(300)

    const moved = phone()
    const { replay } = await hello(moved, [mailbox])
    left.socket.terminate()
    moved.socket.close()

    expect(replay.flatMap((frame) => frame.messages ?? []).map((message) => message.id)).toEqual([play.id])
  }, 10_000)

  it("hands a play again to the next read after the phone's cursor when the phone closed its socket as it was pushed", async () => {
    // D12: the phone lets a lingering socket go and sends its close; what crossed the close never reached it.
    const mailbox = randomId()
    const to = phone()
    await hello(to, [mailbox])
    const play = await send(mailbox, "play")
    await to.next()
    to.socket.close(1000)
    await to.closed

    const read = await call(handleInbox, { mailboxes: [{ mailbox }] })

    expect(read.body.mailboxes[0].messages.map((message: Message) => message.id)).toEqual([play.id])
  }, 10_000)

  it("resumes after a reconnect from the phone's cursors, missing nothing and repeating nothing", async () => {
    const mailbox = randomId()
    const first = phone()
    await hello(first, [mailbox])
    await send(mailbox, "card")
    const now = await send(mailbox, "now")
    await sleep(300)
    first.socket.close()
    await first.closed
    const missed = await send(mailbox, "card")
    const newerNow = await send(mailbox, "now")

    const again = phone()
    const { replay } = await hello(again, [{ mailbox, after: now.id }])
    again.socket.close()

    expect(replay.flatMap((frame) => frame.messages ?? []).map((message) => message.id)).toEqual([missed.id, newerNow.id])
  })

  it("takes a new set of mailboxes with boxes, keeping the cursors it knows and replaying the new ones", async () => {
    const kept = randomId()
    const added = randomId()
    const to = phone()
    await hello(to, [kept])
    await send(kept, "card")
    await to.next()
    const waiting = await send(added, "card")

    to.send({ t: "boxes", boxes: [{ mailbox: kept }, { mailbox: added }] })
    const replay = [await to.next(), await to.next()]
    to.send({ t: "boxes", boxes: [{ mailbox: added }] })
    await to.next()
    await send(kept, "card")
    await sleep(300)
    to.socket.close()

    expect(replay).toEqual([expect.objectContaining({ t: "msgs", mailbox: added, messages: [expect.objectContaining({ id: waiting.id })] }), { t: "synced" }])
    expect(to.frames).toEqual([])
  })

  it("keeps reading from the oldest a watched mailbox that has handed nothing yet, whatever after boxes gives", async () => {
    const full = randomId()
    const friend = randomId()
    for (let i = 0; i < LIMITS.inboxBytes / LIMITS.dataBytes.card; i++) await send(full, "card", sealed(LIMITS.dataBytes.card))
    const now = await send(friend, "now")
    const to = phone()
    const { replay } = await hello(to, [full, friend])

    to.send({ t: "boxes", boxes: [{ mailbox: full }, { mailbox: friend, after: now.id }] })
    const frames = []
    for (let frame = await to.next(); frame.t !== "synced"; frame = await to.next()) frames.push(frame)
    to.socket.close()

    expect(replay.at(-1)).toEqual({ t: "wake", mailboxes: [friend] })
    expect(frames.flatMap((frame) => frame.messages ?? []).map((message) => message.id)).toEqual([now.id])
  })
})

describe("plays a phone has", () => {
  // Pings every 150 ms, so a phone's pong comes soon after each push.
  const every = LIMITS.socketPingMs
  const afterPush = LIMITS.socketPushPingMs
  beforeEach(() => {
    LIMITS.socketPingMs = 150
    LIMITS.socketPushPingMs = 50
  })
  afterEach(() => {
    LIMITS.socketPingMs = every
    LIMITS.socketPushPingMs = afterPush
  })

  /** The ids an inbox read without `after` finds in `mailbox`: what the server still keeps. */
  async function kept(mailbox: string) {
    return (await call(handleInbox, { mailboxes: [{ mailbox }] })).body.mailboxes[0].messages.map((message: Message) => message.id)
  }

  /** [kept] once it is empty, or as it is after 3 s: the server answers nothing when a pong's delete is done. */
  async function keptAfterPong(mailbox: string) {
    for (const until = Date.now() + 3_000; ; await sleep(10)) {
      const left = await kept(mailbox)
      if (left.length === 0 || Date.now() > until) return left
    }
  }

  /** [kept] once another phone's play went from its push to its pong's delete: one begun wrongly before this had that long. */
  async function stillKept(mailbox: string) {
    const other = randomId()
    const to = phone()
    await hello(to, [other])
    await send(other, "play")
    await to.next()
    expect(await keptAfterPong(other)).toEqual([])
    to.socket.close()
    return kept(mailbox)
  }

  it("takes a hello with acks as a server before D12 did, so a phone that sends it works with either", async () => {
    const to = phone()
    const { ready } = await hello(to, [randomId()], ["plays"])
    to.socket.close()

    expect(ready.t).toBe("ready")
  })

  it("lets a play pushed to a phone that does not ack plays (KJB 4.6.0) go at its pong to a ping after the push", async () => {
    const mailbox = randomId()
    const to = phone()
    await hello(to, [mailbox])
    await send(mailbox, "play")
    await to.next()
    const left = await keptAfterPong(mailbox)
    to.socket.close()

    expect(left).toEqual([])
  }, 10_000)

  it("keeps a play pushed to a phone that acks plays through its pongs, until its ack", async () => {
    const mailbox = randomId()
    const to = phone()
    let pings = 0
    to.socket.on("ping", () => pings++)
    await hello(to, [mailbox], ["plays"])
    const play = await send(mailbox, "play")
    await to.next()
    // The second from here on was sent after the push, and its pong is read before the clock is asked.
    for (const seen = pings; pings < seen + 2; ) await sleep(10)
    to.send({ t: "clock", r: 0 })
    await to.next()
    const ponged = await stillKept(mailbox)
    to.send({ t: "ack", r: 1, acks: [{ mailbox, upTo: play.id }] })
    await to.next()
    const acked = await kept(mailbox)
    to.socket.close()

    expect(ponged).toEqual([play.id])
    expect(acked).toEqual([])
  }, 10_000)

  it("keeps a play a phone that acks plays has only read, through its read's and its next hello's after, until its ack", async () => {
    const mailbox = randomId()
    const to = phone()
    await hello(to, [mailbox], ["plays"])
    const play = await send(mailbox, "play")
    await to.next()
    // A msgs with more asks the next page at once, after what came: the app may die before Huddle keeps it.
    to.send({ t: "read", mailbox, after: play.id })
    await to.next()
    const read = await kept(mailbox)
    to.socket.close()
    await to.closed
    const again = phone()
    await hello(again, [{ mailbox, after: play.id }], ["plays"])
    const reconnected = await kept(mailbox)
    again.socket.close()

    expect(read).toEqual([play.id])
    expect(reconnected).toEqual([play.id])
  }, 10_000)

  it("lets a play pushed after the last ping to a phone that does not ack plays go at its pong to a ping soon after the push, and keeps it without one", async () => {
    // No regular ping comes during the test: only the one after the push.
    LIMITS.socketPingMs = 60_000
    const answering = randomId()
    const to = phone()
    await hello(to, [answering])
    await send(answering, "play")
    await to.next()
    const silentBox = randomId()
    const silent = phone({ autoPong: false })
    const pinged = once(silent.socket, "ping")
    await hello(silent, [silentBox])
    const unanswered = await send(silentBox, "play")
    await silent.next()
    await pinged
    const left = { answering: await keptAfterPong(answering), silent: await kept(silentBox) }
    to.socket.close()
    silent.socket.terminate()

    expect(left).toEqual({ answering: [], silent: [unanswered.id] })
  }, 10_000)

  it("keeps a play pushed while a ping was out through that ping's pong, until the pong to a ping after the push", async () => {
    LIMITS.socketPingMs = 300
    LIMITS.socketPushPingMs = 100
    const mailbox = randomId()
    const to = phone({ autoPong: false })
    let pings = 0
    to.socket.on("ping", () => pings++)
    await hello(to, [mailbox])
    while (pings < 1) await sleep(10)
    // Pings and frames come in order: those seen as the play comes, one or more, were sent before it.
    let before = 0
    to.socket.once("message", () => (before = pings))
    const play = await send(mailbox, "play")
    await to.next()
    for (let pong = 0; pong < before; pong++) to.socket.pong()
    to.send({ t: "clock", r: 1 })
    await to.next()
    const inFlight = await stillKept(mailbox)
    while (pings === before) await sleep(10)
    to.socket.pong()
    const after = await keptAfterPong(mailbox)
    to.socket.terminate()

    expect(inFlight).toEqual([play.id])
    expect(after).toEqual([])
  }, 10_000)

  it("takes acks missing, empty, of other kinds or not a list of words as a phone that does not ack plays, and stays open", async () => {
    const seen = []
    for (const acks of [undefined, [], ["cards"], "plays", [1], { plays: true }]) {
      const mailbox = randomId()
      const to = phone()
      await hello(to, [mailbox], acks)
      await send(mailbox, "play")
      await to.next()
      seen.push({ acks, left: await keptAfterPong(mailbox), open: to.socket.readyState })
      to.socket.close()
    }

    expect(seen.map(({ left, open }) => ({ left, open }))).toEqual(seen.map(() => ({ left: [], open: WebSocket.OPEN })))
  }, 20_000)

  it("keeps a play pushed as the phone closed, or into a socket it no longer reads, whether it acks plays or not", async () => {
    const left = []
    const pushed = []
    for (const acks of [undefined, ["plays"]]) {
      const closing = randomId()
      // A phone that sent its close answers no ping (OkHttp's, HuddleSocketTest).
      const leaving = phone({ autoPong: false })
      await hello(leaving, [closing], acks)
      const asItClosed = await send(closing, "play")
      await leaving.next()
      leaving.socket.close(1000)
      await leaving.closed
      const dead = randomId()
      const gone = phone()
      await hello(gone, [dead], acks)
      gone.socket.pause()
      const intoDead = await send(dead, "play")
      left.push({ acks, dead: await stillKept(dead), closing: await kept(closing) })
      pushed.push({ acks, dead: [intoDead.id], closing: [asItClosed.id] })
      // It was pushed: what the phone reads now was on its way all along.
      gone.socket.resume()
      expect((await gone.next()).messages?.map((message) => message.id)).toEqual([intoDead.id])
      gone.socket.terminate()
    }

    expect(left).toEqual(pushed)
  }, 20_000)
})

describe("frames", () => {
  it("sends with the HTTP API's checks, answering sent or error with the request number", async () => {
    const mailbox = randomId()
    const to = phone()
    await hello(to, [randomId()])

    const data = sealed(300)
    to.send({ t: "send", r: 1, mailbox, kind: "card", data })
    const sent = await to.next()
    to.send({ t: "send", r: 2, mailbox, kind: "play", data: sealed(LIMITS.dataBytes.play + 1) })
    const tooLarge = await to.next()
    spend(`sends:${storageKey(mailbox)}`, LIMITS.rate.mailboxSends)
    to.send({ t: "send", r: 3, mailbox, kind: "card", data })
    const limited = await to.next()
    const read = await call(handleInbox, { mailboxes: [{ mailbox }] })
    to.socket.close()

    expect(sent).toEqual({ t: "sent", r: 1, id: expect.any(String), sentAt: expect.any(Number), expiresAt: expect.any(Number) })
    expect(read.body.mailboxes[0].messages).toEqual([{ id: sent.id, kind: "card", data, sentAt: sent.sentAt }])
    expect(tooLarge).toEqual({ t: "error", r: 2, error: "too_large" })
    expect(limited).toMatchObject({ t: "error", r: 3, error: "rate_limited" })
    expect(limited.retryAfter).toBeGreaterThan(0)
  })

  it("sends with a wake-up, answering what came of it, and skips the wake-up while a socket watches the friend's mailbox", async () => {
    const fcm = await fakeFcm()
    const mailbox = randomId()
    const token = pushToken()
    const sender = phone()
    const friend = phone()
    await hello(sender, [randomId()])
    await hello(friend, [mailbox])

    sender.send({ t: "send", r: 1, mailbox, kind: "card", data: sealed(300), wake: token })
    const watched = await sender.next()
    const overHttp = await call(handleSendMessage, { mailbox, kind: "signal", data: sealed(300), wake: token })
    const skippedSends = fcm.sends.length
    friend.socket.close()
    await friend.closed
    await sleep(100)
    sender.send({ t: "send", r: 2, mailbox, kind: "card", data: sealed(300), wake: token })
    const away = await sender.next()
    sender.socket.close()
    await fcm.close()

    expect(watched).toEqual({ t: "sent", r: 1, id: expect.any(String), sentAt: expect.any(Number), expiresAt: expect.any(Number), wake: "skipped" })
    expect(overHttp).toMatchObject({ status: 201, body: { wake: "skipped" } })
    expect(skippedSends).toBe(0)
    expect(away).toMatchObject({ t: "sent", r: 2, wake: "sent" })
    expect(fcm.sends).toHaveLength(1)
  })

  it("acks up to a cursor, never deleting a now or a camp state", async () => {
    const mailbox = randomId()
    const now = await send(mailbox, "now")
    const camp = await send(mailbox, "camp")
    const card = await send(mailbox, "card")
    const to = phone()
    await hello(to, [randomId()])

    to.send({ t: "ack", r: 4, acks: [{ mailbox, upTo: card.id }] })
    const acked = await to.next()
    const read = await call(handleInbox, { mailboxes: [{ mailbox }] })
    to.socket.close()

    expect(acked).toEqual({ t: "acked", r: 4, deleted: 1 })
    expect(read.body.mailboxes[0].messages.map((message: Message) => message.id)).toEqual([now.id, camp.id])
  })

  it("answers an ack of a mailbox of plays and stays open, whether the plays went at the push or wait for it", async () => {
    // A KJB after 4.6.0 acks the plays it read; a server that let them go as it pushed them deletes none and answers all the same.
    const mailbox = randomId()
    const to = phone()
    await hello(to, [mailbox])
    const play = await send(mailbox, "play")
    await to.next()

    to.send({ t: "ack", r: 3, acks: [{ mailbox, upTo: play.id }] })
    const acked = await to.next()
    const read = await call(handleInbox, { mailboxes: [{ mailbox }] })
    await sleep(100)
    const open = to.socket.readyState
    to.socket.close()

    expect(acked).toMatchObject({ t: "acked", r: 3 })
    expect(open).toBe(WebSocket.OPEN)
    expect(read.body.mailboxes[0].messages).toEqual([])
  }, 10_000)

  it("answers clock with the server's clock in ms with a fraction, 120 per 10 minutes, never counted on the address's API calls", async () => {
    const ip = randomIp()
    const to = phone({ ip })
    await hello(to, [randomId()])
    spend(`ip:${ip}`, LIMITS.rate.ip)

    const before = performance.timeOrigin + performance.now()
    to.send({ t: "clock", r: 5 })
    const clock = await to.next()
    const after = performance.timeOrigin + performance.now()
    const rule = LIMITS.rate.socketClocks
    LIMITS.rate.socketClocks = { ...rule, limit: 1 }
    try {
      to.send({ t: "clock", r: 6 })
      const limited = await to.next()
      to.send({ t: "read", mailbox: randomId() })
      const closed = await to.closed

      expect(clock).toEqual({ t: "clock", r: 5, now: expect.any(Number) })
      expect(clock.now).toBeGreaterThanOrEqual(before)
      expect(clock.now).toBeLessThanOrEqual(after)
      expect(limited).toMatchObject({ t: "error", r: 6, error: "rate_limited" })
      expect(limited.retryAfter).toBeGreaterThan(0)
      expect(closed.code).toBe(4429)
      expect(JSON.parse(closed.reason).retryAfter).toBeGreaterThan(0)
    } finally {
      LIMITS.rate.socketClocks = rule
    }
  })

  it("closes a socket past its frames per 10 minutes with 4429 and the seconds to wait", async () => {
    const rule = LIMITS.rate.socketFrames
    LIMITS.rate.socketFrames = { ...rule, limit: 3 }
    try {
      const to = phone()
      await hello(to, [randomId()])
      to.send({ t: "clock", r: 1 })
      to.send({ t: "clock", r: 2 })
      to.send({ t: "clock", r: 3 })
      const closed = await to.closed

      expect(to.frames.map((frame) => frame.r)).toEqual([1, 2])
      expect(closed.code).toBe(4429)
      expect(JSON.parse(closed.reason).retryAfter).toBeGreaterThan(0)
    } finally {
      LIMITS.rate.socketFrames = rule
    }
  })
})

describe("liveness", () => {
  it("pings, and drops a phone that does not answer a ping in time", async () => {
    const every = LIMITS.socketPingMs
    const wait = LIMITS.socketPongWaitMs
    LIMITS.socketPingMs = 150
    LIMITS.socketPongWaitMs = 150
    try {
      const answering = phone()
      const silent = phone({ autoPong: false })
      await hello(answering, [randomId()])
      await hello(silent, [randomId()])
      const began = Date.now()
      const dropped = await silent.closed
      const droppedMs = Date.now() - began
      await sleep(300)

      expect(dropped.code).toBe(1006)
      expect(droppedMs).toBeLessThan(1_000)
      expect(answering.socket.readyState).toBe(WebSocket.OPEN)
      answering.socket.close()
    } finally {
      LIMITS.socketPingMs = every
      LIMITS.socketPongWaitMs = wait
    }
  })

  it("closes every socket with 1001 when the server stops, as on a deploy", async () => {
    const to = phone()
    await hello(to, [randomId()])

    closeSockets()

    expect((await to.closed).code).toBe(1001)
  })

  it("drops a socket whose phone does not answer the close within a second, so a phone gone off the network never holds the stop", async () => {
    const gone = connect((server.address() as AddressInfo).port, "127.0.0.1")
    gone.write(
      [
        "GET /ws HTTP/1.1",
        "Host: 127.0.0.1",
        "Upgrade: websocket",
        "Connection: Upgrade",
        `Sec-WebSocket-Key: ${randomBytes(16).toString("base64")}`,
        "Sec-WebSocket-Version: 13",
        "Sec-WebSocket-Protocol: kjb.huddle.v1",
        `X-Real-IP: ${randomIp()}`,
        "",
        "",
      ].join("\r\n"),
    )
    await once(gone, "data")
    // Takes in what comes, the close frame too, and answers nothing.
    gone.on("data", () => {})

    closeSockets()
    const answer = await Promise.race([once(gone, "close").then(() => "dropped"), sleep(3_000).then(() => "still open")])
    gone.destroy()

    expect(answer).toBe("dropped")
  })
})

describe("sizes", () => {
  it("closes a socket whose frame is over 96 KiB", async () => {
    const to = phone()
    await hello(to, [randomId()])

    to.send({ t: "send", r: 1, mailbox: randomId(), kind: "card", data: sealed(97 * KIB) })

    expect((await to.closed).code).toBe(1009)
  })

  it("closes a socket with 4408 when over 1 MiB still waits for a phone that does not take it", async () => {
    const boxes = Array.from({ length: 4 }, () => randomId())
    const to = phone()
    await hello(to, boxes)

    to.socket.pause()
    for (let i = 0; i < 240; i++) await send(boxes[i % boxes.length], "card", sealed(LIMITS.dataBytes.card))
    to.socket.resume()

    expect((await to.closed).code).toBe(4408)
  })
})
