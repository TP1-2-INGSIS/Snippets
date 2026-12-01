package com.ingsis.snippets.snippet.model;

import com.ingsis.snippets.common.ErrorMessages;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;

/**
 * Un snippet (§4). {@code content} se accede solo vía {@code SnippetStorage} (D06): en modo {@code
 * database} vive en esta fila; en modo {@code assets} es {@code null} (el contenido está en Assets)
 * salvo en filas viejas que el migrador todavía no movió. {@code @DynamicUpdate}: un UPDATE escribe
 * solo las columnas modificadas, así una entidad vieja no vuelve a poblar {@code content}. {@code
 * ownerId} es desnormalizado para mostrar y ordenar: NO se usa para autorizar (D05). {@code
 * lintStatus} se persiste (D08).
 */
@Entity
@DynamicUpdate
@Table(name = "snippet")
public class Snippet {

  @Id private UUID id;

  @Column(nullable = false)
  private String name;

  @Nullable @Column private String description;

  @Column(nullable = false)
  private String language;

  @Column(nullable = false)
  private String version;

  @Nullable @Column private String content;

  @Nullable
  @Column(name = "formatted_content")
  private String formattedContent;

  @Nullable
  @Column(name = "formatted_source_hash", length = 64)
  private String formattedSourceHash;

  @Column(name = "owner_id", nullable = false)
  private String ownerId;

  @Enumerated(EnumType.STRING)
  @Column(name = "lint_status", nullable = false)
  private LintStatus lintStatus = LintStatus.PENDING;

  /** Why the lint FAILED, as reported by the worker; {@code null} in any other status. */
  @Nullable
  @Column(name = "lint_error")
  private String lintError;

  @Enumerated(EnumType.STRING)
  @Column(name = "format_status", nullable = false)
  private FormatStatus formatStatus = FormatStatus.DONE;

  @Nullable
  @Column(name = "lint_requested_at")
  private Instant lintRequestedAt;

  @Column(name = "lint_attempts", nullable = false)
  private int lintAttempts;

  @Nullable
  @Column(name = "format_requested_at")
  private Instant formatRequestedAt;

  @Column(name = "format_attempts", nullable = false)
  private int formatAttempts;

  @Nullable
  @Column(name = "lint_task_id")
  private UUID lintTaskId;

  @Nullable
  @Column(name = "format_task_id")
  private UUID formatTaskId;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "lint_violations", nullable = false)
  private List<SourceViolation> lintViolations = new ArrayList<>();

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  protected Snippet() {
    // JPA
  }

  public Snippet(
      UUID id,
      String name,
      @Nullable String description,
      String language,
      String version,
      @Nullable String content,
      String ownerId) {
    this.id = id;
    this.name = name;
    this.description = description;
    this.language = language;
    this.version = version;
    this.content = content;
    this.ownerId = ownerId;
    Instant now = Instant.now();
    this.createdAt = now;
    this.updatedAt = now;
  }

  public UUID getId() {
    return id;
  }

  public String getName() {
    return name;
  }

  public void setName(String name) {
    this.name = name;
  }

  public @Nullable String getDescription() {
    return description;
  }

  public void setDescription(@Nullable String description) {
    this.description = description;
  }

  public String getLanguage() {
    return language;
  }

  public void setLanguage(String language) {
    this.language = language;
  }

  public String getVersion() {
    return version;
  }

  public void setVersion(String version) {
    this.version = version;
  }

  public @Nullable String getContent() {
    return content;
  }

  public void setContent(@Nullable String content) {
    this.content = content;
  }

  public @Nullable String getFormattedContent() {
    return formattedContent;
  }

  public void setFormattedContent(@Nullable String formattedContent) {
    this.formattedContent = formattedContent;
  }

  public @Nullable String getFormattedSourceHash() {
    return formattedSourceHash;
  }

  public void setFormattedSourceHash(@Nullable String formattedSourceHash) {
    this.formattedSourceHash = formattedSourceHash;
  }

  public String getOwnerId() {
    return ownerId;
  }

  public LintStatus getLintStatus() {
    return lintStatus;
  }

  /** Sets the status and clears {@link #getLintError()}; use {@link #failLint} to keep one. */
  public void setLintStatus(LintStatus lintStatus) {
    this.lintStatus = lintStatus;
    this.lintError = null;
  }

  /** Lint FAILED, with the worker's message when there is one. */
  public void failLint(@Nullable String error) {
    this.lintStatus = LintStatus.FAILED;
    this.lintError = ErrorMessages.clean(error);
  }

  public @Nullable String getLintError() {
    return lintError;
  }

  public FormatStatus getFormatStatus() {
    return formatStatus;
  }

  public void setFormatStatus(FormatStatus formatStatus) {
    this.formatStatus = formatStatus;
  }

  public @Nullable Instant getLintRequestedAt() {
    return lintRequestedAt;
  }

  public @Nullable UUID getLintTaskId() {
    return lintTaskId;
  }

  public @Nullable UUID getFormatTaskId() {
    return formatTaskId;
  }

  public int getLintAttempts() {
    return lintAttempts;
  }

  public @Nullable Instant getFormatRequestedAt() {
    return formatRequestedAt;
  }

  public int getFormatAttempts() {
    return formatAttempts;
  }

  /** Marca el lint como pendiente. {@code attempts} cuenta los re-encolados del reaper. */
  public void markLintPending(Instant requestedAt, int attempts, UUID taskId) {
    this.lintTaskId = taskId;
    this.lintStatus = LintStatus.PENDING;
    this.lintError = null;
    this.lintRequestedAt = requestedAt;
    this.lintAttempts = attempts;
  }

  /** Marca el formateo como pendiente. {@code attempts} cuenta los re-encolados del reaper. */
  public void markFormatPending(Instant requestedAt, int attempts, UUID taskId) {
    this.formatTaskId = taskId;
    this.formatStatus = FormatStatus.PENDING;
    this.formatRequestedAt = requestedAt;
    this.formatAttempts = attempts;
  }

  /**
   * Deja stale cualquier FORMAT en vuelo: le asigna un {@code formatTaskId} nuevo que ninguna tarea
   * encolada tiene, así el resultado que llegue después se descarta con ACK (ver {@code
   * ResultProcessor.isStale}) y no guarda un formateado hecho con contenido, lenguaje o versión
   * anteriores. No puede ser {@code null}: {@code isStale} trata {@code null} como "no stale".
   */
  public void invalidatePendingFormat() {
    this.formatTaskId = UUID.randomUUID();
  }

  public List<SourceViolation> getLintViolations() {
    return lintViolations;
  }

  public void setLintViolations(List<SourceViolation> lintViolations) {
    this.lintViolations = lintViolations;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }

  @PrePersist
  void onCreate() {
    if (this.createdAt == null) {
      Instant now = Instant.now();
      this.createdAt = now;
      this.updatedAt = now;
    } else if (this.updatedAt == null) {
      this.updatedAt = this.createdAt;
    }
  }

  @PreUpdate
  void onUpdate() {
    this.updatedAt = Instant.now();
  }
}
