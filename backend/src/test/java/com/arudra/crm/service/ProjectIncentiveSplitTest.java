package com.arudra.crm.service;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The project incentive sharing rule: paid is locked, fixed is honoured, the rest is split evenly. */
class ProjectIncentiveSplitTest {

    private static BigDecimal n(String v) { return new BigDecimal(v); }

    private static void is(String expected, Map<Long, ProjectIncentiveSplitService.Share> shares, long user) {
        assertEquals(0, n(expected).compareTo(shares.get(user).amount()), "user " + user + ": " + shares.get(user));
    }

    @Test
    void evenWhenNothingIsSet() {
        var s = ProjectIncentiveSplitService.divide(n("3000"), n("0"), List.of(1L, 2L, 3L), Map.of(), Map.of());
        is("1000", s, 1); is("1000", s, 2); is("1000", s, 3);
    }

    @Test
    void othersShareWhatAFixedAmountLeaves() {
        var s = ProjectIncentiveSplitService.divide(n("3000"), n("0"), List.of(1L, 2L, 3L), Map.of(), Map.of(1L, n("1500")));
        is("1500", s, 1); is("750", s, 2); is("750", s, 3);
    }

    @Test
    void aPaymentIsSubtractedWhenSomeoneJoinsLater() {
        var s = ProjectIncentiveSplitService.divide(n("1000"), n("500"), List.of(1L, 2L, 3L), Map.of(1L, n("500")), Map.of());
        is("500", s, 1); is("250", s, 2); is("250", s, 3);
    }

    @Test
    void paymentToSomeoneNoLongerOnTheTeamStillCounts() {
        var s = ProjectIncentiveSplitService.divide(n("1000"), n("400"), List.of(2L, 3L), Map.of(), Map.of());
        is("300", s, 2); is("300", s, 3);
    }

    @Test
    void neverNegative() {
        var s = ProjectIncentiveSplitService.divide(n("1000"), n("0"), List.of(1L, 2L), Map.of(), Map.of(1L, n("1200")));
        is("0", s, 2);
    }
}
