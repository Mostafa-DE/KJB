import { createHash, randomBytes, timingSafeEqual } from "node:crypto"
import { and, asc, desc, eq, gt, inArray, lt, lte, notExists, sql } from "drizzle-orm"
import { db, storageKey } from "@/db"
import { syncAccounts, syncDevices, syncItems } from "@/db/schema"
import { ApiError, idSchema } from "@/lib/api"
import { LIMITS } from "@/lib/limits"

/** Kind `device`: its items carry the pushing device's id, which the devices bind into the item's AAD. */
export const DEVICE_KIND = 0x0b

/** An item's framing in a pull answer besides its sealed bytes: id, kind, key version, seq, write time, device, length. */
const PULLED_FRAME_BYTES = 57

/** The device and account a token belongs to, or `401 signed_out`. */
export async function signedInDevice(token: string | undefined) {
  const [device] = idSchema.safeParse(token).success
    ? await db
        .select({ id: syncDevices.id, accountId: syncDevices.accountId, lineageId: syncAccounts.lineageId })
        .from(syncDevices)
        .innerJoin(syncAccounts, eq(syncAccounts.id, syncDevices.accountId))
        .where(eq(syncDevices.tokenHash, storageKey(token ?? "")))
    : []
  if (!device) throw new ApiError(401, "signed_out")
  return device
}

/**
 * A new device on the account of `handle`, when `auth` is its code's: a token and a server device id. Refused past 10
 * devices with the 3 unseen longest, so the phone can name them from their sealed `device` items and sign one out.
 */
export async function joinAccount(handle: string, auth: string) {
  const sent = createHash("sha256").update(Buffer.from(auth, "base64url")).digest()
  return db.transaction(async (tx) => {
    // Locked, so two joins at once cannot both pass the device cap, and the cleanup cannot delete the account under a
    // join (it re-checks after the lock).
    const [account] = await tx
      .select({ id: syncAccounts.id, verifier: syncAccounts.verifier, owner: syncAccounts.owner })
      .from(syncAccounts)
      .where(eq(syncAccounts.handleHash, storageKey(handle)))
      .for("update")
    if (!account || !timingSafeEqual(sent, Buffer.from(account.verifier, "hex"))) return { outcome: "wrong_code" } as const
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

    const token = randomBytes(32).toString("base64url")
    const id = randomBytes(16).toString("base64url")
    const now = new Date()
    await tx.insert(syncDevices).values({ id, accountId: account.id, tokenHash: storageKey(token), createdAt: now, lastPulled: now })
    return { outcome: "joined", token, device: id, owner: account.owner } as const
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
    if (!account || account.seq !== pulledTo) return { outcome: "pull_first" } as const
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
export async function pullAnswer(accountId: string, wanted: { after: number } | { ids: Buffer[] }) {
  const read = await db.transaction(
    async (tx) => {
      const [account] = await tx.select({ seq: syncAccounts.seq, head: syncAccounts.head }).from(syncAccounts).where(eq(syncAccounts.id, accountId))
      if (!account) throw new ApiError(401, "signed_out")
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
    await tx.update(syncDevices).set({ pulledTo: seq, lastPulled: now }).where(eq(syncDevices.id, device.id))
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
 * with their items; answers how many went.
 */
export async function deleteIdleSync(now: Date) {
  const before = new Date(now.getTime() - LIMITS.syncKeepMs)
  const devices = await db.delete(syncDevices).where(lt(syncDevices.lastPulled, before))
  const accounts = await db.transaction(async (tx) => {
    // Locked, then checked for devices by a later statement: one DELETE that waited on a join's lock would not re-check,
    // and would take the device that join just added.
    const idle = await tx.select({ id: syncAccounts.id }).from(syncAccounts).where(lt(syncAccounts.lastPulled, before)).for("update")
    return tx.delete(syncAccounts).where(
      and(
        inArray(syncAccounts.id, idle.map((account) => account.id)),
        notExists(tx.select({ id: syncDevices.id }).from(syncDevices).where(eq(syncDevices.accountId, syncAccounts.id))),
      ),
    )
  })
  return { devices: devices.rowCount ?? 0, accounts: accounts.rowCount ?? 0 }
}
