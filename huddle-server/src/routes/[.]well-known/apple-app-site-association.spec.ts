import { afterEach, describe, expect, it, vi } from "vitest"
import { handleAppleAppSiteAssociation } from "./apple-app-site-association"

afterEach(() => {
  vi.unstubAllEnvs()
  vi.restoreAllMocks()
})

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

  it.each([undefined, ""])("is not there while the App ID is not set: %s", (id) => {
    const errors = vi.spyOn(console, "error").mockImplementation(() => {})
    vi.stubEnv("HUDDLE_APPLE_APP_ID", id)

    expect(handleAppleAppSiteAssociation().status).toBe(404)
    expect(errors).not.toHaveBeenCalled()
  })

  it.each(["app.lyrify.kjb", "abcde12345.app.lyrify.kjb", "ABCDE12345.", 'ABCDE12345.app"x'])(
    "is not there with an App ID not of Apple's shape, and the log says so once, without it: %s",
    (id) => {
      const errors = vi.spyOn(console, "error").mockImplementation(() => {})
      vi.stubEnv("HUDDLE_APPLE_APP_ID", id)

      expect(handleAppleAppSiteAssociation().status).toBe(404)
      expect(handleAppleAppSiteAssociation().status).toBe(404)
      expect(errors.mock.calls).toEqual([
        ["huddle: HUDDLE_APPLE_APP_ID is not <Team ID>.<bundle ID>; invite links do not open KJB on an iPhone"],
      ])
    },
  )
})
