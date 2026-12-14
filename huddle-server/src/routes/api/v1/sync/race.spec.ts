import { describe, expect, it } from "vitest"
import { db } from "@/db"
import { syncAccounts, syncDevices, syncItems } from "@/db/schema"
import { LIMITS } from "@/lib/limits"
import { call } from "@/tests/api"
import { item, join, push, pushBody, seedAccount } from "@/tests/sync"
import { handleSyncOpen } from "./open"

// Only on a real Postgres (`pnpm test:race`, vitest.pg.config.ts). PGlite runs one transaction at a time, so it cannot
// show a lock missing, and its socket server mixes up the protocol of calls at once outside a transaction (Postgres
// errors 26000 and 34000, answers handed to the wrong call).
const notOnRealPostgres = !process.env.HUDDLE_RACE_DATABASE_URL

describe.skipIf(notOnRealPostgres)("SeqRaceTest: pushes to one account at once", () => {
  it("lets exactly one of 8 pushes from one seq commit and refuses the rest with 409 pull_first", async () => {
    const account = await seedAccount()
    const devices = []
    for (let i = 0; i < 8; i++) devices.push(await join(account))

    const pushed = await Promise.all(devices.map((device) => push(device.token, 0, pushBody([item(), item()]))))

    expect(pushed.map((answer) => answer.status).sort()).toEqual([200, 409, 409, 409, 409, 409, 409, 409])
    expect(pushed.find((answer) => answer.status === 200)?.body).toEqual({ seqs: [1, 2] })
    const [row] = await db.select({ seq: syncAccounts.seq }).from(syncAccounts)
    expect(row.seq).toBe(2)
    expect((await db.select({ seq: syncItems.seq }).from(syncItems)).map((entry) => entry.seq).sort()).toEqual([1, 2])
  })
})

describe.skipIf(notOnRealPostgres)("device cap: joins at once", () => {
  it("lets exactly one of 4 joins at 9 devices commit", async () => {
    const account = await seedAccount()
    for (let i = 0; i < LIMITS.syncDevices - 1; i++) await join(account)

    const opened = await Promise.all(Array.from({ length: 4 }, () => call(handleSyncOpen, { handle: account.handle, auth: account.auth })))

    expect(opened.map((answer) => answer.status).sort()).toEqual([200, 409, 409, 409])
    expect(await db.$count(syncDevices)).toBe(LIMITS.syncDevices)
  })
})
