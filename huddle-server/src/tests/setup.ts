import { afterAll, afterEach, beforeEach, vi } from "vitest"
import { db } from "@/db"
import { files, invites, messages } from "@/db/schema"

beforeEach(async () => {
  await db.delete(messages)
  await db.delete(invites)
  await db.delete(files)
})

afterEach(() => {
  vi.useRealTimers()
})

afterAll(async () => {
  await db.$client.end()
})
