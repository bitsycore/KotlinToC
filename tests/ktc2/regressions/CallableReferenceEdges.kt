// What the Kotlin compiler's box tests of callable references found (tests/box/callableReference): an array made with a
// function reference (`CharArray(n, text::get)`), a `fun interface` whose method has a receiver made from a reference,
// a property reference called as a function and tested as a `KMutableProperty`, and a `var` of an `init` block that a
// lambda changes. Each stopped the translation, crashed (`AbstractMethodError`), or computed something else.

package ktc2test.regressions.callablereferenceedges

import kotlin.reflect.KMutableProperty
import kotlin.reflect.KProperty
import kotlin.test.Test

class Text(val value: String) {
	fun at(index: Int): Char = value[index]
}

fun square(index: Int): Int = index * index

fun interface Joiner {
	fun String.join(other: String): String
}

fun String.glued(other: String): String = "$this+$other"

var gCount = 1

class Box(var content: String)

class Counted {
	val total: Int

	init {
		var vSum = 0
		listOf(1, 2, 3).forEach { vSum += it }
		run { vSum *= 10 }
		val vAdd = { vSum += 1 }
		vAdd()
		total = vSum
	}
}

@Test
fun main() {
	println(CharArray(3, Text("abc")::at).concatToString())
	println(IntArray(4, ::square).joinToString())

	val vJoiner = Joiner(String::glued)
	println(with(vJoiner) { "a".join("b") })

	println((::gCount)())
	val vContent = Box::content
	println(vContent is KMutableProperty<*>)
	println(vContent is KProperty<*>)
	val vBox = Box("old")
	vContent.set(vBox, "new")
	println(vContent(vBox))
	println(vContent.name)

	println(Counted().total)
}
