package com.bitsycore.ktc2.kir

/*
KIR - the ktc2 intermediate representation.

Typed and statement-oriented. Expressions (KExpr) are pure with respect to evaluation order:
anything with a side effect (a call, an allocation, an assignment, control flow) is a
statement, and its result, if any, is named by a local. This is the form ownership analysis
needs, and it makes C emission a direct print. KIR does not depend on the Kotlin compiler.

The importer produces KIR without any reference counting. `ArcInsert` then adds KRetain /
KRelease and the scope-exit releases.
*/

// ==================
// MARK: Types
// ==================

/** Primitive kinds and their C spelling. */
enum class KPrim(val cName: String) {
	BOOLEAN("bool"),
	BYTE("int8_t"),
	SHORT("int16_t"),
	INT("int32_t"),
	LONG("int64_t"),
	CHAR("uint16_t"),
	FLOAT("float"),
	DOUBLE("double"),
	UBYTE("uint8_t"),
	USHORT("uint16_t"),
	UINT("uint32_t"),
	ULONG("uint64_t");

	val isFloating: Boolean get() = this == FLOAT || this == DOUBLE
	val isUnsigned: Boolean get() = this == UBYTE || this == USHORT || this == UINT || this == ULONG
}

sealed interface KType

data class KPrimType(val prim: KPrim) : KType

data object KUnitType : KType

data object KNothingType : KType

/** A nullable primitive (`Int?`): a value holding a presence flag and the primitive. No heap. */
data class KOptType(val prim: KPrim) : KType

/**
 * A C address (`void*`): what `kotlinx.cinterop` pointers and the objects they point at are.
 * Not counted, never owned; null is NULL.
 */
data object KPtrType : KType

/** A `@Struct` class: a plain C struct passed by value. */
data class KStructType(val struct: KStruct) : KType

/**
 * A counted reference: a C pointer to an object starting with `ktc2_Obj`. Nullability is not
 * part of the type - a nullable reference is the same pointer, possibly NULL.
 */
sealed interface KRefType : KType

data object KStringType : KRefType

/** A reference statically known to be [cls] or a subclass. */
data class KClassType(val cls: KClass) : KRefType

/** `Any` or an interface: any object. */
data object KObjType : KRefType

/** `Array<T>` or a primitive array, by element type. */
data class KArrayType(val element: KType) : KRefType

/** True for a type whose values are counted: a reference, or a struct that holds some. */
fun KType.isCounted(): Boolean = this is KRefType || (this as? KStructType)?.struct?.holdsReferences == true

// ==================
// MARK: Declarations
// ==================

class KModule(
	val units: List<KUnit>,
	val entry: KFunction?,
	val classes: List<KClass>,
) {
	/** Set when the program can start a thread: the runtime then counts references atomically. */
	var usesThreads: Boolean = false

	/**
	 * Set when the program can take the identity hash of an object (`Any.hashCode`, `Any.toString`): the runtime then
	 * keeps the memory of such an object a while before reuse (`KTC2_IDENTITY_HASH`, `KTC2_HASHED`).
	 */
	var usesIdentityHash: Boolean = false

	/** Set when the program asks a function reference for its name: the runtime then has a table of their names. */
	var usesReferenceNames: Boolean = false

	/**
	 * The platform layer's functions that throw the exceptions of the language's own checks
	 * (index out of bounds, division by zero), by name. Empty when the program has no such
	 * check or is built with `--checks=abort`: those failures then end the program.
	 */
	var throwers: Map<String, KFunction> = emptyMap()

	/**
	 * The erased bridge of each closure called through a dispatcher of another signature (see [KFunction.erasedArity]), by
	 * the number of parameters of `invoke` with the closure: a function of objects only, `ktc2_erased_invoke<N>[type id]` in C.
	 */
	var erasedBridges: Map<Int, Map<KClass, KFunction>> = emptyMap()

	/**
	 * The platform layer's `formatReal`, which writes a `Float` or `Double` as Kotlin/Native does
	 * (its `NumberConverter`): the runtime formats every one through it. Null when the program
	 * has no such number.
	 */
	var realFormatter: KFunction? = null

	/** What runs when `main` has returned, before the program waits for its threads: the end of the workers it started. */
	var programEnding: KFunction? = null
}

