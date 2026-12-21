package ist.civil.compose.network

import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.cio.CIO

internal actual fun platformHttpClientEngineFactory(): HttpClientEngineFactory<*> = CIO
