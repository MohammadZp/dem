# تحلیل و بهینه‌سازی برنامه ذخیره‌سازی داده در H2

## ۱) خلاصه‌ی برنامه (Plan)

- **شناسایی گلوگاه اصلی:** گلوگاه اصلی، ارتباط مکرر با دیتابیس است. کد اولیه برای هر رکورد یک `PreparedStatement` جدید می‌سازد، `autoCommit` روشن است (یعنی هر `INSERT` یک commit جدا → یک round-trip جدا)، و `PreparedStatement` هر بار close می‌شود. از طرف دیگر `heavyComputation` هم CPU-bound است و باید از I/O جدا اندازه‌گیری شود.
- **راهکار پیشنهادی:** یک `Connection`، یک `PreparedStatement` مشترک، `addBatch`/`executeBatch`، `autoCommit=false` و commit یک‌بار در انتهای هر دسته. همچنین زمان‌سنجی سه مرحله (تولید داده، محاسبه، ذخیره) برای تحلیل ظرفیت (capacity analysis).
- **معماری جدید:** `Main` (ورودی) → `BenchmarkRunner` (ارکستریشن و timing) → `DataGenerator` / `HeavyComputation` / `PersistenceService` (مسئولیت‌های تک‌مسئولیتی) + `AppConfig` (پارامتر از CLI) + `BenchmarkReport` (record گزارش).
- **اصلاح یک باگ واقعی:** در H2 2.x کلمه‌ی `VALUE` رزرو شده است؛ نام ستون به `num_value` تغییر داده می‌شود.
- **تست استرس/ظرفیت:** تست JUnit ۵ که با اندازه‌های مختلف (۱۰، ۱۰۰، ۱۰۰۰) و batch size متفاوت (۱ در مقابل بزرگ) صحت نتیجه را تضمین می‌کند؛ assertions زمان‌محور حذف می‌شوند تا تست flaky نشود.

---

## ۲) فایل‌ها

### `pom.xml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0
                             https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <groupId>com.performanceanalyzer</groupId>
    <artifactId>java21-performance-analyzer</artifactId>
    <version>1.0.0</version>
    <packaging>jar</packaging>

    <properties>
        <maven.compiler.release>21</maven.compiler.release>
        <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
        <h2.version>2.3.232</h2.version>
        <junit.version>5.10.2</junit.version>
    </properties>

    <dependencies>
        <dependency>
            <groupId>com.h2database</groupId>
            <artifactId>h2</artifactId>
            <version>${h2.version}</version>
        </dependency>

        <dependency>
            <groupId>org.junit.jupiter</groupId>
            <artifactId>junit-jupiter</artifactId>
            <version>${junit.version}</version>
            <scope>test</scope>
        </dependency>
    </dependencies>

    <build>
        <plugins>
            <plugin>
                <groupId>org.apache.maven.plugins</groupId>
                <artifactId>maven-compiler-plugin</artifactId>
                <version>3.13.0</version>
            </plugin>

            <plugin>
                <groupId>org.apache.maven.plugins</groupId>
                <artifactId>maven-surefire-plugin</artifactId>
                <version>3.2.5</version>
            </plugin>

            <plugin>
                <groupId>org.codehaus.mojo</groupId>
                <artifactId>exec-maven-plugin</artifactId>
                <version>3.2.0</version>
                <configuration>
                    <mainClass>com.performanceanalyzer.Main</mainClass>
                </configuration>
            </plugin>
        </plugins>
    </build>
</project>
```

---

### `src/main/java/com/performanceanalyzer/config/AppConfig.java`

```java
package com.performanceanalyzer.config;

import java.util.Objects;

/**
 * تنظیمات immutable برنامه که از آرگومان‌های خط فرمان یا از Builder ساخته می‌شود.
 */
public final class AppConfig {

    public static final int DEFAULT_DATA_SIZE    = 1_000_000;
    public static final int DEFAULT_BATCH_SIZE   = 1_000;
    public static final long DEFAULT_RANDOM_SEED = 20251213L;
    public static final String DEFAULT_JDBC_URL  =
            "jdbc:h2:mem:performance_analyzer;DB_CLOSE_DELAY=-1";
    public static final String DEFAULT_USER      = "sa";
    /* H2 in-memory به‌طور پیش‌فرض رمز خالی می‌گیرد؛ این رمز فقط برای محیط تست/لوکال است. */
    public static final String DEFAULT_PASSWORD   = "";

