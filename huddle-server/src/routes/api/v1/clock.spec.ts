import { describe, expect, it } from "vitest"
import { handleClock } from "@/routes/api/v1/clock"
import { call } from "@/tests/api"

describe("POST /api/v1/clock", () => {
  it("answers the server's clock in ms with a fraction", async () => {
    const before = performance.timeOrigin + performance.now()
    const answer = await call(handleClock, {})
    const after = performance.timeOrigin + performance.now()

    expect(answer.status).toBe(200)
    expect(answer.headers.get("Cache-Control")).toBe("no-store")
    expect(Object.keys(answer.body)).toEqual(["now"])
    expect(answer.body.now).toBeGreaterThanOrEqual(before)
    expect(answer.body.now).toBeLessThanOrEqual(after)
  })
})
