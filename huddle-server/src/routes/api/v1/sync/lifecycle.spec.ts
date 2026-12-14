import { execFile } from "node:child_process"
import { createHash, randomBytes } from "node:crypto"
import { promisify } from "node:util"
import { wordlist } from "@scure/bip39/wordlists/english.js"
import { and, eq } from "drizzle-orm"
import { describe, expect, it, vi } from "vitest"
import { createAccount, deleteIdleSync, pullAnswer, pushItems, signedInDevice } from "@/data-access/sync"
import { db, storageKey } from "@/db"
import { syncAccounts, syncDevices, syncItems, syncPasses, syncResetEvents, syncResets } from "@/db/schema"
import { enforceRate } from "@/lib/api"
import { LIMITS } from "@/lib/limits"
import { advanceClock, call, randomIp } from "@/tests/api"
import {
  bootstrapOwner,
  callBinary,
  create,
  item,
  join,
  makePass,
  newCode,
  pull,
  push,
  pushBody,
  reset,
  SETUP_CODE,
  seedAccount,
} from "@/tests/sync"
import { handleSyncDelete } from "./delete"
import { handleSyncDevices } from "./devices"
import { handleSyncOpen } from "./open"
import { handleSyncPass } from "./pass"
import { handleSyncPull } from "./pull"
import { handleSyncPullItems } from "./pull-items"
import { handleSyncSignOut } from "./sign-out"

const DAY_MS = 24 * 60 * 60 * 1000

async function accountOf(handle: string) {
  const [row] = await db.select().from(syncAccounts).where(eq(syncAccounts.handleHash, storageKey(handle)))
  return row
}

async function owners() {
  return (await db.select({ id: syncAccounts.id }).from(syncAccounts).where(eq(syncAccounts.owner, true))).map((row) => row.id)
}

/** Runs `pnpm sync:accounts` as the owner does in the Railway shell, against the test database. */
async function accountsScript(...args: string[]) {
  return (await promisify(execFile)("pnpm", ["--silent", "sync:accounts", ...args], { env: process.env })).stdout
}

