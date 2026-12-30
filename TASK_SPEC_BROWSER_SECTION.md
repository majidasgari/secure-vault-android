# تسک: بخش «مرورگر» در گنجینهٔ اندروید — نمایش بوک‌مارک‌ها و تاریخچهٔ مرورگر (فقط‌خواندنی)

**قبل از هر کاری، `AGENTS.md` ریشه را کامل بخوان — این قاعده برای هر پیام این نشست است، نه فقط پیام اول.** (این ریپو `AGENTS.md` ندارد؛ به جای آن `README.md`/`README.fa.md` ریشه و همین فایل `TASK_SPEC_BROWSER_SECTION.md` را کامل بخوان و به آن‌ها عمل کن.)

## ممنوعیت‌ها (خط اول)

- **کامیت نکن، تگ نزن، پوش نکن.** نصب روی گوشی/دستگاه هم وظیفهٔ من است (کاری با adb نداشته باش).
- این نسخه **فقط‌خواندنی** است: هیچ نوشتنی در `meta.sqlite`/`secure.store`/ژورنال/باکت اضافه نکن؛ هیچ op تازه‌ای نساز؛ هیچ DELETE/UPDATE روی جدول‌ها نزن. فقط SELECT.
- فایل‌های مجاز:
  - جدید: `app/src/main/java/ir/maxv/securevault/data/BrowserData.kt` (مدل‌ها + منطق خالصِ گروه‌بندی/فیلتر که در JVM تست می‌شود)، `app/src/main/java/ir/maxv/securevault/ui/BrowserScreen.kt`، `app/src/test/java/ir/maxv/securevault/BrowserDataTest.kt`
  - ویرایش: `app/src/main/java/ir/maxv/securevault/data/VaultSession.kt`، `app/src/main/java/ir/maxv/securevault/data/VaultIndex.kt`، `app/src/main/java/ir/maxv/securevault/data/VaultRepository.kt`، `app/src/main/java/ir/maxv/securevault/data/JournalSync.kt`، `app/src/main/java/ir/maxv/securevault/ui/VaultViewModel.kt`، `app/src/main/java/ir/maxv/securevault/ui/AppRoot.kt`، `app/src/main/java/ir/maxv/securevault/ui/VaultSidebar.kt`، `app/src/main/java/ir/maxv/securevault/core/TextEn.kt`، `app/build.gradle.kts`
  - هیچ فایل دیگری نه (نه `core/Journal.kt`، نه `JournalDb.kt`، نه `TestEnTest`/`TextEnTest.kt` — تست موجود باید خودش سبز بماند).
- نسخه را در `app/build.gradle.kts` بالا ببر: `versionCode` +1 (۳۸ → ۳۹) و `versionName` «1.9.12».

## پیش‌نیاز داده (تسک جدا در `/data/Codes/secure-vault`)

دسکتاپ دو جدول تازه در `secure.store` (رمزنگاری‌شده) اضافه می‌کند — snapshot که گوشی همین حالا از باکت می‌گیرد شاملشان می‌شود:

```sql
bookmarks(bookmark_id TEXT PRIMARY KEY, url TEXT, title TEXT, description TEXT, category TEXT, source TEXT, created_at INTEGER, updated_at INTEGER)
browser_history(url TEXT PRIMARY KEY, title TEXT, visited_at INTEGER, visit_count INTEGER, source TEXT, created_at INTEGER, updated_at INTEGER)
```

جدول در snapshot قدیمی ممکن است نباشد → خالی، بدون خطا.

## ۱) خواندن داده (`VaultSession` / `VaultIndex` / `BrowserData`)

- در `VaultIndex.kt` (یا `BrowserData.kt` کنار آن) — خواندن از `db: SQLiteDatabase` (همان `storeDb` دکریپت‌شده):
  - `fun loadBrowser(db: SQLiteDatabase): BrowserData`:
    - وجود جدول‌ها را از `sqlite_master` چک کن (`type='table' AND name=?`)؛ نبود = لیست خالی.
    - `bookmarks`: `SELECT bookmark_id, url, title, description, category, source, updated_at FROM bookmarks ORDER BY updated_at DESC, bookmark_id ASC` — هر ستون با `isNull`/پیش‌فرض امن (قدیمی‌تر بودن schema نباید کرش دهد)؛ ردیف بدون `url` خالی یا `bookmark_id` خالی رد شود.
    - `browser_history`: `SELECT url, title, visited_at, visit_count FROM browser_history ORDER BY visited_at DESC, url ASC`؛ `url` خالی رد.
    - خطای SQLite (DB قدیمی/خراب) → `BrowserData(emptyList(), emptyList())` با یک `Log.w` کوتاه، نه کرش.
