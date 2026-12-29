package space.davids_digital.kiri.orm.repository

import org.postgresql.util.PGobject

/** Conversions between [FloatArray] and the `vector` type of pgvector for plain JDBC queries. */
internal object PgVectors {
    fun toPgObject(array: FloatArray) = PGobject().apply {
        type = "vector"
        value = array.joinToString(prefix = "[", postfix = "]", separator = ",")
    }

    fun parse(text: String?): FloatArray {
        val inner = text?.trim()?.removeSurrounding("[", "]")?.trim()
        if (inner.isNullOrEmpty()) return floatArrayOf()
        return inner.split(",").map { it.trim().toFloat() }.toFloatArray()
    }
}
