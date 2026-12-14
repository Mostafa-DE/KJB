// The owner's tool for sync accounts; there is no admin route. Run from a dev checkout with DATABASE_URL pointing at the
// database (README.md, "sync accounts", has the tunnel); tsx is a devDependency.
//   pnpm sync:accounts [list]          lists the accounts
//   pnpm sync:accounts delete <id>     deletes one, with its devices and items
//   pnpm sync:accounts pass            prints a pass for a friend (10 in 30 days)
//   pnpm sync:accounts set-owner <id>  moves the owner flag to that account
// Exit 1 on an unknown command or id.
import { deleteAccountById, listAccounts, makeScriptPass, setOwner } from "@/data-access/sync"
import { db } from "@/db"

const [command, id = ""] = process.argv.slice(2)

try {
  if (command === undefined || command === "list") {
    for (const account of await listAccounts()) {
      console.info(
        `${account.id} ${account.owner ? "owner" : "-"} lineage=${account.lineageId} created=${account.createdAt.toISOString()}` +
          ` pulled=${account.lastPulled.toISOString()} bytes=${account.bytes} devices=${account.devices}` +
          `${account.devices === 0 ? " (no devices)" : ""} pass=${account.pass ? (account.pass.by ?? "script") : "-"}`,
      )
    }
  } else if (command === "delete") {
    if (!(await deleteAccountById(id))) throw new Error(`no such account: ${id}`)
    console.info(`deleted ${id}`)
  } else if (command === "pass") {
    console.info((await makeScriptPass()).pass)
  } else if (command === "set-owner") {
    await setOwner(id)
    console.info(`owner is now ${id}`)
  } else {
    throw new Error("usage: pnpm sync:accounts [list | delete <id> | pass | set-owner <id>]")
  }
} catch (error) {
  console.error(error instanceof Error ? error.message : error)
  process.exitCode = 1
} finally {
  await db.$client.end()
}
