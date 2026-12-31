package top.ltfan.dslutilities.ksp

import com.google.devtools.ksp.getAllSuperTypes
import com.google.devtools.ksp.getConstructors
import com.google.devtools.ksp.getDeclaredProperties
import com.google.devtools.ksp.getVisibility
import com.google.devtools.ksp.isAbstract
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.Variance
import com.google.devtools.ksp.symbol.Visibility
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.MUTABLE_LIST

internal fun ValueProperty.nameField(): String = fieldName

internal fun ListProperty.nameField(): String = fieldName

internal fun ChildScope.nameField(): String = fieldName

/**
 * Returns whether [declaration] or one of its supertypes declares an abstract property named
 * [name].
 */
internal fun requiresProperty(declaration: KSClassDeclaration, name: String): Boolean =
    (sequenceOf(declaration.asStarProjectedType()) + declaration.getAllSuperTypes())
        .mapNotNull { it.declaration as? KSClassDeclaration }
        .distinct()
        .any { current ->
            current.getDeclaredProperties().any {
                it.isAbstract() && it.simpleName.asString() == name
            }
        }

/**
 * Required properties are declared as `val`: they are parameters of the generated builder and of
 * the generated build function, so the compiler enforces their presence.
 */
internal fun requiredProperty(
    name: String,
    property: KSPropertyDeclaration,
    type: KSType,
    declarationType: KSType,
    annotation: KSAnnotation?,
    checker: Checker,
): RequiredProperty? {
    val diagnostics = checker.diagnosticCount
    val resolvedType = checker.expandAliases(type)
    val typeName = checker.renderTypeName(property, type, declarationType) ?: return null
    if (annotation?.providedString("initial") != null) {
        checker.report(property, "@DslValue.initial applies to var properties; $name is a val.")
        return null
    }
    val providerType = annotation?.type("provider")
    if (annotation?.boolean("required") == true) {
        checker.report(property, "@DslValue.required applies to var properties; $name is a val.")
        return null
    }
    if (providerType != null && !providerType.isUnit()) {
        checker.report(property, "@DslValue.provider applies to var properties; $name is a val.")
        return null
    }
    val mapperType = annotation?.type("mapper")
    if (mapperType != null && !mapperType.isUnit()) {
        checker.report(property, "@DslValue.mapper applies to var properties; $name is a val.")
        return null
    }
    val hookType = annotation?.type("hook")
    if (hookType != null && !hookType.isUnit()) {
        checker.report(property, "@DslValue.hook applies to var properties; $name is a val.")
        return null
    }
    val validator = checker.validator(property, name, annotation?.type("validator"), resolvedType)
    if (checker.diagnosticCount != diagnostics) return null
    val parameter = property.annotation(DSL_PARAMETER_ANNOTATION)
    val parameterName = parameter?.string("name")?.takeIf { it.isNotEmpty() } ?: name
    if (!isSimpleIdentifier(parameterName)) {
        checker.report(
            property,
            "@DslParameter.name of property $name must be a simple identifier.",
        )
        return null
    }
    val parameterInitial = parameter?.providedString("initial")
    val parameterProvider =
        checker.initialProvider(property, name, parameter?.type("provider"), resolvedType)
    if (checker.diagnosticCount != diagnostics) return null
    if (parameterInitial != null && parameterProvider != null) {
        checker.report(
            property,
            "@DslParameter.initial and @DslParameter.provider are mutually exclusive for property $name.",
        )
        return null
    }
    val defaultValue = parameterInitial?.let {
        checker.literal(property, name, it, resolvedType) ?: return null
    }
    return RequiredProperty(
        name,
        typeName,
        resolvedType,
        validator,
        checker.message(annotation, name),
        parameterName,
        defaultValue,
        parameterProvider,
        parameter?.int("order") ?: 0,
        annotations = checker.declarationAnnotations(property),
    )
}

