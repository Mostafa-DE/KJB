import { createHash, randomBytes, randomInt, timingSafeEqual } from "node:crypto"
import { wordlist } from "@scure/bip39/wordlists/english.js"
import { and, asc, count, desc, eq, gt, inArray, isNull, lt, lte, min, notExists, or, sql } from "drizzle-orm"
import { db, storageKey } from "@/db"
import { syncAccounts, syncDevices, syncItems, syncPasses, syncResetEvents, syncResets } from "@/db/schema"
import { ApiError, enforceRate, idSchema } from "@/lib/api"
import { LIMITS } from "@/lib/limits"

/** Kind `device`: its items carry the pushing device's id, which the devices bind into the item's AAD. */
export const DEVICE_KIND = 0x0b

/** An item's framing in a pull answer besides its sealed bytes: id, kind, key version, seq, write time, device, length. */
const PULLED_FRAME_BYTES = 57

type Tx = Parameters<Parameters<typeof db.transaction>[0]>[0]

/**
 * Bootstrap, every create, pass, reset and `set-owner` take this lock first (then the address lock, then account rows),
 * so the owner check, the account cap, the monthly pass count and every write of `owner` see no other one under way.
 */
const OWNER_LOCK = sql`select pg_advisory_xact_lock(hashtextextended('sync:owner', 0))`

/** Postgres's unique violation on `constraint`, as Drizzle wraps it. */
function violates(error: unknown, constraint: string) {
  const cause = (error as { cause?: { code?: unknown; constraint?: unknown } }).cause
  return cause?.code === "23505" && cause.constraint === constraint
}

/** `429 rate_limited` once `limit` rows fall in the last 30 days, until the oldest of them leaves it. */
function enforceMonthly(window: { count: number; oldest: Date | null }, limit: number, now: Date) {
  if (window.count < limit || !window.oldest) return
  const retryAfter = Math.max(1, Math.ceil((window.oldest.getTime() + LIMITS.syncMonthMs - now.getTime()) / 1000))
  throw new ApiError(429, "rate_limited", { "Retry-After": String(retryAfter) })
}

/** True while a reset of the last 30 days retired this handle or token hash. */
async function wasReset(executor: typeof db | Tx, hash: string) {
  return (await executor.$count(syncResets, eq(syncResets.hash, hash))) > 0
}

/** For a token whose device or account is gone: `410 reset` while a reset of the last 30 days retired it, else `401 signed_out`. */
async function goneAnswer(executor: typeof db | Tx, tokenHash: string) {
  return (await wasReset(executor, tokenHash)) ? new ApiError(410, "reset") : new ApiError(401, "signed_out")
}

/** The device and account a token belongs to; `410 reset` for a token a reset retired, else `401 signed_out`. */
export async function signedInDevice(token: string | undefined) {
  const [device] = idSchema.safeParse(token).success
    ? await db
        .select({ id: syncDevices.id, accountId: syncDevices.accountId, lineageId: syncAccounts.lineageId, tokenHash: syncDevices.tokenHash })
        .from(syncDevices)
        .innerJoin(syncAccounts, eq(syncAccounts.id, syncDevices.accountId))
        .where(eq(syncDevices.tokenHash, storageKey(token ?? "")))
    : []
  if (device) return device
  throw idSchema.safeParse(token).success ? await goneAnswer(db, storageKey(token ?? "")) : new ApiError(401, "signed_out")
}

/**
 * The account of a recovery code, locked: `401 wrong_code` for a wrong code or no account, `410 reset` for a handle a
 * reset retired. Every try counts against the handle and a right code takes its count back, so 10 wrong codes in an
 * hour stop every route that takes the code, the right code too.
 */
