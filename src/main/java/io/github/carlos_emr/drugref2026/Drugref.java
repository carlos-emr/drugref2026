/*
 * Copyright (c) 2026 CARLOS EMR Project Contributors. All Rights Reserved.
 *
 * Originally: Copyright (c) 2001-2002. Department of Family Medicine, McMaster University. All Rights Reserved.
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
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.Hashtable;

import io.github.carlos_emr.drugref2026.ca.dpd.CdTherapeuticClass;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import io.github.carlos_emr.drugref2026.ca.dpd.TablesDao;

import java.util.Vector;

import jakarta.persistence.Query;
import jakarta.persistence.EntityManager;

import io.github.carlos_emr.drugref2026.ca.dpd.CdDrugSearch;
import io.github.carlos_emr.drugref2026.ca.dpd.History;
import io.github.carlos_emr.drugref2026.util.JpaUtils;
import io.github.carlos_emr.drugref2026.util.RxUpdateDBWorker;
import io.github.carlos_emr.drugref2026.util.SpringUtils;
import io.github.carlos_emr.drugref2026.util.UpdateStatus;
import io.github.carlos_emr.drugref2026.util.XmlRpcFaultException;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Logger;
import io.github.carlos_emr.drugref2026.util.MiscUtils;
import io.github.carlos_emr.drugref2026.dinInteractionCheck.InteractionRecord;
import io.github.carlos_emr.drugref2026.dinInteractionCheck.InteractionsChecker;
import io.github.carlos_emr.drugref2026.dinInteractionCheck.InteractionsCheckerFactory;

/**
 * Main XML-RPC handler class for the drugref2026 application.
 *
 * <p>Public methods in this class are remotely callable via XML-RPC through
 * {@link DrugrefService} only when listed in {@link DrugrefRemoteMethods}; a new
 * public method stays local until it is added there. This class serves as the
 * primary API for:
 * <ul>
 *   <li>Drug search and lookup against the Canadian Drug Product Database (DPD)</li>
 *   <li>Drug interaction checking via Medi-Span integration</li>
 *   <li>Allergy warning retrieval based on ATC codes</li>
 *   <li>ATC (Anatomical Therapeutic Chemical) code lookups</li>
 *   <li>DIN (Drug Identification Number) to drug resolution</li>
 *   <li>Database update orchestration (DPD import from Health Canada)</li>
 * </ul>
 *
 * <p>Data access is delegated to {@link TablesDao} which queries the underlying
 * DPD tables via JPA. Drug interaction checking is delegated to the
 * {@link InteractionsChecker} obtained from {@link InteractionsCheckerFactory}.
 *
 * @author jaygallagher
 * @author jacksonbi
 */

public class Drugref {

        /** Data access object for querying DPD (Drug Product Database) tables. */
        private final TablesDao queryDao;

        public Drugref() {
            this((TablesDao) SpringUtils.getBean("tablesDao"));
        }

        Drugref(TablesDao queryDao) {
            this.queryDao = queryDao;
        }

        /** Stores metadata about the most recent database update (row counts, timing, etc.). */
        public static HashMap<String,Object> DB_INFO=new HashMap<String,Object>();

        /** Flag indicating whether a database update is currently in progress. Used to prevent concurrent updates. */
        /**
         * Set while an update is in progress. {@code volatile} because it is written by
         * the worker thread and read without the monitor by {@link #getLastUpdateTime()}:
         * a stale {@code true} there answers "updating" forever, and a stale {@code false}
         * lets a second update start over the first.
         */
        public static volatile boolean UPDATE_DB=false;

        /**
         * Most distinct DINs one {@code interaction_by_regional_identifier} call checks. The
         * pairwise check grows with the square of this number; a patient's medication list is far
         * shorter, and a call naming more gets an "Interactions Not Checked" entry instead.
         */
        public static final int MAX_INTERACTION_DINS = 500;

        private static Logger logger = MiscUtils.getLogger();
        
