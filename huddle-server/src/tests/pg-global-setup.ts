import { execFile } from "node:child_process"
import { promisify } from "node:util"

// The race specs against a real Postgres (vitest.pg.config.ts): migrates the throwaway database the run was given.
export async function setup() {
  process.env.DATABASE_URL = process.env.HUDDLE_RACE_DATABASE_URL
  await promisify(execFile)("pnpm", ["--silent", "db:migrate"], { env: process.env })
}
