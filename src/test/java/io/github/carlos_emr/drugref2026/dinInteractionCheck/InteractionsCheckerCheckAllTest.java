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
package io.github.carlos_emr.drugref2026.dinInteractionCheck;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Date;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * How {@link InteractionsChecker#checkAll} checks a whole medication list. Pairwise checking is
 * the service; repeating it for a repeated DIN, or answering one record once per pair that finds
 * it, is not. A caller sends at most the servlet's read limit of entries, so the work and the
 * answer have to depend on the distinct DINs, not on how many times each is listed.
 */
@DisplayName("InteractionsChecker.checkAll")
class InteractionsCheckerCheckAllTest {

    private final FakeInteractionsChecker checker = new FakeInteractionsChecker(new Date(0), new Date(0));

    @Test
    @DisplayName("should resolve a repeated DIN once and check the list as if it were listed once")
    void shouldResolveEachDinOnce_whenDinsRepeat() {
        checker.din("00000001", "AAAAA001").din("00000002", "BBBBB001");
        InteractionRecord warfarinNsaid = checker.interaction("AAAAA001", "BBBBB001", "0001", "3");

        List<InteractionRecord> found = checker.checkAll(
                List.of("00000001", "00000001", "00000002", "00000001", "00000002"));

        assertThat(checker.dinLookups()).containsExactly("00000001", "00000002");
        assertThat(found).containsExactly(warfarinNsaid);
    }

    @Test
    @DisplayName("should resolve an unknown DIN once however often it is listed, and find nothing for it")
    void shouldResolveUnknownDinOnce_whenListedRepeatedly() {
        checker.din("00000001", "AAAAA001").din("00000002", "BBBBB001");
        InteractionRecord interaction = checker.interaction("AAAAA001", "BBBBB001", "0001", "3");

        List<InteractionRecord> found = checker.checkAll(
                List.of("99999999", "00000001", "99999999", "00000002", "99999999"));

        assertThat(checker.dinLookups()).containsExactly("99999999", "00000001", "00000002");
        assertThat(found).containsExactly(interaction);
    }

    @Test
    @DisplayName("should return a record once when several pairs of distinct DINs find it")
    void shouldReturnRecordOnce_whenSeveralPairsFindIt() {
        // Two products of the same substance share its classes, so both pair with the third DIN
        // on the same record, in both orders.
        checker.din("00000001", "AAAAA001").din("00000011", "AAAAA001").din("00000002", "BBBBB001");
        InteractionRecord interaction = checker.interaction("AAAAA001", "BBBBB001", "0001", "3");

        List<InteractionRecord> found = checker.checkAll(List.of("00000001", "00000011", "00000002"));

        assertThat(found).containsExactly(interaction);
    }

    @Test
    @DisplayName("should keep distinct records in the order the pairwise and then the food checks find them")
    void shouldKeepFirstFoundOrder_forDistinctRecords() {
        checker.din("00000001", "AAAAA001").din("00000002", "BBBBB001").din("00000003", "CCCCC001")
                .foodAndEthanol("FOOD0001");
        InteractionRecord withFood = checker.interaction("AAAAA001", "FOOD0001", "0009", "2");
        InteractionRecord secondPair = checker.interaction("BBBBB001", "CCCCC001", "0002", "2");
        InteractionRecord firstPair = checker.interaction("AAAAA001", "BBBBB001", "0001", "3");

        List<InteractionRecord> found = checker.checkAll(List.of("00000001", "00000002", "00000003"));

        assertThat(found).containsExactly(firstPair, secondPair, withFood);
    }

    @Test
    @DisplayName("should return a food or ethanol record once when several DINs share it")
    void shouldReturnFoodRecordOnce_whenDinsShareIt() {
        // The fake answers the food and the ethanol lookup with the same class, so even one DIN
        // finds this record twice.
        checker.din("00000001", "AAAAA001").din("00000011", "AAAAA001").foodAndEthanol("FOOD0001");
        InteractionRecord withFood = checker.interaction("AAAAA001", "FOOD0001", "0009", "2");

        List<InteractionRecord> found = checker.checkAll(List.of("00000001", "00000011", "00000001"));

        assertThat(found).containsExactly(withFood);
    }
}