/** Resolves a mutable `@DslValue` property and the validation and mapping used by its accessors. */
internal fun valueProperty(
    name: String,
    property: KSPropertyDeclaration,
    type: KSType,
    declarationType: KSType,
    annotation: KSAnnotation,
    checker: Checker,
): ValueProperty? {
    val diagnostics = checker.diagnosticCount
    val resolvedType = checker.expandAliases(type)
    if (resolvedType.declaration.isClass(MUTABLE_LIST)) {
        checker.report(
            property,
            "Property $name has a MutableList type; list properties are declared with @DslList.",
        )
        return null
    }
    val typeName = checker.renderTypeName(property, type, declarationType) ?: return null
    val mapper = checker.mapper(property, name, annotation.type("mapper"), resolvedType)
    if (checker.diagnosticCount != diagnostics) return null
    val initial = annotation.providedString("initial")
    val provider =
        checker.initialProvider(property, name, annotation.type("provider"), resolvedType)
    if (checker.diagnosticCount != diagnostics) return null
    if (initial != null && provider != null) {
        checker.report(
            property,
            "@DslValue.initial and @DslValue.provider are mutually exclusive for property $name.",
        )
        return null
    }
    val required = annotation.boolean("required") == true
    if (required && (initial != null || provider != null)) {
        checker.report(
            property,
            "Required @DslValue property $name must not declare an initial value or provider.",
        )
        return null
    }
    when (initial) {
        null if provider == null && !resolvedType.isMarkedNullable && !required -> {
            checker.report(
                property,
                "Property $name is non-nullable and has no initial value; declare it as a val to make it required, declare it with a nullable type, or provide @DslValue.initial.",
            )
            return null
        }

        null if provider == null && mapper != null && !required -> {
            checker.report(
                property,
                "Property $name is nullable and has a mapper; provide @DslValue.initial so the stored value is always present.",
            )
            return null
        }
    }
    val initialValue =
        if (required || provider != null) {
            null
        } else if (initial == null) {
            CodeBlock.of("null")
        } else {
            checker.literal(property, name, initial, resolvedType) ?: return null
        }
    val validator =
        checker.validator(
            property,
            name,
            annotation.type("validator"),
            mapper?.storedType ?: resolvedType,
        )
    val hook =
        checker.hook(property, name, annotation.type("hook"), resolvedType, DSL_VALUE_HOOK_NAME)
    if (checker.diagnosticCount != diagnostics) return null
    val parameter = property.annotation(DSL_PARAMETER_ANNOTATION)
    val parameterName = parameter?.let { annotation ->
        annotation.string("name")?.takeIf { it.isNotEmpty() } ?: name
    }
    if (parameterName != null && !isSimpleIdentifier(parameterName)) {
        checker.report(
            property,
            "@DslParameter.name of property $name must be a simple identifier.",
        )
        return null
    }
    if (
        parameter?.providedString("initial") != null ||
            parameter?.type("provider")?.let { !it.isUnit() } == true
    ) {
        checker.report(
            property,
            "@DslParameter.initial and @DslParameter.provider apply to val properties; use @DslValue for mutable property defaults.",
        )
        return null
    }
    return ValueProperty(
        name = name,
        typeName = typeName,
        type = resolvedType,
        storageTypeName = mapper?.storageTypeName ?: typeName,
        initialValue = initialValue,
        initialProvider = provider,
        mapper = mapper?.target,
        hook = hook,
        validator = validator,
        message = checker.message(annotation, name),
        required = required,
        parameterName = parameterName,
        parameterOrder = parameter?.int("order") ?: 0,
        sourceAnnotations = checker.declarationAnnotations(property),
    )
}

/**
 * Resolves a mutable `@DslList` property, its element validation, and its child entry points. The
 * builder validates elements at build time and exposes a read-only list in the result.
 */
