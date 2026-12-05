# ktc2 - plan

The one list to follow, in order. It holds no log: an item done leaves it for a line in `docs/HISTORY.md` (the
archive: the original design, the log of the work, older plans), and its description goes to `DESIGN.md` (how ktc2
works now). `README.md` is the user's view, `tests/README.md` the tests, `CLAUDE.md` how to work here. Rewritten
2026-11-22, its status brought up to date on 2026-12-05.

How to take an item: a test that shows it (a file under `tests/ktc2/<topic>/`, a program under `tests/integration/`,
or a regression under `tests/ktc2/regressions/` for a bug found on the way), the change, the smallest set of tests that
covers it while working (`KTC2_TEST_FILTER=...`), the whole suite before the commit (`./gradlew test --rerun
--no-configuration-cache`), a commit (author `Bitsy <bitsydoge@proton.me>`, no mention of an
assistant). Push only when the owner asks. When a decision is the owner's, propose two or three options with a
recommendation; when in doubt, do as Kotlin/Native.

---------------------------------------------------------------------------
## 0. The owner's principles (read before anything)
---------------------------------------------------------------------------

**Plain Kotlin behaves as on Kotlin/Native** (2026-11-13, 2026-11-15). ktc2 is a native target: what Native gives
native code ktc2 gives too, so that libraries' `nativeMain` compiles as it is. Where the JVM and Native agree the tests
check against the JVM; where they differ ktc2 does as Native and the test says so (an `.expected` file). A difference
from both is a bug. Memory is the one difference allowed, never results. What ktc2 adds is in the `ktc2.` package,
changes storage and cost only, and is proposed to the owner first.

**The runtime a program needs, and no more** (2026-11-21). What a library needs costs the programs that use it only:
its parts of the runtime are options of the program's `ktc2_config.h`, written by the emitter from what the program
has (`KTC2_THREADS` when it starts a thread, `KTC2_KNOTS` when a module declares cycles or rings). A small addition to
the base is fine when plain Kotlin needs it.

**Who answers a cycle** (2026-11-21). No general cycle collector, in the runtime or as an option:
1. The language stays plain reference counting, as Swift: a program's cycles are its own, warned by the compiler
   where it can see them (`CycleLint`, `UserCycleLint`), saying what to write (`@Weak`, `WeakRef`, `@Acyclic`,
   clearing a variable). What no compiler sees (a list put into itself) is the program's.
2. A kotlinx library keeps its API and behavior.
3. Its internal cycles are answered inside its module (`weak`, `acyclic`, `cycles`, `rings`, edits of its sources,
   Kotlin of its own, the reaper), compiled only into the programs that use it.
4. What the user can fix with the library's API plus a `ktc2.` annotation or way of working is a compiler warning,
   never machinery; a library's rules never cut a cycle through the user's own objects.
No known leak (2026-11-22): a library's cycle is never left as an accepted leak.

---------------------------------------------------------------------------
## 1. Where it stands (2026-12-05)
---------------------------------------------------------------------------

- **Last green push**: `b5c31067` (2026-12-05, every box test of one file): CI green on Linux, macOS, Windows, MSVC and
  AddressSanitizer on Linux (`gh run list --repo bitsycore/KotlinToC`). Committed since and green locally (Windows,
  clang, the whole suite): `dd49a9a8`, the box tests of several files.
- **Kotlin**: ktc2 follows `2.5.0-RC` (`gradle/libs.versions.toml`); `2.5.0` is out (item 0 below).
- **The owner's focus** (2026-12-04): finish Kotlin and kotlinx: every test of the Kotlin compiler (box), of the
  standard library and of the bundled kotlinx libraries passing. Section 2 is that, in order; sections 3 to 6 wait.
