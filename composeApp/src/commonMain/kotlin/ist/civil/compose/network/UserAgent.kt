package ist.civil.compose.network

object UserAgent {
    const val APP_NAME = "civil.ist"
    const val CLIENT_NAME = "civil.ist"
}

fun String.asClientTag(): Array<String> = arrayOf(
    "client",
    this
)