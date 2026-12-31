package top.ltfan.dslutilities.ksp

import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeVariableName

/** Builds forwarding extension properties for `@DslAlias` on DSL properties. */
internal fun emitPropertyAliases(
    receiver: TypeName,
    visibility: KModifier,
    aliases: List<PropertyAliasSpec>,
    memberOwnerType: TypeName? = null,
): List<PropertySpec> = aliases.map { alias ->
    val target =
        if (memberOwnerType == null) {
            CodeBlock.of("this.%N", alias.targetName)
        } else {
            CodeBlock.of("(this as %T).%N", memberOwnerType, alias.targetName)
        }
    PropertySpec.builder(alias.name, alias.typeName, visibility)
        .receiver(receiver)
        .addAnnotations(alias.annotations)
        .apply {
            if (alias.mutable) mutable(true)
            getter(
                FunSpec.getterBuilder()
                    .addAnnotations(alias.getterAnnotations)
                    .addStatement("return %L", target)
                    .build(),
            )
            if (alias.mutable) {
                setter(
                    FunSpec.setterBuilder()
                        .addParameter(VALUE_PARAMETER, alias.typeName)
                        .addStatement("%L = $VALUE_PARAMETER", target)
                        .build(),
                )
            }
        }
        .build()
}

/** Builds forwarding extension functions for `@DslAlias` on DSL functions. */
internal fun emitFunctionAliases(
    receiver: TypeName,
    visibility: KModifier,
    aliases: List<FunctionAliasSpec>,
    context: FileContext,
    memberOwnerType: TypeName? = null,
    typeVariables: List<TypeVariableName> = emptyList(),
): List<FunSpec> = aliases.flatMap { alias ->
    alias.callable.forwarders(
        alias.name,
        visibility,
        context,
        receiver,
        memberOwnerType,
        typeVariables,
    )
}

/** Builds forwarding overloads for a top-level function alias. */
internal fun Checker.emitStandaloneFunctionAlias(
    function: KSFunctionDeclaration,
    aliasName: String,
    visibility: KModifier,
    context: FileContext,
): List<FunSpec>? {
    if (function.typeParameters.isNotEmpty()) {
        report(function, "@DslAlias does not support generic function declarations.")
        return null
    }
    return callableModel(function, emptyMap())?.forwarders(aliasName, visibility, context)
}

/** Builds a top-level alias for a top-level property, preserving an extension receiver. */
internal fun Checker.emitStandalonePropertyAlias(
    property: KSPropertyDeclaration,
    aliasName: String,
    visibility: KModifier,
): PropertySpec? {
    val declared = property.type.resolve()
    if (declared.isError) {
        reportUnresolved(
            property,
            "The type of @DslAlias property ${property.simpleName.asString()} is not resolvable yet.",
        )
        return null
    }
    val typeName = renderTypeName(property, declared, declared) ?: return null
    val extensionReceiver =
        property.extensionReceiver?.let { reference ->
            val receiverDeclared = reference.resolve()
            if (receiverDeclared.isError) {
                reportUnresolved(
                    property,
                    "The receiver of @DslAlias property ${property.simpleName.asString()} is not resolvable yet.",
                )
                return null
            }
            renderTypeName(property, receiverDeclared, receiverDeclared)
        }
    val target = property.simpleName.asString()
    val [propertyAnnotations, getterAnnotations] =
        splitPropertyAnnotations(declarationAnnotations(property))
    return PropertySpec.builder(aliasName, typeName, visibility)
        .apply { extensionReceiver?.let(::receiver) }
        .addAnnotations(propertyAnnotations)
        .apply {
            if (property.isMutable) mutable(true)
            getter(
                FunSpec.getterBuilder()
                    .addAnnotations(getterAnnotations)
                    .addStatement(
                        if (extensionReceiver != null) "return this.%N" else "return %N",
                        target,
                    )
                    .build(),
            )
            if (property.isMutable) {
                setter(
                    FunSpec.setterBuilder()
                        .addParameter(VALUE_PARAMETER, typeName)
                        .addStatement(
                            if (extensionReceiver != null) "this.%N = $VALUE_PARAMETER"
                            else "%N = $VALUE_PARAMETER",
                            target,
                        )
                        .build(),
                )
            }
        }
        .build()
}
