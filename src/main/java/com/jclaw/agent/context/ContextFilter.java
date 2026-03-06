package com.jclaw.agent.context;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * Filters context parts based on a {@link TrustPolicy}.
 * <p>
 * Parts are excluded in two cases:
 * <ol>
 *   <li>Their provenance matches a prefix in {@code policy.excludedProvenances()} (unconditional block)</li>
 *   <li>Their trust score is below {@code policy.minimumTrust()} and their category is not in
 *       {@code policy.requiredCategories()} (threshold filter)</li>
 * </ol>
 * Excluded parts are logged at INFO level for auditability.
 */
public class ContextFilter {
    private static final Logger log = LoggerFactory.getLogger(ContextFilter.class);

    private final TrustPolicy policy;

    public ContextFilter(TrustPolicy policy) {
        this.policy = policy != null ? policy : TrustPolicy.permissive();
    }

    /**
     * Filters the given list of context parts according to the trust policy.
     *
     * @return a new list containing only accepted parts, preserving original order
     */
    public List<ContextPart> filter(List<ContextPart> parts) {
        if (parts == null || parts.isEmpty()) {
            return List.of();
        }

        List<ContextPart> accepted = new ArrayList<>(parts.size());
        for (ContextPart part : parts) {
            if (isExcludedByProvenance(part)) {
                log.info("Context excluded by provenance rule: category={} provenance={}",
                        part.category(), part.provenance());
                continue;
            }
            if (isBelowTrustThreshold(part)) {
                log.info("Context excluded by trust threshold: category={} provenance={} trust={} threshold={}",
                        part.category(), part.provenance(),
                        String.format("%.3f", part.trust()),
                        String.format("%.3f", policy.minimumTrust()));
                continue;
            }
            accepted.add(part);
        }
        return accepted;
    }

    private boolean isExcludedByProvenance(ContextPart part) {
        for (String prefix : policy.excludedProvenances()) {
            if (part.provenance().startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private boolean isBelowTrustThreshold(ContextPart part) {
        if (policy.requiredCategories().contains(part.category())) {
            return false;
        }
        return part.trust() < policy.minimumTrust();
    }
}
