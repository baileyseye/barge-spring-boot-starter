package io.github.baileyseye.migration.config;

import io.github.baileyseye.migration.core.MigrationEngine;
import io.github.baileyseye.migration.core.exception.MigrationConfigurationException;
import io.github.baileyseye.migration.core.guard.OracleSourceGuard;
import io.github.baileyseye.migration.core.load.RangeTableLoader;
import io.github.baileyseye.migration.core.metadata.MetadataProvider;
import io.github.baileyseye.migration.core.metadata.OracleMetadataProvider;
import io.github.baileyseye.migration.core.plan.TablePlanner;
import io.github.baileyseye.migration.core.reader.OracleRowReader;
import io.github.baileyseye.migration.core.reader.RowReader;
import io.github.baileyseye.migration.core.retry.ChunkRetryExecutor;
import io.github.baileyseye.migration.core.script.SqlScriptRunner;
import io.github.baileyseye.migration.core.type.OracleToPostgresTypeMapper;
import io.github.baileyseye.migration.core.validate.CompositeMigrationValidator;
import io.github.baileyseye.migration.core.validate.MigrationValidator;
import io.github.baileyseye.migration.core.validate.TableChecksumReader;
import io.github.baileyseye.migration.core.validate.TableChecksumValidator;
import io.github.baileyseye.migration.core.validate.TableSequenceValidator;
import io.github.baileyseye.migration.core.validate.TableStatisticsReader;
import io.github.baileyseye.migration.core.validate.TableStatisticsValidator;
import io.github.baileyseye.migration.core.writer.CopyValueFormatter;
import io.github.baileyseye.migration.core.writer.PostgresTargetWriter;
import io.github.baileyseye.migration.core.writer.TargetWriter;
import io.github.baileyseye.migration.job.MigrationAuditRepository;
import io.github.baileyseye.migration.job.MigrationRunner;
import io.github.baileyseye.migration.metrics.MigrationMetrics;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ImportRuntimeHints;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.task.TaskExecutor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Main auto-configuration of the Barge Oracle migration starter.
 *
 * <p>Every internal bean is {@link ConditionalOnMissingBean}, so an application can replace any
 * part of the pipeline with its own {@code @Bean}.
 *
 * <p>Ordered after {@link DataSourceAutoConfiguration} so that the application's own
 * {@code spring.datasource} bean is registered before this starter's DataSources are created.
 * Otherwise the starter's target DataSource would satisfy Boot's
 * {@code @ConditionalOnMissingBean(DataSource.class)} and the application DataSource would never
 * exist, making {@code target.datasource-bean-name} discovery impossible.
 */
@AutoConfiguration(after = DataSourceAutoConfiguration.class)
@ConditionalOnClass(JdbcTemplate.class)
@ConditionalOnProperty(prefix = "barge.migration", name = "enabled", matchIfMissing = true)
@EnableConfigurationProperties(BargeMigrationProperties.class)
@ImportRuntimeHints(BargeMigrationRuntimeHints.class)
public class BargeMigrationAutoConfiguration {

  private static final Logger log = LoggerFactory.getLogger(BargeMigrationAutoConfiguration.class);
  private static final int JOB_QUEUE_CAPACITY = 100;

  /**
   * Oracle source DataSource. It is deliberately not {@code @Primary}.
  */
  @Bean(name = "oracleSourceDataSource")
  @ConditionalOnMissingBean(name = "oracleSourceDataSource")
  public DataSource oracleSourceDataSource(BargeMigrationProperties properties) {
    BargeMigrationProperties.Source source = properties.getSource();

    if (source.getUrl() == null || source.getUrl().isBlank()) {
      throw new MigrationConfigurationException(
        "barge.migration.source.url is required. Set it to an Oracle JDBC URL, for example "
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
    BargeMigrationProperties properties) {
    JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
    jdbcTemplate.setFetchSize(Math.max(properties.getFetchSize(), 1));

    return jdbcTemplate;
  }

  @Bean(name = "oracleSourceNamedParameterJdbcTemplate")
  @ConditionalOnMissingBean(name = "oracleSourceNamedParameterJdbcTemplate")
  public NamedParameterJdbcTemplate oracleSourceNamedParameterJdbcTemplate(
    @Qualifier("oracleSourceDataSource") DataSource dataSource) {
    return new NamedParameterJdbcTemplate(dataSource);
  }

  /**
   * PostgreSQL target DataSource. A dedicated DataSource is created when
   * {@code barge.migration.target.url} is set; otherwise the application's primary DataSource is
   * reused (or the bean named by {@code target.datasource-bean-name}).
  */
  @Bean(name = "bargeTargetDataSource")
  @ConditionalOnMissingBean(name = "bargeTargetDataSource")
  public DataSource bargeTargetDataSource(
      BargeMigrationProperties properties,
      ApplicationContext context) {
    BargeMigrationProperties.Target target = properties.getTarget();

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
          + "barge.migration.target.url, or set barge.migration.target.datasource-bean-name.");
    }

    return discovered;
  }

