# ktc2 - how it works

ktc2 translates Kotlin to C11. This document describes what is built, as it is. What is left
to do is in `PLAN.md`; why things are as they are, and what was tried on the way, is in
`docs/HISTORY.md`.

---------------------------------------------------------------------------
## 1. The rules
---------------------------------------------------------------------------

1. **Plain Kotlin behaves as on Kotlin/Native.** ktc2 is a native target: the front end is the
   Kotlin compiler itself (K2), so resolution and typing are Kotlin's, and what Kotlin/Native
   gives native code (`@ThreadLocal`, associated objects, `kotlin.native.*`, the platform
   libraries) ktc2 gives too, so that a library's `nativeMain` compiles as it is. Where the
   JVM and Kotlin/Native agree, which is nearly always, every test program is run as C and on
   the JVM and must print the same: the JVM is the oracle the suite checks against, for it runs
   everywhere in seconds. Where they differ, ktc2 does as Kotlin/Native (decided by the owner on
   2026-11-15; until then it was the JVM), and the test says so (an `.expected` file, or what
   `samePlatform` in `IntegrationTest.kt` takes as the same); `tools/native.sh` checks against
   Kotlin/Native itself. A difference from both is a bug in ktc2.
2. **Memory is the one difference allowed, never results.** There is no collector of cycles: a
   cycle Kotlin/Native would free is answered without changing what a program computes, by
   `weak` and `acyclic` in a module file where the library's own design makes the reference
   harmless to drop, by a bounded cache, or by the module's reaper (no known leak is kept);
   never by a weak reference that would make a program answer otherwise. Optimizations
   (escape analysis, borrowed references, devirtualization) are invisible.
3. **A ktc2 feature changes storage and cost, never behavior.** Everything ktc2 adds is in
   the `ktc2.` package and has a plain definition for the JVM (`compat/src/main/kotlin/ktc2/`), so a
   program that uses it still runs on the JVM and prints the same. Code that uses none of it
   behaves exactly as on Kotlin/Native. What stands in for a library ktc2 has not (the okio of
   kotlinx.serialization's tests) belongs to a module or to the tests, not to `ktc2.`.

What follows from them: no dialect, no annotations that change meaning, and nothing of the
JDK (a program has no `java.*`, as in Kotlin/Native; `JavaUseCheck` reports uses).

The exceptions to rule 1 that exist today are listed in section 12.

---------------------------------------------------------------------------
## 2. Pipeline
---------------------------------------------------------------------------

```
sources + library sources + generated bindings
  -> Kotlin K2 compiler, in process, with the Ktc2Extension IR plugin   frontend/K2Frontend.kt
  -> JavaUseCheck            no java.* in the program                    frontend/JavaUseCheck.kt
  -> UserCycleLint           warns about cycles made through coroutines and lambdas   frontend/UserCycleLint.kt
  -> KirImporter/BodyBuilder IR -> KIR, from main, monomorphizing        frontend/KirImport.kt, BodyLowering.kt
  -> CycleLint               warns about classes that can form cycles    backend/CycleLint.kt
  -> Devirtualize            dispatched calls -> direct calls            backend/Devirtualize.kt
  -> ListLoops               `for` over an ArrayList or a HashMap as a loop over its storage; `list[i]` and `list.size` written out   backend/ListLoops.kt
  -> RangeChecks             array accesses proven in range              backend/RangeChecks.kt
  -> ExceptionLowering       throw/try -> pending value + tests          backend/ExceptionLowering.kt
  -> EscapeAnalysis          objects to the frame, results in place      backend/EscapeAnalysis.kt
  -> ArcInsert               retain/release, minus what is unobservable  backend/ArcInsert.kt (+ Effects, BorrowedReturns)
  -> ReleaseLadders          the ways out share their releases           backend/ReleaseLadders.kt
  -> CEmitter                one .h/.c per class (short functions in the .h), ktc2_all.c, CMakeLists.txt   backend/CEmit.kt
```

- The plugin receives the module's IR after the compiler's front end and before any JVM
  lowering; when it is done it empties the module, so no JVM code is generated.
- The front end is the JVM's, with the checks taken out that only the JVM makes
  (`Ktc2InlineChecks`, a front-end session component of the plugin): the inline checks of no
  platform stand in for the JVM's, so a local `inline fun` compiles, as on Kotlin/Native
  (kotlinx-datetime has some); and the JVM's refusal of an array as the upper bound of a type
  parameter (`FirUpperBoundsChecker`) is left out: the set of the session's type parameter
  checkers is replaced, before the platform's checkers are registered, by one that refuses that
  checker (a private field of the compiler's, reached by reflection: a new Kotlin version that
  changes it leaves the check in, which a box test then shows). The JVM side of the suite compiles
  with every JVM check.
- **KIR** (`kir/Kir.kt`) is a small typed form: statements (`KLet`, `KSet`, `KFieldSet`,
  `KIf`, `KLoop`, `KReturn`...) over expressions. Calls and allocations are only ever the
  whole right-hand side of a statement, every temporary has a name, control flow is explicit.
- The importer starts at `main` and translates only what is reached. Generic code is
  instantiated per set of type arguments, where every reference type counts as `Any?`: one
  `ArrayList<Any>` serves every list of objects, `ArrayList<Int>` holds ints unboxed. A
  `@Struct` without references gets its own instantiation and is stored in place; one that
  holds references is kept in a box inside generic code and shares the `Any?` instantiation.
- Compile time is the front end reading the library sources: about 13 s for a small program
  in a process of its own (`KTC2_TIMING=1` prints the split). `ktc2` therefore keeps a process
  running between commands (`Daemon.kt`), in which the same compilation takes about half a
  second, because that process also keeps the front end's work on the library
  (`PhasedCompiler.kt`: the library is resolved once; each program is resolved as one more
  part of the compilation on top of it, and the whole is converted to IR again, which is
  fast). The library kept is the standard library with the modules of the program: the
  program's own files (those of the module named on the command line, `Project.ownSources`)
  are the part on top, its dependencies' files are resolved with the library, and the bindings
  of their `.def` files too (written only when they change, so that the library stays the same).
  Two libraries are kept, the one used longest ago given up for a third: the standard library
  alone and the one of the last program of modules. The release's demo (kotlinx.serialization,
  kotlinx-datetime, kotlinx-io) is translated again in 1.5 s after a change of one line (it was
  9 s, compiled whole each time), the showcase in 3.7 s. The
  command hands its arguments and its directory over a port of the machine itself and prints
  what comes back. The process is replaced when ktc2's own files, the Java machine or an
  environment variable ktc2 reads (`KTC2_*`, `PATH`) differ from what it was started with,
  and ends after 30 minutes without a command. `KTC2_DAEMON=0` runs each command in its own
  process; `ktc2 --stop-daemon` ends the one that stays. A program started by `--run` is
  started by the command, not by that process: it needs the command's terminal.

---------------------------------------------------------------------------
## 3. Types and where values live
---------------------------------------------------------------------------

| Kotlin | C |
|---|---|
| `Int`, `Double`, `Boolean`, `Char` (16-bit)... | the C scalar |
| `Int?` and other nullable numbers | a two-field struct: flag and value (`ktc2_Opt_...`) |
| a class, `Any`, an interface | a pointer to an object that starts with the 8-byte header |
| `String` | a pointer to `{ header, size, length, bytes[] }`: UTF-8, NUL-terminated |
| `Array<T>`, `IntArray`... | a pointer to `{ header, length, elementSize, elements[] }` |
| a `@Struct` class, a final non-generic `value class` | a C struct, by value |
| a lambda, a function reference | an object with an `invoke`; captured variables that are written live in a cell. Two references to one function that hold equal values (the bound receiver, what a local function captures) are equal and hash alike, whichever expressions made them: the closures of one function and the same kinds of values implement an interface of their own, which their `equals` (made by the importer, `referenceMember`) tests the other for, then compares their fields. A reference knows its name (`ktc2_reference_names`, written only for a program that asks one for it: `KTC2_REFERENCE_NAMES`) |
| `CPointer<T>` and the other interop pointers | `void*`, never counted |

A struct value becomes an object, its box (`<Struct>_Box`, made by `KirImporter.boxFor` and instantiated there), where
Kotlin needs one: as `Any`, as an interface it implements, nullable, or through a dispatcher of erased types (the bridge
of a lambda). A dispatcher that takes the struct unboxed answers an object of another class as Kotlin's bridges do
(`contains` false, `indexOf` -1) or throws `ClassCastException`, as it does for a class. `super<I>.f()` in a value class
is the interface's body, called on the box; any other call on a struct value is its own function, called directly.

**The runtime of each program** is built with the options its `ktc2_config.h` says, written by the emitter from what the
program has: `KTC2_THREADS` when it can start a thread (atomic counts), `KTC2_KNOTS` when a class of it is of a declared
cycle or a ring (the checks of rings and knots, the library's own: kotlinx.coroutines), `KTC2_IDENTITY_HASH` when it can
take an identity hash (`Any.hashCode`, `Any.toString`: the memory of such an object waits before reuse),
`KTC2_CHECKS_THROW`. A program without them has none of their code or branches (the owner, 2026-11-21: what a library
needs costs its users; `PLAN.md`, at its top). A new part only some programs need is a new option.

**The object header** is two 32-bit words: a count with flag bits (`KTC2_STACK`, `KTC2_WEAK`,
`KTC2_ARENA`, `KTC2_PAIRED`, `KTC2_HASHED`; `KTC2_IMMORTAL` for static objects; 27 bits of count) and a type id,
the index into the generated table of type names and `destroy` functions. The identity hash (`Any.hashCode`) is the
address; an object of the heap whose hash was taken is marked `KTC2_HASHED`, and its memory waits in a ring of 256
before it is used again, so that the next object does not get its address and its hash (`Any().hashCode() !=
Any().hashCode()`, which holds on Kotlin/Native because its collector frees later).

**Strings** keep Kotlin's meaning of `length` and `s[i]` (UTF-16 code units): constant time
when the string is all ASCII, a scan otherwise. They are UTF-8, with one addition so that a
string holds any sequence of units: half of a surrogate pair on its own is the three bytes
UTF-8 would give its number, and two halves that meet (a concatenation, a `StringBuilder`)
are written as the character they are, so equal strings have equal bytes. Such a half
leaves the program as `?` (stdout, `encodeToByteArray`), as on the JVM; a first half that
ends what is printed waits for what is printed next, as in the JVM's stream.

**Where an object is stored**, from cheapest:

| Place | When |
|---|---|
| static | string literals, `object`s, enum entries, the boxes of small numbers (every `Byte`, -128..127 as `Short`, `Int` or `Long`, characters below 128, the two Booleans, as the JVM and Kotlin/Native keep them) |
| the frame | escape analysis shows it does not leave its block: objects, arrays of constant size up to 64 elements, arrays of run-time size up to 256 bytes, strings built from templates up to 128 bytes |
| inside its owner | a `@Value` or `@Size(n)` field; a `@Struct` anywhere |
| the caller's frame | a function that returns a new object has a second form, `name__into(slot, ...)`, that builds it in a slot of the caller, when it lets that object go nowhere else: neither itself nor through an object that holds it and goes elsewhere (a job that holds the future it returns, put in a worker's queue, which another thread completes and releases: `regressions/ResultHeldByKept.kt`). A variable that is given such a result again and again while it still holds the one before (`place = place + step`) has two rooms in the frame of its function, and each call builds in the one that holds no object in use (`ktc2_slot_reuse`: the count in the header says so); with both in use the function is handed no room and makes a heap object. A dispatcher has one too when an implementation behind it has: the caller's slot is then room for the largest of the classes they build (a `union`), and the dispatcher marks it for the implementation it calls (`KFunction.slotClasses`); the implementations without such a form return a heap object as before. This is what keeps the iterator of `for (x in list)` in the frame when `list` is a parameter that receives several classes |
| an arena | allocated inside `arena(size) { }` |
| the heap | everything else |

`--warn-heap` lists every allocation left on the heap, with the reason.

An object "leaves its block" when it is returned, stored into a top-level property, an array
or a field, or passed to something that keeps it. One store into a field does not count: into
an object the same function made, which stays in the frame itself; nor does handing it to a
function that only stores it into the object of another argument (a constructor, a setter:
`Keeper(Item())` held by a local allocates neither), which is recorded per parameter
(`mParamHeld`). Inside that function the object it stores into was passed in and outlives the
call, so what it creates and stores there is not put in its own frame. The same goes for a
function that stores an argument into the new object it returns (`iterator()` keeps the list
it goes over): the argument is held by the local that receives the result (`mResultHeld`), so
a list that is filled and gone over with `for` never leaves the frame. That is what a closure
does with the variables its lambda uses, so a lambda that is only called, not kept, costs no
allocation for itself, for the objects it uses or for the cells of the `var`s it writes. The
condition is that no read of that field anywhere in the program lets the value out (returns
it, stores it, hands it to something that keeps it): `EscapeAnalysis` keeps the set of such
"leaky" fields, by name within a family of generic instantiations. Through a dispatcher an
argument is held as the implementations hold it, and leaves if it does in any of them: a
local list handed to a function that takes a `List` and goes over it stays in the frame.

Destroying an object releases what it holds, which may destroy that in turn. So that a long
list does not need a frame of the C stack per cell, `ktc2_destroy` looks at how far the stack
has grown since the shallowest destruction on the thread: past 96 KB the object is put aside
and destroyed when the stack is back (`DESTROY_STACK` in `ktc2_core.c`).

On the heap, an object of at most 128 bytes does not go through `malloc` and `free`: the
runtime keeps freed blocks in lists by size, per thread, and the next object of that size
takes one. That goes for small strings and arrays too, whose size is read from the object
when it is freed. Larger objects are `malloc`'s. `-DKTC2_NO_POOL`
makes every object a block of `malloc`'s again.

