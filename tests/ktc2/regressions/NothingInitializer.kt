// A property whose initializer never gives a value (`val todo: String = TODO()`, the box test
// properties/unreachableUninitializedProperty) had its result stored, which C refuses: it runs, and throws.

package ktc2test.regressions.nothinginitializer

import kotlin.test.Test

class Unfinished {
	val ready = "ready"
	val todo: String = TODO("not yet")
	val after: String = "after"
}

@Test
fun main() {
	try {
		println(Unfinished().after)
	} catch (e: NotImplementedError) {
		println("NotImplementedError: ${e.message}")
	}
}
