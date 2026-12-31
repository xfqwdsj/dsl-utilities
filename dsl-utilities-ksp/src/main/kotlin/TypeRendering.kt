package top.ltfan.dslutilities.ksp

import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSCallableReference
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSNode
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSTypeAlias
import com.google.devtools.ksp.symbol.KSTypeParameter
import com.google.devtools.ksp.symbol.KSTypeReference
import com.google.devtools.ksp.symbol.KSValueParameter
import com.google.devtools.ksp.symbol.Variance
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.ExperimentalKotlinPoetApi
import com.squareup.kotlinpoet.LIST
import com.squareup.kotlinpoet.LambdaTypeName
import com.squareup.kotlinpoet.MAP
import com.squareup.kotlinpoet.MUTABLE_LIST
import com.squareup.kotlinpoet.MUTABLE_MAP
import com.squareup.kotlinpoet.MUTABLE_SET
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.SET
import com.squareup.kotlinpoet.STAR
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeVariableName
import com.squareup.kotlinpoet.WildcardTypeName
import com.squareup.kotlinpoet.ksp.toClassName
import com.squareup.kotlinpoet.ksp.toTypeName
import com.squareup.kotlinpoet.ksp.toTypeVariableName

/** Returns the immutable list type generated for a list result property. */
internal fun Checker.immutableListType(elementType: KSType): KSType? {
    val declaration =
        resolver.getClassDeclarationByName(
            resolver.getKSNameFromString(LIST.canonicalName),
        ) ?: return null
    val argument =
        resolver.getTypeArgument(
            resolver.createKSTypeReferenceFromKSType(expandAliases(elementType)),
            Variance.INVARIANT,
        )
    return declaration.asType(listOf(argument))
}

internal fun Checker.mutableListType(elementType: KSType): KSType? =
    parameterizedKSType(MUTABLE_LIST, listOf(elementType))

internal fun Checker.immutableMapType(keyType: KSType, valueType: KSType): KSType? =
    parameterizedKSType(MAP, listOf(keyType, valueType))

internal fun Checker.mutableMapType(keyType: KSType, valueType: KSType): KSType? =
    parameterizedKSType(MUTABLE_MAP, listOf(keyType, valueType))

internal fun Checker.immutableSetType(elementType: KSType): KSType? =
    parameterizedKSType(SET, listOf(elementType))

internal fun Checker.mutableSetType(elementType: KSType): KSType? =
    parameterizedKSType(MUTABLE_SET, listOf(elementType))

private fun Checker.parameterizedKSType(
    className: ClassName,
    arguments: List<KSType>,
): KSType? {
    val declaration =
        resolver.getClassDeclarationByName(
            resolver.getKSNameFromString(className.canonicalName),
        ) ?: return null
    val typeArguments = arguments.map { argument ->
        resolver.getTypeArgument(
            resolver.createKSTypeReferenceFromKSType(expandAliases(argument)),
            Variance.INVARIANT,
        )
    }
    return declaration.asType(typeArguments)
}

/** Renders the declaration-site type parameters of [declaration] as invariant generated names. */
internal fun typeVariables(declaration: KSClassDeclaration): List<TypeVariableName> =
    declaration.typeParameters.map { parameter ->
        val rendered = parameter.toTypeVariableName()
        TypeVariableName(parameter.name.asString(), *rendered.bounds.toTypedArray())
    }

/** Applies [arguments] to a generated class name when the specification is generic. */
internal fun ClassName.withTypeArguments(arguments: List<TypeName>): TypeName =
    if (arguments.isEmpty()) this else parameterizedBy(arguments)

/**
 * Returns an overload key of the function name, its context inputs, extension receiver and value
 * types, after applying the declaring type's generic environment.
 */
internal fun Checker.functionSignature(
    function: KSFunctionDeclaration,
    environment: Map<KSTypeParameter, KSType>,
): String {
    val contexts =
        function.contextParameters.joinToString(",") { parameter ->
            val type = substituteType(parameter.type.resolve(), environment)
            typeNameOrNull(type)?.toString() ?: type.toString()
        }
    val parameters =
        function.parameters.joinToString(",") { parameter ->
            val type = substituteType(parameter.type.resolve(), environment)
            typeNameOrNull(type)?.toString() ?: type.toString()
        }
    val receiver =
        function.extensionReceiver
            ?.let { reference ->
                val type = substituteType(reference.resolve(), environment)
                typeNameOrNull(type)?.toString() ?: type.toString()
            }
            .orEmpty()
    return "${function.simpleName.asString()}($contexts|$receiver|$parameters)"
}