describe("POST /api/v1/sync/open {create}", () => {
  it("answers 403 pass_or_setup_needed to a create with neither a pass nor a setup code", async () => {
    const answer = await call(handleSyncOpen, { ...newCode(), create: true })

    expect(answer).toMatchObject({ status: 403, body: { error: "pass_or_setup_needed" } })
    expect(await db.$count(syncAccounts)).toBe(0)
  })

  it("treats a blank pass or setup code as none: 403 pass_or_setup_needed, counted toward no create window", async () => {
    const owner = await bootstrapOwner()
    const passes = [await makePass(owner), await makePass(owner)]
    const ip = randomIp()

    const blank = [
      await call(handleSyncOpen, { ...newCode(), create: true, pass: "" }, { ip }),
      await call(handleSyncOpen, { ...newCode(), create: true, pass: "   " }, { ip }),
      await call(handleSyncOpen, { ...newCode(), create: true, bootstrap: "" }, { ip }),
      await call(handleSyncOpen, { ...newCode(), create: true, pass: " ", bootstrap: " " }, { ip }),
    ]

    expect(blank.map((answer) => [answer.status, answer.body.error])).toEqual(Array(4).fill([403, "pass_or_setup_needed"]))
    expect((await create({ pass: passes[0] }, ip)).status).toBe(200)
    expect((await create({ pass: passes[1] }, ip)).status).toBe(200)
  })

  it("refuses a pass and a setup code together with 400 pass_and_setup, counting it toward no create window", async () => {
    const owner = await bootstrapOwner()
    const pass = await makePass(owner)
    const ip = randomIp()

    const both = await call(handleSyncOpen, { ...newCode(), create: true, pass, bootstrap: "a stale setup code" }, { ip })

    expect(both).toMatchObject({ status: 400, body: { error: "pass_and_setup" } })
    const [row] = await db.select().from(syncPasses).where(eq(syncPasses.passHash, storageKey(pass)))
    expect(row.usedAt).toBeNull()
    expect((await create({ pass }, ip)).status).toBe(200)
    expect((await create({ pass: await makePass(owner) }, ip)).status).toBe(200)
  })

  it("creates the owner account by bootstrap while no owner exists, with this device on it", async () => {
    vi.stubEnv("HUDDLE_SYNC_BOOTSTRAP", SETUP_CODE)

    const created = await create({ bootstrap: SETUP_CODE })

    expect(created.status).toBe(200)
    expect(created.body).toEqual({ token: expect.any(String), device: expect.any(String), owner: true })
    const account = await accountOf(created.handle)
    expect(account).toMatchObject({
      owner: true,
      verifier: createHash("sha256").update(Buffer.from(created.auth, "base64url")).digest("hex"),
      keyVersion: 1,
      seq: 0,
    })
    expect(account.lineageId).toMatch(/^[A-Za-z0-9_-]{22}$/)
    expect((await pull(created.body.token)).next).toBe(0)
  })

  it.each([
    ["no HUDDLE_SYNC_BOOTSTRAP", "", SETUP_CODE],
    ["a wrong setup code", SETUP_CODE, "not-the-owner-setup-code-for-it"],
    ["a setup code of another length", SETUP_CODE, `${SETUP_CODE}!`],
  ])("refuses bootstrap with %s: 403 setup_code_wrong", async (_, configured, sent) => {
    vi.stubEnv("HUDDLE_SYNC_BOOTSTRAP", configured)

    expect(await create({ bootstrap: sent })).toMatchObject({ status: 403, body: { error: "setup_code_wrong" } })
    expect(await db.$count(syncAccounts)).toBe(0)
  })

  it("refuses an empty setup code while the server has none, below the route's blank check too", async () => {
    vi.stubEnv("HUDDLE_SYNC_BOOTSTRAP", "")
    const code = newCode()

    await expect(createAccount(code.handle, code.auth, { bootstrap: "" })).rejects.toMatchObject({ status: 403, code: "setup_code_wrong" })
    expect(await db.$count(syncAccounts)).toBe(0)
  })

  it("refuses bootstrap while an owner account exists: 409 owner_exists", async () => {
    await bootstrapOwner()

    expect(await create({ bootstrap: SETUP_CODE })).toMatchObject({ status: 409, body: { error: "owner_exists" } })
    expect(await db.$count(syncAccounts)).toBe(1)
  })

  it("allows bootstrap again once the owner account expired, and once it was deleted", async () => {
    const first = await bootstrapOwner()
    expect((await call(handleSyncSignOut, { token: first.token })).status).toBe(200)
    advanceClock(LIMITS.syncKeepMs + DAY_MS)
    await deleteIdleSync(new Date())
    const second = await create({ bootstrap: SETUP_CODE })
    const deleted = await call(handleSyncDelete, { handle: second.handle, auth: second.auth })
    const third = await create({ bootstrap: SETUP_CODE })

    expect(second).toMatchObject({ status: 200, body: { owner: true } })
    expect(deleted.status).toBe(200)
    expect(third).toMatchObject({ status: 200, body: { owner: true } })
    expect(await owners()).toEqual([(await accountOf(third.handle)).id])
  })

  it("creates an account with a pass in any case and spacing, once: a second create with it gets 403 pass_wrong", async () => {
    const owner = await bootstrapOwner()
    const pass = await makePass(owner)

    const first = await create({ pass: `  ${pass.toUpperCase().split(" ").join("   ")} ` })
    const second = await create({ pass })

    expect(first).toMatchObject({ status: 200, body: { owner: false } })
    expect(second).toMatchObject({ status: 403, body: { error: "pass_wrong" } })
    const [row] = await db.select().from(syncPasses).where(eq(syncPasses.passHash, storageKey(pass)))
    expect(row.usedAt).not.toBeNull()
    expect(row.lineageId).toBe((await accountOf(first.handle)).lineageId)
  })

  it("refuses an unknown pass and a pass 7 days old with 403 pass_wrong", async () => {
    const owner = await bootstrapOwner()
    const pass = await makePass(owner)
    const unknown = await create({ pass: "abandon ability able about" })
    advanceClock(LIMITS.syncPassMs + 1)

    expect(unknown).toMatchObject({ status: 403, body: { error: "pass_wrong" } })
    expect(await create({ pass })).toMatchObject({ status: 403, body: { error: "pass_wrong" } })
  })

  it("never takes over an existing account's code: 409 account_exists, and the account keeps its device", async () => {
    const owner = await bootstrapOwner()
    const pass = await makePass(owner)

    const answer = await call(handleSyncOpen, { handle: owner.handle, auth: owner.auth, create: true, pass })

    expect(answer).toMatchObject({ status: 409, body: { error: "account_exists" } })
    expect((await pull(owner.token)).status).toBe(200)
    expect(await db.$count(syncPasses, eq(syncPasses.passHash, storageKey(pass)))).toBe(1)
    const [row] = await db.select().from(syncPasses).where(eq(syncPasses.passHash, storageKey(pass)))
    expect(row.usedAt).toBeNull()
  })

  it("refuses the 41st account with 409 sync_full and keeps the pass, while a reset at 40 still succeeds", async () => {
    const owner = await bootstrapOwner()
    const pass = await makePass(owner)
    const seeded = []
    for (let i = 1; i < LIMITS.syncAccounts; i++) seeded.push(await seedAccount())

    const full = await create({ pass })
    const replaced = await reset(seeded[0])

    expect(full).toMatchObject({ status: 409, body: { error: "sync_full" } })
    const [row] = await db.select().from(syncPasses).where(eq(syncPasses.passHash, storageKey(pass)))
    expect(row.usedAt).toBeNull()
    expect(replaced.status).toBe(200)
    expect(await db.$count(syncAccounts)).toBe(LIMITS.syncAccounts)
  })

  it("refuses a 3rd create from one address in a day with 429, counting none without a pass or setup code", async () => {
    const owner = await bootstrapOwner()
    const passes = [await makePass(owner), await makePass(owner), await makePass(owner)]
    const ip = randomIp()
    for (let i = 0; i < 3; i++) expect((await call(handleSyncOpen, { ...newCode(), create: true }, { ip })).status).toBe(403)

    const answers = [await create({ pass: passes[0] }, ip), await create({ pass: passes[1] }, ip), await create({ pass: passes[2] }, ip)]

    expect(answers.map((answer) => answer.status)).toEqual([200, 200, 429])
  })
})