async function lockedAccount(tx: Tx, handle: string, auth: string) {
  const giveBack = enforceRate(`sync-open-failures:${storageKey(handle)}`, LIMITS.rate.syncOpenFailures)
  const [account] = await tx
    .select({ id: syncAccounts.id, verifier: syncAccounts.verifier, owner: syncAccounts.owner, lineageId: syncAccounts.lineageId })
    .from(syncAccounts)
    .where(eq(syncAccounts.handleHash, storageKey(handle)))
    .for("update")
  if (!account && (await wasReset(tx, storageKey(handle)))) {
    // A retired handle is no wrong guess: its 410 must never end behind the window's 429.
    giveBack()
    throw new ApiError(410, "reset")
  }
  const sent = createHash("sha256").update(Buffer.from(auth, "base64url")).digest()
  if (!account || !timingSafeEqual(sent, Buffer.from(account.verifier, "hex"))) throw new ApiError(401, "wrong_code")
  giveBack()
  return account
}

/** A new device row on an account: its token, made here, and its server device id. */
async function addDevice(tx: Tx, accountId: string, nonce?: string) {
  const token = randomBytes(32).toString("base64url")
  const id = randomBytes(16).toString("base64url")
  const now = new Date()
  await tx.insert(syncDevices).values({ id, accountId, tokenHash: storageKey(token), nonceHash: nonce && storageKey(nonce), createdAt: now, lastPulled: now })
  return { token, device: id }
}

/**
 * A new device on the account of `handle`, when `auth` is its code's: a token and a server device id. With the nonce a
 * reset registered, the reset's device row takes the new token instead, so a phone that lost the reset's answer does
 * not add a second row. Refused past 10 devices with the 3 unseen longest, so the phone can name them from their
 * sealed `device` items and sign one out.
 */
export async function joinAccount(handle: string, auth: string, deviceNonce?: string) {
  return db.transaction(async (tx) => {
    // Locked, so two joins at once cannot both pass the device cap, and the cleanup cannot delete the account under a
    // join (it re-checks after the lock).
    const account = await lockedAccount(tx, handle, auth)
    if (deviceNonce) {
      const token = randomBytes(32).toString("base64url")
      const [resumed] = await tx
        .update(syncDevices)
        .set({ tokenHash: storageKey(token) })
        .where(and(eq(syncDevices.accountId, account.id), eq(syncDevices.nonceHash, storageKey(deviceNonce))))
        .returning({ id: syncDevices.id })
      if (resumed) return { outcome: "joined", token, device: resumed.id, owner: account.owner } as const
    }
    const devices = await tx
      .select({ id: syncDevices.id, lastPulled: syncDevices.lastPulled })
      .from(syncDevices)
      .where(eq(syncDevices.accountId, account.id))
      .orderBy(asc(syncDevices.lastPulled))
    if (devices.length >= LIMITS.syncDevices) {
      const unseen = devices.slice(0, 3)
      const items = await tx
        .select({ deviceId: syncItems.deviceId, itemId: syncItems.itemId, keyVersion: syncItems.keyVersion, blob: syncItems.blob })
        .from(syncItems)
        .where(and(eq(syncItems.accountId, account.id), eq(syncItems.kindCode, DEVICE_KIND), inArray(syncItems.deviceId, unseen.map((device) => device.id))))
        .orderBy(desc(syncItems.seq))
      return {
        outcome: "too_many_devices",
        devices: unseen.map((device) => ({ ...device, item: items.find((entry) => entry.deviceId === device.id) })),
      } as const
    }
    return { outcome: "joined", ...(await addDevice(tx, account.id)), owner: account.owner } as const
  })
}

/**
 * A new account for a recovery code, with this device on it, by a pass the owner made or by the owner setup code
 * (`HUDDLE_SYNC_BOOTSTRAP`), which makes the owner account while there is none. Never takes an existing account's code.
 */
