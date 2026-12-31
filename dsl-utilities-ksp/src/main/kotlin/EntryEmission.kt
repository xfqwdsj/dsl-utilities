package top.ltfan.dslutilities.ksp

import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.COLLECTION
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.ExperimentalKotlinPoetApi
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.LambdaTypeName
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeVariableName
import com.squareup.kotlinpoet.UNIT
import com.squareup.kotlinpoet.joinToCode

/** Builds the generated override for one list entry declared on a DSL interface. */
@OptIn(ExperimentalKotlinPoetApi::class)
internal fun ListEntry.overrideFunction(
    property: ListProperty,
    context: FileContext,
    builderTypeName: ClassName? = null,
): FunSpec {
    val callable = callable
    val body = CodeBlock.builder()
    val scope = context.scope()
    callable.parameters.forEach { scope.register(it.name) }

    fun argumentSource(argument: FactoryArgument): CodeBlock {
        if (argument.fromReceiver) return CodeBlock.of("this")
        val index = requireNotNull(argument.sourceIndex)
        return CodeBlock.of("%N", callable.parameters[index].name)
    }
    val fieldTarget =
        if (callable.receiverTypeName != null && builderTypeName != null) {
            CodeBlock.of("this@%N.%N", builderTypeName.simpleName, property.nameField())
        } else {
            CodeBlock.of("this.%N", property.nameField())
        }

    when (val mode = generator) {
        is ListEntryGenerator.Append -> {
            body.addStatement(
                "%L.add(%N)",
                fieldTarget,
                callable.parameters[mode.parameterIndex].name,
            )
        }

        is ListEntryGenerator.Create -> {
            val element = mode.factory.callExpression(mode.arguments, ::argumentSource, context)
            body.addStatement("%L.add(%L)", fieldTarget, element)
        }

        is ListEntryGenerator.Child -> {
            val childBuilder = scope.newName(CHILD_BUILDER_LOCAL)
            val childBuilderType = mode.child.builderTypeName
            val arguments =
                mode.arguments.joinToCode(", ") { argument ->
                    CodeBlock.of("%N = %L", argument.parameterName, argumentSource(argument))
                }
            body.addStatement(
                "val %N = %L(%L)",
                childBuilder,
                context.type(childBuilderType),
                arguments,
            )
            mode.blockParameterIndex?.let { index ->
                body.addStatement(
                    "%N.invoke(%N)",
                    callable.parameters[index].name,
                    childBuilder,
                )
            }
            if (mode.converter == null) {
                body.addStatement(
                    "%L.add(%N.$BUILD_FUNCTION())",
                    fieldTarget,
                    childBuilder,
                )
            } else {
                val childResult = scope.newName("childResult")
                body.addStatement(
                    "val %N = %N.$BUILD_FUNCTION()",
                    childResult,
                    childBuilder,
                )
                body.addStatement(
                    "%L.add(%L.create(%N))",
                    fieldTarget,
                    mode.converter.code(context),
                    childResult,
                )
            }
        }
    }

    return FunSpec.builder(callable.name)
        .addModifiers(KModifier.OVERRIDE)
        .apply {
            callable.receiverTypeName?.let(::receiver)
            if (callable.isInfix) addModifiers(KModifier.INFIX)
            if (callable.isOperator) addModifiers(KModifier.OPERATOR)
            if (callable.isSuspend) addModifiers(KModifier.SUSPEND)
            addAnnotations(callable.annotations)
            contextParameters(callable.contextParameters)
            for (parameter in callable.parameters) {
                addParameter(
                    parameterSpec(parameter, default = false, context = context, inline = false),
                )
            }
            callable.returnTypeName?.takeUnless { it == UNIT }?.let(::returns)
            addCode(body.build())
        }
        .build()
}

