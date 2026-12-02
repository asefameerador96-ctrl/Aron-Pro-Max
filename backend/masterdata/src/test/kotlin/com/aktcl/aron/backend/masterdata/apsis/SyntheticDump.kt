package com.aktcl.aron.backend.masterdata.apsis

import java.nio.file.Files
import java.nio.file.Path

/**
 * Writes a SYNTHETIC mysqldump-shaped directory (the eight tables the loader reads) from rows given by column name. Every value is invented; the vendor's
 * dump, its rows and its totals are never used in a test. Columns the loader drops (passwords, names, phones, NIDs ...) are filled with `PII-MARKER-<column>`
 * strings so a test can prove that none of them reaches the database.
 */
object SyntheticDump {
    const val MARKER = "PII-MARKER"

    fun q(v: Any?): String = when (v) {
        null -> "NULL"
        is Number -> v.toString()
        else -> "'" + v.toString().replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n") + "'"
    }

    private fun fullType(c: ApsisProfile.Col) = when (c.type) {
        "varchar" -> "varchar(50)"
        "enum" -> "enum('1','2')"
        "double" -> "double(16,4)"
        else -> c.type
    }

    private fun filler(c: ApsisProfile.Col): Any? = when (c.type) {
        "varchar", "text" -> "$MARKER-${c.name}"
        "enum" -> "1"
        "int", "bigint", "tinyint" -> 1
        "timestamp", "datetime" -> "2026-01-01 00:00:00"
        "date" -> "2026-01-01"
        "json" -> "[1]"
        else -> 1.5
    }

    /** [rows] are maps by staged column name; a dropped column gets its marker; a staged column not named is NULL. */
    fun write(dir: Path, t: ApsisProfile.Table, rows: List<Map<String, Any?>>, rowsPerStatement: Int = 1000, definitionOverride: ((List<ApsisProfile.Col>) -> List<ApsisProfile.Col>)? = null) {
        val cols = definitionOverride?.invoke(t.cols) ?: t.cols
        val sb = StringBuilder()
        sb.append("-- MySQL dump 10.13  Distrib 8.0.46, for Linux (x86_64)\n/*!40103 SET TIME_ZONE='+00:00' */;\nDROP TABLE IF EXISTS `${t.name}`;\n")
        sb.append("CREATE TABLE `${t.name}` (\n")
        cols.forEach { c -> sb.append("  `${c.name}` ${fullType(c)} ${if (c.name == "id") "NOT NULL AUTO_INCREMENT" else "DEFAULT NULL"},\n") }
        sb.append("  PRIMARY KEY (`id`),\n  KEY `k` (`id`)\n) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;\n")
        sb.append("LOCK TABLES `${t.name}` WRITE;\n")
        rows.chunked(rowsPerStatement).forEach { chunk ->
            sb.append("INSERT INTO `${t.name}` VALUES ")
            sb.append(chunk.joinToString(",") { r -> "(" + t.cols.joinToString(",") { c -> q(if (c.stagedAs == null) filler(c) else r[c.name]) } + ")" })
            sb.append(";\n")
        }
        sb.append("UNLOCK TABLES;\n")
        Files.writeString(dir.resolve("${t.name}.sql"), sb.toString())
    }
}