        /**
         * Retrieves full drug information by its DIN (Drug Identification Number).
         *
         * <p>Uses the DPD drug code of the exact product to load its details.
         * Returns an empty Vector if no product carries the given DIN.
         *
         * <p>An unknown DIN is an ordinary answer (historical and imported DINs are not in the
         * current extract), so it is an empty array on the wire, which CARLOS reads as "not found"
         * and follows with a name search. Returning {@code null} put an XML-RPC empty string on
         * the wire instead, which a client expecting an array cannot read (carlos-emr/carlos#5006).
         *
         * @param DIN the Drug Identification Number (8-digit Health Canada identifier)
         * @param bvalue if {@code true}, include HTML-formatted content in the result
         * @return a Vector of Hashtables containing the drug record, empty if not found
         * @throws XmlRpcFaultException if the catalogue cannot supply a verified result
         */
        public synchronized Vector<Hashtable<String, Object>> get_drug_by_DIN(String DIN, boolean bvalue)
                throws XmlRpcFaultException {
            try {
                return queryDao.getDrugByDIN(DIN);
            } catch (RuntimeException failure) {
                logger.error("DrugRef DIN lookup failed; failureType={}", failure.getClass().getSimpleName());
                // Older clients interpret fault 0 as no result.
                throw new XmlRpcFaultException(1, "DrugRef DIN lookup failed");
            }
        }
        
        /**
         * Resolves a DIN (Drug Identification Number) to the internal database primary key.
         *
         * @param DIN the Drug Identification Number to look up
         * @return the internal primary key for the drug, or 0 if not found
         */
        public synchronized int get_drug_pkey_from_DIN( String DIN ) {
        	return queryDao.getDrugpKeyFromDIN(DIN);
        }
        
        /**
         * Resolves a numeric drug ID (as a String) to the internal database primary key.
         *
         * <p>The drugId must be a valid numeric string. Non-numeric or zero values
         * return 0 without querying the database.
         *
         * @param drugId the numeric drug identifier as a String
         * @return the internal primary key for the drug, or 0 if not found or invalid input
         */
        public synchronized int get_drug_pkey_from_drug_id( String drugId ) {
        	int pKey = 0;
        	if(StringUtils.isNumeric(drugId)) {
        		pKey = Integer.parseInt(drugId);
        	}
        	if(pKey > 0) {
        		return queryDao.getDrugpKeyFromDrugId(pKey);
        	}
        	return pKey;
        }
        
        /**
         * Resolves a DIN (Drug Identification Number) to the drug ID used in the DPD.
         *
         * @param DIN the Drug Identification Number to look up
         * @return the drug ID associated with the DIN, or 0 if the DIN is empty or not found
         */
        public synchronized int get_drug_id_from_DIN( String DIN ) {        	
        	Integer drugId = null; 
        	if( ! DIN.isEmpty() ) {
        		drugId = queryDao.getDrugIdFromDIN(DIN);
        	}        	
        	if( drugId == null ) {
        		drugId = 0;
        	}
        	return drugId;
        }
        
        /**
         * Returns the timestamp of the most recent successful database update.
         *
         * <p>If an update is currently in progress, returns the string "updating"
         * instead of a timestamp. Queries the History table for the latest entry.
         *
         * @return the date/time string of the last update, "updating" if an update is in progress,
         *         or {@code null} if no update history exists
         */
        public String getLastUpdateTime(){
            if(UPDATE_DB){
                return "updating";
            }else{
                return queryLastUpdateTime();
            }
        }

        /** The newest {@code history} row's timestamp, or {@code null} when there is none. */
        private String queryLastUpdateTime() {
            EntityManager em = JpaUtils.createEntityManager();
            try {
                String queryStr="select h from History h where h.id=(select max(h2.id) from History h2)";
                Query query = em.createQuery(queryStr);
                List<History> results = query.getResultList();
                if(results!=null && results.size()>0){
                    return results.get(0).getDateTime().toString();
                }
                return null;
            } finally {
                JpaUtils.close(em);
            }
        }

