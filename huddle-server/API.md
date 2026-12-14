# Huddle server HTTP API (v1)

The Huddle server is a relay for KJB phones. It stores and hands out encrypted messages and never sees what is
inside them. Huddle has no accounts, emails or phone numbers. The right to use a mailbox or an invite is knowing its
secret id (a capability). Sync between one person's own devices ("Sync") has accounts, found by a hash of a handle the
devices derive from the person's recovery code; still no emails or phone numbers.

Status: v1, agreed between lanes hs1 (server) and ha1 (app). The server code is the source of truth for the numbers
below; `src/lib/limits.ts` holds them all.

## Hosts

Both hosts serve the same server and the same database:

- the Railway address, `https://<service>.up.railway.app` (the name is chosen by the user when the service is created;
  suggested: `kjb-huddle.up.railway.app`);
- `https://huddle.kjb.mostafade.com` (added later; KJB lists both from the first Huddle version).

Plain `http` is not used. Every path below is the same on both hosts.

## Pages and files (GET)

| Path | What it is |
|---|---|
| `GET /health` | `200 {"ok":true}` when the server and its database answer; `503 {"ok":false}` otherwise. |
| `GET /.well-known/assetlinks.json` | Android App Links file for package `app.lyrify` (release key fingerprint), `200`, `Content-Type: application/json`, no redirect, on whatever host was asked. |
| `GET /i` | The invite landing page for a friend who does not have KJB yet (see "Invite links"). |
| `GET /` | A one-screen page saying what this server is, with the KJB download link. |

## Invite links

```
https://<host>/i#<code>
```

- `<code>` is made by the inviting phone and is opaque to the server. Its characters must be `A-Z a-z 0-9 - _ .`
  (no `#`, `/`, `?` or `%`). It sits after `#`, so browsers never send it to the server.
- KJB opens these links with an App Links intent filter: `VIEW`, `BROWSABLE`, scheme `https`, both hosts, path `/i`,
  `autoVerify="true"`.
- The landing page shows the code with a Copy button (for "Paste invite" in KJB), a download link to the latest KJB
  release (`https://github.com/Mostafa-DE/KJB/releases/latest`), and an "Open in KJB" button. That button is a Chrome
  intent link that hands KJB the same https URL, fragment included:
  `intent://<host>/i#<code>#Intent;scheme=https;package=app.lyrify;S.browser_fallback_url=<release page>;end`.
  Android's `Intent.parseUri` splits at the last `#`, so the data URI KJB receives is `https://<host>/i#<code>`
  (to confirm on a phone).

## Common rules for every `/api/v1` call

- Every call is `POST` with a JSON body and `Content-Type: application/json`, but `sync/push`, whose body is binary
  ("Sync"). Secret ids travel only in the body or a header, never in the URL, so they never appear in Railway's request
  logs.
- Request bodies over 98,304 bytes get `413` (`sync/push`: 1 MiB). A missing or other `Content-Type` gets `415`.
- **Id** = exactly 43 characters of `A-Z a-z 0-9 - _` (32 random bytes or an HKDF output, base64url without
  padding). The server stores only the SHA-256 of each id, never the id itself.
- **Data** = base64url without padding (`A-Z a-z 0-9 - _`), at least 1 byte decoded. The server never decodes the
  meaning; size limits are on the decoded bytes.
- **Message id** = a decimal string such as `"1734"`. Ids only grow within a mailbox. Treat them as opaque, except
  that `after` and `upTo` use them as cursors.
- **Times** are Unix epoch milliseconds (numbers).
- Responses are JSON with `Cache-Control: no-store`, but the binary answers of `sync/pull` and `sync/pull-items`
  ("Sync"), also `no-store`.

### Errors

Every error is `{"error": "<code>"}`. `bad_request` also names the first bad field, for example
`{"error":"bad_request","field":"messages.0.mailbox"}`.

| Status | `error` | When |
|---|---|---|
| 400 | `bad_request` | Body is not JSON, or a field is missing, too long, or of the wrong shape; or a `sync/push` body that does not parse. |
| 400 | `pass_and_setup` | `sync/open` with `create` and both a `pass` and a `bootstrap`: send one. |
| 401 | `wrong_code` | A sync call with a recovery code (`open`, `pass`, `reset`, `sign-out`, `delete`) whose handle has no account, or whose `auth` is not its code's (one answer for both). |
| 401 | `signed_out` | A sync call with a device token that is unknown, signed out or removed after 180 days. |
| 403 | `pass_or_setup_needed` | `sync/open` with `create` and neither `pass` nor `bootstrap`. |
| 403 | `setup_code_wrong` | `sync/open` with a `bootstrap` that is not the owner setup code, or while the server has none. |
| 403 | `pass_wrong` | `sync/open` with a `pass` that is unknown, used or past its 7 days. |
| 403 | `not_owner` | `sync/pass` from an account that is not the owner's. |
| 404 | `not_found` | Invite unknown or expired, `sync/sign-out` of a device that is not on the account, or an unknown `/api` path. (Never used for mailboxes: an unknown mailbox is just empty.) |
| 404 | `gone` | A song file unknown, ended or expired, or not this owner's or this token's. |
| 405 | `method_not_allowed` | Anything but `POST` on an `/api` path. The `Allow` header says `POST`. |
| 409 | `invite_exists` | `invites/create` with an invite or owner id already in use. |
| 409 | `already_accepted` | `invites/accept` on an invite someone already accepted with other data. |
| 409 | `used` | `invites/accept` with other data on an invite whose owner already read the accept. |
| 409 | `mailbox_full` | The friend's mailbox already holds 200 cards and profiles or 4 MiB of them. |
| 409 | `file_exists` | `files/create` with an owner id already in use. |
| 409 | `incomplete` | `files/done` before every part is in the bucket; the answer also has `missing` and `urls`. |
| 409 | `too_many_recipients` | `files/grant` on a file that already has 9 recipients. |
| 409 | `too_many_devices` | `sync/open` on an account that has 10 devices; the answer also has `devices`. |
| 409 | `pull_first` | `sync/push` from a device that has not pulled to the account's seq. |
| 409 | `key_changed` | `sync/push` with an item at another key version than the account's. |
| 409 | `owner_exists` | `sync/open` with `bootstrap` while the owner account exists. |
| 409 | `account_exists` | `sync/open` with `create`, or `sync/reset`, for a code whose handle already has an account. |
| 409 | `sync_full` | `sync/open` with `create` while the server holds 40 accounts. |
| 410 | `reset` | A sync call with a token or a handle that a reset retired in the last 30 days (401 after that). |
| 413 | `too_large` | Body over 98,304 bytes, `data` over the limit for its kind, a song file over 150 MiB, or a sync push over its limits. |
| 413 | `account_full` | `sync/push` that would take the account past 12 MiB. |
| 415 | `unsupported_media_type` | `Content-Type` is not `application/json` (`application/octet-stream` for `sync/push`). |
| 429 | `rate_limited` | A rate limit was hit. The `Retry-After` header gives the seconds to wait. |
| 500 | `server_error` | Unexpected failure. Retry later. |
| 503 | `storage_full` | The server's storage guard is full (or the song files' bucket guard, for `files/create`). Writes are refused until expired rows are cleaned. |
| 503 | `files_unavailable` | The server has no bucket for song files yet. |
| 507 | `storage_full` | `sync/push` while the sync guard is full. Pulls still work. |