/** One generated `.h` / `.c` pair: a class, or the top-level declarations of one file. */
class KUnit(
	val pkg: String,
	val name: String,
) {
	val functions = mutableListOf<KFunction>()
	val globals = mutableListOf<KGlobal>()
	val statics = mutableListOf<KStatic>()
	var struct: KStruct? = null
	var cls: KClass? = null

	/** Assigns the globals whose initializer is not a constant; run once before `main`, in unit order. */
	var initializer: KFunction? = null

	/**
	 * Path of the pair relative to the C output root, without extension. A name longer than [kMaxFileName] (a generic
	 * class instantiated with long class names) is cut and given a hash of the whole, so that the paths stay within
	 * what Windows takes (260 characters) under a deep directory.
	 */
	val path: String get() = if (pkg.isEmpty()) fileName else pkg.replace('.', '/') + "/" + fileName

	private val fileName: String
		get() = if (name.length <= kMaxFileName) name else name.take(kMaxFileName - 9) + "_" + "%08x".format(name.hashCode())

	private companion object {
		const val kMaxFileName = 64
	}
}

class KStruct(
	val cName: String,
	val unit: KUnit,
) {
	val fields = mutableListOf<KField>()

	/**
	 * True when a value of this struct carries references (a String, an object, an array),
	 * directly or in a struct inside it. Such a value owns what it refers to: copying it
	 * retains, dropping it releases.
	 */
	val holdsReferences: Boolean
		get() = fields.any { vField -> vField.type is KRefType || (vField.type as? KStructType)?.struct?.holdsReferences == true }

	/**
	 * The class a value of this struct is wrapped in where an object is required: seen as
	 * `Any` or an interface, or nullable. One field, `value`. Null until the program needs it.
	 */
	var box: KClass? = null

	/**
	 * Set for a `@SimpleEnum` class: the struct is then a C `enum` with these enumerators (name
	 * in C, number), and its one field, `value`, is the number itself.
	 */
	var enumEntries: List<Pair<String, Int>>? = null

	/**
	 * For a `@SimpleEnum` class: the function that gives the object kept for a value. Such a
	 * value is not copied into a new [box]: each entry has one, for the whole run of the program.
	 */
	var boxFunction: KFunction? = null
}

/**
 * [owner] is the class declaring the field, or null for a `@Struct` field. [isImmutable] is set
 * for a field that is never reassigned once its object is constructed (a `val`).
 */
/**
 * One of [KClass.pairCycles]: the object holds, in [field], a [partner]; that one holds, through the steps of [via] if
 * there are any (a cycle longer than two, declared by a module: `cycles`), an object whose [back] holds the first.
 */
class KPairCycle(val field: KField, val partner: KClass, val back: KField, val via: List<KCycleStep> = emptyList())

/** A step of a cycle longer than two: the object reached holds, in [field], one of [classes]. */
class KCycleStep(val field: KField, val classes: List<KClass>)

class KField(val cName: String, val type: KType, val owner: KClass? = null, val isImmutable: Boolean = false) {
	/**
	 * Inline storage: the object (`@Value`, [inlineSize] = 0) or the array of that many elements
	 * (`@Size(N)`) is embedded in the owner instead of being referred to. -1 for an ordinary field.
	 */
	var inlineSize: Int = -1

	/** Set for a `@Volatile` property of a number or Boolean: read and written as Kotlin's `@Volatile` is, in program order for every thread. */
	var isVolatile: Boolean = false

	val isInline: Boolean get() = inlineSize >= 0

	/**
	 * Set for a `@Weak` property, to the type the program sees. The field itself ([type] is then
	 * the plain object type) holds the weak cell of the target, not the target.
	 */
	var weakType: KType? = null

	/** Set for an `@Acyclic` property: the cycle lint does not follow it. */
	var isAcyclic: Boolean = false

	/**
	 * Set for a field that holds a local of a coroutine's state machine ([KCoroutine]): what it
	 * holds is counted by the state machine, not by the object, so the object's `destroy` does
	 * not give it up (the coroutine's cleanup does, for the place it waits at).
	 */
	var isFrame: Boolean = false
}

/**
 * A reference class. Its C struct starts with the superclass struct (or `ktc2_Obj`), so a
 * pointer to it is also a pointer to every ancestor.
 */