        /**
         * Reports the outcome of the most recent database update attempt in this JVM.
         *
         * <p>{@link #getLastUpdateTime()} can only say "updating" or give a date; it
         * cannot say that the last attempt failed, or why. This struct can. Keys:
         * <ul>
         *   <li>{@code state}: {@code IDLE}, {@code RUNNING}, {@code SUCCEEDED} or {@code FAILED}</li>
         *   <li>{@code step}: the pipeline step in progress, or the one that failed</li>
         *   <li>{@code message}: a summary on success, the reason on failure</li>
         *   <li>{@code startedAt}, {@code finishedAt}: {@code yyyy-MM-dd HH:mm:ss}, or empty</li>
         *   <li>{@code lastUpdate}: the newest history timestamp, or empty; never "updating"</li>
         * </ul>
         * All values are strings.
         *
         * @return the status struct
         */
        public Hashtable<String,Object> getUpdateStatus(){
            Hashtable<String,Object> status = UpdateStatus.get().toStruct();
            String lastUpdate = null;
            try {
                lastUpdate = queryLastUpdateTime();
            } catch (RuntimeException e) {
                logger.warn("could not read the update history", e);
            }
            status.put("lastUpdate", lastUpdate == null ? "" : lastUpdate);
            return status;
        }
        
        /**
         * Triggers a full database update from Health Canada's DPD data.
         *
         * <p>Launches the update in a background thread ({@link RxUpdateDBWorker}).
         * Only one update can run at a time; if an update is already in progress,
         * returns "updating" without starting a new one.
         *
         * @return "running" if a new update was started, "updating" if one is already in
         *         progress, or "error" if the worker thread could not be started
         */
        public String updateDB(){
            // Guarded by the class monitor and the flag set here rather than in the
            // worker: two requests arriving together used to both pass the check and
            // start two workers rebuilding the same tables.
            synchronized (Drugref.class) {
                if (UPDATE_DB || UpdateStatus.get().isRunning()) {
                    return "updating";
                }
                UPDATE_DB = true;
                // Marked RUNNING here, not in the worker: clients are told to poll
                // getUpdateStatus() as soon as updateDB() answers "running", and the
                // worker needs a moment to reach its first statement. Doing it there left
                // a window in which the poll returned the PREVIOUS run's terminal state --
                // so a page could report the last update as SUCCEEDED or FAILED while the
                // new one was in fact starting.
                UpdateStatus.get().begin();
            }

            try {
                RxUpdateDBWorker.startUpdate();
            } catch (Throwable t) {
                // The flag is cleared in the worker's finally -- which never runs if the
                // thread was never started (Thread.start() throws OutOfMemoryError when the
                // JVM cannot create a native thread). Without this the service would report
                // "updating" until it was restarted, with nothing actually running.
                // Publish the failure and release the flag together, so a retry that gets
                // in cannot have its own RUNNING state overwritten by this failure.
                synchronized (Drugref.class) {
                    UpdateStatus.get().fail("could not start the update worker: "
                            + RxUpdateDBWorker.describe(t));
                    UPDATE_DB = false;
                }
                logger.error("DrugRef: could not start the update worker", t);
                if (t instanceof Error) {
                    throw (Error) t;
                }
                return "error";
            }
            return "running";
        }

        /**
         * Searches the drug database for drugs matching the given search string.
         *
         * @param searchStr the search term (drug name or partial name)
         * @return a Vector of Hashtables containing matching drug search results
         */
        public Vector list_search_element(String searchStr){
                Vector vec=queryDao.listSearchElement(searchStr);
                return vec;
        }

        /**
         * Extended drug search that finds all matches and then resolves available
         * formulation types using the AI (Active Ingredient) code (first 7 characters).
         *
         * <p>This is an experimental/testing variant of {@link #list_search_element(String)}.
         *
         * @param searchStr the search term (drug name or partial name)
         * @return a Vector of Hashtables containing matching drug search results with type information
         */
        public Vector list_search_element2(String searchStr){
                Vector vec=queryDao.listSearchElement2(searchStr);
                return vec;
        }