- `VaultSession`: `storeDb` را نگه دار (الان فقط برای `loadNotes` موقت است؛ همان `storeDb` را در فیلد نگه دار) و `fun browserData(): BrowserData` که بار اول از `loadBrowser(storeDb!!)` پر و کش می‌کند (و در `close()` پاک).
- مدل‌ها در `BrowserData.kt`:
  ```kotlin
  data class BrowserBookmark(val id: String, val url: String, val title: String, val description: String, val category: String, val source: String, val updatedAt: Long)
  data class BrowserHistoryEntry(val url: String, val title: String, val visitedAt: Long, val visitCount: Int)
  data class BrowserData(val bookmarks: List<BrowserBookmark>, val history: List<BrowserHistoryEntry>)
  data class HistoryDay(val labelKey: String, val dayMillis: Long, val entries: List<BrowserHistoryEntry>)
  ```
  و توابع خالص (برای تست JVM، بدون import اندروید):
  - `fun browserBookmarkCategories(bookmarks: List<BrowserBookmark>): List<Pair<String, Int>>` — دسته‌های غیرخالی با شمارش، مرتب بر اساس lowercase؛
  - `fun filterBookmarks(bookmarks, query, category: String?, uncategorized: Boolean): List<BrowserBookmark>` — `category == null` یعنی همه؛ `uncategorized` یعنی فقط `category.isBlank()`؛ جست‌وجو روی title/url/description با `contains(ignoreCase = true)` و fold حروف عربی/فارسی ساده (ی/ي، ک/ك، حذف نیم‌فاصله)؛
  - `fun filterHistory(history, query): List<BrowserHistoryEntry>` — روی title/url؛
  - `fun groupHistoryByDay(history, nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): List<HistoryDay>` — گروه‌بندی بر اساس روز محلی `visited_at`؛ برچسب: امروز = `tr("امروز")`، دیروز = `tr("دیروز")`، وگرنه `yyyy/MM/dd` (Locale.US)؛ مرتب نزولی؛ `HistoryDay.labelKey` یکی از `"today"`/`"yesterday"`/`""` + `label` نهایی در یک فیلد `label: String` (ساده‌تر: `data class HistoryDay(val label: String, val entries: List<BrowserHistoryEntry>)`).

## ۲) `JournalSync.snapshotIsNewer` — snapshot تازه را از دست نده

الان (`data/JournalSync.kt` ~خط ۷۹) فقط etag `meta.sqlite` را با state مقایسه می‌کند. تغییر فقط در
`secure.store` (بوک‌مارک/تاریخچهٔ تازه، بدون تغییر `meta.sqlite`) باعث می‌شود گوشی snapshot را دوباره
نگیرد. اصلاح: `client.list(prefix)` را یک بار بگیر و اگر **هر کدام** از `VaultPaths.METADATA_FILES`
(meta.sqlite، secure.store، .vault-meta.json) در باکت هست و etagاش با `state.entry(relative)?.etag`
فرق دارد (یا entry محلی ندارد) → `true`. اگر هیچ‌کدام موجود نبود `false`. `downloadSnapshot` خودش
فایل‌های تغییرکرده را می‌گیرد و `record` می‌کند — دست نزن.

## ۳) کش / تازه‌سازی در `VaultRepository` و `VaultViewModel`

- `VaultRepository`: `fun browserData(): BrowserData = session?.browserData() ?: BrowserData(emptyList(), emptyList())`.
- `VaultViewModel`: `sealed class Route` → `data object Browser : Route()`؛ `fun openBrowser()` → `_routes.value = Route.Browser`؛ یک `browserRev` مثل `learningRev` (StateFlow<Int>) که هر جا `_learningRev` زیاد می‌شود (بعد از sync/unlock/عملیات یادگیری — grep `_learningRev.value += 1`) آن هم زیاد شود.

## ۴) UI

### کشو (`VaultSidebar.kt`)
آیتم تازه بین «یادگیری» و خط جداکننده: `SidebarAction(tr("مرورگر"), Icons.Filled.Public, onBrowser)` — پارامتر `onBrowser: () -> Unit` به امضا اضافه و در `AppRoot.kt` (`VaultSidebar(...)`) وصل شود: `viewModel.openBrowser(); drawerScope.launch { drawer.close() }`.

### صفحه (`BrowserScreen.kt`) — با استایل Compose/Material3 خود اپ (مثل LearningScreen)

