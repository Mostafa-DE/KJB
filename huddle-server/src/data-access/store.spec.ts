import { randomBytes } from "node:crypto"
import { setTimeout as sleep } from "node:timers/promises"
import { afterEach, describe, expect, it, vi } from "vitest"
import { db, storageKey } from "@/db"
import { files, invites, messages } from "@/db/schema"
import { deleteExpiredRows, storeIsFull } from "@/data-access/store"
import { enforceRate } from "@/lib/api"
import { LIMITS } from "@/lib/limits"
import { handleAcceptInvite } from "@/routes/api/v1/invites/accept"
import { handleCreateFile } from "@/routes/api/v1/files/create"
import { handleDeleteFile } from "@/routes/api/v1/files/delete"
import { handleCreateInvite } from "@/routes/api/v1/invites/create"
import { handleDeleteInvite } from "@/routes/api/v1/invites/delete"
import { handleInbox } from "@/routes/api/v1/messages/inbox"
import { handleSendMessage } from "@/routes/api/v1/messages/send"
import { advanceClock, call, randomId, sealed } from "@/tests/api"
import { useFakeBucket } from "@/tests/bucket"

const MINUTE_MS = 60 * 1000
const HOUR_MS = 60 * MINUTE_MS
const DAY_MS = 24 * HOUR_MS
const MIB = 1024 * 1024

describe("deleteExpiredRows", () => {
  it("deletes expired messages and invites and keeps the rest", async () => {
    await call(handleSendMessage, { mailbox: randomId(), kind: "play", data: sealed(20) })
    await call(handleSendMessage, { mailbox: randomId(), kind: "card", data: sealed(20) })
    await call(handleCreateInvite, { invite: randomId(), owner: randomId() })
    const accepted = { invite: randomId(), owner: randomId() }
    await call(handleCreateInvite, accepted)

    advanceClock(6 * DAY_MS)
    await call(handleAcceptInvite, { invite: accepted.invite, data: sealed(20) })
    advanceClock(2 * DAY_MS)
    const deleted = await deleteExpiredRows(new Date())

    expect(deleted).toEqual({ messages: 1, invites: 1, files: 0 })
    expect(await db.select({ kind: messages.kind }).from(messages)).toEqual([{ kind: "card" }])
    expect(await db.$count(invites)).toBe(1)
  })

  it("deletes a used invite at its expiry, 7 days after the accept", async () => {
    const used = { invite: randomId(), owner: randomId() }
    await call(handleCreateInvite, used)
    await call(handleAcceptInvite, { invite: used.invite, data: sealed(20) })
    await call(handleDeleteInvite, used)

    advanceClock(7 * DAY_MS - 1000)
    const before = await deleteExpiredRows(new Date())
    advanceClock(2000)
    const after = await deleteExpiredRows(new Date())

    expect(before.invites).toBe(0)
    expect(after.invites).toBe(1)
    expect(await db.$count(invites)).toBe(0)
  })
})

describe("deleteExpiredRows for Camp", () => {
  it("deletes a camp state after 10 minutes and a signal after 12 hours", async () => {
    await call(handleSendMessage, { mailbox: randomId(), kind: "camp", data: sealed(20) })
    await call(handleSendMessage, { mailbox: randomId(), kind: "signal", data: sealed(20) })

    advanceClock(10 * MINUTE_MS)
    const tenMinutes = await deleteExpiredRows(new Date())
    advanceClock(12 * HOUR_MS)
    const halfDay = await deleteExpiredRows(new Date())

    expect(tenMinutes.messages).toBe(1)
    expect(halfDay.messages).toBe(1)
    expect(await db.$count(messages)).toBe(0)
  })
})

