package top.ltfan.dslutilities.ksp

import com.google.devtools.ksp.getConstructors
import com.google.devtools.ksp.getVisibility
import com.google.devtools.ksp.isConstructor
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSTypeParameter
import com.google.devtools.ksp.symbol.Modifier
import com.google.devtools.ksp.symbol.Visibility
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.MUTABLE_LIST
import com.squareup.kotlinpoet.ParameterizedTypeName
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.UNIT
import com.squareup.kotlinpoet.ksp.toClassName

private class FactoryMatch(
    val factory: ElementFactory,
    val arguments: List<FactoryArgument>,
    val elementTypeName: TypeName,
    val elementType: KSType,
)

/** Resolves one `@DslList` function into a list storage model and its entry operation. */
internal fun DslProcessor.resolveListEntry(
    function: KSFunctionDeclaration,
    environment: Map<KSTypeParameter, KSType>,
    annotation: KSAnnotation,
    checker: Checker,
): ResolvedListFunction? {
    val functionName = function.simpleName.asString()
    val resultName = resultName(function, annotation, "@DslList", checker) ?: return null
    if (function.typeParameters.isNotEmpty()) {
        checker.report(
            function,
            "@DslList function $functionName must not declare type parameters.",
        )
        return null
    }
    if (function.getVisibility() == Visibility.PRIVATE) {
        checker.report(
            function,
            "@DslList function $functionName must be visible to generated code.",
        )
        return null
    }
    val returnType =
        function.returnType?.resolve()?.let {
            checker.expandAliases(checker.substituteType(it, environment))
        }
    if (returnType?.isError == true) {
        checker.reportUnresolved(
            function,
            "The return type of @DslList function $functionName is not resolvable yet.",
        )
        return null
    }
    if (returnType?.isUnit() != true) {
        checker.report(function, "@DslList function $functionName must return Unit.")
        return null
    }
    if (Modifier.SUSPEND in function.modifiers) {
        checker.report(function, "@DslList function $functionName must not be suspend.")
        return null
    }

    val callableParameters = mutableListOf<CallableParameter>()
    for (parameter in function.parameters) {
        val parameterName = parameter.name?.asString()
        if (parameterName == null) {
            checker.report(function, "A parameter of @DslList function $functionName has no name.")
            return null
        }
        val declared = parameter.type.resolve()
        if (declared.isError) {
            checker.reportUnresolved(
                function,
                "A parameter type of @DslList function $functionName is not resolvable yet.",
            )
            return null
        }
        val type = checker.substituteType(declared, environment)
        val typeName = checker.renderTypeName(parameter, type, declared) ?: return null
        callableParameters +=
            CallableParameter(
                name = parameterName,
                typeName = typeName,
                type = checker.expandAliases(type),
                hasDefault = parameter.hasDefault,
                isVararg = parameter.isVararg,
                isNoInline = parameter.isNoInline,
                isCrossInline = parameter.isCrossInline,
            )
    }
    val receiverType =
        function.extensionReceiver?.resolve()?.let {
            checker.expandAliases(checker.substituteType(it, environment))
        }
    val receiverTypeName =
        function.extensionReceiver?.let { reference ->
            val declared = reference.resolve()
            val substitution = checker.substituteType(declared, environment)
            checker.renderTypeName(reference, substitution, declared)
        }
    val contextParameters = checker.contextParameters(function, environment) ?: return null
    val callable =
        CallableModel(
            name = functionName,
            parameters = callableParameters,
            receiverTypeName = receiverTypeName,
            contextParameters = contextParameters,
            returnTypeName = UNIT,
            returnType = checker.resolver.builtIns.unitType,
            isInfix = Modifier.INFIX in function.modifiers,
            isOperator = Modifier.OPERATOR in function.modifiers,
            isSuspend = false,
            annotations = checker.declarationAnnotations(function),
        )

    val factoryType = annotation.type("elementFactory")?.takeUnless { it.isUnit() }
    val childType = annotation.type("child")?.takeUnless { it.isUnit() }
    if (factoryType != null && childType != null) {
        checker.report(
            function,
            "@DslList function $functionName cannot declare both child and elementFactory.",
        )
        return null
    }
    val generator: ListEntryGenerator
    val elementTypeName: TypeName
    val elementType: KSType
    when {
        factoryType != null -> {
            val match =
                resolveElementFactory(
                    function = function,
                    annotation = annotation,
                    factoryType = factoryType,
                    parameters = callableParameters,
                    receiverType = receiverType,
                    checker = checker,
                ) ?: return null
            generator = ListEntryGenerator.Create(match.factory, match.arguments)
            elementTypeName = match.elementTypeName
            elementType = checker.expandAliases(match.elementType)
        }

        childType != null -> {
            val childDeclaration =
                checker.expandAliases(childType).declaration as? KSClassDeclaration
            if (childDeclaration == null) {
                checker.report(
                    function,
                    "@DslList.child of $functionName must reference a DslBuilder interface.",
                )
                return null
            }
            val childTypeArguments =
                callableParameters.lastOrNull()?.let { parameter ->
                    checker.childBlockTypeArguments(parameter.type, childDeclaration)
                }
            val child = resolveChild(childDeclaration, checker, childTypeArguments) ?: return null
            val childModel =
                resolveChildEntry(
                    function = function,
                    annotation = annotation,
                    parameters = callableParameters,
                    receiverType = receiverType,
                    child = child,
                    checker = checker,
                ) ?: return null
            generator = childModel.generator
            elementTypeName = childModel.elementTypeName
            elementType = childModel.elementType
        }

        else -> {
            if (receiverType != null) {
                checker.report(
                    function,
                    "@DslList function $functionName uses an extension receiver and requires child or elementFactory.",
                )
                return null
            }
            if (callableParameters.size != 1 || callableParameters.single().isVararg) {
                checker.report(
                    function,
                    "@DslList function $functionName must take one non-vararg parameter, or declare child or elementFactory.",
                )
                return null
            }
            generator = ListEntryGenerator.Append(0)
            elementTypeName = callableParameters.single().typeName
            elementType = callableParameters.single().type
        }
    }

    val listType =
        checker.mutableListType(elementType)
            ?: run {
                checker.reportUnresolved(function, "MutableList is not resolvable yet.")
                return null
            }
    val property =
        ListProperty(
            name = resultName,
            typeName = MUTABLE_LIST.parameterizedBy(elementTypeName),
            type = listType,
            elementTypeName = elementTypeName,
            elementType = elementType,
            validator = null,
            hook = null,
            message = "",
            children = emptyList(),
            scopeName = "",
            declaredProperty = false,
        )
    property.entries += ListEntry(callable, generator)
    return ResolvedListFunction(resultName, property)
}