internal fun DslProcessor.listProperty(
    name: String,
    property: KSPropertyDeclaration,
    type: KSType,
    declarationType: KSType,
    annotation: KSAnnotation,
    checker: Checker,
): ListProperty? {
    val diagnostics = checker.diagnosticCount
    if (!property.isMutable) {
        checker.report(property, "@DslList applies to var properties; $name is a val.")
        return null
    }
    val resolvedType = checker.expandAliases(type)
    if (!resolvedType.declaration.isClass(MUTABLE_LIST) || resolvedType.arguments.size != 1) {
        checker.report(
            property,
            "Property $name annotated with @DslList has a type other than MutableList of the element type.",
        )
        return null
    }
    if (resolvedType.isMarkedNullable) {
        checker.report(
            property,
            "@DslList property $name must not be nullable; the generated list is always present.",
        )
        return null
    }
    val argument = resolvedType.arguments.single()
    if (argument.variance != Variance.INVARIANT) {
        checker.report(
            property,
            "@DslList property $name must not use a use-site projection; declare MutableList of the element type.",
        )
        return null
    }
    val elementType =
        argument.type?.resolve()
            ?: run {
                checker.report(property, "Property $name has an unsupported element type.")
                return null
            }
    val declarationElementType =
        checker.expandAliases(declarationType).arguments.getOrNull(0)?.type?.resolve()
    val elementTypeName =
        checker.renderTypeName(
            property,
            elementType,
            declarationElementType,
            property.type.element?.typeArguments?.singleOrNull()?.type ?: argument.type,
        ) ?: return null
    val listTypeName = checker.renderTypeName(property, type, declarationType) ?: return null
    val resolvedElementType = checker.expandAliases(elementType)
    val validator =
        checker.validator(property, name, annotation.type("validator"), resolvedElementType)
    val hook =
        checker.hook(
            property,
            name,
            annotation.type("hook"),
            resolvedElementType,
            DSL_LIST_HOOK_NAME,
        )
    if (checker.diagnosticCount != diagnostics) return null

    val childrenTypes = annotation.typeArray("children")
    val converters = annotation.typeArray("converters")
    if (converters.isNotEmpty() && converters.size != childrenTypes.size) {
        checker.report(
            property,
            "@DslList.converters of $name must match the number of children.",
        )
        return null
    }
    val singleConverter = annotation.type("converter")?.takeUnless { it.isUnit() }
    if (singleConverter != null && childrenTypes.size != 1) {
        checker.report(
            property,
            "@DslList.converter of $name requires exactly one child; use converters for several children.",
        )
        return null
    }
    val children = mutableListOf<ChildSpec>()
    for ([index, argumentType] in childrenTypes.withIndex()) {
        if (argumentType.isError) {
            checker.reportUnresolved(
                property,
                "A child of @DslList property $name is not resolvable yet.",
            )
            return null
        }
        val childDeclaration =
            checker.expandAliases(argumentType).declaration as? KSClassDeclaration
                ?: run {
                    checker.report(
                        property,
                        "The children of @DslList property $name must be DslBuilder interfaces.",
                    )
                    return null
                }
        val child = resolveChild(childDeclaration, checker) ?: return null
        val converterType =
            singleConverter ?: converters.getOrNull(index)?.takeUnless { it.isUnit() }
        if (converterType == null && !acceptsChildResult(resolvedElementType, child, checker)) {
            checker.report(
                property,
                "Child ${child.specTypeName.canonicalName} produces ${child.resultType.canonicalName}, which is not assignable to the element type $elementTypeName of @DslList property $name.",
            )
            return null
        }
        children += child
    }
    if (checker.diagnosticCount != diagnostics) return null
    val functionNames = children.map { it.functionName }
    if (functionNames.size != functionNames.toSet().size) {
        checker.report(
            property,
            "Two or more children of @DslList property $name produce the same function name.",
        )
        return null
    }
    val scopeName = annotation.string("scopeName").orEmpty()
    if (scopeName.isNotEmpty() && !isSimpleIdentifier(scopeName)) {
        checker.report(property, "@DslList.scopeName of $name must be a simple identifier.")
        return null
    }
    val additions =
        annotation.enumNames("additions").map { name ->
            ListAddition.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
                ?: run {
                    checker.report(property, "Unknown @DslList addition $name on property $name.")
                    return null
                }
        }
    val additionName =
        annotation.string("additionName").takeUnless { it.isNullOrEmpty() }
            ?: scopeName.takeIf { it.isNotEmpty() }
            ?: name
    if (additions.isNotEmpty() && !isSimpleIdentifier(additionName)) {
        checker.report(property, "@DslList.additionName of $name must be a simple identifier.")
        return null
    }
    for ([index, child] in children.withIndex()) {
        val converterType =
            singleConverter ?: converters.getOrNull(index)?.takeUnless { it.isUnit() }
        if (converterType == null) continue
        val contract =
            checker.factory(
                property,
                "The @DslList converter for child ${child.specTypeName.simpleName} of $name",
                converterType,
            ) ?: return null
        val sourceName = contract.sourceType?.declaration?.qualifiedName?.asString()
        val acceptedSource =
            sourceName == child.resultType.canonicalName ||
                (child.resultSupertype != null &&
                    contract.sourceType?.isAssignableFrom(child.resultSupertype) == true)
        if (!acceptedSource) {
            checker.report(
                property,
                "The converter for child ${child.specTypeName.simpleName} of $name must accept ${child.resultType.canonicalName}.",
            )
            return null
        }
        val resultType = contract.resultType
        if (resultType == null || !resolvedElementType.isAssignableFrom(resultType)) {
            checker.report(
                property,
                "The converter for child ${child.specTypeName.simpleName} of $name must return $elementTypeName.",
            )
            return null
        }
        child.converter = contract.instantiation
    }
    val constructorAdditions =
        if (ListAddition.Constructor in additions) {
            resolveConstructorAdditions(property, resolvedElementType, checker) ?: return null
        } else {
            emptyList()
        }
    return ListProperty(
        name,
        listTypeName,
        resolvedType,
        elementTypeName,
        resolvedElementType,
        validator,
        hook,
        checker.message(annotation, name),
        children,
        scopeName,
        additions = additions,
        additionName = additionName,
        constructorAdditions = constructorAdditions,
    )
}

