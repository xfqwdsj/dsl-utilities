package top.ltfan.dslutilities.ksp

import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.BOOLEAN
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.ExperimentalKotlinPoetApi
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.MUTABLE_LIST
import com.squareup.kotlinpoet.MUTABLE_MAP
import com.squareup.kotlinpoet.MUTABLE_SET
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.NameAllocator
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.TypeVariableName
import com.squareup.kotlinpoet.UNIT
import com.squareup.kotlinpoet.joinToCode

/** Returns required properties in their generated entry parameter order. */
internal fun orderedRequiredProperties(
    requiredProperties: List<RequiredProperty>,
): List<RequiredProperty> = requiredProperties.sortedWith(compareBy { it.parameterOrder })

/** Returns the promoted value properties in their generated constructor order. */
internal fun promotedValueProperties(valueProperties: List<ValueProperty>): List<ValueProperty> =
    valueProperties.filter { it.parameterName != null }.sortedWith(compareBy { it.parameterOrder })

/** Renders the default of a promoted value constructor parameter, or `null` when it is required. */
internal fun promotedParameterDefault(property: ValueProperty, context: FileContext): CodeBlock? {
    if (property.parameterName == null || property.required) return null
    property.initialProvider?.let {
        return CodeBlock.of("%L.provide()", it.code(context))
    }
    return property.initialValue ?: CodeBlock.of("null")
}

/** Renders the default of a mandatory value parameter, or `null` when it is required. */
internal fun requiredParameterDefault(
    property: RequiredProperty,
    context: FileContext,
): CodeBlock? =
    property.defaultProvider?.let { CodeBlock.of("%L.provide()", it.code(context)) }
        ?: property.defaultValue

/** Builds the parameter list shared by the builder constructor and top-level build entry. */
internal fun builderParameterSpecs(
    requiredProperties: List<RequiredProperty>,
    valueProperties: List<ValueProperty>,
    context: FileContext,
): List<ParameterSpec> = buildList {
    for (property in orderedRequiredProperties(requiredProperties)) {
        add(
            ParameterSpec.builder(property.parameterName, property.typeName)
                .apply { requiredParameterDefault(property, context)?.let { defaultValue(it) } }
                .build(),
        )
    }
    for (property in promotedValueProperties(valueProperties)) {
        val name = requireNotNull(property.parameterName)
        add(
            ParameterSpec.builder(name, property.typeName)
                .apply { promotedParameterDefault(property, context)?.let { defaultValue(it) } }
                .build(),
        )
    }
}

/** Builds named arguments that construct a builder from matching parameter names. */
internal fun builderConstructorArguments(
    requiredProperties: List<RequiredProperty>,
    valueProperties: List<ValueProperty>,
): CodeBlock {
    val arguments = buildList {
        for (property in orderedRequiredProperties(requiredProperties)) {
            add(CodeBlock.of("%N = %N", property.parameterName, property.parameterName))
        }
        for (property in promotedValueProperties(valueProperties)) {
            val name = requireNotNull(property.parameterName)
            add(CodeBlock.of("%N = %N", name, name))
        }
    }
    return arguments.joinToCode(", ")
}

/**
 * Builds a builder whose private storage is initialized by explicit constructors. A separate copy
 * constructor initializes storage directly from an existing result, so provider expressions are not
 * evaluated during a copy operation.
 */
