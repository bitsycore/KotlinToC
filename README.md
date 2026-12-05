# ktc2 - Kotlin to C

ktc2 translates Kotlin to C11.

- **Real Kotlin.** The front end is the Kotlin compiler itself (K2). A program behaves as it does
  on Kotlin/Native, and so on the JVM wherever the two agree.
- **No garbage collector.** Objects are reference counted. The compiler keeps them off the heap
  where it can: in the stack frame, inside their owner, or in an arena.
- **Cycles.** Two objects that hold each other (an object and its inner object, or its own lambda)
  are freed when nothing else holds them. A longer cycle is the program's own to break, as in
  Swift: the compiler warns where it sees one coming and says what to write (`@Weak`, `WeakRef`,
  clearing a variable).
- **Bundled libraries leave no cycle.** What they make internally is freed by their modules'
  declarations and by the runtime's reaper.
- **Memory is the one difference** from Kotlin/Native that is allowed. Results never differ.

```kotlin
data class Point(val x: Int, val y: Int)

fun main() {
	val points = (1..5).map { Point(it, it * it) }
	println(points.filter { it.y > 4 }.sumOf { it.x })
}
```

## Quick start

Build the tool:

```bash
./gradlew installDist
```

Translate, build and run a program:

```bash
build/install/ktc2/bin/ktc2 hello.kt --run
```

To make a release instead, run `./gradlew :compiler:distZip`. It writes
`build/distributions/ktc2-<version>.zip`, with `bin/`, `lib/` and `config/ktc2.toml` (the settings).

## What you need

| For | You need |
|---|---|
| Building ktc2 | A JDK to start Gradle. Gradle fetches JDK 21 and the Kotlin compiler the first time. |
| The first compilation | The network: ktc2 fetches the sources of the standard library and of the modules a program uses into its cache (`~/.ktc2/cache`). |
| Building programs | A C compiler: clang (preferred), gcc, or MSVC. |
| Programs that use `sdl3` | git, and CMake with a generator it can use (Visual Studio, Ninja or make). |

## What it supports

### The language

- Classes, inheritance, interfaces, generics.
- Lambdas and closures, inline functions, `tailrec`.
- Data, enum and sealed classes, objects, inner classes.
- Extensions, operators, properties and delegation.
- Exceptions and string templates.
- The features of Kotlin 2.5.
- Coroutines: `suspend` functions, `sequence { }`, `iterator { }`, `DeepRecursiveFunction`, and
  kotlinx.coroutines as a bundled module.
- Reflection, as much as Kotlin/Native has: a class as a value, and `typeOf<T>()`.

### The standard library

Compiled from the sources of the real one:

