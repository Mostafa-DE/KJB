import type { EventEmitter } from "node:events"
import { type IncomingMessage, STATUS_CODES } from "node:http"
import type { Duplex } from "node:stream"
import { WebSocket, WebSocketServer } from "ws"
import { z } from "zod"
import { ackMessages, deleteMessages, deleteReadPlays, listen, readInbox, watch } from "@/data-access/messages"
import { ApiError, clientIpFrom, describeError, enforceRate, idSchema, messageIdSchema } from "@/lib/api"
import { LIMITS } from "@/lib/limits"
import { ackSchema } from "@/routes/api/v1/messages/ack"
import { inboxSchema } from "@/routes/api/v1/messages/inbox"
import { checkedSend, sendSchema } from "@/routes/api/v1/messages/send"

/** The one subprotocol a phone's socket speaks; `hello`'s `v` is the version inside it. */
const PROTOCOL = "kjb.huddle.v1"

/** A number the phone picks for a frame, and gets back with its answer. */
const requestNumber = z.number().int().min(0)

/** What a phone may send on its socket (API.md, "Sockets"): the HTTP API's own checks, in frames. */
const frameSchema = z.discriminatedUnion("t", [
  z.object({ t: z.literal("hello"), v: z.number(), boxes: inboxSchema.shape.mailboxes, app: z.string().max(64), acks: inboxSchema.shape.acks }),
  z.object({ t: z.literal("boxes"), boxes: inboxSchema.shape.mailboxes }),
  z.object({ t: z.literal("read"), mailbox: idSchema, after: messageIdSchema.optional() }),
  sendSchema.extend({ t: z.literal("send"), r: requestNumber }),
  ackSchema.extend({ t: z.literal("ack"), r: requestNumber }),
  z.object({ t: z.literal("clock"), r: requestNumber }),
])
const frameTypes = new Set<string>(frameSchema.options.map((option) => option.shape.t.value))

const sockets = new WebSocketServer({
  noServer: true,
  maxPayload: LIMITS.bodyBytes,
  perMessageDeflate: false,
  // Every socket asked for it: the upgrade is refused before this otherwise.
  handleProtocols: () => PROTOCOL,
})
/** Sockets opened since the start, so each socket's own windows have a key that holds no mailbox or address. */
let opened = 0

/**
 * Takes `server`'s WebSocket upgrades at /ws. A phone (no Origin) asking `kjb.huddle.v1`, within its address's limits
 * and with one of the held reads' places free, gets a socket; anything else an HTTP refusal with the API's JSON error.
 */
export function attachSockets(server: EventEmitter) {
  server.on("upgrade", (request: IncomingMessage, socket: Duplex, head: Buffer) => {
    // A phone gone mid-handshake must not take the server down.
    socket.on("error", () => socket.destroy())
    try {
      if (new URL(request.url ?? "/", "http://huddle").pathname !== "/ws") throw new ApiError(404, "not_found")
      // Browsers always send an Origin and KJB never does, so no web page can open a socket on a phone's behalf.
      if (request.headers.origin !== undefined) throw new ApiError(403, "forbidden")
      const ip = clientIpFrom(request.headers["x-real-ip"]?.toString())
      enforceRate(`ip:${ip}`, LIMITS.rate.ip)
      enforceRate(`wsopen:${ip}`, LIMITS.rate.socketOpens)
      if (!request.headers["sec-websocket-protocol"]?.split(",").some((offered) => offered.trim() === PROTOCOL)) {
        throw new ApiError(426, "upgrade_required")
      }
      // One of the held reads' places (data-access/messages.ts), kept until the connection is gone.
      const release = listen(ip, [], () => {})
      if (!release) throw new ApiError(503, "busy")
      socket.once("close", release)
      sockets.handleUpgrade(request, socket, head, (phone) => sockets.emit("connection", phone, request))
    } catch (error) {
      if (!(error instanceof ApiError)) console.error("huddle: socket upgrade failed:", describeError(error))
      const refusal = error instanceof ApiError ? error : new ApiError(500, "server_error")
      const body = JSON.stringify({ error: refusal.code })
      const headers = {
        "Content-Type": "application/json",
        "Content-Length": Buffer.byteLength(body),
        "Cache-Control": "no-store",
        Connection: "close",
        ...refusal.headers,
      }
      socket.end(
        `HTTP/1.1 ${refusal.status} ${STATUS_CODES[refusal.status]}\r\n` +
          `${Object.entries(headers).map(([name, value]) => `${name}: ${value}\r\n`).join("")}\r\n${body}`,
      )
    }
  })
}

/** Closes every socket with 1001, so the phones reconnect to the server that replaces this one (a deploy). */
export function closeSockets() {
  for (const socket of sockets.clients) {
    socket.close(1001, "going away")
    // A phone gone off the network never answers the close, and ws would wait 30 s for it.
    setTimeout(() => socket.terminate(), LIMITS.socketCloseWaitMs).unref()
  }
}

