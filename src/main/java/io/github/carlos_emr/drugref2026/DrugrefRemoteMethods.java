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

import java.util.Set;

/**
 * The {@link Drugref} methods the XML-RPC endpoint ({@link DrugrefService}) lets callers invoke.
 * Any other method, public or not, answers as if it did not exist.
 *
 * <p>Before this list the endpoint dispatched by reflection to every public method of the
 * handler: the database rebuild, internal lookup helpers and the methods of
 * {@link Object} included. A new public method on {@link Drugref} is therefore NOT remotely
 * callable until it is added here, on purpose.</p>
 *
 * @since 2026-12-04
 */
public final class DrugrefRemoteMethods {

    /**
     * Read-only lookups, callable by any caller the address gate admits. Exactly the methods
     * CARLOS calls (its XML-RPC client is {@code io.github.carlos_emr.carlos.prescript.util.RxDrugRef})
     * that this service implements. Not listed although public and read-only, because no CARLOS
     * code calls them: {@code get_drug_pkey_from_DIN}, {@code get_drug_pkey_from_drug_id},
     * {@code get_drug_id_from_DIN}, {@code get_atc_name}, {@code list_available_services} and
     * {@code list_capabilities}.
     */
    public static final Set<String> READ_ONLY = Set.of(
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

    /**
     * Administrative methods, callable only from loopback or from an address in
     * {@code drugref.adminAllowedRemoteAddresses} that {@code drugref.allowedRemoteAddresses}
     * also admits, even when the address gate or the shared secret admits more.
     *
     * <p>{@code updateDB} drops and rebuilds the whole drug database from Health Canada's
     * extract; drug lookups are degraded for the 15 to 60 minutes it runs. It stays remotely
     * callable because it is the only update trigger there is: CARLOS's Administration &gt;
     * Update DrugRef Database page calls it ({@code RxUpdateDrugref2Action}, which requires
     * write on {@code _admin} or {@code _admin.misc}). {@code getUpdateStatus} is that page's
     * progress poll; it reads nothing clinical but its failure message can carry a JDBC URL,
     * a database host and user, or a file path, which is why CARLOS also restricts it to
     * administrators.</p>
     */
    public static final Set<String> ADMINISTRATIVE = Set.of("updateDB", "getUpdateStatus");

    private DrugrefRemoteMethods() {
    }
}
