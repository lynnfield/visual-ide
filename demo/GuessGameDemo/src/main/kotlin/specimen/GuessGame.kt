package specimen

            @com.genovich.components.Node
            @com.genovich.components.Diagram(version = 1, checksum = "sha256:4dadaa7564c26b39974124d391225f1f323f9b391e3678d069217af15188f8ef")
            class `GuessGame`<Input, T1, T2, T3>(
val `askGuess`: com.genovich.components.Action<Input, T1>,
val `compare`: com.genovich.components.Action<kotlin.Pair<Input, T1>, T2>,
val `showResult`: com.genovich.components.Action<T2, T3>) : com.genovich.components.Action<Input, T3>() {
                override suspend operator fun invoke(input: Input): T3 =
                    com.genovich.components.updateLoopUntil(input) { state ->
    run {
        val step1 = `askGuess`(state)
        val step2 = state.to(step1)
        val step3 = `compare`(step2)
        val step4 = when (val branch = step3) {
        is specimen.TooLow -> run {
        val step1 = `showResult`(branch)
        val step2 = state
        val step3 = com.genovich.components.OneOf.First(step2)
        step3
    }
        is specimen.TooHigh -> run {
        val step1 = `showResult`(branch)
        val step2 = state
        val step3 = com.genovich.components.OneOf.First(step2)
        step3
    }
        is specimen.Correct -> run {
        val step1 = `showResult`(branch)
        val step2 = com.genovich.components.OneOf.Second(step1)
        step2
    }
        else -> TODO("implement body")
    }
        step4
    }
}
            }
