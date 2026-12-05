// What the Kotlin compiler's box tests of annotations found (tests/box/annotations/instances): an instance of an
// annotation class had `Any`'s `toString`, `equals` and `hashCode`, where Kotlin gives it `@pkg.Name(a=1, b=[2, 3])`,
// equality member by member (arrays by their contents, unsigned ones too) and the JVM's hash.

package ktc2test.regressions.annotationinstances

import kotlin.test.Test

enum class Kind { ONE, TWO }

annotation class Inner(val text: String = "inner")

annotation class Outer(
	val name: String,
	val count: Int,
	val kind: Kind,
	val inner: Inner,
	val numbers: IntArray,
	val words: Array<String>,
	val unsigned: UIntArray,
	val flag: Boolean = true,
)

@OptIn(ExperimentalUnsignedTypes::class)
fun make(count: Int) = Outer("name", count, Kind.TWO, Inner(), intArrayOf(1, 2), arrayOf("a", "b"), uintArrayOf(3u, 4u))

@Test
fun main() {
	println(Inner())
	println(make(1))
	println(make(1) == make(1))
	println(make(1) == make(2))
	println(make(1).hashCode() == make(1).hashCode())
	println(Inner().hashCode())
	println(Inner("other").hashCode())
	val vAny: Any = Inner()
	println(vAny == Inner())
	println(vAny.toString())
}
