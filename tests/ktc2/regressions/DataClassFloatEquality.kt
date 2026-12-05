// What the Kotlin compiler's box tests of IEEE 754 found (tests/box/ieee754/dataClass): a data class's own `equals`
// compares a member of type `Double?` as `Double.equals` does (NaN equals NaN, 0.0 is not -0.0), as it does one of
// type `Double`; ktc2 compared it as numbers, as `==` on `Double?` written out does.

package ktc2test.regressions.dataclassfloatequality

import kotlin.test.Test

data class Point(val x: Double, val y: Double?, val z: Float?)

@Test
fun main() {
	println(Point(Double.NaN, Double.NaN, Float.NaN) == Point(Double.NaN, Double.NaN, Float.NaN))
	println(Point(0.0, 0.0, 0.0f) == Point(0.0, -0.0, 0.0f))
	println(Point(0.0, null, null) == Point(0.0, null, null))
	println(Point(0.0, 1.0, null) == Point(0.0, null, null))
	val vNaN: Double? = Double.NaN
	println(vNaN == Double.NaN)
}
