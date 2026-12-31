package top.ltfan.dslutilities.ksp

import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSTypeParameter
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeVariableName
import com.squareup.kotlinpoet.UNIT
import com.squareup.kotlinpoet.ksp.toClassName

internal class VariantEmission(
    val functions: List<FunSpec>,
    val properties: List<PropertySpec>,
)

private class VariantName(val name: String, val entry: KSClassDeclaration)

/** Builds enum-entry forwarding functions and property shorthands for an annotated function. */
internal fun Checker.emitFunctionVariants(
    function: KSFunctionDeclaration,
    environment: Map<KSTypeParameter, KSType>,
    annotation: KSAnnotation,
    receiverOverride: TypeName?,
    visibility: KModifier,
    context: FileContext,
    memberOwnerType: TypeName? = null,
    typeVariables: List<TypeVariableName> = emptyList(),
): VariantEmission? {
    val functionName = function.simpleName.asString()
    if (function.typeParameters.isNotEmpty()) {
        report(function, "@DslVariants does not support generic function declarations.")
        return null
    }
    val callable = callableModel(function, environment) ?: return null
    if (receiverOverride != null && callable.receiverTypeName != null) {
        report(
            function,
            "@DslVariants function $functionName is a member of a DslBuilder and must not declare an extension receiver.",
        )
        return null
    }
    val enumParameterIndex =
        findEnumParameter(function, callable.parameters, annotation, this) ?: return null
    val enumType = callable.parameters[enumParameterIndex].type
    val enumClass = enumDeclaration(function, enumType, this) ?: return null
    val variantNames = variantNames(function, annotation, enumClass, this) ?: return null
    val explicitDefaults = parseDefaultExpressions(function, annotation, this) ?: return null
    val fixed = callable.parameters[enumParameterIndex]
    val remaining = callable.parameters.filter { it != fixed }
    for (name in explicitDefaults.keys) {
        if (remaining.none { it.name == name && !it.isVararg }) {
            report(
                function,
                "@DslVariants.defaults must name a remaining non-vararg parameter of $functionName: $name.",
            )
            return null
        }
    }
    val omitted = remaining.trailingDefaults(explicitDefaults)
    for (parameter in remaining) {
        if (parameter.hasDefault && parameter.name !in explicitDefaults && parameter !in omitted) {
            report(
                function,
                "@DslVariants cannot read the default of parameter ${parameter.name} on $functionName; add it to @DslVariants.defaults.",
            )
            return null
        }
    }
    val allDefault = remaining.all { it.name in explicitDefaults || it.hasDefault || it.isVararg }
    val variantReceiver = receiverOverride ?: callable.receiverTypeName
    val functions = mutableListOf<FunSpec>()
    val properties = mutableListOf<PropertySpec>()
    val enumClassName = enumClass.toClassName()

    for (variant in variantNames) {
        val annotations =
            mergeAnnotations(
                listOf(callable.annotations, variantAnnotations(variant.entry)),
            )
        functions +=
            callable.forwarders(
                variant.name,
                visibility,
                context,
                variantReceiver,
                memberOwnerType,
                typeVariables,
                annotations,
                fixed,
                CodeBlock.of("%T", enumClassName.nestedClass(variant.entry.simpleName.asString())),
                explicitDefaults,
            )

        if (
            annotation.boolean("shorthand") != false &&
                typeVariables.isEmpty() &&
                variantReceiver != null &&
                !callable.isSuspend &&
                callable.contextParameters.isEmpty() &&
                allDefault
        ) {
            val propertyType = callable.returnTypeName ?: UNIT
            val [propertyAnnotations, getterAnnotations] = splitPropertyAnnotations(annotations)
            properties +=
                PropertySpec.builder(variant.name, propertyType, visibility)
                    .receiver(variantReceiver)
                    .addAnnotations(propertyAnnotations)
                    .getter(
                        FunSpec.getterBuilder()
                            .addAnnotations(getterAnnotations)
                            .addStatement("return this.%N()", variant.name)
                            .build(),
                    )
                    .build()
        }
    }
    return VariantEmission(functions, properties)
}

