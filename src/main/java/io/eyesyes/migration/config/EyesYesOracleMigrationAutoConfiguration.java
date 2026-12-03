package io.eyesyes.migration.config;

import io.eyesyes.migration.core.MigrationEngine;
import io.eyesyes.migration.core.exception.MigrationConfigurationException;
import io.eyesyes.migration.core.metadata.MetadataProvider;
import io.eyesyes.migration.core.metadata.OracleMetadataProvider;
import io.eyesyes.migration.core.plan.TablePlanner;
import io.eyesyes.migration.core.reader.OracleRowReader;
import io.eyesyes.migration.core.reader.RowReader;
import io.eyesyes.migration.core.retry.ChunkRetryExecutor;
import io.eyesyes.migration.core.type.OracleToPostgresTypeMapper;
import io.eyesyes.migration.core.validate.MigrationValidator;
import io.eyesyes.migration.core.validate.RowCountValidator;
import io.eyesyes.migration.core.writer.CopyValueFormatter;
import io.eyesyes.migration.core.writer.PostgresTargetWriter;
import io.eyesyes.migration.core.writer.TargetWriter;
import io.eyesyes.migration.job.MigrationAuditRepository;
import io.eyesyes.migration.job.MigrationRunner;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ImportRuntimeHints;
import org.springframework.context.annotation.Primary;
import org.springframework.core.task.TaskExecutor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Main auto-configuration of the EyesYes Oracle migration starter.
 *
 * <p>Every internal bean is {@link ConditionalOnMissingBean}, so an application can replace any
 * part of the pipeline with its own {@code @Bean}.
 */
@AutoConfiguration
@ConditionalOnClass(JdbcTemplate.class)
@ConditionalOnProperty(prefix = "eyesyes.migration", name = "enabled", matchIfMissing = true)
@EnableConfigurationProperties(EyesYesMigrationProperties.class)
@ImportRuntimeHints(EyesYesMigrationRuntimeHints.class)
public class EyesYesOracleMigrationAutoConfiguration {

  /** Oracle source DataSource. It is deliberately not {@code @Primary}. */
  @Bean(name = "oracleSourceDataSource")
  @ConditionalOnMissingBean(name = "oracleSourceDataSource")
  public DataSource oracleSourceDataSource(EyesYesMigrationProperties properties) {
    EyesYesMigrationProperties.Source source = properties.getSource();

    if (source.getUrl() == null || source.getUrl().isBlank()) {
      throw new MigrationConfigurationException(
        "eyesyes.migration.source.url is required. Set it to an Oracle JDBC URL, for example "
          + "jdbc:oracle:thin:@//localhost:1521/FREEPDB1");
    }

    DataSource dataSource = buildDataSource(
      source.getUrl(), source.getUsername(), source.getPassword(), source.getDriverClassName());
    applyPoolSettings(dataSource, source.getMaxPoolSize(), source.getMinIdle(),
      source.getConnectionTimeout());
    return dataSource;
  }

  @Bean(name = "oracleSourceJdbcTemplate")
  @ConditionalOnMissingBean(name = "oracleSourceJdbcTemplate")
  public JdbcTemplate oracleSourceJdbcTemplate(
    @Qualifier("oracleSourceDataSource") DataSource dataSource,
    EyesYesMigrationProperties properties
  ) {
    JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
    jdbcTemplate.setFetchSize(Math.max(properties.getFetchSize(), 1));
    return jdbcTemplate;
  }

  @Bean(name = "oracleSourceNamedParameterJdbcTemplate")
  @ConditionalOnMissingBean(name = "oracleSourceNamedParameterJdbcTemplate")
  public NamedParameterJdbcTemplate oracleSourceNamedParameterJdbcTemplate(
    @Qualifier("oracleSourceDataSource") DataSource dataSource
  ) {
    return new NamedParameterJdbcTemplate(dataSource);
  }

  /**
   * PostgreSQL target DataSource. A dedicated DataSource is created when
   * {@code eyesyes.migration.target.url} is set; otherwise the application's primary DataSource is
   * reused (or the bean named by {@code target.datasource-bean-name}).
   */
  @Bean(name = "eyesyesTargetDataSource")
  @ConditionalOnMissingBean(name = "eyesyesTargetDataSource")
  public DataSource eyesyesTargetDataSource(
    EyesYesMigrationProperties properties,
    ApplicationContext context
  ) {
    EyesYesMigrationProperties.Target target = properties.getTarget();

    if (target.getUrl() != null && !target.getUrl().isBlank()) {
      DataSource dataSource = buildDataSource(
        target.getUrl(), target.getUsername(), target.getPassword(), target.getDriverClassName());
      applyPoolSettings(dataSource, target.getMaxPoolSize(), target.getMinIdle(),
        target.getConnectionTimeout());
      return dataSource;
    }

    if (target.getDatasourceBeanName() != null && !target.getDatasourceBeanName().isBlank()) {
      return context.getBean(target.getDatasourceBeanName(), DataSource.class);
    }

    DataSource discovered = discoverApplicationDataSource(context);

    if (discovered == null) {
      throw new MigrationConfigurationException(
        "No PostgreSQL target DataSource found. Define a spring.datasource, set "
          + "eyesyes.migration.target.url, or set eyesyes.migration.target.datasource-bean-name.");
    }

    return discovered;
  }

