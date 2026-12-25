package app.lyrify.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.TimeSource

/** Probe: which mutants of the photos and the picker's reads their own tests kill. Never to land. */
class PhotoMutantsIosTest {
    private fun failed(run: () -> Unit, close: () -> Unit): String? {
        val bad = try {
            run()
            null
        } catch (e: Throwable) {
            "${e::class.simpleName} ${e.message?.take(300)}".replace("\n", " ")
        }
        try {
            close()
        } catch (e: Throwable) {
            println("PROBE close ${e.message}")
        }
        return bad
    }

    @Test
    fun eachMutantIsKilledByItsOwnTest() {
        val tests = mapOf<String, () -> String?>(
            "aPickedPhotoComesFromItsImageNotTheSmallPreviewItsFileCarries" to { PhotosIosTest().let { t -> failed({ t.forget(); t.aPickedPhotoComesFromItsImageNotTheSmallPreviewItsFileCarries() }, { t.forget() }) } },
            "aPickedPhotoIsTurnedAsTheCameraHeldIt" to { PhotosIosTest().let { t -> failed({ t.forget(); t.aPickedPhotoIsTurnedAsTheCameraHeldIt() }, { t.forget() }) } },
            "aCoverWhoseHeaderClaimsAHugeSizeGivesNoPictureAndIsNotReadAgain" to { PhotosIosTest().let { t -> failed({ t.forget(); t.aCoverWhoseHeaderClaimsAHugeSizeGivesNoPictureAndIsNotReadAgain() }, { t.forget() }) } },
            "theCoversKeptStayWithinTheBoundTheOldestGoingFirst" to { PhotosIosTest().let { t -> failed({ t.forget(); t.theCoversKeptStayWithinTheBoundTheOldestGoingFirst() }, { t.forget() }) } },
            "aCoverIsDecodedOnceThenTheSamePictureIsDrawn" to { PhotosIosTest().let { t -> failed({ t.forget(); t.aCoverIsDecodedOnceThenTheSamePictureIsDrawn() }, { t.forget() }) } },
            "aPickedPhotosShorterSideComesToPxNeverUpAndAPanoramasLongerSideStopsAt4096" to { PhotosIosTest().let { t -> failed({ t.forget(); t.aPickedPhotosShorterSideComesToPxNeverUpAndAPanoramasLongerSideStopsAt4096() }, { t.forget() }) } },
            "cancelOrASwipeDownGivesNothingAndLetsThePickerGo" to { PhotosIosTest().let { t -> failed({ t.forget(); t.cancelOrASwipeDownGivesNothingAndLetsThePickerGo() }, { t.forget() }) } },
            "aPickedPhotoWhoseHeaderClaimsOver200MegapixelsIsRefused" to { PhotosIosTest().let { t -> failed({ t.forget(); t.aPickedPhotoWhoseHeaderClaimsOver200MegapixelsIsRefused() }, { t.forget() }) } },
            "onlyTheLastPickCountsAlsoWhenTheFirstEndsLast" to { PhotosIosTest().let { t -> failed({ t.forget(); t.onlyTheLastPickCountsAlsoWhenTheFirstEndsLast() }, { t.forget() }) } },
            "aNewerPickOrTheScreenGoneStopsTheOneBeingRead" to { PhotosIosTest().let { t -> failed({ t.forget(); t.aNewerPickOrTheScreenGoneStopsTheOneBeingRead() }, { t.forget() }) } },
            "aPickedPhotoIsGivenOnceOnTheMainThreadAndOneThatCannotBeReadAsNone" to { PhotosIosTest().let { t -> failed({ t.forget(); t.aPickedPhotoIsGivenOnceOnTheMainThreadAndOneThatCannotBeReadAsNone() }, { t.forget() }) } },
            "yourPhotoIsOnYourProfileThroughTheIphonesRoot" to { IosShellTest().let { t -> failed({ t.open(); t.yourPhotoIsOnYourProfileThroughTheIphonesRoot() }, { t.close() }) } },
            "theProfileSheetSaysAPickIsReadAndCancelStopsItWithTheTypedNameKept" to { PhotosIosTest().let { t -> failed({ t.forget(); t.theProfileSheetSaysAPickIsReadAndCancelStopsItWithTheTypedNameKept() }, { t.forget() }) } },
            "aPhotoOrAFailureThatComesBetweenTheTapOnCancelAndTheNextFrameIsLeftAlone" to { PhotosIosTest().let { t -> failed({ t.forget(); t.aPhotoOrAFailureThatComesBetweenTheTapOnCancelAndTheNextFrameIsLeftAlone() }, { t.forget() }) } },
            "aPickerStillOpenOnceItsScreenIsGoneReadsNothing" to { PhotosIosTest().let { t -> failed({ t.forget(); t.aPickerStillOpenOnceItsScreenIsGoneReadsNothing() }, { t.forget() }) } },
            "finishedSetupIsKeptSoTheNextLaunchOpensOnTheShell" to { IosShellTest().let { t -> failed({ t.open(); t.finishedSetupIsKeptSoTheNextLaunchOpensOnTheShell() }, { t.close() }) } },
        )
        val mutants = listOf(
            Triple(1, "no CreateThumbnailFromImageAlways", "aPickedPhotoComesFromItsImageNotTheSmallPreviewItsFileCarries"),
            Triple(2, "turned = false", "aPickedPhotoIsTurnedAsTheCameraHeldIt"),
            Triple(3, "no COVER_CLAIM_MAX refusal", "aCoverWhoseHeaderClaimsAHugeSizeGivesNoPictureAndIsNotReadAgain"),
            Triple(4, "no eviction", "theCoversKeptStayWithinTheBoundTheOldestGoingFirst"),
            Triple(5, "cache never read", "aCoverIsDecodedOnceThenTheSamePictureIsDrawn"),
            Triple(6, "no LONGEST_PX", "aPickedPhotosShorterSideComesToPxNeverUpAndAPanoramasLongerSideStopsAt4096"),
            Triple(7, "scales a small photo up", "aPickedPhotosShorterSideComesToPxNeverUpAndAPanoramasLongerSideStopsAt4096"),
            Triple(8, "swipe down keeps the delegate", "cancelOrASwipeDownGivesNothingAndLetsThePickerGo"),
            Triple(9, "late answer not ignored", "cancelOrASwipeDownGivesNothingAndLetsThePickerGo"),
            Triple(10, "no 200 megapixel refusal", "aPickedPhotoWhoseHeaderClaimsOver200MegapixelsIsRefused"),
            Triple(11, "an older pick's answer given", "onlyTheLastPickCountsAlsoWhenTheFirstEndsLast"),
            Triple(12, "the older load not cancelled", "aNewerPickOrTheScreenGoneStopsTheOneBeingRead"),
            Triple(13, "onReading never said", "aPickedPhotoIsGivenOnceOnTheMainThreadAndOneThatCannotBeReadAsNone"),
            Triple(14, "a failed read says nothing", "aPickedPhotoIsGivenOnceOnTheMainThreadAndOneThatCannotBeReadAsNone"),
            Triple(15, "no LocalPhotos in the root", "yourPhotoIsOnYourProfileThroughTheIphonesRoot"),
            Triple(16, "the picker's reads never say reading", "theProfileSheetSaysAPickIsReadAndCancelStopsItWithTheTypedNameKept"),
            Triple(17, "a picker gone does not stop its load", "theProfileSheetSaysAPickIsReadAndCancelStopsItWithTheTypedNameKept"),
            Triple(18, "a photo after the tap on Cancel still opens the crop", "aPhotoOrAFailureThatComesBetweenTheTapOnCancelAndTheNextFrameIsLeftAlone"),
            Triple(19, "setup written to the screens' store", "finishedSetupIsKeptSoTheNextLaunchOpensOnTheShell"),
            Triple(20, "a picker still open reads with its screen gone", "aPickerStillOpenOnceItsScreenIsGoneReadsNothing"),
            Triple(21, "the photo read on the main queue, after the handler", "aPickedPhotoIsGivenOnceOnTheMainThreadAndOneThatCannotBeReadAsNone"),
        )
        val asIs = tests.mapValues { (name, run) -> run().also { println("PROBE as it is: ${it ?: "passes"} | $name") } }
        val verdicts = mutants.associate { (n, what, name) ->
            val from = TimeSource.Monotonic.markNow()
            mutantMet = false
            mutantOn = n
            val why = try {
                tests.getValue(name)()
            } finally {
                mutantOn = 0
            }
            val verdict = when {
                asIs[name] != null -> "NOT RUN, its test fails as it is"
                !mutantMet -> "NOT RUN, its test never came to it"
                why == null -> "ALIVE"
                else -> "KILLED"
            }
            println("PROBE mutant $n $what (${from.elapsedNow().inWholeSeconds} s): $verdict ${why.orEmpty()} | $name")
            "$n $what" to verdict
        }
        val after = tests.mapNotNull { (name, run) -> run()?.let { "$name: $it" } }
        println("PROBE after, every switch off: ${after.ifEmpty { "all pass" }}")
        println("PROBE verdicts: ${verdicts.values.groupingBy { it }.eachCount()}")
        assertEquals(emptyMap(), asIs.filterValues { it != null })
        assertEquals(emptyList(), after)
        // 7 asks what ImageIO does with a side past the photo's own; alive is an answer.
        assertEquals(emptyMap(), verdicts.filter { (what, verdict) -> verdict != "KILLED" && !what.startsWith("7 ") })
    }
}
