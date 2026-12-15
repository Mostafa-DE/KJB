import { defineConfig } from "vitest/config"
import base from "./vitest.config"

// The race specs again, on a real Postgres, which runs transactions side by side as Railway's does (PGlite runs one at a
// time). Only with HUDDLE_RACE_DATABASE_URL set, pointing at a throwaway database: without it nothing runs.
export default defineConfig({
  ...base,
  test: {
    ...base.test,
    include: process.env.HUDDLE_RACE_DATABASE_URL ? ["src/**/race.spec.ts"] : [],
    passWithNoTests: true,
    globalSetup: "./src/tests/pg-global-setup.ts",
  },
})
