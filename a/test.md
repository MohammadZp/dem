نقشه کوتاه:  
- رمزگذاری با `AES/GCM/NoPadding` و کلید مستقل برای هر `DataClassification` پیاده‌سازی می‌شود.  
- `TransactionService` فقط `EncryptedTransaction` را ذخیره می‌کند و رمزگشایی را بعد از بررسی `DataClassificationPolicy` انجام می‌دهد.  
- `AccessAuditService` لاگ تغییرناپذیر با زمان، کاربر، نقش، شناسه تراکنش و عملیات ثبت می‌کند.  
- سیاست دسترسی پیش‌فرض و قابل تنظیم برای نقش‌ها و سطوح طبقه‌بندی اضافه می‌شود.  
- تست‌های JUnit 5 برای رمزنگاری، سیاست دسترسی، لاگ و جریان ذخیره/بازیابی ارائه می‌شود.  

## فایل‌ها

### `pom.xml`

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <groupId>com.example</groupId>
    <artifactId>TransactionPrivacySystem</artifactId>
    <version>1.0.0</version>

    <properties>
        <maven.compiler.release>21</maven.compiler.release>
        <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
        <junit.version>5.11.3</junit.version>
    </properties>

    <dependencies>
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
                <version>3.5.2</version>
            </plugin>
        </plugins>
    </build>
</project>
```

### `src/main/java/com/example/TransactionPrivacySystem/Role.java`

```java
package com.example.TransactionPrivacySystem;

public enum Role {
    ADMIN,
    EMPLOYEE,
    AUDITOR
}
```

### `src/main/java/com/example/TransactionPrivacySystem/DataClassification.java`

```java
package com.example.TransactionPrivacySystem;

public enum DataClassification {
    LOW,
    MEDIUM,
    HIGH
}
```

### `src/main/java/com/example/TransactionPrivacySystem/User.java`

```java
package com.example.TransactionPrivacySystem;

import java.util.Objects;

public final class User {
    private final String username;
    private final Role role;

    public User(String username, Role role) {
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("username must not be blank");
        }
        this.username = username;
        this.role = Objects.requireNonNull(role, "role");
    }

    public String getUsername() {
        return username;
    }

    public Role getRole() {
        return role;
    }
}
```

### `src/main/java/com/example/TransactionPrivacySystem/Transaction.java`

```java
package com.example.TransactionPrivacySystem;

import java.util.Objects;

public final class Transaction {
    private final String id;
    private final String data;
    private final DataClassification classification;

    public Transaction(String id, String data, DataClassification classification) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
        }
        this.id = id;
        this.data = Objects.requireNonNull(data, "data");
        this.classification = Objects.requireNonNull(classification, "classification");
    }

    public String getId() {
        return id;
    }

    public String getData() {
        return data;
    }

    public DataClassification getClassification() {
        return classification;
    }
}
```

### `src/main/java/com/example/TransactionPrivacySystem/EncryptedTransaction.java`

```java
package com.example.TransactionPrivacySystem;

import java.util.Objects;

public final class EncryptedTransaction {
    private final String id;
    private final String encryptedData;
    private final DataClassification classification;

    public EncryptedTransaction(String id, String encryptedData, DataClassification classification) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
        }
        this.id = id;
        this.encryptedData = Objects.requireNonNull(encryptedData, "encryptedData");
        this.classification = Objects.requireNonNull(classification, "classification");
    }

    public String getId() {
        return id;
    }

    public String getEncryptedData() {
        return encryptedData;
    }

    public DataClassification getClassification() {
        return classification;
    }
}
```

### `src/main/java/com/example/TransactionPrivacySystem/KeyProvider.java`

```java
package com.example.TransactionPrivacySystem;

import javax.crypto.SecretKey;

public interface KeyProvider {
    SecretKey keyFor(DataClassification classification);
}
```

### `src/main/java/com/example/TransactionPrivacySystem/EnvironmentKeyProvider.java`

```java
package com.example.TransactionPrivacySystem;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

public final class EnvironmentKeyProvider implements KeyProvider {

