import { DrizzleQueryError } from "drizzle-orm"
import { describe, expect, it, vi } from "vitest"
import { ApiError, clientIp, clientIpFrom, enforceRate, enforceRates, errorResponse } from "@/lib/api"
import { LIMITS } from "@/lib/limits"
import { handleAck } from "@/routes/api/v1/messages/ack"
import { advanceClock, apiRequest, call, randomId, randomIp, sealed } from "@/tests/api"

const MINUTE_MS = 60 * 1000

function ackBody() {
  return { acks: [{ mailbox: randomId(), upTo: "1" }] }
}

describe("every /api/v1 call", () => {
  it("answers JSON that is never cached", async () => {
    const answer = await call(handleAck, ackBody())

    expect(answer.status).toBe(200)
    expect(answer.headers.get("Content-Type")).toContain("application/json")
    expect(answer.headers.get("Cache-Control")).toBe("no-store")
  })

  it("refuses a body that is not JSON content", async () => {
    const answer = await call(handleAck, ackBody(), { contentType: "text/plain" })

    expect(answer).toMatchObject({ status: 415, body: { error: "unsupported_media_type" } })
  })

  it("accepts JSON with a charset", async () => {
    const answer = await call(handleAck, ackBody(), { contentType: "application/json; charset=utf-8" })

    expect(answer.status).toBe(200)
  })

  it("refuses broken JSON", async () => {
    const answer = await call(handleAck, "{\"acks\": [")

    expect(answer).toMatchObject({ status: 400, body: { error: "bad_request" } })
  })

  it("names the first bad field", async () => {
    const answer = await call(handleAck, { acks: [{ upTo: "1" }] })

    expect(answer).toMatchObject({ status: 400, body: { error: "bad_request", field: "acks.0.mailbox" } })
  })

  it("refuses a body over 96 KiB, with or without a length header", async () => {
    const big = JSON.stringify({ acks: [], padding: "x".repeat(LIMITS.bodyBytes) })
    const withLength = await handleAck(apiRequest(big))
    const streamed = await handleAck(
      new Request("https://huddle.test/api/v1/messages/ack", {
        method: "POST",
        headers: { "Content-Type": "application/json", "X-Real-IP": randomIp() },
        body: new Blob([big]).stream(),
        duplex: "half",
      } as RequestInit),
    )

    expect(withLength.status).toBe(413)
    expect(await withLength.json()).toEqual({ error: "too_large" })
    expect(streamed.status).toBe(413)
  })

  it("does not count calls per address itself (src/server.ts counts every request once)", async () => {
    const ip = randomIp()
    for (let i = 0; i < LIMITS.rate.ip.limit; i++) enforceRate(`ip:${ip}`, LIMITS.rate.ip)

    const answer = await call(handleAck, ackBody(), { ip })

    expect(answer.status).toBe(200)
  })
})

describe("an unexpected error", () => {
  it("is logged by its kind and code only, never with the query's values", async () => {
    const data = sealed(30)
    const cause = Object.assign(new Error(`invalid input "${data}"`), { code: "22P02" })
    const logged = vi.spyOn(console, "error").mockImplementation(() => {})

    const answer = errorResponse(new DrizzleQueryError("insert into messages values ($1)", [data], cause))
    const lines = logged.mock.calls.map((args) => args.join(" ")).join("\n")
    logged.mockRestore()

    expect(answer.status).toBe(500)
    expect(await answer.json()).toEqual({ error: "server_error" })
    expect(lines).toContain("DrizzleQueryError")
    expect(lines).toContain("22P02")
    expect(lines).not.toContain(data)
    expect(lines).not.toContain("insert into")
  })
})

