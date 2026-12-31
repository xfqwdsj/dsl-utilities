package top.ltfan.dslutilities.ksp

import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.LambdaTypeName
import com.squareup.kotlinpoet.MUTABLE_LIST
import com.squareup.kotlinpoet.MUTABLE_MAP
import com.squareup.kotlinpoet.MUTABLE_SET
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.TypeVariableName
import com.squareup.kotlinpoet.UNIT
import com.squareup.kotlinpoet.joinToCode

/** Builds top-level map/set scope blocks and keyed child entry functions. */
internal fun emitCollectionFunctions(
    receiver: TypeName,
    visibility: KModifier,
    mapProperties: List<MapProperty>,
    setProperties: List<SetProperty>,
    context: FileContext,
    inline: Boolean,
    memberOwnerType: TypeName?,
    typeVariables: List<TypeVariableName> = emptyList(),
): ElementFunctions {
    val functions = mutableListOf<FunSpec>()
    for (property in mapProperties) {
        val scopeType = property.scopeTypeName
        if (scopeType != null) {
            val scopedType = scopeType.withTypeArguments(typeVariables)
            functions +=
                FunSpec.builder(property.scopeName)
                    .addModifiers(visibility)
                    .addTypeVariables(typeVariables)
                    .apply { if (inline) addModifiers(KModifier.INLINE) }
                    .receiver(receiver)
                    .addParameter(
                        BLOCK_PARAMETER,
                        LambdaTypeName.get(receiver = scopedType, returnType = UNIT),
                    )
                    .addStatement(
                        "%L(%L.%N).%N()",
                        context.type(scopedType),
                        collectionOwner(memberOwnerType, context),
                        property.name,
                        BLOCK_PARAMETER,
                    )
                    .build()
        }
        val children = buildList {
            property.child?.let {
                add(it to property.entryName.takeIf { name -> name.isNotEmpty() })
            }
            property.children.forEach { child -> add(child to null) }
        }
        for ([child, configuredName] in children) {
            val childVisibility =
                restrictiveVisibility(
                    listOf(visibility, child.builderVisibility, child.resultVisibility),
                )
            functions +=
                emitMapChildEntry(
                    property = property,
                    child = child,
                    functionName = configuredName ?: child.elementName,
                    receiver = receiver,
                    visibility = childVisibility,
                    context = context,
                    inline = inline,
                    typeVariables = typeVariables,
                    memberOwnerType = memberOwnerType,
                )
        }
    }
    for (property in setProperties) {
        val scopeType = property.scopeTypeName ?: continue
        val scopedType = scopeType.withTypeArguments(typeVariables)
        functions +=
            FunSpec.builder(property.scopeName)
                .addModifiers(visibility)
                .addTypeVariables(typeVariables)
                .apply { if (inline) addModifiers(KModifier.INLINE) }
                .receiver(receiver)
                .addParameter(
                    BLOCK_PARAMETER,
                    LambdaTypeName.get(receiver = scopedType, returnType = UNIT),
                )
                .addStatement(
                    "%L(%L.%N).%N()",
                    context.type(scopedType),
                    collectionOwner(memberOwnerType, context),
                    property.name,
                    BLOCK_PARAMETER,
                )
                .build()
    }
    return ElementFunctions(functions, emptyList())
}