class KClass(
	val cName: String,
	val unit: KUnit,
	val superClass: KClass?,
	/** Kotlin simple name, used by the default `toString` and the leak report. */
	val name: String,
) {
	val fields = mutableListOf<KField>()
	val interfaces = LinkedHashSet<KInterface>()

	/** Set when the program constructs this class; only such classes get a type id. */
	var isInstantiated = false

	/** The name the default `toString()` of a local class shows, as Kotlin/Native names it (`pkg.Outer$function$Local`); null for any other. */
	var shownName: String? = null

	/** For the closure of a function reference (`::f`, `x::f`): the name of the function, what its `name` gives. */
	var referenceName: String? = null

	/**
	 * Set on the instantiation of a generic class with `Any?` for every argument when the program
	 * reaches objects through it whose instantiation the type does not settle (`other as Box<*>`):
	 * a value of this type may be of any instantiation, and `Devirtualize` does not take the type for its class.
	 */
	var isErasedView = false

	/** Set when a `@Value` field holds this class inline: it then gets copy and assign helpers. */
	var isUsedInline = false

	/**
	 * The cycles of two objects this class's instances can form through their own fields (`CycleLint`): an object
	 * of [KPairCycle.partner] in [KPairCycle.field] whose [KPairCycle.back] holds this one. The runtime frees such a pair
	 * when the two are all that refer to each other (`<class>__pair`, called when a count comes down to 1).
	 */
	val pairCycles = ArrayList<KPairCycle>()

	/**
	 * Of a class a module says forms rings (`rings`): a group of such objects that only they hold is freed (the runtime's
	 * `ktc2_ring_collect`, called when a release leaves one with few references).
	 */
	var isRingMember = false

	/**
	 * Of the class a ring is headed by (the first a `rings` entry names): its objects are checked when they go; the other
	 * objects of a ring only once a check found them held from outside after their head went (`KTC2_PAIRED` set then).
	 */
	var isRingHead = false

	/**
	 * Of a class of a cycle a module declares (`cycles`): when the check of its cycle finds its objects held by more than the
	 * cycle (a knot: two declared cycles through one object, or a declared cycle and a ring), the bounded check of rings
	 * runs from it over every object of such classes it reaches (`ktc2_ring_collect`), which frees them when only they
	 * hold one another, whatever the shape.
	 */
	var isKnotMember = false

	/** True when the runtime follows what its objects hold to free a group of them (`__ring_refs`): of a ring, or of a knot. */
	val isGroupMember: Boolean get() = isRingMember || isKnotMember

	/** True when its objects carry `KTC2_PAIRED` from the start: a release that leaves them few references asks whether a cycle can go. */
	val isPaired: Boolean get() = pairCycles.isNotEmpty() || isRingHead

	/** True when its type has a `__pair` function: its pair cycles, or the check of its ring. */
	val hasPairFunction: Boolean get() = pairCycles.isNotEmpty() || isGroupMember

	/**
	 * What the instantiations of one generic class have in common: the same value for all of
	 * them, null for a class that stands alone. Code written for one instantiation is sometimes
	 * handed an object of another (a local class inside a generic class is shared by all of them,
	 * and reaches the outer object through the type of the first): a pass may only conclude from
	 * the static type of a reference what holds for the whole family.
	 */
	var family: Any? = null

	/**
	 * What the runtime calls when the last reference to an instance goes, before the fields are
	 * given up: the `deinit` of a cleaner that is kept as an object, or a function the importer
	 * wrote that calls it and then the cleaners of the class ([cleaners]). Null for a class that
	 * has neither.
	 */
	var deinit: KFunction? = null

	/**
	 * The properties declared as `private val x = createCleaner(resource) { … }` that were
	 * folded into the class: each field holds the resource (the property the program keeps it
	 * in, or else a field in the place of the cleaner), and the function is the cleanup action,
	 * to be called with it when the object ends. No `Cleaner` object exists.
	 */
	val cleaners = mutableListOf<Pair<KField, KFunction>>()

	fun isSubclassOf(inOther: KClass): Boolean = this === inOther || superClass?.isSubclassOf(inOther) == true

	/** True when this class is [inOther], another instantiation of the same generic class, or a subclass of one. */
	fun isOfFamilyOf(inOther: KClass): Boolean =
		this === inOther || (family != null && family === inOther.family) || superClass?.isOfFamilyOf(inOther) == true

	fun implements(inInterface: KInterface): Boolean =
		interfaces.any { it === inInterface || inInterface in it.supers } || superClass?.implements(inInterface) == true
}

/** A static, immortal instance of [cls]: an `object`, or an enum entry. Defined in [unit]. */
class KStatic(val cName: String, val cls: KClass, val unit: KUnit) {
	/** Set for an `object` marked `@ThreadLocal`: each thread has its own instance. */
	var isThreadLocal = false
}

/** An interface, identified for `is` checks. [supers] are the interfaces it extends, transitively. */
class KInterface(
	val name: String,
	/** The Kotlin name with its package, as `KClass.isInstance` asks for it. */
	val qualifiedName: String = name,
) {
	val supers = LinkedHashSet<KInterface>()
}

