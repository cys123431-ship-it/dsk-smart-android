package com.dskapp.data.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelInspectorTest {

    @Test
    fun `OpenRouter metadata provides capabilities limits prices and quality`() {
        val info = ModelInspector.inspect(
            entry(
                "openrouter/example-model",
                """
                {
                  "architecture": {
                    "input_modalities": ["text", "image"],
                    "output_modalities": ["text"]
                  },
                  "context_length": 200000,
                  "top_provider": {"max_completion_tokens": 16384},
                  "pricing": {
                    "prompt": "0.0000003",
                    "completion": "0.0000015"
                  },
                  "supported_parameters": ["reasoning", "tools"],
                  "benchmarks": {
                    "artificial_analysis": {"intelligence_index": 47.9}
                  }
                }
                """
            )
        )

        assertEquals(
            setOf(
                Capability.CHAT,
                Capability.VISION,
                Capability.REASONING,
                Capability.TOOLS
            ),
            info.caps
        )
        assertEquals(InfoSource.SERVER, info.source)
        assertEquals(200_000, requireNotNull(info.contextTokens))
        assertEquals(16_384, requireNotNull(info.maxOutputTokens))
        assertEquals(0.3, requireNotNull(info.priceIn), 0.000001)
        assertEquals(1.5, requireNotNull(info.priceOut), 0.000001)
        assertEquals(47, requireNotNull(info.quality))
    }

    @Test
    fun `Together image entry does not become a chat model from its name`() {
        val info = ModelInspector.inspect(
            entry("black-forest-labs/FLUX.1-schnell", """{"type":"image"}""")
        )

        assertEquals(setOf(Capability.IMAGE_GEN), info.caps)
        assertFalse(info.can(Capability.CHAT))
    }

    @Test
    fun `Mistral capabilities include true flags and exclude false flags`() {
        val info = ModelInspector.inspect(
            entry(
                "mistralai/mistral-large-latest",
                """
                {
                  "capabilities": {
                    "completion_chat": true,
                    "vision": true,
                    "function_calling": false
                  }
                }
                """
            )
        )

        assertEquals(setOf(Capability.CHAT, Capability.VISION), info.caps)
        assertFalse(info.can(Capability.TOOLS))
        assertEquals(InfoSource.SERVER, info.source)
    }

    @Test
    fun `vLLM maximum model length becomes the context limit`() {
        val info = ModelInspector.inspect(
            entry("Qwen/Qwen2.5-7B-Instruct", """{"max_model_len":32768}""")
        )

        assertEquals(32_768, requireNotNull(info.contextTokens))
        assertNull(info.maxOutputTokens)
        assertEquals(InfoSource.NAME, info.source)
    }

    @Test
    fun `Bare ids use name based model kinds`() {
        val expected = mapOf(
            "openai/whisper-large-v3" to Capability.TRANSCRIBE,
            "hexgrad/Kokoro-82M" to Capability.SPEECH,
            "openai/gpt-image-2" to Capability.IMAGE_GEN,
            "BAAI/bge-m3" to Capability.EMBEDDING,
            "lightonai/LightOnOCR" to Capability.OCR
        )

        for ((id, capability) in expected) {
            val info = ModelInspector.inspect(ModelEntry(id))
            assertEquals(id, setOf(capability), info.caps)
            assertEquals(id, InfoSource.NAME, info.source)
        }
    }

    @Test
    fun `Bare vision chat id keeps chat vision and reasoning guesses`() {
        val info = ModelInspector.inspect(ModelEntry("Qwen/Qwen3-VL-30B"))

        assertEquals(
            setOf(Capability.CHAT, Capability.VISION, Capability.REASONING),
            info.caps
        )
        assertEquals(InfoSource.NAME, info.source)
    }

    @Test
    fun `Vision reranker name is not guessed as chat`() {
        val info = ModelInspector.inspect(ModelEntry("Qwen/Qwen3-VL-Reranker-2B"))

        assertTrue(info.caps.isEmpty())
        assertFalse(info.can(Capability.CHAT))
        assertEquals(InfoSource.NAME, info.source)
    }

    @Test
    fun `Catalogue enrichment matches different organization names`() {
        val catalogue = ModelInspector.catalogue(
            listOf(
                entry(
                    "z-ai/glm-5.4",
                    """
                    {
                      "architecture": {
                        "input_modalities": ["text", "image"],
                        "output_modalities": ["text"]
                      },
                      "supported_parameters": ["reasoning", "tools"],
                      "context_length": 131072,
                      "top_provider": {"max_completion_tokens": 8192},
                      "pricing": {"prompt": "12", "completion": "60"},
                      "benchmarks": {
                        "artificial_analysis": {"intelligence_index": 61}
                      }
                    }
                    """
                )
            )
        )
        val publicInfo = catalogue.getValue("glm-5.4")
        val enriched = ModelInspector.enrich(
            ModelInspector.inspect(ModelEntry("zai-org/GLM-5.4:relay")),
            catalogue
        )

        assertEquals(InfoSource.PUBLIC, enriched.source)
        assertEquals(publicInfo.caps, enriched.caps)
        assertEquals(131_072, requireNotNull(enriched.contextTokens))
        assertEquals(8_192, requireNotNull(enriched.maxOutputTokens))
        assertEquals(61, requireNotNull(enriched.quality))
        assertNull(publicInfo.priceIn)
        assertNull(publicInfo.priceOut)
        assertNull(enriched.priceIn)
        assertNull(enriched.priceOut)
    }

    @Test
    fun `Catalogue enrichment ignores the FP8 build suffix`() {
        val catalogue = ModelInspector.catalogue(
            listOf(
                entry(
                    "Qwen/Qwen3-8B",
                    """
                    {
                      "capabilities": {
                        "completion_chat": true,
                        "vision": true
                      },
                      "context_length": 32768,
                      "benchmarks": {
                        "artificial_analysis": {"intelligence_index": 50}
                      }
                    }
                    """
                )
            )
        )

        val enriched = ModelInspector.enrich(
            ModelInspector.inspect(ModelEntry("Qwen/Qwen3-8B-FP8")),
            catalogue
        )

        assertEquals(InfoSource.PUBLIC, enriched.source)
        assertTrue(enriched.can(Capability.VISION))
        assertEquals(32_768, requireNotNull(enriched.contextTokens))
        assertEquals(50, requireNotNull(enriched.quality))
    }

    @Test
    fun `Enrichment never copies catalogue prices`() {
        val local = ModelInfo(
            id = "acme/vision-model",
            caps = setOf(Capability.CHAT)
        )
        val public = ModelInfo(
            id = "other-org/vision-model",
            caps = setOf(Capability.CHAT, Capability.VISION),
            source = InfoSource.PUBLIC,
            priceIn = 4.0,
            priceOut = 12.0
        )

        val enriched = ModelInspector.enrich(local, mapOf("vision-model" to public))

        assertTrue(enriched.can(Capability.VISION))
        assertNull(enriched.priceIn)
        assertNull(enriched.priceOut)
    }

    @Test
    fun `Server declared capabilities and limits beat public information`() {
        val local = ModelInspector.inspect(
            entry(
                "acme/model",
                """
                {
                  "capabilities": {"completion_chat": true},
                  "context_length": 8192,
                  "max_output_tokens": 2048
                }
                """
            )
        )
        val catalogue = ModelInspector.catalogue(
            listOf(
                entry(
                    "acme/model",
                    """
                    {
                      "architecture": {
                        "input_modalities": ["text", "image"],
                        "output_modalities": ["text"]
                      },
                      "context_length": 131072,
                      "max_output_tokens": 16384
                    }
                    """
                )
            )
        )

        val enriched = ModelInspector.enrich(local, catalogue)

        assertEquals(setOf(Capability.CHAT), enriched.caps)
        assertEquals(InfoSource.SERVER, enriched.source)
        assertEquals(8_192, requireNotNull(enriched.contextTokens))
        assertEquals(2_048, requireNotNull(enriched.maxOutputTokens))
    }

    @Test
    fun `Whisper does not become chat through a public namesake`() {
        val local = ModelInspector.inspect(ModelEntry("openai/whisper-large-v3"))
        val catalogue = ModelInspector.catalogue(
            listOf(
                entry(
                    "openai/whisper-large-v3",
                    """
                    {
                      "capabilities": {"completion_chat": true},
                      "context_length": 128000,
                      "max_output_tokens": 4096
                    }
                    """
                )
            )
        )

        val enriched = ModelInspector.enrich(local, catalogue)

        assertEquals(setOf(Capability.TRANSCRIBE), enriched.caps)
        assertFalse(enriched.can(Capability.CHAT))
        assertEquals(InfoSource.NAME, enriched.source)
        assertNull(enriched.contextTokens)
        assertNull(enriched.maxOutputTokens)
    }

    @Test
    fun `Two zero prices make a model free`() {
        val info = ModelInspector.inspect(
            entry(
                "acme/free-model",
                """{"pricing":{"prompt":"0","completion":"0"}}"""
            )
        )

        assertEquals(0.0, requireNotNull(info.priceIn), 0.0)
        assertEquals(0.0, requireNotNull(info.priceOut), 0.0)
        assertTrue(info.isFree)
    }

    @Test
    fun `Failed user test overrides a declared capability`() {
        val info = ModelInfo(
            id = "acme/model",
            caps = setOf(Capability.CHAT, Capability.VISION),
            source = InfoSource.SERVER,
            tested = mapOf(Capability.VISION to false)
        )

        assertFalse(info.can(Capability.VISION))
        assertTrue(info.can(Capability.CHAT))
        assertEquals(InfoSource.TESTED, info.sourceOf(Capability.VISION))
        assertFalse(Capability.VISION in info.allCaps)
    }

    private fun entry(id: String, json: String): ModelEntry =
        ModelEntry(id, Json.parseToJsonElement(json) as JsonObject)
}
