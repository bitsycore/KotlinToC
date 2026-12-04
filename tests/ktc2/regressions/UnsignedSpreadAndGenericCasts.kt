// What kotlinx.serialization's CBOR and Protocol Buffers found: a spread of unsigned arrays into a vararg
// (`ulongArrayOf(*a, *b)`), and an object or a number cast to a type parameter or a value class in a branch that the
// copy of the code made for that type never takes (`bytes as T` where `T` is a number, `value as UByteArray`). Each
// stopped the translation.

package ktc2test.regressions.unsignedspreadandgenericcasts

import kotlin.test.Test

@OptIn(ExperimentalUnsignedTypes::class)
fun joined(first: ULongArray, second: ULongArray?): ULongArray = second?.let { ulongArrayOf(*first, 7uL, *it) } ?: first

@Suppress("UNCHECKED_CAST")
fun <T> bytesOr(asBytes: Boolean, other: T): T = if (asBytes) byteArrayOf(1, 2) as T else other

@OptIn(ExperimentalUnsignedTypes::class)
fun <T> describe(value: T): String = when (value) {
	is ByteArray -> "bytes ${value.size}"
	else -> if (value is UByteArray) "unsigned ${(value as UByteArray).size}" else "other $value"
}

@OptIn(ExperimentalUnsignedTypes::class)
@Test
fun main() {
	println(joined(ulongArrayOf(1uL, 2uL), ulongArrayOf(3uL)).joinToString())
	println(joined(ulongArrayOf(5uL), null).joinToString())
	println(bytesOr(false, 42))
	println((bytesOr<Any>(true, 0) as ByteArray).size)
	println(describe(3))
	println(describe(ubyteArrayOf(1u, 2u, 3u)))
}
