package top.ltfan.dslutilities.ksp

import com.google.devtools.ksp.getAllSuperTypes
import com.google.devtools.ksp.getVisibility
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.Visibility
import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.LIST
import com.squareup.kotlinpoet.MAP
import com.squareup.kotlinpoet.NameAllocator
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.SET
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.ksp.toClassName
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets

/**
 * Generates the code for one spec. Returns `false` when the spec should be deferred to a later
 * round because it only references unresolvable types; diagnostics for genuine errors are reported
 * before returning `true`.
 */
internal fun DslProcessor.generate(spec: KSClassDeclaration, resolver: Resolver): Boolean {
    val specName = spec.simpleName.asString()
    val packageName = spec.packageName.asString()
    val annotation = spec.annotation(DSL_BUILDER_ANNOTATION)
    val names = Names.of(specName, annotation)

    if (spec.classKind != ClassKind.INTERFACE) {
        logger.error(
            "@DslBuilder applies to interfaces, but $specName is a ${spec.classKind}.",
            spec,
        )
        return true
    }
    if ((names.generateResult && names.resultName == specName) || names.builderName == specName) {
        val reused =
            listOfNotNull(
                "resultName".takeIf { names.generateResult && names.resultName == specName },
                "builderName".takeIf { names.builderName == specName },
            )
        logger.error(
            "@DslBuilder of $specName must not reuse the interface name for ${reused.joinToString(" and ")}.",
            spec,
        )
        return true
    }
    if (names.generateResult && names.resultName == names.builderName) {
        logger.error("The result and builder names of $specName must differ from each other.", spec)
        return true
    }
    if (!names.generateFunction && names.functionName.isNotEmpty()) {
        logger.error("@DslBuilder.functionName of $specName requires generateFunction.", spec)
        return true
    }
    val invalidNames =
        listOfNotNull(
            "resultName (${names.resultName})"
                .takeIf { names.generateResult && !isSimpleIdentifier(names.resultName) },
            "builderName (${names.builderName})".takeIf { !isSimpleIdentifier(names.builderName) },
        )
    if (invalidNames.isNotEmpty()) {
        logger.error(
            "@DslBuilder of $specName must use a simple identifier for ${invalidNames.joinToString(" and ")}.",
            spec,
        )
        return true
    }
    if (names.generateFunction && !isSimpleIdentifier(names.functionName)) {
        logger.error("@DslBuilder.functionName of $specName must be a simple identifier.", spec)
        return true
    }
    if (
        names.generateCopy &&
            (!isSimpleIdentifier(names.copyName) || !isSimpleIdentifier(names.editName))
    ) {
        logger.error(
            "@DslBuilder.copyName and editName of $specName must be simple identifiers.",
            spec,
        )
        return true
    }

    val checker = Checker(resolver, logger, packageName)
    val requireConfiguration = annotation?.boolean("requireConfiguration") == true
    val specQualifiedName = spec.qualifiedName?.asString()
    if (specQualifiedName == null) {
        checker.report(
            spec,
            "@DslBuilder applies to declarations with a qualified name, but $specName is local or anonymous.",
        )
        return handled(checker)
    }
    val specClassName = spec.toClassName()
    val typeVariables = typeVariables(spec)
    val specTypeName = specClassName.withTypeArguments(typeVariables)
    val buildHook = checker.buildHook(spec, annotation?.type("buildHook"))
    val visibility = effectiveVisibility(spec, checker) ?: return handled(checker)
    val resolvedResult =
        resolveResultMode(
            spec,
            typeVariables,
            annotation,
            names.generateResult,
            checker,
        ) ?: return handled(checker)
    val scopeType = annotation?.type("scope")?.takeUnless { it.isUnit() }
    val scopeDeclaration: KSClassDeclaration? =
        if (scopeType == null) {
            null
        } else {
            if (scopeType.isError) {
                checker.reportUnresolved(spec, "@DslBuilder.scope is not resolvable yet.")
                return handled(checker)
            }
            val declaration = checker.expandAliases(scopeType).declaration as? KSClassDeclaration
            if (declaration?.classKind != ClassKind.INTERFACE) {
                checker.report(spec, "@DslBuilder.scope must reference an interface.")
                return handled(checker)
            }
            val scopeName = declaration.qualifiedName?.asString()
            val implemented =
                declaration.qualifiedName == spec.qualifiedName ||
                    spec.getAllSuperTypes().any {
                        it.declaration.qualifiedName?.asString() == scopeName
                    }
            if (!implemented) {
                checker.report(
                    spec,
                    "@DslBuilder.scope ${declaration.simpleName.asString()} must be implemented by ${spec.simpleName.asString()}.",
                )
                return handled(checker)
            }
            if (
                declaration.typeParameters.isNotEmpty() &&
                    declaration.typeParameters.size != typeVariables.size
            ) {
                checker.report(
                    spec,
                    "@DslBuilder.scope ${declaration.simpleName.asString()} must have the same number of type parameters as ${spec.simpleName.asString()}.",
                )
                return handled(checker)
            }
            declaration
        }
    val scopeVisibility =
        scopeDeclaration?.let { effectiveVisibility(it, checker) ?: return handled(checker) }
            ?: visibility
    val blockReceiverTypeName =
        if (scopeDeclaration == null) {
            specTypeName
        } else {
            val base = scopeDeclaration.toClassName()
            if (scopeDeclaration.typeParameters.isEmpty()) base
            else base.withTypeArguments(typeVariables)
        }
    val memberOwnerTypeName = if (scopeDeclaration != null) specTypeName else null

    val requiredProperties = mutableListOf<RequiredProperty>()
    val valueProperties = mutableListOf<ValueProperty>()
    val listProperties = mutableListOf<ListProperty>()
    val mapProperties = mutableListOf<MapProperty>()
    val setProperties = mutableListOf<SetProperty>()
    val childScopes = mutableListOf<ChildScope>()
    val propertyAliases = mutableListOf<PropertyAliasSpec>()
    val functionAliases = mutableListOf<FunctionAliasSpec>()
    val hierarchy = Hierarchy(checker, reportedStarProjections)
    val specProperties = hierarchy.allProperties(spec)
    for (member in specProperties) {
        val property = member.declaration
        val name = property.simpleName.asString()
        val dslValue = property.annotation(DSL_VALUE_ANNOTATION)
        val dslList = property.annotation(DSL_LIST_ANNOTATION)
        val dslMap = property.annotation(DSL_MAP_ANNOTATION)
        val dslSet = property.annotation(DSL_SET_ANNOTATION)
        val dslChild = property.annotation(DSL_CHILD_ANNOTATION)

        if (
            dslValue?.string("resultName")?.isNotEmpty() == true ||
                dslList?.string("resultName")?.isNotEmpty() == true ||
                dslMap?.string("resultName")?.isNotEmpty() == true ||
                dslSet?.string("resultName")?.isNotEmpty() == true
        ) {
            checker.report(
                property,
                "DSL resultName arguments apply to functions; property $name uses its own name.",
            )
            continue
        }

        if (!hierarchy.isAbstract(property)) {
            if (dslValue != null || dslList != null || dslMap != null || dslSet != null) {
                checker.report(
                    property,
                    "Property $name must be abstract for DSL annotations to generate its accessors.",
                )
            }
            continue
        }
        if (property.contextParameters.isNotEmpty()) {
            checker.report(
                property,
                "Property $name requires context parameters. Declare a DSL function instead.",
            )
            continue
        }
        if (property.extensionReceiver != null) {
            checker.report(property, "Property $name must not declare an extension receiver.")
            continue
        }
        if (listOfNotNull(dslValue, dslList, dslMap, dslSet).size > 1) {
            checker.report(
                property,
                "Property $name must have exactly one of @DslValue, @DslList, @DslMap, or @DslSet.",
            )
            continue
        }
        if (
            dslChild != null &&
                (dslValue == null ||
                    !property.isMutable ||
                    dslList != null ||
                    dslMap != null ||
                    dslSet != null)
        ) {
            checker.report(
                property,
                "@DslChild property $name must be a mutable @DslValue property.",
            )
            continue
        }
        val declarationType = property.type.resolve()
        val type = checker.substituteType(declarationType, member.environment)
        var aliasTypeName: TypeName? = null
        if (dslList != null) {
            listProperty(name, property, type, declarationType, dslList, checker)?.let {
                aliasTypeName = it.typeName
                listProperties += it
            }
        } else if (dslMap != null) {
            mapProperty(name, property, type, declarationType, dslMap, checker)?.let {
                aliasTypeName = it.typeName
                mapProperties += it
            }
        } else if (dslSet != null) {
            setProperty(name, property, type, declarationType, dslSet, checker)?.let {
                aliasTypeName = it.typeName
                setProperties += it
            }
        } else if (!property.isMutable) {
            requiredProperty(
                    name,
                    property,
                    type,
                    declarationType,
                    dslValue,
                    checker,
                )
                ?.let {
                    aliasTypeName = it.typeName
                    requiredProperties += it
                }
        } else if (dslValue != null) {
            valueProperty(name, property, type, declarationType, dslValue, checker)?.let { resolved
                ->
                aliasTypeName = resolved.typeName
                if (dslChild != null) {
                    resolved.propertyChild =
                        resolvePropertyChild(
                            property,
                            name,
                            resolved.type,
                            resolved.typeName,
                            dslChild,
                            checker,
                        )
                }
                valueProperties += resolved
            }
        } else {
            checker.report(
                property,
                "Property $name must be annotated with @DslValue, @DslList, @DslMap, or @DslSet.",
            )
        }
        val resolvedAliasType = aliasTypeName
        if (resolvedAliasType != null) {
            for (aliasAnnotation in property.annotations(DSL_ALIAS_ANNOTATION)) {
                val aliasName = aliasAnnotation.string("name")
                if (aliasName == null || !isSimpleIdentifier(aliasName)) {
                    checker.report(
                        property,
                        "@DslAlias on property $name must use a simple identifier.",
                    )
                } else if (aliasName == name) {
                    checker.report(
                        property,
                        "@DslAlias on property $name must differ from the property name.",
                    )
                } else {
                    val [propertyAnnotations, getterAnnotations] =
                        checker.splitPropertyAnnotations(checker.declarationAnnotations(property))
                    propertyAliases +=
                        PropertyAliasSpec(
                            name = aliasName,
                            targetName = name,
                            typeName = resolvedAliasType,
                            mutable = property.isMutable,
                            annotations = propertyAnnotations,
                            getterAnnotations = getterAnnotations,
                        )
                }
            }
        }
    }

    val abstractFunctions = hierarchy.abstractFunctions(spec)
    val specMemberNames =
        specProperties.mapTo(mutableSetOf()) { it.declaration.simpleName.asString() }
    for (member in hierarchy.allFunctions(spec)) {
        val function = member.declaration
        specMemberNames += function.simpleName.asString()
        if (!function.isAbstract) {
            if (
                function.annotation(DSL_CHILD_ANNOTATION) != null ||
                    function.annotation(DSL_VALUE_ANNOTATION) != null ||
                    function.annotation(DSL_LIST_ANNOTATION) != null ||
                    function.annotation(DSL_MAP_ANNOTATION) != null ||
                    function.annotation(DSL_SET_ANNOTATION) != null
            ) {
                checker.report(
                    function,
                    "Annotated DSL function ${function.simpleName.asString()} declares a body; declare it abstract so the processor can generate the body.",
                )
            }
        }
        if (function.getVisibility() == Visibility.PRIVATE) continue
        val aliasAnnotations = function.annotations(DSL_ALIAS_ANNOTATION)
        if (aliasAnnotations.isNotEmpty()) {
            val name = function.simpleName.asString()
            if (function.extensionReceiver != null) {
                checker.report(
                    function,
                    "@DslAlias on DslBuilder function $name requires a function without an extension receiver; annotate the top-level function instead.",
                )
            } else {
                val callable = checker.callableModel(function, member.environment)
                if (callable != null) {
                    for (aliasAnnotation in aliasAnnotations) {
                        val aliasName = aliasAnnotation.string("name")
                        when {
                            aliasName == null || !isSimpleIdentifier(aliasName) ->
                                checker.report(
                                    function,
                                    "@DslAlias on function $name must use a simple identifier.",
                                )

                            aliasName == name ->
                                checker.report(
                                    function,
                                    "@DslAlias on function $name must differ from the function name.",
                                )

                            else -> functionAliases += FunctionAliasSpec(aliasName, callable)
                        }
                    }
                }
            }
        }
        if (
            function.simpleName.asString() == BUILD_FUNCTION &&
                function.parameters.isEmpty() &&
                function.contextParameters.isEmpty() &&
                function.extensionReceiver == null
        ) {
            checker.report(
                function,
                "The generated builder declares $BUILD_FUNCTION() to return the built result, so the DSL function $BUILD_FUNCTION() must take a parameter or use another name.",
            )
        }
    }
    for (member in abstractFunctions) {
        val function = member.declaration
        val name = function.simpleName.asString()
        val childAnnotation = function.annotation(DSL_CHILD_ANNOTATION)
        val valueAnnotation = function.annotation(DSL_VALUE_ANNOTATION)
        val listAnnotation = function.annotation(DSL_LIST_ANNOTATION)
        val mapAnnotation = function.annotation(DSL_MAP_ANNOTATION)
        val setAnnotation = function.annotation(DSL_SET_ANNOTATION)
        if (
            listOfNotNull(
                    childAnnotation,
                    valueAnnotation,
                    listAnnotation,
                    mapAnnotation,
                    setAnnotation,
                )
                .size > 1
        ) {
            checker.report(function, "Function $name must have exactly one DSL annotation.")
        } else
            when {
                childAnnotation != null ->
                    childScope(name, function, member.environment, checker)?.let(childScopes::add)

                valueAnnotation != null ->
                    valueFunction(function, member.environment, valueAnnotation, checker)
                        ?.let(
                            valueProperties::add,
                        )

                listAnnotation != null ->
                    resolveListEntry(function, member.environment, listAnnotation, checker)?.let {
                        resolved ->
                        val existing = listProperties.firstOrNull { it.name == resolved.resultName }
                        if (existing == null) {
                            listProperties += resolved.property
                        } else if (
                            !checker.sameType(
                                existing.elementType,
                                resolved.property.elementType,
                            )
                        ) {
                            checker.report(
                                function,
                                "List entry ${function.simpleName.asString()} targets ${resolved.resultName} with an incompatible element type.",
                            )
                        } else {
                            existing.entries += resolved.property.entries
                        }
                    }

                mapAnnotation != null ->
                    mapFunction(function, member.environment, mapAnnotation, checker)?.let {
                        resolved ->
                        val existing = mapProperties.firstOrNull { it.name == resolved.resultName }
                        if (existing == null) {
                            mapProperties += resolved.property
                        } else if (
                            !checker.sameType(
                                existing.keyType,
                                resolved.property.keyType,
                            ) ||
                                !checker.sameType(
                                    existing.valueType,
                                    resolved.property.valueType,
                                )
                        ) {
                            checker.report(
                                function,
                                "Map entry ${function.simpleName.asString()} targets ${resolved.resultName} with incompatible key or value types.",
                            )
                        } else {
                            existing.entries += resolved.property.entries
                        }
                    }

                setAnnotation != null ->
                    setFunction(function, member.environment, setAnnotation, checker)?.let {
                        resolved ->
                        val existing = setProperties.firstOrNull { it.name == resolved.resultName }
                        if (existing == null) {
                            setProperties += resolved.property
                        } else if (
                            !checker.sameType(
                                existing.elementType,
                                resolved.property.elementType,
                            )
                        ) {
                            checker.report(
                                function,
                                "Set entry ${function.simpleName.asString()} targets ${resolved.resultName} with an incompatible element type.",
                            )
                        } else {
                            existing.entries += resolved.property.entries
                        }
                    }

                else ->
                    checker.report(
                        function,
                        "Function $name must be annotated with @DslChild, @DslValue, @DslList, @DslMap, or @DslSet.",
                    )
            }
    }

    for ([name, scopes] in childScopes.groupBy { it.name }) {
        if (scopes.size > 1) {
            checker.report(
                spec,
                "DslBuilder interface $specName overloads child-scope function $name; child scopes require distinct names.",
            )
        }
    }

    val resultNames = buildList {
        requiredProperties.mapTo(this) { it.name }
        valueProperties.mapTo(this) { it.name }
        listProperties.mapTo(this) { it.name }
        mapProperties.mapTo(this) { it.name }
        setProperties.mapTo(this) { it.name }
        childScopes.mapTo(this) { it.name }
    }
    for ([name, count] in resultNames.groupingBy { it }.eachCount()) {
        if (count > 1)
            checker.report(spec, "Result property $name is produced by multiple DSL members.")
    }
    val generatedPropertyNames = buildSet {
        addAll(requiredProperties.map { it.name })
        addAll(valueProperties.map { it.name })
        addAll(listProperties.map { it.name })
        addAll(mapProperties.map { it.name })
        addAll(setProperties.map { it.name })
    }
    for (scope in childScopes) {
        if (scope.name in generatedPropertyNames) {
            checker.report(
                spec,
                "@DslChild function ${scope.name} conflicts with a DSL property of the same name.",
            )
        }
    }

    val memberNames =
        hierarchy.functionNames(spec) + specProperties.map { it.declaration.simpleName.asString() }
    val childOwners = mutableMapOf<String, String>()
    val scopeOwners = mutableMapOf<String, String>()
    for (property in listProperties) {
        if (property.scopeName.isNotEmpty()) {
            val previous = scopeOwners.putIfAbsent(property.scopeName, property.name)
            if (previous != null || property.scopeName in hierarchy.functionNames(spec)) {
                checker.report(
                    spec,
                    "Named list scope ${property.scopeName} conflicts with another DSL function.",
                )
            }
        }
        for (child in property.children) {
            if (property.scopeName.isEmpty() && child.functionName in memberNames) {
                checker.report(
                    spec,
                    "Child helper ${child.functionName} of @DslList property ${property.name} conflicts with a DSL member.",
                )
            }
            val previousOwner =
                if (property.scopeName.isEmpty())
                    childOwners.putIfAbsent(child.functionName, property.name)
                else null
            if (previousOwner != null && previousOwner != property.name) {
                checker.report(
                    spec,
                    "DslList properties $previousOwner and ${property.name} both generate child helper ${child.functionName}.",
                )
            }
        }
    }
    for (name in scopeOwners.keys.intersect(childOwners.keys)) {
        checker.report(spec, "Named list scope $name conflicts with an unscoped child helper.")
    }
    for (property in mapProperties) {
        if (property.scopeName.isEmpty()) continue
        val previous = scopeOwners.putIfAbsent(property.scopeName, property.name)
        if (previous != null || property.scopeName in hierarchy.functionNames(spec)) {
            checker.report(
                spec,
                "Named collection scope ${property.scopeName} conflicts with another DSL function.",
            )
        }
    }
    for (property in setProperties) {
        if (property.scopeName.isEmpty()) continue
        val previous = scopeOwners.putIfAbsent(property.scopeName, property.name)
        if (previous != null || property.scopeName in hierarchy.functionNames(spec)) {
            checker.report(
                spec,
                "Named collection scope ${property.scopeName} conflicts with another DSL function.",
            )
        }
    }

    if (typeVariables.isNotEmpty()) {
        propertyAliases.firstOrNull()?.let { alias ->
            checker.report(
                spec,
                "Property alias ${alias.name} cannot be generated for generic DslBuilder $specName; use a function alias instead.",
            )
        }
    }
    if (names.generateCopy) {
        mapProperties
            .firstOrNull {
                it.childBuildMode && (it.converter != null || it.child?.copyFunctionName == null)
            }
            ?.let { property ->
                checker.report(
                    spec,
                    "Generated copy requires a converter-free builder-valued map child with copy helpers for property ${property.name}.",
                )
            }
    }
    if (!checker.valid) return handled(checker)

    val resultSupertype = resolveResultSupertype(spec, annotation, checker, checkSubclassing = true)
    if (!checker.valid) return handled(checker)
    val supertypeTypeName = resultSupertype?.typeName
    val supertypeOverrides = mutableSetOf<String>()
    val resultProperties = buildList {
        requiredProperties.forEach { add(it.name to it.typeName) }
        valueProperties.forEach { add(it.name to it.typeName) }
        listProperties.forEach { add(it.name to LIST.parameterizedBy(it.elementTypeName)) }
        mapProperties.forEach {
            add(it.name to MAP.parameterizedBy(it.keyTypeName, it.valueTypeName))
        }
        setProperties.forEach { add(it.name to SET.parameterizedBy(it.elementTypeName)) }
        childScopes.forEach { add(it.name to it.child.resultTypeName) }
    }
    val resolvedResultPropertyTypes = buildMap {
        for (property in requiredProperties) put(property.name, property.type)
        for (property in valueProperties) put(property.name, property.type)
        for (property in listProperties) put(
            property.name,
            checker.immutableListType(property.elementType),
        )
        for (property in mapProperties) put(
            property.name,
            checker.immutableMapType(property.keyType, property.valueType),
        )
        for (property in setProperties) put(
            property.name,
            checker.immutableSetType(property.elementType),
        )
        // A child scope's property type is the generated concrete result
        // class, which is not resolvable while it is generated. Its declared
        // result supertype (when any) carries the assignability; the special
        // case in `acceptsChildResult` covers the rest.
        for (property in childScopes) put(property.name, property.child.resultSupertype)
    }

    // The generated result constructor takes every result property; a child
    // property carries a generated result class, which existing declarations
    // cannot name, so that position stays out of constructor comparisons.
    val childScopeNames = childScopes.mapTo(mutableSetOf()) { it.name }
    val constructorTypes = resultProperties.map { [name] ->
        if (name in childScopeNames) null else resolvedResultPropertyTypes[name]
    }

    if (resultSupertype != null) {
        val supertypeDeclaration = resultSupertype.declaration
        val childScopesByName = childScopes.associateBy { it.name }
        val resultPropertyTypes = resultProperties.toMap()
        for (member in hierarchy.allProperties(supertypeDeclaration)) {
            val property = member.declaration
            if (property.getVisibility() == Visibility.PRIVATE) continue
            val name = property.simpleName.asString()
            if (property.extensionReceiver != null || property.contextParameters.isNotEmpty()) {
                if (hierarchy.isAbstract(property)) {
                    checker.report(
                        spec,
                        "The result supertype ${supertypeDeclaration.simpleName.asString()} declares property $name, which the generated result cannot implement.",
                    )
                }
                continue
            }
            val expectedType = checker.substituteType(property.type.resolve(), member.environment)
            val rendered = checker.renderTypeName(property, expectedType) ?: break
            val provided = resultPropertyTypes[name]
            val resolvedProvided = resolvedResultPropertyTypes[name]
            val compatible =
                provided == rendered ||
                    resolvedProvided?.let(expectedType::isAssignableFrom) == true ||
                    childScopesByName[name]?.let {
                        acceptsChildResult(expectedType, it.child, checker)
                    } == true
            when {
                // Result properties are read-only constructor values: a
                // mutable supertype member can never be overridden by one,
                // and an abstract one cannot be inherited either.
                property.isMutable && (provided != null || hierarchy.isAbstract(property)) ->
                    checker.report(
                        spec,
                        "The result supertype ${supertypeDeclaration.simpleName.asString()} declares mutable property $name, which the generated result cannot override.",
                    )

                // A concrete supertype property keeps its default when the
                // DSL does not provide a member of the same name; an
                // abstract one has no default and must be provided.
                provided == null && hierarchy.isAbstract(property) ->
                    checker.report(
                        spec,
                        "The result supertype ${supertypeDeclaration.simpleName.asString()} declares property $name, which the DslBuilder interface does not provide.",
                    )

                provided == null -> Unit

                !compatible ->
                    checker.report(
                        spec,
                        "Property $name of the result supertype has type $rendered, but the DslBuilder interface provides $provided.",
                    )

                else -> supertypeOverrides += name
            }
        }
        for (member in hierarchy.allFunctions(supertypeDeclaration)) {
            val function = member.declaration
            if (function.getVisibility() == Visibility.PRIVATE) continue
            if (function.extensionReceiver != null || function.contextParameters.isNotEmpty()) {
                if (function.isAbstract) {
                    checker.report(
                        spec,
                        "The result supertype ${supertypeDeclaration.simpleName.asString()} declares function ${function.simpleName.asString()}, which the generated result cannot implement.",
                    )
                }
                continue
            }
            val name = function.simpleName.asString()
            val componentIndex =
                name.removePrefix("component").toIntOrNull()?.takeIf { name == "component$it" }
            val parameters =
                function.parameters.map { parameter ->
                    checker.substituteType(parameter.type.resolve(), member.environment)
                }
            val returnType =
                function.returnType?.resolve()?.let {
                    checker.substituteType(it, member.environment)
                }
            // A `componentK` declaration shares the name and the empty
            // parameter list of the synthesized member for the K-th result
            // property; the synthesized `copy` carries default values and
            // cannot override a declaration with the same parameter types.
            val componentPosition = componentIndex?.takeIf { it in 1..resultProperties.size }
            val componentProperty =
                if (function.typeParameters.isEmpty() && parameters.isEmpty()) {
                    componentPosition?.let { resultProperties[it - 1] }
                } else {
                    null
                }
            val synthesizedCopy =
                name == "copy" &&
                    function.typeParameters.isEmpty() &&
                    parameters.size == resultProperties.size &&
                    parameters.zip(resultProperties).all { [parameter, property] ->
                        property.first !in childScopesByName &&
                            resolvedResultPropertyTypes[property.first]?.let {
                                checker.sameType(
                                    parameter,
                                    it,
                                )
                            } == true
                    }
            val implementable =
                when {
                    componentProperty != null -> {
                        val provided =
                            if (componentProperty.first in childScopesByName) {
                                childScopesByName
                                    .getValue(componentProperty.first)
                                    .child
                                    .resultSupertype
                            } else {
                                resolvedResultPropertyTypes[componentProperty.first]
                            }
                        returnType != null &&
                            (provided?.let(returnType::isAssignableFrom) == true ||
                                (provided == null && returnType.declaration.isClass(ANY)))
                    }

                    name == "equals" && function.typeParameters.isEmpty() && parameters.size == 1 ->
                        parameters.single().isMarkedNullable &&
                            parameters.single().declaration.isClass(ANY)

                    (name == "hashCode" || name == "toString") &&
                        function.typeParameters.isEmpty() &&
                        parameters.isEmpty() -> true

                    else -> false
                }
            when {
                function.isAbstract && !implementable ->
                    checker.report(
                        spec,
                        "The result supertype ${supertypeDeclaration.simpleName.asString()} declares function $name, which the generated result cannot implement.",
                    )

                !function.isAbstract &&
                    (synthesizedCopy ||
                        (componentPosition != null && parameters.isEmpty() && !implementable)) ->
                    checker.report(
                        spec,
                        "The result supertype ${supertypeDeclaration.simpleName.asString()} declares function $name, which conflicts with the generated data class member $name.",
                    )
            }
        }
    }
    if (!checker.valid) return handled(checker)
    val requestedResultVisibility = annotation.requestedVisibility("resultVisibility", visibility)
    val resultVisibility =
        if (names.generateResult) {
            restrictiveVisibility(
                listOfNotNull(
                    requestedResultVisibility,
                    resultSupertype?.visibility,
                    *childScopes.map { it.child.resultVisibility }.toTypedArray(),
                ),
            )
        } else {
            restrictiveVisibility(
                listOfNotNull(
                    requestedResultVisibility,
                    resolvedResult.visibility,
                    *childScopes.map { it.child.resultVisibility }.toTypedArray(),
                ),
            )
        }
    val builderVisibility =
        restrictiveVisibility(
            listOf(
                annotation.requestedVisibility("builderVisibility", visibility),
                visibility,
                scopeVisibility,
            ),
        )
    val blockReceiverVisibility = if (scopeDeclaration != null) scopeVisibility else visibility
    val functionVisibility =
        restrictiveVisibility(
            listOf(
                annotation.requestedVisibility("functionVisibility", visibility),
                blockReceiverVisibility,
                resultVisibility,
            ),
        )
    val inlineAllowed = builderVisibility == KModifier.PUBLIC

    // Every generated name is registered in the file context, which backs
    // both the uniqueness of generated names and the aliasing of
    // references that would otherwise be captured.
    val context =
        FileContext(
            declarationsInPackage(resolver, packageName).mapTo(mutableSetOf()) {
                it.simpleName.asString()
            },
            packageName,
        )
    specMemberNames.forEach(context::register)
    propertyAliases.forEach { context.register(it.name) }
    functionAliases.forEach { context.register(it.name) }
    context.registerType(names.builderName)
    if (names.generateResult) context.registerType(names.resultName)
    if (names.functionName.isNotEmpty()) context.register(names.functionName)
    if (names.generateCopy) {
        context.register(names.copyName)
        context.register(names.editName)
    }
    for (property in listProperties) {
        for (child in property.children) context.register(child.functionName)
    }
    for (property in mapProperties) {
        property.child?.let { child ->
            context.register(property.entryName.takeIf { it.isNotEmpty() } ?: child.elementName)
        }
        property.children.forEach { context.register(it.elementName) }
    }
    for (property in valueProperties) {
        property.contextParameters.forEach { context.register(it.name) }
        property.setterParameterName?.let(context::register)
    }
    for (property in listProperties) {
        property.contextParameters.forEach { context.register(it.name) }
    }
    for (scope in childScopes) scope.contextParameters.forEach { context.register(it.name) }
    for (property in valueProperties) {
        property.fieldName = context.fileName("${property.name}Field")
        if (property.required)
            property.isSetFieldName = context.fileName("${property.fieldName}IsSet")
    }
    for (property in listProperties) {
        property.fieldName = context.fileName("${property.name}Field")
        if (property.scopeName.isNotEmpty()) {
            property.scopeTypeName =
                ClassName(
                    packageName,
                    "${names.builderName}${property.name.replaceFirstChar { it.uppercase() }}Scope",
                )
            context.registerType(property.scopeTypeName!!.simpleName)
            context.register(property.scopeName)
        }
    }
    for (property in mapProperties) {
        property.fieldName = context.fileName("${property.name}Field")
        if (property.scopeName.isNotEmpty()) {
            property.scopeTypeName =
                ClassName(
                    packageName,
                    "${names.builderName}${property.name.replaceFirstChar { it.uppercase() }}Scope",
                )
            context.registerType(property.scopeTypeName!!.simpleName)
            context.register(property.scopeName)
        }
    }
    for (property in setProperties) {
        property.fieldName = context.fileName("${property.name}Field")
        if (property.scopeName.isNotEmpty()) {
            property.scopeTypeName =
                ClassName(
                    packageName,
                    "${names.builderName}${property.name.replaceFirstChar { it.uppercase() }}Scope",
                )
            context.registerType(property.scopeTypeName!!.simpleName)
            context.register(property.scopeName)
        }
    }
    for (scope in childScopes) {
        // The scope parameters and the block name are in scope inside the
        // generated child function, so the backing field must not reuse
        // one of them.
        scope.parameters.forEach { context.register(it.name) }
        context.register(scope.blockName)
        val scopeNames = NameAllocator()
        scope.parameters.forEach { scopeNames.newName(it.name) }
        scopeNames.newName(scope.blockName)
        scope.fieldName = context.fileName(scopeNames.newName("${scope.name}Field"))
    }
    for (property in listProperties) {
        for (child in property.children) {
            child.required.forEach { context.register(it.name) }
        }
    }
    GENERATED_NAMES.forEach(context::register)

    val builderTypeName = names.builderType(packageName)
    val resultClassName = names.resultType(packageName)
    val resultTypeName =
        if (names.generateResult) resultClassName.withTypeArguments(typeVariables)
        else resolvedResult.typeName
    if (!names.generateResult && resolvedResult.factory == null) {
        val declaration = resolvedResult.declaration
        if (
            declaration == null ||
                !checker.validateExternalResultConstructor(
                    spec,
                    declaration,
                    resolvedResultPropertyTypes,
                )
        ) {
            return handled(checker)
        }
    }
    reserveGeneratedNames(
        spec,
        resolver,
        names,
        packageName,
        specQualifiedName,
        requiredProperties,
        listProperties,
        constructorTypes,
        checker,
    )
    if (!checker.valid) return handled(checker)
    val useAnnotations = checker.useAnnotations(spec)
    val markerType = annotation?.type("marker")?.takeUnless { it.isUnit() }
    val markerAnnotation =
        if (markerType == null) {
            null
        } else {
            if (markerType.isError) {
                checker.reportUnresolved(spec, "@DslBuilder.marker is not resolvable yet.")
                return handled(checker)
            }
            val markerDeclaration =
                checker.expandAliases(markerType).declaration as? KSClassDeclaration
            if (markerDeclaration == null || !checker.isVisible(markerDeclaration)) {
                checker.report(
                    spec,
                    "@DslBuilder.marker must reference a visible annotation class.",
                )
                return handled(checker)
            }
            AnnotationSpec.builder(markerDeclaration.toClassName()).build()
        }
    val markerAnnotations = listOfNotNull(markerAnnotation)
    val builderAnnotations =
        mergeAnnotations(
            listOf(
                useAnnotations,
                checker.carrierAnnotations(
                    spec,
                    "@DslBuilder.builderAnnotations",
                    annotation?.typeArray("builderAnnotations").orEmpty(),
                ),
                markerAnnotations,
            ),
        )
    val resultAnnotations =
        mergeAnnotations(
            listOf(
                checker.carrierAnnotations(
                    spec,
                    "@DslBuilder.resultAnnotations",
                    annotation?.typeArray("resultAnnotations").orEmpty(),
                ),
            ),
        )
    val functionAnnotations =
        mergeAnnotations(
            listOf(
                checker.carrierAnnotations(
                    spec,
                    "@DslBuilder.functionAnnotations",
                    annotation?.typeArray("functionAnnotations").orEmpty(),
                ),
            ),
        )
    val builderType =
        emitBuilderType(
            specTypeName,
            builderTypeName,
            typeVariables,
            resultTypeName,
            builderVisibility,
            restrictiveVisibility(listOf(builderVisibility, resultVisibility)),
            requiredProperties,
            valueProperties,
            listProperties,
            childScopes,
            buildHook,
            context,
            mapProperties = mapProperties,
            setProperties = setProperties,
            factory = if (names.generateResult) null else resolvedResult.factory,
            generateCopy = names.generateCopy,
            copySourceTypeName = resultTypeName,
            typeAnnotations = builderAnnotations,
        )
    val resultTypeSpec =
        if (names.generateResult) {
            resultType(
                resultClassName,
                resultVisibility,
                resultProperties,
                supertypeTypeName,
                supertypeOverrides,
                typeVariables,
                typeAnnotations = resultAnnotations,
            )
        } else {
            null
        }
    val mergeFunction =
        spec.annotation(DSL_MERGEABLE_ANNOTATION)?.let { mergeAnnotation ->
            val sourceByName = specProperties.associateBy { it.declaration.simpleName.asString() }
            val mergeProperties = mutableListOf<MergePropertyModel>()
            for ([propertyName, propertyTypeName] in resultProperties) {
                val source = sourceByName[propertyName]?.declaration
                val propertyModel =
                    checker.mergeProperty(
                        source ?: spec,
                        propertyName,
                        propertyTypeName,
                        resolvedResultPropertyTypes[propertyName],
                        source?.annotation(DSL_MERGE_ANNOTATION),
                    ) ?: return handled(checker)
                mergeProperties += propertyModel
            }
            val methodName = mergeAnnotation.mergeMethodName()
            if (!isSimpleIdentifier(methodName)) {
                checker.report(spec, "@DslMergeable.methodName must be a simple identifier.")
                return handled(checker)
            }
            context.register(methodName)
            emitMergeFunction(
                resultTypeName,
                typeVariables,
                mergeProperties,
                methodName,
                mergeAnnotation.boolean("reuseEqual") ?: true,
                resultVisibility,
                context,
            )
        }
    val elementFunctions =
        emitElementFunctions(
            blockReceiverTypeName,
            functionVisibility,
            listProperties,
            context,
            inline = inlineAllowed,
            typeVariables = typeVariables,
            memberOwnerType = memberOwnerTypeName,
        )
    val collectionFunctions =
        emitCollectionFunctions(
            blockReceiverTypeName,
            functionVisibility,
            mapProperties,
            setProperties,
            context,
            inline = inlineAllowed,
            typeVariables = typeVariables,
            memberOwnerType = memberOwnerTypeName,
        )
    val propertyChildFunctions =
        emitPropertyChildFunctions(
            blockReceiverTypeName,
            functionVisibility,
            valueProperties,
            context,
            inline = inlineAllowed,
            typeVariables = typeVariables,
            memberOwnerType = memberOwnerTypeName,
        )
    val aliasProperties =
        emitPropertyAliases(
            blockReceiverTypeName,
            functionVisibility,
            propertyAliases,
            memberOwnerTypeName,
        )
    val aliasFunctions =
        emitFunctionAliases(
            blockReceiverTypeName,
            functionVisibility,
            functionAliases,
            context,
            memberOwnerType = memberOwnerTypeName,
            typeVariables = typeVariables,
        )
    val copyFunctions =
        emitCopyFunctions(
            names,
            typeVariables,
            resultTypeName,
            builderTypeName,
            blockReceiverTypeName,
            builderVisibility,
            resultVisibility,
            blockReceiverVisibility,
            context,
        )
    val variantFunctions = mutableListOf<FunSpec>()
    val variantProperties = mutableListOf<PropertySpec>()
    for (member in specProperties) {
        val variants = member.declaration.annotation(DSL_VARIANTS_ANNOTATION) ?: continue
        val emitted =
            checker.emitPropertyVariants(
                member.declaration,
                variants,
                blockReceiverTypeName,
                functionVisibility,
                memberOwnerType = memberOwnerTypeName,
                typeVariables = typeVariables,
            ) ?: continue
        variantFunctions += emitted.functions
        variantProperties += emitted.properties
    }
    for (member in hierarchy.allFunctions(spec)) {
        val variants = member.declaration.annotation(DSL_VARIANTS_ANNOTATION) ?: continue
        val emitted =
            checker.emitFunctionVariants(
                member.declaration,
                member.environment,
                variants,
                blockReceiverTypeName,
                functionVisibility,
                context,
                memberOwnerType = memberOwnerTypeName,
                typeVariables = typeVariables,
            ) ?: continue
        variantFunctions += emitted.functions
        variantProperties += emitted.properties
    }
    variantFunctions.forEach { context.register(it.name) }
    variantProperties.forEach { context.register(it.name) }
    val buildFunction =
        if (names.generateFunction) {
            emitBuildFunction(
                names,
                typeVariables,
                blockReceiverTypeName,
                builderTypeName,
                resultTypeName,
                functionVisibility,
                requiredProperties,
                valueProperties,
                requireConfiguration,
                context,
                inline = inlineAllowed,
                annotations = functionAnnotations,
            )
        } else {
            null
        }

    val optInDeclarations = buildList {
        add(spec)
        addAll(
            specProperties.filter { hierarchy.isAbstract(it.declaration) }.map { it.declaration },
        )
        addAll(abstractFunctions.map { it.declaration })
        resultSupertype?.declaration?.let { supertype ->
            add(supertype)
            addAll(
                hierarchy
                    .allProperties(supertype)
                    .filter { it.declaration.getVisibility() != Visibility.PRIVATE }
                    .map { it.declaration },
            )
            addAll(
                hierarchy
                    .allFunctions(supertype)
                    .filter { it.declaration.getVisibility() != Visibility.PRIVATE }
                    .map { it.declaration },
            )
        }
    }
    val fileSpec =
        FileSpec.builder(packageName, names.builderName)
            .addFileComment(
                "Generated by dsl-utilities-ksp from %L. Do not edit.",
                specQualifiedName,
            )
            .apply { fileOptIns(optInDeclarations)?.let(::addAnnotation) }
            .addType(builderType)
            .apply {
                namedListScopes(
                        functionVisibility,
                        listProperties,
                        typeVariables,
                        markerAnnotations,
                    )
                    .forEach(::addType)
            }
            .apply {
                emitNamedMapScopes(
                        functionVisibility,
                        mapProperties,
                        context,
                        typeVariables,
                        markerAnnotations,
                    )
                    .forEach(::addType)
            }
            .apply {
                emitNamedSetScopes(
                        functionVisibility,
                        setProperties,
                        typeVariables,
                        markerAnnotations,
                    )
                    .forEach(::addType)
            }
            .addFunctions(elementFunctions.functions)
            .addFunctions(collectionFunctions.functions)
            .addFunctions(propertyChildFunctions)
            .addFunctions(aliasFunctions)
            .addFunctions(copyFunctions)
            .addFunctions(variantFunctions)
            .apply { mergeFunction?.let(::addFunction) }
            .addProperties(elementFunctions.shorthands)
            .addProperties(aliasProperties)
            .addProperties(variantProperties)
            .apply { resultTypeSpec?.let(::addType) }
            .apply {
                buildFunction?.let(::addFunction)
                context.applyTo(this)
            }
            .build()

    val file =
        try {
            codeGenerator.createNewFile(
                Dependencies(
                    aggregating = true,
                    *spec.containingFile?.let { arrayOf(it) } ?: emptyArray(),
                ),
                packageName,
                names.builderName,
            )
        } catch (_: FileAlreadyExistsException) {
            // Another processor can create the same output path first; report
            // the conflict as a diagnostic instead of letting the build crash.
            val qualifiedName =
                if (packageName.isEmpty()) names.builderName
                else "$packageName.${names.builderName}"
            checker.report(
                spec,
                "Generated type $qualifiedName is also produced by another declaration.",
            )
            return handled(checker)
        }
    OutputStreamWriter(file, StandardCharsets.UTF_8).use { writer ->
        writer.write(fileSpec.toString())
    }
    return true
}

/**
 * Reports buffered diagnostics and returns `true` when the spec was handled in this round. A spec
 * whose failures are all unresolved types stays unreported so the caller can defer it to a later
 * round.
 */
private fun handled(checker: Checker): Boolean {
    if (checker.onlyUnresolved()) return false
    checker.flush()
    return true
}