    private static final int GENERATED_KEY_BYTES = 32;
    private static final String KEY_ALGORITHM = "AES";
    private static final String ENV_PREFIX = "TX_PRIVACY_AES_KEY_";

    private final Map<DataClassification, SecretKey> keys;

    public EnvironmentKeyProvider(Map<DataClassification, SecretKey> keys) {
        Objects.requireNonNull(keys, "keys");

        EnumMap<DataClassification, SecretKey> copy = new EnumMap<>(DataClassification.class);
        for (DataClassification classification : DataClassification.values()) {
            SecretKey key = keys.get(classification);
            if (key == null || !KEY_ALGORITHM.equalsIgnoreCase(key.getAlgorithm())) {
                throw new IllegalArgumentException(
                        "Missing or invalid AES key for classification " + classification
                );
            }
            copy.put(classification, key);
        }

        this.keys = Collections.unmodifiableMap(copy);
    }

    public static EnvironmentKeyProvider fromEnvironmentOrRandom() {
        SecureRandom secureRandom = new SecureRandom();
        EnumMap<DataClassification, SecretKey> generated = new EnumMap<>(DataClassification.class);

        for (DataClassification classification : DataClassification.values()) {
            String configured = System.getenv(environmentVariableName(classification));
            if (configured == null || configured.isBlank()) {
                byte[] keyBytes = new byte[GENERATED_KEY_BYTES];
                secureRandom.nextBytes(keyBytes);
                generated.put(classification, new SecretKeySpec(keyBytes, KEY_ALGORITHM));
            } else {
                generated.put(classification, decodeKey(configured, classification));
            }
        }

        return new EnvironmentKeyProvider(generated);
    }

    @Override
    public SecretKey keyFor(DataClassification classification) {
        Objects.requireNonNull(classification, "classification");
        return keys.get(classification);
    }

    private static String environmentVariableName(DataClassification classification) {
        return ENV_PREFIX + classification.name();
    }

    private static SecretKey decodeKey(String value, DataClassification classification) {
        byte[] keyBytes;
        try {
            keyBytes = Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException(
                    "Invalid Base64 AES key for classification " + classification,
                    exception
            );
        }

        if (keyBytes.length != 16 && keyBytes.length != 24 && keyBytes.length != 32) {
            throw new IllegalStateException(
                    "AES key for classification " + classification + " must be 16, 24, or 32 bytes"
            );
        }

        return new SecretKeySpec(keyBytes, KEY_ALGORITHM);
    }
}
```

### `src/main/java/com/example/TransactionPrivacySystem/EncryptionService.java`

```java
package com.example.TransactionPrivacySystem;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;

public class EncryptionService {

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int GCM_IV_LENGTH_BYTES = 12;
    private static final int GCM_TAG_LENGTH_BITS = 128;
    private static final int GCM_TAG_LENGTH_BYTES = GCM_TAG_LENGTH_BITS / 8;
    private static final String PAYLOAD_VERSION = "v1";
    private static final String PAYLOAD_PREFIX = PAYLOAD_VERSION + ":";

    private final KeyProvider keyProvider;
    private final SecureRandom secureRandom;

    public EncryptionService() {
        this(EnvironmentKeyProvider.fromEnvironmentOrRandom());
    }

    public EncryptionService(KeyProvider keyProvider) {
        this(keyProvider, new SecureRandom());
    }

    EncryptionService(KeyProvider keyProvider, SecureRandom secureRandom) {
        this.keyProvider = Objects.requireNonNull(keyProvider, "keyProvider");
        this.secureRandom = Objects.requireNonNull(secureRandom, "secureRandom");
    }

