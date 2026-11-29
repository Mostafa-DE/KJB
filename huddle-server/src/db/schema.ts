import { sql } from "drizzle-orm"
import { bigserial, check, index, integer, pgTable, primaryKey, text, timestamp } from "drizzle-orm/pg-core"

export const messageKinds = ["card", "play", "profile", "now", "camp", "signal"] as const

/**
 * Encrypted messages waiting in a mailbox. `mailbox_hash` is the SHA-256 of the mailbox id (see `storageKey`),
 * never the id itself; `data` is the phone's ciphertext as base64url, and `size` its decoded length in bytes.
 */
export const messages = pgTable(
  "messages",
  {
    id: bigserial("id", { mode: "number" }).primaryKey(),
    mailboxHash: text("mailbox_hash").notNull(),
    kind: text("kind", { enum: messageKinds }).notNull(),
    data: text("data").notNull(),
    size: integer("size").notNull(),
    sentAt: timestamp("sent_at", { withTimezone: true }).notNull(),
    expiresAt: timestamp("expires_at", { withTimezone: true }).notNull(),
  },
  (table) => [
    index("messages_mailbox_idx").on(table.mailboxHash, table.id),
    index("messages_expires_idx").on(table.expiresAt),
    check("messages_kind_check", sql`${table.kind} in ('card', 'play', 'profile', 'now', 'camp', 'signal')`),
  ],
)

/**
 * One-time invite slots, keyed by the SHA-256 of the invite id (the friend can work it out from the link) and of
 * the owner id (only on the inviting phone). `data` is the friend's sealed answer once accepted. Once the owner read
 * it (`invites/delete`), the invite is used: `data` goes and only its SHA-256 stays in `data_hash`, so the same accept
 * again is still known, until `expires_at`.
 */
export const invites = pgTable(
  "invites",
  {
    inviteHash: text("invite_hash").primaryKey(),
    ownerHash: text("owner_hash").notNull().unique(),
    data: text("data"),
    dataHash: text("data_hash"),
    createdAt: timestamp("created_at", { withTimezone: true }).notNull(),
    acceptedAt: timestamp("accepted_at", { withTimezone: true }),
    expiresAt: timestamp("expires_at", { withTimezone: true }).notNull(),
  },
  (table) => [index("invites_expires_idx").on(table.expiresAt)],
)

/**
 * Song files friends send each other (API.md, "Song files"), sealed on the phones and kept in the bucket as parts
 * `f/<id>/<0000>`. `id` is 16 random bytes the server made (base64url), `owner_hash` the SHA-256 of the sending phone's
 * owner id, `size` the song's bytes before sealing. A file ends at `expires_at`: 3 days after it was made, or when
 * every recipient has it, or its owner deletes it. Its row stays an hour more, while the upload links it handed out
 * still work, so the cleanup also deletes what one of them puts late. Until the file is done, `created_at` moves on to
 * when `done` last signed it new upload links, or the cleanup last found parts of it: the bucket guard counts a file
 * not done for an hour from it.
 */
export const files = pgTable(
  "files",
  {
    id: text("id").primaryKey(),
    ownerHash: text("owner_hash").notNull().unique(),
    size: integer("size").notNull(),
    parts: integer("parts").notNull(),
    createdAt: timestamp("created_at", { withTimezone: true }).notNull(),
    completedAt: timestamp("completed_at", { withTimezone: true }),
    expiresAt: timestamp("expires_at", { withTimezone: true }).notNull(),
  },
  (table) => [index("files_expires_idx").on(table.expiresAt)],
)

/**
 * Who may read a file: the SHA-256 of each recipient's token (their right to read and acknowledge it) and of the
 * mailbox it was sent into, so a mailbox granted the file again is not counted again.
 */
export const fileRecipients = pgTable(
  "file_recipients",
  {
    fileId: text("file_id")
      .notNull()
      .references(() => files.id, { onDelete: "cascade" }),
    tokenHash: text("token_hash").notNull(),
    mailboxHash: text("mailbox_hash").notNull(),
    ackedAt: timestamp("acked_at", { withTimezone: true }),
  },
  (table) => [primaryKey({ columns: [table.fileId, table.tokenHash] })],
)
