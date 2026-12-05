// What the Kotlin compiler's box tests of unit, lateinit, typeMapping and nothingValue found: a top-level property of
// type `Unit` was refused (and its getter crashed the importer); a field of that type was given a call that returns
// nothing, which C refuses; `return Unit` in a function of type `Any` returned nothing; `x is Nothing` and `x is Nothing?`
// were not supported; and a call of type `Nothing` by inference (`fun <T> f(): T` with `T` as `Nothing`) that returned
// went on, where Kotlin throws `KotlinNothingValueException`.

package ktc2test.regressions.unitandnothingvalues

import kotlin.test.Test

val unitValue = Unit
val unitCopy = unitValue
var calls = 0

fun count() {
	calls++
}

val counted = count()

class Holder {
	var unit: Unit = Unit
}

fun unitAsAny(): Any {
	calls++
	return Unit
}

@Suppress("UNCHECKED_CAST")
fun <T> anything(): T = Any() as T

fun <T> Any.decode(): T = anything()

@Test
fun main() {
	println(unitCopy)
	println(counted)
	val vHolder = Holder()
	vHolder.unit = count()
	println(vHolder.unit)
	println(unitAsAny())
	println(calls)
	println("" is Nothing)
	println(null is Nothing?)
	println(unitAsAny() is Nothing?)
	println(calls)
	try {
		val vValue: String = "text".decode<Nothing>() ?: "fallback"
		println(vValue)
	} catch (e: Exception) {
		println(e::class.simpleName)
	}
}
