import { randomBytes } from "node:crypto"
import { eq } from "drizzle-orm"
import { describe, expect, it, vi } from "vitest"
import { DEVICE_KIND, deleteIdleSync, pullAnswer, signedInDevice, syncStoreIsFull } from "@/data-access/sync"
import { db, storageKey } from "@/db"
import { syncAccounts, syncDevices, syncItems } from "@/db/schema"
import { enforceRate } from "@/lib/api"
import { LIMITS } from "@/lib/limits"
import { advanceClock, call, randomIp } from "@/tests/api"
import { callBinary, FULL_ITEM_BYTES, item, join, pull, push, pushBody, seedAccount } from "@/tests/sync"
import { handleSyncDevices } from "./devices"
import { handleSyncOpen } from "./open"
import { handleSyncPull } from "./pull"
import { handleSyncPullItems } from "./pull-items"

const MIB = 1024 * 1024
const DAY_MS = 24 * 60 * 60 * 1000

async function accountRow(id: string) {
  const [row] = await db.select().from(syncAccounts).where(eq(syncAccounts.id, id))
  return row
}

describe("POST /api/v1/sync/open", () => {
  it("joins an account: a new token, the server device id and the owner flag", async () => {
    const account = await seedAccount()
    const owner = await seedAccount({ owner: true })

    const joined = await call(handleSyncOpen, { handle: account.handle, auth: account.auth })
    const ownerJoined = await call(handleSyncOpen, { handle: owner.handle, auth: owner.auth })

    expect(joined.status).toBe(200)
    expect(joined.body).toEqual({ token: expect.stringMatching(/^[A-Za-z0-9_-]{43}$/), device: expect.stringMatching(/^[A-Za-z0-9_-]{22}$/), owner: false })
    expect(ownerJoined.body.owner).toBe(true)
    expect(joined.headers.get("cache-control")).toBe("no-store")
  })

  it("answers the same 401 for a handle with no account and for a wrong auth", async () => {
    const account = await seedAccount()

    const unknown = await call(handleSyncOpen, { handle: randomBytes(16).toString("base64url"), auth: account.auth })
    const wrong = await call(handleSyncOpen, { handle: account.handle, auth: randomBytes(32).toString("base64url") })

    expect(unknown).toMatchObject({ status: 401, body: { error: "wrong_code" } })
    expect(wrong.status).toBe(unknown.status)
    expect(wrong.body).toEqual(unknown.body)
    expect(await db.$count(syncDevices)).toBe(0)
  })

  it("stores only the SHA-256 of the token, and a new device row per join", async () => {
    const account = await seedAccount()

    const first = await join(account)
    const second = await join(account)

    const rows = await db.select().from(syncDevices).where(eq(syncDevices.accountId, account.id))
    expect(rows.map((row) => row.tokenHash).sort()).toEqual([storageKey(first.token), storageKey(second.token)].sort())
    expect(rows.map((row) => row.id).sort()).toEqual([first.device, second.device].sort())
    expect(JSON.stringify(rows)).not.toContain(first.token)
    expect(first.token).not.toBe(second.token)
  })

  it("refuses a bad handle or auth shape", async () => {
    const account = await seedAccount()

    expect(await call(handleSyncOpen, { handle: `${account.handle}A`, auth: account.auth })).toMatchObject({ status: 400, body: { field: "handle" } })
    expect(await call(handleSyncOpen, { handle: account.handle, auth: "short" })).toMatchObject({ status: 400, body: { field: "auth" } })
  })

  it("allows 20 opens an hour from one address", async () => {
    const ip = randomIp()
    for (let i = 0; i < LIMITS.rate.syncOpen.limit; i++) {
      const opened = await call(handleSyncOpen, { handle: randomBytes(16).toString("base64url"), auth: randomBytes(32).toString("base64url") }, { ip })
      expect(opened.status).toBe(401)
    }

    const refused = await call(handleSyncOpen, { handle: randomBytes(16).toString("base64url"), auth: randomBytes(32).toString("base64url") }, { ip })

    expect(refused.status).toBe(429)
    expect(Number(refused.headers.get("retry-after"))).toBeGreaterThan(0)
  })

  it("refuses a handle after 10 wrong codes in an hour, the right code too, while others still open", async () => {
    const account = await seedAccount()
    const other = await seedAccount()
    await join(account)
    for (let i = 0; i < LIMITS.rate.syncOpenFailures.limit; i++) {
      expect((await call(handleSyncOpen, { handle: account.handle, auth: randomBytes(32).toString("base64url") })).status).toBe(401)
    }

    const right = await call(handleSyncOpen, { handle: account.handle, auth: account.auth })
    await join(other)

    expect(right.status).toBe(429)
  })

  it("refuses an 11th device with 409, evicts none, and names the 3 longest unseen with their sealed device items", async () => {
    const account = await seedAccount()
    const devices = []
    for (let i = 0; i < LIMITS.syncDevices; i++) {
      advanceClock(1000)
      devices.push(await join(account))
    }
    const sealedOf = new Map<string, { id: Buffer; sealed: Buffer }>()
    for (const [seq, device] of devices.entries()) {
      const own = item(256, DEVICE_KIND)
      sealedOf.set(device.device, own)
      expect((await push(device.token, seq, pushBody([own]))).status).toBe(200)
    }
    // Unseen longest: the eighth, then the fifth, then the ninth, an order neither joins nor row order give.
    const unseen = [devices[7], devices[4], devices[8]]
    for (const [daysAgo, device] of unseen.map((device, index) => [3 - index, device] as const)) {
      await db.update(syncDevices).set({ lastPulled: new Date(Date.now() - daysAgo * DAY_MS) }).where(eq(syncDevices.id, device.device))
    }

    const refused = await call(handleSyncOpen, { handle: account.handle, auth: account.auth })

    expect(refused.status).toBe(409)
    expect(refused.body.error).toBe("too_many_devices")
    expect(refused.body.devices.map((entry: { id: string }) => entry.id)).toEqual(unseen.map((device) => device.device))
    for (const entry of refused.body.devices as Array<{ id: string; lastPulled: number; item: { id: string; keyVersion: number; data: string } }>) {
      const [row] = await db.select().from(syncDevices).where(eq(syncDevices.id, entry.id))
      expect(entry.lastPulled).toBe(row.lastPulled.getTime())
      expect(entry.item).toEqual({
        id: sealedOf.get(entry.id)?.id.toString("base64url"),
        keyVersion: 1,
        data: sealedOf.get(entry.id)?.sealed.toString("base64url"),
      })
    }
    expect(await db.$count(syncDevices)).toBe(LIMITS.syncDevices)
    for (const device of devices) expect((await pull(device.token)).next).toBe(LIMITS.syncDevices)
  })

  it("names a device's latest device item when it pushed more than one", async () => {
    const account = await seedAccount()
    const devices = []
    for (let i = 0; i < LIMITS.syncDevices; i++) devices.push(await join(account))
    const older = item(256, DEVICE_KIND)
    const newer = item(256, DEVICE_KIND)
    await push(devices[0].token, 0, pushBody([older]))
    await push(devices[0].token, 1, pushBody([newer]))
    await db.update(syncDevices).set({ lastPulled: new Date(Date.now() - DAY_MS) }).where(eq(syncDevices.id, devices[0].device))

    const refused = await call(handleSyncOpen, { handle: account.handle, auth: account.auth })

    expect(refused.body.devices[0]).toMatchObject({
      id: devices[0].device,
      item: { id: newer.id.toString("base64url"), keyVersion: 1, data: newer.sealed.toString("base64url") },
    })
  })
})

