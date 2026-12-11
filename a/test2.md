برای پیاده‌سازی قابلیت افزودن ماژول‌های جدید به یک سیستم مالی بزرگ بدون تغییر کد اصلی، معمولاً از ترکیب **Reflection + قرارداد واسط (Interface/SPI) + ClassLoader پویا** استفاده می‌شود. مهم این است که کد اصلی فقط به «واسط مشترک» وابسته باشد و ماژول‌های جدید در قالب JARهای مستقل اضافه شوند.

## ۱. تعریف قرارداد مشترک

کد اصلی نباید هیچ وابستگی‌ای به کلاس‌های ماژول‌ها داشته باشد. فقط یک API مشترک تعریف می‌کنید:

```java
public interface FinancialModule {
    String id();
    String version();
    void initialize(ModuleContext context) throws Exception;
    void execute(ModuleRequest request) throws Exception;
    void shutdown();
}

public interface ModuleContext {
    PaymentService paymentService();
    AuditService auditService();
    Logger logger();
}
```

این API باید در یک ماژول جداگانه مثل `finance-api.jar` قرار بگیرد و هم کد اصلی و هم پلاگین‌ها از آن استفاده کنند.

## ۲. کشف و بارگذاری ماژول‌ها با Reflection

کد اصلی در زمان اجرا، فایل‌های JAR موجود در پوشه‌ی پلاگین‌ها را اسکن می‌کند، ClassLoader مخصوص هر پلاگین می‌سازد و کلاس اصلی ماژول را با Reflection بارگذاری می‌کند.

```java
public final class PluginLoader {
    private final Path pluginDir;
    private final ModuleContext context;
    private final Map<String, LoadedModule> modules = new ConcurrentHashMap<>();

    public PluginLoader(Path pluginDir, ModuleContext context) {
        this.pluginDir = pluginDir;
        this.context = context;
    }

    public void loadAll() throws Exception {
        try (DirectoryStream<Path> stream =
                     Files.newDirectoryStream(pluginDir, "*.jar")) {

            for (Path jar : stream) {
                loadPlugin(jar);
            }
        }
    }

    private void loadPlugin(Path jar) throws Exception {
        URLClassLoader loader = new URLClassLoader(
                new URL[]{jar.toUri().toURL()},
                FinancialModule.class.getClassLoader()
        );

        Properties props = readPluginProperties(jar);
        String className = props.getProperty("module.class");

        Class<?> clazz = Class.forName(className, true, loader);

        if (!FinancialModule.class.isAssignableFrom(clazz)) {
            throw new IllegalArgumentException(
                    "Plugin does not implement FinancialModule: " + className);
        }

        FinancialModule module = (FinancialModule)
                clazz.getDeclaredConstructor().newInstance();

        module.initialize(context);

        modules.put(module.id(), new LoadedModule(module, loader));
    }
}
```

فایل `plugin.properties` داخل JAR:

```properties
module.class=com.bank.plugin.LoanApprovalModule
module.version=1.0.0
```

کلاس ماژول جدید:

```java
public class LoanApprovalModule implements FinancialModule {

    @Override
    public String id() {
        return "loan-approval";
    }

    @Override
    public String version() {
        return "1.0.0";
    }

    @Override
    public void initialize(ModuleContext context) {
        context.logger().info("Loan approval module initialized");
    }

    @Override
    public void execute(ModuleRequest request) {
        // منطق ماژول جدید
    }

    @Override
    public void shutdown() {
        // آزادسازی منابع
    }
}
```

کد اصلی فقط `PluginLoader` را صدا می‌زند و هیچ تغییری برای ماژول جدید لازم نیست.

## ۳. استفاده از ServiceLoader

روش استانداردتر از Reflection دستی، استفاده از `ServiceLoader` است که خودش بر پایه Reflection کار می‌کند.

داخل JAR پلاگین فایل زیر را قرار می‌دهید:

```text
META-INF/services/com.example.finance.FinancialModule
```

محتوای فایل:

```text
com.bank.plugin.LoanApprovalModule
```

سپس بارگذاری:

