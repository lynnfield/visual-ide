package com.genovich.visualide.actions

/**
 * Drops every [Ref] step that only names the value already flowing in, given that value's name
 * ([name]): `show(step1)` right after `val step1 = …` is just `show`, `toggleFavorite(post.id)`
 * after `showArticle(…)` in a block that started from `post` keeps its `post` (a reach-back).
 *
 * The parsers keep a call's name argument as a `Ref` step because they can't see which value is
 * flowing in; the enclosing nodes can, so this runs once over a parsed definition's body
 * ([ActionDefinition.parse]). Inside a [Passing] the value flowing into step `i` is step `i - 1`'s
 * name (the block's own value for the first); a loop's step gets its state's name, a [Branch] arm
 * its subject's, a [Race] branch its parameter's.
 */
fun ActionLayout.flowing(name: String): ActionLayout = when (this) {
    is Passing -> {
        val steps = body.mapIndexed { i, step -> step.flowing(if (i == 0) name else nameOf(i - 1)) }
        val first = steps.firstOrNull()
        // Only a sequence a nested call built (`f(x)` is `x`, then `f`) starts with a bare Ref;
        // its steps have no names, so dropping one renames nothing.
        if (bindings.isEmpty() && steps.size > 1 && first is Ref && first.name == name) {
            steps.drop(1).singleOrNull() ?: Passing(steps.drop(1))
        } else {
            copy(body = steps)
        }
    }

    is StateLoop -> copy(body = body?.flowing(stateName))
    is EndlessLoop -> copy(body = body?.flowing(stateName))
    is ScopeCall -> copy(body = body?.flowing(name))
    is Branch -> copy(cases = cases.map { case -> case.copy(body = case.body?.flowing(subjectName)) })
    is Race -> copy(branches = branches.mapIndexed { i, branch -> branch?.flowing(parameterName(i)) })
    is Tuple -> copy(first = first?.flowing(name), second = second?.flowing(name))
    is Copy -> copy(source = source?.flowing(name), fields = fields.map { it.copy(value = it.value?.flowing(name)) })
    is Construct -> copy(arguments = arguments.map { it?.flowing(name) })
    else -> this
}