describe("POST /api/v1/sync/push", () => {
  it("takes the draft's body vector (the helper's bytes checked against the draft) and stores its item as sent", async () => {
    const account = await seedAccount({ keyVersion: 2 })
    const device = await join(account)
    const vector = { id: Buffer.from("3e5a1d7b5e34794a9d3068b7b4dd484e", "hex"), kind: 0x05, keyVersion: 2, sealed: Buffer.from("deadbeef", "hex") }
    const head = randomBytes(90)
    const body = pushBody([vector], head)

    const pushed = await push(device.token, 0, body)

    expect(body.subarray(0, 49).toString("hex")).toBe(
      "00000001" + "3e5a1d7b5e34794a9d3068b7b4dd484e" + "05" + "00000002" + "00000000000000000000000000000000" + "00000004" + "deadbeef",
    )
    expect(pushed).toEqual({ status: 200, body: { seqs: [1] } })
    const [stored] = await db.select().from(syncItems).where(eq(syncItems.accountId, account.id))
    expect(stored).toMatchObject({ itemId: vector.id, kindCode: 5, keyVersion: 2, seq: 1, deviceId: null, blob: vector.sealed })
    expect(await accountRow(account.id)).toMatchObject({ seq: 1, head, bytes: 4 })
  })

  it("takes 16 full items in one push and refuses a 17th, storing nothing", async () => {
    const account = await seedAccount()
    const device = await join(account)

    const sixteen = await push(device.token, 0, pushBody(Array.from({ length: 16 }, () => item(FULL_ITEM_BYTES))))
    const seventeen = await push(device.token, 16, pushBody(Array.from({ length: 17 }, () => item(300))))

    expect(sixteen).toEqual({ status: 200, body: { seqs: Array.from({ length: 16 }, (_, i) => i + 1) } })
    expect(seventeen).toMatchObject({ status: 413, body: { error: "too_large" } })
    expect(await accountRow(account.id)).toMatchObject({ seq: 16, bytes: 16 * FULL_ITEM_BYTES })
  })

  it.each([
    ["an item over 48 KiB sealed", () => pushBody([item(FULL_ITEM_BYTES + 1)]), 413],
    ["a body over 1 MiB", () => Buffer.concat([pushBody([item(300)]), Buffer.alloc(MIB)]), 413],
    ["a body cut short", () => pushBody([item(300)]).subarray(0, 200), 400],
    ["bytes after the head", () => Buffer.concat([pushBody([item(300)]), Buffer.of(0)]), 400],
    ["no items", () => pushBody([]), 400],
    ["one item twice", () => (([one]) => pushBody([one, one]))([item(300)]), 400],
    ["no head", () => pushBody([item(300)], Buffer.alloc(0)), 400],
    ["a head over 4 KiB", () => pushBody([item(300)], randomBytes(4 * 1024 + 1)), 413],
  ])("refuses %s", async (_, body, status) => {
    const account = await seedAccount()
    const device = await join(account)

    const refused = await push(device.token, 0, body())

    expect(refused.status).toBe(status)
    expect(await db.$count(syncItems)).toBe(0)
  })

  it("refuses a nonzero replaces with 400, storing nothing, so v2 can give it meaning", async () => {
    const device = await join(await seedAccount())
    const body = pushBody([item(300)])
    body[4 + 21 + 15] = 1

    expect(await push(device.token, 0, body)).toEqual({ status: 400, body: { error: "bad_request" } })
    expect(await db.$count(syncItems)).toBe(0)
  })

  it("refuses an item at another key version than the account's with 409 key_changed, storing nothing", async () => {
    const device = await join(await seedAccount())

    const pushed = await push(device.token, 0, pushBody([item(300), { ...item(300), keyVersion: 2 }]))

    expect(pushed).toEqual({ status: 409, body: { error: "key_changed" } })
    expect(await db.$count(syncItems)).toBe(0)
  })

  it("refuses a key version past 2^31-1 with 400, and logs nothing", async () => {
    const device = await join(await seedAccount())
    const logged = vi.spyOn(console, "error").mockImplementation(() => {})

    const pushed = await push(device.token, 0, pushBody([{ ...item(300), keyVersion: 2 ** 31 }]))

    expect(pushed).toEqual({ status: 400, body: { error: "bad_request" } })
    expect(logged).not.toHaveBeenCalled()
    logged.mockRestore()
  })

  it("refuses a body that is not application/octet-stream, and a seq header that is no seq", async () => {
    const account = await seedAccount()
    const device = await join(account)

    expect((await push(device.token, 0, pushBody([item()]), { contentType: "application/json" })).status).toBe(415)
    expect((await push(device.token, -1, pushBody([item()]))).status).toBe(400)
  })

  it("refuses with 409 pull_first a push from a device that has not pulled the last push, and takes it once it has", async () => {
    const account = await seedAccount()
    const phone = await join(account)
    const tablet = await join(account)
    await push(phone.token, 0, pushBody([item(), item()]))

    const stale = await push(tablet.token, 0, pushBody([item()]))
    const ahead = await push(tablet.token, 5, pushBody([item()]))
    const pulled = await pull(tablet.token)
    const after = await push(tablet.token, pulled.next, pushBody([item()]))

    expect(stale).toEqual({ status: 409, body: { error: "pull_first" } })
    expect(ahead.status).toBe(409)
    expect(after).toEqual({ status: 200, body: { seqs: [3] } })
  })

  it("refuses an emptying push sent after another device's manifest, so the tablet's list stays whole (R20)", async () => {
    const account = await seedAccount()
    const phone = await join(account)
    const tablet = await join(account)
    const oldChunk = item(256, 0x21)
    await push(phone.token, 0, pushBody([oldChunk]))
    // The phone decides to empty the old slot from its pull at seq 1; the tablet writes that slot and its manifest first.
    const phoneSeen = await pull(phone.token)
    await pull(tablet.token)
    const newChunk = { ...oldChunk, sealed: randomBytes(13_000) }
    const manifest = item(256, 0x21)
    await push(tablet.token, 1, pushBody([newChunk]))
    await push(tablet.token, 2, pushBody([manifest]))

    const emptying = await push(phone.token, phoneSeen.next, pushBody([{ ...oldChunk, sealed: randomBytes(256) }]))

    expect(emptying).toEqual({ status: 409, body: { error: "pull_first" } })
    const now = await pull(phone.token)
    expect(now.items.map((entry) => [entry.id, entry.seq, entry.sealed])).toEqual([
      [newChunk.id, 2, newChunk.sealed],
      [manifest.id, 3, manifest.sealed],
    ])
  })

  it("replaces an item by its id, moving its bytes rather than adding them", async () => {
    const account = await seedAccount()
    const device = await join(account)
    const first = item(1000)
    await push(device.token, 0, pushBody([first, item(500)]))

    await push(device.token, 2, pushBody([{ ...first, sealed: randomBytes(700) }]))

    expect(await accountRow(account.id)).toMatchObject({ seq: 3, bytes: 1200 })
    expect(await db.$count(syncItems)).toBe(2)
  })

  it("refuses a push past 12 MiB for the account with 413, and still takes one that replaces", async () => {
    const account = await seedAccount()
    const device = await join(account)
    const fits = Math.floor(LIMITS.syncAccountBytes / FULL_ITEM_BYTES)
    const kept = Array.from({ length: fits }, () => item(FULL_ITEM_BYTES))
    for (let start = 0; start < fits; start += 16) {
      expect((await push(device.token, start, pushBody(kept.slice(start, start + 16)))).status).toBe(200)
    }

    const over = await push(device.token, fits, pushBody([item(FULL_ITEM_BYTES)]))
    const replacing = await push(device.token, fits, pushBody([{ ...kept[0], sealed: randomBytes(FULL_ITEM_BYTES) }]))

    expect(over).toEqual({ status: 413, body: { error: "account_full" } })
    expect(replacing.status).toBe(200)
    expect((await accountRow(account.id)).bytes).toBe(fits * FULL_ITEM_BYTES)
  })

  it.each([
    ["pushes a minute", "sync-pushes", LIMITS.rate.syncPushes, 0],
    ["pushed bytes a day", "sync-push-bytes", LIMITS.rate.syncPushBytesDay, 100],
  ] as const)("counts %s per lineage", async (_, counter, rule, room) => {
    const account = await seedAccount()
    const device = await join(account)
    enforceRate(`${counter}:${account.lineageId}`, rule, rule.limit - room)

    const refused = await push(device.token, 0, pushBody([item(300)]))

    expect(refused).toMatchObject({ status: 429, body: { error: "rate_limited" } })
    expect(await db.$count(syncItems)).toBe(0)
  })

  it.each([
    ["an hour", "sync-bytes", LIMITS.rate.syncBytes],
    ["a day", "sync-bytes-day", LIMITS.rate.syncBytesDay],
  ] as const)("refuses sync push bytes past the address's window of %s, while another address pushes", async (_, counter, rule) => {
    const account = await seedAccount()
    const device = await join(account)
    const ip = randomIp()
    enforceRate(`${counter}:${ip}`, rule, rule.limit - 100)

    const refused = await push(device.token, 0, pushBody([item(300)]), { ip })
    const other = await push(device.token, 0, pushBody([item(300)]))

    expect(refused.status).toBe(429)
    expect(other.status).toBe(200)
  })

  it("answers 507 while the sync guard is full and logs it, while pulls still work", async () => {
    const account = await seedAccount()
    const device = await join(account)
    await push(device.token, 0, pushBody([item(300)]))
    const logged = vi.spyOn(console, "error").mockImplementation(() => {})
    vi.stubEnv("HUDDLE_MAX_SYNC_MB", "0")
    advanceClock(LIMITS.storeCheckMs)

    const refused = await push(device.token, 1, pushBody([item(300)]))
    const pulled = await pull(device.token)

    expect(refused).toEqual({ status: 507, body: { error: "storage_full" } })
    expect(pulled.items).toHaveLength(1)
    expect(logged).toHaveBeenCalledWith(expect.stringMatching(/^huddle: sync guard full: \d+ MiB of 0 MiB$/))
    logged.mockRestore()
  })

  it("logs the full guard at each 5-minute check, even when a push measured it a minute before", async () => {
    const device = await join(await seedAccount())
    const logged = vi.spyOn(console, "error").mockImplementation(() => {})
    vi.stubEnv("HUDDLE_MAX_SYNC_MB", "0")
    advanceClock(LIMITS.storeCheckMs)
    expect((await push(device.token, 0, pushBody([item(300)]))).status).toBe(507)
    logged.mockClear()
    advanceClock(60_000)

    // What src/server.ts runs every 5 minutes.
    const full = await syncStoreIsFull(true)

    expect(full).toBe(true)
    expect(logged).toHaveBeenCalledExactlyOnceWith(expect.stringMatching(/^huddle: sync guard full: \d+ MiB of 0 MiB$/))
    logged.mockRestore()
  })
})

