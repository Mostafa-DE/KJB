import { createHash, randomBytes, timingSafeEqual } from "node:crypto"
import { and, asc, eq, gt, inArray, lt, lte, notExists, sql } from "drizzle-orm"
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
  const [account] = await db
    .select({ id: syncAccounts.id, verifier: syncAccounts.verifier, owner: syncAccounts.owner })
    .from(syncAccounts)
    .where(eq(syncAccounts.handleHash, storageKey(handle)))
  const sent = createHash("sha256").update(Buffer.from(auth, "base64url")).digest()
  if (!account || !timingSafeEqual(sent, Buffer.from(account.verifier, "hex"))) return { outcome: "wrong_code" } as const

  return db.transaction(async (tx) => {
    // Locked, so two joins at once cannot both pass the device cap.
    const [locked] = await tx.select({ id: syncAccounts.id }).from(syncAccounts).where(eq(syncAccounts.id, account.id)).for("update")
    if (!locked) return { outcome: "wrong_code" } as const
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
 * replaces the account's item of its id. Refused when the device has not pulled the last push, or past the account's
 * 12 MiB.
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
      .select({ seq: syncAccounts.seq, bytes: syncAccounts.bytes })
      .from(syncAccounts)
      .where(eq(syncAccounts.id, device.accountId))
      .for("update")
    if (!account || account.seq !== pulledTo) return { outcome: "pull_first" } as const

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
      const items = await tx.with(page).select().from(page).where(lte(page.answered, sql`${LIMITS.syncBodyBytes}`)).orderBy(asc(page.seq))
      const more = items.length < Number(items[0]?.total ?? 0)
      return { head: account.head ?? Buffer.alloc(0), items, more, next: more ? items[items.length - 1].seq : account.seq }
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
  await db.update(syncDevices).set({ pulledTo: seq, lastPulled: now }).where(eq(syncDevices.id, device.id))
  await db.update(syncAccounts).set({ lastPulled: now }).where(eq(syncAccounts.id, device.accountId))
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
 * before the volume fills. Measured like `storeIsFull`, at most every 5 minutes; each measure that finds it full logs
 * an error line, which Railway's log view shows.
 */
export async function syncStoreIsFull(fresh = false) {
  void fresh
  const now = Date.now()
  if (now >= lastSyncCheck.at && now - lastSyncCheck.at < LIMITS.storeCheckMs) return lastSyncCheck.full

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
  const accounts = await db
    .delete(syncAccounts)
    .where(
      and(
        lt(syncAccounts.lastPulled, before),
        notExists(db.select({ id: syncDevices.id }).from(syncDevices).where(eq(syncDevices.accountId, syncAccounts.id))),
      ),
    )
  return { devices: devices.rowCount ?? 0, accounts: accounts.rowCount ?? 0 }
}
