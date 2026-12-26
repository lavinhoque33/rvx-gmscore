/*
 * SPDX-License-Identifier: Apache-2.0
 * Modified by lavin33, 2026-12-04
 */
package org.microg.gms.common

import com.android.volley.Request
import com.android.volley.RequestQueue
import com.android.volley.toolbox.BaseHttpStack
import com.android.volley.toolbox.BasicNetwork
import com.android.volley.toolbox.HttpResponse
import com.android.volley.toolbox.HurlStack
import com.android.volley.toolbox.NoCache

/** Volley prints Request.url on slow or failed requests. Only the connection should see the real URL. */
object PrivateVolley {
    const val REDACTED_URL = "[private]"

    private val transport = object : BaseHttpStack() {
        override fun executeRequest(request: Request<*>, additionalHeaders: Map<String, String>): HttpResponse =
            (request.tag as HurlStack).executeRequest(request, additionalHeaders)
    }
    private val queue = RequestQueue(NoCache(), BasicNetwork(transport)).apply { start() }

    fun <T> add(destination: String, request: Request<T>): Request<T> {
        require(request.url == REDACTED_URL && request.tag == null)
        // Keep retries tied to this request. A shared URL must never coalesce different accounts' responses.
        request.setTag(HurlStack { destination })
        request.setShouldCache(false)
        return queue.add(request)
    }
}
