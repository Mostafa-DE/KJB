import { randomBytes } from "node:crypto"
import { beforeEach, describe, expect, it, vi } from "vitest"
import { db } from "@/db"
import { fileRecipients, files } from "@/db/schema"
import { LIMITS } from "@/lib/limits"
import { useFakeBucket } from "@/tests/bucket"
import { advanceClock, call, randomId, randomIp } from "@/tests/api"
import { handleAckFile } from "./ack"
import { handleCreateFile } from "./create"
import { handleDeleteFile } from "./delete"
import { handleFileDone } from "./done"
import { handleDownloadFile } from "./download"
import { handleGrantFile } from "./grant"

const MIB = 1024 * 1024
const GIB = 1024 * MIB
const DAY_MS = 24 * 60 * 60 * 1000
const HOUR_MS = 60 * 60 * 1000

let bucket: ReturnType<typeof useFakeBucket>

beforeEach(() => {
  bucket = useFakeBucket()
})

/** Each part's sealed length as the phone makes it (spec 3.1): 64 KiB records, 16 bytes more each, 16 to a part. */
function sealedPartLengths(size: number) {
  const records = Math.ceil(size / 65_536)
  const lengths = []
  for (let first = 0; first < records; first += 16) {
    const count = Math.min(16, records - first)
    lengths.push(Math.min(size - first * 65_536, count * 65_536) + count * 16)
  }
  return lengths
}

function recipient() {
  return { mailbox: randomId(), token: randomId() }
}

async function createdFile(size = 3 * MIB + 100, recipients = [recipient()]) {
  const owner = randomId()
  const created = await call(handleCreateFile, { owner, size, recipients })
  expect(created.status).toBe(201)
  return { owner, size, recipients, file: created.body.file as string, urls: created.body.urls as string[] }
}

/** Uploads each part with the length the phone seals it to, as a phone does. */
async function uploadAll(sent: Awaited<ReturnType<typeof createdFile>>) {
  const lengths = sealedPartLengths(sent.size)
  for (const [index, url] of sent.urls.entries()) {
    expect((await fetch(url, { method: "PUT", body: randomBytes(lengths[index]) })).status).toBe(200)
  }
}

function objectsOf(file: string) {
  return [...bucket.objects.keys()].filter((key) => key.startsWith(`f/${file}/`))
}