describe("POST /api/v1/sync/pull", () => {
  it("answers items after a seq with their seq, server write time and, for device items, the pushing device", async () => {
    const account = await seedAccount()
    const device = await join(account)
    const library = item(400)
    const own = item(256, DEVICE_KIND)
    advanceClock(0)
    const firstAt = Date.now()
    await push(device.token, 0, pushBody([library, own]))
    advanceClock(5 * 60 * 1000)
    const laterAt = Date.now()
    const head = randomBytes(100)
    await push(device.token, 2, pushBody([{ ...library, sealed: randomBytes(400) }], head))

    const all = await pull(device.token)
    const after2 = await pull(device.token, 2)

    expect(all.next).toBe(3)
    expect(all.more).toBe(false)
    expect(all.head).toEqual(head)
    expect(all.items.map((entry) => [entry.id, entry.seq, entry.updatedAt])).toEqual([
      [own.id, 2, firstAt],
      [library.id, 3, laterAt],
    ])
    expect(all.items[0].device).toEqual(Buffer.from(device.device, "base64url"))
    expect(all.items[0]).toMatchObject({ kind: DEVICE_KIND, keyVersion: 1, sealed: own.sealed })
    expect(all.items[1].device).toEqual(Buffer.alloc(16))
    expect(after2.items.map((entry) => entry.seq)).toEqual([3])
  })

  it("pages at 1 MiB with more set and the next seq, and ends with the account's seq", async () => {
    const account = await seedAccount()
    const device = await join(account)
    await push(device.token, 0, pushBody(Array.from({ length: 16 }, () => item(FULL_ITEM_BYTES))))
    const head = randomBytes(80)
    await push(device.token, 16, pushBody(Array.from({ length: 16 }, () => item(FULL_ITEM_BYTES)), head))

    const first = await pull(device.token)
    const second = await pull(device.token, first.next)

    expect(first.more).toBe(true)
    expect(first.bytes).toBeLessThanOrEqual(LIMITS.syncBodyBytes)
    expect(first.next).toBe(first.items.at(-1)?.seq)
    expect(second.more).toBe(false)
    expect(second.next).toBe(32)
    expect(second.head).toEqual(head)
    expect([...first.items, ...second.items].map((entry) => entry.seq)).toEqual(Array.from({ length: 32 }, (_, i) => i + 1))
  })

  // 21 full items and a filler, then a small item right at the edge: with the 13-byte top, the head's 4-byte length and
  // a 4 KiB head, the small item ends the page exactly at 1 MiB, or with one filler byte more it waits for the next.
  it.each([
    ["fits to the byte", 10_051, 23, MIB],
    ["is one byte over and waits", 10_052, 22, MIB - 357 + 1],
  ] as const)("counts the top and a 4 KiB head in a page's 1 MiB: a small item at the edge %s", async (_, filler, count, bytes) => {
    const device = await join(await seedAccount())
    await push(device.token, 0, pushBody(Array.from({ length: 16 }, () => item(FULL_ITEM_BYTES))))
    const rest = [...Array.from({ length: 5 }, () => item(FULL_ITEM_BYTES)), item(filler), item(300), item(300)]
    await push(device.token, 16, pushBody(rest, randomBytes(LIMITS.syncHeadBytes)))

    const first = await pull(device.token)
    const second = await pull(device.token, first.next)

    expect(first).toMatchObject({ more: true, bytes })
    expect(first.items).toHaveLength(count)
    expect(second.more).toBe(false)
    expect([...first.items, ...second.items].map((entry) => entry.seq)).toEqual(Array.from({ length: 24 }, (_, i) => i + 1))
  })

  it("answers 401 signed_out when the account went after the token was checked", async () => {
    const account = await seedAccount()
    const device = await signedInDevice((await join(account)).token)
    await db.delete(syncAccounts).where(eq(syncAccounts.id, account.id))

    await expect(pullAnswer(device, { after: 0 })).rejects.toMatchObject({ status: 401, code: "signed_out" })
  })

  it("answers an account with nothing pushed yet: seq 0, no items, an empty head", async () => {
    const device = await join(await seedAccount())

    expect(await pull(device.token)).toMatchObject({ next: 0, more: false, items: [], head: Buffer.alloc(0) })
  })

  it.each([
    ["the address's day", (_: string, ip: string) => `sync-pull-day:${ip}`, LIMITS.rate.syncPullDay],
    ["the account's day", (accountId: string) => `sync-pull:${accountId}`, LIMITS.rate.syncAccountPullDay],
  ] as const)("refuses pull answers past %s", async (_, key, rule) => {
    const account = await seedAccount()
    const device = await join(account)
    await push(device.token, 0, pushBody([item(5000)]))
    const ip = randomIp()
    enforceRate(key(account.id, ip), rule, rule.limit - 1000)

    expect((await callBinary(handleSyncPull, { token: device.token, after: 0 }, ip)).status).toBe(429)
  })
})

