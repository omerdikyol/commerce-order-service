package com.commerce.orderservice.outbox.repository;

import com.commerce.orderservice.outbox.entity.ProcessedEvent;
import com.commerce.orderservice.outbox.entity.ProcessedEventId;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ProcessedEventRepository extends JpaRepository<ProcessedEvent, ProcessedEventId> {

    @Modifying
    @Query(value = """
            INSERT INTO processed_events (event_id, consumer_group, processed_at)
            VALUES (:eventId, :consumerGroup, CURRENT_TIMESTAMP)
            ON CONFLICT (event_id, consumer_group) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("eventId") UUID eventId, @Param("consumerGroup") String consumerGroup);
}