describe("POST /api/v1/files/create", () => {
  it("makes a file that lasts 3 days, with one upload link per part of 1 MiB of the song", async () => {
    const before = Date.now()
    const owner = randomId()

    const created = await call(handleCreateFile, { owner, size: 3 * MIB + 1, recipients: [recipient()] })

    expect(created.status).toBe(201)
    expect(created.body.file).toMatch(/^[A-Za-z0-9_-]{22}$/)
    expect(created.body.parts).toBe(4)
    expect(created.body.expiresAt).toBeGreaterThanOrEqual(before + 3 * DAY_MS)
    expect(created.body.expiresAt).toBeLessThanOrEqual(Date.now() + 3 * DAY_MS)
    expect(created.body.urls).toHaveLength(4)
    const first = new URL(created.body.urls[0])
    expect(first.host).toBe("songs-k3q9x1.bucket.test")
    expect(first.pathname).toBe(`/f/${created.body.file}/0000`)
    expect(new URL(created.body.urls[3]).pathname).toBe(`/f/${created.body.file}/0003`)
    expect(first.searchParams.get("X-Amz-SignedHeaders")).toBe("content-length;host")
    expect(first.searchParams.get("X-Amz-Expires")).toBe("3600")
  })

  it("counts parts by the song's size: 1 byte, exactly 1 MiB, 1 MiB and 1 byte, 150 MiB", async () => {
    const parts = []
    for (const size of [1, MIB, MIB + 1, 150 * MIB]) {
      parts.push((await call(handleCreateFile, { owner: randomId(), size, recipients: [recipient()] })).body.parts)
    }

    expect(parts).toEqual([1, 1, 2, 150])
  })

  it("refuses a song over 150 MiB", async () => {
    const fits = await call(handleCreateFile, { owner: randomId(), size: LIMITS.fileBytes, recipients: [recipient()] })
    const over = await call(handleCreateFile, { owner: randomId(), size: LIMITS.fileBytes + 1, recipients: [recipient()] })

    expect(fits.status).toBe(201)
    expect(over).toMatchObject({ status: 413, body: { error: "too_large" } })
  })

  it("takes 1 to 9 recipients, each mailbox and token once, no token the same as the owner id", async () => {
    const owner = randomId()
    const one = recipient()
    const body = (recipients: unknown) => ({ owner: randomId(), size: 10, recipients })

    const none = await call(handleCreateFile, body([]))
    const ten = await call(handleCreateFile, body(Array.from({ length: 10 }, recipient)))
    const sameMailbox = await call(handleCreateFile, body([one, { mailbox: one.mailbox, token: randomId() }]))
    const sameToken = await call(handleCreateFile, body([one, { mailbox: randomId(), token: one.token }]))
    const ownerToken = await call(handleCreateFile, { owner, size: 10, recipients: [{ mailbox: randomId(), token: owner }] })
    const nine = await call(handleCreateFile, body(Array.from({ length: 9 }, recipient)))

    for (const refused of [none, ten, sameMailbox, sameToken, ownerToken]) {
      expect(refused).toMatchObject({ status: 400, body: { error: "bad_request", field: "recipients" } })
    }
    expect(nine.status).toBe(201)
  })

  it("refuses a size that is not a whole number from 1", async () => {
    for (const size of [0, -1, 1.5, "10"]) {
      const created = await call(handleCreateFile, { owner: randomId(), size, recipients: [recipient()] })
      expect(created).toMatchObject({ status: 400, body: { field: "size" } })
    }
  })

  it("refuses an owner id already in use", async () => {
    const sent = await createdFile()

    const again = await call(handleCreateFile, { owner: sent.owner, size: 10, recipients: [recipient()] })

    expect(again).toMatchObject({ status: 409, body: { error: "file_exists" } })
  })

  it("stores only hashes of the owner id, the tokens and the mailboxes", async () => {
    const sent = await createdFile(10, [recipient(), recipient()])

    const stored = JSON.stringify([await db.select().from(files), await db.select().from(fileRecipients)])

    for (const secret of [sent.owner, ...sent.recipients.flatMap(({ mailbox, token }) => [mailbox, token])]) {
      expect(stored).not.toContain(secret)
    }
    expect(await db.$count(fileRecipients)).toBe(2)
  })

  it("allows 120 files an hour from one address", async () => {
    const ip = randomIp()
    for (let i = 0; i < LIMITS.rate.fileCreate.limit; i++) {
      const created = await call(handleCreateFile, { owner: randomId(), size: 10, recipients: [recipient()] }, { ip })
      expect(created.status).toBe(201)
    }

    const refused = await call(handleCreateFile, { owner: randomId(), size: 10, recipients: [recipient()] }, { ip })

    expect(refused).toMatchObject({ status: 429, body: { error: "rate_limited" } })
    expect(Number(refused.headers.get("Retry-After"))).toBeGreaterThan(3500)
  })

  it("lets 2 GiB of songs a day into one mailbox, counting none of a refused file in any of its mailboxes", async () => {
    const full = randomId()
    const other = randomId()
    const size = 150 * MIB
    const fitting = Math.floor((2 * GIB) / size)
    for (let i = 0; i < fitting; i++) {
      const created = await call(handleCreateFile, { owner: randomId(), size, recipients: [{ mailbox: full, token: randomId() }] })
      expect(created.status).toBe(201)
    }

    const refused = await call(handleCreateFile, {
      owner: randomId(),
      size,
      recipients: [
        { mailbox: other, token: randomId() },
        { mailbox: full, token: randomId() },
      ],
    })
    const small = await call(handleCreateFile, { owner: randomId(), size: 2 * GIB - fitting * size, recipients: [{ mailbox: full, token: randomId() }] })
    const otherRoom = []
    for (let i = 0; i <= fitting; i++) {
      const created = await call(handleCreateFile, {
        owner: randomId(),
        size: i < fitting ? size : 2 * GIB - fitting * size,
        recipients: [{ mailbox: other, token: randomId() }],
      })
      otherRoom.push(created.status)
    }
    advanceClock(DAY_MS)
    const nextDay = await call(handleCreateFile, { owner: randomId(), size, recipients: [{ mailbox: full, token: randomId() }] })

    expect(refused).toMatchObject({ status: 429, body: { error: "rate_limited" } })
    expect(Number(refused.headers.get("Retry-After"))).toBeGreaterThan(DAY_MS / 1000 - 3600)
    expect(small.status).toBe(201)
    expect(otherRoom).toEqual(Array(fitting + 1).fill(201))
    expect(nextDay.status).toBe(201)
  })

  it("lets 10 GiB of songs a day from one address, a file to several friends counted once", async () => {
    const ip = randomIp()
    const size = 150 * MIB
    for (let i = 0; i < Math.floor((10 * GIB) / size); i++) {
      // Spread over the day, inside the 2 GiB an hour.
      if (i > 0 && i % Math.floor((2 * GIB) / size) === 0) advanceClock(HOUR_MS)
      const created = await call(handleCreateFile, { owner: randomId(), size, recipients: [recipient(), recipient()] }, { ip })
      expect(created.status).toBe(201)
    }

    const refused = await call(handleCreateFile, { owner: randomId(), size, recipients: [recipient()] }, { ip })

    expect(refused).toMatchObject({ status: 429, body: { error: "rate_limited" } })
  })

  it("lets 2 GiB of songs an hour from one address, so files it never uploads hold little of the bucket", async () => {
    const ip = randomIp()
    const size = 150 * MIB
    for (let i = 0; i < Math.floor((2 * GIB) / size); i++) {
      const created = await call(handleCreateFile, { owner: randomId(), size, recipients: [recipient()] }, { ip })
      expect(created.status).toBe(201)
    }

    const refused = await call(handleCreateFile, { owner: randomId(), size, recipients: [recipient()] }, { ip })
    advanceClock(HOUR_MS)
    const nextHour = await call(handleCreateFile, { owner: randomId(), size, recipients: [recipient()] }, { ip })

    expect(refused).toMatchObject({ status: 429, body: { error: "rate_limited" } })
    expect(Number(refused.headers.get("Retry-After"))).toBeLessThanOrEqual(HOUR_MS / 1000)
    expect(nextHour.status).toBe(201)
  })

  it("counts none of the daily amounts for a file refused as file_exists", async () => {
    const sent = await createdFile(10)
    const ip = randomIp()
    const mailbox = randomId()
    const size = 150 * MIB
    const answers = []
    for (let i = 0; i <= Math.floor((2 * GIB) / size); i++) {
      answers.push((await call(handleCreateFile, { owner: sent.owner, size, recipients: [{ mailbox, token: randomId() }] }, { ip })).body)
    }

    const fresh = await call(handleCreateFile, { owner: randomId(), size, recipients: [{ mailbox, token: randomId() }] }, { ip })

    expect(answers).toEqual(Array(answers.length).fill({ error: "file_exists" }))
    expect(fresh.status).toBe(201)
  })

  it("counts a file against the bucket guard while its upload links work, and for its days once done", async () => {
    vi.stubEnv("HUDDLE_MAX_BUCKET_MB", "3")
    const done = await createdFile(2 * MIB)
    await uploadAll(done)
    expect((await call(handleFileDone, { owner: done.owner, file: done.file })).status).toBe(200)

    const declared = await call(handleCreateFile, { owner: randomId(), size: MIB, recipients: [recipient()] })
    const whileUploading = await call(handleCreateFile, { owner: randomId(), size: 1, recipients: [recipient()] })
    advanceClock(LIMITS.fileLinkMs)
    const linksEnded = await call(handleCreateFile, { owner: randomId(), size: MIB, recipients: [recipient()] })
    const overDone = await call(handleCreateFile, { owner: randomId(), size: 1, recipients: [recipient()] })

    expect(declared.status).toBe(201)
    expect(whileUploading).toMatchObject({ status: 503, body: { error: "storage_full" } })
    expect(linksEnded.status).toBe(201)
    expect(overDone).toMatchObject({ status: 503, body: { error: "storage_full" } })
  })

  it("counts a file again for the hour of the new upload links done gives it", async () => {
    vi.stubEnv("HUDDLE_MAX_BUCKET_MB", "3")
    const sent = await createdFile(2 * MIB)

    advanceClock(LIMITS.fileLinkMs)
    const incomplete = await call(handleFileDone, { owner: sent.owner, file: sent.file })
    const over = await call(handleCreateFile, { owner: randomId(), size: 2 * MIB, recipients: [recipient()] })

    expect(incomplete).toMatchObject({ status: 409, body: { error: "incomplete", missing: [0, 1] } })
    expect(over).toMatchObject({ status: 503, body: { error: "storage_full" } })
  })

  it("counts none of the amounts for a file refused while the server has no bucket", async () => {
    const ip = randomIp()
    const size = 150 * MIB
    vi.stubEnv("HUDDLE_BUCKET", "")
    for (let i = 0; i <= Math.floor((2 * GIB) / size); i++) {
      expect((await call(handleCreateFile, { owner: randomId(), size, recipients: [recipient()] }, { ip })).status).toBe(503)
    }
    useFakeBucket()

    const created = await call(handleCreateFile, { owner: randomId(), size, recipients: [recipient()] }, { ip })

    expect(created.status).toBe(201)
  })

  it("refuses new files once the songs kept reach HUDDLE_MAX_BUCKET_MB", async () => {
    vi.stubEnv("HUDDLE_MAX_BUCKET_MB", "300")

    const first = await call(handleCreateFile, { owner: randomId(), size: 150 * MIB, recipients: [recipient()] })
    const second = await call(handleCreateFile, { owner: randomId(), size: 150 * MIB, recipients: [recipient()] })
    const third = await call(handleCreateFile, { owner: randomId(), size: 1, recipients: [recipient()] })

    expect(first.status).toBe(201)
    expect(second.status).toBe(201)
    expect(third).toMatchObject({ status: 503, body: { error: "storage_full" } })
  })

  it("answers 503 files_unavailable while the server has no bucket", async () => {
    vi.stubEnv("HUDDLE_BUCKET", "")

    const created = await call(handleCreateFile, { owner: randomId(), size: 10, recipients: [recipient()] })

    expect(created).toMatchObject({ status: 503, body: { error: "files_unavailable" } })
    expect(await db.$count(files)).toBe(0)
  })
})

