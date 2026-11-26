import { generateKeyPairSync, randomBytes } from "node:crypto"
import { once } from "node:events"
import { createServer } from "node:http"
import type { AddressInfo } from "node:net"

type Answer = { status: number; body: unknown }

/** A made-up wake-up address, shaped like a Firebase token. */
export function pushToken() {
  return randomBytes(120).toString("base64url")
}

/**
 * Google's token endpoint and FCM on a local port, set up as the server's FCM_SERVICE_ACCOUNT and FCM_BASE_URL: a
 * throwaway service account whose key lives only in this process, each request kept, and answers a test can change.
 */
export async function fakeFcm() {
  const { privateKey, publicKey } = generateKeyPairSync("rsa", { modulusLength: 2048 })
  const tokenRequests: Array<{ contentType?: string; form: URLSearchParams }> = []
  const sends: Array<{ path?: string; authorization?: string; body: unknown }> = []
  // Typed for any answer, so a test can put a failure in place of these.
  const answer: Record<"token" | "send", (count: number) => Answer> = {
    token: (count) => ({ status: 200, body: { access_token: `access-${count}`, expires_in: 3599, token_type: "Bearer" } }),
    send: () => ({ status: 200, body: { name: "projects/kjb-test/messages/0:1" } }),
  }

  const server = createServer(async (request, response) => {
    const chunks: Buffer[] = []
    for await (const chunk of request) chunks.push(chunk)
    const text = Buffer.concat(chunks).toString()
    let answered: Answer
    if (request.url === "/token") {
      tokenRequests.push({ contentType: request.headers["content-type"], form: new URLSearchParams(text) })
      answered = answer.token(tokenRequests.length)
    } else {
      sends.push({ path: request.url, authorization: request.headers.authorization, body: JSON.parse(text) })
      answered = answer.send(sends.length)
    }
    response.writeHead(answered.status, { "Content-Type": "application/json" }).end(JSON.stringify(answered.body))
  })
  server.listen(0, "127.0.0.1")
  await once(server, "listening")
  const base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`
  const account = {
    type: "service_account",
    project_id: "kjb-test",
    private_key_id: "0123456789abcdef",
    private_key: privateKey.export({ type: "pkcs8", format: "pem" }).toString(),
    client_email: "huddle@kjb-test.iam.gserviceaccount.com",
    client_id: "1234567890",
    token_uri: `${base}/token`,
  }
  process.env.FCM_SERVICE_ACCOUNT = Buffer.from(JSON.stringify(account)).toString("base64")
  process.env.FCM_BASE_URL = base

  return {
    account,
    publicKey,
    tokenRequests,
    sends,
    answer,
    async close() {
      delete process.env.FCM_SERVICE_ACCOUNT
      delete process.env.FCM_BASE_URL
      server.close()
      await once(server, "close")
    },
  }
}