- **The suite** (`./gradlew test --rerun`, 461 programs and groups, about an hour on Windows):

  | Category | What | Files |
  |---|---|---|
  | `integration` | whole programs: C interop, refused programs, Kotlin/Native's output, programs of modules | 53 programs |
  | `ktc2` | ktc2's own tests, a group for each of 11 topics | 167 |
  | `stdlib` | the standard library's tests, and Kotlin/Native's runtime tests | 180 and 17 |
  | `box` | the Kotlin compiler's box tests (878 of them of several files) | 6,351, and 20 pending |
  | `modules` | the bundled libraries' own tests | 623 |

  Each `.skip` line states a difference, each `.pending` file why a test waits, each `.cycles` file a program that
  makes cycles of its own.
- **The libraries**: kotlinx.coroutines (with -test), kotlinx.serialization (with JSON, json-io, CBOR, Protocol
  Buffers and properties), kotlinx-io, kotlinx-datetime, kotlinx.collections.immutable and atomicfu are bundled as
  they are and pass their own tests in C and on the JVM, with no leak.
- **Speed** (2026-11-17, a Mac): fastest of ktc2, Kotlin/Native and the JVM on 9 of 10 benchmarks, 1.2 to 4.2 times
  Native, 1.3 to 8.5 times less memory. **Compile time**: 9 to 13 s for a first program, 0.4 to 1.5 s after a change
  through the compiler process, plus the C.

---------------------------------------------------------------------------
## 2. What is left: the first working version (every test passes)
---------------------------------------------------------------------------

The objective (2026-11-18): every test of the Kotlin standard library, of each bundled kotlinx library, of the Kotlin
compiler's box tests that Native runs, and of ktc2's own passes in C as on Kotlin/Native.

### WHAT IS LEFT? (2026-12-05)

| # | What | Size | Estimate |
|---|---|---|---|
| 0 | Kotlin `2.5.0` (stable, out) in place of `2.5.0-RC`: the compiler, the standard library's sources and tests, the box tests at tag `v2.5.0` | | half a day, and the suite |
| 1 | Box tests of a language option (`// LANGUAGE:`), the largest part left | 825 tests | 1 to 2 weeks |
| 2 | Box tests of several modules that need each module compiled apart | 14 pending | 1 to 2 days |
| 3 | Suspend lambdas of `suspend inline` functions expanded in place | 2 skipped | 2 days |
| 4 | Suspend functions marked apart from plain ones (`is SuspendFunctionN`, equality) | 2 skipped | 1 day |
| 5 | The smaller differences the box tests found (2.2) | 7 skipped, 2 items | 2 to 3 days |
| 6 | Box tests of the assertion modes (`// ASSERTIONS_MODE:`, ktc2's `-ea`) | 11 tests | half a day |
| 7 | The kotlinx libraries' tests of one system (Linux and the Mac) | 5 folders | 2 to 3 days |
| 8 | ktc2's own tests as assertions | 167 files | 2 days |
| 9 | AddressSanitizer on the coroutines under load; wide-character paths on Windows | | 1 to 2 days |
| 10 | The owner's decision on unsafe unchecked casts (section 7, "To decide") | 2 skipped | a decision |

Everything else Native runs is in. What stays out of the box tests for good: those of another back end only (265),
those the compiler's suite ignores on Native (75), those of the JVM's API or of full reflection (194), of JavaScript (4).

- [ ] **0. Kotlin 2.5.0** (out since the RC was pinned; the owner's rule: the latest): `kotlin` in
  `gradle/libs.versions.toml`; the standard library's sources come with it (ktc2's cache, by version); `tests/stdlib`
  taken again at tag `v2.5.0` (a file of another version fails on the JVM too); the box tests compared with the tag
  `v2.5.0` (`select_box.py` again, the changed files only); `PhasedCompiler.kt` gone over, as at every Kotlin change.

### 2.1 The kotlinx libraries: what is left of their own tests (item 7)
Compared with each library's repository at the pinned tag (2026-12-04; the JVM's, JS's, Wasm's and the build's tests
left out): every `commonTest`, `concurrentTest` and native test is taken, with kotlinx.serialization's formats
(`cbor`, `protobuf`, `properties`, bundled since 2026-12-04) and its guide (115 examples; the 13 that use the JDK left
out, `tests/integration/projects/kotlinx-serialization-guide`), but these:
- [ ] The tests of one system, on that system (`nativeTest-<system>` next to a library's `commonTest`, compiled there
  only): kotlinx-datetime's `core/linux/test`, `core/darwin/test` and `core/tzdbOnFilesystem/test` (Linux and the Mac),
  kotlinx-io's `core/apple/test` and `bytestring/apple/test` (the Mac: `NSInputStream`, through Apple's bindings), and
  kotlinx-coroutines' `nativeDarwin/test` (the main dispatcher of Darwin). On Windows they are taken
  (`core/windows/test` of datetime, `core/mingw/test` of io).
