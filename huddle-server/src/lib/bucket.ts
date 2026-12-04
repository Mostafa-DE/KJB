import { AwsClient, AwsV4Signer } from "aws4fetch"
import { ApiError } from "@/lib/api"
import { LIMITS } from "@/lib/limits"

/** A bucket call that did not answer as S3 does; `code` names the call and its status, never a key. */
class BucketError extends Error {
  constructor(readonly code: string) {
    super(code)
  }
}

// Signing keys by day, shared by every link signed that day.
const signingKeys = new Map<string, ArrayBuffer>()

/**
 * The song files' bucket from its Railway variables (.railway/railway.ts), read at each use; `503 files_unavailable`
 * while it has none. Railway's buckets take virtual-hosted URLs: `https://<bucket>.<endpoint host>/<key>`.
 */
function bucket() {
  const { HUDDLE_BUCKET, HUDDLE_BUCKET_ENDPOINT, HUDDLE_BUCKET_REGION, HUDDLE_BUCKET_KEY_ID, HUDDLE_BUCKET_SECRET } = process.env
  if (!HUDDLE_BUCKET || !HUDDLE_BUCKET_ENDPOINT || !HUDDLE_BUCKET_KEY_ID || !HUDDLE_BUCKET_SECRET) {
    throw new ApiError(503, "files_unavailable")
  }
  const endpoint = new URL(HUDDLE_BUCKET_ENDPOINT)
  return {
    base: `${endpoint.protocol}//${HUDDLE_BUCKET}.${endpoint.host}/`,
    credentials: {
      accessKeyId: HUDDLE_BUCKET_KEY_ID,
      secretAccessKey: HUDDLE_BUCKET_SECRET,
      service: "s3",
      region: HUDDLE_BUCKET_REGION || "auto",
      cache: signingKeys,
    },
  }
}

/**
 * A link a phone uses without the bucket's key for an hour: GET (reads by Range too), or PUT of exactly `bytes`, which
 * the signature covers, so the bucket refuses a body of any other length.
 */
export async function signedLink(method: "GET" | "PUT", key: string, bytes?: number) {
  const { base, credentials } = bucket()
  const url = new URL(key, base)
  url.searchParams.set("X-Amz-Expires", String(LIMITS.fileLinkMs / 1000))
  const signer = new AwsV4Signer({
    ...credentials,
    method,
    url: url.toString(),
    headers: bytes === undefined ? {} : { "content-length": String(bytes) },
    signQuery: true,
    allHeaders: true,
  })
  return (await signer.sign()).url.toString()
}

/** Each object under `prefix` with its size (ListObjectsV2; a file has 150 parts at most, so one page). */
export async function listObjects(prefix: string) {
  const { base, credentials } = bucket()
  const url = new URL(base)
  url.searchParams.set("list-type", "2")
  url.searchParams.set("prefix", prefix)
  const listed = await new AwsClient({ ...credentials, retries: 2 }).fetch(url, { signal: AbortSignal.timeout(LIMITS.bucketWaitMs) })
  if (!listed.ok) throw new BucketError(`list_${listed.status}`)
  // Anything but one whole page is no answer: read as empty, it would let the cleanup forget parts still there.
  const page = await listed.text()
  if (!page.includes("<ListBucketResult") || !page.includes("<IsTruncated>false</IsTruncated>")) throw new BucketError("list_unreadable")
  // Keys are the server's own `f/<id>/<0000>`, so they hold nothing XML would escape.
  return [...page.matchAll(/<Contents>([\s\S]*?)<\/Contents>/g)].map(([, entry]) => {
    const key = entry.match(/<Key>([^<]+)<\/Key>/)?.[1]
    if (!key) throw new BucketError("list_unreadable")
    return { key, size: Number(entry.match(/<Size>(\d+)<\/Size>/)?.[1]) }
  })
}

/** Deletes every object under `prefix`, all at once; one already gone is fine. */
export async function deleteObjects(prefix: string) {
  const { base, credentials } = bucket()
  const client = new AwsClient({ ...credentials, retries: 2 })
  await Promise.all(
    (await listObjects(prefix)).map(async ({ key }) => {
      const deleted = await client.fetch(new URL(key, base), { method: "DELETE", signal: AbortSignal.timeout(LIMITS.bucketWaitMs) })
      if (!deleted.ok && deleted.status !== 404) throw new BucketError(`delete_${deleted.status}`)
    }),
  )
}
