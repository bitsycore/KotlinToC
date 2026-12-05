// What the Kotlin compiler's box tests of casts found (tests/box/casts): a failed cast's ClassCastException had no
// message, where Kotlin/Native's says "class A cannot be cast to class B", a local class named by its function
// (`main$Local`); a cast to `Nothing` and the casts and type tests of C addresses (`NativePtr`, `CPointer`) were
// refused. The JVM's message names its modules too, and it has no C addresses: `.expected` is what Kotlin/Native prints.

@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package castslikenative

import kotlinx.cinterop.*

class Shape

fun noPointer(): COpaquePointer? = null

fun noAddress(): NativePtr? = null

fun failure(block: () -> Any?): String = try {
	block()
	"no exception"
} catch (e: ClassCastException) {
	"ClassCastException: ${e.message}"
} catch (e: NullPointerException) {
	"NullPointerException"
}

fun main() {
	class Local
	val vAnonymous: Any = object {}
	println(failure { Shape() as String })
	println(failure { Local() as Shape })
	println(failure { Shape() as Local })
	println(failure { vAnonymous as Shape })
	println(failure { "text" as Nothing })
	println(failure { null as Nothing })
	println((null as COpaquePointer?) == null)
	println((noPointer() as? COpaquePointer) == null)
	println(noPointer() is COpaquePointer)
	println(noPointer() is COpaquePointer?)
	println(noAddress() is NativePtr)
	println((noAddress() as NativePtr?) == null)
}
