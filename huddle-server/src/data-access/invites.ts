import { and, eq, gt, isNotNull, isNull, or, sql } from "drizzle-orm"
import { db, storageKey } from "@/db"
import { invites } from "@/db/schema"
import { LIMITS } from "@/lib/limits"

/** A new waiting invite, or null when its invite or owner id is already in use. */
export async function createInvite(invite: string, owner: string) {
  const now = new Date()
  const [created] = await db
    .insert(invites)
    .values({
      inviteHash: storageKey(invite),
      ownerHash: storageKey(owner),
      createdAt: now,
      expiresAt: new Date(now.getTime() + LIMITS.inviteKeepMs),
    })
    .onConflictDoNothing()
    .returning({ expiresAt: invites.expiresAt })
  return created ?? null
}

/**
 * Stores the friend's answer on a live invite, once; the invite then lives 7 more days for its owner. The same answer
 * again is a retry whose reply was lost, and gets the first accept's time, also once the owner read it. Any other
 * answer finds the invite taken (`already_accepted`) or, once the owner read the first, `used`.
 */
export async function acceptInvite(invite: string, data: string) {
  const now = new Date()
  const inviteHash = storageKey(invite)
  const live = and(eq(invites.inviteHash, inviteHash), gt(invites.expiresAt, now))
  const [accepted] = await db
    .update(invites)
    .set({ data, acceptedAt: now, expiresAt: new Date(now.getTime() + LIMITS.inviteKeepMs) })
    .where(and(live, isNull(invites.acceptedAt)))
    .returning({ acceptedAt: invites.acceptedAt })
  if (accepted) return { outcome: "accepted", acceptedAt: now, again: false } as const

  const [taken] = await db
    .select({ data: invites.data, dataHash: invites.dataHash, acceptedAt: invites.acceptedAt })
    .from(invites)
    .where(live)
  if (!taken) return { outcome: "not_found" } as const
  // Compared as hashes, so the time the comparison takes tells nothing about the stored answer.
  if (taken.acceptedAt && (taken.data === null ? taken.dataHash : storageKey(taken.data)) === storageKey(data)) {
    return { outcome: "accepted", acceptedAt: taken.acceptedAt, again: true } as const
  }
  if (taken.data === null) return { outcome: "used" } as const
  return { outcome: "already_accepted" } as const
}

/** The live invite this owner id created and has not read the accept of, or undefined. */
export async function findInvite(owner: string) {
  const [found] = await db
    .select({ data: invites.data, acceptedAt: invites.acceptedAt, expiresAt: invites.expiresAt })
    .from(invites)
    .where(
      and(
        eq(invites.ownerHash, storageKey(owner)),
        gt(invites.expiresAt, new Date()),
        or(isNull(invites.acceptedAt), isNotNull(invites.data)),
      ),
    )
  return found
}

/**
 * Ends the invite this owner id created: one nobody accepted is deleted (a cancel); an accepted one is used, its answer
 * read, so only the answer's hash stays until its expiry, and a friend who opens the link again learns it was used
 * rather than unknown. Answers how many invites ended (0 or 1). Deleted first, so an accept landing between the two
 * statements is used, never left with its answer.
 */
export async function deleteInvite(owner: string) {
  const ownerHash = storageKey(owner)
  const deleted = await db.delete(invites).where(and(eq(invites.ownerHash, ownerHash), isNull(invites.acceptedAt)))
  if (deleted.rowCount) return deleted.rowCount
  const used = await db
    .update(invites)
    .set({ data: null, dataHash: sql`encode(sha256(convert_to(${invites.data}, 'UTF8')), 'hex')` })
    .where(and(eq(invites.ownerHash, ownerHash), isNotNull(invites.data)))
  return used.rowCount ?? 0
}

/**
 * Cancels the invite this owner id created and tells what it found, in one transaction: `cancelled` when nobody had
 * accepted it (deleted, so a later accept finds nothing), `accepted` with the friend's answer left as it is (the owner
 * reads and deletes it as after a status), `used` once the owner read that answer, `gone` when no live invite is left.
 * The delete and an accept are each one conditional statement on the row, so exactly one of them wins; it never nulls
 * an answer.
 */
export async function cancelInvite(owner: string) {
  const live = and(eq(invites.ownerHash, storageKey(owner)), gt(invites.expiresAt, new Date()))
  return db.transaction(async (tx) => {
    const deleted = await tx.delete(invites).where(and(live, isNull(invites.acceptedAt)))
    if (deleted.rowCount) return { state: "cancelled" } as const
    const [row] = await tx.select({ data: invites.data, acceptedAt: invites.acceptedAt }).from(invites).where(live)
    if (!row?.acceptedAt) return { state: "gone" } as const
    if (row.data === null) return { state: "used" } as const
    return { state: "accepted", data: row.data } as const
  })
}
