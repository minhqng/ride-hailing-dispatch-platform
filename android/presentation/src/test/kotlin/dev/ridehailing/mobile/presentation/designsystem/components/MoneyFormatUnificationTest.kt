package dev.ridehailing.mobile.presentation.designsystem.components

import dev.ridehailing.mobile.presentation.driver.offer.formatOfferFare
import dev.ridehailing.mobile.presentation.navigation.production.formatGrossAmount
import dev.ridehailing.mobile.presentation.rider.membership.RiderMembershipFormatting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R1-O6: the app carried more than one renderer for the same kind of money.
 * [formatFareAmount] rendered "131.153 ₫" while the earnings/offer/membership
 * renderers rendered "131.153đ". Every one of them formats the same value —
 * server-supplied whole-đồng minor units — so a rider or driver could see two
 * different currency renderings for the same amount.
 *
 * These assertions pin the single canonical format. They never pin a different
 * number: the grouping and the digits are identical in every formatter, and
 * every case below is the same amount.
 */
class MoneyFormatUnificationTest {

    private val dongSign = '\u20ab' // ₫ DONG SIGN
    private val legacyGlyph = '\u0111' // đ LATIN SMALL LETTER D WITH STROKE

    @Test
    fun everyMoneyRendererUsesTheCanonicalDongFormat() {
        assertEquals("131.153 ₫", formatFareAmount(131_153L, "VND"))
        assertEquals("131.153 ₫", formatGrossAmount(131_153L, "VND"))
        assertEquals("131.153 ₫", formatGrossAmount(131_153L, "vnd"))
        assertEquals("131.153 ₫", formatOfferFare(131_153L, "VND"))
        assertEquals("Tối đa 131.153 ₫", RiderMembershipFormatting.maxDiscountLabel(131_153L))
    }

    @Test
    fun noMoneyRendererEmitsTheLegacyDongGlyph() {
        val rendered = listOf(
            formatFareAmount(131_153L, "VND"),
            formatGrossAmount(131_153L, "VND"),
            formatOfferFare(131_153L, "VND"),
            RiderMembershipFormatting.maxDiscountLabel(131_153L)
        )
        // Only the currency suffix is governed: Vietnamese words legitimately
        // contain the letter đ ("Tối đa"), so the check is on the suffix.
        rendered.forEach { value ->
            assertTrue("must end with the đồng sign: <$value>", value.endsWith(" $dongSign"))
            assertFalse("must not end with the legacy glyph: <$value>", value.endsWith(legacyGlyph))
        }
    }

    @Test
    fun groupingAndDigitsAreIdenticalAcrossRenderers() {
        // Unification must not alter any amount: strip the currency suffix and
        // the digits/grouping must match exactly.
        listOf(0L, 1_000L, 131_153L, 1_250_000L).forEach { amount ->
            val canonicalDigits = formatFareAmount(amount, "VND").removeSuffix(" ₫")
            assertEquals(canonicalDigits, formatGrossAmount(amount, "VND").removeSuffix(" ₫"))
            assertEquals(canonicalDigits, formatOfferFare(amount, "VND").removeSuffix(" ₫"))
            assertEquals(
                "Tối đa $canonicalDigits ₫",
                RiderMembershipFormatting.maxDiscountLabel(amount)
            )
        }
        assertEquals("131.153", formatFareAmount(131_153L, "VND").removeSuffix(" ₫"))
    }

    @Test
    fun nonVndCurrenciesKeepTheirCodeAndAmount() {
        // The unification only settles the VND suffix; a foreign currency keeps
        // its code and its digits in every renderer.
        assertEquals("131.153 USD", formatFareAmount(131_153L, "USD"))
        assertEquals("131.153 USD", formatGrossAmount(131_153L, "USD"))
        assertEquals("131.153 USD", formatOfferFare(131_153L, "USD"))
    }

    @Test
    fun missingCurrencyStillRendersTheAmount() {
        // Defensive path: a receipt without a currency never fabricates one.
        assertEquals("131.153", formatFareAmount(131_153L, ""))
        // The earnings surface has always treated an absent code as đồng; keep
        // that policy while sharing the canonical glyph.
        assertEquals("131.153 ₫", formatGrossAmount(131_153L, ""))
        assertEquals("131.153 ₫", formatOfferFare(131_153L, ""))
    }

    @Test
    fun negativeAndZeroAmountsKeepTheirSign() {
        assertEquals("-131.153 ₫", formatFareAmount(-131_153L, "VND"))
        assertEquals("-131.153 ₫", formatGrossAmount(-131_153L, "VND"))
        assertEquals("0 ₫", formatFareAmount(0L, "VND"))
        assertEquals("0 ₫", formatGrossAmount(0L, "VND"))
        // An offer fare is never negative: the guard stays in place.
        assertEquals("0 ₫", formatOfferFare(-131_153L, "VND"))
    }
}
