package top.ltfan.dslutilities.ksp

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.MemberName

internal const val DSL_BUILDER_ANNOTATION = "top.ltfan.dslutilities.DslBuilder"
internal const val DSL_VALUE_ANNOTATION = "top.ltfan.dslutilities.DslValue"
internal const val DSL_LIST_ANNOTATION = "top.ltfan.dslutilities.DslList"
internal const val DSL_MAP_ANNOTATION = "top.ltfan.dslutilities.DslMap"
internal const val DSL_SET_ANNOTATION = "top.ltfan.dslutilities.DslSet"
internal const val DSL_CHILD_ANNOTATION = "top.ltfan.dslutilities.DslChild"
internal const val DSL_PARAMETER_ANNOTATION = "top.ltfan.dslutilities.DslParameter"
internal const val DSL_ALIAS_ANNOTATION = "top.ltfan.dslutilities.DslAlias"
internal const val DSL_USE_ANNOTATIONS_ANNOTATION = "top.ltfan.dslutilities.DslUseAnnotations"
internal const val DSL_ANNOTATION_BUNDLE_ANNOTATION = "top.ltfan.dslutilities.DslAnnotationBundle"
internal const val DSL_VARIANTS_ANNOTATION = "top.ltfan.dslutilities.DslVariants"
internal const val DSL_MERGEABLE_ANNOTATION = "top.ltfan.dslutilities.DslMergeable"
internal const val DSL_MERGE_ANNOTATION = "top.ltfan.dslutilities.DslMerge"
internal const val DSL_FROM_FACTORY_ANNOTATION = "top.ltfan.dslutilities.DslFromFactory"
internal const val DSL_VALIDATOR_NAME = "top.ltfan.dslutilities.DslValidator"
internal const val DSL_MAPPER_NAME = "top.ltfan.dslutilities.DslMapper"
internal const val DSL_FACTORY_NAME = "top.ltfan.dslutilities.DslFactory"
internal const val DSL_MERGER_NAME = "top.ltfan.dslutilities.DslMerger"
internal const val DSL_INITIAL_PROVIDER_NAME = "top.ltfan.dslutilities.DslInitialProvider"
internal const val DSL_VALUE_HOOK_NAME = "top.ltfan.dslutilities.DslValueHook"
internal const val DSL_LIST_HOOK_NAME = "top.ltfan.dslutilities.DslListHook"
internal const val DSL_BUILD_HOOK_NAME = "top.ltfan.dslutilities.DslBuildHook"
internal val DSL_LIST_SCOPE = ClassName("top.ltfan.dslutilities", "DslListScope")
internal val DSL_MAP_SCOPE = ClassName("top.ltfan.dslutilities", "DslMapScope")
internal val DSL_SET_SCOPE = ClassName("top.ltfan.dslutilities", "DslSetScope")
internal val HOOKED_DSL_LIST = ClassName("top.ltfan.dslutilities", "HookedDslList")

/** Prefix used to filter compiler-internal annotations. */
internal const val KOTLIN_INTERNAL_PREFIX = "kotlin.internal."
internal const val TARGET_ANNOTATION = "kotlin.annotation.Target"

internal val META_ANNOTATIONS =
    setOf(
        TARGET_ANNOTATION,
        "kotlin.annotation.Retention",
        "kotlin.annotation.Repeatable",
        "kotlin.annotation.MustBeDocumented",
    )

internal val DSL_ANNOTATIONS =
    setOf(
        DSL_BUILDER_ANNOTATION,
        DSL_VALUE_ANNOTATION,
        DSL_LIST_ANNOTATION,
        DSL_MAP_ANNOTATION,
        DSL_SET_ANNOTATION,
        DSL_CHILD_ANNOTATION,
        DSL_PARAMETER_ANNOTATION,
        DSL_ALIAS_ANNOTATION,
        DSL_USE_ANNOTATIONS_ANNOTATION,
        DSL_ANNOTATION_BUNDLE_ANNOTATION,
        DSL_VARIANTS_ANNOTATION,
        DSL_MERGEABLE_ANNOTATION,
        DSL_MERGE_ANNOTATION,
        DSL_FROM_FACTORY_ANNOTATION,
    )

