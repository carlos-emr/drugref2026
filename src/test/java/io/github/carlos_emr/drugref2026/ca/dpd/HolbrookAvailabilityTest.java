package io.github.carlos_emr.drugref2026.ca.dpd;

import io.github.carlos_emr.drugref2026.plugin.Holbrook;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.jpa.HibernatePersistenceConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Vector;

import static org.assertj.core.api.Assertions.assertThat;

class HolbrookAvailabilityTest {
    private static final String CAPABILITY = "interactions_byATC";
    private static final String SERVICE = "Holbrook Drug Interactions";
    private static final Map<String, String> UNAVAILABLE = Map.of("Error", "Interaction check unavailable");
    private static final Vector<String> CODES = new Vector<>(List.of("A01AA01", "B01AA01"));
    private EntityManagerFactory factory;
    private Holbrook plugin;
    private int opened;

    @BeforeEach void open() {
        factory = new HibernatePersistenceConfiguration("holbrook-test")
                .managedClass(Interactions.class).jdbcUrl("jdbc:h2:mem:holbrook")
                .jdbcCredentials("sa", "").property("hibernate.hbm2ddl.auto", "create-drop")
                .createEntityManagerFactory();
        plugin = new Holbrook() {
            @Override protected EntityManager interactionEntityManager() {
                opened++;
                return factory.createEntityManager();
            }
        };
    }

    @AfterEach void close() {
        if (factory.isOpen()) factory.close();
    }

    @Test void shouldReadOnlyAfterCatalogueRecovery() {
        try (var update = DpdCatalogueAccess.beginUpdate()) {
            // An incomplete update closes the catalogue to readers.
        }
        try {
            assertThat(plugin.get(CAPABILITY, CODES)).isEqualTo(UNAVAILABLE);
            assertThat(plugin.get(CAPABILITY, new Vector<>(List.of("A01AA01")))).isEqualTo(List.of());
            assertThat(opened).isZero();
        } finally {
            try (var recovered = DpdCatalogueAccess.beginUpdate()) {
                recovered.markComplete();
            }
        }
        assertThat(plugin.get(CAPABILITY, CODES)).isEqualTo(List.of());
        assertThat(opened).isOne();
        factory.close();
        assertThat(plugin.get(CAPABILITY, CODES)).isEqualTo(UNAVAILABLE);
        assertThat(opened).isEqualTo(2);
    }

    @Test void shouldPreserveEmptyHolbrookListThroughServiceFetch() {
        var dao = new TablesDao();
        assertThat(dao.fetch(CAPABILITY, new Vector<>(), new Vector<>(), true))
                .isEqualTo(Map.of(SERVICE, List.of()));
        assertThat(dao.fetch(CAPABILITY, new Vector<>(), new Vector<>(List.of(SERVICE)), true))
                .isEqualTo(Map.of(SERVICE, List.of()));
    }

    @Test void shouldQueryOnceForBothDirectionsAndSeparateOccurrences() {
        try (var em = factory.createEntityManager()) {
            em.getTransaction().begin();
            for (int i = 0; i < 3; i++) {
                var row = new Interactions(i + 1);
                row.setAffectingatc(CODES.get(i == 1 ? 1 : 0));
                row.setAffectedatc(CODES.get(i == 0 ? 1 : 0));
                row.setAffectingdrug("first"); row.setAffecteddrug("second");
                row.setSignificance("2"); row.setEffect("A"); row.setEvidence("F");
                row.setComment("row " + i);
                em.persist(row);
            }
            em.getTransaction().commit();
        }
        var result = (List<?>) plugin.get(CAPABILITY, new Vector<>(List.of("a01aa01", "B01AA01", "A01AA01")));
        assertThat(result.stream().map(row -> ((Map<?, ?>) row).get("comment").toString()).toList())
                .containsExactly("row 0", "row 2", "row 1", "row 1", "row 2", "row 0");
        assertThat(opened).isOne();
    }

    @Test void shouldRefuseOversizedLookupBeforeOpeningCatalogue() {
        var over = new Vector<>(Collections.nCopies(129, "A01AA01"));
        var limit = Map.of("Error", "Interaction lookup accepts at most 128 ATC entries per request",
                "Code", "ATC_LIST_TOO_LARGE", "MaxCodes", 128);
        assertThat(plugin.get(CAPABILITY, over)).isEqualTo(limit);
        assertThat(new TablesDao().fetch(CAPABILITY, over, new Vector<>(), true)).isEqualTo(Map.of(SERVICE, limit));
        assertThat(opened).isZero();
        assertThat(plugin.get(CAPABILITY, new Vector<>(Collections.nCopies(128, "A01AA01")))).isEqualTo(List.of());
        assertThat(opened).isOne();
    }
}
