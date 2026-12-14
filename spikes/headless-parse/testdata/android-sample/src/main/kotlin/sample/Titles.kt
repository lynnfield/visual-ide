package sample

// Android code reads resources through the generated R class, which only exists after AGP's
// resource processing has run. Reading the classpath alone doesn't produce it.
object Titles {
    val share: Int = R.string.share_title
}
