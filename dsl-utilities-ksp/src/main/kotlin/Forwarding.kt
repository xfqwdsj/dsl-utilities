package top.ltfan.dslutilities.ksp

import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.ContextParameter
import com.squareup.kotlinpoet.ExperimentalKotlinPoetApi
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeVariableName
import com.squareup.kotlinpoet.UNIT
import com.squareup.kotlinpoet.joinToCode

internal fun List<CallableParameter>.trailingDefaults(
    defaults: Map<String, String>,
): List<CallableParameter> = takeLastWhile { it.hasDefault && it.name !in defaults }

/** Shorter overloads let Kotlin evaluate the original default expressions. */
@OptIn(ExperimentalKotlinPoetApi::class)
internal fun CallableModel.forwarders(
    entryName: String,
    visibility: KModifier,
    context: FileContext,
    receiver: TypeName? = receiverTypeName,
    owner: TypeName? = null,
    typeVariables: List<TypeVariableName> = emptyList(),
    entryAnnotations: List<AnnotationSpec> = annotations,
    fixed: CallableParameter? = null,
    fixedValue: CodeBlock? = null,
    defaults: Map<String, String> = emptyMap(),
): List<FunSpec> {
    val scope = context.scope()
    parameters.forEach { scope.register(it.name) }
    contextParameters.filter { it.name != "_" }.forEach { scope.register(it.name) }
    val contexts = contextParameters.map {
        if (it.name == "_") ContextParameter(scope.newName("ctx"), it.type) else it
    }
    val memberAlias = fixed == null && receiver != null && receiverTypeName == null
    val target =
        when {
            owner != null -> CodeBlock.of("(this as %T).%N", owner, name)
            receiver != null -> CodeBlock.of("this.%N", name)
            else -> context.member(MemberName(context.generatedPackage, name))
        }
    fun forward(inputs: List<CallableParameter>): FunSpec {
        val included = parameters.filter { it == fixed || it in inputs }
        val named = fixed == null || included.any { it.isVararg } || included != parameters
        val arguments =
            included.joinToCode(", ") {
                val value =
                    if (it == fixed) requireNotNull(fixedValue) else CodeBlock.of("%N", it.name)
                if (named) CodeBlock.of("%N = %L", it.name, value) else value
            }
        val call = CodeBlock.of("%L(%L)", target, arguments)
        val expression =
            if (contexts.isEmpty()) call
            else {
                val values = contexts.joinToCode(", ") { CodeBlock.of("%N", it.name) }
                CodeBlock.of("%L(%L) { %L }", context.member(CONTEXT), values, call)
            }
        return FunSpec.builder(entryName)
            .addModifiers(visibility)
            .addTypeVariables(typeVariables)
            .addAnnotations(entryAnnotations)
            .apply {
                receiver?.let(::receiver)
                if (isSuspend) addModifiers(KModifier.SUSPEND)
                if (isInfix && inputs.size == 1) addModifiers(KModifier.INFIX)
                contextParameters(contexts)
                for (input in inputs) {
                    val spec = parameterSpec(input, default = true, context = context)
                    val default = defaults[input.name]
                    addParameter(
                        if (default == null) spec
                        else spec.toBuilder().defaultValue("%L", default).build(),
                    )
                }
                if (returnTypeName == null || (returnTypeName == UNIT && !memberAlias))
                    addStatement("%L", expression)
                else {
                    returns(returnTypeName)
                    addStatement("return %L", expression)
                }
            }
            .build()
    }
    return buildList {
        val inputs = parameters.filter { it != fixed }
        for (count in 0..inputs.trailingDefaults(defaults).size) {
            add(forward(inputs.dropLast(count)))
        }
    }
}