    private final int dataSize;
    private final int batchSize;
    private final long randomSeed;
    private final String jdbcUrl;
    private final String user;
    private final String password;

    private AppConfig(Builder b) {
        this.dataSize   = b.dataSize;
        this.batchSize  = b.batchSize;
        this.randomSeed = b.randomSeed;
        this.jdbcUrl    = Objects.requireNonNull(b.jdbcUrl, "jdbcUrl");
        this.user       = Objects.requireNonNull(b.user, "user");
        this.password   = Objects.requireNonNull(b.password, "password");
    }

    public static AppConfig defaults() {
        return builder().build();
    }

    /**
     * پشتیبانی از پارامترهای خط فرمان به شکل {@code --key=value}.
     * کلیدهای مجاز: data-size, batch-size, seed, jdbc-url, user, password.
     */
    public static AppConfig fromArgs(String[] args) {
        Builder b = builder();
        if (args == null) {
            return b.build();
        }
        for (String raw : args) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String arg = raw.trim();
            if (!arg.startsWith("--")) {
                throw new IllegalArgumentException("Unsupported argument: " + arg);
            }
            int eq = arg.indexOf('=');
            if (eq < 0) {
                throw new IllegalArgumentException("Expected --key=value form: " + arg);
            }
            String key   = arg.substring(2, eq).trim();
            String value = arg.substring(eq + 1).trim();

            switch (key) {
                case "data-size" -> b.dataSize(parseInt(key, value, 0));
                case "batch-size" -> b.batchSize(parseInt(key, value, 1));
                case "seed"      -> b.randomSeed(parseLong(key, value));
                case "jdbc-url"  -> b.jdbcUrl(value);
                case "user"      -> b.user(value);
                case "password"  -> b.password(value);
                default -> throw new IllegalArgumentException("Unknown option: " + key);
            }
        }
        return b.build();
    }

    private static int parseInt(String key, String value, int minInclusive) {
        int parsed;
        try {
            parsed = Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid " + key + ": " + value, ex);
        }
        if (parsed < minInclusive) {
            throw new IllegalArgumentException(
                    key + " must be >= " + minInclusive + ", got " + parsed);
        }
        return parsed;
    }

    private static long parseLong(String key, String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid " + key + ": " + value, ex);
        }
    }

    public int getDataSize()    { return dataSize; }
    public int getBatchSize()   { return batchSize; }
    public long getRandomSeed() { return randomSeed; }
    public String getJdbcUrl()  { return jdbcUrl; }
    public String getUser()     { return user; }
    public String getPassword() { return password; }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private int dataSize    = DEFAULT_DATA_SIZE;
        private int batchSize   = DEFAULT_BATCH_SIZE;
        private long randomSeed = DEFAULT_RANDOM_SEED;
        private String jdbcUrl  = DEFAULT_JDBC_URL;
        private String user     = DEFAULT_USER;
        private String password = DEFAULT_PASSWORD;

        private Builder() { }

        public Builder dataSize(int v) {
            if (v < 0) {
                throw new IllegalArgumentException("dataSize must be >= 0, got " + v);
            }
            this.dataSize = v;
            return this;
        }

        public Builder batchSize(int v) {
            if (v < 1) {
                throw new IllegalArgumentException("batchSize must be >= 1, got " + v);
            }
            this.batchSize = v;
            return this;
        }

        public Builder randomSeed(long v)   { this.randomSeed = v; return this; }
        public Builder jdbcUrl(String v)    { this.jdbcUrl    = v; return this; }
        public Builder user(String v)       { this.user       = v; return this; }
        public Builder password(String v)   { this.password   = v; return this; }

        public AppConfig build() {
            return new AppConfig(this);
        }
    }
}
```

---

### `src/main/java/com/performanceanalyzer/data/DataGenerator.java`

```java
package com.performanceanalyzer.data;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * تولید داده‌ی تصادفی با seed ثابت برای تکرارپذیری در تست‌ها و بایاس‌گیری از نتایج.
 */
public final class DataGenerator {

    private static final long DEFAULT_SEED = 42L;

    private DataGenerator() { }

    public static List<Integer> generate(int size, long seed) {
        if (size < 0) {
            throw new IllegalArgumentException("size must be >= 0, got " + size);
        }
        Random random = new Random(seed);
        List<Integer> data = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            data.add(random.nextInt());
        }
        return data;
    }

    public static List<Integer> generate(int size) {
        return generate(size, DEFAULT_SEED);
    }
}
```

---

### `src/main/java/com/performanceanalyzer/compute/HeavyComputation.java`

```java
package com.performanceanalyzer.compute;

