import { gt, isNotNull, lte, notInArray, or, sql } from "drizzle-orm"
import { deleteEndedFiles, keepCountingUploads } from "@/data-access/files"
import { db } from "@/db"
import { files, invites, messages } from "@/db/schema"
import { LIMITS } from "@/lib/limits"

let cleaning: Promise<{ messages: number; invites: number; files: number }> | undefined

/**
 * Deletes every message and invite whose time is up (reads already skip them), and ended song files from the bucket;
 * keeps song files still uploading in the bucket guard; answers how many rows went. A call while one runs (a slow
 * bucket can hold one past the 10 minutes) gets that one's answer; one still going after an hour is let go.
 */
export function deleteExpiredRows(now: Date) {
  if (cleaning) return cleaning
  let timer: ReturnType<typeof setTimeout> | undefined
  cleaning = Promise.race([
    (async () => {
      const deletedMessages = await db.delete(messages).where(lte(messages.expiresAt, now))
      const deletedInvites = await db.delete(invites).where(lte(invites.expiresAt, now))
      await keepCountingUploads(now)
      return { messages: deletedMessages.rowCount ?? 0, invites: deletedInvites.rowCount ?? 0, files: await deleteEndedFiles(now) }
    })(),
    new Promise<never>((_, reject) => {
      timer = setTimeout(() => reject(new Error("cleanup_timeout")), LIMITS.cleanupWaitMs)
    }),
  ]).finally(() => {
    clearTimeout(timer)
    cleaning = undefined
  })
  return cleaning
}

/**
 * True when the song files kept, with `adding` more song bytes, would pass `HUDDLE_MAX_BUCKET_MB` (20 GiB by default),
 * so new files stop before the bucket's bill grows. A file counts once done, until the cleanup deleted it, and before
 * that for the hour its newest upload links work, and on while the cleanup finds parts of it in the bucket
 * (`keepCountingUploads`): a file declared and never uploaded holds no room for its 3 days. Each address declares 2 GiB an hour at most (`LIMITS.rate.ipFileBytesHour`).
 */
export async function bucketIsFull(adding: number) {
  const configured = Number(process.env.HUDDLE_MAX_BUCKET_MB || LIMITS.bucketMbDefault)
  const maxBytes = (Number.isFinite(configured) && configured >= 0 ? configured : LIMITS.bucketMbDefault) * 1024 * 1024
  const [kept] = await db
    .select({ bytes: sql<string>`coalesce(sum(${files.size}), 0)` })
    .from(files)
    .where(or(isNotNull(files.completedAt), gt(files.createdAt, new Date(Date.now() - LIMITS.fileLinkMs))))
  return Number(kept.bytes) + adding > maxBytes
}

let lastStoreCheck = { at: Number.NEGATIVE_INFINITY, full: false }
let storeMeasure: Promise<boolean> | undefined

/**
 * True when the stored data has reached `HUDDLE_MAX_STORE_MB` (1 GiB by default), so writes stop before the
 * database volume fills. Nows and Camp states (10 minutes, one per mailbox) are left out, as they are never refused.
 * Measured at most every 5 minutes, once for all the writes waiting on it, on live data
 * rather than file sizes, which Postgres does not shrink after deletes.
 */
export async function storeIsFull() {
  const now = Date.now()
  // A clock that went back (or a test that moved it) also forces a fresh measure.
  if (now >= lastStoreCheck.at && now - lastStoreCheck.at < LIMITS.storeCheckMs) return lastStoreCheck.full

  const configured = Number(process.env.HUDDLE_MAX_STORE_MB || LIMITS.storeMbDefault)
  const maxBytes = (Number.isFinite(configured) && configured >= 0 ? configured : LIMITS.storeMbDefault) * 1024 * 1024
  storeMeasure ??= db
    .execute<{ bytes: string }>(sql`
      select (select coalesce(sum(length(${messages.data})), 0) from ${messages} where ${notInArray(messages.kind, ["now", "camp"])})
           + (select coalesce(sum(length(${invites.data})), 0) from ${invites}) as bytes
    `)
    .then((held) => {
      lastStoreCheck = { at: now, full: Number(held.rows[0]?.bytes ?? 0) >= maxBytes }
      return lastStoreCheck.full
    })
    .finally(() => {
      storeMeasure = undefined
    })
  return storeMeasure
}