---------------------------------------------------------------------------
## 4. The `ktc2.` package
---------------------------------------------------------------------------

| | |
|---|---|
| `@Struct` on a class | held by value everywhere. Boxed when used as `Any`, an interface or nullable. May hold references. |
| `@SimpleEnum` on an enum class | its values are numbers: a C `enum` (`typedef enum { Key_A = 4, ... } Key;`). The number of an entry is its ordinal, or what it gives for the `Int` or `UInt` parameter of the constructor marked `@EnumValue` (a constant or a `const val`; an unsigned number above 2^31 is written as the negative number with the same bits). `ktc2.enumOf<Key>(number) { it.code }` gives the entry with that number or null: on the JVM it tries the entries, in C it compares the number with theirs. `==` and `when` compare numbers; the `val`s of the constructor are looked up from the number (the arguments have to be constants); `values()`, `valueOf()` and member functions work on numbers. Where Kotlin needs an object (`Key?`, `List<Key>`, `Any`, `Enum<*>`, `entries`) the value is replaced by an object kept for its entry, an ordinary `Enum` with its name and ordinal: one per entry for the whole run, so identity holds and nothing is allocated. `name`, `ordinal`, `toString()` and `compareTo` go through that object. Refused at compile time: an entry with a body, a property with a value of its own, an `init` block, an argument that is not a constant, two entries with the same number. On the JVM it is the enum it is declared as. In KIR it is a `KStruct` with one field and `enumEntries` set, which the emitter writes as the `enum`. |
| `@Value` on a type | a field with it holds the object in place. A local with it must stay in the frame: it is an error if the object could outlive the block. |
| `@Size(n)` on an array | a field with it holds the `n` elements in place; a local with it must stay in the frame. |
| `ValueArray<T>` | an array whose elements are in place. Exists because `Array<@Value T>` cannot be made safe: the annotation does not change the Kotlin type. |
| `arena(size) { }` | allocations in the block come from blocks of `size` bytes. Objects are still counted; one that outlives the arena keeps its block alive. |
| `@Weak` on a property, `WeakRef<T>` | references that do not keep their target alive; they read as null once it is gone. |
| `@Acyclic` on a property | tells the cycle warning this reference never closes a cycle. |
| `ktc2.concurrent` | `Thread`, `thread { }`, `synchronized(lock) { }`, `sleep(ms)`. Kotlin has these on the JVM only. |
| `createCleaner(resource) { }`, `Cleaner` | the way to release something that runs everywhere: Kotlin/Native's `kotlin.native.ref.createCleaner`, with `java.lang.ref.Cleaner` behind it on the JVM. In C it is a `deinit`, and in a private property it costs no object. See "Cleaners" in section 5. |

---------------------------------------------------------------------------
## 5. Reference counting
---------------------------------------------------------------------------

The rules `ArcInsert` applies:

- Parameters are borrowed: the caller keeps the object alive for the call.
- A call, an allocation or a string concatenation hands its result to the caller, counted.
- A local of reference type owns what it holds: declared null at the start of its block,
  released on every way out of it.
- A temporary (the importer's own local: the object built for an argument, `KLocal.isTemporary`)
  that is only passed to functions is released after the statement that uses it last, and a
  result nobody takes at once: what no variable of the program holds ends with its statement.
- Storing into a local, field, top-level property or array element takes a count and
  releases what was there.
- An argument that is not a local is first held in a temporary.

What is left out because nobody can observe it:

- A local read exactly once, by a store or a return, hands its count over. So does a local
  read several times at the last of its reads (`t = T(); t.init(); x.f = t`), when no loop
  lies between its declaration and that read and nothing has borrowed from it.
- A local that is another name for something held at least as long (a parameter, a local
  never reassigned, a `val` field of either) borrows: no retain, no release.
- The same for what is read from a `var` field, an array element or a top-level property,
  when nothing in the rest of the block can overwrite that place. "Can overwrite" comes from
  `Effects`: for each function, what it and everything it calls may write (each field of each
  class, elements of reference arrays as one, each top-level property). C written by the
  program may write anything; so may starting or joining a thread and entering or leaving a
  monitor, since another thread's writes come through there.
- A function that stores a parameter as it is, in a statement of its body that is not inside
  a branch or a loop (`this.next = next`, with no read of the parameter after it), has a second
  form `name__o` in which that parameter is owned like a local: the store takes its reference
  over, and a way out before the store gives it up. A caller at its last use of what it passes
  calls that form and keeps nothing; for the other owned parameters of the same call it takes
  a count to give. Only for calls that name the function: a dispatcher has no such form.
- "Last use" includes a local that is given another value before anything reads it again
  (`head = Node(i, head)`): what it holds is handed over and the local is cleared, so the
  assignment finds nothing to release. This holds inside a loop too.
- A `var` that goes down a structure (`node = node.next`) does not count the objects it
  passes: every value it is given is read, through fields and elements only, from itself or
  from something that holds its object for the rest of the block, and nothing in the rest of
  the block writes a field it follows (`canWalk`). Each object then hangs on the one before.
  Not when it starts from a local at its last use: that one hands its reference over, and the
  walk gives up each object as it leaves it, which is cheaper than giving up the structure
  whole at the end. Not from a temporary either: `var x = T(); x = null` gives up at once.
- A way out of a block (the `return` after a call that failed) does not release the locals
  that no statement before it assigned: they still hold the null they were declared with.
- When something later in the block does overwrite the place, the local may still borrow up
  to its last use, if nothing before that overwrites it: in `x.f = g(x.f)` the old value is
  only needed until `g` returns, and the store comes after. Nothing may in turn borrow from
  such a local.
- A function that only hands out what something else keeps (`list[i]`, a getter,
  `iterator.next()`) has a second form whose result is not counted: `name__b`, or `name__m`
  for a dispatcher where only some implementations qualify. The `__m` form takes one more
  argument, the address of a variable of the caller: `x = List_get__m(list, i, &keep)`. When
  the implementation behind the call borrows, `keep` stays null; when it returns an object of
  its own, that object is also put in `keep`, which the caller releases with the block. See
  `BorrowedReturns`.

Counts are plain until the program starts its first thread, atomic after, and always plain
for objects in a frame.

**Cleaners.** What runs when an object ends is a cleaner: `ktc2.createCleaner(resource,
action)` returns a `Cleaner` whose end runs `action(resource)`. It is the signature and the
rules of Kotlin/Native's `kotlin.native.ref.createCleaner` (the action uses nothing from
around it; a resource that refers back to the holder of the cleaner leaks), with
`java.lang.ref.Cleaner` behind it on the JVM. The three targets differ only in when: C at the
last release, Kotlin/Native and the JVM some time after, on another thread, perhaps never.
There is no other way: ktc2 had a `Deinit` interface of its own, as Swift's `deinit`, which
was removed for this one that every target has.

In C:

- the action runs once, on the thread that gave up the last reference, before the fields of
  the object are released, wherever the object lives (heap, frame, arena). A variable holds
  its object to the end of its block unless it handed it on; a temporary to the end of its
  statement;
- an exception that leaves the action is reported as an uncaught one. An exception already in
  flight is set aside for the call, so the action runs normally while a function that threw
  is being left;
- a weak reference to the object reads null from the moment the count is zero;
- what is still alive when the program ends (held by a top-level property or an `object`) is
  not cleaned: `main` calls `ktc2_ending()`, which waits for the other threads and switches
  the calls off, before it releases those;
- a `@Struct`, a value class or a class held in place by `@Value` cannot have a cleaner: those
  are copied, and a copy has no last reference (an error from the importer).

The general case is a small object the runtime calls when it ends (`ResourceCleaner` in
`Ktc2Lifetime.kt`, which implements `ktc2.internal.Deinit`: the runtime's own interface, not
one for programs). The usual case has none:

```
class Wrapper {
    private val resource = Resource()
    private val cleaner = createCleaner(resource) { it.dispose() }
}
```

A `private val` that nothing in the class reads, initialized by `createCleaner` with a lambda
without captures, is folded into the class (`foldedCleaner` in `KirImport.kt`): the lambda
becomes a function `Class_property__clean(resource)`, and `KClass.cleaners` lists it with the
field the resource is found in when the object ends. When the resource is a `val` property of
the class, as above, that is the property's own field and the cleaner takes no room: a `val`
still holds what it held when the cleaner was declared. For any other resource (a constructor
parameter, a `var`, an expression) the field of the cleaner holds it instead. `settleDeinit`
then writes `Class__ends(self)`, which calls each action with its field, the most derived
class first, and makes it `KClass.deinit`: what the runtime calls (`ktc2_destroy`, through
`ktc2_TypeInfo.deinit`) when the count of an instance reaches zero. Nothing after the
importer knows of cleaners: the runtime, `Effects` and the emitter see a class with a
`deinit`.

For counting, the consequence is that giving up a reference can run the program's code.
`Effects` accounts for it: in a program that has a cleaner, every statement that may give up
a reference (a store over an old value, a local that ends with its block, a result nobody
takes, a runtime function handed references) writes what all those functions write, unless
the type rules it out (a string, an array of numbers, a class whose objects hold only such
things, with its subclasses and the other instantiations of the same generic class). A
program without one is counted exactly as before. The early release of a temporary is the
one release `Effects` does not place: `ArcInsert` leaves it to the end of the block when the
object may have a cleaner and a local that borrows from a writable place is still in use
(`mPlaceBorrowers`).

**The ways out share their releases** (`ReleaseLadders`, after `ArcInsert`). `ArcInsert` writes
in front of each `return` the releases of everything still held, and a call that can throw is
followed by such a way out: a function that holds n objects and calls n times had some n * n / 2
releases. A way out that returns a constant (the zero of the type after a failed call, or nothing)
now jumps into a ladder of releases written once, the last object made first, each step falling
to the next, down to the `return`. Two ways out that release the same objects last share those
steps: the ways out are a tree read from the `return` back. A step stands at the end of the block
that declares its object, so that the object, and the stack slot it may be in, is still in scope:
an inner block's steps go on to the outer block's with a `goto`, which only ever goes forward or
out of a block. Left as they are: coroutines (`CEmitter` takes their ways out apart), and the
`else` of a chain of tests, which `flatChain` writes at one level. A `return` of a computed value
keeps its releases. In the showcase: 8,345 ways out, releases in the C 49,298 to 21,981, the C 4 %
smaller, the program 3 %; the counts and times of `tools/bench.py` unchanged. `KTC2_SKIP=ladders`
leaves it out.

