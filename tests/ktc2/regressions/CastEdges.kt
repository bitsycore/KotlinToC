// What the Kotlin compiler's box tests of casts found (tests/box/casts): a number cast to a number of another kind
// (`it as Byte` of an Int, through a generic lambda) and `Unit as? Any` were refused; `null as T` where `T : Any` is a
// number here gave its zero, and `t as (T & Any)` of a null passed, where both throw NullPointerException.

package ktc2test.regressions.castedges

import kotlin.test.Test

fun <T> attempt(value: T, block: (T) -> Any?): String = try {
	"value ${block(value)}"
} catch (e: ClassCastException) {
	"ClassCastException"
} catch (e: NullPointerException) {
	"NullPointerException"
}

fun nothing() {}

fun <T : Any> nullAs(): T = null as T

fun <T> notNull(value: T) = value as (T & Any)

@Suppress("UNCHECKED_CAST", "CAST_NEVER_SUCCEEDS")
@Test
fun main() {
	println(attempt(1) { it as Byte })
	println(attempt(1.0) { it as Float })
	println(attempt(1) { it as Int })
	println(nothing() as? Any)
	println(nothing() as? Int)
	println(attempt(0) { nullAs<Int>() })
	println(attempt(0) { nullAs<String>() })
	println(attempt<Any?>(null) { notNull(it) })
	println(attempt<Any?>("text") { notNull(it) })
}
