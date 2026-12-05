// What the Kotlin compiler's box tests of several files found: a local named as a keyword of C that a compiler of
// Windows defines as a macro with `_` before it (`inline`, which ktc2 named `_inline`); an enum whose entries each
// pass an object expression (`A(object : I {...})`), which gave every one the same C type; a non-local return
// from an inline lambda inside `try`/`finally` whose other way out is a lambda that throws (`Nothing`); and an object
// expression in an inline function with a reified type parameter, whose members read it as `Any` (`T::class`, `is T`).

package ktc2test.regressions.severalfileboxfindings

import kotlin.test.Test

class Inline {
	inline fun <T> identity(x: T): T = x
}

fun keywordNames(): Int {
	val inline = Inline()
	val _inline = 1
	val register = 2
	return inline.identity(_inline) + register
}

interface I {
	fun foo(): String
}

enum class E(val i: I, val l: () -> String) {
	A(object : I {
		override fun foo(): String = "AI"
	}, { "AL" }),
	B(object : I {
		override fun foo(): String = "BI"
	}, { "BL" }),
}

val sb = StringBuilder()

class ReceiveChannel<out T>

inline fun <T, R> ReceiveChannel<T>.consume(block: ReceiveChannel<T>.() -> R): R {
	try {
		return block()
	} finally {
		sb.append("finally ")
	}
}

@Suppress("UNCHECKED_CAST")
inline fun <T> ReceiveChannel<T>.elementAtOrElse(index: Int, defaultValue: (Int) -> T): T =
	consume {
		if (index < 0) return defaultValue(index)
		return 42 as T
	}

fun <T> ReceiveChannel<T>.elementAt(index: Int): T = elementAtOrElse(index) { throw IndexOutOfBoundsException("at $it") }

interface Named {
	fun name(): String?
	fun accepts(x: Any): Boolean
}

inline fun <reified T> named(): Named = object : Named {
	override fun name(): String? = T::class.simpleName
	override fun accepts(x: Any): Boolean = x is T
}

class Small
class Large

@Test
fun main() {
	val vSmall = named<Small>()
	val vLarge = named<Large>()
	println("${vSmall.name()} ${vLarge.name()} ${vSmall.accepts(Small())} ${vSmall.accepts(Large())} ${vLarge.accepts(Large())}")
	println(keywordNames())
	println(E.A.i.foo() + E.A.l() + E.B.i.foo() + E.B.l())
	sb.append(ReceiveChannel<Int>().elementAt(0))
	println(sb)
	try {
		ReceiveChannel<Int>().elementAt(-1)
	} catch (e: IndexOutOfBoundsException) {
		println(e.message)
	}
	println(sb)
}
