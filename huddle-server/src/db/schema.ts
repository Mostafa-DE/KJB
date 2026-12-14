import { sql } from "drizzle-orm"
import {
  bigint,
  bigserial,
  boolean,
  check,
  customType,
  index,
  integer,
  pgTable,
  primaryKey,
  smallint,
  text,
  timestamp,
  uniqueIndex,
} from "drizzle-orm/pg-core"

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

/** Raw bytes; the `pg` driver reads and writes them as a Buffer. */
const bytea = customType<{ data: Buffer }>({ dataType: () => "bytea" })

/**
 * Sync between one person's own devices (API.md, "Sync"). An account is found by the SHA-256 of its handle, which the
 * devices derive from their recovery code, hashed as its base64url text (`storageKey`, as every id here); `verifier` is
 * the SHA-256 (hex) of the 32 decoded `auth` bytes. Create, reset and the owner script must hash both the same way. `seq` counts the
 * items ever pushed, `head` is the devices' sealed head of the last push, `bytes` the sealed bytes of its items.
 * `lineage_id` is made at create and carried by every reset, so the reset and push limits outlive one account. At most
 * one row has `owner`. `last_pulled` moves at each completed pull by any of its devices.
 */
export const syncAccounts = pgTable(
  "sync_accounts",
  {
    id: text("id").primaryKey(),
    handleHash: text("handle_hash").notNull().unique(),
    verifier: text("verifier").notNull(),
    owner: boolean("owner").notNull().default(false),
    lineageId: text("lineage_id").notNull(),
    keyVersion: integer("key_version").notNull(),
    seq: bigint("seq", { mode: "number" }).notNull().default(0),
    head: bytea("head"),
    bytes: integer("bytes").notNull().default(0),
    createdAt: timestamp("created_at", { withTimezone: true }).notNull(),
    lastPulled: timestamp("last_pulled", { withTimezone: true }).notNull(),
  },
  (table) => [uniqueIndex("sync_accounts_owner_idx").on(table.owner).where(sql`${table.owner}`)],
)

/**
 * A device of a sync account: `id` is 16 random bytes the server made, sealed into the device's own `device` item;
 * `token_hash` the SHA-256 of its token. `nonce_hash` is set only by a reset. `last_pulled` moves at each completed
 * pull, and a device 180 days past it is deleted.
 */
export const syncDevices = pgTable(
  "sync_devices",
  {
    id: text("id").primaryKey(),
    accountId: text("account_id")
      .notNull()
      .references(() => syncAccounts.id, { onDelete: "cascade" }),
    tokenHash: text("token_hash").notNull().unique(),
    nonceHash: text("nonce_hash"),
    pulledTo: bigint("pulled_to", { mode: "number" }).notNull().default(0),
    createdAt: timestamp("created_at", { withTimezone: true }).notNull(),
    lastPulled: timestamp("last_pulled", { withTimezone: true }).notNull(),
  },
  (table) => [index("sync_devices_account_idx").on(table.accountId), index("sync_devices_last_pulled_idx").on(table.lastPulled)],
)

/**
 * The sealed items of a sync account, one row per item id, replaced by each push of that id. `device_id` is the pushing
 * device's id for kind `device` only. `updated_at` is the server's write time, handed out with each pulled item.
 */
export const syncItems = pgTable(
  "sync_items",
  {
    accountId: text("account_id")
      .notNull()
      .references(() => syncAccounts.id, { onDelete: "cascade" }),
    itemId: bytea("item_id").notNull(),
    kindCode: smallint("kind_code").notNull(),
    keyVersion: integer("key_version").notNull(),
    seq: bigint("seq", { mode: "number" }).notNull(),
    deviceId: text("device_id"),
    blob: bytea("blob").notNull(),
    updatedAt: timestamp("updated_at", { withTimezone: true }).notNull(),
  },
  (table) => [primaryKey({ columns: [table.accountId, table.itemId] }), index("sync_items_seq_idx").on(table.accountId, table.seq)],
)

/**
 * One-time passes to create a sync account, by the SHA-256 of the pass; `account_id` made it, null for the owner script.
 * `lineage_id` is the lineage the pass created, which every reset carries, so the owner script can say who let it in.
 */
export const syncPasses = pgTable("sync_passes", {
  passHash: text("pass_hash").primaryKey(),
  accountId: text("account_id"),
  createdAt: timestamp("created_at", { withTimezone: true }).notNull(),
  expiresAt: timestamp("expires_at", { withTimezone: true }).notNull(),
  usedAt: timestamp("used_at", { withTimezone: true }),
  lineageId: text("lineage_id"),
})

/** The handle hash and every token hash of an account a reset deleted, kept 30 days only to answer 410. */
export const syncResets = pgTable(
  "sync_resets",
  {
    hash: text("hash").primaryKey(),
    what: text("what", { enum: ["handle", "token"] }).notNull(),
    resetAt: timestamp("reset_at", { withTimezone: true }).notNull(),
  },
  (table) => [index("sync_resets_reset_at_idx").on(table.resetAt), check("sync_resets_what_check", sql`${table.what} in ('handle', 'token')`)],
)

/** Exactly one row per reset, kept 30 days: both reset limits count these. `address_hash` is the SHA-256 of the address. */
export const syncResetEvents = pgTable(
  "sync_reset_events",
  {
    id: bigserial("id", { mode: "number" }).primaryKey(),
    lineageId: text("lineage_id").notNull(),
    addressHash: text("address_hash").notNull(),
    at: timestamp("at", { withTimezone: true }).notNull(),
  },
  (table) => [index("sync_reset_events_lineage_idx").on(table.lineageId, table.at), index("sync_reset_events_address_idx").on(table.addressHash, table.at)],
)
