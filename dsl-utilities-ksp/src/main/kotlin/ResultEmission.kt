package top.ltfan.dslutilities.ksp

import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.TypeVariableName

/**
 * Builds the immutable result class. Matching properties of the result supertype are overridden;
 * the constructor properties back the data class semantics of equality, copy and component
 * functions.
 */
internal fun resultType(
    resultTypeName: ClassName,
    visibility: KModifier,
    resultProperties: List<Pair<String, TypeName>>,
    supertype: TypeName?,
    overrides: Set<String>,
    typeVariables: List<TypeVariableName> = emptyList(),
    typeAnnotations: List<AnnotationSpec> = emptyList(),
): TypeSpec {
    val classModifiers = if (resultProperties.isEmpty()) listOf() else listOf(KModifier.DATA)
    val builder =
        TypeSpec.classBuilder(resultTypeName)
            .addModifiers(visibility, *classModifiers.toTypedArray())
            .addTypeVariables(typeVariables)
            .addAnnotations(typeAnnotations)
    if (resultProperties.isNotEmpty()) {
        builder.primaryConstructor(
            FunSpec.constructorBuilder()
                .apply {
                    for ([name, typeName] in resultProperties) {
                        addParameter(ParameterSpec.builder(name, typeName).build())
                    }
                }
                .build(),
        )
    }
    for ([name, typeName] in resultProperties) {
        val modifiers = mutableListOf(KModifier.PUBLIC)
        if (name in overrides) modifiers += KModifier.OVERRIDE
        builder.addProperty(
            PropertySpec.builder(name, typeName, *modifiers.toTypedArray())
                .initializer("%N", name)
                .build(),
        )
    }
    if (supertype != null) builder.addSuperinterface(supertype)
    return builder.build()
}
