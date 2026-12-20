package dev.tanmay.networkinspector;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface TrafficLogRepository extends JpaRepository<TrafficLog, Long> {
    List<TrafficLog> findTop50ByOrderByCapturedAtDesc();
    List<TrafficLog> findByHostContainingIgnoreCaseOrderByCapturedAtDesc(String host);
}
