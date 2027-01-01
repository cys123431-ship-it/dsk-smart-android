package com.dskapp.data.media

import com.dskapp.data.ai.ProviderConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64
import java.util.concurrent.TimeUnit

class MediaClientTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val server = MockWebServer()
    private lateinit var media: MediaClient

    @Before
    fun setUp() {
        server.start()
        media = MediaClient(OkHttpClient()) {
            ProviderConfig(
                baseUrl = server.url("/").toString().removeSuffix("/"),
                apiKey = "test-key",
                model = "remote-model"
            )
        }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun generatesImageFromBase64Answer() = runBlocking {
        server.enqueue(jsonResponse(200, """
            {
              "data": [{"b64_json": "${encodedPng()}"}],
              "usage": {"cost": 0.02}
            }
        """.trimIndent()))

        val result = media.draw(ImageRequest(model = "image", prompt = "파란 문"))

        assertEquals(1, result.images.size)
        assertArrayEquals(png(), result.images[0].bytes)
        assertEquals("image/png", result.images[0].mime)
        assertEquals(0.02, result.costUsd)
        assertEquals(emptyList<String>(), result.notes)
        val request = nextRequest()
        assertEquals("/images/generations", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"model\":\"remote-model\""))
        assertTrue(body.contains("\"prompt\":\"파란 문\""))
    }

    @Test
    fun generatesImageFromUrlAnswer() = runBlocking {
        server.enqueue(jsonResponse(200, """
            {"data": [{"url": "data:image/png;base64,${encodedPng()}"}]}
        """.trimIndent()))

        val result = media.draw(ImageRequest(model = "image", prompt = "구름"))

        assertEquals(1, result.images.size)
        assertArrayEquals(png(), result.images.single().bytes)
        assertEquals("image/png", result.images.single().mime)
        assertEquals("/images/generations", nextRequest().path)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun editsImageWithPictureAndMaskMultipartParts() = runBlocking {
        server.enqueue(jsonResponse(200, """{"data":[{"b64_json":"${encodedPng()}"}]}"""))

        media.draw(
            ImageRequest(
                model = "image",
                prompt = "배경을 바꿔 주세요",
                references = listOf(MediaFile(png(), "image/png")),
                mask = MediaFile(png(), "image/png")
            )
        )

        val request = nextRequest()
        assertEquals("/images/edits", request.path)
        assertTrue(request.getHeader("Content-Type").orEmpty().startsWith("multipart/form-data"))
        val multipart = String(request.body.readByteArray(), Charsets.ISO_8859_1)
        assertTrue(multipart.contains("name=\"model\""))
        assertTrue(multipart.contains("remote-model"))
        assertTrue(multipart.contains("name=\"prompt\""))
        assertTrue(multipart.contains("name=\"image\"; filename=\"image0.png\""))
        assertTrue(multipart.contains("name=\"mask\"; filename=\"mask.png\""))
        assertTrue(multipart.contains("Content-Type: image/png"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun dropsRefusedOptionAndRepeatsRequestOnceWithoutIt() = runBlocking {
        server.enqueue(jsonResponse(400, """{"error":{"message":"Unknown option: quality"}}"""))
        server.enqueue(jsonResponse(200, """{"data":[{"b64_json":"${encodedPng()}"}]}"""))

        val result = media.draw(
            ImageRequest(
                model = "image",
                prompt = "숲",
                size = "1024x1024",
                quality = "high"
            )
        )

        val first = nextRequest().body.readUtf8()
        val second = nextRequest().body.readUtf8()
        assertTrue(first.contains("\"quality\":\"high\""))
        assertFalse(second.contains("\"quality\""))
        assertTrue(second.contains("\"size\":\"1024x1024\""))
        assertEquals(
            listOf("이 모델은 '품질' 설정을 받지 않아 빼고 만들었습니다."),
            result.notes
        )
        assertEquals(1, result.images.size)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun missingImageEndpointFallsBackToChatEndpoint() = runBlocking {
        server.enqueue(jsonResponse(404, """{"error":{"message":"No image endpoint"}}"""))
        server.enqueue(jsonResponse(200, """
            {
              "choices": [{
                "message": {
                  "images": [{
                    "image_url": {"url": "data:image/png;base64,${encodedPng()}"}
                  }]
                }
              }]
            }
        """.trimIndent()))

        val result = media.draw(
            ImageRequest(model = "image", prompt = "별이 빛나는 밤", size = "1024x1024")
        )

        assertArrayEquals(png(), result.images.single().bytes)
        assertEquals("/images/generations", nextRequest().path)
        val chat = nextRequest()
        assertEquals("/chat/completions", chat.path)
        val body = chat.body.readUtf8()
        assertTrue(body.contains("\"modalities\":[\"image\",\"text\"]"))
        assertTrue(body.contains("Image size: 1024x1024."))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun serverFailureIsNotSentTwice() = runBlocking {
        server.enqueue(jsonResponse(503, """{"error":{"message":"quality failed after charging"}}"""))

        val error = expectMediaError {
            media.draw(
                ImageRequest(
                    model = "image",
                    prompt = "바다",
                    quality = "high"
                )
            )
        }

        assertEquals(MediaProblem.SERVER, error.problem)
        assertEquals(503, error.status)
        assertTrue(error.message.orEmpty().contains("quality failed after charging"))
        nextRequest()
        assertEquals(1, server.requestCount)
    }

    @Test
    fun serverErrorTextReachesException() = runBlocking {
        val detail = "prompt에 허용되지 않는 표현이 있습니다."
        server.enqueue(jsonResponse(400, """{"error":{"message":"$detail"}}"""))

        val error = expectMediaError {
            media.draw(ImageRequest(model = "image", prompt = "그림"))
        }

        assertEquals(MediaProblem.BAD_REQUEST, error.problem)
        assertEquals(400, error.status)
        assertTrue(error.message.orEmpty().contains(detail))
        assertTrue(error.message.orEmpty().contains(MediaProblem.BAD_REQUEST.hint))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun speechReturnsAudioBytes() = runBlocking {
        val audio = byteArrayOf(0, 1, 2, 3, -1, -2)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "audio/mpeg")
                .setBody(Buffer().write(audio))
        )

        val result = media.speak(
            SpeechRequest(
                model = "speech",
                text = "안녕하세요.",
                voice = "alloy",
                speed = 1.25,
                style = "차분하게"
            )
        )

        assertArrayEquals(audio, result.bytes)
        assertEquals("audio/mpeg", result.mime)
        val request = nextRequest()
        assertEquals("/audio/speech", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"input\":\"안녕하세요.\""))
        assertTrue(body.contains("\"voice\":\"alloy\""))
        assertTrue(body.contains("\"response_format\":\"mp3\""))
        assertTrue(body.contains("\"speed\":1.25"))
        assertTrue(body.contains("\"instructions\":\"차분하게\""))
    }

    @Test
    fun transcriptionReadsSegments() = runBlocking {
        server.enqueue(jsonResponse(200, """
            {
              "text": "전체 내용",
              "language": "ko",
              "segments": [
                {"start": 0.25, "end": 1.5, "text": " 안녕하세요 ", "speaker": "A"},
                {"start": 2, "end": 3, "text": "   "}
              ]
            }
        """.trimIndent()))

        val result = media.transcribe("whisper", audioFile(), "audio/wav", "ko", "이전 내용")

        assertEquals("전체 내용", result.text)
        assertEquals("ko", result.language)
        assertEquals(listOf(SpokenPart(0.25, 1.5, "안녕하세요", "A")), result.parts)
        val request = nextRequest()
        assertEquals("/audio/transcriptions", request.path)
        val multipart = String(request.body.readByteArray(), Charsets.ISO_8859_1)
        assertTrue(multipart.contains("verbose_json"))
        assertTrue(multipart.contains("timestamp_granularities[]"))
        assertTrue(multipart.contains("segment"))
    }

    @Test
    fun transcriptionReadsAnswerWithoutSegments() = runBlocking {
        server.enqueue(jsonResponse(200, """{"text":"  글자만 있습니다.  "}"""))

        val result = media.transcribe("whisper", audioFile(), "audio/wav", null)

        assertEquals("글자만 있습니다.", result.text)
        assertEquals(emptyList<SpokenPart>(), result.parts)
        assertNull(result.language)
        assertEquals("/audio/transcriptions", nextRequest().path)
    }

    @Test
    fun authorizationHeaderIsSent() = runBlocking {
        server.enqueue(jsonResponse(200, """{"data":[{"b64_json":"${encodedPng()}"}]}"""))

        media.draw(ImageRequest(model = "image", prompt = "나무"))

        assertEquals("Bearer test-key", nextRequest().getHeader("Authorization"))
    }

    @Test
    fun classifiesFailuresIntoProblemKinds() {
        assertEquals(MediaProblem.REFUSED, MediaClient.classify(400, "content_policy violation"))
        assertEquals(MediaProblem.CREDIT, MediaClient.classify(402, ""))
        assertEquals(MediaProblem.CREDIT, MediaClient.classify(429, "insufficient quota"))
        assertEquals(MediaProblem.KEY, MediaClient.classify(401, ""))
        assertEquals(MediaProblem.KEY, MediaClient.classify(403, ""))
        assertEquals(MediaProblem.NOT_SUPPORTED, MediaClient.classify(404, ""))
        assertEquals(MediaProblem.NOT_SUPPORTED, MediaClient.classify(501, ""))
        assertEquals(MediaProblem.TOO_LARGE, MediaClient.classify(413, ""))
        assertEquals(MediaProblem.BUSY, MediaClient.classify(429, ""))
        assertEquals(MediaProblem.BAD_REQUEST, MediaClient.classify(400, ""))
        assertEquals(MediaProblem.BAD_REQUEST, MediaClient.classify(422, ""))
        assertEquals(MediaProblem.SERVER, MediaClient.classify(500, ""))
    }

    private fun nextRequest(): RecordedRequest =
        server.takeRequest(2, TimeUnit.SECONDS) ?: throw AssertionError("요청이 도착하지 않았습니다.")

    private fun jsonResponse(code: Int, body: String): MockResponse =
        MockResponse()
            .setResponseCode(code)
            .setHeader("Content-Type", "application/json")
            .setBody(body)

    private fun audioFile(): File = folder.newFile("speech.wav").apply {
        writeBytes(byteArrayOf(1, 2, 3, 4))
    }

    private suspend fun expectMediaError(block: suspend () -> Any?): MediaError {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: MediaError) {
            return e
        }
        throw AssertionError("MediaError가 발생해야 합니다.")
    }

    private fun encodedPng(): String = Base64.getEncoder().encodeToString(png())

    private fun png(): ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x00
    )
}
