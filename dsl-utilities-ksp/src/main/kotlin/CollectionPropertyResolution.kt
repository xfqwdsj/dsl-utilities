package top.ltfan.dslutilities.ksp

import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSNode
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSTypeParameter
import com.google.devtools.ksp.symbol.Variance
import com.squareup.kotlinpoet.MUTABLE_MAP
import com.squareup.kotlinpoet.MUTABLE_SET
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.TypeName

private fun KSType.isMutableMap(): Boolean =
    declaration.qualifiedName?.asString() == MUTABLE_MAP.canonicalName

private fun KSType.isMutableSet(): Boolean =
    declaration.qualifiedName?.asString() == MUTABLE_SET.canonicalName

internal fun DslProcessor.mapProperty(
    name: String,
    property: KSPropertyDeclaration,
    type: KSType,
    declarationType: KSType,
    annotation: KSAnnotation,
    checker: Checker,
): MapProperty? {
    if (!property.isMutable) {
        checker.report(property, "@DslMap applies to var properties; $name is a val.")
        return null
    }
    val resolved = checker.expandAliases(type)
    if (!resolved.isMutableMap() || resolved.arguments.size != 2) {
        checker.report(property, "Property $name annotated with @DslMap must be MutableMap<K, V>.")
        return null
    }
    if (resolved.isMarkedNullable) {
        checker.report(property, "@DslMap property $name must not be nullable.")
        return null
    }
    if (resolved.arguments.any { it.variance != Variance.INVARIANT }) {
        checker.report(property, "@DslMap property $name must not use use-site projections.")
        return null
    }
    val keyType =
        resolved.arguments[0].type?.resolve()
            ?: run {
                checker.report(property, "Property $name has an unsupported map key type.")
                return null
            }
    val declaredValueType =
        resolved.arguments[1].type?.resolve()
            ?: run {
                checker.report(property, "Property $name has an unsupported map value type.")
                return null
            }
    val declarationArguments = checker.expandAliases(declarationType).arguments
    val keyTypeName =
        checker.renderTypeName(
            property,
            keyType,
            declarationArguments.getOrNull(0)?.type?.resolve(),
            declarationArguments.getOrNull(0)?.type,
        ) ?: return null
    val declaredValueTypeName =
        checker.renderTypeName(
            property,
            declaredValueType,
            declarationArguments.getOrNull(1)?.type?.resolve(),
            declarationArguments.getOrNull(1)?.type,
        ) ?: return null
    val typeName = checker.renderTypeName(property, type, declarationType) ?: return null
    val scopeName = annotation.string("scopeName").orEmpty()
    if (scopeName.isNotEmpty() && !isSimpleIdentifier(scopeName)) {
        checker.report(property, "@DslMap.scopeName of $name must be a simple identifier.")
        return null
    }
    val entryName = annotation.string("entryName").orEmpty()
    if (entryName.isNotEmpty() && !isSimpleIdentifier(entryName)) {
        checker.report(property, "@DslMap.entryName of $name must be a simple identifier.")
        return null
    }
    val duplicateKey = parseMapDuplicateStrategy(property, annotation, checker) ?: return null
    val mergerType = annotation.type("merger")?.takeUnless { it.isUnit() }
    val converters = annotation.typeArray("converters")
    val childrenTypes = annotation.typeArray("children")
    if (converters.isNotEmpty() && converters.size != childrenTypes.size) {
        checker.report(property, "@DslMap.converters of $name must match children.")
        return null
    }
    val declaredExpandedValueType = checker.expandAliases(declaredValueType)
    val children = mutableListOf<ChildSpec>()
    for ([index, childType] in childrenTypes.withIndex()) {
        val childDeclaration =
            checker.expandAliases(childType).declaration as? KSClassDeclaration
                ?: run {
                    checker.report(
                        property,
                        "@DslMap.children of $name must reference DslBuilder interfaces.",
                    )
                    return null
                }
        val child = resolveChild(childDeclaration, checker) ?: return null
        val converterType = converters.getOrNull(index)?.takeUnless { it.isUnit() }
        if (converterType != null) {
            val contract =
                resolveMapConverter(
                    property,
                    "$name child ${child.specTypeName.simpleName}",
                    converterType,
                    child,
                    checker,
                ) ?: return null
            val resultType =
                contract.resultType
                    ?: run {
                        checker.report(
                            property,
                            "The converter of $name child ${child.specTypeName.simpleName} has no result type.",
                        )
                        return null
                    }
            if (!declaredExpandedValueType.isAssignableFrom(resultType)) {
                checker.report(
                    property,
                    "The converter of $name child ${child.specTypeName.simpleName} must return $declaredValueTypeName.",
                )
                return null
            }
            child.converter = contract.instantiation
        } else if (acceptsMapChild(declaredValueType, declaredValueTypeName, child)) {
            // The child result is stored directly.
        } else {
            checker.report(
                property,
                "Child ${child.specTypeName.simpleName} of @DslMap property $name produces ${child.resultTypeName}, which is not assignable to $declaredValueTypeName.",
            )
            return null
        }
        children += child
    }
    val singleChildType = annotation.type("child")?.takeUnless { it.isUnit() }
    val singleChild =
        if (singleChildType != null) {
            val declaration =
                checker.expandAliases(singleChildType).declaration as? KSClassDeclaration
                    ?: run {
                        checker.report(
                            property,
                            "@DslMap.child of $name must reference a DslBuilder interface.",
                        )
                        return null
                    }
            val typeArguments =
                if (
                    !declaredExpandedValueType.isMarkedNullable &&
                        declaredExpandedValueType.declaration.qualifiedName ==
                            declaration.qualifiedName &&
                        declaredExpandedValueType.arguments.size == declaration.typeParameters.size
                ) {
                    declaredExpandedValueType.arguments
                        .mapNotNull { it.type?.resolve() }
                        .takeIf { it.size == declaration.typeParameters.size }
                } else {
                    null
                }
            resolveChild(declaration, checker, typeArguments) ?: return null
        } else {
            null
        }
    val childBuildMode =
        singleChild != null &&
            children.isEmpty() &&
            isChildSpecValueType(declaredExpandedValueType, singleChild)
    if (
        singleChild != null &&
            children.isNotEmpty() &&
            isChildSpecValueType(declaredExpandedValueType, singleChild)
    ) {
        checker.report(
            property,
            "@DslMap property $name cannot combine builder-valued child storage with children.",
        )
        return null
    }
    if (childBuildMode && duplicateKey == MapDuplicateStrategy.Merge) {
        checker.report(
            property,
            "@DslMap property $name with builder-valued child storage does not support duplicateKey = Merge.",
        )
        return null
    }
    val converterType = annotation.type("converter")?.takeUnless { it.isUnit() }
    val converter: Instantiation?
    val valueType: KSType
    val valueTypeName: TypeName
    when {
        converterType != null -> {
            val child =
                singleChild
                    ?: children.singleOrNull()
                    ?: run {
                        checker.report(property, "@DslMap.converter of $name requires one child.")
                        return null
                    }
            val contract =
                resolveMapConverter(
                    property,
                    name,
                    converterType,
                    child,
                    checker,
                ) ?: return null
            val resultType =
                contract.resultType
                    ?: run {
                        checker.report(property, "@DslMap.converter of $name has no result type.")
                        return null
                    }
            converter = contract.instantiation
            if (childBuildMode) {
                valueType = resultType
                valueTypeName = checker.renderTypeName(property, resultType) ?: return null
            } else {
                if (!declaredExpandedValueType.isAssignableFrom(resultType)) {
                    checker.report(
                        property,
                        "@DslMap.converter of $name must return $declaredValueTypeName.",
                    )
                    return null
                }
                valueType = declaredExpandedValueType
                valueTypeName = declaredValueTypeName
            }
        }

        childBuildMode -> {
            converter = null
            valueType = singleChild.resultSupertype ?: checker.resolver.builtIns.anyType
            valueTypeName = singleChild.resultTypeName
        }

        else -> {
            if (
                singleChild != null &&
                    !acceptsMapChild(declaredValueType, declaredValueTypeName, singleChild)
            ) {
                checker.report(
                    property,
                    "Child ${singleChild.specTypeName.simpleName} of @DslMap property $name produces ${singleChild.resultTypeName}, which is not assignable to $declaredValueTypeName.",
                )
                return null
            }
            converter = null
            valueType = declaredExpandedValueType
            valueTypeName = declaredValueTypeName
        }
    }
    val diagnostics = checker.diagnosticCount
    val keyValidator =
        checker.validator(
            property,
            "$name key",
            annotation.type("keyValidator"),
            checker.expandAliases(keyType),
        )
    val validator =
        checker.validator(
            property,
            name,
            annotation.type("validator"),
            valueType,
        )
    if (checker.diagnosticCount != diagnostics) return null
    val merger =
        if (mergerType != null) {
            checker.merger(property, name, mergerType, valueType) ?: return null
        } else {
            null
        }
    return MapProperty(
        name = name,
        typeName = typeName,
        type = resolved,
        keyTypeName = keyTypeName,
        keyType = checker.expandAliases(keyType),
        valueTypeName = valueTypeName,
        valueType = valueType,
        keyValidator = keyValidator,
        validator = validator,
        message = checker.message(annotation, name),
        scopeName = scopeName,
        entryName = entryName,
        duplicateKey = duplicateKey,
        merger = merger,
        children = children,
        child = singleChild,
        converter = converter,
        keyProperty = annotation.string("keyProperty").takeUnless { it.isNullOrEmpty() } ?: "key",
        storageValueTypeName = declaredValueTypeName,
        childBuildMode = childBuildMode,
    )
}