Railway itself can answer `502` or `503` without a JSON body during a deploy or a restart: retry once after a few
seconds.

## Invites

An invite is a one-time slot. The inviting phone creates it with two ids:

- `invite`: the friend must be able to work it out from the link (for example SHA-256 of a domain string plus the
  token in the link). Knowing it allows exactly one accept.
- `owner`: random, only on the inviting phone, never in the link. Knowing it allows reading and deleting the invite.

So a stranger who sees the link can accept it (the inviter then sees who joined and can remove them), but can never
read or delete it.

### `POST /api/v1/invites/create`

```json
{ "invite": "<id>", "owner": "<id>" }
```

`invite` and `owner` must differ (`400` with `"field":"owner"` otherwise). `201 {"expiresAt": 1764424800000}`.
Unaccepted invites expire 7 days after creation. Errors: `400`, `409 invite_exists`, `429` (60 per hour per IP),
`503 storage_full`.

### `POST /api/v1/invites/accept`

The friend's phone, after opening the link.

```json
{ "invite": "<id>", "data": "<base64url, up to 4,096 bytes>" }
```

`data` is whatever KJB needs to hand the inviter, for example the friend's public key and a sealed hello with the
display name. `200 {"acceptedAt": 1763820000000}`. Only the first accept wins. The same `data` again answers `200`
with the first `acceptedAt`, so an accept whose answer was lost is safe to retry with the same body, also once the
owner read it. An accepted invite is kept for 7 more days from the accept: once the owner read it (`invites/delete`)
it is used, and only the SHA-256 of `data` stays, until then. Errors: `400`, `404 not_found` (unknown, expired, or
cancelled before anyone accepted), `409 already_accepted` (accepted with other data, not read by the owner yet), `409
used` (accepted with other data and read by the owner), `413 too_large`, `429` (60 per hour per IP; `data` counts in the
IP's data per hour and day and, 1,024 bytes at least, in its 9 MiB of cards a day, none of it when refused with `404`,
`409` or `503`, or when it is the same accept again), `503 storage_full`.

The same accept again (same invite, same `data`) gives its try back: it is never one of the 60 accepts an hour.

### `POST /api/v1/invites/status`

The inviting phone, while it waits.

```json
{ "owner": "<id>" }
```

`200`, one of:

```json
{ "state": "waiting", "expiresAt": 1764424800000 }
{ "state": "accepted", "data": "<base64url>", "acceptedAt": 1763820000000, "expiresAt": 1764424800000 }
```

Errors: `400`, `404 not_found` (unknown, expired, deleted, or used).

### `POST /api/v1/invites/delete`

```json
{ "owner": "<id>" }
```

`200 {"deleted": 1}` or `{"deleted": 0}` when there was nothing to delete (safe to retry). Delete as soon as the
accept has been read, and when the user cancels an invite. An invite nobody accepted is deleted; an accepted one is
used: its `data` goes, and a later accept with other data gets `409 used` instead of `404`, until its expiry.

### `POST /api/v1/invites/cancel`

The inviting phone takes an invite back and learns whether someone accepted it first.

```json
{ "owner": "<id>" }
```

`200`, one of:

```json
{ "state": "cancelled" }
{ "state": "accepted", "data": "<base64url>" }
{ "state": "used" }
{ "state": "gone" }
```

`cancelled`: nobody had accepted it, and it is deleted; an accept after this gets `404 not_found`. `accepted`: an accept
came first; its `data` is left as it is, for the owner to read and then delete as after `invites/status`. `used`: the
owner read the accept already (`invites/delete`). `gone`: there is no live invite for this owner (never made, expired,
or cancelled). The delete and an accept never both win: exactly one of `cancelled` and the accept's `200` happens. Safe
to retry. Errors: `400`. A server without this route answers `404 not_found`, as for any unknown path.

## Mailboxes and messages

A mailbox is a 43-character id that both friends derive from their shared key, one per direction (A to B, B to A).
Knowing a mailbox id is the right to write to it, read it, and delete from it. Mailboxes are not created or
registered: writing to an id makes it exist, and an id nobody wrote to is simply empty. A wrong id never errors and
never returns anything.

Message kinds and how long the server keeps them:

| `kind` | What it carries | Max `data` | Kept |
|---|---|---|---|
| `card` | A song, album or playlist, with an optional note | 65,536 bytes | Until acknowledged or deleted; 30 days at most |
| `profile` | The sender's display name, and from KJB 4.3 their photo if they added one (a small JPEG, 128 px at most) | 4,096 bytes | Until acknowledged; 30 days at most. A new profile replaces an unread older one in the same mailbox |
| `play` | One live listening event | 2,048 bytes | Until an `ack` covers it; for a phone that acks no plays (no `acks: ["plays"]`), also until a read's `after` covers it or, on a socket, its pong to a ping after the push. 24 hours at most. A mailbox keeps its newest 500 plays; older ones are dropped |
| `now` | What the sender's player does now (playing, paused or stopped, where in the song), and from KJB 4.3 when this stretch of playing began or when playing last stopped, and the id of the Camp the sender is in while friends can join it or ask to, sent at each change and every minute while it plays; once a song with a cover has played 5 s, a now of its own also carries a small picture of it | 12,288 bytes | Until a new now replaces it in the same mailbox; 10 minutes at most. Every `inbox` call gets it, and neither a read nor `ack` deletes it |
| `camp` | A Camp host's state (what plays and where), sent at each change and every 15 s while it plays | 8,192 bytes | Like a now: until a new Camp state replaces it in the same mailbox; 10 minutes at most. Every read gets it, and neither a read nor `ack` deletes it |
| `signal` | A Camp signal (invite, join, leave, ask to skip, a song asked for again...) | 4,096 bytes | Until acknowledged; 12 hours at most |

A mailbox holds at most 200 cards and profiles together, and at most 4 MiB of their data. A send above either limit
gets `409 mailbox_full` (show "Your friend's inbox is full. They need to open KJB."). Plays, nows, Camp states and
signals never fill a mailbox.

Advice for KJB (not checked by the server): pad each kind to a few fixed sizes before sealing so sizes reveal
little, put a random message id and the send time inside the sealed data and drop duplicates, and compress long
album or playlist lists before sealing.

### `POST /api/v1/messages/send`

```json
{ "mailbox": "<id>", "kind": "card", "data": "<base64url>", "wake": "<the friend's Firebase token>" }
```

