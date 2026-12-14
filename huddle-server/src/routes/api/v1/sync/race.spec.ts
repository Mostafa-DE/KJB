import { randomBytes } from "node:crypto"
import { setTimeout as sleep } from "node:timers/promises"
import { eq } from "drizzle-orm"
import { describe, expect, it } from "vitest"
import { completePull, deleteIdleSync } from "@/data-access/sync"
import { db } from "@/db"
import { syncAccounts, syncDevices, syncItems } from "@/db/schema"
import { LIMITS } from "@/lib/limits"
import { call } from "@/tests/api"
import { item, join, pull, push, pushBody, seedAccount } from "@/tests/sync"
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

describe.skipIf(notOnRealPostgres)("pull snapshot: a push committing in the middle of a pull", () => {
  it("answers the head and the items of one moment", async () => {
    const account = await seedAccount()
    const device = await join(account)
    const kept = item()
    const head = (seq: number) => Buffer.from(`head ${seq}`)
    await push(device.token, 0, pushBody([kept], head(1)))
    // Holds the items table, so the pull reads the account and then waits on its items.
    const blocker = await db.$client.connect()
    await blocker.query("begin")
    await blocker.query("lock table sync_items in access exclusive mode")

    const pulling = pull(device.token)
    for (let waited = 0; ; waited += 10) {
      const { rows } = await db.$client.query("select count(*)::int as waiting from pg_locks where not granted and relation = 'sync_items'::regclass")
      if (rows[0].waiting > 0) break
      if (waited > 5000) throw new Error("the pull never waited on the items")
      await sleep(10)
    }
    // A push lands meanwhile: the item re-written at seq 2 with its head.
    await blocker.query("update sync_items set seq = 2, blob = $1 where account_id = $2", [Buffer.from("newer"), account.id])
    await blocker.query("update sync_accounts set seq = 2, head = $1 where id = $2", [head(2), account.id])
    await blocker.query("commit")
    blocker.release()
    const answer = await pulling

    expect(answer).toMatchObject({ next: 1, head: head(1) })
    expect(answer.items.map((entry) => [entry.seq, entry.sealed])).toEqual([[1, kept.sealed]])
  })
})

describe.skipIf(notOnRealPostgres)("retention: a join while the cleanup runs", () => {
  it("keeps a device-less account 180 days idle when a device joins it while the cleanup waits on it", async () => {
    const account = await seedAccount()
    await db
      .update(syncAccounts)
      .set({ lastPulled: new Date(Date.now() - LIMITS.syncKeepMs - 24 * 60 * 60 * 1000) })
      .where(eq(syncAccounts.id, account.id))
    // A join holding the account's row lock, its device row written but not yet committed.
    const joining = await db.$client.connect()
    await joining.query("begin")
    await joining.query("select id from sync_accounts where id = $1 for update", [account.id])
    await joining.query("insert into sync_devices (id, account_id, token_hash, created_at, last_pulled) values ($1, $2, $3, now(), now())", [
      randomBytes(16).toString("base64url"),
      account.id,
      randomBytes(32).toString("hex"),
    ])

    let settled = false
    const cleaning = deleteIdleSync(new Date()).finally(() => {
      settled = true
    })
    for (let waited = 0; !settled; waited += 10) {
      const { rows } = await db.$client.query(
        "select count(*)::int as waiting from pg_stat_activity where wait_event_type = 'Lock' and datname = current_database()",
      )
      if (rows[0].waiting > 0) break
      if (waited > 5000) throw new Error("the cleanup never reached the account")
      await sleep(10)
    }
    await joining.query("commit")
    joining.release()
    await cleaning

    expect(await db.$count(syncAccounts, eq(syncAccounts.id, account.id))).toBe(1)
    expect(await db.$count(syncDevices, eq(syncDevices.accountId, account.id))).toBe(1)
  })
})

describe.skipIf(notOnRealPostgres)("lock order: a device's final pull while its push holds the account", () => {
  it("waits for the push instead of deadlocking with it", async () => {
    const account = await seedAccount()
    const device = await join(account)
    // A push in flight: it holds the account row, and writes the device row last.
    const pushing = await db.$client.connect()
    await pushing.query("begin")
    await pushing.query("select id from sync_accounts where id = $1 for update", [account.id])

    let settled = false
    const completing = completePull({ id: device.device, accountId: account.id, lineageId: account.lineageId }, 0).finally(() => {
      settled = true
    })
    for (let waited = 0; !settled; waited += 10) {
      const { rows } = await db.$client.query(
        "select count(*)::int as waiting from pg_stat_activity where wait_event_type = 'Lock' and datname = current_database()",
      )
      if (rows[0].waiting > 0) break
      if (waited > 5000) throw new Error("the pull never waited on the push")
      await sleep(10)
    }
    const pushed = pushing.query("update sync_devices set pulled_to = 0 where id = $1", [device.device]).then(
      () => "written",
      (error: { code?: string }) => error.code,
    )
    const pushOutcome = await pushed
    await pushing.query(pushOutcome === "written" ? "commit" : "rollback")
    pushing.release()

    expect(pushOutcome).toBe("written")
    await expect(completing).resolves.toBeUndefined()
  })
})
