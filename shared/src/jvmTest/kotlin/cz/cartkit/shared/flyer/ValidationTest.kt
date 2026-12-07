package cz.cartkit.shared.flyer

import kotlin.test.*

internal fun binding(steps: String, variables: String = """["saved"]""") =
    """{"schemaVersion":1,"chain":"globus","vars":$variables,"params":{},"list":[$steps],"pages":[],"items":[]}""".encodeToByteArray()
internal const val emitMeta = """{"op":"emit","id":"1","name":"Leták","from":"2026-12-01","to":"2026-12-31"}"""

class ValidationTest {
    @Test fun duplicateOperationRejectsWholeRecipe() {
        val duplicate = emitMeta.replace(""""op":"emit"""", """"op":"ignored","op":"emit"""")
        errorKind(FailureKind.VALIDATION) { Recipe.load(binding(duplicate)) }
    }

    @Test fun unknownOperation() {
        errorKind(FailureKind.VALIDATION) { Recipe.load(binding("""{"op":"other"},$emitMeta""")) }
    }
    @Test fun unknownWriteTarget() {
        for (target in listOf("missing", "doc", "id")) errorKind(FailureKind.VALIDATION) {
            Recipe.load(binding("""{"op":"set","as":"$target","value":"1"},$emitMeta"""))
        }
    }
    @Test fun recipeCannotAddHostsOrChangeSchema() {
        val valid = binding(emitMeta).decodeToString()
        for (extra in listOf(""""hosts":[],"schemaVersion":1""", """"schemaVersion":2""")) {
            errorKind(FailureKind.VALIDATION) { Recipe.load(valid.replace(""""schemaVersion":1""", extra).encodeToByteArray()) }
        }
    }
    @Test fun badJsonAndUtf8() {
        errorKind(FailureKind.VALIDATION) { Recipe.load("""{"schemaVersion":1,""".encodeToByteArray()) }
        errorKind(FailureKind.VALIDATION) { Recipe.load(byteArrayOf(0xc0.toByte(), 0xaf.toByte())) }
    }
    @Test fun byteCountStepsAndDepth() {
        errorKind(FailureKind.LIMIT) { Recipe.load(ByteArray(RECIPE_BYTES + 1)) }
        val step = """{"op":"set","as":"saved","value":"x"}"""
        errorKind(FailureKind.LIMIT) { Recipe.load(binding(List(64) { step }.joinToString(",") + "," + emitMeta)) }
        val tree = "[".repeat(18) + "]".repeat(18)
        errorKind(FailureKind.LIMIT) { Recipe.load(binding(emitMeta, tree)) }
    }
    @Test fun dangerousPatternRejectedForShortInput() {
        for (pattern in listOf("(a+)+$", "(a|a)*b", ".*.*=.*", "")) {
            val steps = """{"op":"capture","as":"saved","after":"a","pattern":"$pattern"},$emitMeta"""
            assertEquals(FailureKind.VALIDATION, assertFailsWith<RecipeError> { Recipe.load(binding(steps)) }.kind)
        }
    }
    @Test fun pennyYearBoundaryUsesFixedTodayOnEitherSide() {
        val range = "2026-12-29" to "2027-01-04"
        assertEquals(range, dateRange("29. 12. - 4. 1.", "2026-12-30"))
        assertEquals(range, dateRange("29. 12. - 4. 1.", "2027-01-02"))
        errorKind(FailureKind.DATA) { dateRange("31. 2. - 1. 3.", "2026-12-04") }
    }
}