        /**
         * Searches for drugs using the enhanced search algorithm (version 4) with left-anchored matching.
         *
         * @param searchStr the search term (drug name or partial name)
         * @return a Vector of Hashtables containing matching drug search results
         */
        public Vector list_search_element3(String searchStr){
                Vector vec=queryDao.listSearchElement4(searchStr,false);
                return vec;
        }
        
        /**
         * Searches for drugs using the enhanced search algorithm (version 4) with right-anchored matching.
         *
         * <p>Unlike {@link #list_search_element3(String)}, this variant matches from the right side
         * of the search term, useful for suffix-based drug name lookups.
         *
         * @param searchStr the search term (drug name or partial name)
         * @return a Vector of Hashtables containing matching drug search results
         */
        public Vector list_search_element3_right(String searchStr){
            Vector vec=queryDao.listSearchElement4(searchStr,true);
            return vec;
    }


            /**
         * Retrieves detailed drug information (ATC, DIN, Route, Form) by primary key.
         *
         * <p>Handles different drug categories:
         * <ul>
         *   <li>Category 13: branded drug products -- fetched directly</li>
         *   <li>Category 18/19: generic drug composites -- the drug code contains
         *       an AI code and form code separated by "+", which are used to look up
         *       a representative generic example</li>
         * </ul>
         *
         * @param pkey the primary key of the drug search record (as a String)
         * @param html if {@code true}, include HTML-formatted content in the result
         * @return a Vector of Hashtables with drug details, or {@code null} if not found
         */
        public Vector get_drug_2(String pkey,boolean html){
                logger.debug("IN get_drug_2 "+pkey);
                Hashtable<String, Object> returnHash = new Hashtable<>();
                Integer id = Integer.parseInt(pkey);
                
                CdDrugSearch cds = queryDao.getSearchedDrug(id);
                
                if (cds != null){
                    cds.getDrugCode();
                    cds.getCategory();
                    returnHash.put("drugCode",cds.getDrugCode());
                    returnHash.put("cat",cds.getCategory());
                    logger.debug("drugCode "+cds.getDrugCode()+ " category "+cds.getCategory());

                    if (cds.getCategory() == 13){
                       // Category 13 = branded product, fetch directly by primary key
                       return queryDao.getDrug(pkey, true);
                    }else if (cds.getCategory() == 18 || cds.getCategory() == 19){
                       // Categories 18/19 = generic composites; drug code format is "aiCode+formCode"
                       // Split to extract the Active Ingredient code and pharmaceutical form code
                       int pl = cds.getDrugCode().indexOf("+");
                       String aiCode = cds.getDrugCode().substring(0, pl);
                       String formCode = cds.getDrugCode().substring(pl+1);
                       return queryDao.getMadeGenericExample(aiCode,formCode,false);
                    }
                }
                return null;
        }



        /**
         * Searches for drugs matching the given name and filtered by administration route.
         *
         * @param str the search term (drug name or partial name)
         * @param route the route of administration to filter by (e.g., "ORAL", "TOPICAL")
         * @return a Vector of Hashtables containing matching drug search results
         */
        public Vector list_search_element_route(String str, String route) {
                Vector vec=queryDao.listSearchElementRoute(str,route);
                return vec;
        }

        /**
         * Lists all brand-name products associated with a given drug element (active ingredient).
         *
         * @param drugID the drug identifier to find brands for
         * @return a Vector of Hashtables containing brand name drug records
         */
        public Vector list_brands_from_element(String drugID) {
                logger.debug("in drugref.java list_brands_from_element");
                logger.debug("drugID="+drugID);
                Vector vec=queryDao.listBrandsFromElement(drugID);
                logger.debug("after listBrandsFromElement.");
                for(int i=0;i<vec.size();i++){
                        logger.debug("vector="+vec.get(i));
                }
                return vec;
        }

        /**
         * Searches for drugs matching the given name, filtered by the specified drug categories.
         *
         * @param str the search term (drug name or partial name)
         * @param cat a Vector of category identifiers to include in the search
         * @return a Vector of Hashtables containing matching drug search results
         */
        public Vector list_search_element_select_categories(String str, Vector cat) {
                Vector vec=queryDao.listSearchElementSelectCategories(str,cat);
                return vec;
        }
        
