package com.bitsycore.ktc2

import com.bitsycore.ktc2.frontend.K2Frontend
import com.bitsycore.ktc2.frontend.kManifestName
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

private const val kTimeoutSeconds = 300L

/**
 * How long a C compiler may take on one program: the largest, of thousands of files (the group of the standard library's
 * tests, 4,700), take a quarter of an hour on a machine of the CI job with four processors.
 */
private const val kCompileTimeoutSeconds = 1800L

/**
 * How many processes share the programs of a run: Gradle starts one per class below, each
 * with its own Java machine and Kotlin compiler (`ktc2.testShards`, set in `build.gradle.kts`;
 * 1 when the class is run by itself, from an IDE say, and then it takes every program).
 */
private val kShards = (System.getProperty("ktc2.testShards")?.toIntOrNull() ?: 1).coerceIn(1, 12)

/**
 * Whether each program gets the dumps of its IR and KIR next to its C (`ir.txt`, `kir/`): 25 MB
 * a program, so not in a run of the whole suite. A run of a part of it (`KTC2_TEST_FILTER`)
 * has them, since that is how a failure is looked at; `KTC2_TEST_DUMP=1` or `=0` says so directly.
 */
/**
 * `KTC2_TEST_STEPS`: what is done with each program, of `translate` (to C), `jvm` (compiled and
 * run on the JVM, what it prints being what the C must print) and `c` (built with gcc and run).
 * All three by default. A CI job that only needs the C (AddressSanitizer) or what the program
 * prints (MSVC) leaves the others out: the comparison is then made where both are there.
 */
/**
 * The categories of the suite, one for each folder under `tests/`, each run unless `KTC2_TEST_CATEGORIES` names the ones
 * to run (separated by commas):
 * - `integration`: whole programs (`tests/integration/`): what only a program shows (C interop, programs that must be
 *   refused, output that is Kotlin/Native's, standard input, the end of a program), and programs of several modules;
 * - `ktc2`: ktc2's own tests, written as Kotlin's common tests are (`tests/ktc2/<topic>/`, a group each);
 * - `stdlib`: the tests of the Kotlin standard library and of Kotlin/Native's runtime (`tests/stdlib/`, a group);
 * - `box`: the box tests of the Kotlin compiler (`tests/box/`);
 * - `modules`: the own tests of the libraries that are bundled modules (`tests/modules/<module>/<library>`, a group each).
 * The CI job runs `integration`, `ktc2` and `stdlib`.
 */
private val kCategories = System.getenv("KTC2_TEST_CATEGORIES")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
	?: setOf("integration", "ktc2", "stdlib", "box", "modules")

/**
 * `KTC2_TEST_NO_JVM`: the categories whose tests run in C only, not compared with the JVM (separated by commas). A file
 * of tests checks itself (its `main` fails when a test fails), so it needs the JVM only to be compared with it.
 */
private val kNoJvm = System.getenv("KTC2_TEST_NO_JVM")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()

private val kSteps = System.getenv("KTC2_TEST_STEPS")?.split(',')?.map { it.trim() }?.toSet() ?: setOf("translate", "jvm", "c")

private val kDumps = System.getenv("KTC2_TEST_DUMP")?.let { it != "0" } ?: (System.getenv("KTC2_TEST_FILTER") != null)

/** How many C compilers work on one program at once (`KTC2_TEST_JOBS`; 1: one compiler for all its files). */
/** `KTC2_TEST_UNITY=1`: the C of a program is compiled as one file, `ktc2_all.c`, by one compiler. */
private val kIsOneFile = System.getenv("KTC2_TEST_UNITY") == "1"

private val kCompileJobs = (System.getenv("KTC2_TEST_JOBS")?.toIntOrNull() ?: 4).coerceIn(1, 16)

/*
The parts of the suite: see [IntegrationPart]. Twelve is the most Gradle is asked for. Gradle
deals the classes out to its processes in the order of their names: with these names the
first ones, which are the ones that have programs when there are fewer processes than
classes, go to different processes.
*/
class IntegrationTest : IntegrationPart(0)
class IntegrationTest01 : IntegrationPart(1)
class IntegrationTest02 : IntegrationPart(2)
class IntegrationTest03 : IntegrationPart(3)
class IntegrationTest04 : IntegrationPart(4)
class IntegrationTest05 : IntegrationPart(5)
class IntegrationTest06 : IntegrationPart(6)
class IntegrationTest07 : IntegrationPart(7)
class IntegrationTest08 : IntegrationPart(8)
class IntegrationTest09 : IntegrationPart(9)
class IntegrationTest10 : IntegrationPart(10)
class IntegrationTest11 : IntegrationPart(11)

/**
 * Dual-run oracle: every program under `integration/` is compiled by ktc2 to C and, separately,
 * as ordinary Kotlin/JVM against the real standard library; both are executed and must print
 * the same text.
 *
 * The C compiler is `clang` (the owner, 2026-11-17: ktc2's first), or the `KTC2_CC` environment variable.
 *
 * The programs are independent, and most of the time of one is the Kotlin front end, which
 * works on one program at a time in a process. So the suite is cut in parts, one per class
 * (`IntegrationTest`, `IntegrationTest01`…), which Gradle runs in as many processes: part
 * [mShard] takes every program whose place in the sorted list is [mShard] modulo the number
 * of parts. Each part writes its counts and times to files of its own, which the Gradle task
 * puts together when all are done.
 */
abstract class IntegrationPart(private val mShard: Int) {

	/** One line per program of the last run: how long each step took. */
	private val kTimesFile = "build/integration/times.$mShard.txt"

	/** The counts of allocations and of reference counting of each program of this part. */
	private val kStatsFile = "build/integration/arc-stats.$mShard.txt"

	private val mCompiler = System.getenv("KTC2_CC") ?: "clang"

	/**
	 * The test functions `<Name>.skip` next to [inSource] leaves out, one a line with the reason after a colon
	 * (`name: why`, or `Class.name: why`). A line that begins with `msvc ` applies only when the C compiler
	 * targets MSVC's C library (MSVC, or clang on Windows): what differs there, as the last digit of `pow`.
	 */
	private fun skippedOf(inSource: File): Set<String> {
		val vFile = File(inSource.parentFile, inSource.nameWithoutExtension + ".skip").takeIf { it.isFile } ?: return emptySet()
		val vOnMsvc = com.bitsycore.ktc2.interop.targetsMsvc(mCompiler)
		return vFile.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
			.mapNotNull { vLine -> if (vLine.startsWith("msvc ")) vLine.removePrefix("msvc ").takeIf { vOnMsvc } else vLine }
			.map { it.substringBefore(':').trim() }.filter { it.isNotEmpty() }.toSet()
	}

	/** The thread option and the math library: needed on POSIX systems; on Windows neither exists for every compiler, nor is needed. */
	private val kSystemLibraries = if ("win" in System.getProperty("os.name").lowercase()) emptyList() else listOf("-pthread", "-lm")

	/** The name of the program being checked, as the Gradle task shows it: see [functionsFile]. */
	private var mCurrent = ""

	/** The category of the test being checked (see [kCategories]). */
	private var mCategory = ""

	/** A test of the suite named [inName], of [inCategory]: what [inBody] checks. */
	private fun named(inName: String, inCategory: String, inBody: () -> Unit): DynamicTest = DynamicTest.dynamicTest(inName) {
		mCurrent = inName
		mCategory = inCategory
		mNativeReference = false
		mHasTestFunctions = false
		mAllowsLeaks = false
		inBody()
	}

	/**
	 * Where the result of each test function of the program being checked goes, a line each (`ok Name` or
	 * `FAILED Name: reason`): the Gradle task shows them under the program (build.gradle.kts), by the same name.
	 */
	private fun functionsFile(): File = File("build/integration/functions/${mCurrent.replace(Regex("[^A-Za-z0-9._-]"), "_")}.txt")

	/**
	 * The milliseconds of the steps of the current program, for the Gradle task to show on its line and add up
	 * (build.gradle.kts): `kotlinToIr irToC cToExe run`, written once it has run.
	 */
	private fun stepsFile(): File = File("build/integration/steps/${mCurrent.replace(Regex("[^A-Za-z0-9._-]"), "_")}.txt")

	@TestFactory
	fun programs(): List<DynamicTest> {
		File(kStatsFile).delete()
		File(kTimesFile).delete()
		// How many this part runs: the Gradle task adds the parts up to show the progress of the run.
		val vCount = File("build/integration/count.$mShard.txt").apply { parentFile.mkdirs() }
		if (mShard >= kShards) {
			vCount.writeText("0")
			return emptyList()
		}
		val vAll = programList()
		// Every part has the whole list: the first to get here says how many the run has, before any program ends.
		File("build/integration/count.total.txt").writeText(vAll.size.toString())
		return vAll.filterIndexed { vIndex, _ -> vIndex % kShards == mShard }.also { vCount.writeText(it.size.toString()) }
	}

	/** True when [inSource] is one of what `KTC2_TEST_FILTER` asks for: parts of a path, separated by commas. */
	private fun selected(inSource: File): Boolean {
		val vFilter = System.getenv("KTC2_TEST_FILTER") ?: return true
		return vFilter.split(',').any { it.isNotEmpty() && it in inSource.invariantSeparatorsPath }
	}

	/**
	 * Every program of the run. The groups of tests come first, the heaviest first: the parts take the programs by their
	 * place in the list, so each part gets at most one of them, and gets it while its memory is fresh (a part that met
	 * kotlinx.coroutines' group and then the standard library's ran out of it, and took half an hour over one).
	 */
	private fun programList(): List<DynamicTest> = if ("all" in kCategories) allInOne() else
		((if ("modules" in kCategories) moduleTestList() else emptyList()) + commonTestList() + (if ("box" in kCategories) boxTestList() else emptyList()))
			.sortedBy { vGroup -> kHeavyGroups.indexOfFirst { it in vGroup.displayName }.let { if (it < 0) kHeavyGroups.size else it } } +
			(if ("integration" in kCategories) integrationList() + projectList() else emptyList())