class KFunction(
	cName: String,
	val unit: KUnit,
	val params: List<KLocal>,
	val returnType: KType,
) {
	/** Its name in C; the emitter changes it when a class has the same one (`fun DayOfWeek(n: Int)` beside `enum class DayOfWeek`). */
	var cName: String = cName

	val body = mutableListOf<KStmt>()

	/** Implemented in the C runtime; only called, never emitted. A reference result is owned by the caller. */
	var isExternal = false

	/**
	 * When non-null this function is a virtual dispatcher: it switches on the type of its first
	 * parameter and calls the implementation for that class. [dispatchDefault] handles the rest.
	 */
	var dispatch: MutableList<Pair<KClass, KFunction>>? = null
	var dispatchDefault: KFunction? = null

	/**
	 * Set on a dispatcher whose implementations cannot take every argument it can be given (an
	 * `Int` where it takes `Any?`, reached through an unchecked cast): what throws the
	 * `ClassCastException`, as the JVM's bridge and Kotlin/Native do. Null for the members of the
	 * collections that answer such an argument instead (`contains` false, `indexOf` -1, `get` null).
	 */
	var wrongClassThrower: KFunction? = null

	/** True when this dispatcher throws for an argument of the wrong class: see [wrongClassThrower] and [testsArgument]. */
	val refusesArguments: Boolean
		get() = wrongClassThrower != null && dispatch.orEmpty().any { (_, vImplementation) ->
			params.drop(1).zip(vImplementation.params.drop(1)).any { (vGiven, vTaken) -> testsArgument(vGiven.type, vTaken) }
		}

	/**
	 * Set by `ArcInsert` on the `__m` form of a dispatcher (see `BorrowedReturns`): the result of
	 * [dispatchDefault] is owned, and is also stored through the last parameter, the address of
	 * the variable of the caller that is to release it.
	 */
	var keepsDefault = false

	/**
	 * Set by `EscapeAnalysis` on the form of a dispatcher that builds its result in room given
	 * by the caller, which is its last parameter: for each implementation in [dispatch] that is
	 * itself such a form (the room is then its first parameter), the class it builds there. The
	 * other implementations are called as they are and return an object of the heap.
	 */
	var slotClasses: Map<KFunction, KClass>? = null

	/**
	 * Set on a dispatcher of `invoke` of a function type (`Function2`), and on its in-place form: the number of its own
	 * parameters, the closure first. A closure whose `invoke` has another signature (a lambda instantiated with objects,
	 * reached through `(Any, Int) -> Int?`) is still one of its [dispatch] targets for the passes, but the emitter calls it
	 * through its erased bridge ([KModule.erasedBridges]), found in a table by class, instead of writing a case with its
	 * adapters: a dispatcher of a large program had thousands of such cases, each signature of each function type.
	 */
	var erasedArity: Int? = null

	/**
	 * Set on the `invokeSuspend` of a coroutine class: the function is a state machine. Its
	 * locals are fields of the coroutine object, and each suspension point (a [KIf] whose
	 * condition is [isSuspendPoint]) leaves it and is where it comes back. No pass may make
	 * another form of it (`__o`, `__b`, `__m`, `__into`, `__cN`): the form would not be the
	 * state machine the coroutine resumes.
	 */
	var coroutine: KCoroutine? = null
}

/**
 * True when a dispatcher has to look at an argument of type [inGiven] before passing it to an
 * implementation that takes [inTaken]: a number from an object, a String or an object of one
 * class from any object.
 */
fun testsArgument(inGiven: KType, inTaken: KLocal): Boolean {
	val vTaken = inTaken.type
	return when {
		inGiven is KRefType && (vTaken is KPrimType || vTaken is KOptType) -> true
		inGiven is KOptType && vTaken is KPrimType -> true
		inGiven == KObjType && vTaken == KStringType -> true
		inGiven == KObjType && ((vTaken as? KClassType)?.cls ?: inTaken.boundClass) != null -> true
		inGiven == KObjType && inTaken.boundInterface != null -> true
		else -> false
	}
}

/**
 * What makes a function the state machine of a coroutine: the class of the coroutine object
 * (its first parameter) and the field that says where it waits. The C emitter writes the jump
 * to that place at the start, and the end of each suspension; [cleanups] is filled by it.
 */
class KCoroutine(val cls: KClass, val label: KField) {
	/** For each suspension point, what the coroutine owns while it waits there: given up if it is dropped then. */
	val cleanups = LinkedHashMap<Int, List<KStmt>>()

	/**
	 * The fields of parameters that may hold the coroutine's driver without counting it, with the
	 * bit of [drivers] that says they do: `destroy` then leaves them alone.
	 */
	val driverFields = LinkedHashMap<KField, Int>()

	/** The field of those bits. */
	var drivers: KField? = null
}

/**
 * The condition of the [KIf] that is a suspension point: true when the coroutine waits there.
 * Its then-block returns `COROUTINE_SUSPENDED`; what comes after the [KIf] runs when the
 * coroutine is resumed. To the passes it is a condition no one knows (and a point where any
 * code may run: [Effects]).
 */