/**
 * Renders a type as a KotlinPoet [TypeName]. The type must already carry the perspective of the
 * analyzed class, which `Checker.substituteType` provides for members inherited from generic bases.
 */
internal fun Checker.renderTypeName(symbol: KSNode, type: KSType): TypeName? =
    renderTypeName(symbol, type, null)

/**
 * Renders [type] and carries the type-use annotations of [annotationsFrom] onto the positions it
 * substantiates. An alias target can annotate a type parameter usage, and substitution replaces
 * that usage without its annotations, so the unsubstituted type supplies them while rendering.
 */
internal fun Checker.renderTypeName(
    symbol: KSNode,
    type: KSType,
    annotationsFrom: KSType?,
    source: KSTypeReference? =
        when (symbol) {
            is KSPropertyDeclaration -> symbol.type
            is KSValueParameter -> symbol.type
            is KSTypeReference -> symbol
            else -> null
        },
): TypeName? {
    val chain = aliasChain(type)
    val resolved = chain.expanded(type)
    if (resolved.isError) {
        reportUnresolved(symbol, "The type of ${symbolDescription(symbol)} is not resolvable yet.")
        return null
    }
    return try {
        // Substituting a declared type can drop the function-type
        // receiver marker, so the declaration-site type supplies the
        // shape whenever it describes the same classifier.
        val shape =
            if (
                annotationsFrom != null &&
                    annotationsFrom.declaration.qualifiedName?.asString() ==
                        resolved.declaration.qualifiedName?.asString()
            ) {
                aliasTarget(annotationsFrom)
            } else {
                aliasTarget(type)
            }
        val keptAlias = resolved.declaration is KSTypeAlias
        // Annotations on a link of the alias chain cannot be recovered by
        // expansion, so such a type is rendered by the outermost alias
        // name: the alias declaration keeps them and the type is
        // identical.
        val renderByName =
            keptAlias || (type.declaration is KSTypeAlias && hasUnrecoverableAliasAnnotations(type))
        val aliasUsage = if (keptAlias) resolved else type
        if (
            !isDeclarationVisible(resolved) ||
                !isDeclarationVisible(shape) ||
                (renderByName && !isDeclarationVisible(aliasUsage))
        ) {
            val hidden = if (renderByName) aliasUsage else resolved
            report(
                symbol,
                "The type ${typeNameOrNull(hidden) ?: hidden} of ${symbolDescription(symbol)} is not visible from generated code.",
            )
            return null
        }
        // A by-name alias is rendered through its declaration, which
        // already carries the target annotations, so merging the expanded
        // type would duplicate them.
        val annotationSources =
            when {
                !renderByName -> listOfNotNull(type, resolved, shape, annotationsFrom)
                keptAlias -> listOfNotNull(type, resolved, annotationsFrom)
                else -> listOfNotNull(type, annotationsFrom)
            }
        if (!annotationSources.all { areTypeAnnotationsVisible(it) }) {
            report(
                symbol,
                "A type-use annotation of ${symbolDescription(symbol)} or one of its arguments is not visible from generated code.",
            )
            return null
        }
        val isFunction = shape.isFunctionType || shape.isSuspendFunctionType
        // A kept alias is the result of an unbound star projection
        // anywhere in the chain, so it cannot be rendered as a function
        // type even when its own arguments carry no star.
        val hasUnboundProjection = resolved.hasUnboundProjection()
        when {
            isFunction && hasUnboundProjection -> {
                report(
                    symbol,
                    "The type of ${symbolDescription(symbol)} has a star-projected type argument, which is not supported.",
                )
                null
            }

            renderByName -> {
                // An alias whose target is nullable is nullable by name
                // already; repeating the marker makes the generated file
                // warn about redundant nullability.
                val rendered =
                    classifierTypeName(symbol, aliasUsage, aliasUsage, null, source) ?: return null
                val renderedAlias =
                    if (aliasTargetsNullable(type)) {
                        rendered.copy(nullable = false)
                    } else {
                        rendered
                    }
                renderedAlias.annotated(annotationSources, ignoreExtensionMarker = isFunction)
            }

            else -> {
                val targetSource = chain.targetReference ?: source
                val rendered =
                    if (isFunction) {
                        lambdaTypeName(
                            symbol,
                            resolved,
                            shape,
                            annotationsFrom,
                            targetSource,
                        ) ?: return null
                    } else {
                        classifierTypeName(
                            symbol,
                            resolved,
                            shape,
                            annotationsFrom,
                            targetSource,
                        ) ?: return null
                    }
                rendered.annotated(annotationSources, ignoreExtensionMarker = isFunction)
            }
        }
    } catch (exception: Exception) {
        val detail = exception.message ?: exception::class.simpleName
        report(symbol, "The type of ${symbolDescription(symbol)} is unsupported: $detail")
        null
    }
}

