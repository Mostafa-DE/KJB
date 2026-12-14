# Huddle server

The relay behind KJB's Huddle: friends' phones leave each other sealed songs, plays and names here and pick them up
later. It also keeps sync between one person's own devices (API.md, "Sync"): sealed library items under an account
found by a hash of the person's recovery code. Everything it stores is encrypted on the phones; it keeps only hashes of
the ids and codes, and the ciphertext. Huddle itself has no accounts. [API.md](API.md) is the contract the app is built
against.

TanStack Start server routes on Node, Drizzle with Postgres, Zod, and srvx as the server. The pages are the invite
landing page (`/i`), a home page, `/health` and `/.well-known/assetlinks.json`.

## Work on it

Needs Node 26 and pnpm 10 (the versions are pinned in `package.json`).

```bash
pnpm install
pnpm test          # unit and route tests, on an in-memory Postgres (PGlite); no Docker
pnpm typecheck
pnpm build && pnpm test:e2e   # starts the built server under srvx, as Railway does, and calls it over HTTP
pnpm db:generate   # after a change to src/db/schema.ts: writes the next migration into src/db/migrations
```

The sync race specs (`src/routes/api/v1/sync/race.spec.ts`) need a real Postgres: PGlite runs one transaction at a time,
so it cannot show a lock missing, and they are skipped by `pnpm test`. Run them against a throwaway container, never a
database that holds anything:

```bash
docker run -d --rm --name huddle-race -e POSTGRES_PASSWORD=race -p 127.0.0.1:55432:5432 postgres:17
HUDDLE_RACE_DATABASE_URL=postgresql://postgres:race@127.0.0.1:55432/postgres pnpm test:race   # migrates it first
docker stop huddle-race
```

`pnpm dev` needs `DATABASE_URL` pointing at a Postgres you run yourself.

Settings (Railway variables): `DATABASE_URL` (set by the IaC file) and, optionally, `HUDDLE_MAX_STORE_MB`, the storage
guard (1024 by default), `HUDDLE_MAX_SYNC_MB`, the sync guard (512 by default, sized in `src/lib/limits.ts` so the 5 GB
volume stays under 70 %), and `FCM_SERVICE_ACCOUNT`, the Firebase service account's key file, base64'd (`base64 -w0
key.json`), for wake-ups (API.md, "Wake-ups"); without it every wake-up answers `skipped`. Set it in the Railway
dashboard, never in a file. `PORT` comes from Railway. `FCM_BASE_URL` is for the tests only. Song files need the
bucket's five, which the IaC file maps from the `songs` bucket's own variables: `HUDDLE_BUCKET` (its S3 name),
`HUDDLE_BUCKET_ENDPOINT`, `HUDDLE_BUCKET_REGION`, `HUDDLE_BUCKET_KEY_ID` and `HUDDLE_BUCKET_SECRET`; without them
`files/create`, `files/done` and `files/download` answer `503 files_unavailable` (no file can be made, so the others
find nothing to act on). `HUDDLE_MAX_BUCKET_MB`, optional, is the bucket guard (20,480 by default).
`HUDDLE_SYNC_BOOTSTRAP` is the owner setup code: while it is set and no owner account exists, a phone that sends it
creates the owner sync account (API.md, `sync/open`). The owner sets it in the dashboard to make or re-make that
account, and may unset it afterwards; without it no owner account can be made.

The owner manages sync accounts with `pnpm sync:accounts` (there is no admin route). It runs from a dev checkout of
`huddle-server/` on the owner's computer, after `pnpm install` (it needs `tsx`, a devDependency), with `DATABASE_URL`
pointing at the production database. `railway run --service huddle` alone does not reach it: the service's
`DATABASE_URL` names the database on Railway's private network, which only Railway's own services can reach. Two ways
in (docs.railway.com, CLI `connect` and `variable`); **owner: try `list` once after the first deploy**, and fix this
section if a form needs a change:

```sh
# 1. Through a tunnel: the first terminal opens it and prints the database URL; keep it open.
railway connect postgres --tunnel-only
DATABASE_URL='<the URL it printed>' pnpm sync:accounts list     # second terminal, in huddle-server/

# 2. In one line, while the postgres service has its public TCP proxy (DATABASE_PUBLIC_URL):
DATABASE_URL="$(railway variable list --service postgres --kv | sed -n 's/^DATABASE_PUBLIC_URL=//p')" pnpm sync:accounts list
```

