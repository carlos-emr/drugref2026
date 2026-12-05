/*
 * Copyright (c) 2026 CARLOS EMR Project Contributors. All Rights Reserved.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */
package io.github.carlos_emr.drugref2026;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Vector;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.github.carlos_emr.drugref2026.dinInteractionCheck.FakeInteractionsChecker;

/**
 * The XML-RPC answer of {@code interaction_by_regional_identifier}. Any admitted lookup client
 * can call it, so its work is bounded by the distinct DINs a request names, and a request naming
 * too many gets an answer that says so rather than an empty list a prescriber would read as
 * "no interactions".
 */
@DisplayName("Drugref interaction_by_regional_identifier answer")
class DrugrefInteractionAnswerTest {

    private static final Date NOW = new Date(1_780_000_000_000L);
    private static final Date PUBLISHED = new Date(1_770_000_000_000L);
    private static final Date EXPIRES = new Date(1_790_000_000_000L);

    private final FakeInteractionsChecker checker = new FakeInteractionsChecker(PUBLISHED, EXPIRES);

    @Test
    @DisplayName("should answer that nothing was checked, without resolving any DIN, when too many distinct DINs are named")
    void shouldRefuseToCheck_whenDistinctDinsExceedLimit() {
        checker.din("00000001", "AAAAA001").din("00000002", "BBBBB001");
        checker.interaction("AAAAA001", "BBBBB001", "0001", "3");

        Vector<?> answer = Drugref.interactionsByRegionalIdentifier(
                checker, distinctDins(Drugref.MAX_INTERACTION_DINS + 1), NOW);

        assertThat(checker.dinLookups()).isEmpty();
        assertThat(answer).hasSize(1);
        Map<?, ?> entry = (Map<?, ?>) answer.get(0);
        assertThat(entry.get("name")).isEqualTo("Interactions Not Checked");
        assertThat((String) entry.get("body"))
                .contains(String.valueOf(Drugref.MAX_INTERACTION_DINS + 1))
                .contains(String.valueOf(Drugref.MAX_INTERACTION_DINS));
        assertThat(entry.get("significance")).isEqualTo("3");
        assertThat(entry.get("id")).isEqualTo("0");
        assertThat(entry.get("updated_at")).isEqualTo(NOW);
    }

    @Test
    @DisplayName("should check a list that reaches the limit only through repeats")
    void shouldCheckList_whenOnlyRepeatsExceedLimit() {
        checker.din("00000001", "AAAAA001").din("00000002", "BBBBB001");
        checker.interaction("AAAAA001", "BBBBB001", "0001", "3");
        List<String> dins = new ArrayList<>();
        for (int i = 0; i < Drugref.MAX_INTERACTION_DINS; i++) {
            dins.add("00000001");
            dins.add("00000002");
        }

        Vector<?> answer = Drugref.interactionsByRegionalIdentifier(checker, dins, NOW);

        assertThat(checker.dinLookups()).containsExactly("00000001", "00000002");
        assertThat(answer).hasSize(1);
        Map<?, ?> entry = (Map<?, ?>) answer.get(0);
        assertThat(entry.get("id")).isEqualTo("0001");
        assertThat(entry.get("significance")).isEqualTo("3");
        assertThat(entry.get("updated_at")).isEqualTo(PUBLISHED);
    }

    @Test
    @DisplayName("should check exactly the limit of distinct DINs")
    void shouldCheckList_whenDistinctDinsEqualLimit() {
        checker.din("00000001", "AAAAA001").din("00000002", "BBBBB001");
        checker.interaction("AAAAA001", "BBBBB001", "0001", "3");
        List<String> dins = distinctDins(Drugref.MAX_INTERACTION_DINS - 2);
        dins.add("00000001");
        dins.add("00000002");

        Vector<?> answer = Drugref.interactionsByRegionalIdentifier(checker, dins, NOW);

        assertThat(checker.dinLookups()).hasSize(Drugref.MAX_INTERACTION_DINS);
        assertThat(answer.stream().map(entry -> (Object) ((Map<?, ?>) entry).get("id")).toList()).containsExactly("0001");
    }

