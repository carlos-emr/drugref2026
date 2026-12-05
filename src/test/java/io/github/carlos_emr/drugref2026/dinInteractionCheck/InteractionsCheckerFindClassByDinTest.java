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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link InteractionsChecker#findClassByDin}: a DIN the data does not hold has no classes and
 * cannot be checked, but a lookup that fails (the "like DIN" fallback is a database query) has to
 * reach the caller. Answering it as "not found" would turn a failed check into "no interactions".
 */
@DisplayName("InteractionsChecker.findClassByDin")
class InteractionsCheckerFindClassByDinTest {

    @Test
    @DisplayName("should let a failed like-DIN lookup reach the caller")
    void shouldPropagateFailure_whenLookupFails() {
        InteractionsChecker checker = checkerResolvingTo(null, new IllegalStateException("database unavailable"));

        assertThatThrownBy(() -> checker.findClassByDin("00000001"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("database unavailable");
    }

    @Test
    @DisplayName("should answer no classes for a DIN the data does not hold")
    void shouldReturnNull_whenDinIsNotInData() {
        assertThat(checkerResolvingTo(null, null).findClassByDin("00000001")).isNull();
    }

    @Test
    @DisplayName("should answer no classes for a substance without a formulation record")
    void shouldReturnNull_whenSubstanceHasNoFormulation() {
        assertThat(checkerResolvingTo("ZZZZZ", null).findClassByDin("00000001")).isNull();
    }

    @Test
    @DisplayName("should answer the substance's classes for a DIN the data holds")
    void shouldReturnClasses_whenDinResolves() {
        InteractionsChecker checker = checkerResolvingTo("AAAAA", null);
        DrugFormulation formulation = new DrugFormulation();
        formulation.classList.add("AAAAA001");
        checker.drugFormulationMap.put("AAAAA", formulation);

        assertThat(checker.findClassByDin("00000001")).containsExactly("AAAAA001");
    }

    /** A checker whose DIN-to-substance step answers {@code kdc}, or throws {@code failure}. */
    private static InteractionsChecker checkerResolvingTo(String kdc, RuntimeException failure) {
        return new InteractionsChecker() {
            @Override
            public String findClassByDinOrLikeDin(String din) {
                if (failure != null) {
                    throw failure;
                }
                return kdc;
            }
        };
    }
}
