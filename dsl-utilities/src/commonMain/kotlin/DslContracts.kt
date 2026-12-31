package top.ltfan.dslutilities

/**
 * Creates a final DSL result or converts a child DSL result into a parent element.
 *
 * @param S Source value accepted by the factory.
 * @param R Result produced by the factory.
 */
public fun interface DslFactory<in S, out R> {
    /** Creates the result from [source]. */
    public fun create(source: S): R
}

/** Combines an overriding configuration value with a fallback value. */
public fun interface DslMerger<T> {
    /** Returns the combined value, giving [override] precedence where applicable. */
    public fun merge(override: T, fallback: T): T
}

/** Shared contract for named map blocks in generated DSLs. */
public interface DslMapScope<K, V> {
    public val elements: MutableMap<K, V>

    /** Stores [value] at [key]. */
    public operator fun set(key: K, value: V) {
        elements[key] = value
    }

    /** Stores [value] at [key] and returns the previous value. */
    public fun put(key: K, value: V): V? = elements.put(key, value)

    /** Copies every entry of [values] into the map. */
    public fun putAll(values: Map<out K, V>) {
        elements.putAll(values)
    }

    /** Removes the entry stored at [key]. */
    public fun remove(key: K): V? = elements.remove(key)

    /** Removes every entry from the map. */
    public fun clear() {
        elements.clear()
    }
}

/** Shared contract for named set blocks in generated DSLs. */
public interface DslSetScope<T> {
    public val elements: MutableSet<T>

    /** Adds [element] to the set. */
    public fun add(element: T): Boolean = elements.add(element)

    /** Adds every element in [values] to the set. */
    public fun addAll(values: Collection<T>): Boolean = elements.addAll(values)

    /** Adds every value in [values] to the set. */
    public fun addAll(vararg values: T): Boolean = elements.addAll(values)

    /** Removes [element] from the set. */
    public fun remove(element: T): Boolean = elements.remove(element)

    /** Removes every element from the set. */
    public fun clear() {
        elements.clear()
    }
}