describe("uploading a file", () => {
  it("takes each part only at the length its link was signed for", async () => {
    const sent = await createdFile(MIB + 1)
    const [full, last] = sealedPartLengths(sent.size)

    const longer = await fetch(sent.urls[0], { method: "PUT", body: randomBytes(full + 1) })
    const shorter = await fetch(sent.urls[1], { method: "PUT", body: randomBytes(last - 1) })
    const right = await fetch(sent.urls[0], { method: "PUT", body: randomBytes(full) })

    expect(full).toBe(MIB + 256)
    expect(last).toBe(17)
    expect(longer.status).toBe(403)
    expect(shorter.status).toBe(403)
    expect(right.status).toBe(200)
    expect(objectsOf(sent.file)).toEqual([`f/${sent.file}/0000`])
  })

  it("gives links that stop working after an hour", async () => {
    const sent = await createdFile(10)

    advanceClock(HOUR_MS + 1000)
    const late = await fetch(sent.urls[0], { method: "PUT", body: randomBytes(26) })

    expect(late.status).toBe(403)
  })
})

describe("POST /api/v1/files/done", () => {
  it("answers 409 incomplete with the missing parts and new links for them, then 200 once all are there", async () => {
    const sent = await createdFile(3 * MIB + 100)
    const lengths = sealedPartLengths(sent.size)
    await fetch(sent.urls[0], { method: "PUT", body: randomBytes(lengths[0]) })
    await fetch(sent.urls[2], { method: "PUT", body: randomBytes(lengths[2]) })

    const incomplete = await call(handleFileDone, { owner: sent.owner, file: sent.file })
    advanceClock(HOUR_MS + 1000)
    const missing = incomplete.body.missing as number[]
    const fresh = await call(handleFileDone, { owner: sent.owner, file: sent.file })
    for (const [i, url] of (fresh.body.urls as string[]).entries()) {
      expect((await fetch(url, { method: "PUT", body: randomBytes(lengths[missing[i]]) })).status).toBe(200)
    }
    const done = await call(handleFileDone, { owner: sent.owner, file: sent.file })
    const download = await call(handleDownloadFile, { file: sent.file, token: sent.recipients[0].token })

    expect(incomplete).toMatchObject({ status: 409, body: { error: "incomplete", missing: [1, 3] } })
    expect(incomplete.body.urls).toHaveLength(2)
    expect(new URL(incomplete.body.urls[1]).pathname).toBe(`/f/${sent.file}/0003`)
    expect(done.status).toBe(200)
    expect(download.body.complete).toBe(true)
  })

  it("signs no new links for a file whose last ack lands while done reads the bucket", async () => {
    const sent = await createdFile(2 * MIB)
    bucket.beforeList = () => call(handleAckFile, { file: sent.file, token: sent.recipients[0].token })

    const done = await call(handleFileDone, { owner: sent.owner, file: sent.file })

    expect(done).toMatchObject({ status: 404, body: { error: "gone" } })
  })

  it("knows the file only by its owner id", async () => {
    const sent = await createdFile(10)
    await uploadAll(sent)

    const stranger = await call(handleFileDone, { owner: randomId(), file: sent.file })
    const recipientToken = await call(handleFileDone, { owner: sent.recipients[0].token, file: sent.file })

    expect(stranger).toMatchObject({ status: 404, body: { error: "gone" } })
    expect(recipientToken).toMatchObject({ status: 404, body: { error: "gone" } })
  })
})