private class ChildEntryMatch(
    val generator: ListEntryGenerator.Child,
    val elementTypeName: TypeName,
    val elementType: KSType,
)

private fun resolveChildEntry(
    function: KSFunctionDeclaration,
    annotation: KSAnnotation,
    parameters: List<CallableParameter>,
    receiverType: KSType?,
    child: ChildSpec,
    checker: Checker,
): ChildEntryMatch? {
    val functionName = function.simpleName.asString()
    val blockIndex =
        parameters.indices.lastOrNull()?.takeIf { index ->
            val type = parameters[index].type
            val shape = checker.aliasTarget(type)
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
            val returnName =
                arguments.getOrNull(1)?.type?.resolve()?.let { checker.expandAliases(it) }
            val receiverMatches =
                receiverName == child.specTypeName.canonicalName ||
                    receiverName == child.blockReceiverTypeName.rawClassName()
            shape.isFunctionType &&
                !shape.isSuspendFunctionType &&
                !shape.isMarkedNullable &&
                shape.annotations.any { it.isMarker(EXTENSION_FUNCTION_TYPE) } &&
                receiverMatches &&
                returnName?.isUnit() == true
        }
    if (blockIndex == null) {
        checker.report(
            function,
            "The last parameter of @DslList function $functionName must be a block with ${child.specTypeName.simpleName} as receiver.",
        )
        return null
    }
    val callableByName = parameters.withIndex().associateBy { it.value.name }
    val used = mutableSetOf<Int>()
    val receiverParameter = annotation.string("receiverParameter").orEmpty()
    val bindings = mutableListOf<FactoryArgument>()
    var receiverUsed = false
    for (childParameter in child.callableParameters) {
        val match = callableByName[childParameter.name]
        if (match != null && checker.accepts(childParameter.type, match.value.type, function)) {
            bindings += FactoryArgument(childParameter.name, sourceIndex = match.index)
            used += match.index
            continue
        }
        if (receiverParameter.isNotEmpty() && childParameter.name == receiverParameter) {
            if (
                receiverType == null ||
                    !checker.accepts(childParameter.type, receiverType, function)
            ) {
                checker.report(
                    function,
                    "The receiver of @DslList function $functionName does not match child parameter ${childParameter.name}.",
                )
                return null
            }
            bindings += FactoryArgument(childParameter.name, fromReceiver = true)
            receiverUsed = true
            continue
        }
        if (childParameter.hasDefault || childParameter.defaultProvider != null) continue
        checker.report(
            function,
            "@DslList function $functionName must provide child parameter ${childParameter.name}.",
        )
        return null
    }
    for (index in parameters.indices) {
        if (index == blockIndex || index in used) continue
        checker.report(
            function,
            "Parameter ${parameters[index].name} of @DslList function $functionName is not consumed by child ${child.specTypeName.simpleName}.",
        )
        return null
    }
    if (receiverType != null && !receiverUsed) {
        checker.report(
            function,
            "The extension receiver of @DslList function $functionName is not mapped to a child parameter; set receiverParameter.",
        )
        return null
    }
    val converterContract =
        if (annotation.type("converter")?.isUnit() == false) {
            checker.factory(
                function,
                "The @DslList.converter of $functionName",
                annotation.type("converter"),
            ) ?: return null
        } else {
            null
        }
    if (converterContract != null) {
        val sourceName = converterContract.sourceType?.declaration?.qualifiedName?.asString()
        val accepted =
            sourceName == child.resultType.canonicalName ||
                (child.resultSupertype != null &&
                    converterContract.sourceType?.isAssignableFrom(child.resultSupertype) == true)
        if (!accepted) {
            checker.report(
                function,
                "The converter of @DslList function $functionName must accept ${child.resultType.canonicalName}.",
            )
            return null
        }
    }
    val elementTypeName =
        converterContract?.resultType?.let { checker.renderTypeName(function, it) }
            ?: child.resultTypeName
    val elementType =
        converterContract?.resultType ?: child.resultSupertype ?: checker.resolver.builtIns.anyType
    return ChildEntryMatch(
        ListEntryGenerator.Child(child, blockIndex, bindings, converterContract?.instantiation),
        elementTypeName,
        elementType,
    )
}