internal fun hasRenderableAnnotations(type: KSType): Boolean =
    type.annotations.any { !isIgnoredTypeAnnotation(it.annotationType.resolve().declaration) }

/** Renders each classifier argument with the annotations carried through substitution. */
internal fun Checker.classifierTypeName(
    symbol: KSNode,
    type: KSType,
    shape: KSType,
    annotationsFrom: KSType?,
    source: KSTypeReference?,
): TypeName? {
    val declared = type.toTypeName()
    val parameterized = declared as? ParameterizedTypeName ?: return declared
    val carried = carriedArguments(annotationsFrom, type).ifEmpty { carriedArguments(shape, type) }
    val arguments =
        type.arguments.mapIndexed { index, argument ->
            val reference = argument.type ?: return@mapIndexed STAR
            val argumentName =
                renderTypeName(
                    symbol,
                    reference.resolve(),
                    carried.getOrNull(index),
                    source?.element?.typeArguments?.getOrNull(index)?.type ?: reference,
                ) ?: return@mapIndexed STAR
            when (argument.variance) {
                Variance.COVARIANT -> WildcardTypeName.producerOf(argumentName)
                Variance.CONTRAVARIANT -> WildcardTypeName.consumerOf(argumentName)
                Variance.STAR -> STAR
                Variance.INVARIANT -> argumentName
            }
        }
    val rendered =
        innerClassTypeName(
            symbol,
            type.declaration as? KSClassDeclaration,
            parameterized,
            arguments,
        ) ?: return null
    return rendered.copy(nullable = declared.isNullable)
}

/**
 * Returns [parameterized] with [arguments] applied. An inner class of a generic class renders with
 * its enclosing type qualifiers, and KSP lists a type's own arguments first and the enclosing
 * class's arguments after them, so the parameterized class name is rebuilt from the enclosing
 * declarations. Reports and returns `null` when the arguments do not line up with that chain.
 */
private fun Checker.innerClassTypeName(
    symbol: KSNode,
    declaration: KSClassDeclaration?,
    parameterized: ParameterizedTypeName,
    arguments: List<TypeName>,
): TypeName? {
    if (declaration == null || arguments.size <= declaration.typeParameters.size) {
        return parameterized.copy(
            annotations = emptyList(),
            tags = emptyMap(),
            typeArguments = arguments,
        )
    }
    val enclosing =
        generateSequence(declaration) { it.parentDeclaration as? KSClassDeclaration }.toList()
    val counts = enclosing.map { it.typeParameters.size }
    if (counts.size == 1 || counts.sum() != arguments.size) {
        report(
            symbol,
            "The type of ${symbolDescription(symbol)} is unsupported: its enclosing type arguments cannot be reconstructed.",
        )
        return null
    }
    var index = 0
    val slices = counts.map { count ->
        arguments.subList(index, index + count).also { index += count }
    }
    val base = slices.indexOfLast { it.isNotEmpty() }
    var current: TypeName = enclosing[base].toClassName().parameterizedBy(slices[base])
    for (level in base - 1 downTo 0) {
        current =
            (current as ParameterizedTypeName).nestedClass(
                enclosing[level].simpleName.asString(),
                slices[level],
            )
    }
    return current
}

/**
 * Returns the argument types of [source] when it has the same classifier and arity as [target], so
 * annotations can be carried positionally.
 */
