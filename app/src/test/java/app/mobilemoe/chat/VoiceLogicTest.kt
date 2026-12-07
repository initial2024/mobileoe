package app.mobilemoe.chat

import app.mobilemoe.chat.voice.TtsVoicePicker
import app.mobilemoe.chat.voice.VoiceCandidate
import app.mobilemoe.chat.voice.VoskLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceLogicTest {
    @Test
    fun voskJsonIsParsed() {
        assertEquals("hello world", VoskLogic.finalText("{\n  \"text\" : \"hello world\"\n}"))
        assertEquals("hel", VoskLogic.partialText("{ \"partial\" : \"hel\" }"))
        assertEquals("", VoskLogic.finalText("{\"partial\":\"x\"}"))
        assertEquals("", VoskLogic.finalText("not json"))
        // escapes: \" \n and a \\u escape (written as backslash-u in the JSON text)
        assertEquals("a \"b\"\nc", VoskLogic.finalText("{\"text\":\"a \\\"b\\\"\\nc\"}"))
        assertEquals("\u4f60\u597d", VoskLogic.partialText("{\"partial\" : \"\\u4f60\\u597d\"}"))
        // unterminated string
        assertEquals("", VoskLogic.finalText("{\"text\":\"abc"))
    }

    @Test
    fun modelFolderDetection() {
        assertTrue(VoskLogic.looksLikeModel(listOf("am/final.mdl", "conf/mfcc.conf", "graph/HCLr.fst")))
        assertTrue(VoskLogic.looksLikeModel(listOf("conf/model.conf")))
        assertTrue(VoskLogic.looksLikeModel(listOf("am\\final.mdl")))
        assertFalse(VoskLogic.looksLikeModel(listOf("readme.txt", "model.pte")))
        assertFalse(VoskLogic.looksLikeModel(emptyList()))
    }

    @Test
    fun modelChoice() {
        val names = listOf("vosk-model-small-cn-0.22", "vosk-model-small-en-us-0.15")
        assertEquals("vosk-model-small-en-us-0.15", VoskLogic.chooseModel(names, "vosk-model-small-en-us-0.15", "zh-CN"))
        assertEquals("vosk-model-small-cn-0.22", VoskLogic.chooseModel(names, "", "zh-CN"))
        assertEquals("vosk-model-small-en-us-0.15", VoskLogic.chooseModel(names, "", "en-US"))
        assertEquals("vosk-model-small-cn-0.22", VoskLogic.chooseModel(names, "", "fr-FR"))
        assertEquals("vosk-model-small-cn-0.22", VoskLogic.chooseModel(names, "gone", null))
        assertNull(VoskLogic.chooseModel(emptyList(), "", "en-US"))
    }

    @Test
    fun ttsVoicePicker() {
        val voices = listOf(
            VoiceCandidate("en-us-offline", "en-US", false, 300, false),
            VoiceCandidate("en-gb-network", "en-GB", true, 400, false),
            VoiceCandidate("zh-cn-offline", "zh-CN", false, 200, false),
            VoiceCandidate("en-us-missing", "en-US", false, 500, true)
        )
        // exact locale beats higher quality of another locale; voices that are not installed are never used
        assertEquals("en-us-offline", TtsVoicePicker.pick(voices, "en-US", false)?.name)
        assertEquals("en-us-offline", TtsVoicePicker.pick(voices, "en-US", true)?.name)
        assertEquals("zh-cn-offline", TtsVoicePicker.pick(voices, "zh-CN", true)?.name)
        assertNull(TtsVoicePicker.pick(voices, "fr-FR", false))
        // only a network voice exists for this language
        val onlyNet = listOf(VoiceCandidate("de-net", "de-DE", true, 400, false))
        assertNull(TtsVoicePicker.pick(onlyNet, "de-DE", true))
        assertEquals("de-net", TtsVoicePicker.pick(onlyNet, "de-DE", false)?.name)
        // same language, other region, picked by quality when there is no exact match
        val regional = listOf(
            VoiceCandidate("a", "en-GB", false, 100, false),
            VoiceCandidate("b", "en-AU", false, 300, false)
        )
        assertEquals("b", TtsVoicePicker.pick(regional, "en-US", true)?.name)
    }
}