private fun resolveElementFactory(
    function: KSFunctionDeclaration,
    annotation: KSAnnotation,
    factoryType: KSType,
    parameters: List<CallableParameter>,
    receiverType: KSType?,
    checker: Checker,
): FactoryMatch? {
    val functionName = function.simpleName.asString()
    val resolved = checker.expandAliases(factoryType)
    if (resolved.isError) {
        checker.reportUnresolved(
            function,
            "The elementFactory of @DslList function $functionName is not resolvable yet.",
        )
        return null
    }
    val declaration = resolved.declaration as? KSClassDeclaration
    if (declaration == null) {
        checker.report(
            function,
            "The elementFactory of $functionName must reference a class or object.",
        )
        return null
    }
    if (declaration.typeParameters.isNotEmpty()) {
        checker.report(
            function,
            "The elementFactory of $functionName must not declare type parameters.",
        )
        return null
    }
    if (!checker.isVisible(declaration) || !checker.isAccessibleFromGeneratedCode(declaration)) {
        checker.report(
            function,
            "The elementFactory of $functionName is not visible from generated code.",
        )
        return null
    }
    val receiverParameter = annotation.string("receiverParameter").orEmpty()
    val candidates =
        if (declaration.classKind == ClassKind.OBJECT || declaration.isCompanionObject) {
            declaration.declarations
                .filterIsInstance<KSFunctionDeclaration>()
                .filter { it.simpleName.asString() in setOf("create", "invoke") }
                .filter {
                    it.getVisibility() != Visibility.PRIVATE &&
                        it.getVisibility() != Visibility.PROTECTED
                }
                .toList()
        } else {
            declaration
                .getConstructors()
                .filter {
                    it.getVisibility() != Visibility.PRIVATE &&
                        it.getVisibility() != Visibility.PROTECTED
                }
                .toList()
        }
    if (candidates.isEmpty()) {
        checker.report(
            function,
            "The elementFactory of $functionName has no accessible constructor or factory function.",
        )
        return null
    }
    for (candidate in candidates) {
        val match =
            matchFactoryCandidate(
                function = function,
                declaration = declaration,
                candidate = candidate,
                parameters = parameters,
                receiverType = receiverType,
                receiverParameter = receiverParameter,
                checker = checker,
            )
        if (match != null) return match
    }
    checker.report(
        function,
        "The elementFactory of $functionName has no constructor or factory function matching its parameters.",
    )
    return null
}

