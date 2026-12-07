package app.mobilemoe.chat.exec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeRunnerLogicTest {
    @Test
    fun languagesAreNormalized() {
        assertEquals("js", CodeRunnerLogic.normalizeLang("JavaScript"))
        assertEquals("js", CodeRunnerLogic.normalizeLang(" js "))
        assertEquals("python", CodeRunnerLogic.normalizeLang("py"))
        assertEquals("python", CodeRunnerLogic.normalizeLang("Python3"))
        assertEquals("sql", CodeRunnerLogic.normalizeLang("SQLite"))
        assertNull(CodeRunnerLogic.normalizeLang("rust"))
        assertNull(CodeRunnerLogic.normalizeLang(""))
    }

    @Test
    fun jsQuoteEscapes() {
        assertEquals(
            "\"a\\\"b\\\\c\\n\\u003c/script>\"",
            CodeRunnerLogic.jsQuote("a\"b\\c\n</script>")
        )
        assertEquals("\"\\u0001\"", CodeRunnerLogic.jsQuote("\u0001"))
        assertEquals("\"\\u2028\"", CodeRunnerLogic.jsQuote("\u2028"))
        assertEquals("\"\"", CodeRunnerLogic.jsQuote(""))
    }

    @Test
    fun jsProgramEmbedsTheCodeSafely() {
        val program = CodeRunnerLogic.jsProgram("console.log('hi')")
        assertTrue(program.contains("Android.onDone"))
        assertTrue(program.contains("\"console.log('hi')\""))
        assertTrue(program.startsWith("(function(){"))
        assertTrue(program.endsWith("})()"))
        // the program contains the code only inside the two quoted literals
        val tricky = CodeRunnerLogic.jsProgram("1; </script> \"x\"")
        assertTrue(!tricky.contains("</script>"))
    }

    @Test
    fun outputIsCapped() {
        assertEquals("abc", CodeRunnerLogic.cap("abc", 3))
        assertEquals("abc\n…（输出太长，已截断 3 个字符）", CodeRunnerLogic.cap("abcdef", 3))
        assertEquals(CodeRunnerLogic.MAX_OUTPUT_CHARS + 0, CodeRunnerLogic.cap("x".repeat(CodeRunnerLogic.MAX_OUTPUT_CHARS)).length)
    }

    @Test
    fun sqlIsSplitAtSemicolonsOutsideQuotesAndComments() {
        assertEquals(
            listOf("select 1", "select 'a;b'", "insert into t values (1)"),
            CodeRunnerLogic.splitSql("select 1; select 'a;b' ; -- c;d\n insert into t values (1);")
        )
        assertEquals(listOf("select \"x;y\" from t"), CodeRunnerLogic.splitSql("select \"x;y\" from t"))
        assertEquals(listOf("select 1", "select 2"), CodeRunnerLogic.splitSql("select 1; /* a;b */ select 2"))
        assertEquals(listOf("select 'it''s;ok'"), CodeRunnerLogic.splitSql("select 'it''s;ok';"))
        assertTrue(CodeRunnerLogic.splitSql("  ;; \n ").isEmpty())
    }

    @Test
    fun tablesAreFormatted() {
        val t = CodeRunnerLogic.formatTable(
            listOf("id", "name"),
            listOf(listOf("1", "alice"), listOf("22", "bob"))
        )
        assertEquals("id | name\n----------\n1  | alice\n22 | bob\n(2 行)\n", t)

        val capped = CodeRunnerLogic.formatTable(listOf("n"), listOf(listOf("1"), listOf("2"), listOf("3")), 10, 2, 40)
        assertTrue(capped.contains("(10 行，只显示前 2 行)"))

        val long = CodeRunnerLogic.formatTable(listOf("c"), listOf(listOf("x".repeat(100))), 1, 200, 10)
        assertTrue(long.contains("xxxxxxxxx…"))
        assertEquals("", CodeRunnerLogic.formatTable(emptyList(), emptyList()))
    }
}