fun suspendPoint(inLabel: Int): KIntrinsic = KIntrinsic(kSuspendPoint, listOf(KConst(inLabel, KPrimType(KPrim.INT))), KPrimType(KPrim.BOOLEAN))

/** The name of the intrinsic [suspendPoint] makes. */
const val kSuspendPoint = "ktc2_suspend_point"

/** True for the condition of a suspension point. */
fun KExpr.isSuspendPoint(): Boolean = this is KIntrinsic && name == kSuspendPoint

/** The label of a suspension point's condition. */
fun KExpr.suspendLabel(): Int = ((this as KIntrinsic).arguments[0] as KConst).value as Int

class KLocal(val cName: String, val type: KType) {
	/**
	 * Set for a local the importer made to hold a value between two statements (the object
	 * built for an argument, for example): no variable of the program. What it holds is given
	 * up after its last use, where a variable keeps its object to the end of its block.
	 */
	var isTemporary: Boolean = false

	/**
	 * For a parameter whose type is a type parameter bounded by a class (`E : Enum<E>`): that class. The
	 * parameter is an object here, but the body takes it for one of that class, as the JVM does after erasing
	 * the type to its bound: a dispatcher hands it only an object of that class (`CEmitter.dispatcher`).
	 */
	var boundClass: KClass? = null

	/**
	 * The same for an interface: a parameter declared as one (`contains(element: Map.Entry<K, V>)` of a
	 * set of entries, reached as `contains(Any?)`), or as a type parameter bounded by one. The JVM's
	 * bridge tests that too.
	 */
	var boundInterface: KInterface? = null

	/**
	 * Set with [boundClass] or [boundInterface] when the declared type does not admit null: the members of the
	 * collections that answer an argument of the wrong class (`contains`, `remove`...) answer null too, as the
	 * JVM's special bridge does with `instanceof`.
	 */
	var boundIsNonNull: Boolean = false
}

/** A top-level property with storage. [constInit] is set when the initializer is a literal. */
class KGlobal(cName: String, val type: KType, val unit: KUnit) {
	/** Its name in C; the emitter changes it when a function has the same one (a property and a function of one name in a package). */
	var cName: String = cName
	var constInit: KConst? = null

	/** Set for a property marked `@ThreadLocal` (and the flags of its initialization): each thread has its own. */
	var isThreadLocal = false

	/** Set for a `@Volatile` property of a number or Boolean: read and written as Kotlin's `@Volatile` is, in program order for every thread. */
	var isVolatile = false
}

// ==================
// MARK: Expressions
// ==================

enum class KBinaryOp { ADD, SUB, MUL, DIV, REM, AND, OR, XOR, SHL, SHR, USHR, LT, LE, GT, GE, EQ, NE, CMP }

enum class KUnaryOp { NEG, NOT, INV }

sealed interface KExpr {
	val type: KType
}

/**
 * [value] is a Kotlin `Boolean`, `Char` or `Number`. For unsigned types it holds the same bits
 * in the signed type of that width.
 */
class KConst(val value: Any, override val type: KPrimType) : KExpr

data object KUnitValue : KExpr {
	override val type: KType get() = KUnitType
}

class KNull(override val type: KType) : KExpr

/** A string literal: a static, immortal string object. */
class KStringLit(val text: String) : KExpr {
	override val type: KType get() = KStringType
}

class KRead(val local: KLocal) : KExpr {
	override val type: KType get() = local.type
}

class KGlobalRead(val global: KGlobal) : KExpr {
	override val type: KType get() = global.type
}

/** A static instance (an `object` or an enum entry). */
class KStaticRead(val static: KStatic) : KExpr {
	override val type: KType get() = KClassType(static.cls)
}

/** Both operands have type [operandType]; comparisons yield Boolean, `CMP` yields Int. */
class KBinary(val op: KBinaryOp, val left: KExpr, val right: KExpr, val operandType: KPrim, override val type: KType) : KExpr

/** Pointer identity of two references (`===`, or `==` against null). */
class KRefEquals(val left: KExpr, val right: KExpr, val negated: Boolean = false) : KExpr {
	override val type: KType get() = KPrimType(KPrim.BOOLEAN)
}

class KUnary(val op: KUnaryOp, val operand: KExpr, override val type: KPrimType) : KExpr

class KConvert(val operand: KExpr, val from: KPrim, val to: KPrim) : KExpr {
	override val type: KType get() = KPrimType(to)
}

/** Wraps a primitive into its nullable form. */
class KOptSome(val operand: KExpr, override val type: KOptType) : KExpr

