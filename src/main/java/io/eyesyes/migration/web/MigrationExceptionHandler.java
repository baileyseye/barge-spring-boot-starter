package io.eyesyes.migration.web;

import io.eyesyes.migration.core.exception.MigrationException;
import io.eyesyes.migration.core.exception.MigrationJobNotFoundException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps migration exceptions to compact JSON responses. */
@RestControllerAdvice
public class MigrationExceptionHandler {

  @ExceptionHandler(MigrationJobNotFoundException.class)
  public ResponseEntity<Map<String, String>> notFound(MigrationJobNotFoundException exception) {
    return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", exception.getMessage()));
  }

  @ExceptionHandler(MigrationException.class)
  public ResponseEntity<Map<String, String>> conflict(MigrationException exception) {
    return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", exception.getMessage()));
  }
}
