// What the Kotlin compiler's box tests of constants, initializers, stringTrim and secondaryConstructors found: an equal
// string literal in two classes was two objects (one per C file; the JVM and Kotlin/Native have one); a boxed Byte or
// Short of a small value was a new object each time (both keep them, as they keep small Ints); `trimIndent()` and
// `trimMargin()` of a constant were computed at each call, where the compiler folds them into one constant; and a
// property initializer of the default value was run after the superclass's constructor, writing over what it stored.

package ktc2test.regressions.sharedconstantsandboxes

import kotlin.test.Test

object First {
	val text = "shared$"
}

object Second {
	val text = "shared$"
}

fun indented(): String = """
	Hello,
	World
""".trimIndent()

fun margined(): String = """
	|Hello,
	|World
""".trimMargin()

@Test
fun main() {
	println(First.text === Second.text)
	val vOne: Byte = 1
	val vByte: Any = (vOne + vOne).toByte()
	val vByteAgain: Any = 2.toByte()
	println(vByte === vByteAgain)
	val vShort: Any = (vOne + vOne).toShort()
	val vShortAgain: Any = 2.toShort()
	println(vShort === vShortAgain)
	println(indented() === indented())
	println(margined() === margined())
	println(indented())
}