	/** The groups of tests that take longest, the longest first. */
	private val kHeavyGroups = listOf("kotlinx-coroutines", "stdlib", "kotlinx-serialization-json-io", "box/coroutines", "atomicfu", "kotlinx-collections-immutable", "kotlinx-datetime", "kotlinx-serialization/")

	private fun integrationList(): List<DynamicTest> =
		File("tests/integration").walkTopDown()
			// A file in the directory of a module (tests/integration/projects/) is a part of that program (kProjects).
			.filter { it.isFile && it.extension == "kt" && !File(it.parentFile, "module.ktc2.toml").isFile }
			// KTC2_TEST_FILTER=ported/ runs only the programs whose path contains that text (several, separated by commas).
			.filter { vSource -> selected(vSource) }
			.sortedBy { it.path }
			.map { vSource -> named("integration/" + vSource.relativeTo(File("tests/integration")).invariantSeparatorsPath, "integration") { check(vSource) } }
			.toList()

	// ==================
	// MARK: Groups of tests
	// ==================

	/*
	The files of tests (classes with `@Test` functions that assert with `kotlin.test`, and no `main`) are compiled by
	directory, as `ktc2 test` compiles them: one program for all the files of a group, whose `main` is Kotlin/Native's test
	runner with the suites ktc2's compiler registers. The same files are compiled for the JVM with the library's
	kotlin-test and run there by tests/support/Ktc2JvmTestRunner.kt, on the list of tests the C program gives
	(`--ktest_list_tests`), and the two are compared test by test: each test must pass in C, pass on the JVM (unless
	its file is a test of Kotlin/Native's runtime the JVM differs from, `.native`), and print the same on both.

	What a file says next to it is said for the group, by file: `<Name>.skip` leaves tests out (`path::name`, see
	kTestExcludeProperty), `<Name>.pending` keeps a file of a library's tests out (it is still compiled, for what the
	others use of it), `<Name>.vary` the lines that differ on every run, `<Name>.jvm` options of the JVM compilation
	(of the whole group), `<Name>.cycles` that it leaves objects in a cycle: a run that leaks is run again by file
	(`--ktest_filter` of its suites, without compiling again), and only a file without `.cycles` that leaks fails.
	A run that crashes is run again by file in the same way, to name the file.
	*/

	/** A group of files of tests compiled as one program: see above. */
	private class TestGroup(
		/** The name the run shows: its category, then its directory there (`ktc2/objects`, `modules/kotlinx-io/core`). */
		val name: String,
		/** The directory of its files, which the run names them from. */
		val root: File,
		/** The name of its build directory. */
		val outName: String,
		/** The files of tests run, as they are in the repository. */
		val tests: List<File>,
		/** Files compiled with them on both sides whose tests are not run (pending, or not selected). */
		val helpers: List<File>,
	) {
		/** Sources of the C side only, and of the JVM side only. */
		var cExtra: List<File> = emptyList()
		/** The files of the bundled modules the tests are of, in C (on the JVM, their jars). */
		var cModules: List<File> = emptyList()
		var jvmExtra: List<File> = emptyList()
		/** Options of the JVM compilation, and the jars of the libraries for the JVM. */
		var jvmOptions: List<String> = emptyList()
		var jvmJars: String = ""
		/** The bundled modules the tests are of, for their settings (weak, cycles...). */
		var modules: List<com.bitsycore.ktc2.ModuleFile> = emptyList()
		/** A file compiled in place of one of [tests] or [helpers] (the lines a support answers taken out): the copy, by the original. */
		val copies = LinkedHashMap<File, File>()
		/** The other files a test of several files is written as (a box test's `// FILE:`), by the test: compiled with its copy. */
		val parts = LinkedHashMap<File, List<File>>()
	}

	/** What the tests of the standard library opt in to (its `commonTestOptIns`). */
	private val kLibraryOptIns = listOf("kotlin.ExperimentalUnsignedTypes", "kotlin.ExperimentalStdlibApi", "kotlin.io.encoding.ExperimentalEncodingApi", "kotlin.uuid.ExperimentalUuidApi", "kotlin.time.ExperimentalTime")

	/** What Kotlin/Native's runtime tests are compiled opted in to (tests/stdlib/nativeTest), given to every group of tests in C. */
	private val kNativeTestOptIns = listOf("kotlin.experimental.ExperimentalNativeApi", "kotlin.native.ObsoleteNativeApi",
		"kotlin.native.concurrent.ObsoleteWorkersApi", "kotlinx.cinterop.ExperimentalForeignApi", "kotlin.ExperimentalStdlibApi")

	/** The system the suite runs on, as `nativeTest-<system>` names it. */
	private val kSystem: String = System.getProperty("os.name").lowercase().let {
		when {
			it.startsWith("windows") -> "windows"
			it.startsWith("mac") -> "macos"
			else -> "linux"
		}
	}

	/**
	 * The helpers the compiler's test framework adds to a box test for a directive of its (`// CHECK_TYPE_WITH_EXACT`:
	 * `checkExactType`), from `tests/box/directives/<DIRECTIVE>.kt`: in the test's own file, since each file has a package
	 * of its own here.
	 */
	private fun directiveHelpers(inFile: File): String {
		val vDirectives = Regex("""(?m)^// ([A-Z_]+)\s*$""").findAll(inFile.readText()).map { it.groupValues[1] }.toSet()
		return vDirectives.mapNotNull { File("tests/box/directives/$it.kt").takeIf { vHelper -> vHelper.isFile }?.readText() }
			.joinToString("") { "\n$it" }
	}

	/** The markup of a diagnostic in a test of the compiler: `<!NAME!>`, `<!NAME(arguments)!>` and the closing `<!>`. */
	private val kDiagnosticMarkup = Regex("""<!>|<![A-Z_]+(\([^!]*\))?(, *[A-Z_]+(\([^!]*\))?)*!>""")

	/** A box test the compiler's own suite does not run on the JVM. */
	private val kIgnoredOnJvm = Regex("""(?m)^// (IGNORE_BACKEND(_K2)?|DONT_TARGET_EXACT_BACKEND): .*\bJVM(_IR)?\b""")

	/** What a box test opts in to (`// OPT_IN: kotlin.ExperimentalStdlibApi`). */
	private val kOptIn = Regex("""(?m)^// OPT_IN: (.*)$""")

	/** The back ends a box test is only for (`// TARGET_BACKEND: NATIVE`). */
	private val kTargetBackend = Regex("""(?m)^// TARGET_BACKEND: (.*)$""")

	/** True for a box test the JVM does not run: left out there, or meant only for back ends that are not the JVM. */
	private fun isNotForJvm(inText: String): Boolean {
		if (kIgnoredOnJvm.containsMatchIn(inText)) return true
		val vTargets = kTargetBackend.findAll(inText).map { it.groupValues[1] }.toList()
		return vTargets.isNotEmpty() && vTargets.none { Regex("""\bJVM(_IR)?\b""").containsMatchIn(it) }
	}

	/** Kotlin's hard keywords, which a part of a package name cannot be. */
	private val kKeywords = setOf("as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if", "in", "interface", "is",
		"null", "object", "package", "return", "super", "this", "throw", "true", "try", "typealias", "typeof", "val", "var", "when", "while")

	/** A declaration a file of tests leaves to the platform. */
	private val kExpect = Regex("(?m)^(internal |public )?expect .*$")

	/** The annotations of kotlin.test and the runner of the JVM side. */
	private val kJvmTestSupport = listOf(File("tests/support/KotlinTestAnnotations.kt"), File("tests/support/Ktc2JvmTestRunner.kt"))

	/** The JVM jar of kotlin-test (the module's `jvm`). */
	private val kKotlinTestJar: String get() = System.getProperty("ktc2.jvmModule.kotlin-test", "")

	/** A file next to [inSource] with the same name and the extension [inExtension]. */
	private fun beside(inSource: File, inExtension: String): File = File(inSource.parentFile, inSource.nameWithoutExtension + ".$inExtension")

