package com.zorzi.papote

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Speech to text through OpenAI's transcription endpoint. */
object Transcriber {
    private const val ENDPOINT = "https://api.openai.com/v1/audio/transcriptions"
    /** Used until another model is set in the app. */
    const val DEFAULT_MODEL = "gpt-transcribe"
    // Before the one retry of a failed request.
    private const val RETRY_DELAY_MS = 500L

    class ApiError(val status: Int, message: String) : IOException(message)

    /** Blocking. A network failure or a server error is retried once. */
    fun transcribe(wav: ByteArray, prompt: String, model: String, apiKey: String): String =
        try {
            sendOnce(wav, prompt, model, apiKey)
        } catch (e: IOException) {
            if (e is ApiError && e.status in 400..499 && e.status != 429) throw e
            Thread.sleep(RETRY_DELAY_MS)
            sendOnce(wav, prompt, model, apiKey)
        }

    private fun sendOnce(wav: ByteArray, prompt: String, model: String, apiKey: String): String {
        val boundary = "papote-${System.nanoTime()}"
        val body = ByteArrayOutputStream().apply {
            fun field(name: String, value: String) = write(
                "--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray()
            )
            field("model", model)
            field("prompt", prompt)
            write(
                ("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n" +
                    "Content-Type: audio/wav\r\n\r\n").toByteArray()
            )
            write(wav)
            write("\r\n--$boundary--\r\n".toByteArray())
        }.toByteArray()

        val conn = URL(ENDPOINT).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 15_000
            conn.readTimeout = 90_000
            conn.setFixedLengthStreamingMode(body.size)
            conn.setRequestProperty("Authorization", "Bearer $apiKey")
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            conn.outputStream.use { it.write(body) }

            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (status !in 200..299) throw ApiError(status, "OpenAI API error: $status - ${errorMessage(text)}")
            return JSONObject(text).getString("text").trim()
        } finally {
            conn.disconnect()
        }
    }

    private fun errorMessage(body: String): String =
        runCatching { JSONObject(body).getJSONObject("error").getString("message") }.getOrDefault(body.take(300))
}
