package cz.cartkit.shared.flyer

// Limity vstupu před parsováním a předáním HTTP transportu.
const val RECIPE_BYTES = 256 * 1024
const val RESPONSE_BYTES = 2 * 1024 * 1024
internal const val RECIPE_DEPTH = 16
internal const val RESPONSE_DEPTH = 64
internal const val MAX_STEPS = 64
internal const val MAX_REDIRECTS = 3

// Rozpočet práce a výstupu pro jedno volání fáze interpretu.
internal const val PHASE_REQUESTS = 128
internal const val PHASE_BYTES = 32 * 1024 * 1024
internal const val MAX_WORK = 50_000
internal const val MAX_ROWS = 8_192
internal const val MAX_BATCHES = 128
internal const val MAX_PAGES = 256
internal const val MAX_OUTPUT = 8_000_000
internal const val MAX_JSON_TOKENS = 120_000
internal const val MAX_TAG = 4_096
internal const val MAX_CAPTURE = 2_048
internal const val MAX_MARKER = 128
internal const val MAX_NAMES = 32
internal const val MAX_EXPR = 2_048
internal const val MAX_RENDER = 65_536
internal const val MAX_URL = 8_192
internal const val MAX_PATH = 192
internal const val MAX_DATE_TEXT = 64
internal const val MAX_IMAGES = 16

// Tolerance vadných řádků, délka platnosti a rozpočet celé obnovy letáků.
internal const val BAD_PERCENT = 20
internal const val MAX_RANGE_DAYS = 62
internal const val SCAN_CHARS = 64 * 1024 * 1024
internal const val REFRESH_FLYERS = 32
internal const val REFRESH_REQUESTS = 200
internal const val REFRESH_BYTES = 64 * 1024 * 1024