describe("POST /api/v1/files/download", () => {
  it("gives a recipient a link per part, read in records by Range", async () => {
    const sent = await createdFile(2 * MIB)
    const part = randomBytes(sealedPartLengths(sent.size)[1])
    await uploadAll(sent)
    await fetch(sent.urls[1], { method: "PUT", body: part })

    const download = await call(handleDownloadFile, { file: sent.file, token: sent.recipients[0].token })
    const record = await fetch(download.body.urls[1], { headers: { Range: "bytes=65552-131103" } })

    expect(download).toMatchObject({ status: 200, body: { size: 2 * MIB, parts: 2, complete: false } })
    expect(download.body.expiresAt).toBeGreaterThan(Date.now() + 3 * DAY_MS - 60_000)
    expect(new URL(download.body.urls[1]).pathname).toBe(`/f/${sent.file}/0001`)
    expect(record.status).toBe(206)
    expect(record.headers.get("Content-Range")).toBe(`bytes 65552-131103/${part.byteLength}`)
    expect(Buffer.from(await record.arrayBuffer())).toEqual(part.subarray(65_552, 131_104))
  })

  it("starts before the upload is done: a part not there yet is 404 at the bucket", async () => {
    const sent = await createdFile(2 * MIB)

    const download = await call(handleDownloadFile, { file: sent.file, token: sent.recipients[0].token })
    const missing = await fetch(download.body.urls[0], { headers: { Range: "bytes=0-65551" } })

    expect(download.status).toBe(200)
    expect(download.body.complete).toBe(false)
    expect(missing.status).toBe(404)
  })

  it("answers 404 gone to a token not given this file, and to every token after 3 days", async () => {
    const sent = await createdFile(10)
    const other = await createdFile(10)

    const stranger = await call(handleDownloadFile, { file: sent.file, token: randomId() })
    const otherToken = await call(handleDownloadFile, { file: sent.file, token: other.recipients[0].token })
    const owner = await call(handleDownloadFile, { file: sent.file, token: sent.owner })
    advanceClock(3 * DAY_MS)
    const expired = await call(handleDownloadFile, { file: sent.file, token: sent.recipients[0].token })

    for (const refused of [stranger, otherToken, owner, expired]) {
      expect(refused).toMatchObject({ status: 404, body: { error: "gone" } })
    }
  })

  it("refuses a file id that is not 22 base64url characters", async () => {
    const download = await call(handleDownloadFile, { file: randomId(), token: randomId() })

    expect(download).toMatchObject({ status: 400, body: { field: "file" } })
  })

  it("allows 600 downloads an hour from one address", async () => {
    const sent = await createdFile(10)
    const ip = randomIp()
    for (let i = 0; i < LIMITS.rate.fileDownload.limit; i++) {
      const download = await call(handleDownloadFile, { file: sent.file, token: sent.recipients[0].token }, { ip })
      expect(download.status).toBe(200)
    }

    const refused = await call(handleDownloadFile, { file: sent.file, token: sent.recipients[0].token }, { ip })

    expect(refused).toMatchObject({ status: 429, body: { error: "rate_limited" } })
  })
})