- Not to take: kotlinx-coroutines' `nativeOther/test/Launcher.kt` (Native's entry point that runs tests on a worker,
  through its internal test API, not a test), the build's and integration's tests of each repository.

### 2.2 The box tests: what is left of them (items 1 to 6)
In since 2026-12-05: every box test of one file that every back end runs (5,050 outside coroutines, 425 of
coroutines) and those of several files (`select_box.py --several`: 894 taken, 878 running). A test the compiler's
suite leaves out on the JVM (`// IGNORE_BACKEND: JVM`), or meant for Native only (`// TARGET_BACKEND: NATIVE`), runs in
C only. Pending (20, each with its reason in `tests/box/pending/`): 14 of several modules (item 2), four of Native's
internal intrinsics (`@Volatile`, array elements), a reified type inferred with the JVM's `java.io.Serializable`, and
an instance of an annotation class of the standard library.

To take more: the clone (`git clone --depth 1 --filter=blob:none --sparse -b v2.5.0-RC
https://github.com/JetBrains/kotlin build/kotlin-src`, then `git sparse-checkout set compiler/testData/codegen/box` in
it), `python -I tools/select_box.py [--several] build/kotlin-src/compiler/testData/codegen/box/<dir> tests/box/<dir>`,
`KTC2_TEST_CATEGORIES=box KTC2_TEST_FILTER=tests/box/<dir>`, fix (a regression test for each bug), the whole suite, a
commit. A file that does not compile stops its whole group: look at the `error:` and `not supported yet` lines of the
log first; `tools/box_one.sh <regex>` runs tests one by one with the installed tool.

- [ ] **1. The tests of a language option** (`// LANGUAGE: +Feature`, 825): the harness passes the option to both
  compilers (`-XXLanguage:+Feature`), `select_box.py` takes them. By feature: `MultiPlatformProjects` (216: `expect`
  and `actual` across modules, which needs item 2 first), `NameBasedDestructuring` and its short form (about 200),
  `ContextParameters` (133), `CompanionBlocks` (79), `CompanionExtensions` (68), `FullValueClasses` (42), then about
  30 smaller ones. A feature that is not stable in Kotlin 2.5 may wait, the owner's to say.
- [ ] **2. Each `// MODULE:` compiled as a module of its own** (14 pending): their modules declare the same names
  (`sameFileInSourceAndDependencies`, `klib/kt33411`, `fir/sourceBinarySource`...) or an `internal` member again
  (`bridges/internalMethodOverride*`). The harness writes a `module.ktc2.toml` for each module of the test, with its
  dependencies, as `tests/integration/projects` are.
- [ ] **3. Suspend lambdas of `suspend inline` functions expanded in place**: now a closure, so a non-local return
  from one only leaves the lambda (`coroutines/inlineSuspendLambdaNonLocalReturn`, `nonLocalReturns/suspendConversion`).
  The state machine of the function around it takes the lambda's suspensions.
