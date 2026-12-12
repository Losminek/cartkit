package cz.cartkit.shared.ocr

import cz.cartkit.shared.flyer.NormRect
import java.nio.file.Files
import kotlin.test.*

class OcrReplayCasesTest {
    private fun line(text: String, x: Double = .1, y: Double = .2, width: Double = .2, height: Double = .1) =
        OcrLine(text, NormRect(x, y, width, height), 88, height)

    private fun suggest(vararg lines: OcrLine) = OcrSuggestion.from(OcrResult(lines.toList(), 0)).priceMinor

    private fun missed(category: String, vararg lines: OcrLine, words: List<ReplayWord> = emptyList()) {
        assertNull(suggest(*lines))
        assertEquals(category, mismatch(lines.toList(), words, setOf(1290L), null))
    }

    @Test fun wholeCrownsWithDashAndRange() {
        for (price in listOf("12,-", "12.-", "12,–", "12.–", "12.– Kč")) {
            assertEquals(1200L, PriceText.parse(listOf(line(price))))
            assertEquals(1200L, suggest(line(price)))
        }
        for (text in listOf("12.–15", "12.– 15", "12–15", "12.–/kg", "-12.–", "12.– %")) {
            assertNull(suggest(line(text)))
        }
    }

    @Test fun raisedCentsNeedLegibleDigitsAndGeometry() {
        val crowns = line("12")
        val raised = line("90", x = .31, y = .2, width = .08, height = .04)
        assertEquals(1290L, suggest(crowns, raised))
        for (raw in listOf("1290", "12\"", "12°", "12⁹⁰")) missed("possible-raised-cents", line(raw))
    }

    @Test fun letterInsideAmount() {
        for (text in listOf("12,9O", "I2,90", "l2,90")) missed("digit-letter", line(text))
    }

    @Test fun decimalSplitIntoTwoWords() {
        val split = line("12, 90")
        val words = listOf(ReplayWord("12,", 0), ReplayWord("90", 0))
        assertEquals("split-price", mismatch(listOf(split), words, setOf(1290), null))
        assertEquals(1290L, suggest(split))
        assertEquals(7384L, suggest(line("73. 84 Kč")))
        assertEquals(1707L, suggest(line("17. 07 Kč")))
        for (raw in listOf("73 84", "73, 8", "kg 73, 84", "73, 84/kg", "od 73. 84", "73, 84 %", "17. 07"))
            assertNull(suggest(line(raw)))
    }

    @Test fun nearbySmallCurrencyAmountCorroboratesLargeCrowns() {
        val big = line("73°", height = .16)
        val detail = line("7384 Kč", y = .4, height = .04)
        assertEquals(7384L, PriceText.parse(listOf(big, detail)))
        assertEquals(7384L, suggest(big, detail, line("27,34", y = .7, height = .025)))
        for (other in listOf(detail.copy(text = "7284 Kč"), detail.copy(text = "kg 7384 Kč"),
                detail.copy(text = "1 7384 Kč"), detail.copy(text = "7384 Kč/l"),
                line("7384 Kč", x = .75, height = .04), line("7384 Kč", y = .85, height = .04),
                line("7384 Kč", height = .15), detail.copy(confidence = 35))) assertNull(suggest(big, other))
        assertNull(suggest(big, detail, detail.copy(text = "7338 Kč")))
        assertNull(suggest(big, detail, line("27,34", height = .14)))
        assertNull(suggest(big.copy(confidence = 35), detail))
        assertNull(suggest(line("kg 73,84"), line("l 27,34")))
    }

    @Test fun labelledReferenceAndNearbyProminentOffer() {
        val reference = line("Běžná cena 84,-", height = .04)
        val offer = line("73,84", y = .27, height = .12)
        val heading = line("Zboží", y = .65, height = .22)
        assertNull(suggest(reference, heading))
        assertEquals(7384L, suggest(reference, offer, heading))
        assertNull(suggest(reference.copy(confidence = 40), heading))
        assertNull(suggest(reference, line("73,84", x = .72, y = .27, height = .12), heading))
        assertNull(suggest(reference, line("73,84", y = .72, height = .12), heading))
        assertNull(suggest(reference, offer.copy(text = "92,31"), heading))
        assertNull(suggest(reference, offer, line("27,34", y = .85)))
    }

    @Test fun unreadableOfferLeavesPriceEmptyBesideRegularPrice() {
        val reference = line("Běžná cena 29,90", height = .04)
        val name = line("Zboží", y = .62, height = .08)
        for (fragment in listOf("19", "1990")) {
            assertNull(suggest(reference, line(fragment, y = .26, height = .16), name))
        }
        // Even a reference above the height threshold is still labelled as regular.
        assertNull(suggest(reference, name))
    }

    @Test fun twoPricesWithoutStrikeInformation() {
        val old = line("19,90", height = .15)
        val offer = line("12,90", y = .45)
        val lines = listOf(old, offer)
        assertEquals(1990L, PriceText.parse(lines))
        assertEquals("multiple-prices", mismatch(lines, emptyList(), setOf(1290), 1990))
        missed("multiple-prices", old, offer)
    }