/** True when a nullable primitive holds a value. */
class KOptHas(val operand: KExpr) : KExpr {
	override val type: KType get() = KPrimType(KPrim.BOOLEAN)
}

/** The primitive inside a nullable primitive known to hold one. */
class KOptValue(val operand: KExpr) : KExpr {
	override val type: KType get() = KPrimType((operand.type as KOptType).prim)
}

/** `condition ? whenTrue : whenFalse` - only built when both arms are pure. */
class KSelect(val condition: KExpr, val whenTrue: KExpr, val whenFalse: KExpr, override val type: KType) : KExpr

/** Reads a field of a struct value or of the object a class reference points to. */
class KFieldRead(val target: KExpr, val field: KField) : KExpr {
	/**
	 * For an inline field the read yields a pointer into the owner, valid while the owner lives.
	 * `EscapeAnalysis` sets this when that reference is kept beyond its block: the value is then
	 * copied to the heap (the "autobox" of an inline value).
	 */
	var needsCopy: Boolean = false

	override val type: KType get() = this.field.type
}

/** A struct value built from one expression per field, in declaration order. */
class KStructNew(val struct: KStruct, val values: List<KExpr>) : KExpr {
	override val type: KType get() = KStructType(struct)
}

/** Reinterprets a reference as another reference type (upcast, or a checked downcast). */
class KRefCast(val operand: KExpr, override val type: KType) : KExpr

/** What an `is` check tests against. */
sealed interface KTypeTarget

/**
 * A class and its subclasses. With [isAnyInstantiation], every instantiation of the generic
 * class [cls] is one of: `x is Box<*>`, which holds for a `Box<Int>` too, a class of its own here.
 */
class KClassTarget(val cls: KClass, val isAnyInstantiation: Boolean = false) : KTypeTarget {
	/** True for an object of class [inClass]. */
	fun holds(inClass: KClass): Boolean = if (isAnyInstantiation) inClass.isOfFamilyOf(cls) else inClass.isSubclassOf(cls)
}

class KInterfaceTarget(val iface: KInterface) : KTypeTarget

data object KStringTarget : KTypeTarget

/** A boxed primitive (`x is Int` on an `Any`). */
class KBoxTarget(val prim: KPrim) : KTypeTarget

/** `operand is target`; false for null. */
class KInstanceOf(val operand: KExpr, val target: KTypeTarget) : KExpr {
	override val type: KType get() = KPrimType(KPrim.BOOLEAN)

	/**
	 * Set by `Devirtualize` when the class of the operand leaves no question: true when every
	 * object it can be passes the test (what is left is `operand != null`), false when none does.
	 */
	var answer: Boolean? = null
}

/** The zero value of [type]: what a function returns when it leaves with an exception. */
class KZero(override val type: KType) : KExpr

/** `array[index]`, bounds-checked unless [isChecked] says the index was tested before the statement. */
class KIndexRead(val array: KExpr, val index: KExpr, override val type: KType) : KExpr {
	var isChecked: Boolean = false
}

/**
 * A call to a runtime helper. Pure ones may appear anywhere; an impure one (allocation, check,
 * I/O) only as the whole right-hand side of a statement, like [KCall], and a reference it
 * returns is owned by the caller.
 */
class KIntrinsic(val name: String, val arguments: List<KExpr>, override val type: KType, val isPure: Boolean = true) : KExpr {
	/**
	 * C interop: when set, the C text to emit instead of a call to [name], with `$0`, `$1`…
	 * standing for the arguments.
	 */
	var template: String? = null

	/** C interop: the headers the text needs, as written after `#include`. */
	var headers: List<String> = emptyList()

	/** C interop: generated functions the text names, whose declarations it needs. */
	var functions: List<KFunction> = emptyList()

	/** C interop: the C function the text names, to be written into the file that uses it. */
	var trampoline: KTrampoline? = null
}

/**
 * A C function that C code calls with structs by value, standing in front of [target], which
 * takes and returns them as `CValue`s: it copies each struct argument into a `CValue` for the
 * call, and the returned `CValue` out into a struct.
 *
 * @property paramSpellings for each parameter, how C names its struct type; null for a parameter passed as it is
 * @property resultSpelling the same for the result
 */
class KTrampoline(val name: String, val target: KFunction, val paramSpellings: List<String?>, val resultSpelling: String?)

/**
 * Allocates a zeroed array of [length] elements. Not pure; the caller owns the result.
 * [onStack] is set by `EscapeAnalysis` for an array that cannot outlive its block: a small one of
 * constant size, or one whose size is known only at run time (it then goes to the heap when it is large).
 */
class KArrayNew(val length: KExpr, override val type: KArrayType) : KExpr {
	var onStack: Boolean = false