internal fun DslProcessor.setProperty(
    name: String,
    property: KSPropertyDeclaration,
    type: KSType,
    declarationType: KSType,
    annotation: KSAnnotation,
    checker: Checker,
): SetProperty? {
    if (!property.isMutable) {
        checker.report(property, "@DslSet applies to var properties; $name is a val.")
        return null
    }
    val resolved = checker.expandAliases(type)
    if (!resolved.isMutableSet() || resolved.arguments.size != 1) {
        checker.report(property, "Property $name annotated with @DslSet must be MutableSet<T>.")
        return null
    }
    if (resolved.isMarkedNullable || resolved.arguments.single().variance != Variance.INVARIANT) {
        checker.report(
            property,
            "@DslSet property $name must be a non-null invariant MutableSet<T>.",
        )
        return null
    }
    val elementType =
        resolved.arguments.single().type?.resolve()
            ?: run {
                checker.report(property, "Property $name has an unsupported set element type.")
                return null
            }
    val declarationElement = checker.expandAliases(declarationType).arguments.singleOrNull()?.type
    val elementTypeName =
        checker.renderTypeName(
            property,
            elementType,
            declarationElement?.resolve(),
            declarationElement,
        ) ?: return null
    val typeName = checker.renderTypeName(property, type, declarationType) ?: return null
    val validator =
        checker.validator(
            property,
            name,
            annotation.type("validator"),
            checker.expandAliases(elementType),
        )
    val scopeName = annotation.string("scopeName").orEmpty()
    if (scopeName.isNotEmpty() && !isSimpleIdentifier(scopeName)) {
        checker.report(property, "@DslSet.scopeName of $name must be a simple identifier.")
        return null
    }
    return SetProperty(
        name = name,
        typeName = typeName,
        type = resolved,
        elementTypeName = elementTypeName,
        elementType = checker.expandAliases(elementType),
        validator = validator,
        message = checker.message(annotation, name),
        scopeName = scopeName,
    )
}

