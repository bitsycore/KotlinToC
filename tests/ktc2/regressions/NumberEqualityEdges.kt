// What the Kotlin compiler's box tests of binaryOp found: `==` between a `Double` and an `Int` through type parameters
// (`fun <A : Double, B : Any> eq(a: A, b: B) = a == b`) compared them as numbers, where it is `equals` of two boxes of
// different kinds (false); and `b?.x == f()` with `b` null evaluated `f()`, which Kotlin/Native and the JVM do not. For a
// plain variable (`n == f()`, `n` null) they differ: the JVM calls `f()`, Kotlin/Native does not, and ktc2 does as Native.

package ktc2test.regressions.numberequalityedges

import kotlin.test.Test

fun <A : Double, B : Any> same(a: A, b: B) = a == b

fun <A : Double?, B : Any?> sameNullable(a: A, b: B) = a == b

var log = ""

fun counted(): Int {
	log += "f"
	return 1
}

class Box(val x: Int)

@Test
fun main() {
	println(same(0.0, 0))
	println(sameNullable(0.0, 0))
	println(same(1.0, 1.0))
	val vBox: Box? = null
	println(vBox?.x == counted())
	println(log)
	val vSome: Int? = 1
	val vNone: Int? = null
	println(vSome == counted())
	println(counted() == vNone)
	println(log)
}