describe("the account comes from the credential", () => {
  async function twoAccounts() {
    const a = await seedAccount()
    const b = await seedAccount()
    const tokenA = (await join(a)).token
    const tokenB = (await join(b)).token
    const itemA = item(300)
    const itemB = item(300)
    await push(tokenA, 0, pushBody([itemA]))
    await push(tokenB, 0, pushBody([itemB]))
    return { a, b, tokenA, tokenB, itemA, itemB }
  }

  it("lets token A pull only A's items, even with a body naming B", async () => {
    const { b, tokenA, itemA } = await twoAccounts()

    const pulled = await callBinary(handleSyncPull, { token: tokenA, after: 0, account: b.id, accountId: b.id })

    expect(pulled.status).toBe(200)
    expect("items" in pulled && pulled.items.map((entry) => entry.id)).toEqual([itemA.id])
  })

  it("never hands token A an item of B by pull-items", async () => {
    const { tokenA, itemA, itemB } = await twoAccounts()

    const asked = await callBinary(handleSyncPullItems, { token: tokenA, items: [itemB.id, itemA.id].map((id) => id.toString("base64url")) })

    expect("items" in asked && asked.items.map((entry) => entry.id)).toEqual([itemA.id])
  })

  it("writes token A's push into A only", async () => {
    const { a, b, tokenA, itemB } = await twoAccounts()

    await push(tokenA, 1, pushBody([{ ...itemB, sealed: randomBytes(300) }]))

    expect((await accountRow(a.id)).seq).toBe(2)
    expect((await accountRow(b.id)).seq).toBe(1)
    const [stillB] = await db.select().from(syncItems).where(eq(syncItems.accountId, b.id))
    expect(stillB.blob).toEqual(itemB.sealed)
  })

  it("lists only the caller's account's devices", async () => {
    const a = await seedAccount()
    const phone = await join(a)
    const tablet = await join(a)
    await join(await seedAccount())

    const listed = await call(handleSyncDevices, { token: phone.token })

    expect(listed.status).toBe(200)
    expect(listed.body.devices.map((device: { id: string; you: boolean }) => [device.id, device.you]).sort()).toEqual(
      [
        [phone.device, true],
        [tablet.device, false],
      ].sort(),
    )
    const [row] = await db.select().from(syncDevices).where(eq(syncDevices.id, tablet.device))
    expect(listed.body.devices.find((device: { id: string }) => device.id === tablet.device)).toEqual({
      id: tablet.device,
      createdAt: row.createdAt.getTime(),
      lastPulled: row.lastPulled.getTime(),
      you: false,
    })
  })

  it("answers 401 to a revoked token on pull, pull-items, push and devices", async () => {
    const account = await seedAccount()
    const device = await join(account)
    await db.delete(syncDevices).where(eq(syncDevices.id, device.device))

    expect(await callBinary(handleSyncPull, { token: device.token, after: 0 })).toMatchObject({ status: 401, error: { error: "signed_out" } })
    expect((await callBinary(handleSyncPullItems, { token: device.token, items: [randomBytes(16).toString("base64url")] })).status).toBe(401)
    expect((await push(device.token, 0, pushBody([item()]))).status).toBe(401)
    expect((await call(handleSyncDevices, { token: device.token })).status).toBe(401)
  })
})