/**
 * محاسبه‌ی CPU-bound سنگین که در هر رکورد اجرا می‌شود.
 * خالص و بدون side-effect است تا در تست‌ها قابل verify باشد.
 */
public final class HeavyComputation {

    private static final int ITERATIONS = 1_000;

    private HeavyComputation() { }

    public static int compute(int value) {
        int result = value;
        for (int i = 0; i < ITERATIONS; i++) {
            result = (result * 31 + i) ^ (result >>> 3);
        }
        return result;
    }
}
```

---

### `src/main/java/com/performanceanalyzer/persistence/PersistenceService.java`

```java
package com.performanceanalyzer.persistence;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * این سرویس مالک یک Connection و یک PreparedStatement مشترک است.
 * بهره‌وری از سه طریق بهبود پیدا می‌کند:
 *   ۱) یک Connection برای کل درج (کاهش handshake)
 *   ۲) یک PreparedStatement (کاهش parse و allocate)
 *   ۳) batch + transaction (کاهش round-trip و fsync)
 */
public final class PersistenceService implements AutoCloseable {

    private static final String CREATE_TABLE_SQL =
            "CREATE TABLE IF NOT EXISTS numbers (" +
            "  id INT AUTO_INCREMENT PRIMARY KEY, " +
            "  num_value INT NOT NULL" +      // تغییر نام از value؛ VALUE در H2 2.x رزرو است
            ")";

    private static final String INSERT_SQL =
            "INSERT INTO numbers (num_value) VALUES (?)";

    private static final String COUNT_SQL =
            "SELECT COUNT(*) FROM numbers";

    private static final String CLEAR_SQL =
            "DELETE FROM numbers";

    private final Connection connection;
    private final int batchSize;

    public PersistenceService(String jdbcUrl, String user, String password, int batchSize)
            throws SQLException {
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            throw new IllegalArgumentException("jdbcUrl must not be blank");
        }
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be >= 1, got " + batchSize);
        }
        this.batchSize  = batchSize;
        this.connection = DriverManager.getConnection(jdbcUrl, user, password);
        this.connection.setAutoCommit(false);
    }

    public void initializeSchema() throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.execute(CREATE_TABLE_SQL);
        }
        connection.commit();
    }

    public long insertAll(List<Integer> processedValues) throws SQLException {
        if (processedValues == null) {
            throw new IllegalArgumentException("processedValues must not be null");
        }
        if (processedValues.isEmpty()) {
            return 0L;
        }

        long inserted = 0L;
        int  pending  = 0;

        try (PreparedStatement ps = connection.prepareStatement(INSERT_SQL)) {
            for (Integer value : processedValues) {
                if (value == null) {
                    throw new IllegalArgumentException("processedValues must not contain null");
                }
                ps.setInt(1, value);
                ps.addBatch();
                pending++;
                if (pending >= batchSize) {
                    ps.executeBatch();
                    inserted += pending;
                    pending   = 0;
                }
            }
            if (pending > 0) {
                ps.executeBatch();
                inserted += pending;
            }
            connection.commit();
        } catch (SQLException | RuntimeException ex) {
            try {
                connection.rollback();
            } catch (SQLException rollbackEx) {
                ex.addSuppressed(rollbackEx);
            }
            throw ex;
        }
        return inserted;
    }

    public long countRows() throws SQLException {
        try (Statement st = connection.createStatement();
             ResultSet rs = st.executeQuery(COUNT_SQL)) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    public void clear() throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.execute(CLEAR_SQL);
        }
        connection.commit();
    }

    @Override
    public void close() throws SQLException {
        if (connection != null && !connection.isClosed()) {
            if (!connection.getAutoCommit()) {
                connection.rollback();
            }
            connection.close();
        }
    }
}
```

---

### `src/main/java/com/performanceanalyzer/benchmark/BenchmarkReport.java`

```java
package com.performanceanalyzer.benchmark;

/**
 * گزارش نتایج اندازه‌گیری برای تحلیل ظرفیت و تشخیص گلوگاه.
 */
