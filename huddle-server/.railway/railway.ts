import { bucket, defineRailway, postgres, project, ref, service } from "railway/iac"

// Railway Infrastructure as Code for Huddle (railway.json is deprecated), applied with `railway config plan` and
// `railway config apply` from huddle-server/. The service has no repository: `railway up` from huddle-server/
// uploads the code and deploys it. README.md has the steps.
export default defineRailway(() => {
  const database = postgres("postgres")
  // Song files friends send (API.md, "Song files"), in the service's region. Railway names the S3 bucket "songs-" and a
  // short hash; the service reads it, its endpoint and its key from the bucket's own variables.
  const songs = bucket("songs", { region: "ams" })
  const huddle = service("huddle", {
    build: { builder: "RAILPACK", buildCommand: "pnpm build" },
    start: "pnpm start",
    preDeploy: "pnpm db:migrate",
    healthcheck: "/health",
    healthcheckTimeout: 120,
    // The rate limits are counted in the server's memory (src/lib/api.ts): one replica only.
    replicas: 1,
    deploy: { restartPolicyType: "ON_FAILURE", restartPolicyMaxRetries: 5, sleepApplication: false },
    env: {
      DATABASE_URL: database.env.DATABASE_URL,
      HUDDLE_BUCKET: ref(songs, "BUCKET"),
      HUDDLE_BUCKET_ENDPOINT: ref(songs, "ENDPOINT"),
      HUDDLE_BUCKET_REGION: ref(songs, "REGION"),
      HUDDLE_BUCKET_KEY_ID: ref(songs, "ACCESS_KEY_ID"),
      HUDDLE_BUCKET_SECRET: ref(songs, "SECRET_ACCESS_KEY"),
    },
  })
  return project("kjb-huddle", { resources: [database, songs, huddle] })
})