        /**
         * Searches for drugs matching the given name with right-anchored matching,
         * filtered by the specified drug categories.
         *
         * @param str the search term (drug name or partial name)
         * @param cat a Vector of category identifiers to include in the search
         * @return a Vector of Hashtables containing matching drug search results
         */
        public Vector list_search_element_select_categories_right(String str, Vector cat) {
            Vector vec=queryDao.listSearchElementSelectCategories(str,cat,false,true);
            return vec;
        }

        /**
         * Retrieves the date a drug product became inactive (was withdrawn or discontinued).
         *
         * @param str the drug identifier to look up
         * @return a Vector containing the inactive date information
         */
        public Vector get_inactive_date(String str ){
             Vector vec=queryDao.getInactiveDate(str);
             return vec;
        }

       /**
        * Retrieves the generic (non-proprietary) name for a drug given its ID.
        *
        * @param drugID the drug identifier to look up
        * @return a Vector containing the generic name(s) for the drug
        */
       public Vector get_generic_name(String drugID) {
                logger.debug("in get_generic_name,drugref.java");
                Vector vec=new Vector();
                try{
                    vec=queryDao.getGenericName(drugID);
                }
                catch(Exception e){e.printStackTrace();}
                for (int i=0; i<vec.size();i++){
                        logger.debug("the returned vec: vec.get(i)="+vec.get(i));
                }
                return vec;
        }
       /**
        * Retrieves the pharmaceutical form (e.g., tablet, capsule, solution) for a drug.
        *
        * @param pKey the primary key of the drug
        * @return a Vector containing the drug's pharmaceutical form information
        */
       public Vector get_form(String pKey) {
                Vector vec=queryDao.getForm(pKey);
                return vec;
        }
        /**
         * Lists drugs belonging to the specified therapeutic drug classes.
         *
         * @param Dclass a Vector of drug class identifiers (e.g., ATC codes)
         * @return a Vector of Hashtables containing drugs in the specified classes
         */
        public Vector list_drug_class(Vector Dclass) {
                Vector vec=queryDao.listDrugClass(Dclass);
                return vec;
        }
     /**
      * Checks a drug (identified by ATC code) against a patient's known allergies
      * and returns any matching warnings.
      *
      * @param atcCode the ATC code of the drug being prescribed
      * @param allergies a Vector of allergy identifiers for the patient
      * @return a Vector of Hashtables containing allergy warning details for any matches
      */
     public Vector get_allergy_warnings(String atcCode, Vector allergies) {

                Vector vec=queryDao.getAllergyWarnings(atcCode,allergies);
                return vec;
    }
     
     /**
      * Retrieves the drug classes associated with the given allergy identifiers.
      *
      * @param allergies a Vector of allergy identifiers
      * @return a Vector of Hashtables containing the associated drug class information
      */
     public Vector get_allergy_classes(Vector allergies) {
         Vector vec=queryDao.getAllergyClasses(allergies);
         return vec; 
     }
     
     /**
      * Retrieves full drug information by its integer primary key.
      *
      * <p>Convenience overload that delegates to {@link #get_drug(String, boolean)}.
      *
      * @param pKey the primary key of the drug record
      * @param html if {@code true}, include HTML-formatted content in the result
      * @return a Vector of Hashtables containing the drug record
      */
     public Vector get_drug(int pKey, boolean html) {
    	 return get_drug(pKey+"", html);
     }
     
     /**
      * Retrieves full drug information by its primary key (as a String).
      *
      * @param pKey the primary key of the drug record (as a String)
      * @param html if {@code true}, include HTML-formatted content in the result
      * @return a Vector of Hashtables containing the drug record
      */
     public Vector get_drug(String pKey, boolean html) {
                Vector vec=queryDao.getDrug(pKey,html);
                return vec;
        }

