import { describe, expect, it } from "vitest"
import { db } from "@/db"
import { syncAccounts, syncDevices, syncItems } from "@/db/schema"
import { LIMITS } from "@/lib/limits"
import { call } from "@/tests/api"
import { item, join, push, pushBody, seedAccount } from "@/tests/sync"
import { handleSyncOpen } from "./open"

// PGlite runs one transaction at a time, so these pass there even with a lock missing; `pnpm test:race` runs them
// against a real Postgres too (vitest.pg.config.ts).
describe("SeqRaceTest: pushes to one account at once", () => {
  it("lets exactly one of 8 pushes from one seq commit and refuses the rest with 409 pull_first", async () => {
    const account = await seedAccount()
    const devices = await Promise.all(Array.from({ length: 8 }, () => join(account)))

    const pushed = await Promise.all(devices.map((device) => push(device.token, 0, pushBody([item(), item()]))))

    expect(pushed.map((answer) => answer.status).sort()).toEqual([200, 409, 409, 409, 409, 409, 409, 409])
    expect(pushed.find((answer) => answer.status === 200)?.body).toEqual({ seqs: [1, 2] })
    const [row] = await db.select({ seq: syncAccounts.seq }).from(syncAccounts)
    expect(row.seq).toBe(2)
    expect((await db.select({ seq: syncItems.seq }).from(syncItems)).map((entry) => entry.seq).sort()).toEqual([1, 2])
  })
})

describe("device cap: joins at once", () => {
  it("lets exactly one of 4 joins at 9 devices commit", async () => {
    const account = await seedAccount()
    for (let i = 0; i < LIMITS.syncDevices - 1; i++) await join(account)

    const opened = await Promise.all(Array.from({ length: 4 }, () => call(handleSyncOpen, { handle: account.handle, auth: account.auth })))

    expect(opened.map((answer) => answer.status).sort()).toEqual([200, 409, 409, 409])
    expect(await db.$count(syncDevices)).toBe(LIMITS.syncDevices)
  })
})
