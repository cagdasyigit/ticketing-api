package com.example.ticketing.repository;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.example.ticketing.domain.AuditAction;
import com.example.ticketing.domain.AuditLog;

public interface AuditLogRepository extends JpaRepository<AuditLog, UUID> {

	List<AuditLog> findByActionOrderByCreatedAtAsc(AuditAction action);

	List<AuditLog> findByActorIdOrderByCreatedAtAsc(UUID actorId);

}