describe("POST /api/v1/sync/pull-items", () => {
  it("answers the asked items, at most 64 ids, and moves no pull time", async () => {
    const account = await seedAccount()
    const device = await join(account)
    const wanted = item(300)
    await push(device.token, 0, pushBody([item(300), wanted, item(300)]))
    const [before] = await db.select().from(syncDevices).where(eq(syncDevices.id, device.device))
    advanceClock(60_000)

    const asked = await callBinary(handleSyncPullItems, { token: device.token, items: [wanted.id.toString("base64url")] })
    const tooMany = await call(handleSyncPullItems, { token: device.token, items: Array.from({ length: 65 }, () => randomBytes(16).toString("base64url")) })

    expect(asked).toMatchObject({ status: 200, more: false, next: 3 })
    expect("items" in asked && asked.items.map((entry) => [entry.id, entry.seq, entry.sealed])).toEqual([[wanted.id, 2, wanted.sealed]])
    expect(tooMany.status).toBe(400)
    const [after] = await db.select().from(syncDevices).where(eq(syncDevices.id, device.device))
    expect(after.lastPulled).toEqual(before.lastPulled)
  })
})

describe("deleteIdleSync", () => {
  it("deletes a device 181 days after its last completed pull; a pull cut short by more does not count", async () => {
    const account = await seedAccount()
    const kept = await join(account)
    const idle = await join(account)
    await push(kept.token, 0, pushBody(Array.from({ length: 16 }, () => item(FULL_ITEM_BYTES))))
    await push(kept.token, 16, pushBody(Array.from({ length: 16 }, () => item(FULL_ITEM_BYTES))))
    advanceClock(100 * DAY_MS)
    expect((await pull(idle.token)).more).toBe(true)
    await pull(kept.token, (await pull(kept.token)).next)

    advanceClock(79 * DAY_MS)
    const at179 = await deleteIdleSync(new Date())
    advanceClock(2 * DAY_MS)
    const at181 = await deleteIdleSync(new Date())

    expect(at179).toMatchObject({ devices: 0, accounts: 0 })
    expect(at181).toMatchObject({ devices: 1, accounts: 0 })
    expect((await db.select({ id: syncDevices.id }).from(syncDevices)).map((row) => row.id)).toEqual([kept.device])
    expect((await callBinary(handleSyncPull, { token: idle.token, after: 0 })).status).toBe(401)
  })

  it("keeps an account with no device until 180 days after its last pull, then deletes it with its items", async () => {
    const account = await seedAccount()
    const device = await join(account)
    await push(device.token, 0, pushBody([item()]))
    advanceClock(10 * DAY_MS)
    await pull(device.token)
    advanceClock(10 * DAY_MS)
    await db.delete(syncDevices).where(eq(syncDevices.id, device.device))

    advanceClock(169 * DAY_MS)
    const at189 = await deleteIdleSync(new Date())
    const rejoined = await call(handleSyncOpen, { handle: account.handle, auth: account.auth })
    advanceClock(2 * DAY_MS)
    const at191WithDevice = await deleteIdleSync(new Date())
    await db.delete(syncDevices).where(eq(syncDevices.accountId, account.id))
    const at191 = await deleteIdleSync(new Date())

    expect(at189).toMatchObject({ devices: 0, accounts: 0 })
    expect(rejoined.status).toBe(200)
    expect(at191WithDevice).toMatchObject({ devices: 0, accounts: 0 })
    expect(at191).toMatchObject({ devices: 0, accounts: 1 })
    expect(await db.$count(syncAccounts)).toBe(0)
    expect(await db.$count(syncItems)).toBe(0)
  })

  it("keeps an account whose devices still pull", async () => {
    const account = await seedAccount()
    const device = await join(account)
    for (let day = 0; day < 4; day++) {
      advanceClock(90 * DAY_MS)
      await pull(device.token)
    }

    expect(await deleteIdleSync(new Date())).toMatchObject({ devices: 0, accounts: 0 })
    expect((await accountRow(account.id)).lastPulled.getTime()).toBe(Date.now())
  })
})