internal fun DslProcessor.mapFunction(
    function: KSFunctionDeclaration,
    environment: Map<KSTypeParameter, KSType>,
    annotation: KSAnnotation,
    checker: Checker,
): ResolvedMapFunction? {
    val functionName = function.simpleName.asString()
    val resultName = resultName(function, annotation, "@DslMap", checker) ?: return null
    val parameters = checker.callableParameters(function, environment) ?: return null
    val callable = checker.callableModel(function, environment) ?: return null
    val duplicateKey = parseMapDuplicateStrategy(function, annotation, checker) ?: return null
    val childType = annotation.type("child")?.takeUnless { it.isUnit() }
    val keyType: KSType
    val valueType: KSType
    val keyTypeName: TypeName
    val valueTypeName: TypeName
    val keyIndex: Int
    val entry: MapEntry
    if (childType != null) {
        val childDeclaration =
            checker.expandAliases(childType).declaration as? KSClassDeclaration
                ?: run {
                    checker.report(
                        function,
                        "@DslMap.child of $functionName must reference a DslBuilder interface.",
                    )
                    return null
                }
        val child = resolveChild(childDeclaration, checker) ?: return null
        val blockIndex =
            parameters.indices.lastOrNull()?.takeIf { index ->
                isChildBlockType(parameters[index].type, child, checker)
            }
        if (blockIndex == null) {
            checker.report(
                function,
                "The last parameter of @DslMap function $functionName must be a block with ${child.specTypeName.simpleName} as receiver.",
            )
            return null
        }
        val keyProperty =
            annotation.string("keyProperty").takeUnless { it.isNullOrEmpty() } ?: "key"
        val functionByName =
            parameters.withIndex().filter { it.index != blockIndex }.associateBy { it.value.name }
        val bindings = mutableListOf<FactoryArgument>()
        val used = mutableSetOf<Int>()
        var keyParameterIndex = functionByName[keyProperty]?.index
        for (childParameter in child.callableParameters) {
            val match = functionByName[childParameter.name]
            if (match != null && checker.accepts(childParameter.type, match.value.type, function)) {
                bindings += FactoryArgument(childParameter.name, sourceIndex = match.index)
                used += match.index
                if (childParameter.name == keyProperty) keyParameterIndex = match.index
            } else if (!childParameter.hasDefault && childParameter.defaultProvider == null) {
                if (childParameter.name == keyProperty) {
                    // The map key can be supplied by the generated entry parameter even when the
                    // child does not expose a matching parameter.
                } else {
                    checker.report(
                        function,
                        "@DslMap function $functionName must provide child parameter ${childParameter.name}.",
                    )
                    return null
                }
            }
        }
        val remaining = parameters.indices.filter { it != blockIndex && it !in used }
        if (keyParameterIndex == null) {
            keyParameterIndex = remaining.firstOrNull()
        }
        if (keyParameterIndex == null || keyParameterIndex !in parameters.indices) {
            checker.report(function, "@DslMap function $functionName must declare a key parameter.")
            return null
        }
        used += keyParameterIndex
        for (index in parameters.indices) {
            if (index == blockIndex || index in used) continue
            checker.report(
                function,
                "Parameter ${parameters[index].name} of @DslMap function $functionName is not consumed by child ${child.specTypeName.simpleName}.",
            )
            return null
        }
        keyIndex = keyParameterIndex
        val keyParameter = parameters[keyIndex]
        keyType = keyParameter.type
        keyTypeName = keyParameter.typeName
        val converterType = annotation.type("converter")?.takeUnless { it.isUnit() }
        val converter =
            if (converterType != null) {
                val contract =
                    checker.factory(
                        function,
                        "The @DslMap.converter of $functionName",
                        converterType,
                    ) ?: return null
                val sourceName = contract.sourceType?.declaration?.qualifiedName?.asString()
                if (
                    sourceName != child.resultType.canonicalName &&
                        child.resultSupertype?.let { contract.sourceType?.isAssignableFrom(it) } !=
                            true
                ) {
                    checker.report(
                        function,
                        "The converter of @DslMap function $functionName must accept ${child.resultType.canonicalName}.",
                    )
                    return null
                }
                contract
            } else {
                null
            }
        if (converter != null) {
            valueType = converter.resultType ?: return null
            valueTypeName = checker.renderTypeName(function, valueType) ?: return null
        } else {
            valueType = child.resultSupertype ?: checker.resolver.builtIns.anyType
            valueTypeName = child.resultTypeName
        }
        entry =
            MapEntry(
                callable,
                FactoryArgument(parameters[keyIndex].name, sourceIndex = keyIndex),
                MapEntryGenerator.Child(
                    child,
                    blockIndex,
                    bindings,
                    converter?.instantiation,
                ),
            )
    } else {
        if (parameters.size != 2 || parameters.any { it.isVararg }) {
            checker.report(
                function,
                "@DslMap function $functionName must take key and value parameters, or declare child.",
            )
            return null
        }
        keyType = parameters[0].type
        keyTypeName = parameters[0].typeName
        valueType = parameters[1].type
        valueTypeName = parameters[1].typeName
        entry =
            MapEntry(
                callable,
                FactoryArgument(parameters[0].name, sourceIndex = 0),
                MapEntryGenerator.Direct(
                    FactoryArgument(parameters[1].name, sourceIndex = 1),
                ),
            )
    }
    val mergerType = annotation.type("merger")?.takeUnless { it.isUnit() }
    val merger =
        if (mergerType != null) {
            checker.merger(function, functionName, mergerType, valueType) ?: return null
        } else {
            null
        }
    val mapType =
        checker.mutableMapType(keyType, valueType)
            ?: run {
                checker.reportUnresolved(function, "MutableMap is not resolvable yet.")
                return null
            }
    val property =
        MapProperty(
            name = resultName,
            typeName = MUTABLE_MAP.parameterizedBy(keyTypeName, valueTypeName),
            type = mapType,
            keyTypeName = keyTypeName,
            keyType = checker.expandAliases(keyType),
            valueTypeName = valueTypeName,
            valueType = checker.expandAliases(valueType),
            keyValidator = null,
            validator = null,
            message = "",
            scopeName = "",
            entryName = "",
            duplicateKey = duplicateKey,
            merger = merger,
            declaredProperty = false,
        )
    property.entries += entry
    return ResolvedMapFunction(resultName, property)
}

