import { createFileRoute } from "@tanstack/react-router"

// Apple's `<Team ID>.<bundle ID>`: set in Railway once KJB has one, so the file is not there before.
const APP_ID = /^[A-Z0-9]{10}\.[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)*$/

/** The setting already logged as no App ID: once is enough, as anyone may ask for the file as often as they like. */
let logged: string | undefined

/** Lets KJB on the iPhone open invite links, as assetlinks.json does on Android; the same answer on every host too. */
export function handleAppleAppSiteAssociation() {
  const appId = process.env.HUDDLE_APPLE_APP_ID?.trim()
  if (!appId) return new Response(null, { status: 404 })
  if (!APP_ID.test(appId)) {
    if (logged !== appId) console.error("huddle: HUDDLE_APPLE_APP_ID is not <Team ID>.<bundle ID>; invite links do not open KJB on an iPhone")
    logged = appId
    return new Response(null, { status: 404 })
  }
  return Response.json(
    { applinks: { details: [{ appIDs: [appId], components: [{ "/": "/i" }] }] } },
    { headers: { "Cache-Control": "public, max-age=3600" } },
  )
}

export const Route = createFileRoute("/.well-known/apple-app-site-association")({
  server: {
    handlers: {
      GET: () => handleAppleAppSiteAssociation(),
    },
  },
})
