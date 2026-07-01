package com.sync.core.repository;

import com.sync.core.entity.Device;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface DeviceRepository extends JpaRepository<Device, Long> {
    Optional<Device> findByUdid(String udid);
    List<Device> findByAgentId(String agentId);
    List<Device> findByStatus(String status);
}