     /**
      * Generic fetch operation that retrieves a specific attribute for the given key(s).
      *
      * <p>This is a general-purpose query method used by the XML-RPC protocol
      * to retrieve arbitrary drug attributes.
      *
      * @param attribute the name of the attribute to fetch (e.g., "name", "strength")
      * @param key a Vector of key values identifying the drug(s)
      * @return the fetched attribute value, type depends on the attribute requested
      */
     public Object fetch(String attribute, Vector key) {
        Vector services = new Vector();
        boolean b = true;
        Object obj = queryDao.fetch(attribute, key, services, b);
        return obj;
    }

    /**
     * Returns a human-readable identification string for this drugref service instance.
     *
     * @return the service identification string
     */
    public String identify() {

        return queryDao.identify();
    }

    /**
     * Returns the version string of this drugref service.
     *
     * @return the version string
     */
    public String version() {

        return queryDao.version();
    }

    /**
     * Lists the services (XML-RPC method names) available on this drugref instance.
     *
     * @return a Vector of service name strings
     */
    public Vector list_available_services() {

        return queryDao.list_available_services();
    }

    /**
     * Returns a map of this service's capabilities and their supported status.
     *
     * @return a Hashtable mapping capability names to their values
     */
    public Hashtable list_capabilities() {

        return queryDao.list_capabilities();
    }
    
   /**
     * Get a set of drugs by their DIN number.
     * 
     * @param din
     *            the DIN number to search on.
     * @return A Vector containing the result of the query.
     */
    @SuppressWarnings("unchecked")
    public Vector<String> get_atcs_by_din(String din) {

       Vector<String> answer = new Vector<String>();
       EntityManager em = JpaUtils.createEntityManager();
       List<CdTherapeuticClass> searchAtcResults;
        
       String queryStr = "select cds from CdTherapeuticClass cds, CdDrugProduct cdp where cdp.drugIdentificationNumber = :din and cds.drugCode = cdp.drugCode";
       try {
            // Attempt to search with the named query
          Query query = em.createQuery(queryStr);
          query.setParameter("din", din);
        	searchAtcResults = query.getResultList();
          for (CdTherapeuticClass resultAtc: searchAtcResults)answer.add(resultAtc.getTcAtcNumber());

	     } catch (IllegalStateException e) {
	        logger.error("Failed to retrieve drug by DIN: object persistence entity manager was closed.");
	     } catch (IllegalArgumentException e) {
	        logger.error("Failed to retrieve drug by DIN: named query or parameter has not been defined.");
	     } finally {
          JpaUtils.close(em);
       }

       // Return the results 
       return answer;
    }


    /**
     * Retrieves the therapeutic class name for a given ATC code.
     *
     * @param atc the ATC (Anatomical Therapeutic Chemical) classification code
     * @return a Vector containing the ATC class name and related information
     */
    public Vector get_atc_name(String atc){
        Vector result = queryDao.getTcATC(atc);
        return result;
    }
    
    
    /**
     * Checks for drug-drug interactions among a list of drugs identified by their DINs
     * (Drug Identification Numbers), using the Medi-Span interaction database.
     *
     * <p>This method performs pairwise interaction checks between the distinct DINs in the list,
     * plus food/ethanol interaction checks for each of them. A repeated DIN is checked once and
     * an interaction several pairs find is returned once. A list naming more than
     * {@link #MAX_INTERACTION_DINS} distinct DINs is not checked: the answer is a single
     * "Interactions Not Checked" entry saying so. Results are returned
     * as a Vector of Hashtables, each representing one interaction with keys including:
     * "id", "updated_at", "name", "body" (HTML-formatted detail), "significance" (severity),
     * "author", "trusted", "evidence", and "reference".
     *
     * <p><b>Medi-Span license expiry handling:</b>
     * <ul>
     *   <li>If the interaction checker is not active (e.g., no license), returns an error message.</li>
     *   <li>If the license expired 50-60 days ago, a warning is prepended but checks still run.</li>
     *   <li>If expired more than 60 days ago, interaction checking is blocked entirely and
     *       only the expiry error is returned (hard cutoff for compliance).</li>
     * </ul>
     *
     * @param listOfDins a Vector of DIN strings representing the patient's current medications
     * @param minSignificates the minimum significance level to include (currently unused by this method)
     * @return a Vector of Hashtables, each representing a detected interaction or status message
     */
    public Vector interaction_by_regional_identifier(Vector listOfDins, int minSignificates){
    	return interactionsByRegionalIdentifier(InteractionsCheckerFactory.getInteractionChecker(), listOfDins, new Date());
    }

