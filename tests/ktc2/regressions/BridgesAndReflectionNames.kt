// What the Kotlin compiler's box tests of collections, specialBuiltins, sam, reflection, lateinit and inline found:
// `remove(element)` of an `AbstractMutableList` went through `indexOf` (the JVM and Kotlin/Native go through the
// iterator, which a subclass may give); a `List<Nothing>` asked `indexOf("")` through a `List<String>` called its
// override, where Kotlin's bridge answers -1; a `fun interface` whose one member is `toString` was not the lambda when
// called as `Any`'s; a local class had a qualified name and a property reference lacked "(Kotlin reflection is not
// available)"; `typeOf` gave a type parameter that is not reified as the type of the instance; `this::bar.isInitialized`
// of an inherited `lateinit` failed; and a value class over a reference, as a type parameter bounded by it in an inline
// function, was read as the struct while it was in its box.

package ktc2test.regressions.bridgesandreflectionnames

import kotlin.reflect.KProperty
import kotlin.reflect.KTypeParameter
import kotlin.reflect.typeOf
import kotlin.test.Test

class IteratorList : AbstractMutableList<Int>() {
	override fun iterator(): MutableIterator<Int> = mutableListOf(0).iterator()
	override val size = 0
	override fun add(index: Int, element: Int) {}
	override fun get(index: Int) = index
	override fun removeAt(index: Int) = index
	override fun set(index: Int, element: Int) = index
}

object NothingList : AbstractList<Nothing>() {
	override val size: Int get() = 0
	override fun get(index: Int): Nothing = throw IndexOutOfBoundsException()
	override fun contains(element: Nothing): Boolean = true
	override fun indexOf(element: Nothing): Int = -2
}

fun interface Named {
	override fun toString(): String
}

fun describe(value: Any) = value.toString()

object Delegate {
	operator fun getValue(owner: Any?, property: KProperty<*>): String = property.toString()
}

val delegated: String by Delegate

class Container<T>

fun <X> parameterOf(): KTypeParameter = typeOf<Container<X>>().arguments.single().type!!.classifier as KTypeParameter

fun <X> otherParameterOf(): KTypeParameter = typeOf<Container<X>>().arguments.single().type!!.classifier as KTypeParameter

open class Base {
	lateinit var late: String

	inner class Sub : Base() {
		fun isLateSet() = this::late.isInitialized
	}
}

@JvmInline
value class Wrapper(val text: String)

@Suppress("UNCHECKED_CAST")
inline fun <T : Wrapper> unwrap(value: T = Wrapper("default") as T): String = value.text

@Test
fun main() {
	println(IteratorList().remove(0))
	@Suppress("UNCHECKED_CAST")
	val vStrings = NothingList as List<String>
	println(vStrings.indexOf(""))
	println(vStrings.contains(""))
	val vNamed = Named { "named" }
	println(describe(vNamed) + " " + vNamed.toString())
	class Local
	println(Local::class.qualifiedName)
	println(Local()::class.qualifiedName)
	println(delegated)
	println(parameterOf<Int>().name)
	println(parameterOf<Int>() == parameterOf<String>())
	println(parameterOf<Int>() == otherParameterOf<Int>())
	println(Base().Sub().isLateSet())
	println(unwrap<Wrapper>() + " " + unwrap(Wrapper("given")))
}