    @Test fun detachedUnitLabel() {
        for (unit in listOf("1 kg", "1 l")) {
            val label = line(unit, y = .1)
            val price = line("45,80 Kč", y = .22)
            val result = suggest(label, price)
            assertEquals(4580L, result)
            assertEquals("possible-unit-price", mismatch(listOf(label, price), emptyList(), setOf(1290), result))
            assertNull(suggest(line("$unit 45,80 Kč")))
        }
    }

    @Test fun priceBelowHeightThreshold() {
        missed("height-filter", line("Zboží", height = .25), line("12,90", y = .6))
    }

    @Test fun unreadableText() {
        missed("unclassified", line("?"))
    }

    @Test fun mismatchRequiresVisibleEvidenceForEachCategory() {
        fun reason(text: String, expected: Long = 7384, actual: Long? = null) =
            mismatch(listOf(line(text)), text.split(" ").map { ReplayWord(it, 0) }, setOf(expected), actual)
        assertEquals("digit-letter", reason("|3,SB", 1358))
        assertEquals("other-explicit-amount", reason("48,32", actual = 4832))
        assertEquals("possible-unit-price", reason("48,32/kg", actual = 4832))
        assertEquals("expected-in-line", reason("73,84 / ks"))
        assertEquals("merged-digits", reason("7384Kč"))
        assertEquals("whole-without-marker", reason("73", 7300))
        assertEquals("crowns-without-cents", reason("73"))
        assertEquals("cents-without-crowns", reason("84"))
        assertEquals("no-crown-digits", reason("balení 42"))
        assertEquals("empty-ocr", mismatch(emptyList(), emptyList(), setOf(7384), null))
        assertEquals("unclassified", reason("1732 g"))
    }

    @Test fun replayJoinsByIdCountsFailuresAndRejectsPartialSamples() {
        val root = Files.createTempDirectory("ocr-replay-test")
        try {
            val manifest = """[{"id":"billa-001","image":"images/b13.png","prices":[1290,1590]},
                {"id":"penny-002","image":"images/p13.jpg","prices":[5]},
                {"id":"penny-003","image":"images/p11.jpg","prices":[5]}]"""
            val word = """{"text":"X","box":[1,2,4,8],"confidence":90.5,"line":0,"lineHeight":6,
                "symbols":[{"text":"X","box":[1,2,4,8]}]}"""
            val ok = """{"id":"billa-001","width":900,"height":1200,"inverted":true,"words":[$word],"lines":[{"text":"Tajný název 15,90","confidence":90,"box":[0,0,1,1]}]}"""
            val wrong = ok.replace("billa-001", "penny-003")
            val fail = """{"id":"penny-002","failure":"TIMEOUT"}"""
            Files.writeString(root.resolve("manifest.json"), manifest)
            val dump = root.resolve("dump-pre-sparse.json")
            Files.writeString(dump, "[$fail,$wrong,$ok]")
            val report = replay(root)
            for (parser in listOf("PriceText", "OcrSuggestion")) {
                for (status in listOf("correct", "wrong", "empty")) {
                    assertContains(report, "$parser\t$status\t1/3\t33.3%")
                }
                assertContains(report, "penny-002\t$parser\tempty\tocr-TIMEOUT")
                assertContains(report, "billa-001\t$parser\tcorrect\tregular-price-selected")
                assertContains(report, "penny-003\t$parser\twrong\tregular-price-selected")
                assertContains(report, "$parser\tregular-price-selected\t2")
                assertContains(report, "$parser\tcorrect-regular-price-selected\t1")
            }
            assertFalse(report.any { "Tajný" in it })
            assertContains(report, "pre-sparse\tdev\tOcrSuggestion\t1\t1\t0\tNA\tNA")
            val timed = listOf(fail to 10000, wrong to 6, ok to 11).joinToString(",", "[", "]") { (row, ms) ->
                row.removeSuffix("}") + ""","millis":$ms}"""
            }
            Files.writeString(root.resolve("dump-price-line.json"), timed)
            val variant = replay(root, "dump-price-line.json")
            for (parser in listOf("OcrSuggestion", "PriceText")) {
                assertContains(variant, "price-line\tdev\t$parser\t1\t1\t0\t8.5\t11")
                assertContains(variant, "price-line\tcontrol\t$parser\t0\t0\t1\t10000.0\t10000")
                assertContains(variant, "price-line\tall\t$parser\t1\t1\t1\t11.0\t10000")
            }
            // Same minimum manifest price, once explicitly labelled regular and once unlabelled.
            val minimum = ok.replace("15,90", "12,90")
            for (labelled in listOf(false, true)) {
                val row = if (labelled) minimum.replace("Tajný název", "Běžná cena") else minimum
                Files.writeString(dump, "[$fail,$wrong,$row]")
                val rows = replay(root)
                val category = if (labelled) "regular-price-selected" else "-"
                assertContains(rows, "billa-001\tPriceText\tcorrect\t$category")
                if (!labelled) assertContains(rows, "billa-001\tOcrSuggestion\tcorrect\t-")
            }
            for (bad in listOf("[$ok]", "[$ok,$ok,$fail]", "[$ok,$wrong,$fail,$fail]")) {
                Files.writeString(dump, bad)
                assertFails { replay(root) }
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