private fun resolveConstructorAdditions(
    property: KSPropertyDeclaration,
    elementType: KSType,
    checker: Checker,
): List<ConstructorAddition>? {
    val declaration =
        checker.expandAliases(elementType).declaration as? KSClassDeclaration
            ?: run {
                checker.report(
                    property,
                    "@DslList Constructor additions require a class element type.",
                )
                return null
            }
    val environment =
        declaration.typeParameters
            .zip(checker.expandAliases(elementType).arguments)
            .mapNotNull { [parameter, argument] ->
                argument.type?.resolve()?.let { parameter to it }
            }
            .toMap()
    val additions = mutableListOf<ConstructorAddition>()
    val signatures = mutableSetOf<String>()
    for (constructor in declaration.getConstructors()) {
        if (
            constructor.getVisibility() == Visibility.PRIVATE ||
                constructor.getVisibility() == Visibility.PROTECTED
        ) {
            continue
        }
        val parameters = mutableListOf<CallableParameter>()
        var valid = true
        for (parameter in constructor.parameters) {
            val name = parameter.name?.asString()
            if (name == null) {
                valid = false
                break
            }
            val declared = parameter.type.resolve()
            val substituted = checker.substituteType(declared, environment)
            val typeName = checker.renderTypeName(parameter, substituted, declared)
            if (typeName == null) {
                valid = false
                break
            }
            parameters +=
                CallableParameter(
                    name = name,
                    typeName = typeName,
                    type = checker.expandAliases(substituted),
                    isVararg = parameter.isVararg,
                )
        }
        if (!valid) return null
        val signature = parameters.joinToString(",") { it.typeName.toString() }
        if (signatures.add(signature)) additions += ConstructorAddition(parameters)
    }
    if (additions.isEmpty()) {
        checker.report(
            property,
            "@DslList Constructor additions found no accessible constructor for ${declaration.simpleName.asString()}.",
        )
        return null
    }
    return additions
}