internal fun DslProcessor.setFunction(
    function: KSFunctionDeclaration,
    environment: Map<KSTypeParameter, KSType>,
    annotation: KSAnnotation,
    checker: Checker,
): ResolvedSetFunction? {
    val functionName = function.simpleName.asString()
    val resultName = resultName(function, annotation, "@DslSet", checker) ?: return null
    val parameters = checker.callableParameters(function, environment) ?: return null
    if (parameters.size != 1 || parameters.single().isVararg) {
        checker.report(function, "@DslSet function $functionName must take one value parameter.")
        return null
    }
    val callable = checker.callableModel(function, environment) ?: return null
    val valueType = parameters.single().type
    val setType =
        checker.mutableSetType(valueType)
            ?: run {
                checker.reportUnresolved(function, "MutableSet is not resolvable yet.")
                return null
            }
    val property =
        SetProperty(
            name = resultName,
            typeName = MUTABLE_SET.parameterizedBy(parameters.single().typeName),
            type = setType,
            elementTypeName = parameters.single().typeName,
            elementType = valueType,
            validator = null,
            message = "",
            scopeName = "",
            declaredProperty = false,
        )
    property.entries +=
        SetEntry(callable, FactoryArgument(parameters.single().name, sourceIndex = 0))
    return ResolvedSetFunction(resultName, property)
}