  @Bean(name = "bargeTargetJdbcTemplate")
  @ConditionalOnMissingBean(name = "bargeTargetJdbcTemplate")
  public JdbcTemplate bargeTargetJdbcTemplate(
    @Qualifier("bargeTargetDataSource") DataSource dataSource) {
    return new JdbcTemplate(dataSource);
  }

  @Bean(name = "bargeTargetNamedParameterJdbcTemplate")
  @ConditionalOnMissingBean(name = "bargeTargetNamedParameterJdbcTemplate")
  public NamedParameterJdbcTemplate bargeTargetNamedParameterJdbcTemplate(
    @Qualifier("bargeTargetDataSource") DataSource dataSource) {
    return new NamedParameterJdbcTemplate(dataSource);
  }

  @Bean(name = "bargeTargetTransactionManager")
  @ConditionalOnMissingBean(name = "bargeTargetTransactionManager")
  public PlatformTransactionManager bargeTargetTransactionManager(
    @Qualifier("bargeTargetDataSource") DataSource dataSource) {
    return new DataSourceTransactionManager(dataSource);
  }

  @Bean(name = "bargeTargetTransactionTemplate")
  @ConditionalOnMissingBean(name = "bargeTargetTransactionTemplate")
  public TransactionTemplate bargeTargetTransactionTemplate(
    @Qualifier("bargeTargetTransactionManager") PlatformTransactionManager transactionManager) {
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
    BargeMigrationProperties properties) {
    return new OracleMetadataProvider(dataSource, jdbcTemplate, properties);
  }

  @Bean
  @ConditionalOnMissingBean(RowReader.class)
  public RowReader oracleRowReader(
    @Qualifier("oracleSourceJdbcTemplate") JdbcTemplate jdbcTemplate,
    BargeMigrationProperties properties) {
    return new OracleRowReader(jdbcTemplate, properties);
  }

  @Bean
  @ConditionalOnMissingBean(TargetWriter.class)
  public TargetWriter postgresTargetWriter(
    @Qualifier("bargeTargetDataSource") DataSource dataSource,
    @Qualifier("bargeTargetJdbcTemplate") JdbcTemplate jdbcTemplate,
    BargeMigrationProperties properties,
    CopyValueFormatter formatter) {
    return new PostgresTargetWriter(dataSource, jdbcTemplate, properties, formatter);
  }

  @Bean
  @ConditionalOnMissingBean
  public TablePlanner tablePlanner(
    MetadataProvider metadataProvider,
    TargetWriter targetWriter,
    BargeMigrationProperties properties) {
    return new TablePlanner(metadataProvider, targetWriter, properties);
  }

  @Bean
  @ConditionalOnMissingBean(MigrationValidator.class)
  public MigrationValidator migrationValidator(
    @Qualifier("oracleSourceJdbcTemplate") JdbcTemplate sourceJdbcTemplate,
    @Qualifier("bargeTargetJdbcTemplate") JdbcTemplate targetJdbcTemplate,
    MetadataProvider metadataProvider,
    TargetWriter targetWriter,
    BargeMigrationProperties properties,
    CopyValueFormatter formatter) {
    List<MigrationValidator> validators = new ArrayList<>();
    validators.add(new TableStatisticsValidator(new TableStatisticsReader(
      sourceJdbcTemplate, targetJdbcTemplate, metadataProvider, targetWriter, properties)));

    if (properties.isValidateChecksums()) {
      validators.add(new TableChecksumValidator(new TableChecksumReader(
        sourceJdbcTemplate, targetJdbcTemplate, metadataProvider, targetWriter, properties, formatter)));
    }

    if (properties.isValidateSequences()) {
      validators.add(new TableSequenceValidator(targetWriter));
    }

    return new CompositeMigrationValidator(validators);
  }

  @Bean
  @ConditionalOnMissingBean
  public SqlScriptRunner sqlScriptRunner(
    @Qualifier("bargeTargetJdbcTemplate") JdbcTemplate jdbcTemplate,
    @Qualifier("bargeTargetTransactionTemplate") TransactionTemplate transactionTemplate,
    ResourceLoader resourceLoader) {
    return new SqlScriptRunner(jdbcTemplate, transactionTemplate, resourceLoader);
  }

