package com.ingsis.snippets.tasks;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** SHA-256 en hex del contenido (UTF-8): detecta resultados viejos de un snippet que cambió. */
public final class ContentHash {

  private ContentHash() {}

  /**
   * Guardia del formateado guardado: {@code sha256(language + "\n" + version + "\n" +
   * contentHash)}. Cubre lenguaje y versión además del contenido, así un formateado hecho con otra
   * versión o lenguaje nunca coincide con la guardia actual.
   *
   * @param contentHash el {@link #sha256} hex del original
   */
  public static String formattedGuard(String language, String version, String contentHash) {
    return sha256(language + "\n" + version + "\n" + contentHash);
  }

  public static String sha256(String content) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(content.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 is not available", ex);
    }
  }
}
