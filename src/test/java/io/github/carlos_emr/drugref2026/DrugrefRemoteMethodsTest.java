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

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Pins which {@link Drugref} methods the XML-RPC endpoint exposes. Before this list every public
 * method was callable, including {@code updateDB} (a full database rebuild) and the methods
 * every Java object has.
 */
@DisplayName("DrugrefRemoteMethods")
class DrugrefRemoteMethodsTest {

    /**
     * The DrugRef methods CARLOS calls (io.github.carlos_emr.carlos.prescript.util.RxDrugRef,
     * its only XML-RPC client) that this service implements. RxDrugRef also names methods this
     * service never had (atc, suggestAlias, getStrengths, ...); those still fault as unknown.
     */
    private static final Set<String> CARLOS_READ_CALLS = Set.of(
            "fetch",
            "get_allergy_classes",
            "get_allergy_warnings",
            "get_atcs_by_din",
            "get_drug",
            "get_drug_2",
            "get_drug_by_DIN",
            "get_form",
            "get_generic_name",
            "get_inactive_date",
            "getLastUpdateTime",
            "identify",
            "interaction_by_regional_identifier",
            "list_brands_from_element",
            "list_drug_class",
            "list_search_element",
            "list_search_element2",
            "list_search_element3",
            "list_search_element3_right",
            "list_search_element_route",
            "list_search_element_select_categories",
            "list_search_element_select_categories_right",
            "version");

    private static Set<String> publicInstanceMethodNames() {
        return Arrays.stream(Drugref.class.getMethods())
                .filter(m -> !Modifier.isStatic(m.getModifiers()))
                .map(Method::getName)
                .collect(Collectors.toSet());
    }

    @Test
    @DisplayName("should expose exactly the read-only lookups CARLOS calls")
    void shouldExposeExactlyCarlosReadCalls_forReadOnlyList() {
        assertThat(DrugrefRemoteMethods.READ_ONLY).containsExactlyInAnyOrderElementsOf(CARLOS_READ_CALLS);
    }

    @Test
    @DisplayName("should keep the database rebuild and its status report out of the read-only list")
    void shouldListUpdateDbAsAdministrative_notReadOnly() {
        assertThat(DrugrefRemoteMethods.ADMINISTRATIVE).containsExactlyInAnyOrder("updateDB", "getUpdateStatus");
        assertThat(DrugrefRemoteMethods.READ_ONLY).doesNotContainAnyElementsOf(DrugrefRemoteMethods.ADMINISTRATIVE);
    }

    @Test
    @DisplayName("should name only methods the handler really has")
    void shouldNameOnlyExistingHandlerMethods_forEveryExposedName() {
        Set<String> exposed = new HashSet<>(DrugrefRemoteMethods.READ_ONLY);
        exposed.addAll(DrugrefRemoteMethods.ADMINISTRATIVE);

        assertThat(publicInstanceMethodNames()).containsAll(exposed);
    }

    @Test
    @DisplayName("should not expose Object's methods or the internal lookup helpers")
    void shouldNotExposeObjectOrHelperMethods_forUnlistedPublicMethods() {
        Set<String> unlisted = new HashSet<>(publicInstanceMethodNames());
        unlisted.removeAll(DrugrefRemoteMethods.READ_ONLY);
        unlisted.removeAll(DrugrefRemoteMethods.ADMINISTRATIVE);

        assertThat(unlisted).contains("getClass", "wait", "notify", "notifyAll", "hashCode", "equals",
                "toString", "get_drug_pkey_from_DIN", "get_drug_pkey_from_drug_id", "get_drug_id_from_DIN",
                "get_atc_name", "list_available_services", "list_capabilities");
    }

    @Test
    @DisplayName("should not let callers change the lists at runtime")
    void shouldBeUnmodifiable_forBothLists() {
        assertThat(DrugrefRemoteMethods.READ_ONLY).isUnmodifiable();
        assertThat(DrugrefRemoteMethods.ADMINISTRATIVE).isUnmodifiable();
    }
}
