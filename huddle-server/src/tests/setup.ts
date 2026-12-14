import { afterAll, afterEach, beforeEach, vi } from "vitest"
import { db } from "@/db"
import { files, invites, messages, syncAccounts, syncPasses, syncResetEvents, syncResets } from "@/db/schema"

beforeEach(async () => {
  await db.delete(messages)
  await db.delete(invites)
  await db.delete(files)
  // Devices and items go with their accounts.
  await db.delete(syncAccounts)
  await db.delete(syncPasses)
  await db.delete(syncResets)
  await db.delete(syncResetEvents)
})

afterEach(() => {
  vi.useRealTimers()
})

afterAll(async () => {
  await db.$client.end()
})