`201 {"id": "1734", "sentAt": 1763820000000, "expiresAt": 1766412000000}`. Keep `id` and `mailbox` for "Undo".
Errors: `400`, `409 mailbox_full`, `413 too_large`, `429` (240 sends per hour into one mailbox, and counted apart
1,200 nows, 1,200 Camp states and 600 signals; 64 MiB of data per hour and 640 MiB per day per IP, and of that
9 MiB of cards and profiles, 26 MiB of plays and 16 MiB of signals per day per IP, each such message counted as
1,024 bytes at least), `503 storage_full` (for a `now` or a `camp` only past their own 256 MiB). A send refused with `409` or `503` counts in
none of these. Each send wakes the reads held on that mailbox (see `wait` below) and the sockets watching it.

`wake` (optional) wakes the friend's phone through Firebase, once the message is stored: see "Wake-ups".

### Wake-ups

A friend's sealed profile carries their phone's Firebase token. A `card` or a `signal` (a Camp invite, a song asked
for again) sent with that token as `wake` makes the server send their phone one Firebase message: high priority,
data `{"w": "1"}` and nothing else, collapse key `kjb`, kept by Firebase 1 day for a card and 10 minutes for a
signal. The phone syncs and shows what came itself. The server stores no token.

- `wake` is 100 to 4,096 characters of `A-Z a-z 0-9 _ : -`; anything else, or a `wake` with a `play`, `now`, `camp`
  or `profile`, gets `400 bad_request` with `field: "wake"` and nothing is sent.
- The answer gains `wake`, what came of it. The message is stored whatever it says:

  | `wake` | Meaning |
  |---|---|
  | `sent` | Firebase took it. |
  | `skipped` | The friend's phone is reading that mailbox now (a socket, or a held `inbox` read), so it has the message already; or the server has no Firebase account set. |
  | `gone` | Firebase says the token is no phone's any more (`UNREGISTERED`). Drop it until the friend's next profile. |
  | `failed` | Past the wake-up limits (120 per hour per token, 600 per hour per IP), or Google failed. Nothing to do: the friend gets the message at their next sync. |

- Without `wake` the answer has no `wake` field, as before.

### `POST /api/v1/messages/inbox`

One call reads all of a phone's incoming mailboxes.

```json
{
  "mailboxes": [
    { "mailbox": "<id>", "after": "1730" },
    { "mailbox": "<id>" }
  ],
  "acks": ["plays"]
}
```

Up to 64 mailboxes, each at most once. `after` is optional: only messages with a larger id are returned; without it
every waiting message comes back.

`acks` is optional: the kinds this phone acks besides cards, profiles and signals. `["plays"]` (the KJB after 4.6.0)
means its plays go only at its `ack` or their expiry, never at a read's `after`: it asks a next page after the last id
of the one before, before it kept it. Missing, or anything else, means none, never a bad request.