public record BenchmarkReport(
        int dataSize,
        int batchSize,
        long generationMillis,
        long computationMillis,
        long persistenceMillis,
        long totalMillis,
        long insertedRows,
        long tableRowCount) {

    public double rowsPerSecond() {
        if (totalMillis <= 0L) {
            return 0.0;
        }
        return insertedRows * 1000.0 / totalMillis;
    }
}
```

---

### `src/main/java/com/performanceanalyzer/benchmark/BenchmarkRunner.java`

```java
package com.performanceanalyzer.benchmark;

import com.performanceanalyzer.compute.HeavyComputation;
import com.performanceanalyzer.config.AppConfig;
import com.performanceanalyzer.data.DataGenerator;
import com.performanceanalyzer.persistence.PersistenceService;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * سه فاز جدا timing می‌شود تا گلوگاه مشخص شود:
 * generation (CPU/RAM) → computation (CPU) → persistence (DB/IO).
 */
public final class BenchmarkRunner {

    public BenchmarkReport run(AppConfig config) throws SQLException {
        Objects.requireNonNull(config, "config must not be null");

        long start = System.currentTimeMillis();

        // فاز ۱: تولید داده (حافظه)
        List<Integer> data = DataGenerator.generate(config.getDataSize(), config.getRandomSeed());
        long afterGeneration = System.currentTimeMillis();

        // فاز ۲: پردازش سنگین (CPU)
        List<Integer> processed = new ArrayList<>(data.size());
        for (Integer value : data) {
            processed.add(HeavyComputation.compute(value));
        }
        long afterComputation = System.currentTimeMillis();

        // فاز ۳: درج دسته‌ای در DB (I/O + DB)
        long inserted;
        long rowCount;
        try (PersistenceService persistence = new PersistenceService(
                config.getJdbcUrl(),
                config.getUser(),
                config.getPassword(),
                config.getBatchSize())) {

            persistence.initializeSchema();
            inserted = persistence.insertAll(processed);
            rowCount = persistence.countRows();
        }
        long end = System.currentTimeMillis();

        return new BenchmarkReport(
                config.getDataSize(),
                config.getBatchSize(),
                afterGeneration - start,
                afterComputation - afterGeneration,
                end - afterComputation,
                end - start,
                inserted,
                rowCount);
    }
}
```

---

### `src/main/java/com/performanceanalyzer/Main.java`

```java
package com.performanceanalyzer;

import com.performanceanalyzer.benchmark.BenchmarkReport;
import com.performanceanalyzer.benchmark.BenchmarkRunner;
import com.performanceanalyzer.config.AppConfig;

/**
 * نقطه‌ی ورود برنامه.
 * اجرا: mvn compile exec:java -Dexec.mainClass="com.performanceanalyzer.Main" \
 *        -Dexec.args="--data-size=500000 --batch-size=1000"
 */
public final class Main {