internal fun emitBuilderType(
    specTypeName: TypeName,
    builderTypeName: ClassName,
    typeVariables: List<TypeVariableName>,
    resultTypeName: TypeName,
    visibility: KModifier,
    memberVisibility: KModifier,
    requiredProperties: List<RequiredProperty>,
    valueProperties: List<ValueProperty>,
    listProperties: List<ListProperty>,
    childScopes: List<ChildScope>,
    buildHook: Instantiation?,
    context: FileContext,
    factory: Instantiation? = null,
    generateCopy: Boolean = false,
    copySourceTypeName: TypeName? = resultTypeName,
    extraSuperinterfaces: List<TypeName> = emptyList(),
    typeAnnotations: List<AnnotationSpec> = emptyList(),
    mapProperties: List<MapProperty> = emptyList(),
    setProperties: List<SetProperty> = emptyList(),
): TypeSpec {
    val nameAllocator = NameAllocator()
    listOf(builderTypeName.simpleName).forEach(nameAllocator::newName)
    for (property in requiredProperties) nameAllocator.newName(property.name)
    for (property in valueProperties) {
        nameAllocator.newName(property.name)
        nameAllocator.newName(property.fieldName)
        if (property.required) nameAllocator.newName(property.isSetFieldName)
    }
    for (property in listProperties) nameAllocator.newName(property.fieldName)
    for (property in childScopes) nameAllocator.newName(property.fieldName)
    for (property in mapProperties) nameAllocator.newName(property.fieldName)
    for (property in setProperties) nameAllocator.newName(property.fieldName)
    val sourceParameter = if (generateCopy) nameAllocator.newName("dslSource") else null
    val sourceMarkerParameter =
        if (sourceParameter != null) nameAllocator.newName("dslCopyMarker") else null
    val markerParameter = if (sourceParameter == null) nameAllocator.newName("dslMarker") else null
    val requiredParameterNames = requiredProperties.associateWith { property ->
        nameAllocator.newName("dslRequired${property.name.replaceFirstChar { it.uppercase() }}")
    }
    val promotedParameters = promotedValueProperties(valueProperties)
    val promotedParameterNames = promotedParameters.associateWith { property ->
        nameAllocator.newName(
            "dslParameter${requireNotNull(property.parameterName).replaceFirstChar { it.uppercase() }}",
        )
    }
    val copySourceType = copySourceTypeName ?: resultTypeName
    val copyParameter = nameAllocator.newName("sourceResult")

    val primaryConstructor =
        FunSpec.constructorBuilder()
            .addModifiers(KModifier.PRIVATE)
            .apply {
                if (sourceParameter != null) {
                    addParameter(sourceParameter, copySourceType.copy(nullable = true))
                    addParameter(requireNotNull(sourceMarkerParameter), UNIT)
                } else {
                    addParameter(requireNotNull(markerParameter), UNIT)
                }
                for (property in requiredProperties) {
                    addParameter(requiredParameterNames.getValue(property), property.typeName)
                }
                for (property in promotedParameters) {
                    addParameter(promotedParameterNames.getValue(property), property.typeName)
                }
            }
            .build()

    val builder =
        TypeSpec.classBuilder(builderTypeName)
            .addModifiers(visibility)
            .addTypeVariables(typeVariables)
            .primaryConstructor(primaryConstructor)
            .addSuperinterfaces(listOf(specTypeName) + extraSuperinterfaces)
            .addAnnotations(typeAnnotations)

    for (property in requiredProperties) {
        val parameter = requiredParameterNames.getValue(property)
        val initializer =
            if (sourceParameter == null) {
                CodeBlock.of("%N", parameter)
            } else {
                CodeBlock.of(
                    "if (%N != null) %N.%N else %N",
                    sourceParameter,
                    sourceParameter,
                    property.name,
                    parameter,
                )
            }
        builder.addProperty(
            PropertySpec.builder(property.name, property.typeName, KModifier.OVERRIDE)
                .initializer(initializer)
                .build(),
        )
    }
    for (property in valueProperties) {
        val storageType =
            if (property.required) property.storageTypeName.copy(nullable = true)
            else property.storageTypeName
        val promotedName = property.parameterName?.let { promotedParameterNames.getValue(property) }
        val normal =
            property.initialProvider?.let {
                CodeBlock.of("%L.provide()", it.code(context))
            } ?: property.initialValue ?: CodeBlock.of("null")
        fun stored(value: CodeBlock): CodeBlock =
            property.mapper?.let {
                CodeBlock.of("%L.toStored(%L)", it.code(context), value)
            } ?: value
        val storedNormal = stored(normal)
        val sourceValue = sourceParameter?.let { CodeBlock.of("%N.%N", it, property.name) }
        val initializer =
            when {
                sourceParameter == null && promotedName != null ->
                    stored(CodeBlock.of("%N", promotedName))

                sourceParameter == null && property.required -> CodeBlock.of("null")

                sourceParameter == null -> storedNormal

                promotedName != null -> {
                    stored(
                        CodeBlock.of(
                            "if (%N != null) %N.%N else %N",
                            sourceParameter,
                            sourceParameter,
                            property.name,
                            promotedName,
                        ),
                    )
                }

                property.required -> {
                    requireNotNull(sourceValue)
                    CodeBlock.of(
                        "if (%N != null) %L else null",
                        sourceParameter,
                        stored(sourceValue),
                    )
                }

                else -> {
                    requireNotNull(sourceValue)
                    CodeBlock.of(
                        "if (%N != null) %L else %L",
                        sourceParameter,
                        stored(sourceValue),
                        storedNormal,
                    )
                }
            }
        builder.addProperty(
            PropertySpec.builder(property.nameField(), storageType, KModifier.PRIVATE)
                .mutable(true)
                .initializer(initializer)
                .build(),
        )
        if (property.required) {
            builder.addProperty(
                PropertySpec.builder(property.isSetFieldName, BOOLEAN, KModifier.PRIVATE)
                    .mutable(true)
                    .apply {
                        when {
                            promotedName != null -> initializer("true")
                            sourceParameter != null -> initializer("%N != null", sourceParameter)
                            else -> initializer("false")
                        }
                    }
                    .build(),
            )
        }
    }
    for (property in listProperties) {
        val storageType =
            if (property.hook == null) MUTABLE_LIST.parameterizedBy(property.elementTypeName)
            else HOOKED_DSL_LIST.parameterizedBy(property.elementTypeName)
        val emptyList =
            property.hook?.let {
                CodeBlock.of(
                    "%L(%L)",
                    context.expression(HOOKED_DSL_LIST),
                    it.code(context),
                )
            } ?: CodeBlock.of("%L()", context.member(MUTABLE_LIST_OF))
        val initializer =
            if (sourceParameter == null) {
                emptyList
            } else {
                val sourceValue = CodeBlock.of("%N.%N", sourceParameter, property.name)
                if (property.hook == null) {
                    CodeBlock.of(
                        "if (%N != null) %L.%L() else %L",
                        sourceParameter,
                        sourceValue,
                        context.member(TO_MUTABLE_LIST),
                        emptyList,
                    )
                } else {
                    val copied =
                        CodeBlock.of(
                            "%L.%L { replaceWith(%L) }",
                            emptyList,
                            context.member(APPLY),
                            sourceValue,
                        )
                    CodeBlock.of(
                        "if (%N != null) %L else %L",
                        sourceParameter,
                        copied,
                        emptyList,
                    )
                }
            }
        builder.addProperty(
            PropertySpec.builder(property.nameField(), storageType, KModifier.PRIVATE)
                .initializer(initializer)
                .build(),
        )
    }
    for (property in childScopes) {
        builder.addProperty(
            PropertySpec.builder(
                    property.nameField(),
                    property.child.resultTypeName.copy(nullable = true),
                    KModifier.PRIVATE,
                )
                .mutable(true)
                .apply {
                    if (sourceParameter == null) {
                        initializer("null")
                    } else {
                        initializer(
                            "if (%N != null) %N.%N else null",
                            sourceParameter,
                            sourceParameter,
                            property.name,
                        )
                    }
                }
                .build(),
        )
    }
    for (property in mapProperties) {
        val empty = CodeBlock.of("%L()", context.member(MUTABLE_MAP_OF))
        val initializer =
            if (sourceParameter == null) {
                empty
            } else if (property.childBuildMode) {
                val child = requireNotNull(property.child)
                val copyName = child.copyFunctionName
                val copied =
                    if (copyName != null) {
                        val entryName = nameAllocator.newName("dslEntry")
                        val entryValue = CodeBlock.of("%N.value", entryName)
                        val copyCall =
                            if (child.builderType.packageName == context.generatedPackage) {
                                CodeBlock.of("%L.%N()", entryValue, copyName)
                            } else {
                                val copyMember =
                                    MemberName(
                                        child.builderType.packageName,
                                        copyName,
                                        isExtension = true,
                                    )
                                CodeBlock.of("%L.%L()", entryValue, context.member(copyMember))
                            }
                        CodeBlock.of(
                            "%N.%N.%L(%L<%T, %T>()) { %N -> %L }",
                            sourceParameter,
                            property.name,
                            context.member(MAP_VALUES_TO),
                            context.member(MUTABLE_MAP_OF),
                            property.keyTypeName,
                            property.storageValueTypeName,
                            entryName,
                            copyCall,
                        )
                    } else {
                        empty
                    }
                CodeBlock.of(
                    "if (%N != null) %L else %L",
                    sourceParameter,
                    copied,
                    empty,
                )
            } else {
                CodeBlock.of(
                    "if (%N != null) %N.%N.%L() else %L",
                    sourceParameter,
                    sourceParameter,
                    property.name,
                    context.member(TO_MUTABLE_MAP),
                    empty,
                )
            }
        builder.addProperty(
            PropertySpec.builder(
                    property.fieldName,
                    MUTABLE_MAP.parameterizedBy(
                        property.keyTypeName,
                        property.storageValueTypeName,
                    ),
                    KModifier.PRIVATE,
                )
                .initializer(initializer)
                .build(),
        )
    }
    for (property in setProperties) {
        val empty = CodeBlock.of("%L()", context.member(MUTABLE_SET_OF))
        val initializer =
            if (sourceParameter == null) {
                empty
            } else {
                CodeBlock.of(
                    "if (%N != null) %N.%N.%L() else %L",
                    sourceParameter,
                    sourceParameter,
                    property.name,
                    context.member(TO_MUTABLE_SET),
                    empty,
                )
            }
        builder.addProperty(
            PropertySpec.builder(
                    property.fieldName,
                    MUTABLE_SET.parameterizedBy(property.elementTypeName),
                    KModifier.PRIVATE,
                )
                .initializer(initializer)
                .build(),
        )
    }

    val normalArguments = buildList {
        if (sourceParameter != null) {
            add(CodeBlock.of("%N = null", sourceParameter))
            add(CodeBlock.of("%N = Unit", requireNotNull(sourceMarkerParameter)))
        } else {
            add(CodeBlock.of("%N = Unit", requireNotNull(markerParameter)))
        }
        for (property in requiredProperties) {
            add(
                CodeBlock.of(
                    "%N = %N",
                    requiredParameterNames.getValue(property),
                    property.parameterName,
                ),
            )
        }
        for (property in promotedParameters) {
            val parameterName = requireNotNull(property.parameterName)
            add(
                CodeBlock.of(
                    "%N = %N",
                    promotedParameterNames.getValue(property),
                    parameterName,
                ),
            )
        }
    }
    builder.addFunction(
        FunSpec.constructorBuilder()
            .addModifiers(visibility)
            .addParameters(builderParameterSpecs(requiredProperties, valueProperties, context))
            .callThisConstructor(normalArguments)
            .build(),
    )

    if (generateCopy) {
        val copySource = requireNotNull(sourceParameter)
        val copyArguments = buildList {
            add(CodeBlock.of("%N = %N", copySource, copyParameter))
            add(CodeBlock.of("%N = Unit", requireNotNull(sourceMarkerParameter)))
            for (property in requiredProperties) {
                add(
                    CodeBlock.of(
                        "%N = %N.%N",
                        requiredParameterNames.getValue(property),
                        copyParameter,
                        property.name,
                    ),
                )
            }
            for (property in promotedParameters) {
                add(
                    CodeBlock.of(
                        "%N = %N.%N",
                        promotedParameterNames.getValue(property),
                        copyParameter,
                        property.name,
                    ),
                )
            }
        }
        builder.addFunction(
            FunSpec.constructorBuilder()
                .addModifiers(KModifier.INTERNAL)
                .addParameter(copyParameter, copySourceType)
                .callThisConstructor(copyArguments)
                .build(),
        )
    }

    emitValueMembers(builder, valueProperties, context)
    emitListMembers(builder, listProperties, context, builderTypeName)
    emitChildScopeMembers(builder, childScopes, context)
    emitMapMembers(builder, mapProperties, context, builderTypeName)
    emitSetMembers(builder, setProperties, context, builderTypeName)

    val buildCode = CodeBlock.builder()
    val buildScope = context.scope()
    val mapResultValues = mutableMapOf<MapProperty, CodeBlock>()
    if (buildHook != null) buildCode.addStatement("%L.beforeBuild(this)", buildHook.code(context))
    for (property in valueProperties) {
        if (property.required) {
            buildCode.addStatement(
                "%L(%N) { %S }",
                context.member(CHECK),
                property.isSetFieldName,
                "Property ${property.name} is required.",
            )
        }
    }
    for (property in requiredProperties) {
        if (property.validator != null) {
            buildCode.addStatement(
                "%L(%L.validate(%N)) { %L }",
                context.member(REQUIRE),
                property.validator.code(context),
                property.name,
                literalString(property.message),
            )
        }
    }
    for (property in listProperties) {
        if (property.validator != null) {
            buildCode.beginControlFlow("for (%N in %N)", ELEMENT, property.nameField())
            buildCode.addStatement(
                "%L(%L.validate(%N)) { %L }",
                context.member(REQUIRE),
                property.validator.code(context),
                ELEMENT,
                literalString(property.message),
            )
            buildCode.endControlFlow()
        }
    }
    for (property in mapProperties) {
        if (property.childBuildMode) {
            val child = requireNotNull(property.child)
            val snapshotName = buildScope.newName("${property.name}Snapshot")
            val entryName = buildScope.newName("dslEntry")
            val childBuilderType = child.builderTypeName
            val builtChild =
                CodeBlock.of(
                    "(%N.value as %L).%N()",
                    entryName,
                    context.type(childBuilderType),
                    BUILD_FUNCTION,
                )
            val builtValue =
                property.converter?.let { converter ->
                    CodeBlock.of("%L.create(%L)", converter.code(context), builtChild)
                } ?: builtChild
            val buildStatement =
                CodeBlock.of(
                    "val %N = %N.%L { %N -> %L }",
                    snapshotName,
                    property.fieldName,
                    context.member(MAP_VALUES),
                    entryName,
                    builtValue,
                )
            buildCode.add(buildStatement)
            buildCode.add("\n")
            mapResultValues[property] = CodeBlock.of("%N", snapshotName)
        }
        if (property.keyValidator != null) {
            buildCode.beginControlFlow("for (%N in %N.keys)", KEY, property.fieldName)
            buildCode.addStatement(
                "%L(%L.validate(%N)) { %L }",
                context.member(REQUIRE),
                property.keyValidator.code(context),
                KEY,
                literalString(property.message),
            )
            buildCode.endControlFlow()
        }
        if (property.validator != null) {
            val values =
                mapResultValues[property]?.let { CodeBlock.of("%L.values", it) }
                    ?: CodeBlock.of("%N.values", property.fieldName)
            buildCode.beginControlFlow("for (%N in %L)", ENTRY_VALUE, values)
            buildCode.addStatement(
                "%L(%L.validate(%N)) { %L }",
                context.member(REQUIRE),
                property.validator.code(context),
                ENTRY_VALUE,
                literalString(property.message),
            )
            buildCode.endControlFlow()
        }
    }
    for (property in setProperties) {
        if (property.validator != null) {
            buildCode.beginControlFlow("for (%N in %N)", ELEMENT, property.fieldName)
            buildCode.addStatement(
                "%L(%L.validate(%N)) { %L }",
                context.member(REQUIRE),
                property.validator.code(context),
                ELEMENT,
                literalString(property.message),
            )
            buildCode.endControlFlow()
        }
    }

    val arguments =
        buildResultArguments(
            requiredProperties,
            valueProperties,
            listProperties,
            mapProperties,
            setProperties,
            childScopes,
            mapResultValues,
            context,
        )
    val resultExpression =
        if (factory != null) CodeBlock.of("%L.create(this)", factory.code(context))
        else CodeBlock.of("%L(%L)", context.type(resultTypeName), arguments)
    builder.addFunction(
        FunSpec.builder(BUILD_FUNCTION)
            .addModifiers(memberVisibility)
            .returns(resultTypeName)
            .apply {
                if (valueProperties.any { it.required }) {
                    addThrowsKdoc(
                        ClassName("kotlin", "IllegalStateException"),
                        "If a required value has not been set.",
                    )
                }
                val failures = buildList {
                    if (childScopes.isNotEmpty()) add("a required child is missing")
                    if (
                        requiredProperties.any { it.validator != null } ||
                            listProperties.any { it.validator != null } ||
                            mapProperties.any {
                                it.validator != null || it.keyValidator != null
                            } ||
                            setProperties.any { it.validator != null }
                    ) {
                        add("a build-time validator rejects a value")
                    }
                }
                if (failures.isNotEmpty()) {
                    addThrowsKdoc(
                        ClassName("kotlin", "IllegalArgumentException"),
                        "If %L.",
                        failures.joinToString(" or "),
                    )
                }
            }
            .addCode(buildCode.build())
            .addStatement("return %L", resultExpression)
            .build(),
    )
    return builder.build()
}