**Cycles** are not collected, but for one shape. Two objects that hold each other through their
own fields (an object and its `inner` object, or the lambda in one of its properties that calls
its members, or two objects whose `var`s point at each other) are freed when nothing else holds
them: `CycleLint` lists those cycles of two in `KClass.pairCycles`, one entry for each pair of
classes the two fields can hold (the runtime compares the partner's class exactly), and for each
field of one that may hold the other with each field of the other that may hold it back (a cache's
`posValue` and `negValue`); the library's classes too. Objects of such a class carry `KTC2_PAIRED` in their header, and a release that
leaves no more references than the class has pairs calls `ktc2_pair_check`, which asks the
class's `__collect`: when every reference left is held by a partner that it alone holds, the
partners give theirs up without a release and the object goes, taking them with it. It is exact:
nothing is freed while a reference from outside is left, so nothing a program can see changes.
A partner may be held by more than one field of the object (a delegate kept in a property of its own and in the field
of the property it delegates, `var b by bDelegate`): its count is then compared with all of them.
`__collect` reads each field once and tells its partners apart by a `switch` on the class (a field typed with a base
class pairs with each subclass: some 60 for a node of Regex, which as one test after another took MSVC's optimizer
minutes a function), and `__pair` calls the partner's `__collect` the same way.
In a program with threads (`KTC2_THREADS`) the same, once threads run, with one more rule: a release that brings
the count of a paired object down to its number of pairs or less (its end, nearly always) is made, and its check
run, one at a time (`ktc2_release_paired`: a flag, and the runtime's lock, under which no weak reference is
read); every other count of a paired object moves with one atomic operation as any object's (a retain, and a
release that leaves more than that, by compare-and-swap). It stays exact: nothing brings a count to where a
check looks without that step, a thread waiting for it still holds the reference it gives up, and no thread
can take a new reference to an object of a cycle without holding one already, which its count would show. The
objects are destroyed after the step (`tests/ktc2/threads/PairCyclesThreads`). It was a step for every
release of a paired object before (2026-11-18): with kotlinx.coroutines' coroutines paired, 100,000 `async` on
`Dispatchers.Default` took twice as long and 20,000 cancellations four times; now about what they take unpaired. A cycle longer than two that is a library's design
is declared by its module, as `KTC2_CYCLES=1` names it: `cycles = ["A.f -> B.g -> C.h"]` (C's `h` holding the A).
A step may be `lambda.self` (or an object expression's `<no name provided>`), which has no name of its own: it
stands for each lambda the field before can hold that has that field, holding the class of the next step, a cycle
for each. A class named in a step is each class of that name: a generic class is one for each kind of type argument
(`CancellableContinuationImpl` of objects, of `Int`, of `Boolean`), and the cycle holds for every combination of
them (`regressions/declared-cycle-instantiations`). A `*` in the class of a step stands for any characters there:
kotlinx-serialization declares `*.$serializer.descriptor -> PluginGeneratedSerialDescriptor.generatedSerializer`, the
serializer the plugin writes for a generic class and its descriptor, made for each type argument.
It is the same mechanism, a `KPairCycle` with the steps between (`via`): each class of the cycle gets it from its own
place, its objects carry `KTC2_PAIRED`, and the check follows the cycle, each object on the way held by the one before
it alone and the last one's field holding the first; then the cycle is cut there and the first object released, which
frees them all. Exact as for a pair: nothing is freed while anything else holds one of them. A field that is an atomic
held in place is read through its cell (`ktc2_AtomicRefCell`). kotlinx.coroutines declares one: a coroutine that ended
with an exception keeps it as its state, and the exception names the coroutine
(`JobSupport._state -> CompletedExceptionally.cause -> JobCancellationException.job`).
A structure that is a ring of any size (a circular list) is declared by its classes, its head first:
`rings = ["Head: Node, Other"]`. A release that leaves its head few references (`kRingReferences`) gathers
the objects of rings it reaches (`ktc2_ring_collect`, at most 32, through `<Class>__ring_refs`: each
reference and where it is, a field or an atomic's cell); when every reference each has left comes from them,
the references that are not those each was found by are dropped without a count, which leaves a tree, and the
head is released, which frees it. Same exactness as a pair (a thread walking the list holds one of its
objects), in the same step. Only the head is looked at from the start: the other objects of a ring
(`ktc2_TypeInfo.lazy`) carry `KTC2_PAIRED` only once a check found its head alone and them held from outside
(a handle someone keeps), so that their last release finds the ring; a ring in use costs nothing.
`KTC2_RING_TRACE=1` in a debug build says why a ring is not freed and who holds it. kotlinx.coroutines
declares the lists of a job's handlers (`LockFreeLinkedListHead: LockFreeLinkedListNode, Removed`): on
`Dispatchers.Default`, 20,000 cancellations take about 0.2 s instead of 0.1 s without it (a check when
each job's list goes), 100,000 `async` the same.

**The reaper** (`PLAN.md`, "Who answers a cycle", rule 3). A check made by a release starts from the object whose count
came down, while something still holds part of its group; when the last outside holder lets go later, nothing comes down
where a check looks, and a group of declared cycles can be left (a producer, its channel and the exception that is both
the producer's final state and the channel's cause). A module that knows when its objects may be left so gives them to
the runtime's reaper (`ktc2.internal.reapLater`, `ktc2_reapLater`): kept through their weak cells, which hold nothing.
`ktc2.internal.reap` (`ktc2_reap`) checks each, at points the module chooses, and the program once more when `main`
returns (`ktc2_reapEnd`, which then gives up the cells of what is still held). Its check is a trial deletion over the
objects of rings and knots reachable from the one kept (`group_reap`): those held from outside are alive, so is what they
reach in the group, and the rest, when the one kept is in it, is held by nothing else: its references to one another
are dropped without a count and each is released once (unlike a release's check, a member held from outside that leads
back to nothing does not keep the group: a channel's segment that other channels share). Only from an object whose count
is no more than its own cycles hold, as a release checks, and under the same lock: a group another thread uses is not
walked. All of it is compiled only into programs with declared cycles or rings (`KTC2_KNOTS`). kotlinx.coroutines gives
the reaper each job that ends with an exception (`JobSupport.kt.edit`) and reaps between the events of `runBlocking`'s
loops and when they end (`Builders.native.kt.edit`); its scopes let go of their caller's continuation once they resumed it
or gave it their result (`Scopes.kt.edit`, `ktc2TakeCaller`), and a lazy coroutine cancelled while it was made lets go
of its block (`Builders.common.kt.edit`). The reaps between events walk as a release's check does (32 objects, on the
stack: they are frequent); the last one comes once `main` has given up its globals and objects, with no other thread
left, checks every object kept whatever its count, and also goes through arrays of references (a library's structure
kept in arrays), with room for 1,024 objects on the heap, an object never freed (a static, a constant array) counted
as outside. kotlinx.serialization gives it
each `PluginGeneratedSerialDescriptor` (`PluginGeneratedSerialDescriptor.kt.edit`), whose descriptor of a type that
contains itself reaches its own serializer again: the module declares the classes of those rings (`rings`). A node of a lock-free list removed while the next one was removed too keeps
it as its previous (a remover fixes no link of a removed node): the two may be left holding each other outside any list,
and the remover gives its node to the reaper there (`LockFreeLinkedList.kt.edit`, only under contention). The reaps
between events go through the list once as many were asked for as it holds (`ktc2_reap`): a cost for each event that
does not grow with what is kept. A broadcast channel's subscriptions reach it through a holder the module declares weak
(`BroadcastChannel.kt.edit`, `Ktc2BroadcastReference`).
Declared cycles and rings can hold one another in more than one cycle: a knot (a job whose result is one of its own
handlers, boxed as its state, which names the job, while the node `await` left in the job's list names it too). Each
class of a declared cycle is then of a group as well (`KClass.isKnotMember`, `ktc2_TypeInfo.knot`): its check, when
its own cycle holds it and something more does (`__collect` returns -1), walks over the classes of knots and rings
(`ktc2_knot_collect`); and the check of a ring that failed from a node that is of a declared cycle too, held by
nothing outside the ring, walks again over both, within 12 objects. A busy node is held by its job, from outside:
its check stays the ring's, and the cost of rings is what it was. `CycleLint` warns at compile time about the other classes that can reach
themselves through strong references; `@Weak` (on a property, or on an `inner` class for its
outer reference), `WeakRef` or `@Acyclic` answer the warning. It
follows the declared types of fields, and a cycle needs a `var` on the way, or a field the owner
gives an object it makes and hands its own `this` to: an `inner` object (`val key = Key()`), a
lambda or an object expression that captures `this` (`val handler = { update() }`), `Child(this)`.
`UserCycleLint` (on the IR, the program's own files only: not the stdlib's nor a bundled module's) warns about the cycles
a program makes through coroutines and lambdas, which no field's type shows, and which the program can avoid with the
API as it is (`PLAN.md`, "Who answers a cycle", rule 4): the continuation of a coroutine (the parameter of a
`suspendCoroutine { }` block) kept in a variable the coroutine captures or in a property of an object it holds (one it
captures, or the receiver of a `suspend` lambda), never cleared in the file; a lambda that resumes it put into a
collection such an object keeps and that the file never drains; a `var` given what a call returns when the call was
handed a lambda that uses that `var` (a registration whose handler disposes of itself); a property given what a call or a
constructor returns when it keeps a lambda that uses the object (`DeepRecursiveFunction`, a `lazy` whose value keeps such
a lambda). A call keeps a lambda when its parameter is a `vararg`, a constructor's parameter that is a field, or is stored,
returned or handed on to what keeps it (three calls deep); a job (`launch`, `async`) lets go of its block once complete,
a builder that calls its lambda keeps nothing, an inline function's object is a pair the runtime frees. Each warning says
what to write; `--no-warn-cycles` silences both lints, and the warnings of a compilation are also in
`<out>/user-cycles.txt`.
Those are found in the bodies (`let t = new C; t.outer = self; self.key = t`), and a field typed
as a function or an interface is then followed to the class stored in it
(`tests/integration/process/SelfCycles`). A field typed as an interface or `Any` is also followed to the
class of a value stored in it whose class is known (`left.other = right`), and to the caller's own
class when a member keeps one of its parameters there and the caller hands it `this`
(`PluginGeneratedSerialDescriptor(name, this)`, kotlinx.serialization's serializer and its
descriptor; through a superclass's constructor too): `tests/ktc2/memory/InterfacePairCycles`. A
warning names the property to mark `@Weak`: the one that leads back to where the cycle starts (an
`inner` class's outer reference: `@Weak inner class`; a lambda's capture: a `WeakRef` in it).
`KTC2_DEBUG_CYCLES=1` reports the library's own cycles too.

`Regex` is Kotlin/Native's engine (Harmony's), whose graph of a pattern has cycles of three
objects (a quantified group's end points back at its quantifier): a cleaner that Gradle adds to
Native's `Regex.kt` as it unpacks it calls `breakPatternCycles` (`Ktc2RegexCycles.kt`) when the
`Regex` ends, which cuts the `next` of every set and what a class of characters built with an
operation (`&&`) holds back; a match result holds its `Regex`, so nothing uses the graph then.

Checking it: test builds define `KTC2_LEAK_CHECK` (a report at exit of objects still alive,
and freed objects are overwritten so a wrong borrow fails) and `KTC2_ARC_STATS` (counts of
allocations, retains and releases, written to `build/integration/arc-stats.txt`).
`KTC2_DEBUG_BORROW=1` explains why something was or was not borrowed.

---------------------------------------------------------------------------
## 6. Calls, classes, exceptions
---------------------------------------------------------------------------

- **Inheritance**: a subclass struct starts with its superclass struct.
- **Virtual and interface calls** go through a generated dispatcher: a `switch` on the type id
  that calls the implementation of that class directly. Only classes the program creates
  appear in it. `is` and `as` are tests of the same id. There are no vtables but one kind of table: a
  dispatcher of `invoke` of a function type (`Function2`, one for each signature it is called with) has a case
  only for the closures of its own signature. A closure of another one (a lambda instantiated with objects,
  reached through `(Any, Int) -> Int?` by erasure or a cast) is still one of its targets for the passes, but in C
  it is called through its erased bridge (`<lambda>_invoke__erased`, objects only, a dispatcher of one class with
  its checks), found in `ktc2_erased_invoke<N>[type id]` (`ktc2_main.c`) by the dispatcher's `default`, the
  arguments boxed and the result unboxed there (`KFunction.erasedArity`, `KModule.erasedBridges`). Each
  dispatcher had a case with its adapters for every such closure: 3,120 in one of `Function2` for every test as
  one program, 6 minutes of clang's `-O2` each.
- **A dispatched call becomes a direct one** (`Devirtualize`) where the program shows its
  target: one class implements the method, or the class of the receiver is known. The class
  of a value is followed through the whole program, from the allocation through locals,
  parameters, fields, top-level properties and results: a property declared `List<T>` that
  only ever receives an `ArrayList` is known to hold one. The passes after it then see an
  ordinary call: it may not throw, its result may be built in the caller's frame, and it can
  be inlined. This is what keeps the iterator of a `for` over a list in the frame.
  A parameter that receives several classes says nothing by itself, so a small function is
  copied for the calls that pass an object of a known class (`name__c0`, at most four): in
  the copy the parameter is of that class and the calls on it are direct. `total(values:
  List<Int>)` called with an `ArrayList` and with other lists has one copy for the
  `ArrayList` and stays as it is for the rest.
- **Exceptions** are checked propagation: `throw` parks the exception in a thread-local slot
  and the function leaves; after a call that can throw, the caller tests the slot and leaves
  in turn, releasing what it holds. A `try` is a `KTryRegion` in KIR, which `ExceptionLowering`
  turns into a loop that runs once: leaving it is a `break`. There is no `setjmp`. A `return` or a
  `break` that leaves a `try` with a `finally` runs a copy of the `finally` where it jumps; that copy
  is a region marked `escapesFrom` the `try`'s, written in place, from which an exception goes to the
  handler around that `try`, past the ones whose `finally` blocks have run already.
- **Special bridges**: a collection's member that takes anything (`get`, `containsKey`, `containsValue`, `remove`,
  `contains`, `indexOf`, `lastIndexOf`) whose override takes less answers the default (null, false, -1) for what the
  override cannot take, without calling it, as the JVM's and Kotlin/Native's bridges do: the dispatcher answers an
  argument of another class or interface (the override's parameters' `boundClass`, `boundInterface`), and a function
  made for the override (`KirImporter.specialBridgeFor`, `__special`) answers a null it does not take, with the default
  of the interface's member (a number the override returns is then one that may be null, for `get` of a `Map<Any, Int>`);
  an override that takes `Nothing` (`indexOf(element: Nothing)` of a `List<Nothing>`) takes nothing, and its bridge always
  answers the default. Any other member reached through a
  view that erases a type argument throws ClassCastException for an argument the override cannot take: the
  dispatcher checks it, and so do its forms (`__b`, `__m`, `__into`: `wrongClassThrower` copied).
- **A number compared with an object**: `number == object` is the number's `equals` (the object is a box of that kind
  holding that value), whatever the object's own `equals` says; `number === object` compares the number's box with
  the object, which holds only for the boxes kept for booleans and small integers, as on the JVM.
- **An object cast to a number** (`value as Int`, `value as Int?`) tests the kind of its box and throws a
  ClassCastException the program can catch; only then is it unboxed (an unboxing of a box of another kind ends the
  program, `ktc2_fail_cast`: what an implicit unboxing of an erased value still does).
- **Casts to a type parameter** (`x as T`) check what the code is made for, `T` as it is there,
  when the value is used, and only what `T`'s bound says when it is dropped (`this as R` as a
  statement), as Kotlin checks where `T` is erased; `T : Any` refuses null. The result of a
  function that returns `T`, made once for objects, is checked where its caller expects a narrower
  type, as Kotlin checks an unchecked cast where it is used. An array cast to an array of a narrower
  element type (`values as Array<Data>`) has each element checked at the cast (`checkArrayElements`):
  ktc2 keeps the element type and reads an element without a check, where Kotlin/Native erases it and
  checks at the read; the ClassCastException comes earlier, never a String read as a `Data` (the owner,
  2026-11-23; `tests/integration/native/ArrayCastElements`, whose `.expected` is Native's: the JVM's
  arrays know their type and refuse every such cast). A safe cast to a type parameter that is not reified
  (`a as? T`, `T : I<T>`) tests its first bound, which Kotlin erases `T` to: null for what is not an I. A cast to a
  reified `T` that is a number (`x as T`, `T` = Int) tests the box, as `x as Int` does.
- **A class's type argument nothing gives** (a member of `IcLong<T : Long>` reached through a `T` erased elsewhere) is
  `Any?`, or the bound when the bound is a number: an instance can only hold that, laid out as a number, and a view as
  `IcLong<Any>` would read its field as an object (`unknownArgument`).
- **A class declared in an inline function with reified type parameters** (`object : I { ... T::class ... }`) is a
  class of its own for each expansion, as a local class always is; its members read the reified parameters as that
  expansion has them (`mLocalReified`), where the class's own arguments are erased to `Any`.
- **The companion object of a class** is made by the first object of the class, after the constructor's arguments
  are evaluated and before its allocation, as Kotlin/Native initializes a class; the JVM does it before the arguments
  (`tests/integration/native/ClassInitializerOrder`).
- **An instance of an annotation class** (`Anno(1, "a")`) has the members Kotlin/Native's lowering gives it:
  `toString()` as `@pkg.Anno(x=1, s=a)` (arrays by their contents, an unsigned array by its own `toString`), `equals`
  member by member (arrays by their contents) and `hashCode` by the JVM's rule. `AnnotationMembers.kt` gives the class's
  fake overrides of `Any`'s members bodies in IR before the import, which call `annotationToString`, `annotationEquals`
  and `annotationHashCode` of the platform layer. An annotation class of the standard library is not compiled: it
  cannot be instantiated yet.
- **A data class's own `equals`** compares a floating member as `Double.equals` does (NaN equals NaN, 0.0 is not
  -0.0), a `Double?` too; `==` written out on `Double?` compares as numbers.
- **A failed cast's message** is Kotlin/Native's, "class A cannot be cast to class B" (`throwClassCastOf`): A is
  the class of the value at run time (`ktc2_classShownName`), B the class cast to, named by the importer
  (`nativeClassName`), a local class by its function (`main$Local`) as `LocalClassNames` names it. `x as Nothing`
  throws NullPointerException for null and ClassCastException for anything else. A C address (`NativePtr`,
  `CPointer`) is of every address type: its casts and type tests only ask whether it is null. A number cast to a
  number of another kind is its box cast (ClassCastException); `x as (T & Any)`, and `x as T` where `T : Any`, refuse
  null whatever `T` stands for.
- **A property delegated to the object itself** (`val s: String by this`) keeps nothing in its delegate field, which
  would hold the object (a cycle of one): the field is read as the object (`isDelegatedToItself` in `BodyLowering`).
  The global of a top-level property has a name of its own even when another of the package has the same name (two
  extension properties `val O.prop` and `val K.prop`).
- **A property reference** (`::top`, `Class::property`) is a `Reference0` or `Reference1` (`MutableReference0`/`1` for
  a `var`) of the platform layer: a `KProperty0`/`KProperty1` (`KMutableProperty0`/`1`) that reads and writes through the
  functions it holds and knows its name; the rest of `KProperty` (its type, its getter object, its annotations) fails,
  as there is no reflection. Calling it (`(::top)()`) and `get()` are its function type's `invoke`.
- **A class as a value** (`Name::class`, `x::class`) is a `ClassReference` of its name; one of an
  interface knows it is one (`interfaceReference`), which kotlinx.serialization asks (`isInterface`, an
  edit of its `Platform.kt`) to give an interface a `PolymorphicSerializer` at run time, where Kotlin/Native's
  plugin gives it at compile time.
- **A lambda that captures nothing** is one object, a static of its closure class, as on
  Kotlin/Native and the JVM: the same each time it is met, with nothing allocated.
- **Captured values reached through nesting**: a local class captures the local functions it
  calls, as a lambda does (a field holding the function's closure); a closure that creates a local
  class captures what that class does; and a value that is not a local of the code that needs it is
  read from the objects it runs on, through the captures of each (`outerBinding`: an object
  expression inside a method of another, a lambda in a local class's superclass call). A member of
  a local class that is asked for before its declaration is lowered (a function that returns an
  object expression, called by the object around it) waits for it in the queue of bodies, and the
  declaration takes the class that use made. A class whose superclass is a local class captures
  what that class does, and its constructor stores those values, or the outer object of a
  superclass that is an `inner` class of another class, in the superclass's fields before calling
  its constructor (`storeSuperCaptures`): the allocation site fills them only for the class it creates.
  A class that creates a local class declared outside it captures what that class does too, and a
  captured `var` held by an object the code runs on is written through its cell there.
- **A property initializer of the default value** (`false`, `0`, `0.toByte()`, `null`; not `-0.0`, nor `0` for a
  boxed `Int?`) is left out, as the JVM and Kotlin/Native do: a value a superclass constructor stored through an
  override stays (`isDefaultValue` in `lowerInstanceInitializer`). Every object starts zeroed, on the heap, in an
  arena or in the frame.
- **`Unit` and `Nothing` as values**: a property of type `Unit`, a field or a global, holds the one `Unit` object; a
  call that returns nothing given where an object is wanted runs, then gives that object (`coerce`), and so does
  `return Unit` in a function of an object type. `x is Nothing` is false and `x is Nothing?` a null test. A call of type
  `Nothing` to a function that does not declare it (`fun <T> f(): T`, `T` inferred as `Nothing`) is followed by
  `throwNothingValue()`, which throws `KotlinNothingValueException` if it ever returns, as Kotlin does on every back end.
- **Constants the compiler folds**: `trimIndent()` and `trimMargin()` of a constant are the constant they give
  (`constantTrim`), so two calls give one object, as Kotlin folds them.
- **`@Volatile`**: a property of a number or Boolean, global or field, is read and written with `KTC2_VOLATILE_LOAD`
  and `KTC2_VOLATILE_STORE` (sequentially consistent `__atomic_load` and `__atomic_store`; with MSVC a volatile access
  between full barriers), so a thread that waits on it sees what was written before it, as in Kotlin. One that holds
  an object is not yet (`PLAN.md` 2.3).
- **`==` of numbers**: two numbers of different kinds (only through type parameters, or an `Any` known to be one) are
  `equals` of their boxes, false; a number that may be null compared with a number computed by a call (`b?.x == f()`)
  is false when it is null, without the call, as on Kotlin/Native (`lowerEquality`).
- **The checks of the language** (array and string index, integer division by zero, null
  assertion, casts) throw the Kotlin exceptions. `--checks=abort` makes index and division
  failures end the program instead. An array access in the loop of `for (x in array)`,
  `for (i in array.indices)`, `for (i in 0 until array.size)`, `Array(n) { }`,
  `while (i < array.size) { …; i++ }` or `for (i in array.size - 1 downTo 0)` is known to be
  in range and carries no check, and so is an index a constant away from the counter when the
  bounds of the loop leave room for it (`a[i + 1]` under `i < a.size - 1`, `a[i - 1]` from
  `i = 1`) (`RangeChecks`).
- **An assignment whose right-hand side fails** leaves its target as it was.
- **Objects, enum classes and the top-level properties of a file** are initialized on first
  use, as Kotlin says. When an initializer only computes and stores, it runs at startup
  instead and costs nothing later. First use from several threads is synchronized. An enum
  class's companion object is made right after its entries, and touching the companion makes
  the entries first, as the JVM's class initializer does.
- **`@ThreadLocal`** (`kotlin.native.concurrent`) is as on Kotlin/Native: a property or an
  `object` marked so is the thread's own (`KTC2_TLS` storage, with the flags of its
  initialization), initialized the first time each thread uses it, without a lock: the
  properties of a file that are so have an initializer of their own, apart from the file's
  others. What they hold is given up when the thread ends (`ktc2_thread_end`, a function `main`
  writes and sets), and by `main` for its own thread at the end. On the JVM, where it does not
  exist, a test of it has an `.expected` file (`tests/integration/native/ThreadLocals`).
- **atomicfu's atomics are fields of their owner**, as atomicfu's compiler plugin makes them: a
  property of type `AtomicRef`, `AtomicInt`, `AtomicLong` or `AtomicBoolean` is held in place (the
  importer makes it as `@Value`, `KirImporter.inlineSizeOf`), and its default getter read from another
  class is a read of the field (`BodyLowering.atomicFieldRead`). The atomics are ktc2's own
  (`modules/atomicfu/Ktc2AtomicValues.kt`, in the place of atomicfu's `AtomicFU.kt`): a number in its
  one field, changed with the C compiler's atomic operations (`ktc2_atomicIntCell`), a reference in a
  Long that the runtime counts (`ktc2_AtomicRefCell`, `ktc2_atomicRefLoad`...), each atomic its own lock:
  the lowest bit of what it holds, which an object's address never has, taken while the count of what is
  read is taken (no store can give it up in between). Two atomics never wait for each other, and nothing is
  allocated: it was the monitor table, with an entry made and freed at each operation.
  An atomic held in place knows its owner (`ktc2_atomicRefPlace`, written where the field is set) and
  holds that one without a count: a reference from an object to itself can never keep it alive, and a
  node of a list that points to itself (`_next = atomic(this)`, an empty circular list) is freed as any
  object. Before, each atomic was three or four objects (atomicfu's, `kotlin.concurrent`'s, and an
  `IntArray`), and an object that referred to itself through one was a cycle of four. Escape analysis
  knows that the monitor and the atomic operations keep nothing of what they are given (`kKeepNothing`).
- **Workers** (`kotlin.native.concurrent.Worker`, `Future`; `Ktc2Workers.kt`) are as on Kotlin/Native,
  whose C++ (`Worker.cpp`) is written again in Kotlin: a queue of jobs worked through by a thread
  started for the worker, or by the thread that asked for `Worker.current` when it parks or processes
  its queue; a delayed job joins the queue when its time comes; a termination waits for the delayed
  jobs unless told not to, and the jobs left behind it are cancelled; `waitForMultipleFutures` waits on one
  monitor that every change of a future's state notifies. A thread waits on the monitor of the queue's lock and is woken by the
  runtime (`ktc2_monitorWait`, `ktc2_monitorNotifyAll`: the monitors of `synchronized`, with a
  condition and a count of notifications). A worker's thread does not keep the program running
  (`ktc2_threadUnwaited`): when `main` returns, a worker that waits for a job is ended
  (`ktc2.internal.endWorkers`, which `main` calls when the program has workers) and gives back what
  it holds; one in the middle of a job (the event loops of kotlinx.coroutines' `Dispatchers.Default`)
  ends with the process, as on Native, and the program then gives up neither its globals, which that
  thread may still use, nor makes the leak check. `tests/integration/native/Workers` has Kotlin/Native's
  output as its `.expected`.
- **Native's runtime API in Kotlin**: what Kotlin/Native gives native code and does in C++ or as intrinsics is
  written in the platform layer after its sources, each file saying which: `Ktc2BitSet.kt` (Native's public `BitSet`,
  also the regex engine's), `Ktc2TypedArrays.kt` (`ByteArray.getIntAt`..., little-endian as on every Native target),
  `Ktc2Blob.kt`, `Ktc2MutableData.kt`, `Ktc2NativeAtomics.kt` and `Ktc2NativeAtomicArrays.kt` (the atomics of
  `kotlin.concurrent`, each over one of `kotlin.concurrent.atomics`; `AtomicNativePtr` keeps the address in an atomic
  Long), `Ktc2Random.kt` (`Random.Default` is a generator of each thread, Native's, seeded from one shared sequence).
  Their tests are Native's own (`tests/stdlib/nativeTest/`).
- **Monitors** (`synchronized`, and the workers' queues) are in a table of 64 buckets, each with a lock of its
  own and its own conditions: the monitors of two objects meet only in the same bucket, and a notification
  wakes only the threads waiting in it. With one lock and one condition for all (before 2026-11-18), eight
  workers woke one another on every job and queued for that lock: 100,000 `async` on `Dispatchers.Default`
  went from 4.6 s to 0.7 s.

**Coroutines** are done as on Kotlin/Native: a `suspend` function is a state machine, not a stack
of its own.

- A `suspend fun f(a): R` is `f(a, completion): Any?` in C: it takes the continuation that waits
  for it last, and returns its result as an object (`Unit` as the Unit object) or
  `COROUTINE_SUSPENDED`. A `suspend` function value is the `FunctionN` with one more parameter,
  the continuation, as on the JVM (a test or a cast against `SuspendFunctionN` tests that).
- A function whose every suspension is its last action (`return g()`, `yield` of the sequence
  builder, `suspendCoroutine { }` as a function body) keeps nothing while it waits: it hands its
  completion on and returns `COROUTINE_SUSPENDED` when the function it called does
  (`suspendsOnlyAtTail` in `frontend/Coroutines.kt`, an analysis of the IR that errs towards
  "not the last").
- Any other is a class made for it (`KirImporter.newCoroutineClass`) that extends the platform's
  `ContinuationImpl`: its parameters are fields, and its `invokeSuspend` is the body as a state
  machine (`KFunction.coroutine`). `f` makes the object and runs `invokeSuspend` from the start.
  A `suspend` lambda is such a class too: the closure object is one instance with only the
  captured values; its `invoke` and `create` copy it with the parameters and the completion.
  `BaseContinuationImpl.resumeWith` (the platform's, as Kotlin/Native's) runs the machines. A
  machine that ends in its first run, with a value or an exception, is resumed by nobody: the
  function that made it then lets go of the continuation it intercepted there
  (`coroutineRanThrough`), as `resumeWith` does after a later run. Kept, the intercepted
  continuation (kotlinx.coroutines' `DispatchedContinuation`) and the machine would hold each other.
- A suspension point is plain KIR made by the importer: the call, then
  `if (r === COROUTINE_SUSPENDED) { if (suspend point N) return COROUTINE_SUSPENDED; r = coroutineResult(result) }`.
  `coroutineResult` throws the exception the coroutine is resumed with, so `ExceptionLowering`
  puts its test after it like after any call, and a `try` around a suspension works. The exit is
  not a Kotlin `return`: no `finally` runs.
- The C emitter writes the machine as the structured code it is: `invokeSuspend` starts with a
  `switch` on `label` that jumps (`goto`) to `resume_N`, right after the exit of suspension N
  (C allows a jump into a block). Every local of the body is a field of the coroutine object
  (`KField.isFrame`), so no jump skips a C declaration, and what a local holds is there when
  the coroutine comes back.
- Counting: the exit is a real `return`, so `ArcInsert` puts in front of it the releases of what
  is owned at that point. The emitter does not run them there: they are the case N of a cleanup
  in the class's `destroy` (`KCoroutine.cleanups`), for a coroutine dropped while it waits. A
  coroutine that returns sets `label` to -1 and `destroy` gives up nothing of its locals. To
  `Effects` a suspension point writes everything (any code runs while the coroutine waits), so
  nothing borrowed from a writable place is trusted across it. `EscapeAnalysis` puts nothing of
  a state machine in the frame and takes its parameters for escaping; no pass makes another
  form of it (`__o`, `__b`, `__m`, `__into`, `__cN`).
- A coroutine may be resumed inside the call that suspends it: `resume` in the block of
  `suspendCoroutineUninterceptedOrReturn` before it returns `COROUTINE_SUSPENDED`, which most of
  Kotlin's own tests of coroutines do. The state machine then runs again, inside itself, from
  the resume label, and may end the coroutine before the call returns. So the importer sets
  `label` to N before the call (`markSuspension`), never after; in a state machine no call is
  handed a local (`ArcInsert`: the local would be cleared after the call, which the inner run
  does not wait for); and the emitter moves the test for `COROUTINE_SUSPENDED` to right after the
  call (`withTestsAfterCalls`), before what the other passes put there (the release of the
  call's arguments, the test for an exception). The run that made the call then only returns,
  touching nothing of the coroutine: the call's result is tested in a C local, and only when it is
  not the marker does it go to its field (`suspendingResult`), since another thread may be running the
  coroutine already, and may have ended and freed it (a field of the result set without a release is
  set to the marker before the call, so that the resume label's assignment finds its own value there);
  what followed the call runs once, in whichever run goes on (its releases also on resuming,
  and in the cleanup of the case N). A coroutine created and then resumed with an exception
  (`createCoroutine(...).resumeWithException(e)`) throws it before its first statement.
- A waiting coroutine keeps only what it uses after, as on the JVM and Kotlin/Native
  (`releaseDeadAtSuspensions` in the emitter): a local of the frame that holds a count at a suspension point and that
  neither it nor anything made of it is read after the call (nor at all in a loop around it) gives its count, before
  the label of that point is set, to a C local, which every statement up to the call uses in its place and which is
  released right after the call (`mHeldOver`, also on the way out when it suspends: the C local is the run's own, not
  the frame's). Its field stays null, which the cleanup and the releases after find. What a call returns is made of
  nothing it was given (its caller's own), but for the forms that may return what an argument holds (`__b`, `__m`,
  `__into`); a call to an owned form (`__o`) keeps the window as it is. The `SafeContinuation` of a `suspendCoroutine`
  never resumed held its coroutine for ever (`box/coroutines/infiniteLoopInNextMeaningful`).
- The driver. `sequence { }`, `iterator { }` and `DeepRecursiveFunction` start a coroutine whose
  receiver and completion are one object, the driver: it holds the coroutine while it waits and
  resumes it. Counted by the coroutine in turn, it would never be freed. So a coroutine refers to
  its driver without counting it: the completion of the first frame is kept as an address
  (`BaseContinuationImpl.driver`, which every frame inherits from its completion), and a
  parameter whose type restricts suspension (`@RestrictsSuspension`: `SequenceScope`,
  `DeepRecursiveScope`) that is the driver is stored without a count, noted in `drivers` so that
  `destroy` leaves it. Restricted suspension is what makes this safe: only the driver's own
  functions can take the continuation, so the driver is there as long as the coroutine runs. A
  sequence left before its end frees its iterator and its coroutine, as on the JVM (where a
  `finally` in it does not run either).
- The library's functions written with `sequence { }` that have a plain iterator in the platform
  layer (`windowed`, `chunked`, `scan`, `zipWithNext`...: `kWithoutCoroutine`) keep it: it does
  the same steps without a coroutine object, a boxed element and a `Result` for each element.

---------------------------------------------------------------------------
## 7. The standard library
---------------------------------------------------------------------------

The library is the real one, compiled from source with every program:

- It is a module, `modules/stdlib` (since 2026-11-17), every program's implicit dependency: its
  `upstream` is the sources jar of `kotlin-stdlib` and that of `kotlin-stdlib-wasm-js` (under `wasm/`),
  at `${kotlin}`, the version of the compiler ktc2 runs; ktc2 fetches them into its cache like any
  module's (`K2Frontend.librarySources`, `upstreamOf`). Its `files.txt` lists the files of them it
  compiles (paths) and its platform layer (bare names); its `edits` change one file as it is fetched
  (`Regex.kt.edit`: the cleaner that cuts the cycles of Native's regex). A block `after: <line>` or
  `replace: <line>` names a line that is there once; `replace 2: <line>` the second of several, as the
  blocks before it left the file. The tool carries the
  platform layer, the C runtime and the C library's bindings, not the library's sources.
- Some of `files.txt` is what Kotlin/Native shares with Wasm, which no jar for Native or the
  JVM holds: `commonNonJvmMain` and `nativeWasmMain`, from the sources jar of
  `kotlin-stdlib-wasm-js`. They are Kotlin/Native's own code, so what they give is Native's by
  construction: `NumberConverter` and its `dtoa` helpers (`Float` and `Double` as text), and the
  classification and case of characters and code points with Native's generated Unicode tables
  (`Char.kt`, `CharCategory.kt`, `UnicodeProperties.kt`, `StringCasing.kt`, `generated/_*.kt`).
  Each has `actual`s of the common `expect`s and `expect`s of its own, so `K2Frontend` gives the
  compiler their levels as Kotlin's build has them (`-Xfragments`): common, then
  `commonNonJvmMain` ("nonJvm"), then `nativeWasmMain` ("nativeWasm"), then the platform layer
  and the program (with a module's `nativeMain` as one more level between). Taking more of those
  directories (Native's collections) is a line in `files.txt` and the `actual`s they leave to the
  platform. `Regex` is taken that way, with the few files of `wasmCommonMain` it needs (its
  `BitSet`, the canonical decomposition of characters: Native's runtime has them in C++, Wasm in
  Kotlin), which are `actual`s of the platform level.
- The `Ktc2*.kt` files next to that list are the **platform layer**: what the JVM normally
  provides (`String`, arrays, `ArrayList`, `HashMap`, `StringBuilder`, math, time,
  threads) and what Kotlin/Native's runtime adds to the shared code (`Ktc2CharNative.kt`,
  `Ktc2NumberText.kt`), written in Kotlin over a few runtime functions (`ktc2.internal`,
  implemented in `ktc2_core.c`).
- The stdlib jar is still on the compiler's class path, for what is not compiled from source.
  Two mechanisms keep it from getting in the way. Where a file of `files.txt` is compiled from
  source, the jar's class holding the same top-level declarations is hidden automatically, and
  `hidden.txt` lists further classes to hide (JVM-only `actual`s, typealiases to `java.util`):
  otherwise a call would see two candidates and fail to compile as ambiguous. Where a call
  still resolves to a function of the jar that also has a source in the module, the importer
  takes the source (`sourceOf`). A call to a jar function with no source at all is reported
  as "not supported yet: call to ...".

The platform layer's `ArrayList` reads and writes its storage without testing the index
(`Storage.at`, `Storage.put`): it has compared the index with its length, and its storage
only ever grows. Its `add` therefore cannot throw, and a caller does not test for it.

Where the JVM would use an intrinsic, the platform layer asks the runtime: searching and
comparing strings works on their bytes (`indexOf`, `contains`, `split`, `startsWith`,
`replace`; in text that is not ASCII the bytes of whole code points are found where their
UTF-16 units are), and indexing a string that is not ASCII starts from where the last index
of that string was found, so a loop over its characters is linear. Two such places are
remembered, for code that reads two strings side by side. A `StringBuilder` takes a string
at once and writes the digits of a number itself; integers are formatted without `printf`.

An `ArrayList` is sorted in its own storage (a stable merge sort that does nothing to runs
already in order); `subList` is a view of its list (`ListPart`), as on the JVM.

Every `Float` and `Double` the runtime writes (a template, `println`, a `StringBuilder`, a boxed
number's `toString`) goes through one C function, `format_real`, which calls
`ktc2_real_formatter`: `main` sets it to the platform layer's `formatReal`
(`Ktc2Internal.kt`, over Native's `NumberConverter`) when the program has such numbers
(`KModule.realFormatter`, found by the importer); a program without any keeps the runtime's
own shortest form and none of that code. For ordinary values it is as fast as Kotlin/Native
and ten times faster than the `snprintf` loop it replaced; values with extreme exponents take
the big-number path, about three times Native's time.

What is there: collections and sequences (`sequence { }` and `iterator { }` included), coroutines (`kotlin.coroutines`: `startCoroutine`, `createCoroutine`, `suspendCoroutine`, the intrinsics; `DeepRecursiveFunction`), strings, `Char` and `CodePoint` with
Kotlin/Native's Unicode tables, `Regex` as Kotlin/Native has it (its engine: no `U` flag, no scripts, fewer classes than Java's), ranges, `kotlin.math`,
`kotlin.time` (`Duration`, `TimeSource`, `measureTime`; not `Clock` and `Instant`),
`kotlin.random`, `Result`, the property delegates, `readln`.

Several files are generated; change the generator, not the file:

| File | Generator |
|---|---|
| `Ktc2Arrays.kt` | `tools/gen_arrays.py` |
| `Ktc2Math.kt` | `tools/gen_math.py` |
| `Ktc2Comparisons.kt` | `tools/gen_comparisons.py` |

---------------------------------------------------------------------------
## 8. C interop
---------------------------------------------------------------------------

Kotlin/Native's model and syntax. A `.def` file names headers; `interop/Bindings.kt` runs
the C preprocessor (gcc or clang) over them, `CHeaderParser` reads the declarations, and a
Kotlin file of bindings is generated and compiled with the program:

- functions, including variadic ones; structs (fields as properties, by value as `CValue<T>`);
  typedefs, as Kotlin/Native gives them (`typealias DWORD = UInt` with `DWORDVar`,
  `typealias HKEY = CPointer<HKEY__>` with `HKEYVar`); constants and simple macros, a macro
  that is a cast taking the cast's type (`(DWORD)0xFFFFFFFF` a `UInt`, `(HKEY)...` a pointer
  `val`), and a macro that names a function being a pointer to it (`FormatMessage` for
  `FormatMessageW`); global variables;
- the wide strings of Windows: a `const WCHAR*` (or `wchar_t`) parameter takes a String, passed
  as the UTF-16 copy `String.wcstr` makes (a `CValue`, whose data C is given);
  `toKStringFromUtf16()` reads one back (`interop/WideStrings`);
- enums: a Kotlin enum class when the constants are simply listed, integer constants when
  they are given values (`strictEnums` / `nonStrictEnums` in the `.def` decide otherwise);
- callbacks: `staticCFunction`, also with structs by value (a small C function is generated
  in front of the Kotlin one); `StableRef` to pass an object through C.

A generated binding is an inline function whose body is the C call itself (`cExpr`), so there
is no bridge code. `import platform.posix.*` generates the bindings of the C library on demand.

---------------------------------------------------------------------------
## 9. Modules and building
---------------------------------------------------------------------------

A command shows what it does, one line for each step (`Progress.kt`): the modules, Kotlin → IR (the Kotlin
compiler), IR → C (ktc2), C → objects and the link, or CMake; in a terminal the line of a step is rewritten as it
goes (`[37/783]`). And it does again only what changed: the translation when a source, an option, a setting
or ktc2 itself changed (a stamp of all of them, `<out>/ktc2_inputs.txt`); a C file's object (in
`<out>/obj`, all compiled at once on every core) when the file, a header it includes (what the compiler says,
`-MMD`) or the options changed; the link when an object did; CMake's configuration when its command did.
The output of a command (`<module>/build`, or `-o`): the program; `c/` (the C ktc2 wrote); `obj/` (the objects);
`modules/<name>/` (each module compiled in, the stdlib's too); `gen/` (the Kotlin ktc2 made before compiling it:
`gen/interop`, the bindings of the `.def` files, `gen/native`, the `nativeMain` files of the modules with
`import kotlin.native.*`); `CMakeLists.txt` (and `cmake/`, its build, when CMake builds); `ktc2_build.txt`, what the
build is made of, which the tools read; `ktc2_inputs.txt`, what the translation was made from. The C
files are written only when their text changes, so that CMake's own build is incremental too. With link-time
optimization the objects hold the compiler's code and the link optimizes them as one program (ThinLTO with
clang, `-flto=auto` with gcc). What a translation still costs every time, in the process that stays: the
program's own files resolved, the whole converted to IR and translated to C (1.5 s for the release's demo).

Settings (`Settings.kt`) each come from the first of: the command (`--set key=value`, or the option
that stands for it), the environment (`KTC2_...`), the configuration file (`KTC2_CONFIG`, else
`config/ktc2.toml` of the installation, which the release carries from `compiler/src/dist/config/`, every
setting there as a comment), the default; `ktc2 --settings` prints them with where each comes from. The
lists of options for the C compiler and the linker add up over the levels; any other value is the first
one's. A text may say `${env:NAME}`. The process that stays reads the command's environment, which the
command sends with its arguments, so that `${env:...}` and `KTC2_...` are the command's. The file is read
by the small TOML reader of `Toml.kt`, which reads module files too. The translation's stamp holds the
settings, and the process that stays is started again when the configuration file changes.

The Maven repositories are the setting `maven`: `[[maven]]` tables, each a `url` and, when it needs them,
`user` and `password` (sent as HTTP's basic) or `token` (a bearer). A module may have `[[maven]]` tables of
its own, tried first; what a repository is entered with comes from its entry, or from the configuration's
entry of the same `url` (a module file is shared, a secret is not: ktc2 warns when one is written in it).
The credentials are sent to the repository's own host only, not after a redirection to another one. When
no repository has an artifact, ktc2 says what each answered.

On macOS `build.macosArch` (`--universal`: `arm64` and `x86_64`) builds a program for several
architectures at once: `-arch` for each to the compiler and the linker, which make one universal program,
and `CMAKE_OSX_ARCHITECTURES` for CMake. The C is the same for both (the bindings read headers whose types
and constants are the same on arm64 and x86_64 macOS; sizes and layouts are the C compiler's, each
architecture's own); the runtime's few lines for one processor are under `#if` in `ktc2_core.h`.

A directory with a `module.ktc2.toml` is a module (`Project.kt`):

```toml
name         = "game"
executable   = "game"                     # default: the name
main         = "game.start"               # default: the one `main`
sources      = ["src"]                    # default: the directory
dependencies = ["sdl3", "../engine", "https://github.com/user/repo.git#dir@tag"]
fetch        = ["SDL3=https://github.com/libsdl-org/SDL.git@release-3.4.8"]
compilerOpts = ["-I${SDL3}/include"]
linkerOpts   = ["-L/opt/lib"]
cmake        = "module.cmake"
files        = ["Api.kt", "lib.def"]      # only in a module shipped with ktc2: its files, since resources cannot be listed
weak         = ["kotlinx.io.Segment.prev"]   # properties of its sources that are @Weak
acyclic      = ["kotlinx.io.Segment.next"]   # and those that are @Acyclic
version      = "0.9.3"                    # the version of the library it takes as it is
upstream     = ["core = org.jetbrains.kotlinx:kotlinx-io-core"]   # where that library's sources come from
jvm          = ["org.jetbrains.kotlinx:kotlinx-io-core-jvm"]      # its jars, for the suite's JVM side
```

A module that takes a library as it is says where that library's sources come from (since
2026-11-17; before, ktc2's Gradle build fetched them and the tool carried them): each line of
`upstream` is a directory and what fills it, the source jar of a Maven artifact (`group:artifact`,
at `version` unless it names its own; from the first repository that has it: the module's own `[[maven]]`
tables, then those of the setting `maven`, Maven Central by default) or a
git repository (`git:url@revision`, `${version}` standing for the version). ktc2 fetches them the
first time a program needs them, into `<cache>/modules/<name>@<version>` (`Project.kt`,
`upstreamOf`), and `files.txt` lists the files of them it compiles, by their paths there: each line of
`upstream` fills the directory on its left (`core`, `bytestring`, or `.` for the root), so the one list
names `core/commonMain/Buffer.kt` and `bytestring/commonMain/ByteString.kt` alike. A line may be a pattern
(`core/commonMain/` then `**` for every file below it, `*` for any name in one directory, `?` for one
character), which takes the `.kt` and `.def` files it matches, and a line that starts with `!` leaves out
what the lines before it took (kotlinx-io's list is six patterns). So a module is a small directory
(its file, its list, ktc2's own files), usable by its place in a git repository like any other
(`https://github.com/bitsycore/KotlinToC.git#modules/kotlinx-io@<tag>`), and a program may ask for
another version of the library (`dependencies = ["kotlinx-io@0.10.0"]`): ktc2 warns that the module's
list and its own files were written for its `version`, and that version's sources may differ (0.9.2
of kotlinx-io does). The Gradle build reads the `jvm` of each module for the suite's JVM side.

- A dependency is a module shipped with ktc2 (`modules/`, today
  `sdl3`, `kotlinx-io`, `kotlinx-collections-immutable`, `atomicfu`, `kotlinx-datetime`,
  `kotlinx-serialization`, `kotlinx-serialization-json-io` and `kotlinx-coroutines`), a directory, or a place in a git repository. Repositories are
  cloned once into `~/.ktc2/cache` (the setting `cache`, `KTC2_CACHE`).
- A module may be a library written for Kotlin Multiplatform, taken as it is: `kotlinx-io` is
  the sources of kotlinx-io 0.9.3, which ktc2 fetches (its `upstream` above); its `files.txt` lists
  those it compiles, and `files` its own (a module shipped with ktc2 cannot list a directory of its
  resources). What such sources expect of ktc2:
  - a file of its list may be for some systems only (`windows: path`, `linux, macos: path`),
    as a library's source sets are: the program is compiled with those of the system ktc2
    runs on, whose headers its bindings are made from (kotlinx-datetime takes its `linuxMain`,
    which reads `/usr/share/zoneinfo`, on Linux and macOS, and its `windowsMain`, which reads
    the registry, on Windows, with the part of `<windows.h>` it uses declared in a `.def` of
    the module that is Windows' only);
  - a bundled module may depend on another (`dependencies`, kotlinx-datetime on
    kotlinx-serialization, whose annotations and serializers its classes name);
  - its sources under a `commonMain` or `concurrentMain` directory (the latter shared by the
    JVM and Native) are common code: compiled as such
    (`-Xcommon-sources`), so that its `expect`s find the `actual`s beside them. In the process
    that stays they are resolved with the library it keeps, and only the program's own files on
    top; a program whose own module has common code is compiled whole (the part on top has no
    room for a common part of its own);
  - a file of a source set written for Kotlin/Native (`nativeMain`, `posixMain`, `mingwMain`...)
    is compiled from a copy that imports `kotlin.native.*`, which Kotlin/Native imports by
    default (`K2Frontend.withNativeImports`; the import is put on the `package` line, so lines
    stay where they are);
  - what Kotlin/Native gives such code and the JVM does not: `kotlin.native.Platform` (its
    `osFamily`, `cpuArchitecture`, `isLittleEndian`, from what the C compiler says of its
    target), `kotlin.concurrent.Volatile` as an annotation class, the older atomics of
    `kotlin.concurrent` (`AtomicInt`, `AtomicLong`, `AtomicReference` with `value` and
    `compareAndSet`, over those of `kotlin.concurrent.atomics`), `kotlin.native.ref.createCleaner`
    (ktc2's), and `freeze`/`isFrozen` (nothing is frozen);
  - a cycle the library makes, which a collector would free: `weak` and `acyclic` in the
    module file name properties of its sources that are then as if annotated `@Weak` or
    `@Acyclic` (`Segment.prev` of kotlinx-io: a segment of a buffer refers to the next one and
    to the one before). A property named there may be of a type without null. The reference of
    an `inner` object to its outer one is named as the JVM names it, `Outer.Inner.this$0`
    (atomicfu's queue of waiting threads, an inner class of its mutex);
  - what the library's build opts its sources in to: `optIn` in the module file;
  - what the library gives each platform apart: files of the module's own (`Ktc2KotlinxIo.kt`,
    `Ktc2KotlinxIoFiles.kt`; atomicfu's `Ktc2Atomicfu.kt`, its lock and condition over Win32 or
    pthreads in `atomicfu.h`), with the little C that differs between Windows and the others in
    a `.def` of the module (`kotlinxio.def`, `kotlinxio.h`; the declarations of Windows it uses
    are in a header the `.def` does not list, so they get no binding);
  - a source set between the common one and the platform's (`nativeMain`, or
    kotlinx-datetime's `commonKotlinMain`, which have `expect`s of their own): the compiler is told the three levels with its fragments (`-Xfragments`,
    `-Xfragment-refines`), as Gradle tells it a hierarchy of source sets. What Kotlin/Native's
    platform libraries are to `nativeMain` (`kotlinx.cinterop`, `platform.posix`, `Platform`),
    ktc2's platform layer and the bindings are here: on that middle level;
  - `platform.posix` has the headers of POSIX for files besides the C library's (`fcntl.h`,
    `unistd.h`, `sys/stat.h`, `dirent.h`; on Windows `io.h` and `direct.h` too), and
    `kotlinx.cinterop` has `convert()` and `UnsafeNumber`, as Kotlin/Native's.
- The test suite compiles such a program for the JVM with the library's JVM jars instead of
  the module's sources (`ktc2.jvmModule.<name>`, set by Gradle): `tests/integration/projects/kotlinx-io`.
- Output goes to `<module>/build` (or `./out`, or `-o`): `c/` with one `.h`/`.c` per unit
  under its package (a unit is a class, the top-level declarations of one file as `<File>Kt`,
  a lambda, the box of a `@Struct`, or a dispatcher of a library class with no source compiled, in a
  directory of that class's: `kotlin/Function2__dispatch/invoke__Any_Int_Any__v.c`), `ktc2_core.h/.c`, `ktc2_config.h` (what this program
  needs of the runtime: threads, checks), `ktc2_main.c`, `ktc2_types.h`; a
  `ktc2_build.txt` listing the C files and options; a `CMakeLists.txt`.
- The C compiler is the one the setting `build.cc` (`KTC2_CC`) names, else the first of clang, gcc and cc on the path
  (clang first: the owner, 2026-11-17), for `--build` and for reading headers when bindings are generated: the
  bindings are of that compiler's C library. On Windows clang targets MSVC's, and a `.def` file's `.msvc` lines
  apply then besides its `.mingw` ones (`DefFile`, `targetsMsvc`): `posix.def` takes MSVC's `corecrt*.h`, asks
  for the POSIX names, and has `dirent` and `F_OK` of its own there. The test suite uses clang unless `KTC2_CC`
  says otherwise, and hands that compiler to ktc2 for the bindings; its options are those gcc and clang share.
- `--build` calls the C compiler directly. `--cmake`, or any
  module with a CMake file, builds through CMake (`build.cmakeArgs`, `KTC2_CMAKE_ARGS`, adds arguments). A
  module's CMake file sees the program as `${KTC2_TARGET}` and a fetched repository as
  `${KTC2_FETCH_<NAME>}`.
- A release build is optimized as a whole program (`-flto`, or CMake's interprocedural
  optimization where the compiler has it): a class is one C file, and its small functions are
  only inlined into the others this way. `KTC2_LTO=0`, or `-DKTC2_LTO=OFF` for CMake, turns it
  off; with clang on Windows it needs LLVM's linker, and is used when `lld-link` is on the path.
- `tools/msvc_all.sh` compiles every program's C in parts of 100 files with `cl -MP`: as one file, MSVC's optimizer took 13
  minutes on a program of 300 to 400 files (Native's Regex) and hours on the stdlib's tests; in parts, 16 to 19 s.
- With clang on Windows every build links with `lld-link` when it is on the path
  (`windowsLinker`): Microsoft's `link.exe` refuses a line of 131072 characters in the command
  file clang writes it, which the 4,700 objects of the stdlib's tests pass. CMake's MSVC build
  compiles with `/bigobj`: a large C file has more sections than its object format holds.
- Every build passes `-ffp-contract=off` and the runtime header asks the same with a pragma:
  Kotlin rounds after each floating-point operation, and a C compiler would otherwise fuse a
  product and a sum into one where the processor can (ARM64).

---------------------------------------------------------------------------
## 10. The C that comes out
---------------------------------------------------------------------------

C11, nothing beyond libc and the system's threads. Everything specific to one compiler is in
one block at the top of `ktc2_core.h` (atomics, bit counts, `alloca`).

Kotlin allows names that meet in C: a top-level property and a function of one name in a
package (`val EmptySerializersModule` and `fun EmptySerializersModule()` of
kotlinx.serialization), a function named as a class (`fun DayOfWeek(isoDayNumber: Int)` beside
`enum class DayOfWeek` in kotlinx-datetime). The emitter renames the property (`_value`) or the
function (`_fun`) before it writes anything (`renameClashingGlobals`).

A name of a local, a parameter or a field that C reserves gets a `_` after it (`cIdentifier`): C's keywords, the
object-like macros of the headers a program includes (`NAN`, `INFINITY`, `EOF`, `INT_MAX`, `stdin`, `errno`, `M_PI`...),
which the preprocessor would replace, and the keywords of Windows' compilers that its headers define (`_inline`, `_asm`,
`_cdecl`) (`kCMacros`). Not in front: `_inline` is itself one of those (a local `inline` broke every program on Windows
that had one). A name that begins with a digit gets the `_` in front.

| | State |
|---|---|
| gcc on Windows (mingw) | the whole suite, on every change |
| clang on Windows (MSVC ABI) | the showcase's tests |
| MSVC through CMake | the showcase's tests, threads included; one harmless warning (C4116) per array kept in the frame |
| Apple clang on macOS (ARM64) | the whole suite; the showcase with SDL3 through CMake |
| gcc on Linux | the suite passes in the CI job but for `interop/Posix` (the bindings of `platform.posix` with the GNU C library) |
| Android NDK | not there: no console, no `main`; see `PLAN.md`, section 7.4 |

---------------------------------------------------------------------------
## 11. Tests
---------------------------------------------------------------------------

`./gradlew test --rerun` (`compiler/src/test/kotlin/.../IntegrationTest.kt`): every `tests/integration/**/*.kt` is
translated, built with gcc (`-O1 -Wall -Werror`, leak check, counts) and run; the same file
is compiled and run on the JVM; the outputs must be equal and nothing may leak.

- `<Name>.expected` replaces the JVM for programs that use C (`tests/integration/interop/`) and for
  those that print what the JVM and Kotlin/Native do differently: there it is Kotlin/Native's
  own output (made with `kotlinc-native`, each differing line checked against Native's sources),
  and the first lines of the program say so; `<Name>.def` is the C library of the test;
  `<Name>.in` its standard input.
- A program of several files is a directory with a `module.ktc2.toml` under
  `tests/integration/projects/`, named in `kProjects` of `IntegrationTest.kt`.
- The log (`compiler/build.gradle.kts`) has a line for each program and group with the time of its four steps, in this
  order: the Kotlin front end (Kotlin → IR, `K2Frontend.lastFrontEndNanos`), ktc2's translation (IR → C), the C
  compiler and linker, and the run; under a group, each of its files; the summary adds each step up, and gives the
  run's own time. The first
  program of each process carries the analysis of the library in its first step.
- The suite is in five categories (`KTC2_TEST_CATEGORIES`), one for each folder under `tests/`: `integration` (whole
  programs), `ktc2` (ktc2's own tests by topic), `stdlib`, `box` (a group for each folder: each file copied in a package
  of its own, with a test that checks its `box()`) and `modules`. `KTC2_TEST_NO_JVM` names categories run
  in C only; the CI job runs `integration`, `ktc2`, and `stdlib` in C only.
- Test builds (`KTC2_LEAK_CHECK`) fill a freed object with `0xDD` and keep the last few
  thousand of them aside: a retain or a release of one ends the program with "use of a freed
  object", on every system. AddressSanitizer (`-fsanitize=address -DKTC2_NO_POOL` on the C of
  `build/integration/<Name>/c`) finds the reads the fill does not.
- `tests/ktc2/<topic>/`, `tests/stdlib/` and `tests/modules/` hold common tests, written as Kotlin Multiplatform's are: classes of `@Test`
  functions that assert with `kotlin.test` (the bundled module `kotlin-test`: Kotlin's own, with Kotlin/Native's
  `actual`s and test runner), and no `main`. The suite compiles them by directory, as `ktc2 test` does, one program
  a group (the libraries' tests too: `tests/modules/<module>/<library>`), runs it in C and on the JVM (the same
  files with kotlin-test's JVM jar, run by `tests/support/Ktc2JvmTestRunner.kt` on the list the C program gives),
  and compares them test by test: a test that prints is compared with the JVM as a program was. `tests/stdlib/` holds
  tests of the Kotlin standard library itself, unchanged, `tests/ktc2/` ktc2's own, and `tests/integration/` what only
  a whole program shows. See `tests/README.md`.
- `tests/ktc2/regressions/` (and `tests/integration/regressions/`, for what needs a library) hold a test for each bug
  found in ktc2 itself, written before its fix.
- The comparison with the JVM counts the two names of a standard exception as one
  (`java.lang.IllegalStateException` there, `kotlin.IllegalStateException` here and on
  Kotlin/Native): `samePlatform` in `IntegrationTest.kt`.
- `tools/native.sh` runs what is plain Kotlin with Kotlin/Native as well, after a run of the
  suite, and lists what prints something else there.
- There are no unit tests of the passes: everything is tested through whole programs.

`examples/showcase` is the program that uses a bit of everything, with an SDL3 window of several
pages (`src/scenes/`: sprites in batches, threads, arenas, the kotlinx libraries, the self-tests). It is
not in the suite (it fetches and builds SDL3). `--headless` runs its tests with no window;
`--auto` goes through every page, acting on each as a user would, which with `SDL_VIDEODRIVER=dummy` needs no
screen, and `--shot <directory>` saves a picture of each page.

`benchmarks/` holds seven programs (objects, collections, strings, numbers, dispatch,
threads, ordinary code) that `python tools/bench.py` builds at `-O2` and times, with their counts of
allocations, retains and releases; `--compare` shows the change against a saved table.

The gate is the suite: run locally, and by the CI job on Linux, macOS and Windows on every push (`.github/workflows/test.yml`).

---------------------------------------------------------------------------
## 12. Known differences and gaps
---------------------------------------------------------------------------

Not Kotlin, by design:
- of reflection, a class as a value, `typeOf<T>()` and the name of a reference only, as
  Kotlin/Native has them. A call into the rest from the library compiles and throws
  `UnsupportedOperationException` when it is reached;
- no JDK;
- destruction is immediate, not deferred: visible only through weak references.

Kotlin, but not done:
- a coroutine whose receiver is also its completion is held by it without a count also where suspension is not
  restricted to it (`startCoroutine(x, x)` with no other reference to `x`);
- `isDaemon`, names and priorities of threads;
- files (to come from kotlinx.io or okio, through a ktc2 compatibility layer).

Done in the platform layer, worth knowing:
- `kotlin.concurrent.atomics` (`Ktc2Atomics.kt`): a number is one element of an IntArray or a
  LongArray that `ktc2_atomicInt`/`ktc2_atomicLong` change with the C compiler's atomic
  operations (sequentially consistent); a reference is changed under the monitor of its holder,
  which costs nothing in a program without threads.
- What `buildList`, `buildSet` and `buildMap` give (`Ktc2Builders.kt`) refuses every change
  once built, through itself, its views, iterators and parts; the empty one is one object.
- Unicode (`Char`, `CodePoint`, `lowercase` of a string): Kotlin/Native's own code and tables
  (section 7), of another version than the JDK's: some categories and cases differ from the
  JVM's, as they do on Native.
- The functions of the library written with `sequence { }` or `iterator { }` (`windowed`,
  `chunked`, `scan`, `runningFold`, `runningReduce`, `zipWithNext`, `flatMapIndexed`,
  `shuffled`, `ifEmpty` of a sequence) are iterators of `Ktc2Internal.kt` that do the same
  steps; a call to one is lowered to the platform's of the same name and parameters
  (`kWithoutCoroutine` in `BodyLowering.kt`). They are kept for speed: a coroutine costs an
  object, a boxed element and a `Result` for each element.
- `typeOf<T>()` is built where it is written, T being reified and so known there (a type parameter that is not reified
  is a `TypeParameterReference`, a `KTypeParameter` known by its name and where it is declared, as on Kotlin/Native): a
  `TypeReference` of `Ktc2Internal.kt` (its class as `T::class` gives it, the projections of
  its arguments, its nullability), written out and compared as on Kotlin/Native
  (`kotlin.collections.List<kotlin.String>?`). `kotlin.system.exitProcess` is the C library's
  `exit`, after what was printed is written out.
- A reference to a `var` where a `KMutableProperty0` or `1` is wanted is a `MutableReference0`
  or `1` of the platform layer: the getter (its `invoke`, which `get()` is lowered to) with
  the setter beside it (`set` is lowered to `mutableReferenceSet0`/`1`).

Known to differ from the JVM, as Kotlin/Native does (decided by the owner on 2026-11-15: where
the two differ, ktc2 is Native):
- the exceptions of the language's checks have Native's messages: none for an index outside an
  array or a string (both `ArrayIndexOutOfBoundsException`), a range of `substring`, a division
  by zero and `toInt()` of no number; `index: i, size: n` for a list;
- `ArrayList` and `HashMap` notice a change while they are gone over where Native's do
  (`hasNext` is `index < size`; clearing an empty list or sorting is no change; a key added
  after the last entry is noticed; a `clear` ends the loop);
- a string template turns each object into text as it reaches it (the JVM evaluates every part
  first);
- `String.compareTo` and a boxed `Char`, `Short` or `Byte` compared answer -1, 0 or 1;
- `Float` and `Double` as text are Native's (`1.5E10f` is `1.5000001E10`).

Known to differ from the JVM, otherwise:
- the last digit of `exp`, `ln`, `pow`, `sin` and the like is the C library's, which is not
  everywhere the JVM's (`exp(1.0) == E` is false on the JVM and true with Apple's library). The
  JVM's own is not one thing either: HotSpot computes `Math` with intrinsics of its own, which
  differ from `StrictMath` (fdlibm) in 3 to 10 % of values on x86-64; mingw's C library differs
  from them in 0.03 to 0.23 % (docs/HISTORY.md, the former plan, has the measure). As on Kotlin/Native, the C library;
- an entry of a `HashMap` is a new object each time the map hands it out (as on
  Kotlin/Native; on the JVM it is the map's own node, the same every time): two entries for
  one key are equal, not identical, and what one is given by `setValue` after its key was
  removed the other does not see;
- a `HashMap` goes over its entries in the order they were put in, as Kotlin/Native's does;
  the JVM's goes by hash. Kotlin promises neither;
- of reflection there is a class as a value and `typeOf<T>()`, as on Kotlin/Native, and no more: `x::class` and `Name::class` can be
  compared, used as keys, asked for `simpleName` and `qualifiedName` (null for a local class or an object
  expression, which the runtime knows by its `shown` name), and asked `isInstance`
  and `cast` for a class or an interface (`ClassReference` in `Ktc2Internal.kt`, by the names
  the runtime's table of types has for each class: the classes it is and the interfaces they
  implement); everything else a `KClass` offers throws. A property reference knows its name
  (`Reference0`, `Reference1` in `Ktc2Internal.kt`: the getter with the name, and the setter
  for a `var`), and the name of any reference written where it is read (`Builder::char.name`)
  is a constant (`tests/ktc2/objects/PropertyReferenceNames`);
- what only the JDK has is not there, by the owner's decision: `toSortedMap`, `toSortedSet`,
  `String.format`, `getOrDefault` and `putIfAbsent` of a map, `setCharAt` and `deleteCharAt` of
  a `StringBuilder`. Kotlin/Native has none of them either; a compatibility layer in the
  `ktc2.` package may come later;
- an argument of the wrong kind that reaches a function of a concrete class through an
  unchecked cast (a `Comparator<Int>` handed a `String` as a `Comparator<Any>`) is answered
  with -1, false or null where the JVM throws `ClassCastException`;
- a null cast without a check to a type parameter that stands for a number (`slot as E` with E an
  `Int`) is that number's zero: the instantiation holds the number itself, where Kotlin/Native and the
  JVM keep the null as an object until it is used as a number (kotlinx.coroutines' channel segments
  read an emptied slot that way and never use it: `generics/UncheckedNullCast`);
- paths and program arguments are UTF-8, which on Windows is right for ASCII only.

A difference from both the JVM and Kotlin/Native in plain Kotlin is a bug to fix, not a line for
this list: what may be limited is only what a program asks for with an annotation of the
`ktc2.` package.

---------------------------------------------------------------------------
## 13. Inside the code
---------------------------------------------------------------------------

The repository is in parts (2026-11-17): `compiler/` (the code below, and the suite's harness),
`modules/stdlib/` (the platform layer, the C runtime in `modules/stdlib/runtime`, the C library's bindings in
`modules/stdlib/interop`), `compat/` (the `ktc2.` package for the JVM and Kotlin/Native), `modules/<name>/` (the
bundled libraries), `tests/` (`integration`, `stdlib`, `common`, `modules/<name>`, `box`). The compiler
carries the modules as resources (`ktc2/modules/<name>/`, the stdlib's platform layer among its files), and the C
runtime and the C library's bindings where it reads them (`ktc2/ktc2_core.c`, `ktc2/interop/`). A program's output
has each module it is compiled with under `<out>/modules/<name>`, the stdlib's too.

Most fixes of a difference from Kotlin land in the importer, which is also the largest part
(`BodyLowering.kt` and `KirImport.kt` are four tenths of the code). Its sources have KDoc on
nearly every function; this is the map.

**The driver**, around the passes:

- `Main.kt` reads the command; `Project.kt` reads module files, fetches what they name, and
  builds the C (directly or through the `CMakeLists.txt` it writes). `Settings.kt` is every
  setting and where it comes from, `Toml.kt` the reader of the configuration and module files,
  `Progress.kt` the line of each step.
- `Daemon.kt` is the process `ktc2` keeps running: the command sends its arguments to it and
  prints what comes back. `Main.runCommand` is what either of them runs.
- `frontend/K2Frontend.kt` prepares a compilation (the library sources, the bindings, the
  options) and starts the Kotlin compiler: as one call (`K2JVMCompiler.exec`) in a process
  that compiles once, or through `frontend/PhasedCompiler.kt` in one that compiles again and
  again, which runs the compiler's phases itself so that the library is resolved only once.
  Either way the compiler calls `Ktc2Extension.generate` with the IR of the library and the
  program together, and everything below starts there. It also sorts the sources into the
  compiler's levels (`-Xfragments`: common, nonJvm, nativeWasm, a module's native, platform;
  section 7) and keeps the time of the front end and of the translation for the suite.
- `frontend/AnnotationMembers.kt`: before the importer, it gives each annotation class's fake overrides of `toString`,
  `equals` and `hashCode` bodies in IR, which call the platform layer's `annotationToString`, `annotationEquals` and
  `annotationHashCode` with each member's name and value.
- `frontend/TestRegistry.kt`, for `ktc2 test` (the setting `ktc2.test`): before the importer, it writes in IR the
  bodies of three functions of the module kotlin-test (`Ktc2TestRegistry.kt`): `ktc2RegisterTests` registers each
  class of the program's own files with `@Test` functions, and the top-level `@Test` functions of a file, as a
  suite of Kotlin/Native's test runner (`kotlin.native.internal.test`, taken as it is); `ktc2NewInstance` makes an
  object of a class of tests by its number; `ktc2Call` calls a test or a `@BeforeTest`/`@AfterTest` function by its
  numbers. Native's compiler generates a class for each suite instead; numbers need no lambda built in IR. An
  `@Ignore`d test is registered as one and never called, so its body is not translated; one left out
  (`ktc2.testExclude`: `name`, `Class.name`, `path::name`, `path::*`) is not registered. The entry point is then
  `ktc2TestMain` of the module (`ktc2.main`), and the program writes `tests.txt`, the file of each suite.
- `CEmitter.renameClashingGlobals` gives distinct C names to declarations that are distinct in
  Kotlin and met in C: a function named as a class of its package, a property named as a
  function, and private top-level declarations of one name in two files of a package (each
  takes its file's name: `kotlin_text_rangeStart__CharCategoriesKt`).
- Before the importer, on the IR of the program's own files: `frontend/JavaUseCheck.kt` (nothing of `java.*`),
  `frontend/UserCycleLint.kt` (the warnings of the cycles a program makes through coroutines and lambdas, also kept in
  `<out>/user-cycles.txt`), `frontend/LocalClassNames.kt` (the names Kotlin/Native gives local classes, for their
  default `toString()`).
- `kir/Kir.kt` is KIR; `KirDump.kt` writes it as text, `KirCopy.kt` copies a function (or one statement with some locals
  replaced, `withLocals`).

**`KirImporter`** (`frontend/KirImport.kt`) owns everything that exists once per program:

- `classFor`, `structFor`, `functionFor`, `globalFor` turn an IR declaration, with its type
  arguments, into its KIR counterpart, creating it on first request. That is the
  monomorphization: the key is the declaration and the `canonical` form of the arguments.
  A function's body is not built at once but queued, so recursion and cycles are no problem.
  A class's members (its fields, its interfaces, its instance) are declared once the outermost
  `classFor` has made its classes: a field's type may be a class below the one being made, through a
  generic class whose superclass is being made too (kotlinx.coroutines' `AbstractSharedFlow` holds a
  `SubscriptionCountStateFlow`, a `SharedFlowImpl<Int>` below it: `generics/FieldOfSubclassType`).
- `kTypeOf` maps a Kotlin type to a KIR type (`KPrimType`, `KOptType`, `KClassType`,
  `KObjType`, `KArrayType`, `KStringType`, `KStructType`, `KPtrType`, `KUnitType`, `KNothingType`).
- Names in C: package and class joined by `_`, then the function; overloads get `__` and the
  mangled parameter types, instantiations get `__` and the mangled type arguments
  (`kotlin_collections_ArrayList__Any_get`); `uniqueName` settles what is left.
- `dispatcherFor` makes the function that switches on the type id for a virtual or interface
  call; closures and `fun interface` objects are registered so that `invoke` dispatches to them. A lambda
  made into a `fun interface` is that interface's one abstract member; the members the interface, or one
  above it, gives a body (and its private helpers) dispatch to those bodies for it. A function value made
  into one is held by a wrapper, made only when the value is not null, equal to another wrapper of the same
  interface when the values are (`registerSamWrapper`), as the JVM's are.
- `sourceOf` swaps a function of the stdlib jar for its source; `internalFunction` finds a
  function of the platform layer's `ktc2.internal` package by name; `runtime` declares a
  function implemented in `ktc2_core.c`.
- Initialization on first use (`ensure` functions) is decided at the end, in
  `settleInitialization`.
- `unsupported` records an error with its file and line. Errors do not stop the import: all
  of them are printed, and the count goes back to the driver through a system property.
  `warnings` are printed and stop nothing.
- A `@SimpleEnum` class is a `KStruct` with one field and `enumEntries` (`declareSimpleEnum`);
  the object that stands for a value where one is needed is made by `simpleEnumBox`, the
  lookup of a constructor property by `simpleEnumProperty`.

**`BodyBuilder`** (`frontend/BodyLowering.kt`) builds the KIR of one function body:

- `lowerStatement` and `lowerRhs` walk the IR. An expression is lowered to a KIR expression;
  whatever it needs done first (a call, an allocation) is appended to the current block.
- The invariant it keeps: a call or an allocation is the whole right-hand side of a
  statement. `spill` names a value in a temporary; `lowerPure` lowers and spills what is not
  pure; `lowerOperands` and `protect` name earlier operands when a later one needed
  statements, so evaluation order is Kotlin's.
- `coerce` adapts a value to the type a place wants: casts between reference types, boxing,
  wrapping and unwrapping nullable numbers, struct to box and back. The IR leaves these implicit.
- `lowerCall` is the dispatch for calls: interop intrinsics, `inline` functions
  (`expandInline`: the body is lowered in place, lambdas passed to it are bound and expanded
  by `expandLambda`, never created), members (`memberTarget`), and for what has no source,
  `lowerLibraryCall`: the operations the emitter knows directly (arithmetic, comparisons,
  array and string members, `println`).
- Lambdas that are values become classes with an `invoke` (`makeClosure`). `Captures.kt`
  answers which variables a lambda uses from around it and which of them must live in a
  shared cell because the lambda writes them.
- `suspend` functions and lambdas: `buildSuspendFunction`, `makeSuspendLambda` and
  `buildStateMachine` (the "Coroutines" part of `BodyLowering.kt`), `suspendCall` and
  `suspension` at each call that may suspend, `lowerSuspendIntrinsic` for
  `suspendCoroutineUninterceptedOrReturn`. `frontend/Coroutines.kt` decides which functions need
  a state machine.

**What each pass may assume of KIR**

| Node | Exists |
|---|---|
| `KThrow`, `KTryRegion` | from the importer until `ExceptionLowering`, which removes them |
| `KAlloc.onStack`, `KArrayNew.onStack`, `KConcat.onStack`, `KStackSlot`, calls to `name__into` (a dispatcher's has `KFunction.slotClasses`), the locals `ktc2_roomN_0/1` | set or added by `EscapeAnalysis` |
| `KRetain`, `KRelease`, `releasesOld` on stores, calls to `name__b` / `name__m` | added by `ArcInsert`; before it no counting exists |
| `KGoto`, `KLabel` | added by `ReleaseLadders`, the last pass: only `CEmitter` sees them |
| `KFunction.coroutine`, `KIf` on `suspendPoint(N)` | from the importer on; the emitter makes the locals fields (`KField.isFrame`) and takes the releases in front of each suspension out into `KCoroutine.cleanups` |
| `KIndexRead.isChecked`, `KIndexSet.isChecked` | set by `RangeChecks` when the index is proven in range, and by `ExceptionLowering` when it put the test in front of the statement |
| calls to a dispatcher | fewer after `Devirtualize`, which replaces the ones it can resolve by `KCall`s to the implementation (under a `KRefCast` when the types of the two differ) |
| functions `name__cN` | copies made by `Devirtualize` for the classes a function is called with; ordinary functions for every pass after it |
| a returned call | always through a local after `ExceptionLowering` (`let x = f(); return x`), whether or not it can throw: `BorrowedReturns` and `EscapeAnalysis` look for the result of a call there |

What a pass produced can be read in the generated C, which follows KIR closely, and in the
dumps: `--dump-ir` writes the Kotlin IR the importer received (`ir.txt`, `ir.kt.txt`) and KIR as text
after the importer and after each pass (`kir/0-import.txt`, `1-devirtualize.txt`,
`2-exceptionlowering.txt`, `3-escapeanalysis.txt`, `4-arcinsert.txt`): the functions of the
program itself, or with `KTC2_DUMP_KIR=<text>` those whose C name contains the text (`all`
for the library's too). `diff` of two stages shows what the pass between them did: a retain
added, a store that now gives up what was there (`<-`), an object put on the stack.

**Where a small mistake costs most**

- `ArcInsert`, `Effects`, `BorrowedReturns`, `EscapeAnalysis`: a wrong "this can be borrowed"
  or "this stays in the frame" is a use of freed memory. Test builds overwrite freed objects
  to make that fail; the cases known to be delicate are in `tests/ktc2/memory/Borrowing.kt`,
  `LastUse.kt`, `ThreadBorrowing.kt`, `DispatchedResults.kt`, `Reassigned.kt` and
  `ReturnedCalls.kt`. After any change there, compare the counts of the benchmarks and of
  the suite as well as the output: a pass that silently stops applying shows only there.
- `Storage.at` and `Storage.put` in the platform layer do not test the index: they are for
  code that has made sure of it and whose storage cannot shrink meanwhile (`ArrayList`).
  Used anywhere else they are memory errors that only AddressSanitizer reports.
- `PhasedCompiler.kt` calls the Kotlin compiler's internals. A program compiled on the kept
  library that differs from the same program compiled alone points there first
  (`KTC2_KEEP_LIBRARY=0` to compare).
- `Devirtualize`: a wrong "this receiver is of class C" calls the method of another class on
  the object. The static type of a reference is not always its class: the importer shares the
  code of a local class between the instantiations of the generic class around it, so that
  code reads an `X<Int>` through the type `X<Any>` (`KClass.family` names what the
  instantiations have in common; the pass looks for the casts that give this away and then
  trusts only what it followed from the allocation). The same knowledge answers `is` and the
  test of `as` where the class is known (`KInstanceOf.answer`). The classes are followed to a
  standstill twice: at first a call through a dispatcher that cannot be resolved yet says
  nothing of its result (the class of its receiver may still be on its way), and only once
  nothing moves does it say "anything". Said in the first round, it would stay said. `KTC2_SKIP=devirtualize` (also
  `copies`, `listloops`, `ranges`, `handover`, `brief`, `walk`, `owned`, `slots`, `rooms`, `inline`, separated by commas) leaves an optimization out, to find which one a
  wrong program comes from; `KTC2_DEBUG_PASSES=1` prints how much the first two did.
- The default `toString()` of a local class or an object expression names it as Kotlin/Native does
  (`pkg.Outer$function$Local`, `pkg.function$variable$1`, `pkg.function$2`): the compiler's own lowering
  (`InventNamesForLocalClasses`, as Native's subclass makes it) runs on the IR before the import (`LocalClassNames.kt`),
  and its names are kept aside, the type table's `shown`; the class keeps its own name for C, the reports of cycles and
  the modules' `cycles`. Native numbers an object in the initializer of a member property within its class
  (`Top$1`), its lowering running after the initializers are moved; ktc2, as the JVM, within the property (`Top$prop$1`).
- A generic class is one class in Kotlin and several here: `Box<Int>` stores an int, `Box<String>`
  a reference, and they are `Box__Int` and `Box__Any`. A type that names no number for an
  argument (`Box<*>`, `Box<T>` in code written for objects, `Box<String>`) may be given an
  object of either, so a member of such a receiver is reached through a dispatcher, as a member
  of an interface is (`isErasedReceiver` in `BodyLowering.kt`, `mayBeOtherInstantiation` in
  `KirImport.kt`): the dispatcher switches on the class and turns numbers into boxes and back.
  `this` is exact, and so is a type with a number in it. A local class or an object written
  inside generic code uses the type parameters of the code around it without its type naming
  them: they count among its own (`classParameters`), and their arguments are those of the
  body being lowered where it is met (`KirImporter.contextSubst`, which `BodyBuilder` keeps
  current), so the iterator of `withIndex()` on a sequence of Ints is the one for Ints. `x is Box<*>` tests the family of
  classes (`KClassTarget.isAnyInstantiation`). `Devirtualize` makes the call direct again where
  it knows the class, which is nearly everywhere: the benchmarks did not move. Where the
  A value that comes from a cast to a generic class (`other as Pair<A, B>`, which Kotlin only
  tests by the class) is of an uncertain instantiation whatever its type says (`isUncertain`):
  its members are looked up under the type with `Any?` for every argument, a field through
  its getter, and a field compared with `==` is compared as the object the getter gives, so
  that a `Pair<Char, X>` equals the same pair made by code written for objects. Where the
  dispatcher is handed a value the implementation cannot take (a `List<Int>` asked
  `contains("x")`, or seen as a `List<Int?>` and asked `contains(null)`) it answers what a
  lookup that finds nothing answers (`CEmitter.dispatcher`).
- `kotlin.Unit` is nothing at all (`KUnitValue`) until it is needed as an object (`List<Unit>`,
  `"$unit"`, a lambda's result kept as a `T`): then it is `ktc2_unit_object`. As a type
  argument it counts as a reference.
- `ListLoops` finds the platform `ArrayList` by its name and by the names of what it needs
  of it (the fields `length`, `changes`, `array`, the function `checkChanges`): rename one in
  `Ktc2Collections.kt` and the loops silently go back to the iterator. The same for `HashMap`: the
  iterator classes `HashMapEntryIterator`, `HashMapKeyIterator`, `HashMapValueIterator` and
  their field `owner`, the fields `keyArray`, `valueArray`, `changes`, the functions
  `liveFrom` and `checkChanges` (`Ktc2HashMap.kt`), and the accessors of an entry by the
  names `component1`, `component2`, `key`, `value`. The loop it writes
  reads the storage without a test, which holds because the storage never shrinks and every
  change of size adds to `changes`: a new way to change the size has to add to it too.
  It also writes out the calls to `get`, `set` and `size` of an `ArrayList` (found by those
  names, with `checkIndex`): what it writes is what those functions do, so a change to one of
  them in `Ktc2Collections.kt` has to be made in `ListLoops.accessor` too.
- `CEmitter` writes a function in the header of its unit, as `static inline`, when its body
  is at most four lines of C and needs nothing but what that header declares (`inHeader`):
  it prints the body once to find out. A body that would need another unit's header, a
  string or a type id stays in the C file. A string literal is named by its text (`ktc2_lit_` and 128 bits of its
  SHA-256) and defined in every C file that uses it, weak (`selectany` on Windows) and behind an `#ifndef` of its name:
  the linker keeps one, so equal literals are one object in the program, as Kotlin's are (`KTC2_SHARED_STRING_LIT`).
  The names a C file keeps to itself (`is_3_0`) carry the number of the unit, so that `ktc2_all.c`, which includes every C file
  but the runtime (compiled beside it: it includes the system's headers, which a C library's
  own header may partly declare again), compiles.
- `kotlin.Number` is an abstract class without a class here: the boxed numbers extend it and
  have none. The importer treats it as an interface (`isNumberClass`): a class of the program
  that extends it implements it; a call on a `Number` goes through a dispatcher whose default,
  for what is no class of the program, is the runtime (`ktc2_number_toInt` and the like);
  `is Number` is `ktc2_is_number` or one of those classes. `CharSequence` and `Comparable`
  work the same way for `String` and the boxes.
- A function of the C runtime that can leave with an exception has to be named in
  `kRaisingRuntime` (`Kir.kt`): otherwise the call is not followed by the test, and the
  exception shows up later, somewhere else. There are three today.
- `hidden.txt` and `files.txt`: a class hidden too much or too little shows as an unresolved
  or an ambiguous call inside library sources, far from the cause.
- The copy of the stdlib jar without the hidden classes is cached in the system's temporary
  directory (`ktc2/kotlin-stdlib-<key>.jar`), keyed by the jar and the lists; if a compile
  error in library code makes no sense, delete it.
- Options travel from the driver to the compiler plugin as Java system properties
  (`ktc2.outDir`, `ktc2.main`, `ktc2.checks`...): the compiler is not re-entrant, and a
  property left set leaks into the next compilation in the same process, as in the tests.
- The compiler plugin API of Kotlin is experimental and the version is pinned (`2.5.0`): an upgrade is a task of its
  own (`gradle/libs.versions.toml`).
