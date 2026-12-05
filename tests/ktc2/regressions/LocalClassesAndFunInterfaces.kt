// What the Kotlin compiler's box tests of local classes and fun interfaces found (tests/box/localClasses,
// tests/box/funInterface): a local class that creates another local class did not capture what that one captures; an
// `inner` class of a local class could not write a `var` its outer class captured; two function references made into
// a `fun interface` were never equal (they are since Kotlin 2.4, on the JVM and Kotlin/Native); and a reference made into
// `IFoo<in T>`, T an intersection type, gave its method a parameter of type Nothing, which C refuses; and a lambda made
// into a `fun interface` that gives an inherited member a body had no such member (AbstractMethodError); a function value
// that may be null, made into a `fun interface`, was wrapped when null.

package ktc2test.regressions.localclassesandfuninterfaces

import kotlin.test.Test

fun createsCapturing(): String {
	var vText = ""

	class Captures {
		override fun toString() = vText
	}

	class Creator {
		fun make() = Captures()
	}

	vText = "created"
	return Creator().make().toString()
}

fun innerWritesOuterCapture(): String {
	var vLog = ""

	class Outer(val x: Int) {
		inner class Inner {
			fun copy(): Outer {
				vLog += "copy;"
				return Outer(x)
			}
		}

		init {
			vLog += "init;"
		}
	}

	Outer(1).Inner().copy()
	return vLog
}

fun interface Action {
	fun run()
}

fun asAction(action: Action): Any = action

fun topLevel() {}

interface Top
interface Unrelated
interface A : Top, Unrelated
interface B : Top, Unrelated

fun interface Consumer<T : Top> {
	fun accept(value: T)
}

class Checker<T : Top> {
	@Suppress("UNCHECKED_CAST")
	fun check(consumer: Consumer<in T>) {
		consumer.accept(object : A {} as T)
	}
}

fun interface Base {
	fun describe(): String
}

fun interface Proxy : Base {
	override fun describe(): String = "proxy " + number()

	fun number(): Int
}

fun describeBase(base: Base) = base.describe()

fun describeProxy(proxy: Proxy) = proxy.describe()

fun isNullAction(action: Action?): Boolean = action == null

fun maybe(given: Boolean): (() -> Unit)? = if (given) { {} } else null

fun consumeAny(value: Any) {
	println("consumed")
}

@Test
fun main() {
	println(createsCapturing())
	println(innerWritesOuterCapture())

	fun local() {}
	fun other() {}
	println(asAction(::topLevel) == asAction(::topLevel))
	println(asAction(::local) == asAction(::local))
	println(asAction(::local) == asAction(::other))
	println(asAction(::local).hashCode() == asAction(::local).hashCode())
	val vLambda = { }
	println(asAction(vLambda) == asAction(vLambda))

	val vChecker = if ("".isEmpty()) Checker<A>() else Checker<B>()
	vChecker.check(::consumeAny)

	println(describeProxy { 10 })
	println(describeBase(Proxy { 20 }))
	println(describeBase { "base" })
	println(isNullAction(maybe(false)))
	println(isNullAction(maybe(true)))
}
