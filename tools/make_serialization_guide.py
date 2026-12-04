"""Makes tests/integration/projects/kotlinx-serialization-guide from the examples of kotlinx.serialization's guide
(guide/example at v1.13.0, fetched first into build/guide: `gh api` lists them, `curl` each), each example as it is, and a Main.kt that runs each one's main in
turn, as the guide's own tests (guide/test, JUnit and Knit) do. Usage: python tools/make_serialization_guide.py"""
import pathlib, re, shutil

vSource = pathlib.Path("build/guide")
vTarget = pathlib.Path("tests/integration/projects/kotlinx-serialization-guide")
if vTarget.exists():
	shutil.rmtree(vTarget)
vTarget.mkdir(parents=True)

vTaken, vLeft = [], []
for vFile in sorted(vSource.glob("example-*.kt")):
	vText = vFile.read_text(encoding="utf-8")
	vWhy = None
	if re.search(r"(?m)^import kotlinx\.serialization\.hocon", vText):
		vWhy = "HOCON, a format of the JVM only"
	elif re.search(r"(?m)^import java\.", vText) or re.search(r"\bjavaClass\b", vText):
		vWhy = "the JDK"
	if vWhy:
		vLeft.append((vFile.name, vWhy))
		continue
	vPackage = re.search(r"(?m)^package (\S+)", vText).group(1)
	shutil.copyfile(vFile, vTarget / vFile.name)
	vTaken.append(vPackage)

def natural(inName):
	return [int(p) if p.isdigit() else p for p in re.split(r"(\d+)", inName)]

vTaken.sort(key=natural)
vMain = ["// Runs each example of kotlinx.serialization's guide (guide/example, v1.13.0) in turn, as the guide's own tests do",
	"// (guide/test, which capture what each prints). An example that throws prints the exception's class and the first line",
	"// of its message, as the guide shows it: the lines after it are each platform's hints (Kotlin/Native's library adds two",
	"// to \"Serializer for class ... is not found\"). The examples left out, and why, are in module.ktc2.toml.",
	"",
	"fun run(name: String, example: () -> Unit) {",
	"\tprintln(\"== $name\")",
	"\ttry {",
	"\t\texample()",
	"\t} catch (e: Exception) {",
	"\t\tprintln(\"Exception: ${e::class.simpleName}: ${e.message?.lineSequence()?.first()}\")",
	"\t}",
	"}",
	"",
	"fun main() {"]
for vPackage in vTaken:
	vMain.append(f"\trun(\"{vPackage.split('.')[-1]}\") {{ {vPackage}.main() }}")
vMain.append("}")
(vTarget / "Main.kt").write_text("\n".join(vMain) + "\n", encoding="utf-8")

vToml = ["# The examples of kotlinx.serialization's guide (guide/example of its repository at v1.13.0, Apache 2.0), taken as they",
	"# are, run in turn by Main.kt and compared with the same program on the JVM, there on the library's JVM jars: what the",
	"# guide's own tests (guide/test) check. Left out:"]
for vName, vWhy in vLeft:
	vToml.append(f"#   {vName}: {vWhy}")
vToml += ['name         = "kotlinx-serialization-guide"',
	'executable   = "kotlinx-serialization-guide"',
	'dependencies = ["kotlinx-serialization", "kotlinx-serialization-cbor", "kotlinx-serialization-protobuf", "kotlinx-serialization-properties"]']
(vTarget / "module.ktc2.toml").write_text("\n".join(vToml) + "\n", encoding="utf-8")
print("taken", len(vTaken), "left", len(vLeft))
