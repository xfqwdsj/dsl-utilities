package top.ltfan.dslutilities.ksp

import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeVariableName
import com.squareup.kotlinpoet.joinToCode
import com.squareup.kotlinpoet.ksp.toClassName

private const val DEFAULT_MERGE_METHOD = "mergeWith"

internal fun KSAnnotation.mergeMethodName(): String =
    string("methodName").takeUnless { it.isNullOrEmpty() } ?: DEFAULT_MERGE_METHOD

private fun KSType?.mergeExtension(): MemberName? {
    val declaration = this?.declaration ?: return null
    val annotation = declaration.annotation(DSL_MERGEABLE_ANNOTATION) ?: return null
    return MemberName(
        declaration.packageName.asString(),
        annotation.mergeMethodName(),
        isExtension = true,
    )
}

private fun FileContext.mergeMethod(extension: MemberName?): CodeBlock =
    extension?.let(::member) ?: CodeBlock.of("%N", DEFAULT_MERGE_METHOD)

internal fun MapProperty.mergeValues(
    value: CodeBlock,
    existing: CodeBlock,
    context: FileContext,
): CodeBlock =
    if (merger != null) CodeBlock.of("%L.merge(%L, %L)", merger.code(context), value, existing)
    else CodeBlock.of("%L.%L(%L)", value, context.mergeMethod(valueType.mergeExtension()), existing)

internal class MergePropertyModel(
    val name: String,
    val typeName: TypeName,
    val strategy: MergeStrategy,
    val merger: Instantiation? = null,
    val recursiveMethod: MemberName? = null,
)

/** Resolves how one result property participates in generated merging. */
internal fun Checker.mergeProperty(
    symbol: KSAnnotated,
    name: String,
    typeName: TypeName,
    type: KSType?,
    annotation: KSAnnotation?,
): MergePropertyModel? {
    val explicitStrategy =
        annotation?.enumNames("strategy")?.firstOrNull()?.let { value ->
            MergeStrategy.entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
                ?: run {
                    report(symbol, "Unknown @DslMerge strategy $value on property $name.")
                    return null
                }
        }
    val recursiveMethod = type?.let { expandAliases(it) }.mergeExtension()
    val defaultStrategy =
        when {
            recursiveMethod != null -> MergeStrategy.Recursive
            typeName.isNullable -> MergeStrategy.Fallback
            else -> MergeStrategy.Replace
        }
    val strategy = explicitStrategy ?: defaultStrategy
    val merger =
        if (strategy == MergeStrategy.Custom) {
            val mergerType = annotation?.type("merger")
            if (mergerType == null || mergerType.isUnit()) {
                report(symbol, "@DslMerge(strategy = Custom) on $name requires a merger object.")
                return null
            }
            merger(symbol, name, mergerType, type ?: return null) ?: return null
        } else {
            null
        }
    return MergePropertyModel(name, typeName, strategy, merger, recursiveMethod)
}

/** Builds a layered configuration merge extension for a result type. */
internal fun emitMergeFunction(
    resultTypeName: TypeName,
    typeVariables: List<TypeVariableName>,
    properties: List<MergePropertyModel>,
    methodName: String,
    reuseEqual: Boolean,
    visibility: KModifier,
    context: FileContext,
): FunSpec {
    val scope = context.scope()
    val fallback = scope.newName("fallback")
    val merged = scope.newName("merged")
    val arguments =
        properties
            .map { property ->
                val expression =
                    when (property.strategy) {
                        MergeStrategy.Fallback ->
                            if (property.typeName.isNullable) {
                                CodeBlock.of(
                                    "this.%N ?: %N.%N",
                                    property.name,
                                    fallback,
                                    property.name,
                                )
                            } else {
                                CodeBlock.of("this.%N", property.name)
                            }

                        MergeStrategy.Replace -> CodeBlock.of("this.%N", property.name)

                        MergeStrategy.Recursive ->
                            if (property.typeName.isNullable) {
                                CodeBlock.of(
                                    "if (this.%N != null && %N.%N != null) this.%N.%L(%N.%N) else this.%N ?: %N.%N",
                                    property.name,
                                    fallback,
                                    property.name,
                                    property.name,
                                    context.mergeMethod(property.recursiveMethod),
                                    fallback,
                                    property.name,
                                    property.name,
                                    fallback,
                                    property.name,
                                )
                            } else {
                                CodeBlock.of(
                                    "this.%N.%L(%N.%N)",
                                    property.name,
                                    context.mergeMethod(property.recursiveMethod),
                                    fallback,
                                    property.name,
                                )
                            }

                        MergeStrategy.Custom ->
                            CodeBlock.of(
                                "%L.merge(this.%N, %N.%N)",
                                requireNotNull(property.merger).code(context),
                                property.name,
                                fallback,
                                property.name,
                            )
                    }
                CodeBlock.of("%N = %L", property.name, expression)
            }
            .joinToCode(", ")
    val builder =
        FunSpec.builder(methodName)
            .addModifiers(visibility)
            .addTypeVariables(typeVariables)
            .receiver(resultTypeName)
            .addParameter(ParameterSpec.builder(fallback, resultTypeName).build())
            .returns(resultTypeName)
    if (reuseEqual) {
        builder.addStatement("val %N = %L(%L)", merged, context.type(resultTypeName), arguments)
        builder.addStatement(
            "return if (%N == this) this else if (%N == %N) %N else %N",
            merged,
            merged,
            fallback,
            fallback,
            merged,
        )
    } else {
        builder.addStatement("return %L(%L)", context.type(resultTypeName), arguments)
    }
    return builder.build()
}

