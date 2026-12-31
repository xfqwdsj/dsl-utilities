package top.ltfan.dslutilities.ksp

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.ExperimentalKotlinPoetApi
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.UNIT
import com.squareup.kotlinpoet.joinToCode

/** Adds map overrides and entry functions to a generated builder. */
internal fun emitMapMembers(
    builder: TypeSpec.Builder,
    mapProperties: List<MapProperty>,
    context: FileContext,
    builderTypeName: ClassName? = null,
) {
    for (property in mapProperties) {
        for (entry in property.entries) {
            builder.addFunction(emitMapEntryOverride(entry, property, context, builderTypeName))
        }
        if (!property.declaredProperty) continue
        val setter =
            FunSpec.setterBuilder()
                .addParameter(VALUE_PARAMETER, property.typeName)
                .addStatement("val %N = $VALUE_PARAMETER.%L()", SNAPSHOT, context.member(TO_MAP))
                .addStatement("%N.clear()", property.fieldName)
                .addStatement("%N.putAll(%N)", property.fieldName, SNAPSHOT)
                .build()
        builder.addProperty(
            PropertySpec.builder(property.name, property.typeName, KModifier.OVERRIDE)
                .mutable(true)
                .getter(
                    FunSpec.getterBuilder().addStatement("return %N", property.fieldName).build(),
                )
                .setter(setter)
                .build(),
        )
    }
}

/** Adds set overrides and entry functions to a generated builder. */
@OptIn(ExperimentalKotlinPoetApi::class)
internal fun emitSetMembers(
    builder: TypeSpec.Builder,
    setProperties: List<SetProperty>,
    context: FileContext,
    builderTypeName: ClassName? = null,
) {
    for (property in setProperties) {
        for (entry in property.entries) {
            val callable = entry.callable
            val parameterIndex = requireNotNull(entry.valueArgument.sourceIndex)
            val fieldTarget =
                if (callable.receiverTypeName != null && builderTypeName != null) {
                    CodeBlock.of("this@%N.%N", builderTypeName.simpleName, property.fieldName)
                } else {
                    CodeBlock.of("this.%N", property.fieldName)
                }
            builder.addFunction(
                FunSpec.builder(callable.name)
                    .addModifiers(KModifier.OVERRIDE)
                    .addAnnotations(callable.annotations)
                    .apply {
                        callable.receiverTypeName?.let(::receiver)
                        if (callable.isInfix) addModifiers(KModifier.INFIX)
                        if (callable.isOperator) addModifiers(KModifier.OPERATOR)
                        if (callable.isSuspend) addModifiers(KModifier.SUSPEND)
                        contextParameters(callable.contextParameters)
                        for (parameter in callable.parameters) {
                            addParameter(
                                parameterSpec(parameter, default = false, context = context),
                            )
                        }
                        callable.returnTypeName?.takeUnless { it == UNIT }?.let(::returns)
                    }
                    .addStatement(
                        "%L.add(%N)",
                        fieldTarget,
                        callable.parameters[parameterIndex].name,
                    )
                    .build(),
            )
        }
        if (!property.declaredProperty) continue
        val setter =
            FunSpec.setterBuilder()
                .addParameter(VALUE_PARAMETER, property.typeName)
                .addStatement("val %N = $VALUE_PARAMETER.%L()", SNAPSHOT, context.member(TO_SET))
                .addStatement("%N.clear()", property.fieldName)
                .addStatement("%N.addAll(%N)", property.fieldName, SNAPSHOT)
                .build()
        builder.addProperty(
            PropertySpec.builder(property.name, property.typeName, KModifier.OVERRIDE)
                .mutable(true)
                .getter(
                    FunSpec.getterBuilder().addStatement("return %N", property.fieldName).build(),
                )
                .setter(setter)
                .build(),
        )
    }
}

@OptIn(ExperimentalKotlinPoetApi::class)
private fun emitMapEntryOverride(
    entry: MapEntry,
    property: MapProperty,
    context: FileContext,
    builderTypeName: ClassName? = null,
): FunSpec {
    val callable = entry.callable
    val scope = context.scope()
    callable.parameters.forEach { scope.register(it.name) }
    val body = CodeBlock.builder()
    fun source(argument: FactoryArgument): CodeBlock {
        if (argument.fromReceiver) return CodeBlock.of("this")
        val index = requireNotNull(argument.sourceIndex)
        return CodeBlock.of("%N", callable.parameters[index].name)
    }
    val key = source(entry.keyArgument)
    val value =
        when (val generator = entry.generator) {
            is MapEntryGenerator.Direct -> source(generator.valueArgument)
            is MapEntryGenerator.Child -> {
                val childBuilder = scope.newName(CHILD_BUILDER_LOCAL)
                val childBuilderType = generator.child.builderTypeName
                val arguments =
                    generator.arguments.joinToCode(", ") { argument ->
                        CodeBlock.of("%N = %L", argument.parameterName, source(argument))
                    }
                body.addStatement(
                    "val %N = %L(%L)",
                    childBuilder,
                    context.type(childBuilderType),
                    arguments,
                )
                generator.blockParameterIndex?.let { index ->
                    body.addStatement(
                        "%N.invoke(%N)",
                        callable.parameters[index].name,
                        childBuilder,
                    )
                }
                val built = scope.newName("entryValue")
                if (generator.converter == null) {
                    body.addStatement("val %N = %N.$BUILD_FUNCTION()", built, childBuilder)
                } else {
                    val childValue = scope.newName("childValue")
                    body.addStatement("val %N = %N.$BUILD_FUNCTION()", childValue, childBuilder)
                    body.addStatement(
                        "val %N = %L.create(%N)",
                        built,
                        generator.converter.code(context),
                        childValue,
                    )
                }
                CodeBlock.of("%N", built)
            }
        }
    val fieldTarget =
        if (callable.receiverTypeName != null && builderTypeName != null) {
            CodeBlock.of("this@%N.%N", builderTypeName.simpleName, property.fieldName)
        } else {
            CodeBlock.of("this.%N", property.fieldName)
        }
    body.add(storeMapValue(property, key, value, fieldTarget, context))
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
                addParameter(parameterSpec(parameter, default = false, context = context))
            }
            callable.returnTypeName?.takeUnless { it == UNIT }?.let(::returns)
        }
        .addCode(body.build())
        .build()
}

/** Emits a duplicate-key-aware assignment into a map storage expression. */
internal fun storeMapValue(
    property: MapProperty,
    key: CodeBlock,
    value: CodeBlock,
    map: CodeBlock,
    context: FileContext,
): CodeBlock {
    val builder = CodeBlock.builder()
    when (property.duplicateKey) {
        MapDuplicateStrategy.Replace -> builder.addStatement("%L[%L] = %L", map, key, value)
        MapDuplicateStrategy.KeepExisting ->
            builder.addStatement("if (!%L.containsKey(%L)) %L[%L] = %L", map, key, map, key, value)
        MapDuplicateStrategy.Reject -> {
            builder.addStatement(
                "%L(!%L.containsKey(%L)) { %S }",
                context.member(REQUIRE),
                map,
                key,
                "Duplicate key for property ${property.name}.",
            )
            builder.addStatement("%L[%L] = %L", map, key, value)
        }
        MapDuplicateStrategy.Merge -> {
            val existing = CodeBlock.of("%L.getValue(%L)", map, key)
            builder.addStatement(
                "%L[%L] = if (%L.containsKey(%L)) %L else %L",
                map,
                key,
                map,
                key,
                property.mergeValues(value, existing, context),
                value,
            )
        }
    }
    return builder.build()
}