private fun buildResultArguments(
    requiredProperties: List<RequiredProperty>,
    valueProperties: List<ValueProperty>,
    listProperties: List<ListProperty>,
    mapProperties: List<MapProperty>,
    setProperties: List<SetProperty>,
    childScopes: List<ChildScope>,
    mapResultValues: Map<MapProperty, CodeBlock>,
    context: FileContext,
): CodeBlock {
    val arguments = mutableListOf<CodeBlock>()
    for (property in requiredProperties) {
        arguments += CodeBlock.of("%N = %N", property.name, property.name)
    }
    for (property in valueProperties) {
        val source =
            if (property.setterName == null) CodeBlock.of("%N", property.name)
            else CodeBlock.of("%N", property.nameField())
        arguments += CodeBlock.of("%N = %L", property.name, source)
    }
    for (property in listProperties) {
        arguments +=
            CodeBlock.of(
                "%N = %N.%L()",
                property.name,
                property.nameField(),
                context.member(TO_LIST),
            )
    }
    for (property in mapProperties) {
        val value =
            mapResultValues[property]
                ?: CodeBlock.of("%N.%L()", property.fieldName, context.member(TO_MAP))
        arguments += CodeBlock.of("%N = %L", property.name, value)
    }
    for (property in setProperties) {
        arguments +=
            CodeBlock.of(
                "%N = %N.%L()",
                property.name,
                property.fieldName,
                context.member(TO_SET),
            )
    }
    for (property in childScopes) {
        arguments +=
            CodeBlock.of(
                "%N = %L(%N) { %S }",
                property.name,
                context.member(REQUIRE_NOT_NULL),
                property.nameField(),
                "Property ${property.name} is required.",
            )
    }
    return arguments.joinToCode(", ")
}

