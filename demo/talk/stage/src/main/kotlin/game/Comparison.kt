package game

sealed interface Comparison

data object TooLow : Comparison
data object TooHigh : Comparison
data object Correct : Comparison
