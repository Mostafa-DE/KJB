import { randomBytes } from "node:crypto"
import { and, eq, gt, isNull, lte } from "drizzle-orm"
import { db, storageKey } from "@/db"
import { fileRecipients, files } from "@/db/schema"
import { describeError } from "@/lib/api"
import { deleteObjects, listObjects, signedLink } from "@/lib/bucket"
import { LIMITS } from "@/lib/limits"

/** The song's bytes in one part: 16 records of 64 KiB, 1 MiB. */
const PART_BYTES = LIMITS.fileRecordBytes * LIMITS.fileRecordsPerPart

/** A part's object in the bucket: `f/<file>/<0000>`. */
function partKey(file: string, part: number) {
  return `f/${file}/${String(part).padStart(4, "0")}`
}

/** A part's length sealed: its share of the song, and 16 bytes more for each of its records. */
function sealedPartBytes(size: number, part: number) {
  const songBytes = Math.min(size - part * PART_BYTES, PART_BYTES)
  return songBytes + Math.ceil(songBytes / LIMITS.fileRecordBytes) * LIMITS.fileSealBytes
}

/** Upload links for these parts of a file, each signed for the part's sealed length. */
function uploadLinks(file: string, size: number, parts: number[]) {
  return Promise.all(parts.map((part) => signedLink("PUT", partKey(file, part), sealedPartBytes(size, part))))
}

/**
 * Deletes an ended file's parts now; when the bucket fails, the cleanup tries again (src/data-access/store.ts). Answers
 * whether they went.
 */
async function deleteParts(file: string) {
  try {
    await deleteObjects(`f/${file}/`)
    return true
  } catch (error) {
    console.error("huddle: song file parts left for the cleanup:", describeError(error))
    return false
  }
}

/**
 * A new file of `size` song bytes for these recipients, with an upload link per part, or null when the owner id is
 * already in use. The links are signed first, so no row is left when there is no bucket.
 */
export async function createFile(owner: string, size: number, recipients: Array<{ mailbox: string; token: string }>) {
  const id = randomBytes(16).toString("base64url")
  const parts = Math.ceil(size / PART_BYTES)
  const urls = await uploadLinks(id, size, [...Array(parts).keys()])
  // After the links, so the hour the bucket guard counts from it ends after theirs.
  const now = new Date()

  const created = await db.transaction(async (tx) => {
    const [file] = await tx
      .insert(files)
      .values({ id, ownerHash: storageKey(owner), size, parts, createdAt: now, expiresAt: new Date(now.getTime() + LIMITS.fileKeepMs) })
      .onConflictDoNothing()
      .returning({ expiresAt: files.expiresAt })
    if (!file) return null
    await tx
      .insert(fileRecipients)
      .values(recipients.map(({ mailbox, token }) => ({ fileId: id, tokenHash: storageKey(token), mailboxHash: storageKey(mailbox) })))
    return file
  })
  return created && { file: id, parts, expiresAt: created.expiresAt, urls }
}

/**
 * Adds a recipient to the owner's live file, at most 9 in all. `charge` counts the song against the mailbox, unless the
 * file already went into it; the same token again is a retry and is granted at once.
 */
export async function grantFile(owner: string, file: string, mailbox: string, token: string, charge: (size: number) => void) {
  const tokenHash = storageKey(token)
  const mailboxHash = storageKey(mailbox)
  return db.transaction(async (tx) => {
    // Locked, so an ack that ends the file goes before or after, never between.
    const [owned] = await tx
      .select({ size: files.size, expiresAt: files.expiresAt })
      .from(files)
      .where(and(eq(files.id, file), eq(files.ownerHash, storageKey(owner)), gt(files.expiresAt, new Date())))
      .for("update")
    if (!owned) return { outcome: "gone" } as const

    const held = await tx
      .select({ tokenHash: fileRecipients.tokenHash, mailboxHash: fileRecipients.mailboxHash })
      .from(fileRecipients)
      .where(eq(fileRecipients.fileId, file))
    if (held.some((recipient) => recipient.tokenHash === tokenHash)) return { outcome: "granted", expiresAt: owned.expiresAt } as const
    if (held.length >= LIMITS.fileRecipients) return { outcome: "too_many" } as const
    if (!held.some((recipient) => recipient.mailboxHash === mailboxHash)) charge(owned.size)
    await tx.insert(fileRecipients).values({ fileId: file, tokenHash, mailboxHash })
    return { outcome: "granted", expiresAt: owned.expiresAt } as const
  })
}

/**
 * The owner telling the server every part is up: checked against the bucket's list, part by part with its length.
 * Parts missing get new upload links, as the first ones may have expired.
 */
