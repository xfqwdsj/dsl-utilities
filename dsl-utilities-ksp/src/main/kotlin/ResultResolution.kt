package top.ltfan.dslutilities.ksp

import com.google.devtools.ksp.getAllSuperTypes
import com.google.devtools.ksp.getConstructors
import com.google.devtools.ksp.getVisibility
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.Visibility
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeVariableName
import com.squareup.kotlinpoet.ksp.toClassName

internal class ResolvedResult(
    val typeName: TypeName,
    val declaration: KSClassDeclaration?,
    val factory: Instantiation?,
    val visibility: KModifier?,
)

/** Resolves the result mode requested by `@DslBuilder`. */
internal fun DslProcessor.resolveResultMode(
    spec: KSClassDeclaration,
    typeVariables: List<TypeVariableName>,
    annotation: KSAnnotation?,
    generateResult: Boolean,
    checker: Checker,
): ResolvedResult? {
    val resultType = annotation?.type("resultType")?.takeUnless { it.isUnit() }
    val factoryType = annotation?.type("factory")?.takeUnless { it.isUnit() }
    if (generateResult) {
        if (resultType != null || factoryType != null) {
            checker.report(
                spec,
                "@DslBuilder.resultType and factory require generateResult = false.",
            )
            return null
        }
        return ResolvedResult(
            typeName = spec.toClassName(),
            declaration = null,
            factory = null,
            visibility = null,
        )
    }
    if (resultType == null && factoryType == null) {
        checker.report(
            spec,
            "@DslBuilder with generateResult = false requires resultType or factory.",
        )
        return null
    }
    val contract =
        if (factoryType != null) {
            checker.factory(
                spec,
                "@DslBuilder.factory of ${spec.simpleName.asString()}",
                factoryType,
            ) ?: return null
        } else {
            null
        }
    if (contract != null) {
        val sourceName = contract.sourceType?.declaration?.qualifiedName?.asString()
        val acceptedSources = buildSet {
            spec.qualifiedName?.asString()?.let(::add)
            spec.getAllSuperTypes().forEach { superType ->
                superType.declaration.qualifiedName?.asString()?.let(::add)
            }
        }
        if (sourceName != null && sourceName !in acceptedSources) {
            checker.report(
                spec,
                "@DslBuilder.factory must accept ${spec.simpleName.asString()} or one of its supertypes.",
            )
            return null
        }
    }
    val resolvedType =
        when {
            contract?.resultType != null && resultType != null -> {
                if (!checker.sameType(contract.resultType, resultType)) {
                    checker.report(
                        spec,
                        "@DslBuilder.resultType must match the result type of its factory.",
                    )
                    return null
                }
                contract.resultType
            }
            contract?.resultType != null -> contract.resultType
            else -> resultType
        }
            ?: run {
                checker.report(spec, "@DslBuilder.resultType is not resolvable yet.")
                return null
            }
    if (resolvedType.isError) {
        checker.reportUnresolved(spec, "@DslBuilder.resultType is not resolvable yet.")
        return null
    }
    val declaration = checker.expandAliases(resolvedType).declaration as? KSClassDeclaration
    if (declaration == null) {
        checker.report(spec, "@DslBuilder.resultType must reference a class.")
        return null
    }
    val typeName =
        if (declaration.typeParameters.isEmpty()) {
            checker.renderTypeName(spec, resolvedType) ?: return null
        } else {
            if (declaration.typeParameters.size != typeVariables.size) {
                checker.report(
                    spec,
                    "@DslBuilder.resultType must have ${typeVariables.size} type parameters to match ${spec.simpleName.asString()}.",
                )
                return null
            }
            declaration.toClassName().withTypeArguments(typeVariables)
        }
    val resultVisibility = effectiveVisibility(declaration, checker) ?: return null
    return ResolvedResult(
        typeName = typeName,
        declaration = declaration,
        factory = contract?.instantiation,
        visibility = resultVisibility,
    )
}

/**
 * Checks that an existing result type has an accessible constructor whose named parameters accept
 * every generated result property.
 */
internal fun Checker.validateExternalResultConstructor(
    spec: KSClassDeclaration,
    resultDeclaration: KSClassDeclaration,
    propertyTypes: Map<String, KSType?>,
): Boolean {
    val constructors =
        resultDeclaration
            .getConstructors()
            .filter {
                it.getVisibility() != Visibility.PRIVATE &&
                    it.getVisibility() != Visibility.PROTECTED
            }
            .toList()
    if (constructors.isEmpty()) {
        report(
            spec,
            "Existing result type ${resultDeclaration.simpleName.asString()} has no accessible constructor.",
        )
        return false
    }
    val propertyNames = propertyTypes.keys
    val matching = constructors.any { constructor ->
        val parameters = constructor.parameters
        val byName =
            parameters
                .mapNotNull { parameter ->
                    parameter.name?.asString()?.let { it to parameter }
                }
                .toMap()
        val missing = propertyNames.filter { it !in byName }
        val extraRequired = parameters.any { parameter ->
            val name = parameter.name?.asString()
            name !in propertyTypes && !parameter.hasDefault
        }
        val compatible =
            missing.isEmpty() &&
                !extraRequired &&
                propertyTypes.all { [name, expected] ->
                    val parameterType = byName.getValue(name).type.resolve()
                    expected == null ||
                        parameterType.isError ||
                        expected.isError ||
                        parameterType.isAssignableFrom(expected)
                }
        compatible
    }
    if (!matching) {
        report(
            spec,
            "Existing result type ${resultDeclaration.simpleName.asString()} needs an accessible constructor whose named parameters accept ${propertyNames.joinToString()}.",
        )
    }
    return matching
}
