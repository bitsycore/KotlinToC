// An object cast to a number (`it as Int` where `it` is a String, inferred so by a builder: the box test
// inference/pcla/substituteStubTypeIntolambdaParameterDescriptor) stopped the translation; a value that is not that
// number's box throws ClassCastException, which the program can catch, as on the JVM and Kotlin/Native.

package ktc2test.regressions.objectcasttonumber

import kotlin.test.Test

fun asNumber(value: Any?): String = try {
	val vNumber = value as Int
	"number $vNumber"
} catch (e: ClassCastException) {
	"ClassCastException"
} catch (e: NullPointerException) {
	"NullPointerException"
}

fun asNullableNumber(value: Any?): String = try {
	val vNumber = value as Int?
	"number $vNumber"
} catch (e: ClassCastException) {
	"ClassCastException"
}

@Test
fun main() {
	println(asNumber(5))
	println(asNumber("text"))
	println(asNumber(5L))
	println(asNumber(null))
	println(asNullableNumber(null))
	println(asNullableNumber(7))
	println(asNullableNumber(2.5))
}