  @Bean(name = "eyesyesTargetJdbcTemplate")
  @ConditionalOnMissingBean(name = "eyesyesTargetJdbcTemplate")
  public JdbcTemplate eyesyesTargetJdbcTemplate(
    @Qualifier("eyesyesTargetDataSource") DataSource dataSource
  ) {
    return new JdbcTemplate(dataSource);
  }

  @Bean(name = "eyesyesTargetNamedParameterJdbcTemplate")
  @ConditionalOnMissingBean(name = "eyesyesTargetNamedParameterJdbcTemplate")
  public NamedParameterJdbcTemplate eyesyesTargetNamedParameterJdbcTemplate(
    @Qualifier("eyesyesTargetDataSource") DataSource dataSource
  ) {
    return new NamedParameterJdbcTemplate(dataSource);
  }

  @Bean(name = "eyesyesTargetTransactionManager")
  @ConditionalOnMissingBean(name = "eyesyesTargetTransactionManager")
  public PlatformTransactionManager eyesyesTargetTransactionManager(
    @Qualifier("eyesyesTargetDataSource") DataSource dataSource
  ) {
    return new DataSourceTransactionManager(dataSource);
  }

  @Bean(name = "eyesyesTargetTransactionTemplate")
  @ConditionalOnMissingBean(name = "eyesyesTargetTransactionTemplate")
  public TransactionTemplate eyesyesTargetTransactionTemplate(
    @Qualifier("eyesyesTargetTransactionManager") PlatformTransactionManager transactionManager
  ) {
    return new TransactionTemplate(transactionManager);
  }

  @Bean
  @ConditionalOnMissingBean
  public OracleToPostgresTypeMapper oracleToPostgresTypeMapper() {
    return new OracleToPostgresTypeMapper();
  }

  @Bean
  @ConditionalOnMissingBean
  public CopyValueFormatter copyValueFormatter() {
    return new CopyValueFormatter();
  }

  @Bean
  @ConditionalOnMissingBean(MetadataProvider.class)
  public MetadataProvider oracleMetadataProvider(
    @Qualifier("oracleSourceDataSource") DataSource dataSource,
    @Qualifier("oracleSourceJdbcTemplate") JdbcTemplate jdbcTemplate,
    EyesYesMigrationProperties properties
  ) {
    return new OracleMetadataProvider(dataSource, jdbcTemplate, properties);
  }

  @Bean
  @ConditionalOnMissingBean(RowReader.class)
  public RowReader oracleRowReader(
    @Qualifier("oracleSourceJdbcTemplate") JdbcTemplate jdbcTemplate,
    EyesYesMigrationProperties properties
  ) {
    return new OracleRowReader(jdbcTemplate, properties);
  }

  @Bean
  @ConditionalOnMissingBean(TargetWriter.class)
  public TargetWriter postgresTargetWriter(
    @Qualifier("eyesyesTargetDataSource") DataSource dataSource,
    @Qualifier("eyesyesTargetJdbcTemplate") JdbcTemplate jdbcTemplate,
    EyesYesMigrationProperties properties,
    CopyValueFormatter formatter
  ) {
    return new PostgresTargetWriter(dataSource, jdbcTemplate, properties, formatter);
  }

  @Bean
  @ConditionalOnMissingBean
  public TablePlanner tablePlanner(
    MetadataProvider metadataProvider,
    TargetWriter targetWriter,
    EyesYesMigrationProperties properties
  ) {
    return new TablePlanner(metadataProvider, targetWriter, properties);
  }

  @Bean
  @ConditionalOnMissingBean(MigrationValidator.class)
  public MigrationValidator rowCountValidator(
    MetadataProvider metadataProvider,
    TargetWriter targetWriter
  ) {
    return new RowCountValidator(metadataProvider, targetWriter);
  }

  @Bean
  @ConditionalOnMissingBean
  public ChunkRetryExecutor chunkRetryExecutor(EyesYesMigrationProperties properties) {
    return new ChunkRetryExecutor(properties);
  }

  @Bean
  @ConditionalOnMissingBean
  public MigrationAuditRepository migrationAuditRepository(
    @Qualifier("eyesyesTargetJdbcTemplate") JdbcTemplate jdbcTemplate,
    EyesYesMigrationProperties properties
  ) {
    return new MigrationAuditRepository(jdbcTemplate, properties);
  }