describe("deleteExpiredRows for song files", () => {
  async function uploadedFile() {
    const owner = randomId()
    const created = await call(handleCreateFile, { owner, size: 10, recipients: [{ mailbox: randomId(), token: randomId() }] })
    expect(created.status).toBe(201)
    expect((await fetch(created.body.urls[0], { method: "PUT", body: randomBytes(26) })).status).toBe(200)
    return { owner, file: created.body.file as string, url: created.body.urls[0] as string }
  }

  it("deletes a file's parts once its 3 days are over, and its row an hour later", async () => {
    const bucket = useFakeBucket()
    const sent = await uploadedFile()

    advanceClock(3 * DAY_MS - 1000)
    const before = await deleteExpiredRows(new Date())
    const partsBefore = bucket.objects.size
    advanceClock(1000)
    const atEnd = await deleteExpiredRows(new Date())
    const partsAtEnd = bucket.objects.size
    advanceClock(HOUR_MS)
    const hourLater = await deleteExpiredRows(new Date())

    expect([before.files, atEnd.files, hourLater.files]).toEqual([0, 0, 1])
    expect(partsBefore).toBe(1)
    expect(partsAtEnd).toBe(0)
    expect(await db.$count(files)).toBe(0)
    expect(sent.file).toMatch(/^[A-Za-z0-9_-]{22}$/)
  })

  it("keeps a file not done in the bucket guard past its links' hour while it holds a part, and not one that holds none", async () => {
    useFakeBucket()
    vi.stubEnv("HUDDLE_MAX_BUCKET_MB", "1")
    await uploadedFile()
    const declared = await call(handleCreateFile, { owner: randomId(), size: MIB - 10, recipients: [{ mailbox: randomId(), token: randomId() }] })

    advanceClock(LIMITS.fileLinkMs + LIMITS.cleanupEveryMs)
    await deleteExpiredRows(new Date())
    const fits = await call(handleCreateFile, { owner: randomId(), size: MIB - 10, recipients: [{ mailbox: randomId(), token: randomId() }] })
    const over = await call(handleCreateFile, { owner: randomId(), size: 1, recipients: [{ mailbox: randomId(), token: randomId() }] })

    expect(declared.status).toBe(201)
    expect(fits.status).toBe(201)
    expect(over).toMatchObject({ status: 503, body: { error: "storage_full" } })
  })

  it("deletes a part an upload link still put after its owner deleted the file", async () => {
    const bucket = useFakeBucket()
    const sent = await uploadedFile()
    await call(handleDeleteFile, { owner: sent.owner, file: sent.file })

    const late = await fetch(sent.url, { method: "PUT", body: randomBytes(26) })
    await deleteExpiredRows(new Date())

    expect(late.status).toBe(200)
    expect(bucket.objects.size).toBe(0)
    expect(await db.$count(files)).toBe(1)
  })

  it("keeps an ended file's row when the bucket answers a list with something that is no list", async () => {
    const bucket = useFakeBucket()
    await uploadedFile()

    advanceClock(3 * DAY_MS + HOUR_MS)
    bucket.garbledList = true
    const failed = await deleteExpiredRows(new Date())

    expect(failed.files).toBe(0)
    expect(await db.$count(files)).toBe(1)
    expect(bucket.objects.size).toBe(1)
  })

  it("keeps an ended file's row while the bucket fails, and deletes it on a later run", async () => {
    const bucket = useFakeBucket()
    await uploadedFile()

    advanceClock(3 * DAY_MS + HOUR_MS)
    bucket.down = true
    const failed = await deleteExpiredRows(new Date())
    const rowsWhileDown = await db.$count(files)
    bucket.down = false
    const later = await deleteExpiredRows(new Date())

    expect(failed.files).toBe(0)
    expect(rowsWhileDown).toBe(1)
    expect(later.files).toBe(1)
    expect(bucket.objects.size).toBe(0)
  })

  /** Makes the bucket fail every call about `file`'s parts, as an object it keeps refusing. */
  function failCallsFor(file: string) {
    const bucketFetch = globalThis.fetch
    vi.stubGlobal("fetch", async (input: Request | string | URL, init?: RequestInit) =>
      decodeURIComponent(input instanceof Request ? input.url : String(input)).includes(`f/${file}/`)
        ? new Response("<Error><Code>AccessDenied</Code></Error>", { status: 403 })
        : bucketFetch(input, init),
    )
  }

  it("deletes the other ended files when the bucket keeps failing on one", async () => {
    const bucket = useFakeBucket()
    const stuck = await uploadedFile()
    await uploadedFile()
    failCallsFor(stuck.file)

    advanceClock(3 * DAY_MS + HOUR_MS)
    const deleted = await deleteExpiredRows(new Date())

    expect(deleted.files).toBe(1)
    expect([...bucket.objects.keys()]).toEqual([`f/${stuck.file}/0000`])
    expect(await db.$count(files)).toBe(1)
  })

  it("keeps counting the other uploads in the bucket guard when the bucket keeps failing on one, and that one too", async () => {
    useFakeBucket()
    const stuck = await uploadedFile()
    const other = await uploadedFile()
    failCallsFor(stuck.file)

    advanceClock(LIMITS.fileLinkMs + LIMITS.cleanupEveryMs)
    const now = new Date()
    await deleteExpiredRows(now)
    const counted = await db.select({ id: files.id, createdAt: files.createdAt }).from(files)

    expect(counted.map(({ id, createdAt }) => [id, createdAt]).sort()).toEqual([[stuck.file, now], [other.file, now]].sort())
  })

  it("runs once for cleanups that overlap, as one a slow bucket holds can outlast the 10 minutes", async () => {
    useFakeBucket()
    await uploadedFile()
    let lists = 0
    const bucketFetch = globalThis.fetch
    vi.stubGlobal("fetch", async (input: Request | string | URL, init?: RequestInit) => {
      if (String(input instanceof Request ? input.url : input).includes("list-type=2")) lists++
      return bucketFetch(input, init)
    })

    advanceClock(3 * DAY_MS + HOUR_MS)
    const [first, second] = await Promise.all([deleteExpiredRows(new Date()), deleteExpiredRows(new Date())])

    expect(lists).toBe(1)
    expect(first.files).toBe(1)
    expect(second).toEqual(first)
  })

  it("gives up on a bucket call that never answers, and deletes the other ended files", async () => {
    const bucket = useFakeBucket()
    const stuck = await uploadedFile()
    await uploadedFile()
    const bucketFetch = globalThis.fetch
    vi.stubGlobal("fetch", (input: Request | string | URL, init?: RequestInit) =>
      input instanceof Request && decodeURIComponent(input.url).includes(`f/${stuck.file}/`)
        ? new Promise((_, reject) => input.signal.addEventListener("abort", () => reject(input.signal.reason)))
        : bucketFetch(input, init),
    )
    const wait = LIMITS.bucketWaitMs
    LIMITS.bucketWaitMs = 200
    try {
      advanceClock(3 * DAY_MS + HOUR_MS)
      const deleted = await Promise.race([deleteExpiredRows(new Date()), sleep(5_000).then(() => "still waiting")])

      expect(deleted).toMatchObject({ files: 1 })
      expect([...bucket.objects.keys()]).toEqual([`f/${stuck.file}/0000`])
    } finally {
      LIMITS.bucketWaitMs = wait
    }
  })

  it("lets a cleanup go that the database never answers, so the next one runs", async () => {
    const wait = LIMITS.cleanupWaitMs
    LIMITS.cleanupWaitMs = 200
    const stuck = vi.spyOn(db, "delete").mockReturnValueOnce({ where: () => new Promise(() => {}) } as never)
    try {
      const hung = await Promise.race([deleteExpiredRows(new Date()).catch(() => "let go"), sleep(5_000).then(() => "still waiting")])
      stuck.mockRestore()
      const next = await Promise.race([deleteExpiredRows(new Date()), sleep(5_000).then(() => "still waiting")])

      expect(hung).toBe("let go")
      expect(next).toMatchObject({ messages: 0, invites: 0, files: 0 })
    } finally {
      stuck.mockRestore()
      LIMITS.cleanupWaitMs = wait
    }
  })
})

