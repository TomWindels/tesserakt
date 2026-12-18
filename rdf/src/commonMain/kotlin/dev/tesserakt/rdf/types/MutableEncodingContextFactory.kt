package dev.tesserakt.rdf.types


/**
 * Which operation of a [MutableEncodingContext] should be prioritized performance-wise. Encoding (assigning IDs to
 *  quad elements) happens when quads are added to a store, whilst decoding (looking up the quad element for an ID)
 *  happens when its contents are read, e.g. when querying.
 *
 * This currently only affects concurrent contexts ([MutableEncodingContextBuilder.concurrent]) on the JVM & Android.
 */
enum class EncodingContextPriority {
    /**
     * Prefer this for (mostly) static stores on which many read operations, such as queries, are executed.
     *  Decoding is faster, at the cost of encoding new quad elements being slower.
     */
    PrioritizeDecodePerformance,
    /**
     * Prefer this for stores that are modified often, e.g. through many insertions or when deserializing files.
     *  Encoding new quad elements is faster, at the cost of decoding being slower. This is the default.
     */
    PrioritizeEncodePerformance,
}

data class MutableEncodingContextBuilder(
    /**
     * Whether concurrent modification of the mutable context is required. Off by default.
     */
    var concurrent: Boolean = false,
    /**
     * A hint for the initial capacity (# of distinct quad elements). Defaults to 10.
     */
    var initialCapacity: Int = 10,
    /**
     * Which operation to prioritize performance-wise, see [EncodingContextPriority]. Defaults to
     *  [EncodingContextPriority.PrioritizeEncodePerformance].
     */
    var priority: EncodingContextPriority = EncodingContextPriority.PrioritizeEncodePerformance,
)

expect fun MutableEncodingContext(builder: MutableEncodingContextBuilder.() -> Unit = {}): MutableEncodingContext