internal fun carriedArguments(source: KSType?, target: KSType): List<KSType?> {
    if (source == null) return emptyList()
    if (
        source.declaration.qualifiedName?.asString() != target.declaration.qualifiedName?.asString()
    ) {
        return emptyList()
    }
    if (source.arguments.size != target.arguments.size) return emptyList()
    return source.arguments.map { it.type?.resolve() }
}

/**
 * Returns `true` when every declaration referenced by [type] is visible from the generated file.
 * Type aliases are transparent, so a private alias can appear in a public DSL while the generated
 * code cannot reference its name; the caller passes the expanded type, so an alias that expands to
 * a visible type stays valid.
 */
internal fun Checker.isDeclarationVisible(type: KSType): Boolean {
    return isVisible(type.declaration) &&
        type.arguments.all { argument ->
            argument.type?.resolve()?.let { isDeclarationVisible(it) } != false
        }
}

/**
 * Returns `true` when every rendered type-use annotation of [type] is visible from the generated
 * file. Annotations are copied verbatim, so a private annotation class cannot be emitted even when
 * the annotated type itself is public. Only the annotations of [type] itself are checked here; its
 * parts are rendered through [renderTypeName] and checked there.
 */
internal fun Checker.areTypeAnnotationsVisible(type: KSType): Boolean {
    for (annotation in type.annotations) {
        val declaration = annotation.annotationType.resolve().declaration
        if (isIgnoredTypeAnnotation(declaration)) continue
        if (!isVisible(declaration)) return false
        if (!areAnnotationArgumentsVisible(annotation)) return false
    }
    return true
}

/**
 * Returns `true` when every declaration referenced by an annotation argument is visible from the
 * generated file. Enum constants and `::class` arguments are copied verbatim.
 */
internal fun Checker.areAnnotationArgumentsVisible(annotation: KSAnnotation): Boolean =
    annotation.arguments.all { argument -> isAnnotationValueVisible(argument.value) }

internal fun Checker.isAnnotationValueVisible(value: Any?): Boolean =
    when (value) {
        is KSType -> isDeclarationVisible(value) && areTypeAnnotationsVisible(value)
        is KSDeclaration -> isVisible(value)
        is KSAnnotation ->
            isDeclarationVisible(value.annotationType.resolve()) &&
                areAnnotationArgumentsVisible(value)

        is List<*> -> value.all { isAnnotationValueVisible(it) }
        is Array<*> -> value.all { isAnnotationValueVisible(it) }
        else -> true
    }

/** Returns `true` when [declaration] and its parents can be referenced from the generated file. */
internal fun Checker.isVisible(declaration: KSDeclaration): Boolean {
    var current: KSDeclaration? = declaration
    while (current != null) {
        if (!isAccessibleFromGeneratedCode(current)) return false
        current = current.parentDeclaration
    }
    return true
}

/**
 * Renders a function type with its context inputs, suspend modifier, receiver and nullability; a
 * parameter keeps the name carried by the compiler's `ParameterName` marker when substitution
 * preserves it, and stays unnamed otherwise. [shape] is the alias-resolved type that carries the
 * receiver and suspend markers dropped by substitution.
 */
