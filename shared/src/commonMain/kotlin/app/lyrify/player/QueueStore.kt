@file:kotlin.jvm.JvmName("QueueStoreShared")

package app.lyrify.player

/** A new queue's own key from Add to, made from a list's ([QueueBook.newQueue]): the list's key and #q<n>. */
val OWN_QUEUE_KEY: Regex = Regex("""#q\d+$""")