    static Vector interactionsByRegionalIdentifier(InteractionsChecker interactionsChecker, List<?> listOfDins, Date now){
    	Vector retVec = new Vector();
    	logger.debug("Interaction checker active:"+interactionsChecker.interactionsCheckerActive());

    	// If the Medi-Span interaction checker is not active (missing license, failed init, etc.),
    	// return a single error entry explaining the service is unavailable.
    	if(!interactionsChecker.interactionsCheckerActive()){
    		logger.debug("returning error message");
    		Vector v = new Vector();
    		Hashtable returnHash = new Hashtable();
    		returnHash.put("id","0");
			returnHash.put("updated_at",new Date());
			returnHash.put("name","Interactions Service Not Available");
			StringBuilder sb = new StringBuilder();

			for(String s:interactionsChecker.getErrors()){
				sb.append(s);
			}
			if(sb.length()==0){
				returnHash.put("body", "Interaction Checker Not Available");
			}else{
				returnHash.put("body", sb.toString());
			}
			//returnHash.put("atc = drugATC;
			returnHash.put("evidence"," ");
			returnHash.put("reference", "");
			returnHash.put("significance","3");//  //severity
			returnHash.put("trusted",true);
			returnHash.put("author","Medi-Span");

    			//Other keys not set: comments, type, createdAt, updatedAt, createdBy, updatedBy, interactStr
    		v.add(returnHash);

        	return v;

    	}

    	// Check whether the Medi-Span license/data file has expired.
    	// There is a grace period: 50-60 days past expiry shows a warning but still runs;
    	// beyond 60 days the checker is fully disabled (hard cutoff for licensing compliance).
    	if(interactionsChecker.getExpiryDate().before(now)){
    		int daysBetween =  (int) ((now.getTime() -interactionsChecker.getExpiryDate().getTime()) / (1000 * 60 * 60 * 24));
    		logger.info(" how many days expired "+daysBetween);
    		Hashtable<String, Object> returnHash = new Hashtable<>();
    		returnHash.put("id","0");
			returnHash.put("updated_at",now); //NEEDS TO Be replaced by date of the file
			returnHash.put("name","Interactions Service Expired on");
			returnHash.put("evidence"," ");
			returnHash.put("reference", "");
			returnHash.put("significance","3");//  //severity
			returnHash.put("trusted",true);
			returnHash.put("author","Medi-Span");


    		if(daysBetween > 50 && daysBetween < 60){
    			// Grace period: warn the user but continue with interaction checks below
    			returnHash.put("body", "Interaction Checker has Expired a new version must be installed to continue use");
    			retVec.add(returnHash);
    		}else if(daysBetween > 60){
    			// Hard cutoff: do not perform any interaction checks, return only the error
    			returnHash.put("body", "Interaction Checker has Expired, a new version must be installed");
    			Vector v = new Vector();
    			v.add(returnHash);
            	return v;
    		}

    	}

    	// Phases 1 and 2: every ordered pair of distinct DINs, then each against food and ethanol
    	// (InteractionsChecker.checkAll). A repeated DIN costs nothing more, but the pairwise work
    	// grows with the square of the distinct ones, and any admitted lookup client can call this,
    	// so their number is capped. Over the cap the answer says that nothing was checked: an empty
    	// answer would read as "no interactions" to the prescriber.
    	//
    	// An unchecked answer is that one entry alone, even in the licence grace period. The
    	// grace-period warning above has the same id ("0") and updated_at (now), which CARLOS
    	// uses as an entry's key, so CARLOS would keep the warning and drop the entry saying the
    	// check did not run.
    	Set<String> distinctDins = new LinkedHashSet<String>();
    	for (Object din : listOfDins){
    		distinctDins.add((String) din);
    	}
    	if(distinctDins.size() > MAX_INTERACTION_DINS){
    		logger.warn("Interaction check refused: "+distinctDins.size()+" distinct DINs, limit "+MAX_INTERACTION_DINS);
    		return notChecked(now, "This check named "+distinctDins.size()+" different drug identifiers. DrugRef checks at most "
    				+MAX_INTERACTION_DINS+" at a time, so no interactions were checked.");
    	}
    	List<InteractionRecord> interactionsFull;
    	try{
    		interactionsFull = interactionsChecker.checkAll(distinctDins);
    	}catch(RuntimeException e){
    		// A lookup that failed is not a DIN without interactions: answer that nothing was
    		// checked, which CARLOS shows, rather than the records the other DINs found.
    		logger.error("Interaction check failed: a DIN lookup did not complete", e);
    		return notChecked(now, "DrugRef could not look up every drug identifier in this check, so no interactions were checked. Try again; if it keeps failing, check the DrugRef server log.");
    	}
		logger.debug("interactionsFull "+interactionsFull.size());

    	// Phase 3: Convert InteractionRecord objects into Hashtable maps for XML-RPC transport.
    	// Each record includes the warning text, effect, mechanism, management advice,
    	// discussion, references, and Medi-Span copyright/disclaimer information.
    	for (InteractionRecord i : interactionsFull){
    		logger.debug("i record"+retVec.size());
    		Hashtable<String, Object> returnHash = new Hashtable<>();
    		returnHash.put("id",i.getIntid());
			returnHash.put("updated_at",interactionsChecker.getPublishDate()); //NEEDS TO Be replaced by date of the file
			returnHash.put("name",nullCheck(i.getWAR()));
			String body = "<b>Effect:</b>"+i.getEFF()+"<br><b>Mechanism:</b> "+i.getMEC()+"<br><b>Management:</b> "+i.getMAN()+"<br><b>Discussion:</b>"+i.getDIS()+"<br><b>Reference:</b>"+i.getREF()+"<br><br>"+interactionsChecker.getCopyright()+"<br><b>Issue:</b>"+interactionsChecker.getIssue()+"<br><b>Disclaimer:</b>"+interactionsChecker.getDisclaimer();
			returnHash.put("body", body);
			//returnHash.put("atc = drugATC;
			returnHash.put("evidence"," ");
			returnHash.put("reference", "");
			returnHash.put("significance",i.getSeverity());//  //severity
			returnHash.put("trusted",true);
			returnHash.put("author","Medi-Span");

			//Other keys not set: comments, type, createdAt, updatedAt, createdBy, updatedBy, interactStr
			retVec.add(returnHash);
    		logger.debug("ie record"+retVec.size());
    	}
    	logger.debug("v.size "+retVec.size());
		return retVec;
	}
    
