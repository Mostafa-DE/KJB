const KIB = 1024
const MIB = 1024 * KIB
const GIB = 1024 * MIB
const MINUTE_MS = 60_000
const HOUR_MS = 60 * MINUTE_MS
const DAY_MS = 24 * HOUR_MS

/** Every size, count, time and rate limit of the Huddle API. API.md documents the same numbers. */
export const LIMITS = {
  bodyBytes: 96 * KIB,
  // A now with its song's cover (a now of its own, once the song played 5 s) is 10 KiB padded, 10,269 bytes sealed; any
  // other 1 KiB.
  // A Camp state is padded to 8,000 bytes (8,029 sealed) and a Camp signal to 1 KiB before sealing.
  dataBytes: { card: 64 * KIB, profile: 4 * KIB, play: 2 * KIB, now: 12 * KIB, camp: 8 * KIB, signal: 4 * KIB },
  acceptBytes: 4 * KIB,
  keepMs: { card: 30 * DAY_MS, profile: 30 * DAY_MS, play: DAY_MS, now: 10 * MINUTE_MS, camp: 10 * MINUTE_MS, signal: 12 * HOUR_MS },
  inviteKeepMs: 7 * DAY_MS,
  mailboxMessages: 200,
  mailboxBytes: 4 * MIB,
  mailboxPlays: 500,
  inboxMailboxes: 64,
  inboxMessagesPerMailbox: 100,
  inboxBytes: MIB,
  // A held inbox read (`wait`) answers at the latest after this, well inside Railway's 5 minutes without data.
  inboxWaitMs: 25_000,
  // Held reads at once, server-wide and from one address; past either a read is answered at once, as without `wait`.
  // 10 phones behind one address hold one each, and one more each for a quick return to the front.
  inboxWaiters: 1_000,
  inboxWaitersPerIp: 20,
  batchEntries: 64,
  deleteIds: 100,
  // Per-address limits leave room for carrier NAT and one home Wi-Fi. 10 friends behind one address, all with KJB in
  // front and all playing, each keep a held inbox read open (answered at each message that lands, about 15 a minute)
  // and send each play, card and now (every change, and a heartbeat a minute) to 9 friends: about 3,000 API calls per
  // 10 minutes, 28 MiB of data in a busy hour and 200 MiB in a heavy day (the nows of 8 hours of music, about 60 MiB,
  // on top of 140). Each song that plays 5 s sends its cover in a now of its own, 10,269 bytes: a song every 2.5
  // minutes on each phone is 2,160 covers an hour, 21 MiB, so 49 MiB in a busy hour and 369 MiB in a heavy day; 64 and
  // 640 MiB leave about 30 % and 70 % over that. A song skipped within 5 s sends no cover. Pages count apart from API
  // calls; /health and assetlinks.json are never limited (src/server.ts).
  // Held reads also count in a window of their own.
  rate: {
    ip: { limit: 6000, windowMs: 10 * MINUTE_MS },
    pages: { limit: 3000, windowMs: 10 * MINUTE_MS },
    inviteCreate: { limit: 60, windowMs: HOUR_MS },
    inviteAccept: { limit: 60, windowMs: HOUR_MS },
    ipBytes: { limit: 64 * MIB, windowMs: HOUR_MS },
    ipBytesDay: { limit: 640 * MIB, windowMs: DAY_MS },
    // Cards and profiles from one address, into any mailboxes, and its invite answers (kept 7 days): they stay 30 days
    // unless read, so this is what one address can hold of the store. 10 phones behind it, each sharing 30 cards a day with all 9 friends (most of one
    // song, 1,053 bytes sealed, some of a few or a long list) and a 3-hour Camp's song-file cards, send about 6 MiB; 45
    // a day each about 8.8 MiB. Kept 30 days and stored as base64url (4/3), two addresses at this cap every day hold
    // at most 2 x 31 x 9 x 4/3 = 744 MiB, under the 1 GiB store guard with room for everyone else's.
    ipCardBytes: { limit: 9 * MIB, windowMs: DAY_MS },
    // Plays, and apart Camp signals, from one address, into any mailboxes: kept a day and 12 hours, so a window's edge
    // holds two days' worth. 10 phones behind it, each playing 8 hours (a song every 2.5 minutes, each play 1,053 bytes
    // sealed to 9 friends), send 17.4 MiB of plays; an 8-hour Camp of them all (160 songs: the host's 5 signals a song
    // to each of 9 members, each member's 2, a tenth of those an ADD of 4,029 bytes) 10.9 MiB of signals. Two addresses
    // at all three caps hold at most 2 x (31 x 9 + 2 x 26 + 2 x 16) x 4/3 = 968 MiB, under the 1 GiB store guard.
    ipPlayBytes: { limit: 26 * MIB, windowMs: DAY_MS },
    ipSignalBytes: { limit: 16 * MIB, windowMs: DAY_MS },
    mailboxSends: { limit: 240, windowMs: HOUR_MS },
    mailboxNows: { limit: 1200, windowMs: HOUR_MS },
    inboxWaits: { limit: 3000, windowMs: 10 * MINUTE_MS },
    // A Camp's host sends its state at each change (150 ms apart at most) and every 15 s while playing.
    mailboxCamps: { limit: 1200, windowMs: HOUR_MS },
    mailboxSignals: { limit: 600, windowMs: HOUR_MS },
    // Sockets (/ws): opens per address, each also one API call; frames per socket, each but `clock` also one API call;
    // clock samples per socket (8 at a join, 3 every 30 s).
    socketOpens: { limit: 120, windowMs: 10 * MINUTE_MS },
    socketFrames: { limit: 3000, windowMs: 10 * MINUTE_MS },
    socketClocks: { limit: 120, windowMs: 10 * MINUTE_MS },
    // Song files: calls per address, and the song bytes sent per day into one mailbox (one direction, A to B: the server
    // knows no person) and from one address. A file sent to 3 friends counts once in each of their mailboxes and once
    // for the address. File bytes go to the bucket, never through the API's byte windows above.
    fileCreate: { limit: 120, windowMs: HOUR_MS },
    fileDownload: { limit: 600, windowMs: HOUR_MS },
    mailboxFileBytes: { limit: 2 * GIB, windowMs: DAY_MS },
    ipFileBytes: { limit: 10 * GIB, windowMs: DAY_MS },
    // Song bytes declared from one address an hour: about 50 lossless songs or 250 MP3s. A file not done yet holds
    // room in the bucket guard only while its upload links work (an hour, `fileLinkMs`), so one address holds at most
    // 4 GiB of files never uploaded (two hours' worth across an hour's edge), and two addresses 8 of the 20 GiB.
    ipFileBytesHour: { limit: 2 * GIB, windowMs: HOUR_MS },
    // Wake-ups (src/lib/push.ts): per phone, counted by its token's SHA-256, and per sending address.
    tokenPushes: { limit: 120, windowMs: HOUR_MS },
    ipPushes: { limit: 600, windowMs: HOUR_MS },
    // Sync (API.md, "Sync"): opens per address, wrong codes per handle, pushes and pushed bytes per lineage (an account
    // and every account its resets made, so a reset starts none of them fresh), and sync's own byte windows per address
    // and per account. One lineage rewrites at most 50 MiB a day by push and one address 200 MiB, which keeps dead
    // tuples and WAL inside the disk budget of the sync guard below.
    syncOpen: { limit: 20, windowMs: HOUR_MS },
    syncOpenFailures: { limit: 10, windowMs: HOUR_MS },
    syncPushes: { limit: 120, windowMs: MINUTE_MS },
    syncPushBytesDay: { limit: 50 * MIB, windowMs: DAY_MS },
    syncBytes: { limit: 64 * MIB, windowMs: HOUR_MS },
    syncBytesDay: { limit: 200 * MIB, windowMs: DAY_MS },
    syncPullDay: { limit: GIB, windowMs: DAY_MS },
    syncAccountPullDay: { limit: 600 * MIB, windowMs: DAY_MS },
    // Creates that carry a pass or the owner setup code, per address; a pass is 44 bits, so this also bounds guessing.
    syncCreates: { limit: 2, windowMs: DAY_MS },
  },
  // Rate windows kept at once (src/lib/api.ts): those of an hour or less, and the daily quotas apart. A day's windows
  // come from new addresses and from mailboxes a file goes to (9 per create, 120 creates an hour): about 26,000 a day
  // from one address, so filling 100,000 within a day takes 4 addresses creating files without a stop.
  rateKeys: 50_000,
  rateDayKeys: 100_000,
  storeMbDefault: 1024,
  // Nows and Camp states, outside the guard above as they are never refused for it, have a ceiling of their own: one
  // address's most, a fixed hour window's edge of data stored as base64url (2 x 64 x 4/3 = 171 MiB), stays under it,
  // and the 90 mailboxes of 10 phones' friends, each with one now and one Camp state (90 x 20 KiB x 4/3), under a
  // hundredth of it.
  briefStoreMb: 256,
  storeCheckMs: 5 * MINUTE_MS,
  // Expired rows and ended song files; often enough that a file is gone from the bucket minutes after its end.
  cleanupEveryMs: 10 * MINUTE_MS,
  // A cleanup still going after this (a database that stopped answering) is let go, so the next one can start.
  cleanupWaitMs: HOUR_MS,
  // Song files (API.md, "Song files"): a song of 150 MiB at most, sealed on the phone in records of 64 KiB (each 16
  // bytes longer sealed), 16 records to a part, so a part holds 1 MiB of the song. Sent to 9 friends at most, kept 3
  // days at most, each link the server signs works an hour. The bucket guard (`HUDDLE_MAX_BUCKET_MB`) counts songs'
  // bytes.
  fileBytes: 150 * MIB,
  fileRecordBytes: 64 * KIB,
  fileSealBytes: 16,
  fileRecordsPerPart: 16,
  fileRecipients: 9,
  fileKeepMs: 3 * DAY_MS,
  fileLinkMs: HOUR_MS,
  bucketMbDefault: 20_480,
  // A socket's hello comes within this, the server pings it this often, and a ping's pong comes within this.
  socketHelloWaitMs: 10_000,
  socketPingMs: 25_000,
  socketPongWaitMs: 10_000,
  // After a push to a phone that acks no plays, one more ping this soon, so its pong lets the plays go (D12).
  socketPushPingMs: 1_000,
  // A socket closed for a stop is dropped after this, its phone's answer or not.
  socketCloseWaitMs: 1_000,
  // Frames a socket may have waiting for their answer before the server stops reading it for a while.
  socketFramesWaiting: 16,
  // How long Firebase keeps a wake-up for a phone that is off: a signal (a Camp invite, a song asked for again) is
  // stale after 10 minutes, a card or song file still worth a wake-up for a day.
  pushTtlMs: { card: DAY_MS, signal: 10 * MINUTE_MS },
  // A wake-up's access token is fetched again this long before Google's expiry, and each call to Google waits this.
  pushTokenMarginMs: 5 * MINUTE_MS,
  pushWaitMs: 5_000,
  // Each call to the bucket waits this, its retries included, so a bucket that never answers cannot hold the cleanup.
  bucketWaitMs: 15_000,
  // A stored card, profile, play or signal counts at least this on its daily cap above: a row's hash, header and index
  // entries take a few hundred bytes whatever its data, and every real one is 1,053 bytes sealed or more.
  storedMinBytes: KIB,
  // Sync bodies are binary and 1 MiB at most; a pull answer pages at 1 MiB of items. A push holds at most 16 items, each
  // at most 48 KiB padded plus what sealing adds (a format byte, a 12-byte nonce and a 16-byte tag), and one sealed head.
  syncBodyBytes: MIB,
  syncPushItems: 16,
  syncItemBytes: 48 * KIB + 29,
  syncHeadBytes: 4 * KIB,
  syncPullIds: 64,
  syncAccountBytes: 12 * MIB,
  syncDevices: 10,
  // The sync guard (`HUDDLE_MAX_SYNC_MB`): with Huddle's 1 GiB guard and 256 MiB of nows, 1 GiB of WAL, about 150 MiB of
  // catalog and sync's live bytes counted 1.5 times for dead tuples, 512 MiB keeps the 5 GB volume under 70 %. 40
  // accounts at 12 MiB (480 MiB) never reach it.
  syncStoreMbDefault: 512,
  // A device 180 days past its last completed pull is deleted, and an account without devices 180 days past its own.
  syncKeepMs: 180 * DAY_MS,
  // At most 40 accounts (40 x 12 MiB stays under the guard); a reset replaces one, so it is not counted. Passes: 10 in 30
  // days, each good for 7 days and one create. Resets: 3 in 30 days per lineage and per address, counted from Postgres,
  // so a deploy clears neither; their rows and the 410 rows are kept that long.
  syncAccounts: 40,
  syncPassesPerMonth: 10,
  syncPassMs: 7 * DAY_MS,
  syncResetsPerMonth: 3,
  syncMonthMs: 30 * DAY_MS,
}
