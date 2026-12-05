// What the Kotlin compiler's box tests of primitive types found (tests/box/primitiveTypes): `number == object` called the
// object's `equals` (an asymmetric one answered for the number); `===` between a number and an object was always false,
// where a boolean or a small integer boxed is the one box kept for it; and `i === i` of a local number was written as a
// comparison C compilers refuse.

package ktc2test.regressions.numberequalitywithobjects

import kotlin.test.Test

class Pretender(val value: Int) {
	override fun equals(other: Any?): Boolean = other is Int && other == value
	override fun hashCode(): Int = value
}

fun sameAsTrue(value: Any): Boolean = value === true

fun sameAsFive(value: Any): Boolean = value === 5

@Test
fun main() {
	val vPretender: Any = Pretender(42)
	val vNumber = 42
	println(vPretender == vNumber)
	println(vNumber == vPretender)
	val vBoxed: Any = 42
	println(vNumber == vBoxed)
	println(vNumber == (42L as Any))

	println(sameAsTrue(true))
	println(sameAsTrue(false))
	println(sameAsFive(5))
	println(sameAsFive("5"))

	val vSelf = 10000
	@Suppress("DEPRECATED_IDENTITY_EQUALS")
	println(vSelf === vSelf)
}
