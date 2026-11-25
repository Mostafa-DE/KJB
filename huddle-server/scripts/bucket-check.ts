// Checks the song files' bucket does what the server counts on, which Railway does not document: a presigned PUT whose
// signed content-length refuses any other length, and a presigned GET read by Range. Also ListObjectsV2 and DELETE.
// Run it once the bucket exists, with the service's variables and without printing them:
//   railway run --service huddle pnpm tsx scripts/bucket-check.ts
// It writes one object under check/, deletes it, and prints a line per check, never a link, key or secret. Exit 1 on a
// failed check. When the PUT is refused it also tries the fallback, a presigned POST with content-length-range.
import { createHmac, randomBytes } from "node:crypto"
import { describeError } from "@/lib/api"
import { deleteObjects, listObjects, signedLink } from "@/lib/bucket"

const prefix = `check/${randomBytes(8).toString("hex")}/`
const key = `${prefix}0000`
// One full part as a phone seals it: 16 records of 65,552 bytes.
const part = randomBytes(16 * 65_552)
let failed = false

function report(name: string, ok: boolean, detail = "") {
  console.info(`${ok ? "ok  " : "FAIL"} ${name}${detail ? ` (${detail})` : ""}`)
  if (!ok) failed = true
  return ok
}

/** The fallback upload: a SigV4 POST policy that takes exactly `bytes`, posted as a form. */
async function postPolicyUpload(body: Buffer) {
  const { HUDDLE_BUCKET, HUDDLE_BUCKET_ENDPOINT, HUDDLE_BUCKET_REGION, HUDDLE_BUCKET_KEY_ID, HUDDLE_BUCKET_SECRET } = process.env
  const region = HUDDLE_BUCKET_REGION || "auto"
  const datetime = new Date().toISOString().replace(/[:-]|\.\d{3}/g, "")
  const credential = `${HUDDLE_BUCKET_KEY_ID}/${datetime.slice(0, 8)}/${region}/s3/aws4_request`
  const policy = Buffer.from(
    JSON.stringify({
      expiration: new Date(Date.now() + 3_600_000).toISOString(),
      conditions: [
        { bucket: HUDDLE_BUCKET },
        ["eq", "$key", key],
        ["content-length-range", body.byteLength, body.byteLength],
        { "x-amz-algorithm": "AWS4-HMAC-SHA256" },
        { "x-amz-credential": credential },
        { "x-amz-date": datetime },
      ],
    }),
  ).toString("base64")
  const hmac = (key: string | Buffer, data: string) => createHmac("sha256", key).update(data).digest()
  const signingKey = hmac(hmac(hmac(hmac(`AWS4${HUDDLE_BUCKET_SECRET}`, datetime.slice(0, 8)), region), "s3"), "aws4_request")
  const form = new FormData()
  form.set("key", key)
  form.set("x-amz-algorithm", "AWS4-HMAC-SHA256")
  form.set("x-amz-credential", credential)
  form.set("x-amz-date", datetime)
  form.set("policy", policy)
  form.set("x-amz-signature", createHmac("sha256", signingKey).update(policy).digest("hex"))
  form.set("file", new Blob([new Uint8Array(body)]))
  const endpoint = new URL(HUDDLE_BUCKET_ENDPOINT ?? "")
  return fetch(`${endpoint.protocol}//${HUDDLE_BUCKET}.${endpoint.host}/`, { method: "POST", body: form })
}

try {
  const upload = await signedLink("PUT", key, part.byteLength)
  const put = await fetch(upload, { method: "PUT", body: part })
  if (!report("presigned PUT with a signed content-length", put.ok, `status ${put.status}`)) {
    const tooBig = await postPolicyUpload(Buffer.concat([part, Buffer.alloc(1)]))
    report("fallback: POST policy refuses one byte more", tooBig.status >= 400, `status ${tooBig.status}`)
    const posted = await postPolicyUpload(part)
    report("fallback: POST policy with content-length-range", posted.ok, `status ${posted.status}`)
  } else {
    const longer = await fetch(upload, { method: "PUT", body: Buffer.concat([part, Buffer.alloc(1)]) })
    report("the same link refuses one byte more", longer.status === 403, `status ${longer.status}`)
  }

  const download = await signedLink("GET", key)
  const whole = await fetch(download)
  report("presigned GET", whole.ok && Buffer.from(await whole.arrayBuffer()).equals(part), `status ${whole.status}`)
  const record = await fetch(download, { headers: { Range: "bytes=65552-131103" } })
  const recordBytes = Buffer.from(await record.arrayBuffer())
  report(
    "presigned GET by Range, one record from inside the part",
    record.status === 206 && recordBytes.equals(part.subarray(65_552, 131_104)),
    `status ${record.status}, ${record.headers.get("content-range") ?? "no Content-Range"}`,
  )

  const listed = await listObjects(prefix)
  report("ListObjectsV2 lists it with its size", listed.length === 1 && listed[0].size === part.byteLength, `${listed.length} listed`)
} catch (error) {
  report("bucket calls", false, describeError(error))
} finally {
  try {
    await deleteObjects(prefix)
    const gone = await fetch(await signedLink("GET", key))
    report("DELETE", gone.status === 404 && (await listObjects(prefix)).length === 0, `GET after it: status ${gone.status}`)
  } catch (error) {
    report("DELETE", false, describeError(error))
  }
}
process.exitCode = failed ? 1 : 0
