// What the Kotlin compiler's box tests of inlineClasses found: a value class whose property is of a type parameter bounded
// by another value class of a number (`IcOverIc<T : IcLong<Long>>`) read it as `IcLong<Any>`, whose field is an object,
// where the instance is an `IcLong<Long>`, whose field is a number: a crash. A class's argument that nothing says is
// now its bound when that bound is a number, the one thing an instance can hold.

package ktc2test.regressions.numberboundarguments

import kotlin.jvm.JvmInline
import kotlin.test.Test

@JvmInline
value class IcLong<T : Long>(val l: T) {
	fun simple(): String = l.toString()
}

@JvmInline
value class IcOverIc<T : IcLong<Long>>(val o: T) {
	fun simple(): String = o.toString()
	fun inner(): String = o.simple()
}

class Holder<T : Int>(val value: T)

class Outer<H : Holder<Int>>(val holder: H) {
	fun twice(): Int = holder.value * 2
}

inline fun call(block: () -> String): String = block()

@Test
fun main() {
	val vOver = IcOverIc(IcLong(6))
	println(vOver.simple())
	println(vOver.inner())
	println(call(vOver::simple))
	println(Outer(Holder(21)).twice())
}
