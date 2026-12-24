package app.lyrify.ui

import kotlin.concurrent.Volatile

/** Probe: the mutant switched on, 0 for none, and whether its place was reached since. Never to land. */
@Volatile internal var mutantOn: Int = 0
@Volatile internal var mutantMet: Boolean = false

internal fun mutant(number: Int): Boolean = (mutantOn == number).also { if (it) mutantMet = true }