export async function createAccount(handle: string, auth: string, credential: { pass: string } | { bootstrap: string }) {
  if ("bootstrap" in credential) {
    // Digests, so both sides have one length: timingSafeEqual throws on two.
    const configured = createHash("sha256").update(process.env.HUDDLE_SYNC_BOOTSTRAP ?? "").digest()
    const sent = createHash("sha256").update(credential.bootstrap).digest()
    if (!process.env.HUDDLE_SYNC_BOOTSTRAP || !timingSafeEqual(configured, sent)) throw new ApiError(403, "setup_code_wrong")
  }
  try {
    return await db.transaction(async (tx) => {
      await tx.execute(OWNER_LOCK)
      if (await wasReset(tx, storageKey(handle))) throw new ApiError(410, "reset")
      const owner = "bootstrap" in credential
      if (owner && (await tx.$count(syncAccounts, eq(syncAccounts.owner, true))) > 0) throw new ApiError(409, "owner_exists")
      if ((await tx.$count(syncAccounts)) >= LIMITS.syncAccounts) throw new ApiError(409, "sync_full")

      const now = new Date()
      const lineageId = randomBytes(16).toString("base64url")
      if ("pass" in credential) {
        const [used] = await tx
          .update(syncPasses)
          .set({ usedAt: now, lineageId })
          .where(
            and(
              eq(syncPasses.passHash, storageKey(credential.pass.trim().toLowerCase().split(/\s+/).join(" "))),
              isNull(syncPasses.usedAt),
              gt(syncPasses.expiresAt, now),
            ),
          )
          .returning({ passHash: syncPasses.passHash })
        if (!used) throw new ApiError(403, "pass_wrong")
      }
      const id = randomBytes(16).toString("base64url")
      const verifier = createHash("sha256").update(Buffer.from(auth, "base64url")).digest("hex")
      await tx.insert(syncAccounts).values({ id, handleHash: storageKey(handle), verifier, owner, lineageId, keyVersion: 1, createdAt: now, lastPulled: now })
      return { ...(await addDevice(tx, id)), owner }
    })
  } catch (error) {
    // The owner lock already queues bootstraps; the one-owner index stays the backstop, never a 500.
    if (violates(error, "sync_accounts_owner_idx")) throw new ApiError(409, "owner_exists")
    if (violates(error, "sync_accounts_handle_hash_unique")) throw new ApiError(409, "account_exists")
    throw error
  }
}

/**
 * A new pass: 4 words of the BIP-39 English list (44 bits), good for 7 days and one create, stored only as its hash.
 * At most 10 in 30 days, the owner script's among them. `accountId` is the owner account that made it, null for the
 * script.
 */
async function insertPass(tx: Tx, accountId: string | null) {
  const now = new Date()
  const [made] = await tx
    .select({ count: count(), oldest: min(syncPasses.createdAt) })
    .from(syncPasses)
    .where(gt(syncPasses.createdAt, new Date(now.getTime() - LIMITS.syncMonthMs)))
  enforceMonthly(made, LIMITS.syncPassesPerMonth, now)
  const pass = Array.from({ length: 4 }, () => wordlist[randomInt(wordlist.length)]).join(" ")
  const expiresAt = new Date(now.getTime() + LIMITS.syncPassMs)
  await tx.insert(syncPasses).values({ passHash: storageKey(pass), accountId, createdAt: now, expiresAt })
  return { pass, expiresAt }
}

/** A pass made on the owner account, by a device that sends its code; `403 not_owner` on any other account. */
export async function makeOwnerPass(handle: string, auth: string) {
  return db.transaction(async (tx) => {
    await tx.execute(OWNER_LOCK)
    const account = await lockedAccount(tx, handle, auth)
    if (!account.owner) throw new ApiError(403, "not_owner")
    return insertPass(tx, account.id)
  })
}

/** A pass made by the owner script. */
export async function makeScriptPass() {
  return db.transaction(async (tx) => {
    await tx.execute(OWNER_LOCK)
    return insertPass(tx, null)
  })
}

/**
 * Replaces the account of a recovery code by a new account for a new code, in one transaction: the new account carries
 * the old one's `owner` and lineage and starts empty, with the calling device on it (its nonce kept for a resumed
 * open); the old account goes with its devices and items, and its handle and tokens answer 410 for 30 days. At most 3
 * resets in 30 days per lineage and per address, counted from Postgres.
 */
