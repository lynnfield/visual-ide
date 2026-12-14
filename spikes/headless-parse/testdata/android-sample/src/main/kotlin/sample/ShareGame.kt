package sample

// A port typed with an Android platform class (android.content.Intent, from android.jar) and one
// with an AAR class (androidx.core.app.ShareCompat.IntentBuilder), in the generated fully qualified
// shape: resolving it needs the Android boot classpath and AGP's AAR transform.
class ShareGame<Input, T1, T2>(
    val buildIntent: com.genovich.components.Action<Input, android.content.Intent>,
    val share: com.genovich.components.Action<android.content.Intent, T1>,
    val builder: com.genovich.components.Action<androidx.core.app.ShareCompat.IntentBuilder, T2>,
) : com.genovich.components.Action<Input, T1>() {
    override suspend operator fun invoke(input: Input): T1 =
        run {
            val step1 = buildIntent(input)
            val step2 = share(step1)
            step2
        }
}
