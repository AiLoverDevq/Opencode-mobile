package dev.openport.harness.engine

/**
 * Acesso mínimo a SQLite. No Android, o app implementa com `android.database.sqlite.SQLiteDatabase`
 * (ver docs/harness/F2.md). Na JVM, os testes usam o SQLite real via JDBC.
 * Valores aceitos em [args]: String, Long, Int, Double, null.
 */
public interface SqlDriver {
    public fun execute(sql: String, args: List<Any?> = emptyList())

    /** Linhas como mapa coluna → valor (Long, Double, String ou null). */
    public fun query(sql: String, args: List<Any?> = emptyList()): List<Map<String, Any?>>

    /** Executa [block] numa transação; exceção desfaz tudo. */
    public fun <T> transaction(block: () -> T): T
}
