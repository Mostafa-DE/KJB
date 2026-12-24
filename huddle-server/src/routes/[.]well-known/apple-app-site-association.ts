import { createFileRoute } from "@tanstack/react-router"

export function handleAppleAppSiteAssociation() {
  return new Response(null, { status: 404 })
}

export const Route = createFileRoute("/.well-known/apple-app-site-association")({
  server: {
    handlers: {
      GET: () => handleAppleAppSiteAssociation(),
    },
  },
})