export async function resetAccount(
  old: { handle: string; auth: string },
  next: { handle: string; verifier: string },
  deviceNonce: string,
  ip: string,
) {
  const addressHash = storageKey(ip)
  try {
    return await db.transaction(async (tx) => {
      await tx.execute(OWNER_LOCK)
      // Two resets of two accounts from one address cannot both count 2 and commit.
      await tx.execute(sql`select pg_advisory_xact_lock(hashtextextended(${`sync:addr:${addressHash}`}, 0))`)
      // A second reset of this account waits here, then finds no account and answers 410.
      const account = await lockedAccount(tx, old.handle, old.auth)
      const now = new Date()
      const since = new Date(now.getTime() - LIMITS.syncMonthMs)
      for (const counted of [eq(syncResetEvents.lineageId, account.lineageId), eq(syncResetEvents.addressHash, addressHash)]) {
        const [window] = await tx
          .select({ count: count(), oldest: min(syncResetEvents.at) })
          .from(syncResetEvents)
          .where(and(counted, gt(syncResetEvents.at, since)))
        enforceMonthly(window, LIMITS.syncResetsPerMonth, now)
      }

      // Cleared before the insert: the one-owner index checks each row as it is written.
      await tx.update(syncAccounts).set({ owner: false }).where(eq(syncAccounts.id, account.id))
      const id = randomBytes(16).toString("base64url")
      await tx.insert(syncAccounts).values({
        id,
        handleHash: storageKey(next.handle),
        verifier: Buffer.from(next.verifier, "base64url").toString("hex"),
        owner: account.owner,
        lineageId: account.lineageId,
        keyVersion: 1,
        createdAt: now,
        lastPulled: now,
      })
      const added = await addDevice(tx, id, deviceNonce)
      const tokens = await tx.select({ hash: syncDevices.tokenHash }).from(syncDevices).where(eq(syncDevices.accountId, account.id))
      await tx.insert(syncResets).values([
        { hash: storageKey(old.handle), what: "handle", resetAt: now },
        ...tokens.map(({ hash }) => ({ hash, what: "token" as const, resetAt: now })),
      ])
      await tx.insert(syncResetEvents).values({ lineageId: account.lineageId, addressHash, at: now })
      await tx.delete(syncAccounts).where(eq(syncAccounts.id, account.id))
      return { ...added, owner: account.owner }
    })
  } catch (error) {
    if (violates(error, "sync_accounts_handle_hash_unique")) throw new ApiError(409, "account_exists")
    throw error
  }
}

/** Signs a device out: the caller's own by its token, or another device of the account of a recovery code. */
export async function signOutDevice(who: { token: string } | { handle: string; auth: string; device: string }) {
  if ("token" in who) {
    const device = await signedInDevice(who.token)
    await db.delete(syncDevices).where(eq(syncDevices.id, device.id))
    return
  }
  await db.transaction(async (tx) => {
    const account = await lockedAccount(tx, who.handle, who.auth)
    const signedOut = await tx.delete(syncDevices).where(and(eq(syncDevices.id, who.device), eq(syncDevices.accountId, account.id)))
    if (!signedOut.rowCount) throw new ApiError(404, "not_found")
  })
}

/** Deletes the account of a recovery code now, with its devices and items. */
export async function deleteAccount(handle: string, auth: string) {
  await db.transaction(async (tx) => {
    const account = await lockedAccount(tx, handle, auth)
    await tx.delete(syncAccounts).where(eq(syncAccounts.id, account.id))
  })
}

/**
 * Writes a push's items and head, when `pulledTo` is the account's seq: each item takes the next seq in body order and
 * replaces the account's item of its id. Refused when the device has not pulled the last push, for an item at another
 * key version than the account's, or past the account's 12 MiB.
 */