`wait` is optional, in milliseconds (longer is cut to 25,000): when nothing waits in any asked mailbox, the server
holds the read until a message is sent into one of them, the time is up, or the phone goes, and then answers as below
(with nothing, at the time's end). Something waiting already is answered at once. Without `wait` (KJB before it) the
read is answered at once, as it always was. A held read counts once more in a window of its own per IP (3,000 per 10
minutes), and the server holds 1,000 reads at once, 20 of them from one IP; past any of those, the read is answered at
once, as without `wait`, so a phone treats an empty answer that came early as the end of its wait. A phone already gone
when its wait ends gets nothing read. `200`:

```json
{
  "now": 1763820000123,
  "mailboxes": [
    {
      "mailbox": "<id>",
      "messages": [
        { "id": "1734", "kind": "card", "data": "<base64url>", "sentAt": 1763820000000 }
      ],
      "more": false
    },
    { "mailbox": "<id>", "messages": [], "more": false }
  ]
}
```

- Mailboxes come back in the order asked. Messages come oldest first.
- At most 100 messages per mailbox and about 1 MiB of data per response. `more: true` means there is more: call again
  with `after` set to the last id you got (or without `after` if that mailbox returned nothing this time). Once an
  answer is full, the mailboxes after it come back with no messages, and `more` says whether any wait.
- A play stays on the server until an `ack` covers it. For a phone that acks no plays (no `acks: ["plays"]` in `inbox`
  or the socket's `hello`), also until a read with `after` at or past its id (`inbox`, or a socket's `hello`, `boxes` or
  `read`) covers it, or on a socket its pong to a ping after the push. So a play whose answer or push never reached the
  phone, or that it read but did not keep, comes again in its next read. Two reads that do not cover it both get it;
  the phone drops one it has by its id. Cards, profiles and signals stay
  until `ack`. A now
  or a Camp state stays the newest until a newer one replaces it or its 10 minutes pass: a read without `after` finds what each friend does now (a phone just opened), and
  a read with `after` at the last id it got finds only a newer one, so a held read with it waits for the next change.
- `now` is the server's clock, for showing "2 minutes ago" correctly on a phone whose clock is off.

### `POST /api/v1/messages/ack`

After the phone has stored what it read.

```json
{ "acks": [ { "mailbox": "<id>", "upTo": "1734" } ] }
```

Up to 64 entries, each mailbox at most once. Deletes every message in that mailbox with an id up to and including
`upTo`, except a now and a Camp state (each stays the newest until a newer one replaces it). `200 {"deleted": 3}` (the total over all
entries; `0` is fine and safe to retry).

### `POST /api/v1/messages/delete`

"Undo" on the sender's phone, before the friend has acknowledged.

```json
{ "mailbox": "<id>", "ids": ["1734"] }
```

1 to 100 ids. `200 {"deleted": 1}`. `{"deleted": 0}` means the friend already has it (or it expired).

### `POST /api/v1/mailboxes/delete`

"Remove friend": empty both directions.

```json
{ "mailboxes": ["<id>", "<id>"] }
```

1 to 64 ids. `200 {"deleted": 12}` (messages removed).

### `POST /api/v1/clock`

```json
{}
```

`200 {"now": 1763820000123.456}`: the server's clock in milliseconds with a fraction, for a phone's clock samples
(Camp) while it has no socket. A socket asks the same with a `clock` frame.

## Sockets (`/ws`)

While KJB is in front or a Camp is live, a phone keeps one WebSocket instead of a held read: news is pushed the
moment it lands, and sends, acks and clock samples go on the same connection. The held read stays as the fallback, and
every rule above (kinds, sizes, cursors, plays kept until covered, acks) is the same on both.

### Opening

`wss://<host>/ws` (a `GET` with `Upgrade: websocket`), subprotocol `kjb.huddle.v1`, JSON text frames, no compression.
The server checks, in this order:

| Check | Refused with |
|---|---|
| The path is `/ws` | `404 not_found` |
| No `Origin` header (KJB sends none; every browser does, so no web page can open one) | `403 forbidden` |
| One call on the IP's API window (6,000 per 10 minutes), and one of 120 opens per IP per 10 minutes | `429 rate_limited` with `Retry-After` |
| The client offered `kjb.huddle.v1` in `Sec-WebSocket-Protocol` | `426 upgrade_required` |
| A free place: a socket takes one of the held reads' places (1,000 on the server, 20 per IP), until it closes | `503 busy` |

Each refusal is a plain HTTP answer with the API's JSON error. A phone falls back to held reads on `404`, `403` or
`426`, and after 3 failed opens in 2 minutes.

### Mailbox ids stay in frames

As for `inbox`, knowing a mailbox id is the right to read it. Ids travel only inside frames (`hello`, `boxes`,
`read`, `send`, `ack`), never in the URL.

### Frames from the phone

`r` is a number the phone picks (a whole number from 0); the answer carries it back.

| `t` | Fields | Answer |
|---|---|---|
| `hello` | `v: 1`, `boxes: [{mailbox, after?}]` (1 to 64, each once, as `inbox`'s `mailboxes`), `app` (the app's version name, up to 64 characters), `acks?` (as `inbox`'s `acks`: `["plays"]` from the KJB after 4.6.0, whose plays then go only at its `ack`; missing, or anything else, means none) | `ready`, then a `msgs` for each mailbox with news after its `after`, a `wake` for those that did not fit, then `synced` |
| `boxes` | `boxes`, as in `hello` | The socket watches these in place of the ones before. A mailbox it already watched keeps the server's cursor, also one that has handed nothing yet (then it reads from the oldest); the given `after` is used only for a new one. Then the replay and `synced`, as for `hello` |
| `read` | `mailbox`, `after?` | One `msgs`, also when empty: what `inbox` would answer for that mailbox |
| `send` | `r`, `mailbox`, `kind`, `data`, `wake?`, as `messages/send` | `sent {r, id, sentAt, expiresAt, wake?}` (`wake` as in "Wake-ups"), or `error {r, error, retryAfter?}` with `messages/send`'s codes and limits |
| `ack` | `r`, `acks: [{mailbox, upTo}]`, as `messages/ack` | `acked {r, deleted}` |
| `clock` | `r` | `clock {r, now}`: the server's clock in ms with a fraction |

`hello` comes first and once. Frames of a type the server does not know are answered `error {error:
"unknown_type"}` and the socket stays open (a newer phone on an older server).

### Frames from the server

| `t` | Fields |
|---|---|
| `ready` | `v: 1`, `now` (the server's clock, ms), `pingMs: 25000` |
| `msgs` | `mailbox`, `messages: [{id, kind, data, sentAt}]`, `more`, `now`: one entry of an `inbox` answer. All the `msgs` of one replay or push hold about 1 MiB of data at most, as one `inbox` answer |
| `wake` | `mailboxes`: news waits there that did not fit; the phone sends a `read` for each |
| `synced` | The replay after `hello` or `boxes` is complete |
| `error` | `r?`, `error` (the HTTP API's codes, or `unknown_type`), `retryAfter?` (seconds, with `rate_limited`) |

The phone ignores a frame type it does not know.

### News

After `synced`, each message sent into a watched mailbox (by HTTP or by any socket) is pushed at once as a `msgs`
read after the socket's cursor for that mailbox, and the cursor moves to its last message. So nothing comes twice on
one socket. A pushed play stays on the server until the phone's `ack` covers it, never the socket's cursor: one pushed
into a socket that was closing or dead comes again in the next replay or read. A phone whose `hello` has no `acks`
with `"plays"` (KJB 4.6.0 and before) acks no plays, so a play pushed to it also goes at its own `after` or its pong to
a ping sent after the push. The server sends such a ping about 1 s after a push (one waiting at a time), so this takes
about 1 to 2 s: the phone read the frames before that ping, and one that closed or is gone answers none. A now
or a Camp state also comes in a `hello` without `after`. A `msgs` with `more: true` means the phone reads on with
`read` after its last id. Answers come in the order of the frames.

To resume after a reconnect, `hello` passes the phone's cursor (the last id this socket got from each mailbox, kept or
not yet) as `after`: what landed meanwhile comes in the replay. For a phone that acks plays it deletes nothing, so a
play it got but had not kept yet stays until its `ack`.

### Liveness and closing

The server pings every 25 s (WebSocket ping frames; any client answers with a pong on its own) and drops a socket
whose pong does not come within 10 s. The phone pings too (OkHttp `pingInterval` 20 s). Close codes:

| Code | Meaning |
|---|---|
| 1001 | The server is stopping (a deploy): reconnect at once |
| 1009 | A frame over 98,304 bytes |
| 1011 | The server failed on a frame without `r` (`hello`, `boxes`, `read`) or on news: reconnect and resume |
| 4400 | A bad frame: not JSON text, no `t`, a field of the wrong shape (the reason names it), anything before `hello`, or a second `hello` |
| 4401 | No `hello` within 10 s |
| 4408 | Over 1 MiB still waiting to go to a phone that does not take it: reconnect |
| 4426 | `hello` with a `v` this server does not speak |
| 4429 | Rate limited; the reason is `{"retryAfter": <seconds>}` |

A socket that closes (or a frame that closes it) gets the answers of the frames before it first.

### Socket limits

| Limit | Value |
|---|---|
| Sockets | Share the held reads' places: 1,000 on the server, 20 per IP |
| Opens per IP | 120 per 10 minutes, and each counts once on the IP's API window |
| Frames per socket | 3,000 per 10 minutes; each but `clock` also counts once on the IP's API window (6,000 per 10 minutes). Past either: closed with 4429 |
| `clock` per socket | 120 per 10 minutes; past it, `error rate_limited` with `retryAfter` |
| Frame size in / out | 98,304 bytes / about 1 MiB of data per `msgs` |
| `send` | The same mailbox and per-IP data windows as `messages/send` |

## Song files

A friend can get a song's own file, not only its card (from KJB 4.2). The sending phone seals the file with a key of
its own and puts it in the server's bucket (Railway's S3-compatible storage) through links the server signs; the file's
bytes never pass through this API or its data limits. The card (a `card` message, sealed as always) carries the key,
the file's id and parts, and that friend's **token**: 32 random bytes made by the sending phone, one per recipient, the
right to download and acknowledge the file. The server keeps only the SHA-256 of the owner id, of each token and of
each mailbox.

Format, made and checked on the phones: the song in records of 65,536 bytes, each sealed with AES-256-GCM (65,552
bytes sealed; the last record shorter); 16 records to a **part**, so a part holds 1 MiB of the song (1,048,832 bytes
sealed, the last part shorter). Part `n` (from 0) is the bucket object `f/<file>/<nnnn>` (4 digits).

A file is kept 3 days at most. It ends sooner when every recipient has acknowledged it, or its owner deletes it. An
ended file's parts are deleted at once, and by the cleanup (every 10 minutes) if the bucket failed then, again while
a link it handed out still works.

Links: each is a presigned S3 URL that works for 1 hour without any header of KJB's. Virtual-hosted
(`https://<bucket>.<endpoint host>/f/<file>/0000?X-Amz-...`); treat it as opaque. An upload link is a `PUT` of the
part's exact sealed length: the signature covers `Content-Length`, so the bucket refuses (`403`) a body of any other
length. A download link is a `GET`, also with `Range: bytes=a-b` (`206`), so a phone reads a part record by record. A
part not uploaded yet answers `404` from the bucket: try again in 2 s (downloads may start before the upload is done,
for a Camp).

### `POST /api/v1/files/create`

```json
{ "owner": "<id>", "size": 8812345, "recipients": [ { "mailbox": "<id>", "token": "<id>" } ] }
```

`owner` is a new random id the sending phone keeps (the right to finish, grant and delete the file). `size` is the
song's bytes before sealing, 1 to 157,286,400 (150 MiB). `recipients`: 1 to 9, each the friend's incoming mailbox
(the one you send them messages in) and that friend's token, each mailbox and each token once, no token the same as
`owner`. `201`:

```json
{ "file": "<22 characters>", "parts": 9, "expiresAt": 1764079200000, "urls": ["<PUT link for part 0>", "..."] }
```

`file` is 16 random bytes the server made, base64url. `urls` has one link per part, in order. Errors: `400`, `409
file_exists`, `413 too_large` (over 150 MiB), `429` (120 files per hour per IP; 2 GiB of songs per day into one
mailbox; 2 GiB per hour and 10 GiB per day per IP), `503 storage_full` (the bucket guard), `503 files_unavailable`.

The amounts count `size`. A file to 3 friends counts once in each of their 3 mailboxes, and once for the IP.
A file refused for one mailbox counts in none, and so does one refused as `file_exists` or never made. The bucket
guard counts a file once `done` succeeded, and before that for the hour its newest upload links work, and on while
parts of it are in the bucket. A mailbox is one direction, A to B: "2 GiB a day per friend" is what
one phone sends one friend, as the server knows no person.

### `POST /api/v1/files/done`

After every part's upload answered `200`.

```json
{ "owner": "<id>", "file": "<file>" }
```

`200 {}`: every part is in the bucket at its length. Or `409`:

```json
{ "error": "incomplete", "missing": [2, 5], "urls": ["<new PUT link for part 2>", "<for part 5>"] }
```

Upload those (the first links may have expired) and call `done` again. Errors: `400`, `404 gone` (unknown, ended, or
not this owner's).

### `POST /api/v1/files/grant`

A friend who should get the file later (a Camp member who joins and lacks the song, or asks for it again).

```json
{ "owner": "<id>", "file": "<file>", "mailbox": "<id>", "token": "<id>" }
```

`200 {"expiresAt": 1764079200000}`: the token may now download the file. The same token again is `200` too (a retry).
The song counts against the mailbox's 2 GiB a day, unless the file already went into that mailbox. Errors: `400`
(also a token the same as `owner`), `404 gone`, `409 too_many_recipients` (9 in all), `429`.

### `POST /api/v1/files/download`

```json
{ "file": "<file>", "token": "<id>" }
```

`200`:

```json
{ "size": 8812345, "parts": 9, "expiresAt": 1764079200000, "complete": true, "urls": ["<GET link for part 0>", "..."] }
```

`complete` is false until the owner's `done` succeeded: a part may still be on its way. Ask again for new links when
they expire. Errors: `400`, `404 gone` (unknown, ended, expired, or a token this file was not given), `429` (600 per
hour per IP).

### `POST /api/v1/files/ack`

After the phone checked the whole file (its hash) and saved it.

```json
{ "file": "<file>", "token": "<id>" }
```

`200 {}`, always (safe to retry, also after the file ended). Once every recipient acknowledged, the file ends and its
parts are deleted.

### `POST /api/v1/files/delete`

```json
{ "owner": "<id>", "file": "<file>" }
```

`200 {"deleted": 1}`, or `{"deleted": 0}` when there was nothing live to delete. The file ends for every recipient.

## Sync

One person's own devices share sealed library items through an account. Every key comes from the person's recovery
code on the devices (8 words): the server gets a 16-byte `handle` (it keeps its SHA-256) and, for `open`, a 32-byte
`auth` (it keeps the SHA-256 of those 32 bytes, hex, as the account's verifier), and never the code or any key. Each
device gets its own 32-byte token from `open` (the server keeps its SHA-256) and a 16-byte server device id, which the
device seals into its own `device` item.

- **The account always comes from the credential**: the token for `pull`, `pull-items`, `push` and `devices`, the handle
  and `auth` for `open`. A body field never names an account; an unknown one is ignored.
- Handles, item ids and server device ids are 16 bytes as base64url (22 characters) in JSON; tokens and `auth` 32 bytes
  (43 characters, an **Id**).
- **Items** are sealed on the devices: the server stores per account and item id the kind (1 byte, in clear, so a
  device can rebuild the AAD of an item it has never opened), the key version, the bytes, the seq of the push that wrote
  it, and the server's write time. A push of an item id replaces the account's item of that id. Kind `device` (`0b`)
  items also keep the id of the device that pushed them.
- **Seq and the head**: every pushed item takes the account's next seq. A push is taken only from a device that has
  pulled to the account's seq (`X-Sync-Seq`), under a lock on the account, so seqs follow commit order and a pull after
  seq N never misses an item. Each push also stores the devices' sealed head, which every pull hands back; the devices
  check it (the server cannot read it). A pull reads the items and the head at one moment, so a push landing during a
  pull is either all in it or not at all.
- **Accounts are let in by the owner**: the first account is the owner's, made with the owner setup code (the
  server's `HUDDLE_SYNC_BOOTSTRAP`) while no owner account exists; a device of the owner account makes one-time passes,
  and a friend creates an account with one. At most 40 accounts.
- A **lineage** is an account and every account its resets made: it keeps the push windows and the reset count across
  resets.

### `POST /api/v1/sync/open`

Joins the account of a recovery code from a new device, or creates it.

```json
{ "handle": "<22 chars>", "auth": "<43 chars>" }
```

`200 {"token": "<43 chars>", "device": "<22 chars>", "owner": false}`: `owner` is true on the owner's account, whose
devices may make passes. `401 wrong_code` for a handle with no account and for a wrong `auth` alike. An account with 10
devices answers `409 too_many_devices` and adds none (no device is ever evicted); the answer names the 3 devices unseen
longest, so the phone can name them with its keys and sign one out:

```json
{ "error": "too_many_devices", "devices": [{ "id": "<22 chars>", "lastPulled": 1734000000000, "item": { "id": "<22 chars>", "keyVersion": 1, "data": "<base64url>" } }] }
```

`item` is that device's sealed `device` item, or null when it pushed none. Limits: 20 an hour per IP, counted across
`open`, `pass`, `reset`, `delete` and `sign-out` with a code, and 10 failed tries an hour per handle, counted across every call that takes the code (`open`, `pass`, `reset`, `sign-out`,
`delete`), after which they all get `429` for that handle (the right code too) until the window ends. A handle a reset
retired gets `410 reset` for 30 days, which never counts as a failed try.

**Resuming a reset**: with `"deviceNonce": "<22 chars>"`, the nonce a `reset` sent, the device row that reset made takes
a fresh token instead of a new row being added (for a phone that lost the reset's answer); the row is the same, so the
answer's `device` is the reset's. The nonce works until that device's first completed pull.

**Creating**: with `"create": true` and one of `"pass": "<4 words>"` (any case and spacing) or `"bootstrap": "<owner
setup code>"` (a blank one counts as not sent; both at once get `400 pass_and_setup`), the server makes a new account for the code with this device on it, and answers as a join does. The
setup code makes the owner account, and only while none exists: after the owner account expired or was deleted it works
again. A pass is used up by the create it makes. Refused: `403 pass_or_setup_needed` with neither (the phone then asks
for the owner setup code), `403 setup_code_wrong`, `403 pass_wrong`, `409 owner_exists`, `409 account_exists` for a code
that already has an account (a create never opens one), `409 sync_full` at 40 accounts, `410 reset` for a handle a reset
retired. Creates that carry a pass or a setup code are limited to 2 a day per IP, the refused ones too.

### `POST /api/v1/sync/push`

`Content-Type: application/octet-stream`, the device's token in `Authorization: Bearer <token>`, and the seq it has
pulled to in `X-Sync-Seq` (decimal). The body, every integer big-endian:

- count (4), 1 to 16;
- per item: item id (16) ‖ kind (1) ‖ key version (4, the account's, at most 2^31-1) ‖ replaces (16, zeros: kept for a
  later key rotation) ‖ length (4) ‖ the sealed bytes, at most 49,181 (48 KiB padded, sealed);
- the head: length (4), 1 to 4,096 ‖ the sealed head.

Nothing may follow the head; the body is 1 MiB at most. One item with id `3e5a1d7b5e34794a9d3068b7b4dd484e`, kind `05`,
key version 2 and the sealed bytes `deadbeef` starts the body with these 49 bytes:
`00000001` `3e5a1d7b5e34794a9d3068b7b4dd484e` `05` `00000002` `00000000000000000000000000000000` `00000004` `deadbeef`.

`200 {"seqs": [101, 102]}`: the seqs the items took, in body order, which are always `X-Sync-Seq + 1` and up. Refused,
storing nothing: `409 pull_first` when the account's seq is not `X-Sync-Seq` (pull, merge and push again), `409
key_changed` for an item at another key version than the account's, `413 account_full` past the account's 12 MiB (an
item replaced counts its new size instead of its old), `413 too_large` past the body, item, head or count limits, `400
bad_request` for a body that does not parse, one item id twice, a key version over 2^31-1, a `replaces` that is not
zeros, or a bad `X-Sync-Seq`, `401 signed_out`, `507 storage_full`.

### `POST /api/v1/sync/pull`

```json
{ "token": "<43 chars>", "after": 0 }
```

Answers `application/octet-stream`, the account's items after seq `after` in seq order, as many as fit: the whole
answer, its top, the items with their 57 bytes of framing each, and the head, is 1 MiB at most.

- next seq (8) ‖ more (1: 1 when items after these are left) ‖ count (4);
- per item: item id (16) ‖ kind (1) ‖ key version (4) ‖ seq (8) ‖ server write time (8, epoch ms) ‖ device (16: the
  pushing device's id for kind `device`, zeros for other kinds) ‖ length (4) ‖ the sealed bytes;
- the head: length (4) ‖ the sealed head (length 0 before the first push).

With more set, next seq is the last item's seq: ask again `after` it. On the last page (more 0), next seq is the
account's seq, the head's own seq, and the pull counts as this device's completed pull: its last pull time moves on,
which keeps it from removal for 180 days, and the account's with it.

### `POST /api/v1/sync/pull-items`

```json
{ "token": "<43 chars>", "items": ["<22 chars>"] }
```

1 to 64 item ids; answered as a pull is, with only those of the account's items in seq order. Ids the account has not
are left out. 64 full items do not fit 1 MiB: with more set, next seq is the last item's seq and the device asks again
for the ids it did not get; with more 0, next seq is the account's seq. It never counts as a completed pull.

### `POST /api/v1/sync/devices`

```json
{ "token": "<43 chars>" }
```

`200 {"devices": [{"id": "<22 chars>", "createdAt": 1734000000000, "lastPulled": 1734000000000, "you": true}]}`: the
account's devices; `you` marks the caller. Names are in the devices' sealed `device` items.

### `POST /api/v1/sync/pass`

```json
{ "handle": "<22 chars>", "auth": "<43 chars>" }
```

From a device of the owner account, with its code: `200 {"pass": "word word word word", "expiresAt": 1734000000000}`,
a pass of 4 words of the BIP-39 English list (44 bits), good for one create within 7 days. The server keeps only its
SHA-256. `403 not_owner` on any other account; `429` past 10 passes in 30 days (the owner script's count too), with
`Retry-After` until the oldest is 30 days old.

### `POST /api/v1/sync/reset`

Replaces the account by an empty one for a new recovery code, when the old code may have leaked.

```json
{ "handle": "<22 chars>", "auth": "<43 chars>", "newHandle": "<22 chars>", "newVerifier": "<43 chars>", "deviceNonce": "<22 chars>" }
```

`newVerifier` is the SHA-256 of the new 32-byte `auth` (base64url), so the new `auth` never travels; `deviceNonce` is 16
random bytes. In one transaction the server makes the new account, with the old one's owner flag and lineage, key
version 1 and seq 0, registers this device on it, and deletes the old account with its devices and items. Answers as
`open` does: `200 {"token", "device", "owner"}`. The old handle and every old token answer `410 reset` for 30 days, then
`401`. Two resets of one account at once: one commits, the other gets `410`. `409 account_exists` when the new handle has
an account (nothing changes). A reset is not counted as a create; it is limited to 3 in 30 days per lineage and per IP,
counted in the database (a deploy clears neither), after which it gets `429` with `Retry-After`.

### `POST /api/v1/sync/sign-out`

```json
{ "token": "<43 chars>" }
```

signs this device out, or with the code another device of the account:

```json
{ "handle": "<22 chars>", "auth": "<43 chars>", "device": "<22 chars>" }
```

`200 {}`. The device's token stops working (`401`). `404 not_found` for a device that is not on the code's account. The
account stays, also with no device left, until 180 days after its last completed pull.

### `POST /api/v1/sync/delete`

```json
{ "handle": "<22 chars>", "auth": "<43 chars>" }
```

`200 {}`: the account is deleted now, with its devices and items. Its tokens then get `401`.

### Sync storage and retention

- An item lives until a push replaces it. A device whose last completed pull is over 180 days old is deleted with its
  token; an account with no device left is kept until its own last completed pull is 180 days old, then deleted with
  its items, so turning sync off and on again on the only device re-joins with the code. The cleanup runs with the
  others, at start and every 10 minutes. It also deletes reset rows (the `410` answers) and reset events after 30 days,
  and passes after 30 days unless they made an account that still exists.
- The sync guard (`HUDDLE_MAX_SYNC_MB`, 512 MiB by default) counts the sealed bytes of every account's items, measured at
  most every 5 minutes. While it is full, pushes get `507 storage_full`, pulls still work, and the server logs
  `huddle: sync guard full: <MiB> MiB of <MiB> MiB` at error level at every measure (every 5 minutes, pushes or not).
  40 accounts at their 12 MiB cap (480 MiB) never reach it.

## How the phones poll

- While KJB is in front, on any page: a check when it comes to the front, and from then on one held read always open
  (`inbox` with `wait` 25,000), the next one asked as soon as one answers. Each read asks `after` the last id this run
  of KJB got from each mailbox (the first asks without, so it finds each friend's newest now at once), and only one is
  held at a time, also when KJB comes back to the front while one is held. A friend's play, pause, skip or stop reaches
  the screen within about a second. A check asks only what there is to ask: `invites/status` for each invite still
  waiting, `messages/send` for what waits to go, then one `messages/inbox` call for every friend's incoming mailbox.
  Without friends, a check every 30 seconds.
- KJB not in front: no checks in v1 (no push, no background work). Plays and nows still go from the player as they
  happen, screen off or not.
- After `inbox`: store, then one `messages/ack` call up to the last message read in each mailbox that returned a card,
  a profile, a play or one that does not open, once kept: each read says `acks: ["plays"]`, so a play read but not kept
  comes again (KJB 4.6.0 and before ack no plays: those go at a read's `after`, a pong to a ping after a push, or their
  expiry). A play the server hands again is dropped by its id. Nows need no ack: a now stays
  until a newer one replaces it.
- Sending: one `messages/send` per friend (each friend has their own mailbox and their own sealed copy). Plays and nows
  go to the friends the user shares with, unless "Listen privately" is on. A play goes once 10 s of the song were
  heard, a now at once at each play, pause, resume, skip, seek and stop (several within half a second go as the newest),
  and every minute while the song plays. A song's cover goes once the song has played 5 s with nothing else told (no
  skip, pause, seek or stop), in a now of its own: cut square, 96 px at most, a JPEG of at most 6 KiB, so that now is
  padded to 10 KiB instead of 1 KiB. A song left sooner sends none. A cover read within 300 ms goes then; one read
  later, or one a friend did not get, goes with the song's next now that plays, and one whose read failed is read again
  5 s after that now. Other nows carry none, nor does a song without a cover. The friend's KJB keeps it in memory with
  the song's now. A now is kept in memory only: one a
  friend's server did not answer is sent to that friend again after 2 s, 5 s, 15 s, 30 s and 60 s while it is the
  newest (the last under 2 minutes after it, so a pause lands before a friend lets the "playing" go), and after that
  the next change or heartbeat replaces it. A friend who saw your last song is told it stopped when the next one is
  not shared (a book, a podcast), when the queue ends, and when "Listen privately" is turned on. A pause on a song
  friends did not see playing (one KJB opened with, the queue's first waiting after it ended) is not sent.
- A friend shows as playing while their newest now says playing, is at most 150 s old (two heartbeats missed) and their
  song has not ended more than 30 s ago; paused for 10 minutes after the pause; stopped at once. A now's age is the
  server's (`now` less its `sentAt`), so a phone clock that is off changes nothing. The server keeps every now for 10
  minutes whatever it says, as it cannot read it; the phone applies those times.
- Failures: a `502`, or a `503` without the server's own error, is Railway restarting: that call is tried once more
  after 3 s. A check without an answer (network error, `5xx`) is tried again after 30 s, 2 min and 10 min, then every
  hour until one answers, and back to every 30 s. A card or play without an answer is sent again after 30 s, 2 min
  and 10 min, KJB in front or not. On `429`, that endpoint waits `Retry-After` seconds (a day at most), a send of a now
  apart from the other sends. Requests time out after 15 s, a held read after its wait and 15 s more.

The per-IP limits leave room for several phones behind one address (one home Wi-Fi, or a mobile carrier's shared
address): 10 friends behind one IP, all with KJB in front and all playing, each keeping a held read open (answered at
each message that lands, about 15 a minute) and sending every play, card and now to 9 friends, make about 3,000 calls
per 10 minutes, 28 MiB of data in a busy hour and 200 MiB in a heavy day. Each song that plays 5 s adds a now with its
cover, 10,269 bytes: with a song every 2.5 minutes on each phone, 2,160 covers an hour, 21 MiB, so 49 MiB in a busy
hour and 369 MiB in a heavy day (8 hours of music). A song skipped within 5 s sends no cover; one phone skipping every
6 s, each song with its cover, sends the most: about 58 MiB an hour (1,200 nows an hour into each mailbox).

## Limits

| Limit | Value |
|---|---|
| Request body | 98,304 bytes |
| `card` / `profile` / `play` / `now` data | 65,536 / 4,096 / 2,048 / 12,288 bytes |
| `invites/accept` data | 4,096 bytes |
| Cards and profiles waiting in one mailbox | 200 messages and 4 MiB |
| Plays waiting in one mailbox | 500 (oldest dropped) |
| `camp` / `signal` data | 8,192 / 4,096 bytes |
| Nows waiting in one mailbox, Camp states | 1 (the newest), 1 (the newest) |
| Kept: card, profile / play / now, Camp state / signal / waiting invite / accepted invite | 30 days / 24 h / 10 min / 12 h / 7 days / 7 days after accept |
| Held `inbox` read (`wait`) | 25,000 ms at most; 1,000 held at once on the server, 20 from one IP |
| `inbox` | 64 mailboxes, 100 messages each, about 1 MiB of data per answer |
| `ack` / `mailboxes/delete` / `messages/delete` | 64 entries / 64 ids / 100 ids |
| All `/api/v1` calls, per IP | 6,000 per 10 minutes |
| Held `inbox` reads, per IP, counted apart too | 3,000 per 10 minutes (past it: answered at once) |
| Pages (`/`, `/i`, any other page), per IP, counted apart from API calls | 3,000 per 10 minutes |
| `/health` and `/.well-known/assetlinks.json` | never limited |
| `invites/create`, per IP | 60 per hour |
| `invites/accept`, per IP | 60 per hour |
| Data sent (`messages/send` plus `invites/accept`), per IP | 64 MiB per hour, and 640 MiB per day |
| Cards and profiles sent, and `invites/accept` data, per IP, counted apart too | 9 MiB per day |
| Plays sent, per IP, counted apart too | 26 MiB per day |
| Signals sent, per IP, counted apart too | 16 MiB per day |
| Least a stored card, profile, play, signal or invite answer counts in its per-IP day | 1,024 bytes |
| Sends into one mailbox | 240 per hour, and counted apart 1,200 nows, 1,200 Camp states and 600 signals per hour |
| Sockets (`/ws`) | See "Socket limits" |
| Wake-ups (`wake`) | 120 per hour per token, 600 per hour per IP; past either, `wake: "failed"` and the message is still sent |
| Storage guard (messages but nows and Camp states, and invites; each row at least 1 KiB of data) | 1 GiB by default (`HUDDLE_MAX_STORE_MB`); writes but nows and Camp states get `503 storage_full` above it |
| Nows and Camp states stored, apart (each row at least 1 KiB of data) | 256 MiB; nows and Camp states get `503 storage_full` above it |
| Song file | 150 MiB before sealing; 9 recipients; kept 3 days at most; links work 1 hour |
| Song files, per IP | `files/create` 120 per hour, `files/download` 600 per hour, 2 GiB of songs per hour and 10 GiB per day |
| Song files into one mailbox | 2 GiB per day |
| Sync push | 1 MiB body, 16 items, 49,181 sealed bytes an item, 4,096 bytes of head |
| Sync account | 12 MiB of sealed items; 10 devices |
| Sync pull answer | items up to 1 MiB with their framing; `pull-items` 64 ids |
| `sync/open`, `pass`, `reset`, `delete`, `sign-out` with a code: per IP / per handle | 20 per hour together / 10 failed per hour |
| Sync accounts | 40 at most; creates with a pass or setup code 2 per day per IP |
| Sync passes | 10 per 30 days; each good for one create within 7 days |
| `sync/reset`, per lineage / per IP | 3 per 30 days each, counted in the database |
| Sync pushes, per lineage (an account and every account its resets made) | 120 per minute, and 50 MiB per day |
| Sync push bodies, per IP | 64 MiB per hour, and 200 MiB per day |
| Sync pull answers | 1 GiB per day per IP, and 600 MiB per day per account |
| Sync guard (sealed items of every account) | 512 MiB by default (`HUDDLE_MAX_SYNC_MB`); `sync/push` gets `507 storage_full` above it |
| Sync device or device-less account unseen | deleted 180 days after its last completed pull |
| Sync reset answers (`410`) and reset events | 30 days |
| Bucket guard (song files kept) | 20 GiB by default (`HUDDLE_MAX_BUCKET_MB`); `files/create` gets `503 storage_full` above it. A file counts once done; before that for the hour its newest upload links work, and on while parts of it are in the bucket |

Rate limits are counted in the server's memory (one Railway replica), in fixed windows, and reset on a redeploy: so do
the sync windows above (opens, creates, pushes, bytes, pulls). The sync account cap, device cap, guard, pass count and
reset counts are counted in the database and survive a redeploy.
"Per IP" is the address Railway's edge reports; an IPv6 address counts by its /64 network. A missing value, or one
that is no IP address, counts as one shared address.
Expired rows are never returned, and a cleanup deletes them, with ended song files, when the server starts and then
every 10 minutes.

## What the server can see

- Stored: SHA-256 hashes of mailbox, invite and owner ids; the kind, size, send time and expiry of each message; the
  encrypted data, of a used invite only its SHA-256. No names, no song details, no keys, no IP addresses.
- The size of a `now` shows whether it carries a cover (about 10 KiB, once a song that has one played 5 s) or not
  (about 1 KiB): that a song played 5 s, never which one, nor anything of the picture (every cover pads to one size).
- The size of a `profile` shows whether it carries a photo (about 4 KB from KJB 4.3) or not (about 1 KB), never
  anything of the picture (every photo pads to one size).
- The times of `now` messages show when someone's music plays, pauses and stops (never what plays), as the times of
  `play` messages already showed when songs began.
- While a request is live: the IP address (Railway sees it too), and which mailboxes one phone reads together in one
  `inbox` call (held or not), so the server could link one person's friendships while they poll. The same, for as long
  as a socket is open, for the mailboxes it watches. The waiting list of held reads and sockets is in memory only and
  holds mailbox hashes, never ids.
- Song files: SHA-256 hashes of the owner id, the tokens and the mailboxes; each file's size, parts, times and how
  many recipients have it. The bucket holds the sealed parts and sees their sizes and when they are read, and the IP
  addresses that read them; never the key, so never the song.
- A wake-up's Firebase token passes through memory on its way to Google and is never stored or logged; its rate
  counter is keyed by the token's SHA-256. Google sees that a phone was woken, from KJB's Firebase project, and never
  from whom or why: the message holds only `{"w": "1"}`.
- Camp states and signals are sealed like every other message: the server sees that a Camp runs (their times and
  sizes), roughly how many take part and when it pauses, never who, what song or where in it. Since KJB 4.3 that
  includes reactions (`camp` messages, at most one a second from a member), each member's `HERE` check-in to its
  host (a `signal` every 30 to 90 s, so their times show that a member is still in a Camp), picks of a queued song,
  join answers, and the state's new fields (who added each song, favourites, who controls, who is getting the song,
  the join mode). An open Camp's invite goes to every friend's mailbox at once: the server sees how many got one. A
  `now` from a phone in an open Camp names that Camp, sealed, so the server never sees it.
- Synced lyrics sent with a song file ride inside the same sealed `card` message: only its size grows.
- Sync: the SHA-256 of each account's handle and of its `auth`, of each device token; how many accounts and devices
  there are, when each device last pulled, and the addresses and times of every call; per item its kind, key version,
  padded size, push time and seq, and an item id that is keyed (the server cannot test "is song X a favourite") but
  stable, so later writes of one item and items pushed together can be linked; which hash buckets of a set kind
  change as songs are played or favourited (4 to 7 bits of an unkeyed hash of a song key per change); roughly how many
  playlists exist. Never song titles, prints, playlist names, notes, book titles, record ids, keys or the recovery code. It cannot read or forge an
  item (each is sealed with the item id, kind, key version and, for `device` items, the device id in its AAD). It can
  withhold or roll back items; a device that has synced before catches that with the sealed head, and a brand-new device
  shows the head's time ("Your library as of ..."). Not caught: a fork shown to two devices, a `pull-items` answer, and
  winners chosen inside the day it can move the devices' clock samples. Devices trust its write times to empty
  abandoned playlist slots, so a lying server can make that happen sooner or later, but never to the slot the newest
  manifest names. A lost phone that still
  holds the keys, with a server that misbehaves, can read later items and plant items that pass; Reset sync (lane Y1b)
  ends that. Whoever holds the recovery code holds the library.
- The server's own logs hold one line per request (method, URL, status, time; no path or query ever carries an id),
  and unexpected errors without request data. No ids, no data and no IPs.
