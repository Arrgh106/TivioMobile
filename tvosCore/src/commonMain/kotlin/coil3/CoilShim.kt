// tvOS stand-in for the slice of Coil's interceptor API that shared server code implements
// (Plex/Silo artwork signing and refresh). Coil has no tvOS build; the SwiftUI image loader
// can still run these interceptors through TivioImageRequests (see tvosMain) to get signed URLs.
package coil3.request

class ImageRequest private constructor(
    val data: Any?,
    val diskCacheKey: String?,
) {
    fun newBuilder(): Builder = Builder(data, diskCacheKey)

    class Builder internal constructor(private var data: Any?, private var diskCacheKey: String?) {
        constructor() : this(null, null)

        fun data(data: Any?): Builder = apply { this.data = data }
        fun diskCacheKey(key: String?): Builder = apply { diskCacheKey = key }
        fun build(): ImageRequest = ImageRequest(data, diskCacheKey)
    }
}

sealed interface ImageResult {
    val request: ImageRequest
}

class SuccessResult(override val request: ImageRequest) : ImageResult

class ErrorResult(override val request: ImageRequest, val throwable: Throwable) : ImageResult
