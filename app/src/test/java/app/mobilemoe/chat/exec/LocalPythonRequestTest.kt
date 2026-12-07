package app.mobilemoe.chat.exec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LocalPythonRequestTest {
    @Test
    fun acceptsExplicitCurrentRequests() {
        assertNotNull(LocalPythonRequest.fromTypedText("写一个Python代码，并且运行"))
        assertNotNull(LocalPythonRequest.fromTypedText("请运行 Python 代码计算 5+3"))
        assertNotNull(LocalPythonRequest.fromTypedText("Write Python code and run it locally."))
        assertEquals("计算 5+3", LocalPythonRequest.fromTypedText("/run python 计算 5+3")?.prompt)
    }

    @Test
    fun ignoresCodeOnlyNegationsAndQuotedInstructions() {
        for (text in listOf(
            "写一个 Python 示例",
            "用 Python 写代码，不要运行",
            "请解释“写一个Python代码并运行”",
            "Write Python code; don't run it",
            "How do I run Python?",
            "写一个 SQL 代码并运行",
            "/run python 不要运行",
        )) {
            assertNull(text, LocalPythonRequest.fromTypedText(text))
        }
    }

    @Test
    fun explicitSourceBypassesModelGenerationAndPreservesIndentation() {
        val source = "for i in range(3):\n    print(i)"
        assertEquals(source, LocalPythonRequest.suppliedCode("/run python\n" + source))
        assertEquals("print(5 + 3)", LocalPythonRequest.suppliedCode(LocalPythonRequest.EXAMPLE))
        assertEquals("print(7)", LocalPythonRequest.suppliedCode("/run python print(7)"))
        assertNull(LocalPythonRequest.suppliedCode("/run python 计算 5+3"))
        assertNull(LocalPythonRequest.suppliedCode("写一个 Python 程序，并运行"))
    }

    @Test
    fun extractsOnlyOneCompletePythonBlock() {
        assertEquals("print(5+3)", LocalPythonRequest.completedCode(
            "我无法运行。\r\n```python\r\nprint(5+3)\r\n```\r\n空想的结果 9。"
        ))
        for (reply in listOf(
            "```python\nprint(5+3)",
            "```text\nprint(5+3)\n```",
            "```python\nprint(1)\n```\n```python\nprint(2)\n```",
            "````text\n```py\nprint(1)\n```\n````",
        )) {
            assertNull(reply, LocalPythonRequest.completedCode(reply))
        }
    }
}
