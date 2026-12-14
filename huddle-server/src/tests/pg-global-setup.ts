import { execFile } from "node:child_process"
import { promisify } from "node:util"

// The race specs against a real Postgres (vitest.pg.config.ts): migrates the throwaway database the run was given.
export async function setup() {
  // No database: vitest.pg.config.ts includes no specs, and the run passes with none.
  if (!process.env.HUDDLE_RACE_DATABASE_URL) return
  // Every test empties the tables, so only a database on this machine is taken.
  const { hostname } = new URL(process.env.HUDDLE_RACE_DATABASE_URL)
  if (!["127.0.0.1", "localhost", "[::1]"].includes(hostname)) throw new Error(`HUDDLE_RACE_DATABASE_URL must be a local database, not ${hostname}`)
  process.env.DATABASE_URL = process.env.HUDDLE_RACE_DATABASE_URL
  await promisify(execFile)("pnpm", ["--silent", "db:migrate"], { env: process.env })
}
