package io.github.carlos_emr.drugref2026.ca.dpd;

import io.github.carlos_emr.drugref2026.plugin.Holbrook;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import java.util.Vector;
import static org.assertj.core.api.Assertions.assertThat;

class HolbrookAvailabilityTest {
    @Test
    void shouldDistinguishFailedCatalogueFromCompletedEmptyAnswer() {
        Holbrook plugin = new Holbrook();
        Vector<String> codes = new Vector<>(List.of("A01AA01", "B01AA01"));
        try (DpdCatalogueAccess.Update incomplete = DpdCatalogueAccess.beginUpdate()) {
            // Ending a catalogue swap without markComplete makes readers refuse it.
        }
        try {
            assertThat(plugin.get("interactions_byATC", codes))
                    .isEqualTo(Map.of("Error", "Interaction check unavailable"));
        } finally {
            try (DpdCatalogueAccess.Update recovered = DpdCatalogueAccess.beginUpdate()) {
                recovered.markComplete();
            }
        }
        assertThat(plugin.get("interactions_byATC", new Vector<>(List.of("A01AA01"))))
                .isEqualTo(new Vector<>());
    }
}