/** Creates a function parameter from a resolved source parameter. */
internal fun parameterSpec(
    parameter: CallableParameter,
    default: Boolean,
    context: FileContext,
    inline: Boolean = false,
): ParameterSpec {
    val spec = ParameterSpec.builder(parameter.name, parameter.typeName)
    if (parameter.isVararg) spec.addModifiers(KModifier.VARARG)
    if (!default && parameter.isNoInline) spec.addModifiers(KModifier.NOINLINE)
    if (!default && parameter.isCrossInline) spec.addModifiers(KModifier.CROSSINLINE)
    if (inline && (parameter.type.isFunctionType || parameter.type.isSuspendFunctionType)) {
        spec.addModifiers(KModifier.NOINLINE)
    }
    if (default) {
        parameter.defaultProvider?.let { spec.defaultValue("%L.provide()", it.code(context)) }
        parameter.defaultValue?.let { spec.defaultValue(it) }
    }
    return spec.build()
}

/** Creates a call expression for a constructor or object factory. */
private fun ElementFactory.callExpression(
    arguments: List<FactoryArgument>,
    argumentSource: (FactoryArgument) -> CodeBlock,
    context: FileContext,
): CodeBlock {
    val type: TypeName =
        if (typeArguments.isEmpty()) target else target.parameterizedBy(typeArguments)
    val renderedArguments =
        arguments.joinToCode(", ") { argument ->
            CodeBlock.of("%N = %L", argument.parameterName, argumentSource(argument))
        }
    val renderedType = context.type(type)
    return if (callableName == null) {
        CodeBlock.of("%L(%L)", renderedType, renderedArguments)
    } else {
        CodeBlock.of("%L.%N(%L)", renderedType, callableName, renderedArguments)
    }
}

/** Builds the top-level and named-scope entry functions for list children and additions. */
internal fun emitElementFunctions(
    receiverTypeName: TypeName,
    visibility: KModifier,
    listProperties: List<ListProperty>,
    context: FileContext,
    inline: Boolean = true,
    typeVariables: List<TypeVariableName> = emptyList(),
    memberOwnerType: TypeName? = null,
): ElementFunctions {
    val functions = mutableListOf<FunSpec>()
    val shorthands = mutableListOf<PropertySpec>()

    for (property in listProperties) {
        val scopeType = property.scopeTypeName
        val scopeReceiver = scopeType ?: receiverTypeName
        if (scopeType != null) {
            val scopedReceiver = scopeType.withTypeArguments(typeVariables)
            functions +=
                FunSpec.builder(property.scopeName)
                    .addModifiers(
                        visibility,
                        *listOfNotNull(KModifier.INLINE.takeIf { inline }).toTypedArray(),
                    )
                    .addTypeVariables(typeVariables)
                    .receiver(receiverTypeName)
                    .addParameter(
                        BLOCK_PARAMETER,
                        LambdaTypeName.get(receiver = scopedReceiver, returnType = UNIT),
                    )
                    .addStatement(
                        "%L(%L.%N).%N()",
                        context.type(scopedReceiver),
                        memberReceiver(memberOwnerType, context),
                        property.name,
                        BLOCK_PARAMETER,
                    )
                    .build()
        }

        for (child in property.children) {
            val childVisibility =
                restrictiveVisibility(
                    listOf(visibility, child.builderVisibility, child.resultVisibility),
                )
            functions +=
                emitListChildFunction(
                    property = property,
                    child = child,
                    receiver = scopeReceiver,
                    visibility = childVisibility,
                    context = context,
                    inline = inline,
                    typeVariables = typeVariables,
                    memberOwnerType = memberOwnerType,
                )
            if (
                typeVariables.isEmpty() &&
                    !child.requiresConfiguration &&
                    child.callableParameters.all {
                        it.defaultValue != null || it.defaultProvider != null
                    }
            ) {
                shorthands +=
                    PropertySpec.builder(child.elementName, UNIT)
                        .addModifiers(childVisibility)
                        .receiver(scopeReceiver)
                        .getter(
                            FunSpec.getterBuilder()
                                .apply {
                                    if (inline) addModifiers(KModifier.INLINE)
                                    addStatement("%N()", child.elementName)
                                }
                                .build(),
                        )
                        .build()
            }
        }
        functions +=
            emitListPropertyAdditions(
                property = property,
                receiver = receiverTypeName,
                visibility = visibility,
                context = context,
                typeVariables = typeVariables,
                memberOwnerType = memberOwnerType,
            )
    }
    return ElementFunctions(functions, shorthands)
}