export async function pushItems(
  device: Awaited<ReturnType<typeof signedInDevice>>,
  pulledTo: number,
  items: Array<{ id: Buffer; kind: number; keyVersion: number; sealed: Buffer }>,
  head: Buffer,
) {
  return db.transaction(async (tx) => {
    // The push lock: pushes to one account go one at a time, so seqs follow commit order, and only a device that has
    // pulled the last push can write (a manifest pushed meanwhile refuses an emptying push decided before it).
    const [account] = await tx
      .select({ seq: syncAccounts.seq, bytes: syncAccounts.bytes, keyVersion: syncAccounts.keyVersion })
      .from(syncAccounts)
      .where(eq(syncAccounts.id, device.accountId))
      .for("update")
    if (!account) throw await goneAnswer(tx, device.tokenHash)
    if (account.seq !== pulledTo) return { outcome: "pull_first" } as const
    // The head's digest counts only items at the account's key version, so another version would split the devices.
    if (items.some((entry) => entry.keyVersion !== account.keyVersion)) return { outcome: "key_changed" } as const

    const [replaced] = await tx
      .select({ bytes: sql<string>`coalesce(sum(octet_length(${syncItems.blob})), 0)` })
      .from(syncItems)
      .where(and(eq(syncItems.accountId, device.accountId), inArray(syncItems.itemId, items.map((entry) => entry.id))))
    const bytes = account.bytes - Number(replaced.bytes) + items.reduce((sum, entry) => sum + entry.sealed.length, 0)
    if (bytes > LIMITS.syncAccountBytes) return { outcome: "account_full" } as const

    const now = new Date()
    const seqs = items.map((_, index) => account.seq + 1 + index)
    await tx
      .insert(syncItems)
      .values(
        items.map((entry, index) => ({
          accountId: device.accountId,
          itemId: entry.id,
          kindCode: entry.kind,
          keyVersion: entry.keyVersion,
          seq: seqs[index],
          deviceId: entry.kind === DEVICE_KIND ? device.id : null,
          blob: entry.sealed,
          updatedAt: now,
        })),
      )
      .onConflictDoUpdate({
        target: [syncItems.accountId, syncItems.itemId],
        set: {
          kindCode: sql`excluded.kind_code`,
          keyVersion: sql`excluded.key_version`,
          seq: sql`excluded.seq`,
          deviceId: sql`excluded.device_id`,
          blob: sql`excluded.blob`,
          updatedAt: sql`excluded.updated_at`,
        },
      })
    await tx.update(syncAccounts).set({ seq: account.seq + items.length, head, bytes }).where(eq(syncAccounts.id, device.accountId))
    await tx.update(syncDevices).set({ pulledTo: account.seq + items.length }).where(eq(syncDevices.id, device.id))
    return { outcome: "pushed", seqs } as const
  })
}

/**
 * The binary answer (API.md, "Sync") of the account's items after a seq (a pull) or of these ids (`pull-items`), in seq
 * order, as many as 1 MiB of answer holds, with the account's seq and head read in the same snapshot, so a push
 * committing meanwhile never shows a head the items do not match.
 */
