import { isIPv4, isIPv6 } from "node:net"
import { z } from "zod"
import { LIMITS } from "@/lib/limits"

/** A failure the API answers with its own status and error code (API.md, "Errors"). */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    readonly headers: Record<string, string> = {},
  ) {
    super(code)
  }
}

export function json(status: number, body: unknown, headers: Record<string, string> = {}) {
  return Response.json(body, { status, headers: { "Cache-Control": "no-store", ...headers } })
}

const BASE64URL = /^[A-Za-z0-9_-]+$/

/** A secret id: 32 bytes as base64url without padding. The server hashes it and never decodes it. */
export const idSchema = z.string().length(43).regex(BASE64URL)

/** A song file's id: 16 random bytes the server made, as base64url without padding. */
export const fileIdSchema = z.string().length(22).regex(BASE64URL)

/** 16 bytes as base64url without padding: a sync handle, item id or server device id. */
export const syncIdSchema = z.string().length(22).regex(BASE64URL)

/** Ciphertext as base64url without padding (a length of 1 mod 4 cannot come from whole bytes). */
export const dataSchema = z
  .string()
  .min(2)
  .regex(BASE64URL)
  .refine((data) => data.length % 4 !== 1)

/** A message id as the API writes it: a positive decimal integer that fits a JS number. */
export const messageIdSchema = z.string().regex(/^[1-9][0-9]{0,14}$/)

/** True when no mailbox appears twice in a batch. */
export function eachMailboxOnce(entries: Array<{ mailbox: string }>) {
  return new Set(entries.map((entry) => entry.mailbox)).size === entries.length
}

/** The decoded size in bytes of base64url data without padding. */
export function dataSize(data: string) {
  return Math.floor((data.length * 3) / 4)
}

/** A rate window this long or longer is a daily quota. */
const DAY_MS = 24 * 60 * 60 * 1000

// In-process, fixed-window counters for the one Railway replica. They reset on a redeploy; a second replica would
// need a shared store. Each Map keeps them in order of last use. The daily quotas have a Map of their own, so a flood
// of shorter windows (a new one for each mailbox a send goes to) can never push one out and start its day again; only
// file creates and new addresses make daily ones, too slowly to fill theirs within a day from a few addresses.
const rateWindows = new Map<string, { used: number; endsAt: number }>()
const dayWindows = new Map<string, { used: number; endsAt: number }>()

function makeRoomForRateWindows(windows: typeof rateWindows, most: number, now: number) {
  for (const [key, window] of windows) {
    if (window.endsAt <= now) windows.delete(key)
  }
  // Still too many live windows means a flood of distinct addresses or mailboxes: forget the least recently used
  // tenth, never all of them, so the busy windows (a flood's own among them) keep counting.
  for (const key of windows.keys()) {
    if (windows.size < most * 0.9) break
    windows.delete(key)
  }
}

/**
 * Counts `cost` against `key`, or throws `429 rate_limited` with the seconds left in the window. Answers a function
 * that takes the count back, for a call that ends up storing nothing (it does nothing once the window has ended).
 */
export function enforceRate(key: string, rule: { limit: number; windowMs: number }, cost = 1) {
  const now = Date.now()
  const [windows, most] = rule.windowMs >= DAY_MS ? [dayWindows, LIMITS.rateDayKeys] : [rateWindows, LIMITS.rateKeys]
  const window = windows.get(key)
  const current = window && window.endsAt > now ? window : { used: 0, endsAt: now + rule.windowMs }
  windows.delete(key)
  if (current.used + cost > rule.limit) {
    // A refused key is in use too: it stays among the newest, so a flood cannot age its own spent window out.
    windows.set(key, current)
    const retryAfter = Math.max(1, Math.ceil((current.endsAt - now) / 1000))
    throw new ApiError(429, "rate_limited", { "Retry-After": String(retryAfter) })
  }
  if (windows.size >= most) makeRoomForRateWindows(windows, most, now)
  windows.set(key, { used: current.used + cost, endsAt: current.endsAt })
  return () => {
    const counted = windows.get(key)
    if (counted?.endsAt === current.endsAt) windows.set(key, { used: counted.used - cost, endsAt: counted.endsAt })
  }
}

/**
 * `enforceRate` for several windows at once: counts `cost` in all of them, or in none when one is over. Answers a
 * function that takes all the counts back.
 */
export function enforceRates(windows: Array<{ key: string; rule: { limit: number; windowMs: number }; cost: number }>) {
  const now = Date.now()
  for (const { key, rule, cost } of windows) {
    const window = (rule.windowMs >= DAY_MS ? dayWindows : rateWindows).get(key)
    // The one over throws with its own Retry-After; one that ended since `now` counts nothing here.
    if ((window && window.endsAt > now ? window.used : 0) + cost > rule.limit) enforceRate(key, rule, cost)()
  }
  const counted = windows.map(({ key, rule, cost }) => enforceRate(key, rule, cost))
  return () => counted.forEach((giveBack) => giveBack())
}