    @Test
    @DisplayName("should answer that nothing was checked when a DIN's lookup fails, never a partial or empty answer")
    void shouldReportNotChecked_whenLookupFails() {
        checker.din("00000001", "AAAAA001").din("00000002", "BBBBB001")
                .failingDin("00000003", new IllegalStateException("database unavailable"));
        checker.interaction("AAAAA001", "BBBBB001", "0001", "3");

        Vector<?> answer = Drugref.interactionsByRegionalIdentifier(
                checker, List.of("00000001", "00000002", "00000003"), NOW);

        assertThat(answer).hasSize(1);
        Map<?, ?> entry = (Map<?, ?>) answer.get(0);
        assertThat(entry.get("name")).isEqualTo("Interactions Not Checked");
        assertThat((String) entry.get("body")).contains("could not look up");
        assertThat(entry.get("significance")).isEqualTo("3");
        assertThat(entry.get("id")).isEqualTo("0");
        assertThat(entry.get("updated_at")).isEqualTo(NOW);
    }

    /**
     * In the licence's grace period (50 to 60 days past expiry) a checked answer starts with an
     * "expired" warning. CARLOS keys each entry on id and updated_at, and that warning and the
     * "not checked" entry would share both, so CARLOS would keep the warning and drop the entry
     * saying the check did not run. An unchecked answer is therefore that one entry alone.
     */
    @Test
    @DisplayName("should answer only that nothing was checked, in the licence grace period, when too many distinct DINs are named")
    void shouldAnswerOnlyNotChecked_whenLimitExceededInGracePeriod() {
        FakeInteractionsChecker expiring = new FakeInteractionsChecker(PUBLISHED, daysBeforeNow(55));
        expiring.interaction("AAAAA001", "BBBBB001", "0001", "3");

        Vector<?> answer = Drugref.interactionsByRegionalIdentifier(
                expiring, distinctDins(Drugref.MAX_INTERACTION_DINS + 1), NOW);

        assertThat(answer).hasSize(1);
        assertThat(((Map<?, ?>) answer.get(0)).get("name")).isEqualTo("Interactions Not Checked");
    }

    @Test
    @DisplayName("should answer only that nothing was checked, in the licence grace period, when a DIN's lookup fails")
    void shouldAnswerOnlyNotChecked_whenLookupFailsInGracePeriod() {
        FakeInteractionsChecker expiring = new FakeInteractionsChecker(PUBLISHED, daysBeforeNow(55));
        expiring.din("00000001", "AAAAA001")
                .failingDin("00000002", new IllegalStateException("database unavailable"));
        expiring.interaction("AAAAA001", "BBBBB001", "0001", "3");

        Vector<?> answer = Drugref.interactionsByRegionalIdentifier(
                expiring, List.of("00000001", "00000002"), NOW);

        assertThat(answer).hasSize(1);
        assertThat(((Map<?, ?>) answer.get(0)).get("name")).isEqualTo("Interactions Not Checked");
    }

    @Test
    @DisplayName("should still put the expiry warning before a checked answer in the licence grace period")
    void shouldKeepExpiryWarning_whenCheckedInGracePeriod() {
        FakeInteractionsChecker expiring = new FakeInteractionsChecker(PUBLISHED, daysBeforeNow(55));
        expiring.din("00000001", "AAAAA001").din("00000002", "BBBBB001");
        expiring.interaction("AAAAA001", "BBBBB001", "0001", "3");

        Vector<?> answer = Drugref.interactionsByRegionalIdentifier(
                expiring, List.of("00000001", "00000002"), NOW);

        assertThat(answer.stream().map(entry -> (Object) ((Map<?, ?>) entry).get("name")).toList())
                .first().isEqualTo("Interactions Service Expired on");
        assertThat(answer.stream().map(entry -> (Object) ((Map<?, ?>) entry).get("id")).toList())
                .containsExactly("0", "0001");
    }

    private static Date daysBeforeNow(long days) {
        return new Date(NOW.getTime() - days * 24L * 60 * 60 * 1000);
    }

    /** {@code count} DINs the fake does not know, so each costs one lookup and finds nothing. */
    private static List<String> distinctDins(int count) {
        List<String> dins = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            dins.add(String.format("9%07d", i));
        }
        return dins;
    }
}