/** Compiler marker annotations that KotlinPoet expresses through syntax. */
internal val EXTENSION_FUNCTION_TYPE = ClassName("kotlin", "ExtensionFunctionType")
internal val PARAMETER_NAME = ClassName("kotlin", "ParameterName")
internal val UNSAFE_VARIANCE = ClassName("kotlin", "UnsafeVariance")
internal val OPT_IN = ClassName("kotlin", "OptIn")

/**
 * Type annotations that are compiler markers rather than user-visible annotations; KotlinPoet
 * expresses their meaning through the type syntax instead of copying them.
 */
internal val IGNORED_ANNOTATIONS =
    setOf(
            EXTENSION_FUNCTION_TYPE,
            PARAMETER_NAME,
            UNSAFE_VARIANCE,
        )
        .mapTo(mutableSetOf()) { it.canonicalName }

/**
 * Names declared by generated function bodies and the generated builder; the emission templates use
 * the same constants, so a reference that reuses one of them receives an aliased import.
 */
internal const val VALUE_PARAMETER = "newValue"
internal const val STORED_VALUE = "stored"
internal const val SNAPSHOT = "snapshot"
internal const val ELEMENT = "element"
internal const val KEY = "key"
internal const val ENTRY_VALUE = "value"
internal const val EXISTING_VALUE = "existing"
internal const val BUILD_FUNCTION = "build"
internal const val BLOCK_PARAMETER = "block"
internal const val BUILDER_LOCAL = "builder"
internal const val CHILD_BUILDER_LOCAL = "childBuilder"

/**
 * The names that every generated body and the builder declare and that the templates emit as fixed
 * text, registered per file up front. The block, builder and child builder locals are allocated per
 * function scope instead, because their names depend on that function's parameter names.
 */
internal val GENERATED_NAMES =
    setOf(
        VALUE_PARAMETER,
        STORED_VALUE,
        SNAPSHOT,
        ELEMENT,
        KEY,
        ENTRY_VALUE,
        EXISTING_VALUE,
        BUILD_FUNCTION,
    )

internal val CONTEXT = MemberName("kotlin", "context")
internal val REQUIRE = MemberName("kotlin", "require")
internal val CHECK = MemberName("kotlin", "check")
internal val REQUIRE_NOT_NULL = MemberName("kotlin", "requireNotNull")
internal val MUTABLE_LIST_OF = MemberName("kotlin.collections", "mutableListOf")
internal val MUTABLE_MAP_OF = MemberName("kotlin.collections", "mutableMapOf")
internal val MUTABLE_SET_OF = MemberName("kotlin.collections", "mutableSetOf")
internal val TO_LIST = MemberName("kotlin.collections", "toList", isExtension = true)
internal val TO_MUTABLE_LIST = MemberName("kotlin.collections", "toMutableList", isExtension = true)
internal val TO_MAP = MemberName("kotlin.collections", "toMap", isExtension = true)
internal val TO_MUTABLE_MAP = MemberName("kotlin.collections", "toMutableMap", isExtension = true)
internal val MAP_VALUES = MemberName("kotlin.collections", "mapValues", isExtension = true)
internal val MAP_VALUES_TO = MemberName("kotlin.collections", "mapValuesTo", isExtension = true)
internal val GET_OR_PUT = MemberName("kotlin.collections", "getOrPut", isExtension = true)
internal val TO_SET = MemberName("kotlin.collections", "toSet", isExtension = true)
internal val TO_MUTABLE_SET = MemberName("kotlin.collections", "toMutableSet", isExtension = true)
internal val APPLY = MemberName("kotlin", "apply", isExtension = true)
