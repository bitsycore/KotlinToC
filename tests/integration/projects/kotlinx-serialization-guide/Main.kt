// Runs each example of kotlinx.serialization's guide (guide/example, v1.13.0) in turn, as the guide's own tests do
// (guide/test, which capture what each prints). An example that throws prints the exception's class and the first line
// of its message, as the guide shows it: the lines after it are each platform's hints (Kotlin/Native's library adds two
// to "Serializer for class ... is not found"). The examples left out, and why, are in module.ktc2.toml.

fun run(name: String, example: () -> Unit) {
	println("== $name")
	try {
		example()
	} catch (e: Exception) {
		println("Exception: ${e::class.simpleName}: ${e.message?.lineSequence()?.first()}")
	}
}

fun main() {
	run("exampleBasic01") { example.exampleBasic01.main() }
	run("exampleBasic02") { example.exampleBasic02.main() }
	run("exampleBasic03") { example.exampleBasic03.main() }
	run("exampleBuiltin01") { example.exampleBuiltin01.main() }
	run("exampleBuiltin02") { example.exampleBuiltin02.main() }
	run("exampleBuiltin03") { example.exampleBuiltin03.main() }
	run("exampleBuiltin04") { example.exampleBuiltin04.main() }
	run("exampleBuiltin05") { example.exampleBuiltin05.main() }
	run("exampleBuiltin06") { example.exampleBuiltin06.main() }
	run("exampleBuiltin07") { example.exampleBuiltin07.main() }
	run("exampleBuiltin08") { example.exampleBuiltin08.main() }
	run("exampleBuiltin09") { example.exampleBuiltin09.main() }
	run("exampleBuiltin10") { example.exampleBuiltin10.main() }
	run("exampleBuiltin11") { example.exampleBuiltin11.main() }
	run("exampleBuiltin12") { example.exampleBuiltin12.main() }
	run("exampleBuiltin13") { example.exampleBuiltin13.main() }
	run("exampleClasses01") { example.exampleClasses01.main() }
	run("exampleClasses02") { example.exampleClasses02.main() }
	run("exampleClasses03") { example.exampleClasses03.main() }
	run("exampleClasses04") { example.exampleClasses04.main() }
	run("exampleClasses05") { example.exampleClasses05.main() }
	run("exampleClasses06") { example.exampleClasses06.main() }
	run("exampleClasses07") { example.exampleClasses07.main() }
	run("exampleClasses08") { example.exampleClasses08.main() }
	run("exampleClasses09") { example.exampleClasses09.main() }
	run("exampleClasses10") { example.exampleClasses10.main() }
	run("exampleClasses11") { example.exampleClasses11.main() }
	run("exampleClasses12") { example.exampleClasses12.main() }
	run("exampleClasses13") { example.exampleClasses13.main() }
	run("exampleClasses14") { example.exampleClasses14.main() }
	run("exampleClasses15") { example.exampleClasses15.main() }
	run("exampleClasses16") { example.exampleClasses16.main() }
	run("exampleFormats01") { example.exampleFormats01.main() }
	run("exampleFormats02") { example.exampleFormats02.main() }
	run("exampleFormats03") { example.exampleFormats03.main() }
	run("exampleFormats04") { example.exampleFormats04.main() }
	run("exampleFormats05") { example.exampleFormats05.main() }
	run("exampleFormats06") { example.exampleFormats06.main() }
	run("exampleFormats07") { example.exampleFormats07.main() }
	run("exampleFormats08") { example.exampleFormats08.main() }
	run("exampleFormats09") { example.exampleFormats09.main() }
	run("exampleFormats10") { example.exampleFormats10.main() }
	run("exampleFormats11") { example.exampleFormats11.main() }
	run("exampleFormats12") { example.exampleFormats12.main() }
	run("exampleFormats13") { example.exampleFormats13.main() }
	run("exampleFormats14") { example.exampleFormats14.main() }
	run("exampleFormats15") { example.exampleFormats15.main() }
	run("exampleFormats16") { example.exampleFormats16.main() }
	run("exampleJson01") { example.exampleJson01.main() }
	run("exampleJson02") { example.exampleJson02.main() }
	run("exampleJson03") { example.exampleJson03.main() }
	run("exampleJson04") { example.exampleJson04.main() }
	run("exampleJson05") { example.exampleJson05.main() }
	run("exampleJson06") { example.exampleJson06.main() }
	run("exampleJson07") { example.exampleJson07.main() }
	run("exampleJson08") { example.exampleJson08.main() }
	run("exampleJson09") { example.exampleJson09.main() }
	run("exampleJson10") { example.exampleJson10.main() }
	run("exampleJson11") { example.exampleJson11.main() }
	run("exampleJson12") { example.exampleJson12.main() }
	run("exampleJson13") { example.exampleJson13.main() }
	run("exampleJson14") { example.exampleJson14.main() }
	run("exampleJson15") { example.exampleJson15.main() }
	run("exampleJson16") { example.exampleJson16.main() }
	run("exampleJson18") { example.exampleJson18.main() }
	run("exampleJson19") { example.exampleJson19.main() }
	run("exampleJson20") { example.exampleJson20.main() }
	run("exampleJson21") { example.exampleJson21.main() }
	run("exampleJson25") { example.exampleJson25.main() }
	run("exampleJson26") { example.exampleJson26.main() }
	run("exampleJson27") { example.exampleJson27.main() }
	run("exampleJson28") { example.exampleJson28.main() }
	run("exampleJson29") { example.exampleJson29.main() }
	run("exampleJson30") { example.exampleJson30.main() }
	run("exampleJson31") { example.exampleJson31.main() }
	run("exampleJson32") { example.exampleJson32.main() }
	run("examplePoly01") { example.examplePoly01.main() }
	run("examplePoly02") { example.examplePoly02.main() }
	run("examplePoly03") { example.examplePoly03.main() }
	run("examplePoly04") { example.examplePoly04.main() }
	run("examplePoly05") { example.examplePoly05.main() }
	run("examplePoly06") { example.examplePoly06.main() }
	run("examplePoly07") { example.examplePoly07.main() }
	run("examplePoly08") { example.examplePoly08.main() }
	run("examplePoly09") { example.examplePoly09.main() }
	run("examplePoly10") { example.examplePoly10.main() }
	run("examplePoly11") { example.examplePoly11.main() }
	run("examplePoly12") { example.examplePoly12.main() }
	run("examplePoly13") { example.examplePoly13.main() }
	run("examplePoly14") { example.examplePoly14.main() }
	run("examplePoly15") { example.examplePoly15.main() }
	run("examplePoly16") { example.examplePoly16.main() }
	run("examplePoly17") { example.examplePoly17.main() }
	run("examplePoly18") { example.examplePoly18.main() }
	run("examplePoly19") { example.examplePoly19.main() }
	run("examplePoly20") { example.examplePoly20.main() }
	run("examplePoly21") { example.examplePoly21.main() }
	run("exampleReadme01") { example.exampleReadme01.main() }
	run("exampleSerializer01") { example.exampleSerializer01.main() }
	run("exampleSerializer02") { example.exampleSerializer02.main() }
	run("exampleSerializer03") { example.exampleSerializer03.main() }
	run("exampleSerializer04") { example.exampleSerializer04.main() }
	run("exampleSerializer05") { example.exampleSerializer05.main() }
	run("exampleSerializer06") { example.exampleSerializer06.main() }
	run("exampleSerializer07") { example.exampleSerializer07.main() }
	run("exampleSerializer08") { example.exampleSerializer08.main() }
	run("exampleSerializer09") { example.exampleSerializer09.main() }
	run("exampleSerializer10") { example.exampleSerializer10.main() }
	run("exampleSerializer11") { example.exampleSerializer11.main() }
	run("exampleSerializer12") { example.exampleSerializer12.main() }
	run("exampleSerializer13") { example.exampleSerializer13.main() }
	run("exampleSerializer19") { example.exampleSerializer19.main() }
	run("exampleSerializer20") { example.exampleSerializer20.main() }
	run("exampleSerializer23") { example.exampleSerializer23.main() }
	run("exampleSerializer24") { example.exampleSerializer24.main() }
}
