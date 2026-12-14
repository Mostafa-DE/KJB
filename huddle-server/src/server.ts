import handler, { createServerEntry } from "@tanstack/react-start/server-entry"
import type { Server } from "srvx"
import { deleteExpiredRows } from "@/data-access/store"
import { deleteIdleSync, syncStoreIsFull } from "@/data-access/sync"
import { db } from "@/db"
import { clientIp, describeError, enforceRate, errorResponse, json } from "@/lib/api"
import { LIMITS } from "@/lib/limits"
import { attachSockets, closeSockets } from "@/lib/sockets"

// The pages run TanStack's own inline hydration scripts, hence 'unsafe-inline'; nothing else may load or frame them.
const SECURITY_HEADERS = {
  "Content-Security-Policy":
    "default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; " +
    "connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
  "Referrer-Policy": "no-referrer",
  "Strict-Transport-Security": "max-age=31536000",
  "X-Content-Type-Options": "nosniff",
  "X-Frame-Options": "DENY",
}

// Railway's health check, and the App Links verifiers (Google's, and every phone at install), are never limited.
const UNLIMITED_PATHS = new Set(["/health", "/.well-known/assetlinks.json"])

async function cleanUp() {
  try {
    const deleted = await deleteExpiredRows(new Date())
    console.info(`huddle: cleanup removed ${deleted.messages} messages, ${deleted.invites} invites and ${deleted.files} song files`)
  } catch (error) {
    console.error("huddle: cleanup failed:", describeError(error))
  }
  try {
    const deleted = await deleteIdleSync(new Date())
    console.info(
      `huddle: cleanup removed ${deleted.devices} sync devices, ${deleted.accounts} sync accounts, ${deleted.resets} sync reset` +
        ` rows, ${deleted.resetEvents} sync reset events and ${deleted.passes} sync passes`,
    )
  } catch (error) {
    console.error("huddle: sync cleanup failed:", describeError(error))
  }
}

// Expired rows are never served; this frees their space, and deletes ended song files from the bucket: once at start,
// then every 10 minutes.
void cleanUp()
setInterval(cleanUp, LIMITS.cleanupEveryMs).unref()
// The sync guard logs an error line at each measure while full, so it is measured every 5 minutes, pushes or not.
setInterval(() => void syncStoreIsFull(true).catch((error) => console.error("huddle: sync guard check failed:", describeError(error))), LIMITS.storeCheckMs).unref()

export default {
  ...createServerEntry({
    async fetch(request, opts) {
      const { pathname } = new URL(request.url)
      const api = pathname.startsWith("/api/")
      let response: Response
      try {
        // Every other request counts once against its address: API calls in one window, pages in another (srvx serves
        // /assets before this).
        if (!UNLIMITED_PATHS.has(pathname)) {
          enforceRate(`${api ? "ip" : "page"}:${clientIp(request)}`, api ? LIMITS.rate.ip : LIMITS.rate.pages)
        }
        // Every API call is a POST (API.md): any other method, a browser's GET or a CORS preflight, gets a JSON refusal.
        response =
          api && request.method !== "POST"
            ? json(405, { error: "method_not_allowed" }, { Allow: "POST" })
            : await handler.fetch(request, opts)
      } catch (error) {
        response = errorResponse(error)
      }
      const headers = new Headers(response.headers)
      for (const [name, value] of Object.entries(SECURITY_HEADERS)) headers.set(name, value)
      return new Response(response.body, { status: response.status, statusText: response.statusText, headers })
    },
  }),
  // srvx runs its plugins before it makes its node:http server, so the sockets attach a moment later. srvx closes the
  // server on SIGTERM (a deploy) and SIGINT; the sockets close then too, or they would hold it open. Once it has closed,
  // the database pool goes too: its idle connections would keep the process up 10 s more.
  plugins: [
    (server: Server) =>
      queueMicrotask(() => {
        if (server.node?.server) {
          attachSockets(server.node.server)
          server.node.server.once("close", () => void db.$client.end())
        }
        for (const signal of ["SIGINT", "SIGTERM"]) process.once(signal, closeSockets)
      }),
  ],
}