@OptIn(ExperimentalKotlinPoetApi::class)
private fun emitValueMembers(
    builder: TypeSpec.Builder,
    valueProperties: List<ValueProperty>,
    context: FileContext,
) {
    for (property in valueProperties) {
        if (property.setterName != null) {
            val parameterName = requireNotNull(property.setterParameterName)
            builder.addFunction(
                FunSpec.builder(property.setterName)
                    .contextParameters(property.contextParameters)
                    .addModifiers(KModifier.OVERRIDE)
                    .addAnnotations(property.sourceAnnotations)
                    .addParameter(parameterName, property.typeName)
                    .addStatement("%N = %N", property.nameField(), parameterName)
                    .build(),
            )
            continue
        }
        val getter =
            FunSpec.getterBuilder()
                .apply {
                    addAnnotations(property.sourceAnnotations)
                    if (property.hook != null) {
                        addStatement("%L.beforeAccess()", property.hook.code(context))
                    }
                    if (property.required) {
                        addStatement(
                            "%L(%N) { %S }",
                            context.member(CHECK),
                            property.isSetFieldName,
                            "Property ${property.name} is required.",
                        )
                    }
                    if (property.mapper == null) {
                        if (property.required && !property.typeName.isNullable) {
                            addStatement("return %N as %T", property.nameField(), property.typeName)
                        } else {
                            addStatement("return %N", property.nameField())
                        }
                    } else if (property.required) {
                        addStatement(
                            "return %L.toValue(%N as %T)",
                            property.mapper.code(context),
                            property.nameField(),
                            property.storageTypeName,
                        )
                    } else {
                        addStatement(
                            "return %L.toValue(%N)",
                            property.mapper.code(context),
                            property.nameField(),
                        )
                    }
                }
                .build()
        val setter =
            FunSpec.setterBuilder()
                .addParameter(VALUE_PARAMETER, property.typeName)
                .apply {
                    if (property.hook != null) {
                        addStatement("%L.beforeSet($VALUE_PARAMETER)", property.hook.code(context))
                    }
                    if (property.mapper == null) {
                        if (property.validator != null) {
                            addStatement(
                                "%L(%L.validate($VALUE_PARAMETER)) { %L }",
                                context.member(REQUIRE),
                                property.validator.code(context),
                                literalString(property.message),
                            )
                        }
                        addStatement("%N = $VALUE_PARAMETER", property.nameField())
                    } else {
                        addStatement(
                            "val $STORED_VALUE = %L.toStored($VALUE_PARAMETER)",
                            property.mapper.code(context),
                        )
                        if (property.validator != null) {
                            addStatement(
                                "%L(%L.validate($STORED_VALUE)) { %L }",
                                context.member(REQUIRE),
                                property.validator.code(context),
                                literalString(property.message),
                            )
                        }
                        addStatement("%N = $STORED_VALUE", property.nameField())
                    }
                    if (property.required) addStatement("%N = true", property.isSetFieldName)
                }
                .build()
        builder.addProperty(
            PropertySpec.builder(property.name, property.typeName, KModifier.OVERRIDE)
                .mutable(true)
                .getter(getter)
                .setter(setter)
                .build(),
        )
    }
    for (property in valueProperties) {
        if (property.validator != null && !property.required) {
            builder.addInitializerBlock(
                CodeBlock.of(
                    "%L(%L.validate(%N)) { %L }\n",
                    context.member(REQUIRE),
                    property.validator.code(context),
                    property.nameField(),
                    literalString(property.message),
                ),
            )
        }
    }
}