- [ ] **4. Suspend functions marked apart**: `is SuspendFunctionN` tests the `FunctionN+1` a suspend function is in C,
  which a plain function of that arity passes too, and a reference adapted to a suspend type equals the plain one
  (`suspendFunctionIsAs`, `equality/conversionCombinations`). A mark on the classes of suspend lambdas and references.
- [ ] **5. The smaller differences found**, each a `.skip` naming it, but the last two:
  - two references to a fun interface's constructor (`::KSupplier`) are not equal (`funInterfaceConstructorEquality`);
  - an object expression in a lambda an inline function expands twice is two classes, and the object of the first,
    read back through an erased `Pair<T>`, is refused as one of the second (`inline/crossinlineLambdaAllocation`);
  - `@EagerInitialization` of one property at the start of the program (`properties/eagerInitializationGlobal1`, 2, 4);
  - a file initializer that throws, wrapped in `FileFailedToInitializeError` (`topLevelInitializtion/failInInitializer3`, 4);
  - `@Volatile` on a property that holds an object, read and written as any other (a number or Boolean is
    sequentially consistent since 2026-12-05); it needs the counting's own atomic exchange;
  - a class declared inside a lambda is named `main$4$1` where Kotlin/Native says `main$4$invoke$1` (its default
    `toString()`): `LocalClassNames.kt` takes the names of the compiler's lowering, which Native runs after lambdas are
    classes (half a day).
- [ ] **6. The assertion modes** (`// ASSERTIONS_MODE:`, 11): the harness compiles them with `-ea` where the mode asks.

### 2.3 ktc2's own tests as assertions (item 8, 2 days)
- [ ] `tests/ktc2/` (167 files): more of what must hold everywhere as assertions, where a test now only prints and is
  compared with the JVM.

### 2.4 Every system (item 9, 1 to 2 days, mostly waiting)
- [ ] AddressSanitizer on the coroutines' tests under load (`tools/asan_all.sh kotlinx-coroutines`, on Linux or WSL):
  threads and counts under contention. The whole suite passes on Windows, the Mac and the CI's three systems.
- [ ] Paths and arguments on Windows as wide characters (now bytes, right for ASCII only).

---------------------------------------------------------------------------
## 3. The project: cleanup (proposals, each the owner's to decide)
---------------------------------------------------------------------------

- [ ] **Gradle** (1 to 2 days). Recommended: one project for the tool (`compiler/`, with `compat` as a source set),
  `ide/` generated by a task, the suite's `KTC2_TEST_*` read at execution so the configuration cache never keeps a
  stale filter. Or keep the three projects and document why each exists.
- [ ] **Test settings** (2 days): one settings file per test or directory (`<Name>.test.toml` or `tests.toml`) in
  place of the eleven kinds of files next to a test (`.skip .vary .cycles .pending .jvm .native .expected .in .def
  .errors .warnings`).
- [ ] **The libraries' tests fetched** at the module's version like their sources (a `tests` key in
  `module.ktc2.toml`), only their settings kept in the repository. Recommended; or keep them copied (offline,
  greppable).
- [ ] **The harness reduced** to running `ktc2 test` and comparing with the JVM; the build, the run and the leak
  check by file move into the tool.
- [ ] **Tools** (1 day): what a user needs becomes `ktc2` commands (`ktc2 bench`, `ktc2 asan`), the suite's helpers
  one Python entry (`tools/dev.py failures | jvmdiff | native | msvc | arc-compare`); `try.sh` and `try_cmake.sh` go.
  `tools/box_one.sh` (box tests one by one with the installed tool) becomes one of them.