- Collections and sequences.
- Strings and `Char`, with Unicode (Kotlin/Native's own code and tables, and its `Double` to text).
- `Regex`, ranges, `kotlin.math`, `kotlin.time`, `Random`.
- `Result`, `lazy` and the other delegates.

### No JDK

As in Kotlin/Native, a program has nothing of `java.*`.

## What it adds: the `ktc2.` package

Each addition changes where things are stored and what they cost, never what the program does.
Each also has a plain definition for the JVM, so the same source runs there too.

| Addition | What it does |
|---|---|
| `@Struct` | A class held by value, like a number. |
| `@SimpleEnum`, `@EnumValue`, `enumOf` | An enum that is a C `enum`. Its values are the numbers you give, and a number from C becomes an entry again. |
| `@Value`, `@Size(n)` | An object or an array stored inside its owner, or kept in the stack frame. |
| `ValueArray<T>` | An array that holds its elements in place. |
| `arena(size) { }` | Everything the block allocates is given back in one go. |
| `@Weak`, `WeakRef<T>` | References that do not keep their target alive, to break cycles. |
| `@Acyclic` | Says a reference never closes a cycle. |
| `ktc2.concurrent` | `Thread`, `thread { }`, `synchronized(lock) { }`, `sleep(ms)`. |
| `createCleaner(resource) { }` | Runs the action when the object holding the cleaner ends (Kotlin/Native's `createCleaner`). In C it runs at the last release, and in a private property it costs no object. |

## Calling C

C is called the way Kotlin/Native calls it:

1. A `.def` file names the headers.
2. ktc2 generates the bindings: functions, structs, enums, constants, callbacks.
3. The program uses them through `kotlinx.cinterop`.

`import platform.posix.*` gives the C library.

## Programs made of modules

A directory with a `module.ktc2.toml` is a module:

```toml
name         = "game"
executable   = "game"
main         = "game.start"
sources      = ["src"]
dependencies = ["sdl3", "../engine", "https://github.com/user/repo.git#modules/ui@v1.2"]
```

A dependency is one of:

- a module bundled with ktc2 (listed below);
- a directory;
- a place in a git repository (`url#directory@tag`).

The standard library is a module too (`modules/stdlib`). Every program has it without naming it.

Every compilation writes a `CMakeLists.txt` next to the generated C, and a module can bring a CMake
file of its own.

### Bundled modules

The kotlinx libraries are compiled from their own sources. ktc2 fetches them the first time a
program uses them, at the version the module's file names (`modules/<name>/module.ktc2.toml`).
To ask for another version, write it in `dependencies`: `"kotlinx-io@0.10.0"`.

| Module | What it gives |
|---|---|
| `kotlinx-coroutines`, `kotlinx-coroutines-test` | Coroutines, flows, channels, dispatchers. |
| `kotlinx-serialization` | Its core, and `@Serializable` classes through the compiler plugin. |
| `kotlinx-serialization-json-io`, `-cbor`, `-protobuf`, `-properties` | The other formats. |
| `kotlinx-datetime` | Dates, times, formats and time zones (the system's files on Linux and macOS, the registry on Windows). |
| `kotlinx-io` | `Buffer`, `Source`, `Sink`, UTF-8, `ByteString`, and files (`kotlinx.io.files`: build with gcc or clang, since MSVC's C library has no `unistd.h` or `dirent.h`). |
| `kotlinx-collections-immutable` | Persistent lists, sets and maps. |
| `atomicfu` | `atomic()`, locks, `SynchronizedObject`. |
| `sdl3` | SDL3, which the module fetches from GitHub and builds, so nothing has to be installed. |

### A module that takes a library as it is

It says where the library's sources come from:

```toml
name     = "kotlinx-io"
version  = "0.9.3"
upstream = ["core = org.jetbrains.kotlinx:kotlinx-io-core"]   # a Maven sources jar, or "git:url@rev"

[[maven]]                                                     # repositories of its own, if it needs any
url = "https://maven.example.com/releases"
```

A `files.txt` beside it lists the files it compiles, one path or pattern per line
(`core/commonMain/**`, with `!` to leave one out). The repositories, and the credentials for
them, are in [Settings](#settings).

## The showcase

```bash
build/install/ktc2/bin/ktc2 examples/showcase --run
```

One program with several pages:

- a million bouncing sprites, drawn in batches and moved by threads;
- fireworks of short-lived objects, allocated in an arena;
- colliding balls, found through a grid built in an arena each frame;
- a Mandelbrot set computed by threads;
- the game of life;
- the kotlinx libraries together: JSON into a file, dates, immutable undo, Regex;
- the self-tests, with their log.

| Option | What it does |
|---|---|
| `-- --auto` | Goes through every page by itself and reports. |
| `-- --headless` | Opens no window and prints the self-tests instead. |
| `-- --auto --shot <dir>` | Saves a picture of each page. |

On Windows, clang builds it quickest, because its ThinLTO links in parallel:
`KTC2_CC=clang KTC2_CMAKE_ARGS="-G Ninja -DCMAKE_MAKE_PROGRAM=<ninja>"`. gcc and MSVC (CMake's
default there) build it too.

| | |
|---|---|
| ![The menu](docs/showcase/menu.png) | ![Physics: 2500 balls through a grid of buckets](docs/showcase/physics.png) |
| ![Fractal: the Mandelbrot set computed by 8 threads](docs/showcase/fractal.jpg) | ![Data: JSON, a file, dates, undo and a Regex filter](docs/showcase/data.png) |

On a MacBook (Apple silicon, Release build):

| Page | Frames per second |
|---|---|
| Menu, particles, game of life, data | about 100 (the display's rate) |
| Physics, 4000 balls | 60 |
| A million bunnies | 32 (drawing takes 19 ms) |
| Fractal | 24 (a picture of depth 400 in 29 ms) |

## Tests of your own

Write tests as Kotlin Multiplatform's common tests are written: classes with `@Test` functions,
`kotlin.test` assertions, no `main`. `ktc2 test` runs them as Kotlin/Native does. The files given
(every `.kt` under a directory, or a module's) become one program whose `main` is Kotlin/Native's
test runner.

```bash
build/install/ktc2/bin/ktc2 test tests/ktc2/language
build/install/ktc2/bin/ktc2 test my-module --filter 'ParserTest.*' -- --ktest_logger=SIMPLE
```

| Option | What it does |
|---|---|
| `--filter Class.test` | Chooses the tests run: `*` and `?` match, `:` separates several, `-` leaves out those after it. |
| `--exclude Class.test` | Leaves a test out of the program. |
| `-- --ktest_filter=...` | The built program takes a filter again without being compiled again. |
| `-- --ktest_list_tests` | Lists the tests. |

A program that uses `kotlin.test` without being tests names `kotlin-test` in its module's
`dependencies`.

## Command line

```
ktc2 <module directory | file.kt | library.def>... [options] [-- program arguments]
ktc2 test <module directory | directory | file.kt>... [options] [--filter pattern] [--exclude test] [-- runner options]
```

| Option | What it does |
|---|---|
| `-o <dir>` | Where the output goes (default: `<module>/build`, or `./out`). |
| `--build` | Also compiles the C into a program (`KTC2_CC` names the compiler). |
| `--cmake` | Builds with CMake (always so when a module has a CMake file). |
| `--run` | Builds, then runs the program. |
| `--debug` | No optimization, debug information, and a report of what was left allocated. |
| `--universal` | On macOS, one program for both arm64 and x86_64. |
| `-copt <option>` | An option for the C compiler. |
| `-lopt <option>` | An option for the linker. |
| `-ea` | `assert()` checks, as Kotlin/Native's `-enable-assertions` (off otherwise, `--debug` included). |
| `--checks=abort` | An index out of bounds or a division by zero ends the program instead of throwing. |
| `--warn-heap` | Lists every allocation left on the heap, with the reason. |
| `--no-warn-cycles` | Does not report classes that can form reference cycles. |
| `--dump-ir` | Also writes the IR from the Kotlin compiler, and ktc2's own after each pass (`kir/`). |
| `-q`, `--quiet` | No line for each step. |
| `--set <key=value>` | A setting for this command only. |
| `--settings` | Prints every setting, its value, and where the value comes from. |
| `--stop-daemon` | Ends the compiler process ktc2 keeps running between commands. |

### Settings

Each setting comes from the first of these that has it:

1. the command (`--set key=value`, or the option that stands for it);
2. its environment variable (`KTC2_CC`, `KTC2_CACHE`...);
3. the configuration file: `config/ktc2.toml` next to ktc2's `bin/`, or the file `KTC2_CONFIG`
   names (the release's file lists every setting, as comments);
4. ktc2's default.

`ktc2 --settings` lists them all, with where each value comes from.

```toml
cache = "~/.ktc2/cache"          # where fetched sources are kept

[[maven]]                        # the Maven repositories sources come from, in order
url = "https://repo1.maven.org/maven2"

[[maven]]
url = "https://maven.pkg.github.com/owner/repository"
user = "${env:GITHUB_ACTOR}"     # a text may take an environment variable
password = "${env:GITHUB_TOKEN}" # or `token = "..."`, sent as a bearer

[build]
cc = "clang"
compilerOpts = ["-march=native"] # those of KTC2_COPT and -copt are added to these
```

A module may name Maven repositories of its own, with the same `[[maven]]` tables in its
`module.ktc2.toml`. They are tried before those of the settings. A module file is shared and a
secret is not, so its `user` and `password` (or `token`) come either from the environment
(`${env:NAME}`), or from the configuration file's entry with the same `url`, as Maven's
`settings.xml` does.

### The compiler process

The first command starts a compiler process that stays for the next ones. That makes them more
than ten times faster: about 1 s for a small program instead of 13. It ends by itself after half
an hour without a command. `KTC2_DAEMON=0` does without it.

## Compilers and systems

The generated C is C11.

| System | What is checked |
|---|---|
| Windows | The whole test suite with clang and gcc; the C of every test program with MSVC. |
| macOS (ARM64) | The whole suite with Apple clang, and the showcase with SDL3. |
| Linux | The whole suite, then every program again under AddressSanitizer (on CI). |
| Android | Not there yet. |

On macOS a program can be built for both processors at once: one universal program holding an
arm64 and an x86_64 build.

- Use `--universal`, or the setting `build.macosArch` (`["arm64", "x86_64"]`, or just one;
  `KTC2_MACOS_ARCH`).
- Apple clang compiles each file for each architecture. Through CMake it is
  `CMAKE_OSX_ARCHITECTURES`, and the `sdl3` module then builds SDL3 for both instead of taking
  the system's.
- Checked on an ARM64 Mac, the x86_64 half run by Rosetta: the C interop programs and the
  showcase's self-tests give the same on both.
- Other systems ignore the setting: ktc2 does not cross-compile.

## The repository

| Directory | What it holds |
|---|---|
| `compiler/` | ktc2 itself (Kotlin, built by Gradle). |
| `modules/stdlib/` | The module every program is compiled with: the list of the standard library's files, ktc2's platform layer for it, and the C runtime. |
| `modules/` | The bundled modules: each its module file, the list of the library's files it compiles, and ktc2's own files. The library's sources are fetched by ktc2. |
| `compat/` | The `ktc2.` package for the JVM and Kotlin/Native, so a program that uses it runs there too. |
| `tests/` | Test programs, the standard library's tests, each library's own tests, and the Kotlin compiler's box tests (`tests/README.md`). |
| `examples/` | Programs for a desktop, the showcase among them. |

## Working on ktc2

```bash
./gradlew test --rerun
```

This runs the tests under `tests/` twice, and compares what they print, test by test:

- as C, compiled with `-Wall -Werror` and checked for leaks;
- on the JVM.

The tests are:

- ktc2's own tests, written with `kotlin.test`;
- the Kotlin standard library's own tests;
- the bundled libraries' own tests;
- the Kotlin compiler's box tests;
- whole programs (C interop, and programs that must be refused).

See `tests/README.md` for the details. A GitHub job runs it all on Linux, macOS and Windows on
every push.

| Document | What it is |
|---|---|
| `DESIGN.md` | How ktc2 works. |
| `PLAN.md` | What is left to do. |
| `docs/HISTORY.md` | How it got here. |
| `CLAUDE.md` | A short map of the code and of how to work on it. |
