package com.ingsis.snippets.tests.repository;

import com.ingsis.snippets.tests.model.SnippetTest;
import com.ingsis.snippets.tests.model.TestStatus;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

public interface SnippetTestRepository extends JpaRepository<SnippetTest, UUID> {

  List<SnippetTest> findBySnippetId(UUID snippetId);

  /** Un test solo es accesible dentro de su snippet: si no coincide, no existe (404). */
  Optional<SnippetTest> findByIdAndSnippetId(UUID id, UUID snippetId);

  /** El test al que corresponde una tarea TEST (para aplicar su resultado). */
  Optional<SnippetTest> findByTaskId(UUID taskId);

  /**
   * Tests en {@code status} pedidos antes de {@code cutoff} (o sin fecha). Se saltean los que otra
   * instancia ya está tomando, así dos reapers no encolan la misma tarea.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
  @Query(
      """
      SELECT t FROM SnippetTest t
      WHERE t.lastStatus = :status
      AND (t.requestedAt IS NULL OR t.requestedAt < :cutoff)
      """)
  List<SnippetTest> findStalled(
      @Param("status") TestStatus status, @Param("cutoff") Instant cutoff);
}