    /**
     * The whole answer to a check that was not performed: one {@link #notCheckedEntry} and
     * nothing else, not even the licence grace-period warning.
     */
    private static Vector<Hashtable<String, Object>> notChecked(Date now, String body){
    	Vector<Hashtable<String, Object>> answer = new Vector<>();
    	answer.add(notCheckedEntry(now, body));
    	return answer;
    }

    /**
     * The single entry that tells the caller an interaction check was not performed, shaped like
     * an interaction record (significance 3) so CARLOS shows it to the prescriber.
     */
    private static Hashtable<String, Object> notCheckedEntry(Date now, String body){
    	Hashtable<String, Object> returnHash = new Hashtable<>();
    	returnHash.put("id","0");
    	returnHash.put("updated_at",now);
    	returnHash.put("name","Interactions Not Checked");
    	returnHash.put("body",body);
    	returnHash.put("evidence"," ");
    	returnHash.put("reference", "");
    	returnHash.put("significance","3");
    	returnHash.put("trusted",true);
    	returnHash.put("author","Medi-Span");
    	return returnHash;
    }

    /**
     * Returns the input string, or "n/a" if the input is {@code null}.
     * Used to ensure Hashtable values are never null (Hashtable does not allow null values).
     */
    private static String nullCheck(String s){
    	if(s ==null){
    		return "n/a";
    	}
    	return s;
    }
    


}
