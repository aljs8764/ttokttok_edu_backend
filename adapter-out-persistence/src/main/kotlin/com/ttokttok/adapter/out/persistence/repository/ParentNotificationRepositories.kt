package com.ttokttok.adapter.out.persistence.repository

import com.ttokttok.adapter.out.persistence.entity.ParentNotificationEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface ParentNotificationJpaRepository : JpaRepository<ParentNotificationEntity, UUID> {
    fun countByUserIdAndReadAtIsNull(userId: UUID): Long

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update ParentNotificationEntity n set n.readAt = :now where n.userId = :u and n.id <= :upTo and n.readAt is null")
    fun markRead(@Param("u") userId: UUID, @Param("upTo") upTo: UUID, @Param("now") now: Instant): Int

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from ParentNotificationEntity n where n.createdAt < :b")
    fun purgeBefore(@Param("b") before: Instant): Int
}