/** Builds enum-entry assignment shorthands for an annotated enum-valued property. */
internal fun Checker.emitPropertyVariants(
    property: KSPropertyDeclaration,
    annotation: KSAnnotation,
    receiverOverride: TypeName?,
    visibility: KModifier,
    memberOwnerType: TypeName? = null,
    typeVariables: List<TypeVariableName> = emptyList(),
): VariantEmission? {
    val propertyName = property.simpleName.asString()
    if (typeVariables.isNotEmpty()) {
        report(
            property,
            "@DslVariants on properties of a generic DslBuilder is not representable as an extension property.",
        )
        return null
    }
    if (!property.isMutable) {
        report(
            property,
            "@DslVariants property $propertyName must be a var to assign enum entries.",
        )
        return null
    }
    val declaredType = property.type.resolve()
    if (declaredType.isError) {
        reportUnresolved(
            property,
            "The type of @DslVariants property $propertyName is not resolvable yet.",
        )
        return null
    }
    val type = expandAliases(declaredType)
    val enumClass = enumDeclaration(property, type, this) ?: return null
    val variants = variantNames(property, annotation, enumClass, this) ?: return null
    val sourceAnnotations = declarationAnnotations(property)
    val enumClassName = enumClass.toClassName()
    val extensionReceiver =
        property.extensionReceiver?.let { reference ->
            val declared = reference.resolve()
            renderTypeName(property, declared, declared) ?: return null
        }
    val generatedReceiver = receiverOverride ?: extensionReceiver
    val properties = mutableListOf<PropertySpec>()
    for (variant in variants) {
        val annotations =
            mergeAnnotations(listOf(sourceAnnotations, variantAnnotations(variant.entry)))
        val assignment =
            if (memberOwnerType != null) {
                CodeBlock.of(
                    "(this as %T).%N = %T",
                    memberOwnerType,
                    propertyName,
                    enumClassName.nestedClass(variant.entry.simpleName.asString()),
                )
            } else if (generatedReceiver != null) {
                CodeBlock.of(
                    "this.%N = %T",
                    propertyName,
                    enumClassName.nestedClass(variant.entry.simpleName.asString()),
                )
            } else {
                CodeBlock.of(
                    "%N = %T",
                    propertyName,
                    enumClassName.nestedClass(variant.entry.simpleName.asString()),
                )
            }
        val [propertyAnnotations, getterAnnotations] = splitPropertyAnnotations(annotations)
        properties +=
            PropertySpec.builder(variant.name, UNIT, visibility)
                .apply { generatedReceiver?.let(::receiver) }
                .addAnnotations(propertyAnnotations)
                .getter(
                    FunSpec.getterBuilder()
                        .addAnnotations(getterAnnotations)
                        .addStatement("%L", assignment)
                        .build(),
                )
                .build()
    }
    return VariantEmission(emptyList(), properties)
}

private fun findEnumParameter(
    function: KSFunctionDeclaration,
    parameters: List<CallableParameter>,
    annotation: KSAnnotation,
    checker: Checker,
): Int? {
    val requested = annotation.string("parameter").orEmpty()
    if (requested.isNotEmpty()) {
        val index = parameters.indexOfFirst { it.name == requested }
        if (index < 0) {
            checker.report(
                function,
                "@DslVariants.parameter of ${function.simpleName.asString()} does not match a function parameter.",
            )
            return null
        }
        if (!isEnumType(parameters[index].type, checker)) {
            checker.report(
                function,
                "@DslVariants.parameter ${parameters[index].name} of ${function.simpleName.asString()} is not an enum type.",
            )
            return null
        }
        return index
    }
    val matches = parameters.withIndex().filter { isEnumType(it.value.type, checker) }
    if (matches.size != 1) {
        checker.report(
            function,
            "@DslVariants function ${function.simpleName.asString()} must have one enum parameter or specify parameter explicitly.",
        )
        return null
    }
    return matches.single().index
}

