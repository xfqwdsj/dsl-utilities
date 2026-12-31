package top.ltfan.dslutilities.ksp

import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.ContextParameter
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.TypeName

internal data class MapperInfo(
    val target: Instantiation,
    val storageTypeName: TypeName,
    val storedType: KSType,
)

internal class RequiredProperty(
    val name: String,
    val typeName: TypeName,
    val type: KSType,
    val validator: Instantiation?,
    val message: String,
    val parameterName: String = name,
    val defaultValue: CodeBlock? = null,
    val defaultProvider: Instantiation? = null,
    val parameterOrder: Int = 0,
    val annotations: List<AnnotationSpec> = emptyList(),
)

internal class Parameter(
    val name: String,
    val typeName: TypeName,
    val defaultValue: CodeBlock? = null,
    val hasDefault: Boolean = defaultValue != null,
    val type: KSType? = null,
)

/** A callable value parameter after inheritance substitution and type rendering. */
internal class CallableParameter(
    val name: String,
    val typeName: TypeName,
    val type: KSType,
    val hasDefault: Boolean = false,
    val isVararg: Boolean = false,
    val isNoInline: Boolean = false,
    val isCrossInline: Boolean = false,
    val annotations: List<AnnotationSpec> = emptyList(),
    val defaultValue: CodeBlock? = null,
    val defaultProvider: Instantiation? = null,
)

/** A callable declaration shared by generated overrides and top-level forwarding helpers. */
internal class CallableModel(
    val name: String,
    val parameters: List<CallableParameter>,
    val receiverTypeName: TypeName? = null,
    val contextParameters: List<ContextParameter> = emptyList(),
    val returnTypeName: TypeName? = null,
    val returnType: KSType? = null,
    val isInfix: Boolean = false,
    val isOperator: Boolean = false,
    val isSuspend: Boolean = false,
    val annotations: List<AnnotationSpec> = emptyList(),
)

internal class ValueProperty(
    val name: String,
    val typeName: TypeName,
    val type: KSType,
    val storageTypeName: TypeName,
    val initialValue: CodeBlock?,
    val initialProvider: Instantiation?,
    val mapper: Instantiation?,
    val hook: Instantiation?,
    val validator: Instantiation?,
    val message: String,
    val required: Boolean,
    val setterName: String? = null,
    val setterParameterName: String? = null,
    val contextParameters: List<ContextParameter> = emptyList(),
    val parameterName: String? = null,
    val parameterOrder: Int = 0,
    val sourceAnnotations: List<AnnotationSpec> = emptyList(),
    var propertyChild: PropertyChildSpec? = null,
) {
    var fieldName: String = "${name}Field"
    lateinit var isSetFieldName: String
}

internal class ListProperty(
    val name: String,
    val typeName: TypeName,
    val type: KSType,
    val elementTypeName: TypeName,
    val elementType: KSType,
    val validator: Instantiation?,
    val hook: Instantiation?,
    val message: String,
    val children: List<ChildSpec>,
    val scopeName: String,
    val contextParameters: List<ContextParameter> = emptyList(),
    val additions: List<ListAddition> = emptyList(),
    val additionName: String = "",
    val declaredProperty: Boolean = true,
    val constructorAdditions: List<ConstructorAddition> = emptyList(),
) {
    var fieldName: String = "${name}Field"
    var scopeTypeName: ClassName? = null
    val entries: MutableList<ListEntry> = mutableListOf()
}

internal class ConstructorAddition(
    val parameters: List<CallableParameter>,
)

internal enum class ListAddition {
    Element,
    Collection,
    Vararg,
    Constructor,
}

internal enum class MapDuplicateStrategy {
    Replace,
    KeepExisting,
    Reject,
    Merge,
}

internal enum class MergeStrategy {
    Fallback,
    Replace,
    Recursive,
    Custom,
}

/** One generated or declared entry that adds an element to a list. */
internal class ListEntry(
    val callable: CallableModel,
    val generator: ListEntryGenerator,
)

internal sealed interface ListEntryGenerator {
    data class Append(val parameterIndex: Int = 0) : ListEntryGenerator

    data class Create(
        val factory: ElementFactory,
        val arguments: List<FactoryArgument>,
    ) : ListEntryGenerator

    data class Child(
        val child: ChildSpec,
        val blockParameterIndex: Int?,
        val arguments: List<FactoryArgument>,
        val converter: Instantiation?,
    ) : ListEntryGenerator
}

internal class ElementFactory(
    val target: ClassName,
    val callableName: String? = null,
    val typeArguments: List<TypeName> = emptyList(),
)

internal class FactoryArgument(
    val parameterName: String,
    val sourceIndex: Int? = null,
    val fromReceiver: Boolean = false,
)