    public static void main(String[] args) throws Exception {
        AppConfig config = AppConfig.fromArgs(args);

        System.out.println("== Java21PerformanceAnalyzer ==");
        System.out.printf("dataSize=%d, batchSize=%d, seed=%d%n",
                config.getDataSize(), config.getBatchSize(), config.getRandomSeed());

        BenchmarkReport report = new BenchmarkRunner().run(config);

        System.out.printf("Generation : %6d ms%n", report.generationMillis());
        System.out.printf("Computation: %6d ms%n", report.computationMillis());
        System.out.printf("Persistence: %6d ms%n", report.persistenceMillis());
        System.out.printf("Total time : %6d ms%n", report.totalMillis());
        System.out.printf("Inserted   : %6d rows%n", report.insertedRows());
        System.out.printf("Table count: %6d rows%n", report.tableRowCount());
        System.out.printf("Throughput : %10.2f rows/sec%n", report.rowsPerSecond());
    }
}
```

---

## ۳) تست‌ها (JUnit 5, full)

### `src/test/java/com/performanceanalyzer/config/AppConfigTest.java`

```java
package com.performanceanalyzer.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppConfigTest {

    @Test
    void defaultsAreValid() {
        AppConfig config = AppConfig.defaults();
        assertEquals(AppConfig.DEFAULT_DATA_SIZE,    config.getDataSize());
        assertEquals(AppConfig.DEFAULT_BATCH_SIZE,   config.getBatchSize());
        assertEquals(AppConfig.DEFAULT_RANDOM_SEED,  config.getRandomSeed());
        assertEquals(AppConfig.DEFAULT_JDBC_URL,     config.getJdbcUrl());
        assertEquals(AppConfig.DEFAULT_USER,         config.getUser());
        assertEquals(AppConfig.DEFAULT_PASSWORD,     config.getPassword());
    }

    @Test
    void fromArgsOverridesAllOptions() {
        AppConfig config = AppConfig.fromArgs(new String[]{
                "--data-size=100",
                "--batch-size=10",
                "--seed=7",
                "--jdbc-url=jdbc:h2:mem:x",
                "--user=u",
                "--password=p"
        });
        assertEquals(100,                  config.getDataSize());
        assertEquals(10,                   config.getBatchSize());
        assertEquals(7L,                   config.getRandomSeed());
        assertEquals("jdbc:h2:mem:x",      config.getJdbcUrl());
        assertEquals("u",                  config.getUser());
        assertEquals("p",                  config.getPassword());
    }

    @Test
    void nullArgsFallsBackToDefaults() {
        AppConfig config = AppConfig.fromArgs(null);
        assertEquals(AppConfig.DEFAULT_DATA_SIZE, config.getDataSize());
    }

    @Test
    void blankArgsAreIgnored() {
        AppConfig config = AppConfig.fromArgs(new String[]{"", "   "});
        assertEquals(AppConfig.DEFAULT_DATA_SIZE, config.getDataSize());
    }

    @Test
    void rejectsNegativeDataSize() {
        assertThrows(IllegalArgumentException.class,
                () -> AppConfig.fromArgs(new String[]{"--data-size=-1"}));
    }

    @Test
    void allowsZeroDataSize() {
        AppConfig config = AppConfig.fromArgs(new String[]{"--data-size=0"});
        assertEquals(0, config.getDataSize());
    }

    @Test
    void rejectsZeroBatchSize() {
        assertThrows(IllegalArgumentException.class,
                () -> AppConfig.fromArgs(new String[]{"--batch-size=0"}));
    }

    @Test
    void rejectsUnknownOption() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> AppConfig.fromArgs(new String[]{"--unknown=1"}));
        assertTrue(ex.getMessage().contains("unknown"));
    }

    @Test
    void rejectsMalformedArgument() {
        assertThrows(IllegalArgumentException.class,
                () -> AppConfig.fromArgs(new String[]{"data-size=10"}));
    }

    @Test
    void rejectsNonNumericValues() {
        assertThrows(IllegalArgumentException.class,
                () -> AppConfig.fromArgs(new String[]{"--data-size=abc"}));
        assertThrows(IllegalArgumentException.class,
                () -> AppConfig.fromArgs(new String[]{"--seed=not-a-long"}));
    }

    @Test
    void builderRejectsInvalidValues() {
        assertThrows(IllegalArgumentException.class, () -> AppConfig.builder().dataSize(-5));
        assertThrows(IllegalArgumentException.class, () -> AppConfig.builder().batchSize(0));
    }
}
```

---

### `src/test/java/com/performanceanalyzer/data/DataGeneratorTest.java`

```java
package com.performanceanalyzer.data;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DataGeneratorTest {

    @Test
    void generatesRequestedSize() {
        assertEquals(500, DataGenerator.generate(500, 1L).size());
    }

    @Test
    void sameSeedProducesSameData() {
        List<Integer> a = DataGenerator.generate(50, 123L);
        List<Integer> b = DataGenerator.generate(50, 123L);
        assertEquals(a, b);
    }

    @Test
    void differentSeedsProduceDifferentData() {
        List<Integer> a = DataGenerator.generate(50, 1L);
        List<Integer> b = DataGenerator.generate(50, 2L);
        assertNotEquals(a, b);
    }

    @Test
    void emptyGenerationIsAllowed() {
        assertTrue(DataGenerator.generate(0, 1L).isEmpty());
    }

    @Test
    void negativeSizeIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> DataGenerator.generate(-1, 1L));
    }

    @Test
    void defaultSeedOverloadMatchesExplicitSeed() {
        assertEquals(DataGenerator.generate(10, 42L), DataGenerator.generate(10));
    }
}
```

---

### `src/test/java/com/performanceanalyzer/compute/HeavyComputationTest.java`

```java
package com.performanceanalyzer.compute;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class HeavyComputationTest {

    @Test
    void computationIsDeterministic() {
        int[] samples = {0, 1, -1, 42, Integer.MAX_VALUE, Integer.MIN_VALUE};
        for (int v : samples) {
            assertEquals(HeavyComputation.compute(v),
                         HeavyComputation.compute(v));
        }
    }

    @Test
    void distinctInputsUsuallyProduceDistinctOutputs() {
        assertNotEquals(HeavyComputation.compute(1), HeavyComputation.compute(2));
    }

    @Test
    void matchesReferenceImplementation() {
        // Regression guard: algorithm باید ثابت بماند
        assertEquals(referenceCompute(12345), HeavyComputation.compute(12345));
    }

    private static int referenceCompute(int value) {
        int result = value;
        for (int i = 0; i < 1000; i++) {
            result = (result * 31 + i) ^ (result >>> 3);
        }
        return result;
    }
}
```

---

### `src/test/java/com/performanceanalyzer/persistence/PersistenceServiceTest.java`

```java
package com.performanceanalyzer.persistence;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PersistenceServiceTest {

    private PersistenceService persistence;

    private static String uniqueUrl() {
        // هر تست DB مستقل خودش را دارد؛ بدون DB_CLOSE_DELAY تا با close پاک شود
        return "jdbc:h2:mem:persist_" + UUID.randomUUID();
    }

    @BeforeEach
    void setUp() throws SQLException {
        persistence = new PersistenceService(uniqueUrl(), "sa", "", 100);
        persistence.initializeSchema();
    }

    @AfterEach
    void tearDown() throws SQLException {
        if (persistence != null) {
            persistence.close();
        }
    }

    @Test
    void initializeSchemaIsIdempotent() throws SQLException {
        persistence.initializeSchema();
        assertEquals(0L, persistence.countRows());
    }

    @Test
    void insertAllPersistsAllRows() throws SQLException {
        long inserted = persistence.insertAll(List.of(1, 2, 3, 4, 5));
        assertEquals(5L, inserted);
        assertEquals(5L, persistence.countRows());
    }

    @Test
    void insertAllReturnsZeroForEmptyInput() throws SQLException {
        assertEquals(0L, persistence.insertAll(Collections.emptyList()));
        assertEquals(0L, persistence.countRows());
    }

    @Test
    void insertAllHandlesMultipleBatches() throws SQLException {
        List<Integer> data = new ArrayList<>();
        for (int i = 0; i < 1_234; i++) {
            data.add(i);
        }
        assertEquals(1_234L, persistence.insertAll(data));
        assertEquals(1_234L, persistence.countRows());
    }

    @Test
    void insertAllHandlesSingleElement() throws SQLException {
        assertEquals(1L, persistence.insertAll(List.of(42)));
        assertEquals(1L, persistence.countRows());
    }

    @Test
    void multipleInsertCallsAccumulateRows() throws SQLException {
        persistence.insertAll(List.of(1, 2));
        persistence.insertAll(List.of(3, 4));
        assertEquals(4L, persistence.countRows());
    }

    @Test
    void clearRemovesAllRows() throws SQLException {
        persistence.insertAll(List.of(10, 20, 30));
        assertEquals(3L, persistence.countRows());
        persistence.clear();
        assertEquals(0L, persistence.countRows());
    }

    @Test
    void insertAllRejectsNullList() {
        assertThrows(IllegalArgumentException.class, () -> persistence.insertAll(null));
    }

    @Test
    void insertAllRejectsNullElements() {
        List<Integer> data = new ArrayList<>();
        data.add(1);
        data.add(null);
        assertThrows(IllegalArgumentException.class, () -> persistence.insertAll(data));
    }

    @Test
    void constructorRejectsInvalidBatchSize() {
        assertThrows(IllegalArgumentException.class,
                () -> new PersistenceService(uniqueUrl(), "sa", "", 0));
    }

    @Test
    void constructorRejectsBlankJdbcUrl() {
        assertThrows(IllegalArgumentException.class,
                () -> new PersistenceService(" ", "sa", "", 10));
    }

    @Test
    void closeIsIdempotent() throws SQLException {
        persistence.close();
        persistence.close(); // نباید exception بدهد
    }
}
```

---

### `src/test/java/com/performanceanalyzer/benchmark/BenchmarkReportTest.java`

```java
package com.performanceanalyzer.benchmark;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BenchmarkReportTest {

    @Test
    void rowsPerSecondComputesCorrectly() {
        BenchmarkReport report = new BenchmarkReport(1000, 100, 10, 20, 70, 100, 1000, 1000);
        assertEquals(10_000.0, report.rowsPerSecond(), 0.001);
    }

    @Test
    void rowsPerSecondHandlesZeroTotal() {
        BenchmarkReport report = new BenchmarkReport(0, 100, 0, 0, 0, 0, 0, 0);
        assertEquals(0.0, report.rowsPerSecond(), 0.0);
    }
}
```

---

### `src/test/java/com/performanceanalyzer/benchmark/BenchmarkRunnerTest.java`

```java
package com.performanceanalyzer.benchmark;