private fun enumDeclaration(
    symbol: KSDeclaration,
    type: KSType,
    checker: Checker,
): KSClassDeclaration? {
    val declaration = type.declaration as? KSClassDeclaration
    if (declaration?.classKind != ClassKind.ENUM_CLASS) {
        checker.report(symbol, "@DslVariants requires an enum type, but $type is not an enum.")
        return null
    }
    return declaration
}

private fun isEnumType(type: KSType, checker: Checker): Boolean =
    (checker.expandAliases(type).declaration as? KSClassDeclaration)?.classKind ==
        ClassKind.ENUM_CLASS

private fun variantNames(
    symbol: KSDeclaration,
    annotation: KSAnnotation,
    enumDeclaration: KSClassDeclaration,
    checker: Checker,
): List<VariantName>? {
    val excluded = annotation.strings("exclude").toSet()
    val renames =
        annotation.strings("rename").associate { entry ->
            val parts = entry.split("=", limit = 2)
            if (parts.size != 2) {
                checker.report(
                    symbol,
                    "@DslVariants.rename entry \"$entry\" must use Entry=Name form.",
                )
                return null
            }
            parts[0].trim() to parts[1].trim()
        }
    val prefix = annotation.string("prefix").orEmpty()
    val suffix = annotation.string("suffix").orEmpty()
    val entries =
        enumDeclaration.declarations
            .filterIsInstance<KSClassDeclaration>()
            .filter {
                it.classKind == ClassKind.ENUM_ENTRY && it.simpleName.asString() !in excluded
            }
            .toList()
    if (entries.isEmpty()) {
        checker.report(
            symbol,
            "@DslVariants produced no enum entries for ${enumDeclaration.simpleName.asString()}.",
        )
        return null
    }
    val result = mutableListOf<VariantName>()
    for (entry in entries) {
        val entryName = entry.simpleName.asString()
        val base = renames[entryName] ?: lowerCamel(entryName)
        val prefixed =
            when {
                prefix.isEmpty() -> base
                prefix.endsWith('_') -> prefix + base
                else -> prefix + base.replaceFirstChar { it.uppercase() }
            }
        val name = prefixed + suffix
        if (!isSimpleIdentifier(name)) {
            checker.report(symbol, "Generated variant name $name is not a simple identifier.")
            return null
        }
        result += VariantName(name, entry)
    }
    val duplicates = result.groupBy { it.name }.filterValues { it.size > 1 }
    if (duplicates.isNotEmpty()) {
        checker.report(
            symbol,
            "@DslVariants produces duplicate names: ${duplicates.keys.joinToString()}.",
        )
        return null
    }
    return result
}

private fun parseDefaultExpressions(
    function: KSFunctionDeclaration,
    annotation: KSAnnotation,
    checker: Checker,
): Map<String, String>? {
    val result = mutableMapOf<String, String>()
    for (entry in annotation.strings("defaults")) {
        val parts = entry.split("=", limit = 2)
        if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) {
            checker.report(
                function,
                "@DslVariants.defaults entry \"$entry\" must use parameter = expression form.",
            )
            return null
        }
        val name = parts[0].trim()
        if (result.put(name, parts[1].trim()) != null) {
            checker.report(function, "@DslVariants.defaults supplies multiple defaults for $name.")
            return null
        }
    }
    return result
}

private fun lowerCamel(name: String): String {
    if ('_' !in name) return decapitalize(name)
    val parts = name.lowercase().split('_').filter { it.isNotEmpty() }
    if (parts.isEmpty()) return decapitalize(name)
    return parts.first() +
        parts.drop(1).joinToString("") { part ->
            part.replaceFirstChar { it.uppercase() }
        }
}