private fun matchFactoryCandidate(
    function: KSFunctionDeclaration,
    declaration: KSClassDeclaration,
    candidate: KSFunctionDeclaration,
    parameters: List<CallableParameter>,
    receiverType: KSType?,
    receiverParameter: String,
    checker: Checker,
): FactoryMatch? {
    val isConstructor = candidate.isConstructor()
    val factoryParameters = candidate.parameters
    val byName = parameters.withIndex().associateBy { it.value.name }
    val used = mutableSetOf<Int>()
    val bindings = mutableListOf<FactoryArgument>()
    var receiverUsed = false
    for (factoryParameter in factoryParameters) {
        val parameterName = factoryParameter.name?.asString() ?: return null
        val declaredType = factoryParameter.type.resolve()
        val factoryParameterType = checker.substituteType(declaredType, emptyMap())
        val matching = byName[parameterName]
        if (
            matching != null && checker.accepts(factoryParameterType, matching.value.type, function)
        ) {
            bindings += FactoryArgument(parameterName, sourceIndex = matching.index)
            used += matching.index
            continue
        }
        if (receiverType != null && parameterName == receiverParameter) {
            if (!checker.accepts(factoryParameterType, receiverType, function)) return null
            bindings += FactoryArgument(parameterName, fromReceiver = true)
            receiverUsed = true
            continue
        }
        if (
            receiverType != null &&
                receiverParameter.isEmpty() &&
                matching == null &&
                checker.accepts(factoryParameterType, receiverType, function)
        ) {
            bindings += FactoryArgument(parameterName, fromReceiver = true)
            receiverUsed = true
            continue
        }
        if (factoryParameter.hasDefault) continue
        return null
    }
    if (used.size != parameters.size) return null
    if (receiverType != null) {
        if (receiverParameter.isNotEmpty() && !receiverUsed) return null
        if (receiverParameter.isEmpty() && !receiverUsed) return null
    } else if (receiverParameter.isNotEmpty()) {
        return null
    }
    val elementType =
        if (isConstructor) {
            declaration.asType(emptyList())
        } else {
            candidate.returnType?.resolve()?.let { checker.expandAliases(it) } ?: return null
        }
    if (elementType.isError || elementType.isUnit()) return null
    val elementTypeName =
        if (isConstructor) {
            declaration.toClassName()
        } else {
            checker.renderTypeName(function, elementType) ?: return null
        }
    val factory =
        ElementFactory(
            target = declaration.toClassName(),
            callableName = if (isConstructor) null else candidate.simpleName.asString(),
        )
    return FactoryMatch(factory, bindings, elementTypeName, elementType)
}

private fun TypeName.rawClassName(): String =
    when (this) {
        is ParameterizedTypeName -> rawType.canonicalName
        is ClassName -> canonicalName
        else -> toString()
    }
