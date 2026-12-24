package app.lyrify

import kotlin.concurrent.Volatile

@Volatile var mutantOn: Int = 0
@Volatile var mutantMet: Boolean = false

fun mutant(n: Int): Boolean = (n == mutantOn).also { if (it) mutantMet = true }