describe("POST /api/v1/files/ack", () => {
  it("deletes the file and its parts once every recipient has it", async () => {
    const sent = await createdFile(2 * MIB, [recipient(), recipient()])
    await uploadAll(sent)

    const first = await call(handleAckFile, { file: sent.file, token: sent.recipients[0].token })
    const keptForSecond = await call(handleDownloadFile, { file: sent.file, token: sent.recipients[1].token })
    const partsAfterFirst = objectsOf(sent.file)
    const last = await call(handleAckFile, { file: sent.file, token: sent.recipients[1].token })
    const again = await call(handleAckFile, { file: sent.file, token: sent.recipients[1].token })
    const download = await call(handleDownloadFile, { file: sent.file, token: sent.recipients[0].token })

    expect(first.status).toBe(200)
    expect(keptForSecond.status).toBe(200)
    expect(partsAfterFirst).toHaveLength(2)
    expect(last.status).toBe(200)
    expect(again.status).toBe(200)
    expect(objectsOf(sent.file)).toEqual([])
    expect(download).toMatchObject({ status: 404, body: { error: "gone" } })
  })

  it("does not count a token the file was not given", async () => {
    const sent = await createdFile(10)
    await uploadAll(sent)

    const stranger = await call(handleAckFile, { file: sent.file, token: randomId() })

    expect(stranger.status).toBe(200)
    expect(objectsOf(sent.file)).toHaveLength(1)
    expect((await call(handleDownloadFile, { file: sent.file, token: sent.recipients[0].token })).status).toBe(200)
  })

  it("still answers 200 when the bucket fails, and the file is gone for downloads", async () => {
    const sent = await createdFile(10)
    await uploadAll(sent)

    bucket.down = true
    const acked = await call(handleAckFile, { file: sent.file, token: sent.recipients[0].token })
    bucket.down = false
    const download = await call(handleDownloadFile, { file: sent.file, token: sent.recipients[0].token })

    expect(acked.status).toBe(200)
    expect(download).toMatchObject({ status: 404, body: { error: "gone" } })
    expect(objectsOf(sent.file)).toHaveLength(1)
  })
})