  @Bean
  @ConditionalOnMissingBean
  public RangeTableLoader rangeTableLoader(BargeMigrationProperties properties) {
    return new RangeTableLoader(properties);
  }

  @Bean
  @ConditionalOnMissingBean
  public ChunkRetryExecutor chunkRetryExecutor(BargeMigrationProperties properties) {
    return new ChunkRetryExecutor(properties);
  }

  @Bean
  @ConditionalOnMissingBean
  public OracleSourceGuard oracleSourceGuard(
    @Qualifier("oracleSourceJdbcTemplate") JdbcTemplate jdbcTemplate,
    BargeMigrationProperties properties) {
    return new OracleSourceGuard(jdbcTemplate, properties);
  }

  @Bean
  @ConditionalOnMissingBean
  public MigrationAuditRepository migrationAuditRepository(
    @Qualifier("bargeTargetJdbcTemplate") JdbcTemplate jdbcTemplate,
    BargeMigrationProperties properties) {
    return new MigrationAuditRepository(jdbcTemplate, properties);
  }

  @Bean
  @ConditionalOnMissingBean
  public MigrationEngine migrationEngine(
    BargeMigrationProperties properties,
    TablePlanner tablePlanner,
    RowReader rowReader,
    TargetWriter targetWriter,
    MigrationValidator validator,
    MigrationAuditRepository auditRepository,
    ChunkRetryExecutor retryExecutor,
    @Qualifier("bargeTargetTransactionTemplate") TransactionTemplate transactionTemplate,
    OracleSourceGuard sourceGuard,
    SqlScriptRunner sqlScriptRunner,
    RangeTableLoader rangeTableLoader) {
    return new MigrationEngine(properties, tablePlanner, rowReader, targetWriter, validator,
      auditRepository, retryExecutor, transactionTemplate, sourceGuard, sqlScriptRunner,
      rangeTableLoader);
  }

  @Bean(name = "migrationJobExecutor")
  @ConditionalOnMissingBean(name = "migrationJobExecutor")
  public TaskExecutor migrationJobExecutor(BargeMigrationProperties properties) {
    int workers = Math.max(properties.getParallelism(), 1);
    ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
    executor.setCorePoolSize(workers);
    executor.setMaxPoolSize(workers);
    executor.setQueueCapacity(JOB_QUEUE_CAPACITY);
    executor.setThreadNamePrefix("barge-migration-");
    executor.setWaitForTasksToCompleteOnShutdown(true);
    executor.setAwaitTerminationSeconds(Math.max(properties.getShutdownTimeoutSeconds(), 0));
    executor.initialize();

    return executor;
  }

  @Bean
  @ConditionalOnMissingBean
  public MigrationRunner migrationRunner(
    MigrationEngine engine,
    MigrationAuditRepository auditRepository,
    @Qualifier("migrationJobExecutor") TaskExecutor jobExecutor,
    ObjectProvider<MigrationMetrics> metricsProvider) {
    return new MigrationRunner(engine, auditRepository, jobExecutor,
      metricsProvider.getIfAvailable(MigrationMetrics::noop));
  }

  @Bean
  @ConditionalOnMissingBean
  @ConditionalOnProperty(prefix = "barge.migration.bootstrap", name = "enabled", matchIfMissing = true)
  public MigrationAuditBootstrap migrationAuditBootstrap(
    MigrationAuditRepository repository,
    BargeMigrationProperties properties) {
    return new MigrationAuditBootstrap(repository, properties);
  }

  @Bean
  @ConditionalOnMissingBean
  @ConditionalOnProperty(prefix = "barge.migration.run-on-startup", name = "enabled", havingValue = "true")
  public MigrationStartupListener migrationStartupListener(
    MigrationRunner runner,
    BargeMigrationProperties properties) {
    return new MigrationStartupListener(runner, properties);
  }

  private DataSource discoverApplicationDataSource(ApplicationContext context) {
    String[] names = context.getBeanNamesForType(DataSource.class, false, false);
    List<String> candidates = new ArrayList<>();

    for (String name : names) {
      if ("oracleSourceDataSource".equals(name) || "bargeTargetDataSource".equals(name)) {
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
      log.warn("Unable to create a pooled DataSource; falling back to DriverManagerDataSource. "
        + "Every chunk will open a new physical connection. Add a connection pool such as "
        + "HikariCP (spring-boot-starter-jdbc) or set an explicit datasource-bean-name.", exception);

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
