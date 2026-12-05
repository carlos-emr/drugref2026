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
package io.github.carlos_emr.drugref2026.ca.dpd;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.jpa.HibernatePersistenceConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

/**
 * The like-DIN lookup behind the interaction check: a DIN the extract does not hold answers an
 * empty list, but a database failure must reach the caller, which reports "Interactions Not
 * Checked" rather than a check with no interactions.
 */
class LikeDinsTest {
    private EntityManagerFactory factory;
    private EntityManager em;

    @BeforeEach void open() {
        factory = new HibernatePersistenceConfiguration("like-dins-test")
                .managedClass(CdDrugProduct.class)
                .managedClass(CdDrugStatus.class)
                .jdbcUrl("jdbc:h2:mem:like_dins;DB_CLOSE_DELAY=-1")
                .jdbcCredentials("sa", "")
                .property("hibernate.hbm2ddl.auto", "create-drop")
                .createEntityManagerFactory();
        em = factory.createEntityManager();
    }

    @AfterEach void close() {
        if (em != null) em.close();
        if (factory != null) factory.close();
    }

    private void seed(String din, int drugCode, String aiGroupNo, String currentStatusFlag) {
        em.getTransaction().begin();
        CdDrugProduct product = new CdDrugProduct();
        product.setDrugIdentificationNumber(din);
        product.setDrugCode(drugCode);
        product.setAiGroupNo(aiGroupNo);
        em.persist(product);
        CdDrugStatus status = new CdDrugStatus();
        status.setDrugCode(drugCode);
        status.setCurrentStatusFlag(currentStatusFlag);
        em.persist(status);
        em.getTransaction().commit();
        em.clear();
    }

    @Test void shouldReturnActiveDinsOfTheSameIngredientGroup_forKnownDin() {
        seed("00000001", 1, "0101", "Y");
        seed("00000002", 2, "0101", "Y");
        seed("00000003", 3, "0101", "N");
        seed("00000004", 4, "0202", "Y");
        assertThat(TablesDao.findLikeDins(em, "00000001"))
                .containsExactlyInAnyOrder("00000001", "00000002");
    }

    @Test void shouldReturnEmptyList_forDinNotInExtract() {
        seed("00000001", 1, "0101", "Y");
        assertThat(TablesDao.findLikeDins(em, "99999999")).isEmpty();
    }

    @Test void shouldThrow_whenDatabaseFails() {
        em.close();
        assertThatThrownBy(() -> TablesDao.findLikeDins(em, "00000001"))
                .isInstanceOf(IllegalStateException.class);
        em = null;
    }

    @Test void shouldPropagateFailure_whenInstanceLookupCannotQuery() {
        em.close();
        EntityManager closed = em;
        em = null;
        TablesDao dao = new TablesDao() {
            @Override EntityManager likeDinsEntityManager() { return closed; }
        };
        assertThatThrownBy(() -> dao.findLikeDins("00000001"))
                .isInstanceOf(IllegalStateException.class);
    }
}