private fun emitMapChildEntry(
    property: MapProperty,
    child: ChildSpec,
    functionName: String,
    receiver: TypeName,
    visibility: KModifier,
    context: FileContext,
    inline: Boolean,
    typeVariables: List<TypeVariableName> = emptyList(),
    memberOwnerType: TypeName?,
): FunSpec {
    val scope = context.scope()
    val keyParameter = child.callableParameters.firstOrNull { it.name == property.keyProperty }
    val keyName = if (keyParameter != null) property.keyProperty else scope.newName(KEY)
    child.callableParameters.forEach { if (it !== keyParameter) scope.register(it.name) }
    val blockName = scope.newName(BLOCK_PARAMETER)
    val childBuilder = scope.newName(CHILD_BUILDER_LOCAL)
    val childBuilderType = child.builderTypeName
    val arguments =
        child.callableParameters.joinToCode(", ") { parameter ->
            if (parameter === keyParameter) {
                CodeBlock.of("%N = %N", parameter.name, keyName)
            } else {
                CodeBlock.of("%N = %N", parameter.name, parameter.name)
            }
        }
    val converter = child.converter
    val mapAccess = CodeBlock.of("%L.%N", collectionOwner(memberOwnerType, context), property.name)
    val body = CodeBlock.builder()
    if (property.childBuildMode && property.child === child) {
        if (property.duplicateKey == MapDuplicateStrategy.KeepExisting) {
            body.addStatement(
                "val %N = %L.%L(%N) { %L(%L) }",
                childBuilder,
                mapAccess,
                context.member(GET_OR_PUT),
                keyName,
                context.type(childBuilderType),
                arguments,
            )
            body.addStatement("%N.invoke(%N)", blockName, childBuilder)
        } else {
            body.addStatement(
                "val %N = %L(%L)",
                childBuilder,
                context.type(childBuilderType),
                arguments,
            )
            body.addStatement("%N.invoke(%N)", blockName, childBuilder)
            body.add(
                storeMapValue(
                    property,
                    CodeBlock.of("%N", keyName),
                    CodeBlock.of("%N", childBuilder),
                    mapAccess,
                    context,
                ),
            )
        }
    } else {
        val valueName = scope.newName("entryValue")
        body.addStatement(
            "val %N = %L(%L)",
            childBuilder,
            context.type(childBuilderType),
            arguments,
        )
        body.addStatement("%N.invoke(%N)", blockName, childBuilder)
        if (converter == null) {
            body.addStatement("val %N = %N.$BUILD_FUNCTION()", valueName, childBuilder)
        } else {
            val childResult = scope.newName("childResult")
            body.addStatement("val %N = %N.$BUILD_FUNCTION()", childResult, childBuilder)
            body.addStatement(
                "val %N = %L.create(%N)",
                valueName,
                converter.code(context),
                childResult,
            )
        }
        body.add(
            storeMapValue(
                property,
                CodeBlock.of("%N", keyName),
                CodeBlock.of("%N", valueName),
                mapAccess,
                context,
            ),
        )
    }
    return FunSpec.builder(functionName)
        .addModifiers(visibility)
        .addTypeVariables(typeVariables)
        .apply { if (inline) addModifiers(KModifier.INLINE) }
        .receiver(receiver)
        .addParameter(keyName, property.keyTypeName)
        .apply {
            for (parameter in child.callableParameters) {
                if (parameter === keyParameter) continue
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
        .addCode(body.build())
        .build()
}

/** Builds generated scope classes for map properties. */
internal fun emitNamedMapScopes(
    visibility: KModifier,
    mapProperties: List<MapProperty>,
    context: FileContext,
    typeVariables: List<TypeVariableName> = emptyList(),
    typeAnnotations: List<AnnotationSpec> = emptyList(),
): List<TypeSpec> = mapProperties.mapNotNull { property ->
    val typeName = property.scopeTypeName ?: return@mapNotNull null
    val builder =
        TypeSpec.classBuilder(typeName)
            .addModifiers(visibility)
            .addTypeVariables(typeVariables)
            .addAnnotations(typeAnnotations)
            .primaryConstructor(
                FunSpec.constructorBuilder()
                    .addParameter(
                        "elements",
                        MUTABLE_MAP.parameterizedBy(
                            property.keyTypeName,
                            property.storageValueTypeName,
                        ),
                    )
                    .build(),
            )
            .addSuperinterface(
                DSL_MAP_SCOPE.parameterizedBy(
                    property.keyTypeName,
                    property.storageValueTypeName,
                ),
            )
            .addProperty(
                PropertySpec.builder(
                        "elements",
                        MUTABLE_MAP.parameterizedBy(
                            property.keyTypeName,
                            property.storageValueTypeName,
                        ),
                        KModifier.OVERRIDE,
                    )
                    .initializer("elements")
                    .build(),
            )
    if (property.duplicateKey != MapDuplicateStrategy.Replace) {
        val put =
            FunSpec.builder("put")
                .addModifiers(KModifier.OVERRIDE)
                .addParameter("key", property.keyTypeName)
                .addParameter("value", property.storageValueTypeName)
                .returns(property.storageValueTypeName.copy(nullable = true))
                .apply {
                    when (property.duplicateKey) {
                        MapDuplicateStrategy.KeepExisting -> {
                            addStatement("if (elements.containsKey(key)) return elements[key]")
                            addStatement("elements[key] = value")
                            addStatement("return null")
                        }
                        MapDuplicateStrategy.Reject -> {
                            addStatement(
                                "%L(!elements.containsKey(key)) { %S }",
                                context.member(REQUIRE),
                                "Duplicate key for property ${property.name}.",
                            )
                            addStatement("return elements.put(key, value)")
                        }
                        MapDuplicateStrategy.Merge -> {
                            addStatement(
                                "if (!elements.containsKey(key)) return elements.put(key, value)",
                            )
                            addStatement("val existing = elements.getValue(key)")
                            addStatement(
                                "elements[key] = %L",
                                property.mergeValues(
                                    CodeBlock.of("value"),
                                    CodeBlock.of("existing"),
                                    context,
                                ),
                            )
                            addStatement("return existing")
                        }
                    }
                }
                .build()
        builder.addFunction(put)
        builder.addFunction(
            FunSpec.builder("set")
                .addModifiers(KModifier.OVERRIDE, KModifier.OPERATOR)
                .addParameter("key", property.keyTypeName)
                .addParameter("value", property.storageValueTypeName)
                .addStatement("put(key, value)")
                .build(),
        )
    }
    builder.build()
}

/** Builds generated scope classes for set properties. */
internal fun emitNamedSetScopes(
    visibility: KModifier,
    setProperties: List<SetProperty>,
    typeVariables: List<TypeVariableName> = emptyList(),
    typeAnnotations: List<AnnotationSpec> = emptyList(),
): List<TypeSpec> = setProperties.mapNotNull { property ->
    val typeName = property.scopeTypeName ?: return@mapNotNull null
    TypeSpec.classBuilder(typeName)
        .addModifiers(visibility)
        .addTypeVariables(typeVariables)
        .addAnnotations(typeAnnotations)
        .primaryConstructor(
            FunSpec.constructorBuilder()
                .addParameter(
                    "elements",
                    MUTABLE_SET.parameterizedBy(property.elementTypeName),
                )
                .build(),
        )
        .addSuperinterface(DSL_SET_SCOPE.parameterizedBy(property.elementTypeName))
        .addProperty(
            PropertySpec.builder(
                    "elements",
                    MUTABLE_SET.parameterizedBy(property.elementTypeName),
                    KModifier.OVERRIDE,
                )
                .initializer("elements")
                .build(),
        )
        .build()
}

private fun collectionOwner(memberOwnerType: TypeName?, context: FileContext): CodeBlock =
    if (memberOwnerType == null) CodeBlock.of("this")
    else CodeBlock.of("(this as %L)", context.type(memberOwnerType))

/** One generated receiver type per named list, even when children repeat. */
internal fun namedListScopes(
    visibility: KModifier,
    listProperties: List<ListProperty>,
    typeVariables: List<TypeVariableName> = emptyList(),
    typeAnnotations: List<AnnotationSpec> = emptyList(),
): List<TypeSpec> = listProperties.mapNotNull { property ->
    val typeName = property.scopeTypeName ?: return@mapNotNull null
    TypeSpec.classBuilder(typeName)
        .addModifiers(visibility)
        .addTypeVariables(typeVariables)
        .addAnnotations(typeAnnotations)
        .primaryConstructor(
            FunSpec.constructorBuilder()
                .addParameter("elements", MUTABLE_LIST.parameterizedBy(property.elementTypeName))
                .build(),
        )
        .addSuperinterface(DSL_LIST_SCOPE.parameterizedBy(property.elementTypeName))
        .addProperty(
            PropertySpec.builder(
                    "elements",
                    MUTABLE_LIST.parameterizedBy(property.elementTypeName),
                    KModifier.OVERRIDE,
                )
                .initializer("elements")
                .build(),
        )
        .build()
}