export async function completeFile(owner: string, file: string) {
  const owned = and(eq(files.id, file), eq(files.ownerHash, storageKey(owner)))
  const [listed] = await db.select({ size: files.size, parts: files.parts }).from(files).where(and(owned, gt(files.expiresAt, new Date())))
  if (!listed) return { outcome: "gone" } as const
  const stored = new Map((await listObjects(`f/${file}/`)).map(({ key, size }) => [key, size]))
  const missing = [...Array(listed.parts).keys()].filter((part) => stored.get(partKey(file, part)) !== sealedPartBytes(listed.size, part))

  return db.transaction(async (tx) => {
    // Locked and checked again: a last ack or a delete during the list ended the file, and no link may outlive its end.
    const [live] = await tx.select({ id: files.id }).from(files).where(and(owned, gt(files.expiresAt, new Date()))).for("update")
    if (!live) return { outcome: "gone" } as const
    if (missing.length > 0) {
      const urls = await uploadLinks(file, listed.size, missing)
      // The new links' hour counts in the bucket guard (src/data-access/store.ts), as a new file's does.
      await tx.update(files).set({ createdAt: new Date() }).where(eq(files.id, file))
      return { outcome: "incomplete", missing, urls } as const
    }
    await tx.update(files).set({ completedAt: new Date() }).where(and(eq(files.id, file), isNull(files.completedAt)))
    return { outcome: "complete" } as const
  })
}

/** A live file this token was given, with a download link per part, or undefined. */
export async function downloadFile(file: string, token: string) {
  const [granted] = await db
    .select({ size: files.size, parts: files.parts, expiresAt: files.expiresAt, completedAt: files.completedAt })
    .from(files)
    .innerJoin(fileRecipients, eq(fileRecipients.fileId, files.id))
    .where(and(eq(files.id, file), eq(fileRecipients.tokenHash, storageKey(token)), gt(files.expiresAt, new Date())))
  if (!granted) return undefined
  return {
    size: granted.size,
    parts: granted.parts,
    expiresAt: granted.expiresAt,
    complete: granted.completedAt !== null,
    urls: await Promise.all([...Array(granted.parts).keys()].map((part) => signedLink("GET", partKey(file, part)))),
  }
}

/** A recipient saying they have the file; the last one's ack ends it and deletes its parts. */
export async function ackFile(file: string, token: string) {
  const now = new Date()
  const ended = await db.transaction(async (tx) => {
    const [live] = await tx
      .select({ id: files.id })
      .from(files)
      .where(and(eq(files.id, file), gt(files.expiresAt, now)))
      .for("update")
    if (!live) return false
    await tx
      .update(fileRecipients)
      .set({ ackedAt: now })
      .where(and(eq(fileRecipients.fileId, file), eq(fileRecipients.tokenHash, storageKey(token)), isNull(fileRecipients.ackedAt)))
    const [waiting] = await tx
      .select({ tokenHash: fileRecipients.tokenHash })
      .from(fileRecipients)
      .where(and(eq(fileRecipients.fileId, file), isNull(fileRecipients.ackedAt)))
      .limit(1)
    if (waiting) return false
    await tx.update(files).set({ expiresAt: now }).where(eq(files.id, file))
    return true
  })
  if (ended) await deleteParts(file)
}

/** Ends the owner's live file and deletes its parts; answers how many files ended (0 or 1). */
export async function deleteOwnedFile(owner: string, file: string) {
  const now = new Date()
  const ended = await db
    .update(files)
    .set({ expiresAt: now })
    .where(and(eq(files.id, file), eq(files.ownerHash, storageKey(owner)), gt(files.expiresAt, now)))
  if (!ended.rowCount) return 0
  await deleteParts(file)
  return 1
}

/**
 * Keeps in the bucket guard each file not done whose upload links ended since the cleanups before but that holds parts
 * already: it counts another hour, then is looked at again. One that holds none counts no more, until `done` signs it
 * new links. A file the bucket fails on counts on as one that holds parts, and the others are still looked at.
 */
export async function keepCountingUploads(now: Date) {
  const linksEnded = now.getTime() - LIMITS.fileLinkMs
  const uploading = await db
    .select({ id: files.id })
    .from(files)
    .where(
      and(
        isNull(files.completedAt),
        gt(files.expiresAt, now),
        lte(files.createdAt, new Date(linksEnded)),
        gt(files.createdAt, new Date(linksEnded - 2 * LIMITS.cleanupEveryMs)),
      ),
    )
  for (const { id } of uploading) {
    const held = await listObjects(`f/${id}/`).then(
      (parts) => parts.length > 0,
      (error: unknown) => {
        console.error("huddle: song file upload counted, its parts unlisted:", describeError(error))
        return true
      },
    )
    if (held) await db.update(files).set({ createdAt: now }).where(eq(files.id, id))
  }
}

/**
 * Deletes the parts of every ended file, also any an upload link put after its end, and the row once no link it handed
 * out still works (an hour after its end); answers how many rows went. A file the bucket fails on keeps its row for the next
 * cleanup, and the others still go.
 */
export async function deleteEndedFiles(now: Date) {
  const ended = await db.select({ id: files.id, expiresAt: files.expiresAt }).from(files).where(lte(files.expiresAt, now))
  let deleted = 0
  for (const { id, expiresAt } of ended) {
    if (!(await deleteParts(id))) continue
    if (expiresAt.getTime() <= now.getTime() - LIMITS.fileLinkMs) {
      deleted += (await db.delete(files).where(eq(files.id, id))).rowCount ?? 0
    }
  }
  return deleted
}