describe("the storage guard", () => {
  afterEach(() => {
    delete process.env.HUDDLE_MAX_STORE_MB
  })

  async function sendCard() {
    return call(handleSendMessage, { mailbox: randomId(), kind: "card", data: sealed(LIMITS.dataBytes.card) })
  }

  it("refuses writes once the stored data passes its size, still serves reads, and keeps its answer 5 minutes", async () => {
    process.env.HUDDLE_MAX_STORE_MB = "1"
    for (let i = 0; i < MIB / LIMITS.dataBytes.card; i++) expect((await sendCard()).status).toBe(201)

    advanceClock(LIMITS.storeCheckMs)
    const send = await sendCard()
    const invite = await call(handleCreateInvite, { invite: randomId(), owner: randomId() })
    const read = await call(handleInbox, { mailboxes: [{ mailbox: randomId() }] })
    await db.delete(messages)
    const stillFull = await sendCard()
    advanceClock(LIMITS.storeCheckMs)
    const later = await sendCard()

    expect(send).toMatchObject({ status: 503, body: { error: "storage_full" } })
    expect(invite).toMatchObject({ status: 503, body: { error: "storage_full" } })
    expect(read.status).toBe(200)
    expect(stillFull.status).toBe(503)
    expect(later.status).toBe(201)
  })

  it("never refuses a now or a Camp state, nor counts them, as each replaces its own and goes in 10 minutes", async () => {
    process.env.HUDDLE_MAX_STORE_MB = "1"
    for (let i = 0; i <= MIB / LIMITS.dataBytes.now; i++) {
      expect((await call(handleSendMessage, { mailbox: randomId(), kind: "now", data: sealed(LIMITS.dataBytes.now) })).status).toBe(201)
    }
    // Past any measure the tests before kept, so each of these asks the database.
    advanceClock(2 * LIMITS.storeCheckMs)
    const card = await sendCard()
    process.env.HUDDLE_MAX_STORE_MB = "0"
    advanceClock(2 * LIMITS.storeCheckMs)
    const now = await call(handleSendMessage, { mailbox: randomId(), kind: "now", data: sealed(20) })
    const camp = await call(handleSendMessage, { mailbox: randomId(), kind: "camp", data: sealed(20) })
    const refused = await sendCard()

    expect(card.status).toBe(201)
    expect(now.status).toBe(201)
    expect(camp.status).toBe(201)
    expect(refused).toMatchObject({ status: 503, body: { error: "storage_full" } })
  })

  it("refuses nows and Camp states past their own ceiling, and only them, so many addresses cannot fill the volume with them", async () => {
    const ceiling = LIMITS.briefStoreMb
    LIMITS.briefStoreMb = 1
    try {
      for (let i = 0; i < MIB / LIMITS.dataBytes.now; i++) {
        expect((await call(handleSendMessage, { mailbox: randomId(), kind: "now", data: sealed(LIMITS.dataBytes.now) })).status).toBe(201)
      }
      // Past any measure the tests before kept, so these ask the database.
      advanceClock(2 * LIMITS.storeCheckMs)
      const now = await call(handleSendMessage, { mailbox: randomId(), kind: "now", data: sealed(20) })
      const camp = await call(handleSendMessage, { mailbox: randomId(), kind: "camp", data: sealed(20) })
      const card = await sendCard()
      const play = await call(handleSendMessage, { mailbox: randomId(), kind: "play", data: sealed(20) })

      expect(now).toMatchObject({ status: 503, body: { error: "storage_full" } })
      expect(camp).toMatchObject({ status: 503, body: { error: "storage_full" } })
      expect(card.status).toBe(201)
      expect(play.status).toBe(201)
    } finally {
      LIMITS.briefStoreMb = ceiling
    }
  })

  it("counts each message and invite answer at least 1 KiB of data, as the daily caps charge them", async () => {
    process.env.HUDDLE_MAX_STORE_MB = "1"
    // 1 KiB is 1,366 characters of base64url; half the rows messages, half answers, each of one byte.
    const half = Math.ceil(MIB / Math.ceil((LIMITS.storedMinBytes * 4) / 3) / 2)
    const at = new Date()
    const until = new Date(at.getTime() + DAY_MS)
    await db.insert(messages).values(
      Array.from({ length: half }, () => ({ mailboxHash: storageKey(randomId()), kind: "card" as const, data: "aa", size: 1, sentAt: at, expiresAt: until })),
    )
    await db.insert(invites).values(
      Array.from({ length: half }, () => ({ inviteHash: storageKey(randomId()), ownerHash: storageKey(randomId()), data: "aa", createdAt: at, acceptedAt: at, expiresAt: until })),
    )
    // Past any measure the tests before kept (the one before measured 2 periods on), so this one asks the database.
    advanceClock(3 * LIMITS.storeCheckMs)

    expect(await storeIsFull()).toBe(true)
  })

  it("measures once for writes that arrive together", async () => {
    advanceClock(LIMITS.storeCheckMs)
    const measured = vi.spyOn(db, "execute")

    await Promise.all([storeIsFull(), storeIsFull(), storeIsFull()])

    expect(measured).toHaveBeenCalledTimes(1)
    measured.mockRestore()
  })

  it("counts no send in the mailbox's window when measuring the store fails", async () => {
    const mailbox = randomId()
    enforceRate(`sends:${storageKey(mailbox)}`, LIMITS.rate.mailboxSends, LIMITS.rate.mailboxSends.limit - 1)
    // Past any measure the tests before kept, so this one asks the database.
    advanceClock(2 * LIMITS.storeCheckMs)
    const measure = vi.spyOn(db, "execute").mockRejectedValueOnce(new Error("connection lost"))
    const failed = await call(handleSendMessage, { mailbox, kind: "card", data: sealed(20) })
    measure.mockRestore()
    const retried = await call(handleSendMessage, { mailbox, kind: "card", data: sealed(20) })

    expect(failed).toMatchObject({ status: 500, body: { error: "server_error" } })
    expect(retried.status).toBe(201)
  })
})
