package app.mobilemoe.chat

import app.mobilemoe.chat.engine.SshInspection
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SshInspectionTest {
    @Test fun comparesTheHostArgumentWithPortBeforeOrAfterIt() {
        val supplied = "ssh team@lab-a.example -p 2222\n\nssh -p2222 team@lab-b.example"
        val answer = SshInspection.reply(supplied)!!
        for (item in listOf("lab-a.example", "lab-b.example", "`team`", "2222", "指定端口相同", "主机名不同")) {
            assertTrue(answer.contains(item))
        }
    }

    @Test fun unsuppliedPortIsLeftToClientConfiguration() {
        val fenced = "解析下面的SSH命令：\n```bash\nssh -l sample example.org\n```"
        val answer = SshInspection.reply(fenced)!!
        assertTrue(answer.contains("`sample`") && answer.contains("未指定"))
    }

    @Test fun declinesInputsWithOptionsOrSyntaxOutsideTheSimpleConnectionForm() {
        for (text in listOf("ssh team@host.example echo hello", "ssh -p 0 example.org",
            "ssh team@host.example; echo hello", "ssh user@a.example -p", "ssh -l a b@host.example",
            "ssh -p \$(printf 2222) example.org", "ssh -F /some/config example.org")) {
            assertNull(text, SshInspection.reply(text))
        }
    }
}
