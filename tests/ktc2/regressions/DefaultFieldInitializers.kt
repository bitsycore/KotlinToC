// What the Kotlin compiler's box tests of secondary constructors found (tests/box/secondaryConstructors/
// fieldInitializerOptimization): the JVM and Kotlin/Native leave out a property initializer that gives the field its
// default value (`false`, `0`, `null`, but not `-0.0`), so what the superclass constructor stored through an override
// stays; ktc2 ran the initializer and wrote the zero back.

package ktc2test.regressions.defaultfieldinitializers

import kotlin.test.Test

open class Base {
	open fun setup() {}

	init {
		setup()
	}
}

class Derived : Base() {
	override fun setup() {
		flag = true
		count = 4
		small = 2.toByte()
		ratio = 7.0
		negative = 9.0
		text = "set"
		boxed = 5
		named = "kept"
	}

	var flag = false
	var count = 0
	var small = 0.toByte()
	var ratio = 0.0
	var negative = -0.0
	var text: String? = null
	var boxed: Int? = 0
	var named = ""
}

@Test
fun main() {
	val vDerived = Derived()
	println(vDerived.flag)
	println(vDerived.count)
	println(vDerived.small)
	println(vDerived.ratio)
	println(1.0 / vDerived.negative)
	println(vDerived.text)
	println(vDerived.boxed)
	println(vDerived.named)
}