export async function pullAnswer(device: Awaited<ReturnType<typeof signedInDevice>>, wanted: { after: number } | { ids: Buffer[] }) {
  const { accountId } = device
  const read = await db.transaction(
    async (tx) => {
      const [account] = await tx.select({ seq: syncAccounts.seq, head: syncAccounts.head }).from(syncAccounts).where(eq(syncAccounts.id, accountId))
      if (!account) throw await goneAnswer(tx, device.tokenHash)
      const head = account.head ?? Buffer.alloc(0)
      const page = tx.$with("page").as(
        tx
          .select({
            itemId: syncItems.itemId,
            kindCode: syncItems.kindCode,
            keyVersion: syncItems.keyVersion,
            seq: syncItems.seq,
            deviceId: syncItems.deviceId,
            blob: syncItems.blob,
            updatedAt: syncItems.updatedAt,
            answered: sql<string>`sum(octet_length(${syncItems.blob}) + ${PULLED_FRAME_BYTES}) over (order by ${syncItems.seq})`.as("answered"),
            total: sql<string>`count(*) over ()`.as("total"),
          })
          .from(syncItems)
          .where(and(eq(syncItems.accountId, accountId), "after" in wanted ? gt(syncItems.seq, wanted.after) : inArray(syncItems.itemId, wanted.ids))),
      )
      // The top (13 bytes), the head's length (4) and the head share the 1 MiB with the items.
      const budget = LIMITS.syncBodyBytes - 13 - 4 - head.length
      const items = await tx.with(page).select().from(page).where(lte(page.answered, sql`${budget}`)).orderBy(asc(page.seq))
      const more = items.length < Number(items[0]?.total ?? 0)
      return { head, items, more, next: more ? items[items.length - 1].seq : account.seq }
    },
    { isolationLevel: "repeatable read", accessMode: "read only" },
  )
  const top = Buffer.alloc(13)
  top.writeBigUInt64BE(BigInt(read.next))
  top[8] = read.more ? 1 : 0
  top.writeUInt32BE(read.items.length, 9)
  const headLength = Buffer.alloc(4)
  headLength.writeUInt32BE(read.head.length)
  const answer = Buffer.concat([
    top,
    ...read.items.flatMap((entry) => {
      const frame = Buffer.alloc(PULLED_FRAME_BYTES)
      entry.itemId.copy(frame)
      frame[16] = entry.kindCode
      frame.writeUInt32BE(entry.keyVersion, 17)
      frame.writeBigUInt64BE(BigInt(entry.seq), 21)
      frame.writeBigUInt64BE(BigInt(entry.updatedAt.getTime()), 29)
      if (entry.deviceId) Buffer.from(entry.deviceId, "base64url").copy(frame, 37)
      frame.writeUInt32BE(entry.blob.length, 53)
      return [frame, entry.blob]
    }),
    headLength,
    read.head,
  ])
  return { answer, more: read.more, next: read.next }
}

/** A pull that reached the account's seq: the device and its account were seen now. */
export async function completePull(device: Awaited<ReturnType<typeof signedInDevice>>, seq: number) {
  const now = new Date()
  // The account row first, as push, join and cleanup take it, so a pull and a push of one device never deadlock.
  await db.transaction(async (tx) => {
    await tx.update(syncAccounts).set({ lastPulled: now }).where(eq(syncAccounts.id, device.accountId))
    // A reset's nonce stops resuming its device once that device has pulled.
    await tx.update(syncDevices).set({ pulledTo: seq, lastPulled: now, nonceHash: null }).where(eq(syncDevices.id, device.id))
  })
}

/** The account's devices. */
export function listDevices(accountId: string) {
  return db
    .select({ id: syncDevices.id, createdAt: syncDevices.createdAt, lastPulled: syncDevices.lastPulled })
    .from(syncDevices)
    .where(eq(syncDevices.accountId, accountId))
}

let lastSyncCheck = { at: Number.NEGATIVE_INFINITY, full: false }
let syncMeasure: Promise<boolean> | undefined

/**
 * True when the sealed bytes of every sync item have reached `HUDDLE_MAX_SYNC_MB` (512 by default), so pushes stop
 * before the volume fills. Measured like `storeIsFull`, at most every 5 minutes, or now when `fresh` (src/server.ts's
 * 5-minute check, so a push's measure in between never skips one); each measure that finds it full logs an error line,
 * which Railway's log view shows.
 */
export async function syncStoreIsFull(fresh = false) {
  const now = Date.now()
  if (!fresh && now >= lastSyncCheck.at && now - lastSyncCheck.at < LIMITS.storeCheckMs) return lastSyncCheck.full

  const configured = Number(process.env.HUDDLE_MAX_SYNC_MB || LIMITS.syncStoreMbDefault)
  const maxMb = Number.isFinite(configured) && configured >= 0 ? configured : LIMITS.syncStoreMbDefault
  syncMeasure ??= db
    .select({ bytes: sql<string>`coalesce(sum(octet_length(${syncItems.blob})), 0)` })
    .from(syncItems)
    .then(([held]) => {
      const full = Number(held.bytes) >= maxMb * 1024 * 1024
      if (full) console.error(`huddle: sync guard full: ${Math.round(Number(held.bytes) / (1024 * 1024))} MiB of ${maxMb} MiB`)
      lastSyncCheck = { at: now, full }
      return full
    })
    .finally(() => {
      syncMeasure = undefined
    })
  return syncMeasure
}

