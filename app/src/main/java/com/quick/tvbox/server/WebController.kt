package com.quick.tvbox.server

import com.quick.tvbox.event.AppEventBus
import com.quick.tvbox.event.RefreshEvent
import fi.iki.elonen.NanoHTTPD

class WebController(port: Int = 12345) : NanoHTTPD(port) {

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri?.trim() ?: ""
        if (session.method == Method.GET) {
            when (uri) {
                "/", "/index.html", "/api/remote/version" -> {
                    return newFixedLengthResponse(Response.Status.OK, MIME_PLAINTEXT, hello())
                }
                "/api/updateUrl" -> {
                    val url = session.parameters["url"]?.firstOrNull() ?: ""
                    return newFixedLengthResponse(Response.Status.OK, MIME_PLAINTEXT, play(url))
                }
            }
        }
        return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not Found")
    }

    fun hello(): String {
        return "hello"
    }

    fun play(url: String): String {
        return try {
            AppEventBus.postRefresh(RefreshEvent.TYPE_PUSH_URL, url)
            "ok"
        } catch (e: Exception) {
            e.printStackTrace()
            "error:" + e.message
        }
    }
}
