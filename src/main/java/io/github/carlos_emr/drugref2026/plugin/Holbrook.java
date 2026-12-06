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
package io.github.carlos_emr.drugref2026.plugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Hashtable;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.List;
import java.util.Vector;
import jakarta.persistence.EntityManager;
import io.github.carlos_emr.drugref2026.ca.dpd.Interactions;
import io.github.carlos_emr.drugref2026.ca.dpd.DpdCatalogueAccess;
import io.github.carlos_emr.drugref2026.util.JpaUtils;

/**
 * The Holbrook drug interaction plugin, providing evidence-based drug-drug interaction
 * data from the Holbrook interaction dataset.
 *
 * <p>This plugin extends {@link DrugrefApi} and registers a {@link checkInteractionsATC}
 * function that queries the database for interactions between drugs identified by their
 * ATC (Anatomical Therapeutic Chemical) codes. The underlying data comes from the
 * {@code interactions-holbrook.txt} resource file, which is loaded into the database
 * as {@link Interactions} entities.</p>
 *
 * <h3>Interaction data fields</h3>
 * <p>Each interaction record contains:</p>
 * <ul>
 *   <li>{@code affectingatc} / {@code affectedatc} -- ATC codes of the two drugs</li>
 *   <li>{@code affectingdrug} / {@code affecteddrug} -- drug names</li>
 *   <li>{@code significance} -- clinical significance rating (1=minor, 2=moderate, 3=major)</li>
 *   <li>{@code effect} -- effect code (A=augments, I=inhibits, n/N=no effect; lowercase=no clinical effect)</li>
 *   <li>{@code evidence} -- evidence quality (P=poor, F=fair, G=good)</li>
 *   <li>{@code comment} -- additional clinical notes</li>
 * </ul>
 *
 * <h3>ATC matching logic</h3>
 * <p>The {@link checkInteractionsATC} lookup fetches both directions in a single
 * catalogue read and returns matches in medication-list order.</p>
 *
 * @author jackson
 */
    //public Holbrook holBrook=new Holbrook();
  //  public DrugrefPlugin drugrefPlugin=new DrugrefPlugin();

    //public void drugrefApiHolbrook(String host="localhost", Integer port=8123,String database="drugref2", String user="drugref", String pwd="drugref", String backend="postgres")
    public class Holbrook extends DrugrefApi {

        /** Database host for Holbrook data. */
        private    String host = "localhost";
        /** Database port. */
        private    Integer port = 8123;
        /** Database name containing Holbrook interaction data. */
        private    String database = "drugref2";
        /** Database user. */
        private    String user = "drugref";
        /** Database password. */
        private    String pwd = "drugref";
        /** Database backend type. */
        private    String backend = "postgres";
   //     private    ApiBase ApiBaseObj=new ApiBase();
    //    private    ApiBase.DrugrefApi DrugrefApiObj = this.ApiBaseObj.new  DrugrefApi(host, port, database, user, pwd, backend) ;

       /**
        * Creates the Holbrook plugin, initializing the database connection and registering
        * the {@code interactions_byATC} capability backed by the {@link checkInteractionsATC}
        * function with a "_search_interactions" requires key.
        */
       public Holbrook() {
           super("localhost",8123,"drugref2","drugref","drugref","postgres");
           checkInteractionsATC cia = new checkInteractionsATC();
           Vector vec = new Vector();
           vec.addElement("interactions_byATC");
           this.addfunc(cia, "_search_interactions", vec);
      }

        /**
         * Returns a legend (lookup table) mapping coded values to their human-readable descriptions
         * for a given interaction data field.
         *
         * <p>Supported keywords:</p>
         * <ul>
         *   <li>{@code "effect"} -- Maps effect codes: A/a=augments, I/i=inhibits, n/N=no effect, space=unknown</li>
         *   <li>{@code "significance"} -- Maps significance levels: 1=minor, 2=moderate, 3=major, space=unknown</li>
         *   <li>{@code "evidence"} -- Maps evidence quality: P=poor, F=fair, G=good, space=unknown</li>
         * </ul>
         *
         * @param keyword the field name to get the legend for ("effect", "significance", or "evidence")
         * @return a Hashtable mapping coded values (String) to their descriptions (String)
         */
        public Hashtable legend(String keyword) {
            p("===start of legend===");
            Hashtable ha = new Hashtable();
            if (keyword.equals("effect")) {
                ha.put("a", "augments (no clinical effect)");
                ha.put("A", "augments");
                ha.put("i", "inhibits (no clinical effect)");
                ha.put("I", "inhibits");
                ha.put("n", "has no effect on");
                ha.put("N", "has no effect on");
                ha.put(" ", "unkown effect on");
            } else if (keyword.equals("significance")) {
                ha.put("1", "minor");
                ha.put("2", "moderate");
                ha.put("3", "major");
                ha.put(" ", "unknown");
            } else if (keyword.equals("evidence")) {
                ha.put("P", "poor");
                ha.put("F", "fair");
                ha.put("G", "goog");
                ha.put(" ", "unknown");
            }
            p("legend return",ha.toString());
            p("==end of legend==");
            return ha;
        }

        // Keep both the IN list and the maximum number of ordered pairs bounded.
        static final int MAX_INTERACTION_CODES = 128;

        static final class TooManyCodesException extends IllegalArgumentException {
            TooManyCodesException() {
                super("Interaction lookup accepts at most " + MAX_INTERACTION_CODES + " ATC entries per request");
            }
        }

        protected EntityManager interactionEntityManager() {
            return JpaUtils.createEntityManager();
        }

        private record AtcPair(String affecting, String affected) {}

        private static String canonicalCode(String code) {
            return code.stripTrailing().toUpperCase(Locale.ROOT);
        }

        /** The registered Holbrook lookup. Two entries with the same ATC can still form a pair. */
        public class checkInteractionsATC {
            public Vector<Hashtable<String, String>> checkInteractionsATC(Vector<String> druglist) {
                if (druglist.size() > MAX_INTERACTION_CODES) {
                    throw new TooManyCodesException();
                }
                List<String> codes = druglist.stream().filter(Objects::nonNull)
                        .map(Holbrook::canonicalCode).toList();
                if (codes.size() < 2) {
                    return new Vector<>();
                }
                var byPair = DpdCatalogueAccess.read(() -> lookup(codes));
                var interactions = new Vector<Hashtable<String, String>>();
                for (int i = 0; i < codes.size(); i++) {
                    for (int j = 0; j < codes.size(); j++) {
                        if (i != j) {
                            var pair = new AtcPair(codes.get(i), codes.get(j));
                            interactions.addAll(byPair.getOrDefault(pair, List.of()));
                        }
                    }
                }
                return interactions;
            }

            private Map<AtcPair, List<Hashtable<String, String>>> lookup(List<String> codes) {
                var byPair = new HashMap<AtcPair, List<Hashtable<String, String>>>();
                try (EntityManager em = interactionEntityManager()) {
                    var rows = em.createQuery("select i from Interactions i where i.affectingatc in :codes "
                                    + "and i.affectedatc in :codes order by i.id", Interactions.class)
                            .setParameter("codes", new LinkedHashSet<>(codes)).getResultList();
                    for (Interactions row : rows) {
                        var interaction = new Hashtable<String, String>();
                        interaction.put("affectingatc", row.getAffectingatc());
                        interaction.put("affectedatc", row.getAffectedatc());
                        interaction.put("affectingdrug", row.getAffectingdrug());
                        interaction.put("affecteddrug", row.getAffecteddrug());
                        interaction.put("significance", row.getSignificance());
                        interaction.put("effect", row.getEffect());
                        interaction.put("evidence", row.getEvidence());
                        interaction.put("comment", row.getComment());
                        var pair = new AtcPair(canonicalCode(row.getAffectingatc()), canonicalCode(row.getAffectedatc()));
                        byPair.computeIfAbsent(pair, ignored -> new ArrayList<>()).add(interaction);
                    }
                }
                return byPair;
            }
        }
    }
