package io.eyesyes.migration.web;

import io.eyesyes.migration.core.metadata.MetadataProvider;
import io.eyesyes.migration.core.model.JobStatus;
import io.eyesyes.migration.job.JobSnapshot;
import io.eyesyes.migration.job.MigrationRunner;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Thin REST facade over {@link MigrationRunner}. */
@RestController
@RequestMapping("${eyesyes.migration.web.base-path:/eyesyes/migration}")
public class MigrationController {

  private final MigrationRunner runner;
  private final MetadataProvider metadataProvider;

  public MigrationController(MigrationRunner runner, MetadataProvider metadataProvider) {
    this.runner = runner;
    this.metadataProvider = metadataProvider;
  }

  /**
   * POST {@code /eyesyes/migration/run}
   * <br><br>
   * Starts an asynchronous migration. Body is not required; pass {@code ?table=NAME} to migrate a
   * single table.
   */
  @PostMapping("/run")
  public ResponseEntity<JobSnapshot> run(@RequestParam(required = false) String table) {
    String jobId = table == null || table.isBlank() ? runner.runAsync() : runner.runAsync(table);
    return ResponseEntity.accepted().body(runner.getJob(jobId));
  }

  /**
   * GET {@code /eyesyes/migration/status/{jobId}}
   */
  @GetMapping("/status/{jobId}")
  public ResponseEntity<JobSnapshot> status(@PathVariable String jobId) {
    return ResponseEntity.ok(runner.getJob(jobId));
  }

  /**
   * GET {@code /eyesyes/migration/tables}
   */
  @GetMapping("/tables")
  public ResponseEntity<List<String>> tables() {
    return ResponseEntity.ok(metadataProvider.listTables());
  }

  /**
   * GET {@code /eyesyes/migration/jobs?limit=20}
   */
  @GetMapping("/jobs")
  public ResponseEntity<List<JobSnapshot>> jobs(@RequestParam(defaultValue = "20") int limit) {
    return ResponseEntity.ok(runner.listJobs(limit));
  }

  /**
   * POST {@code /eyesyes/migration/jobs/{jobId}/cancel}
   */
  @PostMapping("/jobs/{jobId}/cancel")
  public ResponseEntity<JobSnapshot> cancel(@PathVariable String jobId) {
    return ResponseEntity.ok(runner.cancel(jobId));
  }

  /**
   * GET {@code /eyesyes/migration/status/{jobId}/simple}
   */
  @GetMapping("/status/{jobId}/simple")
  public ResponseEntity<JobStatus> simpleStatus(@PathVariable String jobId) {
    return ResponseEntity.ok(runner.getStatus(jobId));
  }
}