describe("POST /api/v1/sync/pass", () => {
  it("makes a 4-word pass on an owner device, good for 7 days, and stores only its hash", async () => {
    const owner = await bootstrapOwner()
    advanceClock(0)
    const now = Date.now()

    const made = await call(handleSyncPass, { handle: owner.handle, auth: owner.auth })

    expect(made.status).toBe(200)
    expect(made.body.expiresAt).toBe(now + LIMITS.syncPassMs)
    const words = (made.body.pass as string).split(" ")
    expect(words).toHaveLength(4)
    for (const word of words) expect(wordlist).toContain(word)
    expect(await db.select().from(syncPasses)).toEqual([
      { passHash: storageKey(made.body.pass), accountId: (await accountOf(owner.handle)).id, createdAt: new Date(now), expiresAt: new Date(now + LIMITS.syncPassMs), usedAt: null, lineageId: null },
    ])
  })

  it("refuses a pass to a non-owner account with 403 not_owner, and a wrong code with 401 wrong_code", async () => {
    const owner = await bootstrapOwner()
    const friend = await seedAccount()

    expect(await call(handleSyncPass, { handle: friend.handle, auth: friend.auth })).toMatchObject({ status: 403, body: { error: "not_owner" } })
    expect(await call(handleSyncPass, { handle: owner.handle, auth: newCode().auth })).toMatchObject({ status: 401, body: { error: "wrong_code" } })
    expect(await db.$count(syncPasses)).toBe(0)
  })

  it("makes 10 passes in 30 days and refuses the 11th with 429 until the first is 30 days old", async () => {
    const owner = await bootstrapOwner()
    for (let i = 0; i < LIMITS.syncPassesPerMonth; i++) await makePass(owner)

    const refused = await call(handleSyncPass, { handle: owner.handle, auth: owner.auth })
    advanceClock(LIMITS.syncMonthMs)

    expect(refused).toMatchObject({ status: 429, body: { error: "rate_limited" } })
    expect(Number(refused.headers.get("retry-after"))).toBe(LIMITS.syncMonthMs / 1000)
    expect((await call(handleSyncPass, { handle: owner.handle, auth: owner.auth })).status).toBe(200)
  })
})