	/** The lines of [inFile] that are not comments, trimmed; none when there is no such file. */
	private fun settingLines(inFile: File): List<String> =
		if (!inFile.isFile) emptyList() else inFile.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }

	/** [inFiles], each a test when [selected], a helper otherwise; null when none is selected. */
	private fun split(inFiles: List<File>, inPending: (File) -> Boolean = { false }): Pair<List<File>, List<File>>? {
		val (vTests, vHelpers) = inFiles.partition { selected(it) && !inPending(it) }
		return if (vTests.isEmpty()) null else vTests to vHelpers
	}

	/**
	 * The groups of the categories `stdlib` and `ktc2`: the tests of the standard library and of Kotlin/Native's runtime
	 * (`tests/stdlib/`), with the helpers of `tests/stdlib/support` (the common part for both sides, and each side's answers
	 * to what the library's tests leave to the platform), and ktc2's own tests, a group for each topic (`tests/ktc2/<topic>/`).
	 */
	private fun commonTestList(): List<DynamicTest> =
		commonGroups().map { vGroup -> named(vGroup.name, vGroup.name.substringBefore('/')) { checkGroup(vGroup) } }

	/** The groups of [commonTestList]. */
	private fun commonGroups(): List<TestGroup> {
		fun files(inDirectory: String) = File(inDirectory).listFiles { vFile -> vFile.isFile && vFile.extension == "kt" }?.sortedBy { it.name } ?: emptyList()
		val vGroups = ArrayList<TestGroup>()
		if ("stdlib" in kCategories || "all" in kCategories) split(files("tests/stdlib"))?.let { (vTests, vHelpers) ->
			val vGroup = TestGroup("stdlib", File("tests/stdlib"), "tests-stdlib", vTests, vHelpers + files("tests/stdlib/support/common"))
			// Kotlin/Native's own runtime tests that the JVM cannot compile (`kotlin.native` APIs): in C only, decided by their
			// own assertions (a path with `/nativeTest/`).
			vGroup.cExtra = files("tests/stdlib/support/ktc2") + files("tests/stdlib/nativeTest")
			vGroup.jvmExtra = files("tests/stdlib/support/jvm")
			// The library's tests are of its own module: they opt in to what it calls experimental, and see what it keeps internal.
			vGroup.jvmOptions = kLibraryOptIns.map { "-opt-in=$it" } + (vTests + vHelpers).flatMap { settingLines(beside(it, "jvm")) }.distinct() +
				"-Xmulti-platform" + "-Xfriend-paths=${K2Frontend.userClasspath().split(File.pathSeparator).first()}"
			// A file that leaves something to the platform (`expect`) is compiled without those lines: tests/stdlib/support answers them for each side.
			for (vFile in vTests + vHelpers) {
				val vText = vFile.readText()
				if (kExpect.containsMatchIn(vText)) {
					vGroup.copies[vFile] = File("build/testmain/stdlib/${vFile.name}").apply { writeCopy(this, vText.replace(kExpect, "// (answered in tests/stdlib/support)")) }
				}
			}
			vGroups += vGroup
		}
		if ("ktc2" in kCategories || "all" in kCategories) {
			for (vTopic in File("tests/ktc2").listFiles { vFile -> vFile.isDirectory }?.sortedBy { it.name } ?: emptyList()) {
				split(files(vTopic.path))?.let { (vTests, vHelpers) -> vGroups += TestGroup("ktc2/${vTopic.name}", vTopic, "ktc2-${vTopic.name}", vTests, vHelpers) }
			}
		}
		return vGroups
	}

	// ==================
	// MARK: Box tests
	// ==================

	/**
	 * The tests of the Kotlin compiler (`compiler/testData/codegen/box`), which every back end of
	 * Kotlin runs, Kotlin/Native's included: each file has a `fun box(): String` that returns "OK".
	 * They are under `tests/box/`, as they are, with the helpers they import under
	 * `tests/box/helpers/` (`import helpers.*`). The suite writes a `main` that prints what `box()`
	 * returns and fails otherwise, and runs it in C and on the JVM.
	 */
	private fun boxTestList(): List<DynamicTest> {
		val vRoot = File("tests/box")
		val vHelpers = File(vRoot, "helpers").listFiles { vFile -> vFile.extension == "kt" }?.sortedBy { it.name } ?: emptyList()
		// tests/box/pending holds those that do not pass yet (tests/README.md).
		val vFolders = vRoot.walkTopDown().onEnter { it.name != "pending" && it.name != "helpers" && it.name != "directives" }.filter { it.isDirectory }
			.filter { vFolder -> vFolder.listFiles { vFile -> vFile.isFile && vFile.extension == "kt" }?.isNotEmpty() == true }.sortedBy { it.path }.toList()
		val vGroups = ArrayList<TestGroup>()
		for (vFolder in vFolders) {
			val vFiles = vFolder.listFiles { vFile -> vFile.isFile && vFile.extension == "kt" }!!.sortedBy { it.name }
			val (vAllTests, vOthers) = split(vFiles) ?: continue
			// A test the compiler's own suite leaves out on the JVM (`// IGNORE_BACKEND: JVM`, what the JVM's front end refuses)
			// is compiled in C only, decided by its own `box()`, as Kotlin/Native's runtime tests are.
			val (vCOnly, vTests) = vAllTests.partition { isNotForJvm(it.readText()) }
			val vRelative = vFolder.relativeTo(vRoot).invariantSeparatorsPath
			val vGroup = TestGroup("box/$vRelative", vFolder, "box-" + vRelative.replace('/', '-'), vTests, vOthers + vHelpers)
			// Each file in a package of its own (they all declare `box()`), with a test that calls it: as its `main` did.
			for (vFile in vAllTests + vOthers) {
				val vPackage = "boxtest." + (vRelative + "/" + vFile.nameWithoutExtension).split('/', '-', '.').joinToString(".") { vPart ->
					vPart.replace(Regex("[^A-Za-z0-9_]"), "_").let { if (it.first().isDigit()) "_$it" else it }.lowercase().let { if (it in kKeywords) "${it}_" else it }
				}
				// What the compiler's own tests put for each back end: the JVM's annotation, which common code accepts too.
				// Its diagnostics' markup (`<!DEBUG_INFO_EXPRESSION_TYPE("T")!>x<!>`) left out, as the compiler's test framework does.
				val vWhole = vFile.readText().replace("OPTIONAL_JVM_INLINE_ANNOTATION", "@kotlin.jvm.JvmInline").replace(kDiagnosticMarkup, "")
				// What the test opts in to (`// OPT_IN: kotlin.contracts.ExperimentalContracts`), for each of its files.
				// `kotlin.RequiresOptIn` is the compiler's old switch that allows the annotation itself, not a marker.
				val vOptIns = kOptIn.findAll(vWhole).map { it.groupValues[1].trim() }.filter { it != "kotlin.RequiresOptIn" }.map { "$it::class" }.toList()
				// A test of several files (`// FILE: lib.kt`) is written as those files, in a directory of its own; the one
				// that declares `box()` gets the test, and the helpers of the test's directives.
				val vParts = filesOfTest(vWhole)?.takeIf { it.size > 1 } ?: listOf(vFile.name to vWhole)
				val vBoxPart = vParts.indexOfLast { Regex("""(?m)^fun box\(""").containsMatchIn(it.second) }.coerceAtLeast(0)
				val vDirectory = if (vParts.size == 1) "build/testmain/box/$vRelative" else "build/testmain/box/$vRelative/${vFile.nameWithoutExtension}"
				val vWritten = vParts.mapIndexed { vIndex, (vName, vPartText) ->
					val vText = if (vIndex == vBoxPart) vPartText + directiveHelpers(vFile) else vPartText
					var vCopy = inPackage(vText, vPackage, vParts.filterIndexed { vOther, _ -> vOther != vIndex }.map { it.second })
					if (vIndex == vBoxPart) vCopy += "\n@kotlin.test.Test\nfun boxTest() {\n\tval vResult = box()\n\tprintln(vResult)\n" +
						"\tif (vResult != \"OK\") throw IllegalStateException(\"box() returned \" + vResult)\n}\n"
					if (vOptIns.isNotEmpty()) vCopy = "@file:OptIn(${vOptIns.joinToString()})\n" + vCopy
					// Compiled in C only, as Kotlin/Native compiles every file: with `kotlin.native.*` imported (`@EagerInitialization`).
					if (vFile in vCOnly) {
						val vAt = Regex("""(?m)^package .*$""").find(vCopy)?.range?.last ?: -1
						if (vAt >= 0) vCopy = vCopy.substring(0, vAt + 1) + "\nimport kotlin.native.*" + vCopy.substring(vAt + 1)
					}
					File("$vDirectory/$vName").apply { writeCopy(this, vCopy) }
				}
				vGroup.copies[vFile] = vWritten[vBoxPart]
				if (vWritten.size > 1) vGroup.parts[vFile] = vWritten.filterIndexed { vIndex, _ -> vIndex != vBoxPart }
			}
			vGroup.cExtra = vCOnly.flatMap { listOf(vGroup.copies.getValue(it)) + vGroup.parts[it].orEmpty() }
			vGroups += vGroup
		}
		return vGroups.map { vGroup -> named(vGroup.name, "box") { checkGroup(vGroup) } }
	}

	/**
	 * The files of a box test of several files (`// FILE: lib.kt`, under `// MODULE: lib` or not), as name and text, in
	 * order; null for a test of one file. Code before the first `// FILE:` of a module is a file named after the module;
	 * the modules are compiled as one program. A name met twice (the same file in two modules) gets its index before it.
	 */
	private fun filesOfTest(inText: String): List<Pair<String, String>>? {
		val vMarker = Regex("""^// (FILE|MODULE): *([^\s(]+).*$""")
		val vLines = inText.lines()
		if (vLines.none { vMarker.matches(it) }) return null
		val vParts = ArrayList<Pair<String, StringBuilder>>()
		var vModule = "main"
		var vCurrent = StringBuilder().also { vParts += "$vModule.kt" to it }
		for (vLine in vLines) {
			val vMatch = vMarker.matchEntire(vLine)
			when (vMatch?.groupValues?.get(1)) {
				"MODULE" -> {
					vModule = vMatch.groupValues[2].replace(Regex("[^A-Za-z0-9_]"), "_")
					vCurrent = StringBuilder().also { vParts += "$vModule.kt" to it }
				}
				"FILE" -> vCurrent = StringBuilder().also { vParts += vMatch.groupValues[2].substringAfterLast('/') to it }
				else -> vCurrent.appendLine(vLine)
			}
		}
		// A part of comments and blank lines only (the directives before the first file) is no file.
		val vCode = vParts.filter { (_, vText) -> vText.lines().any { vLine -> vLine.isNotBlank() && !vLine.trim().startsWith("//") } }
		val vSeen = HashSet<String>()
		return vCode.mapIndexed { vIndex, (vName, vText) -> (if (vSeen.add(vName)) vName else "${vIndex}_$vName") to vText.toString() }
	}

	/**
	 * Writes [inText] to the copy [inFile] of a test, unless it already holds it. Every process of the suite collects the
	 * groups and writes the same copies while others compile them: a file emptied to be written again was once read cut
	 * short. A new text goes to a file of its own first, then takes the copy's place at once.
	 */
	private fun writeCopy(inFile: File, inText: String) {
		inFile.parentFile.mkdirs()
		val vTemporary = File(inFile.parentFile, "${inFile.name}.${ProcessHandle.current().pid()}.tmp")
		repeat(40) {
			if (inFile.isFile && runCatching { inFile.readText() }.getOrNull() == inText) return
			try {
				vTemporary.writeText(inText)
				java.nio.file.Files.move(vTemporary.toPath(), inFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
				return
			} catch (vBusy: java.io.IOException) {
				// Windows refuses to replace a file another process is replacing or reading: that one may write the same text.
				vTemporary.delete()
				Thread.sleep(50)
			}
		}
		error("could not write ${inFile.path}")
	}

	/**
	 * [inText] in the package [inPackage], put after the comments and `@file:` annotations at its top; a file that has a
	 * package of its own keeps it (it may name its own declarations by it: `a.b.BatchInfo1::class`).
	 */
	private fun inPackage(inText: String, inPackage: String, inSiblings: List<String> = emptyList()): String {
		val vLines = inText.lines().toMutableList()
		// A file of its own package (`package test`, which several files of a folder share) goes under [inPackage] too,
		// and so do its imports of what it or the other files of its test declare (`import test.A`, or `import Game.*`
		// without a package).
		fun packageOf(inFile: String): String? = inFile.lines().firstOrNull { it.startsWith("package ") }?.removePrefix("package ")?.trim()?.removeSuffix(";")
		val vOwn = vLines.indexOfFirst { it.startsWith("package ") }
		val vOwnPackage = packageOf(inText)
		val vFullPackage = if (vOwnPackage != null) "$inPackage.$vOwnPackage" else inPackage
		val vByPackage = (listOf(inText) + inSiblings).groupBy { packageOf(it) }
		fun classesOf(inPackageName: String?) = vByPackage[inPackageName].orEmpty()
			.flatMap { vFile -> Regex("""(?m)^(?:[a-z]+ )*(?:class|object|interface) +(\w+)""").findAll(vFile).map { it.groupValues[1] } }.toSet()
		fun membersOf(inPackageName: String?) = vByPackage[inPackageName].orEmpty()
			.flatMap { vFile -> Regex("""(?m)^\s*(?:[a-z]+ )*(?:fun|val|var) +(\w+)""").findAll(vFile).map { it.groupValues[1] } }.toSet()
		val vPackages = vByPackage.keys.filterNotNull().sortedByDescending { it.length }
		val vDeclared = classesOf(null)
		for ((vIndex, vLine) in vLines.withIndex()) {
			if (!vLine.startsWith("import ")) continue
			val vPath = vLine.removePrefix("import ").trim()
			vLines[vIndex] = when {
				vPackages.any { vPath.startsWith("$it.") } -> "import $inPackage.$vPath"
				vPath.substringBefore('.') in vDeclared -> "import $inPackage.$vPath"
				else -> vLine
			}
		}
		if (vOwn >= 0) vLines[vOwn] = "package $vFullPackage"
		// Classes, functions and properties named with their package (`a.b.Batch::class`, `Foo.bar()`): under the new one.
		// Unless the package declares something of its own name (`val foo` in package `foo`), which `foo.a` then means, or
		// the file has a variable of the name of another file's package (`val a` and `package a`).
		val vQualified = vPackages.mapNotNull { vPackage ->
			val vFirst = Regex.escape(vPackage.substringBefore('.'))
			if (vPackage != vOwnPackage && Regex("""\b(?:val|var)\s+$vFirst\b|[(,]\s*$vFirst\s*:""").containsMatchIn(inText)) return@mapNotNull null
			val vClasses = classesOf(vPackage)
			val vMembers = membersOf(vPackage)
			val vNamed = if (vPackage in vMembers || vPackage in vClasses) vClasses else vClasses + vMembers
			if (vNamed.isEmpty()) null else Regex("""(?<![\w.])${Regex.escape(vPackage)}\.(?=(?:${vNamed.joinToString("|")})\b)""") to "$inPackage.$vPackage."
		}
		for ((vIndex, vLine) in vLines.withIndex()) {
			if (vIndex == vOwn || vLine.startsWith("import ")) continue
			vLines[vIndex] = vQualified.fold(vLine) { vText, (vRegex, vNew) -> vText.replace(vRegex, vNew) }
		}
		if (vOwn >= 0) return vLines.joinToString("\n")
		var vInComment = false
		var vInsert = vLines.size
		for ((vIndex, vLine) in vLines.withIndex()) {
			val vText = vLine.trim()
			if (vInComment) {
				if ("*/" in vText) vInComment = false
				continue
			}
			if (vText.startsWith("/*")) {
				vInComment = "*/" !in vText
				continue
			}
			if (vText.isEmpty() || vText.startsWith("//") || vText.startsWith("@file:")) continue
			vInsert = vIndex
			break
		}
		vLines.add(vInsert, "package $inPackage\n")
		return vLines.joinToString("\n")
	}

	// ==================
	// MARK: Tests of a bundled module's library
	// ==================

	/**
	 * The tests of a library that is a bundled module, under `tests/modules/<module>/<library>/` as its repository has them
	 * at the version the module compiles: `commonTest/` and `concurrentTest/` (common to the JVM and Native), a group, and
	 * the helpers of each platform (`nativeTest/`, `jvmTest/`). In C with the module's sources and `nativeTest`, on the
	 * JVM with the library's jars, which it sees the internals of as a test of the library does, and `jvmTest`.
	 * [kModuleTests] names the modules that have such tests.
	 */
	private val kModuleTests = listOf("kotlinx-io", "kotlinx-collections-immutable", "atomicfu", "kotlinx-datetime", "kotlinx-serialization", "kotlinx-serialization-json-io", "kotlinx-serialization-cbor", "kotlinx-serialization-protobuf", "kotlinx-serialization-properties", "kotlinx-coroutines", "kotlinx-coroutines-test")

	private fun moduleTestList(): List<DynamicTest> =
		moduleGroups().map { vGroup ->
			named(vGroup.name, "modules") {
				withModules(vGroup)
				checkGroup(vGroup)
			}
		}

	/** The groups of [moduleTestList], their modules not yet taken (see [withModules]). */
	private fun moduleGroups(): List<TestGroup> {
		val vGroups = ArrayList<TestGroup>()
		for (vModule in kModuleTests) {
			val vRoots = File("tests/modules/$vModule").listFiles { vFile -> vFile.isDirectory }?.sortedBy { it.name } ?: continue
			for (vRoot in vRoots) {
				fun sources(inSet: String) = File(vRoot, inSet).walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }.toList()
				val vCommon = sources("commonTest") + sources("concurrentTest")
				if (vCommon.isEmpty()) continue
				// `<Name>.pending` next to a file of a library's tests: it does not pass yet, for the reason written in it.
				val (vTests, vHelpers) = split(vCommon) { beside(it, "pending").isFile } ?: continue
				val vGroup = TestGroup("modules/$vModule/${vRoot.name}", vRoot, "lib-$vModule-${vRoot.name}", vTests, vHelpers)
				// `nativeTest-<system>` (`windows`, `linux`, `macos`, several joined by `-`): the tests of a library's source set of
				// those systems (kotlinx-datetime's `windows/test`), compiled on them only, as `files.txt` lines of a system are.
				val vSystemTests = vRoot.listFiles { vFile -> vFile.isDirectory && vFile.name.startsWith("nativeTest-") }
					?.filter { kSystem in it.name.removePrefix("nativeTest-").split('-') }?.sortedBy { it.name }?.flatMap { sources(it.name) } ?: emptyList()
				vGroup.cExtra = sources("nativeTest") + sources("nativeCommonTest") + vSystemTests
				vGroup.jvmExtra = sources("jvmTest")
				vGroups += vGroup
			}
		}
		return vGroups
	}

	/** [inGroup] given the bundled module it tests, with those it depends on: in C their files, on the JVM their jars. */
	private fun withModules(inGroup: TestGroup) {
		val vModuleName = inGroup.name.split('/')[1]
		// The module as ktc2 takes it (its own files, and its library's sources fetched into the cache), with the bundled
		// modules it depends on (kotlinx-datetime on kotlinx-serialization), and their jars on the JVM.
		val vModules = bundledWithDependencies(vModuleName, File("build/integration/${inGroup.outName}"))
		inGroup.modules = vModules
		inGroup.cModules = filesOfModules(vModules)
		inGroup.jvmJars = vModules.mapNotNull { System.getProperty("ktc2.jvmModule.${it.name}")?.takeIf { vJar -> vJar.isNotEmpty() } }.joinToString(File.pathSeparator)
		inGroup.jvmOptions = listOf(
			// kotlin.test's annotations (the suite's, compiled with the tests) are common too: the common tests use them.
			"-Xmulti-platform", "-Xcommon-sources=" + (inGroup.tests + inGroup.helpers + kJvmTestSupport.first()).joinToString(",") { it.path },
			"-Xfriend-paths=" + System.getProperty("ktc2.jvmModule.$vModuleName", "").split(File.pathSeparator).joinToString(","),
		) + vModules.first().optIn.map { "-opt-in=$it" }
	}

	/**
	 * `KTC2_TEST_CATEGORIES=all`: every file of tests of the categories `ktc2`, `stdlib` and `modules` as one program, with
	 * every bundled module those use, run in C only (the JVM side would need every library's jars in one compilation).
	 * What each file says next to it holds as in its own group. A check of what a program of everything costs and does.
	 */
	private fun allInOne(): List<DynamicTest> = listOf(named("all", "all") {
		// The tests of kotlinx-serialization-json-io are those of kotlinx-serialization at another version, in the same
		// packages: they cannot be in one program with them. Its module is (the modules below are every module tested).
		val vModuleGroups = moduleGroups()
		val vGroups = commonGroups() + vModuleGroups.filter { !it.name.startsWith("modules/kotlinx-serialization-json-io/") }
		val vAll = TestGroup("all", File("tests"), "all-in-one", vGroups.flatMap { it.tests }, vGroups.flatMap { it.helpers })
		vAll.cExtra = vGroups.flatMap { it.cExtra }
		// Each module once, with those it depends on, in this program's directory.
		vAll.modules = vModuleGroups.map { it.name.split('/')[1] }.distinct()
			.flatMap { bundledWithDependencies(it, File("build/integration/${vAll.outName}")) }.distinctBy { it.name }
		vAll.cModules = filesOfModules(vAll.modules)
		vGroups.forEach { vAll.copies.putAll(it.copies) }
		vGroups.forEach { vAll.parts.putAll(it.parts) }
		checkGroup(vAll)
	})

	/**
	 * The bundled module [inName] as ktc2 takes it (copied into [inOutDir], its library's sources from the cache), then the
	 * bundled modules it depends on, each once.
	 */
	private fun bundledWithDependencies(inName: String, inOutDir: File): List<com.bitsycore.ktc2.ModuleFile> = said {
		bundledModules(inName, inOutDir)
	}

	/** The files of the bundled modules [inModules], fetched when they are not yet; what ktc2 said when one could not be had. */
	private fun filesOfModules(inModules: List<com.bitsycore.ktc2.ModuleFile>): List<File> = said {
		inModules.flatMap { vModule -> com.bitsycore.ktc2.filesOf(vModule) ?: fail("module '${vModule.name}' could not be had") }
	}

	/** Runs [inBlock], adding what ktc2 wrote on the standard error meanwhile to a failure of it (a fetch that failed says why there). */
	private fun <T> said(inBlock: () -> T): T {
		val vSaved = System.err
		val vCaptured = java.io.ByteArrayOutputStream()
		System.setErr(java.io.PrintStream(vCaptured, true, "UTF-8"))
		try {
			return inBlock()
		} catch (vError: AssertionError) {
			throw AssertionError((vError.message ?: "") + "\n" + vCaptured.toString("UTF-8").trim(), vError)
		} finally {
			System.setErr(vSaved)
			vSaved.print(vCaptured.toString("UTF-8"))
		}
	}

	private fun bundledModules(inName: String, inOutDir: File): List<com.bitsycore.ktc2.ModuleFile> {
		val vResult = LinkedHashMap<String, com.bitsycore.ktc2.ModuleFile>()
		fun add(inModule: String) {
			if (inModule in vResult) return
			val vModuleFile = com.bitsycore.ktc2.bundledModule(inModule, inOutDir) ?: fail("no bundled module '$inModule'")
			vResult[inModule] = vModuleFile
			vModuleFile.dependencies.forEach { add(it) }
		}
		add(inName)
		return vResult.values.toList()
	}

	/** The result of one test in an output of the runner: passed or not, and what it printed meanwhile. */
	private class TestOutcome(val passed: Boolean, val lines: List<String>)

	/**
	 * The tests of an output of Kotlin/Native's runner with its GTest logger (or of Ktc2JvmTestRunner.kt), by name: each
	 * test's lines are those between its `[ RUN      ]` line and its `[       OK ]` or `[  FAILED  ]` line.
	 */
	private fun outcomesOf(inOutput: String): LinkedHashMap<String, TestOutcome> {
		val vOutcomes = LinkedHashMap<String, TestOutcome>()
		var vCurrent: String? = null
		val vLines = ArrayList<String>()
		for (vLine in inOutput.lines()) {
			when {
				vLine.startsWith("[ RUN      ] ") -> {
					vCurrent = vLine.removePrefix("[ RUN      ] ")
					vLines.clear()
				}
				vCurrent != null && (vLine.startsWith("[       OK ] $vCurrent (") || vLine.startsWith("[  FAILED  ] $vCurrent (")) -> {
					vOutcomes[vCurrent] = TestOutcome(vLine.startsWith("[       OK ]"), vLines.toList())
					vCurrent = null
				}
				vCurrent != null -> vLines += vLine
			}
		}
		return vOutcomes
	}

	/** The suites of each file of the program in [inOutDir] (`tests.txt`, written by ktc2): the file, by the suite's name. */
	private fun suiteFiles(inOutDir: File): Map<String, String> =
		File(inOutDir, com.bitsycore.ktc2.frontend.kTestSuitesFile).readLines().filter { '\t' in it }.associate { it.substringBefore('\t') to it.substringAfter('\t') }

	/** The `--ktest_filter` that runs the suites of [inSuites] only. */
	private fun filterOf(inSuites: Collection<String>): String = "--ktest_filter=" + inSuites.joinToString(":") { "$it.*" }

	/** Compiles the group [inGroup] as one program of tests, runs it in C and on the JVM, and compares them test by test. */
	private fun checkGroup(inGroup: TestGroup) {
		mHasTestFunctions = true
		mInput = null
		mWarnings = emptyList()
		val vOutDir = File("build/integration/${inGroup.outName}").apply { if (inGroup.modules.isEmpty()) deleteRecursively() }
		File(vOutDir, "c").deleteRecursively()
		File(vOutDir, "obj").deleteRecursively()
		fun compiled(inFile: File): File = inGroup.copies[inFile] ?: inFile
		// The original of each file compiled, by its path as ktc2 writes it in tests.txt.
		val vOriginals = (inGroup.tests + inGroup.helpers).associateBy { compiled(it).absoluteFile.normalize().invariantSeparatorsPath }
		// What is left out: the tests each `.skip` names, and every test of a helper.
		// A file compiled in C only may be a copy (a box test's): its `.skip` is beside the file it was made from.
		val vSourceOfCopy = inGroup.copies.entries.associate { it.value to it.key }
		val vExcluded = (inGroup.tests + inGroup.cExtra).flatMap { vFile -> skippedOf(vSourceOfCopy[vFile] ?: vFile).map { "${compiled(vFile).invariantSeparatorsPath}::$it" } } +
			inGroup.helpers.map { "${compiled(it).invariantSeparatorsPath}::*" }
		// The original of a path of tests.txt: a file of a Native source set is compiled from ktc2's copy under `gen/native/`.
		fun originalOf(inPath: String): File = vOriginals[inPath] ?: File(inPath.substringAfter("/gen/native/", inPath))
		val vVarying = inGroup.tests.flatMap { settingLines(beside(it, "vary")) }.distinct()
		val vSources = (inGroup.tests + inGroup.helpers).flatMap { listOf(compiled(it)) + inGroup.parts[it].orEmpty() }
		val vKotlinTestModules = bundledWithDependencies("kotlin-test", vOutDir)
		val vKotlinTest = filesOfModules(vKotlinTestModules)
		val vModules = inGroup.modules + vKotlinTestModules
		System.setProperty("ktc2.weak", vModules.flatMap { it.weak }.joinToString("\n"))
		System.setProperty("ktc2.acyclic", vModules.flatMap { it.acyclic }.joinToString("\n"))
		System.setProperty("ktc2.cycles", vModules.flatMap { it.cycles }.joinToString("\n"))
		System.setProperty("ktc2.rings", vModules.flatMap { it.rings }.joinToString("\n"))
		System.setProperty("ktc2.moduleOptIn", (vModules.flatMap { it.optIn } + kNativeTestOptIns).distinct().joinToString("\n"))
		System.setProperty(com.bitsycore.ktc2.frontend.kTestModeProperty, "true")
		System.setProperty(com.bitsycore.ktc2.frontend.kTestExcludeProperty, vExcluded.joinToString("\n"))
		System.setProperty("ktc2.main", com.bitsycore.ktc2.frontend.kTestEntryPoint)
		// The program's own files are the tests and the C side's helpers: the modules' (kotlin-test's among them) go with the library.
		mOwnSources = vSources + inGroup.cExtra
		val vTimes = ArrayList<String>()
		var vSince = System.nanoTime()
		fun lap(inWhat: String) {
			val vNow = System.nanoTime()
			vTimes += "$inWhat=${(vNow - vSince) / 1000000}"
			vSince = vNow
		}
		val vExe: File
		val vTranslated: Long
		val vKotlinToIr: Long
		val vCompiled: Long
		try {
			K2Frontend.lastFrontEndNanos = 0
			assertTrue(translate(vSources + inGroup.cExtra + inGroup.cModules + vKotlinTest, vOutDir), "ktc2 failed on ${inGroup.name}")
			lap("translate")
			vTranslated = vTimes.last().substringAfter('=').toLong()
			vKotlinToIr = (K2Frontend.lastFrontEndNanos / 1_000_000).coerceAtMost(vTranslated)
			// For tools/asan_all.sh and tools/msvc_all.sh, which build the C again (a job that only translates): a program of
			// tests checks itself, and may leave cycles.
			File(vOutDir, "self-checking").writeText("")
			if (suiteFiles(vOutDir).values.any { vPath -> beside(originalOf(vPath), "cycles").isFile }) File(vOutDir, "cycles-allowed").writeText("")
			if ("c" !in kSteps) return
			vExe = compileC(vOutDir)
			lap("cCompile")
			vCompiled = vTimes.last().substringAfter('=').toLong()
		} finally {
			mOwnSources = null
			listOf("ktc2.weak", "ktc2.acyclic", "ktc2.cycles", "ktc2.rings", "ktc2.moduleOptIn", "ktc2.main",
				com.bitsycore.ktc2.frontend.kTestModeProperty, com.bitsycore.ktc2.frontend.kTestExcludeProperty).forEach { System.clearProperty(it) }
		}
		val vSuiteFiles = suiteFiles(vOutDir).mapValues { (_, vPath) -> originalOf(vPath) }
		fun fileOfTest(inTest: String): File? = vSuiteFiles[inTest.substringBeforeLast('.')]

		// The run in C: each leak or crash looked at by file when it happens.
		// Leaks are looked at here, by file, not by [run].
		mAllowsLeaks = true
		// The program of every test (`all`) runs as long as all their groups do.
		val vOutput = run(listOf(vExe.absolutePath), File("."), if (mCategory == "all") 3600L else kTimeoutSeconds, inAllowsFailure = true)
		lap("cRun")
		val vExit = mLastExit
		val vErrors = mLastErrors
		val vC = outcomesOf(vOutput)
		val vEnded = vOutput.contains("[==========] ") && vOutput.lines().any { it.startsWith("[  PASSED  ] ") }
		val vProblems = ArrayList<String>()
		val vByFile = vSuiteFiles.entries.groupBy({ it.value }, { it.key })
		if (!vEnded || (vExit != 0 && vExit != 1)) {
			// It crashed: each file again by itself, to say which.
			for ((vFile, vSuites) in vByFile) {
				run(listOf(vExe.absolutePath, filterOf(vSuites)), File("."), inAllowsFailure = true)
				if (mLastExit != 0 && mLastExit != 1) vProblems += "${vFile.path}: exit $mLastExit\n${mLastErrors.lines().take(10).joinToString("\n")}"
			}
			if (vProblems.isEmpty()) vProblems += "the program of tests ended with $vExit\n${vErrors.lines().take(20).joinToString("\n")}"
		} else if (vErrors.lines().any { it.startsWith("ktc2: leak") }) {
			// Objects left at the end: each file without a `.cycles` again by itself, to say which leaves them.
			for ((vFile, vSuites) in vByFile) {
				if (beside(vFile, "cycles").isFile) continue
				run(listOf(vExe.absolutePath, filterOf(vSuites)), File("."), inAllowsFailure = true)
				val vLeaks = mLastErrors.lines().filter { it.startsWith("ktc2: leak") }
				if (vLeaks.isNotEmpty()) vProblems += "${vFile.path} leaked:\n${vLeaks.take(10).joinToString("\n")}"
			}
		}
		mAllowsLeaks = false

		// The JVM: the same tests, the list of the C program, compared test by test.
		val vJvm: Map<String, TestOutcome>? = if ("jvm" !in kSteps || mCategory in kNoJvm || mCategory == "all") null else {
			val vList = File(vOutDir, "tests-list.txt")
			vList.writeText(run(listOf(vExe.absolutePath, "--ktest_list_tests"), File(".")))
			val vJvmDir = File(vOutDir, "jvm").apply { deleteRecursively() }
			val vClasspath = listOf(K2Frontend.userClasspath(), kKotlinTestJar, inGroup.jvmJars).filter { it.isNotEmpty() }.joinToString(File.pathSeparator)
			assertTrue(K2Frontend.compileJvm(vSources + inGroup.jvmExtra + kJvmTestSupport, vJvmDir, inGroup.jvmOptions + listOf("-classpath", vClasspath)), "kotlinc failed on ${inGroup.name}")
			lap("jvmCompile")
			val vJava = File(System.getProperty("java.home"), "bin/java").path
			val vOut = run(listOf(vJava, "-Dstdout.encoding=UTF-8", "-Duser.language=en", "-Duser.country=US", "-cp", vJvmDir.path + File.pathSeparator + vClasspath, "ktc2.suite.Ktc2JvmTestRunnerKt", vList.path), File("."), inAllowsFailure = true)
			lap("jvmRun")
			File(vOutDir, "jvm.out").writeText(vOut)
			outcomesOf(vOut)
		}

		// Test by test: passed in C, passed on the JVM (or failed there where its file is of Native's runtime), the same printed.
		fun printed(inLines: List<String>): List<String> = inLines.map { kotlinNames(it) }.filter { vLine -> vVarying.none { varies(vLine, it) } }
		val vResults = ArrayList<String>()
		val vFailedByFile = LinkedHashMap<File?, MutableList<String>>()
		// The tests of the C side's own files (a library's `nativeTest`, as Kotlin/Native's, compiled from a copy under `gen/native`;
		// any file the group compiles in C only, a box test left out on the JVM): no JVM side, their own assertions decide.
		val vCOnly = inGroup.cExtra.map { it.absoluteFile.normalize().invariantSeparatorsPath }.toSet()
		fun isNativeOnly(inFile: File?): Boolean = inFile != null && (inFile.invariantSeparatorsPath.let { "/nativeTest/" in it || "/nativeCommonTest/" in it } ||
			inFile.absoluteFile.normalize().invariantSeparatorsPath in vCOnly)
		for ((vName, vOutcome) in vC) {
			val vFile = fileOfTest(vName)
			val vOnJvm = vJvm?.get(vName)?.takeIf { !isNativeOnly(vFile) }
			val vReason = when {
				!vOutcome.passed -> "failed in C"
				vJvm != null && vOnJvm == null && !isNativeOnly(vFile) -> "not run on the JVM"
				vOnJvm != null && !vOnJvm.passed && !(vFile != null && beside(vFile, "native").isFile) -> "failed on the JVM"
				vOnJvm != null && vOnJvm.passed && printed(vOnJvm.lines) != printed(vOutcome.lines) ->
					"prints otherwise than on the JVM:\n C: ${printed(vOutcome.lines).take(8).joinToString("\n    ")}\n JVM: ${printed(vOnJvm.lines).take(8).joinToString("\n    ")}"
				else -> null
			}
			vResults += if (vReason == null) "ok $vName" else "FAILED $vName: $vReason"
			if (vReason != null) {
				vProblems += "$vName (${vFile?.path ?: "?"}): $vReason"
				vFailedByFile.getOrPut(vFile) { ArrayList() } += "$vName: ${vReason.lineSequence().first()}"
			}
		}
		// Each file of the group, for the Gradle task to show under it (build.gradle.kts): `ok path` or `FAILED path`, and under
		// a file that failed, each test of it that did (`  name: reason`). A file that leaked or crashed is one that failed.
		val vLeakedOrCrashed = vProblems.filter { it.startsWith(inGroup.root.path) || it.startsWith(File(inGroup.root.path).invariantSeparatorsPath) }
			.map { it.substringBefore(':').substringBefore(" leaked") }.toSet()
		functionsFile().apply { parentFile.mkdirs() }.writeText(inGroup.tests.joinToString("\n") { vFile ->
			val vPath = vFile.relativeTo(inGroup.root).invariantSeparatorsPath
			val vFailed = vFailedByFile[vFile].orEmpty()
			val vBroken = vFailed.isNotEmpty() || vFile.path in vLeakedOrCrashed
			(if (vBroken) "FAILED $vPath" else "ok $vPath") + vFailed.joinToString("") { "\n  $it" }
		})
		stepsFile().apply { parentFile.mkdirs() }.writeText("$vKotlinToIr ${vTranslated - vKotlinToIr} $vCompiled ${vTimes.firstOrNull { it.startsWith("cRun=") }?.substringAfter('=') ?: 0}\n")
		File(vOutDir, "program.out").writeText(kotlinNames(vOutput))
		File(kTimesFile).appendText("${inGroup.name} ${vTimes.joinToString(" ")}\n")
		if (vC.isEmpty()) vProblems += "no test ran"
		if (vProblems.isNotEmpty()) fail("${vProblems.size} problem(s) in ${inGroup.name}:\n" + vProblems.take(30).joinToString("\n") + "\n" + vErrors.lines().filter { it.isNotBlank() }.take(20).joinToString("\n"))
	}

	/**
	 * Programs of several files and modules: each directory under tests/integration with a module file, which is
	 * compiled as `ktc2 <directory>` compiles it. They are plain Kotlin, so they are compared with
	 * the JVM like the single files. The examples (`examples/`) are not here: they are programs for a
	 * desktop, built and run by hand.
	 */
	private val kProjects: List<String> = File("tests/integration").walkTopDown().filter { it.isDirectory && File(it, "module.ktc2.toml").isFile }
		.map { it.invariantSeparatorsPath }.sorted().toList()

	private fun projectList(): List<DynamicTest> =
		kProjects
			.filter { vPath -> selected(File(vPath)) }
			.map { vPath -> named("integration/" + File(vPath).relativeTo(File("tests/integration")).invariantSeparatorsPath, "integration") { checkProject(File(vPath)) } }

	private fun checkProject(inDirectory: File) {
		val vName = "project-" + inDirectory.name
		val vOutDir = File("build/integration/$vName").apply { deleteRecursively() }
		val vProject = loadProject(inDirectory, vOutDir) ?: fail("the module in $inDirectory could not be loaded")
		mInput = null
		// `program.cycles` in the program's directory: as `<Name>.cycles` next to a file of tests, with the reason in it.
		mAllowsLeaks = File(inDirectory, "program.cycles").isFile
		System.clearProperty("ktc2.main")
		vProject.main?.let { System.setProperty("ktc2.main", it) }
		// A bundled module made of a library's sources (kotlinx-io) is, on the JVM, that library's jars.
		val vJvmModules = vProject.bundledFiles.keys.mapNotNull { vModule -> System.getProperty("ktc2.jvmModule.$vModule")?.takeIf { it.isNotEmpty() }?.let { vModule to it } }.toMap()
		val vExcluded = vJvmModules.keys.flatMap { vProject.bundledFiles.getValue(it) }.map { it.absoluteFile }.toSet()
		mJvmExcluded = { vSource -> vSource.absoluteFile in vExcluded }
		mJvmClasspath = vJvmModules.values.joinToString(File.pathSeparator)
		// What the modules say is @Weak or @Acyclic, as `ktc2` passes it on.
		System.setProperty("ktc2.weak", vProject.weak.joinToString("\n"))
		System.setProperty("ktc2.acyclic", vProject.acyclic.joinToString("\n"))
		System.setProperty("ktc2.cycles", vProject.cycles.joinToString("\n"))
		System.setProperty("ktc2.rings", vProject.rings.joinToString("\n"))
		System.setProperty("ktc2.moduleOptIn", vProject.optIn.joinToString("\n"))
		// As a command compiles it: the modules' files with the library, the program's own on top.
		mOwnSources = vProject.ownSources
		// Its own files, for the log to show under it (build.gradle.kts): what it was compiled from besides its modules.
		functionsFile().apply { parentFile.mkdirs() }.writeText(vProject.ownSources.filter { it.extension == "kt" }
			.joinToString("\n") { "ok " + it.relativeTo(inDirectory).invariantSeparatorsPath })
		try {
			verify(vName, vProject.sources.toList(), vOutDir, null)
		} finally {
			mOwnSources = null
			System.clearProperty("ktc2.main")
			System.clearProperty("ktc2.weak")
			System.clearProperty("ktc2.acyclic")
			System.clearProperty("ktc2.cycles")
			System.clearProperty("ktc2.rings")
			System.clearProperty("ktc2.moduleOptIn")
			mJvmExcluded = { false }
			mJvmClasspath = ""
		}
	}

	/** The sources the JVM compilation leaves out: those of a module that is a library's jars there. */
	private var mJvmExcluded: (File) -> Boolean = { false }

	/** What the JVM compilation and run have on their class path besides the usual: those jars. */
	private var mJvmClasspath = ""

	/** The sources compiled for the JVM besides the program's own, and the options of that compilation besides the usual ones. */
	private var mJvmExtra: List<File> = emptyList()
	private var mJvmOptions: List<String> = emptyList()

	/** Sources that are compiled for C only. */
	private var mCExtra: List<File> = emptyList()

	/** The standard input of the program being checked; null when it has none. */
	private var mInput: File? = null

	/** Set while a file of tests that says it makes cycles is checked: what it leaves allocated is not reported. */
	private var mAllowsLeaks = false

	private fun check(inSource: File) {
		mInput = File(inSource.parentFile, inSource.nameWithoutExtension + ".in").takeIf { it.isFile }
		// `<name>.cycles` next to a program: as next to a file of tests, it leaves objects in a cycle, for the reason in it.
		mAllowsLeaks = File(inSource.parentFile, inSource.nameWithoutExtension + ".cycles").isFile
		val vOutDir = File("build/integration/${inSource.nameWithoutExtension}").apply { deleteRecursively() }
		// `<name>.def` next to the program describes a C library it uses.
		val vDefinition = File(inSource.parentFile, inSource.nameWithoutExtension + ".def")
		// A program that must be refused: `<name>.errors` holds a part of each error it has to get.
		val vErrors = File(inSource.parentFile, inSource.nameWithoutExtension + ".errors")
		if (vErrors.isFile) {
			refused(inSource, vOutDir, vErrors.readLines().map { it.trim() }.filter { it.isNotEmpty() })
			return
		}
		// A program using C interop cannot run on the JVM: its output is compared with `<name>.expected`.
		val vExpectedFile = File(inSource.parentFile, inSource.nameWithoutExtension + ".expected")
		// `<name>.warnings` holds a part of each warning ktc2 has to give for the program.
		val vWarnings = File(inSource.parentFile, inSource.nameWithoutExtension + ".warnings")
		mWarnings = if (vWarnings.isFile) vWarnings.readLines().map { it.trim() }.filter { it.isNotEmpty() } else emptyList()
		verify(inSource.path, listOf(inSource) + listOfNotNull(vDefinition.takeIf { it.isFile }), vOutDir, vExpectedFile.takeIf { it.isFile })
	}

	/** What ktc2 has to say while it accepts the program being checked. */
	private var mWarnings: List<String> = emptyList()

	/** The program's own files, for a program of several modules: the others are compiled with the library. */
	private var mOwnSources: Collection<File>? = null

	/** Translates [inSources] and checks that ktc2 said each of [mWarnings] meanwhile. */
	private fun translate(inSources: List<File>, inOutDir: File): Boolean {
		if (mWarnings.isEmpty()) return K2Frontend.compile(inSources, inOutDir, inDumpIr = kDumps, inOwnSources = mOwnSources)
		val vSaved = System.err
		val vCaptured = java.io.ByteArrayOutputStream()
		val vAccepted: Boolean
		System.setErr(java.io.PrintStream(vCaptured, true, "UTF-8"))
		try {
			vAccepted = K2Frontend.compile(inSources, inOutDir, inDumpIr = kDumps, inOwnSources = mOwnSources)
		} finally {
			System.setErr(vSaved)
		}
		val vSaid = vCaptured.toString("UTF-8")
		vSaved.print(vSaid)
		for (vMessage in mWarnings) assertTrue(vMessage in vSaid, "ktc2 did not warn '$vMessage':\n$vSaid")
		mWarnings = emptyList()
		return vAccepted
	}

	/** Checks that ktc2 refuses [inSource], and says each of [inExpected] (a part of one of its messages) when it does. */
	private fun refused(inSource: File, inOutDir: File, inExpected: List<String>) {
		val vSaved = System.err
		val vCaptured = java.io.ByteArrayOutputStream()
		val vAccepted: Boolean
		System.setErr(java.io.PrintStream(vCaptured, true, "UTF-8"))
		try {
			vAccepted = K2Frontend.compile(listOf(inSource), inOutDir, inDumpIr = false)
		} finally {
			System.setErr(vSaved)
		}
		val vSaid = vCaptured.toString("UTF-8")
		assertTrue(!vAccepted, "ktc2 accepted ${inSource.path}, which it has to refuse")
		for (vMessage in inExpected) assertTrue(vMessage in vSaid, "ktc2 refused ${inSource.path} without saying '$vMessage':\n$vSaid")
	}

	/**
	 * Translates [inSources] to C, builds and runs the program, and compares what it prints with
	 * [inExpected] or, without one, with what the same sources print on the JVM.
	 */
	private fun verify(inName: String, inSources: List<File>, inOutDir: File, inExpected: File?) {
		val vOutDir = inOutDir
		// Where the time of this program goes: build/integration/times.txt, in milliseconds.
		val vTimes = ArrayList<String>()
		var vSince = System.nanoTime()
		fun lap(inWhat: String) {
			val vNow = System.nanoTime()
			vTimes += "$inWhat=${(vNow - vSince) / 1000000}"
			vSince = vNow
		}
		// For tools/asan_all.sh and tools/msvc_all.sh: this program may leave cycles allocated (a `.cycles` file).
		if (mAllowsLeaks) File(vOutDir, "cycles-allowed").apply { parentFile.mkdirs() }.writeText("")
		K2Frontend.lastFrontEndNanos = 0
		K2Frontend.lastTranslationNanos = 0
		assertTrue(translate(inSources + mCExtra, vOutDir), "ktc2 failed on $inName")
		lap("translate")
		// Of that, the Kotlin front end and ktc2's own translation; the rest (bindings, writing files) counts with the latter.
		val vTranslated = vTimes.last().substringAfter('=').toLong()
		val vKotlinToIr = (K2Frontend.lastFrontEndNanos / 1_000_000).coerceAtMost(vTranslated)
		if ("jvm" !in kSteps && "c" !in kSteps) return

		val vManifest = File(vOutDir, kManifestName).readLines()
		val vJvmMain = vManifest.first { it.startsWith("jvmMain=") }.substringAfter('=')

		val vExpected = if (inExpected != null) {
			inExpected.readText().replace("\r\n", "\n")
		} else if ("jvm" !in kSteps || mCategory in kNoJvm) {
			null
		} else {
			val vJvmDir = File(vOutDir, "jvm")
			val vClasspathOptions = if (mJvmClasspath.isEmpty()) emptyList() else listOf("-classpath", K2Frontend.userClasspath() + File.pathSeparator + mJvmClasspath)
			assertTrue(K2Frontend.compileJvm(inSources.filter { it.extension == "kt" && !mJvmExcluded(it) } + mJvmExtra, vJvmDir, mJvmOptions + vClasspathOptions), "kotlinc failed on $inName")
			lap("jvmCompile")
			val vJava = File(System.getProperty("java.home"), "bin/java").path
			val vClasspath = vJvmDir.path + File.pathSeparator + K2Frontend.userClasspath() + (if (mJvmClasspath.isEmpty()) "" else File.pathSeparator + mJvmClasspath)
			run(listOf(vJava, "-Dstdout.encoding=UTF-8", "-Duser.language=en", "-Duser.country=US", "-cp", vClasspath, vJvmMain), File("."), inAllowsFailure = mNativeReference).also { lap("jvmRun") }
		}

		if ("c" !in kSteps) {
			// What the program has to print, for a job that builds it with another compiler (tools/msvc_all.sh).
			// A file of tests not compared with the JVM checks itself: that job only needs it to end well.
			if (vExpected != null) File(vOutDir, "program.out").writeText(kotlinNames(vExpected))
			else if (mHasTestFunctions) File(vOutDir, "self-checking").writeText("")
			return
		}
		val vExe = compileC(vOutDir)
		lap("cCompile")
		val vCompiled = vTimes.last().substringAfter('=').toLong()
		val vActual = run(listOf(vExe.absolutePath), File("."), inAllowsFailure = true)
		// The result of each test function of a file of tests, for the Gradle task to show under the file (build.gradle.kts),
		// written before a failure of the program is reported, so that the functions that failed are shown with it.
		if (mHasTestFunctions) functionsFile().apply { parentFile.mkdirs() }.writeText(vActual.lineSequence().filter { it.startsWith("ok ") || it.startsWith("FAILED ") }.joinToString("\n"))
		if (mLastExit != 0) fail("exit $mLastExit from ${vExe.absolutePath}\n$mLastErrors\n$vActual")
		lap("cRun")
		stepsFile().apply { parentFile.mkdirs() }.writeText("$vKotlinToIr ${vTranslated - vKotlinToIr} $vCompiled ${vTimes.last().substringAfter('=')}\n")
		// What the C program printed: what `tools/msvc_all.sh` compares MSVC's build with on a machine that has the C and not the program.
		File(vOutDir, "program.out").writeText(kotlinNames(vActual))
		File(kTimesFile).appendText("$inName ${vTimes.joinToString(" ")}\n")

		val vReference = if (vExpected != null && mNativeReference) asOnNative(vExpected, vActual) else vExpected
		if (vReference != null) assertEquals(samePlatform(vReference), samePlatform(vActual), "C output differs from the JVM for $inName")
	}

	/** Compiles the C that ktc2 wrote into [inOutDir] (as its manifest says) into `program.exe` there, and gives it. */
	private fun compileC(inOutDir: File): File {
		val vOutDir = inOutDir
		val vManifest = File(vOutDir, kManifestName).readLines()
		val vCDir = File(vOutDir, "c")
		val vCSources = vManifest.filter { it.startsWith("c=") }.map { it.substringAfter('=') }
		val vCompilerOpts = vManifest.filter { it.startsWith("cflag=") }.map { it.substringAfter('=') }
		val vLinkerOpts = vManifest.filter { it.startsWith("ldflag=") }.map { it.substringAfter('=') }
		val vExe = File(vOutDir, "program.exe")
		val vOptions = listOf(mCompiler, "-std=c11", "-O1", "-ffp-contract=off", "-DKTC2_LEAK_CHECK", "-DKTC2_ARC_STATS", "-Wall", "-Werror", "-Wno-unused-variable", "-Wno-unused-but-set-variable") + kSystemLibraries.take(1)
		val vAll = File(vCDir, "ktc2_all.c")
		if (kIsOneFile && vAll.isFile) {
			// The program as one C file, and what it does not include (the C of a module).
			val vIncluded = vAll.readLines().filter { it.startsWith("#include \"") }.map { it.substringAfter('"').substringBefore('"') }.toSet()
			run(vOptions + listOf("-I", ".", "-o", vExe.absolutePath) + vCompilerOpts + listOf(vAll.name) + vCSources.filter { it !in vIncluded } + kSystemLibraries.drop(1) + vLinkerOpts, vCDir, kCompileTimeoutSeconds)
		} else if (kCompileJobs <= 1) {
			run(vOptions + listOf("-I", ".", "-o", vExe.absolutePath) + vCompilerOpts + vCSources + kSystemLibraries.drop(1) + vLinkerOpts, vCDir, kCompileTimeoutSeconds)
		} else {
			// The C files in a few groups, each compiled by a process of its own into a directory of its own
			// (two files of the same name in different packages go to different groups), then linked.
			// Groups of tests hold many packages: more files of one name than groups get groups of their own.
			val vGroups = MutableList(kCompileJobs) { ArrayList<String>() }
			vCSources.forEachIndexed { vIndex, vSource ->
				val vName = File(vSource).name
				val vGroup = vGroups.indices.map { vGroups[(vIndex + it) % vGroups.size] }.firstOrNull { vOthers -> vOthers.none { File(it).name == vName } }
					?: ArrayList<String>().also { vGroups += it }
				vGroup += vSource
			}
			val vFailures = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
			val vWorkers = vGroups.withIndex().filter { it.value.isNotEmpty() }.map { (vIndex, vFiles) ->
				val vObjects = File(vOutDir, "obj/$vIndex").apply { mkdirs() }
				Thread {
					try {
						run(vOptions + listOf("-c", "-I", vCDir.absolutePath) + vCompilerOpts + vFiles.map { File(vCDir, it).absolutePath }, vObjects, kCompileTimeoutSeconds)
					} catch (vError: Throwable) {
						vFailures += vError
					}
				}.also { it.start() }
			}
			vWorkers.forEach { it.join() }
			vFailures.firstOrNull()?.let { throw it }
			// Named from the directory of the program: a command line has a longest length.
			val vObjectFiles = File(vOutDir, "obj").walkTopDown().filter { it.isFile && it.extension == "o" }.map { it.relativeTo(vOutDir).invariantSeparatorsPath }.sorted().toList()
			run(vOptions + com.bitsycore.ktc2.windowsLinker(mCompiler) + listOf("-o", vExe.absolutePath) + vObjectFiles + kSystemLibraries.drop(1) + vLinkerOpts, vOutDir, kCompileTimeoutSeconds)
		}
		return vExe
	}

	/**
	 * True for a file of Kotlin/Native's own tests (`<Name>.native` next to it): ktc2 does as Kotlin/Native does, and
	 * where the JVM differs its run fails those tests. The JVM is the reference only for the others ([asOnNative]).
	 */
	private var mNativeReference = false

	/** True for a file of tests whose `main` the suite wrote: what it prints says how each test function went. */
	private var mHasTestFunctions = false

	/** The exit code and the standard error of the last process [run] ran. */
	private var mLastExit = 0
	private var mLastErrors = ""

	/**
	 * What the JVM printed for a file of Kotlin/Native's tests, [inJvm], with each test the JVM failed and C passed
	 * counted as passed, and the count of failures that follows: what is left to compare is what the two agree on.
	 */
	private fun asOnNative(inJvm: String, inC: String): String {
		val vPassedInC = inC.lines().filter { it.startsWith("ok ") }.map { it.removePrefix("ok ") }.toSet()
		val vLines = inJvm.lines().map { vLine ->
			val vName = vLine.removePrefix("FAILED ").substringBefore(": ")
			if (vLine.startsWith("FAILED ") && vName in vPassedInC) "ok $vName" else vLine
		}
		val vFailed = vLines.count { it.startsWith("FAILED ") }
		return vLines.map { vLine -> Regex("^(\\d+) tests, \\d+ failed$").find(vLine)?.let { "${it.groupValues[1]} tests, $vFailed failed" } ?: vLine }
			.joinToString("\n")
	}

	/** Lines of the output that differ from run to run (`<Name>.vary`): left out of the comparison. */
	private var mVarying: List<String> = emptyList()

	/** Runs a process and returns its stdout with normalized line endings; fails on a non-zero exit. */
	/**
	 * [inOutput] without what differs between platforms and is no difference of behaviour. The
	 * standard exceptions are classes of `java.lang` and `java.util` on the JVM and of `kotlin`
	 * here and on Kotlin/Native: a program that prints one prints either name.
	 */
	private fun samePlatform(inOutput: String): String =
		kotlinNames(inOutput)
			.lines().filter { vLine -> mVarying.none { varies(vLine, it) } }.joinToString("\n")

	/** True when [inLine] is one [inEntry] of a `.vary` file names: by its beginning, or all of it by a `/regex/`. */
	private fun varies(inLine: String, inEntry: String): Boolean =
		if (inEntry.length > 1 && inEntry.startsWith("/") && inEntry.endsWith("/")) Regex(inEntry.substring(1, inEntry.length - 1)).matches(inLine) else inLine.startsWith(inEntry)

	/** [inOutput] with the JVM's names of the standard exceptions (`java.lang.IllegalStateException`) as Kotlin's, which ktc2 uses. */
	private fun kotlinNames(inOutput: String): String = inOutput.replace(Regex("\\bjava\\.(lang|util)\\.(?=[A-Z])"), "kotlin.")

	private fun run(inCommand: List<String>, inDirectory: File, inTimeout: Long = kTimeoutSeconds, inAllowsFailure: Boolean = false): String {
		val vErrors = File.createTempFile("ktc2", ".err")
		try {
			// `<name>.in` next to a program is what it reads from its standard input; without one, there is nothing to read.
			val vBuilder = ProcessBuilder(startable(inCommand, inDirectory)).directory(inDirectory).redirectError(vErrors)
			val vProcess = if (mInput != null) {
				vBuilder.redirectInput(mInput).start()
			} else {
				vBuilder.start().also { it.outputStream.close() }
			}
			// Read by a thread of its own: reading here until the end would wait for a program that never ends, past its time.
			val vBytes = java.util.concurrent.CompletableFuture.supplyAsync { vProcess.inputStream.readBytes() }
			if (!vProcess.waitFor(inTimeout, TimeUnit.SECONDS)) {
				vProcess.destroyForcibly()
				fail("timeout after $inTimeout s: ${inCommand.first()}")
			}
			val vOutput = vBytes.get().decodeToString()
			mLastExit = vProcess.exitValue()
			mLastErrors = vErrors.readText()
			if (vProcess.exitValue() != 0 && !inAllowsFailure) {
				fail("exit ${vProcess.exitValue()} from ${inCommand.joinToString(" ")}\n${vErrors.readText()}\n$vOutput")
			}
			// Reference-count statistics of each program, for comparing optimizations: build/integration/arc-stats.txt
			vErrors.readLines().firstOrNull { it.startsWith("ktc2: arc:") }?.let { vLine ->
				File(kStatsFile).appendText("${File(inCommand.first()).parentFile.name}: ${vLine.removePrefix("ktc2: arc: ")}\n")
			}
			val vLeaks = vErrors.readLines().filter { it.startsWith("ktc2: leak") }
			if (vLeaks.isNotEmpty() && !mAllowsLeaks) fail("${inCommand.first()} leaked:\n${vLeaks.joinToString("\n")}")
			return vOutput.replace("\r\n", "\n")
		} finally {
			vErrors.delete()
		}
	}
}