private fun emitListPropertyAdditions(
    property: ListProperty,
    receiver: TypeName,
    visibility: KModifier,
    context: FileContext,
    typeVariables: List<TypeVariableName> = emptyList(),
    memberOwnerType: TypeName? = null,
): List<FunSpec> {
    if (property.additions.isEmpty()) return emptyList()
    val name = property.additionName.ifEmpty { property.name }
    val functions = mutableListOf<FunSpec>()
    fun builder(): FunSpec.Builder =
        FunSpec.builder(name)
            .addModifiers(visibility)
            .addTypeVariables(typeVariables)
            .receiver(receiver)

    for (addition in property.additions) {
        when (addition) {
            ListAddition.Element -> {
                functions +=
                    builder()
                        .addParameter(elementParameter(property))
                        .addStatement(
                            "%L.%N.add(%N)",
                            memberReceiver(memberOwnerType, context),
                            property.name,
                            ELEMENT,
                        )
                        .build()
            }

            ListAddition.Collection -> {
                functions +=
                    builder()
                        .addParameter(
                            "elements",
                            COLLECTION.parameterizedBy(property.elementTypeName),
                        )
                        .addStatement(
                            "%L.%N.addAll(elements)",
                            memberReceiver(memberOwnerType, context),
                            property.name,
                        )
                        .build()
            }

            ListAddition.Vararg -> {
                functions +=
                    builder()
                        .addParameter(
                            ParameterSpec.builder("elements", property.elementTypeName)
                                .addModifiers(KModifier.VARARG)
                                .build(),
                        )
                        .addStatement(
                            "%L.%N.addAll(elements)",
                            memberReceiver(memberOwnerType, context),
                            property.name,
                        )
                        .build()
            }

            ListAddition.Constructor -> {
                for (constructor in property.constructorAdditions) {
                    if (
                        constructor.parameters.size == 1 &&
                            property.elementType.isAssignableFrom(
                                constructor.parameters.single().type,
                            )
                    ) {
                        continue
                    }
                    val arguments =
                        constructor.parameters.joinToCode(", ") { parameter ->
                            CodeBlock.of("%N = %N", parameter.name, parameter.name)
                        }
                    functions +=
                        builder()
                            .apply {
                                for (parameter in constructor.parameters) {
                                    addParameter(
                                        parameterSpec(
                                            parameter = parameter,
                                            default = false,
                                            context = context,
                                        ),
                                    )
                                }
                            }
                            .addStatement(
                                "%L.%N.add(%L(%L))",
                                memberReceiver(memberOwnerType, context),
                                property.name,
                                context.type(property.elementTypeName),
                                arguments,
                            )
                            .build()
                }
            }
        }
    }
    return functions
}

private fun elementParameter(property: ListProperty): ParameterSpec =
    ParameterSpec.builder(ELEMENT, property.elementTypeName).build()

