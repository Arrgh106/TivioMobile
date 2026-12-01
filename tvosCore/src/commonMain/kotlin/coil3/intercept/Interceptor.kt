// tvOS stand-in for coil3.intercept.Interceptor (see coil3/CoilShim.kt).
package coil3.intercept

import coil3.request.ImageRequest
import coil3.request.ImageResult

fun interface Interceptor {
    suspend fun intercept(chain: Chain): ImageResult

    interface Chain {
        val request: ImageRequest
        fun withRequest(request: ImageRequest): Chain
        suspend fun proceed(): ImageResult
    }
}