describe("POST /api/v1/sync/reset", () => {
  it("replaces the account in one go: the new code opens it, the old account goes with its devices and items", async () => {
    const old = await seedAccount()
    const devices = [await join(old), await join(old)]
    await push(devices[0].token, 0, pushBody([item(300)]))

    const replaced = await reset(old)

    expect(replaced.status).toBe(200)
    expect(replaced.body).toEqual({ token: expect.any(String), device: expect.any(String), owner: false })
    const account = await accountOf(replaced.next.handle)
    expect(account).toMatchObject({
      lineageId: old.lineageId,
      owner: false,
      keyVersion: 1,
      seq: 0,
      bytes: 0,
      verifier: createHash("sha256").update(Buffer.from(replaced.next.auth, "base64url")).digest("hex"),
    })
    expect(await db.select({ id: syncDevices.id, nonceHash: syncDevices.nonceHash }).from(syncDevices).where(eq(syncDevices.accountId, account.id))).toEqual([
      { id: replaced.body.device, nonceHash: storageKey(replaced.deviceNonce) },
    ])
    expect(await accountOf(old.handle)).toBeUndefined()
    expect(await db.$count(syncItems)).toBe(0)
    expect(await db.$count(syncDevices)).toBe(1)
    expect((await pull(replaced.body.token)).next).toBe(0)
  })

  it("answers 410 to the old devices and the old code for 30 days, then 401", async () => {
    const old = await seedAccount()
    const device = await join(old)
    await reset(old)

    const gone = [
      (await callBinary(handleSyncPull, { token: device.token, after: 0 })).status,
      (await push(device.token, 0, pushBody([item(300)]))).status,
      (await callBinary(handleSyncPullItems, { token: device.token, items: [randomBytes(16).toString("base64url")] })).status,
      (await call(handleSyncDevices, { token: device.token })).status,
      (await call(handleSyncSignOut, { token: device.token })).status,
      (await call(handleSyncOpen, { handle: old.handle, auth: old.auth })).status,
      (await reset(old)).status,
    ]
    advanceClock(LIMITS.syncMonthMs + DAY_MS)
    await deleteIdleSync(new Date())

    expect(gone).toEqual([410, 410, 410, 410, 410, 410, 410])
    expect((await callBinary(handleSyncPull, { token: device.token, after: 0 })).status).toBe(401)
    expect(await call(handleSyncOpen, { handle: old.handle, auth: old.auth })).toMatchObject({ status: 401, body: { error: "wrong_code" } })
  })

  it("answers every open of a retired handle 410, never hiding it behind the failure window's 429", async () => {
    const old = await seedAccount()
    await reset(old)

    const opened = []
    for (let i = 0; i <= LIMITS.rate.syncOpenFailures.limit; i++) opened.push((await call(handleSyncOpen, { handle: old.handle, auth: old.auth })).status)

    expect(opened).toEqual(Array(LIMITS.rate.syncOpenFailures.limit + 1).fill(410))
  })

  it("answers a push or pull that lost the race to a reset 410, and one whose account was deleted 401", async () => {
    const old = await seedAccount()
    const resetDevice = await signedInDevice((await join(old)).token)
    const deleted = await seedAccount()
    const deletedDevice = await signedInDevice((await join(deleted)).token)
    await reset(old)
    await call(handleSyncDelete, { handle: deleted.handle, auth: deleted.auth })

    await expect(pushItems(resetDevice, 0, [item()], Buffer.from("head"))).rejects.toMatchObject({ status: 410, code: "reset" })
    await expect(pullAnswer(resetDevice, { after: 0 })).rejects.toMatchObject({ status: 410, code: "reset" })
    await expect(pushItems(deletedDevice, 0, [item()], Buffer.from("head"))).rejects.toMatchObject({ status: 401, code: "signed_out" })
    await expect(pullAnswer(deletedDevice, { after: 0 })).rejects.toMatchObject({ status: 401, code: "signed_out" })
  })

  it("refuses a create with the old code after a reset with 410", async () => {
    const owner = await bootstrapOwner()
    const pass = await makePass(owner)
    const old = await seedAccount()
    await reset(old)

    expect(await call(handleSyncOpen, { handle: old.handle, auth: old.auth, create: true, pass })).toMatchObject({ status: 410, body: { error: "reset" } })
  })

  it("answers 401 wrong_code to a wrong old code, and changes nothing", async () => {
    const old = await seedAccount()

    expect(await reset({ handle: old.handle, auth: newCode().auth })).toMatchObject({ status: 401, body: { error: "wrong_code" } })
    expect(await accountOf(old.handle)).toBeDefined()
    expect(await db.$count(syncResetEvents)).toBe(0)
  })

  it("resets the owner account, which keeps owner and leaves exactly one owner row", async () => {
    const owner = await bootstrapOwner()

    const replaced = await reset(owner)

    expect(replaced).toMatchObject({ status: 200, body: { owner: true } })
    expect(await owners()).toEqual([(await accountOf(replaced.next.handle)).id])
  })

  it("leaves everything as it was when the reset fails midway: a new code that is taken gets 409 account_exists", async () => {
    const owner = await bootstrapOwner()
    const other = await seedAccount()

    const refused = await reset(owner, { next: { handle: other.handle, auth: other.auth } })

    expect(refused).toMatchObject({ status: 409, body: { error: "account_exists" } })
    expect(await accountOf(owner.handle)).toMatchObject({ owner: true })
    expect((await pull(owner.token)).status).toBe(200)
    expect(await db.$count(syncResets)).toBe(0)
    expect(await db.$count(syncResetEvents)).toBe(0)
  })

  it.each([1, 2])(
    "lets a %i-device lineage reset 3 times in 30 days, writing one event each, and answers the 4th 429",
    async (deviceCount) => {
      let code: { handle: string; auth: string } = await seedAccount()
      const { lineageId } = await accountOf(code.handle)
      for (let i = 1; i < deviceCount; i++) await join(code)
      const statuses = []
      for (let i = 0; i < LIMITS.syncResetsPerMonth; i++) {
        const replaced = await reset(code)
        statuses.push(replaced.status)
        code = replaced.next
        for (let j = 1; j < deviceCount; j++) await join(code)
      }

      const fourth = await reset(code)

      expect(statuses).toEqual([200, 200, 200])
      expect(fourth).toMatchObject({ status: 429, body: { error: "rate_limited" } })
      expect(Number(fourth.headers.get("retry-after"))).toBe(LIMITS.syncMonthMs / 1000)
      expect(await db.$count(syncResetEvents, eq(syncResetEvents.lineageId, lineageId))).toBe(LIMITS.syncResetsPerMonth)
    },
  )

  it("counts resets from Postgres, so the limits outlive a deploy: per lineage and per address", async () => {
    const byLineage = await seedAccount()
    const byAddress = await seedAccount()
    const ip = randomIp()
    const at = new Date(Date.now() - DAY_MS)
    for (let i = 0; i < LIMITS.syncResetsPerMonth; i++) {
      await db.insert(syncResetEvents).values([
        { lineageId: byLineage.lineageId, addressHash: storageKey(randomIp()), at },
        { lineageId: randomBytes(16).toString("base64url"), addressHash: storageKey(ip), at },
      ])
    }

    expect((await reset(byLineage)).status).toBe(429)
    expect((await reset(byAddress, { ip })).status).toBe(429)
    expect((await reset(byAddress)).status).toBe(200)
  })

  it("no longer counts resets 30 days old that the cleanup has not removed yet", async () => {
    const old = await seedAccount()
    const ip = randomIp()
    const at = new Date(Date.now() - LIMITS.syncMonthMs - 1000)
    for (let i = 0; i < LIMITS.syncResetsPerMonth; i++) {
      await db.insert(syncResetEvents).values({ lineageId: old.lineageId, addressHash: storageKey(ip), at })
    }

    expect((await reset(old, { ip })).status).toBe(200)
  })

  it("answers the 4th reset from one address in 30 days 429, across lineages", async () => {
    const ip = randomIp()
    const statuses = []
    for (let i = 0; i <= LIMITS.syncResetsPerMonth; i++) statuses.push((await reset(await seedAccount(), { ip })).status)

    expect(statuses).toEqual([200, 200, 200, 429])
  })

  it.each([
    ["pushes", (lineage: string) => `sync-pushes:${lineage}`, LIMITS.rate.syncPushes],
    ["pushed bytes", (lineage: string) => `sync-push-bytes:${lineage}`, LIMITS.rate.syncPushBytesDay],
  ] as const)("keeps the lineage's %s window across a reset", async (_, key, rule) => {
    const old = await seedAccount()
    enforceRate(key(old.lineageId), rule, rule.limit)

    const replaced = await reset(old)

    expect((await push(replaced.body.token, 0, pushBody([item(300)]))).status).toBe(429)
  })

  it("lets open with the new code and the reset's nonce take over its device row with a fresh token, until a pull", async () => {
    const replaced = await reset(await seedAccount())
    const resumed = await call(handleSyncOpen, { ...replaced.next, deviceNonce: replaced.deviceNonce })

    expect(resumed).toMatchObject({ status: 200, body: { device: replaced.body.device, owner: false } })
    expect(resumed.body.token).not.toBe(replaced.body.token)
    expect(await db.$count(syncDevices)).toBe(1)
    expect((await callBinary(handleSyncPull, { token: replaced.body.token, after: 0 })).status).toBe(401)
    await pull(resumed.body.token)
    const [row] = await db.select().from(syncDevices).where(eq(syncDevices.id, replaced.body.device))
    expect(row.nonceHash).toBeNull()
    const later = await call(handleSyncOpen, { ...replaced.next, deviceNonce: replaced.deviceNonce })
    expect(later.body.device).not.toBe(replaced.body.device)
    expect(await db.$count(syncDevices)).toBe(2)
  })
})