The commands, with `DATABASE_URL` set either way:

```sh
pnpm sync:accounts list             # accounts: owner, lineage, last pull, bytes, devices, whose pass made it
pnpm sync:accounts delete <id>      # deletes one with its devices and items
pnpm sync:accounts pass             # prints a pass for a friend (counts toward the 10 in 30 days)
pnpm sync:accounts set-owner <id>   # moves the owner flag; an unknown id leaves it where it is
```

After the bucket is first made, check it does what the server counts on (presigned PUT with a signed length, GET by
Range, list, delete), with the service's variables and without printing them:

```bash
railway run --service huddle pnpm tsx scripts/bucket-check.ts   # every line "ok", exit 0
```

## Deploy on Railway

Live at `https://kjb-huddle.up.railway.app`: Railway project `kjb-huddle`, environment `production`, services
`huddle` (this server) and `postgres`. [.railway/railway.ts](.railway/railway.ts) describes both (Railway
Infrastructure as Code, in beta): Railpack builds with `pnpm build`, `pnpm db:migrate` runs before each deploy,
`pnpm start` runs the server, `/health` is the health check, and `DATABASE_URL` refers to the database. One replica:
the rate limits are counted in the server's memory. The service has no repository; `railway up` uploads this folder.

Every command below runs from `huddle-server/` with Railway CLI 5.42.1 or newer. Link the folder first, once per
checkout, and check the link before anything else:

```bash
railway link --project kjb-huddle --environment production --service huddle
railway status   # must say Project: kjb-huddle
```

Deploy the code in this folder (build logs stream, then it returns; the deploy log shows the migration, then srvx
listening):

```bash
pnpm install && pnpm test && pnpm build   # locally first
railway up --service huddle --ci
```

Change the settings: edit `.railway/railway.ts`, then `railway config plan` (it must list only what you changed) and
`railway config apply`. A plan with nothing changed says "already up to date".

Redeploy the running build without uploading: `railway redeploy --service huddle`. Restart it without rebuilding:
`railway restart --service huddle`. Logs: `railway logs --service huddle --deployment --lines 100`, and
`--http` for Railway's request log.

On SIGTERM (a deploy, redeploy or restart) the sockets close (one whose phone does not answer is dropped after 1 s),
srvx stops taking requests and waits up to 5 s for the ones running, and then the database pool closes. The server
now exits about 1 s after SIGTERM, or about 2 s with such a socket open, instead of about 10 s.

Roll back: in the Railway dashboard, open the `huddle` service, Deployments, and choose Rollback on the earlier
deployment. From the command line, check out the earlier commit and `railway up --service huddle --ci` again.
`railway deployment list --service huddle` lists the deployments. A rollback never undoes a migration.

Check it after a deploy:

```bash
curl https://kjb-huddle.up.railway.app/health
# {"ok":true}
curl -i https://kjb-huddle.up.railway.app/.well-known/assetlinks.json
# 200, content-type application/json, package app.lyrify with the release key's fingerprint, no redirect
curl "https://digitalassetlinks.googleapis.com/v1/statements:list?source.web.site=https://kjb-huddle.up.railway.app&relation=delegate_permission/common.handle_all_urls"
# lists app.lyrify
railway logs --service huddle --deployment --lines 200 | grep "no X-Real-IP"
# nothing: every call came with its address (if the line shows, all such calls share one rate key)
railway logs --service huddle --deployment --lines 200 | grep "sync guard full"
# nothing: sync pushes are taken (the line shows every 5 minutes while the guard is full and pushes get 507)
```

Later, for `huddle.kjb.mostafade.com`: add `domains: ["huddle.kjb.mostafade.com"]` to the `huddle` service in
`.railway/railway.ts`, run `railway config plan` and `railway config apply`, then `railway domain status
huddle.kjb.mostafade.com` shows the DNS records to add where `mostafade.com` is managed. Once the certificate is
issued (within an hour of the DNS change), run the checks above on the new host too. To deploy from GitHub instead of
`railway up`, add `source: github("Mostafa-DE/KJB", { branch: "main", rootDirectory: "huddle-server" })` to the
service once `huddle-server/` is on `main`, then plan and apply.
