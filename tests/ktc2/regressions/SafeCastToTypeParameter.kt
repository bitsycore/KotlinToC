// What the Kotlin compiler's box tests of ir found: `x as? T` of a type parameter that is not reified tested nothing, where
// Kotlin tests what T's first bound says (`T : I<T>`: null for what is not an I), as T is erased to it there. And
// `x as T` of a reified T that is a number (`checkcast<Int>("abc")`) checked nothing: it throws ClassCastException.

package ktc2test.regressions.safecasttotypeparameter

import kotlin.test.Test

interface I<T>
interface J<T>

class Both : I<Both>, J<Both>
class OnlyI : I<OnlyI>

fun <T : I<T>> asI(a: Any): Boolean = a as? T != null

fun <T> asBoth(a: Any): Boolean where T : I<T>, T : J<T> = a as? T != null

fun <T> asAnything(a: Any): Boolean = a as? T != null

inline fun <reified T> checkcast(x: Any?): T = x as T

@Test
fun main() {
	println("${asI<Both>(Any())} ${asI<Both>(Both())} ${asI<Both>(OnlyI())}")
	println("${asBoth<Both>(Any())} ${asBoth<Both>(OnlyI())} ${asBoth<Both>(Both())}")
	println("${asAnything<Both>(Any())} ${asAnything<Both>("text")}")
	println(checkcast<Int>(1) + 1)
	try {
		println(checkcast<Int>("abc"))
	} catch (e: ClassCastException) {
		println("ClassCastException")
	}
}