- [ ] **The test mode**: `--isolate` (each test in a process of its own), `--report junit.xml`, leaks named by test,
  `tools/native.sh` on the groups (one program each with Native's `-generate-test-runner`).

---------------------------------------------------------------------------
## 4. Speed of programs (after the first working version)
---------------------------------------------------------------------------

Go and Swift are the references. By expected gain, each measured first (`tools/bench.py`, `tools/compare.py`):
- [ ] **Measure against Go and Swift** (2 days): the benchmarks in both, and the classic ones (binary-trees, n-body,
  spectral-norm, fannkuch-redux, mandelbrot, fasta, k-nucleotide, regex-redux, a JSON round trip, a channel ping-pong,
  a `HashMap` of strings).
- [ ] **Allocation**: an object that never leaves its function becomes plain locals; escape analysis through
  dispatchers and across the program (a summary per function); inlining in KIR before the analyses; the array inside
  a local `ArrayList`/`StringBuilder`/`HashMap` in the frame; regions inferred for loop bodies; coroutine frames in the
  caller's frame when awaited at once.
- [ ] **Counting**: non-atomic counts for objects no other thread can reach; retains and releases moved and paired
  across blocks; owned parameters through dispatchers; immutable objects counted less.
- [ ] **Values and generics**: small immutable classes as values without an annotation; generics instantiated for hot
  reference types; one implementation for instantiations that compile the same.
- [ ] **Calls and checks**: exceptions in the return value instead of the pending slot; devirtualization by the
  element class of collections and by profile; bounds checks with steps and on strings; profile-guided builds.
- [ ] **Library**: `Double` and `Float` as text by Ryu; `String.hashCode` kept; `sortedBy` without boxing; a
  dispatcher of ktc2's own for `Dispatchers.Default`.
- [ ] **Annotations to propose** (the owner's to accept, storage and cost only): `@ThreadConfined`, `@NoEscape`,
  `@Unboxed`, `@Region`.

---------------------------------------------------------------------------
## 5. Compile time
---------------------------------------------------------------------------

- [ ] The library's analysis kept across processes (serialized into the cache): 12 s to perhaps 2 s for a first
  compilation. High effort.
- [ ] The library's IR kept between programs in the process (0.4 s per program now).
- [ ] Only the library files a program can reach handed to the front end (a reachability computed once and cached).
- [ ] Incremental translation: KIR and C of each function cached by the hash of its IR and what it depends on.
- [ ] Passes in parallel, function by function.
- [ ] C: a precompiled header for `ktc2_core.h`, `ccache` when found, LTO for release builds only; fewer C files for
  small classes; big interface dispatchers split when they grow.
- [ ] A release with symbols from `ktc2 --build` (`-g` with `-O2`).

---------------------------------------------------------------------------
## 6. Other proposals
---------------------------------------------------------------------------

- [ ] **ktc2.coroutines** (2026-11-21: after kotlinx.coroutines works, which it does): coroutines of ktc2's own, with
  an API of their own that runs on the JVM and Native too (as the `ktc2.` package does), without cycles by design (a
  scope owns its tasks, a task refers to its scope without a count, cancellation a flag), no runtime parts
  (`KTC2_KNOTS` off), measured against kotlinx.coroutines. To be proposed in full to the owner before anything is built.
- [ ] **A Gradle plugin**: a ktc2 target in a Kotlin Multiplatform project (`kotlin { ktc2() }`).
- [ ] **Prebuilt modules**: a module compiled once to KIR in the cache, as a klib.
- [ ] **A library as output** (`ktc2 --lib`): a C library with a header, the first step to Android and iOS.
- [ ] **Debugging**: `#line` directives to the Kotlin sources, stack traces with Kotlin names in debug builds.
- [ ] **Finding differences**: every box test run in bulk on the JVM and in C nightly; unit tests of the passes on
  KIR; AddressSanitizer and ThreadSanitizer as categories of the suite on Linux.
- [ ] **Platforms**: Android (the NDK's clang), WebAssembly through wasi-sdk, MSVC without gcc or clang for the
  bindings.

---------------------------------------------------------------------------
## 7. The owner's decisions (with their dates)
---------------------------------------------------------------------------

- clang is the C compiler ktc2 prefers on every system; gcc and MSVC keep working (2026-11-17).
- The standard exceptions have their Kotlin names; nothing of `java.*` for programs; files and the like through
  kotlinx-io (2026-11-13).
- Coroutines are state machines, as on Native (2026-11-14).
- A class as a value and `typeOf<T>()` are in; the rest of reflection is not (2026-11-14).
- What only the JDK has is not added (`String.format`, `toSortedMap`...) (2026-11-13).
- What runs when an object ends is a cleaner (`createCleaner`); no `Deinit` (2026-11-14).
- `assert()` is off unless `-ea`, as on Native (2026-11-16).
- The last digit of `exp`, `pow`... is the C library's, as on Native (2026-11-14).
- Each bundled module pins the latest version of its library (2026-11-17).
- kotlinx.coroutines as Native: `Dispatchers.Default` a pool of as many threads as processors, `Dispatchers.IO` the
  same pool up to 64 (2026-11-18).
- kotlinx.coroutines first, as it is, at its own cost; `ktc2.coroutines` after it (2026-11-21).
- No general cycle collector; the four rules of "Who answers a cycle" (2026-11-21); no known leak (2026-11-22).
- Unchecked casts (2026-11-23, option (c)): ktc2 keeps numbers and element types where Kotlin erases them. An array
  cast to an array of a narrower element type has its elements checked at the cast (where Native throws at the read
  of the element), which removed the one unsafe case. The rest are accepted differences, each a `.skip` line naming
  this: `MapTest.nullKeyAndValue` and `box/basics/kt7972` (a value put in through an unchecked cast is refused where
  it enters, Native refuses it where it is read), `box/basics/unchecked_cast11` (the element of an `Array<Int>` that is a
  String, unboxed where it is read, ends the program: `ktc2_fail_cast`, not catchable; an explicit `as Int` throws a
  catchable ClassCastException since 2026-12-05), `box/basics/unchecked_cast8` (an object passed
  through an unchecked cast to an override that needs more of it: an `AbstractMethodError` that ends the program),
  `box/bridges/test24` (a String passed through `I<Nothing>` seen as `I<String>`: the override is called).
- To decide (2026-12-05): `box/bridges/test21`, a `Data` stored through an unchecked cast into `Base<String>.x` and read
  back as a String, which Kotlin checks where it is read: ktc2 reads it as what it is not, unsafe as the arrays were.
  Options: (a) leave it skipped with the family above; (b) check a value of a generic class's field where it is read
  as a narrower class, when the class is seen through an erased view (a test of the class on each such read).
  Recommended: (a) for now, (b) with the next unsafe case found: it is rare (a store through `as Base<Data>`). The
  next one was found on 2026-12-05 (`box/delegatedProperty/genericDelegateUncheckedCast1`: an Int put into a
  `Delegate<String>` through `as Delegate<Int>`, read back by a delegated `String` property; the program ends): skipped
  meanwhile, the owner's to decide.
- Not differences (either platform is right): two entries a `HashMap` hands out for one key are equal and not the
  same object; the last digit of the C library's mathematics.

---------------------------------------------------------------------------
## 8. Measuring
---------------------------------------------------------------------------

- `python tools/bench.py [name] [--save f] [--compare f]`: time, allocations, retains, releases, size of
  `benchmarks/*.kt`. Compare the counts too after a change to the library or to `ExceptionLowering`.
- `python tools/compare.py [name] [--targets ktc2,native,jvm]`: against Kotlin/Native and the JVM
  (`./gradlew compareClasspath` once).
- `KTC2_SKIP=<passes>`, `KTC2_DEBUG_PASSES=1`, `KTC2_DEBUG_BORROW=1`, `--warn-heap`, `KTC2_TIMING=1`.
- `build/integration/arc-stats.txt` after a run of the suite, `tools/arc_compare.py` to compare two.
