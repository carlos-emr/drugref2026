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

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * An {@link InteractionsChecker} over in-memory class lists, so tests reach no data file and no
 * database. It records every DIN it is asked to resolve: in the real checker an unknown DIN
 * costs a "like DIN" database query each time.
 */
public class FakeInteractionsChecker extends InteractionsChecker {

    private final Map<String, List<String>> classesByDin = new HashMap<>();
    private List<String> foodAndEthanolClasses = new ArrayList<>();
    private final List<String> dinLookups = new ArrayList<>();
    private final Map<String, RuntimeException> failures = new HashMap<>();
    private final Date publishDate;
    private final Date expiryDate;

    public FakeInteractionsChecker(Date publishDate, Date expiryDate) {
        this.publishDate = publishDate;
        this.expiryDate = expiryDate;
    }

    /** Gives {@code din} these therapeutic classes (each at least five characters). */
    public FakeInteractionsChecker din(String din, String... classes) {
        classesByDin.put(din, List.of(classes));
        return this;
    }

    /** Makes the lookup of {@code din} fail, as a database error in the like-DIN fallback does. */
    public FakeInteractionsChecker failingDin(String din, RuntimeException failure) {
        failures.put(din, failure);
        return this;
    }

    /** The classes both the food and the ethanol lookups answer with. */
    public FakeInteractionsChecker foodAndEthanol(String... classes) {
        foodAndEthanolClasses = List.of(classes);
        return this;
    }

    /** Stores a record under {@code "first5:second5"}, as the data file's M01 records are. */
    public InteractionRecord interaction(String classOne, String classTwo, String intid, String severity) {
        InteractionRecord interactionRecord = new InteractionRecord();
        interactionRecord.intid = intid;
        interactionRecord.severity = severity;
        interactionMap.put(classOne.substring(0, 5) + ":" + classTwo.substring(0, 5), interactionRecord);
        return interactionRecord;
    }

    /** Every DIN resolved so far, in order, repeats included. */
    public List<String> dinLookups() {
        return dinLookups;
    }

    @Override
    public List<String> findClassByDin(String din) {
        dinLookups.add(din);
        RuntimeException failure = failures.get(din);
        if (failure != null) {
            throw failure;
        }
        return classesByDin.get(din);
    }

    @Override
    public List<String> findClassByKDC(String kdc) {
        return foodAndEthanolClasses;
    }

    @Override
    public Date getPublishDate() {
        return publishDate;
    }

    @Override
    public Date getExpiryDate() {
        return expiryDate;
    }
}