/**
 * The caller's address as the limits count it. Railway's edge sets X-Real-IP to it (docs.railway.com, public
 * networking specs). An IPv6 caller counts by its /64, the block one home or phone gets; an IPv4 address written as
 * IPv6 (::ffff:a.b.c.d, in either form) counts as the IPv4 address.
 */
export function clientIp(request: Request) {
  return clientIpFrom(request.headers.get("x-real-ip") ?? undefined)
}

let unknownLogged = false

/** `clientIp` from the raw X-Real-IP value, as a socket's upgrade request carries it. */
export function clientIpFrom(realIp: string | undefined) {
  const ip = realIp?.trim().toLowerCase() || "unknown"
  if (isIPv4(ip)) return ip
  if (!isIPv6(ip)) {
    // Never from Railway's edge: such calls share one key, so the owner learns of it once (README.md, after a deploy).
    if (!unknownLogged) console.warn("huddle: a call had no X-Real-IP address; all such calls share one rate key")
    unknownLogged = true
    return "unknown"
  }

  // Eight 16-bit groups: a dotted IPv4 tail becomes the last two, and `::` the zeros it stands for.
  const dotted = ip.match(/^(.*:)(\d+)\.(\d+)\.(\d+)\.(\d+)$/)?.slice(1)
  const hex = dotted
    ? `${dotted[0]}${((+dotted[1] << 8) | +dotted[2]).toString(16)}:${((+dotted[3] << 8) | +dotted[4]).toString(16)}`
    : ip
  const [head, tail] = hex.split("::")
  const left = head ? head.split(":") : []
  const right = tail ? tail.split(":") : []
  const groups = (tail === undefined ? left : [...left, ...Array(8 - left.length - right.length).fill("0"), ...right])
    .map((group) => parseInt(group, 16))
  if (groups.slice(0, 5).every((group) => group === 0) && groups[5] === 0xffff) {
    return [groups[6] >> 8, groups[6] & 255, groups[7] >> 8, groups[7] & 255].join(".")
  }
  return `${groups.slice(0, 4).map((group) => group.toString(16)).join(":")}::/64`
}

/** The body of a request of `mediaType`, at most `maxBytes` long. */
export async function readBody(request: Request, mediaType: string, maxBytes: number) {
  if (request.headers.get("content-type")?.split(";")[0].trim().toLowerCase() !== mediaType) {
    throw new ApiError(415, "unsupported_media_type")
  }
  if (Number(request.headers.get("content-length") ?? 0) > maxBytes) throw new ApiError(413, "too_large")

  const chunks: Uint8Array[] = []
  let received = 0
  if (request.body) {
    // Read with a cap, so a body sent without a length (or with a false one) can never fill memory.
    const reader = request.body.getReader()
    for (let chunk = await reader.read(); !chunk.done; chunk = await reader.read()) {
      received += chunk.value.byteLength
      if (received > maxBytes) {
        await reader.cancel()
        throw new ApiError(413, "too_large")
      }
      chunks.push(chunk.value)
    }
  }
  return Buffer.concat(chunks)
}

async function readJsonBody(request: Request) {
  const body = await readBody(request, "application/json", LIMITS.bodyBytes)
  try {
    return JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(body)) as unknown
  } catch {
    throw new ApiError(400, "bad_request")
  }
}

/**
 * What a log may say about an error: the kind and code of it and its causes, never a message, which can quote the
 * failing query's values (Drizzle's does: ciphertext and hashes).
 */
export function describeError(error: unknown) {
  const parts = []
  for (let cause = error; cause instanceof Error && parts.length < 3; cause = cause.cause) {
    const code = (cause as { code?: unknown }).code
    parts.push(typeof code === "string" ? `${cause.constructor.name} ${code}` : cause.constructor.name)
  }
  return parts.join(" < ") || typeof error
}

/** The answer for anything thrown while handling a request. Unexpected errors are logged without request data. */
export function errorResponse(error: unknown) {
  if (error instanceof ApiError) return json(error.status, { error: error.code }, error.headers)
  console.error("huddle: unexpected error:", describeError(error))
  return json(500, { error: "server_error" })
}

/**
 * The shape of every `/api/v1` handler: a capped JSON body checked by `schema`, then `handle` with the caller's
 * address for its own limits (src/server.ts has already counted the request). Errors become the API's JSON errors; a
 * bad field is named by its path.
 */
export function apiRoute<Schema extends z.ZodType>(
  schema: Schema,
  handle: (input: z.output<Schema>, ip: string, signal: AbortSignal) => Promise<Response>,
) {
  return async (request: Request) => {
    try {
      const ip = clientIp(request)
      const parsed = schema.safeParse(await readJsonBody(request))
      if (!parsed.success) {
        const field = parsed.error.issues[0]?.path.join(".")
        return json(400, { error: "bad_request", field: field || undefined })
      }
      return await handle(parsed.data, ip, request.signal)
    } catch (error) {
      return errorResponse(error)
    }
  }
}
