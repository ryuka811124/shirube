package jp.shirube

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.OffsetDateTime

/** A thin layer over JDBC: transactions, positional parameters, rows by column name. */
class Db(url: String) : AutoCloseable {
    private val pool = HikariDataSource(HikariConfig().apply { jdbcUrl = url; maximumPoolSize = 6; isAutoCommit = false; poolName = "db" })

    suspend fun <T> tx(block: Tx.() -> T): T = withContext(Dispatchers.IO) {
        pool.connection.use { c ->
            try { Tx(c).block().also { c.commit() } } catch (e: Throwable) { c.rollback(); throw e }
        }
    }

    override fun close() = pool.close()
}

class Tx(private val connection: Connection) {
    private fun prepare(sql: String, args: Array<out Any?>): PreparedStatement = connection.prepareStatement(sql).apply {
        args.forEachIndexed { i, v -> if (v is List<*>) setArray(i + 1, connection.createArrayOf(if (v.firstOrNull() is Int) "int4" else "text", v.toTypedArray())) else setObject(i + 1, v) }
    }

    fun <T> list(sql: String, vararg args: Any?, map: Row.() -> T): List<T> =
        prepare(sql, args).use { p -> p.executeQuery().use { rs -> val row = Row(rs); buildList { while (rs.next()) add(row.map()) } } }

    fun <T> one(sql: String, vararg args: Any?, map: Row.() -> T): T? = list(sql, *args, map = map).firstOrNull()

    /** Runs a statement and returns the number of rows it changed. */
    fun run(sql: String, vararg args: Any?): Int = prepare(sql, args).use { it.executeUpdate() }

    /** Runs an INSERT ... RETURNING id. */
    fun insert(sql: String, vararg args: Any?): Int = one("$sql RETURNING id", *args) { int("id") }!!
}

class Row(private val rs: ResultSet) {
    fun int(c: String) = rs.getInt(c)
    fun intOrNull(c: String): Int? = rs.getInt(c).takeUnless { rs.wasNull() }
    fun double(c: String) = rs.getDouble(c)
    fun bool(c: String) = rs.getBoolean(c)
    fun text(c: String): String = rs.getString(c)
    fun textOrNull(c: String): String? = rs.getString(c)
    fun time(c: String): String = rs.getObject(c, OffsetDateTime::class.java).toInstant().toString()
    fun timeOrNull(c: String): String? = rs.getObject(c, OffsetDateTime::class.java)?.toInstant()?.toString()
    fun texts(c: String): List<String> = (rs.getArray(c)?.array as? Array<*>)?.map { it.toString() } ?: emptyList()
    fun ints(c: String): List<Int> = (rs.getArray(c)?.array as? Array<*>)?.map { it as Int } ?: emptyList()
}
