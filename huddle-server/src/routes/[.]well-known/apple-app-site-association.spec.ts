import { afterEach, describe, expect, it, vi } from "vitest"
import { handleAppleAppSiteAssociation } from "./apple-app-site-association"

afterEach(() => vi.unstubAllEnvs())

describe("GET /.well-known/apple-app-site-association", () => {
  it("lets KJB on the iPhone open invite links, and no other page", async () => {
    vi.stubEnv("HUDDLE_APPLE_APP_ID", "ABCDE12345.app.lyrify.kjb")
    const answer = handleAppleAppSiteAssociation()

    expect(answer.status).toBe(200)
    expect(answer.headers.get("Content-Type")).toBe("application/json")
    expect(await answer.json()).toEqual({
      applinks: { details: [{ appIDs: ["ABCDE12345.app.lyrify.kjb"], components: [{ "/": "/i" }] }] },
    })
  })

  it.each([undefined, "", "app.lyrify.kjb", "abcde12345.app.lyrify.kjb", "ABCDE12345.", 'ABCDE12345.app"x'])(
    "is not there without an App ID of Apple's shape: %s",
    (id) => {
      vi.stubEnv("HUDDLE_APPLE_APP_ID", id)

      expect(handleAppleAppSiteAssociation().status).toBe(404)
    },
  )
})
