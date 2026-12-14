import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import javax.inject.Inject

/**
 * Fails unless every LOAD segment of each library in [libraries] is aligned to 16 KB (0x4000) or more, as the pinned
 * NDK's `llvm-readelf -l` reads it: phones with 16 KB memory pages load nothing less. [report] keeps the alignments.
 */
abstract class CheckLoadAlignment : DefaultTask() {
    @get:InputFiles
    abstract val libraries: ConfigurableFileCollection

    @get:InputFile
    abstract val readelf: RegularFileProperty

    @get:OutputFile
    abstract val report: RegularFileProperty

    @get:Inject
    abstract val exec: ExecOperations

    @TaskAction
    fun check() {
        val found = libraries.asFileTree.matching { include("**/*.so") }.files.sortedBy { it.path }
        if (found.isEmpty()) throw GradleException("16 KB alignment: no native library was built to check")
        val lines = found.map { library ->
            val out = ByteArrayOutputStream()
            exec.exec {
                commandLine(readelf.get().asFile.path, "-lW", library.path)
                standardOutput = out
            }
            // "LOAD offset vaddr paddr filesz memsz flags align": the alignment is the last column.
            val aligns = out.toString().lines().map(String::trim).filter { it.startsWith("LOAD ") }
                .map { it.split(Regex("\\s+")).last().removePrefix("0x").toLong(16) }
            val name = "${library.parentFile.name}/${library.name}"
            if (aligns.isEmpty() || aligns.any { it < MIN_ALIGN }) {
                throw GradleException("16 KB alignment: $name has LOAD alignments ${aligns.map { "0x" + it.toString(16) }}, needs 0x4000 or more")
            }
            "$name LOAD align ${aligns.joinToString { "0x" + it.toString(16) }}"
        }
        report.get().asFile.writeText(lines.joinToString("\n", postfix = "\n"))
    }

    private companion object {
        const val MIN_ALIGN: Long = 0x4000
    }
}
