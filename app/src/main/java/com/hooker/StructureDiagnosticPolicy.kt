package com.hooker

/** Pure hierarchy policy used by the metadata-only ChatGPT structure diagnostic. */
internal fun lastThreeDirectChildStartIndex(childCount: Int): Int =
    (childCount - 3).coerceAtLeast(0)

/** Returns the nearest strict ancestor scrollable path, avoiding prefix collisions. */
internal fun nearestScrollableAncestorPath(
    candidatePath: String,
    candidatePaths: List<String>
): String? =
    candidatePaths
        .filter { it != candidatePath && candidatePath.startsWith("$it/") }
        .maxByOrNull { it.length }