sockets.on("connection", (socket: WebSocket, request: IncomingMessage) => {
  const ip = clientIpFrom(request.headers["x-real-ip"]?.toString())
  const id = ++opened
  /** The mailboxes this socket watches, each with the id of the last message it handed over (none: from the oldest). */
  const cursors = new Map<string, string | undefined>()
  const unwatch = new Map<string, () => void>()
  /** Watched mailboxes a message landed in since their last read. */
  const woken = new Set<string>()
  let greeted = false
  /**
   * The hello said `acks: ["plays"]`: its plays go only at its ack (or the expiry), as its cursor moves on what came in,
   * not on what it kept. One that did not (KJB 4.6.0) acks no plays, so a play pushed to it goes at its pong to a ping
   * sent after the push: the phone read the frames before that ping, and a phone that closed or is gone answers none.
   */
  let acksPlays = false
  /** For a phone that does not ack plays: those pushed since the last ping, and those before each ping not answered yet. */
  let pushed: Array<{ mailbox: string; id: string }> = []
  const unanswered: Array<typeof pushed> = []
  /** The ping due soon after a push to a phone that does not ack plays, so its pong comes before a close. */
  let pushPing: ReturnType<typeof setTimeout> | undefined
  let tasks = Promise.resolve()
  let waiting = 0

  /** Closes the socket once the frames before are answered. */
  function closeAfter(code: number, reason: string) {
    enqueue(async () => socket.close(code, reason))
  }

  function send(frame: object) {
    if (socket.readyState === WebSocket.OPEN) socket.send(JSON.stringify(frame))
  }

  /** Runs `task` after the ones before it, so answers keep the frames' order and the cursors only move on. */
  function enqueue(task: () => Promise<void>) {
    // Past a few frames waiting, the socket is not read until they are done, so a fast sender cannot pile them up.
    if (++waiting >= LIMITS.socketFramesWaiting) socket.pause()
    tasks = tasks
      .then(() => (socket.readyState === WebSocket.OPEN ? task() : undefined))
      .catch((error) => {
        // What has no request number to answer (hello, boxes, read, news) closes the socket: the phone reconnects and
        // resumes from its cursors.
        console.error("huddle: socket failed:", describeError(error))
        socket.close(1011, "server error")
      })
      .finally(() => {
        if (--waiting < LIMITS.socketFramesWaiting && socket.isPaused) socket.resume()
      })
  }

  /**
   * Reads `boxes` after their cursors and hands over what came: a `msgs` per mailbox with news (every mailbox when
   * `answerEmpty`, as a `read` is answered), and a `wake` naming those that did not fit the answer.
   */
  async function deliver(boxes: Array<{ mailbox: string; after?: string }>, answerEmpty: boolean) {
    // A phone that has not taken the last 1 MiB yet is closed before the read, so no play is handed to it.
    if (socket.bufferedAmount > LIMITS.inboxBytes) return socket.close(4408, "too slow")
    const now = new Date()
    const read = await readInbox(boxes, now)
    for (const { mailbox, messages, more } of read) {
      const last = messages.at(-1)?.id
      if (last && cursors.has(mailbox) && Number(last) > Number(cursors.get(mailbox) ?? 0)) cursors.set(mailbox, last)
      // Only a play that went: one read as the socket closed stays for the phone's next read.
      if ((messages.length > 0 || answerEmpty) && socket.readyState === WebSocket.OPEN) {
        send({ t: "msgs", mailbox, messages, more, now: now.getTime() })
        if (!acksPlays) pushed.push(...messages.filter((message) => message.kind === "play").map((message) => ({ mailbox, id: message.id })))
      }
    }
    if (pushed.length > 0) {
      pushPing ??= setTimeout(() => {
        pushPing = undefined
        ping()
      }, LIMITS.socketPushPingMs)
    }
    // Once an answer is full, the mailboxes after it come back empty with `more`: the phone reads those itself.
    const left = read.filter((entry) => entry.messages.length === 0 && entry.more).map((entry) => entry.mailbox)
    if (left.length > 0) send({ t: "wake", mailboxes: left })
  }

  /** Watches `boxes` in place of the mailboxes before, keeping the cursors it knows; then replays and says synced. */
  async function sync(boxes: Array<{ mailbox: string; after?: string }>) {
    const known = new Map(cursors)
    cursors.clear()
    // A watched mailbox that has handed nothing yet keeps reading from the oldest, so a now it never sent still comes.
    for (const { mailbox, after } of boxes) cursors.set(mailbox, known.has(mailbox) ? known.get(mailbox) : after)
    for (const [mailbox, stop] of unwatch) {
      if (cursors.has(mailbox)) continue
      stop()
      unwatch.delete(mailbox)
    }
    for (const mailbox of cursors.keys()) {
      if (!unwatch.has(mailbox)) unwatch.set(mailbox, watch(mailbox, () => wake(mailbox)))
    }
    // Watched before the read, so a message sent while it runs is pushed after it.
    await deliver([...cursors].map(([mailbox, after]) => ({ mailbox, after })), false)
    send({ t: "synced" })
  }

  /** A message landed in `mailbox`: read it after the frames before, with every mailbox woken meanwhile. */
  function wake(mailbox: string) {
    woken.add(mailbox)
    if (woken.size > 1) return
    enqueue(async () => {
      const boxes = [...woken].filter((box) => cursors.has(box)).map((box) => ({ mailbox: box, after: cursors.get(box) }))
      woken.clear()
      await deliver(boxes, false)
    })
  }

  const helloTimer = setTimeout(() => socket.close(4401, "no hello"), LIMITS.socketHelloWaitMs)
  let pongTimer: ReturnType<typeof setTimeout> | undefined
  function ping() {
    socket.ping()
    unanswered.push(pushed)
    pushed = []
    pongTimer ??= setTimeout(() => socket.terminate(), LIMITS.socketPongWaitMs)
  }
  const pinger = setInterval(ping, LIMITS.socketPingMs)
  socket.on("pong", () => {
    clearTimeout(pongTimer)
    pongTimer = undefined
    // Pongs come in the order of the pings. Not queued behind the socket's frames: a phone may close right after.
    const read = unanswered.shift() ?? []
    for (const mailbox of new Set(read.map((play) => play.mailbox))) {
      const ids = read.filter((play) => play.mailbox === mailbox).map((play) => play.id)
      deleteMessages(mailbox, ids).catch((error) => console.error("huddle: plays not deleted:", describeError(error)))
    }
  })
  // ws closes the socket itself on a protocol error (1002, 1007, 1009 over 96 KiB); nothing to add.
  socket.on("error", () => {})
  socket.on("close", () => {
    clearTimeout(helloTimer)
    clearInterval(pinger)
    clearTimeout(pushPing)
    clearTimeout(pongTimer)
    for (const stop of unwatch.values()) stop()
    unwatch.clear()
  })

  socket.on("message", (data, isBinary) => {
    let raw: unknown
    try {
      raw = isBinary ? undefined : JSON.parse(String(data))
    } catch {
      return closeAfter(4400, "not json")
    }
    const t = typeof raw === "object" && raw !== null && "t" in raw ? raw.t : undefined
    if (typeof t !== "string") return closeAfter(4400, "no type")
    try {
      enforceRate(`frames:${id}`, LIMITS.rate.socketFrames)
      if (t !== "clock") enforceRate(`ip:${ip}`, LIMITS.rate.ip)
    } catch (error) {
      if (!(error instanceof ApiError)) throw error
      return closeAfter(4429, JSON.stringify({ retryAfter: Number(error.headers["Retry-After"]) }))
    }
    if (!frameTypes.has(t)) return enqueue(async () => send({ t: "error", error: "unknown_type" }))
    const parsed = frameSchema.safeParse(raw)
    if (!parsed.success) return closeAfter(4400, parsed.error.issues[0]?.path.join(".") || "bad frame")
    const frame = parsed.data
    if (!greeted && frame.t !== "hello") return closeAfter(4400, "hello first")
    if (greeted && frame.t === "hello") return closeAfter(4400, "hello once")
    if (frame.t === "hello") {
      if (frame.v !== 1) return closeAfter(4426, "unknown version")
      greeted = true
      acksPlays = frame.acks?.includes("plays") === true
      clearTimeout(helloTimer)
    }

    enqueue(async () => {
      try {
        switch (frame.t) {
          case "hello":
            send({ t: "ready", v: 1, now: Date.now(), pingMs: LIMITS.socketPingMs })
            if (!acksPlays) await deleteReadPlays(frame.boxes)
            return await sync(frame.boxes)
          case "boxes":
            if (!acksPlays) await deleteReadPlays(frame.boxes)
            return await sync(frame.boxes)
          case "read":
            if (!acksPlays) await deleteReadPlays([frame])
            return await deliver([frame], true)
          case "send": {
            const sent = await checkedSend(frame, ip)
            return send({
              t: "sent",
              r: frame.r,
              id: String(sent.id),
              sentAt: sent.sentAt.getTime(),
              expiresAt: sent.expiresAt.getTime(),
              wake: sent.wake,
            })
          }
          case "ack":
            return send({ t: "acked", r: frame.r, deleted: await ackMessages(frame.acks) })
          case "clock":
            enforceRate(`clocks:${id}`, LIMITS.rate.socketClocks)
            return send({ t: "clock", r: frame.r, now: performance.timeOrigin + performance.now() })
        }
      } catch (error) {
        // A frame with a request number gets its error back, as an HTTP call would; the others close the socket.
        if (!("r" in frame)) throw error
        if (!(error instanceof ApiError)) console.error("huddle: socket frame failed:", describeError(error))
        const retryAfter = error instanceof ApiError ? error.headers["Retry-After"] : undefined
        send({
          t: "error",
          r: frame.r,
          error: error instanceof ApiError ? error.code : "server_error",
          retryAfter: retryAfter ? Number(retryAfter) : undefined,
        })
      }
    })
  })
})