    public String encrypt(String data, DataClassification classification) {
        Objects.requireNonNull(data, "data");
        Objects.requireNonNull(classification, "classification");

        try {
            byte[] iv = new byte[GCM_IV_LENGTH_BYTES];
            secureRandom.nextBytes(iv);

            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(
                    Cipher.ENCRYPT_MODE,
                    keyProvider.keyFor(classification),
                    new GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv)
            );
            cipher.updateAAD(classification.name().getBytes(StandardCharsets.UTF_8));

            byte[] cipherText = cipher.doFinal(data.getBytes(StandardCharsets.UTF_8));
            byte[] payload = new byte[iv.length + cipherText.length];
            System.arraycopy(iv, 0, payload, 0, iv.length);
            System.arraycopy(cipherText, 0, payload, iv.length, cipherText.length);

            return PAYLOAD_PREFIX + Base64.getEncoder().encodeToString(payload);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Unable to encrypt data", exception);
        }
    }

    public String decrypt(String encryptedData, DataClassification classification) {
        Objects.requireNonNull(encryptedData, "encryptedData");
        Objects.requireNonNull(classification, "classification");

        if (!encryptedData.startsWith(PAYLOAD_PREFIX)) {
            throw new IllegalArgumentException("Unsupported encrypted payload version");
        }

        byte[] payload;
        try {
            payload = Base64.getDecoder().decode(
                    encryptedData.substring(PAYLOAD_PREFIX.length())
            );
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Invalid Base64 encrypted payload", exception);
        }

        if (payload.length < GCM_IV_LENGTH_BYTES + GCM_TAG_LENGTH_BYTES) {
            throw new IllegalArgumentException("Encrypted payload is too short");
        }

        byte[] iv = Arrays.copyOfRange(payload, 0, GCM_IV_LENGTH_BYTES);
        byte[] cipherText = Arrays.copyOfRange(payload, GCM_IV_LENGTH_BYTES, payload.length);

        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(
                    Cipher.DECRYPT_MODE,
                    keyProvider.keyFor(classification),
                    new GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv)
            );
            cipher.updateAAD(classification.name().getBytes(StandardCharsets.UTF_8));

            return new String(cipher.doFinal(cipherText), StandardCharsets.UTF_8);
        } catch (AEADBadTagException exception) {
            throw new IllegalArgumentException("Encrypted payload authentication failed", exception);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Unable to decrypt data", exception);
        }
    }
}
```

### `src/main/java/com/example/TransactionPrivacySystem/AccessAuditService.java`

```java
package com.example.TransactionPrivacySystem;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class AccessAuditService {

    public record AuditLogEntry(
            Instant timestamp,
            String username,
            Role role,
            String transactionId,
            String action
    ) {
        public AuditLogEntry {
            Objects.requireNonNull(timestamp, "timestamp");
            Objects.requireNonNull(username, "username");
            Objects.requireNonNull(role, "role");
            Objects.requireNonNull(transactionId, "transactionId");
            Objects.requireNonNull(action, "action");
        }
    }

    private final List<AuditLogEntry> logs = new ArrayList<>();
    private final Clock clock;

    public AccessAuditService() {
        this(Clock.systemUTC());
    }

    public AccessAuditService(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public void logAccess(User user, String transactionId, String action) {
        Objects.requireNonNull(user, "user");

        if (transactionId == null || transactionId.isBlank()) {
            throw new IllegalArgumentException("transactionId must not be blank");
        }
        if (action == null || action.isBlank()) {
            throw new IllegalArgumentException("action must not be blank");
        }

        AuditLogEntry entry = new AuditLogEntry(
                Instant.now(clock),
                user.getUsername(),
                user.getRole(),
                transactionId,
                action
        );

        synchronized (logs) {
            logs.add(entry);
        }
    }

    public List<AuditLogEntry> getLogs() {
        synchronized (logs) {
            return List.copyOf(logs);
        }
    }
}
```

### `src/main/java/com/example/TransactionPrivacySystem/DataClassificationPolicy.java`

```java
package com.example.TransactionPrivacySystem;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public class DataClassificationPolicy {

    private final Map<DataClassification, Set<Role>> storePolicies;
    private final Map<DataClassification, Set<Role>> retrievePolicies;

    public DataClassificationPolicy() {
        this(defaultStorePolicies(), defaultRetrievePolicies());
    }

    public DataClassificationPolicy(
            Map<DataClassification, Set<Role>> storePolicies,
            Map<DataClassification, Set<Role>> retrievePolicies
    ) {
        this.storePolicies = immutableCopy(storePolicies);
        this.retrievePolicies = immutableCopy(retrievePolicies);
    }

    public boolean canStore(DataClassification classification, Role role) {
        return isAllowed(storePolicies, classification, role);
    }

    public boolean canRetrieve(DataClassification classification, Role role) {
        return isAllowed(retrievePolicies, classification, role);
    }

    private static boolean isAllowed(
            Map<DataClassification, Set<Role>> policies,
            DataClassification classification,
            Role role
    ) {
        if (classification == null || role == null) {
            return false;
        }
        return policies.getOrDefault(classification, Set.of()).contains(role);
    }

    private static Map<DataClassification, Set<Role>> immutableCopy(
            Map<DataClassification, Set<Role>> source
    ) {
        Objects.requireNonNull(source, "policies");

        EnumMap<DataClassification, Set<Role>> copy = new EnumMap<>(DataClassification.class);
        for (DataClassification classification : DataClassification.values()) {
            Set<Role> roles = source.getOrDefault(classification, Set.of());
            copy.put(classification, Set.copyOf(roles));
        }

        return Collections.unmodifiableMap(copy);
    }

    private static Map<DataClassification, Set<Role>> defaultStorePolicies() {
        EnumMap<DataClassification, Set<Role>> policies = new EnumMap<>(DataClassification.class);
        policies.put(DataClassification.LOW, EnumSet.of(Role.ADMIN, Role.EMPLOYEE));
        policies.put(DataClassification.MEDIUM, EnumSet.of(Role.ADMIN, Role.EMPLOYEE));
        policies.put(DataClassification.HIGH, EnumSet.of(Role.ADMIN));
        return policies;
    }

    private static Map<DataClassification, Set<Role>> defaultRetrievePolicies() {
        EnumMap<DataClassification, Set<Role>> policies = new EnumMap<>(DataClassification.class);
        policies.put(DataClassification.LOW, EnumSet.of(Role.ADMIN, Role.EMPLOYEE, Role.AUDITOR));
        policies.put(DataClassification.MEDIUM, EnumSet.of(Role.ADMIN, Role.EMPLOYEE));
        policies.put(DataClassification.HIGH, EnumSet.of(Role.ADMIN));
        return policies;
    }
}
```

### `src/main/java/com/example/TransactionPrivacySystem/AccessDeniedException.java`

```java
package com.example.TransactionPrivacySystem;

public class AccessDeniedException extends SecurityException {

    private static final long serialVersionUID = 1L;

    public AccessDeniedException(String message) {
        super(message);
    }
}
```

### `src/main/java/com/example/TransactionPrivacySystem/TransactionService.java`

```java
package com.example.TransactionPrivacySystem;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public class TransactionService {

    private final Map<String, EncryptedTransaction> transactionStore = new ConcurrentHashMap<>();
    private final DataClassificationPolicy policy;
    private final EncryptionService encryptionService;
    private final AccessAuditService auditService;

    public TransactionService() {
        this(new DataClassificationPolicy(), new EncryptionService(), new AccessAuditService());
    }

    public TransactionService(
            DataClassificationPolicy policy,
            EncryptionService encryptionService,
            AccessAuditService auditService
    ) {
        this.policy = Objects.requireNonNull(policy, "policy");
        this.encryptionService = Objects.requireNonNull(encryptionService, "encryptionService");
        this.auditService = Objects.requireNonNull(auditService, "auditService");
    }

    public void storeTransaction(Transaction transaction, User user) {
        Objects.requireNonNull(transaction, "transaction");
        Objects.requireNonNull(user, "user");

        String id = transaction.getId();
        DataClassification classification = transaction.getClassification();

        if (!policy.canStore(classification, user.getRole())) {
            auditService.logAccess(user, id, "DENIED_STORE");
            throw new AccessDeniedException(
                    "User " + user.getUsername() + " is not allowed to store "
                            + classification + " data"
            );
        }

        String encryptedPayload = encryptionService.encrypt(transaction.getData(), classification);
        transactionStore.put(id, new EncryptedTransaction(id, encryptedPayload, classification));
        auditService.logAccess(user, id, "STORE");
    }

    public String retrieveTransaction(String id, User user) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(user, "user");

        EncryptedTransaction encryptedTransaction = transactionStore.get(id);
        if (encryptedTransaction == null) {
            return null;
        }

        if (!policy.canRetrieve(encryptedTransaction.getClassification(), user.getRole())) {
            auditService.logAccess(user, id, "DENIED_RETRIEVE");
            throw new AccessDeniedException(
                    "User " + user.getUsername() + " is not allowed to retrieve "
                            + encryptedTransaction.getClassification() + " data"
            );
        }

        String plaintext = encryptionService.decrypt(
                encryptedTransaction.getEncryptedData(),
                encryptedTransaction.getClassification()
        );
        auditService.logAccess(user, id, "RETRIEVE");
        return plaintext;
    }

    Optional<EncryptedTransaction> findEncryptedTransaction(String id) {
        Objects.requireNonNull(id, "id");
        return Optional.ofNullable(transactionStore.get(id));
    }

    public List<AccessAuditService.AuditLogEntry> getAuditLogs() {
        return auditService.getLogs();
    }
}
```

### `src/main/java/com/example/TransactionPrivacySystem/Main.java`

```java
package com.example.TransactionPrivacySystem;

