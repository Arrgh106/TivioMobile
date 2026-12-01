// tvOS stand-in for coil3.network.HttpException (see coil3/CoilShim.kt).
package coil3.network

class NetworkResponse(val code: Int)

class HttpException(val response: NetworkResponse) : RuntimeException("HTTP ${response.code}")