describe("the rate counters", () => {
  const rule = { limit: 2, windowMs: 60 * MINUTE_MS }

  it("allow the limit in a window, then again after it, with the seconds to wait", () => {
    const key = `test-window:${randomId()}`
    enforceRate(key, LIMITS.rate.ip, LIMITS.rate.ip.limit)

    let refused: unknown
    try {
      enforceRate(key, LIMITS.rate.ip)
    } catch (error) {
      refused = error
    }
    advanceClock(LIMITS.rate.ip.windowMs)

    expect(refused).toMatchObject({ status: 429, code: "rate_limited" })
    expect(Number((refused as ApiError).headers["Retry-After"])).toBeGreaterThan(0)
    expect(Number((refused as ApiError).headers["Retry-After"])).toBeLessThanOrEqual(LIMITS.rate.ip.windowMs / 1000)
    expect(() => enforceRate(key, LIMITS.rate.ip)).not.toThrow()
  })

  it("keep busy and spent windows when they are full, and forget the least used ones", () => {
    const cold = `test-cold:${randomId()}`
    const busy = `test-busy:${randomId()}`
    const spent = `test-spent:${randomId()}`
    enforceRate(cold, rule)
    enforceRate(busy, rule)
    enforceRate(spent, rule, 2)
    for (let i = 0; i < LIMITS.rateKeys; i++) {
      enforceRate(`test-fill:${i}:${randomId()}`, rule)
      if (i === LIMITS.rateKeys / 2) {
        enforceRate(busy, rule)
        expect(() => enforceRate(spent, rule)).toThrow(ApiError)
      }
    }

    expect(() => enforceRate(cold, rule, 2)).not.toThrow()
    expect(() => enforceRate(busy, rule)).toThrow(ApiError)
    expect(() => enforceRate(spent, rule)).toThrow(ApiError)
  })

  it("keep a spent daily quota through any flood of shorter windows, and forget the least used ones only past their own count", () => {
    const day = { limit: 2, windowMs: 24 * 60 * MINUTE_MS }
    const cold = `test-day-cold:${randomId()}`
    const spent = `test-day-spent:${randomId()}`
    enforceRate(cold, day)
    enforceRate(spent, day, 2)
    for (let i = 0; i < LIMITS.rateKeys; i++) enforceRate(`test-fill:${i}:${randomId()}`, rule)

    expect(() => enforceRate(spent, day)).toThrow(ApiError)
    for (let i = 0; i < LIMITS.rateDayKeys; i++) enforceRate(`test-day-fill:${i}:${randomId()}`, day)
    expect(() => enforceRate(cold, day, 2)).not.toThrow()
  })

  it("count all or none, also when a window ends between their reads of the clock", () => {
    const key = `test-edge:${randomId()}`
    const rule = { limit: 1, windowMs: 1_000 }
    const start = Date.now()
    const clock = vi.spyOn(Date, "now").mockReturnValue(start)
    enforceRate(key, rule)
    clock.mockReturnValueOnce(start + 999).mockReturnValue(start + 1_000)
    const counted = () => enforceRates([{ key, rule, cost: 1 }])

    expect(counted).not.toThrow()
    expect(() => enforceRate(key, rule)).toThrow(ApiError)
    clock.mockRestore()
  })
})

describe("the address a limit counts", () => {
  function addressOf(ip: string) {
    return clientIp(new Request("https://huddle.test/", { headers: { "X-Real-IP": ip } }))
  }

  it("is the IPv4 address as given", () => {
    expect(addressOf("10.1.2.3")).toBe("10.1.2.3")
    expect(addressOf("10.1.2.3")).not.toBe(addressOf("10.1.2.4"))
  })

  it("is the /64 network of an IPv6 address, however it is written", () => {
    expect(addressOf("2001:db8:1:2:aaaa::1")).toBe(addressOf("2001:0db8:0001:0002:ffff:0:0:9"))
    expect(addressOf("2001:db8:1:2::1")).not.toBe(addressOf("2001:db8:1:3::1"))
    expect(addressOf("::1")).toBe(addressOf("0:0:0:0:1::2"))
  })

  it("is the IPv4 address for an IPv4 address written as IPv6, in either form", () => {
    expect(addressOf("::ffff:10.1.2.3")).toBe("10.1.2.3")
    expect(addressOf("::ffff:a01:203")).toBe("10.1.2.3")
    expect(addressOf("::ffff:a01:204")).toBe("10.1.2.4")
  })

  it("is the same from a socket's raw X-Real-IP value, and unknown without one", () => {
    expect(clientIpFrom("2001:db8:1:2::1")).toBe(addressOf("2001:db8:1:2::9"))
    expect(clientIpFrom(" 10.1.2.3 ")).toBe("10.1.2.3")
    expect(clientIpFrom(undefined)).toBe("unknown")
  })

  it("is unknown for a value that is no address, so a forged one never makes a key of its own", () => {
    expect(addressOf("not-an-address")).toBe("unknown")
    expect(addressOf("10.1.2.3, 10.9.9.9")).toBe("unknown")
    expect(clientIpFrom("x".repeat(4_000))).toBe("unknown")
  })

  it("logs one fixed line the first time a call has no address, never the value it had", async () => {
    vi.resetModules()
    const fresh = await import("@/lib/api")
    const logged = vi.spyOn(console, "warn").mockImplementation(() => {})

    fresh.clientIpFrom("10.1.2.3")
    fresh.clientIpFrom("forged-k3q9x1")
    fresh.clientIpFrom(undefined)
    const lines = logged.mock.calls.map((line) => line.join(" "))
    logged.mockRestore()

    expect(lines).toHaveLength(1)
    expect(lines[0]).not.toContain("k3q9x1")
  })

  it("is the same /64 or IPv4 address in upper-case hex and in the IPv4-mapped form written out in full", () => {
    expect(addressOf("2001:DB8:1:2::1")).toBe(addressOf("2001:db8:1:2:ffff:ffff:ffff:ffff"))
    expect(addressOf("0:0:0:0:0:FFFF:10.1.2.3")).toBe("10.1.2.3")
    expect(addressOf("0:0:0:0:0:ffff:a01:203")).toBe("10.1.2.3")
  })

  it("keeps an IPv4 tail on another IPv6 network in that network", () => {
    expect(addressOf("2001:db8::10.1.2.3")).toBe(addressOf("2001:db8::1"))
    expect(addressOf("2001:db8::10.1.2.3")).not.toBe("10.1.2.3")
  })
})