internal fun Checker.merger(
    symbol: KSAnnotated,
    propertyName: String,
    mergerType: KSType,
    propertyType: KSType,
): Instantiation? {
    val resolved = expandAliases(mergerType)
    if (resolved.isError) {
        reportUnresolved(symbol, "The merger of property $propertyName is not resolvable yet.")
        return null
    }
    val declaration = resolved.declaration as? KSClassDeclaration
    if (declaration == null) {
        report(
            symbol,
            "The merger of property $propertyName must be an object or companion object.",
        )
        return null
    }
    val arguments = findSuperTypeArguments(declaration, symbol, DSL_MERGER_NAME)
    if (arguments == null) {
        report(symbol, "The merger of property $propertyName must implement DslMerger.")
        return null
    }
    val accepted = arguments.singleOrNull()?.let(::expandAliases)
    if (accepted == null || !accepted.isAssignableFrom(expandAliases(propertyType))) {
        report(
            symbol,
            "The merger of property $propertyName accepts a type that cannot merge $propertyType values.",
        )
        return null
    }
    return singletonObject(symbol, "The merger of property $propertyName", declaration)
}

/** Builds a merge function for a standalone `@DslMergeable` class. */
internal fun Checker.emitStandaloneMerge(
    declaration: KSClassDeclaration,
    annotation: KSAnnotation,
    context: FileContext,
): FunSpec? {
    val typeVariables = typeVariables(declaration)
    val typeName = declaration.toClassName().withTypeArguments(typeVariables)
    val constructor =
        declaration.primaryConstructor
            ?: run {
                report(
                    declaration,
                    "@DslMergeable class ${declaration.simpleName.asString()} must have a primary constructor.",
                )
                return null
            }
    val propertiesBySource =
        declaration.declarations.filterIsInstance<KSPropertyDeclaration>().associateBy {
            it.simpleName.asString()
        }
    val properties = mutableListOf<MergePropertyModel>()
    for (parameter in constructor.parameters) {
        val name = parameter.name?.asString() ?: continue
        val declared = parameter.type.resolve()
        if (declared.isError) {
            reportUnresolved(declaration, "The type of property $name is not resolvable yet.")
            return null
        }
        val typeNameProperty = renderTypeName(parameter, declared, declared) ?: return null
        val sourceProperty = propertiesBySource[name]
        val mergeAnnotation = sourceProperty?.annotation(DSL_MERGE_ANNOTATION)
        properties +=
            mergeProperty(
                sourceProperty ?: declaration,
                name,
                typeNameProperty,
                declared,
                mergeAnnotation,
            ) ?: return null
    }
    val methodName = annotation.mergeMethodName()
    if (!isSimpleIdentifier(methodName)) {
        report(declaration, "@DslMergeable.methodName must be a simple identifier.")
        return null
    }
    val visibility = effectiveVisibility(declaration, this) ?: return null
    return emitMergeFunction(
        typeName,
        typeVariables,
        properties,
        methodName,
        annotation.boolean("reuseEqual") ?: true,
        visibility,
        context,
    )
}