private fun emitListMembers(
    builder: TypeSpec.Builder,
    listProperties: List<ListProperty>,
    context: FileContext,
    builderTypeName: ClassName,
) {
    for (property in listProperties) {
        for (entry in property.entries) {
            builder.addFunction(entry.overrideFunction(property, context, builderTypeName))
        }
        if (!property.declaredProperty) continue
        val setter =
            FunSpec.setterBuilder()
                .addParameter(VALUE_PARAMETER, property.typeName)
                .addStatement("val $SNAPSHOT = $VALUE_PARAMETER.%L()", context.member(TO_LIST))
                .apply {
                    if (property.hook == null) {
                        addStatement("%N.clear()", property.nameField())
                        addStatement("%N.addAll($SNAPSHOT)", property.nameField())
                    } else {
                        addStatement("%N.replaceWith($SNAPSHOT)", property.nameField())
                    }
                }
                .build()
        builder.addProperty(
            PropertySpec.builder(property.name, property.typeName, KModifier.OVERRIDE)
                .mutable(true)
                .getter(
                    FunSpec.getterBuilder()
                        .apply {
                            if (property.hook != null) {
                                addStatement("%L.beforeAccess()", property.hook.code(context))
                            }
                            addStatement("return %N", property.nameField())
                        }
                        .build(),
                )
                .setter(setter)
                .build(),
        )
    }
}

