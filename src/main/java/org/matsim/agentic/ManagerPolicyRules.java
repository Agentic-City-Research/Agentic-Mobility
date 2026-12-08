package org.matsim.agentic;

import org.matsim.api.core.v01.Id;
import org.matsim.api.core.v01.network.Link;
import java.util.*;

/** Checks executable all-day pricing rules and reports the policy change. */
final class ManagerPolicyRules {
    static final int MAX_RULES = 40, OBSERVATION_BIN_SECONDS = 900;
    // Archived context key used by the existing pricing protocol.
    static final String PROFILE = "basic";

    private ManagerPolicyRules() {}

    static Map<String, Object> context(double horizon) {
        var r = new LinkedHashMap<String, Object>();
        r.put("profile", PROFILE); r.put("maximumRules", MAX_RULES);
        r.put("chargingMode", "full_day"); r.put("chargingStartSeconds", 0.0); r.put("chargingEndSeconds", horizon);
        r.put("oneRulePerLink", true); r.put("observationBinSeconds", OBSERVATION_BIN_SECONDS);
        r.put("minimumAmountPerEntry", 0.0);
        r.put("amountMustBeFinite", true);
        r.put("priceCapEnabled", false); r.put("priceIncreaseCapEnabled", false);
        r.put("unavoidableShareCapEnabled", false); r.put("automaticWithdrawalEnabled", false);
        r.put("absoluteMonetaryCap", null);
        r.put("amountMeaning", "Fixed monetary amount for each actual car-link entry throughout [0, simulationEndSeconds)");
        r.put("managerMemoryMaximumWords", PricingManager.MEMORY_MAX_WORDS);
        r.put("policyPersistence", "Until the next accepted manager update; no automatic strategy intervention");
        return r;
    }

    static Map<String, Object> check(TollPolicy previous, TollPolicy next, Map<String, String> decision, double horizon) {
        if (!(Double.isFinite(horizon) && horizon > 0)) throw new IllegalArgumentException("Invalid manager simulation horizon");
        if (next.rules().size() > MAX_RULES) throw new IllegalArgumentException("At most 40 rules are allowed");
        Set<Id<Link>> seen = new HashSet<>();
        for (var rule : next.rules()) {
            if (rule.startSec() != 0 || rule.endSec() != horizon)
                throw new IllegalArgumentException("Manager tolls must cover the full simulated day: start=0, end=" + horizon);
            if (!seen.add(rule.linkId())) throw new IllegalArgumentException("Each manager-priced link may appear only once: " + rule.linkId());
        }
        var changed = !previous.fingerprint().equals(next.fingerprint());
        String action = decision.get("action");
        if (action.equals("hold") && changed) throw new IllegalArgumentException("hold must preserve the actual price function");
        if (!action.equals("hold") && !changed) throw new IllegalArgumentException(action+" must change the actual price function; use hold for unchanged rules");
        var ids = new TreeSet<String>();
        previous.rules().forEach(r -> ids.add(r.linkId().toString())); next.rules().forEach(r -> ids.add(r.linkId().toString()));
        var diff = new ArrayList<Map<String,Object>>();
        for (String id : ids) {
            var bounds = new TreeSet<Double>();
            for (var p : List.of(previous,next)) for (var r : p.rules()) if (r.linkId().toString().equals(id)) {
                bounds.add(r.startSec()); bounds.add(r.endSec());
            }
            var b = new ArrayList<>(bounds);
            for (int i=1;i<b.size();i++) {
                double start=b.get(i-1),end=b.get(i),time=(start+end)/2;
                double before=previous.amountAt(Id.createLinkId(id),time), after=next.amountAt(Id.createLinkId(id),time);
                if (before==after) continue;
                if (action.equals("remove") && after>before) throw new IllegalArgumentException("remove may only reduce or withdraw prices");
                diff.add(Map.of("linkId",id,"start",start,"end",end,"previousAmount",before,"newAmount",after));
            }
        }
        return Map.of("action",action,"pricingChanged",changed,"changes",diff,
                "previousFingerprint",previous.fingerprint(),"newFingerprint",next.fingerprint());
    }
}