@OptIn(ExperimentalKotlinPoetApi::class)
internal fun Checker.lambdaTypeName(
    symbol: KSNode,
    type: KSType,
    shape: KSType,
    annotationsFrom: KSType?,
    source: KSTypeReference?,
): TypeName? {
    val arguments = type.arguments
    val carried = carriedArguments(annotationsFrom, type).ifEmpty { carriedArguments(shape, type) }
    val isExtension = shape.annotations.any { it.isMarker(EXTENSION_FUNCTION_TYPE) }
    // KSP flattens context inputs before the extension receiver and value parameters.
    // The source reference still lists just the declared value parameters.
    val callable = source?.element as? KSCallableReference
    val receiverCount = if (isExtension) 1 else 0
    val contextCount =
        if (callable == null) 0
        else arguments.size - callable.functionParameters.size - receiverCount - 1
    val valueStart = contextCount + receiverCount
    fun renderArgument(index: Int): TypeName? {
        val reference = arguments[index].type ?: return null
        val declared = callable?.typeArguments?.getOrNull(index)?.type
        return renderTypeName(
            symbol,
            reference.resolve(),
            carried.getOrNull(index),
            declared ?: reference,
        )
    }
    val contexts = List(contextCount) { renderArgument(it) ?: return null }
    val receiver = if (isExtension) renderArgument(contextCount) ?: return null else null
    if (receiver is LambdaTypeName && !receiver.isAnnotated && !receiver.isNullable) {
        // KotlinPoet only parenthesizes an annotated or nullable
        // lambda receiver.
        report(
            symbol,
            "The type of ${symbolDescription(symbol)} is unsupported: a function type whose receiver is a function type cannot be rendered.",
        )
        return null
    }
    val valueArguments = arguments.drop(valueStart)
    val parameters =
        valueArguments.dropLast(1).mapIndexed { index, argument ->
            val argumentType = argument.type?.resolve()
            val typeName = renderArgument(valueStart + index) ?: return null
            val name =
                argumentType
                    ?.annotations
                    ?.firstOrNull { it.isMarker(PARAMETER_NAME) }
                    ?.arguments
                    ?.firstOrNull()
                    ?.value as? String
            if (name == null) ParameterSpec.unnamed(typeName)
            else ParameterSpec.builder(name, typeName).build()
        }
    val returnType = renderArgument(arguments.lastIndex) ?: return null
    return LambdaTypeName.get(
            receiver = receiver,
            parameters = parameters,
            returnType = returnType,
            contextParameters = contexts,
        )
        .copy(nullable = type.isMarkedNullable, suspending = shape.isSuspendFunctionType)
}

/**
 * Renders a type for a diagnostic message without reporting failures; the message accompanies an
 * already-reported problem.
 */
internal fun Checker.typeNameOrNull(type: KSType): TypeName? =
    try {
        val resolved = expandAliases(type)
        if (resolved.isError) null else resolved.toTypeName()
    } catch (_: Exception) {
        null
    }

/**
 * Returns a key for the erasure of [type], used to detect generated overloads that clash once type
 * arguments and nullability are dropped. A type without a qualified name falls back to its rendered
 * form, since there is no declaration name to compare.
 */
internal fun Checker.erasureKey(type: KSType): String =
    expandAliases(type).makeNotNullable().declaration.qualifiedName?.asString()
        ?: type.toString().substringBefore('<').removeSuffix("?")

internal fun Checker.ownerIsSubtypeOf(
    candidate: KSDeclaration,
    other: KSDeclaration,
    symbol: KSNode,
): Boolean {
    val candidateOwner = candidate.parentDeclaration as? KSClassDeclaration ?: return false
    val otherOwner = other.parentDeclaration as? KSClassDeclaration ?: return false
    val otherName = otherOwner.qualifiedName?.asString() ?: return false
    return candidateOwner.qualifiedName?.asString() != otherName &&
        findSuperTypeArguments(candidateOwner, symbol, otherName) != null
}

internal fun Checker.accepts(expected: KSType, provided: KSType, symbol: KSNode): Boolean {
    val resolvedExpected = expandAliases(expected)
    val resolvedProvided = expandAliases(provided)
    if (resolvedExpected.isAssignableFrom(resolvedProvided)) return true
    if (resolvedExpected.arguments.isNotEmpty() || resolvedProvided.arguments.isNotEmpty())
        return false
    val expectedName = resolvedExpected.declaration.qualifiedName?.asString() ?: return false
    val providedDeclaration = resolvedProvided.declaration as? KSClassDeclaration ?: return false
    return findSuperTypeArguments(providedDeclaration, symbol, expectedName) != null
}

/**
 * Returns `true` when both types denote the same Kotlin type, which is what makes two declarations
 * conflicting overloads. Alias usage does not affect identity and neither do type-use annotations.
 */
internal fun Checker.sameType(first: KSType?, second: KSType?): Boolean {
    if (first == null || second == null) return first == null && second == null
    val resolvedFirst = expandAliases(first)
    val resolvedSecond = expandAliases(second)
    return !resolvedFirst.isError &&
        !resolvedSecond.isError &&
        resolvedFirst.isAssignableFrom(resolvedSecond) &&
        resolvedSecond.isAssignableFrom(resolvedFirst)
}