private fun emitListChildFunction(
    property: ListProperty,
    child: ChildSpec,
    receiver: TypeName,
    visibility: KModifier,
    context: FileContext,
    inline: Boolean,
    typeVariables: List<TypeVariableName> = emptyList(),
    memberOwnerType: TypeName? = null,
): FunSpec {
    val scope = context.scope()
    child.callableParameters.forEach { scope.register(it.name) }
    val blockName = scope.newName(BLOCK_PARAMETER)
    val childBuilder = scope.newName(CHILD_BUILDER_LOCAL)
    val childBuilderType = child.builderTypeName
    val arguments =
        child.callableParameters.joinToCode(", ") { parameter ->
            CodeBlock.of("%N = %N", parameter.name, parameter.name)
        }
    val targetList =
        if (property.scopeTypeName != null) CodeBlock.of("this.elements")
        else CodeBlock.of("%L.%N", memberReceiver(memberOwnerType, context), property.name)
    return FunSpec.builder(child.elementName)
        .addModifiers(visibility)
        .addTypeVariables(typeVariables)
        .apply { if (inline) addModifiers(KModifier.INLINE) }
        .receiver(receiver)
        .apply {
            for (parameter in child.callableParameters) {
                addParameter(
                    parameterSpec(parameter, default = true, context = context, inline = inline),
                )
            }
            addParameter(
                ParameterSpec.builder(
                        blockName,
                        LambdaTypeName.get(
                            receiver = child.blockReceiverTypeName,
                            returnType = UNIT,
                        ),
                    )
                    .apply { if (!child.requiresConfiguration) defaultValue("{}") }
                    .build(),
            )
        }
        .addStatement(
            "val %N = %L(%L)",
            childBuilder,
            context.type(childBuilderType),
            arguments,
        )
        .addStatement("%N.invoke(%N)", blockName, childBuilder)
        .apply {
            val childConverter = child.converter
            if (childConverter == null) {
                addStatement("%L.add(%N.$BUILD_FUNCTION())", targetList, childBuilder)
            } else {
                val result = scope.newName("childResult")
                addStatement("val %N = %N.$BUILD_FUNCTION()", result, childBuilder)
                addStatement(
                    "%L.add(%L.create(%N))",
                    targetList,
                    childConverter.code(context),
                    result,
                )
            }
        }
        .build()
}

/** Builds the generated top-level entry point for a DSL interface. */
internal fun emitBuildFunction(
    names: Names,
    typeVariables: List<TypeVariableName>,
    blockReceiverTypeName: TypeName,
    builderTypeName: ClassName,
    resultTypeName: TypeName,
    visibility: KModifier,
    requiredProperties: List<RequiredProperty>,
    valueProperties: List<ValueProperty>,
    requireConfiguration: Boolean,
    context: FileContext,
    inline: Boolean,
    annotations: List<AnnotationSpec> = emptyList(),
): FunSpec {
    val scope = context.scope()
    builderParameterSpecs(requiredProperties, valueProperties, context).forEach {
        scope.register(it.name)
    }
    val blockName = scope.newName(BLOCK_PARAMETER)
    val builderName = scope.newName(BUILDER_LOCAL)
    val builderType =
        if (typeVariables.isEmpty()) builderTypeName
        else builderTypeName.parameterizedBy(typeVariables)
    val arguments = builderConstructorArguments(requiredProperties, valueProperties)
    return FunSpec.builder(names.functionName)
        .addModifiers(visibility)
        .apply {
            if (inline) addModifiers(KModifier.INLINE)
            addTypeVariables(typeVariables)
            addAnnotations(annotations)
        }
        .apply {
            for (parameter in builderParameterSpecs(requiredProperties, valueProperties, context)) {
                val spec =
                    if (parameter.type is LambdaTypeName) {
                        ParameterSpec.builder(parameter.name, parameter.type)
                            .apply {
                                parameter.defaultValue?.let { defaultValue(it) }
                                addModifiers(KModifier.NOINLINE)
                            }
                            .build()
                    } else {
                        parameter
                    }
                addParameter(spec)
            }
            addParameter(
                ParameterSpec.builder(
                        blockName,
                        LambdaTypeName.get(receiver = blockReceiverTypeName, returnType = UNIT),
                    )
                    .apply { if (!requireConfiguration) defaultValue("{}") }
                    .build(),
            )
        }
        .returns(resultTypeName)
        .addStatement(
            "val %N = %L(%L)",
            builderName,
            context.type(builderType),
            arguments,
        )
        .addStatement("%N.invoke(%N)", blockName, builderName)
        .addStatement("return %N.$BUILD_FUNCTION()", builderName)
        .build()
}

