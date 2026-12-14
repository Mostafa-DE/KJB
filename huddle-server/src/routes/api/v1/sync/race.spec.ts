import { randomBytes } from "node:crypto"
import { setTimeout as sleep } from "node:timers/promises"
import { eq } from "drizzle-orm"
import { describe, expect, it, vi } from "vitest"
import { completePull, deleteIdleSync, makeScriptPass, pushItems, setOwner } from "@/data-access/sync"
import { db, storageKey } from "@/db"
import { syncAccounts, syncDevices, syncItems, syncPasses, syncResetEvents } from "@/db/schema"
import { LIMITS } from "@/lib/limits"
import { call, randomIp } from "@/tests/api"
import { bootstrapOwner, create, item, join, makePass, pull, push, pushBody, reset, SETUP_CODE, seedAccount } from "@/tests/sync"
import { handleSyncOpen } from "./open"
import { handleSyncPass } from "./pass"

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

describe.skipIf(notOnRealPostgres)("SeqRaceTest: two pushes from one seq, both inside their transactions", () => {
  it("lets the second see the first's seq and refuse with pull_first", async () => {
    const account = await seedAccount()
    const devices = [await join(account), await join(account)]
    // Holds the items table, so each push stops at its first read of items, after it has read the account.
    const blocker = await db.$client.connect()
    await blocker.query("begin")
    await blocker.query("lock table sync_items in access exclusive mode")

    const pushing = devices.map((device) =>
      pushItems({ id: device.device, accountId: account.id, lineageId: account.lineageId, tokenHash: storageKey(device.token) }, 0, [item()], Buffer.from("head")),
    )
    for (let waited = 0; ; waited += 10) {
      const { rows } = await db.$client.query(
        "select count(*)::int as waiting from pg_stat_activity where wait_event_type = 'Lock' and datname = current_database()",
      )
      if (rows[0].waiting >= 2) break
      if (waited > 5000) throw new Error("the pushes never both waited")
      await sleep(10)
    }
    await blocker.query("commit")
    blocker.release()
    const pushed = await Promise.all(pushing)

    expect(pushed.map((answer) => answer.outcome).sort()).toEqual(["pull_first", "pushed"])
    expect(await db.$count(syncItems)).toBe(1)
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
    const completing = completePull({ id: device.device, accountId: account.id, lineageId: account.lineageId, tokenHash: storageKey(device.token) }, 0).finally(() => {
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

describe.skipIf(notOnRealPostgres)("PassTest: bootstraps at once", () => {
  it("gives exactly one owner, and the others get 409 owner_exists", async () => {
    vi.stubEnv("HUDDLE_SYNC_BOOTSTRAP", SETUP_CODE)

    const created = await Promise.all(Array.from({ length: 4 }, () => create({ bootstrap: SETUP_CODE })))

    expect(created.map((answer) => [answer.status, answer.body.error])).toEqual(
      expect.arrayContaining([[200, undefined], [409, "owner_exists"], [409, "owner_exists"], [409, "owner_exists"]]),
    )
    expect(await db.$count(syncAccounts, eq(syncAccounts.owner, true))).toBe(1)
    expect(await db.$count(syncAccounts)).toBe(1)
  })
})

describe.skipIf(notOnRealPostgres)("AccountCapTest: creates at once at 39 accounts", () => {
  it("lets exactly one commit and refuses the others with 409 sync_full", async () => {
    const owner = await bootstrapOwner()
    const passes = []
    for (let i = 0; i < 4; i++) passes.push(await makePass(owner))
    for (let i = 2; i < LIMITS.syncAccounts; i++) await seedAccount()

    const created = await Promise.all(passes.map((pass) => create({ pass })))

    expect(created.map((answer) => answer.status).sort()).toEqual([200, 409, 409, 409])
    expect(await db.$count(syncAccounts)).toBe(LIMITS.syncAccounts)
  })
})

describe.skipIf(notOnRealPostgres)("ResetTest: resets at once", () => {
  it("lets one of two resets of one account commit; the other gets 410", async () => {
    const old = await seedAccount()

    const replaced = await Promise.all([reset(old), reset(old)])

    expect(replaced.map((answer) => [answer.status, answer.body.error]).sort()).toEqual([
      [200, undefined],
      [410, "reset"],
    ])
    expect(await db.$count(syncAccounts)).toBe(1)
    expect(await db.$count(syncResetEvents)).toBe(1)
  })

  it("lets exactly one of several resets from one address commit when 2 are already counted there", async () => {
    const ip = randomIp()
    for (let i = 0; i < LIMITS.syncResetsPerMonth - 1; i++) expect((await reset(await seedAccount(), { ip })).status).toBe(200)
    const accounts = []
    for (let i = 0; i < 4; i++) accounts.push(await seedAccount())

    const replaced = await Promise.all(accounts.map((account) => reset(account, { ip })))

    expect(replaced.map((answer) => answer.status).sort()).toEqual([200, 429, 429, 429])
    expect(await db.$count(syncResetEvents, eq(syncResetEvents.addressHash, storageKey(ip)))).toBe(LIMITS.syncResetsPerMonth)
  })
})

describe.skipIf(notOnRealPostgres)("PassTest: passes at once at 9 this month", () => {
  it("makes exactly one more from the owner's devices and the owner script together, and refuses the others with 429", async () => {
    const owner = await bootstrapOwner()
    for (let i = 1; i < LIMITS.syncPassesPerMonth; i++) await makePass(owner)
    const fromDevice = () => call(handleSyncPass, { handle: owner.handle, auth: owner.auth })
    const fromScript = () => makeScriptPass().then(() => ({ status: 200 }), (error: { status: number }) => ({ status: error.status }))

    const made = await Promise.all([fromDevice(), fromScript(), fromDevice(), fromScript()])

    expect(made.map((answer) => answer.status).sort()).toEqual([200, 429, 429, 429])
    expect(await db.$count(syncPasses)).toBe(LIMITS.syncPassesPerMonth)
  })
})

describe.skipIf(notOnRealPostgres)("ResetTest: set-owner twice at once", () => {
  it("lets both commit one after the other, leaving exactly one owner", async () => {
    await seedAccount({ owner: true })
    const next = [await seedAccount(), await seedAccount()]

    await Promise.all(next.map((account) => setOwner(account.id)))

    const owners = await db.select({ id: syncAccounts.id }).from(syncAccounts).where(eq(syncAccounts.owner, true))
    expect(owners).toHaveLength(1)
    expect(next.map((account) => account.id)).toContain(owners[0].id)
  })
})

describe.skipIf(notOnRealPostgres)("lock order: set-owner while the cleanup locks idle accounts", () => {
  it("waits for the cleanup instead of deadlocking with it", async () => {
    // Three idle accounts in id order: the owner, one between, and the target. The two with devices stay.
    const [owner, between, target] = ["sync-a", "sync-m", "sync-z"]
    for (const id of [owner, between, target]) {
      const seeded = await seedAccount({ owner: id === owner })
      await db
        .update(syncAccounts)
        .set({ id, lastPulled: new Date(Date.now() - LIMITS.syncKeepMs - 24 * 60 * 60 * 1000) })
        .where(eq(syncAccounts.id, seeded.id))
      if (id !== between) await join(seeded)
    }
    // Holds the middle account, so the cleanup takes the owner's row and then waits here.
    const blocker = await db.$client.connect()
    await blocker.query("begin")
    await blocker.query("select id from sync_accounts where id = $1 for update", [between])
    const waitForLockWaits = async (count: number) => {
      for (let waited = 0; ; waited += 10) {
        const { rows } = await db.$client.query(
          "select count(*)::int as waiting from pg_stat_activity where wait_event_type = 'Lock' and datname = current_database()",
        )
        if (rows[0].waiting >= count) return
        if (waited > 5000) throw new Error(`fewer than ${count} lock waits`)
        await sleep(10)
      }
    }

    const outcome = (work: Promise<unknown>) => work.then(() => "done", (error: { code?: string; cause?: { code?: string } }) => error.cause?.code ?? error.code)
    const cleaning = outcome(deleteIdleSync(new Date()))
    await waitForLockWaits(1)
    const moving = outcome(setOwner(target))
    await waitForLockWaits(2)
    await blocker.query("commit")
    blocker.release()

    expect(await Promise.all([cleaning, moving])).toEqual(["done", "done"])
    expect((await db.select({ id: syncAccounts.id }).from(syncAccounts).where(eq(syncAccounts.owner, true))).map((row) => row.id)).toEqual([target])
  })
})