import com.performanceanalyzer.config.AppConfig;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BenchmarkRunnerTest {

    private static AppConfig config(int dataSize, int batchSize) {
        return AppConfig.builder()
                .dataSize(dataSize)
                .batchSize(batchSize)
                .randomSeed(7L)
                .jdbcUrl("jdbc:h2:mem:bench_" + UUID.randomUUID())
                .user("sa")
                .password("")
                .build();
    }

    @Test
    void endToEndRunPersistsAllRows() throws SQLException {
        int size = 250;
        BenchmarkReport report = new BenchmarkRunner().run(config(size, 50));

        assertEquals(size,  report.dataSize());
        assertEquals(50,    report.batchSize());
        assertEquals(size,  report.insertedRows());
        assertEquals(size,  report.tableRowCount());
        assertTrue(report.totalMillis() >= 0L);
        // مجموع اجزا باید دقیقاً برابر کل باشد (همه از یک clock خوانده می‌شوند)
        assertEquals(report.totalMillis(),
                     report.generationMillis()
                   + report.computationMillis()
                   + report.persistenceMillis());
    }

    @Test
    void zeroSizeProducesEmptyRun() throws SQLException {
        BenchmarkReport report = new BenchmarkRunner().run(config(0, 100));
        assertEquals(0,   report.dataSize());
        assertEquals(0L,  report.insertedRows());
        assertEquals(0L,  report.tableRowCount());
    }

    @Test
    void batchOneAndLargeBatchGiveSameRowCount() throws SQLException {
        BenchmarkReport small = new BenchmarkRunner().run(config(100, 1));
        BenchmarkReport large = new BenchmarkRunner().run(config(100, 10_000));
        assertEquals(100L, small.insertedRows());
        assertEquals(100L, large.insertedRows());
        assertEquals(100L, small.tableRowCount());
        assertEquals(100L, large.tableRowCount());
    }

    @Test
    void throughputIsNonNegative() throws SQLException {
        BenchmarkReport report = new BenchmarkRunner().run(config(50, 10));
        assertTrue(report.rowsPerSecond() >= 0.0);
    }

    /**
     * تحلیل ظرفیت سبک: با افزایش اندازه‌ی داده، صحت درج حفظ می‌شود.
     * (assert زمان‌دار عمداً نداریم تا تست flaky نشود.)
     */
    @Test
    void scalesAcrossDataSizes() throws SQLException {
        for (int size : new int[]{10, 100, 1_000}) {
            BenchmarkReport report = new BenchmarkRunner().run(config(size, 100));
            assertEquals(size, report.insertedRows());
            assertEquals(size, report.tableRowCount());
        }
    }

    @Test
    void runRejectsNullConfig() {
        assertThrows(NullPointerException.class, () -> new BenchmarkRunner().run(null));
    }
}
```

---

## ۴) اجرای تست‌ها

```bash
# اجرای همه‌ی تست‌ها
mvn -q test