  @Bean
  @ConditionalOnMissingBean
  public MigrationEngine migrationEngine(
    EyesYesMigrationProperties properties,
    TablePlanner tablePlanner,
    RowReader rowReader,
    TargetWriter targetWriter,
    MigrationValidator validator,
    MigrationAuditRepository auditRepository,
    ChunkRetryExecutor retryExecutor,
    @Qualifier("eyesyesTargetTransactionTemplate") TransactionTemplate transactionTemplate
  ) {
    return new MigrationEngine(properties, tablePlanner, rowReader, targetWriter, validator,
      auditRepository, retryExecutor, transactionTemplate);
  }

  @Bean(name = "migrationJobExecutor")
  @ConditionalOnMissingBean(name = "migrationJobExecutor")
  public TaskExecutor migrationJobExecutor(EyesYesMigrationProperties properties) {
    int workers = Math.max(properties.getParallelism(), 1);
    ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
    executor.setCorePoolSize(workers);
    executor.setMaxPoolSize(workers);
    executor.setQueueCapacity(100);
    executor.setThreadNamePrefix("eyesyes-migration-");
    executor.initialize();
    return executor;
  }

  @Bean
  @ConditionalOnMissingBean
  public MigrationRunner migrationRunner(
    MigrationEngine engine,
    MigrationAuditRepository auditRepository,
    @Qualifier("migrationJobExecutor") TaskExecutor jobExecutor,
    EyesYesMigrationProperties properties
  ) {
    return new MigrationRunner(engine, auditRepository, jobExecutor, properties);
  }

  @Bean
  @ConditionalOnMissingBean
  @ConditionalOnProperty(prefix = "eyesyes.migration.bootstrap", name = "enabled", matchIfMissing = true)
  public MigrationAuditBootstrap migrationAuditBootstrap(MigrationAuditRepository repository) {
    return new MigrationAuditBootstrap(repository);
  }

  @Bean
  @ConditionalOnMissingBean
  @ConditionalOnProperty(prefix = "eyesyes.migration.run-on-startup", name = "enabled", havingValue = "true")
  public MigrationStartupListener migrationStartupListener(
    MigrationRunner runner,
    EyesYesMigrationProperties properties
  ) {
    return new MigrationStartupListener(runner, properties);
  }

  private DataSource discoverApplicationDataSource(ApplicationContext context) {
    String[] names = context.getBeanNamesForType(DataSource.class, false, false);
    List<String> candidates = new ArrayList<>();

    for (String name : names) {
      if ("oracleSourceDataSource".equals(name) || "eyesyesTargetDataSource".equals(name)) {
        continue;
      }

      candidates.add(name);
    }

    if (candidates.contains("dataSource")) {
      return context.getBean("dataSource", DataSource.class);
    }

    if (candidates.size() == 1) {
      return context.getBean(candidates.get(0), DataSource.class);
    }

    for (String candidate : candidates) {
      if (context.findAnnotationOnBean(candidate, Primary.class) != null) {
        return context.getBean(candidate, DataSource.class);
      }
    }

    return null;
  }

  private DataSource buildDataSource(String url, String username, String password, String driverClass) {
    DataSourceBuilder<?> builder = DataSourceBuilder.create()
      .url(url)
      .username(username)
      .password(password);

    if (driverClass != null && !driverClass.isBlank()) {
      builder.driverClassName(driverClass);
    }

    try {
      return builder.build();
    } catch (RuntimeException exception) {
      DriverManagerDataSource fallback = new DriverManagerDataSource();
      fallback.setUrl(url);
      fallback.setUsername(username);
      fallback.setPassword(password);

      if (driverClass != null && !driverClass.isBlank()) {
        fallback.setDriverClassName(driverClass);
      }

      return fallback;
    }
  }

  private void applyPoolSettings(DataSource dataSource, int maxPoolSize, int minIdle, long connectionTimeout) {
    try {
      Class<?> hikariType = Class.forName("com.zaxxer.hikari.HikariDataSource");

      if (!hikariType.isInstance(dataSource)) {
        return;
      }

      invoke(dataSource, "setMaximumPoolSize", int.class, Math.max(maxPoolSize, 1));
      invoke(dataSource, "setMinimumIdle", int.class, Math.max(minIdle, 0));
      invoke(dataSource, "setConnectionTimeout", long.class, Math.max(connectionTimeout, 250));
    } catch (ReflectiveOperationException ignored) {
      // A non-Hikari DataSource is used; pool settings are not applicable.
    }
  }

  private void invoke(Object target, String methodName, Class<?> type, Object value)
    throws ReflectiveOperationException {
    Method method = target.getClass().getMethod(methodName, type);
    method.invoke(target, value);
  }
}
