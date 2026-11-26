import { AwsV4Signer } from "aws4fetch"
import { vi } from "vitest"

const ENDPOINT = "https://bucket.test"
const BUCKET = "songs-k3q9x1"
const KEY_ID = "test-key-id"
const SECRET = "test-secret"
const REGION = "auto"

/**
 * An S3 bucket in memory, the way Railway's (virtual-hosted URLs) answers the calls the server and the phones make:
 * PUT, GET with Range, DELETE and ListObjectsV2, each refused (403) unless signed with the bucket's key, before its
 * link expires, with a signed `content-length` matching the body. `down` makes every call fail with 503, `garbledList`
 * answers a list with a 200 that is no list, and `beforeList` runs once, before the next list answers.
 */
export function useFakeBucket() {
  const bucket = {
    objects: new Map<string, Uint8Array<ArrayBuffer>>(),
    down: false,
    garbledList: false,
    beforeList: undefined as (() => Promise<unknown>) | undefined,
  }
  vi.stubEnv("HUDDLE_BUCKET", BUCKET)
  vi.stubEnv("HUDDLE_BUCKET_ENDPOINT", ENDPOINT)
  vi.stubEnv("HUDDLE_BUCKET_REGION", REGION)
  vi.stubEnv("HUDDLE_BUCKET_KEY_ID", KEY_ID)
  vi.stubEnv("HUDDLE_BUCKET_SECRET", SECRET)
  vi.stubGlobal("fetch", async (input: Request | string | URL, init?: RequestInit) => {
    const request = new Request(input, init)
    const url = new URL(request.url)
    if (url.host !== `${BUCKET}.bucket.test`) throw new Error(`the fake bucket got a call for ${url.host}`)
    if (bucket.down) return new Response("<Error><Code>ServiceUnavailable</Code></Error>", { status: 503 })

    const body = new Uint8Array(await request.arrayBuffer())
    if (!(await signedByBucketKey(request, url, body.byteLength))) {
      return new Response("<Error><Code>SignatureDoesNotMatch</Code></Error>", { status: 403 })
    }
    const key = decodeURIComponent(url.pathname.slice(1))

    if (request.method === "GET" && key === "" && url.searchParams.get("list-type") === "2") {
      const beforeList = bucket.beforeList
      bucket.beforeList = undefined
      await beforeList?.()
      if (bucket.garbledList) return new Response("<html>a proxy's page</html>")
      const prefix = url.searchParams.get("prefix") ?? ""
      const contents = [...bucket.objects]
        .filter(([name]) => name.startsWith(prefix))
        .sort(([a], [b]) => a.localeCompare(b))
        .map(([name, data]) => `<Contents><Key>${name}</Key><Size>${data.byteLength}</Size></Contents>`)
      return new Response(`<ListBucketResult><IsTruncated>false</IsTruncated>${contents.join("")}</ListBucketResult>`)
    }
    if (request.method === "PUT") {
      bucket.objects.set(key, body)
      return new Response(null, { status: 200 })
    }
    if (request.method === "DELETE") {
      bucket.objects.delete(key)
      return new Response(null, { status: 204 })
    }
    if (request.method === "GET") {
      const data = bucket.objects.get(key)
      if (!data) return new Response("<Error><Code>NoSuchKey</Code></Error>", { status: 404 })
      const range = request.headers.get("range")?.match(/^bytes=(\d+)-(\d*)$/)
      if (!range) return new Response(data)
      const start = Number(range[1])
      const end = Math.min(range[2] ? Number(range[2]) : data.byteLength - 1, data.byteLength - 1)
      if (start > end) return new Response(null, { status: 416 })
      return new Response(data.slice(start, end + 1), {
        status: 206,
        headers: { "Content-Range": `bytes ${start}-${end}/${data.byteLength}` },
      })
    }
    return new Response(null, { status: 405 })
  })
  return bucket
}

/** Signs the request again with the bucket's key, as S3 does, and compares: a link (query) or a header signature. */
async function signedByBucketKey(request: Request, url: URL, bodyBytes: number) {
  const authorization = request.headers.get("authorization")
  const signQuery = authorization === null
  const fields = signQuery
    ? {
        credential: url.searchParams.get("X-Amz-Credential"),
        signedHeaders: url.searchParams.get("X-Amz-SignedHeaders"),
        signature: url.searchParams.get("X-Amz-Signature"),
        datetime: url.searchParams.get("X-Amz-Date"),
      }
    : {
        credential: authorization.match(/Credential=([^,]+)/)?.[1] ?? null,
        signedHeaders: authorization.match(/SignedHeaders=([^,]+)/)?.[1] ?? null,
        signature: authorization.match(/Signature=([0-9a-f]+)/)?.[1] ?? null,
        datetime: request.headers.get("x-amz-date"),
      }
  if (!fields.credential?.startsWith(`${KEY_ID}/`) || !fields.signedHeaders || !fields.signature || !fields.datetime) {
    return false
  }
  if (signQuery) {
    const signedAt = Date.parse(fields.datetime.replace(/^(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})Z$/, "$1-$2-$3T$4:$5:$6Z"))
    if (Date.now() > signedAt + Number(url.searchParams.get("X-Amz-Expires")) * 1000) return false
  }

  // The headers it signed, with the length of the body that came: a body longer or shorter than signed fails.
  const headers = new Headers()
  for (const name of fields.signedHeaders.split(";")) {
    if (name === "host") continue
    headers.set(name, name === "content-length" ? String(bodyBytes) : (request.headers.get(name) ?? ""))
  }
  const unsigned = new URL(url)
  unsigned.searchParams.delete("X-Amz-Signature")
  const signer = new AwsV4Signer({
    method: request.method,
    url: unsigned.toString(),
    headers,
    accessKeyId: KEY_ID,
    secretAccessKey: SECRET,
    service: "s3",
    region: REGION,
    datetime: fields.datetime,
    signQuery,
    allHeaders: true,
  })
  return (await signer.signature()) === fields.signature
}
