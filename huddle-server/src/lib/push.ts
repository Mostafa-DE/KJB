import { sign } from "node:crypto"
import { z } from "zod"
import { isWatched } from "@/data-access/messages"
import { storageKey } from "@/db"
import { ApiError, describeError, enforceRates } from "@/lib/api"
import { LIMITS } from "@/lib/limits"

/** A phone's wake-up address: its Firebase token, as a friend's sealed profile carries it (KJB 4.2 spec 4). */
export const pushTokenSchema = z.string().regex(/^[A-Za-z0-9_:-]{100,4096}$/)

/** The fields of a Google service account's key file a wake-up uses. */
const serviceAccountSchema = z.object({
  project_id: z.string().regex(/^[a-z0-9-]+$/),
  client_email: z.string().min(1),
  private_key: z.string().min(1),
  token_uri: z.url(),
})

const accessTokenSchema = z.object({ access_token: z.string().min(1), expires_in: z.number().positive() })

/** Where an FCM error names its cause, as `UNREGISTERED` for an app that is gone from the phone. */
const fcmErrorSchema = z.object({ error: z.object({ details: z.array(z.object({ errorCode: z.string().optional() })) }) })

/** The access token, for the service account it was made for, and when Google stops taking it. */
let access: { config: string; token: string; expiresAt: number } | undefined
let accessFetch: Promise<string | undefined> | undefined

/**
 * Google's access token for FCM: kept until 5 minutes before it expires, else fetched once for every wake-up waiting
 * on it, with a JWT this server signs (RS256, an hour long) for the service account. When that fails, the token before
 * serves until its own expiry; undefined without one.
 */
async function accessToken(config: string, account: z.output<typeof serviceAccountSchema>) {
  const held = access?.config === config ? access : undefined
  if (held && Date.now() < held.expiresAt - LIMITS.pushTokenMarginMs) return held.token
  accessFetch ??= (async () => {
    try {
      const issuedAt = Math.floor(Date.now() / 1000)
      const unsigned = [
        { alg: "RS256", typ: "JWT" },
        {
          iss: account.client_email,
          scope: "https://www.googleapis.com/auth/firebase.messaging",
          aud: account.token_uri,
          iat: issuedAt,
          exp: issuedAt + 3600,
        },
      ]
        .map((part) => Buffer.from(JSON.stringify(part)).toString("base64url"))
        .join(".")
      const signature = sign("sha256", Buffer.from(unsigned), account.private_key).toString("base64url")
      const response = await fetch(account.token_uri, {
        method: "POST",
        headers: { "Content-Type": "application/x-www-form-urlencoded" },
        body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion: `${unsigned}.${signature}` }),
        signal: AbortSignal.timeout(LIMITS.pushWaitMs),
      })
      if (!response.ok) {
        // Read nothing, but free the connection now rather than at garbage collection.
        await response.body?.cancel()
        console.error("huddle: wake-up access token refused:", response.status)
        return undefined
      }
      const granted = accessTokenSchema.parse(await response.json())
      access = { config, token: granted.access_token, expiresAt: Date.now() + granted.expires_in * 1000 }
      return access.token
    } catch (error) {
      console.error("huddle: wake-up access token failed:", describeError(error))
      return undefined
    }
  })().finally(() => {
    accessFetch = undefined
  })
  return (await accessFetch) ?? (held && Date.now() < held.expiresAt ? held.token : undefined)
}

/**
 * Wakes the phone behind `token` for a `kind` message just sent into `mailbox`, with an empty high-priority FCM
 * message: an Android phone syncs and shows what came itself, an iPhone shows one alert that never says what. Firebase
 * gives each phone its own system's part, so the server need not know which it is. `skipped`: the mailbox's phone is
 * reading it now (a socket or a held read), or FCM_SERVICE_ACCOUNT is not set; `gone`: Firebase says the token is no
 * phone's any more; `failed`: past the wake-up limits, or Google failed. The message is sent whatever this answers.
 */
export async function wakePhone(token: string, kind: keyof typeof LIMITS.pushTtlMs, mailbox: string, ip: string) {
  const config = process.env.FCM_SERVICE_ACCOUNT?.trim()
  if (!config || isWatched(mailbox)) return "skipped"
  let account: z.output<typeof serviceAccountSchema>
  try {
    // Railway's variable holds the key file base64'd (owner steps, spec 4); its JSON as it is works too.
    account = serviceAccountSchema.parse(JSON.parse(config.startsWith("{") ? config : Buffer.from(config, "base64").toString()))
  } catch {
    console.error("huddle: FCM_SERVICE_ACCOUNT is not a service account's key file; wake-ups are skipped")
    return "skipped"
  }
  try {
    // Both or neither, so wake-ups an address may not send never spend the phone's.
    enforceRates([
      { key: `pushes:${storageKey(token)}`, rule: LIMITS.rate.tokenPushes, cost: 1 },
      { key: `pushes-ip:${ip}`, rule: LIMITS.rate.ipPushes, cost: 1 },
    ])
  } catch (error) {
    if (error instanceof ApiError) return "failed"
    throw error
  }

  try {
    const bearer = await accessToken(config, account)
    if (!bearer) return "failed"
    const response = await fetch(
      `${process.env.FCM_BASE_URL || "https://fcm.googleapis.com"}/v1/projects/${account.project_id}/messages:send`,
      {
        method: "POST",
        headers: { Authorization: `Bearer ${bearer}`, "Content-Type": "application/json" },
        // Data only on Android, so the phone shows its own notification; one collapse key, so a phone that was off gets one.
        body: JSON.stringify({
          message: {
            token,
            data: { w: "1" },
            android: { priority: "HIGH", ttl: `${LIMITS.pushTtlMs[kind] / 1000}s`, collapseKey: "kjb" },
            // An iPhone shows this itself, as iOS does not run KJB for a wake-up: the same words whatever came.
            apns: {
              headers: {
                "apns-priority": "10",
                "apns-expiration": String(Math.floor((Date.now() + LIMITS.pushTtlMs[kind]) / 1000)),
                "apns-collapse-id": "kjb",
              },
              payload: {
                aps: {
                  alert: { title: "KJB", body: "Your friends sent something. Open KJB to see it." },
                  sound: "default",
                  "mutable-content": 1,
                },
              },
            },
          },
        }),
        signal: AbortSignal.timeout(LIMITS.pushWaitMs),
      },
    )
    const answer = await response.json().catch(() => undefined)
    if (response.ok) return "sent"
    const causes = (fcmErrorSchema.safeParse(answer).data?.error.details ?? []).flatMap((detail) => detail.errorCode ?? [])
    if (response.status === 404 && causes.includes("UNREGISTERED")) return "gone"
    // Google no longer takes this access token: the next wake-up fetches a new one (unless one came meanwhile). With
    // THIRD_PARTY_AUTH_ERROR it is Apple's key in Firebase that is missing or refused, and the token is still good.
    if (response.status === 401 && !causes.includes("THIRD_PARTY_AUTH_ERROR") && access?.token === bearer) access = undefined
    console.error("huddle: wake-up failed: FCM", response.status, ...causes)
    return "failed"
  } catch (error) {
    console.error("huddle: wake-up failed:", describeError(error))
    return "failed"
  }
}