public class Main {
    public static void main(String[] args) {
        TransactionService transactionService = new TransactionService();
        User admin = new User("admin", Role.ADMIN);
        User employee = new User("employee", Role.EMPLOYEE);
        Transaction transaction = new Transaction(
                "TXN-001",
                "Sensitive Payment Data",
                DataClassification.HIGH
        );

        transactionService.storeTransaction(transaction, admin);
        String adminResult = transactionService.retrieveTransaction("TXN-001", admin);
        System.out.println("Admin retrieved: " + adminResult);

        try {
            transactionService.retrieveTransaction("TXN-001", employee);
        } catch (AccessDeniedException exception) {
            System.out.println("Employee denied: " + exception.getMessage());
        }

        transactionService.getAuditLogs().forEach(System.out::println);
    }
}
```

## تست‌ها

### `src/test/java/com/example/TransactionPrivacySystem/TestKeys.java`

```java
package com.example.TransactionPrivacySystem;

import java.util.EnumMap;
import java.util.Map;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

final class TestKeys {

    private TestKeys() {
    }

    static KeyProvider keyProvider() {
        EnumMap<DataClassification, SecretKey> keys = new EnumMap<>(DataClassification.class);

        for (DataClassification classification : DataClassification.values()) {
            byte[] bytes = new byte[32];
            for (int index = 0; index < bytes.length; index++) {
                bytes[index] = (byte) (classification.ordinal() + 1);
            }
            keys.put(classification, new SecretKeySpec(bytes, "AES"));
        }

        Map<DataClassification, SecretKey> immutableKeys = Map.copyOf(keys);
        return immutableKeys::get;
    }
}
```

### `src/test/java/com/example/TransactionPrivacySystem/EncryptionServiceTest.java`

```java
package com.example.TransactionPrivacySystem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class EncryptionServiceTest {

    private final EncryptionService encryptionService =
            new EncryptionService(TestKeys.keyProvider());

    @Test
    void encryptsAndDecryptsUsingClassificationSpecificKey() {
        String encrypted = encryptionService.encrypt(
                "Sensitive Payment Data",
                DataClassification.HIGH
        );

        assertNotEquals("Sensitive Payment Data", encrypted);
        assertTrue(encrypted.startsWith("v1:"));
        assertEquals(
                "Sensitive Payment Data",
                encryptionService.decrypt(encrypted, DataClassification.HIGH)
        );
    }

    @Test
    void cannotDecryptWithDifferentClassificationKey() {
        String encrypted = encryptionService.encrypt("secret", DataClassification.HIGH);

        assertThrows(
                IllegalArgumentException.class,
                () -> encryptionService.decrypt(encrypted, DataClassification.MEDIUM)
        );
    }

    @Test
    void usesFreshIvForEachEncryption() {
        String first = encryptionService.encrypt("same", DataClassification.LOW);
        String second = encryptionService.encrypt("same", DataClassification.LOW);

        assertNotEquals(first, second);
    }

    @Test
    void rejectsTamperedPayload() {
        String encrypted = encryptionService.encrypt("secret", DataClassification.LOW);
        int index = encrypted.length() - 2;
        char replacement = encrypted.charAt(index) == 'A' ? 'B' : 'A';
        String tampered = encrypted.substring(0, index)
                + replacement
                + encrypted.substring(index + 1);

        assertThrows(
                IllegalArgumentException.class,
                () -> encryptionService.decrypt(tampered, DataClassification.LOW)
        );
    }
}
```

### `src/test/java/com/example/TransactionPrivacySystem/DataClassificationPolicyTest.java`

```java
package com.example.TransactionPrivacySystem;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DataClassificationPolicyTest {

    private final DataClassificationPolicy policy = new DataClassificationPolicy();

    @Test
    void adminCanStoreAndRetrieveHighData() {
        assertTrue(policy.canStore(DataClassification.HIGH, Role.ADMIN));
        assertTrue(policy.canRetrieve(DataClassification.HIGH, Role.ADMIN));
    }

    @Test
    void employeeCanStoreLowButCannotRetrieveHigh() {
        assertTrue(policy.canStore(DataClassification.LOW, Role.EMPLOYEE));
        assertFalse(policy.canRetrieve(DataClassification.HIGH, Role.EMPLOYEE));
    }

    @Test
    void auditorCanRetrieveLowButCannotStore() {
        assertTrue(policy.canRetrieve(DataClassification.LOW, Role.AUDITOR));
        assertFalse(policy.canStore(DataClassification.LOW, Role.AUDITOR));
    }

    @Test
    void customPolicyIsConfigurable() {
        DataClassificationPolicy custom = new DataClassificationPolicy(
                Map.of(DataClassification.HIGH, Set.of(Role.EMPLOYEE)),
                Map.of(DataClassification.HIGH, Set.of(Role.AUDITOR))
        );

        assertTrue(custom.canStore(DataClassification.HIGH, Role.EMPLOYEE));
        assertFalse(custom.canStore(DataClassification.HIGH, Role.ADMIN));
        assertTrue(custom.canRetrieve(DataClassification.HIGH, Role.AUDITOR));
        assertFalse(custom.canRetrieve(DataClassification.HIGH, Role.EMPLOYEE));
    }
}
```

### `src/test/java/com/example/TransactionPrivacySystem/AccessAuditServiceTest.java`

```java
package com.example.TransactionPrivacySystem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class AccessAuditServiceTest {

    @Test
    void auditEntryContainsUserTransactionActionAndTimestamp() {
        Instant now = Instant.parse("2026-12-11T10:15:30Z");
        AccessAuditService auditService = new AccessAuditService(
                Clock.fixed(now, ZoneOffset.UTC)
        );
        User user = new User("alice", Role.ADMIN);

        auditService.logAccess(user, "TXN-001", "RETRIEVE");

        List<AccessAuditService.AuditLogEntry> logs = auditService.getLogs();
        assertEquals(1, logs.size());

        AccessAuditService.AuditLogEntry entry = logs.get(0);
        assertEquals(now, entry.timestamp());
        assertEquals("alice", entry.username());
        assertEquals(Role.ADMIN, entry.role());
        assertEquals("TXN-001", entry.transactionId());
        assertEquals("RETRIEVE", entry.action());

        assertThrows(UnsupportedOperationException.class, () -> logs.add(entry));
    }
}
```

### `src/test/java/com/example/TransactionPrivacySystem/TransactionServiceTest.java`

```java
package com.example.TransactionPrivacySystem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class TransactionServiceTest {

    @Test
    void storesOnlyEncryptedDataAndEnforcesPolicy() {
        Instant now = Instant.parse("2026-12-11T10:00:00Z");
        AccessAuditService auditService = new AccessAuditService(
                Clock.fixed(now, ZoneOffset.UTC)
        );
        TransactionService service = new TransactionService(
                new DataClassificationPolicy(),
                new EncryptionService(TestKeys.keyProvider()),
                auditService
        );

        User admin = new User("admin", Role.ADMIN);
        User employee = new User("employee", Role.EMPLOYEE);
        Transaction transaction = new Transaction(
                "TXN-001",
                "Sensitive Payment Data",
                DataClassification.HIGH
        );

        service.storeTransaction(transaction, admin);

        EncryptedTransaction stored = service.findEncryptedTransaction("TXN-001").orElseThrow();
        assertNotEquals(transaction.getData(), stored.getEncryptedData());
        assertFalse(stored.getEncryptedData().contains(transaction.getData()));

        assertThrows(
                AccessDeniedException.class,
                () -> service.retrieveTransaction("TXN-001", employee)
        );
        assertEquals(
                transaction.getData(),
                service.retrieveTransaction("TXN-001", admin)
        );

        List<String> actions = auditService.getLogs().stream()
                .map(AccessAuditService.AuditLogEntry::action)
                .toList();

        assertEquals(List.of("STORE", "DENIED_RETRIEVE", "RETRIEVE"), actions);
        assertTrue(
                auditService.getLogs().stream()
                        .allMatch(entry -> now.equals(entry.timestamp()))
        );
    }

    @Test
    void deniedStoreDoesNotPersistTransaction() {
        Instant now = Instant.parse("2026-12-11T10:00:00Z");
        AccessAuditService auditService = new AccessAuditService(
                Clock.fixed(now, ZoneOffset.UTC)
        );
        TransactionService service = new TransactionService(
                new DataClassificationPolicy(),
                new EncryptionService(TestKeys.keyProvider()),
                auditService
        );

        User auditor = new User("auditor", Role.AUDITOR);
        Transaction transaction = new Transaction(
                "TXN-002",
                "secret",
                DataClassification.HIGH
        );

        assertThrows(
                AccessDeniedException.class,
                () -> service.storeTransaction(transaction, auditor)
        );

        assertTrue(service.findEncryptedTransaction("TXN-002").isEmpty());
        assertEquals(1, auditService.getLogs().size());
        assertEquals("DENIED_STORE", auditService.getLogs().get(0).action());
    }
}
```

## نکات

- امنیت: داده خام در `TransactionService` ذخیره نمی‌شود و فقط `EncryptedTransaction` در `ConcurrentHashMap` قرار می‌گیرد.  
- امنیت: رمزگذاری با `AES-256-GCM`، `IV` تصادفی ۹۶ بیتی و `tag` ۱۲۸ بیتی انجام می‌شود و `DataClassification` به‌عنوان `AAD` به رمزنگاری متصل است.  
- امنیت: هر سطح طبقه‌بندی کلید جداگانه دارد و کلیدها از متغیرهای محیطی `TX_PRIVACY_AES_KEY_LOW`، `TX_PRIVACY_AES_KEY_MEDIUM` و `TX_PRIVACY_AES_KEY_HIGH` خوانده می‌شوند؛ در نبود متغیر، کلید موقت تولید می‌شود.  
- امنیت: در محیط واقعی باید `KeyProvider` به `KMS/HSM/Vault` متصل شود؛ کلید موقت فقط برای اجرای محلی و تست است.  
- امنیت: لاگ دسترسی هیچ داده خامی ندارد و فقط کاربر، نقش، شناسه تراکنش، عملیات و زمان UTC را ثبت می‌کند.  
- عملکرد: `AES-GCM` سریع است و `ConcurrentHashMap` برای خواندن/نوشتن همزمان مناسب است؛ در بار بسیار بالا بهتر است ثبت لاگ به‌صورت asynchronous یا صف رویداد انجام شود.  
- سازگاری: `getLogs()` لیست تغییرناپذیر برمی‌گرداند و `AuditLogEntry` به‌صورت `record` تغییرناپذیر است.  
- محدودیت: ذخیره‌سازی در حافظه است و برای production باید repository پایدار با داده رمزشده، چرخش کلید و نسخه‌بندی کلید اضافه شود.  
- اجرای تست‌ها در این پاسخ ادعا نمی‌شود؛ دستور بررسی: `mvn test`.