```java
URLClassLoader loader = new URLClassLoader(
        new URL[]{jar.toUri().toURL()},
        FinancialModule.class.getClassLoader()
);

ServiceLoader<FinancialModule> serviceLoader =
        ServiceLoader.load(FinancialModule.class, loader);

for (FinancialModule module : serviceLoader) {
    module.initialize(context);
    registry.register(module);
}
```

این روش از نظر معماری بهتر از `Class.forName` پراکنده است، چون قرارداد کشف ماژول مشخص است.

## ۴. نکات حیاتی برای سیستم مالی

### الف) ایزوله‌سازی ClassLoader

برای هر پلاگین یک ClassLoader جدا بسازید تا:

- نسخه‌های مختلف یک کتابخانه تداخل نکنند.
- امکان unload یا rollback وجود داشته باشد.
- پلاگین نتواند به کلاس‌های داخلی سیستم دسترسی پیدا کند.

برای API مشترک از parent-first و برای کتابخانه‌های پلاگین از child-first استفاده کنید.

### ب) امنیت

Reflection قدرت زیادی می‌دهد؛ بنابراین:

- فقط کلاس‌هایی را بارگذاری کنید که در manifest یا config مجاز شده‌اند.
- JARها را با code signing یا checksum اعتبارسنجی کنید.
- دسترسی به packageهای داخلی را محدود کنید.
- از `SecurityManager` یا sandbox و ماژولار بودن استفاده کنید.
- به پلاگین‌ها فقط سرویس‌های مجاز را از طریق `ModuleContext` بدهید، نه دسترسی مستقیم به کل سیستم.

### ج) چرخه حیات

هر ماژول باید `initialize`، `execute` و `shutdown` داشته باشد. برای hot-deploy:

- نمونه‌ی جدید بسازید.
- ترافیک را با feature flag یا canary به آن منتقل کنید.
- در صورت خطا، ClassLoader قبلی را close و rollback کنید.

توجه: unload کامل کلاس‌ها در JVM سخت است؛ نباید ارجاع به نمونه‌های قدیمی باقی بماند.

### د) نسخه‌بندی و سازگاری

API مشترک را نسخه‌بندی کنید:

```java
public interface FinancialModule {
    String apiVersion();
}
```

کد اصلی فقط نسخه‌های سازگار را بارگذاری کند. تغییرات breaking در API باید با نسخه‌ی جدید و adapter انجام شود.

### ه) تراکنش، Audit و نظارت

ماژول‌ها نباید مستقیماً تراکنش یا ارتباط با پایگاه داده را کنترل کنند. آن‌ها باید از سرویس‌های امن `ModuleContext` استفاده کنند. برای هر فراخوانی:

- audit log ثبت شود.
- timeout و circuit breaker اعمال شود.
- خطاها ایزوله شوند.
- ورودی و خروجی ماژول اعتبارسنجی شود.

## ۵. محدودیت‌ها

Reflection به‌تنهایی کافی نیست و نباید جایگزین معماری ماژولار شود. معایب:

- خطاها در زمان اجرا ظاهر می‌شوند، نه کامپایل.
- مدیریت وابستگی‌ها سخت است.
- hot-reload واقعی در JVM محدود است.
- امنیت و نگهداری دشوار می‌شود.

برای سیستم‌های بزرگ مالی، بهتر است از ترکیب زیر استفاده کنید:

- Interface/SPI برای قرارداد
- `ServiceLoader` یا frameworkهای plugin
- JPMS، OSGi یا Spring Plugin
- ClassLoader ایزوله
- governance، code signing، audit و rollback

## جمع‌بندی

کد اصلی را فقط به واسط `FinancialModule` وابسته کنید. ماژول جدید را به‌صورت JAR مستقل بسازید که این واسط را پیاده‌سازی می‌کند. کد اصلی با `ServiceLoader` یا `URLClassLoader` و `Class.forName` آن را در زمان اجرا کشف و بارگذاری می‌کند. سپس با `initialize` و `execute` آن را در چرخه‌ی سیستم قرار دهید. برای سیستم مالی، امنیت، ایزوله‌سازی، audit، نسخه‌بندی و rollback را جدی بگیرید.
