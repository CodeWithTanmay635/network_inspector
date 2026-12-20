package dev.tanmay.networkinspector;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api")
public class InspectorController {
    private final FaultRuleEngine faultRuleEngine;
    private final TrafficLogRepository trafficLogRepository;

    public InspectorController(FaultRuleEngine faultRuleEngine,
                               TrafficLogRepository trafficLogRepository) {
        this.faultRuleEngine = faultRuleEngine;
        this.trafficLogRepository = trafficLogRepository;
    }

    @PostMapping("/rules")
    public FaultRule addRule(@RequestBody FaultRule rule) {
        return faultRuleEngine.addRule(rule);
    }

    @GetMapping("/rules")
    public List<FaultRule> getRules() {
        return faultRuleEngine.getRules();
    }

    @DeleteMapping("/rules/{id}")
    public boolean removeRule(@PathVariable String id) {
        return faultRuleEngine.removeRule(id);
    }

    @GetMapping("/logs")
    public List<TrafficLog> getLogs() {
        return trafficLogRepository.findTop50ByOrderByCapturedAtDesc();
    }
}
