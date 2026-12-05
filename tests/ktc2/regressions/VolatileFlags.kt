// What the Kotlin compiler's box tests of volatile found (tests/box/volatile/messagePassing): `@Volatile` was ignored, so
// a thread that waits for another's flag (`while (flag != 1) {}`) read it once and waited forever, and a value written
// before the flag was not sure to be seen after it. A `@Volatile` number or Boolean, global or field, is now read and
// written in program order by every thread, as Kotlin's `@Volatile` is.

package ktc2test.regressions.volatileflags

import kotlin.concurrent.Volatile
import kotlin.test.Test
import ktc2.concurrent.thread

@Volatile
var turn = 0
var message = -1

class Mailbox {
	@Volatile
	var ready = false
	var value = 0
}

@Test
fun main() {
	var vFailures = 0
	val vWriter = thread {
		repeat(2000) {
			while (turn != 0) {}
			message = it
			turn = 1
		}
	}
	val vReader = thread {
		repeat(2000) {
			while (turn != 1) {}
			if (message != it) vFailures++
			turn = 0
		}
	}
	vWriter.join()
	vReader.join()
	println(vFailures)
	val vMailbox = Mailbox()
	val vSender = thread {
		vMailbox.value = 42
		vMailbox.ready = true
	}
	while (!vMailbox.ready) {}
	println(vMailbox.value)
	vSender.join()
}