/** Builds block functions that populate child-valued properties. */
internal fun emitPropertyChildFunctions(
    receiverTypeName: TypeName,
    visibility: KModifier,
    valueProperties: List<ValueProperty>,
    context: FileContext,
    inline: Boolean,
    typeVariables: List<TypeVariableName> = emptyList(),
    memberOwnerType: TypeName? = null,
): List<FunSpec> {
    val functions = mutableListOf<FunSpec>()
    for (property in valueProperties) {
        val childSpec = property.propertyChild ?: continue
        val child = childSpec.child
        val scope = context.scope()
        child.callableParameters.forEach { scope.register(it.name) }
        val blockName = scope.newName(childSpec.blockParameterName)
        val childBuilder = scope.newName(CHILD_BUILDER_LOCAL)
        val childBuilderType = child.builderTypeName
        val arguments =
            child.callableParameters.joinToCode(", ") { parameter ->
                CodeBlock.of("%N = %N", parameter.name, parameter.name)
            }
        val effectiveVisibility =
            restrictiveVisibility(
                listOf(visibility, child.builderVisibility, child.resultVisibility),
            )
        functions +=
            FunSpec.builder(childSpec.functionName)
                .addModifiers(effectiveVisibility)
                .addTypeVariables(typeVariables)
                .apply { if (inline) addModifiers(KModifier.INLINE) }
                .receiver(receiverTypeName)
                .addAnnotations(childSpec.annotations)
                .apply {
                    for (parameter in child.callableParameters) {
                        addParameter(
                            parameterSpec(
                                parameter,
                                default = true,
                                context = context,
                                inline = inline,
                            ),
                        )
                    }
                    addParameter(
                        ParameterSpec.builder(
                                blockName,
                                LambdaTypeName.get(
                                    receiver = child.blockReceiverTypeName,
                                    returnType = UNIT,
                                ),
                            )
                            .apply { if (!child.requiresConfiguration) defaultValue("{}") }
                            .build(),
                    )
                }
                .addStatement(
                    "val %N = %L(%L)",
                    childBuilder,
                    context.type(childBuilderType),
                    arguments,
                )
                .addStatement("%N.invoke(%N)", blockName, childBuilder)
                .apply {
                    val converter = childSpec.converter
                    if (converter == null) {
                        addStatement(
                            "%L.%N = %N.$BUILD_FUNCTION()",
                            memberReceiver(memberOwnerType, context),
                            property.name,
                            childBuilder,
                        )
                    } else {
                        val result = scope.newName("childResult")
                        addStatement("val %N = %N.$BUILD_FUNCTION()", result, childBuilder)
                        addStatement(
                            "%L.%N = %L.create(%N)",
                            memberReceiver(memberOwnerType, context),
                            property.name,
                            converter.code(context),
                            result,
                        )
                    }
                }
                .build()
    }
    return functions
}

private fun memberReceiver(memberOwnerType: TypeName?, context: FileContext): CodeBlock =
    if (memberOwnerType == null) CodeBlock.of("this")
    else CodeBlock.of("(this as %L)", context.type(memberOwnerType))

/** Converts a required property into a callable parameter for child helpers. */
internal fun RequiredProperty.toCallableParameter(): CallableParameter =
    CallableParameter(
        parameterName,
        typeName,
        type,
        hasDefault = defaultValue != null || defaultProvider != null,
        defaultValue = defaultValue,
        defaultProvider = defaultProvider,
    )

/**
 * Converts a promoted value property into a callable parameter. The default provider is kept on the
 * parameter so calling code can render it through the file context and evaluate it once.
 */
internal fun ValueProperty.toCallableParameter(): CallableParameter {
    val name = requireNotNull(parameterName)
    return CallableParameter(
        name = name,
        typeName = typeName,
        type = type,
        hasDefault = !required,
        defaultValue = if (required) null else initialValue,
        defaultProvider = if (required) null else initialProvider,
    )
}