/**
 * Deletes devices 180 days past their last completed pull, then accounts left with no device 180 days past their own,
 * with their items; then reset rows and reset events past 30 days, and passes past 30 days whose lineage is gone (an
 * unused pass has none; younger ones still count toward the 10 a month). Answers how many went.
 */
export async function deleteIdleSync(now: Date) {
  const before = new Date(now.getTime() - LIMITS.syncKeepMs)
  const devices = await db.delete(syncDevices).where(lt(syncDevices.lastPulled, before))
  const accounts = await db.transaction(async (tx) => {
    // Locked, then checked for devices by a later statement: one DELETE that waited on a join's lock would not re-check,
    // and would take the device that join just added. Locked in id order, as set-owner locks, so the two never deadlock.
    const idle = await tx
      .select({ id: syncAccounts.id })
      .from(syncAccounts)
      .where(lt(syncAccounts.lastPulled, before))
      .orderBy(asc(syncAccounts.id))
      .for("update")
    return tx.delete(syncAccounts).where(
      and(
        inArray(syncAccounts.id, idle.map((account) => account.id)),
        notExists(tx.select({ id: syncDevices.id }).from(syncDevices).where(eq(syncDevices.accountId, syncAccounts.id))),
      ),
    )
  })
  const since = new Date(now.getTime() - LIMITS.syncMonthMs)
  const resets = await db.delete(syncResets).where(lt(syncResets.resetAt, since))
  const resetEvents = await db.delete(syncResetEvents).where(lt(syncResetEvents.at, since))
  const passes = await db
    .delete(syncPasses)
    .where(and(lt(syncPasses.createdAt, since), notExists(db.select({ id: syncAccounts.id }).from(syncAccounts).where(eq(syncAccounts.lineageId, syncPasses.lineageId)))))
  return {
    devices: devices.rowCount ?? 0,
    accounts: accounts.rowCount ?? 0,
    resets: resets.rowCount ?? 0,
    resetEvents: resetEvents.rowCount ?? 0,
    passes: passes.rowCount ?? 0,
  }
}

/** Every account for the owner script, with its devices and the pass that made its lineage (`by` null for the script's). */
export function listAccounts() {
  return db
    .select({
      id: syncAccounts.id,
      owner: syncAccounts.owner,
      lineageId: syncAccounts.lineageId,
      createdAt: syncAccounts.createdAt,
      lastPulled: syncAccounts.lastPulled,
      bytes: syncAccounts.bytes,
      devices: db.$count(syncDevices, eq(syncDevices.accountId, syncAccounts.id)),
      pass: { hash: syncPasses.passHash, by: syncPasses.accountId },
    })
    .from(syncAccounts)
    .leftJoin(syncPasses, eq(syncPasses.lineageId, syncAccounts.lineageId))
    .orderBy(asc(syncAccounts.createdAt))
}

/** Deletes one account by id for the owner script; false when there is none. */
export async function deleteAccountById(id: string) {
  return ((await db.delete(syncAccounts).where(eq(syncAccounts.id, id))).rowCount ?? 0) > 0
}

/**
 * Moves `owner` to the account `id` for the owner script, under the owner lock: the target and the current owner locked
 * first, in id order as the cleanup locks (so a delete waits, and an unknown id leaves the owner as it is), every owner
 * row cleared, then exactly one set.
 */
export async function setOwner(id: string) {
  await db.transaction(async (tx) => {
    await tx.execute(OWNER_LOCK)
    const locked = await tx
      .select({ id: syncAccounts.id })
      .from(syncAccounts)
      .where(or(eq(syncAccounts.id, id), eq(syncAccounts.owner, true)))
      .orderBy(asc(syncAccounts.id))
      .for("update")
    if (!locked.some((row) => row.id === id)) throw new Error(`no such account: ${id}`)
    await tx.update(syncAccounts).set({ owner: false }).where(eq(syncAccounts.owner, true))
    const set = await tx.update(syncAccounts).set({ owner: true }).where(eq(syncAccounts.id, id))
    if (set.rowCount !== 1) throw new Error(`no such account: ${id}`)
  })
}