describe("open's 20 an hour per address", () => {
  it("also counts reset, pass, delete and signing out another device, and refuses them past it with 429, changing nothing", async () => {
    const owner = await bootstrapOwner()
    const account = await seedAccount()
    const [kept, other] = [await join(account), await join(account)]
    const ip = randomIp()
    for (let i = 0; i < LIMITS.rate.syncOpen.limit; i++) await call(handleSyncOpen, newCode(), { ip })

    const refused = [
      (await reset(account, { ip })).status,
      (await call(handleSyncPass, { handle: owner.handle, auth: owner.auth }, { ip })).status,
      (await call(handleSyncDelete, { handle: account.handle, auth: account.auth }, { ip })).status,
      (await call(handleSyncSignOut, { handle: account.handle, auth: account.auth, device: other.device }, { ip })).status,
    ]

    expect(refused).toEqual([429, 429, 429, 429])
    expect(await accountOf(account.handle)).toBeDefined()
    expect(await db.$count(syncPasses)).toBe(0)
    expect((await pull(other.token)).status).toBe(200)
    expect((await call(handleSyncSignOut, { token: kept.token }, { ip })).status).toBe(200)
  })
})

describe("POST /api/v1/sync/sign-out", () => {
  it("signs this device out with its token; the account stays and its code joins again", async () => {
    const account = await seedAccount()
    const device = await join(account)

    const signedOut = await call(handleSyncSignOut, { token: device.token })

    expect(signedOut).toEqual({ status: 200, body: {}, headers: expect.anything() })
    expect((await callBinary(handleSyncPull, { token: device.token, after: 0 })).status).toBe(401)
    expect(await db.$count(syncDevices)).toBe(0)
    expect(await accountOf(account.handle)).toBeDefined()
    expect((await call(handleSyncOpen, { handle: account.handle, auth: account.auth })).status).toBe(200)
  })

  it("signs another device of the account out with the code, and never one of another account (404)", async () => {
    const a = await seedAccount()
    const b = await seedAccount()
    const [kept, signedOut] = [await join(a), await join(a)]
    const theirs = await join(b)

    const answer = await call(handleSyncSignOut, { handle: a.handle, auth: a.auth, device: signedOut.device })
    const notOurs = await call(handleSyncSignOut, { handle: a.handle, auth: a.auth, device: theirs.device })
    const wrongCode = await call(handleSyncSignOut, { handle: a.handle, auth: b.auth, device: kept.device })

    expect(answer.status).toBe(200)
    expect((await callBinary(handleSyncPull, { token: signedOut.token, after: 0 })).status).toBe(401)
    expect(notOurs).toMatchObject({ status: 404, body: { error: "not_found" } })
    expect(wrongCode).toMatchObject({ status: 401, body: { error: "wrong_code" } })
    expect((await pull(kept.token)).status).toBe(200)
    expect((await pull(theirs.token)).status).toBe(200)
  })
})