/** A generated block function that builds a child and assigns it to a value or list property. */
internal class PropertyChildSpec(
    val child: ChildSpec,
    val converter: Instantiation?,
    val functionName: String,
    val contextParameters: List<ContextParameter>,
    val annotations: List<AnnotationSpec>,
    val blockParameterName: String = BLOCK_PARAMETER,
)

/** Map storage generated from a `@DslMap` property or function. */
internal class MapProperty(
    val name: String,
    val typeName: TypeName,
    val type: KSType,
    val keyTypeName: TypeName,
    val keyType: KSType,
    val valueTypeName: TypeName,
    val valueType: KSType,
    val keyValidator: Instantiation?,
    val validator: Instantiation?,
    val message: String,
    val scopeName: String,
    val entryName: String,
    val duplicateKey: MapDuplicateStrategy,
    val merger: Instantiation?,
    var fieldName: String = "${name}Field",
    var scopeTypeName: ClassName? = null,
    val entries: MutableList<MapEntry> = mutableListOf(),
    val declaredProperty: Boolean = true,
    val children: List<ChildSpec> = emptyList(),
    val child: ChildSpec? = null,
    val converter: Instantiation? = null,
    val keyProperty: String = "key",
    val storageValueTypeName: TypeName = valueTypeName,
    val childBuildMode: Boolean = false,
)

internal class MapEntry(
    val callable: CallableModel,
    val keyArgument: FactoryArgument,
    val generator: MapEntryGenerator,
)

internal sealed interface MapEntryGenerator {
    data class Direct(
        val valueArgument: FactoryArgument,
    ) : MapEntryGenerator

    data class Child(
        val child: ChildSpec,
        val blockParameterIndex: Int?,
        val arguments: List<FactoryArgument>,
        val converter: Instantiation?,
    ) : MapEntryGenerator
}

/** Set storage generated from a `@DslSet` property or function. */
internal class SetProperty(
    val name: String,
    val typeName: TypeName,
    val type: KSType,
    val elementTypeName: TypeName,
    val elementType: KSType,
    val validator: Instantiation?,
    val message: String,
    val scopeName: String,
    var fieldName: String = "${name}Field",
    var scopeTypeName: ClassName? = null,
    val entries: MutableList<SetEntry> = mutableListOf(),
    val declaredProperty: Boolean = true,
)

internal class SetEntry(
    val callable: CallableModel,
    val valueArgument: FactoryArgument,
)

internal class ResolvedListFunction(
    val resultName: String,
    val property: ListProperty,
)

internal class ResolvedMapFunction(
    val resultName: String,
    val property: MapProperty,
)

internal class ResolvedSetFunction(
    val resultName: String,
    val property: SetProperty,
)

/**
 * The Kotlin signature of a generated top-level function: its extension receiver, the required
 * value parameters, and the trailing child block.
 */
internal class GeneratedSignature(
    val receiver: KSType?,
    val parameters: List<KSType>,
    val blockReceiver: KSType? = null,
    val generatedBlockReceiver: ClassName? = null,
)

/**
 * A DslBuilder interface used as a child: its generated builder and result classes are referenced
 * as [ClassName] values so that the parent generated code can construct and build it.
 */
internal class ChildSpec(
    val functionName: String,
    val specTypeName: ClassName,
    val builderType: ClassName,
    val resultType: ClassName,
    val resultSupertype: KSType?,
    val specType: KSType,
    val builderVisibility: KModifier,
    val resultVisibility: KModifier,
    val required: List<RequiredProperty>,
    val requiresConfiguration: Boolean,
    val builderTypeName: TypeName = builderType,
    val resultTypeName: TypeName = resultType,
    val elementName: String = functionName,
    val copyFunctionName: String? = null,
    val callableParameters: List<CallableParameter> = emptyList(),
    val blockReceiverTypeName: TypeName = specTypeName,
    var converter: Instantiation? = null,
)

internal class ResultSupertype(
    val type: KSType,
    val declaration: KSClassDeclaration,
    val typeName: TypeName,
    val visibility: KModifier,
)

internal class ChildScope(
    val name: String,
    val parameters: List<Parameter>,
    val blockName: String,
    val blockTypeName: TypeName,
    val child: ChildSpec,
    val contextParameters: List<ContextParameter> = emptyList(),
    val annotations: List<AnnotationSpec> = emptyList(),
    val callable: CallableModel? = null,
) {
    var fieldName: String = "${name}Field"
}

internal class PropertyAliasSpec(
    val name: String,
    val targetName: String,
    val typeName: TypeName,
    val mutable: Boolean,
    val annotations: List<AnnotationSpec> = emptyList(),
    val getterAnnotations: List<AnnotationSpec> = emptyList(),
)

internal class FunctionAliasSpec(
    val name: String,
    val callable: CallableModel,
)
