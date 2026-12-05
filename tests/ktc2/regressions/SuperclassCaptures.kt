// What the Kotlin compiler's box tests of inner classes found (tests/box/innerNested/superConstructorCall): a class whose
// superclass is an `inner` class of another class, or a local class that captured values, never stored what the
// superclass reads them from (its outer object, its captures): the allocation site fills them only for the class it
// creates. It crashed, or read null.

package ktc2test.regressions.superclasscaptures

import kotlin.test.Test

open class Father(val param: String) {
	abstract inner class InClass {
		fun work(): String = param
	}

	inner class Child(p: String) : Father(p) {
		inner class Child2 : Father.InClass {
			constructor() : super()
		}

		fun local(): InClass {
			class Local : Father.InClass()
			return Local()
		}

		fun anonymous(): InClass = object : Father.InClass() {}
	}
}

fun localWithClosure(): String {
	val vResult = "captured"

	open class Local(val ok: Boolean) {
		fun result() = if (ok) vResult else "fail"
	}

	class Derived : Local(true)

	val vSuffix = "!"

	class Twice : Local(true) {
		fun both() = result() + vSuffix
	}

	return Derived().result() + " " + Twice().both() + " " + object : Local(true) {}.result()
}

@Test
fun main() {
	val vChild = Father("outer").Child("child")
	println(vChild.Child2().work())
	println(vChild.local().work())
	println(vChild.anonymous().work())
	println(localWithClosure())
}
