// What the Kotlin compiler's box tests of bridges found (tests/box/bridges): a map whose override of `get` takes no null,
// asked `get(null)` through a view of it that lets null in, answered what its override gives for something (the JVM and
// Kotlin/Native answer null without calling it, as for `containsKey`, `remove`, `contains`, `indexOf`); and an override
// that takes a String, reached through a view of its class that erases the type, read what it was given as a String
// when the call came through the form of the dispatcher whose result is borrowed (it is a ClassCastException).

package ktc2test.regressions.specialbridges

import kotlin.test.Test

private object Everything : MutableMap<Any, Int> {
	override fun containsKey(key: Any): Boolean = true
	override fun containsValue(value: Int): Boolean = true
	override fun get(key: Any): Int = 1
	override fun remove(key: Any): Int = 1
	override val size: Int get() = 0
	override fun isEmpty(): Boolean = true
	override fun put(key: Any, value: Int): Int? = throw UnsupportedOperationException()
	override fun putAll(from: Map<out Any, Int>): Unit = throw UnsupportedOperationException()
	override fun clear(): Unit = throw UnsupportedOperationException()
	override val entries: MutableSet<MutableMap.MutableEntry<Any, Int>> get() = throw UnsupportedOperationException()
	override val keys: MutableSet<Any> get() = throw UnsupportedOperationException()
	override val values: MutableCollection<Int> get() = throw UnsupportedOperationException()
}

interface Named {
	val name: String
}

class Item(override val name: String) : Named

class Names : AbstractList<Named>() {
	private val mItems = listOf(Item("a"), Item("b"))
	override val size: Int get() = mItems.size
	override fun get(index: Int): Named = mItems[index]
	override fun contains(element: Named): Boolean = mItems.any { it.name == element.name }
	override fun indexOf(element: Named): Int = mItems.indexOfFirst { it.name == element.name }
}

open class Base<T> {
	open fun echo(x: T): String = "base"
}

class Texts : Base<String>() {
	override fun echo(x: String): String = x.uppercase()
}

class Data(val x: Int)

@Suppress("UNCHECKED_CAST")
@Test
fun main() {
	val vMap = Everything as MutableMap<Any?, Any?>
	println(vMap.get(null))
	println(vMap.containsKey(null))
	println(vMap.containsValue(null))
	println(vMap.remove(null))
	println(vMap.get("key"))

	val vNames = Names() as List<Any?>
	println(vNames.contains(Item("b")))
	println(vNames.contains("b"))
	println(vNames.contains(null))
	println(vNames.indexOf("a"))
	println(vNames.indexOf(Item("a")))

	println((Texts() as Base<String>).echo("text"))
	try {
		val vText = (Texts() as Base<Data>).echo(Data(1))
		println("no exception: ${vText.length}")
	} catch (e: ClassCastException) {
		println("ClassCastException")
	}
}
