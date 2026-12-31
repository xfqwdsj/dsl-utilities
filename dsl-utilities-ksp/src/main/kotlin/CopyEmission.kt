package top.ltfan.dslutilities.ksp

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.LambdaTypeName
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeVariableName
import com.squareup.kotlinpoet.UNIT

/** Builds the result-to-builder copy entry. */
private fun emitCopyBuilderFunction(
    names: Names,
    typeVariables: List<TypeVariableName>,
    resultTypeName: TypeName,
    builderTypeName: ClassName,
    visibility: KModifier,
    context: FileContext,
): FunSpec {
    val builderType =
        if (typeVariables.isEmpty()) builderTypeName
        else builderTypeName.withTypeArguments(typeVariables)
    return FunSpec.builder(names.copyName)
        .addModifiers(visibility)
        .addTypeVariables(typeVariables)
        .receiver(resultTypeName)
        .returns(builderType)
        .addStatement("return %L(this)", context.type(builderType))
        .build()
}

/** Builds the incremental edit entry for an immutable result. */
private fun emitEditFunction(
    names: Names,
    typeVariables: List<TypeVariableName>,
    resultTypeName: TypeName,
    blockReceiverTypeName: TypeName,
    visibility: KModifier,
    context: FileContext,
): FunSpec {
    val scope = context.scope()
    val blockName = scope.newName(BLOCK_PARAMETER)
    val builderName = scope.newName(BUILDER_LOCAL)
    val editedName = scope.newName("edited")
    return FunSpec.builder(names.editName)
        .addModifiers(visibility)
        .addTypeVariables(typeVariables)
        .receiver(resultTypeName)
        .addParameter(
            ParameterSpec.builder(
                    blockName,
                    LambdaTypeName.get(receiver = blockReceiverTypeName, returnType = UNIT),
                )
                .build(),
        )
        .returns(resultTypeName)
        .addStatement("val %N = this.%N()", builderName, names.copyName)
        .addStatement("%N.invoke(%N)", blockName, builderName)
        .addStatement("val %N = %N.$BUILD_FUNCTION()", editedName, builderName)
        .apply {
            if (names.reuseEqual) {
                addStatement("return if (%N == this) this else %N", editedName, editedName)
            } else {
                addStatement("return %N", editedName)
            }
        }
        .build()
}

/** Builds the optional invoke-shaped edit entry. */
private fun emitEditInvokeFunction(
    names: Names,
    typeVariables: List<TypeVariableName>,
    resultTypeName: TypeName,
    blockReceiverTypeName: TypeName,
    visibility: KModifier,
): FunSpec {
    val blockParameter =
        ParameterSpec.builder(
                BLOCK_PARAMETER,
                LambdaTypeName.get(receiver = blockReceiverTypeName, returnType = UNIT),
            )
            .build()
    return FunSpec.builder("invoke")
        .addModifiers(visibility, KModifier.OPERATOR)
        .addTypeVariables(typeVariables)
        .receiver(resultTypeName)
        .addParameter(blockParameter)
        .returns(resultTypeName)
        .addStatement("return this.%N(%N)", names.editName, BLOCK_PARAMETER)
        .build()
}

internal fun emitCopyFunctions(
    names: Names,
    typeVariables: List<TypeVariableName>,
    resultType: TypeName,
    builderType: ClassName,
    receiver: TypeName,
    builderVisibility: KModifier,
    resultVisibility: KModifier,
    receiverVisibility: KModifier,
    context: FileContext,
): List<FunSpec> = buildList {
    if (!names.generateCopy) return@buildList
    val copyVisibility = restrictiveVisibility(listOf(builderVisibility, resultVisibility))
    val editVisibility = restrictiveVisibility(listOf(receiverVisibility, resultVisibility))
    add(
        emitCopyBuilderFunction(
            names,
            typeVariables,
            resultType,
            builderType,
            copyVisibility,
            context,
        ),
    )
    add(emitEditFunction(names, typeVariables, resultType, receiver, editVisibility, context))
    if (names.editInvoke)
        add(emitEditInvokeFunction(names, typeVariables, resultType, receiver, editVisibility))
}
