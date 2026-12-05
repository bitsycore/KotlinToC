// What the Kotlin compiler's box tests of delegated properties found (tests/box/delegatedProperty): two top-level
// extension properties of one name had one global for both delegates (the second's value read for both, and the global
// released twice); a property delegated to the object itself leaked it (its field held it); an extension property
// delegated to another property of its object crashed the translation; and a local delegated `var` used from an object
// expression gave its accessor a field name C refuses.

package ktc2test.regressions.delegatedpropertyedges

import kotlin.properties.Delegates
import kotlin.reflect.KProperty
import kotlin.test.Test

open class Shape
object Circle : Shape()
object Square : Shape()

class Named(val value: String) {
	operator fun getValue(thisRef: Shape, property: Any): String = value
}

val Circle.label by Named("circle")
val Square.label by Named("square")

class Self {
	val text: String by this
	operator fun getValue(thisRef: Any?, property: KProperty<*>): String = "self ${property.name}"
}

class Holder {
	var stored: String = "kept"
	var alias: String by this::stored
}

fun localDelegate(): String {
	var vText: String by Delegates.notNull()
	object {
		fun fill() {
			vText = "filled"
		}
	}.fill()
	return vText
}

@Test
fun main() {
	println(Circle.label + " " + Square.label)
	println(Self().text)
	val vHolder = Holder()
	vHolder.alias = "changed"
	println(vHolder.stored + " " + vHolder.alias)
	println(localDelegate())
}