describe("POST /api/v1/sync/delete", () => {
  it("deletes the account at once with its devices and items, with the right code only", async () => {
    const account = await seedAccount()
    const device = await join(account)
    await push(device.token, 0, pushBody([item(300)]))

    const wrong = await call(handleSyncDelete, { handle: account.handle, auth: newCode().auth })
    const deleted = await call(handleSyncDelete, { handle: account.handle, auth: account.auth })

    expect(wrong).toMatchObject({ status: 401, body: { error: "wrong_code" } })
    expect(deleted).toMatchObject({ status: 200, body: {} })
    expect(await accountOf(account.handle)).toBeUndefined()
    expect(await db.$count(syncItems)).toBe(0)
    expect((await callBinary(handleSyncPull, { token: device.token, after: 0 })).status).toBe(401)
    expect((await call(handleSyncOpen, { handle: account.handle, auth: account.auth })).status).toBe(401)
  })
})

describe("deleteIdleSync, Y1b rows", () => {
  it("deletes reset rows and reset events after 30 days, unused passes after 30 days, and used passes once their lineage is gone", async () => {
    const kept = await seedAccount()
    const old = new Date(Date.now() - LIMITS.syncMonthMs - DAY_MS)
    const recent = new Date(Date.now() - DAY_MS)
    await db.insert(syncResets).values([
      { hash: storageKey("old"), what: "token", resetAt: old },
      { hash: storageKey("recent"), what: "handle", resetAt: recent },
    ])
    await db.insert(syncResetEvents).values([
      { lineageId: "a", addressHash: "x", at: old },
      { lineageId: "b", addressHash: "y", at: recent },
    ])
    const pass = (hash: string, createdAt: Date, lineageId: string | null) => ({
      passHash: storageKey(hash),
      accountId: null,
      createdAt,
      expiresAt: new Date(createdAt.getTime() + LIMITS.syncPassMs),
      usedAt: lineageId ? createdAt : null,
      lineageId,
    })
    await db
      .insert(syncPasses)
      .values([pass("unused old", old, null), pass("unused recent", recent, null), pass("used gone", old, "gone"), pass("used kept", old, kept.lineageId)])

    const deleted = await deleteIdleSync(new Date())

    expect(deleted).toEqual({ devices: 0, accounts: 0, resets: 1, resetEvents: 1, passes: 2 })
    expect((await db.select({ hash: syncResets.hash }).from(syncResets)).map((row) => row.hash)).toEqual([storageKey("recent")])
    expect((await db.select({ hash: syncPasses.passHash }).from(syncPasses)).map((row) => row.hash).sort()).toEqual(
      [storageKey("unused recent"), storageKey("used kept")].sort(),
    )
  })
})