@OptIn(ExperimentalKotlinPoetApi::class)
private fun emitChildScopeMembers(
    builder: TypeSpec.Builder,
    childScopes: List<ChildScope>,
    context: FileContext,
) {
    for (property in childScopes) {
        val parameters =
            property.parameters.map { parameter ->
                ParameterSpec.builder(parameter.name, parameter.typeName)
                    .apply { parameter.defaultValue?.let { defaultValue(it) } }
                    .build()
            } + ParameterSpec.builder(property.blockName, property.blockTypeName).build()
        val arguments = property.parameters.map { CodeBlock.of("%N = %N", it.name, it.name) }
        val scope = context.scope()
        property.contextParameters.forEach { scope.register(it.name) }
        parameters.forEach { scope.register(it.name) }
        val childBuilderName = scope.newName(CHILD_BUILDER_LOCAL)
        val childBuilderType = property.child.builderTypeName
        builder.addFunction(
            FunSpec.builder(property.name)
                .contextParameters(property.contextParameters)
                .addModifiers(KModifier.OVERRIDE)
                .addAnnotations(property.annotations)
                .addParameters(parameters)
                .addStatement(
                    "val %N = %L(%L)",
                    childBuilderName,
                    context.type(childBuilderType),
                    arguments.joinToCode(", "),
                )
                .addStatement("%N.invoke(%N)", property.blockName, childBuilderName)
                .addStatement("%N = %N.$BUILD_FUNCTION()", property.nameField(), childBuilderName)
                .build(),
        )
    }
}
