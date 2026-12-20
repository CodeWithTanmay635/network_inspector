package dev.tanmay.networkinspector;

import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

@Service
public class FaultRuleEngine {
    private final Map<String, FaultRule> rules = new ConcurrentHashMap<>();

    private static final Comparator<FaultRule> SPECIFICITY_COMPARATOR = Comparator
            .comparing((FaultRule r) -> "*".equals(r.hostPattern())) // false (non-wildcard) sorts before true (wildcard)
            .thenComparing(Comparator.comparingInt((FaultRule r) -> r.pathPrefix().length()).reversed());

    public FaultRule addRule(FaultRule rule) {
        rules.put(rule.id(), rule);
        return rule;
    }

    public boolean removeRule(String id) {
        return rules.remove(id) != null;
    }

    public List<FaultRule> getRules() {
        return List.copyOf(rules.values());
    }

    public FaultRule evaluate(String host, String path) {
        if(rules.isEmpty()) {
            return FaultRule.none();
        }
        String cleanHost = normalizeHost(host);
        String cleanPath = (path == null || path.isEmpty()) ? "/" : path;

        return rules.values().stream()
                .filter(rules -> matchesHost(rules.hostPattern(),cleanHost))
                .filter(rules -> cleanPath.startsWith(rules.pathPrefix()))
                .min(SPECIFICITY_COMPARATOR)
                .filter(r -> rollProbability(r.probability()))
                .orElseGet(FaultRule :: none);
    }

    private String normalizeHost(String host) {
        if (host == null){
            return "";
        }
        int colon = host.indexOf(':');
        String stripped = (colon >= 0) ? host.substring(0, colon) : host;
        return stripped.toLowerCase(Locale.ROOT);
    }
    private boolean matchesHost(String pattern, String cleanHost) {
        return "*".equals(pattern) || pattern.equalsIgnoreCase(cleanHost);
    }

    private boolean rollProbability(double probability) {
        if (probability < 0.0 || probability > 1.0) {
            return false;
        }
        return ThreadLocalRandom.current().nextDouble() < probability;
    }
}