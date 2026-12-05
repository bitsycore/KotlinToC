@file:OptIn(UnsafeDuringIrConstructionAPI::class)

package com.bitsycore.ktc2.frontend

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.ir.builders.irBlockBody
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irFalse
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irIfThen
import org.jetbrains.kotlin.ir.builders.irImplicitCast
import org.jetbrains.kotlin.ir.builders.irNotIs
import org.jetbrains.kotlin.ir.builders.irReturn
import org.jetbrains.kotlin.ir.builders.irString
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrModuleFragment
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.impl.IrVarargImpl
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.ir.types.typeWith
import org.jetbrains.kotlin.ir.util.kotlinFqName
import org.jetbrains.kotlin.ir.util.primaryConstructor
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.ir.visitors.acceptChildrenVoid
import org.jetbrains.kotlin.ir.IrElement

/*
The members an instance of an annotation class has, as Kotlin/Native's lowering of annotation instantiation gives them
(and the JVM's proxies): `toString()` as `@pkg.Name(a=1, b=[2, 3])`, `equals` member by member (arrays by their
contents), and `hashCode` by the JVM's rule. The class's own fake overrides of `Any`'s members are given bodies here, in
IR, before the importer reads the module; they call `annotationToString`, `annotationEquals` and `annotationHashCode` of
the platform layer (`Ktc2Internal.kt`), which take each member's name and value in turn.
*/

/** Gives every annotation class of [inModule] its `toString`, `equals` and `hashCode`, when the platform layer has the helpers. */
internal fun writeAnnotationMembers(inModule: IrModuleFragment, inContext: IrPluginContext) {
	val vInternal = inModule.files.asSequence().filter { it.packageFqName.asString() == "ktc2.internal" }.flatMap { it.declarations }
		.filterIsInstance<IrSimpleFunction>().associateBy { it.name.asString() }
	val vToString = vInternal["annotationToString"] ?: return
	val vEquals = vInternal["annotationEquals"] ?: return
	val vHashCode = vInternal["annotationHashCode"] ?: return
	val vClasses = ArrayList<IrClass>()
	for (vFile in inModule.files) {
		vFile.acceptChildrenVoid(object : IrVisitorVoid() {
			override fun visitElement(element: IrElement) = element.acceptChildrenVoid(this)

			override fun visitClass(declaration: IrClass) {
				if (declaration.kind == ClassKind.ANNOTATION_CLASS) vClasses += declaration
				super.visitClass(declaration)
			}
		})
	}
	for (vClass in vClasses) {
		val vConstructor = vClass.primaryConstructor ?: continue
		val vProperties = vClass.declarations.filterIsInstance<IrProperty>().associateBy { it.name }
		val vMembers = vConstructor.parameters.filter { it.kind == IrParameterKind.Regular }.mapNotNull { vProperties[it.name]?.getter }
		for (vFunction in vClass.declarations.filterIsInstance<IrSimpleFunction>().filter { it.isFakeOverride }) {
			val vName = vFunction.name.asString()
			val vHelper = when {
				vName == "toString" && vFunction.parameters.size == 1 -> vToString
				vName == "hashCode" && vFunction.parameters.size == 1 -> vHashCode
				vName == "equals" && vFunction.parameters.size == 2 -> vEquals
				else -> continue
			}
			val vSelf = vFunction.dispatchReceiverParameter ?: continue
			vFunction.isFakeOverride = false
			vFunction.origin = IrDeclarationOrigin.DEFINED
			val vBuilder = DeclarationIrBuilder(inContext, vFunction.symbol)
			vFunction.body = vBuilder.irBlockBody {
				fun read(inGetter: IrSimpleFunction, inReceiver: IrExpression): IrExpression = irCall(inGetter).also { it.arguments[0] = inReceiver }
				fun call(inValues: List<IrExpression>, inFirst: IrExpression?): IrExpression = irCall(vHelper).also { vCall ->
					val vAny = context.irBuiltIns.anyNType
					var vIndex = 0
					if (inFirst != null) vCall.arguments[vIndex++] = inFirst
					vCall.arguments[vIndex] = IrVarargImpl(startOffset, endOffset, context.irBuiltIns.arrayClass.typeWith(vAny), vAny, inValues)
				}
				when (vName) {
					"toString" -> +irReturn(call(vMembers.flatMap { listOf(irString(memberName(it)), read(it, irGet(vSelf))) }, irString(vClass.kotlinFqName.asString())))
					"hashCode" -> +irReturn(call(vMembers.flatMap { listOf(irString(memberName(it)), read(it, irGet(vSelf))) }, null))
					else -> {
						val vOther = vFunction.parameters.first { it.kind == IrParameterKind.Regular }
						+irIfThen(context.irBuiltIns.unitType, irNotIs(irGet(vOther), vClass.defaultType), irReturn(irFalse()))
						+irReturn(call(vMembers.flatMap { listOf(read(it, irGet(vSelf)), read(it, irImplicitCast(irGet(vOther), vClass.defaultType))) }, null))
					}
				}
			}
		}
	}
}

/** The name of the member whose getter is [inGetter]: `value` of `<get-value>`. */
private fun memberName(inGetter: IrSimpleFunction): String = inGetter.correspondingPropertySymbol?.owner?.name?.asString() ?: inGetter.name.asString()
