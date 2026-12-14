import { createHash, randomBytes } from "node:crypto"
import { expect } from "vitest"
import { db, storageKey } from "@/db"
import { syncAccounts } from "@/db/schema"
import { handleSyncOpen } from "@/routes/api/v1/sync/open"
import { handleSyncPull } from "@/routes/api/v1/sync/pull"
import { handleSyncPush } from "@/routes/api/v1/sync/push"
import { apiRequest, call, randomIp } from "@/tests/api"

/** Kind `device`, whose items the server marks with the pushing device's id. */
export const DEVICE_KIND = 0x0b

/** A sealed item of the largest padded size, 48 KiB, as `seal` gives it back. */
export const FULL_ITEM_BYTES = 48 * 1024 + 29

/**
 * A sync account inserted as create (Y1b) will leave it: answers its row with the handle and `auth` that open it, both
 * base64url.
 */
export async function seedAccount({ owner = false } = {}) {
  const handle = randomBytes(16).toString("base64url")
  const auth = randomBytes(32)
  const now = new Date()
  const [account] = await db
    .insert(syncAccounts)
    .values({
      id: randomBytes(16).toString("base64url"),
      handleHash: storageKey(handle),
      verifier: createHash("sha256").update(auth).digest("hex"),
      owner,
      lineageId: randomBytes(16).toString("base64url"),
      keyVersion: 1,
      createdAt: now,
      lastPulled: now,
    })
    .returning()
  return { ...account, handle, auth: auth.toString("base64url") }
}

/** Opens `account` from a new device; answers its token and server device id. */
export async function join(account: { handle: string; auth: string }, ip?: string) {
  const opened = await call(handleSyncOpen, { handle: account.handle, auth: account.auth }, { ip })
  expect(opened.status).toBe(200)
  return opened.body as { token: string; device: string; owner: boolean }
}

export type Item = { id: Buffer; kind: number; keyVersion: number; sealed: Buffer }

/** An item with a random id and `bytes` of made-up ciphertext. */
export function item(bytes = 300, kind = 0x22): Item {
  return { id: randomBytes(16), kind, keyVersion: 1, sealed: randomBytes(bytes) }
}

function u32(value: number) {
  const bytes = Buffer.alloc(4)
  bytes.writeUInt32BE(value)
  return bytes
}

/** A push body as draft 5 lays it out: count, then each item, then the sealed head. */
export function pushBody(items: Item[], head = randomBytes(120)) {
  return Buffer.concat([
    u32(items.length),
    ...items.flatMap((entry) => [entry.id, Buffer.of(entry.kind), u32(entry.keyVersion), Buffer.alloc(16), u32(entry.sealed.length), entry.sealed]),
    u32(head.length),
    head,
  ])
}

/** Posts a push body with this token and pulled-to seq, and reads the JSON answer. */
export async function push(token: string, pulledTo: number, body: Buffer, { ip = randomIp(), contentType = "application/octet-stream" } = {}) {
  const response = await handleSyncPush(
    new Request("https://huddle.test/api/v1/sync/push", {
      method: "POST",
      headers: { "Content-Type": contentType, Authorization: `Bearer ${token}`, "X-Sync-Seq": String(pulledTo), "X-Real-IP": ip },
      body: new Uint8Array(body),
    }),
  )
  return { status: response.status, body: await response.json() }
}

export type PulledItem = Item & { seq: number; updatedAt: number; device: Buffer }

/** Reads a pull answer: next seq, more flag, count, each item with its seq, write time and device, then the head. */
export function readPullAnswer(answer: Buffer) {
  let at = 13
  const items: PulledItem[] = []
  for (let left = answer.readUInt32BE(9); left > 0; left--) {
    const length = answer.readUInt32BE(at + 53)
    items.push({
      id: answer.subarray(at, at + 16),
      kind: answer[at + 16],
      keyVersion: answer.readUInt32BE(at + 17),
      seq: Number(answer.readBigUInt64BE(at + 21)),
      updatedAt: Number(answer.readBigUInt64BE(at + 29)),
      device: answer.subarray(at + 37, at + 53),
      sealed: answer.subarray(at + 57, at + 57 + length),
    })
    at += 57 + length
  }
  const headLength = answer.readUInt32BE(at)
  expect(at + 4 + headLength).toBe(answer.length)
  return { next: Number(answer.readBigUInt64BE(0)), more: answer[8] === 1, items, head: answer.subarray(at + 4) }
}

/** Posts a JSON call to a sync route answering binary, and reads the answer, or the error. */
export async function callBinary(handler: (request: Request) => Promise<Response>, body: unknown, ip?: string) {
  const response = await handler(apiRequest(body, { ip }))
  if (response.status !== 200) return { status: response.status, error: (await response.json()) as { error: string } }
  expect(response.headers.get("content-type")).toBe("application/octet-stream")
  return { status: 200, ...readPullAnswer(Buffer.from(await response.arrayBuffer())) }
}

/** Pulls everything after `after`; fails the test on anything but a 200. */
export async function pull(token: string, after = 0, ip?: string) {
  const answer = await callBinary(handleSyncPull, { token, after }, ip)
  if (answer.status !== 200) throw new Error(`pull answered ${answer.status}`)
  return answer as Extract<typeof answer, { next: number }>
}
