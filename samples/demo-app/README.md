# Demo consumer

A minimal Spring Boot application that shows the intended integration:

1. Add `io.eyesyes:eyesyes-oracle-migration-starter`.
2. Add the Oracle (`ojdbc11`) and PostgreSQL drivers explicitly. The starter marks both optional.
3. Configure `eyesyes.migration.source.*`.
4. Either enable `eyesyes.migration.run-on-startup.enabled` or inject `MigrationRunner`.

Run the sample after publishing the starter locally:

```bash
./gradlew publishToMavenLocal
./gradlew -p samples/demo-app build
```

Then start `DemoApplication` from your IDE. The sample intentionally contains no migration code.
