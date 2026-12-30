package com.hmy0901.yuacallrecorder.update

/** SemVer 2.0.0 identifiers have no upper bound on numeric length. */
@ConsistentCopyVisibility
data class SemVer private constructor(
    val major: String,
    val minor: String,
    val patch: String,
    val preRelease: String?,
    val buildMetadata: String?
) : Comparable<SemVer> {
    override fun compareTo(other: SemVer): Int {
        compareNumeric(major, other.major).takeIf { it != 0 }?.let { return it }
        compareNumeric(minor, other.minor).takeIf { it != 0 }?.let { return it }
        compareNumeric(patch, other.patch).takeIf { it != 0 }?.let { return it }

        if (preRelease == null) return if (other.preRelease == null) 0 else 1
        if (other.preRelease == null) return -1
        val left = preRelease.split('.')
        val right = other.preRelease.split('.')
        for (index in 0 until minOf(left.size, right.size)) {
            val first = left[index]
            val second = right[index]
            val firstIsNumeric = first.isNumeric()
            val secondIsNumeric = second.isNumeric()
            val order = when {
                firstIsNumeric && secondIsNumeric -> compareNumeric(first, second)
                firstIsNumeric -> -1
                secondIsNumeric -> 1
                else -> first.compareTo(second)
            }
            if (order != 0) return order
        }
        return left.size.compareTo(right.size)
    }

    override fun toString(): String = buildString {
        append(major).append('.').append(minor).append('.').append(patch)
        preRelease?.let { append('-').append(it) }
        buildMetadata?.let { append('+').append(it) }
    }

    companion object {
        private const val CORE_NUMBER = "(0|[1-9][0-9]*)"
        private const val IDENTIFIERS = "[0-9A-Za-z.-]+"
        private val pattern = Regex(
            "v?$CORE_NUMBER\\.$CORE_NUMBER\\.$CORE_NUMBER(?:-($IDENTIFIERS))?(?:\\+($IDENTIFIERS))?"
        )

        fun parse(version: String): SemVer? {
            val match = pattern.matchEntire(version) ?: return null
            val preRelease = match.groups[4]?.value
            if (preRelease?.split('.')?.any {
                    it.isEmpty() || (it.length > 1 && it[0] == '0' && it.isNumeric())
                } == true
            ) {
                return null
            }
            val buildMetadata = match.groups[5]?.value
            if (buildMetadata?.split('.')?.any(String::isEmpty) == true) return null
            return SemVer(
                major = match.groupValues[1],
                minor = match.groupValues[2],
                patch = match.groupValues[3],
                preRelease = preRelease,
                buildMetadata = buildMetadata
            )
        }

        private fun String.isNumeric(): Boolean = all { it in '0'..'9' }

        private fun compareNumeric(first: String, second: String): Int =
            if (first.length != second.length) first.length.compareTo(second.length)
            else first.compareTo(second)
    }
}
