// CI only: match legion's gate (2 test JVMs per task); a 4-core runner gets 1 and runs out of heap.
allprojects {
    afterEvaluate {
        tasks.withType(Test::class.java).configureEach { maxParallelForks = 2 }
    }
}