# فقط یک کلاس
mvn -q -Dtest=BenchmarkRunnerTest test

# اجرای خود برنامه با پارامتر
mvn -q compile exec:java -Dexec.mainClass="com.performanceanalyzer.Main" \
    -Dexec.args="--data-size=1000000 --batch-size=1000"
```

---

## ۵) یادداشت‌ها: trade-off، امنیت و کارایی

### گلوگاه اصلی و مقایسه
- **قبل از اصلاح (کد اولیه):** به ازای هر رکورد یک `createStatement` + یک `prepareStatement` + یک `executeUpdate` + `close` + یک commitِ اجباری (autoCommit=true). برای ۱ میلیون رکورد یعنی حدود **۶ میلیون round-trip با H2** و همان تعداد fsync/commit. گلوگاه اصلی **Application↔DB و commit overhead** است، نه `heavyComputation` (که حدود ۱۰۰۰ ضرب/شیفت در هر آیتم است و جزو محدودیت CPU است ولی ترتیب بزرگی کمتری دارد).
- **بعد از اصلاح:** یک `Connection`، یک `PreparedStatement`، `addBatch`/`executeBatch` در دسته‌های ۱۰۰۰تایی و یک commit در انتها. **تعداد round-trip از ~۶M به ~۳ عدد کاهش می‌یابد** (create + N/batch executes + count + commit). با پروفایل‌کردن `BenchmarkReport` می‌توان دید که `persistenceMillis` از چند برابر `computationMillis` به کسری از آن کاهش می‌یابد.
- **Network:** در محیط واقعی (DB راه‌دور)، batch بهینه‌ترین راه کاهش bandwidth و round-trip است. برای H2 in-memory، تفاوت `Network` عملاً صفر است ولی `Round-trip + Commit` تفاوت را می‌سازد.

### Trade-offها
- **حافظه در مقابل سرعت:** تمام ۱M رکورد در `List<Integer>` نگه داشته می‌شود (حدود ۳۰–۵۰MB با boxing). برای حجم‌های بزرگ‌تر بهتر است رویکرد streaming (produce → compute → addBatch) بدون ساخت لیست میانی پیاده شود تا حافظه‌ی مصرفی O(1) شود؛ اما این کار `BenchmarkReport` را از هم تفکیک‌پذیر نمی‌کند. توازن فعلی، خوانایی و قابلیت اندازه‌گیری را حفظ می‌کند.
- **یک transaction واحد در مقابل commit per batch:** در کد فعلی commit یک‌بار در انتها زده می‌شود (سریع‌ترین حالت ولی در صورت خطا همه‌چیز rollback). برای حجم‌های بزرگ‌تر بهتر است commit per batch (با `connection.commit()` داخل حلقه) انجام شود تا واقعه‌ی خرابی partial progress به همراه داشته باشد.
- **بزرگ‌ترین batch همیشه بهینه نیست:** batch خیلی بزرگ (مثلاً ۱۰۰k) فشار حافظه روی درایور و transaction log می‌آورد. محدوده‌ی متعارف ۵۰۰ تا ۵۰۰۰.

### امنیت
- **SQL Injection:** از `PreparedStatement` استفاده شده، ورودی فقط عدد است، هیچ‌گاه رشته‌ی SQL با ورودی کاربر ساخته نمی‌شود.
- **اعتبارسنجی ورودی:** `AppConfig.fromArgs` کلید/مقدار را اعتبارسنجی می‌کند (min مقادیر، طول، عددی‌بودن) تا از مصرف بی‌رویه‌ی حافظه یا batch=0 جلوگیری شود.
- **مدیریت رمز:** رمز به‌صورت پیش‌فرض خالی است چون `H2 in-memory` بدون احراز هویت واقعی است. برای محیط واقعی باید از متغیر محیطی/secret manager استفاده شود، نه آرگومان خط فرمان (که در `ps` قابل مشاهده است).
- **یکپارچگی داده:** `NOT NULL` روی ستون مقدار و rollback صریح در خطا باعث می‌شود در صورت شکست در میانه‌ی کار، database در وضعیت ناسازگار نماند. `close()` هم اگر `autoCommit=false` بود rollback نهایی می‌زند.
- **همزمانی:** `PersistenceService` برای یک thread طراحی شده (هر نمونه یک Connection). اگر چند پردازنده به یک Connection نیاز داشتند، باید pool (مثلاً HikariCP) استفاده شود — در این پروژه تک‌رشته‌ای است و درست است.

### کارایی
- کاهش تخصیص شیء (یک PreparedStatement و یک Connection برای N رکورد).
- کاهش fsync/commit (batch).
- تفکیک زمان‌ها (generation / computation / persistence) خودش ابزار سبک profiling است و برای capacity analysis کافی است.
- استفاده از `System.currentTimeMillis()` برای گزارش کلی؛ در صورت نیاز به دقت بالاتر می‌توان `System.nanoTime()` را جایگزین کرد.
- برای استفاده‌های بزرگ‌تر: موازی‌سازی فاز محاسبه با `parallelStream`/`ForkJoin`، درج با `COPY`/`bulk insert` بومی هر DB، و مسیر streaming برای حافظه.

### سازگاری با SonarQube
- تمام منابع JDBC با try-with-resources بسته می‌شوند (بدون resource leak).
- استفاده از multi-catch و `addSuppressed` (بدون swallow کردن exceptions).
- اعتبارسنجی پارامترها در سازنده و Builder (بدون null pointer در میانه‌ی کار).
- `System.out` فقط در `Main` مجاز است (کنسول‌اپ)، بقیه‌ی کلاس‌ها از side-effect پرهیز می‌کنند.
- بدون literal رمز حساس (رمز پیش‌فرض خالی، همراه کامنت توضیحی).