describe("POST /api/v1/files/grant", () => {
  it("gives a friend who joins later a token of their own, counted in their mailbox once", async () => {
    const sent = await createdFile(150 * MIB)
    const late = randomId()
    const fitting = Math.floor((2 * GIB) / (150 * MIB))
    for (let i = 0; i < fitting - 1; i++) {
      expect((await call(handleCreateFile, { owner: randomId(), size: 150 * MIB, recipients: [{ mailbox: late, token: randomId() }] })).status).toBe(201)
    }

    const token = randomId()
    const granted = await call(handleGrantFile, { owner: sent.owner, file: sent.file, mailbox: late, token })
    const sameMailbox = await call(handleGrantFile, { owner: sent.owner, file: sent.file, mailbox: late, token: randomId() })
    const download = await call(handleDownloadFile, { file: sent.file, token })
    const overQuota = await call(handleCreateFile, { owner: randomId(), size: 150 * MIB, recipients: [{ mailbox: late, token: randomId() }] })

    expect(granted.status).toBe(200)
    expect(sameMailbox.status).toBe(200)
    expect(download.status).toBe(200)
    expect(overQuota).toMatchObject({ status: 429, body: { error: "rate_limited" } })
  })

  it("refuses a 10th recipient, and a token the same as the owner id", async () => {
    const sent = await createdFile(10, Array.from({ length: 8 }, recipient))

    const ninth = await call(handleGrantFile, { owner: sent.owner, file: sent.file, ...recipient() })
    const tenth = await call(handleGrantFile, { owner: sent.owner, file: sent.file, ...recipient() })
    const ownerToken = await call(handleGrantFile, { owner: sent.owner, file: sent.file, mailbox: randomId(), token: sent.owner })

    expect(ninth.status).toBe(200)
    expect(tenth).toMatchObject({ status: 409, body: { error: "too_many_recipients" } })
    expect(ownerToken).toMatchObject({ status: 400, body: { field: "token" } })
  })

  it("knows the file only by its owner id, and only while it lasts", async () => {
    const sent = await createdFile(10)

    const stranger = await call(handleGrantFile, { owner: randomId(), file: sent.file, ...recipient() })
    advanceClock(3 * DAY_MS)
    const expired = await call(handleGrantFile, { owner: sent.owner, file: sent.file, ...recipient() })

    expect(stranger).toMatchObject({ status: 404, body: { error: "gone" } })
    expect(expired).toMatchObject({ status: 404, body: { error: "gone" } })
  })

  it("does not reopen a file every recipient already has", async () => {
    const sent = await createdFile(10)
    await call(handleAckFile, { file: sent.file, token: sent.recipients[0].token })

    const granted = await call(handleGrantFile, { owner: sent.owner, file: sent.file, ...recipient() })

    expect(granted).toMatchObject({ status: 404, body: { error: "gone" } })
  })
})

describe("POST /api/v1/files/delete", () => {
  it("deletes the owner's file and its parts, once", async () => {
    const sent = await createdFile(2 * MIB)
    await uploadAll(sent)

    const stranger = await call(handleDeleteFile, { owner: randomId(), file: sent.file })
    const deleted = await call(handleDeleteFile, { owner: sent.owner, file: sent.file })
    const again = await call(handleDeleteFile, { owner: sent.owner, file: sent.file })
    const download = await call(handleDownloadFile, { file: sent.file, token: sent.recipients[0].token })

    expect(stranger).toMatchObject({ status: 200, body: { deleted: 0 } })
    expect(deleted).toMatchObject({ status: 200, body: { deleted: 1 } })
    expect(again).toMatchObject({ status: 200, body: { deleted: 0 } })
    expect(objectsOf(sent.file)).toEqual([])
    expect(download).toMatchObject({ status: 404, body: { error: "gone" } })
  })
})