امضای پیشنهادی:
```kotlin
@Composable
fun BrowserScreen(
    view: BrowserData,
    onOpenUrl: (String) -> Unit,
    onCopyUrl: (String) -> Unit,
)
```
- دو زبانه با `TabRow` بالای صفحه: «بوک‌مارک‌ها (N)» و «تاریخچه (N)» — زبانهٔ فعال در حالت `remember`.
- **بوک‌مارک‌ها**: فیلد جست‌وجو (`OutlinedTextField`، placeholder «جست‌وجو در عنوان، لینک و توضیحات…»)؛ ردیف چیپ‌های دسته به‌صورت افقی‌اسکرول (`LazyRow` یا `Row(horizontalScroll)`): «همه» + دسته‌های موجود با شمارش + «بدون دسته» اگر بود؛ `LazyColumn` از `Card`ها: عنوان (bold، حداکثر ۲ خط)، URL (muted، یک خط با ellipsis، `textDirection = Ltr`)، توضیحات (اگر بود، ۲ خط)، چیپ دسته.
  - ضربه روی کارت → `onOpenUrl(url)` (باز کردن با مرورگر گوشی)؛ نگه‌داشتن (`combinedClickable`) → `onCopyUrl(url)`.
  - حالت خالی: «هنوز بوک‌مارکی نداری. از هرمس براوزر یا دسکتاپ همگام شود.» با آیکون کوچک.
- **تاریخچه**: فیلد جست‌وجو (placeholder «جست‌وجو در عنوان و لینک…»)؛ `LazyColumn` با سربرگ روز (`groupHistoryByDay`) و ردیف‌ها: ساعت (`HH:mm`، `Ltr`، muted)، عنوان (یک خط ellipsis)، URL (یک خط ellipsis، `Ltr`، muted)، چیپ کوچک «N بار» اگر `visitCount > 1`؛ ضربه → `onOpenUrl`؛ نگه‌داشتن → `onCopyUrl`.
  - حالت خالی: «هنوز تاریخچه‌ای همگام نشده است.»
- در `AppRoot.kt` → `is Route.Browser -> BrowserScreen(view = remember(state.info?.lastSyncAt, browserRev) { viewModel.repository.browserData() }, ...)`.
- `onOpenUrl` در `AppRoot`: `val ctx = LocalContext.current`؛ `Intent(Intent.ACTION_VIEW, Uri.parse(url))` با `try/catch ActivityNotFoundException` → snackbar/پیام «مرورگری برای باز کردن این لینک نیست.»؛ `onCopyUrl` با `ClipboardManager` (ClipData) + پیام «لینک رونوشت شد.».

### متن‌ها
همهٔ رشته‌های تازه فارسی‌اند و از `tr("…")` می‌گذرند؛ برای هر کدام معادل انگلیسی در `TextEn.kt` اضافه کن
(حداقل: «مرورگر»، «بوک‌مارک‌ها»، «تاریخچه»، «همه»، «بدون دسته»، «جست‌وجو در عنوان، لینک و توضیحات…»،
«جست‌وجو در عنوان و لینک…»، «امروز»، «دیروز»، «%s بار»، «هنوز بوک‌مارکی نداری…»، «هنوز تاریخچه‌ای همگام نشده است.»،
«لینک رونوشت شد.»، «مرورگری برای باز کردن این لینک نیست.»). کلیدهای `%s` مثل بقیه با `%s` بمانند.

## تست و پذیرش

```
cd /data/Codes/secure-vault-android
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ANDROID_HOME=/data/Android-SDK
./gradlew :app:testReleaseUnitTest --no-daemon --console=plain   # keep < 580s in foreground; build in background if slow
./gradlew :app:assembleRelease --no-daemon --console=plain
```
- `BrowserDataTest.kt`: `groupHistoryByDay` (امروز/دیروز/قدیمی‌تر، ترتیب، برش روز), `filterBookmarks` (query با fold, دسته, بدون دسته), `filterHistory`, `browserBookmarkCategories`, و `loadBrowser` روی یک DB موقت SQLite ساخته‌شده با `SQLiteDatabase` (در JVM تست‌های این پروژه SQLite اندروید را چطور تست می‌کنند؟ `VaultSqlTest`/`JournalTest` را ببین و همان الگو/فیکسچر را استفاده کن؛ اگر `android.database.sqlite` در تست JVM جواب نمی‌دهد، خواندن DB را به یک تابع با `Executor`/interface جدا کن و منطق خالص را تست کن — در گزارش بنویس).
- همهٔ تست‌های واحد موجود (`testReleaseUnitTest`) باید سبز بمانند (تعداد فایل‌های xml را مقایسه کن).
- APK ساخته‌شده را کپی/نصب نکن؛ فقط مسیر فایل خروجی را در گزارش بنویس.
- در گزارش: خروجی خلاصهٔ gradle (تعداد تست‌ها/موفق)، فایل‌های تغییرکرده، هر انحراف.

## گزارش پایانی

فارسی کوتاه: فایل‌ها، نتیجهٔ تست‌ها و بیلد، تصمیم‌ها. کامیت/تگ/نصب نکن.