	/** The annotation (`@Size`) by which the program requires this array to be on the stack; null when it is the compiler's choice. */
	var forcedBy: String? = null

	/** Source position ("File.kt:12"), for the heap report. */
	var origin: String? = null
}

/**
 * Allocates a zeroed instance of [cls]. Not pure; the caller owns the result.
 * [onStack] is set by `EscapeAnalysis` when the object cannot outlive the block it is created
 * in: it then lives in that block's stack frame instead of the heap.
 */
class KAlloc(val cls: KClass) : KExpr {
	var onStack: Boolean = false

	/** The annotation (`@Value`) by which the program requires this object to be on the stack; null when it is the compiler's choice. */
	var forcedBy: String? = null

	/** Source position ("File.kt:12"), for the heap report. */
	var origin: String? = null
	override val type: KType get() = KClassType(cls)
}

/** Not pure: only appears as the whole right-hand side of a statement. A reference result is owned by the caller. */
class KCall(var function: KFunction, var arguments: List<KExpr>) : KExpr {
	override val type: KType get() = function.returnType
}

/**
 * Room for an instance of [cls] in the stack frame of the enclosing block, zeroed and with
 * its header set: what a caller hands to a function that builds its result in place. Added by
 * `EscapeAnalysis`.
 *
 * With [alternatives], room for an instance of any of those classes, as a plain pointer: what
 * is handed to a dispatcher (`KFunction.slotClasses`), which sets the header for the class the
 * implementation it calls builds.
 *
 * With [rooms], two locals that each hold such a pointer to room for a [cls]: the one of the
 * two that holds no object in use, cleared and with its header set, or null when both do (the
 * function it is handed to then makes a heap object). For a variable that is given a new
 * object while the old one is still read.
 */
class KStackSlot(val cls: KClass, val alternatives: List<KClass> = emptyList(), val rooms: Pair<KLocal, KLocal>? = null) : KExpr {
	override val type: KType get() = if (alternatives.isEmpty()) KClassType(cls) else KPtrType
}

/** Added by `ArcInsert`: increments the count of [operand] (null-safe) and yields it. */
class KRetain(val operand: KExpr) : KExpr {
	override val type: KType get() = operand.type
}

/** True for the expressions that may only be the whole right-hand side of a statement. */
fun KExpr.isImpure(): Boolean = when (this) {
	is KCall, is KAlloc, is KArrayNew -> true
	is KIntrinsic -> !isPure
	is KRefCast -> operand.isImpure()
	is KFieldRead -> needsCopy
	else -> false
}

/** The expressions [this] is made of, in evaluation order. */
fun KExpr.children(): List<KExpr> = when (this) {
	is KBinary -> listOf(left, right)
	is KRefEquals -> listOf(left, right)
	is KUnary -> listOf(operand)
	is KConvert -> listOf(operand)
	is KOptSome -> listOf(operand)
	is KOptHas -> listOf(operand)
	is KOptValue -> listOf(operand)
	is KSelect -> listOf(condition, whenTrue, whenFalse)
	is KFieldRead -> listOf(target)
	is KStructNew -> values
	is KRefCast -> listOf(operand)
	is KInstanceOf -> listOf(operand)
	is KIndexRead -> listOf(array, index)
	is KIntrinsic -> arguments
	is KArrayNew -> listOf(length)
	is KCall -> arguments
	is KRetain -> listOf(operand)
	else -> emptyList()
}

/** True when [inTest] holds for this expression or one inside it. */
fun KExpr.anyNode(inTest: (KExpr) -> Boolean): Boolean = inTest(this) || children().any { it.anyNode(inTest) }

/**
 * True for an operation Kotlin defines to fail with an exception: indexing an array or a
 * string, and an integer division whose divisor is not a constant other than zero.
 */
/**
 * The functions of the C runtime that can leave with an exception parked, like the checks
 * below: a call to one is followed by the test, and the program then needs the functions
 * that throw.
 */
private val kRaisingRuntime = setOf("ktc2_cs_get", "ktc2_cs_subSequence", "ktc2_stringSubstring")

/** True for one of those functions, and for a dispatcher that falls back on one (a `String` seen as a `CharSequence`). */
fun KFunction.raisesInRuntime(): Boolean = (isExternal && cName in kRaisingRuntime) || dispatchDefault?.cName in kRaisingRuntime

fun KExpr.isRuntimeCheck(): Boolean = when (this) {
	is KIndexRead -> !isChecked
	is KBinary -> (op == KBinaryOp.DIV || op == KBinaryOp.REM) && !operandType.isFloating &&
		(right as? KConst)?.value.let { it == null || (it as? Number)?.toLong() == 0L }
	is KIntrinsic -> name == "ktc2_str_get"
	else -> false
}

