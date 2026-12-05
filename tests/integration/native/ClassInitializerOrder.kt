package classinitializerorder

// `.expected` is what Kotlin/Native prints: it initializes a class (its companion object) when the first object is made,
// after the constructor's arguments are evaluated; the JVM does it before them (`NEW` runs the class initializer). Found
// with the box test `coroutines/suspendInTheMiddleOfObjectConstructionEvaluationOrder`, where the JVM agrees with Native.

val logger = StringBuilder()

inline fun <T> logged(message: String, result: () -> T): T {
	logger.append(message)
	return result()
}

fun plain(message: String): String {
	logger.append(message)
	return "K"
}

class A(val first: String, val second: String) {
	init {
		logger.append("A.<init>;")
	}

	companion object {
		init {
			logger.append("A.<clinit>;")
		}
	}
}

class B(val first: String) {
	init {
		logger.append("B.<init>;")
	}

	companion object {
		init {
			logger.append("B.<clinit>;")
		}
	}
}

fun main() {
	val vA = A(logged("args;") { "O" }, plain("more;"))
	B(plain("bargs;"))
	B(plain("again;"))
	println(logger)
	println(vA.first + vA.second)
}
