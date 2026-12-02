package com.aktcl.aron.backend.masterdata.apsis

import java.io.StringReader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The reader on SYNTHETIC mysqldump text. No test here touches a database or the vendor's dump. */
class MysqlDumpReaderTest {
    private val create = "CREATE TABLE `t` (\n  `id` int NOT NULL AUTO_INCREMENT,\n  `name` varchar(50) NOT NULL,\n  `secret` varchar(100) DEFAULT NULL,\n  `amount` double(16,4) DEFAULT NULL,\n" +
        "  `kind` enum('a','b') NOT NULL DEFAULT 'a' COMMENT 'x, y',\n  `big` bigint unsigned NOT NULL,\n  PRIMARY KEY (`id`),\n  KEY `k` (`name`)\n) ENGINE=InnoDB;\n"

    private fun rowsOf(text: String, keep: BooleanArray, skip: Int = 0): List<List<String?>> {
        val out = ArrayList<List<String?>>()
        MysqlDumpReader(StringReader(text)).use { r ->
            val d = r.readDefinition()!!
            r.readInserts(d.columns.size, keep, skip, onRow = { out += it.toList() }, onStatement = { _, _ -> })
        }
        return out
    }

    @Test
    fun readsTheDefinitionInOrderWithBaseTypes() {
        MysqlDumpReader(StringReader("-- header\n$create")).use { r ->
            val d = r.readDefinition()!!
            assertEquals("t", d.table)
            assertEquals(listOf("id" to "int", "name" to "varchar", "secret" to "varchar", "amount" to "double", "kind" to "enum", "big" to "bigint"), d.columns)
            assertNull(r.readDefinition())
        }
    }

    @Test
    fun parsesNullsNumbersEscapesAndDoubledQuotes() {
        val text = create + "INSERT INTO `t` VALUES (1,'it\\'s a \\\\ test\\n','x',1.5e-5,'a',18446744073709551615),(2,'it''s',NULL,-3.25,'b',0);\n"
        val rows = rowsOf(text, booleanArrayOf(true, true, false, true, true, true))
        assertEquals(listOf("1", "it's a \\ test\n", "1.5e-5", "a", "18446744073709551615"), rows[0])
        assertEquals(listOf("2", "it's", "-3.25", "b", "0"), rows[1])
        val nulls = rowsOf(create + "INSERT INTO `t` VALUES (3,'n',NULL,NULL,'a',1);\n", booleanArrayOf(true, true, true, true, true, true))
        assertNull(nulls[0][2]); assertNull(nulls[0][3])
    }

    @Test
    fun aDroppedColumnIsNeverHandedToTheCaller() {
        val text = create + "INSERT INTO `t` VALUES (1,'visible','PW-HASH-MARKER-not-for-the-db',2.0,'a',1);\n"
        val rows = rowsOf(text, booleanArrayOf(true, true, false, true, true, true))
        assertEquals(5, rows[0].size)
        assertFalse(rows.flatten().any { it?.contains("MARKER") == true }, "the value of a dropped column must not appear in any row handed out")
    }

    @Test
    fun valuesWithCommasParenthesesAndSemicolonsInsideStringsDoNotBreakTheTuple() {
        val text = create + "INSERT INTO `t` VALUES (1,'a),(2,\\'x\\';','s',1,'a',1),(2,'b',NULL,2,'b',2);\n"
        val rows = rowsOf(text, booleanArrayOf(true, true, false, true, true, true))
        assertEquals(2, rows.size)
        assertEquals("a),(2,'x';", rows[0][1])
        assertEquals("b", rows[1][1])
    }

    @Test
    fun skipsTheFirstStatementsOfAResumedRunWithoutLexingThem() {
        val text = create + "INSERT INTO `t` VALUES (1,'a',NULL,1,'a',1);\nINSERT INTO `t` VALUES (2,'b',NULL,1,'a',1);\nINSERT INTO `t` VALUES (3,'c',NULL,1,'a',1);\n"
        val keep = booleanArrayOf(true, false, false, false, false, false)
        assertEquals(listOf(listOf<String?>("2"), listOf("3")), rowsOf(text, keep, skip = 1))
        val seen = ArrayList<Int>()
        MysqlDumpReader(StringReader(text)).use { r ->
            val d = r.readDefinition()!!
            r.readInserts(d.columns.size, keep, 2, onRow = {}, onStatement = { n, rows -> seen += n; assertEquals(1L, rows) })
        }
        assertEquals(listOf(3), seen)
    }

    @Test
    fun aStatementWithAnOpenStringIsJoinedWithTheFollowingLine() {
        val text = create + "INSERT INTO `t` VALUES (1,'line one\nline two',NULL,1,'a',1);\n"
        assertEquals("line one\nline two", rowsOf(text, booleanArrayOf(true, true, false, false, false, false))[0][1])
    }

    @Test
    fun characterSetIntroducersAreAccepted() {
        val text = create + "INSERT INTO `t` VALUES (1,_utf8mb4 'x',_binary 'y',1,'a',1);\n"
        assertEquals("x", rowsOf(text, booleanArrayOf(true, true, true, false, false, false))[0][1])
        assertEquals("y", rowsOf(text, booleanArrayOf(true, true, true, false, false, false))[0][2])
    }

    @Test
    fun aTupleWithAnotherCellCountIsRefusedAndTheMessageHoldsNoValue() {
        val secret = "VALUE-THAT-MUST-NOT-LEAK"
        val few = assertFailsWith<ApsisException> { rowsOf(create + "INSERT INTO `t` VALUES (1,'$secret');\n", BooleanArray(6) { true }) }
        assertTrue(few.message!!.contains("cells") && !few.message!!.contains(secret))
        val many = assertFailsWith<ApsisException> { rowsOf(create + "INSERT INTO `t` VALUES (1,'$secret',NULL,1,'a',1,7);\n", BooleanArray(6) { true }) }
        assertTrue(!many.message!!.contains(secret))
    }

    @Test
    fun anUnclosedStringIsRefused() {
        assertFailsWith<ApsisException> { rowsOf(create + "INSERT INTO `t` VALUES (1,'never closed,NULL,1,'a',1);\n", BooleanArray(6) { true }) }
    }
}