private fun parseMapDuplicateStrategy(
    symbol: KSNode,
    annotation: KSAnnotation,
    checker: Checker,
): MapDuplicateStrategy? {
    val name =
        annotation.enumNames("duplicateKey").firstOrNull() ?: MapDuplicateStrategy.Replace.name
    val strategy =
        MapDuplicateStrategy.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
    if (strategy == null) {
        checker.report(symbol, "Unknown @DslMap duplicateKey strategy $name.")
        return null
    }
    if (strategy != MapDuplicateStrategy.Merge && annotation.type("merger")?.isUnit() == false) {
        checker.report(symbol, "@DslMap.merger requires duplicateKey = Merge.")
        return null
    }
    return strategy
}

private fun acceptsMapChild(
    valueType: KSType,
    valueTypeName: TypeName,
    child: ChildSpec,
): Boolean =
    valueTypeName.toString() == child.resultTypeName.toString() ||
        child.resultSupertype?.let { valueType.isAssignableFrom(it) } == true

private fun isChildBlockType(type: KSType, child: ChildSpec, checker: Checker): Boolean {
    val shape = checker.aliasTarget(type)
    if (
        !shape.isFunctionType ||
            shape.isSuspendFunctionType ||
            shape.isMarkedNullable ||
            shape.annotations.none { it.isMarker(EXTENSION_FUNCTION_TYPE) }
    ) {
        return false
    }
    val arguments = checker.expandAliases(type).arguments
    val receiverName =
        arguments
            .firstOrNull()
            ?.type
            ?.resolve()
            ?.let { checker.expandAliases(it) }
            ?.declaration
            ?.qualifiedName
            ?.asString()
    val returnType = arguments.getOrNull(1)?.type?.resolve()?.let { checker.expandAliases(it) }
    val expectedReceiver = child.blockReceiverTypeName.toString().substringBefore('<')
    return (receiverName == child.specTypeName.canonicalName || receiverName == expectedReceiver) &&
        returnType?.isUnit() == true
}

private fun isChildSpecValueType(valueType: KSType, child: ChildSpec): Boolean =
    !valueType.isMarkedNullable &&
        valueType.declaration.qualifiedName?.asString() == child.specTypeName.canonicalName

private fun resolveMapConverter(
    symbol: KSNode,
    description: String,
    converterType: KSType,
    child: ChildSpec,
    checker: Checker,
): FactoryContract? {
    val contract =
        checker.factory(symbol, "The $description converter", converterType) ?: return null
    val sourceName = contract.sourceType?.declaration?.qualifiedName?.asString()
    val acceptedSource =
        sourceName == child.resultType.canonicalName ||
            child.resultSupertype?.let { contract.sourceType?.isAssignableFrom(it) } == true ||
            child.resultTypeName.toString() ==
                contract.sourceType?.let { checker.typeNameOrNull(it)?.toString() }
    if (!acceptedSource) {
        checker.report(
            symbol,
            "The $description converter must accept ${child.resultType.canonicalName}.",
        )
        return null
    }
    return contract
}