describe("pnpm sync:accounts", () => {
  it("lists every account with its owner flag, devices and whose pass made it, marking accounts with no devices", async () => {
    const owner = await bootstrapOwner()
    const friend = await create({ pass: await makePass(owner) })
    const idle = await seedAccount()
    const ids = { owner: (await accountOf(owner.handle)).id, friend: (await accountOf(friend.handle)).id }

    const listed = await accountsScript()
    expect(await accountsScript("list")).toBe(listed)

    expect(listed).toMatch(new RegExp(`^${ids.owner} owner .*devices=1 pass=-$`, "m"))
    expect(listed).toMatch(new RegExp(`^${ids.friend} - .*devices=1 pass=${ids.owner}$`, "m"))
    expect(listed).toMatch(new RegExp(`^${idle.id} - .*devices=0 \\(no devices\\) pass=-$`, "m"))
  })

  it("deletes one account by id, and fails on an unknown id", async () => {
    const doomed = await seedAccount()
    const kept = await seedAccount()

    expect(await accountsScript("delete", doomed.id)).toBe(`deleted ${doomed.id}\n`)
    await expect(accountsScript("delete", doomed.id)).rejects.toMatchObject({ code: 1, stderr: `no such account: ${doomed.id}\n` })
    expect((await db.select({ id: syncAccounts.id }).from(syncAccounts)).map((row) => row.id)).toEqual([kept.id])
  })

  it("prints a pass that creates an account", async () => {
    const printed = (await accountsScript("pass")).trim()

    expect(printed.split(" ").every((word) => wordlist.includes(word))).toBe(true)
    expect(await create({ pass: printed })).toMatchObject({ status: 200, body: { owner: false } })
    expect(await accountsScript()).toMatch(/ devices=1 pass=script$/m)
  })

  it("moves the owner with set-owner, leaving exactly one; an unknown id fails and leaves the owner", async () => {
    const owner = await bootstrapOwner()
    const next = await seedAccount()

    const moved = await accountsScript("set-owner", next.id)
    const unknown = await accountsScript("set-owner", "no-such-account").then(
      () => "exit 0",
      (error: { code?: number; stderr?: string }) => `exit ${error.code}: ${error.stderr?.trim()}`,
    )

    expect(moved).toBe(`owner is now ${next.id}\n`)
    expect(unknown).toBe("exit 1: no such account: no-such-account")
    expect(await owners()).toEqual([next.id])
    expect(await accountOf(owner.handle)).toMatchObject({ owner: false })
  })
})

describe("the device id in the reset rows", () => {
  it("answers 410 to each of the old account's tokens, and writes one 410 row per token plus the handle", async () => {
    const old = await seedAccount()
    const devices = [await join(old), await join(old), await join(old)]

    await reset(old)

    expect(await db.$count(syncResets, eq(syncResets.what, "token"))).toBe(devices.length)
    expect(await db.$count(syncResets, and(eq(syncResets.what, "handle"), eq(syncResets.hash, storageKey(old.handle))))).toBe(1)
    for (const device of devices) expect((await callBinary(handleSyncPull, { token: device.token, after: 0 })).status).toBe(410)
  })
})
