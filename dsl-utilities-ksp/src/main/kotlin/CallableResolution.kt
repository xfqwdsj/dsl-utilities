package top.ltfan.dslutilities.ksp

import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSTypeParameter
import com.google.devtools.ksp.symbol.Modifier
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ksp.toAnnotationSpec

/** Resolves the value parameters of a callable from the perspective of the analyzed declaration. */
internal fun Checker.callableParameters(
    function: KSFunctionDeclaration,
    environment: Map<KSTypeParameter, KSType>,
): List<CallableParameter>? {
    val result = mutableListOf<CallableParameter>()
    for (parameter in function.parameters) {
        val name = parameter.name?.asString()
        if (name == null) {
            report(function, "A parameter of ${function.simpleName.asString()} has no name.")
            return null
        }
        val declared = parameter.type.resolve()
        if (declared.isError) {
            reportUnresolved(
                function,
                "A parameter type of ${function.simpleName.asString()} is not resolvable yet.",
            )
            return null
        }
        val type = substituteType(declared, environment)
        val typeName = renderTypeName(parameter, type, declared) ?: return null
        result +=
            CallableParameter(
                name = name,
                typeName = typeName,
                type = expandAliases(type),
                hasDefault = parameter.hasDefault,
                isVararg = parameter.isVararg,
                isNoInline = parameter.isNoInline,
                isCrossInline = parameter.isCrossInline,
                annotations =
                    parameter.annotations
                        .mapNotNull { annotation ->
                            if (!areAnnotationArgumentsVisible(annotation)) null
                            else annotation.toAnnotationSpec()
                        }
                        .toList(),
            )
    }
    return result
}

/** Builds a callable model shared by generated overrides, variants, and aliases. */
internal fun Checker.callableModel(
    function: KSFunctionDeclaration,
    environment: Map<KSTypeParameter, KSType>,
    annotations: List<AnnotationSpec> = declarationAnnotations(function),
): CallableModel? {
    val parameters = callableParameters(function, environment) ?: return null
    val receiverTypeName =
        function.extensionReceiver?.let { reference ->
            renderTypeName(
                reference,
                substituteType(reference.resolve(), environment),
                reference.resolve(),
            )
        }
    val returnDeclared = function.returnType?.resolve()
    val returnType = returnDeclared?.let { expandAliases(substituteType(it, environment)) }
    val returnTypeName = returnType?.let { renderTypeName(function, it, returnDeclared) }
    return CallableModel(
        name = function.simpleName.asString(),
        parameters = parameters,
        receiverTypeName = receiverTypeName,
        contextParameters = contextParameters(function, environment) ?: return null,
        returnTypeName = returnTypeName,
        returnType = returnType,
        isInfix = Modifier.INFIX in function.modifiers,
        isOperator = Modifier.OPERATOR in function.modifiers,
        isSuspend = Modifier.SUSPEND in function.modifiers,
        annotations = annotations,
    )
}