// ==================
// MARK: Statements
// ==================

sealed interface KStmt

class KLet(val local: KLocal, val init: KExpr?) : KStmt

/** [releasesOld] is set by `ArcInsert` when the previous reference in the slot must be released. */
class KSet(val local: KLocal, val value: KExpr, val releasesOld: Boolean = false) : KStmt

class KGlobalSet(val global: KGlobal, val value: KExpr, val releasesOld: Boolean = false) : KStmt

class KFieldSet(val target: KExpr, val field: KField, val value: KExpr, val releasesOld: Boolean = false) : KStmt

class KIndexSet(val array: KExpr, val index: KExpr, val value: KExpr, val releasesOld: Boolean = false) : KStmt {
	/** Set when the index was tested before the statement: the store is then emitted unchecked. */
	var isChecked: Boolean = false
}

class KEval(val expr: KExpr) : KStmt

class KIf(val condition: KExpr, val thenBlock: List<KStmt>, val elseBlock: List<KStmt>) : KStmt

/**
 * Infinite loop left by [KBreak]. [latch] runs after [body] on every iteration and is where
 * [KContinue] resumes. Body and latch form one scope.
 */
class KLoop(val id: Int, val body: List<KStmt>, val latch: List<KStmt>) : KStmt

class KBreak(val loopId: Int) : KStmt

class KContinue(val loopId: Int) : KStmt

class KReturn(val value: KExpr?) : KStmt

/** `print` / `println` of a sequence of literal and value parts (primitives or strings). */
class KPrint(val parts: List<KPrintPart>, val newline: Boolean) : KStmt

/**
 * Declares [target] and assigns it a new string made of [parts].
 * [onStack] is set by `EscapeAnalysis` when the string cannot outlive its block: it is then
 * built in a buffer of that block when it fits.
 */
class KConcat(val target: KLocal, val parts: List<KPrintPart>) : KStmt {
	var onStack: Boolean = false

	/** Source position ("File.kt:12"), for the heap report. */
	var origin: String? = null
}

/** `throw value`. Replaced by `ExceptionLowering`. */
class KThrow(val value: KExpr) : KStmt

/**
 * The protected part of a `try`: when an exception is thrown inside [body], control continues
 * after the region with the exception parked in the runtime. Replaced by `ExceptionLowering`.
 *
 * With [escapesFrom], it is instead a `finally` run on the way out of the region of that id (a `return` or a `break`
 * inside it): an exception thrown in [body] leaves that region and every one inside it, whose `finally` blocks have
 * run already, for the one around them.
 */
class KTryRegion(val id: Int, val body: List<KStmt>, val escapesFrom: Int = -1) : KStmt

/** Added by `ArcInsert`: decrements the count of [operand] (null-safe), destroying it at zero. */
class KRelease(val operand: KExpr) : KStmt

/** Added by `ReleaseLadders`: goes on at [label] of the same function. */
class KGoto(val label: String) : KStmt

/** Added by `ReleaseLadders`: where a [KGoto] goes on. */
class KLabel(val label: String) : KStmt

/** The expressions a statement evaluates itself (not those of the blocks inside it), in order. */
fun KStmt.ownExpressions(): List<KExpr> = when (this) {
	is KLet -> listOfNotNull(init)
	is KSet -> listOf(value)
	is KGlobalSet -> listOf(value)
	is KFieldSet -> listOf(target, value)
	is KIndexSet -> listOf(array, index, value)
	is KEval -> listOf(expr)
	is KIf -> listOf(condition)
	is KReturn -> listOfNotNull(value)
	is KPrint -> parts.mapNotNull { (it as? KPrintValue)?.value }
	is KConcat -> parts.mapNotNull { (it as? KPrintValue)?.value }
	is KThrow -> listOf(value)
	is KRelease -> listOf(operand)
	is KLoop, is KBreak, is KContinue, is KTryRegion, is KGoto, is KLabel -> emptyList()
}

/** True when [inTest] holds for a statement of [this] block or of a block nested in it. */
fun List<KStmt>.anyStatement(inTest: (KStmt) -> Boolean): Boolean = any { vStatement ->
	inTest(vStatement) || when (vStatement) {
		is KIf -> vStatement.thenBlock.anyStatement(inTest) || vStatement.elseBlock.anyStatement(inTest)
		is KLoop -> vStatement.body.anyStatement(inTest) || vStatement.latch.anyStatement(inTest)
		is KTryRegion -> vStatement.body.anyStatement(inTest)
		else -> false
	}
}

sealed interface KPrintPart

class KPrintText(val text: String) : KPrintPart

class KPrintValue(val value: KExpr) : KPrintPart
